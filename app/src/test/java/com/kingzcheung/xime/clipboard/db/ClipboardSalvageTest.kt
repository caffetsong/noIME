package com.kingzcheung.xime.clipboard.db

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** 剪贴板库坏了一部分：读得出的记录都要留下，一个字不变；以前系统一发现坏就删掉整个库。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class ClipboardSalvageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClipboardDatabase>()
    private val file: File = context.getDatabasePath("salvage.db")

    @After fun close() = opened.forEach { it.close() }

    private fun open(repair: Boolean = true): ClipboardDatabase {
        val driver = AndroidSQLiteDriver()
        return Room.databaseBuilder<ClipboardDatabase>(context, file.name)
            .setDriver(if (repair) CheckedSQLiteDriver(driver) { ClipboardSalvage.repair(it) } else driver)
            .setQueryCoroutineContext(Dispatchers.IO).build().also { opened += it }
    }

    private fun records() = (1..400).map {
        ClipboardEntry(text = "第 $it 条 " + "记录内容".repeat(it % 40), timestamp = 1_000L + it, isPinned = it % 50 == 0,
            sensitive = it % 70 == 0, grouped = it % 90 == 0, code = if (it % 50 == 0) "m$it" else "")
    }

    /** 写好 400 条再关掉，返回写进去的样子。 */
    private fun filled(): Map<Long, ClipboardEntry> = runBlocking {
        val db = open(repair = false)
        records().forEach { db.clipboardDao().insert(it) }
        val all = db.clipboardDao().observeAll().first().associateBy { it.id }
        db.close()
        opened.clear()
        // 日志并进主文件，下面弄坏的才是真正存着记录的地方。
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
            .use { raw -> raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        assertEquals(400, all.size)
        all
    }

    private fun readBack() = runBlocking { open().clipboardDao().observeAll().first().associateBy { it.id } }

    private fun assertOnlyOriginals(before: Map<Long, ClipboardEntry>, after: Map<Long, ClipboardEntry>) =
        after.forEach { (id, entry) -> assertEquals(before[id], entry) }

    @Test
    fun `the readable half survives when the other half was never written`() {
        val before = filled()
        RandomAccessFile(file, "rw").use { val size = it.length(); it.setLength(size / 2); it.setLength(size) }
        val after = readBack()
        assertTrue("${after.size}", after.size in 40..399)
        assertOnlyOriginals(before, after)
    }

    @Test
    fun `a file cut in half keeps what is left`() {
        val before = filled()
        RandomAccessFile(file, "rw").use { it.setLength(it.length() / 2) }
        val after = readBack()
        assertTrue("${after.size}", after.size in 40..399)
        assertOnlyOriginals(before, after)
    }

    @Test
    fun `one bad page loses only its own records, and new ones can be written`() {
        val before = filled()
        // 从后往前找一页装着记录的叶子（类型 13），清零。
        val page = file.readBytes().let { bytes -> (bytes.size / 4096 - 1 downTo 1).first { bytes[it * 4096].toInt() == 13 } }
        RandomAccessFile(file, "rw").use { it.seek(page * 4096L); it.write(ByteArray(4096)) }
        val after = readBack()
        assertTrue("${after.size}", after.size in 300..399)
        assertOnlyOriginals(before, after)
        runBlocking {
            val dao = opened.last().clipboardDao()
            assertTrue(dao.insert(ClipboardEntry(text = "坏了以后新复制的")) > after.keys.max())
            assertNotNull(dao.findSameText("坏了以后新复制的"))
        }
        assertEquals(emptyList<String>(), file.parentFile!!.list()!!.filter { ".salvage" in it || ".rebuilt" in it })
    }

    @Test
    fun `a healthy database is not touched`() {
        val before = filled()
        val bytes = file.readBytes()
        assertNull(ClipboardSalvage.repair(file))
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(before, readBack())
    }

    /** 第一页坏了救不了，原件要真的留得下：以前读版本号那一下，或者 Room 一打开，系统就把文件删了。 */
    @Test
    fun `a database with a bad first page is set aside whole, and a new one opens`() {
        for (junk in listOf<Byte>(7, 0)) {
            file.delete()
            filled()
            RandomAccessFile(file, "rw").use { it.write(ByteArray(4096) { junk }) }
            val bytes = file.readBytes()
            val result = ClipboardSalvage.repair(file, now = 1_000L + junk)
            assertEquals(0, result!!.records)
            assertArrayEquals(bytes, result.aside!!.readBytes())
            assertTrue(!file.exists())
            assertEquals(emptyMap<Long, ClipboardEntry>(), readBack())
            opened.removeAt(opened.lastIndex).close()
        }
    }

    @Test
    fun `reading the version of a bad file does not delete it`() {
        filled()
        RandomAccessFile(file, "rw").use { it.write(ByteArray(4096) { 7 }) }
        val bytes = file.readBytes()
        val aside = ClipboardDatabase.setAsideNewerDatabase(file, ClipboardDatabase.VERSION, now = 5)
        assertArrayEquals(bytes, aside!!.readBytes())
    }

    @Test
    fun `an unfinished rescue keeps the original too`() {
        filled()
        RandomAccessFile(file, "rw").use { val size = it.length(); it.setLength(size / 2); it.setLength(size) }
        val bytes = file.readBytes()
        val result = ClipboardSalvage.repair(file, maxReads = 3)
        assertArrayEquals(bytes, result!!.aside!!.readBytes())
    }

    @Test
    fun `numbers go on from where they were`() {
        val before = filled()
        // 最新那一页坏了：丢掉的编号不再发给新记录。
        val page = file.readBytes().let { bytes -> (bytes.size / 4096 - 1 downTo 1).first { bytes[it * 4096].toInt() == 13 } }
        RandomAccessFile(file, "rw").use { it.seek(page * 4096L); it.write(ByteArray(4096)) }
        runBlocking { assertEquals(before.keys.max() + 1, open().clipboardDao().insert(ClipboardEntry(text = "新的"))) }
    }

    /** 几千字的一条，最后一页没落盘：前面的字留下，标记不变，时间不变成零。 */
    @Test
    fun `a long record that lost its last page keeps the text before it`() {
        val long = (0 until 6000).joinToString("") { (0x4e00 + it).toChar().toString() }
        val id = runBlocking {
            val db = open(repair = false)
            db.clipboardDao().insert(ClipboardEntry(text = "前一条", timestamp = 900))
            db.clipboardDao().insert(ClipboardEntry(text = "a\u0000b", timestamp = 950))
            db.clipboardDao().insert(ClipboardEntry(text = long, timestamp = 123_456_789_000, isPinned = true, sensitive = true, code = "dz"))
                .also { db.close(); opened.clear() }
        }
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
            .use { raw -> raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        val bytes = file.readBytes()
        // 记录那条溢出链的最后一页：开头四个字节是零、装着「dz」。再弄坏索引的一页，让整个库算坏的。
        val pages = bytes.size / 4096
        fun at(page: Int) = bytes.copyOfRange(page * 4096, page * 4096 + 4096)
        val tail = (1 until pages).first { p -> at(p).let { it.take(4).all { b -> b == 0.toByte() } && String(it, Charsets.ISO_8859_1).contains("dz") } }
        val index = (1 until pages).first { p -> at(p)[0].toInt() == 10 }
        RandomAccessFile(file, "rw").use { raf -> listOf(tail, index).forEach { raf.seek(it * 4096L); raf.write(ByteArray(4096)) } }
        val after = readBack()
        val saved = after.getValue(id)
        assertTrue("${saved.text.length}", saved.text.length in 3000 until 6000 && long.startsWith(saved.text))
        assertTrue(saved.isPinned && saved.sensitive)
        assertEquals("", saved.code)
        assertEquals(950L, saved.timestamp)
        assertEquals("a\u0000b", after.values.first { it.timestamp == 950L && it.id != id }.text)
    }

    @Test
    fun `text is cut between characters, never inside one`() {
        val text = "ab中文é😀"
        val bytes = text.toByteArray()
        for (kept in 0..bytes.size) {
            val left = ClipboardSalvage.textBeforeZeros(bytes.copyOf(kept) + ByteArray(9))!!
            assertTrue("$kept: $left", text.startsWith(left) && left.toByteArray().size in kept - 3..kept)
        }
        assertEquals(text, ClipboardSalvage.textBeforeZeros(bytes + ByteArray(1)))
        assertNull(ClipboardSalvage.textBeforeZeros(bytes))
    }

    @Test
    fun `leftovers and old copies are removed even when the database is fine`() {
        filled()
        val dir = file.parentFile!!
        val day = 24L * 60 * 60 * 1000
        File(dir, "${file.name}.salvage").writeText("copy")
        File(dir, "${file.name}.damaged-${10 * day}.kept").writeText("old")
        File(dir, "${file.name}.damaged-${35 * day}.kept").writeText("recent")
        assertNull(ClipboardSalvage.repair(file, now = 41 * day))
        assertEquals(listOf("${file.name}.damaged-${35 * day}.kept"), dir.list()!!.filter { it.endsWith(".kept") || it.endsWith(".salvage") })
    }

    @Test
    fun `wal-only records survive interruption after side files are stashed`() {
        val base = filled()
        // 再写入 6 条仅停留在 WAL、未 checkpoint 进主文件的记录，并在关闭连接触发自动 checkpoint 前抓取真实崩溃现场快照
        val walTexts = (1..6).map { "仅在WAL中_$it" }
        var uncheckpointedDb = ByteArray(0)
        var uncheckpointedWal = ByteArray(0)
        android.database.sqlite.SQLiteDatabase.openDatabase(
            file.path,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE or android.database.sqlite.SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
        ).use { raw ->
            raw.rawQuery("PRAGMA wal_autocheckpoint=0", null).use { it.moveToFirst() }
            walTexts.forEachIndexed { idx, txt ->
                raw.execSQL(
                    "INSERT INTO clipboard_entries (text, timestamp, isPinned, sensitive, grouped, code) VALUES (?, ?, 0, 0, 0, '')",
                    arrayOf<Any>(txt, 900_000L + idx),
                )
            }
            uncheckpointedDb = file.readBytes()
            uncheckpointedWal = File(file.path + "-wal").readBytes()
        }
        file.writeBytes(uncheckpointedDb)
        File(file.path + "-wal").writeBytes(uncheckpointedWal)
        assertTrue("WAL 文件必须真实存在", File(file.path + "-wal").length() > 0L)
        // 损坏主库前部一页仅含早期记录、未被本次追加 WAL 覆盖的表叶子页（类型 13）
        val earlyLeafPage = file.readBytes().let { bytes -> (1 until bytes.size / 4096).first { bytes[it * 4096].toInt() == 13 } }
        RandomAccessFile(file, "rw").use { it.seek(earlyLeafPage * 4096L); it.write(ByteArray(4096)) }

        try {
            // 模拟在旧 WAL 已被挪走暂存、主库尚未替换完成的瞬间发生进程中断
            ClipboardSalvage.beforeReplaceHookForTest = { stage ->
                if (stage == "after_side_stash") throw RuntimeException("simulated crash right after WAL stash")
            }
            val crashed = runCatching { ClipboardSalvage.repair(file) }
            assertTrue(crashed.isFailure)
            assertTrue("就绪新库必须保留供下次启动续装", File(file.path + ".rebuilt.ready").isFile)
        } finally {
            ClipboardSalvage.beforeReplaceHookForTest = null
        }

        // 下次启动再次执行 repair：必须无缝完成替换并完整保留全部 6 条 WAL 独有记录及未损坏页的原有记录
        val recovered = readBack()
        assertTrue("recovered=${recovered.size}", recovered.size in 300..(base.size + walTexts.size))
        val recoveredTexts = recovered.values.map { it.text }.toSet()
        walTexts.forEach { assertTrue("WAL 独有记录不得丢失: $it", it in recoveredTexts) }
        assertEquals(
            emptyList<String>(),
            file.parentFile!!.list()!!.filter { ".salvage" in it || ".rebuilt" in it || ".replacing" in it },
        )
    }
}
