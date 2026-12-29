package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.viewmodel.ShiftMode

/** Shift state is persistent in every theme, independent of momentary press feedback. */
internal fun shiftKeyColors(
    background: Color,
    foreground: Color,
    accent: Color,
    panel: Color,
    config: FrostedGlassConfig,
    mode: ShiftMode,
    pressed: Boolean,
    legacyStateColor: Color,
    /** 玻璃下功能键更透（见 [glassFunctionKeyScale]）；Shift 开启时的状态色不受影响。 */
    opacityScale: Float = 1f,
    /** 白色玻璃功能键深一档（见 [glassFunctionKeyDepth]）。 */
    functionDepth: Float = 1f,
): KeyboardKeyColors {
    val ordinary = frostedKeyColor(background, foreground, config, legacyStateColor,
        pressed = pressed, highlighted = mode != ShiftMode.OFF,
        opacityScale = if (mode == ShiftMode.OFF) opacityScale else 1f,
        functionDepth = if (mode == ShiftMode.OFF) functionDepth else 1f)
    if (mode == ShiftMode.OFF) return KeyboardKeyColors(ordinary, foreground)

    val base = frostedKeyColor(background, foreground, config)
    val locked = mode == ShiftMode.CAPS
    val surfaceBase = base.compositeOver(panel.copy(alpha = 1f))
    fun contrastBetween(a: Color, b: Color): Float {
        val light = maxOf(a.luminance(), b.luminance())
        val dark = minOf(a.luminance(), b.luminance())
        return (light + .05f) / (dark + .05f)
    }
    // Imported/neutral themes can give the accent exactly the same color as the key.
    // Use a contrasting tint in that case; active Shift must not disappear.
    val stateAccent = if (contrastBetween(accent.copy(alpha = 1f), surfaceBase) >= 2f) accent
        else lerp(accent, if (surfaceBase.luminance() < .4f) Color.White else Color.Black, .65f)
    val tint = if (locked) .92f else .70f
    val opacityBoost = (if (locked) 0.35f else 0.18f) + if (pressed) 0.08f else 0f
    // Fully transparent keys stay transparent; the icon still signals the state.
    val fill = lerp(base, stateAccent, tint + if (pressed) .06f else 0f).copy(alpha = if (base.alpha == 0f) 0f
        else base.alpha + (1f - base.alpha) * opacityBoost)
    val surface = fill.compositeOver(panel.copy(alpha = 1f))
    fun contrast(color: Color): Float {
        val a = color.copy(alpha = 1f).luminance()
        val b = surface.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }
    val preferred = if (base.alpha == 0f) accent else foreground
    val icon = if (contrast(preferred) >= 3f) preferred.copy(alpha = 1f)
        else if (contrast(Color.Black) > contrast(Color.White)) Color.Black else Color.White
    return KeyboardKeyColors(fill, icon)
}

/**
 * 面板右列模式切换键（Emoji / 颜文字）的选中配色：
 * 未选中键与上下功能键（删除、回车）共用功能键底色，选中键直接以主题强调色实底配高对比反色字，
 * 避免纯黑/灰阶主题上 22% 淡灰底与功能键几乎同色、反显得未选中键更醒目；
 * 文字按 4.5:1 自动选高对比色，毛玻璃下保留透光并保证纯黑/纯白宿主页都清晰可读。
 */
internal fun activeModeKeyColors(
    functionBackground: Color,
    functionForeground: Color,
    accent: Color,
    panel: Color,
    config: FrostedGlassConfig,
): KeyboardKeyColors {
    val opaquePanel = panel.copy(alpha = 1f)
    val fnSurface = functionBackground.compositeOver(opaquePanel)
    fun contrast(a: Color, b: Color): Float {
        val la = a.copy(alpha = 1f).luminance()
        val lb = b.copy(alpha = 1f).luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }
    val rawAccent = accent.copy(alpha = 1f)
    val stateAccent = if (contrast(rawAccent, fnSurface) >= 2.2f) rawAccent
        else lerp(rawAccent, if (fnSurface.luminance() < .4f) Color.White else Color.Black, .65f)
    val solidFill = lerp(fnSurface, stateAccent, .92f).copy(alpha = 1f)
    val text = when {
        contrast(functionForeground, solidFill) >= 4.5f -> functionForeground.copy(alpha = 1f)
        contrast(Color.Black, solidFill) >= contrast(Color.White, solidFill) -> Color.Black
        else -> Color.White
    }
    if (!config.enabled) return KeyboardKeyColors(solidFill, text)
    val baseAlpha = MENU_ON_GLASS_ALPHA
    fun worstContrast(alpha: Float): Float = listOf(Color.Black, Color.White).minOf { backdrop ->
        contrast(text, solidFill.copy(alpha = alpha).compositeOver(backdrop))
    }
    val alpha = if (worstContrast(baseAlpha) >= 4.5f) baseAlpha else {
        (1..14).firstNotNullOfOrNull { step ->
            val candidate = (baseAlpha + (1f - baseAlpha) * step / 14f).coerceAtMost(1f)
            candidate.takeIf { worstContrast(it) >= 4.5f }
        } ?: 1f
    }
    return KeyboardKeyColors(solidFill.copy(alpha = alpha), text)
}
