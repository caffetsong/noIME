package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.*
import com.kingzcheung.xime.ui.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CornerVisibilitySettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var dark by mutableStateOf(true)
    private var width by mutableStateOf(360)
    private var appearance by mutableStateOf(false)

    private fun shot(name: String) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        val bounds = rule.onNodeWithTag("settings-root").fetchSemanticsNode().boundsInRoot
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        val crop = Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(),
            bounds.width.toInt(), bounds.height.toInt())
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        crop.recycle(); bitmap.recycle()
    }

    @Test fun independentSwitchesKeepStoredValuesAndInputChoicesAcrossBothEntrances() {
        AppFonts.initialize(rule.activity)
        SettingsPreferences.setSwipeUpHintsEnabled(rule.activity, false)
        SettingsPreferences.setSwipeDownHintsEnabled(rule.activity, true)
        KeyboardInputPreferences(cornerSettings = com.kingzcheung.xime.ui.keyboard.CornerSettings(modes = com.kingzcheung.xime.ui.keyboard.CornerModes.all(com.kingzcheung.xime.ui.keyboard.CornerMode.SWIPE_LONG)),
            reverseSymbolSwipe = true).save(rule.activity)
        rule.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.requiredSize(width.dp, 920.dp).testTag("settings-root")) {
                    // 12-04 角标的输入方式和显示放进「自定义按键」；12-14 原来的「主题与外观 › 角标与气泡」放回显示开关和不透明度，
                    // 两处是同一个组件、同一份设置：一边改了另一边跟着变。
                    if (appearance) KeyboardAppearanceSettings()
                    else QwertySymbolEditor(onBack = {})
                }
            }
        }
        // 12-07：上方、下方两个开关合成「键上显示的角标」四选一。
        rule.onNodeWithTag("corner-hints:down").performScrollTo().assertIsSelected()
        // 页底浮着「显示键盘」按钮，performScrollTo 只把行滚到刚露出、正在按钮底下，按坐标点会点到按钮：一律走语义点击。
        rule.onNodeWithTag("corner-hints:up").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithTag("corner-hints:up").assertIsSelected()
        rule.onNodeWithTag("corner-hints:down").assertIsNotSelected()
        rule.runOnIdle {
            val saved = KeyboardInputPreferences.read(rule.activity)
            assertEquals(com.kingzcheung.xime.ui.keyboard.CornerModes.all(com.kingzcheung.xime.ui.keyboard.CornerMode.SWIPE_LONG), saved.cornerModes)
            assertTrue(saved.reverseSymbolSwipe)
            assertTrue(SettingsPreferences.isSwipeUpHintsEnabled(rule.activity))
            assertFalse(SettingsPreferences.isSwipeDownHintsEnabled(rule.activity))
        }
        // 12-18：「自定义按键 › 怎么输入」只剩所有键盘共用的角标滑动方向（同向选着）。
        rule.onNodeWithTag("corner-direction:SAME").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("corner-hints:up").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("corner-hints:both").performSemanticsAction(SemanticsActions.OnClick)
        for (w in listOf(320, 400)) for (isDark in listOf(true, false)) {
            rule.runOnIdle { width = w; dark = isDark }
            rule.waitForIdle()
            rule.onNodeWithTag("corner-hints").performScrollTo().assertIsDisplayed()
            shot("corner-settings-$w-" + if (isDark) "dark" else "light")
        }
        rule.runOnIdle { appearance = true }
        // 主题与外观里看到的就是自定义按键里刚选的「都显示」；在这边改回「只上方」，存的值跟着变。
        rule.onNodeWithTag("corner-hints:both").assertIsSelected()
        rule.onNodeWithTag("corner-hint-opacity").assertExists()
        rule.onNodeWithTag("corner-hints:up").performSemanticsAction(SemanticsActions.OnClick)
        rule.runOnIdle {
            assertTrue(SettingsPreferences.isSwipeUpHintsEnabled(rule.activity))
            assertFalse(SettingsPreferences.isSwipeDownHintsEnabled(rule.activity))
        }
        rule.runOnIdle { appearance = false }
        rule.onNodeWithTag("corner-hints:up").performScrollTo().assertIsSelected()
        // 搜索直达原来的菜单（不改键的人找得到）：显示类去「主题与外观」，触发方式去「按键与手势」。
        for (title in listOf("键上显示的角标", "角标不透明度")) {
            assertEquals(title, SettingsRoutes.Theme, SettingsSearchIndex.single { it.title == title }.target)
        }
        for (title in listOf("输入角标", "角标输入方式", "长按时长", "角标滑动方向")) {
            assertEquals(title, "${SettingsRoutes.LayoutDisplay}?page=gestures", SettingsSearchIndex.single { it.title == title }.target)
        }
        assertEquals(SEARCH_TARGET_KEY_EDITOR, SettingsSearchIndex.single { it.title == "怎么输入" }.target)
    }
}
