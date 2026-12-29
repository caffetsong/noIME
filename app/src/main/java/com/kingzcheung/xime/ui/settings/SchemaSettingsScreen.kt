package com.kingzcheung.xime.ui.settings

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.CustomLayoutActivity
import com.kingzcheung.xime.settings.CustomKeyboardLayouts
import com.kingzcheung.xime.settings.DoublePinyinSchemes
import com.kingzcheung.xime.settings.LetterLayouts
import com.kingzcheung.xime.settings.RimeFileCatalog
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SchemaManifestManager
import com.kingzcheung.xime.settings.SchemaMeta
import com.kingzcheung.xime.settings.SchemaSource
import com.kingzcheung.xime.settings.SchemaUninstallImpact
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.LanguagePreferences
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.SchemaInfo
import com.kingzcheung.xime.viewmodel.LocalPackageItem
import com.kingzcheung.xime.viewmodel.SchemaLocalViewModel
import com.kingzcheung.xime.viewmodel.SchemaSettingsViewModel
import com.kingzcheung.xime.ui.menubar.rememberDragOrder
import com.kingzcheung.xime.ui.menubar.dragOrderItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchemaSettingsContent(
    onBack: () -> Unit,
    onNavigateToRimeFileBrowser: () -> Unit = {},
    onOpenSchemaFiles: (schemaId: String, schemaName: String) -> Unit = { _, _ -> onNavigateToRimeFileBrowser() },
    /** 从「语言与方案 › 导入方案」进来：打开页面就接着选文件（用户 11-19：找不到怎么导入）。 */
    startImport: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewModel: SchemaSettingsViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val localViewModel: SchemaLocalViewModel = viewModel()
    val localUiState by localViewModel.uiState.collectAsStateWithLifecycle()
    val importProgress by com.kingzcheung.xime.settings.ImportManager.progress.collectAsStateWithLifecycle()
    // 搜索与来源筛选（全部 / 内置 / 已导入 / 自定义）；点按搜索栏再展开输入框，避免进页自动抢焦点弹键盘。
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sourceFilter by rememberSaveable { mutableStateOf<String?>(null) }
    // 方案详情抽屉、语言选择、安全删除自建布局、安全卸载第三方包
    var detailSchema by remember { mutableStateOf<SchemaMeta?>(null) }
    var deleteCustomLayoutTarget by remember { mutableStateOf<SchemaMeta?>(null) }
    var uninstallConfirm by remember { mutableStateOf<Pair<LocalPackageItem, SchemaUninstallImpact>?>(null) }
    // 没写语言的导入方案正在选语言（GitHub #86），现在收进方案详情页操作。
    var languageFor by remember { mutableStateOf<SchemaMeta?>(null) }
    languageFor?.let { target ->
        SchemaLanguageDialog(target, onChosen = { language ->
            languageFor = null
            viewModel.setSchemaLanguage(target.schemaId, language)
            if (detailSchema?.schemaId == target.schemaId) {
                detailSchema = detailSchema?.copy(
                    language = language ?: InputLanguage.UNSPECIFIED,
                    languageChosen = true,
                )
            }
        }, onDismiss = { languageFor = null })
    }
    var englishEnabled by remember { mutableStateOf(InputLanguage.ENGLISH in LanguagePreferences.enabled(context)) }
    var modeOrderRevision by remember { mutableIntStateOf(0) }
    // F6: 从方案市场/导入返回时自动重扫描，新装方案立即出现
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refresh()
        localViewModel.loadLocalPackages()
        englishEnabled = InputLanguage.ENGLISH in LanguagePreferences.enabled(context)
        modeOrderRevision++
    }
    // 导入完成后刷新方案包；有同名文件没装上的，接着问用户（弹「更新共用文件」）。
    LaunchedEffect(Unit) {
        viewModel.importCompleted.collect { result ->
            localViewModel.loadLocalPackages()
            result?.pendingPackageId?.let { localViewModel.installImported(it, result.pendingName) }
        }
    }
    // 方案包装好或卸掉后，上面的方案列表跟着刷新。
    LaunchedEffect(localUiState.installingId, localUiState.packages) {
        if (localUiState.installingId == null) viewModel.refresh()
    }
    var showImportWarning by remember { mutableStateOf(false) }
    var dontShowImportWarning by remember { mutableStateOf(false) }
    var pendingImportAction by remember { mutableStateOf<() -> Unit>({}) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        for (uri in uris) {
            viewModel.importSchemaFile(uri)
        }
    }

    // 导入前说清楚认哪些文件、导入后去哪里；看过可勾「不再显示」，以后点「导入方案」直接选文件。
    if (showImportWarning) {
        AlertDialog(
            onDismissRequest = {
                showImportWarning = false
            },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text("导入方案", fontWeight = FontWeight.SemiBold)
            },
            text = {
                Column {
                    Text("可以导入：", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "· Rime 方案压缩包(.zip、.tar.gz)\n" +
                            "· 单个方案或词库文件(.schema.yaml、.dict.yaml)\n" +
                            "· 方案要用的语法模型(.gram)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "导入后自动安装启用，同名文件会先问你。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingsJumpText(
                        "五笔等常用方案在「扩展 › 方案」里获取。",
                        jumps = listOf("扩展 › 方案"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // 11-18 实测（公开短信 2000 句）：自带拼音装上词组模型后，26 键和双拼首选与万象（带它的语法模型）打平，
                    // 九键、生僻词明显更准；雾凇原版、白霜、朙月都不如自带。别让人为了准确率去导入。
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "推荐自带拼音，装上整句模型后更准。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { dontShowImportWarning = !dontShowImportWarning }
                    ) {
                        Checkbox(checked = dontShowImportWarning, onCheckedChange = { dontShowImportWarning = it })
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("不再显示", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (dontShowImportWarning) SettingsPreferences.setSchemaImportWarningDismissed(context, true)
                        showImportWarning = false
                        pendingImportAction()
                    }
                ) { Text("选择文件") }
            },
            dismissButton = {
                TextButton(onClick = { showImportWarning = false }) {
                    Text("取消")
                }
            }
        )
    }

    fun requireImportWarning(action: () -> Unit) {
        if (SettingsPreferences.isSchemaImportWarningDismissed(context)) {
            action()
        } else {
            pendingImportAction = action
            showImportWarning = true
        }
    }
    // 只在刚进来时开一次；选完文件回到这页、转屏都不再弹。
    var startImportHandled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(startImport) {
        if (startImport && !startImportHandled) {
            startImportHandled = true
            requireImportWarning { importLauncher.launch(arrayOf("*/*")) }
        }
    }

    LaunchedEffect(uiState.toastMessage) {
        uiState.toastMessage?.let { message ->
            com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    LaunchedEffect(localUiState.toastMessage) {
        localUiState.toastMessage?.let { message ->
            if ('\n' in message) viewModel.reportImport(message)
            else com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, message, Toast.LENGTH_SHORT).show()
            localViewModel.clearToast()
        }
    }

    uiState.importReport?.let { report ->
        AlertDialog(
            onDismissRequest = viewModel::clearImportReport,
            title = { Text("方案导入结果") },
            text = { Text(report, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = viewModel::clearImportReport) { Text("知道了") } },
        )
    }

    if (localUiState.conflictPackageId != null) {
        val userConfigConflicts = localUiState.conflictingFiles.filter {
            SchemaManifestManager.isImportableUserConfig(it.fileName)
        }
        val regularConflicts = localUiState.conflictingFiles.filterNot {
            SchemaManifestManager.isImportableUserConfig(it.fileName)
        }
        var keepUserConfig by remember(localUiState.conflictPackageId) {
            mutableStateOf(localUiState.canKeepUserConfigOnConflict)
        }
        AlertDialog(
            onDismissRequest = { localViewModel.cancelConflictInstall() },
            title = {
                Text(
                    when {
                        userConfigConflicts.isNotEmpty() && regularConflicts.isNotEmpty() -> "更新共用文件与个人配置"
                        userConfigConflicts.isNotEmpty() -> "覆盖已有个人配置"
                        else -> "更新共用文件"
                    }
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val message = buildString {
                        if (userConfigConflicts.isNotEmpty()) {
                            append("以下个人配置会被整份替换（可能影响键盘布局绑定、键帽、手势或主题）：\n")
                            append(userConfigConflicts.joinToString("、") { it.fileName })
                            append("\n原文件会先备份到应用内部历史版本，但卸载新方案不会自动恢复个人配置。")
                        }
                        if (regularConflicts.isNotEmpty()) {
                            if (isNotEmpty()) append("\n\n")
                            append("以下 ${regularConflicts.size} 个同名文件会先备份再更新：\n")
                            append(regularConflicts.joinToString("、") { it.fileName })
                            append("\n卸载新方案时会恢复原文件。")
                        }
                    }
                    Text(message)
                    if (localUiState.canKeepUserConfigOnConflict) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { keepUserConfig = !keepUserConfig },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = keepUserConfig,
                                onCheckedChange = { keepUserConfig = it },
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "保留已有个人配置，仅安装其余文件",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { localViewModel.confirmInstallWithReplace(keepUserConfig = keepUserConfig) }) {
                    Text(if (keepUserConfig) "保留并安装" else "备份并更新")
                }
            },
            dismissButton = {
                TextButton(onClick = { localViewModel.cancelConflictInstall() }) {
                    Text("取消")
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("已安装的方案") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { requireImportWarning { importLauncher.launch(arrayOf("*/*")) } }) {
                        Text("导入方案", style = MaterialTheme.typography.labelMedium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            val installedIds = uiState.allSchemas.map { it.schemaId }.toSet()
            val visibleSchemas = uiState.allSchemas.filter {
                com.kingzcheung.xime.settings.CyimeInputDefaults.hasIndependentToggle(it.schemaId, installedIds)
            }
            val schemaById = visibleSchemas.associateBy { it.schemaId }
            val fullOrder = remember(uiState.allSchemas, modeOrderRevision) {
                orderedInstalledModeIds(context, uiState.allSchemas)
            }
            val enabledIds = uiState.enabledSchemas.toSet()
            val importedPackageBySchema = uiState.owningPackageBySchema
            val bundledSchemaIds = uiState.bundledSchemaIds
            fun sourceOf(schema: SchemaMeta): SchemaSource = SchemaSource.of(
                schemaId = schema.schemaId,
                isBundled = schema.schemaId in bundledSchemaIds,
                isCustomLayout = schema.schemaId.startsWith("custom_pinyin_"),
                isCustomDoublePinyin = DoublePinyinSchemes.isCustom(schema.schemaId) ||
                    (DoublePinyinSchemes.isT9(schema.schemaId) && DoublePinyinSchemes.isCustom(schema.schemaId.removeSuffix(com.kingzcheung.xime.settings.DoublePinyinScheme.T9_SUFFIX))),
                isImportedPackage = schema.schemaId in importedPackageBySchema,
            )
            val activeFilter = sourceFilter?.let { runCatching { SchemaSource.valueOf(it) }.getOrNull() }
            val trimmedQuery = searchQuery.trim()
            fun matchesFilter(id: String, schema: SchemaMeta): Boolean {
                val src = if (id == InputModes.ENGLISH) SchemaSource.BUILTIN else sourceOf(schema)
                if (activeFilter != null && src != activeFilter) return false
                if (trimmedQuery.isEmpty()) return true
                val info = schema.toSchemaInfo()
                return info.cleanDisplayName.contains(trimmedQuery, ignoreCase = true) ||
                    schema.name.contains(trimmedQuery, ignoreCase = true) ||
                    schema.schemaId.contains(trimmedQuery, ignoreCase = true) ||
                    info.profile.summary.contains(trimmedQuery, ignoreCase = true) ||
                    info.profile.language.displayName.contains(trimmedQuery, ignoreCase = true)
            }
            fun requestSafeUninstall(pkg: LocalPackageItem) {
                scope.launch {
                    val impact = withContext(Dispatchers.IO) {
                        RimeFileCatalog.analyzePackageUninstallImpact(context, pkg.packageId, pkg.displayName)
                    }
                    uninstallConfirm = pkg to impact
                }
            }
            // 按语言分组，语言的先后和「语言与方案」一样（中文、英文、日语…）；同一语言里照旧按拖动的顺序。
            val languageRank = remember(modeOrderRevision) { InputModes.languageRank(context) }
            fun rankOf(id: String) = languageRank(if (id == InputModes.ENGLISH) InputLanguage.ENGLISH
                else schemaById[id]?.toSchemaInfo()?.profile?.language ?: InputLanguage.UNSPECIFIED)
            val savedEnabledIds = fullOrder.filter { id ->
                (id == InputModes.ENGLISH && englishEnabled) || (id in enabledIds && id in schemaById)
            }.sortedBy(::rankOf)
            val dragOrder = rememberDragOrder(savedEnabledIds) { reordered ->
                if (reorderEnabledModes(context, uiState.allSchemas, enabledIds, englishEnabled, reordered)) modeOrderRevision++
            }
            val filtering = activeFilter != null || trimmedQuery.isNotEmpty()
            val orderedEnabledIds = dragOrder.order.filter { id ->
                val schema = if (id == InputModes.ENGLISH) SchemaMeta(id, "英文") else schemaById[id] ?: return@filter false
                matchesFilter(id, schema)
            }
            // 和词库、布局管理同一套：顶部搜索 + 来源筛选，分组列表干净无杂乱版本号与裸按钮。
            LazyColumn(
                state = dragOrder.list,
                modifier = Modifier.settingsGutterScroll(dragOrder.list)
                    .weight(1f)
                    .padding(horizontal = 16.dp),
            ) {
                item(key = "schema-search-filter") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (searchActive || searchQuery.isNotEmpty()) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("搜索方案名称、布局或语言…") },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(onClick = { searchQuery = ""; searchActive = false }) {
                                        Icon(Icons.Default.Close, contentDescription = "关闭搜索")
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("schema-search-input"),
                            )
                        } else {
                            androidx.compose.material3.Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { searchActive = true }
                                    .testTag("schema-search-bar"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = "搜索方案名称、布局或语言…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = activeFilter == null,
                                onClick = { sourceFilter = null },
                                label = { Text("全部") },
                                modifier = Modifier.testTag("schema-filter:all"),
                            )
                            SchemaSource.entries.forEach { src ->
                                FilterChip(
                                    selected = activeFilter == src,
                                    onClick = { sourceFilter = if (activeFilter == src) null else src.name },
                                    label = { Text(src.label) },
                                    modifier = Modifier.testTag("schema-filter:${src.name.lowercase()}"),
                                )
                            }
                        }
                    }
                }
                // 整个部署没过时写在最上面（不弹框）；个别方案没生效的原因写在那个方案的行里。
                uiState.deployReport?.let { report ->
                    item(key = "deploy-report") {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("schema-deploy-report"),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(report, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { viewModel.clearDeployReport() }) { Text("知道了") }
                        }
                    }
                }
                // 启用着、这台设备上却没有方案文件的（从备份恢复了启用记录，导入方案的文件没跟过来）：
                // 列表里没有它那一行，没生效的原因写在这里，可以直接停用。
                uiState.schemaProblems.filterKeys { it in enabledIds && it !in installedIds && it != InputModes.ENGLISH }
                    .forEach { (id, reason) ->
                        item(key = "schema-missing-$id") {
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("schema-missing-$id"),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("$id：$reason", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { viewModel.toggleSchema(SchemaMeta(id, id)) }) { Text("停用") }
                            }
                        }
                    }
                item {
                    SettingsGroupTitle("已启用的方案", Modifier.padding(top = 8.dp))
                }

                if (orderedEnabledIds.isEmpty()) {
                    item {
                        Text(
                            text = if (filtering) "没有匹配的已启用方案" else "暂未启用任何方案",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }

                itemsIndexed(orderedEnabledIds, key = { _, id -> id }) { row, id ->
                    val isEnglish = id == InputModes.ENGLISH
                    val schema = if (isEnglish) SchemaMeta(id, "英文") else schemaById.getValue(id)
                    val src = if (isEnglish) SchemaSource.BUILTIN else sourceOf(schema)
                    SchemaToggleItem(
                        schema = schema,
                        enabled = true,
                        isCompiled = isEnglish || SchemaManager.isSchemaCompiled(context, id),
                        status = if (isEnglish) null else SchemaApplyStatus.of(id, enabled = true,
                            applying = uiState.isApplying || uiState.isDeploying, uiState.deployedSchemas, uiState.schemaProblems),
                        isCurrent = !isEnglish && id == uiState.currentSchema,
                        onToggle = { if (!isEnglish) viewModel.toggleSchema(schema) },
                        onSelect = { if (!isEnglish) viewModel.selectSchema(schema) },
                        onOpenDetail = { detailSchema = schema },
                        source = src,
                        isBuiltIn = isEnglish,
                        isDragging = dragOrder.dragging == id,
                        isDropTarget = false,
                        reorderModifier = dragOrderItem(dragOrder, id, !filtering && orderedEnabledIds.size > 1),
                        groupIndex = row,
                        groupSize = orderedEnabledIds.size,
                    )
                }

                item {
                    SettingsNote("长按可在同一语言里排序，点右侧菜单查看详情、改语言或管理关联文件。",
                        Modifier.padding(top = 4.dp))
                    SettingsNote("语言的先后和默认组合在「语言与方案」里改，启停方案后自动生效。",
                        jumps = listOf("语言与方案"))
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // 关着的方案按来源与关键词筛选后统一列出。
                val disabledAll = visibleSchemas
                    .filter { it.schemaId !in uiState.enabledSchemas && matchesFilter(it.schemaId, it) }
                    .sortedBy { rankOf(it.schemaId) }
                    .sortedBy { it.schemaId !in com.kingzcheung.xime.settings.CyimeInputDefaults.listedWhenOff }

                item {
                    SettingsGroupTitle("未启用的方案（${disabledAll.size}）", Modifier.padding(top = 4.dp))
                }

                // 关掉一个方案的那一帧，上面拖动排序的列表还没更新，同一个 id 会在两段里各出现一次；关着的行加前缀，key 不撞（11-03 关自然码崩溃）。
                itemsIndexed(disabledAll, key = { _, schema -> "off:${schema.schemaId}" }) { row, schema ->
                    SchemaToggleItem(
                        schema = schema,
                        enabled = false,
                        isCompiled = SchemaManager.isSchemaCompiled(context, schema.schemaId),
                        isCurrent = false,
                        onToggle = { viewModel.toggleSchema(schema) },
                        onSelect = { detailSchema = schema },
                        onOpenDetail = { detailSchema = schema },
                        source = sourceOf(schema),
                        groupIndex = row,
                        groupSize = disabledAll.size,
                    )
                }

                if (disabledAll.isEmpty()) {
                    item {
                        Text(
                            text = if (filtering) "没有匹配的未启用方案" else "没有其他可用方案",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }
                // 导入和从「扩展 › 方案」获取的方案包：卸载前做共享依赖与用户数据安全检查。
                val packages = localUiState.packages.filterNot { it.packageId == "builtin" }
                if (packages.isNotEmpty() && !filtering) {
                    // 以前导入、当时没存下自带标点表的包：一次性提示，不弹框，可以关；只有受影响的包才出现（#1139）。
                    packages.filter { it.missingPunctuation && localUiState.installingId != it.packageId }.forEach { pkg ->
                        item(key = "package-punctuation:${pkg.packageId}") {
                            Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("package-punctuation-hint")) {
                                Text("「${pkg.displayName}」可以用上自带的标点",
                                    style = MaterialTheme.typography.bodyMedium)
                                Text("这个包是以前导入的，当时没有存下它自带的标点表。重新安装一次，包里的方案就用它自己的标点；碰到你改过的配置会先问你。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row {
                                    TextButton(onClick = { localViewModel.installPackage(pkg) }) { Text("重新安装") }
                                    TextButton(onClick = { localViewModel.dismissPunctuationHint(pkg) }) { Text("不再提示") }
                                }
                            }
                        }
                    }
                    item { SettingsGroupTitle("导入和下载的方案包", Modifier.padding(top = 8.dp)) }
                    itemsIndexed(packages, key = { _, pkg -> "package:${pkg.packageId}" }) { row, pkg ->
                        SettingsGroupRow(row, packages.size) {
                            SchemaPackageRow(
                                item = pkg,
                                installing = localUiState.installingId == pkg.packageId,
                                onInstall = { localViewModel.installPackage(pkg) },
                                onDelete = { localViewModel.deleteDownloaded(pkg) },
                                onUninstall = { requestSafeUninstall(pkg) },
                            )
                        }
                    }
                }
                // 直接看、改 Rime 文件和全量重新部署收纳到「Rime 高级设置」区块。
                item {
                    Spacer(Modifier.height(12.dp))
                    SettingsSection(title = "Rime 高级设置") {
                        SettingsListRow(
                            "Rime 配置文件",
                            "查看或编辑方案配置（内部文件与用户词库默认隐藏并受保护）",
                            Modifier.clickable(onClick = onNavigateToRimeFileBrowser),
                        ) {}
                        SettingsRowDivider()
                        SettingsListRow(
                            "重新部署（修复）",
                            "仅在手动修改配置文件或编译异常时使用",
                            Modifier.clickable(enabled = !uiState.isDeploying) { viewModel.deploySchema() },
                        ) {
                            if (uiState.isDeploying) {
                                CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp).size(18.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }

            // 方案详情底部抽屉
            detailSchema?.let { target ->
                val isEnglish = target.schemaId == InputModes.ENGLISH
                val latest = if (isEnglish) target else (schemaById[target.schemaId] ?: target)
                val targetEnabled = isEnglish || latest.schemaId in enabledIds
                val targetCurrent = !isEnglish && latest.schemaId == uiState.currentSchema
                val targetCompiled = isEnglish || SchemaManager.isSchemaCompiled(context, latest.schemaId)
                val targetSource = if (isEnglish) SchemaSource.BUILTIN else sourceOf(latest)
                val pkgId = importedPackageBySchema[latest.schemaId]
                val related = remember(latest.schemaId, latest.dependencies) {
                    if (isEnglish) emptySet()
                    else RimeFileCatalog.relatedFileNames(SchemaManager.getRimeDir(context), latest)
                }
                SchemaDetailSheet(
                    schema = latest,
                    source = targetSource,
                    enabled = targetEnabled,
                    isCurrent = targetCurrent,
                    isCompiled = targetCompiled,
                    isBuiltInEnglish = isEnglish,
                    relatedFiles = related,
                    owningPackageId = pkgId,
                    onDismiss = { detailSchema = null },
                    onToggleEnabled = {
                        viewModel.toggleSchema(latest)
                        detailSchema = null
                    },
                    onSetCurrent = {
                        viewModel.selectSchema(latest)
                        detailSchema = null
                    },
                    onChooseLanguage = { languageFor = latest },
                    onEditCustomLayout = {
                        detailSchema = null
                        context.startActivity(
                            Intent(context, CustomLayoutActivity::class.java)
                                .putExtra(CustomLayoutActivity.EXTRA_EDIT_LAYOUT_ID, latest.schemaId)
                        )
                    },
                    onDeleteCustomLayout = {
                        detailSchema = null
                        deleteCustomLayoutTarget = latest
                    },
                    onCopyBuiltinLayout = {
                        detailSchema = null
                        context.startActivity(
                            Intent(context, CustomLayoutActivity::class.java)
                                .putExtra(CustomLayoutActivity.EXTRA_COPY_BUILTIN_ID, latest.schemaId)
                        )
                    },
                    onUninstallPackage = {
                        detailSchema = null
                        val pkg = localUiState.packages.firstOrNull { it.packageId == pkgId }
                            ?: pkgId?.let { LocalPackageItem(it, latest.toSchemaInfo().cleanDisplayName, "", downloaded = false, installed = true) }
                        if (pkg != null) requestSafeUninstall(pkg)
                    },
                    onViewRelatedFiles = {
                        detailSchema = null
                        onOpenSchemaFiles(latest.schemaId, latest.toSchemaInfo().cleanDisplayName)
                    },
                )
            }

            // 在方案管理页直接删除自建布局的安全确认框
            deleteCustomLayoutTarget?.let { target ->
                val usedBy = CustomLayoutUsageResolver.usedByLabels(
                    layoutId = target.schemaId,
                    currentSchema = uiState.currentSchema,
                    enabledSchemas = uiState.enabledSchemas,
                    letterLanguages = LetterLayouts.languagesUsing(context, target.schemaId),
                )
                DeleteCustomLayoutDialog(
                    layoutName = target.toSchemaInfo().cleanDisplayName,
                    usedBy = usedBy,
                    onConfirm = {
                        deleteCustomLayoutTarget = null
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    CustomKeyboardLayouts.delete(context, target.schemaId)
                                    com.kingzcheung.xime.rime.SchemaChangeApplier.request(context)
                                }
                            }.onSuccess {
                                com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                                    context, "已删除「${target.toSchemaInfo().cleanDisplayName}」", Toast.LENGTH_SHORT
                                ).show()
                                viewModel.refresh()
                            }.onFailure { err ->
                                com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                                    context, "删除失败：${err.message}", Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onDismiss = { deleteCustomLayoutTarget = null },
                )
            }

            // 第三方方案包安全卸载确认框
            uninstallConfirm?.let { (pkg, impact) ->
                SafePackageUninstallDialog(
                    impact = impact,
                    onConfirm = {
                        uninstallConfirm = null
                        localViewModel.uninstall(pkg)
                    },
                    onDismiss = { uninstallConfirm = null },
                )
            }

            importProgress?.let { progress ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("schema-importing")) {
                    Text(when (progress.percent) {
                        null -> "正在导入「${progress.name}」…"
                        100 -> "正在安装「${progress.name}」…"
                        else -> "正在导入「${progress.name}」 ${progress.percent}%"
                    }, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    val percent = progress.percent
                    if (percent == null || percent == 100) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
            }

            // 以前这里是「应用方案更改」按钮，要用户自己点（#340）；现在改动自动应用，只在应用时显示一行进度。
            if (uiState.isApplying || uiState.isDeploying) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("schema-applying"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(if (uiState.isDeploying) "正在重新部署…" else "正在应用方案更改…",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

internal fun orderedInstalledModeIds(context: Context, schemas: List<SchemaMeta>): List<String> =
    InputModes.ordered(context, schemas.map { schema ->
        schema.toSchemaInfo()
    }).map { it.schemaId }

/** Keep inactive modes in their saved slots while reordering the visible cards. */
internal fun reorderEnabledModes(context: Context, schemas: List<SchemaMeta>, enabledIds: Set<String>,
    englishEnabled: Boolean, reordered: List<String>): Boolean {
    val installedIds = schemas.map { it.schemaId }.toSet()
    val visibleIds = schemas.filter {
        com.kingzcheung.xime.settings.CyimeInputDefaults.hasIndependentToggle(it.schemaId, installedIds)
    }.mapTo(mutableSetOf()) { it.schemaId }
    val fullOrder = orderedInstalledModeIds(context, schemas)
    val enabledOrder = fullOrder.filter { id ->
        (id == InputModes.ENGLISH && englishEnabled) || (id in enabledIds && id in visibleIds)
    }
    return InputModes.saveReorderedModes(context, fullOrder, enabledOrder, reordered)
}

@Composable
internal fun SchemaToggleItem(
    schema: SchemaMeta,
    enabled: Boolean,
    isCompiled: Boolean,
    isCurrent: Boolean,
    onToggle: () -> Unit,
    onSelect: () -> Unit,
    isBuiltIn: Boolean = false,
    /** 没写语言的导入方案：已收进方案详情页修改语言，保留参数兼容调用方。 */
    onChooseLanguage: () -> Unit = {},
    onOpenDetail: () -> Unit = onChooseLanguage,
    source: SchemaSource = SchemaSource.of(schema.schemaId),
    reorderModifier: Modifier = Modifier,
    isDragging: Boolean = false,
    isDropTarget: Boolean = false,
    /** 在同一张卡片里的第几行、共几行（见 SettingsGroupRow）；单独一行时四角都圆。正拖着的那行单独浮起、四角圆。 */
    groupIndex: Int = 0,
    groupSize: Int = 1,
    /** 开着的方案应用得怎么样（已生效、正在应用、没生效及原因）；关着的方案为 null。 */
    status: SchemaApplyStatus? = null,
) {
    val radius = 12.dp
    val top = if (isDragging || groupIndex == 0) radius else 0.dp
    val bottom = if (isDragging || groupIndex >= groupSize - 1) radius else 0.dp
    val groupColor = MaterialTheme.colorScheme.surfaceContainerLow
    val info = schema.toSchemaInfo()
    val profile = info.profile
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("schema-card:${schema.schemaId}")
            .then(reorderModifier)
            .then(
                if (isBuiltIn) Modifier
                else Modifier.clickable {
                    if (enabled && isCompiled) onSelect() else onOpenDetail()
                }
            ),
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        colors = CardDefaults.cardColors(
            containerColor = if (isDragging)
                MaterialTheme.colorScheme.secondaryContainer
            else if (isDropTarget)
                MaterialTheme.colorScheme.primaryContainer
            else if (isCurrent)
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f).compositeOver(groupColor)
            else
                groupColor
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isDragging) 6.dp else 0.dp),
    ) {
        if (groupIndex > 0 && !isDragging) SettingsRowDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = info.cleanDisplayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!isBuiltIn && source != SchemaSource.BUILTIN) {
                        SourceBadge(source.label)
                    }
                    if (isCurrent && isCompiled) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "当前方案",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    text = if (isBuiltIn) "英文 · 内置模式 · 始终开启"
                    else "${profile.language.displayName} · ${profile.summary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!isBuiltIn && schema.languageAssignable && profile.language == InputLanguage.UNSPECIFIED) {
                    Text(
                        text = "未标注语言 · 点右侧详情设置",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (status != null) {
                    Text(
                        text = status.text,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = if (status.isError) 3 else 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (status.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("schema-status:${schema.schemaId}")
                    )
                }
            }

            if (!isBuiltIn) {
                IconButton(
                    onClick = onOpenDetail,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("schema-detail:${schema.schemaId}"),
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "方案详情",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Switch(
                checked = enabled,
                enabled = !isBuiltIn,
                onCheckedChange = { if (!isBuiltIn) onToggle() },
                colors = settingsSwitchColors(),
                modifier = Modifier.testTag("schema-toggle:${schema.schemaId}")
            )
        }
    }
}

/** 一个方案包一行：名字、状态，右边是卸载，或没装上时的安装和删除。 */
@Composable
private fun SchemaPackageRow(
    item: LocalPackageItem,
    installing: Boolean,
    onInstall: () -> Unit,
    onDelete: () -> Unit,
    onUninstall: () -> Unit,
) {
    val detail = buildString {
        append(if (item.installed) "已安装" else "未安装")
        if (item.version.isNotEmpty()) append(" · ${item.version}")
        if (item.fileCount > 0) append(" · ${item.fileCount} 个文件")
    }
    SettingsListRow(item.displayName, detail) {
        when {
            installing -> CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp).size(18.dp), strokeWidth = 2.dp)
            item.installed -> TextButton(onClick = onUninstall) { Text("卸载") }
            else -> {
                TextButton(onClick = onInstall) { Text("安装") }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除下载文件", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
