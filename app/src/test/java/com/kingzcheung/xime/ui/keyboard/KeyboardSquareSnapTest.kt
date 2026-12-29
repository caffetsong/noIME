package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.service.ZhuyinKeys
import com.kingzcheung.xime.settings.ClearFlowLayout
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.LayoutKind
import com.kingzcheung.xime.settings.LetterLayouts
import com.kingzcheung.xime.settings.TypewiseLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class KeyboardSquareSnapTest {
    @After fun clearEnglishLayout() {
        LetterLayouts.setForTest(InputLanguage.ENGLISH, null)
    }

    @Test fun squareCapsSnapAndReleaseForEverySupportedLayoutAndEdge() {
        val geometries = listOf(KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, false)!!,
            KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, true)!!,
            KeyboardSquareSnap.forLayout(LayoutKind.T9, false)!!,
            KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, false, keyRows = ClearFlowLayout.preset.typingRows())!!,
            KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, false, keyRows = TypewiseLayout.preset.typingRows())!!,
            KeyboardSquareSnap.forLayout(LayoutKind.KANA_KEYPAD, false)!!)
        for (g in geometries) for (floating in listOf(false, true)) for (density in listOf(1f, 2f)) {
            val extra = if (floating) 24f * density else 16f * density
            val bounds = ResizeRect(0f, 0f, 2000f * density, 1600f * density)
            val spacing = 6f to 10f
            // Snap against the actual edge-aligned cap, not an old phone-height cap.
            val width = if (g.keypad) 240f else if (g.split) 580f else 411f
            val seed = ResizeRect(300f * density, 300f * density, (300f + width) * density, 600f * density)
            var low = 60f * density + extra
            var high = 1000f * density + extra
            repeat(24) {
                val mid = (low + high) / 2f
                if (g.capDifference(seed.copy(bottom = seed.top + mid), density, extra, floating, spacing) > 0f)
                    low = mid else high = mid
            }
            val square = seed.copy(bottom = seed.top + (low + high) / 2f)
            assertEquals("fixture must contain a real square point ($g)", 0f,
                g.capDifference(square, density, extra, floating, spacing), 0.001f)
            for (handle in listOf(ResizeHandle.LEFT, ResizeHandle.RIGHT, ResizeHandle.TOP, ResizeHandle.BOTTOM,
                ResizeHandle.TOP_LEFT, ResizeHandle.BOTTOM_RIGHT)) {
                fun offset(d: Float) = when (handle) {
                    ResizeHandle.LEFT, ResizeHandle.TOP_LEFT -> square.copy(left = square.left + d)
                    ResizeHandle.RIGHT, ResizeHandle.BOTTOM_RIGHT -> square.copy(right = square.right + d)
                    ResizeHandle.TOP -> square.copy(top = square.top + d)
                    else -> square.copy(bottom = square.bottom + d)
                }
                val near = offset(3f * density)
                val snapped = near.snapSquareKeys(handle, g, bounds, density, extra, floating, spacing)
                assertEquals(0f, g.capDifference(snapped, density, extra, floating, spacing), 0.001f)
                val far = offset(12f * density)
                assertEquals(far, far.snapSquareKeys(handle, g, bounds, density, extra, floating, spacing))
            }
        }
    }
    @Test fun viewportEdgeWinsOverNearbySquarePoint() {
        val g = KeyboardSquareSnap(10f, false, false)
        val r = ResizeRect(0f, 100f, 716f, 432f)
        val bounds = ResizeRect(0f, 0f, 716f, 1000f)
        assertEquals(r, r.snapSquareKeys(ResizeHandle.RIGHT, g, bounds, 1f, 0f, false, 0f to 0f))
    }
    @Test fun movingWholeKeyboardDoesNotSnap() {
        val r = ResizeRect(100f, 100f, 800f, 500f)
        assertEquals(r, r.snapSquareKeys(ResizeHandle.NONE, KeyboardSquareSnap(10f, false, false),
            ResizeRect(0f, 0f, 1600f, 1200f), 1f, 0f, false, null to null))
    }

    @Test fun aTallGridFarPastSquareDoesNotFalselySnapToSquare() {
        val rect = ResizeRect(100f, 100f, 1000f, 800f)
        val geometry = KeyboardSquareSnap(10f, false, false)
        assertTrue(geometry.capDifference(rect, 1f, 0f, false, null to null) < 0f)
        assertEquals(rect, rect.snapSquareKeys(ResizeHandle.BOTTOM, geometry,
            ResizeRect(0f, 0f, 1200f, 1200f), 1f, 0f, false, null to null))
    }

    @Test fun clearFlowSnapsToActualFiveBySixButtonSquareInsteadOfQwerty() {
        val qwerty = KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, false)!!
        val clearFlow = KeyboardSquareSnap.forLayout(
            LayoutKind.ALPHABETIC, false, keyRows = ClearFlowLayout.preset.typingRows(),
        )!!
        assertEquals(8.5f, clearFlow.columns, 0f)
        assertEquals(5f, clearFlow.rows, 0f)
        assertEquals(1f, clearFlow.keySpan, 0f)
        assertFalse(clearFlow.honeycomb)

        val phone = ResizeRect(0f, 500f, 411f, 891f)
        val qwertySquare = qwerty.squareTotalHeightPx(phone, 1f, 0f, false, null to null)!!
        val clearFlowSquare = clearFlow.squareTotalHeightPx(phone, 1f, 0f, false, null to null)!!
        // ClearFlow 5 行 8.5 列比 26 键 4 行 10 列的单个键更宽且多一行，方形高度显著高于 26 键并落在正常手机调节区间内。
        assertTrue("ClearFlow square ($clearFlowSquare) should be much taller than QWERTY ($qwertySquare)",
            clearFlowSquare > qwertySquare + 50f)
        assertTrue("ClearFlow square ($clearFlowSquare) should sit inside typical phone fixed bounds",
            clearFlowSquare in 240f..340f)

        // 开启数字行后总行数增加，字母键要保持正方形需要更高的面板。
        val clearFlowWithNumberRow = KeyboardSquareSnap.forLayout(
            LayoutKind.ALPHABETIC, false, numberRow = true, keyRows = ClearFlowLayout.preset.typingRows(),
        )!!
        assertEquals(5f + NUMBER_ROW_HEIGHT_WEIGHT, clearFlowWithNumberRow.rows, 0.0001f)
        val withRowSquare = clearFlowWithNumberRow.squareTotalHeightPx(phone, 1f, 0f, false, null to null)!!
        assertTrue(withRowSquare > clearFlowSquare + 20f)
    }

    @Test fun activeKeyboardSnapResolvesClearFlowForBothChineseAndEnglish() {
        val prefs = KeyboardInputPreferences()
        val zhProfile = InputProfiles.current(ClearFlowLayout.ID, asciiMode = false)
        val zhSnap = KeyboardSquareSnap.forActiveKeyboard(
            profile = zhProfile,
            schemaId = ClearFlowLayout.ID,
            isAsciiMode = false,
            keyboardState = KeyboardLayoutState.Chinese,
            split = false,
            gapFraction = 0.1f,
            preferences = prefs,
        )!!
        assertEquals(8.5f, zhSnap.columns, 0f)
        assertEquals(5f, zhSnap.rows, 0f)

        LetterLayouts.setForTest(InputLanguage.ENGLISH, ClearFlowLayout.ID)
        val enProfile = InputProfiles.current("rime_ice", asciiMode = true)
        val enSnap = KeyboardSquareSnap.forActiveKeyboard(
            profile = enProfile,
            schemaId = "rime_ice",
            isAsciiMode = true,
            keyboardState = KeyboardLayoutState.English,
            split = false,
            gapFraction = 0.1f,
            preferences = prefs,
        )!!
        assertEquals(zhSnap, enSnap)
    }

    @Test fun everyLayoutKindUsesItsActualButtonDimensions() {
        // 14 键合并键占两格，方形吸附按合并键真实宽度算；开启均匀排布后略窄于严格两格。
        val rows14 = listOf(
            listOf("qw", "er", "ty", "ui", "op"),
            listOf("as", "df", "gh", "jk", "l"),
            listOf("zx", "cv", "bn", "m"),
        )
        val merged14 = KeyboardSquareSnap.forLayout(LayoutKind.MERGED, false, keyRows = rows14, fourteenKey = true)!!
        val merged14Even = KeyboardSquareSnap.forLayout(LayoutKind.MERGED, false, keyRows = rows14, fourteenKey = true, evenMerged = true)!!
        assertEquals(10f, merged14.columns, 0f)
        assertEquals(4f, merged14.rows, 0f)
        assertEquals(2f, merged14.keySpan, 0.001f)
        assertTrue(merged14Even.keySpan < merged14.keySpan && merged14Even.keySpan > 1.8f)

        // 17 键 / 俄语 11 列 / 乱序 17 键均按实际行宽算。
        val rows17 = listOf(
            listOf("q", "we", "rt", "yu", "i", "op"),
            listOf("a", "sd", "fg", "h", "jk", "l"),
            listOf("z", "xc", "v", "bn", "m"),
        )
        val merged17 = KeyboardSquareSnap.forLayout(LayoutKind.MERGED, false, keyRows = rows17)!!
        assertEquals(10f / 6f, merged17.keySpan, 0.001f)

        val russianRows = listOf(
            listOf("й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х"),
            listOf("ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э"),
            listOf("я", "ч", "с", "м", "и", "т", "ь", "б", "ю"),
        )
        val russian = KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, false, keyRows = russianRows)!!
        assertEquals(11f, russian.columns, 0f)
        assertEquals(4f, russian.rows, 0f)
        assertEquals(1f, russian.keySpan, 0.001f)

        // 注音普通 11×5、对齐排列 10×5，且不叠加数字行。
        val zhuyinRows = listOf(
            listOf("ㄅ", "ㄉ", "ˇ", "ˋ", "ㄓ", "ˊ", "˙", "ㄚ", "ㄞ", "ㄢ", "ㄦ"),
            listOf("ㄆ", "ㄊ", "ㄍ", "ㄐ", "ㄔ", "ㄗ", "ㄧ", "ㄛ", "ㄟ", "ㄣ"),
            listOf("ㄇ", "ㄋ", "ㄎ", "ㄑ", "ㄕ", "ㄘ", "ㄨ", "ㄜ", "ㄠ", "ㄤ"),
            listOf("ㄈ", "ㄌ", "ㄏ", "ㄒ", "ㄖ", "ㄙ", "ㄩ", "ㄝ", "ㄡ", "ㄥ"),
        )
        val zhuyin = KeyboardSquareSnap.forLayout(LayoutKind.ZHUYIN, false, numberRow = true, keyRows = zhuyinRows)!!
        val zhuyinAligned = KeyboardSquareSnap.forLayout(LayoutKind.ZHUYIN, false, keyRows = ZhuyinKeys.alignedRows(zhuyinRows))!!
        assertEquals(11f, zhuyin.columns, 0f)
        assertEquals(5f, zhuyin.rows, 0f)
        assertEquals(10f, zhuyinAligned.columns, 0f)
        assertEquals(5f, zhuyinAligned.rows, 0f)

        // 假名九键 5 列无底边距；笔画、数字键盘沿用九键网格；手写板无方形按键吸附。
        val kana = KeyboardSquareSnap.forLayout(LayoutKind.KANA_KEYPAD, false)!!
        assertEquals(5f, kana.columns, 0f)
        assertEquals(0f, kana.verticalInsetDp, 0f)
        assertTrue(kana.keypad)
        assertEquals(KeyboardSquareSnap.forLayout(LayoutKind.T9, false), KeyboardSquareSnap.forLayout(LayoutKind.STROKE_KEYPAD, false))
        assertEquals(KeyboardSquareSnap.forLayout(LayoutKind.T9, false), KeyboardSquareSnap.forLayout(LayoutKind.NUMBER, false))
        assertNull(KeyboardSquareSnap.forLayout(LayoutKind.HANDWRITING, false))

        // 设计主题纵缝放大时，视觉键帽保持正方形需要更高的面板。
        val base = KeyboardSquareSnap.forLayout(LayoutKind.ALPHABETIC, false, keyRows = ClearFlowLayout.preset.typingRows())!!
        val themed = base.copy(gapScaleX = 1.14f, gapScaleY = 1.36f)
        val phone = ResizeRect(0f, 500f, 411f, 891f)
        assertTrue(themed.squareTotalHeightPx(phone, 1f, 0f, false, null to null)!! >
            base.squareTotalHeightPx(phone, 1f, 0f, false, null to null)!!)
    }
}
