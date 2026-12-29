package com.kingzcheung.xime.rime

/**
 * 按下就开始算、抬手才显示（用户 12-02 定，进 1.16）：字母键按下时先把这个字母送进引擎算好候选，结果先不给界面；
 * 抬手确认是点按时直接拿这份结果，省掉抬手后等引擎的那一段（长句 12–14 ms）。
 *
 * 对外看引擎状态始终像没按过这一下：先算的那一键挂着时，除了抬手来取它的那一次，任何别的进锁操作
 * （读组合、选词、删、换方案、别的键……）都先把它撤掉、把编码恢复成按下前，再做自己的事。所以没成点按
 * （长按、滑动、滑行、被别的手指抢先）时什么都不用另外通知，下一次碰引擎自然撤掉。先算不改候选版本号，
 * 所以前一键的界面结果不会因为它被当成过期丢掉；真取用时才算一次修改。
 *
 * 只在锁内使用；不认识的情况一律不先算（[begin] 返回 false），撤不干净时直接用按下前的编码重设。
 */
internal class KeySpeculation<R>(private val ops: Ops<R>) {
    interface Ops<R> {
        /** 当前编码（光标在末尾、没有已选定的段时才会先算）。 */
        fun input(): String
        /** 原样送一个键，返回引擎结果（不加显示加工、不改版本号）。 */
        fun process(keycode: Int): R
        fun processed(result: R): Boolean
        fun committed(result: R): String
        /** 把编码恢复成 [input]（空串 = 清空组合），返回恢复后编码对不对得上。 */
        fun restore(input: String): Boolean
        fun revision(): Long
        /** 撤不干净、或撤的时候发现编码已经不是先算后的样子：只记日志，不影响输入。 */
        fun report(event: String)
        /** 不用撤了（取用了、没收这个键、会话没了）：丢掉为撤回存的按下前状态。 */
        fun forget() {}
    }

    private class Pending<R>(val keycode: Int, val before: String, val after: String, val result: R,
        val revision: Long, val tag: String)

    private var pending: Pending<R>? = null

    val hasPending: Boolean get() = pending != null

    /** 挂着的先算键按下前的编码；空串 = 这一键开始新的组合（首键，抬手时还要核对上文）。 */
    val pendingBefore: String? get() = pending?.before

    /** 统计：取用、撤掉、没先算成。只给延迟日志看。 */
    var hits = 0L; private set
    var reverts = 0L; private set
    var declined = 0L; private set

    /** 最近一次被撤掉的先算键和撤它的调用方；抬手时据此把 spec= 记成 reverted:<谁>，不是 none（12-14）。 */
    var lastReverted: Pair<Int, String>? = null; private set

    /**
     * 按下时调用（已在锁内、已确认可以先算）。[tag] 是先算时的附带条件（邻键表等），抬手时对不上就不取用。
     * 送进去后编码不是「原编码 + 一个字符」、或者顶出了上屏文字，就马上恢复，不挂着。
     */
    fun begin(keycode: Int, tag: String): Boolean {
        revert("superseded")
        lastReverted = null
        val before = ops.input()
        val revision = ops.revision()
        val result = ops.process(keycode)
        val after = ops.input()
        if (!ops.processed(result) || ops.committed(result).isNotEmpty() ||
            after.length != before.length + 1 || !after.startsWith(before)) {
            declined++
            // 没收这个键（编码没动、没上屏）就不用恢复，省一次重算。
            val untouched = after == before && ops.committed(result).isEmpty()
            if (untouched) ops.forget()
            else if (!ops.restore(before)) ops.report("speculation_decline_restore_failed")
            return false
        }
        pending = Pending(keycode, before, after, result, revision, tag)
        return true
    }

    /**
     * 抬手处理这个键：对得上（同一个键、无修饰键、附带条件没变、中间没人改过引擎）就交出先算的结果，
     * 否则先撤掉再返回 null，由调用方照常处理。
     */
    fun take(keycode: Int, mask: Int, tag: String): R? {
        val spec = pending ?: return null
        if (spec.keycode == keycode && mask == 0 && spec.tag == tag && ops.revision() == spec.revision &&
            ops.input() == spec.after) {
            pending = null
            lastReverted = null
            hits++
            ops.forget()
            return spec.result
        }
        revert("mismatch")
        return null
    }

    /** 任何别的进锁操作之前调用：撤掉挂着的先算键，编码回到按下前。 */
    fun revert(reason: String) {
        val spec = pending ?: return
        pending = null
        lastReverted = spec.keycode to reason
        reverts++
        if (ops.input() != spec.after) ops.report("speculation_input_changed:$reason")
        if (!ops.restore(spec.before)) ops.report("speculation_restore_failed:$reason")
    }

    /** 会话没了、部署前：不碰引擎，直接丢掉。 */
    fun drop() {
        if (pending == null) return
        lastReverted = pending?.let { it.keycode to "drop" }
        pending = null
        ops.forget()
    }
}

/** 抬手这一键取没取到先算的结果，延迟探针（CyIMELatency 的 spec=）在同一线程读走：hit / miss / none（没先算）。 */
object KeySpeculationMeter {
    internal val outcome = ThreadLocal<String?>()
    fun clear() = outcome.set(null)
    fun take(): String = (outcome.get() ?: "none").also { outcome.set(null) }

    /** 抬手时没有挂着的先算键：这一键按下时先算过、被别的进锁操作撤掉了就记 reverted:<谁撤的>。 */
    internal fun <R> noteNotPending(speculation: KeySpeculation<R>, keycode: Int) {
        val reverted = speculation.lastReverted ?: return
        if (reverted.first == keycode && outcome.get() == null) outcome.set("reverted:" + reverted.second)
    }
}
