package com.kingzcheung.xime.transcribe

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Binder
import com.kingzcheung.xime.platform.AndroidPlatform
import android.os.IBinder
import android.os.PowerManager
import android.app.Service
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.kingzcheung.xime.speech.AsrModelManager
import com.kingzcheung.xime.speech.RefineWindows
import com.kingzcheung.xime.speech.SecondPassGate
import com.kingzcheung.xime.speech.SenseVoiceCtc
import com.kingzcheung.xime.speech.SenseVoiceQnn
import com.kingzcheung.xime.speech.SherpaProvider
import com.kingzcheung.xime.speech.SherpaQwen3Recognizer
import com.kingzcheung.xime.speech.SpeechPlanner
import com.kingzcheung.xime.speech.SpeechScenario
import com.kingzcheung.xime.speech.ThirdPassGate
import com.kingzcheung.xime.speech.TranscribeArbiter
import com.kingzcheung.xime.speech.cleanSenseVoiceText
import com.kingzcheung.xime.util.FileLogger
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * 运行在 `:asr` 独立模型进程内的录音转文字服务：
 * - 文件导入：`MediaCodec` 16 kHz 流式解码分块 → 第一遍 `SenseVoice` 秒级出全文初稿（随即卸载）→ 第二遍 `Qwen3-ASR 0.6B` 逐段深度精修；
 * - 边录边转写：第一阶段 `Paraformer` 实时流式预览 → 第二阶段停顿处 `SenseVoice` 语句重认 → 停止录音后第三阶段 `Qwen3-ASR 0.6B` 深度精修；
 * - 优先级让路：检测到键盘语音听写忙碌（[TranscribeArbiter.keyboardBusy]）时，深度精修在当前分块边界立即卸载权重让路，空闲后自动续跑。
 *
 * 长会议（几十分钟以上）要求：
 * - 有任务时以前台服务运行（录音带麦克风类型），并持有部分唤醒锁：锁屏、切到别的应用后录音不被系统静音，精修不停；
 * - 麦克风也在本进程（前台服务所在进程）里采集，界面进程被回收不影响录音；
 * - 每个任务有自己的取消标记，新任务开始前先等旧任务退出，绝不让两个大模型同时在内存里；
 * - 被打断（进程被杀、被新任务抢先）的任务留在磁盘上，空闲时自动从已有进度续跑。
 */
class TranscribeEngineService : Service() {

    companion object {
        private const val TAG = "TranscribeEngine"

        const val ACTION_IMPORT_FILE = "com.kingzcheung.xime.transcribe.IMPORT_FILE"
        const val ACTION_START_RECORDING = "com.kingzcheung.xime.transcribe.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.kingzcheung.xime.transcribe.STOP_RECORDING"
        const val ACTION_CANCEL_TASK = "com.kingzcheung.xime.transcribe.CANCEL_TASK"
        const val ACTION_RESUME = "com.kingzcheung.xime.transcribe.RESUME"

        private const val CHANNEL = "transcribe"
        private const val NOTIFICATION_ID = 0x7c1b
        /** 唤醒锁兜底时长：一场会议加精修足够；到点自动放掉，不让一次卡死耗光电。 */
        private const val WAKE_LOCK_MS = 6 * 60 * 60_000L
        /** 同一服务生命周期里同一任务最多续跑几次，防止反复失败的任务死循环。 */
        private const val MAX_RESUMES_PER_TASK = 3
        /** 录音停下以后精修用 4 线程：电脑上实测比 3 线程快约 16%。 */
        private const val QWEN_THREADS = 4
        /** 调度表说这一段的语言不用千问：初稿就是结果。 */
        private const val PLAN_KEEPS_DRAFT = "plan_keeps_draft"
        /** 录音中精修只用 3 线程，给流式识别和初稿留出核心。 */
        private const val LIVE_QWEN_THREADS = 3
        private const val LIVE_REFINE_MIN_RAM = 6L * 1024 * 1024 * 1024
        private const val LIVE_MIN_WINDOW_MS = 12_000L
        private const val LIVE_MAX_WAIT_MS = 20_000L

        private val UNFINISHED_PHASES = setOf(
            TaskPhase.RECORDING,
            TaskPhase.DECODING,
            TaskPhase.DRAFTING,
            TaskPhase.REFINING,
            TaskPhase.PAUSED_BY_KEYBOARD,
        )

        internal fun isUnfinished(task: TranscribeTask): Boolean = task.phase in UNFINISHED_PHASES

        /** 界面打开时调用：磁盘上有没跑完的任务（比如进程被杀）就让服务接着跑；服务正忙时什么也不做。 */
        fun resumePending(context: Context) {
            if (TranscribeStore.listTasks(context).none(::isUnfinished)) return
            startEngine(context, Intent(context, TranscribeEngineService::class.java).setAction(ACTION_RESUME), foreground = true)
        }

        private fun startEngine(context: Context, intent: Intent, foreground: Boolean) {
            try {
                if (foreground) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
            } catch (e: Exception) {
                // 应用不在前台时系统不让开前台服务：退回普通启动，任务照常进行（只是没有锁屏保活）。
                FileLogger.w(TAG, "start engine (fg=$foreground) failed: ${e.message}")
                runCatching { context.startService(intent) }
            }
        }

        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SOURCE_URI = "source_uri"

        fun startFileImport(context: Context, uri: Uri, displayName: String): String {
            val id = newTaskId()
            val title = displayName.substringBeforeLast('.').ifBlank { "音视频转写 ${timestampTitle()}" }
            TranscribeStore.saveTask(
                context,
                TranscribeTask(
                    id = id,
                    title = title,
                    sourceKind = "file",
                    createdAt = System.currentTimeMillis(),
                    phase = TaskPhase.DECODING,
                ),
            )
            val intent = Intent(context, TranscribeEngineService::class.java).apply {
                action = ACTION_IMPORT_FILE
                putExtra(EXTRA_TASK_ID, id)
                putExtra(EXTRA_TITLE, title)
                if (uri.scheme == "content") {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    putExtra(EXTRA_SOURCE_URI, uri.toString())
                }
            }
            startEngine(context, intent, foreground = true)
            return id
        }

        fun startLiveRecording(context: Context): String {
            val id = newTaskId()
            val title = "现场录音 ${timestampTitle()}"
            val wavFile = TranscribeStore.audioFile(context, id)
            TranscribeStore.saveTask(
                context,
                TranscribeTask(
                    id = id,
                    title = title,
                    sourceKind = "record",
                    createdAt = System.currentTimeMillis(),
                    phase = TaskPhase.RECORDING,
                    audioFileName = wavFile.name,
                ),
            )
            // 麦克风在服务里打开：服务先以「麦克风」类型进前台，锁屏和切走后系统也不会把录音静音。
            val intent = Intent(context, TranscribeEngineService::class.java).apply {
                action = ACTION_START_RECORDING
                putExtra(EXTRA_TASK_ID, id)
                putExtra(EXTRA_TITLE, title)
            }
            startEngine(context, intent, foreground = true)
            return id
        }

        fun stopLiveRecording(context: Context, taskId: String) {
            val intent = Intent(context, TranscribeEngineService::class.java).apply {
                action = ACTION_STOP_RECORDING
                putExtra(EXTRA_TASK_ID, taskId)
            }
            startEngine(context, intent, foreground = false)
        }

        fun cancelTask(context: Context, taskId: String) {
            val intent = Intent(context, TranscribeEngineService::class.java).apply {
                action = ACTION_CANCEL_TASK
                putExtra(EXTRA_TASK_ID, taskId)
            }
            startEngine(context, intent, foreground = false)
        }

        private fun newTaskId(): String =
            SimpleDateFormat("yyyyMMdd_HHmmss_", Locale.ROOT).format(Date()) +
                UUID.randomUUID().toString().substring(0, 6)

        private fun timestampTitle(): String =
            SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date())
    }

    /** 一个任务自己的停止/取消标记：新任务不会把旧任务的标记清掉（以前共用一对标记，被抢先的旧任务会接着跑）。 */
    private class JobControl(val taskId: String, val recording: Boolean) {
        val cancel = AtomicBoolean(false)
        val stopRecording = AtomicBoolean(false)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var currentJob: Job? = null
    @Volatile private var active: JobControl? = null
    private val cancelledIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private val resumeCounts = HashMap<String, Int>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationTicker: Job? = null

    private val localBinder = Binder()

    override fun onBind(intent: Intent?): IBinder = localBinder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_IMPORT_FILE -> {
                goForeground(recording = active?.recording == true)
                val uri = intent.data
                    ?: intent.getStringExtra(EXTRA_SOURCE_URI)?.let(Uri::parse)
                    ?: return idleIfNothing()
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return idleIfNothing()
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "音视频转写"
                if (active?.recording == true) {
                    markFailed(taskId, "正在录音，录完再导入文件")
                    return START_NOT_STICKY
                }
                enqueueJob(taskId, recording = false) { ctl -> runFileImport(ctl, title, uri) }
            }
            ACTION_START_RECORDING -> {
                goForeground(recording = true)
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return idleIfNothing()
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "现场录音"
                if (active?.recording == true) {
                    markFailed(taskId, "已经在录音了")
                    return START_NOT_STICKY
                }
                if (!TranscribeMicRecorder.start(this, taskId)) {
                    markFailed(taskId, "麦克风初始化失败，请检查录音权限")
                    return idleIfNothing()
                }
                enqueueJob(taskId, recording = true) { ctl -> runLiveRecording(ctl, title) }
            }
            ACTION_STOP_RECORDING -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID)
                TranscribeMicRecorder.stop(taskId)
                val ctl = active
                if (ctl != null && (taskId == null || taskId == ctl.taskId)) {
                    ctl.stopRecording.set(true)
                } else if (ctl == null) {
                    // 录音中途进程被杀过：磁盘上还是「正在录音」，点停止时直接收尾并精修已录下的部分。
                    goForeground(recording = false)
                    onIdle()
                }
            }
            ACTION_CANCEL_TASK -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID)
                if (taskId != null) cancelledIds += taskId
                TranscribeMicRecorder.stop(taskId)
                val ctl = active
                if (ctl != null && (taskId == null || taskId == ctl.taskId)) {
                    ctl.cancel.set(true)
                    ctl.stopRecording.set(true)
                    currentJob?.cancel()
                } else if (ctl == null) {
                    onIdle()
                }
            }
            ACTION_RESUME -> {
                goForeground(recording = active?.recording == true)
                if (active == null) onIdle()
            }
        }
        return START_NOT_STICKY
    }

    private fun idleIfNothing(): Int {
        if (active == null) onIdle()
        return START_NOT_STICKY
    }

    private fun markFailed(taskId: String, message: String) {
        val existing = TranscribeStore.loadTask(this, taskId) ?: return
        TranscribeStore.saveTask(
            this,
            existing.copy(updatedAt = System.currentTimeMillis(), phase = TaskPhase.FAILED, errorMessage = message),
        )
    }

    private fun enqueueJob(taskId: String, recording: Boolean, block: suspend (JobControl) -> Unit) {
        // 抢先旧任务：只设旧任务自己的标记，再等它真正退出（正在跑的一段原生识别最多十几秒）才加载新模型。
        // 被抢先的任务进度已在磁盘上，空闲后由 onIdle 续跑。
        active?.let { it.cancel.set(true); it.stopRecording.set(true) }
        val previous = currentJob
        val ctl = JobControl(taskId, recording)
        active = ctl
        currentJob = scope.launch {
            previous?.cancelAndJoin()
            try {
                block(ctl)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                FileLogger.e(TAG, "task $taskId failed", e)
                markFailed(taskId, e.message ?: "转写失败")
            } finally {
                if (active === ctl) {
                    active = null
                    withContext(NonCancellable + Dispatchers.Main) { onIdle() }
                }
            }
        }
    }

    /** 没有任务在跑时：有被打断的任务就续跑，否则退出前台、放掉唤醒锁并停掉服务。 */
    private fun onIdle() {
        if (active != null) return
        val next = TranscribeStore.listTasks(this)
            .filter { isUnfinished(it) && it.id !in cancelledIds && (resumeCounts[it.id] ?: 0) < MAX_RESUMES_PER_TASK }
            .minByOrNull { it.createdAt }
        if (next != null) {
            resumeCounts[next.id] = (resumeCounts[next.id] ?: 0) + 1
            FileLogger.w(TAG, "resume unfinished task ${next.id} from ${next.phase}")
            goForeground(recording = false)
            enqueueJob(next.id, recording = false) { ctl -> resumeTask(ctl, next) }
            return
        }
        notificationTicker?.cancel()
        notificationTicker = null
        releaseWakeLock()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    // ── 前台服务、通知与唤醒锁 ──

    private fun goForeground(recording: Boolean) {
        val notification = buildNotification(active?.taskId?.let { TranscribeStore.loadTask(this, it) })
        val dataSync = if (AndroidPlatform.foregroundServiceType) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        val microphone = if (AndroidPlatform.foregroundServiceMicrophone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, if (recording) microphone or dataSync else dataSync)
        }.recoverCatching {
            // 没有录音权限或系统不让以麦克风类型进前台时，至少保住数据处理类型。
            FileLogger.w(TAG, "foreground (recording=$recording) refused: ${it.message}")
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, dataSync)
        }
        started.onFailure { FileLogger.w(TAG, "foreground refused: ${it.message}") }
        acquireWakeLock()
        if (notificationTicker?.isActive != true) {
            notificationTicker = scope.launch {
                val manager = getSystemService(NotificationManager::class.java)
                while (isActive) {
                    delay(2_000L)
                    val task = active?.taskId?.let { TranscribeStore.loadTask(this@TranscribeEngineService, it) }
                    runCatching { manager?.notify(NOTIFICATION_ID, buildNotification(task)) }
                }
            }
        }
    }

    private fun buildNotification(task: TranscribeTask?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager?.getNotificationChannel(CHANNEL) == null) { // minSdk 28 已有通知渠道
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL, "录音转文字", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "录音和转写进行中时显示，完成后自动消失"
                    setShowBadge(false)
                },
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, TranscribeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                task?.let { putExtra(TranscribeActivity.EXTRA_TASK_ID, it.id) }
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val (title, text) = notificationText(task)
        val total = task?.totalSegments ?: 0
        val done = when (task?.phase) {
            TaskPhase.REFINING, TaskPhase.PAUSED_BY_KEYBOARD -> task.refinedCount
            TaskPhase.DRAFTING -> task.completedDrafts
            else -> 0
        }
        val showProgress = total > 0 && (task?.phase == TaskPhase.REFINING || task?.phase == TaskPhase.DRAFTING)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.kingzcheung.xime.R.drawable.ic_caption_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .apply { if (showProgress) setProgress(total, done.coerceIn(0, total), false) }
            .build()
    }

    private fun notificationText(task: TranscribeTask?): Pair<String, String> {
        if (task == null) return "录音转文字" to "准备中"
        val minutes = task.durationMs / 60_000L
        val seconds = (task.durationMs / 1_000L) % 60L
        val length = String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        return when (task.phase) {
            TaskPhase.RECORDING -> "正在录音 $length" to "已转写 ${task.completedDrafts} 段，锁屏也会继续录"
            TaskPhase.DECODING -> "正在读取音频" to task.title
            TaskPhase.DRAFTING -> "正在生成初稿" to "${task.completedDrafts}/${task.totalSegments} 段 · ${task.title}"
            TaskPhase.REFINING -> "正在深度精修" to "${task.refinedCount}/${task.totalSegments} 段 · ${task.title}"
            TaskPhase.PAUSED_BY_KEYBOARD -> "精修暂停" to "键盘语音输入优先，用完自动继续"
            else -> "录音转文字" to task.title
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = runCatching {
            (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CyIME:transcribe")
                .apply { setReferenceCounted(false); acquire(WAKE_LOCK_MS) }
        }.onFailure { FileLogger.w(TAG, "no wake lock: ${it.message}") }.getOrNull()
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    /** Android 15 起数据处理类前台服务每天有时长上限；到点先停下当前任务（进度在磁盘上，下次打开续跑）。 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        FileLogger.w(TAG, "foreground time limit reached (type=$fgsType)")
        active?.let { it.cancel.set(true); it.stopRecording.set(true) }
        TranscribeMicRecorder.stop(null)
        currentJob?.cancel()
        active = null
        notificationTicker?.cancel()
        releaseWakeLock()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    // ── 续跑被打断的任务 ──

    private suspend fun resumeTask(ctl: JobControl, task: TranscribeTask) {
        val wavFile = TranscribeStore.audioFile(this, task.id)
        if (task.phase == TaskPhase.DECODING || !wavFile.isFile) {
            markFailed(task.id, "读取音频时被打断，请重新导入这个文件")
            return
        }
        val totalSamples = ((wavFile.length() - 44L) / 2L).coerceAtLeast(0L)
        val kept = task.segments.filter { it.stage != SegmentStage.STREAMING && it.endMs > it.startMs }
        val chunks = ArrayList<AudioChunk>()
        val segments = ArrayList<TranscribeSegment>()
        when {
            task.phase == TaskPhase.DRAFTING -> {
                // 文件导入在出初稿时被打断：同一份 WAV 重新切块（切法确定，块号与之前一致），缺的初稿补上。
                chunks += segmentWav(wavFile, 0L, totalSamples, firstIndex = 0)
                segments += kept.filter { s -> chunks.any { it.index == s.index } }
            }
            task.phase == TaskPhase.RECORDING -> {
                // 录音中途进程被杀：保留已出的段，把最后一段之后录下的音频切块补初稿。
                kept.forEach { chunks += AudioChunk(it.index, it.startMs * 16L, it.endMs * 16L) }
                segments += kept
                val tailStart = (kept.maxOfOrNull { it.endMs } ?: 0L) * 16L
                chunks += segmentWav(wavFile, tailStart, totalSamples, firstIndex = (kept.maxOfOrNull { it.index } ?: -1) + 1)
            }
            else -> {
                kept.forEach { chunks += AudioChunk(it.index, it.startMs * 16L, it.endMs * 16L) }
                segments += kept
            }
        }
        if (chunks.isEmpty()) {
            TranscribeStore.loadTask(this, task.id)?.let {
                TranscribeStore.saveTask(this, it.copy(phase = TaskPhase.COMPLETED, updatedAt = System.currentTimeMillis()))
            }
            return
        }
        val missing = chunks.filter { c -> segments.none { it.index == c.index } }
        val manager = AsrModelManager(this)
        val started = (TranscribeStore.loadTask(this, task.id) ?: return).copy(
            durationMs = totalSamples * 1_000L / TranscribeStore.SAMPLE_RATE,
            phase = if (missing.isEmpty()) TaskPhase.REFINING else TaskPhase.DRAFTING,
            totalSegments = chunks.size,
            segments = segments.sortedBy { it.index },
            updatedAt = System.currentTimeMillis(),
        )
        TranscribeStore.saveTask(this, started)
        if (missing.isNotEmpty()) {
            val senseDir = manager.senseVoiceDir()
            val sense = senseDir?.let(::createSenseVoice)
            try {
                for (chunk in missing) {
                    if (ctl.cancel.get()) return
                    val text = sense?.decode(TranscribeStore.readWavSlice(wavFile, chunk.startSample, chunk.endSample)).orEmpty()
                    segments += TranscribeSegment(
                        index = chunk.index,
                        startMs = chunk.startMs,
                        endMs = chunk.endMs,
                        text = text,
                        draftText = text,
                        stage = SegmentStage.DRAFT,
                        modelBadge = if (sense != null) "SenseVoice" else "等待精修",
                    )
                    val latest = TranscribeStore.loadTask(this, task.id) ?: return
                    TranscribeStore.saveTask(
                        this,
                        latest.copy(
                            completedDrafts = segments.size,
                            segments = segments.sortedBy { it.index },
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            } finally {
                runCatching { sense?.close() }
            }
        }
        val qwenDir = manager.qwen3Dir()
        if (qwenDir != null && !ctl.cancel.get()) {
            refineTaskWithQwen3(ctl, wavFile, chunks.sortedBy { it.index }, qwenDir)
        } else if (!ctl.cancel.get()) {
            TranscribeStore.loadTask(this, task.id)?.let {
                TranscribeStore.saveTask(this, it.copy(phase = TaskPhase.COMPLETED, updatedAt = System.currentTimeMillis()))
            }
        }
    }

    /** 把 WAV 的 `[from, to)` 按与文件导入相同的停顿规则切块；块号从 [firstIndex] 起连续编号。 */
    private fun segmentWav(wavFile: File, from: Long, to: Long, firstIndex: Int): List<AudioChunk> {
        if (to - from < TranscribeStore.SAMPLE_RATE / 2) return emptyList()
        val segmenter = AudioFileDecoder.StreamingChunkSegmenter()
        var pos = from
        while (pos < to) {
            val end = minOf(to, pos + TranscribeStore.SAMPLE_RATE * 10L)
            segmenter.accept(TranscribeStore.readWavSlice(wavFile, pos, end))
            pos = end
        }
        return segmenter.finish(to - from).map {
            AudioChunk(firstIndex + it.index, from + it.startSample, from + it.endSample)
        }
    }

    private suspend fun runFileImport(ctl: JobControl, title: String, uri: Uri) {
        val taskId = ctl.taskId
        val manager = AsrModelManager(this)
        val senseDir = manager.senseVoiceDir()
        val qwenDir = manager.qwen3Dir()
        require(senseDir != null || qwenDir != null) {
            "请先在「语音转文本」中下载 SenseVoice 或 Qwen3-ASR 0.6B 模型"
        }

        val wavFile = TranscribeStore.audioFile(this, taskId)
        val decoded = AudioFileDecoder.decodeToWavAndChunk(
            context = this,
            uri = uri,
            targetWav = wavFile,
            isCancelled = { ctl.cancel.get() },
        )
        if (ctl.cancel.get()) return
        if (decoded.chunks.isEmpty() || decoded.totalSamples <= 0L) {
            TranscribeStore.saveTask(
                this,
                TranscribeTask(
                    id = taskId,
                    title = title,
                    sourceKind = "file",
                    createdAt = System.currentTimeMillis(),
                    durationMs = decoded.durationMs,
                    phase = TaskPhase.COMPLETED,
                    audioFileName = wavFile.name,
                    errorMessage = "未在音轨中检测到有效人声",
                ),
            )
            return
        }

        val segments = ArrayList<TranscribeSegment>(decoded.chunks.size)
        var task = TranscribeStore.loadTask(this, taskId) ?: TranscribeTask(
            id = taskId,
            title = title,
            sourceKind = "file",
            createdAt = System.currentTimeMillis(),
        )
        task = task.copy(
            durationMs = decoded.durationMs,
            phase = if (senseDir != null) TaskPhase.DRAFTING else TaskPhase.REFINING,
            totalSegments = decoded.chunks.size,
            audioFileName = wavFile.name,
            updatedAt = System.currentTimeMillis(),
        )
        TranscribeStore.saveTask(this, task)

        // 第一遍：SenseVoice 快速生成完整初稿（RTF ~0.04；高通 NPU 就绪时走 Hexagon HTP），跑完立刻释放，不与 Qwen3-ASR 同时占内存
        if (senseDir != null) {
            val senseRecognizer = createSenseVoice(senseDir)
            try {
                for (chunk in decoded.chunks) {
                    if (ctl.cancel.get()) return
                    val pcm = TranscribeStore.readWavSlice(wavFile, chunk.startSample, chunk.endSample)
                    val text = senseRecognizer.decode(pcm)
                    segments += TranscribeSegment(
                        index = chunk.index,
                        startMs = chunk.startMs,
                        endMs = chunk.endMs,
                        text = text,
                        draftText = text,
                        stage = SegmentStage.DRAFT,
                        modelBadge = "SenseVoice",
                    )
                    task = TranscribeStore.saveTaskPreservingEdits(
                        this,
                        task.copy(
                            completedDrafts = segments.size,
                            segments = segments.toList(),
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            } finally {
                runCatching { senseRecognizer.close() }
            }
        } else {
            decoded.chunks.forEach { chunk ->
                segments += TranscribeSegment(
                    index = chunk.index,
                    startMs = chunk.startMs,
                    endMs = chunk.endMs,
                    text = "",
                    draftText = "",
                    stage = SegmentStage.DRAFT,
                    modelBadge = "等待精修",
                )
            }
            // 没有 SenseVoice 时也要先把占位段落盘，否则精修找不到段、整篇结果是空的。
            task = TranscribeStore.saveTaskPreservingEdits(
                this,
                task.copy(segments = segments.toList(), updatedAt = System.currentTimeMillis()),
            )
        }

        // 第二遍：Qwen3-ASR 0.6B INT8 逐块深度精修（若已下载）
        val latestQwenDir = manager.qwen3Dir()
        if (latestQwenDir != null && !ctl.cancel.get()) {
            refineTaskWithQwen3(ctl, wavFile, decoded.chunks, latestQwenDir)
        } else {
            if (ctl.cancel.get()) return
            val latest = TranscribeStore.loadTask(this, taskId) ?: return
            TranscribeStore.saveTask(
                this,
                latest.copy(
                    phase = TaskPhase.COMPLETED,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun runLiveRecording(ctl: JobControl, title: String) {
        val taskId = ctl.taskId
        val manager = AsrModelManager(this)
        val paraDir = manager.paraformerDir()
        val senseDir = manager.senseVoiceDir()
        val qwenDir = manager.qwen3Dir()
        require(paraDir != null || senseDir != null || qwenDir != null) {
            "请先下载本地语音模型（Paraformer / SenseVoice / Qwen3-ASR）"
        }

        val wavFile = TranscribeStore.audioFile(this, taskId)
        var waitTicks = 0
        while (!wavFile.isFile && !ctl.stopRecording.get() && !ctl.cancel.get() && waitTicks < 50) {
            delay(40L)
            waitTicks++
        }
        require(wavFile.isFile) { "录音文件未创建，请检查麦克风权限" }

        val online = paraDir?.let(::createParaformer)
        val sense = senseDir?.let(::createSenseVoice)
        val secondGate = SecondPassGate.forContext(this)
        val recordedChunks = ArrayList<AudioChunk>()
        val committedSegments = ArrayList<TranscribeSegment>()
        var totalReadSamples = 0L
        val recordedSamples = AtomicLong(0L)
        // 内存够的设备上，边录边精修已出初稿的段：会议结束时只剩最后一小截要等。
        val liveRefiner = if (qwenDir != null && liveRefineAllowed()) {
            LiveRefiner(qwenDir, wavFile, committedSegments, recordedSamples)
        } else null

        try {
            RandomAccessFile(wavFile, "r").use { raf ->
                var fileByteOffset = 44L // 跳过 44 字节 WAV 文件头
                var onlineStream = online?.createStream()
                val utteranceSamples = FloatBufferList()
                var utteranceStartSample = 0L
                var silenceFrames = 0
                var speechSeenInUtterance = false
                var lastPartialSaveAt = 0L
                val byteBuf = ByteArray(3200) // 100 ms = 1600 samples * 2 bytes

                fun commitCurrentUtterance(endSample: Long) {
                    val rawSamples = utteranceSamples.toFloatArray()
                    val curStream = onlineStream
                    val streamingText = if (online != null && curStream != null) {
                        runCatching {
                            curStream.setOption("is_final", "1")
                            curStream.inputFinished()
                            while (online.isReady(curStream)) online.decode(curStream)
                            online.getResult(curStream).text.trim()
                        }.getOrDefault("")
                    } else ""
                    runCatching { curStream?.release() }
                    onlineStream = online?.createStream()

                    val stage2Text = if (sense != null && rawSamples.size >= 2_400) {
                        val sv = sense.decode(rawSamples)
                        if (streamingText.isNotBlank() && sv.isNotBlank()) {
                            secondGate.merge(streamingText, sv)
                        } else sv.ifBlank { streamingText }
                    } else streamingText

                    if (stage2Text.isNotBlank()) synchronized(committedSegments) {
                        val idx = committedSegments.size
                        recordedChunks += AudioChunk(idx, utteranceStartSample, endSample)
                        committedSegments += TranscribeSegment(
                            index = idx,
                            startMs = utteranceStartSample * 1_000L / TranscribeStore.SAMPLE_RATE,
                            endMs = endSample * 1_000L / TranscribeStore.SAMPLE_RATE,
                            text = stage2Text,
                            draftText = stage2Text,
                            stage = SegmentStage.DRAFT,
                            modelBadge = if (sense != null) "SenseVoice" else "Paraformer",
                        )
                    }
                    utteranceSamples.clear()
                    utteranceStartSample = endSample
                    silenceFrames = 0
                    speechSeenInUtterance = false
                }

                while (!ctl.cancel.get() && currentCoroutineContext().isActive) {
                    val availBytes = (raf.length() - fileByteOffset).toInt()
                    val evenBytes = (availBytes.coerceAtMost(byteBuf.size) / 2) * 2
                    if (evenBytes <= 0) {
                        if (ctl.stopRecording.get()) break
                        delay(45L)
                        continue
                    }
                    raf.seek(fileByteOffset)
                    val readBytes = raf.read(byteBuf, 0, evenBytes)
                    if (readBytes <= 1) {
                        if (ctl.stopRecording.get()) break
                        delay(45L)
                        continue
                    }
                    val actualEven = (readBytes / 2) * 2
                    fileByteOffset += actualEven
                    val sampleCount = actualEven / 2
                    totalReadSamples += sampleCount
                    recordedSamples.set(totalReadSamples)
                    val bb = ByteBuffer.wrap(byteBuf, 0, actualEven).order(ByteOrder.LITTLE_ENDIAN)
                    val floats = FloatArray(sampleCount) { bb.short / 32768f }
                    utteranceSamples.add(floats)

                    var sumSq = 0.0
                    for (v in floats) sumSq += v * v
                    val rms = sqrt(sumSq / sampleCount).toFloat()
                    if (rms > 0.010f) {
                        speechSeenInUtterance = true
                        silenceFrames = 0
                    } else if (speechSeenInUtterance) {
                        silenceFrames++
                    }

                    var livePreview = ""
                    val activeStream = onlineStream
                    if (online != null && activeStream != null) {
                        activeStream.acceptWaveform(floats, TranscribeStore.SAMPLE_RATE)
                        while (online.isReady(activeStream)) online.decode(activeStream)
                        livePreview = online.getResult(activeStream).text.trim()
                    }

                    val now = System.currentTimeMillis()
                    val uttLen = totalReadSamples - utteranceStartSample
                    val shouldFinalizeUtterance =
                        (speechSeenInUtterance && silenceFrames >= 8 && uttLen >= TranscribeStore.SAMPLE_RATE * 2L) ||
                            uttLen >= TranscribeStore.SAMPLE_RATE * 18L

                    if (shouldFinalizeUtterance) {
                        commitCurrentUtterance(totalReadSamples)
                        saveLiveSnapshot(taskId, title, wavFile.name, totalReadSamples, committedSegments, null)
                        lastPartialSaveAt = now
                    } else if (now - lastPartialSaveAt >= 260L) {
                        val previewSeg = if (livePreview.isNotBlank()) {
                            TranscribeSegment(
                                index = committedSegments.size,
                                startMs = utteranceStartSample * 1_000L / TranscribeStore.SAMPLE_RATE,
                                endMs = totalReadSamples * 1_000L / TranscribeStore.SAMPLE_RATE,
                                text = livePreview,
                                draftText = livePreview,
                                stage = SegmentStage.STREAMING,
                                modelBadge = "Paraformer",
                            )
                        } else null
                        saveLiveSnapshot(taskId, title, wavFile.name, totalReadSamples, committedSegments, previewSeg)
                        lastPartialSaveAt = now
                    }
                }

                if (ctl.cancel.get()) return
                if ((speechSeenInUtterance || utteranceSamples.size >= 4_000) && utteranceSamples.size > 1_600) {
                    commitCurrentUtterance(totalReadSamples)
                }
                runCatching { onlineStream?.release() }
                // 录音中正在精修的那个窗口跑完、结果写进段落，再落盘；剩下的交给下面的第三阶段。
                liveRefiner?.finish()
                saveLiveSnapshot(
                    taskId = taskId,
                    title = title,
                    audioFileName = wavFile.name,
                    totalSamples = totalReadSamples,
                    committed = committedSegments,
                    preview = null,
                    phase = if (manager.qwen3Dir() != null && recordedChunks.isNotEmpty()) TaskPhase.REFINING else TaskPhase.COMPLETED,
                )
            }
        } finally {
            liveRefiner?.abort()
            runCatching { online?.release() }
            runCatching { sense?.close() }
        }

        // 第三阶段：录音停止并释放流式/初稿模型后，用 Qwen3-ASR 0.6B 串行深度精修各段
        val latestQwenDir = manager.qwen3Dir()
        if (latestQwenDir != null && recordedChunks.isNotEmpty() && !ctl.cancel.get()) {
            refineTaskWithQwen3(ctl, wavFile, recordedChunks, latestQwenDir)
        }
    }

    private fun saveLiveSnapshot(
        taskId: String,
        title: String,
        audioFileName: String,
        totalSamples: Long,
        committed: List<TranscribeSegment>,
        preview: TranscribeSegment?,
        phase: TaskPhase = TaskPhase.RECORDING,
    ) {
        val prev = TranscribeStore.loadTask(this, taskId)
        val committedNow = synchronized(committed) { committed.toList() }
        val mergedSegments = buildList {
            committedNow.forEach { seg ->
                val edited = prev?.segments?.firstOrNull { it.index == seg.index && it.stage == SegmentStage.EDITED }
                add(edited ?: seg)
            }
            if (preview != null) add(preview)
        }
        TranscribeStore.saveTaskPreservingEdits(
            this,
            TranscribeTask(
                id = taskId,
                title = prev?.title ?: title,
                sourceKind = "record",
                createdAt = prev?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
                durationMs = totalSamples * 1_000L / TranscribeStore.SAMPLE_RATE,
                phase = phase,
                completedDrafts = committedNow.size,
                refinedCount = committedNow.count { it.stage == SegmentStage.REFINED },
                totalSegments = mergedSegments.size,
                audioFileName = audioFileName,
                segments = mergedSegments,
            ),
        )
    }

    /** 边录边精修只在内存够的设备上开：录音时流式、初稿和 Qwen 三个模型同时在内存里（Qwen 约 1 GB）。 */
    private fun liveRefineAllowed(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        if (am.isLowRamDevice) return false
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return info.totalMem >= LIVE_REFINE_MIN_RAM
    }

    /** 机身已经很热（SEVERE 及以上）时暂停精修，凉下来再继续，录音本身不受影响。 */
    private fun tooHotForRefine(): Boolean {
        if (!AndroidPlatform.thermalStatus) return false
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }

    /**
     * 录音进行中，在后台把已出初稿（SenseVoice）的段按窗口送 Qwen 精修，结果直接改写 [segments] 里的段，
     * 由录音循环随下一次快照落盘。积压不到 12 秒、且最早那段刚录完不久时先等一等，凑够上下文再送。
     */
    private inner class LiveRefiner(
        private val qwenDir: File,
        private val wavFile: File,
        private val segments: ArrayList<TranscribeSegment>,
        private val recordedSamples: AtomicLong,
    ) {
        private val finishing = AtomicBoolean(false)
        private val job: Job = scope.launch { run() }

        private suspend fun run() {
            val gate = ThirdPassGate.forContext(this@TranscribeEngineService)
            val hotwords = SherpaQwen3Recognizer.defaultHotwords(this@TranscribeEngineService)
            var qwen: SherpaQwen3Recognizer? = null
            try {
                while (currentCoroutineContext().isActive && !finishing.get()) {
                    if (TranscribeArbiter.keyboardBusy.value || tooHotForRefine()) {
                        qwen?.close()
                        qwen = null
                        delay(2_000L)
                        continue
                    }
                    val window = pickWindow()
                    if (window.isEmpty()) {
                        delay(500L)
                        continue
                    }
                    val q = qwen ?: SherpaQwen3Recognizer(
                        qwenDir,
                        hotwords = hotwords,
                        numThreads = LIVE_QWEN_THREADS,
                        context = this@TranscribeEngineService,
                    ).also { qwen = it }
                    val rate = TranscribeStore.SAMPLE_RATE.toLong()
                    val chunks = window.map { AudioChunk(it.index, it.startMs * rate / 1_000L, it.endMs * rate / 1_000L) }
                    val decisions = refineWindow(q, gate, wavFile, chunks, window.map { it.text })
                    synchronized(segments) {
                        window.forEachIndexed { k, seg ->
                            val at = segments.indexOfFirst { it.index == seg.index }
                            if (at >= 0 && segments[at].stage == SegmentStage.DRAFT) segments[at] = applyDecision(segments[at], decisions[k])
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                FileLogger.e("TranscribeEngine", "录音中精修失败，留给录音结束后再精修", e)
            } finally {
                runCatching { qwen?.close() }
            }
        }

        private fun pickWindow(): List<TranscribeSegment> {
            val pending = synchronized(segments) {
                segments.dropWhile { it.stage != SegmentStage.DRAFT }.takeWhile { it.stage == SegmentStage.DRAFT }
            }
            if (pending.isEmpty()) return emptyList()
            val window = RefineWindows.group(pending, { it.endMs - it.startMs }).first()
            val windowMs = window.sumOf { it.endMs - it.startMs }
            val nowMs = recordedSamples.get() * 1_000L / TranscribeStore.SAMPLE_RATE
            val waitedMs = nowMs - window.first().endMs
            return if (windowMs >= LIVE_MIN_WINDOW_MS || window.size < pending.size || waitedMs >= LIVE_MAX_WAIT_MS) window else emptyList()
        }

        /** 录音停了：手上这个窗口跑完、写回再返回，不再接新的（剩下的交给录音结束后的精修）。 */
        suspend fun finish() {
            finishing.set(true)
            job.join()
        }

        suspend fun abort() {
            finishing.set(true)
            job.cancelAndJoin()
        }
    }

    private suspend fun refineTaskWithQwen3(
        ctl: JobControl,
        wavFile: File,
        chunks: List<AudioChunk>,
        qwenDir: File,
    ) {
        val gate = ThirdPassGate.forContext(this)
        val hotwords = SherpaQwen3Recognizer.defaultHotwords(this)
        val taskId = ctl.taskId
        var qwen: SherpaQwen3Recognizer? = null
        var refinedDone = 0

        try {
            val initial = TranscribeStore.loadTask(this, taskId) ?: return
            TranscribeStore.saveTask(
                this,
                initial.copy(
                    phase = TaskPhase.REFINING,
                    totalSegments = chunks.size,
                    updatedAt = System.currentTimeMillis(),
                ),
            )

            var pos = 0
            while (pos < chunks.size) {
                if (ctl.cancel.get()) return

                // 若键盘听写正忙，立即释放 838 MB 的 Qwen3-ASR 权重并挂起等待
                if (TranscribeArbiter.keyboardBusy.value) {
                    qwen?.close()
                    qwen = null
                    TranscribeStore.loadTask(this, taskId)?.let { cur ->
                        TranscribeStore.saveTask(
                            this,
                            cur.copy(phase = TaskPhase.PAUSED_BY_KEYBOARD, updatedAt = System.currentTimeMillis()),
                        )
                    }
                    TranscribeArbiter.awaitKeyboardIdle()
                    if (ctl.cancel.get()) return
                    TranscribeStore.loadTask(this, taskId)?.let { cur ->
                        TranscribeStore.saveTask(
                            this,
                            cur.copy(phase = TaskPhase.REFINING, updatedAt = System.currentTimeMillis()),
                        )
                    }
                }

                val currentTask = TranscribeStore.loadTask(this, taskId) ?: return
                val byIndex = currentTask.segments.associateBy { it.index }
                // 用户改过的段不动；续跑时（或录音中已经精修过的）段也不重跑。
                fun done(c: AudioChunk) = byIndex[c.index]?.stage.let { it == SegmentStage.EDITED || it == SegmentStage.REFINED }
                while (pos < chunks.size && done(chunks[pos])) {
                    refinedDone++
                    pos++
                }
                if (pos >= chunks.size) break
                // 相邻几段未精修的合成一个不超过 20 秒的窗口，一次送 Qwen。
                val window = ArrayList<AudioChunk>()
                var windowMs = 0L
                while (pos < chunks.size && !done(chunks[pos])) {
                    val c = chunks[pos]
                    val d = c.endMs - c.startMs
                    if (window.isNotEmpty() && windowMs + d > RefineWindows.MAX_WINDOW_MS) break
                    window += c
                    windowMs += d
                    pos++
                }

                val activeQwen = qwen ?: SherpaQwen3Recognizer(
                    qwenDir,
                    hotwords = hotwords,
                    numThreads = QWEN_THREADS,
                    context = this,
                ).also { qwen = it }
                val decisions = refineWindow(activeQwen, gate, wavFile, window, window.map { byIndex[it.index]?.text.orEmpty() })
                refinedDone += window.size

                // 重新读取最新磁盘状态，绝不覆盖精修期间用户刚刚手改过的段落
                val latestTask = TranscribeStore.loadTask(this, taskId) ?: return
                val updatedSegments = latestTask.segments.map { seg ->
                    val k = window.indexOfFirst { it.index == seg.index }
                    if (k >= 0 && seg.stage != SegmentStage.EDITED) applyDecision(seg, decisions[k]) else seg
                }
                TranscribeStore.saveTask(
                    this,
                    latestTask.copy(
                        phase = TaskPhase.REFINING,
                        refinedCount = refinedDone,
                        totalSegments = chunks.size,
                        segments = updatedSegments,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }

            val doneTask = TranscribeStore.loadTask(this, taskId) ?: return
            TranscribeStore.saveTask(
                this,
                doneTask.copy(
                    phase = TaskPhase.COMPLETED,
                    refinedCount = refinedDone,
                    totalSegments = chunks.size,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        } finally {
            runCatching { qwen?.close() }
        }
    }

    /**
     * 一个窗口（相邻几段）送 Qwen 一次，结果按各段初稿切回去，各段分别过把关器。
     * 某段被把关器拒收时，它两边的段也退回初稿：切分只靠对齐，拒收段的字可能被划到了邻段，避免同一句话出现两遍。
     */
    private fun refineWindow(
        qwen: SherpaQwen3Recognizer,
        gate: ThirdPassGate,
        wavFile: File,
        window: List<AudioChunk>,
        drafts: List<String>,
    ): List<ThirdPassGate.Decision> {
        // 这一窗说的语言（按整窗的字看）查调度表：表里没选千问（日语实测千问比 SenseVoice 差、还会编词；没测过的语言）
        // 就留初稿，不送千问（speech-arch-1214）。
        val language = SpeechPlanner.spoken("auto", SpeechPlanner.languageOf(drafts))
        if (!AsrModelManager(this).refinesWith("qwen3", SpeechScenario.FILE, language))
            return drafts.map { ThirdPassGate.Decision(it.trim(), upgraded = false, rejectReason = PLAN_KEEPS_DRAFT) }
        val gap = FloatArray((TranscribeStore.SAMPLE_RATE * RefineWindows.GAP_MS / 1_000L).toInt())
        val parts = window.map { TranscribeStore.readWavSlice(wavFile, it.startSample, it.endSample) }
        val pcm = if (parts.size == 1) parts[0] else {
            val out = FloatArray(parts.sumOf { it.size } + gap.size * (parts.size - 1))
            var at = 0
            parts.forEachIndexed { i, p ->
                if (i > 0) at += gap.size
                p.copyInto(out, at)
                at += p.size
            }
            out
        }
        val raw = qwen.decode(pcm) // decode 已截掉结束符并清理
        if (ThirdPassGate.windowLost(drafts, raw))
            return drafts.map { ThirdPassGate.Decision(it.trim(), upgraded = false, rejectReason = "window_truncated") }
        val pieces = RefineWindows.splitByDrafts(drafts, raw)
        val decisions = drafts.indices.map { gate.refine(drafts[it], pieces[it]) }.toMutableList()
        val rejected = decisions.indices.filter { i ->
            decisions[i].rejectReason == "empty" || decisions[i].rejectReason == "repetition" || decisions[i].rejectReason == "truncated"
        }
        if (decisions.size > 1) {
            for (i in rejected) {
                for (j in listOf(i - 1, i + 1)) {
                    if (j in decisions.indices && decisions[j].upgraded) {
                        decisions[j] = ThirdPassGate.Decision(drafts[j].trim(), upgraded = false, rejectReason = "neighbor_rejected")
                    }
                }
            }
        }
        return decisions
    }

    private fun applyDecision(seg: TranscribeSegment, decision: ThirdPassGate.Decision): TranscribeSegment =
        seg.copy(
            text = decision.text,
            stage = SegmentStage.REFINED,
            modelBadge = when {
                decision.upgraded -> "Qwen3-ASR 0.6B"
                decision.rejectReason == PLAN_KEEPS_DRAFT -> seg.modelBadge
                else -> "SenseVoice+Qwen3校验"
            },
        )

    private interface SenseVoiceDraftRunner : java.io.Closeable {
        fun decode(samples: FloatArray): String
    }

    private fun createSenseVoice(dir: File): SenseVoiceDraftRunner {
        if (SenseVoiceQnn.isCandidate(this, dir)) {
            val ctc = runCatching { SenseVoiceCtc(dir, threads = 2, context = this, language = "auto") }.getOrNull()
            if (ctc != null) {
                return object : SenseVoiceDraftRunner {
                    override fun decode(samples: FloatArray): String {
                        if (samples.isEmpty()) return ""
                        val padded = if (samples.size < 4_000) samples.copyOf(4_000) else samples
                        val r = ctc.run(padded)
                        val ids = ArrayList<Int>()
                        var prev = -1
                        for (f in r.frames) {
                            val id = f.ids[0]
                            if (id != prev && id != SenseVoiceCtc.BLANK) ids.add(id)
                            prev = id
                        }
                        return cleanSenseVoiceText(ctc.text(ids.toIntArray()), r.lang, keepMarks = true).trim()
                    }
                    override fun close() = ctc.close()
                }
            }
        }
        val recognizer = OfflineRecognizer(
            config = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = File(dir, "model.int8.onnx").absolutePath,
                        language = "auto",
                        useInverseTextNormalization = true,
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = 2,
                    provider = SherpaProvider.cpuNoSpin(this),
                ),
            ),
        )
        return object : SenseVoiceDraftRunner {
            override fun decode(samples: FloatArray): String {
                if (samples.isEmpty()) return ""
                val padded = if (samples.size < 4_000) samples.copyOf(4_000) else samples
                val stream = recognizer.createStream()
                return try {
                    stream.acceptWaveform(padded, TranscribeStore.SAMPLE_RATE)
                    recognizer.decode(stream)
                    val r = recognizer.getResult(stream)
                    cleanSenseVoiceText(r.text, r.lang, keepMarks = true).trim()
                } finally {
                    stream.release()
                }
            }
            override fun close() = recognizer.release()
        }
    }

    private fun createParaformer(dir: File): OnlineRecognizer = OnlineRecognizer(
        config = OnlineRecognizerConfig(
            modelConfig = OnlineModelConfig(
                paraformer = OnlineParaformerModelConfig(
                    encoder = File(dir, "encoder.int8.onnx").absolutePath,
                    decoder = File(dir, "decoder.int8.onnx").absolutePath,
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = 1,
                provider = SherpaProvider.cpuNoSpin(this),
            ),
            enableEndpoint = false,
        ),
    )

    private class FloatBufferList {
        private var buf = FloatArray(TranscribeStore.SAMPLE_RATE * 4)
        var size = 0
            private set

        fun add(chunk: FloatArray) {
            if (size + chunk.size > buf.size) {
                var nextCap = buf.size * 2
                while (nextCap < size + chunk.size) nextCap *= 2
                buf = buf.copyOf(nextCap)
            }
            System.arraycopy(chunk, 0, buf, size, chunk.size)
            size += chunk.size
        }

        fun toFloatArray(): FloatArray = buf.copyOf(size)

        fun clear() {
            size = 0
        }
    }

    override fun onDestroy() {
        active?.let { it.cancel.set(true); it.stopRecording.set(true) }
        TranscribeMicRecorder.stop(null)
        notificationTicker?.cancel()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }
}
