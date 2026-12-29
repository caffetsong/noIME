package com.kingzcheung.xime.settings

import com.kingzcheung.xime.service.pauseInputLetters
import com.kingzcheung.xime.service.pauseRefines
import com.kingzcheung.xime.service.screenDigitKeepsCapitals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 全输入方案核心管线契约回归矩阵（防静默跳过门禁，覆盖 F1–F4、F6–F9、F13–F14、F18）：
 * 验证动态生成方案（自建合并键全拼/双拼、微软分号双拼、自定义双拼）与内置方案（五笔繁体、笔画、Colemak/ClearFlow）
 * 在停顿重排、中英混输、单打英文词、生僻字、繁体输出、纯大写+数字等链路上均不发生静默跳过。
 */
class SchemaFeatureAuditMatrixTest {

    private fun assetFile(rel: String): File = listOf(
        File("src/main/assets/$rel"),
        File("app/src/main/assets/$rel"),
    ).first { it.isFile }

    private fun sampleFlypy26Yaml(): String = """
        schema:
          schema_id: double_pinyin_flypy
          name: 小鹤双拼
          version: "1"
          description: |
            小鹤双拼
          dependencies:
            - melt_eng
            - cyime_pause_double_pinyin_flypy
        speller:
          alphabet: zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA
          algebra:
            - xform/^([jqxy])u/${'$'}1v/
        translator:
          dictionary: rime_ice
          prism: double_pinyin_flypy
          enable_correction: true
          preedit_format:
            - xform/([bpmfdtnljqx])n/${'$'}1iao/
        melt_eng:
          dictionary: melt_eng
          enable_completion: true
        cyime_omission_schema: cyime_pause_double_pinyin_flypy
        cyime_pause_correction:
          margin: 3.0
        t9:
          sentence_rescore: true
          rescore_keys_per_syllable: 2
          sentence_model: t9_rerank
          model_sentences_on_pause: true
          sentence_beam: 8
          learned_evidence_share: 0.5
          correction_lead_bias: 2.3
    """.trimIndent() + "\n"

    private fun sampleRimeIceYaml(): String = """
        schema:
          schema_id: rime_ice
          name: 雾凇拼音
          version: "1"
          dependencies:
            - melt_eng
            - cyime_omission
            - cyime_letter_swap
        speller:
          alphabet: zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA
          algebra:
            - abbrev/^(.*[A-Z].*)${'$'}/\L${'$'}1/
            - derive/^([zcs])h/${'$'}1/
        translator:
          dictionary: rime_ice
          prism: rime_ice
        melt_eng:
          dictionary: melt_eng
          enable_completion: true
        cyime_omission_schema: cyime_omission
        cyime_edit_schema: cyime_letter_swap
        t9:
          sentence_rescore: true
          sentence_model: t9_rerank
          model_sentences_on_pause: true
          sentence_beam: 8
          learned_evidence_share: 0.5
    """.trimIndent() + "\n"

    @Test fun f2_microsoftSemicolonAnd14KeyExactLettersPassPauseInputGate() {
        // Microsoft/Sogou/Ziguang double pinyin with ';' (ing) must pass pauseInputLetters
        assertTrue(pauseInputLetters("j;t;wom;qk", merged14 = false, allowSemicolon = true))
        assertTrue(pauseInputLetters("xi'an", merged14 = false, allowSemicolon = false))
        // 14-key with swiped exact lowercase letter must still pass pauseInputLetters
        assertTrue(pauseInputLetters("GAOlAO", merged14 = true))
        assertTrue(pauseInputLetters("GAOlaO", merged14 = true))
        assertFalse(pauseInputLetters("DNA123", merged14 = false, allowSemicolon = true))
    }

    @Test fun f3_f8_f9_customMergedFullAndDoublePinyinPreservePauseRerankEnglishAndRareChars() {
        val mergedLayout = CustomKeyboardLayout(
            id = "custom_pinyin_" + "a".repeat(32),
            name = "测试14键自建",
            rows = listOf(
                listOf("qw", "er", "ty", "ui", "op"),
                listOf("as", "df", "gh", "jk", "l"),
                listOf("zx", "cv", "bn", "m"),
            ),
        )
        // Custom merged full-pinyin schema
        val fullYaml = mergedLayout.schema(sampleRimeIceYaml())
        assertTrue("F3: custom merged full-pinyin keeps empty cyime_omission_schema sentinel",
            fullYaml.contains("cyime_omission_schema: \"\""))
        assertFalse("F3: custom merged full-pinyin must drop 26-key cyime_edit_schema",
            fullYaml.contains("cyime_edit_schema:"))
        assertTrue("F3: merged beam raised to 16", fullYaml.contains("  sentence_beam: 16"))
        assertTrue("F3: merged learned_evidence_share set to 0", fullYaml.contains("  learned_evidence_share: 0"))
        assertTrue("F9: custom merged full-pinyin sets cyime_rare_merged_keys: true",
            fullYaml.contains("cyime_rare_merged_keys: true"))
        assertTrue("custom merged full-pinyin rewires melt_eng prism",
            fullYaml.contains("  prism: ${mergedLayout.englishSchemaId}"))

        // Custom merged double-pinyin schema
        val dpYaml = DoublePinyinScheme.FLYPY.layoutSchema(
            base26 = sampleFlypy26Yaml(),
            layoutVariantId = DoublePinyinScheme.layoutVariantId(DoublePinyinScheme.FLYPY.id, mergedLayout.id),
            layoutName = mergedLayout.name,
            groups = mergedLayout.mergedGroups,
            englishPrism = mergedLayout.englishSchemaId,
        )
        assertTrue("F3: custom merged double-pinyin keeps empty cyime_omission_schema sentinel",
            dpYaml.contains("cyime_omission_schema: \"\""))
        assertTrue("F3: custom merged double-pinyin keeps model_sentences_on_pause: true",
            dpYaml.contains("model_sentences_on_pause: true"))
        assertTrue("F3: custom merged double-pinyin raises sentence_beam to 16",
            dpYaml.contains("  sentence_beam: 16"))
        assertTrue("F3: custom merged double-pinyin sets learned_evidence_share to 0",
            dpYaml.contains("  learned_evidence_share: 0"))
        assertTrue("F8: custom merged double-pinyin rewires melt_eng to layout english prism",
            dpYaml.contains("  prism: ${mergedLayout.englishSchemaId}"))

        // Pause refine gate allows custom merged full & double pinyin
        val customMergedTraits = LayoutTraits(mergedLayout.id, letterKeys = true, mergedKeys = true,
            oneKeyPerLetter = false, tap = TapCode.LOWERCASE_LETTER, slideOutLetters = true)
        assertTrue(pauseRefines(false, InputScheme.PINYIN, customMergedTraits))
        assertTrue(pauseRefines(false, InputScheme.DOUBLE_PINYIN, customMergedTraits))
    }

    @Test fun f7_wubiTraditionalSchemasUseStarDateTranslatorAndUniquifier() {
        val trad = assetFile("rime_chinese/wubi86_trad.schema.yaml").readText(Charsets.UTF_8)
        assertTrue("F7: wubi86_trad must use lua_translator@*date_translator",
            trad.contains("lua_translator@*date_translator"))
        assertTrue("F7: wubi86_trad must declare uniquifier", trad.contains("- uniquifier"))
        assertTrue("F7: wubi86_trad keeps zh_trad reset: 1", trad.contains("name: zh_trad") && trad.contains("reset: 1"))

        val tradPy = assetFile("rime_chinese/wubi86_trad_pinyin.schema.yaml").readText(Charsets.UTF_8)
        assertTrue("F7: wubi86_trad_pinyin must use lua_translator@*date_translator",
            tradPy.contains("lua_translator@*date_translator"))
    }

    @Test fun f14_builtinLetterLayoutsKeepAllCapitalsLiteralBeforeDigits() {
        for (schemaId in listOf("rime_ice", "pinyin_colemak", "pinyin_clearflow", "pinyin_qwjrtk", "pinyin_cyletix10")) {
            val profile = InputProfiles.describe(schemaId)
            assertTrue("F14: $schemaId must preserve N1/B12 pure capitals before digits",
                screenDigitKeepsCapitals(profile, "DNA"))
        }
        // Merged 14-key uses uppercase representative letters and must NOT treat them as literal English capitals
        val p14 = InputProfiles.describe("pinyin_14jian")
        assertFalse(screenDigitKeepsCapitals(p14, "DU"))
    }

    @Test fun f18_strokeSchemaProtectsUserPhrasesWithTraditionalizeUser() {
        val stroke = assetFile("rime_chinese/stroke.schema.yaml").readText(Charsets.UTF_8)
        assertTrue("F18: stroke must include traditionalize_user filter", stroke.contains("- simplifier@traditionalize_user"))
        assertTrue("F18: stroke traditionalize must exclude user_table", stroke.contains("excluded_types: [user_table]"))
        assertTrue("F18: stroke traditionalize_user must use cyime_s2tw_user.json", stroke.contains("opencc_config: cyime_s2tw_user.json"))
    }
}
