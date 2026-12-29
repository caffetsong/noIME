package com.kingzcheung.xime.settings

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.plugin.core.model.PluginSource
import com.kingzcheung.xime.plugin.core.model.Publisher
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.plugin.core.runtime.installer.InstallerManager
import com.kingzcheung.xime.settings.KeysConfigHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** 下载校验状态：null=未提供sha256, true=校验通过, false=校验不通过。 */
typealias Sha256Status = Boolean?

/** 安装结果（带失败原因 + 未解决依赖 + sha256 校验状态）。 */
data class InstallResult(
    val success: Boolean,
    val unresolvedDeps: List<String> = emptyList(),
    val failureReason: String? = null,
    /** null=未提供sha256, true=校验通过, false=校验不通过 */
    val sha256Status: Sha256Status = null,
)

/** 方案列表拉取结果（含命中的来源主机名，供 UI 显示「从哪个端点拉的」）。 */
data class SchemesFetch(
    val schemes: List<MarketSchemeItem>,
    val source: String,
    val updatedAt: String = "",
)

/**
 * 方案市场数据源：从镜像基址的 rimes/index.yaml（扁平索引，schemas 内联所有 MarketScheme）
 * 获取方案列表，按版本 sha256 下载；安装后用 [RimeDependencyResolver] 补齐编译依赖。
 * 网络/Android 依赖集中在此层；解析/版本/兼容性逻辑在 [XimeIndexParser] 纯函数里。
 *
 * 端点列表通过 [xime.yaml] 的 `xime_index.base_urls` 配置，用户可自定义镜像列表。
 */
object XimeIndexSource {
    private const val TAG = "XimeIndexSource"
    private val defaultBaseUrls = CYIME_STORE_BASE_URLS

    private var baseUrls: List<String> = defaultBaseUrls
    private var mirrors: List<String> = buildMirrors(defaultBaseUrls)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val DownloadItem.fileName: String
        get() = url.substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: "file.${url.substringAfterLast('.').takeIf { it.length in 1..6 } ?: "bin"}"

    private val DownloadItem.sizeBytes: Long
        get() = size?.removeSuffix(" MB")?.trim()?.toDoubleOrNull()
            ?.let { (it * 1024.0 * 1024.0).toLong() } ?: 0L

    private fun buildMirrors(userUrls: List<String>): List<String> = userUrls

    private fun ensureConfigured(context: Context) {
        val cfg = KeysConfigHelper.loadXimeIndexConfig(context)
        if (cfg.baseUrls != baseUrls) {
            baseUrls = cfg.baseUrls
            mirrors = buildMirrors(baseUrls)
        }
    }

    /** 镜像 base → 展示用主机名（如 index.ximei.me / fastly.jsdelivr.net）。 */
    private fun hostOf(base: String): String =
        base.substringAfter("://").substringBefore("/")

    /** 跟随索引跳转：根 → 子 → 逐方案（并行、部分失败容忍）。逐个镜像尝试直到获取到方案。 */
    suspend fun fetchSchemes(context: Context, appVersion: String): Result<SchemesFetch> =
        withContext(Dispatchers.IO) {
            ensureConfigured(context)
            try {
                // 遍历所有镜像（国内先魔搭、海外先 GitHub），第一个成功获取到方案的返回
                for (base in StoreMirrors.orderedBases(context, mirrors)) {
                    val result = tryFetchFromBase(base, appVersion)
                    if (result != null) return@withContext Result.success(result)
                }
                // 全部镜像都失败
                Result.success(SchemesFetch(
                    CuratedRimeSchemes.merge(emptyList()).map { XimeIndexParser.toItem(it, appVersion) },
                    "NoIME 内置目录(远程索引暂不可用)",
                ))
            } catch (e: CancellationException) {
                // 取消不是失败：吞掉它会让调用方以为「索引不可用」而拿内置目录顶上。
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "fetchSchemes failed", e)
                Result.failure(e)
            }
        }

    /**
     * 尝试从一个镜像基址获取方案列表。
     * 新索引格式：直接抓取 rimes/index.yaml，其中 schemas 已内联所有 MarketScheme。
     */
    private suspend fun tryFetchFromBase(base: String, appVersion: String): SchemesFetch? {
        val repoPath = "rimes/index.yaml"
        val host = hostOf(base)
        try {
            val text = fetchTextSingle(base, repoPath) ?: return null
            val direct = XimeIndexParser.parseDirectIndex(text)
            val schemes = CuratedRimeSchemes.merge(direct.schemas)
                .map { XimeIndexParser.toItem(it, appVersion) }
            Log.i(TAG, "tryFetchFromBase $host: 获取到 ${schemes.size} 个方案(扁平索引)")

            if (schemes.isEmpty()) {
                Log.w(TAG, "tryFetchFromBase $host: 0 个方案，尝试下一个镜像")
                return null
            }
            return SchemesFetch(schemes, host, direct.updatedAt)
        } catch (e: CancellationException) {
            // 取消不是「这条镜像不成」：吞掉它会继续试下一条，而下一次挂起照样抛。
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "tryFetchFromBase $host failed: ${e.message}")
            return null
        }
    }

    /** 从镜像基址获取文件内容，失败返回 null。 */
    private suspend fun fetchTextSingle(base: String, repoPath: String): String? {
        val (text, error) = fetchTextWithReason(base, repoPath)
        if (text == null) Log.w(TAG, "fetchTextSingle $base$repoPath failed: $error")
        return text
    }

    /**
     * 取文件内容，同时把失败原因回给调用方：拉目录失败要给用户看原因，不能只写日志。
     *
     * 用 enqueue 而不是阻塞的 execute：协程被取消时要把底层请求一起掐掉。
     * 只取消协程、放任阻塞的请求跑，它会一直占到读超时才结束，取消就等于没做——
     * 同源多线路并行之后，「其余线路取消」全靠这一点才真的省下时间。
     */
    private suspend fun fetchTextWithReason(base: String, repoPath: String): Pair<String?, String?> {
        val url = base + repoPath
        val call = client.newCall(Request.Builder().url(url).build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    // 取消引起的失败不用回调：协程那头已经走了。
                    if (call.isCanceled()) return
                    Log.w(TAG, "fetchTextWithReason $url failed: ${e.message}")
                    if (cont.isActive) cont.resume(null to (e.message ?: e.javaClass.simpleName))
                }

                override fun onResponse(call: Call, response: Response) {
                    val pair: Pair<String?, String?> = response.use { resp ->
                        if (!resp.isSuccessful) {
                            null to "HTTP ${resp.code}"
                        } else {
                            val text = resp.body?.string()?.takeIf { it.isNotBlank() }
                            if (text != null) text to null
                            else null to "服务器返回了空目录（HTTP ${resp.code}）"
                        }
                    }
                    if (cont.isActive) cont.resume(pair)
                }
            })
        }
    }

    /**
     * 已经内置或已并入别的插件、市场不再列出的插件（11-03 瘦身）。线上旧索引还没更新时也照样隐藏；
     * 已装的照常能用，在「插件」页卸载。
     */
    internal val RETIRED_PLUGIN_IDS = setOf(
        "online_asr", "typing_stats", "ai_translate", "ai_write", "kaomoji", "meme_bunny", "quick_send_demo",
        "funasr_asr", "tencent_asr", "volc_asr", "webdav_backup", "webdav_clipboard_sync", "ximed_sync",
        // 日语是语言，不是插件（12-14）：开关只在「语言与方案」，词库在「模型 › 语言」。已装的启动时收掉（JapanesePlugin.retireOnce）。
        "japanese",
    ).mapTo(HashSet()) { "com.kingzcheung.xime.plugin.$it" }

    /** 已下架的插件；老包的 manifest 里也有只写短 id（如 ai_translate）的。 */
    internal fun isRetiredPlugin(pluginId: String): Boolean =
        pluginId in RETIRED_PLUGIN_IDS || "com.kingzcheung.xime.plugin.$pluginId" in RETIRED_PLUGIN_IDS

    /**
     * 键盘菜单里能不能自动放这个插件的按钮。已下架的不放：以前开过的 AI 翻译在 11-03 又自己冒进菜单，
     * 和 AI 改写里的翻译重复。用户自己拖进工具栏或菜单的照旧留着。
     */
    internal fun mayAutoPlaceButtons(pluginId: String): Boolean = pluginId !in RETIRED_PLUGIN_IDS

    /**
     * 线上目录补上安装包自带的插件：线上没有的整条补上；随包版本更新时用随包那条，线上独有的旧版本留在后面。
     * 国内先读魔搭，魔搭目录没同步时翻译、字幕这些随包插件照样能在市场里找到、离线装上（11-09）。
     */
    internal fun withBundledPlugins(remote: PluginsDirectIndex, bundled: PluginsDirectIndex): PluginsDirectIndex {
        val byId = remote.plugins.associateBy { it.id }
        val merged = remote.plugins.map { online ->
            val local = bundled.plugins.find { it.id == online.id } ?: return@map online
            if (com.kingzcheung.xime.plugin.core.util.VersionUtil.compare(local.currentVersion, online.currentVersion) <= 0) online
            else local.copy(versions = local.versions + online.versions.filter { v -> local.versions.none { it.version == v.version } })
        }
        return remote.copy(plugins = merged + bundled.plugins.filter { it.id !in byId })
    }

    /**
     * 装着的随包插件比安装包里带的旧：用包里那份升级，不联网。以前要自己去插件市场点更新，
     * 新版翻译栏的语言选择装了新安装包也看不到（11-15）。开关、设置照旧（和市场里点更新一样）。
     */
    internal suspend fun updateBundledPlugins(context: Context) = withContext(Dispatchers.IO) {
        val installed = PluginManager.getAllInstallPlugins()
        val bundled = runCatching { bundledPlugins(context) }.getOrNull() ?: return@withContext
        for (entry in bundled.plugins) {
            val have = installed.find { it.id == entry.id } ?: continue
            if (!bundledIsNewer(have.version, entry.currentVersion)) continue
            val version = entry.resolvedVersion() ?: continue
            runCatching { installMarketPlugin(context, entry.id, version) }
                .onFailure { Log.w("XimeIndexSource", "随包插件 ${entry.id} 升级失败", it) }
        }
    }

    internal fun bundledIsNewer(installed: String, bundled: String): Boolean =
        com.kingzcheung.xime.plugin.core.util.VersionUtil.compare(installed, bundled) < 0

    private fun bundledPackageExists(context: Context, file: String): Boolean =
        runCatching { context.assets.list("plugin-market/packages")?.contains(file) == true }.getOrDefault(false)

    internal fun bundledPlugins(context: Context): PluginsDirectIndex =
        context.assets.open("plugin-market/index.yaml").bufferedReader().use {
            XimeIndexParser.parsePluginsDirectIndex(it.readText())
        }

    /**
     * 拉一个源的目录：同一个源的多条基址同时试，谁先拿到内容算这个源的，其余立刻取消。
     *
     * 三点需要说清：
     * 1. 线路之间是同一份目录的不同通道，任意一条成功就算这个源成功，不比对内容——先到的那份就是它；
     * 2. 全部失败才返回失败，原因按线路的配置顺序汇总（`主机：原因；主机：原因`）。不按谁先失败取「最后一条」：
     *    并发完成顺序每次都不一样，同一份网络状况会因此显示成不同的原因，用户看着像换了个毛病；
     * 3. 成功之后要能马上收工，所以取文本那一步是可取消的——只取消协程、放任请求跑，
     *    每条线路还得各自等满读超时才停，并行省下的时间又还回去了。
     *
     * 各源之间相互独立：一个源超时、404、格式坏，只把原因记在它自己的结果里，不影响其他源；
     * 所以这里不往外抛异常，也不把任何源换成内置目录顶替——官方源失败时随包目录仍由上层并进官方分组。
     * 源与源之间的并行由调用方负责（每个源一个协程），这里只管一个源内部的几条线路。
     */
    internal suspend fun sourceCatalog(context: Context, source: PluginSourceEntry): SourceCatalogResult =
        withContext(Dispatchers.IO) {
            if (source.baseUrls.isEmpty()) return@withContext source.failure("未配置地址")
            val bases = StoreMirrors.orderedBases(context, source.baseUrls)
            if (bases.isEmpty()) return@withContext source.failure("没取到目录")
            coroutineScope {
                // 容量等于线路数：每条线路都能把结果放下就走，不会因为暂时没人来收而挂在这里。
                val arrivals = Channel<LineAttempt>(bases.size)
                val running = bases.mapIndexed { position, base ->
                    launch { arrivals.trySend(tryCatalogLine(position, base)) }
                }
                val misses = arrayOfNulls<LineAttempt.Missed>(bases.size)
                var winner: LineAttempt.Fetched? = null
                var arrived = 0
                while (winner == null && arrived < bases.size) {
                    when (val attempt = arrivals.receive()) {
                        is LineAttempt.Fetched -> winner = attempt
                        is LineAttempt.Missed -> misses[attempt.position] = attempt
                    }
                    arrived++
                }
                val hit = winner
                if (hit == null) {
                    val reason = misses.mapNotNull { it?.let { miss -> "${miss.host}：${miss.reason}" } }
                        .joinToString("；")
                    source.failure(reason.ifBlank { "没取到目录" })
                } else {
                    // 其余线路把在跑的请求就地掐掉，不让它们占着线程和连接等到超时。
                    running.forEach { it.cancel() }
                    Log.i(TAG, "sourceCatalog ${source.id}: ${hit.host} 取到 ${hit.plugins.size} 个插件")
                    SourceCatalogResult(
                        sourceId = source.id,
                        sourceName = source.name,
                        official = source.official,
                        plugins = hit.plugins,
                        endpoint = hit.host,
                    )
                }
            }
        }

    /** 一条线路的结果：拿到目录，或一句失败原因。[position] 用来按配置顺序把原因排回去。 */
    private sealed interface LineAttempt {
        val position: Int
        val host: String

        class Fetched(
            override val position: Int,
            override val host: String,
            val plugins: List<MarketPlugin>,
        ) : LineAttempt

        class Missed(
            override val position: Int,
            override val host: String,
            val reason: String,
        ) : LineAttempt
    }

    /** 试一条线路：取目录文本、解析、判空。任何一步不成都不抛，回一句给调用方汇总。 */
    private suspend fun tryCatalogLine(position: Int, base: String): LineAttempt {
        val host = hostOf(base)
        val (text, error) = fetchTextWithReason(base, "plugins/index.yaml")
        if (text == null) return LineAttempt.Missed(position, host, error ?: "拉取失败")
        // 格式坏与网络失败一样，只算这条线路不成：解析不了的内容换不来目录，得看别条线路。
        val index = runCatching { XimeIndexParser.parsePluginsDirectIndex(text) }.getOrNull()
            ?: return LineAttempt.Missed(position, host, "目录格式不对")
        if (index.plugins.isEmpty()) return LineAttempt.Missed(position, host, "目录是空的")
        return LineAttempt.Fetched(position, host, index.plugins)
    }

    private fun PluginSourceEntry.failure(reason: String): SourceCatalogResult = SourceCatalogResult(
        sourceId = id,
        sourceName = name,
        official = official,
        failureReason = reason,
    )

    /**
     * 安装随包或官方目录里的插件（字幕、日语两个调用点走这里）。
     *
     * 出版方固定为官方：这些包要么在安装包里带着，要么来自官方目录，不经过第三方源；
     * 调用点因此不必认识某个具体的源对象。
     */
    internal suspend fun installMarketPlugin(context: Context, pluginId: String, version: PluginVersion) =
        installMarketPlugin(context, pluginId, version, Publisher.OFFICIAL)

    /**
     * 市场安装入口：装的是「这个源的这一条目录项」。
     *
     * 先做归属校验（[checkPluginOwnership]）：只能装它从那个源拿到的标识与版本，
     * 拿第三方源去装官方目录里的包（或反过来）在下载之前就被拒绝。
     * 出版方跟着源走（[publisherOf]），装完的信任等级由安装器按出版方判定，不再看安装通道。
     */
    internal suspend fun installMarketPlugin(
        context: Context,
        source: PluginSourceEntry,
        entry: MergedPlugin,
        version: PluginVersion,
    ) = withContext(Dispatchers.IO) {
        checkPluginOwnership(source, entry, version)?.let { throw IOException(it) }
        // 用目录里登记的那一份版本对象去装：调用方给的版本号只当匹配条件，不能拿它换掉下载地址。
        val declared = entry.plugin.versions.first { it.version == version.version }
        installMarketPlugin(context, entry.plugin.id, declared, publisherOf(source))
    }

    /** 真正干活的那一层：[publisher] 决定装出来的插件算谁出的，也决定包走哪几条下载线路。 */
    private suspend fun installMarketPlugin(
        context: Context,
        pluginId: String,
        version: PluginVersion,
        publisher: Publisher,
    ) =
        withContext(Dispatchers.IO) {
            val tmp = File.createTempFile("market-", ".xipk", context.cacheDir)
            val firstInstall = PluginManager.getAllInstallPlugins().none { it.id == pluginId }
            try {
                val copies = version.downloadUrls
                // 随包的包属于官方：第三方源不拿安装包里的文件顶替它自己的包。
                val bundled = if (publisher == Publisher.OFFICIAL) {
                    bundledPlugins(context).plugins.find { it.id == pluginId }
                        ?.versions?.find { it.version == version.version }?.downloadUrls.orEmpty()
                } else {
                    emptyList()
                }
                var failure = "没有可校验的下载地址"
                val verified = copies.any { copy ->
                    val hash = copy.sha256?.takeIf { it.isNotBlank() } ?: version.sha256
                    // 没有校验值就拒绝（失败文案沿用原有的「没有可校验的下载地址」），
                    // 不降级成「不校验也装」：下载可执行的插件包，那是把安装过程交给中间人。
                    if (!hash.matches(Regex("[a-fA-F0-9]{64}"))) return@any false
                    try {
                        // 安装包只带各插件当前版本（G9b）：目录里有、包里没有的旧版本照常下载。
                        val local = bundled.find { it.sha256.equals(hash, ignoreCase = true) }
                            ?.takeIf { bundledPackageExists(context, it.url.substringAfterLast('/')) }
                        if (local != null) {
                            val file = local.url.substringAfterLast('/')
                            context.assets.open("plugin-market/packages/$file").use { copyPlugin(it, tmp, hash) }
                        } else {
                            // 官方包的几条线路（国内魔搭、jsDelivr、GitHub）按地区排好，逐条试到校验通过为止。
                            // 第三方源的包只走原地址与由它换写出来的 jsDelivr：魔搭转存里没有它们的文件，
                            // 那条线路只会先白等一次超时。
                            val candidates = if (publisher == Publisher.OFFICIAL) {
                                StoreMirrors.fileCandidates(context, copy.url, hash)
                            } else {
                                StoreMirrors.thirdPartyFileCandidates(context, copy.url, hash)
                            }
                            var lastError: Exception? = null
                            val downloaded = candidates.any { url ->
                                try {
                                    val request = Request.Builder().url(url).build()
                                    require(request.url.isHttps) { "插件包需要 HTTPS 下载地址" }
                                    client.newCall(request).execute().use { response ->
                                        check(response.isSuccessful) { "下载失败(HTTP ${response.code})" }
                                        val body = response.body ?: throw IOException("下载内容为空")
                                        body.byteStream().use { copyPlugin(it, tmp, hash) }
                                    }
                                    true
                                } catch (e: Exception) {
                                    lastError = e
                                    false
                                }
                            }
                            if (!downloaded) throw lastError ?: IOException("下载失败")
                        }
                        true
                    } catch (e: Exception) {
                        failure = e.message ?: "下载失败"
                        false
                    }
                }
                check(verified) { failure }
                val result = PluginManager.installerManager.installPlugin(
                    tmp, forceOverwrite = true, source = PluginSource.REMOTE,
                    expectedId = pluginId, expectedVersion = version.version,
                    // 出版方写进注册表：第三方源的包装出来就是第三方，不靠安装通道猜。
                    publisher = publisher,
                )
                if (result is InstallerManager.InstallResult.Failure) throw IOException(result.reason)
                PluginManager.reloadIfRunning(pluginId)
                // 从自己的市场第一次装：直接启用，按钮放进键盘菜单，装完就能用（用户 2026-11-02「下载了怎么用」）。
                // 更新不改用户的开关；停用着的等打开开关时再放按钮。
                // 只管工具类（键盘菜单里有按钮的）；语音等单选类仍在各自的设置页里选用。
                // 以前装过但从没拨过开关的（旧版市场装完默认停用）也算，再装一次就能用；拨过的不动。
                // 第三方源的包走同一段：安装通道都是 REMOTE，装完的行为与官方包一致，不另造一套。
                val neverChosen = !com.kingzcheung.xime.plugin.core.config.PluginEnablementStore.hasChoice(context, pluginId)
                if ((firstInstall || neverChosen) && PluginManager.getAllInstallPlugins().find { it.id == pluginId }?.type == "tool") {
                    SettingsPreferences.setPluginEnabled(context, pluginId, true)
                    PluginManager.launchPlugin(pluginId)
                }
                PluginManager.getAllInstallPlugins().find { it.id == pluginId }
                    ?.takeIf { SettingsPreferences.isPluginEnabled(context, it.id) }
                    ?.let { info -> SettingsPreferences.placeNewPluginButtons(context, info.toolbarButtons.map { it.id }) }
            } finally {
                tmp.delete()
            }
        }

    private fun copyPlugin(input: InputStream, file: File, expectedHash: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        file.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= InstallerManager.MAX_ARCHIVE_FILE_BYTES) { "插件包超过大小上限" }
                digest.update(buffer, 0, count)
                output.write(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual.equals(expectedHash, ignoreCase = true)) { "插件包 SHA-256 校验失败" }
    }

    /**
     * 下载一个方案到 market 目录（仅下载，不解压）。
     * 遍历所有 downloadUrl（如主包 + 语言模型等），逐一下载到 market/{schemeId}/。
     */
    suspend fun downloadScheme(
        context: Context,
        scheme: MarketScheme,
        version: String? = null,
        onDownloadProgress: (Long, Long) -> Unit = { _, _ -> },
    ): InstallResult = withContext(Dispatchers.IO) {
        val v = if (version != null) {
            scheme.versions.firstOrNull { it.version == version }
        } else {
            scheme.resolvedVersion()
        } ?: return@withContext InstallResult(false, failureReason = "无可用版本")
        if (v.downloadUrls.isEmpty() || v.downloadUrls.all { it.url.isBlank() }) {
            return@withContext InstallResult(false, failureReason = "缺少下载地址")
        }

        val items = v.downloadUrls.filter { it.url.isNotBlank() }
        val totalBytesAll = items.sumOf { it.sizeBytes }
        var accumulatedBytes = 0L
        var anyVerified = false

        for (dl in items) {
            val sha = dl.sha256?.takeIf { it.isNotBlank() }
            // 带 sha256 的文件按地区换线路（国内先魔搭转存）；文件名始终取原地址的，安装时按名字找。
            var result = SchemaManager.DownloadResult(false)
            for (url in StoreMirrors.fileCandidates(context, dl.url, sha)) {
                result = SchemaManager.downloadToMarket(
                    context, url, scheme.id, dl.fileName, sha,
                    onProgress = { read, _ ->
                        val overall = accumulatedBytes + read
                        if (totalBytesAll > 0) onDownloadProgress(overall, totalBytesAll)
                    },
                )
                if (result.success) break
            }
            accumulatedBytes += dl.sizeBytes
            if (!result.success) {
                val schemeDir = SchemaManager.getMarketDir(context, scheme.id)
                if (schemeDir.exists()) schemeDir.deleteRecursively()
                val reason = if (result.sha256Verified == false)
                    "文件校验失败(sha256 不匹配)，文件可能不完整" else "下载失败"
                return@withContext InstallResult(
                    false, failureReason = reason, sha256Status = result.sha256Verified
                )
            } else if (result.sha256Verified == true) {
                anyVerified = true
            }
        }
        InstallResult(success = true, sha256Status = if (anyVerified) true else null)
    }

    /**
     * 从 market 目录安装已下载的方案到 rime 目录（解压/复制 + 依赖补齐）。
     * 安装前检测文件冲突（同名且内容不同），发现真正冲突则阻止安装。
     */
    suspend fun installFromMarket(
        context: Context,
        scheme: MarketScheme,
        resolveDepUrl: (String) -> String? = { null },
        switchEnabled: Boolean = true,
    ): InstallResult = withContext(Dispatchers.IO) {
        if (!SchemaManager.isSchemeDownloaded(context, scheme.id)) {
            return@withContext InstallResult(false, failureReason = "压缩包不存在，请先下载")
        }
        SchemaManifestManager.refreshBuiltinManifest(context)
        var result = SchemaManager.installPackageFromMarketDir(
            context = context,
            packageId = scheme.id,
            displayName = scheme.name,
            version = scheme.currentVersion,
            fromMarket = true,
            dependencies = scheme.dependencies,
            resolveDepUrl = resolveDepUrl,
            switchEnabled = switchEnabled,
        )
        // 用户在「扩展 › 方案」或设置向导里主动点获取五笔 86 / 98 等方案时，若本地同名文件只是未经手改的内置文件，
        // 允许直接备份内置层并替换（卸载时由清单原样还原内置层）；用户手改过的本地文件或其它第三方包仍照常拦截。
        if (!result.success && result.conflicts.isNotEmpty() && conflictsOnlyUnmodifiedBuiltin(context, result.conflicts)) {
            result = SchemaManager.installPackageFromMarketDir(
                context = context,
                packageId = scheme.id,
                displayName = scheme.name,
                version = scheme.currentVersion,
                fromMarket = true,
                dependencies = scheme.dependencies,
                resolveDepUrl = resolveDepUrl,
                switchEnabled = switchEnabled,
                replaceConflictingFiles = true,
            )
        }
        if (!result.success) {
            val reason = result.failureReason ?: result.conflicts.joinToString("、") { c ->
                "${c.fileName}(已被 ${c.claimedBy.joinToString("、")} 使用)"
            }
            return@withContext InstallResult(false, failureReason = reason)
        }
        InstallResult(success = true, unresolvedDeps = result.unresolvedDeps)
    }

    private suspend fun conflictsOnlyUnmodifiedBuiltin(
        context: Context,
        conflicts: List<FileConflictInfo>,
    ): Boolean {
        val entries = SchemaManifestManager.loadRegistry(context).optJSONObject("files")
        val rimeDir = SchemaManager.getRimeDir(context)
        return conflicts.all { conflict ->
            conflict.claimedBy == listOf(SchemaManifestManager.BUILTIN_PACKAGE_ID) && (
                SchemaManifestManager.canUpdateBuiltinFile(entries?.optJSONObject(conflict.fileName), conflict.existingSha256) ||
                    SchemaManifestManager.matchesBundledAsset(context, conflict.fileName, File(rimeDir, conflict.fileName))
                )
        }
    }
}
