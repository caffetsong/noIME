package com.kingzcheung.xime.settings

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Rime 配置文件编辑器的安全读写层（A07）：
 * 1. 读取失败、超限或非 UTF-8 文本返回 [LoadResult.Failure]，绝不回退成空串覆盖原文件；
 * 2. 保存前校验外部修改（基于 SHA-256 快照），冲突时返回 [SaveResult.ExternalConflict] 由用户决定重载或覆盖；
 * 3. 保存前检查剩余空间，写入同目录临时文件并 fsync 后原子替换，写入中断/磁盘满时原文件完好无损。
 */
object RimeFileEditorStorage {
    const val DEFAULT_MAX_BYTES: Long = 4L * 1024L * 1024L
    const val MIN_FREE_SPACE_MARGIN_BYTES: Long = 64L * 1024L

    data class Snapshot(
        val text: String,
        val hasBom: Boolean,
        val lastModified: Long,
        val length: Long,
        val sha256: String,
    )

    sealed class LoadResult {
        data class Success(val snapshot: Snapshot) : LoadResult()
        data class Failure(val reason: String, val cause: Throwable? = null) : LoadResult()
    }

    sealed class SaveResult {
        data class Success(val snapshot: Snapshot) : SaveResult()
        data class ExternalConflict(val currentLength: Long, val currentLastModified: Long) : SaveResult()
        data class Failure(val reason: String, val cause: Throwable? = null) : SaveResult()
    }

    fun load(file: File, maxBytes: Long = DEFAULT_MAX_BYTES): LoadResult {
        if (!file.exists()) return LoadResult.Failure("文件不存在，可能已被移动或删除")
        if (!file.isFile) return LoadResult.Failure("目标不是普通文件，无法编辑")
        if (!file.canRead()) return LoadResult.Failure("没有读取权限，已禁止编辑以防覆盖原文件")
        val length = file.length()
        if (length > maxBytes) {
            val maxMb = maxBytes / (1024L * 1024L)
            return LoadResult.Failure("文件过大（${formatBytes(length)}），超过编辑器安全上限（${maxMb} MB）")
        }
        return try {
            val bytes = file.readBytes()
            if (bytes.any { it == 0.toByte() }) {
                return LoadResult.Failure("检测到二进制内容（含 NUL 字节），为防损坏已禁止文本编辑")
            }
            val decoded = decodeUtf8Strict(bytes)
                ?: return LoadResult.Failure("文件不是有效的 UTF-8 文本，为防乱码覆盖已禁止编辑")
            val hasBom = decoded.startsWith('\uFEFF')
            val text = if (hasBom) decoded.substring(1) else decoded
            LoadResult.Success(
                Snapshot(
                    text = text,
                    hasBom = hasBom,
                    lastModified = file.lastModified(),
                    length = bytes.size.toLong(),
                    sha256 = sha256Hex(bytes),
                ),
            )
        } catch (e: Exception) {
            LoadResult.Failure("读取失败（${e.message ?: e.javaClass.simpleName}），已禁止保存以防清空原文件", e)
        }
    }

    fun save(
        file: File,
        content: String,
        expected: Snapshot,
        forceOverwriteExternal: Boolean = false,
        usableSpaceProvider: (File) -> Long = { it.usableSpace },
        beforeReplaceHook: ((File) -> Unit)? = null,
    ): SaveResult {
        val parent = file.parentFile ?: return SaveResult.Failure("找不到父目录，未修改原文件")
        if (!parent.exists() && !parent.mkdirs()) {
            return SaveResult.Failure("无法创建父目录，未修改原文件")
        }

        if (!forceOverwriteExternal) {
            if (!file.exists()) {
                return SaveResult.ExternalConflict(currentLength = 0L, currentLastModified = 0L)
            }
            val currentSha = runCatching { sha256Hex(file.readBytes()) }.getOrNull()
                ?: return SaveResult.Failure("保存前无法核对原文件状态，已取消写入以防覆盖")
            if (currentSha != expected.sha256) {
                return SaveResult.ExternalConflict(
                    currentLength = file.length(),
                    currentLastModified = file.lastModified(),
                )
            }
        }

        val fullText = if (expected.hasBom) "\uFEFF$content" else content
        val payload = fullText.toByteArray(Charsets.UTF_8)
        val requiredBytes = payload.size.toLong() + MIN_FREE_SPACE_MARGIN_BYTES
        val usable = runCatching { usableSpaceProvider(parent) }.getOrDefault(-1L)
        if (usable in 0L until requiredBytes) {
            return SaveResult.Failure(
                "存储空间不足（可用 ${formatBytes(usable)}，至少需要 ${formatBytes(requiredBytes)}），原文件未修改",
            )
        }

        val token = UUID.randomUUID().toString().take(8)
        val tmp = File(parent, ".${file.name}.cyime-tmp-$token")
        val backup = File(parent, ".${file.name}.cyime-bak-$token")
        var backupCreated = false
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(payload)
                out.flush()
                out.fd.sync()
            }
            beforeReplaceHook?.invoke(tmp)
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                if (file.exists()) {
                    Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    backupCreated = true
                }
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            if (backupCreated) runCatching { backup.delete() }
            SaveResult.Success(
                Snapshot(
                    text = content,
                    hasBom = expected.hasBom,
                    lastModified = file.lastModified(),
                    length = payload.size.toLong(),
                    sha256 = sha256Hex(payload),
                ),
            )
        } catch (e: Exception) {
            if (backupCreated && backup.exists() && (!file.exists() || runCatching { sha256Hex(file.readBytes()) }.getOrNull() != expected.sha256)) {
                runCatching {
                    Files.move(backup.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            SaveResult.Failure("保存失败（${e.message ?: e.javaClass.simpleName}），原文件已保留", e)
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
            if (backup.exists() && file.exists()) runCatching { backup.delete() }
        }
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String? = try {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) {
        null
    }

    internal fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0))
    }
}
