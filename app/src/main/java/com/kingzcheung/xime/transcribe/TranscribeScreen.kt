package com.kingzcheung.xime.transcribe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.twotone.AudioFile
import androidx.compose.material.icons.twotone.AutoAwesome
import androidx.compose.material.icons.twotone.Download
import androidx.compose.material.icons.twotone.FileDownload
import androidx.compose.material.icons.twotone.GraphicEq
import androidx.compose.material.icons.twotone.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.kingzcheung.xime.model.ModelDownloadState
import com.kingzcheung.xime.model.ModelManager
import com.kingzcheung.xime.speech.AsrModelManager
import com.kingzcheung.xime.speech.SpeechModelCatalog
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.i18n.UiToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TranscribeScreen(
    initialTaskId: String? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloads by ModelManager.downloadStates.collectAsState()
    val installedRev by ModelManager.installedRevision.collectAsState()

    var tasks by remember { mutableStateOf<List<TranscribeTask>>(emptyList()) }
    var selectedTaskId by remember(initialTaskId) { mutableStateOf(initialTaskId) }
    var senseReady by remember { mutableStateOf(false) }
    var paraReady by remember { mutableStateOf(false) }
    var qwenReady by remember { mutableStateOf(false) }

    var editingSegment by remember { mutableStateOf<TranscribeSegment?>(null) }
    var editingText by remember { mutableStateOf("") }
    var pendingExportContent by remember { mutableStateOf<String?>(null) }
    var deleteConfirmTask by remember { mutableStateOf<TranscribeTask?>(null) }

    LaunchedEffect(installedRev, downloads) {
        withContext(Dispatchers.IO) {
            val mgr = AsrModelManager(context)
            senseReady = mgr.senseVoiceDir() != null
            paraReady = mgr.paraformerDir() != null
            qwenReady = mgr.isQwen3Ready()
        }
    }

    // 轮询本地任务文件刷新（在录音、初稿或深度精修进行中时 450 ms 刷新，静止时 2 s 刷新）
    LaunchedEffect(selectedTaskId) {
        while (true) {
            val loaded = withContext(Dispatchers.IO) { TranscribeStore.listTasks(context) }
            tasks = loaded
            if (selectedTaskId == null && initialTaskId != null && loaded.any { it.id == initialTaskId }) {
                selectedTaskId = initialTaskId
            }
            val activeRunning = loaded.any {
                it.phase == TaskPhase.RECORDING ||
                    it.phase == TaskPhase.DECODING ||
                    it.phase == TaskPhase.DRAFTING ||
                    it.phase == TaskPhase.REFINING ||
                    it.phase == TaskPhase.PAUSED_BY_KEYBOARD
            }
            delay(if (activeRunning) 450L else 1_800L)
        }
    }

    val selectedTask = remember(tasks, selectedTaskId) {
        selectedTaskId?.let { id -> tasks.firstOrNull { it.id == id } }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val name = resolveDisplayName(context, uri)
            selectedTaskId = TranscribeEngineService.startFileImport(context, uri, name)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            selectedTaskId = TranscribeEngineService.startLiveRecording(context)
        } else {
            UiToast.makeText(context, "需要麦克风权限才能开始现场录音", Toast.LENGTH_SHORT).show()
        }
    }

    val exportDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingExportContent
        pendingExportContent = null
        if (uri != null && content != null) {
            scope.launch(Dispatchers.IO) {
                val ok = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
                withContext(Dispatchers.Main) {
                    UiToast.makeText(context, if (ok) "导出成功" else "导出失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun startRecordingWithCheck() {
        if (!paraReady && !senseReady && !qwenReady) {
            UiToast.makeText(context, "请先下载至少一个本地语音模型", Toast.LENGTH_SHORT).show()
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            selectedTaskId = TranscribeEngineService.startLiveRecording(context)
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun startImportWithCheck() {
        if (!senseReady && !qwenReady) {
            UiToast.makeText(context, "请先下载 SenseVoice 或 Qwen3-ASR 0.6B 模型", Toast.LENGTH_SHORT).show()
            return
        }
        filePicker.launch(arrayOf("audio/*", "video/*"))
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = selectedTask?.title ?: "录音转文字",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (qwenReady) "先出初稿，再用 Qwen3-ASR 0.6B 精修"
                            else "SenseVoice 初稿（下载 Qwen3-ASR 0.6B 后错字更少）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (selectedTask != null) selectedTaskId = null else onBack()
                        },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (selectedTask != null) {
                        IconButton(
                            onClick = { copyFullText(context, selectedTask) },
                            enabled = selectedTask.segments.any { it.text.isNotBlank() },
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "复制全文")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        if (selectedTask == null) {
            TranscribeHomeContent(
                modifier = Modifier.fillMaxSize().padding(padding),
                tasks = tasks,
                paraReady = paraReady,
                senseReady = senseReady,
                qwenReady = qwenReady,
                qwenDownloadState = downloads[SpeechModelCatalog.QWEN3_ASR_06B],
                senseDownloadState = downloads[SpeechModelCatalog.SENSEVOICE],
                onStartRecord = ::startRecordingWithCheck,
                onImportFile = ::startImportWithCheck,
                onDownloadModel = { id ->
                    ModelManager.getModel(id)?.let { ModelManager.downloadModelInBackground(context, it) }
                },
                onOpenTask = { selectedTaskId = it.id },
                onRequestDelete = { deleteConfirmTask = it },
            )
        } else {
            TranscribeDetailContent(
                modifier = Modifier.fillMaxSize().padding(padding),
                task = selectedTask,
                qwenReady = qwenReady,
                qwenDownloadState = downloads[SpeechModelCatalog.QWEN3_ASR_06B],
                onStopRecording = { TranscribeEngineService.stopLiveRecording(context, selectedTask.id) },
                onDownloadQwen = {
                    ModelManager.getModel(SpeechModelCatalog.QWEN3_ASR_06B)?.let {
                        ModelManager.downloadModelInBackground(context, it)
                    }
                },
                onEditSegment = { seg ->
                    editingSegment = seg
                    editingText = seg.text
                },
                onCopyAll = { copyFullText(context, selectedTask) },
                onExportTxt = {
                    pendingExportContent = TranscribeStore.formatTxt(selectedTask)
                    exportDocLauncher.launch("${selectedTask.title}.txt")
                },
                onExportSrt = {
                    pendingExportContent = TranscribeStore.formatSrt(selectedTask)
                    exportDocLauncher.launch("${selectedTask.title}.srt")
                },
            )
        }
    }

    val segToEdit = editingSegment
    if (segToEdit != null && selectedTask != null) {
        AlertDialog(
            onDismissRequest = { editingSegment = null },
            title = { Text("编辑段落 [${TranscribeStore.formatTimestamp(segToEdit.startMs)}]") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editingText,
                        onValueChange = { editingText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 8,
                    )
                    Text(
                        "手动修改后的段落会锁定为「已编辑」，后台 Qwen3-ASR 精修不会覆盖你的修改。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val taskId = selectedTask.id
                        val idx = segToEdit.index
                        val updatedText = editingText
                        // 存好了才关：长录音占满存储时写不下，改的字还留在框里。
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { TranscribeStore.updateSegmentText(context, taskId, idx, updatedText) }
                            }.onFailure {
                                android.util.Log.e("TranscribeScreen", "segment save failed", it)
                                UiToast.makeText(context, "没有保存成功，请检查存储空间", android.widget.Toast.LENGTH_LONG).show()
                                return@launch
                            }
                            if (editingSegment == segToEdit) editingSegment = null
                            tasks = withContext(Dispatchers.IO) { TranscribeStore.listTasks(context) }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingSegment = null }) { Text("取消") }
            },
        )
    }

    val taskToDelete = deleteConfirmTask
    if (taskToDelete != null) {
        AlertDialog(
            onDismissRequest = { deleteConfirmTask = null },
            title = { Text("删除转写记录？") },
            text = { Text("将从本机删除「${taskToDelete.title}」的转写文字与缓存音频。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = taskToDelete.id
                        deleteConfirmTask = null
                        // 先让服务停下这个任务，否则正在跑的录音或精修会把刚删的记录再写回来。
                        TranscribeEngineService.cancelTask(context, id)
                        scope.launch(Dispatchers.IO) {
                            TranscribeStore.deleteTask(context, id)
                            val refreshed = TranscribeStore.listTasks(context)
                            withContext(Dispatchers.Main) {
                                tasks = refreshed
                                if (selectedTaskId == id) selectedTaskId = null
                            }
                        }
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTask = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun TranscribeHomeContent(
    modifier: Modifier,
    tasks: List<TranscribeTask>,
    paraReady: Boolean,
    senseReady: Boolean,
    qwenReady: Boolean,
    qwenDownloadState: ModelDownloadState?,
    senseDownloadState: ModelDownloadState?,
    onStartRecord: () -> Unit,
    onImportFile: () -> Unit,
    onDownloadModel: (String) -> Unit,
    onOpenTask: (TranscribeTask) -> Unit,
    onRequestDelete: (TranscribeTask) -> Unit,
) {
    LazyColumn(
        modifier = modifier.padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TranscribeActionHeroCard(
                    modifier = Modifier.weight(1f).testTag("transcribe-start-record"),
                    icon = Icons.TwoTone.Mic,
                    title = "开始录音",
                    subtitle = "边录边转写，停顿自动修正",
                    modelCaption = buildString {
                        if (paraReady) append("Paraformer → ")
                        append("SenseVoice")
                        if (qwenReady) append(" → Qwen3-ASR")
                    },
                    emphasized = true,
                    onClick = onStartRecord,
                )
                TranscribeActionHeroCard(
                    modifier = Modifier.weight(1f).testTag("transcribe-import-file"),
                    icon = Icons.TwoTone.AudioFile,
                    title = "导入音视频",
                    subtitle = "音频、视频文件转成文字",
                    modelCaption = if (qwenReady) "SenseVoice → Qwen3-ASR 0.6B" else "SenseVoice · 可加装 Qwen3",
                    emphasized = false,
                    onClick = onImportFile,
                )
            }
        }

        if (!senseReady || !qwenReady) {
            item {
                ModelReadinessBanner(
                    senseReady = senseReady,
                    qwenReady = qwenReady,
                    senseDownloadState = senseDownloadState,
                    qwenDownloadState = qwenDownloadState,
                    onDownloadModel = onDownloadModel,
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "最近转写",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "全程本机离线处理 · 不上传录音",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (tasks.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.TwoTone.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                        Text("还没有转写记录", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(
                            "点击上方「开始录音」记录课堂/会议，或「导入音视频」转写本地 MP3、M4A、WAV、MP4 文件。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(tasks, key = { it.id }) { task ->
                TranscribeTaskSummaryCard(
                    task = task,
                    onClick = { onOpenTask(task) },
                    onDelete = { onRequestDelete(task) },
                )
            }
        }
    }
}

@Composable
private fun TranscribeActionHeroCard(
    modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    modelCaption: String,
    emphasized: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = if (emphasized) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }
    val contentColor = if (emphasized) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Card(
        modifier = modifier.clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
        border = BorderStroke(
            width = 1.dp,
            color = if (emphasized) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (emphasized) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.secondaryContainer,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor.copy(alpha = 0.82f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                modelCaption,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor.copy(alpha = 0.68f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ModelReadinessBanner(
    senseReady: Boolean,
    qwenReady: Boolean,
    senseDownloadState: ModelDownloadState?,
    qwenDownloadState: ModelDownloadState?,
    onDownloadModel: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!senseReady) {
                SingleModelDownloadBar(
                    title = "初稿模型还没下载",
                    modelSmall = "SenseVoice · 中英日粤韩 · 228 MB",
                    state = senseDownloadState,
                    onDownload = { onDownloadModel(SpeechModelCatalog.SENSEVOICE) },
                )
            }
            if (!senseReady && !qwenReady) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            if (!qwenReady) {
                SingleModelDownloadBar(
                    title = "精修模型（推荐）",
                    modelSmall = "Qwen3-ASR 0.6B · 再听一遍改错字 · 838 MB",
                    state = qwenDownloadState,
                    onDownload = { onDownloadModel(SpeechModelCatalog.QWEN3_ASR_06B) },
                )
            }
        }
    }
}

@Composable
private fun SingleModelDownloadBar(
    title: String,
    modelSmall: String,
    state: ModelDownloadState?,
    onDownload: () -> Unit,
) {
    val progress = (state as? ModelDownloadState.Downloading)?.progress?.coerceIn(0f, 1f)
    val error = (state as? ModelDownloadState.Error)?.message
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.TwoTone.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(modelSmall, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (error != null) {
                Text(error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
        if (progress != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
            }
        } else {
            FilledTonalButton(
                onClick = onDownload,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.TwoTone.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (error != null) "重试" else "下载", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun TranscribeTaskSummaryCard(
    task: TranscribeTask,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                PhaseStatusChip(task)
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            val snippet = task.fullText.replace('\n', ' ').trim()
            if (snippet.isNotEmpty()) {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val refinedCount = task.segments.count { it.stage == SegmentStage.REFINED }
            Text(
                text = buildString {
                    append("时长 ").append(TranscribeStore.formatTimestamp(task.durationMs))
                    append(" · 共 ").append(task.segments.size).append(" 段")
                    if (refinedCount > 0) append(" · Qwen3-ASR 精修 ").append(refinedCount).append(" 段")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun PhaseStatusChip(task: TranscribeTask) {
    val label = when (task.phase) {
        TaskPhase.DRAFTING -> "初稿 ${task.completedDrafts}/${task.totalSegments.coerceAtLeast(1)}"
        TaskPhase.REFINING -> "精修 ${task.refinedCount}/${task.totalSegments.coerceAtLeast(1)}"
        else -> task.phase.label
    }
    val highlight = task.phase == TaskPhase.RECORDING || task.phase == TaskPhase.REFINING || task.phase == TaskPhase.DRAFTING
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (highlight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranscribeDetailContent(
    modifier: Modifier,
    task: TranscribeTask,
    qwenReady: Boolean,
    qwenDownloadState: ModelDownloadState?,
    onStopRecording: () -> Unit,
    onDownloadQwen: () -> Unit,
    onEditSegment: (TranscribeSegment) -> Unit,
    onCopyAll: () -> Unit,
    onExportTxt: () -> Unit,
    onExportSrt: () -> Unit,
) {
    val context = LocalContext.current
    val audioFile = remember(task.id, task.audioFileName) {
        task.audioFileName?.let { File(TranscribeStore.dir(context), it) }?.takeIf { it.isFile }
    }

    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var playPosMs by remember { mutableLongStateOf(0L) }
    var playDurMs by remember { mutableIntStateOf(0) }

    DisposableEffect(task.id, task.phase) {
        onDispose {
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            isPlaying = false
        }
    }

    LaunchedEffect(isPlaying, mediaPlayer) {
        while (isPlaying && mediaPlayer != null) {
            playPosMs = runCatching { mediaPlayer?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            delay(200L)
        }
    }

    fun ensurePlayer(): MediaPlayer? {
        if (task.phase == TaskPhase.RECORDING) return null
        val f = audioFile ?: return null
        mediaPlayer?.let { return it }
        return runCatching {
            MediaPlayer().apply {
                setDataSource(f.absolutePath)
                prepare()
                playDurMs = duration.coerceAtLeast(1)
                setOnCompletionListener {
                    isPlaying = false
                    playPosMs = 0L
                }
            }.also { mediaPlayer = it }
        }.getOrNull()
    }

    fun seekAndPlay(targetMs: Long) {
        val player = ensurePlayer() ?: return
        val total = player.duration.coerceAtLeast(1)
        val clamped = targetMs.coerceIn(0L, total.toLong()).toInt()
        player.seekTo(clamped)
        playPosMs = clamped.toLong()
        if (!player.isPlaying) {
            player.start()
            isPlaying = true
        }
    }

    Column(modifier = modifier) {
        // 顶部状态进度与播放器卡片
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PhaseStatusChip(task)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when (task.phase) {
                            TaskPhase.RECORDING -> "边录边转写 · 时长 ${TranscribeStore.formatTimestamp(task.durationMs)}"
                            TaskPhase.DRAFTING -> "正在出初稿"
                            TaskPhase.REFINING -> "正在精修，文字已经可以看、可以复制"
                            TaskPhase.PAUSED_BY_KEYBOARD -> "正在用键盘语音输入，精修先停一下"
                            TaskPhase.COMPLETED -> "时长 ${TranscribeStore.formatTimestamp(task.durationMs)} · 共 ${task.segments.size} 段"
                            TaskPhase.DECODING -> "正在读取音频…"
                            TaskPhase.FAILED -> task.errorMessage ?: "转写中断"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (task.phase == TaskPhase.FAILED) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (task.phase == TaskPhase.RECORDING) {
                        Button(
                            onClick = onStopRecording,
                            modifier = Modifier.testTag("transcribe-stop-record"),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("完成录音")
                        }
                    }
                }

                if (task.phase == TaskPhase.DRAFTING || task.phase == TaskPhase.REFINING || task.phase == TaskPhase.DECODING) {
                    val total = task.totalSegments.coerceAtLeast(1)
                    val frac = when (task.phase) {
                        TaskPhase.DECODING -> null
                        TaskPhase.DRAFTING -> (task.completedDrafts.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        TaskPhase.REFINING -> (task.refinedCount.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        else -> null
                    }
                    if (frac != null) {
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                if (audioFile != null && task.phase != TaskPhase.RECORDING && task.phase != TaskPhase.DECODING) {
                    val maxMs = maxOf(playDurMs.toLong(), task.durationMs, 1L)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                val player = ensurePlayer() ?: return@IconButton
                                if (player.isPlaying) {
                                    player.pause()
                                    isPlaying = false
                                } else {
                                    player.start()
                                    isPlaying = true
                                }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "暂停播放" else "播放录音",
                            )
                        }
                        Slider(
                            value = playPosMs.toFloat().coerceIn(0f, maxMs.toFloat()),
                            onValueChange = { next ->
                                val clamped = next.toLong().coerceIn(0L, maxMs)
                                playPosMs = clamped
                                mediaPlayer?.seekTo(clamped.toInt())
                            },
                            valueRange = 0f..maxMs.toFloat().coerceAtLeast(1f),
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                        )
                        Text(
                            text = "${TranscribeStore.formatTimestamp(playPosMs)} / ${TranscribeStore.formatTimestamp(maxMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(
                        onClick = onCopyAll,
                        enabled = task.segments.any { it.text.isNotBlank() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制全文", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onExportTxt,
                        enabled = task.segments.any { it.text.isNotBlank() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.TwoTone.FileDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导出 TXT", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onExportSrt,
                        enabled = task.segments.any { it.text.isNotBlank() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.TwoTone.FileDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导出 SRT 字幕", style = MaterialTheme.typography.labelMedium)
                    }
                    if (!qwenReady) {
                        val dlProgress = (qwenDownloadState as? ModelDownloadState.Downloading)?.progress
                        FilledTonalButton(
                            onClick = onDownloadQwen,
                            enabled = dlProgress == null,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                if (dlProgress != null) "Qwen3 下载 ${(dlProgress * 100).toInt()}%"
                                else "下载 Qwen3-ASR 精修",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }

        // 分段转写时间轴
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 精修判为噪声、文字清空的段不显示（导出时同样跳过）。
            items(task.segments.filter { it.text.isNotBlank() }, key = { "${it.index}:${it.stage}" }) { seg ->
                TranscribeSegmentCard(
                    segment = seg,
                    canSeek = audioFile != null && task.phase != TaskPhase.RECORDING,
                    onSeek = { seekAndPlay(seg.startMs) },
                    onEdit = { onEditSegment(seg) },
                )
            }
        }
    }
}

@Composable
private fun TranscribeSegmentCard(
    segment: TranscribeSegment,
    canSeek: Boolean,
    onSeek: () -> Unit,
    onEdit: () -> Unit,
) {
    val isRefined = segment.stage == SegmentStage.REFINED
    val isEdited = segment.stage == SegmentStage.EDITED
    Card(
        modifier = Modifier.fillMaxWidth().testTag("transcribe-segment:${segment.index}"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = if (isRefined) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = if (canSeek) Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onSeek) else Modifier,
                ) {
                    Text(
                        text = "${TranscribeStore.formatTimestamp(segment.startMs)} - ${TranscribeStore.formatTimestamp(segment.endMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${segment.stage.label} · ${segment.modelBadge}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isRefined || isEdited) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (segment.stage != SegmentStage.STREAMING) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "编辑此段",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Text(
                text = segment.text.ifBlank { "（无语音文本）" },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (isRefined && segment.draftText.isNotBlank() && segment.draftText != segment.text) {
                Text(
                    text = "初稿（SenseVoice）：${segment.draftText}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                )
            }
        }
    }
}

private fun copyFullText(context: Context, task: TranscribeTask) {
    val text = task.fullText
    if (text.isBlank()) return
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(task.title, text))
    UiToast.makeText(context, "已复制全文到剪贴板", Toast.LENGTH_SHORT).show()
}
