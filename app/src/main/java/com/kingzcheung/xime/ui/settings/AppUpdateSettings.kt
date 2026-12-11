package com.kingzcheung.xime.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.twotone.NewReleases
import androidx.compose.material.icons.twotone.SystemUpdate
import androidx.compose.material.icons.twotone.Update
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.update.AppRelease
import com.kingzcheung.xime.update.AppReleaseAsset
import com.kingzcheung.xime.update.AppUpdateCatalog
import com.kingzcheung.xime.update.AppUpdateState
import com.kingzcheung.xime.update.AppUpdater
import com.kingzcheung.xime.update.ReleaseNoteMarkdown
import com.kingzcheung.xime.update.ReleaseNotes

/** 按要下的安装包说是哪种版本：用户可能改下了和现在装的不一样的那种。 */
private fun editionName(asset: AppReleaseAsset): String = if (AppUpdateCatalog.isFullEdition(asset)) "完整版" else "轻量版"

/** 设置首页要提示的新版本：查到了、正在下或已下好但还没装。 */
internal fun pendingUpdate(state: AppUpdateState): AppRelease? = when (state) {
    is AppUpdateState.Available -> state.release
    is AppUpdateState.Downloading -> state.release
    is AppUpdateState.ReadyToInstall -> state.release
    else -> null
}

private fun updateSubtitle(state: AppUpdateState): String {
    val current = BuildConfig.VERSION_NAME
    return when (state) {
        AppUpdateState.Idle -> "当前版本 $current，点击检查更新"
        AppUpdateState.Checking -> "正在检查…"
        is AppUpdateState.UpToDate -> when (state.latest) {
            null -> "暂无正式版"
            else -> "已是最新版本。当前版本 $current，最新正式版 ${state.latest}"
        }
        is AppUpdateState.Available -> state.release.asset?.let { asset ->
            "${state.release.version} ${editionName(asset)} ${formatModelMegabytes(asset.sizeBytes)}，点击查看更新内容"
        } ?: if (AppUpdater.privateBuild) "${state.release.version} 已发布，点击查看发布页"
        else "${state.release.version} 暂无适用于此设备的安装包，点击查看发布页"
        is AppUpdateState.Downloading -> {
            val total = if (state.total > 0) " / ${formatModelMegabytes(state.total)}" else ""
            "正在下载 ${state.release.version}${state.release.asset?.let { " " + editionName(it) }.orEmpty()}：${formatModelMegabytes(state.downloaded)}$total，点击暂停"
        }
        is AppUpdateState.ReadyToInstall -> "${state.release.version}${state.release.asset?.let { " " + editionName(it) }.orEmpty()} 已下载，点击安装"
        is AppUpdateState.Failed -> "${state.message}，点击重试"
    }
}

private fun updateStatus(state: AppUpdateState): Pair<String, SettingsStatusTone>? = when (state) {
    AppUpdateState.Idle -> null
    AppUpdateState.Checking -> "检查中" to SettingsStatusTone.NEUTRAL
    is AppUpdateState.UpToDate -> "已是最新" to SettingsStatusTone.OK
    is AppUpdateState.Available -> "新版本" to SettingsStatusTone.OK
    is AppUpdateState.Downloading ->
        (if (state.total > 0) "${(state.downloaded * 100 / state.total).coerceIn(0, 100)}%" else "下载中") to SettingsStatusTone.NEUTRAL
    is AppUpdateState.ReadyToInstall -> "可安装" to SettingsStatusTone.OK
    is AppUpdateState.Failed -> "失败" to SettingsStatusTone.WARNING
}

/** 关于页「版本更新」：手动检查更新随时可点；自动检查默认开；更新后提示更新内容默认开（自用版默认关）。 */
@Composable
internal fun AppUpdateSection() {
    if (!AppUpdater.supported) return
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val state by AppUpdater.state.collectAsState()
    var autoCheck by remember { mutableStateOf(AppUpdater.isAutoCheckEnabled(context)) }
    var notesPrompt by remember { mutableStateOf(ReleaseNotes.isPromptEnabled(context)) }
    val prompt = rememberAppUpdatePrompt()
    // 点「检查更新」查到新版本时直接弹出更新内容；自动检查查到的不弹，只在首页和这一行提示。
    var checkingByHand by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        when (val current = state) {
            AppUpdateState.Checking -> { checkingByHand = true }
            is AppUpdateState.Available -> {
                if (checkingByHand) prompt.notesFor = current.release
                checkingByHand = false
            }
            else -> { checkingByHand = false }
        }
    }

    SettingsSection(title = "版本更新") {
        val status = updateStatus(state)
        SettingsItem(
            icon = Icons.TwoTone.SystemUpdate,
            title = "检查更新",
            subtitle = updateSubtitle(state),
            status = status?.first,
            statusTone = status?.second ?: SettingsStatusTone.NEUTRAL,
            onClick = {
                when (val current = state) {
                    AppUpdateState.Checking -> Unit
                    is AppUpdateState.Available -> { prompt.notesFor = current.release }
                    is AppUpdateState.Downloading -> AppUpdater.cancelDownload()
                    is AppUpdateState.ReadyToInstall -> if (!AppUpdater.install(context, current.file)) {
                        com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "请允许 NoIME 安装应用，然后重新点击「检查更新」", Toast.LENGTH_LONG).show()
                    }
                    is AppUpdateState.Failed -> current.release?.let { prompt.startDownload(context, uriHandler, it) } ?: AppUpdater.check(context)
                    else -> AppUpdater.check(context)
                }
            },
        )
        // 有新版时也可以改下另一种版本（完整版换轻量版省空间，或反过来）。两种包包名、签名相同，覆盖安装不丢数据。
        (state as? AppUpdateState.Available)?.release?.takeIf { it.asset != null && it.otherEdition != null }?.let { release ->
            val other = release.otherEdition!!
            val toFull = AppUpdateCatalog.isFullEdition(other)
            HorizontalDivider(
                modifier = Modifier.padding(start = 56.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            SettingsItem(
                icon = Icons.TwoTone.SystemUpdate,
                title = "改下${editionName(other)}",
                subtitle = "${release.version} ${editionName(other)} ${formatModelMegabytes(other.sizeBytes)}，" +
                    (if (toFull) "内置模型，可离线使用" else "不含模型，可按需下载") + "，点击下载",
                onClick = { prompt.startDownload(context, uriHandler, release.switchEdition()) },
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 56.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
        SettingsToggleItem(
            icon = Icons.TwoTone.Update,
            title = "自动检查更新",
            subtitle = "有新版本时提示，不自动下载",
            checked = autoCheck,
            onCheckedChange = { enabled ->
                autoCheck = enabled
                AppUpdater.setAutoCheckEnabled(context, enabled)
            },
        )
        HorizontalDivider(
            modifier = Modifier.padding(start = 56.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
        SettingsToggleItem(
            icon = Icons.TwoTone.NewReleases,
            title = "更新后提示更新内容",
            subtitle = "更新后在设置首页提示一次",
            checked = notesPrompt,
            onCheckedChange = { enabled ->
                notesPrompt = enabled
                ReleaseNotes.setPromptEnabled(context, enabled)
            },
        )
    }

    AppUpdatePromptDialogs(prompt)
}

/** 更新内容弹窗和移动数据确认，关于页和设置首页共用。 */
@Stable
internal class AppUpdatePrompt {
    /** 正在给用户看更新内容的版本。 */
    var notesFor by mutableStateOf<AppRelease?>(null)
    var meteredFor by mutableStateOf<AppRelease?>(null)

    /** 开始下载：没有适合的安装包（或自用版）去发布页；用移动数据时先问。 */
    fun startDownload(context: android.content.Context, uriHandler: UriHandler, release: AppRelease) {
        if (release.asset == null) uriHandler.openUri(release.pageUrl)
        else if (AppUpdater.isMeteredNetwork(context)) meteredFor = release
        else AppUpdater.download(context, release)
    }
}

@Composable
internal fun rememberAppUpdatePrompt(): AppUpdatePrompt = remember { AppUpdatePrompt() }

@Composable
internal fun AppUpdatePromptDialogs(prompt: AppUpdatePrompt) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    prompt.notesFor?.let { release ->
        AppUpdateNotesDialog(
            release = release,
            onUpdate = {
                prompt.notesFor = null
                AppUpdater.clearSkip(context)
                prompt.startDownload(context, uriHandler, release)
            },
            onLater = { prompt.notesFor = null },
            onSkip = {
                prompt.notesFor = null
                AppUpdater.skip(context, release.version)
            },
        )
    }
    prompt.meteredFor?.let { release ->
        AlertDialog(
            onDismissRequest = { prompt.meteredFor = null },
            title = { Text("用移动数据下载？") },
            text = { Text("当前使用移动数据。${release.version} ${release.asset?.let(::editionName).orEmpty()} 安装包大小约为 ${formatModelMegabytes(release.asset?.sizeBytes ?: 0L)}。") },
            confirmButton = {
                TextButton(onClick = {
                    prompt.meteredFor = null
                    AppUpdater.download(context, release)
                }) { Text("下载") }
            },
            dismissButton = {
                TextButton(onClick = { prompt.meteredFor = null }) { Text("等 Wi-Fi") }
            }
        )
    }
}

/**
 * 下载前先看这一版（和中间跳过的几版）改了什么，再选「更新」「稍后」「跳过此版本」。
 * 说明取自发布页正文；取不到时给发布页链接。
 */
@Composable
private fun AppUpdateNotesDialog(release: AppRelease, onUpdate: () -> Unit, onLater: () -> Unit, onSkip: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val current = BuildConfig.VERSION_NAME
    val notes = release.notes
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text("NoIME ${release.version} 可以更新") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (notes.size > 1) "当前版本 $current，另有 ${notes.size - 1} 个历史版本。按发布时间倒序排列，点击版本号可展开详情。"
                    else if (notes.isNotEmpty()) "当前版本 $current，以下为本次更新内容"
                    else "当前版本 $current，最新版本 ${release.version}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                release.asset?.let { asset ->
                    Text("安装包约 ${formatModelMegabytes(asset.sizeBytes)}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (notes.isEmpty()) {
                    Text("无法获取更新说明，点击前往发布页查看",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { uriHandler.openUri(release.pageUrl) })
                }
                notes.forEachIndexed { index, note ->
                    ReleaseNoteCard(note, current, initiallyExpanded = index == 0)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onUpdate) { Text(if (release.asset == null) "查看发布页" else "更新") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onSkip) { Text("跳过此版本") }
                TextButton(onClick = onLater) { Text("稍后") }
            }
        },
    )
}

/**
 * 设置首页顶上的新版本提示。查到新版本时点了先看更新内容，在弹窗里选更新；正在下或已下好时点了去关于页。
 */
@Composable
internal fun AppUpdateHomeNotice(state: AppUpdateState, release: AppRelease, onShowNotes: () -> Unit, onOpenAbout: () -> Unit) {
    val summary = remember(release) { release.notes.firstOrNull()?.let { ReleaseNoteMarkdown.summary(it.markdown, maxChars = 40) }.orEmpty() }
    val subtitle = when (state) {
        is AppUpdateState.Downloading ->
            if (state.total > 0) "下载进度 ${(state.downloaded * 100 / state.total).coerceIn(0, 100)}%，点击前往「关于」查看"
            else "正在下载，点击前往「关于」查看"
        is AppUpdateState.ReadyToInstall -> "下载完成，点击前往「关于」安装"
        else -> if (summary.isNotEmpty()) "新内容：$summary" else "当前版本 ${BuildConfig.VERSION_NAME}，点击查看更新内容"
    }
    SettingsSection(title = "版本更新") {
        SettingsItem(
            icon = Icons.TwoTone.SystemUpdate,
            title = "NoIME ${release.version} 可以更新",
            subtitle = subtitle,
            status = "新版本",
            statusTone = SettingsStatusTone.OK,
            onClick = if (state is AppUpdateState.Available) onShowNotes else onOpenAbout,
            showArrow = true,
        )
    }
}

/** 更新后设置首页顶上的一次性提示：点了去「更新内容」，点 × 只关掉；两样都记成这一版已看过。 */
@Composable
internal fun ReleaseNotesHomeNotice(onOpen: () -> Unit, onDismiss: () -> Unit) {
    SettingsSection(title = "更新内容") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                SettingsItem(
                    icon = Icons.TwoTone.NewReleases,
                    title = "已更新到 NoIME ${BuildConfig.VERSION_NAME}",
                    subtitle = "查看本次更新内容",
                    onClick = onOpen,
                    searchKey = "已更新提示",
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.padding(end = 4.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "不再提示这一版",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
