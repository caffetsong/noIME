package com.kingzcheung.xime.service

import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.settings.EnglishSchemes
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.LanguagePreferences
import com.kingzcheung.xime.settings.LeaveEnglishOnOpen
import com.kingzcheung.xime.settings.OrientationLayouts
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.isHandwritingSchema
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keep focus callbacks responsive and serialize dictionary work with subsequent typing. */
internal class EditorInputPreparation(private val service: XimeInputMethodService) {
    fun schedule(restarting: Boolean, numberEditor: Boolean) {
        if (!RimeEngine.isInitialized() || service.uiState.value.isDeploying) return
        service.keyRouter.postRimeJob {
            val owner = InputCommandOwner.requireOwner()
            val engine = service.rimeEngine
            if (engine.isMaintaining()) return@postRimeJob
            val startedAt = android.os.SystemClock.uptimeMillis()
            val available = engine.getAvailableSchemas().toList()
            val schemasAt = android.os.SystemClock.uptimeMillis()
            val saved = SettingsPreferences.getCurrentSchema(service)
            // 横竖屏分开记布局：这个方向记的条目（横屏 26 键、竖屏九键），关着时就是 saved。
            val stored = if (service.editorInputPolicy.scoped) saved
                else OrientationLayouts.prepared(service, saved, InputModes.available(service.uiState.value.schemas))
            val selectable = selectableWithStored(stored, available, { SchemaManager.getEnabledSchemas(service) },
                ::isHandwritingSchema) { SchemaManager.isSchemaCompiled(service, it) }
            val policy = service.editorInputPolicy
            var target = policy.schemaOverride ?: LanguagePreferences.nativeSchema(stored, selectable, LanguagePreferences.enabled(service))
            if ((policy.directInput || policy.trialTypesLetters) && isHandwritingSchema(target)) {
                target = engine.getCurrentSchema().takeIf { it in available } ?: available.firstOrNull() ?: return@postRimeJob
            }
            var missingHandwriting = false
            if (isHandwritingSchema(target)) {
                com.kingzcheung.xime.model.ModelStorage.migrateLegacyForModel(service, "ochwpro")
                val directory = com.kingzcheung.xime.model.ModelStorage.getModelDir(service, "ochwpro")
                missingHandwriting = !java.io.File(directory, "ochwpro.onnx").isFile ||
                    !java.io.File(directory, "char_index.json").isFile
                if (missingHandwriting) target = available.firstOrNull() ?: return@postRimeJob
            }
            val handwriting = isHandwritingSchema(target)
            if (!handwriting && target !in available && !SchemaManager.isSchemaCompiled(service, target)) {
                target = available.firstOrNull() ?: return@postRimeJob
            }
            val current = engine.getCurrentSchema()
            // 浮条下用实体键盘打字：他选的是九键、14 键这类合并键布局时，引擎直接用同方案的 26 键方案，
            // 不先换回合并键再在第一个字母上换过来（他 12-17）。存的设置仍是 target。
            val letterTarget = if (handwriting || policy.scoped || !service.hardwareLetterSchema.active()) null
                else service.hardwareLetterSchema.letterSchemaFor(target, available)
            val nativeTarget = letterTarget ?: if (handwriting) current else target
            val shownTarget = letterTarget ?: target
            if (nativeTarget.isEmpty()) return@postRimeJob
            val checkedAt = android.os.SystemClock.uptimeMillis()
            service.schemaController.applyPageSizeSetting(nativeTarget)
            val pageSizeAt = android.os.SystemClock.uptimeMillis()
            if (!prepareEditorEngine(current, nativeTarget, engine::switchSchema,
                    { engine.clearQueuedComposition(); engine.clearQueuedT9Composition() },
                    service.sessionController::restorePersistedSchemaOptions)) {
                FileLogger.w("InputLifecycle", "Editor preparation failed: schema unavailable")
                return@postRimeJob
            }
            service.hardwareLetterSchema.noteEditorPrepared(target, shownTarget)
            // 慢的时候（≥100 ms）记下每段多久，正式包也写：12-04 平板每换一次应用这里 150–340 ms，要知道花在哪。
            val doneAt = android.os.SystemClock.uptimeMillis()
            if (doneAt - startedAt >= 100) FileLogger.w("InputLifecycle", "editor preparation ms: schemas=${schemasAt - startedAt} " +
                "checks=${checkedAt - schemasAt} pageSize=${pageSizeAt - checkedAt} engine=${doneAt - pageSizeAt} " +
                "switched=${current != nativeTarget} total=${doneAt - startedAt}")
            // #404「打开键盘时退出英文」（默认关）：进新输入框时从英文切回方案自己的语言，和按语言键切回去一样写回。
            if (!handwriting && LeaveEnglishOnOpen.applies(LeaveEnglishOnOpen.enabled(service), restarting, policy.scoped,
                    policy.engineAsciiOverride(), engine.isAsciiMode(),
                    InputLanguage.forSchema(nativeTarget) in LanguagePreferences.enabled(service))) {
                engine.setOption("ascii_mode", false)
                service.sessionController.applyPunctuationWidth(false)
                service.sessionController.persistSchemaOption("ascii_mode", false)
            }
            val ascii = engine.isAsciiMode()
            // 号码框空着时给号码短语（见 ImeKeyRouter.offerEmptyFieldPhrases）：短语表在这里读，不在主线程。
            val fieldPhrases = if (policy.directInput && policy.field.kind in setOf(EditorFieldPolicy.Kind.PHONE,
                    EditorFieldPolicy.Kind.NUMBER) && DigitPhrases.isEnabled(service)) DigitPhrases.fieldPhrases(service)
                else emptyList()
            withContext(Dispatchers.Main) {
                owner.requireCurrent(service.inputReadiness, service.uiState.value.inputSessionId)
                if (target != saved && !policy.scoped) SettingsPreferences.setCurrentSchema(service, target)
                // 换了方向的条目时，该语言的选中条目也跟着换，语言键切回来、菜单里打勾的都是它。
                if (stored != saved && target == stored && !policy.scoped) InputModes.selectProfile(service, target,
                    InputModes.languageOf(target, service.uiState.value.schemas))
                // 字母排列（双拼、码表、英文的 QWJRTK、Colemak、自己排的布局）也换成这个方向记的那个（用户 11-20）。
                if (!policy.scoped) com.kingzcheung.xime.settings.LetterLayouts.restoreForOrientation(service)
                val refreshName = service.uiState.value.currentSchemaId != shownTarget || service.uiState.value.schemas.isEmpty() ||
                    service.schemaNameStale
                service.schemaNameStale = false
                service.uiState.value = service.uiState.value.copy(currentSchemaId = shownTarget, isAsciiMode = ascii)
                if (policy.scoped && !handwriting) {
                    service.keyboardViewModel.discardTemporaryHandwriting()
                    service.keyboardViewModel.switchMain(com.kingzcheung.xime.keyboard.MainType.FULL)
                }
                service.keyboardViewModel.applyPreparedEditorKeyboard(ascii, shownTarget, handwriting,
                    restarting && !policy.scoped, SettingsPreferences.isAutoNumberKeyboardEnabled(service).let { auto ->
                        policy.field.wantsNumberPanel(auto) || numberEditor && auto },
                    // 「记住上次停在的数字/符号页」：准备完复位键盘时回到这个应用上次停的那页（输入框要数字键盘时照输入框）。
                    remembered = service.rememberedKeyboardPage())
                service.keyboardViewModel.synchronizeInputSession(service.uiState.value.inputSessionId,
                    service.uiState.value.t9ResetSignal, ascii, shownTarget)
                // 同一个框收起再弹出、收着时宿主重开了这个框：上面复位了键盘，收起时停的页和大写锁定再放回来（KeepStateOnHide）。
                service.restoreKeptKeyboardAfterPreparation()
                policy.completePreparation(ascii, target)
                if (refreshName) service.sessionController.updateSchemaName()
                else service.sessionController.refreshSchemaSwitches()
                service.keyRouter.offerEmptyFieldPhrases(fieldPhrases)
                if (missingHandwriting) android.widget.Toast.makeText(service, "请先下载手写模型", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * #404 键盘弹出时从英文回到进英文之前的语言，和按语言键切回去走同一条路（ascii 英文、英文单词方案都管）。
     * 进框那一次已经切过就什么也不做；排在 [schedule] 之后，同一个引擎队列里先后执行。
     */
    fun leaveEnglishOnShow(restarting: Boolean) {
        if (!RimeEngine.isInitialized() || service.uiState.value.isDeploying) return
        if (!LeaveEnglishOnOpen.enabled(service) || restarting) return
        service.keyRouter.postRimeJob(kind = "leave-english") {
            val engine = service.rimeEngine
            if (engine.isMaintaining()) return@postRimeJob
            val policy = service.editorInputPolicy
            val english = engine.isAsciiMode() ||
                EnglishSchemes.isEnglishSchema(engine.getCurrentSchema(), service.uiState.value.schemas)
            if (!LeaveEnglishOnOpen.appliesOnShow(true, restarting, policy.scoped, policy.engineAsciiOverride(), english)) return@postRimeJob
            if (!service.schemaController.switchInputMethod())
                FileLogger.w("InputLifecycle", "leave English on show: switch refused")
        }
    }
}

/** onStartInput 时算好的两个参数，键盘真弹出来（onStartInputView）时交给 [EditorInputPreparation.schedule]。 */
internal data class PendingEditorPreparation(val restarting: Boolean, val numberEditor: Boolean)
