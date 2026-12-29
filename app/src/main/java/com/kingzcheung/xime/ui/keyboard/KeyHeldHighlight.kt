package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette

/** A stationary tint survives the short press animation without an animation clock. */
@Composable
internal fun Modifier.keyHeldHighlight(held: Boolean): Modifier {
    val accent = LocalKeyboardPalette.current?.accent ?: MaterialTheme.colorScheme.primary
    val radius = LocalKeyCornerRadius.current
    if (!held) return this
    return drawBehind { drawHeldHighlight(accent, radius) }
}

private fun DrawScope.drawHeldHighlight(accent: Color, radius: Dp) {
    drawRoundRect(accent.copy(alpha = 0.18f), cornerRadius = CornerRadius(radius.toPx()))
    val stroke = 1.dp.toPx()
    drawRoundRect(accent.copy(alpha = 0.8f),
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f)),
        cornerRadius = CornerRadius((radius.toPx() - stroke / 2f).coerceAtLeast(0f)),
        style = Stroke(stroke))
}

/** 普通点按只改变键面颜色和边框。直到绘制才读按压状态，不让按下和松开各重组一次键帽和手势。 */
@Composable
internal fun Modifier.pressableKeyFill(
    background: Color,
    foreground: Color,
    highlighted: Boolean,
    directFill: Boolean = false,
    alwaysHighlight: (() -> Boolean)? = null,
    held: () -> Boolean,
): Modifier {
    val preferences = LocalKeyboardInputPreferences.current
    val glass = preferences.frostedGlass
    val normal = if (directFill) background else {
        val opacity = glassFunctionKeyScale(background)
        val depth = glassFunctionKeyDepth(background)
        frostedKeyColor(background, foreground, glass,
            legacyStateColor = if (highlighted) background.copy(alpha = 0.8f) else background,
            highlighted = highlighted, opacityScale = opacity, functionDepth = depth)
    }
    val accent = LocalKeyboardPalette.current?.accent ?: MaterialTheme.colorScheme.primary
    val radius = LocalKeyCornerRadius.current
    if (!preferences.keyHighlightEnabled) {
        if (alwaysHighlight == null) return this.background(normal)
        return drawBehind {
            drawRect(normal)
            if (alwaysHighlight()) drawHeldHighlight(accent, radius)
        }
    }
    val down = if (directFill) lerp(background, foreground.copy(alpha = background.alpha), PRESSED_KEY_TINT) else {
        val opacity = glassFunctionKeyScale(background)
        val depth = glassFunctionKeyDepth(background)
        frostedKeyColor(background, foreground, glass, pressed = true,
            highlighted = highlighted, opacityScale = opacity, functionDepth = depth)
    }
    return drawBehind {
        if (held() || alwaysHighlight?.invoke() == true) {
            drawRect(down)
            drawHeldHighlight(accent, radius)
        } else drawRect(normal)
    }
}
