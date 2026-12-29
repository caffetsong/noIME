package com.kingzcheung.xime.plugin

/**
 * 翻译、AI 改写、AI 回复三个插件的接口设置只存一份（12-14 查重复实现）。
 *
 * 以前每个插件各存一份 API 密钥、接口地址、模型、请求头、星火 APIPassword：同一个密钥要填三遍，
 * 换了一个另两个还是旧的。现在这几个键不管从哪个插件读写，都落在同一个文件 [PREFS] 里；
 * 三个插件的设置页还各有这几个输入框（入口不删），改哪个都是改这一份。
 * 选哪家服务商（provider）、提示词、翻译成什么语言、讯飞机器翻译（只有翻译用）仍是各插件自己的。
 *
 * 旧的几份怎么合（[migrate]）：插件自己的文件里还有这些键时（第一次升级、恢复了旧备份）就搬过来，
 * 几份不一样时用 [PLUGINS] 里排前面、而且填了密钥的那个插件的；一组键一起搬，不会拿 A 的密钥配 B 的地址。
 * 搬完插件文件里就不再有这些键，以后只存一份。
 *
 * 用户的密钥升级后不能找不回来：和最后用的那份不一样的旧的几份（别的插件填的、恢复旧备份时被换下来的那份）
 * 原样留在共用文件里（[KEPT]，不再用到），三个插件的设置页列出来，可以换上（[use]，换下来的那份同样留着）或删掉（[discard]）。
 */
internal object SharedAiConnection {

    /** 共用的那份设置文件（和插件各自的 `plugin_cfg_<插件>` 一样加密存值）。 */
    const val PREFS = "plugin_cfg_shared_ai_connection"

    /** 用共用接口设置的插件。迁移时几份不一样，用排前面的：AI 改写最常用（剪贴板长按「翻译」也走它）。 */
    val PLUGINS = listOf(
        "com.kingzcheung.xime.plugin.ai_rewrite",
        "com.kingzcheung.xime.plugin.translate",
        "com.kingzcheung.xime.plugin.ai_reply",
    )

    /** 一组一起搬；每组第一个键是「这组填了没有」看的那个。 */
    val GROUPS = listOf(
        listOf("apiKey", "baseUrl", "model", "customHeaders"),
        listOf("sparkPassword"),
    )

    val KEYS: Set<String> = GROUPS.flatten().toSet()

    /**
     * 插件设置页一打开就自己填上的默认值（cyime_ai.lua 的 DEFAULT_BASE_URL、DEFAULT_MODEL，以前三个插件各写一份也是这两个）。
     * 只打开过设置页、没填密钥的那份只有这些，不算用户填的，合并时不留。
     */
    val DEFAULTS = mapOf("baseUrl" to "https://api.openai.com/v1", "model" to "gpt-4o-mini")

    fun isShared(pluginId: String, key: String): Boolean = pluginId in PLUGINS && key in KEYS

    /** 一个设置文件里存着的原样字符串（加密的就是密文；搬的时候不解密，原样搬）。 */
    interface RawStore {
        fun raw(key: String): String?
        fun put(key: String, raw: String)
        fun remove(key: String)
        fun keys(): Set<String>
    }

    /** 留着的旧的一份：`kept.<来源>.<键>`，来源是插件 id（它自己填的）或 [EARLIER]，同一来源第二份起加 `#2`、`#3`。 */
    const val KEPT = "kept."

    /** 来源：恢复旧备份时被换下来的、之前共用的那份。 */
    const val EARLIER = "shared"

    fun keptKey(slot: String, key: String) = "$KEPT$slot.$key"

    /** 留着的几份（来源，按存的先后）。 */
    fun slots(shared: RawStore): List<String> = shared.keys().filter { it.startsWith(KEPT) }.mapNotNull { k ->
        KEYS.firstOrNull { k.endsWith(".$it") }?.let { k.removePrefix(KEPT).removeSuffix(".$it") }
    }.distinct()

    /** 来源（去掉 `#2`）：插件 id 或 [EARLIER]。 */
    fun origin(slot: String): String = slot.substringBefore('#')

    /** 换上留着的这一份；现在用的那份换进它的位置，还能换回来。 */
    fun use(shared: RawStore, slot: String) {
        for (group in GROUPS) {
            val kept = group.associateWith { shared.raw(keptKey(slot, it)) }
            if (kept.values.all { it == null }) continue
            val now = group.associateWith { shared.raw(it) }
            for (key in group) {
                kept[key]?.let { shared.put(key, it) } ?: shared.remove(key)
                now[key]?.let { shared.put(keptKey(slot, key), it) } ?: shared.remove(keptKey(slot, key))
            }
        }
    }

    /** 删掉留着的这一份（用户在设置页确认过）。 */
    fun discard(shared: RawStore, slot: String) {
        KEYS.forEach { shared.remove(keptKey(slot, it)) }
    }

    /**
     * 把插件文件里的接口设置搬进 [shared]。[filled]：存着的这个值算不算填了（读不出但值还在的算，
     * 别的手机的钥匙加密、这台读不出的不算）。[same]：两个存着的值是不是同一个（密文每次加密都不同，要解开比；
     * 也拿来和 [DEFAULTS] 里的明文比，明文按原样读）。
     * 和最后用的那份不一样、又填了东西的旧的几份原样留在 [KEPT] 下。返回 true = 动过。
     */
    fun migrate(
        files: Map<String, RawStore>,
        shared: RawStore,
        filled: (String) -> Boolean,
        same: (String, String) -> Boolean = { a, b -> a == b },
    ): Boolean {
        var changed = false
        for (group in GROUPS) {
            val holders = PLUGINS.filter { id -> files[id]?.let { f -> group.any { f.raw(it) != null } } == true }
            if (holders.isEmpty()) continue
            val primary = group.first()
            val winner = holders.firstOrNull { id -> files.getValue(id).raw(primary)?.let(filled) == true }
            val sharedFilled = shared.raw(primary)?.let(filled) == true
            // 插件文件里只剩没填密钥的旧值（比如恢复的旧备份只带了地址），共用那份已经填好了：别拿空的盖掉
            val source = winner ?: holders.first().takeUnless { sharedFilled }
            val before = group.associateWith { shared.raw(it) }
            val used = source?.let { id -> group.associateWith { files.getValue(id).raw(it) } } ?: before
            fun differs(values: Map<String, String?>) = group.any { key ->
                val a = values[key]
                val b = used[key]
                if (a == null || b == null) a != b else !same(a, b)
            }
            // 值得留：填了密钥，或者填了不是默认值的地址、模型、请求头（不用密钥的本地接口）。只打开过设置页的那份不留。
            fun typedByUser(values: Map<String, String?>) = values.any { (key, raw) ->
                raw != null && filled(raw) && (key == primary || DEFAULTS[key]?.let { same(raw, it) } != true)
            }
            fun worthKeeping(values: Map<String, String?>) = typedByUser(values) && differs(values)
            if (source != null) {
                if (worthKeeping(before)) keep(shared, EARLIER, group, before, same)
                for (key in group) {
                    val value = used[key]
                    if (value != null) shared.put(key, value) else shared.remove(key)
                }
            }
            for (id in holders) {
                val file = files.getValue(id)
                val mine = group.associateWith { file.raw(it) }
                if (id != source && worthKeeping(mine)) keep(shared, id, group, mine, same)
                group.forEach { file.remove(it) }
            }
            changed = true
        }
        return changed
    }

    /** 留进 [origin] 下第一个空位；同一份已经留过就不再留。 */
    private fun keep(shared: RawStore, origin: String, group: List<String>, values: Map<String, String?>,
                     same: (String, String) -> Boolean) {
        var n = 1
        while (true) {
            val slot = if (n == 1) origin else "$origin#$n"
            val there = group.associateWith { shared.raw(keptKey(slot, it)) }
            if (there.values.all { it == null }) {
                values.forEach { (key, raw) -> if (raw != null) shared.put(keptKey(slot, key), raw) }
                return
            }
            val identical = group.all { key ->
                val a = there[key]
                val b = values[key]
                if (a == null || b == null) a == b else same(a, b)
            }
            if (identical) return
            n++
        }
    }
}
