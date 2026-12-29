package com.kingzcheung.xime.clipboard.db

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import java.io.File
import java.io.RandomAccessFile

/**
 * 剪贴板库坏了一部分（断电、存储出错）时，把还读得出的记录搬进一个新库。
 *
 * 系统默认的做法是一发现坏就删掉整个库文件：坏一页，几百条记录全没。这里赶在 Room 打开之前查一遍，
 * 坏了就在旁边建一个结构相同的新库，按编号一段一段抄，抄不动的那段对半再试，最后只丢真正坏掉的那几条，
 * 编号、固定、分组、敏感标记都照旧。库的结构（文件第一页）也读不出时，原件挪到旁边留三十天。
 *
 * 不从「文字」那个索引里补记录：索引里没有敏感标记，补回来的密码会变成普通记录。
 */
internal object ClipboardSalvage {
    private const val TABLE = "clipboard_entries"

    /** Room 自己的核对表：抄不出那一行就不建，Room 会按结构重新核对、写上。 */
    private const val ROOM_TABLE = "room_master_table"
    private val SIDE_FILES = listOf("-wal", "-shm", "-journal")

    /** 最多试这么多段。库里的文字总共不到 4 MB，两万条坏掉一半约试两万次。 */
    private const val MAX_READS = 60_000

    /** 截断的文件最多补到这么大才去读，防止文件头里的页数也是坏的。 */
    private const val MAX_PADDED_BYTES = 64L * 1024 * 1024

    /** 留在旁边的坏库过这么久就删：里面是剪贴板原文，不该一直躺着。 */
    private const val KEEP_ASIDE_MS = 30L * 24 * 60 * 60 * 1000

    /** 什么也不做。系统默认的那个会把坏了的库直接删掉。 */
    val KEEP_FILE = DatabaseErrorHandler { }

    /** 救回了 [records] 条；[aside] 是没能全抄出来时留在旁边的原件。 */
    data class Result(val records: Int, val aside: File? = null)

    private class Rebuilt(val records: Int, val complete: Boolean)

    /** 测试专用钩子：模拟在暂存旧 WAL 后、切换主库前发生进程中断或磁盘异常。 */
    internal var beforeReplaceHookForTest: ((stage: String) -> Unit)? = null

    /**
     * 库是好的、不存在、说不准（被占用之类）时返回 null，文件不动。坏了就换成救出来的新库；
     * 救不了（结构读不出、存储满了）时把原件挪到旁边，让 Room 建新库，不留给系统去删。
     */
    fun repair(file: File, now: Long = System.currentTimeMillis(), maxReads: Int = MAX_READS): Result? {
        val source = File(file.path + ".salvage")
        val rebuilt = File(file.path + ".rebuilt")
        val ready = File(file.path + ".rebuilt.ready")
        val stash = File(file.path + ".replacing")
        // 只清未完成的半成品副本；已落盘校验过的 ready 与暂存的旧 WAL 先恢复或续装，绝不误删。
        removeAll(source)
        removeAll(rebuilt)
        removeOldAsides(file, now)
        if (ready.isFile) {
            if (!damaged(ready)) {
                return if (installReady(ready, file, stash)) Result(countSavedRecords(file), null) else null
            }
            restoreStashedSides(file, stash)
            removeAll(ready)
            removeAll(stash)
        } else {
            restoreStashedSides(file, stash)
            removeAll(stash)
        }
        if (!file.isFile || !damaged(file)) return null
        try {
            val done = runCatching {
                // 只在副本上读：补长度、并日志都会改文件，没救成时原来那份要一字不动。
                file.copyTo(source)
                for (suffix in listOf("-wal", "-journal")) {
                    File(file.path + suffix).takeIf { it.isFile }?.copyTo(File(source.path + suffix))
                }
                padToDeclaredSize(source)
                rebuild(source, rebuilt, maxReads)?.takeIf { !damaged(rebuilt) }
                    ?.also { RandomAccessFile(rebuilt, "rw").use { raf -> raf.fd.sync() } }
            }.getOrNull() ?: return Result(0, setAside(file, now, ::replaceFile))
            if (!replaceFile(rebuilt, ready)) return null
            // 一条没有，或者没来得及全试一遍：原件另留一份。
            val aside = if (done.complete && done.records > 0) null else setAside(file, now) { from, to ->
                runCatching { from.copyTo(to, overwrite = true) }.isSuccess
            }
            return if (installReady(ready, file, stash)) Result(done.records, aside) else null
        } finally {
            removeAll(source)
            removeAll(rebuilt)
        }
    }

    private fun installReady(ready: File, file: File, stash: File): Boolean {
        for (suffix in SIDE_FILES) {
            val side = File(file.path + suffix)
            val backup = File(stash.path + suffix)
            if (side.isFile && !replaceFile(side, backup)) {
                restoreStashedSides(file, stash)
                return false
            }
        }
        beforeReplaceHookForTest?.invoke("after_side_stash")
        return if (replaceFile(ready, file)) {
            removeAll(stash)
            removeAll(ready)
            true
        } else {
            restoreStashedSides(file, stash)
            false
        }
    }

    private fun restoreStashedSides(file: File, stash: File) {
        for (suffix in SIDE_FILES) {
            val st = File(stash.path + suffix)
            val dst = File(file.path + suffix)
            if (st.isFile && !dst.isFile) replaceFile(st, dst)
        }
    }

    private fun countSavedRecords(file: File): Int = runCatching {
        SQLiteDatabase.openDatabase(
            file.path,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            KEEP_FILE,
        ).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        }
    }.getOrDefault(0)

    private fun replaceFile(from: File, to: File): Boolean = runCatching {
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        true
    }.getOrDefault(false)

    private fun removeAll(file: File) {
        file.delete()
        SIDE_FILES.forEach { File(file.path + it).delete() }
    }

    private fun setAside(file: File, now: Long, move: (File, File) -> Boolean): File? {
        val aside = File("${file.path}.damaged-$now.kept")
        if (!move(file, aside)) return null
        for (suffix in SIDE_FILES) File(file.path + suffix).takeIf { it.isFile }?.let { move(it, File(aside.path + suffix)) }
        return aside
    }

    private fun removeOldAsides(file: File, now: Long) {
        val prefix = "${file.name}.damaged-"
        file.parentFile?.listFiles().orEmpty().forEach {
            val time = if (it.name.startsWith(prefix)) it.name.removePrefix(prefix).substringBefore('.').toLongOrNull() else null
            if (time != null && now - time > KEEP_ASIDE_MS) it.delete()
        }
    }

    /**
     * 只有明确读到「坏了」才算坏；打不开、被占用不算。
     * NO_LOCALIZED_COLLATORS：不加的话系统打开时先读 android_metadata，只坏了那一页就整个打不开。
     */
    private fun damaged(file: File): Boolean = try {
        openExisting(file).use { db ->
            db.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) != "ok" }
        }
    } catch (_: SQLiteDatabaseCorruptException) {
        true
    } catch (_: SQLiteException) {
        false
    }

    private fun openExisting(file: File): SQLiteDatabase = SQLiteDatabase.openDatabase(file.path, null,
        SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS, KEEP_FILE)

    /** 只剩前一半的文件，SQLite 一看长度不够就整个不读；补上零，前面好的那些页就读得出来。 */
    private fun padToDeclaredSize(file: File) = RandomAccessFile(file, "rw").use { raf ->
        if (raf.length() < 100) return@use
        raf.seek(16)
        val pageSize = raf.readUnsignedShort().let { if (it == 1) 65536 else it }
        raf.seek(28)
        val declared = pageSize.toLong() * (raf.readInt().toLong() and 0xffffffffL)
        if (pageSize >= 512 && declared > raf.length() && declared <= MAX_PADDED_BYTES) raf.setLength(declared)
    }

    private class Item(val table: Boolean, val name: String, val sql: String)

    /** 抄进 [target]；结构读不出、没有剪贴板那张表时返回 null。存储满了这类错误照抛，不当成记录坏了。 */
    private fun rebuild(source: File, target: File, maxReads: Int): Rebuilt? {
        val items = ArrayList<Item>()
        val version = openExisting(source).use { db ->
            db.rawQuery("SELECT type, name, sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%'" +
                " AND name <> 'android_metadata' AND type IN ('table', 'index')", null).use {
                while (it.moveToNext()) items += Item(it.getString(0) == "table", it.getString(1), it.getString(2))
            }
            db.version
        }
        if (items.none { it.table && it.name == TABLE }) return null
        return SQLiteDatabase.openDatabase(target.path, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, KEEP_FILE).use { db ->
            // 写完由调用方统一落盘；中途断电只是白做，原来那份还在。
            db.execSQL("PRAGMA synchronous=OFF")
            items.filter { it.table }.forEach { db.execSQL(it.sql) }
            db.execSQL("ATTACH DATABASE '${source.path.replace("'", "''")}' AS damaged")
            for (item in items.filter { it.table && it.name != TABLE }) {
                val name = "\"${item.name.replace("\"", "\"\"")}\""
                val copied = copied { db.execSQL("INSERT INTO main.$name SELECT * FROM damaged.$name") }
                if (!copied && item.name == ROOM_TABLE) db.execSQL("DROP TABLE main.$name")
            }
            val complete = copyRecords(db, maxReads)
            db.execSQL("DETACH DATABASE damaged")
            trimLostTails(db)
            items.filter { !it.table }.forEach { db.execSQL(it.sql) }
            db.version = version
            Rebuilt(db.rawQuery("SELECT count(*) FROM $TABLE", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }, complete)
        }
    }

    /**
     * 一段抄不动就对半分开再抄，直到只剩坏的那一条。知道最大编号时从新的往旧的抄。
     * 返回是不是每一段都试过了。
     */
    private fun copyRecords(db: SQLiteDatabase, maxReads: Int): Boolean {
        val newest = newestId(db)
        val ranges = ArrayDeque<LongRange>()
        ranges.addLast(1L..(newest ?: (1L shl 40)))
        var reads = 0
        while (ranges.isNotEmpty() && reads++ < maxReads) {
            val range = ranges.removeLast()
            if (range.isEmpty()) continue
            val done = copied {
                db.execSQL("INSERT INTO main.$TABLE SELECT * FROM damaged.$TABLE WHERE id BETWEEN ? AND ?",
                    arrayOf<Any>(range.first, range.last))
            }
            if (done || range.first == range.last) continue
            val middle = range.first + (range.last - range.first) / 2
            val older = range.first..middle
            val newer = middle + 1..range.last
            if (newest != null) { ranges.addLast(older); ranges.addLast(newer) }
            else { ranges.addLast(newer); ranges.addLast(older) }
        }
        // 编号接着原来的往下发：坏掉的那几条的编号给了新记录，分组设置会认错。
        if (newest != null) {
            db.execSQL("DELETE FROM main.sqlite_sequence WHERE name = '$TABLE'")
            db.execSQL("INSERT INTO main.sqlite_sequence(name, seq) VALUES('$TABLE', ?)", arrayOf<Any>(newest))
        }
        return ranges.isEmpty()
    }

    private fun newestId(db: SQLiteDatabase): Long? =
        listOf("SELECT seq FROM damaged.sqlite_sequence WHERE name = '$TABLE'", "SELECT max(id) FROM damaged.$TABLE")
            .firstNotNullOfOrNull { sql ->
                try {
                    db.rawQuery(sql, null).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
                } catch (_: SQLiteDatabaseCorruptException) {
                    null
                }
            }

    /**
     * 很长的一条只坏了最后一页时，SQLite 照样读得出，坏的那段全是零：文字留下前面好的，
     * 排在文字后面的编码、搜索用的首字母清空，时间用前一条的（时间是零会最先被当成旧记录清掉）。
     * 敏感、固定这些真假标记存在记录开头，不受影响。文字中间本来就有零字符的不动。
     */
    private fun trimLostTails(db: SQLiteDatabase) {
        val columns = db.rawQuery("PRAGMA table_info($TABLE)", null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(1)) }
        }
        val cut = LinkedHashMap<Long, String>()
        db.rawQuery("SELECT id, CAST(text AS BLOB) FROM $TABLE WHERE instr(text, char(0)) > 0", null).use {
            while (it.moveToNext()) textBeforeZeros(it.getBlob(1))?.let { left -> cut[it.getLong(0)] = left }
        }
        val lostToo = LinkedHashSet(cut.keys)
        for (column in listOf("code", "searchKey").filter { it in columns }) {
            db.rawQuery("SELECT id FROM $TABLE WHERE instr($column, char(0)) > 0", null).use { while (it.moveToNext()) lostToo += it.getLong(0) }
            db.execSQL("UPDATE $TABLE SET $column = '' WHERE instr($column, char(0)) > 0")
        }
        for ((id, text) in cut) {
            if (text.isBlank()) db.execSQL("DELETE FROM $TABLE WHERE id = ?", arrayOf<Any>(id))
            else db.execSQL("UPDATE $TABLE SET text = ? WHERE id = ?", arrayOf<Any>(text, id))
        }
        for (id in lostToo) {
            db.execSQL("UPDATE $TABLE SET timestamp = coalesce((SELECT o.timestamp FROM $TABLE o WHERE o.id < ? AND o.timestamp > 0" +
                " ORDER BY o.id DESC LIMIT 1), 0) WHERE id = ? AND timestamp = 0", arrayOf<Any>(id, id))
        }
    }

    /** 末尾一串零之前的文字；断在一个字的几个字节中间时，那个字不要（硬解码会变成别的字）。末尾没有零时返回 null。 */
    internal fun textBeforeZeros(bytes: ByteArray): String? {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0.toByte()) end--
        if (end == bytes.size) return null
        var lead = end - 1
        while (lead > 0 && end - lead < 4 && bytes[lead].toInt() and 0xC0 == 0x80) lead--
        if (lead >= 0) {
            val first = bytes[lead].toInt() and 0xFF
            val needed = when { first >= 0xF0 -> 4; first >= 0xE0 -> 3; first >= 0xC0 -> 2; else -> 1 }
            if (end - lead < needed) end = lead
        }
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    /** 只有读到坏页、坏出来的值不合规矩才算这段抄不动；存储满了、读写出错要让整件事停下来。 */
    private inline fun copied(copy: () -> Unit): Boolean = try {
        copy()
        true
    } catch (_: SQLiteDatabaseCorruptException) {
        false
    } catch (_: SQLiteConstraintException) {
        false
    }
}

/** 第一次打开库之前先跑一遍 [beforeFirstOpen]。Room 在后台线程里打开库，查库、救库都不占启动那一下。 */
internal class CheckedSQLiteDriver(
    private val delegate: SQLiteDriver,
    private val beforeFirstOpen: (File) -> Unit,
) : SQLiteDriver by delegate {
    private var checked = false

    override fun open(fileName: String): SQLiteConnection {
        synchronized(this) {
            if (!checked) {
                checked = true
                beforeFirstOpen(File(fileName))
            }
        }
        return delegate.open(fileName)
    }
}
