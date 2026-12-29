package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.NumberKeyboardLayout
import com.kingzcheung.xime.ui.settings.KeyGestureSettingsSections
import androidx.compose.foundation.verticalScroll
import com.kingzcheung.xime.ui.settings.LayoutInputSettingsContent
import com.kingzcheung.xime.ui.settings.LayoutInputCategory
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w500dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlideSettingsInteractionTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun setup() {
        AppFonts.initialize(rule.activity.application)
        KeyboardThemes.initFromConfig(rule.activity)
    }

    private fun capture(name: String) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        rule.runOnIdle {
            val root = rule.activity.window.decorView
            val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(image))
            File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }

    @Test fun gesturesOfferNoSecondGlideSwitch() {
        setup()
        rule.setContent { MaterialTheme { androidx.compose.foundation.layout.Column(
            Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { KeyGestureSettingsSections() } } }
        for (title in listOf("26 键", "合并键", "九键", "更多")) rule.onNodeWithText(title).assertExists()
        // 12-18：选中的键盘一项一个开关，滑行输入只出现一次。
        rule.onAllNodesWithText("滑行输入").assertCountEquals(1)
        capture("gesture-switches")
    }

    @Test fun glidePageContainsTheThreeLayoutSwitches() {
        setup()
        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                LayoutInputSettingsContent(LayoutInputCategory.Glide, onBack = {})
            }
        }
        for (title in listOf("英文滑行", "中文滑行", "九键滑行")) rule.onNodeWithText(title).assertExists()
        capture("glide-settings")
    }

    /**
     * 他 12-13「键盘之间互不锁」：数字键盘没有键上滑动，别的键盘开了滑行，这里的「.」也照样——滑出「:」（「底排标点固定上滑」
     * 开着是上滑，关着跟全局方向、默认下滑，同 1.16.11）、点按出「.」，
     * 和谁都没开滑行时一模一样（12-13 批量提交曾让任一滑行把它锁成只能长按）。
     */
    @Test fun numberPadDotIsNotLockedByAnotherKeyboardsGlide() {
        setup()
        val keys = mutableListOf<String>()
        var prefs by mutableStateOf(KeyboardInputPreferences())
        rule.setContent {
            CompositionLocalProvider(LocalKeyboardInputPreferences provides prefs) {
                Box(Modifier.requiredSize(360.dp, 240.dp)) {
                    NumberKeyboardLayout({ keys.add(it) }, Color.White, Color.Black, Color.Gray)
                }
            }
        }
        fun typeOnDot(swipeUp: Boolean): List<String> {
            rule.runOnIdle { keys.clear() }
            val dot = rule.onNodeWithTag("number-dot-key", useUnmergedTree = true)
            dot.performTouchInput { down(center); moveBy(Offset(0f, height * if (swipeUp) -1.5f else 1.5f)); up() }
            rule.waitForIdle()
            dot.performTouchInput { down(center); up() }
            rule.waitForIdle()
            return rule.runOnIdle { keys.toList() }
        }
        for (swipeUpFixed in listOf(true, false)) {
            val plain = KeyboardInputPreferences(bottomPunctuationSwipeUp = swipeUpFixed)
            rule.runOnIdle { prefs = plain }
            val expected = typeOnDot(swipeUpFixed)
            assertEquals("没开滑行时滑出 :、点按出 .（底排标点固定上滑=$swipeUpFixed）", listOf(":", "."), expected)
            for ((name, glide) in listOf(
                "英文滑行" to plain.copy(glideTyping = true),
                "中文滑行" to plain.copy(chineseGlideTyping = true),
                "九键滑行" to plain.copy(t9GlideTyping = true),
            )) {
                rule.runOnIdle { prefs = glide }
                assertEquals("开了$name，数字键盘点号不该变（底排标点固定上滑=$swipeUpFixed）", expected, typeOnDot(swipeUpFixed))
            }
        }
    }

}
