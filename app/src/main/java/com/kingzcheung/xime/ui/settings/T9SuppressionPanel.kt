package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.LegacySuppression
import com.kingzcheung.xime.settings.WordLookup
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 已删除（永久屏蔽）的字词列表：包含查词页「删除」写入的全部键盘隐藏列表（cyime-hidden）与旧版九键屏蔽列表（t9-suppressed）。
 * 支持搜索与一键放回恢复。
 */
@Composable
internal fun T9SuppressionPanel() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // word -> true 为仅九键屏蔽列表，false 为全部键盘隐藏列表
    var words by remember { mutableStateOf<List<Pair<String, Boolean>>>(emptyList()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    // 旧版九键长按删掉、升级后放回的词数（LegacySuppression）。
    var released by remember { mutableStateOf(0) }
    LaunchedEffect(context) {
        try {
            words = withContext(Dispatchers.IO) { WordLookup.deletedEntries(context) }
            released = withContext(Dispatchers.IO) {
                LegacySuppression.releasedCount(File(context.filesDir, "rime"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "暂时读不到，请稍后再试"
        } finally { busy = false }
    }
    val needle = searchQuery.trim()
    val filtered = remember(words, needle) {
        if (needle.isEmpty()) words else words.filter { (word, _) -> word.contains(needle, ignoreCase = true) }
    }
    val listState = rememberLazyListState()
    LazyColumn(state = listState, modifier = Modifier.settingsGutterScroll(listState).fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (words.isNotEmpty()) {
            item {
                DictionarySearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "搜索已删除的字词",
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = RoundedCornerShape(28.dp),
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = if (searchQuery.isEmpty()) null else {
                        { IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Clear, contentDescription = tr("清空")) } }
                    },
                )
            }
        }
        if (released > 0) item {
            SettingsNote("旧版本九键长按删掉的 $released 个词，升级后已经放回，能正常打出。不想要的，在「查词」里再删掉")
        }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 16.dp)) } }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp)) }
        if (!busy && words.isEmpty() && error == null) item { DictionaryEmptyLine("没有删掉的候选") }
        else if (!busy && filtered.isEmpty() && error == null) item { DictionaryEmptyLine("没有找到") }
        itemsIndexed(filtered, key = { _, (word, t9) -> (if (t9) "t9:" else "all:") + word }) { row, (word, t9) ->
            SettingsGroupRow(row, filtered.size) { SettingsListRow(word, if (t9) "九键" else "全部键盘") {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val restored = withContext(Dispatchers.IO) { WordLookup.restore(context, word) }
                            if (restored) { words = words.filterNot { it.first == word }; error = null }
                            else error = "恢复失败，请重试"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "恢复失败，请重试"
                        } finally { busy = false }
                    }
                }) { Text("放回") }
            } }
        }
    }
}
