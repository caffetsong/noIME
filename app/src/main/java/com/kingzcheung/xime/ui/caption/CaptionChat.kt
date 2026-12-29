package com.kingzcheung.xime.ui.caption

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.ui.theme.MaterialLevel
import com.kingzcheung.xime.ui.theme.VisualStyles
import com.kingzcheung.xime.ui.theme.visualMaterial
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Same speaker with a pause shorter than this → one message (a longer pause starts a new one, so unpunctuated streaming text does not become one wall). */
private const val MESSAGE_GAP_MS = 1_500L
private const val MESSAGE_MAX_CHARS = 120
/**
 * 连续字幕 starts a new paragraph only after a real break (12-07 rework: at 1.5 s every breath made a
 * new block and a conversation read as a pile of fragments).
 */
internal const val PARAGRAPH_GAP_MS = 4_000L
internal const val PARAGRAPH_MAX_CHARS = 240
/** With one voice on the page, the clock is shown again at a paragraph after a silence this long. */
private const val CLOCK_GAP_MS = 60_000L
/** 连续字幕: lines no longer than about this many characters, so the eye finds the next line on a wide tablet. */
private const val READING_MEASURE_EM = 36

private fun messages(controller: CaptionController, continuous: Boolean): List<Turn> {
    val gap = if (continuous) PARAGRAPH_GAP_MS else MESSAGE_GAP_MS
    val longest = if (continuous) PARAGRAPH_MAX_CHARS else MESSAGE_MAX_CHARS
    val turns = ArrayList<Turn>()
    var current = ArrayList<SegmentUi>()
    var speaker: SpeakerUi? = null
    var lastEnd = 0L
    fun flush() {
        if (current.isNotEmpty()) turns.add(Turn(current.first().id, speaker, current))
        current = ArrayList()
    }
    for (line in controller.segments) {
        if (line.text.isEmpty()) continue
        val who = line.speakerId?.let { id -> controller.speakers.firstOrNull { it.id == id } }
        if (who?.ignored == true || !controller.shows(line)) continue
        // A sentence still being said whose voice is not known yet stays with the words before it instead of
        // appearing as a separate 「正在说」 block that jumps away once the voice is known (12-07 rework).
        val pending = continuous && who == null && !line.confirmed && current.isNotEmpty() && speaker?.id != CaptionController.REPLY_SPEAKER
        // 自己写的回复每句一条：连点两句不能拼成“好的是”。拆开的后半句也自成一条。
        val same = pending || current.isNotEmpty() && speaker?.id == who?.id && who?.id != CaptionController.REPLY_SPEAKER && !line.startsMessage &&
            line.wallMs - lastEnd < gap &&
            current.sumOf { it.text.length } + line.text.length <= longest
        if (!same) { flush(); speaker = who }
        current.add(line)
        lastEnd = line.wallMs + line.durationMs
    }
    flush()
    return turns
}

/**
 * The words top to bottom, newest at the bottom, in either look:
 * - [continuous] (连续字幕, default): full-width running text, a name only where the speaker changes;
 * - chat (分人对话): one bubble per message, the reader's own written replies on the right.
 * The page follows the newest words until the reader scrolls back; it stays there while they read
 * ([IDLE_RETURN_MS]) and 「回到最新」 says how many messages came meanwhile.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CaptionChat(controller: CaptionController, fontSp: Int, continuous: Boolean, selection: CaptionSelection, onSpeakerTap: (SpeakerUi) -> Unit,
    onMessageTap: (Turn) -> Unit, onMessageLongPress: (Turn) -> Unit) {
    val turns = messages(controller, continuous)
    // Names only once two voices are on the page: one person talking needs no label (12-07 rework).
    val labelled = turns.mapNotNullTo(HashSet()) { it.speaker?.id }.size >= 2
    val hidden = controller.segments.count { line -> line.text.isNotEmpty() && controller.speakers.any { it.id == line.speakerId && it.ignored } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var touching by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var following by remember { mutableStateOf(true) }
    var glide by remember { mutableStateOf<Job?>(null) }
    var returnRequest by remember { mutableIntStateOf(0) }
    val atBottom by remember { derivedStateOf { !list.canScrollForward } }
    val count = turns.size + if (hidden > 0) 1 else 0

    // A reader who scrolled back stays exactly there (12-07 rework: the 20 s return still pulled people
    // away mid-sentence); 「回到最新」 brings them back, and new words keep arriving meanwhile.
    fun catchUp() {
        if (glide?.isActive == true || count == 0) return
        glide = scope.launch {
            while (!touching && list.canScrollForward) list.animateScrollToItem(count - 1, Int.MAX_VALUE / 2)
            following = true
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { list.layoutInfo.totalItemsCount to (turns.lastOrNull()?.text?.length ?: 0) }
            .collect { if (following) catchUp() }
    }
    LaunchedEffect(count, turns.lastOrNull()?.text) { if (following) catchUp() }
    // The newest bubble grows as its words are written out, after the text itself arrived.
    val newest = turns.lastOrNull()?.segments
    LaunchedEffect(newest?.firstOrNull()?.id, newest?.size) {
        val lines = newest ?: return@LaunchedEffect
        snapshotFlow { lines.sumOf { it.reveal.shown } }.collect { if (following) catchUp() }
    }
    LaunchedEffect(touching) {
        if (touching) { following = false; glide?.cancel() } else if (atBottom) following = true
    }
    LaunchedEffect(returnRequest) { if (returnRequest > 0) catchUp() }
    // How many messages arrived since the reader moved away (shown on 「回到最新」).
    var awayFrom by remember { mutableIntStateOf(-1) }
    LaunchedEffect(following) { awayFrom = if (following) -1 else turns.size }

    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touching = true
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull() ?: break
                if (!change.pressed) break
            }
            touching = false
            lastTouch = System.currentTimeMillis()
        }
    }) {
        if (turns.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("等对方说话，字会出现在这里。", fontSize = fontSp.sp, lineHeight = (fontSp * 1.3f).sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bubbleMax = maxWidth * .86f
            val measure = (fontSp * READING_MEASURE_EM).dp
            // Tap a message: quick bar (复制、朗读、翻译、改字); long-press: every action (user 2026-11-29: long-press
            // copy did not work). Words can still be picked out one by one in 「改字」.
            LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (continuous) 4.dp else 12.dp)) {
                if (hidden > 0) item(key = "hidden") {
                    Text("（电视声 ×$hidden 已折叠）", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(turns.size, key = { turns[it].key }) { index ->
                    val turn = turns[index]
                    val mine = turn.speaker?.id == CaptionController.REPLY_SPEAKER
                    // A new message slides in and the ones above move up smoothly instead of jumping.
                    val placed = Modifier.fillMaxWidth().animateItem(fadeInSpec = androidx.compose.animation.core.tween(320),
                        placementSpec = androidx.compose.animation.core.tween(360, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                    if (continuous) Box(placed, contentAlignment = Alignment.TopCenter) {
                        val previous = turns.getOrNull(index - 1)
                        val newSpeaker = labelled && (previous == null || previous.speaker?.id != turn.speaker?.id)
                        val start = turn.segments.first().wallMs
                        val quietBefore = previous == null || previous.segments.last().let { start - (it.wallMs + it.durationMs) >= CLOCK_GAP_MS }
                        Paragraph(turn, if (labelled) newSpeaker else false, showClock = newSpeaker || (!labelled && quietBefore), labelled,
                            fontSp, selection.has(turn), selection.multi,
                            Modifier.widthIn(max = measure).fillMaxWidth().padding(top = if (index > 0) (if (newSpeaker) 20.dp else 10.dp) else 0.dp),
                            onSpeakerTap, onMessageTap, onMessageLongPress)
                    } else Box(placed, contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                        Message(turn, mine, fontSp, selection.has(turn), selection.multi, Modifier.widthIn(max = bubbleMax), onSpeakerTap,
                            onMessageTap, onMessageLongPress)
                    }
                }
            }
        }
        // Hidden while lines are picked: the picked-line bar sits there.
        AnimatedVisibility(visible = !following && !atBottom && !selection.active, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            val fresh = if (awayFrom < 0) 0 else (turns.size - awayFrom).coerceAtLeast(0)
            CaptionButton(if (fresh > 0) "回到最新（新 $fresh 条）" else "回到最新", icon = Icons.Filled.KeyboardArrowDown,
                emphasis = CaptionEmphasis.Primary) { returnRequest++ }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Message(turn: Turn, mine: Boolean, fontSp: Int, picked: Boolean, multi: Boolean, modifier: Modifier, onSpeakerTap: (SpeakerUi) -> Unit,
    onTap: (Turn) -> Unit, onLongPress: (Turn) -> Unit) {
    val speaker = turn.speaker
    val accent = speaker?.let { speakerAccent(it.colorIndex) } ?: MaterialTheme.colorScheme.outline
    val time = remember(turn.key) { clockFormat.format(Date(turn.segments.first().wallMs)) }
    Column(modifier, horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        // Name line: tap it for "这是谁？".
        Row(Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { speaker?.let(onSpeakerTap) })
            .padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(6.dp))
            Text(speaker?.name ?: "正在说", fontSize = 18.sp, fontWeight = FontWeight.Medium,
                color = if (speaker == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(8.dp))
            Text(time + marksOf(turn.segments), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (multi) {
                Spacer(Modifier.width(8.dp))
                Text(if (picked) "✓ 已选" else "○", fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.size(4.dp))
        // 气泡：半透明的主题容器色 + 键盘同款玻璃质感；自己的回话用强调色容器。
        Row(Modifier.height(IntrinsicSize.Min).clip(RoundedCornerShape(CaptionStyle.Corner))
            .background(if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh.translucent(.86f))
            .visualMaterial(VisualStyles.current, CaptionStyle.Corner, level = MaterialLevel.RAISED)
            .then(if (picked) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(CaptionStyle.Corner)) else Modifier)
            .combinedClickable(onClick = { onTap(turn) }, onLongClick = { onLongPress(turn) })) {
            if (!mine) Box(Modifier.width(6.dp).fillMaxHeight().background(accent))
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                ProgressiveText(turn.segments, fontSize = fontSp.sp, lineHeight = (fontSp * 1.3f).sp,
                    color = if (mine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    suffix = if (turn.live) "…" else "")
                // 「翻译」 asked for on this message: under the words, smaller.
                val translated = translationOf(turn.segments)
                if (translated.isNotEmpty()) androidx.compose.material3.Text(translated, fontSize = (fontSp * .75f).sp,
                    lineHeight = (fontSp * 1f).sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/**
 * 连续字幕: one stretch of one speaker's words as plain running text. With two or more voices on the
 * page the speaker's name (colour and time) heads the paragraph where the speaker changes; with one
 * voice there is no label at all, only the time after a long silence. Words still being said are a
 * shade lighter and settle to full strength when the sentence is final (12-07 rework).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Paragraph(turn: Turn, showName: Boolean, showClock: Boolean, labelled: Boolean, fontSp: Int, picked: Boolean, multi: Boolean,
    modifier: Modifier, onSpeakerTap: (SpeakerUi) -> Unit, onTap: (Turn) -> Unit, onLongPress: (Turn) -> Unit) {
    val speaker = turn.speaker
    val accent = speaker?.let { speakerAccent(it.colorIndex) } ?: MaterialTheme.colorScheme.outline
    val time = remember(turn.key) { clockFormat.format(Date(turn.segments.first().wallMs)) }
    val shape = RoundedCornerShape(12.dp)
    Column(modifier) {
        if (showName && speaker != null) Row(Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { onSpeakerTap(speaker) })
            .padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(6.dp))
            Text(speaker.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.width(8.dp))
            Text(time, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (showClock) Text(time, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(shape)
            .background(if (picked) MaterialTheme.colorScheme.primary.copy(alpha = .12f) else androidx.compose.ui.graphics.Color.Transparent)
            .then(if (picked) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .combinedClickable(onClick = { onTap(turn) }, onLongClick = { onLongPress(turn) })) {
            if (labelled) Box(Modifier.width(3.dp).fillMaxHeight().background(accent.copy(alpha = .7f)))
            Column(Modifier.weight(1f).padding(start = if (labelled) 10.dp else 4.dp, end = 6.dp, top = 2.dp, bottom = 4.dp)) {
                ProgressiveText(turn.segments, fontSize = fontSp.sp, lineHeight = (fontSp * 1.4f).sp,
                    color = MaterialTheme.colorScheme.onSurface, liveColor = MaterialTheme.colorScheme.onSurfaceVariant)
                val translated = translationOf(turn.segments)
                if (translated.isNotEmpty()) androidx.compose.material3.Text(translated, fontSize = (fontSp * .75f).sp,
                    lineHeight = (fontSp * 1f).sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                val marks = marksOf(turn.segments).trim()
                if (marks.isNotEmpty() || multi) Text((if (multi) (if (picked) "✓ 已选  " else "○  ") else "") + marks, fontSize = 13.sp,
                    color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
