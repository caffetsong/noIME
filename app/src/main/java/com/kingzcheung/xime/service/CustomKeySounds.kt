package com.kingzcheung.xime.service

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import com.kingzcheung.xime.settings.SettingsPreferences
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class KeySoundSlot(val id: String, val fileName: String, val label: String) {
    STANDARD("standard", "standard.wav", "普通键"),
    SPACE("space", "space.wav", "空格"),
    ENTER("enter", "enter.wav", "回车"),
    DELETE("delete", "delete.wav", "删除");

    companion object {
        fun fromId(id: String): KeySoundSlot? = entries.find { it.id == id }
    }
}

data class CustomSlotInfo(
    val sourceName: String,
    val durationMs: Int,
)

/**
 * 自定义按键音效管理与严格音频归一化管线：
 * 1. 支持导入 WAV / M4A / MP3 / AAC / OGG / FLAC 等音频（单次击键或连续敲击录音均可）；
 * 2. 双声道录音若存在悬空副麦（一侧峰值高于另一侧 4 倍以上），自动选用高信噪比有效声道，避免混音衰减 6 dB；
 * 3. 重采样为 44.1 kHz 16-bit 单声道 WAV，保留按下与回弹完整双段声，只裁首尾空白、柔和压低房间底噪余响并做首尾余弦淡入淡出；
 * 4. 响度交给 [KeySoundLoudness]：和内置音色的同一个键听起来一样响，峰值不超过 -1 dBFS。
 */
object CustomKeySounds {
    const val DIR_NAME = "custom_key_sounds"
    const val META_FILE = "meta.json"
    const val TARGET_SR = 44_100
    const val MAX_BACKUP_WAV_BYTES = 2L * 1024 * 1024
    private const val MAX_META_BYTES = 64L * 1024
    private const val MAX_DECODE_SECONDS = 25
    private const val MAX_DECODE_FRAMES_AT_44K = MAX_DECODE_SECONDS * TARGET_SR
    /** 元数据里每个键记着按第几版算法调过响度。1.16.14 按 K 加权能量调的没记，算第 1 版。 */
    private const val META_LEVELING = "leveling"
    private const val LEVELING_VERSION = 2

    fun dir(filesDir: File): File = File(filesDir, DIR_NAME)

    fun slotFile(filesDir: File, slot: KeySoundSlot): File = File(dir(filesDir), slot.fileName)

    fun isBackupEntry(name: String): Boolean =
        !name.contains('/') && !name.contains('\\') &&
            (name == META_FILE || KeySoundSlot.entries.any { it.fileName == name })

    fun validateBackupFile(entryName: String, staged: File) {
        require(isBackupEntry(entryName)) { "未知的自定义音效文件: $entryName" }
        if (entryName == META_FILE) {
            require(staged.length() in 2..MAX_META_BYTES) { "自定义音效元数据大小异常" }
            JSONObject(staged.readText(Charsets.UTF_8))
            return
        }
        require(staged.length() in 46..MAX_BACKUP_WAV_BYTES) { "自定义音效文件大小超出范围: $entryName" }
        staged.inputStream().use { input ->
            val header = ByteArray(44)
            require(readExact(input, header) == 44) { "自定义音效 WAV 文件头不完整" }
            require(String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(header, 8, 4, Charsets.US_ASCII) == "WAVE") { "自定义音效不是有效的 WAV 文件" }
        }
    }

    fun readStatus(filesDir: File): Map<KeySoundSlot, CustomSlotInfo> {
        val base = dir(filesDir)
        if (!base.isDirectory) return emptyMap()
        val metaObj = runCatching {
            val mf = File(base, META_FILE)
            if (mf.isFile && mf.length() <= MAX_META_BYTES) JSONObject(mf.readText(Charsets.UTF_8)) else JSONObject()
        }.getOrDefault(JSONObject())
        val out = linkedMapOf<KeySoundSlot, CustomSlotInfo>()
        for (slot in KeySoundSlot.entries) {
            val f = File(base, slot.fileName)
            if (!f.isFile || f.length() <= 44L) continue
            val item = metaObj.optJSONObject(slot.id)
            val name = item?.optString("name")?.takeIf { it.isNotBlank() } ?: slot.fileName
            val dur = item?.optInt("durationMs", 0)?.takeIf { it > 0 }
                ?: (((f.length() - 44L).coerceAtLeast(0L) / 2L) * 1000L / TARGET_SR).toInt().coerceAtLeast(1)
            out[slot] = CustomSlotInfo(name, dur)
        }
        return out
    }

    fun clearSlot(context: Context, slot: KeySoundSlot) {
        val base = dir(context.filesDir)
        synchronized(this) {
            runCatching { File(base, slot.fileName).delete() }
            updateMeta(base) { it.remove(slot.id) }
        }
        bumpRevision(context)
    }

    fun clearAll(context: Context) {
        val base = dir(context.filesDir)
        if (base.isDirectory) synchronized(this) {
            KeySoundSlot.entries.forEach { runCatching { File(base, it.fileName).delete() } }
            runCatching { File(base, META_FILE).delete() }
        }
        bumpRevision(context)
    }

    fun bumpRevision(context: Context) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val next = (prefs.getLong(FeedbackManager.KEY_CUSTOM_SOUND_REVISION, 0L) + 1L).coerceAtLeast(1L)
        prefs.edit().putLong(FeedbackManager.KEY_CUSTOM_SOUND_REVISION, next).apply()
    }

    /** 导入单个按键槽位的自定义音频。 */
    fun importSlot(context: Context, uri: Uri, slot: KeySoundSlot): CustomSlotInfo {
        val displayName = queryDisplayName(context, uri)
        val mono44k = decodeUriToCleanMono44k(context, uri)
        val processed = processSingleClip(mono44k, slot)
        val base = dir(context.filesDir)
        base.mkdirs()
        val durMs = (processed.size * 1000.0 / TARGET_SR).roundToInt().coerceAtLeast(1)
        val info = CustomSlotInfo(displayName, durMs)
        synchronized(this) {
            writeWavAtomic(File(base, slot.fileName), processed)
            updateMeta(base) { meta -> meta.put(slot.id, metaItem(info)) }
        }
        bumpRevision(context)
        return info
    }

    /**
     * 从一段音频生成整套音效：
     * - 若录音包含 >= 4 次清晰击键（如连续敲击键盘的录音），自动按腔体低频厚度与起音平衡度挑出普通键、空格、回车、删除 4 个槽位；
     * - 若音频包含 1~3 次击键，提取最干净的一下写入「普通键」，其余三键清为「跟随普通键」。
     */
    fun importPackFromRecording(context: Context, uri: Uri): Map<KeySoundSlot, CustomSlotInfo> {
        val displayName = queryDisplayName(context, uri)
        val mono44k = decodeUriToCleanMono44k(context, uri)
        val clips = extractPackFromMono44k(mono44k)
        val base = dir(context.filesDir)
        base.mkdirs()
        val result = linkedMapOf<KeySoundSlot, CustomSlotInfo>()
        synchronized(this) {
            for (slot in KeySoundSlot.entries) {
                val clip = clips[slot]
                val target = File(base, slot.fileName)
                if (clip != null) {
                    writeWavAtomic(target, clip)
                    val durMs = (clip.size * 1000.0 / TARGET_SR).roundToInt().coerceAtLeast(1)
                    result[slot] = CustomSlotInfo(displayName, durMs)
                } else {
                    runCatching { target.delete() }
                }
            }
            updateMeta(base) { meta ->
                KeySoundSlot.entries.forEach { slot ->
                    val info = result[slot]
                    if (info != null) {
                        meta.put(slot.id, metaItem(info))
                    } else {
                        meta.remove(slot.id)
                    }
                }
            }
        }
        bumpRevision(context)
        return result
    }

    private fun metaItem(info: CustomSlotInfo): JSONObject = JSONObject()
        .put("name", info.sourceName).put("durationMs", info.durationMs).put(META_LEVELING, LEVELING_VERSION)

    private fun leveled(clip: FloatArray, slot: KeySoundSlot): FloatArray =
        KeySoundLoudness.matched(clip, KeySoundLoudness.targetDb(slot))

    /**
     * 以前导入的（或从旧备份恢复的）音效按现在的响度重调一次，不用重新导入。已经调过的不动；读不出来的留着原样。
     * 重调两次结果一样，所以写到一半退出也不要紧。和导入、清除互斥，不会拿旧录音盖掉刚导入的。
     */
    fun relevelStored(filesDir: File) = synchronized(this) {
        val base = dir(filesDir)
        val done = runCatching { JSONObject(File(base, META_FILE).readText(Charsets.UTF_8)) }.getOrDefault(JSONObject())
        for (slot in KeySoundSlot.entries) {
            val file = File(base, slot.fileName)
            if (!file.isFile || done.optJSONObject(slot.id)?.optInt(META_LEVELING, 1) == LEVELING_VERSION) continue
            runCatching {
                val clip = file.inputStream().use(::decodeWavStreamToCleanMono44k) ?: return@runCatching
                writeWavAtomic(file, leveled(clip, slot))
                updateMeta(base) { meta ->
                    meta.put(slot.id, (meta.optJSONObject(slot.id) ?: JSONObject()).put(META_LEVELING, LEVELING_VERSION))
                }
            }
        }
    }

    private fun updateMeta(base: File, block: (JSONObject) -> Unit) {
        if (!base.exists() && !base.mkdirs()) return
        val mf = File(base, META_FILE)
        val root = runCatching {
            if (mf.isFile && mf.length() <= MAX_META_BYTES) JSONObject(mf.readText(Charsets.UTF_8)) else JSONObject()
        }.getOrDefault(JSONObject())
        block(root)
        val tmp = File(base, "$META_FILE.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(mf)) {
            tmp.copyTo(mf, overwrite = true)
            tmp.delete()
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        if (!name.isNullOrBlank()) return name.trim().take(80)
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.take(80) ?: "自定义音频"
    }

    // ---- 解码与声道优选 ----

    internal fun decodeUriToCleanMono44k(context: Context, uri: Uri): FloatArray {
        val wavAttempt = runCatching {
            context.contentResolver.openInputStream(uri)?.use { decodeWavStreamToCleanMono44k(it) }
        }.getOrNull()
        if (wavAttempt != null && wavAttempt.isNotEmpty()) return wavAttempt
        return decodeWithMediaCodecToCleanMono44k(context, uri)
    }

    /** 标准 RIFF/WAVE（8/16/24-bit PCM 或 32-bit Float）流式解码并优选有效声道重采样至 44.1 kHz。 */
    internal fun decodeWavStreamToCleanMono44k(input: InputStream): FloatArray? {
        val riff = ByteArray(12)
        if (readExact(input, riff) < 12) return null
        if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(riff, 8, 4, Charsets.US_ASCII) != "WAVE") return null

        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        val chunkHeader = ByteArray(8)

        while (readExact(input, chunkHeader) == 8) {
            val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            if (id == "fmt ") {
                val fmtLen = size.coerceAtMost(256L).toInt()
                val fmt = ByteArray(fmtLen)
                if (readExact(input, fmt) < fmtLen) return null
                if (size > fmtLen) skipFully(input, size - fmtLen)
                if (fmtLen < 16) return null
                val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                audioFormat = bb.short.toInt() and 0xffff
                channels = bb.short.toInt() and 0xffff
                sampleRate = bb.int
                bb.int
                bb.short
                bitsPerSample = bb.short.toInt() and 0xffff
                if (audioFormat == 0xFFFE && fmtLen >= 40) {
                    audioFormat = bb.getShort(24).toInt() and 0xffff
                }
            } else if (id == "data") {
                if (channels !in 1..8 || sampleRate !in 4_000..192_000) return null
                val pcm8 = audioFormat == 1 && bitsPerSample == 8
                val pcm16 = audioFormat == 1 && bitsPerSample == 16
                val pcm24 = audioFormat == 1 && bitsPerSample == 24
                val f32 = audioFormat == 3 && bitsPerSample == 32
                if (!pcm8 && !pcm16 && !pcm24 && !f32) return null

                val bytesPerFrame = channels * (bitsPerSample / 8)
                val maxSourceFrames = (MAX_DECODE_SECONDS.toLong() * sampleRate).coerceAtMost(size / bytesPerFrame).toInt()
                if (maxSourceFrames <= 0) return null

                val collector = StereoAwareCollector(sampleRate)
                val buf = ByteArray(bytesPerFrame * 2048)
                var remainingFrames = maxSourceFrames
                while (remainingFrames > 0 && !collector.isFull) {
                    val wantFrames = min(2048, remainingFrames)
                    val got = readExact(input, buf, wantFrames * bytesPerFrame)
                    val frames = got / bytesPerFrame
                    if (frames <= 0) break
                    remainingFrames -= frames
                    val bb = ByteBuffer.wrap(buf, 0, frames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                    val c0 = FloatArray(frames)
                    val c1 = if (channels >= 2) FloatArray(frames) else null
                    for (f in 0 until frames) {
                        for (c in 0 until channels) {
                            val v = when {
                                pcm16 -> bb.short / 32768f
                                f32 -> bb.float.coerceIn(-1f, 1f)
                                pcm24 -> {
                                    val b0 = bb.get().toInt() and 0xff
                                    val b1 = bb.get().toInt() and 0xff
                                    val b2 = bb.get().toInt() // sign-extended
                                    ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                                }
                                else -> ((bb.get().toInt() and 0xff) - 128) / 128f
                            }
                            if (c == 0) c0[f] = v else if (c == 1 && c1 != null) c1[f] = v
                        }
                    }
                    collector.accept(c0, c1)
                }
                return collector.finish().takeIf { it.isNotEmpty() }
            } else {
                skipFully(input, size + (size and 1L))
            }
        }
        return null
    }

    private fun decodeWithMediaCodecToCleanMono44k(context: Context, uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (uri.scheme == "file") {
                extractor.setDataSource(requireNotNull(uri.path) { "无效音频路径" })
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.declaredLength >= 0L) {
                        extractor.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
                    } else {
                        extractor.setDataSource(afd.fileDescriptor)
                    }
                } ?: extractor.setDataSource(context, uri, null)
            }

            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            var mime = ""
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val m = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (m.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = format
                    mime = m
                    break
                }
            }
            require(trackIndex >= 0 && trackFormat != null) { "所选文件中未找到可识别的音轨" }
            extractor.selectTrack(trackIndex)

            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else TARGET_SR
            var channels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 1
            var pcmEncoding = if (trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else AudioFormat.ENCODING_PCM_16BIT

            var collector = StereoAwareCollector(sampleRate)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone && !collector.isFull) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIndex, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        collector = StereoAwareCollector(sampleRate)
                    }
                    outIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val (c0, c1) = extractFirstTwoChannels(outBuf, info.size, channels, pcmEncoding)
                            if (c0.isNotEmpty()) collector.accept(c0, c1)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            val decoded = collector.finish()
            require(decoded.size >= TARGET_SR / 100) { "音频过短或无有效声音" }
            return decoded
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun extractFirstTwoChannels(
        buffer: ByteBuffer,
        byteCount: Int,
        channels: Int,
        pcmEncoding: Int,
    ): Pair<FloatArray, FloatArray?> {
        val ch = channels.coerceAtLeast(1)
        val ordered = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val frames = byteCount / (4 * ch)
                val c0 = FloatArray(frames)
                val c1 = if (ch >= 2) FloatArray(frames) else null
                for (f in 0 until frames) {
                    for (c in 0 until ch) {
                        val v = ordered.float.coerceIn(-1f, 1f)
                        if (c == 0) c0[f] = v else if (c == 1 && c1 != null) c1[f] = v
                    }
                }
                c0 to c1
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = byteCount / ch
                val c0 = FloatArray(frames)
                val c1 = if (ch >= 2) FloatArray(frames) else null
                for (f in 0 until frames) {
                    for (c in 0 until ch) {
                        val v = ((ordered.get().toInt() and 0xff) - 128) / 128f
                        if (c == 0) c0[f] = v else if (c == 1 && c1 != null) c1[f] = v
                    }
                }
                c0 to c1
            }
            else -> {
                val frames = byteCount / (2 * ch)
                val c0 = FloatArray(frames)
                val c1 = if (ch >= 2) FloatArray(frames) else null
                for (f in 0 until frames) {
                    for (c in 0 until ch) {
                        val v = ordered.short / 32768f
                        if (c == 0) c0[f] = v else if (c == 1 && c1 != null) c1[f] = v
                    }
                }
                c0 to c1
            }
        }
    }

    /** 重采样至 44.1 kHz 并自动规避双声道手机录音中的悬空死麦。 */
    private class StereoAwareCollector(sampleRate: Int) {
        private val resampler0 = LinearResampler(sampleRate, TARGET_SR)
        private val resampler1 = LinearResampler(sampleRate, TARGET_SR)
        private var buf0 = FloatArray(65536)
        private var buf1: FloatArray? = null
        private var size = 0
        private var peak0 = 0f
        private var peak1 = 0f

        val isFull: Boolean get() = size >= MAX_DECODE_FRAMES_AT_44K

        fun accept(c0: FloatArray, c1: FloatArray?) {
            if (isFull) return
            val r0 = resampler0.process(c0)
            val r1 = c1?.let { resampler1.process(it) }
            val n = min(r0.size, MAX_DECODE_FRAMES_AT_44K - size)
            if (n <= 0) return
            if (size + n > buf0.size) {
                val nextCap = min(MAX_DECODE_FRAMES_AT_44K, max(buf0.size * 2, size + n))
                buf0 = buf0.copyOf(nextCap)
                buf1 = buf1?.copyOf(nextCap)
            }
            val second = if (r1 == null) null else buf1 ?: FloatArray(buf0.size).also { buf1 = it }
            for (i in 0 until n) {
                val v0 = r0[i]
                buf0[size + i] = v0
                val a0 = abs(v0)
                if (a0 > peak0) peak0 = a0
                if (r1 != null && second != null && i < r1.size) {
                    val v1 = r1[i]
                    second[size + i] = v1
                    val a1 = abs(v1)
                    if (a1 > peak1) peak1 = a1
                }
            }
            size += n
        }

        fun finish(): FloatArray {
            if (size == 0) return FloatArray(0)
            val b1 = buf1 ?: return buf0.copyOf(size)
            return when {
                peak0 > peak1 * 4.0f -> buf0.copyOf(size)
                peak1 > peak0 * 4.0f -> b1.copyOf(size)
                else -> FloatArray(size) { i -> (buf0[i] + b1[i]) * 0.5f }
            }
        }
    }

    private class LinearResampler(
        private val inputRate: Int,
        private val outputRate: Int,
    ) {
        private var phase = 0.0
        private var lastSample = 0f
        private var hasLast = false

        fun process(input: FloatArray): FloatArray {
            val lastValue = input.lastOrNull() ?: return FloatArray(0)
            if (inputRate == outputRate) return input
            val step = inputRate.toDouble() / outputRate.toDouble()
            val out = FloatArray(((input.size + 2) / step).toInt().coerceAtLeast(1) + 2)
            var outCount = 0
            while (phase < input.size) {
                val idx = phase.toInt()
                val frac = (phase - idx).toFloat()
                val s0 = if (idx == 0 && hasLast && phase < 0.0) lastSample else input.getOrElse(idx) { lastValue }
                val s1 = input.getOrElse(idx + 1) { lastValue }
                if (outCount < out.size) {
                    out[outCount++] = s0 + (s1 - s0) * frac
                }
                phase += step
            }
            phase -= input.size
            lastSample = lastValue
            hasLast = true
            return if (outCount == out.size) out else out.copyOf(outCount)
        }
    }

    // ---- 严格音效处理与 K 加权响度校准 ----

    internal data class DetectedStroke(
        val pressPeak: Int,
        val releasePeak: Int,
        val pressAmp: Float,
        val releaseAmp: Float,
        val lowMidRatio: Float,
    )

    internal fun processSingleClip(rawMono44k: FloatArray, slot: KeySoundSlot = KeySoundSlot.STANDARD): FloatArray {
        require(rawMono44k.size >= TARGET_SR / 100) { "音频过短，无法作为按键音" }
        val x = removeDc(rawMono44k)
        val maxAbs = x.maxOfOrNull { abs(it) } ?: 0f
        require(maxAbs >= 1e-4f) { "所选音频几乎静音，未检测到按键声" }

        val env = slidingRms(x, (0.002 * TARGET_SR).roundToInt().coerceAtLeast(1))
        val noiseRms = estimateNoiseFloor(env)
        val strokes = detectCleanStrokes(x, env, noiseRms)

        val clip = if (strokes.isEmpty() || x.size <= (0.36 * TARGET_SR).roundToInt() && strokes.size == 1) {
            if (strokes.size == 1 && x.size > (0.22 * TARGET_SR).roundToInt()) {
                val s = strokes[0]
                cutStrokeSegment(x, s.pressPeak, s.releasePeak, noiseRms)
            } else {
                trimShortClipSilence(x, env, noiseRms)
            }
        } else {
            val best = strokes.maxBy { s ->
                val balance = min(s.pressAmp, max(s.releaseAmp, s.pressAmp * 0.45f)) / max(s.pressAmp, s.releaseAmp)
                s.pressAmp * (0.7f + 0.3f * balance)
            }
            cutStrokeSegment(x, best.pressPeak, best.releasePeak, noiseRms)
        }
        return leveled(clip, slot)
    }

    internal fun extractPackFromMono44k(rawMono44k: FloatArray): Map<KeySoundSlot, FloatArray> {
        require(rawMono44k.size >= TARGET_SR / 100) { "音频过短，无法作为按键音" }
        val x = removeDc(rawMono44k)
        val maxAbs = x.maxOfOrNull { abs(it) } ?: 0f
        require(maxAbs >= 1e-4f) { "所选音频几乎静音，未检测到按键声" }

        val env = slidingRms(x, (0.002 * TARGET_SR).roundToInt().coerceAtLeast(1))
        val noiseRms = estimateNoiseFloor(env)
        val strokes = detectCleanStrokes(x, env, noiseRms)

        if (strokes.size < 4) {
            return mapOf(KeySoundSlot.STANDARD to processSingleClip(x))
        }

        // 过滤明显偏轻的杂音触碰（低于最强击键 35%）
        val maxPress = strokes.maxOf { it.pressAmp }
        val strong = strokes.filter { max(it.pressAmp, it.releaseAmp) >= maxPress * 0.38f }
            .let { if (it.size >= 4) it else strokes }

        val used = HashSet<Int>()
        fun pick(selector: (Int, DetectedStroke) -> Float): DetectedStroke {
            val idx = strong.indices.filter { it !in used }.maxBy { i -> selector(i, strong[i]) }
            used += idx
            return strong[idx]
        }

        // 1. 空格：低中频腔体共鸣最丰满的一下
        val spaceStroke = pick { _, s -> s.lowMidRatio + 0.15f * (min(s.pressAmp, s.releaseAmp) / max(s.pressAmp, s.releaseAmp)) }
        // 2. 回车：次丰满的大键共鸣
        val enterStroke = pick { _, s -> s.lowMidRatio + 0.15f * (min(s.pressAmp, s.releaseAmp) / max(s.pressAmp, s.releaseAmp)) }
        // 3. 删除：按下起音扎实（连删每 30 ms 截断只放前半段，按下不能弱于回弹太多）
        val deleteStroke = pick { _, s ->
            val attackScore = (s.pressAmp / max(s.releaseAmp, 1e-5f)).coerceIn(0.4f, 1.6f)
            attackScore * 0.6f + (s.pressAmp / maxPress) * 0.4f
        }
        // 4. 普通键：高频清脆、按下与回弹均衡的高信噪比 1u 击键
        val standardStroke = pick { _, s ->
            val crispness = 1.0f - s.lowMidRatio
            val balance = min(s.pressAmp, s.releaseAmp) / max(s.pressAmp, s.releaseAmp)
            crispness * 0.5f + balance * 0.3f + (s.pressAmp / maxPress) * 0.2f
        }

        return linkedMapOf(
            KeySoundSlot.STANDARD to leveled(cutStrokeSegment(x, standardStroke.pressPeak, standardStroke.releasePeak, noiseRms), KeySoundSlot.STANDARD),
            KeySoundSlot.SPACE to leveled(cutStrokeSegment(x, spaceStroke.pressPeak, spaceStroke.releasePeak, noiseRms), KeySoundSlot.SPACE),
            KeySoundSlot.ENTER to leveled(cutStrokeSegment(x, enterStroke.pressPeak, enterStroke.releasePeak, noiseRms), KeySoundSlot.ENTER),
            KeySoundSlot.DELETE to leveled(cutStrokeSegment(x, deleteStroke.pressPeak, deleteStroke.releasePeak, noiseRms), KeySoundSlot.DELETE),
        )
    }

    private fun detectCleanStrokes(x: FloatArray, env: FloatArray, noiseRms: Float): List<DetectedStroke> {
        val peakEnv = env.maxOrNull() ?: return emptyList()
        val threshold = max(noiseRms * 4.5f, max(peakEnv * 0.12f, 0.003f))
        val minDist = (0.014 * TARGET_SR).roundToInt()
        val peaks = findPeaks(env, minDist, threshold)
        if (peaks.isEmpty()) return emptyList()

        val newStrokeGap = (0.155 * TARGET_SR).roundToInt()
        val maxReleaseSpan = (0.115 * TARGET_SR).roundToInt()
        val groups = ArrayList<MutableList<Int>>()
        for (pk in peaks) {
            val group = groups.lastOrNull()
            val start = group?.firstOrNull()
            if (group == null || start == null || pk - start > newStrokeGap) {
                groups.add(mutableListOf(pk))
            } else if (pk - start <= maxReleaseSpan) {
                group.add(pk)
            }
        }

        // 长录音最末尾 220 ms 内常有手指点屏幕停止录音的触碰声，若前面已有足够击键则剔除
        val tailCutoff = x.size - (0.220 * TARGET_SR).roundToInt()
        val beforeTail = groups.filter { g ->
            val start = g.firstOrNull()
            start != null && start < tailCutoff
        }
        val filtered = if (x.size > 2 * TARGET_SR && beforeTail.isNotEmpty()) beforeTail else groups

        return filtered.mapNotNull { g ->
            val p0 = g.firstOrNull() ?: return@mapNotNull null
            val p1 = if (g.size >= 2) {
                g.drop(1).maxBy { env[it] }
            } else p0
            DetectedStroke(
                pressPeak = p0,
                releasePeak = p1,
                pressAmp = env[p0],
                releaseAmp = env[p1],
                lowMidRatio = computeLowMidRatio(x, p0),
            )
        }
    }

    /** 计算击键按下窗口（-5 ms .. +35 ms）中 100–1350 Hz 腔体频段占比，区分大键（空格/回车）与 1u 字母键。 */
    private fun computeLowMidRatio(x: FloatArray, pressPeak: Int): Float {
        val s0 = (pressPeak - (0.005 * TARGET_SR).roundToInt()).coerceAtLeast(0)
        val s1 = (pressPeak + (0.035 * TARGET_SR).roundToInt()).coerceAtMost(x.size)
        if (s1 - s0 < 32) return 0.25f
        // 先经 95 Hz 一阶高通去极低频桌面震动，再经 1350 Hz 一阶低通量腔体能量比
        val hpAlpha = (1.0 / (1.0 + 2.0 * PI * 95.0 / TARGET_SR)).toFloat()
        val lpAlpha = ((2.0 * PI * 1350.0 / TARGET_SR) / (1.0 + 2.0 * PI * 1350.0 / TARGET_SR)).toFloat()
        var prevIn = x[s0]
        var hp = 0f
        var lp = 0f
        var totalEnergy = 1e-12
        var lowMidEnergy = 0.0
        for (i in s0 until s1) {
            val cur = x[i]
            hp = hpAlpha * (hp + cur - prevIn)
            prevIn = cur
            lp += lpAlpha * (hp - lp)
            totalEnergy += hp * hp
            lowMidEnergy += lp * lp
        }
        return (lowMidEnergy / totalEnergy).toFloat().coerceIn(0f, 1f)
    }

    private fun cutStrokeSegment(
        x: FloatArray,
        pressPeak: Int,
        releasePeak: Int,
        noiseRms: Float,
        preMs: Double = 6.8,
        postMs: Double = 68.0,
    ): FloatArray {
        val s0 = (pressPeak - (preMs * TARGET_SR / 1000.0).roundToInt()).coerceAtLeast(0)
        val s1 = (releasePeak + (postMs * TARGET_SR / 1000.0).roundToInt()).coerceAtMost(x.size)
        val seg = removeDc(x.copyOfRange(s0, max(s0 + 1, s1)))
        applySoftRoomFadeAndEdges(seg, noiseRms)
        return seg
    }

    private fun trimShortClipSilence(x: FloatArray, env: FloatArray, noiseRms: Float): FloatArray {
        val maxEnv = env.maxOrNull() ?: 0f
        val activeThresh = max(noiseRms * 2.5f, maxEnv * 0.025f)
        var first = 0
        while (first < env.lastIndex && env[first] < activeThresh) first++
        var last = env.lastIndex
        while (last > first && env[last] < activeThresh) last--
        val s0 = (first - (0.0045 * TARGET_SR).roundToInt()).coerceAtLeast(0)
        val maxLen = (0.450 * TARGET_SR).roundToInt()
        val s1 = (last + (0.018 * TARGET_SR).roundToInt()).coerceAtMost(x.size).coerceAtMost(s0 + maxLen)
        val seg = removeDc(x.copyOfRange(s0, max(s0 + 1, s1)))
        applySoftRoomFadeAndEdges(seg, noiseRms)
        return seg
    }

    private fun applySoftRoomFadeAndEdges(seg: FloatArray, noiseRms: Float) {
        if (seg.size < 16) return
        val localRms = slidingRms(seg, (0.004 * TARGET_SR).roundToInt().coerceAtLeast(1))
        val lo = noiseRms * 1.4f
        val hi = max(noiseRms * 4.5f, lo + 1e-6f)
        val gate = FloatArray(seg.size) { i -> ((localRms[i] - lo) / (hi - lo)).coerceIn(0f, 1f) }
        val smoothGate = smoothBox(gate, (0.005 * TARGET_SR).roundToInt().coerceAtLeast(1))
        for (i in seg.indices) {
            seg[i] *= (0.16f + 0.84f * smoothGate[i])
        }

        val fi = min((0.0025 * TARGET_SR).roundToInt().coerceAtLeast(2), seg.size / 4)
        val fo = min((0.0120 * TARGET_SR).roundToInt().coerceAtLeast(2), seg.size / 3)
        for (i in 0 until fi) {
            val w = 0.5 * (1.0 - cos(PI * i / fi))
            seg[i] = (seg[i] * w).toFloat()
        }
        for (i in 0 until fo) {
            val w = 0.5 * (1.0 + cos(PI * i / fo))
            seg[seg.size - fo + i] = (seg[seg.size - fo + i] * w).toFloat()
        }
    }

    private fun removeDc(x: FloatArray): FloatArray {
        if (x.isEmpty()) return x
        var sum = 0.0
        for (v in x) sum += v
        val mean = (sum / x.size.coerceAtLeast(1)).toFloat()
        return FloatArray(x.size) { i -> x[i] - mean }
    }

    private fun slidingRms(x: FloatArray, win: Int): FloatArray {
        val n = x.size
        if (n == 0) return FloatArray(0)
        val w = min(win, n).coerceAtLeast(1)
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) {
            val v = x[i].toDouble()
            prefix[i + 1] = prefix[i] + v * v
        }
        val half = w / 2
        return FloatArray(n) { i ->
            val a = (i - half).coerceAtLeast(0)
            val b = (a + w).coerceAtMost(n)
            val actualA = (b - w).coerceAtLeast(0)
            val meanSq = (prefix[b] - prefix[actualA]).coerceAtLeast(0.0) / max(1, b - actualA)
            sqrt(meanSq).toFloat()
        }
    }

    private fun smoothBox(x: FloatArray, win: Int): FloatArray {
        val n = x.size
        if (n == 0 || win <= 1) return x
        val w = min(win, n).coerceAtLeast(1)
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + x[i]
        val half = w / 2
        return FloatArray(n) { i ->
            val a = (i - half).coerceAtLeast(0)
            val b = (a + w).coerceAtMost(n)
            val actualA = (b - w).coerceAtLeast(0)
            ((prefix[b] - prefix[actualA]) / max(1, b - actualA)).toFloat()
        }
    }

    private fun estimateNoiseFloor(env: FloatArray): Float {
        if (env.isEmpty()) return 1e-4f
        if (env.size < (0.18 * TARGET_SR).roundToInt()) {
            val edge = min(env.size / 6, (0.005 * TARGET_SR).roundToInt()).coerceAtLeast(1)
            var minVal = Float.MAX_VALUE
            for (i in 0 until edge) minVal = min(minVal, env[i])
            for (i in env.size - edge until env.size) minVal = min(minVal, env[i])
            return minVal.coerceIn(0.00005f, 0.01f)
        }
        val step = (env.size / 2000).coerceAtLeast(1)
        val sample = ArrayList<Float>(env.size / step + 1)
        var i = 0
        while (i < env.size) {
            sample += env[i]
            i += step
        }
        sample.sort()
        val floor = sample.getOrNull((sample.size * 0.20).toInt()) ?: return 1e-4f
        return floor.coerceIn(0.00005f, 0.02f)
    }

    private fun findPeaks(env: FloatArray, minDistance: Int, minHeight: Float): List<Int> {
        val candidates = ArrayList<Int>()
        for (i in 1 until env.lastIndex) {
            val v = env[i]
            if (v >= minHeight && v >= env[i - 1] && v > env[i + 1]) {
                candidates += i
            }
        }
        if (candidates.size <= 1) return candidates
        val sortedByHeight = candidates.sortedByDescending { env[it] }
        val kept = ArrayList<Int>()
        for (idx in sortedByHeight) {
            if (kept.none { abs(it - idx) < minDistance }) {
                kept += idx
            }
        }
        kept.sort()
        return kept
    }

    internal fun encodePcm16MonoWav(samples: FloatArray, sampleRate: Int = TARGET_SR): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // Mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())

        val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (v in samples) {
            val s = (v * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            pcm.putShort(s)
        }
        out.write(pcm.array())
        return out.toByteArray()
    }

    private fun writeWavAtomic(target: File, samples: FloatArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(encodePcm16MonoWav(samples, TARGET_SR))
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun readExact(input: InputStream, target: ByteArray, length: Int = target.size): Int {
        var total = 0
        while (total < length) {
            val n = input.read(target, total, length - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var left = bytes
        val scratch = ByteArray(4096)
        while (left > 0L) {
            val skipped = input.skip(left)
            if (skipped > 0L) {
                left -= skipped
            } else {
                val n = input.read(scratch, 0, min(scratch.size.toLong(), left).toInt())
                if (n <= 0) break
                left -= n
            }
        }
    }
}
