package com.kingzcheung.xime.settings

import android.content.Context
import com.kingzcheung.xime.rime.RimeEngine
import kotlinx.serialization.Serializable
import java.io.File

/** Rime sync snapshots only. Never accept an archive path, LevelDB files or an arbitrary target name. */
@Serializable
internal data class PortableUserDb(val name: String, val snapshot: String) {
    companion object {
        // Same code systems as the desktop Android ZIP importer. Multiple pinyin layouts share one DB.
        private val phoneNames = mapOf(
            "cyime" to "rime_ice", "wubi86" to "wubi86",
            "cyime_cangjie" to "cyime_cangjie", "cyime_quick" to "cyime_quick",
        )
        private val validName = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")
        // t= 后面允许任意个「小写字母=非负数」：引擎给记录加过 l=（长期用量，#1156）和 r=（这组按键上最近的选择，
        // 2026-12-20），每加一个这里不认就导不出选词记录。值仍然逐个检查。
        private val value = Regex("""c=(-?[0-9]+)(?: d=([0-9.eE+\-]+) t=([0-9]+)((?: [a-z]=[0-9.eE+\-]+)*))?""")
        private fun target(name: String) = if (name == "rime_ice") name else phoneNames[name]
        private const val INVALID = "选词记录无效，词库名称不符、重复或内容损坏"
        private const val NAME = "#@/db_name\t"
        private const val TYPE = "#@/db_type\t"
        private const val TICK = "#@/tick\t"
        // l= 以后加的字段另起一行跟在那条记录后面（「#+ r=15.7」）：1.16.13 及以前只认到 l=，看见别的就把整份备份当成坏的，
        // 短语、设置也一起导不进；# 开头的行它们会跳过。
        private const val MORE = "#+"
        private val moreFields = Regex("""(?: [a-z]=[0-9.eE+\-]+)+""")
        // 五笔、仓颉、速成自动造的词组，引擎（unity_table_encoder.cc）在编码前加这个标记。
        private const val ENCODED = "\u007Fenc\u001F"

        /** `编码<TAB>词<TAB>c=次数 d=… t=…`，后面可以再跟 l=、r= 这类字段；引擎自己会写出来的样子。 */
        private fun validRow(line: String): Boolean {
            val fields = line.split('\t', limit = 4)
            if (fields.size != 3 || fields[1].isEmpty()) return false
            val code = fields[0].removePrefix(ENCODED)
            if (code.isBlank() || code.any { it.isISOControl() }) return false
            val (count, weight, time, more) = (value.matchEntire(fields[2]) ?: return false).destructured
            fun amount(text: String) = text.toDoubleOrNull()?.let { it.isFinite() && it >= 0 } == true
            return count.toIntOrNull()?.let { it != Int.MIN_VALUE } == true &&
                (weight.isEmpty() || amount(weight) && time.toLongOrNull() != null &&
                    more.split(' ').all { it.isEmpty() || amount(it.substring(2)) })
        }

        /** 导出用：把 l= 以后的字段挪到下一行，旧版本也读得了这份备份。 */
        internal fun forOlderVersions(snapshot: String): String = buildString(snapshot.length + snapshot.length / 16) {
            for (line in snapshot.removeSuffix("\n").splitToSequence('\n')) {
                val fields = line.substringAfterLast('\t')
                val more = if (line.startsWith('#')) "" else value.matchEntire(fields)?.groupValues?.get(4).orEmpty()
                val known = if (more.startsWith(" l=")) more.indexOf(' ', 1).let { if (it < 0) more.length else it } else 0
                append(line, 0, line.length - (more.length - known)).append('\n')
                if (known < more.length) append(MORE).append(more, known, more.length).append('\n')
            }
        }

        /** 导入用：[forOlderVersions] 挪出去的字段接回那条记录后面，引擎照常读。 */
        internal fun withNewFields(snapshot: String): String = if ("\n$MORE" !in snapshot) snapshot
            else snapshot.replace("\r\n", "\n").replace("\n$MORE ", " ")

        /** 导出用：读不懂的行（文件损坏、字符残缺）只跳过那一行，不让一行坏的把整份备份挡掉。返回跳过的行数。 */
        internal fun readable(snapshot: String): Pair<String, Int> {
            var skipped = 0
            val text = buildString(snapshot.length) {
                for (line in snapshot.removeSuffix("\n").splitToSequence('\n')) {
                    if (line.startsWith('#') || validRow(line) && line.none { it == '\uFFFD' || it == '\r' || it == '\u0000' || it == '\u001a' })
                        append(line).append('\n')
                    else skipped++
                }
            }
            return text to skipped
        }

        fun validate(records: List<PortableUserDb>): List<PortableUserDb> {
            require(records.size <= 64) { INVALID }
            val seen = hashSetOf<String>()
            return records.filter { (name, snapshot) ->
                require(validName.matches(name) && ".userdb" !in name && seen.add(name.lowercase()) &&
                    snapshot.startsWith("# Rime user dictionary") && '\u0000' !in snapshot && '\u001a' !in snapshot) { INVALID }
                val supported = target(name) != null
                if (name == "rime_ice") require(seen.add("cyime")) { INVALID }
                var named = false
                var typed = false
                var tick = false
                var data = false
                var afterRow = false
                for (raw in snapshot.splitToSequence('\n')) {
                    val line = raw.removeSuffix("\r")
                    require('\r' !in line) { INVALID }
                    when {
                        line.startsWith(NAME) -> {
                            val db = line.removePrefix(NAME)
                            require(!named && !data && (db == name || db == "$name.userdb" || db == "$name.userdb.txt")) { INVALID }
                            named = true
                        }
                        line.startsWith("# no comment") -> require(named && !supported) { INVALID }
                        !supported || line.isEmpty() -> Unit
                        line.startsWith(TYPE) -> {
                            require(!typed && !data && line == TYPE + "userdb") { INVALID }
                            typed = true
                        }
                        line.startsWith(TICK) -> {
                            require(!tick && !data && line.removePrefix(TICK).toLongOrNull()?.let { it >= 0 } == true) { INVALID }
                            tick = true
                        }
                        line.startsWith(MORE) -> require(afterRow && moreFields.matches(line.removePrefix(MORE)) &&
                            line.split(' ').drop(1).all { field -> field.substring(2).toDoubleOrNull()?.let { it.isFinite() && it >= 0 } == true }) { INVALID }
                        line.startsWith('#') -> Unit
                        else -> {
                            data = true
                            require(validRow(line)) { INVALID }
                        }
                    }
                    afterRow = line.isNotEmpty() && !line.startsWith('#')
                }
                require(named) { INVALID }
                supported
            }
        }

        data class Export(val records: List<PortableUserDb>, val skipped: Int)

        fun export(context: Context): Export {
            val root = SchemaManager.getRimeDir(context)
            val existing = phoneNames.filterValues { File(root, "$it.userdb").isDirectory }
            if (existing.isEmpty()) return Export(emptyList(), 0)
            val result = mutableListOf<PortableUserDb>()
            var remaining = PortableBackup.MAX_BYTES
            var skipped = 0
            RimeEngine.getInstance().withClosedUserData("正在导出选词记录…") {
                runCatching {
                    for ((wire, local) in existing) {
                        val bytes = checkNotNull(PortableUserDbBridge.read(root.path, local, wire, remaining)) {
                            "选词记录导出失败，请检查词库是否被占用或超过 32 MB"
                        }
                        remaining -= bytes.size
                        val (text, dropped) = readable(bytes.decodeToString())
                        skipped += dropped
                        result += PortableUserDb(wire, forOlderVersions(text))
                    }
                }
            }.getOrThrow()
            return Export(validate(result), skipped)
        }

        fun merge(context: Context, records: List<PortableUserDb>) {
            val incoming = validate(records)
            if (incoming.isEmpty()) return
            val root = SchemaManager.getRimeDir(context)
            RimeEngine.getInstance().withClosedUserData("正在合并选词记录…") {
                runCatching {
                    check(root.isDirectory || root.mkdirs()) { "无法创建词库目录" }
                    for ((wire, snapshot) in incoming) {
                        check(PortableUserDbBridge.merge(root.path, checkNotNull(target(wire)), withNewFields(snapshot))) {
                            "选词记录合并失败，请检查词库或剩余空间后重试"
                        }
                    }
                }
            }.getOrThrow()
        }
    }
}

// RimeEngine loads the library before granting exclusive access to the closed databases.
@androidx.annotation.Keep
private object PortableUserDbBridge {
    external fun read(root: String, local: String, wire: String, limit: Int): ByteArray?
    external fun merge(root: String, local: String, snapshot: String): Boolean
}
