package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.ui.common.CompactMenuStyle

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.compositeOver
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.ui.theme.KeyboardPalette
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import com.kingzcheung.xime.ui.theme.VisualStyles
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.MaterialLevel
import com.kingzcheung.xime.ui.theme.liquidGlassEdge
import com.kingzcheung.xime.ui.theme.visualMaterial
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.kingzcheung.xime.settings.ButtonLayout
import com.kingzcheung.xime.settings.SchemaInfo
import kotlinx.coroutines.delay
import kotlin.math.roundToLong
import com.kingzcheung.xime.ui.theme.cyPopupEnter
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.kingzcheung.xime.platform.AndroidPlatform

/**
 * 按住滑动时手指指着哪种语言：只有手指在列表里才算指着，滑出列表（上下左右哪边都一样）就什么都不指。
 * 12-14（他说工具栏列表「下滑了之后我松手…不能取消…滑到别的地方也没法取消」，语言键同一个规矩）：
 * 原来进过列表以后横着滑出去留着上一行、竖着滑出去算第一/最后一行，松手就换了语言，没法反悔，撤掉。
 * 列表长要往下翻：手指停在列表上下边以内那一条（20dp）就会自己滚，见 LanguageKeyButton。
 */
internal fun languageMenuSelection(
    schemas: List<SchemaInfo>,
    pointer: Offset,
    viewport: Rect,
    scrollOffset: Int,
    rowHeight: Float,
): String? {
    if (schemas.isEmpty() || rowHeight <= 0f || !rowHeight.isFinite() ||
        viewport.width <= 0f || viewport.height <= 0f ||
        !pointer.x.isFinite() || !pointer.y.isFinite()) return null
    if (!viewport.contains(pointer)) return null
    val index = ((pointer.y - viewport.top + scrollOffset.coerceAtLeast(0)) / rowHeight).toInt()
        .coerceIn(0, schemas.lastIndex)
    return schemas[index].schemaId
}

/** 按住语言键弹出列表后松手怎么办。 */
internal sealed interface LanguageMenuRelease {
    data class Choose(val schemaId: String) : LanguageMenuRelease
    /** 还没滑进过列表就松手：菜单留着，再点一项（用户 10-24 定）。点菜单外、按返回都能关。 */
    data object KeepOpen : LanguageMenuRelease
    /** 进过列表又滑出去松手：什么都不换，菜单关掉（12-14）。 */
    data object Cancel : LanguageMenuRelease
}

internal fun languageMenuRelease(selected: String?, entered: Boolean): LanguageMenuRelease = when {
    selected != null -> LanguageMenuRelease.Choose(selected)
    entered -> LanguageMenuRelease.Cancel
    else -> LanguageMenuRelease.KeepOpen
}

/** 统一语言键：点按切换英文、长按选语言；不接受方案定义的文字预览和滑动菜单。 */
@Composable
fun LanguageKeyButton(
    onClick: () -> Unit,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    text: String = "",
    icon: Painter? = null,
    textColor: Color = Color.Unspecified,
    iconColor: Color = textColor,
    layoutMode: ButtonLayout = ButtonLayout.STANDARD,
    fontSize: TextUnit = TextUnit.Unspecified,
    swipeFontSize: TextUnit = 9.sp,
    swipeText: String? = null,
    swipeDownText: String? = null,
    swipeUpKeyLabel: String? = null,
    swipeDownKeyLabel: String? = null,
    badgeText: String? = null,
    onSwipe: ((String) -> Unit)? = null,
    onSwipeDown: ((String) -> Unit)? = null,
    onSwipeStateChange: ((SwipeState, Rect) -> Unit)? = null,
    onPress: (() -> Unit)? = null,
    onRelease: (() -> Unit)? = null,
    longPressItems: List<String>? = null,
    onLongPressSelect: ((String) -> Unit)? = null,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    languageLabel: String? = null,
) {
    val actions = LocalKeyboardInputActions.current
    val context = LocalContext.current
    val schemas by rememberUpdatedState(com.kingzcheung.xime.settings.InputModes.languageChoices(
        actions.schemas, actions.currentInputModeId,
        com.kingzcheung.xime.settings.InputModes.rememberedModes(context, actions.schemas),
        com.kingzcheung.xime.settings.InputModes.languageOrder(context),
        com.kingzcheung.xime.settings.InputModes.selectedProfiles(context), actions.fieldNativeModeId))
    val switchSchema by rememberUpdatedState(actions.onSwitchSchema)
    val hasMenu = schemas.isNotEmpty() && switchSchema != null
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val suppressCursorMove = LocalSuppressCursorMove.current
    var keyWindowBounds by remember { mutableStateOf(Rect.Zero) }
    var keyScreenPosition by remember { mutableStateOf(Offset.Zero) }
    var menuSchemas by remember { mutableStateOf<List<SchemaInfo>>(emptyList()) }
    var menuOpen by remember { mutableStateOf(false) }
    var pointer by remember { mutableStateOf(Offset.Unspecified) }
    var viewport by remember { mutableStateOf(Rect.Zero) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    // 松手后菜单仍开着（点选模式）。
    var menuSticky by remember { mutableStateOf(false) }
    // 手指从语言键滑进菜单必然先经过底边；进到边缘以内一次后，边缘才开始自动滚动，
    // 免得一滑进去列表就自己往下跑。
    var edgeScrollArmed by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val panelBounds = LocalLanguageMenuPanel.current
    val fallbackBounds = Rect(0f, 0f, view.width.toFloat(), view.height.toFloat())
    // 语言多时菜单往上长出键盘，最高到状态栏下沿（键盘窗口比键盘高，上面是透明的）。
    val windowCeiling = remember(view, menuOpen) { languageMenuWindowCeiling(view) }
    val menuGeometry = languageMenuGeometry(
        panelBounds.takeIf { it.width > 0f && it.height > 0f } ?: fallbackBounds,
        keyWindowBounds, density.density, menuSchemas.size, windowCeiling)
    val rowHeight = menuGeometry.rowHeightPx
    // 下面的按键手势只在 hasMenu 变化时重建：直接用 rowHeight 会停在菜单还没打开时（0 种语言）算的行高。
    // 语言多、键上方放不下时菜单把行高压低，手指越往下滑，命中的行就差得越多（GitHub #40：差半行）。
    val currentRowHeight by rememberUpdatedState(rowHeight)
    val edgeSize = with(density) { 20.dp.toPx() }
    val scrollStep = with(density) { 8.dp.toPx() }

    LaunchedEffect(menuOpen) {
        if (menuOpen) scroll.scrollTo(languageMenuInitialScroll(menuGeometry,
            menuSchemas.indexOfFirst { it.schemaId == actions.currentInputModeId }, density.density))
    }
    // 仅在手指进入边缘时滚动；新菜单不继承上次手势的位置。
    LaunchedEffect(menuOpen, pointer, viewport) {
        if (!menuOpen || selectedId == null || !pointer.x.isFinite() || !pointer.y.isFinite() ||
            pointer.x < viewport.left || pointer.x >= viewport.right) return@LaunchedEffect
        if (!edgeScrollArmed) {
            if (pointer.y >= viewport.top + edgeSize && pointer.y <= viewport.bottom - edgeSize) edgeScrollArmed = true
            return@LaunchedEffect
        }
        val delta = when {
            pointer.y < viewport.top + edgeSize -> -scrollStep
            pointer.y > viewport.bottom - edgeSize -> scrollStep
            else -> return@LaunchedEffect
        }
        while (menuOpen) {
            if (scroll.scrollBy(delta) == 0f) break
            selectedId = languageMenuSelection(menuSchemas, pointer, viewport, scroll.value, rowHeight)
            // 滑出列表了：不再滚，松手是取消。
            if (selectedId == null) break
            delay(30L)
        }
    }

    val menuHoldSeconds by rememberUpdatedState(
        normalizeLanguageMenuHoldSeconds(LocalKeyboardInputPreferences.current.languageMenuHoldSeconds))
    // 「长按语言键切换输入法」（GitHub #60 #68，默认关）：长按到时弹系统的输入法选择框，不弹语言列表。
    val imePicker by rememberUpdatedState(LocalKeyboardInputPreferences.current.languageKeyImePicker)
    fun closeMenu() {
        menuOpen = false
        menuSticky = false
        selectedId = null
        pointer = Offset.Unspecified
        edgeScrollArmed = false
    }
    fun choose(id: String) {
        closeMenu()
        switchSchema?.invoke(id)
    }
    // 常驻菜单时键盘被收起，下次弹出不再残留上次的菜单。
    // 返回键先收起菜单（12-14）：弹窗不抢焦点，返回键只到输入法服务，服务看 KeyboardPopupBack。
    // 按住时按返回：这次按压剩下的事件吃掉，松手不换语言、也不算点了语言键。
    val backDismissed = remember { booleanArrayOf(false) }
    DisposableEffect(view, menuOpen) {
        if (!menuOpen) return@DisposableEffect onDispose { }
        val stop = watchWindowHidden(view) { closeMenu() }
        val unregisterBack = KeyboardPopupBack.register {
            backDismissed[0] = true
            closeMenu()
        }
        onDispose {
            stop()
            unregisterBack()
        }
    }
    val keyboardPanel = panelBounds.takeIf { it.width > 0f && it.height > 0f } ?: fallbackBounds
    // 弹窗盖住整块面板；菜单长出键盘时弹窗跟着往上伸到菜单顶。
    val menuPanel = if (menuGeometry.bounds.top < keyboardPanel.top)
        keyboardPanel.copy(top = menuGeometry.bounds.top) else keyboardPanel
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    // 记忆型调用不放在 && 后面（条件为假时跳过会让后面的 remember 槽位错位，见 XimeInputMethodService fillBlankAreas）。
    val menuBlurAvailable = rememberFloatingGlassBlurAvailable()
    val blurBehind = glass.enabled && glass.normalized().blurRadiusDp >= 1f && menuBlurAvailable
    // 玻璃下菜单和面板一样透出后面：菜单区域先叠一层实时模糊（盖在按键上面），再画半透明主题色。
    // 必须先于下面的 Popup 加入窗口，同类子窗口按加入顺序叠放。
    if (menuOpen && blurBehind) {
        val cornerPx = with(density) { CompactMenuStyle.CornerRadius.toPx() }
        PopupGlassBlur(
            role = "language-menu",
            boundsInWindow = {
                val b = menuGeometry.bounds
                android.graphics.Rect(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())
            },
            blurRadiusDp = glass.normalized().blurRadiusDp,
            cornerRadiusPx = cornerPx,
        )
    }
    Box(
        modifier.fillMaxWidth().fillMaxHeight()
            .onGloballyPositioned {
                keyWindowBounds = it.boundsInWindow()
                keyScreenPosition = it.positionOnScreen()
            }
            .pointerInput(hasMenu) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.isConsumed) return@awaitEachGesture
                    var chosenId: String? = null
                    var keepOpen = false
                    var pickerShown = false
                    // 这次按住进过列表没有（指着过某一行）：进过再滑出去松手是取消，没进过松手是菜单留着。
                    var entered = false
                    backDismissed[0] = false
                    // 按在语言键上就不让键盘的滑动移光标接手，菜单弹出前后都一样。
                    suppressCursorMove.value = true
                    val menuJob = if (imePicker) scope.launch {
                        delay((menuHoldSeconds * 1000).roundToLong())
                        pickerShown = true
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                            as? android.view.inputmethod.InputMethodManager
                        @Suppress("DEPRECATION")
                        imm?.showInputMethodPicker()
                    } else if (hasMenu) scope.launch {
                        delay((menuHoldSeconds * 1000).roundToLong())
                        menuSchemas = schemas
                        selectedId = null
                        viewport = Rect.Zero
                        pointer = Offset.Unspecified
                        menuSticky = false
                        edgeScrollArmed = false
                        menuOpen = true
                        suppressCursorMove.value = true
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    } else null
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            if (pickerShown || backDismissed[0]) {
                                // 选择框已弹出 / 按返回收了菜单：吃掉这次按压剩下的事件，松手不再算一次点按（不切语言）。
                                change.consume()
                                if (!change.pressed) break
                            } else if (menuOpen) {
                                change.consume()
                                pointer = keyScreenPosition + change.position
                                selectedId = languageMenuSelection(menuSchemas, pointer, viewport, scroll.value, currentRowHeight)
                                if (selectedId != null) entered = true
                                if (!change.pressed) {
                                    when (val release = languageMenuRelease(selectedId, entered)) {
                                        is LanguageMenuRelease.Choose -> chosenId = release.schemaId
                                        LanguageMenuRelease.KeepOpen -> keepOpen = true
                                        LanguageMenuRelease.Cancel -> Unit
                                    }
                                    break
                                }
                            } else {
                                // 语言键不认滑动（用户 10-19 定）：按住期间手指在键内怎么挪都继续算长按，
                                // 只有滑出键外才取消。原来超过 touchSlop 就取消，平板上手指一滚就弹不出列表。
                                val p = change.position
                                val inside = p.x >= 0f && p.y >= 0f && p.x <= size.width && p.y <= size.height
                                if (!change.pressed || !inside) break
                            }
                        }
                    } finally {
                        menuJob?.cancel()
                        suppressCursorMove.value = false
                        if (keepOpen) {
                            menuSticky = true
                            pointer = Offset.Unspecified
                        } else closeMenu()
                    }
                    chosenId?.let { switchSchema?.invoke(it) }
                }
            }
    ) {
        val globeVector = com.kingzcheung.xime.ui.theme.ThemeIcons.globe(
            com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
        ) ?: Icons.Default.Language
        SwipeableKeyButton(
            text = languageLabel ?: "语言切换",
            icon = if (languageLabel == null) rememberVectorPainter(globeVector) else null, onClick = onClick,
            backgroundColor = backgroundColor,
            textColor = if (icon != null) iconColor else textColor,
            modifier = Modifier.fillMaxSize().testTag("language-key-control"), layoutMode = ButtonLayout.STANDARD,
            fontSize = fontSize, swipeFontSize = swipeFontSize,
            swipeText = null, swipeDownText = null,
            swipeUpKeyLabel = null, swipeDownKeyLabel = null,
            badgeText = null, onSwipe = null, onSwipeDown = null,
            onSwipeStateChange = null,
            onPress = onPress, onRelease = onRelease,
            longPressItems = null,
            onLongPressSelect = null,
            shadowEnabled = shadowEnabled, shadowElevation = shadowElevation,
            shadowShapeRadius = shadowShapeRadius,
            customHoldMillis = if (imePicker || hasMenu) (menuHoldSeconds * 1000).roundToLong() else null,
        )
        if (menuOpen) {
            // 弹窗铺满整块面板：常驻时点菜单外任何地方只关菜单，不会顺手打出下面的键。
            val positionProvider = remember(menuPanel) {
                object : PopupPositionProvider {
                    override fun calculatePosition(
                        anchorBounds: IntRect, windowSize: IntSize,
                        layoutDirection: LayoutDirection, popupContentSize: IntSize,
                    ): IntOffset = IntOffset(
                        menuPanel.left.roundToInt()
                            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                        menuPanel.top.roundToInt()
                            .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
                    )
                }
            }
            Popup(
                popupPositionProvider = positionProvider,
                properties = PopupProperties(focusable = false, dismissOnBackPress = false,
                    dismissOnClickOutside = false, clippingEnabled = false),
            ) {
                // Popup owns a separate view; retain the keyboard density and font scale.
                androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier
                        .size(with(density) { menuPanel.width.toDp() }, with(density) { menuPanel.height.toDp() })
                        .then(if (menuSticky) Modifier.testTag("language-menu-dismiss")
                            .pointerInput(Unit) { detectTapGestures { closeMenu() } } else Modifier)) {
                        LanguageMenuCard(
                            schemas = menuSchemas,
                            selectedId = selectedId ?: actions.currentInputModeId,
                            width = with(density) { menuGeometry.bounds.width.toDp() },
                            height = with(density) { menuGeometry.bounds.height.toDp() },
                            rowHeight = with(density) { rowHeight.toDp() },
                            glass = glass, blurBehind = blurBehind,
                            scroll = scroll,
                            onViewport = { viewport = it },
                            onChoose = { choose(it) },
                            modifier = Modifier.offset {
                                IntOffset((menuGeometry.bounds.left - menuPanel.left).roundToInt(),
                                    (menuGeometry.bounds.top - menuPanel.top).roundToInt())
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 语言菜单在键盘窗口里最高能到的 y：状态栏和挖孔的下沿。拿不到窗口边衬区时为 0（窗口顶）。
 * 键盘窗口只有键盘那么高时，这个值不高于面板顶，菜单照旧只在键盘里。
 */
private fun languageMenuWindowCeiling(view: android.view.View): Float {
    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view) ?: return 0f
    val type = androidx.core.view.WindowInsetsCompat.Type.statusBars() or
        androidx.core.view.WindowInsetsCompat.Type.displayCutout()
    return insets.getInsets(type).top.coerceAtLeast(0).toFloat()
}

/**
 * 键盘窗口不再可见时回调一次，返回取消函数。
 * 窗口可见性监听从 Android 14（API 34）才可用；
 * 更早的系统改为菜单开着时每 200ms 查一次窗口可见性。
 */
private fun watchWindowHidden(view: android.view.View, onHidden: () -> Unit): () -> Unit {
    if (AndroidPlatform.windowVisibilityListener) {
        return WindowVisibilityListenerApi34.watch(view, onHidden)
    }
    val check = object : Runnable {
        override fun run() {
            if (view.windowVisibility != android.view.View.VISIBLE) onHidden()
            else view.postDelayed(this, 200L)
        }
    }
    view.postDelayed(check, 200L)
    return { view.removeCallbacks(check) }
}

@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object WindowVisibilityListenerApi34 {
    fun watch(view: android.view.View, onHidden: () -> Unit): () -> Unit {
        val listener = android.view.ViewTreeObserver.OnWindowVisibilityChangeListener { visibility ->
            if (visibility != android.view.View.VISIBLE) onHidden()
        }
        view.viewTreeObserver.addOnWindowVisibilityChangeListener(listener)
        return { if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowVisibilityChangeListener(listener) }
    }
}

internal data class LanguageMenuColors(val surface: Color, val text: Color, val secondary: Color, val accent: Color)

/**
 * 不开玻璃或没有实时模糊时菜单不透明，盖住下面按键的字。
 * 玻璃且有模糊时，菜单采用跟随主题色调与用户透明度滑条的通透毛玻璃表面（不再叠乘按键+底板两层导致近乎全白/全灰不透明），
 * 同时保证后面是纯白或纯黑页面时文字对比度均不低于 4.5:1。
 */
internal fun languageMenuColors(
    palette: KeyboardPalette?, fallbackSurface: Color, fallbackText: Color, fallbackAccent: Color,
    glass: FrostedGlassConfig, blurBehind: Boolean,
): LanguageMenuColors {
    val opaque = palette?.key?.copy(alpha = 1f) ?: fallbackSurface.copy(alpha = 1f)
    val text = resolveFrostedTextSurface(opaque, palette?.text ?: fallbackText).text
    val isDark = text.luminance() > 0.5f
    val surface = if (glass.enabled && blurBehind) {
        val norm = glass.normalized()
        val basePanel = (palette?.background ?: palette?.surface ?: opaque).copy(alpha = 1f)
        val glassTint = if (isDark) {
            lerp(basePanel, Color(0xFF222630), 0.28f)
        } else {
            lerp(basePanel, Color.White, 0.62f)
        }
        val desiredAlpha = (0.50f * norm.backgroundOpacity + 0.50f * norm.keyOpacity).coerceIn(0.24f, 0.92f)
        raiseGlassAlphaForContrast(glassTint, text, desiredAlpha, GLASS_LABEL_CONTRAST + 0.08f, maxAlpha = 1f)
    } else opaque
    // 次要文字也不透明（玻璃上淡化的字会透出后面），只向底色靠一点。
    val secondaryTarget = if (glass.enabled && blurBehind) surface.copy(alpha = 1f) else opaque
    return LanguageMenuColors(surface, text, lerp(text, secondaryTarget, 0.28f), palette?.accent ?: fallbackAccent)
}

@Composable
internal fun LanguageMenuCard(
    schemas: List<SchemaInfo>,
    selectedId: String?,
    width: Dp,
    height: Dp,
    rowHeight: Dp,
    glass: FrostedGlassConfig,
    blurBehind: Boolean,
    scroll: androidx.compose.foundation.ScrollState,
    onViewport: (Rect) -> Unit,
    onChoose: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = languageMenuColors(LocalKeyboardPalette.current, MaterialTheme.colorScheme.surface,
        MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.primary, glass, blurBehind)
    val menuText = colors.text
    val isDark = menuText.luminance() > 0.5f
    val accent = colors.accent
    val liquid = glass.enabled && com.kingzcheung.xime.ui.theme.LiquidGlass.enabled(LocalContext.current)
    // 选中行：玻璃模式下使用半透明高光胶囊保持通透感；非玻璃沿用实底混色。
    val selectedBackground = if (glass.enabled && blurBehind) {
        accent.copy(alpha = if (isDark) 0.28f else 0.20f)
    } else {
        lerp(colors.surface, accent.copy(alpha = 1f), 0.22f)
    }
    // 半透明的玻璃菜单不投影：阴影会从半透明底下透上来，整块发灰发脏；边缘靠细亮边分开。
    val translucent = colors.surface.alpha < 1f
    val glassBorder = when {
        !glass.enabled -> null
        liquid -> if (!isDark) BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.08f)) else null
        else -> BorderStroke(0.85.dp, Color.White.copy(alpha = if (isDark) 0.24f else 0.68f))
    }
    Surface(
        shape = CompactMenuStyle.Shape, tonalElevation = 0.dp,
        shadowElevation = if (translucent) 0.dp else CompactMenuStyle.Elevation,
        color = colors.surface,
        contentColor = menuText,
        border = glassBorder,
        modifier = modifier.width(width).height(height)
            // 只淡入不缩放：按住滑动选择按行的屏幕位置命中，缩放会让行位置在动画中偏移。
            .cyPopupEnter(scale = false)
            .testTag("language-menu"),
    ) {
        Column(Modifier
            .then(
                when {
                    liquid -> Modifier.liquidGlassEdge(CompactMenuStyle.CornerRadius)
                    glass.enabled -> Modifier
                    else -> Modifier.visualMaterial(VisualStyles.current, CompactMenuStyle.CornerRadius, MaterialLevel.FLOATING)
                }
            )
            .padding(6.dp)) {
            Box(Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
                Text("语言", fontSize = CompactMenuStyle.FontSize, lineHeight = CompactMenuStyle.LineHeight, textAlign = TextAlign.Center,
                    color = if (glass.enabled) colors.secondary else menuText)
            }
            Column(
                Modifier.fillMaxWidth().height((height - 40.dp).coerceAtLeast(1.dp))
                    .onGloballyPositioned {
                        val topLeft = it.positionOnScreen()
                        onViewport(Rect(topLeft, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())))
                    }
                    .verticalScroll(scroll)
            ) {
                schemas.forEach { schema ->
                    val modeName = schema.profile.summary
                    val isSelected = schema.schemaId == selectedId
                    Column(
                        Modifier.fillMaxWidth().height(rowHeight)
                            .testTag("language-schema:${schema.schemaId}")
                            .semantics {
                                selected = isSelected
                                contentDescription = "选择${schema.name}"
                            }
                            .clip(CompactMenuStyle.Shape)
                            .background(if (isSelected) selectedBackground else Color.Transparent)
                            .then(if (isSelected) Modifier.border(
                                1.dp, accent.copy(alpha = 0.32f), CompactMenuStyle.Shape) else Modifier)
                            // 常驻菜单点一项即选择；按住滑动时手势归语言键，这里收不到。
                            .clickable(interactionSource = null, indication = null) { onChoose(schema.schemaId) }
                            .padding(horizontal = CompactMenuStyle.HorizontalPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (isSelected) Icon(Icons.Default.Check, contentDescription = null,
                                tint = menuText,
                                modifier = Modifier.align(Alignment.CenterStart).size(CompactMenuStyle.IconSize))
                            Text(schema.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 20.dp),
                                fontSize = CompactMenuStyle.FontSize, lineHeight = CompactMenuStyle.LineHeight, textAlign = TextAlign.Center,
                                color = menuText)
                        }
                        Text(modeName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected && !glass.enabled) menuText else colors.secondary)
                    }
                }
            }
        }
    }
}
