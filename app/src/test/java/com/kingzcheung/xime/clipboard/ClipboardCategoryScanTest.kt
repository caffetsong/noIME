package com.kingzcheung.xime.clipboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #1016 #1023：点「邮箱」「地址」分类时长记录不能把主线程卡到被系统杀掉。 */
class ClipboardCategoryScanTest {
    private fun text(value: String) = ClipboardCard.Text(ClipboardItem(1, value, timestamp = 10))
    private val blob = buildString {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+."
        val random = java.util.Random(1)
        repeat(200_000) { append(alphabet[random.nextInt(alphabet.length)]) }
    }

    @Test fun longRecordWithoutAtIsFast() {
        val started = System.nanoTime()
        assertFalse(clipboardMatches(text(blob), ClipboardFilter.EMAIL))
        assertFalse(clipboardMatches(text("市省".repeat(100_000)), ClipboardFilter.ADDRESS))
        // 「电话」先挖掉邮箱，同一个正则，同样不能是平方。
        clipboardMatches(text(blob), ClipboardFilter.PHONE)
        // 旧正则：2 万字 2.8 秒；20 万字要几十分钟。要挡的是平方级，不是量机器快慢：GitHub 的机器忙时 1 秒会偶尔超过。
        assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
    }

    @Test fun emailDeepInsideLongRecordStillFound() {
        assertTrue(clipboardMatches(text(blob + " 联系 someone.name+tag@mail.example.com " + blob), ClipboardFilter.EMAIL))
        assertTrue(containsEmail("a@b.cn"))
        assertFalse(containsEmail("@@@ no mail here @"))
        // 邮箱里的数字不当电话（1234569016@qq.com），挖邮箱改成按 @ 找之后照旧。
        assertFalse(clipboardTextMatches("1234569016@qq.com", ClipboardFilter.PHONE))
        assertTrue(clipboardTextMatches("13812345678 someone@mail.example.com", ClipboardFilter.PHONE))
    }

    @Test fun addressOnLaterLineFound() {
        assertTrue(clipboardMatches(text("收件人：张三\n电话略\n北京市朝阳区建国路88号"), ClipboardFilter.ADDRESS))
        assertFalse(containsAddress("今天天气不错"))
    }
}
