package com.kingzcheung.xime.speech

import android.content.Context
import com.kingzcheung.xime.settings.InputLanguage
import java.io.ByteArrayOutputStream

/**
 * 豆包输入法在线语音的后端（内置路线，非插件）。
 * 边说边发（16k 单声道 PCM 的 raw 帧），中间结果回调 onPartialResult，停止后等 SessionFinished 定稿。
 * 失败时的兜底与内置在线接口一致：有本地模型就本地重识别这段，没本地模型就保留断开前的中间文本。
 */
class DoubaoImeAsrBackend(
    private val context: Context,
    private val localFallback: () -> AsrBackend? = { null },
    private val onNotice: (String) -> Unit = {},
) : AsrBackend {
    override val name: String = "豆包输入法（在线）"
    override val finishTimeoutMs: Long = 30_000L

    /** 服务端返回自带标点。 */
    @Volatile private var keepsPunctuation = false
    override val resultKeepsPunctuation: Boolean get() = keepsPunctuation

    private var onResult: ((String) -> Unit)? = null
    private var onPartial: ((String) -> Unit)? = null
    private var onState: ((RecognitionState) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null
    @Volatile private var live: DoubaoImeApi.LiveSession? = null
    private val audio = ByteArrayOutputStream()
    private var language = InputLanguage.CHINESE

    override fun setCallbacks(
        onResult: (String) -> Unit,
        onPartialResult: ((String) -> Unit)?,
        onStateChange: (RecognitionState) -> Unit,
        onError: (String) -> Unit
    ) {
        this.onResult = onResult
        onPartial = onPartialResult
        onState = onStateChange
        this.onError = onError
    }

    override fun initialize(): Boolean = true
    override fun start(): Boolean = start(InputLanguage.CHINESE)

    override fun start(language: InputLanguage): Boolean {
        this.language = language
        synchronized(audio) { audio.reset() }
        live?.cancel()
        live = DoubaoImeApi.newSession(context) { text -> onPartial?.invoke(text) }
        onState?.invoke(RecognitionState.LISTENING)
        return true
    }

    override fun canContinueIn(language: InputLanguage): Boolean = language != InputLanguage.UNSPECIFIED

    override fun processAudioChunk(buffer: ByteArray) {
        synchronized(audio) { audio.write(buffer) }
        live?.feed(buffer)
    }

    override fun stop() {
        val pcm = synchronized(audio) { audio.toByteArray().also { audio.reset() } }
        val session = live.also { live = null }
        if (pcm.isEmpty()) {
            session?.cancel()
            onState?.invoke(RecognitionState.IDLE)
            return
        }
        onState?.invoke(RecognitionState.PROCESSING)
        val result = session?.let { runCatching { it.finish() } }
            ?: Result.failure(IllegalStateException("在线语音未开始"))
        result.mapCatching { if (it.isBlank()) throw IllegalStateException("没识别出文字") else it }
            .onSuccess {
                android.util.Log.i("DoubaoIme", "backend stop ok len=" + it.length)
                keepsPunctuation = true
                onResult?.invoke(it)
                onState?.invoke(RecognitionState.IDLE)
            }
            .onFailure { error ->
                android.util.Log.w("DoubaoIme", "backend stop failed: " + error.message)
                val localText = recognizeLocally(pcm)
                val preview = session?.latestTranscript.orEmpty()
                if (localText != null || preview.isNotBlank()) {
                    keepsPunctuation = localText == null
                    onResult?.invoke(localText ?: preview)
                    onState?.invoke(RecognitionState.IDLE)
                    onNotice(
                        if (localText != null) "豆包在线语音没识别出来（${error.message}），这次已改用本地模型"
                        else "豆包在线语音未能定稿，已保留断开前识别到的文字"
                    )
                } else {
                    onError?.invoke("豆包在线语音：${error.message}；本地模型也没能识别")
                    onState?.invoke(RecognitionState.ERROR)
                }
            }
    }

    /** 返回本地整段重识别的文字；没有可用结果时保留在线预览的机会。 */
    private fun recognizeLocally(pcm: ByteArray): String? {
        val local = runCatching { localFallback() }.getOrNull() ?: return null
        return try {
            val text = StringBuilder()
            local.setCallbacks(onResult = { text.append(it) }, onPartialResult = null,
                onStateChange = {}, onError = {})
            if (!local.initialize(language) || !local.start(language)) return null
            pcm.asList().chunked(3200).forEach { local.processAudioChunk(it.toByteArray()) }
            local.stop()
            text.toString().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { local.release() }
        }
    }

    override fun cancel() {
        live?.cancel()
        live = null
        synchronized(audio) { audio.reset() }
        onState?.invoke(RecognitionState.IDLE)
    }

    override fun release() = cancel()
    override fun isAvailable(): Boolean = true
}
