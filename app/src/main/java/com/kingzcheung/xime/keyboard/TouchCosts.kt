package com.kingzcheung.xime.keyboard

import android.os.SystemClock
import kotlin.math.exp
import kotlin.math.ln

/**
 * 按键落点（12-21）：手指按在字母键的哪里，交给引擎算「可能想按的是旁边哪个键、各要多少代价」（librime
 * NearSearchCorrector 读会话属性 cyime_touch）。按在两个键的缝边上，旁边那个键几乎不要代价；按在键正中，旁边的键很贵。
 * 原来所有按偏一律按固定代价（ln 100）算，按得准的被乱纠、真按偏的又纠不过来。
 *
 * 模型：手指落点围绕想按的键中心呈二维正态分布，标准差 = [SIGMA] 个键距（横向按同排相邻键中心距、纵向按行距）。
 * 某个键的代价 = log P(落点 | 按到的键) − log P(落点 | 那个键)，单位奈特；超过 [CAP] 的不交（等于不纠成它）。
 * 手指也可能一开始就认错了键、端端正正按在旁边那个键上，这时落点说明不了什么；所以量出来的邻键（和交给引擎的邻键表同一张）
 * 代价再高也只到 [SLIP] 左右，和没有落点时的固定代价（ln 100）一样，不会因为按得正就纠不回来（不封顶时，有一个字母认错键的
 * 800 个常用词，首选对的从 296 掉到 171）。
 * SIGMA 取 0.26：12-17 平板量出的键位上，这个散布让约 8% 的字母落到邻键；云端模拟（tools/ime_lab/touch_sim）
 * 用 0.20 和 0.34 回放也不变差。
 *
 * 交给引擎的格式（每个字母一段，用 ; 隔开，顺序和引擎里的编码一一对应）：按到的字母，后面跟「字母 + 代价的十倍取整」，
 * 如 "sa12d34"；"?" = 这个字母没有落点（实体键盘、粘贴、滑行），引擎按邻键表和固定代价。
 * 一个键几个字母的键盘（12-22，见 [LiveMergedKeys]）用键码：14 键 Q E T … 和 l m，九键 2–9。九键的键码本身是数字，
 * 前面多一个逗号隔开："5,412,634"。
 */
object TouchCosts {
    const val SIGMA = 0.26f
    const val CAP = 9.2f
    const val SLIP = 4.6f

    /**
     * 一个落点 ([x], [y]，和 [keys] 同一坐标系) 按到 [typed] 时的一段；[pitchX]、[pitchY] 是键距和行距，[near] 是 [typed] 的邻键。
     * 量不到（[typed] 不在键盘上、键距无效）时给 null。
     */
    fun entry(typed: Char, x: Float, y: Float, keys: Map<Char, LetterKeyRect>, pitchX: Float, pitchY: Float, near: String,
              sigma: Float = SIGMA, cap: Float = CAP, slip: Float = SLIP): String? {
        if (!x.isFinite() || !y.isFinite() || !(pitchX > 0f) || !(pitchY > 0f) || !(sigma > 0f)) return null
        val own = keys[typed] ?: return null
        val sx = sigma * pitchX
        val sy = sigma * pitchY
        fun energy(k: LetterKeyRect): Float {
            val dx = (x - (k.x + k.width / 2)) / sx
            val dy = (y - (k.y + k.height / 2)) / sy
            return (dx * dx + dy * dy) / 2f
        }
        val base = energy(own)
        val wrongKey = exp(-slip)
        fun cost(letter: Char, k: LetterKeyRect): Float {
            val offset = energy(k) - base
            return maxOf(0f, if (letter in near) -ln(exp(-offset) + wrongKey) else offset)
        }
        val out = StringBuilder().append(typed)
        keys.entries.asSequence().filter { it.key != typed }
            .map { it.key to cost(it.key, it.value) }
            .filter { it.second < cap }
            .sortedWith(compareBy({ it.second }, { it.first }))
            .forEach { (letter, cost) ->
                if (typed.isDigit()) out.append(',')
                out.append(letter).append(minOf(99, Math.round(cost * 10)))
            }
        return out.toString()
    }
}

/**
 * 引擎里每个字母的落点：按一个键前，拿引擎当时的编码 [before] 对一遍记下的（删了字、上屏了、改了中间的，对不上的位置
 * 记成没有落点），再接上这一键的落点。只在一个线程（按键队列，引擎锁内）用。
 */
class TouchTrail {
    private var input = ""
    private val entries = ArrayList<String>()
    // 左栏点过读音的那几个键（编码里已经换成字母），撤回读音时还给它们。
    private var chosen = ""
    private val chosenEntries = ArrayList<String>()

    /** [before] 后面接一个 [typed]（落点 [entry]，没有给 null）时交给引擎的整串；全都没有落点时给空串。 */
    fun next(before: String, typed: Char, entry: String?): String {
        // 只认原样接着打、从后面删过的；中间或前面变过的，位置已经错开，都不算（九键左边点读音见 [rail]）。
        val same = input.startsWith(before)
        val kept = ArrayList<String>(before.length + 1)
        for (i in before.indices) {
            val known = entries.getOrNull(i)
            kept += if (same && known != null && (known == "?" || known[0] == before[i])) known else "?"
        }
        kept += entry?.takeIf { it.isNotEmpty() && it[0] == typed } ?: "?"
        if (!same) forgetChosen()
        input = before + typed
        entries.clear()
        entries.addAll(kept)
        return if (kept.all { it == "?" }) "" else kept.joinToString(";")
    }

    /**
     * 引擎的编码不是接着打、也不是从后面删，而是整个换成 [now]（九键选了前半句，剩下的数字重新当成一串）时，落点跟着挪，
     * 返回交给引擎的整串。剩下的正好是原来的后半段就把前面的去掉；分不清是前半段还是后半段（4242 剩 42）就都不要，
     * 宁可不纠，也不把别的键的落点算到它头上。
     */
    fun rebase(now: String): String {
        forgetChosen()
        val dropped = input.length - now.length
        val front = input.startsWith(now)
        val back = input.endsWith(now)
        when {
            now == input -> Unit
            now.isEmpty() || front == back -> clear()
            else -> {
                repeat(dropped) { entries.removeAt(if (back) 0 else entries.lastIndex) }
                input = now
            }
        }
        return if (entries.all { it == "?" }) "" else entries.joinToString(";")
    }

    /**
     * 九键左栏点了读音、撤回读音：编码从 [before] 变成 [now]，前面几个键换成了字母（7464426 → qing'426），后面的键没动。
     * 落点跟着后面的键挪，换成字母的不算；撤回来时那几个键的落点还在。对不上的都不要。返回交给引擎的整串。
     * 以前点过读音，后面的落点全作废，本来停一下就纠回来的按偏又错回去（2026-12-25）。
     */
    fun rail(before: String, now: String): String {
        if (!input.startsWith(before)) { clear(); return "" }
        while (entries.size > before.length) entries.removeAt(entries.lastIndex)
        input = before
        val was = before.letters()
        val keys = chosen + before.substring(was)
        val all = chosenEntries + entries.drop(was)
        val letters = now.letters()
        val left = now.substring(letters)
        // 一个字母都没有时是全部撤回；点着的时候剩下的是后半段。
        if (now.isEmpty() || !keys.endsWith(left) || letters == 0 && keys != left) { clear(); return "" }
        chosen = keys.dropLast(left.length)
        chosenEntries.clear()
        chosenEntries += all.take(chosen.length)
        entries.clear()
        repeat(letters) { entries += "?" }
        entries += all.drop(chosen.length)
        input = now
        return if (entries.all { it == "?" }) "" else entries.joinToString(";")
    }

    /** 开头有几位是点过的读音（字母和隔音符）；没点过是 0。 */
    private fun String.letters() = if (firstOrNull() !in 'a'..'z') 0 else indexOfFirst { it in '2'..'9' }.let { if (it < 0) length else it }

    private fun forgetChosen() {
        chosen = ""
        chosenEntries.clear()
    }

    fun clear() {
        input = ""
        entries.clear()
        forgetChosen()
    }
}

/**
 * 正在显示的 14 键、九键键盘上每个键（按键码）的位置，给按键落点用（12-22）。[codes] 这些键都量到才算数。
 * 手指的散布是手指的，不随键变宽：两个字母宽的键，横向按半个键距算，和 26 键一个字母的宽度差不多；纵向按行距。
 */
class LiveMergedKeys private constructor(private val codes: () -> Set<Char>) {
    private class Board(val keys: Map<Char, LetterKeyRect>, val pitchX: Float, val pitchY: Float, val near: Map<Char, String>)
    @Volatile private var board: Board? = null

    fun publish(measured: Map<Char, LetterKeyRect>) {
        val encoded = encodeKeyNeighbors(measured, codes(), ";")
        board = if (encoded.isEmpty()) null else Board(measured.toMap(), LiveLetterKeys.pitch(measured.values) / 2,
            LiveLetterKeys.rowPitch(measured.values), encoded.split(';').associate { it[0] to it.substring(2) })
    }

    fun clear() { board = null }

    fun touchEntry(code: Char, x: Float, y: Float, use: Boolean = false): String? {
        val now = board ?: return null
        val habit = TouchHabit.offset(code, x, y, now.keys, now.pitchX, now.pitchY, use)
        return TouchCosts.entry(code, x - habit.x * now.pitchX, y - habit.y * now.pitchY, now.keys, now.pitchX, now.pitchY, now.near[code].orEmpty())
    }

    companion object {
        // 用到时才取键码表：FOURTEEN_KEY_NEIGHBORS 反过来引用这里，两边一起初始化时直接取会拿到空的。
        val fourteen = LiveMergedKeys { FOURTEEN_KEY_CODES }
        val nine = LiveMergedKeys { NINE_KEY_CODES }
    }
}

/**
 * 最近一次按下每个字母键的落点（主线程写，按键队列读）。快打时上一个键还没抬手下一个键就按下了，所以按字母各记一份；
 * 太久以前的（[MAX_AGE_MS]）不算。
 */
object LiveTouch {
    private const val MAX_AGE_MS = 2000L
    private const val MAX_PENDING_PER_KEY = 4
    private class Down(val x: Float, val y: Float, val at: Long)
    private val downs = HashMap<Char, ArrayDeque<Down>>()

    fun record(letter: Char, x: Float, y: Float) {
        if ((letter in 'a'..'z' || letter in 'A'..'Z' || letter in '2'..'9') && x.isFinite() && y.isFinite()) {
            val now = SystemClock.uptimeMillis()
            synchronized(downs) {
                val queue = downs.getOrPut(letter) { ArrayDeque(2) }
                while (true) {
                    val head = queue.firstOrNull() ?: break
                    if (now - head.at <= MAX_AGE_MS) break
                    queue.removeFirstOrNull()
                }
                while (queue.size >= MAX_PENDING_PER_KEY) queue.removeFirstOrNull()
                queue.addLast(Down(x, y, now))
            }
        }
    }

    internal fun clearForTest() {
        synchronized(downs) { downs.clear() }
    }

    fun clearDigits() {
        synchronized(downs) {
            for (d in '2'..'9') downs.remove(d)
        }
    }

    /** 这种打法的落点交不交给引擎：拼音、双拼（12-25，方案写了只在停一下时用）；五笔、注音这些没有按落点纠错。 */
    fun sentFor(scheme: com.kingzcheung.xime.settings.InputScheme) =
        scheme == com.kingzcheung.xime.settings.InputScheme.PINYIN || scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN

    /**
     * [letter] 这一键交给引擎的一段（[TouchCosts.entry]），没有落点或键盘没量到时为 null。[use]：这一键已经打出来，落点按 FIFO 弹出，
     * 避免同键两指交接（如九键 6→3 擦边落到 6 上沿）把前指落点覆盖、导致后指失去边缘落点代价（A01）；按下时先算的那一次只看不弹出。
     */
    fun entryFor(letter: Char, use: Boolean, merged: LiveMergedKeys? = null): String? {
        val now = SystemClock.uptimeMillis()
        val down = synchronized(downs) {
            val queue = downs[letter] ?: return null
            while (true) {
                val head = queue.firstOrNull() ?: break
                if (now - head.at <= MAX_AGE_MS) break
                queue.removeFirstOrNull()
            }
            val chosen = if (use) queue.removeFirstOrNull() else queue.firstOrNull()
            if (queue.isEmpty()) downs.remove(letter)
            chosen
        } ?: return null
        return if (merged != null) merged.touchEntry(letter, down.x, down.y, use)
        else LiveLetterKeys.touchEntry(letter, down.x, down.y, use)
    }
}
