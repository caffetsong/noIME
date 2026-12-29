package com.kingzcheung.xime.speech

import android.content.Context
import java.io.File

/**
 * 为所有 `sherpa-onnx 1.13.8` 会话（Silero VAD、流式 X-ASR 480ms / Paraformer / Zipformer、
 * 离线 X-ASR / SenseVoice、说话人声纹以及 Qwen3-ASR 0.6B）提供统一的零空转（zero-spin）provider 配置。
 *
 * `sherpa-onnx` 默认 `provider = "cpu"` 未关闭 ONNX Runtime 线程池自旋，导致 VAD（每秒 31 次）、
 * 流式分块与 Qwen3 自回归解码在两次算子调用间隙持续占核空转耗电。通过 `cpu:<config>` 注入
 * `SessionConfig.session.intra_op.allow_spinning=0` 与 `inter_op.allow_spinning=0`，计算结果逐字不变，显著降低待机与推理间隙功耗。
 */
internal object SherpaProvider {
    private const val FILE_NAME = "sherpa-cpu-nospin.config"
    private const val CONTENT =
        "SessionConfig.session.intra_op.allow_spinning=0\n" +
            "SessionConfig.session.inter_op.allow_spinning=0\n"

    @Volatile private var cachedProvider: String? = null

    fun cpuNoSpin(context: Context?): String {
        if (context == null) return "cpu"
        cachedProvider?.let { return it }
        return synchronized(this) {
            cachedProvider?.let { return@synchronized it }
            val dir = runCatching { context.noBackupFilesDir ?: context.filesDir }.getOrNull()
                ?: return@synchronized "cpu"
            runCatching {
                dir.mkdirs()
                val target = File(dir, FILE_NAME)
                if (!target.isFile || target.readText() != CONTENT) {
                    val tmp = File(dir, "$FILE_NAME.tmp")
                    tmp.writeText(CONTENT)
                    if (!tmp.renameTo(target)) {
                        target.writeText(CONTENT)
                        tmp.delete()
                    }
                }
                if (target.isFile && target.length() > 0L) {
                    "cpu:${target.absolutePath}".also { cachedProvider = it }
                } else {
                    "cpu"
                }
            }.getOrDefault("cpu")
        }
    }
}
