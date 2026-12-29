package com.kingzcheung.xime.clipboard.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 用户自己网盘（WebDAV，比如坚果云）上的中转文件夹 <地址>/CyIME-Sync/<组>/clip/。
 * 只允许 https（测试用的本机地址除外）；账号密码只放在请求头里，不写日志。
 */
class WebDavRelayStore(
    root: String,
    groupId: String,
    user: String,
    password: String,
    private val client: OkHttpClient = defaultClient,
) : RelayStore {
    private val folder: HttpUrl
    private val authorization = Credentials.basic(user, password, Charsets.UTF_8)

    init {
        val base = root.trim().let { if (it.endsWith('/')) it else "$it/" }.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("请填网盘的 WebDAV 地址，以 https:// 开头。")
        if (!base.isHttps && base.host != "127.0.0.1" && base.host != "localhost")
            throw IllegalArgumentException("请填网盘的 WebDAV 地址，以 https:// 开头。")
        val group = UUID.fromString(groupId).toString()
        folder = base.newBuilder().addPathSegment("CyIME-Sync").addPathSegment(group).addPathSegment("clip").addPathSegment("").build()
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Authorization", authorization)

    private fun file(deviceId: String): HttpUrl =
        folder.newBuilder().setPathSegment(folder.pathSize - 1, UUID.fromString(deviceId).toString() + ".cyr").build()

    private fun blobFile(blobName: String): HttpUrl {
        require(RelayItem.validBlobName(blobName)) { "invalid blob name" }
        return folder.newBuilder().setPathSegment(folder.pathSize - 1, blobName).build()
    }

    private suspend fun <T> call(request: Request, block: (Response) -> T): T = withContext(Dispatchers.IO) {
        try { client.newCall(request).execute().use(block) }
        catch (e: RelayFailure) { throw e }
        catch (e: IOException) { throw RelayFailure("连不上网盘，请检查网络。", 0, e) }
    }

    private fun ensure(response: Response, what: String) {
        if (response.isSuccessful) return
        throw RelayFailure(if (response.code == 401) "网盘账号或密码不对。" else "网盘${what}失败（${response.code}）。", response.code)
    }

    override suspend fun ensureFolder() {
        // CyIME-Sync/、CyIME-Sync/<组>/、CyIME-Sync/<组>/clip/ 逐级建；已存在时 405。
        val levels = listOf(folder.pathSize - 3, folder.pathSize - 2, folder.pathSize - 1).map { keep ->
            val builder = folder.newBuilder()
            for (i in folder.pathSize - 1 downTo keep) builder.removePathSegment(i)
            builder.addPathSegment("").build()
        }
        for (level in levels) call(request(level).method("MKCOL", null).build()) { if (it.code != 405) ensure(it, "建文件夹") }
    }

    override suspend fun put(deviceId: String, file: ByteArray) {
        call(request(file(deviceId)).put(file.toRequestBody(OCTET)).build()) { ensure(it, "上传") }
    }

    override suspend fun list(): List<RelayEntry> {
        val body = PROPFIND_BODY.toRequestBody(XML)
        return call(request(folder).method("PROPFIND", body).header("Depth", "1").build()) { response ->
            if (response.code == 404) return@call emptyList()
            ensure(response, "读取")
            parseRelayList(response.body.string())
        }
    }

    override suspend fun listGroups(): List<String> {
        val top = folder.newBuilder().apply { repeat(3) { removePathSegment(folder.pathSize - 1 - it) } }.addPathSegment("").build()
        val body = GROUPS_BODY.toRequestBody(XML)
        return call(request(top).method("PROPFIND", body).header("Depth", "1").build()) { response ->
            if (response.code == 404) return@call emptyList()
            ensure(response, "读取")
            parseRelayGroups(response.body.string())
        }
    }

    override suspend fun get(deviceId: String): ByteArray? = call(request(file(deviceId)).get().build()) { response ->
        if (response.code == 404) return@call null
        ensure(response, "下载")
        val body = response.body
        if (body.contentLength() > RelayEnvelope.MAX_FILE_BYTES) return@call null
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                if (out.size() + read > RelayEnvelope.MAX_FILE_BYTES) return@call null
                out.write(chunk, 0, read)
            }
        }
        out.toByteArray()
    }

    override suspend fun putBlob(blobName: String, file: ByteArray) {
        call(request(blobFile(blobName)).put(file.toRequestBody(OCTET)).build()) { ensure(it, "上传图片") }
    }

    override suspend fun getBlob(blobName: String): ByteArray? {
        if (!RelayItem.validBlobName(blobName)) return null
        return call(request(blobFile(blobName)).get().build()) { response ->
            if (response.code == 404) return@call null
            ensure(response, "下载图片")
            val body = response.body
            if (body.contentLength() > RelayBlobEnvelope.MAX_BLOB_FILE_BYTES) return@call null
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(32 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    if (out.size() + read > RelayBlobEnvelope.MAX_BLOB_FILE_BYTES) return@call null
                    out.write(chunk, 0, read)
                }
            }
            out.toByteArray()
        }
    }

    override suspend fun deleteBlob(blobName: String) {
        if (!RelayItem.validBlobName(blobName)) return
        call(request(blobFile(blobName)).delete().build()) { if (it.code != 404) ensure(it, "清理旧图片") }
    }

    override suspend fun listDeviceBlobs(deviceId: String): List<String> {
        val body = PROPFIND_ETAG_ONLY.toRequestBody(XML)
        return call(request(folder).method("PROPFIND", body).header("Depth", "1").build()) { response ->
            if (response.code == 404) return@call emptyList()
            ensure(response, "读取")
            parseRelayDeviceBlobs(response.body.string(), deviceId)
        }
    }

    internal val folderUrl: String get() = folder.toString()

    private companion object {
        val OCTET = "application/octet-stream".toMediaType()
        val XML = "application/xml; charset=utf-8".toMediaType()
        const val GROUPS_BODY = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>"
        const val PROPFIND_BODY = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:getetag/><d:getlastmodified/><d:getcontentlength/></d:prop></d:propfind>"
        const val PROPFIND_ETAG_ONLY = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:getetag/></d:prop></d:propfind>"
        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder().addInterceptor(com.kingzcheung.xime.util.networkPermissionGuard)
                .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
        }
    }
}
