package com.kingzcheung.xime.transcribe

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class AudioChunk(
    val index: Int,
    val startSample: Long,
    val endSample: Long,
) {
    val startMs: Long get() = startSample * 1_000L / TranscribeStore.SAMPLE_RATE
    val endMs: Long get() = endSample * 1_000L / TranscribeStore.SAMPLE_RATE
}

data class DecodedAudioSummary(
    val totalSamples: Long,
    val durationMs: Long,
    val chunks: List<AudioChunk>,
)

/**
 * 音频与视频文件流式解码与静音分块器（MP3 / M4A / WAV / AAC / FLAC / MP4 / MKV 等）。
 *
 * 全程流式解码并重采样为 16 kHz 单声道 16-bit WAV 落盘，同时按能量与静音停顿切成 10–22 秒自然语义块，
 * 即使导入一小时以上的长录音或视频也不会一次性将全部 PCM 装入内存。
 */
internal object AudioFileDecoder {
    private const val TARGET_SR = TranscribeStore.SAMPLE_RATE
    private const val MIN_CHUNK_SAMPLES = 6 * TARGET_SR       // 6s 起允许在自然静音处切分
    private const val IDEAL_CHUNK_SAMPLES = 15 * TARGET_SR    // 15s 后优先寻找短停顿切分
    private const val MAX_CHUNK_SAMPLES = 22 * TARGET_SR      // 22s 硬上限（防长音频特征膨胀）
    private const val MIN_TAIL_SAMPLES = (0.35 * TARGET_SR).toInt()
    private const val FRAME_SAMPLES = 512                     // 32 ms @ 16 kHz

    fun decodeToWavAndChunk(
        context: Context,
        uri: Uri,
        targetWav: File,
        isCancelled: () -> Boolean = { false },
    ): DecodedAudioSummary {
        val segmenter = StreamingChunkSegmenter()
        TranscribeStore.Wav16kWriter(targetWav).use { writer ->
            val handledAsRawWav = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    tryDecodeStandardWavStream(stream, writer, segmenter, isCancelled)
                } ?: false
            }.getOrDefault(false)

            if (!handledAsRawWav) {
                decodeWithMediaCodec(context, uri, writer, segmenter, isCancelled)
            }
            writer.flushHeader()
            val chunks = segmenter.finish(writer.totalSamples)
            return DecodedAudioSummary(
                totalSamples = writer.totalSamples,
                durationMs = writer.totalSamples * 1_000L / TARGET_SR,
                chunks = chunks,
            )
        }
    }

    /** 标准 RIFF/WAVE（16-bit PCM 或 32-bit IEEE Float）快速流式解码通道（无需启动硬件解码器，亦可用于本地测试）。 */
    internal fun tryDecodeStandardWavStream(
        input: InputStream,
        writer: TranscribeStore.Wav16kWriter,
        segmenter: StreamingChunkSegmenter,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val riff = ByteArray(12)
        if (readExact(input, riff) < 12) return false
        val magic = String(riff, 0, 4, Charsets.US_ASCII)
        val wave = String(riff, 8, 4, Charsets.US_ASCII)
        if (magic != "RIFF" || wave != "WAVE") return false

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
                if (readExact(input, fmt) < fmtLen) return false
                if (size > fmtLen) skipFully(input, size - fmtLen)
                if (fmtLen < 16) return false
                val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                audioFormat = bb.short.toInt() and 0xffff
                channels = bb.short.toInt() and 0xffff
                sampleRate = bb.int
                bb.int // byteRate
                bb.short // blockAlign
                bitsPerSample = bb.short.toInt() and 0xffff
            } else if (id == "data") {
                if (channels !in 1..8 || sampleRate !in 4_000..192_000) return false
                val supportedPcm16 = audioFormat == 1 && bitsPerSample == 16
                val supportedFloat32 = audioFormat == 3 && bitsPerSample == 32
                if (!supportedPcm16 && !supportedFloat32) return false

                val bytesPerFrame = channels * (bitsPerSample / 8)
                val resampler = LinearMonoResampler(sampleRate, TARGET_SR)
                val buf = ByteArray(bytesPerFrame * 2048)
                var remaining = size
                while (remaining > 0L && !isCancelled()) {
                    val want = minOf(buf.size.toLong(), remaining).toInt()
                    val aligned = want - (want % bytesPerFrame)
                    if (aligned <= 0) break
                    val got = readExact(input, buf, aligned)
                    if (got < bytesPerFrame) break
                    remaining -= got
                    val frames = got / bytesPerFrame
                    val mono = FloatArray(frames)
                    val bb = ByteBuffer.wrap(buf, 0, frames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                    if (supportedPcm16) {
                        for (f in 0 until frames) {
                            var sum = 0f
                            for (c in 0 until channels) sum += bb.short / 32768f
                            mono[f] = sum / channels
                        }
                    } else {
                        for (f in 0 until frames) {
                            var sum = 0f
                            for (c in 0 until channels) sum += bb.float
                            mono[f] = (sum / channels).coerceIn(-1f, 1f)
                        }
                    }
                    val out16k = resampler.process(mono)
                    if (out16k.isNotEmpty()) {
                        writer.writeFloats(out16k)
                        segmenter.accept(out16k)
                    }
                }
                return true
            } else {
                skipFully(input, size + (size and 1L))
            }
        }
        return false
    }

    private fun decodeWithMediaCodec(
        context: Context,
        uri: Uri,
        writer: TranscribeStore.Wav16kWriter,
        segmenter: StreamingChunkSegmenter,
        isCancelled: () -> Boolean,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (uri.scheme == "file") {
                extractor.setDataSource(requireNotNull(uri.path) { "无效文件路径" })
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

            var resampler = LinearMonoResampler(sampleRate, TARGET_SR)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && !isCancelled()) {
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
                        resampler = LinearMonoResampler(sampleRate, TARGET_SR)
                    }
                    outIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val mono = extractMonoFloats(outBuf, info.size, channels, pcmEncoding)
                            if (mono.isNotEmpty()) {
                                val out16k = resampler.process(mono)
                                if (out16k.isNotEmpty()) {
                                    writer.writeFloats(out16k)
                                    segmenter.accept(out16k)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun extractMonoFloats(
        buffer: ByteBuffer,
        byteCount: Int,
        channels: Int,
        pcmEncoding: Int,
    ): FloatArray {
        val ch = channels.coerceAtLeast(1)
        val ordered = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val frames = byteCount / (4 * ch)
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += ordered.float
                    (sum / ch).coerceIn(-1f, 1f)
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = byteCount / ch
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += ((ordered.get().toInt() and 0xff) - 128) / 128f
                    (sum / ch).coerceIn(-1f, 1f)
                }
            }
            else -> {
                val frames = byteCount / (2 * ch)
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += ordered.short / 32768f
                    sum / ch
                }
            }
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
                val n = input.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
                if (n <= 0) break
                left -= n
            }
        }
    }

    /** 连续流式线性重采样至 16 kHz 单声道。 */
    internal class LinearMonoResampler(
        private val inputRate: Int,
        private val outputRate: Int = TARGET_SR,
    ) {
        private var phase = 0.0
        private var lastSample = 0f
        private var hasLast = false

        fun process(input: FloatArray): FloatArray {
            if (input.isEmpty()) return FloatArray(0)
            if (inputRate == outputRate) return input
            val step = inputRate.toDouble() / outputRate.toDouble()
            val out = FloatArray(((input.size + 2) / step).toInt().coerceAtLeast(1) + 2)
            var outCount = 0
            while (phase < input.size) {
                val idx = phase.toInt()
                val frac = (phase - idx).toFloat()
                val s0 = if (idx == 0 && hasLast && phase < 0.0) lastSample else input[idx.coerceIn(0, input.lastIndex)]
                val s1 = input[(idx + 1).coerceIn(0, input.lastIndex)]
                if (outCount < out.size) {
                    out[outCount++] = s0 + (s1 - s0) * frac
                }
                phase += step
            }
            phase -= input.size
            lastSample = input.last()
            hasLast = true
            return if (outCount == out.size) out else out.copyOf(outCount)
        }
    }

    /**
     * 按 32ms 能量窗口识别自然静音停顿，将长音频流式切分为 10–22 秒语义块：
     * - 6s 以上遇到 >= 480ms 清晰停顿即切块；
     * - 15s 以上遇到 >= 220ms 短停顿即切块；
     * - 到达 22s 强制在最近最安静的窗口处切块，杜绝断在字正中间。
     */
    internal class StreamingChunkSegmenter {
        private val chunks = ArrayList<AudioChunk>()
        private val frameBuf = FloatArray(FRAME_SAMPLES)
        private var frameFill = 0
        private var globalSample = 0L
        private var chunkStartSample = 0L
        private var silenceFrames = 0
        private var quietestSampleInTail = -1L
        private var quietestRms = Float.MAX_VALUE
        private var adaptiveNoiseRms = 0.008f

        fun accept(samples: FloatArray) {
            var offset = 0
            while (offset < samples.size) {
                val copy = minOf(FRAME_SAMPLES - frameFill, samples.size - offset)
                System.arraycopy(samples, offset, frameBuf, frameFill, copy)
                frameFill += copy
                offset += copy
                if (frameFill == FRAME_SAMPLES) {
                    processFrame(frameBuf)
                    frameFill = 0
                }
            }
        }

        private fun processFrame(frame: FloatArray) {
            var sumSq = 0.0
            for (v in frame) sumSq += v * v
            val rms = sqrt(sumSq / frame.size).toFloat()
            if (rms < adaptiveNoiseRms * 1.5f) {
                adaptiveNoiseRms = (adaptiveNoiseRms * 0.96f + rms * 0.04f).coerceIn(0.003f, 0.025f)
            }
            val silenceThreshold = (adaptiveNoiseRms * 2.2f).coerceIn(0.007f, 0.03f)
            val isQuiet = rms <= silenceThreshold
            if (isQuiet) silenceFrames++ else silenceFrames = 0

            val frameEnd = globalSample + FRAME_SAMPLES
            val chunkLen = frameEnd - chunkStartSample

            if (chunkLen >= IDEAL_CHUNK_SAMPLES && rms < quietestRms) {
                quietestRms = rms
                quietestSampleInTail = frameEnd
            }

            val splitHere = when {
                chunkLen >= MIN_CHUNK_SAMPLES && silenceFrames >= 15 -> frameEnd      // >= 480 ms 明显停顿
                chunkLen >= IDEAL_CHUNK_SAMPLES && silenceFrames >= 7 -> frameEnd     // >= 224 ms 呼吸停顿
                chunkLen >= MAX_CHUNK_SAMPLES -> if (quietestSampleInTail > chunkStartSample + MIN_CHUNK_SAMPLES) {
                    quietestSampleInTail
                } else {
                    frameEnd
                }
                else -> -1L
            }

            if (splitHere > chunkStartSample) {
                chunks += AudioChunk(chunks.size, chunkStartSample, splitHere)
                chunkStartSample = splitHere
                silenceFrames = 0
                quietestSampleInTail = -1L
                quietestRms = Float.MAX_VALUE
            }
            globalSample = frameEnd
        }

        fun finish(totalSamples: Long): List<AudioChunk> {
            val end = maxOf(globalSample + frameFill, totalSamples)
            val remaining = end - chunkStartSample
            if (remaining >= MIN_TAIL_SAMPLES || (chunks.isEmpty() && remaining > 0L)) {
                chunks += AudioChunk(chunks.size, chunkStartSample, end)
            } else if (remaining > 0L && chunks.isNotEmpty()) {
                val last = chunks.removeAt(chunks.lastIndex)
                chunks += last.copy(endSample = end)
            }
            return chunks.toList()
        }
    }
}
