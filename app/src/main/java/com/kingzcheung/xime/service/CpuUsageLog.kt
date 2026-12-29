package com.kingzcheung.xime.service

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.util.concurrent.Executors

/**
 * CPU 用量日志：键盘每次收起、弹出时记一笔，看收起的这段时间里输入法到底用了多少 CPU、是哪个线程用的。
 *
 * 用户 11-23：电池页 CyIME 一天 8.1%，大多算在「后台」。系统电池页分不清「在别的应用里打字」和「真在后台偷跑」，
 * 这份日志分得清：收起期间（键盘不在屏幕上）CPU 应接近 0；不是 0 就把最忙的几个线程名写出来，下次一看就知道是谁。
 *
 * 只在收起/弹出这两个时刻读一次 /proc（几毫秒，单独线程），不开定时器、不唤醒手机、不改任何设置。
 * 同一应用的其他进程（:asr、:inference 等）也一起算。正式包和个人包都写（警告级）。
 *
 * 设置页、拍照识字这些自家页面和键盘是同一个进程：键盘收着、人在设置页里点来点去时 CPU 也照算。12-07 群友日志里
 * 十几秒「hidden … 25000 ms/min」全是这种（同一份日志里真放着的几小时每分钟 0–16 ms），被当成了收起后偷跑。
 * 所以自家页面开着的那几段单独记成「app-ui」，「收起后忙」只看扣掉它们以后剩下的部分。
 */
internal object CpuUsageLog {
    private const val TAG = "CpuUsage"
    /** 短于这个的收起/弹出不单独记，免得每切一次输入框都写一行。 */
    internal const val MIN_INTERVAL_LOG_MS = 60_000L
    /** 收起期间每分钟超过这么多 CPU 毫秒，就算后台在跑，写出最忙的线程。 */
    internal const val HIDDEN_BUSY_MS_PER_MIN = 100L
    private const val TOP_THREADS = 6

    data class ThreadTicks(val name: String, val ticks: Long)

    data class Snapshot(
        val at: Long,
        val processCpuMs: Long,
        val threads: Map<Int, ThreadTicks>,
        /** 其他进程：进程名 → (pid, CPU 跳数)。 */
        val others: Map<String, Pair<Int, Long>>,
    )

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CpuUsageLog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    @Volatile private var hiddenSince: Snapshot? = null
    @Volatile private var shownSince: Snapshot? = null

    /** 收起期间自家页面（设置页等）开着的那几段：时长、CPU、页面名。只在 [executor] 上读写。 */
    data class AppUi(val ms: Long = 0, val cpuMs: Long = 0, val names: Set<String> = emptySet()) {
        /** 加上一段 [start]..[end]（只用时刻和进程 CPU），页面名只留类名。 */
        fun add(start: Snapshot, end: Snapshot, pages: List<String>) = AppUi(
            ms + (end.at - start.at).coerceAtLeast(0),
            cpuMs + (end.processCpuMs - start.processCpuMs).coerceAtLeast(0),
            names + pages.map { it.substringAfterLast('.') },
        )
    }
    private var startedActivities = 0
    private var startedNames = emptyList<String>()
    private var appUiSince: Snapshot? = null
    private var appUi = AppUi()

    /** 自家任何一个页面到前台（[android.app.Application.ActivityLifecycleCallbacks.onActivityStarted]）。 */
    fun onActivityStarted(name: String) {
        executor.execute {
            runCatching {
                startedActivities++
                startedNames = startedNames + name
                if (startedActivities == 1 && hiddenSince != null) appUiSince = processOnly()
            }
        }
    }

    fun onActivityStopped(name: String) {
        executor.execute {
            runCatching {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                val names = startedNames
                startedNames = startedNames - name
                if (startedActivities == 0) closeAppUi(names)
            }
        }
    }

    /** 自家页面这一段结束（页面都关了，或键盘弹出）：累加进 [appUi]。 */
    private fun closeAppUi(names: List<String>, now: Snapshot = processOnly()) {
        val start = appUiSince ?: return
        appUiSince = null
        appUi = appUi.add(start, now, names)
    }

    private fun processOnly() = Snapshot(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime(), emptyMap(), emptyMap())

    fun onKeyboardHidden(context: Context) {
        val app = context.applicationContext
        executor.execute {
            runCatching {
                val now = snapshot(app)
                shownSince?.let { start -> report("shown", start, now) }
                shownSince = null
                hiddenSince = now
                appUi = AppUi()
                // 收起时已经在自家页面里（从键盘点进设置）：这一段从现在算。
                appUiSince = if (startedActivities > 0) now else null
            }
        }
    }

    fun onKeyboardShown(context: Context) {
        val app = context.applicationContext
        executor.execute {
            runCatching {
                val now = snapshot(app)
                closeAppUi(startedNames, now)
                hiddenSince?.let { start -> report("hidden", start, now, appUi) }
                hiddenSince = null
                appUi = AppUi()
                shownSince = now
            }
        }
    }

    private fun report(phase: String, start: Snapshot, end: Snapshot, ui: AppUi = AppUi()) {
        val line = describe(phase, start, end, ticksToMs = 1000.0 / clockTicksPerSecond, ui = ui) ?: return
        FileLogger.w(TAG, line)
    }

    /**
     * 一段时间的结论；太短（[MIN_INTERVAL_LOG_MS] 内）且不忙时返回 null，不写日志。
     * [ui]：收起期间自家页面开着的那几段。「收起后忙」只按扣掉它们剩下的时长和 CPU 算；
     * 有这几段时另写「app-ui」和「away」两段，一眼分得清是在用设置页还是真在后台。
     */
    internal fun describe(phase: String, start: Snapshot, end: Snapshot, ticksToMs: Double, ui: AppUi = AppUi()): String? {
        val spanMs = end.at - start.at
        if (spanMs <= 0) return null
        val cpuMs = (end.processCpuMs - start.processCpuMs).coerceAtLeast(0)
        val perMin = cpuMs * 60_000 / spanMs
        val uiMs = ui.ms.coerceIn(0, spanMs)
        val awayMs = spanMs - uiMs
        val awayCpu = (cpuMs - ui.cpuMs).coerceAtLeast(0)
        val awayPerMin = if (awayMs > 0) awayCpu * 60_000 / awayMs else 0
        val busyHidden = phase == "hidden" && awayPerMin >= HIDDEN_BUSY_MS_PER_MIN && awayCpu >= 500
        if (spanMs < MIN_INTERVAL_LOG_MS && !busyHidden && !(phase == "hidden" && uiMs > 0 && cpuMs >= 500)) return null
        val sb = StringBuilder()
        sb.append(phase).append(' ').append(spanMs / 1000).append(" s: cpu ").append(cpuMs)
            .append(" ms (").append(perMin).append(" ms/min)")
        if (phase == "hidden" && uiMs > 0) {
            sb.append("; app-ui ").append(uiMs / 1000).append(" s cpu ").append(ui.cpuMs.coerceAtMost(cpuMs)).append(" ms")
            if (ui.names.isNotEmpty()) sb.append(" [").append(ui.names.sorted().joinToString(",")).append(']')
            sb.append("; away ").append(awayMs / 1000).append(" s cpu ").append(awayCpu)
                .append(" ms (").append(awayPerMin).append(" ms/min)")
        }
        val others = otherProcessDeltas(start, end, ticksToMs)
        if (others.isNotEmpty()) sb.append("; other ").append(others.joinToString(", ") { "${it.first} ${it.second} ms" })
        if (phase == "shown" || busyHidden) {
            val top = topThreads(start.threads, end.threads, TOP_THREADS)
                .filter { it.second * ticksToMs >= 20 }
            if (top.isNotEmpty()) sb.append("; top ")
                .append(top.joinToString(", ") { "${it.first} ${(it.second * ticksToMs).toLong()} ms" })
        }
        return sb.toString()
    }

    /** 两次快照之间用 CPU 最多的线程（线程名，跳数）。新开的线程从 0 算；中途退出的线程算不上（读不到）。 */
    internal fun topThreads(before: Map<Int, ThreadTicks>, after: Map<Int, ThreadTicks>, limit: Int): List<Pair<String, Long>> =
        after.mapNotNull { (tid, now) ->
            val was = before[tid]?.takeIf { it.name == now.name }?.ticks ?: 0L
            (now.ticks - was).takeIf { it > 0 }?.let { now.name to it }
        }
            // 同名线程（线程池）合在一起算，比一个个列出来好认。
            .groupBy({ it.first }, { it.second }).map { (name, list) -> name to list.sum() }
            .sortedByDescending { it.second }
            .take(limit)

    internal fun otherProcessDeltas(start: Snapshot, end: Snapshot, ticksToMs: Double): List<Pair<String, Long>> =
        end.others.mapNotNull { (name, now) ->
            val was = start.others[name]?.takeIf { it.first == now.first }?.second ?: 0L
            val ms = ((now.second - was).coerceAtLeast(0) * ticksToMs).toLong()
            if (ms >= 20) name to ms else null
        }.sortedByDescending { it.second }

    /** /proc/.../stat 一行 → (线程名, utime+stime 跳数)。名字里可能有空格和括号，按最后一个 ')' 切。 */
    internal fun parseStat(line: String): ThreadTicks? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open < 0 || close <= open) return null
        val name = line.substring(open + 1, close)
        // ')' 之后从第 3 列（state）开始；utime、stime 是第 14、15 列。
        val rest = line.substring(close + 1).trim().split(' ')
        val utime = rest.getOrNull(11)?.toLongOrNull() ?: return null
        val stime = rest.getOrNull(12)?.toLongOrNull() ?: return null
        return ThreadTicks(name, utime + stime)
    }

    private val clockTicksPerSecond: Long by lazy {
        runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(100L).takeIf { it > 0 } ?: 100L
    }

    private val childNames = listOf(":asr", ":inference", ":ocr")

    private fun pidFile(context: Context, suffix: String) =
        File(context.cacheDir, "cpu-" + suffix.drop(1) + ".pid")

    fun registerChild(context: Context, processName: String) {
        val suffix = childNames.firstOrNull { processName == context.packageName + it } ?: return
        runCatching { pidFile(context, suffix).writeText(Process.myPid().toString()) }
    }

    /** Verify the registered PID still belongs to the same process before using its counters. */
    internal fun childTicks(pid: Int, expectedName: String, read: (Int, String) -> String): Long? {
        if (pid <= 0) return null
        return runCatching {
            if (read(pid, "cmdline").substringBefore('\u0000') == expectedName) {
                parseStat(read(pid, "stat"))?.ticks
            } else null
        }.getOrNull()
    }

    private fun snapshot(context: Context): Snapshot {
        val threads = HashMap<Int, ThreadTicks>()
        File("/proc/self/task").listFiles()?.forEach { dir ->
            val tid = dir.name.toIntOrNull() ?: return@forEach
            runCatching { parseStat(File(dir, "stat").readText()) }.getOrNull()?.let { threads[tid] = it }
        }
        val others = HashMap<String, Pair<Int, Long>>()
        for (suffix in childNames) {
            val marker = pidFile(context, suffix)
            if (!marker.exists()) continue
            val pid = runCatching { marker.readText().toIntOrNull() }.getOrNull() ?: continue
            if (runCatching { Os.stat("/proc/$pid").st_uid }.getOrNull() != Process.myUid()) continue
            val ticks = childTicks(pid, context.packageName + suffix) { id, entry ->
                File("/proc/$id/$entry").readText()
            } ?: continue
            others[suffix] = pid to ticks
        }
        return Snapshot(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime(), threads, others)
    }
}
