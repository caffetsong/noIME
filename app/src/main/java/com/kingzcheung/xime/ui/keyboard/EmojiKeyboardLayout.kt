package com.kingzcheung.xime.ui.keyboard

import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import com.kingzcheung.xime.settings.SettingsPreferences
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.data.EmojiCategory
import com.kingzcheung.xime.data.EmojiData
import com.kingzcheung.xime.data.ExpressionPanelMemory
import com.kingzcheung.xime.data.RecentUsageStore
import com.kingzcheung.xime.keyboard.KeyboardDimensions
import com.kingzcheung.xime.plugin.ExtensionManager
import com.kingzcheung.xime.plugin.core.api.PluginResultItem
import com.kingzcheung.xime.ui.common.wheelPages
import com.kingzcheung.xime.ui.theme.CyMotion
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun EmojiKeyboardLayout(
    onEmojiSelect: (String) -> Unit,
    onImageEmojiSelect: ((String) -> Unit)? = null,
    onBack: () -> Unit,
    backgroundColor: Color,
    textColor: Color,
    accentColor: Color,
    bottomPaddingDp: Int = 0,
    modifier: Modifier = Modifier,
    onHapticFeedback: (() -> Unit)? = null,
    onDeleteFace: ((String?) -> String?)? = null,
    pickedKaomoji: ArrayDeque<String> = remember { ArrayDeque() },
    onAction: (String) -> Unit = { if (it == "delete") onEmojiSelect(it) },
    onKeyPressDown: ((String) -> Unit)? = null,
    onKeyRelease: ((String) -> Unit)? = null,
    enterKeyText: String = "回车",
    keyBgColor: Color = textColor.copy(alpha = .08f),
    specialKeyBackgroundColor: Color = textColor.copy(alpha = .12f),
    specialKeyTextColor: Color = textColor,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    /** 打开表情搜索（键盘上方的搜索框，同剪贴板搜索）；null 时没有搜索按钮。 */
    onOpenSearch: (() -> Unit)? = null,
    /** 打开「添加颜文字」键盘输入框；null 时在面板内展开单行输入框（预览与测试用）。 */
    onAddPersonalKaomoji: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // 上次在 Emoji 还是颜文字，打开回到那里。
    var faces by remember { mutableStateOf(ExpressionPanelMemory.kaomojiMode(context)) }
    val chooseFaces: (Boolean) -> Unit = { value ->
        faces = value
        ExpressionPanelMemory.setKaomojiMode(context, value)
    }
    BoxWithConstraints(modifier.fillMaxSize().keyboardPanelBackground(backgroundColor).padding(bottom = bottomPaddingDp.dp)) {
        val bottom = QwertyBottomRowWeights.Standard
        val actionWidth = (maxWidth * (bottom.enter / bottom.total)).coerceIn(48.dp, 88.dp)
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (faces) KaomojiKeyboard(onEmojiSelect, textColor = textColor, accentColor = accentColor,
                    onCategoryFeedback = onHapticFeedback, picked = pickedKaomoji,
                    onAddPersonalKaomoji = onAddPersonalKaomoji)
                else EmojiContent(onEmojiSelect, onImageEmojiSelect, backgroundColor, keyBgColor, textColor,
                    accentColor, onHapticFeedback, onOpenSearch, onBack)
            }
            Column(Modifier.width(actionWidth).fillMaxHeight().testTag("expression-actions")) {
                val cell = Modifier.fillMaxWidth().weight(1f)
                PanelDeleteKey(
                    onSelect = { action ->
                        if (faces) pickedKaomoji.clear()
                        onAction(action)
                    },
                    onDeleteWhole = if (!faces || onDeleteFace == null) null else ({
                        val last = pickedKaomoji.lastOrNull()
                        val removed = onDeleteFace(last)
                        if (last != null && removed == last) pickedKaomoji.removeLast() else pickedKaomoji.clear()
                    }),
                    onKeyPressDown = onKeyPressDown, onKeyRelease = onKeyRelease, onHapticFeedback = onHapticFeedback,
                    backgroundColor = specialKeyBackgroundColor, iconColor = specialKeyTextColor,
                    shadowEnabled = shadowEnabled, shadowElevation = shadowElevation, shadowShapeRadius = shadowShapeRadius,
                    modifier = cell, tag = "expression-delete",
                )
                val frostedGlass = LocalKeyboardInputPreferences.current.frostedGlass
                val panelColor = com.kingzcheung.xime.ui.theme.LocalKeyboardPalette.current?.surface ?: backgroundColor
                val activeModeColors = activeModeKeyColors(
                    functionBackground = specialKeyBackgroundColor,
                    functionForeground = specialKeyTextColor,
                    accent = accentColor,
                    panel = panelColor,
                    config = frostedGlass,
                )
                for (kaomoji in listOf(false, true)) {
                    val active = faces == kaomoji
                    val label = if (kaomoji) "颜文字" else "Emoji"
                    val tag = if (kaomoji) "expression-kaomoji" else "expression-emoji"
                    KeyButton(text = label, onClick = { chooseFaces(kaomoji) },
                        onPress = { if (onKeyPressDown != null) onKeyPressDown("mode_change") else onHapticFeedback?.invoke() },
                        onRelease = { onKeyRelease?.invoke("mode_change") },
                        backgroundColor = if (active) activeModeColors.background else specialKeyBackgroundColor,
                        textColor = if (active) activeModeColors.foreground else specialKeyTextColor,
                        fontSize = 14.sp,
                        shadowEnabled = shadowEnabled, shadowElevation = shadowElevation, shadowShapeRadius = shadowShapeRadius,
                        directFill = active,
                        modifier = cell.testTag(tag).semantics(mergeDescendants = true) {
                            selected = active
                            role = Role.Tab
                            onClick { chooseFaces(kaomoji); true }
                        })
                }
                ActionKeyButton(text = enterKeyText, onClick = { onAction("enter") },
                    onPress = { if (onKeyPressDown != null) onKeyPressDown("enter") else onHapticFeedback?.invoke() },
                    onRelease = { onKeyRelease?.invoke("enter") },
                    backgroundColor = specialKeyBackgroundColor, textColor = specialKeyTextColor,
                    shadowEnabled = shadowEnabled, shadowElevation = shadowElevation, shadowShapeRadius = shadowShapeRadius,
                    modifier = cell.testTag("expression-enter").semantics { onClick { onAction("enter"); true } })
            }
        }
    }
}

@Composable
private fun EmojiContent(
    onEmojiSelect: (String) -> Unit,
    onImageEmojiSelect: ((String) -> Unit)?,
    backgroundColor: Color,
    keyBgColor: Color,
    textColor: Color,
    accentColor: Color,
    onHapticFeedback: (() -> Unit)?,
    onOpenSearch: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var returnAfterPick by remember { mutableStateOf(SettingsPreferences.isEmojiReturnAfterPickEnabled(context)) }
    fun pick(value: String, commit: (String) -> Unit = onEmojiSelect) {
        commit(value)
        if (returnAfterPick) onBack()
    }
    val clipboardManager = remember { ClipboardManager.getInstance(context) }
    val allCategories by ExtensionManager.emojiCategoriesFlow.collectAsStateWithLifecycle()
    var recentEmojis by remember {
        mutableStateOf(RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_EMOJIS))
    }
    // One category strip for built-ins and plugins, in exactly the pager's order.
    // The mode buttons stay fixed while the categories scroll.
    val categories = remember(allCategories, recentEmojis) {
        listOf(EmojiCategory(name = "最近使用", icon = "🕘", emojis = recentEmojis)) +
            allCategories.filter { !it.isPlugin } + allCategories.filter { it.isPlugin }
    }
    // 打开时回到上次看的那一页（11-29）；没记过、或那一页的插件已经卸掉时：有最近使用就停在「最近使用」，
    // 还没有记录才去第一个内置分类（笑脸）。
    val savedPage = remember { ExpressionPanelMemory.emojiPage(context) }
    val savedIndex = remember { ExpressionPanelMemory.indexOf(categories.map(ExpressionPanelMemory::emojiPageKey), savedPage) }
    val startOnRecent = remember { recentEmojis.isNotEmpty() }
    val initialPage = savedIndex ?: if (!startOnRecent && categories.size > 1) 1 else 0
    val pager = rememberPagerState(initialPage = initialPage, pageCount = { categories.size })
    var initialCategoryChosen by remember { mutableStateOf(savedIndex != null || startOnRecent || categories.size > 1) }
    // 上次停在插件的分类、插件的分类还没读出来：读出来时再跳过去；这之前手动换过页就不跳了。
    var savedPagePending by remember { mutableStateOf(savedPage != null && savedIndex == null) }
    val tabs = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(categories.size) {
        if (!initialCategoryChosen && categories.size > 1) {
            pager.scrollToPage(1)
            initialCategoryChosen = true
        }
    }
    LaunchedEffect(categories) {
        if (!savedPagePending) return@LaunchedEffect
        ExpressionPanelMemory.indexOf(categories.map(ExpressionPanelMemory::emojiPageKey), savedPage)?.let {
            pager.scrollToPage(it)
            savedPagePending = false
        }
    }
    LaunchedEffect(pager.settledPage) {
        if (savedPagePending && pager.settledPage != initialPage) savedPagePending = false
        if (!savedPagePending) categories.getOrNull(pager.settledPage)?.let {
            ExpressionPanelMemory.setEmojiPage(context, ExpressionPanelMemory.emojiPageKey(it))
        }
    }
    LaunchedEffect(pager.currentPage, categories.size) {
        if (tabs.layoutInfo.visibleItemsInfo.isNotEmpty() &&
            tabs.layoutInfo.visibleItemsInfo.none { it.index == pager.currentPage })
            tabs.animateScrollToItem(pager.currentPage.coerceAtMost(categories.lastIndex))
    }
    // 长按可加肤色的表情：在格子上方弹出原色 + 5 种肤色；点按仍是原表情。
    var tonePicker by remember { mutableStateOf<SkinTonePicker?>(null) }
    val panelCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    LaunchedEffect(pager.currentPage) { tonePicker = null }
    // 正在「最近使用」页上点时只记下来，不立刻重排，免得表情在手指下面换位置；离开这一页再刷新。
    LaunchedEffect(pager.settledPage) {
        if (pager.settledPage != 0) recentEmojis = RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_EMOJIS)
    }
    val recordRecent: (String) -> Unit = { emoji ->
        val updated = RecentUsageStore.record(context, RecentUsageStore.KEY_RECENT_EMOJIS, emoji)
        if (pager.settledPage != 0) recentEmojis = updated
    }
    Column(Modifier.fillMaxSize().onPlaced { panelCoords[0] = it }) {
        // 分类栏在上面（他 12-13）：表情从上面工具栏打开，操作就放上面；从下面键打开的符号、数字面板栏在下面。
        // 12-05 合入时照符号面板挪到了底部，改回来。栏高占 1/4，和右列第一个键（删除）对齐。
        ExpressionPanelBar(textColor, Modifier.weight(1f)) {
            val iconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
            ExpressionIconAction(
                com.kingzcheung.xime.ui.theme.ThemeIcons.lock(returnAfterPick, iconStyle)
                    ?: if (returnAfterPick) Icons.Filled.LockOpen else Icons.Filled.Lock,
                if (returnAfterPick) "选完 Emoji 回打字键盘" else "锁定在表情页",
                if (returnAfterPick) accentColor else textColor, Modifier.testTag("emoji-lock")) {
                onHapticFeedback?.invoke()
                returnAfterPick = !returnAfterPick
                SettingsPreferences.setEmojiReturnAfterPickEnabled(context, returnAfterPick)
            }
            // 搜索放在分类最前面（11-29「像 Gboard 那样」），点了换成键盘上方的搜索框。
            onOpenSearch?.let { open ->
                ExpressionIconAction(
                    com.kingzcheung.xime.ui.theme.ThemeIcons.search(iconStyle) ?: Icons.Default.Search,
                    "搜索表情", textColor,
                    Modifier.testTag("emoji-search"), onClick = open)
            }
            LazyRow(Modifier.weight(1f).wheelPages(pager).testTag("emoji-categories"), state = tabs,
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                itemsIndexed(categories) { index, category ->
                    val samePlugin = category.isPlugin && categories.count { it.isPlugin && it.pluginId == category.pluginId } > 1
                    val label = if (index == 0) "最近" else if (category.isPlugin) {
                        if (samePlugin) category.name else category.pluginIcon?.text ?: category.icon
                    } else category.icon
                    // Asset-only plugin icons keep their image; the category name is
                    // always exposed for accessibility and multi-category plugins.
                    val asset = category.pluginIcon?.assetName.takeIf { category.isPlugin && !samePlugin }
                    if (asset != null) {
                        Box(Modifier.size(32.dp).testTag("emoji-category:$index").clip(RoundedCornerShape(8.dp))
                            .background(if (index == pager.currentPage) accentColor.copy(alpha = .22f) else Color.Transparent)
                            .tolerantClick { onHapticFeedback?.invoke(); scope.launch { pager.animateScrollToPage(index) } }
                            .padding(4.dp)) {
                            AsyncImage(asset, category.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                    } else ExpressionTab(label, index == pager.currentPage, textColor, accentColor,
                        Modifier.testTag("emoji-category:$index"), description = category.name) {
                        onHapticFeedback?.invoke()
                        scope.launch { pager.animateScrollToPage(index) }
                    }
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(3f).fillMaxWidth().testTag("emoji-pages")) { page ->
            val category = categories[page]
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
                val grid = emojiGridGeometry(maxWidth.value, maxHeight.value)
                val pluginItems = category.emojiItems
                if (category.isPlugin && pluginItems != null) {
                    val hasImages = pluginItems.any { it.imageUrl != null }
                    val columns = if (category.layoutColumns > 0) category.layoutColumns
                        else if (hasImages) (maxWidth.value / 64f).toInt().coerceAtLeast(1) else grid.columns
                    val itemHeight = if (category.layoutItemHeightDp > 0) category.layoutItemHeightDp
                        else if (hasImages) 60 else 40
                    val rows = remember(pluginItems, columns) { pluginItems.chunked(columns) }
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (hasImages) 6.dp else 2.dp)) {
                        items(rows, key = { it.firstOrNull()?.id ?: it.hashCode() }) { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { item ->
                                    PluginEmojiButton(item, onClick = {
                                        val imageUrl = item.imageUrl
                                        when {
                                            imageUrl != null && onImageEmojiSelect != null -> pick(imageUrl, onImageEmojiSelect)
                                            imageUrl != null -> {
                                                val success = clipboardManager.copyImageToSystemClipboard(imageUrl, item.text)
                                                Toast.makeText(context, if (success) "已复制表情，可粘贴发送" else "复制失败", Toast.LENGTH_SHORT).show()
                                            }
                                            else -> pick(item.insertText ?: item.text)
                                        }
                                    }, defaultHeightDp = itemHeight, backgroundColor = backgroundColor,
                                        textColor = textColor, modifier = Modifier.weight(1f))
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                } else if (category.emojis.isEmpty()) {
                    PanelEmptyHint("暂无表情记录", textColor, Modifier.fillMaxSize())
                } else {
                    val density = LocalDensity.current
                    val view = LocalView.current
                    val rows = remember(category.emojis, grid.columns) { category.emojis.chunked(grid.columns) }
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(rows) { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                row.forEach { emoji ->
                                    val tones = remember(emoji) { EmojiData.drawableTones(emoji) }
                                    EmojiButton(
                                        emoji = emoji,
                                        onClick = {
                                            recordRecent(emoji)
                                            pick(emoji)
                                        },
                                        modifier = Modifier.weight(1f).height(grid.rowHeightDp.dp),
                                        cellHeightDp = grid.rowHeightDp,
                                        skinToneGesture = tones.takeIf { it.isNotEmpty() }?.let { variants ->
                                            object : EmojiSkinToneGesture {
                                                override fun onStart(cell: LayoutCoordinates): Boolean {
                                                    val panel = panelCoords[0]
                                                    if (panel == null || !panel.isAttached || !cell.isAttached) return false
                                                    onHapticFeedback?.invoke()
                                                    tonePicker = SkinTonePicker(
                                                        variants = variants,
                                                        anchor = panel.localBoundingBoxOf(cell, false),
                                                        selectedIndex = -1,
                                                    )
                                                    return true
                                                }

                                                override fun onMove(cell: LayoutCoordinates, localOffset: androidx.compose.ui.geometry.Offset, cancelSlopPx: Float) {
                                                    val panel = panelCoords[0] ?: return
                                                    val current = tonePicker ?: return
                                                    if (!panel.isAttached || !cell.isAttached) return
                                                    val inPanel = panel.localPositionOf(cell, localOffset)
                                                    val nextIndex = if (inPanel.y > current.anchor.bottom + cancelSlopPx) {
                                                        -1
                                                    } else {
                                                        skinToneCapsuleMetrics(
                                                            panelWidthPx = panel.size.width.toFloat(),
                                                            count = variants.size,
                                                            anchorCenterX = current.anchor.center.x,
                                                            density = density,
                                                        ).indexAt(inPanel.x)
                                                    }
                                                    if (nextIndex != current.selectedIndex) {
                                                        tonePicker = current.copy(selectedIndex = nextIndex)
                                                        if (nextIndex >= 0) {
                                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                        }
                                                    }
                                                }

                                                override fun onRelease() {
                                                    val current = tonePicker
                                                    tonePicker = null
                                                    val idx = current?.selectedIndex ?: -1
                                                    val chosen = current?.variants?.getOrNull(idx)
                                                    if (chosen != null) {
                                                        recordRecent(chosen)
                                                        pick(chosen)
                                                    }
                                                }

                                                override fun onCancel() {
                                                    tonePicker = null
                                                }
                                            }
                                        },
                                    )
                                }
                                repeat(grid.columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }
    SkinTonePickerOverlay(
        picker = tonePicker,
        backgroundColor = backgroundColor,
        keyBgColor = keyBgColor,
        textColor = textColor,
        accentColor = accentColor,
        onPick = { index, emoji ->
            recordRecent(emoji)
            // 锁定在表情页（returnAfterPick = false）时保持肤色气泡打开，便于连续点按同肤色或多肤色；
            // 解锁（选完回打字键盘）时随面板一并关闭。
            tonePicker = if (returnAfterPick) null else tonePicker?.copy(selectedIndex = index)
            pick(emoji)
        },
        onDismiss = { tonePicker = null },
    )
}

private data class SkinTonePicker(
    val variants: List<String>,
    val anchor: Rect,
    val selectedIndex: Int = 0,
)

internal interface EmojiSkinToneGesture {
    fun onStart(cell: LayoutCoordinates): Boolean
    fun onMove(cell: LayoutCoordinates, localOffset: androidx.compose.ui.geometry.Offset, cancelSlopPx: Float)
    fun onRelease()
    fun onCancel()
}

internal data class SkinToneCapsuleMetrics(
    val count: Int,
    val bodyHeight: Dp,
    val cellWidth: Dp,
    val capsulePad: Dp,
    val cardWidth: Dp,
    val cardWidthPx: Int,
    val cardHeightPx: Int,
    val cardLeftPx: Int,
    val padPx: Float,
    val cellWidthPx: Float,
) {
    fun indexAt(panelX: Float): Int {
        if (count <= 1 || cellWidthPx <= 0f) return 0
        val maxIndex = (count - 1).coerceAtLeast(0)
        return ((panelX - cardLeftPx - padPx) / cellWidthPx).toInt().coerceAtLeast(0).coerceAtMost(maxIndex)
    }
}

internal fun skinToneCapsuleMetrics(
    panelWidthPx: Float,
    count: Int,
    anchorCenterX: Float,
    density: Density,
): SkinToneCapsuleMetrics {
    val safeCount = count.coerceAtLeast(1)
    val bodyHeight = KeyboardDimensions.BubbleHeightDown
    val edgeMargin = KeyboardKeyMetrics.LongPressMenuMargin
    val maxWidthDp = with(density) { panelWidthPx.coerceAtLeast(1f).toDp() }
    val availableWidth = (maxWidthDp - edgeMargin * 2).coerceAtLeast(bodyHeight)
    val cellWidth = minOf(44.dp, ((availableWidth - 6.dp) / safeCount).coerceAtLeast(24.dp))
    val idealPad = maxOf(3.dp, (bodyHeight - cellWidth) / 2)
    val maxPad = ((availableWidth - cellWidth * safeCount) / 2).coerceAtLeast(2.dp)
    val capsulePad = minOf(idealPad, maxPad)
    val cardWidth = cellWidth * safeCount + capsulePad * 2
    val widthInt = panelWidthPx.roundToInt().coerceAtLeast(1)
    val cardWidthPx = with(density) { cardWidth.toPx() }.roundToInt().coerceAtMost(widthInt)
    val cardHeightPx = with(density) { bodyHeight.toPx() }.roundToInt()
    val edgePx = with(density) { edgeMargin.toPx() }.roundToInt()
    val maxX = (widthInt - cardWidthPx - edgePx).coerceAtLeast(0)
    val minX = edgePx.coerceAtMost(maxX)
    val cardLeftPx = (anchorCenterX - cardWidthPx / 2f).roundToInt().coerceAtLeast(minX).coerceAtMost(maxX)
    return SkinToneCapsuleMetrics(
        count = safeCount,
        bodyHeight = bodyHeight,
        cellWidth = cellWidth,
        capsulePad = capsulePad,
        cardWidth = cardWidth,
        cardWidthPx = cardWidthPx,
        cardHeightPx = cardHeightPx,
        cardLeftPx = cardLeftPx,
        padPx = with(density) { capsulePad.toPx() },
        cellWidthPx = with(density) { cellWidth.toPx() },
    )
}

private class SkinToneBubbleMotion(initialIndex: Int) {
    val highlight = Animatable(initialIndex.coerceAtLeast(0).toFloat())
    val reveal = Animatable(0f)
    val appear = Animatable(0f)
    val exit = Animatable(1f)
}

/**
 * 肤色选择气泡：与键盘长按气泡共用三层圆胶囊视觉与动效（压暗遮罩 + 50dp 抬升全圆角胶囊 + 实心主题强调色圆盘）。
 * 锁定在表情页时点选肤色保持气泡打开以支持连点，点胶囊外任何地方只关闭，不会顺手打出下面的表情。
 */
@Composable
private fun SkinTonePickerOverlay(
    picker: SkinTonePicker?,
    backgroundColor: Color,
    keyBgColor: Color,
    textColor: Color,
    accentColor: Color,
    onPick: (Int, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val live = picker != null
    val sessionKey = picker?.let { it.variants to it.anchor }
    val motion = if (picker != null) remember(sessionKey) {
        SkinToneBubbleMotion(picker.selectedIndex)
    } else null
    val retained = remember { arrayOfNulls<Any>(2) }
    var exitDone by remember { mutableStateOf(true) }
    if (picker != null) {
        retained[0] = picker
        retained[1] = motion
    }
    if (motion != null) {
        LaunchedEffect(motion) {
            launch { motion.appear.animateTo(1f, CyMotion.enter()) }
            motion.reveal.animateTo(1f, CyMotion.pop())
        }
        val targetIndex by rememberUpdatedState(picker?.selectedIndex)
        LaunchedEffect(motion) {
            snapshotFlow { targetIndex }.collect { index ->
                if (index != null && index >= 0) launch { motion.highlight.animateTo(index.toFloat(), CyMotion.move()) }
            }
        }
    }
    LaunchedEffect(live) {
        if (live) {
            exitDone = false
            return@LaunchedEffect
        }
        val last = retained[1] as? SkinToneBubbleMotion
        if (!exitDone && last != null) {
            last.exit.animateTo(0f, CyMotion.exit(CyMotion.EXIT_FAST))
        }
        retained[0] = null
        retained[1] = null
        exitDone = true
    }

    val shown = picker ?: (retained[0] as? SkinTonePicker)?.takeIf { !exitDone }
    val shownMotion = motion ?: (retained[1] as? SkinToneBubbleMotion)?.takeIf { !exitDone }
    if (shown == null || shownMotion == null) return

    val palette = LocalKeyboardPalette.current
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val liquid = glass.enabled && com.kingzcheung.xime.ui.theme.LiquidGlass.enabled(LocalContext.current)
    val isDark = textColor.luminance() > 0.5f
    val rawSurface = if (keyBgColor.alpha < 0.85f && palette != null) palette.function else keyBgColor
    val capsuleSurface = if (glass.enabled) {
        resolveFloatingGlassCapsuleSurface(
            rawSurface,
            palette?.background ?: palette?.surface ?: backgroundColor,
            textColor,
            isDark,
            glass,
            blurBehind = false,
        )
    } else {
        resolveLongPressCapsuleSurface(rawSurface, palette?.surface ?: backgroundColor, isDark)
    }
    val highlightAccent = resolveLongPressAccentColor(palette?.accent ?: accentColor, capsuleSurface.copy(alpha = 1f), isDark)
    val surfaceArgb = capsuleSurface.toArgb()
    val accentArgb = highlightAccent.toArgb()
    val borderArgb = if (isDark) android.graphics.Color.argb(0x22, 0xFF, 0xFF, 0xFF)
        else android.graphics.Color.argb(0x16, 0x00, 0x00, 0x00)
    val shadowColorArgb = android.graphics.Color.argb(0x46, 0, 0, 0)
    val maxScrim = if (glass.enabled) {
        if (isDark) 0.16f else 0.08f
    } else {
        if (isDark) 0.30f else 0.14f
    }

    val fillPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val strokePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }
    val discPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }

    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelWidthPx = with(density) { maxWidth.toPx() }
        val anchor = shown.anchor
        val metrics = skinToneCapsuleMetrics(
            panelWidthPx = panelWidthPx,
            count = shown.variants.size,
            anchorCenterX = anchor.center.x,
            density = density,
        )
        val count = metrics.count
        val bodyHeight = metrics.bodyHeight
        val cellWidth = metrics.cellWidth
        val capsulePad = metrics.capsulePad
        val cardWidth = metrics.cardWidth
        val emojiFontSp = (minOf(bodyHeight, cellWidth).value * 0.50f).coerceIn(17f, 23f).sp

        val gapPx = with(density) { 8.dp.toPx() }
        val shadowRadiusPx = with(density) { 8.dp.toPx() }
        val strokeWidthPx = with(density) { 1.dp.toPx() }.coerceAtLeast(1f)
        val padPx = metrics.padPx
        val cellWidthPx = metrics.cellWidthPx
        val selectionActive = shown.selectedIndex in 0 until count

        val placedCardLeft = remember { mutableFloatStateOf(metrics.cardLeftPx.toFloat()) }

        Layout(content = {
            // 第 1 层：压暗遮罩（同键盘长按气泡），仅在打开期间拦截外侧点击关闭，淡出中不阻挡网格。
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val a = maxScrim * (shownMotion.appear.value * shownMotion.exit.value).coerceIn(0f, 1f)
                        if (a > 0.002f) drawRect(Color.Black.copy(alpha = a))
                    }
                    .then(
                        if (live) Modifier
                            .testTag("emoji-skin-tone-dismiss")
                            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
                        else Modifier
                    )
            )
            // 第 2 层（抬升全圆角胶囊）+ 第 3 层（实心主题强调色圆盘）
            Box(
                Modifier
                    .size(cardWidth, bodyHeight)
                    .then(if (live) Modifier.testTag("emoji-skin-tones") else Modifier)
                    .drawBehind {
                        val alpha = (shownMotion.appear.value * shownMotion.exit.value).coerceIn(0f, 1f)
                        if (alpha <= 0f) return@drawBehind
                        val reveal = shownMotion.reveal.value.coerceIn(0f, 1f)
                        val startWidth = minOf(size.height, size.width)
                        val anchorCenterInCard = (anchor.center.x - placedCardLeft.floatValue)
                            .coerceAtLeast(0f).coerceAtMost(size.width.coerceAtLeast(0f))
                        val startCenter = bubbleRevealStartCenter(anchorCenterInCard, 0f, size.width, startWidth)
                        val bodyLeft = startCenter - startWidth / 2f + (0f - (startCenter - startWidth / 2f)) * reveal
                        val bodyRight = startCenter + startWidth / 2f + (size.width - (startCenter + startWidth / 2f)) * reveal
                        val radius = size.height / 2f

                        fun fadeArgb(argb: Int, factor: Float): Int =
                            if (factor >= 1f) argb
                            else (argb and 0x00FFFFFF) or ((((argb ushr 24) * factor).toInt().coerceIn(0, 255)) shl 24)

                        drawIntoCanvas { canvas ->
                            val nc = canvas.nativeCanvas
                            fillPaint.color = fadeArgb(surfaceArgb, alpha)
                            if (glass.enabled) {
                                fillPaint.clearShadowLayer()
                            } else {
                                fillPaint.setShadowLayer(
                                    shadowRadiusPx * 0.75f,
                                    0f,
                                    shadowRadiusPx * 0.22f,
                                    fadeArgb(shadowColorArgb, alpha),
                                )
                            }
                            nc.drawRoundRect(bodyLeft, 0f, bodyRight, size.height, radius, radius, fillPaint)

                            if (glass.enabled) {
                                paintFloatingGlassRim(
                                    canvas = nc,
                                    left = bodyLeft,
                                    top = 0f,
                                    right = bodyRight,
                                    bottom = size.height,
                                    radius = radius,
                                    isDark = isDark,
                                    liquidGlass = liquid,
                                    alpha = alpha,
                                    density = density.density,
                                )
                            } else {
                                val halfStroke = strokeWidthPx / 2f
                                strokePaint.strokeWidth = strokeWidthPx
                                strokePaint.color = fadeArgb(borderArgb, alpha)
                                val strokeR = (radius - halfStroke).coerceAtLeast(0f)
                                nc.drawRoundRect(
                                    bodyLeft + halfStroke,
                                    halfStroke,
                                    bodyRight - halfStroke,
                                    size.height - halfStroke,
                                    strokeR,
                                    strokeR,
                                    strokePaint,
                                )
                            }

                            val itemsAlpha = alpha * ((reveal - 0.30f) / 0.70f).coerceIn(0f, 1f)
                            if (selectionActive && itemsAlpha > 0.002f) {
                                nc.save()
                                nc.clipRect(bodyLeft, 0f, bodyRight, size.height)
                                val maxPos = (count - 1).coerceAtLeast(0).toFloat()
                                val pos = shownMotion.highlight.value.coerceAtLeast(0f).coerceAtMost(maxPos)
                                val discRadius = minOf(size.height * 0.38f, cellWidthPx * 0.46f)
                                discPaint.color = fadeArgb(accentArgb, itemsAlpha)
                                nc.drawCircle(
                                    padPx + (pos + 0.5f) * cellWidthPx,
                                    size.height / 2f,
                                    discRadius,
                                    discPaint,
                                )
                                nc.restore()
                            }
                        }
                    }
                    .then(
                        if (live) Modifier.pointerInput(Unit) { detectTapGestures { } }
                        else Modifier
                    )
            ) {
                Row(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = capsulePad),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    shown.variants.forEachIndexed { index, variant ->
                        val presses = remember(sessionKey, index) { MutableInteractionSource() }
                        val pressed by presses.collectIsPressedAsState()
                        Box(
                            Modifier
                                .width(cellWidth)
                                .fillMaxHeight()
                                .then(
                                    if (live) Modifier
                                        .clickable(
                                            interactionSource = presses,
                                            indication = null,
                                            onClick = { onPick(index, variant) },
                                        )
                                        .testTag("emoji-skin-tone:$index")
                                    else Modifier
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = variant,
                                fontSize = emojiFontSp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.graphicsLayer {
                                    val alpha = (shownMotion.appear.value * shownMotion.exit.value).coerceIn(0f, 1f)
                                    val reveal = shownMotion.reveal.value.coerceIn(0f, 1f)
                                    val itemsAlpha = alpha * ((reveal - 0.30f) / 0.70f).coerceIn(0f, 1f)
                                    val emphasis = if (selectionActive) {
                                        (1f - abs(shownMotion.highlight.value - index)).coerceIn(0f, 1f)
                                    } else 0f
                                    val scale = (1f + 0.12f * emphasis) * (if (pressed) 0.88f else 1f)
                                    this.alpha = itemsAlpha
                                    scaleX = scale
                                    scaleY = scale
                                },
                            )
                        }
                    }
                }
            }
        }, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val scrim = measurables[0].measure(Constraints.fixed(width, height))
            val card = measurables[1].measure(
                Constraints.fixed(metrics.cardWidthPx.coerceAtMost(width), metrics.cardHeightPx.coerceAtMost(height))
            )
            val x = metrics.cardLeftPx.coerceAtLeast(0).coerceAtMost((width - card.width).coerceAtLeast(0))
            placedCardLeft.floatValue = x.toFloat()
            val above = anchor.top - gapPx - card.height
            val y = (if (above >= 0f) above else anchor.bottom + gapPx).roundToInt()
                .coerceAtLeast(0).coerceAtMost((height - card.height).coerceAtLeast(0))
            layout(width, height) {
                scrim.place(0, 0)
                card.place(x, y)
            }
        }
    }
}

@Composable
internal fun EmojiButton(
    emoji: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cellHeightDp: Float? = null,
    /** 非空时长按回调，带上格子坐标（肤色条据此定位）。 */
    onLongClick: ((LayoutCoordinates) -> Unit)? = null,
    /** 非空时启用与键盘长按一致的「按住弹出气泡 → 不抬手左右滑选肤色 → 松手提交」连续手势。 */
    skinToneGesture: EmojiSkinToneGesture? = null,
) {
    val cell = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val presses = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val held = presses.collectIsPressedAsState()
    val currentClick by rememberUpdatedState(onClick)
    val currentSkinTone by rememberUpdatedState(skinToneGesture)
    val scope = rememberCoroutineScope()
    val clickOrDragModifier = if (skinToneGesture != null) {
        Modifier
            .semantics {
                role = Role.Button
                onClick { currentClick(); true }
                onLongClick {
                    val coords = cell[0]
                    if (coords != null) currentSkinTone?.onStart(coords) == true else false
                }
            }
            .pointerInput(presses) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    val press = PressInteraction.Press(down.position)
                    scope.launch { presses.emit(press) }
                    val slop = viewConfiguration.touchSlop
                    val cancelSlop = slop * 2.5f
                    var longPressed = false
                    var draggedAfterLongPress = false
                    var movedOut = false
                    var canceled = false
                    val timer = scope.launch {
                        kotlinx.coroutines.delay(viewConfiguration.longPressTimeoutMillis)
                        val coords = cell[0]
                        if (!movedOut && !canceled && coords != null && currentSkinTone?.onStart(coords) == true) {
                            longPressed = true
                        }
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                canceled = true
                                break
                            }
                            if (!longPressed) {
                                if (change.isConsumed) {
                                    canceled = true
                                    break
                                }
                                if ((change.position - down.position).getDistance() > slop) {
                                    movedOut = true
                                    timer.cancel()
                                }
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                            } else {
                                change.consume()
                                if (draggedAfterLongPress || (change.position - down.position).getDistance() > slop * 0.4f) {
                                    draggedAfterLongPress = true
                                    val coords = cell[0]
                                    if (coords != null) {
                                        currentSkinTone?.onMove(coords, change.position, cancelSlop)
                                    }
                                }
                                if (!change.pressed) break
                            }
                        }
                    } finally {
                        timer.cancel()
                        scope.launch {
                            presses.emit(
                                if (canceled) PressInteraction.Cancel(press) else PressInteraction.Release(press),
                            )
                        }
                    }
                    if (longPressed) {
                        if (canceled) currentSkinTone?.onCancel()
                        else if (draggedAfterLongPress) currentSkinTone?.onRelease()
                    } else if (!canceled && !movedOut) {
                        currentClick()
                    }
                }
            }
    } else {
        Modifier.tolerantClick(
            showRipple = false,
            interactionSource = presses,
            onLongClick = onLongClick?.let { callback -> { cell[0]?.let(callback) } },
            onClick = onClick,
        )
    }
    Box(
        modifier = modifier
            .then(if (cellHeightDp == null) Modifier.aspectRatio(1f) else Modifier)
            .then(if (onLongClick != null || skinToneGesture != null) Modifier.onPlaced { cell[0] = it } else Modifier)
            .clip(RoundedCornerShape(4.dp))
            .then(clickOrDragModifier)
            .keyGlow(Modifier.clip(RoundedCornerShape(4.dp)).keyHeldHighlight(
                LocalKeyboardInputPreferences.current.keyHighlightEnabled && held.value), liquid = false),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = emoji,
            fontSize = (cellHeightDp?.let { (it * 0.45f).coerceIn(22f, 36f) } ?: 22f).sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun PluginEmojiButton(
    emojiItem: PluginResultItem,
    onClick: () -> Unit,
    defaultHeightDp: Int = 40,
    backgroundColor: Color = Color.Unspecified,
    textColor: Color = Color.Unspecified,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isLightTheme =
        (backgroundColor.red + backgroundColor.green + backgroundColor.blue) / 3f > 0.5f
    val buttonBackgroundColor = if (isLightTheme) Color.White.copy(alpha = 0.8f)
    else Color.LightGray.copy(alpha = 0.15f)
    val contentColor = if (isLightTheme) Color.Black else textColor

    Box(
        modifier = modifier
            .height(defaultHeightDp.dp)
            .then(
                if (emojiItem.imageUrl != null) Modifier.aspectRatio(1f)
                else Modifier.fillMaxWidth()
            )
            .clip(RoundedCornerShape(4.dp))
            .background(buttonBackgroundColor)
            .tolerantClick(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        if (emojiItem.imageUrl != null) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(emojiItem.imageUrl)
                    // 高频网格滚动场景：关闭渐显动画，降低加载突发期的重绘压力
                    .crossfade(false)
                    .build(),
                contentDescription = emojiItem.text,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(2.dp),
                contentScale = ContentScale.Fit
            )
        } else {
            Text(
                text = emojiItem.text,
                fontSize = 12.sp,
                color = contentColor,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
