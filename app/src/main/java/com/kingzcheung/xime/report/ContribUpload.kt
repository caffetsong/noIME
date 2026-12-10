package com.kingzcheung.xime.report

import androidx.annotation.WorkerThread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * 「打错的句子」「问题反馈」共用的上传：和词库、滑行同一个魔搭接收端，靠 `X-CyIME-Format` 区分。
 * App 里不放任何密钥；接收端回 `{"ok":true}` 才算传上了，否则抛异常（页面提示改用分享）。
 */
object ContribUpload {
    /** 贡献接收端（魔搭）。手写贡献已移除，错词与问题反馈仍用同一个接收端。 */
    const val URL = "https://cyletix-cyime-contribute.ms.show/upload"
    const val MAX_BYTES = 2L * 1024 * 1024

    /**
     * 接收端还没加上这两种格式（错字、问题反馈；receiver/ 的 app-typo、app-feedback 没重新部署）：先不显示「上传」，
     * 只留「分享」，免得点了上传才报失败。接收端部署好、实测回 {"ok":true} 后改回 true。
     */
    const val RECEIVER_READY = false

    fun available(): Boolean = RECEIVER_READY && URL.isNotEmpty()

    /** 发一份 gzip 好的内容；返回接收端的回执。 */
    @WorkerThread
    fun post(gz: ByteArray, format: String, writer: String, appVersion: String): JSONObject {
        check(available()) { "还不能上传" }
        check(gz.size <= MAX_BYTES) { "太大了，请少选几段" }
        val request = Request.Builder().url(URL)
            .header("User-Agent", "CyIME/$appVersion")
            .header("X-CyIME-Writer", writer)
            .header("X-CyIME-Format", format)
            .post(gz.toRequestBody("application/gzip".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val receipt = runCatching { JSONObject(response.body.string()) }.getOrNull()
            if (!response.isSuccessful || receipt?.optBoolean("ok") != true || receipt.optInt("count", 0) < 1) {
                throw IllegalStateException(receipt?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: "上传未获确认（${response.code}）")
            }
            return receipt
        }
    }

    fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
