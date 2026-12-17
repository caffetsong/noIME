package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.Context
import android.util.Base64

/**
 * 微信输入法互通凭证：uin / 会话密钥 / dev_blob（165 字节真实设备信息）/ 旧服务端公钥 / group。
 *
 * 新设备由冷启动生成 uin + 会话密钥，再用 PC 匹配码入组；dev_blob 用内置默认值。
 * 存在应用私有目录的 SharedPreferences，不进备份、不上传。
 */
object WetypeCredentials {
    private const val PREFS = "wetype_sync"
    private const val K_ENABLED = "enabled"
    private const val K_UIN = "uin"
    private const val K_KEY = "key"
    private const val K_SUFFIX = "suffix"
    private const val K_BLOB = "dev_blob"
    private const val K_OLD_PUB = "old_server_pub"
    private const val K_GROUP = "group_id"
    private const val K_DEVICE_CODE = "device_code"
    private const val K_LAST_VERSION = "last_version"
    private const val K_LAST_TEXT = "last_text"

    /** 文档实测的组号（用户自己的设备组）。 */
    const val DEFAULT_GROUP_ID = 1118106L

    /**
     * 默认 dev_blob：/api_v2 的 BaseReq.f4 用的 165 字节设备信息 protobuf。
     * 自造会被服务端拒（10043），这份是真实设备抓到的；它与 uin/key 无关、可复用，
     * 内置后新装设备不必再导入 dev_blob.bin。
     */
    private const val DEFAULT_DEV_BLOB_B64 = "ChcKA3ZpZBIQODg0ODExMzY3NjE5NTU0MgoWCgdhcHBfdmVyEgs0LjAuMi42MDQwMQoNCghwbGF0Zm9ybRIBMQoxCgZkZXZpY2USJ1hpYW9taTtYaWFvbWk7bmFidTsyMTA1MTE4MkM7c2RrIDMzO1BBRAoNCgljaGFubmVsaWQSAAohChBjbGllbnRfdGltZXN0YW1wEg0xNzk3MTk1OTM0MTA4"

    data class Credential(
        val uin: Long,
        val key: String,
        val suffix: String,
        val devBlob: ByteArray,
        val oldServerPub: String,
        val groupId: Long,
        val deviceCode: String = WetapHandshake.DEFAULT_DEVICE_CODE,
        val lastText: String = "",
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(K_ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_ENABLED, on).apply()
    }

    fun load(context: Context): Credential? {
        val p = prefs(context)
        val uin = p.getLong(K_UIN, 0L)
        val key = p.getString(K_KEY, "").orEmpty()
        if (uin <= 0L || key.length != 32) return null
        val blob = storedBlob(p) ?: defaultDevBlob()
        return Credential(
            uin = uin,
            key = key,
            suffix = p.getString(K_SUFFIX, "").orEmpty().ifEmpty { key.takeLast(4) },
            devBlob = blob,
            oldServerPub = p.getString(K_OLD_PUB, "").orEmpty()
                .ifEmpty { WetapHandshake.DEFAULT_OLD_SERVER_PUB },
            groupId = p.getLong(K_GROUP, DEFAULT_GROUP_ID).takeIf { it > 0 } ?: DEFAULT_GROUP_ID,
            deviceCode = p.getString(K_DEVICE_CODE, "").orEmpty()
                .ifEmpty { WetapHandshake.DEFAULT_DEVICE_CODE },
            lastText = p.getString(K_LAST_TEXT, "").orEmpty(),
        )
    }

    /** 当前存的设备码（冷启动/握手用）；没有时返回官方默认值。 */
    fun deviceCode(context: Context): String =
        prefs(context).getString(K_DEVICE_CODE, "").orEmpty().ifEmpty { WetapHandshake.DEFAULT_DEVICE_CODE }

    /** 当前存的 group id。 */
    fun groupId(context: Context): Long =
        prefs(context).getLong(K_GROUP, DEFAULT_GROUP_ID).takeIf { it > 0 } ?: DEFAULT_GROUP_ID

    /** 当前存的 dev_blob（165 字节）；没有时 null（冷启动需要它才能走 /api_v2）。 */
    fun devBlob(context: Context): ByteArray? {
        return storedBlob(prefs(context)) ?: defaultDevBlob()
    }

    private fun storedBlob(p: android.content.SharedPreferences): ByteArray? {
        val encoded = p.getString(K_BLOB, "").orEmpty()
        if (encoded.isEmpty()) return null
        return runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun defaultDevBlob(): ByteArray = Base64.decode(DEFAULT_DEV_BLOB_B64, Base64.NO_WRAP)

    /** 存会话密钥（导入的 key、冷启动新身份或重新握手得到的）。 */
    fun saveSession(
        context: Context,
        uin: Long,
        key: String,
        serverPub: String,
        groupId: Long,
        deviceCode: String = "",
    ) {
        val editor = prefs(context).edit()
            .putLong(K_UIN, uin)
            .putString(K_KEY, key)
            .putString(K_SUFFIX, key.takeLast(4))
            .putString(K_OLD_PUB, serverPub)
            .putLong(K_GROUP, groupId)
            .putString(K_LAST_TEXT, "")
        if (deviceCode.isNotEmpty()) editor.putString(K_DEVICE_CODE, deviceCode)
        editor.apply()
    }

    /** 新握手拿到的服务端公钥（下次握手用它当 f2）。 */
    fun saveServerPub(context: Context, serverPub: String) {
        prefs(context).edit().putString(K_OLD_PUB, serverPub).apply()
    }

    /** 记下最新的剪贴板版本与文本，避免同一版本反复写入。 */
    fun markSeen(context: Context, text: String) {
        prefs(context).edit().putString(K_LAST_TEXT, text).apply()
    }

    fun clear(context: Context) {
        val p = prefs(context)
        p.edit()
            .remove(K_UIN).remove(K_KEY).remove(K_SUFFIX).remove(K_BLOB)
            .remove(K_LAST_VERSION).remove(K_LAST_TEXT)
            .apply()
    }
}
