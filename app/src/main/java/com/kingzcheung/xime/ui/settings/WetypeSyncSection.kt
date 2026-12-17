package com.kingzcheung.xime.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import com.kingzcheung.xime.clipboard.sync.wetype.WetypeCredentials
import com.kingzcheung.xime.clipboard.sync.wetype.WetypeSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 剪贴板同步里的「微信输入法互通」：个人自用的自研客户端。
 * 凭证（uin / 会话密钥 / dev_blob）由用户自己用文档里的工具抓一次，从文件选进来；不进 APK、不进备份。
 * 纯文本；键盘显示时每 3 秒轮询一次，收起即停。
 */
@Composable
internal fun WetypeSyncSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(WetypeCredentials.enabled(context)) }
    var cred by remember { mutableStateOf(WetypeCredentials.load(context)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val status by WetypeSync.status.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { WetypeCredentials.importFiles(context, uris) }
            busy = false
            result.onSuccess {
                cred = it
                message = "凭证已导入：uin …${it.uin.toString().takeLast(4)}"
            }.onFailure { message = "导入失败：${it.message}" }
        }
    }

    SettingsSection(title = "微信输入法互通（实验）") {
        SettingsToggleItem(
            icon = Icons.TwoTone.Sync,
            title = "启用微信输入法互通",
            subtitle = "键盘显示时每 3 秒拉一次；本机复制的文字发到同一设备组（只传纯文本）",
            checked = enabled,
            onCheckedChange = { on ->
                WetypeSync.setEnabled(context, on)
                enabled = on
            },
        )
        SettingsItem(
            icon = Icons.TwoTone.Sync,
            title = "从应用目录导入（推荐）",
            subtitle = "读取 Android/data/com.caffet.noime/files/wetype/ 里的 cur_key.json 与 dev_blob.bin",
            onClick = {
                if (busy) return@SettingsItem
                busy = true
                message = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) { WetypeCredentials.importFromAppDir(context) }
                    busy = false
                    result.onSuccess {
                        cred = it
                        message = "凭证已导入：uin …${it.uin.toString().takeLast(4)}"
                    }.onFailure { message = "导入失败：${it.message}" }
                }
            },
        )
        SettingsItem(
            icon = Icons.TwoTone.Sync,
            title = if (cred == null) "导入凭证" else "重新导入凭证",
            subtitle = "选择 cur_key.json（uin / key）和 dev_blob.bin，可一次多选",
            onClick = { if (!busy) picker.launch(arrayOf("*/*")) },
            status = if (cred != null) "已导入" else "未导入",
        )
        cred?.let { c ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    "uin …${c.uin.toString().takeLast(4)} · 组 ${c.groupId} · key …${c.suffix}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "状态：$status",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        message?.let { m ->
            Text(
                m,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}
