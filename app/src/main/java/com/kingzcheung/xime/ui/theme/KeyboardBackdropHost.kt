package com.kingzcheung.xime.ui.theme

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import com.kingzcheung.xime.settings.BackgroundConfig
import com.kingzcheung.xime.settings.FrostedGlassConfig
import kotlin.math.ceil
import kotlin.math.roundToInt

/** One window-space image frame for the keyboard, bottom padding and navigation inset. */
internal data class KeyboardBackdropFrame(val origin: Offset, val size: IntSize) {
    fun offsetIn(surfaceOrigin: Offset): Offset = origin - surfaceOrigin

    /** The frame of a picture placed at [rect] (relative to this frame). */
    fun placing(rect: androidx.compose.ui.geometry.Rect): KeyboardBackdropFrame = KeyboardBackdropFrame(
        origin + rect.topLeft, IntSize(rect.width.roundToInt(), rect.height.roundToInt()))
}

internal fun keyboardBackdropFrame(
    hostOrigin: Offset,
    hostSize: IntSize,
    requestedHeightPx: Int,
    cardTopInWindow: Float? = null,
): KeyboardBackdropFrame {
    // Insets can resize the IME host and its card in separate passes. Keep the image
    // over the measured card as well as the bottom padding/navigation strip.
    val measuredHeight = cardTopInWindow?.let { ceil(hostOrigin.y + hostSize.height - it).toInt() } ?: 0
    val height = maxOf(requestedHeightPx, measuredHeight).coerceIn(0, hostSize.height.coerceAtLeast(0))
    return KeyboardBackdropFrame(
        hostOrigin + Offset(0f, (hostSize.height - height).toFloat()),
        IntSize(hostSize.width.coerceAtLeast(0), height),
    )
}

internal data class SharedKeyboardBackdrop(
    val frame: KeyboardBackdropFrame,
    val image: ImageBitmap?,
    val fallback: Color,
    val opacity: Float,
    val windowRoot: View,
    /**
     * Each surface drawing from this frame reports its window top (null when it leaves), so the
     * frame always reaches the highest one. Without it a stale card position left the toolbar
     * above the frame, painted as the flat fallback until glass was toggled (user 11-03).
     */
    val reportSurfaceTop: (key: Any, top: Float?) -> Unit = { _, _ -> },
    /** 动态背景（[KeyboardBackgroundMotion]）；从共用背景取图的地方都按它当前的缩放、位移画，和键盘本体一起动。 */
    val motion: KeyboardBackgroundMotion? = null,
    /** Translate this frame's window origin to the Compose root in which its keycaps are placed. */
    val windowToRoot: Offset = Offset.Zero,
    /** Non-null when [frame] and [reportSurfaceTop] are already in this ComposeView's root coordinates. */
    val composeRoot: View? = null,
    /**
     * Draw-phase frame provider used during live clipboard height dragging so surfaces track every
     * pixel of drag without recreating [SharedKeyboardBackdrop] or invalidating [LocalSharedKeyboardBackdrop].
     */
    val frameProvider: (() -> KeyboardBackdropFrame)? = null,
) {
    val currentFrame: KeyboardBackdropFrame get() = frameProvider?.invoke() ?: frame
}

/**
 * Translate a Compose-root position ([androidx.compose.ui.layout.LayoutCoordinates.positionInRoot])
 * to [View]'s live window coordinates. When the status bar hides or shows (e.g. fullscreen video +
 * floating window, #1154), the IME window grows or shrinks at the top while the keyboard stays put
 * on screen, so AndroidComposeView never re-dispatches onGloballyPositioned to unchanged nodes;
 * positionInRoot stays invariant and getLocationInWindow always reflects the current window frame.
 */
internal fun View.liveWindowPosition(rootPosition: Offset, scratch: IntArray = IntArray(2)): Offset {
    if (!isAttachedToWindow) return rootPosition
    getLocationInWindow(scratch)
    return Offset(scratch[0] + rootPosition.x, scratch[1] + rootPosition.y)
}

/** Lowest-window-y (highest on screen) of the surfaces still attached; null when none reported. */
internal fun highestSurfaceTop(tops: Collection<Float>): Float? = tops.minOrNull()

/** The fixed card and every surface on it must sit inside the frame. */
internal fun backdropCoverTop(cardTop: Float?, surfaceTop: Float?): Float? =
    listOfNotNull(cardTop, surfaceTop).minOrNull()

/**
 * 在画的阶段读动态背景的地方（玻璃键的透镜和折射、候选栏和面板的玻璃底）前面加一层：背景每动一帧只重录这一小块，
 * 不连带重录它所在的整块键盘。没开动态背景时什么也不加。只多一个渲染节点，不离屏、不改透明度，样子不变。
 */
internal fun motionRedrawIsolation(motion: KeyboardBackgroundMotion?): androidx.compose.ui.Modifier =
    if (motion == null) androidx.compose.ui.Modifier else androidx.compose.ui.Modifier.graphicsLayer()

/** 共用背景图放在本层 [offset] 处时，按动态背景当前的样子画；没开动态背景时原样。 */
internal inline fun androidx.compose.ui.graphics.drawscope.DrawScope.withSharedBackdropMotion(
    backdrop: SharedKeyboardBackdrop, offset: Offset, block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit,
) {
    val activeFrame = backdrop.currentFrame
    withBackgroundMotion(backdrop.motion?.transform,
        androidx.compose.ui.geometry.Rect(offset, androidx.compose.ui.geometry.Size(
            activeFrame.size.width.toFloat(), activeFrame.size.height.toFloat())), block)
}

internal val LocalSharedKeyboardBackdrop = staticCompositionLocalOf<SharedKeyboardBackdrop?> { null }
/** Opted into only by clipboard expansion; other theme/resize behavior is unchanged. */
internal val LocalClipboardBackdropMotion = compositionLocalOf { false }

/** Supplies pixels without painting the host itself: narrow keyboards retain transparent margins. */
@Composable
internal fun KeyboardBackdropHost(
    enabled: Boolean,
    background: BackgroundConfig?,
    isDark: Boolean,
    fallback: Color,
    glass: FrostedGlassConfig,
    backdropHeight: Dp,
    modifier: Modifier = Modifier,
    clipboardInMotion: Boolean = false,
    /** 「柔化顶部边缘」生效时固定卡片上沿的 y，见 [GlassTopFeatherSource]。 */
    topFeather: androidx.compose.runtime.State<Float?>? = null,
    /** True when [topFeather] is already measured in this ComposeView's root coordinates. */
    topFeatherInRoot: Boolean = false,
    fixedCard: androidx.compose.runtime.State<androidx.compose.ui.geometry.Rect?>? = null,
    /** True when [fixedCard] is already measured in this ComposeView's root coordinates. */
    fixedCardInRoot: Boolean = false,
    /** 动态背景的钟（[rememberKeyboardBackgroundMotion]）；null = 背景不动。里面所有画背景图的地方都读它。 */
    motion: KeyboardBackgroundMotion? = null,
    gifRunning: Boolean = true,
    /**
     * 剪贴板可拖动展开时返回当前总高（dp），仅在绘制阶段由 [SharedKeyboardBackdrop.currentFrame] 读取，
     * 避免每拖 1px 就重建 SharedKeyboardBackdrop 触发 staticCompositionLocalOf 全树重组。
     */
    liveBackdropHeightDp: (() -> Float)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val composeView = LocalView.current
    val windowRoot = composeView.rootView
    // 轮播：共用背景也换成现在轮到的那张（钟是这里提供给子项的，所以直接用参数）。
    @Suppress("NAME_SHADOWING") val background = background.withCurrentSlide(motion)
    val gif = rememberKeyboardGif(background, isDark, gifRunning)
    val backdropGlass = glass.forBackground(background)
    val originState = remember { mutableStateOf(Offset.Zero) }
    val sizeState = remember { mutableStateOf(IntSize.Zero) }
    val windowLoc = remember { IntArray(2) }
    val surfaceTops = remember { mutableStateMapOf<Any, Float>() }
    val reportSurfaceTop: (Any, Float?) -> Unit = remember(surfaceTops) {
        { key, top ->
            when {
                top == null -> { surfaceTops.remove(key) }
                surfaceTops[key] != top -> { surfaceTops[key] = top }
            }
        }
    }
    // Resize and expanded handwriting deliberately keep the requested height (no fixed card).
    // 剪贴板拖动期间不在组合阶段订阅 fixedCard / surfaceTops 的逐帧变化，改由绘制阶段的 liveBackdropHeightDp 驱动。
    val coverTop = if (clipboardInMotion && liveBackdropHeightDp != null) null else fixedCard?.let { cardState ->
        val cardTopInRoot = cardState.value?.top?.let { top ->
            if (fixedCardInRoot) top else top - composeView.liveWindowPosition(Offset.Zero, windowLoc).y
        }
        backdropCoverTop(cardTopInRoot, highestSurfaceTop(surfaceTops.values))
    }
    val requestedHeightPx = with(density) { backdropHeight.roundToPx() }
    val frame = keyboardBackdropFrame(originState.value, sizeState.value, requestedHeightPx, coverTop)
    val pixels = if (enabled) {
        rememberFrostedBackgroundImage(background, isDark, fallback, backdropGlass, frame.size, clipboardInMotion)
    } else null
    // 拉剪贴板时整图按当前高度摆放（见 ResizingBackdropImage）：所有取共用背景的地方都按 frame 画，换 frame 即可。
    val layer = pixels?.layer(frame.size)
    val latestLiveHeightDp by rememberUpdatedState(liveBackdropHeightDp)
    val latestDensity by rememberUpdatedState(density)
    val latestRequestedPx by rememberUpdatedState(requestedHeightPx)
    val latestCoverTop by rememberUpdatedState(coverTop)
    val latestClipboardInMotion by rememberUpdatedState(clipboardInMotion)
    val frameProvider: (() -> KeyboardBackdropFrame)? = if (enabled && liveBackdropHeightDp != null) {
        remember(originState, sizeState, pixels) {
            {
                val reqPx = latestLiveHeightDp?.let { (it() * latestDensity.density).roundToInt() }
                    ?: latestRequestedPx
                val base = keyboardBackdropFrame(
                    originState.value, sizeState.value, reqPx,
                    if (latestClipboardInMotion) null else latestCoverTop,
                )
                val liveLayer = pixels?.layer(base.size)
                liveLayer?.let { base.placing(it.frame) } ?: base
            }
        }
    } else null
    val backdrop = if (enabled) {
        SharedKeyboardBackdrop(
            frame = layer?.let { frame.placing(it.frame) } ?: frame,
            image = layer?.image ?: pixels?.image,
            fallback = layer?.uncovered ?: fallback,
            opacity = backdropGlass.normalized().backgroundOpacity,
            windowRoot = windowRoot,
            reportSurfaceTop = reportSurfaceTop,
            motion = motion,
            windowToRoot = Offset.Zero,
            composeRoot = composeView,
            frameProvider = frameProvider,
        )
    } else null
    val positionModifier = if (enabled) {
        Modifier.onGloballyPositioned {
            val nextOrigin = it.positionInRoot()
            val nextSize = it.size
            if (originState.value != nextOrigin) originState.value = nextOrigin
            if (sizeState.value != nextSize) sizeState.value = nextSize
        }
    } else Modifier

    val featherHeightPx = with(density) { GLASS_TOP_FEATHER_HEIGHT.roundToPx().toFloat() }
    val featherRoot = if (topFeatherInRoot) composeView else null
    val feather = remember(windowRoot, topFeather, featherHeightPx, featherRoot) {
        topFeather?.let { GlassTopFeatherSource(windowRoot, it, featherHeightPx, featherRoot) }
    }
    Box(modifier.then(positionModifier)) {
        CompositionLocalProvider(LocalSharedKeyboardBackdrop provides backdrop,
            LocalKeyboardGif provides gif,
            LocalClipboardBackdropMotion provides clipboardInMotion,
            LocalGlassTopFeather provides feather,
            LocalKeyboardBackgroundMotion provides motion) { content() }
    }
}

/**
 * A panel (clipboard, emoji, symbols, editing, clipboard search) on a see-through keyboard gets the
 * glass blur window behind it even with glass off: at 50% (landscape's default) the app's own text
 * showed sharply through the panel's text and neither could be read (user, 2026-10-22: add a blur).
 * The letter keyboard keeps its plain transparency.
 */
internal fun panelNeedsBackdropBlur(glassEnabled: Boolean, panelOpen: Boolean, keyboardOpacity: Float): Boolean =
    !glassEnabled && panelOpen && keyboardOpacity < 1f
