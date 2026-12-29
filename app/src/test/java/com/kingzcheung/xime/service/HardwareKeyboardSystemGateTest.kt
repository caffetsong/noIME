package com.kingzcheung.xime.service

import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.compose.runtime.mutableStateOf
import com.kingzcheung.xime.rime.AuxCodeSession
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.EngineProfile
import com.kingzcheung.xime.settings.HardwareCandidateMode
import com.kingzcheung.xime.settings.HardwareKeyboardOptions
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.InputScheme
import com.kingzcheung.xime.ui.keyboard.DEFAULT_HARDWARE_CANDIDATE_POSITION
import com.kingzcheung.xime.ui.keyboard.HardwareCandidateExclusion
import com.kingzcheung.xime.ui.keyboard.HardwareCandidatePosition
import com.kingzcheung.xime.ui.keyboard.HardwareToolbarPosition
import com.kingzcheung.xime.ui.keyboard.hardwareCandidateModePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * 物理键盘完整交互体系发版阻断测试（P0 / P1）：
 * 1. 开启触屏「数字键直接打声调」后，物理键盘 0–9 在未引导组词态下绝不拦截选词，仅在显式辅助码引导态下输入声调；
 * 2. 实际生效的辅助码/声调状态（如 `辅 ˉ`、`辅 ld`）在所有编码显示位置下均可见；
 * 3. 快速打字母后立即按数字不丢字不误选，Tab / Shift+Tab 切换候选不意外上屏或清空，Esc 在空闲/组词/联想三态行为严格区分；
 * 4. Shift+Delete / Shift+Backspace 删词与动态长句明确反馈，保留当前编码；
 * 5. 候选窗口四种模式（跟随光标、固定底部、自由浮窗、固定顶部）与工具栏位置彻底解耦，组词与联想默认共用同一候选窗。
 */
class HardwareKeyboardSystemGateTest {

    private val pinyinProfile = InputProfile(
        InputLanguage.CHINESE,
        InputScheme.PINYIN,
        InputLayout.QWERTY,
        EngineProfile.Rime("rime_ice"),
    )
    private val flypyProfile = InputProfile(
        InputLanguage.CHINESE,
        InputScheme.DOUBLE_PINYIN,
        InputLayout.QWERTY,
        EngineProfile.Rime(DoublePinyinScheme.FLYPY.id),
    )

    @Test
    fun `P0 touch tone digits setting never hijacks unguided physical keyboard number selection`() {
        val backing = mutableMapOf<String, Any?>(
            AuxCodeController.TONE_KEY to true,
            AuxCodeController.TONE_DIGITS_KEY to true,
        )
        val prefs = java.lang.reflect.Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "contains" -> backing.containsKey(args[0] as String)
                "getString" -> (backing[args[0] as String] as? String) ?: (args[1] as? String)
                "getBoolean" -> (backing[args[0] as String] as? Boolean) ?: (args[1] as Boolean)
                else -> null
            }
        } as SharedPreferences

        val service = mock<XimeInputMethodService>()
        whenever(service.getSharedPreferences(any(), any())).thenReturn(prefs)
        val uiState = mutableStateOf(InputUIState(currentSchemaId = "rime_ice"))
        val candState = mutableStateOf(
            CandidateState(
                inputText = "ceshi",
                preeditText = "ce shi",
                isComposing = true,
                candidates = listOf("测试", "侧室", "测视", "策士", "厕"),
                engineRevision = 7L,
            ),
        )
        whenever(service.uiState).thenReturn(uiState)
        whenever(service.candidateState).thenReturn(candState)

        val controller = AuxCodeController(service)
        // 未打开显式引导（open = false）：即使「数字键直接打声调」开启且正在组词，物理键盘 0–9 一律不拦截，全部交给候选选词。
        for (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            val ev = mock<KeyEvent>()
            assertFalse(
                "Unguided physical keyCode=$code must select candidates, not filter tones",
                controller.takesHardwareDigit(code, ev),
            )
        }

        // 显式开启辅助码引导态（如按了 ` 或 ; 后 open = true）：物理键盘数字键正常进入声调筛选，且修饰键组合不误接。
        controller.open = true
        for (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            val plain = mock<KeyEvent>()
            assertTrue(
                "Guided aux mode must accept physical digit keyCode=$code for tone input",
                controller.takesHardwareDigit(code, plain),
            )
            val shifted = mock<KeyEvent>().also { whenever(it.isShiftPressed).thenReturn(true) }
            assertFalse(controller.takesHardwareDigit(code, shifted))
        }
    }

    @Test
    fun `P0 active tone and shape aux labels remain visible even when normal preedit is hidden in bar`() {
        val session = AuxCodeSession()
        assertTrue(session.toggle("ceshi"))
        assertTrue(session.add('3'))
        session.autoClose()
        assertEquals("辅 ˇ", session.label())

        // 编码位置 = 显示在候选栏：同时显示拼音与辅助码状态
        assertEquals(
            "ce shi 辅 ˇ",
            composePreeditWithAuxLabel(baseCode = "ce shi", auxLabel = session.label(), showCodeInBar = true),
        )
        // 编码位置 = 显示在输入框（showCodeInBar = false）：隐藏重复拼音，但必须保留当前生效的辅助码/声调标签！
        assertEquals(
            "辅 ˇ",
            composePreeditWithAuxLabel(baseCode = "ce shi", auxLabel = session.label(), showCodeInBar = false),
        )
        assertEquals(
            "",
            composePreeditWithAuxLabel(baseCode = "ce shi", auxLabel = "", showCodeInBar = false),
        )
        assertEquals("辅 ˇ", extractTrailingAuxCodeLabel("ce shi 辅 ˇ"))
        assertEquals("辅 ld·ˋ", extractTrailingAuxCodeLabel("辅 ld·ˋ"))
        assertEquals("", extractTrailingAuxCodeLabel("ce shi"))
    }

    @Test
    fun `P0 physical keyboard key matrix covers rapid digits Tab navigation Space and three-state Escape`() {
        for (profile in listOf(pinyinProfile, flypyProfile)) {
            val nav = HardwareCandidateNavigation()
            val idle = HardwareCandidateSnapshot(1L, profile, CandidateState(), english = false)
            val composing = HardwareCandidateSnapshot(
                1L,
                profile,
                CandidateState(
                    inputText = "nihao",
                    preeditText = "ni hao",
                    isComposing = true,
                    candidates = listOf("你好", "拟好", "你号", "泥好"),
                    hasNextPage = true,
                    engineRevision = 12L,
                ),
                english = false,
            )
            val association = HardwareCandidateSnapshot(
                1L,
                profile,
                CandidateState(associationCandidates = listOf("世界", "吗", "朋友")),
                english = false,
            )

            // 1. 数字键：空闲输入数字；组词选词（与触屏点击第 N 项一致）；联想选对应联想词
            assertEquals(HardwareCandidateDecision.DefaultInput, nav.decide(HardwareCandidateKey.DIGIT, idle, false, digitIndex = 0))
            assertEquals(HardwareCandidateDecision.Confirm(2, false), nav.decide(HardwareCandidateKey.DIGIT, composing, true, digitIndex = 2))
            assertEquals(HardwareCandidateDecision.Confirm(1, true), nav.decide(HardwareCandidateKey.DIGIT, association, false, digitIndex = 1))

            // 2. 快速输入字母后立即按数字（引擎已有输入 engineHasInput=true，UI 列表尚未刷出）：绝不漏成字面数字
            assertEquals(HardwareCandidateDecision.Consume, nav.decide(HardwareCandidateKey.DIGIT, idle, engineHasInput = true, digitIndex = 0))

            // 3. 左右键 / Tab 与 Shift+Tab（pageAtBoundary=true）：组词切换高亮而不上屏或清空，Space 提交当前高亮候选；联想态空格输入普通空格
            assertEquals(HardwareCandidateDecision.Highlight(1), nav.decide(HardwareCandidateKey.RIGHT, composing, true, pageAtBoundary = true))
            assertEquals(HardwareCandidateDecision.Highlight(2), nav.decide(HardwareCandidateKey.RIGHT, composing, true, pageAtBoundary = true))
            assertEquals(HardwareCandidateDecision.Highlight(1), nav.decide(HardwareCandidateKey.LEFT, composing, true, pageAtBoundary = true))
            assertEquals(HardwareCandidateDecision.Confirm(1, false), nav.decide(HardwareCandidateKey.SPACE, composing, true))
            assertEquals(HardwareCandidateDecision.MoveCursor, physicalCandidateDecision(HardwareCandidateKey.RIGHT, association, false))
            assertEquals(HardwareCandidateDecision.LiteralSpace, physicalCandidateDecision(HardwareCandidateKey.SPACE, association, false))

            // 4. Esc 三态：空闲交给应用（Host），组词取消组词（Cancel），联想关闭联想（Cancel）
            assertEquals(HardwareCandidateDecision.Host, nav.decide(HardwareCandidateKey.CANCEL, idle, false))
            assertEquals(HardwareCandidateDecision.Cancel, nav.decide(HardwareCandidateKey.CANCEL, composing, true))
            assertEquals(HardwareCandidateDecision.Cancel, nav.decide(HardwareCandidateKey.CANCEL, association, false))
        }
    }

    @Test
    fun `P1 Shift Delete and Shift Backspace shortcut matching and dynamic sentence feedback`() {
        // Shift + Forward Delete & Shift + Backspace 均触发删词
        assertTrue(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_FORWARD_DEL, shiftPressed = true, ctrlPressed = false, altPressed = false, metaPressed = false))
        assertTrue(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_DEL, shiftPressed = true, ctrlPressed = false, altPressed = false, metaPressed = false))
        assertTrue(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_FORWARD_DEL, shiftPressed = false, ctrlPressed = true, altPressed = false, metaPressed = false))

        // 普通退格、Ctrl+Backspace、带 Alt/Meta 组合键不误触候选删除
        assertFalse(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_DEL, shiftPressed = false, ctrlPressed = false, altPressed = false, metaPressed = false))
        assertFalse(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_DEL, shiftPressed = false, ctrlPressed = true, altPressed = false, metaPressed = false))
        assertFalse(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_DEL, shiftPressed = true, ctrlPressed = false, altPressed = true, metaPressed = false))
        assertFalse(isHardwareForgetCandidateKey(KeyEvent.KEYCODE_SPACE, shiftPressed = true, ctrlPressed = false, altPressed = false, metaPressed = false))

        val router = ImeKeyRouter(mock())
        val longDynamicMsg = router.forgetMessage("测失策失策失策是", 2, sentence = true)
        assertTrue("Dynamic long sentence must provide actionable split/reselect feedback: $longDynamicMsg", "即时组句" in longDynamicMsg)
        // 是不是即时组句只看引擎（rime Sentence），不按字数：词库里的四字成语没有学习记录时不能叫「即时组句」。
        val idiomMsg = router.forgetMessage("一心一意", 2)
        assertFalse("Dictionary idiom must not be called a sentence: $idiomMsg", "即时组句" in idiomMsg)
        assertTrue(idiomMsg, "没有学习记录" in idiomMsg)
        val baseWordMsg = router.forgetMessage("测试", 2)
        assertTrue("Base dict word must provide clear feedback: $baseWordMsg", "没有学习记录" in baseWordMsg)
        // 删掉的现算整句记下来后，提示说清这串编码不再首选它、怎么恢复（12-12）。
        val blockedMsg = router.forgetMessage("测失策失策失策是", com.kingzcheung.xime.rime.FORGET_SENTENCE_BLOCKED, sentence = true)
        assertTrue(blockedMsg, "这串编码不再首选这条整句" in blockedMsg && "手选一次" in blockedMsg)
    }

    @Test
    fun `P1 candidate window modes are completely decoupled from toolbar position and DeX missing cursor falls back cleanly`() {
        // 默认开启组词候选、联想词与英文补全共用同一候选窗
        val defaults = HardwareKeyboardOptions()
        assertTrue(defaults.associationInWindow)
        assertEquals(HardwareCandidateMode.FOLLOW_CURSOR, defaults.candidateMode)

        val viewW = 1480
        val viewH = 924
        val cardW = 420
        val cardH = 56
        val margin = 12
        val gap = 8
        val userFloat = HardwareToolbarPosition(0.2f, 0.25f)

        // 工具栏在屏幕底部、顶部、右侧任意移动，不应改变独立候选窗口的位置模式（除非发生矩形碰撞才做局部避让）
        val toolbars = listOf(
            HardwareCandidateExclusion(540, 860, 940, 912), // 底部工具栏
            HardwareCandidateExclusion(900, 12, 1300, 64),  // 右上工具栏
            HardwareCandidateExclusion(1410, 300, 1468, 620), // 右侧竖条工具栏
        )

        // 1. 自由浮窗：无论工具栏移到哪里，候选窗始终稳定在用户拖放的 (0.2, 0.25)
        val freePositions = toolbars.map { tb ->
            hardwareCandidateModePosition(
                HardwareCandidateMode.FREE_FLOAT, viewW, viewH, cardW, cardH,
                anchor = HardwareCursorAnchor(800f, 700f, 802f, 730f),
                hostScreenX = 0, hostScreenY = 0, marginPx = margin, gapPx = gap,
                floatingPosition = userFloat, avoidBounds = tb,
            )
        }
        assertEquals(1, freePositions.distinct().size)
        assertTrue("Free floating card must not drop to bottom", freePositions.first().y < viewH / 2)

        // 2. 跟随光标 + 光标正常：紧跟光标，不受底部工具栏牵制到底部
        val caret = HardwareCursorAnchor(300f, 180f, 302f, 210f)
        val followWithCaret = hardwareCandidateModePosition(
            HardwareCandidateMode.FOLLOW_CURSOR, viewW, viewH, cardW, cardH,
            anchor = caret, hostScreenX = 0, hostScreenY = 0, marginPx = margin, gapPx = gap,
            floatingPosition = userFloat, avoidBounds = toolbars[0],
        )
        assertEquals(HardwareCandidatePosition(300, 218), followWithCaret)

        // 3. 跟随光标 + 三星笔记 / DeX 光标缺失或跨屏越界：回退到独立记忆浮窗位置，绝不卡死在最底部 yRange.last！
        for (missingOrCrossDisplay in listOf(null, HardwareCursorAnchor(3200f, 400f, 3202f, 430f))) {
            val fallback = hardwareCandidateModePosition(
                HardwareCandidateMode.FOLLOW_CURSOR, viewW, viewH, cardW, cardH,
                anchor = missingOrCrossDisplay, hostScreenX = 0, hostScreenY = 0, marginPx = margin, gapPx = gap,
                floatingPosition = DEFAULT_HARDWARE_CANDIDATE_POSITION, avoidBounds = null,
            )
            val bottomY = viewH - cardH - margin
            assertNotEquals("Missing DeX/Notes cursor must not stick candidate box to the very bottom", bottomY, fallback.y)
            assertTrue(fallback.y in margin until bottomY)
        }

        // 4. 固定顶部 & 固定底部：严格锚定顶边 / 底边
        val topFixed = hardwareCandidateModePosition(
            HardwareCandidateMode.FIXED_TOP, viewW, viewH, cardW, cardH,
            anchor = caret, hostScreenX = 0, hostScreenY = 0, marginPx = margin, gapPx = gap,
        )
        assertEquals(margin, topFixed.y)

        val bottomFixed = hardwareCandidateModePosition(
            HardwareCandidateMode.FIXED_BOTTOM, viewW, viewH, cardW, cardH,
            anchor = caret, hostScreenX = 0, hostScreenY = 0, marginPx = margin, gapPx = gap,
        )
        assertEquals(viewH - cardH - margin, bottomFixed.y)
    }
}
