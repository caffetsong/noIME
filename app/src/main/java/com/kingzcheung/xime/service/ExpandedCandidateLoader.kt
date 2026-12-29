package com.kingzcheung.xime.service

import com.kingzcheung.xime.rime.RimeCandidate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Main owns requests/publication. Native generation runs in bounded background batches. */
internal class ExpandedCandidateLoader(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    /** 开始读之前叫一声：正在整理的放宽那遍不走按键队列看不见有人在等，见 RimeEngine.noteListWaiting。 */
    private val onWaiting: () -> Unit = {},
    private val readBatch: (revision: Long, offset: Int, count: Int) -> List<RimeCandidate>?,
) {
    private var request = 0L
    @Volatile private var job: Job? = null
    private var exhausted = false

    /** 正在读（或排着等按键线程）。停顿整理看它判断有没有人在等，见 [OmissionPause.onRefined]；任何线程可读。 */
    val busy: Boolean get() = job?.isActive == true

    fun cancel() { request++; job?.cancel(); job = null; exhausted = false }

    /** 只接受已填满普通页的续读请求。正在读的一批由原任务发完，不能从旧偏移重复发起。 */
    fun canContinueSingleCharacters(loaded: Int): Boolean =
        loaded in MAX_CANDIDATES until SINGLE_CHARACTER_SEARCH_LIMIT && !exhausted && job?.isActive != true

    /**
     * [singleCharacters]：「单字」开着。长编码（z'z'yong'fa）的单字排在几百上千个词组后面，
     * 读满 [MAX_CANDIDATES] 还不够 [SINGLE_CHARACTER_TARGET] 个单字时接着往后读，最多读到
     * [SINGLE_CHARACTER_SEARCH_LIMIT]。翻到列表末尾时用 [initial] 续读，每次再找一页单字。
     */
    fun load(
        revision: Long,
        isCurrent: () -> Boolean,
        singleCharacters: () -> Boolean = { false },
        initial: List<RimeCandidate> = emptyList(),
        publish: (List<RimeCandidate>) -> Unit,
    ) {
        cancel()
        if (revision == 0L) return
        val id = request
        onWaiting()
        job = scope.launch {
            val candidates = ArrayList(initial)
            var published = candidates.size
            while (id == request && isCurrent()) {
                val limit = readLimit(candidates, singleCharacters(), initial.size)
                if (candidates.size >= limit) break
                val count = minOf(BATCH_SIZE, limit - candidates.size)
                val batch = withContext(worker) { readBatch(revision, candidates.size, count) } ?: return@launch
                if (id != request || !isCurrent()) return@launch
                if (candidates.size >= MAX_CANDIDATES && !singleCharacters()) return@launch
                candidates.addAll(batch)
                val ended = batch.size < count
                if (ended) exhausted = true
                // 往后找单字时只在读到单字或读完时刷新，不为几十批词组反复重排展开页。
                if (candidates.size <= MAX_CANDIDATES || ended || batch.any { it.text.isSingleCharacter() }) {
                    publish(candidates.toList())
                    published = candidates.size
                }
                if (ended) return@launch
            }
            if (published != candidates.size && id == request && isCurrent()) publish(candidates.toList())
        }
    }

    companion object {
        const val BATCH_SIZE = 64
        const val MAX_CANDIDATES = 500
        const val SINGLE_CHARACTER_TARGET = 30
        const val SINGLE_CHARACTER_SEARCH_LIMIT = 6000

        /** 单字目标只算本页新找到的字，前面已经浏览过的字不能挡住下一页。 */
        fun readLimit(candidates: List<RimeCandidate>, singleCharacters: Boolean, pageStart: Int = 0): Int =
            if (singleCharacters && candidates.size >= MAX_CANDIDATES &&
                candidates.subList(pageStart, candidates.size).count { it.text.isSingleCharacter() } < SINGLE_CHARACTER_TARGET
            ) SINGLE_CHARACTER_SEARCH_LIMIT else MAX_CANDIDATES
    }
}
