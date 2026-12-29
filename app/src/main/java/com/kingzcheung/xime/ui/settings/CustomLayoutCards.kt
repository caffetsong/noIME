package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.settings.CustomKeyboardLayout
import com.kingzcheung.xime.settings.DoublePinyinSchemes
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.keyboard.ShiftKeyIcons

/**
 * 解析哪些方案或语言当前正在使用某个自定义布局（纯函数，用于卡片状态与删除影响确认弹窗）。
 */
object CustomLayoutUsageResolver {
    fun usedByLabels(
        layoutId: String,
        currentSchema: String,
        enabledSchemas: Collection<String>,
        letterLanguages: Collection<InputLanguage>,
    ): List<String> {
        val result = linkedSetOf<String>()
        if (currentSchema == layoutId || layoutId in enabledSchemas) {
            result.add("拼音")
        }
        val currentBase = DoublePinyinSchemes.layoutOf(currentSchema)
        if (currentBase == layoutId) {
            result.add("双拼")
        } else if (enabledSchemas.any { DoublePinyinSchemes.layoutOf(it) == layoutId }) {
            result.add("双拼")
        }
        for (lang in letterLanguages) {
            result.add(lang.displayName)
        }
        return result.toList()
    }

    fun statusSummary(usedBy: List<String>, isCurrent: Boolean = false): String = when {
        usedBy.isEmpty() -> "未使用"
        isCurrent -> "${usedBy.joinToString("、")}正在使用"
        else -> "${usedBy.joinToString("、")}已启用"
    }
}

/**
 * 可视化自定义布局卡片：标题 + 使用状态 + 实时迷你键盘预览 + 底部「编辑布局 / 删除」双操作栏 + 「更多」菜单。
 */
@Composable
internal fun CustomLayoutPreviewCard(
    layout: CustomKeyboardLayout,
    usedBy: List<String>,
    isCurrent: Boolean = false,
    enabled: Boolean = true,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onViewFiles: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val inUse = usedBy.isNotEmpty()
    val statusText = CustomLayoutUsageResolver.statusSummary(usedBy, isCurrent = isCurrent || inUse)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom-layout-card:${layout.id}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 顶部：名称 + 使用状态 + ⋮ 更多菜单
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = layout.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (inUse) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        enabled = enabled,
                        modifier = Modifier.testTag("custom-layout-more:${layout.id}"),
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "更多操作",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("重命名") },
                            onClick = { menuOpen = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text("创建副本") },
                            onClick = { menuOpen = false; onCopy() },
                        )
                        DropdownMenuItem(
                            text = { Text("查看配置文件") },
                            onClick = { menuOpen = false; onViewFiles() },
                        )
                        DropdownMenuItem(
                            text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; onDelete() },
                        )
                    }
                }
            }

            // 中部：实时迷你键盘排列预览
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled, onClick = onEdit)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                MiniatureLayoutPreview(layout = layout)
            }

            Spacer(Modifier.height(6.dp))
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )

            // 底部双按钮：编辑布局 | 删除
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clickable(enabled = enabled, onClick = onEdit)
                        .testTag("custom-layout-edit:${layout.id}"),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "编辑布局",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                VerticalDivider(
                    modifier = Modifier.height(22.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clickable(enabled = enabled, onClick = onDelete)
                        .testTag("custom-layout-delete:${layout.id}"),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "删除",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/**
 * 内置特色布局卡片（QWJRTK / Cyletix10 / Colemak / Typewise / ClearFlow）：
 * 明确标注「内置」来源，提供启停开关与「创建自定义副本」，避免用户误以为缺失删除按钮。
 */
@Composable
internal fun BuiltinLayoutPreviewCard(
    layout: CustomKeyboardLayout,
    enabledInMenu: Boolean,
    isCurrent: Boolean,
    busy: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onCopyToCustom: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("builtin-layout-card:${layout.id}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = layout.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        SourceBadge("内置")
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = when {
                            isCurrent -> "当前正在使用 · 内置布局不可删除"
                            enabledInMenu -> "已启用 · 关闭开关即可隐藏"
                            else -> "未启用 · 开启后可在键盘切换栏使用"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = enabledInMenu,
                    enabled = !busy,
                    onCheckedChange = onToggleEnabled,
                    colors = settingsSwitchColors(),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                MiniatureLayoutPreview(layout = layout, compact = true)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onCopyToCustom, enabled = !busy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("创建自定义副本")
                }
            }
        }
    }
}

/** 通用来源小徽标（内置 / 已导入 / 自定义 / 使用中）。 */
@Composable
internal fun SourceBadge(
    label: String,
    highlighted: Boolean = false,
) {
    val bg = if (highlighted) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHighest
    val fg = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * 迷你键盘预览图：按真实按键行与字母分布等比绘制，兼容 26 键、合并键、Typewise 蜂窝与 ClearFlow 5×6。
 */
@Composable
internal fun MiniatureLayoutPreview(
    layout: CustomKeyboardLayout,
    compact: Boolean = false,
) {
    val rows = remember(layout.rows) { layout.typingRows() }
    val moved = remember(layout) { layout.movedLetters() }
    val showSideKeys = rows.size == 3 && !layout.specialGrid && layout.mergedGroups.isEmpty()
    val keyHeight = when {
        rows.size >= 5 -> 24.dp
        rows.size == 4 -> 26.dp
        compact -> 28.dp
        else -> 32.dp
    }
    val keyShape = RoundedCornerShape(6.dp)
    val keyBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val sideKeyBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val accentBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    val keyFg = MaterialTheme.colorScheme.onSurface
    val accentFg = MaterialTheme.colorScheme.onPrimaryContainer

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        rows.forEachIndexed { rowIndex, row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val addSides = showSideKeys && rowIndex == 2
                if (addSides) {
                    Box(
                        modifier = Modifier
                            .weight(1.35f)
                            .height(keyHeight)
                            .clip(keyShape)
                            .background(sideKeyBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = ShiftKeyIcons.Off,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                row.forEach { cell ->
                    val emphasized = (layout.redVowels && cell.any { it in "aeiou" }) ||
                        (layout.redMoved && cell.any { it in moved })
                    val keyWeight = (layout.widths[cell] ?: cell.length.toFloat()).coerceIn(0.6f, 3f)
                    Box(
                        modifier = Modifier
                            .weight(keyWeight)
                            .height(keyHeight)
                            .clip(keyShape)
                            .background(if (emphasized) accentBg else keyBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (cell.length == 2) "${cell[0]} ${cell[1]}" else cell,
                            fontSize = if (cell.length >= 2) 11.sp else 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (emphasized) accentFg else keyFg,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (addSides) {
                    Box(
                        modifier = Modifier
                            .weight(1.35f)
                            .height(keyHeight)
                            .clip(keyShape)
                            .background(sideKeyBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 「+ 新建布局」底部描边按钮（与目标视觉稿对齐）。 */
@Composable
internal fun AddCustomLayoutButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("custom-layout-add-button"),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
    ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("新建布局", style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * 安全删除自定义布局确认框：明确列出受影响方案、回退默认 26 键策略，并保证保留个人词库和学习记录。
 */
@Composable
internal fun DeleteCustomLayoutDialog(
    layoutName: String,
    usedBy: List<String>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(26.dp),
            )
        },
        title = {
            Text(
                text = "删除「$layoutName」？",
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (usedBy.isNotEmpty()) {
                        "${usedBy.joinToString("、")}正在使用此布局。删除后将自动切换到默认 26 键布局。"
                    } else {
                        "删除后将从自定义布局和输入方案列表中移除。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "个人词库和学习记录会保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.testTag("confirm-delete-custom-layout"),
            ) {
                Text("删除布局")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

/** 快速重命名自定义布局弹窗。 */
@Composable
internal fun RenameCustomLayoutDialog(
    currentName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftName by remember(currentName) { mutableStateOf(currentName) }
    val trimmed = draftName.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名布局", fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = draftName,
                onValueChange = { draftName = it.take(32) },
                label = { Text("布局名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(trimmed) },
                enabled = trimmed.isNotEmpty() && trimmed != currentName,
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
