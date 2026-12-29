package com.kingzcheung.xime.ui.caption

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import com.kingzcheung.xime.speech.caption.CaptionSpectrum
import kotlinx.coroutines.flow.first
import kotlin.math.exp

// Follows a sound within a few frames, falls back over about half a second, so a word stays visible
// instead of flicking once and vanishing.
private const val ATTACK = 32f
private const val RELEASE = 7f
private const val QUIET = .001f
/** Room hum below this stays flat, so a quiet room costs no redraws. */
private const val FLOOR = .06f
/**
 * Level stays absolute (the spectrum's fixed dB window), so quiet, normal and loud speech look
 * different; a curve lifts the middle so normal speech uses most of the height. A linear scale on a
 * 24 dp strip left normal speech a sliver that flicked once and vanished (user 2026-10-27).
 */
// Tablet recordings (2026-10-18): speech frames' loudest band sits at .46-.72 of the window, so .55 is loud.
private const val LOUD = .55f
private const val CURVE = .5f
/** Points across the width; the bands are smoothly joined between them. */
private const val POINTS = 128
/** Share of the half height the loudest band may take, so the shape never touches the strip's edge. */
private const val REACH = .92f
internal fun ribbonLevel(band: Float): Float =
    if (band < FLOOR) 0f else ((band - FLOOR) / (LOUD - FLOOR)).coerceIn(0f, 1f).let { Math.pow(it.toDouble(), CURVE.toDouble()).toFloat() }

/**
 * Sound made visible for a reader who cannot hear it: the log-mel spectrum ([CaptionSpectrum])
 * drawn as a shape mirrored about the divider line, low pitch on the left, high on the right, each
 * band as tall as it is loud (user 2026-12-14: the old 19 sine hairlines only followed loudness).
 * A man's voice opens the left third, an 「s」 the right end; silence leaves the line flat. Purely
 * decorative and touch-transparent; it never animates while the room is quiet.
 *
 * Cheap on purpose: [bands] is read by the animation and never in composition, so a new spectrum (30 a
 * second) recomposes nothing; the line has a layer of its own, so a redraw records this line and not the
 * page around it; and it moves at the caption tick ([awaitCaptionFrame]), not at the screen's refresh rate.
 */
@Composable
internal fun SoundRibbon(bands: () -> FloatArray, active: Boolean, color: Color, modifier: Modifier = Modifier,
    bandCount: Int = CaptionSpectrum.BANDS) {
    val source by rememberUpdatedState(bands)
    val listening by rememberUpdatedState(active)
    val shown = remember(bandCount) { FloatArray(bandCount) }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(shown) {
        var last = 0L
        while (true) {
            // Sleep until there is sound to follow or a shape to let settle.
            if (shown.all { it == 0f }) {
                snapshotFlow { listening && source().any { it > FLOOR } }.first { it }
                last = 0L
            }
            val now = awaitCaptionFrame()
            val dt = if (last == 0L) CAPTION_TICK_MS / 1000f else ((now - last) / 1e9f).coerceIn(0f, .1f)
            last = now
            val goal = if (listening) source() else null
            for (i in shown.indices) {
                val want = ribbonLevel(goal?.getOrNull(i) ?: 0f)
                val speed = if (want > shown[i]) ATTACK else RELEASE
                shown[i] += (want - shown[i]) * (1f - exp(-dt * speed))
                if (want == 0f && shown[i] < QUIET) shown[i] = 0f
            }
            frame = now
        }
    }
    val path = remember { Path() }
    Canvas(modifier.graphicsLayer()) {
        @Suppress("UNUSED_VARIABLE") val tick = frame
        if (shown.isEmpty() || shown.all { it == 0f }) return@Canvas
        val w = size.width; val mid = size.height / 2; val reach = mid * REACH
        fun level(p: Int): Float {
            val t = p.toFloat() / POINTS
            // Band centres sit evenly across the width (equal mel steps); smoothstep between neighbours.
            val position = (t * shown.size - .5f).coerceIn(0f, (shown.size - 1).toFloat())
            val index = position.toInt().coerceAtMost(shown.size - 1)
            val next = (index + 1).coerceAtMost(shown.size - 1)
            val f = position - index
            val energy = shown[index] + (shown[next] - shown[index]) * f * f * (3 - 2 * f)
            // The two ends taper into the line, so the shape never ends in a cliff.
            return energy * smooth(t / .04f) * (1f - smooth((t - .96f) / .04f))
        }
        path.reset()
        path.moveTo(0f, mid)
        for (p in 0..POINTS) path.lineTo(w * p / POINTS, mid - reach * level(p))
        for (p in POINTS downTo 0) path.lineTo(w * p / POINTS, mid + reach * level(p))
        path.close()
        drawPath(path, color.copy(alpha = color.alpha * .75f))
    }
}

private fun smooth(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * (3 - 2 * c) }
