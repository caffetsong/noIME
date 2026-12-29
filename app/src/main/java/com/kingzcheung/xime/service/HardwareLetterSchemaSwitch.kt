package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.DoublePinyinSchemes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 接着实体键盘、屏幕上只剩浮条时，把引擎从合并键方案（九键、14/17/18 键）换成同方案的 26 键方案，
 * 屏幕键盘放出来时换回他选的那个（他 12-17，规则见 [HardwareLetterSchema]）。
 *
 * - 存的设置不写：只换引擎和界面上的当前方案，不调 SettingsPreferences.setCurrentSchema、不改各语言选中的条目。
 * - 正在打的编码不丢：引擎里还有编码时不换，等这一段打完（下一个字母键再看）。
 * - 不每键部署：只在当前布局是合并键时才排一个任务；换过去以后当前方案就是 26 键，后面的键不再排。
 *   要换的方案必须已经在引擎里部署好（[HardwareLetterSchema.choose] 的 deployed），切换不会触发部署。
 */
internal class HardwareLetterSchemaSwitch(private val service: XimeInputMethodService) {
    /** 换之前他选的方案 → 实体键盘临时用的方案。只在按键队列里读写。 */
    @Volatile private var swap: Pair<String, String>? = null

    /** 实体键盘现在是不是在浮条下打字（屏幕键盘没放出来）。 */
    fun active(): Boolean = service.hasHardwareKeyboard && service.uiState.value.isCompact

    /** 给 [schemaId] 找实体键盘用的方案；不用换时 null。在按键队列里调用（读引擎的方案列表）。 */
    fun letterSchemaFor(schemaId: String, deployed: Collection<String>): String? = HardwareLetterSchema.choose(
        schemaId,
        profileOf = { InputProfiles.current(it) },
        baseOf = { id -> DoublePinyinSchemes.baseId(id).takeIf { it != id } ?: DoublePinyinSchemes.importedLayoutBase(id) },
        deployed = deployed,
        enabled = service.uiState.value.schemas.map { it.schemaId },
    )

    /** 要写进设置的方案：引擎正用着实体键盘的临时方案时，写回他选的那个。 */
    fun chosenFor(engineSchema: String): String = swap?.takeIf { it.second == engineSchema }?.first ?: engineSchema

    /** 进输入框准备引擎时（EditorInputPreparation）已经换好了：记下来，屏幕键盘放出来时换回。 */
    fun noteEditorPrepared(chosen: String, engine: String) {
        swap = if (chosen != engine) chosen to engine else null
    }

    /**
     * 实体键盘按下字母时（主线程）：当前是合并键布局就排一个换方案的任务，排在这个字母前面，字母进的就是 26 键方案。
     * 26 键方案、英文、浮条没开时什么都不做。
     */
    fun ensureForHardwareLetter() {
        if (!active()) return
        val state = service.uiState.value
        if (state.isAsciiMode || !HardwareLetterSchema.needsLetterSchema(state.inputProfile)) return
        service.keyRouter.postRimeJob(kind = "hardware-schema") {
            val engine = service.rimeEngine
            if (engine.isMaintaining() || com.kingzcheung.xime.rime.SchemaChangeApplier.applying.value) return@postRimeJob
            if (engine.isAsciiMode() || composing()) return@postRimeJob
            val current = engine.getCurrentSchema()
            val target = letterSchemaFor(current, engine.getAvailableSchemas().toList()) ?: return@postRimeJob
            if (!switchEngine(current, target, ascii = false)) return@postRimeJob
            swap = (swap?.takeIf { it.second == current }?.first ?: current) to target
            FileLogger.w("HardwareSchema", "hardware letters use $target instead of $current")
        }
    }

    /** 屏幕键盘放出来了（浮条展开、拔了键盘）：换回他选的方案。正在打着字就先不换，下个输入框准备时会按他选的来。 */
    fun restoreForScreenKeyboard() {
        if (swap == null) return
        service.keyRouter.postRimeJob(kind = "hardware-schema") {
            val (chosen, temporary) = swap ?: return@postRimeJob
            val engine = service.rimeEngine
            if (engine.isMaintaining() || com.kingzcheung.xime.rime.SchemaChangeApplier.applying.value) return@postRimeJob
            if (engine.getCurrentSchema() != temporary) { swap = null; return@postRimeJob }
            if (composing()) return@postRimeJob
            if (!switchEngine(temporary, chosen, ascii = engine.isAsciiMode())) return@postRimeJob
            swap = null
            FileLogger.w("HardwareSchema", "screen keyboard back to $chosen")
        }
    }

    private fun composing(): Boolean =
        service.rimeEngine.readQueuedInput()?.isNotEmpty() == true || service.t9PartialSegments.isNotEmpty()

    /** 和 ImeSchemaController.switchSchema 同样换引擎、同步界面，但不写存的设置、不弹提示。 */
    private suspend fun switchEngine(from: String, to: String, ascii: Boolean): Boolean {
        val engine = service.rimeEngine
        service.schemaController.applyPageSizeSetting(to)
        if (!engine.switchSchema(to)) {
            FileLogger.w("HardwareSchema", "switch to $to failed, staying on $from")
            return false
        }
        engine.clearQueuedComposition()
        engine.clearQueuedT9Composition()
        engine.setOption("ascii_mode", ascii)
        service.sessionController.applyPunctuationWidth(asciiMode = ascii)
        service.sessionController.applyCandidateOptions()
        withContext(Dispatchers.Main) {
            service.uiState.value = service.uiState.value.copy(currentSchemaId = to, isAsciiMode = ascii)
            service.keyboardViewModel.dispatch(
                com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction.AsciiModeChanged(ascii, to))
            service.sessionController.updateSchemaName()
        }
        return true
    }
}
