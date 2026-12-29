package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.ui.common.wheelPages
import com.kingzcheung.xime.ui.theme.KeyShapes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.data.ExpressionPanelMemory
import com.kingzcheung.xime.data.KaomojiData
import com.kingzcheung.xime.data.RecentUsageStore
import kotlinx.coroutines.launch
import kotlin.math.ceil

@Composable
internal fun KaomojiKeyboard(onSelect: (String) -> Unit, modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onCategoryFeedback: (() -> Unit)? = null,
    picked: ArrayDeque<String> = remember { ArrayDeque() },
    onAddPersonalKaomoji: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var recent by remember { mutableStateOf(RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_KAOMOJI)) }
    // 「我的」放在「最近」左边，保留「最近」和所有内置分类之间原来的滑动顺序及默认页。
    val personalPage = 0
    val recentPage = 1
    val firstCategory = 2
    val categories = KaomojiData.categories
    // 打开时回到上次看的那一页（11-29，和表情面板一样）；没记过时有记录就停在「最近」，没有记录才去第一个分类。
    val pageKeys = remember(categories) { listOf("personal", ExpressionPanelMemory.KAOMOJI_RECENT) + categories.map { it.name } }
    val initialPage = remember {
        ExpressionPanelMemory.indexOf(pageKeys, ExpressionPanelMemory.kaomojiPage(context))
            ?: if (recent.isEmpty()) firstCategory else recentPage
    }
    val pager = rememberPagerState(initialPage = initialPage, pageCount = { pageKeys.size })
    LaunchedEffect(pager.settledPage) {
        pageKeys.getOrNull(pager.settledPage)?.let { ExpressionPanelMemory.setKaomojiPage(context, it) }
    }
    val tabs = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager.currentPage) {
        if (tabs.layoutInfo.visibleItemsInfo.isNotEmpty() &&
            tabs.layoutInfo.visibleItemsInfo.none { it.index == pager.currentPage })
            tabs.animateScrollToItem(pager.currentPage)
    }
    // 在「最近」页上点时不立刻重排，离开这一页再刷新（和表情面板一样）。
    LaunchedEffect(pager.settledPage) {
        if (pager.settledPage != recentPage) recent = RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_KAOMOJI)
    }
    val pick: (String) -> Unit = { face ->
        val updated = RecentUsageStore.record(context, RecentUsageStore.KEY_RECENT_KAOMOJI, face)
        if (pager.settledPage != recentPage) recent = updated
        if (picked.size >= 32) picked.removeFirst()
        picked.addLast(face)
        onSelect(face)
    }
    Column(modifier.fillMaxSize()) {
        // 分类栏在上面，同表情（他 12-13：从上面打开的面板，操作在上面）。
        ExpressionPanelBar(textColor, Modifier.weight(1f)) {
            LazyRow(Modifier.weight(1f).wheelPages(pager).testTag("kaomoji-categories"), state = tabs,
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                item {
                    ExpressionTab("我的", pager.currentPage == personalPage, textColor, accentColor, Modifier.testTag("kaomoji-personal")) {
                        onCategoryFeedback?.invoke(); scope.launch { pager.animateScrollToPage(personalPage) }
                    }
                }
                item {
                    ExpressionTab("最近", pager.currentPage == recentPage, textColor, accentColor, Modifier.testTag("kaomoji-recent")) {
                        onCategoryFeedback?.invoke(); scope.launch { pager.animateScrollToPage(recentPage) }
                    }
                }
                itemsIndexed(categories) { index, item ->
                    ExpressionTab(item.name, pager.currentPage == index + firstCategory, textColor, accentColor, Modifier.testTag("kaomoji-category:$index")) {
                        onCategoryFeedback?.invoke(); scope.launch { pager.animateScrollToPage(index + firstCategory) }
                    }
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(3f).fillMaxWidth().testTag("kaomoji-pages")) { page ->
        if (page == personalPage) {
            PersonalKaomojiPage(
                text = textColor,
                accent = accentColor,
                pick = pick,
                feedback = onCategoryFeedback,
                onOpenInput = onAddPersonalKaomoji,
            ) {
                recent = RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_KAOMOJI)
            }
            return@HorizontalPager
        }
        val faces = if (page == recentPage) recent else categories[page - firstCategory].faces
        if (faces.isEmpty()) PanelEmptyHint("暂无颜文字记录", textColor, Modifier.fillMaxSize())
        else BoxWithConstraints(Modifier.fillMaxSize()) {
            // Long faces span several cells instead of wrapping onto a second line.
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val style = LocalTextStyle.current.merge(TextStyle(fontSize = 16.sp))
            val widths = remember(faces, density, style) {
                faces.associateWith { measurer.measure(it, style, softWrap = false).size.width }
            }
            val gridWidth = with(density) { (maxWidth - 8.dp).toPx() }
            val gap = with(density) { 4.dp.toPx() }
            val padding = with(density) { 14.dp.toPx() }
            LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.fillMaxSize().testTag("kaomoji-grid"),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(faces, key = { it }, span = { face ->
                val cell = (gridWidth - gap * (maxLineSpan - 1)) / maxLineSpan
                val needed = (widths[face] ?: 0) + padding
                GridItemSpan(ceil((needed + gap) / (cell + gap)).toInt().coerceIn(1, maxLineSpan))
            }) { face ->
                Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(KeyShapes.current.radius(8.dp)))
                    .background(textColor.copy(alpha = .08f)).testTag("kaomoji:$face").clickable {
                        pick(face)
                    }.padding(horizontal = 6.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                    Text(face, color = textColor, fontSize = 16.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
                }
            }
            }
        }
        }
    }
}
