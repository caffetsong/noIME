package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.*
import org.junit.Assert.*
import org.junit.Test

/** 他 12-17：实体键盘打字不跟屏幕布局走，合并键布局换成同语言、同方案的 26 键方案。 */
class HardwareLetterSchemaTest {
    private val k17 = InputLayout("qwerty_17", "17键", LayoutKind.MERGED)
    private val profiles = mapOf(
        "rime_ice" to profile(InputScheme.PINYIN, InputLayout.QWERTY),
        "pinyin_14jian" to profile(InputScheme.PINYIN, InputLayout.MERGED14),
        "pinyin_17jian" to profile(InputScheme.PINYIN, k17),
        "t9_pinyin" to profile(InputScheme.PINYIN, InputLayout.T9),
        "luna_pinyin" to profile(InputScheme.PINYIN, InputLayout.QWERTY),
        "double_pinyin_flypy" to profile(InputScheme.DOUBLE_PINYIN, InputLayout.QWERTY),
        "double_pinyin_flypy_14jian" to profile(InputScheme.DOUBLE_PINYIN, InputLayout.MERGED14),
        "double_pinyin_flypy_t9" to profile(InputScheme.DOUBLE_PINYIN, InputLayout.T9),
        "wubi86" to profile(InputScheme.WUBI, InputLayout.QWERTY),
        "cyime_zhuyin" to profile(InputScheme.ZHUYIN, InputLayout.ZHUYIN),
        "stroke" to profile(InputScheme.STROKE, InputLayout.STROKE),
        "japanese_kana" to InputProfile(InputLanguage.JAPANESE, InputScheme.KANA, InputLayout.KANA, EngineProfile.Rime("japanese_kana")),
        "japanese" to InputProfile(InputLanguage.JAPANESE, InputScheme.ROMAJI, InputLayout.QWERTY, EngineProfile.Rime("japanese")),
    )
    private val doubleBase = mapOf("double_pinyin_flypy_14jian" to "double_pinyin_flypy", "double_pinyin_flypy_t9" to "double_pinyin_flypy")

    private fun profile(scheme: InputScheme, layout: InputLayout) =
        InputProfile(InputLanguage.CHINESE, scheme, layout, EngineProfile.Rime("x"))

    private fun choose(current: String, deployed: Collection<String> = profiles.keys, enabled: List<String> = profiles.keys.toList()) =
        HardwareLetterSchema.choose(current, { profiles.getValue(it) }, { doubleBase[it] }, deployed, enabled)

    @Test fun `merged and nine-key pinyin layouts type hardware letters with rime_ice`() {
        assertEquals("rime_ice", choose("pinyin_14jian"))
        assertEquals("rime_ice", choose("pinyin_17jian"))
        assertEquals("rime_ice", choose("t9_pinyin"))
    }

    @Test fun `double pinyin variants go back to their own 26-key scheme, never to full pinyin`() {
        assertEquals("double_pinyin_flypy", choose("double_pinyin_flypy_14jian"))
        assertEquals("double_pinyin_flypy", choose("double_pinyin_flypy_t9"))
    }

    @Test fun `schemes already typed letter by letter stay as they are`() {
        for (id in listOf("rime_ice", "luna_pinyin", "double_pinyin_flypy", "wubi86", "cyime_zhuyin", "japanese"))
            assertNull(id, choose(id))
    }

    @Test fun `keypads that are not letter layouts are left alone`() {
        assertNull(choose("stroke"))
        assertNull(choose("japanese_kana"))
    }

    @Test fun `only a schema already deployed is used, so switching never starts a deployment`() {
        val deployed = profiles.keys - "rime_ice"
        // 雾凇没部署：从启用的里找同语言、同方案的 26 键全拼。
        assertEquals("luna_pinyin", choose("pinyin_14jian", deployed = deployed))
        assertNull(choose("pinyin_14jian", deployed = deployed - "luna_pinyin"))
        assertNull(choose("double_pinyin_flypy_14jian", deployed = deployed - "double_pinyin_flypy"))
    }

    @Test fun `the fallback never crosses scheme or language`() {
        val deployed = setOf("pinyin_14jian", "double_pinyin_flypy", "wubi86", "japanese")
        assertNull(choose("pinyin_14jian", deployed = deployed))
    }

    @Test fun `needsLetterSchema is only true for merged and nine-key keyboards`() {
        assertTrue(HardwareLetterSchema.needsLetterSchema(profiles.getValue("pinyin_14jian")))
        assertTrue(HardwareLetterSchema.needsLetterSchema(profiles.getValue("t9_pinyin")))
        assertFalse(HardwareLetterSchema.needsLetterSchema(profiles.getValue("rime_ice")))
        assertFalse(HardwareLetterSchema.needsLetterSchema(profiles.getValue("pinyin_14jian").handwriting()))
    }
}
