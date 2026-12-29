package com.kingzcheung.xime.ui.menubar

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.*
import com.kingzcheung.xime.ui.common.wheelScroll
import com.kingzcheung.xime.ui.keyboard.keyboardPanelBackground
import com.kingzcheung.xime.ui.keyboard.keyboardPhysicalMetrics
import com.kingzcheung.xime.ui.keyboard.CALIBRATED_QWERTY_PITCH_MM
import com.kingzcheung.xime.ui.settings.ChoiceRowSpacing
import com.kingzcheung.xime.ui.settings.LayoutPreviewChoices
import com.kingzcheung.xime.ui.settings.ProfileChoiceRow
import com.kingzcheung.xime.ui.settings.chosenFill
import com.kingzcheung.xime.ui.settings.idleBorderAlpha
import com.kingzcheung.xime.ui.settings.isNearBlack
import com.kingzcheung.xime.ui.theme.liquidGlassEdge
import com.kingzcheung.xime.viewmodel.SchemaSwitchUiState

/** Language stays unchanged; layout/encoding selectors expose installed combinations. */
@Composable
fun SchemaListView(
    schemas: List<SchemaInfo>, currentSchemaId: String,
    backgroundColor: Color, accentColor: Color, keyTextColor: Color, keyBgColor: Color,
    onSelectSchema: (String) -> Unit,
    modifier: Modifier = Modifier, availableSchemas: List<SchemaInfo> = schemas,
    /** 点了布局（不是方案）：手写开着时要回到所选的键盘布局。 */
    onSelectLayout: (String) -> Unit = onSelectSchema,
    /**
     * 键盘里为 true：读装着的方案，方案一行和「语言与方案」列同一份（[SchemaPicking]）——关着的五笔、仓颉、
     * 注音等也列出，点了启用（用户 11-22：设置里有，键盘面板里没有）。
     */
    listInstalled: Boolean = false,
    /** 点了关着的方案：面板先收起，启用和部署在后台做完再换上。 */
    onClose: () -> Unit = {},
    /** 当前方案在 Rime `switches` 里定义的开关（含全角/半角及第三方自定义开关，对应 F4 方案选单）。 */
    schemaSwitches: List<SchemaSwitchUiState> = emptyList(),
    /** 点击某个方案开关时立即切换状态，不收起面板，方便连续调整多个开关。 */
    onToggleSchemaSwitch: ((SchemaSwitchUiState) -> Unit)? = null,
) {
    val context = LocalContext.current
    val all = InputModes.available((schemas + availableSchemas).distinctBy { it.schemaId })
        .filter { it.profile.mode == InputMode.KEYBOARD }
    val current = all.firstOrNull { it.schemaId == currentSchemaId }
    var layoutId by remember(currentSchemaId, current?.profile) { mutableStateOf(current?.profile?.layout?.id) }
    // 方案一行和设置页同一个来源、同一个函数：只列当前布局能打字的方案；别的布局才有的方案（注音、笔画）从布局一行进。
    val switchable = (schemas + availableSchemas).map { it.schemaId }.toSet()
    val installed by produceState<Pair<List<SchemaInfo>, List<String>>?>(null, listInstalled) {
        if (listInstalled) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            SchemaManager.discoverSchemas(context).map { it.toSchemaInfo() } to SchemaManager.getEnabledSchemas(context)
        }
    }
    val pool = InputModes.ordered(context, installed?.let { (found, enabled) ->
        SchemaPicking.offered((all + found).distinctBy { it.schemaId }, enabled + switchable)
    } ?: all)
    val schemes = current?.let { SchemaPicking.schemeRow(pool, it) }.orEmpty()
    // 布局一行也按同一份方案列（只有启用的方案），和设置页一样。
    val poolEntries = pool.filter { current != null && it.profile.mode == InputMode.KEYBOARD && it.profile.language == current.profile.language }
    // 关着的方案：和设置页一样启用并部署，好了键盘自动换上；面板先收起，不用等。
    val enableOff: (SchemaInfo) -> Unit = { entry ->
        android.widget.Toast.makeText(context, "正在启用${entry.schemeLabel}，预计几秒后生效",
            android.widget.Toast.LENGTH_SHORT).show()
        SchemaPicking.enableAndPick(context, entry.schemaId, entry.profile.language) { ok ->
            if (!ok) android.widget.Toast.makeText(context, "方案部署失败，到「已安装的方案」点「重新部署(修复)」可看原因",
                android.widget.Toast.LENGTH_LONG).show()
        }
        onClose()
    }
    BoxWithConstraints(modifier.fillMaxWidth().keyboardPanelBackground(backgroundColor).testTag("input-profile-panel")) {
    val density = LocalDensity.current
    val display = LocalView.current.display
    val configuration = LocalConfiguration.current
    val targetCellDp = remember(context, display, configuration, density.density) {
        keyboardPhysicalMetrics(context, display, density.density)?.dpFromMillimeters(CALIBRATED_QWERTY_PITCH_MM)
    }
    // 分体键盘与正常 26 键错位一致；预览随「三行错位」设置。
    val qwertyStagger = com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences.current.let {
        com.kingzcheung.xime.ui.keyboard.resolvedQwertyStagger(it.qwertyStagger, it.qwertyStaggerCustom,
            ((maxWidth.value - 16f) / 10f).coerceAtLeast(0f), targetCellDp)
    }
    val visibleSwitches = remember(schemaSwitches, onToggleSchemaSwitch, current?.profile?.engineProfile) {
        if (onToggleSchemaSwitch == null || current?.profile?.engineProfile !is EngineProfile.Rime) emptyList()
        else schemaSwitches.filter { it.states.isNotEmpty() && (it.name.isNotEmpty() || it.options.isNotEmpty()) }
    }
    val typography = MaterialTheme.typography
    // Both rows share the actual content height; no independent preview/text caps
    // that leave the scheme row tiny and most of a tall panel unused.
    val (layoutHeight, schemeHeight, switchHeight) = with(density) {
        val schemeHeight = maxOf(48.dp,
            typography.labelSmall.lineHeight.toDp() + typography.bodyMedium.lineHeight.toDp() + 6.dp)
        val layoutLabelHeight = typography.labelLarge.lineHeight.toDp() + 4.dp
        val minimum = maxOf(schemeHeight, layoutLabelHeight + 24.dp)
        val switchRowHeight = if (visibleSwitches.isNotEmpty()) {
            maxOf(34.dp, typography.labelLarge.lineHeight.toDp() + 14.dp)
        } else 0.dp
        // 12dp 上下边距 + 7dp 首条分割线 + (开关行 + 7dp 第二条分割线)
        val switchReserve = if (visibleSwitches.isNotEmpty()) switchRowHeight + 7.dp else 0.dp
        val available = if (constraints.hasBoundedHeight) maxHeight - 19.dp - switchReserve else minimum * 2.5f
        // Keep 60:40 except when a short panel needs the scheme's minimum touch/text height.
        val bottom = (available * .4f).coerceAtLeast(schemeHeight)
        Triple((available - bottom).coerceAtLeast(minimum), bottom, switchRowHeight)
    }
    Column(Modifier.fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 6.dp)) {
        if (current == null) {
            Text("正在读取当前输入方式…", color = keyTextColor)
        } else {
            val menu = LayoutMenuPreferences.observe(current.profile.language)
            val layouts = menu.shown(menu.ordered(InputProfileSelection.layoutRow(poolEntries, pool)))
            val switches = layouts.associate { it.id to InputProfileSelection.switchLayout(poolEntries, current, it.id, pool) }
            LayoutPreviewChoices(layouts, current.profile.language, layoutId,
                "profile-layout-list", itemTagPrefix = "panel-layout:",
                unavailableIds = switches.filterValues { it?.keepsScheme == false }.keys,
                unavailableNotes = InputProfileSelection.unavailableNotes(current, switches),
                rowHeight = layoutHeight,
                qwertyPreviewStagger = qwertyStagger,
                onManage = {
                    context.startActivity(Intent(context, com.kingzcheung.xime.CustomLayoutActivity::class.java)
                        .putExtra(com.kingzcheung.xime.CustomLayoutActivity.EXTRA_LANGUAGE, current.profile.language.id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                },
                containerColor = keyBgColor, contentColor = keyTextColor, accentColor = accentColor) { id ->
                layoutId = id
                // This is an explicit combination choice, not a layout rebind: one tap switches,
                // keeping the current scheme when the layout offers it (拼音 26 → 拼音 14).
                // 布局没有当前方案（小鹤双拼 → 九键）时照样切换，但要说出换成了什么方案。
                switches[id]?.let { switch ->
                    if (!switch.keepsScheme) layouts.firstOrNull { it.id == id }?.let { layout ->
                        android.widget.Toast.makeText(context, InputProfileSelection.switchHint(layout, current, switch.entry),
                            android.widget.Toast.LENGTH_LONG).show()
                    }
                    LetterLayouts.selectFor(context, switch.entry, id)
                    if (switch.entry.schemaId in switchable) onSelectLayout(switch.entry.schemaId) else enableOff(switch.entry)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 3.dp), color = keyTextColor.copy(alpha = .15f))
            ProfileChoiceRow("方案", "profile-scheme-list",
                schemes.map { it.schemaId to it.schemeLabel },
                currentSchemaId, itemTagPrefix = "panel-scheme:",
                previews = schemes.associate { it.schemaId to InputProfiles.schemePreview(it.profile) },
                rowHeight = schemeHeight,
                containerColor = keyBgColor, contentColor = keyTextColor, accentColor = accentColor,
                onManage = {
                    // 设置已开着（从键盘齿轮进的、或正在设置页里打字）时，只带 NEW_TASK 的同一个 Intent
                    // 只会把旧页面拉到前面、收不到 onNewIntent，看起来就是点了没反应；和齿轮、长按菜单走同一个入口。
                    context.startActivity(com.kingzcheung.xime.service.settingsActivityIntent(context,
                        com.kingzcheung.xime.ui.settings.SettingsRoutes.Schema))
                }) { id ->
                if (id in switchable) onSelectSchema(id)
                else schemes.firstOrNull { it.schemaId == id }?.let(enableOff)
            }
            if (visibleSwitches.isNotEmpty() && onToggleSchemaSwitch != null) {
                HorizontalDivider(Modifier.padding(vertical = 3.dp), color = keyTextColor.copy(alpha = .15f))
                SchemaSwitchRow(
                    switches = visibleSwitches,
                    containerColor = keyBgColor,
                    contentColor = keyTextColor,
                    accentColor = accentColor,
                    rowHeight = switchHeight,
                    onToggle = onToggleSchemaSwitch,
                )
            }
        }
    }
    }
}

internal fun schemaSwitchKey(sw: SchemaSwitchUiState): String =
    sw.name.ifEmpty { sw.options.joinToString(",") }.ifEmpty { sw.states.joinToString("/") }

internal sealed interface SwitchPresentation {
    val semanticCurrent: String
    val semanticNext: String

    /** 双态对等切换（如 中|英、简|繁、全角|半角、第三方双态项）：胶囊内左右分段，当前态内嵌高亮。 */
    data class PairToggle(
        val firstLabel: String,
        val secondLabel: String,
        val selectedSide: Int,
        override val semanticCurrent: String,
        override val semanticNext: String,
    ) : SwitchPresentation

    /** 单功能开/关（如 表情、辅码单字）：带状态圆点的胶囊，开启时主题色高亮。 */
    data class FeatureToggle(
        val label: String,
        val enabled: Boolean,
        override val semanticCurrent: String,
        override val semanticNext: String,
    ) : SwitchPresentation

    /** 三态及以上循环选项（第三方方案 options 组）：显示当前态与紧凑进度圆点。 */
    data class MultiCycle(
        val currentLabel: String,
        val currentIndex: Int,
        val totalCount: Int,
        override val semanticCurrent: String,
        override val semanticNext: String,
    ) : SwitchPresentation
}

private fun normalizeSwitchText(raw: String): String = buildString(raw.length) {
    for (c in raw.trim()) {
        append(if (c in '\uFF01'..'\uFF5E') (c.code - 0xFEE0).toChar() else c)
    }
}

/**
 * 把底层 Rime `switches` 映射为统一的面板展示：
 * 去掉雾凇源方案里的骷髅头（💀/😄）、全角字母（Ａ）、语义不清的「正常/单字」以及方向相反的简繁/全半角，
 * 第三方自定义开关保留其原有文案。
 */
internal fun presentSchemaSwitch(sw: SchemaSwitchUiState): SwitchPresentation {
    val cleaned = sw.states.map(::normalizeSwitchText)
    val idx = minOf(maxOf(sw.currentIndex, 0), maxOf(cleaned.size - 1, 0))
    return when (sw.name) {
        "ascii_mode" -> {
            val english = idx > 0
            val first = cleaned.getOrNull(0).orEmpty()
            val (left, right, cur, next) = when {
                first in setOf("中", "中文") -> arrayOf("中", "英", if (english) "英文" else "中文", if (english) "中文" else "英文")
                cleaned.size >= 2 -> arrayOf(cleaned[0], cleaned[1], cleaned[idx], cleaned[1 - idx])
                else -> arrayOf("中", "英", if (english) "英文" else "中文", if (english) "中文" else "英文")
            }
            SwitchPresentation.PairToggle(left, right, if (english) 1 else 0, cur, next)
        }
        "traditionalization", "zh_trad", "zh_tw" -> {
            val trad = idx > 0
            SwitchPresentation.PairToggle(
                firstLabel = "简", secondLabel = "繁",
                selectedSide = if (trad) 1 else 0,
                semanticCurrent = if (trad) "繁体" else "简体",
                semanticNext = if (trad) "简体" else "繁体",
            )
        }
        "simplification" -> {
            // 仓颉/速成默认 states = [繁, 简]（0=繁, 1=简），统一映射为左简右繁，与其他中文方案保持一致。
            val inverted = cleaned.firstOrNull()?.contains("繁") == true
            val trad = if (inverted) idx == 0 else idx > 0
            SwitchPresentation.PairToggle(
                firstLabel = "简", secondLabel = "繁",
                selectedSide = if (trad) 1 else 0,
                semanticCurrent = if (trad) "繁体" else "简体",
                semanticNext = if (trad) "简体" else "繁体",
            )
        }
        "full_shape", "ascii_punct" -> {
            // 中文默认全角标点放在左侧，与「中|英」「简|繁」默认态都在左侧对齐。
            val isFull = cleaned.getOrNull(idx)?.contains("全") ?: (idx > 0)
            SwitchPresentation.PairToggle(
                firstLabel = "全角", secondLabel = "半角",
                selectedSide = if (isFull) 0 else 1,
                semanticCurrent = if (isFull) "全角标点" else "半角标点",
                semanticNext = if (isFull) "半角标点" else "全角标点",
            )
        }
        "emoji" -> {
            val on = idx > 0
            SwitchPresentation.FeatureToggle(
                label = "表情",
                enabled = on,
                semanticCurrent = if (on) "候选表情已开启" else "候选表情已关闭",
                semanticNext = if (on) "关闭候选表情" else "开启候选表情",
            )
        }
        "search_single_char" -> {
            val on = idx > 0
            SwitchPresentation.FeatureToggle(
                label = "辅码单字",
                enabled = on,
                semanticCurrent = if (on) "辅码单字优先已开启" else "辅码单字优先已关闭",
                semanticNext = if (on) "关闭辅码单字优先" else "开启辅码单字优先",
            )
        }
        "extended_charset" -> {
            val ext = idx > 0
            SwitchPresentation.PairToggle(
                firstLabel = "常用", secondLabel = "扩展",
                selectedSide = if (ext) 1 else 0,
                semanticCurrent = if (ext) "扩展字集" else "常用字集",
                semanticNext = if (ext) "常用字集" else "扩展字集",
            )
        }
        else -> when {
            cleaned.size == 2 -> SwitchPresentation.PairToggle(
                firstLabel = cleaned[0],
                secondLabel = cleaned[1],
                selectedSide = idx,
                semanticCurrent = cleaned[idx],
                semanticNext = cleaned[1 - idx],
            )
            cleaned.size >= 3 -> {
                val nextIdx = (idx + 1) % cleaned.size
                SwitchPresentation.MultiCycle(
                    currentLabel = cleaned[idx],
                    currentIndex = idx,
                    totalCount = cleaned.size,
                    semanticCurrent = cleaned[idx],
                    semanticNext = cleaned[nextIdx],
                )
            }
            else -> SwitchPresentation.FeatureToggle(
                label = cleaned.firstOrNull().orEmpty(),
                enabled = idx > 0,
                semanticCurrent = cleaned.firstOrNull().orEmpty(),
                semanticNext = "",
            )
        }
    }
}

@Composable
private fun SchemaSwitchRow(
    switches: List<SchemaSwitchUiState>,
    containerColor: Color,
    contentColor: Color,
    accentColor: Color,
    rowHeight: Dp,
    onToggle: (SchemaSwitchUiState) -> Unit,
) {
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    Row(
        Modifier.fillMaxWidth().testTag("profile-switch-list"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.kingzcheung.xime.ui.i18n.Text(
            "开\n关",
            color = contentColor.copy(alpha = .75f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 2,
        )
        LazyRow(
            Modifier.weight(1f).wheelScroll(list).testTag("profile-switch-list:list"),
            state = list,
            horizontalArrangement = Arrangement.spacedBy(ChoiceRowSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(switches, key = ::schemaSwitchKey) { sw ->
                val presentation = remember(sw) { presentSchemaSwitch(sw) }
                val tag = "panel-switch:${schemaSwitchKey(sw)}"
                SchemaSwitchChip(
                    presentation = presentation,
                    tag = tag,
                    containerColor = containerColor,
                    contentColor = contentColor,
                    accentColor = accentColor,
                    rowHeight = rowHeight,
                    onClick = { onToggle(sw) },
                )
            }
        }
    }
}

@Composable
private fun SchemaSwitchChip(
    presentation: SwitchPresentation,
    tag: String,
    containerColor: Color,
    contentColor: Color,
    accentColor: Color,
    rowHeight: Dp,
    onClick: () -> Unit,
) {
    val active = presentation is SwitchPresentation.FeatureToggle && presentation.enabled
    val liquid = !active && com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn()
    val corner = 12.dp
    val outerShape = RoundedCornerShape(corner)
    val semanticsModifier = Modifier
        .height(rowHeight)
        .testTag(tag)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics {
            stateDescription = presentation.semanticCurrent
            contentDescription = if (presentation.semanticNext.isNotEmpty()) {
                "${presentation.semanticCurrent}，点击切换为${presentation.semanticNext}"
            } else presentation.semanticCurrent
        }

    Surface(
        shape = outerShape,
        border = if (liquid) null else BorderStroke(
            if (active) 1.5.dp else 1.dp,
            if (active) accentColor else contentColor.copy(alpha = idleBorderAlpha(containerColor)),
        ),
        color = if (active) chosenFill(containerColor, accentColor) else containerColor,
    ) {
        Box(
            Modifier
                .then(if (liquid) Modifier.liquidGlassEdge(corner) else Modifier)
                .then(semanticsModifier),
            contentAlignment = Alignment.Center,
        ) {
            when (presentation) {
                is SwitchPresentation.PairToggle -> {
                    val innerShape = RoundedCornerShape(9.dp)
                    val activePillFill = if (containerColor.isNearBlack()) Color.Transparent
                        else accentColor.copy(alpha = .22f).compositeOver(containerColor)
                    val activePillBorder = if (containerColor.isNearBlack()) accentColor
                        else accentColor.copy(alpha = .55f)
                    Row(
                        Modifier.fillMaxHeight().padding(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PairSegment(
                            text = presentation.firstLabel,
                            selected = presentation.selectedSide == 0,
                            shape = innerShape,
                            selectedFill = activePillFill,
                            selectedBorder = activePillBorder,
                            contentColor = contentColor,
                        )
                        PairSegment(
                            text = presentation.secondLabel,
                            selected = presentation.selectedSide == 1,
                            shape = innerShape,
                            selectedFill = activePillFill,
                            selectedBorder = activePillBorder,
                            contentColor = contentColor,
                        )
                    }
                }
                is SwitchPresentation.FeatureToggle -> {
                    Row(
                        Modifier.fillMaxHeight().padding(horizontal = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .then(
                                    if (presentation.enabled) Modifier.background(accentColor)
                                    else Modifier.border(1.5.dp, contentColor.copy(alpha = .45f), CircleShape)
                                )
                        )
                        com.kingzcheung.xime.ui.i18n.Text(
                            text = presentation.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (presentation.enabled) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = contentColor.copy(alpha = if (presentation.enabled) 1f else .85f),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                is SwitchPresentation.MultiCycle -> {
                    Row(
                        Modifier.fillMaxHeight().padding(horizontal = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        com.kingzcheung.xime.ui.i18n.Text(
                            text = presentation.currentLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = contentColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                            repeat(presentation.totalCount.coerceAtMost(6)) { i ->
                                Box(
                                    Modifier
                                        .size(if (i == presentation.currentIndex) 5.dp else 4.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (i == presentation.currentIndex) accentColor
                                            else contentColor.copy(alpha = .28f)
                                        )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairSegment(
    text: String,
    selected: Boolean,
    shape: RoundedCornerShape,
    selectedFill: Color,
    selectedBorder: Color,
    contentColor: Color,
) {
    Box(
        Modifier
            .fillMaxHeight()
            .clip(shape)
            .then(
                if (selected) Modifier.background(selectedFill).border(1.dp, selectedBorder, shape)
                else Modifier
            )
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        com.kingzcheung.xime.ui.i18n.Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = contentColor.copy(alpha = if (selected) 1f else .46f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
