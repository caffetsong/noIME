package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.i18n.tr
import com.kingzcheung.xime.ui.keyboard.CornerMode
import com.kingzcheung.xime.ui.keyboard.KeyGesturePlan
import com.kingzcheung.xime.ui.keyboard.KeyGestureSample
import com.kingzcheung.xime.ui.keyboard.KeyOutcome

/**
 * 「角标输入方式」一张卡上画的东西（他 12-18 认可的效果图）：键、上下箭头滑出的字、键右边长按弹的气泡。
 * 全从 [KeyGesturePlan] 来（和键盘同一套解析），这里只管画，不另算结果。
 */
internal data class CornerArt(
    val face: String,
    val upperCorner: String?,
    val lowerCorner: String?,
    val up: String?,
    val down: String?,
    /** 长按弹的那一排，先后和键盘上一样；按满直接出字的只有一格；长按没动作是空的。 */
    val hold: List<String>,
    /** 不挪手松开出第几格。 */
    val holdDefault: Int,
) {
    val bubbleCell: Float get() = if (hold.size > 5) 14.5f else 16f
    private val bubbleWidth: Float get() = if (hold.isEmpty()) 0f else hold.size * bubbleCell + 8f
    /** 图的左右边（键中心是 0），卡里按它居中。 */
    val left: Float get() = if (hold.isEmpty()) -KEY / 2 else -KEY / 2 - CLOCK
    val right: Float get() = if (hold.isEmpty()) KEY / 2 else KEY / 2 + BUBBLE_GAP + bubbleWidth

    companion object {
        const val KEY = 40f
        const val CLOCK = 7.5f
        const val BUBBLE_GAP = 14f
        /** 整张图高：上下箭头和字都占着位置，四张卡的键才在同一高度。 */
        const val HEIGHT = 124f
        const val KEY_Y = 62f
    }
}

/** 「仅长按」的卡只画长按：九键拂动时上下滑出的是字母，不是角标。 */
internal fun cornerArt(sample: KeyGestureSample, plan: KeyGesturePlan, mode: CornerMode): CornerArt {
    fun KeyOutcome.slid() = (this as? KeyOutcome.Commit)?.text.takeIf { mode != CornerMode.LONG_ONLY }
    val long = plan.longPress
    val hold = when (long) {
        is KeyOutcome.Popup -> long.items
        is KeyOutcome.Commit -> listOf(long.text)
        else -> emptyList()
    }
    return CornerArt(sample.label, plan.drawnUpper, plan.drawnLower, plan.up.slid(), plan.down.slid(), hold,
        if (long is KeyOutcome.Popup) long.items.indexOf(long.default).coerceAtLeast(0) else 0)
}

/** 读屏念的、测试核对的那一句，和图上画的同一份数据。 */
@Composable
private fun CornerArt.spoken(): String {
    val up = tr("上滑"); val down = tr("下滑"); val long = tr("长按")
    return listOfNotNull(face, this.up?.let { "$up $it" }, this.down?.let { "$down $it" },
        hold.takeIf { it.isNotEmpty() }?.let { "$long ${it.joinToString(" ")} → ${it[holdDefault]}" }).joinToString(", ")
}

/** [unit]：图上一个单位是几 dp。四张卡用同一个值，键才一样大。 */
@Composable
internal fun CornerModeArt(art: CornerArt, unit: Float, upperShown: Boolean, lowerShown: Boolean, modifier: Modifier = Modifier) {
    val colors = gestureArtColors()
    val measurer = rememberTextMeasurer()
    val spoken = art.spoken()
    Canvas(modifier.fillMaxWidth().height((CornerArt.HEIGHT * unit).dp).semantics { contentDescription = spoken }) {
        val u = unit.dp.toPx()
        val pen = ArtPen(this, measurer, u, Offset(size.width / 2 - (art.left + art.right) / 2 * u, 0f), colors)
        val cy = CornerArt.KEY_Y
        val half = CornerArt.KEY / 2
        val held = art.hold.isNotEmpty()
        pen.box(-half, cy - half, CornerArt.KEY, CornerArt.KEY, 8f, colors.key, if (held) colors.accent else colors.line, if (held) 2f else 1f)
        pen.text(art.face, 0f, cy, if (art.face.length > 2) 14f else if (art.face.length > 1) 16f else 19f, colors.keyInk, CornerArt.KEY - 8f)
        art.upperCorner?.let { pen.text(it, 13f, cy - 12.5f, 9f, colors.corner(upperShown), 12f) }
        art.lowerCorner?.let { pen.text(it, -13f, cy + 13f, 9f, colors.corner(lowerShown), 12f) }
        if (held) pen.clock(-half, cy - half)
        art.up?.let { pen.arrow(0f, cy - half - 3, 0f, cy - half - 13); pen.chip(0f, cy - half - 25, it) }
        art.down?.let { pen.arrow(0f, cy + half + 3, 0f, cy + half + 13); pen.chip(0f, cy + half + 25, it) }
        if (held) pen.bubble(half + CornerArt.BUBBLE_GAP, cy, art)
    }
}

/** 「左右滑选字母」那一行的小图：q ← [qw] → w，用举例那个布局的真键。 */
@Composable
internal fun LetterSlideArt(sample: KeyGestureSample, pair: Pair<String, String>, unit: Float, modifier: Modifier = Modifier) {
    val colors = gestureArtColors()
    val measurer = rememberTextMeasurer()
    val spoken = "← ${pair.first}, → ${pair.second}"
    Canvas(modifier.size((96 * unit).dp, (28 * unit).dp).semantics { contentDescription = spoken }) {
        val pen = ArtPen(this, measurer, unit.dp.toPx(), Offset.Zero, colors)
        pen.text(pair.first, 8f, 14f, 13f, colors.accent, 14f, bold = true)
        pen.arrow(27f, 14f, 18f, 14f)
        pen.box(32f, 1f, 32f, 26f, 6f, colors.key, colors.line, 1f)
        pen.text(sample.label, 48f, 14f, 13f, colors.keyInk, 28f)
        pen.arrow(69f, 14f, 78f, 14f)
        pen.text(pair.second, 88f, 14f, 13f, colors.accent, 14f, bold = true)
    }
}

/** 上下左右滑就是打字的布局（假名九键）：键和四个方向滑出的假名。 */
@Composable
internal fun KanaFlickArt(unit: Float, modifier: Modifier = Modifier) {
    val colors = gestureArtColors()
    val measurer = rememberTextMeasurer()
    Canvas(modifier.size((112 * unit).dp, (112 * unit).dp)) {
        val pen = ArtPen(this, measurer, unit.dp.toPx(), Offset.Zero, colors)
        pen.box(36f, 36f, CornerArt.KEY, CornerArt.KEY, 8f, colors.key, colors.line, 1f)
        pen.text("あ", 56f, 56f, 19f, colors.keyInk, 32f)
        listOf(Offset(18f, 56f) to "い", Offset(56f, 18f) to "う", Offset(94f, 56f) to "え", Offset(56f, 94f) to "お")
            .forEach { (at, kana) -> pen.chip(at.x, at.y, kana, muted = true) }
    }
}

/** 选键盘的小图：外框加几排键，[rows] 是每排几个；[globe] 给「更多」右下角画个地球。 */
@Composable
internal fun KeyboardRowsIcon(rows: List<Int>, globe: Boolean, color: Color, behind: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.width / 48f
        fun at(x: Float, y: Float) = Offset(x * u, y * u)
        drawRoundRect(color, at(1f, 1f), Size(46 * u, 28 * u), CornerRadius(5 * u), Stroke(1.6f * u))
        val rowHeight = 22f / 3
        rows.forEachIndexed { r, count ->
            val cell = (40f - (count - 1) * 1.6f) / count
            repeat(count) { i -> drawRoundRect(color.copy(alpha = color.alpha * 0.8f), at(4 + i * (cell + 1.6f), 4 + r * rowHeight),
                Size(cell * u, (rowHeight - 1.6f) * u), CornerRadius(u)) }
        }
        if (globe) {
            drawCircle(behind, 8.5f * u, at(39f, 21f))
            val line = Stroke(1.3f * u)
            drawCircle(color, 7 * u, at(39f, 21f), style = line)
            drawLine(color, at(32f, 21f), at(46f, 21f), 1.1f * u)
            drawOval(color, at(36f, 14f), Size(6 * u, 14 * u), style = Stroke(1.1f * u))
        }
    }
}

/** 选中的样子，这一页所有选择（选键盘、四种方式、滑动方向）同一套：主题色 2dp 边框加浅底。 */
@Composable
internal fun Modifier.gesturePick(selected: Boolean, shape: Shape, base: Color): Modifier {
    val accent = MaterialTheme.colorScheme.primary
    return clip(shape).background(if (selected) accent.copy(alpha = 0.14f).compositeOver(base) else base)
        .border(2.dp, if (selected) accent else Color.Transparent, shape)
}

private class ArtColors(val key: Color, val keyInk: Color, val line: Color, val accent: Color, val onAccent: Color, val bubble: Color, val ink: Color) {
    fun corner(shown: Boolean) = keyInk.copy(alpha = if (shown) 0.75f else 0.3f)
}

/** 键色、字色取当前主题的真键盘，和底色太接近时拉开（同 [LegendKeyboardColors]）。 */
@Composable
private fun gestureArtColors(): ArtColors {
    val scheme = MaterialTheme.colorScheme
    val palette = com.kingzcheung.xime.ui.theme.LocalKeyboardPalette.current
    val ink = palette?.text?.copy(alpha = 1f) ?: scheme.onSurface
    val key = legendKeyColor(scheme.surface, palette?.key?.copy(alpha = 1f) ?: scheme.surfaceVariant, ink)
    return ArtColors(key, ink, scheme.outlineVariant, scheme.primary, scheme.onPrimary, scheme.surfaceContainerHigh, scheme.onSurface)
}

/** 用图上的单位画，原点在 [origin]。 */
private class ArtPen(val scope: DrawScope, val measurer: TextMeasurer, val u: Float, val origin: Offset, val colors: ArtColors) {
    private fun at(x: Float, y: Float) = Offset(origin.x + x * u, origin.y + y * u)

    fun box(x: Float, y: Float, w: Float, h: Float, radius: Float, fill: Color, line: Color?, lineWidth: Float) = with(scope) {
        drawRoundRect(fill, at(x, y), Size(w * u, h * u), CornerRadius(radius * u))
        if (line != null) drawRoundRect(line, at(x, y), Size(w * u, h * u), CornerRadius(radius * u), Stroke(lineWidth * u))
    }

    /** 以 (x, y) 为中心写字；比 [maxWidth] 宽（自己设的长角标）就缩小，不出格。 */
    fun text(value: String, x: Float, y: Float, size: Float, color: Color, maxWidth: Float, bold: Boolean = false) = with(scope) {
        fun measure(units: Float) = measurer.measure(value, TextStyle(color = color, fontSize = (units * u).toSp(),
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal), softWrap = false, maxLines = 1)
        var laid = measure(size)
        val limit = maxWidth * u
        if (laid.size.width > limit) laid = measure(size * limit / laid.size.width) // p0-ok: 比 limit 宽才进来，宽度不会是 0
        drawText(laid, topLeft = at(x, y) - Offset(laid.size.width / 2f, laid.size.height / 2f))
    }

    fun arrow(x1: Float, y1: Float, x2: Float, y2: Float) = with(scope) {
        val dx = kotlin.math.sign(x2 - x1); val dy = kotlin.math.sign(y2 - y1)
        val path = Path().apply {
            at(x1, y1).let { moveTo(it.x, it.y) }; at(x2, y2).let { lineTo(it.x, it.y) }
            at(x2 - 4 * dx - 4 * dy, y2 - 4 * dy - 4 * dx).let { moveTo(it.x, it.y) }
            at(x2, y2).let { lineTo(it.x, it.y) }
            at(x2 - 4 * dx + 4 * dy, y2 - 4 * dy + 4 * dx).let { lineTo(it.x, it.y) }
        }
        drawPath(path, colors.accent, style = Stroke(2 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    /** 滑出的字。 */
    fun chip(x: Float, y: Float, value: String, muted: Boolean = false) {
        box(x - 10, y - 10, 20f, 20f, 6f, if (muted) colors.bubble else colors.accent.copy(alpha = 0.2f), if (muted) colors.line else colors.accent, 1.2f)
        text(value, x, y, 14f, if (muted) colors.ink else colors.accent, 17f, bold = true)
    }

    /** 键左上角的小钟：这张卡用到长按。 */
    fun clock(x: Float, y: Float) = with(scope) {
        drawCircle(colors.accent, 7.5f * u, at(x, y))
        drawCircle(colors.onAccent, 4.3f * u, at(x, y), style = Stroke(1.4f * u))
        drawLine(colors.onAccent, at(x, y - 2.4f), at(x, y), 1.3f * u, StrokeCap.Round)
        drawLine(colors.onAccent, at(x, y), at(x + 1.7f, y + 1.1f), 1.3f * u, StrokeCap.Round)
    }

    fun bubble(x: Float, y: Float, art: CornerArt) = with(scope) {
        val cell = art.bubbleCell
        drawPath(Path().apply {
            at(x - 6, y).let { moveTo(it.x, it.y) }; at(x + 0.5f, y - 5.5f).let { lineTo(it.x, it.y) }
            at(x + 0.5f, y + 5.5f).let { lineTo(it.x, it.y) }; close()
        }, colors.line)
        box(x, y - 15, art.hold.size * cell + 8, 30f, 8f, colors.bubble, colors.line, 1f)
        art.hold.forEachIndexed { i, item ->
            val cx = x + 4 + cell * i + cell / 2
            val chosen = i == art.holdDefault
            if (chosen) box(cx - (cell - 1) / 2, y - 11, cell - 1, 22f, 5f, colors.accent.copy(alpha = 0.3f), null, 0f)
            text(item, cx, y, 14f, if (chosen) colors.accent else colors.ink, cell - 2.5f, bold = chosen)
        }
    }
}
