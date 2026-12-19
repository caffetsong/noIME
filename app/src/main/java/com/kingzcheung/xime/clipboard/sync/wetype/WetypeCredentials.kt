package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.Context
import org.json.JSONObject
import java.util.UUID

/**
 * 微信输入法互通的身份状态（按 wx-ime-sdk 的格式，存在应用私有 SharedPreferences，不进备份）：
 * 设备名、secp128r1 私钥标量、设备码、uuid、uin、服务端公钥、各设备组已消费到的剪贴板版本、group_id。
 */
object WetypeCredentials {
    private const val PREFS = "wetype_sync"
    private const val K_ENABLED = "enabled"
    private const val K_STATE = "sdk_identity_v1"
    private const val FORMAT = 1

    data class Identity(
        val deviceName: String,
        val privateHex: String,
        val deviceCode: String,
        val uuid: String,
        val uin: Long = 0L,
        val serverKey: String = "",
        val consumed: Map<Long, Long> = emptyMap(),
        val groupId: Long = 0L,
        val lastText: String = "",
    )

    /** 设置页展示用：有 uin 才算有身份。 */
    data class Credential(val uin: Long, val groupId: Long, val deviceName: String)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(K_ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_ENABLED, on).apply()
    }

    fun newIdentity(context: Context, deviceName: String): Identity {
        val uuid = UUID.randomUUID().toString()
        val name = deviceName.trim().take(128).ifBlank { "Android" }
        return Identity(
            deviceName = name,
            privateHex = WxIdentity.randomPrivateHex(),
            deviceCode = WxIdentity.deviceCode(uuid),
            uuid = uuid,
        )
    }

    fun identity(context: Context): Identity? {
        val raw = prefs(context).getString(K_STATE, "").orEmpty()
        if (raw.isEmpty()) return null
        return runCatching {
            val o = JSONObject(raw)
            if (o.optInt("format", 0) != FORMAT) return null
            val consumed = mutableMapOf<Long, Long>()
            o.optJSONObject("consumed")?.let { c ->
                val keys = c.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val g = k.toLongOrNull() ?: continue
                    consumed[g] = c.optLong(k)
                }
            }
            Identity(
                deviceName = o.getString("device_name"),
                privateHex = o.getString("private_hex"),
                deviceCode = o.getString("device_code"),
                uuid = o.getString("uuid"),
                uin = o.optLong("uin", 0L),
                serverKey = o.optString("server_key", ""),
                consumed = consumed,
                groupId = o.optLong("group_id", 0L),
                lastText = o.optString("last_text", ""),
            )
        }.getOrNull()
    }

    fun saveIdentity(context: Context, identity: Identity) {
        val consumed = JSONObject()
        identity.consumed.forEach { (group, version) -> consumed.put(group.toString(), version) }
        val o = JSONObject()
            .put("format", FORMAT)
            .put("device_name", identity.deviceName)
            .put("private_hex", identity.privateHex)
            .put("device_code", identity.deviceCode)
            .put("uuid", identity.uuid)
            .put("uin", identity.uin)
            .put("server_key", identity.serverKey)
            .put("consumed", consumed)
            .put("group_id", identity.groupId)
            .put("last_text", identity.lastText)
        prefs(context).edit().putString(K_STATE, o.toString()).apply()
    }

    fun load(context: Context): Credential? =
        identity(context)?.takeIf { it.uin > 0L }?.let { Credential(it.uin, it.groupId, it.deviceName) }

    fun groupId(context: Context): Long = identity(context)?.groupId ?: 0L

    fun clear(context: Context) {
        // 旧版（自研握手）留下的 uin/key/dev_blob 等字段一并清掉。
        prefs(context).edit()
            .remove(K_STATE)
            .remove("uin").remove("key").remove("suffix").remove("dev_blob")
            .remove("old_server_pub").remove("group_id").remove("device_code")
            .remove("last_version").remove("last_text")
            .apply()
    }
}
