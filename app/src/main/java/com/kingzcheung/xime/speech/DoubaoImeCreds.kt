package com.kingzcheung.xime.speech

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 豆包输入法在线语音的凭证（无需账号）：
 *  1) 首次用：POST log.snssdk.com/.../device_register/ 注册一台虚拟设备 → device_id / install_id / cdid 等
 *  2) 取 token：POST is.snssdk.com/.../settings/v3/ → data.settings.asr_config.app_key
 *
 * 设备画像用这台手机的真实字段（Build.MODEL / BRAND / Android 版本 / 分辨率等）。
 * token 约 12 小时过期，缓存在应用私有 SharedPreferences，超过 8 小时自动重取。
 */
object DoubaoImeCreds {
    const val AID = 401734
    const val WS_URL = "wss://frontier-audio-ime-ws.doubao.com/ocean/api/v1/ws"
    const val UA = "com.bytedance.android.doubaoime/100102018 (Linux; U; Android 16; en_US; Pixel 7 Pro; Build/BP2A.250605.031.A2; Cronet/TTNetVersion:94cf429a 2025-11-17 QuicVersion:1f89f732 2025-05-08)"
    private const val VERSION_CODE = 100102018
    private const val VERSION_NAME = "1.1.2"
    private const val REGISTER_URL = "https://log.snssdk.com/service/2/device_register/"
    private const val SETTINGS_URL = "https://is.snssdk.com/service/settings/v3/"

    private const val PREFS = "doubao_ime_voice"
    private const val K_DEVICE_ID = "device_id"
    private const val K_INSTALL_ID = "install_id"
    private const val K_CDID = "cdid"
    private const val K_OPENUDID = "openudid"
    private const val K_CLIENTUDID = "clientudid"
    private const val K_TOKEN = "token"
    private const val K_TOKEN_AT = "token_updated_at"
    private const val TOKEN_MAX_AGE_MS = 8 * 60 * 60 * 1000L

    data class Creds(
        val deviceId: String,
        val installId: String,
        val cdid: String,
        val token: String,
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 拿可用凭证；缺设备就注册，缺 token 或过旧就重取。会做网络请求，别在主线程调。 */
    @Synchronized
    fun ensure(context: Context): Creds {
        val p = prefs(context)
        var deviceId = p.getString(K_DEVICE_ID, "").orEmpty()
        var installId = p.getString(K_INSTALL_ID, "").orEmpty()
        var cdid = p.getString(K_CDID, "").orEmpty()
        var openudid = p.getString(K_OPENUDID, "").orEmpty()
        var clientudid = p.getString(K_CLIENTUDID, "").orEmpty()
        var token = p.getString(K_TOKEN, "").orEmpty()
        val tokenAt = p.getLong(K_TOKEN_AT, 0L)

        if (deviceId.isEmpty()) {
            cdid = UUID.randomUUID().toString()
            openudid = UUID.randomUUID().toString().replace("-", "").take(16)
            clientudid = UUID.randomUUID().toString()
            val reg = registerDevice(cdid, openudid, clientudid)
            deviceId = reg.first
            installId = reg.second
            p.edit()
                .putString(K_DEVICE_ID, deviceId).putString(K_INSTALL_ID, installId)
                .putString(K_CDID, cdid).putString(K_OPENUDID, openudid)
                .putString(K_CLIENTUDID, clientudid).apply()
        }

        val fresh = token.isNotEmpty() && System.currentTimeMillis() - tokenAt in 0 until TOKEN_MAX_AGE_MS
        if (!fresh) {
            token = fetchToken(deviceId, cdid.ifEmpty { UUID.randomUUID().toString() })
            p.edit().putString(K_TOKEN, token).putLong(K_TOKEN_AT, System.currentTimeMillis()).apply()
        }
        return Creds(deviceId, installId, cdid, token)
    }

    /** 丢弃缓存的 token，下次 [ensure] 重新取（服务端说 token 不对时用）。 */
    @Synchronized
    fun invalidateToken(context: Context) {
        prefs(context).edit().putString(K_TOKEN, "").putLong(K_TOKEN_AT, 0L).apply()
    }

    private fun registerDevice(cdid: String, openudid: String, clientudid: String): Pair<String, String> {
        val now = System.currentTimeMillis()
        val brand = Build.BRAND.orEmpty().ifBlank { "android" }
        val model = Build.MODEL.orEmpty().ifBlank { "Android" }
        val release = Build.VERSION.RELEASE.orEmpty().ifBlank { "13" }
        val sdk = Build.VERSION.SDK_INT
        val display = Build.DISPLAY.orEmpty()
        val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "arm64-v8a"
        val dm = Resources.getSystem().displayMetrics
        val resolution = "${dm.widthPixels}*${dm.heightPixels}"
        val dpi = dm.densityDpi.toString()
        val locale = Locale.getDefault()
        val tz = TimeZone.getDefault()
        val tzOffsetMs = tz.getOffset(now)
        val tzHours = tzOffsetMs / 3_600_000

        val header = JSONObject().apply {
            put("device_id", 0); put("install_id", 0)
            put("aid", AID); put("app_name", "oime")
            put("version_code", VERSION_CODE); put("version_name", VERSION_NAME)
            put("manifest_version_code", VERSION_CODE); put("update_version_code", VERSION_CODE)
            put("channel", "official"); put("package", "com.bytedance.android.doubaoime")
            put("device_platform", "android"); put("os", "android")
            put("os_api", sdk.toString()); put("os_version", release)
            put("device_type", model); put("device_brand", brand); put("device_model", model)
            put("resolution", resolution); put("dpi", dpi)
            put("language", "zh"); put("timezone", tzHours)
            put("access", "wifi"); put("rom", display); put("rom_version", display)
            put("region", "CN"); put("tz_name", tz.id); put("tz_offset", tzOffsetMs)
            put("sim_region", "cn"); put("carrier_region", "cn")
            put("cpu_abi", abi); put("build_serial", "unknown")
            put("not_request_sender", 0); put("sig_hash", ""); put("google_aid", "")
            put("mc", ""); put("serial_number", "")
            put("openudid", openudid); put("clientudid", clientudid); put("cdid", cdid)
        }
        val body = JSONObject().apply {
            put("magic_tag", "ss_app_log")
            put("header", header)
            put("_gen_time", now)
        }.toString()

        val url = REGISTER_URL.toHttpUrl().newBuilder().apply {
            addQueryParameter("device_platform", "android")
            addQueryParameter("os", "android")
            addQueryParameter("ssmix", "a")
            addQueryParameter("_rticket", now.toString())
            addQueryParameter("cdid", cdid)
            addQueryParameter("channel", "official")
            addQueryParameter("aid", AID.toString())
            addQueryParameter("app_name", "oime")
            addQueryParameter("version_code", VERSION_CODE.toString())
            addQueryParameter("version_name", VERSION_NAME)
            addQueryParameter("manifest_version_code", VERSION_CODE.toString())
            addQueryParameter("update_version_code", VERSION_CODE.toString())
            addQueryParameter("resolution", resolution)
            addQueryParameter("dpi", dpi)
            addQueryParameter("device_type", model)
            addQueryParameter("device_brand", brand)
            addQueryParameter("language", "zh")
            addQueryParameter("os_api", sdk.toString())
            addQueryParameter("os_version", release)
            addQueryParameter("ac", "wifi")
        }.build()

        val request = Request.Builder().url(url).header("User-Agent", UA)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val text = execute(request, "设备注册")
        val out = JSONObject(text)
        val did = out.optString("device_id_str").ifBlank { out.optString("device_id") }
        val iid = out.optString("install_id")
        if (did.isBlank() || did == "0") throw IllegalStateException("设备注册失败：${text.take(120)}")
        return did to iid
    }

    private fun fetchToken(deviceId: String, cdid: String): String {
        val now = System.currentTimeMillis()
        val body = "body=null"
        val stub = md5Upper(body)
        val url = SETTINGS_URL.toHttpUrl().newBuilder().apply {
            addQueryParameter("device_platform", "android")
            addQueryParameter("os", "android")
            addQueryParameter("ssmix", "a")
            addQueryParameter("channel", "official")
            addQueryParameter("aid", AID.toString())
            addQueryParameter("app_name", "oime")
            addQueryParameter("version_code", VERSION_CODE.toString())
            addQueryParameter("version_name", VERSION_NAME)
            addQueryParameter("device_id", deviceId)
            addQueryParameter("cdid", cdid)
            addQueryParameter("_rticket", now.toString())
        }.build()
        val request = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("x-ss-stub", stub)
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        val text = execute(request, "取 token")
        val key = JSONObject(text)
            .optJSONObject("data")?.optJSONObject("settings")
            ?.optJSONObject("asr_config")?.optString("app_key").orEmpty()
        if (key.isBlank()) throw IllegalStateException("取 token 失败：${text.take(120)}")
        return key
    }

    private fun execute(request: Request, what: String): String {
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("$what HTTP ${resp.code}：${text.take(100)}")
            return text
        }
    }

    private fun md5Upper(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}
