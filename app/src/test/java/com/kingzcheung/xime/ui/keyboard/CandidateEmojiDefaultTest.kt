package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用户 12-04「表情联想问的人太多了，能不能默认打开」与 12-27 拍板全部表情、希腊字母默认开：换新键让老用户 save() 顺手写下的关不再算数。 */
class CandidateEmojiDefaultTest {
    @Test fun `emoji suggestions default on under a new key`() {
        assertTrue(KeyboardInputPreferences().candidateEmoji)
        assertEquals("candidate_emoji_v2", KeyboardInputPreferences.CANDIDATE_EMOJI_KEY)
        assertTrue(KeyboardInputPreferences().greekLetters)
        assertEquals("greek_letter_candidates_v2", KeyboardInputPreferences.GREEK_LETTERS_KEY)
    }
}
