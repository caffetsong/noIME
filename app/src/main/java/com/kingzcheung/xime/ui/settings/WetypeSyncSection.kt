package com.kingzcheung.xime.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.kingzcheung.xime.clipboard.sync.wetype.WetypeSetup
import com.kingzcheung.xime.clipboard.sync.wetype.WetypeSync
import android.os.Build
import kotlinx.coroutines.launch

/**
 * 剪贴板同步里的「微信输入法互通」：协议实现移植自 mkdir700/wx-ime-sdk。
 * 新装设备零导入：生成新身份并注册新 uin → PC 微信输入法出 6 位匹配码 → 在这里输入匹配码入组。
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
    var code by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf(Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android") }
    var devices by remember { mutableStateOf<List<WetypeSetup.PairedDevice>>(emptyList()) }
    val status by WetypeSync.status.collectAsState()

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
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            OutlinedTextField(
                value = deviceName,
                onValueChange = { deviceName = it.take(128) },
                label = { Text("设备名称（显示在电脑的微信输入法里）") },
                supportingText = { Text("点「生成新身份」时生效；生成后要改名只能重新生成身份") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SettingsItem(
            icon = Icons.TwoTone.Sync,
            title = "生成新身份（无账号）",
            subtitle = "本地生成新设备身份并向服务端注册新 uin（协议移植自 wx-ime-sdk）；随后用 PC 的 6 位匹配码入组",
            onClick = {
                if (busy) return@SettingsItem
                busy = true
                message = null
                scope.launch {
                    val result = WetypeSetup.coldStart(context, deviceName)
                    busy = false
                    result.onSuccess {
                        cred = it
                        devices = emptyList()
                        message = "新身份已生成：uin …${it.uin.toString().takeLast(4)}。现在在 PC「关联设备」出码，把匹配码填到下面"
                    }.onFailure { message = "生成失败：${it.message}" }
                }
            },
        )
        cred?.let { c ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    "uin …${c.uin.toString().takeLast(4)} · 设备 ${c.deviceName}" +
                        if (c.groupId > 0L) " · 组 ${c.groupId}" else " · 未入组",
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
        if (cred != null) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (busy) return@OutlinedButton
                        busy = true
                        message = null
                        scope.launch {
                            val result = WetypeSetup.listDevices(context)
                            busy = false
                            result.onSuccess { devices = it }
                                .onFailure { message = "读取设备失败：${it.message}" }
                        }
                    },
                    enabled = !busy,
                ) { Text("查看已配对设备（devices）") }
                devices.forEach { d ->
                    Text(
                        "${d.name} · uin …${d.uin.toString().takeLast(6)} · ${if (d.platform == 1) "手机/平板" else "电脑"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        if (cred != null) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.filter { ch -> ch.isDigit() }.take(6) },
                    label = { Text("PC 微信输入法生成的 6 位匹配码") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (busy) return@Button
                        busy = true
                        message = null
                        scope.launch {
                            val result = WetypeSetup.bindByCode(context, code)
                            busy = false
                            result.onSuccess { message = "已入组：设备组 ${WetypeCredentials.groupId(context)}" }
                                .onFailure { message = "绑定失败：${it.message}" }
                        }
                    },
                    enabled = !busy && code.length == 6,
                ) { Text("用匹配码绑定") }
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
