package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.*
import com.kingzcheung.xime.ui.settings.*
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 「按键与手势」照效果图做的样子（他 12-18）：四格选键盘、四张只画图的角标卡、一处说明、两段方向切换。
 * 图上的字和说明都要和 [planKeyGestures] 算的一样（键盘用的同一个函数）。设 CYIME_RENDER_OUT 时存图，供交付前看图核对。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w411dp-h2200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyGesturePagesRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** 存到角标说明那一块为止；[whole] 存整页。 */
    private fun shot(name: String, whole: Boolean = false) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bottom = if (whole) root.height else
            (rule.onNodeWithTag("corner-mode-description").fetchSemanticsNode().boundsInRoot.bottom.toInt() + 40).coerceAtMost(root.height)
        val bitmap = Bitmap.createBitmap(root.width, bottom, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun texts(tag: String): List<String> = rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
        .fetchSemanticsNodes().mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }

    private fun drawn(keyboard: SlideKeyboard, mode: CornerMode): String =
        rule.onNodeWithTag("corner-mode-plan-${keyboard.name.lowercase()}:${mode.name}", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()

    /** 键盘那套解析该画出来的：键名、上滑、下滑、长按弹的一排和不挪手出的那个。 */
    private fun expected(sample: KeyGestureSample, plan: KeyGesturePlan): String = listOfNotNull(sample.label,
        (plan.up as? KeyOutcome.Commit)?.let { "上滑 ${it.text}" },
        (plan.down as? KeyOutcome.Commit)?.let { "下滑 ${it.text}" },
        when (val long = plan.longPress) {
            is KeyOutcome.Popup -> "长按 ${long.items.joinToString(" ")} → ${long.default}"
            is KeyOutcome.Commit -> "长按 ${long.text} → ${long.text}"
            else -> null
        }).joinToString(", ")

    private fun click(tag: String) {
        rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    private fun save(prefs: KeyboardInputPreferences) {
        rule.runOnIdle { prefs.save(rule.activity) }
        rule.waitForIdle()
    }

    private fun show(prefs: KeyboardInputPreferences = KeyboardInputPreferences(), dark: Boolean = true, fontScale: Float = 1f) {
        KeysConfigHelper.loadConfig(rule.activity)
        KeyboardThemes.initFromConfig(rule.activity)
        AppFonts.initialize(rule.activity)
        prefs.save(rule.activity)
        rule.setContent {
            XimeTheme(darkTheme = dark, themeId = "soft_blue") {
                // XimeTheme 把字号固定成 1 倍，大字要套在它里面才有用。
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) { KeyGestureSettingsSections() }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private val mainKeyboards = listOf(SlideKeyboard.CHINESE_LETTERS, SlideKeyboard.MERGED, SlideKeyboard.T9)

    /** 26 键、合并键、九键 × 同向/反向 × 四种方式：卡上画的、下面说明写的，都和键盘的解析一致。 */
    @Test fun picturesAndDescriptionMatchTheKeyboardInEveryCombination() {
        show()
        for (keyboard in mainKeyboards) {
            click("gesture-keyboard:${keyboard.name}")
            val sample = keyGestureSample(keyboard)
            for (same in listOf(true, false)) for (stored in CornerMode.entries) {
                // 九键默认开着拂动，会占掉上下滑；这里看四种方式本来的样子，先关掉。
                val base = KeyboardInputPreferences(reverseSymbolSwipe = same)
                val prefs = (if (keyboard == SlideKeyboard.T9) base.toggleKeySlide(keyboard, KeySlide.KEY_LETTERS, false) else base)
                    .let { if (KeySlide.CORNER in it.keySlides[keyboard]) it else it.toggleKeySlide(keyboard, KeySlide.CORNER, true) }
                    .withCornerMode(keyboard, stored)
                save(prefs)
                val name = "$keyboard ${if (same) "同向" else "反向"} ${stored.label}"
                for (mode in CornerMode.entries) assertEquals("$name 的「${mode.label}」卡",
                    expected(sample, prefs.withCornerMode(keyboard, mode).planKeyGestures(keyboard, sample)), drawn(keyboard, mode))
                val plan = prefs.planKeyGestures(keyboard, sample)
                assertEquals("$name 的说明", (gestureSentences(plan) + sideSentences(plan)).map { it.plain }, texts("corner-mode-description"))
                rule.onNodeWithTag("corner-mode-${keyboard.name.lowercase()}:${stored.name}").assertIsSelected()
                shot("${keyboard.name.lowercase()}-${if (same) "same" else "reverse"}-${stored.name.lowercase()}")
            }
        }
    }

    /** 上下滑给了「键上手写」：「仅长按」标「正在用」，选着的那张不变；关了「输入角标」：卡点不动，说明写清。 */
    @Test fun temporaryAndOffStatesAreExplainedInTheDescription() {
        val kb = SlideKeyboard.CHINESE_LETTERS
        val prefs = KeyboardInputPreferences().withCornerMode(kb, CornerMode.SWIPE_BUBBLE).toggleKeySlide(kb, KeySlide.HANDWRITING, true)
        show(prefs)
        rule.onNodeWithTag("corner-mode-badge-chinese_letters:LONG_ONLY", useUnmergedTree = true).assertTextEquals("正在用")
        rule.onNodeWithTag("corner-mode-chinese_letters:SWIPE_BUBBLE").assertIsSelected()
        rule.onNodeWithTag("corner-mode-temporary-note")
            .assertTextEquals("上下滑现在给了「键上手写」，先按「仅长按」出角标；关掉它就回到「滑动＋气泡」")
        shot("state-temporary")
        save(prefs.toggleKeySlide(kb, KeySlide.HANDWRITING, false).toggleKeySlide(kb, KeySlide.CORNER, false))
        assertEquals(listOf("关了「输入角标」：键上不画角标，滑动和长按都不出角标"), texts("corner-mode-description"))
        rule.onNodeWithTag("corner-mode-chinese_letters:SWIPE").assertIsNotEnabled()
        shot("state-corner-off")
        // 九键拂动：上下左右滑的是字母，角标临时只长按。
        save(KeyboardInputPreferences().let { if (KeySlide.KEY_LETTERS in it.keySlides[SlideKeyboard.T9]) it
            else it.toggleKeySlide(SlideKeyboard.T9, KeySlide.KEY_LETTERS, true) })
        click("gesture-keyboard:T9")
        rule.onNodeWithTag("corner-mode-badge-t9:LONG_ONLY", useUnmergedTree = true).assertTextEquals("正在用")
        shot("state-t9-flick")
    }

    /** 四格等宽等高；放不下时整体变 2×2，仍然等宽等高（他：禁止单个卡片自行撑高）。 */
    private fun assertPickerCells(columns: Int) {
        val cells = SlideKeyboard.entries.map { rule.onNodeWithTag("gesture-keyboard:${it.name}").fetchSemanticsNode().boundsInRoot }
        cells.forEach {
            assertEquals(cells[0].width, it.width, 1.5f)
            assertEquals(cells[0].height, it.height, 1.5f)
        }
        assertEquals(columns, cells.count { kotlin.math.abs(it.top - cells[0].top) < 1f })
    }

    /** 卡里的图和名字都在卡内、四张图一样大。 */
    private fun assertCards(columns: Int) {
        val cards = CornerMode.entries.map { rule.onNodeWithTag("corner-mode-chinese_letters:${it.name}").fetchSemanticsNode().boundsInRoot }
        val arts = CornerMode.entries.map { rule.onNodeWithTag("corner-mode-plan-chinese_letters:${it.name}", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot }
        cards.zip(arts).forEach { (card, art) ->
            assertEquals(cards[0].height, card.height, 1.5f)
            assertEquals(arts[0].height, art.height, 1.5f)
            assertTrue("$art 出了 $card", art.left >= card.left && art.right <= card.right && art.top >= card.top && art.bottom <= card.bottom)
        }
        assertEquals(columns, cards.count { kotlin.math.abs(it.top - cards[0].top) < 1f })
    }

    @Test fun normalPhoneShowsFourCellsInARowAndTwoByTwoCards() {
        show(dark = false)
        assertPickerCells(4)
        assertCards(2)
        shot("page-light", whole = true)
    }

    /** 小屏、大字：「单独设置此布局」在卡里、不压到左边的字；四段切换等宽，字不折行。 */
    private fun assertOwnRowFits(name: String) {
        click("gesture-keyboard:MERGED")
        click("gesture-merged:K18")
        for (tag in listOf("gesture-own-set", "gesture-own-reset")) {
            val row = rule.onNodeWithTag("gesture-own-row").fetchSemanticsNode().boundsInRoot
            val button = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            val words = rule.onNodeWithTag("gesture-own-state", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("$button 出了 $row", button.left >= row.left && button.right <= row.right && button.bottom <= row.bottom)
            assertTrue("$button 压着 $words", !button.overlaps(words))
            if (tag == "gesture-own-set") { shot(name, whole = true); click(tag) }
        }
        val cells = listOf("ALL", "K14", "K17", "K18").map { rule.onNodeWithTag("gesture-merged:$it").fetchSemanticsNode().boundsInRoot }
        cells.forEach { assertEquals(cells[0].width, it.width, 2f); assertEquals(cells[0].height, it.height, 1.5f) }
        shot("$name-set", whole = true)
    }

    @Config(qualifiers = "zh-rCN-w320dp-h2900dp-xhdpi")
    @Test fun smallScreenTurnsIntoTwoByTwoPickerAndOneColumnOfCards() {
        show()
        assertPickerCells(2)
        assertCards(1)
        shot("page-small-320", whole = true)
        assertOwnRowFits("own-small-320")
    }

    @Config(qualifiers = "zh-rCN-w411dp-h2900dp-xhdpi")
    @Test fun largeFontTurnsIntoTwoByTwoPickerAndOneColumnOfCards() {
        show(fontScale = 1.3f)
        assertPickerCells(2)
        assertCards(1)
        shot("page-font-130", whole = true)
        assertOwnRowFits("own-font-130")
    }

    /** 左右滑选字母的小图、合并键的小字；方向两段切换一点，上面的卡跟着换。 */
    @Test fun mergedPageAndDirectionSwitch() {
        show()
        click("gesture-keyboard:MERGED")
        rule.onNodeWithTag("merged-keys-note").assertTextEquals("适用于 14、17、18 键布局")
        val sample = keyGestureSample(SlideKeyboard.MERGED)
        val (left, right) = sample.pair!!
        rule.onNodeWithContentDescription("← $left, → $right", useUnmergedTree = true).assertExists()
        for ((tag, same) in listOf("corner-direction:REVERSE" to false, "corner-direction:SAME" to true)) {
            click(tag)
            rule.onNodeWithTag(tag).assertIsSelected()
            val prefs = KeyboardInputPreferences.read(rule.activity)
            assertEquals(same, prefs.reverseSymbolSwipe)
            assertEquals(expected(sample, prefs.withCornerMode(SlideKeyboard.MERGED, CornerMode.SWIPE)
                .planKeyGestures(SlideKeyboard.MERGED, sample)), drawn(SlideKeyboard.MERGED, CornerMode.SWIPE))
        }
        shot("page-merged", whole = true)
    }

    /** 12-18：正在用内置 17 键时，合并键那一页拿 17 键自己的键举例，不列它做不到的「左右滑选字母」。 */
    @Test fun seventeenKeyPageShowsItsOwnKeyAndHidesLetterSlide() {
        SettingsPreferences.setCurrentSchema(rule.activity, "pinyin_17jian")
        show()
        click("gesture-keyboard:MERGED")
        assertTrue(drawn(SlideKeyboard.MERGED, CornerMode.SWIPE).startsWith("we, "))
        rule.onNodeWithTag("key-gesture-merged:CORNER").assertExists()
        rule.onNodeWithTag("key-gesture-merged:KEY_LETTERS").assertDoesNotExist()
        shot("page-17", whole = true)
    }

    /** 「更多」只列前三格没有的布局，写清各自跟哪一类；假名九键的滑动就是打字，不归这页管。 */
    @Test fun moreListsOtherEnabledLayoutsWithWhatTheyFollow() {
        KeysConfigHelper.loadConfig(rule.activity)
        val layouts = moreGestureLayouts(listOf("rime_ice", "double_pinyin_flypy", "pinyin_14jian", "t9_pinyin", "japanese", "japanese_kana",
            InputModes.ENGLISH))
        assertEquals(listOf("japanese", "japanese_kana", InputModes.ENGLISH), layouts.map { it.schemaId })
        assertEquals(listOf("跟「其他语言」", "上下左右滑打假名", "跟「其他语言」"), layouts.map { it.follows })
        assertEquals(listOf("日语 26键", "假名九键", "英文"), layouts.map { it.short })
        assertEquals(listOf("ja/qwerty_japanese", "ja/japanese_kana", "en/qwerty"), layouts.map { it.layoutKey })
    }

    @Test fun pickingFromMoreNamesTheFourthCell() {
        show()
        click("gesture-keyboard:OTHER_LETTERS")
        rule.onNodeWithTag("gesture-more:${InputModes.ENGLISH}").assertExists()
        // 还没选出布局前，页面仍是原来的键盘。
        rule.onNodeWithTag("gesture-keyboard:CHINESE_LETTERS").assertIsSelected()
        click("gesture-more:${InputModes.ENGLISH}")
        rule.onNodeWithTag("gesture-more:${InputModes.ENGLISH}").assertDoesNotExist()
        rule.onNodeWithTag("gesture-keyboard:OTHER_LETTERS").assertIsSelected()
        assertEquals(listOf("英文"), texts("gesture-keyboard:OTHER_LETTERS"))
        rule.onNodeWithTag("key-gesture-other_letters:CORNER").assertIsNotEnabled()
        rule.onNodeWithTag("gesture-own-state").assertTextEquals("跟着「其他语言」的设置")
        shot("page-more-english", whole = true)
        // 要改整个「其他语言」，在「更多」最上面选它。
        click("gesture-keyboard:OTHER_LETTERS")
        click("gesture-more:*")
        assertEquals(listOf("其他语言"), texts("gesture-keyboard:OTHER_LETTERS"))
        rule.onNodeWithTag("gesture-own-row").assertDoesNotExist()
        rule.onNodeWithTag("key-gesture-other_letters:CORNER").assertIsEnabled()
    }

    private val merged = SlideKeyboard.MERGED
    private fun stored() = KeyboardInputPreferences.read(rule.activity)

    /** 合并键下面选 17 键：先跟着合并键、都点不动；单独设置后只改它；恢复默认又跟回去。 */
    @Test fun settingOneMergedLayoutSeparatelyAndBack() {
        show()
        click("gesture-keyboard:MERGED")
        rule.onNodeWithTag("gesture-merged:ALL").assertIsSelected()
        rule.onNodeWithTag("gesture-own-row").assertDoesNotExist()
        click("gesture-merged:K17")
        rule.onNodeWithTag("merged-keys-note").assertDoesNotExist()
        rule.onNodeWithTag("gesture-own-state").assertTextEquals("跟着「合并键」的设置")
        assertTrue("举例用 17 键自己的键", drawn(merged, CornerMode.SWIPE).startsWith("we, "))
        rule.onNodeWithTag("key-gesture-merged:KEY_LETTERS").assertDoesNotExist()
        rule.onNodeWithTag("key-gesture-merged:CORNER").assertIsNotEnabled()
        CornerMode.entries.forEach { rule.onNodeWithTag("corner-mode-merged:${it.name}").assertIsNotEnabled() }
        shot("own-17-follow", whole = true)

        click("gesture-own-set")
        rule.onNodeWithTag("gesture-own-state").assertTextEquals("已单独设置")
        click("corner-mode-merged:LONG_ONLY")
        click("key-gesture-merged:CURSOR")
        assertEquals(LayoutGestures(merged, setOf(KeySlide.CORNER, KeySlide.CURSOR), CornerMode.LONG_ONLY), stored().cornerSettings.layouts["zh/qwerty_17"])
        assertEquals("合并键自己的没动", KeyboardInputPreferences().keySlides to CornerModes(), stored().keySlides to stored().cornerModes)
        rule.onNodeWithTag("corner-mode-merged:LONG_ONLY").assertIsSelected()
        val sample = keyGestureSample(merged, "pinyin_17jian")
        assertEquals(gestureSentences(stored().viewedAs(merged, "zh/qwerty_17").planKeyGestures(merged, sample)).map { it.plain }, texts("corner-mode-description"))
        shot("own-17-set", whole = true)

        click("gesture-merged:K14")
        rule.onNodeWithTag("gesture-own-state").assertTextEquals("跟着「合并键」的设置")
        rule.onNodeWithTag("corner-mode-merged:SWIPE").assertIsSelected()
        click("gesture-merged:ALL")
        rule.onNodeWithTag("gesture-own-list").assertTextEquals("17 键 已单独设置，改这里不影响")
        rule.onNodeWithTag("corner-mode-merged:SWIPE").assertIsEnabled()
        shot("own-all", whole = true)

        click("gesture-merged:K17")
        click("gesture-own-reset")
        assertTrue(stored().cornerSettings.layouts.isEmpty())
        rule.onNodeWithTag("gesture-own-state").assertTextEquals("跟着「合并键」的设置")
        rule.onNodeWithTag("corner-mode-merged:SWIPE").assertIsSelected()
    }
}
