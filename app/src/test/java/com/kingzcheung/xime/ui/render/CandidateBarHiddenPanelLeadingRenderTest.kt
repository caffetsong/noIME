package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import java.io.File
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.keyboard.ToolbarButtonItem
import com.kingzcheung.xime.ui.keyboard.CandidateBar
import com.kingzcheung.xime.ui.keyboard.CandidateBarCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidateBarState
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CandidateBarHiddenPanelLeadingRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        KeyboardThemes.initFromConfig(context)
    }

    @Test fun hiddenActivePanelsStackAtLeadingSlotAndCloseInLifoOrder() {
        val closed = mutableListOf<String>()
        val stack = mutableStateListOf<ToolbarAction>()
        lateinit var hwAction: ToolbarAction
        lateinit var phrasesAction: ToolbarAction
        hwAction = ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.HANDWRITING_LOOKUP), active = true) {
            closed += "handwriting"
            stack.remove(hwAction)
        }
        phrasesAction = ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.PHRASES), active = true) {
            closed += "phrases"
            stack.remove(phrasesAction)
        }
        stack.add(hwAction)
        stack.add(phrasesAction)

        val palette = resolveKeyboardPalette("soft_blue", dark = true)
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardPalette provides palette,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(),
            ) {
                Box(Modifier.width(400.dp).height(44.dp)) {
                    CandidateBar(
                        state = CandidateBarState.Idle,
                        page = KeyboardPage.Main(MainType.HANDWRITING),
                        toolbarActions = listOf(
                            ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.EMOJI)) {},
                            ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.CLIPBOARD)) {},
                        ),
                        hiddenActivePanels = stack.toList(),
                        visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent, palette.selectedText, true, palette.key),
                        callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onBack = {}, onLogoClick = {}, onHideKeyboard = {}),
                    )
                }
            }
        }

        // 双层叠层：顶层是后触发的常用语，底层是先触发的手写
        rule.onNodeWithTag("toolbar-leading").assertIsDisplayed()
        rule.onNodeWithTag("toolbar-leading-hidden:phrases", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("toolbar-leading-stack-layer:handwriting_lookup", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("toolbar-leading-stack:2", useUnmergedTree = true).assertIsDisplayed()

        // 点击最左侧 -> 关闭顶层常用语，露出底层手写
        rule.onNodeWithTag("toolbar-leading").performClick()
        rule.waitForIdle()
        assertEquals(listOf("phrases"), closed)
        rule.onNodeWithTag("toolbar-leading-hidden:handwriting_lookup", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("toolbar-leading-stack:1", useUnmergedTree = true).assertIsDisplayed()

        // 再次点击 -> 关闭手写
        rule.onNodeWithTag("toolbar-leading").performClick()
        rule.waitForIdle()
        assertEquals(listOf("phrases", "handwriting"), closed)
    }

    @Test fun renderHiddenPanelLeadingStackPreview() {
        val out = System.getenv("CYIME_RENDER_OUT")
        org.junit.Assume.assumeTrue(!out.isNullOrEmpty())
        val palette = resolveKeyboardPalette("soft_blue", dark = true)
        val hw = ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.HANDWRITING_LOOKUP), active = true) {}
        val edit = ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.EDIT), active = true) {}
        val phrases = ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.PHRASES), active = true) {}
        val baseActions = listOf(
            ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.SCHEMA)) {},
            ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.EMOJI)) {},
            ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.CLIPBOARD)) {},
            ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.VOICE)) {},
        )
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardPalette provides palette,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(),
            ) {
                Column(Modifier.background(Color(0xFF16161C)).padding(8.dp)) {
                    for (stack in listOf(listOf(hw), listOf(hw, phrases), listOf(hw, edit, phrases))) {
                        Box(Modifier.width(380.dp).height(44.dp).background(Color(0xFF1E1E26))) {
                            CandidateBar(
                                state = CandidateBarState.Idle,
                                page = KeyboardPage.Main(MainType.HANDWRITING),
                                toolbarActions = baseActions,
                                hiddenActivePanels = stack,
                                visuals = CandidateBarVisuals(Color.Transparent, palette.candidateText, Color.Gray, palette.accent, palette.selectedText, true, palette.key),
                                callbacks = CandidateBarCallbacks(onCandidateSelect = {}, onBack = {}, onLogoClick = {}, onHideKeyboard = {}),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        File(out!!).mkdirs()
        File(out, "hidden-panel-leading.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
