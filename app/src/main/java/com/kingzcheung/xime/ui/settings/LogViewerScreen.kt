package com.kingzcheung.xime.ui.settings

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.viewmodel.LogViewerEvent
import com.kingzcheung.xime.viewmodel.LogViewerViewModel
import java.io.File

private const val TAG = "LogViewer"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogViewerScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: LogViewerViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is LogViewerEvent.ShareFile -> {
                    val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = event.mimeType
                        putExtra(android.content.Intent.EXTRA_SUBJECT, event.subject)
                        putExtra(android.content.Intent.EXTRA_STREAM, event.uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = android.content.ClipData.newRawUri(null, event.uri)
                    }
                    val chooser = android.content.Intent.createChooser(shareIntent, "分享日志")
                    context.startActivity(chooser)
                }
                is LogViewerEvent.SavedToDownloads -> {
                    snackbarHostState.showSnackbar(com.kingzcheung.xime.ui.i18n.UiTexts.text(context, "已保存到 ${event.path}"))
                }
                is LogViewerEvent.ShowError -> {
                    snackbarHostState.showSnackbar(com.kingzcheung.xime.ui.i18n.UiTexts.text(context, event.message))
                }
            }
        }
    }
    
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("日志查看器") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    val targetFile = uiState.selectedLogFile
                        ?: uiState.logFiles.firstOrNull()
                    if (targetFile != null) {
                        IconButton(onClick = { viewModel.shareLogFile(targetFile) }) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "分享日志"
                            )
                        }
                        TextButton(onClick = { viewModel.saveToDownloads(targetFile) }) {
                            Text("保存")
                        }
                    }
                    IconButton(onClick = { viewModel.loadLogFiles() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "刷新"
                        )
                    }
                    if (uiState.logFiles.isNotEmpty()) {
                        IconButton(onClick = { viewModel.clearAllLogs() }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "清空所有日志"
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
            )
        }
    ) { padding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else if (uiState.errorMsg != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = uiState.errorMsg!!,
                        color = MaterialTheme.colorScheme.error
                    )
                    Button(onClick = { viewModel.loadLogFiles() }) {
                        Text("重新加载")
                    }
                }
            }
        } else if (uiState.selectedLogFile != null && uiState.selectedLogFile!!.exists()) {
            LogContentSection(
                selectedLogFile = uiState.selectedLogFile!!,
                logLines = uiState.logLines,
                isTruncated = uiState.isTruncated,
                onBackToList = { viewModel.goBackToList() },
                onDelete = { viewModel.deleteLogFile(uiState.selectedLogFile!!) },
                onShare = { viewModel.shareLogFile(uiState.selectedLogFile!!) },
                onSave = { viewModel.saveToDownloads(uiState.selectedLogFile!!) }
            )
        } else {
            LogFilesList(
                logFiles = uiState.logFiles,
                onSelect = { viewModel.selectLogFile(it) },
                onShare = { viewModel.shareLogFile(it) },
                onSave = { viewModel.saveToDownloads(it) },
                onDelete = { viewModel.deleteLogFile(it) },
                context = context,
                modifier = Modifier.padding(padding)
            )
        }
    }
}

@Composable
private fun LogContentSection(
    selectedLogFile: File,
    logLines: List<String>,
    isTruncated: Boolean,
    onBackToList: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = selectedLogFile.name,
                fontWeight = FontWeight.Medium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onBackToList) {
                    Text("返回列表")
                }
                TextButton(onClick = onSave) {
                    Text("保存")
                }
                IconButton(onClick = onShare) {
                    Icon(
                        Icons.Default.Share,
                        contentDescription = "分享",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除此日志",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
        
        HorizontalDivider()
        
        if (logLines.all { it.isEmpty() }) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text("日志文件为空")
            }
        } else {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                modifier = Modifier.settingsGutterScroll(listState).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isTruncated) item(key = "truncated") {
                    Text(
                        text = "日志较大，这里只显示最后 512 KB；完整内容请分享或保存",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                items(logLines) { line ->
                    Text(
                        text = line,
                        fontSize = 12.sp,
                        color = when {
                            // FileLogger 写的级别是 [E]/[W]/[F]，旧判断按 ERROR 匹配从未生效。
                            line.contains(" [E] ") || line.contains("ERROR") -> MaterialTheme.colorScheme.error
                            line.contains(" [W] ") || line.contains("WARNING") -> MaterialTheme.colorScheme.secondary
                            line.contains(" [F] ") || line.contains("FATAL") -> MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LogFilesList(
    logFiles: List<File>,
    onSelect: (File) -> Unit,
    onShare: (File) -> Unit,
    onSave: (File) -> Unit,
    onDelete: (File) -> Unit,
    context: android.content.Context,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier.settingsGutterScroll(listState).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (logFiles.isEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Description,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Text(
                            text = "暂无日志文件",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "应用运行正常，没有 WARNING 或 ERROR 日志",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                        Text(
                            text = "日志目录: ${context.filesDir.absolutePath}/logs/",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                }
            }
        } else {
            item {
                SettingsGroupTitle("日志文件 (${logFiles.size})")
            }
            
            items(logFiles) { file ->
                LogFileItem(
                    file = file,
                    onClick = { onSelect(file) },
                    onShare = { onShare(file) },
                    onSave = { onSave(file) },
                    onDelete = { onDelete(file) }
                )
            }
            
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "日志位置: ${context.filesDir.absolutePath}/logs/",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}

@Composable
private fun LogFileItem(
    file: File,
    onClick: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = file.name,
                    fontWeight = FontWeight.Medium
                )
                
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = formatFileSize(file.length()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "•",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                    Text(
                        text = formatTimestamp(file.lastModified()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                
                val logType = when {
                    file.name.contains("WARNING") -> "WARNING"
                    file.name.contains("ERROR") -> "ERROR"
                    file.name.contains("FATAL") -> "FATAL"
                    file.name.startsWith("kime_") -> "APP日志"
                    file.name.contains("rime.kime") -> "RIME日志"
                    else -> "LOG"
                }
                
                Text(
                    text = logType,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (logType) {
                        "ERROR" -> MaterialTheme.colorScheme.error
                        "WARNING" -> MaterialTheme.colorScheme.secondary
                        "FATAL" -> MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                        "APP日志" -> MaterialTheme.colorScheme.primary
                        "RIME日志" -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onSave) {
                    Text("保存", style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onShare) {
                    Icon(
                        Icons.Default.Share,
                        contentDescription = "分享",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

private fun formatFileSize(size: Long): String {
    return when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "${size / 1024} KB"
        else -> "${size / (1024 * 1024)} MB"
    }
}

private fun formatTimestamp(timestamp: Long): String {
    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
    return sdf.format(java.util.Date(timestamp))
}