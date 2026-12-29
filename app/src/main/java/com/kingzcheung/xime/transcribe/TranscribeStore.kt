package com.kingzcheung.xime.transcribe

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

enum class SegmentStage(val label: String) {
    STREAMING("实时预览"),
    DRAFT("初稿"),
    REFINED("深度精修"),
    EDITED("已编辑"),
}

data class TranscribeSegment(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val draftText: String = text,
    val stage: SegmentStage = SegmentStage.DRAFT,
    val modelBadge: String = "SenseVoice",
)

enum class TaskPhase(val label: String) {
    RECORDING("正在录音"),
    DECODING("正在解析音轨"),
    DRAFTING("正在生成初稿"),
    REFINING("正在深度精修"),
    PAUSED_BY_KEYBOARD("键盘听写优先，精修暂停中"),
    COMPLETED("已完成"),
    FAILED("转写中断"),
}

data class TranscribeTask(
    val id: String,
    val title: String,
    /** "record" 或 "file" */
    val sourceKind: String,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    val durationMs: Long = 0L,
    val phase: TaskPhase = TaskPhase.DRAFTING,
    val completedDrafts: Int = 0,
    val refinedCount: Int = 0,
    val totalSegments: Int = 0,
    val audioFileName: String? = null,
    val errorMessage: String? = null,
    val segments: List<TranscribeSegment> = emptyList(),
) {
    val fullText: String
        get() = segments.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
}

/**
 * 录音转文字任务与 16 kHz 单声道 WAV 分片持久化（`filesDir/transcriptions/`）。
 *
 * 采用 `.json.tmp` 原子替换写入，供 `:asr` 转写进程增量落盘、主进程 UI 实时读取，
 * 同时支持按采样区间直接从磁盘 WAV 读取单段 `FloatArray`，避免长录音整段常驻内存。
 */
object TranscribeStore {
    private const val DIR_NAME = "transcriptions"
    const val SAMPLE_RATE = 16_000
    private const val WAV_HEADER_BYTES = 44

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun taskFile(context: Context, id: String): File = File(dir(context), "${sanitizeId(id)}.json")

    fun audioFile(context: Context, id: String): File = File(dir(context), "audio_${sanitizeId(id)}.wav")

    private fun sanitizeId(id: String): String =
        id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifEmpty { "task" }

    private val writeLock = Any()

    fun saveTask(context: Context, task: TranscribeTask) = saveTaskToDir(dir(context), task)

    internal fun preserveEditedSegments(disk: TranscribeTask?, incoming: List<TranscribeSegment>): List<TranscribeSegment> {
        val editedByIndex = disk?.segments
            ?.filter { it.stage == SegmentStage.EDITED }
            ?.associateBy { it.index }
            .orEmpty()
        if (editedByIndex.isEmpty()) return incoming
        return incoming.map { seg -> editedByIndex[seg.index] ?: seg }
    }

    /** 后台初稿/快照落盘时保留磁盘上已手改的段落（EDITED），绝不冲掉用户正在校订的内容。 */
    fun saveTaskPreservingEdits(context: Context, task: TranscribeTask): TranscribeTask =
        saveTaskPreservingEditsToDir(dir(context), task)

    internal fun saveTaskPreservingEditsToDir(directory: File, task: TranscribeTask): TranscribeTask = synchronized(writeLock) {
        val target = File(directory, "${sanitizeId(task.id)}.json")
        val disk = loadTaskFromFile(target)
        val merged = task.copy(segments = preserveEditedSegments(disk, task.segments))
        saveTaskToDir(directory, merged)
        merged
    }

    internal fun saveTaskToDir(directory: File, task: TranscribeTask) = synchronized(writeLock) {
        directory.mkdirs()
        val target = File(directory, "${sanitizeId(task.id)}.json")
        val tmp = File(directory, ".${sanitizeId(task.id)}.${System.nanoTime()}.tmp")
        val json = encodeTask(task).toString()
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun loadTask(context: Context, id: String): TranscribeTask? =
        loadTaskFromFile(taskFile(context, id))

    internal fun loadTaskFromFile(file: File): TranscribeTask? = runCatching {
        if (!file.isFile) return null
        decodeTask(JSONObject(file.readText(Charsets.UTF_8)))
    }.getOrNull()

    fun listTasks(context: Context): List<TranscribeTask> = listTasksInDir(dir(context))

    internal fun listTasksInDir(directory: File): List<TranscribeTask> {
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") && !it.name.startsWith(".") }
            .mapNotNull(::loadTaskFromFile)
            .sortedByDescending { it.createdAt }
    }

    fun updateSegmentText(context: Context, taskId: String, segmentIndex: Int, newText: String): TranscribeTask? =
        updateSegmentTextInDir(dir(context), taskId, segmentIndex, newText)

    internal fun updateSegmentTextInDir(directory: File, taskId: String, segmentIndex: Int, newText: String): TranscribeTask? = synchronized(writeLock) {
        val current = loadTaskFromFile(File(directory, "${sanitizeId(taskId)}.json")) ?: return null
        val updated = current.copy(
            updatedAt = System.currentTimeMillis(),
            segments = current.segments.map { seg ->
                if (seg.index == segmentIndex) {
                    seg.copy(text = newText.trim(), stage = SegmentStage.EDITED)
                } else seg
            },
        )
        saveTaskToDir(directory, updated)
        updated
    }

    fun deleteTask(context: Context, id: String): Boolean {
        val jf = taskFile(context, id)
        val af = audioFile(context, id)
        var ok = true
        if (jf.exists() && !jf.delete()) ok = false
        if (af.exists() && !af.delete()) ok = false
        return ok
    }

    fun clearAll(context: Context): Boolean {
        val d = File(context.filesDir, DIR_NAME)
        if (!d.isDirectory) return true
        var ok = true
        d.listFiles().orEmpty().forEach { f ->
            if (f.isFile && !f.delete()) ok = false
        }
        return ok
    }

    fun formatTimestamp(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1_000L)
        val hours = totalSec / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0) {
            String.format(Locale.ROOT, "%02d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", mins, secs)
        }
    }

    private fun formatSrtTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", hours, mins, secs, millis)
    }

    fun formatTxt(task: TranscribeTask, includeTimestamps: Boolean = true): String = buildString {
        append(task.title).append('\n')
        append("时长：").append(formatTimestamp(task.durationMs)).append("\n\n")
        task.segments.filter { it.text.isNotBlank() }.forEach { seg ->
            if (includeTimestamps) {
                append('[').append(formatTimestamp(seg.startMs)).append("] ")
            }
            append(seg.text.trim()).append('\n')
        }
    }.trimEnd()

    fun formatSrt(task: TranscribeTask): String = buildString {
        var seq = 1
        task.segments.filter { it.text.isNotBlank() }.forEach { seg ->
            val end = maxOf(seg.startMs + 500L, seg.endMs)
            append(seq++).append('\n')
            append(formatSrtTime(seg.startMs)).append(" --> ").append(formatSrtTime(end)).append('\n')
            append(seg.text.trim()).append("\n\n")
        }
    }.trimEnd()

    // ── 16 kHz 单声道 16-bit PCM WAV 流式写入与按区间切片读取 ──

    internal class Wav16kWriter(private val file: File) : java.io.Closeable {
        private val raf: RandomAccessFile
        var totalSamples: Long = 0L
            private set

        init {
            file.parentFile?.mkdirs()
            if (file.exists()) file.delete()
            raf = RandomAccessFile(file, "rw")
            raf.write(ByteArray(WAV_HEADER_BYTES))
        }

        fun writeFloats(samples: FloatArray, length: Int = samples.size) {
            if (length <= 0) return
            val bytes = ByteArray(length * 2)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until length) {
                val s = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                buf.putShort(s)
            }
            raf.write(bytes)
            totalSamples += length
        }

        fun writeShorts(samples: ShortArray, length: Int = samples.size) {
            if (length <= 0) return
            val bytes = ByteArray(length * 2)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until length) buf.putShort(samples[i])
            raf.write(bytes)
            totalSamples += length
        }

        fun flushHeader() {
            val dataBytes = (totalSamples * 2L).coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()
            val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataBytes)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // PCM
                putShort(1) // Mono
                putInt(SAMPLE_RATE)
                putInt(SAMPLE_RATE * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes)
            }.array()
            val pos = raf.filePointer
            raf.seek(0L)
            raf.write(header)
            raf.seek(pos)
        }

        override fun close() {
            runCatching { flushHeader() }
            runCatching { raf.close() }
        }
    }

    /** 从 16 kHz 单声道 16-bit WAV 按采样点区间 `[startSample, endSample)` 读取 `FloatArray`。 */
    fun readWavSlice(wavFile: File, startSample: Long, endSample: Long): FloatArray {
        if (!wavFile.isFile || endSample <= startSample) return FloatArray(0)
        val count = (endSample - startSample).coerceAtMost(SAMPLE_RATE * 60L).toInt()
        RandomAccessFile(wavFile, "r").use { raf ->
            val offset = WAV_HEADER_BYTES + startSample.coerceAtLeast(0L) * 2L
            if (offset >= raf.length()) return FloatArray(0)
            val availableSamples = ((raf.length() - offset) / 2L).toInt().coerceAtLeast(0)
            val toRead = minOf(count, availableSamples)
            if (toRead <= 0) return FloatArray(0)
            val bytes = ByteArray(toRead * 2)
            raf.seek(offset)
            raf.readFully(bytes)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(toRead) { buf.short / 32768f }
        }
    }

    private fun encodeTask(t: TranscribeTask): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("sourceKind", t.sourceKind)
        put("createdAt", t.createdAt)
        put("updatedAt", t.updatedAt)
        put("durationMs", t.durationMs)
        put("phase", t.phase.name)
        put("completedDrafts", t.completedDrafts)
        put("refinedCount", t.refinedCount)
        put("totalSegments", t.totalSegments)
        if (t.audioFileName != null) put("audioFileName", t.audioFileName)
        if (t.errorMessage != null) put("errorMessage", t.errorMessage)
        val arr = JSONArray()
        t.segments.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("index", s.index)
                    put("startMs", s.startMs)
                    put("endMs", s.endMs)
                    put("text", s.text)
                    put("draftText", s.draftText)
                    put("stage", s.stage.name)
                    put("modelBadge", s.modelBadge)
                },
            )
        }
        put("segments", arr)
    }

    private fun decodeTask(o: JSONObject): TranscribeTask {
        val segArr = o.optJSONArray("segments") ?: JSONArray()
        val segs = ArrayList<TranscribeSegment>(segArr.length())
        for (i in 0 until segArr.length()) {
            val s = segArr.getJSONObject(i)
            val text = s.optString("text", "")
            segs += TranscribeSegment(
                index = s.optInt("index", i),
                startMs = s.optLong("startMs", 0L),
                endMs = s.optLong("endMs", 0L),
                text = text,
                draftText = s.optString("draftText", text),
                stage = runCatching { SegmentStage.valueOf(s.optString("stage", SegmentStage.DRAFT.name)) }
                    .getOrDefault(SegmentStage.DRAFT),
                modelBadge = s.optString("modelBadge", "SenseVoice"),
            )
        }
        return TranscribeTask(
            id = o.getString("id"),
            title = o.optString("title", "录音转写"),
            sourceKind = o.optString("sourceKind", "file"),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
            durationMs = o.optLong("durationMs", 0L),
            phase = runCatching { TaskPhase.valueOf(o.optString("phase", TaskPhase.COMPLETED.name)) }
                .getOrDefault(TaskPhase.COMPLETED),
            completedDrafts = o.optInt("completedDrafts", segs.size),
            refinedCount = o.optInt("refinedCount", 0),
            totalSegments = o.optInt("totalSegments", segs.size),
            audioFileName = o.optString("audioFileName", "").ifEmpty { null },
            errorMessage = o.optString("errorMessage", "").ifEmpty { null },
            segments = segs,
        )
    }
}
