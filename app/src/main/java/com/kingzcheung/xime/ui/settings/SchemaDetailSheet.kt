package com.kingzcheung.xime.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.BuiltinLetterLayouts
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.SchemaMeta
import com.kingzcheung.xime.settings.SchemaSource
import com.kingzcheung.xime.settings.SchemaUninstallImpact
import com.kingzcheung.xime.ui.i18n.Text

/**
 * 方案详情底部抽屉：
 * 集中展示方案来源/状态、输入语言（含「修改语言」）、布局、操作权限（启用/停用/编辑布局/删除布局/安全卸载），
 * 以及默认折叠的「高级信息」（方案 ID、版本、作者、依赖与关联配置文件直达跳转）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SchemaDetailSheet(
    schema: SchemaMeta,
    source: SchemaSource,
    enabled: Boolean,
    isCurrent: Boolean,
    isCompiled: Boolean,
    isBuiltInEnglish: Boolean,
    relatedFiles: Set<String>,
    owningPackageId: String?,
    onDismiss: () -> Unit,
    onToggleEnabled: () -> Unit,
    onSetCurrent: () -> Unit,
    onChooseLanguage: () -> Unit,
    onEditCustomLayout: () -> Unit,
    onDeleteCustomLayout: () -> Unit,
    onCopyBuiltinLayout: () -> Unit,
    onUninstallPackage: () -> Unit,
    onViewRelatedFiles: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        SchemaDetailContent(
            schema = schema,
            source = source,
            enabled = enabled,
            isCurrent = isCurrent,
            isCompiled = isCompiled,
            isBuiltInEnglish = isBuiltInEnglish,
            relatedFiles = relatedFiles,
            owningPackageId = owningPackageId,
            onToggleEnabled = onToggleEnabled,
            onSetCurrent = onSetCurrent,
            onChooseLanguage = onChooseLanguage,
            onEditCustomLayout = onEditCustomLayout,
            onDeleteCustomLayout = onDeleteCustomLayout,
            onCopyBuiltinLayout = onCopyBuiltinLayout,
            onUninstallPackage = onUninstallPackage,
            onViewRelatedFiles = onViewRelatedFiles,
        )
    }
}

/** 方案详情内容主体（可独立用于 BottomSheet 与 Robolectric 多主题渲染验证）。 */
@Composable
internal fun SchemaDetailContent(
    schema: SchemaMeta,
    source: SchemaSource,
    enabled: Boolean,
    isCurrent: Boolean,
    isCompiled: Boolean,
    isBuiltInEnglish: Boolean,
    relatedFiles: Set<String>,
    owningPackageId: String?,
    onToggleEnabled: () -> Unit,
    onSetCurrent: () -> Unit,
    onChooseLanguage: () -> Unit,
    onEditCustomLayout: () -> Unit,
    onDeleteCustomLayout: () -> Unit,
    onCopyBuiltinLayout: () -> Unit,
    onUninstallPackage: () -> Unit,
    onViewRelatedFiles: () -> Unit,
    initialAdvancedExpanded: Boolean = false,
) {
    val info = schema.toSchemaInfo()
    val profile = info.profile
    val isCustomLayout = schema.schemaId.startsWith("custom_pinyin_")
    val isBuiltinLetterLayout = schema.schemaId in BuiltinLetterLayouts.ids
    var advancedExpanded by remember { mutableStateOf(initialAdvancedExpanded) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp)
            .testTag("schema-detail-sheet:${schema.schemaId}"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 顶部标题与来源/状态徽标
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = info.cleanDisplayName,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceBadge(source.label)
                SourceBadge(
                    label = when {
                        isCurrent && isCompiled -> "使用中"
                        enabled -> "已启用"
                        else -> "未启用"
                    },
                    highlighted = isCurrent || enabled,
                )
            }
        }

        // 输入信息卡片
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                DetailInfoRow(
                    label = "输入语言",
                    value = profile.language.displayName,
                    actionLabel = if (schema.languageAssignable && !isBuiltInEnglish) "修改" else null,
                    onClick = if (schema.languageAssignable && !isBuiltInEnglish) onChooseLanguage else null,
                    testTag = "schema-detail-language:${schema.schemaId}",
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                DetailInfoRow(label = "输入方案", value = profile.scheme.displayName)
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                DetailInfoRow(label = "键盘布局", value = profile.layout.displayName)
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                DetailInfoRow(label = "编码示例", value = InputProfiles.schemePreview(profile))
            }
        }

        if (schema.description.isNotBlank()) {
            Text(
                text = schema.description.trim(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 核心操作区（按来源提供精确权限）
        if (!isBuiltInEnglish) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (enabled && isCompiled && !isCurrent) {
                    Button(
                        onClick = onSetCurrent,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("设为当前方案")
                    }
                }
                OutlinedButton(
                    onClick = onToggleEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(if (enabled) "从切换列表移除（停用）" else "启用此方案")
                }

                if (isCustomLayout) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onEditCustomLayout,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("编辑布局")
                        }
                        OutlinedButton(
                            onClick = onDeleteCustomLayout,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("schema-detail-delete-layout:${schema.schemaId}"),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("删除布局")
                        }
                    }
                }

                if (isBuiltinLetterLayout) {
                    OutlinedButton(
                        onClick = onCopyBuiltinLayout,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("创建自定义副本")
                    }
                    Text(
                        text = "内置布局不可删除，停用后即可从切换列表隐藏。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (owningPackageId != null && source == SchemaSource.IMPORTED) {
                    OutlinedButton(
                        onClick = onUninstallPackage,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("schema-detail-uninstall:${schema.schemaId}"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("安全卸载所属方案包")
                    }
                }
            }
        }

        // 高级信息（默认折叠：收纳 ID、版本、作者、依赖及配置文件直达跳转）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .testTag("schema-detail-advanced-toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "高级信息与关联文件",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (advancedExpanded) "收起高级信息" else "展开高级信息",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AnimatedVisibility(visible = advancedExpanded) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        DetailInfoRow(label = "方案 ID", value = schema.schemaId)
                        if (schema.version.isNotBlank()) {
                            DetailInfoRow(label = "版本", value = schema.version)
                        }
                        if (schema.author.isNotBlank()) {
                            DetailInfoRow(label = "作者", value = schema.author)
                        }
                        if (schema.dependencies.isNotEmpty()) {
                            DetailInfoRow(label = "依赖关系", value = schema.dependencies.joinToString("、"))
                        }
                        if (relatedFiles.isNotEmpty()) {
                            DetailInfoRow(
                                label = "关联文件",
                                value = relatedFiles.take(4).joinToString("、") +
                                    if (relatedFiles.size > 4) " 等 ${relatedFiles.size} 个" else "",
                            )
                        }
                        if (!isBuiltInEnglish) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onViewRelatedFiles)
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                                    .testTag("schema-detail-view-files:${schema.schemaId}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "查看关联配置文件",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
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
private fun DetailInfoRow(
    label: String,
    value: String,
    actionLabel: String? = null,
    onClick: (() -> Unit)? = null,
    testTag: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (actionLabel != null && onClick != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * 第三方方案包安全卸载确认弹窗：展示共享依赖、受影响的其他已启用方案及保留的用户数据。
 */
@Composable
internal fun SafePackageUninstallDialog(
    impact: SchemaUninstallImpact,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = if (impact.dependentEnabledSchemas.isNotEmpty()) Icons.Default.Warning else Icons.Default.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(26.dp),
            )
        },
        title = {
            Text(
                text = "卸载「${impact.displayName}」？",
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (impact.dependentEnabledSchemas.isNotEmpty()) {
                    Text(
                        text = "注意：当前已启用的 ${impact.dependentEnabledSchemas.joinToString("、")} 声明依赖此方案包，卸载后可能影响其正常部署。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = buildString {
                        append("将清理此方案包独占的 ${impact.filesToRemove.size} 个文件")
                        if (impact.filesToRemove.isNotEmpty()) {
                            append("（如 ${impact.filesToRemove.take(3).joinToString("、")}")
                            if (impact.filesToRemove.size > 3) append(" 等")
                            append("）")
                        }
                        append("。")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (impact.sharedFilesKept.isNotEmpty()) {
                    Text(
                        text = "有 ${impact.sharedFilesKept.size} 个与其他方案共用的文件会自动保留或还原为原版本，不会破坏其他方案。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "所有个人词库、学习记录与 .custom.yaml 补丁都会保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text("确认卸载")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
