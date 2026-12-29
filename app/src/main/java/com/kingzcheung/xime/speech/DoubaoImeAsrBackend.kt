package com.kingzcheung.xime.speech

import android.content.Context
import com.kingzcheung.xime.settings.InputLanguage
import java.io.ByteArrayOutputStream

/**
 * 豆包输入法在线语音的后端（内置路线，非插件）。
 * 边说边发（16k 单声道 PCM，speech_pcm 帧），中间结果回调 onPartialResult，停止后等 SessionFinished 定稿。
 * 握手阶段被服务端拒绝时：先清 token 重取重试一次；新 token 仍被拒则重新注册设备再试一次。
 * 最终失败时保留断开前识别到的文本，没有文本就报错（语音转文本不再使用本地模型）。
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
        // 握手阶段被拒（可重试错误码 / 连接中断）：清掉 token 重取一次，整段重发再试。
        if (result.isFailure && session?.retryableWithNewToken == true) {
            android.util.Log.i("DoubaoIme", "handshake failed, refreshing token and retrying once: " +
                result.exceptionOrNull()?.message)
            used?.cancel()
            DoubaoImeCreds.invalidateToken(context)
            val retry = DoubaoImeApi.newSession(context) { text -> onPartial?.invoke(text) }
            used = retry
            replayPaced(retry, pcm)
            result = runCatching { retry.finish() }
            // 新 token 仍被服务端拒绝：重新注册一台虚拟设备，再试最后一次。
            if (result.isFailure && retry.retryableWithNewDevice) {
                android.util.Log.i("DoubaoIme", "still rejected, registering a new device and retrying: " +
                    result.exceptionOrNull()?.message)
                used?.cancel()
                DoubaoImeCreds.resetDevice(context)
                val fresh = DoubaoImeApi.newSession(context) { text -> onPartial?.invoke(text) }
                used = fresh
                replayPaced(fresh, pcm)
                result = runCatching { fresh.finish() }
            }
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

    /** 重试时整段 PCM 重发：按约 4 倍实时速度分块发送（100ms 音频 / 25ms 间隔），避免瞬时倾倒长音频被网关断开。 */
    private fun replayPaced(session: DoubaoImeApi.LiveSession, pcm: ByteArray) {
        var offset = 0
        while (offset < pcm.size) {
            val n = minOf(3200, pcm.size - offset)
            session.feed(pcm.copyOfRange(offset, offset + n))
            offset += n
            if (offset < pcm.size) runCatching { Thread.sleep(25) }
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
