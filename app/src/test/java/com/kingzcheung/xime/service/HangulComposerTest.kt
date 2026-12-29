package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 两벌식组字：按一串字母，看交出去的文字加上正在拼的音节是不是韩文里该有的样子。 */
class HangulComposerTest {
    private fun type(letters: String, composer: HangulComposer = HangulComposer()): String =
        letters.fold("") { text, letter -> text + composer.input(letter) } + composer.composing

    @Test fun `letters join into syllables`() {
        assertEquals("한", type("ㅎㅏㄴ"))
        assertEquals("한국", type("ㅎㅏㄴㄱㅜㄱ"))
        assertEquals("안녕하세요", type("ㅇㅏㄴㄴㅕㅇㅎㅏㅅㅔㅇㅛ"))
        assertEquals("감사합니다", type("ㄱㅏㅁㅅㅏㅎㅏㅂㄴㅣㄷㅏ"))
    }

    @Test fun `a vowel after a final takes that consonant into the next syllable`() {
        assertEquals("가바", type("ㄱㅏㅂㅏ"))
        // 两个字母的收音只带走后一个：닭 + ㅏ → 달가。
        assertEquals("달가", type("ㄷㅏㄹㄱㅏ"))
        assertEquals("닭", type("ㄷㅏㄹㄱ"))
        assertEquals("없어", type("ㅇㅓㅂㅅㅇㅓ"))
    }

    @Test fun `compound vowels and finals`() {
        assertEquals("과", type("ㄱㅗㅏ"))
        assertEquals("원", type("ㅇㅜㅓㄴ"))
        assertEquals("의", type("ㅇㅡㅣ"))
        assertEquals("값", type("ㄱㅏㅂㅅ"))
    }

    @Test fun `letters that cannot join stay as they are`() {
        assertEquals("ㄱㄱ", type("ㄱㄱ"))
        assertEquals("ㅏㅏ", type("ㅏㅏ"))
        // ㄸ 不能做收音：另起一个音节。
        assertEquals("가ㄸ", type("ㄱㅏㄸ"))
        assertEquals("가따", type("ㄱㅏㄸㅏ"))
    }

    @Test fun `backspace removes one letter of the syllable being typed`() {
        val composer = HangulComposer()
        type("ㄱㅏㄱ", composer)
        assertEquals("각", composer.composing)
        assertTrue(composer.backspace())
        assertEquals("가", composer.composing)
        assertTrue(composer.backspace())
        assertEquals("ㄱ", composer.composing)
        assertTrue(composer.backspace())
        assertEquals("", composer.composing)
        assertFalse(composer.backspace())
        // 退回去以后接着打，从剩下的字母接着拼。
        type("ㄱㅗ", composer)
        assertTrue(composer.backspace())
        type("ㅗㅏ", composer)
        assertEquals("과", composer.composing)
    }

    @Test fun `shift gives double consonants and ㅒ ㅖ`() {
        assertEquals('ㄲ', HangulComposer.SHIFTED['ㄱ'])
        assertEquals('ㅖ', HangulComposer.SHIFTED['ㅔ'])
        assertEquals("깨", type("ㄲㅐ"))
        assertTrue(HangulComposer.isJamo('ㅃ'))
        assertFalse(HangulComposer.isJamo('a'))
        assertFalse(HangulComposer.isJamo('ㅘ'))
    }

    /** 模拟支持标准 setComposingText、但 getTextBeforeCursor 恒返回 null 的异步富文本宿主（如 ColorOS 便签，#1062）。 */
    private class AsyncRichTextConnection(
        private val rejectComposing: Boolean = false,
    ) {
        val committed = StringBuilder()
        var composing: String = ""
        var readCalls = 0
        var deleteCalls = 0

        val text: String get() = committed.toString() + composing

        val ic: android.view.inputmethod.InputConnection = org.mockito.kotlin.mock {
            on { getTextBeforeCursor(org.mockito.kotlin.any(), org.mockito.kotlin.any()) }.thenAnswer {
                readCalls++
                null
            }
            on { getSelectedText(org.mockito.kotlin.any()) }.thenAnswer {
                readCalls++
                null
            }
            on { deleteSurroundingText(org.mockito.kotlin.any(), org.mockito.kotlin.any()) }.thenAnswer {
                deleteCalls++
                false
            }
            on { setComposingText(org.mockito.kotlin.any(), org.mockito.kotlin.any()) }.thenAnswer { inv ->
                if (rejectComposing) false
                else {
                    composing = inv.getArgument<CharSequence?>(0)?.toString().orEmpty()
                    true
                }
            }
            on { commitText(org.mockito.kotlin.any(), org.mockito.kotlin.any()) }.thenAnswer { inv ->
                composing = ""
                committed.append(inv.getArgument<CharSequence?>(0)?.toString().orEmpty())
                true
            }
            on { finishComposingText() }.thenAnswer {
                if (composing.isNotEmpty()) {
                    committed.append(composing)
                    composing = ""
                }
                true
            }
            on { beginBatchEdit() }.thenReturn(true)
            on { endBatchEdit() }.thenReturn(true)
        }
    }

    private fun sessionType(session: HangulEditorSession, host: AsyncRichTextConnection, letters: String) {
        for (c in letters) {
            val step = session.input(
                jamo = c,
                ic = host.ic,
                useComposingSpan = true,
                replaceBeforeCursor = { _, _ -> false },
                commitFallback = { text -> host.ic.commitText(text, 1) },
            )
            assertTrue("jamo $c should be accepted", step != null)
        }
    }

    @Test fun `composing span builds syllables without synchronous getTextBeforeCursor`() {
        val host = AsyncRichTextConnection()
        val session = HangulEditorSession()
        sessionType(session, host, "ㅇㅏㄴ")
        assertEquals("안", host.text)
        assertEquals("안", host.composing)
        assertEquals("never blocks main thread reading host text", 0, host.readCalls)
        assertEquals("never calls deleteSurroundingText while composing", 0, host.deleteCalls)

        // 继续打下一个音节及快打重复 ㅇㅏ：不漏字、不错拼。
        sessionType(session, host, "ㄴㅕㅇㅎㅏㅅㅔㅇㅛ")
        assertEquals("안녕하세요", host.text)
        assertEquals(0, host.readCalls)

        val rapidHost = AsyncRichTextConnection()
        val rapid = HangulEditorSession()
        sessionType(rapid, rapidHost, "ㅇㅏㅇㅏㅇㅏ")
        assertEquals("아아아", rapidHost.text)
        assertEquals(0, rapidHost.readCalls)
    }

    @Test fun `composing span splits compound final and supports step backspace`() {
        val host = AsyncRichTextConnection()
        val session = HangulEditorSession()
        sessionType(session, host, "ㄷㅏㄹㄱㅏ")
        assertEquals("달가", host.text)
        assertEquals("달", host.committed.toString())
        assertEquals("가", host.composing)

        // 退格拆掉当前音节 가 → ㄱ → 空，不依赖 getTextBeforeCursor。
        assertEquals("가" to "ㄱ", session.backspace(host.ic, true) { _, _ -> false })
        assertEquals("달ㄱ", host.text)
        assertEquals("ㄱ" to "", session.backspace(host.ic, true) { _, _ -> false })
        assertEquals("달", host.text)
        assertFalse(session.isActive)
        assertEquals(null, session.backspace(host.ic, true) { _, _ -> false })
        assertEquals(0, host.readCalls)
    }

    @Test fun `finish and selection jump prevent overwriting syllable on emoji or caret move`() {
        val host = AsyncRichTextConnection()
        val session = HangulEditorSession()
        sessionType(session, host, "ㅇㅏㄴ")
        // 模拟粘贴/表情/补全前定格：안 变为正文，随后 commitText 不覆盖它。
        session.finish(host.ic, finishSpan = true)
        assertEquals("안", host.committed.toString())
        assertEquals("", host.composing)
        host.ic.commitText("😊", 1)
        assertEquals("안😊", host.text)

        // 模拟宿主已回执组合区后用户点击到别处：重置会话，下一键从新音节起拼。
        sessionType(session, host, "ㅎㅏ")
        assertTrue(session.inComposingSpan)
        session.onSelectionChanged(host.ic, selStart = 3, selEnd = 3, candidatesStart = 2, candidatesEnd = 3)
        assertTrue(session.inComposingSpan)
        session.onSelectionChanged(host.ic, selStart = 0, selEnd = 0, candidatesStart = -1, candidatesEnd = -1)
        assertFalse(session.isActive)
    }

    @Test fun `falls back to replaceBeforeCursor when composing span is disabled or rejected`() {
        val host = AsyncRichTextConnection(rejectComposing = true)
        val buffer = StringBuilder()
        val session = HangulEditorSession()
        for (c in "ㅎㅏㄴ") {
            val step = session.input(
                jamo = c,
                ic = host.ic,
                useComposingSpan = false,
                replaceBeforeCursor = { expected, replacement ->
                    if (buffer.endsWith(expected)) {
                        buffer.delete(buffer.length - expected.length, buffer.length)
                        buffer.append(replacement)
                        true
                    } else false
                },
                commitFallback = { text -> buffer.append(text); true },
            )
            assertTrue(step != null)
        }
        assertEquals("한", buffer.toString())
        assertFalse(session.inComposingSpan)
    }
}
