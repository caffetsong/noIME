package com.kingzcheung.xime.speech.caption

import com.kingzcheung.xime.speech.LocalSpeechEngine
import com.kingzcheung.xime.speech.ResidentSession
import com.kingzcheung.xime.speech.SpeechBoundary
import com.kingzcheung.xime.speech.SpeechDetector
import com.kingzcheung.xime.speech.SpeechSegmenter
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live-caption session: the same engine and segmenter as dictation, but every segment is its
 * own event with a start/end time, a second-pass final and, separately, a speaker label.
 * Unlike [com.kingzcheung.xime.speech.LocalSpeechSession] a late or failed refinement only
 * affects that segment; a caption session runs for hours and must never stop on one timeout.
 */
internal class CaptionSpeechSession(
    private val engine: LocalSpeechEngine,
    private val tracker: SpeakerTracker?,
    private val embed: EmbeddingSource?,
    private val listener: Listener,
    private val minimumPauseMs: Int = 400,
    private val refineTimeoutMs: Long = 8000,
    /** 「二次校正」开着时的大模型校正；null = 不校正。 */
    private val corrector: CaptionCorrector? = null,
) : ResidentSession {
    interface Listener {
        fun onSegment(id: Long, text: String, startMs: Long, endMs: Long, boundary: SpeechBoundary, confirmed: Boolean, event: String)
        fun onSpeaker(id: Long, speakerId: Int, confident: Boolean)
        fun onError(message: String)
    }

    private fun worker(name: String, capacity: Int) = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(capacity), { task -> Thread(task, name).apply { isDaemon = true } })
    private val audio = worker("NoIME-Caption", 100)
    private val refinement = worker("NoIME-CaptionRefine", 4)
    private val speaker = worker("NoIME-Speaker", 12) // windows and probes
    private val lifecycle = Any()
    private val abandoned = AtomicBoolean(false)
    init {
        // Same as dictation: captions start on the streaming model while SenseVoice loads on its own worker.
        if (engine.hasRefinement && engine.isStreaming && !engine.refinementLoaded) refinement.execute {
            if (!abandoned.get()) try { engine.prepareRefinement() } catch (_: Exception) { }
        }
    }
    private var accepting = true

    // Region bookkeeping on the audio worker only.
    private var processedSamples = 0L
    private var activeId = 0L
    private var regionSamples = 0
    private var regionStartSample = 0L
    // Frames handed to onAudio before the next VAD call are the segmenter's pre-roll burst.
    private var detectorCalls = 0L
    private var burstCall = -1L
    private var burstSamples = 0
    private var lastFrameSpeech = false
    private var speechFrames = 0
    @Volatile private var lastPreview = ""
    private val ended: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    // Region audio for the re-read preview of engines without a streaming model (audio worker only).
    private val regionAudio = ArrayList<FloatArray>()
    private var previewedSamples = 0
    private val previewBusy = AtomicBoolean(false)

    // Last 3 s of audio and per-frame VAD flags for the speaker windows (audio worker only).
    private val ring = FloatArray(48000)
    private val ringSpeech = BooleanArray(48000 / 512)
    private var ringFrames = 0L
    private var lastWindowEnd = 0L

    private val detector = engine.captionDetector()
    private val wrapped = object : SpeechDetector {
        override fun speech(frame: FloatArray): Boolean {
            detectorCalls++
            return detector.speech(frame).also { lastFrameSpeech = it; ringSpeech[(ringFrames++ % ringSpeech.size).toInt()] = it }
        }
        override fun reset() = detector.reset()
    }
    // Sentence cutting measured on continuous FLEURS speech through this segmenter + SenseVoice
    // (2026-10-27, D:/CyIME-Data/tmp/caption-asr): the energy-floor pause cut quiet speech away and
    // 5 s / 0.4 s pieces broke sentences — English 14.0% word errors (7.5% on whole sentences),
    // Chinese 8.4%. Up to 12 s, 0.6 s pauses, Silero only: English 8.4%, Chinese 7.3%. Turn changes
    // inside a longer sentence are still split by the speaker probes (emitFinal).
    private val segmenter: SpeechSegmenter by lazy { SpeechSegmenter(wrapped,
        maxSegmentMs = CAPTION_MAX_SEGMENT_MS,
        onAudio = { id, samples -> onAudio(id, samples) },
        onEnd = { id, samples, boundary -> endRegion(id, samples, boundary) },
        minimumPauseMs = maxOf(minimumPauseMs, CAPTION_MIN_PAUSE_MS),
        useEnergyPause = false, resetDetectorOnPause = engine.resetDetectorOnPause,
        // The final text comes from re-reading the region, so the carried pause is decoded once.
        carryPauseTail = engine.hasRefinement || !engine.isStreaming) }

    private fun onAudio(id: Long, samples: FloatArray) {
        if (id != activeId) {
            activeId = id; regionSamples = 0; burstCall = detectorCalls; burstSamples = 0; lastPreview = ""
            regionAudio.clear(); previewedSamples = 0
            speechFrames = if (lastFrameSpeech) 1 else 0
            lastFrameSpeech = false
        } else if (lastFrameSpeech) { speechFrames++; lastFrameSpeech = false }
        val inBurst = detectorCalls == burstCall
        if (inBurst) burstSamples += samples.size
        regionSamples += samples.size
        if (inBurst) regionStartSample = processedSamples - burstSamples
        provisionalSpeaker(id)
        if (!engine.isStreaming && engine.hasCaptionPreview) {
            regionAudio.add(samples)
            // Japanese (Zipformer) and English (SenseVoice) have no streaming model: the sentence so far
            // is re-read about every 0.6 s while the worker is free, so words still appear while spoken.
            if (regionSamples - previewedSamples >= PREVIEW_STEP && refinement.queue.isEmpty() && previewBusy.compareAndSet(false, true)) {
                previewedSamples = regionSamples
                val snapshot = FloatArray(regionSamples)
                var offset = 0
                for (chunk in regionAudio) { chunk.copyInto(snapshot, offset); offset += chunk.size }
                val fromMs = regionStartSample / 16
                val toMs = processedSamples / 16
                try {
                    refinement.execute {
                        try {
                            if (abandoned.get() || id in ended) return@execute
                            val text = cleanCaptionText(engine.preview(snapshot))
                            if (id !in ended && text.isNotEmpty() && text != lastPreview) {
                                lastPreview = text
                                listener.onSegment(id, text, fromMs, toMs, SpeechBoundary.PAUSE, false, "")
                            }
                        } catch (_: Exception) { } finally { previewBusy.set(false) }
                    }
                } catch (_: RejectedExecutionException) { previewBusy.set(false) }
            }
        }
        if (engine.isStreaming) {
            val text = cleanCaptionText(engine.accept(samples))
            segmenter.charactersPerSecond = text.length / (regionSamples / 16000f).coerceAtLeast(.5f)
            if (text != lastPreview) {
                lastPreview = text
                listener.onSegment(id, text, regionStartSample / 16, processedSamples / 16, SpeechBoundary.PAUSE, false, "")
            }
        }
    }

    override fun acceptPcm(bytes: ByteArray) {
        require(bytes.size % 2 == 0) { "PCM 必须是 16 位单声道" }
        val samples = FloatArray(bytes.size / 2) { i ->
            (((bytes[i * 2 + 1].toInt() shl 8) or (bytes[i * 2].toInt() and 255)).toShort()).toFloat() / 32768f
        }
        synchronized(lifecycle) {
            if (!accepting || abandoned.get()) return
            try {
                audio.execute {
                    if (abandoned.get()) return@execute
                    try {
                        for (x in samples) { ring[(processedSamples % ring.size).toInt()] = x; processedSamples++ }
                        segmenter.accept(samples)
                        if (processedSamples - lastWindowEnd >= SpeakerTracker.HOP_MS * 16) speakerWindow()
                        if (processedSamples - lastProbeEnd >= PROBE_HOP_MS * 16) speakerProbe()
                        if (tracker != null && processedSamples - lastRegroupAt >= REGROUP_EVERY_MS * 16) {
                            lastRegroupAt = processedSamples
                            try { speaker.execute { if (!abandoned.get()) regroup() } } catch (_: RejectedExecutionException) { }
                        }
                    } catch (e: Exception) { listener.onError("语音处理失败：${e.message}") }
                }
            } catch (_: RejectedExecutionException) {
                // Dropping a chunk loses 100 ms of audio; stopping the session would lose the evening.
                listener.onError("语音处理跟不上录音，丢弃了一段音频")
            }
        }
    }

    /** The last 2 s of audio, if mostly speech, goes to the speaker worker. */
    private fun speakerWindow(force: Boolean = false) {
        val tracker = tracker ?: return
        val embed = embed ?: return
        val length = (SpeakerTracker.WINDOW_MS * 16).toInt()
        if (processedSamples < length) return
        if (!force && processedSamples - lastWindowEnd < SpeakerTracker.HOP_MS * 16) return
        val frames = length / 512
        var voiced = 0
        for (k in 1..frames) if (ringSpeech[((ringFrames - k).mod(ringSpeech.size.toLong())).toInt()]) voiced++
        lastWindowEnd = processedSamples
        if (voiced < frames * 2 / 5) return
        val audio = FloatArray(length) { i -> ring[((processedSamples - length + i) % ring.size).toInt()] }
        val endMs = processedSamples / 16
        try {
            speaker.execute {
                if (abandoned.get()) return@execute
                val print = timedEmbed(embed, audio) ?: return@execute
                publish(tracker.addWindow(endMs - SpeakerTracker.WINDOW_MS, endMs, print))
            }
        } catch (_: RejectedExecutionException) { speakerDrops.incrementAndGet() /* a skipped window only delays labels */ }
    }

    private var lastProbeEnd = 0L
    private var lastRegroupAt = 0L

    /**
     * Every 5 s, looking back: the last five minutes of windows are grouped again at once
     * ([SpeakerTracker.recluster]), which pulls apart voices the running averages folded together and
     * joins one voice that was split; then a "person" holding under 3 s of speech joins whoever they
     * sound like. Replaces the 15 s long-print merge, which joined two people whose prints were already
     * mixed and cost up to 20 s of audio per person to embed again.
     */
    private fun regroup() {
        val tracker = tracker ?: return
        publish(tracker.recluster())
        publish(tracker.absorbFragments())
    }

    // Speaker-thread load, logged every 30 s as numbers only (no text, no audio): checks on the device
    // that windows plus 0.25 s probes keep up, i.e. busy time well under the 30 s and few drops.
    private val speakerDrops = java.util.concurrent.atomic.AtomicInteger()
    private var speakerBusyNanos = 0L
    private var speakerEmbeds = 0
    private var speakerLogAt = System.nanoTime()

    /** Speaker worker only. */
    private fun timedEmbed(embed: EmbeddingSource, audio: FloatArray): FloatArray? {
        val started = System.nanoTime()
        val print = try { embed.embed(audio) } catch (e: Exception) { null }
        val now = System.nanoTime()
        speakerBusyNanos += now - started; speakerEmbeds++
        if (now - speakerLogAt >= 30_000_000_000L) {
            com.kingzcheung.xime.util.FileLogger.i("CaptionSpeaker", "30s embeds=$speakerEmbeds busyMs=${speakerBusyNanos / 1_000_000} " +
                "avgMs=${if (speakerEmbeds == 0) 0 else speakerBusyNanos / 1_000_000 / speakerEmbeds} dropped=${speakerDrops.getAndSet(0)}")
            speakerBusyNanos = 0L; speakerEmbeds = 0; speakerLogAt = now
        }
        return print
    }

    /**
     * The last 0.75 s, every 0.25 s, if mostly speech: matched against known voices to place quick turn
     * changes (2 s windows straddle them). PC replay of 20 tight two-person dialogues: speaker
     * errors 17.1% → 11.4%, a single voice still never split (docs/development/caption-mode-20261016.md).
     */
    private fun speakerProbe() {
        val tracker = tracker ?: return
        val embed = embed ?: return
        val length = (PROBE_MS * 16).toInt()
        lastProbeEnd = processedSamples
        if (processedSamples < length) return
        val frames = length / 512
        var voiced = 0
        for (k in 1..frames) if (ringSpeech[((ringFrames - k).mod(ringSpeech.size.toLong())).toInt()]) voiced++
        if (voiced < frames / 2) return
        val audio = FloatArray(length) { i -> ring[((processedSamples - length + i) % ring.size).toInt()] }
        val endMs = processedSamples / 16
        try {
            speaker.execute {
                if (abandoned.get()) return@execute
                val print = timedEmbed(embed, audio) ?: return@execute
                publish(tracker.addProbe(endMs - PROBE_MS, endMs, print))
            }
        } catch (_: RejectedExecutionException) { speakerDrops.incrementAndGet() /* a skipped probe falls back to the 2 s windows */ }
    }

    private var provisionalFor = 0L

    /**
     * The sentence still being spoken goes on the track of the voice the windows hear right now
     * (marked not confident); the final label replaces it when the sentence ends. Without this,
     * a long monologue sat in a grey "正在说" row for seconds and looked like nobody's words.
     */
    private fun provisionalSpeaker(id: Long) {
        val tracker = tracker ?: return
        if (provisionalFor == id) return
        val recent = tracker.lastWindowEndMs
        if (recent < 0 || processedSamples / 16 - recent > 3000) return
        val who = tracker.lastWindowSpeaker
        if (who <= 0) return
        provisionalFor = id
        listener.onSpeaker(id, who, false)
    }

    /** The final text of a sentence, held until its speaker label is known so it can be split. */
    private class Final(val text: String, val tokens: Array<String>, val times: FloatArray, val startMs: Long, val endMs: Long,
        val boundary: SpeechBoundary, val event: String)

    private val join = Any()
    private val finals = HashMap<Long, Final>()
    private val firstLabels = HashMap<Long, SpeakerTracker.Label>()

    private fun publish(labels: List<SpeakerTracker.Label>) {
        for (label in labels) {
            if (!label.initial) { listener.onSpeaker(label.segmentId, label.speakerId, true); continue }
            val final = synchronized(join) {
                finals.remove(label.segmentId) ?: run { firstLabels[label.segmentId] = label; null }
            }
            if (final == null) listener.onSpeaker(label.segmentId, label.speakerId, true) else emitFinal(label.segmentId, final, label)
        }
    }

    // 等二次校正的句子音频，定稿发出时取走（句子被拆给两个人时不校正）。
    private val correctionAudio = java.util.concurrent.ConcurrentHashMap<Long, FloatArray>()

    /** A whole sentence's final text goes out; with 「二次校正」 on it is then queued for the large model. */
    private fun emitWhole(id: Long, text: String, startMs: Long, endMs: Long, boundary: SpeechBoundary, event: String) {
        listener.onSegment(id, text, startMs, endMs, boundary, true, event)
        val audio = correctionAudio.remove(id) ?: return
        // A refinement backlog already timed this sentence out: the phone is behind, do not add work.
        if (corrector == null || event == "timeout" || abandoned.get()) return
        corrector.submit(audio, text, System.nanoTime() / 1_000_000L) { better ->
            if (!abandoned.get()) listener.onSegment(id, better, startMs, endMs, boundary, true, CaptionCorrector.EVENT)
        }
    }

    /** Final text arrives (refinement or its fallback): emit now if the label is known, else hold it briefly. */
    private fun deliverFinal(id: Long, final: Final) {
        if (tracker == null) { emitWhole(id, final.text, final.startMs, final.endMs, final.boundary, final.event); return }
        val label = synchronized(join) { firstLabels.remove(id) ?: run { finals[id] = final; null } }
        if (label != null) { emitFinal(id, final, label); return }
        // The speaker worker has already queued this sentence's windows; behind them, label it with what
        // is known (so it can still be split between two voices), else release the text unsplit. Without
        // the first step a sentence whose last window came late was always shown whole: PC replay
        // 2026-11-06, 2 of 7 sentences of a quick two-person exchange never split.
        try {
            speaker.execute {
                if (!abandoned.get()) tracker.labelNow(id).let { if (it.isNotEmpty()) publish(it) }
                val held = synchronized(join) { finals.remove(id) } ?: return@execute
                emitWhole(id, held.text, held.startMs, held.endMs, held.boundary, held.event)
            }
        } catch (_: RejectedExecutionException) {
            val held = synchronized(join) { finals.remove(id) } ?: return
            emitWhole(id, held.text, held.startMs, held.endMs, held.boundary, held.event)
        }
    }

    /**
     * Two people without a pause between them land in one recognition segment. When the speaker
     * windows inside it change voice, the text is cut at that time (SenseVoice token times, or in
     * proportion to time when there are none) and each piece goes to its own speaker.
     */
    private fun emitFinal(id: Long, final: Final, label: SpeakerTracker.Label) {
        val runs = steadyRuns(label.runs, final.endMs)
        val pieces = if (runs.size > 1) mergeShortPieces(splitByTime(final, runs)) else emptyList()
        if (pieces.size <= 1) {
            emitWhole(id, final.text, final.startMs, final.endMs, final.boundary, final.event)
            listener.onSpeaker(id, label.speakerId, true)
            return
        }
        correctionAudio.remove(id)
        pieces.forEachIndexed { k, (speakerId, from, to, text) ->
            val pieceId = if (k == 0) id else SPLIT_BASE + id * 16 + k
            listener.onSegment(pieceId, text, from, to, final.boundary, true, if (k == 0) final.event else "")
            listener.onSpeaker(pieceId, speakerId, true)
            tracker?.register(pieceId, from, to, speakerId)
        }
    }

    internal data class Piece(val speakerId: Int, val fromMs: Long, val toMs: Long, val text: String)

    private fun splitByTime(final: Final, runs: List<Pair<Int, Long>>): List<Piece> {
        val bounds = runs.mapIndexed { i, (who, from) -> Triple(who, from, if (i + 1 < runs.size) runs[i + 1].second else final.endMs) }
        val texts = if (final.tokens.isNotEmpty() && final.tokens.size == final.times.size) {
            bounds.map { (_, from, to) ->
                val joined = buildString {
                    for (i in final.tokens.indices) {
                        val t = final.startMs + (final.times[i] * 1000).toLong()
                        if (t >= from && (t < to || to == final.endMs)) append(final.tokens[i].replace('▁', ' '))
                    }
                }
                cleanCaptionText(joined)
            }
        } else {
            // No token times: cut the characters in proportion to each voice's share of the time.
            val total = (final.endMs - final.startMs).coerceAtLeast(1)
            var cursor = 0
            bounds.mapIndexed { i, (_, from, to) ->
                val end = if (i == bounds.lastIndex) final.text.length
                    else (cursor + final.text.length * (to - from) / total).toInt().coerceIn(cursor, final.text.length)
                final.text.substring(cursor, end).trim().also { cursor = end }
            }
        }
        // Never invent or drop words: if the pieces lost text (rare tokenizer mismatch), keep it whole.
        if (texts.joinToString("").filter { it.isLetterOrDigit() }.length < final.text.filter { it.isLetterOrDigit() }.length * 0.8) return emptyList()
        return bounds.zip(texts).filter { it.second.isNotBlank() }.map { (b, text) -> Piece(b.first, b.second, b.third, text) }
    }

    private fun endRegion(id: Long, samples: FloatArray, boundary: SpeechBoundary) {
        ended.add(id)
        val startMs = regionStartSample / 16
        val endMs = processedSamples / 16
        val preview = if (engine.isStreaming) cleanCaptionText(engine.finishStream()) else lastPreview
        regionAudio.clear()
        // The preview stays live (not closed) until the final text and its speaker are both known.
        listener.onSegment(id, preview, startMs, endMs, boundary, false, "")
        // Labelled before the text is decoded: a fast second pass used to queue its "release unsplit"
        // fallback on the speaker worker ahead of this sentence, so it was never split between two
        // voices (PC replay 2026-11-06: 8 of 12 sentences of one quick two-person exchange).
        if (tracker != null) {
            // Cover the sentence's tail, then group again (so its voices and split points come from the
            // look-back groups, not from averages that drifted since) and label it.
            speakerWindow(force = true)
            try {
                speaker.execute { if (!abandoned.get()) { publish(tracker.recluster()); publish(tracker.addSegment(id, startMs, endMs)) } }
            } catch (_: RejectedExecutionException) { }
        }
        if (corrector != null) {
            if (correctionAudio.size > 8) correctionAudio.clear() // finals never came back for these
            correctionAudio[id] = samples
        }
        val needsRefine = engine.hasRefinement || !engine.isStreaming
        if (!needsRefine) deliverFinal(id, Final(preview, emptyArray(), FloatArray(0), startMs, endMs, boundary, ""))
        if (needsRefine) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(refineTimeoutMs)
            try {
                refinement.execute {
                    if (abandoned.get()) return@execute
                    try {
                        check(System.nanoTime() < deadline) { "离线识别积压" }
                        // 有流式预览时第二遍与预览逐处融合（与听写同一个判定模型），不整句替换。
                        val rich = engine.refineRichAgainst(samples, preview) ?: engine.refineRich(samples)
                        val refined = cleanCaptionText(rich.text, rich.language)
                        val event = captionEvent(rich.event)
                        val text = chooseFinal(preview, refined, chineseOnly = engine.lockedChinese)
                        // Token times only describe SenseVoice's own text.
                        val timed = text == refined
                        deliverFinal(id, Final(text, if (timed) rich.tokens else emptyArray(), if (timed) rich.timestamps else FloatArray(0),
                            startMs, endMs, boundary, event))
                    } catch (e: Exception) {
                        // Keep the preview as the final text for this segment only.
                        deliverFinal(id, Final(preview, emptyArray(), FloatArray(0), startMs, endMs, boundary, "timeout"))
                    }
                }
            } catch (_: RejectedExecutionException) {
                deliverFinal(id, Final(preview, emptyArray(), FloatArray(0), startMs, endMs, boundary, "timeout"))
            }
        }
        if (tracker == null) listener.onSpeaker(id, CaptionSpeakers.SINGLE, true)
    }

    override fun finish(): String {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(refineTimeoutMs + 2000)
        synchronized(lifecycle) {
            if (accepting) {
                accepting = false
                val queued = audio.queue.offer(Runnable {
                    if (!abandoned.get()) try { segmenter.finishInput() }
                    catch (e: Exception) { listener.onError("语音收尾失败：${e.message}") }
                }, 100, TimeUnit.MILLISECONDS)
                if (!queued) audio.queue.clear()
                audio.prestartCoreThread()
                audio.shutdown()
            }
        }
        fun remaining() = (deadline - System.nanoTime()).coerceAtLeast(0)
        audio.awaitTermination(remaining(), TimeUnit.NANOSECONDS)
        refinement.shutdown()
        refinement.awaitTermination(remaining(), TimeUnit.NANOSECONDS)
        tracker?.let { t -> try { speaker.execute { publish(t.settle()) } } catch (_: RejectedExecutionException) { } }
        speaker.shutdown()
        speaker.awaitTermination(remaining(), TimeUnit.NANOSECONDS)
        // The last sentence's correction finishes if it fits in what is left of the wait, else it is dropped.
        corrector?.shutdown(clear = false, waitMs = TimeUnit.NANOSECONDS.toMillis(remaining()))
        abandoned.set(true)
        return ""
    }

    override fun cancel() {
        abandoned.set(true)
        synchronized(lifecycle) { accepting = false; audio.queue.clear(); audio.shutdown() }
        refinement.queue.clear(); refinement.shutdown()
        speaker.queue.clear(); speaker.shutdown()
        corrector?.shutdown(clear = true)
    }

    override fun awaitIdle() {
        while (!audio.awaitTermination(1, TimeUnit.SECONDS)) { }
        while (!refinement.awaitTermination(1, TimeUnit.SECONDS)) { }
        while (!speaker.awaitTermination(1, TimeUnit.SECONDS)) { }
        corrector?.let { c -> c.shutdown(clear = false); while (!c.awaitTermination(1_000L)) { } }
        engine.reset()
    }

    override val isIdle: Boolean get() = audio.isTerminated && refinement.isTerminated && speaker.isTerminated &&
        (corrector?.isTerminated ?: true)
}

internal object CaptionSpeakers { const val SINGLE = 0 }

/** Ids of sentence pieces split off at a change of voice; far above anything the segmenter numbers. */
internal const val SPLIT_BASE = 1L shl 40

/** A voice heard for less than this inside one sentence is not a turn of its own (see [steadyRuns]). */
internal const val MIN_TURN_MS = 1_500L
/** A piece with fewer letters than this is joined to its neighbour (see [mergeShortPieces]). */
internal const val MIN_PIECE_LETTERS = 4

/**
 * The voices inside one sentence with every stretch shorter than [MIN_TURN_MS] given to the voice
 * before it (the first stretch to the one after), shortest first. The tracker samples every 250 ms
 * and a 500 ms wobble already counted as a change, so one sentence came out as a name per word
 * (user 2026-12-07: 「每个人一个字 不知道怎么分的」).
 */
internal fun steadyRuns(runs: List<Pair<Int, Long>>, endMs: Long): List<Pair<Int, Long>> {
    val out = runs.toMutableList()
    fun length(i: Int) = (if (i + 1 < out.size) out[i + 1].second else endMs) - out[i].second
    fun coalesce() { var i = 1; while (i < out.size) { if (out[i].first == out[i - 1].first) out.removeAt(i) else i++ } }
    coalesce()
    while (out.size > 1) {
        val shortest = out.indices.minBy(::length)
        if (length(shortest) >= MIN_TURN_MS) break
        if (shortest == 0) out[1] = out[1].first to out[0].second
        out.removeAt(shortest)
        coalesce()
    }
    return out
}

/** Pieces of fewer than [MIN_PIECE_LETTERS] letters or digits go to the piece before (the first to the one after). */
internal fun mergeShortPieces(pieces: List<CaptionSpeechSession.Piece>): List<CaptionSpeechSession.Piece> {
    val out = pieces.toMutableList()
    fun letters(p: CaptionSpeechSession.Piece) = p.text.count { it.isLetterOrDigit() }
    var i = 0
    while (out.size > 1 && i < out.size) {
        if (letters(out[i]) >= MIN_PIECE_LETTERS) { i++; continue }
        if (i == 0) { val next = out[1]; out[1] = next.copy(fromMs = out[0].fromMs, text = joinPieces(out[0].text, next.text)) }
        else { val prev = out[i - 1]; out[i - 1] = prev.copy(toMs = out[i].toMs, text = joinPieces(prev.text, out[i].text)) }
        out.removeAt(i)
        i = maxOf(0, i - 1)
    }
    // Neighbours of one voice after a merge are one piece.
    var k = 1
    while (k < out.size) {
        if (out[k].speakerId == out[k - 1].speakerId) { out[k - 1] = out[k - 1].copy(toMs = out[k].toMs, text = joinPieces(out[k - 1].text, out[k].text)); out.removeAt(k) } else k++
    }
    return out
}

/** Latin words keep a space between them; Chinese and Japanese are joined directly. */
private fun joinPieces(a: String, b: String): String =
    if (a.isNotEmpty() && b.isNotEmpty() && a.last().code < 0x2E80 && a.last().isLetterOrDigit() && b.first().code < 0x2E80 && b.first().isLetterOrDigit()) "$a $b" else a + b
private const val CAPTION_MAX_SEGMENT_MS = 12_000
private const val CAPTION_MIN_PAUSE_MS = 600
private const val PROBE_MS = 750L
private const val REGROUP_EVERY_MS = 5_000L
/** Re-read the sentence after this much new audio (0.6 s) on engines without streaming. */
private const val PREVIEW_STEP = 9600
/**
 * Every 0.25 s: a 0.6–1.6 s reply held only one or two probes at 0.5 s and was absorbed by the
 * previous voice. PC replay 2026-10-21 (20 tight dialogues): missed turn changes 25% → 14% quiet,
 * 52% → 29% with room echo; 2 of 20 long single-voice echo sessions gained a brief extra lane (0.6%
 * of their speech), fixable with "这是谁" → merge.
 */
private const val PROBE_HOP_MS = 250L

/**
 * 坏结果检测（不是选哪个模型）：第二遍（已与预览逐处融合，[LocalSpeechEngine.refineRichAgainst]）换了文字系统，
 * 或字数不到预览的一半（丢了一截话），这一句留预览。其余用第二遍的结果。
 */
internal fun chooseFinal(preview: String, refined: String, chineseOnly: Boolean = true): String {
    // Chinese captions: a second pass in another script (kana, Hangul…) never replaces the Mandarin preview.
    // Japanese and English captions want exactly that script.
    if (chineseOnly && com.kingzcheung.xime.speech.hasForeignScript(refined)) return preview
    fun count(text: String) = text.count { it.isLetterOrDigit() }
    val heard = count(preview)
    return if (heard >= 4 && count(refined) * 2 < heard) preview else refined
}
