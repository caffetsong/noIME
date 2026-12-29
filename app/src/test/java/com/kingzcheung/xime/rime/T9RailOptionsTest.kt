package com.kingzcheung.xime.rime

import com.kingzcheung.xime.rime.T9InputController.SyllableOption
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.NineKeyFuzzyReadings
import com.kingzcheung.xime.settings.SpellingPatches.Fuzzy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class T9RailOptionsTest {
    private val native = listOf("ming" to 4, "ning" to 4, "min" to 3, "nin" to 3,
        "mi" to 2, "ni" to 2, "m" to 1, "n" to 1, "o" to 1)
    private val fuzzy = NineKeyFuzzyReadings(null, setOf(Fuzzy.IN))

    @Test fun mingKeepsEveryExactPrefixOnceDespiteLongerAndShorterFuzzyMatches() {
        val raw = fuzzy.options("6464")
        assertTrue(raw.any { it.pinyin == "min" && it.digits == 4 && it.near })
        assertTrue(raw.any { it.pinyin == "nin" && it.digits == 4 && it.near })
        assertTrue(raw.any { it.pinyin == "ming" && it.digits == 3 && it.near })
        val expected = native.map { SyllableOption(it.first, it.second) }
        assertEquals(expected, T9InputController.railOptions(native, "6464", fuzzy))
        assertEquals(expected, T9InputController.railOptions(native, "6464", null))
    }

    @Test fun anAlreadySelectedBoundaryStaysSelectedUntilTheNextInput() {
        val selected = T9InputController.railOptions(native, "6464", fuzzy, "min", 4)
        assertEquals(SyllableOption("min", 4, near = true), selected.single { it.pinyin == "min" })
        assertEquals(SyllableOption("nin", 3), selected.single { it.pinyin == "nin" })
        val next = T9InputController.railOptions(native, "64642", fuzzy)
        assertEquals(SyllableOption("min", 3), next.single { it.pinyin == "min" })
    }

    @Test fun groupedChoiceRetainsTheTypedBoundaryAndKeepsOtherKeypadMatchesSeparate() {
        val fuzzyS = NineKeyFuzzyReadings(null, setOf(Fuzzy.S))
        val long = listOf("qiu" to 3, "shu" to 3, "si" to 2, "s" to 1)
        val groups = T9InputController.railOptions(long, "748743", fuzzyS)
        assertEquals(listOf("qiu", "shu", "si", "s"), groups.map { it.label })
        assertEquals(SyllableOption("shu", 3, aliases = listOf("su")), groups[1])
        val short = listOf("pu" to 2, "qu" to 2, "ru" to 2, "su" to 2)
        val reverse = T9InputController.railOptions(short, "78743", fuzzyS)
        assertEquals(listOf("pu", "qu", "ru", "su"), reverse.map { it.label })
        assertEquals(2, reverse.last().digitLength)
        assertEquals(short.map { it.first }, T9InputController.railOptions(short, "78743", null).map { it.label })
    }

    @Test fun groupedReadingsKeepTheirRealKeyCountAndDoublePinyinCode() {
        val short = T9InputController.railOptions(listOf("xin" to 3), "946", fuzzy)
        assertEquals(SyllableOption("xin", 3, aliases = listOf("xing")), short.single { it.matches("xing") })
        val flypy = NineKeyFuzzyReadings(DoublePinyinScheme.FLYPY, setOf(Fuzzy.S))
        val double = T9InputController.railOptions(listOf("ignore" to 1), "7454", flypy)
        assertTrue(double.none { it.pinyin == "ignore" })
        assertEquals(SyllableOption("si", 2, "si", aliases = listOf("shi")), double.single { it.matches("shi") })
        assertEquals(double.size, double.distinctBy { it.pinyin }.size)
    }
}
