package com.kingzcheung.xime.ui.caption

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.speech.caption.CaptionSpectrum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The sound line shares the keyboard's main thread: what it costs while someone talks is bounded here. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class SoundRibbonRedrawTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private var spectrum by mutableStateOf(FloatArray(CaptionSpectrum.BANDS))
    private var compositions = 0
    private var reads = 0

    private fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            SideEffect { compositions++ }
            SoundRibbon({ reads++; spectrum }, true, Color.White, Modifier.width(300.dp).height(32.dp))
        }
        rule.mainClock.advanceTimeBy(100)
    }

    private fun hear(level: Float) = rule.runOnUiThread {
        spectrum = FloatArray(CaptionSpectrum.BANDS) { level }
        // The clock is driven by hand, so the write is announced by hand too.
        Snapshot.sendApplyNotifications()
    }

    private fun talk(ms: Long) {
        var left = ms
        var level = .3f
        while (left > 0) {
            level = if (level > .4f) .3f else .5f
            hear(level)
            rule.mainClock.advanceTimeBy(33)
            left -= 33
        }
    }

    @Test fun `a new spectrum recomposes nothing and the line moves at most about 30 times a second`() {
        show()
        val before = compositions
        talk(200)
        reads = 0
        val from = rule.mainClock.currentTime
        talk(1000)
        val elapsed = rule.mainClock.currentTime - from // the test clock moves in whole 16 ms frames
        assertEquals("a spectrum must not recompose the row around the line", before, compositions)
        assertTrue("$reads redraws in $elapsed ms", reads in (elapsed / 60).toInt()..(elapsed / 30).toInt())
    }

    @Test fun `silence lets the line settle and then nothing runs`() {
        show()
        talk(300)
        assertTrue("the line never followed the voice", reads > 5)
        hear(0f)
        rule.mainClock.advanceTimeBy(3000)
        reads = 0
        rule.mainClock.advanceTimeBy(3000)
        assertEquals(0, reads)
    }
}
