package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import androidx.compose.foundation.layout.Column
import com.kingzcheung.xime.ui.settings.CornerHintVisibilitySettings
import com.kingzcheung.xime.ui.settings.InputExperiencePart
import com.kingzcheung.xime.ui.settings.InputExperienceSettings
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.kingzcheung.xime.ui.keyboard.withLegacyFromSlides
import com.kingzcheung.xime.ui.keyboard.toggleKeySlide
import com.kingzcheung.xime.ui.settings.KeyGestureSettingsSections
import androidx.compose.ui.test.assertTextEquals
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 用户 11-11：滑行占了字母键的上下滑。12-18 起每个键盘「输入角标」和滑行能同时开：滑行开着时这个键盘临时按「仅长按」出角标，
 * 存着的方式不改；卡上标「你选的」「现在临时用」，关掉滑行自动回到原来的方式。键上显示角标的设置一直不动。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h1000dp-xhdpi")
class GlideLowerCornerSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun glideMakesCornersTemporarilyLongPressOnlyAndKeepsTheStoredChoice() {
        AppFonts.initialize(rule.activity)
        SettingsPreferences.setSwipeUpHintsEnabled(rule.activity, true)
        SettingsPreferences.setSwipeDownHintsEnabled(rule.activity, true)
        val kb = com.kingzcheung.xime.ui.keyboard.SlideKeyboard.CHINESE_LETTERS
        val glide = KeyboardInputPreferences(reverseSymbolSwipe = true).let {
            it.copy(keySlides = it.keySlides.set(kb, setOf(com.kingzcheung.xime.ui.keyboard.KeySlide.CORNER,
                com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE))).withLegacyFromSlides() }
        glide.save(rule.activity)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.requiredSize(400.dp, 2400.dp)) {
                    Column { KeyGestureSettingsSections(); CornerHintVisibilitySettings() }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("corner-mode-chinese_letters:SWIPE").assertIsSelected()
        rule.onNodeWithTag("corner-mode-badge-chinese_letters:SWIPE", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("corner-mode-badge-chinese_letters:LONG_ONLY", useUnmergedTree = true).assertTextEquals("正在用")
        rule.onNodeWithTag("corner-mode-temporary-note").assertExists()
        rule.onNodeWithTag("corner-hints:both").assertIsSelected()

        rule.runOnIdle { KeyboardInputPreferences.read(rule.activity)
            .toggleKeySlide(kb, com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE, false).save(rule.activity) }
        rule.waitForIdle()
        rule.onNodeWithTag("corner-mode-badge-chinese_letters:LONG_ONLY", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("corner-mode-temporary-note").assertDoesNotExist()
        assertEquals(com.kingzcheung.xime.ui.keyboard.CornerMode.SWIPE, KeyboardInputPreferences.read(rule.activity).cornerModes[kb])
        rule.onNodeWithTag("corner-hints:both").assertIsSelected()
        assertTrue("存的开关没被改", SettingsPreferences.isSwipeDownHintsEnabled(rule.activity))
    }
}
