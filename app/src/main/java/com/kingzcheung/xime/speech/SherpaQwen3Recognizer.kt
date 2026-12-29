package com.kingzcheung.xime.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.Closeable
import java.io.File

/**
 * Qwen3-ASR 0.6B INT8 离线深度转写识别器（第三阶段精修 / 长录音与音视频导入）。
 *
 * 与键盘语音输入共享同一套 `filesDir/models/qwen3-asr-0.6b-int8` 模型目录（提示词不带用户词，见 [defaultHotwords]），
 * 按分块串行解码并在任务空闲或键盘麦克风抢占时立即释放，避免双大模型同时常驻内存。
 */
internal class SherpaQwen3Recognizer(
    dir: File,
    hotwords: String = "",
    numThreads: Int = 3,
    context: Context? = null,
) : Closeable {

    companion object {
        private const val MIN_SAMPLES = 4_000
        /** 单次送进模型的最长音频；更长的段均分成几份分别识别再拼起来，不再直接截掉后半段。 */
        internal const val MAX_CHUNK_SAMPLES = 24 * 16_000
        /**
         * 提示词 + 音频（约 13 个/秒）+ 输出共用的上下文长度。512 在 28 秒一段、带热词时会把段尾吃掉近三成字
         * （2026-12-13 实测）；768 给 24 秒以内的段留够输出空间，
         * KV 缓存只多约 58 MB。
         */
        internal const val MAX_TOTAL_LEN = 768
        internal const val MAX_NEW_TOKENS = 256

        /** 把超过 [MAX_CHUNK_SAMPLES] 的音频均分成几份（每份不超过上限），返回各份的 `[start, end)`。 */
        internal fun splitRanges(total: Int, maxLen: Int = MAX_CHUNK_SAMPLES): List<IntRange> {
            if (total <= maxLen) return listOf(0 until total)
            val parts = (total + maxLen - 1) / maxLen
            val step = (total + parts - 1) / parts
            return (0 until parts).map { i -> (i * step) until minOf(total, (i + 1) * step) }.filter { !it.isEmpty() }
        }

        /**
         * 千问提示词里不放用户词（2026-12-21 回放，同一批长段 ≤20 s 一块）：放 24 个用户词后，他本人的录音字错率
         * 6.71→12.57%，网络长段 4.36→5.43%，只有那段视频 6.12→5.19%；字数没少，是词被硬塞进句子里。用户词只在
         * SenseVoice 二遍里按声音把关后用（[VoiceWords]、[CtcHotwordSearch.searchGated]）。
         */
        @Suppress("UNUSED_PARAMETER")
        fun defaultHotwords(context: Context): String = ""

        private fun requireFile(dir: File, relative: String): String =
            File(dir, relative).also {
                require(it.isFile && it.length() > 0L) { "Qwen3-ASR 模型文件缺失：$relative" }
            }.absolutePath
    }

    private var recognizer: OfflineRecognizer? = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                qwen3Asr = OfflineQwen3AsrModelConfig(
                    convFrontend = requireFile(dir, "conv_frontend.onnx"),
                    encoder = requireFile(dir, "encoder.int8.onnx"),
                    decoder = requireFile(dir, "decoder.int8.onnx"),
                    tokenizer = File(dir, "tokenizer").also {
                        requireFile(dir, "tokenizer/vocab.json")
                        requireFile(dir, "tokenizer/merges.txt")
                        requireFile(dir, "tokenizer/tokenizer_config.json")
                    }.absolutePath,
                    maxTotalLen = MAX_TOTAL_LEN,
                    maxNewTokens = MAX_NEW_TOKENS,
                    temperature = 1e-6f,
                    topP = 0.8f,
                    seed = 42,
                    hotwords = hotwords,
                ),
                numThreads = numThreads.coerceIn(1, 4),
                provider = SherpaProvider.cpuNoSpin(context),
            ),
        ),
    )

    @Synchronized
    fun decode(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        if (samples.size <= MAX_CHUNK_SAMPLES) return decodeOne(samples)
        return splitRanges(samples.size)
            .map { decodeOne(samples.copyOfRange(it.first, it.last + 1)) }
            .filter { it.isNotBlank() }
            .joinToString("")
    }

    private fun decodeOne(samples: FloatArray): String {
        val active = recognizer ?: return ""
        val bounded = if (samples.size < MIN_SAMPLES) samples.copyOf(MIN_SAMPLES) else samples
        val stream = active.createStream()
        return try {
            stream.acceptWaveform(bounded, 16_000)
            active.decode(stream)
            cleanQwen3Text(active.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    @Synchronized
    override fun close() {
        try {
            recognizer?.release()
        } catch (_: Exception) {
        }
        recognizer = null
    }
}

/**
 * sherpa-onnx 1.13.8 遇到模型输出 `<|endoftext|>` 时不会停，会把这个标记当文字吐出来，后面接着编一段没人说过的话
 * 或陷入复读（上游 k2-fsa/sherpa-onnx#4294，2.0.4 才修）。所以先在第一个结束标记处截断，再清掉其余控制标记。
 */
private val QWEN3_END_MARKS = listOf("<|endoftext|>", "<|im_end|>")

internal fun cleanQwen3Text(raw: String): String =
    raw.let { text ->
        val cut = QWEN3_END_MARKS.map { text.indexOf(it) }.filter { it >= 0 }.minOrNull()
        if (cut != null) text.substring(0, cut) else text
    }.replace(Regex("<\\|[^|>]+\\|>"), "")
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
        .replace(Regex("[ \\t]+"), " ")
        .trim()
