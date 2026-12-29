package com.kingzcheung.xime.ui.settings

import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.actionKeyIcon
import com.kingzcheung.xime.ui.keyboard.keyHintColor
import com.kingzcheung.xime.ui.theme.LocalThemeLook
import com.kingzcheung.xime.ui.theme.ThemeEnterStyle
import com.kingzcheung.xime.ui.theme.ThemeIcons
import com.kingzcheung.xime.ui.theme.ThemeLook
import com.kingzcheung.xime.ui.theme.ThemeSpaceStyle
import com.kingzcheung.xime.ui.theme.currentThemeLook
import com.kingzcheung.xime.ui.theme.themeKeyShadow
import com.kingzcheung.xime.viewmodel.ShiftMode
import com.kingzcheung.xime.ui.theme.KeyShapes
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.FrostedGlassProfiles
import com.kingzcheung.xime.settings.FrostedGlassPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.frostedKeyColor
import com.kingzcheung.xime.ui.keyboard.legibleForTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyCornerRadius
import com.kingzcheung.xime.ui.keyboard.crispShadowColor
import com.kingzcheung.xime.ui.theme.KeyboardColorScheme
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.keyboardBackground
import kotlinx.coroutines.launch

private val QWERTY_ROW0 = listOf("Q" to "1", "W" to "2", "E" to "3", "R" to "4", "T" to "5", "Y" to "6", "U" to "7", "I" to "8", "O" to "9", "P" to "0")
private val QWERTY_ROW1 = listOf("A" to "@", "S" to "*", "D" to "`", "F" to "%", "G" to "\\", "H" to "-", "J" to "+", "K" to "(", "L" to ")")
private val QWERTY_ROW2 = listOf("Z" to "!", "X" to "\"", "C" to "'", "V" to ":", "B" to ";", "N" to "/", "M" to "?")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemePreviewSheet(
    theme: KeyboardColorScheme,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val glass = remember(theme.id) { FrostedGlassPreferences.readProfiles(context).let {
        if (FrostedGlassPreferences.themeAllowsGlass(context, theme.id)) it else it.withEnabled(false) } }
    AppearancePreviewSheet(theme.name, theme, glass, onApply, onDismiss)
}

@Composable
internal fun FrostedGlassSettingsSheet(
    theme: KeyboardColorScheme,
    onApply: (FrostedGlassProfiles) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var glass by rememberSaveable(theme.id, stateSaver = listSaver<FrostedGlassProfiles, Any>(
        save = { listOf(it.dark.enabled, it.light.blurRadiusDp, it.light.backgroundOpacity, it.light.keyOpacity,
            it.dark.blurRadiusDp, it.dark.backgroundOpacity, it.dark.keyOpacity, it.light.lightPanelCustom) },
        restore = { FrostedGlassProfiles(
            light = FrostedGlassConfig(it[0] as Boolean, it[1] as Float, it[2] as Float, it[3] as Float,
                lightPanelCustom = it.getOrNull(7) as? Boolean ?: false),
            dark = FrostedGlassConfig(it[0] as Boolean, it[4] as Float, it[5] as Float, it[6] as Float),
        ) },
    )) { mutableStateOf(FrostedGlassPreferences.readProfiles(context)) }
    AppearancePreviewSheet("透明度与模糊", theme, glass, { onApply(glass) }, onDismiss) { isDark ->
        Spacer(Modifier.height(12.dp))
        FrostedThemeControls(glass.forAppearance(isDark), isDark, themeId = theme.id) {
            glass = glass.withAppearance(it, isDark)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearancePreviewSheet(
    title: String,
    theme: KeyboardColorScheme,
    glass: FrostedGlassProfiles,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    controls: @Composable (isDark: Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(initialPage = if (FrostedGlassPreferences.isDark(context)) 1 else 0,
        pageCount = { PREVIEW_PAGES.size })
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.windowInsetsPadding(SheetOuterInsets),
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = sheetContentInsets,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = 16.dp),
            )

            ThemePreviewPager(theme = theme, glass = glass, pagerState = pagerState)
            controls(PREVIEW_PAGES[pagerState.currentPage].isDark)

            Spacer(modifier = Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Text("取消", fontSize = 16.sp)
                }
                Button(
                    onClick = onApply,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Text("应用", fontSize = 16.sp)
                }
            }
        }
    }
}

private data class PreviewPage(val label: String, val isDark: Boolean)

private val PREVIEW_PAGES = listOf(
    PreviewPage("浅色", false),
    PreviewPage("深色", true),
)

@Composable
private fun ThemePreviewPager(
    theme: KeyboardColorScheme,
    glass: FrostedGlassProfiles,
    pagerState: PagerState,
) {
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            PREVIEW_PAGES.forEachIndexed { index, preview ->
                TextButton(onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                    modifier = Modifier.testTag(if (preview.isDark) "theme-preview-dark" else "theme-preview-light")) {
                    Text(preview.label,
                        fontWeight = if (pagerState.currentPage == index) FontWeight.Bold else FontWeight.Normal,
                        color = if (pagerState.currentPage == index) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp),
        ) { page ->
            val preview = PREVIEW_PAGES[page]
            // 与键盘相同：过透时按该主题加深到键面文字清楚（legibleForTheme）；
            // 玻璃透出的是同明暗的页面，而不是设置页本身（浅色设置里看深色页会发灰）。
            val previewGlass = glass.forAppearance(preview.isDark).legibleForTheme(theme.id, preview.isDark)
            Box(
                modifier = Modifier.fillMaxSize()
                    .then(if (previewGlass.enabled) Modifier.clip(RoundedCornerShape(12.dp))
                        .background(glassPreviewHost(preview.isDark)) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                val basePrefs = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences(preview.isDark)
                CompositionLocalProvider(LocalKeyboardInputPreferences provides basePrefs.copy(
                    frostedGlass = previewGlass)) {
                    ThemeKeyboardPreview(
                        theme = theme,
                        isDark = preview.isDark,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 2.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        PageIndicator(
            pageCount = PREVIEW_PAGES.size,
            currentPage = pagerState.currentPage,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

/** 玻璃预览后面的“宿主页面”：浅色时的浅底、深色时的深底。 */
internal fun glassPreviewHost(isDark: Boolean): Color = if (isDark) Color(0xFF121214) else Color(0xFFF4F4F6)

@Composable
private fun PageIndicator(
    pageCount: Int,
    currentPage: Int,
    activeColor: Color,
    inactiveColor: Color,
    dotSize: Dp = 8.dp,
    spacing: Dp = 6.dp,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        repeat(pageCount) { index ->
            Box(
                modifier = Modifier
                    .padding(horizontal = spacing / 2)
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(if (index == currentPage) activeColor else inactiveColor),
            )
        }
    }
}

@Composable
internal fun ThemeKeyboardPreview(
    theme: KeyboardColorScheme,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    // 键色、字色按这个 id 去主题表里取。还没存的主题（「我的图片」调整页）表里没有，
    // 按 theme.id 取会落到全局默认色（深色是半透明白键），要传它沿用的主题。
    colorThemeId: String = theme.id,
) {
    val bgColor = if (isDark) theme.keyboardBgDark else theme.keyboardBgLight
    val accent = if (isDark) theme.accentDark else theme.accentLight

    val kbColors = KeysConfigHelper.getKeyboardColors()
    val longToColor: (Long) -> Color = { if (it > 0xFFFFFF) Color(it) else Color(0xFF000000 or it) }
    val specialKeyColor = com.kingzcheung.xime.ui.theme.resolvedSpecialKeyColor(theme, isDark,
        (if (isDark) kbColors.specialKeyBgColorDark else kbColors.specialKeyBgColor)?.let(longToColor))
    val enterKeyColor = KeyboardThemes.getEnterKeyColor(colorThemeId, isDark)
    val enterTextColor = KeyboardThemes.getEnterKeyTextColor(colorThemeId, isDark)
    val deleteKeyColor = KeyboardThemes.getDeleteKeyColor(colorThemeId, isDark)
    val deleteTextColor = KeyboardThemes.getDeleteKeyTextColor(colorThemeId, isDark)
    val specialTextColor = KeyboardThemes.getSpecialKeyTextColor(colorThemeId, isDark)
    val textColor = KeyboardThemes.getKeyTextColorOverride(colorThemeId, isDark)
        ?: if (isDark) longToColor(kbColors.keyTextColorDark) else longToColor(kbColors.keyTextColor)
    val keyColor = KeyboardThemes.getKeyBgColorOverride(colorThemeId, isDark)
        ?: if (isDark) longToColor(kbColors.keyBgColorDark) else longToColor(kbColors.keyBgColor)
    val candidateTextColor = KeyboardThemes.getCandidateTextColorOverride(colorThemeId, isDark)
        ?: if (isDark) longToColor(kbColors.candidateTextColorDark)
        else longToColor(kbColors.candidateTextColor)
    val selectedTextColor = KeyboardThemes.getCandidateSelectedTextColorOverride(colorThemeId, isDark)
        ?: if (isDark) theme.candidateSelectedTextColorDark else theme.candidateSelectedTextColorLight
    val candidateBarBg = if (isDark) theme.candidateBarBgDark else theme.candidateBarBgLight
    val dividerColor = KeyboardThemes.getDividerColor(colorThemeId, isDark)
    val context = LocalContext.current
    val candidateTextSize = SettingsPreferences.getCandidateTextSize(context)
    val showCornerHints = remember(context) { SettingsPreferences.isSwipeUpHintsEnabled(context) }

    val look = theme.look
    val baseCorner = look?.cornerRadius ?: KeysConfigHelper.configuredKeyCornerRadius()
    val cornerRadius = look?.resolveCornerRadius(KeyShapes.current.radius(baseCorner).dp, 30f)
        ?: KeyShapes.current.radius(baseCorner).dp
    val baseShadow = KeysConfigHelper.getKeyboardShadow()
    val previewShadow = baseShadow.copy(
        enabled = look?.shadow ?: baseShadow.enabled,
        shapeRadius = cornerRadius.value.toInt(),
    )
    val hGap = (4f * (look?.visualGapScaleX ?: 1f)).coerceIn(3f, 6f).dp
    val vPad = (2f * (look?.visualGapScaleY ?: 1f)).coerceIn(1.5f, 3.4f).dp

    CompositionLocalProvider(
        LocalThemeLook provides look,
        LocalKeyCornerRadius provides cornerRadius,
        LocalPreviewKeyShadow provides previewShadow,
    ) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .keyboardBackground(theme.keyboardBackground, isDark, bgColor, LocalKeyboardInputPreferences.current.frostedGlass),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 8.dp),
            ) {
                // 主题预览栏：左侧展示候选与选中胶囊样式，右侧同步展示工具栏图标与展开箭头风格。
                CandidateBarPreview(
                    accent = accent,
                    textColor = candidateTextColor,
                    selectedTextColor = selectedTextColor,
                    barBackground = if (look?.candidateBarDistinctSurface == true) candidateBarBg else Color.Transparent,
                    dividerColor = dividerColor,
                    isDark = isDark,
                    textSize = com.kingzcheung.xime.ui.keyboard.candidateBarTextSp(candidateTextSize),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                ) {
                    val keyPad = Modifier.padding(horizontal = 0.5.dp, vertical = vPad)
                    // Row 1: QWERTYUIOP + 右上角数字角标
                    Box(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(hGap),
                        ) {
                            QWERTY_ROW0.forEach { (key, hint) ->
                                PreviewKey(
                                    label = key,
                                    color = keyColor,
                                    textColor = textColor,
                                    weight = 1f,
                                    cornerHint = hint.takeIf { showCornerHints },
                                    isTypingKey = true,
                                    extraModifier = keyPad,
                                )
                            }
                        }
                    }

                    // Row 2: ASDFGHJKL + 右上角符号角标
                    Box(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(hGap),
                        ) {
                            QWERTY_ROW1.forEach { (key, hint) ->
                                PreviewKey(
                                    label = key,
                                    color = keyColor,
                                    textColor = textColor,
                                    weight = 1f,
                                    cornerHint = hint.takeIf { showCornerHints },
                                    isTypingKey = true,
                                    extraModifier = keyPad,
                                )
                            }
                        }
                    }

                    // Row 3: Shift + ZXCVBNM + Backspace（展示主题图标与退格专属强调色）
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .fillMaxHeight(),
                        horizontalArrangement = Arrangement.spacedBy(hGap),
                    ) {
                        PreviewKey(
                            label = "",
                            icon = rememberVectorPainter(
                                com.kingzcheung.xime.ui.keyboard.ShiftKeyIcons.forMode(ShiftMode.OFF, look?.iconStyle)
                            ),
                            color = specialKeyColor,
                            textColor = specialTextColor,
                            weight = 1.4f,
                            extraModifier = keyPad,
                        )

                        Row(
                            modifier = Modifier
                                .weight(7f)
                                .fillMaxHeight(),
                            horizontalArrangement = Arrangement.spacedBy(hGap),
                        ) {
                            QWERTY_ROW2.forEach { (key, hint) ->
                                PreviewKey(
                                    label = key,
                                    color = keyColor,
                                    textColor = textColor,
                                    weight = 1f,
                                    cornerHint = hint.takeIf { showCornerHints },
                                    isTypingKey = true,
                                    extraModifier = keyPad,
                                )
                            }
                        }

                        val deleteVector = ThemeIcons.backspace(look?.iconStyle) ?: Icons.AutoMirrored.Filled.Backspace
                        PreviewKey(
                            label = "",
                            icon = rememberVectorPainter(deleteVector),
                            color = deleteKeyColor,
                            textColor = deleteTextColor,
                            weight = 1.4f,
                            extraModifier = keyPad,
                        )
                    }

                    // Row 4: !@# 123 ， 空格 。 地球 回车（完整还原空格胶囊、地球图标与回车胶囊/复合键帽）
                    val bottom = com.kingzcheung.xime.ui.keyboard.QwertyBottomRowWeights.Standard
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(hGap),
                    ) {
                        val symbolVector = ThemeIcons.symbolMode(look?.iconStyle)
                        PreviewKey(
                            label = if (symbolVector != null) "" else "!@#",
                            color = specialKeyColor,
                            textColor = specialTextColor,
                            weight = bottom.mode,
                            icon = symbolVector?.let { rememberVectorPainter(it) },
                            fontSize = 11.sp,
                            extraModifier = keyPad,
                        )
                        PreviewKey("123", specialKeyColor, specialTextColor, bottom.mode, fontSize = 12.sp, extraModifier = keyPad)
                        PreviewKey("，", keyColor, textColor, bottom.punctuation, extraModifier = keyPad)
                        PreviewSpaceKey(
                            color = keyColor,
                            textColor = textColor,
                            weight = bottom.space - bottom.punctuation,
                            extraModifier = keyPad,
                        )
                        PreviewKey("。", keyColor, textColor, bottom.punctuation, extraModifier = keyPad)
                        val globeVector = ThemeIcons.globe(look?.iconStyle) ?: Icons.Default.Language
                        PreviewKey(
                            label = "",
                            color = specialKeyColor,
                            textColor = specialTextColor,
                            weight = bottom.language,
                            icon = rememberVectorPainter(globeVector),
                            extraModifier = keyPad,
                        )
                        val enterVector = actionKeyIcon("回车", look?.iconStyle)
                        PreviewKey(
                            label = "",
                            icon = rememberVectorPainter(enterVector),
                            color = enterKeyColor,
                            textColor = enterTextColor,
                            weight = bottom.enter,
                            enterStyle = look?.enterStyle,
                            extraModifier = keyPad,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidateBarPreview(
    accent: Color,
    textColor: Color,
    selectedTextColor: Color,
    barBackground: Color,
    dividerColor: Color,
    isDark: Boolean,
    textSize: Int,
) {
    val look = currentThemeLook()
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .background(if (glass.enabled) Color.Transparent else barBackground)
            .then(
                if (!glass.enabled && look?.toolbarBottomHairline == true) {
                    Modifier.drawBehind {
                        val strokePx = 0.8.dp.toPx()
                        drawLine(
                            color = dividerColor,
                            start = Offset(10.dp.toPx(), size.height - strokePx / 2f),
                            end = Offset((size.width - 10.dp.toPx()).coerceAtLeast(10.dp.toPx()), size.height - strokePx / 2f),
                            strokeWidth = strokePx,
                        )
                    }
                } else Modifier
            )
            .padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val leadingDisc = look?.toolbarLeadingDisc(isDark)
            if (leadingDisc != null) {
                val pebbleCorner = 6.5.dp
                val shadowAlpha = if (isDark) 0.24f else 0.085f
                Box(
                    modifier = Modifier
                        .size(width = 15.0.dp, height = 15.8.dp)
                        .drawBehind {
                            drawRoundRect(
                                color = Color.Black.copy(alpha = shadowAlpha),
                                topLeft = Offset(0f, 1.1.dp.toPx()),
                                size = size,
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(pebbleCorner.toPx()),
                            )
                        }
                        .clip(RoundedCornerShape(pebbleCorner))
                        .background(leadingDisc),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(4.4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.96f)))
                }
                Spacer(modifier = Modifier.width(8.dp))
            }
            PreviewCandidate(
                text = "NoIME",
                isSelected = true,
                accent = accent,
                textColor = textColor,
                selectedTextColor = selectedTextColor,
                isDark = isDark,
                textSize = textSize,
            )
            Spacer(modifier = Modifier.width(6.dp))
            PreviewCandidate(
                text = "输入法",
                isSelected = false,
                accent = accent,
                textColor = textColor,
                selectedTextColor = selectedTextColor,
                isDark = isDark,
                textSize = textSize,
            )
            Spacer(modifier = Modifier.weight(1f))
            // 工具栏与展开箭头图标风格实时预览
            val iconStyle = look?.iconStyle
            val sampleTools = listOf(ToolbarButton.EMOJI, ToolbarButton.SCHEMA, ToolbarButton.VOICE)
            sampleTools.forEach { btn ->
                val vec = ThemeIcons.toolbar(btn, active = false, voiceReady = false, style = iconStyle) ?: btn.icon
                Icon(
                    imageVector = vec,
                    contentDescription = null,
                    tint = textColor.copy(alpha = 0.85f),
                    modifier = Modifier.padding(horizontal = 5.dp).size(18.dp),
                )
            }
            val expandVec = ThemeIcons.expandChevron(iconStyle)
            if (expandVec != null) {
                Icon(
                    imageVector = expandVec,
                    contentDescription = null,
                    tint = textColor.copy(alpha = 0.85f),
                    modifier = Modifier.padding(start = 4.dp).size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun PreviewCandidate(
    text: String,
    isSelected: Boolean,
    accent: Color,
    textColor: Color,
    selectedTextColor: Color,
    isDark: Boolean,
    textSize: Int,
) {
    val look = currentThemeLook()
    val isPill = look?.candidatePillShape == true
    val fill = if (!isSelected) Color.Transparent
        else look?.candidateSelectedFill(isDark) ?: accent.copy(alpha = 0.2f)
    val selectedWeight = look?.chineseLabelWeight ?: com.kingzcheung.xime.ui.theme.LocalSelectedCandidateWeight.current
    val weight = if (isSelected) selectedWeight else (look?.chineseLabelWeight ?: FontWeight.Normal)
    Box(
        modifier = Modifier
            .clip(if (isPill) CircleShape else RoundedCornerShape(5.dp))
            .background(fill)
            .padding(horizontal = if (isPill && isSelected) 11.dp else 6.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = if (isSelected && (isPill || selectedWeight != FontWeight.Normal)) selectedTextColor else textColor,
            fontSize = textSize.sp,
            fontWeight = weight,
            maxLines = 1,
        )
    }
}

private val LocalPreviewKeyShadow = androidx.compose.runtime.staticCompositionLocalOf<com.kingzcheung.xime.settings.KeyboardShadowConfig?> { null }

@Composable
private fun RowScope.PreviewSpaceKey(
    color: Color,
    textColor: Color,
    weight: Float,
    extraModifier: Modifier = Modifier,
) {
    val look = currentThemeLook()
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val shadow = LocalPreviewKeyShadow.current ?: KeysConfigHelper.getKeyboardShadow()
    val spaceStyle = look?.spaceStyle
    val isCapsule = spaceStyle != null
    val effectiveColor = if (look != null) look.varyKeyTone(color, "space_capsule") else color
    val cornerRadius = LocalKeyCornerRadius.current
    val shadowModifier = Modifier.themeKeyShadow(
        look = look,
        shadowEnabled = shadow.enabled,
        shadowElevation = shadow.elevation.dp,
        cornerRadius = cornerRadius,
        backgroundColor = effectiveColor,
        frostedGlassEnabled = glass.enabled,
        capsule = isCapsule,
        crispColor = ::crispShadowColor,
    )
    val isDarkCap = effectiveColor.luminance() < 0.45f
    Box(
        modifier = extraModifier
            .weight(weight)
            .fillMaxHeight()
            .fillMaxWidth()
            .then(shadowModifier)
            .clip(if (isCapsule) CircleShape else RoundedCornerShape(cornerRadius))
            .background(frostedKeyColor(effectiveColor, textColor, glass)),
        contentAlignment = Alignment.Center,
    ) {
        when (spaceStyle) {
            ThemeSpaceStyle.GEO_CAPSULE -> {
                val tickColor = textColor.copy(alpha = 0.16f)
                Row(
                    Modifier.fillMaxWidth(0.58f).fillMaxHeight(0.42f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.width(1.dp).fillMaxHeight().background(tickColor))
                    Box(Modifier.width(1.dp).fillMaxHeight().background(tickColor))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    val dotColor = textColor.copy(alpha = 0.38f)
                    repeat(3) {
                        Box(Modifier.size(3.2.dp).clip(CircleShape).background(dotColor))
                    }
                }
            }
            ThemeSpaceStyle.SOFT_CAPSULE -> {
                val textShadow = look.textShadow(isDarkCap)
                val baseStyle = LocalTextStyle.current
                val keyFont = AppFonts.keyFontFamilyFor(look)
                val chevronVec = ThemeIcons.spaceChevron(look.iconStyle)
                val chevronSlot = 13.dp
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (chevronVec != null) {
                            Spacer(Modifier.width(chevronSlot))
                        }
                        androidx.compose.material3.Text(
                            text = "空格",
                            fontSize = 10.5.sp,
                            lineHeight = 12.sp,
                            color = textColor,
                            fontWeight = look.weightForLabel("空格"),
                            letterSpacing = 0.28.em,
                            fontFamily = keyFont,
                            style = if (textShadow != null) baseStyle.copy(shadow = textShadow) else baseStyle,
                            maxLines = 1,
                        )
                        if (chevronVec != null) {
                            Box(Modifier.width(chevronSlot), contentAlignment = Alignment.CenterEnd) {
                                Icon(
                                    imageVector = chevronVec,
                                    contentDescription = null,
                                    tint = textColor.copy(alpha = 0.25f),
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                        }
                    }
                    if (!LocalKeyboardInputPreferences.current.hideFunctionKeyHints) {
                        Spacer(Modifier.height(1.dp))
                        androidx.compose.material3.Text(
                            text = "SPACE AND VOICE",
                            fontSize = 5.0.sp,
                            lineHeight = 5.8.sp,
                            color = textColor.copy(alpha = 0.48f),
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.04.em,
                            fontFamily = keyFont,
                            maxLines = 1,
                        )
                    }
                }
            }
            null -> {
                Text(
                    text = "空格",
                    fontSize = 10.sp,
                    color = textColor,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RowScope.PreviewKey(
    label: String,
    color: Color,
    textColor: Color,
    weight: Float,
    icon: Painter? = null,
    cornerHint: String? = null,
    isTypingKey: Boolean = false,
    enterStyle: ThemeEnterStyle? = null,
    fontSize: TextUnit = 15.sp,
    extraModifier: Modifier = Modifier,
) {
    val look = currentThemeLook()
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val shadow = LocalPreviewKeyShadow.current ?: KeysConfigHelper.getKeyboardShadow()
    val effectiveColor = if (isTypingKey && look != null) look.varyKeyTone(color, label) else color
    val isCapsule = enterStyle == ThemeEnterStyle.CAPSULE
    val cornerRadius = LocalKeyCornerRadius.current
    val shadowModifier = Modifier.themeKeyShadow(
        look = look,
        shadowEnabled = shadow.enabled,
        shadowElevation = shadow.elevation.dp,
        cornerRadius = cornerRadius,
        backgroundColor = effectiveColor,
        frostedGlassEnabled = glass.enabled,
        capsule = isCapsule,
        crispColor = ::crispShadowColor,
    )
    val isDarkKey = effectiveColor.luminance() < 0.45f

    Box(
        modifier = extraModifier
            .weight(weight)
            .fillMaxHeight()
            .fillMaxWidth()
            .then(shadowModifier)
            .clip(if (isCapsule) CircleShape else RoundedCornerShape(cornerRadius))
            .background(frostedKeyColor(effectiveColor, textColor, glass)),
        contentAlignment = Alignment.Center,
    ) {
        if (enterStyle == ThemeEnterStyle.SOFT_COMPOUND && !glass.enabled) {
            val innerTint = lerp(effectiveColor, textColor, if (isDarkKey) 0.16f else 0.088f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.5.dp, vertical = 4.dp)
                    .clip(CircleShape)
                    .background(innerTint),
            )
        }
        if (icon != null) {
            Icon(
                painter = icon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(19.dp),
            )
        } else {
            val scaledSp = (fontSize.value * (look?.scaleForLabel(label) ?: 1f)).sp
            val textShadow = look?.textShadow(isDarkKey)
            val baseStyle = LocalTextStyle.current
            androidx.compose.material3.Text(
                text = label,
                fontSize = scaledSp,
                color = textColor,
                fontWeight = look?.weightForLabel(label) ?: FontWeight.Medium,
                letterSpacing = look?.letterSpacingForLabel(label) ?: TextUnit.Unspecified,
                fontFamily = AppFonts.keyFontFamilyFor(look),
                style = if (textShadow != null) baseStyle.copy(shadow = textShadow) else baseStyle,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            if (!cornerHint.isNullOrEmpty()) {
                val hintPrefs = LocalKeyboardInputPreferences.current
                val previewHintSp = 8f * hintPrefs.cornerHintScale
                androidx.compose.material3.Text(
                    text = cornerHint,
                    fontSize = previewHintSp.sp,
                    lineHeight = (previewHintSp * 1.12f).sp,
                    color = keyHintColor(textColor, glass, look?.cornerHintAlpha ?: 0.5f, hintPrefs.cornerHintOpacity),
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 1.5.dp, end = 3.5.dp),
                )
            }
        }
    }
}
