package com.kingzcheung.xime.webdav

import android.content.Context
import com.kingzcheung.xime.settings.BackupManager
import com.kingzcheung.xime.settings.PortableBackup
import com.kingzcheung.xime.settings.PortableBackupIO
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** WebDAV 上的备份：上传「导出备份」同一个包，列出、下载恢复、删除。都在后台线程调。 */
object WebDavBackup {
    const val DIR = "backups/"
    private const val PREFIX = "NoIME备份-"

    data class Entry(val name: String, val size: Long, val modifiedAt: Long)

    fun fileName(now: Date = Date()): String =
        PREFIX + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(now) + ".zip"

    /** 上传一份新备份，返回文件名。 */
    fun upload(context: Context, includePersonal: Boolean, includeClipboardHistory: Boolean): String {
        val bytes = BackupManager.archiveBytes(context, includePersonal, includeClipboardHistory)
        val name = fileName()
        val response = WebDavClient(WebDav.config(context)).put(DIR + name, bytes, "application/zip")
        if (!response.ok) throw DavException(davStatusMessage(response.status), response.status)
        return name
    }

    internal fun portableName(now: Date = Date()): String =
        "NoIME-Android-" + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(now) + ".json"

    internal suspend fun uploadPortable(context: Context, includePersonal: Boolean): String {
        val config = WebDav.config(context)
        val export = PortableBackupIO.build(context, includePersonal)
        return uploadPortable(config, export)
    }

    internal fun uploadPortable(config: WebDav.Config, export: PortableBackupIO.Export): String {
        val name = portableName()
        val response = WebDavClient(config).put(DIR + name, export.bytes, "application/json", createOnly = true)
        if (!response.ok) throw DavException(davStatusMessage(response.status), response.status)
        return export.message("已上传「$name」")
    }

    internal fun downloadPortable(config: WebDav.Config, name: String): PortableBackup.Plan {
        require(name.endsWith(".json", true) && name.none { it == '/' || it == '\\' || it.isISOControl() })
        val response = WebDavClient(config).request("GET", config.resolve(DIR + name), maxBytes = PortableBackup.MAX_BYTES)
        if (!response.ok) throw DavException(davStatusMessage(response.status), response.status)
        return PortableBackup.decode(response.body.decodeToString(throwOnInvalidSequence = true))
    }

    /** 远端的备份，新的在前。 */
    fun list(context: Context): List<Entry> = list(WebDav.config(context))

    internal fun list(config: WebDav.Config): List<Entry> = WebDavClient(config).list(DIR)
        .filter { it.name.endsWith(".zip", ignoreCase = true) || it.name.endsWith(".json", ignoreCase = true) }
        .map { Entry(it.name, it.size, it.modifiedAt) }
        .sortedWith(compareByDescending<Entry> { it.modifiedAt }.thenByDescending { it.name })

    /** 下载一份备份，校验是 CyIME 备份后交给 [BackupManager.importBackup]。 */
    fun download(context: Context, name: String): ByteArray {
        val config = WebDav.config(context)
        val response = WebDavClient(config).request("GET", config.resolve(DIR + name))
        if (!response.ok) throw DavException(davStatusMessage(response.status), response.status)
        return BackupManager.checkDownloadedBackup(response.body)
    }

    fun delete(context: Context, name: String) {
        val config = WebDav.config(context)
        val status = WebDavClient(config).request("DELETE", config.resolve(DIR + name)).status
        if (status !in 200..299 && status != 404) throw DavException(davStatusMessage(status), status)
    }
}
