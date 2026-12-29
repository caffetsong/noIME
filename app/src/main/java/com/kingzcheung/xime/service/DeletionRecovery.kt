package com.kingzcheung.xime.service

import android.content.Context
import com.kingzcheung.xime.util.FileLogger
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** 一次点按退格只建议其它同音字。连删期间即使上一排已收起，也不能隔一个字又弹出来。 */
internal class DeletionRecovery {
    private var session = -1L
    private var lastDelete = 0L

    fun shouldOffer(owner: Long, now: Long, holding: Boolean, showing: Boolean): Boolean {
        val consecutive = session == owner && now - lastDelete in 0..REPEAT_GAP_MS
        session = owner
        lastDelete = now
        return !holding && !showing && !consecutive
    }

    companion object {
        const val REPEAT_GAP_MS = 800L
        const val VISIBLE_MS = 2500L
        const val HOMOPHONE_LIMIT = 12
        const val CONTEXT_WINDOW = 25

        fun eligible(deleted: String, remaining: String): Boolean =
            remaining.isNotBlank() && deleted.codePointCount(0, deleted.length) == 1 &&
                Character.UnicodeScript.of(deleted.codePointAt(0)) == Character.UnicodeScript.HAN

        /**
         * 同一输入框因退格删字重设文字而触发 onStartInput(restarting=true)（如 QQ 部分输入框每改一次字就重启连接）时，
         * 只要重启后仍是非秘密框、折叠选区且光标前文字仍等于刚删完的 [committedBeforeDelete]，就保留刚弹出的同音字。
         */
        fun keepAcrossSameFieldRestart(
            sameField: Boolean,
            secretOrTerminal: Boolean,
            selStart: Int,
            selEnd: Int,
            previousRecovery: List<String>,
            committedBeforeDelete: String,
            liveTextBeforeCursor: String?,
            maxContextLength: Int = CONTEXT_WINDOW,
        ): Boolean = sameField && !secretOrTerminal && selStart == selEnd &&
            previousRecovery.isNotEmpty() && committedBeforeDelete.isNotBlank() &&
            !liveTextBeforeCursor.isNullOrEmpty() &&
            liveTextBeforeCursor.takeLast(maxContextLength) == committedBeforeDelete.takeLast(maxContextLength)
    }
}

/**
 * 同音字表：字 → 带调读音（assets/handwriting/hanzi_pinyin.tsv），按字频排（assets/handwriting/hanzi_frequency.tsv）。
 * 同音按不带调的音节算（zai：在/再/载/宰），只给最常用的 [COMMON_CHARS] 个字（生僻字、繁体字不出来）。
 * 排序看字频，同调的算三倍常用（是 → 事、市排在时前面）；只有不常用的读音对得上（妞 hào）的往后放。
 */
internal class HomophoneIndex(
    private val readings: Map<Int, List<String>>,
    private val bySyllable: Map<String, IntArray>,
    private val rank: Map<Int, Int>,
) {
    fun homophones(text: String, limit: Int = DeletionRecovery.HOMOPHONE_LIMIT): List<String> {
        if (text.isEmpty() || text.codePointCount(0, text.length) != 1) return emptyList()
        val codePoint = text.codePointAt(0)
        val own = readings[codePoint] ?: return emptyList()
        val toned = own.toSet()
        val syllables = own.map(::toneless).toSet()
        val pool = LinkedHashSet<Int>()
        syllables.forEach { syllable -> bySyllable[syllable]?.forEach(pool::add) }
        pool.remove(codePoint)
        return pool.sortedBy { candidate ->
            val theirs = readings[candidate].orEmpty()
            val sameTone = theirs.any(toned::contains)
            val usualReading = theirs.firstOrNull()?.let { toneless(it) in syllables } == true
            (rank[candidate] ?: COMMON_CHARS).toLong() * (if (sameTone) 1 else 3) * (if (usualReading) 1 else 10)
        }.take(limit).map { String(Character.toChars(it)) }
    }

    companion object {
        /** 字频表前这么多个字算常用字（约等于通用规范汉字表一级字的数目）。 */
        const val COMMON_CHARS = 3500

        fun parse(pinyinLines: Sequence<String>, frequencyLines: Sequence<String>): HomophoneIndex {
            val rank = HashMap<Int, Int>(16384)
            frequencyLines.forEachIndexed { index, line ->
                val tab = line.indexOf('\t')
                if (tab <= 0 || Character.charCount(line.codePointAt(0)) != tab) return@forEachIndexed
                rank.putIfAbsent(line.codePointAt(0), index)
            }
            val readings = HashMap<Int, List<String>>(32768)
            val bySyllable = HashMap<String, MutableList<Int>>()
            for (line in pinyinLines) {
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab == line.length - 1 || Character.charCount(line.codePointAt(0)) != tab) continue
                val codePoint = line.codePointAt(0)
                val own = line.substring(tab + 1).split('/').map(String::trim).filter(String::isNotEmpty)
                if (own.isEmpty()) continue
                readings[codePoint] = own
                if ((rank[codePoint] ?: COMMON_CHARS) < COMMON_CHARS)
                    own.map(::toneless).distinct().forEach { bySyllable.getOrPut(it) { mutableListOf() } += codePoint }
            }
            return HomophoneIndex(readings, bySyllable.mapValues { (_, chars) ->
                chars.sortedBy { rank[it] ?: Int.MAX_VALUE }.toIntArray()
            }, rank)
        }

        /** 去掉声调，保留 ü 的两点（lǜ → lü，不和 lù 混）。 */
        internal fun toneless(reading: String): String =
            Normalizer.normalize(Normalizer.normalize(reading, Normalizer.Form.NFD)
                .filterNot { it in '̀'..'̄' || it == '̌' }, Normalizer.Form.NFC).lowercase()
    }
}

/** 仅在开启后异步预热。未就绪时保持工具栏，不回显错字，也不在加载完成后补发过期候选。 */
internal object DeletionHomophones {
    @Volatile private var index: HomophoneIndex? = null
    private val loading = AtomicBoolean(false)

    fun homophones(context: Context, text: String): List<String> {
        index?.let { return it.homophones(text) }
        warmUp(context)
        return emptyList()
    }

    fun warmUp(context: Context) {
        if (index != null) return
        if (loading.compareAndSet(false, true)) {
            val assets = context.applicationContext.assets
            thread(name = "deletion-homophones", isDaemon = true) {
                try {
                    index = assets.open("handwriting/hanzi_pinyin.tsv").bufferedReader(Charsets.UTF_8).useLines { pinyin ->
                        assets.open("handwriting/hanzi_frequency.tsv").bufferedReader(Charsets.UTF_8).useLines { frequency ->
                            HomophoneIndex.parse(pinyin, frequency)
                        }
                    }
                } catch (error: Exception) {
                    FileLogger.w("DeletionHomophones", "同音字表加载失败：${error.message}")
                    loading.set(false)
                }
            }
        }
    }
}
