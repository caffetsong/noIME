package com.kingzcheung.xime.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.UserManager
import androidx.core.content.ContextCompat

/**
 * Android 直接启动（Direct Boot，设备重启后首次输入锁屏密码解锁前）：
 * 凭据加密区（CE，`filesDir` 与常规 `SharedPreferences`）在用户解锁前由内核 fscrypt 锁死，
 * 未声明 `android:directBootAware="true"` 时系统在无其他输入法设备上无法弹出任何键盘，
 * 声明后若触碰 CE 存储则会立刻抛 `IllegalStateException` 崩溃。
 *
 * 隐私与可靠性原则：
 * 1. 绝不把个人词库、剪贴板、用户配置迁往未受锁屏密码保护的设备加密区（DE）；
 * 2. 首次解锁前仅运行纯内存、零磁盘依赖的完整 ASCII 锁屏密码键盘；
 * 3. 收到 [Intent.ACTION_USER_UNLOCKED]（或后续输入回调检测到已解锁）后原地补完初始化并无缝切换完整输入法。
 */
object DirectBoot {
    /** 仅供单测模拟「重启未解锁 → 输入密码解锁」状态切换；生产环境恒为 null。 */
    @Volatile
    internal var unlockedOverrideForTest: Boolean? = null

    fun isUserUnlocked(context: Context): Boolean {
        unlockedOverrideForTest?.let { return it }
        return runCatching {
            context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)
    }

    /** 需要安全缓存目录时的上下文：未解锁时退回设备保护区，避免误触 CE 目录抛异常。 */
    fun storageContext(context: Context): Context =
        if (isUserUnlocked(context) || context.isDeviceProtectedStorage) context
        else context.createDeviceProtectedStorageContext()

    /** 注册一次性用户解锁广播监听；返回幂等注销闭包。 */
    fun registerUnlockOnce(context: Context, onUnlocked: () -> Unit): () -> Unit {
        var registered = true
        val target = context.applicationContext ?: context
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_USER_UNLOCKED || !registered) return
                registered = false
                runCatching { target.unregisterReceiver(this) }
                onUnlocked()
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                target,
                receiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure { registered = false }
        return {
            if (registered) {
                registered = false
                runCatching { target.unregisterReceiver(receiver) }
            }
        }
    }

    /**
     * 未解锁期间的纯内存只读默认偏好：
     * 防止任何辅助路径在解锁前调用 `SettingsPreferences` 触发 CE `IllegalStateException`，且不往 DE 区写入任何文件。
     */
    val lockedEmptyPreferences: SharedPreferences = LockedEmptySharedPreferences
}

private object LockedEmptySharedPreferences : SharedPreferences {
    override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any?>()
    override fun getString(key: String?, defValue: String?): String? = defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = defValue
    override fun getLong(key: String?, defValue: Long): Long = defValue
    override fun getFloat(key: String?, defValue: Float): Float = defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
    override fun contains(key: String?): Boolean = false
    override fun edit(): SharedPreferences.Editor = NoOpEditor
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private object NoOpEditor : SharedPreferences.Editor {
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
        override fun remove(key: String?): SharedPreferences.Editor = this
        override fun clear(): SharedPreferences.Editor = this
        override fun commit(): Boolean = false
        override fun apply() = Unit
    }
}
