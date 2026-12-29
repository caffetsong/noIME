package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnglishPreviousWordTest {
    @Test fun `the word right before the one being typed`() {
        assertEquals("I'm", EnglishPreviousWord.before("Hello, I'm fime", "fime"))
        assertEquals("the", EnglishPreviousWord.before("on the  beed", "beed"))
    }

    @Test fun `no previous word across punctuation, at the start or glued to symbols`() {
        assertNull(EnglishPreviousWord.before("fime", "fime"))
        assertNull(EnglishPreviousWord.before("Done. fime", "fime"))
        assertNull(EnglishPreviousWord.before("e-mail fime", "fime"))
        assertNull(EnglishPreviousWord.before("I'mfime", "fime"))
        assertNull(EnglishPreviousWord.before("42 fime", "fime"))
    }

    @Test fun `an opening quote or bracket before the word is fine`() {
        assertEquals("I", EnglishPreviousWord.before("\"I fime", "fime"))
        assertEquals("we", EnglishPreviousWord.before("(we fime", "fime"))
    }
}
