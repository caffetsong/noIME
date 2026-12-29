package com.kingzcheung.xime.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/**
 * 直接拿 SenseVoice 每帧前 [TOP_K] 个 token 对数概率，供解码期用户词加分（[CtcHotwordSearch]）与两遍声音证据融合（[EvidenceFusion]）：
 * - 高通骁龙 NPU（[SenseVoiceQnn]）就绪时：直接跑 Hexagon HTP（默认频率耗电约为 CPU 的 1/8.5），不加载 ONNX CPU 会话，内存不翻倍；
 *   超过单窗定长（如 10 秒档 166 帧）时自动在低能量静音帧处切段拼接，最长 30 秒整句不丢尾；若运行期异常则惰性无缝回退 CPU；
 * - 其他设备或未装 QNN 运行库时：走 ONNX Runtime `model.int8.onnx`（关闭线程池空转 `allow_spinning=0`）。
 *
 * 特征同 sherpa-onnx：kaldi fbank（80 维、25/10 ms、hamming、预加重 0.97、去直流、不抖动、snip_edges、样本 ×32768）
 * → LFR 7/6（前面补 3 帧）→ CMVN（QNN 模型已将 CMVN 固化在图内，CPU 模型从 ONNX 元数据读取）。
 */
internal class SenseVoiceCtc(
    private val modelDir: File,
    private val threads: Int = 2,
    context: Context? = null,
    private val language: String = "zh",
) : Closeable {
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var negMean: FloatArray = FloatArray(0)
    private var invStd: FloatArray = FloatArray(0)
    private var languageId: Int = defaultLanguageId(language)
    private var withItn: Int = DEFAULT_WITH_ITN
    private var qnn: SenseVoiceQnn.Session? = context?.let { SenseVoiceQnn.tryOpen(it, modelDir) }
    val usingNpu: Boolean get() = qnn != null
    val tokens: List<String>
    private val tokenIds = HashMap<String, Int>()

    init {
        val tokensFile = resolveTokensFile(modelDir)
        tokens = tokensFile.readLines(Charsets.UTF_8).map { line ->
            val sp = line.lastIndexOf(' ')
            if (sp > 0 && line.substring(sp + 1).all(Char::isDigit)) line.substring(0, sp) else line
        }
        tokens.forEachIndexed { i, t -> tokenIds.putIfAbsent(t, i) }
        if (qnn == null) {
            ensureCpuSessionLoaded()
        }
    }

    @Synchronized
    private fun ensureCpuSessionLoaded(): OrtSession {
        session?.let { return it }
        val ortEnv = OrtEnvironment.getEnvironment()
        val created = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            ortEnv.createSession(File(modelDir, "model.int8.onnx").absolutePath, options)
        }
        val meta = created.metadata.customMetadata
        fun floats(key: String) = meta.getValue(key).split(',').filter { it.isNotBlank() }.map { it.trim().toFloat() }.toFloatArray()
        negMean = floats("neg_mean")
        invStd = floats("inv_stddev")
        languageId = meta["lang_${language.lowercase()}"]?.toIntOrNull()
            ?: meta[ if (language.lowercase() == "auto") "lang_auto" else "lang_zh" ]?.toIntOrNull()
            ?: defaultLanguageId(language)
        withItn = meta["with_itn"]?.toIntOrNull() ?: DEFAULT_WITH_ITN
        env = ortEnv
        session = created
        return created
    }

    /** [lang]、[event]：第 1、3 个标记帧的 token（如 `<|zh|>`、`<|Speech|>`），同 sherpa-onnx 的 lang / event。 */
    class Result(val frames: List<CtcHotwordSearch.Frame>, val lang: String, val event: String = "")

    /** 带 ITN（同 sherpa-onnx useInverseTextNormalization = true）。 */
    fun run(samples: FloatArray): Result {
        val fb = fbank(samples)
        if (fb.isEmpty()) return Result(emptyList(), "", "")
        qnn?.let { activeQnn ->
            runOnQnn(activeQnn, fb)?.let { return it }
            synchronized(this) {
                runCatching { qnn?.close() }
                qnn = null
            }
            if (!File(modelDir, "model.int8.onnx").isFile) return Result(emptyList(), "", "")
        }
        return runOnCpu(fb)
    }

    private fun runOnQnn(activeQnn: SenseVoiceQnn.Session, fb: Array<DoubleArray>): Result? {
        val maxFbankPerSlice = max(6, (activeQnn.expectedFrames - 2) * 6)
        val slices = splitFbankRanges(fb, maxFbankPerSlice)
        val merged = ArrayList<CtcHotwordSearch.Frame>((fb.size + 5) / 6)
        var firstLang = ""
        var firstEvent = ""
        for (range in slices) {
            val count = range.last - range.first + 1
            val raw = FloatArray(count * MELS)
            for (i in 0 until count) {
                val src = fb[range.first + i]
                val base = i * MELS
                for (d in 0 until MELS) raw[base + d] = src[d].toFloat()
            }
            val out = activeQnn.runFbankSlice(raw, count, languageId, withItn) ?: return null
            if (firstLang.isEmpty() && out.langId in tokens.indices) firstLang = tokens[out.langId]
            if (firstEvent.isEmpty() && out.eventId in tokens.indices) firstEvent = tokens[out.eventId]
            merged.addAll(out.frames)
        }
        return Result(merged, firstLang, firstEvent)
    }

    private fun runOnCpu(fb: Array<DoubleArray>): Result {
        val activeSession = ensureCpuSessionLoaded()
        val ortEnv = checkNotNull(env)
        val feats = lfr(fb)
        val n = feats.size / LFR_DIM
        if (n == 0) return Result(emptyList(), "", "")
        val x = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(feats), longArrayOf(1, n.toLong(), LFR_DIM.toLong()))
        val len = OnnxTensor.createTensor(ortEnv, IntBuffer.wrap(intArrayOf(n)), longArrayOf(1))
        val lang = OnnxTensor.createTensor(ortEnv, IntBuffer.wrap(intArrayOf(languageId)), longArrayOf(1))
        val norm = OnnxTensor.createTensor(ortEnv, IntBuffer.wrap(intArrayOf(withItn)), longArrayOf(1))
        try {
            activeSession.run(mapOf("x" to x, "x_length" to len, "language" to lang, "text_norm" to norm)).use { out ->
                val logits = (out[0] as OnnxTensor)
                val shape = logits.info.shape
                val frames = shape[1].toInt(); val vocab = shape[2].toInt()
                val buf = logits.floatBuffer
                val row = FloatArray(vocab)
                var tag = ""; var event = ""
                val result = ArrayList<CtcHotwordSearch.Frame>(max(0, frames - 4))
                for (t in 0 until frames) {
                    buf.position(t * vocab); buf.get(row)
                    if (t == 0) tag = tokens[argmax(row)]
                    if (t == 2) event = tokens[argmax(row)]
                    if (t < 4) continue
                    result.add(topK(row))
                }
                return Result(result, tag, event)
            }
        } finally { x.close(); len.close(); lang.close(); norm.close() }
    }

    private fun argmax(row: FloatArray): Int { var b = 0; for (i in 1 until row.size) if (row[i] > row[b]) b = i; return b }

    private fun topK(row: FloatArray): CtcHotwordSearch.Frame {
        var m = row[0]; for (v in row) if (v > m) m = v
        var s = 0.0; for (v in row) s += exp((v - m).toDouble())
        val logZ = m + ln(s)
        val ids = IntArray(TOP_K) { -1 }; val vals = FloatArray(TOP_K) { Float.NEGATIVE_INFINITY }
        for (i in row.indices) {
            val v = row[i]
            if (v <= vals[TOP_K - 1]) continue
            var k = TOP_K - 1
            while (k > 0 && vals[k - 1] < v) { vals[k] = vals[k - 1]; ids[k] = ids[k - 1]; k-- }
            vals[k] = v; ids[k] = i
        }
        return CtcHotwordSearch.Frame(ids, FloatArray(TOP_K) { (vals[it] - logZ).toFloat() }, (row[BLANK] - logZ).toFloat())
    }

    /** 词 → token id；每个字在词表里找「字」或「▁字」，任何一个字找不到就返回 null。 */
    fun encode(word: String): IntArray? {
        val out = ArrayList<Int>(word.length)
        for (c in word) out.add(tokenIds[c.toString()] ?: tokenIds["▁$c"] ?: return null)
        return out.toIntArray()
    }

    /**
     * 整段文字 → token（[EvidenceFusion] 给两种写法打声音分用）：汉字、标点、数字逐字找「字」或「▁字」；
     * 连着的英文字母按词表最长匹配切成小写子词，词首一块带 ▁；空格跳过。有任何一处找不到返回 null。
     */
    fun encodeText(text: String): IntArray? {
        val out = ArrayList<Int>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isWhitespace()) { i++; continue }
            if (c in 'a'..'z' || c in 'A'..'Z') {
                var j = i
                while (j < text.length && (text[j] in 'a'..'z' || text[j] in 'A'..'Z' || text[j] == '\'')) j++
                out.addAll(encodeWord(text.substring(i, j).lowercase()) ?: return null)
                i = j; continue
            }
            out.add(tokenIds[c.toString()] ?: tokenIds["▁$c"] ?: return null)
            i++
        }
        return out.toIntArray()
    }

    private fun encodeWord(word: String): List<Int>? {
        val out = ArrayList<Int>(4)
        var i = 0
        while (i < word.length) {
            var hit: Int? = null; var len = 0
            for (l in minOf(12, word.length - i) downTo 1) {
                val piece = word.substring(i, i + l)
                hit = if (i == 0) tokenIds["▁$piece"] ?: tokenIds[piece] else tokenIds[piece] ?: tokenIds["▁$piece"]
                if (hit != null) { len = l; break }
            }
            out.add(hit ?: return null); i += len
        }
        return out
    }

    /** token 序列 → 文字，同 sherpa-onnx：直接拼接，▁ 换成空格，去掉首尾空白。 */
    fun text(ids: IntArray): String = buildString { for (i in ids) append(tokens[i]) }.replace('▁', ' ').trim()

    @Synchronized
    override fun close() {
        runCatching { qnn?.close() }
        qnn = null
        runCatching { session?.close() }
        session = null
    }

    internal fun features(samples: FloatArray): FloatArray {
        ensureCpuSessionLoaded()
        return lfr(fbank(samples))
    }

    private fun lfr(fb: Array<DoubleArray>): FloatArray {
        val t = fb.size
        if (t == 0) return FloatArray(0)
        val n = (t + 5) / 6
        fun frame(i: Int) = fb[(i - 3).coerceIn(0, t - 1)]   // 前面补 3 帧第一帧，后面补最后一帧
        val out = FloatArray(n * LFR_DIM)
        for (i in 0 until n) for (j in 0 until 7) {
            val src = frame(6 * i + j)
            for (d in 0 until MELS) {
                val k = j * MELS + d
                out[i * LFR_DIM + k] = ((src[d].toFloat() + negMean[k]) * invStd[k])
            }
        }
        return out
    }

    companion object {
        const val TOP_K = 20
        const val BLANK = 0
        private const val DEFAULT_WITH_ITN = 14
        private const val MELS = 80
        private const val LFR_DIM = 560
        private const val FRAME = 400
        private const val SHIFT = 160
        private const val NFFT = 512

        internal fun defaultLanguageId(lang: String): Int = when (lang.lowercase()) {
            "auto", "" -> 0
            "zh" -> 3
            "en" -> 4
            "yue" -> 7
            "ja" -> 11
            "ko" -> 12
            else -> 0
        }

        private fun resolveTokensFile(modelDir: File): File {
            File(modelDir, "tokens.txt").takeIf { it.isFile }?.let { return it }
            File(modelDir, "qnn/tokens.txt").takeIf { it.isFile }?.let { return it }
            return File(modelDir, "tokens.txt")
        }

        /** 超过 QNN 定长帧上限时，在每段末尾 1.5 秒窗口内找对数梅尔能量最低的静音帧切开，对齐 6 帧 LFR 步长。 */
        internal fun splitFbankRanges(fb: Array<DoubleArray>, maxFrames: Int): List<IntRange> {
            if (fb.size <= maxFrames) return listOf(0 until fb.size)
            val ranges = ArrayList<IntRange>()
            var start = 0
            while (start < fb.size) {
                val limit = start + maxFrames
                if (limit >= fb.size) {
                    ranges.add(start until fb.size)
                    break
                }
                val searchFrom = max(start + maxFrames / 2, limit - 150)
                var bestCut = limit
                var bestEnergy = Double.POSITIVE_INFINITY
                for (t in searchFrom until limit) {
                    var e = 0.0
                    for (v in fb[t]) e += v
                    if (e < bestEnergy) {
                        bestEnergy = e
                        bestCut = t + 1
                    }
                }
                // 对齐 6 的倍数，确保切点与 LFR 帧步长对齐
                val aligned = start + max(6, ((bestCut - start) / 6) * 6)
                val end = aligned.coerceAtMost(limit)
                ranges.add(start until end)
                start = end
            }
            return ranges
        }

        private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) }
        private val melBanks: Array<DoubleArray> by lazy {
            fun mel(hz: Double) = 1127.0 * ln(1 + hz / 700.0)
            val lo = mel(20.0); val hi = mel(8000.0)
            val centers = DoubleArray(MELS + 2) { lo + (hi - lo) * it / (MELS + 1) }
            Array(MELS) { m ->
                val l = centers[m]; val c = centers[m + 1]; val r = centers[m + 2]
                DoubleArray(NFFT / 2 + 1) { b ->
                    val f = mel(b * 16000.0 / NFFT)
                    if (f <= l || f >= r) 0.0 else max(0.0, minOf((f - l) / (c - l), (r - f) / (r - c)))
                }
            }
        }
        private val EPS = Math.ulp(1.0f).toDouble()   // float32 epsilon，同 kaldi

        /** kaldi fbank，返回 [帧][80]。 */
        internal fun fbank(samples: FloatArray): Array<DoubleArray> {
            if (samples.size < FRAME) return emptyArray()
            val n = 1 + (samples.size - FRAME) / SHIFT
            val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
            val power = DoubleArray(NFFT / 2 + 1)
            return Array(n) { f ->
                val off = f * SHIFT
                var mean = 0.0
                for (i in 0 until FRAME) mean += samples[off + i] * 32768.0
                mean /= FRAME
                var prev = samples[off] * 32768.0 - mean
                re.fill(0.0); im.fill(0.0)
                re[0] = (prev - 0.97 * prev) * window[0]
                for (i in 1 until FRAME) {
                    val cur = samples[off + i] * 32768.0 - mean
                    re[i] = (cur - 0.97 * prev) * window[i]
                    prev = cur
                }
                fft(re, im)
                for (b in power.indices) power[b] = re[b] * re[b] + im[b] * im[b]
                DoubleArray(MELS) { m ->
                    val w = melBanks[m]; var e = 0.0
                    for (b in power.indices) e += power[b] * w[b]
                    ln(max(e, EPS))
                }
            }
        }

        private fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang); val wi = sin(ang)
                for (i in 0 until n step len) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                        val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                        re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                        re[i + k] += ar; im[i + k] += ai
                        val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                    }
                }
                len = len shl 1
            }
        }
    }
}
