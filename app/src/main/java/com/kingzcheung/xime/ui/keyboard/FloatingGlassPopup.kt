package com.kingzcheung.xime.ui.keyboard

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.service.ImeGlassBlurWindow
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.ui.theme.SamsungWindowBlur
import kotlin.math.roundToInt

/**
 * 实时跨窗口模糊是否可用（Android 12+ 原生窗口模糊或 One UI 实时窗口模糊，省电模式停用时为 false）。
 */
@Composable
internal fun rememberFloatingGlassBlurAvailable(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        AndroidPlatform.windowBlur && runCatching {
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true ||
                SamsungWindowBlur.usableFor(context)
        }.getOrDefault(false)
    }
}

/**
 * 悬在键盘上方的浮窗（长按语言列表、长按符号选择胶囊、滑动符号浮标、Ctrl 快捷键胶囊、方向盘）背后的实时窗口模糊。
 * 必须在对应的 [androidx.compose.ui.window.Popup] 之前进入组合，使同一 `TYPE_APPLICATION_PANEL` 层级中模糊窗始终位于键盘之上、浮窗内容之下。
 */
@Composable
internal fun PopupGlassBlur(
    role: String,
    boundsInWindow: () -> Rect?,
    blurRadiusDp: Float,
    cornerRadiusPx: Float,
    opacity: () -> Float = { 1f },
) {
    val view = LocalView.current
    val rootView = view.rootView
    val context = LocalContext.current
    val radiusPx = (blurRadiusDp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    val blur = remember(view, rootView, role) {
        ImeGlassBlurWindow(
            context = context,
            role = role,
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            anchorOrigin = {
                if (!view.isAttachedToWindow) null else {
                    val loc = IntArray(2)
                    view.getLocationInWindow(loc)
                    IntOffset(loc[0], loc[1])
                }
            },
        ) { rootView }
    }
    fun place(area: Rect?, alpha: Float) {
        val clampedAlpha = alpha.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        val loc = IntArray(2)
        val attached = view.isAttachedToWindow
        if (attached) view.getLocationInWindow(loc)
        val validRect = area?.takeUnless { it.isEmpty }
        val measuredAt = if (attached && validRect != null) IntOffset(loc[0], loc[1]) else null
        blur.setOpacity(clampedAlpha)
        blur.configure(true, radiusPx, cornerRadiusPx)
        blur.setRegion(validRect, measuredAt)
    }
    DisposableEffect(blur) {
        place(boundsInWindow(), opacity())
        blur.setVisible(true)
        onDispose { blur.dispose() }
    }
    SideEffect {
        place(boundsInWindow(), opacity())
    }
    val currentBounds = rememberUpdatedState(boundsInWindow)
    val currentOpacity = rememberUpdatedState(opacity)
    LaunchedEffect(blur) {
        snapshotFlow { currentBounds.value() to currentOpacity.value() }
            .collect { (rect, alpha) -> place(rect, alpha) }
    }
}

/**
 * 悬浮玻璃胶囊/浮标（长按输入符号、滑动角标浮标、按压气泡、表情肤色长按、Ctrl 快捷键提示、方向盘）的半透明玻璃底色。
 * - 跟随用户的「背景不透明度」与「按键不透明度」滑条变化；
 * - 有实时模糊（[blurBehind] = true）时在保证纯白/纯黑双极端背景可读对比度的前提下保持通透毛玻璃质感（默认 70%/30% 下约 54%~58%）；
 * - 无独立模糊子窗的同窗叠加层（如表情面板内肤色条、窗口内 PressBubbleLayer 或关闭系统模糊时）仍保持半透明磨砂质感（约 72%~84%），不再退化为 100% 死白/死灰实心块。
 */
internal fun resolveFloatingGlassCapsuleSurface(
    keyBackground: Color,
    boardSurface: Color?,
    textColor: Color,
    isDark: Boolean,
    glass: FrostedGlassConfig,
    blurBehind: Boolean,
    minContrast: Float = 4.2f,
): Color {
    if (!glass.enabled) {
        return resolveLongPressCapsuleSurface(keyBackground, boardSurface, isDark)
    }
    val norm = glass.normalized()
    val basePanel = (boardSurface ?: keyBackground).copy(alpha = 1f)
    val tint = if (isDark) {
        lerp(basePanel, Color(0xFF262B35), 0.34f)
    } else {
        lerp(basePanel, Color.White, 0.68f)
    }
    val sliderAlpha = (0.45f * norm.backgroundOpacity + 0.55f * norm.keyOpacity).coerceIn(0.24f, 0.92f)
    if (!blurBehind) {
        val fallbackAlpha = sliderAlpha.coerceIn(0.70f, 0.88f)
        return raiseGlassAlphaForContrast(tint, textColor, fallbackAlpha, minContrast.coerceAtMost(4.5f), maxAlpha = 1f)
    }
    return raiseGlassAlphaForContrast(tint, textColor, sliderAlpha, minContrast, maxAlpha = 1f)
}

internal fun raiseGlassAlphaForContrast(
    tint: Color,
    textColor: Color,
    desiredAlpha: Float,
    targetContrast: Float,
    maxAlpha: Float = 1f,
): Color {
    val cleanTint = tint.copy(alpha = 1f)
    val cleanText = textColor.copy(alpha = 1f)
    val topAlpha = maxAlpha.coerceIn(0.18f, 1f)
    val start = desiredAlpha.coerceAtLeast(0.18f).coerceAtMost(topAlpha)
    fun worstContrast(alpha: Float): Float {
        val sample = cleanTint.copy(alpha = alpha)
        val overWhite = textContrast(cleanText, sample.compositeOver(Color.White))
        val overBlack = textContrast(cleanText, sample.compositeOver(Color.Black))
        return minOf(overWhite, overBlack)
    }
    if (worstContrast(start) >= targetContrast) return cleanTint.copy(alpha = start)
    val steps = 24
    for (i in 1..steps) {
        val candidate = start + (maxAlpha - start) * (i / steps.toFloat())
        if (worstContrast(candidate) >= targetContrast) {
            return cleanTint.copy(alpha = candidate)
        }
    }
    return cleanTint.copy(alpha = maxAlpha)
}

private val glassSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
private val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
private val glassOuterContourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
private val glassClipPath = Path()
private val glassRectF = RectF()

/**
 * 为原生 Canvas 绘制的悬浮胶囊/圆气泡（[paintSwipeBubble]、表情肤色胶囊、[paintCtrlShortcutBubble]）叠加上半高光与玻璃边缘：
 * - 液态玻璃（[liquidGlass] = true）：左上受光亮边 + 右下折射回光的 135° 定向高光边；
 * - 普通玻璃（[liquidGlass] = false）：清透均匀磨砂细亮边。
 */
internal fun paintFloatingGlassRim(
    canvas: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float,
    isDark: Boolean,
    liquidGlass: Boolean,
    alpha: Float,
    density: Float,
) {
    val a = alpha.coerceIn(0f, 1f)
    val w = right - left
    val h = bottom - top
    if (a <= 0.004f || w <= 2f || h <= 2f) return
    val d = density.coerceAtLeast(1f)
    val clampedR = radius.coerceAtLeast(0f).coerceAtMost(minOf(w, h) / 2f)

    // 1. 顶部柔和玻璃曲率微光（裁剪在胶囊内，不改变下半底色对比度）
    val sheenTopAlpha = ((if (isDark) 0.09f else 0.22f) * a * 255f).roundToInt().coerceIn(0, 255)
    if (sheenTopAlpha > 1) {
        glassRectF.set(left, top, right, bottom)
        glassClipPath.rewind()
        glassClipPath.addRoundRect(glassRectF, clampedR, clampedR, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(glassClipPath)
        glassSheenPaint.shader = LinearGradient(
            left, top, left, top + h * 0.52f,
            android.graphics.Color.argb(sheenTopAlpha, 255, 255, 255),
            android.graphics.Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(left, top, right, top + h * 0.55f, glassSheenPaint)
        glassSheenPaint.shader = null
        canvas.restore()
    }

    // 2. 浅色玻璃外缘极细暗廓线：白色玻璃悬在纯白应用页面上方时依然边界分明
    if (!isDark) {
        val contourW = (0.55f * d).coerceAtLeast(0.8f)
        val contourA = (0.10f * a * 255f).roundToInt().coerceIn(0, 255)
        if (contourA > 1) {
            glassOuterContourPaint.strokeWidth = contourW
            glassOuterContourPaint.color = android.graphics.Color.argb(contourA, 15, 23, 42)
            val half = contourW * 0.5f
            glassRectF.set(left + half, top + half, right - half, bottom - half)
            val r = (clampedR - half).coerceAtLeast(0f)
            canvas.drawRoundRect(glassRectF, r, r, glassOuterContourPaint)
        }
    }

    // 3. 玻璃内亮边（液态玻璃 135° 定向高光 + 回光 / 普通玻璃均匀磨砂边）
    val strokeW = ((if (liquidGlass) 1.15f else 0.9f) * d).coerceAtLeast(1f)
    val inset = strokeW * 0.5f + (if (!isDark) 0.45f * d else 0f)
    if (w <= inset * 2f || h <= inset * 2f) return
    glassRectF.set(left + inset, top + inset, right - inset, bottom - inset)
    val rimR = (clampedR - inset).coerceAtLeast(0f)
    glassRimPaint.strokeWidth = strokeW
    if (liquidGlass) {
        fun whiteA(frac: Float) = android.graphics.Color.argb((frac * a * 255f).roundToInt().coerceIn(0, 255), 255, 255, 255)
        val c0 = whiteA(if (isDark) 0.62f else 0.90f)
        val c1 = whiteA(if (isDark) 0.16f else 0.30f)
        val c2 = whiteA(if (isDark) 0.08f else 0.16f)
        val c3 = whiteA(if (isDark) 0.36f else 0.58f)
        glassRimPaint.shader = LinearGradient(
            left, top, right, bottom,
            intArrayOf(c0, c1, c2, c3),
            floatArrayOf(0f, 0.36f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(glassRectF, rimR, rimR, glassRimPaint)
        glassRimPaint.shader = null
    } else {
        val rimA = ((if (isDark) 0.24f else 0.70f) * a * 255f).roundToInt().coerceIn(0, 255)
        glassRimPaint.shader = null
        glassRimPaint.color = android.graphics.Color.argb(rimA, 255, 255, 255)
        canvas.drawRoundRect(glassRectF, rimR, rimR, glassRimPaint)
    }
}
