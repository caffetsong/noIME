package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.abs

internal fun sentenceDragRange(dragged: Boolean, first: Int, last: Int): IntRange? =
    if (dragged && last != first) minOf(first, last)..maxOf(first, last) else null

/** On a held sentence, an upward movement chooses one character. A range already started stays a range. */
internal fun Modifier.sentenceCandidateGesture(
    text: String,
    allowSingle: Boolean,
    textLayout: () -> TextLayoutResult?,
    magnify: (Offset) -> Unit,
    preview: (IntRange?) -> Unit,
    select: (Int, Int) -> Unit,
    showMenu: () -> Unit,
    pointOffset: () -> Offset = { Offset.Zero },
): Modifier = pointerInput(text, allowSingle) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        val layout = textLayout()
        // 空句子或文字布局未就绪：直接出菜单（不吞长按）。
        if (text.isEmpty() || layout == null) {
            showMenu()
            return@awaitEachGesture
        }
        fun localPoint(raw: Offset): Offset {
            val origin = pointOffset()
            return Offset(
                minOf(maxOf(raw.x - origin.x, 0f), layout.size.width.toFloat().coerceAtLeast(1f) - 1f),
                minOf(maxOf(raw.y - origin.y, 0f), layout.size.height.toFloat().coerceAtLeast(1f) - 1f),
            )
        }
        fun characterAt(point: Offset): Int {
            val local = localPoint(point)
            val offset = layout.getOffsetForPosition(local).coerceIn(0, text.lastIndex)
            val hit = if (offset > 0 && layout.getBoundingBox(offset - 1).contains(local)) offset - 1 else offset
            return if (hit > 0 && text[hit].isLowSurrogate() && text[hit - 1].isHighSurrogate()) hit - 1 else hit
        }
        val first = characterAt(down.position)
        var range: IntRange? = null
        var lift: Float? = null
        var released = false
        magnify(localPoint(held.position))
        try {
            do {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                val delta = change.position - down.position
                val lifting = allowSingle && range == null && -delta.y > abs(delta.x)
                if (lift == null && lifting && -delta.y >= 2f * viewConfiguration.touchSlop) {
                    lift = -delta.y
                }
                val liftOffset = lift
                // Keep the lens on the original text row as the finger rises above it.
                val point = if (liftOffset == null) change.position else change.position + Offset(0f, liftOffset)
                val next = characterAt(point)
                val across = sentenceDragRange(!lifting && delta.getDistance() >= viewConfiguration.touchSlop, first, next)
                val selection = when {
                    liftOffset != null -> next until next + Character.charCount(text.codePointAt(next))
                    across != null -> across.first until across.last + Character.charCount(text.codePointAt(across.last))
                    else -> range
                }
                if (selection != range) {
                    range = selection
                    preview(selection)
                }
                magnify(if (liftOffset != null) layout.getBoundingBox(next).center else localPoint(point))
                change.consume()
                released = !change.pressed
            } while (!released)
        } finally {
            preview(null)
            magnify(Offset.Unspecified)
        }
        if (released) {
            val chosen = range
            if (chosen == null) showMenu() else select(chosen.first, chosen.last + 1)
        }
    }
}

/** 首选里 [start, end) 这一段是不是不止一个字（按码点数，补充平面字算一个）；拿不到首选时按 UTF-16 长度。 */
internal fun spansSeveralCharacters(sentence: String?, start: Int, end: Int): Boolean =
    if (sentence != null && start in 0..end && end <= sentence.length) sentence.codePointCount(start, end) > 1
    else end > start + 1

/**
 * 九键能换同音字的字在首选里的位置（UTF-16 下标）：只算汉字；九键按字换读音只认一个 char 的字，
 * 补充平面的生僻字（𠮷）、字母、数字、标点不给换。
 */
internal fun t9SwappableCharacters(sentence: String): List<IntRange> = buildList {
    var index = 0
    while (index < sentence.length) {
        val codePoint = sentence.codePointAt(index)
        val size = Character.charCount(codePoint)
        if (size == 1 && Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) add(index until index + 1)
        index += size
    }
}
