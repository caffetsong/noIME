package com.kingzcheung.xime.settings

import android.content.Context
import android.net.Uri
import com.kingzcheung.xime.plugin.core.model.PluginInfo
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.plugin.core.runtime.installer.InstallerManager
import java.io.FilterInputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 统一的导入入口。
 *
 * 设计原则：**路由永远按「文件名 / 内容类型」集中在这里决定**，而不是由调用方传入的
 * "方向"参数决定。这样无论是文件选择器还是分享，都汇聚到
 * 同一个路由核心，结构上不可能出现各入口路由逻辑不同步的问题。
 *
 * 调用方（各页面）只需要关心它从哪个入口触发导入，并对返回的 [ImportResult] 给出对应的
 * 成功文案与刷新动作即可。
 */
object ImportManager {

    sealed class ImportResult {
        /**
         * 方案 / 词典 / 背景图等，走 [SchemaManager.saveImportedFile] 的落地结果。
         * 方案压缩包导入后直接安装；和已有文件同名时不覆盖，[pendingPackageId] 留给页面问用户。
         * [message] 是给用户看的一句结果。
         */
        data class Content(
            val success: Boolean,
            val installedDirect: Boolean,
            val pendingPackageId: String? = null,
            val pendingName: String = "",
            val message: String = if (success) "导入成功" else "导入失败",
            /** 这次装上的语法模型文件名。 */
            val grammarModels: List<String> = emptyList(),
        ) : ImportResult()

        /** 插件（.xipk）安装结果。[startedDisabled]：从别的应用分享进来，装好先关着，要用户到插件页打开（#1036）。 */
        data class Plugin(val pluginInfo: PluginInfo?, val startedDisabled: Boolean = false) : ImportResult()

        data class Failed(val reason: String) : ImportResult()
        data class Unsupported(val fileName: String) : ImportResult()
    }

    /** 判断文件名是否为插件包（仅 .xipk）。 */
    fun isPluginFile(name: String): Boolean =
        name.endsWith(".xipk", ignoreCase = true)

    /**
     * 从 URI 导入（文件选择器、分享等）。按文件名自动路由；方案、词库装好后自动应用（#340），不用再点「应用方案更改」。
     * [fromOtherApp]：别的应用分享进来的（MainActivity 分享入口）。插件包装好先关着、正在运行的旧版也停掉，
     * 不在用户没看过的情况下跑别人给的脚本（#1036）；应用内「安装插件」是用户自己选的，照旧。
     */
    suspend fun import(context: Context, uri: Uri, fromOtherApp: Boolean = false): ImportResult {
        val app = context.applicationContext
        // 自己的作用域：导到一半离开那一页，文件照样装完、照样应用，不会只落盘不生效。
        val work = scope.async {
            route(app, uri, fromOtherApp).also { result ->
                if (result is ImportResult.Content && result.success && result.installedDirect) {
                    result.grammarModels.forEach { com.kingzcheung.xime.model.CandidateModelAssets.forgetReplacedGrammar(app, it) }
                    com.kingzcheung.xime.rime.SchemaChangeApplier.request(app)
                }
            }
        }
        try {
            return work.await()
        } catch (left: CancellationException) {
            // 等结果的那一页已经关了：装没装上仍要说一声，不能只有日志知道。
            scope.launch(Dispatchers.Main) {
                val text = runCatching { describe(work.await()) }.getOrNull() ?: return@launch
                com.kingzcheung.xime.ui.i18n.UiToast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()
            }
            throw left
        }
    }

    /** 离开页面以后用一句话说结果。 */
    private fun describe(result: ImportResult): String = when (result) {
        is ImportResult.Content -> if (result.pendingPackageId != null) "${result.message}：到「已安装的方案」页确认" else result.message
        is ImportResult.Plugin -> "插件「${result.pluginInfo?.name}」安装成功"
        is ImportResult.Failed -> "导入失败：${result.reason}"
        is ImportResult.Unsupported -> "不支持的文件类型"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 正在导入的文件；[percent] 为读完的百分之几，来源没说有多大时为 null，读完在安装时为 100。 */
    data class Progress(val name: String, val percent: Int?)

    private val _progress = MutableStateFlow<Progress?>(null)
    /** 语法模型一个四百来兆，要读好一会儿：页面上写着读到哪了（#1249，以前点完什么都没有）。没在导入时为 null。 */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    /** 一次选几个文件时同时在导：显示最先开始、还没完的那个，完了换下一个。 */
    private val running = LinkedHashMap<Any, Progress>()
    private fun report(token: Any, progress: Progress?) = synchronized(running) {
        if (progress == null) running.remove(token) else running[token] = progress
        _progress.value = running.values.firstOrNull()
    }

    /** 一边读一边报进度。 */
    private class CountingStream(source: InputStream, private val name: String, private val total: Long, private val token: Any) :
        FilterInputStream(source) {
        private var done = 0L
        private var shown = -1
        private fun advance(count: Int) {
            if (count <= 0) return
            done += count
            val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else return
            if (percent != shown) { shown = percent; report(token, Progress(name, percent)) }
        }
        override fun read(): Int = super.read().also { if (it >= 0) advance(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also(::advance)
    }

    private suspend fun route(context: Context, uri: Uri, fromOtherApp: Boolean): ImportResult = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(context, uri)
            ?: return@withContext ImportResult.Failed("无法识别文件名")
        val name = GrammarModelFile.storedName(SchemaManager.sanitizeDisplayName(displayName))
        if (listOf(".rar", ".7z", ".tar").any { name.endsWith(it, ignoreCase = true) }) {
            return@withContext ImportResult.Failed("请解开「$name」，把含 .schema.yaml 的 Rime 目录连同词库、Lua 等子目录重新压成 .zip 再导入")
        }
        if (listOf(".apk", ".exe", ".msi").any { name.endsWith(it, ignoreCase = true) }) {
            return@withContext ImportResult.Failed("「$name」是应用安装程序，请选择 Rime 方案包")
        }

        if (isPluginFile(name)) {
            when (val r = PluginManager.installerManager.installPluginFromUri(uri, startDisabled = fromOtherApp)) {
                is InstallerManager.InstallResult.Success -> {
                    if (fromOtherApp) {
                        // 关掉并卸下正在运行的旧实例：新装的代码等用户打开开关才跑。
                        PluginManager.setPluginEnabled(r.pluginInfo.id, false)
                    } else {
                        // 覆盖安装：正在运行的旧版立刻换成新版
                        PluginManager.reloadIfRunning(r.pluginInfo.id)
                    }
                    ImportResult.Plugin(r.pluginInfo, startedDisabled = fromOtherApp)
                }
                is InstallerManager.InstallResult.Failure -> ImportResult.Failed(r.reason)
            }
        } else {
            if (name.isBlank() || name == "." || name == ".." || '/' in name || '\\' in name)
                return@withContext ImportResult.Failed("文件名不能包含目录")
            val stream = try {
                when (uri.scheme) {
                    "file" -> java.io.FileInputStream(requireNotNull(uri.path))
                    else -> context.contentResolver.openInputStream(uri)
                }
            } catch (e: Exception) {
                return@withContext ImportResult.Failed("无法读取「$name」：${e.message}")
            }
            if (stream == null) {
                ImportResult.Failed("无法读取文件")
            } else {
              val token = Any()
              try {
                val counted = CountingStream(stream, name, querySize(context, uri), token)
                report(token, Progress(name, null))
                val r = SchemaManager.saveImportedFile(context, name, counted, stageSchemeFiles = true)
                val packageId = r.packageId
                if (r.success && packageId != null) installArchive(context, packageId, archiveTitle(name))
                else ImportResult.Content(r.success, r.installedDirect, message = when {
                    !r.success -> if (r.reason != null) "「$name」没有导入：${r.reason}" else "导入失败"
                    GrammarModelFile.isGrammar(name) -> GrammarModelFile.importedMessage(name, GrammarModelFile.usedBy(context, name))
                    r.installedDirect -> "已导入，正在应用"
                    else -> "导入成功"
                } + r.note?.let { "\n$it" }.orEmpty(), grammarModels = if (r.success && GrammarModelFile.isGrammar(name)) listOf(name) else emptyList())
              } finally {
                report(token, null)
              }
            }
        }
    }

    /** 导入的方案包直接安装（并打开其中的主方案）；有同名文件时留着等确认，装不上就删掉存下的包。 */
    private suspend fun installArchive(context: Context, packageId: String, title: String): ImportResult.Content {
        val install = SchemaManager.installPackageFromMarketDir(context, packageId, displayName = title)
        return when {
            install.success -> ImportResult.Content(true, installedDirect = true, grammarModels = install.grammarModels, message = buildString {
                if (title.endsWith(".dict.yaml"))
                    append("已导入词库「$title」，由引用它的方案在部署时加载")
                else if (install.resourcesOnly && install.grammarModels.isNotEmpty())
                    append(install.grammarModels.joinToString("\n") {
                        GrammarModelFile.importedMessage(it, GrammarModelFile.usedBy(context, it))
                    })
                else if (install.resourcesOnly)
                    append("「$title」只含配套文件，没有可启用的 .schema.yaml 方案")
                else append("已安装「$title」，正在应用，稍等就能在键盘上用")
                if (install.parseFailures.isNotEmpty()) append("\n" + install.parseFailures.joinToString("\n"))
                if (install.notes.isNotEmpty()) append("\n" + install.notes.joinToString("\n"))
                append(RimeDependencyResolver.missingFilesNote(install.unresolvedDeps))
                if (install.keptExistingFiles.isNotEmpty())
                    append("\n保留了已有的 " + install.keptExistingFiles.joinToString("、") + "，没有覆盖，要换请单独导入这个文件")
            })
            install.conflicts.isNotEmpty() -> {
                val hasUserConfigConflict = install.conflicts.any {
                    SchemaManifestManager.isImportableUserConfig(it.fileName)
                }
                ImportResult.Content(
                    true,
                    installedDirect = false,
                    pendingPackageId = packageId,
                    pendingName = title,
                    message = if (hasUserConfigConflict) "「$title」会覆盖已有个人配置或同名文件，确认后再安装"
                    else "「$title」里有和已装方案同名的文件，确认后再安装",
                )
            }
            else -> {
                runCatching { SchemaManager.getMarketDir(context, packageId).deleteRecursively() }
                ImportResult.Content(false, installedDirect = false,
                    message = "导入失败：${install.failureReason ?: "安装失败"}")
            }
        }
    }

    /** 压缩包名去掉扩展名，作为方案包的显示名。 */
    internal fun archiveTitle(name: String): String =
        Regex("""\.(zip|tar\.gz|tgz)$""", RegexOption.IGNORE_CASE).replace(name, "").ifBlank { name }

    /** 来源报的文件大小，没报为 0。 */
    private fun querySize(context: Context, uri: Uri): Long {
        if (uri.scheme == "file") return uri.path?.let { java.io.File(it).length() } ?: 0L
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
            }
        }.getOrNull() ?: 0L
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path?.let { java.io.File(it).name }
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment
    }
}
