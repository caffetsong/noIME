package com.kingzcheung.xime.model

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * 模型下载断点续传（A10，2026-12-14）。
 *
 * 为什么：几百 MB 的语音/整句模型下到一半断网、换线路、被系统杀掉或用户点了取消，以前都从 0 重下
 * （失败就 target.delete()，暂存目录每次随机名、finally 整个删掉）。现在下到一半的内容留在
 * models/.partial/ 里，下次接着下：
 * - 名字按文件的 sha256 起：几条线路是同一个文件，换线路也接着同一个 .part 下；没有 sha256 的老条目
 *   按地址起名，各线路各下各的，不把别处的内容拼进来（和 AppUpdater 一样的规矩）。
 * - 用 Range 请求续传；服务器回 206 时核对 Content-Range 的起点和总长，对不上就整份重下；
 *   回 200（不认 Range）就从头覆盖写。
 * - 下完照旧按 sha256 校验，不过就删掉 .part 重下。
 * - 两周没动过的 .part 自动清掉，不会一直占空间。
 */
internal class RangeResponse(
    val code: Int,
    /** Content-Range 头，没有时为 null。 */
    val contentRange: String?,
    /** 这次回应正文的长度，不知道时为 -1。 */
    val contentLength: Long,
    val body: InputStream,
)

internal object PartialDownloads {
    const val DIR = ".partial"
    const val SUFFIX = ".part"
    /** 多久没动的半截文件算没人要了。 */
    const val STALE_MS = 14L * 24 * 60 * 60 * 1000

    private val SHA256 = Regex("[0-9a-fA-F]{64}")

    /**
     * 一个文件下到一半时放在哪。[sha256] 有效时只按它起名（换线路也续同一份）；
     * 否则按 [url] 起名，只有同一条线路才接着下。
     */
    fun partialFile(modelsRoot: File, sha256: String, url: String): File {
        val key = sha256.trim().takeIf { SHA256.matches(it) }?.lowercase()
            ?: ("url-" + sha256Hex(url.toByteArray(Charsets.UTF_8)).take(40))
        return File(File(modelsRoot, DIR), key + SUFFIX)
    }

    /** 清掉 [STALE_MS] 没动过的 .part；[keep] 里的不动（正在下的）。 */
    fun prune(modelsRoot: File, nowMs: Long, keep: Set<File> = emptySet()) {
        val keepPaths = keep.map { it.absolutePath }.toSet()
        File(modelsRoot, DIR).listFiles()?.forEach { file ->
            if (file.absolutePath !in keepPaths && nowMs - file.lastModified() > STALE_MS) file.delete()
        }
    }

    /** 下完、校验通过的 .part 挪到 [target]；同一分区直接改名，不行再复制。 */
    fun promote(partial: File, target: File) {
        target.parentFile?.mkdirs()
        target.delete()
        if (partial.renameTo(target)) return
        partial.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        partial.delete()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** 服务器给的续传和我们手里的半截文件对不上：这份 .part 已删，下一次从头下。 */
internal class RangeMismatchException(message: String) : IOException(message)

/** 解析 `bytes 100-199/1000`；总长是 `*` 时 total 为 -1。格式不对返回 null。 */
internal fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
    val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").find(header ?: return null) ?: return null
    val (start, end, total) = match.destructured
    return Triple(start.toLong(), end.toLong(), if (total == "*") -1L else total.toLong())
}

/**
 * 从 [partial] 现有长度接着下这个文件。
 *
 * [expectedSize] 是清单里写的大小（不知道就填 0 或负数）。[open] 发请求：offset > 0 时要带
 * `Range: bytes=offset-`。[onBytes] 收到 (已有总字节, 文件总长或 -1, 本次新写字节)。
 * 返回本次新写进去的字节数，调用方据此判断这次有没有进展（有进展的失败不该算一次失败）。
 * 正文没收全时抛 IOException，但 .part 留着，下次接着下。
 */
internal fun resumeInto(
    partial: File,
    expectedSize: Long,
    open: (offset: Long) -> RangeResponse,
    onBytes: (downloaded: Long, total: Long, written: Long) -> Unit = { _, _, _ -> },
    checkCancelled: () -> Unit = {},
): Long {
    partial.parentFile?.mkdirs()
    var offset = if (partial.isFile) partial.length() else 0L
    if (expectedSize > 0 && offset > expectedSize) {
        partial.delete()
        offset = 0L
    }
    if (expectedSize > 0 && offset == expectedSize) return 0L // 上次已下完，只差校验
    val response = open(offset)
    response.body.use { body ->
        val append: Boolean
        var total: Long
        when {
            offset > 0 && response.code == 206 -> {
                val range = parseContentRange(response.contentRange)
                if (range == null || range.first != offset) {
                    partial.delete()
                    throw RangeMismatchException("续传位置不对（${response.contentRange}，本地 $offset）")
                }
                if (expectedSize > 0 && range.third > 0 && range.third != expectedSize) {
                    partial.delete()
                    throw RangeMismatchException("服务器上的文件大小变了（${range.third}，应为 $expectedSize）")
                }
                append = true
                total = when {
                    expectedSize > 0 -> expectedSize
                    range.third > 0 -> range.third
                    response.contentLength > 0 -> offset + response.contentLength
                    else -> -1L
                }
            }
            offset > 0 && response.code == 416 -> {
                // 我们要的起点已经在文件末尾之外：大小不知道时当作已下完交给校验，知道大小却不对就重下。
                if (expectedSize <= 0) return 0L
                partial.delete()
                throw RangeMismatchException("服务器说续传位置越界（本地 $offset）")
            }
            response.code in 200..299 -> {
                // 不认 Range 的服务器回 200 和整份文件：从头写。
                append = false
                offset = 0L
                total = if (expectedSize > 0) expectedSize else response.contentLength
            }
            else -> throw IOException("HTTP ${response.code}")
        }
        var downloaded = offset
        var written = 0L
        FileOutputStream(partial, append).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val read = body.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                downloaded += read
                written += read
                onBytes(downloaded, total, written)
            }
        }
        if (total > 0 && downloaded != total) {
            if (downloaded > total) partial.delete()
            throw IOException("Download incomplete: $downloaded/$total bytes")
        }
        if (downloaded == 0L) throw IOException("Downloaded file is empty")
        return written
    }
}
