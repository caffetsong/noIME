package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.kingzcheung.xime.ui.common.CompactMenuStyle
import com.kingzcheung.xime.ui.theme.LiquidGlass
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.liquidGlassEdge
import kotlin.math.roundToInt

/**
 * 翻译栏的「源 ⇄ 目标」和工具栏长按「翻译」弹出的语言列表：样子和语言键长按的菜单一样
 * （同一套颜色、圆角、选中行的底色和对勾），只是选项是插件给的一串文字。
 */

/** 工具栏长按列表开着：工具栏按住两秒换位置的手势让开，不在选语言时把按钮拖走。 */
internal object ToolbarPressMenuGate {
    @Volatile var open: Boolean = false
}

/**
 * 按键盘返回键先收起键盘上开着的弹出列表（12-14，他：「我弹出菜单…我没有任何手段取消」）。
 * 键盘上的弹窗都不抢焦点，系统的返回键到不了弹窗自己，只到输入法服务：服务看到这里有开着的，就只收起最上面那个，
 * 键盘不收。开列表的地方 [register]，关掉时调返回的函数注销。
 */
internal object KeyboardPopupBack {
    private val open = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    val hasOpen: Boolean get() = open.isNotEmpty()

    fun register(dismiss: () -> Unit): () -> Unit {
        open += dismiss
        return { open.remove(dismiss) }
    }

    /** 收起最上面（最后开）的那个；没有开着的返回 false。 */
    fun dismissTop(): Boolean {
        val top = open.lastOrNull() ?: return false
        open.remove(top)
        top()
        return true
    }
}

/**
 * 按住滑动时手指指着第几行（屏幕坐标）：只有手指正压在某一行上才算指着它，滑出列表就什么都不指，
 * 这时松手 = 取消（12-14，他：「下滑了之后我松手…不能取消…滑到别的地方也没法取消」）。
 * 原来进过列表以后滑出去还留着上一行、往下滑出底边算最后一行（工具栏按钮最后一格是「设置」，一滑出去松手就进了设置），撤掉。
 * [previous] 只用在两行交界没压上任何一行的那一瞬（行是紧挨着的，正常不会出现）。
 */
internal fun optionMenuSelection(rows: List<Rect>, pointer: Offset, previous: Int?): Int? {
    if (rows.isEmpty() || !pointer.x.isFinite() || !pointer.y.isFinite()) return null
    val hit = rows.indexOfFirst { pointer.x >= it.left && pointer.x < it.right && pointer.y >= it.top && pointer.y < it.bottom }
    if (hit >= 0) return hit
    val inColumn = pointer.x >= rows.minOf { it.left } && pointer.x < rows.maxOf { it.right } &&
        pointer.y >= rows.minOf { it.top } && pointer.y < rows.maxOf { it.bottom }
    return if (inColumn) previous?.takeIf { it in rows.indices } else null
}

/** 列表放在锚点（按钮、标签）正下方，左右不出屏；下面放不下就往上挪到放得下。 */
internal class BelowAnchorPosition(
    private val onPlaced: ((android.graphics.Rect) -> Unit)? = null,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = anchorBounds.bottom.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0))
        onPlaced?.invoke(android.graphics.Rect(x, y, x + popupContentSize.width, y + popupContentSize.height))
        return IntOffset(x, y)
    }
}

private val OPTION_ROW_HEIGHT = 40.dp
private val OPTION_TITLE_HEIGHT = 28.dp

/**
 * 一张选项卡片。[highlighted] 是按住滑动时手指指着的行（没有就看 [selected]）；
 * [onRowBounds] 报每行的屏幕位置，给按住滑动命中用；[onChoose] 非空时点一行就选它。
 */
@Composable
internal fun OptionMenuCard(
    title: String,
    options: List<String>,
    selected: String?,
    highlighted: Int? = null,
    width: Dp? = null,
    onRowBounds: ((Int, Rect) -> Unit)? = null,
    onChoose: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** 选项显示成什么（存的值 → 显示的字，如「自动检测」→「自」）；没有的照原值画。 */
    labels: Map<String, String> = emptyMap(),
    blurBehind: Boolean = false,
) {
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val liquid = glass.enabled && LiquidGlass.enabled(LocalContext.current)
    val colors = languageMenuColors(LocalKeyboardPalette.current, MaterialTheme.colorScheme.surface,
        MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.primary, glass, blurBehind = blurBehind)
    val isDark = colors.text.luminance() > 0.5f
    val accent = colors.accent
    val selectedBackground = if (glass.enabled && blurBehind) {
        accent.copy(alpha = if (isDark) 0.28f else 0.20f)
    } else {
        lerp(colors.surface, accent.copy(alpha = 1f), 0.22f)
    }
    val translucent = colors.surface.alpha < 1f
    val glassBorder = when {
        !glass.enabled -> null
        liquid -> if (!isDark) BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.08f)) else null
        else -> BorderStroke(0.85.dp, Color.White.copy(alpha = if (isDark) 0.24f else 0.68f))
    }
    val focusIndex = highlighted ?: options.indexOf(selected).takeIf { it >= 0 }
    val shown = options.map { labels[it] ?: it }
    // 选项都是一两个字（翻译栏的「自、英、日」）时列表也窄，不占半个键盘
    // 窄列表要放下两个字：卡片内边距 6×2 + 行内边距 12×2 + 给勾留的 20×2 + 两个 14sp 字约 32，共 108。
    // 原来 88 只剩 12dp，一个字都放不下，列表里全画成「…」。
    val menuWidth = width ?: if (shown.all { it.length <= 2 }) 108.dp else 148.dp
    Surface(
        shape = CompactMenuStyle.Shape, tonalElevation = 0.dp,
        shadowElevation = if (translucent) 0.dp else CompactMenuStyle.Elevation,
        color = colors.surface, contentColor = colors.text,
        border = glassBorder,
        modifier = modifier.width(menuWidth).testTag("option-menu"),
    ) {
        Column(
            Modifier
                .then(if (liquid) Modifier.liquidGlassEdge(CompactMenuStyle.CornerRadius) else Modifier)
                .padding(6.dp)
        ) {
            if (title.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(OPTION_TITLE_HEIGHT), contentAlignment = Alignment.Center) {
                    Text(title, fontSize = CompactMenuStyle.FontSize, lineHeight = CompactMenuStyle.LineHeight,
                        textAlign = TextAlign.Center, color = colors.secondary)
                }
            }
            options.forEachIndexed { index, option ->
                val isFocus = index == focusIndex
                val isSelected = option == selected
                Box(
                    Modifier.fillMaxWidth().height(OPTION_ROW_HEIGHT)
                        .testTag("option-menu-row:$option")
                        .semantics { this.selected = isSelected; contentDescription = "选择$option" }
                        .then(if (onRowBounds != null) Modifier.onGloballyPositioned {
                            onRowBounds(index, Rect(it.positionOnScreen(), Size(it.size.width.toFloat(), it.size.height.toFloat())))
                        } else Modifier)
                        .clip(CompactMenuStyle.Shape)
                        .background(if (isFocus) selectedBackground else Color.Transparent)
                        .then(if (isFocus) Modifier.border(1.dp, accent.copy(alpha = 0.32f), CompactMenuStyle.Shape) else Modifier)
                        .then(if (onChoose != null) Modifier.clickable(interactionSource = null, indication = null) {
                            onChoose(option)
                        } else Modifier)
                        .padding(horizontal = CompactMenuStyle.HorizontalPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) Icon(Icons.Default.Check, contentDescription = null, tint = colors.text,
                        modifier = Modifier.align(Alignment.CenterStart).size(CompactMenuStyle.IconSize))
                    Text(shown[index], maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 20.dp),
                        fontSize = CompactMenuStyle.FontSize, lineHeight = CompactMenuStyle.LineHeight,
                        textAlign = TextAlign.Center, color = colors.text)
                }
            }
        }
    }
}

/** 点一下弹出、点一项就选、点外面就关的列表（翻译栏的源语言、目标语言）。 */
@Composable
internal fun OptionMenuPopup(
    title: String,
    options: List<String>,
    selected: String?,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
    labels: Map<String, String> = emptyMap(),
) {
    val density = LocalDensity.current
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val blurAvailable = rememberFloatingGlassBlurAvailable()
    val blurBehind = glass.enabled && glass.normalized().blurRadiusDp >= 1f && blurAvailable
    val placedRect = remember { androidx.compose.runtime.mutableStateOf<android.graphics.Rect?>(null) }
    val position = remember { BelowAnchorPosition { placedRect.value = it } }
    // 弹窗不抢焦点，返回键到不了它自己（dismissOnBackPress 不起作用）：交给输入法服务的返回键收起（12-14）。
    val dismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    androidx.compose.runtime.DisposableEffect(Unit) {
        val unregister = KeyboardPopupBack.register { dismiss() }
        onDispose { unregister() }
    }
    if (blurBehind) {
        PopupGlassBlur(
            role = "option-menu",
            boundsInWindow = { placedRect.value },
            blurRadiusDp = glass.normalized().blurRadiusDp,
            cornerRadiusPx = with(density) { CompactMenuStyle.CornerRadius.toPx() },
        )
    }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false, dismissOnBackPress = true, dismissOnClickOutside = true,
            clippingEnabled = false),
    ) {
        // 弹窗是另一个窗口：沿用键盘的密度和字号
        androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides density) {
            OptionMenuCard(title, options, selected, onChoose = onChoose, labels = labels, blurBehind = blurBehind)
        }
    }
}

/** 工具栏长按列表的状态：开着没有、插件给的选项、手指指着哪行、各行的屏幕位置。 */
internal class ToolbarPressMenuState {
    var open by androidx.compose.runtime.mutableStateOf(false)
    var options by androidx.compose.runtime.mutableStateOf<com.kingzcheung.xime.keyboard.PressMenuOptions?>(null)
    var highlighted by androidx.compose.runtime.mutableStateOf<Int?>(null)
    val rows = mutableMapOf<Int, Rect>()
    var origin = Offset.Zero

    fun rowList(): List<Rect> {
        val count = options?.options?.size ?: return emptyList()
        return (0 until count).map { rows[it] ?: return emptyList() }
    }
}

/**
 * 工具栏按钮带长按列表时的手势：点按照常；按住到长按时间弹出列表，不松手滑到一项再松手就选它。
 * 按住后先滑动了算横着翻工具栏，交给外面。
 *
 * 取消（12-14，他：「我弹出菜单…下滑了之后我松手…不能取消…滑到别的地方也没法取消」），下面哪一种都什么都不选：
 * - 松手时手指不在任何一行上（没进过列表、滑出列表、滑回按钮上）；
 * - 按返回键（列表马上收起，松手也不选，见 [KeyboardPopupBack]）；
 * - 这次按压被系统取消（键盘收起、来电、别的窗口抢走触摸）：Compose 把它变成一次已被消费的松手，不能当成选中。
 */
internal fun Modifier.toolbarPressMenu(
    menu: () -> com.kingzcheung.xime.keyboard.ToolbarPressMenu?,
    state: ToolbarPressMenuState,
    source: androidx.compose.foundation.interaction.MutableInteractionSource,
    scope: kotlinx.coroutines.CoroutineScope,
    onLongPress: () -> Unit,
    onClick: () -> Unit,
    /**
     * 从按下算起这么久手指还没离开按下的地方、也没指到哪一行，就收起列表、把这次按住交还给外面
     * （工具栏按满两秒拖动排序，12-07：长按列表不能挡掉原来的排序）。null 时列表一直开到松手。
     */
    handOffAfterMillis: Long? = null,
): Modifier = this
    .onGloballyPositioned { state.origin = it.positionOnScreen() }
    // 键不随每次重组换：工具栏重组（候选、音量变了）时正在按的手势不能被打断
    .pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val press = androidx.compose.foundation.interaction.PressInteraction.Press(down.position)
            source.tryEmit(press)
            // true：松手（点按）；false：滑走了或被别人拿走；null：按到了长按时间
            val tap: Boolean? = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var result: Boolean? = null
                while (result == null) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    result = when {
                        change == null -> false
                        !change.pressed -> { change.consume(); true }
                        change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop -> false
                        else -> null
                    }
                }
                result
            }
            when (tap) {
                true -> { source.tryEmit(androidx.compose.foundation.interaction.PressInteraction.Release(press)); onClick() }
                false -> source.tryEmit(androidx.compose.foundation.interaction.PressInteraction.Cancel(press))
                null -> {
                    val menu = menu() ?: run {
                        source.tryEmit(androidx.compose.foundation.interaction.PressInteraction.Cancel(press))
                        return@awaitEachGesture
                    }
                    ToolbarPressMenuGate.open = true
                    onLongPress()
                    state.options = null
                    state.highlighted = null
                    state.rows.clear()
                    state.open = true
                    val loading = scope.launch { state.options = runCatching { menu.load() }.getOrNull() }
                    // 列表在长按时间到时打开；交还的时间从这一刻按事件时间往后算（不读系统时钟，测试里也一样）。
                    var lastAt = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                    var still = true
                    var handedOff = false
                    // 返回键收起了列表：这次按住剩下的事件都吃掉，松手什么都不选，也不再交给拖动排序。
                    var cancelled = false
                    val unregisterBack = KeyboardPopupBack.register {
                        cancelled = true
                        still = false
                        state.open = false
                        state.highlighted = null
                    }
                    try {
                        while (true) {
                            val wait = handOffAfterMillis?.takeIf { still }?.let { down.uptimeMillis + it - lastAt }
                            val event = if (wait == null) awaitPointerEvent()
                                else withTimeoutOrNull(wait.coerceAtLeast(1L)) { awaitPointerEvent() }
                            if (event == null) { handedOff = true; break }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // 系统取消这次按压时 Compose 补一个「已被消费的松手」，不是手指松开。
                            if (!change.pressed && change.isConsumed) cancelled = true
                            lastAt = change.uptimeMillis
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) still = false
                            change.consume()
                            state.highlighted = if (cancelled) null
                                else optionMenuSelection(state.rowList(), state.origin + change.position, state.highlighted)
                            if (state.highlighted != null) still = false
                            if (!change.pressed) break
                        }
                        val options = state.options
                        val chosen = state.highlighted?.let { options?.options?.getOrNull(it) }
                        if (!handedOff && !cancelled && options != null && chosen != null && chosen != options.selected)
                            menu.onChoose(options.key, chosen)
                    } finally {
                        unregisterBack()
                        loading.cancel()
                        state.open = false
                        ToolbarPressMenuGate.open = false
                        source.tryEmit(androidx.compose.foundation.interaction.PressInteraction.Release(press))
                    }
                }
            }
        }
    }

/** 长按列表本身：插件的选项回来以后画在按钮下面，不接触摸（选哪行由按钮那里的手势算）。 */
@Composable
internal fun ToolbarPressMenuPopup(state: ToolbarPressMenuState) {
    val options = state.options
    if (!state.open || options == null || options.options.isEmpty()) return
    val density = LocalDensity.current
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val blurAvailable = rememberFloatingGlassBlurAvailable()
    val blurBehind = glass.enabled && glass.normalized().blurRadiusDp >= 1f && blurAvailable
    val placedRect = remember { androidx.compose.runtime.mutableStateOf<android.graphics.Rect?>(null) }
    val position = remember { BelowAnchorPosition { placedRect.value = it } }
    if (blurBehind) {
        PopupGlassBlur(
            role = "toolbar-press-menu",
            boundsInWindow = { placedRect.value },
            blurRadiusDp = glass.normalized().blurRadiusDp,
            cornerRadiusPx = with(density) { CompactMenuStyle.CornerRadius.toPx() },
        )
    }
    Popup(
        popupPositionProvider = position,
        properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false,
            clippingEnabled = false),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides density) {
            OptionMenuCard(options.title, options.options, options.selected, highlighted = state.highlighted,
                onRowBounds = { index, bounds -> state.rows[index] = bounds }, labels = options.labels,
                blurBehind = blurBehind)
        }
    }
}
