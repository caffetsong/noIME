package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.InputScheme
import com.kingzcheung.xime.settings.LayoutFeature
import com.kingzcheung.xime.settings.LayoutFeatures
import com.kingzcheung.xime.settings.LayoutKeyProbe
import com.kingzcheung.xime.settings.LayoutTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 打着中文时屏幕键盘打的数字（12-19 群友）：字母键上滑、下滑、长按的角标数字接在打的字母后面（h2o、bo1bo2、s1s、w1w2w3），
 * 数字行照旧先上屏候选（11-21 误触数字行：pinyinzimu → 拼音字母1，di 点 2 → 第2）。
 */
class ScreenDigitAfterLettersTest {
    private val probe = object : LayoutKeyProbe {
        override fun tapsLowercaseLetters(layoutId: String) = true
        override fun hasMergedKeys(layoutId: String) = true
    }

    private fun lettersKept(layout: InputLayout, scheme: InputScheme = InputScheme.PINYIN) =
        LayoutFeatures.decide(LayoutFeature.CORNER_DIGIT_AFTER_LETTERS, scheme, LayoutTraits.of(layout, probe)).supported

    /** 按一串键：字母进组字区，数字按 [screenDigitCommitsCandidate] 上屏（候选用 [first] 代替），最后剩的字母照原样留着。 */
    private fun type(keys: String, numberRow: Boolean, layout: InputLayout = InputLayout.QWERTY,
        first: (String) -> String = { "<$it>" }): String {
        val out = StringBuilder()
        var composing = ""
        for (c in keys) {
            if (c.isLetter()) { composing += c; continue }
            if (composing.isNotEmpty()) {
                out.append(if (screenDigitCommitsCandidate(numberRow, lettersKept(layout))) first(composing) else composing)
                composing = ""
            }
            out.append(c)
        }
        return out.append(composing).toString()
    }

    @Test fun `corner digits keep the letters on 26 keys`() {
        assertEquals("h2o", type("h2o", numberRow = false))
        assertEquals("bo1bo2", type("bo1bo2", numberRow = false))
        assertEquals("s1s", type("s1s", numberRow = false))
        assertEquals("s2s", type("s2s", numberRow = false))
        assertEquals("w1w2w3", type("w1w2w3", numberRow = false))
        assertEquals("di2", type("di2", numberRow = false))
        assertEquals("rtx4060", type("rtx4060", numberRow = false))
    }

    @Test fun `number row still commits the candidate first`() {
        val first = mapOf("di" to "第", "pinyinzimu" to "拼音字母", "w" to "我")
        val pick = { s: String -> first[s] ?: "<$s>" }
        assertEquals("第2", type("di2", numberRow = true, first = pick))
        assertEquals("拼音字母1", type("pinyinzimu1", numberRow = true, first = pick))
        assertEquals("我1我2我3", type("w1w2w3", numberRow = true, first = pick))
    }

    /** 合并键、九键送进引擎的是键码（14 键 di 送 DU），原样上屏出不来按的字母：角标数字照旧先上屏候选。 */
    @Test fun `merged keys and t9 keep committing the candidate`() {
        assertTrue(lettersKept(InputLayout.QWERTY))
        assertTrue(lettersKept(InputLayout.QWERTY, InputScheme.DOUBLE_PINYIN))
        assertTrue(lettersKept(InputLayout.QWERTY, InputScheme.WUBI))
        assertTrue(lettersKept(InputLayout.QWERTY, InputScheme.EXTERNAL))
        for (layout in listOf(InputLayout.MERGED14, InputLayout.T9, InputLayout.ZHUYIN, InputLayout.STROKE))
            assertFalse(layout.id, lettersKept(layout))
        assertFalse("仓颉键上是字根", lettersKept(InputLayout.QWERTY, InputScheme.CANGJIE))
        assertEquals("<di>2", type("di2", numberRow = false, layout = InputLayout.MERGED14))
    }

    /** 只有数字行带 numberRow：键盘上数字行单走 onNumberRowText，字母键的上滑、下滑、长按照旧走 onCommitText。 */
    @Test fun `only the number row is wired as number row`() {
        val layout = File("src/main/java/com/kingzcheung/xime/ui/keyboard/KeyboardLayout.kt").readText()
        assertTrue(layout.contains("onInput = { text -> (onNumberRowText ?: onKeyPress)(text) }"))
        assertEquals("数字行只有一处", 1, Regex("""onNumberRowText \?: """).findAll(layout).count())
        val callbacks = File("src/main/java/com/kingzcheung/xime/service/ImeKeyboardCallbacks.kt").readText()
        assertTrue(callbacks.contains("onCommitText = { text -> commitKeyText(service, text, numberRow = false) }"))
        assertTrue(callbacks.contains("onNumberRowText = { text -> commitKeyText(service, text, numberRow = true) }"))
        val commit = File("src/main/java/com/kingzcheung/xime/service/ImeTextCommit.kt").readText()
        val body = commit.substringAfter("internal fun literalSubmission(")
        assertTrue(body.contains("screenDigitCommitsCandidate(numberRow,"))
        assertFalse("数字不再无条件先上屏候选", body.contains("strokeKeyboard || isComposingDigit(literal) ||"))
    }
}
