package com.kingzcheung.xime.clipboard.sync.wetype

import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * /api_v2 的最小实现（只做纯文本收发）。
 *
 * 协议（docs_xclip.md §4）：
 *  - BaseReq {2:uin, 3:subCmd, 4:dev_blob, 5:payload}
 *  - 请求体 AES-256-ECB + PKCS7（key = 32 字符 ASCII 会话密钥）
 *  - 15 个 Kb-* 头，Kb-Sign = SHA256_HEX_UPPER(OsType+Version+Scene+CmdId+SubCmdId+TimeStamp+BodyMd5+Uin+TraceId+TaskId+SALT)
 *  - 响应解密后：服务端会带 2~3 字节前缀，顶层 field 6 里嵌着业务数据
 *
 * 取组内最新文本沿用 python 参考客户端的启发式：在响应明文里找 tag 0x32（field 6）后紧跟的
 * 合法 UTF-8 文本，要求后继字节是合法 tag，避开设备名/版本号/纯数字。不用严格解 GroupInfo：
 * 当前服务端响应里有旧式 group 段（wire 3/4），严格解析会报 "bad wire 4"。
 */
object WetapApi {
    const val CMD_WETAP = 4814
    const val SUB_GROUP_INFO = 34
    const val SUB_SEND_CLIPBOARD = 36
    const val GROUP_ID = 1118106L

    private const val VERSION = "4.0.2.60401"
    private const val OS_TYPE = "1"
    private const val SCENE = "1"
    private const val SYSTEM_VERSION = "33"
    private const val PACKAGE_TYPE = "2"
    private const val UA = "WeType/4.0.2 (Android 13)"
    private const val SALT = "aI0wC6qT1nB3nN5r"
    private val random = SecureRandom()

    /** 发文本；成功返回服务端分配的新版本号。 */
    fun sendText(
        uin: Long,
        key: String,
        suffix: String,
        devBlob: ByteArray,
        groupId: Long,
        text: String,
        timeoutMs: Int = 8_000,
    ): Long {
        val trace = traceId()
        val clip = protoVarint(2, 1) + protoLen(6, text.toByteArray(Charsets.UTF_8)) + protoLen(9, trace.toByteArray(Charsets.UTF_8))
        val payload = protoVarint(1, uin) + protoVarint(2, 1) + protoLen(3, clip) + protoVarint(4, groupId)
        val plain = call(uin, key, suffix, devBlob, SUB_SEND_CLIPBOARD, payload, timeoutMs)
        val f6 = unwrapField6(plain) ?: throw WetapException("发送响应缺 field 6（len=${plain.size}）")
        val fields = lenientFields(f6)
        val err = (fields[1] as? Long)?.toInt() ?: 0
        val version = (fields[2] as? Long) ?: 0L
        if (err != 0) throw WetapException("SendClipboardMsg err=$err")
        return version
    }

    /** 拉组内最新剪贴板文本；没有可读的纯文本时返回 null。 */
    fun fetchText(
        uin: Long,
        key: String,
        suffix: String,
        devBlob: ByteArray,
        timeoutMs: Int = 8_000,
    ): String? {
        val payload = protoVarint(1, uin) + protoVarint(2, 1) + protoVarint(3, 0)
        val plain = call(uin, key, suffix, devBlob, SUB_GROUP_INFO, payload, timeoutMs)
        return extractClipboardText(plain)
    }

    // ---------- 一次 /api_v2 调用 ----------

    private fun call(
        uin: Long,
        key: String,
        suffix: String,
        devBlob: ByteArray,
        subCmd: Int,
        payload: ByteArray,
        timeoutMs: Int,
    ): ByteArray {
        val base = protoVarint(2, uin) + protoVarint(3, subCmd.toLong()) +
            protoLen(4, devBlob) + protoLen(5, payload)
        val cipherText = aes(true, key.toByteArray(Charsets.US_ASCII), base)
        val bodyMd5 = hexUpper(MessageDigest.getInstance("MD5").digest(cipherText))
        val ts = System.currentTimeMillis().toString()
        val trace = traceId()
        val task = (100 + random.nextInt(900)).toString()
        val preimage = OS_TYPE + VERSION + SCENE + CMD_WETAP + subCmd + ts + bodyMd5 + uin + trace + task + SALT
        val sign = hexUpper(MessageDigest.getInstance("SHA-256").digest(preimage.toByteArray(Charsets.US_ASCII)))
        val headers = linkedMapOf(
            "Kb-Uin" to uin.toString(),
            "Kb-CmdId" to CMD_WETAP.toString(),
            "Kb-SubCmdId" to subCmd.toString(),
            "Kb-OsType" to OS_TYPE,
            "Kb-Version" to VERSION,
            "Kb-SystemVersion" to SYSTEM_VERSION,
            "Kb-PackageType" to PACKAGE_TYPE,
            "Kb-SharedKeySuffix" to suffix,
            "Kb-TimeStamp" to ts,
            "Kb-TraceId" to trace,
            "Kb-TaskId" to task,
            "Kb-Scene" to SCENE,
            "Kb-CompressionType" to "1",
            "Kb-BodyMd5" to bodyMd5,
            "Kb-Sign" to sign,
        )
        val conn = URL("https://${WetapHandshake.HOST}/api_v2").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val (code, resp) = try {
            conn.outputStream.use { it.write(cipherText) }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            status to (stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            conn.disconnect()
        }
        if (code >= 400) {
            val body = String(resp, Charsets.ISO_8859_1)
            if (body.contains("decrypt error")) throw WetapException("会话密钥已轮换（decrypt error）")
            throw WetapException("HTTP $code: ${body.trim().take(80)}")
        }
        if (resp.isEmpty() || resp.size % 16 != 0) throw WetapException("响应长度异常（${resp.size}）")
        return aes(false, key.toByteArray(Charsets.US_ASCII), resp)
    }

    /**
     * 用 PC 微信输入法「关联设备」生成的 6 位匹配码，把当前 uin 绑进设备组。
     * 官方序列（docs §43）：31（提交码，响应 f6 带 bind_id）→ 34 f7 → 42 查询 → 34 f32 → 38 确认 → 44 → 34 f1,f5=101。
     */
    fun bindByCode(
        uin: Long,
        key: String,
        suffix: String,
        devBlob: ByteArray,
        code: String,
        groupId: Long,
        deviceName: String,
        platform: Int = 1,
        timeoutMs: Int = 8_000,
    ) {
        val devInfo = protoLen(1, deviceName.toByteArray(Charsets.UTF_8)) + protoVarint(2, platform.toLong())
        val payload31 = protoVarint(1, uin) + protoVarint(2, platform.toLong()) +
            protoLen(3, code.toByteArray(Charsets.UTF_8)) + protoLen(5, devInfo)
        val f31 = payloadFields(call(uin, key, suffix, devBlob, 31, payload31, timeoutMs))
        val err = (f31[1] as? Long)?.toInt() ?: 0
        if (err != 0) throw WetapException("匹配码绑定失败 err=$err")
        val bindIdBytes = f31[2] as? ByteArray ?: throw WetapException("绑定响应缺 bind_id")
        if (bindIdBytes.isEmpty()) throw WetapException("bind_id 为空")

        fun p34(filter: Int): ByteArray =
            protoVarint(1, uin) + protoVarint(2, platform.toLong()) + protoVarint(3, filter.toLong())
        call(uin, key, suffix, devBlob, 34, p34(7), timeoutMs)
        call(uin, key, suffix, devBlob, 42,
            protoVarint(1, uin) + protoVarint(2, 0) + protoVarint(3, groupId), timeoutMs)
        call(uin, key, suffix, devBlob, 34, p34(32), timeoutMs)
        val f38 = payloadFields(call(uin, key, suffix, devBlob, 38,
            protoVarint(1, uin) + protoVarint(2, platform.toLong()) + protoLen(3, bindIdBytes), timeoutMs))
        val err38 = (f38[1] as? Long)?.toInt() ?: 0
        if (err38 != 0) throw WetapException("确认绑定 err=$err38")
        call(uin, key, suffix, devBlob, 44, protoVarint(1, uin) + protoVarint(2, groupId), timeoutMs)
        call(uin, key, suffix, devBlob, 34,
            protoVarint(1, uin) + protoVarint(2, platform.toLong()) + protoVarint(3, 1) + protoVarint(5, 101), timeoutMs)
    }

    /** 响应明文 → 顶层 field 6 的字段（31/38 这类应答的 err/bind_id 都在里面）。 */
    private fun payloadFields(plain: ByteArray): Map<Int, Any> {
        val f6 = unwrapField6(plain)
        return if (f6 != null) lenientFields(f6) else lenientFields(plain)
    }

    // ---------- 从响应明文里挑剪贴板文本 ----------

    private fun extractClipboardText(plain: ByteArray): String? {
        var i = 0
        while (i < plain.size) {
            val pos = indexOfByte(plain, 0x32.toByte(), i)
            if (pos < 0) break
            var j = pos + 1
            val len: Int
            try {
                val r = readVarint(plain, j)
                len = r.first.toInt()
                j = r.second
            } catch (e: Exception) {
                i = pos + 1
                continue
            }
            if (len >= 3 && j + len <= plain.size) {
                val body = plain.copyOfRange(j, j + len)
                val txt = strictUtf8(body)
                if (txt != null && txt.none { it.code < 32 && it != '\n' && it != '\r' && it != '\t' }) {
                    val nxt = if (j + len < plain.size) plain[j + len].toInt() and 0xFF else 0
                    if (nxt == 0 || (nxt and 7) == 0 || (nxt and 7) == 2) {
                        val allDigits = txt.all { it in '0'..'9' }
                        if (txt != "3.0.3.11" && !txt.contains("HiBreak") &&
                            txt != "Xiaomi Pad 5" && !allDigits
                        ) {
                            return txt
                        }
                    }
                }
            }
            i = pos + 1
        }
        return null
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        null
    }

    /** 响应明文有 2~3 字节前缀：逐个偏移尝试找顶层 field 6（wire=2）。 */
    private fun unwrapField6(plain: ByteArray): ByteArray? {
        for (off in 0..6) {
            if (off >= plain.size) break
            val fields = lenientFields(plain, off)
            (fields[6] as? ByteArray)?.let { return it }
        }
        return null
    }

    /** 宽松解析：遇到不认识的 wire（如服务端旧式 group 的 3/4）就停，已读字段保留。 */
    private fun lenientFields(bytes: ByteArray, start: Int = 0): Map<Int, Any> {
        val out = HashMap<Int, Any>()
        var i = start
        while (i < bytes.size) {
            try {
                val (tag, n1) = readVarint(bytes, i)
                i = n1
                val field = (tag shr 3).toInt()
                when ((tag and 7L).toInt()) {
                    0 -> { val r = readVarint(bytes, i); i = r.second; out[field] = r.first }
                    2 -> {
                        val r = readVarint(bytes, i); i = r.second
                        if (r.first < 0 || i + r.first > bytes.size) break
                        out[field] = bytes.copyOfRange(i, i + r.first.toInt())
                        i += r.first.toInt()
                    }
                    1 -> i += 8
                    5 -> i += 4
                    else -> break
                }
            } catch (e: Exception) {
                break
            }
        }
        return out
    }

    // ---------- 小工具 ----------

    private fun indexOfByte(bytes: ByteArray, value: Byte, from: Int): Int {
        var i = from
        while (i < bytes.size) {
            if (bytes[i] == value) return i
            i++
        }
        return -1
    }

    private fun aes(encrypt: Boolean, key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        cipher.init(mode, SecretKeySpec(key, "AES"))
        return cipher.doFinal(data)
    }

    private fun traceId(): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz"
        return buildString { repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }

    private fun hexUpper(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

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
        out.write((v and 0x7F).toInt())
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
        throw IllegalArgumentException("varint")
    }
}
