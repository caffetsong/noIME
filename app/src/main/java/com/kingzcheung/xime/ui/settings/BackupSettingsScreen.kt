package com.kingzcheung.xime.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.twotone.ContentPaste
import androidx.compose.material.icons.twotone.Download
import androidx.compose.material.icons.twotone.Person
import androidx.compose.material.icons.twotone.Palette
import androidx.compose.material.icons.twotone.Keyboard
import androidx.compose.material.icons.twotone.Sync
import androidx.compose.material.icons.twotone.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.BackupManager
import com.kingzcheung.xime.settings.KeySettingsBackup
import com.kingzcheung.xime.settings.PortableBackup
import com.kingzcheung.xime.settings.PortableBackupIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份与恢复：把设置导出为本地 zip，或从 zip 恢复。
 *
 * 文件位置完全由系统文件选择器决定，备份包不上传、不发送到其他地方。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsContent(onBack: () -> Unit, onOpenWebDav: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 和其他开关一样记住选择（以前只存在页面状态里，退出再进来就变回关）。
    var includePersonal by remember { mutableStateOf(BackupChoices.includePersonal(context)) }
    var includeClipboardHistory by remember { mutableStateOf(BackupChoices.includeClipboardHistory(context)) }
    // 当前操作（"export"/"import"）：loading 只出现在触发它的按钮上，其余按钮仅禁用
    var busyOp by remember { mutableStateOf<String?>(null) }
    val busy = busyOp != null
    var message by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<ByteArray?>(null) }
    var pendingKeyImport by remember { mutableStateOf<KeySettingsBackup.Plan?>(null) }
    var keyMessage by remember { mutableStateOf<String?>(null) }
    var pendingPortable by remember { mutableStateOf<PortableBackup.Plan?>(null) }
    var portableMessage by remember { mutableStateOf<String?>(null) }

    val keyExport = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyOp = "exportKeys"
        keyMessage = null
        scope.launch {
            keyMessage = runCatching { withContext(Dispatchers.IO) { KeySettingsBackup.exportTo(context, uri) } }
                .fold(
                    onSuccess = { it },
                    onFailure = { "导出失败：${it.message ?: "请检查所选位置后重试"}" },
                )
            busyOp = null
        }
    }

    val keyImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyOp = "readKeys"
        keyMessage = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { KeySettingsBackup.readFrom(context, uri) } }
                .onSuccess { pendingKeyImport = it }
                .onFailure { keyMessage = "无法导入：${it.message ?: "请检查文件后重试"}" }
            busyOp = null
        }
    }

    pendingKeyImport?.let { plan ->
        AlertDialog(
            onDismissRequest = { pendingKeyImport = null },
            title = { Text("恢复自定义按键") },
            text = { Text("将覆盖当前的自定义按键符号、滑动动作、符号栏及符号预设。词库、主题和其他设置不会改变。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingKeyImport = null
                    busyOp = "importKeys"
                    keyMessage = null
                    scope.launch {
                        keyMessage = runCatching { withContext(Dispatchers.IO) { KeySettingsBackup.apply(context, plan) } }
                            .fold(
                                onSuccess = { "自定义按键已恢复" },
                                onFailure = { "恢复失败：${it.message ?: "未知错误"}" },
                            )
                        busyOp = null
                    }
                }) { Text("覆盖并恢复") }
            },
            dismissButton = { TextButton(onClick = { pendingKeyImport = null }) { Text("取消") } },
        )
    }

    fun portableOperation(operation: String, work: suspend () -> String?) {
        busyOp = operation
        portableMessage = null
        scope.launch {
            try {
                portableMessage = work()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val reason = e.message ?: "请检查文件后重试"
                portableMessage = if (operation == "merge") "未全部合并，已导入的内容会保留。$reason" else reason
            } finally { busyOp = null }
        }
    }

    val portableExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) portableOperation("writeJson") {
            withContext(Dispatchers.IO) { PortableBackupIO.export(context, uri, includePersonal) }
        }
    }
    val portableImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) portableOperation("readJson") {
            pendingPortable = withContext(Dispatchers.IO) { PortableBackupIO.read(context, uri) }
            null
        }
    }

    pendingPortable?.let { plan ->
        PortableMergeDialog(plan, onDismiss = { pendingPortable = null }) { selected ->
            pendingPortable = null
            portableOperation("merge") { withContext(Dispatchers.IO) { PortableBackupIO.merge(context, selected) } }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyOp = "export"
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { BackupManager.exportTo(context, uri, includePersonal, includeClipboardHistory) }
            busyOp = null
            message = result.fold(
                onSuccess = { "备份已导出" + if (includePersonal) "(含个人词库与学习数据)" else "" },
                onFailure = { "导出失败：${it.message ?: "未知错误"}" }
            )
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyOp = "import"
        message = null
        scope.launch {
            // 先认是不是那两种 JSON 备份：循环读满，不限 64 KB（12-13 P0 排查：大一点的按键/跨端备份以前认不出）。
            val jsonKind = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input -> BackupManager.probeJsonBackupKind(input) }
                }.getOrNull()
            }
            if (jsonKind == KeySettingsBackup.FORMAT) {
                val keyResult = runCatching { withContext(Dispatchers.IO) { KeySettingsBackup.readFrom(context, uri) } }
                busyOp = null
                keyResult.fold(
                    onSuccess = {
                        pendingKeyImport = it
                        message = "已识别为「自定义按键备份」，确认后将仅恢复按键配置"
                    },
                    onFailure = {
                        message = "所选文件是「自定义按键备份」，但无法导入：${it.message ?: "请检查文件后重试"}"
                    }
                )
                return@launch
            }
            if (jsonKind == BackupManager.PORTABLE_JSON_KIND) {
                val portableResult = runCatching { withContext(Dispatchers.IO) { PortableBackupIO.read(context, uri) } }
                busyOp = null
                portableResult.fold(
                    onSuccess = {
                        pendingPortable = it
                        message = "已识别为「跨端备份（JSON）」，请选择要合并的项"
                    },
                    onFailure = {
                        message = "所选文件是「跨端备份（JSON）」，但无法导入：${it.message ?: "请检查文件后重试"}"
                    }
                )
                return@launch
            }
            val result = withContext(Dispatchers.IO) { BackupManager.readBackup(context, uri) }
            busyOp = null
            result.fold(
                onSuccess = { pendingImport = it },
                onFailure = { message = "无法导入：${it.message ?: "未知错误"}" }
            )
        }
    }

    pendingImport?.let { bytes ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("从备份恢复") },
            text = { Text("备份里的设置和词库会覆盖现在的，剪贴板记录和打字统计会合并。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingImport = null
                    busyOp = "import"
                    message = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { BackupManager.importBackup(context, bytes) }
                        busyOp = null
                        message = result.fold(
                            onSuccess = { "恢复完成，设置已生效" },
                            onFailure = { "恢复失败：${it.message ?: "未知错误"}" }
                        )
                    }
                }) { Text("覆盖并恢复") }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("取消") } }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("备份与恢复") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .settingsVerticalScroll(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SettingsSection(
                title = "备份内容",
                content = {
                    SettingsToggleItem(
                        icon = Icons.TwoTone.Person,
                        title = "包含词库和学习记录",
                        subtitle = "自造词、词频和个人词库",
                        checked = includePersonal,
                        onCheckedChange = { includePersonal = it; BackupChoices.setIncludePersonal(context, it) }
                    )
                    SettingsToggleItem(
                        icon = Icons.TwoTone.ContentPaste,
                        title = "包含剪贴板历史",
                        subtitle = "没固定的剪贴板记录也备份",
                        checked = includeClipboardHistory,
                        onCheckedChange = { includeClipboardHistory = it; BackupChoices.setIncludeClipboardHistory(context, it) }
                    )
                    Text(
                        text = "手机 ZIP 备份总会包含设置、主题、布局、打字统计和固定的剪贴板记录。不含插件、模型、图片和密码。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    )
                }
            )

            SettingsSection(
                title = "手机备份（ZIP）",
                content = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = {
                                    val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                                    exportLauncher.launch("NoIME备份-$date.zip")
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                enabled = !busy
                            ) {
                                BusyIcon(busyOp == "export") {
                                    Icon(Icons.TwoTone.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Text("导出备份", modifier = Modifier.padding(start = 6.dp))
                            }
                            OutlinedButton(
                                // 不按类型过滤：别处传来的 zip 可能被标成 application/x-zip-compressed 等别的类型，
                                // 在选择器里会变灰选不了；是不是 CyIME 备份由 readBackup 看内容判断。
                                onClick = { importLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                enabled = !busy
                            ) {
                                BusyIcon(busyOp == "import") {
                                    Icon(Icons.TwoTone.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Text("从备份恢复", modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                        Text(
                            text = "备份只存到你选的位置；要传到网盘，用下面的 WebDAV。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        message?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            )

            SettingsSection(
                title = "自定义按键备份",
                content = {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "单独保存上下角标符号、滑动动作、固定符号栏和符号预设，不影响词库、主题及其他设置。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Button(
                                onClick = {
                                    val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                                    keyExport.launch("NoIME-按键配置-$date${KeySettingsBackup.FILE_SUFFIX}")
                                },
                                modifier = Modifier.weight(1f).testTag("backup-keys-export"),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                enabled = !busy,
                            ) {
                                BusyIcon(busyOp == "exportKeys") {
                                    Icon(Icons.TwoTone.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Text("导出按键", modifier = Modifier.padding(start = 6.dp))
                            }
                            OutlinedButton(
                                onClick = { keyImport.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f).testTag("backup-keys-import"),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                enabled = !busy,
                            ) {
                                BusyIcon(busyOp == "readKeys" || busyOp == "importKeys") {
                                    Icon(Icons.TwoTone.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Text("导入按键", modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                        keyMessage?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("backup-keys-message"),
                            )
                        }
                    }
                    HorizontalDivider()
                    KeyEditorJumpRow(
                        title = "管理符号预设",
                        detail = "在「$KEY_EDITOR_TITLE」查看、保存和载入符号预设",
                        tag = "backup-key-editor-jump",
                        modifier = Modifier.settingsSearchAnchor("管理符号预设"),
                    )
                },
            )

            SettingsSection(
                title = "跨端备份（JSON）",
                content = {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "与其他设备共享输入偏好、配色和候选显示。开启「包含词库和学习记录」后，还会导出拼音词库、短语、联想和兼容的 Rime 选词记录。导入时可分项选择，保留本机布局。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { portableExport.launch("NoIME-Android.json") },
                                modifier = Modifier.weight(1f), enabled = !busy) {
                                Text(if (busyOp == "writeJson") "导出中…" else "导出 JSON")
                            }
                            OutlinedButton(onClick = { portableImport.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f), enabled = !busy) {
                                Text(if (busyOp == "readJson" || busyOp == "merge") "处理中…" else "导入 JSON")
                            }
                        }
                        portableMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            )

            SettingsSection(
                title = "云端",
                content = {
                    val configured = remember { com.kingzcheung.xime.webdav.WebDav.isConfigured(context) }
                    SettingsItem(
                        icon = Icons.TwoTone.Sync,
                        title = "WebDAV 云端备份",
                        subtitle = "填一次服务器，备份传到网盘，剪贴板同步也能用",
                        onClick = onOpenWebDav,
                        showArrow = true,
                        status = if (configured) "已设置" else "未设置",
                    )
                }
            )
        }
    }
}

@Composable
internal fun PortableMergeDialog(plan: PortableBackup.Plan, onDismiss: () -> Unit, onMerge: (PortableBackup.Plan) -> Unit) {
    var input by remember(plan) { mutableStateOf(plan.hasInput) }
    var display by remember(plan) { mutableStateOf(plan.hasDisplay) }
    var personal by remember(plan) { mutableStateOf(plan.hasPersonal) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("合并跨端备份") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("只更新选中的项目。本机布局、账号和剪贴板保持不变。")
                if (plan.hasInput) SettingsToggleItem(
                    icon = Icons.TwoTone.Keyboard, title = "输入偏好",
                    subtitle = "应用备份中兼容的输入设置", checked = input, onCheckedChange = { input = it })
                if (plan.hasDisplay) SettingsToggleItem(
                    icon = Icons.TwoTone.Palette, title = "外观与显示",
                    subtitle = "应用兼容的主题和候选样式", checked = display, onCheckedChange = { display = it })
                if (plan.hasPersonal) {
                    SettingsToggleItem(
                        icon = Icons.TwoTone.Person, title = "个人数据",
                        subtitle = "合并词库、短语和记忆", checked = personal, onCheckedChange = { personal = it })
                    Text("拼音词库 ${plan.cells.size} 个，短语 ${plan.phrases.size} 条，选词库 ${plan.databases.size} 个。")
                    if (plan.learning != null) Text("重复的联想记录取较高次数。")
                }
                if (plan.skipped > 0) Text("将跳过 ${plan.skipped} 项不兼容或已停用的内容。")
            }
        },
        confirmButton = {
            TextButton(enabled = input || display || personal, onClick = { onMerge(plan.select(input, display, personal)) }) {
                Text("合并")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun BusyIcon(busy: Boolean, icon: @Composable () -> Unit) {
    if (busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp) else icon()
}

/** 备份页记住的选项。 */
internal object BackupChoices {
    const val KEY_INCLUDE_PERSONAL = "backup_include_personal"
    fun includePersonal(context: android.content.Context): Boolean =
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context).getBoolean(KEY_INCLUDE_PERSONAL, false)
    fun setIncludePersonal(context: android.content.Context, include: Boolean) {
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context).edit()
            .putBoolean(KEY_INCLUDE_PERSONAL, include).apply()
    }

    /** 「包含剪贴板历史」，默认关（用户 11-11 转述）；固定和分组的记录不看它，总会备份。 */
    const val KEY_INCLUDE_CLIPBOARD_HISTORY = "backup_include_clipboard_history"
    fun includeClipboardHistory(context: android.content.Context): Boolean =
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context).getBoolean(KEY_INCLUDE_CLIPBOARD_HISTORY, false)
    fun setIncludeClipboardHistory(context: android.content.Context, include: Boolean) {
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context).edit()
            .putBoolean(KEY_INCLUDE_CLIPBOARD_HISTORY, include).apply()
    }
}
