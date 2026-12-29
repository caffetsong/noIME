package com.kingzcheung.xime.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiDrawableTest {
    @Test fun emojiTheSystemFontCannotDrawIsLeftOut() {
        // #387: 系统字体没有新版 emoji 时，面板里不放空白方块。
        val categories = listOf(EmojiCategory("笑脸", "😀", emojis = listOf("😀", "🫠", "😂")))
        val shown = EmojiData.drawable(categories) { it != "🫠" }
        assertEquals(listOf("😀", "😂"), shown.single().emojis)
        assertEquals("笑脸", shown.single().name)
    }

    /** #1220：系统字体画得出 🈶，只是没登记「🈶 + FE0F」这个变体，面板里照样要有。 */
    @Test fun emojiWithoutVariantEntryIsKeptWhenTheCharacterItselfDraws() {
        val font = setOf("\uD83C\uDE36", "\u2764\uFE0F", "1")
        assertTrue(EmojiData.hasDrawableGlyph("\uD83C\uDE36\uFE0F") { it in font })
        assertTrue(EmojiData.hasDrawableGlyph("\u2764\uFE0F") { it in font })
        // 字符本身也画不出：照旧不放，不出空白方块。
        assertFalse(EmojiData.hasDrawableGlyph("\uD83C\uDE3A\uFE0F") { it in font })
        // 键帽、拼接表情拼不出来会散成几个字符，只按整串查。
        assertFalse(EmojiData.hasDrawableGlyph("1\uFE0F\u20E3") { it in font })
        assertFalse(EmojiData.hasDrawableGlyph("\uD83C\uDFF3\uFE0F\u200D\uD83C\uDF08") { it in font })
    }
}
