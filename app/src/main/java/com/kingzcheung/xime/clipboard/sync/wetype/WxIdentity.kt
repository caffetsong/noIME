package com.kingzcheung.xime.clipboard.sync.wetype

import java.math.BigInteger
import java.security.SecureRandom
import java.util.Locale

/**
 * 微信输入法设备身份：secp128r1 长期密钥（ECDH 会话密钥用）+ 设备码（SDK 格式）。
 * 只保存 16 字节私钥标量的十六进制，公钥每次由私钥推出。
 */
internal object WxIdentity {
    private val P = BigInteger("FFFFFFFDFFFFFFFFFFFFFFFFFFFFFFFF", 16)
    private val A = P.subtract(BigInteger.valueOf(3))
    private val N = BigInteger("FFFFFFFE0000000075A30D1B9038A115", 16)
    private val GX = BigInteger("161FF7528B899B2D0C28607CA52C5B86", 16)
    private val GY = BigInteger("CF5AC8395BAFEB13C02DA292DDED7A83", 16)
    private val B = (GY.multiply(GY) - GX.pow(3) - A.multiply(GX)).mod(P)
    private val random = SecureRandom()

    fun randomPrivateHex(): String {
        while (true) {
            val buf = ByteArray(16)
            random.nextBytes(buf)
            val d = BigInteger(1, buf)
            if (d.signum() > 0 && d < N) return fixedHex(d, 16)
        }
    }

    /** "04" + X(16B) + Y(16B) 的十六进制大写（与 SDK 的 33 字节未压缩点一致）。 */
    fun publicKey(privHex: String): String {
        if (privHex.length != 32) throw WxException("私钥格式不对")
        val q = mul(BigInteger(privHex, 16), GX to GY) ?: throw WxException("公钥计算失败")
        return "04" + fixedHex(q.first, 16) + fixedHex(q.second, 16)
    }

    /** 与对端公钥做 ECDH，返回 32 个 ASCII 十六进制字符（直接当 AES-256 密钥字节用）。 */
    fun agree(privHex: String, peerPub: String): String {
        if (privHex.length != 32) throw WxException("私钥格式不对")
        val raw = hexBytes(peerPub.trim())
        if (raw.size != 33 || raw[0].toInt() != 4) throw WxException("对端公钥格式不对")
        val x = BigInteger(1, raw.copyOfRange(1, 17))
        val y = BigInteger(1, raw.copyOfRange(17, 33))
        if ((y.multiply(y).subtract(x.pow(3)).subtract(A.multiply(x)).subtract(B)).mod(P).signum() != 0) {
            throw WxException("对端公钥不在曲线上")
        }
        val s = mul(BigInteger(privHex, 16), x to y) ?: throw WxException("ECDH 失败")
        return fixedHex(s.first, 16)
    }

    /** SDK 同款设备码：AND + "UniClipboard;research" 前 17 字符 + uuid 前 12 位十六进制 + MD5 校验。 */
    fun deviceCode(uuid: String): String {
        val prefix = "AND" + "UniClipboard;research".take(17) + uuid.replace("-", "").take(12)
        return prefix + WxWire.md5Upper((prefix + WxWire.SIGN_SALT).toByteArray(Charsets.US_ASCII))
    }

    private fun add(p1: Pair<BigInteger, BigInteger>?, p2: Pair<BigInteger, BigInteger>?): Pair<BigInteger, BigInteger>? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        val (x1, y1) = p1
        val (x2, y2) = p2
        if (x1 == x2 && (y1 + y2).mod(P) == BigInteger.ZERO) return null
        val lam = if (p1 == p2) {
            (x1.multiply(x1).multiply(BigInteger.valueOf(3)).add(A))
                .multiply(y1.multiply(BigInteger.valueOf(2)).modInverse(P)).mod(P)
        } else {
            (y2.subtract(y1)).multiply(x2.subtract(x1).modInverse(P)).mod(P)
        }
        val x3 = lam.multiply(lam).subtract(x1).subtract(x2).mod(P)
        val y3 = lam.multiply(x1.subtract(x3)).subtract(y1).mod(P)
        return x3 to y3
    }

    private fun mul(k: BigInteger, pt: Pair<BigInteger, BigInteger>): Pair<BigInteger, BigInteger>? {
        var result: Pair<BigInteger, BigInteger>? = null
        var addend: Pair<BigInteger, BigInteger>? = pt
        var n = k
        while (n.signum() > 0) {
            if (n.testBit(0)) result = add(result, addend)
            addend = add(addend, addend)
            n = n.shiftRight(1)
        }
        return result
    }

    private fun fixedHex(v: BigInteger, bytes: Int): String =
        fixedBytes(v, bytes).joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 0xFF) }

    private fun fixedBytes(v: BigInteger, size: Int): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(size)
        val src = if (raw.size > size) raw.copyOfRange(raw.size - size, raw.size) else raw
        System.arraycopy(src, 0, out, size - src.size, src.size)
        return out
    }

    private fun hexBytes(s: String): ByteArray {
        if (s.isEmpty() || s.length % 2 != 0) throw WxException("公钥十六进制长度不对")
        return ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
