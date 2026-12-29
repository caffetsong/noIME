package com.kingzcheung.xime.gloss

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import com.kingzcheung.xime.handwriting.JapaneseKanjiReadings
import com.kingzcheung.xime.util.FileLogger
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * 离线精简日语词典（65,000 常用日语词条 -> 平假名读音，源自 JMdict, CC BY-SA 4.0）
 * 与 KANJIDIC2 汉字读音/音训读/画数/释义结合，支持：
 * 1. 日语打字候选旁显示离线读音（[annotate]）；
 * 2. 「词库 › 查词」中提供 MOJi 风格离线日语词卡（精确读音、假名反查、开头/结尾关联词、逐汉字音训读与画数）。
 */
object JapaneseDictionary {
    private const val TAG = "JapaneseDictionary"
    const val ASSET = "gloss/japanese_core_dict.tsv.gz"

    data class WordEntry(val surface: String, val reading: String)

    data class LookupResult(
        val query: String,
        val exactReading: String?,
        val readingMatches: List<WordEntry>,
        val prefixMatches: List<WordEntry>,
        val suffixMatches: List<WordEntry>,
        val kanjiEntries: List<JapaneseKanjiReadings.Entry>,
    ) {
        val hasContent: Boolean
            get() = exactReading != null || readingMatches.isNotEmpty() ||
                prefixMatches.isNotEmpty() || suffixMatches.isNotEmpty() || kanjiEntries.isNotEmpty()
    }

    internal class Table(val surfaces: Array<String>, val readings: Array<String>) {
        fun lookup(surface: String): String? {
            val idx = surfaces.binarySearch(surface)
            return if (idx >= 0) readings[idx] else null
        }

        fun primaryReading(surface: String): String? = lookup(surface)?.substringBefore('/')

        fun search(query: String, limit: Int = 20): Triple<List<WordEntry>, List<WordEntry>, List<WordEntry>> {
            val readingHits = mutableListOf<WordEntry>()
            val prefixHits = mutableListOf<WordEntry>()
            val suffixHits = mutableListOf<WordEntry>()
            val hiraQuery = katakanaToHiragana(query)
            val isPureKana = hiraQuery.isNotEmpty() && hiraQuery.all { it in '\u3040'..'\u309F' || it == 'ー' }

            if (isPureKana) {
                for (i in surfaces.indices) {
                    val r = readings[i]
                    val exact = r == hiraQuery || r.split('/').any { it == hiraQuery }
                    if (exact) {
                        readingHits += WordEntry(surfaces[i], r)
                        if (readingHits.size >= limit) break
                    }
                }
                if (readingHits.size < limit) {
                    for (i in surfaces.indices) {
                        val r = readings[i]
                        if (r.startsWith(hiraQuery) && r != hiraQuery && readingHits.none { it.surface == surfaces[i] }) {
                            readingHits += WordEntry(surfaces[i], r)
                            if (readingHits.size >= limit) break
                        }
                    }
                }
            } else {
                // Binary search start of prefix range (surfaces are sorted in UTF-16/String order)
                var lo = surfaces.binarySearch(query).let { if (it >= 0) it else -(it + 1) }
                while (lo < surfaces.size && surfaces[lo].startsWith(query) && prefixHits.size < limit) {
                    if (surfaces[lo] != query) {
                        prefixHits += WordEntry(surfaces[lo], readings[lo])
                    }
                    lo++
                }
                for (i in surfaces.indices) {
                    val s = surfaces[i]
                    if (s.length > query.length && s.endsWith(query)) {
                        suffixHits += WordEntry(s, readings[i])
                        if (suffixHits.size >= limit) break
                    }
                }
            }
            return Triple(readingHits, prefixHits, suffixHits)
        }
    }

    @Volatile private var table: Table? = null
    private val loading = AtomicBoolean(false)
    private val revisionState = mutableIntStateOf(0)

    val revision: Int get() = revisionState.intValue

    fun load(context: Context) {
        if (table != null || !loading.compareAndSet(false, true)) return
        val app = context.applicationContext
        thread(name = "japanese-core-dict", isDaemon = true) {
            try {
                table = readTable(app)
                revisionState.intValue++
            } catch (error: Exception) {
                FileLogger.w(TAG, "日语词典加载失败：${error.message}")
                loading.set(false)
            }
        }
    }

    internal fun readTable(context: Context): Table =
        table ?: context.applicationContext.assets.open(ASSET).use { stream ->
            parseGzip(stream)
        }.also { table = it; revisionState.intValue++ }

    internal fun parseGzip(stream: InputStream): Table =
        GZIPInputStream(stream).bufferedReader(Charsets.UTF_8).useLines(::parse)

    internal fun parse(lines: Sequence<String>): Table {
        val rows = mutableListOf<Pair<String, String>>()
        for (line in lines) {
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab == line.length - 1) continue
            rows += line.substring(0, tab) to line.substring(tab + 1)
        }
        rows.sortBy { it.first }
        return Table(Array(rows.size) { rows[it].first }, Array(rows.size) { rows[it].second })
    }

    /** 日语候选栏注音：含汉字的候选显示主读音（避免给纯假名重复注音）；未加载时保留原注释。 */
    fun annotate(candidates: List<String>, existingComments: List<String>): List<String> {
        val loaded = table ?: return existingComments
        return candidates.mapIndexed { i, text ->
            val old = existingComments.getOrNull(i).orEmpty()
            if (old.isNotEmpty() || !containsKanji(text)) old
            else loaded.primaryReading(text)
                ?: JapaneseKanjiReadings.comments(listOf(text)).firstOrNull().orEmpty()
        }
    }

    /** 离线日语查词（词条精确读音 + 假名反查 + 开头/结尾联想词 + 汉字拆解）。 */
    fun search(context: Context, query: String, limit: Int = 18): LookupResult {
        val q = query.trim()
        if (q.isEmpty()) return LookupResult(q, null, emptyList(), emptyList(), emptyList(), emptyList())
        val loaded = table ?: runCatching { readTable(context) }.getOrNull()
        val exact = loaded?.lookup(q)
        val (readingHits, prefixHits, suffixHits) = loaded?.search(q, limit)
            ?: Triple(emptyList(), emptyList(), emptyList())
        val kanjiEntries = JapaneseKanjiReadings.entriesIn(context, q)
        return LookupResult(
            query = q,
            exactReading = exact,
            readingMatches = readingHits,
            prefixMatches = prefixHits,
            suffixMatches = suffixHits,
            kanjiEntries = kanjiEntries,
        )
    }

    internal fun containsKanji(text: String): Boolean =
        text.any { it in '\u4E00'..'\u9FFF' || it == '々' }

    internal fun containsKana(text: String): Boolean =
        text.any { it in '\u3040'..'\u30FF' }

    internal fun katakanaToHiragana(text: String): String = buildString(text.length) {
        for (ch in text) {
            append(if (ch in '\u30A1'..'\u30F6') (ch.code - 0x60).toChar() else ch)
        }
    }
}
