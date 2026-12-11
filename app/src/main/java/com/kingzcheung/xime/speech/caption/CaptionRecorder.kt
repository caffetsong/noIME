package com.kingzcheung.xime.speech.caption

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import androidx.annotation.RequiresApi
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.util.FileLogger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Caption-mode microphone: VOICE_RECOGNITION, 16 kHz mono PCM16 in 100 ms chunks, the same
 * format the :asr session expects. Independent of the keyboard's capture; the caption page is
 * only open while the keyboard is hidden, and the service refuses a second session anyway.
 *
 * With a [MediaProjection] it records what the phone is playing instead (悬浮字幕, user 11-20):
 * media, games and unlabelled sound, in the same format, so the session cannot tell the two apart.
 * Calls (USAGE_VOICE_COMMUNICATION) are never included by Android; the call caption bar covers those.
 */
internal class CaptionRecorder(
    private val onChunk: (ByteArray) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onFailure: (String) -> Unit,
    private val onChunkRead: (Float) -> Unit = {},
    /** Three spectra per 100 ms chunk, ~33 ms apart, for the sound ribbon. */
    private val onSpectrum: (List<FloatArray>) -> Unit = {},
) {
    private val spectrum = CaptionSpectrum()
    private val room = RoomFloor()
    private val running = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    // start() runs on the caption page's worker, stop() on the main thread.
    /** [projection] null: the microphone; otherwise the sound the phone is playing (Android 10+). */
    @SuppressLint("MissingPermission")
    @Synchronized fun start(projection: MediaProjection? = null): Boolean {
        if (running.get()) return true
        testFeed?.takeIf { projection == null && it.isFile }?.let { return startFeed(it) }
        val what = if (projection == null) "麦克风" else "手机声音"
        // Playback capture: 16 kHz mono is asked for first; a device that refuses it records 48 kHz,
        // which is averaged down three samples to one here (fine for speech, which stays under 8 kHz).
        var factor = 1
        val audio = try {
            if (projection == null) micRecord()
            else if (AndroidPlatform.playbackCapture) {
                val narrow = runCatching { playbackRecord(projection, SAMPLE_RATE) }.getOrNull()
                if (narrow != null && narrow.state == AudioRecord.STATE_INITIALIZED) narrow
                else { narrow?.release(); factor = 3; playbackRecord(projection, SAMPLE_RATE * 3) }
            } else { onFailure("这台手机的系统版本不能抓手机里的声音"); return false }
        } catch (e: Exception) { onFailure("无法打开$what：${e.message}"); return false }
        if (audio.state != AudioRecord.STATE_INITIALIZED) { audio.release(); onFailure("${what}初始化失败"); return false }
        record = audio
        running.set(true)
        try { audio.startRecording() } catch (e: Exception) { stop(); onFailure("无法开始录音：${e.message}"); return false }
        FileLogger.i(TAG, "source=${if (projection == null) "mic" else "playback"} rate=${SAMPLE_RATE * factor}")
        thread = Thread({
            val chunk = ByteArray(CHUNK_BYTES)
            val wide = if (factor > 1) ByteArray(CHUNK_BYTES * factor) else null
            while (running.get()) {
                val read = if (wide == null) audio.read(chunk, 0, chunk.size)
                    else audio.read(wide, 0, wide.size).let { n -> if (n > 0) downsample(wide, n, factor, chunk) else n }
                if (read < 0) { if (running.get()) onFailure("${what}被系统收回"); break }
                if (read == 0) continue
                if (!deliver(chunk, read)) break
            }
        }, "NoIME-CaptionMic").apply { isDaemon = true; start() }
        FileLogger.i(TAG, "recording started")
        return true
    }

    /** One chunk read from the source: level, spectrum, then the session. False when the session broke. */
    private fun deliver(chunk: ByteArray, read: Int): Boolean {
        var peak = 0
        var i = 0
        while (i + 1 < read) {
            val sample = ((chunk[i + 1].toInt() shl 8) or (chunk[i].toInt() and 255)).toShort().toInt()
            if (abs(sample) > peak) peak = abs(sample)
            i += 2
        }
        onLevel(peak / 32768f)
        onChunkRead(peak / 32768f)
        val samples = read / 2
        if (samples >= CaptionSpectrum.SIZE) {
            val hop = (samples - CaptionSpectrum.SIZE) / 2
            onSpectrum(List(3) { room.above(spectrum.bands(chunk, it * hop)) })
        }
        try { onChunk(if (read == chunk.size) chunk.copyOf() else chunk.copyOf(read)) }
        catch (e: Exception) { if (running.get()) onFailure(e.message ?: "字幕会话中断"); return false }
        return true
    }

    /**
     * Debug builds only ([testFeed]): plays a 16 kHz mono PCM16 WAV in real time in place of the
     * microphone, then silence, so a recorded conversation can be replayed on a device or emulator.
     */
    private fun startFeed(file: java.io.File): Boolean {
        val bytes = file.readBytes()
        var at = 12
        var data = 44
        var end = bytes.size
        while (at + 8 <= bytes.size) {
            val size = (bytes[at + 4].toInt() and 255) or ((bytes[at + 5].toInt() and 255) shl 8) or
                ((bytes[at + 6].toInt() and 255) shl 16) or ((bytes[at + 7].toInt() and 255) shl 24)
            if (String(bytes, at, 4, Charsets.US_ASCII) == "data") { data = at + 8; end = minOf(bytes.size, data + size); break }
            at += 8 + size + (size and 1)
        }
        running.set(true)
        FileLogger.i(TAG, "source=feed ${file.name} bytes=${end - data}")
        thread = Thread({
            val chunk = ByteArray(CHUNK_BYTES)
            var offset = data
            val started = android.os.SystemClock.elapsedRealtime()
            var sent = 0L
            while (running.get()) {
                java.util.Arrays.fill(chunk, 0)
                val n = minOf(CHUNK_BYTES, maxOf(0, end - offset))
                if (n > 0) System.arraycopy(bytes, offset, chunk, 0, n)
                offset += CHUNK_BYTES
                if (!deliver(chunk, CHUNK_BYTES)) break
                sent++
                val wait = started + sent * 100 - android.os.SystemClock.elapsedRealtime()
                if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
            }
        }, "NoIME-CaptionFeed").apply { isDaemon = true; start() }
        return true
    }

    @Synchronized fun stop() {
        running.set(false)
        if (record == null) { thread?.let { if (it !== Thread.currentThread()) it.join(500) }; thread = null }
        val audio = record ?: return
        record = null
        try { audio.stop() } catch (_: Exception) { }
        try { audio.release() } catch (_: Exception) { }
        thread?.let { if (it !== Thread.currentThread()) it.join(500) }
        thread = null
        FileLogger.i(TAG, "recording stopped")
    }

    @SuppressLint("MissingPermission")
    private fun micRecord(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val buffer = maxOf(minimum, SAMPLE_RATE * 2 * 2) // two seconds
        return AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buffer)
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun playbackRecord(projection: MediaProjection, rate: Int): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord.Builder()
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(maxOf(minimum, rate * 2 * 2))
            .setAudioPlaybackCaptureConfig(config)
            .build()
    }

    val isRunning: Boolean get() = running.get()

    /** Audio session of the live recording (0 when stopped): matches it in AudioManager's recording list. */
    val sessionId: Int get() = record?.audioSessionId ?: 0

    companion object {
        private const val TAG = "CaptionRecorder"
        const val SAMPLE_RATE = 16000
        const val CHUNK_BYTES = SAMPLE_RATE / 10 * 2 // 100 ms
        /** Debug builds set this to `files/caption-feed.wav` in the app's external folder (pushed with adb). */
        @Volatile internal var testFeed: java.io.File? = null

        /** Mono PCM16 [input] (first [length] bytes) averaged [factor] samples to one into [out]; returns bytes written. */
        internal fun downsample(input: ByteArray, length: Int, factor: Int, out: ByteArray): Int {
            val samples = minOf(length / 2 / factor, out.size / 2)
            for (i in 0 until samples) {
                var sum = 0
                for (k in 0 until factor) {
                    val at = (i * factor + k) * 2
                    sum += ((input[at + 1].toInt() shl 8) or (input[at].toInt() and 255)).toShort().toInt()
                }
                val v = sum / factor
                out[i * 2] = v.toByte(); out[i * 2 + 1] = (v shr 8).toByte()
            }
            return samples * 2
        }
    }
}
