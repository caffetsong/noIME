package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject

/**
 * 微信输入法互通凭证：uin / 会话密钥 / dev_blob（165 字节真实设备信息）/ 旧服务端公钥 / group。
 *
 * 全部来自用户自己的一次抓取（个人自用），存在应用私有目录的 SharedPreferences，
 * 不进备份、不上传、不写进 APK。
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

    /** 导入文件：支持 cur_key.json（key/suffix/uin，可选 group_id）与 dev_blob.bin，可多选一次选齐。 */
    fun importFiles(context: Context, uris: List<Uri>): Result<Credential> {
        val resolver = context.contentResolver
        val payloads = ArrayList<ByteArray>()
        try {
            for (uri in uris) {
                resolver.openInputStream(uri)?.use { it.readBytes() }?.let { payloads.add(it) }
            }
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("读取凭证文件失败：${e.message}", e))
        }
        return importPayloads(context, payloads)
    }

    /** 应用自己的外部目录 Android/data/com.caffet.noime/files/wetype/ 里的凭证（adb 推进来即可，不用系统文件选择器）。 */
    fun importFromAppDir(context: Context): Result<Credential> {
        val dir = context.getExternalFilesDir("wetype")
            ?: return Result.failure(IllegalStateException("没有外部文件目录"))
        val files = dir.listFiles()?.filter { it.isFile && it.canRead() } ?: emptyList()
        if (files.isEmpty()) {
            return Result.failure(IllegalStateException("目录里没有文件：${dir.absolutePath}"))
        }
        // 目录里可能同时有 cur_key.json（旧 uin）和 cold_start.json（新 uin）：优先用 cold_start.json，
        // 再配一个 blob（dev_blob.bin 优先），避免两个 JSON 互相覆盖 uin/key。
        val json = files.filter { it.name.endsWith(".json", ignoreCase = true) }
            .sortedBy { if (it.name.contains("cold_start", ignoreCase = true)) 0 else 1 }
            .firstOrNull()
        val blobFile = files.firstOrNull { it.name == "dev_blob.bin" }
            ?: files.firstOrNull { !it.name.endsWith(".json", ignoreCase = true) }
        val chosen = listOfNotNull(json, blobFile)
        if (chosen.isEmpty()) {
            return Result.failure(IllegalStateException("没有可导入的凭证文件：${dir.absolutePath}"))
        }
        return runCatching {
            importPayloads(context, chosen.map { it.readBytes() })
        }.getOrElse { Result.failure(IllegalStateException("读取凭证文件失败：${it.message}", it)) }
    }

    private fun importPayloads(context: Context, payloads: List<ByteArray>): Result<Credential> {
        var uin = 0L
        var key = ""
        var suffix = ""
        var group = 0L
        var oldPub = ""
        var deviceCode = ""
        var blob: ByteArray? = null
        try {
            for (bytes in payloads) {
                if (bytes.isEmpty()) continue
                if (bytes[0].toInt() == '{'.code) {
                    val obj = JSONObject(String(bytes, Charsets.UTF_8))
                    if (obj.has("key")) key = obj.optString("key", key)
                    if (obj.has("suffix")) suffix = obj.optString("suffix", suffix)
                    if (obj.has("uin")) uin = obj.optString("uin").toLongOrNull() ?: 0L
                    if (obj.has("group_id")) group = obj.optLong("group_id", 0L)
                    if (obj.has("old_srv_pub")) oldPub = obj.optString("old_srv_pub", "")
                    if (obj.has("srv_pub")) oldPub = obj.optString("srv_pub", oldPub)
                    if (obj.has("device_code")) deviceCode = obj.optString("device_code", deviceCode)
                    if (obj.has("dev_blob")) {
                        val b64 = obj.optString("dev_blob", "")
                        if (b64.isNotEmpty()) {
                            blob = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        }
                    }
                } else {
                    blob = bytes
                }
            }
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("读取凭证文件失败：${e.message}", e))
        }

        val blobBytes = blob?.takeIf { it.isNotEmpty() } ?: defaultDevBlob()
        if (uin <= 0L) return Result.failure(IllegalStateException("缺少 uin：请选择 cur_key.json"))
        if (key.length != 32) return Result.failure(IllegalStateException("会话密钥长度不对（应为 32 字符）"))
        val pub = oldPub.ifBlank { WetapHandshake.DEFAULT_OLD_SERVER_PUB }
        val device = deviceCode.ifEmpty { WetapHandshake.DEFAULT_DEVICE_CODE }
        val groupId = group.takeIf { it > 0 } ?: DEFAULT_GROUP_ID
        prefs(context).edit()
            .putLong(K_UIN, uin)
            .putString(K_KEY, key)
            .putString(K_SUFFIX, suffix.ifEmpty { key.takeLast(4) })
            .putString(K_BLOB, Base64.encodeToString(blobBytes, Base64.NO_WRAP))
            .putString(K_OLD_PUB, pub)
            .putLong(K_GROUP, groupId)
            .putString(K_DEVICE_CODE, device)
            .putLong(K_LAST_VERSION, 0L)
            .putString(K_LAST_TEXT, "")
            .commit()
        return Result.success(
            Credential(
                uin = uin, key = key, suffix = suffix.ifEmpty { key.takeLast(4) },
                devBlob = blobBytes, oldServerPub = pub, groupId = groupId, deviceCode = device,
            )
        )
    }

    fun clear(context: Context) {
        val p = prefs(context)
        p.edit()
            .remove(K_UIN).remove(K_KEY).remove(K_SUFFIX).remove(K_BLOB)
            .remove(K_LAST_VERSION).remove(K_LAST_TEXT)
            .apply()
    }
}

