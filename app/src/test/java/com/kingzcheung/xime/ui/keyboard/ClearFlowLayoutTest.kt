package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.BuiltinLetterLayouts
import com.kingzcheung.xime.settings.ClearFlowLayout
import com.kingzcheung.xime.settings.CustomKeyboardLayouts
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.LetterLayouts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClearFlowLayoutTest {
    @After fun clear() = LetterLayouts.setForTest(InputLanguage.ENGLISH, null)

    @Test fun presetContainsAll26LettersInExactClearFlowGridOrder() {
        val preset = ClearFlowLayout.preset
        assertEquals(ClearFlowLayout.ID, preset.id)
        assertEquals("ClearFlow", preset.name)
        assertEquals(listOf("qwcj", "yohevu", "xrtalb", "fsindz", "pmgk"), preset.rows.map { it.joinToString("") })
        assertEquals(('a'..'z').toSet(), preset.rows.flatten().joinToString("").toSet())
        assertEquals(26, preset.rows.flatten().size)
        assertTrue(preset.valid())
        assertTrue(preset.clearFlow)
        assertTrue(preset.specialGrid)
        assertFalse(preset.honeycomb)
        assertTrue(preset.movedLetters().isEmpty())
        assertTrue(preset.mergedGroups.isEmpty())
        assertTrue(LetterLayouts.typable(preset))
        assertTrue(isClearFlow(preset.typingRows()))
        assertEquals(8.5f, letterKeyboardColumns(preset.typingRows(), false))
    }

    @Test fun registeredAsBuiltinLetterLayoutAndNeverSplit() {
        assertNotNull(BuiltinLetterLayouts.find(ClearFlowLayout.ID))
        assertNotNull(CustomKeyboardLayouts.find(ClearFlowLayout.ID))
        assertTrue(ClearFlowLayout.ID in BuiltinLetterLayouts.ids)
        assertFalse(supportsSplitKeyboard(ClearFlowLayout.ID, false))
        LetterLayouts.setForTest(InputLanguage.ENGLISH, ClearFlowLayout.ID)
        assertFalse(supportsSplitKeyboard("rime_ice", true))
    }

    @Test fun verticalSpaceLabelsFormatConcisely() {
        assertEquals("拼\n音", verticalSpaceText("ClearFlow", isEnglish = false))
        assertEquals("拼\n音", verticalSpaceText("雾凇拼音", isEnglish = false))
        assertEquals("英\n文", verticalSpaceText("英文", isEnglish = true))
        assertEquals("小\n鹤", verticalSpaceText("小鹤双拼", isEnglish = false))
        assertEquals("五\n笔", verticalSpaceText("五笔86", isEnglish = false))
    }

    @Test fun generatesValidRimeSchemaFromBasePinyin() {
        val base = "schema:\n  schema_id: rime_ice\n  name: 雾凇拼音\n"
        val generated = ClearFlowLayout.preset.schema(base)
        assertTrue(generated.contains("schema_id: pinyin_clearflow"))
        assertTrue(generated.contains("name: \"ClearFlow\""))
    }
}
