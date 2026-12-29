package com.kingzcheung.xime.service

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import com.kingzcheung.xime.platform.AndroidPlatform

/**
 * 词库和词组模型的自适应预读。
 *
 * 这些文件按页映射读取，放在系统页缓存里：内存够时系统留着，不够时回收，回收后的页要在打字时从存储读回来
 * （平板九键慢键 50~160 ms 都伴随上百次读盘）。这里不把文件读进程序自己的内存常驻（多占两三百 MB，
 * 输入法更容易被系统杀掉，冷启动更慢），只判断什么时候该把被回收的页补回来、补多少。
 *
 * 不定时轮询，只在事件上判断：
 * - 键盘弹出：检查各文件在内存的比例（带词组模型的方案逐页计数，其他方案每 64 页取一页），不足九成就按优先级补读缺的部分；
 * - 键盘收起：本次打字期间进程读盘次数多，说明页被回收过，下次弹出不等间隔直接补；
 * - 系统内存紧张（onTrimMemory）：停止补读一段时间，并拉长间隔，让系统回收。
 * 间隔自适应：补读后很快又被回收（内存紧的机器）就加倍，最长 30 分钟；连续几次都留得住就回到 1 分钟。
 * 补读前留出内存余量，余量不够时只补优先级高的（音节表、主词库），词组模型最后补。
 * 省电模式、严重发热、低内存设备不做。
 *
 * 九键、14 键、注音（用词组模型的方案）的文件按「整份」看：不足 99% 就补，不按九成算热（平板 11-13 实测：
 * 冷启动那一轮在编码长度 6、13、17、24 处卡 70~106 ms，全是等读盘；同样的字预热一遍后 P90 44 ms、零读盘）。
 * 键盘开着时换到这类方案（26 键换九键）也查一次：弹键盘那次查的是 26 键的文件，九键的模型可能刚在收起时放掉。
 */
internal class PrefetchPolicy(
    val minIntervalMs: Long = 60_000L,
    val maxIntervalMs: Long = 30 * 60_000L,
) {
    data class Conditions(
        val powerSave: Boolean = false,
        val lowRamDevice: Boolean = false,
        val lowMemory: Boolean = false,
        val thermalSevere: Boolean = false,
    )

    /**
     * One file's state at a check: [resident] is the sampled fraction in memory, 0..1. [full]: any page
     * may be read on the next key (the nine-key phrase model and its schema's tables), so it counts as warm
     * only when nearly all of it is in memory, not at the 90 % line.
     */
    data class FileState(val path: String, val bytes: Long, val resident: Float, val full: Boolean = false)

    private fun FileState.warm(): Boolean = resident >= if (full) FULL else WARM

    var intervalMs = minIntervalMs
        private set
    private var lastCheckAt: Long? = null
    private var checkedSchema: String? = null
    private var filledSchema: String? = null
    private var lastPrefetchAt: Long? = null
    private var pressureAt: Long? = null
    private var stableChecks = 0
    private var faultsSeen = false
    private var thrashCounted = false

    fun blocked(now: Long, c: Conditions): Boolean =
        c.powerSave || c.lowRamDevice || c.lowMemory || c.thermalSevere ||
            pressureAt?.let { now - it < PRESSURE_HOLD_MS } == true

    /** Keyboard shown: look at residency now? (The look itself costs about a millisecond.) */
    fun shouldCheck(now: Long, c: Conditions, schema: String = ""): Boolean =
        !blocked(now, c) && (faultsSeen || schema != checkedSchema ||
            lastCheckAt?.let { now - it >= MIN_CHECK_GAP_MS } != false)

    /**
     * Residency was read; returns the files to prefetch, most valuable first, within the memory
     * [headroomBytes] above [reserveBytes]. [switched]: the files of a schema just switched to while the
     * keyboard is up; the refill interval (which spaces out refills of the same files) does not hold them back.
     */
    fun plan(now: Long, files: List<FileState>, headroomBytes: Long, reserveBytes: Long,
             switched: Boolean = false, schema: String = ""): List<String> {
        lastCheckAt = now
        checkedSchema = schema
        val total = files.sumOf { it.bytes }.coerceAtLeast(1)
        val resident = files.sumOf { (it.bytes * it.resident).toLong() }.toFloat() / total
        // 收起键盘期间换过方案时没有可见态切换回调。新模型首次缺页不算旧词库反复被回收。
        val changedModel = schema != filledSchema && files.any { it.full }
        val sinceLast = lastPrefetchAt?.takeUnless { changedModel }?.let { now - it }
        if (resident >= WARM && files.all { it.warm() }) {
            if (++stableChecks >= STABLE_CHECKS_TO_RESET) intervalMs = minIntervalMs
            faultsSeen = false
            return emptyList()
        }
        stableChecks = 0
        // Filled not long ago and already mostly gone again: this device is short of memory.
        if (sinceLast != null && sinceLast < THRASH_WINDOW_MS && resident < THRASHED && !thrashCounted) {
            thrashCounted = true
            widen()
        }
        if (!switched && !faultsSeen && sinceLast != null && sinceLast < intervalMs) return emptyList()
        var room = headroomBytes - reserveBytes
        val chosen = mutableListOf<String>()
        for (file in files) {
            val missing = (file.bytes * (1f - file.resident)).toLong()
            if (missing <= 0 || file.warm()) continue
            if (missing > room) break
            room -= missing
            chosen += file.path
        }
        if (chosen.isNotEmpty()) {
            lastPrefetchAt = now
            filledSchema = schema
            faultsSeen = false
            thrashCounted = false
        }
        return chosen
    }

    /** A canceled batch must not put files it never reached on cooldown. */
    fun onRefillInterrupted() {
        lastCheckAt = null
        lastPrefetchAt = null
    }

    /** Keyboard hidden: [majorFaults] page reads during this typing session. */
    fun onSessionEnd(majorFaults: Long) {
        if (majorFaults >= SESSION_FAULTS) faultsSeen = true
    }

    /** The system asked to free memory. */
    fun onMemoryPressure(now: Long) {
        pressureAt = now
        widen()
    }

    private fun widen() {
        intervalMs = (intervalMs * 2).coerceAtMost(maxIntervalMs)
        stableChecks = 0
    }

    companion object {
        const val WARM = 0.9f
        const val FULL = 0.99f
        const val THRASHED = 0.5f
        const val THRASH_WINDOW_MS = 5 * 60_000L
        const val PRESSURE_HOLD_MS = 5 * 60_000L
        const val MIN_CHECK_GAP_MS = 10_000L
        const val STABLE_CHECKS_TO_RESET = 3
        const val SESSION_FAULTS = 50L
    }
}

internal object DictionaryPrefetch {
    private const val TAG = "DictionaryPrefetch"
    private val policy = PrefetchPolicy()
    @Volatile private var faultsAtShow = -1L
    // 每次弹出、切换、收起均使之前的异步查询失效。null 表示键盘已收起。
    private class Request { var pending = false }
    @Volatile private var request: Request? = null

    /** 在 policy 锁内替换，避免旧任务在新一轮开始后重置限流。 */
    private fun replaceRequest(next: Request?) {
        if (request?.pending == true) policy.onRefillInterrupted()
        request = next
    }

    /**
     * 弹键盘这一刻引擎常在忙（刚准备输入框、冷启动还在加载）：读不到方案就隔一会儿再试，共约 5 秒，
     * 键盘收起就停。以前这一下读不到就整次跳过，冷启动后头一轮打字全在等读盘。
     */
    private val RETRY_DELAYS_MS = listOf(50L, 100L, 150L, 700L, 1_500L, 3_000L)

    fun onShow(context: Context, scope: CoroutineScope, engine: RimeEngine) {
        faultsAtShow = majorFaults()
        schedule(context, scope, engine, switchedTo = null)
    }

    fun onSchemaSwitched(context: Context, scope: CoroutineScope, engine: RimeEngine, schemaId: String) {
        if (schemaId.isNotEmpty()) schedule(context, scope, engine, switchedTo = schemaId)
    }

    private fun schedule(context: Context, scope: CoroutineScope, engine: RimeEngine, switchedTo: String?) {
        val token = synchronized(policy) {
            if (switchedTo != null && request == null) return
            Request().also { replaceRequest(it) }
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                if (request !== token) return@launch
                val initial = readConditions(context)
                val switched = switchedTo != null
                var schema = ""
                var retried = false
                val candidates = retryWhileEmpty(RETRY_DELAYS_MS, { request === token }) {
                    schema = switchedTo ?: engine.getCurrentSchema()
                    val now = SystemClock.elapsedRealtime()
                    val allowed = synchronized(policy) {
                        if (switched) !policy.blocked(now, initial.first)
                        else policy.shouldCheck(now, initial.first, schema)
                    }
                    if (!allowed) return@launch
                    val paths = engine.prefetchCandidates(schema)
                    if (paths.isEmpty()) retried = true
                    paths
                }
                if (candidates.isEmpty() || request !== token) return@launch
                val full = candidates.any { it.endsWith(".lm") }
                if (switched && !full) return@launch
                val (conditions, memory) = if (retried) readConditions(context) else initial
                fill(engine, schema, candidates, full, conditions, memory, switched, token)
            }.onFailure { FileLogger.w(TAG, "prefetch skipped: ${it.message}") }
        }
    }

    private fun readConditions(context: Context): Pair<PrefetchPolicy.Conditions, ActivityManager.MemoryInfo> {
        val activity = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { info -> runCatching { activity?.getMemoryInfo(info) } }
        val power = context.getSystemService(PowerManager::class.java)
        return PrefetchPolicy.Conditions(
            powerSave = power?.isPowerSaveMode == true,
            lowRamDevice = activity?.isLowRamDevice == true,
            lowMemory = memory.lowMemory,
            thermalSevere = AndroidPlatform.thermalStatus &&
                (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE,
        ) to memory
    }

    private suspend fun fill(engine: RimeEngine, schema: String, candidates: List<String>, full: Boolean,
                             conditions: PrefetchPolicy.Conditions, memory: ActivityManager.MemoryInfo,
                             switched: Boolean, token: Request) {
        val files = candidates.mapNotNull { path ->
            if (request !== token) return
            val fraction = engine.residentFraction(path, if (full) 1 else 64)
            if (fraction < 0) null else PrefetchPolicy.FileState(path, File(path).length(), fraction, full)
        }
        if (files.isEmpty()) return
        val reserve = maxOf(memory.threshold, memory.totalMem / 8)
        val chosen = synchronized(policy) {
            val now = SystemClock.elapsedRealtime()
            if (request !== token || policy.blocked(now, conditions)) return
            policy.plan(now, files, memory.availMem, reserve, switched, schema).also { token.pending = it.isNotEmpty() }
        }
        var requested = 0L
        for (path in chosen) {
            if (request !== token || synchronized(policy) { policy.blocked(SystemClock.elapsedRealtime(), conditions) }) return
            requested += engine.prefetchFile(path).coerceAtLeast(0)
        }
        synchronized(policy) { token.pending = false }
        if (requested > 0) FileLogger.i(TAG, "schema=$schema requested=${requested}KB files=${chosen.size} " +
            "interval=${policy.intervalMs / 1000}s" + if (switched) " switched" else "")
        // 只在手动测速时复查；请求量不等于真正进了页缓存的量。不输出路径或用户词库名。
        if (KeyLatencyProbe.enabled) {
            delay(250)
            for ((index, file) in files.withIndex()) {
                if (request !== token || !KeyLatencyProbe.enabled) return
                val kind = when {
                    file.path.endsWith(".lm") -> "model"
                    file.path.endsWith(".prism.bin") -> "prism"
                    else -> "table"
                }
                val after = engine.residentFraction(file.path, 1)
                Log.d("NoIMEPrefetch", "file=$index kind=$kind requested=${file.path in chosen} before=${file.resident} after=$after")
            }
        }
    }

    fun onHide() {
        synchronized(policy) { replaceRequest(null) }
        val start = faultsAtShow
        val end = majorFaults()
        if (start >= 0 && end >= start) synchronized(policy) { policy.onSessionEnd(end - start) }
        faultsAtShow = -1
    }

    /** 系统真的缺内存；收起界面（UI_HIDDEN）、进后台（BACKGROUND）不算。 */
    fun isPressure(level: Int): Boolean = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE

    fun onTrimMemory(level: Int) {
        if (isPressure(level)) synchronized(policy) { policy.onMemoryPressure(SystemClock.elapsedRealtime()) }
    }

    /** Major page faults of this process so far (field 12 of /proc/self/stat); -1 if unreadable. */
    private fun majorFaults(): Long = runCatching {
        val stat = File("/proc/self/stat").readText()
        stat.substring(stat.lastIndexOf(')') + 2).split(' ')[9].toLong()
    }.getOrDefault(-1L)
}

/** Reads again after each delay while the result is empty and [stillWanted]; the last result otherwise. */
internal suspend inline fun retryWhileEmpty(delaysMs: List<Long>, stillWanted: () -> Boolean, read: () -> List<String>): List<String> {
    if (!stillWanted()) return emptyList()
    var result = read()
    for (wait in delaysMs) {
        if (result.isNotEmpty() || !stillWanted()) break
        delay(wait)
        if (!stillWanted()) break
        result = read()
    }
    return if (stillWanted()) result else emptyList()
}
