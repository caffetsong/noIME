package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.viewmodel.ShiftMode
import org.junit.Assert.*
import org.junit.Test

class ShiftKeyColorsTest {
    private val purple = Color(0xFFB291FF)
    private fun colors(mode: ShiftMode, opacity: Float = 0.2f, dark: Boolean = true,
        accent: Color = purple, pressed: Boolean = false, enabled: Boolean = true) = shiftKeyColors(
        if (dark) Color(0xFF525252) else Color(0xFFF4F4F4),
        if (dark) Color.White else Color.Black, accent, if (dark) Color(0xFF17151C) else Color.White,
        FrostedGlassConfig(enabled = enabled, keyOpacity = opacity), mode, pressed, Color.Red)

    @Test fun `single and locked shift remain distinct in both glass appearances`() {
        for (dark in listOf(false, true)) for (opacity in listOf(0.2f, 0.8f)) {
            val off = colors(ShiftMode.OFF, opacity, dark)
            val single = colors(ShiftMode.SINGLE, opacity, dark)
            val caps = colors(ShiftMode.CAPS, opacity, dark)
            assertTrue(single.background.alpha > off.background.alpha)
            assertTrue(caps.background.alpha > single.background.alpha)
            assertNotEquals(single.background, caps.background)
            assertTrue(colors(ShiftMode.CAPS, opacity, dark, pressed = true).background.alpha >= caps.background.alpha)
        }
    }

    @Test fun `theme accent changes the active fill rather than hard coding a highlight`() {
        val red = colors(ShiftMode.CAPS, accent = Color.Red).background
        val blue = colors(ShiftMode.CAPS, accent = Color.Blue).background
        assertTrue(red.red > red.blue)
        assertTrue(blue.blue > blue.red)
        assertNotEquals(colors(ShiftMode.SINGLE, 1f).background, colors(ShiftMode.CAPS, 1f).background)
    }

    @Test fun `active icon remains legible on light dark and imported accent colors`() {
        for (dark in listOf(false, true)) for (opacity in listOf(0f, 0.2f, 0.8f, 1f))
            for (accent in listOf(purple, Color.Black, Color.White, Color.Yellow, Color.Blue))
                for (mode in listOf(ShiftMode.SINGLE, ShiftMode.CAPS)) {
                    val state = colors(mode, opacity, dark, accent)
                    val surface = state.background.compositeOver(if (dark) Color(0xFF17151C) else Color.White)
                    val a = state.foreground.luminance()
                    val b = surface.luminance()
                    assertTrue((maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f) >= 3f)
                }
    }

    @Test fun `transparent glass remains transparent`() {
        for (mode in ShiftMode.entries) {
            assertEquals(0f, colors(mode, 0f).background.alpha, 0f)
        }
    }

    @Test fun `ordinary themes visibly distinguish off single and locked states`() {
        for (dark in listOf(true, false)) for (accent in listOf(purple, Color.Gray, Color.Black, Color.White)) {
            val off = colors(ShiftMode.OFF, dark = dark, accent = accent, enabled = false)
            val single = colors(ShiftMode.SINGLE, dark = dark, accent = accent, enabled = false)
            val caps = colors(ShiftMode.CAPS, dark = dark, accent = accent, enabled = false)
            assertNotEquals(off.background, single.background)
            assertNotEquals(single.background, caps.background)
            for (active in listOf(single, caps)) {
                val a = active.foreground.luminance()
                val b = active.background.luminance()
                assertTrue((maxOf(a,b) + .05f) / (minOf(a,b) + .05f) >= 3f)
            }
        }
    }

    @Test fun `activeModeKeyColors separates selected tab from adjacent function keys across all built-in themes`() {
        fun cr(a: Color, b: Color): Float {
            val la = a.copy(alpha = 1f).luminance()
            val lb = b.copy(alpha = 1f).luminance()
            return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
        }
        val schemes = listOf(
            com.kingzcheung.xime.ui.theme.PureBlackTheme.create(),
            com.kingzcheung.xime.ui.theme.SoftBlueTheme.create(),
            com.kingzcheung.xime.ui.theme.SoftLavenderTheme.create(),
            com.kingzcheung.xime.ui.theme.TransparentGlassTheme.create(),
        ) + com.kingzcheung.xime.ui.theme.TonalThemes.create()
        for (scheme in schemes) for (dark in listOf(true, false)) {
            val fnBg = if (dark) scheme.specialKeyDark else scheme.specialKeyLight
            val fnFg = if (dark) (scheme.specialKeyTextColorDark ?: Color.White)
                else (scheme.specialKeyTextColorLight ?: scheme.keyTextColorLight)
            val accent = if (dark) scheme.accentDark else scheme.accentLight
            val panel = if (dark) scheme.surfaceDark else scheme.surfaceLight
            val solid = activeModeKeyColors(fnBg, fnFg, accent, panel, FrostedGlassConfig(enabled = false))
            assertTrue("${scheme.id} dark=$dark active fill must stand out from function key",
                cr(solid.background, fnBg) >= 2.2f)
            assertTrue("${scheme.id} dark=$dark active text must meet AA contrast",
                cr(solid.foreground, solid.background) >= 4.5f)
            val glass = activeModeKeyColors(fnBg, fnFg, accent, panel, FrostedGlassConfig.defaults(dark, enabled = true))
            for (backdrop in listOf(Color.Black, Color.White)) {
                val composited = glass.background.compositeOver(backdrop)
                assertTrue("${scheme.id} dark=$dark glass text over $backdrop must meet AA contrast",
                    cr(glass.foreground, composited) >= 4.5f)
            }
        }
    }

    @Test fun `activeModeKeyColors recovers when custom theme accent equals function key`() {
        fun cr(a: Color, b: Color): Float {
            val la = a.copy(alpha = 1f).luminance()
            val lb = b.copy(alpha = 1f).luminance()
            return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
        }
        for (fnBg in listOf(Color(0xFF29292B), Color(0xFFD4D4D8), Color(0xFF787878))) {
            val fg = if (fnBg.luminance() < .4f) Color.White else Color.Black
            val res = activeModeKeyColors(fnBg, fg, fnBg, Color.Black, FrostedGlassConfig(enabled = false))
            assertTrue("degenerate accent=$fnBg must still stand out", cr(res.background, fnBg) >= 2.2f)
            assertTrue("degenerate accent=$fnBg text must stay legible", cr(res.foreground, res.background) >= 4.5f)
        }
    }
}
