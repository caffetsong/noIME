package com.kingzcheung.xime.settings

import com.kingzcheung.xime.plugin.core.model.Publisher

/**
 * 多源插件目录：每个源拉回来的结果，整理成一份带出处的列表。
 *
 * 与 [PluginCatalogMerge] 的分工：[PluginCatalogMerge] 只管「若干份目录 → 一份目录」的映射，
 * 这里负责把每个源的拉取结果整理成那几份目录（补随包内容、过滤已下架），
 * 并给出安装前的归属校验与出版方判定。全是不碰网络、不碰 Context 的纯函数，便于单测。
 */

/**
 * 一个源的目录拉取结果。
 *
 * @param sourceId      源标识（见 [PluginSourceEntry.id]）
 * @param sourceName    源展示名，随条目带出去
 * @param official      是否官方源
 * @param plugins       该源给出的条目；拉取失败时为空
 * @param failureReason 失败原因，null 表示这个源这次拉成功了。原因要能显示给用户，不是只打日志；
 *                      一个源失败只影响它自己，别的源照常出结果
 * @param endpoint      命中的线路主机名，成功时用来告诉用户「从哪儿拉的」
 */
data class SourceCatalogResult(
    val sourceId: String,
    val sourceName: String,
    val official: Boolean,
    val plugins: List<MarketPlugin> = emptyList(),
    val failureReason: String? = null,
    val endpoint: String = "",
)

/**
 * 一次刷新得到的完整目录。
 *
 * @param entries  合并后的条目，带 sourceId / sourceName / official，同一标识只出现一次
 * @param discarded 跨源撞标识被丢弃的条目（同源多线路不算）
 * @param sources  每个源的拉取结果，界面要显示「这一源几条、哪一源没取到」时用它
 */
data class MarketCatalogSnapshot(
    val entries: List<MergedPlugin>,
    val discarded: List<DiscardedPlugin>,
    val sources: List<SourceCatalogResult>,
)

/**
 * 把各源的拉取结果整理成一份目录。
 *
 * 规则：
 * 1. 每个源先各自过滤：标识为空的跳过（它既不能去重也不能指向下载），已下架的跳过——下架过滤对所有源一致；
 * 2. 随包目录只并进官方源：那是官方随安装包发的东西，不属于任何第三方源；
 * 3. 合并交给 [mergePluginCatalogs]：同标识官方胜出，与源的先后顺序无关；
 * 4. 失败的源照样留在返回的 sources 里并带着失败原因，不因为一个源挂掉就让整页退化；
 *    官方源失败时它的条目可能只剩随包那几条，第三方源失败时它的分组就是空的。
 */
fun buildMarketCatalog(
    results: List<SourceCatalogResult>,
    bundled: PluginsDirectIndex? = null,
): MarketCatalogSnapshot {
    val catalogs = results.map { result ->
        val fetched = result.plugins.filter(::isListable)
        val plugins = if (result.official && bundled != null) {
            XimeIndexSource.withBundledPlugins(PluginsDirectIndex(plugins = fetched), bundled)
                .plugins.filter(::isListable)
        } else {
            fetched
        }
        PluginSourceCatalog(result.sourceId, result.sourceName, result.official, plugins)
    }
    val merge = mergePluginCatalogs(catalogs)
    return MarketCatalogSnapshot(merge.plugins, merge.discarded, results)
}

/** 能进列表的条目：有标识，且没被下架。 */
private fun isListable(plugin: MarketPlugin): Boolean =
    plugin.id.isNotBlank() && !XimeIndexSource.isRetiredPlugin(plugin.id)

/**
 * 出版方：官方源装出来的插件算官方，第三方源装出来的算第三方。
 *
 * 安装通道对两者都是「商店下载」，区分它们只能靠出版方；信任展示、更新提示都以这里为准。
 */
fun publisherOf(source: PluginSourceEntry): Publisher =
    if (source.official) Publisher.OFFICIAL else Publisher.THIRD_PARTY

/**
 * 归属校验：这次要装的条目必须确实出自这个源。返回 null 表示通过，否则是要给用户看的失败原因。
 *
 * 拦的是错配：拿第三方源去装官方目录里的包（或反过来）、拿别的源的条目，
 * 以及该源目录里根本没有的版本。这些都不该走到下载，更不该装出一个出处对不上的插件。
 * 版本按版本号比对：同一个版本号在目录里就是同一条，版本对象的下载地址以目录登记的那份为准。
 */
fun checkPluginOwnership(source: PluginSourceEntry, entry: MergedPlugin, version: PluginVersion): String? {
    if (entry.plugin.id.isBlank()) return "插件标识为空，无法确认它属于哪个源"
    if (entry.sourceId != source.id) {
        return "这个插件来自「${entry.sourceName}」，不能从「${source.name}」安装"
    }
    if (entry.official != source.official) {
        return "插件出处与源的性质不一致，已拒绝安装"
    }
    if (version.version.isBlank()) return "没有指定要安装的版本"
    if (entry.plugin.versions.none { it.version == version.version }) {
        return "「${source.name}」的目录里没有「${entry.plugin.name}」的 ${version.version} 版本"
    }
    return null
}
