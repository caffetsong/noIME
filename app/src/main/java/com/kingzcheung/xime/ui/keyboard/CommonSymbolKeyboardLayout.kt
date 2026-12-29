package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.util.FileLogger
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.kingzcheung.xime.keyboard.KeyboardDimensions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 符号键：同一键在中文模式输出全角、英文模式输出半角（per-key 模型） */
internal data class SymbolKey(val full: String, val ascii: String)

private val row2Keys = listOf(
    SymbolKey("＠", "@"),
    SymbolKey("＃", "#"),
    SymbolKey("＄", "$"),
    SymbolKey("＆", "&"),
    SymbolKey("＿", "_"),
    SymbolKey("－", "-"),
    SymbolKey("＋", "+"),
    SymbolKey("（", "("),
    SymbolKey("）", ")"),
    SymbolKey("／", "/"),
)

private val row3Keys = listOf(
    SymbolKey("＊", "*"),
    SymbolKey("，", ","),
    SymbolKey("“", "\""),
    SymbolKey("’", "'"),
    SymbolKey("。", "."),
    SymbolKey("！", "!"),
    SymbolKey("？", "?"),
)

/** 当前模式下的显示/输出字符 */
private fun SymbolKey.resolve(asciiMode: Boolean): String = if (asciiMode) ascii else full

/** `!@#` 常用符号页字符键：点按输出键面字符；数字键长按出上标/分数（A45a），别的符号键长按不弹，同 1.16.11。 */
@Composable
private fun CommonSymbolKey(
    text: String,
    colIndex: Int,
    colCount: Int,
    asciiMode: Boolean,
    onKeyPress: (String) -> Unit,
    onCommitVariant: (String) -> Unit,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    modifier: Modifier,
    onKeyPressDown: ((String) -> Unit)?,
    onSwipeStateChange: (SwipeState, Rect) -> Unit,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    fontSize: TextUnit,
) {
    val menu = KeyLongPressCatalog.commonSymbolMenu(text, asciiMode, colIndex, colCount)
    if (menu == null) {
        KeyButton(
            text = text,
            onClick = { onKeyPress(text) },
            backgroundColor = keyBackgroundColor,
            textColor = keyTextColor,
            modifier = modifier.testTag("common-symbol:$text"),
            onPress = { onKeyPressDown?.invoke(text) },
            shadowEnabled = shadowEnabled,
            shadowElevation = shadowElevation,
            shadowShapeRadius = shadowShapeRadius,
            fontSize = fontSize,
        )
        return
    }
    SwipeableKeyButton(
        text = text,
        isTypingKey = text.singleOrNull()?.isDigit() == true,
        onClick = { onKeyPress(text) },
        backgroundColor = keyBackgroundColor,
        textColor = keyTextColor,
        modifier = modifier.testTag("common-symbol:$text"),
        onPress = { onKeyPressDown?.invoke(text) },
        // 数字键右上角标长按默认出的上标（和数字行、123 页同一条，他 12-14）；别的符号键不标。
        badgeText = KeyLongPressCatalog.digitDefaultSuperscript(text),
        longPressItems = menu?.items,
        longPressCenterItems = menu?.centerItems.orEmpty(),
        longPressFixedOrder = true,
        longPressMenuFirst = menu != null,
        longPressTimeoutMillis = LocalKeyboardInputPreferences.current.symbolLongPressMs,
        onLongPressSelect = onCommitVariant,
        onSwipeStateChange = onSwipeStateChange,
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        shadowShapeRadius = shadowShapeRadius,
        fontSize = fontSize,
    )
}

@Composable
fun CommonSymbolKeyboardLayout(
    onKeyPress: (String) -> Unit,
    isAsciiMode: Boolean,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    specialKeyBackgroundColor: Color,
    bubbleBackgroundColor: Color = specialKeyBackgroundColor,
    keyboardBackgroundColor: Color = Color.Transparent,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    keyCornerRadius: Dp = 8.dp,
    keySpacingX: Dp? = null,
    keySpacingY: Dp? = null,
    modifier: Modifier = Modifier,
    onKeyPressDown: ((String) -> Unit)? = null,
    isFloatingMode: Boolean = false,
    specialKeyTextColor: Color = Color.White,
    /** 进入面板时的初始模式（来自 ascii 记忆状态机），为 null 时退回 [isAsciiMode]。 */
    initialAsciiMode: Boolean? = null,
    /** 回车键动作名（换行、发送、搜索等），与主键盘同一来源，决定回车键图标。 */
    enterKeyText: String = "回车",
) {
    KeyboardKeySpacingScope(modifier, policy = KeyVisualPolicy.Qwerty,
        allowShrink = isFloatingMode, applyGutter = true,
        growthSpacing = keySpacingX?.value to keySpacingY?.value) { bodyModifier ->
    var localAsciiMode by remember(initialAsciiMode) { mutableStateOf(initialAsciiMode ?: isAsciiMode) }

    val configuration = LocalConfiguration.current
    val isLandscape = !isFloatingMode && configuration.screenWidthDp > configuration.screenHeightDp
    val isDarkTheme = keyTextColor == Color(0xFFE8EAED)
    val swipeBubble = rememberSwipeBubbleController()
    var keyboardBounds by remember { mutableStateOf(Rect(0f, 0f, 0f, 0f)) }
    val liveKeyboardBounds = remember { LiveBounds() }
    val longPressMenuKeyboard: () -> Rect = remember(liveKeyboardBounds) { { liveKeyboardBounds.current(keyboardBounds, "keyboard") } }

    fun processSwipeState(state: SwipeState, bounds: Rect) {
        // 按键和键盘都按这一刻的位置算，见 [LiveBounds]。
        val origin = liveKeyboardBounds.current(keyboardBounds, "keyboard")
        swipeBubble.update(
            state,
            Rect(
                left = bounds.left - origin.left,
                top = bounds.top - origin.top,
                right = bounds.right - origin.left,
                bottom = bounds.bottom - origin.top,
            )
        )
    }


    // 键缝动效的光层（默认关，关着时是 null）。
    val gapLight = rememberKeyGapLight()

    val resolvedCornerRadius = com.kingzcheung.xime.ui.theme.currentThemeLook()
        ?.resolveCornerRadius(keyCornerRadius, LocalKeyboardKeyVisualMetrics.current.capShortEdge)
        ?: com.kingzcheung.xime.ui.theme.KeyShapes.current.radius(keyCornerRadius)
    CompositionLocalProvider(LocalKeyCornerRadius provides resolvedCornerRadius, LocalLongPressMenuKeyboard provides longPressMenuKeyboard,
        LocalKeyGapLight provides gapLight) {
    Box(
        modifier = bodyModifier
            .fillMaxWidth()
            .fillMaxHeight()
            .onGloballyPositioned { coordinates ->
                keyboardBounds = coordinates.boundsInRoot()
                liveKeyboardBounds.coordinates = coordinates
            }
            .padding(bottom = if (isFloatingMode || isLandscape) 0.dp else 0.dp),
    ) {
        // 键缝动效的光层：最先画 = 在所有键帽底下，只从键缝里露出来。
        KeyGapLightLayer(gapLight, Modifier.matchParentSize())
        KeyboardSwipeBubbleOverlay(swipeBubble, bubbleBackgroundColor, keyTextColor, specialKeyTextColor, keyboardBounds.width)
        val commitVariant = LocalKeyboardInputActions.current.onCommitExactText
            ?: LocalKeyboardInputActions.current.onCommitText ?: onKeyPress
        Column(Modifier.fillMaxSize()) {
        LocalKeyboardInputPreferences.current.symbolsFor(SideSymbolTarget.COMMON)?.let { symbols ->
            FixedSymbolStrip(symbols, commitVariant)
        }
        Box(Modifier.weight(1f)) {
        if (isLandscape) {
            CommonSymbolLandscapeContent(
                onKeyPress = onKeyPress,
                onCommitVariant = commitVariant,
                row2Keys = row2Keys,
                row3Keys = row3Keys,
                keyBackgroundColor = keyBackgroundColor,
                keyTextColor = keyTextColor,
                specialKeyBackgroundColor = specialKeyBackgroundColor,
                shadowEnabled = shadowEnabled,
                shadowElevation = shadowElevation,
                shadowShapeRadius = shadowShapeRadius,
                onKeyPressDown = onKeyPressDown,
                onSwipeStateChange = { state, bounds -> processSwipeState(state, bounds) },
                specialKeyTextColor = specialKeyTextColor,
                isAsciiMode = localAsciiMode,
                onToggleAsciiMode = {
                    FileLogger.i("XimeKeyboard", "panel En key tapped (landscape): localAsciiMode=$localAsciiMode -> ${!localAsciiMode}, uiAscii=$isAsciiMode")
                    localAsciiMode = !localAsciiMode
                    onKeyPress("ime_switch")
                },
                keySpacingX = keySpacingX,
                keySpacingY = keySpacingY,
                enterKeyText = enterKeyText,
            )
        } else {
            CompositionLocalProvider(
                LocalKeyVisualPadding provides PaddingValues(
                    horizontal = keySpacingX ?: 2.dp,
                    vertical = keySpacingY ?: 2.dp,
                )
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(bottom = KeyboardGridBottomMargin),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            (0..9).forEach { n ->
                                val digit = ((n + 1) % 10).toString()
                                CommonSymbolKey(
                                    text = digit,
                                    colIndex = n,
                                    colCount = 10,
                                    asciiMode = localAsciiMode,
                                    onKeyPress = onKeyPress,
                                    onCommitVariant = commitVariant,
                                    keyBackgroundColor = keyBackgroundColor,
                                    keyTextColor = keyTextColor,
                                    modifier = Modifier.weight(1f),
                                    onKeyPressDown = onKeyPressDown,
                                    onSwipeStateChange = ::processSwipeState,
                                    shadowEnabled = shadowEnabled,
                                    shadowElevation = shadowElevation,
                                    shadowShapeRadius = shadowShapeRadius,
                                    fontSize = KeyboardKeyMetrics.LabelSize,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            row2Keys.forEachIndexed { colIndex, sym ->
                                val ch = sym.resolve(localAsciiMode)
                                CommonSymbolKey(
                                    text = ch,
                                    colIndex = colIndex,
                                    colCount = row2Keys.size,
                                    asciiMode = localAsciiMode,
                                    onKeyPress = onKeyPress,
                                    onCommitVariant = commitVariant,
                                    keyBackgroundColor = keyBackgroundColor,
                                    keyTextColor = keyTextColor,
                                    modifier = Modifier.weight(1f),
                                    onKeyPressDown = onKeyPressDown,
                                    onSwipeStateChange = ::processSwipeState,
                                    shadowEnabled = shadowEnabled,
                                    shadowElevation = shadowElevation,
                                    shadowShapeRadius = shadowShapeRadius,
                                    fontSize = KeyboardKeyMetrics.LabelSize,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            KeyButton(
                                text = "符号",
                                onClick = { onKeyPress("symbol") },
                                backgroundColor = specialKeyBackgroundColor,
                                textColor = specialKeyTextColor,
                                modifier = Modifier.weight(1.3f),
                                onPress = { onKeyPressDown?.invoke("symbol") },
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                                fontSize = 14.sp,
                            )
                            row3Keys.forEachIndexed { idx, sym ->
                                val ch = sym.resolve(localAsciiMode)
                                CommonSymbolKey(
                                    text = ch,
                                    colIndex = idx + 1,
                                    colCount = row3Keys.size + 2,
                                    asciiMode = localAsciiMode,
                                    onKeyPress = onKeyPress,
                                    onCommitVariant = commitVariant,
                                    keyBackgroundColor = keyBackgroundColor,
                                    keyTextColor = keyTextColor,
                                    modifier = Modifier.weight(1f),
                                    onKeyPressDown = onKeyPressDown,
                                    onSwipeStateChange = ::processSwipeState,
                                    shadowEnabled = shadowEnabled,
                                    shadowElevation = shadowElevation,
                                    shadowShapeRadius = shadowShapeRadius,
                                    fontSize = KeyboardKeyMetrics.LabelSize,
                                )
                            }
                            SwipeableIconKeyButton(
                                icon = rememberVectorPainter(Icons.AutoMirrored.Filled.Backspace),
                                onClick = { onKeyPress("delete") },
                                backgroundColor = specialKeyBackgroundColor,
                                iconColor = specialKeyTextColor,
                                modifier = Modifier.weight(1.2f),
                                swipeText = "清空",
                                onSwipe = { onKeyPress("clear_composition") },
                                onLongClick = { onKeyPress("delete") },
                                onPress = { onKeyPressDown?.invoke("delete") },
                                followSymbolSwipeDirection = true,
                                upFeedback = KeyFlickFeedback.DELETE,
                                swipeUpLabel = "上滑清空",
                                downFeedback = KeyFlickFeedback.UNDO,
                                swipeDownLabel = "下滑撤回",
                                onSwipeUp = { onKeyPress("clear_all") },
                                onSwipeDown = { onKeyPress("undo_clear") },
                                distanceDelete = true,
                                onSwipeStateChange = { state, bounds ->
                                    processSwipeState(state, bounds)
                                },
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            KeyButton(
                                text = LocalTextModeLabel.current,
                                onClick = { onKeyPress("abc") },
                                backgroundColor = specialKeyBackgroundColor,
                                textColor = specialKeyTextColor,
                                modifier = Modifier.weight(1.2f),
                                onPress = { onKeyPressDown?.invoke("abc") },
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                            )
                            KeyButton(
                                text = "123",
                                onClick = { onKeyPress("number") },
                                backgroundColor = specialKeyBackgroundColor,
                                textColor = specialKeyTextColor,
                                modifier = Modifier.weight(1f),
                                onPress = { onKeyPressDown?.invoke("number") },
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                                fontSize = 14.sp,
                            )
                            SpaceKeyButton(
                                schemaName = "空格",
                                onClick = { onKeyPress("space") },
                                backgroundColor = keyBackgroundColor,
                                textColor = keyTextColor,
                                modifier = Modifier.weight(2.5f),
                                onPress = { onKeyPressDown?.invoke("space") },
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                                fontSize = 14.sp,
                            )
                            LanguageKeyButton(
                                text = if (localAsciiMode) "中" else "En",
                                onClick = {
                                    FileLogger.i("XimeKeyboard", "panel En key tapped: localAsciiMode=$localAsciiMode -> ${!localAsciiMode}, uiAscii=$isAsciiMode")
                                    localAsciiMode = !localAsciiMode
                                    onKeyPress("ime_switch")
                                },
                                backgroundColor = specialKeyBackgroundColor,
                                textColor = specialKeyTextColor,
                                modifier = Modifier.weight(1f),
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                                fontSize = 12.sp,
                            )
                            ActionKeyButton(
                                text = enterKeyText,
                                onClick = { onKeyPress("enter") },
                                backgroundColor = specialKeyBackgroundColor,
                                textColor = specialKeyTextColor,
                                modifier = Modifier.weight(1.2f),
                                onPress = { onKeyPressDown?.invoke("enter") },
                                shadowEnabled = shadowEnabled,
                                shadowElevation = shadowElevation,
                                shadowShapeRadius = shadowShapeRadius,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }
    }
    }
    }
    }
    }
}

@Composable
internal fun CommonSymbolLandscapeContent(
    onKeyPress: (String) -> Unit,
    onCommitVariant: (String) -> Unit = onKeyPress,
    row2Keys: List<SymbolKey>,
    row3Keys: List<SymbolKey>,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    specialKeyBackgroundColor: Color,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    onKeyPressDown: ((String) -> Unit)?,
    onSwipeStateChange: (SwipeState, Rect) -> Unit,
    specialKeyTextColor: Color = Color.White,
    isAsciiMode: Boolean = false,
    onToggleAsciiMode: (() -> Unit)? = null,
    keySpacingX: Dp? = null,
    keySpacingY: Dp? = null,
    enterKeyText: String = "回车",
) {
    val keyVisualPadding = PaddingValues(
        horizontal = keySpacingX ?: 2.dp,
        vertical = keySpacingY ?: 2.dp,
    )

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = 2.dp, horizontal = 50.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight(),
        ) {
            CompositionLocalProvider(LocalKeyVisualPadding provides keyVisualPadding) {
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    (1..5).forEachIndexed { colIndex, n ->
                        val digit = n.toString()
                        CommonSymbolKey(
                            text = digit,
                            colIndex = colIndex,
                            colCount = 10,
                            asciiMode = isAsciiMode,
                            onKeyPress = onKeyPress,
                            onCommitVariant = onCommitVariant,
                            keyBackgroundColor = keyBackgroundColor,
                            keyTextColor = keyTextColor,
                            modifier = Modifier.weight(1f),
                            onKeyPressDown = onKeyPressDown,
                            onSwipeStateChange = onSwipeStateChange,
                            shadowEnabled = shadowEnabled,
                            shadowElevation = shadowElevation,
                            shadowShapeRadius = shadowShapeRadius,
                            fontSize = 16.sp,
                        )
                    }
                }
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    row2Keys.take(5).forEachIndexed { colIndex, sym ->
                        val ch = sym.resolve(isAsciiMode)
                        CommonSymbolKey(
                            text = ch,
                            colIndex = colIndex,
                            colCount = 10,
                            asciiMode = isAsciiMode,
                            onKeyPress = onKeyPress,
                            onCommitVariant = onCommitVariant,
                            keyBackgroundColor = keyBackgroundColor,
                            keyTextColor = keyTextColor,
                            modifier = Modifier.weight(1f),
                            onKeyPressDown = onKeyPressDown,
                            onSwipeStateChange = onSwipeStateChange,
                            shadowEnabled = shadowEnabled,
                            shadowElevation = shadowElevation,
                            shadowShapeRadius = shadowShapeRadius,
                            fontSize = 16.sp,
                        )
                    }
                }
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    KeyButton(
                        text = "符号",
                        onClick = { onKeyPress("symbol") },
                        backgroundColor = specialKeyBackgroundColor,
                        textColor = specialKeyTextColor,
                        modifier = Modifier.weight(1.3f),
                        onPress = { onKeyPressDown?.invoke("symbol") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 12.sp,
                    )
                    row3Keys.take(4).forEachIndexed { idx, sym ->
                        val ch = sym.resolve(isAsciiMode)
                        CommonSymbolKey(
                            text = ch,
                            colIndex = idx + 1,
                            colCount = 10,
                            asciiMode = isAsciiMode,
                            onKeyPress = onKeyPress,
                            onCommitVariant = onCommitVariant,
                            keyBackgroundColor = keyBackgroundColor,
                            keyTextColor = keyTextColor,
                            modifier = Modifier.weight(1f),
                            onKeyPressDown = onKeyPressDown,
                            onSwipeStateChange = onSwipeStateChange,
                            shadowEnabled = shadowEnabled,
                            shadowElevation = shadowElevation,
                            shadowShapeRadius = shadowShapeRadius,
                            fontSize = 16.sp,
                        )
                    }
                }
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    KeyButton(
                        text = LocalTextModeLabel.current,
                        onClick = { onKeyPress("abc") },
                        backgroundColor = specialKeyBackgroundColor,
                        textColor = specialKeyTextColor,
                        modifier = Modifier.weight(1.2f),
                        onPress = { onKeyPressDown?.invoke("abc") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                    )
                    KeyButton(
                        text = "123",
                        onClick = { onKeyPress("number") },
                        backgroundColor = specialKeyBackgroundColor,
                        textColor = specialKeyTextColor,
                        modifier = Modifier.weight(1.2f),
                        onPress = { onKeyPressDown?.invoke("number") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 12.sp,
                    )
                    SpaceKeyButton(
                        schemaName = "空格",
                        onClick = { onKeyPress("space") },
                        backgroundColor = keyBackgroundColor,
                        textColor = keyTextColor,
                        modifier = Modifier.weight(1.25f),
                        onPress = { onKeyPressDown?.invoke("space") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.16f))

        Column(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight(),
        ) {
            CompositionLocalProvider(LocalKeyVisualPadding provides keyVisualPadding) {
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    (6..9).forEachIndexed { idx, n ->
                        val digit = n.toString()
                        CommonSymbolKey(
                            text = digit,
                            colIndex = 5 + idx,
                            colCount = 10,
                            asciiMode = isAsciiMode,
                            onKeyPress = onKeyPress,
                            onCommitVariant = onCommitVariant,
                            keyBackgroundColor = keyBackgroundColor,
                            keyTextColor = keyTextColor,
                            modifier = Modifier.weight(1f),
                            onKeyPressDown = onKeyPressDown,
                            onSwipeStateChange = onSwipeStateChange,
                            shadowEnabled = shadowEnabled,
                            shadowElevation = shadowElevation,
                            shadowShapeRadius = shadowShapeRadius,
                            fontSize = 16.sp,
                        )
                    }
                    CommonSymbolKey(
                        text = "0",
                        colIndex = 9,
                        colCount = 10,
                        asciiMode = isAsciiMode,
                        onKeyPress = onKeyPress,
                        onCommitVariant = onCommitVariant,
                        keyBackgroundColor = keyBackgroundColor,
                        keyTextColor = keyTextColor,
                        modifier = Modifier.weight(1f),
                        onKeyPressDown = onKeyPressDown,
                        onSwipeStateChange = onSwipeStateChange,
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 16.sp,
                    )
                }
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    row2Keys.drop(5).forEachIndexed { idx, sym ->
                        val ch = sym.resolve(isAsciiMode)
                        CommonSymbolKey(
                            text = ch,
                            colIndex = 5 + idx,
                            colCount = 10,
                            asciiMode = isAsciiMode,
                            onKeyPress = onKeyPress,
                            onCommitVariant = onCommitVariant,
                            keyBackgroundColor = keyBackgroundColor,
                            keyTextColor = keyTextColor,
                            modifier = Modifier.weight(1f),
                            onKeyPressDown = onKeyPressDown,
                            onSwipeStateChange = onSwipeStateChange,
                            shadowEnabled = shadowEnabled,
                            shadowElevation = shadowElevation,
                            shadowShapeRadius = shadowShapeRadius,
                            fontSize = 16.sp,
                        )
                    }
                }
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    row3Keys.drop(4).forEachIndexed { idx, sym ->
                        val ch = sym.resolve(isAsciiMode)
                        CommonSymbolKey(
                            text = ch,
                            colIndex = 5 + idx,
                            colCount = 9,
                            asciiMode = isAsciiMode,
                            onKeyPress = onKeyPress,
                            onCommitVariant = onCommitVariant,
                            keyBackgroundColor = keyBackgroundColor,
                            keyTextColor = keyTextColor,
                            modifier = Modifier.weight(1f),
                            onKeyPressDown = onKeyPressDown,
                            onSwipeStateChange = onSwipeStateChange,
                            shadowEnabled = shadowEnabled,
                            shadowElevation = shadowElevation,
                            shadowShapeRadius = shadowShapeRadius,
                            fontSize = 16.sp,
                        )
                    }
                    SwipeableIconKeyButton(
                        icon = rememberVectorPainter(Icons.AutoMirrored.Filled.Backspace),
                        onClick = { onKeyPress("delete") },
                        backgroundColor = specialKeyBackgroundColor,
                        iconColor = specialKeyTextColor,
                        modifier = Modifier.weight(1f),
                        swipeText = "清空",
                        onSwipe = { onKeyPress("clear_composition") },
                        onLongClick = { onKeyPress("delete") },
                        onPress = { onKeyPressDown?.invoke("delete") },
                        followSymbolSwipeDirection = true,
                        upFeedback = KeyFlickFeedback.DELETE,
                        swipeUpLabel = "上滑清空",
                        downFeedback = KeyFlickFeedback.UNDO,
                        swipeDownLabel = "下滑撤回",
                        onSwipeUp = { onKeyPress("clear_all") },
                        onSwipeDown = { onKeyPress("undo_clear") },
                        distanceDelete = true,
                        onSwipeStateChange = onSwipeStateChange,
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                    )
                }
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)) {
                    SpaceKeyButton(
                        schemaName = "空格",
                        onClick = { onKeyPress("space") },
                        backgroundColor = keyBackgroundColor,
                        textColor = keyTextColor,
                        modifier = Modifier.weight(1.25f),
                        onPress = { onKeyPressDown?.invoke("space") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 12.sp,
                    )
                    LanguageKeyButton(
                        text = if (isAsciiMode) "中" else "En",
                        onClick = { onToggleAsciiMode?.invoke() },
                        backgroundColor = specialKeyBackgroundColor,
                        textColor = specialKeyTextColor,
                        modifier = Modifier.weight(0.7f),
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 12.sp,
                    )
                    ActionKeyButton(
                        text = enterKeyText,
                        onClick = { onKeyPress("enter") },
                        backgroundColor = specialKeyBackgroundColor,
                        textColor = specialKeyTextColor,
                        modifier = Modifier.weight(1.2f),
                        onPress = { onKeyPressDown?.invoke("enter") },
                        shadowEnabled = shadowEnabled,
                        shadowElevation = shadowElevation,
                        shadowShapeRadius = shadowShapeRadius,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}
