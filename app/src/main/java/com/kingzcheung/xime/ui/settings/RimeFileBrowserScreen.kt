package com.kingzcheung.xime.ui.settings

import android.graphics.Typeface
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kingzcheung.xime.settings.ExportMode
import com.kingzcheung.xime.settings.ExportResult
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.RimeExportManager
import com.kingzcheung.xime.settings.RimeFileCatalog
import com.kingzcheung.xime.settings.RimeFileIndex
import com.kingzcheung.xime.settings.RimeFileMetadata
import com.kingzcheung.xime.settings.SchemaManager
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.Magnifier
import org.eclipse.tm4e.core.registry.IThemeSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FileEntry(
    val file: File,
    val isDirectory: Boolean,
    val name: String,
    val size: Long,
    val lastModified: Long,
    val metadata: RimeFileMetadata = RimeFileCatalog.classify(name, isDirectory),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RimeFileBrowserContent(
    onBack: () -> Unit,
    initialSchemaId: String? = null,
    initialSchemaName: String? = null,
) {
    val context = LocalContext.current
    val rootDir = remember { SchemaManager.getRimeDir(context) }
    var currentDir by remember { mutableStateOf(rootDir) }
    var allEntries by remember { mutableStateOf(listOf<FileEntry>()) }
    var fileIndex by remember { mutableStateOf(RimeFileIndex()) }
    var showInternalFiles by rememberSaveable { mutableStateOf(false) }
    var activeFilterSchemaId by rememberSaveable(initialSchemaId) { mutableStateOf(initialSchemaId) }
    var activeFilterSchemaName by rememberSaveable(initialSchemaName) { mutableStateOf(initialSchemaName) }
    var relatedFilterNames by remember { mutableStateOf<Set<String>?>(null) }
    var overflowOpen by remember { mutableStateOf(false) }
    var viewingFile by remember { mutableStateOf<FileEntry?>(null) }
    var showDeleteDialog by remember { mutableStateOf<FileEntry?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var exportMode by remember { mutableStateOf(ExportMode.CONFIG_ONLY) }
    var exportInProgress by remember { mutableStateOf(false) }
    var exportResult by remember { mutableStateOf<ExportResult?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // 列目录、建立中文归属索引和过滤关联文件放到 IO 线程，避免卡主线程。
    fun refresh() {
        val dir = currentDir
        val filterId = activeFilterSchemaId
        scope.launch {
            val (loadedIndex, loadedEntries, filterSet) = withContext(Dispatchers.IO) {
                val idx = RimeFileCatalog.buildIndex(context)
                val relDir = if (dir == rootDir) "" else
                    dir.absolutePath.removePrefix(rootDir.absolutePath).trimStart(File.separatorChar, '/')
                val list = dir.listFiles()
                    ?.map { f ->
                        val rel = if (relDir.isEmpty()) f.name else "$relDir/${f.name}"
                        FileEntry(
                            file = f,
                            isDirectory = f.isDirectory,
                            name = f.name,
                            size = f.length(),
                            lastModified = f.lastModified(),
                            metadata = RimeFileCatalog.classify(rel, f.isDirectory, idx),
                        )
                    }
                    ?.sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name })
                    ?: emptyList()
                val related = if (filterId != null && dir == rootDir) {
                    val schema = SchemaManager.discoverSchemas(context).firstOrNull { it.schemaId == filterId }
                        ?: com.kingzcheung.xime.settings.SchemaMeta(filterId, activeFilterSchemaName ?: filterId)
                    RimeFileCatalog.relatedFileNames(rootDir, schema)
                } else null
                Triple(idx, list, related)
            }
            fileIndex = loadedIndex
            allEntries = loadedEntries
            relatedFilterNames = filterSet
        }
    }

    val entries = remember(allEntries, showInternalFiles, relatedFilterNames) {
        val filterSet = relatedFilterNames
        if (filterSet != null) {
            allEntries.filter { it.name in filterSet }
        } else if (showInternalFiles) {
            allEntries
        } else {
            allEntries.filterNot { it.metadata.hiddenByDefault }
        }
    }
    val hiddenCount = remember(allEntries, showInternalFiles, relatedFilterNames) {
        if (showInternalFiles || relatedFilterNames != null) 0
        else allEntries.count { it.metadata.hiddenByDefault }
    }

    fun deleteFile(entry: FileEntry) {
        val file = entry.file
        if (!entry.metadata.canDelete) {
            showDeleteDialog = null
            com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "内部或受保护文件不可删除", Toast.LENGTH_SHORT).show()
            return
        }
        if (file.isDirectory) {
            file.deleteRecursively()
        } else {
            file.delete()
        }
        com.kingzcheung.xime.rime.RimeConfigHelper.requireFullStart(context)
        showDeleteDialog = null
        refresh()
        com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "已删除: ${file.name}", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(currentDir, activeFilterSchemaId) { refresh() }

    SettingsSubPages(viewingFile, onBack = { viewingFile = null }) { entry ->
        if (entry != null) {
            YamlEditor(
                file = entry.file,
                canDelete = entry.metadata.canDelete,
                fileSubtitle = entry.metadata.subtitle,
                onDeleted = { viewingFile = null; refresh() },
                onBack = { viewingFile = null }
            )
        } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Rime 配置文件", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val rel = if (currentDir == rootDir) "" else
                                currentDir.absolutePath.removePrefix(rootDir.absolutePath)
                            if (rel.isNotEmpty()) {
                                Text(rel, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    navigationIcon = {
                        if (currentDir == rootDir) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        } else {
                            IconButton(onClick = { currentDir = currentDir.parentFile ?: rootDir }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上级目录")
                            }
                        }
                    },
                    actions = {
                        if (currentDir != rootDir) {
                            IconButton(onClick = { currentDir = rootDir }) {
                                Icon(Icons.Default.Home, contentDescription = "根目录")
                            }
                        }
                        IconButton(onClick = { refresh() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新")
                        }
                        IconButton(onClick = { showExportDialog = true }) {
                            Icon(Icons.Default.IosShare, contentDescription = "导出")
                        }
                        Box {
                            IconButton(
                                onClick = { overflowOpen = true },
                                modifier = Modifier.testTag("rime-browser-more"),
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "更多选项")
                            }
                            DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(
                                                checked = showInternalFiles,
                                                onCheckedChange = null,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text("显示内部文件与词库")
                                        }
                                    },
                                    onClick = {
                                        showInternalFiles = !showInternalFiles
                                        overflowOpen = false
                                    },
                                    modifier = Modifier.testTag("rime-browser-toggle-internal"),
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    )
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (activeFilterSchemaId != null && currentDir == rootDir) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth().testTag("rime-browser-filter-banner"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "已筛选「${activeFilterSchemaName ?: activeFilterSchemaId}」的关联文件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                activeFilterSchemaId = null
                                activeFilterSchemaName = null
                            }) {
                                Text("显示全部")
                            }
                        }
                    }
                } else if (hiddenCount > 0 && currentDir == rootDir) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "已隐藏 $hiddenCount 项内部维护文件、编译产物与用户学习词库（受保护）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { showInternalFiles = true }) {
                                Text("显示")
                            }
                        }
                    }
                }
                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (activeFilterSchemaId != null) "未找到该方案的配置文件" else "空目录",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    val listState = rememberLazyListState()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .settingsGutterScroll(listState)
                            .fillMaxSize()
                            .testTag("rime-browser-list"),
                    ) {
                        items(entries, key = { currentDir.absolutePath + "/" + it.name }) { entry ->
                            FileEntryRow(
                                entry = entry,
                                onView = {
                                    if (entry.isDirectory) {
                                        currentDir = entry.file
                                    } else if (entry.name.endsWith(".bin") || entry.name.endsWith(".gram")) {
                                        com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "不支持打开二进制文件", Toast.LENGTH_SHORT).show()
                                    } else {
                                        viewingFile = entry
                                    }
                                },
                                onDelete = {
                                    if (entry.metadata.canDelete) showDeleteDialog = entry
                                },
                                onShare = {
                                    RimeExportManager.shareSingleFile(context, entry.file)
                                }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 72.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                    }
                }
            }
        }
        }
    }

    showDeleteDialog?.let { entry ->
        val file = entry.file
        val isDir = file.isDirectory
        AlertDialog(
            onDismissRequest = { showDeleteDialog = null },
            title = { Text(if (isDir) "删除目录" else "删除文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("确定删除「${file.name}」？")
                    Text(
                        text = entry.metadata.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isDir) {
                        Text(
                            text = "目录内的所有内容将被删除，且不可恢复。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { deleteFile(entry) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = null }) {
                    Text("取消")
                }
            }
        )
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("导出 Rime 配置") },
            text = {
                Column {
                    Text("选择导出范围：")
                    Spacer(Modifier.height(12.dp))
                    ExportMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { exportMode = mode }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = exportMode == mode,
                                onClick = { exportMode = mode }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (exportMode == ExportMode.CONFIG_ONLY)
                            "不含编译生成的文件"
                        else
                            "包含全部文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExportDialog = false
                        exportInProgress = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                RimeExportManager.exportArchive(context, exportMode)
                            }
                            exportInProgress = false
                            result.fold(
                                onSuccess = { exportResult ->
                                    snackbarHostState.showSnackbar(com.kingzcheung.xime.ui.i18n.UiTexts.text(context, "已保存到 Downloads/${exportResult.fileName}"))
                                },
                                onFailure = { error ->
                                    val kept = (error as? com.kingzcheung.xime.settings.ExportSaveException)?.kept
                                    if (kept != null) {
                                        // 没存进「下载」：说清楚，并让用户把留在应用里的备份包分享出去
                                        val action = snackbarHostState.showSnackbar(
                                            com.kingzcheung.xime.ui.i18n.UiTexts.text(context, "没能保存到「下载」文件夹，备份包已留在应用里"), actionLabel = com.kingzcheung.xime.ui.i18n.UiTexts.text(context, "分享"),
                                            duration = androidx.compose.material3.SnackbarDuration.Long)
                                        if (action == androidx.compose.material3.SnackbarResult.ActionPerformed)
                                            runCatching { RimeExportManager.shareSingleFile(context, kept) }
                                    } else snackbarHostState.showSnackbar(com.kingzcheung.xime.ui.i18n.UiTexts.text(context, "导出失败: ${error.message}"))
                                }
                            )
                        }
                    },
                    enabled = !exportInProgress
                ) {
                    Text(if (exportInProgress) "导出中..." else "开始导出")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showExportDialog = false },
                    enabled = !exportInProgress
                ) {
                    Text("取消")
                }
            }
        )
    }

    if (exportInProgress) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("导出中") },
            text = { Text("正在打包 Rime 配置…") },
            confirmButton = {}
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YamlEditor(
    file: File,
    canDelete: Boolean = true,
    fileSubtitle: String = "",
    onDeleted: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isEditing by remember { mutableStateOf(false) }
    var isModified by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<CodeEditor?>(null) }
    var textLength by remember { mutableIntStateOf(0) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loadedSnapshot by remember { mutableStateOf<com.kingzcheung.xime.settings.RimeFileEditorStorage.Snapshot?>(null) }
    var externalConflictInfo by remember { mutableStateOf<com.kingzcheung.xime.settings.RimeFileEditorStorage.SaveResult.ExternalConflict?>(null) }
    // xime.yaml / xime.custom.yaml 是 CyIME 自己的键盘配置，Rime 不读：保存或删除后马上重读，
    // 不用再去点「应用方案更改」（那一步会重新部署整个 Rime）。删除后页面就退出，不挂在页面协程上。
    val keyboardConfig = file.name == "xime.custom.yaml" || file.name == "xime.yaml"
    fun reloadKeyboardConfig() {
        if (!keyboardConfig) return
        val appContext = context.applicationContext
        Thread { runCatching { KeysConfigHelper.loadConfig(appContext) } }.start()
    }

    // A82：安装包自带的文件，说清改了以后什么时候会换成新版、长期改法写哪份补丁文件、怎么要回原版。
    val bundledPatchFile = remember(file) {
        val rimeDir = File(context.filesDir, "rime").canonicalFile
        val relative = runCatching { file.canonicalFile.relativeTo(rimeDir).invariantSeparatorsPath }.getOrNull()
        val manifest = runCatching {
            context.assets.open("rime-bundled-manifest.tsv").bufferedReader().use { it.readText() }
        }.getOrNull()
        if (relative == null || relative.startsWith("..") || manifest == null ||
            !com.kingzcheung.xime.settings.BundledRimeSync.isBundled(manifest, relative)) null
        else com.kingzcheung.xime.settings.BundledRimeSync.customFileFor(relative).orEmpty()
    }

    LaunchedEffect(file, reloadNonce) {
        loadError = null
        loadedSnapshot = null
        isEditing = false
        isModified = false
        when (val loaded = withContext(Dispatchers.IO) { com.kingzcheung.xime.settings.RimeFileEditorStorage.load(file) }) {
            is com.kingzcheung.xime.settings.RimeFileEditorStorage.LoadResult.Success -> {
                loadedSnapshot = loaded.snapshot
                editor?.let { ed ->
                    ed.editable = false
                    ed.setText(loaded.snapshot.text)
                }
            }
            is com.kingzcheung.xime.settings.RimeFileEditorStorage.LoadResult.Failure -> {
                loadError = loaded.reason
            }
        }
    }

    // 保存前检查 YAML（#844）：读不了（同一层两个 patch: 之类）时先说哪一行，用户点「仍然保存」才存。
    var yamlProblem by remember { mutableStateOf<String?>(null) }
    fun save(forceYaml: Boolean = false, forceOverwriteExternal: Boolean = false) {
        val snapshot = loadedSnapshot ?: return
        if (loadError != null || isSaving) return
        val content = editor?.text?.toString() ?: return
        if (!forceYaml && file.name.endsWith(".yaml", ignoreCase = true)) {
            com.kingzcheung.xime.settings.RimeYamlCheck.problem(content)?.let { yamlProblem = it; return }
        }
        isSaving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                com.kingzcheung.xime.settings.RimeFileEditorStorage.save(
                    file = file,
                    content = content,
                    expected = snapshot,
                    forceOverwriteExternal = forceOverwriteExternal,
                )
            }
            isSaving = false
            when (result) {
                is com.kingzcheung.xime.settings.RimeFileEditorStorage.SaveResult.Success -> {
                    loadedSnapshot = result.snapshot
                    com.kingzcheung.xime.rime.RimeConfigHelper.requireFullStart(context)
                    isModified = (editor?.text?.toString() ?: content) != content
                    reloadKeyboardConfig()
                    com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                        context,
                        if (keyboardConfig) "已保存，键盘已更新" else "已保存",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                is com.kingzcheung.xime.settings.RimeFileEditorStorage.SaveResult.ExternalConflict -> {
                    externalConflictInfo = result
                }
                is com.kingzcheung.xime.settings.RimeFileEditorStorage.SaveResult.Failure -> {
                    com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, result.reason, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    externalConflictInfo?.let { conflict ->
        AlertDialog(
            onDismissRequest = { externalConflictInfo = null },
            title = { Text("文件已被外部修改") },
            text = {
                val detail = if (conflict.currentLength == 0L && conflict.currentLastModified == 0L) {
                    "读取后该文件已被外部删除或移动。继续保存会重新写入当前编辑器内容。"
                } else {
                    "读取后磁盘上的文件已变化（当前 ${formatSize(conflict.currentLength)}，更新于 ${dateFormat.format(Date(conflict.currentLastModified))}）。直接保存会覆盖外部更改。"
                }
                Text(detail)
            },
            confirmButton = {
                TextButton(onClick = {
                    externalConflictInfo = null
                    reloadNonce++
                }) { Text("重新读取") }
            },
            dismissButton = {
                TextButton(onClick = {
                    externalConflictInfo = null
                    save(forceYaml = true, forceOverwriteExternal = true)
                }) {
                    Text("覆盖保存", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    yamlProblem?.let { problem ->
        AlertDialog(
            onDismissRequest = { yamlProblem = null },
            title = { Text("这份配置读不了") },
            text = { Text("$problem\n\n照这样保存，下次部署可能失败。") },
            confirmButton = {
                TextButton(onClick = { yamlProblem = null }) { Text("回去改") }
            },
            dismissButton = {
                TextButton(onClick = { yamlProblem = null; save(forceYaml = true) }) {
                    Text("仍然保存", color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除文件") },
            text = { Text("删除「${file.name}」？删除后不能恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    file.delete()
                    com.kingzcheung.xime.rime.RimeConfigHelper.requireFullStart(context)
                    reloadKeyboardConfig()
                    com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "已删除: ${file.name}", Toast.LENGTH_SHORT).show()
                    onDeleted()
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }

    val textmateReady = remember {
        try {
            val appCtx = context.applicationContext
            FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(appCtx.assets))
            val themeReg = ThemeRegistry.getInstance()
            themeReg.loadTheme(
                ThemeModel(
                    IThemeSource.fromInputStream(
                        FileProviderRegistry.getInstance().tryGetInputStream("textmate/themes/light.json"),
                        "light.json", null
                    ), "Light"
                )
            )
            themeReg.setTheme("Light")
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
            true
        } catch (_: Exception) {
            false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sizeStr = formatSize(file.length())
                        val dateStr = dateFormat.format(Date(file.lastModified()))
                        val flag = if (isModified) " · 未保存" else ""
                        val subtitlePrefix = if (fileSubtitle.isNotEmpty()) "$fileSubtitle · " else ""
                        Text("$subtitlePrefix$sizeStr · $dateStr$flag",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (isModified) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    val canEditLoaded = loadedSnapshot != null && loadError == null
                    if (isEditing && canEditLoaded) {
                        IconButton(onClick = { save() }, enabled = !isSaving) {
                            Icon(Icons.Default.Check, contentDescription = "保存",
                                tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (canEditLoaded) {
                        IconButton(onClick = {
                            isEditing = !isEditing
                            editor?.editable = isEditing
                        }, enabled = !isSaving) {
                            Icon(
                                if (isEditing) Icons.Default.Visibility else Icons.Default.Edit,
                                contentDescription = if (isEditing) "预览" else "编辑",
                                tint = if (isEditing) MaterialTheme.colorScheme.primary
                                       else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (canDelete) {
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "删除",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
        ) {
            Column(Modifier.fillMaxSize()) {
                if (bundledPatchFile != null) {
                    Column(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text("安装包自带的文件：改了会一直保留，只有新版本改了这份文件时才换成新版，你改的那份先备份。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        if (bundledPatchFile.isNotEmpty()) Text("长期改法：写进 $bundledPatchFile（patch:），版本更新也不受影响。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text("要回原版：删掉这份文件，再点「重新部署(修复)」。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
                val currentSnapshot = loadedSnapshot
                val currentError = loadError
                when {
                    currentError != null -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = currentError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { reloadNonce++ }) {
                                Text("重新读取")
                            }
                        }
                    }
                    currentSnapshot == null -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    else -> {
                        AndroidView(
                            factory = { ctx ->
                                CodeEditor(ctx).apply {
                                    editable = isEditing
                                    typefaceText = Typeface.MONOSPACE
                                    setText(currentSnapshot.text)
                                    setTextSize(12f)
                                    tabWidth = 4
                                    isLineNumberEnabled = true
                                    isWordwrap = false
                                    isHighlightCurrentLine = false
                                    nonPrintablePaintingFlags = 0
                                    getComponent(Magnifier::class.java).setEnabled(false)

                                    if (textmateReady) {
                                        colorScheme = TextMateColorScheme.create(ThemeRegistry.getInstance())
                                        setEditorLanguage(TextMateLanguage.create("source.yaml", false))
                                    }

                                    subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                                        textLength = text.toString().length
                                        isModified = text.toString() != (loadedSnapshot?.text ?: "")
                                    }

                                    editor = this
                                }
                            },
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                    }
                }
            }
        }
    }
}

private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileEntryRow(entry: FileEntry, onView: () -> Unit, onDelete: () -> Unit, onShare: () -> Unit = {}) {
    val meta = entry.metadata
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rime-file-row:${entry.name}")
            .clickable(onClick = onView),
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(
                        when {
                            !meta.canDelete -> MaterialTheme.colorScheme.surfaceContainerHighest
                            entry.isDirectory -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                    contentDescription = null,
                    tint = when {
                        !meta.canDelete -> MaterialTheme.colorScheme.onSurfaceVariant
                        entry.isDirectory -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    modifier = Modifier.size(22.dp)
                )
            }
        },
        headlineContent = {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (meta.subtitle.isNotEmpty()) {
                    Text(
                        text = meta.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!meta.canDelete) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                meta.warning?.let { warn ->
                    Text(
                        text = warn,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row {
                    if (!entry.isDirectory && entry.size > 0) {
                        Text(
                            text = formatSize(entry.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(" · ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        text = dateFormat.format(Date(entry.lastModified)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        trailingContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!entry.isDirectory) {
                    IconButton(onClick = onShare) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "分享",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                if (meta.canDelete) {
                    if (!entry.isDirectory) {
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.testTag("rime-file-delete:${entry.name}"),
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "删除",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                } else {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "受保护文件",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .size(18.dp)
                            .testTag("rime-file-protected:${entry.name}"),
                    )
                }
            }
        }
    )
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "%.1f MB".format(bytes.toDouble() / (1024 * 1024))
    }
}
