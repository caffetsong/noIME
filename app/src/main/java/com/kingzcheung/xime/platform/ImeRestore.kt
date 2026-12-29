package com.kingzcheung.xime.platform

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.kingzcheung.xime.util.FileLogger

/**
 * CyIME 被系统从「已启用的输入法」里去掉、或被换成别的输入法时：记下来，并给用户一步找回的路。
 *
 * 11-27 ColorOS 17（OPPO PHY110，安卓 17）用户：用一阵子 CyIME 就从输入法列表里消失，要进系统设置重新勾。
 * 查 AOSP 输入法服务（InputMethodManagerService）源码：
 * - 应用被「强行停止」时，如果它是当前输入法，系统只把当前输入法换成别的（onHandleForceStop），不会把它从启用列表删掉；
 * - 启用列表只在用户自己去掉、或系统找不到这个输入法（卸载、组件被禁用）时才改写。
 * 所以「用着用着从列表里没了」不是原生安卓干的。用户观察到 ColorOS 自带的 com.oplus.keyboard 有个每天跑的任务，
 * 它一跑 CyIME 就消失，时间对得上——很可能就是 OPPO 自家键盘每天把启用列表重写成「系统键盘 + 当前默认」
 * （我们手上没有 ColorOS 17 真机，没亲眼看到；下面的日志就是为了把它钉死）。
 * 一个系统键盘凭什么每天去改用户自己勾的输入法设置？没有任何开关、任何提示，第三方输入法只能被动挨刀。
 * （ColorOS 划卡＝强行停止，按上面那条原生规矩当前输入法也会被换掉，就是 11-25「要重新唤醒输入法」那件事。）
 *
 * 能做的和不能做的：
 * - 不能自己把自己加回去：改 ENABLED_INPUT_METHODS 要 WRITE_SECURE_SETTINGS，普通应用拿不到，这是安卓的安全底线。
 * - 开机广播、每日定时自检也没用：被强行停止的应用收不到任何广播、定时任务也被系统清掉，正是出事的时候我们根本跑不起来。
 * - 所以：① 进程还活着时盯着这两项设置，被去掉的那一刻写一行日志（谁改的、改成什么），以后对着日志说话；
 *   ② 桌面图标长按多一个「找回键盘」捷径：没启用就直接打开系统输入法列表，启用了但没在用就弹出切换输入法框。
 *   点捷径是用户自己启动，被停止的状态也一并解除。
 */
object ImeRestore {
    private const val TAG = "ImeRestore"
    /** 捷径打开设置时带的动作，MainActivity 认这个。 */
    const val ACTION = "com.cyletix.cyime.RESTORE_IME"
    private const val SHORTCUT_ID = "restore_ime"

    @Volatile private var observer: ContentObserver? = null

    /**
     * 纯函数，可单测：ENABLED_INPUT_METHODS 原文（「包名/服务;子类型:包名/服务…」）里有没有 [packageName]。
     * 读不到（null）返回 null，调用处不下结论。
     */
    fun listed(setting: String?, packageName: String): Boolean? =
        setting?.split(':')?.any { it.substringBefore(';').substringBefore('/') == packageName }

    /** 纯函数，可单测：日志里只写输入法的包名（不写服务类名、子类型），够看出是谁、又不啰嗦。 */
    fun packagesOf(setting: String?): String =
        setting.orEmpty().split(':').map { it.substringBefore(';').substringBefore('/') }.filter { it.isNotBlank() }
            .distinct().joinToString(",").ifEmpty { "空" }

    /** 主进程启动时调一次：开始盯启用列表和当前输入法，桌面捷径没有就补上。 */
    fun onAppStart(context: Context) {
        val app = context.applicationContext ?: context
        watch(app)
        publishShortcut(app)
    }

    private fun watch(context: Context) {
        if (observer != null) return
        val resolver = context.contentResolver
        var lastListed = listed(readSecure(context, Settings.Secure.ENABLED_INPUT_METHODS), context.packageName)
        var lastDefault = readSecure(context, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty().substringBefore('/')
        val created = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val enabled = readSecure(context, Settings.Secure.ENABLED_INPUT_METHODS)
                val nowListed = listed(enabled, context.packageName)
                val nowDefault = readSecure(context, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty().substringBefore('/')
                if (lastListed == true && nowListed == false) {
                    FileLogger.w(TAG, "CyIME 被移出已启用输入法：现在启用的是 ${packagesOf(enabled)}，当前输入法 $nowDefault" +
                        "${AndroidPlatform.rom?.let { "（${it.label}）" }.orEmpty()}")
                }
                if (lastDefault == context.packageName && nowDefault != context.packageName) {
                    FileLogger.w(TAG, "当前输入法从 CyIME 换成了 ${nowDefault.ifEmpty { "空" }}（用户自己切的，或系统换掉），CyIME 仍${if (nowListed == true) "在" else "不在"}启用列表里")
                }
                if (nowListed != null) lastListed = nowListed
                lastDefault = nowDefault
            }
        }
        runCatching {
            resolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, created)
            resolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, created)
            observer = created
        }.onFailure { FileLogger.w(TAG, "unable to watch input method settings", it) }
    }

    /**
     * 桌面图标长按里的「找回键盘」。已经有了就不再发（后台发捷径有次数限制），图标样式换过、捷径跟着旧图标没了时，
     * 下次启动或打开设置时补上。
     */
    fun publishShortcut(context: Context) {
        runCatching {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return
            if (manager.dynamicShortcuts.any { it.id == SHORTCUT_ID }) return
            val intent = Intent(context, com.kingzcheung.xime.MainActivity::class.java).setAction(ACTION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val shortcut = ShortcutInfo.Builder(context, SHORTCUT_ID)
                .setShortLabel("找回键盘")
                .setLongLabel("键盘不见了？找回 CyIME")
                .setIcon(Icon.createWithResource(context, com.kingzcheung.xime.R.mipmap.cyime_launcher_facet))
                .setIntent(intent)
                .build()
            manager.addDynamicShortcuts(listOf(shortcut))
        }.onFailure { FileLogger.w(TAG, "unable to publish restore shortcut", it) }
    }

    private fun readSecure(context: Context, name: String): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, name) }.getOrNull()
}
