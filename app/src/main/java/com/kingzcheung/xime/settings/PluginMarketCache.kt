package com.kingzcheung.xime.settings

import android.content.Context
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 一个源上次成功拉到的目录。
 *
 * @param sourceId  落盘时记下的源标识：读回来要与当前源对得上，对不上就当没有缓存
 * @param fetchedAt 拉到这份目录的时间（毫秒），失败时用来告诉用户「看到的是什么时候的」
 * @param plugins   目录原文里的条目，与网络拉回来的那份同形；随包条目、下架过滤都在展示时再做
 */
@Serializable
internal data class CachedSourceCatalog(
    val sourceId: String = "",
    val fetchedAt: Long = 0L,
    @SerialName("index_version") val indexVersion: Int = 1,
    val plugins: List<MarketPlugin> = emptyList(),
)

/**
 * 插件市场目录的本机缓存：一个源一个文件，放在不可备份的数据目录下的 [DIR]。
 *
 * 位置的四点理由：
 * 1. 不写 Rime 配置：那是输入方案的配置，会跟着方案备份与同步走，插件目录混进去只会互相拖累；
 * 2. 不塞 SharedPreferences：一个源的条目是一整份目录，条目多了就是几百 KB 的 JSON，
 *    而 prefs 每次读都整份进内存，只为看一眼市场先背一份大字符串不划算；
 * 3. 不放 cacheDir：那里归 [StorageHousekeeping] 的「不归谁管、三天没动就清」管，系统也能随时清空。
 *    被清掉不算错（这份缓存只用来让首屏不等网络），但三天没用过就要再等一轮网络，不划算；
 * 4. 用 noBackupFilesDir 而不是 filesDir：这份东西随时能从网络重建，
 *    没必要跟系统云备份走一遍——换台手机恢复出来的旧目录没有任何用处。
 *
 * 一个源一个文件而不是所有源一个大 JSON：一个源拉成功只重写它自己那份，删源就删文件，坏也只坏一个源。
 * 缓存只存成功拉到的目录，不存失败结果——「上次的内容」得是真的内容。
 */
internal object PluginMarketCache {
    private const val TAG = "PluginMarketCache"
    private const val DIR = "plugin-market-cache"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, DIR)

    /**
     * 文件名取源标识的摘要。
     *
     * 源标识是用户自己填的（只要求非空、不含空白），可能带 `/`、`:`、`?` 这类文件名里不能用的字符；
     * 摘要成定长十六进制之后，任何标识都能落成一个文件，也不用担心标识里出现 `..` 之类跑出目录。
     */
    private fun fileOf(context: Context, sourceId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceId.toByteArray(Charsets.UTF_8))
        return File(directory(context), digest.joinToString("") { "%02x".format(it) } + ".json")
    }

    /**
     * 读一个源的缓存；没有、为空、内容坏了都返回 null，也就是「当没有缓存」。
     *
     * 坏了不删也不抛：下一次拉成功会整份覆盖，删文件反而多一次可能失败的写操作，
     * 更要紧的是不能因为一个坏文件挡住网络刷新。
     * 文件里记的标识与要读的标识不一致也算没有：那是别的源（或换了标识的源）留下的，拿来冒充就会张冠李戴。
     */
    fun load(context: Context, sourceId: String): CachedSourceCatalog? {
        val file = fileOf(context, sourceId)
        if (!file.isFile) return null
        return try {
            json.decodeFromString<CachedSourceCatalog>(file.readText())
                .takeIf { it.sourceId == sourceId && it.plugins.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "插件目录缓存读不出来，按没有缓存处理：${file.name}", e)
            null
        }
    }

    /** 记下一个源这次拉到的目录。空目录不写：空的不算「上次的内容」。 */
    fun save(context: Context, sourceId: String, plugins: List<MarketPlugin>, fetchedAt: Long) {
        if (plugins.isEmpty()) return
        runCatching {
            val dir = directory(context).apply { mkdirs() }
            val file = fileOf(context, sourceId)
            // 先写临时文件再换名：进程写到一半被杀，也不会留下一份半截 JSON 顶掉上次那份好的。
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(json.encodeToString(CachedSourceCatalog(sourceId, fetchedAt, plugins = plugins)))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }.onFailure { Log.w(TAG, "插件目录缓存写不进去：$sourceId", it) }
    }

    /**
     * 删掉已经不在订阅列表里的源的缓存文件。
     *
     * 读的时候本来只按当前源去取，删过的源不会再被读出来；这里清掉是为了不让本机留着一堆
     * 已经不存在的源的目录——那些文件里的下载地址和标识已经没有任何用处。
     * 只动自己这个目录下的文件，删失败也无所谓。
     */
    fun prune(context: Context, keepSourceIds: Set<String>) {
        runCatching {
            val keep = keepSourceIds.map { fileOf(context, it).name }.toSet()
            directory(context).listFiles()?.forEach { file ->
                if (file.name !in keep) file.delete()
            }
        }.onFailure { Log.w(TAG, "清理插件目录缓存失败", it) }
    }
}
