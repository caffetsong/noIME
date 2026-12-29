package com.kingzcheung.xime.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.plugin.PluginConfigStoreImpl
import com.kingzcheung.xime.ui.i18n.Text

/**
 * 翻译、AI 改写、AI 回复合成一份接口设置时，和现在用的不一样的旧的几份（12-14：用户的密钥升级后不能找不回来）。
 * 没有留着的就不显示。换上 = 和现在用的对调（换下来的也留在这里）；删掉要确认。[onChanged]：现在用的变了，表单重读。
 */
@Composable
internal fun KeptAiConnectionSection(store: PluginConfigStoreImpl, onChanged: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableStateOf(0) }
    val kept = remember(store, revision) { store.keptConnections() }
    var discarding by remember { mutableStateOf<PluginConfigStoreImpl.KeptConnection?>(null) }
    if (kept.isEmpty()) return
    SettingsSection(title = "升级前的接口设置") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "翻译、AI 改写、AI 回复现在共用一份接口设置。下面这几份和现在用的不一样，原样留着、不会用到；换上哪份，换下来的那份也留在这里。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            kept.forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.from, fontWeight = FontWeight.Medium)
                    val summary = listOfNotNull(
                        item.apiKey?.let { "密钥 $it" },
                        item.baseUrl,
                        item.model,
                        "星火 APIPassword".takeIf { item.sparkPassword },
                    ).joinToString(" · ")
                    if (summary.isNotEmpty()) Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            store.useKeptConnection(item.slot)
                            revision++
                            onChanged()
                            com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "已换上，原来用的留在这里", Toast.LENGTH_SHORT).show()
                        }) { Text("换上这一份") }
                        TextButton(onClick = { discarding = item }) { Text("删掉") }
                    }
                }
            }
        }
    }
    discarding?.let { item ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text("删掉这份接口设置？") },
            text = { Text("删掉后找不回来。现在用的那份不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    store.discardKeptConnection(item.slot)
                    discarding = null
                    revision++
                }) { Text("删掉", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text("取消") } },
        )
    }
}
