package com.kingzcheung.xime.settings

import java.io.File

/**
 * 删掉的现算整句（2026-12-12「实体键盘错长句删不掉」）：引擎现拼的整句（rime Sentence，两个词以上）不在词库也没有学习记录，
 * 删它以前什么都改不了，同一串编码再打还是它排第一。删的时候把「编码<TAB>整句」记在 Rime 用户目录这个文件里，
 * 引擎（jni/librime_jni/sentence_block.h、candidate_pins.cc）同一串编码下把这条整句挪到第 6 个别的候选后面，不删；
 * 用户手选上屏一次就去掉这一行，回到原位。编码是候选盖住的那段输入去掉 ' 和空格（九键就是数字），最新的在最后，最多 [MAX_LINES] 行。
 * 只有这里写这个文件；跟用户词一起进备份（BackupManager），撤销删除时整份放回（RimeEngine.ForgetSnapshot）。
 */
object SentenceBlockList {
    const val FILE_NAME = "cyime_sentence_block.txt"
    internal const val MAX_LINES = 2000
    private const val MAX_CODE = 64
    private const val MAX_TEXT = 256

    /** 和引擎一样去掉分隔符：ni'hao、ni hao 都是 nihao。 */
    fun normalizeCode(input: String): String = input.filter { it != '\'' && it != ' ' }

    private fun valid(code: String, text: String): Boolean =
        code.isNotEmpty() && code.length <= MAX_CODE && text.isNotEmpty() && text.length <= MAX_TEXT &&
            code.none { it == '\t' || it == '\r' || it == '\n' } && text.none { it == '\t' || it == '\r' || it == '\n' }

    /** 记下：同一行已有的挪到最后（不重复），超过 [MAX_LINES] 丢最早的。 */
    @Synchronized
    fun block(rimeDir: File, code: String, text: String): Boolean {
        val key = normalizeCode(code)
        if (!valid(key, text)) return false
        val file = File(rimeDir, FILE_NAME)
        val line = "$key\t$text"
        return runCatching {
            val lines = read(file).filter { it != line }
            write(file, (lines + line).takeLast(MAX_LINES))
            true
        }.getOrDefault(false)
    }

    /** 去掉一行；没有这一行时 false。 */
    @Synchronized
    fun unblock(rimeDir: File, code: String, text: String): Boolean {
        val line = "${normalizeCode(code)}\t$text"
        val file = File(rimeDir, FILE_NAME)
        if (!file.isFile) return false
        return runCatching {
            val lines = read(file)
            val kept = lines.filter { it != line }
            if (kept.size == lines.size) return false
            write(file, kept)
            true
        }.getOrDefault(false)
    }

    /**
     * 上屏了一句：手选了被挪下去的整句，它这一行（不论编码）去掉。每次上屏都会问，
     * 所以先看内存里的整句集合（文件没变就不重读），没记过的直接返回。
     */
    @Synchronized
    fun unblockCommitted(rimeDir: File, text: String): Boolean {
        if (text.isEmpty()) return false
        val file = File(rimeDir, FILE_NAME)
        if (!file.isFile) return false
        val stamp = file.lastModified() to file.length()
        if (cachedPath != file.path || cachedStamp != stamp) {
            cachedTexts = runCatching { read(file).mapTo(HashSet()) { it.substringAfter('\t') } }.getOrDefault(emptySet())
            cachedPath = file.path
            cachedStamp = stamp
        }
        if (text !in cachedTexts) return false
        return runCatching {
            val lines = read(file)
            val kept = lines.filter { it.substringAfter('\t') != text }
            if (kept.size == lines.size) return false
            write(file, kept)
            true
        }.getOrDefault(false)
    }

    private var cachedPath = ""
    private var cachedStamp: Pair<Long, Long>? = null
    private var cachedTexts: Set<String> = emptySet()

    /** 文件里的有效行（编码<TAB>整句），# 注释、空行和坏行不要。 */
    internal fun read(file: File): List<String> {
        if (!file.isFile) return emptyList()
        return file.readLines(Charsets.UTF_8).map { it.trimEnd('\r') }.filter { line ->
            val tab = line.indexOf('\t')
            !line.startsWith("#") && tab > 0 && valid(line.substring(0, tab), line.substring(tab + 1))
        }
    }

    private fun write(file: File, lines: List<String>) {
        if (lines.isEmpty()) {
            file.delete()
            cachedStamp = null
            return
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(lines.joinToString("") { "$it\n" }, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) error("rename failed")
        }
        cachedStamp = null
    }
}
