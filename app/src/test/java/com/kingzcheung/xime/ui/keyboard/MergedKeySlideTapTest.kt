package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 12-18 平板验收：14 键 qw 在「仅长按」下往下滑到 as 松手什么都不出（合并键开着左右选字母时整个键不走「滑到别的键」）。
 * 规矩是「没绑定的滑动不许吞掉正常按键」：合并键上没有动作的上下方向，竖着滑到别的键松手 = 按那个键；左右滑照旧选字母。
 * 四种角标方式 × 同向/反向都过一遍：有角标的方向出角标，没有的方向出手指下那个键。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-xhdpi")
class MergedKeySlideTapTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val typed = mutableListOf<String>()
    private var prefs by mutableStateOf(KeyboardInputPreferences())

    @After fun reset() {
        KeysConfigHelper.setActiveKeyboardSchema("")
    }

    private fun show() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeysConfigHelper.setActiveKeyboardSchema("pinyin_14jian")
        com.kingzcheung.xime.ui.theme.KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val vm = KeyboardViewModel(app)
        rule.setContent {
            CompositionLocalProvider(LocalKeyboardExplicitWidth provides true, LocalKeyboardInputPreferences provides prefs) {
                MaterialTheme {
                    Box(Modifier.requiredSize(800.dp, 320.dp)) {
                        KeyboardLayout({ typed += it }, vm, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {},
                            onCommitText = { typed += it }),
                            KeyboardUiState(currentSchemaId = "pinyin_14jian"), false, Modifier.requiredSize(800.dp, 320.dp))
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun center(tag: String) = rule.onNode(androidx.compose.ui.test.hasTestTag(tag), true)
        .fetchSemanticsNode().boundsInRoot.center

    private fun drag(from: Offset, to: Offset): List<String> {
        typed.clear()
        rule.onRoot().performTouchInput {
            down(from)
            for (step in 1..10) moveTo(from + (to - from) * (step / 10f))
            up()
        }
        rule.waitForIdle()
        return typed.toList()
    }

    private fun tap(at: Offset): List<String> {
        typed.clear()
        rule.onRoot().performTouchInput { down(at); up() }
        rule.waitForIdle()
        return typed.toList()
    }

    private fun stored(mode: CornerMode, reverse: Boolean) =
        KeyboardInputPreferences(reverseSymbolSwipe = reverse).withCornerMode(SlideKeyboard.MERGED, mode)

    @Test fun verticalSlidesOffAMergedKeyPressTheKeyUnderTheFingerUnlessACornerIsBound() {
        show()
        val failures = mutableListOf<String>()
        for (mode in CornerMode.entries) for (reverse in listOf(false, true)) {
            val s = stored(mode, reverse)
            rule.runOnIdle { prefs = s.forSlideKeyboard(SlideKeyboard.MERGED) }
            rule.waitForIdle()
            assertTrue("14 键左右选字母应开着", prefs.fourteenLetterSwipeActive)
            val qw = center("qwerty-key:qw")
            val asKey = center("qwerty-key:as")
            val asTap = tap(asKey)
            val plan = s.planKeyGestures(SlideKeyboard.MERGED, keyGestureSample(SlideKeyboard.MERGED))
            val expected = (plan.down as? KeyOutcome.Commit)?.let { listOf(it.text) } ?: asTap
            val got = drag(qw, asKey)
            val name = "${mode.label}${if (reverse) " 同向" else " 反向"}"
            if (got.isEmpty()) failures += "$name：qw 往下滑到 as 被吞"
            else if (got != expected) failures += "$name：qw 往下滑到 as 出 $got，应为 $expected"
        }
        assertEquals(failures.joinToString("\n"), emptyList<String>(), failures)
    }

    @Test fun horizontalSlidesStillPickTheLetters() {
        show()
        for (mode in CornerMode.entries) for (reverse in listOf(false, true)) {
            rule.runOnIdle { prefs = stored(mode, reverse).forSlideKeyboard(SlideKeyboard.MERGED) }
            rule.waitForIdle()
            val qw = center("qwerty-key:qw")
            val step = 40f * rule.density.density
            val name = "${mode.label}${if (reverse) " 同向" else " 反向"}"
            val left = drag(qw, Offset(qw.x - step, qw.y))
            val right = drag(qw, Offset(qw.x + step, qw.y))
            assertEquals("$name 左滑", listOf("q"), left.map { it.lowercase() })
            assertEquals("$name 右滑", listOf("w"), right.map { it.lowercase() })
        }
    }
}
