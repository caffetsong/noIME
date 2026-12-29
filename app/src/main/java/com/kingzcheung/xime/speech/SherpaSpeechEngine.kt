package com.kingzcheung.xime.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import java.io.File

private val CJK_MARK_SPACE = Regex("(?<=[，。？！、；：])\\s+")

/** 0.25 s; X-ASR fails below 1440 samples (see [SherpaSpeechEngine.createXasr]). */
private const val XASR_MIN_SAMPLES = 4000

/** Official sherpa-onnx 1.13.8, matching ASRInput. Each recognizer has one owning worker. */
internal class SherpaSpeechEngine(context: Context, val selection: AsrModelManager.Selection) : LocalSpeechEngine {
    private val appContext: Context = context.applicationContext ?: context
    private val filesDir: File = context.filesDir
    private val noBackupDir: File = context.noBackupFilesDir
    /** X-ASR 用束搜索带用户词（[VoiceWords]）时的热词串；随词表文件变动动态刷新，空串 = 贪心、无热词。 */
    private var xasrHotwords = ""
    private var xasrBpeEnabled = false
    private var xasrWordsRef: List<VoiceWords.Word>? = null
    /**
     * 中文 SenseVoice、有用户词（[VoiceWords]）时：SenseVoice 改由 onnxruntime 直接跑（[SenseVoiceCtc]），听写定稿时给用户词
     * 加分（[CtcHotwordSearch]），字幕照旧贪心；这时不再加载 sherpa-onnx 的 SenseVoice，内存不翻倍。没有用户词时与以前完全相同。
     * 2026-11-15 合成语音测评（asr-lexicon-1115）：300 个用户词召回 106→245（10 dB 93→243），对照句字错率不变、无误加；
     * 不加词时与 sherpa-onnx 字错率相同（9.92 / 9.85，对照 6.08 / 5.97，差别是 onnxruntime 版本间的近似平局）。
     */
    private val noSpinProvider: String = SherpaProvider.cpuNoSpin(appContext)
    private val ctcSenseVoice: Boolean get() = selection.secondDir != null &&
        !SpeechModelCatalog.isJapaneseZipformer(selection.mode) &&
        ((selection.recognitionLanguage == "zh" && (selection.first != null || VoiceWords.forFiles(filesDir).isNotEmpty())) ||
            SenseVoiceQnn.isCandidate(appContext, selection.secondDir))
    private var senseVoiceCtc: SenseVoiceCtc? = null
    private var ctcWords: List<VoiceWords.Word>? = null
    private var ctcSearch: CtcHotwordSearch? = null
    private var online: OnlineRecognizer? = null
    private var offline: OfflineRecognizer? = null
    /** Japanese captions: SenseVoice in Japanese, used only for its punctuation (see projectPunctuation). */
    private var punctuator: OfflineRecognizer? = null
    /** 整句定稿的 X-ASR（只在 [AsrModelManager.Selection.finalizerDir] 存在时加载，代替 SenseVoice）。 */
    private var finalizer: OfflineRecognizer? = null
    private var stream: OnlineStream? = null
    private var vad: Vad? = null
    private var japaneseVad: Vad? = null // Refinement worker only; capture owns the other VAD.
    private val japanese get() = SpeechModelCatalog.isJapaneseZipformer(selection.mode)
    private val paraformer get() = selection.first?.modelType == "paraformer"
    /** X-ASR 480 ms 流式（[SpeechModelCatalog.XSTREAM]）：自带标点，句尾要多补静音。 */
    private val xstream get() = selection.first?.id == SpeechModelCatalog.XSTREAM
    override val hasRefinement get() = selection.first != null && selection.secondDir != null
    override val isStreaming get() = online != null
    override val maxSegmentMs get() = if (japanese) 20000 else super.maxSegmentMs
    override val minimumPauseMs get() = if (japanese) 1000 else super.minimumPauseMs
    override val hasRollingPreview get() = japanese
    override val lockedChinese get() = selection.recognitionLanguage == "zh"
    // Quiet speech validated by VAD must not be vetoed by a recent louder phrase's RMS.
    override val useEnergyPause get() = !japanese && !paraformer
    override val resetDetectorOnPause get() = paraformer
    override val decodeTimeoutMs get() = if (japanese) JapaneseZipformerDecoding.decodeTimeoutMs else super.decodeTimeoutMs
    init {
        try {
            val first = selection.first
            if (japanese) {
                val dir = checkNotNull(selection.firstDir)
                val info = checkNotNull(first)
                offline = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(requireFile(dir, info.encoderFile),
                        requireFile(dir, info.decoderFile), requireFile(dir, info.joinerFile)),
                    tokens = requireFile(dir, "tokens.txt"), numThreads = 2, provider = noSpinProvider),
                    decodingMethod = "greedy_search"))
                japaneseVad = Vad(context.assets, japaneseVadConfig())
            } else if (first != null) {
                val dir = selection.firstDir!!
                fun path(name: String) = requireFile(dir, name)
                fun model(encoder: String) = if (first.modelType == "paraformer") OnlineModelConfig(
                    paraformer = OnlineParaformerModelConfig(encoder, path(first.decoderFile)),
                    tokens = path("tokens.txt"), numThreads = 1, provider = noSpinProvider,
                ) else OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(encoder, path(first.decoderFile), path(first.joinerFile)),
                    tokens = path("tokens.txt"), numThreads = 1, provider = noSpinProvider,
                )
                val loadingAt = System.nanoTime()
                val original = path(first.encoderFile)
                // Zipformer: the pre-optimized copy (see OptimizedEncoder) loads in about 60 % of the time.
                val optimized = if (first.modelType == "transducer") OptimizedEncoder.path(context, dir, first.encoderFile) else null
                online = try {
                    OnlineRecognizer(config = OnlineRecognizerConfig(modelConfig = model(optimized?.absolutePath ?: original), enableEndpoint = false))
                } catch (error: Exception) {
                    if (optimized == null) throw error
                    OptimizedEncoder.reject(context, dir.name)
                    OnlineRecognizer(config = OnlineRecognizerConfig(modelConfig = model(original), enableEndpoint = false))
                }
                android.util.Log.i("NoIME-AsrTiming", "streaming ${first.id} loaded in ${(System.nanoTime() - loadingAt) / 1_000_000} ms " +
                    "optimized=${optimized != null && OptimizedEncoder.path(context, dir, first.encoderFile) != null}")
            }
            // With X-ASR finalizing whole sentences, SenseVoice loads only if something still asks for it.
            // Beside a streaming model it loads in the background (prepareRefinement), so the first words
            // do not wait for it: 2026-10-30, sherpa-onnx 1.13.8 on x86, SenseVoice int8 takes 1.2–2.2 s to load.
            if (selection.secondDir != null && selection.finalizerDir == null) {
                if (japanese) punctuator = createSenseVoice(selection.secondDir)
                else if (online == null) { if (ctcSenseVoice) ctc() else offline = createSenseVoice(selection.secondDir) }
            } else if (selection.finalizerDir != null && online == null && !japanese) {
                // SenseVoice alone with X-ASR downloaded: X-ASR decodes every Chinese sentence, so it loads now
                // (instead of SenseVoice) and the first pause does not wait for it.
                finalizer = createXasr(selection.finalizerDir)
            }
            vad = Vad(context.assets, if (japanese) japaneseVadConfig() else VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
                model = "speech/silero_vad.onnx", threshold = .6f, minSilenceDuration = .064f,
                minSpeechDuration = .15f, windowSize = 512, maxSpeechDuration = 30f), provider = noSpinProvider))
        } catch (error: Throwable) { close(); throw error }
    }

    /**
     * Every engine, keyboard and captions alike, gets the VAD-only quiet-speech gain (target 0.2,
     * at most 16x); recognizers still receive the original PCM. It used to apply only to Paraformer,
     * the default when it was added (2026-10-06); SenseVoice / X-ASR, the default since, got raw
     * frames, so quiet speech and whispers never opened a region and the whole sentence was lost.
     * 2026-11-02 replay (production segmenter, SenseVoice, 30 sentences): -50 dBFS speech 36.1→4.0 %
     * CER (10→0 empty), -55 dBFS whisper 93.0→14.7 % (27→1 empty); normal volume unchanged, and
     * floor / fan / hum / hiss / breath / click noise still produce no text.
     * Captions (2026-10-21, 1.14.77): a tablet at arm's length gave 0 speech frames raw vs 28–110 with the gain.
     */
    override fun detector(): SpeechDetector = object : SpeechDetector {
        private val level = SpeechDetectionLevel()
        override fun speech(frame: FloatArray): Boolean {
            val v = checkNotNull(vad)
            v.acceptWaveform(level.process(frame))
            val active = v.isSpeechDetected()
            while (!v.empty()) v.pop()
            return active
        }
        override fun reset() { vad?.reset(); level.reset() }
    }
    override fun accept(samples: FloatArray): String {
        val recognizer = online ?: return ""
        val s = stream ?: recognizer.createStream().also { stream = it }
        s.acceptWaveform(samples, 16000)
        while (recognizer.isReady(s)) recognizer.decode(s)
        return streamingText(recognizer.getResult(s).text)
    }
    override fun finishStream(): String {
        val recognizer = online ?: return ""
        val s = stream ?: return ""
        try {
            if (selection.first?.modelType == "paraformer") s.setOption("is_final", "1")
            // Zipformer right context / final short chunk. X-ASR 480 ms 只补 0.3 s 会丢句尾字（2026-12-15，中英混说 + 会议
            // 字错率 12.28%；补 0.6 / 0.8 / 1.0 s 为 10.23 / 9.69 / 9.37%）。
            else s.acceptWaveform(FloatArray(if (xstream) 16000 else 4800), 16000)
            s.inputFinished()
            while (recognizer.isReady(s)) recognizer.decode(s)
            return streamingText(recognizer.getResult(s).text)
        } finally { s.release(); stream = null }
    }
    /** X-ASR 流式在中文标点后面带一个空格（「第一， 我就」），去掉；别的模型不出标点，原样。 */
    private fun streamingText(text: String): String = if (xstream) text.replace(CJK_MARK_SPACE, "") else text

    override fun refine(samples: FloatArray): String {
        val recognizer = if (ctcSenseVoice && !japanese) null else refiner()
        if (japanese) return JapaneseZipformerDecoding.decode(samples, recognize = { padded ->
            val s = recognizer!!.createStream()
            try {
                s.acceptWaveform(padded, 16000)
                recognizer.decode(s)
                val r = recognizer.getResult(s)
                JapaneseZipformerDecoding.Output(r.text, r.tokens.toList(), r.timestamps.toList())
            } finally { s.release() }
        }, speech = { pcm ->
            val v = checkNotNull(japaneseVad)
            v.reset()
            val spans = mutableListOf<Pair<Double, Double>>()
            fun drain() { while (!v.empty()) {
                val segment = v.front()
                spans.add(segment.start / 16000.0 to (segment.start + segment.samples.size) / 16000.0)
                v.pop()
            } }
            for (offset in pcm.indices step 512) {
                v.acceptWaveform(pcm.copyOfRange(offset, minOf(offset + 512, pcm.size)).copyOf(512))
                drain()
            }
            v.flush(); drain()
            spans
        })
        if (recognizer == null) return decodeCtc(samples, words = true).let { cleanSenseVoiceText(it.text, it.language) }
        val s = recognizer.createStream()
        try {
            s.acceptWaveform(samples, 16000)
            recognizer.decode(s)
            val result = recognizer.getResult(s)
            return cleanSenseVoiceText(result.text, result.lang)
        } finally { s.release() }
    }
    override fun refinePunctuated(samples: FloatArray): String {
        if (japanese) return refine(samples)
        val xasrPair = selection.finalizerDir?.let { activeXasr(it) }
        if (xasrPair == null && ctcSenseVoice) return decodeCtc(samples, words = true).let { cleanSenseVoiceText(it.text, it.language, keepMarks = true) }
        val recognizer = xasrPair?.first ?: refiner()
        val hotwords = xasrPair?.second.orEmpty()
        val s = if (xasrPair != null && hotwords.isNotEmpty()) recognizer.createStream(hotwords) else recognizer.createStream()
        try {
            s.acceptWaveform(if (xasrPair != null && samples.size < XASR_MIN_SAMPLES) samples.copyOf(XASR_MIN_SAMPLES) else samples, 16000)
            recognizer.decode(s)
            val result = recognizer.getResult(s)
            return cleanSenseVoiceText(result.text, result.lang, keepMarks = true)
        } finally { s.release() }
    }
    override fun refineRich(samples: FloatArray): RichTranscript {
        if (japanese) {
            val words = refine(samples)
            val marks = punctuator ?: return RichTranscript(words, "ja")
            val s = marks.createStream()
            return try {
                s.acceptWaveform(samples, 16000)
                marks.decode(s)
                RichTranscript(com.kingzcheung.xime.speech.caption.projectPunctuation(words, marks.getResult(s).text), "ja")
            } finally { s.release() }
        }
        if (ctcSenseVoice) return decodeCtc(samples, words = false)
        val recognizer = refiner()
        val s = recognizer.createStream()
        try {
            s.acceptWaveform(samples, 16000)
            recognizer.decode(s)
            val result = recognizer.getResult(s)
            return RichTranscript(result.text, result.lang, result.event, result.tokens, result.timestamps)
        } finally { s.release() }
    }
    /** Captions without a streaming model (English SenseVoice, Japanese Zipformer) re-read the sentence so far. */
    override val hasCaptionPreview get() = online == null && (offline != null || senseVoiceCtc != null)

    override fun preview(samples: FloatArray): String {
        if (!japanese && ctcSenseVoice) return decodeCtc(samples, words = false).let { cleanSenseVoiceText(it.text, it.language) }
        val recognizer = checkNotNull(offline)
        if (!japanese) {
            val s = recognizer.createStream()
            return try {
                s.acceptWaveform(samples, 16000)
                recognizer.decode(s)
                val r = recognizer.getResult(s)
                cleanSenseVoiceText(r.text, r.lang)
            } finally { s.release() }
        }
        val s = recognizer.createStream()
        try {
            val padded = FloatArray(samples.size + JapaneseZipformerDecoding.paddingSamples * 2)
            samples.copyInto(padded, JapaneseZipformerDecoding.paddingSamples)
            s.acceptWaveform(padded, 16000)
            recognizer.decode(s)
            val r = recognizer.getResult(s)
            return JapaneseZipformerDecoding.spaced(JapaneseZipformerDecoding.Output(r.text, r.tokens.toList(), r.timestamps.toList()))
        } finally { s.release() }
    }
    override fun reset() { stream?.release(); stream = null; vad?.reset() }
    /** 阶梯释放后在第一次定稿时重新加载 SenseVoice；日语模型本身就是离线识别器，不在此释放。 */
    private fun refiner(): OfflineRecognizer = offline ?: run {
        check(!japanese)
        senseVoiceCtc?.close(); senseVoiceCtc = null
        createSenseVoice(checkNotNull(selection.secondDir)).also { offline = it }
    }
    override val refinementLoaded: Boolean get() = japanese || online == null ||
        (if (selection.finalizerDir != null) finalizer != null else selection.secondDir == null || offline != null || senseVoiceCtc != null)
    override fun prepareRefinement() {
        if (refinementLoaded) return
        val loadingAt = System.nanoTime()
        val xasr = selection.finalizerDir
        if (xasr != null) finalizer = createXasr(xasr) else if (ctcSenseVoice) ctc() else refiner()
        android.util.Log.i("NoIME-AsrTiming", "second pass ${if (xasr != null) "X-ASR" else "SenseVoice"} loaded in background in " +
            "${(System.nanoTime() - loadingAt) / 1_000_000} ms")
    }
    override fun releaseRefinement(): Boolean {
        if (japanese || selection.first == null || selection.secondDir == null) return false
        if (offline == null && finalizer == null && senseVoiceCtc == null) return false
        offline?.release(); offline = null
        senseVoiceCtc?.close(); senseVoiceCtc = null
        finalizer?.release(); finalizer = null
        xasrBpeEnabled = false; xasrWordsRef = null; xasrHotwords = ""
        return true
    }
    // The X-ASR int8 export aborts in its encoder (Reshape) on inputs of 40.2 s or more (2026-10-30 scan,
    // 25–48 s in 0.16 s steps; none below). Whole-sentence regions stop at 30 s and re-read blocks at 28 s.
    // It also fails (Conv input shape) below 1440 samples, so shorter input is padded with silence.
    // 用户词（VoiceWords）：有词且 bpe.model 能导出 bpe.vocab 时改用束搜索 + 每次识别带热词。2026-11-15 合成语音
    // 测评（asr-lexicon-1115）：300 个用户词召回 137→197，对照句字错率 5.97→6.01、无误加，每句多约 25 ms。
    private fun activeXasr(dir: File): Pair<OfflineRecognizer, String> {
        val latest = if (selection.recognitionLanguage == "zh") VoiceWords.forFiles(filesDir) else emptyList()
        // 加载时还没有用户词的，有了词重新加载一次；带着词加载过、词表却建不出来的不再试，否则每句话都要重新加载模型。
        if (finalizer == null || (!xasrBpeEnabled && xasrWordsRef.isNullOrEmpty() && latest.isNotEmpty() &&
                File(dir, "bpe.model").isFile)) {
            finalizer?.release(); finalizer = null
            finalizer = createXasr(dir)
        } else if (xasrBpeEnabled && latest !== xasrWordsRef) {
            xasrWordsRef = latest
            xasrHotwords = VoiceWords.transducerHotwords(latest)
        }
        return checkNotNull(finalizer) to xasrHotwords
    }

    private fun createXasr(dir: File): OfflineRecognizer {
        val words = if (selection.recognitionLanguage == "zh") VoiceWords.forFiles(filesDir) else emptyList()
        val vocab = if (words.isEmpty()) null else File(dir, "bpe.model").takeIf { it.isFile }?.let { BpeVocab.fileFor(it, noBackupDir) }
        xasrBpeEnabled = vocab != null
        xasrWordsRef = words
        xasrHotwords = if (vocab != null) VoiceWords.transducerHotwords(words) else ""
        return OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(requireFile(dir, "encoder-epoch-99-avg-1.int8.onnx"),
                requireFile(dir, "decoder-epoch-99-avg-1.onnx"), requireFile(dir, "joiner-epoch-99-avg-1.int8.onnx")),
            tokens = requireFile(dir, "tokens.txt"), numThreads = 2, provider = noSpinProvider,
            modelingUnit = if (vocab != null) "bpe" else "", bpeVocab = vocab?.absolutePath ?: ""),
            decodingMethod = if (vocab != null) "modified_beam_search" else "greedy_search",
            hotwordsScore = VoiceWords.CELL_SCORE))
    }
    private fun ctc(): SenseVoiceCtc = senseVoiceCtc ?: run {
        offline?.release(); offline = null
        SenseVoiceCtc(checkNotNull(selection.secondDir), context = appContext, language = selection.recognitionLanguage)
            .also { senseVoiceCtc = it }
    }

    /** 逐处融合的判定模型和调度表（assets/speech/，两端共用）。 */
    private val fusionModel by lazy { FusionModel.load(appContext) }
    private val policy by lazy { SpeechPolicy.load(appContext) }
    private val firstModel get() = SpeechPlanner.policyId(selection.first?.id)

    /**
     * 二次校正逐处融合（[EvidenceFusion]，speech-arch-1214）：第二遍照常解码（有用户词时用户词在解码里加分，这是真的
     * 解码热词，跟着声音一起打分），再和首遍 [first] 每一处分歧交给判定模型。用户词所在位置不再无条件保护。
     * 调度表里这一对（首遍>SenseVoice）实测融合不更好时直接用第二遍。只在中文、有流式首遍、SenseVoice 由 onnxruntime
     * 跑时可用；整句定稿交给 X-ASR 时（[punctuated] 且已下载）返回 null，调用方照旧 [refine] / [refinePunctuated]。
     */
    override fun refineAgainst(samples: FloatArray, first: String, punctuated: Boolean): String? {
        if (japanese || !ctcSenseVoice || online == null) return null
        if (punctuated && selection.finalizerDir != null) return null
        val sv = ctc()
        val r = sv.run(samples)
        val words = VoiceWords.forFiles(filesDir)
        val ids = if (words.isEmpty()) greedy(r.frames) else withUserWords(sv, words, r.frames)
        val second = sv.text(ids)
        return cleanSenseVoiceText(fuseWith(first, second, r.frames, sv, samples.size), r.lang, keepMarks = punctuated)
    }

    /** 首遍 [first] 与 SenseVoice 结果 [second] 逐处融合；调度表说这一对不融合（或这种语言没测过）时原样返回 [second]。 */
    private fun fuseWith(first: String, second: String, frames: List<CtcHotwordSearch.Frame>, sv: SenseVoiceCtc, samples: Int): String {
        val model = firstModel ?: return second
        // 只在调度表里这种语言、这一对实测融合更好时才融合（现在只有中文有实测）；否则直接用第二遍。
        val language = SpeechPlanner.spoken(selection.recognitionLanguage)
        if (policy.pair(language, model, SpeechPlanner.ACOUSTIC_SCORER)?.fuse != true || frames.isEmpty()) return second
        val startedAt = System.nanoTime()
        val scorer = CtcScorer(frames, SenseVoiceCtc.BLANK)
        val decision = EvidenceFusion.fuse(fusionModel, first, second, model, SpeechPlanner.ACOUSTIC_SCORER,
            samples / 16000.0) { text -> sv.encodeText(text)?.let(scorer::logLikelihood) }
        android.util.Log.i("CyIME-AsrFusion", "regions=${decision.regions} keptFirst=${decision.keptFirst} " +
            "frames=${frames.size} ms=${(System.nanoTime() - startedAt) / 1_000_000}")
        return decision.text
    }

    /**
     * 字幕一句说完：SenseVoice 贪心结果与流式预览 [preview] 逐处融合（与听写同一个判定模型）。
     * 做不了（没有流式、不是中文 CTC）时返回 null，调用方照旧 [refineRich]。
     */
    override fun refineRichAgainst(samples: FloatArray, preview: String): RichTranscript? {
        if (japanese || !ctcSenseVoice || online == null || preview.isBlank()) return null
        val sv = ctc()
        val r = sv.run(samples)
        val ids = ArrayList<Int>(); val times = ArrayList<Float>(); var prev = -1
        r.frames.forEachIndexed { t, f ->
            val id = f.ids[0]
            if (id != prev && id != SenseVoiceCtc.BLANK) { ids.add(id); times.add(t * 0.06f) }
            prev = id
        }
        val second = sv.text(ids.toIntArray())
        val fused = fuseWith(preview, second, r.frames, sv, samples.size)
        // 逐字时间只描述 SenseVoice 自己的文字；融合换回了首遍的字时不带时间。
        return if (fused == second) RichTranscript(second, r.lang, r.event, Array(ids.size) { sv.tokens[ids[it]] }, times.toFloatArray())
            else RichTranscript(fused, r.lang, r.event)
    }

    private val plainSearch = CtcHotwordSearch(emptyList())

    /** 给用户词加分解一遍；只在听不清的地方让词表改结果（[CtcHotwordSearch.searchGated]，[VoiceWords.SV_ACOUSTIC_GATE]）。 */
    private fun withUserWords(sv: SenseVoiceCtc, words: List<VoiceWords.Word>, frames: List<CtcHotwordSearch.Frame>): IntArray {
        val search = ctcSearch?.takeIf { ctcWords === words } ?: CtcHotwordSearch(words.mapNotNull { w ->
            sv.encode(w.text)?.let { it to if (w.user) VoiceWords.SV_USER_LAMBDA else VoiceWords.SV_CELL_LAMBDA }
        }).also { ctcSearch = it; ctcWords = words }
        return search.searchGated(frames, plainSearch, VoiceWords.SV_ACOUSTIC_GATE, SenseVoiceCtc.BLANK)
    }

    private fun greedy(frames: List<CtcHotwordSearch.Frame>): IntArray {
        val ids = ArrayList<Int>(); var prev = -1
        for (f in frames) { val id = f.ids[0]; if (id != prev && id != SenseVoiceCtc.BLANK) ids.add(id); prev = id }
        return ids.toIntArray()
    }

    /** [words]：给用户词加分（听写）；false 为贪心（字幕），与 sherpa-onnx 的 SenseVoice 输出同形：文字、语种、事件、token 与起始秒数。 */
    private fun decodeCtc(samples: FloatArray, words: Boolean): RichTranscript {
        val sv = ctc()
        val r = sv.run(samples)
        if (words && selection.recognitionLanguage == "zh") {
            return RichTranscript(sv.text(withUserWords(sv, VoiceWords.forFiles(filesDir), r.frames)), r.lang, r.event)
        }
        val ids = ArrayList<Int>(); val times = ArrayList<Float>(); var prev = -1
        r.frames.forEachIndexed { t, f ->
            val id = f.ids[0]
            if (id != prev && id != SenseVoiceCtc.BLANK) { ids.add(id); times.add(t * 0.06f) }
            prev = id
        }
        return RichTranscript(sv.text(ids.toIntArray()), r.lang, r.event,
            Array(ids.size) { sv.tokens[ids[it]] }, times.toFloatArray())
    }
    private fun createSenseVoice(dir: File) = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
        senseVoice = OfflineSenseVoiceModelConfig(
            model = requireFile(dir, "model.int8.onnx"), language = selection.recognitionLanguage, useInverseTextNormalization = true),
        // Runs only at a pause/stop, beside the one streaming thread; two threads shorten the final wait.
        tokens = requireFile(dir, "tokens.txt"), numThreads = 2, provider = noSpinProvider,
    )))
    override fun close() { senseVoiceCtc?.close(); senseVoiceCtc = null; reset(); online?.release(); online = null; offline?.release(); offline = null; finalizer?.release(); finalizer = null; punctuator?.release(); punctuator = null; vad?.release(); vad = null; japaneseVad?.release(); japaneseVad = null }
    private fun japaneseVadConfig() = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
        model = "speech/silero_vad.onnx", threshold = .5f, minSilenceDuration = .2f,
        minSpeechDuration = .15f, windowSize = 512, maxSpeechDuration = 30f), provider = noSpinProvider)
    private fun requireFile(dir: File, name: String): String = File(dir, name).also {
        require(it.isFile && it.length() > 0) { "语音模型文件缺失：$name" }
    }.absolutePath
}
