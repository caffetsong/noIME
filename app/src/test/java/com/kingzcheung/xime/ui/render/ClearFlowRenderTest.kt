package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.ClearFlowLayout
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.LetterLayouts
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardLayout
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardExplicitWidth
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.settings.MiniatureKeyboard
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClearFlowRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @After fun cleanup() {
        LetterLayouts.setForTest(InputLanguage.ENGLISH, null)
    }

    private fun renderBoard(
        name: String,
        themeId: String,
        dark: Boolean,
        ascii: Boolean,
    ) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.reload(app)
        AppFonts.initialize(app)
        if (ascii) {
            LetterLayouts.setForTest(InputLanguage.ENGLISH, ClearFlowLayout.ID)
            KeysConfigHelper.applyLetterLayouts()
        }
        val vm = KeyboardViewModel(app)
        val schemaId = if (ascii) "rime_ice" else ClearFlowLayout.ID
        vm.resetKeyboard(ascii, schemaId)
        rule.setContent {
            val palette = resolveKeyboardPalette(themeId, dark)
            XimeTheme(darkTheme = dark, themeId = themeId) {
                CompositionLocalProvider(
                    LocalKeyboardExplicitWidth provides true,
                    LocalKeyboardPalette provides palette,
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(spaceNameFade = false),
                ) {
                    Box(
                        Modifier
                            .requiredSize(411.dp, 260.dp)
                            .background(palette.surface)
                            .testTag("clearflow-shot")
                    ) {
                        KeyboardLayout(
                            onKeyPress = {},
                            viewModel = vm,
                            callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                            uiState = KeyboardUiState(
                                currentSchemaId = schemaId,
                                schemaName = if (ascii) "英文" else "ClearFlow",
                                isAsciiMode = ascii,
                                themeId = themeId,
                                isDarkTheme = dark,
                            ),
                            isAsciiMode = ascii,
                            modifier = Modifier.requiredSize(411.dp, 260.dp),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("clearflow-keyboard").assertIsDisplayed()
        // 全部 26 个字母键、四角标点与双侧空格全部渲染且对齐。
        for (c in 'a'..'z') {
            rule.onNodeWithTag("qwerty-key:$c", useUnmergedTree = true).assertIsDisplayed()
        }
        listOf(
            "clearflow-space-left",
            "clearflow-space-right",
            "clearflow-mode-key",
            "clearflow-language-key",
            "clearflow-excl-key",
            "clearflow-ques-key",
            "clearflow-comma-key",
            "clearflow-period-key",
            "qwerty-delete-key",
            "qwerty-enter-key",
        ).forEach { rule.onNodeWithTag(it, useUnmergedTree = true).assertIsDisplayed() }

        fun leftX(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        // 正交对齐核验：第 2 列 q/o/r/s/p 左边缘完全一致；第 5 列 j/v/l/d/k 左边缘完全一致。
        val col2 = listOf("qwerty-key:q", "qwerty-key:o", "qwerty-key:r", "qwerty-key:s", "qwerty-key:p").map(::leftX)
        assertTrue("col 2 must align ortholinearly: $col2", col2.max() - col2.min() < 2f)
        val col5 = listOf("qwerty-key:j", "qwerty-key:v", "qwerty-key:l", "qwerty-key:d", "qwerty-key:k").map(::leftX)
        assertTrue("col 5 must align ortholinearly: $col5", col5.max() - col5.min() < 2f)
        // 左右空格均位于中心网格外侧。
        val leftSpace = rule.onNodeWithTag("clearflow-space-left", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val rightSpace = rule.onNodeWithTag("clearflow-space-right", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("left space must be tall (2 rows)", leftSpace.height > leftSpace.width * 1.2f)
        assertTrue("right space must match left space height", abs(leftSpace.height - rightSpace.height) < 2f)
        assertTrue("left space left of y", leftSpace.right <= leftX("qwerty-key:y") + 2f)
        assertTrue("right space right of u", rightSpace.left >= leftX("qwerty-key:u"))

        saveShot(name, "clearflow-shot")
    }

    private fun saveShot(name: String, tag: String) {
        val out = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        val b = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use {
            Bitmap.createBitmap(bitmap, b.left.toInt(), b.top.toInt(), b.width.toInt(), b.height.toInt())
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun renderChineseDark() = renderBoard("clearflow-zh-dark", "transparent_glass", dark = true, ascii = false)

    @Test fun renderChineseLight() = renderBoard("clearflow-zh-light", "transparent_glass", dark = false, ascii = false)

    @Test fun renderEnglishLight() = renderBoard("clearflow-en-light", "soft_blue", dark = false, ascii = true)

    @Test fun squareSnapHeightRendersActualSquareCenterKeys() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.reload(app)
        AppFonts.initialize(app)
        val vm = KeyboardViewModel(app)
        vm.resetKeyboard(false, ClearFlowLayout.ID)

        val widthDp = 411f
        val snap = com.kingzcheung.xime.ui.keyboard.KeyboardSquareSnap.forLayout(
            com.kingzcheung.xime.settings.LayoutKind.ALPHABETIC,
            split = false,
            keyRows = ClearFlowLayout.preset.typingRows(),
        )!!
        val spacing = KeysConfigHelper.getKeyboardKeyConfig().spacingFor(snap.section)
        val squarePanelDp = snap.squareTotalHeightPx(
            com.kingzcheung.xime.ui.keyboard.ResizeRect(0f, 500f, widthDp, 891f),
            density = 1f,
            extra = 0f,
            floating = false,
            spacing = spacing,
        )!!
        val toolbarDp = com.kingzcheung.xime.ui.keyboard.candidateBarHeightDp(
            com.kingzcheung.xime.ui.keyboard.candidateBarScale(widthDp, squarePanelDp),
        )
        val bodyHeightDp = squarePanelDp - toolbarDp
        val density = app.resources.displayMetrics.density

        rule.setContent {
            val palette = resolveKeyboardPalette("transparent_glass", true)
            XimeTheme(darkTheme = true, themeId = "transparent_glass") {
                CompositionLocalProvider(
                    LocalKeyboardExplicitWidth provides true,
                    LocalKeyboardPalette provides palette,
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(spaceNameFade = false),
                ) {
                    Box(
                        Modifier
                            .requiredSize(widthDp.dp, bodyHeightDp.dp)
                            .background(palette.surface)
                            .testTag("clearflow-square-shot"),
                    ) {
                        KeyboardLayout(
                            onKeyPress = {},
                            viewModel = vm,
                            callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                            uiState = KeyboardUiState(
                                currentSchemaId = ClearFlowLayout.ID,
                                schemaName = "ClearFlow",
                                isAsciiMode = false,
                                themeId = "transparent_glass",
                                isDarkTheme = true,
                            ),
                            isAsciiMode = false,
                            modifier = Modifier.requiredSize(widthDp.dp, bodyHeightDp.dp),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        val expectedMetrics = com.kingzcheung.xime.ui.keyboard.keyboardGridMetrics(
            policy = com.kingzcheung.xime.ui.keyboard.KeyVisualPolicy.Qwerty
                .withSpacing(com.kingzcheung.xime.ui.keyboard.KeySpacings.current)
                .copy(maxKeyWidth = Float.MAX_VALUE),
            availableWidthDp = widthDp,
            availableHeightDp = bodyHeightDp,
            columns = 8.5f,
            rows = 5f,
            horizontalInsetDp = 8f,
            allowShrink = false,
            growthSpacing = spacing,
        )
        val gapX = com.kingzcheung.xime.ui.keyboard.resolvedVisualGap(spacing.first, expectedMetrics.insetX ?: 0f)
        val gapY = com.kingzcheung.xime.ui.keyboard.resolvedVisualGap(spacing.second, expectedMetrics.insetY ?: 0f) +
            2f * expectedMetrics.extraInsetY
        for (letter in listOf("q", "w", "t", "a", "e", "n", "k")) {
            val bounds = rule.onNodeWithTag("qwerty-key:$letter", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val cellWidthDp = bounds.width / density
            val cellHeightDp = bounds.height / density
            val capWidthDp = cellWidthDp - gapX
            val capHeightDp = cellHeightDp - gapY
            assertTrue(
                "ClearFlow key '$letter' should be visually square at snapped height: cap=${capWidthDp}x${capHeightDp}dp (cell=${cellWidthDp}x${cellHeightDp}dp)",
                abs(capWidthDp - capHeightDp) < 1.0f,
            )
        }
        saveShot("clearflow-square-snap", "clearflow-square-shot")
    }

    @Test fun renderSettingsMiniature() {
        rule.setContent {
            MaterialTheme {
                Box(
                    Modifier
                        .requiredSize(160.dp, 96.dp)
                        .background(Color(0xFF1F2227))
                        .padding(6.dp)
                        .testTag("clearflow-mini")
                ) {
                    MiniatureKeyboard(
                        rows = ClearFlowLayout.preset.typingRows(),
                        letterLayout = true,
                        contentColor = Color.White,
                        modifier = Modifier,
                    )
                }
            }
        }
        rule.waitForIdle()
        saveShot("clearflow-miniature", "clearflow-mini")
    }
}
