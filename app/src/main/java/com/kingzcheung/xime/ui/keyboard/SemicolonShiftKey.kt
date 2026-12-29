package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import com.kingzcheung.xime.settings.KeysConfigHelper

/**
 * 双拼编码打了单数个键（声母或零声母的第一键已经打了，正等韵母）。分隔符 ' 和空格不算键。
 * 「ing 放在 Shift 键上」开着时，这时左下角的 Shift 键换成 ing。
 */
internal fun awaitsDoublePinyinFinal(input: String): Boolean =
    input.count { it != '\'' && it != ' ' } % 2 == 1

/**
 * 候选栏右侧是否显示「辅」按钮（音码方案 × 辅助码方案 × 触发方式解耦）：
 * - 开启形码表（小鹤形码 / 自然码辅助码）、双拼直接辅助、`;` 分号引导、大写字母触发或数字直接打声调，均**不会**强制显示「辅」；
 * - 仅当用户显式开启「候选栏显示『辅』键」（[chipTriggerEnabled]），且当前至少有一项可通过「辅」输入的辅助码（[strokeToneEnabled] 或 [shapeAuxActive]）时，
 *   在中文拼音组词中显示「辅」；
 * - 补码会话开着（[auxCodeOpen]）时也只在开了这个开关时显示，以便收起；用 `;` 引导、大写字母、数字声调打开的补码不出「辅」键，
 *   组字区的「辅 …」标签照常显示补了什么（12-13 他：「没开双拼、开了小鹤形码，怎么还显示『辅』」——分号引导在选了形码表后默认开，
 *   组词中按 ; 或从角标打 ；会打开补码，以前这里先看 [auxCodeOpen] 就强制出了「辅」键）。
 */
internal fun auxCodeChipShown(
    layoutSupports: Boolean,
    isAsciiMode: Boolean,
    isComposing: Boolean,
    inputText: String,
    auxCodeOpen: Boolean,
    chipTriggerEnabled: Boolean,
    strokeToneEnabled: Boolean,
    shapeAuxActive: Boolean,
): Boolean {
    if (!layoutSupports || isAsciiMode || !chipTriggerEnabled) return false
    if (auxCodeOpen) return true
    if (!strokeToneEnabled && !shapeAuxActive) return false
    return isComposing && inputText.isNotEmpty()
}

/** 展开候选页底部「笔画筛选」行仅在开启了「笔画与声调辅助」或「键盘滑动 › 笔画辅助」时显示，关闭后不出现。 */
internal fun expandedStrokeFilterShown(
    isAsciiMode: Boolean,
    showHandwritingCandidates: Boolean,
    hasStrokeTable: Boolean,
    isChinese: Boolean,
    strokeToneEnabled: Boolean,
    strokeAssistSlideEnabled: Boolean,
): Boolean = !isAsciiMode && !showHandwritingCandidates && hasStrokeTable &&
    isChinese && (strokeToneEnabled || strokeAssistSlideEnabled)

/**
 * 左下角那一格：[ingActive] 为真时是 ing 键（点按送分号，微软双拼的 ing）；否则是平常的 [shift]。
 * 状态在这里读，打字时只重组这一格，不重组整个键盘。
 */
@Composable
internal fun SemicolonShiftKey(
    ingActive: State<Boolean>?,
    onKeyPress: (String) -> Unit,
    onKeyPressDown: ((String) -> Unit)?,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    shift: @Composable () -> Unit,
) {
    if (ingActive?.value == true) {
        SwipeableKeyButton(
            text = "ing",
            onClick = { onKeyPress(";") },
            // Same press-down feedback (vibration, sound) as the letter keys; GitHub #180.
            onPress = { onKeyPressDown?.invoke(";") },
            backgroundColor = backgroundColor,
            textColor = textColor,
            modifier = modifier.fillMaxHeight().testTag("shift-key-ing"),
            shadowEnabled = shadowEnabled,
            shadowElevation = shadowElevation,
            shadowShapeRadius = shadowShapeRadius,
        )
    } else shift()
}

/**
 * 微软双拼的分号键：没在打字时点它按全角／半角设置出标点（ImeKeyRouter.semicolonPunctuation），
 * 全角时键面写「；」，和上屏的一样；打字中照旧是 ing。其他方案、英文键盘的分号键不变。
 */
@Composable
internal fun semicolonKeyLabel(key: String, isAsciiMode: Boolean, label: String): String =
    if (key == ";" && label == ";" && LocalKeyboardPunctuation.current?.full == true &&
        KeysConfigHelper.semicolonIsCode(isAsciiMode)) "；" else label
