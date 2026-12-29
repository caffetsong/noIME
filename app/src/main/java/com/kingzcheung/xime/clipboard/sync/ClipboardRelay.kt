package com.kingzcheung.xime.clipboard.sync

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import org.json.JSONException
import org.json.JSONObject
import org.w3c.dom.Element
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

// 跨网络剪贴板中转 v1（和 Windows 的 protocol/clipboard-relay-v1.md 同一个格式，用户 11-26 选定只经自己的网盘 WebDAV）。
// 每台设备只写自己那一个加密文件 CyIME-Sync/<组>/clip/<设备>.cyr，读别人的；网盘只看到密文。
// 局域网直连照旧优先，这是同一条内容的第二条路，两条都到时按序号（ClipboardClock）只写一次。

/** 中转里的一条（.cyr 解开后的明文）。 */
data class RelayItem(
    val stamp: Long,
    val text: String,
    val hash: String,
    val size: Long,
    val source: String?,
    val version: Int = 1,
    val type: String = "text",
    val blob: String? = null,
    val mime: String? = null,
) {
    val valid: Boolean get() = version == 1 && stamp > 0 && (
        (type == "text" && blob == null && size <= MAX_TEXT_BYTES &&
            size == text.toByteArray(Charsets.UTF_8).size.toLong() &&
            hash == ClipboardProfile.sha256Hex(text.toByteArray(Charsets.UTF_8))) ||
            (type == "image" && text.isEmpty() && size in 1..MAX_IMAGE_BYTES.toLong() &&
                hash.matches(HASH_REGEX) && validBlobName(blob, expectedHash = hash) &&
                (mime == null || mime == "image/png" || mime == "image/jpeg" || mime == "image/webp"))
        )

    fun toJson(): ByteArray = JSONObject().put("v", version).put("stamp", stamp).put("type", type).put("text", text)
        .put("hash", hash).put("size", size).put("source", source ?: JSONObject.NULL)
        .apply {
            if (blob != null) put("blob", blob)
            if (mime != null) put("mime", mime)
        }
        .toString().toByteArray(Charsets.UTF_8)

    companion object {
        const val MAX_TEXT_BYTES = 64 * 1024
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
        private val HASH_REGEX = Regex("[0-9a-f]{64}")

        fun makeBlobName(deviceId: String, hash: String): String {
            val dev = UUID.fromString(deviceId).toString().lowercase()
            require(hash.matches(HASH_REGEX)) { "invalid blob hash" }
            return "$dev-${hash.take(24)}.blob"
        }

        fun validBlobName(name: String?, expectedDeviceId: String? = null, expectedHash: String? = null): Boolean {
            if (name == null || name.length != 66 || !name.endsWith(".blob") || name[36] != '-') return false
            val dev = runCatching { UUID.fromString(name.substring(0, 36)).toString().lowercase() }.getOrNull() ?: return false
            if (name.substring(0, 36) != dev) return false
            val prefix = name.substring(37, 61)
            if (!prefix.all { it in '0'..'9' || it in 'a'..'f' }) return false
            if (expectedDeviceId != null) {
                val expDev = runCatching { UUID.fromString(expectedDeviceId).toString().lowercase() }.getOrNull() ?: return false
                if (dev != expDev) return false
            }
            if (expectedHash != null && !expectedHash.startsWith(prefix)) return false
            return true
        }

        fun fromText(text: String, stamp: Long, source: String): RelayItem {
            val bytes = text.toByteArray(Charsets.UTF_8)
            return RelayItem(stamp, text, ClipboardProfile.sha256Hex(bytes), bytes.size.toLong(), source)
        }

        fun fromImage(hash: String, size: Long, stamp: Long, source: String, deviceId: String, mime: String = "image/png"): RelayItem =
            RelayItem(stamp, "", hash, size, source, 1, "image", makeBlobName(deviceId, hash), mime)

        fun fromJson(bytes: ByteArray): RelayItem? = try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            RelayItem(
                stamp = json.getLong("stamp"),
                text = json.getString("text"),
                hash = json.getString("hash"),
                size = json.getLong("size"),
                source = json.optString("source").takeIf { !json.isNull("source") && it.isNotEmpty() },
                version = json.getInt("v"),
                type = json.getString("type"),
                blob = json.optString("blob").takeIf { !json.isNull("blob") && it.isNotEmpty() },
                mime = json.optString("mime").takeIf { !json.isNull("mime") && it.isNotEmpty() },
            )
        } catch (_: JSONException) { null }
    }
}

/** .blob 文件：「CYB1」+ 12 字节 nonce + AES-256-GCM 密文 + 16 字节 tag；绑定组、设备与图片 SHA-256。 */
object RelayBlobEnvelope {
    private val MAGIC = "CYB1".toByteArray(Charsets.US_ASCII)
    const val KEY_SIZE = 32
    const val NONCE_SIZE = 12
    const val TAG_SIZE = 16
    const val MAX_BLOB_FILE_BYTES = RelayItem.MAX_IMAGE_BYTES + 4 + NONCE_SIZE + TAG_SIZE
    private val HASH_REGEX = Regex("[0-9a-f]{64}")
    private val random = SecureRandom()

    private fun associated(groupId: String, deviceId: String, hash: String): ByteArray {
        val g = UUID.fromString(groupId).toString().lowercase()
        val d = UUID.fromString(deviceId).toString().lowercase()
        return "CYB1\n$g\n$d\n${hash.lowercase()}".toByteArray(Charsets.UTF_8)
    }

    fun seal(key: ByteArray, groupId: String, deviceId: String, hash: String, plain: ByteArray): ByteArray {
        require(key.size == KEY_SIZE) { "relay key must be 32 bytes" }
        require(plain.isNotEmpty() && plain.size <= RelayItem.MAX_IMAGE_BYTES) { "图片大小超出中转限制。" }
        require(hash.matches(HASH_REGEX) && ClipboardProfile.sha256Hex(plain) == hash) { "图片校验和不匹配。" }
        val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_SIZE * 8, nonce))
        cipher.updateAAD(associated(groupId, deviceId, hash))
        return MAGIC + nonce + cipher.doFinal(plain)
    }

    fun open(key: ByteArray, groupId: String, deviceId: String, hash: String, file: ByteArray): ByteArray? {
        if (key.size != KEY_SIZE || !hash.matches(HASH_REGEX)) return null
        val aad = runCatching { associated(groupId, deviceId, hash) }.getOrNull() ?: return null
        if (file.size <= MAGIC.size + NONCE_SIZE + TAG_SIZE || file.size > MAX_BLOB_FILE_BYTES ||
            !file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_SIZE * 8, file, MAGIC.size, NONCE_SIZE))
            cipher.updateAAD(aad)
            cipher.doFinal(file, MAGIC.size + NONCE_SIZE, file.size - MAGIC.size - NONCE_SIZE)
        } catch (_: AEADBadTagException) { return null }
        catch (_: java.security.GeneralSecurityException) { return null }
        return plain.takeIf { ClipboardProfile.sha256Hex(it) == hash }
    }
}

/** .cyr 文件：「CYR1」+ 12 字节 nonce + AES-256-GCM 密文 + 16 字节 tag；和组、设备绑定，改名或换组都解不开。 */
object RelayEnvelope {
    private val MAGIC = "CYR1".toByteArray(Charsets.US_ASCII)
    const val KEY_SIZE = 32
    const val NONCE_SIZE = 12
    const val TAG_SIZE = 16
    /** 文件上限按最坏情况：64 KiB 的字全被转义（控制字符 \u0000 是 6 倍，Windows 写 emoji 是 3 倍）也放得下。 */
    const val MAX_FILE_BYTES = 512 * 1024
    private val random = SecureRandom()

    private fun associated(groupId: String, deviceId: String) = "CYR1\n$groupId\n$deviceId".toByteArray(Charsets.UTF_8)

    fun seal(key: ByteArray, groupId: String, deviceId: String, item: RelayItem): ByteArray {
        require(key.size == KEY_SIZE) { "relay key must be 32 bytes" }
        val plain = item.toJson()
        if (plain.size > MAX_FILE_BYTES - MAGIC.size - NONCE_SIZE - TAG_SIZE) { plain.fill(0); throw IllegalArgumentException("加密文件超过 512 KiB，未同步。") }
        val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_SIZE * 8, nonce))
        cipher.updateAAD(associated(groupId, deviceId))
        val sealed = cipher.doFinal(plain) // 密文后面接着 tag，和 Windows 的布局一样
        plain.fill(0)
        return MAGIC + nonce + sealed
    }

    /** 解开的条目；不是中转文件、被改过、别的组或别的设备、格式不对时为 null。 */
    fun open(key: ByteArray, groupId: String, deviceId: String, file: ByteArray): RelayItem? {
        if (key.size != KEY_SIZE || file.size < MAGIC.size + NONCE_SIZE + TAG_SIZE || file.size > MAX_FILE_BYTES ||
            !file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_SIZE * 8, file, MAGIC.size, NONCE_SIZE))
            cipher.updateAAD(associated(groupId, deviceId))
            cipher.doFinal(file, MAGIC.size + NONCE_SIZE, file.size - MAGIC.size - NONCE_SIZE)
        } catch (_: AEADBadTagException) { return null }
        catch (_: java.security.GeneralSecurityException) { return null }
        return try { RelayItem.fromJson(plain)?.takeIf { it.valid } } finally { plain.fill(0) }
    }
}

/** 同步码：cyime://relay?v=1&g=<组>&k=<密钥 base64url>&u=<WebDAV 地址>。它就是钥匙。 */
class RelayCode(val groupId: String, val key: ByteArray, val url: String) {
    override fun toString(): String =
        "cyime://relay?v=1&g=$groupId&k=${Base64.getUrlEncoder().withoutPadding().encodeToString(key)}&u=${escape(url)}"

    companion object {
        /** 和 .NET Uri.EscapeDataString 一样：只留 RFC 3986 的不保留字符，空格写成 %20（不是 +）。 */
        internal fun escape(text: String): String = buildString {
            for (b in text.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                if (c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code || c == '-'.code ||
                    c == '.'.code || c == '_'.code || c == '~'.code) append(c.toChar()) else append('%').append("%02X".format(c))
            }
        }

        private fun unescape(text: String): String {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '%' && i + 2 < text.length) {
                    val v = text.substring(i + 1, i + 3).toIntOrNull(16)
                    if (v != null) { out.write(v); i += 3; continue }
                }
                out.write(c.toString().toByteArray(Charsets.UTF_8)); i++
            }
            return out.toString("UTF-8")
        }

        /** 不是同步码、版本不对或不完整时抛 [IllegalArgumentException]，消息可以直接给用户看。 */
        fun parse(text: String): RelayCode {
            val trimmed = text.trim()
            if (!trimmed.startsWith("cyime://relay?")) throw IllegalArgumentException("这不是 CyIME 的同步码。")
            val query = trimmed.substringAfter('?').split('&').mapNotNull { part ->
                part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to unescape(it[1]) }
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.first() }
            if (query["v"] != "1") throw IllegalArgumentException("同步码版本不支持，请把两边都更新到最新版。")
            val group = runCatching { UUID.fromString(query["g"]).toString() }.getOrNull()
                ?.takeIf { it.equals(query["g"], ignoreCase = true) } ?: throw IllegalArgumentException("同步码不完整。")
            val key = runCatching { Base64.getUrlDecoder().decode(query["k"].orEmpty().trimEnd('=')) }.getOrNull()
            if (key == null || key.size != RelayEnvelope.KEY_SIZE) throw IllegalArgumentException("同步码不完整。")
            return RelayCode(group, key, query["u"].orEmpty())
        }
    }
}

/** PROPFIND 列出的一个文件。[version] 是 ETag（没有就用修改时间 + 长度），变了才下载。 */
data class RelayEntry(val deviceId: String, val version: String, val length: Long)

/** 中转要用的几个 WebDAV 操作。 */
interface RelayStore {
    /** 逐级建 CyIME-Sync/<组>/clip/；已存在不算错。 */
    suspend fun ensureFolder()
    suspend fun put(deviceId: String, file: ByteArray)
    /** 文件夹还没有时是空列表。 */
    suspend fun list(): List<RelayEntry>
    /** 没有或超过大小上限时为 null。 */
    suspend fun get(deviceId: String): ByteArray?
    /** 网盘里 CyIME-Sync/ 下已有的同步组（文件夹还没有时为空）。 */
    suspend fun listGroups(): List<String> = emptyList()
    suspend fun putBlob(blobName: String, file: ByteArray) { throw UnsupportedOperationException("blob relay not supported") }
    suspend fun getBlob(blobName: String): ByteArray? = null
    suspend fun deleteBlob(blobName: String) {}
    suspend fun listDeviceBlobs(deviceId: String): List<String> = emptyList()
}

/**
 * 同步码留空要新建组，但网盘里已经有别的设备建好的组：两台设备都留空时各建一组，互相收不到，
 * 两边却都显示「网盘已连通」。先停下来让用户去那台设备取同步码，确定要另起一组才新建（Windows、Linux 同样）。
 */
class RelayGroupExists(val count: Int) : Exception(
    "网盘里已经有 $count 组别的设备建好的同步。要和那些设备互通，请在那台设备上点「显示同步码」，把同步码填到这里再保存。")

/** 同一个 WebDAV 地址：协议、主机不分大小写，默认端口和末尾的 / 不算。 */
fun sameStorage(a: String, b: String): Boolean {
    fun parts(text: String) = runCatching { java.net.URI(text.trim()) }.getOrNull()?.takeIf { it.scheme != null && it.host != null }?.let { uri ->
        val scheme = uri.scheme.lowercase()
        val port = if (uri.port != -1) uri.port else when (scheme) { "https" -> 443; "http" -> 80; else -> -1 }
        listOf(scheme, uri.host.lowercase(), port.toString(), (uri.path ?: "").trimEnd('/'))
    }
    val x = parts(a) ?: return false
    return x == parts(b)
}

data class RelayReceived(val item: RelayItem, val blobBytes: ByteArray? = null)

/** 网盘读写失败。[message] 可以直接给用户看；[status] 是 HTTP 状态码（连不上时为 0）。 */
class RelayFailure(message: String, val status: Int = 0, cause: Throwable? = null) : Exception(message, cause)

private fun parseDav(xml: String): org.w3c.dom.Document? = try {
    DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
} catch (_: Exception) { null }

/** PROPFIND（CyIME-Sync/，Depth 1）回答里的组文件夹（名字不是 UUID 的忽略）；解析不了时为空。 */
fun parseRelayGroups(xml: String): List<String> {
    val document = parseDav(xml) ?: return emptyList()
    val responses = document.getElementsByTagNameNS("DAV:", "response")
    val list = ArrayList<String>()
    for (i in 0 until responses.length) {
        val response = responses.item(i) as? Element ?: continue
        val nodes = response.getElementsByTagNameNS("DAV:", "href")
        val raw = if (nodes.length > 0) nodes.item(0).textContent?.trim().orEmpty() else continue
        val href = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull()?.trimEnd('/') ?: continue
        val name = href.substringAfterLast('/')
        val group = runCatching { UUID.fromString(name).toString() }.getOrNull() ?: continue
        if (group.equals(name, ignoreCase = true) && list.none { it.equals(group, ignoreCase = true) }) list += group
    }
    return list
}

/** PROPFIND 回答里的 .cyr 文件（名字不是设备 UUID 的忽略）；解析不了时为空。 */
fun parseRelayList(xml: String): List<RelayEntry> {
    val document = parseDav(xml) ?: return emptyList()
    fun Element.child(name: String): String? {
        val nodes = getElementsByTagNameNS("DAV:", name)
        return if (nodes.length > 0) nodes.item(0).textContent?.trim() else null
    }
    val responses = document.getElementsByTagNameNS("DAV:", "response")
    val list = ArrayList<RelayEntry>()
    for (i in 0 until responses.length) {
        val response = responses.item(i) as? Element ?: continue
        val href = runCatching { java.net.URLDecoder.decode(response.child("href").orEmpty().replace("+", "%2B"), "UTF-8") }
            .getOrNull()?.trimEnd('/') ?: continue
        val name = href.substringAfterLast('/')
        if (!name.endsWith(".cyr", ignoreCase = true)) continue
        val device = runCatching { UUID.fromString(name.dropLast(4)).toString() }.getOrNull() ?: continue
        if (!device.equals(name.dropLast(4), ignoreCase = true)) continue
        val etag = response.child("getetag").orEmpty()
        val modified = response.child("getlastmodified").orEmpty()
        val length = response.child("getcontentlength")?.toLongOrNull() ?: 0L
        list += RelayEntry(device, etag.ifEmpty { "$modified/$length" }, length)
    }
    return list
}

fun parseRelayDeviceBlobs(xml: String, deviceId: String): List<String> {
    val normalized = runCatching { UUID.fromString(deviceId).toString().lowercase() }.getOrNull() ?: return emptyList()
    val document = try {
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            isExpandEntityReferences = false
        }.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
    } catch (_: Exception) { return emptyList() }
    val responses = document.getElementsByTagNameNS("DAV:", "response")
    val list = ArrayList<String>()
    for (i in 0 until responses.length) {
        val response = responses.item(i) as? Element ?: continue
        val nodes = response.getElementsByTagNameNS("DAV:", "href")
        val rawHref = if (nodes.length > 0) nodes.item(0).textContent?.trim().orEmpty() else ""
        val href = runCatching { java.net.URLDecoder.decode(rawHref.replace("+", "%2B"), "UTF-8") }
            .getOrNull()?.trimEnd('/') ?: continue
        val name = href.substringAfterLast('/')
        if (RelayItem.validBlobName(name, expectedDeviceId = normalized) && name !in list) list += name
    }
    return list
}

/**
 * 一轮中转：本机最新一条比上次传的新就上传；再读别的设备变了的文件，返回比见过的都新的那一条。
 * 调用方把它写进剪贴板，并且不能再上传（它带着发出那台的序号）。[seen] 从上次保存的值接着用。
 */
class RelaySync(
    private val store: RelayStore,
    private val key: ByteArray,
    private val groupId: String,
    private val deviceId: String,
    seen: Long = 0,
) {
    private val versions = HashMap<String, String>()
    private val cachedItems = HashMap<String, RelayItem>()
    private val keptBlobs = ArrayDeque<String>()
    private var uploaded = 0L
    private var ready = false

    /** 上传或收到过的最大序号。 */
    @Volatile var seen: Long = seen
        private set

    /** 同组另有几台设备在文件夹里有文件（至少复制过一次）；上一次 [poll] 时数的。 */
    @Volatile var peers: Int = 0
        private set

    suspend fun upload(item: RelayItem, blobPlain: ByteArray? = null) {
        if (!item.valid || item.stamp <= uploaded || item.stamp <= seen) return
        if (item.type == "image" && (blobPlain == null || blobPlain.size.toLong() != item.size ||
                !RelayItem.validBlobName(item.blob, expectedDeviceId = deviceId, expectedHash = item.hash))) {
            throw IllegalArgumentException("invalid image relay payload")
        }
        if (!ready) { store.ensureFolder(); ready = true }
        if (item.type == "image") {
            // CE-6: 先完整上传不可变内容寻址 .blob，再更新 <deviceId>.cyr，并保留最近 2 个块防并发读取缺块。
            val blobName = item.blob ?: throw IllegalArgumentException("missing image relay blob name")
            val plain = blobPlain ?: throw IllegalArgumentException("missing image relay blob payload")
            // 加密最多 8 MB 的图片放到计算线程：同步这条路跑在主线程上，在这里算会卡住键盘。
            val sealed = withContext(Dispatchers.Default) { RelayBlobEnvelope.seal(key, groupId, deviceId, item.hash, plain) }
            store.putBlob(blobName, sealed)
            if (blobName !in keptBlobs) keptBlobs.addLast(blobName)
            while (keptBlobs.size > 2) keptBlobs.removeFirst()
        }
        store.put(deviceId, RelayEnvelope.seal(key, groupId, deviceId, item))
        uploaded = item.stamp
        seen = maxOf(seen, item.stamp)
        if (item.type == "image") {
            runCatching {
                for (old in store.listDeviceBlobs(deviceId)) {
                    if (old !in keptBlobs) store.deleteBlob(old)
                }
            }
        }
    }

    /**
     * 读一轮。有新的就交给 [deliver]（写进剪贴板），它成功返回后才记「看过」：它抛异常（系统不让写剪贴板）时
     * 这一轮什么也不记，下一轮重读，不会把没写进去的那条当成已经收到。
     */
    suspend fun poll(deliver: suspend (RelayItem) -> Unit = {}): RelayItem? =
        pollWithBlob { deliver(it.item) }?.item

    suspend fun pollWithBlob(deliver: suspend (RelayReceived) -> Unit = {}): RelayReceived? {
        var newest: RelayItem? = null
        var newestDevice: String? = null
        // 全部读完并交给调用方成功才记「看过」：读到一半键盘收起会取消，先记的话已读到的那条就丢了。
        val readVersions = HashMap<String, String>()
        val readItems = HashMap<String, RelayItem?>()
        var others = 0
        for (entry in store.list()) {
            if (entry.deviceId.equals(deviceId, ignoreCase = true)) continue
            others++
            if (entry.length > RelayEnvelope.MAX_FILE_BYTES) continue
            val keyId = entry.deviceId.lowercase()
            val item = if (versions[keyId] == entry.version) {
                cachedItems[keyId]
            } else {
                val file = store.get(entry.deviceId)
                readVersions[keyId] = entry.version
                val opened = file?.let { RelayEnvelope.open(key, groupId, entry.deviceId, it) }
                readItems[keyId] = opened
                opened
            }
            if (item != null && item.stamp > seen && (newest == null || item.stamp > newest.stamp)) {
                newest = item
                newestDevice = entry.deviceId
            }
        }
        peers = others
        val win = newest
        val owner = newestDevice
        if (win == null || owner == null) {
            versions += readVersions
            for ((k, v) in readItems) if (v != null) cachedItems[k] = v else cachedItems.remove(k)
            return null
        }
        val received = if (win.type == "image") {
            if (!RelayItem.validBlobName(win.blob, expectedDeviceId = owner, expectedHash = win.hash)) return null
            val winBlob = win.blob ?: return null
            val encryptedBlob = store.getBlob(winBlob) ?: return null
            val plainBlob = withContext(Dispatchers.Default) { RelayBlobEnvelope.open(key, groupId, owner, win.hash, encryptedBlob) }
                ?: return null
            RelayReceived(win, plainBlob)
        } else {
            RelayReceived(win, null)
        }
        deliver(received)
        versions += readVersions
        for ((k, v) in readItems) if (v != null) cachedItems[k] = v else cachedItems.remove(k)
        seen = win.stamp
        return received
    }
}
