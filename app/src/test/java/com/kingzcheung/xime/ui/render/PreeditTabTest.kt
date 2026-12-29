package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.CandidateBar
import com.kingzcheung.xime.ui.keyboard.CandidateBarCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidateBarState
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalPreeditLineCorrections
import com.kingzcheung.xime.ui.keyboard.LocalPreeditStripRow
import com.kingzcheung.xime.ui.keyboard.LocalSplitKeyboardGap
import com.kingzcheung.xime.ui.keyboard.SplitKeyboardGap
import com.kingzcheung.xime.ui.keyboard.PREEDIT_STRIP_ROW_DP
import com.kingzcheung.xime.ui.keyboard.preeditStripRowDp
import com.kingzcheung.xime.ui.keyboard.PreeditPopupBoundsKey
import com.kingzcheung.xime.ui.keyboard.PreeditBubbleHost
import androidx.compose.ui.unit.toRect
import com.kingzcheung.xime.ui.keyboard.LocalPreeditToneData
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 「紧贴候选上方」（11-20 他定）：拼音是贴在键盘边框正上方的小签。候选栏 44dp 和候选位置一点不动；
 * 小签在栏外、底边贴着栏顶、高 26dp 能点；首选是纠错来的时显示纠正读音；联想态没有小签。
 * 设了 CYIME_RENDER_OUT 时出图 preedit-tab*.png（Robolectric 只画主窗口，小签是单独的弹窗，图里看栏不变）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreeditTabTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun bubbleReusesWindowAcrossQuickWordsAndReleasesItWhenIdle() {
        val composing = mutableStateOf(false)
        var opened = 0
        var released = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(44.dp).testTag("bar")) {
                PreeditBubbleHost(composing.value) { hidden ->
                    DisposableEffect(Unit) {
                        opened++
                        onDispose { released++ }
                    }
                    Box(Modifier.width(80.dp).height(32.dp).testTag(if (hidden) "hidden" else "visible"))
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithTag("bar", true).assertExists()
        fun show(value: Boolean) {
            rule.runOnUiThread {
                composing.value = value
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            }
            rule.mainClock.advanceTimeBy(48)
            rule.waitForIdle()
        }
        assertEquals(0, opened)
        show(true)
        assertEquals(1, opened)
        rule.onNodeWithTag("visible", true).assertExists()
        show(false)
        assertEquals(0, released)
        rule.onNodeWithTag("hidden", true).assertExists()
        // 词和词之间停两秒（12-04：以前 500 ms 就拆，下个词首字母又要等新窗口）仍复用同一个窗口。
        rule.mainClock.advanceTimeBy(2_000)
        show(true)
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithTag("visible", true).assertExists()
        assertEquals(1, opened)
        assertEquals(0, released)
        show(false)
        rule.mainClock.advanceTimeBy(com.kingzcheung.xime.ui.keyboard.PREEDIT_WINDOW_KEEP_MS + 100)
        rule.onNodeWithTag("hidden", true).assertDoesNotExist()
        assertEquals(1, released)
        show(true)
        rule.onNodeWithTag("visible", true).assertExists()
        assertEquals(2, opened)
    }

    /** #1182：打过字、气泡窗口还留着时去编辑剪贴板：要换新的气泡窗口，不然编辑框一直压在拼音上面。 */
    @Test fun bubbleWindowOpenedBeforeTheClipboardEditorIsNotReusedUnderIt() {
        val composing = mutableStateOf(true)
        val editing = mutableStateOf<Any?>(null)
        val windows = mutableListOf<String>()
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                com.kingzcheung.xime.ui.keyboard.LocalPreeditBelowWindow provides editing.value) {
                // 编辑框在候选栏前面组合，和键盘里一样。
                if (editing.value != null) DisposableEffect(Unit) {
                    windows += "editor"
                    onDispose { windows -= "editor" }
                }
                PreeditBubbleHost(composing.value) { _ ->
                    DisposableEffect(Unit) {
                        windows += "bubble"
                        onDispose { windows -= "bubble" }
                    }
                }
            }
        }
        rule.runOnIdle { assertEquals(listOf("bubble"), windows); editing.value = 7L }
        rule.runOnIdle { assertEquals("正打着拼音时打开编辑框", listOf("editor", "bubble"), windows); editing.value = null }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        fun change(ms: Long, block: () -> Unit) {
            rule.runOnUiThread { block(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            rule.mainClock.advanceTimeBy(ms)
            rule.waitForIdle()
        }
        change(1_000) { composing.value = false }
        assertEquals("上屏后气泡窗口留着", listOf("bubble"), windows)
        change(100) { editing.value = 8L }
        assertEquals("编辑框打开，留着的旧窗口拆掉", listOf("editor"), windows)
        change(100) { composing.value = true }
        assertEquals("接着打的拼音在编辑框上面", listOf("editor", "bubble"), windows)
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val typing = CandidateBarState.ChineseCandidates(listOf("我们是好朋友", "我们", "我"),
        inputText = "womenshihaopengyou", preeditText = "wo men shi hao peng you", hasMore = true)

    @Test fun tabSitsOnTopOfTheBarAndTheBarStaysPut() {
        KeyboardThemes.initFromConfig(context)
        val state = mutableStateOf<CandidateBarState>(typing)
        val corrections = mutableStateOf(emptyMap<String, String>())
        var edits = 0
        rule.setContent {
            val palette = resolveKeyboardPalette("soft_blue", false)
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(200.dp))
                Box(Modifier.width(400.dp).height(44.dp).background(Color.White).testTag("bar")) {
                    CompositionLocalProvider(LocalKeyboardPalette provides palette,
                        LocalKeyboardInputPreferences provides KeyboardInputPreferences(preeditStyle = SettingsPreferences.PREEDIT_STYLE_LINE),
                        LocalPreeditLineCorrections provides corrections.value) {
                        CandidateBar(state = state.value,
                            visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent, palette.selectedText),
                            callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onCancelInput = {}, onShowMoreCandidates = {}),
                            onEditPreedit = { edits++ }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        val bar = rule.onNodeWithTag("bar").fetchSemanticsNode().boundsInWindow
        // 小签是单独的弹窗：它自己的 boundsInWindow 是弹窗里的坐标，用它在键盘窗口里的位置比。
        val tab = rule.onNodeWithTag("preedit-tab", true).fetchSemanticsNode().config[PreeditPopupBoundsKey].toRect()
        val word = rule.onNodeWithText("我们是好朋友", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        assertEquals("小签底边贴着栏顶", bar.top, tab.bottom, 2f)
        assertTrue("小签高 26dp，点得到", tab.height >= with(rule.density) { 26.dp.toPx() } - 1f)
        assertEquals("默认靠左、贴死键盘左边缘（11-21）", bar.left, tab.left, 1f)
        assertEquals("候选还在 44dp 栏的正中，没被挤", bar.center.y, word.center.y, with(rule.density) { 2.dp.toPx() })
        rule.onNodeWithTag("preedit-tab-text", true).assertExists()
        rule.onNodeWithTag("candidate-preedit", true).assertDoesNotExist()
        rule.onNodeWithTag("inline-preedit", true).assertDoesNotExist()
        rule.onNodeWithTag("preedit-tab", true).performClick()
        rule.runOnIdle { assertEquals("点小签打开拼音编辑", 1, edits) }

        rule.runOnIdle { corrections.value = mapOf("我们是好朋友" to "wo men shi hao pemg=peng you") }
        rule.onNodeWithTag("preedit-tab-correction", true).assertExists()
        render("preedit-tab-typing.png")

        rule.runOnIdle { state.value = CandidateBarState.AssociationOnly(listOf("的", "了", "吗"), hasMore = true) }
        rule.waitForIdle()
        rule.onNodeWithTag("preedit-tab-text", true).assertDoesNotExist()
        val association = rule.onNodeWithText("的", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        assertEquals("联想态候选也在栏正中", bar.center.y, association.center.y, with(rule.density) { 2.dp.toPx() })
        render("preedit-tab-association.png")
    }

    /** 四种样式都能选左中右（11-21）：小签、方块靠边贴死卡片边缘，顶上一行和卡片一样宽；底边都贴着栏顶。 */
    @Test fun stylesAndAlignments() {
        KeyboardThemes.initFromConfig(context)
        val prefs = mutableStateOf(KeyboardInputPreferences(preeditStyle = SettingsPreferences.PREEDIT_STYLE_LINE))
        rule.setContent {
            val palette = resolveKeyboardPalette("soft_blue", false)
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(200.dp))
                Box(Modifier.width(400.dp).height(44.dp).background(Color.White).testTag("bar")) {
                    CompositionLocalProvider(LocalKeyboardPalette provides palette,
                        LocalKeyboardInputPreferences provides prefs.value) {
                        CandidateBar(state = typing,
                            visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent, palette.selectedText),
                            callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onCancelInput = {}, onShowMoreCandidates = {}),
                            onEditPreedit = {}, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        val bar = rule.onNodeWithTag("bar").fetchSemanticsNode().boundsInWindow
        fun tab() = rule.onNodeWithTag("preedit-tab", true).fetchSemanticsNode().config[PreeditPopupBoundsKey].toRect()
        fun set(style: String, align: String) {
            rule.runOnIdle { prefs.value = KeyboardInputPreferences(preeditStyle = style, preeditAlign = align) }
            rule.waitForIdle()
        }
        val px = with(rule.density) { 2.dp.toPx() }
        set(SettingsPreferences.PREEDIT_STYLE_LINE, SettingsPreferences.PREEDIT_ALIGN_RIGHT)
        assertEquals("小签靠右贴死右边缘", bar.right, tab().right, 1f)
        assertEquals("底边贴着栏顶", bar.top, tab().bottom, 2f)
        rule.onNodeWithTag("preedit-tab-corner-fill", true).assertExists()
        set(SettingsPreferences.PREEDIT_STYLE_LINE, SettingsPreferences.PREEDIT_ALIGN_CENTER)
        assertEquals("小签居中", bar.center.x, tab().center.x, px)
        rule.onNodeWithTag("preedit-tab-corner-fill", true).assertDoesNotExist()
        set(SettingsPreferences.PREEDIT_STYLE_BLOCK, SettingsPreferences.PREEDIT_ALIGN_LEFT)
        assertEquals("方块靠左贴死左边缘", bar.left, tab().left, 1f)
        assertTrue("方块比小签高（36dp）", tab().height >= with(rule.density) { 36.dp.toPx() } - 1f)
        assertEquals("底边贴着栏顶", bar.top, tab().bottom, 2f)
        set(SettingsPreferences.PREEDIT_STYLE_STRIP, SettingsPreferences.PREEDIT_ALIGN_CENTER)
        assertEquals("顶上一行和键盘一样宽", bar.width, tab().width, 1f)
        assertEquals("顶上一行从键盘左边缘起", bar.left, tab().left, 1f)
        assertEquals("底边贴着栏顶", bar.top, tab().bottom, 2f)
        val text = rule.onNodeWithTag("preedit-tab-text", true).fetchSemanticsNode().boundsInWindow
        // 拼音在弹窗里：自己的 boundsInWindow 是弹窗里的坐标，和弹窗宽比。
        assertEquals("顶上一行里拼音居中", tab().width / 2f, text.center.x, px)
        render("preedit-strip-center.png")
    }

    /**
     * 「整行」（11-23 他：开了以后高度没变、圆角突兀、背景没延伸）：键盘留了这一行时，拼音排在候选栏上面那一行里，
     * 和候选栏同一块（没有弹窗），候选栏连这一行一共 44+26dp；不打字时这一行照样留着，高度不跳。
     */
    @Test fun stripIsARowOfTheKeyboard() {
        KeyboardThemes.initFromConfig(context)
        val state = mutableStateOf<CandidateBarState>(typing)
        val align = mutableStateOf(SettingsPreferences.PREEDIT_ALIGN_LEFT)
        var edits = 0
        rule.setContent {
            val palette = resolveKeyboardPalette("soft_blue", false)
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(200.dp))
                Box(Modifier.width(400.dp).background(Color.White).testTag("card")) {
                    CompositionLocalProvider(LocalKeyboardPalette provides palette,
                        LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                            preeditStyle = SettingsPreferences.PREEDIT_STYLE_STRIP, preeditAlign = align.value),
                        LocalPreeditStripRow provides PREEDIT_STRIP_ROW_DP.dp) {
                        CandidateBar(state = state.value,
                            visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent, palette.selectedText),
                            callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onCancelInput = {}, onShowMoreCandidates = {}),
                            onEditPreedit = { edits++ }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        val px = { dp: Float -> with(rule.density) { dp.dp.toPx() } }
        val card = rule.onNodeWithTag("card").fetchSemanticsNode().boundsInWindow
        val row = rule.onNodeWithTag("preedit-strip-row").fetchSemanticsNode().boundsInWindow
        assertEquals("候选栏连拼音行一共 70dp：键盘加高一行", px(70f), card.height, 1f)
        assertEquals("拼音行在最上面", card.top, row.top, 1f)
        assertEquals("拼音行和键盘一样宽", card.width, row.width, 1f)
        assertEquals("拼音行 26dp", px(PREEDIT_STRIP_ROW_DP.toFloat()), row.height, 1f)
        rule.onNodeWithTag("preedit-tab", true).assertDoesNotExist()
        fun text() = rule.onNodeWithTag("preedit-tab-text", true).fetchSemanticsNode().boundsInWindow
        assertTrue("拼音在这一行里（不是浮在键盘外面）", text().top >= row.top - 1f && text().bottom <= row.bottom + 1f)
        assertEquals("靠左，从候选栏留的边起", row.left + px(16f), text().left, px(2f))
        render("preedit-strip-row-left.png")
        rule.onNodeWithTag("preedit-strip").performClick()
        rule.runOnIdle { assertEquals("整行点得开拼音编辑", 1, edits) }

        rule.runOnIdle { align.value = SettingsPreferences.PREEDIT_ALIGN_RIGHT }
        rule.waitForIdle()
        assertEquals("靠右，到候选栏留的边止", row.right - px(16f), text().right, px(2f))

        rule.runOnIdle { state.value = CandidateBarState.Idle }
        rule.waitForIdle()
        assertEquals("不打字时这一行还在，键盘不跳", px(70f),
            rule.onNodeWithTag("card").fetchSemanticsNode().boundsInWindow.height, 1f)
        rule.onNodeWithTag("preedit-tab-text", true).assertDoesNotExist()
    }

    /** 留不留这一行：只有选了整行、拼音显示在候选栏、这时排得进键盘时才留。 */
    @Test fun stripRowOnlyForTheFullRowStyle() {
        val strip = KeyboardInputPreferences(preeditStyle = SettingsPreferences.PREEDIT_STYLE_STRIP)
        assertEquals(PREEDIT_STRIP_ROW_DP, preeditStripRowDp(strip, available = true))
        assertEquals("悬浮转了角度、手写全屏等排不进时不留", 0, preeditStripRowDp(strip, available = false))
        assertEquals("小标签不留", 0, preeditStripRowDp(
            KeyboardInputPreferences(preeditStyle = SettingsPreferences.PREEDIT_STYLE_LINE), available = true))
        assertEquals("气泡（默认）不留", 0, preeditStripRowDp(KeyboardInputPreferences(), available = true))
        assertEquals("关了拼音编辑栏不留", 0, preeditStripRowDp(strip.copy(showPreeditPreview = false), available = true))
    }

    /** 「拼音显示声调」（11-20）：开着时小签和气泡都按首选的读音标调；关着（没给读音表）照原样。 */
    @Test fun tonesFollowTheFirstCandidateOnTabAndBubble() {
        KeyboardThemes.initFromConfig(context)
        val asset = { path: String ->
            listOf("src/main/assets/$path", "app/src/main/assets/$path").map(::File).first { it.isFile }
        }
        val tones = com.kingzcheung.xime.rime.PinyinTones.Data(
            asset("pinyin/hanzi_pinyin.tsv").useLines(Charsets.UTF_8) { com.kingzcheung.xime.util.HanziPinyin.parse(it) }::lookup,
            asset("pinyin/tone_words.tsv").useLines(Charsets.UTF_8) { com.kingzcheung.xime.rime.PinyinTones.parseWords(it) })
        val style = mutableStateOf(SettingsPreferences.PREEDIT_STYLE_LINE)
        val toneData = mutableStateOf<com.kingzcheung.xime.rime.PinyinTones.Data?>(tones)
        val nineKey = mutableStateOf(false)
        val state = CandidateBarState.ChineseCandidates(listOf("就是这样", "就是", "就"),
            inputText = "jiushizheyang", preeditText = "jiu shi zhe yang", hasMore = true)
        rule.setContent {
            val palette = resolveKeyboardPalette("soft_blue", false)
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(200.dp))
                Box(Modifier.width(400.dp).height(44.dp).background(Color.White)) {
                    CompositionLocalProvider(LocalKeyboardPalette provides palette,
                        LocalKeyboardInputPreferences provides KeyboardInputPreferences(preeditStyle = style.value),
                        LocalPreeditToneData provides toneData.value) {
                        CandidateBar(state = if (nineKey.value) state.copy(preeditText = "jiu shi'zhe yang'") else state,
                            visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent,
                                palette.selectedText),
                            callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onCancelInput = {}, onShowMoreCandidates = {}),
                            onEditPreedit = {}, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        rule.onNodeWithTag("preedit-tab-text", true).assert(hasShown("jiù shì zhè yàng"))
        render("preedit-tab-tones.png")

        rule.runOnIdle { style.value = SettingsPreferences.PREEDIT_STYLE_BUBBLE }
        // 12-06 他定：空格是自动分割，分词号是手动分割。字母键盘的气泡也不再把自动分割换成 '。
        rule.onNodeWithTag("candidate-preedit-text", true).assert(hasShown("jiù shì zhè yàng"))

        rule.runOnIdle { nineKey.value = true }
        rule.onNodeWithTag("candidate-preedit-text", true).assert(hasShown("jiù shì'zhè yàng'"))
        rule.runOnIdle { toneData.value = null }
        rule.onNodeWithTag("candidate-preedit-text", true).assert(hasShown("jiu shi'zhe yang'"))
        rule.runOnIdle { nineKey.value = false }
        rule.onNodeWithTag("candidate-preedit-text", true).assert(hasShown("jiu shi zhe yang"))
    }

    @Test fun nineKeyBubbleRetainsAutomaticSpacesAndManualApostrophesWithEditingEnabled() {
        val reading = mutableStateOf("d'")
        rule.setContent {
            Column(Modifier.fillMaxWidth().background(Color.White).padding(16.dp)) {
                com.kingzcheung.xime.ui.keyboard.PreeditLabel(
                    reading.value, CandidateBarVisuals(Color.White, Color.Black, Color.Gray), onEdit = {}, maxLines = 2)
            }
        }
        val label = rule.onNodeWithTag("candidate-preedit-text", true)
        label.assert(hasShown("d'"))
        render("preedit-manual-end.png")
        rule.runOnIdle { reading.value = "ni hao'ma'" }
        label.assert(hasShown("ni hao'ma'"))
        render("preedit-manual-mixed.png")
    }

    /** 开启「拼音用分词号分隔」后，贴边纠错读音和拼音编辑条里的自动分割同步改画成 '，关闭恢复空格。 */
    @Test fun apostropheSeparatorUpdatesCorrectedTabAndEditorBarLive() {
        KeyboardThemes.initFromConfig(context)
        SettingsPreferences.setPreeditApostropheSeparator(context, false)
        val palette = resolveKeyboardPalette("soft_blue", false)
        val session = com.kingzcheung.xime.rime.PinyinEditSession(
            inputSessionId = 1L,
            schemaId = "rime_ice",
            expectedInput = "zheduima",
            protectedInput = "",
            protectedText = "",
            text = "zheduima",
            caret = 6,
            isT9 = false,
            automaticBreaks = listOf(3, 6),
        )
        rule.setContent {
            Column(Modifier.width(400.dp).background(Color.White)) {
                Box(Modifier.fillMaxWidth().height(80.dp))
                Box(Modifier.fillMaxWidth().height(44.dp)) {
                    CompositionLocalProvider(
                        LocalKeyboardPalette provides palette,
                        LocalKeyboardInputPreferences provides KeyboardInputPreferences(preeditStyle = SettingsPreferences.PREEDIT_STYLE_LINE),
                        LocalPreeditLineCorrections provides mapOf("你好" to "ni ha=hao"),
                    ) {
                        CandidateBar(
                            state = CandidateBarState.ChineseCandidates(listOf("你好"), inputText = "niha", preeditText = "ni ha", hasMore = false),
                            visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent, palette.selectedText),
                            callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onCancelInput = {}, onShowMoreCandidates = {}),
                            onEditPreedit = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                com.kingzcheung.xime.ui.keyboard.PreeditEditorBar(
                    session = session,
                    keyColor = palette.key,
                    textColor = palette.candidateText,
                    accentColor = palette.accent,
                    onClose = {},
                    onCaret = {},
                    onReplace = {},
                    preedit = "zhe dui ma",
                    inline = true,
                )
            }
        }
        rule.onNodeWithTag("preedit-tab-correction", true).assert(hasShown("ni hao"))
        rule.onNodeWithTag("preedit-editor-code", true).assert(hasShown("zhe dui ma"))

        rule.runOnIdle { SettingsPreferences.setPreeditApostropheSeparator(context, true) }
        rule.waitForIdle()
        rule.onNodeWithTag("preedit-tab-correction", true).assert(hasShown("ni'hao"))
        rule.onNodeWithTag("preedit-editor-code", true).assert(hasShown("zhe'dui'ma"))
        render("preedit-apostrophe-separator.png")

        rule.runOnIdle { SettingsPreferences.setPreeditApostropheSeparator(context, false) }
        rule.waitForIdle()
        rule.onNodeWithTag("preedit-tab-correction", true).assert(hasShown("ni hao"))
        rule.onNodeWithTag("preedit-editor-code", true).assert(hasShown("zhe dui ma"))
    }

    /** 设置页「拼音用分词号分隔」在「显示在输入框」与「显示在候选栏」两种编码位置下均可见且点击即切换。 */
    @Test fun apostropheSeparatorToggleIsVisibleInBothCodeDisplayModes() {
        SettingsPreferences.setPreeditApostropheSeparator(context, false)
        SettingsPreferences.setInputTextLocation(context, SettingsPreferences.INPUT_TEXT_INPUT_BOX)
        rule.setContent {
            com.kingzcheung.xime.ui.theme.XimeTheme {
                com.kingzcheung.xime.ui.settings.LayoutDisplaySettingsContent(onBack = {}, initialPage = "candidates")
            }
        }
        rule.onNodeWithText("拼音用分词号分隔").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(SettingsPreferences.preeditApostropheSeparator(context))
        render("preedit-apostrophe-setting.png")
        rule.onNodeWithText("显示在候选栏").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("拼音用分词号分隔").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(false, SettingsPreferences.preeditApostropheSeparator(context))
    }

    /** 气泡多行时会在 ' 后插零宽空格方便折行（U+200B），比的是去掉它之后的显示串。 */
    private fun hasShown(expected: String) = SemanticsMatcher("显示 $expected（去掉 U+200B）") { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.replace("\u200B", "") == expected } == true
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land-hdpi")
    fun centeredStripSurvivesLandscapeSplitGap() {
        KeyboardThemes.initFromConfig(context)
        val gap = SplitKeyboardGap()
        val px = { dp: Int -> with(rule.density) { dp.dp.toPx() } }
        gap.reportRow(0, androidx.compose.ui.geometry.Rect(px(280), px(160), px(520), px(230)))
        var edits = 0
        rule.setContent {
            val palette = resolveKeyboardPalette("soft_blue", false)
            Box(Modifier.fillMaxWidth().background(Color.White)) {
                CompositionLocalProvider(LocalKeyboardPalette provides palette,
                    LocalSplitKeyboardGap provides gap,
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                        preeditStyle = SettingsPreferences.PREEDIT_STYLE_STRIP,
                        preeditAlign = SettingsPreferences.PREEDIT_ALIGN_CENTER),
                    LocalPreeditStripRow provides PREEDIT_STRIP_ROW_DP.dp) {
                    CandidateBar(state = CandidateBarState.ChineseCandidates(listOf("你"), inputText = "ni", preeditText = "ni", hasMore = false),
                        visuals = CandidateBarVisuals(Color.White, Color.Black, Color.Gray, palette.accent, palette.selectedText),
                        callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onCancelInput = {}, onShowMoreCandidates = {}),
                        onEditPreedit = { edits++ }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        val strip = rule.onNodeWithTag("preedit-strip-row", true).fetchSemanticsNode().boundsInWindow
        val text = rule.onNodeWithTag("preedit-tab-text", true).fetchSemanticsNode().boundsInWindow
        assertEquals(strip.center.x, text.center.x, 2f)
        assertTrue(text.left > px(280) && text.right < px(520))
        assertEquals("中缝只从拼音行下面开始让出触摸", strip.bottom, gap.touchHole(px(300))!!.top, 1f)
        for (filled in listOf(false, true)) {
            rule.runOnIdle { gap.updateFilled(filled) }
            rule.waitForIdle()
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
            val ink = (text.top.toInt() until text.bottom.toInt()).any { y ->
                (text.left.toInt() until text.right.toInt()).any { x ->
                    val pixel = bitmap.getPixel(x, y)
                    android.graphics.Color.alpha(pixel) > 128 && android.graphics.Color.red(pixel) < 128
                }
            }
            bitmap.recycle()
            render(if (filled) "preedit-strip-split-filled.png" else "preedit-strip-split-open.png")
            assertTrue("居中短拼音应有可见笔画，filled=$filled", ink)
        }
        rule.onNodeWithTag("preedit-strip").performClick()
        rule.runOnIdle { assertEquals(1, edits) }
    }

    private fun render(name: String) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        File(out).mkdirs()
        rule.runOnIdle { }
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

