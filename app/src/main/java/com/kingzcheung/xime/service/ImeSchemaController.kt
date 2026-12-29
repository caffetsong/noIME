package com.kingzcheung.xime.service

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import android.widget.Toast
import com.kingzcheung.xime.MainActivity
import com.kingzcheung.xime.ui.keyboard.isHandwritingSchema
import com.kingzcheung.xime.ui.keyboard.isT9Schema
import com.kingzcheung.xime.ui.keyboard.JapaneseKanaAction
import com.kingzcheung.xime.ui.keyboard.japaneseKanaRomaji
import com.kingzcheung.xime.rime.RimeProcessResult
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SchemaConfigHelper
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputMode
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfileSelection
import com.kingzcheung.xime.settings.LanguagePreferences
import com.kingzcheung.xime.settings.LanguageSwitchPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 缺手写模型时打开的下载页（HandwritingEngine.hasModel 认的是 ochwpro）。 */
internal const val HANDWRITING_MODEL_DOWNLOAD_ROUTE = "model_market_detail/ochwpro"

/** Reuse the settings activity; onNewIntent handles explicit destinations without recreating it. */
internal fun settingsActivityIntent(context: android.content.Context, route: String? = null) =
    Intent(context, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        route?.let { putExtra("open_fragment", it) }
    }

/**
 * 方案管理与输入模式切换。
 *
 * 承载方案切换（switchSchema/applyPageSizeSetting）、部署（reloadConfig/deploy/deploySchema/downloadSchema）、
 * 中英切换（switchInputMethod）、工具栏编辑动作、键盘高度与浮动模式调整。
 * 共享状态通过 service 引用访问。
 */
internal class ImeSchemaController(private val service: XimeInputMethodService) {
    private fun currentLanguage(): InputLanguage = if (service.rimeEngine.isAsciiMode()) InputLanguage.ENGLISH
        else InputModes.languageOf(service.rimeEngine.getCurrentSchema(), service.uiState.value.schemas)

    /** 手写面板是否开着。手写已移除：恒为 false（保留调用点，免得每次切方案都改一遍结构）。 */
    private fun handwritingOpen(): Boolean = false

    /** 手写已移除：切换语言后不需要重开手写。 */
    private fun reopenHandwriting(wasOpen: Boolean, language: InputLanguage) {
    }

    /** 进英文之前的语言：在英文单词方案上按语言键回到这里（[com.kingzcheung.xime.settings.EnglishSchemes.nativeLanguage]）。 */
    private var nativeBeforeEnglish: InputLanguage? = null

    /**
     * 换语言前结束这一轮输入，语言键和长按语言列表共用：逐字上屏的英文、字母语言只清掉候选栏里的这个词；
     * 打着拼音时字母原样上屏，不上屏首选（Gboard 规则，用户 2026-10-24）。输入框没收下时返回 false，不换语言。
     */
    private suspend fun finishInputBeforeLanguageChange(): Boolean {
        val candState = service.candidateState.value
        if (candState.pendingEnglishText.isNotEmpty()) {
            // 英文直接上屏模式：编码字符已逐字落盘，切模式只需结束本轮输入（清状态），
            // 不可再 commitText 否则会重复输出整个词。
            withContext(Dispatchers.Main) {
                service.candidateState.value = service.candidateState.value.copy(
                    pendingEnglishText = "",
                    associationCandidates = emptyList()
                )
            }
        } else if (candState.isComposing || service.rimeEngine.getInput().isNotEmpty() ||
            service.t9PartialSegments.isNotEmpty()) {
            if (!service.textCommit.commitCompositionAndLiteral(asTyped = true)) return false
        }
        return true
    }

    /** [englishProfile]：这一次切到英文用的方案（菜单点了「直接输入」），null 按「语言与方案」里选的。 */
    internal suspend fun switchInputMethod(targetLanguage: InputLanguage? = null,
        useLanguageKeyPreference: Boolean = false,
        languageSwitchMode: com.kingzcheung.xime.settings.LanguageSwitchMode? = null,
        englishProfile: String? = null): Boolean {
        if (service.editorInputPolicy.locksNativeInput) return false
        val fromLanguage = currentLanguage()
        val currentSchema = service.rimeEngine.getCurrentSchema()
        val schemaLanguage = InputModes.languageOf(currentSchema, service.uiState.value.schemas)
        val entries = InputModes.available(service.uiState.value.schemas)
        val enabled = LanguagePreferences.enabled(service)
        val keyboardLanguages = entries.filter { it.profile.mode == InputMode.KEYBOARD }.map { it.profile.language }
            .filter { it in enabled }.toSet()
        // 英文单词方案本身就是英文：母语取进英文之前的语言，语言键才回得去。
        val nativeLanguage = com.kingzcheung.xime.settings.EnglishSchemes.nativeLanguage(schemaLanguage,
            nativeBeforeEnglish, InputModes.languageOrder(service), keyboardLanguages)
        val available = (keyboardLanguages + listOfNotNull(nativeLanguage.takeIf { currentSchema.isNotBlank() && it in enabled })).toSet()
        // Schema-options retain explicit ASCII behavior. The language key reads its preference;
        // physical shortcuts may override this one request without changing that preference.
        val target = targetLanguage ?: if (useLanguageKeyPreference)
            LanguageSwitchPreferences.target(fromLanguage, nativeLanguage, LanguageSwitchPreferences.forRequest(
                LanguageSwitchPreferences.read(service), languageSwitchMode),
                InputModes.languageOrder(service), available)
        else if (service.rimeEngine.isAsciiMode() || schemaLanguage == InputLanguage.ENGLISH) nativeLanguage else InputLanguage.ENGLISH
        if (target == null || target !in available) return false
        val localChoice = service.editorInputPolicy.schemaOverride?.takeIf { id ->
            entries.any { it.schemaId == id && it.profile.language == target }
        }
        // 英文：选了单词方案就换到它；直接输入在母语方案上开 ascii（在单词方案上先回母语方案）。
        val englishTarget = if (target != InputLanguage.ENGLISH) null else {
            val nativeSchema = InputProfileSelection.preferred(entries, nativeLanguage,
                InputModes.selectedProfiles(service)[nativeLanguage] ?: InputModes.rememberedModes(service, entries)[nativeLanguage])?.schemaId
            com.kingzcheung.xime.settings.EnglishSchemes.target(entries,
                englishProfile ?: localChoice ?: InputModes.selectedProfiles(service)[InputLanguage.ENGLISH],
                currentSchema, nativeSchema) ?: return false
        }
        val targetSchema = englishTarget?.schemaId ?: run {
            val selected = localChoice ?: InputModes.selectedProfiles(service)[target]
                ?: InputModes.rememberedModes(service, entries)[target]
            InputProfileSelection.preferred(entries, target, selected, currentSchema)?.schemaId
                ?: currentSchema.takeIf { schemaLanguage == target }
                ?: return false
        }
        val changesSchema = targetSchema != currentSchema
        val englishSource = if (target == InputLanguage.ENGLISH && englishTarget?.asciiMode == false)
            service.uiState.value.nativeKeyboardLayout() else null
        if (changesSchema && service.japaneseInputController.commit() && service.keyRouter.hasPendingCandidateCommit) return false
        val candState = service.candidateState.value
        val pendingEnglish = candState.pendingEnglishText
        FileLogger.i(XimeInputMethodService.TAG, "switchInputMethod: start, pendingEnglishLen=${pendingEnglish.length}, isComposing=${candState.isComposing}, candidates=${candState.candidates.size}")
        if (!finishInputBeforeLanguageChange()) return false
        if (changesSchema) {
            // Selecting a first T9/native candidate may only consume a prefix. Preserve the
            // complete remaining preview before replacing its engine, using the normal checked
            // commit path; a rejected editor commit must leave the original language intact.
            if (service.keyRouter.hasPendingCandidateCommit) return false
            val partial = service.t9PartialSegments.joinToString("") { it.text }
            val remainder = service.rimeEngine.conversionPreview().ifEmpty { service.rimeEngine.getInput() }
            if (partial.isNotEmpty() || remainder.isNotEmpty()) {
                service.keyRouter.commitSelectedText(partial + remainder)
                if (service.keyRouter.hasPendingCandidateCommit) return false
            }
        }
        // All engine changes remain in the key-processing FIFO, including native-language pairs.
        if (fromLanguage != InputLanguage.ENGLISH && !service.editorInputPolicy.scoped) {
            InputModes.rememberMode(service, service.hardwareLetterSchema.chosenFor(currentSchema), nativeLanguage)
        }
        if (fromLanguage != InputLanguage.ENGLISH && target == InputLanguage.ENGLISH) nativeBeforeEnglish = fromLanguage
        if (changesSchema) {
            applyPageSizeSetting(targetSchema)
            if (!service.rimeEngine.switchSchema(targetSchema)) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(service, "所选方案尚未就绪，请检查输入资源", Toast.LENGTH_SHORT).show()
                }
                return false
            }
        }
        val targetAscii = englishTarget?.asciiMode == true
        if (service.rimeEngine.isAsciiMode() != targetAscii && !service.rimeEngine.toggleAsciiMode()) {
            FileLogger.e(XimeInputMethodService.TAG, "switchInputMethod: engine unavailable")
            withContext(Dispatchers.Main) { Toast.makeText(service, "输入法引擎不可用，请稍后再试", Toast.LENGTH_SHORT).show() }
            return false
        }
        if (!service.rimeEngine.isAsciiMode()) {
            // 回到中文/日文：按用户的「全角／半角」选择回写标点宽度。
            // 过去只恢复 full_shape（且取自 user.yaml），与菜单显示用的是两套状态，
            // 于是出现"显示半角、实际输出全角"。
            service.sessionController.applyPunctuationWidth(service.rimeEngine.isAsciiMode())
        }
        service.editorInputPolicy.choose(service.rimeEngine.isAsciiMode(), targetSchema)
        service.sessionController.persistSchemaOption("ascii_mode", service.rimeEngine.isAsciiMode())
        // 换了方案就在这里先取好新方案名，和退出英文同一帧换上：以前名字要等 updateSchemaName 在后台读完，
        // 从英文切到意大利语时空格先闪一下旧的「中文26键」（11-09）。
        val switchedName = if (changesSchema) service.rimeEngine.getCurrentSchema().let { id ->
            SchemaManager.getSchemaDisplayName(service, id) ?: id } else null
        withContext(Dispatchers.Main) {
            // 显式同步 uiState.isAsciiMode（权威源 = rime 引擎状态），
            // 不依赖 updateUI 链路异步回写，避免键盘 UI 与 rime 状态脱钩。
            val ascii = service.rimeEngine.isAsciiMode()
            FileLogger.i(XimeInputMethodService.TAG, "switchInputMethod: rime ascii=$ascii, ui before=${service.uiState.value.isAsciiMode}")
            service.uiState.value = service.uiState.value.copy(isAsciiMode = ascii,
                englishWordSourceLayout = englishSource,
                currentSchemaId = service.rimeEngine.getCurrentSchema(),
                schemaName = switchedName ?: service.uiState.value.schemaName)
            val keepHandwriting = changesSchema && handwritingOpen()
            if (changesSchema) {
                val model = service.keyboardViewModel
                model.discardTemporaryHandwriting()
                model.asciiStateMachine.reset()
                model.switchMain(com.kingzcheung.xime.keyboard.MainType.FULL)
                // All pending text was accepted above. Reset only the old T9 display/selection
                // state here, never queue an engine clear after the new schema is installed.
                service.keyboardCallbacks?.onT9CompositionCleared?.invoke()
                service.t9PartialSegments.clear()
                service.uiState.value = service.uiState.value.copy(
                    t9RightCandidateSelectedCount = 0, t9SelectedCandidatePinyin = "")
                service.sessionController.updateSchemaName()
            }
            // 实体键盘临时换上的 26 键方案不写进设置，写回他选的布局（他 12-17）。
            val savedSchema = service.hardwareLetterSchema.chosenFor(service.rimeEngine.getCurrentSchema())
            if (!service.editorInputPolicy.scoped) SettingsPreferences.setCurrentSchema(service, savedSchema,
                com.kingzcheung.xime.settings.InputModes.languageOf(savedSchema, service.uiState.value.schemas))
            service.updateUI()
            // 主线程直接权威下发键盘布局切换（与 rime 状态一致），
            // 不依赖 Compose LaunchedEffect 侦测 uiState 后再异步 dispatch（部分机型调度延迟导致 UI 不更新）。
            val schemaId = service.rimeEngine.getCurrentSchema()
            service.keyboardViewModel.dispatch(
                com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction.AsciiModeChanged(ascii, schemaId)
            )
            reopenHandwriting(keepHandwriting, target)
        }
        if (changesSchema) {
            // Rime 切方案会重置 emoji 等开关。九键按数字走独立队列，不能等字母键再同步。
            service.sessionController.applyCandidateOptions()
            service.japaneseInputController.cancel()
        }
        return true
    }
    
    /**
     * 设置页存了自定义布局：重新部署并切回当前方案。
     * 不挂在某个输入框上（与自定义短语同样做法）：部署要几秒，期间设置页换了焦点或键盘收起都会换一代输入会话，
     * 挂着旧会话的任务一碰引擎就被当作过期命令取消，提示「应用失败：Expired input command」（2026-10-31 平板）。
     */
    internal fun applyCustomLayouts() {
        service.inputCommands.submit(kind = "deploy") {
            val prefs = SettingsPreferences.getPrefsPublic(service)
            try {
                KeysConfigHelper.loadConfig(service)
                // 布局、双拼键位改过，方案的拼写规则就变了：模糊音补丁里抄的那份规则跟着重写，免得盖住新键位。
                runCatching { com.kingzcheung.xime.settings.SpellingPatches.sync(service) }
                    .onFailure { FileLogger.e(XimeInputMethodService.TAG, "Failed to sync spelling patches", it) }
                check(RimeConfigHelper.ensureDeployment(service)) { "方案部署失败" }
                val id = SettingsPreferences.getCurrentSchema(service)
                check(service.rimeEngine.switchSchema(id)) { "无法恢复当前输入方案" }
                withContext(Dispatchers.Main) {
                    service.sessionController.updateSchemaName()
                    service.updateUI()
                    prefs.edit().putString(com.kingzcheung.xime.settings.CustomKeyboardLayouts.STATUS, "布局已应用，可从中文输入模式选择").apply()
                }
            } catch (e: Exception) {
                prefs.edit().putString(com.kingzcheung.xime.settings.CustomKeyboardLayouts.STATUS, "已保存，但应用失败：${e.message}；可在「已安装的方案」点「重新部署(修复)」重试").apply()
            }
        }
    }

    /** 模糊音等拼写补丁已由设置页写好：增量部署改过的方案，再切回当前方案让会话用上新规则。 */
    internal fun applySpellingPatches() {
        // 同 [applyCustomLayouts]：不挂在输入框上，部署中换焦点不会让它半途作废。
        service.inputCommands.submit(kind = "deploy") {
            try {
                check(RimeConfigHelper.ensureDeployment(service)) { "方案部署失败" }
                val id = SettingsPreferences.getCurrentSchema(service)
                check(service.rimeEngine.switchSchema(id)) { "无法恢复当前输入方案" }
                withContext(Dispatchers.Main) {
                    service.sessionController.updateSchemaName()
                    service.updateUI()
                }
            } catch (e: Exception) {
                FileLogger.e(XimeInputMethodService.TAG, "Failed to apply spelling patches", e)
            }
        }
    }

    internal fun reloadConfig() {
        
        service.mainHandler.post {
            service.requestHideSelf(0)
            android.widget.Toast.makeText(service, "方案部署中...", android.widget.Toast.LENGTH_SHORT).show()
        }
        
        // 部署投递到 key-processing 队列：与按键/切换同队列串行执行，
        // 部署期间输入/切换操作排队等待，完成后自动恢复，
        // 不再因 rimeLock 被部署占用而失败或静默丢弃。
        service.keyRouter.postRimeJob {
            try {
                KeysConfigHelper.loadConfig(service)
                // 重新加载配色方案（用户可能在 xime.custom.yaml 中修改了 color_schemes）
                KeyboardThemes.reload(service)
                
                check(RimeConfigHelper.redeploy(service)) { "方案部署失败，输入会话未就绪" }

                // 部署完成后重新加载配置（Rime 可能在部署过程中改写文件）
                KeysConfigHelper.loadConfig(service)
                KeyboardThemes.reload(service)
                
                val availableSchemas = service.rimeEngine.getAvailableSchemas()
                
                val savedSchema = SettingsPreferences.getCurrentSchema(service)
                if (savedSchema in availableSchemas) {
                    applyPageSizeSetting(savedSchema)
                    service.rimeEngine.switchSchema(savedSchema)
                } else {
                    FileLogger.w(XimeInputMethodService.TAG, "Schema $savedSchema not found in available schemas")
                }
                
                // 直接在 key-processing 线程同步读取 name，避免嵌套协程的时序问题
                val currentSchemaId = service.rimeEngine.getCurrentSchema()
                val schemaName = SchemaManager.getSchemaDisplayName(
                    service, currentSchemaId
                ) ?: currentSchemaId

                val problem = RimeConfigHelper.deploymentProblem(service)
                withContext(Dispatchers.Main) {
                    service.uiState.value = service.uiState.value.copy(
                        schemaName = schemaName,
                        currentSchemaId = currentSchemaId,
                    )
                    service.updateUI()
                    android.widget.Toast.makeText(service, if (problem.isEmpty()) "方案部署完成"
                        else "方案部署完成，有方案没编译成功，详情见「已安装的方案」", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                FileLogger.e(XimeInputMethodService.TAG, "Failed to reload config", e)
                if (RimeConfigHelper.deploymentProblem(service).isEmpty()) RimeConfigHelper.recordFailure(service, e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(service, "方案部署失败，到「已安装的方案」点「重新部署(修复)」可看原因", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    
    internal fun openSettings(route: String? = null) {
        // 菜单「设置」不带页面时进设置首页：在设置自己的测试框里点也照样跳（以前直接 return，菜单一关什么也没有），
        // 设置已经开着时也不停在上次那一页（11-03 平板）。
        try {
            service.startActivity(settingsActivityIntent(service, route ?: com.kingzcheung.xime.ui.settings.SettingsRoutes.Main))
        } catch (e: Exception) {
            FileLogger.e(XimeInputMethodService.TAG, "Failed to open settings", e)
        }
    }
    
    private val editorCursor = EditorCursor()
    private val selectAllGuard = SelectAllGuard(log = { message ->
        val info = service.currentInputEditorInfo
        // 密码框不记长度。
        if (!EditorInfoClassifier.isSecretEditor(info)) FileLogger.w(XimeInputMethodService.TAG,
            "SelectAll ${info?.packageName} type=0x${Integer.toHexString(info?.inputType ?: 0)} " +
                "options=0x${Integer.toHexString(info?.imeOptions ?: 0)} $message")
    })
    private val editorCut = EditorCut(
        writeClipboard = { text ->
            runCatching {
                val clipboard = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(null, text))
            }.onFailure { Log.w("ImeSchemaController", "Could not cut the selection", it) }.isSuccess
        },
        schedule = { delay, check -> service.mainHandler.postDelayed(check, delay) },
        unschedule = { check -> service.mainHandler.removeCallbacks(check) },
        log = { message ->
            val info = service.currentInputEditorInfo
            FileLogger.w(XimeInputMethodService.TAG, "Cut ${info?.packageName} type=0x${Integer.toHexString(info?.inputType ?: 0)} $message")
        },
    )
    private val editorPaste = EditorPaste(
        readClipboardText = { service.clipboardTextForPaste() },
        commit = { text -> service.commitPastedText(text); service.hideClipboardSuggestionsAfterPaste() },
        schedule = { delay, check -> service.mainHandler.postDelayed(check, delay) },
        unschedule = { check -> service.mainHandler.removeCallbacks(check) },
        log = { message ->
            val info = service.currentInputEditorInfo
            FileLogger.w(XimeInputMethodService.TAG, "Paste ${info?.packageName} type=0x${Integer.toHexString(info?.inputType ?: 0)} $message")
        },
    )
    private val pendingCursorSteps = PendingCursorSteps()
    private val japaneseKanaComposer = JapaneseKanaComposer()
    private var japaneseKanaSession = Long.MIN_VALUE

    internal fun resetEditorSelection() = editorCursor.resetSelection()

    internal fun handleJapaneseKanaAction(action: JapaneseKanaAction) {
        if (service.editorInputPolicy.locksNativeInput) return
        val original = service.currentInputConnection ?: return
        val inputSession = service.uiState.value.inputSessionId
        val profileId = service.uiState.value.currentSchemaId
        service.keyRouter.postRimeJob {
            if (service.currentInputConnection !== original || service.uiState.value.inputSessionId != inputSession ||
                service.rimeEngine.getCurrentSchema() != profileId || service.rimeEngine.isAsciiMode()) return@postRimeJob
            val profile = com.kingzcheung.xime.settings.InputProfiles.current(profileId)
            if (profile.scheme != com.kingzcheung.xime.settings.InputScheme.KANA ||
                profile.layout.kind != com.kingzcheung.xime.settings.LayoutKind.KANA_KEYPAD) return@postRimeJob
            // 假名输入直出模式（类似 MOJi 查词/纯假名输入）：跳过 Rime 汉字转换，单键立即上屏平/片假名。
            if (SettingsPreferences.isJapaneseDirectKanaEnabled(service)) {
                if (service.rimeEngine.getInput().isNotEmpty()) {
                    service.rimeEngine.clearComposition()
                }
                japaneseKanaComposer.reset()
                when (action) {
                    is JapaneseKanaAction.Input -> {
                        val kana = com.kingzcheung.xime.rime.JapaneseDirectKana.romajiToKana(
                            action.romaji,
                            katakana = SettingsPreferences.isJapaneseDirectKanaKatakana(service),
                        ) ?: return@postRimeJob
                        withContext(Dispatchers.Main) {
                            if (service.currentInputConnection !== original || service.uiState.value.inputSessionId != inputSession) return@withContext
                            service.commitText(kana)
                        }
                    }
                    JapaneseKanaAction.Modify -> {
                        withContext(Dispatchers.Main) {
                            if (service.currentInputConnection !== original || service.uiState.value.inputSessionId != inputSession) return@withContext
                            val last = runCatching { original.getTextBeforeCursor(1, 0) }.getOrNull()?.firstOrNull() ?: return@withContext
                            val next = com.kingzcheung.xime.rime.JapaneseDirectKana.cycleKanaModifier(last) ?: return@withContext
                            original.deleteSurroundingText(1, 0)
                            service.commitText(next.toString())
                        }
                    }
                }
                return@postRimeJob
            }
            if (japaneseKanaSession != inputSession) {
                japaneseKanaComposer.reset()
                japaneseKanaSession = inputSession
            }
            service.japaneseInputController.prepareKana(action == JapaneseKanaAction.Modify)
            val before = service.rimeEngine.getInput()
            var result: RimeProcessResult? = null
            val committed = StringBuilder()
            when (action) {
                is JapaneseKanaAction.Input -> {
                    if (action.romaji !in japaneseKanaRomaji) return@postRimeJob
                    var allProcessed = true
                    for (char in action.romaji) {
                        val next = service.rimeEngine.processQueuedKeyAndGetResult(char.code, 0)
                        result = next
                        committed.append(next.committedText)
                        if (!next.processed) { allProcessed = false; break }
                    }
                    if (allProcessed) japaneseKanaComposer.recordInput(before, action.romaji, result?.inputText.orEmpty(), committed.isNotEmpty())
                    else japaneseKanaComposer.reset()
                }
                JapaneseKanaAction.Modify -> {
                    if (japaneseKanaComposer.replacement(before) == null && before.isNotEmpty()) {
                        val boundary = service.rimeEngine.previousJapaneseBoundary(before)
                        japaneseKanaComposer.recordInput(before.take(boundary), before.drop(boundary), before, false)
                    }
                    val replacement = japaneseKanaComposer.replacement(before) ?: return@postRimeJob
                    // 整体改写引擎中的未提交编码，不发送退格，绝不删除宿主里已经上屏的字。
                    if (!service.rimeEngine.setInput(replacement.input)) return@postRimeJob
                    result = service.rimeEngine.getProcessResult(true)
                    committed.append(result.committedText)
                    if (committed.isEmpty()) japaneseKanaComposer.recordReplacement(replacement, result.inputText)
                    else japaneseKanaComposer.reset()
                }
            }
            val finalResult = result ?: return@postRimeJob
            val transformed = service.candidateTransform.transformFor(finalResult)
            withContext(Dispatchers.Main) {
                if (service.currentInputConnection !== original || service.uiState.value.inputSessionId != inputSession ||
                    service.uiState.value.currentSchemaId != profileId) return@withContext
                if (committed.isNotEmpty()) {
                    val text = committed.toString()
                    val digitSpec = if (before.isEmpty() && service.textCommit.digitSeparatorContextAllowed())
                        DigitSeparatorGuess.specFor(text, japanese = true)?.takeIf {
                            DigitSeparatorGuess.digitBefore(runCatching { original.getTextBeforeCursor(1, 0) }.getOrNull())
                        } else null
                    if (digitSpec != null && SettingsPreferences.isDigitSmartPunctuationEnabled(service)) {
                        service.commitText(digitSpec.half.toString())
                        service.digitSeparatorGuess.arm(digitSpec.half, digitSpec.full)
                    } else {
                        val directCaret = if (digitSpec != null) DigitSeparatorGuess.collapsedCaret(original) else null
                        service.commitText(text)
                        if (digitSpec != null) {
                            service.digitSeparatorGuess.armDirectFullWidth(
                                original, directCaret, digitSpec.full, digitSpec.half, SystemClock.uptimeMillis())
                        }
                    }
                }
                service.sessionController.updateUIWithResult(
                    transformed?.let { finalResult.copy(candidates = it.candidates.toTypedArray()) } ?: finalResult,
                    transformed?.actions ?: emptyList(),
                )
            }
        }
    }

    /**
     * [preeditKey] 标记手势类光标移动（键盘滑动、空格滑动）。手势按下时界面可能还没认出组合
     * （九键解码慢时常见），排队执行时却已在拼音：此时与按下时就在拼音一样转为编码内移动，
     * 编码内移动不可用时放弃这一步——绝不把未完成的拼音定格进输入框，也不清空 Rime。
     * 工具栏等明确的编辑命令不传 [preeditKey]，沿用原行为。
     */
    // 内部输入框每次新建连接会让 EditorCursor 当成换了输入框而丢掉选择锚点，同一输入框复用一个连接。
    private var internalConnection: Pair<android.widget.EditText, InputConnection>? = null

    internal fun internalConnectionFor(editor: android.widget.EditText): InputConnection? =
        internalConnection?.takeIf { it.first === editor }?.second
            ?: editor.onCreateInputConnection(android.view.inputmethod.EditorInfo())?.also { internalConnection = editor to it }

    private fun editCursor(finishComposition: Boolean = true, preeditKey: (() -> String?)? = null, action: (InputConnection) -> Unit) {
        val target = service.uiState.value.inputTarget
        if (target.isInternal) {
            val editor = target.editText() ?: return // Never fall back to the host when an internal editor owns input.
            val connection = internalConnectionFor(editor) ?: return
            editorCursor.observeSelection(connection, editor.selectionStart, editor.selectionEnd)
            action(connection)
            return
        }
        internalConnection = null
        val original = service.currentInputConnection ?: return
        val inputSession = service.uiState.value.inputSessionId
        service.keyRouter.postRimeJob {
            withContext(Dispatchers.Main) {
                // 焦点/会话检查与清理必须在同一个主线程任务内，中间不可挂起，
                // 否则队列里旧输入框的编辑操作可能清掉新输入框的组合串。
                if (service.currentInputConnection !== original || service.uiState.value.inputSessionId != inputSession ||
                    service.uiState.value.inputTarget.isInternal) {
                    return@withContext
                }
                val composing = service.candidateState.value.let { it.isComposing || it.inputText.isNotEmpty() }
                if (preeditKey != null && composing) {
                    preeditKey()?.let { service.keyboardCallbacks?.onPreeditCursorMove?.invoke(it) }
                    return@withContext
                }
                val preserveComposition = finishComposition &&
                    TerminalEditor.inputTextLocation(service) == SettingsPreferences.INPUT_TEXT_INPUT_BOX &&
                    service.candidateState.value.isComposing
                if (preserveComposition) {
                    service.finishComposingInputBoxKeepingText()
                    service.rimeEngine.endComposition(isT9Schema(service.uiState.value.currentSchemaId))
                }
                action(original)
                if (preserveComposition) service.updateUI()
            }
        }
    }

    /**
     * 空格上下滑、实体键盘上下键之外的“上/下”：与编辑面板的上下键同一规则，多行框按宿主排版的视觉行，
     * 单行框只在文本内移动（审计 F11：以前自动折行的长段落一下跳到段首/段尾）。
     */
    internal fun moveEditorCursorVertical(steps: Int, selecting: Boolean = false, onStep: () -> Unit = {}) =
        editCursor(preeditKey = { "preedit_cursor:${if (steps < 0) "start" else "end"}" }) { connection ->
            if (terminalTakesKeys(connection)) {
                // 终端里上下键就是翻命令历史，原样发出去。
                TerminalEditor.sendKeys(connection, if (steps < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, abs(steps), onStep)
                return@editCursor
            }
            val multiLine = editorIsMultiLine()
            val lines = internalEditorLines()
            repeat(abs(steps).coerceAtMost(1000)) {
                if (!editorCursor.moveLine(connection, steps.sign, selecting, multiLine, lines)) return@editCursor
                onStep()
            }
        }

    internal fun observeEditorSelection(start: Int, end: Int) {
        service.currentInputConnection?.let {
            editorCursor.observeSelection(it, start, end)
            selectAllGuard.selectionReported(it, start, end)
        }
    }

    /**
     * 拖动、空格上下滑移光标时按终端发原始方向键：真终端才这样。声明 TYPE_NULL、读得出文字的文本框
     * （[TerminalEditor.readableTextBox]）按普通输入框移，到头就停，不往文末再发右键把键盘收起（#403）。
     */
    private fun terminalTakesKeys(ic: InputConnection): Boolean {
        if (!service.isTerminalEditor()) return false
        val inputType = service.currentInputEditorInfo?.inputType ?: return true
        return !TerminalEditor.readableTextBox(inputType, ic)
    }

    /** Main thread, called inside the existing key FIFO; never enqueue a second cursor job. */
    internal fun moveHardwareCursor(event: KeyEvent) {
        selectAllGuard.cancel()
        val target = service.uiState.value.inputTarget
        val internalEditor = target.editText()
        val ic = if (target.isInternal) {
            internalEditor?.let(::internalConnectionFor) ?: return
        } else service.currentInputConnection ?: return
        if (internalEditor != null) editorCursor.observeSelection(ic, internalEditor.selectionStart, internalEditor.selectionEnd)
        // 终端读不到文字，下面的文内移动永远原地不动；方向键连同 Shift/Ctrl 交给终端自己处理。
        if (!target.isInternal && service.isTerminalEditor()) return TerminalEditor.forward(ic, event)
        editorCursor.movePhysical(ic, event.keyCode, event.isShiftPressed,
            byWord = event.isCtrlPressed, toBoundary = event.isAltPressed || event.isMetaPressed,
            lines = internalEditor?.takeIf { target.isInternal }?.let(::InternalEditorLines),
            multiLine = !target.isInternal && editorIsMultiLine())
    }

    /**
     * 拖动移光标（长按空格、键盘区滑动）的每一格。每格仍排一个队列任务，但轮到的任务把攒下的格子一次做完，
     * 见 [PendingCursorSteps]：宿主回话慢时不再一格等一格（用户 10-31：长按空格滑动延迟很大）。
     */
    internal fun moveEditorCursor(steps: Int, selecting: Boolean = false, onStep: () -> Unit = {}) {
        if (steps == 0) return
        val session = service.uiState.value.inputSessionId
        pendingCursorSteps.add(steps, selecting, session)
        editCursor(preeditKey = { pendingCursorSteps.drainNet(session)?.let { "preedit_cursor:$it" } }) { ic ->
            for (run in pendingCursorSteps.drain(session)) {
                if (terminalTakesKeys(ic)) TerminalEditor.sendKeys(ic,
                    if (run.steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, abs(run.steps), onStep)
                else editorCursor.moveWithFeedback(ic, run.steps, run.selecting, onStep)
            }
        }
    }

    /**
     * 日语打字中（读音还没上屏）长按空格、底部留白滑动、空格上下滑：挪读音里的光标，不挪输入框光标（11-05 用户反馈：
     * 以前拖了没反应）。和按键同一个队列。不是日语打字中返回 false，照旧走拼音编辑或输入框光标。
     */
    internal fun moveJapaneseReadingCaret(steps: Int): Boolean {
        if (steps == 0 || !japaneseReadingOnScreen()) return false
        service.keyRouter.postRimeJob("japanese_caret") { service.japaneseInputController.moveCaret(steps) }
        return true
    }

    /** 日语读音正显示着（不在英数、键盘自己的输入框里）。 */
    internal fun japaneseReadingOnScreen(): Boolean {
        val state = service.uiState.value
        if (state.isAsciiMode || !state.inputProfile.capabilities.japaneseConversion || state.inputTarget.isInternal ||
            state.quickSendFormFocused || state.toolPanelInputFocused) return false
        return service.candidateState.value.let { it.isComposing || it.inputText.isNotEmpty() }
    }

    /** 已在按键队列中，不能再次排队，否则长按方向键会积压到后续操作之后。 */
    internal suspend fun moveJapaneseCursorFromKeyQueue(steps: Int) {
        val original = service.currentInputConnection ?: return
        val owner = service.uiState.value.inputSessionId
        withContext(Dispatchers.Main) {
            if (service.currentInputConnection === original && service.uiState.value.inputSessionId == owner) {
                editorCursor.move(original, steps)
            }
        }
    }

    /**
     * 编辑面板的「复制」。先交给应用；应用不接复制菜单（有的应用自己画的编辑器，选区是应用自己选的，
     * 剪切能用、复制没反应，用户 11-09 转述 MT 管理器）时，键盘把选中的字写进系统剪贴板。
     */
    private fun copySelection(connection: InputConnection) {
        if (!com.kingzcheung.xime.settings.IncognitoState.passwordField && connection.hasEmptySelection()) return
        if (connection.performContextMenuAction(android.R.id.copy)) return
        // 密码框不让复制是应用有意的，键盘不替它复制。
        if (com.kingzcheung.xime.settings.IncognitoState.passwordField) return
        val selected = connection.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES)?.takeIf { it.isNotEmpty() } ?: return
        runCatching {
            val clipboard = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(null, selected))
        }.onFailure { Log.w("ImeSchemaController", "Could not copy the selection", it) }
    }

    /** 编辑面板的「剪切」：先交给应用，应用不接时发真的 Ctrl+X，还没剪掉才由键盘复制再删，见 [EditorCut]。 */
    private fun cutSelection(connection: InputConnection) {
        val session = service.uiState.value.inputSessionId
        editorCut.cut(connection, com.kingzcheung.xime.settings.IncognitoState.passwordField) {
            service.currentInputConnection === connection && service.uiState.value.inputSessionId == session &&
                !service.candidateState.value.isComposing
        }
    }

    /** 粘贴：先交给应用，应用不接或没粘上时输入法读剪贴板上屏，见 [EditorPaste]。键盘自己的输入框照旧交给它自己。 */
    private fun pasteClipboard(connection: InputConnection, plain: Boolean) {
        service.dismissPredictionsForPaste()
        if (service.uiState.value.inputTarget.isInternal) {
            val accepted = connection.performContextMenuAction(if (plain) android.R.id.pasteAsPlainText else android.R.id.paste)
            if (accepted) service.hideClipboardSuggestionsAfterPaste()
            return
        }
        val session = service.uiState.value.inputSessionId
        val pasted = editorPaste.paste(connection, plain) {
            service.currentInputConnection === connection && service.uiState.value.inputSessionId == session &&
                !service.uiState.value.inputTarget.isInternal && !service.candidateState.value.isComposing
        }
        if (pasted) service.hideClipboardSuggestionsAfterPaste()
        else if (plain) Toast.makeText(service, "剪贴板里没有文字", Toast.LENGTH_SHORT).show()
    }

    // 编辑面板的所有动作与选择、移光标同一个按键队列、同一个输入框，按点的顺序执行（审计 F05：
    // 以前全选/复制/剪切/粘贴/撤销直接作用于当前连接，排在前面的扩选还没执行就剪了旧选区）。
    internal fun handleToolbarEditingAction(action: String) {
        if (service.currentInputConnection == null) return
        if (action != "select_all") selectAllGuard.cancel()
        // 编辑面板长按段尾/段首（11-30）：发真的 Tab / Shift+Tab 键，由输入框自己决定是缩进、补全还是跳到下一格。
        EditorTabKey.backwardFor(action)?.let { backward ->
            val target = service.uiState.value.inputTarget
            if (target.isInternal) {
                // 键盘自己的输入框收不到发过去的按键：多行的直接插一个制表符，单行的（搜索框）没有下一格，不做什么。
                if (!backward && editorIsMultiLine()) editCursor { it.commitText("\t", 1) }
            } else editCursor { EditorTabKey.send(it, backward) }
            return
        }
        if (service.isTerminalEditor() && !selectsInTerminalTypedTextBox(action)) {
            val key = TerminalEditor.keyForEditingAction(action)
            when {
                key != null -> editCursor { TerminalEditor.sendKeys(it, key) }
                action == "paste" || action == "paste_plain" -> editCursor { service.pasteIntoTerminal() }
                // 复制交给宿主：有自己选区的终端会处理，不处理也不出错。撤销（Ctrl+Z 会挂起前台程序）、
                // 剪切、全选和选择模式在终端里没有意义，不发任何东西。
                // 类型声明错、其实是文本框的（谷歌通讯录 0x2060，缺文本类别）读得出光标：没选字就不发，免得把剪贴板清空（#654）。
                action == "copy" -> editCursor { if (!it.hasEmptySelection()) it.performContextMenuAction(android.R.id.copy) }
            }
            return
        }
        when (action) {
            "undo", "redo" -> editCursor { service.sendUndoShortcut(it, redo = action == "redo") }
            // Ctrl+回车：发送（见 EnterKeyAction.ctrlEnter）。
            "send" -> editCursor { service.keyRouter.performIdleEnter(it, ctrl = true) }
            // Shift+回车：换行，不管应用把回车设成什么（见 EnterKeyAction.shiftEnter）。
            "newline" -> editCursor { service.keyRouter.performIdleEnter(it, shift = true) }
            "select_all" -> editCursor { selectAllGuard.selectAll(it) }
            "copy" -> editCursor { copySelection(it) }
            "cut" -> editCursor { cutSelection(it) }
            "paste", "paste_plain" -> editCursor { pasteClipboard(it, plain = action == "paste_plain") }
            "select_begin" -> editCursor { editorCursor.beginSelection(it) }
            "select_end" -> editCursor(finishComposition = false) { editorCursor.endSelection(it) }
            "select_reset" -> editCursor(finishComposition = false) { editorCursor.resetSelection() }
            "home", "end", "select_paragraph_start", "select_paragraph_end" -> editCursor {
                editorCursor.moveToParagraphBoundary(it, toEnd = action.endsWith("end"), selecting = action.startsWith("select_"))
            }
            "arrow_left", "arrow_right", "select_arrow_left", "select_arrow_right" -> editCursor {
                editorCursor.move(it, if (action.endsWith("left")) -1 else 1, action.startsWith("select_"))
            }
            "line_start", "line_end", "select_line_start", "select_line_end" -> editCursor {
                editorCursor.moveToLineBoundary(it, toEnd = action.endsWith("end"), selecting = action.startsWith("select_"),
                    lines = internalEditorLines())
            }
            "arrow_up", "arrow_down", "select_arrow_up", "select_arrow_down" -> editCursor {
                editorCursor.moveLine(it, if (action.endsWith("up")) -1 else 1, action.startsWith("select_"), editorIsMultiLine(),
                    internalEditorLines())
            }
        }
    }

    /** 见 [TerminalEditor.editsLikeTextBox]。全选、开始选择时记一行（只记应用包名、输入类型和走了哪条路），真机核对用。 */
    private fun selectsInTerminalTypedTextBox(action: String): Boolean {
        val connection = service.currentInputConnection ?: return false
        val info = service.currentInputEditorInfo ?: return false
        val textBox = TerminalEditor.editsLikeTextBox(action, info.inputType, connection)
        // 真机核对用：选择、全选在这类框里走了哪条路（读不出文字的照旧按终端，什么都不发）。
        if (action == "select_all" || action == "select_begin")
            FileLogger.w(XimeInputMethodService.TAG, "Terminal-type editor ${info.packageName} " +
                "type=0x${Integer.toHexString(info.inputType)}: $action ${if (textBox) "as text box" else "unreadable, as terminal"}")
        return textBox
    }

    /**
     * 键盘自己的输入框（剪贴板编辑、新增固定、剪贴板搜索）：上下、行首行尾按它自己的排版设选区。
     * 它们在没有窗口焦点的键盘窗口/悬浮窗里，发过去的方向键会被系统丢掉；应用的输入框为 null，照旧。
     */
    private fun internalEditorLines(): EditorCursor.VisualLines? =
        service.uiState.value.inputTarget.takeIf { it.isInternal }?.editText()?.let(::InternalEditorLines)

    /** 只有声明多行的文本框才交给宿主按视觉行移动；单行框里宿主的上下键可能移走焦点。 */
    private fun editorIsMultiLine(): Boolean {
        val target = service.uiState.value.inputTarget
        val type = if (target.isInternal) target.editText()?.inputType else service.currentInputEditorInfo?.inputType
        return type != null && type and android.text.InputType.TYPE_MASK_CLASS == android.text.InputType.TYPE_CLASS_TEXT &&
            type and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
    }

    internal fun applyPageSizeSetting(schemaId: String) {
        val userPageSize = SettingsPreferences.getPageSize(service)
        if (userPageSize > 0) {
            service.rimeEngine.setPageSize(schemaId, userPageSize)
        }
    }

    /** 手写已移除：菜单里的手写入口已删，这里保留空实现给旧调用点。 */
    internal fun toggleHandwriting() {
    }

    /**
     * [stayInHandwriting]：手写开着时换方案，新语言能手写就留在手写（换语言的老规矩）；
     * 从布局选择里点了布局时为 false，回到所选键盘（平板复现：手写时点 26 键仍停在手写）。
     * [quiet]：设置页已经说了换成什么（[com.kingzcheung.xime.settings.ImeSchemaRequests]），不再弹「已切换输入方案」。
     */
    internal fun switchSchema(schemaId: String, stayInHandwriting: Boolean = true, quiet: Boolean = false,
                              fromPending: Boolean = false) {
        if (service.editorInputPolicy.locksNativeInput) return
        // 切方案/语言前先定格正在组合的韩语音节，避免组合区遗留到新语言里。
        service.keyRouter.finishHangulComposition(finishSpan = true)
        // 等着换的方案还没好，用户又点了别的：不等了，「正在准备」跟着去掉。
        if (!fromPending && pendingSchema != null && pendingSchema != schemaId) clearPending()
        if (schemaId == com.kingzcheung.xime.settings.InputModes.ENGLISH) {
            service.keyRouter.postRimeJob {
                // 点的是「英文 · 直接输入」：记下这个选择，之后语言键切英文也用直接输入（不是单词方案）。
                if (!service.editorInputPolicy.scoped) InputModes.selectProfile(service, InputModes.ENGLISH, InputLanguage.ENGLISH)
                if (!service.rimeEngine.isAsciiMode() && !switchInputMethod(targetLanguage = InputLanguage.ENGLISH,
                        englishProfile = InputModes.ENGLISH)) return@postRimeJob
                val engineSchema = service.rimeEngine.getCurrentSchema()
                service.editorInputPolicy.choose(true, engineSchema)
                service.sessionController.persistSchemaOption("ascii_mode", true)
                withContext(Dispatchers.Main) {
                    val keepHandwriting = stayInHandwriting && handwritingOpen()
                        service.keyboardViewModel.discardTemporaryHandwriting()
                    service.keyboardViewModel.asciiStateMachine.reset()
                    service.keyboardViewModel.switchMain(com.kingzcheung.xime.keyboard.MainType.FULL)
                    service.keyboardViewModel.dispatch(com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction.AsciiModeChanged(true, engineSchema))
                    reopenHandwriting(keepHandwriting, InputLanguage.ENGLISH)
                    if (engineSchema.isNotEmpty() && !service.editorInputPolicy.scoped) SettingsPreferences.setCurrentSchema(service, engineSchema,
                        com.kingzcheung.xime.settings.InputModes.languageOf(engineSchema, service.uiState.value.schemas))
                    service.uiState.value = service.uiState.value.copy(isAsciiMode = true)
                    service.sessionController.updateSchemaName()
                }
            }
            return
        }
        if (com.kingzcheung.xime.settings.InputModes.languageOf(schemaId, service.uiState.value.schemas) !in
            com.kingzcheung.xime.settings.LanguagePreferences.enabled(service)) return
        // 部署还在跑：切换会卡在引擎锁上，等部署完才动，中间什么都不显示（11-23 平板实测点了 18 秒才换、没转圈）。
        // 先转圈等着，部署完自动换上。
        if (com.kingzcheung.xime.rime.SchemaChangeApplier.applying.value || service.rimeEngine.isMaintaining()) {
            holdUntilPrepared(schemaId)
            return
        }
        // 显式选择语言方案与普通按键串行，成功后一次性更新引擎、页面和模式记忆。
        service.keyRouter.postRimeJob {
            try {
                val targetLanguage = InputModes.languageOf(schemaId, service.uiState.value.schemas)
                if (targetLanguage !in LanguagePreferences.enabled(service)) return@postRimeJob
                // 长按语言列表换语言：和语言键一样先结束没打完的拼音，不留在新键盘的候选栏里（12-07 平板：
                // 中文打着 bu ga 选德语，德语键盘上方还挂着「不尴 不大」；越南语的 qweas 带回了中文 14 键）。
                // 同一语言里换布局不动。
                if (targetLanguage != currentLanguage() && !finishInputBeforeLanguageChange()) return@postRimeJob
                val englishSource = if (targetLanguage == InputLanguage.ENGLISH)
                    service.uiState.value.nativeKeyboardLayout() else null
                applyPageSizeSetting(schemaId)
                if (!service.rimeEngine.switchSchema(schemaId)) {
                    // 刚打开的方案还在部署（引擎在编译）：不是失败，记下来，好了自动换上。
                    val preparing = service.rimeEngine.isMaintaining() ||
                        com.kingzcheung.xime.rime.SchemaChangeApplier.applying.value
                    withContext(Dispatchers.Main) {
                        when {
                            preparing -> holdUntilPrepared(schemaId)
                            fromPending -> failPending(schemaId, RimeConfigHelper.deploymentProblem(service)
                                .ifEmpty { "方案尚未生效" } + "。若问题仍然存在，请在「已安装的方案」中点击「重新部署(修复)」")
                            else -> Toast.makeText(service, "方案尚未生效，请稍后重试。若问题仍然存在，请在「已安装的方案」中点击「重新部署(修复)」",
                                Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@postRimeJob
                }
                // 英文是独立入口；选中中文/日语方案必须退出此前遗留的 ASCII 模式。
                service.rimeEngine.setOption("ascii_mode", false)
                service.editorInputPolicy.choose(false, schemaId)
                service.sessionController.persistSchemaOption("ascii_mode", false)
                // 同 switchInputMethod：长按语言列表从英文选别的语言时，名字和退出英文同一帧换上，不闪旧方案名。
                val switchedName = SchemaManager.getSchemaDisplayName(service, schemaId) ?: schemaId
                withContext(Dispatchers.Main) {
                    // 换上了（等着的那个，或者用户改点了别的能用的方案）：去掉「正在准备」。
                    clearPending()
                    val keepHandwriting = stayInHandwriting && handwritingOpen()
                        val model = service.keyboardViewModel
                    model.discardTemporaryHandwriting()
                    model.asciiStateMachine.reset()
                    if (!service.editorInputPolicy.scoped) SettingsPreferences.setCurrentSchema(service, schemaId,
                        com.kingzcheung.xime.settings.InputModes.languageOf(schemaId, service.uiState.value.schemas))
                    service.uiState.value.schemas.firstOrNull { it.schemaId == schemaId && !service.editorInputPolicy.scoped }?.let {
                        com.kingzcheung.xime.settings.InputModes.selectProfile(service, it)
                    }
                    service.uiState.value = service.uiState.value.copy(isAsciiMode = false, currentSchemaId = schemaId,
                        englishWordSourceLayout = englishSource,
                        schemaName = switchedName)
                    model.switchMain(com.kingzcheung.xime.keyboard.MainType.FULL)
                    model.dispatch(com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction.AsciiModeChanged(false, schemaId))
                    reopenHandwriting(keepHandwriting, targetLanguage)
                    service.sessionController.updateSchemaName()
                    service.updateUI()
                    if (!quiet) Toast.makeText(service, "已切换输入方案", Toast.LENGTH_SHORT).show()
                }
                // 显示状态同步后再回写标点宽度：此处 uiState 可能还残留英文态，
                // 显式 asciiMode=false，保证中文/日文方案按用户选择输出标点。
                service.sessionController.applyPunctuationWidth(asciiMode = false)
                service.sessionController.applyCandidateOptions()
            } catch (e: Exception) {
                FileLogger.e(XimeInputMethodService.TAG, "Failed to switch schema", e)
            }
        }
    }
    
    /**
     * 点了还在部署的方案（刚打开，引擎正在编译它）：记下来，部署完自动换上。等的时候键盘上方一行「正在准备…」带转圈，
     * 当前键盘不盖住；部署失败或等太久就明说（用户 11-23：点了切换没反应，十几秒后才换过去，也不知道成没成）。
     * 只在主线程读写。
     */
    private var pendingSchema: String? = null
    private var pendingRevision = 0L
    private var pendingTimeout: kotlinx.coroutines.Job? = null

    private fun schemeName(schemaId: String) = SchemaManager.getSchemaDisplayName(service, schemaId) ?: schemaId

    private fun deploymentRevision(): Long =
        SettingsPreferences.getPrefsPublic(service).getLong(RimeConfigHelper.DEPLOYMENT_REVISION, 0L)

    private fun holdUntilPrepared(schemaId: String) {
        if (pendingSchema != schemaId) pendingRevision = deploymentRevision()
        pendingSchema = schemaId
        FileLogger.w(XimeInputMethodService.TAG, "switchSchema($schemaId) waits for deployment")
        service.uiState.value = service.uiState.value.copy(schemePreparing = schemeName(schemaId))
        pendingTimeout?.cancel()
        pendingTimeout = service.serviceScope.launch {
            // 不只等「方案应用完」和「键盘重新准备好」这两个通知：改模糊音、自定义布局是在输入队列里直接部署的，
            // 两个通知都不发，以前要等满 3 分钟才报没换上（11-25 用户：改完模糊音点中文 26 键，一直「正在准备」）。
            // 部署停了、键盘也能打字了就换。
            val deadline = android.os.SystemClock.uptimeMillis() + PENDING_SWITCH_LIMIT_MS
            while (pendingSchema == schemaId && android.os.SystemClock.uptimeMillis() < deadline) {
                kotlinx.coroutines.delay(PENDING_POLL_MS)
                if (pendingSchema == schemaId && pendingCanResume(com.kingzcheung.xime.rime.SchemaChangeApplier.applying.value,
                        service.rimeEngine.isMaintaining(), service.uiState.value.isDeploying,
                        service.inputReadiness.ticket() != null)) {
                    resumePendingSwitch()
                    return@launch
                }
            }
            if (pendingSchema == schemaId) failPending(schemaId, "准备了 3 分钟还没好，稍后再点一次")
        }
    }

    private fun clearPending() {
        pendingSchema = null
        pendingTimeout?.cancel()
        pendingTimeout = null
        if (service.uiState.value.schemePreparing != null) service.uiState.value = service.uiState.value.copy(schemePreparing = null)
    }

    /** 「正在准备」里点了「先不换」。 */
    internal fun cancelPendingSwitch() {
        pendingSchema?.let { FileLogger.w(XimeInputMethodService.TAG, "pending switch to $it cancelled by user") }
        clearPending()
    }

    private fun failPending(schemaId: String, reason: String) {
        clearPending()
        FileLogger.w(XimeInputMethodService.TAG, "pending switch to $schemaId failed: $reason")
        Toast.makeText(service, "无法切换到「${schemeName(schemaId)}」：$reason", Toast.LENGTH_LONG).show()
    }

    /** 部署完、键盘重新准备好（[XimeInputMethodService.initRimeEngine] 末尾）：有等着的方案就换上。 */
    internal fun resumePendingSwitch() {
        val id = pendingSchema ?: return
        clearPending()
        if (service.uiState.value.currentSchemaId == id && !service.uiState.value.isAsciiMode) return
        switchSchema(id, stayInHandwriting = false, fromPending = true)
    }

    /**
     * 一次方案部署做完（[com.kingzcheung.xime.rime.SchemaChangeApplier.finished]）。失败：等着的方案换不上，说原因。
     * 成功且没有叫键盘重新准备（部署版本号没变）：现在就换；变了的话等键盘准备好再换，免得和它抢着选方案。
     */
    internal fun deploymentFinished(usable: Boolean) {
        val id = pendingSchema ?: return
        if (!usable) failPending(id, RimeConfigHelper.deploymentProblem(service).ifEmpty { "部署没成功" } +
            "；可到「已安装的方案」点「重新部署(修复)」")
        else if (deploymentRevision() == pendingRevision && service.inputReadiness.ticket() != null) resumePendingSwitch()
    }

    private fun downloadSchema(schemaId: String) {
        service.serviceScope.launch(Dispatchers.IO) {
            service.notifyDeploymentStatus(true, "正在下载 $schemaId...")
            
            val success = SchemaConfigHelper.downloadSchema(service, schemaId)
            
            withContext(Dispatchers.Main) {
                if (success) {
                    // 下载好的方案自动编译进去（#340），不用再去设置里点。
                    com.kingzcheung.xime.rime.SchemaChangeApplier.request(service)
                    Toast.makeText(service, "$schemaId 下载成功，正在应用", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(service, "$schemaId 下载失败", Toast.LENGTH_SHORT).show()
                }
                service.notifyDeploymentStatus(false, "")
            }
        }
    }
    
    private fun updateKeyboardHeightPreview(heightDp: Int) {
        service.keyboardContainer.updateHeight(heightDp)
    }
    
    internal fun setKeyboardHeight(heightDp: Int) {
        val isLandscape = service.resources.configuration.screenWidthDp > service.resources.configuration.screenHeightDp
        SettingsPreferences.setKeyboardHeightDp(service, heightDp, isLandscape)
        service.uiState.value = service.uiState.value.copy(keyboardHeightDp = heightDp)
        Toast.makeText(service, "键盘高度已调整", Toast.LENGTH_SHORT).show()
    }

    internal fun toggleFloatingMode(enabled: Boolean, navBarDp: Int = 0, persist: Boolean = true) {
        service.restoreKeyboardDisplayMode(enabled, navBarDp, persist)
    }

    private companion object {
        /** 等部署最多这么久；首次编译大词库也就一两分钟。 */
        const val PENDING_SWITCH_LIMIT_MS = 180_000L
        /** 等着的方案多久看一次部署停了没有。 */
        const val PENDING_POLL_MS = 300L
    }
}

/**
 * 点了还在部署的方案、等着换上时：没有方案在应用、引擎没在编译、键盘不在重新准备、按键能进队列，就可以换了。
 * 不管这次部署是谁发起的（方案启停、模糊音、自定义布局、重新部署）。
 */
internal fun pendingCanResume(applying: Boolean, maintaining: Boolean, deploying: Boolean, inputReady: Boolean): Boolean =
    !applying && !maintaining && !deploying && inputReady
