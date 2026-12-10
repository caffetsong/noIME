package com.kingzcheung.xime.plugin.core.model

/**
 * 插件出版方：插件是谁出的。
 *
 * 与 [PluginSource] 分工不同：source 记录插件是经哪条通道装进本机的（内置、导入文件、商店下载），
 * publisher 记录的是出版方身份。第三方源上架的插件同样从商店下载（source=REMOTE），
 * 但它不是官方出的，信任展示必须看 publisher，不能再看 source。
 */
enum class Publisher {
    /** 官方：与宿主同一出版方 */
    OFFICIAL,

    /** 第三方：外部作者或第三方源上架 */
    THIRD_PARTY;

    companion object {
        /**
         * 老数据（注册表里还没有出版方这一栏）与非法取值的兜底：按安装通道推导。
         * 用户自己导入的文件是第三方，内置与商店下载算官方——这正是引入 publisher 之前
         * 按 source 判信任的结果，推导回落到这里，老插件的展示不会变。
         */
        fun fromSource(source: PluginSource): Publisher = when (source) {
            PluginSource.FILE -> THIRD_PARTY
            PluginSource.SYSTEM, PluginSource.ASSET, PluginSource.REMOTE -> OFFICIAL
        }
    }
}
