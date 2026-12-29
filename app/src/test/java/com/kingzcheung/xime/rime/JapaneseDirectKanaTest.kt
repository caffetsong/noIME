package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JapaneseDirectKanaTest {
    @Test fun twelveKeyRomajiConvertsDirectlyToHiraganaAndKatakana() {
        assertEquals("あ", JapaneseDirectKana.romajiToKana("a", katakana = false))
        assertEquals("ア", JapaneseDirectKana.romajiToKana("a", katakana = true))
        assertEquals("し", JapaneseDirectKana.romajiToKana("si", katakana = false))
        assertEquals("シ", JapaneseDirectKana.romajiToKana("si", katakana = true))
        assertEquals("ん", JapaneseDirectKana.romajiToKana("nn", katakana = false))
        assertEquals("ン", JapaneseDirectKana.romajiToKana("nn", katakana = true))
        assertEquals("ー", JapaneseDirectKana.romajiToKana("-", katakana = false))
    }

    @Test fun twelveKeyModifierCyclesDakutenHandakutenAndSmallKana() {
        assertEquals('が', JapaneseDirectKana.cycleKanaModifier('か'))
        assertEquals('か', JapaneseDirectKana.cycleKanaModifier('が'))
        assertEquals('ば', JapaneseDirectKana.cycleKanaModifier('は'))
        assertEquals('ぱ', JapaneseDirectKana.cycleKanaModifier('ば'))
        assertEquals('は', JapaneseDirectKana.cycleKanaModifier('ぱ'))
        assertEquals('っ', JapaneseDirectKana.cycleKanaModifier('つ'))
        assertEquals('づ', JapaneseDirectKana.cycleKanaModifier('っ'))
        assertEquals('つ', JapaneseDirectKana.cycleKanaModifier('づ'))
        // Katakana cycles too
        assertEquals('バ', JapaneseDirectKana.cycleKanaModifier('ハ'))
        assertEquals('パ', JapaneseDirectKana.cycleKanaModifier('バ'))
        assertEquals('ハ', JapaneseDirectKana.cycleKanaModifier('パ'))
    }

    @Test fun directRomajiSessionOutputsKanaImmediately() {
        fun typeAll(input: String, katakana: Boolean = false, lLong: Boolean = true): String {
            val s = JapaneseDirectKana.DirectRomajiSession()
            val out = StringBuilder()
            for (c in input) {
                out.append(s.feed(c, katakana = katakana || c.isUpperCase(), lIsLongVowel = lLong).committed)
            }
            out.append(s.flushAll())
            return out.toString()
        }

        assertEquals("にほんご", typeAll("nihongo"))
        assertEquals("とうきょう", typeAll("toukyou"))
        assertEquals("さっぽろ", typeAll("sapporo"))
        assertEquals("にゃんこ", typeAll("nyanko"))
        assertEquals("こーひー", typeAll("ko-hi-"))
        assertEquals("こーひー", typeAll("kolhil", lLong = true))
        assertEquals("カタカナ", typeAll("katakana", katakana = true))
        assertEquals("コーヒー", typeAll("KO-HI-", katakana = false))
    }

    @Test fun directRomajiSessionBackspaceEditsPendingConsonantOnly() {
        val s = JapaneseDirectKana.DirectRomajiSession()
        val s1 = s.feed('s', katakana = false, lIsLongVowel = true)
        assertEquals("", s1.committed)
        assertEquals("s", s1.pending)
        val s2 = s.feed('h', katakana = false, lIsLongVowel = true)
        assertEquals("sh", s2.pending)
        assertTrue(s.backspace())
        assertEquals("s", s.pending)
        assertTrue(s.backspace())
        assertEquals("", s.pending)
        assertFalse(s.backspace())
    }
}
