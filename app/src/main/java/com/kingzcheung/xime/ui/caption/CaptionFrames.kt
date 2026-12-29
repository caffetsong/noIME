package com.kingzcheung.xime.ui.caption

import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay

/**
 * How often anything on the caption surfaces that moves by itself (the sound line, characters being written
 * out and fading in) may redraw: about 30 times a second, whatever the screen's refresh rate.
 *
 * While someone talks these never rest, and they share the main thread with the keyboard. Redrawing on every
 * vsync of a 120 Hz tablet kept that thread busy without a pause: on 1.16.11 the page drew about 43 frames a
 * second for 43 minutes, half of them over 24 ms against a budget of 8 (SM-X800, 2026-12-14). The spectrum
 * itself only arrives every 33 ms, so more frames showed nothing new.
 */
internal const val CAPTION_TICK_MS = 33L
/** The wait ends a little early; the next vsync completes the tick on 60, 90 and 120 Hz screens alike. */
private const val VSYNC_SLACK_MS = 8L

/**
 * Waits [afterMs] (never less than one tick) and then for the next frame. The frame clock stands still while the
 * page is stopped, so nothing here runs for a page nobody sees.
 */
internal suspend fun awaitCaptionFrame(afterMs: Long = CAPTION_TICK_MS): Long {
    delay(afterMs.coerceAtLeast(CAPTION_TICK_MS) - VSYNC_SLACK_MS)
    return withFrameNanos { it }
}
