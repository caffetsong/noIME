package com.kingzcheung.xime.ui.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.core.graphics.withSave
import com.kingzcheung.xime.keyboard.CtrlShortcuts
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.ui.theme.CyMotion
import com.kingzcheung.xime.ui.theme.LiquidGlass
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val ctrlBubbleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val ctrlBubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
private val ctrlBubblePillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val ctrlBubbleActionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val ctrlBubbleComboPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val ctrlBubbleMeasurePaint = Paint(Paint.ANTI_ALIAS_FLAG)

internal data class CtrlBubbleDrawData(
    val boxLeft: Float,
    val boxTop: Float,
    val bodyWidthPx: Float,
    val bodyHeightPx: Float,
    val insetPx: Float,
    val pillWidthPx: Float,
    val innerGapPx: Float,
    val shadowRadiusPx: Float,
    val strokeWidthPx: Float,
    val surfaceArgb: Int,
    val borderArgb: Int,
    val accentArgb: Int,
    val onAccentArgb: Int,
    val secondaryTextArgb: Int,
    val actionText: String?,
    val comboText: String,
    val actionFontSizePx: Float,
    val comboFontSizePx: Float,
    val keyLabelTypeface: Typeface,
    val alpha: Float = 1f,
    val scale: Float = 1f,
    val glassEnabled: Boolean = false,
    val liquidGlass: Boolean = false,
    val isDark: Boolean = false,
    val densityScale: Float = 1f,
) {
    val accessibilityLabel: String
        get() = if (actionText != null) "$actionText $comboText" else comboText
}

internal fun measureCtrlShortcutBubble(
    preview: CtrlShortcuts.ShortcutPreview,
    localKeyBounds: Rect,
    surfaceColor: Color,
    keyTextColor: Color,
    accentColor: Color,
    isDark: Boolean,
    keyboardWidth: Float,
    density: Density,
    referenceHeightDp: Float,
    keyLabelTypeface: Typeface = AppFonts.keyLabelTypeface,
    glassEnabled: Boolean = false,
    liquidGlass: Boolean = false,
): CtrlBubbleDrawData {
    val contentScale = adaptiveKeyContentScale(
        keyHeightDp = (localKeyBounds.height / density.density).coerceAtLeast(24f),
        referenceHeightDp = referenceHeightDp,
    )
    val bubbleScale = adaptiveBubbleScale(contentScale).coerceAtMost(1.04f)
    val bodyHeightPx = with(density) { 44.dp.toPx() } * bubbleScale
    val gapPx = with(density) { 8.dp.toPx() } * bubbleScale
    val shadowRadiusPx = with(density) { 8.dp.toPx() } * bubbleScale
    val strokeWidthPx = with(density) { 1.dp.toPx() }.coerceAtLeast(1f)
    val edgeClamp = with(density) { KeyboardKeyMetrics.LongPressMenuMargin.toPx() } * 0.5f

    // 与长按胶囊同心：外胶囊 44dp、内强调色圆丸高 34dp（留 5dp 同心呼吸边），紧凑利落不遮挡过多键帽。
    val insetPx = bodyHeightPx * 0.115f
    val pillHeightPx = bodyHeightPx - insetPx * 2f

    val actionFontSizePx = with(density) { 16.sp.toPx() } * bubbleScale
    val comboFontSizePx = with(density) { (if (preview.action != null) 12.5f else 15.5f).sp.toPx() } * bubbleScale
    val innerGapPx = with(density) { 8.dp.toPx() } * bubbleScale

    val pillWidthPx: Float
    val bodyWidthPx: Float
    if (preview.action != null) {
        ctrlBubbleMeasurePaint.typeface = Typeface.DEFAULT
        ctrlBubbleMeasurePaint.isFakeBoldText = true
        ctrlBubbleMeasurePaint.textSize = actionFontSizePx
        val actionW = ctrlBubbleMeasurePaint.measureText(preview.action)
        val pillPadX = with(density) { 12.dp.toPx() } * bubbleScale
        pillWidthPx = maxOf(actionW + pillPadX * 2f, pillHeightPx)

        ctrlBubbleMeasurePaint.typeface = keyLabelTypeface
        ctrlBubbleMeasurePaint.isFakeBoldText = false
        ctrlBubbleMeasurePaint.textSize = comboFontSizePx
        val comboW = ctrlBubbleMeasurePaint.measureText(preview.combo)
        val rightPadPx = with(density) { 13.dp.toPx() } * bubbleScale
        bodyWidthPx = insetPx + pillWidthPx + innerGapPx + comboW + rightPadPx
    } else {
        ctrlBubbleMeasurePaint.typeface = keyLabelTypeface
        ctrlBubbleMeasurePaint.isFakeBoldText = true
        ctrlBubbleMeasurePaint.textSize = comboFontSizePx
        val comboW = ctrlBubbleMeasurePaint.measureText(preview.combo)
        val pillPadX = with(density) { 14.dp.toPx() } * bubbleScale
        pillWidthPx = maxOf(comboW + pillPadX * 2f, pillHeightPx)
        bodyWidthPx = insetPx * 2f + pillWidthPx
    }

    val safeKeyboardWidth = keyboardWidth.takeIf { it > 0f } ?: (localKeyBounds.right + edgeClamp)
    val maxLeft = maxOf(edgeClamp, safeKeyboardWidth - bodyWidthPx - edgeClamp)
    val boxLeft = (localKeyBounds.center.x - bodyWidthPx / 2f).coerceAtLeast(edgeClamp).coerceAtMost(maxLeft)
    val boxTop = localKeyBounds.top - bodyHeightPx - gapPx

    val accentArgb = accentColor.toArgb()
    val onAccentArgb = contrastOnAccent(accentArgb)
    val surfaceArgb = surfaceColor.toArgb()
    val borderArgb = if (isDark) android.graphics.Color.argb(0x22, 0xFF, 0xFF, 0xFF)
        else android.graphics.Color.argb(0x16, 0x00, 0x00, 0x00)
    val secondaryTextArgb = ((keyTextColor.toArgb() and 0x00FFFFFF) or (0xCC shl 24))

    return CtrlBubbleDrawData(
        boxLeft = boxLeft,
        boxTop = boxTop,
        bodyWidthPx = bodyWidthPx,
        bodyHeightPx = bodyHeightPx,
        insetPx = insetPx,
        pillWidthPx = pillWidthPx,
        innerGapPx = innerGapPx,
        shadowRadiusPx = shadowRadiusPx,
        strokeWidthPx = strokeWidthPx,
        surfaceArgb = surfaceArgb,
        borderArgb = borderArgb,
        accentArgb = accentArgb,
        onAccentArgb = onAccentArgb,
        secondaryTextArgb = secondaryTextArgb,
        actionText = preview.action,
        comboText = preview.combo,
        actionFontSizePx = actionFontSizePx,
        comboFontSizePx = comboFontSizePx,
        keyLabelTypeface = keyLabelTypeface,
        glassEnabled = glassEnabled,
        liquidGlass = liquidGlass,
        isDark = isDark,
        densityScale = density.density,
    )
}

internal fun paintCtrlShortcutBubble(canvas: Canvas, data: CtrlBubbleDrawData) {
    val alpha = data.alpha.coerceIn(0f, 1f)
    if (alpha <= 0f) return
    val scale = data.scale.coerceIn(0.75f, 1.05f)

    fun fade(argb: Int): Int =
        if (alpha >= 1f) argb
        else (argb and 0x00FFFFFF) or ((((argb ushr 24) * alpha).toInt().coerceIn(0, 255)) shl 24)

    canvas.withSave {
        canvas.translate(data.boxLeft, data.boxTop)
        if (scale != 1f) {
            canvas.scale(scale, scale, data.bodyWidthPx / 2f, data.bodyHeightPx)
        }

        val radius = data.bodyHeightPx / 2f
        ctrlBubbleFillPaint.color = fade(data.surfaceArgb)
        if (data.glassEnabled) {
            ctrlBubbleFillPaint.clearShadowLayer()
        } else {
            ctrlBubbleFillPaint.setShadowLayer(
                data.shadowRadiusPx * 0.75f,
                0f,
                data.shadowRadiusPx * 0.22f,
                fade(android.graphics.Color.argb(0x46, 0, 0, 0)),
            )
        }
        canvas.drawRoundRect(0f, 0f, data.bodyWidthPx, data.bodyHeightPx, radius, radius, ctrlBubbleFillPaint)

        if (data.glassEnabled) {
            paintFloatingGlassRim(
                canvas = canvas,
                left = 0f,
                top = 0f,
                right = data.bodyWidthPx,
                bottom = data.bodyHeightPx,
                radius = radius,
                isDark = data.isDark,
                liquidGlass = data.liquidGlass,
                alpha = alpha,
                density = data.densityScale,
            )
        } else {
            // 细描边：深色或浅色背景上悬在候选栏上方时也能清晰分层。
            val halfStroke = data.strokeWidthPx / 2f
            ctrlBubbleStrokePaint.strokeWidth = data.strokeWidthPx
            ctrlBubbleStrokePaint.color = fade(data.borderArgb)
            canvas.drawRoundRect(
                halfStroke, halfStroke,
                data.bodyWidthPx - halfStroke, data.bodyHeightPx - halfStroke,
                (radius - halfStroke).coerceAtLeast(0f), (radius - halfStroke).coerceAtLeast(0f),
                ctrlBubbleStrokePaint,
            )
        }

        // 实心主题强调色内圆丸（复刻长按气泡圆盘视觉语言）。
        val inset = data.insetPx
        val pillLeft = inset
        val pillRight = inset + data.pillWidthPx
        val pillTop = inset
        val pillBottom = data.bodyHeightPx - inset
        val pillRadius = (pillBottom - pillTop) / 2f
        ctrlBubblePillPaint.color = fade(data.accentArgb)
        canvas.drawRoundRect(pillLeft, pillTop, pillRight, pillBottom, pillRadius, pillRadius, ctrlBubblePillPaint)

        val centerY = data.bodyHeightPx / 2f
        if (data.actionText != null) {
            ctrlBubbleActionPaint.color = fade(data.onAccentArgb)
            ctrlBubbleActionPaint.textSize = data.actionFontSizePx
            ctrlBubbleActionPaint.textAlign = Paint.Align.CENTER
            ctrlBubbleActionPaint.typeface = Typeface.DEFAULT
            ctrlBubbleActionPaint.isFakeBoldText = true
            val actionY = centerY - (ctrlBubbleActionPaint.fontMetrics.ascent + ctrlBubbleActionPaint.fontMetrics.descent) / 2f
            canvas.drawText(data.actionText, (pillLeft + pillRight) / 2f, actionY, ctrlBubbleActionPaint)

            ctrlBubbleComboPaint.color = fade(data.secondaryTextArgb)
            ctrlBubbleComboPaint.textSize = data.comboFontSizePx
            ctrlBubbleComboPaint.textAlign = Paint.Align.LEFT
            ctrlBubbleComboPaint.typeface = data.keyLabelTypeface
            ctrlBubbleComboPaint.isFakeBoldText = false
            val comboY = centerY - (ctrlBubbleComboPaint.fontMetrics.ascent + ctrlBubbleComboPaint.fontMetrics.descent) / 2f
            canvas.drawText(data.comboText, pillRight + data.innerGapPx, comboY, ctrlBubbleComboPaint)
        } else {
            ctrlBubbleComboPaint.color = fade(data.onAccentArgb)
            ctrlBubbleComboPaint.textSize = data.comboFontSizePx
            ctrlBubbleComboPaint.textAlign = Paint.Align.CENTER
            ctrlBubbleComboPaint.typeface = data.keyLabelTypeface
            ctrlBubbleComboPaint.isFakeBoldText = true
            val comboY = centerY - (ctrlBubbleComboPaint.fontMetrics.ascent + ctrlBubbleComboPaint.fontMetrics.descent) / 2f
            canvas.drawText(data.comboText, (pillLeft + pillRight) / 2f, comboY, ctrlBubbleComboPaint)
        }
    }
}

/**
 * Ctrl 拖动悬停提示气泡：复用长按气泡的三层胶囊语言（抬升底板 + 主题强调色实心圆丸 + 独立不拦截浮窗），
 * 在手指所指目标键正上方实时显示即将触发的快捷键（如「剪切 Ctrl+X」「发送 Ctrl+↵」「Ctrl+D」）。
 * 覆盖 26 键、14 键、九键、日语十二键及悬浮旋转键盘，不受按键高亮或按压气泡开关影响。
 */
@Composable
internal fun CtrlShortcutBubbleOverlay(
    targets: ShiftSlideTargets,
    rootOrigin: () -> Offset,
    keyBackground: Color,
    keyText: Color,
    accent: Color,
    keyboardWidth: Float,
) {
    val activeTarget = targets.hovered?.takeIf { targets.ctrl && targets.drag != null && it.ctrl != null }
    val activeCtrl = activeTarget?.ctrl
    val view = LocalView.current
    LaunchedEffect(activeCtrl) {
        if (activeCtrl != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    val density = LocalDensity.current
    val context = LocalContext.current
    val referenceHeight = bubbleReferenceHeightDp()
    val palette = LocalKeyboardPalette.current
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val liquid = glass.enabled && LiquidGlass.enabled(context)
    val blurAvailable = rememberFloatingGlassBlurAvailable()
    val blurBehind = glass.enabled && glass.normalized().blurRadiusDp >= 1f && blurAvailable
    val isDark = keyText.luminance() > 0.5f

    val liveData = if (activeTarget != null && activeCtrl != null) {
        val origin = rootOrigin()
        val localBounds = Rect(
            left = activeTarget.bounds.left - origin.x,
            top = activeTarget.bounds.top - origin.y,
            right = activeTarget.bounds.right - origin.x,
            bottom = activeTarget.bounds.bottom - origin.y,
        )
        val rawSurface = if (keyBackground.alpha < 0.85f && palette != null) palette.function else keyBackground
        val surfaceBg = if (glass.enabled) {
            resolveFloatingGlassCapsuleSurface(rawSurface, palette?.background ?: palette?.surface, keyText, isDark, glass, blurBehind)
        } else {
            resolveLongPressCapsuleSurface(rawSurface, palette?.surface, isDark)
        }
        val rawAccent = when {
            palette != null -> palette.accent
            accent != Color.Unspecified -> accent
            else -> Color(0xFF8F73E2)
        }
        val highlightAccent = resolveLongPressAccentColor(rawAccent, surfaceBg.copy(alpha = 1f), isDark)
        measureCtrlShortcutBubble(
            preview = CtrlShortcuts.preview(activeCtrl),
            localKeyBounds = localBounds,
            surfaceColor = surfaceBg,
            keyTextColor = keyText,
            accentColor = highlightAccent,
            isDark = isDark,
            keyboardWidth = keyboardWidth.takeIf { it > 0f } ?: targets.keyboardBounds.width,
            density = density,
            referenceHeightDp = referenceHeight,
            glassEnabled = glass.enabled,
            liquidGlass = liquid,
        )
    } else null

    var retained by remember { mutableStateOf<CtrlBubbleDrawData?>(null) }
    var exitDone by remember { mutableStateOf(true) }
    val alphaAnim = remember { Animatable(0f) }
    val scaleAnim = remember { Animatable(0.92f) }
    if (liveData != null) retained = liveData

    LaunchedEffect(liveData != null) {
        if (liveData != null) {
            exitDone = false
            launch { alphaAnim.animateTo(1f, CyMotion.enter()) }
            scaleAnim.animateTo(1f, CyMotion.pop())
        } else if (!exitDone) {
            alphaAnim.animateTo(0f, CyMotion.exit(CyMotion.EXIT_FAST))
            repeat(CTRL_BUBBLE_CLEAR_FRAMES) { withFrameNanos { } }
            scaleAnim.snapTo(0.92f)
            retained = null
            exitDone = true
        }
    }

    val shown = liveData ?: retained?.takeIf { !exitDone } ?: return
    CtrlBubblePopup(
        data = shown,
        live = liveData != null,
        animate = { it.copy(alpha = alphaAnim.value, scale = scaleAnim.value) },
        glass = glass,
        blurBehind = blurBehind,
    )
}

private const val CTRL_BUBBLE_CLEAR_FRAMES = 3

@Composable
private fun CtrlBubblePopup(
    data: CtrlBubbleDrawData,
    live: Boolean,
    animate: (CtrlBubbleDrawData) -> CtrlBubbleDrawData,
    glass: FrostedGlassConfig = FrostedGlassConfig(),
    blurBehind: Boolean = false,
) {
    val density = LocalDensity.current
    val shadow = ceil(data.shadowRadiusPx)
    val width = ceil(data.bodyWidthPx + shadow * 2f).toInt().coerceAtLeast(1)
    val height = ceil(data.bodyHeightPx + shadow * 2f).toInt().coerceAtLeast(1)
    val rotation = LocalFloatingKeyboardRotation.current
    val currentData by rememberUpdatedState(data)
    val anchorView = LocalView.current
    val placement = remember(anchorView) { PopupWindowPlacement(anchorView) }
    val correction = PopupWindowCorrection.offsetFor(placement.origin)

    if (isFloatingRotated(rotation)) {
        val radians = Math.toRadians(rotation.toDouble())
        val c = cos(radians).toFloat()
        val s = sin(radians).toFloat()
        val xs = floatArrayOf(0f, width * c, width * c - height * s, -height * s)
        val ys = floatArrayOf(0f, width * s, width * s + height * c, height * c)
        val minX = xs.min()
        val minY = ys.min()
        val boxWidth = ceil(xs.max() - minX).toInt().coerceAtLeast(1)
        val boxHeight = ceil(ys.max() - minY).toInt().coerceAtLeast(1)
        val localX = data.boxLeft - shadow
        val localY = data.boxTop - shadow
        val offsetX = localX * c - localY * s + minX
        val offsetY = localX * s + localY * c + minY
        val provider = remember(offsetX, offsetY, correction) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset = placement.place(
                    IntOffset((anchorBounds.left + offsetX).roundToInt(), (anchorBounds.top + offsetY).roundToInt())
                )
            }
        }
        Popup(popupPositionProvider = provider, properties = DisplayOnlyPopupProperties) {
            VerifyPopupWindowPlacement(placement)
            Canvas(
                Modifier
                    .size(with(density) { boxWidth.toDp() }, with(density) { boxHeight.toDp() })
                    .then(if (live) Modifier.testTag("ctrl-shortcut-popup").semantics {
                        contentDescription = data.accessibilityLabel
                    } else Modifier)
            ) {
                withTransform({
                    translate(-minX, -minY)
                    rotate(rotation, Offset.Zero)
                }) {
                    drawIntoCanvas {
                        paintCtrlShortcutBubble(it.nativeCanvas, animate(data.copy(boxLeft = shadow, boxTop = shadow)))
                    }
                }
            }
        }
        return
    }

    var popupWindowOrigin by remember { mutableStateOf<IntOffset?>(null) }
    val currentAnimate by rememberUpdatedState(animate)
    val provider = remember(data.boxLeft, data.boxTop, shadow, correction) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val bubble = currentData
                val position = swipeBubbleWindowPosition(
                    anchorBounds, windowSize, popupContentSize,
                    bubble.boxLeft, bubble.boxTop, shadow,
                )
                popupWindowOrigin = position
                return placement.place(position)
            }
        }
    }
    if (blurBehind && data.glassEnabled) {
        PopupGlassBlur(
            role = "ctrl-shortcut",
            boundsInWindow = {
                val origin = popupWindowOrigin ?: return@PopupGlassBlur null
                val b = currentData
                android.graphics.Rect(
                    (origin.x + shadow).roundToInt(),
                    (origin.y + shadow).roundToInt(),
                    (origin.x + shadow + b.bodyWidthPx).roundToInt(),
                    (origin.y + shadow + b.bodyHeightPx).roundToInt(),
                )
            },
            blurRadiusDp = glass.normalized().blurRadiusDp,
            cornerRadiusPx = data.bodyHeightPx / 2f,
            opacity = { currentAnimate(currentData).alpha.coerceIn(0f, 1f) },
        )
    }
    Popup(popupPositionProvider = provider, properties = DisplayOnlyPopupProperties) {
        VerifyPopupWindowPlacement(placement)
        Canvas(
            Modifier
                .size(with(density) { width.toDp() }, with(density) { height.toDp() })
                .then(if (live) Modifier.testTag("ctrl-shortcut-popup").semantics {
                    contentDescription = data.accessibilityLabel
                } else Modifier)
        ) {
            drawIntoCanvas {
                paintCtrlShortcutBubble(it.nativeCanvas, animate(data.copy(boxLeft = shadow, boxTop = shadow)))
            }
        }
    }
}
