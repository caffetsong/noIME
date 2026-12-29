package com.kingzcheung.xime.service

import com.kingzcheung.xime.keyboard.HANDWRITING_SCHEMA_ID
import com.kingzcheung.xime.keyboard.underlyingPage
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.rime.buildT9DisplayState
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputScheme
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.isPunctuationWidthSwitch
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.isT9Schema
import com.kingzcheung.xime.ui.keyboard.isHandwritingSchema
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** CyIME 引擎补丁里的选项：全角默认只换全角标点表；开着时上屏的字母、数字、空格也改成全角（日文全角英数）。 */
internal const val FULL_SHAPE_ASCII_OPTION = "cyime_full_shape_ascii"

/**
 * 停一下以后要不要整理：补漏键、打反做了的布局（[com.kingzcheung.xime.settings.LayoutFeature.PAUSE_CORRECTION]），加上合并键布局
 * （14 键双拼、自建的 18 键 20 键）。合并键的补查还没做，可整句重排、两个模型一起拼、单打一个词看前文、他/她/它跟着走也都在这一步里，
 * 以前跟着一起不做，方案 t9 段里的整句重排从来没用上（2026-12-25）。这些方案把补查方案写成空名，引擎只整理、不补查。
 * 内置 17/18 键和导入的合并键布局用的是别的方案，没有整句模型，仍不整理。
 * 注音（2026-12-27）：以前从来不整理，整句只在 Rime 拼的四句里挑；现在同样整理，按打的声调拼（引擎 cyime_rime/tone_table.h），不补查。
 */
/**
 * 停一下以后要不要整理（整句重排、第二模型、双模型搜索、单词前文、他/她/它，及已开启布局的停顿纠错补查）：
 * 所有中文拼音/双拼非九键键盘布局（26 键、14 键、17/18 键、自建单字母与自建合并键全拼/双拼）均放行；
 * 没做停顿纠错的布局由引擎侧按自身配置只跑整句重排、不查纠错索引（F1/F3）。
 */
internal fun pauseRefines(lookups: Boolean, scheme: com.kingzcheung.xime.settings.InputScheme,
                          traits: com.kingzcheung.xime.settings.LayoutTraits): Boolean =
    lookups || scheme == com.kingzcheung.xime.settings.InputScheme.ZHUYIN || when (traits.tap) {
        com.kingzcheung.xime.settings.TapCode.MERGED_CAPITAL -> scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN
        // 自建布局的方案由 26 键方案生成（CustomKeyboardLayout.schema、DoublePinyinScheme.layoutSchema）。
        com.kingzcheung.xime.settings.TapCode.LOWERCASE_LETTER -> traits.mergedKeys && traits.slideOutLetters &&
            (scheme == com.kingzcheung.xime.settings.InputScheme.PINYIN || scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN)
        else -> false
    }

/**
 * 停一下最多整理多少个键（引擎 candidate_policy.cc 的 kMostPauseKeys 一样大）。整句模型最多读 60 个字，全拼大约 3 键一个字；
 * 以前是 80，一口气打过 27 个字左右，多一个键就整句不整理了，前面整理好的也变回去（2026-12-26）。
 */
internal const val MAX_PAUSE_KEYS = 240

/**
 * 停一下能整理的输入：26 键是小写字母，14 键是合并键的大写代表字母（QETUOADGJZCB）、l、m 和滑出来的精确字母（小写）。
 * 微软双拼的 ing 是分号；滑行输入每一笔前面自动补一个 '，手动分词也是它。以前这几样一出现整句就不整理（2026-12-25）；
 * 漏键、打反仍只在全是字母时查（引擎 candidate_policy.cc 的 BeyondLetters），精确字母 14 键的纠错索引不认，查不出东西。
 * 注音的输入是大千键码：字母、数字、- , . / ; 和空格（第一声）都是拼写。
 */
internal fun pauseInputLetters(
    input: String,
    merged14: Boolean,
    zhuyin: Boolean = false,
    allowSemicolon: Boolean = true,
): Boolean =
    if (zhuyin) input.all(ZhuyinKeys::isCode)
    else input.all { it in 'a'..'z' || it == '\'' || if (merged14) it in "QETUOADGJZCB" else (allowSemicolon && it == ';') }

/**
 * 九键一整句都用拂动打出来的字母（数字串是空的，字母照普通字母进了引擎，T9InputController 不经手），可以分词键隔开。
 * 引擎照九键读（t9_joint_decoder.cc 的 ReadsOnFromLetters），停一下由 [ImeSessionController] 整理（2026-12-26）。
 */
internal fun t9Flicked(engineInput: String): Boolean =
    engineInput.length in 1..MAX_PAUSE_KEYS && engineInput.any { it in 'a'..'z' } && engineInput.all { it in 'a'..'z' || it == '\'' }

/** 方案里也有、但由设置页开关决定的 Rime 开关：不从 user.yaml 恢复，见 [ImeSessionController.applyCandidateOptions]。 */
private val SETTING_SWITCHES = setOf("traditionalization", "emoji")

/** 词库是简体、「繁体输出」靠 traditionalization 显示繁体的方案；学词要按简体对词条（#698）。 */
internal val SIMPLIFIED_DICTIONARY_SCHEMES = setOf(
    InputScheme.PINYIN, InputScheme.DOUBLE_PINYIN, InputScheme.WUBI, InputScheme.WUBI_PINYIN, InputScheme.STROKE,
)

/** 繁体输出时，光标前的字先转成简体再给整句模型看的方案。注音的声调表是繁体，词库和模型仍是简体。 */
internal fun readsContextAsSimplified(scheme: InputScheme): Boolean =
    scheme in SIMPLIFIED_DICTIONARY_SCHEMES || scheme == InputScheme.ZHUYIN

/**
 * 输入会话组合/UI 更新与方案开关。
 *
 * 承载 Rime composition 到候选栏状态的映射（applyComposition/updateUIWithResult）、
 * 方案名称/开关刷新与切换、T9 切离提交等逻辑。共享状态通过 service 引用访问。
 */
internal class ImeSessionController(private val service: XimeInputMethodService) {
    private var omissionJob: kotlinx.coroutines.Job? = null
    private var omissionRevision = 0L
    private var omissionInput = ""
    private val omissionPause = OmissionPause()
    /** 只按前文重挑首选的那一步慢不慢单独记：和查漏键、挑整句的长短、耗时都不是一回事，谁慢停谁。 */
    private val wordPause = OmissionPause()
    /**
     * 空格等着上屏的那种整理也单独记（12-23）：它慢，说明以后按空格不该等，不等于停下来看候选时不该整理。以前记在一起，
     * 连着几次打完马上按空格，14 键的长句停多久都只剩没整理的首选，要过五分钟才恢复（模拟器 51200461461 等三次）。
     */
    private val spacePause = OmissionPause()
    /** 只按前文重挑首选的那一步，空格等着的也单独记：键盘刚打开、模型还没热时按两次空格，不该让停顿时的重挑停五分钟。 */
    private val wordSpacePause = OmissionPause()
    /** 空格最近一次按下的时刻（松开也不清）。 */
    private var lastSpaceAt = -SPACE_HOLD_MS
    /** 旧帧归属随显示调用传入；编码回显已不再借用旧帧，见 [com.kingzcheung.xime.rime.t9RawPreedit]。 */
    private var t9PreeditOwner: Pair<Long, String>? = null

    /**
     * 最近一次交给界面的引擎原始输入（九键是数字串）。九键的 candidateState.inputText 是回显（hua），
     * 九键滑行要按前面已打的数字挑同形编码（先打 hua 再划 xing），得用这个（11-23 平板实测出 华中）。
     */
    @Volatile var engineInput: String = ""
        private set
    private val t9DigitPreeditLog = T9DigitPreeditLog()

    /**
     * 这一版候选还没整理（停顿还没到）。空格先到时由 [refineForSpace] 接着做。只在主线程读写。
     * [t9]：九键一整句都用拂动打的字母（[t9Flicked]），先用上后台给整句打的分，再照字母键盘整理。
     */
    private class Unrefined(val state: CandidateState, val session: Long, val wordsOnly: Boolean, val t9: Boolean = false)
    private var unrefined: Unrefined? = null
    /** 正在整理的九键拂动整句（已开始等整句打分）。空格要上屏时取消它。只在主线程读写。 */
    private var t9Refining: Unrefined? = null
    private val shownFrame = ShownFrame()
    private var spaceDownAt = 0L
    private var seenAtSpaceDown: SpacePick? = null
    /** 九键的整句重排上一次让空格白等满了的时刻；之后 [T9_SLOW_MS] 内不再等。只在按键线程读写。 */
    private var t9SlowAt = -T9_SLOW_MS
    private var t9SpaceWaitMs = T9_SPACE_WAIT_MS

    /**
     * [viaT9Controller]：这一版归 T9InputController（数字串、左栏点过读音），停一下由它自己整理。拂动整句退格以后也由它交来，
     * 但归这里（[com.kingzcheung.xime.rime.RimeComposition.t9LettersOnly]）。
     */
    private fun scheduleOmission(ascii: Boolean, viaT9Controller: Boolean = false) {
        val state = service.candidateState.value
        val now = android.os.SystemClock.uptimeMillis()
        shownFrame.onShown(state.engineRevision, now, state)
        if (state.engineRevision == omissionRevision) return
        omissionRevision = state.engineRevision
        omissionJob?.cancel()
        unrefined = null
        omissionPause.onComposition(state.inputText.length, now)
        // 选了前半句：编码一个没变，候选换成了剩下那段的。
        val picked = state.inputText == omissionInput
        omissionInput = state.inputText
        val ui = service.uiState.value
        val profile = ui.inputProfile
        if (isT9Schema(ui.currentSchemaId)) {
            // 九键一整句都用拂动打字母：字母不经过 T9InputController，照普通字母进引擎，以前停一下没人整理，只有按空格时挑一次词
            // （2026-12-26）。数字串和左栏点过读音的照旧由 T9InputController 整理。
            if (viaT9Controller || ascii || !service.isChineseMode || !state.isComposing || state.hasPrevPage ||
                profile.language != InputLanguage.CHINESE || profile.mode != com.kingzcheung.xime.settings.InputMode.KEYBOARD ||
                !t9Flicked(state.engineInput)) return
            val waiting = Unrefined(state, ui.inputSessionId, state.engineInput.length < 4, t9 = true)
            unrefined = waiting
            launchOmission(waiting, if (picked) PICKED_DELAY_MS else omissionPause.delayMs(), picked)
            return
        }
        // 哪些布局停一下后补：26 键全拼/双拼（11-16）、14 键全拼（11-20，输入是大写代表字母 QETUOADGJZCB，l、m 单独）、
        // 乱序十七这类每键一个字母的合并键盘。由 LayoutFeatures 按布局能力定；没做的合并键双拼、自建合并键只整理（见 pauseRefines）。
        val traits = com.kingzcheung.xime.settings.LayoutTraits.of(profile.layout)
        val capital = traits.tap == com.kingzcheung.xime.settings.TapCode.MERGED_CAPITAL
        if (ascii || !service.isChineseMode || !state.isComposing || state.hasPrevPage ||
            profile.language != InputLanguage.CHINESE ||
            !pauseRefines(com.kingzcheung.xime.settings.LayoutFeatures.supports(
                com.kingzcheung.xime.settings.LayoutFeature.PAUSE_CORRECTION, profile, traits), profile.scheme, traits) ||
            profile.mode != com.kingzcheung.xime.settings.InputMode.KEYBOARD ||
            state.inputText.length !in 1..MAX_PAUSE_KEYS ||
            !pauseInputLetters(state.inputText, capital, profile.scheme == InputScheme.ZHUYIN)) return
        // 三个字母以下只按前面的字重挑一次首选。更长的不管纠错开没开都整理：关掉的那几种引擎自己不查（方案补丁写成空名，双拼、
        // 14 键看会话选项），整句重排照做。以前 26 键、双拼把停顿后的纠错都关了，整句重排也跟着没了（2026-12-25）。
        val wordsOnly = state.inputText.length < 4
        val waiting = Unrefined(state, ui.inputSessionId, wordsOnly)
        unrefined = waiting
        // 停顿按自己的打字节奏算，打字途中不补算；补算占着引擎时退格和下一键都得等（见 OmissionPause）。
        // 选词以后人在看剩下的候选，不是在打字，不用等打字节奏：早点整理好，免得看清了又换。
        launchOmission(waiting, if (picked) PICKED_DELAY_MS else omissionPause.delayMs(), picked)
    }

    private fun launchOmission(waiting: Unrefined, delayMs: Long, picked: Boolean = false, forSpace: Boolean = false) {
        val state = waiting.state
        omissionJob = service.serviceScope.launch(Dispatchers.Main.immediate) {
            kotlinx.coroutines.delay(delayMs)
            // 选词那一下还没收尾，或者后面的键已经按下：照平时的停顿再看一次。
            if (picked && service.inputCommands.hasPendingCommands) kotlinx.coroutines.delay(omissionPause.delayMs())
            if (service.uiState.value.inputSessionId != waiting.session ||
                !state.hasSameSelectionSource(service.candidateState.value) || service.inputCommands.hasPendingCommands ||
                !withinBudget(waiting, android.os.SystemClock.uptimeMillis(), forSpace)) {
                // 空格按下时顶替了等着的停顿整理，自己又没做成（长按空格移光标，或正赶上别的键）：排回去，不然这一句没人整理。
                // 后面的键换了候选，或者空格上了屏，[scheduleOmission] 会取消它。
                if (forSpace && unrefined === waiting) launchOmission(waiting, omissionPause.delayMs())
                return@launch
            }
            if (unrefined === waiting) unrefined = null
            if (waiting.t9) t9Refining = waiting
            var elapsedMs = -1L
            var waitedMs = 0L
            var gaveWay = false
            var scored = false
            // 上面看过没有排着的键；手指也都抬了的话，还挂着的先算键就是滑开取消了的，撤掉它再整理（2026-12-26，以前这一句不再整理）。
            val fingersUp = com.kingzcheung.xime.ui.keyboard.KeyPressOrder.idle
            // 整理完那一刻引擎的版本，在按键线程上紧接着读：回到主线程时后面的键可能已经又换了一版。
            var refinedRevision = state.engineRevision + 1
            val changed = try { withContext(service.keyProcessingDispatcher) {
                // A04: 若输入队列此时有在途按键/退格/选词事务（含在 withEditor 挂起者），让位不插队篡改候选。
                if (service.inputCommands.hasPendingCommands) {
                    gaveWay = true
                    return@withContext false
                }
                if (fingersUp) service.rimeEngine.settleAbandonedKey()
                // 九键拂动整句：等后台的整句打分（等的这一段谁也没等，不算进整理用了多久）。来了键就不再整理，那个键自己会排。
                val revision = if (waiting.t9) awaitT9Scores(state.engineRevision) else state.engineRevision
                scored = revision != null && revision != state.engineRevision
                // 等分时来了键：和整理到一半让路一样，那个键没改编码的话停一下再来。引擎里的标记是上一次整理留下的，这里没整理就不能看。
                val scoresGaveWay = revision == null && service.inputCommands.hasPendingCommands
                val started = android.os.SystemClock.uptimeMillis()
                ((revision != null && refine(waiting, revision = revision)) || scored).also {
                    if (waiting.t9) refinedRevision = service.rimeEngine.currentCandidateRevision()
                    gaveWay = if (revision == null) scoresGaveWay else service.rimeEngine.refinementGaveWay
                    elapsedMs = android.os.SystemClock.uptimeMillis() - started
                    // 算的时候按下的键（含按下就先算的字母）都排在按键队列里等它；展开页读候选不走队列，另看。
                    // 都没有就是人停着在看，谁也没等。
                    // 只算键真等了多久：人停着看候选时算的那一段谁也没等，键一来找整句就收手。
                    waitedMs = if (service.expandedCandidatesLoading) elapsedMs
                        else (service.inputCommands.pendingForMillis ?: 0L).coerceAtMost(elapsedMs)
                }
            } } finally { if (t9Refining === waiting) t9Refining = null }
            noteRefined(waiting, elapsedMs, changed, waitedMs, forSpace)
            // 做到一半给按键让了路：这一版仍算没整理。排在那个键前面的空格会接着整理再上屏（[refineForSpace]，它排在这一步
            // 后面）；那个键没改编码（滑开取消了）的，停一下再来一次。编码变了，[scheduleOmission] 会取消。
            // 九键已经换上整句打分的，候选版本变了，下面放上去以后照新的一版重新排（不改 omissionRevision）。
            if (gaveWay && !scored && unrefined == null && service.uiState.value.inputSessionId == waiting.session &&
                service.candidateState.value.engineRevision == state.engineRevision) {
                unrefined = waiting
                launchOmission(waiting, omissionPause.delayMs())
            }
            if (changed && service.uiState.value.inputSessionId == waiting.session &&
                service.candidateState.value.engineRevision == state.engineRevision) {
                // 九键先用上整句打分、再整理，一次停顿可能换两版。
                if (!(scored && gaveWay)) omissionRevision = refinedRevision
                service.updateUI()
            }
        }
    }

    private fun pauseOf(waiting: Unrefined, forSpace: Boolean) =
        if (waiting.wordsOnly) (if (forSpace) wordSpacePause else wordPause) else if (forSpace) spacePause else omissionPause
    private fun withinBudget(waiting: Unrefined, now: Long, forSpace: Boolean) =
        pauseOf(waiting, forSpace).withinBudget(waiting.state.inputText.length, now)

    private fun refine(waiting: Unrefined, awaited: Boolean = false, revision: Long = waiting.state.engineRevision): Boolean =
        (if (waiting.wordsOnly) service.rimeEngine.refineWords(revision)
        else service.rimeEngine.refineOmission(revision, awaited)).also { changed ->
            if (changed) service.keyRouter.onRefined(revision)
        }

    /**
     * 九键拂动整句：后台给整句打的分好了就换上，还在算就等一会儿（最多 [T9_PAUSE_WAIT_MS]，来了键就不等）。
     * 返回换上以后的版本；没换是 [revision] 自己；来了键、版本过时或该归 T9InputController 的是 null。在按键线程上调用。
     */
    private suspend fun awaitT9Scores(revision: Long): Long? {
        val engine = service.rimeEngine
        val started = android.os.SystemClock.uptimeMillis()
        // 左栏点过读音的（每个字都点过时也全是字母）归 T9InputController：它只按前文重挑，不在这里再查一遍。
        if (!engine.t9LeftPanelIdle()) return null
        while (true) {
            if (service.inputCommands.hasPendingCommands || !engine.isCandidateRevisionCurrent(revision)) return null
            when (engine.t9RefinementState()) {
                2 -> {
                    engine.refineQueuedT9Result(revision)?.let { return it.engineRevision }
                    // 撤回过先算的键时，算好的可能是另一串的：引擎已改要这一串的，接着等。
                    if (engine.t9RefinementState() != 1) return revision
                }
                1 -> Unit
                else -> return revision
            }
            if (android.os.SystemClock.uptimeMillis() - started >= T9_PAUSE_WAIT_MS) return revision
            kotlinx.coroutines.delay(16)
        }
    }

    /** [waitedMs]：算完时排着的键等了多久（空格那一路是空格从头等到尾），见 [OmissionPause.onRefined]。 */
    private fun noteRefined(waiting: Unrefined, elapsedMs: Long, changed: Boolean, waitedMs: Long = elapsedMs, forSpace: Boolean) {
        // 一两毫秒就回来又没改动的，多半是没有真算（正赶上下一个键），不拿它当「不慢了」。
        if (elapsedMs < 0 || (!changed && elapsedMs < 3)) return
        val length = waiting.state.inputText.length
        val now = android.os.SystemClock.uptimeMillis()
        // 停顿整理算到一半按了空格的，等的也是空格。
        val bySpace = forSpace || waitedMs > 0 && now - lastSpaceAt < elapsedMs + SPACE_HOLD_MS
        pauseOf(waiting, bySpace).onRefined(length, elapsedMs, now, waitedMs)
        if (KeyLatencyProbe.enabled) android.util.Log.d(KeyLatencyProbe.TAG, "refine len=$length ms=$elapsedMs changed=$changed waited=$waitedMs")
    }

    /**
     * 空格按下（还没抬手）：最后一个字母刚打完、停顿还没到时，现在就整理，抬手时多半已经算完，不用等。
     * 候选已经看清了的，记下看见的是哪一个：抬手前停顿整理可能刚好换了候选，上屏的仍是按下时看见的。只在主线程调用。
     */
    internal fun onSpaceDown() {
        val now = android.os.SystemClock.uptimeMillis()
        spaceDownAt = now
        lastSpaceAt = now
        val state = service.candidateState.value
        val index = state.spaceCandidateIndex(service.uiState.value.inputProfile)
        seenAtSpaceDown = if (state.isComposing && state.candidates.isNotEmpty() &&
            (index != 0 || shownFrame.wasSeen(state.engineRevision, now))) SpacePick(state, index) else seenBefore(now)
        val waiting = unrefined ?: return
        // 九键（拂动整句）的空格照旧在 [refineT9ForSpace] 里挑，不在按下时先整理。
        if (waiting.t9 || seenAtSpaceDown != null || !withinBudget(waiting, now, forSpace = true)) return
        omissionJob?.cancel()
        launchOmission(waiting, 0L, forSpace = true)
    }

    /** 空格松开或滑走以后，按下时记的就作废（同一次松手里的点击先用掉它）。 */
    internal fun onSpaceReleased() {
        service.mainHandler.post { spaceDownAt = 0L; seenAtSpaceDown = null }
    }

    /** 这次空格是什么时候按下的、按下时看见的是哪个候选（没看清是 null）。只在主线程调用。 */
    internal fun takeSpacePress(now: Long = android.os.SystemClock.uptimeMillis()): SpacePress {
        val down = spaceDownAt.takeIf { it > 0 && now - it in 0..SPACE_HOLD_MS }
        val press = SpacePress(down ?: now, seenAtSpaceDown.takeIf { down != null })
        spaceDownAt = 0L
        seenAtSpaceDown = null
        return press
    }

    /** 看清了首选才按、整理刚好在这之前把它换掉：看见的是换掉之前的那个。 */
    private fun seenBefore(pressedAt: Long): SpacePick? = shownFrame.seenBeforeReplaced(pressedAt)
        ?.takeIf { it.isComposing && it.candidates.isNotEmpty() }
        ?.let { SpacePick(it, it.spaceCandidateIndex(service.uiState.value.inputProfile)) }

    /** 这一版候选在 [pressedAt] 时已经看清了没有。 */
    internal fun wasSeen(state: CandidateState, pressedAt: Long) = shownFrame.wasSeen(state.engineRevision, pressedAt)

    /** 候选栏点击按下的那一刻，若刚在 <250 ms 内被停顿整理顶替了已看清（>=250 ms）的首选，取换掉前看见的那一版。 */
    internal fun candidateSnapshotAtPress(
        global: Boolean,
        current: CandidateState = service.candidateState.value,
        nowMs: Long = android.os.SystemClock.uptimeMillis(),
    ): CandidateState = resolveTappedCandidateSnapshot(current, shownFrame, global, nowMs)

    /**
     * 空格要上屏的那一版候选（[index] 是空格指着的位置）。在按键线程上调用，后面的键都排在它后面。
     *
     * - 刚打完最后一个字母就按空格：候选栏还是没整理过的那一版，人也来不及看，先整理再上屏整理后的首选。
     *   以前直接上屏没整理的首选，打得越快越不准。
     * - 按空格时停顿整理正好在算，或者最后一个字母的结果还没画出来：引擎里的候选已经是新的一版，
     *   以前这次空格会作废，看上去就是「按了空格没反应」。现在按新的一版上屏；人已经看清了旧候选的（[seenAtDown]），
     *   仍然上屏他看见的那个。
     */
    internal suspend fun refineForSpace(shown: CandidateState, index: Int, press: SpacePress): SpacePick {
        val engine = service.rimeEngine
        // 下一个字母已经按下、先算着的话撤回去：它排在这次空格后面，抬手时会重算。
        val input = engine.settleForCommit()
        if (input.isNullOrEmpty()) {
            // 连按两下空格：第一下已经上屏，九键抬手时记的还是上屏前的候选，这一下是普通的空格。
            val now = service.candidateState.value
            return if (shown.isComposing && !now.isComposing && service.t9PartialSegments.isEmpty()) SpacePick(now, 0)
                else SpacePick(shown, index)
        }
        fun reaches(state: CandidateState) = engine.isCandidateRevisionCurrent(state.engineRevision) ||
            engine.refinedRevision(state.engineRevision) != null
        val seen = press.seen?.takeIf { reaches(it.state) }
            ?: SpacePick(shown, index).takeIf { reaches(shown) && (index != 0 || wasSeen(shown, press.at)) }
            ?: seenBefore(press.at)?.takeIf { it.state.sameKeysAs(shown) && reaches(it.state) }
        if (seen != null) {
            if (engine.isCandidateRevisionCurrent(seen.state.engineRevision)) return seen
            if (!service.refreshComposition()) return seen
            // 整理多半只在原来的候选前面加新的；偶尔旧首选整句被换掉、不在这一页了（模拟器里 14 键「取景点」换成「去景点」），
            // 看见的是整句就照它的文字上屏，不是整句的上屏新首选。不吞空格。
            val latest = service.candidateState.value
            seen.state.rowIn(latest, seen.index)?.let { return SpacePick(latest, it) }
            // 九键先选好的前半句只记在 t9PartialSegments 里，还没进输入框，和选候选上屏时一样接在前面。
            return SpacePick(latest, 0, text = seen.state.wholeSentenceAt(seen.index)?.let { sentence ->
                if (!isT9Schema(service.uiState.value.currentSchemaId)) sentence
                else service.t9PartialSegments.joinToString("") { it.text } + sentence
            })
        }
        var state = shown
        if (!engine.isCandidateRevisionCurrent(state.engineRevision)) {
            if (!service.refreshComposition()) return SpacePick(shown, index)
            state = service.candidateState.value
        }
        val revision = state.engineRevision
        if (isT9Schema(service.uiState.value.currentSchemaId)) {
            // 拂动整句等着的停顿整理不再做：空格这一步自己挑，上屏以后它已经过时。
            withContext(Dispatchers.Main) {
                if (unrefined?.t9 == true || t9Refining != null) { unrefined = null; omissionJob?.cancel() }
            }
            refineT9ForSpace(revision)
        } else {
            val session = service.uiState.value.inputSessionId
            val waiting = withContext(Dispatchers.Main) {
                unrefined?.takeIf {
                    it.session == session && it.state.engineRevision == revision &&
                        withinBudget(it, android.os.SystemClock.uptimeMillis(), forSpace = true)
                }?.also { unrefined = null; omissionJob?.cancel() }
            }
            if (waiting != null) {
                val started = android.os.SystemClock.uptimeMillis()
                val changed = refine(waiting, awaited = true)
                val elapsedMs = android.os.SystemClock.uptimeMillis() - started
                withContext(Dispatchers.Main) {
                    noteRefined(waiting, elapsedMs, changed, forSpace = true)
                    if (changed) omissionRevision = revision + 1
                }
            }
        }
        if (!engine.isCandidateRevisionCurrent(revision) && service.refreshComposition()) state = service.candidateState.value
        return SpacePick(state, 0)
    }

    /**
     * 九键的整句重排在后台线程算，通常打完最后一键几十毫秒内就好；最多等 [T9_SPACE_WAIT_MS]，等满过一次就有一阵不再等。
     * 停顿时还会再查一遍漏键、按错的读法，那一步只往第三位以后加候选，空格用不上，这里不做。
     * 打的是一个词时，按前面的字重挑一次首选（几毫秒）。
     */
    private suspend fun refineT9ForSpace(revision: Long) {
        service.rimeEngine.refineWords(refineT9Sentences(revision))
    }

    /** 返回整理后的版本；没有整理是 [revision] 自己。 */
    private suspend fun refineT9Sentences(revision: Long): Long {
        val engine = service.rimeEngine
        val started = android.os.SystemClock.uptimeMillis()
        val deadline = if (started - t9SlowAt < T9_SLOW_MS) started else started + t9SpaceWaitMs
        while (true) {
            when (engine.t9RefinementState()) {
                // 撤回过先算的键时，算好的可能是另一串数字的：这时没有改动，引擎已改要这一串的，接着等。
                2 -> {
                    val ranked = engine.refineQueuedT9Result(revision, awaited = true)
                    if (ranked != null) return ranked.engineRevision
                    if (engine.t9RefinementState() != 1) return revision
                }
                1 -> Unit
                else -> return revision
            }
            if (android.os.SystemClock.uptimeMillis() >= deadline) {
                // 三十来个字以上的本来就要算久一点，不因为它让后面的短句也不等。
                if (deadline > started && service.candidateState.value.inputText.length <= T9_LONG_KEYS)
                    t9SlowAt = android.os.SystemClock.uptimeMillis()
                return revision
            }
            kotlinx.coroutines.delay(5)
        }
    }

    private companion object {
        const val SPACE_HOLD_MS = 600L
        const val PICKED_DELAY_MS = 30L
        const val T9_SPACE_WAIT_MS = 100L
        const val T9_SLOW_MS = 60_000L
        const val T9_LONG_KEYS = 100
        /** 停一下以后等九键整句打分最多多久，和 T9InputController 一样。 */
        const val T9_PAUSE_WAIT_MS = 4_000L
    }

    private var wordsFixJob: kotlinx.coroutines.Job? = null

    /**
     * 英文单词方案（Rime cyime_english）：补全按前一个词排、打的不是词时首选后面给改正词，规矩见 [EnglishWordsCandidates]，
     * 纠错和前后词表与直接上屏的英文同一份（AssociationService）。在后台算，算完候选栏还是这一帧才换。
     */
    private fun scheduleWordsFixes(input: String, asciiMode: Boolean, hasPrevPage: Boolean) {
        wordsFixJob?.cancel()
        val ui = service.uiState.value
        if (asciiMode || hasPrevPage || ui.currentSchemaId != com.kingzcheung.xime.settings.InputModes.ENGLISH_WORDS ||
            ui.inputTarget.isInternal) return
        val shown = service.candidateState.value
        val words = shown.candidates
        val plan = EnglishWordsCandidates.plan(input, words, shown.learnedCandidates)?.takeIf { it.needsWork } ?: return
        val session = ui.inputSessionId
        wordsFixJob = service.serviceScope.launch(Dispatchers.Default) {
            var previousRead = false
            var previous: String? = null
            suspend fun previousWord(): String? {
                if (!previousRead) {
                    previous = withContext(Dispatchers.Main) {
                        val before = service.currentInputConnection
                            ?.getTextBeforeCursor(EnglishPreviousWord.SPAN + input.length, 0)?.toString().orEmpty()
                        // 组字区在输入框里时光标前带着正在打的字母。
                        EnglishPreviousWord.before(before, input) ?: EnglishPreviousWord.before(before, "")
                    }
                    previousRead = true
                }
                return previous
            }
            val fixes = if (plan.typedIsWord) emptyList() else com.kingzcheung.xime.association.AssociationService.englishWordFixes(
                service, input, com.kingzcheung.xime.association.TypoCorrection.LIMIT) { previousWord() }
            val costs = if (plan.movable.size < 2) null else com.kingzcheung.xime.association.AssociationService.englishContextCosts(
                service, previousWord(), plan.movable.map { words[it] })
            val order = EnglishWordsCandidates.order(words.size, plan.movable, costs)
            withContext(Dispatchers.Main) {
                val now = service.candidateState.value
                if (service.uiState.value.inputSessionId != session || now.engineRevision != shown.engineRevision ||
                    now.inputText != input || now.candidates != words) return@withContext
                val rows = EnglishWordsCandidates.apply(words, now.candidateComments, now.candidateActions, order, fixes)
                    ?: return@withContext
                service.candidateState.value = now.copy(
                    candidates = rows.texts, candidateComments = rows.comments, candidateActions = rows.actions)
            }
        }
    }

    internal fun applyComposition(
        composition: com.kingzcheung.xime.rime.RimeComposition,
        pluginActions: List<CandidateAction> = emptyList(),
        t9PluginInjections: List<T9CandidateInjection> = emptyList(),
        viaT9Controller: Boolean = false,
    ) {
        if (suppressFieldComposition()) return
        val inputText = composition.input
        val codeInInputBox = TerminalEditor.inputTextLocation(service) == SettingsPreferences.INPUT_TEXT_INPUT_BOX
        // 日语罗马音显示归一化：末尾未拼完的字母按按下的键显示（与 updateUIWithResult 同一出口规则）
        val preeditText = service.japaneseInputController.normalizePreedit(inputText, composition.preedit)
        val candidatesWithComments = composition.candidates.toList()
        val isAsciiMode = composition.isAsciiMode
        val hasNextPage = composition.hasNextPage
        val hasPrevPage = composition.hasPrevPage

        val pendingEnglish = service.candidateState.value.pendingEnglishText

        val bar = filterBarCandidates(candidatesWithComments.toList(), pluginActions, isAsciiMode)
        val filteredTexts = bar.texts
        val filteredComments = bar.comments

        val isT9Schema = isT9Schema(service.uiState.value.currentSchemaId)
        // T9 候选词过滤：根据左侧选择历史过滤不匹配的候选词
        val (t9FilteredTexts, t9FilteredComments) = if (isT9Schema) {
            service.keyboardCallbacks?.onFilterT9Candidates?.invoke(filteredTexts, filteredComments)
                ?: (filteredTexts to filteredComments)
        } else {
            filteredTexts to filteredComments
        }
        var displayText: String
        val displayCandidates: List<String>
        val displayComments: List<String>
        val isComposing: Boolean
        var t9CandidateActions: List<CandidateAction> = emptyList()
        if (isT9Schema) {
            // 显示当前帧的拼音；尚未转换的按键也保留，不能让新增或删除后仍挂着上一帧。
            val ui = service.uiState.value
            val owner = ui.inputSessionId to ui.currentSchemaId
            val previous = service.candidateState.value
            val rawPreedit = com.kingzcheung.xime.rime.t9RawPreedit(preeditText, inputText,
                previous.preeditText, previous.isComposing, t9PreeditOwner == owner)
            t9PreeditOwner = if (inputText.isEmpty()) null else owner
            if (inputText.isNotEmpty() && preeditText.any { it.isDigit() }) t9DigitPreeditLog.note(
                inputText.length, preeditText.count { it.isDigit() }, candidatesWithComments.size,
                candidatesWithComments.firstOrNull()?.comment?.count { it != ' ' && it != '\'' } ?: 0,
                rawPreedit.isNotEmpty())
            FileLogger.i(XimeInputMethodService.TAG) {
                "T9 display: enginePreedit='$preeditText' rawPreedit='$rawPreedit' input='$inputText' partials=${service.t9PartialSegments.size}"
            }
            // preedit 转换由 C++ t9_filter 完成，Kotlin 侧直接使用引擎输出的 preedit
            val display = buildT9DisplayState(
                service.t9PartialSegments.map { it.text }, rawPreedit, inputText, t9FilteredTexts, t9FilteredComments
            )
            displayText = display.displayText
            // T9 插件候选按引擎锚点插入（transformForT9 已把插件输出顺序折叠为
            // anchorEngineIndex；编码命中→锚 0→第二候选位，内容命中→跟随对应候选；
            // 无锚点追加末尾）。引擎段 actions 用平行 index 引用（T9 点击走引擎分支，
            // 不实际消费 engineIndex，仅用于插件候选分流）
            val baseCands = display.displayCandidates
            val baseComments = display.displayComments
            val byAnchor = t9PluginInjections.filter { it.contactName == null && it.glideInput == null }.groupBy { it.anchorEngineIndex }
            val mergedCands = ArrayList<String>(baseCands.size + t9PluginInjections.size)
            val mergedComments = ArrayList<String>(mergedCands.size)
            val mergedActions = ArrayList<CandidateAction>(mergedCands.size)
            byAnchor[null]?.filter { it.panelCommit }?.forEach { inj ->
                mergedCands.add(inj.snapshot.text)
                mergedComments.add(inj.snapshot.comment)
                mergedActions.add(CandidateAction.plugin(inj.snapshot.text, true))
            }
            val t9KeepBarActions = service.t9PartialSegments.isEmpty() &&
                t9FilteredTexts.size == bar.texts.size && baseCands.size == bar.actions.size
            for ((idx, cand) in baseCands.withIndex()) {
                byAnchor[idx]?.forEach { inj ->
                    mergedCands.add(inj.snapshot.text)
                    mergedComments.add(inj.snapshot.comment)
                    mergedActions.add(CandidateAction.plugin(inj.snapshot.text, inj.panelCommit))
                }
                mergedCands.add(cand)
                mergedComments.add(baseComments.getOrElse(idx) { "" })
                mergedActions.add(if (t9KeepBarActions) bar.actions[idx] else CandidateAction.engine(idx))
            }
            byAnchor[null]?.filterNot { it.panelCommit }?.forEach { inj ->
                mergedCands.add(inj.snapshot.text)
                mergedComments.add(inj.snapshot.comment)
                mergedActions.add(CandidateAction.plugin(inj.snapshot.text, inj.panelCommit))
            }
            // 九键滑行的备选（#214）：插在首选之后；已经分段上屏了一部分时不给（这一笔已不是整个组合）。
            if (service.t9PartialSegments.isEmpty() && mergedCands.isNotEmpty()) {
                val glide = t9PluginInjections.filter { it.glideInput != null && it.snapshot.text !in mergedCands }
                glide.forEachIndexed { i, inj ->
                    mergedCands.add(1 + i, inj.snapshot.text)
                    mergedComments.add(1 + i, inj.snapshot.comment)
                    mergedActions.add(1 + i, CandidateAction.glide(inj.snapshot.text, inj.glideInput!!))
                }
            }
            // 通讯录的人名（不学习）：已经分段上屏了一部分时不给，免得只上屏名字丢了前面的字。
            val contacts = if (service.t9PartialSegments.isNotEmpty()) emptyList() else t9PluginInjections.mapNotNull { inj ->
                inj.contactName?.let { com.kingzcheung.xime.contacts.ContactItem(inj.snapshot.text, inj.snapshot.comment) }
            }
            val rows = com.kingzcheung.xime.contacts.ContactCandidates.merge(
                com.kingzcheung.xime.contacts.CandidateRows(mergedCands, mergedComments, mergedActions), contacts,
            )
            displayCandidates = rows.texts
            displayComments = rows.comments
            isComposing = display.isComposing
            t9CandidateActions = rows.actions
        } else {
            // 非 T9 方案：preeditText 用引擎回显（带音节分隔符，如全拼 ni'hao）供候选栏展示；
            // inputText 保留原始键入串（无分隔）——空格/切模式等提交路径会把它直接上屏，
            // 不能混入回显字符。历史上曾整体用 input 规避自装双拼插件的展开编码显示，
            // 代价是全拼丢失分隔符；现仅显示层恢复 librime 标准回显。
            displayText = if (preeditText.isNotEmpty()) preeditText else inputText
            displayCandidates = filteredTexts
            displayComments = filteredComments
            isComposing = inputText.isNotEmpty()
        }

        displayText = com.kingzcheung.xime.rime.editablePreeditText(
            displayText,
            service.uiState.value.currentSchemaId,
            isAsciiMode,
            inputText,
            apostropheSeparator = SettingsPreferences.preeditApostropheSeparator(service),
        )
        // 用户开始实际输入时，清除候选栏中残留的 inline suggestions
        if (displayText.isNotEmpty() || displayCandidates.isNotEmpty()) {
            service.dismissInlineSuggestions()
        }

        engineInput = inputText
        service.candidateState.value = service.candidateState.value.copy(
            traceEventId = composition.traceEventId,
            engineRevision = composition.engineRevision,
            // T9 保持合成显示态同源；非 T9 仅显示层用 preedit 回显，inputText 保留原始键入串
            inputText = if (isT9Schema) displayText else inputText,
            engineInput = inputText,
            preeditText = displayText,
            candidates = displayCandidates,
            candidateComments = displayComments,
            learnedCandidates = candidatesWithComments.filter { it.learned }.mapTo(HashSet()) { it.text },
            correctedCandidates = candidatesWithComments.filter { it.correction.isNotEmpty() }.associate { it.text to it.correction },
            isComposing = isComposing,
            // 刚打 @ 给的邮箱后缀（默认关）不是英文补全，跟着这次刷新留着。
            associationCandidates = if ((isAsciiMode || !service.isChineseMode) && pendingEnglish.isEmpty() &&
                !EmailSuffixes.isSuggestionList(service.candidateState.value.associationCandidates)) emptyList()
                else service.candidateState.value.associationCandidates,
            isShowingRecentClipboard = false,
            hasNextPage = hasNextPage,
            hasPrevPage = hasPrevPage,
            hasExpandedExtras = bar.hasExpandedExtras,
            // 候选词变换映射（全键盘 pluginActions / T9 平行 actions；过滤仅展开项后保留真实引擎序号）
            candidateActions = if (isT9Schema) t9CandidateActions else bar.actions
        )
        if (isAsciiMode != service.uiState.value.isAsciiMode) {
            FileLogger.i(XimeInputMethodService.TAG, "applyComposition: ascii ${service.uiState.value.isAsciiMode}->$isAsciiMode")
        }
        scheduleWordsFixes(inputText, isAsciiMode, hasPrevPage)
        // 展开态时刷新跨页全量候选并重置页码（编码已变化）
        scheduleOmission(isAsciiMode, viaT9Controller)
        service.refreshExpandedCandidates()
        // composing 快照 → 插件（input_changed 事件；T9 与候选栏同源显示态）
        service.pluginEvents.dispatchInputChanged(if (isT9Schema) displayText else inputText)

        if (pendingEnglish.isNotEmpty() && !service.isSecretEditor() && service.supportsEnglishCandidateReplace() &&
            !EmailSuffixes.isSuggestionList(service.candidateState.value.associationCandidates)) {
            service.keyRouter.requestEnglishCompletions(service.candidateState.value)
        }

        if (codeInInputBox && !service.uiState.value.toolPanelInputFocused) {
            val ic = service.currentInputConnection
            if (isComposing && displayText.isNotEmpty()) {
                showInputBoxComposition(ic, displayText)
            } else {
                service.endComposingInputBox()
            }
        }
    }

    /** 九键「下一项」换了高亮：输入框模式里的编码跟着换成高亮候选的拼音。 */
    internal fun refreshInputBoxComposition() {
        if (TerminalEditor.inputTextLocation(service) != SettingsPreferences.INPUT_TEXT_INPUT_BOX ||
            service.uiState.value.toolPanelInputFocused) return
        val state = service.candidateState.value
        val text = state.shownPreedit(
            service.uiState.value.inputProfile,
            SettingsPreferences.preeditApostropheSeparator(service),
        )
        if (state.isComposing && text.isNotEmpty()) showInputBoxComposition(service.currentInputConnection, text)
    }

    /** 在输入框模式向编辑器写入编码文本。 */
    private fun showInputBoxComposition(ic: android.view.inputmethod.InputConnection?, displayText: String) {
        // Android may detach the editor while a queued candidate snapshot is being delivered.
        if (ic == null) return
        // Typing into the keyboard's own field (clipboard search, tool panel, quick send): the pinyin
        // belongs there, never in the app behind it. 26-key search wrote it into the app's field and it
        // stayed after search closed (10-30 device check); all three callers pass through here.
        if (service.uiState.value.inputTarget.isInternal) return
        // 日语光标在读音中间：竖线不写进输入框，输入框的光标放在那里（11-05 用户反馈）。
        val caret = displayText.indexOf(PREEDIT_CARET)
        if (caret >= 0 && service.uiState.value.inputProfile.capabilities.japaneseConversion) {
            showInputBoxCompositionWithCaret(ic, displayText.removeRange(caret, caret + 1), caret)
            return
        }
        if (service.keepInlineEditCaret(displayText)) return
        // 第二参数为 1：光标相对编码起始偏移 1 个字符，使光标落在编码末尾，
        // 避免传 displayText.length 时被 AOSP 钳制到整段文本末尾（光标跑到最右边）。
        // 标记输入框存在 composing 区域：endComposingInputBox 仅在此标记下执行 setComposingText("") 清空，
        // 否则该调用会在光标处插入空串，光标处有选中文字时等于删除选区。
        ic.beginBatchEdit()
        try {
            if (ic.setComposingText(displayText, 1)) service.markInputBoxComposing(displayText)
        } finally {
            ic.endBatchEdit()
        }
    }

    /** 写读音后把输入框光标挪到读音里第 [caret] 个字后面（setComposingText 只能把光标放在两头）；放进同一批编辑避免光标在末尾闪一下。 */
    private fun showInputBoxCompositionWithCaret(ic: android.view.inputmethod.InputConnection, text: String, caret: Int) {
        ic.beginBatchEdit()
        try {
            if (!ic.setComposingText(text, 1)) return
            service.markInputBoxComposing(text)
            val value = runCatching { ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) }.getOrNull() ?: return
            if (value.startOffset < 0 || value.selectionStart != value.selectionEnd) return
            val position = value.startOffset + value.selectionStart - (text.length - caret)
            if (position >= 0 && ic.setSelection(position, position)) service.moveInlineCompositionCaret(caret)
        } finally {
            ic.endBatchEdit()
        }
    }

    internal fun updateUIWithResult(
        result: com.kingzcheung.xime.rime.RimeProcessResult,
        pluginActions: List<CandidateAction> = emptyList(),
        updateInputBoxComposition: Boolean = true,
    ) {
        if (suppressFieldComposition()) return
        val isAsciiMode = result.isAsciiMode
        val candidatesWithComments = result.candidates
        // 日语罗马音显示归一化：末尾未拼完的字母按按下的键显示（引擎回显会给 っ / ん），
        // 与退格单位同源。放在出口而不是按键路径，刷新（updateUI/applyComposition）才不打回原回显。
        val preeditText = service.japaneseInputController.normalizePreedit(result.inputText, result.preeditText)

        val pendingEnglish = service.candidateState.value.pendingEnglishText

        val bar = filterBarCandidates(candidatesWithComments.toList(), pluginActions, isAsciiMode)
        val filteredTexts = bar.texts
        val filteredComments = bar.comments

        // 非 T9 方案（如双拼）使用原始输入文本显示，
        // 避免显示 rime speller 展开后的编码（如双拼 i → ch）
        val isT9Schema = isT9Schema(service.uiState.value.currentSchemaId)
        // T9 候选词过滤：根据左侧选择历史（全拼/简拼）过滤不匹配的候选词
        val (t9FilteredTexts, t9FilteredComments) = if (isT9Schema) {
            service.keyboardCallbacks?.onFilterT9Candidates?.invoke(filteredTexts, filteredComments)
                ?: (filteredTexts to filteredComments)
        } else {
            filteredTexts to filteredComments
        }
        var displayText: String
        val displayCandidates: List<String>
        val displayComments: List<String>
        val isComposing: Boolean
        if (isT9Schema) {
            // 只用当前帧，退格或分词后不能把上一次的分隔符带回来。
            val rawPreedit = if (result.inputText.isEmpty()) "" else preeditText.ifEmpty { result.inputText }
            val display = buildT9DisplayState(
                service.t9PartialSegments.map { it.text }, rawPreedit, result.inputText, t9FilteredTexts, t9FilteredComments
            )
            displayText = display.displayText
            displayCandidates = display.displayCandidates
            displayComments = display.displayComments
            isComposing = display.isComposing
        } else {
            // 非 T9 方案：preeditText 用引擎回显（带音节分隔符，如全拼 ni'hao），空则回退 input；
            // inputText 保留原始键入串供提交路径直接上屏（见 applyComposition 注释）。
            displayText = if (preeditText.isNotEmpty()) preeditText else result.inputText
            displayCandidates = filteredTexts
            displayComments = filteredComments
            isComposing = result.inputText.isNotEmpty()
        }

        displayText = com.kingzcheung.xime.rime.editablePreeditText(
            displayText,
            service.uiState.value.currentSchemaId,
            isAsciiMode,
            result.inputText,
            apostropheSeparator = SettingsPreferences.preeditApostropheSeparator(service),
        )
        // 用户开始实际输入时，清除候选栏中残留的 inline suggestions
        if (displayText.isNotEmpty() || displayCandidates.isNotEmpty()) {
            service.dismissInlineSuggestions()
        }

        engineInput = result.inputText
        service.candidateState.value = service.candidateState.value.copy(
            engineRevision = result.engineRevision,
            inputText = if (isT9Schema) displayText else result.inputText,
            engineInput = result.inputText,
            preeditText = displayText,
            candidates = displayCandidates,
            candidateComments = displayComments,
            learnedCandidates = candidatesWithComments.filter { it.learned }.mapTo(HashSet()) { it.text },
            correctedCandidates = candidatesWithComments.filter { it.correction.isNotEmpty() }.associate { it.text to it.correction },
            isComposing = isComposing,
            // 刚打 @ 给的邮箱后缀（默认关）不是英文补全，跟着这次刷新留着。
            associationCandidates = if ((isAsciiMode || !service.isChineseMode) && pendingEnglish.isEmpty() &&
                !EmailSuffixes.isSuggestionList(service.candidateState.value.associationCandidates)) emptyList()
                else service.candidateState.value.associationCandidates,
            isShowingRecentClipboard = false,
            hasNextPage = result.hasNextPage,
            hasPrevPage = result.hasPrevPage,
            hasExpandedExtras = bar.hasExpandedExtras,
            // 候选词变换映射（过滤仅展开项后保留真实引擎序号；T9 无分段且未裁切时同样保留）
            candidateActions = if (isT9Schema) {
                if (service.t9PartialSegments.isEmpty() && t9FilteredTexts.size == bar.texts.size &&
                    displayCandidates.size == bar.actions.size) bar.actions else emptyList()
            } else bar.actions
        )
        service.uiState.value = service.uiState.value.copy(isAsciiMode = isAsciiMode)
        scheduleWordsFixes(result.inputText, isAsciiMode, result.hasPrevPage)
        // 展开态时刷新跨页全量候选并重置页码（编码已变化）
        scheduleOmission(isAsciiMode)
        service.refreshExpandedCandidates()
        // 候选展开页：编码删空（候选与联想均空）时自动收起，不留空页
        service.maybeCollapseCandidatePage()
        // composing 快照 → 插件（input_changed 事件；空编码表示本轮输入结束）
        service.pluginEvents.dispatchInputChanged(if (isT9Schema) displayText else result.inputText)

        if (pendingEnglish.isNotEmpty() && !service.isSecretEditor() && service.supportsEnglishCandidateReplace() &&
            !EmailSuffixes.isSuggestionList(service.candidateState.value.associationCandidates)) {
            service.keyRouter.requestEnglishCompletions(service.candidateState.value)
        }

        // 在键盘自己的输入栏里打字（翻译栏等）：编码在栏里，不去动应用输入框（翻译栏写在那里的译文是组合区，
        // 这里收尾会把它定下来，下一次译文就接在后面了）。
        if (updateInputBoxComposition && !service.uiState.value.toolPanelInputFocused &&
            TerminalEditor.inputTextLocation(service) == SettingsPreferences.INPUT_TEXT_INPUT_BOX) {
            val ic = service.currentInputConnection
            if (isComposing && displayText.isNotEmpty()) {
                showInputBoxComposition(ic, displayText)
            } else {
                service.endComposingInputBox()
            }
        }
    }

    private val schemaRefreshRevision = java.util.concurrent.atomic.AtomicLong()

    internal fun updateSchemaName() {
        val revision = schemaRefreshRevision.incrementAndGet()
        val context = service
        service.serviceScope.launch(Dispatchers.IO) {
            val page = service.keyboardViewModel.page.value
            val isHandwritingMode = (page.underlyingPage() as? com.kingzcheung.xime.keyboard.KeyboardPage.Main)?.type == com.kingzcheung.xime.keyboard.MainType.HANDWRITING
            val engineSchemaId = service.rimeEngine.getCurrentSchema()
            // session 未就绪时 getCurrentSchema() 返回空串：用持久化方案兜底，
            // 避免空值覆盖已正确的 currentSchemaId/schemaName 导致键盘退化为全键盘
            val currentSchemaId = when {
                // 引擎已切到非手写方案时以引擎为准：键盘若仍停留手写页（部署期间
                // fallback 的残留），钉死 handwriting 会让 UI 与引擎永久脱节，
                // 表现为选完方案后键盘卡在手写页
                engineSchemaId.isNotEmpty() && !isHandwritingSchema(engineSchemaId) -> engineSchemaId
                // 手写页在态时报告当前持久化的手写方案 id（内置为 handwriting，
                // 第三方手写方案报告其自身 id，方案名/图标显示才正确）
                isHandwritingMode -> SettingsPreferences.getCurrentSchema(context)
                    .takeIf { isHandwritingSchema(it) } ?: HANDWRITING_SCHEMA_ID
                engineSchemaId.isNotEmpty() -> engineSchemaId
                else -> SettingsPreferences.getCurrentSchema(context)
            }
            val name = SchemaManager.getSchemaDisplayName(context, currentSchemaId)

            val schemas = SchemaManager.keyboardMenuSchemas(context)

            withContext(Dispatchers.Main) {
                if (revision != schemaRefreshRevision.get()) return@withContext
                service.uiState.value = service.uiState.value.copy(
                    schemaName = name ?: currentSchemaId,
                    currentSchemaId = currentSchemaId,
                    schemas = schemas
                )
                refreshSchemaSwitches()
            }
        }
    }

    /** 读取当前引擎方案 `switches` 的实际取值，组装成菜单栏可展示的状态。 */
    private fun loadSchemaSwitches(schemaId: String): List<com.kingzcheung.xime.viewmodel.SchemaSwitchUiState> {
        if (schemaId.isEmpty()) return emptyList()
        val defs = SchemaManager.getSchemaSwitches(service, schemaId)
        // 不能取英文态下恒为半角的值：切回中文不会重新读取，角标就会显示半角而实际上屏全角。
        val fullPunctuation = service.textCommit.punctuationWidthChoice()
        // 全角/半角是标点宽度的唯一入口：方案里的 full_shape / half_shape / ascii_punct
        //（含 options 选项组）不再作为独立菜单项重复列出；引擎选项改由 applyPunctuationWidth 同步。
        val switches = defs.filterNot { isPunctuationWidthSwitch(it) }.map { def ->
            val index = when {
                def.name.isNotEmpty() && def.states.isNotEmpty() ->
                    if (service.rimeEngine.getOption(def.name)) minOf(1, def.states.size - 1) else 0
                def.options.isNotEmpty() -> {
                    val active = def.options.indexOfFirst { service.rimeEngine.getOption(it) }
                    if (active < 0) 0 else active
                }
                else -> 0
            }
            com.kingzcheung.xime.viewmodel.SchemaSwitchUiState(
                name = def.name,
                options = def.options,
                states = def.states,
                abbrev = def.abbrev,
                currentIndex = index
            )
        }
        val widthSwitch = com.kingzcheung.xime.viewmodel.SchemaSwitchUiState(
            name = "full_shape", states = listOf("半角", "全角"), currentIndex = if (fullPunctuation) 1 else 0)
        // 把「全角/半角」放在简繁/中英等模式切换后面、功能开关之前，避免夹在末尾显得零散。
        val anchor = switches.indexOfLast {
            it.name in setOf("ascii_mode", "traditionalization", "simplification", "zh_trad", "zh_tw")
        }
        return if (anchor >= 0) {
            switches.take(anchor + 1) + widthSwitch + switches.drop(anchor + 1)
        } else {
            switches + widthSwitch
        }
    }

    /** 在引擎线程上刷新菜单栏方案开关状态。 */
    internal fun refreshSchemaSwitches() {
        service.serviceScope.launch(service.keyProcessingDispatcher) {
            val schemaId = service.rimeEngine.getCurrentSchema()
            val switches = loadSchemaSwitches(schemaId)
            withContext(Dispatchers.Main) {
                service.uiState.value = service.uiState.value.copy(schemaSwitches = switches)
            }
        }
    }

    /** Share the punctuation preference and serialize the shortcut with typed keys. */
    internal fun togglePunctuationWidth(notifyAscii: Boolean = false) {
        service.keyRouter.postRimeJob {
            if (service.uiState.value.isAsciiMode) {
                if (notifyAscii) withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(service, "英文模式使用半角标点", android.widget.Toast.LENGTH_SHORT).show()
                }
                return@postRimeJob
            }
            val full = !service.textCommit.isFullWidthPunctuation()
            SettingsPreferences.setPunctuationFullWidth(service, full)
            applyPunctuationWidth(asciiMode = false)
            service.updateUI()
            refreshSchemaSwitches()
        }
    }

    /** 菜单栏 / 方案选单开关点击：切换引擎选项、同步对应设置项并刷新状态。 */
    internal fun toggleSchemaSwitch(sw: com.kingzcheung.xime.viewmodel.SchemaSwitchUiState) {
        if (sw.name == "full_shape" || sw.name == "ascii_punct") { togglePunctuationWidth(); return }
        // 排进按键队列：切中英文要先把没上屏的编码交出去，只有队列里的动作知道交给哪个输入框。
        // 以前直接在引擎线程上跑，打到一半点「中文／西文」会抛异常，键盘退出。
        service.keyRouter.postRimeJob {
            if (sw.name == "ascii_mode") {
                service.schemaController.switchInputMethod()
            } else if (sw.name.isNotEmpty()) {
                val newValue = !service.rimeEngine.getOption(sw.name)
                service.rimeEngine.setOption(sw.name, newValue)
                persistSchemaOption(sw.name, newValue)
                syncSettingPreferenceForSwitch(sw.name, newValue)
                applyCandidateOptions(persist = false)
                withContext(Dispatchers.Main) { service.keyRouter.refreshRemadeMenu() }
            } else if (sw.options.isNotEmpty()) {
                val nextIndex = (sw.currentIndex + 1) % sw.options.size
                sw.options.forEachIndexed { i, opt ->
                    val enabled = i == nextIndex
                    service.rimeEngine.setOption(opt, enabled)
                    persistSchemaOption(opt, enabled)
                    syncSettingPreferenceForSwitch(opt, enabled)
                }
                applyCandidateOptions(persist = false)
                withContext(Dispatchers.Main) { service.keyRouter.refreshRemadeMenu() }
            }
            refreshSchemaSwitches()
        }
    }

    /**
     * 方案选单切换与设置页联动的开关（繁体输出、候选表情等）时，同步写回设置页偏好，
     * 避免下一次按键时 [applyCandidateOptions] 用设置页旧值把刚刚在选单里切好的状态覆盖回去。
     */
    private fun syncSettingPreferenceForSwitch(optionName: String, value: Boolean) {
        val prefs = SettingsPreferences.getPrefsPublic(service)
        val scheme = service.uiState.value.inputProfile.scheme
        when {
            optionName == "traditionalization" ->
                prefs.edit().putBoolean(KeyboardInputPreferences.TRADITIONAL_OUTPUT_KEY, value).apply()
            optionName == "simplification" && scheme == InputScheme.CANGJIE ->
                prefs.edit().putBoolean(KeyboardInputPreferences.TRADITIONAL_OUTPUT_KEY, !value).apply()
            optionName == "emoji" ->
                prefs.edit().putBoolean(KeyboardInputPreferences.CANDIDATE_EMOJI_KEY, value).apply()
        }
    }

    /**
     * 把用户持久化的标点宽度选择写回引擎选项，让菜单/键面显示与实际输出同源。
     *
     * 全角/半角只作用于中文与日文：英文（ASCII）模式固定半角，只清掉全角字符输出
     * （ascii_punct 在英文态由 ascii_composer 接管，不动它，退出英文后中文标点不会被改写）。
     * 用户从未选择过宽度时界面按全角显示，引擎也清掉 ascii_punct 和它对齐：雾凇的 ascii_punct 会存进用户目录，
     * 笔画等方案不在开方案时复位，英文态留下的半角会一直带到中文里（#460）。
     *
     * @param asciiMode 权威的中英状态，由调用方给出；不要读 uiState，切换方案/退出英文时
     *   uiState 尚未同步，会误判成英文而把中文键盘按半角处理。
     */
    internal fun applyPunctuationWidth(asciiMode: Boolean) {
        // 中文的全角只管标点：候选里的英文、数字和空格照候选栏显示的半角上屏（GitHub 不会变成 ＧｉｔＨｕｂ）。
        // 日文的全角英数是常用写法，仍由引擎整段转成全角。
        val language = InputLanguage.forSchema(service.rimeEngine.getCurrentSchema())
        val japanese = language == InputLanguage.JAPANESE
        service.rimeEngine.setOption(FULL_SHAPE_ASCII_OPTION, japanese)
        // 英文单词方案不开 ascii 也是英文：和英文模式一样固定半角，不随中文的全角选择。
        if (asciiMode || language == InputLanguage.ENGLISH) {
            service.rimeEngine.setOption("full_shape", false)
            return
        }
        if (!SettingsPreferences.hasPunctuationFullWidth(service)) {
            service.rimeEngine.setOption("ascii_punct", false)
            return
        }
        val full = SettingsPreferences.punctuationFullWidth(service, true)
        service.rimeEngine.setOption("ascii_punct", !full)
        service.rimeEngine.setOption("full_shape", full)
    }

    /**
     * 设置页里直接改 Rime 候选的开关写进引擎，按键路径、打开输入框和设置监听共用一处，设置是唯一来源：
     * 中英混输、繁体输出（雾凇系方案是 traditionalization；仓颉码表是繁体，反过来用 simplification）、
     * 时间日期候选（选项是反的）、候选里显示表情、打符号名出符号、希腊字母、生僻字。只在值不同时写，返回是否有改动。
     * [persist] 时把方案开关 traditionalization、emoji 同步进 user.yaml：librime 自己重建会话时按
     * switcher/save_options 从那里恢复，旧值不能再盖过设置。按键路径不写文件。
     */
    internal fun applyCandidateOptions(
        scheme: InputScheme = service.uiState.value.inputProfile.scheme,
        persist: Boolean = false,
    ): Boolean {
        if (!RimeEngine.isInitialized()) return false
        val prefs = SettingsPreferences.getPrefsPublic(service)
        val traditional = prefs.getBoolean(KeyboardInputPreferences.TRADITIONAL_OUTPUT_KEY, false)
        // 繁体输出时学词、减学习按简体对词条（#698）。只对词库是简体、靠 traditionalization 显示繁体的中文方案：
        // 仓颉、注音码表本身是繁体，日语等其他语言和自定义编码的词库不一定是简体，都不转。
        val traditionalChinese = traditional &&
            service.uiState.value.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE
        service.rimeEngine.learnAsSimplified = traditionalChinese && scheme in SIMPLIFIED_DICTIONARY_SCHEMES
        service.rimeEngine.readAsSimplified = traditionalChinese && readsContextAsSimplified(scheme)
        // 日语长音键：默认 L 键就是 ー；选了单独的 ー 键时 L 是字母 l。翻译器读选项，显示与退格读同一个值。
        val lLetter = !com.kingzcheung.xime.ui.keyboard.JapaneseLongVowelKey.fromName(
            prefs.getString(KeyboardInputPreferences.JAPANESE_LONG_VOWEL_KEY, null)).lIsLongVowel
        com.kingzcheung.xime.rime.japaneseLIsLongVowel = !lLetter
        val options = buildList {
            add("cyime_mixed_input" to prefs.getBoolean(KeyboardInputPreferences.MIXED_INPUT_KEY, false))
            add("traditionalization" to traditional)
            if (scheme == InputScheme.CANGJIE) add("simplification" to !traditional)
            if (scheme == InputScheme.ZHUYIN) {
                add("zh_tw" to true) // 声调表使用台湾字形，简体输出在声调筛选后转换。
                add("zhuyin_simplified" to !traditional) // 注音也跟「繁体输出」：关时转简体。
            }
            add("_cyime_datetime_off" to !prefs.getBoolean(KeyboardInputPreferences.DATETIME_CANDIDATES_KEY, false))
            val showEmoji = prefs.getBoolean(KeyboardInputPreferences.CANDIDATE_EMOJI_KEY, true)
            add("emoji" to showEmoji)
            add("cyime_emoji_all" to (showEmoji && SettingsPreferences.isCandidateAllEmojiEnabled(service)))
            add("cyime_symbol_names" to prefs.getBoolean(KeyboardInputPreferences.SYMBOL_NAMES_KEY, true))
            add("cyime_chemical_formulas" to prefs.getBoolean(KeyboardInputPreferences.CHEMICAL_FORMULAS_KEY, false))
            add("cyime_greek_letters" to prefs.getBoolean(KeyboardInputPreferences.GREEK_LETTERS_KEY, true))
            val cylmAlternative = prefs.getBoolean(KeyboardInputPreferences.CYLM_LONG_ALTERNATIVE_KEY, false)
            if (persist || cylmAlternative) add("cyime_cylm_alternative" to cylmAlternative)
            add("cyime_rare_chars" to prefs.getBoolean(KeyboardInputPreferences.RARE_CHARACTERS_KEY, false))
            // 日文汉字、韩文汉字、粤语字（11-20 从生僻字分出来），同一个 lua 按各自的选项查各自的表。
            add("cyime_japanese_kanji" to KeyboardInputPreferences.splitFromRare(prefs, KeyboardInputPreferences.JAPANESE_KANJI_KEY))
            add("cyime_korean_hanja" to KeyboardInputPreferences.splitFromRare(prefs, KeyboardInputPreferences.KOREAN_HANJA_KEY))
            add("cyime_cantonese_chars" to KeyboardInputPreferences.splitFromRare(prefs, KeyboardInputPreferences.CANTONESE_CHARACTERS_KEY))
            // 九键停一下后的数字纠错跟「拼音纠错」的开关走：按到上下左右的键跟邻键纠错，两个数字按反跟顺序纠错
            // （设置页里它要先开邻键纠错），少按一个跟漏键纠错。选项为真 = 关，没写过时都开。
            val neighbor = prefs.getBoolean("neighbor_correction", true)
            add("_cyime_digit_tap_off" to !neighbor)
            add("_cyime_digit_swap_off" to
                !(neighbor && com.kingzcheung.xime.settings.SpellingPatches.typo(service, com.kingzcheung.xime.settings.SpellingPatches.Typo.TRANSPOSITION)))
            add("_cyime_digit_omission_off" to
                !com.kingzcheung.xime.settings.SpellingPatches.typo(service, com.kingzcheung.xime.settings.SpellingPatches.Typo.OMISSION))
            // 九键打字时纠错（11-30，单独开关，默认关）：t9_pinyin 的 translator/cyime_merged_neighbor_option 读这个选项，
            // 选项为真 = 开（和上面几个反过来，没写过时是关）。关着时引擎不查纠错，和没有这个功能一样快。
            add("cyime_t9_typing_correction" to
                prefs.getBoolean(KeyboardInputPreferences.T9_TYPING_CORRECTION_KEY, false))
            // 双拼停一下后的纠错跟同样三个开关走：少打一个键跟漏键纠错，同一个键多按一下跟多键纠错，两个键打反跟顺序纠错
            // （后两个在设置页里要先开邻键纠错）。
            add("_cyime_pause_omission_off" to
                !com.kingzcheung.xime.settings.SpellingPatches.typo(service, com.kingzcheung.xime.settings.SpellingPatches.Typo.OMISSION))
            add("_cyime_pause_extra_off" to
                !(neighbor && com.kingzcheung.xime.settings.SpellingPatches.typo(service, com.kingzcheung.xime.settings.SpellingPatches.Typo.EXTRA)))
            add("_cyime_pause_swap_off" to
                !(neighbor && com.kingzcheung.xime.settings.SpellingPatches.typo(service, com.kingzcheung.xime.settings.SpellingPatches.Typo.TRANSPOSITION)))
            // 14 键打字时的邻键纠错（固定键位表，见 pinyin_14jian 的 cyime_merged_key_neighbors）跟「邻键纠错」走。
            add("_cyime_merged_neighbor_off" to !neighbor)
            add("_cyime_l_letter" to lLetter)
        }
        var changed = false
        for ((name, value) in options) {
            if (service.rimeEngine.getOption(name) != value) {
                service.rimeEngine.setOption(name, value)
                changed = true
            }
            if (persist && name in SETTING_SWITCHES && service.rimeEngine.getUserConfigBool("var/option/$name") != value) {
                service.rimeEngine.setUserConfigBool("var/option/$name", value)
            }
        }
        return changed
    }

    /** 将方案选项状态写入 librime user.yaml（var/option/<name>）。 */
    internal fun persistSchemaOption(name: String, value: Boolean) {
        if (service.editorInputPolicy.scoped && name == "ascii_mode") return
        if (RimeEngine.isInitialized()) {
            service.rimeEngine.setUserConfigBool("var/option/$name", value)
        }
    }

    /** 从 librime user.yaml 恢复方案选项（中/西、简/繁等），在切换方案后调用。 */
    internal fun restorePersistedSchemaOptions() {
        if (!RimeEngine.isInitialized()) return
        val schemaId = service.rimeEngine.getCurrentSchema()
        if (schemaId.isEmpty()) return
        val rimeAsciiBefore = service.rimeEngine.isAsciiMode()
        val defs = SchemaManager.getSchemaSwitches(service, schemaId)
        val scheme = com.kingzcheung.xime.settings.InputProfiles.describe(schemaId).scheme
        // 方案写的默认值（reset）只给导入的方案用；APK 自带的方案保持原来的行为（没切过就是关），不改内置默认。
        val useDeclaredDefault = !SchemaManager.isBundledSchema(service, schemaId)
        for (def in defs) {
            // 标点宽度不从 user.yaml 恢复：它的权威来源是用户的「全角／半角」选择，
            // 由 applyPunctuationWidth 统一回写（否则这里会把用户选择覆盖成旧值）。
            if (isPunctuationWidthSwitch(def)) continue
            // 简繁、表情也不从 user.yaml 恢复：权威来源是设置页的开关，由下面的 applyCandidateOptions 写回。
            if (def.name in SETTING_SWITCHES || def.name == "simplification" && scheme == InputScheme.CANGJIE) continue
            if (def.name == "zh_tw" && scheme == InputScheme.ZHUYIN) continue
            if (def.name.isNotEmpty()) {
                // 导入的方案用户没切过（user.yaml 里没有这一项）就按方案写的默认值（reset），不能一律当成关：
                // 导入的声笔 sbxm 写 pro_char reset: 1（单字），原来被改成 0（词组）（GitHub #105）。
                // 内置五笔繁体方案（wubi86_trad / wubi86_trad_pinyin）显式声明 zh_trad reset: 1，同样必须尊重其默认值（F7）。
                val key = "var/option/${def.name}"
                val honorDeclaredDefault = useDeclaredDefault || def.name == "zh_trad"
                val value = if (service.rimeEngine.getUserConfigString(key) != null) service.rimeEngine.getUserConfigBool(key)
                    else honorDeclaredDefault && def.reset == 1
                service.rimeEngine.setOption(def.name, value)
            } else if (def.options.isNotEmpty()) {
                val activeIndex = def.options.indexOfFirst { service.rimeEngine.getUserConfigBool("var/option/$it") }
                val targetIndex = when {
                    activeIndex >= 0 -> activeIndex
                    useDeclaredDefault && def.reset != null && def.reset in def.options.indices -> def.reset
                    else -> -1
                }
                if (targetIndex >= 0) {
                    def.options.forEachIndexed { i, opt -> service.rimeEngine.setOption(opt, i == targetIndex) }
                }
            }
        }
        // A disabled language may still be the real Rime fallback for the virtual English mode.
        if (com.kingzcheung.xime.settings.InputLanguage.forSchema(schemaId) !in
            com.kingzcheung.xime.settings.LanguagePreferences.enabled(service)) {
            service.rimeEngine.setOption("ascii_mode", true)
            persistSchemaOption("ascii_mode", true)
        }
        service.editorInputPolicy.engineAsciiOverride()?.let { service.rimeEngine.setOption("ascii_mode", it) }
        applyPunctuationWidth(service.rimeEngine.isAsciiMode())
        // 切方案后 uiState 可能还没跟上，使用引擎刚刚切到的方案。
        applyCandidateOptions(scheme = scheme, persist = true)
        val rimeAsciiAfter = service.rimeEngine.isAsciiMode()
        if (rimeAsciiBefore != rimeAsciiAfter) {
            FileLogger.i(XimeInputMethodService.TAG, "restorePersistedSchemaOptions: ascii $rimeAsciiBefore -> $rimeAsciiAfter (ui=${service.uiState.value.isAsciiMode})")
        }
    }

    /**
     * T9 键盘切换离开时：提交右侧候选词列表首位候选词并清理 T9 和 Rime 状态。
     * 运行在 keyProcessingDispatcher 线程。
     */
    internal suspend fun commitFirstCandidateAndClearT9() {
        // 「下一项」换了高亮：先走空格那条路上屏高亮的候选，剩下的编码再按首选上屏（用户 10-27：处处跟高亮一致）。
        val snapshot = service.candidateState.value
        snapshot.modeChangeCandidateIndex(service.uiState.value.inputProfile)?.let {
            service.keyRouter.selectCandidateAsync(it, snapshot = snapshot)
        }
        service.textCommit.commitCompositionAndLiteral()
    }

    /** Late engine snapshots cannot reopen composition in a field that requires literal input. */
    private fun suppressFieldComposition(): Boolean {
        val state = service.uiState.value
        if (!service.editorInputPolicy.directInput || state.inputTarget.isInternal) return false
        service.uiState.value = state.copy(isAsciiMode = true)
        engineInput = ""
        val candidates = service.candidateState.value
        if (!candidates.isShowingRecentClipboard) service.candidateState.value = CandidateState()
        return true
    }

}

/**
 * 九键编码里还有没转成字母的数字（整串没有出整句，首选只盖住前面一段）时记一行 W 日志，
 * 只记长度和个数，不记按键和文字；同一串只记一次，最多每 2 秒一行。11-10 录屏「突然什么都输入不了」用。
 */
internal class T9DigitPreeditLog(private val now: () -> Long = { android.os.SystemClock.uptimeMillis() }) {
    private var lastAt = Long.MIN_VALUE / 2
    private var lastInput = -1

    fun note(inputLength: Int, digits: Int, candidates: Int, topSpellingLetters: Int, borrowed: Boolean) {
        val t = now()
        if (inputLength == lastInput || t - lastAt < 2_000L) return
        lastAt = t
        lastInput = inputLength
        com.kingzcheung.xime.util.FileLogger.w("T9Display", "digit preedit: input_len=$inputLength " +
            "digits_left=$digits candidates=$candidates top_spelling_letters=$topSpellingLetters borrowed=$borrowed")
    }
}

internal data class FilteredBarCandidates(
    val texts: List<String>,
    val comments: List<String>,
    val actions: List<CandidateAction>,
    val hasExpandedExtras: Boolean,
)

/** 候选栏顶条过滤：剔除标记为仅展开页显示的同类多余候选（如第 2 个起的时间/日期格式）与西文模式汉字，同时保留真实引擎序号映射。 */
internal fun filterBarCandidates(
    candidates: List<com.kingzcheung.xime.rime.RimeCandidate>,
    pluginActions: List<CandidateAction>,
    isAsciiMode: Boolean,
): FilteredBarCandidates {
    val hasExpandedExtras = candidates.any { it.expandedOnly }
    val keptIndices = ArrayList<Int>(candidates.size)
    for (i in candidates.indices) {
        val candidate = candidates[i]
        if (candidate.expandedOnly) continue
        if (isAsciiMode && candidate.text.any { it.code in 0x4E00..0x9FFF }) continue
        keptIndices.add(i)
    }
    val texts = keptIndices.map { candidates[it].text }
    val comments = keptIndices.map { candidates[it].comment }
    val actions = when {
        pluginActions.isNotEmpty() -> keptIndices.map { idx ->
            pluginActions.getOrElse(idx) { CandidateAction.engine(idx) }
        }
        hasExpandedExtras -> keptIndices.map { idx -> CandidateAction.engine(idx) }
        else -> emptyList()
    }
    return FilteredBarCandidates(texts, comments, actions, hasExpandedExtras)
}
