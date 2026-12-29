package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.graphics.Color
import com.kingzcheung.xime.settings.FrostedGlassConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 浅色玻璃的候选栏补到按键的厚度，不再透出后面深色应用（GitHub #40/#55，平板 11-01 复现）。 */
class GlassStripBoostTest {
    @Test fun thinLightGlassStripReachesKeyOpacityWhileNewPresetNeedsNoBoost() {
        val thinLight = FrostedGlassConfig(enabled = true, backgroundOpacity = 0.2f, keyOpacity = 0.8f)
        val boost = glassStripBoostAlpha(thinLight.backgroundOpacity, thinLight.keyOpacity)
        assertEquals(0.75f, boost, 1e-4f)
        // 叠起来正好是按键的 80%。
        assertEquals(thinLight.keyOpacity, 1f - (1f - thinLight.backgroundOpacity) * (1f - boost), 1e-4f)
        // 新预设（底 70%、键 30%）本身底板已厚于按键，候选栏与键盘同为连续 70% 玻璃，无需额外补厚。
        val defaultLight = FrostedGlassConfig.defaults(isDark = false, enabled = true)
        assertEquals(0f, glassStripBoostAlpha(defaultLight.backgroundOpacity, defaultLight.keyOpacity), 0f)
    }

    @Test fun darkGlassAndOpaquePanelsAreUnchanged() {
        val dark = FrostedGlassConfig.defaults(isDark = true, enabled = true)
        assertEquals(0f, glassStripBoostAlpha(dark.backgroundOpacity, dark.keyOpacity), 0f)
        // 「我的图片」底图不透明（forBackground 把底色提到 1）：不补。
        assertEquals(0f, glassStripBoostAlpha(1f, 0.8f), 0f)
        assertEquals(0f, glassStripBoostAlpha(0.5f, 0.5f), 0f)
        assertEquals(0f, glassStripBoostAlpha(Float.NaN, 0.8f), 0f)
        assertEquals(0f, glassStripBoostAlpha(0.2f, Float.NaN), 0f)
    }

    @Test fun boostedLightStripNeedsNoGlowBehindDarkText() {
        val surface = Color(0xFFF2F2F2)
        val text = Color(0xFF222222)
        val thinLight = FrostedGlassConfig(enabled = true, backgroundOpacity = 0.2f, keyOpacity = 0.8f)
        // 20% 薄底色下：深色应用上深字不够看，只能垫白光晕。
        assertNotNull(resolveFrostedTextSurface(surface, text, text, text, thinLight, surface).halo)
        // 补到 80% 或使用新预设 70% 底色后，两种宿主上都够看，不再垫光晕。
        assertNull(resolveFrostedTextSurface(surface, text, text, text,
            thinLight.copy(backgroundOpacity = thinLight.keyOpacity), surface).halo)
        val defaultLight = FrostedGlassConfig.defaults(isDark = false, enabled = true)
        assertNull(resolveFrostedTextSurface(surface, text, text, text, defaultLight, surface).halo)
    }

    @Test fun preeditTabMatchesCandidateStripEffectiveOpacityAcrossLightDarkAndCustom() {
        val thinLight = FrostedGlassConfig(enabled = true, backgroundOpacity = 0.2f, keyOpacity = 0.8f)
        assertEquals(thinLight.keyOpacity, frostedCandidateStripOpacity(thinLight), 1e-4f)

        val defaultLight = FrostedGlassConfig.defaults(isDark = false, enabled = true)
        assertEquals(defaultLight.backgroundOpacity, frostedCandidateStripOpacity(defaultLight), 1e-4f)

        val customLight = defaultLight.copy(backgroundOpacity = 0.32f, lightPanelCustom = true)
        assertEquals(0.32f, frostedCandidateStripOpacity(customLight), 1e-4f)

        val dark = FrostedGlassConfig.defaults(isDark = true, enabled = true)
        assertEquals(dark.backgroundOpacity, frostedCandidateStripOpacity(dark), 1e-4f)

        // Custom backdrop image (sharedBackdropOpacity = 1f) stays opaque on both CandidateBar and PreeditTab.
        assertEquals(1f, frostedCandidateStripOpacity(dark, sharedBackdropOpacity = 1f), 1e-4f)
    }
}
