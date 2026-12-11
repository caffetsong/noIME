package com.kingzcheung.xime.webdav

import android.content.Context
import com.kingzcheung.xime.plugin.SecureValueCipher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 内置 WebDAV（坚果云、Nextcloud、群晖、Alist 等）：网盘账号只填这一处，剪贴板跨网络同步
 * （[com.kingzcheung.xime.clipboard.sync.ClipboardRelayChannel]）和备份恢复都用它，默认关（用户 11-25「你都写上了」）。
 * 剪贴板只走加密的跨网络同步一条（11-27）：下面的明文 `clipboard/current.json` 传输（[WebDavClipboardTransport]）
 * 不再出现在界面和同步服务列表里，代码留着。
 *
 * 远端目录 {服务器}/{文件夹}/：
 * - `clipboard/current.json`：剪贴板，和以前的 WebDAV 同步插件、ximed 同一个格式，老用户的文件接着用；
 * - `backups/CyIME备份-*.zip`：和「导出备份」同一个包。
 *
 * 账号只存本机（webdav_sync.xml，不进备份包、不进系统云备份），密码用 Android Keystore 加密后再存（[SecureValueCipher]）。
 */
object WebDav {
    const val ID = "cyime.webdav"
    const val PREFS = "webdav_sync"
    const val KEY_URL = "url"
    const val KEY_USER = "user"
    const val KEY_PASSWORD = "password"
    const val KEY_FOLDER = "folder"
    const val DEFAULT_FOLDER = "NoIME"
    /** 坚果云：账号是登录邮箱，密码要在网页「安全选项 → 第三方应用管理」里生成应用密码。 */
    const val JIANGUOYUN_URL = "https://dav.jianguoyun.com/dav/"

    data class Config(val url: String, val user: String, val password: String, val folder: String = DEFAULT_FOLDER) {
        val configured: Boolean get() = url.startsWith("http://") || url.startsWith("https://")

        /** {服务器}/{文件夹} 下的一个路径（各段分别编码），以 / 结尾的是目录。 */
        fun resolve(relative: String): String = join(url, folder, relative)
    }

    fun config(context: Context): Config = prefs(context).let {
        Config(it.getString(KEY_URL, "").orEmpty().trim(), it.getString(KEY_USER, "").orEmpty().trim(),
            it.getString(KEY_PASSWORD, null)?.takeIf { p -> p.isNotEmpty() }?.let(SecureValueCipher::decrypt).orEmpty(),
            it.getString(KEY_FOLDER, DEFAULT_FOLDER).orEmpty().trim())
    }

    fun save(context: Context, config: Config) {
        prefs(context).edit().putString(KEY_URL, config.url.trim()).putString(KEY_USER, config.user.trim())
            .putString(KEY_PASSWORD, if (config.password.isEmpty()) "" else SecureValueCipher.encrypt(config.password))
            .putString(KEY_FOLDER, config.folder.trim()).apply()
    }

    /** 只看地址，不解密码。 */
    fun isConfigured(context: Context): Boolean =
        prefs(context).getString(KEY_URL, "").orEmpty().trim().let { it.startsWith("http://") || it.startsWith("https://") }

    @Volatile private var transport: WebDavClipboardTransport? = null

    /** 剪贴板同步用的那一个实例（同步引擎按实例认是不是同一个服务）。 */
    fun clipboardTransport(context: Context): WebDavClipboardTransport = transport ?: synchronized(this) {
        transport ?: WebDavClipboardTransport(context).also { transport = it }
    }

    /** 「剪贴板同步」现在用的是不是 WebDAV。 */
    fun syncesClipboard(context: Context): Boolean =
        com.kingzcheung.xime.settings.SettingsPreferences.isClipboardSyncEnabled(context) &&
            com.kingzcheung.xime.settings.SettingsPreferences.getClipboardSyncPluginId(context) == ID

    /** 开关剪贴板同步走 WebDAV；关的时候只关自己，不替用户打开电脑同步。 */
    fun setSyncClipboard(context: Context, on: Boolean) {
        if (on) {
            com.kingzcheung.xime.settings.SettingsPreferences.setClipboardSyncPluginId(context, ID)
            com.kingzcheung.xime.settings.SettingsPreferences.setClipboardSyncEnabled(context, true)
        } else if (com.kingzcheung.xime.settings.SettingsPreferences.getClipboardSyncPluginId(context) == ID) {
            com.kingzcheung.xime.settings.SettingsPreferences.setClipboardSyncEnabled(context, false)
            com.kingzcheung.xime.settings.SettingsPreferences.setClipboardSyncPluginId(context, "")
        }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 服务器地址 + 文件夹 + 相对路径；文件夹、文件名按段编码（中文文件名、空格都能用）。 */
    internal fun join(base: String, folder: String, relative: String): String {
        val root = base.trim().trimEnd('/')
        val segments = (folder.split('/') + relative.split('/')).filter { it.isNotBlank() }
        val directory = relative.isEmpty() || relative.endsWith("/")
        return root + segments.joinToString("") { "/" + encodeSegment(it) } + if (directory) "/" else ""
    }

    internal fun encodeSegment(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
}

/** 一次 WebDAV 请求的结果。 */
internal class DavResponse(val status: Int, val body: ByteArray, val etag: String?) {
    val ok: Boolean get() = status in 200..299
    val text: String get() = body.toString(Charsets.UTF_8)
}

/** 服务器拒绝或连不上时给用户看的话。 */
internal class DavException(message: String, val status: Int = 0) : Exception(message)

/** 用户能看懂的失败原因（坚果云限流、密码错这些最常见）。 */
internal fun davStatusMessage(status: Int): String = when (status) {
    401 -> "账号或密码不对（坚果云要用「第三方应用管理」里生成的应用密码，不是登录密码）"
    403 -> "无权访问此文件夹（HTTP 403）"
    404 -> "找不到指定地址，请检查服务器地址（HTTP 404）"
    405 -> "服务器不支持此操作，请确认所填地址为 WebDAV 地址（HTTP 405）"
    409 -> "服务器上的文件夹建不了（HTTP 409）"
    412 -> "网盘已有同名备份，请稍后重试"
    413 -> "文件太大，服务器不收（HTTP 413）"
    507 -> "网盘空间满了（HTTP 507）"
    503 -> "服务器限流：请求太频繁，坚果云免费版每 30 分钟限 600 次，等几分钟再试（HTTP 503）"
    else -> "服务器返回 HTTP $status"
}

internal class WebDavClient(private val config: WebDav.Config, private val http: OkHttpClient = sharedClient) {

    fun request(method: String, url: String, body: ByteArray? = null, contentType: String = "application/octet-stream",
        headers: Map<String, String> = emptyMap(), maxBytes: Int? = null): DavResponse {
        val builder = Request.Builder().url(url)
        if (config.user.isNotEmpty() || config.password.isNotEmpty())
            builder.header("Authorization", okhttp3.Credentials.basic(config.user, config.password, Charsets.UTF_8))
        headers.forEach { (k, v) -> builder.header(k, v) }
        val requestBody = body?.toRequestBody(contentType.toMediaType())
            ?: if (method == "PROPFIND" || method == "MKCOL" || method == "PUT") ByteArray(0).toRequestBody(null) else null
        builder.method(method, requestBody)
        return try {
            http.newCall(builder.build()).execute().use { response ->
                val bytes = if (maxBytes == null) response.body.bytes() else {
                    val source = response.body.source()
                    require(response.body.contentLength() <= maxBytes && !source.request(maxBytes + 1L)) {
                        "跨端备份超过 32 MB"
                    }
                    source.readByteArray()
                }
                DavResponse(response.code, bytes, response.header("ETag"))
            }
        } catch (error: java.io.IOException) {
            throw DavException("连不上服务器：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** 文件夹不存在时逐级建（坚果云等对缺父目录的 PUT 回 409，有的回 404）。 */
    fun ensureFolder(relativeDir: String) {
        val segments = (config.folder.split('/') + relativeDir.split('/')).filter { it.isNotBlank() }
        var current = config.url.trim().trimEnd('/')
        for (segment in segments) {
            current += "/" + WebDav.encodeSegment(segment)
            val status = request("MKCOL", "$current/").status
            // 201 新建；405 已存在；重定向也当已存在。
            if (status !in 200..299 && status != 405 && status !in 301..308) throw DavException(davStatusMessage(status), status)
        }
    }

    /** PUT 一个文件；父目录不在就建好再放一次。 */
    fun put(relative: String, body: ByteArray, contentType: String, createOnly: Boolean = false): DavResponse {
        val url = config.resolve(relative)
        val headers = if (createOnly) mapOf("If-None-Match" to "*") else emptyMap()
        val first = request("PUT", url, body, contentType, headers)
        if (first.ok || (first.status != 409 && first.status != 404)) return first
        ensureFolder(relative.substringBeforeLast('/', ""))
        return request("PUT", url, body, contentType, headers)
    }

    /** 列出目录里的文件（不含目录本身和子目录）。 */
    fun list(relativeDir: String): List<DavEntry> {
        val url = config.resolve(if (relativeDir.endsWith("/")) relativeDir else "$relativeDir/")
        val response = request("PROPFIND", url, PROPFIND_BODY.toByteArray(), "application/xml; charset=utf-8", mapOf("Depth" to "1"))
        if (response.status == 404) return emptyList()
        if (!response.ok) throw DavException(davStatusMessage(response.status), response.status)
        return parsePropfind(response.text).filter { !it.directory }
    }

    /** 连接测试：能列出（或还没有）CyIME 文件夹，账号就对。 */
    fun test(): String? = try {
        if (!config.configured) "先填服务器地址（以 https:// 开头）"
        else {
            val response = request("PROPFIND", config.resolve(""), PROPFIND_BODY.toByteArray(),
                "application/xml; charset=utf-8", mapOf("Depth" to "0"))
            when {
                response.ok || response.status == 404 -> null
                else -> davStatusMessage(response.status)
            }
        }
    } catch (error: DavException) { error.message }

    companion object {
        val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS).followRedirects(true).build()
        }
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop>""" +
            """<d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"""
    }
}

/** PROPFIND 列出的一个条目；[href] 是服务器上的绝对路径（已解码）。 */
internal data class DavEntry(val href: String, val name: String, val size: Long, val modifiedAt: Long, val directory: Boolean)

/** 解析 PROPFIND 207 回复。各家前缀不一样（d:、D:、没有前缀），只认标签本名。 */
internal fun parsePropfind(xml: String): List<DavEntry> {
    fun tag(block: String, name: String): String? =
        Regex("<(?:[A-Za-z0-9]+:)?$name(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9]+:)?$name>", RegexOption.DOT_MATCHES_ALL)
            .find(block)?.groupValues?.get(1)?.trim()
    return Regex("<(?:[A-Za-z0-9]+:)?response(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9]+:)?response>", RegexOption.DOT_MATCHES_ALL)
        .findAll(xml).mapNotNull { match ->
            val block = match.groupValues[1]
            val rawHref = tag(block, "href") ?: return@mapNotNull null
            val href = runCatching { URLDecoder.decode(rawHref.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawHref)
                .replace(Regex("^https?://[^/]+"), "")
            val directory = Regex("<(?:[A-Za-z0-9]+:)?collection\\s*/?>").containsMatchIn(block) || href.endsWith("/")
            val modified = tag(block, "getlastmodified")?.let { text ->
                runCatching {
                    java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse(text)?.time
                }.getOrNull()
            } ?: 0L
            DavEntry(href, href.trimEnd('/').substringAfterLast('/'), tag(block, "getcontentlength")?.toLongOrNull() ?: -1L,
                modified, directory)
        }.toList()
}
