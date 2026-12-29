package com.kingzcheung.xime.tts

/**
 * 真正出声的那一层，由平台侧实现（Android 上是系统自带的 TextToSpeech，只用手机上已有的离线语音）。
 * 调度层只通过这个口用它：给几段字、停、听每段读完没有。排队、打断、限制都不归引擎管，归 [SpeechHub]。
 */
interface TtsEngine {
    /** 一段最多交给引擎多少字（Android 上是 TextToSpeech.getMaxSpeechInputLength()）。 */
    val maxChunkLength: Int

    /** 现在能不能用。UNAVAILABLE 时 [SpeechHub] 直接拒（[SpeechRefusal.NO_ENGINE]），不排队。 */
    val availability: EngineAvailability

    /**
     * 按顺序读这几段。[flush] 为 true 先丢掉引擎里还没读完的。
     * 每段读完回 [TtsEngineEvents.chunkDone]，出错回 [TtsEngineEvents.chunkFailed]；引擎整个用不了回 [TtsEngineEvents.unavailable]。
     * 引擎还在启动时先记下，启动好了再读。语言没有离线语音时用默认语音，不下载。
     */
    fun say(chunks: List<SpeechChunk>, flush: Boolean)

    /** 马上停，丢掉没读完的。 */
    fun halt()

    /** [SpeechHub] 建好时调用一次，把回调交给引擎。回调可以从任何线程来。 */
    fun attach(events: TtsEngineEvents)
}

enum class EngineAvailability { STARTING, READY, UNAVAILABLE }

/** 交给引擎的一段。[id] 回调时原样带回；[language] 为 null 用引擎默认语言。 */
data class SpeechChunk(val id: String, val text: String, val language: String?) {
    override fun toString(): String = "SpeechChunk($id, ${text.length} 字, $language)"
}

interface TtsEngineEvents {
    fun chunkDone(id: String)
    fun chunkFailed(id: String)
    fun unavailable()
}
