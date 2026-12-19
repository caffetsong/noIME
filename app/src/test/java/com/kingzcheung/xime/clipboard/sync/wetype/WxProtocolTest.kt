package com.kingzcheung.xime.clipboard.sync.wetype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WxProtocolTest {
    @Test fun snappyLiteralRoundTrip() {
        val compressed = byteArrayOf(5, 0x10, 'h'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte())
        assertEquals("hello", String(WxSnappy.decode(compressed, 16)))
    }

    @Test fun snappyCopyOverlap() {
        // 10 字节：字面量 'a' + 1 字节 offset 的拷贝（len=9，offset=1）
        val compressed = byteArrayOf(
            10,
            0x00, 'a'.code.toByte(),
            0x15, 0x01,
        )
        val out = WxSnappy.decode(compressed, 32)
        assertEquals("aaaaaaaaaa", String(out))
    }

    @Test fun snappyRejectsTruncated() {
        assertTrue(runCatching { WxSnappy.decode(byteArrayOf(10, 0x10, 'a'.code.toByte()), 32) }.isFailure)
        assertFalse(runCatching { WxSnappy.decode(byteArrayOf(2, 0x04, 'a'.code.toByte()), 32) }.isSuccess)
    }

    @Test fun secp128r1AgreeIsSymmetric() {
        val a = WxIdentity.randomPrivateHex()
        val b = WxIdentity.randomPrivateHex()
        val pubA = WxIdentity.publicKey(a)
        val pubB = WxIdentity.publicKey(b)
        assertEquals(pubA.length, 66)
        assertEquals(WxIdentity.agree(a, pubB), WxIdentity.agree(b, pubA))
        assertEquals(32, WxIdentity.agree(a, pubB).length)
    }

    @Test fun deviceCodeMatchesSdkFormat() {
        val uuid = "12345678-1234-1234-1234-123456789abc"
        val code = WxIdentity.deviceCode(uuid)
        assertEquals(64, code.length)
        val expectedPrefix = "AND" + "UniClipboard;research".take(17) + "123456781234"
        assertTrue(code.startsWith(expectedPrefix))
        assertEquals(code.substring(32), WxWire.md5Upper((code.substring(0, 32) + WxWire.SIGN_SALT).toByteArray()))
    }

    @Test fun cosUrlValidation() {
        assertTrue(WxWire.validateCos("https://bucket-1.cos.ap-guangzhou.myqcloud.com/a/b"))
        assertFalse(WxWire.validateCos("http://bucket-1.cos.ap-guangzhou.myqcloud.com/a"))
        assertFalse(WxWire.validateCos("https://evil.com/a"))
        assertFalse(WxWire.validateCos("https://user@bucket.cos.ap-guangzhou.myqcloud.com/a"))
        assertFalse(WxWire.validateCos("https://bucket.cos.ap-guangzhou.myqcloud.com:8443/a"))
    }
}
