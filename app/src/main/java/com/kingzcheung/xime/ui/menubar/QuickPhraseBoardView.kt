package com.kingzcheung.xime.ui.menubar

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.phrases.QuickPhraseDraft
import com.kingzcheung.xime.phrases.QuickPhraseGroup
import com.kingzcheung.xime.phrases.QuickPhraseItem
import com.kingzcheung.xime.phrases.QuickPhraseState
import com.kingzcheung.xime.phrases.QuickPhraseStore
import com.kingzcheung.xime.ui.common.CompactActionMenu
import com.kingzcheung.xime.ui.common.CompactActionMenuEntry
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.PanelCategoryHeight
import com.kingzcheung.xime.ui.keyboard.PanelCategoryVerticalPadding
import com.kingzcheung.xime.ui.keyboard.frostedKeyColor
import com.kingzcheung.xime.ui.keyboard.keyboardPanelBackground
import com.kingzcheung.xime.ui.settings.idleBorderAlpha
import com.kingzcheung.xime.ui.settings.isNearBlack
import com.kingzcheung.xime.ui.theme.LiquidGlass
import com.kingzcheung.xime.ui.theme.liquidGlassEdge

private data class PhraseMenuAnchor(val item: QuickPhraseItem, val bounds: Rect)

/**
 * 独立常用语面板（彻底与剪贴板隔离）：
 * - 默认自带「常用」分组，首次打开即可直接点击「+ 添加常用语」使用，不混入剪贴板记录、不跳去设置页；
 * - 支持分组管理（面板内新建/重命名/删除）、置顶、拖动排序、快捷码显示与双向同步、前 3 字自动联想开关；
 * - 老用户若此前在剪贴板自定义分组存过常用语，可一键迁入。
 */
@Composable
fun QuickPhraseBoardView(
    onSelectPhrase: (text: String, closeAfter: Boolean) -> Unit,
    onOpenDraftForm: (QuickPhraseDraft) -> Unit,
    onFeedback: (() -> Unit)? = null,
    bottomPaddingDp: Int = 0,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember(context) { QuickPhraseStore.getInstance(context) }
    val state by store.state.collectAsState()
    val legacyClipboardCount = remember(context, state.items.size) {
        if (state.items.isEmpty()) store.countLegacyClipboardGroupItems(context) else 0
    }
    QuickPhraseBoardContent(
        state = state,
        initialGroupId = store.lastGroupId,
        legacyClipboardCount = legacyClipboardCount,
        onGroupSelected = { store.lastGroupId = it },
        onSelectPhrase = { text -> onSelectPhrase(text, state.closeAfterInsert) },
        onAddPhrase = { groupId ->
            val draft = QuickPhraseDraft.Phrase(editId = null, groupId = groupId)
            store.beginDraft(draft)
            onOpenDraftForm(draft)
        },
        onEditPhrase = { item ->
            val draft = QuickPhraseDraft.Phrase(
                editId = item.id,
                groupId = item.groupId,
                initialText = item.text,
                initialCode = item.code,
            )
            store.beginDraft(draft)
            onOpenDraftForm(draft)
        },
        onDeletePhrase = { store.deletePhrase(it.id) },
        onTogglePin = { store.togglePin(it.id) },
        onMoveToGroup = { item, targetGroupId -> store.moveToGroup(item.id, targetGroupId) },
        onReorderGroup = { groupId, orderedIds -> store.reorderInGroup(groupId, orderedIds) },
        onAddGroup = {
            val draft = QuickPhraseDraft.Group(editId = null)
            store.beginDraft(draft)
            onOpenDraftForm(draft)
        },
        onRenameGroup = { group ->
            val draft = QuickPhraseDraft.Group(editId = group.id, initialName = group.name)
            store.beginDraft(draft)
            onOpenDraftForm(draft)
        },
        onDeleteGroup = { store.deleteGroup(it.id) },
        onTogglePrefixSuggest = { store.setPrefixSuggestEnabled(!state.prefixSuggestEnabled) },
        onToggleCloseAfterInsert = { store.setCloseAfterInsert(!state.closeAfterInsert) },
        onImportFromClipboard = {
            val count = store.importFromClipboardGroups(context)
            Toast.makeText(
                context,
                if (count > 0) "已导入 $count 条剪贴板分组常用语" else "没有可导入的新剪贴板分组记录",
                Toast.LENGTH_SHORT,
            ).show()
        },
        onImportFromCustomPhrases = {
            val count = store.importFromCustomPhrases(context)
            Toast.makeText(
                context,
                if (count > 0) "已从「我的短语」导入 $count 条" else "没有可导入的新短语",
                Toast.LENGTH_SHORT,
            ).show()
        },
        onFeedback = onFeedback,
        modifier = modifier.padding(bottom = bottomPaddingDp.dp),
    )
}

@Composable
internal fun QuickPhraseBoardContent(
    state: QuickPhraseState,
    initialGroupId: String = QuickPhraseStore.DEFAULT_GROUP_ID,
    legacyClipboardCount: Int = 0,
    onGroupSelected: (String) -> Unit = {},
    onSelectPhrase: (String) -> Unit,
    onAddPhrase: (groupId: String) -> Unit,
    onEditPhrase: (QuickPhraseItem) -> Unit,
    onDeletePhrase: (QuickPhraseItem) -> Unit,
    onTogglePin: (QuickPhraseItem) -> Unit,
    onMoveToGroup: (QuickPhraseItem, String) -> Unit,
    onReorderGroup: (groupId: String, orderedIds: List<String>) -> Unit,
    onAddGroup: () -> Unit,
    onRenameGroup: (QuickPhraseGroup) -> Unit,
    onDeleteGroup: (QuickPhraseGroup) -> Unit,
    onTogglePrefixSuggest: () -> Unit,
    onToggleCloseAfterInsert: () -> Unit,
    onImportFromClipboard: () -> Unit,
    onImportFromCustomPhrases: () -> Unit,
    onFeedback: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    var chosenGroupId by remember(initialGroupId) { mutableStateOf(initialGroupId) }
    val activeGroup = state.groupById(chosenGroupId)
    val items = remember(state, activeGroup.id) { state.itemsInGroup(activeGroup.id) }

    var sorting by remember(activeGroup.id) { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var itemMenu by remember { mutableStateOf<PhraseMenuAnchor?>(null) }
    var moveMenu by remember { mutableStateOf<PhraseMenuAnchor?>(null) }
    var deletingItem by remember { mutableStateOf<PhraseMenuAnchor?>(null) }
    var deletingGroup by remember { mutableStateOf<QuickPhraseGroup?>(null) }

    val boardCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val moreBounds = remember { arrayOf(Rect.Zero) }
    val cardBounds = remember { mutableMapOf<String, Rect>() }

    fun toLocal(rectInRoot: Rect): Rect {
        val origin = boardCoords[0]?.boundsInRoot()?.topLeft ?: Offset.Zero
        return rectInRoot.translate(-origin)
    }

    fun selectGroup(group: QuickPhraseGroup) {
        chosenGroupId = group.id
        onGroupSelected(group.id)
        sorting = false
        itemMenu = null
        moveMenu = null
        deletingItem = null
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .keyboardPanelBackground(colors.surface)
            .testTag("quick-phrase-board")
            .onGloballyPositioned { boardCoords[0] = it }
    ) {
        val columns = if (maxWidth >= 520.dp) 2 else 1

        Column(Modifier.fillMaxSize()) {
            // 顶栏：仅常用语分组与常用语操作（无剪贴板分类与杂项）
            Row(
                Modifier
                    .fillMaxWidth()
                    .testTag("quick-phrase-controls")
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sorting) {
                    Text(
                        "长按拖动排序「${activeGroup.name}」",
                        color = colors.onSurfaceVariant,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                    )
                    PhraseHeaderAction(
                        icon = Icons.Default.Check,
                        description = "完成排序",
                        label = "完成",
                        tag = "phrases-sort-done",
                        onClick = { onFeedback?.invoke(); sorting = false },
                    )
                } else {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.groups.forEach { group ->
                            val isSelected = group.id == activeGroup.id
                            Box(
                                Modifier
                                    .heightIn(min = PanelCategoryHeight)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (isSelected) frostedKeyColor(colors.secondaryContainer, colors.onSurface, glass)
                                        else Color.Transparent
                                    )
                                    .semantics { selected = isSelected }
                                    .clickable(role = Role.Tab) {
                                        onFeedback?.invoke()
                                        selectGroup(group)
                                    }
                                    .testTag("phrase-group:${group.id}")
                                    .padding(horizontal = 8.dp, vertical = PanelCategoryVerticalPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = group.name,
                                    color = if (isSelected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (items.size >= 2) {
                        PhraseHeaderAction(
                            icon = Icons.Default.SwapVert,
                            description = "排序",
                            tag = "phrases-sort",
                            onClick = { onFeedback?.invoke(); sorting = true },
                        )
                    }
                    PhraseHeaderAction(
                        icon = Icons.Default.Add,
                        description = "添加常用语",
                        tag = "phrases-add",
                        onClick = { onFeedback?.invoke(); onAddPhrase(activeGroup.id) },
                    )
                    PhraseHeaderAction(
                        icon = Icons.Default.MoreHoriz,
                        description = "更多操作",
                        tag = "phrases-more",
                        modifier = Modifier.onGloballyPositioned { moreBounds[0] = it.boundsInRoot() },
                        onClick = { onFeedback?.invoke(); moreMenuOpen = !moreMenuOpen },
                    )
                }
            }

            // 内容区：支持左右轻扫切换分组
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipboardCategorySwipe(!sorting && !moreMenuOpen && itemMenu == null && moveMenu == null && deletingItem == null && deletingGroup == null) { delta ->
                        val idx = state.groups.indexOfFirst { it.id == activeGroup.id }.coerceAtLeast(0)
                        val clamped = minOf(maxOf(idx + delta, 0), maxOf(state.groups.lastIndex, 0))
                        state.groups.getOrNull(clamped)?.let { target ->
                            if (target.id != activeGroup.id) selectGroup(target)
                        }
                    }
            ) {
                if (sorting) {
                    QuickPhraseSortList(
                        items = items,
                        onSave = { orderedIds -> onReorderGroup(activeGroup.id, orderedIds) },
                    )
                } else if (items.isEmpty()) {
                    QuickPhraseEmptyState(
                        groupName = activeGroup.name,
                        legacyClipboardCount = legacyClipboardCount,
                        onAdd = { onFeedback?.invoke(); onAddPhrase(activeGroup.id) },
                        onImportLegacy = { onFeedback?.invoke(); onImportFromClipboard() },
                    )
                } else {
                    LazyVerticalStaggeredGrid(
                        columns = StaggeredGridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize().testTag("quick-phrase-list"),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalItemSpacing = 6.dp,
                    ) {
                        items(items, key = { it.id }) { item ->
                            QuickPhraseCard(
                                item = item,
                                onClick = {
                                    onFeedback?.invoke()
                                    onSelectPhrase(item.text)
                                },
                                onLongClick = {
                                    val rect = cardBounds[item.id]?.let(::toLocal) ?: Rect.Zero
                                    itemMenu = PhraseMenuAnchor(item, rect)
                                },
                                modifier = Modifier.onGloballyPositioned { cardBounds[item.id] = it.boundsInRoot() },
                            )
                        }
                    }
                }
            }
        }

        // 单条长按/更多操作菜单
        itemMenu?.let { anchor ->
            val item = anchor.item
            val actions = buildList {
                add(LongPressMenuEntry(Icons.Default.PushPin, if (item.pinned) "取消置顶" else "置顶") {
                    onTogglePin(item)
                })
                add(LongPressMenuEntry(Icons.Default.Edit, "编辑") {
                    onEditPhrase(item)
                })
                add(LongPressMenuEntry(Icons.Default.Folder, "移动分组") {
                    moveMenu = anchor
                })
                add(LongPressMenuEntry(Icons.Default.DeleteOutline, "删除", colors.error) {
                    deletingItem = anchor
                })
            }
            LongPressMenuOverlay(
                anchor = anchor.bounds,
                occupiedBounds = emptyList(),
                onDismiss = { itemMenu = null },
                menuItems = actions,
                highlightCorner = 12.dp,
                tag = "phrase-item-menu",
            )
        }

        // 移动分组子菜单
        moveMenu?.let { anchor ->
            val item = anchor.item
            val actions = buildList {
                state.groups.forEach { group ->
                    val current = group.id == item.groupId
                    add(
                        LongPressMenuEntry(
                            if (current) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            group.name,
                            tag = "phrase-move:${group.id}",
                        ) {
                            onMoveToGroup(item, group.id)
                        }
                    )
                }
                add(LongPressMenuEntry(Icons.Default.CreateNewFolder, "新建分组") { onAddGroup() })
            }
            LongPressMenuOverlay(
                anchor = anchor.bounds,
                occupiedBounds = emptyList(),
                onDismiss = { moveMenu = null },
                menuItems = actions,
                title = "移动到分组",
                highlightCorner = 12.dp,
                tag = "phrase-move-menu",
            )
        }

        // 删除单条确认
        deletingItem?.let { anchor ->
            val actions = listOf(
                CompactActionMenuEntry(Icons.Default.DeleteOutline, "删除", colors.error, tag = "phrase-confirm-delete") {
                    onDeletePhrase(anchor.item)
                },
                CompactActionMenuEntry(Icons.Default.Close, "取消", tag = "phrase-cancel-delete") {},
            )
            LongPressMenuOverlay(
                anchor = anchor.bounds,
                occupiedBounds = emptyList(),
                onDismiss = { deletingItem = null },
                menuItems = actions,
                title = "删除这条常用语？",
                message = if (anchor.item.code.isNotEmpty()) "同步到「我的短语」的快捷码 ${anchor.item.code} 也会一起移除。" else null,
                highlightCorner = 12.dp,
                tag = "phrase-delete-confirm",
            )
        }

        // 删除分组确认
        deletingGroup?.let { group ->
            val actions = listOf(
                CompactActionMenuEntry(Icons.Default.DeleteOutline, "删除分组", colors.error, tag = "phrase-confirm-delete-group") {
                    onDeleteGroup(group)
                },
                CompactActionMenuEntry(Icons.Default.Close, "取消") {},
            )
            LongPressMenuOverlay(
                anchor = toLocal(moreBounds[0]),
                occupiedBounds = emptyList(),
                onDismiss = { deletingGroup = null },
                menuItems = actions,
                title = "删除分组「${group.name}」？",
                message = "分组里的常用语不会丢失，会自动移入「常用」。",
                highlightCorner = 12.dp,
                tag = "phrase-delete-group-confirm",
            )
        }

        // 顶栏「…」更多菜单
        if (moreMenuOpen) {
            val actions = buildList {
                add(CompactActionMenuEntry(Icons.Default.CreateNewFolder, "新建分组", tag = "phrases-new-group") {
                    onAddGroup()
                })
                if (activeGroup.id != QuickPhraseStore.DEFAULT_GROUP_ID) {
                    add(CompactActionMenuEntry(Icons.Default.Edit, "重命名「${activeGroup.name}」", tag = "phrases-rename-group") {
                        onRenameGroup(activeGroup)
                    })
                    add(CompactActionMenuEntry(Icons.Default.DeleteOutline, "删除分组「${activeGroup.name}」", colors.error, tag = "phrases-delete-group") {
                        deletingGroup = activeGroup
                    })
                }
                add(
                    CompactActionMenuEntry(
                        if (state.prefixSuggestEnabled) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        "打前 3 字自动联想常用语",
                        tag = "phrases-toggle-prefix",
                    ) { onTogglePrefixSuggest() }
                )
                add(
                    CompactActionMenuEntry(
                        if (state.closeAfterInsert) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        "上屏后自动关闭",
                        tag = "phrases-toggle-close",
                    ) { onToggleCloseAfterInsert() }
                )
                add(CompactActionMenuEntry(Icons.Default.ImportExport, "从「我的短语」导入", tag = "phrases-import-custom") {
                    onImportFromCustomPhrases()
                })
                add(CompactActionMenuEntry(Icons.Default.Folder, "从旧剪贴板分组导入", tag = "phrases-import-clipboard") {
                    onImportFromClipboard()
                })
                add(CompactActionMenuEntry(Icons.Default.Close, "关闭菜单") {})
            }
            CompactActionMenu(
                anchor = toLocal(moreBounds[0]),
                entries = actions,
                onDismiss = { moreMenuOpen = false },
                occupiedBounds = emptyList(),
                preferSide = false,
                minWidthFraction = 0.52f,
                tag = "phrases-more-menu",
            )
        }
    }
}

@Composable
private fun QuickPhraseEmptyState(
    groupName: String,
    legacyClipboardCount: Int,
    onAdd: () -> Unit,
    onImportLegacy: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "「$groupName」里还没有常用语",
            color = colors.onSurfaceVariant,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.size(4.dp))
        Text(
            "独立保存，清空剪贴板不影响；可设快捷码或打前 3 字自动联想",
            color = colors.onSurfaceVariant.copy(alpha = 0.78f),
            fontSize = 12.sp,
        )
        Spacer(Modifier.size(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(frostedKeyColor(colors.secondaryContainer, colors.onSurface, glass))
                    .clickable(role = Role.Button, onClick = onAdd)
                    .testTag("phrases-empty-add")
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(16.dp), tint = colors.onSecondaryContainer)
                Spacer(Modifier.width(4.dp))
                Text("添加常用语", color = colors.onSecondaryContainer, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (legacyClipboardCount > 0) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .border(0.8.dp, colors.onSurfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                        .clickable(role = Role.Button, onClick = onImportLegacy)
                        .testTag("phrases-empty-import-legacy")
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "从旧剪贴板导入 ($legacyClipboardCount)",
                        color = colors.onSurface,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickPhraseCard(
    item: QuickPhraseItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val liquid = LiquidGlass.surfacesOn()
    val cardColor = phraseCardColor()
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(frostedKeyColor(cardColor, colors.onSurface, glass))
            .then(
                if (liquid) Modifier.liquidGlassEdge(12.dp)
                else Modifier.border(
                    0.5.dp,
                    colors.onSurface.copy(alpha = if (colors.surface.isNearBlack()) idleBorderAlpha(colors.surface) else 0.08f),
                    shape,
                )
            )
            .testTag("phrase-card:${item.id}")
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = "更多操作",
            )
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (item.pinned) {
                Icon(
                    Icons.Default.PushPin,
                    contentDescription = "已置顶",
                    modifier = Modifier.size(14.dp).padding(end = 2.dp),
                    tint = colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(4.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.text,
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.code.isNotEmpty()) {
                    Spacer(Modifier.size(4.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.onSurface.copy(alpha = 0.08f))
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = item.code,
                            color = colors.onSurfaceVariant,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(
                Modifier
                    .size(28.dp, 34.dp)
                    .clickable(role = Role.Button, onClick = onLongClick)
                    .testTag("phrase-card-more:${item.id}"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.MoreVert, "更多操作", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QuickPhraseSortList(
    items: List<QuickPhraseItem>,
    onSave: (List<String>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val rowColor = phraseCardColor()
    val byId = remember(items) { items.associateBy { it.id } }
    val drag = rememberDragOrder(items.map { it.id }, onSave)
    val rows = drag.order.mapNotNull(byId::get)
    LazyColumn(
        Modifier.fillMaxSize().testTag("quick-phrase-sort-list"),
        state = drag.list,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(rows, key = { it.id }) { item ->
            val dragging = drag.dragging == item.id
            val shape = RoundedCornerShape(12.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(dragOrderItem(drag, item.id))
                    .clip(shape)
                    .background(if (dragging) androidx.compose.ui.graphics.lerp(rowColor, colors.primary, 0.2f) else rowColor)
                    .border(if (dragging) 2.dp else 0.dp, if (dragging) colors.primary else Color.Transparent, shape)
                    .heightIn(min = 42.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                    modifier = Modifier.weight(1f),
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.code.isNotEmpty()) {
                    Text(
                        text = item.code,
                        color = colors.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
                Icon(Icons.Default.DragIndicator, "长按拖动", Modifier.size(20.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun PhraseHeaderAction(
    icon: ImageVector,
    description: String,
    tag: String,
    onClick: () -> Unit,
    label: String? = null,
    modifier: Modifier = Modifier,
) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .heightIn(min = PanelCategoryHeight)
            .widthIn(min = 28.dp)
            .clip(RoundedCornerShape(6.dp))
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, description, Modifier.size(16.dp), tint = color)
        if (label != null) {
            Text(label, color = color, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, modifier = Modifier.padding(start = 2.dp))
        }
    }
}

@Composable
private fun phraseCardColor(): Color {
    val colors = MaterialTheme.colorScheme
    val keyColor = com.kingzcheung.xime.ui.theme.LocalKeyboardPalette.current?.key?.takeIf { it.alpha > 0.05f }
    if (keyColor != null && kotlin.math.abs(keyColor.luminance() - colors.surface.luminance()) > 0.04f) {
        return keyColor.copy(alpha = 1f)
    }
    val dark = colors.surface.luminance() < 0.5f
    return androidx.compose.ui.graphics.lerp(colors.surface, colors.onSurface, if (dark) 0.10f else 0.06f).copy(alpha = 1f)
}
