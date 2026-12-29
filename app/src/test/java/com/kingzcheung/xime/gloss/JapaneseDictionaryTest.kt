package com.kingzcheung.xime.gloss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class JapaneseDictionaryTest {
    private val table by lazy {
        val file = listOf("src/main/assets/gloss/japanese_core_dict.tsv.gz", "app/src/main/assets/gloss/japanese_core_dict.tsv.gz")
            .map(::File).first { it.isFile }
        file.inputStream().use { JapaneseDictionary.parseGzip(it) }
    }

    @Test fun offlineCoreDictLooksUpCommonJapaneseWordsAndPrimaryReadings() {
        assertTrue("expected >= 50000 entries", table.surfaces.size >= 50000)
        assertEquals("こむ", table.primaryReading("込む"))
        assertEquals("こめる", table.primaryReading("込める"))
        assertEquals("こみ", table.primaryReading("込み"))
        assertEquals("わざと", table.primaryReading("態と"))
        assertEquals("たいぐう", table.primaryReading("待遇"))
        assertEquals("ようせい", table.primaryReading("要請"))
        assertEquals("らくご", table.primaryReading("落語"))
        assertEquals("かねつ", table.primaryReading("過熱"))
        assertEquals("とうきょう", table.primaryReading("東京"))
        assertEquals("にほんご", table.primaryReading("日本語"))
        assertEquals("えき", table.primaryReading("駅"))
    }

    @Test fun prefixSuffixAndKanaReverseLookupWorkLikeMoji() {
        val (_, prefix, suffix) = table.search("込", limit = 20)
        assertTrue("prefix of 込 should include 込む", prefix.any { it.surface == "込む" })
        assertTrue("prefix of 込 should include 込める", prefix.any { it.surface == "込める" })
        assertTrue("suffix of 込 should be non-empty", suffix.isNotEmpty())

        val (kanaHits, _, _) = table.search("わざと", limit = 20)
        assertTrue("kana lookup わざと should find 態と", kanaHits.any { it.surface == "態と" })

        val (kataHits, _, _) = table.search("タイグウ", limit = 20)
        assertTrue("katakana lookup タイグウ should find 待遇", kataHits.any { it.surface == "待遇" })
    }

    @Test fun kanjiDetectionAndKatakanaConversionWorkCleanly() {
        assertTrue(JapaneseDictionary.containsKanji("込む"))
        assertTrue(!JapaneseDictionary.containsKanji("ありがとう"))
        assertTrue(JapaneseDictionary.containsKana("態と"))
        assertEquals("たいぐう", JapaneseDictionary.katakanaToHiragana("タイグウ"))
        assertNotNull(table.lookup("求める"))
    }
}
