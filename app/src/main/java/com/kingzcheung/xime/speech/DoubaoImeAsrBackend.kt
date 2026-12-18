package com.kingzcheung.xime.speech

import android.content.Context
import com.kingzcheung.xime.settings.InputLanguage
import java.io.ByteArrayOutputStream

/**
 * 豆包输入法在线语音的后端（内置路线，非插件）。
 * 边说边发（16k 单声道 PCM 的 raw 帧），中间结果回调 onPartialResult，停止后等 SessionFinished 定稿。
 * 失败时保留断开前识别到的中间文本，没有中间文本就报错（语音转文本不再使用本地模型）。
 */
class DoubaoImeAsrBackend(
    private val context: Context,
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
        var used = session
        var result = session?.let { runCatching { it.finish() } }
            ?: Result.failure(IllegalStateException("在线语音未开始"))
        // 握手阶段失败（StartTask/StartSession 非成功状态码、连接被拒）：清掉 token 重取一次，整段重发再试。
        if (result.isFailure && session?.retryableWithNewToken == true) {
            android.util.Log.i("DoubaoIme", "handshake failed, refreshing token and retrying once: " +
                result.exceptionOrNull()?.message)
            DoubaoImeCreds.invalidateToken(context)
            session.cancel()
            val again = DoubaoImeApi.newSession(context) { text -> onPartial?.invoke(text) }
            used = again
            var offset = 0
            while (offset < pcm.size) {
                val n = minOf(3200, pcm.size - offset)
                again.feed(pcm.copyOfRange(offset, offset + n))
                offset += n
            }
            result = runCatching { again.finish() }
        }
        result.mapCatching { if (it.isBlank()) throw IllegalStateException("没识别出文字") else it }
            .onSuccess {
                android.util.Log.i("DoubaoIme", "backend stop ok len=" + it.length)
                keepsPunctuation = true
                onResult?.invoke(it)
                onState?.invoke(RecognitionState.IDLE)
            }
            .onFailure { error ->
                android.util.Log.w("DoubaoIme", "backend stop failed: " + error.message)
                val preview = used?.latestTranscript.orEmpty()
                if (preview.isNotBlank()) {
                    keepsPunctuation = true
                    onResult?.invoke(preview)
                    onState?.invoke(RecognitionState.IDLE)
                    onNotice("豆包在线语音未能定稿，已保留断开前识别到的文字")
                } else {
                    onError?.invoke("豆包在线语音：${error.message}")
                    onState?.invoke(RecognitionState.ERROR)
                }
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
