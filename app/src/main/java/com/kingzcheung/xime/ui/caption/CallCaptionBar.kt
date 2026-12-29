package com.kingzcheung.xime.ui.caption

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Why the bar is not listening: the call is on the earpiece or a headset. */
internal enum class CallRoute { Speaker, Earpiece, Headset }

private const val DEFAULT_CALL_FONT = 24
/** Gap between two caption lines (two sentences) in the bar. */
private const val CALL_LINE_GAP = 4

/**
 * How many lines the floating bar and the call caption bar show (user 2026-12-14:「悬浮的时候 通话的时候
 * 显示一行或者两行」): one or two, chosen in 字幕 settings and in the caption page's 「更多」. Two by default;
 * the caption page itself is not affected. It was three before. Read live: changing it updates a bar on screen.
 */
internal object CaptionBarLines {
    val CHOICES = listOf(1, 2)
    const val DEFAULT = 2
    private const val PREFS = "caption_mode"
    private const val KEY = "bar_lines"
    private var cached by mutableIntStateOf(0)
    fun get(context: android.content.Context): Int {
        if (cached == 0) cached = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getInt(KEY, DEFAULT).coerceIn(1, 2)
        return cached
    }
    fun set(context: android.content.Context, lines: Int) {
        val value = lines.coerceIn(1, 2)
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putInt(KEY, value).apply()
        cached = value
    }
    fun label(lines: Int) = if (lines == 1) "一行" else "两行"
}

/**
 * The subtitle bar shown during calls. Only the other party is captioned: the bar listens only while
 * the call is on speakerphone, and the phone holder's remembered voice ("这是我") never shows. New
 * words fade in one by one and older lines glide up; nothing jumps.
 */
@Composable
internal fun CallCaptionBar(controller: CaptionController, route: CallRoute, onDrag: (Float) -> Unit, onClose: () -> Unit,
    /** The caption page's captions floating over other apps (「后台浮窗」), not a call. */
    floating: Boolean = false, onOpen: (() -> Unit)? = null,
    /** The bar became the quiet pill (true) or the full bar again: the host resizes its window. */
    onCompact: ((Boolean) -> Unit)? = null,
    /** Called when a vertical drag finishes so the host can persist the new position. */
    onDragEnd: () -> Unit = {}) {
    var choosing by remember { mutableStateOf<SpeakerUi?>(null) }
    // 悬浮字幕: nothing playing for a few seconds, so the bar steps aside as a small pill.
    val compact = floating && onCompact != null && controller.source == CaptionSource.Playback && controller.quiet &&
        controller.status == CaptionController.Status.Listening && choosing == null
    LaunchedEffect(compact) { onCompact?.invoke(compact) }
    if (compact) QuietPill(onDrag, onDragEnd, onOpen)
    else FullBar(controller, route, onDrag, onDragEnd, onClose, floating, onOpen, choosing, { choosing = it })
}

/** 悬浮字幕 with nothing playing: a dot and a few words; a tap opens the caption page. */
@Composable
private fun QuietPill(onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onOpen: (() -> Unit)?) {
    Row(Modifier.clip(RoundedCornerShape(22.dp)).background(Color.Black.copy(alpha = .72f))
        .pointerInput(Unit) {
            detectVerticalDragGestures(onDragEnd = onDragEnd, onDragCancel = onDragEnd) { change, dy ->
                change.consume()
                onDrag(dy)
            }
        }
        .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
        .padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Color(0xFF8BD38B)))
        Spacer(Modifier.width(8.dp))
        Text("悬浮字幕 · 等声音", color = Color.White, fontSize = 15.sp)
    }
}

@Composable
private fun FullBar(controller: CaptionController, route: CallRoute, onDrag: (Float) -> Unit, onDragEnd: () -> Unit,
    onClose: () -> Unit, floating: Boolean, onOpen: (() -> Unit)?, choosing: SpeakerUi?, setChoosing: (SpeakerUi?) -> Unit) {
    // Answered "不是" once: tapping that voice again does not ask again.
    val notSelf = remember { mutableStateListOf<Int>() }
    val fontSp = CaptionController.FONT_SP[controller.fontLevel]
    val hintSp = fontSp.coerceIn(15, 24)
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.Black.copy(alpha = .74f))
        .pointerInput(Unit) {
            detectVerticalDragGestures(onDragEnd = onDragEnd, onDragCancel = onDragEnd) { change, dy ->
                change.consume()
                onDrag(dy)
            }
        }
        // Floating: a tap on the words goes back to the full caption page.
        .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
        .padding(start = 16.dp, end = 10.dp, top = 7.dp, bottom = 10.dp)) {
        // True horizontal center drag handle across the full bar width.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(width = 28.dp, height = 3.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = .24f)),
        )
        // Reserve clean space on the right for the close button so text never overlaps "×".
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, end = 34.dp)) {
            val hint = when (route) {
                CallRoute.Earpiece -> "开免提后，这里会显示对方说的话"
                CallRoute.Headset -> "戴着耳机时手机听不到对方，请改用免提"
                CallRoute.Speaker -> when {
                    controller.status == CaptionController.Status.Error || controller.status == CaptionController.Status.Held -> controller.message
                    floating && controller.status == CaptionController.Status.Paused -> "字幕已暂停，点击返回字幕页"
                    controller.micTaken -> "麦克风正被其他应用占用，暂时无法识别对方的语音"
                    else -> null
                }
            }
            if (hint != null) Text(hint, color = Color.White, fontSize = hintSp.sp, lineHeight = (hintSp * 1.3f).sp)
            else CallLines(controller, floating, fontSp, onSpeakerTap = { if (it.id !in notSelf) setChoosing(it) })
            choosing?.let { speaker ->
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("这个颜色的话是你自己说的吗？", color = Color.White, fontSize = 18.sp, modifier = Modifier.weight(1f))
                    BarButton("是我，不显示") { controller.markSelf(speaker.id); setChoosing(null) }
                    BarButton("不是") { notSelf += speaker.id; setChoosing(null) }
                }
            }
        }
        Text("×", color = Color.White.copy(alpha = .85f), fontSize = 22.sp,
            modifier = Modifier.align(Alignment.TopEnd).clickable(onClick = onClose).padding(horizontal = 6.dp, vertical = 1.dp))
    }
}

@Composable
private fun CallLines(controller: CaptionController, floating: Boolean, fontSp: Int, onSpeakerTap: (SpeakerUi) -> Unit) {
    RevealTicker(controller)
    val lines = controller.segments.filter { line ->
        line.text.isNotEmpty() && line.speakerId != CaptionController.SELF_SPEAKER &&
            controller.speakers.none { it.id == line.speakerId && it.ignored }
    }.takeLast(8)
    val list = rememberLazyListState()
    val lineHeight = fontSp * 1.3f
    val lineHeightDp = with(LocalDensity.current) { lineHeight.sp.toDp() }
    val shownLines = CaptionBarLines.get(LocalContext.current)
    val emptySp = fontSp.coerceIn(15, 22)
    if (lines.isEmpty()) {
        Text(when {
            !floating -> "通话字幕已开启，对方说的话会显示在这里"
            controller.source == CaptionSource.Playback -> "手机放出说话的声音时，字会显示在这里"
            else -> "字幕在后台继续，说的话会显示在这里"
        },
            color = Color.White.copy(alpha = .8f), fontSize = emptySp.sp, lineHeight = (emptySp * 1.3f).sp)
        return
    }
    val newest = lines.last()
    LaunchedEffect(lines.size, newest.id, newest.reveal.shown, fontSp, shownLines) {
        list.animateScrollToItem(lines.lastIndex, Int.MAX_VALUE / 2)
    }
    // Exactly [shownLines] text lines tall (scaled with fontScale + chosen caption font size), bottom-aligned
    // to the newest words: one line shows only the last line being said, two the last two.
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().height(lineHeightDp * shownLines + (CALL_LINE_GAP * (shownLines - 1)).dp),
        verticalArrangement = Arrangement.spacedBy(CALL_LINE_GAP.dp), userScrollEnabled = false) {
        items(lines.size, key = { lines[it].id }) { index ->
            val line = lines[index]
            val speaker = controller.speakers.firstOrNull { it.id == line.speakerId }
            val showMark = speaker != null && speaker.id != CaptionController.SINGLE_SPEAKER &&
                speaker.id != CaptionController.REPLY_SPEAKER
            CallLine(line, if (showMark) speakerColorOnDark(speaker.colorIndex) else null, lineHeight,
                Modifier.animateItem(fadeInSpec = tween(320), placementSpec = tween(360, easing = FastOutSlowInEasing)),
                onMarkTap = { speaker?.let(onSpeakerTap) }, fontSp = fontSp)
        }
    }
}

/**
 * One caption line. Who spoke is a colour mark, not a "第 x 个人：" label that took half a portrait
 * line (user, 2026-10-24). The mark is the only tap target, so a tap on the words asks nothing.
 */
@Composable
internal fun CallLine(line: SegmentUi, mark: Color?, lineHeight: Float, modifier: Modifier = Modifier, onMarkTap: () -> Unit = {},
    fontSp: Int = DEFAULT_CALL_FONT) {
    val lineHeightDp = with(LocalDensity.current) { lineHeight.sp.toDp() }
    val dotDp = (fontSp * 0.45f).coerceIn(9f, 16f).dp
    val markWidthDp = (fontSp * 0.9f).coerceIn(20f, 32f).dp
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        if (mark != null) {
            Box(Modifier.size(markWidthDp, lineHeightDp).clickable(onClick = onMarkTap), contentAlignment = Alignment.Center) {
                Box(Modifier.size(dotDp).clip(CircleShape).background(mark))
            }
            Spacer(Modifier.width(4.dp))
        }
        ProgressiveText(listOf(line), fontSize = fontSp.sp, lineHeight = lineHeight.sp, color = Color.White,
            suffix = if (!line.confirmed) "…" else "")
    }
}

@Composable
private fun BarButton(text: String, onClick: () -> Unit) {
    Text(text, color = Color.White, fontSize = 18.sp, modifier = Modifier.clip(RoundedCornerShape(10.dp))
        .background(Color.White.copy(alpha = .22f)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp))
}
