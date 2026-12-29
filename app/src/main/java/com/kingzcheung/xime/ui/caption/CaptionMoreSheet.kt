package com.kingzcheung.xime.ui.caption

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.model.ModelDownloadState
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.theme.MaterialLevel
import com.kingzcheung.xime.ui.theme.VisualStyles
import com.kingzcheung.xime.ui.theme.visualMaterial
import kotlinx.coroutines.launch

/**
 * 「更多」悬浮弹出卡片：使用真正的 [ModalBottomSheet] 承载独立四角圆角悬浮卡片，
 * 上下滑动时卡片整体外框与内容自然联动（下拉跟手关闭、小屏/横屏在固定头部下顺畅滚动），
 * 并在标准手机竖屏下以清晰的卡片层级一屏完整呈现所有控制项。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreSheet(
    controller: CaptionController,
    onDismiss: () -> Unit,
    onPickLanguage: () -> Unit,
    onPickSource: () -> Unit,
    onPickModel: () -> Unit,
    onSave: () -> Unit,
    onSearch: () -> Unit,
    onNewSegment: () -> Unit,
    onExit: () -> Unit,
) {
    val dark = MaterialTheme.colorScheme.onSurface.luminance() > 0.5f
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun closeAnimated() {
        scope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // Keep status-bar inset outside the sheet (see SettingsSheetInsets) so sheet height never drifts while dragging.
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        sheetMaxWidth = 540.dp,
        shape = RoundedCornerShape(0.dp),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = if (dark) 0.58f else 0.36f),
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        // Detached floating card container: tapping the outer breathing margin also dismisses the sheet.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = ::closeAnimated)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            MoreMenuCard(
                controller = controller,
                onDismiss = ::closeAnimated,
                onPickLanguage = onPickLanguage,
                onPickSource = onPickSource,
                onPickModel = onPickModel,
                onSave = onSave,
                onSearch = onSearch,
                onNewSegment = onNewSegment,
                onExit = onExit,
                modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            )
        }
    }
}

@Immutable
private class MoreCardPalette(
    val dark: Boolean,
    val cardBg: Color,
    val cardBorder: Color,
    val groupBg: Color,
    val groupBorder: Color,
    val tileBg: Color,
    val trackBg: Color,
    val activeBg: Color,
    val activeContent: Color,
    val divider: Color,
    val handle: Color,
    val closeBg: Color,
    val dangerBg: Color,
    val dangerContent: Color,
    val iconBadgeBg: Color,
)

@Composable
private fun rememberMoreCardPalette(): MoreCardPalette {
    val colors = MaterialTheme.colorScheme
    val cardBg = captionDialogColor()
    val dark = colors.onSurface.luminance() > 0.5f
    return remember(colors, cardBg, dark) {
        val groupBg = if (dark) Color.White.copy(alpha = 0.068f).compositeOver(cardBg)
            else Color.Black.copy(alpha = 0.042f).compositeOver(cardBg)
        val tileBg = if (dark) Color.White.copy(alpha = 0.088f).compositeOver(cardBg)
            else Color.White.copy(alpha = 0.88f).compositeOver(groupBg)
        val trackBg = if (dark) Color.Black.copy(alpha = 0.34f).compositeOver(groupBg)
            else Color.Black.copy(alpha = 0.068f).compositeOver(cardBg)
        // Pure-black dark theme maps primaryContainer to #29292B (too close to the card surface);
        // fall back to primary with guaranteed readable text so the active pill always stands out clearly.
        val richContainer = contrast(colors.primaryContainer, trackBg) >= 1.7f &&
            contrast(colors.primaryContainer, cardBg) >= 1.35f
        val activeBg = if (richContainer) colors.primaryContainer else colors.primary
        val activeContent = if (richContainer) colors.onPrimaryContainer
            else if (activeBg.luminance() > 0.5f) Color(0xFF111111) else Color.White
        MoreCardPalette(
            dark = dark,
            cardBg = cardBg,
            cardBorder = if (dark) Color.White.copy(alpha = 0.13f) else Color.Black.copy(alpha = 0.08f),
            groupBg = groupBg,
            groupBorder = if (dark) Color.White.copy(alpha = 0.065f) else Color.Black.copy(alpha = 0.055f),
            tileBg = tileBg,
            trackBg = trackBg,
            activeBg = activeBg,
            activeContent = activeContent,
            divider = colors.onSurface.copy(alpha = if (dark) 0.085f else 0.07f),
            handle = colors.onSurface.copy(alpha = if (dark) 0.24f else 0.18f),
            closeBg = colors.onSurface.copy(alpha = if (dark) 0.10f else 0.07f),
            dangerBg = if (dark) Color(0xFFFF6B6B).copy(alpha = 0.14f) else colors.error.copy(alpha = 0.09f),
            dangerContent = if (dark) Color(0xFFFF7A7A) else colors.error,
            iconBadgeBg = colors.primary.copy(alpha = if (dark) 0.16f else 0.11f),
        )
    }
}

/**
 * Standalone floating card content (drawn inside [MoreSheet] and reusable in Robolectric render tests).
 */
@Composable
internal fun MoreMenuCard(
    controller: CaptionController,
    onDismiss: () -> Unit,
    onPickLanguage: () -> Unit,
    onPickSource: () -> Unit,
    onPickModel: () -> Unit,
    onSave: () -> Unit,
    onSearch: () -> Unit,
    onNewSegment: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val palette = rememberMoreCardPalette()
    val scrollState = rememberScrollState()
    val paused = controller.status == CaptionController.Status.Paused

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = palette.cardBg,
        contentColor = colors.onSurface,
        shadowElevation = 18.dp,
        border = BorderStroke(1.dp, palette.cardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .visualMaterial(VisualStyles.current, 28.dp, level = MaterialLevel.FLOATING),
        ) {
            // Sticky header: drag handle + title + pause/resume status pill + circular close button.
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(width = 36.dp, height = 4.dp).clip(CircleShape).background(palette.handle))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "字幕设置",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    // Live listening/paused action pill in header so it stays reachable at any scroll offset.
                    Surface(
                        onClick = {
                            if (paused) controller.resume() else controller.pause()
                            onDismiss()
                        },
                        shape = RoundedCornerShape(50),
                        color = if (paused) palette.activeBg else palette.groupBg,
                        contentColor = if (paused) palette.activeContent else colors.onSurface,
                        border = if (paused) null else BorderStroke(1.dp, palette.groupBorder),
                    ) {
                        Row(
                            modifier = Modifier.height(34.dp).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (paused) "继续听" else "暂停",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(palette.closeBg)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (scrollState.value > 0) {
                    HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
                }
            }

            // Scrollable body: wraps tightly when content fits on screen, scrolls smoothly on short/landscape screens
            // with a soft bottom fade when more content lies below.
            val fadeBottom = scrollState.canScrollForward
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .then(
                        if (fadeBottom) {
                            Modifier
                                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                .drawWithContent {
                                    drawContent()
                                    val edge = 22.dp.toPx().coerceAtMost(size.height / 4f)
                                    val start = ((size.height - edge) / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                    drawRect(
                                        brush = Brush.verticalGradient(start to Color.Black, 1f to Color.Transparent),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                        } else Modifier
                    )
                    .verticalScroll(scrollState)
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Group 1: Audio input & speech recognition.
                val hasLanguage = CaptionLanguage.supported.size > 1
                val hasSource = CaptionCapture.supported
                val modelChoices = controller.modelChoices(controller.language)
                val missing = optionalModels(controller)
                if (hasLanguage || hasSource || modelChoices.isNotEmpty() || missing.isNotEmpty()) {
                    InsetGroupCard(palette) {
                        if (hasLanguage || hasSource) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (hasLanguage) {
                                    SelectorTile(
                                        icon = Icons.Rounded.Translate,
                                        label = "语言",
                                        value = controller.language.label,
                                        palette = palette,
                                        modifier = Modifier.weight(1f),
                                        onClick = onPickLanguage,
                                    )
                                }
                                if (hasSource) {
                                    SelectorTile(
                                        icon = if (controller.source == CaptionSource.Mic) Icons.Rounded.Mic else Icons.Rounded.Smartphone,
                                        label = "声音来源",
                                        value = forDevice(sourceLabel(controller.source), context),
                                        palette = palette,
                                        modifier = Modifier.weight(1f),
                                        onClick = onPickSource,
                                    )
                                }
                            }
                        }
                        if (modelChoices.isNotEmpty()) {
                            if (hasLanguage || hasSource) GroupDivider(palette)
                            val inUse = controller.modelInUse(controller.language)
                            val modelLabel = (modelChoices.firstOrNull { it.id == inUse }?.label ?: "选择")
                                .let { if (controller.chosenModel(controller.language) == null) "自动 · $it" else it }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onPickModel)
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("识别模型", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = modelLabel,
                                    fontSize = 13.sp,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant.copy(alpha = 0.7f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (missing.isNotEmpty()) {
                            if (hasLanguage || hasSource || modelChoices.isNotEmpty()) GroupDivider(palette)
                            val busy = missing.firstOrNull { it.state is ModelDownloadState.Downloading }
                            if (busy != null) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("正在下载：${busy.what}", fontSize = 13.sp, color = colors.onSurfaceVariant)
                                    LinearProgressIndicator(
                                        progress = { (busy.state as ModelDownloadState.Downloading).progress },
                                        modifier = Modifier.fillMaxWidth().clip(CircleShape),
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { missing.forEach { it.download() } }
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "下载增强模型：${missing.joinToString("、") { it.what }}（${missing.sumOf { it.megabytes }} MB）",
                                        fontSize = 13.sp,
                                        color = colors.primary,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                // Group 2: Display size, speaker separation, and layout mode (kept together so their coupling is obvious).
                InsetGroupCard(palette) {
                    // Font size (controls both the caption page and the background floating/call bar live).
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("字幕大小", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                                Text("同时控制字幕页与后台悬浮字幕", fontSize = 12.sp, color = colors.onSurfaceVariant)
                            }
                            Surface(shape = RoundedCornerShape(50), color = palette.trackBg) {
                                Text(
                                    text = "${CaptionController.FONT_LABEL[controller.fontLevel]} · ${CaptionController.FONT_SP[controller.fontLevel]}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        }
                        CaptionSegmentedTrack(
                            options = CaptionController.FONT_LABEL.indices.toList(),
                            selected = controller.fontLevel,
                            label = { CaptionController.FONT_LABEL[it] },
                            fontSizeFor = { idx -> (13 + idx).coerceAtMost(17).sp },
                            palette = palette,
                            onSelect = { controller.chooseFont(it) },
                        )
                    }
                    GroupDivider(palette)
                    // Speaker separation switch directly above layout mode.
                    CardSwitchRow(
                        title = "区分说话人",
                        hint = if (controller.separateSpeakers) "按声音分人并标名字，会多占一点算力"
                            else "关着时不分人、不标名字，出字更快更准",
                        checked = controller.separateSpeakers,
                        onCheckedChange = { controller.chooseSeparateSpeakers(it) },
                    )
                    AnimatedVisibility(
                        visible = controller.separateSpeakers && controller.speakerModelReady,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("说话人数", fontSize = 13.sp, color = colors.onSurfaceVariant)
                            CaptionSegmentedTrack(
                                options = (0..CaptionController.PEOPLE_MAX).toList(),
                                selected = controller.people,
                                label = { if (it == 0) "自动" else "$it" },
                                weightFor = { if (it == 0) 1.5f else 1f },
                                height = 34.dp,
                                palette = palette,
                                modifier = Modifier.weight(1f),
                                onSelect = { controller.choosePeople(it) },
                            )
                        }
                    }
                    GroupDivider(palette)
                    // Layout mode: coupled with speaker separation (picking 分人对话/时间轴 turns speaker separation on).
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("显示样式", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (!controller.separateSpeakers) "未分人时连贯显示，点分人自动开启"
                                    else controller.display.hint,
                                fontSize = 12.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                            )
                        }
                        CaptionSegmentedTrack(
                            options = CaptionDisplay.entries,
                            selected = controller.display,
                            label = { it.label },
                            muted = { !controller.separateSpeakers && it != CaptionDisplay.CONTINUOUS },
                            palette = palette,
                            onSelect = { controller.chooseDisplay(it) },
                        )
                    }
                }

                // Group 3: Background floating captions & line count.
                InsetGroupCard(palette) {
                    val openAccessibility: () -> Unit = {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                            com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                                context,
                                "打开“CyIME 通话字幕”后回到这里",
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                    CardSwitchRow(
                        title = "离开字幕页后继续显示",
                        hint = if (controller.callCaptionEnabled) "切到其他应用仍浮在屏幕上，拖动可记位置"
                            else "需在系统无障碍里打开“CyIME 通话字幕”，通话也可用",
                        checked = controller.floatOn && controller.callCaptionEnabled,
                        onCheckedChange = { on ->
                            controller.chooseFloat(on)
                            if (on && !controller.callCaptionEnabled) openAccessibility()
                        },
                    )
                    GroupDivider(palette)
                    val barLines = CaptionBarLines.get(context)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "悬浮和通话时显示",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        CaptionSegmentedTrack(
                            options = CaptionBarLines.CHOICES,
                            selected = barLines,
                            label = CaptionBarLines::label,
                            height = 36.dp,
                            palette = palette,
                            modifier = Modifier.width(128.dp),
                            onSelect = { CaptionBarLines.set(context, it) },
                        )
                    }
                }

                // Group 4: Transcript actions (vertical icon+label tiles so no label ever truncates) + exit row.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionTile("保存和分享", Icons.Rounded.Save, palette, Modifier.weight(1f), onSave)
                    ActionTile("搜索", Icons.Rounded.Search, palette, Modifier.weight(1f), onSearch)
                    ActionTile("新开一段", Icons.Rounded.Add, palette, Modifier.weight(1f), onNewSegment)
                }

                Surface(
                    onClick = onExit,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = palette.dangerBg,
                    contentColor = palette.dangerContent,
                ) {
                    Row(
                        modifier = Modifier.height(46.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("退出字幕", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun InsetGroupCard(palette: MoreCardPalette, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = palette.groupBg,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(0.5.dp, palette.groupBorder),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun GroupDivider(palette: MoreCardPalette) {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp),
        thickness = 0.5.dp,
        color = palette.divider,
    )
}

@Composable
private fun SelectorTile(
    icon: ImageVector,
    label: String,
    value: String,
    palette: MoreCardPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = palette.tileBg,
        contentColor = colors.onSurface,
        border = BorderStroke(0.5.dp, palette.groupBorder),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 54.dp).padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(palette.iconBadgeBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1)
                Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun CardSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            Text(hint, fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun <T> CaptionSegmentedTrack(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    palette: MoreCardPalette,
    modifier: Modifier = Modifier,
    height: Dp = 40.dp,
    weightFor: (T) -> Float = { 1f },
    fontSizeFor: (T) -> TextUnit = { 14.sp },
    muted: (T) -> Boolean = { false },
    onSelect: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val outerShape = RoundedCornerShape(13.dp)
    val innerShape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(outerShape)
            .background(palette.trackBg)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (option in options) {
            val isSelected = option == selected
            val isMuted = !isSelected && muted(option)
            val bg by animateColorAsState(
                targetValue = if (isSelected) palette.activeBg else Color.Transparent,
                animationSpec = tween(160),
                label = "segBg",
            )
            val fg by animateColorAsState(
                targetValue = when {
                    isSelected -> palette.activeContent
                    isMuted -> colors.onSurfaceVariant.copy(alpha = 0.62f)
                    else -> colors.onSurface.copy(alpha = 0.84f)
                },
                animationSpec = tween(160),
                label = "segFg",
            )
            Box(
                modifier = Modifier
                    .weight(weightFor(option))
                    .height(height - 6.dp)
                    .clip(innerShape)
                    .background(bg)
                    .selectable(selected = isSelected, role = Role.RadioButton) { onSelect(option) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(option),
                    fontSize = fontSizeFor(option),
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = fg,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ActionTile(
    label: String,
    icon: ImageVector,
    palette: MoreCardPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = palette.groupBg,
        contentColor = colors.onSurface,
        border = BorderStroke(0.5.dp, palette.groupBorder),
    ) {
        Column(
            modifier = Modifier.height(62.dp).padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(5.dp))
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
