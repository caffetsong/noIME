package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.KeyEffectPreferences
import com.kingzcheung.xime.settings.KeyFaceLight
import com.kingzcheung.xime.settings.PerformanceCosts
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.settings.KeyVisualEffectSettings
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.KeyEffectSettingsViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w410dp-h700dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyFeedbackRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun keyLightingHasOneControlAndPreviewRespondsWithoutChangingOtherEffects() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val model = KeyEffectSettingsViewModel(app)
        val prefs = SettingsPreferences.getPrefsPublic(app)
        val original = model.uiState.value
        val idle = SettingsPreferences.getSttEngineIdleMinutes(app)
        val bubble = SettingsPreferences.shouldShowPressBubble(app)
        var dark by mutableStateOf(false)
        rule.setContent {
            XimeTheme(darkTheme = dark) {
                val state by model.uiState.collectAsState()
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
                    KeyVisualEffectSettings(state, model::setFaceLight, model::setKeyAnimationEnabled,
                        model::setGapLightEnabled, model::setGapLight)
                }
            }
        }
        val key = rule.onNodeWithText("A", useUnmergedTree = true)
        fun frame(name: String): Bitmap {
            rule.waitForIdle()
            val rect = key.fetchSemanticsNode().boundsInWindow
            val view = rule.activity.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { view.draw(android.graphics.Canvas(image)) }
            System.getenv("CYIME_RENDER_OUT")?.let {
                File(it).mkdirs()
                File(it, "feedback-$name.png").outputStream().use { stream ->
                    image.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
            return Bitmap.createBitmap(image, rect.center.x.toInt() - 42, rect.center.y.toInt() - 36, 84, 72)
        }
        // 三行「性能开销」在后台读完才显示，会把下面的预览键往下推。先等它们出来，免得夹在按下前后两张图之间。
        rule.waitUntil(20_000) {
            listOf(PerformanceCosts.Item.KEY_GLOW, PerformanceCosts.Item.KEY_ANIMATION, PerformanceCosts.Item.KEY_GAP_LIGHT).all {
                rule.onAllNodes(hasTestTag("perf-cost:${it.id}"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        listOf("按下亮起", "键内炫光", "按键动效").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        rule.onAllNodes(isSelectable()).assertCountEquals(3)
        model.setKeyAnimationEnabled(false)
        model.setGapLightEnabled(false)
        for ((label, id) in listOf("关闭" to "off", "仅亮灭" to "simple", "炫光" to "glow")) {
            rule.onNodeWithText(label).performClick()
            rule.waitForIdle()
            val input = KeyboardInputPreferences.read(app)
            assertEquals(id != "off", input.keyHighlightEnabled)
            rule.onNodeWithText(label).assertIsSelected()
            rule.onAllNodes(isSelected()).assertCountEquals(1)
            assertFalse(input.keyAnimationEnabled)
            assertEquals(id == "glow", input.keyGlowEnabled)
            assertFalse(input.gapLight.enabled)
            assertEquals(original.soundEnabled, model.uiState.value.soundEnabled)
            assertEquals(original.hapticMode, model.uiState.value.hapticMode)
            assertEquals(idle, SettingsPreferences.getSttEngineIdleMinutes(app))
            assertEquals(bubble, SettingsPreferences.shouldShowPressBubble(app))
            val before = frame("$id-before")
            key.performTouchInput { down(center) }
            val held = frame("$id-down")
            key.performTouchInput { up() }
            val after = frame("$id-up")
            assertEquals(id, id == "off", before.sameAs(held))
            assertTrue(id, before.sameAs(after))
        }
        rule.runOnIdle { dark = true }
        rule.onNodeWithText("关闭").performClick().assertIsSelected()
        frame("off-dark")
        rule.onNodeWithText("炫光").performClick()
        rule.onNodeWithText("键帽回弹").performClick()
        rule.onNodeWithText("炫光").assertIsSelected()
        rule.onNodeWithText("键缝动效").performClick()
        rule.onNodeWithText("炫光").assertIsSelected()
        val gap = model.uiState.value.gapLight
        assertTrue(gap.enabled)
        for (label in listOf("关闭", "仅亮灭", "炫光")) {
            rule.onNodeWithText(label).performClick().assertIsSelected()
            for (other in listOf("关闭", "仅亮灭", "炫光") - label) rule.onNodeWithText(other).assertIsNotSelected()
            assertTrue(KeyEffectPreferences.animationEnabled(prefs))
            assertEquals(gap, KeyboardInputPreferences.read(app).gapLight)
        }
        assertEquals(KeyFaceLight.GLOW, KeyFaceLight.from(highlight = false, glow = true))
    }
}
