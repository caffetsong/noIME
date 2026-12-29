package com.kingzcheung.xime.keyboard

import java.io.File
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/**
 * 个人落点习惯（12-22）：每个人的手指都习惯性地偏一点（拇指多半落在键中心的下方、偏向自己那一侧）。[TouchCosts] 原来当所有人都
 * 瞄准键的正中间，偏惯了的人每一下都像「快按到旁边去了」。这里记住这个人平均偏多少，算代价前先从落点里减掉。
 *
 * 只记几个累加的数（左右半边各一组横、竖方向的偏移），不记按了什么字母、不记文字、不记时间，只存在本机，不上传。
 * 只影响「可能想按的是旁边哪个键」的代价；按到哪个键还是哪个键，键的触摸范围不变。
 *
 * 怎么估：按偏到旁边键上的那几下，量出来的偏移是反方向的，直接平均会把真正的偏移抹小。键是等距排的，所以把「落点在键里的位置」
 * 当成一圈上的角度求平均方向，按到本键还是旁边键都落在同一个角度上，不用知道原来想按哪个键。
 * 刚开始按的次数少，平均里先垫 [PRIOR] 份「不偏」；旧的按 [KEEP] 慢慢淡出，换了握法几天就跟上。
 */
object TouchHabit {
    /** 垫底的「不偏」有多重：约合 150 下。 */
    private const val PRIOR = 40.0
    /** 每按一下，以前的留这么多：大约记得最近 2000 下。 */
    private const val KEEP = 1.0 - 1.0 / 2000
    /** 最多认这么大的偏移（键距），再大就分不清是偏还是按错键。 */
    internal const val LIMIT = 0.35f
    private const val MAX_BOARDS = 12
    private const val FILE_NAME = "touch_habit.txt"

    /** 偏移，单位是键距（横）和行距（竖），正数是偏右、偏下。 */
    data class Offset(val x: Float, val y: Float)
    private val none = Offset(0f, 0f)

    /** 一块键盘的半边：横、竖两个方向的余弦和、正弦和，[taps] 是（淡出后的）次数。 */
    private class Sums(val v: DoubleArray = DoubleArray(5)) {
        fun add(ax: Double, ay: Double) {
            for (i in v.indices) v[i] *= KEEP
            v[0] += cos(ax); v[1] += sin(ax); v[2] += cos(ay); v[3] += sin(ay); v[4] += 1.0
        }
        fun offset(period: Double): Offset {
            fun mean(c: Double, s: Double, turn: Double) =
                (atan2(s, maxOf(0.0, c) + PRIOR) / (2 * PI) * turn).toFloat().coerceIn(-LIMIT, LIMIT)
            return Offset(mean(v[0], v[1], period), mean(v[2], v[3], 1.0))
        }
    }

    private val lock = Any()
    private val boards = HashMap<String, Sums>()
    /** 正在用的偏移。只在键盘收起、读盘后更新：一个字母按下时先算一次、抬手再取一次，两次要一样。 */
    @Volatile private var active: Map<String, Offset> = emptyMap()
    private var dirty = false

    /** 引擎的学习关着（无痕、密码框、不学习的输入框、「锁定词序」）时不记；读盘前也不记。 */
    @Volatile var learning = false

    /** 键盘的大小换了（横竖屏、单手、分体、调过高度）手的姿势也不同，按键距、行距的大小分开记，差两三成算另一块。 */
    private fun bucket(value: Float) = Math.round(ln(value) / 0.25f)

    /** 一块键盘的半边的名字；[period] 是键宽合几个键距（26 键 1，两个字母宽的键 2）。 */
    private fun side(x: Float, keys: Map<Char, LetterKeyRect>, pitchX: Float, pitchY: Float, period: Int): String {
        val left = keys.values.minOf { it.x }
        val right = keys.values.maxOf { it.x + it.width }
        return "$period,${bucket(pitchX)},${bucket(pitchY)},${if (x < (left + right) / 2) "l" else "r"}"
    }

    private fun period(key: LetterKeyRect, pitchX: Float) = Math.round(key.width / pitchX).coerceIn(1, 3)

    /**
     * 按在 ([x], [y]) 打出 [typed] 这一下平时偏多少；[use] 是这一键真的打出来了，也记进去。参数同 [TouchCosts.entry]。
     */
    fun offset(typed: Char, x: Float, y: Float, keys: Map<Char, LetterKeyRect>, pitchX: Float, pitchY: Float, use: Boolean): Offset {
        val key = keys[typed] ?: return none
        if (!x.isFinite() || !y.isFinite() || !(pitchX > 0f) || !(pitchY > 0f)) return none
        val period = period(key, pitchX)
        val name = side(x, keys, pitchX, pitchY, period)
        if (use && learning) {
            val dx = (x - (key.x + key.width / 2)) / (pitchX * period)
            val dy = (y - (key.y + key.height / 2)) / pitchY
            synchronized(lock) {
                if (name !in boards && boards.size >= MAX_BOARDS) boards.minByOrNull { it.value.v[4] }?.let { boards.remove(it.key) }
                boards.getOrPut(name) { Sums() }.add(2 * PI * dx, 2 * PI * dy)
                dirty = true
            }
        }
        return active[name] ?: none
    }

    /** 把记下的换成正在用的（键盘收起、读盘后）。 */
    internal fun settle() = synchronized(lock) {
        active = boards.mapValues { (name, sums) -> sums.offset(name.substringBefore(',').toDouble()) }
    }

    // ---------- 存取 ----------

    private val io by lazy { Executors.newSingleThreadExecutor { Thread(it, "touch-habit").apply { isDaemon = true } } }
    @Volatile private var file: File? = null

    /** 输入法启动时调一次，[dir] 是应用自己的目录。 */
    fun init(dir: File) {
        if (file != null) return
        val target = File(dir, FILE_NAME)
        file = target
        io.execute { runCatching { if (target.exists()) decode(target.readText()) } }
    }

    /** 键盘收起：换上新的偏移，有新记的就在后台写盘。 */
    fun flush() {
        settle()
        val target = file ?: return
        io.execute {
            val text = synchronized(lock) { if (!dirty) return@execute else { dirty = false; encode() } }
            runCatching {
                // 先写临时文件再改名，写到一半断电也不会把旧的弄坏。
                val tmp = File(target.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
            }
        }
    }

    internal fun encode(): String = synchronized(lock) {
        boards.entries.joinToString("\n") { (name, sums) -> name + " " + sums.v.joinToString(" ") { String.format(java.util.Locale.ROOT, "%.3f", it) } }
    }

    /** 读盘得到的，加上读盘前已经记下的；坏掉的行跳过。 */
    internal fun decode(text: String) {
        synchronized(lock) {
            for (line in text.lineSequence()) {
                val parts = line.trim().split(' ')
                if (parts.size != 6 || !NAME.matches(parts[0])) continue
                val values = parts.drop(1).mapNotNull { it.toDoubleOrNull()?.takeIf(Double::isFinite) }
                if (values.size != 5 || values[4] < 0 || values.take(4).any { kotlin.math.abs(it) > values[4] + 1 }) continue
                if (parts[0] !in boards && boards.size >= MAX_BOARDS) continue
                val sums = boards.getOrPut(parts[0]) { Sums() }
                for (i in values.indices) sums.v[i] += values[i]
            }
        }
        settle()
    }

    private val NAME = Regex("[1-3],-?\\d+,-?\\d+,[lr]")

    /** 清空，只给测试用。 */
    internal fun clear() = synchronized(lock) { boards.clear(); active = emptyMap(); dirty = false; learning = false }
}
