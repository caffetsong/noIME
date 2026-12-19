package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.Context
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 按 mkdir700/wx-ime-sdk 的协议（Go 版实现）移植的微信输入法客户端：
 *  - 长期 secp128r1 设备身份 + 自注册 uin（/oauth_pubkey_v2 → /gen_uin_v2）
 *  - 6 位匹配码入组（cmd31 → 轮询 cmd38 → 组信息 cmd34）
 *  - 文本剪贴板收发（1MiB 以内；≤256KiB 内联，超过走 COS，cmd36 / cmd60）
 *  - 图片剪贴板收发（≤16 MiB，AES-128-CTR 加密后走 COS，type=6；参考 SDK 的 ImageReference）
 *  - 只收文本；图片/其它类型只推进游标不写入剪贴板
 * 真机使用前会经由 /timestamp 对齐时钟；请求头、签名、AES-256-ECB、Kb-CompressionType=2 的 Snappy 解压都与 SDK 一致。
 */
internal class WxClient(private val context: Context) {
    data class PollResult(
        val text: String?,
        val kind: String,
        val sourceName: String,
        val version: Long,
        val image: ByteArray? = null,
        val imageMime: String? = null,
    )

    private var identity: WetypeCredentials.Identity? = null
    private var key: ByteArray? = null
    private var timeOffset: Long = 0L
    private var task: Int = 1

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** 丢掉内存里的会话密钥；下次操作会重新握手（自愈密钥轮换/服务端断连）。 */
    fun invalidateSession() {
        key = null
    }

    /** 新身份注册：再初始化一次会话，若还没有 uin 就向服务端申请一个。返回 uin。 */
    fun register(): Long {
        key = null
        ensureSession()
        val uin = me().uin
        if (uin == 0L) throw WxException("注册后没有拿到 uin")
        return uin
    }

    private fun me(): WetypeCredentials.Identity =
        identity ?: reloadIdentity()

    private fun reloadIdentity(): WetypeCredentials.Identity {
        val cur = WetypeCredentials.identity(context) ?: throw WxException("还没有身份：先点「生成新身份」")
        val prev = identity
        if (prev == null || prev.uuid != cur.uuid) {
            key = null
            timeOffset = 0L
        }
        identity = cur
        return cur
    }

    private fun save(updated: WetypeCredentials.Identity) {
        identity = updated
        WetypeCredentials.saveIdentity(context, updated)
    }

    private fun deviceInfo(name: String) = "UniClipboard;research;standalone;$name;sdk 34;PHONE"

    private fun now(): Long = System.currentTimeMillis() + timeOffset

    private fun ensureSession() {
        reloadIdentity()
        if (key == null) initialize()
    }

    /** /timestamp 对齐时钟 → /oauth_pubkey_v2 握手拿会话密钥（无 uin 时顺带 /gen_uin_v2 注册）。 */
    private fun initialize() {
        val started = System.currentTimeMillis()
        val tsBody = requestRaw("/timestamp", 0, ByteArray(0), null, 0, 0L, "")
        val stamp = WxMsg.timestampMs(tsBody)
        timeOffset = stamp - (started + System.currentTimeMillis()) / 2

        val id = me()
        val needUin = id.uin == 0L
        val request = WxMsg.ecdhRequest(
            publicKey = WxIdentity.publicKey(id.privateHex),
            previousServerKey = id.serverKey,
            needUin = needUin,
            deviceCode = id.deviceCode,
            uin = id.uin,
            uinToken = if (needUin) "" else null,
            deviceToken = "",
            deviceInfo = deviceInfo(id.deviceName),
            deviceName = id.deviceName,
        )
        val oauth = WxMsg.ecdhResponse(
            requestRaw("/oauth_pubkey_v2", 0, request, WxWire.bootstrapKey(), 2147483646, id.uin, "")
        )
        if (oauth.status != 0) throw WxException("握手被拒 status=${oauth.status}")
        val derived = WxIdentity.agree(id.privateHex, oauth.publicKey).toByteArray(Charsets.US_ASCII)

        if (needUin) {
            if (oauth.genUinToken.isEmpty()) throw WxException("握手响应缺 GenUinToken")
            val body = WxMsg.uinRequest(id.deviceCode, oauth.publicKey, id.uuid, "")
            val reg = WxMsg.uinResponse(
                requestRaw("/gen_uin_v2", 0, body, derived, 2147483645, 0L, oauth.genUinToken)
            )
            if (reg.status != 0) throw WxException("注册被拒 status=${reg.status}")
            if (reg.uin == 0L) throw WxException("注册响应缺 uin")
            save(id.copy(uin = reg.uin, serverKey = oauth.publicKey))
        } else if (id.serverKey != oauth.publicKey) {
            save(id.copy(serverKey = oauth.publicKey))
        }
        key = derived
    }

    /**
     * 用 6 位匹配码加入 PC 微信输入法的设备组：cmd31 提交码 → 每 2 秒 cmd38 查绑定状态 →
     * 状态 1 后拉 cmd34 组信息并核对刚配对的设备。返回 group_id。
     */
    suspend fun join(code: String): Long {
        val trimmed = code.trim()
        if (!trimmed.matches(Regex("\\d{6}"))) throw WxException("匹配码是 6 位数字")
        ensureSession()
        val id = me()
        if (id.uin == 0L) throw WxException("还没有注册身份")

        val bind = WxMsg.bindResponse(api(31, WxMsg.bindRequest(id.uin, 1, trimmed, id.deviceName)))
        checkStatus(31, bind.status)
        if (bind.bindId.isEmpty()) throw WxException("绑定响应缺 bind_id")
        val expected = bind.device ?: throw WxException("绑定响应缺对端设备")

        val deadline = System.currentTimeMillis() + 90_000L
        while (true) {
            val poll = WxMsg.fetchBindResponse(api(38, WxMsg.fetchBindRequest(id.uin, 1, bind.bindId)))
            checkStatus(38, poll.status)
            when (poll.state) {
                0 -> {
                    if (System.currentTimeMillis() > deadline) throw WxException("匹配码已过期或对方未确认")
                    delay(2_000L)
                }
                1 -> {
                    val g = group(1) ?: throw WxException("尚未入组")
                    if (g.devices.none { it.uin == id.uin }) throw WxException("设备组里没有本机")
                    val peer = g.devices.firstOrNull {
                        it.uin != id.uin && it.device.name == expected.name && it.device.platform == expected.platform
                    } ?: throw WxException("设备组里找不到刚配对的设备")
                    save(me().copy(groupId = g.id))
                    return g.id
                }
                2 -> throw WxException("配对已取消")
                else -> throw WxException("未知绑定状态 ${poll.state}")
            }
        }
    }

    /** 已配对设备（SDK 的 devices 命令：读设备组 filter=1）。 */
    fun pairedDevices(): List<WxBoundDevice> {
        ensureSession()
        return group(1)?.devices ?: emptyList()
    }

    private fun checkStatus(command: Int, status: Int?) {
        if (status == null) throw WxException("响应缺业务状态（cmd $command）")
        if (status != 0) throw WxException("业务失败 status=$status（cmd $command）")
    }

    private fun api(command: Int, request: ByteArray): ByteArray {
        val k = key ?: throw WxException("会话未初始化")
        val id = me()
        val envelope = WxMsg.envelope(id.uin, command, deviceInfo(id.deviceName), now(), request)
        if (task == Int.MAX_VALUE) task = 1
        val t = task++
        val raw = requestRaw("/api_v2", command, envelope, k, t, id.uin, "")
        val base = WxMsg.baseResponse(raw)
        return base.body ?: throw WxException("业务响应缺 body")
    }

    private fun requestRaw(
        path: String,
        command: Int,
        plain: ByteArray,
        key: ByteArray?,
        task: Int,
        uin: Long,
        token: String,
    ): ByteArray {
        val (headers, body) = WxWire.encode(path, command, plain, key, now(), WxWire.randomHex(8), task, uin, token)
        val builder = Request.Builder().url(WxWire.HOST + path)
            .post(body.toRequestBody("application/octet-stream".toMediaType()))
        headers.forEach { (k, v) -> builder.header(k, v) }
        val resp = try {
            http.newCall(builder.build()).execute()
        } catch (e: IOException) {
            throw WxException("网络错误：${e.message ?: e.javaClass.simpleName}")
        }
        val decoded = resp.use {
            val raw = it.body?.bytes() ?: ByteArray(0)
            if (it.code !in 200..299) {
                val err = String(raw, Charsets.ISO_8859_1).take(120)
                throw WxException("HTTP ${it.code}" + if (err.isNotBlank()) "：$err" else "")
            }
            if (raw.size > WxWire.MAX_CONTROL) throw WxException("控制响应过大")
            WxWire.decode(raw, key, it.header("Kb-CompressionType"))
        }
        return decoded
    }

    private fun group(filter: Int): WxGroup? {
        ensureSession()
        val id = me()
        val req = WxMsg.groupRequest(id.uin, 1, filter, if (filter and 2 != 0) 0L else null)
        val resp = WxMsg.groupResponse(api(34, req))
        if (resp.status == 10020 && resp.group == null) return null
        checkStatus(34, resp.status)
        val g = resp.group ?: throw WxException("设备组响应缺 group")
        if (g.id == 0L) throw WxException("设备组缺 group_id")
        return g
    }

    private fun pairedGroup(): Long {
        val g = group(1) ?: throw WxException("还没有配对：先在 PC 生成匹配码，再到手机输入")
        val own = me().uin
        if (g.devices.none { it.uin == own } || g.devices.size < 2) throw WxException("还没有已配对的设备")
        return g.id
    }

    /** 发送一段文本：≤256KiB 内联，超过走 COS（wx-ime-sdk 的 cmd60 文本通道）。返回服务端版本号。 */
    fun sendText(text: String): Long {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_TEXT) throw WxException("文本长度需在 1B~1MiB 之间")
        ensureSession()
        val group = pairedGroup()
        return if (bytes.size <= INLINE_TEXT) {
            publish(group, 1, bytes)
        } else {
            publish(group, 2, upload(group, bytes).toByteArray(Charsets.UTF_8))
        }
    }

    /** 发送一张图片（≤16 MiB）：AES-128-CTR 加密后走 COS，再发 type=6 的图片引用。返回服务端版本号。 */
    fun sendImage(bytes: ByteArray): Long {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE) throw WxException("图片需在 1B~16MiB 之间")
        ensureSession()
        val group = pairedGroup()
        val key = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val encrypted = aesCtr(key, bytes)
        val url = upload(group, encrypted)
        val ref = JSONObject()
            .put("version", 1)
            .put("path", url)
            .put("md5", WxWire.md5Lower(bytes))
            .put("key", Base64.getEncoder().encodeToString(key))
            .toString()
        return publish(group, 6, ref.toByteArray(Charsets.UTF_8))
    }

    private fun upload(groupId: Long, data: ByteArray): String {
        val cos = WxMsg.cosResponse(api(60, WxMsg.cosRequest(now())))
        val limitKib = cos.sizeLimitKib
        if (limitKib == 0L || data.size.toLong() > limitKib * 1024L) throw WxException("超出 COS 上传上限")
        if (!WxWire.validateCos(cos.uploadUrl) || !WxWire.validateCos(cos.downloadUrl)) throw WxException("COS 地址不合法")
        cosCall("PUT", cos.uploadUrl, data, 0)
        if (pairedGroup() != groupId) throw WxException("上传期间设备组变了")
        return cos.downloadUrl
    }

    private fun publish(groupId: Long, kind: Int, data: ByteArray): Long {
        val id = me()
        val cur = group(1) ?: throw WxException("还没有配对")
        if (cur.id != groupId || cur.devices.none { it.uin == id.uin }) throw WxException("设备组已变化")
        val trace = WxWire.randomHex(16)
        val req = WxMsg.sendClipboardRequest(id.uin, 1, groupId, kind, data, trace)
        val resp = try {
            WxMsg.sendClipboardResponse(api(36, req))
        } catch (e: Exception) {
            throw WxException("发送结果未知：${e.message}")
        }
        checkStatus(36, resp.status)
        if (resp.version == 0L) throw WxException("发送结果未知：没有返回版本号")
        return resp.version
    }

    private fun cosCall(method: String, url: String, data: ByteArray?, limit: Int): ByteArray {
        if (!WxWire.validateCos(url)) throw WxException("COS 地址不合法")
        val builder = Request.Builder().url(url)
        if (method == "PUT") builder.put((data ?: ByteArray(0)).toRequestBody("application/octet-stream".toMediaType()))
        else builder.get()
        val resp = try {
            http.newCall(builder.build()).execute()
        } catch (e: IOException) {
            throw WxException("COS 网络错误：${e.message ?: e.javaClass.simpleName}")
        }
        return resp.use {
            if (method == "PUT") {
                if (it.code != 200 && it.code != 201 && it.code != 204) throw WxException("COS 上传 HTTP ${it.code}")
                ByteArray(0)
            } else {
                if (it.code != 200) throw WxException("COS 下载 HTTP ${it.code}")
                val bytes = it.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty() || bytes.size > limit) throw WxException("COS 内容为空或超限")
                bytes
            }
        }
    }

    /**
     * 拉一次最新剪贴板内容。没有新内容返回 null；有新文本返回 [PollResult] 并推进已消费版本。
     * 本机自己发的（from_uin 是本机）不处理；已过期的跳过。
     */
    fun pollOnce(): PollResult? {
        ensureSession()
        val g = group(3) ?: throw WxException("还没有设备组")
        val id = me()
        if (g.id != id.groupId) save(id.copy(groupId = g.id))
        val own = id.uin
        if (g.devices.none { it.uin == own }) throw WxException("设备组里没有本机")
        val m = g.clipboard ?: return null
        val cursor = id.consumed[g.id] ?: 0L
        if (m.version <= cursor || m.fromUin == 0L || m.fromUin == own) return null
        if (expired(m.expireAt, now())) return null
        val source = g.devices.firstOrNull { it.uin == m.fromUin } ?: throw WxException("剪贴板来源不在组里")
        if (m.traceId.isEmpty() || m.binaryData == null) throw WxException("剪贴板消息缺 trace 或内容")
        return when (m.type) {
            1, 2 -> {
                var data = m.binaryData
                if (m.type == 2) {
                    if (!validUtf8(data)) throw WxException("文本 URL 不是 UTF-8")
                    data = cosCall("GET", String(data, Charsets.UTF_8), null, MAX_TEXT)
                }
                if (data.size > MAX_TEXT || !validUtf8(data)) throw WxException("收到的文本无效或超限")
                val text = String(data, Charsets.UTF_8)
                acknowledge(g.id, m.version, text)
                PollResult(text, "text", source.device.name, m.version)
            }
            6 -> {
                val image = receiveImage(m.binaryData)
                acknowledge(g.id, m.version, null)
                if (image != null) {
                    PollResult(null, "image", source.device.name, m.version, image.first, image.second)
                } else {
                    PollResult(null, "other", source.device.name, m.version)
                }
            }
            else -> {
                acknowledge(g.id, m.version, null)
                PollResult(null, "other", source.device.name, m.version)
            }
        }
    }

    /** 解析图片引用（JSON：version/path/md5/key）→ COS 下载 → AES-128-CTR 解密 → 校验 MD5。返回 (字节, mime)。 */
    private fun receiveImage(data: ByteArray): Pair<ByteArray, String>? {
        val ref = try {
            JSONObject(String(data, Charsets.UTF_8))
        } catch (e: Exception) {
            throw WxException("图片引用不是合法 JSON")
        }
        if (ref.optInt("version", 0) != 1) throw WxException("图片引用版本不支持")
        val md5 = ref.optString("md5")
        if (md5.length != 32 || md5.any { it !in "0123456789abcdefABCDEF" }) throw WxException("图片引用 md5 不合法")
        val path = ref.optString("path")
        if (!WxWire.validateCos(path)) throw WxException("图片地址不合法")
        val key = try {
            Base64.getDecoder().decode(ref.optString("key"))
        } catch (e: Exception) {
            throw WxException("图片密钥不合法")
        }
        if (key.size != 16) throw WxException("图片密钥长度不对")
        val encrypted = cosCall("GET", path, null, MAX_IMAGE)
        val plain = aesCtr(key, encrypted)
        if (plain.isEmpty() || WxWire.md5Lower(plain) != md5.lowercase()) throw WxException("图片校验失败")
        val mime = imageMime(plain) ?: return null
        return plain to mime
    }

    private fun aesCtr(key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(key))
        return cipher.doFinal(data)
    }

    private fun imageMime(b: ByteArray): String? {
        if (b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte()) return "image/png"
        if (b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) return "image/jpeg"
        if (b.size >= 6) {
            val sig = String(b, 0, 6, Charsets.US_ASCII)
            if (sig == "GIF87a" || sig == "GIF89a") return "image/gif"
        }
        if (b.size >= 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP") return "image/webp"
        return null
    }

    private fun acknowledge(groupId: Long, version: Long, text: String?) {
        val id = me()
        val consumed = id.consumed.toMutableMap()
        consumed[groupId] = maxOf(consumed[groupId] ?: 0L, version)
        save(id.copy(consumed = consumed, groupId = groupId, lastText = text ?: id.lastText))
    }

    private fun expired(expireAt: Long, nowMs: Long): Boolean =
        if (nowMs < 0) false else expireAt <= nowMs / 1000

    private fun validUtf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    private companion object {
        const val MAX_TEXT = 1 shl 20
        const val INLINE_TEXT = 256 shl 10
        const val MAX_IMAGE = 16 shl 20
    }
}
