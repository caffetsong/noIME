package com.kingzcheung.xime.ui.keyboard

import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** #1217：读屏下按键是安卓的「打字键」（抬手上屏由读屏软件决定），候选不是；单字候选带组词。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "zh-rCN-w600dp-h420dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenReaderKeysTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun view(node: SemanticsNode) = (node.root as ViewRootForTest).view

    /** 先像服务里那样给 ComposeView 套上标注，再取系统会拿到的节点。 */
    private fun info(node: SemanticsNode, reader: Boolean = true): AccessibilityNodeInfo = rule.runOnIdle {
        val manager = rule.activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        org.robolectric.Shadows.shadowOf(manager).setTouchExplorationEnabled(reader)
        markTextEntryKeys(view(node).parent as ViewGroup)
        view(node).accessibilityNodeProvider.createAccessibilityNodeInfo(node.id)!!
    }

    /** 读屏停在 [node] 上会念出的话，一段一条：有说明念说明，不念这一格自己的字；里面还有别的字就接着念（清掉了的不算，系统也不给读屏）。 */
    private fun spoken(node: SemanticsNode): List<String> =
        (node.config.getOrNull(SemanticsProperties.ContentDescription) ?: node.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
            .orEmpty() + if (node.config.isClearingSemantics) emptyList() else node.children.flatMap(::spoken)

    @org.junit.Before fun fonts() = AppFonts.initialize(rule.activity)

    private fun content(reader: Boolean, typed: MutableList<String>, speech: ((String) -> String?)? = null) = rule.setContent {
        CompositionLocalProvider(LocalScreenReader provides reader, LocalCandidateSpeech provides speech) {
            Column {
                Row {
                    CandidateItem("张", 0, { typed += "张" }, Color.Black, isSelected = true)
                    CandidateItem("开会", 1, {}, Color.Black)
                }
                Row(Modifier.width(300.dp).height(60.dp).keyArea()) {
                    KeyButton("q", { typed += "q" }, Color.White, Color.Black, Modifier.weight(1f), swipeText = "1",
                        onPress = { typed += "down" }, onRelease = { typed += "up" })
                }
            }
        }
    }

    @Test fun keysAreTextEntryKeysAndCandidatesAreNot() {
        val typed = mutableListOf<String>()
        content(reader = true, typed)
        val key = info(rule.onNodeWithContentDescription("q").fetchSemanticsNode())
        assertTrue(key.isClickable)
        assertTrue(key.isTextEntryKey)
        // 只有别的无障碍服务在读：不标。
        assertFalse(info(rule.onNodeWithContentDescription("q").fetchSemanticsNode(), reader = false).isTextEntryKey)
        // 一个键只念一次，角标不念。
        assertEquals(listOf("q"), spoken(rule.onNodeWithContentDescription("q", useUnmergedTree = true).fetchSemanticsNode()))
        val candidate = info(rule.onNodeWithText("张").fetchSemanticsNode())
        assertTrue(candidate.isClickable)
        assertFalse(candidate.isTextEntryKey)
    }

    @Test fun activatingAKeyTypesItOnceWithItsPressAndRelease() {
        val typed = mutableListOf<String>()
        content(reader = true, typed)
        val node = rule.onNodeWithContentDescription("q").fetchSemanticsNode()
        info(node)
        rule.runOnIdle { assertTrue(view(node).accessibilityNodeProvider.performAction(node.id, AccessibilityNodeInfo.ACTION_CLICK, null)) }
        rule.runOnIdle { assertEquals(listOf("down", "q", "up"), typed) }
    }

    /** 按住当 Ctrl 的符号键，手势在外层：读屏里点它也要能打开符号页。删除键念「删除」，不念提示字。 */
    @Test fun keysWithGesturesOfTheirOwnStillWork() {
        val typed = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalScreenReader provides true) {
                Row(Modifier.width(300.dp).height(60.dp).keyArea()) {
                    CtrlSymbolKeyButton("!@#", ShiftSlideTargets(), 300L, { typed += "symbols" }, {}, { typed += "down" },
                        Color.White, Color.Black, Modifier.weight(1f), false, 0.dp, 8.dp)
                    SwipeableIconKeyButton(androidx.compose.ui.graphics.painter.ColorPainter(Color.Black), { typed += "delete" }, Color.White, Color.Black,
                        Modifier.weight(1f), swipeText = "清空", onPress = { typed += "delete down" })
                }
            }
        }
        for (name in listOf("!@#", "删除")) {
            val node = rule.onNodeWithContentDescription(name).fetchSemanticsNode()
            assertTrue(name, info(node).isTextEntryKey)
            rule.runOnIdle { view(node).accessibilityNodeProvider.performAction(node.id, AccessibilityNodeInfo.ACTION_CLICK, null) }
        }
        rule.runOnIdle { assertEquals(listOf("down", "symbols", "delete down", "delete"), typed) }
    }

    @Test fun nothingIsAddedWithoutAScreenReader() {
        content(reader = false, mutableListOf())
        rule.onNodeWithContentDescription("q").assertDoesNotExist()
        rule.onNodeWithContentDescription("张", substring = true).assertDoesNotExist()
        rule.onNodeWithText("q").assertExists()
    }

    @Test fun aSingleCharacterIsReadWithAWord() {
        content(reader = true, mutableListOf(), speech = { if (it == "张") "张，紧张的张" else null })
        val character = rule.onNodeWithText("张", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals("张，紧张的张", info(character).contentDescription?.toString())
        // 整个候选只念这一句，不再把字单独念一遍；词照原样念。
        assertEquals(listOf("张，紧张的张"), spoken(character.parent!!))
        assertEquals(listOf("开会"), spoken(rule.onNodeWithText("开会", useUnmergedTree = true).fetchSemanticsNode().parent!!))
        assertTrue(info(rule.onNodeWithText("张").fetchSemanticsNode()).isClickable)
    }

    @Test fun theShippedTableTellsHomophonesAndReadingsApart() {
        val speech = listOf("src/main/assets/pinyin/char_words.tsv", "app/src/main/assets/pinyin/char_words.tsv").map(::File)
            .first { it.isFile }.useLines { CandidateSpeech.parse(it) }
        assertEquals("张，紧张的张", speech.describe("张", "zhang"))
        assertEquals("章，文章的章", speech.describe("章", "zhang"))
        assertEquals("重，重点的重", speech.describe("重", "zhong dian"))
        assertEquals("重，重庆的重", speech.describe("重", "chongqing"))
        assertEquals("行，银行的行", speech.describe("行", "hang"))
        // 没打完、九键数字、前面已经选定了字。
        assertEquals("重，重点的重", speech.describe("重", "zh"))
        assertEquals("张，紧张的张", speech.describe("张", "94264"))
        assertEquals("行，银行的行", speech.describe("行", "工商 hang"))
        assertEquals("張，緊張的張", speech.describe("張", "zhang"))
        assertEquals("1，张，紧张的张", speech.describe("1 张", "zhang"))
        // 词、字母、符号、表情照原样念。
        for (text in listOf("", "开会", "a", "，", "😀", "1")) assertNull(text, speech.describe(text, "a"))
        // 常用字都有，听不出是哪个字的（看看的看）不要。
        val missing = "的一是了不在有人我他这个们中来上大为和国地到以说时要就出会可也你对生能而子那得于着下自之年过发后作里用道行所然家种事成方多经么去法学如都同现当没动面起看定天分还进好小部其些主样理心她本前开但因只从想实".filter { speech.describe(it.toString(), "") == null }
        assertEquals("", missing)
    }
}
