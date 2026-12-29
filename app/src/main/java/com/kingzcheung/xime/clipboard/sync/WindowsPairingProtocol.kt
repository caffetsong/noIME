package com.kingzcheung.xime.clipboard.sync

import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import org.json.JSONObject
import org.json.JSONArray

/**
 * A device this one connects to. [clientId] is set only for a device that registered itself here
 * (it scanned this device's code, then asked to be pushed to); it names that device's own grant.
 */
data class WindowsPeer(val id: String, val name: String, val origin: String, val fingerprint: String, val token: String = "",
    val clientId: String = "")

object WindowsPairingProtocol {
    fun received(peer: WindowsPeer, json: JSONObject): WindowsPeer {
        require(json.getInt("v") == 2 && json.getString("server_id") == peer.id)
        UUID.fromString(json.getString("device_id"))
        val token = json.getString("access_token")
        require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        val name = json.optString("server_name", peer.name).filterNot { it.isISOControl() }.take(64).ifBlank { peer.name }
        return peer.copy(name = name, token = token)
    }

    fun isOverlayAddress(address: InetAddress): Boolean {
        val b = address.address
        return b.size == 4 && (b[0].toInt() and 0xff) == 100 && ((b[1].toInt() and 0xff) in 64..127)
    }

    /** 本地网络里的地址。二维码、自动发现给出的只认这种。 */
    fun localOrigin(value: String): String = origin(value, sharedRange = false)

    /**
     * 已经配对的电脑自己通过 `/api/status` 的 `overlay` 给出的地址：除了本地网络，还放行 100.64.0.0/10
     * （Tailscale 等组网软件用的，#1234）。运营商也用这个地址段，所以只在有配对钥匙、证书指纹对得上的连接里用。
     */
    fun peerOrigin(value: String): String = origin(value, sharedRange = true)

    private fun origin(value: String, sharedRange: Boolean): String {
        val uri = URI(value)
        require(uri.scheme == "https" && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        require(uri.path.isNullOrEmpty() || uri.path == "/")
        val host = requireNotNull(uri.host).removePrefix("[").removeSuffix("]")
        require(host.matches(Regex("[0-9.]+")) || host.contains(':')) // No DNS/public endpoint substitution.
        val address = InetAddress.getByName(host)
        val bytes = address.address
        require(address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
            (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc) ||
            (sharedRange && isOverlayAddress(address)))
        require(uri.port in 1..65535)
        return value.trimEnd('/')
    }
    fun fingerprint(value: String): String = value.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    fun code(pin: String, proof: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest("cyime-nearby-v1\n${fingerprint(pin)}\n$proof".toByteArray(Charsets.UTF_8))
        return ((ByteBuffer.wrap(hash).int.toLong() and 0xffffffffL) % 100000000).toString().padStart(8, '0')
    }
    fun offer(uri: String): JSONObject {
        require(uri.length <= 8192) { "二维码内容过长" }
        val data = when {
            uri.startsWith("cyime://pair?v=2&c=") -> compactOffer(uri.substringAfter("&c="))
            uri.startsWith("cyime://pair?v=2&data=") -> {
                val bytes = Base64.getUrlDecoder().decode(uri.substringAfter("&data="))
                require(bytes.size <= 4096)
                JSONObject(bytes.toString(Charsets.UTF_8))
            }
            else -> error("不是 CyIME 电脑配对二维码")
        }
        return data.also {
            require(data.getInt("v") == 2)
            UUID.fromString(data.getString("server_id")); UUID.fromString(data.getString("pairing_id"))
            fingerprint(data.getString("certificate_sha256"))
            require(data.getString("secret").matches(Regex("[A-Za-z0-9_-]{43}")))
            val origins = data.getJSONArray("endpoints")
            require(origins.length() in 1..8)
            repeat(origins.length()) { localOrigin(origins.getString(it)) }
        }
    }

    // Network byte order; the name comes from the authenticated pairing response.
    private fun compactOffer(encoded: String): JSONObject {
        require(encoded.matches(Regex("[A-Za-z0-9_-]+")))
        val bytes = Base64.getUrlDecoder().decode(encoded)
        require(bytes.size in 112..154)
        val buffer = ByteBuffer.wrap(bytes)
        require(buffer.get().toInt() == 2)
        val count = buffer.get().toInt() and 255
        require(count in 1..8 && bytes.size == 106 + count * 6)
        val origins = JSONArray()
        repeat(count) {
            val host = (1..4).joinToString(".") { (buffer.get().toInt() and 255).toString() }
            val port = buffer.short.toInt() and 65535
            origins.put(localOrigin("https://$host:$port"))
        }
        fun uuid() = UUID(buffer.long, buffer.long).toString()
        fun take(size: Int) = ByteArray(size).also { buffer.get(it) }
        return JSONObject().put("v", 2).put("endpoints", origins).put("name", "CyIME 电脑")
            .put("server_id", uuid())
            .put("certificate_sha256", take(32).joinToString("") { "%02x".format(it.toInt() and 255) })
            .put("pairing_id", uuid()).put("secret", Base64.getUrlEncoder().withoutPadding().encodeToString(take(32)))
            .put("expires_at", buffer.long)
    }
    /** The order number of a clipboard item; 0 from an older CyIME that has none. */
    fun stamp(json: JSONObject): Long = json.optLong("stamp", 0L).coerceAtLeast(0L)

    /** Checks a push registration (`POST /api/peer`) and returns where to push to. */
    fun registration(json: JSONObject, remoteHost: String): WindowsPeer {
        require(json.getInt("v") == 2)
        val id = UUID.fromString(json.getString("id")).toString()
        val port = json.getInt("port")
        require(port in 1..65535)
        val token = json.getString("token")
        require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        val name = json.optString("name").filterNot { it.isISOControl() }.take(64).ifBlank { "CyIME 设备" }
        val host = if (remoteHost.contains(':')) "[$remoteHost]" else remoteHost
        return WindowsPeer(id, name, localOrigin("https://$host:$port"), fingerprint(json.getString("fingerprint")), token)
    }

    fun profile(json: JSONObject): ClipboardProfile {
        val text = json.getString("text")
        val profile = ClipboardProfile.fromText(text)
        require(json.getString("type") == "text" && !json.getBoolean("has_data") && json.isNull("data_name"))
        require(text.isNotBlank() && !text.contains('\u0000') && profile.size <= 65536)
        require(profile.hash == json.getString("hash") && profile.size == json.getLong("size"))
        return profile
    }

    fun profileOrImage(json: JSONObject): ClipboardProfile {
        if (json.getString("type") == "image") {
            val dataName = if (json.isNull("data_name")) null else json.getString("data_name")
            val source = if (json.isNull("source")) null else json.optString("source").takeIf { it.isNotEmpty() }
            val candidate = ClipboardProfile(
                type = "image",
                hash = json.getString("hash"),
                text = json.optString("text", ""),
                hasData = json.getBoolean("has_data"),
                dataName = dataName,
                size = json.getLong("size"),
                source = source,
            )
            require(candidate.isValidImageOffer())
            return candidate
        }
        return profile(json)
    }
}
