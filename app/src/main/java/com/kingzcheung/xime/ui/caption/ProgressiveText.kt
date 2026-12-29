package com.kingzcheung.xime.ui.caption

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.MaterialTheme
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.flow.first

/**
 * Elder pacing (user test on a WeChat call, 2026-10-18): ASRInput's 140 ms / 14–40 characters per
 * second was far faster than an elderly reader. Then (user 2026-12-01): 「渐变时间太久了，一句话等3秒才
 * 出来，能不能动态调节速度」 — a fixed 7–16 per second with a 320 ms fade left a whole sentence
 * trickling out long after it was said. The pace now follows the talker: whatever is waiting is
 * written out within about half a second, so slow speech still appears gently a few characters at
 * a time, and a burst (a long sentence finished at once) is out almost immediately.
 */
private const val FADE_MS = 180L
/** A character rewritten by the second pass fades from half strength with a faint accent tint, instead of flashing. */
private const val CORRECTION_MS = 1000L
private const val MIN_RATE = 7f // characters per second
/** Several characters share a tick ([CAPTION_TICK_MS]) above 30 a second; only a backlog over 30 characters takes longer than [CATCH_UP_S]. */
private const val MAX_RATE = 60f
/** Everything waiting is out within this long. */
private const val CATCH_UP_S = .5f
/** Text older than this is shown whole: a reader coming back to the page is not made to wait. */
private const val STALE_MS = 15_000L

/**
 * How much of one sentence is on screen. It belongs to the sentence, not to the block drawing it,
 * so a sentence that moves to another speaker's row or into a merged block keeps its progress.
 * Main thread only.
 */
class Reveal {
    private var text by mutableStateOf("")
    /** Characters of the current text already on screen. */
    var shown by mutableIntStateOf(0)
        private set
    private var revealedAt = LongArray(0)
    private var correctedAt = LongArray(0)

    val backlog: Int get() = text.length - shown

    /**
     * New text for the sentence. Characters already on screen stay where they are; the ones the
     * recognizer changed or inserted among them stay visible and glow, the rest wait their turn.
     */
    fun update(next: String, now: Long) {
        if (next == text) return
        val old = text.substring(0, shown)
        val from = IntArray(next.length) { -1 } // index in old of each kept character
        if (old.isNotEmpty() && next.isNotEmpty()) {
            val lcs = Array(old.length + 1) { IntArray(next.length + 1) }
            for (i in old.length - 1 downTo 0) for (j in next.length - 1 downTo 0)
                lcs[i][j] = if (old[i] == next[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            var i = 0; var j = 0
            while (i < old.length && j < next.length) when {
                old[i] == next[j] -> { from[j] = i; i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> i++
                else -> j++
            }
        }
        val lastKept = from.indices.lastOrNull { from[it] >= 0 } ?: -1
        val visible = if (old.isEmpty()) 0 else maxOf(lastKept + 1, minOf(old.length, next.length))
        val reveal = LongArray(next.length)
        val correct = LongArray(next.length)
        for (j in 0 until visible) {
            val i = from[j]
            if (i >= 0) { reveal[j] = revealedAt[i]; correct[j] = correctedAt[i] }
            else { reveal[j] = 1L; correct[j] = now }
        }
        text = next
        revealedAt = reveal
        correctedAt = correct
        shown = visible
    }

    /** Puts the whole text on screen at once (the user's own replies, old lines). */
    fun showAll() {
        for (i in shown until text.length) revealedAt[i] = 1L
        shown = text.length
    }

    /** The next [count] characters come on screen. */
    fun step(now: Long, count: Int = 1) {
        val next = minOf(shown + count, text.length)
        if (next <= shown) return
        for (i in shown until next) revealedAt[i] = now
        shown = next
    }

    fun alpha(index: Int, now: Long): Float =
        if (index >= revealedAt.size) 1f else ((now - revealedAt[index]).toFloat() / FADE_MS).coerceIn(0f, 1f)

    fun glow(index: Int, now: Long): Float =
        if (index >= correctedAt.size || correctedAt[index] == 0L) 0f
        else 1f - ((now - correctedAt[index]).toFloat() / CORRECTION_MS).coerceIn(0f, 1f)

    /** Neither fading in nor glowing any more: drawn in the plain colour from now on. */
    fun settled(index: Int, now: Long): Boolean = alpha(index, now) >= 1f && glow(index, now) <= 0f

    fun animating(now: Long): Boolean =
        revealedAt.any { it > 1L && now - it < FADE_MS } || correctedAt.any { it > 0L && now - it < CORRECTION_MS }
}

/**
 * Writes the captions out like the desktop ASRInput captions: one character after another in the
 * order they were said, at the pace they arrive (see [CATCH_UP_S]).
 */
@Composable
internal fun RevealTicker(controller: CaptionController) {
    LaunchedEffect(controller) {
        // New text sets when everything waiting must be out; the steps share the time left, so the pace
        // stays even instead of slowing down as the backlog shrinks.
        var deadline = 0L
        var waiting = 0
        while (true) {
            snapshotFlow { controller.segments.any { it.reveal.backlog > 0 } }.first { it }
            val now = System.currentTimeMillis()
            var next: SegmentUi? = null
            var backlog = 0
            for (line in controller.segments) {
                if (line.reveal.backlog <= 0) continue
                val ignored = controller.speakers.any { it.id == line.speakerId && it.ignored }
                if (ignored || (line.confirmed && now - (line.wallMs + line.durationMs) > STALE_MS)) { line.reveal.showAll(); continue }
                if (next == null) next = line
                backlog += line.reveal.backlog
            }
            val line = next ?: continue
            if (backlog > waiting) deadline = now + (CATCH_UP_S * 1000).toLong()
            val step = ((deadline - now).toFloat() / backlog).coerceIn(1000f / MAX_RATE, 1000f / MIN_RATE)
            // Faster than one character a tick: several at once, at the same pace.
            val count = charactersPerTick(step)
            awaitCaptionFrame((step * count).toLong())
            line.reveal.step(System.currentTimeMillis(), count)
            waiting = backlog - count
        }
    }
}

/** How many characters one step writes when each is due every [msPerCharacter]. */
internal fun charactersPerTick(msPerCharacter: Float): Int = Math.round(CAPTION_TICK_MS / msPerCharacter).coerceAtLeast(1)

/**
 * The first [count] characters of [text] as they look at [now]. Settled characters share one span; only the few
 * still fading or glowing get their own. One span per character made every repaint lay out a whole paragraph of
 * up to 240 spans again.
 */
internal fun revealedText(text: String, count: Int, reveal: Reveal, now: Long, base: Color, accent: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < count) {
        if (reveal.settled(i, now)) {
            val from = i
            while (i < count && reveal.settled(i, now)) i++
            withStyle(SpanStyle(color = base)) { append(text, from, i) }
        } else {
            val glow = reveal.glow(i, now)
            // Corrected characters morph in: half strength rising to full, with only a faint accent tint.
            val c = lerp(base, accent, glow * .3f).copy(alpha = base.alpha * reveal.alpha(i, now) * (1f - glow * .5f))
            withStyle(SpanStyle(color = c)) { append(text[i]) }
            i++
        }
    }
}

/** A run of sentences drawn with their reveal progress; [suffix] follows once all of it is out. */
@Composable
internal fun ProgressiveText(segments: List<SegmentUi>, fontSize: TextUnit, lineHeight: TextUnit, color: Color, modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE, softWrap: Boolean = true, suffix: String = "",
    /** Words of a sentence still being said; they settle to [color] once it is final. */
    liveColor: Color = color) {
    val accent = MaterialTheme.colorScheme.primary
    var frame by remember { mutableLongStateOf(0L) }
    val shown = segments.sumOf { it.reveal.shown }
    val text = segments.joinToString("") { it.text }
    // Repaint only while something is still fading in or glowing, and once more when it has settled.
    LaunchedEffect(shown, text) {
        while (segments.any { it.reveal.animating(System.currentTimeMillis()) }) frame = awaitCaptionFrame()
    }
    @Suppress("UNUSED_VARIABLE") val tick = frame
    val now = System.currentTimeMillis()
    var complete = true
    val styled = buildAnnotatedString {
        for (line in segments) {
            val reveal = line.reveal
            val count = minOf(reveal.shown, line.text.length)
            val base = if (line.confirmed) color else liveColor
            append(revealedText(line.text, count, reveal, now, base, accent))
            // Keep reading order: nothing from a later sentence before this one is out.
            if (count < line.text.length) { complete = false; break }
        }
        if (complete) append(suffix)
    }
    Text(styled, fontSize = fontSize, lineHeight = lineHeight, maxLines = maxLines, softWrap = softWrap,
        overflow = TextOverflow.Clip, modifier = modifier, inlineContent = emptyMap<String, InlineTextContent>())
}
