package com.kingzcheung.xime.service

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** One manual Space immediately after choosing an English prefix completion. */
internal class SelectedEnglishCompletion {
    data class Pick(val word: String, val shortcutCode: String?, val session: Long, val end: Int) {
        fun matchesSpace(editor: Long, caret: Int?, before: String?): Boolean =
            editor == session && caret == end + 1 && before == "$word "

        fun isShortcut(matches: (String) -> List<String>): Boolean =
            shortcutCode?.let { word in matches(it) } == true
    }
    private var pending: Pick? = null
    private var delivering: Pick? = null
    private var spaceCommitted = false

    fun accepts(prefix: String, word: String, spellingSuggestions: Boolean): Boolean {
        if (prefix.isEmpty() || word == prefix || EnglishNextWords.key(word) == null) return false
        // Letters only: im → I'm (contraction) and thankyou → thank you (split) are completions of what was typed too
        // (12-14 tablet: picking I'm or thank you and pressing Space gave no next word).
        if (letters(word).startsWith(letters(prefix))) return true
        // Other Latin-word candidates here come from spelling suggestions or user shortcuts.
        // Shortcuts are checked against the selected code before offering a following word.
        // Corrections start at two letters (ot → of), the same as TypoCorrection.MIN_LENGTH.
        return spellingSuggestions && prefix.length >= 2 && prefix.all { it in 'a'..'z' || it in 'A'..'Z' }
    }

    fun arm(prefix: String, word: String, session: Long, caret: Int?, phrasesEnabled: Boolean,
            spellingSuggestions: Boolean = false) {
        pending = if (caret != null && caret >= prefix.length && accepts(prefix, word, spellingSuggestions))
            Pick(word, prefix.takeIf { phrasesEnabled }, session, caret + word.length - prefix.length) else null
    }

    fun clear() {
        pending = null
        delivering = null
        spaceCommitted = false
    }

    fun onSpaceCommitted(pick: Pick): Boolean {
        if (delivering !== pick) return false
        spaceCommitted = true
        return true
    }

    fun isCurrent(pick: Pick): Boolean = delivering === pick && spaceCommitted

    fun onSelection(start: Int, end: Int, currentCaret: () -> Int?) {
        val selected = pending ?: delivering ?: return
        val expected = selected.end + if (spaceCommitted) 1 else 0
        // The editor may acknowledge Space before commitText returns, or deliver an old selection.
        fun expectedCaret(pos: Int?) = pos == expected ||
            (delivering != null && !spaceCommitted && pos == expected + 1)
        if ((start != end || !expectedCaret(end)) && !expectedCaret(currentCaret())) clear()
    }

    fun take(key: String, hardware: Boolean): Pick? {
        val pick = pending
        clear()
        delivering = pick?.takeIf { key == "space" && !hardware }
        return delivering
    }

    companion object {
        private fun letters(text: String): String = text.lowercase().filter { it in 'a'..'z' }

        fun allowed(english: Boolean, secret: Boolean, internal: Boolean, scoped: Boolean, privatePick: Boolean = false): Boolean =
            english && !secret && !internal && !scoped && !privatePick

        /** Only queried on an eligible pick/manual space. Editors without a reliable caret skip suggestions. */
        fun caret(connection: InputConnection?): Int? {
            if (connection == null) return null
            return runCatching {
                val window = connection.readSurroundingWindow(0, 0, 0)
                    ?.takeIf { it.startOffset >= 0 }
                    ?: connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 1; hintMaxLines = 1 }, 0)
                window?.takeIf { it.startOffset >= 0 && it.selectionStart >= 0 && it.selectionStart == it.selectionEnd }
                    ?.let { it.startOffset + it.selectionEnd }
            }.getOrNull()
        }
    }
}
