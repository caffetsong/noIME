package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.PluginSourceEntry
import com.kingzcheung.xime.settings.PluginSourceUpdate
import com.kingzcheung.xime.settings.PluginSources
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.i18n.UiToast
import android.widget.Toast

/**
 * 插件源：插件市场从哪些地方取目录。
 *
 * 这一页自己读列表、改完自己重读。源就存在本机的订阅列表里，没有别的页面同时持有它，
 * 拉一份到 ViewModel 里只会多出一份要同步的副本。
 *
 * 本页不发网络请求：这里只管「订阅了谁」，谁有几条插件是市场页的事。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginSourcesContent(onBack: () -> Unit) {
    val context = LocalContext.current
    var sources by remember { mutableStateOf(PluginSources.sources(context)) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PluginSourceEntry?>(null) }
    var deleting by remember { mutableStateOf<PluginSourceEntry?>(null) }

    val official = sources.firstOrNull { it.official }
    val custom = sources.filterNot { it.official }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("插件源") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().settingsGutterScroll(listState).padding(padding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "官方源跟着上游更新，装出来的插件标为官方。自己添加的源装出来的插件标为第三方。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }

            item { MarketSectionLabel("内置") }
            if (official != null) {
                item(key = "source:${official.id}") {
                    PluginSourceCard(entry = official, onClick = null, trailing = { BuiltinTag() })
                }
            }

            item { MarketSectionLabel("已添加") }
            if (custom.isEmpty()) {
                item(key = "sources-empty") {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
                        Text(
                            "还没有添加别的源，插件市场只显示官方目录。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = {
                            when (val result = PluginSources.restoreDefaults(context)) {
                                is PluginSourceUpdate.Success -> sources = result.sources
                                is PluginSourceUpdate.Rejected ->
                                    UiToast.makeText(context, sourceRejectText(result.reason), Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("恢复默认订阅") }
                    }
                }
            } else {
                items(custom, key = { it.id }) { entry ->
                    PluginSourceCard(
                        entry = entry,
                        onClick = { editing = entry },
                        trailing = {
                            IconButton(onClick = { deleting = entry }) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "删除这个源",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                }
            }

            item {
                OutlinedButton(
                    onClick = { adding = true },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("添加源")
                }
            }
        }
    }

    if (adding) {
        PluginSourceEditDialog(
            entry = null,
            onDismiss = { adding = false },
            // 标识不让人填：它只用于归属与去重，界面上看到的是名字。
            save = { name, address -> PluginSources.add(context, newSourceId(), name, listOf(address)) },
            onSaved = { sources = it; adding = false },
        )
    }

    editing?.let { entry ->
        PluginSourceEditDialog(
            entry = entry,
            onDismiss = { editing = null },
            // 编辑只改第一条线路，其余线路原样保留：界面上一张卡片只显示一条地址。
            save = { name, address ->
                PluginSources.update(context, entry.id, name, listOf(address) + entry.baseUrls.drop(1))
            },
            onSaved = { sources = it; editing = null },
        )
    }

    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除插件源") },
            text = {
                Text("「${entry.name.ifBlank { entry.id }}」不再出现在插件市场。已经装好的插件不会被卸载，官方或第三方的标记也不会变。")
            },
            confirmButton = {
                TextButton(onClick = {
                    when (val result = PluginSources.remove(context, entry.id)) {
                        is PluginSourceUpdate.Success -> {
                            sources = result.sources
                            deleting = null
                        }
                        // 兜底：官方源的删除入口界面上没有，真走到这里也只提示，不动数据。
                        is PluginSourceUpdate.Rejected -> {
                            deleting = null
                            UiToast.makeText(context, sourceRejectText(result.reason), Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

/** 一个源在列表里的样子：名字、地址，右边可以是删除按钮，也可以是「内置」。 */
@Composable
private fun PluginSourceCard(
    entry: PluginSourceEntry,
    onClick: (() -> Unit)?,
    trailing: @Composable () -> Unit = {},
) {
    Card(
        modifier = if (onClick != null) {
            Modifier.fillMaxWidth().clickable { onClick() }
        } else {
            Modifier.fillMaxWidth()
        },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.name.ifBlank { entry.id },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                trailing()
                Spacer(Modifier.width(6.dp))
            }
            Text(
                sourceAddressLine(entry),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 「内置」：官方源不可增删改，这张牌只说明它从哪来。 */
@Composable
private fun BuiltinTag() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
    ) {
        Text(
            "内置",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** 添加/编辑源。地址必填，名称可空（空则沿用原名，新源用标识顶上）。 */
@Composable
private fun PluginSourceEditDialog(
    entry: PluginSourceEntry?,
    onDismiss: () -> Unit,
    save: (name: String, address: String) -> PluginSourceUpdate,
    onSaved: (List<PluginSourceEntry>) -> Unit,
) {
    var name by remember { mutableStateOf(entry?.name.orEmpty()) }
    var address by remember { mutableStateOf(entry?.baseUrls?.firstOrNull().orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (entry == null) "添加插件源" else "编辑插件源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称（可以留空）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; error = null },
                    label = { Text("地址") },
                    placeholder = { Text("https://") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (entry != null && entry.baseUrls.size > 1) {
                    Text(
                        "另外 ${entry.baseUrls.size - 1} 条线路保持原样。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = address.isNotBlank(),
                onClick = {
                    when (val result = save(name, address.trim())) {
                        is PluginSourceUpdate.Success -> onSaved(result.sources)
                        // 拒绝留在弹窗里：地址写错了要能就地改，别把窗口关掉让人重来一遍。
                        is PluginSourceUpdate.Rejected -> error = sourceRejectText(result.reason)
                    }
                },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 新源的标识：界面不让人填，用时刻保证不撞。改了标识不影响已经装好的插件。 */
private fun newSourceId(): String = "src-${System.currentTimeMillis()}"

/** 地址一行：未配置直说，多条线路只列第一条并注明总数。 */
private fun sourceAddressLine(entry: PluginSourceEntry): String {
    val first = entry.baseUrls.firstOrNull().orEmpty()
    if (first.isBlank()) return "地址未设置"
    return if (entry.baseUrls.size > 1) "$first · 共 ${entry.baseUrls.size} 条线路" else first
}

/** 拒绝原因的中文说法。六种都要有：存储层只报告原因，怎么讲由界面决定。 */
private fun sourceRejectText(reason: PluginSourceUpdate.Reason): String = when (reason) {
    PluginSourceUpdate.Reason.OFFICIAL_IMMUTABLE -> "官方源不能改，也不能删。"
    PluginSourceUpdate.Reason.BLANK_ADDRESS -> "地址不能空着，填一条 https 开头的地址。"
    PluginSourceUpdate.Reason.NOT_HTTPS -> "地址要以 https 开头，插件包要通过加密连接取回来。"
    PluginSourceUpdate.Reason.DUPLICATE_ID -> "源的标识冲突了，稍后再试。"
    PluginSourceUpdate.Reason.INVALID_ID -> "源的标识无效，稍后再试。"
    PluginSourceUpdate.Reason.NOT_FOUND -> "这个源已经不在了，返回上一页重新打开。"
}
