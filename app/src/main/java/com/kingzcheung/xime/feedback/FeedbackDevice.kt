package com.kingzcheung.xime.feedback

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.platform.AndroidPlatform

/**
 * 反馈里自动附上的「机型和系统」「键盘设置」。只有设备、系统、版本和设置的值，没有用户打的字。
 * 在录完的那一刻取一次，存进那段日志的 device.json（之后改了设置，发出去的还是出问题时的样子）。
 */
object FeedbackDevice {
    /** 带进「键盘设置」的几份设置文件：主设置、语音模型选择。别的（剪贴板、配对、插件配置）不带。 */
    private val PREFS = listOf("kime_settings" to "", "asr_model" to "asr_model.")

    fun device(context: Context): List<Pair<String, String>> {
        val res = context.resources
        val dm = res.displayMetrics
        val cfg = res.configuration
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val nav = runCatching { Settings.Secure.getInt(context.contentResolver, "navigation_mode") }.getOrNull()
        val defaultIme = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull().orEmpty()
        return listOf(
            "应用" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}" +
                (if (BuildConfig.BUNDLED_MODELS) " 完整版" else " 轻量版") + (if (BuildConfig.ELDER) " 老人版" else "") +
                " ${BuildConfig.GIT_HASH}",
            "机型" to "${AndroidPlatform.deviceLabel}（${Build.DEVICE} / ${Build.PRODUCT}）",
            "厂商归类" to AndroidPlatform.vendor.name.lowercase(),
            "厂商系统" to (AndroidPlatform.rom?.label ?: "原生或三星（看系统编译号）"),
            "系统" to AndroidPlatform.versionLabel,
            "系统编译号" to Build.DISPLAY.orEmpty(),
            "系统指纹" to Build.FINGERPRINT.orEmpty(),
            "安全补丁" to Build.VERSION.SECURITY_PATCH.orEmpty(),
            "屏幕" to "${dm.widthPixels}×${dm.heightPixels} px · ${dm.densityDpi} dpi · 最窄 ${cfg.smallestScreenWidthDp} dp · " +
                (if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) "横屏" else "竖屏"),
            "字体大小" to "%.2f".format(java.util.Locale.ROOT, cfg.fontScale),
            "深色模式" to if ((cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) "开" else "关",
            "导航方式" to when (nav) { 0 -> "三键"; 1 -> "两键"; 2 -> "手势"; null -> "读不到"; else -> "其他（$nav）" },
            "系统语言" to cfg.locales.toLanguageTags(),
            "内存" to "共 ${mem.totalMem shr 20} MB，可用 ${mem.availMem shr 20} MB" + (if (am?.isLowRamDevice == true) "，低内存设备" else ""),
            "存储可用" to "${context.filesDir.usableSpace shr 20} MB",
            "默认输入法是 NoIME" to if (defaultIme.startsWith(context.packageName + "/")) "是" else "否",
            "能力" to AndroidPlatform.summary(),
        )
    }

    fun settings(context: Context): List<Pair<String, String>> = PREFS.flatMap { (name, prefix) ->
        SettingsSnapshot.filter(prefix, context.getSharedPreferences(name, Context.MODE_PRIVATE).all)
    }
}
