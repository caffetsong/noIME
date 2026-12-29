package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.ui.common.wheelPages
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.SpaceBar
import com.kingzcheung.xime.settings.SettingsPreferences
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import com.kingzcheung.xime.keyboard.commonSymbolsFor
import com.kingzcheung.xime.keyboard.KeyboardInputPage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.data.RecentUsageStore
import com.kingzcheung.xime.data.SymbolCategory
import com.kingzcheung.xime.data.SymbolData
import com.kingzcheung.xime.settings.KeysConfigHelper
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SymbolKeyboardLayout(
    onSelect: (String) -> Unit,
    onBack: () -> Unit,
    onKeyPressDown: ((String) -> Unit)? = null,
    /** 删除键松手，同 26 键删除键的 onRelease（松手振动设置）。 */
    onKeyRelease: ((String) -> Unit)? = null,
    backgroundColor: Color,
    textColor: Color,
    accentColor: Color,
    keyBgColor: Color,
    bottomPaddingDp: Int = 0,
    modifier: Modifier = Modifier,
    /** 分类切换的振动，也供没有按键反馈回调的面板使用。 */
    onHapticFeedback: (() -> Unit)? = null,
    onNumber: () -> Unit,
    shadowEnabled: Boolean = true,
    shadowElevation: Dp = 1.dp,
    shadowShapeRadius: Dp = 8.dp,
    specialKeyBackgroundColor: Color = accentColor,
    specialKeyTextColor: Color = textColor,
    onSelectExact: (String) -> Unit = onSelect,
    isFloatingMode: Boolean = false,
    /** 右下角回车键上的字（回车/发送/搜索…），决定画哪个图标，同 26 键回车。 */
    enterKeyText: String = "回车",
) {
    val context = LocalContext.current
    // 锁定键（他 12-04）：锁上 = 点完符号留在符号页（默认，和以前一样）；打开 = 点一个符号就回打字键盘。
    // 就是设置里「选完符号自动返回」那一个开关，这里只是把它放到面板上，不另存一份。
    var returnAfterPick by remember { mutableStateOf(SettingsPreferences.isSymbolReturnAfterPickEnabled(context)) }
    // 常用在首屏；最近使用（LRU）作为紧邻分类，点击符号时置顶记录
    var recentSymbols by remember {
        mutableStateOf(RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_SYMBOLS))
    }
    val textLabel = LocalTextModeLabel.current
    val japanese = LocalKeyboardPunctuation.current?.japanese == true
    // 英文键盘（英文直接输入、中文键盘的英文状态、西德法意俄等字母键盘）：符号页印什么上屏什么，「中」页的 ，。“” 不再被换成 ,."
    // （11-30 他报：英文键盘里打开符号，中文符号上屏变成英文符号）。中文键盘本来就原样上屏；日文照旧跟全角/半角走。
    val literalPage = LocalKeyboardPunctuation.current.let { it != null && !it.japanese && !it.chinese && !it.numberPanel }
    // 「按键符号 › 常用符号栏」里自己填的符号、短语排在「常用」页最前面，按原样上屏（默认的「符号」键进的就是这个面板）。
    val ownCommon = LocalKeyboardInputPreferences.current.symbolsFor(SideSymbolTarget.COMMON).orEmpty()
    val displayCategories = remember(recentSymbols, textLabel, japanese, ownCommon) {
        listOf(SymbolCategory(name = "常用", id = "common",
                symbols = ownCommon + commonSymbolsFor(textLabel).filterNot { it in ownCommon }),
            SymbolCategory(name = "最近", id = "recentSymbols", symbols = recentSymbols)) +
            SymbolData.categories.map { category ->
                if (japanese && category.id == "punctuationSymbols") category.copy(name = "全")
                else category
            }
    }
    val scope = rememberCoroutineScope()

    val pagerState = rememberPagerState(
        initialPage = 0, // Common symbols are always the first page, including on a fresh install.
        pageCount = { displayCategories.size }
    )

    // 在「最近」页上点时不立刻重排，离开这一页再刷新，免得符号在手指下面换位置。
    val onRecentPage = displayCategories.getOrNull(pagerState.settledPage)?.id == "recentSymbols"
    LaunchedEffect(onRecentPage) {
        if (!onRecentPage) recentSymbols = RecentUsageStore.get(context, RecentUsageStore.KEY_RECENT_SYMBOLS)
    }

    val keySpacing = KeysConfigHelper.getKeyboardKeyConfig().spacingFor("qwerty")
    // The spacing scope hands back a fresh modifier; keep the host's glass inheritance marker,
    // otherwise the panel paints a second keyboard background over the glass.
    val inheritBackground = modifier.inheritsKeyboardBackground()
    // 键缝动效的光层（默认关，关着时是 null）：点符号键打开这一页时从符号键的位置扩开（用户 11-22），
    // 和数字页、常用符号页一样点按也有键缝光。
    val gapLight = rememberKeyGapLight()
    KeyboardKeySpacingScope(modifier.padding(bottom = bottomPaddingDp.dp),
        policy = KeyVisualPolicy.Qwerty, allowShrink = isFloatingMode, applyGutter = true,
        growthSpacing = keySpacing) { bodyModifier ->
    CompositionLocalProvider(LocalKeyVisualPadding provides PaddingValues(
        horizontal = keySpacing.first?.dp ?: 2.dp,
        vertical = keySpacing.second?.dp ?: 2.dp,
    ), LocalKeyGapLight provides gapLight) {
    Box(
        modifier = bodyModifier
            .fillMaxWidth()
            .inheritKeyboardBackground(inheritBackground)
            .keyboardPanelBackground(backgroundColor)
            .padding(bottom = KeyboardGridBottomMargin)
    ) {
    // 最先画 = 在所有键帽底下，只从键缝里露出来。
    KeyGapLightLayer(gapLight, Modifier.matchParentSize())
    Column(modifier = Modifier.fillMaxSize()) {
        // 内容区：符号网格 + 右边一列功能键（他 12-04 选的三星式：从上到下 删除、锁定、空格，不随符号滚动）。
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(3f)
                .padding(bottom = 4.dp)
        ) {
            val panelGrid = symbolGridGeometry(maxWidth.value, maxHeight.value)
            // 功能列比符号格窄一点（0.85 格），符号格列数不变、每格窄一点。
            val functionWidthDp = maxWidth.value / (panelGrid.columns + SymbolFunctionColumnWeight) * SymbolFunctionColumnWeight
            val symbolAreaWidthDp = maxWidth.value - functionWidthDp
            val grid = panelGrid
            val columns = grid.columns
            // 和字母键同一个字号：同一基准、同一键帽尺度，也跟「按键字号」走（用户 11-18：符号和按键字号不一样）。
            val symbolFontSize = keyLabelSizeSp("中", KeyboardKeyMetrics.LabelSize.value, symbolAreaWidthDp / columns,
                grid.rowHeightDp, LocalDensity.current.fontScale,
                LocalKeyboardInputPreferences.current.keyTextScale).sp
            // 符号网格自成一格：按网格自身格宽算度量（不套主体键宽上限/gutter）
            val gridMetrics = keyVisualMetrics(
                policy = KeyVisualPolicy.Qwerty.copy(maxKeyWidth = Float.MAX_VALUE, minGutter = 0f),
                availableWidthDp = symbolAreaWidthDp,
                availableHeightDp = grid.rowHeightDp * 3f,
                columns = columns.toFloat(),
                rows = 3f, verticalInsetDp = 0f,
            )
          Row(Modifier.fillMaxSize()) {
          Box(Modifier.width(symbolAreaWidthDp.dp).fillMaxHeight()) {
            CompositionLocalProvider(LocalKeyboardKeyVisualMetrics provides gridMetrics) {
            // 成对键有两个全宽字形。按扣掉实际键缝后的宽度限制字号，避免只显示左半个括号。
            val padding = scaledKeyVisualPadding()
            val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
            val labelWidth = symbolAreaWidthDp / columns - padding.calculateLeftPadding(direction).value -
                padding.calculateRightPadding(direction).value
            val pairSize = minOf(symbolFontSize.value,
                (labelWidth - 2f).coerceAtLeast(2f) / (2f * LocalDensity.current.fontScale)).sp
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val category = displayCategories[page]
                // 邮箱后缀这类一格一串字的页：少排几列、原样上屏、字小一号（用户 11-25）。
                val wide = category.columns > 0
                val pageColumns = if (wide) category.columns else columns
                val preserveWidth = category.id == "englishSymbols" || wide || literalPage

                if (category.symbols.isEmpty()) {
                    // 最近使用为空时的占位提示
                    PanelEmptyHint("暂无最近使用", textColor, Modifier.fillMaxSize())
                } else {
                    // 大分类有数百个符号：只组合可见行，打开或切换分类时不一次创建全部按键。
                    // 成对键和它的单个开头、结尾排在同一排，按实际列数分（他 12-07：7 列时 “” 和 “ ” 分开了）。
                    val rows = remember(category.symbols, pageColumns) { packSymbolRows(category.symbols, pageColumns) }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("symbol-grid:${category.id}"),
                        verticalArrangement = Arrangement.Top
                    ) {
                        items(rows) { rowSymbols ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Start
                            ) {
                                rowSymbols.forEach { symbol ->
                                    SymbolButton(
                                        symbol = symbol,
                                        preserveWidth = preserveWidth,
                                        onClick = {
                                            if (onKeyPressDown != null) onKeyPressDown(symbol) else onHapticFeedback?.invoke()
                                            val updated = RecentUsageStore.record(
                                                context, RecentUsageStore.KEY_RECENT_SYMBOLS, symbol
                                            )
                                            if (!onRecentPage) recentSymbols = updated
                                            if (preserveWidth || (category.id == "common" && symbol in ownCommon)) onSelectExact(symbol)
                                            else onSelect(symbol)
                                            // 锁定键打开（=「选完符号自动返回」，默认关）：符号已排进按键队列，回到打字键盘不影响上屏。
                                            if (returnAfterPick) onBack()
                                        },
                                        modifier = Modifier.weight(1f).height(grid.rowHeightDp.dp).testTag("symbol-key:$symbol"),
                                        fontSize = when {
                                            wide -> (symbolFontSize.value * 0.62f).sp
                                            symbol.length == 2 && symbol.all { it.code >= 0x2E80 && !it.isSurrogate() } -> pairSize
                                            else -> symbolFontSize
                                        },
                                        textColor = textColor,
                                        backgroundColor = keyBgColor,
                                        scriptBase = category.id == "superscriptSubscript",
                                    )
                                }
                                repeat(pageColumns - rowSymbols.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
          }
            // 功能列：和符号格同一套键缝、圆角，三格对齐符号的前三排。
            CompositionLocalProvider(LocalKeyboardKeyVisualMetrics provides gridMetrics) {
            // 极矮窗口里符号网格可以滚动，固定功能列必须始终容纳三个键。
            Column(Modifier.width(functionWidthDp.dp).height((grid.rowHeightDp * 3).dp)) {
                val cell = Modifier.fillMaxWidth().weight(1f)
                PanelDeleteKey(
                    onSelect = onSelect, onKeyPressDown = onKeyPressDown, onKeyRelease = onKeyRelease,
                    onHapticFeedback = onHapticFeedback,
                    backgroundColor = specialKeyBackgroundColor, iconColor = specialKeyTextColor,
                    shadowEnabled = shadowEnabled, shadowElevation = shadowElevation, shadowShapeRadius = shadowShapeRadius,
                    modifier = cell,
                )
                val iconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
                IconKeyButton(
                    icon = androidx.compose.ui.graphics.vector.rememberVectorPainter(
                        com.kingzcheung.xime.ui.theme.ThemeIcons.lock(returnAfterPick, iconStyle)
                            ?: if (returnAfterPick) Icons.Filled.LockOpen else Icons.Filled.Lock),
                    onClick = {
                        returnAfterPick = !returnAfterPick
                        SettingsPreferences.setSymbolReturnAfterPickEnabled(context, returnAfterPick)
                    },
                    onPress = { if (onKeyPressDown != null) onKeyPressDown("mode_change") else onHapticFeedback?.invoke() },
                    backgroundColor = specialKeyBackgroundColor,
                    // 打开（选完返回）时图标淡一点，锁着是正常颜色。
                    iconColor = if (returnAfterPick) specialKeyTextColor.copy(alpha = 0.55f) else specialKeyTextColor,
                    contentDescription = if (returnAfterPick) "选完符号回打字键盘" else "锁定在符号页",
                    shadowEnabled = shadowEnabled, shadowElevation = shadowElevation, shadowShapeRadius = shadowShapeRadius,
                    modifier = cell.testTag("symbol-lock"),
                )
                IconKeyButton(
                    icon = androidx.compose.ui.graphics.vector.rememberVectorPainter(
                        com.kingzcheung.xime.ui.theme.ThemeIcons.spaceBar(iconStyle) ?: Icons.Filled.SpaceBar),
                    onClick = { onSelect("space") },
                    onPress = { if (onKeyPressDown != null) onKeyPressDown("space") else onHapticFeedback?.invoke() },
                    backgroundColor = specialKeyBackgroundColor,
                    iconColor = specialKeyTextColor,
                    contentDescription = "空格",
                    shadowEnabled = shadowEnabled, shadowElevation = shadowElevation, shadowShapeRadius = shadowShapeRadius,
                    modifier = cell.testTag("symbol-space"),
                )
            }
            }
          }
        }

        // 和标准 26 键共用底栏权重；分类只占余下空间，不挤压两侧入口。
        val bottom = QwertyBottomRowWeights.Standard
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (slot in com.kingzcheung.xime.keyboard.modeSlotOrder(LocalKeyboardInputPreferences.current.swapModeKeys)) {
                KeyboardModeKey(
                    slot = slot, page = KeyboardInputPage.SYMBOLS,
                    onKeyPress = { action -> if (action == "abc") onBack() else onNumber() },
                    onKeyPressDown = { action ->
                        if (onKeyPressDown != null) onKeyPressDown(action) else onHapticFeedback?.invoke()
                    },
                    backgroundColor = specialKeyBackgroundColor, textColor = specialKeyTextColor,
                    modifier = Modifier.weight(bottom.mode),
                    shadowEnabled = shadowEnabled, shadowElevation = shadowElevation,
                    shadowShapeRadius = shadowShapeRadius,
                )
            }
            BoxWithConstraints(
                modifier = Modifier
                    .weight(bottom.total - 2 * bottom.mode - bottom.enter)
                    .fillMaxHeight()
                    .testTag("symbol-category-strip"),
                contentAlignment = Alignment.CenterStart,
            ) {
                // The rail uses the same footer and key inset as the adjacent actions.
                // Only tab width is capped; a tablet must not get a shorter category row.
                val tabWidth = (maxHeight * 1.1f).coerceIn(48.dp, 88.dp)
                val glass = LocalKeyboardInputPreferences.current.frostedGlass
                // Under glass the rail is a translucent keycap like its neighbours, not a solid bar.
                // A light tint over whatever is below (solid colour, gradient or glass); on a solid
                // background this equals the former lerp(background, text, 0.05).
                val categoryColor = frostedKeyColor(lerp(backgroundColor, textColor, 0.05f), textColor, glass,
                    legacyStateColor = textColor.copy(alpha = 0.05f))
                // 分类多于一屏时，还有没露出来的那一头渐隐，提示还能左右滑（他 12-07：「中 英」后面还有东西看不出来）。
                // 底色画在外面一层，渐隐只淡分类字，不把底色也淡掉。
                val tabScroll = rememberScrollState()
                val fadeWidth = 24.dp
                val density = LocalDensity.current
                val tabWidthPx = with(density) { tabWidth.toPx() }
                // 横滑或滚轮切页后，把当前分类滚进可见区并避开两头渐隐；不监听 tabScroll.value，免得抢手动滑栏。
                LaunchedEffect(pagerState.currentPage, tabWidthPx, displayCategories.size, tabScroll.viewportSize, tabScroll.maxValue) {
                    val viewport = tabScroll.viewportSize
                    val maxScroll = tabScroll.maxValue
                    if (viewport <= 0 || maxScroll <= 0 || maxScroll == Int.MAX_VALUE) return@LaunchedEffect
                    val totalWidth = tabWidthPx * displayCategories.size
                    val fadePx = with(density) { fadeWidth.toPx() }.coerceAtMost(viewport / 4f)
                    val itemStart = pagerState.currentPage * tabWidthPx
                    val itemEnd = itemStart + tabWidthPx
                    val leftMargin = if (itemStart > 0f) fadePx else 0f
                    val rightMargin = if (itemEnd < totalWidth) fadePx else 0f
                    val current = tabScroll.value.toFloat()
                    val target = when {
                        viewport < tabWidthPx + leftMargin + rightMargin -> (itemStart + itemEnd - viewport) / 2f
                        itemStart < current + leftMargin -> itemStart - leftMargin
                        itemEnd > current + viewport - rightMargin -> itemEnd - viewport + rightMargin
                        else -> return@LaunchedEffect
                    }.roundToInt().let { minOf(maxOf(it, 0), maxOf(maxScroll, 0)) }
                    if (target != tabScroll.value) {
                        tabScroll.animateScrollTo(target)
                    }
                }
                Box(
                    Modifier.fillMaxSize().padding(scaledKeyVisualPadding())
                        .clip(RoundedCornerShape(LocalKeyCornerRadius.current))
                        .background(categoryColor)
                ) {
                Row(
                    Modifier.fillMaxSize()
                        .horizontalEdgeFade(tabScroll, fadeWidth)
                        .wheelPages(pagerState)
                        .horizontalScroll(tabScroll),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    displayCategories.forEachIndexed { index, category ->
                        SymbolCategoryTab(
                            name = category.name,
                            isSelected = index == pagerState.currentPage,
                            onClick = {
                                onHapticFeedback?.invoke()
                                scope.launch { pagerState.animateScrollToPage(index) }
                            },
                            // The rail already paints the fill; tabs only add the selection tint.
                            backgroundColor = Color.Transparent,
                            textColor = textColor,
                            selectedBackgroundColor = textColor.copy(alpha = 0.12f),
                            modifier = Modifier.width(tabWidth).fillMaxHeight()
                                .testTag("symbol-category:${category.id}"),
                        )
                    }
                }
                }
            }

            // 回车在右下角，同 26 键（他 12-04：删除、回车位置和普通键盘不一致，反应不过来）。
            ActionKeyButton(
                text = enterKeyText,
                onClick = { onSelect("enter") },
                onPress = { if (onKeyPressDown != null) onKeyPressDown("enter") else onHapticFeedback?.invoke() },
                onRelease = { onKeyRelease?.invoke("enter") },
                backgroundColor = specialKeyBackgroundColor,
                textColor = specialKeyTextColor,
                modifier = Modifier.weight(bottom.enter).testTag("symbol-enter"),
                shadowEnabled = shadowEnabled,
                shadowElevation = shadowElevation,
                shadowShapeRadius = shadowShapeRadius,
            )
        }

    }
    }
    }
    }
}

/** 功能列比一个符号格窄一点（按一格的 0.85 算）。 */
private const val SymbolFunctionColumnWeight = 0.85f

/**
 * 符号和表情页的删除键：按键音、长按连删、左右滑按距离删、上滑清空、下滑撤回同其他键盘的删除键。
 * 颜文字页给了 [onDeleteWhole] 时，长按一次删掉整个颜文字、不连删（同 1.16.11）。
 */
@Composable
internal fun PanelDeleteKey(
    onSelect: (String) -> Unit,
    onKeyPressDown: ((String) -> Unit)?,
    onKeyRelease: ((String) -> Unit)?,
    onHapticFeedback: (() -> Unit)?,
    backgroundColor: Color,
    iconColor: Color,
    shadowEnabled: Boolean,
    shadowElevation: Dp,
    shadowShapeRadius: Dp,
    modifier: Modifier = Modifier,
    tag: String = "symbol-delete",
    onDeleteWhole: (() -> Unit)? = null,
) {
    SwipeableIconKeyButton(
        icon = androidx.compose.ui.graphics.vector.rememberVectorPainter(
            androidx.compose.material.icons.Icons.AutoMirrored.Filled.Backspace),
        onClick = { onSelect("delete") },
        onLongClick = if (onDeleteWhole == null) ({ onSelect("delete") }) else null,
        onLongPressOnce = onDeleteWhole, distanceDelete = true, swipeText = "清空",
        // 按键音和振动在按下时给，长按连删每一下也给，同 26 键删除键（11-21「符号页删除键没有按键声音」）。
        onPress = { if (onKeyPressDown != null) onKeyPressDown("delete") else onHapticFeedback?.invoke() },
        onRelease = { onKeyRelease?.invoke("delete") },
        // 清空、撤回同其他键盘的删除键（11-05「部分页面的删除键功能缺失」），方向跟删除键设置走。
        followSymbolSwipeDirection = true,
        upFeedback = KeyFlickFeedback.DELETE, swipeUpLabel = "上滑清空",
        downFeedback = KeyFlickFeedback.UNDO, swipeDownLabel = "下滑撤回",
        onSwipeUp = { onSelect("clear_all") }, onSwipeDown = { onSelect("undo_clear") },
        backgroundColor = backgroundColor,
        iconColor = iconColor,
        modifier = modifier.testTag(tag).semantics {
            contentDescription = "删除"
            if (onDeleteWhole != null) onLongClick("删除整个颜文字") { onDeleteWhole(); true }
        },
        shadowEnabled = shadowEnabled,
        shadowElevation = shadowElevation,
        shadowShapeRadius = shadowShapeRadius,
    )
}

@Composable
private fun SymbolButton(
    symbol: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    textColor: Color = Color.Unspecified,
    backgroundColor: Color,
    preserveWidth: Boolean = false,
    fontSize: androidx.compose.ui.unit.TextUnit = KeyboardKeyMetrics.LabelSize,
    /** 上下标页：键上在符号前画一个淡的 x，看得出是上标还是下标（只画在键上，上屏的还是符号本身）。 */
    scriptBase: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val keyDown by interactionSource.collectIsPressedAsState()
    val isPressed = LocalKeyboardInputPreferences.current.keyHighlightEnabled && keyDown
    Box(
        modifier = modifier
            .tolerantClick(
                showRipple = false,
                interactionSource = interactionSource,
                onClick = onClick
            )
            .padding(scaledKeyVisualPadding())
            .keyGlow(Modifier.clip(RoundedCornerShape(LocalKeyCornerRadius.current))
                .background(frostedKeyColor(backgroundColor, textColor,
                    LocalKeyboardInputPreferences.current.frostedGlass, pressed = isPressed))),
        contentAlignment = Alignment.Center
    ) {
        val label = if (preserveWidth) symbol else punctuationKeyLabel(symbol)
        val baseColor = (if (textColor.isSpecified) textColor else LocalContentColor.current).copy(alpha = 0.35f)
        Text(
            text = if (scriptBase) scriptKeyLabel(label, baseColor) else AnnotatedString(label),
            fontSize = fontSize,
            textAlign = TextAlign.Center,
            color = textColor,
            fontFamily = AppFonts.keyFontFamily,
            maxLines = 1,
        )
    }
}

@Composable
private fun SymbolCategoryTab(
    name: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    backgroundColor: Color,
    textColor: Color,
    selectedBackgroundColor: Color,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val fill = if (isSelected) selectedBackgroundColor else backgroundColor
    Box(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                selected = isSelected
                role = Role.Tab
                onClick { onClick(); true }
            }
            .tolerantClick(showRipple = false, interactionSource = interactionSource, onClick = onClick)
            .background(if (LocalKeyboardInputPreferences.current.keyHighlightEnabled && pressed) lerp(fill, textColor, .15f) else fill),
        contentAlignment = Alignment.Center,
    ) {
        Text(name, color = if (isSelected) textColor else textColor.copy(alpha = 0.65f),
            fontSize = 16.sp, maxLines = 1, textAlign = TextAlign.Center,
            fontFamily = AppFonts.keyFontFamily)
        if (isSelected) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.55f)
            .height(2.dp).background(textColor))
    }
}

/** 上下标键上的字：淡色的 x 加上这个上标或下标（x² x₂），语义文字仍是符号本身。 */
internal fun scriptKeyLabel(symbol: String, baseColor: Color): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(color = baseColor)) { append("x") }
    append(symbol)
}
