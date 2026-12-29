package com.kingzcheung.xime.speech.caption

import com.kingzcheung.xime.speech.ThirdPassGate
import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 字幕「二次校正」：一句话定稿（SenseVoice）后，在后台再用大模型（Qwen3-ASR 0.6B）听一遍，
 * 把关器认可的改动替换这一句一次。大模型跟不上时不追：排队的只留最新的一句，
 * 句子结束超过 [maxLagMs] 还没轮到的直接跳过，字幕保持初稿（用户 12-13：「性能可能不够 这时候你要有回退」）。
 */
internal class CaptionCorrector(
    private val open: () -> Recognizer,
    private val gate: ThirdPassGate,
    private val maxLagMs: Long = DEFAULT_MAX_LAG_MS,
    private val tooHot: () -> Boolean = { false },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    fun interface Recognizer : Closeable {
        fun decode(samples: FloatArray): String
        override fun close() {}
    }

    /** 被跳过（积压、过期或发热）和真正改了字的句数，写日志用。 */
    @Volatile var skipped = 0; private set
    @Volatile var corrected = 0; private set

    // 一个线程、最多排一句：再来一句时挤掉排着的那句（它最旧）。
    // 线程池结束时（最后一句算完）释放模型。
    private val worker = object : ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        { task -> Thread(task, "CyIME-CaptionCorrect").apply { isDaemon = true } },
        { task, pool -> if (!pool.isShutdown) { pool.queue.poll()?.let { skipped++ }; pool.queue.offer(task) } }) {
        override fun terminated() = releaseModel()
    }
    private var recognizer: Recognizer? = null
    private val broken = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    /**
     * 排一句：[samples] 是这句的音频，[draft] 是已经显示的定稿，[endedAtMs] 是句子结束的时刻（[clock] 同一时基）。
     * 改了字才回调 [deliver]，在校正线程上调用。
     */
    fun submit(samples: FloatArray, draft: String, endedAtMs: Long, deliver: (String) -> Unit) {
        if (closed.get() || broken.get() || draft.isBlank() || samples.isEmpty()) return
        try {
            worker.execute {
                if (closed.get() || broken.get()) return@execute
                if (clock() - endedAtMs > maxLagMs || tooHot()) { skipped++; return@execute }
                val text = try {
                    val r = recognizer ?: open().also { recognizer = it }
                    r.decode(samples)
                } catch (_: Throwable) {
                    // 模型打不开或推理出错：这次字幕不再校正，初稿照常显示。
                    broken.set(true)
                    return@execute
                }
                val decision = gate.refine(draft, text)
                val out = decision.text.trim()
                if (decision.upgraded && out.isNotEmpty() && out != draft.trim() && !closed.get()) {
                    corrected++
                    deliver(out)
                }
            }
        } catch (_: RejectedExecutionException) { }
    }

    /** 收尾：[clear] 时丢掉排着的那句；正在算的那句算完后释放模型。最多等 [waitMs]。 */
    fun shutdown(clear: Boolean, waitMs: Long = 0L) {
        if (clear) { closed.set(true); worker.queue.clear() }
        worker.shutdown()
        if (waitMs > 0) worker.awaitTermination(waitMs, TimeUnit.MILLISECONDS)
        closed.set(true)
    }

    fun awaitTermination(waitMs: Long): Boolean = worker.awaitTermination(waitMs, TimeUnit.MILLISECONDS)
    val isTerminated: Boolean get() = worker.isTerminated

    @Synchronized private fun releaseModel() {
        runCatching { recognizer?.close() }
        recognizer = null
    }

    companion object {
        /** 句子说完超过这么久还没轮到校正就不校了：那句早已滚出屏幕，再改只会让人找不到。 */
        const val DEFAULT_MAX_LAG_MS = 15_000L
        /** 校正结果回到界面时用的事件名：只有它能改一次已定稿的句子。 */
        const val EVENT = "corrected"
    }
}
