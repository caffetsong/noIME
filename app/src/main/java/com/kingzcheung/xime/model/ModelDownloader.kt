package com.kingzcheung.xime.model

import android.content.Context
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** GitHub's immutable release-asset endpoint otherwise returns JSON rather than model bytes. */
internal fun modelDownloadRequest(url: String): Request.Builder {
    val builder = Request.Builder().url(url)
    val parsed = builder.build().url
    if (parsed.host == "api.github.com" &&
        Regex("/repos/[^/]+/[^/]+/releases/assets/[0-9]+").matches(parsed.encodedPath)) {
        builder.header("Accept", "application/octet-stream")
    }
    return builder
}

/** 网断了、连不上、等不到数据：已下的部分还留着，下次接着续。 */
internal const val NETWORK_FAILURE_TEXT = "连不上下载服务器，请检查网络后点重试"

/** 把下载/安装失败换成用户看得懂、知道下一步做什么的一句话。 */
internal fun modelFailureText(error: Throwable): String {
    val chain = generateSequence(error) { it.cause }.take(8).toList()
    val text = chain.mapNotNull { it.message }.joinToString(" ")
    return when {
        chain.any { it is java.net.UnknownHostException || it is java.net.SocketException ||
            it is java.net.SocketTimeoutException || it is java.net.ProtocolException ||
            it is java.io.EOFException || it is javax.net.ssl.SSLException } -> NETWORK_FAILURE_TEXT
        "ENOSPC" in text || "No space left" in text -> "存储空间不够，清理一些空间后点重试"
        // 这条的 cause 是旧文件的校验失败，要先于“不完整”判断。
        "保留已有不同版本" in text -> "输入法目录里有一份认不出版本的同名文件，为免覆盖没有安装；点重试可以替换它"
        "校验失败" in text || "不完整" in text -> "下载的文件不完整，请点重试重新下载"
        else -> "下载失败：${chain.firstNotNullOfOrNull { it.message } ?: "未知原因"}。可点重试"
    }
}

/** 下到一半断了：[written] 是这次请求新写进 .part 的字节数，大于 0 说明有进展、值得接着续。 */
internal class ResumableInterruption(cause: IOException, val written: Long) : IOException(cause.message, cause)

/** 这条线路明显太慢，还有没试过的线路时先换过去（见 [SlowRouteGuard]）。 */
internal class SlowRouteException(message: String) : IOException(message)

/**
 * 下载头 [WINDOW_MS] 毫秒的平均速度低于 [MIN_BYTES_PER_SECOND] 时判为慢线路。
 * 只看大文件（小文件慢几秒无所谓）；只在 [enabled]（后面还有没试过的线路）时生效，最后一条线路照常下完。
 */
internal class SlowRouteGuard(
    private val enabled: Boolean,
    private val totalBytes: Long,
    private val startMs: Long,
) {
    private var checked = false

    /** 返回 true 表示该放弃这条线路。 */
    fun isSlow(downloadedBytes: Long, nowMs: Long): Boolean {
        if (!enabled || checked || totalBytes in 0 until MIN_FILE_BYTES) return false
        val elapsed = nowMs - startMs
        if (elapsed < WINDOW_MS) return false
        checked = true
        return downloadedBytes * 1000 < MIN_BYTES_PER_SECOND * elapsed
    }

    companion object {
        const val WINDOW_MS = 15_000L
        /** 150 KB/s：200 多 MB 的语音模型按这个速度要二十多分钟。 */
        const val MIN_BYTES_PER_SECOND = 150L * 1024
        const val MIN_FILE_BYTES = 8L * 1024 * 1024
    }
}

object ModelDownloader {

    private const val TAG = "ModelDownloader"
    private const val CONNECT_TIMEOUT = 30L
    /**
     * 这么久一个字节都没来就当断了，接着续传。原来是 300 秒：移动数据断开又连上，旧连接不会报错，
     * 下载要干等 5 分钟才接着下（12-15 模拟器）。
     */
    private const val READ_TIMEOUT = 30L
    private const val MAX_RETRIES = 3
    /** 一个文件最多续传几次（每次都下到了新内容才算）。 */
    private const val MAX_RESUMES = 20
    private const val RESUME_DELAY_MS = 1500L

    internal val client = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun downloadModel(
        context: Context,
        modelInfo: ModelInfo,
        onProgress: (ModelDownloadState) -> Unit,
        version: ModelVersion? = null,
        install: (File, File) -> Boolean = { staging, destination -> installDownloadedModel(staging, destination); true },
    ) = withContext(Dispatchers.IO) {
        FileLogger.i(TAG, "Starting download: ${modelInfo.id}")

        val target = version ?: modelInfo.resolvedVersion()
        if (target == null) {
            onProgress(ModelDownloadState.Error("模型没有可用版本"))
            return@withContext
        }

        val storageDir = getStorageDir(context, modelInfo)
        // 断点续传：下到一半的文件放在 models/.partial/，两周没动的清掉（见 ResumableDownload.kt）。
        PartialDownloads.prune(ModelStorage.getModelsRoot(context), System.currentTimeMillis())
        // 暂存在数据目录里：缓存目录里写出的文件挪进模型目录后，系统仍按缓存统计它，模型会被算成几百 MB 的“缓存”。
        val staging = File(ModelStorage.getModelsRoot(context), ".download-${modelInfo.id}-${UUID.randomUUID()}").apply { mkdirs() }

        try {
            if (target.archiveUrl != null) {
                downloadAndExtractArchive(context, DownloadMirrors.candidates(context, target.archiveUrl, target.archiveMirrors),
                    staging, onProgress, target.sha256)
            } else {
                // 候选模型安装后（或安装包自带时）在 rime/ 里，下载过的在 models/ 里：两处都看。
                val reusable = listOfNotNull(storageDir,
                    File(context.filesDir, "rime").takeIf { modelInfo.category == ModelCategory.CANDIDATE })
                downloadFiles(context, target.files, staging, reusable, onProgress)
            }
            validateDownloadedModel(staging, target)
            currentCoroutineContext().ensureActive()
            if (!install(staging, storageDir)) {
                onProgress(ModelDownloadState.Idle)
                return@withContext
            }
            FileLogger.i(TAG, "Download complete: ${modelInfo.id}")
            onProgress(ModelDownloadState.Complete)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "Download failed: ${modelInfo.id}: ${e.message}", e)
            onProgress(ModelDownloadState.Error(modelFailureText(e)))
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun getStorageDir(context: Context, modelInfo: ModelInfo): File {
        // 统一规则：所有模型一律存 filesDir/models/<id>/
        return ModelStorage.getModelDir(context, modelInfo.id)
    }

    private suspend fun downloadFiles(
        context: Context,
        files: List<ModelFile>,
        targetDir: File,
        reusable: List<File>,
        onProgress: (ModelDownloadState) -> Unit
    ) {
        val totalFiles = files.size

        files.forEachIndexed { index, file ->
            FileLogger.i(TAG, "Downloading ${file.name} (${index + 1}/$totalFiles)")
            val target = modelDownloadFile(targetDir, file.name)
            if (reuseModelFile(file, reusable, target)) {
                FileLogger.i(TAG, "${file.name} 手机上已有相同内容，不重新下载")
                onProgress(ModelDownloadState.Downloading((index + 1f) / totalFiles, 0, -1))
                return@forEachIndexed
            }
            val urls = DownloadMirrors.candidates(context, file.downloadUrl, file.mirrors)
            if (urls.isEmpty()) throw IOException("缺少下载地址：${file.name}")
            val modelsRoot = ModelStorage.getModelsRoot(context)
            var lastError: Exception? = null
            // 慢线路先跳过、排到最后再试：只按地区排序时，一条能连上但很慢的线路会一直下到底，不会换到快的。
            val pending = ArrayDeque(urls)
            val slow = ArrayDeque<String>()
            // 有进展的中断（断网、超时）不算这条线路失败，接着续；没进展才换下一条。防止网一直抖时死循环，续传次数有上限。
            var resumes = 0
            while (pending.isNotEmpty() || slow.isNotEmpty()) {
                val url = pending.removeFirstOrNull() ?: slow.removeFirst()
                currentCoroutineContext().ensureActive()
                // 有 sha256 时各线路共用一份 .part（同一个文件），没有时每条线路一份。
                val partial = PartialDownloads.partialFile(modelsRoot, file.sha256, url)
                var written = 0L
                try {
                    written = downloadSingleFile(url, partial, file.sizeBytes, skipIfSlow = pending.isNotEmpty()) { fileProgress ->
                        val overall = (index.toFloat() + fileProgress) / totalFiles
                        onProgress(ModelDownloadState.Downloading(overall, 0, -1))
                    }
                    // 换线路的前提是内容一致：每条线路下载完都按目录哈希校验。
                    try {
                        verifyModelDigest(partial, file.sha256)
                    } catch (e: IOException) {
                        partial.delete() // 内容坏了，续不了，下次从头下
                        throw e
                    }
                    PartialDownloads.promote(partial, target)
                    lastError = null
                    break
                } catch (e: CancellationException) {
                    // 取消（或进程被杀）时留着 .part，下次点下载接着下。
                    throw e
                } catch (e: SlowRouteException) {
                    FileLogger.w(TAG, "${file.name} 从 $url 下载太慢（${e.message}），先换下一条线路，已下的部分留着续传")
                    slow.addLast(url)
                } catch (e: Exception) {
                    if (e is ResumableInterruption) written = e.written
                    lastError = e
                    if (written > 0 && resumes < MAX_RESUMES) {
                        resumes++
                        FileLogger.w(TAG, "${file.name} 从 $url 下了 ${written / 1024} KB 后中断（${e.message}），接着续传")
                        delay(RESUME_DELAY_MS)
                        pending.addFirst(url)
                    } else {
                        FileLogger.w(TAG, "${file.name} 从 $url 下载失败，尝试下一条线路：${e.message}")
                    }
                }
            }
            lastError?.let { throw it }
        }
    }

    /** 从 [partial] 现有长度接着下；返回本次新写入的字节数。中途断了抛 [ResumableInterruption]，带上已写字节数。 */
    private suspend fun downloadSingleFile(
        url: String,
        partial: File,
        expectedSize: Long,
        skipIfSlow: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Long {
        val coroutine = currentCoroutineContext()
        var guard: SlowRouteGuard? = null
        var written = 0L
        try {
            written = resumeInto(partial, expectedSize, open = { offset -> open(url, offset) },
                onBytes = { downloaded, total, newBytes ->
                    written = newBytes
                    if (total > 0) onProgress(downloaded.toFloat() / total.toFloat())
                    // 慢不慢只看这一次请求自己下了多少，续上的旧字节不算。
                    val g = guard ?: SlowRouteGuard(skipIfSlow, total, System.currentTimeMillis()).also { guard = it }
                    if (g.isSlow(newBytes, System.currentTimeMillis())) {
                        throw SlowRouteException("${newBytes / 1024} KB / ${SlowRouteGuard.WINDOW_MS / 1000} s")
                    }
                },
                checkCancelled = { coroutine.ensureActive() })
        } catch (e: SlowRouteException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ResumableInterruption(e, written)
        }
        FileLogger.i(TAG, "Downloaded ${partial.name}: +$written bytes (${partial.length()} in all)")
        return written
    }

    /** 发请求；[offset] > 0 时带 Range。 */
    private fun open(url: String, offset: Long): RangeResponse {
        val builder = modelDownloadRequest(url)
        if (offset > 0) builder.header("Range", "bytes=$offset-")
        val response = client.newCall(builder.build()).execute()
        val body = response.body ?: run { response.close(); throw IOException("Response body is null") }
        return RangeResponse(response.code, response.header("Content-Range"), body.contentLength(), body.byteStream())
    }

    private suspend fun downloadArchive(
        url: String,
        partial: File,
        onProgress: (ModelDownloadState) -> Unit
    ): Long {
        val coroutine = currentCoroutineContext()
        var written = 0L
        try {
            written = resumeInto(partial, 0L, open = { offset -> open(url, offset) },
                onBytes = { downloaded, total, newBytes ->
                    written = newBytes
                    if (total > 0) onProgress(ModelDownloadState.Downloading(downloaded.toFloat() / total, downloaded, total))
                },
                checkCancelled = { coroutine.ensureActive() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ResumableInterruption(e, written)
        }
        FileLogger.i(TAG, "Archive downloaded: +$written bytes (${partial.length()} in all)")
        return written
    }

    private suspend fun downloadAndExtractArchive(
        context: Context,
        archiveUrls: List<String>,
        targetDir: File,
        onProgress: (ModelDownloadState) -> Unit,
        sha256: String = "",
    ) {
        if (archiveUrls.isEmpty()) throw IOException("缺少下载地址")
        val modelsRoot = ModelStorage.getModelsRoot(context)

        // 每轮先试偏好线路，失败换下一条；重试次数不少于线路数，保证每条至少试一次。
        // 有进展的中断（续传）不占重试次数，但有上限。
        val attempts = maxOf(MAX_RETRIES, archiveUrls.size)
        var attempt = 1
        var resumes = 0
        while (attempt <= attempts) {
            val archiveUrl = archiveUrls[(attempt - 1) % archiveUrls.size]
            // 有 sha256 时各线路共用一份 .part；没有时按线路分开，不把别处的内容拼进来。
            val partial = PartialDownloads.partialFile(modelsRoot, sha256, archiveUrl)
            try {
                downloadArchive(archiveUrl, partial, onProgress)
                try {
                    verifyModelDigest(partial, sha256)
                } catch (e: IOException) {
                    partial.delete()
                    throw e
                }
                extractTarBz2(partial, targetDir)
                partial.delete()
                return
            } catch (e: CancellationException) {
                throw e // .part 留着，下次接着下
            } catch (e: Exception) {
                FileLogger.e(TAG, "Attempt $attempt/$attempts ($archiveUrl) failed: ${e.message}")
                val written = (e as? ResumableInterruption)?.written ?: 0L
                if (written > 0 && resumes < MAX_RESUMES) {
                    resumes++
                    delay(RESUME_DELAY_MS)
                    continue // 同一条线路接着续，不算一次失败
                }
                if (attempt < attempts) {
                    val delayMs = 1000L * (1L shl (attempt - 1))
                    delay(delayMs)
                    attempt++
                } else {
                    throw e
                }
            }
        }
    }

    internal fun extractTarBz2(archiveFile: File, targetDir: File) {
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 65536).use { bis ->
                BZip2CompressorInputStream(bis).use { bzIn ->
                    TarArchiveInputStream(bzIn).use { tarIn ->
                        var entry = tarIn.nextEntry
                        while (entry != null) {
                            val rawName = entry.name
                            val parts = rawName.split("/", limit = 2)
                            val entryName = if (parts.size > 1) parts[1] else rawName

                            if (entryName.isNotEmpty() && !entry.isDirectory && !entryName.startsWith("test_wavs/")) {
                                if (!entry.isFile) throw IOException("不支持的模型归档条目")
                                val outputFile = modelDownloadFile(targetDir, entryName)
                                outputFile.parentFile?.mkdirs()
                                FileOutputStream(outputFile).use { out ->
                                    val buffer = ByteArray(8192)
                                    var len: Int
                                    while (tarIn.read(buffer).also { len = it } != -1) {
                                        out.write(buffer, 0, len)
                                    }
                                }
                            }
                            entry = tarIn.nextEntry
                        }
                    }
                }
            }
        }
    }

    suspend fun getDownloadSize(modelInfo: ModelInfo, version: ModelVersion? = null): Long {
        val target = version ?: modelInfo.resolvedVersion()
        val url = target?.archiveUrl ?: target?.files?.firstOrNull()?.downloadUrl ?: return -1
        return try {
            val request = modelDownloadRequest(url).head().build()
            val response = client.newCall(request).execute()
            response.body?.contentLength() ?: -1
        } catch (e: Exception) {
            -1
        }
    }
}
