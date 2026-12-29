package com.kingzcheung.xime.speech

import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import org.json.JSONObject

/**
 * 二次校正 = 两个识别结果逐处做证据融合（speech-arch-1214）。不整句替换，也没有「补字 / 多字 / 英文信第二遍」
 * 「用户词不改回」这类写死的规则：两个结果按字对齐，每一处分歧算一组证据，交给学出来的判定模型
 * （assets/speech/fusion-model.json，两端共用）决定这一处用前一个结果还是后一个。
 *
 * 证据：分歧类型和长短、有没有英文字母/数字/语气词、声音证据（这一处换回前一个结果后整段在 SenseVoice CTC 上的
 * 对数概率变化 dA 及每字平均）、语速、位置、整段分歧数、两个结果各来自哪个模型。
 * 2026-12-14 公开 600 段 × 12 对模型交叉验证：X-ASR 整句>千问 7.39%（直接用千问 7.97%），流式 X-ASR>SenseVoice
 * 8.14%（整句替换 8.96%，旧规则 8.71%）。依据和数据：/mnt/project-files/speech-arch-1214/架构.md。
 *
 * 对齐单位、拼接和特征与训练脚本（bench/fusion.py、voice-fusion-1213/lab/gate.py、decode.put_first）逐项相同，
 * 金标准样例 fusion-golden.json 两端都要过。
 */
internal object EvidenceFusion {
    class Decision(val text: String, val regions: Int, val keptFirst: Int)

    /** 对齐单位：每个 NFKC 小写后是字母或数字的字符（不把英文词合成一个单位，与训练一致）。 */
    class Units(val keys: List<String>, val start: IntArray, val end: IntArray)

    fun units(text: String): Units {
        val keys = ArrayList<String>(); val st = ArrayList<Int>(); val en = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i); val w = Character.charCount(cp)
            val k = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKC).lowercase()
            if (k.isNotEmpty() && letterOrNumber(k.codePointAt(0))) { keys.add(k); st.add(i); en.add(i + w) }
            i += w
        }
        return Units(keys, st.toIntArray(), en.toIntArray())
    }

    /** Unicode 大类 L 或 N（Python unicodedata.category 首字母），比 isLetterOrDigit 多带 Nl、No。 */
    private fun letterOrNumber(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
        Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> false
    }

    private const val TRAILING_MARKS = "，。？！、；：,.?!;: "
    private fun rstripMarks(s: String): Int { var e = s.length; while (e > 0 && s[e - 1] in TRAILING_MARKS) e--; return e }
    private fun asciiAlpha(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

    /** [second] 里只把 [r] 这一处换回 [first] 的写法；两边紧挨英文字母时补空格（算声音分和最终文字都用它）。 */
    fun putFirst(first: String, second: String, f: Units, s: Units, r: Region): String = splice(first, second, f, s, listOf(r))

    fun splice(first: String, second: String, f: Units, s: Units, keep: List<Region>): String {
        val out = StringBuilder(); var pos = 0
        for (r in keep.sortedBy { it.s0 }) {
            val a0: Int; val a1: Int
            if (r.s1 > r.s0) { a0 = s.start[r.s0]; a1 = s.end[r.s1 - 1] }
            else { a0 = if (r.s0 < s.keys.size) s.start[r.s0] else rstripMarks(second); a1 = a0 }
            var piece = if (r.f1 > r.f0) first.substring(f.start[r.f0], f.end[r.f1 - 1]) else ""
            out.append(second, pos, a0)
            if (piece.isNotEmpty() && out.isNotEmpty() && asciiAlpha(out.last()) && asciiAlpha(piece.first())) piece = " $piece"
            if (piece.isNotEmpty() && a1 < second.length && asciiAlpha(second[a1]) && asciiAlpha(piece.last())) piece += " "
            out.append(piece); pos = a1
        }
        out.append(second, pos, second.length)
        return out.toString()
    }

    private const val FILLERS = "嗯啊呃哦呀吧呢嘛哈唉诶额"
    private fun cpLen(s: String) = s.codePointCount(0, s.length)

    /** 一处分歧的特征，顺序同 [FusionModel.features]（训练脚本 fusion.py 的 feats）。 */
    fun features(model: FusionModel, first: String, second: String, f: Units, s: Units, r: Region, dA: Double?,
        durSec: Double, regions: Int, firstModel: String, secondModel: String): DoubleArray {
        val fn = r.f1 - r.f0; val sn = r.s1 - r.s0
        val fs = f.keys.subList(r.f0, r.f1).joinToString(""); val ss = s.keys.subList(r.s0, r.s1).joinToString("")
        val a = dA ?: 0.0
        fun b(x: Boolean) = if (x) 1.0 else 0.0
        val both = fs + ss
        val v = arrayListOf(
            b(fn == 0), b(sn == 0), b(fn > 0 && sn > 0), fn.toDouble(), sn.toDouble(),
            b(fs.any { it in 'a'..'z' }), b(ss.any { it in 'a'..'z' }), b(both.any { it in '0'..'9' }),
            b(both.isNotEmpty() && both.all { it in FILLERS }),
            a, a / max(max(fn, sn), 1), b(dA == null), durSec, cpLen(first) / max(durSec, .1),
            r.s0.toDouble() / max(1, cpLen(second)), regions.toDouble())
        model.models.forEach { v.add(b(it == firstModel)) }
        model.models.forEach { v.add(b(it == secondModel)) }
        return v.toDoubleArray()
    }

    /**
     * [first]、[second]：两个结果的原文（模型输出，未清理）；[firstModel]、[secondModel]：模型名（policy 里的 id）；
     * [durSec]：这段录音秒数；[logLikelihood]：文字在这段录音上的 SenseVoice CTC 对数概率，算不了返回 null。
     */
    fun fuse(model: FusionModel, first: String, second: String, firstModel: String, secondModel: String, durSec: Double,
        logLikelihood: (String) -> Double?): Decision {
        if (first.isBlank() || second.isBlank()) return Decision(second, 0, 0)
        val f = units(first); val s = units(second)
        val regions = diffRegions(f.keys, s.keys)
        if (regions.isEmpty()) return Decision(second, 0, 0)
        val base = logLikelihood(second)?.takeIf { it.isFinite() }
        val keep = ArrayList<Region>()
        for (r in regions) {
            val dA = if (base == null) null else logLikelihood(putFirst(first, second, f, s, r))
                ?.takeIf { it.isFinite() }?.let { Math.round((it - base) * 1000.0) / 1000.0 }
            val x = features(model, first, second, f, s, r, dA, durSec, regions.size, firstModel, secondModel)
            if (model.probability(x) > model.threshold) keep.add(r)
        }
        return Decision(if (keep.isEmpty()) second else splice(first, second, f, s, keep), regions.size, keep.size)
    }
}

/** 判定模型：梯度提升树（sklearn HistGradientBoosting 导出），输出「这一处换回前一个结果更对」的概率。 */
internal class FusionModel(val features: List<String>, val models: List<String>, val threshold: Double,
    private val baseline: Double, private val trees: List<Tree>) {
    class Tree(val feature: IntArray, val threshold: DoubleArray, val left: IntArray, val right: IntArray,
        val value: DoubleArray, val leaf: BooleanArray)

    fun probability(x: DoubleArray): Double {
        require(x.size == features.size) { "融合特征数不对：${x.size} ≠ ${features.size}" }
        var sum = baseline
        for (t in trees) {
            var i = 0
            while (!t.leaf[i]) i = if (x[t.feature[i]] <= t.threshold[i]) t.left[i] else t.right[i]
            sum += t.value[i]
        }
        return 1.0 / (1.0 + exp(-sum))
    }

    companion object {
        const val ASSET = "speech/fusion-model.json"

        fun parse(json: String): FusionModel {
            val o = JSONObject(json)
            fun strings(key: String) = o.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
            val ts = o.getJSONArray("trees")
            val trees = List(ts.length()) { k ->
                val t = ts.getJSONObject(k)
                fun ints(key: String) = t.getJSONArray(key).let { a -> IntArray(a.length()) { a.getInt(it) } }
                fun doubles(key: String) = t.getJSONArray(key).let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
                Tree(ints("f"), doubles("t"), ints("l"), ints("r"), doubles("v"), ints("leaf").let { l -> BooleanArray(l.size) { l[it] != 0 } })
            }
            return FusionModel(strings("features"), strings("models"), o.getDouble("threshold"), o.getDouble("baseline"), trees)
        }

        @Volatile private var cached: FusionModel? = null
        fun load(context: android.content.Context): FusionModel = cached ?: synchronized(this) {
            cached ?: parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }).also { cached = it }
        }
    }
}

/**
 * CTC 前向算法：一串 token 在这些帧上的总对数概率（所有对齐路径求和）。帧只存前 K 个 token，
 * 不在其中的 token 取第 K 个的值（不会低于真实值）。
 */
internal class CtcScorer(private val frames: List<CtcHotwordSearch.Frame>, private val blank: Int) {
    private fun logp(t: Int, token: Int): Double {
        val f = frames[t]
        if (token == blank) return f.blank.toDouble()
        val ids = f.ids
        for (k in ids.indices) if (ids[k] == token) return f.logp[k].toDouble()
        return f.logp[f.logp.size - 1].toDouble()
    }

    fun logLikelihood(tokens: IntArray): Double {
        val t = frames.size
        if (tokens.isEmpty()) { var s = 0.0; for (i in 0 until t) s += frames[i].blank; return s }
        if (t < tokens.size) return Double.NEGATIVE_INFINITY
        val l = 2 * tokens.size + 1
        val ext = IntArray(l) { if (it % 2 == 0) blank else tokens[it / 2] }
        val skip = BooleanArray(l) { it >= 2 && ext[it] != blank && ext[it] != ext[it - 2] }
        var a = DoubleArray(l) { Double.NEGATIVE_INFINITY }
        var b = DoubleArray(l)
        a[0] = logp(0, ext[0]); a[1] = logp(0, ext[1])
        for (i in 1 until t) {
            for (s in 0 until l) {
                var v = a[s]
                if (s >= 1) v = lse(v, a[s - 1])
                if (skip[s]) v = lse(v, a[s - 2])
                b[s] = if (v == Double.NEGATIVE_INFINITY) v else v + logp(i, ext[s])
            }
            val tmp = a; a = b; b = tmp
        }
        return lse(a[l - 1], a[l - 2])
    }

    private fun lse(x: Double, y: Double): Double {
        if (x == Double.NEGATIVE_INFINITY) return y
        if (y == Double.NEGATIVE_INFINITY) return x
        val m = max(x, y)
        return m + ln(exp(x - m) + exp(y - m))
    }
}
