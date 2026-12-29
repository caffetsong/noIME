package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.service.AuxCodeController

/**
 * 辅助码的笔画 + 声调小键盘（九键、14 键、没选形码表的 26 键按「辅」后盖在键区上）。
 * 给刚打完拼音的那个字补开头几笔、声调，候选马上跟着筛；点「完成」或再按「辅」收起，接着打下一个字。
 * 删除键与主键盘各布局共用 [SwipeableIconKeyButton]：先退辅助码、退空自动回退删拼音，支持按住连删、上滑清空、下滑撤回（12-08）。
 *
 *   一  丨  丿  ⌫
 *   丶  乛  轻  取消
 *   ˉ1 ˊ2 ˇ3 ˋ4
 *   完成（整行）
 */
@Composable
internal fun AuxCodePad(
    onKeyPress: (String) -> Unit,
    onKeyPressDown: ((String) -> Unit)?,
    onKeyRelease: ((String) -> Unit)? = null,
    onDelete: () -> Unit = { onKeyPress("delete") },
    showStrokes: Boolean = true,
    showTones: Boolean = true,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    specialKeyBackgroundColor: Color,
    specialKeyTextColor: Color,
    panelColor: Color,
    modifier: Modifier = Modifier,
) {
    val gap = 4.dp
    val prefs = LocalKeyboardInputPreferences.current
    val strokes = showStrokes || !showTones
    val tones = showTones
    @Composable
    fun RowScope.Key(label: String, key: String, special: Boolean = false, weight: Float = 1f, description: String = label) {
        KeyButton(
            text = label,
            fontSize = 20.sp,
            onClick = { onKeyPress(key) },
            onPress = { onKeyPressDown?.invoke(key) },
            backgroundColor = if (special) specialKeyBackgroundColor else keyBackgroundColor,
            textColor = if (special) specialKeyTextColor else keyTextColor,
            modifier = Modifier.weight(weight).testTag("aux-pad:$key").semantics { contentDescription = description },
        )
    }
    @Composable
    fun RowScope.DeleteKey() {
        SwipeableIconKeyButton(
            icon = rememberVectorPainter(Icons.AutoMirrored.Filled.Backspace),
            onClick = onDelete,
            onLongClick = onDelete,
            onPress = { onKeyPressDown?.invoke("delete") },
            onRelease = { onKeyRelease?.invoke("delete") },
            backgroundColor = specialKeyBackgroundColor,
            iconColor = specialKeyTextColor,
            swipeText = "清空".takeUnless { prefs.hideFunctionKeyHints },
            onSwipe = { onKeyPress("clear_composition") },
            followSymbolSwipeDirection = true,
            upFeedback = KeyFlickFeedback.DELETE,
            swipeUpLabel = "上滑清空",
            downFeedback = KeyFlickFeedback.UNDO,
            swipeDownLabel = "下滑撤回",
            onSwipeUp = { onKeyPress("clear_all") },
            onSwipeDown = { onKeyPress("undo_clear") },
            distanceDelete = prefs.swipeDistanceDelete,
            deleteKey = true,
            modifier = Modifier.weight(1f).fillMaxHeight().testTag("aux-pad:delete").semantics { contentDescription = "删除" },
        )
    }
    Column(
        modifier = modifier.fillMaxSize().background(panelColor).padding(gap).testTag("aux-code-pad"),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (strokes) {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Key("一", "${AuxCodeController.PAD_PREFIX}h", description = "横")
                Key("丨", "${AuxCodeController.PAD_PREFIX}s", description = "竖")
                Key("丿", "${AuxCodeController.PAD_PREFIX}p", description = "撇")
                DeleteKey()
            }
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Key("丶", "${AuxCodeController.PAD_PREFIX}n", description = "点")
                Key("乛", "${AuxCodeController.PAD_PREFIX}z", description = "折")
                if (tones) Key("轻", "${AuxCodeController.PAD_PREFIX}5", description = "轻声")
                Key("取消", AuxCodeController.CANCEL, special = true, description = "清除此字的辅助码")
            }
        }
        if (tones) {
            if (strokes) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Key("ˉ 1声", "${AuxCodeController.PAD_PREFIX}1", description = "第一声")
                    Key("ˊ 2声", "${AuxCodeController.PAD_PREFIX}2", description = "第二声")
                    Key("ˇ 3声", "${AuxCodeController.PAD_PREFIX}3", description = "第三声")
                    Key("ˋ 4声", "${AuxCodeController.PAD_PREFIX}4", description = "第四声")
                }
            } else {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Key("ˉ 1声", "${AuxCodeController.PAD_PREFIX}1", description = "第一声")
                    Key("ˊ 2声", "${AuxCodeController.PAD_PREFIX}2", description = "第二声")
                    Key("ˇ 3声", "${AuxCodeController.PAD_PREFIX}3", description = "第三声")
                    DeleteKey()
                }
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Key("ˋ 4声", "${AuxCodeController.PAD_PREFIX}4", description = "第四声")
                    Key("轻", "${AuxCodeController.PAD_PREFIX}5", description = "轻声")
                    Key("取消", AuxCodeController.CANCEL, special = true, description = "清除此字的辅助码")
                }
            }
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Key("完成", AuxCodeController.DONE, special = true, description = "辅助码打完，接着打拼音")
        }
    }
}
