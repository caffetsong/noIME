package com.kingzcheung.xime.settings

/**
 * 多源插件目录的合并。
 *
 * 这里的函数不碰文件、不碰网络、不看 Context，只是一段从若干份目录到一份目录的映射，
 * 便于单测，也便于以后换存储层。
 */

/**
 * 一个源交上来的目录（合并的输入单元）。
 *
 * @param sourceId   源标识（见 [PluginSourceEntry.id]），用来记下条目出处与判重
 * @param sourceName 源展示名，随条目带出去，列表上要显示「来自哪个源」
 * @param official   是否官方源。同一个插件标识出现在多处时，官方这一份胜出
 * @param plugins    该源给出的条目。同一源的多条线路会各交一份，重复由合并函数吃掉
 */
data class PluginSourceCatalog(
    val sourceId: String,
    val sourceName: String,
    val official: Boolean,
    val plugins: List<MarketPlugin>,
)

/**
 * 合并后的一条目录项：条目本身加上出处。
 *
 * 出处跟着条目走而不是让调用方再查一遍源列表：同一张列表里可能同时有官方与第三方的插件，
 * 每条都得知道自己来自哪，信任展示、更新提示、卸载后的归属都靠这一栏。
 */
data class MergedPlugin(
    val plugin: MarketPlugin,
    val sourceId: String,
    val sourceName: String,
    val official: Boolean,
)

/** 被丢弃的重复条目：标识 + 它来自哪个源，供界面提示或排查用（所以不写日志了事）。 */
data class DiscardedPlugin(val id: String, val sourceId: String)

/**
 * 合并结果。
 *
 * @param plugins   合并后的目录：官方条目在前，第三方条目在后，同一标识只出现一次
 * @param discarded 被丢掉的重复条目。同源重复（同一份目录的多条线路）不记，
 *                  跨源冲突才记——前者是线路镜像，后者才是「两个源都声称有这个插件」
 */
data class PluginCatalogMerge(
    val plugins: List<MergedPlugin>,
    val discarded: List<DiscardedPlugin>,
)

/**
 * 把若干源的目录合并成一份。
 *
 * 规则：
 * 1. 标识相同的条目只留一条，官方源的胜出，与源的先后顺序无关（先按官方走一遍占位，再走第三方）；
 * 2. 官方源内部的多条线路按标识去重，静默处理——那是同一出版方的镜像，不是冲突；
 * 3. 第三方条目与已收录的条目同标识即丢弃，跨源冲突记进 [PluginCatalogMerge.discarded]；
 * 4. 标识为空的条目跳过：它没有身份，既不能去重也不能指向下载，留下来只会污染列表。
 */
fun mergePluginCatalogs(catalogs: List<PluginSourceCatalog>): PluginCatalogMerge {
    val accepted = LinkedHashMap<String, MergedPlugin>()
    val discarded = mutableListOf<DiscardedPlugin>()

    for (catalog in catalogs) {
        if (!catalog.official) continue
        for (plugin in catalog.plugins) {
            if (plugin.id.isBlank()) continue
            if (accepted.containsKey(plugin.id)) continue
            accepted[plugin.id] = plugin.from(catalog)
        }
    }

    for (catalog in catalogs) {
        if (catalog.official) continue
        for (plugin in catalog.plugins) {
            if (plugin.id.isBlank()) continue
            val existing = accepted[plugin.id]
            if (existing != null) {
                // 同源重复是这同一个源的多条线路，不算冲突；跨源才记下来。
                if (existing.sourceId != catalog.sourceId) {
                    discarded += DiscardedPlugin(plugin.id, catalog.sourceId)
                }
                continue
            }
            accepted[plugin.id] = plugin.from(catalog)
        }
    }

    return PluginCatalogMerge(accepted.values.toList(), discarded)
}

private fun MarketPlugin.from(catalog: PluginSourceCatalog) = MergedPlugin(
    plugin = this,
    sourceId = catalog.sourceId,
    sourceName = catalog.sourceName,
    official = catalog.official,
)
