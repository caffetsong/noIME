package com.kingzcheung.xime.platform

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.kingzcheung.xime.MainActivity
import com.kingzcheung.xime.R
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.i18n.UiToast
import com.kingzcheung.xime.ui.settings.imeStatusReport
import com.kingzcheung.xime.ui.settings.isCyimeEnabled
import com.kingzcheung.xime.ui.theme.IconAppearance
import com.kingzcheung.xime.ui.theme.LauncherIcons
import com.kingzcheung.xime.util.FileLogger

/**
 * 厂商系统偶发把第三方输入法移出启用列表（重启、系统更新或省电清理后）：
 * 1. 进程启动或打开设置时对照上次已知状态，若从「已启用」掉成「未启用」，把系统原始证据写进日志便于定位。
 * 2. 在桌面图标长按菜单放一个「找回键盘」快捷入口：没启用时直达系统输入法管理页，已启用时直接弹输入法选择器。
 */
internal object ImeEnableRecovery {
    private const val TAG = "ImeEnableRecovery"
    private const val PREF_LAST_KNOWN_ENABLED = "ime_last_known_enabled"
    const val SHORTCUT_ID = "restore_keyboard"
    const val ACTION_RESTORE_KEYBOARD = "com.kingzcheung.xime.action.RESTORE_KEYBOARD"

    /** 纯函数，可单测：上次已启用、本次读到未启用，说明系统把输入法移出了启用列表。 */
    internal fun wasUnexpectedlyDisabled(previouslyEnabled: Boolean, currentlyEnabled: Boolean): Boolean =
        previouslyEnabled && !currentlyEnabled

    /** 纯函数，可单测：格式化写入诊断日志的移除记录。 */
    internal fun formatRemovedLog(deviceLabel: String, statusReport: String): String =
        "输入法被移出系统启用列表 | device=$deviceLabel | $statusReport"

    /** 纯函数，可单测：构造长按桌面图标「找回键盘」的启动 Intent。 */
    internal fun buildRestoreIntent(packageName: String): Intent =
        Intent(ACTION_RESTORE_KEYBOARD)
            .setClassName(packageName, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** 检查当前启用状态，若从已启用掉为未启用则记录日志，并刷新上次已知状态。 */
    fun recordAndCheck(context: Context) {
        val enabled = runCatching { isCyimeEnabled(context) }.getOrNull() ?: return
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val wasEnabled = prefs.getBoolean(PREF_LAST_KNOWN_ENABLED, false)
        if (wasUnexpectedlyDisabled(wasEnabled, enabled)) {
            val report = runCatching { imeStatusReport(context) }.getOrDefault("unavailable")
            FileLogger.w(TAG, formatRemovedLog(AndroidPlatform.deviceLabel, report))
        }
        if (wasEnabled != enabled) {
            prefs.edit().putBoolean(PREF_LAST_KNOWN_ENABLED, enabled).apply()
        }
    }

    /** 在当前生效的桌面图标下发布长按快捷方式「找回键盘」。 */
    fun publishRestoreShortcut(context: Context, activity: ComponentName? = null) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val label = runCatching { context.getString(R.string.shortcut_restore_keyboard) }.getOrDefault("找回键盘")
        val targetActivity = activity ?: runCatching {
            LauncherIcons.activeComponent(context, IconAppearance.effective)
        }.getOrNull()
        val builder = ShortcutInfo.Builder(context, SHORTCUT_ID)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(Icon.createWithResource(context, R.drawable.cyime_launcher_bare_facet))
            .setIntent(buildRestoreIntent(context.packageName))
        if (targetActivity != null) builder.setActivity(targetActivity)
        val shortcut = builder.build()
        runCatching {
            val existing = manager.dynamicShortcuts.orEmpty().any { it.id == SHORTCUT_ID }
            if (existing) manager.updateShortcuts(listOf(shortcut))
            else manager.addDynamicShortcuts(listOf(shortcut))
        }.onFailure { FileLogger.w(TAG, "publishRestoreShortcut failed: ${it.message}") }
    }

    /** 处理从「找回键盘」快捷方式进入：未启用跳系统输入法设置，已启用直接弹输入法选择器。 */
    fun handleRestoreShortcut(activity: Activity, intent: Intent?): Boolean {
        if (intent?.action != ACTION_RESTORE_KEYBOARD) return false
        recordAndCheck(activity)
        val enabled = runCatching { isCyimeEnabled(activity) }.getOrDefault(false)
        if (!enabled) {
            UiToast.makeText(activity, "请在系统设置中重新勾选 CyIME", Toast.LENGTH_LONG).show()
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }.onFailure { FileLogger.w(TAG, "open input method settings failed", it) }
        } else {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm != null) {
                runCatching { imm.showInputMethodPicker() }
                    .onFailure { FileLogger.w(TAG, "showInputMethodPicker failed", it) }
            } else {
                runCatching { activity.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            }
        }
        return true
    }
}
