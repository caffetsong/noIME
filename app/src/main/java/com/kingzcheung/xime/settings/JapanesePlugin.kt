package com.kingzcheung.xime.settings

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.plugin.core.runtime.PluginManager

/**
 * 以前的「日语」插件（11-11 起，12-14 下架）。
 *
 * 11-11 为了轻量版按需下载日语，把日语做成了插件：插件包里什么都没有，只是个开关（manifest 的 capabilities.japanese），
 * 装上并启用就打开日语、下载词库。结果日语在插件页，西班牙语、德语这些在「语言与方案」+ 模型页，
 * 他 12-14 找不到也觉得没道理。现在日语和别的语言一样：在「语言与方案」里开关（[LanguagePreferences.save]），
 * 开的时候下载缺的词库、引擎、手写模板（[JapanesePack.request]），这些都列在「扩展 › 模型 › 语言」，删也在那里删。
 * 规则见 [LanguagePacks]。
 *
 * 这里只剩升级时的一次收尾：装着的日语插件卸掉（它没有任何功能），日语开没开、下载的词库、学习记录都不动。
 */
object JapanesePlugin {
    const val ID = "com.kingzcheung.xime.plugin.japanese"

    private const val TAG = "JapanesePlugin"
    private const val KEY_RETIRED = "japanese_plugin_retired"
    /** 插件时代留下的偏好：插件开着没有（[KEY_RETIRED] 之后不再用，顺手删掉）。 */
    private const val KEY_ACTIVE = "japanese_plugin_active"
    /** 1.15.75 前开着日语的人还没补过下载；1.16 前装着日语的人还没补过手写模板。都没做过时，开着日语就补一次。 */
    private const val KEY_MIGRATED = "japanese_plugin_migrated"
    private const val KEY_HANDWRITING_MIGRATED = "japanese_handwriting_migrated"

    /**
     * 启动时调用（插件管理器装好内置插件之后），只做一次：卸掉日语插件，不动日语开关和下载的文件。
     * 以前漏下的（老用户的引擎、1.16 起的手写模板）开着日语时补下一次；之后删掉算用户的选择，不再自动补。
     */
    suspend fun retireOnce(context: Context) {
        val app = context.applicationContext ?: context
        val prefs = SettingsPreferences.getPrefsPublic(app)
        if (prefs.getBoolean(KEY_RETIRED, false)) return
        val removed = runCatching {
            if (PluginManager.isInitialized && PluginManager.getAllInstallPlugins().any { it.id == ID }) {
                PluginManager.unloadPlugin(ID)
                PluginManager.installerManager.uninstallPlugin(ID)
                SettingsPreferences.forgetUninstalledPlugin(app, ID, emptyList())
            }
        }.onFailure { Log.e(TAG, "收掉日语插件失败，下次启动再试", it) }.isSuccess
        if (!removed) return
        val catchUp = !prefs.getBoolean(KEY_MIGRATED, false) || !prefs.getBoolean(KEY_HANDWRITING_MIGRATED, false)
        prefs.edit().putBoolean(KEY_RETIRED, true).putBoolean(KEY_MIGRATED, true)
            .putBoolean(KEY_HANDWRITING_MIGRATED, true).remove(KEY_ACTIVE).apply()
        if (catchUp && !com.kingzcheung.xime.BuildConfig.ELDER &&
            InputLanguage.JAPANESE in LanguagePreferences.enabled(app)) JapanesePack.request(app)
    }
}
