package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.keyboard.CandidateBar
import com.kingzcheung.xime.ui.keyboard.CandidateBarCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidateBarState
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.ScaledCandidateBar
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w700dp-h400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardPreviewBarRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun `大屏缩小键盘时剪贴板预览胶囊上下外边距充足且内部不过宽`() {
        val state = CandidateBarState.ClipboardDisplay(
            candidates = listOf("结论先说：PUMP 上我们比 CLaP 高，主要是评价指标造成的，不能当作方法提升"),
        )
        val visuals = CandidateBarVisuals(
            backgroundColor = Color(0xFF1E2024),
            textColor = Color(0xFFE8EAED),
            accentColor = Color(0xFFD6DCE5),
            dividerColor = Color(0xFF3C4047),
            preeditBackgroundColor = Color(0xFF3C4047),
        )
        val callbacks = CandidateBarCallbacks(
            onCandidateSelect = {},
            onDismissClipboardPreview = {},
            onOpenClipboard = {},
            onHideKeyboard = {},
        )

        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(640.dp).testTag("clipboard-bar-host")) {
                    ScaledCandidateBar(scale = 1f) {
                        CandidateBar(
                            state = state,
                            visuals = visuals,
                            callbacks = callbacks,
                        )
                    }
                }
            }
        }

        rule.waitForIdle()
        val density = rule.activity.resources.displayMetrics.density
        val barBounds = rule.onNodeWithTag("clipboard-bar-host", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val pillBounds = rule.onNodeWithTag("clipboard-preview-pill", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        val barHeightDp = barBounds.height / density
        val pillHeightDp = pillBounds.height / density
        val topMarginDp = (pillBounds.top - barBounds.top) / density
        val bottomMarginDp = (barBounds.bottom - pillBounds.bottom) / density

        assertTrue("栏高应保持约 44dp，实际=$barHeightDp", barHeightDp in 43f..46f)
        assertTrue("复制胶囊高度应紧凑（约 32dp），实际=$pillHeightDp", pillHeightDp in 30f..34f)
        assertTrue("胶囊顶部外边距应至少 5dp，实际=$topMarginDp", topMarginDp >= 5f)
        assertTrue("胶囊底部外边距应至少 5dp，实际=$bottomMarginDp", bottomMarginDp >= 5f)

        System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { outDir ->
            val root = rule.activity.window.decorView
            val full = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(android.graphics.Canvas(full)) }
            val crop = Bitmap.createBitmap(
                full,
                barBounds.left.toInt().coerceAtLeast(0),
                barBounds.top.toInt().coerceAtLeast(0),
                barBounds.width.toInt().coerceIn(1, full.width),
                barBounds.height.toInt().coerceIn(1, full.height),
            )
            val dir = File(outDir).apply { mkdirs() }
            File(dir, "clipboard-preview-bar.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
