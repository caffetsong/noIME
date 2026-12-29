package com.kingzcheung.xime.speech

/** One primary recognizer, optionally followed by SenseVoice. Existing stored IDs remain valid. */
internal object SpeechModelSelection {
    val primaryIds = listOf(SpeechModelCatalog.XSTREAM, SpeechModelCatalog.PARAFORMER, SpeechModelCatalog.SENSEVOICE, SpeechModelCatalog.ZIPFORMER, SpeechModelCatalog.ZIPFORMER_JA_INT8, SpeechModelCatalog.ZIPFORMER_JA)

    fun supportsCorrection(mode: String) = primary(mode) in setOf(SpeechModelCatalog.XSTREAM, SpeechModelCatalog.PARAFORMER, SpeechModelCatalog.ZIPFORMER)

    fun primary(mode: String): String = when (mode) {
        SpeechModelCatalog.ZIPFORMER_TWO_PASS -> SpeechModelCatalog.ZIPFORMER
        SpeechModelCatalog.TWO_PASS -> SpeechModelCatalog.PARAFORMER
        SpeechModelCatalog.XSTREAM_TWO_PASS -> SpeechModelCatalog.XSTREAM
        else -> mode
    }

    /**
     * Dolphin / TeleSpeech dialect correction (1.14.25, stored as "primary+model") was removed after
     * Henan dialect tests: SenseVoice was better on both videos. Such a choice falls back to SenseVoice.
     */
    val retiredCorrectors = setOf("dolphin-base-ctc-int8", "telespeech-ctc-int8")
    fun withoutRetiredCorrector(mode: String): String {
        val at = mode.lastIndexOf('+')
        return if (at > 0 && mode.substring(at + 1) in retiredCorrectors) withCorrection(mode.substring(0, at), true) else mode
    }

    fun hasCorrection(mode: String): Boolean = mode == SpeechModelCatalog.ZIPFORMER_TWO_PASS || mode == SpeechModelCatalog.TWO_PASS ||
        mode == SpeechModelCatalog.XSTREAM_TWO_PASS

    fun selectPrimary(current: String, model: String): String {
        require(model in primaryIds)
        return withCorrection(model, hasCorrection(current))
    }

    fun withCorrection(mode: String, enabled: Boolean): String = when (val model = primary(mode)) {
        SpeechModelCatalog.ZIPFORMER -> if (enabled) SpeechModelCatalog.ZIPFORMER_TWO_PASS else model
        SpeechModelCatalog.PARAFORMER -> if (enabled) SpeechModelCatalog.TWO_PASS else model
        SpeechModelCatalog.XSTREAM -> if (enabled) SpeechModelCatalog.XSTREAM_TWO_PASS else model
        // SenseVoice is a complete standalone choice and never corrects itself.
        SpeechModelCatalog.SENSEVOICE, SpeechModelCatalog.ZIPFORMER_JA, SpeechModelCatalog.ZIPFORMER_JA_INT8 -> model
        else -> error("不支持的语音模型：$model")
    }

    /**
     * 整句定稿 really changes one language's dictation: Chinese only, with a streaming preview + SenseVoice
     * correction, or SenseVoice alone. Paraformer / Zipformer alone and other languages ignore the switch.
     */
    fun wholeSentenceApplies(mode: String, chinese: Boolean): Boolean =
        chinese && (hasCorrection(mode) || primary(mode) == SpeechModelCatalog.SENSEVOICE)

    /**
     * Where 整句定稿 applies (after a streaming preview with SenseVoice correction, and for SenseVoice alone), X-ASR
     * writes the final Chinese text when it is downloaded AND chosen (see [wholeFinalizer]).
     * 2026-10-30 same-path test, 83 read clips: X-ASR whole 5.6 % CER, SenseVoice whole 8.1 %, 豆包 5.7 %;
     * but in the user's own dictation on the tablet (2026-11-22) X-ASR was clearly worse than SenseVoice.
     */
    fun xasrFinalizes(mode: String, chinese: Boolean, wholeSentenceOn: Boolean): Boolean =
        wholeSentenceOn && wholeSentenceApplies(mode, chinese)

    /**
     * 整句定稿用哪个模型由调度器定（[AsrModelManager.plannedFinalizer]，speech-arch-1214）：X-ASR 下载了就用它。
     * 依据：公开 600 段 X-ASR 整句 7.98% 对 SenseVoice 8.96%（区间不跨 0），他本人 26 段 7.59% 对 10.20%。
     * 2026-11-22 他在平板上真用觉得 X-ASR 不如 SenseVoice，与实测相反；以后用他真用后手改的记录重新定（调度表改一行）。
     * 这里只是读不到调度表时的退路。
     */
    val DEFAULT_WHOLE_FINALIZER = SpeechModelCatalog.SENSEVOICE

    fun wholeFinalizer(stored: String?): String = when (stored) {
        SpeechModelCatalog.XASR, SpeechModelCatalog.SENSEVOICE -> stored
        else -> DEFAULT_WHOLE_FINALIZER
    }

    /** What decodes one language's dictation; the :asr service and every line of the voice settings page use this. */
    data class Pipeline(
        /** Shows words while speaking (Paraformer / Zipformer); null = text appears at each pause. */
        val preview: String?,
        /** Writes the final text: [SpeechModelCatalog.XASR], SenseVoice, or the primary model itself. */
        val finalizer: String,
        val wholeSentence: Boolean,
    )

    fun pipeline(mode: String, chinese: Boolean, wholeSentenceOn: Boolean, xasrReady: Boolean,
        wholeFinalizer: String = DEFAULT_WHOLE_FINALIZER): Pipeline {
        val primary = primary(mode)
        val finalizer = when {
            xasrReady && wholeFinalizer == SpeechModelCatalog.XASR && xasrFinalizes(mode, chinese, wholeSentenceOn) -> SpeechModelCatalog.XASR
            !hasCorrection(mode) -> primary
            else -> SpeechModelCatalog.SENSEVOICE
        }
        val streaming = primary == SpeechModelCatalog.PARAFORMER || primary == SpeechModelCatalog.ZIPFORMER || primary == SpeechModelCatalog.XSTREAM
        return Pipeline(primary.takeIf { streaming }, finalizer, wholeSentenceOn && wholeSentenceApplies(mode, chinese))
    }

    fun displayName(model: String): String? = when (model) {
        SpeechModelCatalog.ZIPFORMER -> "Zipformer · 中文"
        SpeechModelCatalog.ZIPFORMER_JA -> "Zipformer · 日语原版"
        SpeechModelCatalog.ZIPFORMER_JA_INT8 -> "Zipformer · 日语轻量"
        SpeechModelCatalog.PARAFORMER -> "Paraformer · 中英"
        SpeechModelCatalog.XSTREAM -> "X-ASR 流式 · 中英"
        SpeechModelCatalog.SENSEVOICE -> "SenseVoice · 多语言"
        else -> null
    }
}
