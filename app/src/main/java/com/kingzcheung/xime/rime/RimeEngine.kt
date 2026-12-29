package com.kingzcheung.xime.rime

import com.kingzcheung.xime.settings.EnglishWordMemory
import com.kingzcheung.xime.settings.SentenceBlockList
import com.kingzcheung.xime.util.FileLogger
import android.util.Log
import java.io.File
import java.util.concurrent.locks.ReentrantLock

data class RimeCandidate(
    val text: String,
    val comment: String,
    /** 用户以前打过的词（用户词库里上屏过的整词，两字以上），候选右上角标记。 */
    val learned: Boolean = false,
    /** 纠错候选逐音节的“实际敲的=正确拼音”，非纠错为空；见 [CorrectionMarks]。 */
    val correction: String = "",
    /** 同类多余的扩展候选（如第 2 个起的时间/日期格式、希腊字母大写）：不占候选栏顶条，只在展开页显示。 */
    val expandedOnly: Boolean = false,
)

/**
 * 批量查询当前 composition 状态。
 *
 * 通过 JNI 一次性返回 input/preedit/commit/candidates/paging/ascii_mode，
 * 避免 updateUI 中多次独立 JNI 调用带来的固定开销。
 */
data class RimeComposition @JvmOverloads constructor(
    val input: String,
    val preedit: String,
    val committedText: String,
    val candidates: Array<RimeCandidate>,
    val hasNextPage: Boolean,
    val hasPrevPage: Boolean,
    val isAsciiMode: Boolean,
    /** Engine composition revision; zero denotes no valid snapshot. */
    val engineRevision: Long = 0L,
) {
    internal var traceEventId: Int = 0
    /** 九键一整句都是拂动打的字母、左栏空着：停一下由 ImeSessionController 整理，不归 T9InputController。 */
    internal var t9LettersOnly: Boolean = false
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RimeComposition) return false
        return input == other.input &&
                preedit == other.preedit &&
                committedText == other.committedText &&
                candidates.contentEquals(other.candidates) &&
                hasNextPage == other.hasNextPage &&
                hasPrevPage == other.hasPrevPage &&
                engineRevision == other.engineRevision &&
                isAsciiMode == other.isAsciiMode
    }

    override fun hashCode(): Int {
        var result = input.hashCode()
        result = 31 * result + preedit.hashCode()
        result = 31 * result + committedText.hashCode()
        result = 31 * result + candidates.contentHashCode()
        result = 31 * result + hasNextPage.hashCode()
        result = 31 * result + hasPrevPage.hashCode()
        result = 31 * result + isAsciiMode.hashCode()
        return 31 * result + engineRevision.hashCode()
    }
}

data class RimeProcessResult @JvmOverloads constructor(
    val processed: Boolean,
    val committedText: String,
    val inputText: String,
    val preeditText: String,
    val candidates: Array<RimeCandidate>,
    val isAsciiMode: Boolean,
    val hasNextPage: Boolean,
    val hasPrevPage: Boolean,
    /**
     * T9 左侧面板状态（格式 STATE;PINYIN;DIGIT_LEN;SEL_DIGITS;PANEL_DIGITS;LEFT_LOCKED）。
     * 由 JNI 在 T9 会话活跃时填充，非 T9 场景为空字符串。
     */
    val t9PanelState: String = "",
    /**
     * T9 首音节候选（"pinyin|digitLength" 逗号分隔，如 "ji|2,li|2,j|1"）。
     * 由 JNI 一次计算，避免 Kotlin 侧重复取数。
     */
    val t9SyllableOptions: String = "",
    val engineRevision: Long = 0L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RimeProcessResult) return false
        return processed == other.processed &&
                committedText == other.committedText &&
                inputText == other.inputText &&
                preeditText == other.preeditText &&
                candidates.contentEquals(other.candidates) &&
                isAsciiMode == other.isAsciiMode &&
                hasNextPage == other.hasNextPage &&
                hasPrevPage == other.hasPrevPage &&
                t9PanelState == other.t9PanelState &&
                t9SyllableOptions == other.t9SyllableOptions && engineRevision == other.engineRevision
    }

    override fun hashCode(): Int {
        var result = processed.hashCode()
        result = 31 * result + committedText.hashCode()
        result = 31 * result + inputText.hashCode()
        result = 31 * result + preeditText.hashCode()
        result = 31 * result + candidates.contentHashCode()
        result = 31 * result + isAsciiMode.hashCode()
        result = 31 * result + hasNextPage.hashCode()
        result = 31 * result + hasPrevPage.hashCode()
        result = 31 * result + t9PanelState.hashCode()
        result = 31 * result + t9SyllableOptions.hashCode()
        return 31 * result + engineRevision.hashCode()
    }
}

/** 将一次按键得到的完整结果转为 RimeComposition，供 T9 控制器复用，避免重复 JNI。 */
fun RimeProcessResult.toComposition(): RimeComposition {
    return RimeComposition(
        input = inputText,
        preedit = preeditText,
        committedText = committedText,
        candidates = candidates,
        hasNextPage = hasNextPage,
        hasPrevPage = hasPrevPage,
        isAsciiMode = isAsciiMode,
        engineRevision = engineRevision,
    )
}

class RimeEngine {

    companion object {
        private const val TAG = "RimeEngine"
        /** 九键先算的附带条件（字母键用邻键表，九键没有）。 */
        private const val T9_SPECULATION_TAG = "t9"
        private var instance: RimeEngine? = null
        private var deploymentCallback: ((Boolean, String) -> Unit)? = null

        /** 全局 Rime 引擎锁 — 所有 native 调用必须通过此锁同步 */
        val rimeLock = ReentrantLock(true)

        init {
            System.loadLibrary("rime_jni")
        }

        fun getInstance(): RimeEngine {
            return instance ?: synchronized(this) {
                instance ?: RimeEngine().also { instance = it }
            }
        }

        fun isInitialized(): Boolean = instance?.isInitialized ?: false

        /**
         * 检查指定的 Rime 模块是否已注册（用于验证插件集成）
         */
        fun isModuleRegistered(moduleName: String): Boolean {
            val engine = instance ?: return false
            if (!engine.isInitialized) return false
            return engine.nativeIsModuleRegistered(moduleName)
        }

        fun setDeploymentCallback(callback: (isDeploying: Boolean, message: String) -> Unit) {
            deploymentCallback = callback
        }
    }

    @Volatile
    private var isInitialized = false
    private val initLock = Any()

    /**
     * 会话被换掉（新建会话、部署、维护后重载、初始化/销毁）就加一。[schemaAppliedGeneration] 等于它，
     * 说明眼下这个会话已经完整切过一次方案、之后没被换过：输入法服务重建时不必再切一遍同一方案。
     * 重切同一方案会重建翻译器和词典，内存紧、页缓存被回收时要 20 多秒（平板 11-05..11-08 日志）。
     */
    private val sessionGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var schemaAppliedGeneration = -1L
    private fun sessionReplaced() { sessionGeneration.incrementAndGet() }

    /** 当前会话已完整切过方案时返回它的代号；没有会话、或会话之后被换过时返回 null。 */
    internal fun liveSchemaGeneration(): Long? {
        val generation = sessionGeneration.get()
        return generation.takeIf { isInitialized && nativeHasSession() && schemaAppliedGeneration == it }
    }

    private fun createSession(): Boolean = nativeCreateSession().also {
        if (it) {
            appliedTouch = ""   // 新会话里还没有落点
            sessionReplaced()
        }
    }
    @Volatile
    private var userDataDir: String = ""
    private var sharedDataDir: String = ""
    @Volatile private var mergedAlphabet: Pair<String, String>? = null

    private fun mergedSpellerAlphabet(): String {
        val schema = nativeGetCurrentSchema().orEmpty()
        readAuxCode(schema)
        return mergedAlphabet?.takeIf { it.first == schema }?.second ?: run {
            nativeGetSchemaString(schema, "speller/alphabet").orEmpty().also { mergedAlphabet = schema to it }
        }
    }

    /**
     * 双拼辅助码：（方案，会话代号，开着没有）。补丁写了 cyime_aux_code/table 才算开着（SpellingPatches.auxCodeParts），
     * 部署、换方案后会话代号变了就重读，设置刚改、还没部署完时照旧是关的。
     */
    @Volatile private var auxCode: Triple<String, Long, Boolean>? = null

    private fun readAuxCode(schema: String) {
        val generation = sessionGeneration.get()
        if (auxCode?.let { it.first == schema && it.second == generation } == true) return
        auxCode = Triple(schema, generation,
            !nativeGetSchemaString(schema, com.kingzcheung.xime.settings.SpellingPatches.AUX_CODE_MARK).isNullOrEmpty())
    }

    /** 不加锁：[schemaId] 的辅助码开着（` 打字中送进 Rime，Shift 键换成「辅」）。还没读过时返回 false，按键队列下一键就读到。 */
    internal fun auxCodeActive(schemaId: String): Boolean =
        auxCode?.takeIf { it.first == schemaId && it.second == sessionGeneration.get() }?.third == true

    /** 按键队列里先读一次当前方案的字母表，屏幕键盘线程随后可以不加锁地查 [spellerAlphabetHas]。 */
    internal fun warmSpellerAlphabet() { locked(keepSpeculation = true) { mergedSpellerAlphabet() } }

    /**
     * 不加锁：当前方案（[schemaId]）的 speller/alphabet 里有没有 [c]。还没读过（刚部署、刚重载）时返回 false，
     * 照旧按标点处理；按键队列下一次 [warmSpellerAlphabet] 或切换方案后就有了（#87）。
     */
    internal fun spellerAlphabetHas(schemaId: String, c: Char): Boolean =
        mergedAlphabet?.takeIf { it.first == schemaId }?.second?.contains(c) == true

    /** 不加锁：[schemaId] 的字母表已经读过（读到空串也算），辅助码也读过（换过会话要重读）。 */
    internal fun spellerAlphabetKnown(schemaId: String): Boolean = mergedAlphabet?.first == schemaId &&
        auxCode?.let { it.first == schemaId && it.second == sessionGeneration.get() } == true

    internal fun mergedLetterKeyCode(letter: Char): Int = locked(keepSpeculation = true) {
        // An intentionally customized old schema must remain usable and must not be overwritten.
        if (letter.uppercaseChar() in mergedSpellerAlphabet()) letter.uppercaseChar().code else letter.lowercaseChar().code
    }

    /**
     * 管理路径（初始化/部署/会话创建/方案切换等）：阻塞等待锁。
     * 这类调用在后台线程执行，等待部署/编译完成是预期行为。
     */
    private inline fun <T> locked(keepSpeculation: Boolean = false, block: () -> T): T {
        val requested = System.nanoTime()
        rimeLock.lock()
        val acquired = System.nanoTime()
        try {
            RimeCommandContext.check()
            if (!keepSpeculation) settleSpeculation()
            return block()
        } finally {
            // 可重入锁嵌套时只记最外层，避免同一段原生时间重复计入。
            val outermost = rimeLock.holdCount == 1
            rimeLock.unlock()
            val heldNanos = System.nanoTime() - acquired
            if (outermost) EngineTimeMeter.add(heldNanos)
            val waitMs = (acquired - requested) / 1_000_000
            val heldMs = heldNanos / 1_000_000
            if (waitMs >= 100 || heldMs >= 100) {
                FileLogger.w("InputLatency", "engine_wait_ms=$waitMs engine_held_ms=$heldMs")
            }
        }
    }

    /**
     * 输入/查询路径：非阻塞获取锁。拿不到锁（如全量部署持锁中）立即返回
     * [defaultValue] 而不等待，避免主线程 UI（updateUI → getComposition 等）
     * 被 20+ 秒的部署阻塞导致 ANR。拿不到锁时不进入 native，并发安全。
     */
    private inline fun <T> tryLocked(defaultValue: T, keepSpeculation: Boolean = false, block: () -> T): T {
        // Queued input must wait for ownership rather than interpreting 'busy'
        // as an empty result. Unqueued UI probes keep their nonblocking contract.
        if (RimeCommandContext.validity.get() != null &&
            android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return locked(keepSpeculation, block)
        if (!rimeLock.tryLock()) return defaultValue
        try {
            RimeCommandContext.check()
            if (!keepSpeculation) settleSpeculation()
            return block()
        } finally {
            rimeLock.unlock()
        }
    }

    private val candidateRevision = java.util.concurrent.atomic.AtomicLong(1L)
    private val candidateRefinements = CandidateRefinements()

    /** Only a tap may use this hint, and it must still verify the candidate in the new menu. */
    internal fun refinedRevision(revision: Long): Long? =
        candidateRefinements.resolve(revision, candidateRevision.get())

    /**
     * 按下时先算的那一键，见 [KeySpeculation]。只在锁内用。
     * 先算前原生层存下按下前的整个组合（含候选菜单），撤回时原样放回（nativeRestoreKeySpeculation）：
     * 停顿后补算过的候选也放回来，和界面上那份一样。以前按编码重设（nativeSetInput）会重新组词，
     * 补算加进来的候选、换上的整句没了，界面还显示着它们，点下去选到的是另一个（12-08 改）。
     */
    private val keySpeculation = KeySpeculation(object : KeySpeculation.Ops<RimeProcessResult> {
        override fun input(): String = nativeGetInput().orEmpty()
        override fun process(keycode: Int): RimeProcessResult {
            nativeSaveKeySpeculation()
            return nativeProcessKeyAndGetResult(keycode, 0)
        }
        override fun processed(result: RimeProcessResult): Boolean = result.processed
        override fun committed(result: RimeProcessResult): String = result.committedText
        override fun restore(input: String): Boolean {
            if (!nativeHasSession()) return false
            // 存的状态对不上（换了会话/方案）时退回按编码重设。
            if (!nativeRestoreKeySpeculation()) nativeSetInput(input)
            return nativeGetInput().orEmpty() == input
        }
        override fun revision(): Long = candidateRevision.get()
        override fun report(event: String) = FileLogger.w("KeySpeculation", event)
        override fun forget() = nativeDropKeySpeculation()
    })

    /**
     * 九键按下先算（12-08）：数字键按下时先送进引擎（同抬手时的处理键 + flush），结果留给抬手时的
     * [processQueuedT9KeyAndGetResult]。九键处理器的状态和组合一起存，撤回时一起放回。只在锁内用。
     */
    private val t9Speculation = KeySpeculation(object : KeySpeculation.Ops<RimeProcessResult> {
        override fun input(): String = nativeGetInput().orEmpty()
        override fun process(keycode: Int): RimeProcessResult =
            if (nativeT9SpeculateDigit(keycode)) nativeGetProcessResult(true)
            else RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)
        override fun processed(result: RimeProcessResult): Boolean = result.processed
        override fun committed(result: RimeProcessResult): String = result.committedText
        override fun restore(input: String): Boolean {
            if (!nativeHasSession()) return false
            if (!nativeRestoreKeySpeculation()) {
                // 放不回去（会话、方案、处理器换了）：九键状态不能只靠编码恢复，清掉组合，别留半截。
                nativeT9ClearComposition(1)
                return false
            }
            return nativeGetInput().orEmpty() == input
        }
        override fun revision(): Long = candidateRevision.get()
        override fun report(event: String) = FileLogger.w("KeySpeculation", "t9_$event")
        override fun forget() = nativeDropKeySpeculation()
    })

    /** 有按下先算的键挂着（锁内读）。 */
    private fun speculationPending() = keySpeculation.hasPending || t9Speculation.hasPending

    /** 首键先算的附带条件：邻键表之外还要核对光标前的上文（抬手时重读一遍，对不上就不取用）。 */
    private fun firstKeyTag(base: String, leftContext: String?) = base + "\u0001" + (leftContext ?: "\u0000")

    /** 最近一次写进引擎的邻键表（锁内读写）；先算时用的那张和抬手时的对不上就不取用。 */
    private var appliedNeighbors = ""

    /** 每个字母的落点（锁内读写，见 [com.kingzcheung.xime.keyboard.TouchTrail]）和最近一次写进引擎的那串。 */
    private val touchTrail = com.kingzcheung.xime.keyboard.TouchTrail()
    private var appliedTouch = ""

    /**
     * 字母键 [keycode]（落点 [entry]，没有为 null）接在编码 [before] 后面时交给引擎的落点串，并写进引擎（锁内调用）。
     * 返回这串，先算的键拿它对一遍：按下时和抬手时的落点不一样就不取用先算的结果。
     */
    private fun applyTouch(before: String, keycode: Int, entry: String?): String {
        // 进编码的可打印键（字母、隔音符）都记一位，好和引擎的编码对齐；只有字母带落点。
        val costs = if (keycode in 0x21..0x7e) touchTrail.next(before, keycode.toChar(),
            entry.takeIf { keycode in 'a'.code..'z'.code || keycode in 'A'.code..'Z'.code || keycode in '2'.code..'9'.code }) else ""
        if (costs != appliedTouch) {
            nativeSetTouchCosts(costs)
            appliedTouch = costs
        }
        return costs
    }

    /** 九键左栏点了读音或撤回：编码从 [before] 变了，后面的键的落点跟着挪（锁内调用）；停一下整理时用。 */
    private fun moveTouchWithRail(before: String) {
        val costs = touchTrail.rail(before, nativeGetInput().orEmpty())
        if (costs == appliedTouch) return
        nativeSetTouchCosts(costs)
        appliedTouch = costs
    }

    /** 先算键的附带条件里落点那一段：没有落点时不加，和原来的条件一样。 */
    private fun touchTag(costs: String) = if (costs.isEmpty()) "" else "\u0002" + costs

    /** 有先算的键挂着时撤掉（会话没了就直接丢）。进锁的操作默认都先调它，见 [locked]。 */
    private fun settleSpeculation() {
        for (speculation in arrayOf(keySpeculation, t9Speculation)) {
            if (!speculation.hasPending) continue
            if (nativeHasSession()) {
                val thread = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) "main" else "worker"
                speculation.revert(if (latencyProbeOn()) thread + "@" + speculationSettler() else thread)
            } else speculation.drop()
        }
    }

    /** 延迟探针开着（setprop log.tag.CyIMELatency DEBUG）时才找是谁撤掉了先算键，平时不取调用栈。 */
    private fun latencyProbeOn(): Boolean = android.util.Log.isLoggable("CyIMELatency", android.util.Log.DEBUG)

    /** 撤掉先算键的调用方：调用栈里第一个不在 RimeEngine/KeySpeculation 里的帧，记成「类名.方法:行号」。 */
    private fun speculationSettler(): String = Throwable().stackTrace.firstOrNull {
        !it.className.startsWith(RimeEngine::class.java.name) && !it.className.startsWith(KeySpeculation::class.java.name)
    }?.let { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber } ?: "?"

    /**
     * 字母键按下时调用（按键队列线程）：方案对得上、编码没在改中间、没选过段、候选在第一页时，
     * 把这个键先送进引擎，结果留给抬手时的 [processQueuedKeyAndGetResult]。返回有没有先算。
     */
    @androidx.annotation.WorkerThread
    internal fun speculateKey(keycode: Int, schemaId: String, neighbors: String, leftContext: String? = null,
                              touch: String? = null): Boolean {
        if (!isInitialized) return false
        return locked {
            if (!nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode() ||
                nativeGetCurrentSchema() != schemaId || reselectCaret >= 0 ||
                !nativeT9GetRemainingDigits().isNullOrEmpty() || nativeHasPrevPage()) return@locked false
            // 重设编码会清除候选页内的手动高亮；绑定为选词、上屏等操作的字母也只能在抬手时执行。
            if (!nativeCanSpeculatePinyinKey(keycode) || nativePinyinSyllablesChosen() != 0) return@locked false
            nativeSetNeighborMap(neighbors)
            appliedNeighbors = neighbors
            val touchTag = touchTag(applyTouch(nativeGetInput().orEmpty(), keycode, touch))
            // 首键（12-08）：和抬手时 processQueuedLetterKeyAndGetResult 一样先把光标前的上文交给词组模型。
            // 抬手时会再读一遍上文，和这里的对不上就撤掉重算，候选不会因为先算而变。
            if (nativeGetInput().isNullOrEmpty()) {
                setLeftContext(leftContext)
                keySpeculation.begin(keycode, firstKeyTag(neighbors, leftContext) + touchTag)
            } else keySpeculation.begin(keycode, neighbors + touchTag)
        }
    }

    /**
     * 九键数字键按下时调用（按键队列线程）：方案对得上、候选在第一页、没选过音节时，
     * 把这个数字先送进引擎（处理键 + flush），结果留给抬手时的 [processQueuedT9KeyAndGetResult]。
     * 开始新组合的数字同抬手时一样先换上文（[leftContext] 抬手时再读一遍核对）。返回有没有先算。
     * 打到一半的数字串（九键缓冲区非空）照样先算（12-14）：原来照字母键要求 nativeT9GetRemainingDigits 为空，
     * 而它返回的就是整个九键缓冲区，所以只有每个词的第一个数字能先算。选过音节、消费过数字、拂动固定过字母、
     * 有待撤的右选这些不能先算的情况由原生 T9Processor::SaveSpeculation 自己挡。
     */
    @androidx.annotation.WorkerThread
    internal fun speculateT9Digit(keycode: Int, schemaId: String, leftContext: String?, touch: String? = null): Boolean {
        if (!isInitialized || keycode !in '2'.code..'9'.code) return false
        return locked {
            if (!nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode() ||
                nativeGetCurrentSchema() != schemaId || reselectCaret >= 0 || nativeHasPrevPage()) return@locked false
            if (!nativeCanSpeculatePinyinKey(keycode)) return@locked false
            val touchTag = touchTag(applyTouch(nativeGetInput().orEmpty(), keycode, touch))
            if (nativeGetInput().isNullOrEmpty()) {
                setLeftContext(leftContext)
                t9Speculation.begin(keycode, firstKeyTag(T9_SPECULATION_TAG, leftContext) + touchTag)
            } else t9Speculation.begin(keycode, T9_SPECULATION_TAG + touchTag)
        }
    }

    /**
     * 长按整句点词重选时挪到词后面的光标位置和当时的编码；没在重选时为 -1。
     * 只在锁内读写。见 [resumeCaretAfterPartialReselect]。
     */
    private var reselectCaret = -1
    private var reselectInput = ""
    internal fun currentCandidateRevision(): Long = candidateRevision.get()

    data class SentenceEditSnapshot(
        val input: String, val sentence: String, val boundaries: List<Int>, val revision: Long,
        /** 整句每个字的读音（首选注释拆开）；拆不出一字一音时空。只拿来显示，不参与查词。 */
        val readings: List<String> = emptyList(),
    )

    internal fun sentenceEditSnapshot(revision: Long): SentenceEditSnapshot? = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsAsciiMode() || candidateRevision.get() != revision) return@locked null
        val values = nativeSentenceEditSnapshot()
        if (values.size < 5) return@locked null
        val boundaries = values.drop(2).map { it.toIntOrNull() ?: return@locked null }
        val readings = nativeGetCandidatesWithComments()?.firstOrNull()?.takeIf { it.getOrNull(0) == values[1] }
            ?.getOrNull(1).orEmpty().split(' ', '\'').filter { it.isNotEmpty() }
            .takeIf { it.size == values[1].length && it.all { r -> r.all { c -> c in 'a'..'z' || c == 'ü' } } }.orEmpty()
        SentenceEditSnapshot(values[0], values[1], boundaries, revision, readings)
    }

    data class SentenceEditCandidate(
        val text: String, val code: String, val selected: List<PinyinSyllableOption> = emptyList(),
    )
    data class SentenceEditCandidates(val words: List<SentenceEditCandidate>, val options: List<PinyinSyllableOption>)

    internal fun sentenceEditCandidates(snapshot: SentenceEditSnapshot, code: String,
        selected: List<PinyinSyllableOption>, originalBegin: Int, originalEnd: Int): SentenceEditCandidates = locked {
        if (candidateRevision.get() != snapshot.revision || !nativeHasSession())
            return@locked SentenceEditCandidates(emptyList(), emptyList())
        val selectedIds = selected.flatMap { listOf(it.syllableId, it.start, it.end) }.toIntArray()
        val records = nativeSentenceEditCandidates(code, selectedIds, originalBegin, originalEnd)
        val options = parsePinyinSyllableOptions(records.filter { it.startsWith('\u001f') }
            .map { it.drop(1) }.toTypedArray(), code, 0)
        // 自己点了拼音切分（ming'ti'an）就按点的来，不再卡原边界。
        val cuts = if (selected.isEmpty()) sentenceEditCuts(snapshot, code, originalBegin, originalEnd) else null
        val words = records.filterNot { it.startsWith('\u001f') }.mapNotNull { record ->
            val split = record.indexOf('\t')
            val length = record.substring(0, split.takeIf { it >= 0 } ?: return@mapNotNull null).toIntOrNull()
                ?: return@mapNotNull null
            val text = record.substring(split + 1)
            if (length !in 1..code.length || text.isEmpty()) null
            else if (selected.any { it.start < length && it.end > length }) null
            // 还是原来那段编码时，只收在原来音节边界上结束的词：mingtian 里不出「命题」(ming'ti)，
            // 不然选了以后剩下的 an 又成了「按」（12-06 平板 26 键）。
            // 字数也要和原来那几个字一样：剩下的 tian 里不出「提案」(ti'an 两个字占一个字的音，12-06 平板)。
            else if (cuts != null && cuts[sentenceEditKeys(code.take(length))] != text.codePointCount(0, text.length)) null
            else SentenceEditCandidate(text, code.take(length), selected.filter { it.end <= length })
        }.distinct()
        SentenceEditCandidates(words, options)
    }

    private fun sentenceEditKeys(value: String) = value.count { it != '\'' && !it.isWhitespace() }

    /** 原句这段（从 [originalBegin] 个字到 [originalEnd]）每个字结束处的键数 → 到那里的字数；[code] 已不是这段原编码时 null（随便收）。 */
    private fun sentenceEditCuts(snapshot: SentenceEditSnapshot, code: String, originalBegin: Int, originalEnd: Int): Map<Int, Int>? {
        val bounds = snapshot.boundaries
        if (originalBegin < 0 || originalBegin >= originalEnd || originalEnd > bounds.lastIndex ||
            bounds[originalEnd] > snapshot.input.length) return null
        val base = bounds[originalBegin]
        val cuts = (originalBegin + 1..originalEnd).associate {
            if (bounds[it] < base) return null else sentenceEditKeys(snapshot.input.substring(base, bounds[it])) to it - originalBegin
        }
        return cuts.takeIf { sentenceEditKeys(code) in it }
    }

    internal fun applySentenceEdit(snapshot: SentenceEditSnapshot, start: Int, end: Int,
                                   segments: List<SentenceEditCandidate>): RimeProcessResult? {
        val result = editPinyinAndReadState {
            val code = segments.joinToString("") { it.code }
            val replacement = segments.joinToString("") { it.text }
            val lengths = segments.flatMap { listOf(it.code.length, it.text.length) }.toIntArray()
            val choices = segments.flatMap { segment ->
                listOf(segment.selected.size) + segment.selected.flatMap { listOf(it.syllableId, it.start, it.end) }
            }.toIntArray()
            if (candidateRevision.get() != snapshot.revision || !nativeHasSession() ||
                !nativeApplySentenceEdit(snapshot.input, snapshot.sentence, start, end, code, replacement, lengths, choices)) false
            else { candidateRevision.incrementAndGet(); true }
        } ?: return null
        if (!doublePinyinKeysPreedit || result.inputText.isEmpty() || result.preeditText != result.inputText) return result
        val updated = sentenceEditSnapshot(result.engineRevision) ?: return result
        if (updated.input != result.inputText) return result
        val formatted = buildString {
            updated.boundaries.zipWithNext().forEachIndexed { index, (startOffset, endOffset) ->
                if (startOffset < 0 || endOffset > updated.input.length || startOffset >= endOffset) return result
                if (index > 0 && lastOrNull() != '\'' && lastOrNull()?.isWhitespace() != true &&
                    updated.input[startOffset] != '\'' && !updated.input[startOffset].isWhitespace()) append('\'')
                append(updated.input, startOffset, endOffset)
            }
        }
        return result.copy(preeditText = formatted)
    }

    private external fun nativeEditedReadings(): Array<String>

    internal fun editedPairs(revision: Long, before: String, start: Int, end: Int): EditedPairs? = locked {
        if (learningOff || candidateRevision.get() != revision || !isInitialized || !nativeHasSession()) return@locked null
        val data = nativeEditedReadings()
        if (data.isEmpty()) null else EditedPairs.of(before, data[0], start, end, data.drop(1))
    }

    internal fun learnEditedPairs(pairs: EditedPairs, schema: String) = locked {
        if (!learningOff && isInitialized && nativeHasSession() && !nativeIsMaintaining() && nativeGetCurrentSchema() == schema) {
            // Only words of the schema's own dictionary: a fragment (仔吗 from 靓仔吗) would become a user word that leads.
            val words = pairs.words { nativeLookupText(it, true).isNotEmpty() } ?: return@locked
            if (nativeLearn(words.rows.joinToString("\n")) == words.rows.size) rejectedCommit.rememberPairs(words)
        }
    }

    private external fun nativeSentenceEditSnapshot(): Array<String>
    private external fun nativeSentenceEditCandidates(code: String, selected: IntArray, originalBegin: Int, originalEnd: Int): Array<String>
    private external fun nativeApplySentenceEdit(input: String, sentence: String, start: Int, end: Int,
                                                  code: String, replacement: String, lengths: IntArray, choices: IntArray): Boolean

    internal fun glidePreviewRevision(): Long = candidateRevision.get()

    /** Preview a glide in an isolated Rime session without mutating the active composition. */
    internal fun glidePreview(code: String, revision: Long): RimeProcessResult? = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsAsciiMode() || candidateRevision.get() != revision) return@locked null
        val values = nativeGlidePreview(code)
        if (values.size < 3 || candidateRevision.get() != revision) return@locked null
        val candidates = values.drop(3).chunked(2).mapNotNull { pair ->
            if (pair.size == 2) RimeCandidate(pair[0], pair[1]) else null
        }.toTypedArray()
        RimeProcessResult(true, "", values[0], displayPreedit(values[0], values[1], candidates),
            candidates, false, values[2] == "1", false, engineRevision = revision)
    }
    private external fun nativeGlidePreview(code: String): Array<String>

    /** A successful lock acquisition starts a mutation, invalidating previously published candidates. */
    private inline fun <T> mutateLocked(block: () -> T): T = locked {
        candidateRevision.incrementAndGet()
        block()
    }

    private inline fun <T> tryMutating(defaultValue: T, block: () -> T): T = tryLocked(defaultValue) {
        candidateRevision.incrementAndGet()
        block()
    }

    private fun notifyDeploymentStatus(isDeploying: Boolean, message: String) {
        deploymentCallback?.invoke(isDeploying, message)
    }

    fun initialize(userDataDir: String, sharedDataDir: String) {
        if (!isInitialized) {
            synchronized(initLock) {
                if (!isInitialized) {
                    try {
                        candidateRevision.incrementAndGet()
                        phraseReadings = null
                        mergedEditReading = null
                        this.userDataDir = userDataDir
                        this.sharedDataDir = sharedDataDir
                        nativeInstallSignalHandler(userDataDir)
                        notifyDeploymentStatus(true, "正在加载输入法引擎...")
                        nativeSetDistributionVersion(com.kingzcheung.xime.BuildConfig.VERSION_NAME)
                        // 旧版本九键长按删掉的词放回（要在引擎读名单之前）；放不回不影响启动，下次再试。
                        runCatching { com.kingzcheung.xime.settings.LegacySuppression.release(File(userDataDir)) }
                            .onSuccess { if (it > 0) Log.i(TAG, "legacy nine-key deletions released: $it") }
                            .onFailure { Log.w(TAG, "legacy nine-key deletions kept", it) }
                        nativeInitialize(userDataDir, sharedDataDir)
                        mergedAlphabet = null
                        sessionReplaced()
                        loadedT9Model = t9ModelIdentity()
                        loadedGrammars = grammarFiles()
                        isInitialized = true

                        // 部署后主动触发：为已部署目录中所有 T9 方案打九键特有补丁
                        // （t9 四要素 + 个人词库 packs 兜底），保证第三方九键方案
                        // 首次使用前 custom.yaml 健康、用户词典生效。
                        ensureT9SchemaPatchesForDeployedSchemas(userDataDir)

                        // startup 只初始化引擎，不创建 session
                        // session 在第一次使用时延迟创建（ensureSession）
                        // 部署在后台异步运行，不阻塞

                        notifyDeploymentStatus(false, "")
                    } catch (e: Exception) {
                        FileLogger.e(TAG, "Error during Rime initialization", e)
                        notifyDeploymentStatus(false, "初始化失败")
                    }
                }
            }
        }
    }

    fun ensureSession(timeoutMs: Long = 60000L): Boolean {
        if (!isInitialized) return false

        // Quick check without lock — native calls are thread-safe reads
        if (nativeHasSession() && getAvailableSchemas().isNotEmpty()) return true

        // 等待编译完成（不持有 rimeLock，避免阻塞主线程 UI 操作）
        var waited = 0L
        while (nativeIsMaintaining() && waited < timeoutMs) {
            try {
                Thread.sleep(1000)
            } catch (_: InterruptedException) {
                return false
            }
            waited += 1000
        }

        locked {
            waited = 0L
            while (waited < timeoutMs) {
                if (!nativeHasSession()) {
                    createSession()
                }
                if (getAvailableSchemas().isNotEmpty()) {
                    return true
                }
                try {
                    Thread.sleep(1000)
                } catch (_: InterruptedException) {
                    return false
                }
                waited += 1000
            }
            FileLogger.w(TAG, "ensureSession: schemas not available after ${timeoutMs}ms, deployment may still be running")
            return false
        }
    }

    fun isMaintaining(): Boolean {
        return nativeIsMaintaining()
    }

    /** 引擎是否繁忙（维护中或 rimeLock 被占用）：非阻塞探测，供 UI 立即反馈使用。 */
    fun isEngineBusy(): Boolean {
        return nativeIsMaintaining() || rimeLock.isLocked
    }

    fun getCurrentSchema(): String {
        if (!nativeHasSession()) return ""
        // 方案不随先算的字母变：不撤先算的键。
        return tryLocked("", keepSpeculation = true) {
            nativeGetCurrentSchema() ?: ""
        }
    }

    fun processKey(keycode: Int, mask: Int): Boolean {
        if (!isInitialized) return false
        return tryMutating(false) {
            if (!nativeHasSession() && !createSession()) return@tryMutating false
            enforceAsciiWidth()
            nativeProcessKey(keycode, mask)
        }
    }

    fun processKeyAndGetResult(keycode: Int, mask: Int): RimeProcessResult {
        if (!isInitialized) return RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)
        return tryMutating(RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)) {
            if (!nativeHasSession() && !createSession())
                return@tryMutating RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)
            enforceAsciiWidth()
            withDisplayPreedit(nativeProcessKeyAndGetResult(keycode, mask))
        }
    }

    /** 后台按键队列必须等待引擎锁，不能把短暂繁忙伪装成未处理并直接上屏字母。 */
    @androidx.annotation.WorkerThread
    fun processQueuedKeyAndGetResult(keycode: Int, mask: Int, touch: String? = null): RimeProcessResult = locked(keepSpeculation = true) {
        if (!keySpeculation.hasPending) KeySpeculationMeter.noteNotPending(keySpeculation, keycode)
        if (keySpeculation.hasPending) {
            val touchTag = touchTag(applyTouch(keySpeculation.pendingBefore.orEmpty(), keycode, touch))
            val ready = if (nativeHasSession()) keySpeculation.take(keycode, mask, appliedNeighbors + touchTag)
                else null.also { keySpeculation.drop() }
            KeySpeculationMeter.outcome.set(if (ready != null) "hit" else "miss")
            // 取用先算的结果才算这次修改：和照常处理一样先加版本号再读显示用的编码。
            if (ready != null) return@locked candidateRevision.incrementAndGet().let { withDisplayPreedit(ready) }
        }
        // 九键先算的数字还挂着（换了键盘、实体键盘打进来）：先撤掉。
        settleSpeculation()
        if (isInitialized && nativeHasSession()) applyTouch(nativeGetInput().orEmpty(), keycode, touch)
        processKeyAndGetResult(keycode, mask)
    }

    /**
     * 字母布局（14/26 键、字母双拼）同九键：开始新一轮组词的这个键，先把光标前已上屏的字交给词组模型作上文
     * （t9/context_weight 决定它在整句重排里占多少；停手后模型拼句也用它）。[leftContext] 在排队前读好，
     * null = 不知道（密码框、读不到、上一轮还没打完）。只在引擎里确实没有组合时才换，打到一半不读、不换。
     */
    @androidx.annotation.WorkerThread
    fun processQueuedLetterKeyAndGetResult(keycode: Int, mask: Int, leftContext: String?,
                                           touch: String? = null): RimeProcessResult = locked(keepSpeculation = true) {
        // 首键先算（12-08）：同一个键、上文和按下时读到的一样，才直接交出先算的结果。界面还没显示上一键时
        // 这里也会进来，那时引擎里已有编码、上文用不上，按普通字母核对。
        if (!keySpeculation.hasPending) KeySpeculationMeter.noteNotPending(keySpeculation, keycode)
        if (keySpeculation.hasPending) {
            val touchTag = touchTag(applyTouch(keySpeculation.pendingBefore.orEmpty(), keycode, touch))
            val tag = (if (keySpeculation.pendingBefore.isNullOrEmpty()) firstKeyTag(appliedNeighbors, leftContext) else appliedNeighbors) + touchTag
            val ready = if (nativeHasSession()) keySpeculation.take(keycode, mask, tag)
                else null.also { keySpeculation.drop() }
            KeySpeculationMeter.outcome.set(if (ready != null) "hit" else "miss")
            if (ready != null) return@locked candidateRevision.incrementAndGet().let { withDisplayPreedit(ready) }
        }
        settleSpeculation()
        if (isInitialized && nativeHasSession() && nativeGetInput().isNullOrEmpty() &&
            nativeT9GetRemainingDigits().isNullOrEmpty()) {
            setLeftContext(leftContext)
        }
        if (isInitialized && nativeHasSession()) applyTouch(nativeGetInput().orEmpty(), keycode, touch)
        processKeyAndGetResult(keycode, mask)
    }

    /** Return the state after all deletion cleanup, with the revision that can actually be published. */
    internal fun deleteCompositionAndGetResult(): RimeProcessResult = locked { deleteCompositionKey() }

    /**
     * [deleteCompositionAndGetResult] for the keyboard's own fields (clipboard search, tool panel, new pin), which
     * route keys on Main: skipped while the engine is busy, like [clearComposition].
     */
    internal fun tryDeleteCompositionAndGetResult(): RimeProcessResult =
        tryLocked(RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)) { deleteCompositionKey() }

    private fun deleteCompositionKey(): RimeProcessResult = backspaceComposition(
        backspace = { processKeyAndGetResult(0xff08, 0) },
        clear = ::clearComposition,
        reread = { getProcessResult(it.processed) },
    )

    /** Called on the serial input executor; properties affect the next native query only. */
    internal fun setNeighborMap(encoded: String) = locked(keepSpeculation = true) {
        // 和先算时用的同一张表：属性没变，先算的结果仍然作数；换了表才撤掉。
        if (encoded != appliedNeighbors) settleSpeculation()
        nativeSetNeighborMap(encoded)
        appliedNeighbors = encoded
    }

    fun getProcessResult(processed: Boolean): RimeProcessResult {
        if (!isInitialized) return RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)
        // 必须持 rimeLock：nativeGetProcessResult 内部 RimeGetContext → Menu::Prepare
        // 会惰性生成候选页（遍历 translations），与 t9FlushRimeInput（set_input → Reset，
        // 释放旧 translations）并发会导致悬空 → ScriptTranslation::Peek 空指针崩溃。
        // 部署/编译持锁期间拿不到锁直接返回空结果（不进 native），避免阻塞调用线程。
        return tryLocked(RimeProcessResult(false, "", "", "", emptyArray(), false, false, false)) {
            withDisplayPreedit(nativeGetProcessResult(processed))
        }
    }

    fun getCandidates(): Array<String> {
        return tryLocked(emptyArray()) {
            if (!nativeHasSession()) return@tryLocked emptyArray()
            nativeGetCandidates() ?: emptyArray()
        }
    }

    fun getCandidatesWithComments(): Array<RimeCandidate> {
        return tryLocked(emptyArray()) {
            if (!nativeHasSession()) return@tryLocked emptyArray()
            val rawCandidates = nativeGetCandidatesWithComments() ?: emptyArray()
            rawCandidates.map { pair ->
                RimeCandidate(
                    text = pair.getOrElse(0) { "" },
                    comment = pair.getOrElse(1) { "" },
                    expandedOnly = pair.getOrNull(2) == "1",
                )
            }.toTypedArray()
        }
    }

    /**
     * 跨页获取整个候选列表（与引擎分页无关），供候选展开页本地分页使用。
     * @param maxCount 收集上限，防御超大列表
     */
    fun getAllCandidates(maxCount: Int = 500): Array<RimeCandidate> {
        return tryLocked(emptyArray()) {
            if (!nativeHasSession()) return@tryLocked emptyArray()
            val rawCandidates = nativeGetAllCandidates(maxCount) ?: emptyArray()
            rawCandidates.map { pair ->
                RimeCandidate(
                    text = pair.getOrElse(0) { "" },
                    comment = pair.getOrElse(1) { "" },
                    expandedOnly = pair.getOrNull(2) == "1",
                )
            }.toTypedArray()
        }
    }

    /** Explicit Debug diagnostics only; never called by the keyboard render path. */
    internal fun inspectCandidates(limit: Int = 100): Array<Array<String>> = locked {
        check(com.kingzcheung.xime.BuildConfig.DEBUG)
        if (!nativeHasSession()) emptyArray() else nativeInspectCandidates(limit.coerceIn(0, 500))
    }
    private external fun nativeInspectCandidates(limit: Int): Array<Array<String>>

    internal fun conversionPreview(): String = locked { nativeConversionPreview() }
    internal fun highlightCandidate(index: Int): Boolean = locked { nativeHighlightCandidate(index) }

    /**
     * 辅助码（AuxCodeSession）：同一把锁里读当前输入交给 [edit]，它改完返回交给引擎的条件
     * （每行“输入位置\t对得上的字”，“^”= 候选首字；空串 = 没有辅助码）。条件变了才重算候选，返回重算后的状态；
     * 没变返回 null。没开辅助码时从不调用，引擎什么都不多做。
     */
    internal fun editAuxCode(edit: (input: String) -> String?): RimeProcessResult? = editPinyinAndReadState {
        val spec = edit(nativeGetInput().orEmpty()) ?: return@editPinyinAndReadState false
        nativeSetAuxCode(spec.toByteArray(Charsets.UTF_8)).also { if (it) candidateRevision.incrementAndGet() }
    }

    /** 引擎里还成立的条件（测试、核对用）。 */
    internal fun currentAuxCode(): String = locked { nativeGetAuxCode()?.toString(Charsets.UTF_8).orEmpty() }

    /** 不读状态，只清掉条件（上屏、清空、换方案时）。 */
    internal fun clearAuxCode() { locked { if (nativeSetAuxCode(ByteArray(0))) candidateRevision.incrementAndGet() } }
    private external fun nativeConversionPreview(): String
    private external fun nativeHighlightCandidate(index: Int): Boolean
    private external fun nativeSetAuxCode(spec: ByteArray): Boolean
    private external fun nativeSetAuxAuto(table: ByteArray)

    /** 双拼辅助码自动识别的形码表（[AuxCodeTables.autoTable]）；关掉传空。表留在引擎里，会话重建后自动补上。 */
    @Volatile private var directAuxInstalled = false
    internal fun setAuxAuto(table: ByteArray) {
        if (table.isEmpty() && !directAuxInstalled) return
        locked {
            nativeSetAuxAuto(table)
            directAuxInstalled = table.isNotEmpty()
        }
    }
    private external fun nativeGetAuxCode(): ByteArray?

    private var phraseReadings: Map<Pair<String, String>, String>? = null
    private var mergedEditReading: Pair<String, String>? = null

    private fun displayPreedit(input: String, preedit: String, candidates: Array<RimeCandidate>?): String {
        val schema = nativeGetCurrentSchema().orEmpty()
        val profile = com.kingzcheung.xime.settings.InputProfiles.describe(schema)
        val reading = displayReading(input, preedit, candidates, schema, profile)
        if (profile.layout.kind != com.kingzcheung.xime.settings.LayoutKind.T9 || input.isEmpty() ||
            (profile.scheme != com.kingzcheung.xime.settings.InputScheme.PINYIN &&
                profile.scheme != com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN)) return reading
        val separators = nativeT9ManualSeparators()
        if (separators == null) t9InitialBeforeSplit = null
        return t9MarkedPreedit(input, reading, separators,
            profile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN, t9InitialBeforeSplit)
    }

    private fun displayReading(input: String, preedit: String, candidates: Array<RimeCandidate>?,
        schema: String, profile: com.kingzcheung.xime.settings.InputProfile): String {
        val top = candidates?.firstOrNull()
        val spelling = top?.comment.orEmpty()
        if (profile.scheme == com.kingzcheung.xime.settings.InputScheme.STROKE)
            return if (strokeGlyphPreedit && !nativeIsAsciiMode()) strokeGlyphs(preedit) else preedit
        if (profile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.T9 &&
            profile.scheme == com.kingzcheung.xime.settings.InputScheme.PINYIN &&
            top != null && input.isNotEmpty() && preedit == input && spelling == input && input.all { it in '2'..'9' }) {
            val readings = phraseReadings ?: com.kingzcheung.xime.settings.PersonalDictManager
                .t9PhraseReadings(File(userDataDir)).also { phraseReadings = it }
            readings[top.text to input]?.let { return it }
        }
        if (profile.hasExactT9Letters(input, preedit)) return input
        // A nine-key caret inside the code leaves the raw keys after it in Rime's preedit.
        t9CaretReading?.let { (code, reading) ->
            if (code == input && reading.isNotEmpty() && preedit != reading &&
                (nativePinyinEditSnapshot().getOrNull(1)?.toIntOrNull() ?: input.length) < input.length) return reading
        }
        if (doublePinyinKeysPreedit && com.kingzcheung.xime.settings.DoublePinyinSchemes.isT9(schema)) return t9DoublePinyinPreedit(input, preedit, spelling, schema)
        // 注音：没转成字的尾巴 Rime 照大千键码原样显示（ㄒㄧㄢˋy、ㄗㄞˋfm4），换回注音符号（yuzlyn 12-01「碼字長一點就出現字母了」）。
        if (profile.scheme == com.kingzcheung.xime.settings.InputScheme.ZHUYIN && !nativeIsAsciiMode())
            return com.kingzcheung.xime.service.ZhuyinKeys.displayPreedit(preedit, input)
        val groups = if (profile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14) merged14Groups else
            com.kingzcheung.xime.settings.CustomKeyboardLayouts.forSchema(schema)?.mergedGroups.orEmpty()
        if (groups.none { it.length > 1 } || nativeIsAsciiMode()) return preedit
        val snapshot = nativePinyinEditSnapshot()
        val confirmedAt = snapshot.getOrNull(2)?.toIntOrNull()?.coerceIn(0, input.length) ?: 0
        val confirmedText = snapshot.getOrNull(3).orEmpty()
        // 长按改完局部后整句是一个已选的段，Rime 算整串都确认了：以前把整句当前缀再接大写原码（明天… + MUBG…），
        // 回车也上屏这串（12-06 平板 14 键）。这时按没确认显示整句的读音。
        val wholeEdited = input.isNotEmpty() && confirmedAt >= input.length && top != null && confirmedText == top.text
        val (confirmed, prefix) = if (wholeEdited) 0 to ""
            else resolveMergedPreeditPrefix(preedit, confirmedAt, confirmedText)
        // 14 键双拼的首选读音是全拼，换成这个方案的双拼键才能和合并编码一一对上。
        fun readingOf(comment: String) =
            if (profile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN) doublePinyinReading(comment, schema) else comment
        val reading = readingOf(spelling)
        val caret = snapshot.getOrNull(1)?.toIntOrNull() ?: input.length
        // At an interior caret Rime translates the prefix and echoes its physical keys for the tail.
        if (mergedEditReading?.first != input || caret !in confirmed until input.length) mergedEditReading = null
        val editReading = mergedEditReading?.second
        // 「双拼编码显示全拼」开着（11-21 他报：开了还是双拼字母）：合并键上的双拼也显示全拼；光标在编码中间改键时仍显示键。
        if (profile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN && !doublePinyinKeysPreedit &&
            editReading == null && caret >= input.length) {
            mergedDoublePinyinFullPreedit(input.drop(confirmed), reading, spelling, groups)?.let { return prefix + it }
        }
        if (editReading != null) return prefix + merged14Preedit(input.drop(confirmed), preedit.removePrefix(prefix), editReading, groups)
        // 首选是英文词、混合词（B站）或没有读音的短语时，它的注释对不上合并键，以前就显示 Rime 的大写原码。
        // 依次试首选的读音、首选本身的英文字母、后面候选的读音，用第一个把每个键都对上的（用户 11-13「1.15.68 修的十四键又回来了」）。
        val readings = buildList {
            add(reading)
            top?.text?.takeIf { t -> t.isNotEmpty() && t.all { it in 'a'..'z' || it in 'A'..'Z' } }?.let { add(it.lowercase()) }
            candidates?.drop(1)?.take(MERGED14_READING_LOOKAHEAD)?.forEach { add(readingOf(it.comment)) }
        }
        return prefix + merged14PreeditFrom(input.drop(confirmed), preedit.removePrefix(prefix), readings, groups)
    }

    /**
     * 「双拼编码显示全拼」关闭时显示双拼键：输入法服务按设置写入。
     * 双拼九键在这里把显示的读音换成双拼键（[t9DoublePinyinKeys]）；26 键由方案补丁清空编码显示规则，不经过这里；
     * 合并键（14 键、自建布局）上的双拼本来显示键，开着「显示全拼」时在这里换成首选的全拼（[mergedDoublePinyinFullPreedit]）。
     */
    @Volatile var doublePinyinKeysPreedit = false

    /**
     * 「笔画编码显示成 一丨丿丶乛」打开时由输入法服务写入。对上候选的那段由方案补丁换成笔画，
     * 没对上候选的那段 Rime 照原样给字母，这里一起换，整串不会一半字母一半笔画（11-18）。
     */
    @Volatile var strokeGlyphPreedit = false

    /** 已选定的中文原样留着，后面的数字按首选读音换成双拼键；换不了时照原来显示。 */
    private fun t9DoublePinyinPreedit(input: String, preedit: String, spelling: String, schema: String): String {
        val scheme = com.kingzcheung.xime.settings.DoublePinyinSchemes.find(schema) ?: return preedit
        if (nativeIsAsciiMode()) return preedit
        val snapshot = nativePinyinEditSnapshot()
        val confirmed = snapshot.getOrNull(2)?.toIntOrNull()?.coerceIn(0, input.length) ?: 0
        val prefix = snapshot.getOrNull(3).orEmpty()
        if (!preedit.startsWith(prefix) || preedit.removePrefix(prefix).any { it.code > 0x7f }) return preedit
        return t9DoublePinyinKeys(input.drop(confirmed), spelling, scheme)?.let { prefix + it } ?: preedit
    }

    private fun withDisplayPreedit(result: RimeProcessResult): RimeProcessResult = result.copy(
        preeditText = displayPreedit(result.inputText, result.preeditText, result.candidates),
        engineRevision = candidateRevision.get()).also { noteTypoView(it.inputText, it.candidates); noteCommit(it.committedText) }

    /** For destructive routing: null means busy/unavailable, never an empty composition. */
    internal fun compositionActiveForDeletion(): Boolean? {
        if (!isInitialized) return null
        return tryLocked<Boolean?>(null) {
            if (nativeIsMaintaining()) null
            else if (!nativeHasSession()) false
            else !nativeGetInput().isNullOrEmpty() || !nativeT9GetRemainingDigits().isNullOrEmpty()
        }
    }

    fun getInput(): String {
        return tryLocked("") {
            nativeGetInput() ?: ""
        }
    }

    /**
     * 批量查询当前 composition 全部信息。
     *
     * 一次 JNI 调用返回 input、preedit、committedText、candidates、分页和 ascii_mode，
     * 是 T9 路径 updateUI 的首选查询接口，可替代多次独立 JNI 调用。
     */
    fun getComposition(): RimeComposition {
        return tryLocked(RimeComposition("", "", "", emptyArray(), false, false, false)) {
            nativeGetComposition().let { result -> result.copy(preedit = displayPreedit(
                result.input, result.preedit, result.candidates), engineRevision = candidateRevision.get()) }
                .also { noteTypoView(it.input, it.candidates); noteCommit(it.committedText) }
        }
    }

    fun selectCandidate(index: Int): Boolean {
        return tryMutating(false) {
            if (!nativeHasSession()) return@tryMutating false
            nativeSelectCandidate(index)
        }
    }

    /**
     * 按候选列表全局索引选词（跨页，与 getAllCandidates 遍历顺序一致）。
     * 候选展开页本地分页点选走此接口：本地页内索引 + 页偏移 = 全局索引。
     */
    fun selectCandidateByGlobalIndex(index: Int): Boolean {
        return tryMutating(false) {
            if (!nativeHasSession()) return@tryMutating false
            nativeSelectCandidateByGlobalIndex(index)
        }
    }

    /**
     * 删除当前页候选（长按候选栏删除自造词）。
     * 标准 C API delete_candidate_on_current_page：librime 对用户词典词条
     * 执行 tombstone 标记（UpdateEntry -1），键盘无关（T9/全键盘通用）。
     * @param index 当前页内的候选索引
     */
    fun deleteCandidateOnCurrentPage(index: Int): Boolean {
        return tryMutating(false) {
            if (!nativeHasSession()) return@tryMutating false
            nativeDeleteCandidateOnCurrentPage(index)
        }
    }

    /**
     * 按候选列表全局索引删除（跨页，与 getAllCandidates 遍历顺序一致），
     * 供候选展开页本地分页长按删除自造词。
     */
    fun deleteCandidateByGlobalIndex(index: Int): Boolean {
        return tryMutating(false) {
            if (!nativeHasSession()) return@tryMutating false
            nativeDeleteCandidateByGlobalIndex(index)
        }
    }

    fun pageDown(): Boolean {
        return tryMutating(false) {
            if (!nativeHasSession()) return@tryMutating false
            nativePageDown()
        }
    }

    fun pageUp(): Boolean {
        return tryMutating(false) {
            if (!nativeHasSession()) return@tryMutating false
            nativePageUp()
        }
    }

    fun hasNextPage(): Boolean {
        return tryLocked(false) {
            if (!nativeHasSession()) return@tryLocked false
            nativeHasNextPage()
        }
    }

    fun hasPrevPage(): Boolean {
        return tryLocked(false) {
            if (!nativeHasSession()) return@tryLocked false
            nativeHasPrevPage()
        }
    }

    fun commit(): String {
        return tryMutating("") {
            (nativeCommit() ?: "").also(::noteCommit)
        }
    }

    /** 用户取消输入从后台按键队列调用：等待引擎锁，不能把清空操作静默丢掉。 */
    internal fun clearQueuedComposition() = mutateLocked {
        if (nativeHasSession()) nativeClearComposition()
    }

    fun clearComposition() {
        if (!nativeHasSession()) return
        tryMutating(Unit) {
            nativeClearComposition()
        }
    }

    /**
     * Ends the composition from the input FIFO. T9 keeps its own digit buffer and segments beside
     * Rime's input, and after a partial choice it no longer resets them from an empty Rime input:
     * clearing only Rime brought the old digits back with the next key (至少 chosen from
     * zhishaoyao, Enter, then 64 showed zhi'qian'yao'ni). [t9] clears that state too.
     */
    internal fun endQueuedComposition(t9: Boolean) = mutateLocked {
        if (!nativeHasSession()) return@mutateLocked
        if (t9 && isInitialized) nativeT9ClearComposition(1)
        nativeClearComposition()
    }

    /** [endQueuedComposition] for Main-thread callers: skipped, like [clearComposition], while the engine is busy. */
    fun endComposition(t9: Boolean) {
        if (!nativeHasSession()) return
        tryMutating(Unit) {
            if (t9 && isInitialized) nativeT9ClearComposition(1)
            nativeClearComposition()
        }
    }

    /**
     * 设置 RIME 引擎的输入字符串。
     *
     * 一次 JNI 调用完成整个输入设置，替代逐字符 processKey。
     * 调用后引擎会重新执行完整的处理管线（Speller → Segmentor → Translator）。
     * 支持分隔符 '，如 setInput("ji'he") 会告知 RIME 音节边界。
     *
     * @param input 拼音或数字字符串，如 "zhongguo" 或 "54482"
     * @return 是否设置成功
     */
    fun setInput(input: String): Boolean {
        if (!isInitialized) return false
        return tryMutating(false) {
            if (!nativeHasSession() && !createSession()) return@tryMutating false
            val japanese = !nativeIsAsciiMode() && com.kingzcheung.xime.settings.InputProfiles
                .describe(nativeGetCurrentSchema().orEmpty()).capabilities.japaneseConversion
            // 九键选了前半句、剩下的数字重新当成一串：落点跟着去掉前面几个，先交给引擎再换编码。
            val costs = touchTrail.rebase(input)
            if (costs != appliedTouch) {
                nativeSetTouchCosts(costs)
                appliedTouch = costs
            }
            nativeSetInput(if (japanese) canonicalJapaneseRomaji(input) else input)
        }
    }

    internal fun saveClearUndo(): Boolean = locked {
        isInitialized && nativeHasSession() && !nativeIsAsciiMode() && nativeSaveClearUndo()
    }

    internal fun restoreClearUndo(expectedRevision: Long): RimeProcessResult? = locked {
        if (!isInitialized || !nativeHasSession() || candidateRevision.get() != expectedRevision || nativeIsAsciiMode()) return@locked null
        if (!nativeRestoreClearUndo()) return@locked null
        candidateRevision.incrementAndGet()
        withDisplayPreedit(nativeGetProcessResult(true))
    }

    internal fun discardClearUndo() = locked { nativeDiscardClearUndo() }
    private external fun nativeSaveClearUndo(): Boolean
    private external fun nativeRestoreClearUndo(): Boolean
    private external fun nativeDiscardClearUndo()

    /** Snapshot/apply run on the existing input FIFO, under one engine lock. */
    /**
     * Rime 自己的编码读音（不经 [displayPreedit]），去掉已选的字。字母键盘编辑条按它找自动分割：
     * 14 键光标在编码中间时显示用的读音就是编辑缓冲本身，没有分割（12-07 平板 f6 zhedu| ma）；
     * Rime 这里照样按音节用空格隔开（合并键是大写原码，比的时候按键组）。
     */
    internal fun rawPinyinEditReading(): String = locked {
        if (!nativeHasSession()) "" else nativePinyinEditSnapshot().let {
            it.getOrNull(4).orEmpty().removePrefix(it.getOrNull(3).orEmpty()).trim()
        }
    }

    internal fun readPinyinEditSnapshot(): Array<String> = locked {
        if (nativeHasSession()) nativePinyinEditSnapshot().also { snapshot ->
            if (snapshot.size > 4) snapshot[4] = displayPreedit(snapshot[0], snapshot[4],
                nativeGetCandidatesWithComments()?.take(MERGED14_READING_LOOKAHEAD + 1)
                    ?.map { RimeCandidate(it.getOrElse(0) { "" }, it.getOrElse(1) { "" }) }?.toTypedArray())
        } else emptyArray()
    }

    /** A layout binding doesn't tell us whether the active processor owns a separate digit buffer. */
    internal fun readDeleteDragInput(schema: String): Pair<Array<String>, String>? = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode() ||
            nativeGetCurrentSchema() != schema) return@locked null
        nativePinyinEditSnapshot() to nativeT9GetRemainingDigits().orEmpty()
    }

    /** Walk the raw nine-key tail with real keys so the next ordinary Backspace retains its undo history. */
    internal fun moveDeleteDragDigits(expected: String, target: String, schema: String, current: () -> Boolean): Boolean =
        mutateLocked {
            if (!current() || !nativeHasSession() || nativeIsAsciiMode() || nativeGetCurrentSchema() != schema ||
                nativeGetInput().orEmpty() != expected || nativeT9GetRemainingDigits().orEmpty() != expected ||
                !(expected.startsWith(target) || target.startsWith(expected))) return@mutateLocked false
            var length = expected.length
            while (length != target.length) {
                val key = if (length > target.length) { length--; 0xff08 } else target[length++].code
                if (!current() || !nativeProcessKey(key, 0)) return@mutateLocked false
                nativeT9FlushRimeInput()
            }
            nativeGetInput().orEmpty() == target && nativeT9GetRemainingDigits().orEmpty() == target
        }

    /** Queried only while the expanded reading rail is visible, off the UI thread. */
    internal fun readPinyinSyllableChoices(expectedRevision: Long, merged14: Boolean,
        isStillCurrent: () -> Boolean = { true }): PinyinSyllableChoices? = locked {
        if (!isInitialized || !nativeHasSession() || !isStillCurrent() || nativeIsAsciiMode() ||
            candidateRevision.get() != expectedRevision) return@locked null
        val snapshot = nativePinyinEditSnapshot()
        val input = snapshot.getOrNull(0).orEmpty()
        val confirmed = snapshot.getOrNull(2)?.toIntOrNull() ?: return@locked null
        if (input.isEmpty() || confirmed !in 0..input.length) return@locked null
        val group = if (merged14)
            MergedLetterInput.singleKeyGroup(input, snapshot.getOrNull(1)?.toIntOrNull(), confirmed)
                ?.takeIf { pair ->
                    val alphabet = mergedSpellerAlphabet()
                    pair.first().uppercaseChar() in alphabet && pair.all { it in alphabet }
                }
        else null
        val options = if (group == null) parsePinyinSyllableOptions(nativePinyinSyllableOptions(), input, confirmed)
            else emptyList()
        if (group == null && options.isEmpty()) return@locked null
        PinyinSyllableChoices(0L, nativeGetCurrentSchema().orEmpty(), expectedRevision, input,
            confirmed, snapshot.getOrNull(3).orEmpty(), options, group,
            chosen = if (group == null) nativePinyinSyllablesChosen() else 0)
    }

    /** Takes back the last chosen syllable; null when none is chosen or the choices are stale. */
    internal fun undoPinyinSyllable(owner: PinyinSyllableChoices,
        isStillCurrent: () -> Boolean = { true }): RimeProcessResult? = locked {
        if (!isInitialized || !nativeHasSession() || !isStillCurrent() || nativeIsAsciiMode() ||
            owner.letterGroup != null) return@locked null
        val before = nativePinyinEditSnapshot()
        if (!owner.matches(nativeGetCurrentSchema().orEmpty(), candidateRevision.get(),
                before.getOrNull(0).orEmpty(), before.getOrNull(2)?.toIntOrNull() ?: -1,
                before.getOrNull(3).orEmpty())) return@locked null
        editPinyinAndReadState {
            if (!nativeUndoPinyinSyllable(owner.inputText, owner.schemaId)) return@editPinyinAndReadState false
            candidateRevision.incrementAndGet()
            true
        }
    }

    /** Native graph restriction handles shuangpin collisions and xian versus xi+an. */
    internal fun selectPinyinSyllable(owner: PinyinSyllableChoices, index: Int,
        isStillCurrent: () -> Boolean = { true }): RimeProcessResult? = locked {
        if (!isInitialized || !nativeHasSession() || !isStillCurrent() || nativeIsAsciiMode()) return@locked null
        val before = nativePinyinEditSnapshot()
        if (!owner.matches(nativeGetCurrentSchema().orEmpty(), candidateRevision.get(),
                before.getOrNull(0).orEmpty(), before.getOrNull(2)?.toIntOrNull() ?: -1,
                before.getOrNull(3).orEmpty())) return@locked null
        val group = owner.letterGroup
        editPinyinAndReadState {
            if (group != null) {
                if (MergedLetterInput.singleKeyGroup(owner.inputText, before.getOrNull(1)?.toIntOrNull(),
                        owner.protectedLength) != group) return@editPinyinAndReadState false
                val letter = group.getOrNull(index)?.toString() ?: return@editPinyinAndReadState false
                if (letter == owner.inputText) return@editPinyinAndReadState true
                if (!nativeSetInput(letter)) return@editPinyinAndReadState false
            } else {
                val option = owner.options.getOrNull(index) ?: return@editPinyinAndReadState false
                if (!nativeSelectPinyinSyllable(owner.inputText, owner.schemaId, option.start, option.end,
                        option.syllableId)) return@editPinyinAndReadState false
            }
            candidateRevision.incrementAndGet()
            true
        }
    }

    internal fun applyPinyinEdit(expectedInput: String, newInput: String, caret: Int,
        protectedLength: Int = 0, protectedText: String = "", expectedSchema: String? = null,
        visibleReading: String? = null,
        onFullPreedit: ((preedit: String, confirmedText: String) -> Unit)? = null,
        isStillCurrent: () -> Boolean = { true },
    ): Boolean = mutateLocked {
        if (!nativeHasSession() || !isStillCurrent() || nativeIsAsciiMode() ||
            (expectedSchema != null && nativeGetCurrentSchema() != expectedSchema) ||
            nativeGetInput().orEmpty() != expectedInput) return@mutateLocked false
        val snapshot = nativePinyinEditSnapshot()
        if (snapshot.getOrNull(2)?.toIntOrNull() != protectedLength || snapshot.getOrNull(3).orEmpty() != protectedText) return@mutateLocked false
        // A cursor step must not rebuild unchanged code or discard confirmed segments.
        val inputChanged = newInput != expectedInput
        if (inputChanged) {
            if (!nativeSetInput(newInput)) return@mutateLocked false
            // nativeSetInput 已在末尾完成整串分词；在光标置回中间前取走整串读音，避免被光标截断。
            if (onFullPreedit != null) {
                val full = nativePinyinEditSnapshot()
                onFullPreedit(full.getOrNull(4).orEmpty(), full.getOrNull(3).orEmpty())
            }
        }
        val clampedCaret = caret.coerceIn(0, newInput.length)
        nativeSetCaret(clampedCaret)
        if (!inputChanged && onFullPreedit != null && clampedCaret >= newInput.length) {
            val full = nativePinyinEditSnapshot()
            onFullPreedit(full.getOrNull(4).orEmpty(), full.getOrNull(3).orEmpty())
        }
        mergedEditReading = visibleReading?.takeIf { caret < newInput.length }?.let { newInput to it }
        true
    }

    /**
     * Nine-key code caret after [keys] code keys: candidates then cover only the code before it,
     * as with full pinyin. Only the caret moves, so no ambiguous reading is locked; the reading of
     * the whole code is kept for display, since Rime shows the keys after the caret as digits.
     */
    internal fun placeT9CodeCaret(keys: Int, expectedInput: String? = null, expectedSchema: String? = null,
        isStillCurrent: () -> Boolean = { true },
    ): Boolean = mutateLocked {
        if (!nativeHasSession() || !isStillCurrent() || nativeIsAsciiMode() ||
            (expectedSchema != null && nativeGetCurrentSchema() != expectedSchema)) return@mutateLocked false
        val input = nativeGetInput().orEmpty()
        if (expectedInput != null && input != expectedInput) return@mutateLocked false
        val snapshot = nativePinyinEditSnapshot()
        val caret = snapshot.getOrNull(1)?.toIntOrNull() ?: input.length
        if (caret >= input.length) t9CaretReading = input to snapshot.getOrNull(4).orEmpty()
        val target = offsetAfterCodeKeys(input, keys)
        if (target != caret) {
            candidateRevision.incrementAndGet()
            nativeSetCaret(target)
        }
        true
    }

    /** Keys left before the code caret after a partial nine-key choice; -1 when it is at the end. */
    @Volatile private var t9CaretKeysAfterChoice = -1

    /** After the remaining keys of a partial choice are set, put back the caret the choice did not reach. */
    internal fun restoreT9CaretAfterChoice(remaining: String) {
        val keys = t9CaretKeysAfterChoice
        val reading = t9ReadingAfterChoice
        t9CaretKeysAfterChoice = -1
        t9ReadingAfterChoice = ""
        if (keys > 0 && keys < codeKeysBefore(remaining, remaining.length) && placeT9CodeCaret(keys, remaining) &&
            reading.count { it != ' ' && it != '\'' } == codeKeysBefore(remaining, remaining.length))
            t9CaretReading = remaining to reading
    }

    @Volatile private var t9ReadingAfterChoice = ""

    /** Whole-code reading of the nine-key code whose caret [placeT9CodeCaret] moved. */
    @Volatile private var t9CaretReading: Pair<String, String>? = null

    /** 实体键盘左右键：编码内移动一个字母；已在该方向的尽头时返回 null，不绕回。 */
    internal fun moveCompositionCaret(delta: Int): RimeProcessResult? = editPinyinAndReadState {
        if (!isInitialized || !nativeHasSession() || nativeIsAsciiMode()) return@editPinyinAndReadState false
        val snapshot = nativePinyinEditSnapshot()
        val target = compositionCaretStep(snapshot.getOrNull(0).orEmpty(),
            snapshot.getOrNull(1)?.toIntOrNull() ?: return@editPinyinAndReadState false,
            snapshot.getOrNull(2)?.toIntOrNull() ?: 0, delta) ?: return@editPinyinAndReadState false
        candidateRevision.incrementAndGet()
        nativeSetCaret(target)
        true
    }

    /** The editor changes composition only: snapshot it in the same lock, never consume a commit. */
    internal fun editPinyinAndReadState(apply: () -> Boolean): RimeProcessResult? = locked {
        if (!apply()) return@locked null
        val snapshot = nativePinyinEditSnapshot()
        val candidates = nativeGetCandidatesWithComments().orEmpty().map { pair ->
            RimeCandidate(pair.getOrElse(0) { "" }, pair.getOrElse(1) { "" })
        }.toTypedArray()
        RimeProcessResult(
            processed = true, committedText = "", inputText = snapshot.getOrNull(0).orEmpty(),
            preeditText = displayPreedit(snapshot.getOrNull(0).orEmpty(), snapshot.getOrNull(4).orEmpty(), candidates), candidates = candidates,
            isAsciiMode = nativeIsAsciiMode(), hasNextPage = nativeHasNextPage(), hasPrevPage = nativeHasPrevPage(),
            engineRevision = candidateRevision.get(),
        )
    }

    /** Rebuild both the nine-key buffer and undo model; setInput alone leaves stale digits. */
    internal fun applyT9PinyinEdit(expectedInput: String, input: String, expectedRemainingDigits: String? = null,
        expectedSchema: String? = null, isStillCurrent: () -> Boolean = { true },
    ): Boolean = mutateLocked {
        if (!nativeHasSession() || !isStillCurrent() || nativeIsAsciiMode() ||
            (expectedSchema != null && nativeGetCurrentSchema() != expectedSchema) ||
            nativeGetInput().orEmpty() != expectedInput) return@mutateLocked false
        if (expectedRemainingDigits != null && nativeT9GetRemainingDigits().orEmpty() != expectedRemainingDigits) return@mutateLocked false
        if (!nativeT9ReplaceEditableSuffix(input)) return@mutateLocked false
        nativeT9FlushRimeInput()
        true
    }

    private external fun nativeT9ReplaceEditableSuffix(input: String): Boolean

    private external fun nativeCanSpeculatePinyinKey(keycode: Int): Boolean
    private external fun nativeSaveKeySpeculation(): Boolean
    private external fun nativeRestoreKeySpeculation(): Boolean
    private external fun nativeDropKeySpeculation()
    private external fun nativeT9SpeculateDigit(keycode: Int): Boolean
    private external fun nativePinyinEditSnapshot(): Array<String>
    private external fun nativePinyinSyllableOptions(): Array<String>
    private external fun nativeSelectPinyinSyllable(expectedInput: String, expectedSchema: String,
        start: Int, end: Int, syllableId: Int): Boolean
    private external fun nativePinyinSyllablesChosen(): Int
    private external fun nativeUndoPinyinSyllable(expectedInput: String, expectedSchema: String): Boolean
    private external fun nativeSetCaret(caret: Int)

    // English stays half-width even after restoring full_shape from a Chinese schema.
    // Called under the engine lock; deliberate Chinese full-width input is unchanged.
    private fun enforceAsciiWidth() {
        if (nativeIsAsciiMode() && nativeGetOption("full_shape")) nativeSetOption("full_shape", false)
    }

    fun toggleAsciiMode(): Boolean {
        // 用户显式切换操作：阻塞等待锁（部署/维护持锁时排队，完成后自动切换），
        // 不静默失败；调用方保证不在主线程执行（ImeKeyRouter 的 key-process 线程）。
        return mutateLocked {
            if (!nativeHasSession() && !createSession()) return@mutateLocked false
            nativeToggleAsciiMode().also { enforceAsciiWidth() }
        }
    }

    fun isAsciiMode(): Boolean {
        // 中英状态不随先算的字母变：不撤先算的键。
        return tryLocked(false, keepSpeculation = true) {
            if (!nativeHasSession() && !createSession()) return@tryLocked false
            nativeIsAsciiMode()
        }
    }

    @androidx.annotation.WorkerThread
    fun setOption(option: String, value: Boolean): Boolean = mutateLocked {
        if (!isInitialized || !nativeHasSession()) return@mutateLocked false
        nativeSetOption(option, value)
        true
    }

    /**
     * 键盘刚往输入框里上屏了 [text]（点候选、联想、手写、语音，照输入框里的样子）。选词记录按「前面的字」记，只认在这里
     * 打过的字，别人写的、粘贴的、无痕时打的不写进去；调用方已排除粘贴、密码框、联系人和无痕。只在内存里，不等引擎锁。
     */
    internal fun noteTypedText(text: String) {
        // 和交给引擎的前文同一个写法（[setLeftContext]），对得上才认得出是在这里打的。
        if (isInitialized && !learningOff) nativeNoteTypedText(readText(text))
    }

    /**
     * 键盘换到另一个输入框。整句里「他/她/它」跟着上一次打的走（recent_pronoun.h），换了聊天就未必还在说那个人：同一个应用里
     * 少听一半，换了应用（[forget]）不再听。
     */
    internal fun noteOtherField(forget: Boolean) {
        if (isInitialized) nativeNoteOtherField(forget)
    }

    /** 无痕：引擎不从上屏学习；会话重建后由原生层自动补设。 */
    fun setIncognito(on: Boolean) = locked {
        learningOff = on
        nativeSetIncognito(on)
    }

    @Volatile private var learningOff = false

    /** 最近一次上屏，供「删掉刚上屏的词不学习」判断（见 [RejectedCommit]）。 */
    internal val rejectedCommit = RejectedCommit()

    /** 每段 Rime 上屏文字只从原生层取出一次，在这里记下；没有上屏时不动。 */
    private fun noteCommit(text: String) {
        if (text.isEmpty()) return
        rejectedCommit.committed(text, learned = !learningOff)
        // 手选上屏了挪下去的整句：回到原位（12-12）。无痕模式不写盘。
        if (!learningOff && userDataDir.isNotEmpty()) runCatching { SentenceBlockList.unblockCommitted(File(userDataDir), text) }
        if (typoTracking) synchronized(typoLock) {
            typoCommit = TypoKeys(text, typoInput, typoShown)
            typoInput = ""
            typoShown = emptyList()
        }
    }

    /**
     * 「打错的句子」（report/TypoReports）：打完一串键时候选栏前几个，和上屏时交出的那串键。
     * 只在用户打开「自动记下打错的句子」时由输入法服务打开 [typoTracking]，只在内存里，不写盘。
     * 同一串键（选了半句、翻页）只记第一次看到的候选，那才是打完键时的首选。
     */
    data class TypoKeys(val text: String, val keys: String, val shown: List<String>)

    @Volatile var typoTracking = false
    private val typoLock = Any()
    private var typoInput = ""
    private var typoShown: List<String> = emptyList()
    private var typoCommit: TypoKeys? = null

    private fun noteTypoView(input: String, candidates: Array<RimeCandidate>) {
        if (!typoTracking || input.isEmpty()) return
        synchronized(typoLock) {
            if (input == typoInput) return
            typoInput = input
            typoShown = candidates.take(5).map { it.text }
        }
    }

    /** 输入法服务上屏 [text] 时取走对应的按键和候选；不是这段（剪贴板、联想词等）时为 null。 */
    fun takeTypoCommit(text: String): TypoKeys? = synchronized(typoLock) {
        typoCommit.also { typoCommit = null }?.takeIf { it.text == text }
    }

    /** 拿锁读：引擎那边打着字也会改这张表，不拿锁读会撞上。只在后台线程调（方案开关的读写都在按键线程或 IO 线程）。 */
    fun getOption(option: String): Boolean = locked(keepSpeculation = true) {
        nativeHasSession() && nativeGetOption(option)
    }

    fun setPageSize(schemaId: String, pageSize: Int) {
        // onStartInput may run while the worker is switching/deploying a schema.
        // Do not mutate shared native configuration concurrently or block the UI on deployment.
        tryMutating(Unit) {
            if (isInitialized && !nativeIsMaintaining()) nativeSetPageSize(schemaId, pageSize)
        }
    }

    /**
     * 换方案成功后通知（锁已放开，在调用 switchSchema 的线程上）。服务拿它在键盘开着换到九键时补读词组模型；
     * 只放一个，服务创建时设、销毁时清。
     */
    @Volatile var onSchemaSwitched: ((String) -> Unit)? = null

    fun switchSchema(schemaId: String): Boolean {
        // 部署/全量编译进行中（30s+）不阻塞等待：直接返回 false，避免主线程
        // onStartInput/selectSchema 等路径 ANR。部署完成后的 initRimeEngine
        // 流程会重新切换方案。非部署场景保持阻塞锁语义，保证切换可靠。
        if (isMaintaining()) {
            FileLogger.w(TAG, "switchSchema($schemaId) skipped: deployment in progress")
            return false
        }
        val switched = switchSchemaLocked(schemaId)
        if (switched) runCatching { onSchemaSwitched?.invoke(schemaId) }
        return switched
    }

    private fun switchSchemaLocked(schemaId: String): Boolean {
        mutateLocked {
            if (!nativeHasSession()) {
                FileLogger.w(TAG, "switchSchema($schemaId) failed: no rime session")
                return false
            }
            // 在切换方案前，确保 T9 方案的 schema 补丁已注入
            // 这会在 user_data_dir 中创建 {schemaId}.custom.yaml 文件，
            // RIME 引擎加载方案时会自动应用 custom.yaml 中的 patch 补丁
            nativeEnsureT9SchemaPatches(schemaId)
            phraseReadings = null
            mergedEditReading = null
            val switched = nativeSwitchSchema(schemaId)
            mergedAlphabet = null
            if (switched) schemaAppliedGeneration = sessionGeneration.get()
            if (switched) mergedSpellerAlphabet()
            // 九键的上文只有九键键盘会更新（每次开始组词时重设）。换到别的布局后它还留在引擎里，
            // 14 键停手后拼整句会把九键最后上屏的那句当成上文。换方案就清掉，九键下次开始组词会重新设。
            if (switched && t9LeftContext != null) {
                setLeftContext(null)
            }
            if (!switched) {
                // 常见于方案未部署（不在 schema_list，如老版本升级残留）：
                // 留证便于反馈日志定位（用户症状：键盘已切换但按键无候选）
                FileLogger.w(TAG, "switchSchema($schemaId) failed: schema not available, current=${getCurrentSchema()}")
            }
            return switched
        }
    }

    /**
     * Re-selects the current schema so its translators re-read phrase files saved since: an open
     * session never sees a phrase added to custom_phrase.txt (host engine probe, 2026-10-23).
     * Input FIFO only; any unfinished composition is dropped, like a schema switch.
     */
    internal fun reloadQueuedSchema(): Boolean = mutateLocked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@mutateLocked false
        val current = nativeGetCurrentSchema().orEmpty()
        mergedAlphabet = null
        phraseReadings = null
        mergedEditReading = null
        (current.isNotEmpty() && nativeSwitchSchema(current)).also {
            if (it) schemaAppliedGeneration = sessionGeneration.get()
        }
    }

    fun startMaintenance(full: Boolean): Boolean {
        if (!isInitialized) return false
        mutateLocked {
            sessionReplaced()
            return nativeStartMaintenance(full)
        }
    }

    fun deploy(): Boolean {
        if (!isInitialized) return false
        mutateLocked {
            // 部署前确保 T9 补丁（含个人词库 packs 确定性名）已写入，
            // 部署时 librime 才会编译对应的 user_<schemaId>.table.bin。
            // 幂等：补丁已就位时 native 侧直接 skip，开销极小。
            ensureT9SchemaPatchesForDeployedSchemas(userDataDir)
            val grammars = grammarFiles()
            try { return nativeDeploy().also { if (it) loadedGrammars = grammars } } finally { sessionReplaced() }
        }
    }

    /**
     * 增量维护部署：librime 根据文件时间戳只编译变更的 schema/dict，
     * 避免配置小幅变化（如 custom.yaml 补丁）触发 60MB 词库全量重编译。
     * 与 [deploy] 一样持 rimeLock 并等待维护完成，保证维护期间其他
     * native 调用不会并发进入引擎。
     */
    fun deployIncremental(): Boolean {
        if (!isInitialized) return false
        mutateLocked {
            ensureT9SchemaPatchesForDeployedSchemas(userDataDir)
            // 先关掉会话再维护：会话开着时 librime 按缓存里的旧方案列表编译，刚打开的方案这一遍编不进去（11-15 首道双拼）。
            nativeReleaseSessionForMaintenance()
            if (!nativeStartMaintenance(false)) {
                FileLogger.w(TAG, "deployIncremental: startMaintenance returned false, falling back to full deploy")
                try { nativeReloadSessionAfterMaintenance() } finally { sessionReplaced() }
                return false
            }
            // A slow native worker still owns build/. Wait before reloading or falling back.
            nativeJoinMaintenance()
            // 维护完成后更新 last_build_time，避免下次启动增量检测误判需重编译
            nativeUpdateLastBuildTime()
            // Existing sessions retain compiled ConfigData through strong references.
            // New files alone do not refresh their translators or candidate caches.
            val grammars = grammarFiles()
            try { return nativeReloadSessionAfterMaintenance().also { if (it) loadedGrammars = grammars } } finally { sessionReplaced() }
        }
    }

    /**
     * 只启停了方案时的快路（[RimeConfigHelper.ensureDeployment] 判定其他部署输入都没变）：不进维护状态，
     * 只重编方案列表和 [added] 这几个新开的方案，不再把每个方案的词典都读一遍（11-23 平板：慢路 19–21 秒）。
     * 和 [deployIncremental] 一样持锁、先关会话后重开；返回 false 时调用方走原来的维护部署。
     */
    fun deploySchemaListChange(added: List<String>): Boolean {
        if (!isInitialized) return false
        mutateLocked {
            ensureT9SchemaPatchesForDeployedSchemas(userDataDir)
            try {
                val grammars = grammarFiles()
                val done = nativeDeploySchemaListChange(added.toTypedArray())
                if (done) { nativeUpdateLastBuildTime(); loadedGrammars = grammars }
                return done
            } finally { sessionReplaced() }
        }
    }

    /** Read only the active translator's codes, keeping pronunciation dictionaries out of shape-code hints. */
    internal fun currentSchemeCodes(schema: String, candidates: List<String>): List<String> {
        if (!isInitialized) return emptyList()
        return locked {
            if (!nativeHasSession() || schema != nativeGetCurrentSchema()) emptyList()
            else candidates.map { nativeLookupText(it, true) }
        }
    }

    fun lookupText(text: String): String {
        if (!isInitialized || text.isEmpty()) return ""
        return tryLocked("") {
            if (!nativeHasSession()) return@tryLocked ""
            nativeLookupText(text, false)
        }
    }

    @Volatile private var traditionalConfig: String? = null
    @Volatile private var simplifiedConfig: String? = null

    // 只用正在用的成品里的表，和引擎的 simplifier 一致。
    private fun openccConfig(name: String): String? = sharedDataDir.takeIf { it.isNotEmpty() }
        ?.let { File(it, "opencc/$name") }?.takeIf { it.isFile }?.path

    /**
     * 简体转台湾正体，给语音这类不经 Rime 候选的文字用：和方案 traditionalization 是同一份 opencc/cyime_s2tw.json，
     * 跟打字出的字一致。不碰 Rime 会话、不拿 rimeLock（部署中也能转）；表还没装好或转换失败时原样返回。
     */
    fun toTraditional(text: String): String {
        if (text.isEmpty()) return text
        val config = traditionalConfig ?: openccConfig("cyime_s2tw.json")?.also { traditionalConfig = it } ?: return text
        return runCatching { nativeOpenccConvert(config, text) }.getOrNull() ?: text
    }

    /**
     * 繁体转简体（opencc/cyime_tw2s.json：仓颉、注音转简体用的 cyime_t2s.json，再加「妳、砲」这些台湾才写的字）：繁体输出时
     * 联想拿上文去查简体联想表、个人学习记成简体、光标前的字给整句模型看。其余同 [toTraditional]。
     */
    fun toSimplified(text: String): String {
        if (text.isEmpty()) return text
        val config = simplifiedConfig ?: (openccConfig("cyime_tw2s.json") ?: openccConfig("cyime_t2s.json"))?.also { simplifiedConfig = it } ?: return text
        return runCatching { nativeOpenccConvert(config, text) }.getOrNull() ?: text
    }

    /**
     * 上次读到的方案列表和当时的会话代号。librime 的 get_schema_list 每次都把列表里每个方案的配置重新读一遍，
     * 而换一次输入框就要问一次（[com.kingzcheung.xime.service.EditorInputPreparation]）：平板 12-04 实测每换一次应用
     * 按键线程忙 150–340 ms，键盘收着也一样。部署、维护、重建会话都会换会话代号，代号没变列表就没变。
     */
    @Volatile private var schemaListCache: Pair<Long, Array<String>>? = null

    fun getAvailableSchemas(): Array<String> {
        // 引擎没 setup 时 librime 读方案列表空指针崩（模拟器 RimeEngineTest 12-14 抓到，整个进程闪退）。
        if (!isInitialized) return emptyArray()
        if (nativeIsMaintaining()) {
            // 维护中列表随时会变：不用也不存，维护完重新读。
            schemaListCache = null
            return nativeGetAvailableSchemas() ?: emptyArray()
        }
        val generation = sessionGeneration.get()
        schemaListCache?.let { (cachedAt, list) -> if (cachedAt == generation) return list.copyOf() }
        val list = nativeGetAvailableSchemas() ?: emptyArray()
        // 空列表是部署还没完，不存；读的时候代号变了（另一条线程刚部署完）也不存。
        if (list.isNotEmpty() && !nativeIsMaintaining() && generation == sessionGeneration.get()) {
            schemaListCache = generation to list.copyOf()
        }
        return list
    }

    /** 读取方案配置字符串项（librime 解析，含 custom.yaml patch 合并后的最终值）。 */
    fun getSchemaString(schemaId: String, key: String): String? {
        if (!isInitialized) return null
        return nativeGetSchemaString(schemaId, key)
    }

    /** 读取方案配置列表项（librime 解析，含 custom.yaml patch 合并后的最终值）。 */
    fun getSchemaList(schemaId: String, key: String): List<String> {
        if (!isInitialized) return emptyList()
        return nativeGetSchemaList(schemaId, key)?.toList() ?: emptyList()
    }

    /** 读取方案自带 translator.packs 中声明的个人词库名。 */
    fun getSchemaPacks(schemaId: String): List<String> =
        getSchemaList(schemaId, "translator/packs")

    /**
     * 当前方案打字时按页读取的文件：主词库、个人词库包、音节表和词组模型。
     * 只列出存在的文件；编译结果只在正在用的成品（共享目录）里找，模型先找用户目录。
     */
    fun prefetchCandidates(schemaId: String): List<String> {
        if (!isInitialized || schemaId.isEmpty()) return emptyList()
        // 只读方案不应撤销按住时的预计算。拿不到锁由调用方重试，文件检查留到锁外。
        val resources = tryLocked<PrefetchResources?>(null, keepSpeculation = true) {
            PrefetchResources(getSchemaDictionary(schemaId), getSchemaString(schemaId, "translator/prism"),
                getSchemaPacks(schemaId), getSchemaString(schemaId, "t9/ngram_model"))
        } ?: return emptyList()
        return resources.paths(userDataDir, sharedDataDir)
    }

    /**
     * 当前方案不用九键词组模型（26 键全拼等）时，把模型已读进本进程的页放掉：九键打过字再换回 26 键，
     * 这些页（平板实测十几 MB，打得多可到上百 MB）一直算在输入法头上。文件页还在系统缓存，再用九键时取回。
     * 引擎正忙就跳过，下次收起再试。在 IO 线程调用。
     */
    @androidx.annotation.WorkerThread
    fun releaseT9ModelIfUnused(schemaId: String) {
        if (!isInitialized || schemaId.isEmpty()) return
        val usesModel = tryLocked(true, keepSpeculation = true) { !getSchemaString(schemaId, "t9/ngram_model").isNullOrEmpty() }
        if (!usesModel) nativeReleaseT9ModelPages()
    }

    /** 引擎上次按哪个词组模型文件建的会话（[t9ModelIdentity]）。 */
    @Volatile private var loadedT9Model: String? = null

    /**
     * rime/ 里现在用的整句模型是哪几个文件：词组模型和停顿重排，各记大小、修改时间和文件号
     * （换成另一档的硬链接时文件号会变）。r5pro 和 r6pro 的词组模型是同一个文件，只看它就发现不了换了重排。
     */
    private fun t9ModelIdentity(): String {
        if (userDataDir.isEmpty()) return ""
        return listOf("t9_ngram.lm", "t9_rerank.onnx").joinToString("|") { fileIdentity(java.io.File(userDataDir, it)) }
    }

    /** 上次开会话时，方案用的语法模型（*.gram，按文件名）各是哪个文件。 */
    @Volatile private var loadedGrammars: Map<String, String> = emptyMap()

    private fun grammarFiles(): Map<String, String> = if (userDataDir.isEmpty()) emptyMap() else
        java.io.File(userDataDir).listFiles { file -> file.name.endsWith(".gram") }.orEmpty().associate { it.name to fileIdentity(it) }

    /** 正在打字：按着的键还没处理完，或者有没上屏的编码。 */
    fun isTyping(): Boolean = isInitialized && locked(keepSpeculation = true) {
        keySpeculation.hasPending || !nativeGetInput().isNullOrEmpty() || !nativeT9GetRemainingDigits().isNullOrEmpty()
    }

    /**
     * 导入、换掉或卸载了语法模型以后调用（#1249）：正在用的方案用到它时重开会话，不然建会话时没有的文件要等输入法重启才用上。
     * 用不到的不重开；以后切到用它的方案时，引擎自己会读现在的文件（OctagramT9.patch 的 GetDb）。在 IO 线程调用。
     */
    @androidx.annotation.WorkerThread
    fun reloadGrammarIfChanged(): Boolean {
        if (!isInitialized) return false
        mutateLocked {
            val now = grammarFiles()
            val before = loadedGrammars
            val changed = (now.keys + before.keys).filter { now[it] != before[it] }
            if (changed.isEmpty()) return false
            val schema = nativeGetCurrentSchema().orEmpty()
            // 装着整句模型的九键用整句模型，不读语法模型。
            val used = if (schema.isEmpty() || !getSchemaString(schema, "t9/ngram_model").isNullOrEmpty() &&
                java.io.File(userDataDir, "t9_ngram.lm").isFile) null else getSchemaString(schema, "grammar/language")
            if (used.isNullOrEmpty() || "$used.gram" !in changed) { loadedGrammars = now; return false }
            nativeReleaseSessionForMaintenance()
            // 重开失败（正好在维护）时不记下，下次再试。
            try { return nativeReloadSessionAfterMaintenance().also { if (it) loadedGrammars = now } } finally { sessionReplaced() }
        }
    }

    private fun fileIdentity(file: java.io.File): String {
        if (!file.isFile) return ""
        val key = runCatching {
            java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java).fileKey()
        }.getOrNull()
        return "${file.length()}:${file.lastModified()}:$key"
    }

    /**
     * 设置里装上、换档或删掉词组模型以后调用（2026-11-27）：文件和会话建立时不一样了，就让引擎忘掉已打开的模型和
     * 解析过的路径，再重开会话，翻译器按现在的文件重新加载，不用重新启动输入法。文件没变什么都不做。
     * 重开会话会丢掉正在打的拼音，所以只在模型文件变了的时候做。在 IO 线程调用。
     */
    @androidx.annotation.WorkerThread
    fun reloadT9ModelIfChanged(): Boolean {
        if (!isInitialized) return false
        mutateLocked {
            val now = t9ModelIdentity()
            if (now == loadedT9Model) return false
            nativeReleaseSessionForMaintenance()
            nativeForgetT9Models()
            try {
                // 重开失败（正好在维护）时不记下，下次再试。
                return nativeReloadSessionAfterMaintenance().also { if (it) loadedT9Model = now }
            } finally { sessionReplaced() }
        }
    }

    /** 抽查文件在内存里的比例（每 [stride] 页查一页），0~1；打不开为 -1。在 IO 线程调用。 */
    @androidx.annotation.WorkerThread
    fun residentFraction(path: String, stride: Int = 64): Float = nativeResidentFraction(path, stride)

    /** 把文件中还不在内存的页交给内核异步读入；返回请求读入的 KB 数，打不开为 -1。在 IO 线程调用。 */
    @androidx.annotation.WorkerThread
    fun prefetchFile(path: String): Long = nativePrefetchFile(path)

    /** 读取方案 translator.dictionary 主词典名。 */
    fun getSchemaDictionary(schemaId: String): String? =
        getSchemaString(schemaId, "translator/dictionary")

    /** 读取方案 engine/translators 翻译器列表。 */
    fun getSchemaTranslators(schemaId: String): List<String> =
        getSchemaList(schemaId, "engine/translators")

    /** 方案是否有 speller.algebra（固定音节表/自动造词规则）。 */
    fun hasSpellerAlgebra(schemaId: String): Boolean =
        getSchemaList(schemaId, "speller/algebra").isNotEmpty()

    /** 读取方案 custom_phrase.user_dict（自定义短语词典名）。 */
    fun getCustomPhraseDictName(schemaId: String): String? =
        getSchemaString(schemaId, "custom_phrase/user_dict")

    // ── user.yaml 用户状态 ──

    /** 读取 user.yaml 用户状态字符串（如 var/previously_selected_schema）。 */
    fun getUserConfigString(key: String): String? {
        if (!isInitialized) return null
        return nativeGetUserConfigString(key)
    }

    /** 读取 user.yaml 用户状态布尔值（如 var/option/ascii_mode）。 */
    fun getUserConfigBool(key: String): Boolean {
        if (!isInitialized) return false
        return nativeGetUserConfigBool(key)
    }

    /** 写 user.yaml 用户状态字符串（和现在不同时当场写盘）。 */
    fun setUserConfigString(key: String, value: String) {
        if (!isInitialized) return
        nativeSetUserConfigString(key, value)
    }

    /** 写 user.yaml 用户状态布尔值（和现在不同时当场写盘）。 */
    fun setUserConfigBool(key: String, value: Boolean) {
        if (!isInitialized) return
        nativeSetUserConfigBool(key, value)
    }

    /** 运行时切换 JNI verbose 日志（仅 Debug 构建生效，Release 为空操作）。 */
    fun setVerboseLogging(enabled: Boolean) {
        locked {
            nativeSetVerboseLogging(enabled)
        }
    }

    fun destroy() {
        if (isInitialized) {
            mutateLocked {
                nativeDestroy()
                sessionReplaced()
                isInitialized = false
            }
        }
    }

    internal fun restoreUserData(restore: () -> Result<Unit>): Result<Unit> =
        withClosedUserData("正在恢复备份…", restore)

    /** Exclude cold initialization as well as key processing while transferring closed LevelDBs. */
    internal fun withClosedUserData(status: String, transfer: () -> Result<Unit>): Result<Unit> =
        locked(keepSpeculation = true) {
            synchronized(initLock) {
                if (keySpeculation.hasPending || isInitialized && (nativeIsMaintaining() ||
                        !nativeGetInput().isNullOrEmpty() || !nativeT9GetRemainingDigits().isNullOrEmpty())) {
                    return@locked Result.failure(IllegalStateException("请先结束当前输入，等待词库准备完成后再操作"))
                }
                val restart = isInitialized
                if (restart) {
                    notifyDeploymentStatus(true, status)
                    nativeDestroy()
                    sessionReplaced()
                    isInitialized = false
                    candidateRevision.incrementAndGet()
                }
                try { transfer() }
                finally {
                    if (restart) initialize(userDataDir, sharedDataDir)
                }
            }
        }

    // ═══════════════════════════════════════════════════════════
    // T9 Processor 公共 API
    // ═══════════════════════════════════════════════════════════

    /**
     * 右选候选：根据候选拼音注释、候选文本与文本长度执行右侧选词（消费计算）。
     * 委托给 T9RightCommitHandler 三层消费算法，判断 full/partial commit。
     * 调频不在此进行——由 Kotlin 在 full commit 上屏后经 [t9Memorize] 单独调用。
     * @param pinyin 候选词的拼音注释（如 "li hua"）
     * @param text 候选词文本（如 "丽华"）；用于 (comment, text) 双条件精确定位，
     *   避免同注释歧义（如 几股/击鼓 均 "ji gu"）时捕获他词的调频码
     * @param textLength 候选词字数（如 "丽华" 为 2）
     */
    fun t9SelectCandidate(pinyin: String, text: String?, textLength: Int): Boolean {
        if (!isInitialized) return false
        return tryMutating(false) {
            if (!nativeHasSession() && !createSession()) return@tryMutating false
            nativeT9SelectCandidate(pinyin, text?.let(::learnedText), textLength)
        }
    }

    /** 用户词典写入/回滚公共实现：memorize=true → commits=+1；false → commits=-1。 */
    private fun t9DictOp(text: String, pinyin: String, memorize: Boolean): Boolean {
        if (!isInitialized || text.isEmpty() || pinyin.isEmpty()) return false
        return tryMutating(false) {
            if (!nativeHasSession() && !createSession()) return@tryMutating false
            val learned = learnedText(text)
            if (memorize) nativeT9Memorize(learned, pinyin) else nativeT9Forget(learned, pinyin)
        }
    }

    /**
     * 用户词典调频写入：在 full commit（含 partial 拼接）上屏后调用，
     * text 为上屏完整文本，pinyin 为空格分隔的拼音音节串（如 "ji hu a"）。
     * C++ 构造 RIME 原生 DictEntry 写入（key 由 RIME 生成）。
     */
    fun t9Memorize(text: String, pinyin: String): Boolean = t9DictOp(text, pinyin, true)

    /** Learn exactly the selected native syllable codes; never infer them from display comments. */
    fun t9MemorizeSelection(text: String): Boolean {
        // 九键由编辑器确认后才写词库，不经过普通上屏回调。先作废上一次，
        // 以免锁忙或写入失败后误撤销同名旧词。
        rejectedCommit.clear()
        return tryMutating(false) {
            // 繁体输出时按简体写进词库（#698）；记下的上屏仍是显示的字，退格时才对得上输入框。
            nativeT9Memorize(learnedText(text), "").also { if (it) noteCommit(text) }
        }
    }

    /**
     * 开着「繁体输出」时为 true（#698）。方案词库是简体，繁体是 traditionalization 在显示时转的；
     * 九键选词、学词若拿显示的繁体去对 Rime 的简体词条，对不上就会把繁体原样记进用户词库，切回简体后「這裡」照样冒出来。
     * 先转回简体再交给九键：对得上词条（连读音一起记），简繁共用一条学习记录，繁体时照样经 traditionalization 显示成繁体。
     */
    @Volatile var learnAsSimplified: Boolean = false

    /** 光标前的字、刚上屏的字按简体交给引擎：同 [learnAsSimplified]，另加注音（词库、整句模型也是简体的，只是学词不走这里）。 */
    @Volatile var readAsSimplified: Boolean = false

    /** 光标前的字给模型看的写法（见 [readAsSimplified]）。 */
    internal fun readText(text: String): String = resolveLearnedText(text, readAsSimplified, ::toSimplified)

    /** 写进、减去用户词库的字：繁体输出时转回简体（见 [learnAsSimplified]），其他时候原样。 */
    internal fun learnedText(text: String): String = resolveLearnedText(text, learnAsSimplified, ::toSimplified)

    /** 用户词典调频回滚（undo 联动）：撤销 right commit 段时调用，commits=-1。 */
    fun t9Forget(text: String, pinyin: String): Boolean = t9DictOp(text, pinyin, false)

    // Native 方法声明
    private external fun nativeInitialize(userDataDir: String, sharedDataDir: String)
    /** 方案 Lua 看到的平台版本（万象输入统计「平台：CyIME 1.16.0」），在 [nativeInitialize] 之前设。 */
    private external fun nativeSetDistributionVersion(version: String)
    private external fun nativeInstallSignalHandler(userDataDir: String)
    private external fun nativeSetVerboseLogging(enabled: Boolean)
    private external fun nativeCreateSession(): Boolean
    private external fun nativeHasSession(): Boolean
    private external fun nativeIsMaintaining(): Boolean
    private external fun nativePrefetchFile(path: String): Long
    private external fun nativeResidentFraction(path: String, stride: Int): Float
    private external fun nativeReleaseT9ModelPages()
    private external fun nativeForgetT9Models()
    private external fun nativeGetCurrentSchema(): String?
    private external fun nativeProcessKey(keycode: Int, mask: Int): Boolean
    private external fun nativeProcessKeyAndGetResult(keycode: Int, mask: Int): RimeProcessResult
    private external fun nativeGetProcessResult(processed: Boolean): RimeProcessResult
    private external fun nativeGetCandidates(): Array<String>?
    private external fun nativeGetCandidatesWithComments(): Array<Array<String>>?
    private external fun nativeGetAllCandidates(maxCount: Int): Array<Array<String>>?
    private external fun nativeGetInput(): String?
    private external fun nativeGetComposition(): RimeComposition
    private external fun nativeSelectCandidate(index: Int): Boolean
    private external fun nativeSelectCandidateByGlobalIndex(index: Int): Boolean
    private external fun nativeDeleteCandidateOnCurrentPage(index: Int): Boolean
    private external fun nativeDeleteCandidateByGlobalIndex(index: Int): Boolean
    private external fun nativeForgetCandidate(index: Int, global: Boolean): Int
    private external fun nativeRefreshComposition(): Boolean
    private external fun nativeCandidatePinState(text: String): Int
    private external fun nativeSetCandidatePinned(text: String, pinned: Boolean): Boolean
    private external fun nativeCandidatePinInfo(text: String): IntArray?
    private external fun nativeSetCandidatePinnedAt(text: String, place: Int): Boolean
    private external fun nativePinCode(code: String, text: String, place: Int): Boolean
    private external fun nativeUnpinCode(code: String, text: String): Boolean
    private external fun nativeListPins(): Array<String>
    private external fun nativeRestoreSuppressedCandidate(text: String): Boolean
    private external fun nativeGetSuppressedCandidates(): Array<String>
    private external fun nativeGetHiddenCandidates(): Array<String>
    private external fun nativeRestoreHiddenCandidate(text: String): Boolean
    private external fun nativeT9ScoringStatus(): String
    private external fun nativePageDown(): Boolean
    private external fun nativePageUp(): Boolean
    private external fun nativeHasNextPage(): Boolean
    private external fun nativeHasPrevPage(): Boolean
    private external fun nativeCommit(): String?
    private external fun nativeClearComposition()
    private external fun nativeSetInput(input: String): Boolean
    private external fun nativeToggleAsciiMode(): Boolean
    private external fun nativeIsAsciiMode(): Boolean
    private external fun nativeSetOption(option: String, value: Boolean)
    private external fun nativeSetNeighborMap(encoded: String)
    private external fun nativeSetTouchCosts(encoded: String)
    private external fun nativeSetT9LeftContext(text: String?)
    private external fun nativeSetTextAfter(text: String?)
    private external fun nativeSetTextRemoved(text: String?)
    private external fun nativeGetOption(option: String): Boolean
    private external fun nativeSwitchSchema(schemaId: String): Boolean
    private external fun nativeEnsureT9SchemaPatches(schemaId: String): Boolean

    /**
     * 部署后主动触发：遍历已部署 schema 目录，对每个方案调用 nativeEnsureT9SchemaPatches。
     * native 内部 Phase 1 会判定并跳过非 T9 方案（幂等无害）；
     * 未启用方案仅写 custom.yaml 无副作用（后续切换到它时即生效）。
     *
     * 注意：此处【不】触发部署。历史上曾根据 native 返回值（词库未编译）在此调用
     * nativeDeploy，导致 initialize 的 initLock 内同步执行大部署，与引擎初始化/
     * 首次部署时序冲突引发 SIGSEGV（新装引导页场景）。词库编译统一由
     * 引导页/设置页的部署流程（build 缺失或用户显式部署）负责。
     */
    private fun ensureT9SchemaPatchesForDeployedSchemas(userDataDir: String) {
        val schemas = File(userDataDir).listFiles { f ->
            f.isFile && f.name.endsWith(".schema.yaml")
        }?.map { it.name.removeSuffix(".schema.yaml") } ?: return
        for (schemaId in schemas) {
            try {
                nativeEnsureT9SchemaPatches(schemaId)
            } catch (_: Throwable) {
                // 单个方案补丁失败不阻断引擎初始化
            }
        }
    }
    private external fun nativeReleaseSessionForMaintenance()
    private external fun nativeStartMaintenance(full: Boolean): Boolean
    private external fun nativeJoinMaintenance()
    private external fun nativeDeploy(): Boolean
    private external fun nativeDeploySchema(schemaId: String): Boolean
    private external fun nativeDeploySchemaListChange(added: Array<String>): Boolean
    private external fun nativeLookupText(text: String, primaryOnly: Boolean): String
    private external fun nativeOpenccConvert(configPath: String, text: String): String
    private external fun nativeGetAvailableSchemas(): Array<String>?
    private external fun nativeGetSchemaList(schemaId: String, key: String): Array<String>?
    private external fun nativeGetSchemaString(schemaId: String, key: String): String?
    private external fun nativeGetUserConfigString(key: String): String?
    private external fun nativeGetUserConfigBool(key: String): Boolean
    private external fun nativeSetUserConfigString(key: String, value: String): Boolean
    private external fun nativeSetUserConfigBool(key: String, value: Boolean): Boolean
    private external fun nativeIsModuleRegistered(moduleName: String): Boolean
    private external fun nativeUpdateLastBuildTime()
    private external fun nativeSetPageSize(schemaId: String, pageSize: Int)
    private external fun nativeDestroy()
    private external fun nativeT9ManualSeparators(): IntArray?
    private external fun nativeT9SelectCandidate(pinyin: String, text: String?, textLength: Int): Boolean
    private external fun nativeT9LeavesDigits(text: String): Boolean
    private external fun nativeT9Memorize(text: String, pinyin: String): Boolean
    private external fun nativeSetIncognito(on: Boolean)
    private external fun nativeNoteTypedText(text: String)
    private external fun nativeNoteOtherField(forget: Boolean)
    private external fun nativeT9Forget(text: String, pinyin: String): Boolean
    private external fun nativeUnlearn(rows: String): Int
    private external fun nativeLearn(rows: String): Int
    private external fun nativeLearnContext(rows: String): Int
    private external fun nativeExportUserDict(file: String): Boolean
    private external fun nativeExportUserDictForUndo(file: String): Boolean
    private external fun nativeRestoreUserDict(file: String): Int
    private external fun nativeT9SelectPinyinDirect(pinyin: String, digitLength: Int): Boolean
    private external fun nativeT9FixLetter(letter: String): Boolean
    private external fun nativeT9GetLeftPanelState(): String?
    private external fun nativeT9ClearComposition(mode: Int)
    private external fun nativeT9FlushRimeInput()
    private external fun nativeT9GetAndConsumeUndoneRightCommitCount(): Int
    private external fun nativeT9GetRemainingDigits(): String?
    private external fun nativeT9GetFirstSyllableOptions(digits: String, maxResults: Int): String?

    /**
     * 直接选择拼音：传入拼音和对应数字长度，t9_processor 替换 buffer。
     */
    fun t9SelectPinyinDirect(pinyin: String, digitLength: Int): Boolean {
        if (!isInitialized) return false
        return tryMutating(false) {
            if (!nativeHasSession() && !createSession()) return@tryMutating false
            nativeT9SelectPinyinDirect(pinyin, digitLength)
        }
    }

    /**
     * 获取 partial commit 后 t9_processor 中剩余的数字串。
     */
    fun t9GetRemainingDigits(): String {
        if (!isInitialized) return ""
        return tryLocked("") {
            nativeT9GetRemainingDigits() ?: ""
        }
    }

    /**
     * 获取左侧面板状态字符串（格式：STATE;PINYIN;DIGIT_LEN;SEL_DIGITS;PANEL_DIGITS;LEFT_LOCKED）。
     * 用于 Kotlin 侧同步 C++ 的选中拼音和面板数字。
     */
    fun t9GetLeftPanelState(): String {
        if (!isInitialized) return "IDLE;;;;;0"
        return tryLocked("IDLE;;;;;0") {
            nativeT9GetLeftPanelState() ?: "IDLE;;;;;0"
        }
    }

    /**
     * 获取并消费 P1 撤销 RightCommit 的计数。
     * 每次 P1 撤销自增 1，每次查询后自减，避免重复消费。
     */
    fun t9GetAndConsumeUndoneRightCommitCount(): Int {
        if (!isInitialized) return 0
        return tryLocked(0) {
            nativeT9GetAndConsumeUndoneRightCommitCount()
        }
    }

    /**
     * 获取首音节候选列表（P3 方案 A：替代 Kotlin T9PinyinMap.firstSyllableOptions）。
     * 返回格式 "pinyin|digitLength" 逗号分隔，如 "ji|2,li|2,j|1,k|1,l|1"。
     */
    fun t9GetFirstSyllableOptions(digits: String, maxResults: Int = 20): List<Pair<String, Int>> {
        if (!isInitialized || digits.isEmpty()) return emptyList()
        return tryLocked(emptyList()) {
            val raw = nativeT9GetFirstSyllableOptions(digits, maxResults) ?: return@tryLocked emptyList()
            if (raw.isEmpty()) return@tryLocked emptyList()
            raw.split(",").mapNotNull { entry ->
                val parts = entry.split("|")
                if (parts.size == 2) {
                    Pair(parts[0], parts[1].toIntOrNull() ?: 1)
                } else null
            }
        }
    }

    /**
     * 清空 T9Processor 全部状态（buffer + undo + state machine）+ RIME composition。
     * @param mode 0=仅清 composition（保留 local state），1=全清（clearAll 场景）
     */
    /** T9 FIFO 内提交字面数字后的全清，不允许锁竞争时丢弃清空。 */
    internal fun clearQueuedT9Composition() = mutateLocked {
        if (isInitialized && nativeHasSession()) nativeT9ClearComposition(1)
    }

    fun t9ClearComposition(mode: Int) {
        if (!isInitialized) return
        tryMutating(Unit) {
            nativeT9ClearComposition(mode)
        }
    }

    /** 排在前面的退格已生效，左栏快照可能仍未刷新。只在确知没有组合时允许字面输入。 */
    @androidx.annotation.WorkerThread
    internal fun queuedT9IsIdle(): Boolean = locked {
        isInitialized && nativeHasSession() && !nativeIsMaintaining() &&
            nativeGetInput().isNullOrEmpty() && nativeT9GetRemainingDigits().isNullOrEmpty()
    }

    // 仅缓存按下分词前的单个首字母；分词没生效或已撤销时不参与显示。
    private var t9InitialBeforeSplit: Char? = null

    /** A queued T9 key must wait for readers and flush as one transaction, never drop a key on tryLock. */
    @androidx.annotation.WorkerThread
    internal fun processQueuedT9Key(keycode: Int): Boolean = locked {
        if ((keycode == '1'.code || keycode == '\''.code) && isInitialized && nativeHasSession()) {
            val snapshot = nativePinyinEditSnapshot()
            if (snapshot.firstOrNull()?.singleOrNull()?.let { it in '2'..'9' } == true) {
                t9InitialBeforeSplit = snapshot.getOrNull(4)?.singleOrNull()
            }
        }
        val processed = processKey(keycode, 0)
        if (isInitialized && nativeHasSession()) nativeT9FlushRimeInput()
        processed
    }

    /** Text committed before the current T9 composition plus its partial choices, and what follows the cursor ([CursorText]); null = unknown. */
    private var t9LeftContext: String? = null

    /**
     * 光标前的字交给引擎：整句模型、词组模型、选词记录都是简体的，繁体输出时先转回简体（[readAsSimplified]）。
     * 以前原样交过去，「這個景點」这些和简体写法不同的字模型都不认得，开着繁体输出的人前文的好处少了两到四成（2026-12-25）。
     */
    private fun setLeftContext(text: String?) {
        t9LeftContext = text
        nativeSetT9LeftContext(text?.let { readText(CursorText.before(it).substringAfterLast('\u0000')) })
        nativeSetTextAfter(text?.let(CursorText::after)?.let(::readText))
        nativeSetTextRemoved(text?.let(CursorText::removed)?.let(::readText))
    }

    internal data class T9KeyResult(
        val state: RimeProcessResult,
        val composingBefore: Boolean,
        val undoneSegments: Int,
    )

    @androidx.annotation.WorkerThread
    internal fun processQueuedT9KeyAndGetResult(keycode: Int, leftContext: String? = null, touch: String? = null): T9KeyResult? = locked(keepSpeculation = true) {
        // 九键按下先算（12-08）：同一个数字、中间没人碰过引擎、开始新组合时上文没变，直接交出按下时算好的结果。
        if (!t9Speculation.hasPending) KeySpeculationMeter.noteNotPending(t9Speculation, keycode)
        if (t9Speculation.hasPending && keycode in '2'.code..'9'.code) {
            val first = t9Speculation.pendingBefore.isNullOrEmpty()
            val touchTag = touchTag(applyTouch(t9Speculation.pendingBefore.orEmpty(), keycode, touch))
            val ready = if (nativeHasSession()) t9Speculation.take(keycode, 0,
                    (if (first) firstKeyTag(T9_SPECULATION_TAG, leftContext) else T9_SPECULATION_TAG) + touchTag)
                else null.also { t9Speculation.drop() }
            KeySpeculationMeter.outcome.set(if (ready != null) "hit" else "miss")
            if (ready != null) {
                candidateRevision.incrementAndGet()
                return@locked T9KeyResult(withDisplayPreedit(ready), composingBefore = false, undoneSegments = 0)
            }
        }
        settleSpeculation()
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked null
        // Only backspace needs the pre-key composition to decide whether the host may delete.
        val before = keycode == 0xff08 &&
            (!nativeGetInput().isNullOrEmpty() || !nativeT9GetRemainingDigits().isNullOrEmpty())
        if (keycode != 0xff08 && nativeGetInput().isNullOrEmpty() && nativeT9GetRemainingDigits().isNullOrEmpty()) {
            // A new composition: committed text before it is the phrase model's history.
            setLeftContext(leftContext)
        }
        if (keycode in '2'.code..'9'.code) applyTouch(nativeGetInput().orEmpty(), keycode, touch)
        val railed = if (keycode == 0xff08) nativeGetInput().orEmpty().takeIf { it.firstOrNull() in 'a'..'z' } else null
        val processed = processQueuedT9Key(keycode)
        // 退格撤回了左栏点的读音：字母换回数字，落点也还给它们。
        if (railed != null && !railed.startsWith(nativeGetInput().orEmpty())) moveTouchWithRail(railed)
        val undone = if (keycode == 0xff08) nativeT9GetAndConsumeUndoneRightCommitCount() else 0
        if (undone > 0 && t9LeftContext != null) {
            // An undone partial commit is no longer history; fall back to an unknown context.
            setLeftContext(null)
        }
        T9KeyResult(withDisplayPreedit(nativeGetProcessResult(processed)), before, undone)
    }

    /** 拂动固定字母：并入当前数字串；数字串为空时返回 null，由上层按普通字母输入处理。 */
    @androidx.annotation.WorkerThread
    internal fun fixQueuedT9Letter(letter: String): RimeProcessResult? = mutateLocked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@mutateLocked null
        if (!nativeT9FixLetter(letter)) return@mutateLocked null
        nativeT9FlushRimeInput()
        withDisplayPreedit(nativeGetProcessResult(true))
    }

    @androidx.annotation.WorkerThread
    internal fun selectQueuedT9Pinyin(pinyin: String, digitLength: Int): RimeProcessResult? = mutateLocked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@mutateLocked null
        val before = nativeGetInput().orEmpty()
        val processed = nativeT9SelectPinyinDirect(pinyin, digitLength)
        nativeT9FlushRimeInput()
        moveTouchWithRail(before)
        withDisplayPreedit(nativeGetProcessResult(processed))
    }

    @androidx.annotation.WorkerThread
    internal fun selectQueuedT9Candidate(pinyin: String, text: String?, length: Int, revision: Long): Pair<Boolean, RimeProcessResult>? = locked {
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked null
        candidateRevision.incrementAndGet()
        // A partial choice becomes history for the remaining digits (ignored after a full commit).
        if (text != null) t9LeftContext?.let { setLeftContext(CursorText.append(it, text)) }
        val before = nativeGetInput().orEmpty()
        val caretKeys = nativePinyinEditSnapshot().getOrNull(1)?.toIntOrNull()
            ?.takeIf { it < before.length }?.let { codeKeysBefore(before, it) }
        // 繁体输出时按简体对 Rime 的词条（见 learnAsSimplified），抓到的码和上屏后学词用的字对得上。
        val full = nativeT9SelectCandidate(pinyin, text?.let(::learnedText), length)
        // A caret inside the code still bounds what is left of it, as in full pinyin.
        val remaining = nativeT9GetRemainingDigits().orEmpty()
        val consumed = codeKeysBefore(before, before.length) - codeKeysBefore(remaining, remaining.length)
        t9CaretKeysAfterChoice = if (full || caretKeys == null) -1 else caretKeys - consumed
        // The keys left keep the reading the user saw, not a fresh decode of them alone.
        t9ReadingAfterChoice = t9CaretReading?.takeIf { t9CaretKeysAfterChoice > 0 && it.first == before }
            ?.let { dropReadingKeys(it.second, consumed) }.orEmpty()
        nativeT9FlushRimeInput()
        full to withDisplayPreedit(nativeGetProcessResult(true))
    }

    /** 没有注释的候选 [text]（表情、符号）只对应编码前一段，点了它后面还有数字没选。 */
    @androidx.annotation.WorkerThread
    internal fun t9LeavesDigits(text: String, revision: Long): Boolean = locked {
        isCandidateRevisionCurrent(revision) && isInitialized && nativeHasSession() && !nativeIsMaintaining() &&
            nativeT9LeavesDigits(learnedText(text))
    }

    /** Validate identity and consume this selection's commit while holding the same lock. */
    @androidx.annotation.WorkerThread
    internal fun selectCandidateAtRevision(index: Int, revision: Long, global: Boolean = false): RimeProcessResult? = locked {
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked null
        val selected = if (global) nativeSelectCandidateByGlobalIndex(index) else nativeSelectCandidate(index)
        // Context::Select rejects a missing candidate before changing the composition.
        if (!selected) return@locked null
        candidateRevision.incrementAndGet()
        val caret = reselectCaret.also { reselectCaret = -1 }
        if (caret > 0) resumeCaretAfterPartialReselect(caret, reselectInput)
        withDisplayPreedit(nativeGetProcessResult(true))
    }

    @androidx.annotation.WorkerThread
    internal fun deleteCandidateAtRevision(index: Int, revision: Long, global: Boolean = false): Boolean = locked {
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        if (global) nativeDeleteCandidateByGlobalIndex(index) else nativeDeleteCandidateOnCurrentPage(index)
    }

    /** Developer tool: the current schema's user dictionary as a Rime text snapshot (.userdb.txt). */
    @androidx.annotation.WorkerThread
    fun exportUserDict(file: String): Boolean = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        nativeExportUserDict(file)
    }

    /** Developer tool: puts the user dictionary back to an [exportUserDict] snapshot; entries changed, -1 on failure. */
    @androidx.annotation.WorkerThread
    fun restoreUserDict(file: String): Int = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked -1
        nativeRestoreUserDict(file)
    }

    /**
     * Takes back learned commits (rows "text<TAB>commits") from the current schema's user dictionary: the developer
     * tool, and「删掉刚上屏的词不学习」 (one commit of the word just deleted).
     */
    @androidx.annotation.WorkerThread
    fun unlearn(rows: String): Int = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked -1
        candidateRevision.incrementAndGet()
        nativeUnlearn(rows)
    }

    /** Developer tool: teaches words the user wrote elsewhere (rows "text<TAB>pin yin<TAB>commits") to the current schema's user dictionary. */
    @androidx.annotation.WorkerThread
    fun learn(rows: String): Int = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked -1
        candidateRevision.incrementAndGet()
        nativeLearn(rows)
    }

    /**
     * 联想记下的「上一个词 → 下一个词」数进打字按「前面的字」记的学习里（rows "前面的字<TAB>词<TAB>次数"，次数多的
     * 在前），见 [com.kingzcheung.xime.association.TypedPhrasePlaces]。返回数了几行；-1 是现在数不了（没有会话、
     * 当前方案不按前面的字记、词库在维护）。
     */
    @androidx.annotation.WorkerThread
    fun learnContext(rows: String): Int = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked -1
        candidateRevision.incrementAndGet()
        nativeLearnContext(rows)
    }

    /**
     * 原文、序号和版本在同一把锁下核对。核对失败时也不能改英文记忆文件。
     * 0 失败或已过期，1 已忘掉仍有候选，2 没有学习记录，3 已忘掉未再看到，4 英文词后移。
     */
    @androidx.annotation.WorkerThread
    internal fun forgetCandidateAtRevision(
        index: Int, revision: Long, expectedText: String, global: Boolean = false,
        forgetTypedEnglish: Boolean = false, demoteDictionaryEnglish: Boolean = false,
    ): Int = locked {
        if (index < 0 || expectedText.isEmpty() || !isCandidateRevisionCurrent(revision) ||
            !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked 0
        val actual = if (global) nativeGetCandidateBatch(index, 1).firstOrNull()?.firstOrNull()
            else nativeGetCandidates()?.getOrNull(index)
        if (actual != expectedText) return@locked 0
        forgetValidated(index, expectedText, global, forgetTypedEnglish, demoteDictionaryEnglish)
    }

    /** 忘掉或降权直接英文输入补全的个人记录（3=已忘掉个人记录，4=词库词后移，2=无个人记录）。 */
    @androidx.annotation.WorkerThread
    internal fun forgetEnglishCompletion(expectedText: String, demoteDictionary: Boolean = true): Int = locked {
        if (expectedText.isEmpty() || userDataDir.isEmpty()) return@locked 0
        val dir = File(userDataDir)
        if (EnglishWordMemory.forget(dir, expectedText)) return@locked 3
        if (demoteDictionary && EnglishWordMemory.demote(dir, expectedText)) return@locked 4
        2
    }

    private data class DemoteTarget(val code: String, val isSentence: Boolean, val inTopSlots: Boolean)

    /** 已在锁里核对过原文和版本：真正忘掉。 */
    private fun forgetValidated(index: Int, expectedText: String, global: Boolean,
        forgetTypedEnglish: Boolean, demoteDictionaryEnglish: Boolean): Int {
        // 动手前记下该候选对应的编码、是否整句（含 CyLM 1-component 整句与 Rime 现拼整句）以及是否在前排：
        // 忘掉学习后若仍在眼皮底下（未学过的词库词、高权重基础词、CyLM 错整句），记入降权表立刻挪到后排（不删词库，手选一次恢复）。
        val demoteTarget = demotableCandidate(index, global, expectedText)
        candidateRevision.incrementAndGet()
        // 回车记过的英文词由 Lua 从文件给出。忘掉后如果词库也有，照原规则一次就把它排到后面。
        val typed = forgetTypedEnglish && EnglishWordMemory.forget(File(userDataDir), expectedText)
        val result = if (typed) {
            nativeRefreshComposition()
            if (nativeGetCandidates()?.contains(expectedText) == true) 1 else 3
        } else nativeForgetCandidate(index, global)
        if ((result == 2 || typed && result == 1) && demoteDictionaryEnglish &&
            EnglishWordMemory.demote(File(userDataDir), expectedText)) {
            nativeRefreshComposition()
            return 4
        }
        val stillInTop = result == 1 &&
            nativeGetCandidateBatch(0, DEMOTE_TOP_SLOTS).any { it.firstOrNull() == expectedText }
        if (demoteTarget != null &&
            ((result == 2 && (demoteTarget.isSentence || demoteTarget.inTopSlots)) || stillInTop) &&
            SentenceBlockList.block(File(userDataDir), demoteTarget.code, expectedText)) {
            nativeRefreshComposition()
            return if (demoteTarget.isSentence) FORGET_SENTENCE_BLOCKED else FORGET_DEMOTED
        }
        return result
    }

    /** 读取待忘记候选的编码、整句标记及是否处于前 [DEMOTE_TOP_SLOTS] 位；须在锁内调用。 */
    private fun demotableCandidate(index: Int, global: Boolean, text: String): DemoteTarget? {
        if (userDataDir.isEmpty() || nativeIsAsciiMode()) return null
        val scanLimit = maxOf(SENTENCE_ROW_SEARCH, if (global) minOf(index + 1, 60) else 20)
        val rows = nativeInspectCandidates(scanLimit)
        val matchedIndex = if (global && index in rows.indices && rows[index].getOrNull(0) == text) index
            else rows.indexOfFirst { it.getOrNull(0) == text }
        val row = rows.getOrNull(matchedIndex)
        val code = (row?.let(::candidateRowCode) ?: nativeGetInput().orEmpty())
            .let(SentenceBlockList::normalizeCode).takeIf { it.isNotEmpty() } ?: return null
        val isSentence = row != null &&
            (row.getOrNull(2) == "sentence" || splitSentenceWords(text, row.getOrNull(9).orEmpty()) != null)
        val inTopSlots = if (matchedIndex >= 0) matchedIndex < DEMOTE_TOP_SLOTS else (!global && index < DEMOTE_TOP_SLOTS)
        return DemoteTarget(code, isSentence, inTopSlots)
    }

    /**
     * 长按删除候选之前留的底，撤销时照它放回（12-07，他的目的：删错了能马上找回来）。
     * 用户词库整份快照（[exportUserDict] 同一格式）、两份英文记忆文件原样、固定过的位置；
     * 只在同一方案、同一串编码下能用（撤销只到下一次按键之前）。九键长句模型自己学的那一层不在里面。
     */
    internal class ForgetSnapshot(
        val text: String, val schemaId: String, val input: String,
        val userDict: File, val englishFiles: Map<String, ByteArray?>, val pinnedPlace: Int?,
    )

    /** [forgetCandidateUndoable] 的结果：[undo] 为 null 时不能撤销（快照没留成，或什么都没改）。 */
    internal class ForgetOutcome(val result: Int, val undo: ForgetSnapshot?)

    /**
     * 同 [forgetCandidateAtRevision]，核对通过后、动手之前先把会改到的东西存进 [snapshotFile]。
     * 快照存不下来时照样忘掉（和以前一样），只是不能撤销。
     */
    @androidx.annotation.WorkerThread
    internal fun forgetCandidateUndoable(
        index: Int, revision: Long, expectedText: String, global: Boolean,
        forgetTypedEnglish: Boolean, demoteDictionaryEnglish: Boolean, snapshotFile: File,
    ): ForgetOutcome = locked {
        if (index < 0 || expectedText.isEmpty() || !isCandidateRevisionCurrent(revision) ||
            !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked ForgetOutcome(0, null)
        val actual = if (global) nativeGetCandidateBatch(index, 1).firstOrNull()?.firstOrNull()
            else nativeGetCandidates()?.getOrNull(index)
        if (actual != expectedText) return@locked ForgetOutcome(0, null)
        val snapshot = runCatching {
            snapshotFile.parentFile?.mkdirs()
            snapshotFile.delete()
            if (!nativeExportUserDictForUndo(snapshotFile.path)) return@runCatching null
            val dir = File(userDataDir)
            val english = listOf(EnglishWordMemory.FILE_NAME, EnglishWordMemory.DEMOTED_FILE_NAME,
                SentenceBlockList.FILE_NAME).associateWith { name ->
                File(dir, name).takeIf { it.isFile }?.readBytes()
            }
            val pin = nativeCandidatePinInfo(expectedText)?.takeIf { it.getOrNull(0) == 1 }?.getOrElse(1) { 0 }
            ForgetSnapshot(expectedText, nativeGetCurrentSchema().orEmpty(), nativeGetInput().orEmpty(),
                snapshotFile, english, pin)
        }.getOrNull()
        val result = forgetValidated(index, expectedText, global, forgetTypedEnglish, demoteDictionaryEnglish)
        ForgetOutcome(result, snapshot.takeIf { result in UNDOABLE_FORGET_RESULTS })
    }

    /**
     * 撤销刚才的删除：用户词库回到快照、英文记忆文件放回、固定的放回原位，再重出候选。
     * 方案或编码已经变了不做（返回 false）。
     */
    @androidx.annotation.WorkerThread
    internal fun undoForget(snapshot: ForgetSnapshot): Boolean = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        if (nativeGetCurrentSchema().orEmpty() != snapshot.schemaId || nativeGetInput().orEmpty() != snapshot.input) return@locked false
        candidateRevision.incrementAndGet()
        if (nativeRestoreUserDict(snapshot.userDict.path) < 0) return@locked false
        val dir = File(userDataDir)
        snapshot.englishFiles.forEach { (name, bytes) ->
            val file = File(dir, name)
            runCatching { if (bytes == null) file.delete() else file.writeBytes(bytes) }
        }
        snapshot.pinnedPlace?.let { nativeSetCandidatePinnedAt(snapshot.text, it) }
        nativeRefreshComposition()
        true
    }

    /**
     * 同一个输入重新出候选：候选来源的文件改了（长按删掉的英文词记进 cyime_en_demoted.txt、忘掉回车记住的英文词）。
     * 以前用 setInput(getInput())，同一串编码引擎不重翻，候选栏要再按一个键才变（11-26 平板：忘记 appoint）。
     */
    internal fun refreshComposition(): Boolean = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativeRefreshComposition()
    }

    /**
     * 长按卡片用：[text] 在当前编码下是否已固定；null＝不能固定（没在组词，或引擎正忙）。
     * 主线程调用，拿不到锁不等待。
     */
    internal fun candidatePinState(text: String): Boolean? = tryLocked(null) {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@tryLocked null
        when (nativeCandidatePinState(text)) { 1 -> true; 0 -> false; else -> null }
    }

    /** 长按卡片的固定信息：已固定时 [pinnedPlace] 是固定的位置（0 排第一）；[menuPlace] 是现在排第几（0 没找到）。 */
    internal class PinInfo(val pinned: Boolean, val pinnedPlace: Int, val menuPlace: Int)

    /** 同 [candidatePinState]，再带上位置；null＝不能固定。主线程调用，拿不到锁不等待。 */
    internal fun candidatePinInfo(text: String): PinInfo? = tryLocked(null) {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@tryLocked null
        val info = nativeCandidatePinInfo(text) ?: return@tryLocked null
        when (info.getOrNull(0)) {
            1 -> PinInfo(true, info.getOrElse(1) { 0 }, info.getOrElse(2) { 0 })
            0 -> PinInfo(false, 0, info.getOrElse(2) { 0 })
            else -> null
        }
    }

    /**
     * 长按首选时拆出的词：首选是引擎组出来的整句（两个词以上）才有，否则 null。
     * 候选栏的首选不一定是引擎第 0 个（11-17 平板：14 键长句显示在第一，引擎里排第 2，卡片写「固定当前位置(2)」，
     * 拆词因此整个不出），所以在引擎前几个候选里按文字找这句。主线程调用，拿不到锁不等待。
     */
    internal fun firstSentenceWords(shown: String): List<String>? = tryLocked(null) {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode()) return@tryLocked null
        val row = nativeInspectCandidates(SENTENCE_ROW_SEARCH).firstOrNull { it.getOrNull(0) == shown } ?: return@tryLocked null
        splitSentenceWords(shown, row.getOrNull(9).orEmpty()) ?: strokeRowChars(shown, row)
    }

    private fun isStrokeSchema(): Boolean = com.kingzcheung.xime.settings.InputProfiles
        .describe(nativeGetCurrentSchema().orEmpty()).scheme == com.kingzcheung.xime.settings.InputScheme.STROKE

    /** 候选盖住的那段编码（候选行的起止位置）；对不上时为 null。须在锁内调用。 */
    private fun candidateRowCode(row: Array<String>): String? {
        val input = nativeGetInput().orEmpty()
        val start = row.getOrNull(5)?.toIntOrNull() ?: return null
        val end = row.getOrNull(6)?.toIntOrNull() ?: return null
        return if (start in 0..end && end <= input.length) input.substring(start, end) else null
    }

    /** 笔画方案：分词打出的词按分词段拆成字（[strokeSegmentChars]）；别的方案为 null。须在锁内调用。 */
    private fun strokeRowChars(shown: String, row: Array<String>): List<String>? =
        if (!isStrokeSchema()) null else candidateRowCode(row)?.let { strokeSegmentChars(shown, it) }

    /**
     * 笔画：长按首选、点了第 [target] 个字（11-23）。前面的字照原样选定：先找正好盖住前几段的词，没有就一个字一个字选
     * （分词打词给第一段的单字，盖住这段和后面的分词号）；再把光标放到这个字的笔画后面、分词号前面，候选就只剩这段笔画的字。
     * 选好后引擎跳过分词号，光标回到末尾，后面几段照常出词（librime 实测：sz'szh'hh 重选第二个字，选好后剩 hh 一段）。
     * 中途哪个字找不到就停在那里（只是选定了前几个字，没有上屏）。须在锁内调用。
     */
    private fun reselectStrokeChar(words: List<String>, target: Int, sentence: String): Boolean {
        val row = nativeInspectCandidates(SENTENCE_ROW_SEARCH).firstOrNull { it.getOrNull(0) == sentence } ?: return false
        val start = row.getOrNull(5)?.toIntOrNull() ?: return false
        val code = candidateRowCode(row) ?: return false
        if (strokeSegmentChars(sentence, code) != words) return false
        candidateRevision.incrementAndGet()
        reselectCaret = -1
        // 第 k 个字连同后面的分词号在整个编码里的结束位置。
        fun endAfter(k: Int) = start + strokeSegmentEnd(code, k) + 1
        fun candidateIndex(text: String, end: Int): Int? = nativeInspectCandidates(SENTENCE_WORD_SEARCH).firstOrNull {
            it.getOrNull(0) == text && it.getOrNull(6)?.toIntOrNull() == end }?.getOrNull(4)?.toIntOrNull()
        if (target > 0) {
            val whole = candidateIndex(words.take(target).joinToString(""), endAfter(target - 1))
            if (whole != null) {
                if (!nativeSelectCandidateByGlobalIndex(whole)) return true
            } else for (k in 0 until target) {
                val index = candidateIndex(words[k], endAfter(k)) ?: return true
                if (!nativeSelectCandidateByGlobalIndex(index)) return true
            }
        }
        val inputEnd = nativeGetInput().orEmpty().length
        val caret = start + strokeSegmentEnd(code, target)
        // 最后一个字：前面选定后剩下的就是这一段，候选已经只有这段的字。
        if (caret <= 0 || caret >= inputEnd) return true
        // 光标位置按分词段算出来的，一定对得上这个字；不再要求这个字在前 200 个候选里（一两笔的段字太多）。
        nativeSetCaret(caret)
        reselectCaret = caret
        reselectInput = nativeGetInput().orEmpty()
        return true
    }

    /** 当前候选里第一个文字是 [text] 的：全局序号、注释、在编码里的结束位置。须在锁内调用。 */
    private fun candidateSpan(text: String, limit: Int = SENTENCE_WORD_SEARCH): Triple<Int, String, Int>? =
        nativeInspectCandidates(limit).firstOrNull { it.getOrNull(0) == text }?.let { row ->
            val index = row.getOrNull(4)?.toIntOrNull() ?: return null
            val end = row.getOrNull(6)?.toIntOrNull() ?: return null
            Triple(index, row.getOrNull(1).orEmpty(), end)
        }

    /** 九键：当前候选里 [text] 的注释（拼音），重选整句里的词时交给九键选词。 */
    internal fun candidateReading(text: String): String? = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked null
        candidateSpan(text)?.second
    }

    /**
     * 长按首选整句、点了第 [target] 个词（全拼、双拼等非九键方案）：前面的词照原样逐个选定，
     * 光标放到这个词后面，候选就只剩这个词的其它写法；选好后 Rime 把光标送回末尾，后面照常组句。
     * 首选已经变了、光标不在末尾时不做；中途哪个词找不到就停在那里（只是选定了前几个词，没有上屏）。
     */
    internal fun reselectSentenceWord(words: List<String>, target: Int, revision: Long): RimeProcessResult? =
        editPinyinAndReadState {
            if (target !in words.indices || words.size < 2 || !isCandidateRevisionCurrent(revision) || !isInitialized ||
                !nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode()) return@editPinyinAndReadState false
            val input = nativeGetInput().orEmpty()
            if (nativePinyinEditSnapshot().getOrNull(1)?.toIntOrNull() != input.length) return@editPinyinAndReadState false
            val sentence = words.joinToString("")
            if (nativeInspectCandidates(SENTENCE_ROW_SEARCH).none { it.getOrNull(0) == sentence }) return@editPinyinAndReadState false
            if (isStrokeSchema()) return@editPinyinAndReadState reselectStrokeChar(words, target, sentence)
            candidateRevision.incrementAndGet()
            reselectCaret = -1
            for (i in 0 until target) {
                val span = candidateSpan(words[i]) ?: return@editPinyinAndReadState true
                if (!nativeSelectCandidateByGlobalIndex(span.first)) return@editPinyinAndReadState true
            }
            placeCaretAfterWord(words[target], nativeGetInput().orEmpty().length) { span -> span.third }
            true
        }

    /**
     * 九键：前面的词已由九键选词选定后，把光标放到第一个词 [word] 后面（[word] 的拼音字母数＝数字键数）。
     * 双拼九键的注释是全拼、和数字键数对不上，不挪光标。
     */
    internal fun placeT9CaretAfterWord(word: String, doublePinyin: Boolean): RimeProcessResult? = editPinyinAndReadState {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode() || doublePinyin)
            return@editPinyinAndReadState false
        val input = nativeGetInput().orEmpty()
        val keys = t9KeysOfReading(candidateSpan(word)?.second ?: return@editPinyinAndReadState true)
        if (keys <= 0 || keys >= codeKeysBefore(input, input.length)) return@editPinyinAndReadState true
        if (placeT9CodeCaret(keys, input) && candidateSpan(word) == null) nativeSetCaret(input.length)
        true
    }

    /**
     * 九键拖选重选：前面的词已由九键选词选定后，把光标放到前 [keys] 个数字键后面（拖选的最后一个字后面）。
     * 双拼九键的注释是全拼、和数字键数对不上，不挪光标；[keys] 不在剩下的数字里面时也不挪。
     */
    internal fun placeT9CaretAfterKeys(keys: Int, doublePinyin: Boolean): RimeProcessResult? = editPinyinAndReadState {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining() || nativeIsAsciiMode() || doublePinyin)
            return@editPinyinAndReadState false
        val input = nativeGetInput().orEmpty()
        if (keys <= 0 || keys >= codeKeysBefore(input, input.length)) return@editPinyinAndReadState true
        placeT9CodeCaret(keys, input)
        true
    }

    /** 光标挪到 [word] 后面；挪过去后候选里没有 [word]（对不上）就放回末尾 [inputEnd]。须在锁内调用。 */
    private inline fun placeCaretAfterWord(word: String, inputEnd: Int, end: (Triple<Int, String, Int>) -> Int) {
        val span = candidateSpan(word) ?: return
        val caret = end(span)
        if (caret <= 0 || caret >= inputEnd) return
        candidateRevision.incrementAndGet()
        nativeSetCaret(caret)
        if (candidateSpan(word) == null) { nativeSetCaret(inputEnd); return }
        reselectCaret = caret
        reselectInput = nativeGetInput().orEmpty()
    }

    /**
     * 重选的这个词只选了一部分（wo'men 这段点了「我么」，只吃掉 wome）：Rime 只在选到光标处才把光标送回末尾，
     * 没选到就停在原处，剩下的 n 单独成段、只出单字。这时把光标送回末尾，剩下的拼音和后面一起照常组句。
     * 编码已经变了（中间打字、删字）或光标已经不在原处时不动。须在锁内、选词之后调用。
     */
    private fun resumeCaretAfterPartialReselect(caret: Int, input: String) {
        val now = nativeGetInput().orEmpty()
        if (now != input || caret >= now.length) return
        if (nativePinyinEditSnapshot().getOrNull(1)?.toIntOrNull() != caret) return
        nativeSetCaret(now.length)
    }

    /** 固定：当前编码下排第一，固定多个按先后排；取消固定回到原位。候选过期时不做。 */
    @androidx.annotation.WorkerThread
    internal fun setCandidatePinnedAtRevision(text: String, pinned: Boolean, revision: Long): Boolean = locked {
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativeSetCandidatePinned(text, pinned)
    }

    /** 固定在第 [place] 位：当前编码下锁在这个位置，没固定的词照常学习。候选过期时不做。 */
    @androidx.annotation.WorkerThread
    internal fun setCandidatePinnedAtPlace(text: String, place: Int, revision: Long): Boolean = locked {
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativeSetCandidatePinnedAt(text, place)
    }

    /** 一条固定：编码（九键是数字）、词、第几位（0 排第一）、固定时的方案（1.16 起记，旧的为空）。 */
    internal data class Pin(val code: String, val text: String, val place: Int, val schema: String = "")

    /** 设置页（我的短语）列出的固定。 */
    @androidx.annotation.WorkerThread
    internal fun listPins(): List<Pin> = locked {
        if (!isInitialized || nativeIsMaintaining()) emptyList()
        else nativeListPins().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) null else Pin(parts[0], parts[1], parts[2].toIntOrNull() ?: 0, parts.getOrNull(3).orEmpty())
        }
    }

    /** 设置页按编码固定（[place] 0 排第一）。下次打这个编码时生效。 */
    @androidx.annotation.WorkerThread
    internal fun pinCode(code: String, text: String, place: Int): Boolean = locked {
        if (!isInitialized || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativePinCode(code, text, place)
    }

    @androidx.annotation.WorkerThread
    internal fun unpinCode(code: String, text: String): Boolean = locked {
        if (!isInitialized || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativeUnpinCode(code, text)
    }

    @androidx.annotation.WorkerThread
    internal fun restoreSuppressedCandidate(text: String): Boolean = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativeRestoreSuppressedCandidate(text)
    }

    @androidx.annotation.WorkerThread
    internal fun getSuppressedCandidates(): List<String> = locked {
        if (!isInitialized || nativeIsMaintaining()) emptyList()
        else nativeGetSuppressedCandidates().toList()
    }

    /** 旧版本 26 键长按屏蔽的候选，只供设置页恢复。 */
    @androidx.annotation.WorkerThread
    internal fun getHiddenCandidates(): List<String> = locked {
        if (!isInitialized || nativeIsMaintaining()) emptyList()
        else nativeGetHiddenCandidates().toList()
    }

    @androidx.annotation.WorkerThread
    internal fun restoreHiddenCandidate(text: String): Boolean = locked {
        if (!isInitialized || nativeIsMaintaining()) return@locked false
        candidateRevision.incrementAndGet()
        nativeRestoreHiddenCandidate(text)
    }

    /**
     * 查词页：[schema]（某个键盘的方案）打 [code] 时引擎给的前 [limit] 个候选，在临时会话里查，
     * 不动正在打字的会话、不学习。每行同 [inspectCandidates]：字、注释、类型、分、位置、起、止、词频、编码、组成。
     */
    @androidx.annotation.WorkerThread
    internal fun lookupCandidates(schema: String, code: String, limit: Int = 60): List<Array<String>> = locked {
        if (!isInitialized || nativeIsMaintaining() || schema.isBlank() || code.isBlank()) emptyList()
        else nativeLookupCandidates(schema, code, limit.coerceIn(1, 200)).toList()
    }

    /** 查词页「添加」：在 [schema] 里打 [code]，把 [word] 选出来上屏一次，和打字时选过一次一样记进用户词库。 */
    @androidx.annotation.WorkerThread
    internal fun learnWord(schema: String, code: String, word: String): Boolean = locked {
        if (!isInitialized || nativeIsMaintaining() || schema.isBlank() || code.isBlank() || word.isBlank()) return@locked false
        candidateRevision.incrementAndGet()
        nativeLearnWord(schema, code, word)
    }

    /** 查词页「删除」：放进「删掉的候选」名单，所有键盘都不再出这个词；设置页或查词页可以恢复。 */
    @androidx.annotation.WorkerThread
    internal fun hideCandidateText(text: String): Boolean = locked {
        if (!isInitialized || nativeIsMaintaining() || text.isBlank()) return@locked false
        candidateRevision.incrementAndGet()
        nativeHideCandidateText(text)
    }
    private external fun nativeLookupCandidates(schema: String, code: String, limit: Int): Array<Array<String>>
    private external fun nativeLearnWord(schema: String, code: String, word: String): Boolean
    private external fun nativeHideCandidateText(text: String): Boolean

    internal fun t9ScoringStatus(): String = locked {
        if (isInitialized) nativeT9ScoringStatus() else "uninitialized"
    }

    /** 0: no model work, 1: pending, 2: ready. Inference never holds rimeLock. */
    internal fun t9RefinementState(): Int = locked(keepSpeculation = true) {
        // 按着的那一键已经先算了（12-08）：现在重排会把它撤掉，抬手又得重算。报「还在算」，过一会儿再来问。
        if (speculationPending()) return@locked 1
        settleSpeculation()
        if (!isInitialized || !nativeHasSession()) 0 else nativeT9RefinementState()
    }

    /** 九键左栏空着：没点过读音、没在挑读音。一整句都用拂动打字母时就是这样（ImeSessionController 停一下整理它）。 */
    internal fun t9LeftPanelIdle(): Boolean = locked(keepSpeculation = true) {
        isInitialized && nativeHasSession() && nativeT9GetLeftPanelState().orEmpty().let { it.isEmpty() || it.startsWith("IDLE") }
    }

    internal fun refineQueuedT9Result(revision: Long, awaited: Boolean = false): RimeProcessResult? = locked(keepSpeculation = true) {
        if (speculationPending()) return@locked null
        settleSpeculation()
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked null
        val before = nativeGetProcessResult(true)
        if (!awaiting(awaited) { nativeRefineT9Sentences() }) return@locked null
        val after = nativeGetProcessResult(true)
        // 重排没有改变候选与编码时不升版本、不重新发布：此前看到的候选仍然有效，点击不会被当作过期丢弃。
        if (before.preeditText == after.preeditText && before.candidates.contentEquals(after.candidates)) return@locked null
        candidateRefinements.record(revision, candidateRevision.incrementAndGet())
        withDisplayPreedit(after)
    }
    private external fun nativeReloadSessionAfterMaintenance(): Boolean
    private external fun nativeT9RefinementState(): Int
    private external fun nativeRefineT9Sentences(): Boolean
    private external fun nativeRefineOmission(): Boolean
    private external fun nativeRefineWords(): Boolean
    private external fun nativeKeyWaiting(commit: Boolean)
    private external fun nativeListWaiting()
    private external fun nativeRefinementGaveWay(): Boolean
    private external fun nativeRestSecondModel()
    private external fun nativeSetRefinementAwaited(awaited: Boolean)

    /**
     * 不加锁，任何线程：有按键排进了队列。停顿后正在找整句的话马上收手，不让这个键等。
     * [commit]：排进来的是要上屏首选的（空格、标点），值得再等几十毫秒把整句找完。
     */
    internal fun noteKeyWaiting(commit: Boolean) { if (isInitialized) nativeKeyWaiting(commit) }

    /** 不加锁，任何线程：打开了展开页，读候选排在整理后面。放宽再拼的那一遍马上收手，头一遍照常拼完。 */
    internal fun noteListWaiting() { if (isInitialized) nativeListWaiting() }

    /**
     * 系统缺内存：放掉停顿时帮着挑整句的第二个模型（t9_second.onnx，约 60 MB），三分钟后停下来打字再读回，
     * 这期间照没装它时那样挑。没装就什么都不做。正在读句子时要等它读完，不在主线程调用。
     */
    @androidx.annotation.WorkerThread
    fun restSecondModel() { if (isInitialized) nativeRestSecondModel() }

    /** 有人等着上屏的整理：后面的键不打断它，找整句的时间短。只在持锁时调用。 */
    private inline fun <T> awaiting(awaited: Boolean, block: () -> T): T {
        if (!awaited) return block()
        nativeSetRefinementAwaited(true)
        try { return block() } finally { nativeSetRefinementAwaited(false) }
    }

    internal fun refineOmission(revision: Long, awaited: Boolean = false): Boolean {
        refinementGaveWay = false
        return refine(revision) {
            awaiting(awaited) { nativeRefineOmission() }.also { refinementGaveWay = nativeRefinementGaveWay() }
        }
    }

    /**
     * 上一次 [refineOmission]、[refineWords] 给按键让了路（做到一半来了键，或者下一个键正按着、已先算），候选还是原来的。
     * 来的键要是没改编码（滑开取消了），或者它前面还排着空格，这一版要再整理。在按键线程上紧接着读。
     */
    @Volatile internal var refinementGaveWay = false
        private set

    /** 只按前面已经上屏的字重新挑一次首选（一个字词、两三个字的词），不查漏键和打反；[refineOmission] 里已经包含它。 */
    internal fun refineWords(revision: Long): Boolean {
        refinementGaveWay = false
        return refine(revision) { nativeRefineWords() }
    }

    /**
     * 撤掉按下时先算、又没成点按的键（滑开取消了）。先算的键平时等下一次碰引擎才撤，可停一下的整理特意不撤它，
     * 就一直等着。只在手指都抬了、没有排着的键时叫：真点按的那一下这时已经排在前面处理完了。撤错了也只是抬手时重算。
     */
    @androidx.annotation.WorkerThread
    internal fun settleAbandonedKey() = locked { }

    private inline fun refine(revision: Long, crossinline native: () -> Boolean): Boolean = locked(keepSpeculation = true) {
        // 停顿补算撞上刚按下、已先算的键（12-08）：不补了，否则先算的结果被撤掉、这一键抬手时还要等补算和重算。
        // 记下来，停一下再问：手指还按着的等它抬起，滑开取消了的由调用方先撤掉（[settleAbandonedKey]）。
        if (speculationPending()) { refinementGaveWay = true; return@locked false }
        settleSpeculation()
        if (!isCandidateRevisionCurrent(revision) || !isInitialized || !nativeHasSession() || nativeIsMaintaining())
            return@locked false
        if (!native()) return@locked false
        candidateRefinements.record(revision, candidateRevision.incrementAndGet())
        true
    }

    @androidx.annotation.WorkerThread
    internal fun readQueuedResult(): RimeProcessResult? = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) null
        else withDisplayPreedit(nativeGetProcessResult(true))
    }

    /**
     * 只要编码（判断有没有在打、编码多长）时用这个，不用 [readQueuedComposition]（12-14）：
     * 有按下先算的键挂着时，按「像没按过这一下」的约定直接给按下前的编码，不撤先算、不进原生重算。
     * 以前抬手路上 AuxCodeController/ImeKeyRouter 每键读一次组合取编码长度，把先算撤掉（原生放回一遍），
     * 抬手又照常重算一遍：26 键每键引擎算三遍（平板 1.16.12 实测 10.6 + 10.4 + 8.3 ms），先算从没取用过。
     * 没有挂着的先算键时和 [readQueuedComposition]`?.input` 完全一样（含记录上屏文字）。
     */
    @androidx.annotation.WorkerThread
    internal fun readQueuedInput(): String? {
        locked(keepSpeculation = true) {
            val before = keySpeculation.pendingBefore ?: t9Speculation.pendingBefore
            if (before != null && isInitialized && nativeHasSession() && !nativeIsMaintaining()) return before
        }
        return readQueuedComposition()?.input
    }

    /**
     * 空格要上屏了：把按下先算、还没抬手的下一个键撤回去，返回剩下的编码。撤是有意的：先算挂着时不能整理候选，
     * 而且上屏本来就会撤掉它。字母的按键路径不要用，只读编码用 [readQueuedInput]。
     */
    @androidx.annotation.WorkerThread
    internal fun settleForCommit(): String? = readQueuedComposition()?.input

    @androidx.annotation.WorkerThread
    internal fun readQueuedComposition(): RimeComposition? = locked {
        if (!isInitialized || !nativeHasSession() || nativeIsMaintaining()) return@locked null
        val result = nativeGetComposition()
        noteCommit(result.committedText)
        result.copy(preedit = displayPreedit(result.input, result.preedit, result.candidates),
            engineRevision = candidateRevision.get())
    }

    internal fun isCandidateRevisionCurrent(revision: Long): Boolean =
        revision != 0L && revision == candidateRevision.get()

    /** Null means stale/unavailable; an empty list means this valid snapshot has no more candidates. */
    @androidx.annotation.WorkerThread
    internal fun readCandidateBatch(revision: Long, offset: Int, count: Int): List<RimeCandidate>? = locked {
        require(offset >= 0 && count in 1..64)
        if (revision == 0L || revision != candidateRevision.get() || !isInitialized ||
            !nativeHasSession() || nativeIsMaintaining()) return@locked null
        nativeGetCandidateBatch(offset, count).map { pair ->
            RimeCandidate(pair[0], pair[1], expandedOnly = pair.getOrNull(2) == "1")
        }
    }

    private external fun nativeGetCandidateBatch(offset: Int, count: Int): Array<Array<String>>

    /**
     * 执行 T9Processor 累积的待发送引擎动作（set_input → compose / clear 等）。
     *
     * 异步 flush 模型：T9 处理器在 processKey 内只标记待发送内容（SendToRime），
     * 真正触发引擎 compose 的调用延迟到此处执行。必须由调用方保证在
     * processKey 之后的**后台线程**调用，避免引擎 compose（2-23ms）阻塞 UI 线程。
     */
    fun t9FlushRimeInput() {
        if (!isInitialized) return
        tryMutating(Unit) {
            nativeT9FlushRimeInput()
        }
    }

    fun deploySchema(schemaId: String): Boolean {
        if (!isInitialized) return false
        try { return nativeDeploySchema(schemaId) } finally { sessionReplaced() }
    }

    fun updateLastBuildTime() {
        if (!isInitialized) return
        nativeUpdateLastBuildTime()
    }
}

/**
 * 编码内光标走一步后的位置：[confirmed] 之前已选定不可进入，到两端返回 null（不绕回）。
 * 手打的音节分隔符 ' 不是字母，跨过它时连带多走一格。
 */
internal fun compositionCaretStep(input: String, caret: Int, confirmed: Int, delta: Int): Int? {
    val low = confirmed.coerceIn(0, input.length)
    if (delta == 0 || caret !in low..input.length) return null
    var target = caret
    if (delta > 0) {
        if (target >= input.length) return null
        target++
        while (target < input.length && input[target - 1] == '\'') target++
    } else {
        if (target <= low) return null
        target--
        while (target > low && input[target] == '\'') target--
    }
    return target
}

/**
 * One Backspace in a composition. When it empties the input the composition is cleared, and the clear starts a
 * new candidate revision, so the result to publish is read after it. The one read before the clear is stale:
 * publishing drops it and the last letter stays on screen (clipboard search, 11-03).
 */
internal inline fun backspaceComposition(
    backspace: () -> RimeProcessResult,
    clear: () -> Unit,
    reread: (RimeProcessResult) -> RimeProcessResult,
): RimeProcessResult {
    val result = backspace()
    if (result.inputText.isNotEmpty()) return result
    clear()
    return reread(result)
}

/** 编译结果只找正在用的成品，模型与 T9ResolveOnce 一样先找用户目录；只预读数据目录内的文件。 */
internal class PrefetchResources(
    private val dictionary: String?,
    private val prism: String?,
    private val packs: List<String>,
    private val model: String?,
) {
    fun paths(userDir: String, sharedDir: String): List<String> {
        val shared = listOf(sharedDir).filter { it.isNotEmpty() }.map { File(it).canonicalFile }
        val modelRoots = listOf(userDir, sharedDir).filter { it.isNotEmpty() }.distinct().map { File(it).canonicalFile }
        val files = linkedSetOf<String>()
        fun add(name: String?, suffix: String, deployed: Boolean) {
            if (name.isNullOrEmpty() || name.startsWith('/') || '\\' in name || ':' in name ||
                '\u0000' in name || ".." in name.split('/')) return
            for (root in if (deployed) shared else modelRoots) {
                val dir = if (deployed) RimePaths.build(root) else root
                val file = File(dir, name + suffix)
                if (!file.exists()) continue
                if (file.isFile && file.canonicalFile.startsWith(dir)) files += file.path
                return
            }
        }
        if (!dictionary.isNullOrEmpty()) {
            add(prism ?: dictionary, ".prism.bin", deployed = true)
            add(dictionary, ".table.bin", deployed = true)
            packs.forEach { add(it, ".table.bin", deployed = true) }
        }
        add(model, ".lm", deployed = false)
        return files.toList()
    }
}

/** 重选整句里的词时，在前多少个候选里找这个词。 */
private const val SENTENCE_WORD_SEARCH = 200
/** 长按拆词时在引擎前几个候选里找候选栏首选那句（见 [RimeEngine.firstSentenceWords]）。 */
private const val SENTENCE_ROW_SEARCH = 10

/** 降权后移覆盖的前排位数（与 C++ `sentence_block::kKeep` 保持一致）。 */
private const val DEMOTE_TOP_SLOTS = 6

/** 忘掉后能撤销的结果：1 已忘掉仍有候选、3 已忘掉未再看到、4 英文词后移、5 整句不再首选、6 词条降权后移。 */
internal val UNDOABLE_FORGET_RESULTS = setOf(1, 3, 4, FORGET_SENTENCE_BLOCKED, FORGET_DEMOTED)

/** 删的是现算/CyLM 整句：记进 cyime_sentence_block.txt，同一串编码不再排它第一（[SentenceBlockList]）。 */
internal const val FORGET_SENTENCE_BLOCKED = 5

/** 删的是未学过或清学习后仍在前排的词库词：记进 cyime_sentence_block.txt 降权到后排，手选一次回到原位。 */
internal const val FORGET_DEMOTED = 6

/** 繁体输出时将九键学习/退格减学习的词条转回简体对齐底表词库（#698）；独立纯函数便于无 JNI 单元测试覆盖。 */
internal inline fun resolveLearnedText(text: String, learnAsSimplified: Boolean, simplify: (String) -> String): String =
    if (learnAsSimplified) simplify(text) else text
