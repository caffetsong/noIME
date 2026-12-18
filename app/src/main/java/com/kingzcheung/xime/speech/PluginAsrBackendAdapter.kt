package com.kingzcheung.xime.speech

import com.kingzcheung.xime.plugin.core.api.AsrPluginBackend
import com.kingzcheung.xime.plugin.core.api.AsrPluginListener
import com.kingzcheung.xime.plugin.core.api.AsrPluginState
import com.kingzcheung.xime.plugin.core.model.PluginCapabilities
import com.kingzcheung.xime.settings.InputLanguage

/**
 * 语音插件 → 宿主语音后端。按插件的能力声明（manifest capabilities.speech）多做三件事：
 * - `languages: any`：录音语言（zh/en/ja）交给插件，不再只限中文；
 * - `keepsPunctuation: true`：插件给的最终结果自带标点（跟随「自动加标点」和逐项开关）；
 * - `inputMode: batch`（录完整段上传）：收尾等 30 秒。
 */
class PluginAsrBackendAdapter(
    private val pluginName: String,
    private val pluginBackend: AsrPluginBackend,
    private val capabilities: PluginCapabilities.SpeechCapabilities = PluginCapabilities.SpeechCapabilities(),
    private val onNotice: (String) -> Unit = {},
) : AsrBackend {

    override val name: String = pluginName

    override val finishTimeoutMs: Long
        get() = if (capabilities.isBatch) BATCH_FINISH_TIMEOUT_MS else super.finishTimeoutMs

    /** 插件声明自带标点时为 true。 */
    @Volatile private var keepsPunctuation = false
    override val resultKeepsPunctuation: Boolean get() = keepsPunctuation

    private var resultCallback: ((String) -> Unit)? = null
    private var partialResultCallback: ((String) -> Unit)? = null
    private var stateCallback: ((RecognitionState) -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null

    private val listener = object : AsrPluginListener {
        override fun onFinal(text: String) {
            keepsPunctuation = capabilities.keepsPunctuation
            resultCallback?.invoke(text)
        }

        override fun onPartial(text: String) {
            partialResultCallback?.invoke(text)
        }

        override fun onError(message: String) {
            errorCallback?.invoke(message)
        }

        override fun onStateChanged(state: AsrPluginState) {
            stateCallback?.invoke(state.toRecognitionState())
        }
    }

    override fun setCallbacks(
        onResult: (String) -> Unit,
        onPartialResult: ((String) -> Unit)?,
        onStateChange: (RecognitionState) -> Unit,
        onError: (String) -> Unit
    ) {
        resultCallback = onResult
        partialResultCallback = onPartialResult
        stateCallback = onStateChange
        errorCallback = onError
        pluginBackend.setListener(listener)
    }

    override fun initialize(): Boolean = pluginBackend.initialize()

    override fun start(): Boolean = pluginBackend.start()

    override fun start(language: InputLanguage): Boolean {
        if (!capabilities.anyLanguage) return super.start(language)
        return pluginBackend.start(language.id)
    }

    override fun processAudioChunk(buffer: ByteArray) {
        pluginBackend.processAudioChunk(buffer)
    }

    override fun stop() {
        pluginBackend.stop()
    }

    override fun cancel() {
        pluginBackend.cancel()
    }

    override fun release() {
        pluginBackend.release()
    }

    override fun isAvailable(): Boolean = true

    private fun AsrPluginState.toRecognitionState(): RecognitionState = when (this) {
        AsrPluginState.IDLE -> RecognitionState.IDLE
        AsrPluginState.LISTENING -> RecognitionState.LISTENING
        AsrPluginState.PROCESSING -> RecognitionState.PROCESSING
        AsrPluginState.ERROR -> RecognitionState.ERROR
    }

    private companion object {
        const val BATCH_FINISH_TIMEOUT_MS = 30_000L
    }
}
