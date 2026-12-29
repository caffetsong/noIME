package com.kingzcheung.xime.settings

import android.content.Context
import com.kingzcheung.xime.rime.RimePaths
import java.io.File
import java.io.RandomAccessFile

/** Rime 语法模型（.gram，万象等方案的 grammar/language 按文件名引用它）：认文件、说清楚谁会用到（#1249）。 */
object GrammarModelFile {
    /** librime-octagram 文件头：32 字节格式名、校验、词表大小（每项 4 字节）、词表相对这一格的位置。 */
    private const val FORMAT = "Rime::Grammar/"
    private const val SIZE_OFFSET = 36L
    private const val ARRAY_OFFSET = 40L
    private const val HEADER_BYTES = 44L

    fun isGrammar(name: String): Boolean = name.endsWith(".gram", ignoreCase = true)

    /** 引擎只认小写的 .gram：X.GRAM 存成 X.gram。 */
    fun storedName(name: String): String = if (isGrammar(name)) name.dropLast(".gram".length) + ".gram" else name

    /** 不能用的原因，能用返回 null。没下完的文件头是好的，要拿文件大小和头里写的比。 */
    fun problem(file: File): String? {
        val whole = file.length()
        if (whole < HEADER_BYTES) return "这个文件是空的，或者没有下载完"
        RandomAccessFile(file, "r").use { input ->
            val format = ByteArray(FORMAT.length).also(input::readFully)
            if (!format.contentEquals(FORMAT.toByteArray())) return "这不是 Rime 语法模型"
            input.seek(SIZE_OFFSET)
            val units = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
            val array = ARRAY_OFFSET + Integer.reverseBytes(input.readInt())
            if (units == 0L || array < HEADER_BYTES || array + units * 4 > whole) return "文件不完整，请重新下载"
        }
        return null
    }

    /** 开着的方案里，哪些引用了 [fileName]（看编译结果，补丁和 __include 都算；还没编译的看源文件）。返回方案名。 */
    fun usedBy(context: Context, fileName: String): List<String> {
        val model = fileName.dropLast(".gram".length)
        val build = RimePaths.activeBuild(context)
        val rime = SchemaManager.getRimeDir(context)
        return SchemaManager.getEnabledSchemas(context).filter { id ->
            val source = listOf(File(build, "$id.schema.yaml"), File(rime, "$id.schema.yaml")).firstOrNull { it.isFile }
            source != null && runCatching {
                val text = source.readText()
                // 装着整句模型的九键用整句模型，不读语法模型。
                !("ngram_model:" in text && File(rime, "t9_ngram.lm").isFile) &&
                    model in RimeDependencyResolver.scanSchemaRefs(text, null).grammarModels
            }.getOrDefault(false)
        }.map { SchemaManager.getSchemaDisplayName(context, it) ?: it }.distinct()
    }

    /** 导入成功后给用户看的话（带换行，页面用对话框显示）。没有方案用它时直说，免得以为已经变准了。 */
    fun importedMessage(fileName: String, usedBy: List<String>): String =
        if (usedBy.isEmpty()) "已导入语法模型「$fileName」。\n开着的方案都没有用到它：打开要用它的方案，或在方案里写 grammar/language: ${fileName.dropLast(".gram".length)}"
        else "已导入语法模型「$fileName」。\n用它的方案：${usedBy.joinToString("、")}。不用重启，接着打字就用上"
}
