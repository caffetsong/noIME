package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SentimentSatisfied
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.keyboard.GestureAction
import com.kingzcheung.xime.settings.KeysConfigHelper

/** ClearFlow 侧栏与中间 5×6 正交网格的宽度权重（左 1.25 + 中 6 + 右 1.25 = 8.5）。 */
internal const val CLEARFLOW_SIDE_WEIGHT = 1.25f
internal const val CLEARFLOW_GRID_WEIGHT = 6f

/**
 * 窄高侧栏空格竖排显示：ClearFlow 中文全拼显示「拼\n音」，英文显示「英\n文」，
 * 其他中文方案取前两个汉字竖排（如「小\n鹤」「五\n笔」），纯拉丁短名横排保持紧凑。
 */
internal fun verticalSpaceText(displayName: String, isEnglish: Boolean): String {
    if (isEnglish) return "英\n文"
    val clean = displayName.trim()
    if (clean.isEmpty() || clean.equals("ClearFlow", ignoreCase = true) || clean == "雾凇拼音") {
        return "拼\n音"
    }
    val cjk = clean.filter { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
    if (cjk.length >= 2) return "${cjk[0]}\n${cjk[1]}"
    if (cjk.length == 1) return cjk
    return clean.take(4)
}

/**
 * ClearFlow 5×6 正交滑行键盘主体（对应 https://clearflowkeyboard.github.io/）：
 * - 左栏（5 格高）：Shift(1) / 语言切换地球(1) / 左空格(2) / &123(1)
 * - 中间 5×6 正交区：
 *   - 行 1：!  q  w  c  j  ?
 *   - 行 2：y  o  h  e  v  u
 *   - 行 3：x  r  t  a  l  b
 *   - 行 4：f  s  i  n  d  z
 *   - 行 5：☺/,  p  m  g  k  。
 * - 右栏（5 格高）：退格(2) / 右空格(2) / 回车(1)
 */
@Composable
internal fun ClearFlowKeyboardBody(
    rows: List<List<String>>,
    isVoiceDummy: Boolean,
    isShifted: Boolean,
    isAsciiMode: Boolean,
    punctuationFull: Boolean,
    directEnglishPunct: Boolean,
    syllableSplit: Boolean,
    swapModeKeys: Boolean,
    symbolLongPressMs: Long,
    configVersion: Int,
    swipeDownHintsEnabled: Boolean,
    swipeUpHintsEnabled: Boolean,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    specialKeyBackgroundColor: Color,
    specialKeyTextColor: Color,
    keyboardBackgroundColor: Color,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    onKeyPress: (String) -> Unit,
    onKeyPressDown: ((String) -> Unit)?,
    onKeyRelease: ((String) -> Unit)?,
    onCommitText: ((String) -> Unit)?,
    onCommitPunctuation: (String) -> Unit,
    onGestureAction: (GestureAction, String) -> Unit,
    onSwipeStateChange: (SwipeState, Rect) -> Unit,
    shiftKey: @Composable (Modifier) -> Unit,
    languageKey: @Composable (Modifier) -> Unit,
    sideSpaceKey: @Composable (tag: String, Modifier) -> Unit,
    deleteKey: @Composable (Modifier) -> Unit,
    enterKey: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowConfig = KeyboardRowConfig(
        keyBackgroundColor = keyBackgroundColor,
        keyTextColor = keyTextColor,
        keyboardBackgroundColor = keyboardBackgroundColor,
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        shadowShapeRadius = shadowShapeRadius,
    )
    val row0 = rows.getOrElse(0) { listOf("q", "w", "c", "j") }
    val row1 = rows.getOrElse(1) { listOf("y", "o", "h", "e", "v", "u") }
    val row2 = rows.getOrElse(2) { listOf("x", "r", "t", "a", "l", "b") }
    val row3 = rows.getOrElse(3) { listOf("f", "s", "i", "n", "d", "z") }
    val row4 = rows.getOrElse(4) { listOf("p", "m", "g", "k") }

    val exclPrimary = if (punctuationFull) "！" else "!"
    val exclAlternate = if (punctuationFull) "!" else "！"
    val quesPrimary = if (punctuationFull) "？" else "?"
    val quesAlternate = if (punctuationFull) "?" else "？"
    val commaPrimary = if (punctuationFull) "，" else ","
    val commaAlternate = if (punctuationFull) "," else "，"
    val periodPrimary = if (punctuationFull) "。" else "."
    val periodAlternate = if (punctuationFull) "." else "。"

    val primaryModeAction = if (swapModeKeys) "number" else "symbol"
    val alternateModeAction = if (swapModeKeys) "symbol" else "number"
    val alternateModeLabel = if (swapModeKeys) "!@#" else "123"

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("clearflow-keyboard"),
    ) {
        // 左功能栏：Shift(1) + 语言地球(1) + 左空格(2) + &123(1)
        Column(
            modifier = Modifier
                .weight(CLEARFLOW_SIDE_WEIGHT)
                .fillMaxHeight(),
        ) {
            if (isVoiceDummy) {
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f).fillMaxWidth())
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f).fillMaxWidth())
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(2f).fillMaxWidth())
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f).fillMaxWidth())
            } else {
                shiftKey(Modifier.weight(1f).fillMaxWidth())
                languageKey(Modifier.weight(1f).fillMaxWidth())
                sideSpaceKey("clearflow-space-left", Modifier.weight(2f).fillMaxWidth())
                CompositionLocalProvider(LocalKeyboardPunctuation provides null) {
                    SwipeableKeyButton(
                        layoutMode = KeysConfigHelper.getButtonLayout(isAsciiMode),
                        text = "&123",
                        onClick = { onKeyPress(primaryModeAction) },
                        backgroundColor = specialKeyBackgroundColor,
                        textColor = specialKeyTextColor,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("clearflow-mode-key")
                            .semantics { contentDescription = "符号与数字" },
                        swipeText = alternateModeLabel,
                        swipeUpKeyLabel = "",
                        onSwipe = { onKeyPress(alternateModeAction) },
                        onSwipeStateChange = onSwipeStateChange,
                        onPress = { onKeyPressDown?.invoke("mode_change") },
                        onRelease = { onKeyRelease?.invoke("mode_change") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                    )
                }
            }
        }

        // 中间 5×6 正交网格（! q w c j ? / yohevu / xrtalb / fsindz / ☺/, p m g k 。）
        Column(
            modifier = Modifier
                .weight(CLEARFLOW_GRID_WEIGHT)
                .fillMaxHeight(),
        ) {
            // 第 1 行：! | q w c j | ?
            Row(Modifier.fillMaxWidth().weight(1f)) {
                if (isVoiceDummy) {
                    DummyKeyButton(keyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f))
                    DummyKeyboardRow(
                        keys = row0, weightedLetters = false,
                        keyBackgroundColor = keyBackgroundColor.copy(alpha = 0.5f),
                        keyboardBackgroundColor = keyboardBackgroundColor,
                        modifier = Modifier.weight(4f).fillMaxHeight(),
                    )
                    DummyKeyButton(keyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f))
                } else {
                    ClearFlowCornerPunctuationKey(
                        primary = exclPrimary,
                        alternate = exclAlternate,
                        tag = "clearflow-excl-key",
                        isAsciiMode = isAsciiMode,
                        keyBackgroundColor = keyBackgroundColor,
                        keyTextColor = keyTextColor,
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        symbolLongPressMs = symbolLongPressMs,
                        onCommitPunctuation = onCommitPunctuation,
                        onKeyPressDown = onKeyPressDown,
                        onKeyRelease = onKeyRelease,
                        onSwipeStateChange = onSwipeStateChange,
                        modifier = Modifier.weight(1f),
                    )
                    KeyboardRowWithConfig(
                        keys = row0,
                        modifier = Modifier.weight(4f).fillMaxHeight(),
                        onKeyPress = onKeyPress,
                        config = rowConfig,
                        isShifted = isShifted,
                        isAsciiMode = isAsciiMode,
                        onSwipeStateChange = onSwipeStateChange,
                        onKeyPressDown = onKeyPressDown,
                        onKeyRelease = onKeyRelease,
                        swipeDownHintsEnabled = swipeDownHintsEnabled,
                        swipeUpHintsEnabled = swipeUpHintsEnabled,
                        onCommitText = onCommitText,
                        onGestureAction = onGestureAction,
                        configVersion = configVersion,
                    )
                    ClearFlowCornerPunctuationKey(
                        primary = quesPrimary,
                        alternate = quesAlternate,
                        tag = "clearflow-ques-key",
                        isAsciiMode = isAsciiMode,
                        keyBackgroundColor = keyBackgroundColor,
                        keyTextColor = keyTextColor,
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        symbolLongPressMs = symbolLongPressMs,
                        onCommitPunctuation = onCommitPunctuation,
                        onKeyPressDown = onKeyPressDown,
                        onKeyRelease = onKeyRelease,
                        onSwipeStateChange = onSwipeStateChange,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 第 2、3、4 行：6 列纯字母（yohevu / xrtalb / fsindz）
            for (middleRow in listOf(row1, row2, row3)) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (isVoiceDummy) {
                        DummyKeyboardRow(
                            keys = middleRow, weightedLetters = false,
                            keyBackgroundColor = keyBackgroundColor.copy(alpha = 0.5f),
                            keyboardBackgroundColor = keyboardBackgroundColor,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        KeyboardRowWithConfig(
                            keys = middleRow,
                            modifier = Modifier.fillMaxSize(),
                            onKeyPress = onKeyPress,
                            config = rowConfig,
                            isShifted = isShifted,
                            isAsciiMode = isAsciiMode,
                            onSwipeStateChange = onSwipeStateChange,
                            onKeyPressDown = onKeyPressDown,
                            onKeyRelease = onKeyRelease,
                            swipeDownHintsEnabled = swipeDownHintsEnabled,
                            swipeUpHintsEnabled = swipeUpHintsEnabled,
                            onCommitText = onCommitText,
                            onGestureAction = onGestureAction,
                            configVersion = configVersion,
                        )
                    }
                }
            }

            // 第 5 行：☺/, | p m g k | 。
            Row(Modifier.fillMaxWidth().weight(1f)) {
                if (isVoiceDummy) {
                    DummyKeyButton(keyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f))
                    DummyKeyboardRow(
                        keys = row4, weightedLetters = false,
                        keyBackgroundColor = keyBackgroundColor.copy(alpha = 0.5f),
                        keyboardBackgroundColor = keyboardBackgroundColor,
                        modifier = Modifier.weight(4f).fillMaxHeight(),
                    )
                    DummyKeyButton(keyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f))
                } else {
                    ClearFlowCommaEmojiKey(
                        primary = commaPrimary,
                        alternate = commaAlternate,
                        syllableSplit = syllableSplit,
                        isAsciiMode = isAsciiMode,
                        swipeDownHintsEnabled = swipeDownHintsEnabled,
                        keyBackgroundColor = keyBackgroundColor,
                        keyTextColor = keyTextColor,
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        symbolLongPressMs = symbolLongPressMs,
                        onCommitPunctuation = onCommitPunctuation,
                        onOpenEmoji = { onGestureAction(GestureAction.SWITCH_ROUTE, "emoji") },
                        onSyllableSplit = { onKeyPress(SYLLABLE_SEPARATOR) },
                        onKeyPressDown = onKeyPressDown,
                        onKeyRelease = onKeyRelease,
                        onSwipeStateChange = onSwipeStateChange,
                        modifier = Modifier.weight(1f),
                    )
                    KeyboardRowWithConfig(
                        keys = row4,
                        modifier = Modifier.weight(4f).fillMaxHeight(),
                        onKeyPress = onKeyPress,
                        config = rowConfig,
                        isShifted = isShifted,
                        isAsciiMode = isAsciiMode,
                        onSwipeStateChange = onSwipeStateChange,
                        onKeyPressDown = onKeyPressDown,
                        onKeyRelease = onKeyRelease,
                        swipeDownHintsEnabled = swipeDownHintsEnabled,
                        swipeUpHintsEnabled = swipeUpHintsEnabled,
                        onCommitText = onCommitText,
                        onGestureAction = onGestureAction,
                        configVersion = configVersion,
                    )
                    val periodMenu = KeyLongPressCatalog.bottomPunctuationMenu(
                        primary = periodPrimary,
                        alternate = periodAlternate,
                        rightSide = true,
                        asciiMode = directEnglishPunct,
                    )
                    ClearFlowCornerPunctuationKey(
                        primary = periodPrimary,
                        alternate = periodAlternate,
                        tag = "clearflow-period-key",
                        isAsciiMode = isAsciiMode,
                        keyBackgroundColor = keyBackgroundColor,
                        keyTextColor = keyTextColor,
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        symbolLongPressMs = symbolLongPressMs,
                        longPressItems = periodMenu.items,
                        longPressCenterItems = periodMenu.centerItems,
                        onCommitPunctuation = onCommitPunctuation,
                        onKeyPressDown = onKeyPressDown,
                        onKeyRelease = onKeyRelease,
                        onSwipeStateChange = onSwipeStateChange,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 右功能栏：退格(2) + 右空格(2) + 回车(1)
        Column(
            modifier = Modifier
                .weight(CLEARFLOW_SIDE_WEIGHT)
                .fillMaxHeight(),
        ) {
            if (isVoiceDummy) {
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(2f).fillMaxWidth())
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(2f).fillMaxWidth())
                DummyKeyButton(specialKeyBackgroundColor.copy(alpha = 0.5f), Modifier.weight(1f).fillMaxWidth())
            } else {
                deleteKey(Modifier.weight(2f).fillMaxWidth())
                sideSpaceKey("clearflow-space-right", Modifier.weight(2f).fillMaxWidth())
                enterKey(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ClearFlowCornerPunctuationKey(
    primary: String,
    alternate: String,
    tag: String,
    isAsciiMode: Boolean,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    symbolLongPressMs: Long,
    longPressItems: List<String>? = null,
    longPressCenterItems: List<String> = emptyList(),
    onCommitPunctuation: (String) -> Unit,
    onKeyPressDown: ((String) -> Unit)?,
    onKeyRelease: ((String) -> Unit)?,
    onSwipeStateChange: (SwipeState, Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalKeyboardPunctuation provides null) {
        SwipeableKeyButton(
            layoutMode = KeysConfigHelper.getButtonLayout(isAsciiMode),
            followSymbolSwipeDirection = false,
            text = primary,
            onClick = { onCommitPunctuation(primary) },
            backgroundColor = keyBackgroundColor,
            textColor = keyTextColor,
            modifier = modifier.fillMaxHeight().testTag(tag),
            swipeText = alternate,
            swipeUpKeyLabel = if (primary == "。" || primary == ".") alternate else "",
            symbolInputText = alternate,
            onSwipe = { onCommitPunctuation(alternate) },
            onSwipeStateChange = onSwipeStateChange,
            onPress = { onKeyPressDown?.invoke(primary) },
            onRelease = { onKeyRelease?.invoke(primary) },
            onLongPressSelect = if (longPressItems != null) { chosen -> onCommitPunctuation(chosen) } else null,
            longPressItems = longPressItems,
            longPressCenterItems = longPressCenterItems,
            longPressFixedOrder = longPressItems != null,
            longPressMenuFirst = longPressItems != null,
            longPressTimeoutMillis = symbolLongPressMs,
            shadowEnabled = shadowEnabled,
            shadowElevation = shadowElevation,
            shadowShapeRadius = shadowShapeRadius,
        )
    }
}

/** 左下角逗号键：点按输入逗号，上滑或长按打开表情面板（顶部显示表情小图标，与 ClearFlow 原设计一致）。 */
@Composable
private fun ClearFlowCommaEmojiKey(
    primary: String,
    alternate: String,
    syllableSplit: Boolean,
    isAsciiMode: Boolean,
    swipeDownHintsEnabled: Boolean,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    symbolLongPressMs: Long,
    onCommitPunctuation: (String) -> Unit,
    onOpenEmoji: () -> Unit,
    onSyllableSplit: () -> Unit,
    onKeyPressDown: ((String) -> Unit)?,
    onKeyRelease: ((String) -> Unit)?,
    onSwipeStateChange: (SwipeState, Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalKeyboardPunctuation provides null) {
        Box(modifier.fillMaxHeight()) {
            SwipeableKeyButton(
                layoutMode = KeysConfigHelper.getButtonLayout(isAsciiMode),
                followSymbolSwipeDirection = false,
                text = primary,
                onClick = { onCommitPunctuation(primary) },
                backgroundColor = keyBackgroundColor,
                textColor = keyTextColor,
                modifier = Modifier.fillMaxSize().testTag("clearflow-comma-key"),
                swipeText = "表情",
                swipeUpKeyLabel = "",
                onSwipe = { onOpenEmoji() },
                swipeDownText = if (syllableSplit) SYLLABLE_SEPARATOR else alternate,
                swipeDownKeyLabel = if (syllableSplit && swipeDownHintsEnabled) SYLLABLE_SEPARATOR else null,
                onSwipeDown = { if (syllableSplit) onSyllableSplit() else onCommitPunctuation(alternate) },
                onSwipeStateChange = onSwipeStateChange,
                onPress = { onKeyPressDown?.invoke(primary) },
                onRelease = { onKeyRelease?.invoke(primary) },
                longPressItems = listOf("表情", alternate),
                longPressCenterItems = listOf("表情"),
                longPressFixedOrder = true,
                longPressMenuFirst = true,
                onLongPressSelect = { chosen ->
                    if (chosen == "表情") onOpenEmoji() else onCommitPunctuation(chosen)
                },
                longPressTimeoutMillis = symbolLongPressMs,
                shadowEnabled = shadowEnabled,
                shadowElevation = shadowElevation,
                shadowShapeRadius = shadowShapeRadius,
            )
            Icon(
                imageVector = Icons.Outlined.SentimentSatisfied,
                contentDescription = null,
                tint = keyTextColor.copy(alpha = 0.62f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 5.dp)
                    .size(11.dp),
            )
        }
    }
}
