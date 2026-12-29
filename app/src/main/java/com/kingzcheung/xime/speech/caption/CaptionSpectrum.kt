package com.kingzcheung.xime.speech.caption

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A log-mel spectrum of the sound (0..1 per band), for the sound line on the caption page: pitch on
 * the mel scale (equal steps sound like equal steps of pitch; speech models use the same axis) and
 * level in dB, mapped onto a fixed window so a quiet room lies flat and speech lifts the line.
 * Mel rather than CQT (user 2026-12-14 asked for mel, CQT or similar, fast and close to hearing): CQT
 * resolves musical notes, which needs long windows at low pitches and costs far more; for a voice at
 * 16 kHz, one 512-point FFT and [BANDS] triangular filters every ~33 ms is the usual choice and cheap.
 * Before 12-14 this was 8 wide log bands, and the line drew every band at least as high as 70% of the
 * loudest, so it only showed loudness.
 */
internal class CaptionSpectrum {
    private val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1))).toFloat() }
    private val windowSum = window.sum()
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    // Twiddles once, not a cos/sin per butterfly.
    private val twiddleRe = FloatArray(SIZE / 2) { cos(-2 * PI * it / SIZE).toFloat() }
    private val twiddleIm = FloatArray(SIZE / 2) { sin(-2 * PI * it / SIZE).toFloat() }
    private val filters: Array<MelFilter> = melFilters()

    /** Bands of [SIZE] PCM16 samples starting at sample [from] of [pcm], low pitch first. */
    fun bands(pcm: ByteArray, from: Int): FloatArray {
        for (i in 0 until SIZE) {
            val at = (from + i) * 2
            val sample = if (at + 1 < pcm.size) ((pcm[at + 1].toInt() shl 8) or (pcm[at].toInt() and 255)).toShort() / 32768f else 0f
            re[i] = sample * window[i]; im[i] = 0f
        }
        fft()
        return FloatArray(BANDS) { b ->
            val filter = filters[b]
            var power = 0f
            for (k in filter.weights.indices) {
                val bin = filter.first + k
                power += filter.weights[k] * (re[bin] * re[bin] + im[bin] * im[bin])
            }
            // Weighted mean power per bin: the same dB scale as a plain bin, whatever the band's width.
            val magnitude = sqrt(power / filter.weightSum) * 2f / windowSum
            val db = 20f * log10(magnitude.coerceAtLeast(1e-9f))
            ((db - FLOOR_DB) / RANGE_DB).coerceIn(0f, 1f)
        }
    }

    private fun fft() {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= SIZE) {
            val step = SIZE / len
            for (start in 0 until SIZE step len) for (k in 0 until len / 2) {
                val wr = twiddleRe[k * step]; val wi = twiddleIm[k * step]
                val a = start + k; val b = a + len / 2
                val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                re[b] = re[a] - xr; im[b] = im[a] - xi
                re[a] += xr; im[a] += xi
            }
            len = len shl 1
        }
    }

    /** One triangular mel filter: weights for FFT bins [first] .. first + weights.size - 1. */
    private class MelFilter(val first: Int, val weights: FloatArray) { val weightSum = weights.sum().coerceAtLeast(1e-6f) }

    private fun melFilters(): Array<MelFilter> {
        val binHz = CaptionRecorder.SAMPLE_RATE.toDouble() / SIZE
        val lo = mel(MIN_HZ); val hi = mel(MAX_HZ)
        // BANDS + 2 equally spaced mel points: each filter rises from one to the next and falls to the third.
        val hz = DoubleArray(BANDS + 2) { hzOfMel(lo + (hi - lo) * it / (BANDS + 1)) }
        return Array(BANDS) { b ->
            val left = hz[b]; val centre = hz[b + 1]; val right = hz[b + 2]
            // Low filters are narrower than a bin: always cover at least the bin nearest the centre.
            val nearest = Math.round(centre / binHz).toInt().coerceIn(1, SIZE / 2)
            val first = minOf(nearest, kotlin.math.ceil(left / binHz).toInt().coerceIn(1, SIZE / 2))
            val last = maxOf(nearest, kotlin.math.floor(right / binHz).toInt().coerceIn(1, SIZE / 2))
            MelFilter(first, FloatArray(last - first + 1) { k ->
                val f = (first + k) * binHz
                val w = if (f <= centre) (f - left) / (centre - left) else (right - f) / (right - centre)
                if (first + k == nearest) maxOf(w, .5).toFloat() else w.coerceIn(0.0, 1.0).toFloat()
            })
        }
    }

    companion object {
        const val SIZE = 512 // 32 ms
        const val BANDS = 32
        private const val MIN_HZ = 80.0
        private const val MAX_HZ = 7600.0
        // Room noise on VOICE_RECOGNITION sits around -75..-65 dBFS per bin; close speech near -30.
        private const val FLOOR_DB = -66f
        private const val RANGE_DB = 36f

        /** HTK mel. */
        internal fun mel(hz: Double) = 2595.0 * log10(1.0 + hz / 700.0)
        internal fun hzOfMel(mel: Double) = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)
    }
}

/**
 * Takes the room out of [CaptionSpectrum]'s bands, so the ribbon lies flat in silence on any
 * microphone. The fixed dB window was tuned on the tablet, whose quiet room sits at the bottom of it;
 * a phone with a hotter microphone (SM-S9180, 2026-10-30) put its room hum well inside the window,
 * and the ribbon stood as a big wave that never moved. Each band keeps a floor that drops quickly to
 * quieter frames and creeps up slowly, so pauses between words reset it while speech stays above it.
 * Bands come out as their height above that floor; a whole frame whose average barely clears its
 * own floor counts as silence (single bands of hum flicker by several dB, the average does not).
 */
internal class RoomFloor(private val bands: Int = CaptionSpectrum.BANDS) {
    private val floor = FloatArray(bands)
    private var meanFloor = 0f
    private var started = false

    fun above(levels: FloatArray): FloatArray {
        val mean = levels.average().toFloat()
        if (!started) {
            levels.copyInto(floor); meanFloor = mean; started = true
        }
        for (b in 0 until bands) floor[b] = follow(floor[b], levels[b])
        meanFloor = follow(meanFloor, mean)
        val open = ((mean - meanFloor - GATE_START) / (GATE_FULL - GATE_START)).coerceIn(0f, 1f)
        return FloatArray(bands) { b -> (levels[b] - floor[b]).coerceAtLeast(0f) * open }
    }

    private fun follow(floor: Float, level: Float) = floor + (level - floor) * if (level < floor) FALL else RISE

    companion object {
        // Per ~33 ms frame: down in about a tenth of a second, up over several seconds.
        private const val FALL = .25f
        private const val RISE = .008f
        // Average above its floor (window units, 36 dB each): below 2.9 dB is the room, 5.8 dB counts fully.
        private const val GATE_START = .08f
        private const val GATE_FULL = .16f
    }
}
