package com.kingzcheung.xime.ui.settings

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.twotone.BugReport
import androidx.compose.material.icons.twotone.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.feedback.FeedbackDevice
import androidx.lifecycle.repeatOnLifecycle
import com.kingzcheung.xime.feedback.FeedbackReport
import com.kingzcheung.xime.feedback.Feedbacks
import com.kingzcheung.xime.feedback.FeedbackRecorder
import com.kingzcheung.xime.feedback.Recording
import com.kingzcheung.xime.report.ContribUpload
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.i18n.UiTexts
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "FeedbackScreen"
private const val GITHUB_ISSUES_URL = "https://github.com/Cyletix/CyIME/issues"
private const val GITHUB_NEW_ISSUE_URL = "https://github.com/Cyletix/CyIME/issues/new"
/** 页面里看日志只显示最后这么多字（整份照样发出去）。 */
private const val PREVIEW_CHARS = 200_000

/**
 * 「问题反馈」（用户 11-26）：开始记录 → 去把问题弄出来 → 回来结束 → 填写出了什么问题，自动带上这段日志、
 * 机型、系统和设置 → 上传或分享。偶尔才出的问题用「一直记着」。下面列出录下的日志，可以看、勾选、删掉。
 * 键盘菜单「记录日志」也能开始、结束（结束后打开这一页的填写页）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(app) { Feedbacks.refresh(app) }
    val live by Feedbacks.live.collectAsState()
    val recordings by Feedbacks.recordings.collectAsState()
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var formIds by remember { mutableStateOf<List<String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Recording?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, live) {
        if (live != null) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { now = System.currentTimeMillis(); delay(1000) }
        }
    }

    fun say(message: String) { scope.launch { snackbar.showSnackbar(UiTexts.text(context, message)) } }

    fun notStarted() = say("没有开始记录，请检查存储空间")

    fun finishManual() {
        busy = true
        scope.launch {
            val rec = withContext(Dispatchers.IO) { runCatching { Feedbacks.finishManual(app) }.getOrNull() }
            busy = false
            if (rec != null) { selected = setOf(rec.id); formIds = listOf(rec.id) } else say("未记录到日志")
        }
    }

    fun saveRecent() {
        busy = true
        scope.launch {
            val rec = withContext(Dispatchers.IO) { runCatching { Feedbacks.saveRecent(app) }.getOrNull() }
            busy = false
            if (rec != null) { selected = setOf(rec.id); formIds = listOf(rec.id) } else say("暂无可保存的日志")
        }
    }

    // 键盘菜单「记录日志」点了结束：页面一打开就收尾。
    LaunchedEffect(Unit) {
        when (Feedbacks.pendingAction.also { Feedbacks.pendingAction = null }) {
            Feedbacks.Action.FINISH -> finishManual()
            Feedbacks.Action.SAVE_RECENT -> saveRecent()
            null -> Unit
        }
    }

    val ids = formIds
    if (ids != null) {
        BackHandler { formIds = null }
        FeedbackForm(initial = ids, recordings = recordings, onBack = { formIds = null },
            onSent = { formIds = null; selected = emptySet() })
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("问题反馈") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (selected.isNotEmpty()) OutlinedButton(enabled = !busy, onClick = { confirmDelete = true }) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("删除 ${selected.size} 段")
                }
                Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = {
                    formIds = recordings.filter { it.id in selected }.map { it.id }
                }) { Text(if (selected.isEmpty()) "填写问题（不带日志）" else "填写问题（附 ${selected.size} 段日志）") }
            }
        },
    ) { innerPadding ->
        val listState = rememberLazyListState()
        LazyColumn(state = listState,
            modifier = Modifier.settingsGutterScroll(listState).fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            item {
                RecordCard(live = live, now = now, busy = busy,
                    onStart = { if (!Feedbacks.startManual(app)) notStarted() },
                    onFinish = { finishManual() },
                    onAlways = { if (!Feedbacks.startAlways(app)) notStarted() },
                    onSaveRecent = { saveRecent() },
                    onStopAlways = { Feedbacks.stopAlways(app) })
                SettingsNote("日志仅记录键盘功能的使用情况、错误信息和所在应用。" +
                    "输入内容会在记录前替换为字数标记（如“〔3字〕”）。无痕模式和密码框中不记录。日志保存在本机，发送前可预览。")
                SettingsSection(title = "公开问题追踪") {
                    SettingsItem(
                        icon = Icons.TwoTone.BugReport,
                        title = "GitHub Issues",
                        subtitle = "查看已知问题与修复进度，或直接在 GitHub 提交反馈",
                        onClick = { uriHandler.openUri(GITHUB_ISSUES_URL) },
                        showArrow = true,
                    )
                }
            }
            if (recordings.isEmpty()) item { DictionaryEmptyLine("暂无日志") }
            else item { SettingsGroupTitle("已保存的日志（已选 ${selected.size} / ${recordings.size} 段）") }
            itemsIndexed(recordings, key = { _, r -> r.id }) { row, rec ->
                val checked = rec.id in selected
                SettingsGroupRow(row, recordings.size) {
                    RecordingRow(rec, checked, enabled = !busy,
                        onCheck = { selected = if (checked) selected - rec.id else selected + rec.id },
                        onView = { viewing = rec })
                }
            }
        }
    }

    viewing?.let { rec ->
        var text by remember(rec.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(rec.id) { text = withContext(Dispatchers.IO) { Feedbacks.readLog(app, rec.id) } }
        TextPreviewDialog(title = "${rec.mode.label} · ${timeLabel(rec.startedAt)}", text = text, onDismiss = { viewing = null })
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("删除选中的 ${selected.size} 段日志？") },
        text = { Text("仅删除本机日志。删除后无法恢复。") },
        confirmButton = {
            TextButton(onClick = { Feedbacks.remove(app, selected); selected = emptySet(); confirmDelete = false }) { Text("删除") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
}

/** 最上面那张卡：没在录 / 正在手动录 / 一直记着。 */
@Composable
private fun RecordCard(
    live: FeedbackRecorder.Live?, now: Long, busy: Boolean,
    onStart: () -> Unit, onFinish: () -> Unit, onAlways: () -> Unit, onSaveRecent: () -> Unit, onStopAlways: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (live == null) {
                Text("记录问题日志", style = MaterialTheme.typography.titleMedium)
                Text(if (ContribUpload.available())
                    "1. 点击「开始记录」\n2. 重现问题\n3. 返回此页，点击「结束，填写问题」。填写说明后，点击「上传」或「分享」。"
                else
                    "1. 点击「开始记录」\n2. 重现问题\n3. 返回此页，点击「结束，填写问题」。填写说明后，点击「提 GitHub Issue」或「分享」。",
                    style = MaterialTheme.typography.bodyMedium)
                Text("也可通过键盘菜单中的「记录日志」开始或停止记录。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(enabled = !busy, onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("开始记录") }
                TextButton(enabled = !busy, onClick = onAlways) { Text("持续记录偶发问题") }
            } else when (live.mode) {
                Recording.Mode.MANUAL -> {
                    RecordingDot("正在记录 · ${durationLabel(now - live.startedAt)}")
                    Text("重现问题后，请返回此页点击「结束，填写问题」。", style = MaterialTheme.typography.bodyMedium)
                    Button(enabled = !busy, onClick = onFinish, modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy) "正在整理…" else "结束，填写问题")
                    }
                }
                else -> {
                    val left = FeedbackRecorder.MAX_ALWAYS_MS - (now - live.startedAt)
                    RecordingDot("持续记录中 · 已运行 ${durationLabel(now - live.startedAt)}")
                    Text("仅保留最近一段日志。问题出现后，请点击「保存近期日志并填写问题」。应用崩溃或无响应时会自动保存日志。" +
                        "${durationLabel(left.coerceAtLeast(0))}后自动停止。", style = MaterialTheme.typography.bodyMedium)
                    Button(enabled = !busy, onClick = onSaveRecent, modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy) "正在整理…" else "保存近期日志并填写问题")
                    }
                    TextButton(enabled = !busy, onClick = onStopAlways) { Text("停止持续记录") }
                }
            }
        }
    }
}

@Composable
private fun RecordingDot(label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.error, CircleShape))
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun RecordingRow(rec: Recording, checked: Boolean, enabled: Boolean, onCheck: () -> Unit, onView: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = { onCheck() })
        Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${timeLabel(rec.startedAt)} · ${durationLabel(rec.endedAt - rec.startedAt)}", style = MaterialTheme.typography.bodyLarge)
            val tail = if (rec.uploaded) " · 已上传" else ""
            Text("${rec.mode.label} · ${rec.lines} 行$tail", style = MaterialTheme.typography.bodySmall, color = muted)
            if (rec.crash.isNotEmpty()) androidx.compose.material3.Text(rec.crash, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        IconButton(onClick = onView) { Icon(Icons.TwoTone.Visibility, contentDescription = "查看日志", tint = muted) }
    }
}

/** 填写问题：写一句出了什么问题，勾上要带的日志，看看要发的全部内容，上传或分享。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedbackForm(initial: List<String>, recordings: List<Recording>, onBack: () -> Unit, onSent: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    var problem by rememberSaveable { mutableStateOf("") }
    var steps by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf(initial.toSet()) }
    val code = rememberSaveable { FeedbackReport.newCode() }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    var previewOpen by remember { mutableStateOf(false) }
    var consentFor by remember { mutableStateOf<(() -> Unit)?>(null) }
    var sent by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        summary = withContext(Dispatchers.IO) {
            val d = FeedbackDevice.device(app).toMap()
            "${d["机型"].orEmpty()} · ${d["系统"].orEmpty()} · 键盘设置 ${FeedbackDevice.settings(app).size} 项"
        }
    }
    val ready = problem.trim().length >= FeedbackReport.MIN_PROBLEM && !busy
    val chosen = recordings.filter { it.id in picked }.map { it.id }

    fun withConsent(action: () -> Unit) { if (Feedbacks.consented(app)) action() else consentFor = action }
    suspend fun report() = withContext(Dispatchers.IO) { Feedbacks.build(app, code, problem, steps, chosen) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("填写问题") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (ContribUpload.available()) Button(enabled = ready, modifier = Modifier.weight(1f), onClick = {
                    withConsent {
                        busy = true
                        scope.launch {
                            try {
                                val r = report()
                                withContext(Dispatchers.IO) { Feedbacks.upload(app, r, BuildConfig.VERSION_NAME) }
                                sent = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                FileLogger.e(TAG, "upload failed", e)
                                snackbar.showSnackbar(UiTexts.text(context, "上传失败：${e.message ?: "未知错误"}。可以点「分享」发给作者"))
                            } finally { busy = false }
                        }
                    }
                }) { Text("上传") }
                OutlinedButton(enabled = ready, modifier = Modifier.weight(1f), onClick = {
                    withConsent {
                        scope.launch {
                            try {
                                val r = report()
                                if (chosen.isNotEmpty()) {
                                    clipboard.setText(AnnotatedString(r.toShareText(BuildConfig.VERSION_NAME, System.currentTimeMillis())))
                                    com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                                        context, "完整诊断内容已复制到剪贴板，可在 GitHub Issue 中粘贴", android.widget.Toast.LENGTH_LONG,
                                    ).show()
                                }
                                val title = problem.trim().lineSequence().firstOrNull().orEmpty().take(80)
                                val body = buildString {
                                    append("### 问题描述\n")
                                    append(problem.trim()).append("\n\n")
                                    if (steps.isNotBlank()) {
                                        append("### 重现步骤\n")
                                        append(steps.trim()).append("\n\n")
                                    }
                                    append("### 环境信息\n")
                                    append("- CyIME 版本：").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.GIT_HASH).append(")\n")
                                    if (summary.isNotBlank()) append("- 设备与设置：").append(summary).append('\n')
                                    if (chosen.isNotEmpty()) append("\n> 脱敏运行日志已复制到剪贴板，可在此粘贴补充。\n")
                                }
                                val url = android.net.Uri.parse(GITHUB_NEW_ISSUE_URL).buildUpon()
                                    .appendQueryParameter("title", title)
                                    .appendQueryParameter("body", body)
                                    .build().toString()
                                uriHandler.openUri(url)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                FileLogger.e(TAG, "open github issue failed", e)
                                snackbar.showSnackbar(UiTexts.text(context, "打开 GitHub 失败：${e.message ?: "未知错误"}"))
                            }
                        }
                    }
                }) { Text("提 GitHub Issue") }
                OutlinedButton(enabled = ready, modifier = Modifier.weight(1f), onClick = {
                    withConsent {
                        scope.launch {
                            try {
                                val r = report()
                                val file = withContext(Dispatchers.IO) { Feedbacks.writeShareFile(app, r, BuildConfig.VERSION_NAME) }
                                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    clipData = android.content.ClipData.newRawUri(null, uri)
                                }
                                context.startActivity(Intent.createChooser(intent, UiTexts.text(context, "分享问题反馈")))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                FileLogger.e(TAG, "share failed", e)
                                snackbar.showSnackbar(UiTexts.text(context, "分享失败：${e.message ?: "未知错误"}"))
                            }
                        }
                    }
                }) { Text("分享") }
            }
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(value = problem, onValueChange = { problem = it.take(FeedbackReport.MAX_PROBLEM) },
                label = { Text("问题描述") }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("例如：在微信中使用九键输入时，候选栏突然消失") })
            OutlinedTextField(value = steps, onValueChange = { steps = it.take(FeedbackReport.MAX_STEPS) },
                label = { Text("重现步骤（选填）") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            Text("请勿填写手机号、密码等敏感信息。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingsGroupTitle("附加日志")
            if (recordings.isEmpty()) Text("未附加日志，可直接发送问题描述。", style = MaterialTheme.typography.bodyMedium)
            recordings.forEach { rec ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rec.id in picked, onCheckedChange = { on -> picked = if (on) picked + rec.id else picked - rec.id })
                    Text("${timeLabel(rec.startedAt)} · ${rec.mode.label} · ${rec.lines} 行", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("自动附加的信息：$summary", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                previewOpen = true
                preview = null
                scope.launch { preview = report().toShareText(BuildConfig.VERSION_NAME, System.currentTimeMillis()) }
            }) { Text("预览完整反馈") }
            Spacer(Modifier.heightIn(min = 24.dp))
        }
    }

    if (previewOpen) TextPreviewDialog(title = "反馈内容", text = preview, onDismiss = { previewOpen = false })

    consentFor?.let { pending ->
        AlertDialog(
            onDismissRequest = { consentFor = null },
            title = { Text("发给作者") },
            text = { Text(Feedbacks.CONSENT_TEXT) },
            confirmButton = {
                TextButton(onClick = { Feedbacks.setConsented(app); consentFor = null; pending() }) { Text("同意") }
            },
            dismissButton = { TextButton(onClick = { consentFor = null }) { Text("取消") } },
        )
    }

    if (sent) AlertDialog(
        onDismissRequest = { sent = false; onSent() },
        title = { Text("反馈已上传") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("反馈编号")
                androidx.compose.material3.Text(code, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
                Text("在反馈群中提供此编号，便于作者查找对应的反馈和日志。")
            }
        },
        confirmButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)); sent = false; onSent() }) { Text("复制编号") }
        },
        dismissButton = { TextButton(onClick = { sent = false; onSent() }) { Text("确定") } },
    )
}

/** 看一段日志或要发的全部内容（只显示最后 [PREVIEW_CHARS] 字）。 */
@Composable
private fun TextPreviewDialog(title: String, text: String?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 480.dp)) {
                if (text == null) Text("正在读取…")
                else {
                    if (text.length > PREVIEW_CHARS) Text("预览仅显示末尾部分，发送时将包含完整内容。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // 日志原样显示，不进界面翻译表。
                    androidx.compose.material3.Text(text.takeLast(PREVIEW_CHARS), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                        modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun timeLabel(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(ms))

private fun durationLabel(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 60 -> "$s 秒"
        s < 3600 -> "${s / 60} 分 ${s % 60} 秒"
        s < 86_400 -> "${s / 3600} 小时 ${s % 3600 / 60} 分"
        else -> "${s / 86_400} 天 ${s % 86_400 / 3600} 小时"
    }
}
