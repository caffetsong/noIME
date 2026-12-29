package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.data.ExpressionPanelMemory
import com.kingzcheung.xime.data.RecentUsageStore
import com.kingzcheung.xime.keyboard.KeyboardDimensions
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.EmojiKeyboardLayout
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * 表情肤色选择气泡：
 * 1. 锁定在表情页时，长按弹出肤色气泡后可连续多次点选同肤色或不同肤色，不自动关闭；点胶囊外关闭且不误触底层表情。
 * 2. 解锁（选完回打字键盘）时，点选肤色后正常关闭气泡并返回。
 * 3. 与键盘长按气泡共用三层圆胶囊样式（50dp 高度、抬升底色、实心主题强调色圆盘、压暗遮罩）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h260dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EmojiSkinToneBubbleRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun restoreClock() {
        rule.mainClock.autoAdvance = true
    }

    private fun capture(name: String): Bitmap {
        ShadowLooper.idleMainLooper()
        val decor = rule.activity.window.decorView
        val out = Bitmap.createBitmap(decor.width.coerceAtLeast(1), decor.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(out))
        val dir = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }
        if (dir != null) {
            val outDir = File(dir).apply { mkdirs() }
            File(outDir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return out
    }

    private fun longPressAndRelease(emoji: String) {
        val gridCell = rule.onNode(
            hasText(emoji) and hasAnyAncestor(hasTestTag("emoji-pages")),
            useUnmergedTree = true,
        )
        rule.mainClock.autoAdvance = false
        gridCell.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(700L)
        rule.waitForIdle()
        gridCell.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(450L)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    @Test fun skinToneBubbleSupportsRepeatedTapsAndSharesUnifiedCapsuleStyle() {
        val context = rule.activity
        KeyboardThemes.initFromConfig(context.application)
        AppFonts.initialize(context.application)
        ExpressionPanelMemory.setKaomojiMode(context, false)
        ExpressionPanelMemory.setEmojiPage(context, "最近使用")
        SettingsPreferences.setEmojiReturnAfterPickEnabled(context, false)
        listOf("👋", "🤚", "🖐️", "✋", "🖖", "🫱", "🫲", "👌", "🤌", "🤏", "✌️", "👍")
            .forEach { RecentUsageStore.record(context, RecentUsageStore.KEY_RECENT_EMOJIS, it) }

        val output = mutableListOf<String>()
        var closed = 0
        val dark = mutableStateOf(true)
        var densityPx = 3f

        rule.setContent {
            densityPx = LocalDensity.current.density
            val themeId = if (dark.value) "ocean_blue" else "light"
            val palette = resolveKeyboardPalette(themeId, dark.value)
            val keyBg = palette.key
            val specialBg = palette.function
            CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                MaterialTheme {
                    Box(Modifier.requiredSize(412.dp, 260.dp).background(palette.surface).testTag("emoji-root")) {
                        EmojiKeyboardLayout(
                            onEmojiSelect = output::add,
                            onBack = { closed++ },
                            backgroundColor = palette.surface,
                            textColor = palette.text,
                            accentColor = palette.accent,
                            keyBgColor = keyBg,
                            specialKeyBackgroundColor = specialBg,
                            specialKeyTextColor = palette.functionText,
                        )
                    }
                }
            }
        }

        // 1. 长按 🖖 弹出统一长按圆胶囊气泡
        longPressAndRelease("🖖")
        val capsule = rule.onNodeWithTag("emoji-skin-tones").assertIsDisplayed()
        val capsuleBounds = capsule.fetchSemanticsNode().boundsInRoot
        val expectedHeightPx = KeyboardDimensions.BubbleHeightDown.value * densityPx
        assertEquals("肤色气泡应与键盘长按胶囊同高（50dp）", expectedHeightPx, capsuleBounds.height, 2f)
        for (i in 0..5) {
            rule.onNodeWithTag("emoji-skin-tone:$i").assertIsDisplayed()
        }

        // 2. 锁定模式下连续点选 🖖🏿 三次 + 🖖🏽 一次：气泡始终保持打开，不中断连打
        repeat(3) {
            rule.onNodeWithTag("emoji-skin-tone:5").assertIsDisplayed().performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("emoji-skin-tones").assertIsDisplayed()
        }
        rule.onNodeWithTag("emoji-skin-tone:3").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("emoji-skin-tones").assertIsDisplayed()
        assertEquals(listOf("🖖🏿", "🖖🏿", "🖖🏿", "🖖🏽"), output)
        assertEquals(0, closed)

        // 留图核对深色主题三层圆胶囊视觉（压暗遮罩 + 50dp 抬升胶囊 + 实心主题圆盘）
        rule.onNodeWithTag("emoji-skin-tone:5").performClick()
        rule.waitForIdle()
        capture("emoji-skin-tone-dark")

        // 3. 点气泡外区域关闭，且不误触底层表情
        val countBeforeDismiss = output.size
        rule.onNodeWithTag("emoji-skin-tone-dismiss").performTouchInput {
            click(Offset(12f, height - 12f))
        }
        rule.waitForIdle()
        rule.onNodeWithTag("emoji-skin-tones").assertDoesNotExist()
        assertEquals(countBeforeDismiss, output.size)

        // 4. 切浅色主题再次核对渲染，且检查解锁模式（选完回打字键盘）点一次即收起并返回
        dark.value = false
        rule.waitForIdle()
        longPressAndRelease("🖖")
        rule.onNodeWithTag("emoji-skin-tone:5").assertIsDisplayed().performClick()
        rule.waitForIdle()
        capture("emoji-skin-tone-light")

        // 点外侧关闭后再切解锁模式
        rule.onNodeWithTag("emoji-skin-tone-dismiss").performTouchInput {
            click(Offset(12f, height - 12f))
        }
        rule.waitForIdle()
        rule.onNodeWithTag("emoji-lock").performClick()
        rule.waitForIdle()
        assertTrue(SettingsPreferences.isEmojiReturnAfterPickEnabled(context))

        longPressAndRelease("🖖")
        rule.onNodeWithTag("emoji-skin-tone:5").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("emoji-skin-tones").assertDoesNotExist()
        assertEquals(1, closed)
    }

    @Test fun pressHoldDragAndReleaseSelectsHighlightedSkinToneVariant() {
        val context = rule.activity
        KeyboardThemes.initFromConfig(context.application)
        AppFonts.initialize(context.application)
        ExpressionPanelMemory.setKaomojiMode(context, false)
        ExpressionPanelMemory.setEmojiPage(context, "最近使用")
        SettingsPreferences.setEmojiReturnAfterPickEnabled(context, false)
        listOf("👋", "🤚", "🖐️", "✋", "🖖", "👌", "✌️", "👍")
            .forEach { RecentUsageStore.record(context, RecentUsageStore.KEY_RECENT_EMOJIS, it) }

        val output = mutableListOf<String>()
        val palette = resolveKeyboardPalette("soft_sage", false)
        rule.setContent {
            CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                MaterialTheme {
                    Box(Modifier.requiredSize(412.dp, 260.dp).background(palette.surface).testTag("emoji-root")) {
                        EmojiKeyboardLayout(
                            onEmojiSelect = output::add,
                            onBack = {},
                            backgroundColor = palette.surface,
                            textColor = palette.text,
                            accentColor = palette.accent,
                            keyBgColor = palette.key,
                            specialKeyBackgroundColor = palette.function,
                            specialKeyTextColor = palette.functionText,
                        )
                    }
                }
            }
        }

        val gridCell = rule.onNode(
            hasText("👋") and hasAnyAncestor(hasTestTag("emoji-pages")),
            useUnmergedTree = true,
        )
        val cellBounds = gridCell.fetchSemanticsNode().boundsInRoot
        rule.mainClock.autoAdvance = false
        gridCell.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(700L)
        rule.waitForIdle()

        // 不松手横向拖动到第 4 格（👋🏽，slot 3），高亮圆盘跟随手指移动，松手直接上屏 👋🏽
        val slot3Bounds = rule.onNodeWithTag("emoji-skin-tone:3").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val localTarget = Offset(
            slot3Bounds.center.x - cellBounds.left,
            cellBounds.height / 2f,
        )
        gridCell.performTouchInput { moveTo(localTarget) }
        rule.mainClock.advanceTimeBy(300L)
        rule.waitForIdle()
        capture("emoji-skin-tone-drag")

        gridCell.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        assertEquals(listOf("👋🏽"), output)
        rule.onNodeWithTag("emoji-skin-tones").assertDoesNotExist()
    }
}
