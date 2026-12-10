package com.kingzcheung.xime.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 一个插件源：插件的出版方，也是插件目录的一个入口。
 *
 * 一个源可以有多个基址（[baseUrls]），它们是同一份目录的多条线路，取目录时逐条尝试，
 * 不是几个不同的目录。官方源就是原先那段全局基址列表，第三方源各自带自己的线路。
 *
 * @param id        稳定标识：插件的归属、去重、收藏都以它为准，改名不改 id
 * @param name      展示名
 * @param baseUrls  基址列表（同目录多线路，逐条尝试）；空列表表示还没配地址
 * @param official  是否官方源。官方源由宿主给出，决定插件的信任展示，用户不可增删改
 * @param deletable 是否可删除
 */
data class PluginSourceEntry(
    val id: String,
    val name: String,
    val baseUrls: List<String>,
    val official: Boolean,
    val deletable: Boolean,
) {
    /** 是否已配置地址：地址为空的源取不到目录，界面上按「未配置」展示而不是当空目录。 */
    val configured: Boolean get() = baseUrls.isNotEmpty()
}

/**
 * 插件源的增删改结果。
 *
 * 三个入口都以返回值报告拒绝，不抛异常：这些方法直接挂在界面的按钮上，
 * 点一下官方源的删除就崩掉是不可接受的。调用方按 [Rejected.reason] 决定提示文案。
 */
sealed class PluginSourceUpdate {
    data class Success(val sources: List<PluginSourceEntry>) : PluginSourceUpdate()
    data class Rejected(val reason: Reason) : PluginSourceUpdate()

    enum class Reason {
        /** 官方源不可增删改 */
        OFFICIAL_IMMUTABLE,

        /** 地址为空（空列表、或列表里有空串） */
        BLANK_ADDRESS,

        /** 地址不是 https */
        NOT_HTTPS,

        /** 标识已被占用 */
        DUPLICATE_ID,

        /** 标识为空或含空白 */
        INVALID_ID,

        /** 要改/要删的源不存在 */
        NOT_FOUND,
    }
}

/**
 * 落盘的第三方源形状。
 *
 * 官方性、可删性不入盘：它们由标识与常量决定，不允许被存储内容改写，否则改了 prefs 就能造出一个假官方源。
 */
@Serializable
internal data class StoredPluginSource(
    val id: String,
    val name: String,
    val baseUrls: List<String> = emptyList(),
)

/**
 * 插件源的本地存储。
 *
 * 官方源不落盘：它的基址读全局配置（`xime_index.base_urls`），老用户改过的地址继续生效，
 * 也避免同一份地址存两处而互相打架。第三方源存 SharedPreferences，不写 Rime 的配置文件，
 * 因为这是本机订阅列表，不该混进输入方案配置、也不该跟着方案同步走。
 */
object PluginSources {
    const val OFFICIAL_ID = "official"
    const val PRESET_THIRD_PARTY_ID = "preset-third-party"
    const val OFFICIAL_NAME = "官方"
    const val PRESET_THIRD_PARTY_NAME = "SSS 的插件源"

    /**
     * 预置第三方源的地址：维护者自己的魔搭仓库，目录与包都在 `plugins/` 下，取目录时拼 `plugins/index.yaml`。
     * 从这里装出来的插件，出版方是第三方。
     *
     * 留空串表示尚未配置，此时源留在列表里但取不到目录，界面按「未配置」展示
     * （见 [PluginSourceEntry.configured]）。只有一个地址，要做多线路就在这里加。
     */
    internal const val PRESET_THIRD_PARTY_BASE_URL =
        "https://www.modelscope.cn/models/TensorFlow/cfime-app/resolve/master/"

    internal const val PREFS_NAME = "plugin_sources"

    /** 自定义源列表的 JSON。键不存在 = 从没种过；键存在但为空列表 = 用户删光了。 */
    private const val KEY_CUSTOM = "custom_sources"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 官方源：标识与名字固定，基址跟随全局配置。 */
    fun official(context: Context): PluginSourceEntry = PluginSourceEntry(
        id = OFFICIAL_ID,
        name = OFFICIAL_NAME,
        baseUrls = KeysConfigHelper.loadXimeIndexConfig(context).baseUrls,
        official = true,
        deletable = false,
    )

    /** 全部源：官方在前，其后是用户列表里的第三方源（含预置源）。 */
    fun sources(context: Context): List<PluginSourceEntry> =
        listOf(official(context)) + readCustom(context).map { it.toEntry() }

    /** 已配置地址的源：取目录时用这个列表，地址为空的源跳过。 */
    fun configuredSources(context: Context): List<PluginSourceEntry> =
        sources(context).filter { it.configured }

    /**
     * 新增第三方源。
     *
     * 拒绝情形：id 为 [OFFICIAL_ID]（官方源不可新增/覆盖）、id 为空或含空白、
     * 地址为空、地址不是 https、id 已被占用。名字为空时用 id 顶上。
     */
    fun add(context: Context, id: String, name: String, baseUrls: List<String>): PluginSourceUpdate {
        if (id == OFFICIAL_ID) return reject(PluginSourceUpdate.Reason.OFFICIAL_IMMUTABLE)
        if (!isUsableId(id)) return reject(PluginSourceUpdate.Reason.INVALID_ID)
        validateAddresses(baseUrls)?.let { return reject(it) }
        val custom = readCustom(context)
        if (custom.any { it.id == id }) return reject(PluginSourceUpdate.Reason.DUPLICATE_ID)
        writeCustom(context, custom + StoredPluginSource(id, name.ifBlank { id }, normalize(baseUrls)))
        return success(context)
    }

    /**
     * 改一个第三方源的展示名与地址（两者一起改，不留半截状态）。
     *
     * 拒绝情形：目标是官方源、地址为空、地址不是 https、目标不存在。名字留空时沿用原名。
     */
    fun update(context: Context, id: String, name: String, baseUrls: List<String>): PluginSourceUpdate {
        if (id == OFFICIAL_ID) return reject(PluginSourceUpdate.Reason.OFFICIAL_IMMUTABLE)
        validateAddresses(baseUrls)?.let { return reject(it) }
        val custom = readCustom(context)
        if (custom.none { it.id == id }) return reject(PluginSourceUpdate.Reason.NOT_FOUND)
        writeCustom(
            context,
            custom.map { existing ->
                if (existing.id != id) existing
                else StoredPluginSource(id, name.ifBlank { existing.name }, normalize(baseUrls))
            }
        )
        return success(context)
    }

    /**
     * 删一个第三方源。
     *
     * 拒绝情形：目标是官方源、目标不存在。删光所有第三方源是允许的，
     * 删掉的不会被自动种回（见 [readCustom]）。
     */
    fun remove(context: Context, id: String): PluginSourceUpdate {
        if (id == OFFICIAL_ID) return reject(PluginSourceUpdate.Reason.OFFICIAL_IMMUTABLE)
        val custom = readCustom(context)
        if (custom.none { it.id == id }) return reject(PluginSourceUpdate.Reason.NOT_FOUND)
        writeCustom(context, custom.filterNot { it.id == id })
        return success(context)
    }

    /**
     * 恢复默认订阅：把预置源按常量重新加回列表。
     *
     * 已在列表里就不动它，因此重复调用不会出现两条，也不会把用户改过的名字与地址改回去。
     * 官方源不受影响。这个入口不会失败，返回的是恢复后的完整列表。
     */
    fun restoreDefaults(context: Context): PluginSourceUpdate {
        val custom = readCustom(context)
        val preset = presetSource()
        if (custom.any { it.id == preset.id }) return success(context)
        writeCustom(context, custom + preset)
        return success(context)
    }

    private fun presetSource(): StoredPluginSource = StoredPluginSource(
        id = PRESET_THIRD_PARTY_ID,
        name = PRESET_THIRD_PARTY_NAME,
        baseUrls = if (PRESET_THIRD_PARTY_BASE_URL.isBlank()) {
            emptyList()
        } else {
            listOf(PRESET_THIRD_PARTY_BASE_URL)
        },
    )

    /**
     * 读第三方源列表。
     *
     * 首次读取（键不存在）种入预置源；键存在时一律按盘上的内容返回，即使已经被删空——
     * 「用户删光了」是要保留的事实，每次读取都种回去会让删除按钮看起来没用。
     */
    private fun readCustom(context: Context): List<StoredPluginSource> {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_CUSTOM)) {
            val seeded = listOf(presetSource())
            writeCustom(prefs, seeded)
            return seeded
        }
        val raw = prefs.getString(KEY_CUSTOM, null).orEmpty()
        // 盘上内容坏了当空列表处理：宁可让用户重新加源，也不要让整页打不开。
        return runCatching { json.decodeFromString<List<StoredPluginSource>>(raw) }.getOrDefault(emptyList())
    }

    private fun writeCustom(context: Context, sources: List<StoredPluginSource>) =
        writeCustom(prefs(context), sources)

    private fun writeCustom(prefs: SharedPreferences, sources: List<StoredPluginSource>) {
        prefs.edit().putString(KEY_CUSTOM, json.encodeToString(sources)).commit()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun StoredPluginSource.toEntry(): PluginSourceEntry = PluginSourceEntry(
        id = id,
        name = name,
        baseUrls = baseUrls,
        official = false,
        deletable = true,
    )

    private fun success(context: Context) = PluginSourceUpdate.Success(sources(context))

    private fun reject(reason: PluginSourceUpdate.Reason) = PluginSourceUpdate.Rejected(reason)

    /** 标识要能当键用：非空、不含空白。其余字符不限制，第三方源的标识由调用方决定。 */
    private fun isUsableId(id: String): Boolean = id.isNotBlank() && id.none { it.isWhitespace() }

    /**
     * 地址校验，返回 null 表示通过。
     *
     * 空列表与列表里的空串都算「地址为空」：一个没有任何线路的源点开会是空列表，
     * 不如在入口就拒绝。非 https 也拒绝：插件包要下载执行，明文传输等于把安装过程交给中间人。
     */
    private fun validateAddresses(baseUrls: List<String>): PluginSourceUpdate.Reason? {
        if (baseUrls.isEmpty()) return PluginSourceUpdate.Reason.BLANK_ADDRESS
        if (baseUrls.any { it.isBlank() }) return PluginSourceUpdate.Reason.BLANK_ADDRESS
        if (baseUrls.any { !it.trim().startsWith("https://", ignoreCase = true) }) {
            return PluginSourceUpdate.Reason.NOT_HTTPS
        }
        return null
    }

    /** 去掉首尾空白并合并重复线路，避免同一条线路被尝试两遍。 */
    private fun normalize(baseUrls: List<String>): List<String> =
        baseUrls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}
