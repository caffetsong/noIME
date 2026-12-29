package com.kingzcheung.xime.service

import android.util.Log
import android.view.KeyEvent
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.rime.resolveRimeCandidateIndex
import com.kingzcheung.xime.settings.DoublePinyinSchemes
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState
import com.kingzcheung.xime.ui.keyboard.isT9Schema
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.asContextElement

/**
 * 按键输入路由。
 *
 * 承载按键派发（handleKeyPress）、长按退格合并、候选选择/翻页、计算器候选等逻辑。
 * 所有共享状态通过 service 引用访问（同模块 internal 成员）。
 */
/** 26-key schemas whose speller alphabet has A–Z, so a capital joins the composition (rime-ice family):
 *  rime_ice and the layouts made from its schema (QWJRTK, Cyletix10 and the user's own custom_pinyin_*). */
private fun isRimeIceCapitalSchema(id: String) =
    id == "rime_ice" || com.kingzcheung.xime.settings.CustomKeyboardLayouts.isCustom(id)

/** 中文键盘上 Shift 输入的英文也能参与组字。U2603 等 Unicode 码仍只认雾凇系全拼。 */
private fun InputUIState.composesEnglishInChinese() =
    isRimeIceCapitalSchema(currentSchemaId) || DoublePinyinSchemes.acceptsEnglishCapitals(inputProfile)

internal fun InputUIState.typesEnglishCapitals() =
    currentSchemaId == com.kingzcheung.xime.settings.InputModes.ENGLISH_WORDS || composesEnglishInChinese()

/** 双拼的纯小写串可能只是用户用回车打出的双拼码，不能因为支持 Shift 就把它当英文词学走。 */
internal fun InputUIState.remembersEnglishOnEnter(raw: String): Boolean =
    currentSchemaId == com.kingzcheung.xime.settings.InputModes.ENGLISH_WORDS || isRimeIceCapitalSchema(currentSchemaId) ||
        (raw.any { it in 'A'..'Z' } && DoublePinyinSchemes.acceptsEnglishCapitals(inputProfile))

/** 雾凇的 Unicode 码（recognizer `^U[a-f0-9]+`，U2603 → ☃）：大写 U 起头，后面只有数字和小写 a–f。 */
internal fun isUnicodeCodeInput(input: String) =
    input.firstOrNull() == 'U' && input.drop(1).all { it in '0'..'9' || it in 'a'..'f' }

/** 打了数字的 Unicode 码（U2、U26a）：只打字母的 Uber、Ubad 不算，照旧是英文。 */
internal fun isUnicodeCodeWithDigit(input: String) = isUnicodeCodeInput(input) && input.any { it in '0'..'9' }

/**
 * 首键（空编码）也先算（12-08）：按下时读一遍光标前的上文一起送进引擎，抬手时照常再读一遍，
 * 两次对不上 processQueuedLetterKeyAndGetResult 就撤掉重算。U 开头是 Unicode 码，不先算。
 */
internal fun CandidateState.canSpeculateLetterKey(): Boolean =
    (inputText.isNotEmpty() || preeditText.isEmpty() && candidates.isEmpty()) &&
        inputText.firstOrNull() != 'U' && pendingEnglishText.isEmpty() && !hasPrevPage && candidateFocus == null

/**
 * 九键按下先算只在九键拼音键盘上（12-14）：九键的键盘状态是单独的一种，不是 Chinese。
 * 原来照字母键判 Chinese，九键每次都在这里返回，按下先算从 12-08 写进来起一次没算过（平板 1.16.12 采样：没有一帧原生先算）。
 */
internal fun t9DigitSpeculationKeyboard(state: KeyboardLayoutState): Boolean = state is KeyboardLayoutState.T9Pinyin

internal class ImeKeyRouter(private val service: XimeInputMethodService) {
    /** 长按删除候选后的「撤销」（12-07）。 */
    private val forgetUndo = CandidateForgetUndo(service)
    // Tag only the queued keys from one glide; ordinary typing still publishes every result.
    private var submittingGlide = false
    private val glideBatch = ThreadLocal<Boolean>()
    private val chineseGlideDeletes = ChineseGlideDeleteHistory()
    /** 统一辅助码的按键和状态（AuxCodeController）。 */
    internal val auxCode = AuxCodeController(service)

    private fun chineseGlideDeleteEnabled(): Boolean = SettingsPreferences.getPrefsPublic(service).getBoolean(
        com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.DELETE_CHINESE_GLIDE_CHARACTER_KEY, false)

    private fun chineseGlideState(): ChineseGlideDeleteHistory.State? {
        val snapshot = service.rimeEngine.readPinyinEditSnapshot()
        if (snapshot.size < 4) return null
        val caret = snapshot[1].toIntOrNull() ?: return null
        val confirmed = snapshot[2].toIntOrNull() ?: return null
        val ui = service.uiState.value
        return ChineseGlideDeleteHistory.State(snapshot[0], caret, confirmed, snapshot[3],
            ui.currentSchemaId, ui.inputSessionId, ui.inputTarget, service.rimeEngine.currentCandidateRevision())
    }

    /** 停一下整理换了候选（[revision] 是整理前的版本），见 [ChineseGlideDeleteHistory.refined]。在按键线程调用。 */
    internal fun onRefined(revision: Long) {
        if (chineseGlideDeleteEnabled()) chineseGlideDeletes.refined(revision, chineseGlideState())
    }

    private fun chineseCodeSyllables(code: String, result: com.kingzcheung.xime.rime.RimeProcessResult?,
        allowIncomplete: Boolean = false): List<String>? {
        val ui = service.uiState.value
        // 导入方案按用户给它选的编码算（#303）：选了双拼就按两码一字切。
        val isDouble = ui.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN ||
            ui.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.EXTERNAL &&
            com.kingzcheung.xime.glide.ExternalGlideEncodings.parse(SettingsPreferences.getPrefsPublic(service)
                .getString(com.kingzcheung.xime.glide.ExternalGlideEncodings.KEY, null))[ui.currentSchemaId]
                .let { it != null && it != com.kingzcheung.xime.glide.ExternalGlideEncodings.PINYIN }
        return runCatching {
            com.kingzcheung.xime.glide.chineseCodeSyllables(code, isDouble,
                listOf(result?.candidates?.firstOrNull()?.comment.orEmpty(), result?.preeditText.orEmpty()),
                if (isDouble) emptyList() else com.kingzcheung.xime.glide.GlideLexicon.pinyin(service), allowIncomplete)
        }.getOrNull()
    }
    @Volatile internal var letterNeighbors: Pair<String, String> = "" to ""
    /** A04: worker 在 DEL #1 刚把引擎组合删空时的 engineRevision，供紧邻的 DEL #2 识别尚未落地的旧 uiComposing。 */
    @Volatile private var compositionClearedByWorkerRev: Long = -1L
    private val hardwareNavigation = HardwareCandidateNavigation()
    private val hardwareSelectionRevision = androidx.compose.runtime.mutableIntStateOf(0)
    internal val usesDirectFieldInput: Boolean get() = service.editorInputPolicy.directInput &&
        !service.uiState.value.inputTarget.isInternal

    /**
     * 没在打字时的回车、Shift+回车、Ctrl+回车，所有入口同一规则（[EnterKeyAction]）：键面写什么就做什么，
     * Shift+回车换行，Ctrl+回车发送。换行直接上屏 "\n"，不发模拟回车键，聊天软件不会把它当实体键盘的回车发出去（用户 11-03）。
     */
    internal fun performIdleEnter(connection: android.view.inputmethod.InputConnection? = service.currentInputConnection,
        ctrl: Boolean = false, shift: Boolean = false) {
        val ic = connection ?: return
        val info = service.currentInputEditorInfo
        val options = info?.imeOptions ?: 0
        val type = info?.inputType ?: 0
        val terminal = service.isTerminalEditor()
        val plan = when {
            ctrl -> EnterKeyAction.ctrlEnter(options, type, terminal)
            shift -> EnterKeyAction.shiftEnter(options, type, terminal)
            else -> EnterKeyAction.enter(options, type, terminal, appSend = SettingsPreferences.isEnterSendsEnabled(service),
                hint = info?.hintText)
        }
        // 回车换行、发送前，若光标前紧挨着手打的混合大小写/带数字英文词（如 CyIME、GPT4），一并记进英文记忆。
        rememberEnglishBeforeCursor(ic)
        // Ctrl+回车在没声明动作的框里执行「发送」；有的应用不理这个动作，见 [sendWithFallback]。
        if (ctrl && !terminal && plan == EnterKeyAction.EditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND))
            return sendWithFallback(ic, info?.packageName)
        // 数字后面刚上的半角 . , :（[DigitSeparatorGuess]）：回车换行、发送前按句末标点改成 。，：（「价格是5。」）。
        service.digitSeparatorGuess.beforeEnter(ic, newline = plan == EnterKeyAction.Newline,
            now = android.os.SystemClock.uptimeMillis())
        when (plan) {
            is EnterKeyAction.EditorAction -> ic.performEditorAction(plan.action)
            EnterKeyAction.Newline -> {
                ic.commitText("\n", 1)
                if (!ctrl && !shift && !EnterKeyAction.isSearchField(options, info?.hintText) &&
                    CtrlEnterSend.canTeachSend(options, type) && service.isInputViewShown &&
                    service.keyboardViewModel.keyboardState.value.isFullKeyboard &&
                    (service.keyboardViewModel.page.value as? KeyboardPage.Main)?.type == MainType.FULL &&
                    !service.keyboardViewModel.candidatePageExpanded.value && !service.uiState.value.isVoiceMode &&
                    !service.uiState.value.inputTarget.isInternal && !service.isSecretEditor()) {
                    sendShortcutGuide(used = false, messageField = CtrlEnterSend.messageField(options, type))
                }
            }
            EnterKeyAction.EnterKey -> service.sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            EnterKeyAction.CtrlEnterKey -> com.kingzcheung.xime.keyboard.CtrlShortcuts.enterKeyEvents(
                android.os.SystemClock.uptimeMillis()).forEach(ic::sendKeyEvent)
            EnterKeyAction.ShiftEnterKey -> com.kingzcheung.xime.keyboard.CtrlShortcuts.shiftEnterKeyEvents(
                android.os.SystemClock.uptimeMillis()).forEach(ic::sendKeyEvent)
        }
    }

    /** 句末直接按回车换行或发送时，不经 commitTextSilently；在此补记光标前的混合大小写/带数字英文词（无痕、密码、联系人、粘贴的除外）。 */
    private fun rememberEnglishBeforeCursor(ic: android.view.inputmethod.InputConnection) {
        if (service.uiState.value.inputTarget.isInternal || service.isSecretEditor() ||
            com.kingzcheung.xime.settings.IncognitoState.active) return
        val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull() ?: return
        if (com.kingzcheung.xime.contacts.ContactSuggestions.isActive &&
            com.kingzcheung.xime.settings.EnglishWordMemory.endsWithWord(before,
                com.kingzcheung.xime.contacts.ContactSuggestions::isContactWord, delimiterLength = 0)) return
        com.kingzcheung.xime.settings.EnglishWordMemory.rememberTyped(
            com.kingzcheung.xime.settings.SchemaManager.getRimeDir(service), before, delimiterLength = 0,
            typed = (ic as? TrackedInputConnection)?.typed?.text.orEmpty())
    }

    private fun sendShortcutGuide(used: Boolean, messageField: Boolean = true) {
        val prefs = SettingsPreferences.getPrefsPublic(service)
        val seen = "ctrl_enter_send_tip_seen"
        val level = if (messageField) 2 else 1
        if (prefs.getInt(seen, 0) >= level) return
        prefs.edit().putInt(seen, level).apply()
        if (!used) com.kingzcheung.xime.ui.i18n.UiToast.makeText(service,
            "想发送消息？按住 !@# 再点回车（Ctrl + Enter）", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun suggestAppSendButton() {
        com.kingzcheung.xime.ui.i18n.UiToast.makeText(service,
            "请先查看聊天记录，没发出时可点应用里的发送按钮", android.widget.Toast.LENGTH_LONG).show()
    }

    private var sendAttempt = 0L

    /** 主线程收到新的按下就作废：组词时输入框正文可能还完全没变。 */
    internal fun cancelPendingSendFallback() { sendAttempt++ }

    /**
     * Ctrl+回车发送：先执行「发送」动作（QQ、TIM、微信认这个，11-04 实测）。过一会儿输入框没变，说明应用没接这个动作
     * （用户 11-05：Claude 里 Ctrl+回车发不出去；Compose 写的输入框没设 onSend 时「发送」动作什么都不做），
     * 就补发一次回车键：这类应用一般把实体键盘的回车当发送。补发后输入框只是多了一个换行（应用不拿回车发送），
     * 把这个换行删掉，Ctrl+回车不在里面留东西。空框不补发；输入框换了、内容被应用改了都当已经发出。
     */
    private fun sendWithFallback(ic: android.view.inputmethod.InputConnection, pkg: String?) {
        sendShortcutGuide(used = true)
        val attempt = ++sendAttempt
        val session = service.uiState.value.inputSessionId
        fun current() = sendAttempt == attempt && service.currentInputConnection === ic &&
            service.uiState.value.inputSessionId == session && !service.uiState.value.inputTarget.isInternal &&
            !service.uiState.value.toolPanelInputFocused && !service.uiState.value.showQuickSendForm && !hardwareComposing()
        val before = CtrlEnterSend.snapshot(ic)
        ic.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND)
        if (before == null || before.isEmpty) return
        service.mainHandler.postDelayed({
            if (!current()) return@postDelayed
            when (CtrlEnterSend.outcome(before, CtrlEnterSend.snapshot(ic))) {
                CtrlEnterSend.Outcome.UNCHANGED -> Unit
                CtrlEnterSend.Outcome.CHANGED -> return@postDelayed
                else -> { suggestAppSendButton(); return@postDelayed }
            }
            service.sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            service.mainHandler.postDelayed(recheck@{
                if (!current()) return@recheck
                when (CtrlEnterSend.outcome(before, CtrlEnterSend.snapshot(ic))) {
                    CtrlEnterSend.Outcome.NEWLINE_ADDED -> {
                        ic.deleteSurroundingText(1, 0)
                        suggestAppSendButton()
                        FileLogger.w(XimeInputMethodService.TAG, "Ctrl+Enter: $pkg takes neither send action nor Enter key")
                    }
                    CtrlEnterSend.Outcome.SPACE_ADDED -> suggestAppSendButton()
                    CtrlEnterSend.Outcome.UNCHANGED -> {
                        suggestAppSendButton()
                        FileLogger.w(XimeInputMethodService.TAG, "Ctrl+Enter: $pkg ignored send action and Enter key")
                    }
                    else -> Unit
                }
            }, CtrlEnterSend.SETTLE_MS)
        }, CtrlEnterSend.SETTLE_MS)
    }

    /** Literal field input bypasses the decoder, calculator, learning and candidate snapshots. */
    private suspend fun routeDirectFieldKey(key: String, shifted: Boolean, event: KeyEvent?): Boolean {
        val policy = service.editorInputPolicy
        // 号码框里打的编码字母只在接着打字母时留着（见 [typeFieldPhraseCode]）。
        if (key.length != 1 || !key[0].isLetter()) fieldPhraseCode = ""
        when {
            key == "ime_switch" -> return policy.locksNativeInput
            key in setOf("shift", "mode_change", "abc", "number", "common_symbol") -> return false
            key.startsWith("hardware_candidate_") -> {
                if (event != null && isHardwareArrow(event.keyCode)) withEditor {
                    service.schemaController.moveHardwareCursor(event)
                }
            }
            key == "\t" && event != null -> withEditor {
                service.currentInputConnection?.let { connection ->
                    connection.sendKeyEvent(event)
                    connection.sendKeyEvent(KeyEvent.changeAction(event, KeyEvent.ACTION_UP))
                }
            }
            key == "enter" -> withEditor { performIdleEnter() }
            key == "clear_all" -> withEditor {
                // Never read or retain a password in the clear/undo buffer.
                service.lastClearedText = ""
                service.lastClearedComposition = null
                service.lastClearedDocument = null
                service.lastSwipeDelete = null
                service.currentInputConnection?.let { connection ->
                    if (com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(service).getBoolean(
                            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.CLEAR_BEFORE_CURSOR_ONLY_KEY, false)) {
                        // 「只清空光标前的内容」：不读密码，删掉选中的和光标前的，光标后的留着。
                        connection.beginBatchEdit()
                        try {
                            connection.commitText("", 1)
                            connection.deleteSurroundingText(XimeInputMethodService.SAFE_TEXT_LIMIT, 0)
                        } finally {
                            connection.endBatchEdit()
                        }
                    } else if (connection.performContextMenuAction(android.R.id.selectAll)) connection.commitText("", 1)
                }
            }
            key == "undo_clear" || key == "clear_composition" || key == "emoji" -> Unit
            else -> {
                val literal = when (key) {
                    "space" -> " "
                    "word_separator" -> "'"
                    // 数字键盘左栏、数字行里自己填的多字内容（手机号、短语）照填的字上屏（12-02 群友：登录页手机号框里
                    // 把左栏改成手机号，点了没反应）。以前这里只认一个字，多字的一律当功能键丢掉。框收不下的字（中文）照旧不上。
                    else -> if (key.length == 1) { if (shifted) key.uppercase() else key }
                        else if (DirectFieldPhrases.isCellText(key, sideCellTexts())) key else ""
                }
                if (typeFieldPhraseCode(literal)) return true
                fieldPhraseCode = ""
                commitDirectFieldLiteral(literal)
                // 上屏时已清过候选栏；邮箱框接着可能给了邮箱后缀，别再清掉。
                if (literal.isNotEmpty()) return true
            }
        }
        withEditor {
            service.predictionManager.invalidatePendingPredictions()
            service.candidateState.value = CandidateState()
        }
        return true
    }

    /** Not a paste API: only a keyboard key or explicit keyboard-symbol gesture uses it. */
    internal suspend fun commitDirectFieldLiteral(text: String): Boolean {
        // 电话、数字框打的数字也给数字短语和记下的常用号码：短语表、号码在这里读（按键队列里，不在主线程），没变时不重读。
        val offers = offersDirectFieldDigitPhrases(text)
        val phrases = if (offers && DigitPhrases.isEnabled(service)) DigitPhrases.phrases(service) else emptyList()
        val numbers = if (offers && NumberHistory.isEnabled(service)) NumberHistory.load(service) else null
        return commitDirectFieldLiteral(text, phrases, numbers)
    }

    /** 按键填进密码、号码、数字框；一段里数字和别的字符混着时先后不乱（[KeyFieldText]）。 */
    private fun typeInKeyField(literal: String) = KeyFieldText.type(literal, periodIsKey(),
        key = { service.sendKeyChar(it) },
        period = { service.sendDownUpKeyEvents(KeyEvent.KEYCODE_PERIOD) },
        whole = { service.currentInputConnection?.commitText(it, 1) })

    /** 数字框的小数点也按键发（KEYCODE_PERIOD）：只认按键的价格框收不到 commitText 的「.」（#92）。 */
    private fun periodIsKey() = service.editorInputPolicy.field.kind == EditorFieldPolicy.Kind.NUMBER

    /** 数字键盘左栏、数字行上现在的各格（没改过就是默认的 + - * / 和 1-0）。 */
    private fun sideCellTexts(): List<String> {
        val prefs = SettingsPreferences.getPrefsPublic(service)
        return listOf(com.kingzcheung.xime.ui.keyboard.SideSymbolTarget.NUMBER,
            com.kingzcheung.xime.ui.keyboard.SideSymbolTarget.NUMBER_ROW).flatMap { target ->
            target.resolve(com.kingzcheung.xime.ui.keyboard.SideSymbolTarget.parse(prefs.getString(target.prefKey, null)))
        }
    }

    private suspend fun commitDirectFieldLiteral(text: String,
        phrases: List<com.kingzcheung.xime.settings.DictEntry>, numbers: NumberMemory?): Boolean = withEditor {
        if (!usesDirectFieldInput) return@withEditor false
        val literal = service.editorInputPolicy.field.typedLiteral(text)
        service.predictionManager.invalidatePendingPredictions()
        service.candidateState.value = CandidateState()
        if (literal.isEmpty()) return@withEditor true
        if (service.editorInputPolicy.field.kind in keyEventFieldKinds) {
            // PIN views in secure apps (e.g. Samsung Secure Folder, bank SDKs) ignore commitText and
            // only handle key events. sendKeyChar sends digits as KEYCODE_0..9, as stock IMEs do,
            // and still commits any other character as text.
            if (service.currentInputConnection == null) return@withEditor false
            typeInKeyField(literal)
            val hasQuickPhrases = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(service).hasAnyItems()
            if (phrases.isNotEmpty() || numbers != null || hasQuickPhrases) offerDirectFieldDigitPhrases(phrases, numbers)
            return@withEditor true
        }
        val committed = service.currentInputConnection?.commitText(literal, 1) == true
        // 邮箱框里打 @ 和后面的字：给对得上的邮箱后缀（默认开）。
        if (committed && service.editorInputPolicy.field.kind == EditorFieldPolicy.Kind.ADDRESS) offerEmailSuffixes()
        committed
    }

    /** 电话框、数字框：这两种框里打的数字给数字短语（11-28 群友：手机号框强制弹数字键盘，短语就没了）。 */
    private val digitPhraseFieldKinds = setOf(EditorFieldPolicy.Kind.PHONE, EditorFieldPolicy.Kind.NUMBER)

    /**
     * 号码框里用英文键盘打的、框里放不下的字母，当「我的短语」的编码记着（11-29 群友：手机号设成了字母编码的短语，
     * 中文键盘按三下就出；手机号框只给数字和英文键盘，以前一个字母也不进框，短语打不出来）。
     * 编码正好对上、内容框里收得下的短语放到候选栏，点了填进框。打了别的键、退格删光、选了短语、换了输入框就清掉。
     */
    @Volatile private var fieldPhraseCode = ""

    /** 号码框：电话框，和提示字、字段名像填手机号的数字框。 */
    private fun isNumberEntryField(): Boolean {
        val field = service.editorInputPolicy.field
        if (field.kind == EditorFieldPolicy.Kind.PHONE) return true
        if (field.kind != EditorFieldPolicy.Kind.NUMBER) return false
        val info = service.currentInputEditorInfo
        return DigitPhrases.namesPhone(info?.hintText, info?.fieldName)
    }

    /** 号码框里打的这个字母框里放不下：记进编码、给对得上的短语，返回 true；别的情况返回 false 照常处理。按键队列里调用。 */
    private suspend fun typeFieldPhraseCode(literal: String): Boolean {
        val c = literal.singleOrNull() ?: return false
        val field = service.editorInputPolicy.field
        if (c.lowercaseChar() !in 'a'..'z' || field.kind !in digitPhraseFieldKinds || field.typedLiteral(literal).isNotEmpty() ||
            service.hasHardwareKeyboard || !DigitPhrases.isEnabled(service)) return false
        val phrases = DigitPhrases.fieldPhrases(service)
        withEditor { showFieldPhraseCode((fieldPhraseCode + c).takeLast(32), phrases) }
        return true
    }

    /** 按 [code] 给号码框的短语；没有对得上的就收起候选栏。主线程调用。 */
    private fun showFieldPhraseCode(code: String, phrases: List<com.kingzcheung.xime.settings.DictEntry>) {
        fieldPhraseCode = code
        val field = service.editorInputPolicy.field
        val words = if (service.isSecretEditor()) emptyList()
            else DigitPhrases.forFieldCode(code, phrases) { field.typedLiteral(it) == it }
        service.predictionManager.invalidatePendingPredictions()
        service.candidateState.value = CandidateState(associationCandidates = words, fieldPhrases = words)
    }

    /** 号码框里退格：打着编码字母时删掉最后一个字母、重新给短语，返回 true；没在打编码返回 false 照常退格。主线程调用。 */
    private fun deleteFieldPhraseCode(): Boolean {
        val code = fieldPhraseCode
        if (code.isEmpty() || !usesDirectFieldInput) return false
        showFieldPhraseCode(code.dropLast(1), DigitPhrases.cachedFieldPhrases())
        return true
    }

    /**
     * 号码框（电话框、像填手机号的数字框）弹出键盘、框里还空着：内容放得进这个框的号码短语（手机号、座机，编码是什么都行）
     * 直接放到候选栏，点一下填好，不用切键盘、不用打编码（11-29 群友）。跟着「数字出短语」；剪贴板、验证码正显示着时不盖掉。
     * [phrases] 在引擎队列里读好（[DigitPhrases.fieldPhrases]）。主线程调用。
     */
    internal fun offerEmptyFieldPhrases(phrases: List<com.kingzcheung.xime.settings.DictEntry>) {
        fieldPhraseCode = ""
        if (phrases.isEmpty() || !usesDirectFieldInput || service.hasHardwareKeyboard || service.isSecretEditor()) return
        if (!isNumberEntryField()) return
        val state = service.candidateState.value
        if (state.isShowingRecentClipboard || state.isComposing || state.associationCandidates.isNotEmpty()) return
        val ic = service.currentInputConnection ?: return
        val empty = runCatching {
            ic.getTextBeforeCursor(1, 0).isNullOrEmpty() && ic.getTextAfterCursor(1, 0).isNullOrEmpty()
        }.getOrDefault(false)
        if (!empty) return
        val field = service.editorInputPolicy.field
        val words = DigitPhrases.forEmptyField(phrases) { field.typedLiteral(it) == it }
        if (words.isEmpty()) return
        service.predictionManager.invalidatePendingPredictions()
        service.candidateState.value = state.copy(associationCandidates = words, fieldPhrases = words)
    }

    /** 号码框里点候选栏的号码短语：和打字一样按键填进框（只认按键的框收不到 commitText），打过的编码字母本来就没进框。主线程调用。 */
    private fun selectFieldPhrase(state: CandidateState, index: Int): Boolean {
        val word = state.associationCandidates.getOrNull(index) ?: return false
        fieldPhraseCode = ""
        service.predictionManager.invalidatePendingPredictions()
        service.candidateState.value = CandidateState()
        val literal = service.editorInputPolicy.field.typedLiteral(word)
        if (literal.isEmpty() || service.currentInputConnection == null) return false
        typeInKeyField(literal)
        return true
    }

    /** 这次在直接上屏的框里打的字要不要给数字短语：开关开着、电话或数字框、打的是数字、不是实体键盘（数字键要选候选）。 */
    private fun offersDirectFieldDigitPhrases(text: String): Boolean =
        text.lastOrNull()?.let { it in '0'..'9' || it in '０'..'９' } == true &&
            service.editorInputPolicy.field.kind in digitPhraseFieldKinds &&
            !service.hasHardwareKeyboard && (DigitPhrases.isEnabled(service) || NumberHistory.isEnabled(service))

    /**
     * 电话、数字框打完一个数字后：光标前那串数字正好是「我的短语」的编码时放到候选栏，和普通输入框的「数字出短语」一样
     * （编码打全才出）。框里收不下的短语（邮箱、带字母的）不给。数字是按键发的，应用按顺序处理完才回答读光标前的字，
     * 所以这里读到的已经带着刚打的数字。主线程调用。
     */
    private fun offerDirectFieldDigitPhrases(phrases: List<com.kingzcheung.xime.settings.DictEntry>, numbers: NumberMemory?) {
        if (service.isSecretEditor()) return
        val ic = service.currentInputConnection ?: return
        if (runCatching { !ic.getSelectedText(0).isNullOrEmpty() }.getOrDefault(true)) return
        val before = runCatching { ic.getTextBeforeCursor(DigitPhrases.CONTEXT_LENGTH, 0)?.toString() }.getOrNull()
        val typed = DigitPhrases.typedDigits(before) ?: return
        val field = service.editorInputPolicy.field
        // 「我的短语」和记下的常用号码（12-02 群友：登录页手机号框也要能出常用号码）；这类框里不记号码，以前就不记。
        val words = digitWords(typed, phrases, numbers).filter { field.typedLiteral(it) == it }
        if (words.isEmpty()) return
        service.predictionManager.invalidatePendingPredictions()
        // 联想上下文对上光标前的文字：光标更新时才不会当成上下文变了，把短语清掉。
        service.predictionManager.replaceCommittedText(before.orEmpty())
        service.candidateState.value = CandidateState(associationCandidates = words, digitPhrases = words, digitPhraseText = typed)
    }

    /**
     * 电话、数字框里点候选栏的数字短语：光标前还是给短语时那串数字，就删掉它、把短语打进去。
     * 和打字一样按键发（只认按键的框收不到 commitText）。光标前已经对不上就只收起，不追加整条短语。主线程调用。
     */
    private fun selectDirectFieldDigitPhrase(state: CandidateState, index: Int): Boolean {
        val word = state.associationCandidates.getOrNull(index) ?: return false
        val ic = service.currentInputConnection ?: return false
        val before = runCatching { ic.getTextBeforeCursor(DigitPhrases.CONTEXT_LENGTH, 0)?.toString() }.getOrNull()
        service.predictionManager.invalidatePendingPredictions()
        service.candidateState.value = CandidateState()
        if (DigitPhrases.typedDigits(before) != state.digitPhraseText) return false
        val literal = service.editorInputPolicy.field.typedLiteral(com.kingzcheung.xime.settings.PhraseLineBreaks.typed(word))
        if (literal.isEmpty()) return false
        if (KeyFieldText.allKeys(literal, periodIsKey())) {
            repeat(state.digitPhraseText.length) { service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }
            typeInKeyField(literal)
        } else {
            // 短语里有别的字符（0571-8888）：退格按键发、字符用 commitText 会乱，删和写都走输入连接。
            ic.beginBatchEdit()
            ic.deleteSurroundingText(state.digitPhraseText.length, 0)
            ic.commitText(literal, 1)
            ic.endBatchEdit()
        }
        return true
    }

    /**
     * 打 @ 时给邮箱后缀（默认开，见 [EmailSuffixes]）：光标前是「邮箱名@…」就把对得上的后缀放到候选栏；
     * 接着打的字对不上了就收起这一组。开关关着时不读输入框；密码框、键盘里的面板输入框、打着拼音时不给。主线程调用。
     */
    private fun offerEmailSuffixes() {
        if (!SettingsPreferences.getPrefsPublic(service).getBoolean(EmailSuffixes.PREF_KEY, true)) return
        if (service.uiState.value.inputTarget.isInternal || service.isSecretEditor()) return
        // 接着实体键盘时数字键、空格会选候选栏上的词：打 126.com 的 1 会选走 qq.com，不给。
        if (service.hasHardwareKeyboard) return
        val state = service.candidateState.value
        if (state.isComposing || state.inputText.isNotEmpty() || service.t9PartialSegments.isNotEmpty()) return
        val ic = service.currentInputConnection ?: return
        val before = runCatching { ic.getTextBeforeCursor(EmailSuffixes.CONTEXT_LENGTH, 0)?.toString() }.getOrNull() ?: return
        val domains = EmailSuffixes.suggestions(before)
        if (domains.isEmpty()) {
            if (EmailSuffixes.isSuggestionList(state.associationCandidates))
                service.candidateState.value = state.copy(associationCandidates = emptyList())
            return
        }
        service.predictionManager.invalidatePendingPredictions()
        // 密码管理器的建议有独立 Surface，必须在显示邮箱后缀前撤下，避免挡住点击。
        service.dismissInlineSuggestions()
        // 联想上下文对上光标前的文字：光标更新时才不会当成上下文变了，把后缀清掉。
        service.predictionManager.replaceCommittedText(before)
        service.candidateState.value = state.copy(associationCandidates = domains, pendingEnglishText = "",
            isShowingRecentClipboard = false)
    }

    /** 屏幕键盘、角标、长按和符号面板打的 @ 上屏之后，或给着后缀时接着打的数字、点（不在邮箱框）：重新给邮箱后缀。 */
    internal suspend fun offerEmailSuffixesAfterAt() = withEditor { offerEmailSuffixes() }

    /**
     * 数字上屏之后（数字键盘、数字行、角标）：光标前那串数字对得上「我的短语」的编码开头时把短语放到候选栏（默认开，见 [DigitPhrases]），
     * 打过两次以上的常用数字也放进这一组（默认开，见 [NumberHistory]）。
     * 两个开关都关着时不读短语表也不读输入框。短语表、记下的数字在按键队列里读（只读一次），输入框在主线程读。
     */
    internal suspend fun offerDigitPhrases() {
        val numbers = if (NumberHistory.isEnabled(service)) NumberHistory.load(service) else null
        val phrases = if (DigitPhrases.isEnabled(service)) DigitPhrases.phrases(service) else emptyList()
        val hasQuickPhrases = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(service).hasAnyItems()
        if (phrases.isEmpty() && numbers == null && !hasQuickPhrases) return
        val finished = withEditor { showDigitPhrases(phrases, numbers) }
        // 上一串打完了的数字：记一次（文件在后台写）。
        finished?.let { NumberHistory.record(service, it) }
    }

    /**
     * 英文词后面接着点的数字（Abc 上屏后点 1 2 3，2026-11-25 他问 Abc123 能不能记住）：光标前是「字母 + 数字」时连起来记进
     * 英文记忆，之后打 abc 由 lua/cyime_en_memory.lua 补全出 Abc123。只在记英文的键盘（26 键拼音、双拼、英文单词），
     * 无痕、密码框、键盘里的面板输入框不记。
     */
    internal suspend fun rememberEnglishDigits() {
        if (!service.uiState.value.typesEnglishCapitals() ||
            com.kingzcheung.xime.settings.IncognitoState.active) return
        val before = withEditor {
            if (service.uiState.value.inputTarget.isInternal || service.isSecretEditor()) null
            else runCatching { service.currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() }.getOrNull()
        } ?: return
        val (word, digits) = com.kingzcheung.xime.settings.EnglishWordMemory.wordWithDigits(before) ?: return
        com.kingzcheung.xime.settings.EnglishWordMemory.rememberWithDigits(
            com.kingzcheung.xime.settings.SchemaManager.getRimeDir(service), word, digits)
    }

    /** 跟着光标前正在打的那串数字，打完才记（见 [NumberHistory]）。主线程用。 */
    private val numberRun = NumberRunTracker()

    /**
     * 退格前：光标前还是正在打的那串数字时丢掉（在改它），已经打完、接着打了别的时把它记下（见 [NumberRunTracker.onDelete]）。
     * 没有跟着的数字时不读输入框，退格不多一次读取。主线程调用。
     */
    private fun finishNumberRunBeforeDelete() {
        if (!numberRun.pending) return
        val before = runCatching {
            service.currentInputConnection?.getTextBeforeCursor(DigitPhrases.CONTEXT_LENGTH, 0)?.toString()
        }.getOrNull()
        val finished = numberRun.onDelete(before) ?: return
        // 跟着数字时已经读过记下的号码（loaded 不为 null），这里不碰文件；文件在后台写。
        if (!NumberHistory.isEnabled(service) || NumberHistory.loaded() == null ||
            com.kingzcheung.xime.settings.IncognitoState.active) return
        NumberHistory.record(service, finished)
    }

    /** 打数字给的那一组：独立常用语（含前 3 位自动联想与快捷码）→「我的短语」→ 记下的常用数字。 */
    private fun digitWords(typed: String, phrases: List<com.kingzcheung.xime.settings.DictEntry>, numbers: NumberMemory?): List<String> {
        val code = DigitPhrases.code(typed)
        val quickPhrases = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(service).suggestForDigits(code)
        val learned = numbers?.suggestions(code).orEmpty()
        return (quickPhrases + DigitPhrases.matching(code, phrases) + learned).distinct().take(DigitPhrases.LIMIT)
    }

    /**
     * 光标前打的那串和给它的一组：光标前是带横杠的号码（090-1234）、对得上记下的号码时按整串给（点了换掉整串），
     * 不然和以前一样按最后那串数字给。对不上时返回 null。
     */
    private fun digitWordsFor(before: String?, phrases: List<com.kingzcheung.xime.settings.DictEntry>,
                              numbers: NumberMemory?): Pair<String, List<String>>? {
        NumberRunTracker.hyphenRun(before)?.let { run ->
            val learned = numbers?.suggestions(NumberRunTracker.code(run)).orEmpty()
            if (learned.isNotEmpty()) return run to learned.take(DigitPhrases.LIMIT)
        }
        val typed = DigitPhrases.typedDigits(before) ?: return null
        return digitWords(typed, phrases, numbers).takeIf { it.isNotEmpty() }?.let { typed to it }
    }

    /** 光标前那串还是给候选时那一串（整串，不只是结尾对得上：11 不能换掉 1 的短语；带横杠的连横杠）。 */
    private fun digitRunStillTyped(before: String?, typed: String): Boolean =
        DigitPhrases.typedDigits(before) == typed || NumberRunTracker.hyphenRun(before) == typed

    /**
     * 光标前读一段给打数字出短语用；有选区、密码框、键盘里的面板输入框、实体键盘、终端、打着字或在算式里时返回 null。
     * [inCalculation] 为 true 时算式里也读（只用来跟带横杠的号码，不给短语）。主线程调用。
     */
    private fun digitPhraseContext(inCalculation: Boolean = false): String? {
        if (service.uiState.value.inputTarget.isInternal || service.isSecretEditor() || service.hasHardwareKeyboard) return null
        if (!service.supportsEnglishCandidateReplace() || (!inCalculation && service.calculatorEngine.isActive())) return null
        val state = service.candidateState.value
        if (state.isComposing || state.inputText.isNotEmpty() || state.pendingEnglishText.isNotEmpty() ||
            service.t9PartialSegments.isNotEmpty()) return null
        val ic = service.currentInputConnection ?: return null
        if (runCatching { !ic.getSelectedText(0).isNullOrEmpty() }.getOrDefault(true)) return null
        val before = runCatching { ic.getTextBeforeCursor(DigitPhrases.CONTEXT_LENGTH, 0)?.toString() }.getOrNull() ?: return null
        // 邮箱 @ 后面打的数字（abc@1 → 163.com）归邮箱后缀管。
        return before.takeIf { EmailSuffixes.typedDomain(it) == null }
    }

    /** 返回上一串已经打完、该记下的常用数字（没开「联想常用数字」或没有时为 null）。 */
    private fun showDigitPhrases(phrases: List<com.kingzcheung.xime.settings.DictEntry>, numbers: NumberMemory?): String? {
        // 数字键盘打到横杠后计算器会把 090-1 当成减法：这时候选栏给计算结果，但带横杠的号码照样跟着，打完按号码记。
        val calculating = service.calculatorEngine.isActive()
        val before = digitPhraseContext(inCalculation = numbers != null)
        // 算式里的数字（不是带横杠的号码）、无痕时打的数字不记；这一串也丢掉，不接着算。
        val finished = when {
            numbers == null -> null
            com.kingzcheung.xime.settings.IncognitoState.active ||
                calculating && NumberRunTracker.hyphenRun(before) == null -> { numberRun.reset(); null }
            else -> numberRun.onDigit(before)
        }
        val shown = if (calculating) null else digitWordsFor(before, phrases, numbers)
        if (before == null || shown == null) {
            // 接着打的数字对不上了：收起上一位给的那一组，别留着换错数字。
            if (service.candidateState.value.isDigitPhraseList) service.candidateState.value = service.candidateState.value.copy(
                associationCandidates = emptyList(), digitPhrases = emptyList(), digitPhraseText = "")
            return finished
        }
        service.predictionManager.invalidatePendingPredictions()
        val (typed, words) = shown
        // 联想上下文对上光标前的文字：光标更新时才不会当成上下文变了，把短语清掉。
        service.predictionManager.replaceCommittedText(before)
        service.candidateState.value = service.candidateState.value.copy(associationCandidates = words,
            digitPhrases = words, digitPhraseText = typed, pendingEnglishText = "", isShowingRecentClipboard = false)
        return finished
    }

    /** 退格删掉一位后按剩下的数字重新给短语（[remaining] 是删后光标前的文字）；对不上就收起这一组。主线程调用。 */
    private fun refreshDigitPhrasesAfterDelete(remaining: String) {
        val numbers = if (NumberHistory.isEnabled(service)) NumberHistory.loaded() else null
        val phrases = if (DigitPhrases.isEnabled(service)) DigitPhrases.cachedPhrases() else emptyList()
        val shown = digitWordsFor(remaining, phrases, numbers)
        val words = shown?.second.orEmpty()
        service.predictionManager.replaceCommittedText(remaining)
        service.candidateState.value = service.candidateState.value.copy(associationCandidates = words,
            digitPhrases = words, digitPhraseText = shown?.first.orEmpty())
    }

    /** 点候选栏上打数字给的短语：把光标前那串数字换成它；光标前已经不是那串数字就什么都不做（不追加整条短语）。主线程调用。 */
    private fun selectDigitPhrase(state: CandidateState, index: Int): Boolean {
        val word = state.associationCandidates.getOrNull(index) ?: return false
        service.predictionManager.invalidatePendingPredictions()
        englishAutoSpace.disarm()
        // 韩语音节正处于组合区时先定格，避免随后补全 commitText 把当前音节覆盖掉。
        if (hangul.isActive) finishHangulComposition(finishSpan = true)
        // 光标前整串数字还是给短语时那一串（不只是结尾对得上：11 不能换掉 1 的短语）。
        val before = runCatching {
            service.currentInputConnection?.getTextBeforeCursor(DigitPhrases.CONTEXT_LENGTH, 0)?.toString()
        }.getOrNull()
        val replaced = digitRunStillTyped(before, state.digitPhraseText) &&
            service.replaceBeforeCursor(state.digitPhraseText, com.kingzcheung.xime.settings.PhraseLineBreaks.typed(word))
        service.candidateState.value = service.candidateState.value.copy(associationCandidates = emptyList(),
            digitPhrases = emptyList(), digitPhraseText = "")
        // 选了的就是整串，不再按打的那几位记；选的是记下的常用数字时多记一次。
        numberRun.reset()
        if (replaced && NumberHistory.isEnabled(service) && NumberHistory.loaded()?.contains(word) == true &&
            !com.kingzcheung.xime.settings.IncognitoState.active) NumberHistory.record(service, word)
        // 换掉的数字也是计算器正在记的那串，别让下一个运算符接到已经不在的数字上。
        if (replaced) service.calculatorEngine.clear()
        hardwareNavigation.clear()
        publishHardwareCandidateSelection()
        return replaced
    }

    /** 邮箱框里点候选栏的邮箱后缀：只补上还没打的那段；光标前已经对不上就什么都不做。主线程调用。 */
    private fun selectDirectFieldEmailSuffix(index: Int): Boolean {
        val state = service.candidateState.value
        val domain = state.associationCandidates.takeIf(EmailSuffixes::isSuggestionList)?.getOrNull(index) ?: return false
        val ic = service.currentInputConnection ?: return false
        val before = runCatching { ic.getTextBeforeCursor(EmailSuffixes.CONTEXT_LENGTH, 0)?.toString() }.getOrNull()
        service.predictionManager.invalidatePendingPredictions()
        service.candidateState.value = CandidateState()
        val rest = EmailSuffixes.remainder(before, domain)?.let(service.editorInputPolicy.field::typedLiteral)
        return !rest.isNullOrEmpty() && ic.commitText(rest, 1)
    }

    /**
     * 候选栏上是邮箱后缀、没在打字时，这个键是不是接着打后缀：数字都算；字母只在中文、日语以外的拼音类键盘算
     * （英文键盘的字母另有入口）。九键数字是编码，不算。按键队列里调用，只看状态不读输入框。
     */
    private fun typesEmailDomainKey(key: String): Boolean {
        if (key.length != 1) return false
        val c = key[0]
        val digit = c in '0'..'9'
        if (!digit && c !in 'a'..'z' && c !in 'A'..'Z') return false
        val candidates = service.candidateState.value
        if (!EmailSuffixes.isSuggestionList(candidates.associationCandidates)) return false
        if (candidates.isComposing || candidates.inputText.isNotEmpty() || service.t9PartialSegments.isNotEmpty()) return false
        val ui = service.uiState.value
        val english = ui.isAsciiMode || ui.inputProfile.typesLettersDirectly
        if (!digit && english) return false
        if (!english && isT9Schema(ui.currentSchemaId)) return false
        if (!english && ui.inputProfile.language != com.kingzcheung.xime.settings.InputLanguage.CHINESE) return false
        return english || ui.inputProfile.scheme != com.kingzcheung.xime.settings.InputScheme.ZHUYIN
    }

    /** 光标前接上 [text] 还对得上后缀就原样上屏并重新给后缀，返回 true；对不上返回 false，这个键照常处理。主线程调用。 */
    private fun commitEmailDomainKey(text: String): Boolean {
        val ic = service.currentInputConnection ?: return false
        val before = runCatching { ic.getTextBeforeCursor(EmailSuffixes.CONTEXT_LENGTH, 0)?.toString() }.getOrNull()
        if (!EmailSuffixes.continues(before, text)) return false
        service.predictionManager.invalidatePendingPredictions()
        englishAutoSpace.disarm()
        // 韩语音节正处于组合区时先定格，避免随后补全 commitText 把当前音节覆盖掉。
        if (hangul.isActive) finishHangulComposition(finishSpan = true)
        service.candidateState.value = service.candidateState.value.copy(associationCandidates = emptyList(), pendingEnglishText = "")
        if (!service.commitTextAndPredict(text, isPaste = false, allowPrediction = false).accepted) return true
        offerEmailSuffixes()
        return true
    }

    /** 普通输入框里点候选栏的邮箱后缀：把光标前「@ 已经打的」换成「@ 整个后缀」；光标前已经对不上就只收起。主线程调用。 */
    private fun selectEmailSuffix(domain: String): Boolean {
        service.predictionManager.invalidatePendingPredictions()
        englishAutoSpace.disarm()
        // 韩语音节正处于组合区时先定格，避免随后补全 commitText 把当前音节覆盖掉。
        if (hangul.isActive) finishHangulComposition(finishSpan = true)
        val before = runCatching {
            service.currentInputConnection?.getTextBeforeCursor(EmailSuffixes.CONTEXT_LENGTH, 0)?.toString()
        }.getOrNull()
        val replaced = EmailSuffixes.completion(before, domain)?.let { (typed, full) ->
            service.replaceBeforeCursor(typed, full)
        } == true
        // 数字键盘在 @ 后打的数字、点也进了计算器：换成后缀后别让下一个运算符接到它们上。
        if (replaced) service.calculatorEngine.clear()
        service.candidateState.value = service.candidateState.value.copy(pendingEnglishText = "", associationCandidates = emptyList())
        hardwareNavigation.clear()
        publishHardwareCandidateSelection()
        return replaced
    }

    private val keyEventFieldKinds = setOf(EditorFieldPolicy.Kind.NUMBER_PASSWORD, EditorFieldPolicy.Kind.NUMBER,
        EditorFieldPolicy.Kind.PHONE, EditorFieldPolicy.Kind.PASSWORD, EditorFieldPolicy.Kind.VISIBLE_PASSWORD)

    /** 实体键盘打字中（有编码或候选）；按键队列外读界面状态，和 Esc 的判断一样。 */
    internal fun hardwareComposing(): Boolean {
        val state = service.candidateState.value
        return state.isComposing || state.inputText.isNotEmpty() || state.preeditText.isNotEmpty() ||
            service.t9PartialSegments.isNotEmpty()
    }

    /** 注音（大千）中文输入：实体键盘上 , . / ; - 和数字行是注音键，标点在 Shift 上。 */
    internal fun zhuyinHardwareActive(): Boolean = service.uiState.value.let {
        !it.isAsciiMode && it.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.ZHUYIN
    }

    internal fun handleHardwareCandidateKey(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && hasPendingCandidateCommit) {
            cancelRejectedCommit()
            return true
        }
        if (service.inputReadiness.ticket() == null) {
            // Editor navigation does not require a decoder. Esc must never become
            // an Android window-dismiss key, even while the engine is starting.
            if (isHardwareArrow(keyCode)) {
                service.schemaController.moveHardwareCursor(event)
                return true
            }
            return keyCode == KeyEvent.KEYCODE_ESCAPE
        }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            val state = service.candidateState.value
            val hasDismissible = state.isComposing || state.inputText.isNotEmpty() || state.preeditText.isNotEmpty() ||
                service.t9PartialSegments.isNotEmpty() || state.associationCandidates.isNotEmpty() ||
                state.pendingEnglishText.isNotEmpty() || service.predictionManager.hasPendingPrediction
            if (!hasDismissible) return false
        }
        val key = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "hardware_candidate_left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "hardware_candidate_right"
            KeyEvent.KEYCODE_DPAD_UP -> "hardware_candidate_up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "hardware_candidate_down"
            KeyEvent.KEYCODE_ESCAPE -> "hardware_candidate_cancel"
            KeyEvent.KEYCODE_SPACE -> "space"
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
            else -> if (hardwareCandidateDigitIndex(keyCode, event.isShiftPressed) != null)
                keyCodeToKey(keyCode, false) ?: return false else return false
        }
        handleKeyPress(key, event.isShiftPressed, hardwareEvent = KeyEvent(event))
        return true
    }

    internal fun releaseHardwareCandidateKey(keyCode: Int) {
        val key = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> HardwareCandidateKey.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> HardwareCandidateKey.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> HardwareCandidateKey.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> HardwareCandidateKey.DOWN
            else -> return
        }
        postRimeJob { hardwareNavigation.releasePress(key) }
    }

    /** Touch arrow buttons navigate candidates; physical arrows always edit the text. */
    internal fun moveHardwareCandidate(direction: Int) {
        val code = if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        postRimeJob {
            if (!hasPendingCandidateCommit) {
                processHardwareCandidateKey(KeyEvent(KeyEvent.ACTION_DOWN, code), pageAtBoundary = true)
            }
            hardwareNavigation.releasePress(if (direction < 0) HardwareCandidateKey.LEFT else HardwareCandidateKey.RIGHT)
        }
    }

    /** 鼠标滚轮在实体键盘候选上滚一格：和 - = 翻页一样（展开页开着时滚展开页）。 */
    internal fun wheelPageHardwareCandidates(direction: Int) {
        if (direction == 0) return
        postRimeJob {
            if (hasPendingCandidateCommit) return@postRimeJob
            if (service.keyboardViewModel.candidatePageExpanded.value) {
                withEditor { service.expandedPageScroll(direction) }
            } else {
                val enginePaged = pageHardwareCandidates(service.candidateState.value, direction)
                if (enginePaged) withEditor { service.updateUI() }
            }
            withEditor { publishHardwareCandidateSelection() }
        }
    }

    internal fun hardwareCandidateHighlight(
        state: CandidateState,
        english: Boolean,
        predictionPending: Boolean = false,
    ): Int {
        // 英文直接输入的补全只能点：空格照打空格、数字照打数字，不标高亮，免得看着像空格能上屏它（#526）。
        if (english) return -1
        return hardwareCandidateSelection(state, english, predictionPending) ?: 0
    }

    internal fun hardwareCandidateSelection(
        state: CandidateState, english: Boolean, predictionPending: Boolean = false,
    ): Int? {
        val snapshot = hardwareCandidateSnapshot(state, english, predictionPending)
        return hardwareSelectionRevision.intValue.let { hardwareNavigation.selectedIndex(snapshot) }
    }

    internal fun resetHardwareCandidateSelection() {
        postRimeJob {
            hardwareNavigation.clear()
            withEditor { publishHardwareCandidateSelection() }
        }
    }

    private fun publishHardwareCandidateSelection() {
        hardwareSelectionRevision.intValue++
    }

    private fun hardwareCandidateSnapshot(
        state: CandidateState,
        english: Boolean,
        predictionPending: Boolean,
    ) = HardwareCandidateSnapshot(service.uiState.value.inputSessionId, service.uiState.value.inputProfile,
        state, english, predictionPending, service.predictionManager.lastCommittedText,
        associationLimit = service.hardwareAssociationLimit(),
        expanded = !service.uiState.value.isCompact && service.keyboardViewModel.candidatePageExpanded.value,
        singleCharOnly = service.keyboardViewModel.singleCharFilter.value,
        windowStart = if (service.uiState.value.isCompact) hardwareNavigation.windowStart(state) else 0,
        windowStep = if (service.uiState.value.isCompact) service.hardwareCandidateWindowStep(state) else HARDWARE_PAGE_SIZE,
        fixedStride = service.uiState.value.isCompact && service.isHardwareBottomDocked())

    /** The physical-keyboard candidate row drew [words] and [count] of them fit; paging follows it. */
    internal fun reportHardwareShown(words: List<String>, count: Int) {
        // 放得下几个变了：工具条按它重新分组（见 hardwareWindowSize），量完再画一次。在布局回调里调用，不能当场改状态。
        if (hardwareNavigation.reportShown(words, count)) service.mainHandler.post { hardwareSelectionRevision.intValue++ }
    }

    internal fun clearHardwareShown() {
        hardwareNavigation.clearShown()
    }

    internal fun hardwareMeasuredStep(state: CandidateState, start: Int): Int = hardwareSelectionRevision.intValue.let {
        hardwareNavigation.step(state, start)
    }

    /** 工具条这一组按几个分（贴底可横向滑动条固定保留整组编号；悬浮卡片按放得下的个数分）。 */
    internal fun hardwareWindowStep(state: CandidateState, start: Int): Int = hardwareSelectionRevision.intValue.let {
        if (service.uiState.value.isCompact) service.hardwareCandidateWindowStep(state, start) else HARDWARE_PAGE_SIZE
    }

    /** First engine-page index the physical-keyboard toolbar shows; read in composition, so window moves redraw it. */
    internal fun hardwareWindowStart(state: CandidateState): Int = hardwareSelectionRevision.intValue.let {
        if (service.uiState.value.isCompact) hardwareNavigation.windowStart(state) else 0
    }

    @Volatile private var pendingCandidateCommit: PendingCandidateCommit? = null

    /** 长按候选里的表情选的肤色：这次选词上屏时把 [base] 换成 [toned]（[selectEmojiCandidateTone]）。 */
    private class EmojiToneChoice(val base: String, val toned: String, val inputSessionId: Long)
    @Volatile private var emojiTone: EmojiToneChoice? = null
    internal val hasPendingCandidateCommit: Boolean get() = pendingCandidateCommit != null

    internal fun discardPendingCandidateCommit() {
        pendingCandidateCommit = null
        service.uiState.value = service.uiState.value.copy(rejectedCommitText = null)
    }

    internal fun retryRejectedCommit() {
        val pending = pendingCandidateCommit ?: return
        if (!service.inputReadiness.accepts(pending.owner.admission) ||
            service.uiState.value.inputSessionId != pending.owner.editor) {
            discardPendingCandidateCommit()
            return
        }
        pending.owner.runInline {
            postRimeJob {
                if (pendingCandidateCommit === pending) deliverCandidateCommit(pending)
            }
        }
    }

    internal fun cancelRejectedCommit() {
        val pending = pendingCandidateCommit ?: return
        if (!service.inputReadiness.accepts(pending.owner.admission) ||
            service.uiState.value.inputSessionId != pending.owner.editor) {
            discardPendingCandidateCommit()
            return
        }
        pending.owner.runInline {
            postRimeJob {
                if (pendingCandidateCommit !== pending) return@postRimeJob
                clearInputStateForKeys()
                withEditor { discardPendingCandidateCommit() }
            }
        }
    }

    private fun commandOwner(admission: Long): InputCommandOwner {
        val editor = service.uiState.value.inputSessionId
        return InputCommandOwner(admission, editor) {
            if (!service.inputReadiness.accepts(admission) || service.uiState.value.inputSessionId != editor) {
                throw kotlinx.coroutines.CancellationException("Expired input command")
            }
        }
    }

    /** Called at the Main user-operation boundary, before work enters the input queue. */
    internal fun captureInputContext(): kotlin.coroutines.CoroutineContext {
        val inherited = InputCommandOwner.current.get()
        if (inherited != null) return inherited.context()
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        val admission = service.inputReadiness.ticket()
            ?: throw kotlinx.coroutines.CancellationException("Input is not ready")
        return commandOwner(admission).context()
    }

    @Volatile private var englishCompletionPending: String? = null
    private val englishCompletionSequence = java.util.concurrent.atomic.AtomicLong()
    private var englishCacheSession = -1L
    private var englishCacheMode: Pair<String, Boolean>? = null
    private val englishCompletionCache = object : LinkedHashMap<String, List<String>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 8
    }

    internal fun refreshDirectWordCompletion() {
        englishCompletionSequence.incrementAndGet()
        englishCompletionPending = null
        englishCompletionCache.clear()
        val current = service.candidateState.value
        val ui = service.uiState.value
        if (current.pendingEnglishText.isEmpty() || !(ui.isAsciiMode || ui.inputProfile.typesLettersDirectly)) return
        if (EmailSuffixes.isSuggestionList(current.associationCandidates)) return
        val updated = current.copy(associationCandidates = emptyList(), englishFirstCompletionPending = false,
            englishCompletionOff = !SettingsPreferences.isDirectWordCompletionEnabled(service))
        service.candidateState.value = updated
        requestEnglishCompletions(updated)
    }

    private fun cachedEnglishCompletions(pending: String): List<String>? {
        val session = service.uiState.value.inputSessionId
        val mode = service.uiState.value.let { it.currentSchemaId to it.isAsciiMode }
        if (englishCacheSession != session || englishCacheMode != mode) {
            englishCompletionCache.clear(); englishCacheSession = session; englishCacheMode = mode
        }
        return englishCompletionCache[pending]
    }

    private fun englishOptionsAllowed(): Boolean {
        val ui = service.uiState.value
        return englishDirectOptionsAllowed(ui.isAsciiMode, ui.inputProfile, service.isSecretEditor(),
            service.editorInputPolicy.field.scoped, ui.inputTarget.isInternal)
    }

    /** 英文（西、德、法、意…）打了一个字母或撇号后，按整个词要补全。 */
    internal fun requestEnglishCompletions(next: CandidateState) {
        val sequence = englishCompletionSequence.incrementAndGet()
        val english = englishOptionsAllowed()
        val prefs = SettingsPreferences.getPrefsPublic(service)
        val pending = next.pendingEnglishText
        val capitalI = pending == "i" && english && prefs.getBoolean(
            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.ENGLISH_CAPITAL_I_KEY, false)
        val spelling = next.englishCompletionOff && english &&
            pending.length >= com.kingzcheung.xime.association.TypoCorrection.MIN_LENGTH &&
            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.englishTypoCorrectionOn(prefs)
        if (service.isSecretEditor() || !next.englishReplaceSupported ||
            (next.englishCompletionOff && !capitalI && !spelling && !EnglishPhrases.isEnabled(service))) {
            englishCompletionPending = null
            val current = service.candidateState.value
            if (current.englishFirstCompletionPending && current.pendingEnglishText == next.pendingEnglishText)
                service.candidateState.value = current.copy(englishFirstCompletionPending = false)
            return
        }
        val session = service.uiState.value.inputSessionId
        englishCompletionPending = pending
        service.serviceScope.launch {
            val standalone = capitalI && withContext(Dispatchers.Main) {
                englishOptionsAllowed() && service.editorConnection()?.hasStandaloneEnglishI() == true
            }
            // 补全和拼错纠正按前一个词排（I'm fime → fine、of th → the）。一个词只读一次光标前的字：
            // 打第一个字母时读，接着打同一个词时用缓存（前一个词不会变），不每个键都多读一次。
            val previousWord: suspend () -> String? = {
                val cached = previousWordCache
                if (cached != null && cached.session == session && pending.length > 1 && pending.startsWith(cached.pending)) cached.word
                else withContext(Dispatchers.Main) {
                    if (service.uiState.value.inputTarget.isInternal) null
                    else runCatching {
                        service.currentInputConnection?.getTextBeforeCursor(pending.length + EnglishPreviousWord.SPAN, 0)?.toString()
                    }.getOrNull()
                }?.let { EnglishPreviousWord.before(it, pending) }.also { previousWordCache = PreviousWordCache(session, pending, it) }
            }
            val words = service.predictionManager.getDirectWordSuggestions(pending, english && (!capitalI || standalone),
                previousWord = previousWord)
            withContext(Dispatchers.Main) {
                val current = service.candidateState.value
                if (englishCompletionSequence.get() == sequence && current.pendingEnglishText == pending && service.uiState.value.inputSessionId == session && service.uiState.value.let {
                        it.isAsciiMode || it.inputProfile.typesLettersDirectly }) {
                    if (englishCompletionPending == pending) englishCompletionPending = null
                    cachedEnglishCompletions(pending)
                    englishCompletionCache[pending] = words
                    service.candidateState.value = current.withEnglishWords(words, standalone && englishOptionsAllowed() && service.editorConnection()?.hasStandaloneEnglishI() == true)
                }
            }
        }
    }

    private class PreviousWordCache(val session: Any?, val pending: String, val word: String?)
    /** 正在打的词前面那个词（见 requestEnglishCompletions）；打新词的第一个字母时重读。 */
    @Volatile private var previousWordCache: PreviousWordCache? = null

    /** 正在候选栏里的英文下一词（#101）；选词时据此认出是它，选了或换了内容就作废。只在主线程读写。 */
    private var englishNextWordList: List<String>? = null

    /**
     * #101 英文下一词（12-14 起默认开）：英文打完 [word] 后光标前是「词 + 空格」时，候选栏给出常跟在后面的词。
     * 只管英文（直接上屏的英文、中文键盘切的英文），别的拉丁语言没有双词表；密码、网址邮箱框、面板里的输入框不出。
     * 查表在后台；查完光标前已不是「词 + 空格」、已经在打别的或候选栏有别的东西时不出。
     */
    private fun canSuggestEnglishNextWord(afterPick: Boolean = false): Boolean {
        if (!EnglishNextWords.isEnabled(service)) return false
        val ui = service.uiState.value
        // 英文单词方案（字母先进组字区）12-14 起也出：中文有上屏联想，英文哪种打法都要有下一词。
        val english = EnglishWordsCandidates.suggestsNextWord(ui.isAsciiMode, ui.inputProfile.language, ui.inputProfile.scheme)
        return SelectedEnglishCompletion.allowed(english, service.isSecretEditor(), ui.inputTarget.isInternal,
            service.editorInputPolicy.field.scoped, afterPick && com.kingzcheung.xime.settings.IncognitoState.active)
    }

    internal val selectedEnglishCompletion = SelectedEnglishCompletion()

    /**
     * 英文单词方案（12-14）：上屏后光标前是「词 + 空格」（开着选词后自动加空格，或上屏后自己按了空格）时出下一词，
     * 同直接上屏的英文。在主线程调。
     */
    private fun requestWordsSchemeNextWords() {
        val ui = service.uiState.value
        if (!typesEnglishWords(ui.inputProfile, ui.isAsciiMode)) return
        val before = runCatching {
            service.currentInputConnection?.getTextBeforeCursor(EnglishPreviousWord.SPAN, 0)?.toString()
        }.getOrNull() ?: return
        EnglishPreviousWord.before(before, "")?.let { requestEnglishNextWords(it) }
    }

    private fun requestEnglishNextWords(word: String, pick: SelectedEnglishCompletion.Pick? = null) {
        if (!canSuggestEnglishNextWord(afterPick = pick != null) || EnglishNextWords.key(word) == null) return
        val session = service.uiState.value.inputSessionId
        if (pick != null && pick.session != session) return
        val context = runCatching { captureInputContext() }.getOrNull() ?: return
        service.serviceScope.launch(context) {
            val words = withContext(Dispatchers.IO) {
                runCatching {
                    if (pick?.isShortcut { code -> EnglishPhrases.matching(code, EnglishPhrases.phrases(service)) } == true) emptyList()
                    else EnglishNextWords.predict(service, word)
                }.getOrDefault(emptyList())
            }
            if (words.isEmpty()) return@launch
            withEditor {
                val current = service.candidateState.value
                if (service.uiState.value.inputSessionId != session || current.pendingEnglishText.isNotEmpty() ||
                    current.isComposing || current.associationCandidates.isNotEmpty() || current.isShowingRecentClipboard) return@withEditor
                if (pick != null && (!selectedEnglishCompletion.isCurrent(pick) || !canSuggestEnglishNextWord(afterPick = true))) return@withEditor
                val before = runCatching { service.currentInputConnection?.getTextBeforeCursor(word.length + 1, 0)?.toString() }.getOrNull()
                if (before != "$word ") return@withEditor
                if (pick != null && !pick.matchesSpace(session, SelectedEnglishCompletion.caret(service.currentInputConnection), before)) return@withEditor
                englishNextWordList = words
                service.candidateState.value = current.copy(associationCandidates = words)
            }
        }
    }

    /**
     * 打单词时的撇号（Shift 键分词、逗号键分词、角标、长按都走这里）：光标前是正在打的词时，' 像字母一样上屏并接进这个词，
     * 补全接着按 what'、l'e 找（what's、l'eau）。英文短语编码所需的数字也接进当前词，其他数字照常上屏。
     */
    internal suspend fun commitWordContinuation(mark: String): Boolean {
        val next = withEditor {
            val state = service.uiState.value
            if (!state.isAsciiMode && !state.inputProfile.typesLettersDirectly) return@withEditor null
            val language = if (state.isAsciiMode) com.kingzcheung.xime.settings.InputLanguage.ENGLISH else state.inputProfile.language
            val current = service.candidateState.value
            if (mark.length == 1 && mark[0] in '0'..'9') {
                if (language != com.kingzcheung.xime.settings.InputLanguage.ENGLISH || current.pendingEnglishText.isEmpty() ||
                    !current.englishReplaceSupported || service.isSecretEditor() || service.editorInputPolicy.field.scoped ||
                    !EnglishPhrases.isEnabled(service) || EmailSuffixes.isSuggestionList(current.associationCandidates)) return@withEditor null
                val code = current.pendingEnglishText + mark
                val extendsPhrase = withContext(Dispatchers.IO) { EnglishPhrases.hasPrefix(code, EnglishPhrases.phrases(service)) }
                InputCommandOwner.requireOwner().requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
                if (!extendsPhrase || service.candidateState.value.pendingEnglishText != current.pendingEnglishText) return@withEditor null
                val before = runCatching {
                    service.currentInputConnection?.getTextBeforeCursor(current.pendingEnglishText.length, 0)?.toString()
                }.getOrNull()
                if (before != current.pendingEnglishText) return@withEditor null
            } else if (!markJoinsWord(mark, language, current.pendingEnglishText)) return@withEditor null
            service.predictionManager.invalidatePendingPredictions()
            val committed = commitEnglishLetter(current, mark, false, service::supportsEnglishCandidateReplace,
                completionOn = SettingsPreferences.isDirectWordCompletionEnabled(service)) {
                service.commitTextAndPredict(it, isPaste = false, allowPrediction = false).accepted
            }
            if (committed != null) {
                englishCompletionSequence.incrementAndGet()
                englishCompletionPending = committed.pendingEnglishText.takeIf { committed.englishReplaceSupported && !service.isSecretEditor() }
                service.candidateState.value = committed
            }
            // 编辑框没收下也算处理过了，不再当标点补打一次。
            committed ?: current
        } ?: return false
        if (next.pendingEnglishText.endsWith(mark)) requestEnglishCompletions(next)
        return true
    }

    /** 实体键盘：非英文、没在打字、光标前是数字且开启数字后自动半角时，. , : 照半角上屏（#527、#548）。 */
    private suspend fun keepsDigitSeparatorHalfWidth(key: String): Boolean =
        !service.uiState.value.isAsciiMode && service.t9PartialSegments.isEmpty() &&
            service.rimeEngine.readQueuedInput().isNullOrEmpty() &&
            SettingsPreferences.isDigitSmartPunctuationEnabled(service) &&
            digitSeparatorStaysHalfWidth(key, withEditor {
                runCatching { service.editorConnection()?.getTextBeforeCursor(1, 0) }.getOrNull() })

    /**
     * 实体键盘数字后的 . , :：照半角上屏；选的是全角标点且开着开关时记下来，接着打的不是数字就改成 。，、（[DigitSeparatorGuess]，11-25）。
     */
    private suspend fun commitDigitSeparator(key: String) {
        val committed = commitHardwareLiteral(key)
        if (committed && key.length == 1 && key[0] in ".,:") withEditor {
            if (service.textCommit.digitSeparatorAllowed() && service.textCommit.isFullWidthPunctuation())
                service.digitSeparatorGuess.arm(key[0], DigitSeparatorGuess.fullFor(key[0], service.textCommit.isJapaneseProfile()))
        }
    }

    private suspend fun <T> withEditor(block: suspend CoroutineScope.() -> T): T =
        withContext(Dispatchers.Main) {
            InputCommandOwner.requireOwner().requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
            block()
        }

    // 交给主线程的候选画面编到几号、画到几号。通道只留最新一份，所以比编号，不数个数。
    private val framesPublished = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var frameApplied = 0L

    /** 按键已经算完、画面还没画上去：这时 [CandidateState.isComposing] 还是按键前的样子。先看队列空没空，再看这个。 */
    internal val hasUnshownFrame: Boolean get() = framesPublished.get() != frameApplied

    private fun publishUi(block: suspend () -> Unit) {
        val owner = InputCommandOwner.requireOwner()
        val frame = framesPublished.incrementAndGet()
        service.uiEventChannel.trySend {
            try {
                if (service.inputReadiness.accepts(owner.admission) && service.uiState.value.inputSessionId == owner.editor) {
                    KeyLatencyProbe.handed()
                    withContext(owner.context()) { block() }
                    KeyLatencyProbe.applied()
                }
            } finally { frameApplied = frame }
        }
    }

    /**
     * 候选词变换（hotPath 插件能力）+ 发送 UI 更新。
     * 必须在 key-processing 线程调用：同步等插件至多 15ms；
     * 超时/失败/插件不干预（null）均回退原始候选（actions 为空 = 纯引擎语义）。
     */
    private fun sendTransformedResult(
        result: com.kingzcheung.xime.rime.RimeProcessResult,
        clearPreviousAssociation: Boolean = false,
        afterUpdate: (suspend () -> Unit)? = null,
    ) {
        auxCode.onResult(result)
        if (glideBatch.get() == true) return
        // 日语罗马音的显示归一化收口在 updateUIWithResult（刷新路径同样生效），此处不再单独加工
        val transformed = service.candidateTransform.transformFor(result)
        val state = service.uiState.value
        val caretSnapshot = if (!result.isAsciiMode && result.inputText.isNotEmpty() &&
            service.hasInlinePinyinCaretInside() && com.kingzcheung.xime.rime.PinyinEditBuffer.supports(state.currentSchemaId))
            service.rimeEngine.readPinyinEditSnapshot() else null
        KeyLatencyProbe.posted(result.inputText.length)
        publishUi {
            if (!service.rimeEngine.isCandidateRevisionCurrent(result.engineRevision)) return@publishUi
            if (clearPreviousAssociation) service.candidateState.value = service.candidateState.value.copy(associationCandidates = emptyList())
            service.sessionController.updateUIWithResult(
                transformed?.let { result.copy(candidates = it.candidates.toTypedArray()) } ?: result,
                transformed?.actions ?: emptyList()
            )
            if (caretSnapshot != null) service.showInlinePinyinCaret(caretSnapshot, state.inputSessionId, state.currentSchemaId)
            if (afterUpdate != null) afterUpdate()
        }
    }

    /** 英文选词后自动补的空格（默认关），只管紧接着的一个键，见 [EnglishAutoSpace]。 */
    internal val englishAutoSpace = EnglishAutoSpace()

    /**
     * 紧跟自动空格的键：空格不再多打，句末标点删掉词后多余空格（仅当「标点后自动加空格」开启时在标点后补空格），
     * 右括号去掉空格；返回 true 表示这个键已处理完。
     * 其他键、或光标前已不是刚上屏的“词+空格”时返回 false，键照常处理、空格保留。
     */
    internal suspend fun consumeEnglishAutoSpace(key: String): Boolean {
        if (EnglishAutoSpace.isNeutral(key)) return false
        val armed = englishAutoSpace.take() ?: return false
        val punctuationSpace = englishPunctuationSpaceEnabled()
        val replacement = EnglishAutoSpace.replacementFor(key, punctuationSpace) ?: return false
        return withEditor {
            if (service.uiState.value.inputTarget.isInternal) return@withEditor false
            val ic = service.currentInputConnection ?: return@withEditor false
            if (!ic.getSelectedText(0).isNullOrEmpty()) return@withEditor false
            val before = runCatching { ic.getTextBeforeCursor(armed.length, 0)?.toString() }.getOrNull()
            if (before != armed) return@withEditor false
            if (replacement.isEmpty()) return@withEditor true
            ic.beginBatchEdit()
            try {
                if (!ic.deleteSurroundingText(1, 0)) return@withEditor false
                // 宿主不收标点就把空格放回去，什么都不丢。
                if (!service.commitTextAndPredict(replacement, isPaste = false, allowPrediction = false).accepted) ic.commitText(" ", 1)
                // 开着「标点后自动加空格」时，换到标点后面的空格同样只管下一个键：连打 ... ?! 空格一直留在最后。
                else if (replacement.length == 2 && replacement[1] == ' ' && punctuationSpace)
                    englishAutoSpace.arm(replacement.substring(0, 1))
            } finally {
                ic.endBatchEdit()
            }
            service.candidateState.value = service.candidateState.value.copy(
                pendingEnglishText = "", associationCandidates = emptyList())
            true
        }
    }

    private fun englishPunctuationSpaceEnabled(): Boolean =
        SettingsPreferences.getPrefsPublic(service).getBoolean(EnglishAutoSpace.PUNCTUATION_PREF_KEY, false)

    /**
     * 英文标点后自动加空格（默认关）：英文、西班牙语屏幕键盘在字母后面打 , . ? ! : ; 时上屏“标点+空格”，
     * 补的空格按 [EnglishAutoSpace] 的规则只管下一个键。返回 true 表示已上屏；
     * 中文、日文、实体键盘、数字键盘、网址/邮箱/密码/数字框、终端、有选区或在组字时都返回 false，照常处理。
     */
    internal suspend fun commitEnglishPunctuationSpace(key: String): Boolean {
        if (key.length != 1 || !englishPunctuationSpaceEnabled()) return false
        return withEditor {
            val ui = service.uiState.value
            if (ui.inputTarget.isInternal || !(ui.isAsciiMode || ui.inputProfile.typesLettersDirectly ||
                    typesEnglishWords(ui.inputProfile, ui.isAsciiMode))) return@withEditor false
            if (service.textCommit.isJapaneseProfile()) return@withEditor false
            if (service.editorInputPolicy.field.scoped || service.isSecretEditor() || service.isTerminalEditor()) return@withEditor false
            if (service.keyboardViewModel.keyboardState.value is KeyboardLayoutState.Number) return@withEditor false
            val candidates = service.candidateState.value
            if (candidates.isComposing || candidates.inputText.isNotEmpty() || service.t9PartialSegments.isNotEmpty()) return@withEditor false
            val ic = service.currentInputConnection ?: return@withEditor false
            if (!ic.getSelectedText(0).isNullOrEmpty()) return@withEditor false
            val before = runCatching { ic.getTextBeforeCursor(1, 0) }.getOrNull()
            val after = runCatching { ic.getTextAfterCursor(1, 0) }.getOrNull()
            if (!EnglishAutoSpace.spacesAfterPunctuation(key, before, after)) return@withEditor false
            if (!service.commitTextAndPredict("$key ", isPaste = false, allowPrediction = false).accepted) return@withEditor false
            service.candidateState.value = service.candidateState.value.copy(
                pendingEnglishText = "", associationCandidates = emptyList())
            englishAutoSpace.arm(key)
            true
        }
    }

    /** 紧挨着的上一笔英文滑行（候选、大小写），连着划时连同它一起选；屏上不再紧跟它就作废。 */
    private var lastGlide: com.kingzcheung.xime.glide.PreviousGlide? = null

    /** 英文单词方案这一轮组字的首字母是「首字母大写」自动打成大写的（回车记词时还原，见 [spellingWithoutAutoCap]）。按键线程读写。 */
    private var wordsAutoCapped = false

    /** 英文单词方案选词后自动加空格（同「选词后自动加空格」开关，默认关，#311）：只在应用的输入框里、只跟在词后面。 */
    private fun wordsAutoSpaceAfter(text: String): Boolean {
        val ui = service.uiState.value
        return typesEnglishWords(ui.inputProfile, ui.isAsciiMode) && !ui.inputTarget.isInternal && takesWordsAutoSpace(text) &&
            SettingsPreferences.getPrefsPublic(service).getBoolean(EnglishAutoSpace.PREF_KEY, false)
    }

    /** 「首字母大写」：英文和西、德、法、意、俄语键盘都按这一个开关（日语英数、密码、终端等除外）。 */
    private fun capitalizeEnglishHere(): Boolean {
        val state = service.uiState.value
        if (state.inputTarget.isInternal || service.editorInputPolicy.field.scoped || service.isSecretEditor() ||
            service.isTerminalEditor() || service.textCommit.isJapaneseProfile()) return false
        return englishSentenceStart(service, service.editorConnection(), service.currentInputEditorInfo?.inputType ?: 0,
            wordStart = service.candidateState.value.pendingEnglishText.isEmpty())
    }

    private fun glideCase(case: (String) -> String, start: Boolean): (String) -> String =
        if (start) { word -> case(word).replaceFirstChar(Char::uppercaseChar) } else case

    /**
     * 英文滑行整词上屏：与逐字母英文输入同一提交边界。前面紧挨文字时补空格；
     * 按光标前的词选这一笔的词，紧挨着上一笔滑行时前后两个词一起选，必要时先改掉上一个词（I'm done）。
     * 上屏后记为当前英文词，其余候选沿用英文候选的回删替换；整对候选连上一个词一起替换。
     */
    internal fun commitGlideWord(candidates: List<com.kingzcheung.xime.glide.GlideCandidate>, case: (String) -> String) {
        val previewToken = service.heldEnglishGlidePreview()
        if (candidates.isEmpty() || hasPendingCandidateCommit) {
            if (hasPendingCandidateCommit) service.noteInputDropped("glide_word_pending_commit")
            previewToken?.let { service.finishGlidePreview(it, false) }
            return
        }
        postRimeJob {
            withEditor {
                val connection = service.editorConnection()
                val batched = previewToken != null && runCatching { connection?.beginBatchEdit() == true }.getOrDefault(false)
                try {
                if (!service.uiState.value.isAsciiMode) return@withEditor
                service.predictionManager.invalidatePendingPredictions()
                val state = service.candidateState.value
                val held = previewToken?.takeIf { service.isGlidePreviewHeld(it) }
                val sentenceStart = service.glideEnglishPreview.value?.sentenceStart
                val previewContext = if (held != null && sentenceStart != null)
                    service.glideInputPreview.textBeforePreview(64) else null
                if (previewContext == null) held?.let { service.clearHeldEnglishGlideInput(it) }
                val textBefore = previewContext ?: service.editorConnection()?.getTextBeforeCursor(64, 0)?.toString().orEmpty()
                val replaceSupported = service.supportsEnglishCandidateReplace()
                val previous = previousGlide(state, textBefore, replaceSupported)
                val wordCase = glideCase(case, previous == null && !ExplicitLowercase.consumeWord() &&
                    (if (previewContext != null) sentenceStart == true else capitalizeEnglishHere()))
                fun planFor(previous: com.kingzcheung.xime.glide.PreviousGlide?) = com.kingzcheung.xime.glide.planGlideCommit(
                    candidates, wordCase, previous,
                    com.kingzcheung.xime.glide.glideContextWord(if (previous != null) textBefore.dropLast(previous.text.length) else textBefore),
                    com.kingzcheung.xime.glide.GlideLexicon.loadedBigrams(), com.kingzcheung.xime.glide.GlideLexicon.loadedContractions())
                var plan = planFor(previous)
                // Replacing an earlier word requires the temporary composition to be
                // removed first; the ordinary case can commit straight over it.
                val commitOverPreview = previewContext != null && plan.replacePrevious == null
                if (previewContext != null && !commitOverPreview) held?.let { service.clearHeldEnglishGlideInput(it) }
                val head = if (previous == null) null else plan.replacePrevious?.let { replacement ->
                    if (service.replaceBeforeCursor(previous.text, replacement)) replacement else null
                } ?: previous?.text
                // 换上一个词没成功（宿主拒绝）就只选这一笔，不留整对候选。
                if (previous != null && plan.replacePrevious != null && head == previous.text) plan = planFor(null)
                val word = plan.word
                val before = if (commitOverPreview) textBefore.lastOrNull()
                    else service.editorConnection()?.getTextBeforeCursor(1, 0)?.lastOrNull()
                val text = com.kingzcheung.xime.glide.glideCommitText(word, before)
                if (!service.commitTextAndPredict(text, isPaste = false, allowPrediction = false).accepted) return@withEditor
                lastGlide = com.kingzcheung.xime.glide.PreviousGlide(word, candidates.take(com.kingzcheung.xime.glide.PAIR_TOP), wordCase)
                service.candidateState.value = state.copy(
                    inputText = "", preeditText = "", isComposing = false,
                    candidates = emptyList(), candidateComments = emptyList(), candidateActions = emptyList(),
                    pendingEnglishText = if (plan.pair && head != null) head + text else word, glidedWord = word,
                    associationCandidates = if (service.isSecretEditor()) emptyList() else plan.alternatives,
                    // 滑行是整词输入，像英文单词方案一样照常给候选，不看「智能联想」。
                    englishReplaceSupported = replaceSupported, englishCompletionOff = false,
                    hasNextPage = false, hasPrevPage = false, isShowingRecentClipboard = false,
                )
                } finally {
                    previewToken?.let { service.finishGlidePreview(it, false) }
                    if (batched) runCatching { connection?.endBatchEdit() }
                }
            }
        }
    }

    /** 紧挨着光标的上一笔滑行；屏上已经不紧跟它（或宿主不能回改）时为空。 */
    private fun previousGlide(state: CandidateState, textBefore: String, replaceSupported: Boolean) = lastGlide?.takeIf {
        replaceSupported && state.glidedWord.isNotEmpty() && it.text == state.glidedWord &&
            state.pendingEnglishText.endsWith(state.glidedWord) && textBefore.endsWith(state.glidedWord)
    }

    /**
     * 英文滑行实时预览：手指还没抬起时，按和 [commitGlideWord] 同一套上下文规则算出“现在抬手会上屏什么”。
     * 一笔滑行只在开头读一次光标前的文字，返回的函数不再碰输入框，可在后台线程调用。
     */
    internal fun glidePreviewer(): ((List<com.kingzcheung.xime.glide.GlideCandidate>, (String) -> String) -> com.kingzcheung.xime.ui.keyboard.GlideEnglishPreview)? {
        if (!service.uiState.value.isAsciiMode) return null
        val state = service.candidateState.value
        val textBefore = runCatching { service.editorConnection()?.getTextBeforeCursor(64, 0)?.toString() }.getOrNull().orEmpty()
        val previous = previousGlide(state, textBefore, service.supportsEnglishCandidateReplace())
        val before = com.kingzcheung.xime.glide.glideContextWord(if (previous != null) textBefore.dropLast(previous.text.length) else textBefore)
        val sentenceStart = previous == null && !service.keyboardViewModel.isAutoCapsSuppressed && capitalizeEnglishHere()
        return { candidates, case ->
            val plan = com.kingzcheung.xime.glide.planGlideCommit(candidates, glideCase(case, sentenceStart), previous, before,
                com.kingzcheung.xime.glide.GlideLexicon.loadedBigrams(), com.kingzcheung.xime.glide.GlideLexicon.loadedContractions())
            com.kingzcheung.xime.ui.keyboard.GlideEnglishPreview(
                if (plan.replacePrevious != null) plan.preview
                else com.kingzcheung.xime.glide.glideCommitText(plan.word, textBefore.lastOrNull()),
                listOf(plan.word) + plan.alternatives, sentenceStart)
        }
    }

    /**
     * 中文滑行：一个词的编码按点按同一路径逐键送进 Rime，已打的拼音、分段选词、邻键纠错和候选刷新都不变。
     * 接在未上屏的编码后面时先补音节分隔符（xi 后面划 an 是 xi'an，不会并成 xian）。
     */
    internal fun typeGlideCode(code: String, alternatives: List<String>, previewToken: Long?,
        contact: com.kingzcheung.xime.glide.GlideEndpoints? = null) {
        if (code.isEmpty() || hasPendingCandidateCommit) {
            // 上一次点候选宿主没收、等重试时，这一笔不打；记下来，导出日志能看出是这里丢的。
            if (hasPendingCandidateCommit) service.noteInputDropped("glide_pending_commit")
            previewToken?.let { service.finishGlidePreview(it, false) }
            return
        }
        prepareGlideAlternatives(code, alternatives, contact)
        // The editor's snapshot predates this glide; queued edits still finish in FIFO order.
        service.keyboardCallbacks?.onDismissPreeditEditor?.invoke()
        val trackGlide = chineseGlideDeleteEnabled()
        var beforeGlide: ChineseGlideDeleteHistory.State? = null
        var typedTail: ChineseGlideDeleteHistory.TypedTail? = null
        var typedSyllables: List<String>? = null
        if (trackGlide) postRimeJob("glide_delete_start") {
            beforeGlide = chineseGlideState()
            typedTail = beforeGlide?.let { chineseGlideDeletes.typedTail(it) }
            typedSyllables = typedTail?.let { chineseCodeSyllables(it.code, service.rimeEngine.readQueuedResult(), allowIncomplete = true) }
        }
        val input = service.candidateState.value.inputText
        submittingGlide = previewToken != null
        try {
            if (input.isNotEmpty() && input.last() != '\'') handleKeyPress("'", false)
            code.forEach { handleKeyPress(it.toString(), false) }
        } finally {
            submittingGlide = false
        }
        // The FIFO barrier reads the final engine state after all of the glide's normal key events.
        val glideSession = service.uiState.value.inputSessionId
        val glideSchema = service.uiState.value.currentSchemaId
        postRimeJob("glide_finish") {
            val result = service.rimeEngine.readQueuedResult()
            val caretSnapshot = service.rimeEngine.readPinyinEditSnapshot()
            if (trackGlide) {
                typedTail?.takeIf { typedSyllables != null }?.let {
                    chineseGlideDeletes.record(it.before, beforeGlide, it.code, typedSyllables)
                }
                chineseGlideDeletes.record(beforeGlide, chineseGlideState(), code, chineseCodeSyllables(code, result))
            }
            if (previewToken == null) {
                withEditor {
                    if (result != null && service.rimeEngine.isCandidateRevisionCurrent(result.engineRevision))
                        service.showInlinePinyinCaret(caretSnapshot, glideSession, glideSchema)
                }
                return@postRimeJob
            }
            try {
                val transformed = result?.let { service.candidateTransform.transformFor(it) }
                withEditor {
                    if (result != null && service.rimeEngine.isCandidateRevisionCurrent(result.engineRevision)) {
                        // 这一笔的键是成批送的，不经 sendTransformedResult：双拼打第一个键时留到出结果才清的
                        // 上一次联想（deferAssociationClear）要在这里清，否则上屏后接着划，旧联想词还挂在候选栏。
                        service.candidateState.value = service.candidateState.value.copy(associationCandidates = emptyList())
                        service.sessionController.updateUIWithResult(
                            transformed?.let { result.copy(candidates = it.candidates.toTypedArray()) } ?: result,
                            transformed?.actions ?: emptyList(),
                            updateInputBoxComposition = service.isGlidePreviewHeld(previewToken),
                        )
                        service.finishGlidePreview(previewToken, true)
                        service.showInlinePinyinCaret(caretSnapshot, glideSession, glideSchema)
                    } else {
                        // 这一笔的键已经进了引擎，只是读到的结果过期了：按引擎现在的状态再刷一次，别让打进去的字看不见。
                        FileLogger.w("GlideDrop", "glide finish stale result=${result != null}")
                        service.finishGlidePreview(previewToken, false)
                        service.updateUI()
                    }
                }
            } finally {
                withContext(Dispatchers.Main) { service.finishGlidePreview(previewToken, false) }
            }
        }
    }

    /**
     * 打这一笔之前，在独立会话里把其后几个编码各预览一次，记下各自的第一个候选（[GlideAlternatives]）；
     * 打完后候选栏在首选之后给出。组合里已经选过字（部分上屏）时不给，免得换编码时动到已选的部分。
     */
    private fun prepareGlideAlternatives(code: String, alternatives: List<String>,
        contact: com.kingzcheung.xime.glide.GlideEndpoints?) {
        val holder = service.candidateTransform.glideAlternatives
        val cap = if (alternatives.size > GlideAlternatives.MAX) GlideAlternatives.LOW_CONFIDENCE_MAX else GlideAlternatives.MAX
        val codes = alternatives.filter { it.isNotEmpty() && it != code }.distinct().take(cap)
        if (codes.isEmpty()) { holder.clear(); return }
        val schema = service.uiState.value.currentSchemaId
        val session = service.uiState.value.inputSessionId
        postRimeJob("glide_alternatives") {
            holder.clear()
            val snapshot = service.rimeEngine.readPinyinEditSnapshot()
            val input = snapshot.getOrNull(0).orEmpty()
            val caret = snapshot.getOrNull(1)?.toIntOrNull() ?: input.length
            if ((snapshot.getOrNull(2)?.toIntOrNull() ?: 0) > 0) return@postRimeJob
            val revision = service.rimeEngine.glidePreviewRevision()
            val choices = codes.mapNotNull { alternative ->
                val preview = runCatching { service.rimeEngine.glidePreview(alternative, revision) }.getOrNull() ?: return@mapNotNull null
                val text = preview.candidates.firstOrNull()?.text?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val (next, nextCaret) = GlideAlternatives.inserted(input, caret, alternative)
                if (preview.inputText != next) return@mapNotNull null
                GlideAlternatives.Choice(text, next, nextCaret)
            }
            if (choices.isEmpty()) return@postRimeJob
            val (typed, typedCaret) = GlideAlternatives.inserted(input, caret, code)
            holder.entry = GlideAlternatives.Entry(typed, typedCaret, schema, session, choices,
                contact = contact?.takeIf { input.isEmpty() && !service.isSecretEditor() })
        }
    }

    // 只在编辑器接受后学习，点备选时记录实际选中的编码而非滑出的首选。
    private fun learnGlide(entry: GlideAlternatives.Entry?, snapshot: CandidateState, chosen: String = snapshot.inputText) {
        val contact = entry?.contact ?: return
        val state = service.uiState.value
        if (!entry.seen || entry.input != snapshot.inputText || chosen == contact.original ||
            state.inputSessionId != entry.session || state.currentSchemaId != entry.schema ||
            state.inputTarget.isInternal || service.isSecretEditor() ||
            com.kingzcheung.xime.settings.IncognitoState.active) return
        service.serviceScope.launch(Dispatchers.IO) {
            com.kingzcheung.xime.glide.GlideCalibration.learn(service, contact, chosen)
        }
    }

    private fun selectGlideAlternative(snapshot: CandidateState, index: Int): com.kingzcheung.xime.rime.RimeProcessResult? {
        val state = service.uiState.value
        val engine = service.rimeEngine
        return service.candidateTransform.glideAlternatives.select(
            snapshot, index, state.currentSchemaId, state.inputSessionId,
            edit = { before, choice ->
                engine.editPinyinAndReadState {
                    engine.isCandidateRevisionCurrent(snapshot.engineRevision) &&
                        engine.applyPinyinEdit(before.input, choice.input, choice.caret, expectedSchema = before.schema)
                }
            },
            selectCandidate = { actual, revision -> engine.selectCandidateAtRevision(actual, revision) },
            refresh = { engine.readQueuedResult()?.let { sendTransformedResult(it) } },
        )
    }

    /**
     * 点了九键滑行的备选（#214）：整个组合就是这一笔，直接上屏这个词，清掉九键的组合（与通讯录候选同一条上屏路）。
     * 组合已经变了（不再是这一笔）时什么也不做。上屏的词不是 Rime 选出来的，不记进九键词频。
     */
    private suspend fun commitT9GlideAlternative(digits: String, text: String) {
        val holder = service.candidateTransform.t9GlideAlternatives
        val state = service.uiState.value
        // 候选的引擎版本上面已经核对过（这一份候选还是当前组合的）；这里再核对这一笔还登记着、没有分段上屏过。
        if (text.isEmpty() || service.t9PartialSegments.isNotEmpty() ||
            !holder.matches(digits, state.currentSchemaId, state.inputSessionId)) {
            FileLogger.w("InputLatency", "t9 glide alternative dropped: composition changed")
            return
        }
        holder.clear()
        commitPreparedText(text, t9 = true)
        // 记住这条线点的是这个词，下次划同一条线先出它（#214）；无痕模式和密码框不记。
        if (!com.kingzcheung.xime.settings.IncognitoState.active && !service.isSecretEditor())
            service.serviceScope.launch(Dispatchers.IO) {
                runCatching { com.kingzcheung.xime.glide.GlideLexicon.rememberT9Choice(service, digits, text) }
            }
    }

    /**
     * 分号是编码键的方案没在打字时点分号键：按全角／半角设置出标点（全角是「；」）。
     * 键面也跟着写（semicolonKeyLabel）；实体键盘的分号空闲时本来就由 Rime 出「；」。
     */
    internal fun semicolonPunctuation(): String = punctuationWidth(";", service.textCommit.isFullWidthPunctuation())

    /** 当前方案把分号当编码键：微软双拼的 ing，或自建双拼把某个韵母放在分号上（[DoublePinyinScheme.usesSemicolon]）。 */
    internal fun semicolonIsCode(): Boolean = service.uiState.value.let {
        !it.isAsciiMode && com.kingzcheung.xime.settings.DoublePinyinSchemes.find(it.currentSchemaId)?.usesSemicolon == true
    }

    /**
     * 导入的第三方方案（声笔等）把 ; ' , . / 这类符号写进 speller/alphabet 当编码键（#87）：这些键改成把半角字符交给 Rime，
     * 由方案决定是编码、顶屏还是出标点；空格两侧逗号、句号键打出的「，」「。」也按 , . 算。
     * 只管自定义编码方案（[com.kingzcheung.xime.settings.InputScheme.EXTERNAL]）；内置方案、字母表里没有的符号返回 null，照旧按标点上屏。
     * 字母表里的数字（声笔 sbxm 末尾带 1234567890，#106）也一样，但只在打字中：方案用数字编码还是选词（sbxm 的
     * alternative_select_keys）由 Rime 定；没在打字时数字照旧直接上屏。九键等数字本来就是编码的键盘不经过这里。
     * 内置笔画方案的通配键 * 也从这里送进 Rime（[strokeWildcardIsCode]）。
     */
    /**
     * 打字中按的数字是在接着打「我的短语」里字母开头、带数字的编码（dz1）：这时数字送进 Rime 当编码（方案的 recognizer
     * 认这些前缀，见 PersonalDictManager.applyPhraseDigitPattern），不在这边当选词键。九键的数字本来就是编码，不经过这里。
     */
    internal fun continuesPhraseCode(key: String): Boolean {
        if (key.length != 1 || key[0] !in '0'..'9') return false
        val state = service.uiState.value
        if (state.isAsciiMode || state.inputProfile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.T9) return false
        val input = service.rimeEngine.readQueuedInput().orEmpty()
        return com.kingzcheung.xime.settings.PersonalDictManager.continuesPhraseCode(service, state.currentSchemaId, input, key[0])
    }

    /**
     * 屏幕键盘数字行、角标、长按打的数字平常先上屏候选再接数字（[ImeTextCommit.literalSubmission]）；接着打带数字的短语编码时
     * 改成把数字送进 Rime（dz → dz1），候选栏出这条短语。返回 false 时照旧。
     */
    internal suspend fun typePhraseCodeDigit(literal: String): Boolean {
        val digit = literal.singleOrNull()?.let { if (it in '０'..'９') '0' + (it - '０') else it } ?: return false
        if (!continuesPhraseCode(digit.toString())) return false
        val result = service.rimeEngine.processQueuedKeyAndGetResult(digit.code, 0)
        if (!result.processed) return false
        if (result.committedText.isNotEmpty()) withEditor { service.commitText(result.committedText) }
        sendTransformedResult(result)
        return true
    }

    internal fun schemeCodeKey(text: String): String? {
        val state = service.uiState.value
        if (auxCodeTrigger(text)) return text
        if (strokeWildcardIsCode(text, state.isAsciiMode, state.inputProfile)) return "*"
        if (text.length != 1 || state.isAsciiMode ||
            state.inputProfile.scheme != com.kingzcheung.xime.settings.InputScheme.EXTERNAL) return null
        val c = schemeCodeChar(text[0])
        if (c.code !in 0x21..0x7E || c.isLetter()) return null
        if (c.isDigit() && (!service.candidateState.value.isComposing || state.inputProfile.layout.kind !in
                setOf(com.kingzcheung.xime.settings.LayoutKind.ALPHABETIC, com.kingzcheung.xime.settings.LayoutKind.MERGED))) return null
        return c.toString().takeIf { service.rimeEngine.spellerAlphabetHas(state.currentSchemaId, c) || schemeLeadKey(c) }
    }

    /**
     * 双拼辅助码（SpellingPatches.AuxCode）开着、正在打拼音：屏幕上的「辅」和实体键盘的 ` 都送进 Rime，
     * 方案的辅码筛选（search.lua）从这里往后读形码。没在打字时 ` 照旧按标点上屏；辅助码关着时一点不变。
     */
    internal fun auxCodeTrigger(text: String): Boolean {
        if (text != com.kingzcheung.xime.settings.SpellingPatches.AUX_CODE_TRIGGER) return false
        val state = service.uiState.value
        return !state.isAsciiMode && state.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN &&
            service.candidateState.value.isComposing && service.rimeEngine.auxCodeActive(state.currentSchemaId)
    }

    /**
     * 导入方案自己的 recognizer 规则以这个字符开头（`` ^` `` 部件组字、`^V` 计算，#118），且还没在打字：交给 Rime 起头，
     * 和桌面 Rime 一样；打字中照旧。内置方案不经过这里。
     */
    private fun schemeLeadKey(c: Char): Boolean {
        val state = service.uiState.value
        return state.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.EXTERNAL &&
            !service.candidateState.value.isComposing &&
            c in com.kingzcheung.xime.settings.SchemaManager.recognizerLeadChars(service, state.currentSchemaId)
    }

    /**
     * 雾凇 26 键打着 Unicode 码（大写 U 加十六进制）时，角标、长按打的数字接进编码交给 Rime，
     * 不再把 U 连同数字原样上屏。数字行的数字本来就进 Rime；九键、双拼、英文和数字面板不经过这里。
     */
    internal fun unicodeCodeDigit(text: String): Boolean {
        val state = service.uiState.value
        return text.length == 1 && text[0] in '0'..'9' && !state.isAsciiMode &&
            isRimeIceCapitalSchema(state.currentSchemaId) && isUnicodeCodeInput(service.candidateState.value.inputText)
    }

    /** 导入方案的大写字母交给 Rime（#118）：字母表里有这个大写，或方案的 recognizer 规则以它起头（没在打字时）。 */
    private fun externalCapitalInRime(letter: Char): Boolean {
        val state = service.uiState.value
        if (state.inputProfile.scheme != com.kingzcheung.xime.settings.InputScheme.EXTERNAL) return false
        val upper = letter.uppercaseChar()
        return service.rimeEngine.spellerAlphabetHas(state.currentSchemaId, upper) || schemeLeadKey(upper)
    }

    /**
     * 字母键 [letter] 的落点（keyboard/TouchCosts.kt），邻键纠错关着（[neighbors] 为空）时不交。双拼（12-25）也交，
     * 引擎只在停一下整理整句时用（方案的 cyime_touch_on_pause_only），打字途中照旧按邻键表、固定代价。14 键（12-22）按键码算，
     * [merged] = 两个字母的键。自建的合并键布局量不齐 26 个字母的位置，本来就没有落点。
     */
    private fun touchEntry(letter: Char, merged: Boolean, neighbors: String, use: Boolean): String? {
        val profile = service.uiState.value.inputProfile
        if (neighbors.isEmpty() || !com.kingzcheung.xime.keyboard.LiveTouch.sentFor(profile.scheme)) return null
        if (profile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14)
            return com.kingzcheung.xime.keyboard.LiveTouch.entryFor(if (merged) letter.uppercaseChar() else letter, use,
                com.kingzcheung.xime.keyboard.LiveMergedKeys.fourteen)
        return if (merged) null else com.kingzcheung.xime.keyboard.LiveTouch.entryFor(letter, use)
    }

    /**
     * 屏幕字母键按下（主线程，[ImeKeyboardCallbacks] 的按下回调）：按下就开始算、抬手才显示（用户 12-02 定，1.16）。
     * 正常打拼音、双拼、14 键时把这个字母先排进按键队列送进引擎（[com.kingzcheung.xime.rime.RimeEngine.speculateKey]），
     * 抬手确认是点按后 [routeKeyPress] 照常走完，到送引擎那一步直接取先算好的结果。显示时机不变（还是抬手）。
     * 这里只挑「多半会成点按、撤得干净」的情况；挑错了只是白算一次：抬手不是这个键、中间有人碰了引擎，都会先撤掉再照常算。
     * 关掉（量延迟对比用）：adb shell setprop log.tag.CyIMENoSpec DEBUG。
     */
    internal fun speculateKeyDown(key: String) {
        if (android.util.Log.isLoggable("NoIMENoSpec", android.util.Log.DEBUG)) return
        // 别的手指还按着没抬（交叠连打）：抬手先后按按下顺序结算，先算的那一键多半被前一键冲掉，不算。
        if (!com.kingzcheung.xime.ui.keyboard.KeyPressOrder.idle) return
        val state = service.uiState.value
        val profile = state.inputProfile
        if (state.isAsciiMode || state.toolPanelInputFocused || state.showQuickSendForm || usesDirectFieldInput ||
            hasPendingCandidateCommit || submittingGlide || service.lastClearedComposition != null ||
            englishAutoSpace.isArmed || service.t9PartialSegments.isNotEmpty()) return
        if (profile.scheme != com.kingzcheung.xime.settings.InputScheme.PINYIN &&
            profile.scheme != com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN) return
        if (profile.language != com.kingzcheung.xime.settings.InputLanguage.CHINESE) return
        if (profile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.T9) return speculateT9DigitDown(key)
        val merged = profile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.MERGED
        if (!merged && profile.layout.kind != com.kingzcheung.xime.settings.LayoutKind.ALPHABETIC) return
        // 14 键的合并键（qw、er……）照抬手时一样按组的第一个字母取码；单字母键（l、m）和 26 键一样。
        val group = merged && com.kingzcheung.xime.rime.MergedLetterInput.isGroup(key, true)
        val letter = when {
            group -> key[0]
            key.length == 1 && key[0] in 'a'..'z' -> key[0]
            else -> return
        }
        if (service.keyboardViewModel.shiftMode.value.isShifted) return
        if (service.keyboardViewModel.keyboardState.value !is KeyboardLayoutState.Chinese) return
        if (service.keyboardCallbacks?.onPreeditKeyInput != null) return
        if (!service.candidateState.value.canSpeculateLetterKey() || service.hasInlinePinyinCaretInside()) return
        val admission = service.inputReadiness.ticket() ?: return
        val schemaId = state.currentSchemaId
        val geometry = letterNeighbors
        val neighbors = if (geometry.first == schemaId) geometry.second else ""
        commandOwner(admission).runInline {
            service.inputCommands.submit(InputCommandOwner.requireOwner().context(), kind = "key_spec") spec@{
                InputCommandOwner.requireOwner().requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
                if (!service.inputReadiness.accepts(admission) || hasPendingCandidateCommit ||
                    service.uiState.value.currentSchemaId != schemaId) return@spec
                val code = if (group) service.rimeEngine.mergedLetterKeyCode(letter) else letter.code
                // 首键的上文：和抬手时 routeKeyPress 读 letterContext 同一条件、同一读法（在锁外读）。
                val context = if (service.candidateState.value.inputText.isEmpty() &&
                    service.t9PartialSegments.isEmpty() && !service.isSecretEditor())
                    service.sentenceContextBefore()
                else null
                // 按键落点（12-21）：邻键纠错开着、这块键盘量到了字母键位时，把手指按在键的哪里一起交给引擎。
                val touch = touchEntry(letter, group, neighbors, use = false)
                service.rimeEngine.speculateKey(code, schemaId, neighbors, context, touch)
            }
        }
    }

    /**
     * 九键数字键按下（12-08）：同字母键，先把数字送进引擎算好，抬手时 [com.kingzcheung.xime.rime.T9InputController.onDigitPressed]
     * 照常排队，到送引擎那一步直接取（[com.kingzcheung.xime.rime.RimeEngine.processQueuedT9KeyAndGetResult]）。
     * 1（分词/空闲上屏）不先算；选过音节、拂动固定过字母、有待撤的右选时原生层不先算。
     */
    private fun speculateT9DigitDown(key: String) {
        if (key.length != 1 || key[0] !in '2'..'9') return
        if (!t9DigitSpeculationKeyboard(service.keyboardViewModel.keyboardState.value)) return
        if (service.keyboardCallbacks?.onPreeditKeyInput != null) return
        if (!service.candidateState.value.canSpeculateLetterKey() || service.hasInlinePinyinCaretInside()) return
        val admission = service.inputReadiness.ticket() ?: return
        val schemaId = service.uiState.value.currentSchemaId
        val touch = com.kingzcheung.xime.keyboard.LiveTouch.entryFor(key[0], use = false,
            com.kingzcheung.xime.keyboard.LiveMergedKeys.nine)
        commandOwner(admission).runInline {
            service.inputCommands.submit(InputCommandOwner.requireOwner().context(), kind = "key_spec") spec@{
                InputCommandOwner.requireOwner().requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
                if (!service.inputReadiness.accepts(admission) || hasPendingCandidateCommit ||
                    service.uiState.value.currentSchemaId != schemaId) return@spec
                // 上文：和抬手时九键 onDigitPressed 读的同一条件（ImeKeyboardCallbacks 的 t9LeftContext）。
                val context = if (service.candidateState.value.inputText.isNotEmpty() ||
                    service.t9PartialSegments.isNotEmpty() || service.isSecretEditor()) null
                else service.sentenceContextBefore()
                service.rimeEngine.speculateT9Digit(key[0].code, schemaId, context, touch)
            }
        }
    }

    internal fun handleKeyPress(key: String, isShifted: Boolean, hardwarePageDirection: Int = 0,
        languageSwitchMode: com.kingzcheung.xime.settings.LanguageSwitchMode? = null,
        hardwareEvent: KeyEvent? = null, mergedKey: Boolean = false, customSwipe: CustomMergedSwipe? = null) {
        forgetUndo.dismiss()
        if (hasPendingCandidateCommit) {
            service.noteInputDropped("key_pending_commit")
            return
        }
        val inherited = InputCommandOwner.current.get()
        if (inherited != null) {
            inherited.requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
            routeKeyPress(key, isShifted, hardwarePageDirection, languageSwitchMode, hardwareEvent, mergedKey, customSwipe)
            return
        }
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            "Only a direct Main input entry may create command ownership"
        }
        val admission = service.inputReadiness.ticket() ?: return service.noteInputDropped("key_not_ready")
        // 实体键盘 Tab：手写板上还没确认的字先排队上屏，再处理 Tab（否则 Tab 换了输入框，这些字就丢了）
        if (hardwareEvent?.keyCode == KeyEvent.KEYCODE_TAB) service.keyboardViewModel.confirmPendingHandwriting?.invoke()
        commandOwner(admission).runInline { routeKeyPress(key, isShifted, hardwarePageDirection, languageSwitchMode, hardwareEvent, mergedKey, customSwipe) }
    }

    private fun noteQueuedKeyDropped(reason: String) {
        // 队列在 key-process 线程执行，日志附带的输入框和键盘窗口状态要在主线程读取。
        service.serviceScope.launch { service.noteInputDropped(reason) }
    }

    private fun routeKeyPress(key: String, isShifted: Boolean, hardwarePageDirection: Int,
        languageSwitchMode: com.kingzcheung.xime.settings.LanguageSwitchMode?, hardwareEvent: KeyEvent?, mergedKey: Boolean,
        customSwipe: CustomMergedSwipe?) {
        // 空键无任何按键语义，且下游 Rime 路由按 key[0] 取码（key.lowercase()[0]），
        // 空串会越界崩溃（2026-09-14 真机实证：滑动手势 commit 值为空时触发）。
        if (key.isEmpty()) return
        val admission = service.inputReadiness.ticket() ?: return
        // 这一下是不是锁着大写打的：要在主线程、键盘把单次 Shift 放掉之前读（下面的按键命令可能晚一点才跑）。
        val capsLocked = hardwareEvent?.isCapsLockOn
            ?: (service.keyboardViewModel.shiftMode.value == com.kingzcheung.xime.viewmodel.ShiftMode.CAPS)
        // 笔画筛选后空格上屏所见首选（#991）。和退格的 onConsumeStrokeDelete 一样在提交命令前问一下键盘。
        if (key == "space" && hardwareEvent == null && service.keyboardCallbacks?.onStrokeFilterSpace?.invoke() == true) return
        if (key != "delete" && service.candidateState.value.isDeletionRecovery) dismissDeletionRecovery()
        val manualSpacePick = selectedEnglishCompletion.take(key, hardwareEvent != null)
        // Capture what Space meant at touch time; a later Next tap must not change this queued commit.
        val spaceSnapshot = service.candidateState.value.takeIf {
            hardwareEvent == null && key == "space" &&
                (it.candidates.isNotEmpty() || it.focusedT9AssociationIndex != null) &&
                it.usesT9CandidateNavigation(service.uiState.value.inputProfile)
        }
        val spacePress = if (key == "space" && hardwareEvent == null) service.sessionController.takeSpacePress() else null
        // A language key does not edit text. Keep an outstanding voice final while the
        // language observer decides whether this is the same native/English pair.
        if (key != "ime_switch") service.voiceRecognitionHandler.abandonPendingOnManualInput()
        if (service.uiState.value.toolPanelInputFocused) {
            val candState = service.candidateState.value
            val hasComposing = candState.isComposing || candState.inputText.isNotEmpty()
            when (key) {
                "enter" -> {
                    if (hasComposing) {
                        // 组合态：剪贴板/表情搜索按回车优先上屏第一候选词再搜索（避免双拼、五笔、仓颉等编码被误拆成错误首字母）；
                        // 候选为空时回退拼音首字母；其他工具面板保持原有编码提交口径。
                        val profile = service.uiState.value.inputProfile
                        val shown = candState.shownPreedit(profile)
                        val input = if (service.uiState.value.clipboardSearchVisible)
                            clipboardSearchEnterCommit(
                                candState.candidates.firstOrNull(),
                                com.kingzcheung.xime.clipboard.ClipboardSearch.composingInitials(shown,
                                    com.kingzcheung.xime.clipboard.AndroidPinyinInitials::initialOf),
                            )
                        else rawCompositionCommitText(candState.inputText, shown,
                            isT9Schema(service.uiState.value.currentSchemaId), usesMergedLetterKeys(profile.layout))
                        service.mainHandler.post {
                            if (!service.inputReadiness.accepts(admission)) return@post
                            ToolPanelEditTextHolder.editText?.let { et ->
                                val start = et.selectionStart.coerceAtLeast(0)
                                et.text?.replace(start, et.selectionEnd.coerceAtLeast(start), input)
                                try { et.setSelection(start + input.length) } catch (_: Exception) {}
                            }
                            service.rimeEngine.endComposition(isT9Schema(service.uiState.value.currentSchemaId))
                            service.candidateState.value = service.candidateState.value.copy(
                                inputText = "",
                                preeditText = "",
                                pendingEnglishText = "",
                                candidates = emptyList(),
                                candidateComments = emptyList(),
                                associationCandidates = emptyList(),
                                isComposing = false,
                                candidateActions = emptyList()
                            )
                        }
                    }
                    // 排在上面写入拼音的 post 之后：生成要带上最后这段还没上屏的编码（审计 F08）。
                    if (service.uiState.value.clipboardSearchVisible) service.mainHandler.post { service.submitClipboardSearch() }
                    else service.mainHandler.post {
                        if (service.inputReadiness.accepts(admission)) service.triggerToolPanelGenerate()
                    }
                    return
                }
                "delete" -> {
                    if (hasComposing) {
                        // 组合态：退格走 Rime，更新候选栏。删空时清掉组合后再读结果，旧结果过期会被丢掉，最后一个字母删不掉（11-03）。
                        sendTransformedResult(service.rimeEngine.tryDeleteCompositionAndGetResult())
                    } else {
                        deleteInToolPanelField()
                    }
                    return
                }
                "space" -> {
                    if (hardwareEvent == null) {
                        if (hasComposing && candState.candidates.isNotEmpty()) {
                            val snapshot = spaceSnapshot ?: candState
                            val index = snapshot.spaceCandidateIndex(service.uiState.value.inputProfile)
                            postRimeJob { selectCandidateAsync(index, snapshot = snapshot) }
                        } else {
                            ToolPanelEditTextHolder.editText?.let { et ->
                                val start = et.selectionStart.coerceAtLeast(0)
                                et.text?.insert(start, service.textCommit.keyboardLiteral(" "))
                                try { et.setSelection(start + 1) } catch (_: Exception) {}
                            }
                        }
                        return
                    }
                }
                else -> {
                    // The clipboard search field is one line: a hardware Tab (or other control
                    // character) has nothing to insert there.
                    if (key.length == 1 && key[0].isISOControl() && service.uiState.value.clipboardSearchVisible) return
                    if (key.length == 1) {
                        val isLetter = key.matches(Regex("[a-zA-Z]"))
                        val isChineseMode = !service.uiState.value.isAsciiMode
                        // 微软双拼的分号：打字中和字母一样进 Rime（ing），没在打字时照旧按标点上屏。
                        val semicolonCode = key == ";" && semicolonIsCode()
                        if (semicolonCode && !hasComposing && hardwareEvent == null) {
                            service.textCommit.commitLiteralText(semicolonPunctuation(), preserveWidth = true)
                            return
                        }
                        if ((isLetter || semicolonCode && hasComposing) && isChineseMode) {
                            // 中文模式：字母进 Rime 拼音组合，候选栏选词后经 commitText 重定向进面板输入框
                            val keyCode = if (mergedKey) service.rimeEngine.mergedLetterKeyCode(key[0]) else key.lowercase()[0].code
                            val result = service.rimeEngine.processKeyAndGetResult(keyCode, 0)
                            if (result.processed) {
                                sendTransformedResult(result)
                            }
                            return
                        }
                        val char = if (isShifted) key.uppercase() else key
                        ToolPanelEditTextHolder.editText?.let { et ->
                            val start = et.selectionStart.coerceAtLeast(0)
                            et.text?.insert(start, char)
                            try { et.setSelection(start + char.length) } catch (_: Exception) {}
                        }
                        return
                    }
                }
            }
        }
        // Enter edits this draft; saving is exclusively an explicit button action.
        if (service.uiState.value.showQuickSendForm) {
            when (key) {
                "enter" -> {
                    val editor = QuickSendFormEditTextHolder.editText ?: return
                    val wasCode = service.uiState.value.quickSendCodeFocused
                    editor.requestFocus()
                    // The single-line shortcut code uses Enter to return to the text editor.
                    if (wasCode) return
                }
                "delete" -> {
                    val candState = service.candidateState.value
                    val isComposing = candState.isComposing || candState.inputText.isNotEmpty()
                    if (isComposing) {
                        // Rime 有组合态 → 转发退格到 Rime 清空候选字母/联想词（同上，删空后的结果在清掉组合后读）
                        sendTransformedResult(service.rimeEngine.tryDeleteCompositionAndGetResult())
                    } else {
                        // 无组合态 → 按焦点路由删除表单内（文本框/触发编码框）已上屏文字
                        service.deleteInQuickSendForm()
                    }
                    return
                }
            }
        }
        // 长按只允许一个待处理重复；每次独立点击仍按原始顺序执行。
        if (key == "delete") {
            if (service.keyboardCallbacks?.onConsumeStrokeDelete?.invoke() == true) return
            handleDeleteKey()
            return
        }
        // 只记按键类别，不记具体字符。
        val latencyKind = when {
            key == "space" -> "space"
            key == "enter" -> "enter"
            key.length == 1 && key[0].isLetter() -> "letter"
            key.length == 1 && key[0].isDigit() -> "digit"
            key.length == 1 -> "mark"
            else -> "key"
        }
        if (latencyKind == "letter" && hardwareEvent == null) KeyLatencyProbe.fired(service.uiState.value.inputProfile.layout.id)
        val inputContext = InputCommandOwner.requireOwner().context()
        val commandContext = if (submittingGlide) inputContext + glideBatch.asContextElement(true) else inputContext
        service.inputCommands.submit(commandContext, kind = latencyKind) command@{
            KeyLatencyProbe.started()
            try {
                InputCommandOwner.requireOwner().requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
            } catch (expired: kotlinx.coroutines.CancellationException) {
                noteQueuedKeyDropped("queued_key_expired")
                throw expired
            }
            if (!service.inputReadiness.accepts(admission)) {
                noteQueuedKeyDropped("queued_key_not_ready")
                return@command
            }
            if (hasPendingCandidateCommit) {
                noteQueuedKeyDropped("queued_key_pending_commit")
                return@command
            }
            if (service.lastClearedComposition != null && (key.length == 1 || key in setOf("enter", "space", "clear_composition"))) {
                service.lastClearedComposition = null
                service.rimeEngine.discardClearUndo()
            }
            if (usesDirectFieldInput && routeDirectFieldKey(key, isShifted, hardwareEvent)) return@command
            // 统一辅助码（声调 / 笔画 / 形码）：「辅」、补码时的键先给它；没开辅助码时只比几个字符串。
            if (auxCode.handle(key, hardwareEvent, exactSwipe = customSwipe != null, isShifted = isShifted) { result -> if (result != null) sendTransformedResult(result) }) return@command
            // 双拼也读一次：辅助码开没开（` 送不送进 Rime）跟着方案走，见 [schemeCodeKey]。
            if (service.uiState.value.inputProfile.scheme in setOf(com.kingzcheung.xime.settings.InputScheme.EXTERNAL,
                    com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN) &&
                !service.uiState.value.isAsciiMode &&
                !service.rimeEngine.spellerAlphabetKnown(service.uiState.value.currentSchemaId)) service.rimeEngine.warmSpellerAlphabet()
            val panelKeyboard = service.keyboardViewModel.keyboardState.value.let {
                it is KeyboardLayoutState.Number || it is KeyboardLayoutState.CommonSymbol }
            val schemeCode = if (panelKeyboard) null else schemeCodeKey(key)
            // 分号是编码键的方案（微软双拼）或中排分号键/分号引导辅助码排进队列后遇到空闲态：没在打字时点屏幕上的分号键按全半角标点上屏。
            if (hardwareEvent == null && key == ";" && schemeCode == null &&
                (semicolonIsCode() || (!service.uiState.value.isAsciiMode &&
                    service.uiState.value.inputProfile.language.symbolsAsPrinted)) &&
                service.t9PartialSegments.isEmpty() &&
                service.rimeEngine.readQueuedInput().isNullOrEmpty()) {
                service.textCommit.literalSubmission(semicolonPunctuation(), preserveWidth = true)?.invoke()
                return@command
            }
            if (englishAutoSpace.isArmed && consumeEnglishAutoSpace(key)) return@command
            // 实体键盘：大写字母组字（N、AGENTS）后打数字、点，原样接在后面上屏，不选词、不翻页（#528）。
            // 屏幕键盘的数字、点本来就把字母原样上屏（literalSubmission），不走这里。
            // 点是翻页键，从翻页那条路进来时不带 hardwareEvent（#548），按 [hardwarePageDirection] 认。
            val physical = hardwareEvent != null || hardwarePageDirection != 0
            if (physical && capitalsKeepLiteralKey(key) && !service.uiState.value.isAsciiMode &&
                service.t9PartialSegments.isEmpty() &&
                hardwareEvent?.let { it.isCtrlPressed || it.isAltPressed || it.isMetaPressed } != true &&
                compositionIsAllCapitals(service.rimeEngine.readQueuedInput())) {
                commitHardwareLiteral(key)
                return@command
            }
            // 数字后的 , .（3.14、1,000）：这两个是翻页键，走翻页那条路，不经过下面实体键盘那段 #527 的判断，
            // 104 里只有 : 变半角（#548）。没在打字、光标前是数字时照半角上屏；打字中照旧翻页。
            if (hardwareEvent == null && hardwarePageDirection != 0 && !zhuyinHardwareActive() &&
                keepsDigitSeparatorHalfWidth(key)) {
                commitDigitSeparator(key)
                return@command
            }
            // 注音（大千）Shift+数字 / Ctrl+数字：按排在前面的注音键都处理完后的候选，选这一组的第 N 个，和光按数字选词同一条路
            // （用户 11-22，见 zhuyinChordDigitIndex）。数字不能先送进 Rime，那是注音符号和声调。
            if (hardwareEvent != null && zhuyinHardwareActive() && zhuyinChordDigitIndex(hardwareEvent.keyCode,
                    hardwareEvent.isShiftPressed, hardwareEvent.isCtrlPressed, hardwareEvent.isAltPressed,
                    hardwareEvent.isMetaPressed) != null) {
                if (service.rimeEngine.readQueuedInput()?.isNotEmpty() == true) {
                    processHardwareCandidateKey(KeyEvent(KeyEvent.ACTION_DOWN, hardwareEvent.keyCode), associationDigits = true)
                    hardwareNavigation.releasePress(HardwareCandidateKey.DIGIT)
                } else {
                    // 前面的键已经把字上屏了：出着联想就选第 N 个联想，没选中时 Shift+数字照旧打标点（ZhuyinKeys.chordSelects）。
                    val picked = processHardwareCandidateKey(KeyEvent(KeyEvent.ACTION_DOWN, hardwareEvent.keyCode), associationDigits = true)
                    hardwareNavigation.releasePress(HardwareCandidateKey.DIGIT)
                    if (ZhuyinKeys.chordTypesPunctuation(picked, hardwareEvent.isShiftPressed)) {
                        keyCodeToKey(hardwareEvent.keyCode, true)?.let { routeZhuyinPunctuation(it) }
                    }
                }
                return@command
            }
            if (hardwareEvent != null && !service.uiState.value.isAsciiMode &&
                service.uiState.value.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.ZHUYIN &&
                routeZhuyinHardwareKey(key)) return@command
            if (hardwareEvent != null) {
                // Idle Tab belongs to the editor: single-line fields move focus (Shift+Tab backwards),
                // multi-line ones insert a tab. Only an unfinished composition keeps Tab in the IME.
                if (hardwareEvent.keyCode == KeyEvent.KEYCODE_TAB && service.t9PartialSegments.isEmpty() &&
                    service.rimeEngine.readQueuedInput().isNullOrEmpty()) {
                    withEditor {
                        service.predictionManager.invalidatePendingPredictions()
                        service.candidateState.value = service.candidateState.value.copy(
                            pendingEnglishText = "", associationCandidates = emptyList())
                        service.currentInputConnection?.let { connection ->
                            connection.sendKeyEvent(hardwareEvent)
                            connection.sendKeyEvent(KeyEvent.changeAction(hardwareEvent, KeyEvent.ACTION_UP))
                        }
                    }
                    return@command
                }
                if (hardwareEvent.keyCode == KeyEvent.KEYCODE_TAB) {
                    // 组字时 Tab 换到下一个候选、Shift+Tab 换回上一个，和 Windows 版同一规则（用户 10-21）；
                    // 走候选栏左右按钮那条路（不移动拼音里的光标）。没在组字时上面已把 Tab 交给编辑框跳输入框。
                    val direction = if (hardwareEvent.isShiftPressed) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                    processHardwareCandidateKey(KeyEvent(KeyEvent.ACTION_DOWN, direction), pageAtBoundary = true)
                    hardwareNavigation.releasePress(if (hardwareEvent.isShiftPressed) HardwareCandidateKey.LEFT else HardwareCandidateKey.RIGHT)
                    return@command
                }
                if (hardwareEvent.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                    zhuyinHardwareActive() && !hardwareEvent.isShiftPressed && !hardwareEvent.isCtrlPressed &&
                    !hardwareEvent.isAltPressed && !hardwareEvent.isMetaPressed &&
                    service.rimeEngine.readQueuedInput()?.isNotEmpty() == true) {
                    // 注音（大千）打字中按回车：上屏转好的字，和空格选词同一条（Rime 注音、微软注音都这样）；
                    // 以前回车上屏的是注音符号本身（注音用户 11-20：ㄅㄨˋㄓˉㄉㄠˋ… 回车发不出去）。没在打字时回车照旧发送、换行。
                    processHardwareCandidateKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
                    hardwareNavigation.releasePress(HardwareCandidateKey.SPACE)
                    return@command
                }
                // 接着打带数字的短语编码（dz 后按 1，有 dz1 这条短语）：数字照普通键送进 Rime，不选词也不原样上屏。
                val phraseDigit = hardwareCandidateDigitIndex(hardwareEvent.keyCode, hardwareEvent.isShiftPressed) != null &&
                    continuesPhraseCode(key)
                if (!phraseDigit && processHardwareCandidateKey(hardwareEvent)) return@command
                if (!phraseDigit && hardwareCandidateDigitIndex(hardwareEvent.keyCode, hardwareEvent.isShiftPressed) != null) {
                    // DefaultInput here means no numbered candidate owns this digit.
                    // Never send it back into the active T9 decoder as a new spelling.
                    commitHardwareLiteral(key)
                    return@command
                }
                // 注音（大千）的标点按 Shift 打，交给方案的标点表（同 Rime 注音）：打字中先上屏转好的字再接标点
                // （ㄅㄨˋㄓˉㄉㄠˋ + Shift+, = 不知道，），不把注音符号原样上屏；没在打字时直接出标点（注音用户 11-20：打不出标点）。
                if (zhuyinHardwareActive() && isZhuyinHardwarePunctuation(key, hardwareEvent.keyCode, hardwareEvent.isShiftPressed,
                        hardwareEvent.isCtrlPressed, hardwareEvent.isAltPressed, hardwareEvent.isMetaPressed) &&
                    routeZhuyinPunctuation(key)) return@command
                if (hardwareSymbolIsLiteral(key, hardwareEvent.isShiftPressed,
                        numpad = hardwareEvent.keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_EQUALS,
                        chinesePunctuation = !service.uiState.value.isAsciiMode &&
                            service.uiState.value.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE)) {
                    commitHardwareLiteral(key)
                    return@command
                }
                // 数字后的 . , :（3.14、12:30）：上面的数字是直接上屏的，没进 Rime，Rime 的数字后半角规则管不到，
                // 中文模式句号会成「。」（#527）。没在打字、光标前是数字时照半角上屏。
                if (keepsDigitSeparatorHalfWidth(key)) {
                    commitDigitSeparator(key)
                    return@command
                }
                // 打拼音时不按 Shift 的 ; / \ 等：先把字母原样上屏（不上屏首选，Gboard 规则，用户 2026-10-24），
                // 再按空闲时的标点规则出符号。翻页键另有入口，拼音分隔符 ' 照旧。
                // 分号是编码键的方案（微软双拼）分号照样送进 Rime：打字中是 ing，没在打字时由 Rime 出标点。
                if (hardwarePageDirection == 0 && key.length == 1 && key != "'" && !(key == ";" && semicolonIsCode()) &&
                    schemeCode == null && isLiteralPunctuation(key) &&
                    !service.uiState.value.isAsciiMode &&
                    service.uiState.value.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE &&
                    (service.rimeEngine.readQueuedInput()?.isNotEmpty() == true ||
                        service.t9PartialSegments.isNotEmpty()) && !commitHardwareLiteral("")) return@command
            } else {
                hardwareNavigation.clear()
            }
            if (hardwarePageDirection != 0 &&
                (service.rimeEngine.compositionActiveForDeletion() != false || service.t9PartialSegments.isNotEmpty())) {
                // Consume even at either boundary or when decoding has no candidates yet.
                // Never turn a reserved paging key into punctuation in an unfinished composition.
                if (service.keyboardViewModel.candidatePageExpanded.value) {
                    withEditor { service.expandedPageScroll(hardwarePageDirection) }
                } else {
                    val enginePaged = pageHardwareCandidates(service.candidateState.value, hardwarePageDirection)
                    if (enginePaged) withEditor { service.updateUI() }
                }
                withEditor { publishHardwareCandidateSelection() }
                return@command
            }
            val english = service.uiState.value.let {
                it.isAsciiMode || it.inputProfile.typesLettersDirectly
            }
            // 打单词时的撇号（what's、l'eau）、马来语叠词的连字符（kanak-kanak）接进这个词；没在打词时照旧走下面的标点。
            if (english && hardwareEvent == null && (key == WORD_APOSTROPHE || key == WORD_HYPHEN || key.length == 1 && key[0] in '0'..'9') &&
                commitWordContinuation(key)) return@command
            // 西班牙、德、法、俄语键盘上 ñ、ä、é、й 这些也是字母：同样逐字上屏、参与补全。
            val letterLanguage = service.uiState.value.let {
                if (it.isAsciiMode) null else com.kingzcheung.xime.settings.LetterLanguage.of(it.inputProfile.language)
            }
            // 韩语：字母按两벌식拼成音节，光标前的音节随打随换。
            if (letterLanguage == com.kingzcheung.xime.settings.LetterLanguage.KOREAN && routeHangulKey(key, isShifted)) return@command
            if (english && isDirectLetter(key, letterLanguage?.extraLetters.orEmpty())) {
                val next = withEditor {
                    service.predictionManager.invalidatePendingPredictions()
                    // 候选栏上是邮箱后缀（刚打了 @）：接着打的字母是后缀的开头，下面只留对得上的。
                    val emailDomainTyping = EmailSuffixes.isSuggestionList(service.candidateState.value.associationCandidates)
                    val current = service.candidateState.value
                    // 滑行出词后直接点字母：光标仍紧跟那个词时自动补空格；空格、删除或标点之后不补。
                    // 连着划两个词时当前英文词是整对（I'm done），光标仍紧跟这一笔的词就算。
                    val afterGlide = current.glidedWord.isNotEmpty() && current.pendingEnglishText.endsWith(current.glidedWord) &&
                        service.currentInputConnection?.getTextBeforeCursor(current.glidedWord.length, 0)
                            ?.toString() == current.glidedWord
                    // Japanese 英数 follows 全角／半角, so full-width letters can be typed directly.
                    val fullWidthLetter = service.textCommit.isJapaneseProfile() && service.textCommit.isFullWidthPunctuation()
                    // 西、德、法、意、俄语键盘和英文同一个「首字母大写」开关（以前只有英文会自动大写）；韩文没有大小写。
                    val autoCaps = hardwareEvent == null && !isShifted && !ExplicitLowercase.consume(key) && capitalizeEnglishHere()
                    // 越南语 Telex：这个字母给光标前的词加声调或变音（vieet → viêt），换掉光标前的词；只是追加字母时照常往下走。
                    if (letterLanguage == com.kingzcheung.xime.settings.LetterLanguage.VIETNAMESE && !afterGlide && !fullWidthLetter) {
                        val typed = if (isShifted || autoCaps) key.uppercase().takeIf { it.length == 1 } ?: key else key.lowercase()
                        val word = current.pendingEnglishText
                        val telex = vietnameseTelex.type(word, typed[0])
                        if (telex != word + typed) {
                            if (service.replaceBeforeCursor(word, telex)) {
                                val replaced = current.copy(pendingEnglishText = telex, glidedWord = "")
                                service.candidateState.value = replaced
                                return@withEditor replaced
                            }
                            // 光标前已经不是这个词（点了别处、宿主改了文字）：从这个字母重新开始。
                            vietnameseTelex.reset()
                        }
                    }
                    val next = commitEnglishLetter(current, key, isShifted || autoCaps,
                        service::supportsEnglishCandidateReplace, afterGlide = afterGlide,
                        completionOn = SettingsPreferences.isDirectWordCompletionEnabled(service)) {
                        val letter = if (fullWidthLetter) fullWidthLetters(it) else it
                        service.commitTextAndPredict(letter, isPaste = false, allowPrediction = false).accepted
                    }
                    if (next != null) {
                        englishCompletionSequence.incrementAndGet()
                        if (current.pendingEnglishText.isEmpty() || afterGlide) englishCompletionCache.clear()
                        englishCompletionPending = next.pendingEnglishText.takeIf { next.englishReplaceSupported && !service.isSecretEditor() }
                        service.candidateState.value = next.copy(
                            englishFirstCompletionPending = englishCompletionPending != null &&
                                (current.pendingEnglishText.isEmpty() || afterGlide || current.englishFirstCompletionPending) && !emailDomainTyping,
                            associationCandidates =
                            if (englishCompletionPending != null) cachedEnglishCompletions(next.pendingEnglishText)
                                ?: next.associationCandidates else next.associationCandidates)
                    }
                    // 打邮箱后缀：只给开头对得上的后缀，不出英文补全；都对不上了照常出英文补全。
                    // 按光标前的整段后缀筛（打了点以后 qq.c 的 c 才是一个新词）。
                    val domains = if (next != null && emailDomainTyping && next.englishReplaceSupported && !service.isSecretEditor())
                        EmailSuffixes.suggestions(runCatching {
                            service.currentInputConnection?.getTextBeforeCursor(EmailSuffixes.CONTEXT_LENGTH, 0)
                        }.getOrNull()) else emptyList()
                    if (next != null && domains.isNotEmpty()) {
                        englishCompletionPending = null
                        service.candidateState.value = next.copy(associationCandidates = domains, englishFirstCompletionPending = false)
                        return@withEditor null
                    }
                    next
                }
                if (next != null) requestEnglishCompletions(next)
                return@command
            }
            // 给着邮箱后缀时接着打的数字（中文键盘下还有字母）：对得上某个后缀就原样上屏、筛后缀，不进拼音。
            if (hardwareEvent == null && schemeCode == null && !mergedKey && typesEmailDomainKey(key) &&
                withEditor { commitEmailDomainKey(if (isShifted) key.uppercase() else key) }) return@command
            // 下面会先清掉联想（含邮箱后缀）；数字键盘走计算器那条路时要知道按键前是不是正给着后缀。
            val priorCandidates = service.candidateState.value
            val emailSuffixesShown = EmailSuffixes.isSuggestionList(priorCandidates.associationCandidates)
            // Keep the old frame until the first double-pinyin result can replace it in one UI update.
            val deferAssociationClear = hardwareEvent == null && !isShifted && !mergedKey && !service.uiState.value.isAsciiMode &&
                service.uiState.value.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN &&
                key.length == 1 && key[0] in 'a'..'z' && !priorCandidates.isComposing && priorCandidates.inputText.isEmpty() &&
                priorCandidates.associationCandidates.isNotEmpty() && !emailSuffixesShown &&
                !priorCandidates.isShowingRecentClipboard && !priorCandidates.isDigitPhraseList
            // Most composing keys have nothing to clear. Do not make every key wait
            // for a Main round trip before it can even reach the decoder.
            if (key.length == 1) {
                val hadPendingPrediction = service.predictionManager.hasPendingPrediction
                // Also invalidate not-yet-started prediction callbacks. Checking only
                // isPending would let a previous commit post a prediction after this key.
                service.predictionManager.invalidatePendingPredictions()
                if (!deferAssociationClear && (hadPendingPrediction || service.candidateState.value.associationCandidates.isNotEmpty())) {
                    withEditor {
                        service.predictionManager.invalidatePendingPredictions()
                        service.candidateState.value = service.candidateState.value.copy(associationCandidates = emptyList())
                    }
                }
            }
            // Literal English input has no decoder work and must not wait for its lock.
            // 邻键纠错只对触屏有意义：物理键盘按键是精确的，不做邻键纠错。
            val geometry = letterNeighbors
            val neighborMap = if (hardwareEvent == null && geometry.first == service.uiState.value.currentSchemaId) geometry.second else ""
            service.rimeEngine.setNeighborMap(neighborMap)
            // 按键落点（12-21，keyboard/TouchCosts.kt）：和按下时先算的那一键交同一段，邻键纠错关着或实体键盘时不交。
            val touch = if (key.length == 1 && key[0] in 'a'..'z') touchEntry(key[0], mergedKey, neighborMap, use = true) else null
            // 设置页的候选开关（中英混输、繁体输出、时间日期、表情、符号名、希腊字母、生僻字）：设置一变已由
            // XimeInputMethodService 的设置监听立刻写进引擎；Rime 选项随会话重建而清零，按键前再补一次。
            // 只在变了时写，免得每键触发选项通知。独立排队的九键数字由切方案时同步。
            if (key.length == 1 && key[0].isLetterOrDigit()) service.sessionController.applyCandidateOptions()
            if (schemeCode != null) {
                // 第三方方案的符号编码键（#87）：先交给 Rime；方案没处理再按空闲时的标点规则上屏。
                val result = service.rimeEngine.processQueuedKeyAndGetResult(schemeCode[0].code, 0)
                if (result.processed) {
                    if (result.committedText.isNotEmpty()) withEditor { service.commitText(result.committedText) }
                    sendTransformedResult(result)
                } else service.textCommit.literalSubmission(key,
                    hardware = hardwareEvent != null)?.invoke()
                return@command
            }
            if (service.japaneseInputController.handleKey(key, isShifted)) return@command
            val state = service.uiState.value
            val candState = service.candidateState.value
            if (routeDirectJapaneseRomaji(state, key, isShifted)) return@command
            var needsUIUpdate = false
            var pendingResult: com.kingzcheung.xime.rime.RimeProcessResult? = null
            var committedText: String? = null

            if (!state.isAsciiMode && state.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.ZHUYIN &&
                routeZhuyinKey(key, hardwareEvent)) return@command
            
            when (key) {
                "clear_composition" -> {
                    // 只清输入态（预编辑/候选/联想/partial 累积/计算器/左栏），不动已上屏文本。
                    // 清理逻辑见 clearInputStateForKeys()（与 clear_all 输入态分支共用）。
                    clearInputStateForKeys()
                    needsUIUpdate = true
                }
                "clear_all" -> {
                    // 上滑清空 = 多次退格快捷方式（对标主流输入法）：输入态只清输入态，空闲态清空全部已上屏。
                    // 引擎繁忙时不把未知状态当成空闲，更不能清正文。
                    if (service.rimeEngine.compositionActiveForDeletion() == null) return@command
                    // 「打字中清空整个输入框」（默认关）：打字中也直接清整个输入框，没上屏的拼音丢掉，撤回只放回输入框原来的字。
                    val clearPrefs = com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(service)
                    val wholeField = clearPrefs.getBoolean(
                        com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.CLEAR_ALL_WHILE_COMPOSING_KEY, false)
                    // 「只清空光标前的内容」（默认关）：清输入框时光标后的字留着。
                    val beforeOnly = clearPrefs.getBoolean(
                        com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.CLEAR_BEFORE_CURSOR_ONLY_KEY, false)
                    // 「退格直接删字」同时管滑动清空（原「滑动清空时跳过联想」11-08 并入）。
                    val skipAssociation = SettingsPreferences.isDeleteSkipsAssociation(service)
                    // 打开「退格不删建议条」后建议条不算输入内容：上滑清空该清框里的字，不能只收起条（#929）。
                    val keepBar = com.kingzcheung.xime.clipboard.clipboardBarKeepsOnDelete(service)
                    val scopeState = if (keepBar) candState.copy(isShowingRecentClipboard = false) else candState
                    val scope = ClearAllScope.of(hasInputState(scopeState, includeAssociation = !skipAssociation), wholeField)
                    service.lastClearedComposition = null
                    service.rimeEngine.discardClearUndo()
                    val savedPartials = service.t9PartialSegments.toList()
                    val selectedCount = service.uiState.value.t9RightCandidateSelectedCount
                    val selectedPinyin = service.uiState.value.t9SelectedCandidatePinyin
                    val savedComposition = scope.composition && candState.pendingEnglishText.isEmpty() &&
                        !service.isSecretEditor() && service.rimeEngine.saveClearUndo()
                    // 清的是焦点所在的框：键盘自己的输入框（新增固定等）有焦点时清它，不清后面应用的框。
                    service.lastClearedTarget = service.uiState.value.inputTarget
                    // 清空比之前的左右滑删字新，撤回放回的是这次清空。
                    service.lastSwipeDelete = null
                    if (!scope.field) {
                        service.lastClearedDocument = null
                        // 输入态：只清输入态（等价于 clear_composition），并记录 lastClearedText 供下滑撤回。
                        // 需在 clearInputStateForKeys() 之前记录（该函数会清空 preeditText/inputText）。
                        val pendingEnglish = candState.pendingEnglishText
                        if (pendingEnglish.isNotEmpty()) {
                            // 直接上屏模式：英文编码已逐字落盘，"清输入态"需回删屏上对应字符；
                            // 校验光标前文本一致才删除并记录撤回，否则只清状态不动已上屏文本。
                            val removed = withEditor {
                                val ic = service.editorConnection() ?: return@withEditor false
                                val before = runCatching {
                                    ic.getTextBeforeCursor(pendingEnglish.length, 0)?.toString()
                                }.getOrNull()
                                before == pendingEnglish && ic.deleteSurroundingText(pendingEnglish.length, 0)
                            }
                            if (removed) service.lastClearedText = pendingEnglish
                        } else {
                            // 撤回重放用 inputText（原始键入串）：preeditText 现为带回显分隔符的
                            // 展示串（如 ni'hao），上屏必须无分隔符版本。T9 时 inputText 为合成显示态，
                            // 与 preeditText 同值，行为不变。
                            service.lastClearedText = candState.inputText
                        }
                        clearInputStateForKeys()
                    } else {
                        // 直接上屏的英文已经在输入框里，跟着下面整框一起删、一起撤回，这里不单独回删。
                        // 输入框本来是空的（只有拼音）时，撤回照原来一样放回拼音。
                        service.predictionManager.invalidatePendingPredictions()
                        val composedText = if (scope.composition && candState.pendingEnglishText.isEmpty()) candState.inputText else ""
                        if (scope.composition) clearInputStateForKeys()
                        // 空闲态：清空整个输入框（光标前、选区、光标后），记下来供下滑撤回原位恢复。
                        service.calculatorEngine.clear()
                        updateCalculatorCandidates()
                        // 清空 partial 累积，避免残留词被 buildT9DisplayState 拼进下一轮 preedit。
                        service.t9PartialSegments.clear()
                        endQueuedComposition()
                        // 建议条留着：上滑清空只清框里的内容（#929）。开关关着时照旧清掉。
                        val stripNow = if (keepBar) clipboardStripOnly(service.candidateState.value) else CandidateState()
                        service.candidateState.value = service.candidateState.value.copy(
                            candidates = stripNow.candidates,
                            candidateComments = stripNow.candidateComments,
                            associationCandidates = emptyList(),
                            pendingEnglishText = "",
                            englishFirstCompletionPending = false,
                            inputText = "",
                            isComposing = false,
                            clipboardImage = stripNow.clipboardImage,
                            clipboardExtractedCount = stripNow.clipboardExtractedCount,
                            smsVerificationCode = stripNow.smsVerificationCode,
                            isShowingRecentClipboard = stripNow.isShowingRecentClipboard,
                            candidateActions = emptyList()
                        )
                        var rejected: String? = null
                        withEditor {
                            service.lastClearedText = ""
                            service.lastClearedDocument = null
                            rejected = rejectedCommitBefore(clearing = true)
                            service.editorConnection()?.let { ic ->
                                if (!service.uiState.value.inputTarget.isInternal) service.endComposingInputBox()
                                val limit = XimeInputMethodService.SAFE_TEXT_LIMIT
                                val document = ic.readDocumentForClear(limit) ?: return@let
                                service.lastClearedDocument = ic.clearDocument(document, limit,
                                    stillCurrent = { service.editorConnection() === ic }, beforeOnly = beforeOnly)
                            }
                            if (service.lastClearedDocument == null) service.lastClearedText = composedText
                        }
                        rejected?.let(::unlearnRejectedCommit)
                    }
                    if (savedComposition) {
                        val saved = withEditor {
                            runCatching {
                                val ic = service.editorConnection() ?: return@runCatching null
                                val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return@runCatching null
                                val after = ic.getTextAfterCursor(64, 0)?.toString() ?: return@runCatching null
                                if (!ic.getSelectedText(0).isNullOrEmpty()) return@runCatching null
                                ClearedComposition(service.uiState.value.inputSessionId, ic, before, after,
                                    service.rimeEngine.currentCandidateRevision(), savedPartials, selectedCount, selectedPinyin)
                            }.getOrNull()
                        }
                        if (saved != null) {
                            service.lastClearedComposition = saved
                            service.lastClearedText = ""
                        } else service.rimeEngine.discardClearUndo()
                    }
                    needsUIUpdate = true
                }
                "undo_clear" -> {
                    // 下滑撤回 = 撤销"上滑清空"，仅空闲态有效（输入态恢复会插入错误位置），
                    // 判定与 clear_all 共用 hasInputState()。
                    // 只放回清掉它的那个框（应用的框 / 新增固定等键盘自己的框）。
                    // 左右滑删字之后也能撤回（别人 11-05 的需求）：它比清空新，先放回它；滑完改过输入框就不放。
                    val swiped = service.lastSwipeDelete.takeUnless { hasInputState(candState) }
                    if (swiped != null && withEditor { swiped.undo() }) {
                        service.lastSwipeDelete = null
                    } else if (!hasInputState(candState) && service.lastClearedTarget == service.uiState.value.inputTarget) {
                        val composition = service.lastClearedComposition
                        if (composition != null) {
                            val ready = withEditor {
                                runCatching {
                                    val ic = service.editorConnection()
                                    ic === composition.connection && service.uiState.value.inputSessionId == composition.session &&
                                        ic.getTextBeforeCursor(64, 0)?.toString() == composition.before &&
                                        ic.getTextAfterCursor(64, 0)?.toString() == composition.after &&
                                        ic.getSelectedText(0).isNullOrEmpty()
                                }.getOrDefault(false)
                            }
                            if (!ready || !service.rimeEngine.isCandidateRevisionCurrent(composition.revision)) return@command
                            val document = service.lastClearedDocument
                            if (document != null && !withEditor {
                                    composition.connection.restoreDocument(document, XimeInputMethodService.SAFE_TEXT_LIMIT)
                                }) return@command
                            val result = service.rimeEngine.restoreClearUndo(composition.revision) ?: return@command
                            val transformed = service.candidateTransform.transformFor(result)
                            service.lastClearedComposition = null
                            service.lastClearedDocument = null
                            service.t9PartialSegments.clear()
                            service.t9PartialSegments.addAll(composition.partialSegments)
                            withEditor {
                                service.uiState.value = service.uiState.value.copy(
                                    t9RightCandidateSelectedCount = composition.selectedCount,
                                    t9SelectedCandidatePinyin = composition.selectedPinyin)
                                if (isT9Schema(service.uiState.value.currentSchemaId))
                                    service.keyboardCallbacks?.onT9RefreshAfterPreeditEdit?.invoke()
                                service.sessionController.updateUIWithResult(
                                    transformed?.let { result.copy(candidates = it.candidates.toTypedArray()) } ?: result,
                                    transformed?.actions ?: emptyList())
                            }
                            return@command
                        }
                        val text = service.lastClearedText
                        val document = service.lastClearedDocument
                        if (document != null) withEditor {
                            // 整框清空的撤回：原位放回、光标回原处；清空后输入框被改过就不放（审计 F06）。
                            val ic = service.editorConnection() ?: return@withEditor
                            if (ic.restoreDocument(document, XimeInputMethodService.SAFE_TEXT_LIMIT)) service.lastClearedDocument = null
                        } else if (text.isNotEmpty()) {
                            service.lastClearedText = ""
                            withEditor {
                                val ic = service.editorConnection()
                                if (ic != null) {
                                    // newCursorPosition=1：光标停在撤回内容末尾；
                                    // 传 text.length 会被 clamp 到整段文本末尾。
                                    ic.commitText(text, 1)
                                }
                            }
                        }
                    }
                    needsUIUpdate = true
                }
                "enter" -> {
                    service.calculatorEngine.clear()
                    val japaneseResult = service.rimeEngine.processJapaneseEnterIfComposing()
                    if (japaneseResult != null) {
                        // 原生 Return 按日语方案提交假名读音；commit 不能经过可覆盖的 UI channel。
                        if (japaneseResult.committedText.isNotEmpty()) {
                            withEditor { service.commitText(japaneseResult.committedText) }
                        }
                        if (japaneseResult.processed || japaneseResult.committedText.isNotEmpty()) {
                            sendTransformedResult(japaneseResult)
                        }
                        // 未处理时保留输入；成功时按结果刷新，不能再 clearComposition 或重复取 commit。
                        return@command
                    }
                    // 注音（大千）屏幕键盘打字中按回车：上屏高亮的候选，和实体键盘回车（见上面 zhuyinHardwareActive 那条）一样。
                    // 大千的空格在音节后是第一声，没打声调时不点候选就只能按回车；Rime 注音、Gboard 注音回车都上屏转好的字
                    // （注音用户 11-26：没打声调按回车要直接出候选）。以前上屏的是注音符号本身。没有候选时照下面原来的路走。
                    if (ZhuyinKeys.enterSelectsCandidate(zhuyin = hardwareEvent == null && zhuyinHardwareActive(),
                            composing = candState.isComposing, candidateCount = candState.candidates.size)) {
                        selectCandidateAsync(candState.spaceCandidateIndex(state.inputProfile), snapshot = candState)
                        return@command
                    }
                    val engineInput = service.rimeEngine.getInput()
                    // UI publication may lag the FIFO. Enter consumes unfinished input;
                    // only a subsequent, idle Enter may invoke the editor action.
                    // 西班牙语的字母已逐字上屏，没有可提交的输入：回车照常换行或执行动作。
                    if (engineInput.isNotEmpty() || candState.isComposing ||
                        (!state.isAsciiMode && !state.inputProfile.typesLettersDirectly &&
                            candState.pendingEnglishText.isNotEmpty())) {
                        // T9 和 14 键提交屏上的解码拼音（T9 含 partial commit 累积），其他用 RIME input。
                        val isT9 = isT9Schema(state.currentSchemaId)
                        val input = rawCompositionCommitText(engineInput, candState.rawCommitPreedit(state.inputProfile, engineInput), isT9,
                            usesMergedLetterKeys(state.inputProfile.layout))
                        if (input.isNotEmpty()) {
                            val accepted = withEditor { service.submitText(input).accepted }
                            if (!accepted) return@command
                            // English typed by hand (Obsidian) is offered again next time, dictionary or not.
                            if (!isT9 && state.remembersEnglishOnEnter(input)) {
                                val rimeDir = com.kingzcheung.xime.settings.SchemaManager.getRimeDir(service)
                                val word = if (wordsAutoCapped && typesEnglishWords(state.inputProfile, state.isAsciiMode))
                                    spellingWithoutAutoCap(input) else input
                                com.kingzcheung.xime.settings.EnglishWordMemory.remember(rimeDir, word)
                            }
                        }
                        // 同步清空，避免异步 postRimeJob 延迟导致后续 backspace 拿到旧状态。
                        if (isT9) service.t9PartialSegments.clear()
                        endQueuedComposition()
                        withEditor { service.endComposingInputBox() }
                        needsUIUpdate = true
                    } else {
                        service.rimeEngine.clearComposition()
                        withEditor {
                            if (state.showQuickSendForm) service.submitText("\n") else performIdleEnter()
                        }
                    }
                    withEditor {
                        service.candidateState.value = service.candidateState.value.copy(
                            inputText = "",
                            preeditText = "",
                            pendingEnglishText = "",
                            candidates = emptyList(),
                            candidateComments = emptyList(),
                            associationCandidates = emptyList(),
                            isComposing = false
                        )
                        if (isT9Schema(state.currentSchemaId)) {
                            service.keyboardCallbacks?.onT9CompositionCleared?.invoke()
                            service.uiState.value = service.uiState.value.copy(
                                t9RightCandidateSelectedCount = 0,
                                t9SelectedCandidatePinyin = ""
                            )
                        }
                    }
                }
                "space" -> {
                    // 打完最后一个字母马上按、或按的时候候选正在整理：按整理后的那一版上屏。
                    val pick = if (spacePress == null || !spaceRefines() ||
                        candState.pendingEnglishText.isNotEmpty() || spaceSnapshot?.isComposing == false) null
                    else (spaceSnapshot ?: candState).let {
                        service.sessionController.refineForSpace(it, it.spaceCandidateIndex(state.inputProfile), spacePress)
                    }
                    if (pick?.text != null) {
                        commitPreparedText(pick.text, isT9Schema(state.currentSchemaId))
                        return@command
                    }
                    val candState = pick?.state ?: candState
                    // 九键抬手时记下的候选已经上屏（连按空格）、或刷新后没有候选：照下面普通的空格处理。
                    if (spaceSnapshot != null && (pick == null || pick.state.isComposing && pick.state.candidates.isNotEmpty())) {
                        if (!spaceSnapshot.isComposing) withEditor {
                            if (spaceSnapshot.hasSameSelectionSource(service.candidateState.value) &&
                                spaceSnapshot.associationCandidates == service.candidateState.value.associationCandidates) {
                                selectAssociation(spaceSnapshot.focusedT9AssociationIndex ?: return@withEditor)
                            }
                        } else {
                            val held = pick?.state ?: spaceSnapshot
                            val index = pick?.index ?: spaceSnapshot.highlightedCandidateIndex
                            if (!withEditor { commitHeldCandidateEnglish(held, index) }) selectCandidateAsync(index, snapshot = held)
                        }
                        return@command
                    }
                    val pendingEnglish = candState.pendingEnglishText

                    if (pendingEnglish.isNotEmpty()) {
                        // 直接上屏模式：词已逐字落盘，此处只提交空格并结束本轮英文输入。
                        val committedWord = withEditor {
                            val capitalize = pendingEnglish == "i" && englishOptionsAllowed() &&
                                SettingsPreferences.getPrefsPublic(service).getBoolean(
                                    com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.ENGLISH_CAPITAL_I_KEY, false)
                            val word = commitDirectEnglishSpace(pendingEnglish, capitalize,
                                if (capitalize) service.editorConnection() else null) { service.commitText(" ") }
                            service.candidateState.value = service.candidateState.value.copy(
                                pendingEnglishText = "",
                                associationCandidates = emptyList()
                            )
                            word
                        }
                        if (hardwareEvent == null) requestEnglishNextWords(committedWord)
                    } else if (candState.isComposing) {
                        if (candState.candidates.isNotEmpty()) {
                            val index = pick?.index ?: candState.spaceCandidateIndex(state.inputProfile)
                            if (hardwareEvent != null || !withEditor { commitHeldCandidateEnglish(candState, index) }) {
                                selectCandidateAsync(index, snapshot = candState)
                            }
                        } else {
                            val input = candState.inputText
                            if (input.isNotEmpty()) {
                                withEditor {
                                    service.commitText(input)
                                    service.candidateState.value = service.candidateState.value.copy(
                                        inputText = "",
                                        preeditText = "",
                                        isComposing = false,
                                        pendingEnglishText = "",
                                        candidates = emptyList(),
                                        candidateComments = emptyList(),
                                        associationCandidates = emptyList(),
                                        candidateActions = emptyList()
                                    )
                                }
                                endQueuedComposition()
                                // T9模式：清空partialCommit累积文本，避免下一轮输入
                                // preedit中残留上一轮的提交内容（如"看"→下一轮"看jihua"）
                                if (isT9Schema(state.currentSchemaId)) {
                                    withEditor {
                                        service.t9PartialSegments.clear()
                                        service.keyboardCallbacks?.onT9CompositionCleared?.invoke()
                                        service.uiState.value = service.uiState.value.copy(
                                            t9RightCandidateSelectedCount = 0,
                                            t9SelectedCandidatePinyin = ""
                                        )
                                    }
                                }
                                needsUIUpdate = true
                            }
                        }
                    } else if (!state.isAsciiMode &&
                        hardwareEvent == null && SettingsPreferences.isSpaceCommitAssociationEnabled(service) &&
                        candState.associationCandidates.isNotEmpty() && !candState.isDeletionRecovery &&
                        // 英文下一词只能点选：空格还是空格（空格的意思不改，他 11-30、12-07）。
                        englishNextWordList != candState.associationCandidates &&
                        // 打数字给的短语只能点选：数字后面按空格还是空格。
                        !candState.isDigitPhraseList &&
                        // 邮箱后缀只能点选：@ 后面按空格还是空格。
                        !EmailSuffixes.isSuggestionList(candState.associationCandidates)
                    ) {
                        // 空格和点选走同一提交：单次联想只限制这一次，不能留标志误吞下一次输入的联想。
                        withEditor { selectAssociation(0) }
                    } else {
                        withEditor {
                            service.commitText(service.textCommit.keyboardLiteral(" "))
                            if (manualSpacePick != null && selectedEnglishCompletion.onSpaceCommitted(manualSpacePick))
                                requestEnglishNextWords(manualSpacePick.word, manualSpacePick)
                            else if (hardwareEvent == null) requestWordsSchemeNextWords()
                        }
                    }
                }
                "word_separator" -> {
                    if (candState.isComposing || candState.inputText.isNotEmpty()) {
                        val result = service.rimeEngine.processQueuedKeyAndGetResult(0x27, 0)
                        if (result.processed) {
                            sendTransformedResult(result)
                        } else {
                            needsUIUpdate = true
                        }
                    } else {
                        needsUIUpdate = true
                    }
                }
                "shift" -> {
                }
                "mode_change" -> {
                }
                "ime_switch" -> {
                    // Preserve the existing immediate ASCII preview for the default behavior.
                    // A configured cycle/pair may select another native language and cannot invert ASCII.
                    val switchOptions = com.kingzcheung.xime.settings.LanguageSwitchPreferences.forRequest(
                        com.kingzcheung.xime.settings.LanguageSwitchPreferences.read(service), languageSwitchMode)
                    if (switchOptions.mode ==
                        com.kingzcheung.xime.settings.LanguageSwitchMode.CURRENT_ENGLISH) {
                        val state = service.uiState.value
                        val schemaId = service.rimeEngine.getCurrentSchema()
                        val schemaLanguage = com.kingzcheung.xime.settings.InputModes.languageOf(schemaId, state.schemas)
                        val enabledLanguages = com.kingzcheung.xime.settings.LanguagePreferences.enabled(service)
                        val nativeLanguageEnabled = schemaLanguage in enabledLanguages
                        val optimisticTarget = if (nativeLanguageEnabled) !state.isAsciiMode else true
                        // 德语这类语言上点语言键是回排第一的语言（不是英文）：不先把界面翻成英文，等切完再换。
                        val goesHome = !state.isAsciiMode && com.kingzcheung.xime.settings.LanguageSwitchPreferences.homeFrom(
                            schemaLanguage, com.kingzcheung.xime.settings.InputModes.languageOrder(service), enabledLanguages) != null
                        if (!goesHome) withEditor {
                            service.uiState.value = service.uiState.value.copy(isAsciiMode = optimisticTarget)
                            service.keyboardViewModel.dispatch(
                                com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction.AsciiModeChanged(optimisticTarget, schemaId)
                            )
                        }
                    }
                    // 在 key-processing 线程上执行切换：toggleAsciiMode 阻塞等待 rimeLock
                    // （部署/维护持锁时排队，完成后自动切换），不在主线程阻塞避免 ANR。
                    val t0 = System.nanoTime()
                    FileLogger.i(XimeInputMethodService.TAG, "ime_switch dispatched, ui ascii=${service.uiState.value.isAsciiMode}, thread=${Thread.currentThread().name}")
                    if (!service.schemaController.switchInputMethod(useLanguageKeyPreference = true,
                            languageSwitchMode = languageSwitchMode)) {
                        // 失败后继续显示引擎的实际状态。
                        withEditor {
                            val actualAscii = service.rimeEngine.isAsciiMode()
                            service.uiState.value = service.uiState.value.copy(isAsciiMode = actualAscii)
                            service.keyboardViewModel.dispatch(
                                com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction.AsciiModeChanged(actualAscii, service.rimeEngine.getCurrentSchema())
                            )
                        }
                    }
                    FileLogger.i(XimeInputMethodService.TAG, "ime_switch handled, total ${(System.nanoTime() - t0) / 1_000_000}ms (queue+rimeLock+main)")
                }
                "abc" -> {
                    service.calculatorEngine.clear()
                    updateCalculatorCandidates()
                }
                "number", "common_symbol" -> {
                    // Number/CommonSymbol 内部切换由 KeyboardView 的 key handler 处理
                }
                "emoji" -> {
                    withEditor {
                        service.commitText("😊")
                    }
                }
                else -> {
                    val isNumberKeyboard = service.keyboardViewModel.keyboardState.value is com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.Number
                    val isCommonSymbolKeyboard = service.keyboardViewModel.keyboardState.value is com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.CommonSymbol

                    val routeResult = com.kingzcheung.xime.calculator.routeCalculatorKey(
                        key = key,
                        isNumberKeyboard = isNumberKeyboard,
                        isCommonSymbolKeyboard = isCommonSymbolKeyboard,
                        calculatorEngine = service.calculatorEngine,
                    )
                    if (routeResult is com.kingzcheung.xime.calculator.CalculatorRouteResult.Handled) {
                        // 给着邮箱后缀时接着打的数字、点、减号是后缀的一部分（数字键盘以前不给后缀：@ 走这里直接上屏）。
                        // 这时候选栏已经在上面清掉了，按按键前记下的算。
                        val emailDomain = emailSuffixesShown
                        val literal = withEditor {
                            service.textCommit.keyboardLiteral(routeResult.commitText, numberPanel = isNumberKeyboard)
                                .also {
                                    service.commitText(it)
                                    if (isNumberKeyboard && com.kingzcheung.xime.calculator.CalculatorEngine.isCalculatorKey(key))
                                        syncCalculatorWithEditor(it)
                                }
                        }
                        // 数字键盘上打了字：收起候选栏里刚复制的内容（截图后才冒出来的图片也一样），和主键盘一打字就换成候选一样。
                        // 以前只有切到数字键盘那一下清，图片晚到或在数字键盘里截图时一直占着候选栏，数字进不去（#542）。
                        if (isNumberKeyboard && literal.isNotEmpty()) hideClipboardSuggestionsForTyping()
                        if (isNumberKeyboard) updateCalculatorCandidates()
                        // 数字键盘、常用符号面板打的 @：和主键盘一样给邮箱后缀（默认开），接着打的数字、点重新筛。
                        if (literal == "@" || literal == "＠" ||
                            emailDomain && literal.isNotEmpty() && literal.all { it == '.' || it == '-' || it in '0'..'9' })
                            offerEmailSuffixesAfterAt()
                        // 数字键盘打的数字：对得上「我的短语」编码的短语放到候选栏（默认开）。
                        if (isNumberKeyboard && key.length == 1 && key[0] in '0'..'9') offerDigitPhrases()
                        needsUIUpdate = true
                        return@command
                    }

                    val pendingEnglish = candState.pendingEnglishText
                    
                    // 非计算器键清除计算器状态
                    if (!key.matches(Regex("[0-9]")) && key !in listOf("+", "-", "*", "/", ".")) {
                        if (service.calculatorEngine.isActive() || service.calculatorEngine.getCandidate() != null) {
                            service.calculatorEngine.clear()
                            updateCalculatorCandidates()
                        }
                    }
                    
                    // 计算器模式：追踪数字、运算符和小数点
                    if (key.matches(Regex("[0-9]")) || key in listOf("+", "-", "*", "/", ".")) {
                        if (key.matches(Regex("[0-9]")) || key == ".") {
                            service.calculatorEngine.handleDigit(key)
                        } else {
                            service.calculatorEngine.handleOperator(key)
                        }
                        updateCalculatorCandidates()
                    }
                    
                    // 数字选词拦截（插件候选变换存在时）：数字键不进入引擎——rime 会自行选
                    // 引擎候选并返回 committedText，绕过插件候选；映射为对应位置显示候选的
                    // 点击（selectCandidateAsync 按 candidateActions 分流上屏）。
                    // actions 为空（无变换）时保持原生数字选词行为不变。
                    if (!state.isAsciiMode && candState.isComposing &&
                        key.length == 1 && key[0] in '1'..'9' &&
                        !(isRimeIceCapitalSchema(state.currentSchemaId) && isUnicodeCodeInput(candState.inputText)) &&
                        !continuesPhraseCode(key)
                    ) {
                        val actions = service.candidateState.value.candidateActions
                        val digitIndex = key[0] - '1'
                        if (actions.isNotEmpty() && digitIndex < service.candidateState.value.candidates.size) {
                            selectCandidateAsync(digitIndex)
                            return@command
                        }
                    }

                    // 所有按键统一经过 Rime 引擎
                    // 字母键不进入此分支（即使 pendingEnglish 非空），需要继续积累编码
                    // 英文模式（isAsciiMode）下非字母键（QWERTY 上滑的数字/符号、数字/符号面板）
                    // 直接上屏，不进入 Rime 引擎与 pendingEnglish 累积（上滑字符即输即上）。
                    if ((state.isAsciiMode || pendingEnglish.isNotEmpty()) && !key.matches(Regex("[a-zA-Z]"))) {
                        val finalKey = key
                        withEditor {
                            // 直接上屏模式：pendingEnglish 对应字符已逐字落盘，只提交增量键值。
                            service.commitText(finalKey)
                            service.candidateState.value = service.candidateState.value.copy(
                                pendingEnglishText = "",
                                associationCandidates = emptyList()
                            )
                        }
                    } else {
                        val isChinese = !state.isAsciiMode
                        val char = key
                        val japaneseCase = JapaneseTyping.usesKanaCase(state.currentSchemaId, state.isAsciiMode)
                        val keyCode = when {
                            japaneseCase -> JapaneseTyping.keyCode(key, isShifted)
                            mergedKey -> service.rimeEngine.mergedLetterKeyCode(key[0])
                            else -> customSwipe?.takeIf { hardwareEvent == null }?.exactKeyCode(key, isShifted, state)
                                ?: key.lowercase()[0].code
                        }
                        val mask = if (isShifted && !japaneseCase) KeyEvent.META_SHIFT_ON else 0
                        val isLetter = key.matches(Regex("[a-zA-Z]"))
                        val isShiftedChinese = isShifted && isChinese && isLetter && !japaneseCase

                        // 非 ASCII 可打印字符（全角符号/中文标点）：直接上屏，不进入 Rime 引擎。
                        // Rime processKey 只接受标准键码，全角键码（如 U+FF0F）无法识别会被静默
                        // 丢弃，导致中文模式下符号面板点击全角字符无输出（与 Trime onText 行为一致）。
                        if (char.isNotEmpty() && char.any { it.code > 0x7E }) {
                            committedText = char
                            needsUIUpdate = true
                        } else if (isShifted && !isLetter) {
                            if (char.length == 1) {
                                val charCode = char[0].code
                                val processed = service.rimeEngine.processKey(charCode, 0)
                                if (processed) {
                                    val result = service.rimeEngine.getProcessResult(processed)
                                    // commitText 不走 CONFLATED channel：channel 会覆盖丢弃未消费事件，
                                    // 快速打字时中间的 commitText 会被吞（吃键）。
                                    if (result.committedText.isNotEmpty()) {
                                        withEditor { service.commitText(result.committedText) }
                                    }
                                    sendTransformedResult(result) { if (service.calculatorEngine.isActive()) updateCalculatorCandidates() }
                                } else {
                                    committedText = char
                                    needsUIUpdate = true
                                }
                            } else {
                                committedText = char
                                needsUIUpdate = true
                            }
                        } else {
                            // 注：T9 数字键不经过此处（T9KeyboardLayout 直接调
                            // controller.onDigitPressed → applyComposition）。
                            // 大写字母（Shift、Caps Lock 或 Shift 拖线中途在字母区松手）在 26 键全拼和双拼里
                            // 参与组字：字母表含 A–Z，大写串进当前输入（zuogeDNAjiance → 做个DNA检测，
                            // Transformer、KFC 由英文词库和自动大写给出），已打的拼音不被顶上屏。
                            // 实体键盘的 Caps Lock 键本身不一样：按下那一下先把已打的拼音原样上屏（照电脑上的习惯，
                            // 见 onKeyDown），之后锁着大写打的字母才从这里进组字。
                            // 中文全拼、双拼里大写字母并进拼音，是为了打着拼音接 DNA 这类大写（zuogeDNAjiance）、锁着大写打缩写。
                            // 没在打拼音时按一下 Shift 打的大写字母直接上屏，和其他方案一样，不用再去候选栏点（12-20 群友录屏）。
                            // 英文单词方案和字母表里有大写的第三方方案（大写是编码）照旧进组字。
                            val capitalsInRime = isShiftedChinese && !mergedKey && service.t9PartialSegments.isEmpty() &&
                                (state.currentSchemaId == com.kingzcheung.xime.settings.InputModes.ENGLISH_WORDS ||
                                    externalCapitalInRime(char[0]) ||
                                    state.composesEnglishInChinese() &&
                                    (capsLocked || service.rimeEngine.readQueuedInput()?.isNotEmpty() == true))
                            // 其余方案（如 14 键的大写代表合并键）不能把大写当英文编码：已打的字母按原样连同大写字母上屏，
                            // 不丢弃拼音（与桌面端“整串按原样处理”一致）。
                            if (isShiftedChinese && !capitalsInRime && (service.rimeEngine.readQueuedInput()?.isNotEmpty() == true ||
                                    service.t9PartialSegments.isNotEmpty())) {
                                commitHardwareLiteral(char)
                                return@command
                            }
                            // 打着带数字的 Unicode 码（U2、U26）接着打 a–f 以外的字母：不是在打码，先把它原样上屏，
                            // 字母照常起新的编码（U2 kanle → U2看了）。先看屏上的编码，不是 U 起头就不读引擎。
                            if (isChinese && isLetter && !japaneseCase && !mergedKey && char[0] !in 'a'..'f' &&
                                candState.inputText.firstOrNull() == 'U' && isRimeIceCapitalSchema(state.currentSchemaId) &&
                                service.rimeEngine.readQueuedInput()?.let(::isUnicodeCodeWithDigit) == true) {
                                if (!commitHardwareLiteral("")) return@command
                            }
                            // 英文单词方案开着「首字母大写」：句首打的第一个字母按大写进组字区，候选跟着首字母大写（Hello），
                            // 和英文直接输入同一规则（#311）；实体键盘、手动 Shift 不在此列，打到一半不再判断。
                            val wordsFirstLetter = isLetter && !mergedKey && typesEnglishWords(state.inputProfile, state.isAsciiMode) &&
                                service.rimeEngine.readQueuedInput().isNullOrEmpty()
                            val wordsSentenceCap = wordsFirstLetter && hardwareEvent == null && !isShifted &&
                                !ExplicitLowercase.consume(key) &&
                                SettingsPreferences.getPrefsPublic(service).getBoolean(ENGLISH_SENTENCE_CAPS, false) &&
                                withEditor { capitalizeEnglishHere() }
                            if (wordsFirstLetter) {
                                // 告诉 cyime_english_words.lua 这次首字母是自动大写的：首选后给小写的，选过小写的记住（#465）。
                                service.rimeEngine.setOption("_cyime_autocap", wordsSentenceCap)
                                wordsAutoCapped = wordsSentenceCap
                            }
                            // 上文（同九键 t9LeftContext）：只在屏上没有编码、要开始新一轮组词时读一次光标前 16 个字。
                            val letterContext = if (isChinese && isLetter && !state.isAsciiMode && candState.inputText.isEmpty() &&
                                service.t9PartialSegments.isEmpty() && !service.isSecretEditor())
                                service.sentenceContextBefore()
                            else null
                            val result = if (capitalsInRime || wordsSentenceCap) service.rimeEngine.processQueuedKeyAndGetResult(char.uppercase()[0].code, 0)
                                else if (isChinese && isLetter && candState.inputText.isEmpty())
                                    service.rimeEngine.processQueuedLetterKeyAndGetResult(keyCode, mask, letterContext, touch)
                                else service.rimeEngine.processQueuedKeyAndGetResult(keyCode, mask, touch)
                            if (result.processed) {
                                if (isShiftedChinese && !capitalsInRime && result.committedText != char) {
                                    service.rimeEngine.clearComposition()
                                    committedText = char
                                    needsUIUpdate = true
                                } else {
                                    val committed = result.committedText
                                    if (state.isAsciiMode && committed.isNotEmpty() && result.inputText.isEmpty() && result.candidates.isEmpty()) {
                                        val current = candState.pendingEnglishText
                                        val newPending = current + committed
                                        service.candidateState.value = service.candidateState.value.copy(pendingEnglishText = newPending)
                                        // 直接上屏模式：只提交 Rime 返回的增量字符（如智能引号转换结果），
                                        // 整段 pending 对应的文本已逐字上屏，不可重复提交。
                                        withEditor {
                                            service.commitText(committed)
                                        }
                                        sendTransformedResult(result) { if (service.calculatorEngine.isActive()) updateCalculatorCandidates() }
                                    } else {
                                        if (committed.isNotEmpty()) {
                                            withEditor { service.commitText(committed) }
                                        }
                                        sendTransformedResult(result, clearPreviousAssociation = deferAssociationClear) { if (service.calculatorEngine.isActive()) updateCalculatorCandidates() }
                                    }
                                }
                            } else {
                                val isAscii = state.isAsciiMode
                                if (!candState.isComposing || isShiftedChinese) {
                                                    if (isAscii) {
                                                        val charToCommit = if (isShifted) char.uppercase() else char.lowercase()
                                                        val currentPending = candState.pendingEnglishText
                                                        val newPending = currentPending + charToCommit
                                                        // 英文直接上屏模式：字符不经 composing region，即输即落盘；
                                                        // pendingEnglishText 仅作编码记录（供联想与选中候选后回删替换校验）。
                                                        withEditor {
                                                            service.commitText(charToCommit)
                                                        }
                                                        service.candidateState.value = service.candidateState.value.copy(
                                                            pendingEnglishText = newPending,
                                                            associationCandidates = emptyList(),
                                                            englishReplaceSupported = service.supportsEnglishCandidateReplace()
                                                        )
                                                        needsUIUpdate = true
                                    } else {
                                        committedText = char
                                        needsUIUpdate = true
                                    }
                                } else {
                                    val candidateText = if (service.rimeEngine.selectCandidate(0)) {
                                        service.rimeEngine.commit()
                                    } else {
                                        ""
                                    }
                                    committedText = candidateText + char
                                    needsUIUpdate = true
                                }
                            }
                        }
                    }
                }
            }
            
            if (needsUIUpdate) {
                val result = pendingResult
                val textToCommit = committedText
                if (result != null) {
                    if (textToCommit != null) {
                        withEditor { service.commitText(textToCommit) }
                    }
                    sendTransformedResult(result) {
                        if (service.calculatorEngine.isActive()) {
                            updateCalculatorCandidates()
                        }
                    }
                } else {
                    val capturedInputText = service.rimeEngine.getInput()
                    val capturedCandidates = service.rimeEngine.getCandidatesWithComments()
                    val capturedIsAscii = service.rimeEngine.isAsciiMode()
                    val capturedHasNext = service.rimeEngine.hasNextPage()
                    val capturedHasPrev = service.rimeEngine.hasPrevPage()
                    // 候选词变换（hotPath 插件能力）：内联刷新路径（无 RimeProcessResult），
                    // key-processing 线程同步调用；ascii 场景不变换（调用点语义与 transformFor 一致）
                    val transformed = if (capturedInputText.isNotEmpty() && !capturedIsAscii) {
                        service.candidateTransform.transform(
                            capturedInputText, "", capturedCandidates.toList(), capturedIsAscii, firstPage = !capturedHasPrev
                        )
                    } else {
                        null
                    }
                    val displayCandidates: List<com.kingzcheung.xime.rime.RimeCandidate> =
                        transformed?.candidates ?: capturedCandidates.toList()
                    if (textToCommit != null) {
                        withEditor { service.commitText(textToCommit) }
                    }
                    publishUi {
                        val pendingEnglish = service.candidateState.value.pendingEnglishText
                        val (filteredTexts, filteredComments) = if (capturedIsAscii) {
                            val filtered = capturedCandidates.filterNot { candidate ->
                                candidate.text.any { it.code in 0x4E00..0x9FFF }
                            }
                            filtered.map { it.text } to filtered.map { it.comment }
                        } else {
                            displayCandidates.map { it.text } to displayCandidates.map { it.comment }
                        }
                        // 秘密输入框（密码/终端）禁英文联想：联想会泄漏输入前缀，
                        // 回删替换也会破坏受限宿主的输入。NO_SUGGESTIONS 只是宿主
                        // 不要内联补全，候选栏联想仍提供（与退格/applyComposition 路径同口径）。
                        val secret = service.isSecretEditor()
                        service.candidateState.value = service.candidateState.value.copy(
                            inputText = capturedInputText,
                            candidates = filteredTexts,
                            candidateComments = filteredComments,
                            isComposing = capturedInputText.isNotEmpty(),
                            associationCandidates = if (deferAssociationClear || secret || ((capturedIsAscii || !service.isChineseMode) && pendingEnglish.isEmpty())) emptyList() else service.candidateState.value.associationCandidates,
                            isShowingRecentClipboard = false,
                            hasNextPage = capturedHasNext,
                            hasPrevPage = capturedHasPrev,
                            candidateActions = transformed?.actions ?: emptyList()
                        )
                        if (capturedIsAscii != service.uiState.value.isAsciiMode) {
                            FileLogger.i(XimeInputMethodService.TAG, "keyRouter UI refresh: ascii ${service.uiState.value.isAsciiMode}->$capturedIsAscii")
                        }
                        service.uiState.value = service.uiState.value.copy(isAsciiMode = capturedIsAscii)
                        if (pendingEnglish.isNotEmpty() && !secret && service.supportsEnglishCandidateReplace()) {
                            requestEnglishCompletions(service.candidateState.value)
                        }
                        if (service.calculatorEngine.isActive()) {
                            updateCalculatorCandidates()
                        }
                    }
                }
            }
        }
    }

    /** 空格是上屏首选的中文键盘：先整理再上屏，见 ImeSessionController.refineForSpace。 */
    private fun spaceRefines(): Boolean {
        val state = service.uiState.value
        return !state.isAsciiMode && service.isChineseMode &&
            state.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE &&
            state.inputProfile.mode == com.kingzcheung.xime.settings.InputMode.KEYBOARD
    }

    /** Returns false when the key should continue through ordinary input handling. */
    private suspend fun processHardwareCandidateKey(event: KeyEvent, pageAtBoundary: Boolean = false,
        associationDigits: Boolean = false): Boolean {
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> HardwareCandidateKey.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> HardwareCandidateKey.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> HardwareCandidateKey.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> HardwareCandidateKey.DOWN
            KeyEvent.KEYCODE_ESCAPE -> HardwareCandidateKey.CANCEL
            KeyEvent.KEYCODE_SPACE -> HardwareCandidateKey.SPACE
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> HardwareCandidateKey.ENTER
            else -> if (hardwareCandidateDigitIndex(event.keyCode, event.isShiftPressed) != null)
                HardwareCandidateKey.DIGIT else return false
        }
        hardwareNavigation.startPress(key, repeat = event.repeatCount > 0)

        // 实体键盘也一样：打完最后一个字母马上按空格，先整理再上屏；看清了才按的、已经用方向键或 Tab 移开首选的不动。
        if (key == HardwareCandidateKey.SPACE && event.repeatCount == 0 && spaceRefines()) {
            val ready = withEditor {
                service.candidateState.value.takeIf { it.isComposing && it.pendingEnglishText.isEmpty() &&
                    !service.sessionController.wasSeen(it, event.eventTime) &&
                    (hardwareNavigation.selectedIndex(hardwareCandidateSnapshot(it, false, false)) ?: 0) == 0 }
            }
            val pick = ready?.let { service.sessionController.refineForSpace(it, 0, SpacePress(event.eventTime)) }
            // 看清了才按、首选却刚好在按下前被整理换掉：和屏幕上的空格一样，上屏看见的那个。
            if (pick != null && (pick.text != null || pick.index != 0)) {
                hardwareNavigation.retainPress(key)
                if (pick.text != null) commitPreparedText(pick.text, isT9Schema(service.uiState.value.currentSchemaId))
                else selectCandidateAsync(pick.index, snapshot = pick.state)
                withEditor { publishHardwareCandidateSelection() }
                return true
            }
        }
        // This read waits for the engine lock and never consumes commit text. In
        // particular, a rapid letter followed by an arrow cannot see an old empty UI.
        val composition = service.rimeEngine.readQueuedComposition()
        if (composition != null &&
            service.candidateState.value.engineRevision != composition.engineRevision) {
            val transformed = service.candidateTransform.transform(composition.input, composition.preedit,
                composition.candidates.toList(), composition.isAsciiMode, firstPage = !composition.hasPrevPage)
            val injections = if (isT9Schema(service.uiState.value.currentSchemaId)) {
                service.candidateTransform.transformForT9(com.kingzcheung.xime.rime.RimeProcessResult(
                    true, "", composition.input, composition.preedit, composition.candidates,
                    composition.isAsciiMode, composition.hasNextPage, composition.hasPrevPage,
                    engineRevision = composition.engineRevision,
                )).orEmpty()
            } else emptyList()
            withEditor {
                if (service.rimeEngine.isCandidateRevisionCurrent(composition.engineRevision)) {
                    service.sessionController.applyComposition(
                        transformed?.let { composition.copy(candidates = it.candidates.toTypedArray()) } ?: composition,
                        transformed?.actions ?: emptyList(), injections,
                    )
                }
            }
        }
        val snapshot = withEditor {
            val ui = service.uiState.value
            hardwareCandidateSnapshot(service.candidateState.value,
                ui.isAsciiMode || ui.inputProfile.typesLettersDirectly,
                service.predictionManager.hasPendingPrediction)
        }
        val engineHasInput = composition
            ?.takeIf { service.rimeEngine.isCandidateRevisionCurrent(it.engineRevision) }
            ?.let { it.input.isNotEmpty() || service.t9PartialSegments.isNotEmpty() }
        val digitIndex = hardwareCandidateDigitIndex(event.keyCode, event.isShiftPressed)
        val arrowMode = service.uiState.value.hardwareOptions.arrowKeys
        val isArrow = key in listOf(HardwareCandidateKey.LEFT, HardwareCandidateKey.RIGHT,
            HardwareCandidateKey.UP, HardwareCandidateKey.DOWN)
        val plainArrow = isArrow && !event.isShiftPressed && !event.isCtrlPressed &&
            !event.isAltPressed && !event.isMetaPressed
        val ctrlHorizontalArrow = (key == HardwareCandidateKey.LEFT || key == HardwareCandidateKey.RIGHT) &&
            event.isCtrlPressed && !event.isShiftPressed && !event.isAltPressed && !event.isMetaPressed
        val hasComposingCandidates = !snapshot.english && snapshot.state.pendingEnglishText.isEmpty() &&
            (engineHasInput == true || snapshot.state.isComposing) && snapshot.words.isNotEmpty()
        val editSpellingCaret = !pageAtBoundary && hasComposingCandidates &&
            !isT9Schema(service.uiState.value.currentSchemaId) && (
                (ctrlHorizontalArrow && arrowMode != com.kingzcheung.xime.settings.HardwareArrowKeys.EDITOR) ||
                (plainArrow && arrowMode == com.kingzcheung.xime.settings.HardwareArrowKeys.SPELLING &&
                    (key == HardwareCandidateKey.LEFT || key == HardwareCandidateKey.RIGHT))
            )
        if (editSpellingCaret) {
            // 逐个字母移动，到两端停住；Rime 自带的左右键按音节跳、到头还会绕回另一端。
            val result = service.rimeEngine.moveCompositionCaret(if (key == HardwareCandidateKey.LEFT) -1 else 1)
            if (result != null) {
                // 拼音条标出光标位置，与屏幕键盘编辑拼音时看到的一致；光标回到末尾时不标。
                val snap = service.rimeEngine.readPinyinEditSnapshot()
                val marked = markPreeditCaret(result.preeditText, snap.getOrNull(0).orEmpty(),
                    snap.getOrNull(1)?.toIntOrNull() ?: -1, snap.getOrNull(2)?.toIntOrNull() ?: 0)
                sendTransformedResult(if (marked != null) result.copy(preeditText = marked) else result)
            }
            hardwareNavigation.retainPress(key)
            return true
        }
        // 默认「换候选」：组词时左右键逐个切换候选（到边界自动翻页），上下键翻页；「改拼音」下上下键仍翻页，「移动光标」下先原样上屏再动正文光标。
        val composingArrow = hasComposingCandidates && plainArrow && when (arrowMode) {
            com.kingzcheung.xime.settings.HardwareArrowKeys.CANDIDATE -> true
            com.kingzcheung.xime.settings.HardwareArrowKeys.SPELLING ->
                key == HardwareCandidateKey.UP || key == HardwareCandidateKey.DOWN ||
                    isT9Schema(service.uiState.value.currentSchemaId)
            com.kingzcheung.xime.settings.HardwareArrowKeys.EDITOR -> false
        }
        val decision = if (pageAtBoundary || composingArrow) hardwareNavigation.decide(key, snapshot, engineHasInput,
            pageAtBoundary = true, digitIndex = digitIndex)
        // 空格上屏 Tab/方向键移到的高亮（只在组词时；联想不读高亮），见 physicalCandidateDecision 的说明。
        else physicalCandidateDecision(key, snapshot, engineHasInput, digitIndex,
            highlighted = if (key == HardwareCandidateKey.SPACE && !snapshot.presentation.association)
                hardwareNavigation.selectedIndex(snapshot) else null, associationDigits = associationDigits)
        if (com.kingzcheung.xime.BuildConfig.DEBUG) {
            Log.d("HardwareNavigation", "key=$key decision=$decision engineInput=$engineHasInput " +
                "words=${snapshot.words.size} compact=${service.uiState.value.isCompact} " +
                "revision=${snapshot.state.engineRevision}")
        }
        if (decision != HardwareCandidateDecision.Host) hardwareNavigation.retainPress(key)
        when (decision) {
            HardwareCandidateDecision.MoveCursor -> {
                if (commitHardwareLiteral("")) {
                    withEditor { service.schemaController.moveHardwareCursor(event) }
                }
            }
            HardwareCandidateDecision.LiteralSpace -> commitHardwareLiteral(" ")
            HardwareCandidateDecision.CommitTyped -> commitHardwareLiteral("")
            is HardwareCandidateDecision.Highlight -> withEditor { publishHardwareCandidateSelection() }
            is HardwareCandidateDecision.Page -> {
                if (snapshot.expanded) {
                    withEditor {
                        service.expandedPageScroll(decision.direction)
                        publishHardwareCandidateSelection()
                    }
                } else {
                    val enginePaged = pageHardwareCandidates(snapshot.state, decision.direction,
                        stride = if (decision.wholeWindow) snapshot.words.size else null)
                    withEditor {
                        if (enginePaged) service.updateUI()
                        if (decision.direction < 0 && key == HardwareCandidateKey.LEFT) {
                            val updated = hardwareCandidateSnapshot(
                                service.candidateState.value,
                                snapshot.english,
                                service.predictionManager.hasPendingPrediction,
                            )
                            hardwareNavigation.highlightTail(updated)
                        }
                        publishHardwareCandidateSelection()
                    }
                }
            }
            is HardwareCandidateDecision.Confirm -> {
                if (decision.association) {
                    withEditor {
                        val current = hardwareCandidateSnapshot(service.candidateState.value, snapshot.english,
                            service.predictionManager.hasPendingPrediction)
                        if (snapshot.sameSource(current)) {
                            selectAssociation(decision.index)
                        }
                    }
                } else if (snapshot.expandedGlobalIndices != null) {
                    selectCandidateGlobalAsync(snapshot.expandedGlobalIndices[decision.index], snapshot.state)
                    withEditor { publishHardwareCandidateSelection() }
                } else {
                    selectCandidateAsync(snapshot.windowStart + decision.index, snapshot = snapshot.state)
                    withEditor { publishHardwareCandidateSelection() }
                }
            }
            HardwareCandidateDecision.Cancel -> {
                // Japanese conversion is separate from Rime composition. Cancel it
                // before clearing input; already committed English text is untouched.
                service.japaneseInputController.handleKey("clear_composition")
                clearInputStateForKeys()
                withEditor {
                    publishHardwareCandidateSelection()
                    service.maybeCollapseCandidatePage()
                }
            }
            // A touch candidate-arrow with no candidates has nothing to navigate.
            HardwareCandidateDecision.Host -> Unit
            HardwareCandidateDecision.Consume -> Unit
            HardwareCandidateDecision.DefaultInput -> {
                if (!snapshot.state.isComposing && snapshot.state.inputText.isEmpty()) {
                    withEditor {
                        service.predictionManager.invalidatePendingPredictions()
                        service.candidateState.value = service.candidateState.value.copy(associationCandidates = emptyList())
                        hardwareNavigation.clear()
                        publishHardwareCandidateSelection()
                    }
                }
                return false
            }
        }
        return true
    }

    /** Caps Lock while composing commits the letters as typed; the system still toggles the lock. */
    internal fun commitCompositionAsTyped() {
        postRimeJob {
            if (hasPendingCandidateCommit) return@postRimeJob
            if (service.rimeEngine.readQueuedInput()?.isNotEmpty() == true ||
                service.t9PartialSegments.isNotEmpty()) commitHardwareLiteral("")
        }
    }

    /**
     * On the compact toolbar, page through its windows before turning the engine page.
     * Returns true only when the native Rime engine turned a page (requiring a UI refresh from engine).
     */
    private fun pageHardwareCandidates(shown: CandidateState, direction: Int, stride: Int? = null): Boolean {
        if (service.uiState.value.isCompact &&
            hardwareNavigation.moveWindow(
                shown,
                direction,
                stride,
                stepOverride = service.hardwareCandidateWindowStep(shown),
                fixedStride = service.isHardwareBottomDocked(),
            )) {
            return false
        }
        val paged = if (direction < 0) service.rimeEngine.hasPrevPage() && service.rimeEngine.pageUp()
            else service.rimeEngine.hasNextPage() && service.rimeEngine.pageDown()
        if (paged) hardwareNavigation.enginePaged(shown, direction)
        return paged
    }

    /** 韩语两벌식编辑器会话；只在主线程（[withEditor]）里改，别处只看它在不在拼（省掉每次退格切到主线程）。 */
    private val hangul = HangulEditorSession()
    /** 日语 26 键假名直出缓冲（不走 Rime 汉字转换）；随输入会话自动重置。 */
    private val directJapaneseRomaji = com.kingzcheung.xime.rime.JapaneseDirectKana.DirectRomajiSession()
    private var directJapaneseRomajiSession = Long.MIN_VALUE

    private suspend fun flushDirectJapaneseRomaji() {
        if (!directJapaneseRomaji.hasPending) return
        val flushed = directJapaneseRomaji.flushAll()
        withEditor {
            if (flushed.isNotEmpty()) service.commitText(flushed)
            else service.currentInputConnection?.finishComposingText()
        }
    }

    private suspend fun routeDirectJapaneseRomaji(state: InputUIState, key: String, isShifted: Boolean): Boolean {
        if (directJapaneseRomajiSession != state.inputSessionId) {
            directJapaneseRomaji.reset()
            directJapaneseRomajiSession = state.inputSessionId
        }
        val active = JapaneseTyping.usesKanaCase(state.currentSchemaId, state.isAsciiMode) &&
            SettingsPreferences.isJapaneseDirectKanaEnabled(service)
        if (!active) {
            if (directJapaneseRomaji.hasPending) flushDirectJapaneseRomaji()
            return false
        }
        val ch = key.singleOrNull()
        val isRomajiChar = ch != null && (ch in 'a'..'z' || ch in 'A'..'Z' || ch == '-')
        if (!isRomajiChar) {
            if (key == "clear_composition" || key == "clear_all") {
                if (directJapaneseRomaji.hasPending) {
                    directJapaneseRomaji.reset()
                    withEditor { service.currentInputConnection?.setComposingText("", 1) }
                }
            } else if (directJapaneseRomaji.hasPending && key != "delete") {
                flushDirectJapaneseRomaji()
            }
            return false
        }
        val katakana = isShifted || SettingsPreferences.isJapaneseDirectKanaKatakana(service)
        val step = directJapaneseRomaji.feed(ch!!, katakana, com.kingzcheung.xime.rime.japaneseLIsLongVowel)
        withEditor {
            val ic = service.currentInputConnection
            if (step.committed.isNotEmpty()) {
                service.commitText(step.committed)
            }
            if (service.hostSwallowsText()) {
                // 远程桌面、终端：没拼完的字母写进组合区就直接发走了，拼成假名再写。
            } else if (step.pending.isNotEmpty()) {
                ic?.setComposingText(step.pending, 1)
            } else {
                ic?.finishComposingText()
            }
        }
        return true
    }

    private suspend fun deleteDirectJapaneseRomaji(): Boolean {
        if (!directJapaneseRomaji.hasPending) return false
        if (!directJapaneseRomaji.backspace()) return false
        val remaining = directJapaneseRomaji.pending
        withEditor {
            val ic = service.currentInputConnection.takeUnless { service.hostSwallowsText() }
            if (remaining.isNotEmpty()) ic?.setComposingText(remaining, 1)
            else ic?.setComposingText("", 1)
        }
        return true
    }
    /** 当前韩语音节是否位于宿主 InputConnection 组合区。 */
    internal val isHangulComposingSpanActive: Boolean get() = hangul.inComposingSpan
    /** 越南语 Telex 正在打的词按下的原样字母，见 [VietnameseTelex]。 */
    private val vietnameseTelex = VietnameseTelex()

    /** 主线程结束韩语音节组合；切换输入框、提交符号/粘贴、点击候选补全、光标离开时调用。 */
    internal fun finishHangulComposition(finishSpan: Boolean = true) {
        if (!hangul.isActive) return
        val ic = if (service.uiState.value.inputTarget.isInternal) null else service.currentInputConnection
        hangul.finish(ic, finishSpan = finishSpan)
    }

    internal fun onHangulSameFieldRestarted() {
        hangul.onSameFieldRestarted()
    }

    internal fun onHangulSelectionChanged(selStart: Int, selEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        if (!hangul.inComposingSpan) return
        val ic = if (service.uiState.value.inputTarget.isInternal) null else service.currentInputConnection
        hangul.onSelectionChanged(ic, selStart, selEnd, candidatesStart, candidatesEnd)
    }

    /**
     * 韩语：普通宿主输入框用标准 Android `setComposingText` 组合当前音节（#1062），不依赖每键同步回读；
     * 内部 EditText、终端或拒绝组合区的输入框回退光标前替换/直接上屏。
     * 不是韩文字母的键先定格当前音节、走原来的路，返回 false。
     */
    private suspend fun routeHangulKey(key: String, isShifted: Boolean): Boolean {
        val typed = key.singleOrNull()?.let { if (isShifted) HangulComposer.SHIFTED[it] ?: it else it }
        if (typed == null || !HangulComposer.isJamo(typed)) {
            if (hangul.isActive) withEditor { finishHangulComposition(finishSpan = true) }
            return false
        }
        val next = withEditor<CandidateState?> {
            service.predictionManager.invalidatePendingPredictions()
            val current = service.candidateState.value
            val previous = hangul.composing
            val useSpan = !service.uiState.value.inputTarget.isInternal && !service.hostSwallowsText()
            val step = hangul.input(
                jamo = typed,
                ic = if (useSpan) service.currentInputConnection else null,
                useComposingSpan = useSpan,
                replaceBeforeCursor = service::replaceBeforeCursor,
                commitFallback = { text ->
                    service.commitTextAndPredict(text, isPaste = false, allowPrediction = false).accepted
                },
            )
            if (step == null) {
                service.candidateState.value = current.copy(associationCandidates = emptyList(), pendingEnglishText = "")
                return@withEditor null
            }
            // 正在打的词（12-14 起韩语也有补全、纠错、学选词、表情，和别的直接上屏语言同一条路）：光标前这个词的音节。
            val word = if (step.continued) {
                val before = current.pendingEnglishText
                (if (before.endsWith(previous)) before.dropLast(previous.length) else "") + step.done + step.composing
            } else {
                step.composing
            }
            hangulWordState(current, word).also { service.candidateState.value = it }
        }
        if (next != null) requestEnglishCompletions(next)
        return true
    }

    /**
     * 韩语正在打的词 [word] 放进候选栏状态，补全照别的直接上屏语言走（[requestEnglishCompletions]；词表按键比，
     * 见 WordLexicon 的 hangulKeys）。新补全回来前留着按键还对得上的旧补全，不清空重填。
     */
    private fun hangulWordState(current: CandidateState, word: String): CandidateState {
        val keys = com.kingzcheung.xime.association.WordLexicon.fold(word)
        val supported = service.supportsEnglishCandidateReplace()
        englishCompletionSequence.incrementAndGet()
        if (!word.startsWith(current.pendingEnglishText) || current.pendingEnglishText.isEmpty()) englishCompletionCache.clear()
        return current.copy(
            inputText = "", preeditText = "", isComposing = false,
            candidates = emptyList(), candidateComments = emptyList(), candidateActions = emptyList(),
            pendingEnglishText = word, glidedWord = "",
            associationCandidates = if (supported && current.pendingEnglishText.isNotEmpty() &&
                !EmailSuffixes.isSuggestionList(current.associationCandidates))
                current.associationCandidates.filter { com.kingzcheung.xime.association.WordLexicon.fold(it).startsWith(keys) }
            else emptyList(),
            englishReplaceSupported = supported,
            englishCompletionOff = !SettingsPreferences.isDirectWordCompletionEnabled(service),
            englishCapitalIFirst = false, englishFirstCompletionPending = false,
            hasNextPage = false, hasPrevPage = false, isShowingRecentClipboard = false,
        )
    }

    /** 韩语退格：正在拼音节时去掉最后一个字母（각 → 가）；没在拼或光标已离开时交给普通退格。补全跟着这个词变。 */
    private suspend fun deleteHangulLetter(): Boolean {
        if (!hangul.isActive) return false
        val next = withEditor<Pair<Boolean, CandidateState?>> {
            val useSpan = !service.uiState.value.inputTarget.isInternal && !service.hostSwallowsText()
            val result = hangul.backspace(
                ic = if (useSpan) service.currentInputConnection else null,
                useComposingSpan = useSpan,
                replaceBeforeCursor = service::replaceBeforeCursor,
            ) ?: return@withEditor false to null
            val (previous, remaining) = result
            val current = service.candidateState.value
            val before = current.pendingEnglishText
            val word = (if (before.endsWith(previous)) before.dropLast(previous.length) else "") + remaining
            if (word.isEmpty()) {
                englishCompletionSequence.incrementAndGet()
                service.candidateState.value = current.copy(associationCandidates = emptyList(), pendingEnglishText = "")
                return@withEditor true to null
            }
            true to hangulWordState(current, word).also { service.candidateState.value = it }
        }
        next.second?.let { requestEnglishCompletions(it) }
        return next.first
    }

    /**
     * 注音（大千）：键帽上的注音符号换成方案里的大千键码交给 Rime（[ZhuyinKeys]），空格跟在音节后面是第一声。
     * 声调只跟在音节后面：没打字时照原样上屏这个符号，刚打过声调再按声调不收（Rime 会把它当成上屏键）。
     * 大千里数字和 , . - / ; 也是注音键，屏幕上别处送来的这些符号照符号上屏，不当拼写；实体键盘照大千键位打。
     * 处理了返回 true；音节后已有声调的空格、回车、删除和数字键盘等走原来的路。
     */
    private suspend fun routeZhuyinKey(key: String, hardwareEvent: KeyEvent?): Boolean {
        val input = service.rimeEngine.readQueuedInput().orEmpty()
        val code = when {
            key == "space" -> if (ZhuyinKeys.takesTone(input)) ' ' else return false
            hardwareEvent == null && key.length == 1 && key[0].code in 0x21..0x7E -> {
                if (service.keyboardViewModel.keyboardState.value is KeyboardLayoutState.Number) return false
                commitHardwareLiteral(service.textCommit.keyboardLiteral(key))
                return true
            }
            else -> ZhuyinKeys.code(key) ?: return false
        }
        if (ZhuyinKeys.isTone(code) && !ZhuyinKeys.takesTone(input)) {
            if (input.isEmpty()) withEditor { service.commitText(key) }
            return true
        }
        val result = service.rimeEngine.processQueuedKeyAndGetResult(code.code, 0)
        if (result.processed) {
            if (result.committedText.isNotEmpty()) withEditor { service.commitText(result.committedText) }
            sendTransformedResult(result)
        } else if (input.isEmpty()) {
            withEditor { service.commitText(key) }
        }
        return true
    }

    /**
     * 实体键盘打注音（大千）：数字行和 , . / ; - 本身就是大千键码，空格跟在音节后面是第一声，直接交给 Rime
     * （用户 11-18：jp4wu 打不出「問題」，4 被当成选第 4 个候选）。声调只跟在音节后面：没在打字、刚打过声调时按声调键，
     * 或 Rime 不收这个键，返回 false 照原来的路走（选候选、上屏数字、标点、空格选首选）。
     */
    private suspend fun routeZhuyinHardwareKey(key: String): Boolean {
        val code = if (key == "space") ' ' else key.takeIf(ZhuyinKeys::isHardwareSymbolCode)?.single() ?: return false
        val input = service.rimeEngine.readQueuedInput().orEmpty()
        if (ZhuyinKeys.isTone(code) && !ZhuyinKeys.takesTone(input)) return false
        val result = service.rimeEngine.processQueuedKeyAndGetResult(code.code, 0)
        if (!result.processed) return false
        if (result.committedText.isNotEmpty()) withEditor { service.commitText(result.committedText) }
        sendTransformedResult(result)
        return true
    }

    /** 注音实体键盘的 Shift 标点交给 Rime 的标点表（见 [isZhuyinHardwarePunctuation]）；Rime 不收时返回 false 照原来的路走。 */
    private suspend fun routeZhuyinPunctuation(key: String): Boolean {
        val result = service.rimeEngine.processQueuedKeyAndGetResult(key[0].code, 0)
        if (!result.processed) return false
        if (result.committedText.isNotEmpty()) withEditor { service.commitText(result.committedText) }
        sendTransformedResult(result)
        return true
    }

    /** Finish unfinished raw input without choosing a word; clear only after acceptance. */
    private suspend fun commitHardwareLiteral(suffix: String): Boolean {
        val state = service.candidateState.value
        val composition = service.rimeEngine.readQueuedComposition()
        val hasComposition = composition?.input?.isNotEmpty() == true || state.isComposing ||
            state.inputText.isNotEmpty() || service.t9PartialSegments.isNotEmpty()
        if (hasComposition && composition == null) return false
        val t9 = isT9Schema(service.uiState.value.currentSchemaId)
        // Read the current engine result, not a previous UI frame: rapid typing
        // followed by a shifted symbol must not drop the last letters.
        val preedit = if (t9) com.kingzcheung.xime.rime.buildT9DisplayState(
            service.t9PartialSegments.map { it.text }, composition?.preedit.orEmpty(),
            composition?.input.orEmpty(), emptyList(), emptyList()).displayText
        else composition?.preedit.orEmpty()
        val raw = if (hasComposition) rawCompositionCommitText(composition?.input.orEmpty(), preedit, t9,
            usesMergedLetterKeys(service.uiState.value.inputProfile.layout)) else ""
        val text = raw + suffix
        if (text.isNotEmpty() && !withEditor { service.commitTextAndPredict(text, false, allowPrediction = false).accepted }) return false
        if (text.isNotEmpty()) withEditor {
            if (!service.uiState.value.inputTarget.isInternal)
                service.finishComposingInputBoxKeepingText()
        }
        service.japaneseInputController.handleKey("clear_composition")
        clearInputStateForKeys()
        withEditor {
            hardwareNavigation.clear()
            publishHardwareCandidateSelection()
            service.maybeCollapseCandidatePage()
        }
        return true
    }

    /** Main-thread commit shared by touch and physical keys; rejection retains the selection. */
    internal fun selectAssociation(index: Int): Boolean {
        selectedEnglishCompletion.clear()
        if (usesDirectFieldInput) service.candidateState.value.let { direct ->
            return when {
                direct.isFieldPhraseList -> selectFieldPhrase(direct, index)
                direct.isDigitPhraseList -> selectDirectFieldDigitPhrase(direct, index)
                else -> selectDirectFieldEmailSuffix(index)
            }
        }
        val state = service.candidateState.value
        if (index > 0 && state.pendingEnglishText.isNotEmpty() && englishCompletionPending == state.pendingEnglishText) return false
        if (state.isDigitPhraseList) return selectDigitPhrase(state, index)
        if (EmailSuffixes.isSuggestionList(state.associationCandidates))
            associationWordAt(state, index)?.takeIf { it in EmailSuffixes.DOMAINS }?.let { return selectEmailSuffix(it) }
        service.predictionManager.invalidatePendingPredictions()
        englishAutoSpace.disarm()
        // 韩语音节正处于组合区时先定格，避免随后补全 commitText 把当前音节覆盖掉。
        if (hangul.isActive) finishHangulComposition(finishSpan = true)
        // 邮箱后缀：上屏后不补空格，也不接着联想。
        val emailSuffix = EmailSuffixes.isSuggestionList(state.associationCandidates)
        // 英文下一词（#101）：和补全词一样跟「选词后自动加空格」。
        val nextWordPick = englishNextWordList != null && englishNextWordList == state.associationCandidates
        englishNextWordList = null
        // 英文选词后自动加空格（默认关）：只跟在英文补全词后面，中文联想、邮箱后缀不加。
        val autoSpace = (state.pendingEnglishText.isNotEmpty() || nextWordPick) && !emailSuffix &&
            service.uiState.value.let { (it.isAsciiMode || it.inputProfile.typesLettersDirectly ||
                typesEnglishWords(it.inputProfile, it.isAsciiMode)) && !it.inputTarget.isInternal } &&
            SettingsPreferences.getPrefsPublic(service).getBoolean(EnglishAutoSpace.PREF_KEY, false)
        val picked = associationWordAt(state, index)
        val prefix = state.pendingEnglishText
        val spellingSuggestions = !autoSpace && !nextWordPick && picked != null && prefix.isNotEmpty() &&
            !picked.startsWith(prefix, ignoreCase = true) &&
            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.englishTypoCorrectionOn(SettingsPreferences.getPrefsPublic(service))
        val caret = if (!autoSpace && !nextWordPick && picked != null &&
            selectedEnglishCompletion.accepts(prefix, picked, spellingSuggestions) && canSuggestEnglishNextWord(afterPick = true))
            SelectedEnglishCompletion.caret(service.currentInputConnection) else null
        val accepted = commitAssociationSelection(state, index,
            commit = { text ->
                service.commitTextAndPredict(if (nextWordPick && autoSpace) "$text " else text, isPaste = false,
                    allowPrediction = !state.isDeletionRecovery && !emailSuffix && !SettingsPreferences.isSingleAssociationMode(service),
                    chained = true).accepted
            },
            replace = { prefix, completion ->
                if (service.uiState.value.inputTarget.isInternal) service.replaceBeforeCursor(prefix, completion)
                else service.currentInputConnection?.commitEnglishCompletion(prefix, completion) == true
            },
            suffix = if (autoSpace) " " else "")
        if (!accepted) return false
        if (!state.isDeletionRecovery) associationWordAt(state, index)?.let(com.kingzcheung.xime.stats.TypingStats::onAssociationPicked)
        // 直接上屏的语言记住从候选里选的词（不是打的原样字母，也不学拆开的两个词），下次排前面（DirectWordLearning）。
        // 无痕模式、密码框不学。
        if (!state.isDeletionRecovery && !emailSuffix && picked != null &&
            ' ' !in picked && picked.any { it.isLetter() } && !com.kingzcheung.xime.settings.IncognitoState.active && !service.isSecretEditor()) {
            val ui = service.uiState.value
            val isEnglishDirect = ui.isAsciiMode || ui.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.ENGLISH
            if (!picked.equals(prefix, ignoreCase = true)) {
                (if (ui.isAsciiMode) com.kingzcheung.xime.association.AssociationService.ENGLISH_LEARNING
                else ui.inputProfile.language.takeIf { it.typesLettersDirectly }?.id)
                    ?.let { language -> com.kingzcheung.xime.association.DirectWordLearning.record(service, language, picked) }
            }
            // 英文直出：点选第 0 项原词确认非词库词（CyIME、Cyletix）或再次点选混合大小写/带数字词时，记入/刷新 cyime_en_memory.txt。
            val isContact = com.kingzcheung.xime.contacts.ContactSuggestions.isActive &&
                com.kingzcheung.xime.contacts.ContactSuggestions.isContactWord(picked)
            if (isEnglishDirect && !isContact) {
                val explicitRaw = index == 0 && state.showsTypedEnglishWord &&
                    (com.kingzcheung.xime.settings.EnglishWordMemory.isShaped(picked) ||
                        com.kingzcheung.xime.settings.EnglishWordMemory.isLearnable(picked) &&
                        !com.kingzcheung.xime.association.AssociationService.isKnownEnglishWord(picked))
                if (explicitRaw || com.kingzcheung.xime.settings.EnglishWordMemory.isShaped(picked)) {
                    com.kingzcheung.xime.settings.EnglishWordMemory.remember(
                        com.kingzcheung.xime.settings.SchemaManager.getRimeDir(service), picked)
                }
            }
        }
        if (autoSpace) associationWordAt(state, index)?.let(englishAutoSpace::arm)
        if (caret != null && picked != null) selectedEnglishCompletion.arm(prefix, picked,
            service.uiState.value.inputSessionId, caret, EnglishPhrases.isEnabled(service), spellingSuggestions)
        // 英文下一词没自动加空格：选的词当作刚打的词，接着打字母是在改它，按空格再出下一批。
        // 英文单词方案不用 pendingEnglishText（字母进组字区），选的词就是上屏了，按空格再出下一批。
        val wordsScheme = service.uiState.value.let { typesEnglishWords(it.inputProfile, it.isAsciiMode) }
        val pending = if (nextWordPick && !autoSpace && !wordsScheme && picked != null && EnglishNextWords.key(picked) != null) picked else ""
        service.candidateState.value = service.candidateState.value.copy(
            pendingEnglishText = pending, associationCandidates = emptyList(), deletionRecovery = emptyList())
        // 选了同音字：刚才让开的建议条放回来（#929）。
        if (state.isDeletionRecovery) service.restoreParkedClipboardStrip()
        hardwareNavigation.clear()
        publishHardwareCandidateSelection()
        // 自动加了空格：光标前已是「词 + 空格」，直接出下一批（补全词也一样）。
        if (autoSpace && picked != null && EnglishNextWords.key(picked) != null) requestEnglishNextWords(picked)
        return true
    }

    /** Backspace in the tool panel / clipboard search field: the selection, or the character before the caret. */
    private fun deleteInToolPanelField() {
        ToolPanelEditTextHolder.editText?.let { et ->
            val text = et.text ?: return@let
            val range = internalBackspaceRange(text, et.selectionStart, et.selectionEnd) ?: return@let
            text.delete(range.first, range.last + 1)
            try { et.setSelection(range.first) } catch (_: Exception) {}
        }
    }

    private val deletionRecovery = DeletionRecovery()

    internal fun dismissDeletionRecovery(expected: List<String> = service.candidateState.value.deletionRecovery) {
        val current = service.candidateState.value
        val next = current.withoutDeletionRecovery(expected)
        if (next === current) return
        service.candidateState.value = next
        if (current.isDeletionRecovery) service.maybeCollapseCandidatePage()
        // 同音字收起了：刚才让开的建议条放回来（#929）。
        service.restoreParkedClipboardStrip()
    }

    /** 框里彻底没内容（没选区、光标前一个字符也没有）。主线程调用；读不到时按「有内容」处理，不误收建议条。 */
    private fun editorIsEmpty(): Boolean {
        val ic = service.currentInputConnection ?: return false
        return runCatching {
            ic.getSelectedText(0).isNullOrEmpty() && ic.getTextBeforeCursor(1, 0).isNullOrEmpty()
        }.getOrDefault(false)
    }

    /** 框里已经空了、这一下退格按设置收起候选栏上的建议条。主线程调用。 */
    private fun dismissClipboardStrip() {
        // 验证码那种会自动复制的：这一下算用过了，换个输入框也不要再冒出来。
        if (service.candidateState.value.smsVerificationCode != null) service.clipboardManager.dismissVerificationCode()
        service.candidateState.value = service.candidateState.value.copy(
            candidates = emptyList(),
            candidateComments = emptyList(),
            clipboardImage = null,
            clipboardExtractedCount = 0,
            smsVerificationCode = null,
            isShowingRecentClipboard = false,
        )
        service.maybeCollapseCandidatePage()
    }

    /**
     * 「删字后给同音字」（默认关）：这一下退格要删掉的字和删后光标前的文字（主线程调用）。开关关着、英文、密码框、
     * 实体键盘紧凑模式、有选区（退格删的是选区）时不读输入框，返回 null。
     */
    private fun characterAboutToBeDeleted(): Pair<String, String>? {
        val state = service.uiState.value
        // QQ 聊天框、浏览器搜索框带 NO_SUGGESTIONS：只拦密码框与终端（isSecretEditor），与英文补全及联想口径一致。
        if (state.isAsciiMode || !service.isChineseMode || state.isVoiceMode || state.isCompact ||
            state.inputTarget.isInternal || service.isSecretEditor() ||
            service.traditionalChineseOutput()) return null
        val ic = service.currentInputConnection ?: return null
        if (runCatching { !ic.getSelectedText(0).isNullOrEmpty() }.getOrDefault(true)) return null
        // 多读两格：删掉的是代理对时，删后剩下的仍有联想上下文那么长（25）。
        val before = runCatching { ic.getTextBeforeCursor(27, 0)?.toString() }.getOrNull()
        if (before.isNullOrEmpty()) return null
        val remaining = before.dropLastCharacter()
        return before.substring(remaining.length) to remaining
    }

    /**
     * 「删掉刚上屏的词不学习」（默认关）和「自动记下打错的句子」（默认关）：这一下退格（或上滑清空）
     * 把 Rime 刚上屏的那段整个删掉时，返回那段。两个开关都关着、没有在跟踪时不读输入框。主线程调用。
     */
    private fun rejectedCommitBefore(clearing: Boolean): String? {
        val tracker = service.rimeEngine.rejectedCommit
        val needed = tracker.neededLength()
        if (needed == 0) return null
        val ic = service.currentInputConnection
        val wanted = SettingsPreferences.isUnlearnRejectedCommit(service) || com.kingzcheung.xime.report.TypoReports.tracking()
        if (!wanted || service.uiState.value.inputTarget.isInternal || ic == null) {
            tracker.clear()
            return null
        }
        val before = runCatching { ic.getTextBeforeCursor(needed, 0) }.getOrNull()
        if (clearing) return tracker.beforeClear(before)
        val selected = runCatching { !ic.getSelectedText(0).isNullOrEmpty() }.getOrDefault(true)
        return tracker.beforeBackspace(before, selected)
    }

    /** 刚上屏的一段被整段删掉：记进「打错的句子」；开着「删掉刚打的词不学习」时在引擎线程上减去这一次学习。 */
    private fun unlearnRejectedCommit(word: String) {
        com.kingzcheung.xime.report.TypoReports.onWholeDeleted(word)
        if (!SettingsPreferences.isUnlearnRejectedCommit(service)) return
        // 繁体输出时词库里记的是简体（#698），减学习按简体对；输入框里比对仍用显示的 word。
        val taken = service.rimeEngine.unlearn("${service.rimeEngine.learnedText(word)}\t1" +
            service.rimeEngine.rejectedCommit.takePairUndo(word))
        Log.d(XimeInputMethodService.TAG, "rejected commit unlearned: $taken")
    }

    internal fun consumeAuxDelete(): Boolean =
        auxCode.consumeDelete { result -> if (result != null) sendTransformedResult(result) }

    /** Each tap keeps its FIFO position; a hold allows only one outstanding repeat. */
    internal fun handleDeleteKey() {
        forgetUndo.dismiss()
        // Keep this physical action at its original position, including D-D-A and D-A-D.
        val hold = com.kingzcheung.xime.keyboard.RepeatInput.current.get()
        if (hold != null && !hold.acquire()) return
        val queuedAt = if (KeyLatencyProbe.enabled) android.os.SystemClock.uptimeMillis() else 0L
        postRimeJob("delete") {
            val startedAt = if (queuedAt != 0L) android.os.SystemClock.uptimeMillis() else 0L
            try { if (!hasPendingCandidateCommit && hold?.isActive != false) processDeleteKey(hold) }
            finally {
                hold?.completed()
                // 退格排队等了多久（前面有补算、解码时会变长）、自己算了多久；只在打开延迟探针时记。
                if (queuedAt != 0L) android.util.Log.d(KeyLatencyProbe.TAG, "delete queue=${startedAt - queuedAt} " +
                    "run=${android.os.SystemClock.uptimeMillis() - startedAt} repeat=${hold != null}")
            }
        }
    }

    /** 单次退格处理（service.keyProcessingDispatcher 上执行）。 */
    internal suspend fun processDeleteKey(hold: com.kingzcheung.xime.keyboard.RepeatInput?) {
        val owner = service.uiState.value.inputSessionId
        // 退格照常删掉自动补的空格；之后再打标点、空格不再按自动空格处理。
        englishAutoSpace.disarm()
        // 快捷发送表单显示：退格按焦点路由到表单内 EditText（与单击退格同一路径），不进入 Rime
        if (service.uiState.value.showQuickSendForm) {
            withEditor {
                if (owner != service.uiState.value.inputSessionId) return@withEditor
                service.deleteInQuickSendForm()
            }
            return
        }
        // 号码框里打着短语编码字母（字母没进框）：退格删掉最后一个字母，不删框里的字。
        if (fieldPhraseCode.isNotEmpty() && withEditor { owner == service.uiState.value.inputSessionId && deleteFieldPhraseCode() }) return
        // 工具面板/剪贴板搜索框：九键的退格不经 routeKeyPress，没有拼音时由九键控制器直接转到这里。
        // 删框里的字，不能落到后面应用的输入框（用户 10-30：剪贴板搜索只能输入，不能删除）。
        if (service.uiState.value.toolPanelInputFocused) {
            withEditor {
                if (owner != service.uiState.value.inputSessionId) return@withEditor
                deleteInToolPanelField()
            }
            return
        }
        if (usesDirectFieldInput) {
            withEditor {
                service.predictionManager.invalidatePendingPredictions()
                service.candidateState.value = CandidateState()
                service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            return
        }
        if (deleteDirectJapaneseRomaji()) {
            hold?.allowsDeletion(imeContent = true)
            return
        }
        if (service.japaneseInputController.deleteKana()) {
            hold?.allowsDeletion(imeContent = true)
            return
        }
        if (deleteHangulLetter()) {
            hold?.allowsDeletion(imeContent = true)
            return
        }
        // 数字后的 . , : 刚被自动改成全角（。，、：）：紧接着这一下退格改回半角（[DigitSeparatorGuess]，11-25）。长按连删不算。
        if (hold == null && service.t9PartialSegments.isEmpty() && service.candidateState.value.let { !it.isComposing && it.inputText.isEmpty() } &&
            withEditor { service.currentInputConnection?.let { service.digitSeparatorGuess.undoOnDelete(it, android.os.SystemClock.uptimeMillis()) } == true }) return
        // 退格改变输入上下文：使在途的联想预测结果失效，防止过期结果迟到回填
        // associationCandidates，导致长按退格删除时候选栏在"联想词↔空"之间闪动。
        // 先作废再读候选：联想恰好在两步之间送达时，要么算“在等”，要么已经看得到，不会落成删正文。
        val predictionWasPending = service.predictionManager.invalidatePendingPredictions()
        val candState = service.candidateState.value
        // 「退格不删建议条」打开时条不算挡退格的候选（#929）；关着（默认）时和以前一样，退格先收起条。
        val keepBar = com.kingzcheung.xime.clipboard.clipboardBarKeepsOnDelete(service)
        val strip = if (keepBar) clipboardStripOnly(candState) else CandidateState()
        val engineComposing = service.rimeEngine.compositionActiveForDeletion()
        // A04: 快速连按退格时，上一拍 DEL #1 已在 worker 清空引擎组合但主线程 uiEventChannel 尚未消费；
        // 识别该已清空 revision，避免 DEL #2 被过期的 uiComposing 误判成 COMPOSITION 而静默吞掉。
        val uiComposing = (candState.isComposing || candState.inputText.isNotEmpty() || candState.preeditText.isNotEmpty()) &&
            !(engineComposing == false && candState.engineRevision != 0L && candState.engineRevision == compositionClearedByWorkerRev)
        val target = deletionTarget(
            engineComposing = engineComposing,
            uiComposing = uiComposing,
            partialSegments = service.t9PartialSegments.isNotEmpty(),
            pendingEnglish = candState.pendingEnglishText.isNotEmpty(),
            // 删字后放回的那一组、打数字给的短语不挡退格：接着删照常删字（见 DeletionRecovery、DigitPhrases）。
            candidatesVisible = (candState.associationCandidates.isNotEmpty() && !candState.isDeletionRecovery &&
                !candState.isDigitPhraseList) ||
                (candState.isShowingRecentClipboard && !keepBar),
            predictionPending = predictionWasPending,
        ).skippingAssociation(SettingsPreferences.isDeleteSkipsAssociation(service),
            candState.isShowingRecentClipboard && !keepBar)
        if (target == DeletionTarget.WAIT) return
        if (hold?.allowsDeletion(target.consumesImeContent) == false) return
        if (target == DeletionTarget.COMPOSITION && consumeAuxDelete()) {
            hold?.allowsDeletion(imeContent = true)
            return
        }
        if (target == DeletionTarget.COMPOSITION && chineseGlideDeleteEnabled()) {
            val current = chineseGlideState()
            val lastGlide = chineseGlideDeletes.last(current)
            if (current != null && lastGlide != null && service.rimeEngine.isCandidateRevisionCurrent(current.revision) &&
                service.rimeEngine.applyPinyinEdit(current.input, lastGlide.remainingInput, lastGlide.removeStart,
                    current.confirmed, current.confirmedText, expectedSchema = current.schema)) {
                chineseGlideDeletes.removed(chineseGlideState())
                service.rimeEngine.readQueuedResult()?.let { sendTransformedResult(it) }
                return
            }
        }
        // 计算器模式：追踪退格
        val calculatorWasActive = service.calculatorEngine.isActive()
        service.calculatorEngine.handleDelete()
        // Only replace candidates owned by the calculator. Clearing ordinary pinyin
        // candidates here momentarily empties the list and collapses its expanded page.
        if (calculatorWasActive) updateCalculatorCandidates()

        // 数字/符号键盘：直接发送系统退格，不经过 Rime
        // 防止 T9 残留状态被 Rime 退格修改导致 UI 不一致
        val layoutState = service.keyboardViewModel.keyboardState.value
        if ((layoutState is KeyboardLayoutState.Number || layoutState is KeyboardLayoutState.Symbol) &&
            target == DeletionTarget.DOCUMENT) {
            withEditor {
                if (owner != service.uiState.value.inputSessionId) return@withEditor
                dismissDeletionRecovery()
                val digitsBefore = if (candState.isDigitPhraseList) digitPhraseContext() else null
                // 正在改的那串数字不按打的记（接着打时从输入框里重新读整串）；早就打完的那串这时记下。
                finishNumberRunBeforeDelete()
                service.sendDeleteKey()
                // 打数字给的短语：按删后剩下的数字重新给。
                if (digitsBefore != null) refreshDigitPhrasesAfterDelete(digitsBefore.dropLastCharacter())
                else if (candState.isDigitPhraseList) service.candidateState.value = service.candidateState.value.copy(
                    associationCandidates = emptyList(), digitPhrases = emptyList(), digitPhraseText = "")
            }
        } else when {
            // 1. 英文待处理文本：逐个删除字符，重新加载联想
            target == DeletionTarget.ENGLISH -> {
                val newPending = candState.pendingEnglishText.dropLast(1)
                if (newPending.isNotEmpty()) {
                    val next = withEditor {
                        if (owner != service.uiState.value.inputSessionId) return@withEditor null
                        service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                        val updated = service.candidateState.value.copy(
                            pendingEnglishText = newPending,
                            candidates = emptyList(),
                            candidateComments = emptyList(),
                            associationCandidates = if (!service.isSecretEditor() && candState.englishReplaceSupported)
                                cachedEnglishCompletions(newPending) ?: candState.associationCandidates else emptyList(),
                            candidateActions = emptyList()
                        )
                        englishCompletionSequence.incrementAndGet()
                        englishCompletionPending = newPending.takeIf { updated.englishReplaceSupported && !service.isSecretEditor() }
                        service.candidateState.value = updated
                        updated
                    }
                    if (next != null) requestEnglishCompletions(next)
                } else {
                    withEditor {
                        if (owner != service.uiState.value.inputSessionId) return@withEditor
                        englishCompletionSequence.incrementAndGet()
                        englishCompletionPending = null
                        englishCompletionCache.clear()
                        service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                        service.candidateState.value = service.candidateState.value.copy(
                            pendingEnglishText = "",
                            candidates = strip.candidates,
                            candidateComments = strip.candidateComments,
                            associationCandidates = emptyList(),
                            clipboardImage = strip.clipboardImage,
                            clipboardExtractedCount = strip.clipboardExtractedCount,
                            smsVerificationCode = strip.smsVerificationCode,
                            isShowingRecentClipboard = strip.isShowingRecentClipboard,
                            candidateActions = emptyList()
                        )
                    }
                    // 待确认英文已删空：候选展开页若开着则收起（无内容可展示）
                    service.maybeCollapseCandidatePage()
                }
            }

            // 2. Rime 编码中：让 Rime 处理退格，更新候选
            target == DeletionTarget.COMPOSITION -> {
                val result = service.rimeEngine.deleteCompositionAndGetResult()
                if (owner != service.uiState.value.inputSessionId) return
                if (result.inputText.isEmpty()) {
                    if (service.t9PartialSegments.isEmpty()) {
                        compositionClearedByWorkerRev = candState.engineRevision
                    }
                    // T9 部分提交：剩余编码删完后，已上屏/ composing 的部分候选词无法用
                    // RIME 退格删除，会一直卡在候选栏。这里撤销最近一次部分提交：
                    // 清空自己持有的 composing 区域并从累积列表移除，不删除宿主正文。
                    if (service.t9PartialSegments.isNotEmpty()) {
                        // 已撤销段只存在于输入法状态（候选栏/输入框 composing 的显示），
                        // 从未上屏到正文：候选栏模式不能按段文本长度删宿主文本，
                        // 否则会误删光标前的正文（2026-09-25 真机实证）。
                        val removed = service.t9PartialSegments.rollbackPartialSegments(1)
                        withEditor {
                            if (owner != service.uiState.value.inputSessionId) return@withEditor
                            if (TerminalEditor.inputTextLocation(service)
                                == SettingsPreferences.INPUT_TEXT_INPUT_BOX) {
                                service.endComposingInputBox()
                            }
                            if (removed.isNotEmpty()) {
                                service.uiState.value = service.uiState.value.copy(
                                    t9RightCandidateSelectedCount =
                                        (service.uiState.value.t9RightCandidateSelectedCount - removed.size)
                                            .coerceAtLeast(0L),
                                    t9SelectedCandidatePinyin = ""
                                )
                            }
                        }
                        // undo 联动：撤销段时回滚用户词典调频（按段，不按字符）。
                        // Undo changes composition only; no user dictionary write.
                    }
                }
                sendTransformedResult(result) { if (service.calculatorEngine.isActive()) updateCalculatorCandidates() }
            }

            // 3. 联想词或剪贴板：仅清空候选栏，不回删已上屏字符（A04: 切回主线程改 Compose State，不跨线程竞争）
            target == DeletionTarget.CANDIDATES -> {
                withEditor {
                    if (owner != service.uiState.value.inputSessionId) return@withEditor
                    service.candidateState.value = service.candidateState.value.copy(
                        candidates = emptyList(),
                        candidateComments = emptyList(),
                        associationCandidates = emptyList(),
                        isShowingRecentClipboard = false
                    )
                    // 候选展开页：联想/剪贴板候选清空后无内容，收起
                    service.maybeCollapseCandidatePage()
                }
            }

            // 4. 无候选也无编码：直接回删已上屏文本
            else -> {
                service.predictionManager.deleteLastChar()

                // 一次编辑器操作内完成删除和发布。撤销学习可能阻塞，不能等它结束后再回写旧候选。
                val rejected = withEditor {
                    if (owner != service.uiState.value.inputSessionId) return@withEditor null
                    // 框里彻底空了：这一下退格才收起建议条（「退格不删建议条」开着、条还在时）。框里还有字就删字。
                    if (strip.isShowingRecentClipboard && editorIsEmpty()) {
                        dismissClipboardStrip()
                        return@withEditor null
                    }
                    val word = rejectedCommitBefore(clearing = false)
                    val digitsBefore = if (candState.isDigitPhraseList) digitPhraseContext() else null
                    val offer = SettingsPreferences.isDeleteRecovery(service) &&
                        deletionRecovery.shouldOffer(owner, android.os.SystemClock.uptimeMillis(), hold != null,
                            candState.isDeletionRecovery)
                    val before = if (offer && !candState.isDigitPhraseList) characterAboutToBeDeleted() else null
                    finishNumberRunBeforeDelete()
                    service.sendDeleteKey()
                    if (owner != service.uiState.value.inputSessionId) return@withEditor word
                    val current = service.candidateState.value
                    if (current !== candState && (current.isComposing || current.inputText.isNotEmpty() ||
                            current.associationCandidates.isNotEmpty() || current.isShowingRecentClipboard)) return@withEditor word
                    val recovery = before?.let { (deleted, remaining) ->
                        if (!DeletionRecovery.eligible(deleted, remaining)) return@let null
                        DeletionHomophones.homophones(service, deleted).also {
                            if (it.isNotEmpty()) service.predictionManager.replaceCommittedText(remaining)
                        }
                    }.orEmpty()
                    if (recovery.isNotEmpty()) {
                        // 同音字优先：建议条先躲开，选中同音字、点叉或超时再放回来（#929）。
                        service.parkClipboardStrip(strip)
                    }
                    service.candidateState.value = current.copy(
                        candidates = if (recovery.isEmpty()) strip.candidates else emptyList(),
                        candidateComments = if (recovery.isEmpty()) strip.candidateComments else emptyList(),
                        associationCandidates = recovery, deletionRecovery = recovery,
                        digitPhrases = emptyList(), digitPhraseText = "",
                        clipboardImage = if (recovery.isEmpty()) strip.clipboardImage else null,
                        clipboardExtractedCount = if (recovery.isEmpty()) strip.clipboardExtractedCount else 0,
                        smsVerificationCode = if (recovery.isEmpty()) strip.smsVerificationCode else null,
                        isShowingRecentClipboard = recovery.isEmpty() && strip.isShowingRecentClipboard,
                        candidateFocus = null,
                    )
                    if (recovery.isNotEmpty()) {
                        service.mainHandler.postDelayed({
                            if (owner == service.uiState.value.inputSessionId) dismissDeletionRecovery(recovery)
                        }, DeletionRecovery.VISIBLE_MS)
                    }
                    digitsBefore?.let { refreshDigitPhrasesAfterDelete(it.dropLastCharacter()) }
                    // 开关关着时照上游一律收起；打开时建议条留着，收起页面会把条也带走，所以只在没有同音字时收。
                    if (!keepBar || recovery.isEmpty()) service.maybeCollapseCandidatePage()
                    word
                }
                rejected?.let(::unlearnRejectedCommit)
            }
        }
    }

    /**
     * Posts a rime operation to the shared input FIFO for sequential execution.
     * Ensures no interleaving with key processing.
     */
    internal fun postRimeJob(kind: String = "job", block: suspend CoroutineScope.() -> Unit) {
        val owner = InputCommandOwner.current.get() ?: run {
            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                "A background input job cannot acquire the current editor"
            }
            commandOwner(service.inputReadiness.ticket() ?: return)
        }
        service.inputCommands.submit(owner.context(), kind = kind) {
            owner.requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId) {
                service.noteInputDropped("command_session_expired")
            }
            block()
        }
    }

    // A local edit can be confirmed immediately or remain composing until the next tap.
    // Never transfer the edit to a later revision of the same code.
    private var localEdit: Pair<Long, SentenceEditSession>? = null

    internal fun rememberLocalEdit(revision: Long, owner: SentenceEditSession) {
        localEdit = if (owner.t9SameReading || service.isSecretEditor() ||
            com.kingzcheung.xime.settings.IncognitoState.active || service.uiState.value.inputTarget.isInternal) null
            else revision to owner
    }

    private fun refinedTapIndex(snapshot: CandidateState, index: Int, global: Boolean, revision: Long): Int? =
        snapshot.refinedTapGlobalIndex(index, global) { offset, count ->
            service.rimeEngine.readCandidateBatch(revision, offset, count)
        }

    suspend fun selectCandidateAsync(index: Int, expandedCandidate: RimeCandidate? = null,
        snapshot: CandidateState = service.candidateState.value, fromTap: Boolean = false) {
        InputCommandOwner.requireOwner().requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
        if (usesDirectFieldInput) return
        if (hasPendingCandidateCommit) return
        val displayed = service.candidateState.value
        val refined = if (fromTap) service.rimeEngine.refinedRevision(snapshot.engineRevision) else null
        // 点的时候还有字母在排队：词还在新候选里就按新位置选它。再进来时两边编码相同，不会反复重入。
        if (fromTap) snapshot.typedAheadTapIndex(displayed, index, expandedCandidate != null)?.let { moved ->
            val row = if (expandedCandidate != null) displayed.expandedCandidates[moved] else null
            return selectCandidateAsync(moved, row, displayed, fromTap = true)
        }
        if (!snapshot.hasSameSelectionSource(displayed) && !snapshot.stillOffers(displayed, index, expandedCandidate) &&
            (refined == null || snapshot.updatedTapIndex(displayed, index, expandedCandidate != null, refined) == null)) {
            // 只记发生次数，用来统计点击因候选已变化而作废的频率；不记候选内容。
            FileLogger.w("InputLatency", "candidate tap dropped: source changed")
            return
        }
        if (service.japaneseInputController.commit(index)) return
        val revision = refined ?: snapshot.engineRevision
        if (!service.rimeEngine.isCandidateRevisionCurrent(revision)) {
            FileLogger.w("InputLatency", "candidate tap dropped: revision changed")
            return
        }
        val relocated = if (refined != null)
            refinedTapIndex(snapshot, index, expandedCandidate != null, refined) ?: return else null
        // 展开页点选（expandedCandidate 非空）：取词/注释以展开页显示的同一份
        // 全量列表为准（所见即所得）。index 是全量索引，不得用于索引引擎当前页的
        // candidates/candidateComments——部分选拼音（SELECTION 态）或候选超页时
        // 两列表错位，全局索引套在当前页上会取错词（如点长词只上屏另一短词）。
        // 插件候选 actions 按页内索引记录，展开页索引同样不适用，直接跳过检测。
        val pendingAction = if (expandedCandidate == null) {
            snapshot.candidateActions.getOrNull(index)
        } else {
            null
        }
        val isT9 = isT9Schema(service.uiState.value.currentSchemaId)
        val glideInput = pendingAction?.glideInput
        if (glideInput != null && isT9) {
            commitT9GlideAlternative(glideInput, pendingAction.commitText)
            return
        }
        if (glideInput == null && pendingAction != null && pendingAction.isPluginCandidate) {
            // 防御：中英/方案切换后引擎组合已清空但 candidateState 残留旧候选+actions，
            // 此时点选必须回落原生路径（引擎侧 selectCandidate 失败自动防呆，与旧行为一致），
            // 否则残留插件候选会绕过引擎校验直接上屏。
            val engineHasComposition = service.rimeEngine.getInput().isNotEmpty() ||
                service.rimeEngine.getCandidates().isNotEmpty()
            if (engineHasComposition) {
                if (pendingAction.panelCommit) {
                    commitPanelCandidate(pendingAction.commitText, isT9)
                    return
                }
                if (pendingAction.isPrivate) commitPrivateText(pendingAction.commitText, isT9Schema(service.uiState.value.currentSchemaId))
                else {
                    // 英文单词方案的改正词（ImeSessionController.scheduleWordsFixes）也跟「选词后自动加空格」、出下一词。
                    val text = pendingAction.commitText
                    val autoSpace = !isT9 && wordsAutoSpaceAfter(text)
                    commitSelectedText(if (autoSpace) "$text " else text)
                    if (autoSpace) {
                        englishAutoSpace.arm(text)
                        withEditor { requestWordsSchemeNextWords() }
                    }
                }
                return
            }
        }

        val selectedCandidate = expandedCandidate?.text
            ?: if (index < snapshot.candidates.size) {
                snapshot.candidates[index]
            } else null

        val candidatePinyin = if (isT9) {
            expandedCandidate?.comment
                ?: if (index < snapshot.candidateComments.size) {
                    snapshot.candidateComments[index]
                } else {
                    null
                }
        } else {
            null
        }

        // 编码已经删光、候选栏里只剩前面选好的词（见 buildT9DisplayState）：点它是上屏这些词，不是再选一个。选词前看，选完编码就空了。
        val onlyChosenWords = isT9 && candidatePinyin.isNullOrEmpty() && service.t9PartialSegments.isNotEmpty() &&
            service.rimeEngine.readQueuedInput()?.isEmpty() == true

        // 在 RIME 真正 select/commit 之前，先同步通知 T9 控制器消费数字。
        // 控制器返回 true 表示输入序列已被该候选词完整消费，服务层应视为 full commit。
        // 传入候选文本用于 C++ (comment, text) 双条件精确定位（注释歧义防错码）。
        val fullyConsumed = if (isT9) {
            service.keyboardCallbacks?.onT9RightCandidateWillBeSelected?.invoke(
                candidatePinyin, selectedCandidate, selectedCandidate.t9CandidateLength(), revision
            ) ?: return
        } else {
            false
        }

        // T9：跳过 service.rimeEngine.selectCandidate，消费已由 T9 处理器（t9_processor）
        // 独立完成。selectCandidate 会遗留 [confirmed, phony] 残留 composition 状态，
        // 导致后续 forceSendToRime 的 setInput 无法正常重建候选项（对齐 main 分支）。
        // 非 T9 才调用 selectCandidate，并用 resolveRimeCandidateIndex 修正候选 index，
        // 避免 UI 候选被过滤/重排后上屏错词。
        val edit = localEdit?.takeIf { refined == null && it.first == snapshot.engineRevision }?.second
        localEdit = null
        val pairs = if (edit != null && !isT9 && index == 0 && edit.inputSessionId == service.uiState.value.inputSessionId &&
            edit.schema == service.uiState.value.currentSchemaId && !service.uiState.value.inputTarget.isInternal &&
            !service.isSecretEditor() && !com.kingzcheung.xime.settings.IncognitoState.active)
            service.rimeEngine.editedPairs(snapshot.engineRevision, edit.snapshot.sentence, edit.start, edit.end) else null
        val selection = if (isT9) {
            null
        } else if (relocated != null) {
            service.rimeEngine.selectCandidateAtRevision(relocated, revision, global = true) ?: return
        } else if (glideInput != null) {
            selectGlideAlternative(snapshot, index) ?: return
        } else {
            val rimeIndex = if (pendingAction != null && pendingAction.engineIndex >= 0) {
                // 变换映射记录的引擎候选索引（比按显示文本回查更准）
                pendingAction.engineIndex
            } else if (selectedCandidate != null) {
                resolveRimeCandidateIndex(index, selectedCandidate, service.rimeEngine.getCandidates().toList())
            } else {
                index
            }
            service.rimeEngine.selectCandidateAtRevision(rimeIndex, snapshot.engineRevision) ?: return
        }
        val glideEntry = service.candidateTransform.glideAlternatives.entry
        service.candidateTransform.glideAlternatives.clear()
        com.kingzcheung.xime.stats.TypingStats.onCandidatePicked(index,
            selectedCandidate?.let { snapshot.correctedCandidates[it] }.orEmpty())

        // T9：跳过 service.rimeEngine.commit()，用用户点选的 selectedCandidate 作为权威上屏文本。
        val committedText = selection?.committedText.orEmpty()
        // T9 模式下 fullyConsumed 是判断 full/partial commit 的唯一权威：
        // 当控制器明确 partial commit 时，即使 RIME commit() 返回非空文本
        // （RIME 内部做了 partial commit），也不应走 full commit 路径。
        val isFullCommit = if (isT9) {
            fullyConsumed && selectedCandidate != null
        } else {
            committedText.isNotEmpty()
        }
        if (isFullCommit) {
            // T9 full commit：以用户点选的候选词文本为权威上屏文本；
            // 非 T9 仍用 RIME committedText（可能含简繁转换等处理）。
            val textToMerge = if (isT9 && selectedCandidate != null) {
                selectedCandidate
            } else if (committedText.isNotEmpty()) {
                committedText
            } else {
                selectedCandidate!!
            }
            // T9 full commit：partial commit 累积文本（未单独上屏，只存在于
            // service.t9PartialSegments 的 composing 区）与本次上屏文本是独立词，必须拼接，
            // 不能去重（mergePartialCommitText 仅用于显示，会吞掉重复的词）。
            // 但若点击的是 partial 词本身（RIME 无菜单、候选栏显示的就是 partial 词，
            // 无拼音注释 candidatePinyin==null），则只提交累积的 partial 文本，避免重复。
            val partialTexts = service.t9PartialSegments.map { it.text }
            val fullCommitText = if (isT9 && partialTexts.isNotEmpty()) {
                if (candidatePinyin == null || onlyChosenWords) {
                    partialTexts.joinToString("")
                } else {
                    partialTexts.joinToString("") + textToMerge
                }
            } else {
                textToMerge
            }
            // 英文单词方案开着「选词后自动加空格」：点候选或按空格上屏的词后面跟一个空格，接着的键按 [EnglishAutoSpace] 处理（#311）。
            val autoSpace = !isT9 && wordsAutoSpaceAfter(fullCommitText)
            val delivered = deliverCandidateCommit(PendingCandidateCommit(
                InputCommandOwner.requireOwner(), if (autoSpace) "$fullCommitText " else fullCommitText, isT9
            ))
            if (delivered.accepted && !isT9) learnGlide(glideEntry, snapshot, glideInput ?: snapshot.inputText)
            if (delivered.accepted && pairs != null && edit != null && fullCommitText == pairs.sentence &&
                service.uiState.value.inputSessionId == edit.inputSessionId &&
                !com.kingzcheung.xime.settings.IncognitoState.active)
                service.rimeEngine.learnEditedPairs(pairs, edit.schema)
            if (autoSpace && delivered.accepted) {
                englishAutoSpace.arm(fullCommitText)
                withEditor { requestWordsSchemeNextWords() }
            }
        } else {
            // 筛第一个字的辅助码：选掉一段就清空，剩下的接着筛（九键的剩余数字要等下面重发之后才定）。
            if (!isT9) auxCode.onPartialChoice()
            withEditor {
                if (isT9) {
                    // partial commit：累积候选文本与拼音，供合并显示与 full commit 调频拼接。
                    if (selectedCandidate != null) {
                        service.t9PartialSegments.add(T9PartialSegment(selectedCandidate, candidatePinyin ?: ""))
                    }
                    // 保留状态字段，供 UI 层感知右侧选词事件
                    service.uiState.value = service.uiState.value.copy(
                        t9RightCandidateSelectedCount = service.uiState.value.t9RightCandidateSelectedCount + 1,
                        t9SelectedCandidatePinyin = candidatePinyin ?: ""
                    )
                } else {
                    service.updateUI()
                }
            }
            // Rebuild remaining code on the worker, within this selection's FIFO slot.
            if (isT9) {
                service.keyboardCallbacks?.onT9ForceSendToRime?.invoke()
                auxCode.onPartialChoice()
            }
        }
    }

    /**
     * 插件候选直接上屏（所见即所得）：不经引擎 select/commit。
     * 先上屏并清空候选状态（与 enter 提交分支同序），再清引擎组合态。
     */
    internal suspend fun commitSelectedText(text: String) {
        deliverCandidateCommit(PendingCandidateCommit(
            InputCommandOwner.requireOwner(), text, false
        ))
    }

    /**
     * 插件面板候选（拆字这类）：上屏到应用（不是面板输入框）并关面板，清掉面板里打了一半的编码。
     * 不学习：合成出来的字不是这串编码的打法。
     */
    internal suspend fun commitPanelCandidate(text: String, t9: Boolean) {
        deliverCandidateCommit(PendingCandidateCommit(InputCommandOwner.requireOwner(), text, t9, learnSelection = false,
            panelCommit = true))
    }

    /**
     * 通讯录的人名、号码上屏：不进 Rime 词库（不经引擎选词）、不记联想（不记上下文，下一次上屏也不和它配对）、
     * 不进打字统计、不发插件事件，上屏后不出联想。
     */
    internal suspend fun commitPrivateText(text: String, t9: Boolean) {
        deliverCandidateCommit(PendingCandidateCommit(InputCommandOwner.requireOwner(), text, t9, learnSelection = false,
            isPrivate = true))
    }

    /** A rejected commit retains its original owner and text. Retry is an explicit user action. */
    internal suspend fun commitPreparedText(text: String, t9: Boolean, caret: CommitCaret = CommitCaret.NONE,
        isPrivate: Boolean = false): TextCommitResult =
        deliverCandidateCommit(PendingCandidateCommit(InputCommandOwner.requireOwner(), text, t9, learnSelection = false,
            caret = caret, isPrivate = isPrivate))

    /**
     * 长按候选里的表情、点了一个肤色（12-07）：照常选这个候选（引擎、学习、组词剩下的编码都和点它一样），上屏时把原表情换成
     * 选的肤色。选的表情只占编码的前一段时，上屏要等后面也选完，到那次上屏再换；中间换了输入框或上屏的内容里没有它就作废。
     */
    internal fun selectEmojiCandidateTone(index: Int, global: Boolean, base: String, toned: String) {
        if (base.isEmpty() || toned.isEmpty()) return
        emojiTone = EmojiToneChoice(base, toned, service.uiState.value.inputSessionId)
        if (global) selectCandidateGlobal(index) else selectCandidate(index)
    }

    /** 有选好的肤色时，上屏内容里最后一个原表情换成那个肤色；不管换没换，选择只用这一次。 */
    private fun withEmojiTone(pending: PendingCandidateCommit): PendingCandidateCommit {
        val tone = emojiTone ?: return pending
        emojiTone = null
        if (tone.inputSessionId != service.uiState.value.inputSessionId) return pending
        val text = emojiToned(pending.text, tone.base, tone.toned) ?: return pending
        // 九键按上屏的字学选词：换了肤色的表情不是候选原文，不拿它去学。
        return pending.copy(text = text, learnSelection = false)
    }

    private suspend fun deliverCandidateCommit(original: PendingCandidateCommit): TextCommitResult {
        val pending = withEmojiTone(original)
        return pending.deliver(
            submit = { text -> withEditor {
                if (pending.panelCommit) return@withEditor service.commitToolPanelItem(text)
                if (pending.isPrivate) return@withEditor service.submitPrivateText(text, pending.caret)
                // 选中的联想词和前文怎么接，submitText 学这次上屏时已经连着上文一起记了（PredictionManager.recordInput），
                // 不再另记一遍「上文最后一个字＋联想词」（以前这样记，同一次上屏里的字被算两次）。
                service.submitText(text, pending.caret)
            } },
            rejected = { withEditor {
                pendingCandidateCommit = it
                service.uiState.value = service.uiState.value.copy(rejectedCommitText = it.text)
                FileLogger.w("InputLatency", "candidate commit not accepted: retained for retry")
            } },
            accepted = {
                // Learning failure is diagnostic; it must never undo accepted text.
                if (it.t9 && it.learnSelection && !service.rimeEngine.t9MemorizeSelection(it.text)) {
                    FileLogger.w("ImeKeyRouter", "Selected T9 phrase was committed but learning failed (missing captured code or dictionary write failure)")
                }
                if (it.t9) service.rimeEngine.clearQueuedT9Composition() else service.rimeEngine.clearQueuedComposition()
                // 整段上屏了：辅助码的引导、小键盘、标签一起收，不等下一个键。
                auxCode.reset()
                withEditor {
                    discardPendingCandidateCommit()
                    service.keyboardViewModel.setCandidatePageExpanded(false)
                    service.keyboardCallbacks?.onT9CompositionCleared?.invoke()
                    service.t9PartialSegments.clear()
                    service.candidateState.value = service.candidateState.value.copy(
                        inputText = "", preeditText = "", pendingEnglishText = "",
                        candidates = emptyList(), candidateComments = emptyList(),
                        candidateActions = emptyList(), expandedCandidates = emptyList(),
                        expandedCandidatesLoaded = false, isComposing = false,
                        hasNextPage = false, hasPrevPage = false, isShowingRecentClipboard = false,
                    )
                    service.uiState.value = service.uiState.value.copy(
                        t9RightCandidateSelectedCount = 0, t9SelectedCandidatePinyin = ""
                    )
                }
            },
        )
    }

    /**
     * 输入态判定（clear_all 与 undo_clear 共用）。
     *
     * 输入态 = 存在未上屏内容：RIME 组合（candidateState 派生字段）或英文输入
     *（pendingEnglishText 非空——英文按键不经 RIME，故 inputText/preeditText/isComposing 恒空，
     * 漏判会让 clear_all 把 composing 区文本与 pendingEnglishText 重复拼接）
     * 或 T9 partial 累积。
     * 不能用 RIME getInput()——tryLocked 锁竞争时静默返回空，会误判空闲态。
     */
    private fun hasInputState(candState: CandidateState, includeAssociation: Boolean = true): Boolean =
        candState.isComposing ||
            candState.inputText.isNotEmpty() ||
            candState.preeditText.isNotEmpty() ||
            candState.pendingEnglishText.isNotEmpty() ||
            service.t9PartialSegments.isNotEmpty() ||
            service.rimeEngine.compositionActiveForDeletion() != false ||
            (includeAssociation && candState.associationCandidates.isNotEmpty() && !candState.isDeletionRecovery && !candState.isDigitPhraseList) ||
            candState.isShowingRecentClipboard ||
            (includeAssociation && service.predictionManager.hasPendingPrediction)

    /** Ends the composition in the input FIFO, T9's own digit state included (see [com.kingzcheung.xime.rime.RimeEngine.endQueuedComposition]). */
    internal fun endQueuedComposition() =
        service.rimeEngine.endQueuedComposition(isT9Schema(service.uiState.value.currentSchemaId))

    /**
     * 翻译栏开着时输入从栏换到应用输入框、或反过来：没打完的拼音和联想收掉，
     * 免得候选上屏、编码、删除一部分去旧框一部分去新框。
     */
    internal fun dropCompositionForTargetChange() {
        postRimeJob("input_target_changed") { clearInputStateForKeys() }
    }

    /**
     * 拼音写在输入框里时，用户把光标点到了编码以外（11-08 红米 K70 反馈：光标挪到中间按删除，删的是末尾）。
     * 原来组词照旧，下一下删除删的是末尾编码的字母，再写回编码时光标被拉回末尾。
     * 这里结束组词：编码字母原样留在输入框里成为普通文字（不替用户删掉看得见的字），候选和引擎清空，
     * 之后的按键作用在新光标处。排进输入队列，和按键保持先后。
     */
    internal fun finishCompositionAfterCaretLeft() {
        postRimeJob("caret_left_composition") { clearInputStateForKeys(keepInlineText = true) }
    }

    /**
     * 清空输入态（预编辑/候选/联想/partial 累积/计算器），不动已上屏文本。
     * 供 clear_composition 与 clear_all 输入态分支共用。
     *
     * 显式清 preeditText（与提交路径"残留根治"一致），不依赖 updateUI 自愈；
     * 输入框模式清 composing 区；T9 方案重置左侧候选区（其他键盘无左栏，跳过）。
     */
    private suspend fun clearInputStateForKeys(keepInlineText: Boolean = false) {
        // 打开「退格不删建议条」后：上滑清空、清空编码只清输入内容，候选栏上的建议条留着（#929）。
        val strip = if (com.kingzcheung.xime.clipboard.clipboardBarKeepsOnDelete(service))
            clipboardStripOnly(service.candidateState.value) else CandidateState()
        // 清空拼音时辅助码一起清：「辅」引导/小键盘收起，旧标签不留到下一个词（12-13 走查 N1、N5）。
        auxCode.reset()
        service.predictionManager.invalidatePendingPredictions()
        service.calculatorEngine.clear()
        updateCalculatorCandidates()
        service.t9PartialSegments.clear()
        endQueuedComposition()
        service.candidateState.value = service.candidateState.value.copy(
            candidates = strip.candidates,
            candidateComments = strip.candidateComments,
            associationCandidates = emptyList(),
            pendingEnglishText = "",
            inputText = "",
            preeditText = "",
            isComposing = false,
            clipboardImage = strip.clipboardImage,
            clipboardExtractedCount = strip.clipboardExtractedCount,
            smsVerificationCode = strip.smsVerificationCode,
            isShowingRecentClipboard = strip.isShowingRecentClipboard,
            candidateActions = emptyList(),
            expandedCandidates = emptyList(),
            expandedCandidatesLoaded = false,
            hasNextPage = false,
            hasPrevPage = false,
            candidateFocus = null
        )
        if (TerminalEditor.inputTextLocation(service) ==
            SettingsPreferences.INPUT_TEXT_INPUT_BOX
        ) {
            withEditor { if (keepInlineText) service.finishComposingInputBoxKeepingText() else service.endComposingInputBox() }
        }
        if (isT9Schema(service.uiState.value.currentSchemaId)) {
            withEditor {
                service.keyboardCallbacks?.onT9CompositionCleared?.invoke()
                service.uiState.value = service.uiState.value.copy(
                    t9RightCandidateSelectedCount = 0,
                    t9SelectedCandidatePinyin = ""
                )
            }
        }
    }

    /**
     * 数字键盘上打完一个数字或运算符后，按光标前屏幕上的算式重新对一次（用户 11-13）：
     * 断一会（收起键盘、切走、移过光标、去符号面板打了 ×）再接着打，和前面已经上屏的算式接上算；
     * 选了「= 结果」后接着打，从结果往下算。读不到、密码框、键盘里的面板输入框不读，照原来按键记的算。
     * 刚打的字不在光标前（编辑框没收），或算式比读到的这段还长，也不动。主线程调用。
     */
    private fun syncCalculatorWithEditor(literal: String) {
        if (literal.isEmpty() || service.uiState.value.inputTarget.isInternal || service.isSecretEditor()) return
        val ic = service.currentInputConnection ?: return
        val before = runCatching { ic.getTextBeforeCursor(CALCULATOR_CONTEXT_LENGTH, 0)?.toString() }.getOrNull() ?: return
        if (!before.endsWith(literal)) return
        val tail = com.kingzcheung.xime.calculator.CalculatorEngine.trailingExpression(before)
        val engine = service.calculatorEngine
        if (tail.isEmpty()) {
            // 光标前不是算式（移到了 abc 后面）：按键记下的旧算式也对不上屏幕了，不再给它的候选。
            if (!before.endsWith(engine.getExpression())) engine.clear()
            return
        }
        if (!tail.endsWith(literal) || tail.length >= CALCULATOR_CONTEXT_LENGTH) return
        if (tail != engine.getExpression()) engine.resume(tail)
    }

    /**
     * 更新计算器候选栏显示
     * 显示两个候选：
     * - index 0: 计算结果（如 "2"），点击直接替换为结果
     * - index 1: 带公式的结果（如 "1+1=2"），点击显示公式和结果
     */
    /** 打字时收起候选栏里的剪贴板（文字和图片）；只是不显示，不算用过，下次弹出键盘照旧按 30 秒规则给。 */
    private fun hideClipboardSuggestionsForTyping() {
        val current = service.candidateState.value
        if (!current.isShowingRecentClipboard) return
        service.candidateState.value = current.copy(candidates = emptyList(), candidateComments = emptyList(),
            clipboardImage = null, clipboardExtractedCount = 0, isShowingRecentClipboard = false)
    }

    internal fun updateCalculatorCandidates() {
        val candidate = service.calculatorEngine.getCandidate()
        val result = service.calculatorEngine.getResult()
        service.candidateState.value = if (candidate != null && result.isNotEmpty()) {
            service.candidateState.value.copy(
                candidates = listOf(result, candidate),
                candidateComments = emptyList(),
                calculatorCandidates = listOf(result, candidate),
            )
        } else {
            // 如果计算器之前有显示但现在已清除，也要清空候选栏
            if (service.candidateState.value.candidates.isNotEmpty() && !service.calculatorEngine.isActive()) {
                service.candidateState.value.copy(
                    candidates = emptyList(),
                    candidateComments = emptyList(),
                    calculatorCandidates = emptyList(),
                )
            } else {
                service.candidateState.value
            }
        }
    }

    /** Main-thread display-only action. No engine mutation, buffer consumption or host commit. */
    internal fun highlightNextCandidate(snapshot: CandidateState) = highlightCandidate(snapshot, forward = true)

    internal fun highlightPreviousCandidate(snapshot: CandidateState) = highlightCandidate(snapshot, forward = false)

    private fun highlightCandidate(snapshot: CandidateState, forward: Boolean) {
        if (service.inputReadiness.ticket() == null || hasPendingCandidateCommit) return
        val current = service.candidateState.value
        if (!snapshot.hasSameSelectionSource(current) || snapshot.associationCandidates != current.associationCandidates ||
            (snapshot.isComposing && !service.rimeEngine.isCandidateRevisionCurrent(snapshot.engineRevision))) return
        val profile = service.uiState.value.inputProfile
        service.candidateState.value = if (forward) current.advanceT9Candidate(profile)
            else current.retreatT9Candidate(profile)
        service.sessionController.refreshInputBoxComposition()
    }

    internal fun selectCandidate(index: Int) {
        forgetUndo.dismiss()
        if (usesDirectFieldInput && !service.candidateState.value.isShowingRecentClipboard) return
        service.composeViewRef?.let { service.feedbackManager.performKeyPressEffect(view = it) }

        // 计算器模式（仅在数字/常用符号键盘下生效，防止状态残留导致其他键盘候选词点击异常）
        val layoutState = service.keyboardViewModel.keyboardState.value
        val isCalculatorKeyboard = layoutState is com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.Number
                || layoutState is com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.CommonSymbol
        if (service.calculatorEngine.isActive() && isCalculatorKeyboard) {
            val result = service.calculatorEngine.getResult()
            val expression = service.calculatorEngine.getExpression()
            val formulaResult = service.calculatorEngine.getFormulaResult()
            if (result.isNotEmpty() && expression.isNotEmpty()) {
                // index 0: 纯结果（如 "2"）
                // index 1: 公式结果（如 "1+1=2"）
                val textToCommit = when (index) {
                    0 -> result
                    1 -> formulaResult
                    else -> return
                }
                val displayed = service.candidateState.value.candidates
                if (displayed == listOf(result, service.calculatorEngine.getCandidate()) &&
                    service.editorConnection()?.commitCalculatorCandidate(expression, textToCommit) == true) {
                    service.calculatorEngine.clear()
                    service.candidateState.value = CandidateState()
                }
            }
            return
        }
        
        val recentClipboard = service.recentClipboardItemsState.value
        val clipboardChoice = if (service.candidateState.value.isShowingRecentClipboard)
            com.kingzcheung.xime.clipboard.ClipboardLinkChoices.expandItems(recentClipboard).getOrNull(index) else null
        if (clipboardChoice != null) {
            // 干净链接、BV 号也算用掉了那一条：按原文标记，下次不再出现在候选栏。
            service.textCommit.selectClipboardItem(clipboardChoice.text, source = recentClipboard[clipboardChoice.source].text)
            service.candidateState.value = service.candidateState.value.copy(
                isShowingRecentClipboard = false,
                candidates = emptyList(),
                candidateComments = emptyList()
            )
        } else {
            val snapshot = CandidatePressSnapshot.consume(index, global = false, fallback = service.candidateState.value)
            if (commitHeldCandidateEnglish(snapshot, index)) return
            postRimeJob("select") {
                selectCandidateAsync(index, snapshot = snapshot, fromTap = true)
            }
        }
    }

    /** 中文键盘且不在临时英文状态。物理键盘下 isChineseMode 依赖屏幕键盘上报，改看输入方案的语言。 */
    private fun chineseKeyboardActive(): Boolean = service.uiState.value.let {
        !it.isAsciiMode && it.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE
    }

    /** Read the Shift/drag state on release, before the gesture clears it. Resolve the displayed item's source. */
    private fun commitHeldCandidateEnglish(snapshot: CandidateState, index: Int, global: Boolean = false): Boolean {
        val screenShiftHeld = service.keyboardViewModel.shiftMode.value == com.kingzcheung.xime.viewmodel.ShiftMode.HELD
        if (!com.kingzcheung.xime.gloss.CandidateGlossary.swapHeld(screenShiftHeld) || !chineseKeyboardActive()) return false
        val english = snapshot.englishForHeldSelection(index, global) ?: return false
        val expanded = if (global) snapshot.expandedCandidates[index] else null
        val t9 = isT9Schema(service.uiState.value.currentSchemaId)
        postRimeJob("select") {
            if (snapshot.stillOffers(service.candidateState.value, index, expanded)) commitPreparedText(english, t9)
        }
        com.kingzcheung.xime.gloss.CandidateGlossary.t9NextHeld.value = false
        if (screenShiftHeld) service.keyboardViewModel.onCharacterTyped()
        return true
    }

    /**
     * 物理键盘按住 Shift 加数字或空格选候选（释义词典已加载、中文正在组词时）：有英文上屏英文，
     * 没有照常上中文。按编码处理完后的候选来定位，与不按 Shift 时选的是同一条。返回是否接管了这个键。
     */
    internal fun selectHardwareCandidateWithShift(keyCode: Int): Boolean {
        val before = service.candidateState.value
        if (!takesOverShiftedCandidateKey(keyCode, shiftPressed = true, chinese = chineseKeyboardActive(),
                glossLoaded = com.kingzcheung.xime.gloss.CandidateGlossary.isLoaded,
                composingWithCandidates = before.isComposing && before.candidates.isNotEmpty())) return false
        postRimeJob("select") {
            val (state, index) = withEditor {
                val current = service.candidateState.value
                current to hardwareWindowStart(current) + shiftedCandidateOffset(keyCode) {
                    hardwareCandidateHighlight(current, english = false,
                        predictionPending = service.predictionManager.hasPendingPrediction)
                }!!
            }
            val word = state.candidates.getOrNull(index) ?: return@postRimeJob
            val english = shiftSelectionEnglish(word, com.kingzcheung.xime.gloss.CandidateGlossary::englishFor)
            if (english != null) commitPreparedText(english, isT9Schema(service.uiState.value.currentSchemaId))
            else selectCandidateAsync(index, snapshot = state)
        }
        return true
    }

    internal fun deleteCandidate(displayIndex: Int) = forgetCandidate(displayIndex, global = false)

    internal fun deleteCandidateGlobal(globalIndex: Int) = forgetCandidate(globalIndex, global = true)

    /**
     * 物理键盘 `Shift + Delete` / `Shift + Backspace`：
     * - 组词态：复用 [forgetCandidate] 机制删除或降权当前高亮候选，保留编码并立即刷新；
     * - 英文补全/可管理联想态：忘记或降权个人学过的英文词条并刷新补全；
     * - 空闲或无高亮正文联想态：返回 false 交给宿主应用处理编辑器自身的删除/剪切快捷键。
     * 防误删：[backspace]（Shift + 退格）只在用方向键/Tab 选中过候选时删，否则返回 false 照常退一个编码；
     * 英文补全不显示高亮，两种键都只删选中过的那个，不默认拿第 1 个去忘掉或降权。
     */
    internal fun deleteHighlightedHardwareCandidate(backspace: Boolean = false): Boolean {
        val ui = service.uiState.value
        val state = service.candidateState.value
        val english = ui.isAsciiMode || ui.inputProfile.typesLettersDirectly
        if (!english && hardwareComposing()) {
            if (backspace && hardwareCandidateSelection(
                    state, english = false, predictionPending = service.predictionManager.hasPendingPrediction) == null) return false
            postRimeJob {
                val composition = service.rimeEngine.readQueuedComposition()
                if (composition != null &&
                    service.candidateState.value.engineRevision != composition.engineRevision) {
                    val transformed = service.candidateTransform.transform(
                        composition.input, composition.preedit,
                        composition.candidates.toList(), composition.isAsciiMode, firstPage = !composition.hasPrevPage,
                    )
                    withEditor {
                        if (service.rimeEngine.isCandidateRevisionCurrent(composition.engineRevision)) {
                            service.sessionController.applyComposition(
                                transformed?.let { composition.copy(candidates = it.candidates.toTypedArray()) } ?: composition,
                                transformed?.actions ?: emptyList(),
                            )
                        }
                    }
                }
                val (snapshot, displayIndex) = withEditor {
                    val current = service.candidateState.value
                    val predictionPending = service.predictionManager.hasPendingPrediction
                    // 候选刷新后选中项没了（退格的前提不在了）：什么都不删。
                    if (backspace && hardwareCandidateSelection(current, english = false, predictionPending = predictionPending) == null)
                        return@withEditor current to -1
                    val highlight = hardwareCandidateHighlight(
                        current, english = false, predictionPending = predictionPending,
                    ).coerceAtLeast(0)
                    current to (hardwareWindowStart(current) + highlight)
                }
                if (displayIndex < 0) return@postRimeJob
                if (!snapshot.isComposing && snapshot.inputText.isEmpty()) return@postRimeJob
                val target = snapshot.forgetTarget(displayIndex, global = false)
                if (target == null) {
                    showForgetResult(snapshot.candidates.getOrNull(displayIndex).orEmpty(), -1)
                    return@postRimeJob
                }
                forgetCandidateOnEngine(snapshot, target, global = false)
            }
            return true
        }
        if (state.pendingEnglishText.isNotEmpty() && !state.isShowingRecentClipboard) {
            val selected = hardwareCandidateSelection(state, english, service.predictionManager.hasPendingPrediction)
                ?: return false
            val presentation = hardwareCandidatePresentation(state, english, service.predictionManager.hasPendingPrediction)
            val targetWord = presentation.words.getOrNull(selected)?.takeIf { it.isNotEmpty() } ?: return false
            forgetHardwareEnglishCompletion(targetWord, state.pendingEnglishText)
            return true
        }
        val selectedAssoc = hardwareCandidateSelection(state, english, service.predictionManager.hasPendingPrediction)
        if (selectedAssoc != null && state.associationCandidates.isNotEmpty() && !state.isShowingRecentClipboard) {
            val word = state.associationCandidates.getOrNull(selectedAssoc).orEmpty()
            if (word.isNotEmpty()) forgetAssociationCandidate(word)
            else showForgetResult(word, -1)
            return true
        }
        return false
    }

    internal fun forgetHardwareEnglishCompletion(word: String, prefix: String) {
        val sessionId = service.uiState.value.inputSessionId
        val ui = service.uiState.value
        val langId = if (ui.isAsciiMode) com.kingzcheung.xime.settings.InputLanguage.ENGLISH.id else ui.inputProfile.language.id
        postRimeJob {
            val directRemoved = runCatching {
                com.kingzcheung.xime.association.DirectWordLearning.forget(service, langId, word)
            }.isSuccess
            val rimeResult = service.rimeEngine.forgetEnglishCompletion(word, demoteDictionary = true)
            val result = if (rimeResult in 3..4) rimeResult else if (directRemoved) 3 else rimeResult
            withEditor {
                englishCompletionCache.clear()
                if (service.uiState.value.inputSessionId != sessionId) return@withEditor
                val current = service.candidateState.value
                if (result in 3..4 && current.pendingEnglishText == prefix) {
                    service.candidateState.value = current.copy(
                        associationCandidates = current.associationCandidates.filterNot { it == word },
                    )
                }
                showForgetResult(word, result)
            }
        }
    }

    /** 触屏长按或实体键盘删联想/英文补全候选：英文走个人词表+降权，中文联想清个人学习并写入屏蔽表。 */
    internal fun forgetAssociationCandidate(word: String) {
        if (word.isEmpty()) return
        val state = service.candidateState.value
        if (state.isShowingRecentClipboard || state.isDeletionRecovery || state.isDigitPhraseList || state.isFieldPhraseList) return
        if (state.pendingEnglishText.isNotEmpty()) {
            forgetHardwareEnglishCompletion(word, state.pendingEnglishText)
            return
        }
        val contextText = service.predictionManager.lastCommittedText
        val sessionId = service.uiState.value.inputSessionId
        // 立刻从当前联想栏移除，不让用户等 IO。
        service.candidateState.value = state.copy(
            associationCandidates = state.associationCandidates.filterNot { it == word },
        )
        postRimeJob("forget-association") {
            val done = service.predictionManager.forgetAssociation(contextText, word)
            withEditor {
                if (service.uiState.value.inputSessionId != sessionId) return@withEditor
                val message = if (done) "已忘记联想「$word」，以后手打会自动恢复" else "未能忘记联想「$word」"
                forgetUndo.notice(message)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(service, message, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun forgetCandidate(index: Int, global: Boolean) {
        val snapshot = service.candidateState.value
        val target = snapshot.forgetTarget(index, global)
        if (target == null) {
            showForgetResult(snapshot.candidates.getOrNull(index).orEmpty(), -1)
            return
        }
        postRimeJob {
            forgetCandidateOnEngine(snapshot, target, global)
        }
    }

    private suspend fun forgetCandidateOnEngine(snapshot: CandidateState, target: CandidateForgetTarget, global: Boolean) {
        if (!snapshot.hasSameSelectionSource(service.candidateState.value)) {
            showForgetResult(target.text, 0)
            return
        }
        val ui = service.uiState.value
        // 忘之前问引擎这条是不是它现拼的整句（不是按字数猜），没学习记录时提示才说得准。
        val sentence = service.rimeEngine.firstSentenceWords(target.text) != null
        // 动手前留底，删掉后 2 秒内能撤销（12-07 定 3 秒，12-21 缩短）；底没留成照样删，只是不出「撤销」。
        val outcome = if (com.kingzcheung.xime.settings.LayoutFeatures.supports(
                com.kingzcheung.xime.settings.LayoutFeature.FORGET_UNDO, ui.inputProfile))
            service.rimeEngine.forgetCandidateUndoable(
                target.index, snapshot.engineRevision, target.text, global,
                forgetTypedEnglish = ui.typesEnglishCapitals(), demoteDictionaryEnglish = ui.composesEnglishInChinese(),
                snapshotFile = forgetUndo.snapshotFile,
            )
        else com.kingzcheung.xime.rime.RimeEngine.ForgetOutcome(service.rimeEngine.forgetCandidateAtRevision(
            target.index, snapshot.engineRevision, target.text, global,
            forgetTypedEnglish = ui.typesEnglishCapitals(), demoteDictionaryEnglish = ui.composesEnglishInChinese(),
        ), null)
        val result = outcome.result
        if (result in setOf(1, 3)) service.predictionManager.forgetWord(target.text)
        FileLogger.i(XimeInputMethodService.TAG,
            "ForgetCandidate: len=${target.text.length} global=$global index=${target.index} result=$result undo=${outcome.undo != null}")
        // 原生删除失败也可能已经换了候选版本。九键须连同左栏、插件和滑行备选一起重读。
        withEditor {
            refreshAfterForget(ui.currentSchemaId)
            val undo = outcome.undo
            if (undo != null) forgetUndo.offer(undo, forgetMessage(target.text, result, sentence))
            else showForgetResult(target.text, result, sentence)
        }
    }

    /** 键盘顶上「撤销」：把刚才删掉的候选放回（用户词库、英文记忆、固定位置），再重出候选。 */
    internal fun undoForgetCandidate() {
        val undo = forgetUndo.take() ?: return
        postRimeJob("forget-undo") {
            val restored = service.rimeEngine.undoForget(undo)
            FileLogger.i(XimeInputMethodService.TAG, "ForgetCandidate undo: len=${undo.text.length} restored=$restored")
            withEditor {
                refreshAfterForget(service.uiState.value.currentSchemaId)
                val message = if (restored) "已放回「${undo.text}」" else "输入已经变了，没能放回「${undo.text}」"
                android.widget.Toast.makeText(service, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 左右滑走「已忘记…」那一行（12-11）：只收起提示，和到时、按键收起同一条路。 */
    internal fun dismissForgetUndo() = forgetUndo.dismiss()

    private fun refreshAfterForget(schemaId: String) {
        val refreshT9 = service.keyboardCallbacks?.onT9RefreshAfterPreeditEdit
        if (isT9Schema(schemaId) && refreshT9 != null) refreshT9() else service.updateUI()
    }

    /**
     * 没有按键、候选却重新排过了（固定，切繁体、表情这类开关）：引擎重排时，停一下整理好的那句不在了，要再整理一次。
     * 九键交回 T9InputController 刷新，它停一下照样整理；以前只重画，九键的首选退回没整理的那句，停多久都不变（2026-12-26）。
     * 其他键盘重画时自己会排。没在打字的照旧只重画。在主线程上调用。
     */
    internal fun refreshRemadeMenu() {
        if (service.candidateState.value.isComposing) refreshAfterForget(service.uiState.value.currentSchemaId) else service.updateUI()
    }

    internal fun pageDown() {
        postRimeJob {
            service.rimeEngine.pageDown()
            withEditor {
                service.updateUI()
            }
        }
    }
    
    internal fun pageUp() {
        postRimeJob {
            service.rimeEngine.pageUp()
            withEditor {
                service.updateUI()
            }
        }
    }

    /**
     * 候选展开页点选：按跨页全局索引选词（select_candidate，区别于候选栏的
     * 当前页内索引 select_candidate_on_current_page）。
     *
     * 关键：rime 的 select 只是把候选放进内部 commit 缓冲，宿主必须再调
     * [RimeEngine.commit]（get_commit）拉取文本并自行上屏——只刷新 composition
     * 拿不到上屏内容（编码已消费、字却丢失，即此前"展开页点选无法上屏"的根因）。
     */
    internal fun selectCandidateGlobal(globalIndex: Int) {
        forgetUndo.dismiss()
        // 点选震动反馈与候选栏同源（performKeyPressEffect），保证手感一致
        service.composeViewRef?.let { service.feedbackManager.performKeyPressEffect(view = it) }
        // 入队前先按全局索引取全量候选：调用线程读到的 expandedCandidates 正是
        // UI 渲染的同一份列表；入队后再取可能被编码刷新清空/重建而扑空
        val snapshot = CandidatePressSnapshot.consume(globalIndex, global = true, fallback = service.candidateState.value)
        if (commitHeldCandidateEnglish(snapshot, globalIndex, global = true)) return
        postRimeJob("select") {
            selectCandidateGlobalAsync(globalIndex, snapshot)
        }
    }

    private suspend fun selectCandidateGlobalAsync(globalIndex: Int, snapshot: CandidateState) {
        if (usesDirectFieldInput || hasPendingCandidateCommit) return
            val expandedCandidate = snapshot.expandedCandidates.getOrNull(globalIndex) ?: return
            // T9 方案的选词消费由 t9_processor 独立完成，直接调引擎 select 会
            // 遗留 [confirmed, phony] 残留组合态（见 selectCandidateAsync 注释），
            // 降级走候选栏同款路径；取词/注释必须用展开页同一份全量候选——
            // 全局索引与引擎当前页列表错位时会取错词/丢字
            if (isT9Schema(service.uiState.value.currentSchemaId)) {
                selectCandidateAsync(globalIndex, expandedCandidate, snapshot, fromTap = true)
                return
            }
            val displayed = service.candidateState.value
            val refined = service.rimeEngine.refinedRevision(snapshot.engineRevision)
            // 同 selectCandidateAsync：点的时候又打进了字母，词还在就按新位置选。
            snapshot.typedAheadTapIndex(displayed, globalIndex, true)?.let { return selectCandidateGlobalAsync(it, displayed) }
            if (!snapshot.stillOffers(displayed, globalIndex, expandedCandidate) &&
                (refined == null || snapshot.updatedTapIndex(displayed, globalIndex, true, refined) == null)) {
                FileLogger.w("InputLatency", "candidate tap dropped: expanded source changed")
                return
            }
            if (service.japaneseInputController.commit(globalIndex)) return
            val resolved = if (refined == null) globalIndex
                else refinedTapIndex(snapshot, globalIndex, true, refined) ?: return
            val selection = service.rimeEngine.selectCandidateAtRevision(resolved, refined ?: snapshot.engineRevision, global = true) ?: return
            val glideEntry = service.candidateTransform.glideAlternatives.entry
            service.candidateTransform.glideAlternatives.clear()
            com.kingzcheung.xime.stats.TypingStats.onCandidatePicked(globalIndex,
                snapshot.correctedCandidates[expandedCandidate.text].orEmpty())
            val committedText = selection.committedText
            if (committedText.isNotEmpty()) {
                val autoSpace = wordsAutoSpaceAfter(committedText)
                val delivered = deliverCandidateCommit(PendingCandidateCommit(
                    InputCommandOwner.requireOwner(), if (autoSpace) "$committedText " else committedText, false
                ))
                if (delivered.accepted) learnGlide(glideEntry, snapshot)
                if (autoSpace && delivered.accepted) {
                    englishAutoSpace.arm(committedText)
                    withEditor { requestWordsSchemeNextWords() }
                }
            } else {
                // 引擎未产生 commit（选中后继续组句的多段场景）：刷新组合态
                auxCode.onPartialChoice()
                withEditor {
                    service.updateUI()
                }
            }
    }

    /**
     * 长按首选整句、点了其中第 [target] 个词：只重选这个词。前面的词照原样选定（九键走九键选词，
     * 其它方案在引擎里一次做完），光标放到这个词后面，候选只剩这个词的其它写法；选好后后面的字照常组句。
     */
    internal fun reselectSentenceWord(words: List<String>, target: Int) {
        val snapshot = service.candidateState.value
        if (words.size < 2 || target !in words.indices || snapshot.candidates.firstOrNull() != words.joinToString("")) return
        postRimeJob("reselect") { reselectSentenceWordAsync(words, target, snapshot) }
    }

    /**
     * 九键首选上拖选了第 [start] 到 [end] 个字：从拖选开头所在的词起重选，光标放到拖选最后一个字后面
     * （见 [com.kingzcheung.xime.rime.t9DragReselect]）。首选已经变了时不做。
     */
    internal fun reselectSentenceRange(sentence: String, start: Int, end: Int) {
        val snapshot = service.candidateState.value
        if (snapshot.candidates.firstOrNull() != sentence) return
        postRimeJob("reselect") {
            val words = service.rimeEngine.firstSentenceWords(sentence) ?: listOf(sentence)
            val reading = service.rimeEngine.candidateReading(sentence).orEmpty()
            val (target, keys) = com.kingzcheung.xime.rime.t9DragReselect(words, reading, start, end) ?: return@postRimeJob
            reselectSentenceWordAsync(words, target, snapshot, keys)
        }
    }

    private suspend fun reselectSentenceWordAsync(words: List<String>, target: Int, snapshot: CandidateState, t9Keys: Int = -1) {
        if (usesDirectFieldInput || hasPendingCandidateCommit) return
        if (!snapshot.hasSameSelectionSource(service.candidateState.value) ||
            !service.rimeEngine.isCandidateRevisionCurrent(snapshot.engineRevision)) return
        val schema = service.uiState.value.currentSchemaId
        if (!isT9Schema(schema)) {
            val result = service.rimeEngine.reselectSentenceWord(words, target, snapshot.engineRevision) ?: return
            withEditor { service.sessionController.updateUIWithResult(result) }
            return
        }
        // 九键：前面的词逐个走和点候选一样的九键选词（消耗数字、记进已选的词），再挪光标。
        for (i in 0 until target) {
            val word = words[i]
            val revision = service.rimeEngine.currentCandidateRevision()
            val pinyin = service.rimeEngine.candidateReading(word)?.takeIf { it.isNotBlank() } ?: break
            val full = service.keyboardCallbacks?.onT9RightCandidateWillBeSelected?.invoke(pinyin, word, word.t9CandidateLength(), revision)
                ?: return
            if (full) {
                // 不会发生（后面还有要重选的词）；万一数字已全部用完，照点候选的规矩整段上屏，不丢字。
                deliverCandidateCommit(PendingCandidateCommit(InputCommandOwner.requireOwner(),
                    service.t9PartialSegments.joinToString("") { it.text } + word, true))
                return
            }
            withEditor {
                service.t9PartialSegments.add(T9PartialSegment(word, pinyin))
                service.uiState.value = service.uiState.value.copy(
                    t9RightCandidateSelectedCount = service.uiState.value.t9RightCandidateSelectedCount + 1,
                    t9SelectedCandidatePinyin = pinyin)
            }
            service.keyboardCallbacks?.onT9ForceSendToRime?.invoke()
        }
        val doublePinyin = com.kingzcheung.xime.settings.InputProfiles.describe(schema).scheme ==
            com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN
        val result = if (t9Keys > 0) service.rimeEngine.placeT9CaretAfterKeys(t9Keys, doublePinyin)
            else service.rimeEngine.placeT9CaretAfterWord(words[target], doublePinyin)
        withEditor {
            service.keyboardCallbacks?.onT9RefreshAfterPreeditEdit?.invoke()
            if (result != null) service.sessionController.updateUIWithResult(result)
        }
    }

    /**
     * 长按「固定」：这个词在当前编码下排第一，固定多个按先后排；「取消固定」回到原位。
     * 按文字固定，存 cyime_pins.txt（与 Windows 版同一格式）；不在引擎候选里的词（插件注入）固定不了，只提示。
     */
    internal fun pinCandidate(text: String, pinned: Boolean) {
        val snapshot = service.candidateState.value
        postRimeJob {
            if (!snapshot.hasSameSelectionSource(service.candidateState.value)) return@postRimeJob
            val done = service.rimeEngine.setCandidatePinnedAtRevision(text, pinned, snapshot.engineRevision)
            FileLogger.i(XimeInputMethodService.TAG, "PinCandidate: len=${text.length} pinned=$pinned result=$done")
            if (done) {
                withEditor { refreshRemadeMenu() }
            } else if (pinned) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(service, "「$text」不能固定", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * 长按「固定在第 N 位」：这个词在当前编码下锁在第 [place] 位，别的词照常学习、排在空出来的位置。
     * 和「固定」存在同一个 cyime_pins.txt（第四列是位置）。
     */
    internal fun pinCandidateAt(text: String, place: Int) {
        val snapshot = service.candidateState.value
        postRimeJob {
            if (!snapshot.hasSameSelectionSource(service.candidateState.value)) return@postRimeJob
            val done = service.rimeEngine.setCandidatePinnedAtPlace(text, place, snapshot.engineRevision)
            FileLogger.i(XimeInputMethodService.TAG, "PinCandidateAt: len=${text.length} place=$place result=$done")
            if (done) {
                withEditor { refreshRemadeMenu() }
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(service, "「$text」不能固定", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    internal fun showForgetResult(text: String, result: Int, sentence: Boolean = false) {
        // 只在键盘顶上那一行说（实体键盘候选窗同样显示这一行）；不再另弹系统 Toast：
        // 同一句话出现两遍，Toast 还压在应用上多留两秒（12-21 群友：提示停太久）。
        forgetUndo.notice(forgetMessage(text, result, sentence))
    }

    /**
     * [sentence]：引擎说这条候选是它现拼的整句（rime Sentence，由两个以上的词组成，见 [RimeEngine.firstSentenceWords]），
     * 不按字数猜；词库里的成语等长词不算。拿不准时为 false，只说没有学习记录。
     */
    internal fun forgetMessage(text: String, result: Int, sentence: Boolean = false): String {
        return when (result) {
            -1 -> if (text.isEmpty()) "这条候选不支持忘记" else "「$text」来自上下文或注入候选，不支持单条删除"
            0 -> "未能忘记，请重试"
            1 -> "已忘记「$text」，词库里已有的字词仍可输入"
            3 -> "已忘记「$text」，以后再选会重新学习"
            4 -> "「$text」以后排到后面，再选它就回到原位"
            com.kingzcheung.xime.rime.FORGET_SENTENCE_BLOCKED -> "这串编码不再首选这条整句「$text」，手选一次就回到原位"
            com.kingzcheung.xime.rime.FORGET_DEMOTED -> "「$text」已移到后排，手选一次就回到原位"
            2 -> if (sentence) "「$text」为即时组句（无个人词频），可按数字或长按拆词分段重选"
                else "「$text」没有学习记录，排序不变"
            else -> "「$text」没有学习记录，排序不变"
        }
    }

}

/** 物理键盘 Shift 加数字（1…9、0）或空格对应的候选位置，相对工具栏当前窗口；空格取高亮项，其它键为 null。 */
internal fun shiftedCandidateOffset(keyCode: Int, highlight: () -> Int): Int? =
    if (keyCode == KeyEvent.KEYCODE_SPACE) highlight() else hardwareCandidateDigitIndex(keyCode, shifted = false)

/**
 * 物理键盘带 Shift 的键是否由“按住 Shift 选候选”接管：只在中文组词、有候选时。Shift+空格总是接管
 * （否则它被当成“输入一个空格”：先上中文首选、再多补一个空格）；Shift+数字只在释义词典生效时接管，
 * 平时仍输入 ! @ # 等符号。没按 Shift 的键一律不接管，行为不变。
 */
internal fun takesOverShiftedCandidateKey(
    keyCode: Int, shiftPressed: Boolean, chinese: Boolean, glossLoaded: Boolean, composingWithCandidates: Boolean,
): Boolean = shiftPressed && chinese && composingWithCandidates &&
    (keyCode == KeyEvent.KEYCODE_SPACE || glossLoaded && hardwareCandidateDigitIndex(keyCode, shifted = false) != null)

/**
 * 送进第三方方案前换成半角：中文状态下角标、长按打出的是全角（｀ ； ／ 等，U+FF01–FF5E），
 * 方案的字母表和 recognizer 规则写的是半角（万象的 `` ^` `` 部件组字，#118）；句号 。 按 . 算。
 */
internal fun schemeCodeChar(ch: Char): Char = when (ch) {
    '。' -> '.'
    in '！'..'～' -> (ch.code - 0xFEE0).toChar()
    else -> ch
}

/** 按住 Shift 选中的候选要上屏的英文；null 表示照常上屏中文。两种情况都只上屏这个词本身，不附加空格。 */
internal fun shiftSelectionEnglish(candidate: String, englishFor: (String) -> String?): String? = englishFor(candidate)

/** 接算式时读光标前多少字；算式比这还长就不接（读到的只是后半截）。 */
private const val CALCULATOR_CONTEXT_LENGTH = 256

/** 上屏内容里最后一个 [base] 换成 [toned]（长按表情选的肤色）；内容里没有 [base] 时为 null。 */
internal fun emojiToned(text: String, base: String, toned: String): String? {
    if (base.isEmpty()) return null
    val at = text.lastIndexOf(base)
    return if (at < 0) null else text.replaceRange(at, at + base.length, toned)
}
