package com.kingzcheung.xime.transcribe

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 在前台 UI 进程（[TranscribeActivity]）中采集 16 kHz 单声道麦克风音频并实时写入任务 WAV 文件：
 * 1. Android 14+ 严格要求由拥有前台可见窗口的进程持有 [AudioRecord]，避免后台 `:asr` 服务进程被静音或回收；
 * 2. 点击「开始录音」后 10 ms 内即可落盘首帧音频，不因 `:asr` 首次加载 ONNX 模型丢失开头语音；
 * 3. `:asr` 进程中的 [TranscribeEngineService] 流式尾随读取同一 WAV 文件完成三阶段识别与深度精修。
 */
internal object TranscribeMicRecorder {
    private const val TAG = "TranscribeMicRecorder"

    private val running = AtomicBoolean(false)
    @Volatile private var activeTaskId: String? = null
    @Volatile private var workerThread: Thread? = null

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(context: Context, taskId: String): Boolean {
        stopInternal()
        val wavFile: File = TranscribeStore.audioFile(context, taskId)
        val minBuf = AudioRecord.getMinBufferSize(
            TranscribeStore.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(TranscribeStore.SAMPLE_RATE)

        val record = createAudioRecord(minBuf * 2)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record?.release() }
            FileLogger.e(TAG, "AudioRecord init failed for task=$taskId")
            return false
        }

        val writer = try {
            TranscribeStore.Wav16kWriter(wavFile)
        } catch (e: Throwable) {
            runCatching { record.release() }
            FileLogger.e(TAG, "Wav16kWriter open failed for task=$taskId", e)
            return false
        }

        try {
            record.startRecording()
        } catch (e: Throwable) {
            runCatching { writer.close() }
            runCatching { record.release() }
            FileLogger.e(TAG, "AudioRecord startRecording failed for task=$taskId", e)
            return false
        }

        activeTaskId = taskId
        running.set(true)
        val thread = Thread({
            val buf = ShortArray(1600) // 100 ms @ 16 kHz
            var sinceHeaderFlush = 0
            try {
                writer.use { w ->
                    while (running.get() && activeTaskId == taskId) {
                        val n = record.read(buf, 0, buf.size)
                        if (n < 0) {
                            FileLogger.w(TAG, "AudioRecord read returned $n for task=$taskId")
                            break
                        }
                        if (n == 0) continue
                        w.writeShorts(buf, n)
                        sinceHeaderFlush += n
                        if (sinceHeaderFlush >= TranscribeStore.SAMPLE_RATE) {
                            w.flushHeader()
                            sinceHeaderFlush = 0
                        }
                    }
                    w.flushHeader()
                }
            } catch (e: Throwable) {
                FileLogger.e(TAG, "mic capture loop error for task=$taskId", e)
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
            }
        }, "CyIME-TranscribeMic").apply {
            isDaemon = true
            start()
        }
        workerThread = thread
        return true
    }

    @Synchronized
    fun stop(taskId: String? = null) {
        if (taskId != null && activeTaskId != null && activeTaskId != taskId) return
        stopInternal()
    }

    private fun stopInternal() {
        running.set(false)
        val t = workerThread
        workerThread = null
        activeTaskId = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(1_200L) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord? {
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val rec = runCatching {
                AudioRecord(
                    source,
                    TranscribeStore.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            runCatching { rec?.release() }
        }
        return null
    }
}
