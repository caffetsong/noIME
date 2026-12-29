package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.IncognitoState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PreviousMessageTest {
    private val chat = "com.tencent.mm"

    @Before fun reset() { PreviousMessage.clear(); IncognitoState.manual = false; IncognitoState.sensitiveEditor = false }
    @After fun clean() { PreviousMessage.clear(); IncognitoState.manual = false; IncognitoState.sensitiveEditor = false }

    @Test fun `an empty box after sending gets the message before it`() {
        PreviousMessage.committed(chat, "明天", secret = false, now = 1_000)
        PreviousMessage.committed(chat, "几点到？", secret = false, now = 2_000)
        assertEquals("明天几点到？", PreviousMessage.context(chat, secret = false, now = 3_000))
        assertEquals("明天几点到？\u001d", PreviousMessage.before("", chat, secret = false, now = 3_000))
        assertEquals("输入框里有字时用输入框里的", "我想", PreviousMessage.before("我想", chat, secret = false, now = 3_000))
        assertNull("读不到就不猜", PreviousMessage.before(null, chat, secret = false, now = 3_000))
    }

    @Test fun `only the same app, only a short while, only the last characters`() {
        PreviousMessage.committed(chat, "一二三四五六七八九十".repeat(8), secret = false, now = 0)
        assertEquals(PreviousMessage.MAX_CHARS, PreviousMessage.context(chat, secret = false, now = 1)!!.length)
        assertNull("别的应用", PreviousMessage.context("com.example.notes", secret = false, now = 1))
        assertNull("隔太久", PreviousMessage.context(chat, secret = false, now = PreviousMessage.MAX_AGE_MS + 1))
        PreviousMessage.committed(chat, "好的", secret = false, now = 0)
        PreviousMessage.committed("com.example.notes", "记一下", secret = false, now = 1)
        assertNull("换了应用就重来", PreviousMessage.context(chat, secret = false, now = 2))
        assertEquals("记一下", PreviousMessage.context("com.example.notes", secret = false, now = 2))
    }

    @Test fun `private fields and incognito keep nothing`() {
        PreviousMessage.committed(chat, "密码是", secret = true, now = 0)
        assertNull(PreviousMessage.context(chat, secret = false, now = 1))
        PreviousMessage.committed(chat, "你好", secret = false, now = 0)
        PreviousMessage.committed(chat, "123456", secret = true, now = 1)
        assertNull("密码框里打过字，之前的也清掉", PreviousMessage.context(chat, secret = false, now = 2))
        PreviousMessage.committed(chat, "你好", secret = false, now = 0)
        IncognitoState.manual = true
        assertNull(PreviousMessage.context(chat, secret = false, now = 1))
        PreviousMessage.committed(chat, "悄悄话", secret = false, now = 2)
        IncognitoState.manual = false
        assertNull("无痕时打的不记", PreviousMessage.context(chat, secret = false, now = 3))
    }

    @Test fun `another text box of the same app is another chat`() {
        val one = Any(); val other = Any()
        PreviousMessage.committed(chat, "明天见", secret = false, now = 0, connection = one)
        assertEquals("明天见", PreviousMessage.context(chat, secret = false, now = 1, connection = one))
        assertNull("换了聊天对象（宿主给了新的连接）", PreviousMessage.context(chat, secret = false, now = 1, connection = other))
        PreviousMessage.committed(chat, "好", secret = false, now = 2, connection = other)
        assertEquals("好", PreviousMessage.context(chat, secret = false, now = 3, connection = other))
    }

    @Test fun `deleting empties it`() {
        PreviousMessage.committed(chat, "打错了", secret = false, now = 0)
        PreviousMessage.clear()
        assertNull(PreviousMessage.context(chat, secret = false, now = 1))
    }
}
