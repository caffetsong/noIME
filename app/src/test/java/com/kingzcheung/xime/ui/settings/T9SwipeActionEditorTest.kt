package com.kingzcheung.xime.ui.settings

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.LetterSwipeBindings
import com.kingzcheung.xime.settings.SettingsPreferences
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
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class T9SwipeActionEditorTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun key(digit: Int) = rule.onNodeWithTag("t9-swipe-key-$digit")
    private fun show(dark: Boolean, initial: Map<String, String>, flick: Boolean = false, reverse: Boolean = false) {
        val context = rule.activity.applicationContext
        KeyboardThemes.initFromConfig(context)
        SettingsPreferences.getPrefsPublic(context).edit()
            .putBoolean("t9_glide_typing", false).putBoolean("t9_flick_letters", flick)
            .putBoolean("reverse_symbol_swipe", reverse).apply()
        LetterSwipeBindings.saveT9(context, initial)
        SettingsSearchFocus.open(SettingsSearchIndex.first { it.title == "九键滑动动作" })
        rule.setContent {
            XimeTheme(darkTheme = dark) {
                QwertySymbolEditor(onBack = {}, initialTarget = com.kingzcheung.xime.ui.keyboard.SideSymbolTarget.T9.key)
            }
        }
        rule.mainClock.advanceTimeBy(3500)
        rule.onNodeWithTag("settings-search-anchor:九键滑动动作").assertIsDisplayed()
        for (digit in 1..9) key(digit).assertIsDisplayed().assertHasClickAction()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        rule.onNodeWithText("角标滑动方向").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("settings-search-anchor:九键滑动动作").performScrollTo().assertIsDisplayed()
    }

    @Test fun editInTwoTapsCancelAndRestoreOnlyOneKey() {
        val initial = mapOf("1.lower" to "select_all", "3.lower" to "paste", "8.lower" to "clipboard")
        show(true, initial)
        save("dark")
        key(2).performClick()
        rule.onNodeWithTag("t9-swipe-action-copy").performClick()
        key(2).assertTextContains("复制")
        assertEquals(initial + ("2.lower" to "copy"), LetterSwipeBindings.loadT9(rule.activity))
        save("assigned")
        key(2).performClick()
        rule.onNodeWithTag("t9-swipe-action-copy").assertIsSelected()
        save("picker", dialog = true)
        rule.onNodeWithText("取消").performClick()
        key(2).assertTextContains("复制").performClick()
        rule.onNodeWithTag("t9-swipe-reset").performClick()
        assertEquals(initial, LetterSwipeBindings.loadT9(rule.activity))
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h680dp-hdpi")
    fun narrowAndReversedShowsEveryKeyAndAllActions() {
        show(false, emptyMap(), reverse = true)
        key(2).assertContentDescriptionContains("下滑", substring = true)
        save("narrow")
        key(9).performClick()
        for (id in LetterSwipeBindings.actions.keys) rule.onNodeWithTag("t9-swipe-action-$id").assertIsDisplayed()
        save("narrow-picker", dialog = true)
        rule.onNodeWithTag("t9-swipe-action-clipboard").performClick()
        key(9).assertTextContains("剪贴板").assertContentDescriptionContains("剪贴板", substring = true)
        assertEquals(key(2).fetchSemanticsNode().size.height, key(9).fetchSemanticsNode().size.height)
        save("narrow-bound")
    }

    @Test fun flickDoesNotEraseOrMislabelReservedKeys() {
        show(true, mapOf("7.lower" to "cut", "2.lower" to "copy"), flick = true)
        key(7).assertContentDescriptionContains("已占用", substring = true).assertTextContains("剪切")
        key(2).assertContentDescriptionContains("下滑", substring = true)
        save("flick")
        key(9).performClick()
        rule.onNodeWithTag("t9-swipe-action-home").performClick()
        assertEquals(mapOf("7.lower" to "cut", "2.lower" to "copy", "9.lower" to "home"),
            LetterSwipeBindings.loadT9(rule.activity))
    }

    private fun save(name: String, dialog: Boolean = false) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        rule.waitForIdle()
        rule.runOnIdle {
            val view = if (dialog) android.view.inspector.WindowInspector.getGlobalWindowViews().last()
                else rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            File(out, "swipe-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
