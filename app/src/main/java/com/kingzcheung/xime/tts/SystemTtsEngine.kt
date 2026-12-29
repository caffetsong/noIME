package com.kingzcheung.xime.tts

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/**
 * 朗读在 Android 上出声的那一层：系统自带的 TextToSpeech。
 *
 * - 只用手机上已经装好的离线语音：选语音时跳过要联网的和没下载的，没有合适的就用引擎默认语音，不下载任何东西。
 * - 第一次朗读时才连引擎；读完空闲 [IDLE_RELEASE_MS] 就放掉，不常驻占内存。
 * - 手机上没有朗读引擎：报 UNAVAILABLE，[RETRY_MS] 以后再试（用户可能刚装了一个）。
 */
class SystemTtsEngine(context: Context) : TtsEngine {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failedAt = 0L
    private var pending: MutableList<SpeechChunk>? = null
    private var appliedLanguage: String? = "-"
    private var events: TtsEngineEvents? = null
    private val releaseWhenIdle = Runnable { releaseIfIdle() }

    override val maxChunkLength: Int
        get() = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(4000)

    override val availability: EngineAvailability
        get() = synchronized(lock) {
            when {
                ready -> EngineAvailability.READY
                failedAt != 0L && SystemClock.elapsedRealtime() - failedAt < RETRY_MS -> EngineAvailability.UNAVAILABLE
                tts == null && !hasAnyEngine() -> {
                    failedAt = SystemClock.elapsedRealtime()
                    EngineAvailability.UNAVAILABLE
                }
                else -> EngineAvailability.STARTING
            }
        }

    override fun attach(events: TtsEngineEvents) {
        this.events = events
    }

    override fun say(chunks: List<SpeechChunk>, flush: Boolean) {
        synchronized(lock) {
            main.removeCallbacks(releaseWhenIdle)
            if (ready) {
                speakNow(chunks, flush)
                return
            }
            pending = if (flush || pending == null) chunks.toMutableList() else pending!!.apply { addAll(chunks) }
            if (tts == null) start()
        }
    }

    override fun halt() {
        synchronized(lock) {
            pending = null
            runCatching { tts?.stop() }
            scheduleRelease()
        }
    }

    private fun hasAnyEngine(): Boolean = runCatching {
        // 需要清单里的 <queries> TTS_SERVICE，否则 Android 11 以上看不到引擎。
        appContext.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isNotEmpty()
    }.getOrDefault(true)

    private fun start() {
        failedAt = 0L
        tts = TextToSpeech(appContext) { status -> main.post { onInit(status) } }
    }

    private fun onInit(status: Int) {
        val gone = synchronized(lock) {
            val engine = tts ?: return
            if (status != TextToSpeech.SUCCESS) {
                runCatching { engine.shutdown() }
                tts = null
                pending = null
                failedAt = SystemClock.elapsedRealtime()
                true
            } else {
                ready = true
                appliedLanguage = "-"
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                engine.setOnUtteranceProgressListener(progress)
                pending?.let { speakNow(it, flush = true) }
                pending = null
                false
            }
        }
        if (gone) events?.unavailable()
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            main.removeCallbacks(releaseWhenIdle)
        }

        override fun onDone(utteranceId: String?) {
            utteranceId?.let { events?.chunkDone(it) }
            synchronized(lock) { scheduleRelease() }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            utteranceId?.let { events?.chunkFailed(it) }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            utteranceId?.let { events?.chunkFailed(it) }
        }
        // onStop：是 halt() 停的，调度层已经知道了，不用回。
    }

    /** 已在锁里。 */
    private fun speakNow(chunks: List<SpeechChunk>, flush: Boolean) {
        val engine = tts ?: return
        chunks.forEachIndexed { i, chunk ->
            if (chunk.language != appliedLanguage) {
                useLanguage(engine, chunk.language)
                appliedLanguage = chunk.language
            }
            val mode = if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val result = runCatching { engine.speak(chunk.text, mode, OFFLINE_ONLY, chunk.id) }.getOrDefault(TextToSpeech.ERROR)
            if (result != TextToSpeech.SUCCESS) main.post { events?.chunkFailed(chunk.id) }
        }
    }

    private fun useLanguage(engine: TextToSpeech, tag: String?) {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty().filter(::isOffline)
        val wanted = tag?.let(::localeFor) ?: Locale.getDefault()
        val voice = bestVoice(voices, wanted)
            ?: runCatching { engine.defaultVoice }.getOrNull()?.takeIf(::isOffline)
            ?: bestVoice(voices, Locale.getDefault())
        if (voice != null) runCatching { engine.voice = voice }
        else runCatching { engine.language = wanted }
    }

    private fun isOffline(voice: Voice): Boolean =
        !voice.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()

    private fun bestVoice(voices: List<Voice>, wanted: Locale): Voice? = voices
        .filter { it.locale.language == wanted.language }
        .sortedWith(
            compareByDescending<Voice> { it.locale.country.equals(wanted.country, ignoreCase = true) }
                .thenByDescending { it.quality }
                .thenBy { it.latency }
        )
        .firstOrNull()

    /** "zh" 跟着手机的中文地区走（繁体手机用繁体地区的语音），没有时用简体；其余语言同理。 */
    private fun localeFor(tag: String): Locale {
        val asked = Locale.forLanguageTag(tag)
        if (asked.country.isNotEmpty()) return asked
        val device = Locale.getDefault()
        if (device.language == asked.language) return device
        return if (asked.language == "zh") Locale.SIMPLIFIED_CHINESE else asked
    }

    /** 已在锁里。 */
    private fun scheduleRelease() {
        main.removeCallbacks(releaseWhenIdle)
        if (tts != null) main.postDelayed(releaseWhenIdle, IDLE_RELEASE_MS)
    }

    private fun releaseIfIdle() {
        synchronized(lock) {
            val engine = tts ?: return
            if (pending != null || runCatching { engine.isSpeaking }.getOrDefault(false)) {
                scheduleRelease()
                return
            }
            runCatching { engine.shutdown() }
            tts = null
            ready = false
        }
    }

    private companion object {
        const val IDLE_RELEASE_MS = 60_000L
        const val RETRY_MS = 30_000L
        /** 告诉引擎别用联网合成（老引擎认这个参数；新引擎靠上面只选离线语音）。 */
        @Suppress("DEPRECATION")
        val OFFLINE_ONLY = Bundle().apply { putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false") }
    }
}
