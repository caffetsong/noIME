package com.kingzcheung.xime.plugin.core.util

import com.kingzcheung.xime.plugin.core.model.PluginSource
import com.kingzcheung.xime.plugin.core.model.Publisher
import com.kingzcheung.xime.plugin.core.model.TrustLevel

/**
 * 插件信任等级判定。
 *
 * Lua 脚本插件无 APK 签名，信任由出版方判定：官方出的（内置 / 自家商店）视为官方（TRUSTED），
 * 外部出版方（用户导入的文件、第三方源上架的插件）视为第三方（THIRD_PARTY）。
 *
 * 两个入口的分工：[classifyByPublisher] 是现在的判据，出版方能区分「第三方源上架的插件」；
 * [classifyLuaPlugin] 只看安装通道，保留给还没有出版方信息的老数据与既有调用点。
 */
object PluginSignatureUtil {

    /**
     * Lua 脚本插件信任判定：按插件来源分类，
     * 内置插件和插件市场装的标记为官方（11-09：AI 回复、翻译等自家插件不该显示「第三方」），
     * 用户导入的插件标记为第三方。
     */
    fun classifyLuaPlugin(source: PluginSource): TrustLevel {
        return when (source) {
            PluginSource.SYSTEM, PluginSource.ASSET, PluginSource.REMOTE -> TrustLevel.TRUSTED
            PluginSource.FILE -> TrustLevel.THIRD_PARTY
        }
    }

    /**
     * 按出版方判定信任等级：官方 → TRUSTED，第三方 → THIRD_PARTY。
     *
     * 与 [classifyLuaPlugin] 对老数据等价（老数据的出版方按安装通道推导），
     * 区别在于第三方源上架的插件从商店装进来（通道 REMOTE），这里判为第三方。
     */
    fun classifyByPublisher(publisher: Publisher): TrustLevel {
        return when (publisher) {
            Publisher.OFFICIAL -> TrustLevel.TRUSTED
            Publisher.THIRD_PARTY -> TrustLevel.THIRD_PARTY
        }
    }
}
