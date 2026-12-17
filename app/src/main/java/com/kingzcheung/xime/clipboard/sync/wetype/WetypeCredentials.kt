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
    private const val K_LAST_VERSION = "last_version"
    private const val K_LAST_TEXT = "last_text"

    /** 文档实测的组号（用户自己的设备组）。 */
    const val DEFAULT_GROUP_ID = 1118106L

    data class Credential(
        val uin: Long,
        val key: String,
        val suffix: String,
        val devBlob: ByteArray,
        val oldServerPub: String,
        val groupId: Long,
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
        val blobEncoded = p.getString(K_BLOB, "").orEmpty()
        if (uin <= 0L || key.length != 32 || blobEncoded.isEmpty()) return null
        val blob = runCatching { Base64.decode(blobEncoded, Base64.NO_WRAP) }.getOrNull() ?: return null
        if (blob.isEmpty()) return null
        return Credential(
            uin = uin,
            key = key,
            suffix = p.getString(K_SUFFIX, "").orEmpty().ifEmpty { key.takeLast(4) },
            devBlob = blob,
            oldServerPub = p.getString(K_OLD_PUB, "").orEmpty()
                .ifEmpty { WetapHandshake.DEFAULT_OLD_SERVER_PUB },
            groupId = p.getLong(K_GROUP, DEFAULT_GROUP_ID).takeIf { it > 0 } ?: DEFAULT_GROUP_ID,
            lastText = p.getString(K_LAST_TEXT, "").orEmpty(),
        )
    }

    /** 存会话密钥（导入的 key 或重新握手得到的）。 */
    fun saveSession(
        context: Context,
        uin: Long,
        key: String,
        serverPub: String,
        groupId: Long,
    ) {
        prefs(context).edit()
            .putLong(K_UIN, uin)
            .putString(K_KEY, key)
            .putString(K_SUFFIX, key.takeLast(4))
            .putString(K_OLD_PUB, serverPub)
            .putLong(K_GROUP, groupId)
            .apply()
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
        return importPayloads(context, files.map { it.readBytes() })
    }

    private fun importPayloads(context: Context, payloads: List<ByteArray>): Result<Credential> {
        var uin = 0L
        var key = ""
        var suffix = ""
        var group = 0L
        var oldPub = ""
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

        val blobBytes = blob
        if (uin <= 0L) return Result.failure(IllegalStateException("缺少 uin：请选择 cur_key.json"))
        if (key.length != 32) return Result.failure(IllegalStateException("会话密钥长度不对（应为 32 字符）"))
        if (blobBytes == null || blobBytes.isEmpty()) {
            return Result.failure(IllegalStateException("缺少 dev_blob：请选择 dev_blob.bin"))
        }
        val pub = oldPub.ifBlank { WetapHandshake.DEFAULT_OLD_SERVER_PUB }
        val groupId = group.takeIf { it > 0 } ?: DEFAULT_GROUP_ID
        prefs(context).edit()
            .putLong(K_UIN, uin)
            .putString(K_KEY, key)
            .putString(K_SUFFIX, suffix.ifEmpty { key.takeLast(4) })
            .putString(K_BLOB, Base64.encodeToString(blobBytes, Base64.NO_WRAP))
            .putString(K_OLD_PUB, pub)
            .putLong(K_GROUP, groupId)
            .putLong(K_LAST_VERSION, 0L)
            .putString(K_LAST_TEXT, "")
            .commit()
        return Result.success(
            Credential(
                uin = uin, key = key, suffix = suffix.ifEmpty { key.takeLast(4) },
                devBlob = blobBytes, oldServerPub = pub, groupId = groupId,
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

