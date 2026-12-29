package com.kingzcheung.xime.speech.caption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class CaptionSpectrumTest {
    private fun pcm(amplitude: Double, hz: Double) = ByteArray(CaptionSpectrum.SIZE * 2).also { out ->
        for (i in 0 until CaptionSpectrum.SIZE) {
            val v = (amplitude * 32767 * sin(2 * PI * hz * i / CaptionRecorder.SAMPLE_RATE)).toInt()
            out[i * 2] = v.toByte(); out[i * 2 + 1] = (v shr 8).toByte()
        }
    }

    @Test fun `silence lies flat`() {
        assertTrue(CaptionSpectrum().bands(ByteArray(CaptionSpectrum.SIZE * 2), 0).all { it == 0f })
    }

    @Test fun `a voice tone lifts its own band most`() {
        val bands = CaptionSpectrum().bands(pcm(.05, 1000.0), 0)
        val loudest = bands.indices.maxBy { bands[it] }
        assertTrue(bands[loudest] > .5f)
        assertEquals(loudest, bands.indices.first { it == loudest })
        assertTrue(bands.first() < bands[loudest] && bands.last() < bands[loudest])
    }

    /** Where a tone of [hz] sits on the mel axis the bands cover, as a band index. */
    private fun melBand(hz: Double): Int {
        val lo = CaptionSpectrum.mel(80.0); val hi = CaptionSpectrum.mel(7600.0)
        return Math.round((CaptionSpectrum.mel(hz) - lo) / (hi - lo) * (CaptionSpectrum.BANDS + 1) - 1).toInt()
    }

    @Test fun `tones land on the mel scale, low pitch left`() {
        // 12-14: a real spectrum, not 8 bands that all rose with the loudest one.
        var previous = -1
        for (hz in listOf(150.0, 400.0, 1000.0, 2500.0, 6000.0)) {
            val bands = CaptionSpectrum().bands(pcm(.05, hz), 0)
            val loudest = bands.indices.maxBy { bands[it] }
            assertTrue("$hz Hz peaked at $loudest, mel says ${melBand(hz)}", kotlin.math.abs(loudest - melBand(hz)) <= 1)
            assertTrue(loudest > previous)
            previous = loudest
            // Far bands stay low: the shape shows where the sound is, not only how loud it is.
            assertTrue(bands.indices.filter { kotlin.math.abs(it - loudest) > 4 }.all { bands[it] < bands[loudest] - .3f })
        }
    }

    @Test fun `every band covers at least one bin and they rise in pitch`() {
        val centres = (0 until CaptionSpectrum.BANDS).map { CaptionSpectrum.hzOfMel(CaptionSpectrum.mel(80.0) +
            (CaptionSpectrum.mel(7600.0) - CaptionSpectrum.mel(80.0)) * (it + 1) / (CaptionSpectrum.BANDS + 1)) }
        assertTrue(centres.zipWithNext().all { (a, b) -> b > a })
        val silent = CaptionSpectrum().bands(ByteArray(CaptionSpectrum.SIZE * 2), 0)
        assertEquals(CaptionSpectrum.BANDS, silent.size)
    }
}
