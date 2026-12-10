package com.kingzcheung.xime.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.settings.CachedSourceCatalog
import com.kingzcheung.xime.settings.MarketPluginItem
import com.kingzcheung.xime.settings.MergedPlugin
import com.kingzcheung.xime.settings.PluginMarketCache
import com.kingzcheung.xime.settings.PluginSourceEntry
import com.kingzcheung.xime.settings.PluginSources
import com.kingzcheung.xime.settings.PluginVersion
import com.kingzcheung.xime.settings.PluginsDirectIndex
import com.kingzcheung.xime.settings.SourceCatalogResult
import com.kingzcheung.xime.settings.XimeIndexParser
import com.kingzcheung.xime.settings.XimeIndexSource
import com.kingzcheung.xime.settings.buildMarketCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一个源在列表里的样子：这一源的条目 + 这一源本次拉取的结果。
 *
 * 界面上目前是一张拍平的列表，但按源展示需要的东西都在这里：标识、名字、是否官方、条目、
 * 以及「这一源几条 / 为什么没取到 / 列出来的是不是上次的内容」。
 */
data class PluginMarketSourceGroup(
    val sourceId: String,
    val sourceName: String,
    val official: Boolean,
    val plugins: List<MarketPluginItem> = emptyList(),
    /**
     * 这一源本次拉取失败的原因；null 表示成功。
     * 官方源失败时 [plugins] 仍可能是随包的那几条——随包插件是官方自己的东西，不联网也该看得到。
     * 失败但有缓存时，这里的原因里带一句「看到的是上次的内容」，条目则是缓存里的那些。
     */
    val failureReason: String? = null,
    /** 这一组列出的条目来自本机缓存：要么这次还没取回，要么这次没取到退回了上次的。 */
    val fromCache: Boolean = false,
    /** 这份缓存是什么时候拉到的（毫秒时间戳），没有缓存时 null。 */
    val cachedAt: Long? = null,
) {
    /** 这一源实际列出的条目数（合并之后仍归它名下的那些）。 */
    val count: Int get() = plugins.size
}

/**
 * 插件市场界面状态。
 *
 * [plugins] 与 [source] 是界面一直在用的两个字段：列表拍平成一份、来源给一句概括描述，
 * 所以按源改造之后界面一行都不用动。分组放在 [groups] 里，需要按源分块展示时直接读它。
 */
data class PluginMarketState(
    val plugins: List<MarketPluginItem> = emptyList(),
    val source: String = "",
    val refreshing: Boolean = false,
    val installing: String? = null,
    val message: String? = null,
    val groups: List<PluginMarketSourceGroup> = emptyList(),
)

/** 一个源当前展示什么：结果，以及这份结果是不是上次落盘的、什么时候拉的。 */
private data class ShownSource(
    val result: SourceCatalogResult,
    val fromCache: Boolean = false,
    val cachedAt: Long? = null,
)

class PluginMarketViewModel(app: Application) : AndroidViewModel(app) {
    private val context = app.applicationContext
    private val state = MutableStateFlow(PluginMarketState())
    val uiState = state.asStateFlow()

    /** 本次刷新用的源。安装时要知道条目出自哪个源，这一步需要它的名字与官方性。 */
    private var sources: List<PluginSourceEntry> = emptyList()
    private var sourcesById: Map<String, PluginSourceEntry> = emptyMap()

    /**
     * 按源记「现在展示什么」：缓存铺进来的、这次拉回来的都在这里，界面状态每次都从这份重算。
     *
     * 存成按源一份而不是一张平表，是为了让「一个源的结果到了」只换它自己那一格：
     * 慢源不能把快源已经铺上的条目顶掉，失败的源也不该把别的源一起带走。
     */
    private val shown = LinkedHashMap<String, ShownSource>()

    /** 合并后的条目按标识索引：安装时从这里查「这一条是哪个源的」。 */
    private var entriesById: Map<String, MergedPlugin> = emptyMap()

    /**
     * 上次刷新用的那一份源列表的指纹。
     *
     * 订阅列表可能在别的页面被改过，而条目本身没有变化的通知渠道；
     * 记一份指纹，回到市场页时对一下就知道要不要重拉。null = 还没刷过。
     */
    private var sourceFingerprint: String? = null

    init { refresh() }

    fun refresh() {
        if (state.value.refreshing) return
        state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                val configured = withContext(Dispatchers.IO) { PluginSources.configuredSources(context) }
                sources = configured
                sourcesById = configured.associateBy { it.id }
                sourceFingerprint = fingerprint(configured)
                val bundled = withContext(Dispatchers.IO) {
                    runCatching { XimeIndexSource.bundledPlugins(context) }.getOrNull()
                }
                // 先读缓存铺一遍：进页面时首屏只等一次磁盘读，不等网络。
                // 这条缓存唯一的用处就是这个——不做「多久之内不刷新」那种时间阈值，网络照常每次都拉。
                val cached = withContext(Dispatchers.IO) {
                    PluginMarketCache.prune(context, configured.mapTo(mutableSetOf()) { it.id })
                    configured.mapNotNull { source -> PluginMarketCache.load(context, source.id) }
                        .associateBy { it.sourceId }
                }
                seedFromCache(configured, cached, bundled)
                // 一个源一个协程：谁先回来先换谁，官方那四条线路再慢也不牵连第三方源，
                // 反过来也一样。等全部到齐才把 refreshing 放下，下拉刷新的转圈才对得上真实进度。
                configured.map { source ->
                    launch { onFetched(source, fetchOne(source), cached, bundled) }
                }.joinAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(message = e.message ?: "目录拉取失败") }
            } finally {
                state.update { it.copy(refreshing = false) }
            }
        }
    }

    /** 拉一个源；出意外只算它自己这次没取到，不让异常把别的源的协程一起带走。 */
    private suspend fun fetchOne(source: PluginSourceEntry): SourceCatalogResult =
        try {
            XimeIndexSource.sourceCatalog(context, source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SourceCatalogResult(
                sourceId = source.id,
                sourceName = source.name,
                official = source.official,
                failureReason = e.message ?: "目录拉取失败",
            )
        }

    /**
     * 一个源的结果到了：成功就换掉它自己那份并落盘，失败就退回上次缓存的那份。
     *
     * 只动这一个源：别的源正在显示的（缓存的或这次拉回来的）都不受影响，
     * 所以刷新过程中列表一直有内容，不会先空一下再长出来。
     */
    private suspend fun onFetched(
        source: PluginSourceEntry,
        result: SourceCatalogResult,
        cached: Map<String, CachedSourceCatalog>,
        bundled: PluginsDirectIndex?,
    ) {
        val reason = result.failureReason
        if (reason == null) {
            val fetchedAt = System.currentTimeMillis()
            withContext(Dispatchers.IO) { PluginMarketCache.save(context, source.id, result.plugins, fetchedAt) }
            shown[source.id] = ShownSource(result)
        } else {
            val last = cached[source.id]
            // 手上已经在显示的那份也算旧内容：缓存没写成功（磁盘问题）或刚被删时，
            // 不该把列表里现有的条目换成一句「没取到」。
            val kept = last?.plugins?.takeIf { it.isNotEmpty() }
                ?: shown[source.id]?.result?.plugins.orEmpty()
            shown[source.id] = if (kept.isEmpty()) {
                // 失败又没有旧内容：与改造前一样，这一组只有一句失败原因。
                ShownSource(result)
            } else {
                // 有旧内容就不让这一组空掉：条目照列，组末说明这次没取到、看到的是上次的内容。
                ShownSource(
                    result = SourceCatalogResult(
                        sourceId = source.id,
                        sourceName = source.name,
                        official = source.official,
                        plugins = kept,
                        failureReason = staleNote(last?.fetchedAt, reason),
                    ),
                    fromCache = true,
                    cachedAt = last?.fetchedAt,
                )
            }
        }
        publish(bundled)
    }

    /**
     * 把缓存铺进 [shown]：进页面时首屏不等网络。
     *
     * 只补那些手上还没有的源，不覆盖已经在显示的：刷新途中重新铺一遍不该把这次刚拉回来的结果换回旧缓存，
     * 也不该先把列表清空。源被删掉之后它上一次的条目要从这里摘掉——留着的话点「获取」会拿一个
     * 已经不存在的源去安装。
     */
    private fun seedFromCache(
        configured: List<PluginSourceEntry>,
        cached: Map<String, CachedSourceCatalog>,
        bundled: PluginsDirectIndex?,
    ) {
        shown.keys.retainAll(configured.mapTo(mutableSetOf()) { it.id })
        for (source in configured) {
            if (shown.containsKey(source.id)) continue
            val last = cached[source.id]
            shown[source.id] = if (last == null) {
                // 还没缓存：先占个位，标题与随后到来的失败原因都按现有方式显示。
                ShownSource(SourceCatalogResult(source.id, source.name, source.official))
            } else {
                ShownSource(
                    result = SourceCatalogResult(
                        sourceId = source.id,
                        sourceName = source.name,
                        official = source.official,
                        plugins = last.plugins,
                    ),
                    fromCache = true,
                    cachedAt = last.fetchedAt,
                )
            }
        }
        publish(bundled)
    }

    /**
     * 订阅列表变了才重拉。
     *
     * 从插件源页回来时调：源被删掉后，内存里还留着它上一次的条目，点「获取」会拿一个已经不存在的源去安装。
     * 指纹没变就什么都不做，所以平常来回切页不会多打一轮网络。
     */
    fun refreshIfSourcesChanged() {
        viewModelScope.launch {
            // 读订阅列表要碰 SharedPreferences 与全局配置，放到 IO 上；这一步不联网。
            val current = withContext(Dispatchers.IO) { PluginSources.configuredSources(context) }
            if (fingerprint(current) == sourceFingerprint) return@launch
            refresh()
        }
    }

    /**
     * 源列表的指纹：标识、名称、地址三项按源拼成一段，再排序后合并。
     *
     * 排序是为了不看顺序：源只是展示顺序不同时不该当作改过。名称参与是因为改名也算改动，
     * 市场里的分组标题跟着名字走。缓存不参与：地址换了之后先显示的是旧地址拉到的内容，
     * 但网络这一轮照常会拉，拉回来就换掉，不值得为它多一轮判断。
     */
    private fun fingerprint(list: List<PluginSourceEntry>): String =
        list.map { "${it.id}\u0001${it.name}\u0001${it.baseUrls.joinToString(",")}" }
            .sorted()
            .joinToString("\u0002")

    /**
     * 把 [shown] 摊成界面状态：分组按源列表的顺序排，[PluginMarketState.plugins] 是各组的平铺。
     *
     * 同一标识只落在一个分组里（官方胜出，见合并规则），所以按标识查条目是唯一的。
     * 每次整份重算，不做增量拼接：条目只有几十条，重算比维护一份增量状态更不容易错。
     */
    private fun publish(bundled: PluginsDirectIndex?) {
        // 名字与官方性取当前源，不取结果里带的那份：源改过名之后，标题不能还挂着缓存或上次结果里的旧名字。
        val results = sources.mapNotNull { source ->
            shown[source.id]?.result?.let { result ->
                if (result.sourceName == source.name && result.official == source.official) result
                else result.copy(sourceName = source.name, official = source.official)
            }
        }
        val snapshot = buildMarketCatalog(results, bundled)
        val installed = installedVersions()
        entriesById = snapshot.entries.associateBy { it.plugin.id }
        val groups = snapshot.sources.map { result ->
            val meta = shown[result.sourceId]
            PluginMarketSourceGroup(
                sourceId = result.sourceId,
                sourceName = result.sourceName,
                official = result.official,
                plugins = snapshot.entries.filter { it.sourceId == result.sourceId }
                    .map { XimeIndexParser.toPluginItem(it.plugin, BuildConfig.VERSION_NAME, installed) },
                failureReason = result.failureReason,
                fromCache = meta?.fromCache == true,
                cachedAt = meta?.cachedAt,
            )
        }
        state.update {
            it.copy(
                plugins = groups.flatMap { group -> group.plugins },
                source = sourceLabel(groups),
                groups = groups,
            )
        }
    }

    /** 「目录来源 · 」后面那句：每个源带条目数，一条都没取到的标「不可用」。 */
    private fun sourceLabel(groups: List<PluginMarketSourceGroup>): String =
        groups.joinToString(" · ") { group ->
            if (group.plugins.isEmpty() && group.failureReason != null) "${group.sourceName}(不可用)"
            else "${group.sourceName} ${group.plugins.size}"
        }

    /**
     * 失败但有缓存时那一句：说明看到的是上次的内容、上次是什么时候拉的、这次为什么没取到。
     *
     * 界面把它接在「这次没取到：」后面，所以这里不再重复那半句。
     */
    private fun staleNote(fetchedAt: Long?, reason: String): String =
        if (fetchedAt == null) "显示的是上次的内容：$reason"
        else "显示的是上次的内容（${agoText(System.currentTimeMillis() - fetchedAt)}）· $reason"

    /** 「3 小时前」这类说法；时间差算不准（时钟被改过）时只说刚刚，不显示负数。 */
    private fun agoText(ageMillis: Long): String {
        val minutes = ageMillis / 60_000
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            minutes < 24 * 60 -> "${minutes / 60} 小时前"
            minutes < 30 * 24 * 60 -> "${minutes / (24 * 60)} 天前"
            else -> "${minutes / (30 * 24 * 60)} 个月前"
        }
    }

    private fun installedVersions() = PluginManager.getAllInstallPlugins().associate { it.id to it.versionName }

    fun refreshInstalled() {
        val installed = installedVersions()
        state.update { current ->
            if (current.groups.isEmpty()) return@update current
            val groups = current.groups.map { group ->
                group.copy(plugins = group.plugins.map { item ->
                    item.copy(
                        installed = item.plugin.id in installed,
                        installedVersion = installed[item.plugin.id],
                    )
                })
            }
            current.copy(plugins = groups.flatMap { it.plugins }, groups = groups)
        }
    }

    fun install(item: MarketPluginItem, version: PluginVersion) {
        if (state.value.installing != null || !item.compatible) return
        // 这一条属于哪个源，从合并结果里查，不由界面传进来：界面因此不必认识源这个概念。
        // 归属校验在安装入口里做（标识、版本、源的官方性都要对得上）；缓存铺出来的条目走的是同一条路。
        val entry = entriesById[item.plugin.id]
        val source = entry?.let { sourcesById[it.sourceId] }
        if (entry == null || source == null) {
            state.update { it.copy(message = "目录里找不到这个插件，请下拉刷新后再试") }
            return
        }
        state.update { it.copy(installing = item.plugin.id) }
        viewModelScope.launch {
            try {
                XimeIndexSource.installMarketPlugin(context, source, entry, version)
                refreshInstalled()
                val where = if (item.plugin.pluginType == "tool") "，在键盘菜单里" else ""
                state.update { it.copy(message = "「${item.plugin.name}」已装好$where") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(message = e.message ?: "安装失败") }
            } finally {
                state.update { it.copy(installing = null) }
            }
        }
    }

    fun clearMessage() = state.update { it.copy(message = null) }
}
