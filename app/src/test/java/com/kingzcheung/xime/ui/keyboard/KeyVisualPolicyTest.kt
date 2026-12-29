package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 键帽视觉策略的纯函数账目：手机 / 14 键 / 九宫格 / 平板 / 悬浮各档的 gutter、缝、缩放。
 *
 * 手机基准、宽度响应及矮键帽留白边界；截图观感仍需要真机验收。
 */
class KeyVisualPolicyTest {
    private val tolerance = 0.01f

    @Test fun phoneQwertyUsesTargetGapsAndEightDpGutter() {
        val m = keyVisualMetrics(KeyVisualPolicy.Qwerty, 360f, 260f, columns = 10f)
        assertEquals(8f, m.gutterX, tolerance)          // 手机左右各 8dp 呼吸空间
        assertEquals(2.9f, m.insetX!!, tolerance)       // 总缝 5.8dp（小屏防误触，参照讯飞）
        assertEquals(3.25f, m.insetY!!, tolerance)      // 总缝 6.5dp
        assertEquals(1.0f, m.scale, tolerance)          // 格短边 34.4dp < 60dp 参考格，不再缩小
        assertEquals(28.6f, m.capShortEdge, tolerance)  // 键帽短边 = 34.4 - 5.8
    }

    @Test fun wideKeysOnPhoneQwertyShrinkSidesAndColumnGapOnly() {
        // 「加宽按键」：两侧 8 → 3dp，横缝 5.8 → 3.87dp，纵缝不变；格宽（触摸键距）34.4 → 35.4dp。
        val m = keyVisualMetrics(KeyVisualPolicy.Qwerty.widened(), 360f, 260f, columns = 10f)
        assertEquals(3f, m.gutterX, tolerance)
        assertEquals(35.4f, m.cellWidthDp, tolerance)
        assertEquals(5.8f * KeyVisualPolicy.WideKeysGapFactor / 2f, m.insetX!!, tolerance)
        assertEquals(3.25f, m.insetY!!, tolerance)
        assertEquals(1.0f, m.scale, tolerance)
        assertEquals(35.4f - 5.8f * KeyVisualPolicy.WideKeysGapFactor, m.capShortEdge, tolerance)
    }

    @Test fun wideKeysApplyTheSameRuleToFourteenAndNineKey() {
        for ((policy, columns) in listOf(KeyVisualPolicy.FourteenKey to 5f, KeyVisualPolicy.T9 to (5f * 3f / 3.4f))) {
            val normal = keyVisualMetrics(policy, 360f, 260f, columns)
            val wide = keyVisualMetrics(policy.widened(), 360f, 260f, columns)
            assertEquals(3f, wide.gutterX, tolerance)
            assertTrue("wider cell", wide.cellWidthDp > normal.cellWidthDp)
            assertTrue("narrower column gap", wide.insetX!! < normal.insetX!!)
            assertEquals(normal.insetY!!, wide.insetY!!, tolerance)
            assertEquals(normal.scale, wide.scale, tolerance)
        }
    }

    @Test fun wideKeysKeepTabletCentringAndCaps() {
        // 平板的留白来自键宽上限居中，不是 8dp 下限；加宽按键不让键无限变宽。
        val m = keyVisualMetrics(KeyVisualPolicy.Qwerty.widened(), 800f, 420f, columns = 10f)
        assertTrue("still centred: ${m.gutterX}", m.gutterX > 60f)
        assertTrue("cap limit: ${m.capShortEdge}", m.capShortEdge <= 62f)
    }

    @Test fun wideKeysGridHonoursLowerInsetFloor() {
        // 与 KeyboardKeySpacingScope 一致：横向下限同样收到 3dp，否则仍被 8dp 顶回去。
        val m = keyboardGridMetrics(KeyVisualPolicy.Qwerty.widened(), 360f, 228f, 10f,
            horizontalInsetDp = KeyVisualPolicy.WideKeysGutter, growthSpacing = null to null)
        assertEquals(3f, m.gutterX, tolerance)
        assertEquals(35.4f, m.cellWidthDp, tolerance)
        assertEquals(5.8f * KeyVisualPolicy.WideKeysGapFactor, resolvedVisualGap(null, m.insetX!!), tolerance)
    }

    @Test fun phoneFourteenKeyKeepsAbsoluteGapsInsteadOfScalingByKeyWidth() {
        val m = keyVisualMetrics(KeyVisualPolicy.FourteenKey, 360f, 260f, columns = 5f)
        assertEquals(8f, m.gutterX, tolerance)
        assertEquals(2.625f, m.insetX!!, tolerance)     // 5dp × 1.05 / 2
        assertEquals(3.15f, m.insetY!!, tolerance)      // 6dp × 1.05 / 2
        assertEquals(1.05f, m.scale, tolerance)         // 格短边 63dp
        assertEquals(56.7f, m.capShortEdge, tolerance)
    }

    @Test fun phoneNineKeyUsesSixDpGapsOnWideKeys() {
        val m = keyVisualMetrics(KeyVisualPolicy.T9, 360f, 260f, columns = 4.41f)
        assertEquals(3.15f, m.insetX!!, tolerance)      // 6dp × 1.05 / 2
        assertEquals(3.15f, m.insetY!!, tolerance)
        assertEquals(56.7f, m.capShortEdge, tolerance)
    }

    @Test fun tabletCapsKeyWidthAndTurnsExtraWidthIntoGutter() {
        val m = keyVisualMetrics(KeyVisualPolicy.Qwerty, 800f, 420f, columns = 10f)
        // 内容宽被 10 × (62 + 5.8) 限制 → 67.8dp/格，多出的宽度全部变成左右 gutter
        assertEquals(61f, m.gutterX, tolerance)
        assertEquals(5.91f, m.insetX!!, tolerance)
        assertEquals(5.43f, m.insetY!!, tolerance)
        assertEquals(1.97f, m.scale, tolerance)
        assertTrue("键帽宽度不超过 62dp：${m.capShortEdge}", m.capShortEdge <= 62f)
    }

    @Test fun floatingKeyboardMayShrinkBelowPhoneGaps() {
        val m = keyVisualMetrics(KeyVisualPolicy.Qwerty, 280f, 200f, columns = 10f, allowShrink = true)
        assertEquals(4f, m.gutterX, tolerance)          // 悬浮只保留 4dp
        assertEquals(5.8f * 0.85f / 2f, m.insetX!!, tolerance)
        assertEquals(6.5f * 0.85f / 2f, m.insetY!!, tolerance)
        assertEquals(KeyVisualPolicy.ScaleMin, m.scale, tolerance)
    }

    @Test fun spacingPresetsScaleGapsAroundStandard() {
        val compact = keyVisualMetrics(KeyVisualPolicy.Qwerty.withSpacing(KeySpacingPreset.COMPACT), 360f, 260f, 10f)
        val standard = keyVisualMetrics(KeyVisualPolicy.Qwerty.withSpacing(KeySpacingPreset.STANDARD), 360f, 260f, 10f)
        val relaxed = keyVisualMetrics(KeyVisualPolicy.Qwerty.withSpacing(KeySpacingPreset.RELAXED), 360f, 260f, 10f)
        assertTrue(compact.insetX!! < standard.insetX!! && standard.insetX < relaxed.insetX!!)
        assertTrue(compact.insetY!! < standard.insetY!! && standard.insetY < relaxed.insetY!!)
        assertEquals(4.52f, compact.insetX!! * 2f, 0.02f)
        // 宽松档 5.8 × 1.2 = 6.96dp 受 80% 最小键帽占比保护收在 34.4 × 0.2 = 6.88dp
        assertEquals(6.88f, relaxed.insetX!! * 2f, 0.02f)
    }

    @Test fun nestedScopeWithoutGutterKeepsRealCellWidth() {
        // 与 KeyboardKeySpacingScope(applyGutter = false) 同参：不设键宽上限、不设 gutter 下限
        val policy = KeyVisualPolicy.Qwerty.copy(maxKeyWidth = Float.MAX_VALUE, minGutter = 0f)
        // columns=5、420×280：格 84×93.3，宽键达到上限，但不把内容宽度收窄。
        val m = keyVisualMetrics(policy, 420f, 280f, columns = 5f, rows = 3f, verticalInsetDp = 0f)
        assertEquals(0f, m.gutterX, tolerance)
        assertEquals(2f, m.scale, tolerance)
        assertEquals(6f, m.insetX!!, tolerance)
    }

    @Test fun wideningKeyboardAloneIncreasesBothGapsForLettersAndNineKey() {
        for ((policy, columns) in listOf(KeyVisualPolicy.Qwerty to 10f, KeyVisualPolicy.T9 to (5f * 3f / 3.4f))) {
            val phone = keyVisualMetrics(policy, 360f, 300f, columns)
            val tablet = keyVisualMetrics(policy, 680f, 300f, columns)
            // 高度不变也应明显拉开间距，回归此前被短边卡住的平板横屏情形。
            assertTrue("wider keyboard horizontal gap", tablet.insetX!! > phone.insetX!! * 1.5f)
            assertTrue("wider keyboard vertical gap", tablet.insetY!! > phone.insetY!! * 1.5f)
            assertTrue("visible tablet gap", tablet.insetX * 2f >= 11f)
            assertTrue("tablet row gap", tablet.insetY * 2f >= 10f)
        }
    }

    @Test fun shrinkingTheActualFloatingKeyboardRestoresCompactGaps() {
        val large = keyVisualMetrics(KeyVisualPolicy.T9, 680f, 340f, 4.41f, allowShrink = true)
        val small = keyVisualMetrics(KeyVisualPolicy.T9, 280f, 180f, 4.41f, allowShrink = true)
        assertTrue(large.insetX!! > small.insetX!! * 1.8f)
        assertTrue(large.insetY!! > small.insetY!! * 1.8f)
        assertTrue(small.insetX * 2f < 6f)
    }

    @Test fun wideButShortKeyboardPreservesAtLeastEightyPercentOfKeyHeight() {
        for (height in listOf(64f, 120f, 180f)) {
            val m = keyVisualMetrics(KeyVisualPolicy.Qwerty, 800f, height, 10f)
            val cellHeight = (height - 8f) / 4f
            assertTrue("row gap at height $height", m.insetY!! * 2f <= cellHeight * 0.2f + tolerance)
            assertTrue("visible keycap at height $height", m.capShortEdge >= cellHeight * 0.8f - tolerance)
        }
    }

    @Test fun invalidBoundsFallBackToDeclaredPadding() {
        val m = keyVisualMetrics(KeyVisualPolicy.Qwerty, 0f, 0f, columns = 10f)
        assertEquals(KeyVisualMetrics.Unspecified, m)
        assertNull(m.insetX)
    }
}
