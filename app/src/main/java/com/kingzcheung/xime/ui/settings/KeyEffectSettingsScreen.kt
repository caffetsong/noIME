package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import com.kingzcheung.xime.ui.theme.keyboardBackground
import com.kingzcheung.xime.settings.KeyFaceLight
import com.kingzcheung.xime.settings.PerformanceCosts
import com.kingzcheung.xime.viewmodel.KeyEffectUiState
import com.kingzcheung.xime.settings.KeysConfigHelper
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.CompositionLocalProvider
import com.kingzcheung.xime.ui.keyboard.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.viewmodel.KeyEffectSettingsViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyEffectSettingsContent(
    onBack: () -> Unit
) {
    val viewModel: KeyEffectSettingsViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    KeyboardSettingsScaffold("按键效果", onBack, preview = true) { modifier ->
        val listState = rememberSettingsSearchListState()
        LazyColumn(
            state = listState,
            modifier = modifier.settingsGutterScroll(listState)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = keyboardPreviewContentPadding()
        ) {
            item {
                SettingsSection(title = "按键音效", content = {
                    Row(
                        modifier = Modifier.settingsSearchAnchor("启用按键音")
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "启用按键音",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "按键时播放音效",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.soundEnabled,
                            onCheckedChange = { viewModel.setSoundEnabled(it) }
                        )
                    }

                    if (uiState.soundEnabled) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        // 按键音色：和音量一样是按键音的从属行，按键音关掉时一起隐藏；写入即时生效（FeedbackManager 监听这个键）。
                        KeySoundStyleSetting()
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        Column(
                            modifier = Modifier.settingsSearchAnchor("音量大小").padding(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "音量大小",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${uiState.soundVolume}%",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Slider(
                                value = uiState.soundVolume.toFloat(),
                                onValueChange = { viewModel.setSoundVolume(it.toInt()) },
                                valueRange = 0f..100f,
                                steps = 19
                            )
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        KeySoundCapturableSetting()
                    }
                })
            }

            item {
                SettingsSection(title = "振动反馈", content = {
                    Column(modifier = Modifier.settingsSearchAnchor("触觉反馈模式").padding(16.dp)) {
                        Text(
                            text = "触觉反馈模式",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            // 有人调了半天不知道强弱在哪调（用户转述 10-31）：直接说强弱归谁管。
                            text = "跟随系统：强弱在系统设置里调",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        // 卡片高度按字号算：图示两行文字 + 间距 + 卡片内外边距 + 下方标题，大字体下也不裁字。
                        val hapticRowHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
                            HAPTIC_CARD_TEXT_HEIGHT.toDp() + MaterialTheme.typography.bodyMedium.lineHeight.toDp()
                        } + 4.dp + 32.dp + 6.dp + 4.dp
                        Row(
                            modifier = Modifier.fillMaxWidth().height(maxOf(104.dp, hapticRowHeight)),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "following_system" to "跟随系统",
                                "enabled" to "启用",
                                "disabled" to "关闭"
                            ).forEach { (value, label) ->
                                IllustratedChoiceCard(label, uiState.hapticMode == value,
                                    onClick = { viewModel.setHapticMode(value) },
                                    modifier = Modifier.weight(1f), tag = "haptic-mode:$value") {
                                    HapticModeIllustration(value)
                                }
                            }
                        }
                    }

                    if (uiState.hapticMode != "disabled") {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        Row(
                            modifier = Modifier.settingsSearchAnchor("按键抬起振动")
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "按键抬起振动",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "手指抬起时也振动一下",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.hapticOnKeyUp,
                                onCheckedChange = { viewModel.setHapticOnKeyUp(it) }
                            )
                        }
                    }

                    if (uiState.hapticMode == "enabled") {
                        // 12-07：原来四条滑条（点按/长按 × 时长 ms/振幅 0–255），要懂马达参数才会调，多数机器上又只有一种起作用。
                        // 合成两条强度滑条：每档同时定好时长和振幅，机器认哪个用哪个；拖到哪档就按那档振一下（见 VibrationStrength）。
                        val view = androidx.compose.ui.platform.LocalView.current
                        val context = androidx.compose.ui.platform.LocalContext.current
                        val feedback = androidx.compose.runtime.remember {
                            com.kingzcheung.xime.service.FeedbackManager(context.applicationContext).also { it.initialize() }
                        }
                        androidx.compose.runtime.DisposableEffect(feedback) { onDispose { feedback.release() } }
                        @Composable
                        fun StrengthRow(title: String, detail: String, longPress: Boolean, duration: Int, amplitude: Int,
                            tag: String, save: (Int, Int) -> Unit) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 16.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                            val level = com.kingzcheung.xime.settings.VibrationStrength.levelOf(duration, amplitude, uiState.hapticPrimitives)
                            SettingsChoiceRow(title, detail) {
                                SettingsStepSlider(com.kingzcheung.xime.settings.VibrationStrength.LEVELS.toList(), level,
                                    label = com.kingzcheung.xime.settings.VibrationStrength::label, default = 0, tag = tag,
                                    onChange = { next ->
                                        if (next != level) {
                                            val (d, a) = com.kingzcheung.xime.settings.VibrationStrength.values(next,
                                                uiState.hapticPrimitives, uiState.hasAmplitudeControl)
                                            save(d, a)
                                            // 每换一档振一下，手上感觉到就是键盘里的样子。
                                            view.post { feedback.hapticFeedback(view, longPress = longPress) }
                                        }
                                    },
                                    onCommit = {})
                            }
                        }
                        StrengthRow("点按振动", "打字时每个键的振动", false, uiState.pressDuration, uiState.pressAmplitude,
                            "vibration-press-strength") { d, a ->
                            viewModel.setPressDuration(d); viewModel.setPressAmplitude(a)
                        }
                        StrengthRow("长按振动", "长按出符号、连删时的振动", true, uiState.longPressDuration, uiState.longPressAmplitude,
                            "vibration-long-press-strength") { d, a ->
                            viewModel.setLongPressDuration(d); viewModel.setLongPressAmplitude(a)
                        }
                    }
                })
            }
            item {
                KeyVisualEffectSettings(
                    uiState, viewModel::setFaceLight, viewModel::setKeyAnimationEnabled,
                    viewModel::setGapLightEnabled, viewModel::setGapLight,
                )
            }
        }
    }
}

@Composable
internal fun KeyVisualEffectSettings(
    state: KeyEffectUiState,
    onLightChange: (KeyFaceLight) -> Unit,
    onAnimationChange: (Boolean) -> Unit,
    onGapLightChange: (Boolean) -> Unit,
    onGapLightConfigChange: (com.kingzcheung.xime.settings.KeyGapLightConfig) -> Unit,
) {
    val light = KeyFaceLight.from(state.keyHighlightEnabled, state.keyGlowEnabled)
    val gapLight = state.gapLight
    SettingsSection(title = "键面光效") {
        Column(Modifier.selectableGroup()) {
            TierRow("关闭", "按下时键面颜色不变。", light == KeyFaceLight.OFF) { onLightChange(KeyFaceLight.OFF) }
            SettingsRowDivider()
            TierRow("仅亮灭", "按下变色，松手立即恢复。", light == KeyFaceLight.HIGHLIGHT) { onLightChange(KeyFaceLight.HIGHLIGHT) }
            SettingsRowDivider()
            TierRow("炫光", "按住发光，松手后逐渐淡出。", light == KeyFaceLight.GLOW) { onLightChange(KeyFaceLight.GLOW) }
            PerformanceCostNote(PerformanceCosts.Item.KEY_GLOW, Modifier.padding(start = 56.dp, end = 12.dp, bottom = 8.dp))
        }
    }
    Spacer(Modifier.height(16.dp))
    SettingsSection(title = "其他动效", content = {
        Column(Modifier.padding(16.dp)) {
            KeyVisualEffectToggle("键帽回弹", "点按时键帽缩放回弹。",
                state.keyAnimationEnabled, onAnimationChange, PerformanceCosts.Item.KEY_ANIMATION)
            Spacer(Modifier.height(12.dp))
            KeyVisualEffectToggle("键缝动效", "点按时光沿键缝扩散",
                gapLight.enabled, onGapLightChange, PerformanceCosts.Item.KEY_GAP_LIGHT)
            if (gapLight.enabled) KeyGapLightDetailSettings(gapLight, onGapLightConfigChange)
            Spacer(Modifier.height(12.dp))
            CandidateMotionToggle()
            Spacer(Modifier.height(12.dp))
            Text("点按或长按下方按键预览当前主题效果。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            KeyEffectThemedMiniPreview(state)
        }
    })
}

/**
 * 按键效果实时迷你键盘预览：套用当前所选键盘主题（含柔光·鼠尾草、几何·琥珀等设计主题的独立字体、胶囊造型与圆角）、
 * 四周留出真实键缝边距，并同时覆盖打字键长按、删除收缩长按、空格上屏与回车发送，使点按与长按均能真实预览全部动效。
 */
@Composable
internal fun KeyEffectThemedMiniPreview(state: KeyEffectUiState) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val themeId = androidx.compose.runtime.remember {
        com.kingzcheung.xime.settings.SettingsPreferences.getKeyboardTheme(context)
    }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val scheme = com.kingzcheung.xime.ui.theme.KeyboardThemes.getRenderingScheme(themeId)
    val themeLook = scheme.look
    val palette = androidx.compose.runtime.remember(themeId, isDark) {
        com.kingzcheung.xime.ui.theme.resolveKeyboardPalette(themeId, isDark)
    }
    val basePrefs = rememberKeyboardInputPreferences()
    val effectiveGlass = if (themeLook?.glass == false) basePrefs.frostedGlass.copy(enabled = false) else basePrefs.frostedGlass
    val preview = basePrefs.copy(
        keyHighlightEnabled = state.keyHighlightEnabled,
        keyGlowEnabled = state.keyGlowEnabled,
        keyAnimationEnabled = state.keyAnimationEnabled,
        gapLight = state.gapLight,
        frostedGlass = effectiveGlass,
    )
    val baseCorner = KeysConfigHelper.getKeyboardKeyConfig().cornerRadius.dp
    val resolvedCorner = themeLook?.resolveCornerRadius(baseCorner, 44f)
        ?: com.kingzcheung.xime.ui.theme.KeyShapes.current.radius(baseCorner)
    val deleteBg = com.kingzcheung.xime.ui.theme.KeyboardThemes.getDeleteKeyColor(themeId, isDark)
    val deleteFg = com.kingzcheung.xime.ui.theme.KeyboardThemes.getDeleteKeyTextColor(themeId, isDark)
    val enterBg = com.kingzcheung.xime.ui.theme.KeyboardThemes.getEnterKeyColor(themeId, isDark)
    val enterFg = com.kingzcheung.xime.ui.theme.KeyboardThemes.getEnterKeyTextColor(themeId, isDark)

    CompositionLocalProvider(
        LocalKeyboardInputPreferences provides preview,
        com.kingzcheung.xime.ui.theme.LocalKeyboardPalette provides palette,
        com.kingzcheung.xime.ui.theme.LocalThemeLook provides themeLook,
        LocalKeyCornerRadius provides resolvedCorner,
        LocalKeyVisualPadding provides androidx.compose.foundation.layout.PaddingValues(horizontal = 3.dp, vertical = 3.5.dp),
        LocalDeleteKeyColors provides KeyboardKeyColors(deleteBg, deleteFg),
        LocalEnterKeyColors provides KeyboardKeyColors(enterBg, enterFg),
        LocalFunctionKeyColors provides KeyboardKeyColors(palette.function, palette.functionText),
    ) {
        val gapLightField = rememberKeyGapLight()
        CompositionLocalProvider(LocalKeyGapLight provides gapLightField) {
            Box(
                Modifier
                    .testTag("key-effect-mini-preview")
                    .fillMaxWidth()
                    .height(114.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .keyboardBackground(
                        scheme.keyboardBackground,
                        isDark,
                        palette.surface,
                        effectiveGlass,
                    ),
            ) {
                KeyGapLightLayer(gapLightField, Modifier.matchParentSize())
                Column(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 5.dp)) {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        listOf("Q", "W", "E").forEach { label ->
                            KeyButton(
                                text = label,
                                onClick = {},
                                onLongClick = {},
                                backgroundColor = palette.key,
                                textColor = palette.text,
                                isTypingKey = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        ActionKeyButton(
                            text = "删除",
                            onClick = {},
                            onLongClick = {},
                            backgroundColor = deleteBg,
                            textColor = deleteFg,
                            modifier = Modifier.weight(1.1f),
                        )
                    }
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        KeyButton(
                            text = "!@#",
                            onClick = {},
                            onLongClick = {},
                            backgroundColor = palette.function,
                            textColor = palette.functionText,
                            modifier = Modifier.weight(1.05f),
                        )
                        SpaceKeyButton(
                            onClick = {},
                            backgroundColor = palette.key,
                            textColor = palette.text,
                            schemaName = "中文",
                            modifier = Modifier.weight(1.9f),
                        )
                        ActionKeyButton(
                            text = "回车",
                            onClick = {},
                            onLongClick = {},
                            backgroundColor = enterBg,
                            textColor = enterFg,
                            modifier = Modifier.weight(1.15f),
                        )
                    }
                }
            }
        }
    }
}

/** 候选出现动效（默认关）：开始打字、候选换一批时候选从下方滑上来淡入。所有布局和实体键盘候选条共用这一个开关。 */
@Composable
private fun CandidateMotionToggle() {
    val prefs = com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(androidx.compose.ui.platform.LocalContext.current)
    var enabled by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(com.kingzcheung.xime.settings.KeyEffectPreferences.candidateMotionEnabled(prefs)) }
    Row(Modifier.settingsSearchAnchor("候选出现动效", bleed = 16.dp).fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = enabled, role = Role.Switch, onValueChange = {
            enabled = it
            com.kingzcheung.xime.settings.KeyEffectPreferences.setCandidateMotionEnabled(prefs, it)
        }),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("候选出现动效", style = MaterialTheme.typography.bodyLarge)
            Text("开始打字、候选换一批时，候选从下方滑上来淡入。关着时直接出现，不晃。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

@Composable
private fun KeyVisualEffectToggle(title: String, description: String, enabled: Boolean, onChange: (Boolean) -> Unit,
    costItem: PerformanceCosts.Item) {
    Row(Modifier.settingsSearchAnchor(title, bleed = 16.dp).fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PerformanceCostNote(costItem)
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

/** 键缝动效的细调项：样式、六根滑条、七个分项开关。改了立即生效，下面的预览行可以直接点着看。 */
@Composable
private fun KeyGapLightDetailSettings(
    config: com.kingzcheung.xime.settings.KeyGapLightConfig,
    onChange: (com.kingzcheung.xime.settings.KeyGapLightConfig) -> Unit,
) {
    val ranges = com.kingzcheung.xime.settings.KeyGapLightPreferences
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("样式", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(8.dp))
        val rowHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
            HAPTIC_CARD_TEXT_HEIGHT.toDp() + MaterialTheme.typography.bodyMedium.lineHeight.toDp()
        } + 4.dp + 32.dp + 6.dp + 4.dp
        Row(Modifier.fillMaxWidth().height(maxOf(96.dp, rowHeight)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                com.kingzcheung.xime.settings.KeyGapLightStyle.TRACE to ("┼" to "沿键缝走"),
                com.kingzcheung.xime.settings.KeyGapLightStyle.FRAME to ("□" to "方框扩开"),
                com.kingzcheung.xime.settings.KeyGapLightStyle.DIAMOND to ("◇" to "菱形扩开"),
            ).forEach { (style, art) ->
                IllustratedChoiceCard(style.title, config.style == style, onClick = { onChange(config.copy(style = style)) },
                    modifier = Modifier.weight(1f), tag = "key-gap-light-style:${style.id}") {
                    val primary = MaterialTheme.colorScheme.primary
                    Text(art.first, fontSize = 20.sp, lineHeight = 24.sp, color = primary)
                    Spacer(Modifier.height(4.dp))
                    Text(art.second, fontSize = 12.sp, lineHeight = 16.sp, color = primary, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        KeyGapLightSlider("速度", "%.2f 倍".format(config.speed), config.speed, ranges.SPEED_RANGE, 5) {
            onChange(config.copy(speed = it))
        }
        KeyGapLightSlider("范围", "%.1f 个键".format(config.reach), config.reach, ranges.REACH_RANGE, 5) {
            onChange(config.copy(reach = it))
        }
        KeyGapLightSlider("线宽", "%.1f".format(config.widthDp), config.widthDp, ranges.WIDTH_RANGE, 5) {
            onChange(config.copy(widthDp = it))
        }
        KeyGapLightSlider("亮度", "${Math.round(config.brightness * 100)}%", config.brightness, ranges.BRIGHTNESS_RANGE, 6) {
            onChange(config.copy(brightness = it))
        }
        KeyGapLightSlider("拖尾", "${Math.round(config.tail * 100)}%", config.tail, ranges.TAIL_RANGE, 9) {
            onChange(config.copy(tail = it))
        }
        KeyGapLightSlider("层数", "${config.layers} 道", config.layers.toFloat(),
            ranges.LAYERS_RANGE.first.toFloat()..ranges.LAYERS_RANGE.last.toFloat(), ranges.LAYERS_RANGE.last - ranges.LAYERS_RANGE.first - 1) {
            onChange(config.copy(layers = Math.round(it)))
        }
        // 画多少跟这三根滑条走：调大了每帧要画的线段更多。
        Text("调大更耗电。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        // 每一种单独记性能开销（用户 11-11「性能一定要分的细一点」）：觉得卡可以只关最费的那种。
        // 每种动效的代价项见 PerformanceCosts.Item.KEY_GAP_LIGHT_*。
        KeyGapLightEventToggle("打字", "按键时光线往四周走。", config.typing, PerformanceCosts.Item.KEY_GAP_LIGHT_TYPING) { onChange(config.copy(typing = it)) }
        KeyGapLightEventToggle("删除", "删除时光线往回收。", config.delete, PerformanceCosts.Item.KEY_GAP_LIGHT_DELETE) { onChange(config.copy(delete = it)) }
        KeyGapLightEventToggle("上屏和发送", "点空格、回车时的光效", config.commit, PerformanceCosts.Item.KEY_GAP_LIGHT_COMMIT) { onChange(config.copy(commit = it)) }
        KeyGapLightEventToggle("切换大小写", "切换大小写、中英、语言和符号页时整块键盘的光效", config.switch, PerformanceCosts.Item.KEY_GAP_LIGHT_SWITCH) { onChange(config.copy(switch = it)) }
        KeyGapLightEventToggle("长按进度", "按住时键边轮廓由内向外增宽显示进度", config.hold, PerformanceCosts.Item.KEY_GAP_LIGHT_HOLD) { onChange(config.copy(hold = it)) }
        KeyGapLightEventToggle("空格移光标", "滑动空格移动光标时的光效", config.space, PerformanceCosts.Item.KEY_GAP_LIGHT_SPACE) { onChange(config.copy(space = it)) }
        KeyGapLightEventToggle("语音音量", "说话时键缝显示音量", config.voice, PerformanceCosts.Item.KEY_GAP_LIGHT_VOICE) { onChange(config.copy(voice = it)) }
    }
}

@Composable
private fun KeyGapLightSlider(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>,
    steps: Int, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.width(8.dp))
            Text(valueText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

/** 整行开关：标题、一行说明、这一种的性能开销、右侧 Switch。 */
@Composable
private fun KeyGapLightEventToggle(title: String, description: String, checked: Boolean,
    costItem: com.kingzcheung.xime.settings.PerformanceCosts.Item, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PerformanceCostNote(costItem)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * 录屏时包含按键音：按键音的从属行，按键音关掉时一起隐藏；默认关。
 * 键名与 FeedbackManager.KEY_SOUND_CAPTURABLE 相同，FeedbackManager 监听这个键即时切换。
 */
@Composable
private fun KeySoundCapturableSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context)
    var capturable by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(prefs.getBoolean("key_sound_capturable", false))
    }
    val onChange: (Boolean) -> Unit = {
        capturable = it
        prefs.edit().putBoolean("key_sound_capturable", it).apply()
    }
    Row(Modifier.settingsSearchAnchor("录屏时包含按键音").fillMaxWidth().toggleable(value = capturable, role = Role.Switch, onValueChange = onChange).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("录屏时包含按键音", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text("录屏时能录到按键音",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = capturable, onCheckedChange = null)
    }
}

/** 按键音色四选一（Rain75 紫薇轴 / 极地狐轴 / 经典音色 / 自定义音效），沿用原有的 key_sound_style 存储键。 */
@Composable
private fun KeySoundStyleSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context)
    val key = com.kingzcheung.xime.service.FeedbackManager.KEY_SOUND_STYLE
    val feedback = androidx.compose.runtime.remember {
        com.kingzcheung.xime.service.FeedbackManager(context.applicationContext).also { it.initialize() }
    }
    androidx.compose.runtime.DisposableEffect(feedback) { onDispose { feedback.release() } }

    // 以前选过已删的「清脆」（crisp）按默认显示，和 FeedbackManager 的处理一致。
    var style by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(com.kingzcheung.xime.service.FeedbackManager.resolveKeySoundStyle(
            prefs.getString(key, null), hardware = false))
    }
    Column(modifier = Modifier.settingsSearchAnchor("按键音色").padding(16.dp)) {
        Text(text = "按键音色", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text(text = "选好立即生效", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(8.dp))
        val rowHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
            // 标题按两行算：「Rain75 紫薇轴」在窄屏要换行才放得下。
            HAPTIC_CARD_TEXT_HEIGHT.toDp() + MaterialTheme.typography.bodyMedium.lineHeight.toDp() * 2
        } + 4.dp + 32.dp + 6.dp + 4.dp
        val options = listOf(
            Triple(com.kingzcheung.xime.service.FeedbackManager.STYLE_MAHJONG, "Rain75 紫薇轴", "▣" to "默认 · 线性轴"),
            Triple(com.kingzcheung.xime.service.FeedbackManager.STYLE_ARCTIC_FOX, "极地狐轴", "◈" to "清脆 · 段落轴"),
            Triple(com.kingzcheung.xime.service.FeedbackManager.STYLE_DEFAULT, "经典音色", "♪" to "屏幕键盘原音"),
            Triple(com.kingzcheung.xime.service.FeedbackManager.STYLE_CUSTOM, "自定义音效", "⊕" to "导入音频文件"),
        )
        options.chunked(2).forEachIndexed { rowIndex, pair ->
            if (rowIndex > 0) Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().height(maxOf(104.dp, rowHeight)),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pair.forEach { (value, label, art) ->
                    IllustratedChoiceCard(
                        label,
                        style == value,
                        onClick = {
                            style = value
                            prefs.edit().putString(key, value).apply()
                            feedback.playKeySound("standard")
                        },
                        modifier = Modifier.weight(1f),
                        tag = "key-sound-style:$value",
                        titleMaxLines = 2,
                    ) {
                        val primary = MaterialTheme.colorScheme.primary
                        Text(art.first, fontSize = 20.sp, lineHeight = 24.sp, color = primary)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            art.second,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = primary,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (style == com.kingzcheung.xime.service.FeedbackManager.STYLE_CUSTOM) {
            Spacer(modifier = Modifier.height(12.dp))
            CustomKeySoundPanel(feedback)
        }
    }
}

@Composable
private fun CustomKeySoundPanel(feedback: com.kingzcheung.xime.service.FeedbackManager) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var slots by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(com.kingzcheung.xime.service.CustomKeySounds.readStatus(context.filesDir))
    }
    var importing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var pendingSlot by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<com.kingzcheung.xime.service.KeySoundSlot?>(null)
    }

    val packPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.kingzcheung.xime.service.CustomKeySounds.importPackFromRecording(context, uri) }
            }
            importing = false
            result.onSuccess { imported ->
                slots = com.kingzcheung.xime.service.CustomKeySounds.readStatus(context.filesDir)
                val msg = if (imported.size >= 4) "已从录音生成 4 个按键音效" else "已导入到普通键"
                com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                kotlinx.coroutines.delay(60)
                feedback.playKeySound("standard")
            }.onFailure { err ->
                com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                    context,
                    "导入音效失败：${err.message ?: "无法解析音频"}",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val slotPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = pendingSlot
        pendingSlot = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.kingzcheung.xime.service.CustomKeySounds.importSlot(context, uri, target) }
            }
            importing = false
            result.onSuccess {
                slots = com.kingzcheung.xime.service.CustomKeySounds.readStatus(context.filesDir)
                com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                    context,
                    "已更新${target.label}音效",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
                kotlinx.coroutines.delay(60)
                feedback.playKeySound(target.id)
            }.onFailure { err ->
                com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                    context,
                    "导入音效失败：${err.message ?: "无法解析音频"}",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "支持 WAV / M4A / MP3 / OGG / FLAC，自动裁除空白并统一响度。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.OutlinedButton(
                onClick = { if (!importing) packPicker.launch(arrayOf("audio/*")) },
                enabled = !importing,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (importing) "正在处理音频…" else "从录音生成整套")
            }
            if (slots.isNotEmpty()) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        com.kingzcheung.xime.service.CustomKeySounds.clearAll(context)
                        slots = emptyMap()
                    },
                    enabled = !importing,
                ) {
                    Text("清除全部")
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        com.kingzcheung.xime.service.KeySoundSlot.entries.forEach { slot ->
            val info = slots[slot]
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(slot.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    if (info != null) {
                        com.kingzcheung.xime.ui.i18n.UntranslatedContent {
                            Text(
                                text = "${info.sourceName} · ${info.durationMs} ms",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val fallbackHint = if (slot == com.kingzcheung.xime.service.KeySoundSlot.STANDARD) {
                            "未导入（暂用 Rain75 紫薇轴）"
                        } else {
                            "未单独设置（跟随普通键）"
                        }
                        Text(
                            text = fallbackHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (info != null) {
                    androidx.compose.material3.TextButton(
                        onClick = { feedback.playKeySound(slot.id) },
                        enabled = !importing,
                    ) {
                        Text("试听")
                    }
                }
                androidx.compose.material3.TextButton(
                    onClick = {
                        if (!importing) {
                            pendingSlot = slot
                            slotPicker.launch(arrayOf("audio/*"))
                        }
                    },
                    enabled = !importing,
                ) {
                    Text(if (info != null) "更换" else "选择音频")
                }
                if (info != null && slot != com.kingzcheung.xime.service.KeySoundSlot.STANDARD) {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            // 设置页和键盘同一个进程：写元数据出错（存储写满）不能让键盘跟着退出。
                            runCatching { com.kingzcheung.xime.service.CustomKeySounds.clearSlot(context, slot) }
                                .onFailure { com.kingzcheung.xime.ui.i18n.UiToast.makeText(context, "重置失败，请检查存储空间", android.widget.Toast.LENGTH_SHORT).show() }
                            slots = com.kingzcheung.xime.service.CustomKeySounds.readStatus(context.filesDir)
                        },
                        enabled = !importing,
                    ) {
                        Text("重置")
                    }
                }
            }
        }
    }
}
