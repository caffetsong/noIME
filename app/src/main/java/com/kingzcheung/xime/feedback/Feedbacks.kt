package com.kingzcheung.xime.feedback

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.platform.LastProcessExit
import com.kingzcheung.xime.report.ContribUpload
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 「问题反馈」主进程这边：开始、结束录日志，把录下的整理成一段「录下的日志」，存、删、看、上传、分享。
 *
 * 用法（用户 11-26）：进「问题反馈」点「开始记录」→ 去把问题弄出来一次 → 回来点「结束」→ 填写出了什么问题，
 * 自动带上这段日志、机型、系统和设置 → 上传（或分享）。偶尔才出的问题用「一直记着」，出了再点「存下刚才这段」；
 * 一直记着时闪退、卡死会自动存一段。
 *
 * 录下的日志只在手机上（files/feedback/recordings/<id>/），点上传才发出去；上传和贡献手写、词库、打错的句子
 * 同一个接收端（魔搭，[ContribUpload]），App 里不放任何密钥。
 */
object Feedbacks {
    const val BUTTON_ID = "feedback_log"
    const val MAX_KEPT = 30
    private const val KEEP_DAYS = 30L
    private const val KEEP_UPLOADED_DAYS = 7L
    private const val MAX_TOTAL_BYTES = 60L * 1024 * 1024
    private const val RECENT_MS = 30 * 60 * 1000L
    private const val LOGCAT_CHARS = 1_000_000
    private const val ANR_TRACE_CHARS = 200_000
    private const val PREFS = "feedback"
    private const val TAG = "Feedbacks"

    const val CONSENT_TEXT = "会把这份反馈发给作者，只用来查问题：你写的问题、勾选的日志、机型和系统、键盘设置、" +
        "在哪些应用里用过键盘（应用名）、应用版本和一个随机编号。日志里没有你打的字：文字在记下来之前就换成了「〔3字〕」这样的记号。"

    @Volatile private var appContext: Context? = null
    private val io = Executors.newSingleThreadExecutor { Thread(it, "feedbacks").apply { isDaemon = true } }

    /** 整理日志失败（多半是存储写满）只丢这一次。抛出去会带走键盘，还会又留下一个闪退记号，下次启动接着退。 */
    private fun inBackground(work: () -> Unit) = io.execute {
        try { work() } catch (e: Exception) { android.util.Log.e(TAG, "Could not handle the recorded logs", e) }
    }

    private val _live = MutableStateFlow<FeedbackRecorder.Live?>(null)
    /** 正在录的那次；页面和键盘菜单看。 */
    val live: StateFlow<FeedbackRecorder.Live?> = _live

    private val _recordings = MutableStateFlow<List<Recording>>(emptyList())
    /** 录下的日志，新的在前。 */
    val recordings: StateFlow<List<Recording>> = _recordings

    enum class Action { FINISH, SAVE_RECENT }

    /** 键盘菜单「录日志」要页面打开后做的事（结束手动录、存下刚才这段）；页面取走后清掉。 */
    @Volatile var pendingAction: Action? = null

    /** 主进程启动时调用（XimeApplication，FileLogger.init 之后）。 */
    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext ?: context
        appContext = app
        _live.value = FeedbackRecorder.live
        FeedbackRecorder.listener = { event ->
            _live.value = FeedbackRecorder.live
            if (event == "crash") inBackground { saveCrashMarkers(app) }
        }
        inBackground {
            expireAlways(app)
            saveCrashMarkers(app)
            checkExitReasons(app)
            prune(app)
            publish(app)
        }
    }

    // ---- 开始、结束 ----

    /** 返回 false：没开始（存储写满，记号写不下）。 */
    fun startManual(context: Context): Boolean = tryStart(context, Recording.Mode.MANUAL)

    fun startAlways(context: Context): Boolean = tryStart(context, Recording.Mode.ALWAYS)

    private fun tryStart(context: Context, mode: Recording.Mode): Boolean = try {
        start(context, mode); true
    } catch (e: java.io.IOException) {
        android.util.Log.e(TAG, "Could not start recording", e)
        false
    }

    private fun start(context: Context, mode: Recording.Mode) {
        init(context)
        val d = FeedbackRecorder.liveDir(context.filesDir).apply { mkdirs() }
        val l = FeedbackRecorder.Live(newId(), mode, System.currentTimeMillis())
        val tmp = File(d, FeedbackRecorder.MARKER + ".tmp")
        // 先写标记：存储写满写不进时，上一次的日志还在，半截的标记删掉。
        try { tmp.writeText(l.toJson()) } catch (e: java.io.IOException) { tmp.delete(); throw e }
        // 新的一次从空文件开始；一直记着时点了手动录，一直记着就关了（页面上说）。
        d.listFiles()?.filter { it.name.endsWith(".log") }?.forEach { it.delete() }
        if (!tmp.renameTo(File(d, FeedbackRecorder.MARKER))) {
            File(d, FeedbackRecorder.MARKER).delete(); tmp.renameTo(File(d, FeedbackRecorder.MARKER))
        }
        FeedbackRecorder.readMarker()
        _live.value = FeedbackRecorder.live
        prefs(context).edit().putLong("last_exit_check", l.startedAt).apply()
        // 第一次用时把「录日志」放进键盘菜单（只放一次，用户挪走、删掉的不再放回）。
        SettingsPreferences.placeNewPluginButtons(context, listOf(BUTTON_ID))
    }

    /** 手动录：结束并整理成一段。返回这段（什么都没录到时为 null）。在 IO 线程调用。 */
    @WorkerThread
    fun finishManual(context: Context): Recording? {
        val l = FeedbackRecorder.live?.takeIf { it.mode == Recording.Mode.MANUAL } ?: return null
        FeedbackRecorder.note("结束记录")
        stopLive(context)
        return collect(context, l, Recording.Mode.MANUAL, since = l.startedAt, crash = "", keepLive = false)
    }

    /** 一直记着：存下最近这段（接着记）。 */
    @WorkerThread
    fun saveRecent(context: Context, crash: String = ""): Recording? {
        val l = FeedbackRecorder.live?.takeIf { it.mode == Recording.Mode.ALWAYS } ?: return null
        FeedbackRecorder.note(if (crash.isEmpty()) "存下刚才这段" else "出错了，自动存一段：$crash")
        FeedbackRecorder.flushNow()
        Thread.sleep(300) // 等别的进程把队列写完
        val mode = if (crash.isEmpty()) Recording.Mode.ALWAYS else Recording.Mode.CRASH
        return collect(context, l, mode, since = maxOf(l.startedAt, System.currentTimeMillis() - RECENT_MS), crash = crash, keepLive = true)
    }

    /** 关掉「一直记着」（不存）。 */
    fun stopAlways(context: Context) {
        if (FeedbackRecorder.live?.mode != Recording.Mode.ALWAYS) return
        stopLive(context)
        inBackground { FeedbackRecorder.liveDir(context.filesDir).listFiles()?.filter { it.name.endsWith(".log") }?.forEach { it.delete() } }
    }

    private fun stopLive(context: Context) {
        File(FeedbackRecorder.liveDir(context.filesDir), FeedbackRecorder.MARKER).delete()
        FeedbackRecorder.readMarker()
        FeedbackRecorder.flushNow()
        _live.value = null
    }

    // ---- 整理成一段 ----

    @WorkerThread
    private fun collect(context: Context, l: FeedbackRecorder.Live, mode: Recording.Mode, since: Long, crash: String, keepLive: Boolean): Recording? {
        if (!keepLive) Thread.sleep(400) // 别的进程看到结束后写完、关文件
        val d = FeedbackRecorder.liveDir(context.filesDir)
        val logs = d.listFiles().orEmpty().filter { it.name.endsWith(".log") }
            .groupBy { it.name.removeSuffix(".log").removeSuffix(".old") }
            .toSortedMap(compareBy<String> { it != "main" }.thenBy { it })
            .map { (proc, files) ->
                val lines = files.sortedBy { if (it.name.endsWith(".old.log")) 0 else 1 }
                    .flatMap { f -> runCatching { f.readLines(Charsets.UTF_8) }.getOrDefault(emptyList()) }
                (if (proc == "main") "" else proc) to lines
            }
        val sinceStamp = stamp(since)
        var merged = LogMerge.merge(logs)
        if (keepLive) merged = merged.dropWhile { it.length >= 23 && it[4] == '-' && it.substring(0, 23) < sinceStamp }
        if (!keepLive) d.listFiles()?.filter { it.name.endsWith(".log") }?.forEach { it.delete() }
        val end = System.currentTimeMillis()
        val text = buildString {
            merged.forEach { append(it).append('\n') }
            exitReasons(context, since).takeIf { it.isNotEmpty() }?.let { append("\n===== 进程退出记录（系统给的）=====\n").append(it) }
            logcat(since).takeIf { it.isNotEmpty() }?.let { append("\n===== 系统日志（本应用，logcat）=====\n").append(it) }
        }
        if (merged.isEmpty() && text.isBlank()) return null
        val rec = Recording(l.id + if (keepLive) "s" + (end / 1000 % 100000) else "", mode, since, end,
            text.count { it == '\n' }, text.length.toLong(), crash = crash)
        val dir = recordingDir(context, rec.id).apply { mkdirs() }
        File(dir, "log.txt").writeText(text, Charsets.UTF_8)
        File(dir, "device.json").writeText(JSONObject()
            .put("device", pairs(FeedbackDevice.device(context)))
            .put("settings", pairs(FeedbackDevice.settings(context))).toString(), Charsets.UTF_8)
        File(dir, "meta.json").writeText(rec.toJson().toString(), Charsets.UTF_8)
        prune(context)
        publish(context)
        return rec
    }

    /** 本应用自己的 logcat（系统只给本应用的），每行都按调试级去掉文字。 */
    private fun logcat(since: Long): String = runCatching {
        val start = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(since))
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-T", start).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (out.length > LOGCAT_CHARS * 2) continue
                        out.append(LogRedactor.verbose(line)).append('\n')
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroy()
        reader.join(1000)
        if (out.length > LOGCAT_CHARS) out.substring(out.length - LOGCAT_CHARS).substringAfter('\n') else out.toString()
    }.getOrDefault("")

    /** 这段时间里本应用各进程怎么退出的（闪退、卡死、被系统杀）。Android 11 起才有。 */
    private fun exitReasons(context: Context, since: Long): String {
        if (!AndroidPlatform.processExitReasons) return ""
        return runCatching { describeExits(context, since) }.getOrDefault("")
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun describeExits(context: Context, since: Long): String {
        val am = context.getSystemService(ActivityManager::class.java) ?: return ""
        val infos = am.getHistoricalProcessExitReasons(context.packageName, 0, 20).filter { it.timestamp >= since }
        val now = System.currentTimeMillis()
        return buildString {
            for (info in infos.sortedBy { it.timestamp }) {
                // 原因的说法和启动时写进日志的那行（LastProcessExit）一样。
                append(stamp(info.timestamp)).append(" 进程 ").append(info.processName.substringAfter(':', "main")).append(' ')
                    .append(LastProcessExit.describe(info.reason, info.description?.let(LogRedactor::verbose), info.importance,
                        now - info.timestamp))
                    .append(" pss=").append(info.pss shr 10).append("MB\n")
                if (info.reason == ApplicationExitInfo.REASON_ANR) {
                    val trace = runCatching { info.traceInputStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    trace?.let { append(LogRedactor.verbose(it.take(ANR_TRACE_CHARS))).append('\n') }
                }
            }
        }
    }

    /** 一直记着时，上次之后有原生库闪退或卡死（Java 闪退走 crash- 记号）：存一段。 */
    private fun checkExitReasons(context: Context) {
        val l = FeedbackRecorder.live?.takeIf { it.mode == Recording.Mode.ALWAYS } ?: return
        if (!AndroidPlatform.processExitReasons) return
        val last = prefs(context).getLong("last_exit_check", l.startedAt)
        prefs(context).edit().putLong("last_exit_check", System.currentTimeMillis()).apply()
        val what = runCatching { nativeOrAnrSince(context, maxOf(last, l.startedAt)) }.getOrNull() ?: return
        saveRecent(context, what)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun nativeOrAnrSince(context: Context, since: Long): String? {
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val hit = am.getHistoricalProcessExitReasons(context.packageName, 0, 20).firstOrNull {
            it.timestamp > since && (it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == ApplicationExitInfo.REASON_ANR)
        } ?: return null
        val what = if (hit.reason == ApplicationExitInfo.REASON_ANR) "无响应（ANR）" else "原生代码崩溃"
        return "$what（进程 ${hit.processName.substringAfter(':', "main")}）"
    }

    private fun saveCrashMarkers(context: Context) {
        val d = FeedbackRecorder.liveDir(context.filesDir)
        val markers = d.listFiles().orEmpty().filter { it.name.startsWith(FeedbackRecorder.CRASH_PREFIX) }
        if (markers.isEmpty()) return
        val what = markers.mapNotNull { runCatching { it.readText().take(200) }.getOrNull() }.distinct().joinToString("；")
        markers.forEach { it.delete() }
        if (FeedbackRecorder.live?.mode == Recording.Mode.ALWAYS) saveRecent(context, what.ifEmpty { "闪退" })
    }

    private fun expireAlways(context: Context) {
        val l = FeedbackRecorder.live ?: return
        val age = System.currentTimeMillis() - l.startedAt
        if (l.mode == Recording.Mode.ALWAYS && age > FeedbackRecorder.MAX_ALWAYS_MS) stopAlways(context)
    }

    /** 页面打开时：一直记着满 3 天就关；有新的闪退记号就存。 */
    fun refresh(context: Context) {
        init(context)
        _live.value = FeedbackRecorder.live
        inBackground { expireAlways(context); saveCrashMarkers(context); checkExitReasons(context); publish(context) }
    }

    // ---- 存、删、看 ----

    fun recordingDir(context: Context, id: String): File = File(context.filesDir, "feedback/recordings/$id")

    fun readLog(context: Context, id: String): String =
        runCatching { File(recordingDir(context, id), "log.txt").readText(Charsets.UTF_8) }.getOrDefault("")

    fun remove(context: Context, ids: Set<String>) = inBackground {
        ids.filter { Recording.ID.matches(it) }.forEach { recordingDir(context, it).deleteRecursively() }
        publish(context)
    }

    private fun markUploaded(context: Context, ids: Collection<String>) {
        for (id in ids) {
            val meta = File(recordingDir(context, id), "meta.json")
            val rec = runCatching { Recording.fromJson(JSONObject(meta.readText())) }.getOrNull() ?: continue
            meta.writeText(rec.copy(uploaded = true).toJson().toString())
        }
        publish(context)
    }

    private fun load(context: Context): List<Recording> =
        File(context.filesDir, "feedback/recordings").listFiles().orEmpty().mapNotNull { dir ->
            runCatching { Recording.fromJson(JSONObject(File(dir, "meta.json").readText())) }.getOrNull()
        }.sortedByDescending { it.endedAt }

    private fun publish(context: Context) { _recordings.value = load(context) }

    private fun prune(context: Context) {
        val now = System.currentTimeMillis()
        var total = 0L
        load(context).forEachIndexed { i, r ->
            total += r.bytes
            val days = (now - r.endedAt) / 86_400_000L
            if (i >= MAX_KEPT || days > KEEP_DAYS || (r.uploaded && days > KEEP_UPLOADED_DAYS) || total > MAX_TOTAL_BYTES) {
                recordingDir(context, r.id).deleteRecursively()
            }
        }
        // 没有 meta 的残留目录（整理到一半断电）。
        File(context.filesDir, "feedback/recordings").listFiles().orEmpty()
            .filter { !File(it, "meta.json").isFile && now - it.lastModified() > 3_600_000L }
            .forEach { it.deleteRecursively() }
    }

    // ---- 填好的反馈 ----

    /** 照勾选的几段做一份反馈；机型和设置用最后一段录完时存的（没勾日志时现取）。 */
    @WorkerThread
    fun build(context: Context, code: String, problem: String, steps: String, ids: List<String>): FeedbackReport {
        val recs = load(context).filter { it.id in ids }.sortedBy { it.startedAt }
        val info = recs.lastOrNull()?.let { r ->
            runCatching { JSONObject(File(recordingDir(context, r.id), "device.json").readText()) }.getOrNull()
        }
        val device = info?.optJSONArray("device")?.let(::unpairs) ?: FeedbackDevice.device(context)
        val settings = info?.optJSONArray("settings")?.let(::unpairs) ?: FeedbackDevice.settings(context)
        val parts = recs.map { r -> FeedbackReport.Part(r.id, r.mode, r.startedAt, r.endedAt, r.crash, readLog(context, r.id)) }
        return FeedbackReport(code, problem.trim(), steps.trim(), device, settings, parts)
    }

    fun consented(context: Context): Boolean = prefs(context).getBoolean("consent", false)

    fun setConsented(context: Context) { prefs(context).edit().putBoolean("consent", true).apply() }

    /** 本机随机编号，只用来看出「这几份是同一个人发的」。和手写、词库、打错的句子的编号分开。 */
    fun writerId(context: Context): String {
        prefs(context).getString("writer", null)?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        prefs(context).edit().putString("writer", id).apply()
        return id
    }

    /** 上传，成功后把带上的几段标成「已上传」（7 天后自动删）。失败抛异常，页面提示改用分享。 */
    @WorkerThread
    fun upload(context: Context, report: FeedbackReport, appVersion: String) {
        check(consented(context)) { "还没同意" }
        val body = report.toUploadJson(writerId(context), appVersion, System.currentTimeMillis()).toByteArray(Charsets.UTF_8)
        ContribUpload.post(ContribUpload.gzip(body), "${FeedbackReport.FORMAT}/${FeedbackReport.VERSION}", writerId(context), appVersion)
        markUploaded(context, report.logs.map { it.id })
    }

    /** 上传不了时分享成一个文字文件；只留最新一份。 */
    fun writeShareFile(context: Context, report: FeedbackReport, appVersion: String): File {
        val dir = File(context.filesDir, "feedback_share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        return File(dir, "cyime_feedback_${report.code}.txt").apply {
            writeText(report.toShareText(appVersion, System.currentTimeMillis()), Charsets.UTF_8)
        }
    }

    // ---- 小工具 ----

    private fun pairs(list: List<Pair<String, String>>) = JSONArray().apply { list.forEach { (k, v) -> put(JSONArray().put(k).put(v)) } }

    private fun unpairs(a: JSONArray): List<Pair<String, String>> = (0 until a.length()).mapNotNull { i ->
        a.optJSONArray(i)?.let { it.optString(0) to it.optString(1) }
    }

    private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(ms))

    private fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
