package com.kingzcheung.xime.clipboard.sync.wetype

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** 微信输入法协议/网络错误。 */
internal class WxException(message: String) : Exception(message)

/** 纯 Kotlin 的 Snappy raw block 解压（只用得到解压：请求头里声明 Kb-CompressionType=1）。 */
internal object WxSnappy {
    fun decode(input: ByteArray, limit: Int): ByteArray {
        var pos = 0
        var len = 0L
        var shift = 0
        while (true) {
            if (pos >= input.size) throw WxException("snappy 数据截断")
            val b = input[pos++].toInt() and 0xFF
            len = len or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
            if (shift > 35) throw WxException("snappy 长度非法")
        }
        if (len < 0 || len > limit.toLong()) throw WxException("snappy 解压超过上限")
        val out = ByteArray(len.toInt())
        var op = 0
        while (pos < input.size) {
            val tag = input[pos++].toInt() and 0xFF
            when (tag and 3) {
                0 -> {
                    var l = tag ushr 2
                    if (l >= 60) {
                        val extra = l - 59
                        if (extra > 4 || pos + extra > input.size) throw WxException("snappy 字面量长度非法")
                        var v = 0L
                        for (i in 0 until extra) v = v or ((input[pos++].toInt() and 0xFF).toLong() shl (8 * i))
                        if (v >= Int.MAX_VALUE) throw WxException("snappy 字面量过长")
                        l = v.toInt() + 1
                    } else {
                        l += 1
                    }
                    if (l < 0 || op + l > out.size || pos + l > input.size) throw WxException("snappy 字面量越界")
                    System.arraycopy(input, pos, out, op, l)
                    pos += l
                    op += l
                }
                1 -> {
                    val l = ((tag ushr 2) and 7) + 4
                    if (pos >= input.size) throw WxException("snappy 拷贝截断")
                    val off = ((tag ushr 5) shl 8) or (input[pos++].toInt() and 0xFF)
                    op = copy(out, op, off, l)
                }
                2 -> {
                    val l = (tag ushr 2) + 1
                    if (pos + 2 > input.size) throw WxException("snappy 拷贝截断")
                    val off = (input[pos].toInt() and 0xFF) or ((input[pos + 1].toInt() and 0xFF) shl 8)
                    pos += 2
                    op = copy(out, op, off, l)
                }
                else -> {
                    val l = (tag ushr 2) + 1
                    if (pos + 4 > input.size) throw WxException("snappy 拷贝截断")
                    val off = (input[pos].toInt() and 0xFF) or ((input[pos + 1].toInt() and 0xFF) shl 8) or
                        ((input[pos + 2].toInt() and 0xFF) shl 16) or ((input[pos + 3].toInt() and 0xFF) shl 24)
                    pos += 4
                    op = copy(out, op, off, l)
                }
            }
        }
        if (op != out.size) throw WxException("snappy 解压长度不符")
        return out
    }

    private fun copy(out: ByteArray, op0: Int, off: Int, l: Int): Int {
        if (off <= 0 || off > op0 || l < 0 || op0 + l > out.size) throw WxException("snappy 拷贝非法")
        var op = op0
        repeat(l) {
            out[op] = out[op - off]
            op++
        }
        return op
    }
}

/**
 * 微信输入法控制通道：/timestamp /oauth_pubkey_v2 /gen_uin_v2 /api_v2 的签名、AES 加解密、响应解压。
 * 常量与算法对齐 mkdir700/wx-ime-sdk。
 */
internal object WxWire {
    const val HOST = "https://wetype.weixin.qq.com"
    const val VERSION = "3.5.4.57423"
    const val SIGN_SALT = "aI0wC6qT1nB3nN5r"
    const val MAX_CONTROL = 2 shl 20
    private const val BOOTSTRAP_KEY = "G7E1C8B0D7D7E4L3J2U9D6W0B2M8Q6O5"
    private val random = SecureRandom()

    fun bootstrapKey(): ByteArray = BOOTSTRAP_KEY.toByteArray(Charsets.US_ASCII)

    fun seal(key: ByteArray, plain: ByteArray): ByteArray = aes(true, key, plain)
    fun open(key: ByteArray, cipher: ByteArray): ByteArray = aes(false, key, cipher)

    /**
     * 生成一次控制请求的头与体（PKCS7 + AES-256-ECB 加密体、Kb-Sign = SHA256(各头按序拼接 + salt)）。
     */
    fun encode(
        path: String,
        command: Int,
        plain: ByteArray,
        key: ByteArray?,
        timestamp: Long,
        trace: String,
        task: Int,
        uin: Long,
        token: String,
    ): Pair<Map<String, String>, ByteArray> {
        val body = if (key != null) seal(key, plain) else plain
        val h = linkedMapOf(
            "Kb-OsType" to "1",
            "Kb-Version" to VERSION,
            "Kb-SystemVersion" to "34",
            "Kb-PackageType" to "2",
            "Kb-TimeStamp" to timestamp.toString(),
            "Kb-BodyMd5" to md5Upper(body),
            "Kb-TraceId" to trace,
            "Kb-TaskId" to task.toString(),
            "Kb-Scene" to "1",
            "Kb-CompressionType" to "1",
            "Content-Type" to "application/octet-stream",
            "Use_DebugNet" to "0",
        )
        var order = listOf("Kb-OsType", "Kb-Version", "Kb-Scene")
        when (path) {
            "/timestamp" -> Unit
            "/oauth_pubkey_v2" -> {
                h["Kb-Uin"] = uin.toString()
                h["Kb-DeviceCodeRestrictionV2"] = "1"
                order = order + listOf("Kb-TimeStamp", "Kb-BodyMd5", "Kb-TraceId", "Kb-TaskId")
            }
            "/gen_uin_v2" -> {
                h["Kb-GenUinToken"] = token
                h["Kb-DeviceCodeRestrictionV2"] = "1"
                order = order + listOf("Kb-TimeStamp", "Kb-BodyMd5", "Kb-GenUinToken", "Kb-TraceId", "Kb-TaskId")
            }
            "/api_v2" -> {
                if (key == null || key.size != 32) throw WxException("缺少控制会话密钥")
                h["Kb-Uin"] = uin.toString()
                h["Kb-CmdId"] = "4814"
                h["Kb-SubCmdId"] = command.toString()
                h["Kb-SharedKeySuffix"] = String(key, 28, 4, Charsets.US_ASCII)
                order = order + listOf(
                    "Kb-CmdId", "Kb-SubCmdId", "Kb-TimeStamp", "Kb-BodyMd5", "Kb-Uin", "Kb-TraceId", "Kb-TaskId"
                )
            }
            else -> throw WxException("未知接口 $path")
        }
        val pre = buildString {
            order.forEach { append(h[it].orEmpty()) }
            append(SIGN_SALT)
        }
        h["Kb-Sign"] = sha256Upper(pre.toByteArray(Charsets.US_ASCII))
        return h to body
    }

    fun decode(raw: ByteArray, key: ByteArray?, compression: String?, limit: Int = MAX_CONTROL): ByteArray {
        if (raw.size > limit) throw WxException("控制响应过大")
        var body = if (key != null) open(key, raw) else raw
        when (compression ?: "1") {
            "", "1" -> Unit
            "2" -> body = WxSnappy.decode(body, limit)
            else -> throw WxException("不支持的压缩方式 $compression")
        }
        return body
    }

    /** 只允许 https、无 userinfo、主机以 .myqcloud.com 结尾的 URL（对齐 SDK 的 COS 校验）。 */
    fun validateCos(url: String): Boolean {
        return try {
            val u = URI(url)
            !u.isOpaque && u.scheme == "https" && u.userInfo == null && !url.contains("#") &&
                (u.host?.lowercase(Locale.ROOT)?.endsWith(".myqcloud.com") == true) &&
                (u.port == -1 || u.port == 443)
        } catch (_: Exception) {
            false
        }
    }

    fun md5Upper(bytes: ByteArray): String = hexUpper(MessageDigest.getInstance("MD5").digest(bytes))

    fun md5Lower(bytes: ByteArray): String = hexLower(MessageDigest.getInstance("MD5").digest(bytes))

    fun sha256Upper(bytes: ByteArray): String = hexUpper(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256Lower(bytes: ByteArray): String = hexLower(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun hexUpper(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 0xFF) }

    fun hexLower(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 0xFF).lowercase(Locale.ROOT) }

    fun randomHex(n: Int): String {
        val b = ByteArray(n)
        random.nextBytes(b)
        return hexLower(b)
    }

    private fun aes(encrypt: Boolean, key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(data)
    }
}
