package com.kingzcheung.xime.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.settings.MarketPluginItem
import com.kingzcheung.xime.viewmodel.PluginMarketViewModel

/**
 * 插件市场的分组标题色。
 *
 * 与插件管理页的信任徽标同色：那边按插件落在哪一类信任级别取色，这里按条目所属的分组是否官方取色，
 * 两处看到的是同一件事（谁出版的），颜色不该各说各话。
 */
private val OfficialBadgeColor = Color(0xFF4CAF50)
private val ThirdPartyBadgeColor = Color(0xFFF57C00)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginsMarketTab(onInstalledDetail: (String) -> Unit, onManageSources: () -> Unit = {}) {
    val model: PluginMarketViewModel = viewModel()
    val state by model.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // 回到这一页时：已安装状态可能变了（刚装完、在别处卸了）；订阅列表也可能在插件源页被改过，
    // 后者只在指纹变了时才会真的重拉，平常来回切页不会额外发请求。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        model.refreshInstalled()
        model.refreshIfSourcesChanged()
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, it, Toast.LENGTH_LONG).show()
            model.clearMessage()
        }
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var version by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    PullToRefreshBox(isRefreshing = state.refreshing && state.plugins.isEmpty(), onRefresh = model::refresh) {
        LazyColumn(
            state = listState, modifier = Modifier.fillMaxSize().settingsGutterScroll(listState),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 分组名、源的数量、管理入口是同一件事的三个角度：这是什么、从几个地方取、去哪改。
            // 排成一行读起来才连得上；拆成两行会让页首看起来有四五道空行。
            item(key = "market-header") {
                MarketHeadRow(count = state.groups.size, onManage = onManageSources)
            }
            if (state.groups.isEmpty() && !state.refreshing) item {
                TextButton(onClick = model::refresh) { Text("目录暂不可用，点击重试") }
            }
            state.groups.forEachIndexed { index, group ->
                item(key = "source-group:${group.sourceId}") {
                    // 第一条源标题紧跟页首那一行，不用再撑间距；后面的组之间才需要隔开。
                    MarketSourceGroupHeader(name = group.sourceName, count = group.count, first = index == 0)
                }
                // 一个源失败只影响这一组：标题照留，下面是原因；别的组的条目照常显示。
                // 官方源失败时随包插件还在，所以先列条目，再把原因放到这一组末尾。
                items(group.plugins, key = { it.plugin.id }) { item ->
                    val plugin = item.plugin
                    val current = plugin.resolvedVersion()
                    val colors = pluginCategoryColors(plugin.pluginType)
                    val open = {
                        selected = plugin.id
                        version = current?.version.orEmpty()
                    }
                    MarketStoreCard(
                        icon = pluginCategoryIcon(plugin.pluginType),
                        iconContainerColor = colors.first, iconContentColor = colors.second,
                        title = plugin.name.ifBlank { plugin.id }, subtitle = plugin.description,
                        metaLine = listOfNotNull(pluginCategoryLabel(plugin.pluginType), current?.version).joinToString(" · "),
                        versions = emptyList(), selectedVersion = "", onSelectVersion = {},
                        onCardClick = open,
                        chips = { PublisherLine(official = group.official, author = plugin.author) },
                    ) {
                        TextButton(onClick = open, enabled = state.installing != plugin.id) {
                            Text(when {
                                state.installing == plugin.id -> "安装中"
                                !item.compatible -> "不兼容"
                                item.hasUpdate -> "更新"
                                item.installed -> "已安装"
                                else -> "获取"
                            })
                        }
                    }
                }
                if (group.failureReason != null) {
                    item(key = "source-failure:${group.sourceId}") {
                        Text(
                            "这次没取到：${group.failureReason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
    state.plugins.find { it.plugin.id == selected }?.let { item ->
        PluginMarketDialog(item, version, state.installing != null, { version = it }, { selected = null },
            onInstall = {
                item.plugin.versions.find { it.version == version }?.let { model.install(item, it) }
                selected = null
            },
            onManage = {
                selected = null
                onInstalledDetail(item.plugin.id)
            })
    }
}

/**
 * 页首一行：分组名、源的数量、管理入口。
 *
 * 数量紧跟分组名，用点隔开；管理贴右边缘。管理不再是带最小高度的按钮，
 * 否则它会把这一行撑到比文字高一倍，页首又会显得空。
 */
@Composable
private fun MarketHeadRow(count: Int, onManage: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "插件市场",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("market-section:插件市场"),
        )
        Spacer(Modifier.width(8.dp))
        Text("•", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(8.dp))
        Text(
            if (count > 0) "$count 个源" else "插件源",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Text(
            "管理",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable(role = Role.Button, onClick = onManage)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("market-manage-sources"),
        )
    }
}

/** 分组标题：源的显示名在左，这一组的条目数在右；样式沿用列表里的小标题。 */
@Composable
private fun MarketSourceGroupHeader(name: String, count: Int, first: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = if (first) 0.dp else 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name.ifBlank { "未知来源" },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "$count 个",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 出版方与作者：官方绿、第三方橙，作者跟在徽标后面。
 * 判据是条目所属的分组（这一条是从哪个源取回来的），不是插件自己的字段。
 */
@Composable
private fun PublisherLine(official: Boolean, author: String) {
    val color = if (official) OfficialBadgeColor else ThirdPartyBadgeColor
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.16f)) {
            Text(
                if (official) "官方" else "第三方",
                style = MaterialTheme.typography.labelSmall,
                color = color,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (author.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PluginMarketDialog(
    item: MarketPluginItem, version: String, busy: Boolean, select: (String) -> Unit,
    close: () -> Unit, onInstall: () -> Unit, onManage: () -> Unit,
) {
    val plugin = item.plugin
    val installed = item.installed && item.installedVersion == version
    AlertDialog(
        onDismissRequest = close, title = { Text(plugin.name.ifBlank { plugin.id }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plugin.description)
                MarketVersionSelector(plugin.versions.map { it.version }, version, select)
                if (plugin.warning.isNotBlank()) Text(plugin.warning)
                if (!item.compatible) Text("需要 NoIME ${item.minAppVersion} 或更高版本")
                // 字幕插件随安装包带着，装它不联网；它没有接口和密钥。
                else if (!item.installed && plugin.id == com.kingzcheung.xime.ui.caption.CaptionPlugin.ID) Text("装好后在键盘菜单里，不用联网。")
                // 日语插件：轻量版装的时候下载词库和转换引擎，带模型的安装包里本来就有。
                else if (!item.installed && plugin.id == com.kingzcheung.xime.settings.JapanesePlugin.ID) {
                    val context = LocalContext.current
                    val bytes = remember { com.kingzcheung.xime.settings.JapanesePack.downloadBytes(
                        com.kingzcheung.xime.settings.JapanesePack.missing(context)) }
                    Text("装好后日语出现在键盘的语言切换里。" +
                        if (bytes > 0) "要下载日语词库和转换引擎（约 ${formatModelMegabytes(bytes)}）。" else "不用下载。")
                }
                else if (!item.installed && plugin.pluginType == "tool") Text("安装后可从键盘菜单打开。请在插件设置中配置接口和密钥。")
                else if (!item.installed) Text("装好后到「已安装」点它，启用和设置都在那一页。")
            }
        },
        confirmButton = {
            TextButton(
                onClick = if (installed) onManage else onInstall,
                enabled = installed || (!busy && item.compatible && plugin.versions.any { it.version == version }),
            ) { Text(if (installed) "打开设置" else "安装此版本") }
        },
        dismissButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}
