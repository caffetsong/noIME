package com.kingzcheung.xime.tts

import java.util.concurrent.CopyOnWriteArrayList

/**
 * 朗读的规矩都在这里，用的地方（剪贴板、翻译、回复、自动调用方）不用各自再写：
 *
 * - 敏感的字一律不读；没有能读的字不读；太长的不读（用户点的 [SpeechLimits.userChars]，自动调用方 [SpeechLimits.automationChars]）。
 * - 自动调用方每分钟最多 [SpeechLimits.automationPerMinute] 次，被拒的也算。
 * - 新的默认顶掉正在读的；`queue = true` 排在后面。自动调用方永远不打断、不撤掉用户自己点的朗读，只能排在后面。
 * - 事件里只有来源、字数、结果，没有原文（[SpeechEvent]）。
 *
 * 线程：任何线程都能调；引擎回调也可以从任何线程来。事件在锁外面发。
 */
class SpeechHub(
    private val engine: TtsEngine,
    private val limits: SpeechLimits = SpeechLimits(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Speaker {
    private val lock = Any()
    private var nextId = 1L
    private var current: Job? = null
    private val waiting = ArrayDeque<Job>()
    private val automationTimes = ArrayDeque<Long>()
    private val listeners = CopyOnWriteArrayList<SpeechListener>()

    init {
        engine.attach(object : TtsEngineEvents {
            override fun chunkDone(id: String) = afterChunk(id, failed = false)
            override fun chunkFailed(id: String) = afterChunk(id, failed = true)
            override fun unavailable() = engineGone()
        })
    }

    private inner class Job(val id: Long, val request: SpeechRequest, val chunks: List<SpeechChunk>) : SpeechHandle {
        val left = chunks.mapTo(HashSet()) { it.id }
        val chars = request.text.length
        override val source: SpeechSource get() = request.source
        override val tag: String? get() = request.tag
        override val active: Boolean get() = synchronized(lock) { current === this || waiting.contains(this) }
        override fun stop() = cancel(this)
        fun event(kind: SpeechEventKind, refusal: SpeechRefusal? = null) = SpeechEvent(kind, source, tag, chars, refusal)
    }

    override val speaking: SpeechNow?
        get() = synchronized(lock) { current?.let { SpeechNow(it.source, it.tag) } }

    override fun listen(listener: SpeechListener): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override fun speak(request: SpeechRequest): SpeechResult {
        val events = ArrayList<SpeechEvent>()
        val result = synchronized(lock) { accept(request, events) }
        if (result is SpeechResult.Refused) {
            events += SpeechEvent(SpeechEventKind.REFUSED, request.source, request.tag, request.text.length, result.reason)
        }
        send(events)
        return result
    }

    private fun accept(request: SpeechRequest, events: MutableList<SpeechEvent>): SpeechResult {
        val source = request.source
        if (!source.byUser && !takeAutomationTurn()) return SpeechResult.Refused(SpeechRefusal.RATE_LIMITED)
        if (request.sensitive) return SpeechResult.Refused(SpeechRefusal.SENSITIVE)
        val limit = if (source.byUser) limits.userChars else limits.automationChars
        if (request.text.length > limit) return SpeechResult.Refused(SpeechRefusal.TOO_LONG)
        if (!SpeechText.hasSpeakable(request.text)) return SpeechResult.Refused(SpeechRefusal.EMPTY)
        if (engine.availability == EngineAvailability.UNAVAILABLE) return SpeechResult.Refused(SpeechRefusal.NO_ENGINE)

        val id = nextId++
        val language = request.language ?: SpeechText.guessLanguage(request.text)
        val max = minOf(engine.maxChunkLength, limits.chunkChars).coerceAtLeast(8)
        val chunks = SpeechText.chunks(request.text, max).mapIndexed { i, text -> SpeechChunk("$id:$i", text, language) }
        if (chunks.isEmpty()) return SpeechResult.Refused(SpeechRefusal.EMPTY)
        val job = Job(id, request, chunks)

        val playing = current
        when {
            playing == null -> start(job, events)
            request.queue -> waiting.addLast(job)
            // 自动调用方不打断用户点的朗读，排在后面。
            !source.byUser && playing.source.byUser -> waiting.addLast(job)
            else -> {
                // 顶掉：用户点的新朗读清掉一切；自动调用方只清掉自动调用方的，用户排着的留着。
                drop(events) { source.byUser || !it.source.byUser }
                start(job, events)
            }
        }
        return SpeechResult.Started(job)
    }

    private fun takeAutomationTurn(): Boolean {
        val now = clock()
        while (automationTimes.isNotEmpty() && now - automationTimes.first() >= 60_000L) automationTimes.removeFirst()
        if (automationTimes.size >= limits.automationPerMinute) return false
        automationTimes.addLast(now)
        return true
    }

    override fun stop(source: SpeechSource?) {
        val events = ArrayList<SpeechEvent>()
        synchronized(lock) {
            drop(events) { source == null || it.source == source }
            if (current == null) startNext(events)
        }
        send(events)
    }

    private fun cancel(job: Job) {
        val events = ArrayList<SpeechEvent>()
        synchronized(lock) {
            drop(events) { it === job }
            if (current == null) startNext(events)
        }
        send(events)
    }

    /** 停掉并撤掉符合条件的（正在读的和排着的）。不负责接着读下一段。 */
    private fun drop(events: MutableList<SpeechEvent>, matches: (Job) -> Boolean) {
        val it = waiting.iterator()
        while (it.hasNext()) {
            val job = it.next()
            if (matches(job)) {
                it.remove()
                events += job.event(SpeechEventKind.STOPPED)
            }
        }
        current?.takeIf(matches)?.let { job ->
            current = null
            engine.halt()
            events += job.event(SpeechEventKind.STOPPED)
        }
    }

    private fun start(job: Job, events: MutableList<SpeechEvent>) {
        current = job
        events += job.event(SpeechEventKind.STARTED)
        engine.say(job.chunks, flush = true)
    }

    private fun startNext(events: MutableList<SpeechEvent>) {
        waiting.removeFirstOrNull()?.let { start(it, events) }
    }

    private fun afterChunk(id: String, failed: Boolean) {
        val events = ArrayList<SpeechEvent>()
        synchronized(lock) {
            val job = current ?: return@synchronized
            // 被顶掉的旧朗读晚到的回调：不认。
            if (!job.left.remove(id)) return@synchronized
            when {
                failed -> {
                    current = null
                    engine.halt()
                    events += job.event(SpeechEventKind.FAILED)
                }
                job.left.isEmpty() -> {
                    current = null
                    events += job.event(SpeechEventKind.FINISHED)
                }
                else -> return@synchronized
            }
            startNext(events)
        }
        send(events)
    }

    private fun engineGone() {
        val events = ArrayList<SpeechEvent>()
        synchronized(lock) {
            current?.let { events += it.event(SpeechEventKind.FAILED, SpeechRefusal.NO_ENGINE) }
            current = null
            while (waiting.isNotEmpty()) events += waiting.removeFirst().event(SpeechEventKind.FAILED, SpeechRefusal.NO_ENGINE)
        }
        send(events)
    }

    private fun send(events: List<SpeechEvent>) {
        for (event in events) for (listener in listeners) {
            // 一个听的人出错不影响别人，也不影响朗读本身。
            runCatching { listener.onSpeech(event) }
        }
    }
}

/**
 * 朗读的上限。默认值：用户点的最多 5 万字（约一小时）；自动调用方一次最多 2000 字、每分钟最多 6 次；
 * 每段最多 300 字（段短引擎出声快）。
 */
data class SpeechLimits(
    val userChars: Int = 50_000,
    val automationChars: Int = 2_000,
    val automationPerMinute: Int = 6,
    val chunkChars: Int = 300,
)
