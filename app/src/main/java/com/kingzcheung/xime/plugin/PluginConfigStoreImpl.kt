package com.kingzcheung.xime.plugin

import android.app.Application
import android.content.Context
import com.kingzcheung.xime.plugin.core.config.PluginConfigStore
import com.kingzcheung.xime.util.FileLogger

class PluginConfigStoreImpl(
    private val app: Application,
    private val pluginId: String,
    private val cipher: ValueCipher = SecureValueCipher
) : PluginConfigStore {

    private val prefs: android.content.SharedPreferences =
        app.getSharedPreferences("plugin_cfg_$pluginId", Context.MODE_PRIVATE)

    /** 翻译、AI 改写、AI 回复：接口密钥、地址、模型、请求头存在共用的一份里（见 [SharedAiConnection]）。 */
    private val shared: android.content.SharedPreferences? =
        if (pluginId in SharedAiConnection.PLUGINS) {
            migrateSharedConnection(app, cipher)
            app.getSharedPreferences(SharedAiConnection.PREFS, Context.MODE_PRIVATE)
        } else null

    private fun prefsFor(key: String): android.content.SharedPreferences =
        if (shared != null && key in SharedAiConnection.KEYS) shared else prefs

    override fun get(key: String): String? {
        val stored = prefsFor(key).getString(key, null) ?: return null
        return when (val read = cipher.read(stored)) {
            is ValueCipher.Read.Value -> read.text
            ValueCipher.Read.Broken -> {
                // 日志只记插件和键名，不记值
                FileLogger.w(TAG, "插件配置读不出（不是这台手机的钥匙加密的）：$pluginId/$key")
                null
            }
            is ValueCipher.Read.Unavailable -> {
                FileLogger.w(TAG, "插件配置这会儿读不出，值还在，不许插件覆盖：$pluginId/$key（${read.cause?.javaClass?.simpleName}）")
                null
            }
        }
    }

    override fun isUnreadable(key: String): Boolean {
        val stored = prefsFor(key).getString(key, null) ?: return false
        return cipher.read(stored) is ValueCipher.Read.Unavailable
    }

    override fun set(key: String, value: String) {
        prefsFor(key).edit().putString(key, cipher.encrypt(value)).apply()
    }

    override fun remove(key: String) {
        prefsFor(key).edit().remove(key).apply()
    }

    override fun keys(): Set<String> =
        if (shared == null) prefs.all.keys
        else prefs.all.keys + shared.all.keys.filter { it in SharedAiConnection.KEYS }

    /** 合成一份时留下的、和现在用的不一样的旧接口设置（[SharedAiConnection.KEPT]）。[apiKey] 只露头尾。 */
    data class KeptConnection(val slot: String, val from: String, val apiKey: String?, val baseUrl: String?,
                              val model: String?, val sparkPassword: Boolean)

    fun keptConnections(): List<KeptConnection> {
        val raw = rawStore(shared ?: return emptyList())
        fun text(slot: String, key: String): String? = raw.raw(SharedAiConnection.keptKey(slot, key))?.let { stored ->
            when (val read = cipher.read(stored)) {
                is ValueCipher.Read.Value -> read.text.trim().ifEmpty { null }
                is ValueCipher.Read.Unavailable -> "（这会儿读不出）"
                ValueCipher.Read.Broken -> null
            }
        }
        return SharedAiConnection.slots(raw).map { slot ->
            KeptConnection(
                slot = slot,
                from = when (SharedAiConnection.origin(slot)) {
                    SharedAiConnection.EARLIER -> "恢复备份前用的"
                    "com.kingzcheung.xime.plugin.ai_rewrite" -> "升级前「AI 改写」里填的"
                    "com.kingzcheung.xime.plugin.translate" -> "升级前「翻译」里填的"
                    "com.kingzcheung.xime.plugin.ai_reply" -> "升级前「AI 回复」里填的"
                    else -> "之前填的"
                },
                apiKey = text(slot, "apiKey")?.let { if (it.startsWith("（")) it else maskKey(it) },
                baseUrl = text(slot, "baseUrl"),
                model = text(slot, "model"),
                sparkPassword = text(slot, "sparkPassword") != null,
            )
        }
    }

    /** 换上留着的那一份，现在用的那份留在它的位置。 */
    fun useKeptConnection(slot: String) {
        val prefs = shared ?: return
        synchronized(SharedAiConnection) { SharedAiConnection.use(rawStore(prefs), slot) }
        FileLogger.i(TAG, "AI 插件换上了留着的一份接口设置")
    }

    /** 删掉留着的那一份（设置页确认过）。 */
    fun discardKeptConnection(slot: String) {
        val prefs = shared ?: return
        synchronized(SharedAiConnection) { SharedAiConnection.discard(rawStore(prefs), slot) }
    }

    private companion object {
        const val TAG = "PluginConfigStore"

        fun maskKey(key: String): String = if (key.length <= 8) "••••" else key.take(3) + "…" + key.takeLast(4)

        fun rawStore(p: android.content.SharedPreferences) = object : SharedAiConnection.RawStore {
            override fun raw(key: String): String? = p.getString(key, null)
            override fun put(key: String, raw: String) { p.edit().putString(key, raw).commit() }
            override fun remove(key: String) { if (p.contains(key)) p.edit().remove(key).commit() }
            override fun keys(): Set<String> = p.all.keys
        }

        /** 三个插件文件里还留着接口设置（第一次升级、恢复了旧备份）就搬进共用的一份；不一样的旧的几份留着。 */
        fun migrateSharedConnection(app: Application, cipher: ValueCipher) = synchronized(SharedAiConnection) {
            fun store(name: String) = rawStore(app.getSharedPreferences(name, Context.MODE_PRIVATE))
            fun plain(raw: String) = (cipher.read(raw) as? ValueCipher.Read.Value)?.text?.trim()
            val files = SharedAiConnection.PLUGINS.associateWith { store("plugin_cfg_$it") }
            val moved = SharedAiConnection.migrate(files, store(SharedAiConnection.PREFS),
                filled = { raw ->
                    when (val read = cipher.read(raw)) {
                        is ValueCipher.Read.Value -> read.text.isNotBlank()
                        is ValueCipher.Read.Unavailable -> true
                        ValueCipher.Read.Broken -> false
                    }
                },
                // 读不出的不算同一个：宁可多留一份
                same = { a, b -> a == b || plain(a)?.let { it == plain(b) } == true },
            )
            // 只记做了这件事，不记值
            if (moved) FileLogger.i(TAG, "AI 插件的接口设置已合成一份（翻译、AI 改写、AI 回复共用）")
        }
    }
}
