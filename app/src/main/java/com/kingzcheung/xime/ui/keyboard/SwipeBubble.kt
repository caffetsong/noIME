package com.kingzcheung.xime.ui.keyboard

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.core.graphics.withSave
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.keyboard.KeyboardDimensions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val BubbleBodyHeight = KeyboardDimensions.BubbleHeightDown
private val BubbleCornerRadius = KeyboardDimensions.BubbleCornerRadius
private val BubbleScreenMargin = KeyboardKeyMetrics.LongPressMenuMargin

private val bubblePath = Path()
private val bubbleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val bubbleMeasurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val bubbleLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val bubbleIconPaint = Paint()
private val SHADOW_COLOR = android.graphics.Color.argb(0x26, 0, 0, 0)

data class BubbleDrawData(
    val boxLeft: Float,
    val boxTop: Float,
    val pathBodyLeft: Float,
    val pathBodyWidth: Float,
    val pointerLeftInBox: Float,
    val keyWidthPx: Float,
    val bodyHeightPx: Float,
    val pointerHeightPx: Float,
    val cornerRadiusPx: Float,
    val isLeftFlush: Boolean,
    val isRightFlush: Boolean,
    val bgColor: Int,
    val textColor: Int,
    val displayText: String?,
    val isLongPressMode: Boolean,
    val longPressItems: List<String>,
    val selectedLongPressIndex: Int,
    val bodyWidth: Float,
    val textStartX: Float,
    val keyLabelTypeface: Typeface,
    val shadowRadiusPx: Float,
    val textSizePx: Float,
    val selectedFontSizePx: Float,
    val normalFontSizePx: Float,
    val selectedBgRadiusPx: Float,
    val longPressIconBitmaps: List<Bitmap> = emptyList(),
    val accentArgb: Int = 0xFF8F73E2.toInt(),
    val gapPx: Float = 0f,
    /** 长按胶囊首尾横向呼吸留白（像素）；普通单键按压浮标为 0。 */
    val capsulePadPx: Float = 0f,
    /** 动画中的高亮位置（可在两项之间）；静止时等于 [selectedLongPressIndex]。 */
    val selectedPosition: Float = selectedLongPressIndex.toFloat(),
    /** 长按选项从按键气泡展开的进度：0 是按键上方的圆气泡，1 是完整的选项条。 */
    val reveal: Float = 1f,
    /** 整个气泡的透明度，出现和松手淡出用。 */
    val alpha: Float = 1f,
    val glassEnabled: Boolean = false,
    val liquidGlass: Boolean = false,
    val isDark: Boolean = false,
    val densityScale: Float = 1f,
)

/** 按压气泡抬起后的滞留时长：随抬起瞬间消失看不清键位提示（主流输入法约 50~80ms），取中值。 */
private const val PRESS_BUBBLE_RELEASE_DELAY_MS = 60L

/**
 * 各布局共享的气泡状态持有器。
 *
 * 封装"按压气泡抬起后短暂滞留"逻辑：抬起瞬间不清空状态，而是保留气泡内容与位置
 * [PRESS_BUBBLE_RELEASE_DELAY_MS] 毫秒再消失；期间任意新手势（新键按压/滑动/长按）
 * 会立即取消滞留并切换为新气泡，快速连打无延迟感。
 * 仅对按压气泡滞留——滑动选择与长按选择的气泡在松手时语义上已结束（候选已提交），立即消失。
 */
class SwipeBubbleController(
    private val scope: CoroutineScope,
    showPressBubble: Boolean = false,
) {
    private var pressBubbleEnabled = showPressBubble
    var state by mutableStateOf(SwipeState())
        private set
    var keyBounds by mutableStateOf(Rect(0f, 0f, 0f, 0f))
        private set
    private var releaseJob: Job? = null
    private var overlappingPress = false
    internal var onPreviewChanged: ((SwipeState, Rect) -> Unit)? = null
    /** 这次清空是按键气泡松手停留走完（可以淡出），不是拂动、关开关这类要立即清掉的。 */
    internal var clearedAfterRelease = false
        private set

    private fun publish(value: SwipeState, bounds: Rect = keyBounds) {
        if (state == value && keyBounds == bounds) return
        state = value
        keyBounds = bounds
        onPreviewChanged?.invoke(value, bounds)
    }

    fun dispose() {
        releaseJob?.cancel()
        releaseJob = null
        overlappingPress = false
    }

    fun setPressBubbleEnabled(enabled: Boolean) {
        if (pressBubbleEnabled == enabled) return
        pressBubbleEnabled = enabled
        if (!enabled && state.isPressed && !state.isLongPress && !state.isSwiping) {
            dispose()
            publish(SwipeState())
        }
    }

    fun update(newState: SwipeState, bounds: Rect) {
        val gestureActive = newState.isSwiping || newState.isPressed || newState.isLongPress
        // The old finger can lift while the next key is still held. Its release
        // must not move the preview back or start a timer for the new finger.
        if (!gestureActive && newState.keyFlick == null &&
            (releaseJob != null || (overlappingPress && keyBounds != bounds))) return
        // A vertical flick is rendered inside its key, including below the commit
        // threshold. Clear an existing tap bubble immediately instead of delaying it.
        if (newState.keyFlick != null) {
            dispose()
            publish(SwipeState())
            return
        }
        // 默认关闭时，普通按下/抬起不能让整个键盘重组或启动延迟协程。
        // 拂动/长按是选择反馈，仍需显示；退出这些反馈时只清一次状态。
        if (!pressBubbleEnabled && !newState.isSwiping && !newState.isLongPress) {
            dispose()
            if (state.isSwiping || state.isLongPress || state.isPressed) publish(SwipeState())
            return
        }
        if (newState.isPressed && state.isPressed && bounds != keyBounds && releaseJob == null)
            overlappingPress = true
        if (!gestureActive) overlappingPress = false
        releaseJob?.cancel()
        releaseJob = null
        val prev = state
        if (!gestureActive &&
            prev.isPressed && prev.pressedText != null &&
            !prev.isSwiping && !prev.isLongPress
        ) {
            releaseJob = scope.launch {
                delay(PRESS_BUBBLE_RELEASE_DELAY_MS)
                releaseJob = null
                clearedAfterRelease = true
                try { publish(SwipeState()) } finally { clearedAfterRelease = false }
            }
            return
        }
        publish(newState, bounds)
    }
}

@Composable
fun rememberSwipeBubbleController(): SwipeBubbleController {
    val scope = rememberCoroutineScope()
    val showPressBubble = LocalKeyboardInputPreferences.current.showPressBubble
    val controller = remember(scope) { SwipeBubbleController(scope, showPressBubble) }
    SideEffect { controller.setPressBubbleEnabled(showPressBubble) }
    DisposableEffect(controller) { onDispose { controller.dispose() } }
    return controller
}

@Composable
fun rememberSwipeBubbleDrawData(
    swipeState: SwipeState,
    keyBounds: Rect,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    accentColor: Color = Color(0xFF8F73E2),
    keyWidth: Float,
    keyboardWidth: Float,
    glassEnabled: Boolean = false,
    liquidGlass: Boolean = false,
    isDark: Boolean = keyTextColor.luminance() > 0.5f,
): BubbleDrawData? {
    val context = LocalContext.current
    val showPressBubble = LocalKeyboardInputPreferences.current.showPressBubble
    if (swipeState.keyFlick != null) return null
    if (!swipeState.isSwiping && !(showPressBubble && swipeState.isPressed) && !swipeState.isLongPress) return null

    val textColor = (if (swipeState.isDanger) Color.White else keyTextColor).toArgb()
    val longPressIconBitmaps = remember(swipeState.longPressDrawableIds, textColor) {
        swipeState.longPressDrawableIds.mapNotNull { id ->
            val drawable = context.resources.getDrawable(id, context.theme)?.mutate() ?: return@mapNotNull null
            drawable.setTint(textColor)
            val w = drawable.intrinsicWidth.coerceAtLeast(1)
            val h = drawable.intrinsicHeight.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val bmpCanvas = android.graphics.Canvas(bitmap)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(bmpCanvas)
            bitmap
        }
    }

    return measureSwipeBubble(swipeState, keyBounds, keyBackgroundColor, keyTextColor, accentColor,
        keyWidth, keyboardWidth, LocalDensity.current, bubbleReferenceHeightDp(), longPressIconBitmaps,
        glassEnabled = glassEnabled && !swipeState.isDanger,
        liquidGlass = liquidGlass && !swipeState.isDanger,
        isDark = isDark)
}

@Composable
internal fun bubbleReferenceHeightDp() =
    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 44f else 56f

internal fun measureSwipeBubble(swipeState: SwipeState, keyBounds: Rect, keyBackgroundColor: Color,
    keyTextColor: Color, accentColor: Color, keyWidth: Float, keyboardWidth: Float, density: Density,
    referenceHeightDp: Float, longPressIconBitmaps: List<Bitmap> = emptyList(),
    keyLabelTypeface: Typeface = AppFonts.keyLabelTypeface,
    glassEnabled: Boolean = false, liquidGlass: Boolean = false,
    isDark: Boolean = keyTextColor.luminance() > 0.5f): BubbleDrawData? {
    val isLongPressMode = swipeState.isLongPress && swipeState.longPressItems.isNotEmpty()
    val displayText = if (isLongPressMode) null
        else if (swipeState.isPressed) swipeState.pressedText
        else swipeState.swipeText
    if (!isLongPressMode && displayText.isNullOrEmpty()) return null

    val contentScale = adaptiveKeyContentScale(
        keyHeightDp = keyBounds.height / density.density,
        referenceHeightDp = referenceHeightDp,
    )
    val bubbleScale = adaptiveBubbleScale(contentScale)
    val bodyHeightPx = with(density) { BubbleBodyHeight.toPx() } * bubbleScale
    // 尖端完整覆盖按下的按键（与按键同高），宽体锚定按键顶部悬在上方（见 boxTop）。
    // 全部基于真实按键 bounds 计算，不再用 KeyHeight 估算值——
    // 键盘高度被调大时估算失准，宽体会下沉进按键被手指挡住。
    val pointerHeightPx = keyBounds.height
    val cornerRadiusPx = with(density) { BubbleCornerRadius.toPx() } * bubbleScale
    val screenMarginPx = with(density) { BubbleScreenMargin.toPx() }
    val keyWidthPx = keyWidth
    // Same look as the kana flick disc: a single choice is a round bubble, several form a capsule.
    val minBodyWidthPx = bodyHeightPx
    val shadowRadiusPx = with(density) { (if (isLongPressMode) 8.dp else 4.dp).toPx() } * bubbleScale

    val accentArgb = accentColor.toArgb()
    val bgColor = (if (swipeState.isDanger) {
        if (swipeState.isSwipeDown) Color(0xFF1A73E8) else Color(0xFFD93025)
    } else keyBackgroundColor).toArgb()
    val textColor = (if (swipeState.isDanger) Color.White else keyTextColor).toArgb()

    bubbleMeasurePaint.textSize = with(density) { 16.sp.toPx() } * bubbleScale

    // 文字菜单（两项以上、没有图标）和按键手势同一份：默认项那格对准按键，格子贴着字宽（11-24 长按方案）。
    val textMenu = isLongPressMode && swipeState.longPressItems.size > 1 && swipeState.longPressDrawableIds.isEmpty()
    val menuCells = if (textMenu) KeyboardKeyMetrics.longPressTextMenuCells(keyBounds.left, keyWidthPx,
        swipeState.longPressItems, swipeState.longPressAnchorIndex, keyboardWidth, screenMarginPx, density.density)
    else KeyboardKeyMetrics.longPressMenuCells(keyBounds.left, keyWidthPx, swipeState.longPressItems.size,
        swipeState.longPressDrawableIds.isNotEmpty(), keyboardWidth, screenMarginPx)
    val edgeClamp = if (isLongPressMode) screenMarginPx * 0.5f else screenMarginPx
    val capsulePadPx = if (isLongPressMode && swipeState.longPressItems.size > 1) {
        // 让首尾格中心尽量与胶囊两端半圆圆心（bodyHeightPx / 2）同心，同时在大菜单贴边时不溢出键盘可用宽度。
        val idealPad = maxOf(
            with(density) { 6.dp.toPx() } * bubbleScale,
            (bodyHeightPx - menuCells.cellWidth) / 2f,
        )
        if (keyboardWidth > 0f) {
            val maxPad = ((keyboardWidth - 2f * edgeClamp - menuCells.width) / 2f).coerceAtLeast(0f)
            minOf(idealPad, maxPad)
        } else idealPad
    } else if (isLongPressMode) {
        with(density) { 6.dp.toPx() } * bubbleScale
    } else 0f
    val bodyWidth = if (isLongPressMode && swipeState.longPressItems.size == 1 && swipeState.longPressDrawableIds.isEmpty()) {
        val singleCell = maxOf(
            bubbleMeasurePaint.measureText(swipeState.longPressItems.first()) + with(density) { 20.dp.toPx() } * bubbleScale,
            with(density) { 40.dp.toPx() } * bubbleScale,
        )
        maxOf(singleCell + capsulePadPx * 2f, minBodyWidthPx)
    } else if (isLongPressMode) {
        menuCells.width + capsulePadPx * 2f
    } else {
        maxOf(bubbleMeasurePaint.measureText(displayText!!) + with(density) { 20.dp.toPx() } * bubbleScale, minBodyWidthPx)
    }

    val textSizePx = with(density) { 16.sp.toPx() } * bubbleScale
    val selectedFontSizePx = with(density) { (if (isLongPressMode) 21.sp else 20.sp).toPx() } * bubbleScale
    val normalFontSizePx = with(density) { 16.sp.toPx() } * bubbleScale
    val selectedBgRadiusPx = with(density) { 6.dp.toPx() } * bubbleScale

    val pointerCenterX = keyBounds.left + keyBounds.width / 2f
    val bodyLeft = if (isLongPressMode && swipeState.longPressItems.size > 1) {
        (menuCells.left - capsulePadPx).coerceIn(
            edgeClamp,
            maxOf(edgeClamp, keyboardWidth - bodyWidth - edgeClamp),
        )
    } else (pointerCenterX - bodyWidth / 2f).coerceIn(
        screenMarginPx,
        maxOf(screenMarginPx, keyboardWidth - bodyWidth - screenMarginPx)
    )
    val pointerLeft = pointerCenterX - keyWidthPx / 2f
    val boxLeft = minOf(bodyLeft, pointerLeft)
    // 长按胶囊干脆悬停在按键上方，不再画脱离的小三角；普通单键按压浮标维持原间距。
    val gapPx = with(density) { (if (isLongPressMode) 8.dp else 6.dp).toPx() } * bubbleScale
    val boxTop = keyBounds.top - bodyHeightPx - gapPx
    val bodyLeftInBox = bodyLeft - boxLeft
    val pointerLeftInBox = pointerLeft - boxLeft
    val pathBodyLeft = bodyLeftInBox
    val pathBodyWidth = bodyWidth

    val paddingPx = with(density) { 10.dp.toPx() } * bubbleScale

    return BubbleDrawData(
        boxLeft = boxLeft,
        boxTop = boxTop,
        pathBodyLeft = pathBodyLeft,
        pathBodyWidth = pathBodyWidth,
        pointerLeftInBox = pointerLeftInBox,
        keyWidthPx = keyWidthPx,
        bodyHeightPx = bodyHeightPx,
        pointerHeightPx = pointerHeightPx + gapPx,
        cornerRadiusPx = cornerRadiusPx,
        isLeftFlush = false,
        isRightFlush = false,
        bgColor = bgColor,
        textColor = textColor,
        displayText = displayText,
        isLongPressMode = isLongPressMode,
        longPressItems = swipeState.longPressItems,
        selectedLongPressIndex = swipeState.selectedLongPressIndex,
        bodyWidth = bodyWidth,
        textStartX = bodyLeftInBox + paddingPx,
        keyLabelTypeface = keyLabelTypeface,
        shadowRadiusPx = shadowRadiusPx,
        textSizePx = textSizePx,
        selectedFontSizePx = selectedFontSizePx,
        normalFontSizePx = normalFontSizePx,
        selectedBgRadiusPx = selectedBgRadiusPx,
        longPressIconBitmaps = longPressIconBitmaps,
        accentArgb = accentArgb,
        gapPx = gapPx,
        capsulePadPx = capsulePadPx,
        glassEnabled = glassEnabled,
        liquidGlass = liquidGlass,
        isDark = isDark,
        densityScale = density.density,
    )
}

fun DrawScope.drawSwipeBubble(data: BubbleDrawData) {
    drawIntoCanvas { paintSwipeBubble(it.nativeCanvas, data) }
}

internal fun paintSwipeBubble(canvas: android.graphics.Canvas, data: BubbleDrawData) {
    val alpha = data.alpha.coerceIn(0f, 1f)
    if (alpha <= 0f) return
    canvas.withSave {
        canvas.translate(data.boxLeft, data.boxTop)

        // 选项按完整的条排，画出来的底板从按键上方的圆气泡横向长到整条（[BubbleDrawData.reveal]）。
        val fullLeft = data.pathBodyLeft
        val fullRight = fullLeft + data.pathBodyWidth
        val reveal = data.reveal.coerceIn(0f, 1f)
        val startWidth = minOf(data.bodyHeightPx, data.pathBodyWidth)
        val startCenter = bubbleRevealStartCenter(data.pointerLeftInBox + data.keyWidthPx / 2f, fullLeft, fullRight, startWidth)
        val bodyLeft = lerp(startCenter - startWidth / 2f, fullLeft, reveal)
        val bodyRight = lerp(startCenter + startWidth / 2f, fullRight, reveal)
        val radius = data.bodyHeightPx / 2f
        bubbleFillPaint.color = fade(data.bgColor, alpha)
        if (data.glassEnabled) {
            // 半透明玻璃不画底层实心阴影（否则阴影从半透明底板下透出来整块发灰），改为玻璃高光边与顶部微光。
            bubbleFillPaint.clearShadowLayer()
        } else if (data.isLongPressMode) {
            bubbleFillPaint.setShadowLayer(
                data.shadowRadiusPx * 0.75f,
                0f,
                data.shadowRadiusPx * 0.22f,
                fade(android.graphics.Color.argb(0x46, 0, 0, 0), alpha),
            )
        } else {
            bubbleFillPaint.setShadowLayer(data.shadowRadiusPx, 0f, 0f, fade(SHADOW_COLOR, alpha))
        }
        canvas.drawRoundRect(bodyLeft, 0f, bodyRight, data.bodyHeightPx, radius, radius, bubbleFillPaint)
        if (data.glassEnabled) {
            paintFloatingGlassRim(
                canvas = canvas,
                left = bodyLeft,
                top = 0f,
                right = bodyRight,
                bottom = data.bodyHeightPx,
                radius = radius,
                isDark = data.isDark,
                liquidGlass = data.liquidGlass,
                alpha = alpha,
                density = data.densityScale,
            )
        }

        // 长按胶囊依靠键盘压暗遮罩与正上方实心高亮圆对齐锚点，不再画脱离的小三角；仅普通单键按压浮标保留指向尖角。
        val keyTop = data.bodyHeightPx + data.gapPx
        if (!data.isLongPressMode && data.pointerHeightPx > data.gapPx + 1f) {
            val keyCenter = data.pointerLeftInBox + data.keyWidthPx / 2f
            val halfBase = minOf(data.keyWidthPx, data.pointerHeightPx - data.gapPx) * 0.16f
            val depth = halfBase * 1.06f
            bubblePath.rewind()
            bubblePath.moveTo(keyCenter - halfBase, keyTop)
            bubblePath.lineTo(keyCenter, keyTop + depth)
            bubblePath.lineTo(keyCenter + halfBase, keyTop)
            bubblePath.close()
            bubbleBgPaint.color = fade(withAlpha(data.accentArgb, 0x99), alpha)
            canvas.drawPath(bubblePath, bubbleBgPaint)
        }

        if (data.isLongPressMode) {
            canvas.save()
            canvas.clipRect(bodyLeft, 0f, bodyRight, data.bodyHeightPx)
            val pad = data.capsulePadPx
            val innerWidth = (data.pathBodyWidth - pad * 2f).coerceAtLeast(1f)
            val cellWidth = innerWidth / data.longPressItems.size
            // 展开过半才显出选项，免得字挤在窄条里。
            val itemsAlpha = alpha * ((reveal - 0.30f) / 0.70f).coerceIn(0f, 1f)
            val position = data.selectedPosition.coerceIn(0f, (data.longPressItems.size - 1).toFloat())
            // 下滑离开选择区（[KeyGestureActions.longPressCancelBelow]）：一项都不高亮，松手不输入。
            val noneSelected = data.selectedLongPressIndex < 0

            // Gboard 式实心主题强调色大圆（与胶囊端帽同心留约 6dp 呼吸边），随手指横滑平滑位移。
            val discArgb = withAlpha(data.accentArgb, 0xFF)
            val discRadius = minOf(data.bodyHeightPx * 0.38f, cellWidth * 0.55f)
            bubbleBgPaint.color = fade(discArgb, if (noneSelected) 0f else itemsAlpha)
            if (!noneSelected) canvas.drawCircle(
                fullLeft + pad + (position + 0.5f) * cellWidth,
                data.bodyHeightPx / 2f,
                discRadius,
                bubbleBgPaint,
            )

            val onAccentArgb = contrastOnAccent(discArgb)
            val restingTextArgb = withAlpha(data.textColor, 0xE6)

            data.longPressItems.forEachIndexed { index, item ->
                val itemLeft = fullLeft + pad + index * cellWidth
                // 1 = 高亮正停在这一项，0 = 离开一格以上；颜色、字号与字重跟随实心高亮圆连续插值。
                val emphasis = if (noneSelected) 0f else (1f - kotlin.math.abs(position - index)).coerceIn(0f, 1f)
                if (data.longPressIconBitmaps.isNotEmpty() && index < data.longPressIconBitmaps.size) {
                    val icon = data.longPressIconBitmaps[index]
                    val iconSize = data.bodyHeightPx * 0.44f
                    val iconLeft = itemLeft + (cellWidth - iconSize) / 2f
                    val iconTop = (data.bodyHeightPx - iconSize) / 2f
                    bubbleIconPaint.alpha = (itemsAlpha * 255f).toInt().coerceIn(0, 255)
                    bubbleIconPaint.colorFilter = android.graphics.PorterDuffColorFilter(
                        blendArgb(restingTextArgb, onAccentArgb, emphasis),
                        android.graphics.PorterDuff.Mode.SRC_IN,
                    )
                    canvas.drawBitmap(
                        icon, null,
                        android.graphics.RectF(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize),
                        bubbleIconPaint
                    )
                    bubbleIconPaint.colorFilter = null
                } else {
                    val superscriptScale = if (item.length == 1 && item[0] in SUPERSCRIPT_DIGITS) 1.26f else 1f
                    bubbleLabelPaint.color = fade(blendArgb(restingTextArgb, onAccentArgb, emphasis), itemsAlpha)
                    bubbleLabelPaint.textSize = lerp(data.normalFontSizePx, data.selectedFontSizePx, emphasis) * superscriptScale
                    bubbleLabelPaint.textAlign = Paint.Align.CENTER
                    bubbleLabelPaint.isFakeBoldText = emphasis >= 0.45f
                    bubbleLabelPaint.typeface = data.keyLabelTypeface
                    val textY = data.bodyHeightPx / 2f - (bubbleLabelPaint.fontMetrics.ascent + bubbleLabelPaint.fontMetrics.descent) / 2f
                    canvas.drawText(item, itemLeft + cellWidth / 2f, textY, bubbleLabelPaint)
                }
            }
            canvas.restore()
        } else if (data.displayText != null) {
            canvas.save()
            canvas.clipRect(bodyLeft, 0f, bodyRight, data.bodyHeightPx)
            bubbleTextPaint.color = fade(data.textColor, alpha)
            bubbleTextPaint.textSize = data.selectedFontSizePx
            bubbleTextPaint.textAlign = Paint.Align.CENTER
            bubbleTextPaint.typeface = data.keyLabelTypeface
            bubbleTextPaint.isFakeBoldText = true
            val textCenterX = fullLeft + data.pathBodyWidth / 2f
            val textY = data.bodyHeightPx / 2f - (bubbleTextPaint.fontMetrics.ascent + bubbleTextPaint.fontMetrics.descent) / 2f
            canvas.drawText(data.displayText, textCenterX, textY, bubbleTextPaint)
            canvas.restore()
        }
    }
}

/**
 * 气泡展开起点（按键上方的圆气泡）的中心，夹在整条 [fullLeft]..[fullRight] 里。
 * 单个字的按键气泡、滑动符号气泡本身就是圆的，起点宽度等于整条，两头算出来理论上相等；
 * 但 fullLeft 不是 0 时（最左边的 Q 键气泡被挪进屏幕边距，或按键比气泡宽）浮点舍入会让右界比左界小一点点，
 * coerceIn 遇到这种空区间直接抛异常，画气泡时整个输入法闪退（11-11 荣耀 WIN 用户按 Q 闪退）。右界不小于左界。
 */
internal fun bubbleRevealStartCenter(pointerCenter: Float, fullLeft: Float, fullRight: Float, startWidth: Float): Float {
    val lowest = fullLeft + startWidth / 2f
    val highest = fullRight - startWidth / 2f
    return pointerCenter.coerceIn(lowest, maxOf(lowest, highest))
}

private fun lerp(start: Float, stop: Float, fraction: Float) = if (fraction >= 1f) stop else start + (stop - start) * fraction

/** 按 [alpha] 再乘一次透明度；alpha 为 1 时原样返回，静止时画法与以前完全相同。 */
private fun fade(argb: Int, alpha: Float): Int =
    if (alpha >= 1f) argb else withAlpha(argb, ((argb ushr 24) * alpha).toInt().coerceIn(0, 255))

private fun withAlpha(argb: Int, alpha: Int): Int = (argb and 0x00FFFFFF) or (alpha shl 24)

private const val SUPERSCRIPT_DIGITS = "⁰¹²³⁴⁵⁶⁷⁸⁹"

/** 实心强调色圆盘上的高对比文字颜色：按 WCAG 线性相对亮度判定，中饱和蓝/青/紫圆盘配纯白字，高明度浅圆盘配深黑字。 */
internal fun contrastOnAccent(accentArgb: Int): Int {
    val lum = androidx.core.graphics.ColorUtils.calculateLuminance(accentArgb)
    return if (lum > 0.48) 0xFF0F141A.toInt() else 0xFFFFFFFF.toInt()
}

private fun blendArgb(from: Int, to: Int, t: Float): Int {
    val f = t.coerceIn(0f, 1f)
    if (f <= 0f) return from
    if (f >= 1f) return to
    val a = (android.graphics.Color.alpha(from) + (android.graphics.Color.alpha(to) - android.graphics.Color.alpha(from)) * f).toInt()
    val r = (android.graphics.Color.red(from) + (android.graphics.Color.red(to) - android.graphics.Color.red(from)) * f).toInt()
    val g = (android.graphics.Color.green(from) + (android.graphics.Color.green(to) - android.graphics.Color.green(from)) * f).toInt()
    val b = (android.graphics.Color.blue(from) + (android.graphics.Color.blue(to) - android.graphics.Color.blue(from)) * f).toInt()
    return android.graphics.Color.argb(a, r, g, b)
}
