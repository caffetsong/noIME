package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.kingzcheung.xime.settings.LetterSwipeBindings
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.i18n.tr
import com.kingzcheung.xime.ui.keyboard.CursorGestureMode
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SymbolInputMode

private val keyLabels = listOf("分词", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")

private val KeyboardInputPreferences.glideOwnsLetters: Boolean
    get() = t9GlideTyping && cursorGesture != CursorGestureMode.KEYBOARD

/** 和 T9LetterKey、SwipeableKeyButton 一致。拂动的三字母键空出下滑，四字母键没有空位。 */
internal fun KeyboardInputPreferences.t9ActionDirection(digit: String): String? = when {
    digit != "1" && glideOwnsLetters -> null
    digit != "1" && t9FlickLetters -> if (digit == "7" || digit == "9") null else "下滑"
    else -> LetterSwipeBindings.directions.getValue(LetterSwipeBindings.lowerDirection(reverseSymbolSwipe))
}

internal fun KeyboardInputPreferences.t9SwipeEditorHint(): String {
    val direction = t9ActionDirection("1")
    return when {
        glideOwnsLetters -> "1 键${direction}可用。2–9 键由滑行占用，可预设动作。"
        t9FlickLetters -> "1 键${direction}，2–6 和 8 键下滑。7、9 键由拂动占用，可预设动作。"
        com.kingzcheung.xime.ui.keyboard.KeySlide.CORNER !in keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9] -> "点按键设置${direction}动作"
        cornerModes[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9] == com.kingzcheung.xime.ui.keyboard.CornerMode.SWIPE_LONG || cornerModes[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9] == com.kingzcheung.xime.ui.keyboard.CornerMode.LONG_ONLY -> "点按键设置${direction}动作，长按输入数字"
        else -> "点按键设置${direction}动作，${if (reverseSymbolSwipe) "上滑" else "下滑"}输入数字"
    }
}

@Composable
internal fun T9SwipeKey(digit: String, direction: String?, actionId: String?, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val action = LetterSwipeBindings.actions[actionId]
    val active = action != null && direction != null
    val letters = tr(keyLabels[digit.toInt() - 1])
    val label = tr(action ?: if (direction == null) "已占用" else "添加动作")
    val description = "$digit $letters，${tr(direction ?: "手势已占用")}，$label"
    Surface(onClick = onClick, shape = RoundedCornerShape(8.dp),
        border = if (active) BorderStroke(1.dp, colors.primary.copy(alpha = 0.55f)) else null,
        color = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (active) colors.onPrimaryContainer else colors.onSurface,
        modifier = modifier.testTag("t9-swipe-key-$digit").semantics { contentDescription = description }) {
        Box(Modifier.heightIn(min = 52.dp).padding(horizontal = 3.dp, vertical = 4.dp)) {
            Text(digit, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.TopEnd).padding(end = 2.dp))
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(letters, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.padding(horizontal = 2.dp))
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    val icon = when {
                        direction == null -> Icons.Outlined.Pause
                        action == null -> Icons.Outlined.Add
                        direction == "上滑" -> Icons.Outlined.ArrowUpward
                        else -> Icons.Outlined.ArrowDownward
                    }
                    Icon(icon, null, Modifier.size(if (action == null && direction != null) 15.dp else 12.dp),
                        tint = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant)
                    if (action != null || direction == null) {
                        Text(label,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, textAlign = TextAlign.Center,
                            color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun actionIcon(id: String) = when (id) {
    "select_all" -> Icons.Outlined.SelectAll
    "copy" -> Icons.Outlined.ContentCopy
    "cut" -> Icons.Outlined.ContentCut
    "paste" -> Icons.Outlined.ContentPaste
    "clipboard" -> Icons.AutoMirrored.Outlined.Assignment
    "undo" -> Icons.AutoMirrored.Outlined.Undo
    "home" -> Icons.Outlined.VerticalAlignTop
    "end" -> Icons.Outlined.VerticalAlignBottom
    "expand_candidates" -> Icons.Outlined.ExpandMore
    "clear_composition" -> Icons.Outlined.Clear
    "hide_keyboard" -> Icons.Outlined.KeyboardHide
    else -> Icons.Outlined.VerticalAlignBottom
}

@Composable
internal fun T9SwipeActionPicker(
    digit: String, direction: String?, current: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("t9-swipe-picker")) {
            Column(Modifier.padding(20.dp)) {
                Text(if (direction == null) "$digit 键预设动作" else "$digit 键${direction}动作",
                    style = MaterialTheme.typography.titleLarge)
                if (direction == null) Text("当前手势已占用，关闭后生效", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(16.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in LetterSwipeBindings.actions.entries.chunked(2)) {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((id, title) in row) {
                                val selected = current == id
                                Surface(selected = selected, onClick = { onPick(id) },
                                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("t9-swipe-action-$id"),
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface) {
                                    Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                                        Icon(if (selected) Icons.Outlined.Check else actionIcon(id), null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (current != null) TextButton(onClick = { onPick(null) }, modifier = Modifier.testTag("t9-swipe-reset")) {
                        Text("恢复默认")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("取消") }
                }
            }
        }
    }
}
