package com.kingzcheung.xime.clipboard.sync.wetype

import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** 握手失败（HTTP 非 200、err 非 0、响应缺字段等）。 */
class WetapException(message: String) : Exception(message)

/**
 * 微信输入法跨设备剪贴板：会话密钥自举握手（secp128r1 ECDH + /oauth_pubkey_v2）。
 *
 * 协议来自 wetype/docs_xclip.md §9（实测 2026-12-17）。握手用常量 AES key 加密，
 * 签名与 /api_v2 不同（不含 CmdId/SubCmdId/Uin），请求头也不同（多 Kb-DeviceCodeRestrictionV2）。
 *
 * 握手成功得到一把 32 字节 ASCII 的会话密钥，供 /api_v2 的 AES-256-ECB 与 Kb-Sign 使用；
 * 官方 App 不需要参与，也不需要 root。
 */
object WetapHandshake {
    const val HOST = "wetype.weixin.qq.com"
    private const val VERSION = "4.0.2.60405"
    private const val SALT = "aI0wC6qT1nB3nN5r"
    private const val TASK = "2147483646"
    private const val UA = "WeType/4.0.2 (Android 13)"
    private const val HANDSHAKE_KEY = "G7E1C8B0D7D7E4L3J2U9D6W0B2M8Q6O5"

    /** 上一次握手响应里的服务端公钥（66 字符）；默认值来自文档的实测脚本。 */
    const val DEFAULT_OLD_SERVER_PUB = "04C8BBCD96D292C335895085008B82D8C3C6D2C2D42D1098825C4E4ECD7566F87D"

    /** 设备码：握手 f4（64 字符，官方生成的合法值）。 */
    const val DEFAULT_DEVICE_CODE = "ANDXiaomi;Xiaomi;nabcggxeppsifil5BDE431C81731D15C1FA0E8014A73DD0"

    /** 设备串：握手 f8。 */
    private const val DEVICE_STR = "Xiaomi;Xiaomi;nabu;21051182C;sdk 33;PAD"

    // secp128r1
    private val P = BigInteger("FFFFFFFDFFFFFFFFFFFFFFFFFFFFFFFF", 16)
    private val A = P.subtract(BigInteger.valueOf(3))
    private val N = BigInteger("FFFFFFFE0000000075A30D1B9038A115", 16)
    private val GX = BigInteger("161FF7528B899B2D0C28607CA52C5B86", 16)
    private val GY = BigInteger("CF5AC8395BAFEB13C02DA292DDED7A83", 16)

    data class Session(val key: String, val serverPub: String, val expiresAt: Long)

    /**
     * 做一次握手，返回新的会话密钥。
     * @param uin 已经绑定到组的那台设备的 uin
     * @param oldServerPub 上一次握手响应的服务端公钥串；默认用文档里的常量
     */
    fun handshake(
        uin: Long,
        oldServerPub: String = DEFAULT_OLD_SERVER_PUB,
        timeoutMs: Int = 15_000,
        deviceCode: String = DEFAULT_DEVICE_CODE,
    ): Session {
        val random = SecureRandom()
        val d = BigInteger(1, randomBytes(random, 16))
            .mod(N.subtract(BigInteger.ONE)).add(BigInteger.ONE)
        val q = mul(d, GX to GY) ?: throw WetapException("握手密钥对生成失败")
        val pub = "04" + fixedHex(q.first, 16) + fixedHex(q.second, 16)

        // ECDHPubKeyReq_V2：f1 公钥。f2 旧服务端公钥。f3 0。f4 设备码。f5 uin。f7 "". f8 设备串。f9 ""。
        val body = protoLen(1, pub.toByteArray(Charsets.US_ASCII)) +
            protoLen(2, oldServerPub.toByteArray(Charsets.US_ASCII)) +
            protoVarint(3, 0) +
            protoLen(4, deviceCode.toByteArray(Charsets.US_ASCII)) +
            protoVarint(5, uin) +
            protoLen(7, ByteArray(0)) +
            protoLen(8, DEVICE_STR.toByteArray(Charsets.US_ASCII)) +
            protoLen(9, ByteArray(0))
        val ct = aes(true, HANDSHAKE_KEY.toByteArray(Charsets.US_ASCII), body)
        val ts = System.currentTimeMillis().toString()
        val trace = traceId(random)
        val md5 = hexUpper(MessageDigest.getInstance("MD5").digest(ct))
        val signPre = "1" + VERSION + "1" + ts + md5 + trace + TASK + SALT
        val sign = hexUpper(MessageDigest.getInstance("SHA-256").digest(signPre.toByteArray(Charsets.US_ASCII)))
        val headers = linkedMapOf(
            "Kb-Uin" to uin.toString(),
            "Kb-DeviceCodeRestrictionV2" to "1",
            "Kb-OsType" to "1",
            "Kb-Version" to VERSION,
            "Kb-SystemVersion" to "33",
            "Kb-PackageType" to "2",
            "Kb-TimeStamp" to ts,
            "Kb-BodyMd5" to md5,
            "Kb-TraceId" to trace,
            "Kb-TaskId" to TASK,
            "Kb-Scene" to "1",
            "Kb-Sign" to sign,
            "Kb-CompressionType" to "1",
        )
        val (code, resp) = post("/oauth_pubkey_v2", headers, ct, timeoutMs)
        if (code != 200) throw WetapException("握手 HTTP $code")
        val pt = aes(false, HANDSHAKE_KEY.toByteArray(Charsets.US_ASCII), resp)
        val f = fields(pt)
        val err = (f[1] as? Long)?.toInt() ?: -1
        if (err != 0) throw WetapException("握手 err=$err")
        val srvPubBytes = f[2] as? ByteArray ?: throw WetapException("握手响应缺服务端公钥")
        val srvPub = String(srvPubBytes, Charsets.US_ASCII)
        val exp = (f[3] as? Long) ?: 0L
        val server = parsePub(srvPub)
        val shared = mul(d, server) ?: throw WetapException("握手共享密钥计算失败")
        val key = fixedHex(shared.first, 16)
        return Session(key, srvPub, exp)
    }

    // ---------- 冷启动（无 uin 生成新身份） ----------

    /** 冷启动第 1 步（fresh 握手）的结果：临时会话密钥 + 服务端下发的 GenUinToken（响应 f4）。 */
    data class FreshOAuth(val sessionKey: String, val serverPub: String, val genUinToken: String, val expiresAt: Long)

    fun freshOAuth(
        deviceCode: String = DEFAULT_DEVICE_CODE,
        timeoutMs: Int = 15_000,
    ): FreshOAuth {
        val random = SecureRandom()
        val d = BigInteger(1, randomBytes(random, 16))
            .mod(N.subtract(BigInteger.ONE)).add(BigInteger.ONE)
        val q = mul(d, GX to GY) ?: throw WetapException("冷启动密钥对生成失败")
        val pub = "04" + fixedHex(q.first, 16) + fixedHex(q.second, 16)

        // fresh 版：f2 空、f3=1、f4 设备码、f6/f7/f9 空，没有 f5（uin）
        val body = protoLen(1, pub.toByteArray(Charsets.US_ASCII)) +
            protoLen(2, ByteArray(0)) +
            protoVarint(3, 1) +
            protoLen(4, deviceCode.toByteArray(Charsets.US_ASCII)) +
            protoLen(6, ByteArray(0)) +
            protoLen(7, ByteArray(0)) +
            protoLen(8, DEVICE_STR.toByteArray(Charsets.US_ASCII)) +
            protoLen(9, ByteArray(0))
        val ct = aes(true, HANDSHAKE_KEY.toByteArray(Charsets.US_ASCII), body)
        val ts = System.currentTimeMillis().toString()
        val trace = traceId(random)
        val md5 = hexUpper(MessageDigest.getInstance("MD5").digest(ct))
        val signPre = "1" + VERSION + "1" + ts + md5 + trace + TASK + SALT
        val sign = hexUpper(MessageDigest.getInstance("SHA-256").digest(signPre.toByteArray(Charsets.US_ASCII)))
        val headers = linkedMapOf(
            "Kb-Uin" to "0",
            "Kb-DeviceCodeRestrictionV2" to "1",
            "Kb-OsType" to "1",
            "Kb-Version" to VERSION,
            "Kb-SystemVersion" to "33",
            "Kb-PackageType" to "2",
            "Kb-TimeStamp" to ts,
            "Kb-BodyMd5" to md5,
            "Kb-TraceId" to trace,
            "Kb-TaskId" to TASK,
            "Kb-Scene" to "1",
            "Kb-Sign" to sign,
            "Kb-CompressionType" to "1",
        )
        val (code, resp) = post("/oauth_pubkey_v2", headers, ct, timeoutMs)
        if (code != 200) throw WetapException("冷启动握手 HTTP $code")
        val pt = aes(false, HANDSHAKE_KEY.toByteArray(Charsets.US_ASCII), resp)
        val f = fields(pt)
        val err = (f[1] as? Long)?.toInt() ?: -1
        if (err != 0) throw WetapException("冷启动握手 err=$err")
        val srvPubBytes = f[2] as? ByteArray ?: throw WetapException("冷启动响应缺服务端公钥")
        val srvPub = String(srvPubBytes, Charsets.US_ASCII)
        val tokenBytes = f[4] as? ByteArray ?: throw WetapException("冷启动响应缺 GenUinToken")
        val token = String(tokenBytes, Charsets.US_ASCII)
        val exp = (f[3] as? Long) ?: 0L
        val server = parsePub(srvPub)
        val shared = mul(d, server) ?: throw WetapException("冷启动共享密钥计算失败")
        return FreshOAuth(fixedHex(shared.first, 16), srvPub, token, exp)
    }

    /** 冷启动第 2 步：用 fresh 会话密钥 + GenUinToken 换新 uin（/gen_uin_v2）。 */
    fun genUin(
        sessionKey: String,
        deviceCode: String,
        serverPub: String,
        genUinToken: String,
        timeoutMs: Int = 15_000,
    ): Long {
        val random = SecureRandom()
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val nonce = buildString { repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) } }
        val f4 = nonce + "_" + System.currentTimeMillis()
        val body = protoLen(1, deviceCode.toByteArray(Charsets.US_ASCII)) +
            protoLen(2, serverPub.toByteArray(Charsets.US_ASCII)) +
            protoLen(4, f4.toByteArray(Charsets.US_ASCII)) +
            protoLen(5, ByteArray(0))
        val keyBytes = sessionKey.toByteArray(Charsets.US_ASCII)
        val ct = aes(true, keyBytes, body)
        val ts = System.currentTimeMillis().toString()
        val trace = traceId(random)
        val md5 = hexUpper(MessageDigest.getInstance("MD5").digest(ct))
        val genTask = "2147483645"
        val signPre = "1" + VERSION + "1" + ts + md5 + genUinToken + trace + genTask + SALT
        val sign = hexUpper(MessageDigest.getInstance("SHA-256").digest(signPre.toByteArray(Charsets.US_ASCII)))
        val headers = linkedMapOf(
            "Kb-GenUinToken" to genUinToken,
            "Kb-DeviceCodeRestrictionV2" to "1",
            "Kb-OsType" to "1",
            "Kb-Version" to VERSION,
            "Kb-SystemVersion" to "33",
            "Kb-PackageType" to "2",
            "Kb-TimeStamp" to ts,
            "Kb-BodyMd5" to md5,
            "Kb-TraceId" to trace,
            "Kb-TaskId" to genTask,
            "Kb-Scene" to "1",
            "Kb-Sign" to sign,
            "Kb-CompressionType" to "1",
        )
        val (code, resp) = post("/gen_uin_v2", headers, ct, timeoutMs)
        if (code != 200) throw WetapException("gen_uin HTTP $code")
        val pt = aes(false, keyBytes, resp)
        val f = fields(pt)
        val err = (f[1] as? Long)?.toInt() ?: -1
        if (err != 0) throw WetapException("gen_uin err=$err")
        val uin = (f[2] as? Long) ?: 0L
        if (uin <= 0L) throw WetapException("gen_uin 响应缺 uin")
        return uin
    }

    data class ColdResult(val uin: Long, val key: String, val serverPub: String, val genUinToken: String)

    /** 冷启动全流程：fresh oauth → gen_uin → 新 uin → 二次握手（带新 uin）。 */
    fun coldStart(
        deviceCode: String = DEFAULT_DEVICE_CODE,
        timeoutMs: Int = 15_000,
    ): ColdResult {
        val fresh = freshOAuth(deviceCode, timeoutMs = timeoutMs)
        val uin = genUin(fresh.sessionKey, deviceCode, fresh.serverPub, fresh.genUinToken, timeoutMs)
        val session = handshake(uin, oldServerPub = fresh.serverPub, timeoutMs = timeoutMs, deviceCode = deviceCode)
        return ColdResult(uin, session.key, session.serverPub, fresh.genUinToken)
    }

    // ---------- secp128r1 ----------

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

    private fun parsePub(s: String): Pair<BigInteger, BigInteger> {
        val raw = hexToBytes(s.trim())
        if (raw.size != 33 || raw[0].toInt() != 4) throw WetapException("服务端公钥格式不对（${raw.size} 字节）")
        val x = BigInteger(1, raw.copyOfRange(1, 17))
        val y = BigInteger(1, raw.copyOfRange(17, 33))
        return x to y
    }

    // ---------- HTTP ----------

    private fun post(path: String, headers: Map<String, String>, body: ByteArray, timeoutMs: Int): Pair<Int, ByteArray> {
        val conn = URL("https://$HOST$path").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val resp = stream?.use { it.readBytes() } ?: ByteArray(0)
            return code to resp
        } finally {
            conn.disconnect()
        }
    }

    // ---------- AES / hex / proto ----------

    private fun aes(encrypt: Boolean, key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        cipher.init(mode, SecretKeySpec(key, "AES"))
        return cipher.doFinal(data)
    }

    private fun randomBytes(random: SecureRandom, n: Int): ByteArray {
        val b = ByteArray(n); random.nextBytes(b); return b
    }

    private fun traceId(random: SecureRandom): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz"
        return buildString { repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }

    private fun hexUpper(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 0xFF) }

    private fun hexToBytes(s: String): ByteArray {
        require(s.length % 2 == 0) { "hex length" }
        return ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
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

    private fun protoVarint(field: Int, value: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        writeVarint(out, (field.toLong() shl 3) or 0)
        writeVarint(out, value)
        return out.toByteArray()
    }

    private fun protoLen(field: Int, value: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        writeVarint(out, (field.toLong() shl 3) or 2)
        writeVarint(out, value.size.toLong())
        out.write(value)
        return out.toByteArray()
    }

    private fun writeVarint(out: java.io.ByteArrayOutputStream, v0: Long) {
        var v = v0
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt() and 0x7F)
    }

    private fun fields(bytes: ByteArray): Map<Int, Any> {
        val out = HashMap<Int, Any>()
        var i = 0
        while (i < bytes.size) {
            val (tag, n1) = readVarint(bytes, i)
            i = n1
            val field = (tag shr 3).toInt()
            val wire = (tag and 7L).toInt()
            when (wire) {
                0 -> { val (v, n2) = readVarint(bytes, i); i = n2; out[field] = v }
                2 -> {
                    val (len, n2) = readVarint(bytes, i); i = n2
                    val end = minOf(bytes.size, i + len.toInt())
                    out[field] = bytes.copyOfRange(i, end); i = end
                }
                1 -> { i += 8 }
                5 -> { i += 4 }
                else -> break
            }
        }
        return out
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var i = start
        var shift = 0
        var result = 0L
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            i++
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result to i
            shift += 7
            if (shift > 63) break
        }
        throw WetapException("varint 解析失败")
    }
}
