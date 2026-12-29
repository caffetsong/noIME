package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemicolonShiftKeyTest {
    @Test
    fun shiftBecomesIngOnlyWhileAFinalIsAwaited() {
        // 空闲、打完一个音节时 Shift 照旧；打了声母（或零声母的 o）等韵母时是 ing。
        assertFalse(awaitsDoublePinyinFinal(""))
        assertTrue(awaitsDoublePinyinFinal("b"))
        assertTrue(awaitsDoublePinyinFinal("o"))
        assertFalse(awaitsDoublePinyinFinal("b;"))
        assertTrue(awaitsDoublePinyinFinal("b;g"))
        assertFalse(awaitsDoublePinyinFinal("b;gr"))
        // 手动分隔符不算键。
        assertTrue(awaitsDoublePinyinFinal("b;'g"))
        assertFalse(awaitsDoublePinyinFinal("b;'gr"))
    }

    /**
     * 12-10 辅助码方案与触发方式解耦：
     * - 选用形码表（小鹤形码/自然码）或开启声调笔画，绝不会自动强制显示「辅」键（chipTriggerEnabled = false）；
     * - 仅当用户显式开启「候选栏显示『辅』键」（chipTriggerEnabled = true）且当前存在可用的辅助码（strokeToneEnabled 或 shapeAuxActive）时才在组词中显示；
     * - 开了「辅」键时，补码已处于打开态（auxCodeOpen = true）始终显示以便收起；没开时 ; 引导打开补码也不显示（12-13）。
     */
    @Test
    fun auxChipShowsOnlyWhenExplicitChipTriggerIsEnabled() {
        // 默认未开「候选栏显示『辅』键」：即便开了小鹤形码（shapeAuxActive = true）或笔画声调，也绝不显示「辅」键。
        assertFalse(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "xiao",
            auxCodeOpen = false, chipTriggerEnabled = false, strokeToneEnabled = false, shapeAuxActive = true,
        ))
        assertFalse(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "74",
            auxCodeOpen = false, chipTriggerEnabled = false, strokeToneEnabled = true, shapeAuxActive = false,
        ))
        // 显式开启「候选栏显示『辅』键」：未组词不显示，组词且有有效辅助码时显示。
        assertFalse(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = false, inputText = "",
            auxCodeOpen = false, chipTriggerEnabled = true, strokeToneEnabled = true, shapeAuxActive = false,
        ))
        assertTrue(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "xiao",
            auxCodeOpen = false, chipTriggerEnabled = true, strokeToneEnabled = false, shapeAuxActive = true,
        ))
        assertTrue(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "74",
            auxCodeOpen = false, chipTriggerEnabled = true, strokeToneEnabled = true, shapeAuxActive = false,
        ))
        // 九键无实体键盘且未开笔画声调（shapeAuxActive = false, strokeToneEnabled = false）：即便开了「辅」键开关也不显示空按钮。
        assertFalse(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "74",
            auxCodeOpen = false, chipTriggerEnabled = true, strokeToneEnabled = false, shapeAuxActive = false,
        ))
        // 英文模式不显示。
        assertFalse(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = true, isComposing = true, inputText = "hc",
            auxCodeOpen = false, chipTriggerEnabled = true, strokeToneEnabled = true, shapeAuxActive = true,
        ))
        // 12-13 他：全拼 + 小鹤形码，没开「辅」键，按 ; 引导打开了补码 → 也不出「辅」键（只看触发方式，不看开了哪种形码）。
        assertFalse(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "xiao",
            auxCodeOpen = true, chipTriggerEnabled = false, strokeToneEnabled = false, shapeAuxActive = true,
        ))
        // 开了「辅」键：补码开着时一直显示，方便收起（含刚上屏、拼音已空的那一下）。
        assertTrue(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = true, inputText = "hc",
            auxCodeOpen = true, chipTriggerEnabled = true, strokeToneEnabled = false, shapeAuxActive = true,
        ))
        assertTrue(auxCodeChipShown(
            layoutSupports = true, isAsciiMode = false, isComposing = false, inputText = "",
            auxCodeOpen = true, chipTriggerEnabled = true, strokeToneEnabled = true, shapeAuxActive = false,
        ))
    }

    @Test
    fun strokeTonePadAndExpandedStrokeRowRespectSwitches() {
        // 关闭「笔画与声调辅助」后，无论是小鹤/自然码还是 14 键/九键/26 键，点「辅」都绝不弹声调笔画小键盘。
        assertFalse(com.kingzcheung.xime.service.AuxCodeController.shouldUsePad(
            hardware = false, strokeToneEnabled = false, hasShapeSchema = true, canTypeShapeLetters = true))
        assertFalse(com.kingzcheung.xime.service.AuxCodeController.shouldUsePad(
            hardware = false, strokeToneEnabled = false, hasShapeSchema = true, canTypeShapeLetters = false))
        assertFalse(com.kingzcheung.xime.service.AuxCodeController.shouldUsePad(
            hardware = false, strokeToneEnabled = false, hasShapeSchema = false, canTypeShapeLetters = true))
        // 即使开启了「笔画与声调辅助」，只要选了小鹤/自然码形码表，在 14 键/26 键上按「辅」仍优先敲形码字母对，不弹笔画声调小键盘。
        assertFalse(com.kingzcheung.xime.service.AuxCodeController.shouldUsePad(
            hardware = false, strokeToneEnabled = true, hasShapeSchema = true, canTypeShapeLetters = true))
        // 仅在开启「笔画与声调辅助」且（未选形码表，或当前为九键无法敲字母）时才弹笔画声调小键盘。
        assertTrue(com.kingzcheung.xime.service.AuxCodeController.shouldUsePad(
            hardware = false, strokeToneEnabled = true, hasShapeSchema = false, canTypeShapeLetters = true))
        assertTrue(com.kingzcheung.xime.service.AuxCodeController.shouldUsePad(
            hardware = false, strokeToneEnabled = true, hasShapeSchema = true, canTypeShapeLetters = false))

        // 展开候选页底部「笔画筛选」行：笔画与声调辅助和键盘笔画辅助都关闭时绝不出现。
        assertFalse(expandedStrokeFilterShown(
            isAsciiMode = false, showHandwritingCandidates = false, hasStrokeTable = true,
            isChinese = true, strokeToneEnabled = false, strokeAssistSlideEnabled = false))
        assertTrue(expandedStrokeFilterShown(
            isAsciiMode = false, showHandwritingCandidates = false, hasStrokeTable = true,
            isChinese = true, strokeToneEnabled = true, strokeAssistSlideEnabled = false))
        assertTrue(expandedStrokeFilterShown(
            isAsciiMode = false, showHandwritingCandidates = false, hasStrokeTable = true,
            isChinese = true, strokeToneEnabled = false, strokeAssistSlideEnabled = true))
    }
}
