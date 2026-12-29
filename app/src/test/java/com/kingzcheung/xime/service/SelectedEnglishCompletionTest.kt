package com.kingzcheung.xime.service

import org.junit.Assert.*
import org.junit.Test

class SelectedEnglishCompletionTest {
    private val selection = SelectedEnglishCompletion()
    private fun pick(phrases: Boolean = false) = selection.arm("tha", "thank", 41L, 13, phrases)

    @Test fun softSpaceImmediatelyAfterPickKeepsSelectedWordAndConsumesItOnce() {
        pick()
        val pending = requireNotNull(selection.take("space", false))
        assertTrue(pending.matchesSpace(41L, 16, "thank "))
        assertFalse(pending.matchesSpace(41L, 17, "thank  "))
        assertFalse(pending.matchesSpace(41L, 16, "other "))
        assertNull(selection.take("space", false))
    }

    @Test fun movingCaretEvenToAnotherCopyOfTheWordOrSelectingTextCancels() {
        pick()
        selection.onSelection(5, 5) { 5 }
        assertNull(selection.take("space", false))
        pick()
        selection.onSelection(12, 15) { null }
        assertNull(selection.take("space", false))
        pick()
        val pending = requireNotNull(selection.take("space", false))
        assertFalse(pending.matchesSpace(41L, 24, "thank "))
    }

    @Test fun moveAwayAndBackOrTypeAgainWhileDictionaryLoadsCancelsLateResult() {
        pick()
        val moved = requireNotNull(selection.take("space", false))
        selection.onSelection(16, 16) { 16 }
        assertTrue(selection.onSpaceCommitted(moved))
        selection.onSelection(10, 10) { 10 }
        selection.onSelection(16, 16) { 16 }
        assertFalse(selection.isCurrent(moved))
        pick()
        val repeated = requireNotNull(selection.take("space", false))
        assertTrue(selection.onSpaceCommitted(repeated))
        assertNull(selection.take("space", false))
        assertFalse(selection.isCurrent(repeated))
    }

    @Test fun staleEarlierEditorAckWithCurrentCaretAtEndKeepsPendingPick() {
        pick()
        selection.onSelection(13, 13) { 15 }
        assertNotNull(selection.take("space", false))
    }

    @Test fun differentEditorDeleteNewLetterAndHardwareSpaceCancel() {
        pick()
        assertFalse(requireNotNull(selection.take("space", false)).matchesSpace(42L, 16, "thank "))
        for (key in listOf("delete", "a", "enter")) {
            pick()
            assertNull(selection.take(key, false))
            assertNull(selection.take("space", false))
        }
        pick()
        assertNull(selection.take("space", true))
        pick()
        selection.clear()
        assertNull(selection.take("space", false))
    }

    @Test fun privateScopedAndNonEnglishEditorsNeverRequestNextWord() {
        assertTrue(SelectedEnglishCompletion.allowed(true, false, false, false))
        assertFalse(SelectedEnglishCompletion.allowed(true, true, false, false))
        assertFalse(SelectedEnglishCompletion.allowed(true, false, true, false))
        assertFalse(SelectedEnglishCompletion.allowed(true, false, false, true))
        assertFalse(SelectedEnglishCompletion.allowed(false, false, false, false))
        assertFalse(SelectedEnglishCompletion.allowed(true, false, false, false, privatePick = true))
    }

    @Test fun shortcutEvenWhenItLooksLikeAnEnglishCompletionIsExcluded() {
        pick(phrases = true)
        val sameSpelling = requireNotNull(selection.take("space", false))
        assertTrue(sameSpelling.isShortcut { code -> if (code == "tha") listOf("thank") else emptyList() })
        assertFalse(sameSpelling.isShortcut { listOf("other") })
        pick()
        assertFalse(requireNotNull(selection.take("space", false)).isShortcut { error("phrases are off") })
        selection.arm("cy2", "版本Alpha2", 41L, 13, true)
        assertNull(selection.take("space", false))
    }

    // 12-14 平板：点缩写 I'm、拆开的 thank you、两个字母的改正 of 以后按空格也要出下一词。
    @Test fun contractionSplitAndShortCorrectionPicksOfferNextWord() {
        assertTrue(selection.accepts("im", "I'm", spellingSuggestions = false))
        assertTrue(selection.accepts("thankyou", "thank you", spellingSuggestions = false))
        assertTrue(selection.accepts("ot", "of", spellingSuggestions = true))
        assertFalse(selection.accepts("ot", "of", spellingSuggestions = false))
        assertEquals("you", EnglishNextWords.key("thank you"))
        assertEquals("im", EnglishNextWords.key("I'm"))
    }
}
