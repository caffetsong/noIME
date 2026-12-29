package com.kingzcheung.xime.ui.render

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.phrases.QuickPhraseGroup
import com.kingzcheung.xime.phrases.QuickPhraseItem
import com.kingzcheung.xime.phrases.QuickPhraseState
import com.kingzcheung.xime.phrases.QuickPhraseStore
import com.kingzcheung.xime.ui.menubar.QuickPhraseBoardContent
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickPhraseBoardRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun render(name: String, themeId: String, dark: Boolean, state: QuickPhraseState, legacyCount: Int = 0) {
        rule.setContent {
            val palette = resolveKeyboardPalette(themeId, dark)
            XimeTheme(darkTheme = dark, themeId = themeId) {
                CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                    Box(Modifier.width(411.dp).height(280.dp).testTag("phrase-shot")) {
                        QuickPhraseBoardContent(
                            state = state,
                            legacyClipboardCount = legacyCount,
                            onSelectPhrase = {},
                            onAddPhrase = {},
                            onEditPhrase = {},
                            onDeletePhrase = {},
                            onTogglePin = {},
                            onMoveToGroup = { _, _ -> },
                            onReorderGroup = { _, _ -> },
                            onAddGroup = {},
                            onRenameGroup = {},
                            onDeleteGroup = {},
                            onTogglePrefixSuggest = {},
                            onToggleCloseAfterInsert = {},
                            onImportFromClipboard = {},
                            onImportFromCustomPhrases = {},
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("quick-phrase-board").assertIsDisplayed()
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        val bounds = rule.onNodeWithTag("phrase-shot", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use {
            Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun emptyStateShowsDirectAddAndLegacyImport() {
        render("phrases-empty-ios-light", "transparent_glass", dark = false, state = QuickPhraseState(), legacyCount = 4)
        rule.onNodeWithTag("phrases-empty-add").assertIsDisplayed()
        rule.onNodeWithTag("phrases-empty-import-legacy").assertIsDisplayed()
    }

    private fun sampleState(): QuickPhraseState {
        val work = QuickPhraseGroup("work", "工作")
        return QuickPhraseState(
            groups = listOf(QuickPhraseStore.DEFAULT_GROUP, work),
            items = listOf(
                QuickPhraseItem("p1", "987654321", code = "dh", pinned = true),
                QuickPhraseItem("p2", "浙江省杭州市西湖区文三路100号", code = "dz"),
                QuickPhraseItem("p3", "好的，稍后我发您确认一下。"),
            ),
        )
    }

    @Test fun populatedStateRendersInIosLight() {
        render("phrases-populated-ios-light", "transparent_glass", dark = false, state = sampleState())
        rule.onNodeWithText("987654321").assertIsDisplayed()
        rule.onNodeWithText("dh").assertIsDisplayed()
    }

    @Test fun populatedStateRendersInIosDark() {
        render("phrases-populated-ios-dark", "transparent_glass", dark = true, state = sampleState())
        rule.onNodeWithText("浙江省杭州市西湖区文三路100号").assertIsDisplayed()
        rule.onNodeWithText("dz").assertIsDisplayed()
    }

    @Test fun populatedStateRendersInPureBlack() {
        render("phrases-populated-pure-black", "monochrome", dark = true, state = sampleState())
        rule.onNodeWithText("好的，稍后我发您确认一下。").assertIsDisplayed()
    }
}
