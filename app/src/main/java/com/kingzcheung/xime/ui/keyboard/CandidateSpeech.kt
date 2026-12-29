package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 读屏念单字候选（#1217）：同音字只念字听不出是哪个，念成「张，紧张的张」「章，文章的章」。
 * 组词来自随包的 assets/pinyin/char_words.tsv（tools/candidate_speech/build_char_words.py 生成），不联网；
 * 只在读屏的触摸浏览开着时才读这张表，画面上的字不变。
 */
internal class CandidateSpeech(private val rows: Map<Int, List<Pair<String, String>>>) {
    /** [typed]：正在打的拼音（前面可以有已经选定的字），多音字按它的第一个音节挑词（重：zhong → 重点，chong → 重庆）；对不上时用最常用的。 */
    fun describe(text: String, typed: String): String? {
        // 接着实体键盘时候选前面有序号：「1 张」念「1，张，紧张的张」。
        if (text.length > 2 && text[0] in '0'..'9' && text[1] == ' ') return describe(text.substring(2), typed)?.let { "${text[0]}，$it" }
        if (text.isEmpty() || Character.charCount(text.codePointAt(0)) != text.length) return null
        val words = rows[text.codePointAt(0)] ?: return null
        val first = typed.lowercase().replace('ü', 'v').dropWhile { it !in 'a'..'z' }.takeWhile { it in 'a'..'z' }
        val word = if (first.isEmpty()) null else words.filter { first.startsWith(it.first) }.maxByOrNull { it.first.length }
            ?: words.firstOrNull { it.first.startsWith(first) }
        return (word ?: words.firstOrNull())?.let { "$text，${it.second}的$text" }
    }

    companion object {
        private const val ASSET = "pinyin/char_words.tsv"

        fun parse(lines: Sequence<String>): CandidateSpeech {
            val rows = HashMap<Int, MutableList<Pair<String, String>>>()
            lines.forEach { line ->
                val fields = line.split('\t')
                if (fields.size == 3 && fields.none { it.isEmpty() }) rows.getOrPut(fields[0].codePointAt(0)) { ArrayList(1) }.add(fields[1] to fields[2])
            }
            return CandidateSpeech(rows)
        }

        fun load(context: Context): CandidateSpeech =
            context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).useLines(::parse)
    }
}

/** 候选怎么念；null：没开读屏，候选照画面上的字念。 */
internal val LocalCandidateSpeech = compositionLocalOf<((String) -> String?)?> { null }

/** 读屏的触摸浏览开着没有；开关时立即更新。 */
@Composable
internal fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager } ?: return false
    var enabled by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager.addTouchExplorationStateChangeListener(listener)
        enabled = manager.isTouchExplorationEnabled
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

/** [typed] 在念到候选时才读，打字时不会多重组。 */
@Composable
internal fun rememberCandidateSpeech(typed: () -> String): ((String) -> String?)? {
    if (!LocalScreenReader.current) return null
    val context = LocalContext.current.applicationContext
    var speech by remember { mutableStateOf<CandidateSpeech?>(null) }
    LaunchedEffect(Unit) {
        speech = withContext(Dispatchers.IO) {
            runCatching { CandidateSpeech.load(context) }.onFailure { FileLogger.w("CandidateSpeech", "组词表加载失败：${it.message}") }.getOrNull()
        }
    }
    val loaded = speech ?: return null
    val currentTyped by rememberUpdatedState(typed)
    return remember(loaded) { { text -> loaded.describe(text, currentTyped()) } }
}

/** 整个键盘外面包一层：读屏开着没有、单字候选怎么念。 */
@Composable
internal fun ProvideScreenReader(typed: () -> String, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalScreenReader provides rememberTouchExploration()) {
        CompositionLocalProvider(LocalCandidateSpeech provides rememberCandidateSpeech(typed), content = content)
    }
}
