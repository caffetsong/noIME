package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.SchemaInfo
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LanguageMenuCard
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SwipeState
import com.kingzcheung.xime.ui.keyboard.drawSwipeBubble
import com.kingzcheung.xime.ui.keyboard.frostedKeyColor
import com.kingzcheung.xime.ui.keyboard.languageMenuColors
import com.kingzcheung.xime.ui.keyboard.measureSwipeBubble
import com.kingzcheung.xime.ui.keyboard.resolveFloatingGlassCapsuleSurface
import com.kingzcheung.xime.ui.keyboard.resolveLongPressAccentColor
import com.kingzcheung.xime.ui.keyboard.resolveLongPressCapsuleSurface
import com.kingzcheung.xime.ui.settings.CustomImageVeilSlider
import com.kingzcheung.xime.ui.settings.FrostedThemeControls
import com.kingzcheung.xime.ui.theme.CustomImageTheme
import com.kingzcheung.xime.ui.theme.KeyboardPalette
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LiquidGlass
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w920dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingGlassPopupsRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    @After fun cleanup() {
        SettingsPreferences.setGlassLiquid(appContext, false)
        LiquidGlass.rebind(appContext)
        CustomImageTheme.resetVeil(appContext)
    }

    @Test fun presetDefaultsAndFloatingGlassColorsFollowSpec() {
        val lightPreset = FrostedGlassConfig.defaults(isDark = false, enabled = true)
        val darkPreset = FrostedGlassConfig.defaults(isDark = true, enabled = true)
        assertEquals(0.70f, lightPreset.backgroundOpacity, 1e-4f)
        assertEquals(0.30f, lightPreset.keyOpacity, 1e-4f)
        assertEquals(0.70f, darkPreset.backgroundOpacity, 1e-4f)
        assertEquals(0.30f, darkPreset.keyOpacity, 1e-4f)
        assertEquals(0.30f, CustomImageTheme.veil(appContext, dark = false), 1e-4f)
        assertEquals(0.70f, CustomImageTheme.veil(appContext, dark = true), 1e-4f)

        KeyboardThemes.initFromConfig(appContext)
        for (dark in listOf(false, true)) {
            val palette = resolveKeyboardPalette("transparent_glass", dark)
            val preset = FrostedGlassConfig.defaults(dark, enabled = true)
            val menuGlass = languageMenuColors(palette, Color.White, Color.Black, Color.Blue, preset, blurBehind = true)
            assertTrue("glass language menu should be visibly translucent (dark=$dark): ${menuGlass.surface.alpha}",
                menuGlass.surface.alpha in 0.45f..0.68f)

            val capsuleBlur = resolveFloatingGlassCapsuleSurface(
                palette.function, palette.background, palette.text, dark, preset, blurBehind = true,
            )
            assertTrue("glass symbol capsule over blur should be visibly translucent (dark=$dark): ${capsuleBlur.alpha}",
                capsuleBlur.alpha in 0.45f..0.66f)

            val capsuleFallback = resolveFloatingGlassCapsuleSurface(
                palette.function, palette.background, palette.text, dark, preset, blurBehind = false,
            )
            assertTrue("glass symbol capsule without blur window remains frosted translucent (dark=$dark): ${capsuleFallback.alpha}",
                capsuleFallback.alpha in 0.68f..0.90f)
        }
    }

    @Test fun frostedThemeControlsRestoreDefaultsButtonResetsTo70And30() {
        var draft by mutableStateOf(FrostedGlassConfig(enabled = true, blurRadiusDp = 26f, backgroundOpacity = 0.44f, keyOpacity = 0.81f, lightPanelCustom = true))
        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                Surface {
                    Column(Modifier.width(360.dp).padding(16.dp)) {
                        FrostedThemeControls(draft, isDark = false, blurAvailable = true, themeId = "transparent_glass") {
                            draft = it
                        }
                    }
                }
            }
        }
        rule.onNodeWithText("44%").assertExists()
        rule.onNodeWithText("81%").assertExists()
        rule.onNodeWithText("恢复默认").performClick()
        rule.waitForIdle()
        assertEquals(10f, draft.blurRadiusDp, 1e-4f)
        assertEquals(0.70f, draft.backgroundOpacity, 1e-4f)
        assertEquals(0.30f, draft.keyOpacity, 1e-4f)
        assertEquals(false, draft.lightPanelCustom)
        rule.onNodeWithText("70%").assertExists()
        rule.onNodeWithText("30%").assertExists()
    }

    private fun drawKeyboardBackdrop(palette: KeyboardPalette, glass: FrostedGlassConfig, dark: Boolean, w: Int, h: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xFF0EA5E9.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt(), 0xFFEC4899.toInt()),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        val veilAlpha = if (glass.enabled) (if (dark) 0.70f else 0.30f) else 1f
        paint.color = palette.background.copy(alpha = veilAlpha).toArgb()
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.textSize = 15f
        paint.textAlign = android.graphics.Paint.Align.CENTER
        listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM", "123 ， 空格 。 语言 ↵").forEachIndexed { r, row ->
            val tokens = if (r < 3) row.map { it.toString() } else row.split(" ")
            tokens.forEachIndexed { c, token ->
                val cellW = if (r < 3) 24f else 38f
                val x = 6f + c * (cellW + 4f)
                val y = 18f + r * 48f
                if (x + cellW < w - 4f) {
                    paint.color = frostedKeyColor(palette.key, palette.text, glass).toArgb()
                    canvas.drawRoundRect(x, y, x + cellW, y + 42f, 6f, 6f, paint)
                    paint.color = palette.text.toArgb()
                    canvas.drawText(token, x + cellW / 2f, y + 26f, paint)
                }
            }
        }
        return bitmap
    }

    private fun boxBlur(source: Bitmap, radius: Int): Bitmap {
        val w = source.width
        val h = source.height
        var px = IntArray(w * h).also { source.getPixels(it, 0, w, 0, 0, w, h) }
        fun pass(src: IntArray, horizontal: Boolean): IntArray {
            val out = IntArray(src.size)
            val n = if (horizontal) w else h
            val lines = if (horizontal) h else w
            for (line in 0 until lines) for (i in 0 until n) {
                var a = 0; var r = 0; var g = 0; var b = 0; var count = 0
                for (k in (i - radius).coerceAtLeast(0)..(i + radius).coerceAtMost(n - 1)) {
                    val p = src[if (horizontal) line * w + k else k * w + line]
                    a += p ushr 24; r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255; count++
                }
                out[if (horizontal) line * w + i else i * w + line] =
                    ((a / count) shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
            }
            return out
        }
        repeat(3) { px = pass(pass(px, true), false) }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    @Test fun renderFloatingGlassPopupsAndPresets() {
        val out = System.getenv("CYIME_RENDER_OUT")
        AppFonts.initialize(appContext)
        KeyboardThemes.initFromConfig(appContext)
        val schemas = listOf(
            SchemaInfo("zh", "中文", "", "", "", language = InputLanguage.CHINESE),
            SchemaInfo("en", "English", "", "", "", language = InputLanguage.ENGLISH),
            SchemaInfo("ja", "日本語", "", "", "", language = InputLanguage.JAPANESE),
        )
        val modes = listOf(
            Triple("plain", "不透明", false to false),
            Triple("glass", "玻璃 (70%/30%)", true to false),
            Triple("liquid", "液态玻璃 (70%/30%)", true to true),
        )
        val cellW = 290.dp
        val cellH = 225.dp

        var liquidToggle by mutableStateOf(false)
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            Column(Modifier.background(Color(0xFF20232A)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (dark in listOf(false, true)) {
                    val palette = resolveKeyboardPalette("transparent_glass", dark)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((modeId, modeLabel, flags) in modes) {
                            val (glassOn, isLiquid) = flags
                            val glass = FrostedGlassConfig.defaults(dark, enabled = glassOn)
                            val sharp = remember(dark, modeId) { drawKeyboardBackdrop(palette, glass, dark, 290, 225) }
                            val blurred = remember(dark, modeId) { boxBlur(sharp, 10) }

                            val rawKey = palette.function
                            val capsuleBg = if (glassOn) {
                                resolveFloatingGlassCapsuleSurface(rawKey, palette.background, palette.text, dark, glass, blurBehind = true)
                            } else {
                                resolveLongPressCapsuleSurface(rawKey, palette.surface, dark)
                            }
                            val accent = resolveLongPressAccentColor(palette.accent, capsuleBg.copy(alpha = 1f), dark)
                            val bubbleData = remember(dark, modeId) {
                                measureSwipeBubble(
                                    swipeState = SwipeState(
                                        isLongPress = true,
                                        longPressItems = listOf("…", "—", "～", "·"),
                                        selectedLongPressIndex = 1,
                                    ),
                                    keyBounds = Rect(20f, 92f, 56f, 134f),
                                    keyBackgroundColor = capsuleBg,
                                    keyTextColor = palette.text,
                                    accentColor = accent,
                                    keyWidth = 0f,
                                    keyboardWidth = 290f,
                                    density = density,
                                    referenceHeightDp = 56f,
                                    glassEnabled = glassOn,
                                    liquidGlass = isLiquid,
                                    isDark = dark,
                                )!!
                            }

                            Column {
                                Text(
                                    text = "iOS·${if (dark) "深色(遮罩70%)" else "浅色(遮罩30%)"} · $modeLabel",
                                    fontSize = 11.sp,
                                    color = Color.White,
                                    modifier = Modifier.padding(bottom = 3.dp),
                                )
                                Box(Modifier.size(cellW, cellH).clip(RoundedCornerShape(10.dp))) {
                                    Image(sharp.asImageBitmap(), null, Modifier.fillMaxSize())
                                    if (glassOn) {
                                        // 1) 长按符号胶囊背后的模糊窗
                                        val capX = (bubbleData.boxLeft + bubbleData.pathBodyLeft).dp
                                        val capY = bubbleData.boxTop.dp
                                        val capW = bubbleData.pathBodyWidth.dp
                                        val capH = bubbleData.bodyHeightPx.dp
                                        Box(Modifier.offset(capX, capY).size(capW, capH).clip(CircleShape)) {
                                            Image(
                                                blurred.asImageBitmap(),
                                                null,
                                                Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                                                    .offset(-capX, -capY)
                                                    .requiredSize(cellW, cellH),
                                            )
                                        }
                                        // 2) 长按语言菜单背后的模糊窗
                                        Box(Modifier.offset(128.dp, 68.dp).size(154.dp, 148.dp).clip(RoundedCornerShape(12.dp))) {
                                            Image(
                                                blurred.asImageBitmap(),
                                                null,
                                                Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                                                    .offset(-128.dp, -68.dp)
                                                    .requiredSize(cellW, cellH),
                                            )
                                        }
                                    }
                                    // 绘制长按输入符号的悬浮胶囊
                                    Canvas(Modifier.fillMaxSize()) {
                                        drawSwipeBubble(bubbleData)
                                    }
                                    // 绘制长按语言键菜单（同步切换 LiquidGlass 状态供组合读取）
                                    SettingsPreferences.setGlassLiquid(appContext, isLiquid)
                                    LiquidGlass.rebind(appContext)
                                    @Suppress("UNUSED_EXPRESSION") liquidToggle
                                    CompositionLocalProvider(
                                        LocalKeyboardPalette provides palette,
                                        LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = glass),
                                    ) {
                                        LanguageMenuCard(
                                            schemas = schemas,
                                            selectedId = "zh",
                                            width = 154.dp,
                                            height = 148.dp,
                                            rowHeight = 36.dp,
                                            glass = glass,
                                            blurBehind = glassOn,
                                            scroll = rememberScrollState(),
                                            onViewport = {},
                                            onChoose = {},
                                            modifier = Modifier.offset(128.dp, 68.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                // 底部附带设置滑条默认预设直观核验（背景 70% / 按键 30% + 浅色遮罩 30% / 深色遮罩 70%）
                XimeTheme(darkTheme = true, themeId = "soft_blue") {
                    Surface(shape = RoundedCornerShape(12.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            Box(Modifier.weight(1f)) {
                                FrostedThemeControls(
                                    config = FrostedGlassConfig.defaults(isDark = false, enabled = true),
                                    isDark = false,
                                    blurAvailable = true,
                                    themeId = "transparent_glass",
                                    onChange = {},
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("背景图片默认遮罩预设", color = Color.White, fontSize = 14.sp)
                                CustomImageVeilSlider(dark = false) {}
                                CustomImageVeilSlider(dark = true) {}
                            }
                        }
                    }
                }
            }
        }
        liquidToggle = !liquidToggle
        rule.mainClock.advanceTimeBy(1000L)
        rule.waitForIdle()
        if (!out.isNullOrEmpty()) {
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
            File(out).mkdirs()
            File(out, "floating-glass-popups.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
