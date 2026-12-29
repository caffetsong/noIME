package com.kingzcheung.xime.transcribe

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.XimeIndexSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「录音转文字」宿主能力插件（manifest `capabilities.transcribe: true`）。
 *
 * 与「字幕」同一架构：插件包仅声明能力开关，长录音边录边转写、音视频文件解码与
 * 多阶段渐进识别（Paraformer → SenseVoice → Qwen3-ASR 0.6B）全部在宿主本地运行。
 * 插件安装并启用时才放出键盘菜单「录音转文字」、语音设置入口和可选桌面图标；停用或卸载即收起入口。
 */
object TranscribePlugin {
    const val ID = "com.cyletix.cyime.plugin.transcribe"
    val BUTTON_ID: String = ToolbarButton.TRANSCRIBE.id

    private const val TAG = "TranscribePlugin"
    private const val LAUNCHER_ALIAS = "com.kingzcheung.xime.transcribe.TranscribeLauncher"

    fun isActive(context: Context): Boolean = SettingsPreferences.isTranscribeActive(context)

    private fun installed(): Boolean = runCatching {
        PluginManager.isInitialized &&
            PluginManager.getAllInstallPlugins().any { it.id == ID && it.capabilities?.transcribe == true }
    }.getOrDefault(false)

    fun sync(context: Context) {
        val app = context.applicationContext ?: context
        val active = installed() && SettingsPreferences.isPluginEnabled(app, ID)
        val was = SettingsPreferences.isTranscribeActive(app)
        if (was != active) SettingsPreferences.setTranscribeActive(app, active)
        if (active) {
            SettingsPreferences.placeNewPluginButtons(app, listOf(BUTTON_ID))
        } else {
            setLauncherIcon(app, false)
        }
    }

    fun onUninstalled(context: Context) {
        val app = context.applicationContext ?: context
        SettingsPreferences.setTranscribeActive(app, false)
        setLauncherIcon(app, false)
    }

    suspend fun install(context: Context): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext ?: context
        if (installed()) {
            if (!SettingsPreferences.isPluginEnabled(app, ID)) {
                SettingsPreferences.setPluginEnabled(app, ID, true)
            }
            sync(app)
            return@withContext true
        }
        runCatching {
            val version = XimeIndexSource.bundledPlugins(app).plugins.first { it.id == ID }.resolvedVersion()
                ?: error("随包目录里没有录音转文字插件的版本")
            XimeIndexSource.installMarketPlugin(app, ID, version)
            if (!SettingsPreferences.isPluginEnabled(app, ID)) {
                SettingsPreferences.setPluginEnabled(app, ID, true)
            }
            sync(app)
        }.onFailure { Log.e(TAG, "安装录音转文字插件失败", it) }.isSuccess
    }

    private fun alias(context: Context) = ComponentName(context.packageName, LAUNCHER_ALIAS)

    fun isLauncherIconOn(context: Context): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(alias(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    fun setLauncherIcon(context: Context, on: Boolean) {
        val state = if (on && isActive(context)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val pm = context.packageManager
        runCatching {
            if (pm.getComponentEnabledSetting(alias(context)) != state) {
                pm.setComponentEnabledSetting(alias(context), state, PackageManager.DONT_KILL_APP)
            }
        }.onFailure { Log.w(TAG, "切换桌面图标失败", it) }
    }
}
