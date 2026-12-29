package com.kingzcheung.xime.ui.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.keyboard.NavigationStripBelowCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 固定卡片比屏幕窄时，底下系统按钮那条只和卡片一样宽（11-03 平板实测：整屏宽的一条颜色和卡片不同，看着像没贴底）。
 * 「填满留空处」开着、或卡片还没量到时整宽。毛玻璃收到的范围和画出来的一样。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h300dp-mdpi")
class NavigationStripBelowCardTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun buttonUnderlayCoversOnlyTheGapBelowTheFixedCard() {
        val bitmap = android.graphics.Bitmap.createBitmap(360, 260, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val layer = com.kingzcheung.xime.service.ImeNavigationUnderlay()
        val paper = 0xFFEADCEB.toInt()
        val keyboard = 0xFF211E29.toInt()
        layer.setBounds(0, 0, 360, 260)
        layer.color = keyboard
        for (left in listOf(0, 40)) {
            canvas.drawColor(paper)
            val paint = android.graphics.Paint().apply { color = android.graphics.Color.RED; textSize = 20f }
            canvas.drawText("Host page text visible under buttons", 8f, 246f, paint)
            canvas.drawRect(left.toFloat(), 36f, 360f - left, 212f, android.graphics.Paint().apply { color = keyboard })
            layer.setCard(android.graphics.Rect(left, 36, 360 - left, 212))
            layer.draw(canvas)
            assertEquals(paper, bitmap.getPixel(180, 35))
            for (y in 212..259) assertEquals(keyboard, bitmap.getPixel(180, y))
            assertEquals(if (left == 0) keyboard else paper, bitmap.getPixel(0, 259))
            paint.color = android.graphics.Color.WHITE
            canvas.drawText("⌨", left + 22f, 242f, paint)
            canvas.drawText("⌄", 312f - left, 242f, paint)
            System.getenv("CYIME_RENDER_OUT")?.let { dir ->
                java.io.File(dir, "navigation-underlay-$left.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
        layer.setCard(null)
        canvas.drawColor(paper)
        layer.draw(canvas)
        assertEquals(paper, bitmap.getPixel(180, 250))
    }

    @Test fun stripFollowsANarrowCardAndFillsTheWidthOtherwise() {
        val follow = mutableStateOf(true)
        val card = mutableStateOf<Rect?>(null)
        var hostX = 0f
        var glass: android.graphics.Rect? = null
        rule.setContent {
            Box(Modifier.size(400.dp, 200.dp).onGloballyPositioned { hostX = it.positionInWindow().x }) {
                NavigationStripBelowCard(48.dp, card.value, follow.value, onBounds = { glass = it },
                    surface = Modifier.background(Color.Red))
            }
        }
        // 卡片还没量到：整宽。
        assertEquals(400f, rule.onNodeWithTag("navigation-strip").fetchSemanticsNode().size.width.toFloat(), 0.5f)
        // 居中 240 宽的卡片：这条和卡片同宽、同左边。
        rule.runOnIdle { card.value = Rect(hostX + 80f, 0f, hostX + 320f, 152f) }
        rule.waitForIdle()
        val strip = rule.onNodeWithTag("navigation-strip").fetchSemanticsNode()
        assertEquals(240f, strip.size.width.toFloat(), 0.5f)
        assertEquals(80f, strip.boundsInRoot.left, 0.5f)
        assertEquals(48f, strip.size.height.toFloat(), 0.5f)
        assertEquals(240, glass!!.width())
        assertEquals((hostX + 80f).toInt(), glass!!.left)
        // 「填满留空处」开着：整宽。
        rule.runOnIdle { follow.value = false }
        rule.waitForIdle()
        assertEquals(400f, rule.onNodeWithTag("navigation-strip").fetchSemanticsNode().size.width.toFloat(), 0.5f)
        assertEquals(400, glass!!.width())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun imageBottomEdgeSamplingReflectsActualBottomPixelsAndOverlay() {
        // 上半纯白、下半深黑的测试图：底边采样必须得到深色，而非上半白色或主题主色。
        val bmp = android.graphics.Bitmap.createBitmap(100, 100, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 100) {
            val c = if (y < 75) android.graphics.Color.WHITE else android.graphics.Color.rgb(20, 22, 28)
            for (x in 0 until 100) bmp.setPixel(x, y, c)
        }
        val bg = com.kingzcheung.xime.settings.BackgroundConfig(type = "image", fit = "fill")
        val sampled = com.kingzcheung.xime.ui.theme.sampleImageBottomEdgeColor(
            bmp, bg, isDark = false, fallbackColor = Color.White,
        )
        org.junit.Assert.assertTrue("深色底图应采出低亮度，实测 ${sampled.luminance()}", sampled.luminance() < 0.05f)
        assertEquals(false, com.kingzcheung.xime.ui.keyboard.useDarkNavigationIconsForBackdrop(false, systemDark = false, sampled.luminance()))

        // 全白底图叠 80% 黑色遮罩：最终底边仍偏深，请求浅色手势条。
        val whiteBmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        whiteBmp.eraseColor(android.graphics.Color.WHITE)
        val dimBg = com.kingzcheung.xime.settings.BackgroundConfig(
            type = "image", fit = "fill", overlayColor = 0x000000L, overlayAlpha = 0.8f,
        )
        val dimmed = com.kingzcheung.xime.ui.theme.sampleImageBottomEdgeColor(
            whiteBmp, dimBg, isDark = false, fallbackColor = Color.White,
        )
        org.junit.Assert.assertTrue("叠黑遮罩后亮度应低于 0.1，实测 ${dimmed.luminance()}", dimmed.luminance() < 0.1f)
    }
}
