package com.kingzcheung.xime.handwriting

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import com.kingzcheung.xime.util.FileLogger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 日语汉字读音与字卡信息（KANJIDIC2，CC BY-SA 4.0）：
 * - 日语手写候选栏：在手写认出的日语汉字旁直接显示假名读音（类似 MOJi 查字）；
 * - 离线日语查词：给出每个汉字的音读、训读、画数、JLPT 与简明释义。
 *
 * 数据文件：`assets/handwriting/japanese_kanji_readings.tsv`（按码位升序排列，二分查找）。
 */
object JapaneseKanjiReadings {
    private const val TAG = "JapaneseKanjiReadings"
    const val ASSET = "handwriting/japanese_kanji_readings.tsv"

    data class Entry(
        val kanji: String,
        val shortReading: String,
        val onReadings: String,
        val kunReadings: String,
        val strokes: Int,
        val jlpt: String,
        val meaning: String,
    )

    internal class Table(val codePoints: IntArray, val entries: Array<Entry>) {
        fun lookup(codePoint: Int): Entry? =
            codePoints.binarySearch(codePoint).takeIf { it >= 0 }?.let { entries[it] }
    }

    @Volatile private var table: Table? = null
    private val loading = AtomicBoolean(false)
    private val revisionState = mutableIntStateOf(0)

    /** 读音表加载完后递增，供 Compose 候选栏即时刷新注释。 */
    val revision: Int get() = revisionState.intValue

    fun load(context: Context) {
        if (table != null || !loading.compareAndSet(false, true)) return
        val app = context.applicationContext
        thread(name = "japanese-kanji-readings", isDaemon = true) {
            try {
                table = readTable(app)
                revisionState.intValue++
            } catch (error: Exception) {
                FileLogger.w(TAG, "日语汉字读音表加载失败：${error.message}")
                loading.set(false)
            }
        }
    }

    internal fun readTable(context: Context): Table =
        table ?: context.applicationContext.assets.open(ASSET).bufferedReader(Charsets.UTF_8).useLines(::parse)
            .also { table = it; revisionState.intValue++ }

    internal fun parse(lines: Sequence<String>): Table {
        val rows = mutableListOf<Pair<Int, Entry>>()
        for (line in lines) {
            if (line.isEmpty() || line[0] == '#') continue
            val parts = line.split('\t')
            val kanji = parts.getOrNull(0).orEmpty()
            if (kanji.isEmpty() || kanji.codePointCount(0, kanji.length) != 1) continue
            val cp = kanji.codePointAt(0)
            val entry = Entry(
                kanji = kanji,
                shortReading = parts.getOrNull(1).orEmpty(),
                onReadings = parts.getOrNull(2).orEmpty(),
                kunReadings = parts.getOrNull(3).orEmpty(),
                strokes = parts.getOrNull(4)?.toIntOrNull() ?: 0,
                jlpt = parts.getOrNull(5).orEmpty(),
                meaning = parts.getOrNull(6).orEmpty(),
            )
            rows += cp to entry
        }
        rows.sortBy { it.first }
        return Table(IntArray(rows.size) { rows[it].first }, Array(rows.size) { rows[it].second })
    }

    /** 手写候选注释：单个日语汉字给简明读音，假名或未命中留空。 */
    fun comments(candidates: List<String>): List<String> {
        val loaded = table ?: return emptyList()
        return candidates.map { shortComment(loaded, it) }
    }

    internal fun shortComment(table: Table, text: String): String {
        if (text.isEmpty() || text.codePointCount(0, text.length) != 1) return ""
        return table.lookup(text.codePointAt(0))?.shortReading.orEmpty()
    }

    fun lookupChar(context: Context, ch: String): Entry? {
        if (ch.isEmpty() || ch.codePointCount(0, ch.length) != 1) return null
        val loaded = table ?: runCatching { readTable(context) }.getOrNull() ?: return null
        return loaded.lookup(ch.codePointAt(0))
    }

    /** 提取一个词里出现的所有日语汉字条目（去重并保持原出现顺序）。 */
    fun entriesIn(context: Context, word: String): List<Entry> {
        if (word.isEmpty()) return emptyList()
        val loaded = table ?: runCatching { readTable(context) }.getOrNull() ?: return emptyList()
        val seen = HashSet<Int>()
        val out = mutableListOf<Entry>()
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            if (seen.add(cp)) {
                loaded.lookup(cp)?.let { out += it }
            }
            i += Character.charCount(cp)
        }
        return out
    }
}
