package com.kingzcheung.xime.ui.keyboard

import android.graphics.Rect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.service.HardwareCursorAnchor
import com.kingzcheung.xime.ui.theme.CyMotion
import com.kingzcheung.xime.ui.theme.cySwapFadeIn
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The full-screen host has no input handler: only this capsule enters the IME touchable region. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HardwareKeyboardToolbar(
    onShowKeyboard: () -> Unit,
    onEmoji: () -> Unit,
    onClipboard: () -> Unit,
    onSwitchLanguage: () -> Unit,
    backgroundColor: Color,
    contentColor: Color,
    onBoundsChanged: (Rect?) -> Unit,
    position: HardwareToolbarPosition,
    onPositionChange: (HardwareToolbarPosition) -> Unit,
    cursorAnchor: HardwareCursorAnchor? = null,
    editorBounds: HardwareCursorAnchor? = null,
    avoidEditor: Boolean = true,
    dockAtEdge: Boolean = true,
    languageActions: KeyboardInputActions = KeyboardInputActions(),
    surface: (@Composable () -> Modifier)? = null,
    bottomDocked: Boolean = false,
    bottomCandidateContent: (@Composable () -> Unit)? = null,
    showCandidatesWhenFloating: Boolean = false,
    candidatesPending: Boolean = false,
    /** 候选是正在打的字（不是上屏后的联想）：这时表情、剪贴板、语音收进「更多」，位置让给候选。 */
    composing: Boolean = false,
    /** 候选换了（又打了字）就收起「更多」，回到候选。 */
    candidatesRevision: Long = 0L,
    languageLabel: String = "中",
    frostedGlass: com.kingzcheung.xime.settings.FrostedGlassConfig = com.kingzcheung.xime.settings.FrostedGlassConfig(),
    selectedTextColor: Color = contentColor,
    accentColor: Color = contentColor,
    onVoice: (() -> Unit)? = null,
    voiceActive: Boolean = false,
    /** 浮窗上的「手写」：打开屏幕上的手写板（能切公式）。null 时不放这个按钮。 */
    onHandwriting: (() -> Unit)? = null,
    /** 「物理键盘 › 工具栏按钮」里关掉的按钮不放。 */
    showEmoji: Boolean = true,
    showClipboard: Boolean = true,
    /** Windows 同款中英文标点切换按钮（°，/ .,）；null 时隐藏。 */
    onTogglePunctuation: (() -> Unit)? = null,
    fullWidthPunctuation: Boolean = true,
    punctuationEnabled: Boolean = true,
    /** Windows 同款设置齿轮按钮；null 时隐藏。 */
    onOpenSettings: (() -> Unit)? = null,
    /** 用户自定义的快捷符号列表，点按直接上屏。 */
    customSymbols: List<String> = emptyList(),
    /** 收起态仍保留显示自定义快捷符号。 */
    symbolsInCollapsed: Boolean = false,
    onCommitSymbol: ((String) -> Unit)? = null,
    /** Windows 同款胶囊展开/收起状态；[onToggleExpanded] 非空时启用 `⋯ / ‹` 紧凑收起与展开。 */
    toolbarExpanded: Boolean = false,
    onToggleExpanded: (() -> Unit)? = null,
    /** Bottom-docked style: Samsung-like edge-to-edge strip instead of the floating long bar. */
    samsungBottomBar: Boolean = false,
    onHideKeyboard: (() -> Unit)? = null,
    /** 词库加载等状态提示：显示在候选区位置，加载完成后传 null。 */
    statusText: String? = null,
    /** 实体键盘 Caps Lock 状态：开启时在语言键角上显示 ⇪。 */
    capsLock: Boolean = false,
    /** 「锁定浮窗位置」：不能拖动，按钮照常能点。 */
    positionLocked: Boolean = false,
    /** 贴底时的拼音：画在候选左边，不再浮在浮条上方挡住 App 的输入框（见 HardwareBarSteady.kt）。空串不画。 */
    preeditText: String = "",
    /** 浮条或候选卡挡住了正在打的字：两者一起变淡。 */
    overlapFaded: Boolean = false,
    /** 报告浮条自己是否挡住了正在打的字。 */
    onCoversTyping: (Boolean) -> Unit = {},
    /** 贴底候选条是否展开为多行候选网格（解决窄屏长整句占满单行后看不全其余候选）。 */
    candidatesExpanded: Boolean = false,
    bottomExpandedCandidateContent: (@Composable (headerLeading: (@Composable () -> Unit)?, keyboardAction: @Composable () -> Unit) -> Unit)? = null,
) {
    val themeKey = com.kingzcheung.xime.ui.theme.LocalKeyboardPalette.current?.key ?: backgroundColor
    val shadowRadius = with(LocalDensity.current) { 1.dp.toPx() }
    val textSurface = remember(frostedGlass, backgroundColor, themeKey, shadowRadius, contentColor, selectedTextColor, accentColor) {
        if (frostedGlass.enabled) resolveFrostedTextSurface(backgroundColor, contentColor, selectedTextColor, accentColor, frostedGlass, themeKey, shadowRadius) else null
    }
    val protectedContentColor = textSurface?.text ?: contentColor
    val currentBoundsCallback by rememberUpdatedState(onBoundsChanged)
    val currentPositionCallback by rememberUpdatedState(onPositionChange)
    val currentPosition by rememberUpdatedState(position)
    val currentCoversTyping by rememberUpdatedState(onCoversTyping)
    DisposableEffect(Unit) { onDispose { currentBoundsCallback(null); currentCoversTyping(false) } }
    // 打字中（含停手后 [HARDWARE_TOOLS_RETURN_MS] 内）：右侧按钮收成细边，条子宽度、位置都不变（用户 11-20）。
    var typingHold by remember { mutableStateOf(false) }
    LaunchedEffect(composing) {
        if (composing) typingHold = true
        else { kotlinx.coroutines.delay(HARDWARE_TOOLS_RETURN_MS); typingHold = false }
    }
    val typing = composing || typingHold
    var preeditHold by remember { mutableStateOf(false) }
    LaunchedEffect(preeditText.isNotEmpty()) {
        if (preeditText.isNotEmpty()) preeditHold = true
        else { kotlinx.coroutines.delay(HARDWARE_TOOLS_RETURN_MS); preeditHold = false }
    }
    // 点细边把按钮放出来，再打一个字又收起。
    var toolsPeek by remember { mutableStateOf(false) }
    LaunchedEffect(candidatesRevision, typing) { if (!typing || composing) toolsPeek = false }

    var hostScreenOrigin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { hostScreenOrigin = it.positionOnScreen() },
        contentAlignment = AbsoluteAlignment.TopLeft) {
        val viewportHeight = maxHeight
        val density = LocalDensity.current
        val usableWidth = if (maxWidth >= 104.dp) maxWidth - 16.dp else maxWidth
        val usableHeight = if (maxHeight >= 104.dp) maxHeight - 16.dp else maxHeight
        // 工具按钮就是屏幕工具栏那张按钮表里的几个（名字、图标、顺序见 HardwareToolbarButtons.kt）
        val toolButtons = hardwareToolbarButtons(mapOf(
            HardwareToolbarButton.EMOJI to onEmoji.takeIf { showEmoji },
            HardwareToolbarButton.CLIPBOARD to onClipboard.takeIf { showClipboard },
            HardwareToolbarButton.VOICE to onVoice,
            HardwareToolbarButton.HANDWRITING to onHandwriting,
            HardwareToolbarButton.SETTINGS to onOpenSettings,
        ))
        val expandableActionCount = toolButtons.size + if (onTogglePunctuation != null) 1 else 0
        val collapsibleEnabled = onToggleExpanded != null
        val hasExpandableItems = expandableActionCount > 0 || (customSymbols.isNotEmpty() && !symbolsInCollapsed)
        val hasToggle = collapsibleEnabled && hasExpandableItems
        val effectiveExpanded = if (collapsibleEnabled) (toolbarExpanded || !hasExpandableItems) else true

        val vertical = hardwareToolbarIsVertical(maxWidth.value, maxHeight.value, position, dockAtEdge)
        val essentialStacked = !vertical && usableWidth < 96.dp
        val hasHandle = usableWidth >= 88.dp && !essentialStacked
        val padding = if (hasHandle || usableWidth >= 104.dp) HARDWARE_CAPSULE_PADDING_DP.dp else 0.dp
        val capsuleButtonSize = minOf(HARDWARE_CAPSULE_BUTTON_DP.dp, usableWidth).coerceAtLeast(0.dp)
        val naturalCapsuleDp = hardwareToolbarCapsuleLengthDp(
            expanded = effectiveExpanded,
            expandableActionCount = expandableActionCount,
            customSymbols = customSymbols,
            symbolsInCollapsed = symbolsInCollapsed,
            hasToggle = hasToggle,
            hasHandle = hasHandle,
            vertical = vertical,
        ).dp
        val capsuleHorizontalWidth = when {
            essentialStacked -> capsuleButtonSize
            usableWidth < 112.dp -> minOf(capsuleButtonSize * 2 + padding * 2, usableWidth)
            statusText != null -> minOf(maxOf(naturalCapsuleDp, 240.dp), usableWidth)
            else -> minOf(naturalCapsuleDp, usableWidth)
        }
        val capsuleVerticalHeight = minOf(naturalCapsuleDp, usableHeight).coerceAtLeast(HARDWARE_CAPSULE_THICKNESS_DP.dp)

        val hasCandidates = bottomCandidateContent != null
        val samsung = samsungBottomBar && bottomDocked
        var reservedCandidateSpace by remember { mutableStateOf(false) }
        val floatingCandidateSpace = showCandidatesWhenFloating &&
            (hasCandidates || (candidatesPending && reservedCandidateSpace))
        // 对齐 Windows InputToolbar：贴底空闲时自动收起为紧凑短胶囊，开始打字或出现候选/状态时再展开为候选长条（三星通栏除外）。
        val bottomStripActive = samsung || typing || hasCandidates || statusText != null ||
            (candidatesPending && reservedCandidateSpace) || candidatesExpanded
        val showCandidateStrip = hardwareToolbarCanShowCandidates(maxWidth.value, maxHeight.value, position, dockAtEdge) &&
            ((bottomDocked && bottomStripActive) || floatingCandidateSpace)
        SideEffect { reservedCandidateSpace = showCandidateStrip }

        val showCandidateContent = (bottomDocked && bottomStripActive) || showCandidatesWhenFloating
        val candidateRowHeight = hardwareCandidateRowHeight()
        val collapseTools = showCandidateStrip && typing && !toolsPeek
        val compactStrip = showCandidateStrip &&
            (typing || hardwareCandidateStripIsCompact(minOf(720.dp, usableWidth).value))
        var moreExpanded by remember { mutableStateOf(false) }
        LaunchedEffect(compactStrip, hasCandidates, candidatesRevision, collapseTools) {
            if (!compactStrip || hasCandidates || collapseTools) moreExpanded = false
        }
        val showPreeditHeader = bottomDocked && showCandidateStrip && statusText == null &&
            (preeditText.isNotEmpty() || (preeditHold && typing))
        val preeditHeaderHeight = 24.dp
        val showExpandedGrid = bottomDocked && showCandidateStrip && candidatesExpanded && bottomExpandedCandidateContent != null
        val capsuleThickness = HARDWARE_CAPSULE_THICKNESS_DP.dp
        val targetWidth = when {
            samsung -> maxWidth
            showCandidateStrip -> minOf(720.dp, usableWidth)
            vertical -> capsuleThickness
            else -> capsuleHorizontalWidth
        }
        val toolbarWidth by animateDpAsState(targetWidth, tween(220), label = "hardware-dock-width")
        val stripExpectedHeight = candidateRowHeight + padding * 2 + if (showPreeditHeader) preeditHeaderHeight else 0.dp
        val expectedHeight = when {
            vertical -> capsuleVerticalHeight
            essentialStacked -> capsuleButtonSize * 2 + padding * 2
            showCandidateStrip -> stripExpectedHeight
            statusText != null -> maxOf(capsuleThickness, candidateRowHeight + padding * 2)
            else -> capsuleThickness
        }
        var measuredSize by remember(maxWidth, maxHeight, density) {
            mutableStateOf(with(density) { IntSize(toolbarWidth.roundToPx(), minOf(expectedHeight, maxHeight).roundToPx()) })
        }
        val renderedWidthPx = with(density) { toolbarWidth.roundToPx() }
        val geometry = with(density) {
            val reservedHeight = maxOf(measuredSize.height, expectedHeight.roundToPx()).coerceAtMost(maxHeight.roundToPx())
            hardwareToolbarGeometry(maxWidth.roundToPx(), maxHeight.roundToPx(), renderedWidthPx, reservedHeight, 8.dp.roundToPx())
        }
        val currentGeometry by rememberUpdatedState(geometry)
        var dragging by remember { mutableStateOf<HardwareToolbarOffset?>(null) }
        val shape = if (samsung) androidx.compose.ui.graphics.RectangleShape
            else RoundedCornerShape(HardwareCandidateCornerRadius)
        val languageMenuActive = LocalSuppressCursorMove.current
        val touchSlop = LocalViewConfiguration.current.touchSlop
        val gap = with(density) { 12.dp.roundToPx() }
        val editor = hardwareToolbarAvoidArea(editorBounds, cursorAnchor,
            constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), gap * 3f)
        val exclusion = editor?.let { HardwareCandidateExclusion(
            (it.left - hostScreenOrigin.x).roundToInt(), (it.top - hostScreenOrigin.y).roundToInt(),
            (it.right - hostScreenOrigin.x).roundToInt(), (it.bottom - hostScreenOrigin.y).roundToInt()) }
        val resting = if (samsung) HardwareToolbarOffset(0f, (constraints.maxHeight - measuredSize.height).toFloat().coerceAtLeast(0f))
            else if (avoidEditor && !bottomDocked) avoidHardwareEditor(geometry, geometry.offset(position),
            renderedWidthPx, measuredSize.height, exclusion, gap) else geometry.offset(position)
        val animatedOffset by animateOffsetAsState(
            targetValue = (dragging ?: resting).let { Offset(it.x, it.y) },
            animationSpec = if (dragging != null) snap() else tween(220), label = "hardware-dock-position")
        val displayedOffset = dragging?.let { geometry.constrain(it.x, it.y) }
            ?: if (samsung) HardwareToolbarOffset(animatedOffset.x, minOf(animatedOffset.y, resting.y))
            else geometry.constrain(animatedOffset.x, animatedOffset.y)
        val currentResting by rememberUpdatedState(displayedOffset)
        HighRefreshWhile(dragging != null)
        val typingLine = hardwareTypingLine(cursorAnchor?.inHost(hostScreenOrigin.x, hostScreenOrigin.y),
            editorBounds?.inHost(hostScreenOrigin.x, hostScreenOrigin.y), gap * 3)
        val coversTyping = dragging == null && HardwareCandidateExclusion(displayedOffset.x.roundToInt(), displayedOffset.y.roundToInt(),
            displayedOffset.x.roundToInt() + renderedWidthPx, displayedOffset.y.roundToInt() + measuredSize.height).overlaps(typingLine)
        LaunchedEffect(coversTyping) { currentCoversTyping(coversTyping) }
        val overlapAlpha by animateFloatAsState(if ((overlapFaded || coversTyping) && dragging == null) HARDWARE_OVERLAP_ALPHA else 1f,
            tween(HARDWARE_OVERLAP_FADE_MS), label = "hardware-toolbar-overlap")
        val currentDock by rememberUpdatedState(dockAtEdge)
        val currentLocked by rememberUpdatedState(positionLocked)
        val currentShowCandidateStrip by rememberUpdatedState(showCandidateStrip)
        val currentHasCandidates by rememberUpdatedState(hasCandidates)
        val currentExpandedGrid by rememberUpdatedState(showExpandedGrid)
        var dragBoxInWindow by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
        var candidateBoxInWindow by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }

        val dockPreview = dragging?.takeIf { dockAtEdge }?.let { drag ->
            val target = geometry.positionAt(drag.x, drag.y, position, snapX = true)
            with(density) {
                val margin = 8.dp.roundToPx()
                when {
                    target.isBottomDocked(true) && maxWidth >= 336.dp -> {
                        val w = if (samsungBottomBar) constraints.maxWidth else capsuleHorizontalWidth.roundToPx()
                        val h = (if (samsungBottomBar) candidateRowHeight + padding * 2 else capsuleThickness).roundToPx()
                        val x = if (samsungBottomBar) 0 else (constraints.maxWidth - w) / 2
                        val y = constraints.maxHeight - h - if (samsungBottomBar) 0 else margin
                        IntOffset(x, y) to IntSize(w, h)
                    }
                    hardwareToolbarIsVertical(maxWidth.value, maxHeight.value, target, true) -> {
                        val w = capsuleThickness.roundToPx()
                        val h = capsuleVerticalHeight.roundToPx().coerceAtMost(constraints.maxHeight)
                        val x = if (target.xFraction == 0f) margin else constraints.maxWidth - w - margin
                        val travel = (constraints.maxHeight - h).coerceAtLeast(0)
                        val m = margin.coerceAtMost(travel / 2)
                        IntOffset(x, (m + (travel - 2 * m) * target.yFraction).roundToInt()) to IntSize(w, h)
                    }
                    else -> null
                }
            }
        }
        dockPreview?.let { (at, size) ->
            Box(Modifier.absoluteOffset { at }
                .size(with(density) { size.width.toDp() }, with(density) { size.height.toDp() })
                .clip(shape).background(accentColor.copy(alpha = 0.12f))
                .border(2.dp, accentColor.copy(alpha = 0.8f), shape)
                .testTag("hardware-toolbar-dock-preview"))
        }

        var gestureOrigin by remember { mutableStateOf<HardwareToolbarOffset?>(null) }
        Box(Modifier.absoluteOffset {
            val origin = gestureOrigin ?: displayedOffset
            IntOffset(origin.x.roundToInt(), origin.y.roundToInt())
        }.width(toolbarWidth).heightIn(min = expectedHeight.coerceAtMost(viewportHeight), max = viewportHeight)
            .onGloballyPositioned { dragBoxInWindow = it.boundsInWindow() }
            .testTag("hardware-toolbar-drag")
            .semantics {
                contentDescription = "移动输入工具栏"
                if (!positionLocked) customActions = listOf(
                    CustomAccessibilityAction("靠左") { currentPositionCallback(currentPosition.copy(xFraction = 0f, yFraction = 0.5f)); true },
                    CustomAccessibilityAction("居中") { currentPositionCallback(currentPosition.copy(xFraction = 0.5f)); true },
                    CustomAccessibilityAction("靠右") { currentPositionCallback(currentPosition.copy(xFraction = 1f, yFraction = 0.5f)); true },
                    CustomAccessibilityAction("停靠底部") { currentPositionCallback(HardwareToolbarPosition()); true },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (currentLocked || currentExpandedGrid) return@awaitEachGesture
                    val downInWindow = down.position + dragBoxInWindow.topLeft
                    val inCandidateStrip = currentShowCandidateStrip && currentHasCandidates &&
                        candidateBoxInWindow?.contains(downInWindow) == true
                    val origin = currentResting
                    gestureOrigin = origin
                    var moved = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            val distance = change.position - down.position
                            if (!languageMenuActive.value && !change.isConsumed && (moved || distance.getDistance() > touchSlop)) {
                                if (!moved && inCandidateStrip && kotlin.math.abs(distance.x) > kotlin.math.abs(distance.y)) {
                                    return@awaitEachGesture
                                }
                                moved = true
                                dragging = currentGeometry.constrain(origin.x + distance.x, origin.y + distance.y)
                                change.consume()
                            }
                            if (!change.pressed) {
                                if (moved) currentPositionCallback(currentGeometry.positionAt(
                                    origin.x + distance.x, origin.y + distance.y, currentPosition, snapX = currentDock))
                                break
                            }
                        }
                    } finally { dragging = null; gestureOrigin = null }
                }
            }) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, LocalFrostedTextSurface provides textSurface) {
        Column(
            Modifier.absoluteOffset {
                val origin = gestureOrigin ?: displayedOffset
                val offset = displayedOffset
                IntOffset((offset.x - origin.x).roundToInt(), (offset.y - origin.y).roundToInt())
            }
                .width(toolbarWidth).heightIn(max = viewportHeight)
                .animateContentSize(tween(220))
                .onSizeChanged { measuredSize = it }
                .onGloballyPositioned { coordinates ->
                    val bounds = coordinates.boundsInWindow()
                    currentBoundsCallback(Rect(floor(bounds.left).toInt(), floor(bounds.top).toInt(), ceil(bounds.right).toInt(), ceil(bounds.bottom).toInt()))
                }
                .graphicsLayer { alpha = overlapAlpha }
                .clip(shape).then(surface?.invoke() ?: Modifier.background(backgroundColor))
                .testTag("hardware-keyboard-toolbar").padding(padding)
                .glassTextHalo(textSurface?.halo),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val symbolButtons: @Composable (Boolean) -> Unit = { isVertical ->
                customSymbols.forEach { sym ->
                    HardwareToolbarSymbolAction(
                        symbol = sym,
                        contentColor = protectedContentColor,
                        vertical = isVertical,
                        onClick = {
                            moreExpanded = false
                            onCommitSymbol?.invoke(sym)
                        },
                    )
                }
            }
            val expandableActions: @Composable (Dp, Boolean) -> Unit = { itemSize, isVertical ->
                onTogglePunctuation?.let { togglePunct ->
                    HardwareToolbarPunctuationAction(
                        fullWidth = fullWidthPunctuation,
                        enabled = punctuationEnabled,
                        contentColor = protectedContentColor,
                        size = itemSize,
                        onClick = {
                            moreExpanded = false
                            togglePunct()
                        },
                    )
                }
                symbolButtons(isVertical)
                // 表情、剪贴板、语音、手写、设置：屏幕键盘工具栏同一张按钮表，名字、图标一样（12-14 查重复实现）
                toolButtons.forEach { (item, action) ->
                    val voice = item == HardwareToolbarButton.VOICE
                    val voiceReady = voice && !voiceActive && voiceModelReady()
                    val icon = if (voice) voiceMicIcon(voiceActive || voiceReady) else item.button.icon
                    HardwareToolbarAction(icon, item.button.label, item.tag, protectedContentColor, itemSize,
                        active = voice && voiceActive, voiceReady = voiceReady, onClick = { moreExpanded = false; action() })
                }
            }
            val handleView: @Composable () -> Unit = {
                if (hasHandle) Box(
                    Modifier.width(if (vertical) capsuleButtonSize else HARDWARE_CAPSULE_HANDLE_DP.dp)
                        .height(if (vertical) HARDWARE_CAPSULE_HANDLE_DP.dp else capsuleButtonSize),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (positionLocked) Icons.Default.Lock else Icons.Default.DragIndicator,
                        null,
                        tint = protectedContentColor.copy(alpha = 0.78f),
                        modifier = Modifier.size(if (positionLocked) 15.dp else 18.dp),
                    )
                }
            }
            val expandCollapseButton: @Composable () -> Unit = {
                val toggle = onToggleExpanded
                if (hasToggle && toggle != null) {
                    val icon = when {
                        !effectiveExpanded -> Icons.Default.MoreHoriz
                        vertical -> Icons.Default.ExpandLess
                        else -> Icons.Default.ChevronLeft
                    }
                    val desc = if (effectiveExpanded) "收起工具栏" else "展开工具栏"
                    val tag = if (effectiveExpanded) "hardware-toolbar-collapse" else "hardware-toolbar-expand"
                    Box(
                        Modifier
                            .width(if (vertical) capsuleButtonSize else HARDWARE_CAPSULE_TOGGLE_DP.dp)
                            .height(if (vertical) HARDWARE_CAPSULE_TOGGLE_DP.dp else capsuleButtonSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        HardwareToolbarAction(
                            icon = icon,
                            description = desc,
                            tag = tag,
                            contentColor = protectedContentColor,
                            size = HARDWARE_CAPSULE_TOGGLE_DP.dp,
                            onClick = toggle,
                        )
                    }
                }
            }

            val stripWidth = (toolbarWidth - padding * 2).coerceAtLeast(0.dp)
            val preeditVisuals = CandidateBarVisuals(backgroundColor, contentColor, Color.Transparent, accentColor,
                selectedTextColor, preeditBackgroundColor = Color.Transparent).withTextSurface(textSurface)
            if (showPreeditHeader && !showExpandedGrid) {
                Row(
                    Modifier.width(stripWidth).height(preeditHeaderHeight).padding(horizontal = 6.dp)
                        .testTag("hardware-docked-preedit"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (preeditText.isNotEmpty()) {
                            PreeditLabel(preeditText, preeditVisuals, followTextTail = true)
                        }
                    }
                }
            }
            val candidateArea: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                if (!bottomDocked && statusText == null && preeditText.isNotEmpty()) {
                    HardwareStripPreedit(stripWidth * HARDWARE_PREEDIT_SLOT_FRACTION) {
                        PreeditLabel(preeditText, preeditVisuals, followTextTail = true)
                    }
                }
                DisposableEffect(Unit) { onDispose { candidateBoxInWindow = null } }
                // 每打一个字候选换一批都会从下方滑上来，看着在抖（#1057）：跟「候选出现动效」走，默认关。
                val candidateMotion = rememberKeyboardInputPreferences().candidateMotionEnabled
                Box(Modifier.weight(1f)
                    .onGloballyPositioned { candidateBoxInWindow = it.boundsInWindow() }
                    .testTag("hardware-docked-candidates")
                    .then(if (candidateMotion) Modifier.cySwapFadeIn(candidatesRevision, slideDp = 8.dp) else Modifier)) {
                    if (statusText != null) HardwareToolbarStatus(statusText, protectedContentColor)
                    else if (showCandidateContent) bottomCandidateContent?.invoke()
                }
            }
            val keyboardButtonSize = if (collapseTools) 36.dp else 44.dp
            if (showExpandedGrid) {
                Box(Modifier.width(stripWidth)) {
                    val leading: (@Composable () -> Unit)? = if (preeditText.isNotEmpty()) {
                        {
                            Box(Modifier.testTag("hardware-docked-preedit"), contentAlignment = Alignment.CenterStart) {
                                PreeditLabel(preeditText, preeditVisuals, followTextTail = true)
                            }
                        }
                    } else null
                    bottomExpandedCandidateContent.invoke(leading) {
                        HardwareToolbarAction(Icons.Default.Keyboard, "展开屏幕键盘", "hardware-toolbar-keyboard",
                            protectedContentColor, size = 36.dp, onClick = onShowKeyboard)
                    }
                }
            } else if (samsung) {
                Row(Modifier.width(stripWidth).height(candidateRowHeight)
                    .testTag("hardware-samsung-bar"), verticalAlignment = Alignment.CenterVertically) {
                    onHideKeyboard?.let { hide ->
                        HardwareToolbarAction(Icons.Default.KeyboardArrowDown, "收起", "hardware-toolbar-hide",
                            protectedContentColor, onClick = hide)
                    }
                    candidateArea()
                    HardwareToolbarAction(Icons.Default.Keyboard, "展开屏幕键盘", "hardware-toolbar-keyboard",
                        protectedContentColor, size = keyboardButtonSize, onClick = onShowKeyboard)
                    HardwareStripTools(collapseTools, protectedContentColor, onPeek = { toolsPeek = true }) {
                        HardwareToolbarLanguageKey(protectedContentColor, languageActions, languageLabel, onSwitchLanguage,
                            size = 44.dp, capsLock = capsLock, capsColor = accentColor)
                    }
                }
            } else if (showCandidateStrip) {
                Row(Modifier.width(stripWidth).height(candidateRowHeight),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (compactStrip && moreExpanded) Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()).testTag("hardware-toolbar-more-actions"),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        expandableActions(40.dp, false)
                    } else candidateArea()
                    HardwareToolbarAction(Icons.Default.Keyboard, "展开屏幕键盘", "hardware-toolbar-keyboard",
                        protectedContentColor, size = keyboardButtonSize, onClick = onShowKeyboard)
                    HardwareStripTools(collapseTools, protectedContentColor, onPeek = { toolsPeek = true }) {
                        if (compactStrip) HardwareToolbarAction(Icons.Default.MoreHoriz, if (moreExpanded) "收起更多" else "更多",
                            "hardware-toolbar-more", protectedContentColor, size = 40.dp, active = moreExpanded,
                            onClick = { moreExpanded = !moreExpanded })
                        else Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            expandableActions(40.dp, false)
                        }
                        HardwareToolbarLanguageKey(protectedContentColor, languageActions, languageLabel, onSwitchLanguage,
                            size = 44.dp, capsLock = capsLock, capsColor = accentColor)
                    }
                }
            } else if (essentialStacked) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HardwareToolbarAction(Icons.Default.Keyboard, "展开屏幕键盘", "hardware-toolbar-keyboard",
                        protectedContentColor, capsuleButtonSize, onClick = onShowKeyboard)
                    HardwareToolbarLanguageKey(protectedContentColor, languageActions, languageLabel, onSwitchLanguage,
                        capsuleButtonSize, capsLock, accentColor)
                }
            } else if (vertical) {
                val verticalInnerHeight = (capsuleVerticalHeight - padding * 2).coerceAtLeast(0.dp)
                Column(
                    Modifier.height(verticalInnerHeight),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        Modifier.weight(1f, fill = false),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        handleView()
                        HardwareToolbarAction(Icons.Default.Keyboard, "展开屏幕键盘", "hardware-toolbar-keyboard",
                            protectedContentColor, capsuleButtonSize, onClick = onShowKeyboard)
                        if (!effectiveExpanded && symbolsInCollapsed && customSymbols.isNotEmpty()) {
                            Column(
                                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                symbolButtons(true)
                            }
                        }
                        AnimatedVisibility(
                            visible = effectiveExpanded && (expandableActionCount > 0 || customSymbols.isNotEmpty()),
                            enter = fadeIn(CyMotion.enter()) + expandVertically(CyMotion.enter()),
                            exit = fadeOut(CyMotion.exit(CyMotion.EXIT_FAST)) + shrinkVertically(CyMotion.exit(CyMotion.EXIT_FAST)),
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Column(
                                Modifier.verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                expandableActions(capsuleButtonSize, true)
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        HardwareToolbarLanguageKey(protectedContentColor, languageActions, languageLabel, onSwitchLanguage,
                            capsuleButtonSize, capsLock, accentColor)
                        expandCollapseButton()
                    }
                }
            } else {
                Row(
                    Modifier.width(stripWidth),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f, fill = false),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        handleView()
                        HardwareToolbarAction(Icons.Default.Keyboard, "展开屏幕键盘", "hardware-toolbar-keyboard",
                            protectedContentColor, capsuleButtonSize, onClick = onShowKeyboard)
                        if (statusText != null) {
                            Box(Modifier.weight(1f)) { HardwareToolbarStatus(statusText, protectedContentColor) }
                        } else {
                            if (!effectiveExpanded && symbolsInCollapsed && customSymbols.isNotEmpty()) {
                                Row(
                                    Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    symbolButtons(false)
                                }
                            }
                            AnimatedVisibility(
                                visible = effectiveExpanded && (expandableActionCount > 0 || customSymbols.isNotEmpty()),
                                enter = fadeIn(CyMotion.enter()) + expandHorizontally(CyMotion.enter()),
                                exit = fadeOut(CyMotion.exit(CyMotion.EXIT_FAST)) + shrinkHorizontally(CyMotion.exit(CyMotion.EXIT_FAST)),
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    expandableActions(capsuleButtonSize, false)
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        HardwareToolbarLanguageKey(protectedContentColor, languageActions, languageLabel, onSwitchLanguage,
                            capsuleButtonSize, capsLock, accentColor)
                        expandCollapseButton()
                    }
                }
            }
        }
        }
        }
    }
}

/**
 * 候选长条右侧的按钮。打字时收成一条细边（宽度让给候选，条子总宽不变），点细边放出来；
 * 收起、放出只在条子里面横向展开、淡入淡出。
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.HardwareStripTools(
    collapsed: Boolean, color: Color, onPeek: () -> Unit, content: @Composable () -> Unit,
) {
    AnimatedVisibility(collapsed, enter = fadeIn(CyMotion.enter()) + expandHorizontally(CyMotion.enter()),
        exit = fadeOut(CyMotion.exit(CyMotion.EXIT_FAST)) + shrinkHorizontally(CyMotion.exit(CyMotion.EXIT_FAST))) {
        Box(Modifier.width(16.dp).height(40.dp).clickable(role = Role.Button, onClick = onPeek)
            .semantics { contentDescription = "显示工具按钮" }.testTag("hardware-toolbar-tools-edge"),
            contentAlignment = Alignment.Center) {
            Box(Modifier.width(3.dp).height(20.dp).clip(CircleShape).background(color.copy(alpha = .35f)))
        }
    }
    AnimatedVisibility(!collapsed, enter = fadeIn(CyMotion.enter()) + expandHorizontally(CyMotion.enter(), expandFrom = Alignment.Start),
        exit = fadeOut(CyMotion.exit(CyMotion.EXIT_FAST)) + shrinkHorizontally(CyMotion.exit(CyMotion.EXIT_FAST), shrinkTowards = Alignment.End)) {
        Row(verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

@Composable
private fun HardwareStripPreedit(maxWidth: Dp, content: @Composable () -> Unit) {
    val slot = remember { IntArray(1) }
    Box(Modifier.layout { measurable, constraints ->
        val maxPx = minOf(constraints.maxWidth, maxWidth.roundToPx())
        val placeable = measurable.measure(Constraints(0, maxPx.coerceAtLeast(0), 0, constraints.maxHeight))
        slot[0] = hardwareGrowOnlyWidth(slot[0], placeable.width, 40.dp.roundToPx(), maxPx)
        layout(slot[0], placeable.height) { placeable.place(0, 0) }
    }.padding(start = 4.dp).testTag("hardware-docked-preedit")) { content() }
}

/** Like Gboard's pill: a plain icon in a full-size touch target; the circle shows only while pressed or on. */
@Composable
internal fun HardwareToolbarAction(
    icon: ImageVector,
    description: String,
    tag: String,
    contentColor: Color,
    size: Dp = 48.dp,
    active: Boolean = false,
    voiceReady: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        Modifier.size(size).clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description; selected = active
                if (voiceReady) stateDescription = VOICE_READY_DESCRIPTION
            }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(minOf(34.dp, size)).clip(CircleShape)
            .background(contentColor.copy(alpha = if (active) .22f else if (pressed) .14f else 0f)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = contentColor, modifier = Modifier.size(minOf(19.dp, size)))
        }
    }
}

/** Windows 工具栏同款中英文标点切换按钮：全角中文标点显示 `°，`，半角英文标点显示 `.,`。 */
@Composable
internal fun HardwareToolbarPunctuationAction(
    fullWidth: Boolean,
    enabled: Boolean,
    contentColor: Color,
    size: Dp = 40.dp,
    onClick: () -> Unit,
) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val glyph = if (fullWidth) "°，" else ".,"
    val desc = if (fullWidth) "中文标点，点按切换半角标点" else "英文标点，点按切换中文标点"
    Box(
        Modifier.size(size)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc }
            .testTag("hardware-toolbar-punctuation"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(minOf(34.dp, size)).clip(CircleShape)
                .background(contentColor.copy(alpha = if (pressed) .14f else 0f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = glyph,
                color = contentColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** 工具栏自定义快捷符号按钮：点按直接将符号上屏。 */
@Composable
internal fun HardwareToolbarSymbolAction(
    symbol: String,
    contentColor: Color,
    vertical: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val itemWidth = if (vertical) HARDWARE_CAPSULE_BUTTON_DP.dp else hardwareToolbarSymbolWidthDp(symbol).dp
    val itemHeight = if (vertical) HARDWARE_CAPSULE_TOGGLE_DP.dp else HARDWARE_CAPSULE_BUTTON_DP.dp
    Box(
        Modifier.width(itemWidth).height(itemHeight)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "输入符号 $symbol" }
            .testTag("hardware-toolbar-symbol:$symbol"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.padding(horizontal = 2.dp, vertical = 4.dp)
                .height(30.dp)
                .width((itemWidth - 4.dp).coerceAtLeast(28.dp))
                .clip(RoundedCornerShape(7.dp))
                .background(contentColor.copy(alpha = if (pressed) .18f else .08f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = symbol,
                color = contentColor,
                fontSize = if (symbol.length >= 3) 12.sp else 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
internal fun HardwareToolbarLanguageKey(
    color: Color, actions: KeyboardInputActions, label: String, onClick: () -> Unit, size: Dp = 48.dp,
    capsLock: Boolean = false, capsColor: Color = color,
) {
    androidx.compose.runtime.CompositionLocalProvider(LocalKeyboardInputActions provides actions) {
        Box(Modifier.size(size).semantics(mergeDescendants = true) {
            contentDescription = "当前语言：$label${if (capsLock) "，大写锁定已开启" else ""}，点按切换，长按选择语言"
        }.testTag("hardware-toolbar-language")) {
            LanguageKeyButton(onClick = onClick, backgroundColor = Color.Transparent, textColor = color,
                languageLabel = label, fontSize = if (size <= 40.dp) 16.sp else 18.sp, shadowEnabled = false, shadowShapeRadius = 20.dp)
            if (capsLock) Text("⇪", Modifier.align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 3.dp).testTag("hardware-toolbar-caps"),
                color = capsColor, fontSize = 11.sp, lineHeight = 11.sp)
        }
    }
}

/** 词库加载中：在实体键盘浮条上说明为什么暂时只能打英文。 */
@Composable
private fun HardwareToolbarStatus(text: String, color: Color) {
    Row(Modifier.padding(horizontal = 8.dp).testTag("hardware-toolbar-status"), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(14.dp), color = color, strokeWidth = 2.dp)
        Text(text, Modifier.padding(start = 8.dp), color = color, fontSize = 13.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

/** 候选长条在此宽度以下（手机竖屏）把表情、剪贴板、语音收进「更多」。 */
internal fun hardwareCandidateStripIsCompact(stripWidthDp: Float): Boolean = stripWidthDp < 560f
