package com.kingzcheung.xime.glide

import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.rime.T9InputController.SyllableOption
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.NineKeyFuzzyReadings
import com.kingzcheung.xime.settings.SpellingPatches.Fuzzy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 九键滑行备选读音与左栏音节一致性永久回归测试（P0「还 / huan」跨路径防回归）。
 */
class T9GlideAndRailConsistencyTest {

    @Test
    fun topThreeGlideAlternativesExposeHuanAndGuanWhenTypedLandsOnNeighbor4825() {
        val readings = T9Glide.lineReadings(
            typed = "4825",
            codes = listOf("4825", "4826", "482"),
            doublePinyin = null,
        )
        val huan = readings.firstOrNull { it.pinyin == "huan" }
        val guan = readings.firstOrNull { it.pinyin == "guan" }
        assertNotNull("4826 in top-3 glide codes must expose 'huan' on left rail: $readings", huan)
        assertNotNull("4826 in top-3 glide codes must expose 'guan' on left rail: $readings", guan)
        assertEquals("4826", huan!!.code)
        assertEquals(4, huan.digits)
        assertEquals("4826", guan!!.code)
        assertEquals(4, guan.digits)
        // Prefixes already spellable by typed ("4825" starts with "482" -> gua/hua) must not be duplicated
        assertTrue(readings.none { it.pinyin == "hua" || it.pinyin == "gua" })
    }

    @Test
    fun engineInjectedTopCandidateSyllableRemainsOnLeftRailWithOrWithoutFuzzyReadings() {
        // When C++ readCurrentState / t9FirstSyllableOptionsJoined injects top candidate syllable "huan|4"
        // ahead of raw "4825" prefixes ("gua|3", "hua|3", "gu|2", "hu|2"), Kotlin railOptions must never drop it.
        val nativeFromEngine = listOf(
            "huan" to 4,
            "gua" to 3,
            "hua" to 3,
            "gu" to 2,
            "hu" to 2,
            "g" to 1,
            "h" to 1,
            "i" to 1,
        )
        val plain = T9InputController.railOptions(nativeFromEngine, "4825", null)
        assertEquals("huan", plain.first().pinyin)
        assertEquals(4, plain.first().digitLength)

        val fuzzyAll = NineKeyFuzzyReadings(null, Fuzzy.entries.toSet())
        val withFuzzy = T9InputController.railOptions(nativeFromEngine, "4825", fuzzyAll)
        assertTrue(
            "fuzzy rail grouping must retain engine-injected 'huan': $withFuzzy",
            withFuzzy.any { it.matches("huan") && it.digitLength == 4 },
        )

        // Selecting "huan" keeps its 4-digit boundary highlighted
        val selected = T9InputController.railOptions(nativeFromEngine, "4825", fuzzyAll, "huan", 4)
        assertEquals(SyllableOption("huan", 4), selected.first { it.pinyin == "huan" })
    }

    @Test
    fun allStandardSyllablesAndPolyphonicHuanHaiIngAreEncodableAcrossAllSchemes() {
        assertTrue("huan must be in SYLLABLES", "huan" in DoublePinyinScheme.SYLLABLES)
        assertTrue("hai must be in SYLLABLES", "hai" in DoublePinyinScheme.SYLLABLES)
        assertEquals("4826", T9Glide.digits("huan"))
        assertEquals("424", T9Glide.digits("hai"))

        val ingSyllables = DoublePinyinScheme.SYLLABLES.filter { it.endsWith("ing") }
        assertEquals("Mandarin has 11 standard -ing syllables", 11, ingSyllables.size)

        for (scheme in DoublePinyinScheme.ALL_BUILTINS) {
            for (syl in listOf("huan", "hai", "guan", "huang", "ying", "ming", "xing", "ping")) {
                val code = scheme.code(syl)
                assertNotNull("${scheme.id} must encode '$syl'", code)
                assertEquals("${scheme.id} code for '$syl' must be 2 keys", 2, code!!.length)
                if (!scheme.usesSemicolon) {
                    assertNotNull("${scheme.id} code '$code' must map to T9 digits", T9Glide.digits(code.lowercase()))
                }
            }
        }
    }
}
