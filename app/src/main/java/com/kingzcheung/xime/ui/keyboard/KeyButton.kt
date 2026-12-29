package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.ui.theme.KeyShapes
import com.kingzcheung.xime.ui.theme.ThemeEnterStyle
import com.kingzcheung.xime.ui.theme.ThemeIcons
import com.kingzcheung.xime.ui.theme.ThemeLooks
import com.kingzcheung.xime.ui.theme.currentThemeLook
import com.kingzcheung.xime.ui.theme.themeKeyShadow
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.kingzcheung.xime.settings.ButtonLayout
import com.kingzcheung.xime.util.CharInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment

/** 按键视觉缩进（padding），用于消除 spacedBy 死区。
 *  pointerInput 在 padding 之前，触摸区=全尺寸；
 *  shadow/clip/background 在 padding 之后，视觉区=缩进后。
 *  所有布局默认同一比例；自定义 spacing_x/y 可显式覆盖。 */
val LocalKeyVisualPadding = staticCompositionLocalOf {
    PaddingValues(2.dp)
}

/** 按键圆角半径，由各布局在根层通过 CompositionLocalProvider 提供。
 *  独立于 shadow.shape_radius，为统一配置化而设。 */
val LocalKeyCornerRadius = staticCompositionLocalOf { 8.dp }

/** 按键内容随按键实际高度放大；手机尺寸下保持原字号。 */
internal fun adaptiveKeyContentScale(
    keyHeightDp: Float,
    referenceHeightDp: Float = 56f,
): Float {
    if (!keyHeightDp.isFinite() || keyHeightDp <= 0f) return 1f
    return (keyHeightDp / referenceHeightDp).coerceIn(1f, 1.5f)
}

/** 滑动提示在大按键上比主字符增长稍快，避免视觉上仍然偏小。 */
internal fun adaptiveHintScale(contentScale: Float): Float =
    (1f + (contentScale - 1f) * 1.5f).coerceIn(1f, 1.7f)

/** 气泡跟随提示放大，但略微收敛，避免在平板上显得过重。 */
internal fun adaptiveBubbleScale(contentScale: Float): Float =
    adaptiveHintScale(contentScale).coerceAtMost(1.5f)

/** 主字符放大时同步拉开上下提示，手机尺寸下保持原来的 14dp 间距。 */
internal fun adaptiveHintOffsetDp(contentScale: Float): Float =
    (14f + (contentScale - 1f) * 25f).coerceIn(14f, 24f)

data class SwipeState(
    val isSwiping: Boolean = false,
    val swipeText: String? = null,
    val isSwipeDown: Boolean = false,
    val charInfos: List<CharInfo> = emptyList(),
    val isPressed: Boolean = false,
    val pressedText: String? = null,
    val isDanger: Boolean = false,
    // 长按弹出选择
    val isLongPress: Boolean = false,
    val longPressItems: List<String> = emptyList(),
    val selectedLongPressIndex: Int = 0,
    val longPressDrawableIds: List<Int> = emptyList(),
    val keyFlick: KeyFlickPreview? = null,
    /** 文字长按菜单的默认项在第几格：气泡把这一格对准按键（[KeyboardKeyMetrics.longPressTextMenuCells]）。 */
    val longPressAnchorIndex: Int = 0,
)

private val shadowColorCache = HashMap<Color, Color>()

internal fun crispShadowColor(backgroundColor: Color): Color {
    return shadowColorCache.getOrPut(backgroundColor) {
        val r = backgroundColor.red
        val g = backgroundColor.green
        val b = backgroundColor.blue
        val maxChroma = maxOf(r, g, b) - minOf(r, g, b)
        val luminance = 0.299f * r + 0.587f * g + 0.114f * b
        if (maxChroma > 0.05f) {
            Color(r * 0.95f, g * 0.95f, b * 0.95f, backgroundColor.alpha)
        } else if (luminance > 0.5f) {
            Color.Black.copy(alpha = 0.10f)
        } else {
            Color.White.copy(alpha = 0.12f)
        }
    }
}

// 只跳过键面绘制，保留读屏所需的文字语义、键帽底色、触控范围和手势反馈。
internal fun Modifier.keyFace(hidden: Boolean): Modifier = if (hidden) drawWithContent { } else this

@Composable
fun KeyButton(
    text: String,
    onClick: () -> Unit,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false,
    swipeText: String? = null,
    swipeDownText: String? = null,
    onSwipe: ((String) -> Unit)? = null,
    onSwipeDown: ((String) -> Unit)? = null,
    onSwipeStateChange: ((SwipeState) -> Unit)? = null,
    fontSize: androidx.compose.ui.unit.TextUnit? = null,
    onPress: (() -> Unit)? = null,
    onRelease: (() -> Unit)? = null,
    /** 长按回调（含震动反馈），点按仍走 [onClick] */
    onLongClick: (() -> Unit)? = null,
    /** 右上角角标文字（如 T9 数字键的数字浮标） */
    badgeText: String? = null,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    /** 手势由外层接管时（符号键按住当 Ctrl），按下的样子由外层给。 */
    externalPressed: Boolean = false,
    isTypingKey: Boolean = false,
    /** 手势由外层接管时，读屏里点一下做的事；null 时就是按一下这个键。 */
    readerClick: (() -> Unit)? = null,
    /** 已由调用方算好含毛玻璃在内的最终底色（如表情/颜文字选中态），不再经 frostedKeyColor 二次改色。 */
    directFill: Boolean = false,
    /** 手势由外层完全接管时（如 CtrlSymbolKeyButton），关闭内层手势并允许传入外层真实长按时限 [customHoldMillis]。 */
    gesturesEnabled: Boolean = true,
    customHoldMillis: Long? = null,
) {
    var ownPressed by remember { mutableStateOf(false) }
    val release = keyReleaseOrShared(onRelease, onPress != null)
    var flickPreview by remember { mutableStateOf<KeyFlickPreview?>(null) }
    val density = LocalDensity.current
    val view = LocalView.current
    val themeLook = currentThemeLook()
    val keyFontFamily = AppFonts.keyFontFamilyFor(themeLook)
    val keyLabelFontFamily = AppFonts.keyLabelFontFamily
    val effectiveBg = if (isTypingKey && themeLook != null) themeLook.varyKeyTone(backgroundColor, text) else backgroundColor
    // 组合时只读这个值；rememberUpdatedState 每次都写进新对象，组合时读它会自己让自己失效、一直重组。
    val keyActions = KeyGestureActions(
        text = text,
        onTap = onClick,
        onPress = { ownPressed = true; onPress?.invoke() },
        onRelease = { ownPressed = false; release?.invoke() },
        onPreview = { flickPreview = it.keyFlick; onSwipeStateChange?.invoke(it) },
        inlineVerticalPreview = true,
        upText = swipeText,
        downText = swipeDownText,
        onUp = onSwipe,
        onDown = onSwipeDown,
        onLongPress = onLongClick,
        onLongPressFeedback = { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) },
    )
    val currentActions by rememberUpdatedState(keyActions)

    val frostedGlass = LocalKeyboardInputPreferences.current.frostedGlass
    val keyCornerRadius = LocalKeyCornerRadius.current
    val shadowModifier = Modifier.themeKeyShadow(
        look = themeLook,
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        cornerRadius = keyCornerRadius,
        backgroundColor = effectiveBg,
        frostedGlassEnabled = frostedGlass.enabled,
        crispColor = ::crispShadowColor,
    )
    val keyClipShape = remember(keyCornerRadius) { RoundedCornerShape(keyCornerRadius) }
    
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth()
            .screenReaderKey(text, readerClick ?: { currentActions.run { onPress(); try { onTap() } finally { onRelease() } } })
            .then(if (gesturesEnabled) Modifier.pointerInput(Unit) { detectExclusiveKeyGestures { currentActions } } else Modifier)
            .padding(scaledKeyVisualPadding())
            .keyGlow(Modifier.then(shadowModifier)
            .clip(keyClipShape)
            .pressableKeyFill(effectiveBg, textColor, isHighlighted, directFill) { ownPressed || externalPressed },
                // 键缝动效的长按进度：这个键有长按动作才画。
                gapLightHoldMillis = customHoldMillis ?: keyActions.longPressDelayMillis(
                    androidx.compose.ui.platform.LocalViewConfiguration.current.longPressTimeoutMillis)),
        contentAlignment = Alignment.Center
    ) {
        val contentScale = keyContentScale(maxWidth.value, maxHeight.value)
        val hintThemeScale = when {
            themeLook != null && themeLook.letterSizeScale >= 1.25f -> 0.85f
            themeLook != null && themeLook.letterSizeScale >= 1.10f -> 0.90f
            else -> 1f
        }
        val userHintScale = LocalKeyboardInputPreferences.current.cornerHintScale
        val hintScale = adaptiveHintScale(contentScale) * hintThemeScale * userHintScale
        val hintSize = 10f * hintScale
        val baseLabelSp = (fontSize?.takeUnless { it == TextUnit.Unspecified }?.value
            ?: KeyboardKeyMetrics.LabelSize.value) * (themeLook?.scaleForLabel(text) ?: 1f)
        val labelSize = keyLabelSizeSp(text,
            baseLabelSp,
            maxWidth.value, maxHeight.value, density.fontScale,
            LocalKeyboardInputPreferences.current.keyTextScale)
        val keyWidth = maxWidth
        val keyHeight = maxHeight
        val hideFace = isTypingKey && LocalKeyboardInputPreferences.current.blindTyping
        val isDarkKey = effectiveBg.luminance() < 0.45f
        val textShadow = themeLook?.textShadow(isDarkKey)
        val baseTextStyle = LocalTextStyle.current
        val mainTextStyle = remember(baseTextStyle, textShadow) {
            if (textShadow != null) baseTextStyle.copy(shadow = textShadow) else baseTextStyle
        }
        val hintBaseAlpha = themeLook?.cornerHintAlpha ?: 0.5f
        Box(Modifier.fillMaxSize().keyFace(hideFace).graphicsLayer {
            alpha = 1f - (flickPreview?.progress ?: 0f)
        }, contentAlignment = Alignment.Center) {
            val symbolModeVector = if (text == "!@#") ThemeIcons.symbolMode(themeLook?.iconStyle) else null
            if (symbolModeVector != null) {
                val symIconSize = keyIconSizeDp(keyWidth.value, keyHeight.value, 22.5f).dp
                Icon(
                    imageVector = symbolModeVector,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier
                        .size(symIconSize)
                        .offset(y = if (!swipeText.isNullOrEmpty() && keyHeight >= 40.dp) 1.5.dp else 0.dp),
                )
            } else {
                Text(
                    text = punctuationKeyLabel(text),
                    modifier = Modifier.fillMaxWidth().offset(y = if (!swipeText.isNullOrEmpty() && keyHeight >= 40.dp) 2.dp else 0.dp),
                    color = textColor,
                    fontSize = labelSize.sp,
                    lineHeight = (labelSize * 1.2f).sp,
                    fontWeight = themeLook?.weightForLabel(text)
                        ?: if (text.length > 2) maxOf(FontWeight.Medium, ThemeLooks.keyLabelWeight) else ThemeLooks.keyLabelWeight,
                    letterSpacing = themeLook?.letterSpacingForLabel(text) ?: TextUnit.Unspecified,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    fontFamily = keyFontFamily,
                    style = mainTextStyle,
                )
            }

            if (flickPreview?.fromTop != true && !swipeText.isNullOrEmpty() && swipeText != badgeText) {
                val displayText = if (swipeText.length <= 4) swipeText else swipeText.take(4)
                Text(
                    text = punctuationKeyLabel(displayText),
                    color = keyHintColor(textColor, frostedGlass, hintBaseAlpha, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                    fontSize = hintSize.sp,
                    lineHeight = (hintSize * 1.2f).sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 5.dp),
                    fontFamily = keyLabelFontFamily
                )
            }

            // 「上方角标提示」关闭时不绘制九键 1～9 的数字角标，上滑输入数字照常保留（#830）。
            if (badgeText != null && LocalKeyboardInputPreferences.current.swipeUpHints &&
                !(flickPreview?.fromTop == true && flickPreview?.text == badgeText)) {
                Text(
                    text = badgeText,
                    color = keyHintColor(textColor, frostedGlass, hintBaseAlpha, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                    fontSize = (10f * hintScale).sp,
                    lineHeight = (12f * hintScale).sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp),
                    fontFamily = keyLabelFontFamily
                )
            }
        }
        flickPreview?.let { KeyFlickLabel(it, textColor, maxWidth.value, maxHeight.value, hintSize, labelSize) }
    }
}

@Composable
fun SwipeableKeyButton(
    text: String,
    onClick: () -> Unit,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false,
    layoutMode: ButtonLayout = ButtonLayout.STANDARD,
    icon: Painter? = null,
    /** 主图标基准尺寸，随键帽缩放；细小的图标（如箭头）可调大。 */
    iconSizeDp: Float = KeyboardKeyMetrics.FunctionIconSize.value,
    swipeText: String? = null,
    swipeDownText: String? = null,
    /** 下滑文本显示在按键上（气泡为空，用于 display:key） */
    swipeDownKeyLabel: String? = null,
    /** 上滑文本显示在按键上（气泡则为空，用于 display:bubble） */
    swipeUpKeyLabel: String? = null,
    /** All corner-symbol keys use the same preference; dedicated icon actions are separate. */
    followSymbolSwipeDirection: Boolean = true,
    /** 角标固定上滑且长按也输入（「底排标点固定上滑」）；不跟全局「长按输入/滑动输入」走。 */
    keepSymbolSwipeOnLongPress: Boolean = false,
    /** 长按先出 [longPressItems] 的菜单，不让「长按输入角标」顶掉（注音逗号键的标点菜单）；角标照旧能滑出来。 */
    longPressMenuFirst: Boolean = false,
    /**
     * 外语键盘带变音/双写字母长按气泡的键（德语 ä/ö/ü/ß、法语/西语/俄语/韩语等）：
     * [symbolInputText] 保留真实上角标符号以便关闭「角标符号」时一并隐藏并停用（#1083），
     * 但长按优先保留变音字母菜单，不被「长按输入角标」顶掉。
     */
    accentLongPressPriority: Boolean = false,
    /** Literal upper-hint input, independent of whether its visual hint is enabled. */
    symbolInputText: String? = null,
    /** 下角标直接上屏的那个符号（不受「下方角标提示」开关影响）；26 键滑行时放进长按弹出的两格，见 [withGlideCornerMenu]。 */
    symbolInputDownText: String? = null,
    onSwipe: ((String) -> Unit)? = null,
    onSwipeDown: ((String) -> Unit)? = null,
    onSwipeLeft: (() -> Unit)? = null,
    swipeLeftText: String? = null,
    /** 左滑预览用的图标（有主图标的键用，如 0 键「上一项」左箭头）；null 时显示 [swipeLeftText]。 */
    swipeLeftIcon: Painter? = null,
    /** 右滑动作（与左滑成对，如 0 键右滑「下一项」）；14 键字母对的右半字母优先。 */
    onSwipeRight: (() -> Unit)? = null,
    swipeRightText: String? = null,
    swipeRightIcon: Painter? = null,
    letterGroup: String? = null,
    onLetterSelection: ((String) -> Unit)? = null,
    onSwipeStateChange: ((SwipeState, Rect) -> Unit)? = null,
    onPress: (() -> Unit)? = null,
    onRelease: (() -> Unit)? = null,
    onLongPressSelect: ((String) -> Unit)? = null,
    longPressItems: List<String>? = null,
    /** 长按到点时排在手指下、默认选中的项（见 [KeyGestureActions.longPressCenterItems]）。 */
    longPressCenterItems: List<String> = emptyList(),
    /** 长按菜单原样排、不按左右半边翻转（见 [KeyGestureActions.longPressFixedOrder]）。 */
    longPressFixedOrder: Boolean = false,
    longPressDrawableIds: List<Int>? = null,
    /** 拂动选字母：依次为左、上、右、下（缺的方向保留原手势），长按执行 [onFlickLongPress]。 */
    flickLetters: List<String>? = null,
    onFlickLetter: ((String) -> Unit)? = null,
    onFlickLongPress: (() -> Unit)? = null,
    flickThresholdDp: Float = 24f,
    /** Long-press delay for [longPressItems]; null keeps the default menu delay. */
    longPressTimeoutMillis: Long? = null,
    /** Transparent row-edge space belongs to this key's gestures, but not its keycap. */
    edgeContentPadding: PaddingValues = PaddingValues(0.dp),
    /** 右上角角标文字（如 T9 数字键的数字浮标） */
    badgeText: String? = null,
    fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    swipeFontSize: androidx.compose.ui.unit.TextUnit = 10.sp,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    /**
     * 九键数字键按住 !@# 当 Ctrl 时代表的字母（用户 11-03，见 [com.kingzcheung.xime.keyboard.CtrlShortcuts.t9Letter]）：
     * 拖到这个键上或另一根手指点它发 Ctrl+这个字母，键面换成这个字母的用途。null 时按键自己的字母（26/14 键）。
     */
    ctrlShortcutLetter: Char? = null,
    isTypingKey: Boolean = letterGroup != null,
    /** 外层自带长按（如语言键长按弹方案列表）时显式指定键缝长按进度时限。 */
    customHoldMillis: Long? = null,
) {
    val customLayout = LocalCustomLayout.current
    val letterGeometry = LocalLetterGeometry.current
    val customAccent = LocalCustomAccent.current
    // 玻璃下键帽是按主题文字方向重新提亮/压暗的半透明材质，不是这里算出的底色；
    // 强调色文字要按玻璃键面（与普通文字同一方向的表面）取对比，否则会算成黑字压黑键。
    val glassLabelSurface = if (LocalKeyboardInputPreferences.current.frostedGlass.enabled)
        customLayoutGlassSurface(textColor) else null
    val resolvedColors = customLayoutKeyColors(customLayout, text, backgroundColor, textColor, customAccent, glassLabelSurface)
    val resolvedBackground = resolvedColors.first
    val resolvedText = resolvedColors.second
    // 只有当前布局和当前语言确实由滑行、键盘手写、九键拂动或笔画辅助接管键上滑动时，角标与自定义字母滑动才让位（12-10）。
    val inputPreferences = LocalKeyboardInputPreferences.current
    val inputActions = LocalKeyboardInputActions.current
    val flick = flickLetters?.takeIf { onFlickLetter != null && it.isNotEmpty() }
    val isGlideDragMode = LocalLetterDragClaimKeys.current == com.kingzcheung.xime.glide.GlideTracker.MIN_SPAN_KEYS
    val letterGlideOwnsDrag = LocalLetterGlide.current && letterGroup?.let { g ->
        g.isNotEmpty() && (if (isGlideDragMode) g.all { it.lowercaseChar() in 'a'..'z' } else g.length == 1 && g[0].lowercaseChar() in 'a'..'z')
    } == true
    val t9GlideOwnsDrag = LocalT9GlideKeys.current != null && badgeText?.singleOrNull()?.let { it in '2'..'9' } == true
    val letterSwipeLayout = letterSwipeAvailable(LocalFourteenKeyLayout.current,
        customLayout?.mergedGroups?.isNotEmpty() == true)
    val mergedLetterSwipeActive = letterSwipeLayout && inputPreferences.fourteenLetterSwipeActive
    val strokeOn = inputPreferences.strokeAssistSlideActive && !inputActions.englishLetters && !mergedLetterSwipeActive && isTypingKey
    // 角标和笔画一起开（12-17 自由组合）：打拼音时那一笔由外层笔画手势在 Initial 阶段先接走（keyboardStrokeAssistGesture，
    // 20dp 起），键自己不用知道在不在打拼音——上下滑照旧给角标，长按另外弹出上下两个角标，打拼音时也出得了符号。
    // 不读 LocalStrokeAssistSlideActive：它跟着「在不在组词」变，读了每个词首、每次上屏整排字母键重组（12-15 平板 20261622，
    // KeysStayPutWhenComposingStartsTest 每种组合都过）。
    // 这个键盘的键上滑动给了别的功能（笔画筛选、键盘手写、移动光标、关…，见 KeySlides）：打字键的角标一律改为长按弹出，
    // 空闲和打拼音时一样，不再「空闲出角标、打字时筛笔画」（他 12-13）。设置页的图用同一个函数算（KeyGesturePlan.kt）。
    val route = keySwipeRoute(letterGlideOwnsDrag, t9GlideOwnsDrag, flick != null, strokeOn,
        inputPreferences.cornersOnLongPress, isTypingKey, inputPreferences.symbolInputMode)
    val strokeKeepsCorners = route.strokeKeepsCorners
    val nonCornerSlide = route.nonCornerSlide
    val symbolInputMode = route.mode
    val letters = fourteenKeyLetters(letterGroup, mergedLetterSwipeActive && onLetterSelection != null)
    var isPressed by remember { mutableStateOf(false) }
    val release = keyReleaseOrShared(onRelease, onPress != null)
    var flickPreview by remember { mutableStateOf<KeyFlickPreview?>(null) }
    var longPressShown by remember { mutableStateOf(false) }
    // 方向圆盘只在手指拂出去或按住一会儿后出现；快速点按不弹（用户 11-03：只点不拂时轮盘让打字发卡）。
    var discRevealed by remember { mutableStateOf(false) }
    var buttonBounds by remember { mutableStateOf(Rect.Zero) }
    // 浮标按这一刻按键的位置画，见 [LiveBounds]。
    val liveBounds = remember { LiveBounds() }

    val view = LocalView.current
    val density = LocalDensity.current
    // Keys whose flick directions are fixed letters (nine-key flick mode, fourteen-key pairs)
    // show the kana direction disc while held. Labels come from the live gesture mapping.
    // 14 键里落单的字母键（l、m，分体或 Shift 拖动时拆开的单字母）和双字母键用同一个方向盘，
    // 不再一个出方向盘、一个键面渐变（用户 10-21）。
    val fourteenSingle = LocalFourteenKeyLayout.current && inputPreferences.fourteenLetterSwipeActive &&
        text.length == 1 && text[0].lowercaseChar() in 'a'..'z'
    val discKey = inputPreferences.flickDirectionDisc && (flick != null || letters != null || fourteenSingle)
    fun keyPreview(state: SwipeState): KeyFlickPreview? {
        if (discKey && state.movedOffPress()) discRevealed = true
        return discFlickPreview(state.keyFlick, discKey)
    }
    // 按键浮标和方向盘是同一个东西（用户 11-09）：按下先出按键浮标，方向盘一出来就把浮标收掉，
    // 不两个叠着；长按到点换成角标气泡。
    fun forwardPreview(state: SwipeState) {
        val discOwnsPress = discRevealed && state.isPressed && !state.isLongPress && state.keyFlick == null
        onSwipeStateChange?.invoke(if (discOwnsPress) SwipeState() else state, liveBounds.current(buttonBounds, "key $text"))
    }
    // In flick mode the held key's own value (the digit) is a one-item long-press popup: it shows
    // what will be entered and commits only on release, like every other long-press choice.
    // 「长按输入」（关闭角标滑动）时和其他布局的角标一样：按满设定时长立刻输入，气泡显示它，松手消失（用户 11-08）。
    val flickLongPressLabel = (badgeText ?: swipeText ?: text).takeIf { onFlickLongPress != null }
    fun flickAt(index: Int): String? = flick?.getOrNull(index)
    fun flickAction(index: Int): (() -> Unit)? = flickAt(index)?.let { letter -> { onFlickLetter?.invoke(letter); Unit } }
    // 按住符号键当 Ctrl 时，另一根手指点字母发 Ctrl+字母，不打字（用户 10-24）。
    val ctrlTargets = LocalShiftSlideTargets.current
    // 14 键快捷键键面出来前双字母键还没拆开：按点在左半还是右半决定是哪个字母，和拆开后的位置一样（用户 10-31）。
    val ctrlTapFraction = remember { floatArrayOf(0.5f) }
    // 自建布局里的合并键（we、rt）和 14 键一样：按住 Ctrl 时按字母拆开，各出各的快捷键（用户 11-17）。
    val pairedLetterKeys = LocalFourteenKeyLayout.current || customLayout?.mergedGroups?.isNotEmpty() == true
    val tapOrCtrl: () -> Unit = {
        val letters = letterGroup ?: text
        val pick = ctrlShortcutLetter?.toString()
            ?: if (pairedLetterKeys && letters.length == 2 && ctrlTargets?.ctrl == true)
            letters[if (ctrlTapFraction[0] < 0.5f) 0 else 1].toString() else letters
        if (ctrlTargets?.ctrlTap(pick) != true) onClick()
    }
    val reserveDragForGlide = letterGlideOwnsDrag || t9GlideOwnsDrag
    val letterDragClaimKeys = LocalLetterDragClaimKeys.current
    // 九键滑行接管拖动的数字键往下滑打不出下角标：左下角不画（用户 11-11）。26 键字母滑行改成长按弹出上下两个角标
    // （[withGlideCornerMenu]），下角标打得到，照旧画（用户 11-11「关闭数字行滑行打不出 !@#」）。
    // 「上下滑输入符号」关着时（用户 11-14：关了提示还能滑出符号，要能真关）：直接上屏的角标不接上下滑、也不接长按。
    // 用户给字母设的上下滑动作（撤销、复制这类）和功能键的滑动不是角标，照旧。
    val cornerSymbols = inputPreferences.cornerSymbolInput
    val upSymbol = symbolInputText?.takeIf { it.isNotBlank() }
    val downSymbol = symbolInputDownText?.takeIf { it.isNotBlank() }
    // 滑不出来的角标也不画（用户 11-16：功能关了还显示上下角标）。用户给这个字母设了动作的那一角照画动作名。
    // 只是不画，「上方/下方角标提示」存的值不动，功能打开后照原来的显示。
    val swipeTarget = letterGroup?.let { letterSwipeTargetAndBindings(it) }
    val boundCorners = if (cornerSymbols || swipeTarget == null) null to null
        else com.kingzcheung.xime.settings.LetterSwipeBindings.cornerLabels(
            swipeTarget.second, swipeTarget.first, inputPreferences.reverseSymbolSwipe)
    val upCornerOff = !cornerSymbols && upSymbol != null && boundCorners.first == null
    val downCornerOff = !cornerSymbols && downSymbol != null && boundCorners.second == null
    val upCornerLabel = (swipeUpKeyLabel ?: swipeText).takeUnless { upCornerOff }
    // 画出来的角标一定打得到（他 12-13，见 KeyCorners.kt）：九键滑行时下角标也放进长按那一排，照画。
    val downCornerLabel = swipeDownKeyLabel.takeUnless { downCornerOff }
    val keyOnSwipe = onSwipe.takeUnless { !cornerSymbols && upSymbol != null }
    val keyOnSwipeDown = onSwipeDown.takeUnless { !cornerSymbols && downSymbol != null }
    // 长按那一排里角标写什么：直接上屏的写符号，用户设的动作（撤销、复制）写键上画的名字。
    val upMenuLabel = upSymbol ?: (swipeUpKeyLabel?.takeIf { it.isNotBlank() } ?: swipeText)?.takeIf { it.isNotBlank() && !upCornerOff && keyOnSwipe != null }
    val downMenuLabel = downSymbol ?: (swipeDownKeyLabel?.takeIf { it.isNotBlank() } ?: swipeDownText)?.takeIf { it.isNotBlank() && !downCornerOff && keyOnSwipeDown != null }
    // 这个键的上下滑归谁、两个角标各怎么打（KeyCorners.kt，KeyCornersTest 每个布局 × 每种键上滑动都跑）。
    val cornerRoutes = keyCornerRoutes(
        owner = when { flick != null -> KeySlideOwner.FLICK; nonCornerSlide -> KeySlideOwner.OTHER; else -> KeySlideOwner.CORNER },
        upPresent = upMenuLabel != null, downPresent = downMenuLabel != null,
        longPressInput = symbolInputMode == SymbolInputMode.LONG_PRESS,
    )
    // 九键拂动四个方向都是字母，下角标只能放进长按（他 12-13：下角标画着却只能出上角标）。有两个时弹一排，默认上角标（数字）。
    val flickDownLabel = downMenuLabel?.takeIf { cornerRoutes.down == CornerRoute.MENU && flick != null && it != flickLongPressLabel }
    val flickMenu = listOfNotNull(flickLongPressLabel, flickDownLabel)
    val flickLongPressNow = flickLongPressLabel != null && flickDownLabel == null &&
        inputPreferences.symbolInputMode == SymbolInputMode.LONG_PRESS
    // 角标提示关着时键上不画角标，滑动时照样提示要输入的符号（用户 11-14：长按有提示，上下滑没有）。
    val upHint = swipeText?.takeIf { it.isNotEmpty() && !upCornerOff } ?: upSymbol?.takeIf { keyOnSwipe != null }
    val downHint = swipeDownText?.takeIf { it.isNotEmpty() && !downCornerOff } ?: downSymbol?.takeIf { keyOnSwipeDown != null }
    // 滑到哪个键按哪个键（用户 11-14，像三星键盘）：这个键盘「输入角标」关着、没开滑行和左右滑移动光标时四面都算。
    // 12-18「无」不吞按键：四类键盘的打字键上，没有动作的那个方向（仅长按的上下、滑动＋长按的另一个方向、没有某个角标的键）
    // 滑出去松手也按手指下的键；四面都算的只有输入角标关着、或「仅长按」时（原来选「关」的手感），开着光标时左右归光标。
    val cursorOwnsSides = inputPreferences.cursorGesture == CursorGestureMode.KEYBOARD
    val slideTapsAll = !cornerSymbols && !nonCornerSlide && !cursorOwnsSides
    val slideTapsVacant = inputPreferences.vacantSlideTaps && isTypingKey && flick == null
    val slideTaps = (slideTapsAll || slideTapsVacant) && !reserveDragForGlide && !LocalLetterGlide.current &&
        LocalT9GlideKeys.current == null && ctrlTargets != null
    val slideTapSides = !cursorOwnsSides && (!cornerSymbols || inputPreferences.cornersOnLongPress)
    // 这个键在键盘坐标里的左上角（和 Shift 拖动用的 dragBounds 同一坐标），手指在键里的位置加上它就是键盘坐标。
    val slideOrigin = remember { floatArrayOf(0f, 0f) }
    // 按键落点（12-21，见 keyboard/TouchCosts.kt）：单个字母键按下时，手指在键盘坐标里的位置记给引擎的邻键纠错，
    // 坐标和 LetterGeometry 量的键位同一个系（这个键的外框左上角 + 手指在键里的位置）。悬浮键盘斜放时不记（键里的坐标不是键盘坐标）。
    val touchOrigin = remember { floatArrayOf(Float.NaN, Float.NaN) }
    val menuKeyboard = LocalLongPressMenuKeyboard.current
    // 长按选项条在本键坐标里的位置，和气泡按同样的键、键盘位置算（见 processSwipeState 换成键盘坐标那一步）。
    val longPressMenuCells: (Int, Boolean) -> LongPressMenuCells = { count, iconMenu ->
        val key = liveBounds.current(buttonBounds, "key $text")
        val keyboard = menuKeyboard?.invoke()
        val keyLeft = if (keyboard != null) key.left - keyboard.left else 0f
        val cells = KeyboardKeyMetrics.longPressMenuCells(keyLeft, key.width, count, iconMenu,
            keyboard?.width, with(density) { KeyboardKeyMetrics.LongPressMenuMargin.toPx() })
        cells.copy(left = cells.left - keyLeft)
    }
    // 文字长按菜单：排法、默认项、格宽和气泡（measureSwipeBubble）按同一个键、同一个键盘宽算。
    val longPressTextMenu: (List<String>, List<String>, Boolean) -> LongPressTextMenu = { items, nearFirst, fixed ->
        val key = liveBounds.current(buttonBounds, "key $text")
        val keyboard = menuKeyboard?.invoke()
        val keyLeft = if (keyboard != null) key.left - keyboard.left else 0f
        val (ordered, anchor) = KeyboardKeyMetrics.longPressMenuOrder(items, nearFirst, fixed,
            keyLeft + key.width / 2f, keyboard?.width)
        val cells = KeyboardKeyMetrics.longPressTextMenuCells(keyLeft, key.width, ordered, anchor, keyboard?.width,
            with(density) { KeyboardKeyMetrics.LongPressMenuMargin.toPx() }, density.density)
        LongPressTextMenu(ordered, anchor, cells.cellWidth)
    }
    val gestureActions = if (flick != null) KeyGestureActions(
        // 拂动：方向固定对应字母，不随角标方向反转；数字等改为长按。
        text = text,
        onTap = tapOrCtrl,
        onPress = { isPressed = true; discRevealed = false; onPress?.invoke() },
        onRelease = { isPressed = false; release?.invoke() },
        onPreview = { flickPreview = keyPreview(it); longPressShown = it.isLongPress; forwardPreview(it) },
        inlineVerticalPreview = true,
        inlineHorizontalPreview = true,
        leftText = flickAt(0), onLeft = flickAction(0),
        upText = flickAt(1), onUp = flickAction(1)?.let { action -> { _: String -> action() } },
        rightText = flickAt(2), onRight = flickAction(2),
        // 拂动模式下三字母键（ABC/DEF…）下滑不再回退触发角标符号，严格保持同一时间只有拂动一种滑动功能（12-08）。
        downText = flickAt(3),
        downPreviewText = flickAt(3),
        onDown = flickAction(3)?.let { action -> { _: String -> action() } },
        horizontalThresholdDp = flickThresholdDp,
        verticalThresholdDp = flickThresholdDp,
        reserveHorizontalSwipe = true,
        freeDirection = true,
        keyWidth = buttonBounds.width,
        longPressItems = if (flickLongPressNow) emptyList() else flickMenu,
        longPressCenterItems = if (flickLongPressNow || flickMenu.size < 2) emptyList() else listOfNotNull(flickLongPressLabel),
        onLongPressSelect = if (flickLongPressNow) null else { item ->
            if (flickDownLabel != null && item == flickDownLabel) keyOnSwipeDown?.invoke(item) else onFlickLongPress?.invoke()
        },
        onLongPress = if (flickLongPressNow) { { onFlickLongPress?.invoke() } } else null,
        longPressBubbleText = flickLongPressLabel?.takeIf { flickLongPressNow },
        longPressTimeoutMillis = if (flickLongPressNow) inputPreferences.symbolLongPressMs
            else inputPreferences.scaledLongPressMs(T9_DIGIT_LONG_PRESS_MS),
        onLongPressFeedback = { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) },
    ) else KeyGestureActions(
        text = text,
        onTap = tapOrCtrl,
        onPress = { isPressed = true; discRevealed = false; onPress?.invoke() },
        onRelease = { isPressed = false; release?.invoke() },
        // 长按到点后（角标已输入或弹出菜单）方向盘收起，和拂动键一样只留长按气泡。
        onPreview = { flickPreview = keyPreview(it); longPressShown = it.isLongPress; forwardPreview(it) },
        // 上下滑一律在键内渐变：要输入的符号从它那一角随手指拖到键中间（用户 11-22）。
        // 「上方/下方角标提示」只管平时键上画不画角标，不再决定滑动时是渐变还是气泡；没画角标时从那一角淡入。
        // 气泡只给长按（长按输入、长按菜单）。
        inlineVerticalPreview = true,
        upText = upHint,
        downText = downHint,
        upPreviewText = upCornerLabel?.takeIf { it.isNotEmpty() } ?: upHint,
        downPreviewText = downCornerLabel?.takeIf { it.isNotEmpty() } ?: downHint,
        onUp = keyOnSwipe,
        onDown = keyOnSwipeDown,
        longPressItems = longPressItems.orEmpty(),
        longPressCenterItems = longPressCenterItems,
        longPressFixedOrder = longPressFixedOrder,
        longPressCancelBelow = longPressMenuFirst,
        onLeft = letters?.let { pair -> {
            onLetterSelection?.let { select ->
                com.kingzcheung.xime.service.CustomMergedSwipe.dispatch(customLayout, letterGroup, pair.first, select)
            }
            Unit
        } } ?: onSwipeLeft,
        // 「字母键显示大写」只改显示：方向提示跟键帽一样大写，送出的仍是 letters 原样。
        leftText = letters?.first?.let { if (inputPreferences.uppercaseKeyLabels) it.uppercase() else it } ?: swipeLeftText,
        onRight = letters?.let { { onLetterSelection?.invoke(it.second); Unit } } ?: onSwipeRight,
        rightText = letters?.second?.let { if (inputPreferences.uppercaseKeyLabels) it.uppercase() else it } ?: swipeRightText,
        horizontalThresholdDp = if (letters != null) normalizeLetterSwipeDistance(inputPreferences.fourteenLetterSwipeDp)
            else normalizeSymbolSwipeDistance(inputPreferences.symbolSwipeDp),
        // 上下滑输入符号与按键自定义滑动动作共用距离（#426，默认 50dp）；双字母键左右滑与拂动键共用选字母距离。
        verticalThresholdDp = normalizeSymbolSwipeDistance(inputPreferences.symbolSwipeDp),
        reserveHorizontalSwipe = letters != null,
        // 14 键双字母键四个方向都有东西：不管开不开方向盘，都按松手时落在哪个 45° 扇区算，和日语假名、九键拂动一样。
        // 以前键内模式沿用 26 键的锁轴：先往上拖就一直算上，要先拖回中线附近才换成左右，同一个位置出什么取决于刚才怎么拖，
        // 范围说不清、换方向时一下跳过去（用户 11-22）。现在键上画出的扇区（[KeyFlickSector]）就是判定范围。
        freeDirection = letters != null,
        // 横滑动作（如九键 0 键左滑「上一项」）和上下滑一样在键内渐变，不再弹旧的滑动浮窗（用户 10-24）。
        inlineHorizontalPreview = true,
        longPressDrawableIds = longPressDrawableIds.orEmpty(),
        keyWidth = buttonBounds.width,
        longPressMenuCells = longPressMenuCells,
        longPressTextMenu = longPressTextMenu,
        onLongPressSelect = onLongPressSelect,
        longPressTimeoutMillis = longPressTimeoutMillis,
        bubbleTimeoutMillis = inputPreferences.scaledLongPressMs(LETTER_BUBBLE_LONG_PRESS_MS),
        onLongPressFeedback = { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) },
    ).let { rawActions ->
        // 九键拂动键自己定好了四个方向的字母和长按（上面那一段），不再套角标那一套：以前这里把向上拂出的字母也当角标清掉了。
        if (flick != null) return@let rawActions
        val canBindLetterSwipes = flick == null && swipeTarget != null && inputActions.onLetterSwipeAction != null
        val boundMenuCorners = if (canBindLetterSwipes) com.kingzcheung.xime.settings.LetterSwipeBindings.cornerLabels(
            swipeTarget!!.second, swipeTarget.first, inputPreferences.reverseSymbolSwipe) else (null to null)
        // 仅在滑动被接管（nonCornerSlide）时提前挂载自定义上下动作以收进两格长按菜单；未接管时仍在 withSymbolSwipeDirection 之后挂载，保持自定义物理方向不被反转。
        val actions = if (nonCornerSlide && canBindLetterSwipes) {
            rawActions.withLetterSwipes(swipeTarget!!.first, swipeTarget.second, inputActions.onLetterSwipeAction!!)
        } else rawActions
        val longPressSymbolInput = symbolInputText.takeUnless { accentLongPressPriority }
        val menuUpper = boundMenuCorners.first ?: symbolInputText ?: upMenuLabel
        val menuLower = boundMenuCorners.second ?: symbolInputDownText ?: downMenuLabel
        val hasBoundCorners = boundMenuCorners.first != null || boundMenuCorners.second != null
        // 凡当前键的上下滑确实被本键盘的滑行、键盘手写或激活中的笔画辅助接管（排除九键数字键与四向拂动键），
        // 不论是 26 键单字母键还是 14/合并键，一律用两格长按气泡同时提供上角标和下角标，绝不让画在键面上的下角标变成死角标。
        val twoCornerLongPressMenu = nonCornerSlide && (cornerRoutes.inMenu || hasBoundCorners) && !t9GlideOwnsDrag && flick == null &&
            (menuUpper != null || menuLower != null)
        val adapted = if (!cornerSymbols && !hasBoundCorners) actions
        else if (longPressMenuFirst && !longPressItems.isNullOrEmpty()) actions
        // 九键滑行接管 2～9 键时，T9DigitKey 已提供「大写 数字 小写」长按气泡并默认选中数字、松手触发，不被立即上屏覆盖。
        // 下角标排在后面，往右挪过去松手出（以前九键滑行把下角标藏掉，12-13）。
        else if (t9GlideOwnsDrag && !longPressItems.isNullOrEmpty()) actions.withLetterBubbleCorners(null,
            menuLower.takeIf { cornerSymbols || boundMenuCorners.second != null })
        // 外语键盘带变音气泡的键（上角标故意不进默认项）：开了滑行时角标排在变音字母后面，默认项不变，但打得到（12-13）。
        else if (twoCornerLongPressMenu && longPressSymbolInput == null && boundMenuCorners.first == null &&
            !longPressItems.isNullOrEmpty() && longPressCenterItems.isNullOrEmpty())
            actions.withLetterBubbleCorners(
                menuUpper.takeIf { cornerSymbols },
                menuLower.takeIf { cornerSymbols || boundMenuCorners.second != null },
            )
        else if (twoCornerLongPressMenu)
            actions.withGlideCornerMenu(
                menuUpper.takeIf { cornerSymbols || boundMenuCorners.first != null },
                menuLower.takeIf { cornerSymbols || boundMenuCorners.second != null },
                inputPreferences.symbolLongPressMs,
            )
        else if (!nonCornerSlide && cornerSymbols && symbolInputMode == SymbolInputMode.SWIPE_UP && !longPressItems.isNullOrEmpty())
            actions.withLetterBubbleCorners(longPressSymbolInput, symbolInputDownText)
        // 底排标点固定上滑（空格两侧标点、数字键盘点键）：角标滑动开启时上滑和长按都输入角标；其他滑动功能开启时只留长按。
        else actions.withSymbolInput(if (keepSymbolSwipeOnLongPress && !nonCornerSlide) SymbolInputMode.LONG_PRESS else symbolInputMode,
            longPressSymbolInput, keepSymbolSwipeOnLongPress && !nonCornerSlide, inputPreferences.symbolLongPressMs)
        // 非「角标符号」滑动功能真正接管当前键时，长按已从 onUp/onDown 取走回调，剩下的键上滑动清零让位，保持同一时刻只有一种滑动功能。
        if (nonCornerSlide) adapted.copy(
            onUp = if (upMenuLabel != null || boundMenuCorners.first != null) null else adapted.onUp,
            onDown = if (downMenuLabel != null || boundMenuCorners.second != null) null else adapted.onDown,
            onLeft = if (canBindLetterSwipes && !letterSwipeLayout) null else adapted.onLeft,
            onRight = if (canBindLetterSwipes && !letterSwipeLayout) null else adapted.onRight,
            upText = if (upMenuLabel != null || boundMenuCorners.first != null) null else adapted.upText,
            downText = if (downMenuLabel != null || boundMenuCorners.second != null) null else adapted.downText,
            leftText = if (canBindLetterSwipes && !letterSwipeLayout) null else adapted.leftText,
            rightText = if (canBindLetterSwipes && !letterSwipeLayout) null else adapted.rightText,
            upPreviewText = if (upMenuLabel != null || boundMenuCorners.first != null) null else adapted.upPreviewText,
            downPreviewText = if (downMenuLabel != null || boundMenuCorners.second != null) null else adapted.downPreviewText,
            blockUpSwipe = adapted.blockUpSwipe || upMenuLabel != null || boundMenuCorners.first != null,
            blockDownSwipe = adapted.blockDownSwipe || downMenuLabel != null || boundMenuCorners.second != null,
        )
        // 角标 + 笔画：上下滑留给角标，长按再给一份上下两格（打拼音时上下滑归笔画，只剩长按出符号）。
        else if (strokeKeepsCorners && adapted.longPressItems.isEmpty() && adapted.onLongPress == null)
            adapted.withGlideCornerMenu(
                menuUpper.takeIf { cornerSymbols || boundMenuCorners.first != null },
                menuLower.takeIf { cornerSymbols || boundMenuCorners.second != null },
                inputPreferences.symbolLongPressMs,
            ).copy(onUp = adapted.onUp, onDown = adapted.onDown,
                blockUpSwipe = adapted.blockUpSwipe, blockDownSwipe = adapted.blockDownSwipe)
        else adapted
    }.let {
        if (followSymbolSwipeDirection) it.withSymbolSwipeDirection(inputPreferences.reverseSymbolSwipe) else it
    }
    val effectiveActions = if (nonCornerSlide || flick != null || swipeTarget == null || inputActions.onLetterSwipeAction == null) gestureActions
        else gestureActions.withLetterSwipes(swipeTarget.first, swipeTarget.second, inputActions.onLetterSwipeAction)
    val currentActions by rememberUpdatedState(effectiveActions.let { actions ->
        // 没有动作的方向滑出去以后交给键盘找手指下的键，松手按那个键（有动作的方向照旧出它的东西，见 slideTaps）。
        // 合并键（qw）开着左右选字母时也一样（12-18 平板：仅长按下滑到 as 松手被吞）：左右有字母，sides 为假，
        // 只有竖着滑出没有动作的上下边才算；九键拂动四个方向都有字母，不参与。
        val sides = slideTapSides && actions.onLeft == null && actions.onRight == null
        if (!slideTaps || ctrlTargets == null || flick != null ||
            actions.onUp != null && actions.onDown != null && !sides) actions
        else actions.copy(
            // 按这个键记是哪根手指在滑（两只拇指同时滑出各自的键时各按各的）。
            slideOver = { p -> ctrlTargets.slideOver(Offset(slideOrigin[0] + p.x, slideOrigin[1] + p.y), slideOrigin) },
            slideRelease = { ctrlTargets.slideRelease(slideOrigin) },
            slideCancel = { ctrlTargets.slideCancel(slideOrigin) },
            slideSides = sides,
        )
    })
    // 门禁测试拿键上实际挂的手势和设置页算的比对（KeyGesturePlanGateTest）；平时是 null，不做事。
    LocalKeyActionsProbe.current?.let { probe -> androidx.compose.runtime.SideEffect { probe(letterGroup ?: text, currentActions) } }

    // 同一组文字只建一次：手指移动时圆盘不因标签“换了个对象”而整个重画。
    val discLabels = if (flick == null && letters == null && !fourteenSingle) null else effectiveActions.let { actions ->
        val left = actions.leftText
        val up = actions.upPreviewText ?: actions.upText
        val right = actions.rightText
        val down = actions.downPreviewText ?: actions.downText
        remember(text, left, up, right, down) {
            buildMap {
                put(KanaFlickDirection.TAP, text)
                left?.let { put(KanaFlickDirection.LEFT, it) }
                up?.let { put(KanaFlickDirection.UP, it) }
                right?.let { put(KanaFlickDirection.RIGHT, it) }
                down?.let { put(KanaFlickDirection.DOWN, it) }
            }.filterValues { it.isNotEmpty() }
        }
    }
    val discDirection = flickPreview?.takeIf { it.progress >= 1f }?.let { preview ->
        when (preview.origin) {
            KeyFlickOrigin.LEFT -> KanaFlickDirection.LEFT
            KeyFlickOrigin.RIGHT -> KanaFlickDirection.RIGHT
            KeyFlickOrigin.TOP, KeyFlickOrigin.TOP_END ->
                if (discLabels?.get(KanaFlickDirection.DOWN) == preview.text &&
                    discLabels[KanaFlickDirection.UP] != preview.text) KanaFlickDirection.DOWN else KanaFlickDirection.UP
            KeyFlickOrigin.BOTTOM, KeyFlickOrigin.BOTTOM_START ->
                if (discLabels?.get(KanaFlickDirection.UP) == preview.text &&
                    discLabels[KanaFlickDirection.DOWN] != preview.text) KanaFlickDirection.UP else KanaFlickDirection.DOWN
        }
    } ?: KanaFlickDirection.TAP
    // 「长按输入」时按住就是要长按出角标：方向盘不再按住 180 毫秒就弹，免得按下去先冒出方向盘再换成角标气泡；
    // 拂出去时照样出方向盘（用户 11-09：按下时不出气泡，到点输入时才出，松手消失）。
    val holdCommitsSymbol = gestureActions.longPressBubbleText != null
    if (discKey && !holdCommitsSymbol) LaunchedEffect(isPressed) {
        if (isPressed) {
            delay(FLICK_DISC_HOLD_MS)
            discRevealed = true
            if (!longPressShown) onSwipeStateChange?.invoke(SwipeState(), liveBounds.current(buttonBounds, "key $text"))
        }
    }
    val showDisc = discKey && discRevealed && isPressed && !longPressShown &&
        discLabels != null && discLabels.size > 1
    val flickFade = rememberKeyFlickFade(flickPreview)

    val shiftTargets = LocalShiftSlideTargets.current
    val dragSpace = LocalKeyDragSpace.current
    var dragBounds by remember { mutableStateOf(Rect.Zero) }
    val shiftToken = remember { Any() }
    val maxShiftLetters = if (pairedLetterKeys) 2 else 1
    // 俄、韩、西、德语键盘上的 й ㅂ ñ ä 也是字母键：Shift 拖过去打大写、按住 !@# 当 Ctrl（用户 11-17）。
    val shiftLetters = (letterGroup ?: text).takeIf { group ->
        group.length in 1..maxShiftLetters && group.all(com.kingzcheung.xime.settings.LetterLanguage::isKeyLetter)
    }
    val currentLetterSelection by rememberUpdatedState(onLetterSelection)
    androidx.compose.runtime.DisposableEffect(shiftTargets, shiftToken) {
        onDispose { shiftTargets?.remove(shiftToken) }
    }
    androidx.compose.runtime.SideEffect {
        if (ctrlShortcutLetter != null) shiftTargets?.putCtrl(shiftToken, ctrlShortcutLetter, dragBounds)
        else if (shiftLetters != null) shiftTargets?.put(shiftToken, shiftLetters, dragBounds) { uppercase ->
            currentActions.onPress()
            try { currentLetterSelection?.invoke(uppercase) ?: currentActions.onTap() }
            finally { currentActions.onRelease() }
        } else shiftTargets?.remove(shiftToken)
    }
    val shiftHovered = (shiftLetters != null || ctrlShortcutLetter != null) && shiftTargets?.hovered?.bounds?.center?.let(dragBounds::contains) == true
    // 滑到哪个键按哪个键：每个键都登记位置和点按；手指滑到的键画按下，按下的那个键滑走以后不再画按下。
    val slideToken = remember { Any() }
    androidx.compose.runtime.DisposableEffect(shiftTargets, slideToken) {
        onDispose { shiftTargets?.removeSlideTap(slideToken) }
    }
    androidx.compose.runtime.SideEffect {
        if (slideTaps && dragBounds != Rect.Zero) shiftTargets?.putSlideTap(slideToken, dragBounds) {
            currentActions.onPress()
            try { currentActions.onTap() } finally { currentActions.onRelease() }
        } else shiftTargets?.removeSlideTap(slideToken)
    }
    val slideHovered = shiftTargets?.slideHovered === slideToken
    // 炫光跟着手指走（用户 11-16）：滑到的键亮，起手的键滑走就淡出；其余键不参与（null），不因开始滑动而重组动画。
    val slideGlow = when {
        slideHovered -> true
        shiftTargets?.sliding == true && isPressed -> false
        else -> null
    }
    // 按住符号键当 Ctrl：单字母键换成快捷键键面（用户 10-24）；按满时限才换，渐变出来，松手立刻换回（用户 10-31）。
    // 九键数字键换成它代表的字母的用途，左上角写数字（用户 11-03）。
    // 俄、韩语键盘按位置换成 26 键的字母（ЙЦУКЕН 的 с 是 Ctrl+C）；ñ、х 这类没有对应字母的键不换键面。
    val ctrlLetter = (ctrlShortcutLetter ?: shiftLetters?.singleOrNull()?.let { shiftTargets?.ctrlLetter(it) })
        ?.takeIf { shiftTargets?.ctrlFaces == true }
    // 从 0 起渐变：14 键这时才拆成单字母键，新键也要渐变出来，不能一出现就是快捷键键面。
    val ctrlFade = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(ctrlLetter != null) {
        if (ctrlLetter != null) ctrlFade.animateTo(1f, androidx.compose.animation.core.tween(CTRL_FACE_FADE_MS))
        else ctrlFade.snapTo(0f)
    }
    // 双拼键位提示：这个键代表的翘舌声母和韵母（只在开着开关的双拼 26 键有）。开着时所有字母键都不画上下角标
    // （没有提示的 a、e 也一样），滑动照常。
    val doublePinyinHints = LocalDoublePinyinKeyHints.current
    val doublePinyinHint = doublePinyinHints?.forKey(letterGroup ?: text)
    val dpHidesCorners = doublePinyinHints?.hidesCornerLabels(letterGroup ?: text) == true
    // 开着上方或下方角标提示时，角标不藏，和键位提示分层排开，由 DoublePinyinCornerFace 一起画（用户 11-01 去掉了
    // 「和角标一起显示」开关；以前打开过它的照旧分层）。紧凑键面不支持，照旧藏角标。
    val longSwipeDownLabels = LocalLongSwipeDownLabels.current && layoutMode != ButtonLayout.COMPACT
    val dpWithCorners = dpHidesCorners && layoutMode != ButtonLayout.COMPACT &&
        LocalKeyboardInputPreferences.current.let { it.doublePinyinKeyHintsWithCorners || it.swipeUpHints || it.swipeDownHints }

    val frostedGlass = LocalKeyboardInputPreferences.current.frostedGlass
    val themeLook = currentThemeLook()
    val effectiveBackground = if (isTypingKey && themeLook != null && customLayout == null) {
        themeLook.varyKeyTone(resolvedBackground, letterGroup ?: text)
    } else resolvedBackground
    val hexagonal = LocalHoneycombKeys.current && (letterGroup ?: text).let { it.length == 1 && it[0].lowercaseChar() in 'a'..'z' }
    val keyCornerRadius = LocalKeyCornerRadius.current
    val shadowModifier = if (hexagonal) Modifier else Modifier.themeKeyShadow(
        look = themeLook,
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        cornerRadius = keyCornerRadius,
        backgroundColor = effectiveBackground,
        frostedGlassEnabled = frostedGlass.enabled,
        crispColor = ::crispShadowColor,
    )
    val keyClipShape = remember(keyCornerRadius, hexagonal) { if (hexagonal) HexagonShape else RoundedCornerShape(keyCornerRadius) }
    val keyLabelFontFamily = AppFonts.keyLabelFontFamily
    val keyFontFamily = AppFonts.keyFontFamilyFor(themeLook)

    val touchLetter = letterGeometry?.touchCode(text, letterGroup)?.takeIf { dragSpace.card == null }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth()
            .screenReaderKey(text) { currentActions.run { onPress(); try { onTap() } finally { onRelease() } } }
            .then(if (shiftLetters?.length == 2) Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    ctrlTapFraction[0] = if (size.width > 0) down.position.x / size.width else 0.5f
                }
            } else Modifier)
            .then(if (touchLetter != null) Modifier.pointerInput(touchLetter) {
                // 每根按下的手指都记：两只拇指交叠连打同一个键（uu）时，后一下不等前一下抬起。
                awaitPointerEventScope { while (true) for (change in awaitPointerEvent(PointerEventPass.Initial).changes)
                    if (change.changedToDownIgnoreConsumed())
                        com.kingzcheung.xime.keyboard.LiveTouch.record(touchLetter, touchOrigin[0] + change.position.x,
                            touchOrigin[1] + change.position.y)
                }
            } else Modifier)
            .pointerInput(reserveDragForGlide, letterGlideOwnsDrag, letterDragClaimKeys) {
                // 滑行没接管的拖动抬手仍算点按（用户 11-10：快打一句吞一半的键）。键盘上手写接管得更远，没到也算点按。
                detectExclusiveKeyGestures(reserveDragForGlide, letterGlide = letterGlideOwnsDrag,
                    claimSpanKeys = letterDragClaimKeys) { currentActions }
            }
            .padding(edgeContentPadding)
            .onGloballyPositioned { coordinates ->
                buttonBounds = coordinates.boundsInRoot()
                liveBounds.coordinates = coordinates
                if (shiftTargets != null) dragBounds = if (dragSpace.card == null) buttonBounds else dragSpace.bounds(coordinates)
                // 手势里的坐标从加 edgeContentPadding 之前的外框量起：减掉左、上边距才是键盘坐标的原点。
                slideOrigin[0] = dragBounds.left - with(density) { edgeContentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr).toPx() }
                slideOrigin[1] = dragBounds.top - with(density) { edgeContentPadding.calculateTopPadding().toPx() }
                // 滑行的键位与轨迹同在键盘卡片坐标里：悬浮键盘旋转后 boundsInRoot 是斜放键的外接框，滑行会落到别的键。
                letterGeometry?.place(text, if (dragSpace.card == null) buttonBounds else dragSpace.bounds(coordinates), letterGroup)
                if (touchLetter != null) {
                    touchOrigin[0] = buttonBounds.left - with(density) { edgeContentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr).toPx() }
                    touchOrigin[1] = buttonBounds.top - with(density) { edgeContentPadding.calculateTopPadding().toPx() }
                }
            }
            .padding(scaledKeyVisualPadding())
            .then(if (hexagonal) Modifier.honeycombCap() else Modifier)
            .keyGlow(Modifier.then(shadowModifier)
            .clip(keyClipShape)
            .pressableKeyFill(
                effectiveBackground,
                if (frostedGlass.enabled) textColor else resolvedText,
                isHighlighted,
                alwaysHighlight = if (shiftTargets != null) {
                    { shiftTargets.ctrl && shiftHovered }
                } else null,
            ) {
                shiftHovered || slideHovered || (isPressed && !longPressShown && shiftTargets?.sliding != true)
            },
                // 键缝动效的长按进度：按这个键实际生效的那套手势算（角标长按、长按菜单、九键数字或外层长按），没有长按就不画。
                gapLightHoldMillis = customHoldMillis ?: effectiveActions.longPressDelayMillis(
                    androidx.compose.ui.platform.LocalViewConfiguration.current.longPressTimeoutMillis),
                slideLit = slideGlow)
            .then(if (hexagonal) Modifier.honeycombLabelArea() else Modifier),
        contentAlignment = if (layoutMode == ButtonLayout.COMPACT) Alignment.TopStart else Alignment.Center
    ) {
        val contentScale = keyContentScale(maxWidth.value, maxHeight.value)
        val defaultFontSize = KeyboardKeyMetrics.LabelSize.value
        val badgeClearanceDp = if (badgeText != null && text.length >= 2) 12f else 0f
        val rawBaseSp = (if (fontSize != TextUnit.Unspecified) fontSize.value else defaultFontSize) *
            (themeLook?.scaleForLabel(text) ?: 1f)
        val labelSize = keyLabelSizeSp(text,
            rawBaseSp,
            (maxWidth.value - badgeClearanceDp).coerceAtLeast(14f), maxHeight.value, density.fontScale,
            LocalKeyboardInputPreferences.current.keyTextScale)
        val isDarkKey = effectiveBackground.luminance() < 0.45f
        val textShadow = themeLook?.textShadow(isDarkKey)
        val baseTextStyle = LocalTextStyle.current
        val mainTextStyle = remember(baseTextStyle, textShadow) {
            if (textShadow != null) baseTextStyle.copy(shadow = textShadow) else baseTextStyle
        }
        val upHintAlpha = themeLook?.cornerHintAlpha ?: 0.6f
        val downHintAlpha = themeLook?.cornerHintAlpha ?: 0.5f
        val hintThemeScale = when {
            themeLook != null && themeLook.letterSizeScale >= 1.25f -> 0.85f
            themeLook != null && themeLook.letterSizeScale >= 1.10f -> 0.90f
            else -> 1f
        }
        val userHintScale = inputPreferences.cornerHintScale
        val hintScale = adaptiveHintScale(contentScale) * hintThemeScale * userHintScale
        val effectiveSwipeFontSize = (swipeHintFontSp(swipeFontSize.value, contentScale) * hintThemeScale * userHintScale).sp
        // 实际键帽太小时只留主字符，灰色上下滑提示不再挤在键面上。
        val hintsVisible = showKeyHints(maxWidth.value, maxHeight.value, LocalDpPerMillimeter.current)
        val compactIconSize = keyIconSizeDp(maxWidth.value, maxHeight.value, 16f).dp
        val mainIconSize = keyIconSizeDp(maxWidth.value, maxHeight.value, iconSizeDp).dp
        val keyHeight = maxHeight
        // 快捷键键面画在里层 Box 里，那里拿不到 BoxWithConstraints 的 maxWidth，先取出来。
        val keyWidthDp = maxWidth.value
        // 和角标一起显示时键面实际写的上下角标（截短规则同下面单独画角标时）。
        val dpUpCorner = upCornerLabel?.takeIf { it.isNotEmpty() && it != badgeText }
            ?.let { cornerPunctuationKeyLabel(if (it.length <= 4) it else it.take(4)) }
        val dpDownCorner = downCornerLabel?.takeIf { it.isNotEmpty() }
            ?.let { cornerPunctuationKeyLabel(if (it.length <= 4) it else it.take(4)) }
        // 放不下（键太小）时为 null：这个键退回只画键位提示、不画角标，不让两者重叠。
        val dpCornerLayout = if (dpWithCorners && hintsVisible) fitDoublePinyinWithCorners(
            doublePinyinHint?.initial, doublePinyinHint?.finals.orEmpty(), dpUpCorner, dpDownCorner,
            maxWidth.value, maxHeight.value, effectiveSwipeFontSize.value, labelSize, density.fontScale) else null
        val dpFallbackLetterSp = if (dpWithCorners && hintsVisible && dpCornerLayout == null) {
            uniformDoublePinyinCornerLetterSp(maxHeight.value, effectiveSwipeFontSize.value, labelSize, density.fontScale)
                ?.let { minOf(labelSize, it) }
        } else null
        val renderedLetterSp = dpCornerLayout?.letterSp ?: dpFallbackLetterSp ?: labelSize
        val dpHint = doublePinyinHint?.takeIf { hintsVisible && dpCornerLayout == null }
        val dpFinals = dpHint?.let { fitDoublePinyinFinals(it.finals, maxWidth.value - 6f, maxHeight.value * 0.42f,
            effectiveSwipeFontSize.value, density.fontScale) }
        // 下滑标签写得长的键盘（导入的乱序十七的韵母助记）：下滑标签写在键底部一行，主标签上移半行，见 [LocalLongSwipeDownLabels]。
        // 排法不看滑动预览，滑动时那一行照角标一样淡出，主标签不跳。
        val downLine = if (longSwipeDownLabels && hintsVisible && !dpHidesCorners && dpHint == null &&
            !downCornerLabel.isNullOrBlank()) fitSwipeDownLine(downCornerLabel, maxWidth.value - 6f, maxHeight.value * 0.42f,
            effectiveSwipeFontSize.value, density.fontScale) else null
        Box(Modifier.fillMaxSize().keyFace(isTypingKey && inputPreferences.blindTyping).graphicsLayer {
            alpha = (1f - if (ctrlLetter != null) ctrlFade.value else 0f) * (if (showDisc) 1f else 1f - flickFade.strongest)
        }, contentAlignment = if (layoutMode == ButtonLayout.COMPACT) Alignment.TopStart else Alignment.Center) {
            if (layoutMode == ButtonLayout.COMPACT) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (icon != null) {
                        Icon(
                            painter = icon,
                            contentDescription = text,
                            tint = resolvedText,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(top = 2.dp, start = 4.dp)
                                .size(compactIconSize)
                        )
                    } else {
                        Text(
                            text = customLayoutLabel(customLayout, punctuationKeyLabel(text), glassLabelSurface ?: effectiveBackground, customAccent, textColor),
                            color = resolvedText,
                            fontSize = labelSize.sp,
                            fontWeight = themeLook?.weightForLabel(text)
                                ?: if (text.length > 2) maxOf(FontWeight.Medium, ThemeLooks.keyLabelWeight) else ThemeLooks.keyLabelWeight,
                            letterSpacing = themeLook?.letterSpacingForLabel(text) ?: TextUnit.Unspecified,
                            textAlign = TextAlign.Start,
                            maxLines = 1,
                            lineHeight = (labelSize * 1.2f).sp,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(top = 2.dp, start = 4.dp),
                            fontFamily = keyFontFamily,
                            style = mainTextStyle,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .fillMaxHeight()
                            .padding(start = 4.dp, top = 4.dp, end = 4.dp, bottom = 2.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        val swipeUpHint = upCornerLabel
                        if (hintsVisible && !dpHidesCorners && flickPreview?.fromTop != true && !swipeUpHint.isNullOrEmpty()) {
                            val displayText = if (swipeUpHint.length <= 2) swipeUpHint else swipeUpHint.take(2)
                            Text(
                                text = cornerPunctuationKeyLabel(displayText),
                                color = keyHintColor(resolvedText, frostedGlass, upHintAlpha, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                                fontSize = effectiveSwipeFontSize,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                lineHeight = 1.sp
                            )
                        }

                        val swipeDownHint = downCornerLabel
                        if (hintsVisible && !dpHidesCorners && flickPreview?.fromTop != false && !swipeDownHint.isNullOrEmpty()) {
                            val hasChinese = swipeDownHint.any { it in '\u4e00'..'\u9fff' || it in '\u3400'..'\u4dbf' || it in '\uf900'..'\ufaff' }
                            val adjustedFontSize = if (hasChinese && effectiveSwipeFontSize > 6.sp) (effectiveSwipeFontSize.value * 0.85f).sp else effectiveSwipeFontSize
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.BottomStart
                            ) {
                                val displayText = if (swipeDownHint.length <= 12) swipeDownHint else swipeDownHint.take(12)
                                Text(
                                    text = cornerPunctuationKeyLabel(displayText),
                                    color = keyHintColor(resolvedText, frostedGlass, 0.7f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                                    fontSize = adjustedFontSize,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Start,
                                    maxLines = 3,
                                    lineHeight = adjustedFontSize,
                                    fontFamily = keyLabelFontFamily
                                )
                            }
                        }
                    }
                }
            } else {
                if (icon != null) {
                    Icon(
                        painter = icon,
                        contentDescription = text,
                        tint = resolvedText,
                        modifier = Modifier.size(mainIconSize)
                    )
                } else {
                    val mainLabel = customLayoutLabel(customLayout, punctuationKeyLabel(text), glassLabelSurface ?: effectiveBackground, customAccent, textColor)
                    // 笔画键 一丨丿丶乛 按同一线宽自己画，不随手机字体变细、粗细不一（见 [keycapStrokeLabel]）。
                    val strokeLabel = keycapStrokeLabel(mainLabel)
                    Text(
                        text = strokeLabel ?: mainLabel,
                        inlineContent = if (strokeLabel != null) keycapStrokeInlineContent(mainLabel.text, resolvedText) else emptyMap(),
                        // 双拼键位提示的韵母在字母下面：字母上移半个提示高，两者一起居中。
                        modifier = Modifier.fillMaxWidth().offset(y = if (dpCornerLayout != null) dpCornerLayout.letterOffsetDp.dp
                            else if (dpHint != null) (-(dpFinals?.heightDp ?: 0f) / 2f).dp
                            else if (downLine != null) (-downLine.heightDp / 2f).dp
                            else if (hintsVisible && !upCornerLabel.isNullOrEmpty() && keyHeight >= 40.dp) 2.dp else 0.dp)
                            // 和角标一起显示：字母框固定为 1.2 倍字号高、居中、超出裁掉，备用字体（全角分号等）不会伸进上下层。
                            .then(if (dpCornerLayout != null) Modifier
                                .height((dpCornerLayout.letterSp * 1.2f * density.fontScale).dp)
                                .clipToBounds().wrapContentHeight(unbounded = true) else Modifier),
                        color = resolvedText,
                        fontSize = renderedLetterSp.sp,
                        lineHeight = (renderedLetterSp * 1.2f).sp,
                        fontWeight = themeLook?.weightForLabel(text)
                            ?: if (text.length > 2) maxOf(FontWeight.Medium, ThemeLooks.keyLabelWeight) else ThemeLooks.keyLabelWeight,
                        letterSpacing = themeLook?.letterSpacingForLabel(text) ?: TextUnit.Unspecified,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        fontFamily = keyFontFamily,
                        style = mainTextStyle,
                    )
                }

                // 上滑提示与角标文字相同（如九键/笔画上滑输入键面数字）时不再重复渲染提示，
                // 角标已表达该信息；swipeText 状态保持非空，上滑触发与气泡不受影响。
                if (hintsVisible && !dpHidesCorners && flickPreview?.fromTop != true && !upCornerLabel.isNullOrEmpty() && upCornerLabel != badgeText) {
                    val keyLabel = upCornerLabel
                    val displayText = if (keyLabel.length <= 4) keyLabel else keyLabel.take(4)
                    Text(
                        text = cornerPunctuationKeyLabel(displayText),
                        color = keyHintColor(resolvedText, frostedGlass, upHintAlpha, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                        fontSize = effectiveSwipeFontSize,
                        lineHeight = (effectiveSwipeFontSize.value * 1.2f).sp,
                        fontWeight = if (themeLook?.cornerHintAlpha != null) FontWeight.Normal else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 5.dp),
                        fontFamily = keyLabelFontFamily
                    )
                }

                if (downLine == null && hintsVisible && !dpHidesCorners && flickPreview?.fromTop != false && !downCornerLabel.isNullOrEmpty()) {
                    val displayText = if (downCornerLabel.length <= 4) downCornerLabel else downCornerLabel.take(4)
                    Text(
                        text = cornerPunctuationKeyLabel(displayText),
                        color = keyHintColor(resolvedText, frostedGlass, downHintAlpha, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                        fontSize = effectiveSwipeFontSize,
                        lineHeight = (effectiveSwipeFontSize.value * 1.2f).sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomStart).padding(start = 5.dp, bottom = 2.dp),
                        fontFamily = keyLabelFontFamily
                    )
                }

                // 「上方角标提示」关闭时不绘制九键 1～9 的数字角标，上滑输入数字照常保留（#830）。
                if (badgeText != null && LocalKeyboardInputPreferences.current.swipeUpHints &&
                    !(flickPreview?.fromTop == true && flickPreview?.text == badgeText)) {
                    Text(
                        text = badgeText,
                        color = keyHintColor(resolvedText, frostedGlass, downHintAlpha, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                        fontSize = (10f * hintScale).sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        lineHeight = 1.sp,
                        modifier = Modifier.keyFace(inputPreferences.blindTyping && badgeText.singleOrNull()?.isDigit() == true)
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 6.dp)
                    )
                }
            }
            if (dpCornerLayout != null) DoublePinyinCornerFace(doublePinyinHint, dpCornerLayout,
                upCorner = dpUpCorner?.takeIf { flickPreview?.fromTop != true },
                downCorner = dpDownCorner?.takeIf { flickPreview?.fromTop != false },
                initialColor = keyHintColor(resolvedText, frostedGlass, 0.7f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                finalsColor = keyHintColor(resolvedText, frostedGlass, 0.6f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                upColor = keyHintColor(resolvedText, frostedGlass, 0.6f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                downColor = keyHintColor(resolvedText, frostedGlass, 0.5f, LocalKeyboardInputPreferences.current.cornerHintOpacity), fontFamily = keyLabelFontFamily)
            if (downLine != null && flickPreview?.fromTop != false) DoublePinyinKeyHintFace(DoublePinyinKeyHint(null, emptyList()),
                downLine, effectiveSwipeFontSize, initialColor = Color.Unspecified,
                finalsColor = keyHintColor(resolvedText, frostedGlass, 0.5f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                fontFamily = keyLabelFontFamily)
            if (dpHint != null) DoublePinyinKeyHintFace(dpHint, dpFinals, effectiveSwipeFontSize,
                initialColor = keyHintColor(resolvedText, frostedGlass, 0.7f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                finalsColor = keyHintColor(resolvedText, frostedGlass, 0.6f, LocalKeyboardInputPreferences.current.cornerHintOpacity), fontFamily = keyLabelFontFamily)
        }
        if (ctrlLetter != null) Box(Modifier.matchParentSize().graphicsLayer { alpha = ctrlFade.value }) {
            CtrlShortcutFace(ctrlLetter, resolvedText, frostedGlass, labelSize,
                effectiveSwipeFontSize, hintsVisible, keyWidthDp, keyFontFamily,
                cornerLabel = badgeText?.takeIf { ctrlShortcutLetter != null } ?: ctrlLetter.uppercase())
        }
        else if (showDisc && discLabels != null) {
            KanaDirectionIndicator(discDirection, MaterialTheme.colorScheme.primary.copy(alpha = .6f))
            DirectionDiscPreview(discLabels, discDirection, resolvedBackground, resolvedText, contentScale)
        } else {
            // 四向键（14 键双字母键、九键拂动）拖动时在键上画出各方向的触发夹角，手指所在扇区随距离加深（用户 11-22）。
            if (currentActions.freeDirection) flickPreview?.let { preview ->
                KeyFlickSector(keyFlickDragDirection(preview, currentActions.upPreviewFromTop, currentActions.downPreviewFromTop),
                    MaterialTheme.colorScheme.primary, preview.progress)
            }
            KeyFlickLabels(flickFade, resolvedText, maxWidth.value, maxHeight.value, effectiveSwipeFontSize.value, labelSize,
                icons = buildMap {
                    swipeLeftIcon?.let { put(KeyFlickOrigin.LEFT, it) }
                    swipeRightIcon?.let { put(KeyFlickOrigin.RIGHT, it) }
                }, iconSizeDp = mainIconSize.value)
        }
    }
}

@Composable
fun IconKeyButton(
    icon: Painter,
    onClick: () -> Unit,
    backgroundColor: Color,
    iconColor: Color,
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false,
    iconSize: androidx.compose.ui.unit.Dp = KeyboardKeyMetrics.FunctionIconSize,
    onPress: (() -> Unit)? = null,
    onRelease: (() -> Unit)? = null,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    contentDescription: String? = null,
    /** 键缝动效里这个键画什么（回车：点一下整排往上扫；删除：往里收）。 */
    gapLight: GapLightKind = GapLightKind.PRESS,
    /** 长按做的事；为空时长按松手照旧算点一下（和以前一样）。 */
    onLongClick: (() -> Unit)? = null,
) {
    var keyDown by remember { mutableStateOf(false) }
    val isPressed = LocalKeyboardInputPreferences.current.keyHighlightEnabled && keyDown
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnRelease by rememberUpdatedState(keyReleaseOrShared(onRelease, onPress != null))
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val hasLongClick = onLongClick != null
    // 键缝动效：这个键点了一下并且生效时告诉光层（回车整排往上扫）。
    val gapLightTrigger = remember { KeyGapLightTrigger() }
    val density = LocalDensity.current

    val frostedGlass = LocalKeyboardInputPreferences.current.frostedGlass
    val themeLook = currentThemeLook()
    val isEnter = gapLight == GapLightKind.SWEEP
    val shiftTargets = if (isEnter) LocalShiftSlideTargets.current else null
    val ctrlEnterHovered = isEnter && shiftTargets?.ctrl == true &&
        shiftTargets.hovered?.key == ShiftSlideTargets.ENTER_KEY
    val enterStyle = if (isEnter) themeLook?.enterStyle else null
    val isCapsule = enterStyle == ThemeEnterStyle.CAPSULE
    val keyCornerRadius = LocalKeyCornerRadius.current
    val shadowModifier = Modifier.themeKeyShadow(
        look = themeLook,
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        cornerRadius = keyCornerRadius,
        backgroundColor = backgroundColor,
        frostedGlassEnabled = frostedGlass.enabled,
        capsule = isCapsule,
        crispColor = ::crispShadowColor,
    )
    val keyClipShape = remember(keyCornerRadius, isCapsule) {
        if (isCapsule) CircleShape else RoundedCornerShape(keyCornerRadius)
    }
    
    // 辅助函数：生成更深的颜色（混合黑色）
    fun darkenColor(color: Color, factor: Float = 0.15f): Color {
        return Color(
            red = (color.red * (1 - factor)).coerceIn(0f, 1f),
            green = (color.green * (1 - factor)).coerceIn(0f, 1f),
            blue = (color.blue * (1 - factor)).coerceIn(0f, 1f),
            alpha = color.alpha
        )
    }
    
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth()
            .screenReaderKey(contentDescription) { currentOnPress?.invoke(); currentOnClick(); currentOnRelease?.invoke() }
            .pointerInput(hasLongClick) {
                detectTapGestures(
                    onPress = {
                        keyDown = true
                        currentOnPress?.invoke()
                        tryAwaitRelease()
                        keyDown = false
                        currentOnRelease?.invoke()
                    },
                    onLongPress = if (hasLongClick) ({ currentOnLongClick?.invoke() }) else null,
                    onTap = {
                        // 比这个键早按下、还没抬的键先出字（按着最后一个字母就点了回车），见 KeyPressOrder。
                        KeyPressOrder.settleAll()
                        gapLightTrigger.tap()
                        currentOnClick()
                    }
                )
            }
            .padding(scaledKeyVisualPadding())
            .keyGlow(Modifier.then(shadowModifier)
            .clip(keyClipShape)
            .background(frostedKeyColor(
                backgroundColor, iconColor, frostedGlass,
                legacyStateColor = if (isPressed) darkenColor(backgroundColor, 0.1f)
                else if (isHighlighted) darkenColor(backgroundColor, 0.2f)
                else backgroundColor,
                pressed = isPressed, highlighted = isHighlighted,
                opacityScale = glassFunctionKeyScale(backgroundColor),
                functionDepth = glassFunctionKeyDepth(backgroundColor),
            ))
            .keyHeldHighlight(ctrlEnterHovered), materialLevel = com.kingzcheung.xime.ui.theme.MaterialLevel.RAISED, gapLight = gapLight,
                gapLightHoldMillis = if (hasLongClick) androidx.compose.ui.platform.LocalViewConfiguration.current.longPressTimeoutMillis else null,
                gapLightTrigger = gapLightTrigger, capsule = isCapsule),
        contentAlignment = Alignment.Center
    ) {
        if (enterStyle == ThemeEnterStyle.SOFT_COMPOUND && !frostedGlass.enabled && maxWidth >= 40.dp && maxHeight >= 28.dp) {
            val innerTint = lerp(
                backgroundColor,
                iconColor,
                if (backgroundColor.luminance() > 0.5f) 0.088f else 0.16f,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 5.5.dp, vertical = 5.dp)
                    .clip(CircleShape)
                    .background(innerTint),
            )
        }
        Icon(
            painter = icon,
            contentDescription = contentDescription,
            tint = iconColor,
            modifier = Modifier.size(keyIconSizeDp(maxWidth.value, maxHeight.value, iconSize.value).dp)
        )

        // 右上角小圆点指示 — 仅在 isHighlighted 时显示
        if (isHighlighted) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(iconColor)
            )
        }
    }
}

@Composable
fun SwipeableIconKeyButton(
    icon: Painter,
    onClick: () -> Unit,
    backgroundColor: Color,
    iconColor: Color,
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false,
    iconSize: androidx.compose.ui.unit.Dp = KeyboardKeyMetrics.FunctionIconSize,
    swipeText: String? = null,
    onSwipe: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onPress: (() -> Unit)? = null,
    onRelease: (() -> Unit)? = null,
    // 上滑/下滑/左滑增强
    swipeUpLabel: String? = null,
    swipeDownLabel: String? = null,
    onSwipeUp: (() -> Unit)? = null,
    onSwipeDown: (() -> Unit)? = null,
    onSwipeLeft: (() -> Unit)? = null,
    onSwipeStateChange: ((SwipeState, Rect) -> Unit)? = null,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    visualPadding: PaddingValues? = null,
    upFeedback: KeyFlickFeedback = KeyFlickFeedback.NORMAL,
    downFeedback: KeyFlickFeedback = KeyFlickFeedback.NORMAL,
    followSymbolSwipeDirection: Boolean = false,
    distanceDelete: Boolean = false,
    /** 删除键：按住连删按「长按删除速度」。会左右滑动删除的键都是删除键；手写的删除键不接滑动，单独标。 */
    deleteKey: Boolean = distanceDelete,
    /** 键缝动效：删除键往里收，其余功能键按下亮；九键合并的大回车传 SWEEP，和普通回车一样。 */
    gapLight: GapLightKind = if (deleteKey) GapLightKind.PULL else GapLightKind.PRESS,
    /** 单次长按，例如合并回车换行。onLongClick 仍用于连删等连续动作。 */
    onLongPressOnce: (() -> Unit)? = null,
) {
    // Gesture coroutines survive recomposition; route to the current editor/input callbacks.
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnRelease by rememberUpdatedState(keyReleaseOrShared(onRelease, onPress != null))
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val currentOnLongPressOnce by rememberUpdatedState(onLongPressOnce)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val currentOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val currentOnSwipeDown by rememberUpdatedState(onSwipeDown)
    val currentOnSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val startDeleteDrag by rememberUpdatedState(LocalDeleteDrag.current.takeIf { distanceDelete })
    // 按住连删记撤回：所有布局的删除键（含手写、符号、数字面板）都是这个键，一处接上就全有。
    val startDeleteHold by rememberUpdatedState(LocalDeleteHold.current.takeIf { deleteKey })
    val repeatIntervalMs by rememberUpdatedState(if (deleteKey) LocalKeyboardInputPreferences.current.deleteRepeatSpeed.intervalMs else 30L)
    // 删除键的清空、撤回按「清空滑动距离」，其他功能键照旧 80dp。
    val actionDistanceDp by rememberUpdatedState(if (deleteKey) LocalKeyboardInputPreferences.current.clearSwipeDistanceDp else 80f)
    val currentOnSwipeStateChange by rememberUpdatedState(onSwipeStateChange)
    val currentSwipeText by rememberUpdatedState(swipeText)
    val currentSwipeUpLabel by rememberUpdatedState(swipeUpLabel)
    val currentSwipeDownLabel by rememberUpdatedState(swipeDownLabel)
    // 删除键另有「删除键单独反向」，实际方向见 deleteSwipeReversed；其他键只跟「反转上下滑方向」。
    val swapVertical by rememberUpdatedState(followSymbolSwipeDirection &&
        !LocalKeyboardInputPreferences.current.let { if (deleteKey) it.deleteSwipeReversed else it.reverseSymbolSwipe })
    var keyDown by remember { mutableStateOf(false) }
    val isPressed = LocalKeyboardInputPreferences.current.keyHighlightEnabled && keyDown
    var flickPreview by remember { mutableStateOf<KeyFlickPreview?>(null) }
    var buttonBounds by remember { mutableStateOf(Rect(0f, 0f, 0f, 0f)) }
    val liveBounds = remember { LiveBounds() }
    val keyLabelFontFamily = AppFonts.keyLabelFontFamily
    val density = LocalDensity.current

    val frostedGlass = LocalKeyboardInputPreferences.current.frostedGlass
    val themeLook = currentThemeLook()
    val deleteColors = if (deleteKey) LocalDeleteKeyColors.current else null
    val effectiveBackground = deleteColors?.background ?: backgroundColor
    val effectiveIconColor = deleteColors?.foreground ?: iconColor
    val themedDeleteVector = if (deleteKey) ThemeIcons.backspace(themeLook?.iconStyle) else null
    val effectiveIcon = if (themedDeleteVector != null) androidx.compose.ui.graphics.vector.rememberVectorPainter(themedDeleteVector) else icon
    val isEnter = gapLight == GapLightKind.SWEEP
    val shiftTargets = if (isEnter) LocalShiftSlideTargets.current else null
    val ctrlEnterHovered = isEnter && shiftTargets?.ctrl == true &&
        shiftTargets.hovered?.key == ShiftSlideTargets.ENTER_KEY
    val enterStyle = if (isEnter) themeLook?.enterStyle else null
    val isCapsule = enterStyle == ThemeEnterStyle.CAPSULE
    val keyCornerRadius = LocalKeyCornerRadius.current
    val honeycombEdge = LocalHoneycombEdge.current
    val shadowModifier = if (honeycombEdge != null) Modifier else Modifier.themeKeyShadow(
        look = themeLook,
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        cornerRadius = keyCornerRadius,
        backgroundColor = effectiveBackground,
        frostedGlassEnabled = frostedGlass.enabled,
        capsule = isCapsule,
        crispColor = ::crispShadowColor,
    )
    val keyClipShape = remember(keyCornerRadius, honeycombEdge, isCapsule) {
        honeycombEdge?.let(::HalfHexagonShape) ?: if (isCapsule) CircleShape else RoundedCornerShape(keyCornerRadius)
    }
    
    fun darkenColor(color: Color, factor: Float = 0.15f): Color {
        return Color(
            red = (color.red * (1 - factor)).coerceIn(0f, 1f),
            green = (color.green * (1 - factor)).coerceIn(0f, 1f),
            blue = (color.blue * (1 - factor)).coerceIn(0f, 1f),
            alpha = color.alpha
        )
    }
    
    // 预览从原提示所在一侧移入（上方 = 原上滑动作），颜色按该动作取，与手指方向无关。
    val feedback = flickPreview?.let { if (it.fromTop) upFeedback else downFeedback }
        ?: KeyFlickFeedback.NORMAL
    val baseFill = frostedKeyColor(effectiveBackground, effectiveIconColor, frostedGlass,
        legacyStateColor = if (isPressed) darkenColor(effectiveBackground, .2f)
            else if (isHighlighted) effectiveBackground.copy(alpha = .8f) else effectiveBackground,
        pressed = isPressed, highlighted = isHighlighted,
        opacityScale = glassFunctionKeyScale(effectiveBackground),
        functionDepth = glassFunctionKeyDepth(effectiveBackground))
    val feedbackColors = keyFlickFeedbackColors(baseFill, effectiveIconColor,
        com.kingzcheung.xime.ui.theme.LocalKeyboardPalette.current?.accent ?: androidx.compose.material3.MaterialTheme.colorScheme.primary,
        feedback, flickPreview?.progress ?: 0f, frostedGlass.enabled)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth()
            .then(if (!LocalScreenReader.current) Modifier.semantics { onClick { currentOnClick(); true } }
                // 提示字（清空、0）不单独念；键名有的由调用方给，删除键都念「删除」。
                else Modifier.screenReaderKey(if (deleteKey || swipeText == "清空") "删除" else null) {
                    currentOnPress?.invoke(); currentOnClick(); currentOnRelease?.invoke()
                })
            .pointerInput(Unit) {
                detectRepeatingKeyGestures {
                    RepeatingKeyActions(
                        onTap = { currentOnClick() },
                        onPress = { keyDown = true; currentOnPress?.invoke() },
                        onRelease = { keyDown = false; currentOnRelease?.invoke() },
                        onRepeat = currentOnLongClick?.let { { currentOnLongClick?.invoke(); Unit } },
                        onLongPressOnce = currentOnLongPressOnce?.let { { currentOnLongPressOnce?.invoke(); Unit } },
                        onUp = (currentOnSwipeUp ?: currentOnSwipe)?.let {
                            { (currentOnSwipeUp ?: currentOnSwipe)?.invoke(); Unit }
                        },
                        onDown = currentOnSwipeDown?.let { { currentOnSwipeDown?.invoke(); Unit } },
                        onLeft = currentOnSwipeLeft?.let { { currentOnSwipeLeft?.invoke(); Unit } },
                        upLabel = currentSwipeUpLabel ?: currentSwipeText,
                        downLabel = currentSwipeDownLabel,
                        startDeleteDrag = startDeleteDrag,
                        startDeleteHold = startDeleteHold,
                        repeatIntervalMs = repeatIntervalMs,
                        actionDistanceDp = actionDistanceDp,
                        onPreview = { state ->
                            flickPreview = state.keyFlick
                            currentOnSwipeStateChange?.invoke(state, liveBounds.current(buttonBounds, "function key"))
                        },
                    ).let { if (swapVertical) it.withSymbolSwipeDirection(reverse = false) else it }
                }
            }
            .onGloballyPositioned { coordinates ->
                buttonBounds = coordinates.boundsInRoot()
                liveBounds.coordinates = coordinates
            }
            .padding(visualPadding ?: scaledKeyVisualPadding())
            .then(if (honeycombEdge != null) Modifier.honeycombCap() else Modifier)
            .keyGlow(Modifier.then(if (honeycombEdge != null) Modifier else shadowModifier)
            .clip(keyClipShape)
            .background(feedbackColors.background)
            .keyHeldHighlight(ctrlEnterHovered || (isPressed && feedback == KeyFlickFeedback.NORMAL)), materialLevel = com.kingzcheung.xime.ui.theme.MaterialLevel.RAISED,
                glowVisibility = if (feedback == KeyFlickFeedback.NORMAL) 1f else 1f - (flickPreview?.progress ?: 0f),
                gapLight = gapLight,
                gapLightHoldMillis = if (onLongClick != null || onLongPressOnce != null) androidx.compose.ui.platform.LocalViewConfiguration.current.longPressTimeoutMillis else null,
                capsule = isCapsule)
            .then(if (honeycombEdge != null) Modifier.honeycombLabelArea(half = true) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        val contentScale = keyContentScale(maxWidth.value, maxHeight.value)
        val hintSize = 10f * adaptiveHintScale(contentScale)
        val renderedIconSize = keyIconSizeDp(maxWidth.value, maxHeight.value, iconSize.value).dp
        val hintOffset = KeyboardKeyMetrics.hintOffsetDp(maxHeight.value, hintSize, density.fontScale, contentScale).dp
        val hintFits = KeyboardKeyMetrics.hintClearsIcon(hintOffset.value, hintSize, density.fontScale, renderedIconSize.value)
        val keyBoxWidth = maxWidth
        val keyBoxHeight = maxHeight
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = 1f - (flickPreview?.progress ?: 0f)
        }, contentAlignment = Alignment.Center) {
        if (enterStyle == ThemeEnterStyle.SOFT_COMPOUND && !frostedGlass.enabled && keyBoxWidth >= 44.dp && keyBoxHeight >= 30.dp) {
            val innerTint = lerp(
                effectiveBackground,
                effectiveIconColor,
                if (effectiveBackground.luminance() > 0.5f) 0.068f else 0.14f,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 5.dp, vertical = 4.5.dp)
                    .clip(CircleShape)
                    .background(innerTint),
            )
        }
        Icon(
            painter = effectiveIcon,
            contentDescription = null,
            tint = feedbackColors.foreground,
            modifier = Modifier.size(renderedIconSize)
        )
        
        // Like a character key's corner hint: the hint itself becomes the moving label.
        // A half-hexagon edge key has no corner left for it, and a short key has no room above
        // the icon; the swipe still works.
        // 「功能键不显示提示字」只藏这行字，滑动和滑动时的预览照旧（GitHub #60）。
        if (!swipeText.isNullOrEmpty() && flickPreview?.text != swipeText && honeycombEdge == null && hintFits &&
            !LocalKeyboardInputPreferences.current.hideFunctionKeyHints) {
            Text(
                text = punctuationKeyLabel(swipeText),
                color = keyHintColor(effectiveIconColor, frostedGlass, themeLook?.cornerHintAlpha ?: 0.5f, LocalKeyboardInputPreferences.current.cornerHintOpacity),
                fontSize = hintSize.sp,
                lineHeight = (hintSize * 1.2f).sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.offset(y = -hintOffset)
                    .keyFace(LocalKeyboardInputPreferences.current.blindTyping && swipeText.singleOrNull()?.isDigit() == true),
                fontFamily = keyLabelFontFamily
            )
        }
        }
        flickPreview?.let {
            val labelSize = keyLabelSizeSp(it.text, KeyboardKeyMetrics.LabelSize.value,
                maxWidth.value, maxHeight.value, density.fontScale)
            KeyFlickLabel(it, feedbackColors.foreground, maxWidth.value, maxHeight.value, hintSize, labelSize)
        }
    }
}
