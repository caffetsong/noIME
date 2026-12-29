package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.font.FontWeight
import com.kingzcheung.xime.settings.BackgroundConfig

/**
 * 设计主题系列（拥有独立字体、键帽造型、投影、胶囊组件与图标集，与普通配色主题分层）：
 *
 * 1. **柔光·鼠尾草（Soft Sage）** — 以浅色为主验收目标，兼具柔和夜间苔绿版：
 *    - 暖灰白底（#F0F1E9）叠局部淡黄绿柔和径向光晕（#F3F7DF）；
 *    - 奶白大圆角键帽（短边 38%）、细微奶油色差、极浅弥散投影与微柔顶光；
 *    - 圆润粗体英文字体（1.15×）+ 中粗汉字、宽松字距、深灰绿字色（#3B4138）与极弱柔和文字投影；
 *    - 极浅暖灰低存在感角标；鼠尾草绿强调色专用于退格键（#BFC6AE）；
 *    - 大型复合胶囊空格键、大圆角内凹复合回车键、统一粗线条圆润图标与左端柔和圆盘菜单钮。
 *
 * 2. **几何·琥珀（Geo Amber）** — 以深色为主验收目标，兼具暖砂岩几何浅色版：
 *    - 深暖炭黑底（#131210）与微暖深褐候选栏（#1B1714），无阴影、无背景渐变；
 *    - 定制几何科技单线英文字体（Λ / Є / ⊃ / 3-B / ∩ / m / ω，1.30× 大字号占满键面，宽松字距）；
 *    - 修长圆角键帽（短边 30%）、低对比度深咖字母键（#26231E）与深色弱化功能键（#1E1A17）；
 *    - 右上角低对比度暖灰角标；大圆角琥珀深褐胶囊首选候选（#3F301D 底 + #ECA84C 字）；
 *    - 独立三点分割大胶囊空格键、高饱和度琥珀橙满胶囊回车键（#D2852B 底 + 纯白几何回车箭头）及统一几何细线图标。
 */
object FlatThemes {
    const val SAGE_ID = "soft_sage"
    const val AMBER_ID = "geo_amber"

    /** 兼容旧存档 ID，升级后自动无缝映射到新设计主题。 */
    internal const val LEGACY_SAGE_ID = "flat_sage"
    internal const val LEGACY_AMBER_ID = "flat_amber"

    private val sageLightTextShadow = Shadow(
        color = Color(0x24384034),
        offset = Offset(0f, 1.6f),
        blurRadius = 3.6f,
    )
    private val sageDarkTextShadow = Shadow(
        color = Color(0x40000000),
        offset = Offset(0f, 1.5f),
        blurRadius = 3.2f,
    )

    val sageLook = ThemeLook(
        cornerRadius = 15,
        cornerRadiusFraction = 0.36f,
        shadow = true,
        shadowStyle = ThemeShadowStyle.SOFT_DIFFUSED,
        fontStyle = ThemeFontStyle.ROUNDED_BOLD,
        keyLabelWeight = FontWeight.Bold,
        chineseLabelWeight = FontWeight.SemiBold,
        letterSizeScale = 1.15f,
        letterSpacingEm = 0.13f,
        keyTextShadowLight = sageLightTextShadow,
        keyTextShadowDark = sageDarkTextShadow,
        cornerHintAlpha = 0.27f,
        keyToneVariation = 0.28f,
        visualGapScaleX = 1.14f,
        visualGapScaleY = 1.36f,
        iconStyle = ThemeIconStyle.ROUNDED_THICK,
        spaceStyle = ThemeSpaceStyle.SOFT_CAPSULE,
        enterStyle = ThemeEnterStyle.SOFT_COMPOUND,
        candidatePillShape = true,
        candidateSelectedFillLight = Color(0xFFDFE5D2),
        candidateSelectedFillDark = Color(0xFF2E3829),
        candidateBarDistinctSurface = false,
        toolbarBottomHairline = true,
        toolbarLeadingDiscLight = Color(0xFFC6C3AF),
        toolbarLeadingDiscDark = Color(0xFF394136),
        glass = false,
        ownsSurfaceMaterial = true,
    )

    val amberLook = ThemeLook(
        cornerRadius = 11,
        cornerRadiusFraction = 0.30f,
        shadow = false,
        shadowStyle = ThemeShadowStyle.NONE,
        fontStyle = ThemeFontStyle.GEO_TECH,
        keyLabelWeight = FontWeight.Normal,
        chineseLabelWeight = FontWeight.Normal,
        letterSizeScale = 1.30f,
        letterSpacingEm = 0.10f,
        keyTextShadowLight = null,
        keyTextShadowDark = null,
        cornerHintAlpha = 0.34f,
        keyToneVariation = 0f,
        visualGapScaleX = 1.04f,
        visualGapScaleY = 1.10f,
        iconStyle = ThemeIconStyle.GEO_THIN,
        spaceStyle = ThemeSpaceStyle.GEO_CAPSULE,
        enterStyle = ThemeEnterStyle.CAPSULE,
        candidatePillShape = true,
        candidateSelectedFillLight = Color(0xFFF2DAB6),
        candidateSelectedFillDark = Color(0xFF3F301D),
        candidateBarDistinctSurface = true,
        toolbarBottomHairline = false,
        toolbarLeadingDiscLight = null,
        toolbarLeadingDiscDark = null,
        glass = false,
        ownsSurfaceMaterial = true,
    )

    fun create(): List<KeyboardColorScheme> = listOf(
        KeyboardColorScheme(
            id = SAGE_ID,
            name = "柔光·鼠尾草",
            surfaceLight = Color(0xFFF0F1E9),
            surfaceDark = Color(0xFF161A16),
            keyboardBgLight = Color(0xFFF0F1E9),
            keyboardBgDark = Color(0xFF161A16),
            candidateBarBgLight = Color(0xFFF0F1E9),
            candidateBarBgDark = Color(0xFF161A16),
            keyBgLight = Color(0xFFFBFCF6),
            keyBgDark = Color(0xFF252B24),
            specialKeyLight = Color(0xFFF7F8F1),
            specialKeyDark = Color(0xFF20251F),
            specialKeyTextColorLight = Color(0xFF3E443B),
            specialKeyTextColorDark = Color(0xFFD6DED1),
            // 鼠尾草绿强调色专用于退格键；回车键采用奶油大圆角内凹复合设计
            deleteKeyLight = Color(0xFFBFC6AE),
            deleteKeyDark = Color(0xFF536448),
            deleteKeyTextColorLight = Color(0xFF363C32),
            deleteKeyTextColorDark = Color(0xFFEDF2E8),
            enterKeyLight = Color(0xFFFCFDF5),
            enterKeyDark = Color(0xFF2B3229),
            enterKeyTextColorLight = Color(0xFF3B4138),
            enterKeyTextColorDark = Color(0xFFE6ECE1),
            keyTextColorLight = Color(0xFF3B4138),
            keyTextColorDark = Color(0xFFE6ECE1),
            accentLight = Color(0xFF5A6B4C),
            accentDark = Color(0xFFA9BD96),
            primaryLight = Color(0xFF5A6B4C),
            primaryDark = Color(0xFFA9BD96),
            primaryContainerLight = Color(0xFFDFE5D2),
            primaryContainerDark = Color(0xFF2E3829),
            candidateTextColorLight = Color(0xFF3E443B),
            candidateTextColorDark = Color(0xFFD2DACD),
            candidateSelectedTextColorLight = Color(0xFF2E372A),
            candidateSelectedTextColorDark = Color(0xFFDCE8CE),
            dividerColorLight = Color(0xFFE2E4DA),
            dividerColorDark = Color(0xFF282E27),
            keyboardBackground = BackgroundConfig(
                type = "radial_glow",
                color = 0xEEEFE7,
                colors = listOf(0xEEF6CA, 0xF5F7EC),
                colorDark = 0x161A16,
                colorsDark = listOf(0x212B20, 0x1A2019),
            ),
            useThemeColors = true,
            look = sageLook,
        ),
        KeyboardColorScheme(
            id = AMBER_ID,
            name = "几何·琥珀",
            surfaceLight = Color(0xFFECE6DC),
            surfaceDark = Color(0xFF131210),
            keyboardBgLight = Color(0xFFECE6DC),
            keyboardBgDark = Color(0xFF131210),
            candidateBarBgLight = Color(0xFFF2EDE4),
            candidateBarBgDark = Color(0xFF1B1714),
            keyBgLight = Color(0xFFFAF7F2),
            keyBgDark = Color(0xFF26231E),
            // 功能键深色弱化处理
            specialKeyLight = Color(0xFFE2DACD),
            specialKeyDark = Color(0xFF1E1A17),
            specialKeyTextColorLight = Color(0xFF574E43),
            specialKeyTextColorDark = Color(0xFFBEB6AA),
            deleteKeyLight = Color(0xFFE2DACD),
            deleteKeyDark = Color(0xFF1E1A17),
            deleteKeyTextColorLight = Color(0xFF574E43),
            deleteKeyTextColorDark = Color(0xFFBEB6AA),
            // 高饱和度琥珀橙满胶囊回车键 + 纯白几何图标（同时满足 WCAG 1.4.11 图形 >= 3.0:1 对比度）
            enterKeyLight = Color(0xFFC47516),
            enterKeyDark = Color(0xFFCA7D22),
            enterKeyTextColorLight = Color.White,
            enterKeyTextColorDark = Color.White,
            keyTextColorLight = Color(0xFF231E18),
            keyTextColorDark = Color(0xFFF2ECE1),
            accentLight = Color(0xFFB8680C),
            accentDark = Color(0xFFECA84C),
            primaryLight = Color(0xFFB8680C),
            primaryDark = Color(0xFFECA84C),
            primaryContainerLight = Color(0xFFF2DAB6),
            primaryContainerDark = Color(0xFF3F301D),
            candidateTextColorLight = Color(0xFF3B342C),
            candidateTextColorDark = Color(0xFFEEE7DC),
            candidateSelectedTextColorLight = Color(0xFF7D4300),
            candidateSelectedTextColorDark = Color(0xFFECA84C),
            dividerColorLight = Color(0xFFD8CFC1),
            dividerColorDark = Color(0xFF2B2620),
            useThemeColors = true,
            look = amberLook,
        ),
    )
}
