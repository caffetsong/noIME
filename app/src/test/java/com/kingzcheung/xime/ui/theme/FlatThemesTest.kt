package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设计主题契约测试：现有普通配色主题不受影响，柔光·鼠尾草与几何·琥珀各自具备独立渲染能力且对比度达标。 */
class FlatThemesTest {
    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun `existing themes carry no look`() {
        val existing = TonalThemes.create() + listOf(
            TransparentGlassTheme.create(),
            PureBlackTheme.create(),
            SoftLavenderTheme.create(),
            SoftBlueTheme.create(),
        )
        existing.forEach { assertNull("${it.id} 不应带设计主题外观", it.look) }
    }

    @Test fun `design themes carry distinct rendering capabilities and legacy aliases`() {
        val themes = FlatThemes.create()
        assertEquals(listOf(FlatThemes.SAGE_ID, FlatThemes.AMBER_ID), themes.map { it.id })
        assertEquals(listOf("柔光·鼠尾草", "几何·琥珀"), themes.map { it.name })

        // 旧存档 ID 自动升级映射
        assertEquals(FlatThemes.SAGE_ID, KeyboardThemes.getThemeById("flat_sage").id)
        assertEquals(FlatThemes.AMBER_ID, KeyboardThemes.getThemeById("flat_amber").id)

        val sage = themes[0]
        val sageLook = sage.look!!
        assertEquals(ThemeFontStyle.ROUNDED_BOLD, sageLook.fontStyle)
        assertEquals(true, sageLook.shadow)
        assertEquals(ThemeShadowStyle.SOFT_DIFFUSED, sageLook.shadowStyle)
        assertTrue(sageLook.cornerRadiusFraction!! in 0.35f..0.40f)
        assertTrue(sageLook.letterSizeScale >= 1.15f)
        assertTrue(sageLook.keyToneVariation > 0f)
        assertNotNull(sageLook.keyTextShadowLight)
        assertEquals(ThemeIconStyle.ROUNDED_THICK, sageLook.iconStyle)
        assertNotNull(ThemeIcons.symbolMode(sageLook.iconStyle))
        assertNotNull(ThemeIcons.spaceChevron(sageLook.iconStyle))
        assertEquals(ThemeSpaceStyle.SOFT_CAPSULE, sageLook.spaceStyle)
        assertEquals(ThemeEnterStyle.SOFT_COMPOUND, sageLook.enterStyle)
        assertEquals("radial_glow", sage.keyboardBackground?.type)
        // 鼠尾草绿强调色用于退格键而非确定键
        assertNotEquals(sage.specialKeyLight, sage.deleteKeyLight)
        assertEquals(false, sageLook.glass)

        val amber = themes[1]
        val amberLook = amber.look!!
        assertEquals(ThemeFontStyle.GEO_TECH, amberLook.fontStyle)
        assertEquals(false, amberLook.shadow)
        assertEquals(ThemeShadowStyle.NONE, amberLook.shadowStyle)
        assertTrue(amberLook.cornerRadiusFraction!! in 0.28f..0.32f)
        assertTrue(amberLook.letterSizeScale >= 1.30f)
        assertNull(amberLook.keyTextShadowDark)
        assertEquals(ThemeIconStyle.GEO_THIN, amberLook.iconStyle)
        assertEquals(ThemeSpaceStyle.GEO_CAPSULE, amberLook.spaceStyle)
        assertEquals(ThemeEnterStyle.CAPSULE, amberLook.enterStyle)
        assertTrue(amberLook.candidatePillShape)
        assertNull(amber.keyboardBackground)
        assertEquals(false, amberLook.glass)
    }

    @Test fun `design themes stay legible across light and dark`() {
        for (t in FlatThemes.create()) for (dark in listOf(false, true)) {
            val look = t.look!!
            val key = if (dark) t.keyBgDark else t.keyBgLight
            val text = if (dark) t.keyTextColorDark else t.keyTextColorLight
            val candSurface = if (look.candidateBarDistinctSurface) {
                if (dark) t.candidateBarBgDark else t.candidateBarBgLight
            } else {
                if (dark) t.keyboardBgDark else t.keyboardBgLight
            }
            val enter = if (dark) t.enterKeyDark!! else t.enterKeyLight!!
            val enterIcon = if (dark) t.enterKeyTextColorDark!! else t.enterKeyTextColorLight!!
            val del = if (dark) t.deleteKeyDark!! else t.deleteKeyLight!!
            val delIcon = if (dark) t.deleteKeyTextColorDark!! else t.deleteKeyTextColorLight!!
            val pillFill = look.candidateSelectedFill(dark) ?: candSurface
            val selected = if (dark) t.candidateSelectedTextColorDark else t.candidateSelectedTextColorLight
            val cand = if (dark) t.candidateTextColorDark else t.candidateTextColorLight
            val where = "${t.id} ${if (dark) "深" else "浅"}"
            assertTrue("$where 字/键", contrast(text, key) >= 7.0)
            assertTrue("$where 退格图标/退格键", contrast(delIcon, del) >= 4.5)
            // WCAG 2.1 SC 1.4.11 图形图标对比度 >= 3.0:1
            assertTrue("$where 回车图形图标/回车胶囊", contrast(enterIcon, enter) >= 3.0)
            assertTrue("$where 选中候选字/胶囊底", contrast(selected, pillFill) >= 4.5)
            assertTrue("$where 候选字/候选栏底", contrast(cand, candSurface) >= 4.5)
        }
    }
}
