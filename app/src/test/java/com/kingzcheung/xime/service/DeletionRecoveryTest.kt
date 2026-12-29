package com.kingzcheung.xime.service

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 「删字后给同音字」（用户反馈 10-31，默认关）：不回显已删错字，不挡接着删。 */
class DeletionRecoveryTest {
    private val index by lazy {
        File("src/main/assets/handwriting/hanzi_pinyin.tsv").bufferedReader(Charsets.UTF_8).useLines { pinyin ->
            File("src/main/assets/handwriting/hanzi_frequency.tsv").bufferedReader(Charsets.UTF_8).useLines { frequency ->
                HomophoneIndex.parse(pinyin, frequency)
            }
        }
    }

    @Test fun homophonesOfACommonTypoComeFirst() {
        val zai = index.homophones("在")
        assertTrue(zai.toString(), "再" in zai.take(3))
        assertFalse("在" in zai)
        assertTrue(zai.size <= DeletionRecovery.HOMOPHONE_LIMIT)
        // 的/地/得：同音不同调也给，同调的排前面
        val de = index.homophones("的")
        assertTrue(de.toString(), "地" in de && "得" in de)
    }

    @Test fun sameToneBeforeOtherTones() {
        val words = index.homophones("再") // zài
        val zai4 = words.indexOf("在")
        val zai1 = words.indexOf("灾") // zāi
        assertTrue(words.toString(), zai4 >= 0 && zai1 >= 0 && zai4 < zai1)
    }

    @Test fun umlautIsNotMixedWithU() {
        assertEquals("lü", HomophoneIndex.toneless("lǜ"))
        assertEquals("lu", HomophoneIndex.toneless("lù"))
        assertFalse(index.homophones("绿").contains("路"))
    }

    @Test fun nonHanOrUnknownHasNoHomophones() {
        assertTrue(index.homophones("a").isEmpty())
        assertTrue(index.homophones("😀").isEmpty())
        assertTrue(index.homophones("你好").isEmpty())
    }

    @Test fun onlySingleHanWithContextIsEligible() {
        for (text in listOf("", "好嘛", "!", " ", "a", "3", "😀", "é", "、", "👩‍💻")) {
            assertFalse(text, DeletionRecovery.eligible(text, "前文"))
        }
        assertTrue(DeletionRecovery.eligible("号", "你"))
        assertTrue(DeletionRecovery.eligible("𠀀", "你"))
        assertFalse(DeletionRecovery.eligible("号", ""))
        assertFalse(DeletionRecovery.eligible("号", "  "))
        assertTrue("好" in index.homophones("号").take(3))
        assertFalse("号" in index.homophones("号"))
    }

    @Test fun secondAndSubsequentDeletesStayQuietEvenAfterTheRowIsGone() {
        val sequence = DeletionRecovery()
        assertTrue(sequence.shouldOffer(1, 0, false, false))
        assertFalse(sequence.shouldOffer(1, 1500, false, true))
        for (i in 1..40) assertFalse(sequence.shouldOffer(1, 1500L + i * 50, false, false))
        assertFalse(sequence.shouldOffer(1, 5000, true, false))
        assertFalse(sequence.shouldOffer(1, 5050, false, false))
        assertTrue(sequence.shouldOffer(2, 5100, false, false))
        assertTrue(sequence.shouldOffer(2, 8000, false, false))
    }

    @Test fun expiredRowCannotDismissNewSuggestionsOrComposition() {
        val first = listOf("好", "浩")
        val second = listOf("好", "浩")
        val state = CandidateState(associationCandidates = first, deletionRecovery = first)
        assertTrue(state.isDeletionRecovery)
        assertEquals(CandidateState(), state.withoutDeletionRecovery(first))
        val next = state.copy(associationCandidates = second, deletionRecovery = second)
        assertSame(next, next.withoutDeletionRecovery(first))
        val normal = state.copy(associationCandidates = second)
        assertFalse(normal.isDeletionRecovery)
        assertSame(second, normal.withoutDeletionRecovery(first).associationCandidates)
        val composing = state.copy(associationCandidates = emptyList(), isComposing = true, inputText = "ni", candidates = listOf("你"))
        assertEquals(composing.copy(deletionRecovery = emptyList()), composing.withoutDeletionRecovery(first))
    }

    @Test fun qqNoSuggestionsChatBoxIsNotBlockedBySecretEditorGate() {
        val qqChat = EditorInfo().apply {
            packageName = "com.tencent.mobileqq"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        assertFalse(EditorInfoClassifier.isSecretEditor(qqChat))

        val password = EditorInfo().apply {
            packageName = "com.tencent.mobileqq"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        assertTrue(EditorInfoClassifier.isSecretEditor(password))

        val terminal = EditorInfo().apply {
            inputType = InputType.TYPE_NULL
        }
        assertTrue(EditorInfoClassifier.isSecretEditor(terminal))
    }

    @Test fun sameFieldRestartPreservesDeletionRecoveryOnlyWhenRemainingContextMatches() {
        val homophones = listOf("好", "浩", "豪")
        assertTrue(
            DeletionRecovery.keepAcrossSameFieldRestart(
                sameField = true,
                secretOrTerminal = false,
                selStart = 1,
                selEnd = 1,
                previousRecovery = homophones,
                committedBeforeDelete = "你",
                liveTextBeforeCursor = "你",
            )
        )
        // 清空输入框、光标移走、有选区、换输入框、秘密框均不保留
        assertFalse(
            DeletionRecovery.keepAcrossSameFieldRestart(
                sameField = true,
                secretOrTerminal = false,
                selStart = 0,
                selEnd = 0,
                previousRecovery = homophones,
                committedBeforeDelete = "你",
                liveTextBeforeCursor = "",
            )
        )
        assertFalse(
            DeletionRecovery.keepAcrossSameFieldRestart(
                sameField = true,
                secretOrTerminal = false,
                selStart = 2,
                selEnd = 2,
                previousRecovery = homophones,
                committedBeforeDelete = "我你",
                liveTextBeforeCursor = "他你",
            )
        )
        assertFalse(
            DeletionRecovery.keepAcrossSameFieldRestart(
                sameField = true,
                secretOrTerminal = false,
                selStart = 0,
                selEnd = 1,
                previousRecovery = homophones,
                committedBeforeDelete = "你",
                liveTextBeforeCursor = "你",
            )
        )
        assertFalse(
            DeletionRecovery.keepAcrossSameFieldRestart(
                sameField = false,
                secretOrTerminal = false,
                selStart = 1,
                selEnd = 1,
                previousRecovery = homophones,
                committedBeforeDelete = "你",
                liveTextBeforeCursor = "你",
            )
        )
        assertFalse(
            DeletionRecovery.keepAcrossSameFieldRestart(
                sameField = true,
                secretOrTerminal = true,
                selStart = 1,
                selEnd = 1,
                previousRecovery = homophones,
                committedBeforeDelete = "你",
                liveTextBeforeCursor = "你",
            )
        )
    }
}
