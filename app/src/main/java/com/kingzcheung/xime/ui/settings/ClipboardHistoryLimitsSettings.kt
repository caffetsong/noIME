package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.clipboard.CLIPBOARD_IMAGE_CACHE_MB_OPTIONS
import com.kingzcheung.xime.clipboard.ClipboardHistoryLimits
import com.kingzcheung.xime.clipboard.ClipboardImages
import com.kingzcheung.xime.clipboard.clipboardImageCacheMbLabel
import com.kingzcheung.xime.clipboard.ClipboardFilter
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.clipboard.ClipboardRetention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 剪贴板历史的「数量上限」和「保留时间」(用户 11-03)：选项和叫法同 Windows 版，另加「5000 条」「不限」给拿剪贴板存文档的人。
 * 固定的和分组里的不计入、不删除，图片另有「图片占用上限」。改小后会删记录时先说删几条，确认后才删。
 */
@Composable
internal fun ClipboardHistoryLimitsSetting() {
    val context = LocalContext.current
    val manager = remember(context) { ClipboardManager.getInstance(context) }
    val scope = rememberCoroutineScope()
    var limits by remember { mutableStateOf<ClipboardHistoryLimits?>(null) }
    var pending by remember { mutableStateOf<Pair<ClipboardHistoryLimits, Int>?>(null) }
    // 库读不出来时先显示默认的，不让设置页（和键盘同一个进程）退出。
    LaunchedEffect(manager) {
        try { limits = manager.historyLimits() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { com.kingzcheung.xime.util.FileLogger.e("Clipboard", "Could not read the limits", e) }
    }
    fun save(next: ClipboardHistoryLimits) {
        limits = next
        manager.setHistoryLimits(next)
    }
    fun choose(next: ClipboardHistoryLimits) {
        scope.launch {
            val removed = try { manager.removedBy(next) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    // 数不出要删几条就不改：不能没说一声就删。
                    com.kingzcheung.xime.util.FileLogger.e("Clipboard", "Could not count the records", e)
                    com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "没有保存成功，请重试", android.widget.Toast.LENGTH_LONG).show()
                    return@launch
                }
            if (removed > 0) pending = next to removed else save(next)
        }
    }
    val shown = limits ?: ClipboardHistoryLimits(ClipboardRetention.DEFAULT_COUNT, ClipboardRetention.DEFAULT_DAYS)
    // 用户 11-17：剪贴板图片限制大小，默认 200 MB，可以调。
    val images = remember(context) { ClipboardImages.getInstance(context) }
    var imageMb by remember { mutableStateOf(images.cacheLimitMb()) }
    // 12-07：一组三个单选（14 个圆点）改成三条分段按钮，顶上一句现在存了多少，选的时候心里有数。
    val textCount by manager.unpinnedCount.collectAsState()
    var imageBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(imageMb) { imageBytes = withContext(Dispatchers.IO) { runCatching { images.cacheUsedBytes() }.getOrNull() } }
    // 按类型清空（群友 12-13：只想删「电话」下面的）：每类现在有几条，历史一变就重数。
    var categoryCounts by remember { mutableStateOf<Map<ClipboardFilter, Int>?>(null) }
    var clearing by remember { mutableStateOf<Pair<ClipboardFilter, Int>?>(null) }
    LaunchedEffect(textCount) { categoryCounts = manager.countCategories(CLIPBOARD_CLEARABLE_KINDS) }
    SettingsSection(title = "保存", searchKey = "历史记录", content = {
        Text(clipboardUsageLine(textCount, imageBytes), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp).testTag("clipboard-usage"))
        SettingsChoiceRow("数量上限", "超出时删最早的，固定和分组的不算") {
            SettingsSegmented(ClipboardRetention.COUNT_OPTIONS, shown.maxCount, ::shortCountLabel, "clipboard-max-count",
                enabled = limits != null) { choose(shown.copy(maxCount = it)) }
        }
        SettingsChoiceRow("保留时间", "到期自动删，固定和分组的保留") {
            SettingsSegmented(ClipboardRetention.DAY_OPTIONS, shown.keepDays, ClipboardRetention::daysLabel, "clipboard-keep-days",
                enabled = limits != null) { choose(shown.copy(keepDays = it)) }
        }
        SettingsChoiceRow("图片占用上限", "超出时删最早的图片，固定的保留") {
            SettingsSegmented(CLIPBOARD_IMAGE_CACHE_MB_OPTIONS, imageMb, ::clipboardImageCacheMbLabel, "clipboard-image-cache") {
                imageMb = it
                images.setCacheLimitMb(it)
            }
        }
        SettingsChoiceRow("按类型清空", "只删这一类里没固定、没分组的；键盘上剪贴板在这一类时，⋯ 菜单里也能清空") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CLIPBOARD_CLEARABLE_KINDS.forEach { kind ->
                    val count = categoryCounts?.get(kind)
                    OutlinedButton(onClick = { clearing = kind to (count ?: 0) }, enabled = (count ?: 0) > 0,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.weight(1f).testTag("clipboard-clear-kind:${kind.name}")) {
                        // 分类名单独一段，英文界面能翻；数字跟在后面。
                        Text(kind.label, maxLines = 1)
                        if (count != null) Text(" $count", maxLines = 1)
                    }
                }
            }
        }
    })
    clearing?.let { (kind, count) ->
        AlertDialog(
            onDismissRequest = { clearing = null },
            title = { Text("删除「${kind.label}」里 $count 条记录？") },
            text = { Text("固定的和分组里的保留，其余删除后无法恢复。") },
            confirmButton = {
                Button(onClick = { clearing = null; manager.clearCategory(kind) },
                    modifier = Modifier.testTag("clipboard-clear-kind-confirm")) { Text("删除") }
            },
            dismissButton = { OutlinedButton(onClick = { clearing = null }) { Text("取消") } },
        )
    }
    pending?.let { (next, removed) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("删掉 $removed 条记录？") },
            text = { Text("按新设置，较早的 $removed 条历史记录会被删掉，固定和分组的保留。") },
            confirmButton = { Button(onClick = { pending = null; save(next) }) { Text("删除") } },
            dismissButton = { OutlinedButton(onClick = { pending = null }) { Text("取消") } },
        )
    }
}

/** 「保存」顶上那句：现在存了几条文字、图片占多大（还没读到就只说文字）。 */
internal fun clipboardUsageLine(textCount: Int, imageBytes: Long?): String {
    val text = "现在存着 ${textCount.coerceAtLeast(0)} 条未固定的文字"
    val mb = imageBytes ?: return text
    val size = if (mb >= 1024L * 1024 * 1024) "%.1f GB".format(mb / (1024.0 * 1024 * 1024))
        else "${(mb + 512 * 1024) / (1024 * 1024)} MB"
    return "$text，图片占 $size"
}

/** 分段按钮一格放得下的叫法：「1000」不带「条」，「不限」照旧。 */
private fun shortCountLabel(count: Int): String =
    if (count == ClipboardRetention.UNLIMITED) "不限" else count.toString()

/**
 * 设置页「按类型清空」列出的几类：自动认出来的四类。「文本」就是全部文字（用「清空剪贴板历史」），图片不在文字库里，
 * 在键盘上「图片」那一页的 ⋯ 菜单清空。
 */
internal val CLIPBOARD_CLEARABLE_KINDS =
    listOf(ClipboardFilter.LINK, ClipboardFilter.ADDRESS, ClipboardFilter.PHONE, ClipboardFilter.EMAIL)
