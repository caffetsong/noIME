package com.kingzcheung.xime.settings

import java.io.File
import java.io.InputStream

/**
 * 分享图片进来当键盘背景（MainActivity 分享入口）时的上限（#1038）：一张最多 [MAX_FILE_BYTES]，
 * rime/themes 里分享进来的 custom_* 图加起来最多 [MAX_TOTAL_BYTES]。超了不写，写了一半的删掉，
 * 不让一个大文件或反复分享把应用存储吃满。
 */
internal object ThemeImageImport {
    const val MAX_FILE_BYTES = 30L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 200L * 1024 * 1024
    const val PREFIX = "custom_"

    /** 分享进来的背景图已经占了多少。 */
    fun usedBytes(themesDir: File): Long =
        themesDir.listFiles()?.filter { it.isFile && it.name.startsWith(PREFIX) }?.sumOf { it.length() } ?: 0L

    /** 这次最多能写多少：单张上限和剩余配额里小的那个；≤0 就是满了。 */
    fun room(themesDir: File): Long = minOf(MAX_FILE_BYTES, MAX_TOTAL_BYTES - usedBytes(themesDir))

    /** 最多复制 [limit] 字节到 [target]。超了返回 false，并删掉写了一半的文件。 */
    fun copyBounded(input: InputStream, target: File, limit: Long): Boolean {
        if (limit <= 0) return false
        var total = 0L
        val ok = target.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) return@use false
                out.write(buf, 0, n)
            }
            true
        }
        if (!ok) target.delete()
        return ok
    }
}
