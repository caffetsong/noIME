package com.kingzcheung.xime.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.model.DownloadMirrors
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    /** [latest] 是 GitHub 上最新的正式版；没有任何正式版时为 null。 */
    data class UpToDate(val latest: String?) : AppUpdateState
    data class Available(val release: AppRelease) : AppUpdateState
    data class Downloading(val release: AppRelease, val downloaded: Long, val total: Long) : AppUpdateState
    data class ReadyToInstall(val release: AppRelease, val file: File) : AppUpdateState
    data class Failed(val message: String, val release: AppRelease?) : AppUpdateState
}

/**
 * 应用内检查更新：查 GitHub Releases（国内先查魔搭上的副本，失败再换另一边），下载同版本类型（轻量版 / 完整版）的安装包，核对哈希和签名后交给系统安装程序。
 * Android 不允许普通应用静默安装，每次都由用户在系统界面里点「安装」。自动检查默认打开（只查不下载），手动关过的保持关。
 */
object AppUpdater {
    private const val TAG = "AppUpdater"
    private const val PREFS = "app_update"
    private const val KEY_AUTO = "auto_check"
    private const val KEY_LAST_CHECK = "last_check_ms"
    /** 用户点了「跳过此版本」的版本；不比它新的版本不在设置首页提示，关于页手动检查照常显示。 */
    private const val KEY_SKIPPED = "skipped_version"
    private const val AUTO_INTERVAL_MS = 24L * 60 * 60 * 1000
    /** 下载前至少留出的余量，免得把存储塞满。 */
    private const val SPACE_MARGIN = 64L * 1024 * 1024

    /**
     * 老人版是单独打的包，换成公开包会丢掉老人版的界面，不给更新入口。
     * 从 F-Droid 装的也不给：更新走商店（[storeManaged]）。
     */
    val supported: Boolean get() = !BuildConfig.ELDER && !storeManaged

    /** 由 F-Droid 一类商店安装，见 [AppUpdateCatalog.isStoreInstaller]；进程启动时由 [init] 读一次。 */
    @Volatile
    var storeManaged: Boolean = false
        private set

    fun init(context: Context) {
        storeManaged = AppUpdateCatalog.isStoreInstaller(installerOf(context))
        _skipped.value = prefs(context).getString(KEY_SKIPPED, null)
    }

    private fun installerOf(context: Context): String? = try {
        val pm = context.packageManager
        if (com.kingzcheung.xime.platform.AndroidPlatform.installSource) pm.getInstallSourceInfo(context.packageName).installingPackageName
        else @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
    } catch (_: Exception) {
        null
    }

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state

    private val _skipped = MutableStateFlow<String?>(null)
    /** 跳过的版本，见 [KEY_SKIPPED]。 */
    val skipped: StateFlow<String?> = _skipped

    fun isSkipped(release: AppRelease, skipped: String? = _skipped.value): Boolean =
        skipped != null && AppUpdateCatalog.compareVersions(release.version, skipped) <= 0

    fun skip(context: Context, version: String) {
        prefs(context).edit().putString(KEY_SKIPPED, version).apply()
        _skipped.value = version
    }

    fun clearSkip(context: Context) {
        if (_skipped.value == null) return
        prefs(context).edit().remove(KEY_SKIPPED).apply()
        _skipped.value = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isAutoCheckEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO, enabled).apply()
        if (enabled) checkIfDue(context)
    }

    /** 打开设置时调用：清掉已经装上的旧安装包；开了自动检查且离上次超过一天才去查。 */
    fun checkIfDue(context: Context) {
        val app = context.applicationContext
        scope.launch { cleanupInstalled(app) }
        if (!supported || !isAutoCheckEnabled(app)) return
        val last = prefs(app).getLong(KEY_LAST_CHECK, 0L)
        val elapsed = System.currentTimeMillis() - last
        if (elapsed in 0 until AUTO_INTERVAL_MS) return
        check(app, manual = false)
    }

    /** 自动检查失败时不打扰，保持原状态；手动检查把失败原因显示出来。 */
    fun check(context: Context, manual: Boolean = true) {
        if (!supported || job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            if (manual) _state.value = AppUpdateState.Checking
            try {
                val latest = fetchLatest(DownloadMirrors.prefersDomestic(app))
                prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                _state.value = when {
                    latest != null && AppUpdateCatalog.isNewer(latest.version, BuildConfig.VERSION_NAME) -> AppUpdateState.Available(latest)
                    else -> AppUpdateState.UpToDate(latest?.version)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "检查更新失败：${e.message}")
                if (manual) _state.value = AppUpdateState.Failed(failureText(e), null)
                else prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            }
        }
    }

    /**
     * 国内先查魔搭，海外先查 GitHub；一边连不上、被限流、没有内容，或者给的不比装着的新（魔搭同步晚了，A81），
     * 就再查另一边，取版本大的。两边都失败才算失败。
     */
    private fun fetchLatest(domestic: Boolean): AppRelease? {
        var firstError: Exception? = null
        var best: Pair<AppRelease, Boolean>? = null
        for (fromModelScope in if (domestic) listOf(true, false) else listOf(false, true)) {
            if (!AppUpdateCatalog.needsOtherSource(best?.first, BuildConfig.VERSION_NAME)) break
            try {
                val latest = fetchFrom(fromModelScope) ?: continue
                best = AppUpdateCatalog.newerOf(best, latest to fromModelScope)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "${if (fromModelScope) "魔搭" else "GitHub"} 查不到更新：${e.message}")
                if (firstError == null) firstError = e
            }
        }
        best?.let { (latest, fromModelScope) ->
            // 作者的设备装的就是公开包（11-24）：自用版也照公开版下载安装，不另走一条路。
            return AppUpdateCatalog.withMirror(latest, fromModelScope)
        }
        firstError?.let { throw it }
        return null
    }

    private fun fetchFrom(fromModelScope: Boolean): AppRelease? {
        val builder = Request.Builder().header("User-Agent", "CyIME/${BuildConfig.VERSION_NAME}")
        if (fromModelScope) builder.url(AppUpdateCatalog.MODELSCOPE_RELEASES)
        else builder.url(AppUpdateCatalog.RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
        client.newCall(builder.build()).execute().use { response ->
            if (!fromModelScope && (response.code == 403 || response.code == 429)) throw IOException("rate-limited")
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return AppUpdateCatalog.latest(response.body.string(), BuildConfig.BUNDLED_MODELS, Build.SUPPORTED_ABIS.toList(),
                current = BuildConfig.VERSION_NAME)
        }
    }

    fun isMeteredNetwork(context: Context): Boolean = try {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        capabilities != null && !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } catch (_: Exception) { false }

    // 缓存目录：不进备份，空间紧张时系统可以清掉，大不了重新下载。
    private fun updatesDir(context: Context) = File(context.cacheDir, "updates")

    /** 下载安装包；断了再点会接着上次的进度下。 */
    fun download(context: Context, release: AppRelease) {
        val asset = release.asset ?: return
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            val dir = updatesDir(app).apply { mkdirs() }
            // 只留这一个版本的文件。
            dir.listFiles()?.filter { it.name != asset.name && it.name != asset.name + ".part" }?.forEach { it.delete() }
            val target = File(dir, asset.name)
            val partial = File(dir, asset.name + ".part")
            try {
                if (!(target.isFile && target.length() == asset.sizeBytes && digestMatches(target, asset.sha256))) {
                    target.delete()
                    val needed = asset.sizeBytes - partial.length().coerceAtMost(asset.sizeBytes) + SPACE_MARGIN
                    if (dir.usableSpace in 0 until needed) throw IOException("ENOSPC")
                    if (asset.sizeBytes > 0 && partial.length() > asset.sizeBytes) partial.delete()
                    fetchVerified(release, asset, partial)
                    if (!partial.renameTo(target)) throw IOException("无法保存安装包")
                }
                verifyApk(app, target)?.let { problem ->
                    target.delete()
                    _state.value = AppUpdateState.Failed(problem, release)
                    return@launch
                }
                _state.value = AppUpdateState.ReadyToInstall(release, target)
            } catch (e: CancellationException) {
                _state.value = AppUpdateState.Available(release)
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "下载更新失败：${e.message}")
                _state.value = AppUpdateState.Failed(failureText(e), release)
            }
        }
    }

    fun cancelDownload() {
        val current = _state.value
        job?.cancel()
        if (current is AppUpdateState.Downloading) _state.value = AppUpdateState.Available(current.release)
    }

    /**
     * 先用 [AppReleaseAsset.url]，下不动或校验不过再换备用线路。两边是同一个文件，换线路时接着已下的部分续传；
     * 没有 sha256 时不换线路，免得拼进别处的内容。
     */
    private suspend fun fetchVerified(release: AppRelease, asset: AppReleaseAsset, partial: File) {
        val urls = listOf(asset.url) + if (asset.sha256.isNullOrBlank()) emptyList() else asset.mirrors
        var firstError: Exception? = null
        for (url in urls) {
            try {
                // 上次已下完但没校验完时不再请求（越界续传会得到 416）。
                if (asset.sizeBytes <= 0 || partial.length() < asset.sizeBytes) fetchApk(release, asset, url, partial)
                if (asset.sizeBytes > 0 && partial.length() != asset.sizeBytes) throw IOException("不完整")
                if (!digestMatches(partial, asset.sha256)) {
                    partial.delete()
                    throw IOException("校验失败")
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                FileLogger.w(TAG, "从 $url 下载失败：${e.message}")
                if (firstError == null) firstError = e
                if (partial.length() > asset.sizeBytes && asset.sizeBytes > 0) partial.delete()
            }
        }
        throw firstError ?: IOException("没有下载地址")
    }

    private suspend fun fetchApk(release: AppRelease, asset: AppReleaseAsset, url: String, partial: File) {
        val offset = if (partial.isFile) partial.length() else 0L
        val builder = Request.Builder().url(url).header("User-Agent", "CyIME/${BuildConfig.VERSION_NAME}")
        if (offset > 0) builder.header("Range", "bytes=$offset-")
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            // 服务器不认续传时从头下。
            val append = offset > 0 && response.code == 206
            var downloaded = if (append) offset else 0L
            val total = asset.sizeBytes.takeIf { it > 0 } ?: (response.body.contentLength().takeIf { it > 0 }?.plus(downloaded) ?: -1L)
            _state.value = AppUpdateState.Downloading(release, downloaded, total)
            var lastReport = 0L
            response.body.byteStream().use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 200) {
                            lastReport = now
                            _state.value = AppUpdateState.Downloading(release, downloaded, total)
                        }
                    }
                }
            }
        }
    }

    private fun digestMatches(file: File, sha256: String?): Boolean {
        if (sha256.isNullOrBlank()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256.lowercase()
    }

    /** 装之前先自己看一遍：是 CyIME、比现在的新、签名一致；否则系统安装程序只会报一句看不懂的冲突。 */
    private fun verifyApk(context: Context, apk: File): String? {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "下载的安装包打不开，请重新下载"
        if (archive.packageName != context.packageName) return "下载的文件不是 NoIME 安装包"
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (archive.longVersionCode <= installed.longVersionCode) return "下载的安装包不比现在装的新，不用更新"
        val newSigners = archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        val oldSigners = installed.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        // 个别系统读不出安装包的签名时交给系统安装程序把关。
        if (!newSigners.isNullOrEmpty() && !oldSigners.isNullOrEmpty() && newSigners != oldSigners) {
            return "安装包的签名和现在装的不一样，不能覆盖安装"
        }
        return null
    }

    /**
     * 交给系统安装程序。还没允许「安装未知应用」时先打开那一页，返回 false；用户允许后回来再点一次。
     */
    fun install(context: Context, file: File): Boolean {
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            _state.value = AppUpdateState.Failed("找不到系统安装程序", (_state.value as? AppUpdateState.ReadyToInstall)?.release)
            false
        }
    }

    /** 装上新版后，下载目录里不比现在新的安装包都删掉。 */
    private fun cleanupInstalled(context: Context) {
        updatesDir(context).listFiles()?.forEach { file ->
            val version = AppUpdateCatalog.versionOfApk(file.name)
            if (version == null || AppUpdateCatalog.compareVersions(version, BuildConfig.VERSION_NAME) <= 0) file.delete()
        }
    }

    private fun failureText(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        val text = chain.mapNotNull { it.message }.joinToString(" ")
        return when {
            chain.any { it is java.net.UnknownHostException || it is java.net.ConnectException ||
                it is java.net.SocketTimeoutException || it is javax.net.ssl.SSLException } ->
                "连不上 GitHub 和魔搭，请检查网络后重试，或点上面的「查看最新版本」在浏览器里下载"
            "rate-limited" in text -> "GitHub 暂时限制了查询次数，过一会儿再试"
            "ENOSPC" in text || "No space left" in text -> "存储空间不够，清理一些空间后重试"
            "校验失败" in text || "不完整" in text -> "下载的安装包不完整，请重试"
            else -> "失败：${chain.firstNotNullOfOrNull { it.message } ?: "未知原因"}"
        }
    }
}
