package com.kingzcheung.xime.service

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.association.AssociationManager
import com.kingzcheung.xime.association.AssociationService
import com.kingzcheung.xime.association.TypedPhraseTable
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.plugin.ExtensionManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PredictionManager(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val onPredictionResult: (List<String>) -> Unit,
    /** Language of the letters being completed: English, or a [com.kingzcheung.xime.settings.LetterLanguage] on its own keyboard. */
    private val completionLanguage: () -> com.kingzcheung.xime.settings.InputLanguage =
        { com.kingzcheung.xime.settings.InputLanguage.ENGLISH },
    /** 「繁体输出」开着时的简繁转换，关着为 null；见 [ScriptBridge]。 */
    private val traditionalBridge: () -> ScriptBridge? = { null },
) {
    /**
     * 联想表和个人学习都是简体。繁体输出时上文先转简体去查、去学，查出的联想词再转繁体显示，
     * 繁体模式也有联想（以前繁体模式直接不出联想）。
     */
    class ScriptBridge(val toSimplified: (String) -> String, val toTraditional: (String) -> String) {
        /** 一次转完整组联想词（一次 JNI）；换行分隔，行数对不上时逐个转。转完同形的只留一个。 */
        fun traditionalWords(words: List<String>): List<String> {
            if (words.isEmpty()) return words
            val joined = toTraditional(words.joinToString("\n")).split('\n')
            return (if (joined.size == words.size) joined else words.map(toTraditional)).distinct()
        }
    }

    // 繁体时学习要先转简体，放到后台按顺序做，不在上屏的主线程上等转换表加载。
    private val learningLane = Dispatchers.Default.limitedParallelism(1)

    companion object {
        private const val TAG = "PredictionManager"
        private const val MAX_CONTEXT_LENGTH = 25
        const val MAX_ASSOCIATION_COUNT = 20
    }
    
    private var _lastCommittedText = ""
    val lastCommittedText: String get() = _lastCommittedText

    /**
     * 预测请求代际号：退格/清空等改变上下文的操作调用 [invalidatePendingPredictions]，
     * 使所有在途的异步预测结果失效。否则长按退格删除时，旧的联想结果会迟到并反复
     * 回填 associationCandidates，候选栏在"显示联想词 ↔ 空"之间闪动（一闪一闪）。
     */
    /** 最近一次请求的上文，当它是在整段上屏之后发出的（见 [getPrediction] 的 afterWholeWord）。 */
    @Volatile
    private var wholeWordContext: String? = null

    /** 最近一次请求的上文，当它是选了联想词之后接着联想的（见 [getPrediction] 的 chained）。 */
    @Volatile
    private var chainedContext: String? = null

    private val latest = LatestPrediction(serviceScope, predict = { text ->
        try {
            val quickSuffixes = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(context).suggestChineseSuffix(text)
            if (!SettingsPreferences.isSmartPredictionEnabled(context)) quickSuffixes
            else if (!AssociationManager.isInitialized() && !AssociationManager.initialize(context)) quickSuffixes
            else {
                val afterWholeWord = text == wholeWordContext
                val chained = text == chainedContext
                val bridge = traditionalBridge()
                val assoc = if (bridge == null) AssociationManager.predict(text, MAX_ASSOCIATION_COUNT, afterWholeWord)
                    .takeIf { !chained || continuesAssociationChain(it) }.orEmpty().map { it.text }
                else withContext(Dispatchers.Default) {
                    bridge.traditionalWords(AssociationManager.predict(bridge.toSimplified(text), MAX_ASSOCIATION_COUNT,
                        afterWholeWord).takeIf { !chained || continuesAssociationChain(it) }.orEmpty().map { it.text })
                }
                if (quickSuffixes.isEmpty()) assoc
                else (quickSuffixes + assoc).distinct().take(MAX_ASSOCIATION_COUNT)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { Log.e(TAG, "Prediction failed", error); emptyList() }
    }, deliver = onPredictionResult)

    val hasPendingPrediction: Boolean get() = latest.isPending
    val requestRevision: Long get() = latest.revision
    val pendingRequest: StateFlow<Long> get() = latest.pendingRequest
    val transitionPending: StateFlow<Boolean> get() = latest.transitionPending

    fun invalidatePendingPredictions(): Boolean = latest.invalidate()

    /**
     * 上屏后联想要等一次 Main post 才发请求。这段空档也算“等联想”：期间按退格只取消联想、
     * 不删正文（todo 139，实体键盘按得快时正好落在空档里）。返回值与 [requestRevision] 相同，
     * post 里没有发出请求时用 [releasePrediction] 归还。不会出联想（关了智能联想）
     * 时不登记，退格照常删字。
     */
    fun reservePrediction(): Long =
        if (SettingsPreferences.isSmartPredictionEnabled(context)) latest.reserve()
        else latest.revision

    fun releasePrediction(token: Long) = latest.release(token)

    /**
     * 屏幕退格按下：在等的联想立即作废（按住时不让它冒出来），但松手那一下退格仍只算取消联想、
     * 不删正文（todo 139：以前按下就清掉了“在等”，松手时退格当成空闲去删字）。
     */
    fun cancelForDeletePress(): Boolean = latest.invalidateAndHold()

    // 部分宿主在提交和随后的选区回执中都返回提交前的快照。只给这一次回执留一个核对机会。
    private data class DelayedRead(val before: String, val insertedLength: Int)
    private var delayedRead: DelayedRead? = null

    internal fun committedToEditor(delivered: String, before: String?) {
        val tail = delivered.takeLast(MAX_CONTEXT_LENGTH)
        val known = _lastCommittedText
        // “哈哈”后再打“哈”，旧快照也以“哈”结尾。旧快照和已知上文相同才按重复字追加。
        if (before != null && before.endsWith(tail) && before != known) {
            // 同一输入框内换了位置，即使两个位置最后几个字相同，也不跨位置学习。
            if (!before.endsWith((known + tail).takeLast(MAX_CONTEXT_LENGTH))) learningHistory.clear()
            replaceCommittedText(before)
        } else {
            // 可能在联想消失后移动过光标。只沿用与回读一致的学习链，草稿仅作显示上下文。
            if (!before.isNullOrEmpty() && before != _lastCommittedText) {
                learningHistory.clear()
                replaceCommittedText(before + tail)
            } else {
                appendCommittedText(delivered)
            }
            val previous = before?.takeIf { it.isNotEmpty() } ?: known
            if (previous.isNotEmpty() && delivered.isNotEmpty()) delayedRead = DelayedRead(previous, delivered.length)
        }
    }

    fun appendCommittedText(text: String) {
        delayedRead = null
        learningHistory.contextUpdated()
        _lastCommittedText = (_lastCommittedText + text).takeLast(MAX_CONTEXT_LENGTH)
    }
    
    fun replaceCommittedText(text: String) {
        delayedRead = null
        learningHistory.contextUpdated()
        _lastCommittedText = text.takeLast(MAX_CONTEXT_LENGTH)
    }

    internal fun matchesCommittedContext(textBeforeCursor: String, oldCaret: Int, newCaret: Int): Boolean {
        val pending = delayedRead
        delayedRead = null
        val actual = textBeforeCursor.takeLast(MAX_CONTEXT_LENGTH)
        if (actual == _lastCommittedText) return true
        if (pending == null || oldCaret < 0 || newCaret - oldCaret != pending.insertedLength ||
            pending.before.length != minOf(oldCaret, MAX_CONTEXT_LENGTH)) return false
        if (actual == pending.before) return true
        // 刚切换到已有草稿的输入框，第一次可读的完整上文可能比本地记住的更长。
        if (_lastCommittedText.isNotEmpty() && actual.endsWith(_lastCommittedText) &&
            actual == (pending.before + _lastCommittedText.takeLast(pending.insertedLength)).takeLast(MAX_CONTEXT_LENGTH)) {
            _lastCommittedText = actual
            return true
        }
        return false
    }

    fun clearCommittedText() {
        delayedRead = null
        _lastCommittedText = ""
        learningHistory.clear()
    }
    
    fun deleteLastChar() {
        delayedRead = null
        learningHistory.clear()
        if (_lastCommittedText.isNotEmpty()) {
            _lastCommittedText = _lastCommittedText.dropLastCharacter()
        }
    }
    
    fun initialize() {
        FileLogger.i(TAG, "Initializing association system")
        
        serviceScope.launch(Dispatchers.IO) {
            try {
                if (!ExtensionManager.isInitialized()) {
                    FileLogger.d(TAG, "ExtensionManager not initialized, initializing...")
                    ExtensionManager.initialize(context)
                }
                
                if (SettingsPreferences.isSmartPredictionEnabled(context)) {
                    try {
                        val initialized = AssociationManager.initialize(context)
                        if (initialized) {
                            FileLogger.i(TAG, "Smart prediction initialized")
                        } else {
                            FileLogger.w(TAG, "Smart prediction initialization failed")
                        }
                    } catch (e: Exception) {
                        FileLogger.e(TAG, "Failed to initialize smart prediction: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to initialize association system: ${e.message}")
            }
        }
    }
    
    /**
     * [afterWholeWord]: 这次上屏的是两个字以上的一段（[endsWithWholeWord]），联想不再补最后一个字开头的词。
     * [chained]: 这次上屏的是选中的联想词（连续联想）：下一批只在把握够大时才出，见 [continuesAssociationChain]。
     */
    fun getPrediction(contextText: String, afterWholeWord: Boolean = false, chained: Boolean = false) {
        latest.invalidate()
        if (!canPredictAfter(contextText)) {
            onPredictionResult(emptyList())
            return
        }
        
        if (!SettingsPreferences.isSmartPredictionEnabled(context) &&
            com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(context).suggestChineseSuffix(contextText).isEmpty()) {
            onPredictionResult(emptyList())
            return
        }
        
        wholeWordContext = if (afterWholeWord) contextText else null
        chainedContext = if (chained) contextText else null
        latest.submit(contextText)
    }
    
    private val learningHistory = LearningHistory()

    /**
     * 学这次上屏的 [text]。调用方先把它接进联想上下文（[appendCommittedText]/[replaceCommittedText]）再调这里，
     * 宿主原文只用来验证位置，接续只学本输入法在当前输入框连续、获准学习的上屏。
     * 上一次上屏的词正好就在它前面（中间没挪光标、没删、没换输入框，[clearCommittedText] 后也接不上）时，
     * 两个词再记成一组词组接续，联想时整词给出。选联想词上屏也走这里，不再另记一遍。
     */
    fun recordInput(text: String) {
        // 无痕只停止学习，联想仍按已有数据给出；也不拿无痕时打的字去接下一次上屏。
        if (com.kingzcheung.xime.settings.IncognitoState.active || !SettingsPreferences.isSmartPredictionEnabled(context)) {
            learningHistory.clear()
            return
        }
        learn(text, learningHistory.accept(_lastCommittedText, text))
    }

    /** 学习记录一律存简体，切回简体后繁体时打的也能联想出来。 */
    private fun learn(text: String, neighbours: LearningNeighbours) {
        val (preceding, previous, wordContext) = neighbours
        val bridge = traditionalBridge()
        if (bridge == null && AssociationManager.isInitialized()) {
            AssociationManager.recordInput(text, preceding, previous, wordContext)
            return
        }
        // 首次弹出时联想表可能还在加载。先在主线程固定这次上屏的边界，再等共用初始化，
        // 不因启动慢漏学开头几个词。关过联想或切换到无痕后不补写。
        val generation = AssociationManager.learningGeneration
        serviceScope.launch(learningLane) {
            if (!AssociationManager.isInitialized() && !AssociationManager.initialize(context)) return@launch
            if (generation != AssociationManager.learningGeneration ||
                com.kingzcheung.xime.settings.IncognitoState.active || !SettingsPreferences.isSmartPredictionEnabled(context)) return@launch
            if (bridge == null) AssociationManager.recordInput(text, preceding, previous, wordContext)
            else AssociationManager.recordInput(bridge.toSimplified(text), bridge.toSimplified(preceding),
                bridge.toSimplified(previous), bridge.toSimplified(wordContext))
        }
    }
    
    suspend fun getEnglishAssociations(text: String, limit: Int = MAX_ASSOCIATION_COUNT): List<String> =
        getDirectWordSuggestions(text, true, limit)

    /**
     * [previousWord]：拼错纠正时才调用，读光标前紧挨着的那个词（按上文排纠正，见 association/TypoCorrection.kt）。
     */
    suspend fun getDirectWordSuggestions(text: String, englishOptions: Boolean, limit: Int = MAX_ASSOCIATION_COUNT,
        previousWord: (suspend () -> String?)? = null): List<String> {
        return try {
            val language = completionLanguage()
            val letters = com.kingzcheung.xime.settings.LetterLanguage.of(language)
            val complete = SettingsPreferences.isDirectWordCompletionEnabled(context)
            // 带撇号的词（l'e、what'）：法语、意大利语按撇号后面那段补，英文出缩写，见 ApostropheCompletion。
            // 马来语：叠词 kanak- 补 kanak-kanak，马来语词不够时补英文，见 MalayCompletion。
            // 直接输入的单词补全关着时不读补全词表。
            // 「英文出短语」是单独的开关，照它自己的。
            val words = when {
                language == com.kingzcheung.xime.settings.InputLanguage.ENGLISH ->
                    AssociationService.getEnglishKeyboardWords(context, text, limit, complete, englishOptions, previousWord)
                !complete -> emptyList()
                letters == null -> AssociationService.getEnglishKeyboardWords(context, text, limit, englishOptions = false)
                letters == com.kingzcheung.xime.settings.LetterLanguage.MALAY && '\'' !in text ->
                    com.kingzcheung.xime.association.MalayCompletion.complete(text, limit,
                        { com.kingzcheung.xime.association.WordCompletion.complete(context, letters, it, limit,
                            correct = englishOptions && com.kingzcheung.xime.association.AssociationService.typoCorrectionOn(context)) },
                        { prefix, count -> AssociationService.getEnglishKeyboardWords(context, prefix, count, englishOptions = false) })
                // 法德西意俄越等：补全不出、打的也不是词时，按同一套纠错原则给改对的词（「拼错时给正确的词」，见 TypoCorrection）。
                else -> com.kingzcheung.xime.association.ApostropheCompletion.complete(text, letters.language) {
                    com.kingzcheung.xime.association.WordCompletion.complete(context, letters, it, limit,
                        correct = englishOptions && com.kingzcheung.xime.association.AssociationService.typoCorrectionOn(context))
                }
            }
            // 候选栏第一个已经是打的原词（showsTypedEnglishWord），补全里同样的词不再放（12-14 平板：dog dog 🐕、ot 出两次）。
            // 词表里本身有这个词时补全会把它也列出来（trie 的整词节点），所以在这里统一去掉，表情的位置照第三算。
            val others = words.filter { it != text }
            // 候选里的表情（同中文，同一个开关，默认开）：打的词有表情时排第三，见 DirectWordEmoji。
            val withEmoji = if (!englishOptions || !complete || !candidateEmojiOn()) others
                else com.kingzcheung.xime.association.DirectWordEmoji.insert(others, text,
                    withContext(Dispatchers.IO) { com.kingzcheung.xime.association.DirectWordEmoji.table(context, language.id) }, limit)
            // 独立常用语（快捷码 + 前 3 字母自动联想）与「英文出短语」共同排在补全词前面。
            val quickHits = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(context).suggestForEnglish(text)
            val customHits = if (!EnglishPhrases.isEnabled(context)) emptyList()
            else withContext(Dispatchers.IO) {
                EnglishPhrases.matching(text, EnglishPhrases.phrases(context))
            }
            val mergedPhrases = (quickHits + customHits).distinct()
            if (mergedPhrases.isEmpty()) withEmoji
            else EnglishPhrases.merge(mergedPhrases, withEmoji, limit)
        } catch (e: Exception) {
            Log.e(TAG, "English association failed", e)
            emptyList()
        }
    }
    
    private fun candidateEmojiOn(): Boolean = runCatching {
        SettingsPreferences.getPrefsPublic(context).getBoolean(
            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.CANDIDATE_EMOJI_KEY, true)
    }.getOrDefault(false)

    /** 忘掉当前上文下的单条联想候选（繁体模式下自动转简体对齐底表）。 */
    suspend fun forgetAssociation(contextText: String, word: String): Boolean {
        if (contextText.isEmpty() || word.isEmpty()) return false
        if (!AssociationManager.isInitialized() && !AssociationManager.initialize(context)) return false
        val bridge = traditionalBridge()
        return withContext(Dispatchers.Default) {
            if (bridge == null) AssociationManager.forgetAssociation(contextText, word)
            else AssociationManager.forgetAssociation(bridge.toSimplified(contextText), bridge.toSimplified(word))
        }
    }

    /** 撤销单条联想屏蔽。 */
    suspend fun undoForgetAssociation(contextText: String, word: String): Boolean {
        if (contextText.isEmpty() || word.isEmpty()) return false
        val bridge = traditionalBridge()
        return withContext(Dispatchers.Default) {
            if (bridge == null) AssociationManager.undoForgetAssociation(contextText, word)
            else AssociationManager.undoForgetAssociation(bridge.toSimplified(contextText), bridge.toSimplified(word))
        }
    }

    /** 组词态忘掉自造/学习词时同步清理联想词组缓存。 */
    fun forgetWord(word: String) {
        if (word.isEmpty() || !AssociationManager.isInitialized()) return
        val bridge = traditionalBridge()
        serviceScope.launch(learningLane) {
            if (bridge == null) AssociationManager.forgetWord(word)
            else AssociationManager.forgetWord(bridge.toSimplified(word))
        }
    }

    suspend fun getChineseAssociations(text: String, limit: Int = MAX_ASSOCIATION_COUNT): List<String> {
        return try {
            if (!AssociationManager.isInitialized()) {
                AssociationManager.initialize(context)
            }
            
            val candidates = AssociationManager.predict(text, limit)
            candidates.map { it.text }
        } catch (e: Exception) {
            Log.e(TAG, "Chinese association failed", e)
            emptyList()
        }
    }
}

internal data class LearningNeighbours(val preceding: String, val previous: String, val wordContext: String)

/**
 * 只保存已允许学习的末两字和最近两个短词。显示用的宿主上文可能来自粘贴、别的输入法或无痕模式，
 * 只能比对位置，绝不能从中截取学习数据。普通上屏先更新一次显示上下文，随即调用 [accept]。
 * 粘贴和移动光标只更新显示，下一次更新时须切断此前的接续，即使两段恰好同字结尾。
 */
internal class LearningHistory {
    private var tail = ""
    private var previousWord = ""
    private var wordPair = ""
    private var pending = false

    fun clear() {
        tail = ""
        previousWord = ""
        wordPair = ""
        pending = false
    }

    fun contextUpdated() {
        if (pending) clear()
        pending = true
    }

    fun accept(context: String, text: String): LearningNeighbours {
        val start = context.length - text.length
        val matches = pending && text.isNotEmpty() && context.endsWith(text) &&
            context.regionMatches(start - tail.length, tail, 0, tail.length)
        val preceding = if (matches) tail else ""
        val previous = if (matches && context.regionMatches(start - previousWord.length, previousWord, 0,
                previousWord.length)) previousWord else ""
        val wordContext = if (previous.isNotEmpty() &&
            context.regionMatches(start - wordPair.length, wordPair, 0, wordPair.length)) wordPair else ""
        pending = false
        // 上屏内容比宿主返回的窗口还长时，仍可让下次上屏接在它的末两字后面。
        tail = if (text.length >= 2) text.takeLast(2) else (preceding + text).takeLast(2)
        previousWord = if (text.length <= 2 * TypedPhraseTable.MAX_LENGTH) text else ""
        wordPair = TypedPhraseTable.wordContext(previous, previousWord)
        return LearningNeighbours(preceding, previous, wordContext)
    }
}

/**
 * 退格删掉的是一个用户看到的字：代理对（😀、𠮷）、带组合符号的字母、ZWJ 拼成的 emoji 都整个删，
 * 联想上下文不能留下半个代理项（审计 F10：以前 dropLast(1) 把 `a😀` 删成 `a\uD83D`）。
 */
internal fun String.dropLastCharacter(): String {
    if (isEmpty()) return this
    val boundaries = java.text.BreakIterator.getCharacterInstance()
    boundaries.setText(this)
    val start = boundaries.preceding(length)
    return if (start == java.text.BreakIterator.DONE) "" else substring(0, start)
}
