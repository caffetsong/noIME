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
    const val OFFICIAL_NAME = "官方"
    /** 以前借 cfime 的第三方插件源（只放了豆包语音插件）。老版本种进过盘里，读的时候丢掉。 */
    private const val LEGACY_PRESET_THIRD_PARTY_ID = "preset-third-party"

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
     * 读第三方源列表。
     *
     * 不再种入预置源（cfime 的第三方源已删除）；键不存在就是空列表。
     * 老版本种进盘里的那一条在读到时顺手清掉并写回。
     */
    private fun readCustom(context: Context): List<StoredPluginSource> {
        val prefs = prefs(context)
        val raw = prefs.getString(KEY_CUSTOM, null).orEmpty()
        // 盘上内容坏了当空列表处理：宁可让用户重新加源，也不要让整页打不开。
        val all = runCatching { json.decodeFromString<List<StoredPluginSource>>(raw) }.getOrDefault(emptyList())
        val cleaned = all.filterNot { it.id == LEGACY_PRESET_THIRD_PARTY_ID }
        if (cleaned.size != all.size) writeCustom(prefs, cleaned)
        return cleaned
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
