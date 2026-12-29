package com.kingzcheung.xime.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 设计主题专用英文字体风格；普通主题为 null（沿用全局默认或用户自定义字体）。 */
enum class ThemeFontStyle(val assetFileName: String) {
    /** 圆润粗体（柔光·鼠尾草）。 */
    ROUNDED_BOLD("cyime_soft_sage.ttf"),
    /** 几何科技细体（几何·琥珀）。 */
    GEO_TECH("cyime_geo_amber.ttf"),
}

/** 按键投影风格。 */
enum class ThemeShadowStyle {
    /** 无阴影（几何·琥珀）。 */
    NONE,
    /** 传统单层利落底边投影。 */
    CRISP,
    /** 多层高斯近似柔和弥散投影 + 极细奶白顶光（柔光·鼠尾草 Soft UI）。 */
    SOFT_DIFFUSED,
}

/** 设计主题专用图标语言。 */
enum class ThemeIconStyle {
    /** 圆润粗线条轮廓图标（柔光·鼠尾草）。 */
    ROUNDED_THICK,
    /** 几何等宽细线条图标（几何·琥珀）。 */
    GEO_THIN,
}

/** 空格键独立造型。 */
enum class ThemeSpaceStyle {
    /** 柔光大型复合胶囊（柔光·鼠尾草）。 */
    SOFT_CAPSULE,
    /** 几何三点分割大胶囊（几何·琥珀）。 */
    GEO_CAPSULE,
}

/** 回车键独立造型。 */
enum class ThemeEnterStyle {
    /** 大圆角复合内凹胶囊（柔光·鼠尾草）。 */
    SOFT_COMPOUND,
    /** 高饱和度全圆头胶囊（几何·琥珀）。 */
    CAPSULE,
}

/**
 * 设计主题自带的完整视觉渲染参数。
 *
 * 普通配色主题的 [KeyboardColorScheme.look] 为 null，完全沿用全局默认渲染与用户设置；
 * 设计主题拥有独立的英文字体、中文字重、字母倍率、字距、按短边比例圆角、弥散投影、文字投影、
 * 键帽微色差、低对比度角标、空格/回车独立胶囊造型、候选胶囊及统一图标集。
 */
@Immutable
data class ThemeLook(
    /** 键帽固定圆角回退值（dp）；当 [cornerRadiusFraction] 未能测量短边时使用。 */
    val cornerRadius: Int? = null,
    /** 按键圆角占键帽短边的比例（如鼠尾草 0.38f，琥珀 0.30f）；null 时使用 [cornerRadius]。 */
    val cornerRadiusFraction: Float? = null,
    /** 键帽阴影总开关；null = 用 xime.yaml 的 keyboard.shadow.enabled。 */
    val shadow: Boolean? = null,
    /** 键帽阴影绘制风格。 */
    val shadowStyle: ThemeShadowStyle = ThemeShadowStyle.CRISP,
    /** 独立英文字体；null = 全局默认字体。 */
    val fontStyle: ThemeFontStyle? = null,
    /** 拉丁字母/主字字重；null = 常规字重。 */
    val keyLabelWeight: FontWeight? = null,
    /** 汉字标签与候选基础字重；null = 跟随 [keyLabelWeight] 或常规字重。 */
    val chineseLabelWeight: FontWeight? = null,
    /** 拉丁打字键字母字号放大倍率（如鼠尾草 1.15f，琥珀 1.30f）。 */
    val letterSizeScale: Float = 1f,
    /** 多字符键帽（如 14 键 WE/RT、123、空格）字符间距（em）。 */
    val letterSpacingEm: Float = 0f,
    /** 浅色模式键帽主文字微投影（已预构造缓存，避免每帧分配）。 */
    val keyTextShadowLight: Shadow? = null,
    /** 深色模式键帽主文字微投影。 */
    val keyTextShadowDark: Shadow? = null,
    /** 角标相对主文字色的基础不透明度覆盖（弱化角标存在感）。 */
    val cornerHintAlpha: Float? = null,
    /** 奶白键帽细微色差幅度（0 = 无色差；鼠尾草 > 0 呈现自然奶油层次）。 */
    val keyToneVariation: Float = 0f,
    /** 视觉横向键缝缩放（仅改变键帽绘制内缩，不改变触摸热区）。 */
    val visualGapScaleX: Float = 1f,
    /** 视觉纵向键缝缩放（仅改变键帽绘制内缩，不改变触摸热区）。 */
    val visualGapScaleY: Float = 1f,
    /** 统一功能键与工具栏图标风格。 */
    val iconStyle: ThemeIconStyle? = null,
    /** 空格键独立造型。 */
    val spaceStyle: ThemeSpaceStyle? = null,
    /** 回车键独立造型。 */
    val enterStyle: ThemeEnterStyle? = null,
    /** 首选候选是否使用全圆角大胶囊高亮。 */
    val candidatePillShape: Boolean = false,
    /** 浅色首选候选胶囊填充色（null 时回退到主题强调色半透明）。 */
    val candidateSelectedFillLight: Color? = null,
    /** 深色首选候选胶囊填充色。 */
    val candidateSelectedFillDark: Color? = null,
    /** 候选栏/工具栏是否使用独立于键盘主体的底色（如琥珀深色微暖栏底 #1B1714）。 */
    val candidateBarDistinctSurface: Boolean = false,
    /** 空闲工具栏底部是否绘制纤细柔和分隔线（鼠尾草）。 */
    val toolbarBottomHairline: Boolean = false,
    /** 工具栏左端菜单按钮圆形底盘色（鼠尾草 #C6C3AF 圆盘 + 白点）。 */
    val toolbarLeadingDiscLight: Color? = null,
    val toolbarLeadingDiscDark: Color? = null,
    /** false = 设计主题自带完整材质，不叠加毛玻璃。 */
    val glass: Boolean? = null,
    /** true = 设计主题自带表面质感，不叠加霓光描边/折面等全局材质层。 */
    val ownsSurfaceMaterial: Boolean = true,
) {
    fun textShadow(isDark: Boolean): Shadow? = if (isDark) keyTextShadowDark else keyTextShadowLight

    fun candidateSelectedFill(isDark: Boolean): Color? =
        if (isDark) candidateSelectedFillDark else candidateSelectedFillLight

    fun toolbarLeadingDisc(isDark: Boolean): Color? =
        if (isDark) toolbarLeadingDiscDark else toolbarLeadingDiscLight

    fun weightForLabel(text: String): FontWeight {
        val hasCjk = text.any { it.code >= 0x2E80 }
        return if (hasCjk) {
            chineseLabelWeight ?: keyLabelWeight ?: FontWeight.Normal
        } else if (text.length > 2) {
            maxOf(FontWeight.Medium, keyLabelWeight ?: FontWeight.Normal)
        } else {
            keyLabelWeight ?: FontWeight.Normal
        }
    }

    /** 拉丁字母键（单字母及 14 键双字母、九键 ABC）应用主题字母大小倍率；汉字/多位数字功能键保持原比例以防窄键折行。 */
    fun scaleForLabel(text: String): Float {
        if (letterSizeScale == 1f || text.isEmpty()) return 1f
        val allLatin = text.length <= 3 && text.all { it in 'A'..'Z' || it in 'a'..'z' }
        if (allLatin) {
            // 双字母合并键略收敛倍率，确保宽松字距下绝不贴边裁切
            return if (text.length == 1) letterSizeScale else 1f + (letterSizeScale - 1f) * 0.62f
        }
        val singleDigit = text.length == 1 && text[0] in '0'..'9'
        return if (singleDigit) 1f + (letterSizeScale - 1f) * 0.45f else 1f
    }

    /** 14 键双字母等两字符拉丁键应用宽松字符间距；123 / !@# 等窄功能键不额外拉宽字距以防截断。 */
    fun letterSpacingForLabel(text: String): androidx.compose.ui.unit.TextUnit {
        if (letterSpacingEm <= 0f || text.length != 2) return androidx.compose.ui.unit.TextUnit.Unspecified
        val latinPair = text.all { it in 'A'..'Z' || it in 'a'..'z' }
        return if (latinPair) androidx.compose.ui.unit.TextUnit(letterSpacingEm, androidx.compose.ui.unit.TextUnitType.Em)
        else androidx.compose.ui.unit.TextUnit.Unspecified
    }

    /** 按键短边算出实际圆角，再尊重用户的按键形状（方形/直角）上限。 */
    fun resolveCornerRadius(fallback: Dp, capShortEdgeDp: Float): Dp {
        val rawDp = if (cornerRadiusFraction != null && capShortEdgeDp.isFinite() && capShortEdgeDp > 4f) {
            (capShortEdgeDp * cornerRadiusFraction).coerceIn(7f, 22f).dp
        } else {
            cornerRadius?.dp ?: fallback
        }
        return KeyShapes.current.radius(rawDp)
    }

    /**
     * 奶白色键帽的细微自然色差（纯算术无对象分配）：按标签稳定哈希在奶油暖白与瓷白之间微幅插值。
     */
    fun varyKeyTone(base: Color, seedKey: String): Color {
        if (keyToneVariation <= 0f || seedKey.isEmpty()) return base
        var h = 2166136261L
        for (ch in seedKey) {
            h = (h xor ch.lowercaseChar().code.toLong()) * 16777619L
        }
        val bucket = ((h ushr 3) and 7L).toInt() // 0..7
        val isLight = base.luminance() > 0.5f
        return if (isLight) {
            // 暖奶油色偏 (#FFFEF0) vs 清透瓷白 (#F5F7F0)
            val warmCream = Color(0xFFFFFEF0)
            val coolPorcelain = Color(0xFFF5F7F0)
            when {
                bucket <= 2 -> lerp(base, warmCream, (keyToneVariation * 2.1f).coerceAtMost(0.75f))
                bucket >= 6 -> lerp(base, coolPorcelain, (keyToneVariation * 1.3f).coerceAtMost(0.55f))
                else -> base
            }
        } else {
            val warmMoss = Color(0xFF2B3229)
            val deepMoss = Color(0xFF222721)
            when {
                bucket <= 2 -> lerp(base, warmMoss, (keyToneVariation * 1.4f).coerceAtMost(0.45f))
                bucket >= 6 -> lerp(base, deepMoss, (keyToneVariation * 1.1f).coerceAtMost(0.35f))
                else -> base
            }
        }
    }
}

/**
 * 局部预览覆盖的 [ThemeLook]（如主题预览弹窗未点击“应用”前按所预览主题实时渲染）；
 * 未提供时回退到全局当前选中主题 [ThemeLooks.current]。
 */
internal val LocalThemeLook = staticCompositionLocalOf<ThemeLook?> { null }

@Composable
internal fun currentThemeLook(): ThemeLook? = LocalThemeLook.current ?: ThemeLooks.current

/**
 * 统一的键帽阴影修饰符：
 * - 普通主题：保持原有单层利落底边投影，零行为变化；
 * - [ThemeShadowStyle.NONE]：完全关闭投影；
 * - [ThemeShadowStyle.SOFT_DIFFUSED]：使用 [drawWithCache] 预计算四层高斯衰减弥散环境阴影与柔和顶边微高光，
 *   不创建离屏 Bitmap，不在每帧分配任何对象，同时兼容硬件加速与 Robolectric 原生渲染测试。
 */
internal fun Modifier.themeKeyShadow(
    look: ThemeLook?,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    cornerRadius: Dp,
    backgroundColor: Color,
    frostedGlassEnabled: Boolean,
    capsule: Boolean = false,
    crispColor: (Color) -> Color,
): Modifier {
    if (frostedGlassEnabled) return this
    val style = look?.shadowStyle ?: ThemeShadowStyle.CRISP
    val enabled = look?.shadow ?: shadowEnabled
    if (!enabled || style == ThemeShadowStyle.NONE) return this
    if (style == ThemeShadowStyle.SOFT_DIFFUSED) {
        return this.drawWithCache {
            val isLight = backgroundColor.luminance() > 0.45f
            val baseAlpha = if (isLight) 0.048f else 0.12f
            val tint = if (isLight) Color(0xFF3E4635) else Color.Black
            val rBase = if (capsule) size.minDimension / 2f else cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
            val yShift = 2.1.dp.toPx()
            val s1 = 1.1.dp.toPx()
            val s2 = 2.6.dp.toPx()
            val s3 = 4.5.dp.toPx()
            val s4 = 6.6.dp.toPx()
            val rimStroke = 0.85.dp.toPx()
            val rimColor = if (isLight) Color.White.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.07f)
            onDrawBehind {
                // 4 层平滑向外扩散的高斯近似环境弥散投影
                drawRoundRect(
                    color = tint.copy(alpha = baseAlpha * 0.42f),
                    topLeft = Offset(-s4 * 0.45f, yShift * 1.35f - s4 * 0.15f),
                    size = Size(size.width + s4 * 0.9f, size.height + s4 * 0.75f),
                    cornerRadius = CornerRadius(rBase + s4 * 0.45f),
                )
                drawRoundRect(
                    color = tint.copy(alpha = baseAlpha * 0.68f),
                    topLeft = Offset(-s3 * 0.42f, yShift * 1.15f - s3 * 0.12f),
                    size = Size(size.width + s3 * 0.84f, size.height + s3 * 0.65f),
                    cornerRadius = CornerRadius(rBase + s3 * 0.42f),
                )
                drawRoundRect(
                    color = tint.copy(alpha = baseAlpha * 0.92f),
                    topLeft = Offset(-s2 * 0.35f, yShift * 0.95f),
                    size = Size(size.width + s2 * 0.70f, size.height + s2 * 0.48f),
                    cornerRadius = CornerRadius(rBase + s2 * 0.35f),
                )
                drawRoundRect(
                    color = tint.copy(alpha = baseAlpha * 1.15f),
                    topLeft = Offset(-s1 * 0.25f, yShift * 0.65f),
                    size = Size(size.width + s1 * 0.50f, size.height + s1 * 0.30f),
                    cornerRadius = CornerRadius(rBase + s1 * 0.25f),
                )
                // 奶油质感微柔边缘亮泽
                drawRoundRect(
                    color = rimColor,
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = CornerRadius(rBase),
                    style = Stroke(width = rimStroke),
                )
            }
        }
    }
    return this.drawWithCache {
        val offsetPx = shadowElevation.toPx()
        val cornerPx = if (capsule) size.minDimension / 2f else KeyShapes.current.radius(cornerRadius).toPx()
        val color = crispColor(backgroundColor)
        onDrawBehind {
            drawRoundRect(
                color = color,
                topLeft = Offset(0f, offsetPx),
                size = size,
                cornerRadius = CornerRadius(cornerPx),
            )
        }
    }
}

/** 当前所选主题的 [ThemeLook]，和 [KeyShapes.current] 一样在选主题和重载主题时更新。 */
object ThemeLooks {
    var current by mutableStateOf<ThemeLook?>(null)
        internal set

    fun select(themeId: String) {
        current = KeyboardThemes.getThemeById(themeId).look
    }

    /** 强引用：SharedPreferences 只弱持有监听器。 */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun watch(context: Context) {
        if (listener != null) return
        val app = context.applicationContext
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "keyboard_theme") {
                select(com.kingzcheung.xime.settings.SettingsPreferences.getKeyboardTheme(app))
            }
        }
        listener = l
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(app)
            .registerOnSharedPreferenceChangeListener(l)
    }

    /** 字母键主字字重：主题没定就是原来的常规字重。 */
    val keyLabelWeight: FontWeight
        get() = current?.keyLabelWeight ?: FontWeight.Normal
}
