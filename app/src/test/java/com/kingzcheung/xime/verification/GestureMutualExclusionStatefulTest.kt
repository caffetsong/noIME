package com.kingzcheung.xime.verification

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.CornerMode
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.SlideSet
import com.kingzcheung.xime.ui.keyboard.editGestures
import com.kingzcheung.xime.ui.keyboard.effectiveCornerMode
import com.kingzcheung.xime.ui.keyboard.forSlideKeyboard
import com.kingzcheung.xime.ui.keyboard.ownGestures
import com.kingzcheung.xime.ui.keyboard.toggleKeySlide
import com.kingzcheung.xime.ui.keyboard.toggleKeySlideEverywhere
import com.kingzcheung.xime.ui.keyboard.viewedAs
import com.kingzcheung.xime.ui.keyboard.withCornerMode
import com.kingzcheung.xime.ui.keyboard.withKeySlide
import com.kingzcheung.xime.ui.keyboard.withOwnGestures
import com.kingzcheung.xime.ui.keyboard.withoutOwnGestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 键上手势互斥、临时降级仅长按、退出自动恢复、跨键盘/单布局隔离与重启持久化的状态机验证。
 *
 * 覆盖注册表约束：GESTURE-001、GESTURE-002、GESTURE-003、GESTURE-004。
 * - 第一项采用「有界有限状态空间全可达 BFS 穷尽检验」（bounded_model_verified）。
 * - 第二项采用「真实 SharedPreferences 持久化 + 键盘运行副本存盘的随机长序列 Stateful Testing」（test_verified）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class GestureMutualExclusionStatefulTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun resetPrefs() {
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
    }

    private fun isVerticalOccupied(keyboard: SlideKeyboard, set: SlideSet): Boolean =
        KeySlide.GLIDE in set ||
            KeySlide.HANDWRITING in set ||
            (keyboard == SlideKeyboard.T9 && KeySlide.KEY_LETTERS in set)

    private data class SingleKeyboardState(val slides: SlideSet, val storedMode: CornerMode)

    private sealed interface SingleKeyboardAction {
        data class ToggleSlide(val slide: KeySlide, val on: Boolean) : SingleKeyboardAction
        data class SelectSingle(val slide: KeySlide) : SingleKeyboardAction
        data class SetCornerMode(val mode: CornerMode) : SingleKeyboardAction
    }

    /**
     * 第三级验证：对四类键盘各自的有限状态空间执行全可达 BFS 穷尽枚举。
     * 验证所有可达状态与所有合法转移边都满足：
     * - GESTURE-001：SlideSet 严格满足 SlideKeyboard.legal（互斥对绝不同时存在）；
     * - GESTURE-002：占用上下滑时 effectiveCornerMode == LONG_ONLY 且不修改持久化 storedMode；
     *   解除全部占满上下滑的模式后 effectiveCornerMode 严格恢复为 storedMode；
     * - GESTURE-003：单键盘操作绝不污染其余三类键盘的状态。
     */
    @Test
    fun gesture001_003_boundedExhaustiveModelCheckAllReachableStates() {
        val base = KeyboardInputPreferences()
        var totalStates = 0
        var totalTransitions = 0

        for (kb in SlideKeyboard.entries) {
            val actions = buildList {
                for (feature in kb.features) {
                    add(SingleKeyboardAction.ToggleSlide(feature, true))
                    add(SingleKeyboardAction.ToggleSlide(feature, false))
                    add(SingleKeyboardAction.SelectSingle(feature))
                }
                add(SingleKeyboardAction.SelectSingle(KeySlide.OFF))
                for (mode in CornerMode.entries) {
                    add(SingleKeyboardAction.SetCornerMode(mode))
                }
            }

            fun toPrefs(s: SingleKeyboardState): KeyboardInputPreferences =
                base.copy(keySlides = base.keySlides.set(kb, s.slides)).withCornerMode(kb, s.storedMode)

            val report = ContractProperty.exhaustiveBfs(
                invariantId = "GESTURE-001..003",
                modelName = "BoundedFSM_${kb.name}",
                initialStates = listOf(SingleKeyboardState(base.keySlides[kb], base.cornerModes[kb])),
                actionsFor = { actions },
                step = { state, action ->
                    val beforePrefs = toPrefs(state)
                    val afterPrefs = when (action) {
                        is SingleKeyboardAction.ToggleSlide -> beforePrefs.toggleKeySlide(kb, action.slide, action.on)
                        is SingleKeyboardAction.SelectSingle -> beforePrefs.withKeySlide(kb, action.slide)
                        is SingleKeyboardAction.SetCornerMode -> beforePrefs.withCornerMode(kb, action.mode)
                    }
                    // GESTURE-003：修改 kb 时，其余三类键盘的 keySlides 与 cornerModes 必须严格不动
                    for (other in SlideKeyboard.entries) {
                        if (other != kb) {
                            assertEquals("$kb 动作 $action 污染了 $other 的 keySlides", beforePrefs.keySlides[other], afterPrefs.keySlides[other])
                            assertEquals("$kb 动作 $action 污染了 $other 的 cornerModes", beforePrefs.cornerModes[other], afterPrefs.cornerModes[other])
                        }
                    }
                    SingleKeyboardState(afterPrefs.keySlides[kb], afterPrefs.cornerModes[kb])
                },
                checkState = { state, trace ->
                    assertTrue("$kb 不可合法状态 $state trace=$trace", kb.legal(state.slides))
                    // 关键互斥对显式断言
                    if (kb == SlideKeyboard.CHINESE_LETTERS) {
                        assertTrue("中文 26 键手写与滑行不得同时开启", !(KeySlide.HANDWRITING in state.slides && KeySlide.GLIDE in state.slides))
                    }
                    if (kb == SlideKeyboard.T9) {
                        assertTrue("九键拂动与滑行不得同时开启", !(KeySlide.KEY_LETTERS in state.slides && KeySlide.GLIDE in state.slides))
                    }
                    val prefs = toPrefs(state)
                    val expectedEffective = if (isVerticalOccupied(kb, state.slides)) CornerMode.LONG_ONLY else state.storedMode
                    assertEquals(
                        "$kb effectiveCornerMode 错误 state=$state trace=$trace",
                        expectedEffective,
                        prefs.effectiveCornerMode(kb),
                    )
                    // 校验 forSlideKeyboard 派生给真实键盘的配置不篡改持久化角标方式
                    val runtime = prefs.forSlideKeyboard(kb)
                    assertEquals("$kb forSlideKeyboard 篡改了持久化 cornerModes", state.storedMode, runtime.cornerModes[kb])
                },
                checkTransition = { from, action, to, trace ->
                    // GESTURE-002：任何仅操作键上手势（非 SetCornerMode）的转移，绝不得修改持久化 storedMode
                    if (action !is SingleKeyboardAction.SetCornerMode) {
                        assertEquals(
                            "$kb 动作 $action 篡改了用户持久化角标方式 trace=$trace",
                            from.storedMode,
                            to.storedMode,
                        )
                    }
                    // 明确验证退出所有占满上下滑的互斥模式后立即恢复用户原角标设置
                    if (isVerticalOccupied(kb, from.slides) && !isVerticalOccupied(kb, to.slides)) {
                        val prefs = toPrefs(to)
                        assertEquals(
                            "$kb 退出互斥模式后未恢复原角标设置 trace=$trace",
                            to.storedMode,
                            prefs.effectiveCornerMode(kb),
                        )
                    }
                },
            )
            // 确认穷尽探索达到了精确预期的有限状态总数：|legalSets(kb)| * |CornerMode|
            val allLegalCount = (0 until (1 shl kb.features.size)).count { bits ->
                val set = kb.features.filterIndexed { i, _ -> (bits and (1 shl i)) != 0 }.toSet()
                kb.legal(set)
            }
            assertEquals("$kb 应穷尽全部合法状态", allLegalCount * CornerMode.entries.size, report.statesExplored)
            totalStates += report.statesExplored
            totalTransitions += report.transitionsExplored
        }
        assertTrue("四类键盘穷尽模型检验状态总数应 > 100，实际=$totalStates, transitions=$totalTransitions", totalStates > 100)
    }

    private sealed interface GestureCmd {
        data class ToggleTypeSlide(val kb: SlideKeyboard, val slide: KeySlide, val on: Boolean) : GestureCmd
        data class SetTypeCornerMode(val kb: SlideKeyboard, val mode: CornerMode) : GestureCmd
        data class EnableOwnLayout(val kb: SlideKeyboard, val layoutKey: String) : GestureCmd
        data class EditOwnSlide(val kb: SlideKeyboard, val layoutKey: String, val slide: KeySlide, val on: Boolean) : GestureCmd
        data class EditOwnCornerMode(val kb: SlideKeyboard, val layoutKey: String, val mode: CornerMode) : GestureCmd
        data class RestoreOwnLayout(val layoutKey: String) : GestureCmd
        data class ToggleEverywhere(val slide: KeySlide, val on: Boolean) : GestureCmd
        data class SaveFromRuntimeCopyAndRestart(val schemaId: String) : GestureCmd
    }

    @Test
    fun gesture001_004_statefulRandomSequencesWithPersistenceRoundTrip() {
        val ownTargets = listOf(
            SlideKeyboard.MERGED to "zh/qwerty_14",
            SlideKeyboard.MERGED to "zh/qwerty_17",
            SlideKeyboard.MERGED to "zh/qwerty_18",
            SlideKeyboard.CHINESE_LETTERS to "zh/qwerty",
            SlideKeyboard.OTHER_LETTERS to "en/qwerty",
        )
        val runtimeSchemas = listOf("rime_ice", "pinyin_14jian", "pinyin_17jian", "pinyin_18jian", "t9_pinyin", InputModes.ENGLISH)

        ContractProperty.stateful(
            invariantId = "GESTURE-004",
            propertyName = "statefulRandomSequencesWithPersistenceRoundTrip",
            defaultSeed = 2026121914L,
            defaultSequences = 40,
            minSteps = 10,
            maxSteps = 22,
            generateStep = { r ->
                val kb = SlideKeyboard.entries[r.nextInt(SlideKeyboard.entries.size)]
                val (ownKb, ownKey) = ownTargets[r.nextInt(ownTargets.size)]
                when (r.nextInt(8)) {
                    0 -> GestureCmd.ToggleTypeSlide(kb, kb.features[r.nextInt(kb.features.size)], r.nextBoolean())
                    1 -> GestureCmd.SetTypeCornerMode(kb, CornerMode.entries[r.nextInt(CornerMode.entries.size)])
                    2 -> GestureCmd.EnableOwnLayout(ownKb, ownKey)
                    3 -> GestureCmd.EditOwnSlide(ownKb, ownKey, ownKb.features[r.nextInt(ownKb.features.size)], r.nextBoolean())
                    4 -> GestureCmd.EditOwnCornerMode(ownKb, ownKey, CornerMode.entries[r.nextInt(CornerMode.entries.size)])
                    5 -> GestureCmd.RestoreOwnLayout(ownKey)
                    6 -> {
                        val globalSlides = listOf(KeySlide.CORNER, KeySlide.CURSOR, KeySlide.STROKE, KeySlide.HANDWRITING, KeySlide.GLIDE)
                        GestureCmd.ToggleEverywhere(globalSlides[r.nextInt(globalSlides.size)], r.nextBoolean())
                    }
                    else -> GestureCmd.SaveFromRuntimeCopyAndRestart(runtimeSchemas[r.nextInt(runtimeSchemas.size)])
                }
            },
        ) { sequence ->
            SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
            var prefs = KeyboardInputPreferences()
            prefs.save(app)

            fun assertAllInvariants(stepTag: String, current: KeyboardInputPreferences) {
                for (kb in SlideKeyboard.entries) {
                    assertTrue("$stepTag $kb 非法手势集合 ${current.keySlides[kb]}", kb.legal(current.keySlides[kb]))
                    val expectedEff = if (isVerticalOccupied(kb, current.keySlides[kb])) CornerMode.LONG_ONLY else current.cornerModes[kb]
                    assertEquals("$stepTag $kb effectiveCornerMode 违背", expectedEff, current.effectiveCornerMode(kb))
                }
                for ((layoutKey, own) in current.cornerSettings.layouts) {
                    assertTrue("$stepTag 单布局 $layoutKey 非法手势集合 ${own.slides}", own.keyboard.legal(own.slides))
                    val viewed = current.viewedAs(own.keyboard, layoutKey)
                    val expectedEff = if (isVerticalOccupied(own.keyboard, own.slides)) CornerMode.LONG_ONLY else own.mode
                    assertEquals("$stepTag 单布局 $layoutKey effectiveCornerMode 违背", expectedEff, viewed.effectiveCornerMode(own.keyboard))
                }
            }

            for ((idx, cmd) in sequence.withIndex()) {
                val tag = "step=${idx + 1} cmd=$cmd"
                val prev = prefs
                prefs = when (cmd) {
                    is GestureCmd.ToggleTypeSlide -> {
                        val next = prefs.toggleKeySlide(cmd.kb, cmd.slide, cmd.on)
                        assertEquals("$tag 切换手势不得改写持久化 cornerModes", prev.cornerModes, next.cornerModes)
                        assertEquals("$tag 改大类不得改写已单独设置的布局", prev.cornerSettings.layouts, next.cornerSettings.layouts)
                        next
                    }
                    is GestureCmd.SetTypeCornerMode -> {
                        val next = prefs.withCornerMode(cmd.kb, cmd.mode)
                        assertEquals("$tag 改大类角标模式不得影响单布局", prev.cornerSettings.layouts, next.cornerSettings.layouts)
                        next
                    }
                    is GestureCmd.EnableOwnLayout -> prefs.withOwnGestures(cmd.kb, cmd.layoutKey)
                    is GestureCmd.EditOwnSlide -> {
                        val hadOwn = prefs.ownGestures(cmd.kb, cmd.layoutKey) != null
                        val next = prefs.editGestures(cmd.kb, cmd.layoutKey) { toggleKeySlide(cmd.kb, cmd.slide, cmd.on) }
                        if (hadOwn) {
                            assertEquals("$tag 改单布局手势不得影响所属大类 keySlides", prev.keySlides, next.keySlides)
                            assertEquals("$tag 改单布局手势不得改写单布局持久 mode", prev.ownGestures(cmd.kb, cmd.layoutKey)?.mode, next.ownGestures(cmd.kb, cmd.layoutKey)?.mode)
                        }
                        next
                    }
                    is GestureCmd.EditOwnCornerMode -> {
                        val hadOwn = prefs.ownGestures(cmd.kb, cmd.layoutKey) != null
                        val next = prefs.editGestures(cmd.kb, cmd.layoutKey) { withCornerMode(cmd.kb, cmd.mode) }
                        if (hadOwn) {
                            assertEquals("$tag 改单布局角标模式不得影响所属大类 cornerModes", prev.cornerModes, next.cornerModes)
                        }
                        next
                    }
                    is GestureCmd.RestoreOwnLayout -> {
                        val next = prefs.withoutOwnGestures(cmd.layoutKey)
                        assertEquals("$tag 恢复默认不得改变大类 keySlides", prev.keySlides, next.keySlides)
                        assertEquals("$tag 恢复默认不得改变大类 cornerModes", prev.cornerModes, next.cornerModes)
                        next
                    }
                    is GestureCmd.ToggleEverywhere -> {
                        val next = prefs.toggleKeySlideEverywhere(cmd.slide, cmd.on)
                        assertEquals("$tag 全局手势总开关不得改写持久化 cornerModes", prev.cornerModes, next.cornerModes)
                        for ((k, oldOwn) in prev.cornerSettings.layouts) {
                            assertEquals("$tag 全局总开关不得改写单布局 $k 持久 mode", oldOwn.mode, next.cornerSettings.layouts[k]?.mode)
                        }
                        next
                    }
                    is GestureCmd.SaveFromRuntimeCopyAndRestart -> {
                        // 模拟 KeyboardView.kt:433 真实运行时路径：切到具体键盘得到 forSlideKeyboard 运行副本，
                        // 从运行副本存盘并重新 read（重启应用）。以前要手工补 slideView=true 才不丢别的键盘的手势（CE-001，2026-12-26 修）。
                        prefs.save(app)
                        val beforeRestart = KeyboardInputPreferences.read(app)
                        val profile = InputProfiles.current(cmd.schemaId)
                        val kb = SlideKeyboard.of(profile, cmd.schemaId == InputModes.ENGLISH, mainLetterPage = true)
                        beforeRestart.forSlideKeyboard(kb, profile).save(app)
                        val afterRestart = KeyboardInputPreferences.read(app)
                        assertEquals("$tag 重启后 keySlides 丢失/漂移", beforeRestart.keySlides, afterRestart.keySlides)
                        assertEquals("$tag 重启后 cornerModes 丢失/漂移", beforeRestart.cornerModes, afterRestart.cornerModes)
                        assertEquals("$tag 重启后单布局 layouts 丢失/漂移", beforeRestart.cornerSettings.layouts, afterRestart.cornerSettings.layouts)
                        afterRestart
                    }
                }
                assertAllInvariants(tag, prefs)
            }
        }
    }
}
