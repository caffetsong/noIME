package com.kingzcheung.xime.ui.menubar

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.kingzcheung.xime.ui.common.CompactActionMenu
import com.kingzcheung.xime.ui.common.CompactActionMenuEntry
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.kingzcheung.xime.ui.settings.idleBorderAlpha
import com.kingzcheung.xime.ui.settings.isNearBlack
import com.kingzcheung.xime.ui.theme.liquidGlassEdge
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.kingzcheung.xime.clipboard.*
import com.kingzcheung.xime.tts.AppSpeech
import com.kingzcheung.xime.tts.SpeechRequest
import com.kingzcheung.xime.tts.SpeechSource
import com.kingzcheung.xime.ui.keyboard.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 剪贴板面板内点击按钮、分类标签、记录与片段时的按键音与振动反馈（同表情面板与主键盘）。 */
internal val LocalClipboardFeedback = compositionLocalOf<(() -> Unit)?> { null }

private data class ClipboardMenuAnchor(val bounds: Rect = Rect.Zero, val occupied: List<Rect> = emptyList(),
    val preferSide: Boolean = true, val corner: Dp = 8.dp)

/** Corner of a record card; the long-press highlight uses the same one so its outline matches the card. */
internal fun clipboardCardCorner(oneLine: Boolean): Dp = if (oneLine) 10.dp else 12.dp
private data class ClipboardItemMenuAnchor(val card: ClipboardCard, val position: ClipboardMenuAnchor)

@Composable
internal fun ConnectedClipboardBoard(
    textItems: List<ClipboardItem>, initialImages: Boolean, expanded: Boolean,
    onBack: () -> Unit, onQuickSend: () -> Unit, onSelectText: (String) -> Unit,
    onRemoveText: (List<Long>) -> Unit, onAddQuick: (Long) -> Unit, onSplit: (String, Long) -> Unit,
    onImageSelect: (ClipboardImage) -> Unit, onImageShare: (ClipboardImage, String?) -> Unit,
    onSystemPaste: () -> Unit, onPullRemote: (() -> Unit)?, modifier: Modifier = Modifier,
    onAddPinned: (() -> Unit)? = null, onEditText: ((Long, String, String) -> Unit)? = null,
    onRecognizeDocument: (() -> Unit)? = null,
    onOpenSearch: (() -> Unit)? = null,
    /** 长按菜单的「翻译」：打开输入法自带的独立翻译面板；null 时不显示这一项。 */
    onTranslateText: ((String) -> Unit)? = null,
    /** The search view above the keyboard hands its query on to the board when Enter is pressed. */
    keepQueryOnDispose: Boolean = false,
    /** The keyboard search field, typed live (composition included); null when the board is not searching from it. */
    liveQuery: ClipboardLiveQuery? = null,
    /** False in a short search results area (phone landscape): no category row, records only. */
    showControls: Boolean = true,
    /** True when opened from the toolbar 常用语 button (#874): opens on the first group without polluting ordinary clipboard position. */
    phrases: Boolean = false,
    /**
     * 点记录下的一小块上屏（他 12-13，参照微信输入法）：(那一段, 原来那条记录)。按粘贴上屏，固定/分组记录照旧不进学习。
     * null 不画那一排（剪贴板搜索结果）。
     */
    onSelectPart: ((String, String) -> Unit)? = null,
    /** 点击面板内按钮、标签与记录时的按键音与振动反馈。 */
    onFeedback: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val store = remember(context) { ClipboardImages.getInstance(context) }
    val prefs = remember(context) { context.getSharedPreferences("clipboard_board", Context.MODE_PRIVATE) }
    // Image items and their source mode must reach Compose atomically.
    val imageBoard by store.boardSnapshot.collectAsState()
    val images = imageBoard.images
    val galleryPhotosEnabled = imageBoard.galleryPhotosEnabled
    val photoAccess = imageBoard.screenshotsEnabled
    val failure by store.pasteFailure.collectAsState()
    val screenshotsNeedAccess by store.screenshotsNeedAccess.collectAsState()
    var storedPins by remember { mutableStateOf(prefs.getStringSet("pins", emptySet()).orEmpty().toSet()) }
    // 固定内容拖好的顺序（用户 12-01），存在 board prefs 里。
    var pinOrder by remember { mutableStateOf(decodePinOrder(prefs.getString(CLIPBOARD_PIN_ORDER_KEY, null))) }
    var pendingTextPins by remember { mutableStateOf(emptyMap<Long, Boolean>()) }
    var pendingPinJobs by remember { mutableStateOf(emptyMap<Long, Job>()) }
    val scope = rememberCoroutineScope()
    // 行数、图片高度、图片张数 12-07 起不再是设置，按面板大小自己算（见 clipboardAutoCardLines / clipboardAutoImageCount）。
    var cardTextPercent by remember(prefs) { mutableIntStateOf(clipboardCardTextPercent(prefs.getInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, 100))) }
    // 平铺 / 列表，顶栏按钮切换，记住上次选的（用户 11-14）。选过旧「1 行」的人第一次打开换成列表。
    var listLayout by remember(prefs) { mutableStateOf(migrateClipboardDisplayPrefs(prefs)) }
    var listPreviewLines by remember(prefs) {
        mutableIntStateOf(clipboardListPreviewLines(prefs.getInt(CLIPBOARD_LIST_PREVIEW_LINES_KEY, 1)))
    }
    var closeAfterPaste by remember(prefs) { mutableStateOf(clipboardClosesAfterPaste(prefs)) }
    var showSnippets by remember(prefs) { mutableStateOf(clipboardShowsSnippets(prefs)) }
    fun syncDisplayPrefs() {
        cardTextPercent = clipboardCardTextPercent(prefs.getInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, 100))
        listLayout = prefs.getBoolean(CLIPBOARD_LIST_LAYOUT_KEY, false)
        listPreviewLines = clipboardListPreviewLines(prefs.getInt(CLIPBOARD_LIST_PREVIEW_LINES_KEY, 1))
        closeAfterPaste = clipboardClosesAfterPaste(prefs)
        showSnippets = clipboardShowsSnippets(prefs)
    }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                CLIPBOARD_CARD_TEXT_SIZE_KEY -> cardTextPercent = clipboardCardTextPercent(prefs.getInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, 100))
                CLIPBOARD_LIST_LAYOUT_KEY -> listLayout = prefs.getBoolean(CLIPBOARD_LIST_LAYOUT_KEY, false)
                CLIPBOARD_LIST_PREVIEW_LINES_KEY -> listPreviewLines = clipboardListPreviewLines(prefs.getInt(CLIPBOARD_LIST_PREVIEW_LINES_KEY, 1))
                CLIPBOARD_CLOSE_AFTER_PASTE_KEY -> closeAfterPaste = clipboardClosesAfterPaste(prefs)
                CLIPBOARD_SNIPPETS_KEY -> showSnippets = clipboardShowsSnippets(prefs)
                null -> syncDisplayPrefs()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        store.refresh()
        syncDisplayPrefs()
    }
    LaunchedEffect(Unit) { store.refresh() }
    val manager = remember(context) { ClipboardManager.getInstance(context) }
    // 短信里点链接、电话「复制」时键盘可能一直没收起，监听又没读到：打开面板时补读那一条（用户 11-03）。
    LaunchedEffect(manager) { runCatching { manager.readMissedCopy(boardOpened = true) } }
    val groupStore = remember(context) { ClipboardGroupStore.getInstance(context) }
    val groups by groupStore.state.collectAsState()
    // Back from the add / edit form: the board opens on the tab it was closed from.
    val returnTab = remember(groupStore) { if (showControls) groupStore.takeReturnTab() else null }
    val unpinnedTotal by manager.unpinnedCount.collectAsState()
    val room by manager.room.collectAsState()
    // 手动开的无痕（不含密码框、剪贴板搜索自动生效的那种）：面板顶上说明新复制的为什么没进来。
    val incognito = com.kingzcheung.xime.ui.keyboard.rememberQuickToggleStates().incognito
    // A search submitted from the keyboard search bar shows only its matches (fixed records too).
    val boardQuery by manager.boardQuery.collectAsState()
    // 常用语、图片、表单返回和搜索都有明确的打开位置，不能被上次普通浏览覆盖，也不能反过来把常用语位置写成普通浏览记忆（#874）。
    val phrasesTab = remember(phrases, groups) {
        if (phrases && showControls) clipboardTabs(groups).firstOrNull { it is ClipboardTab.Group }?.key else null
    }
    val targetTab = returnTab ?: phrasesTab
    val normalBoard = liveQuery == null && boardQuery.isBlank() && !initialImages && !incognito && !phrases
    val pendingCopy by manager.pendingBoardCopy.collectAsState()
    val resume = remember(manager, phrases) {
        manager.boardPosition?.takeIf { normalBoard && targetTab == null && clipboardTabs(groups).any { tab -> tab.key == it.tabKey } }
    }
    DisposableEffect(manager) {
        if (resume != null) manager.restoreHistoryWindow(resume.historySize)
        onDispose { manager.resetHistoryWindow() }
    }
    var searchResults by remember { mutableStateOf<List<ClipboardItem>?>(null) }
    // 库读不出来时当作没搜到；抛出去键盘会退出。
    suspend fun found(search: suspend () -> List<ClipboardItem>): List<ClipboardItem> = try {
        search()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        com.kingzcheung.xime.util.FileLogger.e("Clipboard", "Search failed", e)
        emptyList()
    }
    LaunchedEffect(boardQuery, liveQuery, textItems) {
        if (liveQuery != null) {
            if (!liveQuery.isBlank) kotlinx.coroutines.delay(120) // Typing a word does not query per key.
            searchResults = if (liveQuery.isBlank) null else found { manager.search(liveQuery) }
            return@LaunchedEffect
        }
        if (boardQuery.isNotBlank()) kotlinx.coroutines.delay(120) // Typing a word does not query per key.
        searchResults = if (boardQuery.isBlank()) null else found { manager.search(boardQuery) }
    }
    DisposableEffect(manager) { onDispose { if (!keepQueryOnDispose) manager.boardQuery.value = "" } }
    val shownText = searchResults ?: textItems
    val pins = remember(shownText, storedPins, pendingTextPins) {
        clipboardPinnedKeys(shownText, storedPins, pendingTextPins)
    }
    LaunchedEffect(textItems, pendingPinJobs) {
        val inFlight = pendingTextPins.filterKeys { it in pendingPinJobs }
        val completed = pendingTextPins.filterKeys { it !in pendingPinJobs }
        pendingTextPins = inFlight + pendingClipboardTextPins(textItems, completed)
    }
    ClipboardBoardView(shownText, if (searchResults != null) emptyList() else images, initialImages, expanded, pins, photoAccess, failure,
        onBack, onQuickSend, onSelectText, onImageSelect, onSplit, onAddQuick,
        onPinsChange = { updated ->
            val changedTextPins = ((pins - updated) + (updated - pins)).mapNotNull { key ->
                key.takeIf { it.startsWith("text:") }?.removePrefix("text:")?.toLongOrNull()
                    ?.let { id -> id to (key in updated) }
            }.toMap()
            pendingTextPins = pendingTextPins + changedTextPins
            storedPins = updated.filterTo(mutableSetOf()) { it.startsWith("image:") }
            synchronized(prefs) {
                val unmigratedTextPins = prefs.getStringSet("pins", emptySet()).orEmpty()
                    .filterTo(mutableSetOf()) { it.startsWith("text:") }
                prefs.edit().putStringSet("pins", storedPins + unmigratedTextPins).apply()
            }
            val manager = ClipboardManager.getInstance(context)
            changedTextPins.forEach { (id, pinned) ->
                val job = manager.setClipboardPinned(id, pinned)
                pendingPinJobs = pendingPinJobs + (id to job)
                scope.launch {
                    job.join()
                    if (pendingPinJobs[id] === job) {
                        if (job.isCancelled) {
                            pendingTextPins = pendingTextPins - id
                            Toast.makeText(context, "无法保存固定状态，请重试", Toast.LENGTH_SHORT).show()
                        }
                        pendingPinJobs = pendingPinJobs - id
                    }
                }
            }
        },
        onRemove = { cards ->
            onRemoveText(cards.filterIsInstance<ClipboardCard.Text>().map { it.item.id })
            store.removeImages(cards.filterIsInstance<ClipboardCard.Image>().map { it.item.uri }.toSet())
        },
        onPhotoAccess = {
            if (store.recentScreenshotsEnabled()) store.enableRecentScreenshots(false)
            else context.startActivity(Intent(context, ImageAccessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        onPick = { context.startActivity(Intent(context, ImageAccessActivity::class.java)
            .putExtra("pick_image", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
        onSystemPaste = onSystemPaste, onShare = onImageShare, onPullRemote = onPullRemote, modifier = modifier,
        onAddPinned = onAddPinned, onEditText = onEditText, onDismissFailure = store::clearPasteFailure,
        onRecognizeDocument = onRecognizeDocument, onTranslateText = onTranslateText,
        unpinnedTextTotal = unpinnedTotal, onLoadMore = { if (searchResults == null) manager.loadMoreHistory() },
        onClearUnpinned = { images ->
            // Clearing means all unfixed history in the database, not only the pages read so far.
            manager.clearAll()
            store.removeImages(images.filterIsInstance<ClipboardCard.Image>().map { it.item.uri }.toSet())
        },
        onClearCategory = { filter, records ->
            // 这一类的文字整个历史都删（没读进面板的页也算），图片只删这一类里没固定的。
            manager.clearCategory(filter)
            store.removeImages(records.filterIsInstance<ClipboardCard.Image>().map { it.item.uri }.toSet())
        },
        countCategory = { filter -> manager.countCategory(filter) }, cardMaxLines = CLIPBOARD_AUTO, cardTextPercent = cardTextPercent, imageHeight = ClipboardImageHeight.FULL,
        recentImageCount = CLIPBOARD_AUTO,
        onSelectPart = onSelectPart?.takeIf { showSnippets },
        listLayout = listLayout,
        listPreviewLines = listPreviewLines,
        onListLayoutChange = { value ->
            listLayout = value
            prefs.edit().putBoolean(CLIPBOARD_LIST_LAYOUT_KEY, value).apply()
        },
        searchQuery = (liveQuery?.display ?: boardQuery).takeIf { it.isNotBlank() },
        onClearSearch = { manager.boardQuery.value = "" }, searchChip = liveQuery == null,
        onOpenSearch = onOpenSearch, full = room.full, showControls = showControls,
        incognito = incognito && showControls,
        onIncognitoOff = { com.kingzcheung.xime.settings.SettingsPreferences.setIncognito(context, false) },
        screenshotAccess = screenshotsNeedAccess && showControls,
        onAllowScreenshots = { context.startActivity(Intent(context, ImageAccessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
        onHideScreenshots = { store.enableRecentScreenshots(false) },
        closeAfterPaste = closeAfterPaste, onCloseAfterPasteChange = { value ->
            closeAfterPaste = value
            prefs.edit().putBoolean(CLIPBOARD_CLOSE_AFTER_PASTE_KEY, value).apply()
        },
        groups = groups, initialTabKey = targetTab,
        phrasesMissingGroup = phrases && showControls && groups.groups.isEmpty(),
        initialPosition = resume,
        newCopyAt = pendingCopy.takeIf { normalBoard && targetTab == null },
        onCopyLocated = manager::acknowledgeBoardCopy,
        onRememberPosition = if (normalBoard) manager::rememberBoardPosition else null,
        // Source changes must not reuse grid animation state from the text-only board.
        galleryPhotosEnabled = galleryPhotosEnabled,
        onAssignGroup = groupStore::assign,
        onManageGroups = { record ->
            groupStore.setKeyboardEntry(record)
            context.startActivity(com.kingzcheung.xime.service.settingsActivityIntent(context,
                com.kingzcheung.xime.ui.settings.SettingsRoutes.ClipboardGroups))
            // The keyboard left open covered 新建分组 on the settings page (tablet 11-05); Back there returns here.
            hideKeyboardFrom(context)
        },
        onOpenSettings = {
            context.startActivity(com.kingzcheung.xime.service.settingsActivityIntent(context,
                com.kingzcheung.xime.ui.settings.SettingsRoutes.ClipboardPanel))
        },
        onFormOpen = { tab, adding ->
            groupStore.setReturnTab(tab.key)
            if (adding) groupStore.setAddTarget((tab as? ClipboardTab.Group)?.group?.id)
        },
        onReorderGroup = groupStore::setRecordOrder,
        pinOrder = pinOrder,
        onReorderPins = { keys ->
            pinOrder = keys
            prefs.edit().putString(CLIPBOARD_PIN_ORDER_KEY, encodePinOrder(keys)).apply()
        },
        onFeedback = onFeedback)
}

/** Closes the keyboard this board is in (it runs inside the input method service). */
internal fun hideKeyboardFrom(context: Context) {
    generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<android.inputmethodservice.InputMethodService>().firstOrNull()?.requestHideSelf(0)
}

/** [ClipboardBoardView] 的 cardMaxLines / recentImageCount 传这个：按面板大小自己算。 */
internal const val CLIPBOARD_AUTO = -1

/**
 * 多选时每一栏自己的全选（用户 11-11：圈圈放到分栏那里）：固定栏的全选只选固定的，下面那栏只选没固定的，
 * 互不影响。[fixed] 选哪一栏。
 */
internal fun clipboardSectionKeys(cards: List<ClipboardCard>, pins: Set<String>, fixed: Boolean): Set<String> =
    cards.filter { (it.key in pins) == fixed }.mapTo(mutableSetOf()) { it.key }

/** 点一栏的全选圈：这栏没全选上就补齐，已全选就只取消这一栏，另一栏选了的留着。 */
internal fun toggleClipboardSection(selected: Set<String>, section: Set<String>): Set<String> =
    if (section.isNotEmpty() && selected.containsAll(section)) selected - section else selected + section

/** 剪贴板卡片字号（#497，默认 100 = 和现在一样）：给老人看的放大几档，只放大卡片里的字。 */
internal const val CLIPBOARD_CARD_TEXT_SIZE_KEY = "card_text_percent"
internal val CLIPBOARD_CARD_TEXT_SIZE_CHOICES = listOf(100, 115, 130, 150)

internal fun clipboardCardTextPercent(stored: Int): Int = if (stored in CLIPBOARD_CARD_TEXT_SIZE_CHOICES) stored else 100

/**
 * Preference (board prefs): close the clipboard after a text record is put into the text. On by
 * default, as before; off keeps the clipboard (or the search's matches) open to paste several.
 */
internal const val CLIPBOARD_CLOSE_AFTER_PASTE_KEY = "close_after_paste"

/**
 * 卡片上只画得下几行，交给 Text 的只取开头一段。整段长文（几万字的复制）每次排版都要量完整段，
 * 主线程一量几秒，按键排队超时（#536 ColorOS 17 ANR，栈在剪贴板瀑布流测量文字）。点了照样用完整内容。
 */
internal fun clipboardPreviewText(text: String, limit: Int = CLIPBOARD_PREVIEW_CHARS): String {
    val start = firstNonBlankLineStart(text)
    if (text.length - start <= limit) return if (start == 0) text else text.substring(start)
    val maxEnd = start + limit
    val end = if (Character.isHighSurrogate(text[maxEnd - 1])) maxEnd - 1 else maxEnd
    return text.substring(start, end) + "…"
}

/** #941：跳过开头空白行（保留正文首行前导缩进与粘贴原文），O(前导空白行) 扫描零大串切分。 */
private fun firstNonBlankLineStart(text: String): Int {
    var lineStart = 0
    var lineHasNonSpace = false
    for (i in text.indices) {
        val c = text[i]
        if (c == '\n') {
            if (lineHasNonSpace) return lineStart
            lineStart = i + 1
            lineHasNonSpace = false
        } else if (c != '\r' && !c.isWhitespace()) {
            lineHasNonSpace = true
        }
    }
    return if (lineHasNonSpace) lineStart else 0
}

internal const val CLIPBOARD_PREVIEW_CHARS = 400

internal fun clipboardClosesAfterPaste(prefs: android.content.SharedPreferences): Boolean =
    prefs.getBoolean(CLIPBOARD_CLOSE_AFTER_PASTE_KEY, true)

internal fun clipboardClosesAfterPaste(context: Context): Boolean =
    clipboardClosesAfterPaste(context.getSharedPreferences("clipboard_board", Context.MODE_PRIVATE))

/**
 * 「记录下显示可点的片段」（他 12-13，参照微信输入法）：每条文字记录下面一排小块（网址、号码、邮箱、短语、英文词组），
 * 点一块只上屏那一段。默认开。拆法见 [com.kingzcheung.xime.clipboard.ClipboardSnippets]。
 */
internal const val CLIPBOARD_SNIPPETS_KEY = "snippet_chips"

internal fun clipboardShowsSnippets(prefs: android.content.SharedPreferences): Boolean =
    prefs.getBoolean(CLIPBOARD_SNIPPETS_KEY, true)

/** 「粘贴后移到最前」（#299）：点一条历史记录上屏后，这条排回最前面。默认关，顺序照复制时间。 */
internal const val CLIPBOARD_PASTE_TO_TOP_KEY = "paste_to_top"

internal fun clipboardMovesPastedToTop(context: Context): Boolean =
    context.getSharedPreferences("clipboard_board", Context.MODE_PRIVATE).getBoolean(CLIPBOARD_PASTE_TO_TOP_KEY, false)

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ClipboardBoardView(
    textItems: List<ClipboardItem>, images: List<ClipboardImage>, initialImages: Boolean, expanded: Boolean,
    pins: Set<String>, photoAccess: Boolean, failure: ImagePasteFailure?,
    onBack: () -> Unit, onQuickSend: () -> Unit, onSelectText: (String) -> Unit,
    onSelectImage: (ClipboardImage) -> Unit, onSplit: (String, Long) -> Unit, onAddQuick: (Long) -> Unit,
    onPinsChange: (Set<String>) -> Unit, onRemove: (List<ClipboardCard>) -> Unit,
    onPhotoAccess: () -> Unit, onPick: () -> Unit, onSystemPaste: () -> Unit,
    onShare: (ClipboardImage, String?) -> Unit, onPullRemote: (() -> Unit)?, modifier: Modifier = Modifier,
    onAddPinned: (() -> Unit)? = null, onEditText: ((Long, String, String) -> Unit)? = null,
    onDismissFailure: () -> Unit = {},
    onRecognizeDocument: (() -> Unit)? = null,
    /** 长按菜单的「翻译」；null 不显示。密码记录没有这一项。 */
    onTranslateText: ((String) -> Unit)? = null,
    /** Unfixed text records in the whole history; -1 when only [textItems] is known. */
    unpinnedTextTotal: Int = -1,
    onLoadMore: () -> Unit = {},
    /** Clears all unfixed history; receives the unfixed images to remove. Null deletes [textItems] only. */
    onClearUnpinned: ((List<ClipboardCard>) -> Unit)? = null,
    /**
     * 「清空这一类」（12-13）：删掉这一类里没固定、没分组的记录，整个历史都算（没读进面板的页也删）；收到这一类
     * 没固定的图片另删。null 时只删面板里读到的 [textItems]。
     */
    onClearCategory: ((ClipboardFilter, List<ClipboardCard>) -> Unit)? = null,
    /** 这一类在整个历史里有几条没固定、没分组的文字记录，确认框用；null 时只数读到的。 */
    countCategory: (suspend (ClipboardFilter) -> Int)? = null,
    /** 点记录下的一小块上屏：(那一段, 原文)；null 不画那一排小块。 */
    onSelectPart: ((String, String) -> Unit)? = null,
    /** 文字卡片最多几行；[CLIPBOARD_AUTO] 按记录区高度和字号自己算（12-07 起面板都这样）。 */
    cardMaxLines: Int = 4,
    /** 记录卡片的字号，100 = 跟键盘一样（#497）。只放大卡片里的字，顶栏、分栏不变。 */
    cardTextPercent: Int = 100,
    imageHeight: ClipboardImageHeight = ClipboardImageHeight.STANDARD,
    /** 「全部」shows only this many of the newest unfixed pictures; 0 shows them all, [CLIPBOARD_AUTO] two rows' worth. */
    recentImageCount: Int = 0,
    /** 列表: one record per row, recent pictures in one sideways row; false is the 瀑布流平铺 of several columns. */
    listLayout: Boolean = false,
    listPreviewLines: Int = 1,
    /** Switches between 平铺 and 列表 from the button in the top row; null hides the button. */
    onListLayoutChange: ((Boolean) -> Unit)? = null,
    /** The search shown in the board, or null; its chip clears it. */
    searchQuery: String? = null,
    onClearSearch: () -> Unit = {},
    onOpenSearch: (() -> Unit)? = null,
    /** False while the keyboard search field above shows the query: no second copy of it here. */
    searchChip: Boolean = true,
    /** History has reached its capacity: new copies are not being saved. */
    full: Boolean = false,
    /** The manual incognito switch is on: new copies are not being saved; existing records still work. */
    incognito: Boolean = false,
    onIncognitoOff: () -> Unit = {},
    /** 最近截图开着但没有相册权限：「全部」「图片」顶上一行「允许」。 */
    screenshotAccess: Boolean = false,
    onAllowScreenshots: () -> Unit = {},
    onHideScreenshots: () -> Unit = {},
    /** False hides the category / actions row (a short search results area). */
    showControls: Boolean = true,
    /** The "close after paste" switch shown in the more menu; null hides it. */
    closeAfterPaste: Boolean? = null,
    onCloseAfterPasteChange: (Boolean) -> Unit = {},
    /** The user's groups: tabs after the built-in categories, and what is in each. */
    groups: ClipboardGroupState = ClipboardGroupState(),
    /** Tab key to open on instead of 全部 / 图片 (back from the add / edit form). */
    initialTabKey: String? = null,
    /** 工具栏点「常用语」打开但用户尚未建任何分组时，在「全部」顶上给一行新建分组提示（#1135）。 */
    phrasesMissingGroup: Boolean = false,
    initialPosition: ClipboardBoardPosition? = null,
    newCopyAt: Long? = null,
    onCopyLocated: (Long) -> Unit = {},
    onRememberPosition: ((ClipboardBoardPosition) -> Unit)? = null,
    /** Puts records into a group (null: out of their group); they are not fixed. */
    onAssignGroup: (Set<String>, String?) -> Unit = { _, _ -> },
    /**
     * Opens the group settings (new, rename, delete); null hides those entries. The argument is the
     * record whose 分组 menu offered 新建分组 (the new group takes it); null from 管理分组.
     */
    onManageGroups: ((String?) -> Unit)? = null,
    /** Opens Settings › 剪贴板面板 (the switches of this menu and the board's other settings); null hides it. */
    onOpenSettings: (() -> Unit)? = null,
    /** The add (true) or edit form is about to open from this tab. */
    onFormOpen: (ClipboardTab, Boolean) -> Unit = { _, _ -> },
    /** Saves the order a group's records were dragged to while selecting (group id, record keys); null: no sorting. */
    onReorderGroup: ((String, List<String>) -> Unit)? = null,
    /** The order the fixed records were dragged to (record keys); see [inPinOrder]. */
    pinOrder: List<String> = emptyList(),
    /** Saves the dragged order of the fixed records (「排序」 on a fixed record); null: no sorting. */
    onReorderPins: ((List<String>) -> Unit)? = null,
    /** Whether recent gallery photos are included in the screenshot feed. */
    galleryPhotosEnabled: Boolean = false,
    /** 点击面板内按钮、标签与记录时的按键音与振动反馈。 */
    onFeedback: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val appContext = LocalContext.current.applicationContext
    val speaker = remember(appContext) { AppSpeech.get(appContext) }
    // 正在朗读的剪贴板记录（它的 key）；别处的朗读或没在读为 null。
    var speakingKey by remember(speaker) { mutableStateOf(speaker.speaking?.takeIf { it.source == SpeechSource.CLIPBOARD }?.tag) }
    DisposableEffect(speaker) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val listening = speaker.listen {
            main.post { speakingKey = speaker.speaking?.takeIf { it.source == SpeechSource.CLIPBOARD }?.tag }
        }
        onDispose { listening.close() }
    }
    val tabs = remember(groups) { clipboardTabs(groups) }
    var chosenTab by remember(initialImages) { mutableStateOf<ClipboardTab>(
        tabs.firstOrNull { it.key == (initialTabKey ?: initialPosition?.tabKey) }
            ?: ClipboardTab.Category(if (initialImages) ClipboardFilter.IMAGE else ClipboardFilter.ALL)) }
    var manuallyChosen by remember(initialImages) { mutableStateOf(false) }
    fun chooseTab(item: ClipboardTab) {
        manuallyChosen = true
        chosenTab = item
    }
    // A renamed group keeps its tab; a deleted group or hidden category falls back to 全部.
    val tab = tabs.resolve(chosenTab)
    var menu by remember { mutableStateOf(false) }
    var moreAnchor by remember { mutableStateOf(ClipboardMenuAnchor()) }
    var deleteAnchor by remember { mutableStateOf(ClipboardMenuAnchor()) }
    val boardCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val recordsCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val moreBounds = remember { arrayOf(Rect.Zero) }
    val deleteBounds = remember { arrayOf(Rect.Zero) }
    // Each record's drawn bounds, so the long-press highlight is exactly the card (grid cell offsets
    // leave out the grid's content padding).
    val cardBounds = remember { mutableMapOf<String, Rect>() }
    // Deleted records leave at once. Unpinning them first would move a pin into recent history before
    // the delete lands, and the grid would scroll after it.
    var removing by remember { mutableStateOf(emptySet<String>()) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var selecting by remember { mutableStateOf(false) }
    // 「排序」：多选时固定内容排成一条一行，长按拖动（和分组排序一样）；退出多选就结束。
    var sortingPins by remember { mutableStateOf(false) }
    LaunchedEffect(selecting) { if (!selecting) sortingPins = false }
    // Kept passwords the user chose to see (#95); hidden again when the board closes.
    var revealed by remember { mutableStateOf(emptySet<String>()) }
    var pinsExpanded by remember(initialImages) { mutableStateOf(initialPosition?.pinsExpanded == true) }
    var itemMenu by remember { mutableStateOf<ClipboardItemMenuAnchor?>(null) }
    // The 分组 choice opened from a record's menu, in the same place.
    var groupMenu by remember { mutableStateOf<ClipboardItemMenuAnchor?>(null) }
    // Physical-keyboard focus inside an open record menu or confirmation, and its entries.
    var menuFocus by remember { mutableStateOf(0) }
    val keyboardMenuEntries = remember { arrayOf<List<com.kingzcheung.xime.ui.common.CompactActionMenuEntry>>(emptyList()) }
    var deleting by remember { mutableStateOf<List<ClipboardCard>?>(null) }
    // True while the delete confirmation is the "clear all unfixed" one.
    var clearingAll by remember { mutableStateOf(false) }
    // The category whose unfixed records the delete confirmation clears (「清空「电话」」), or null.
    var clearingCategory by remember { mutableStateOf<ClipboardFilter?>(null) }
    // 确认框不管从哪条路关掉（返回键、实体键盘取消、面板收起），清空的范围都跟着作废；不然下一次删单条会按
    // 「清空未固定」「清空这一类」去删一大片。删单条、删多选的入口也各自先清掉。
    LaunchedEffect(deleting == null) { if (deleting == null) { clearingAll = false; clearingCategory = null } }
    val all = remember(textItems, images, pins, removing, pinOrder) {
        clipboardCards(textItems, images, ClipboardFilter.ALL, pins, pinOrder).filterNot { it.key in removing }
    }
    LaunchedEffect(textItems, images) {
        if (removing.isNotEmpty()) removing = removing.intersect(
            clipboardCards(textItems, images, ClipboardFilter.ALL, pins).mapTo(mutableSetOf()) { it.key })
    }
    // 自动张数要知道面板多宽：先按屏幕宽估，量到真宽度后（悬浮、分屏更窄）再改一次。
    val screenWidthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.toFloat()
    var boardWidthDp by remember { mutableStateOf(screenWidthDp) }
    val imageCount = if (recentImageCount == CLIPBOARD_AUTO) clipboardAutoImageCount(boardWidthDp, listLayout) else recentImageCount
    val cards = remember(all, tab, groups, pins, imageCount) {
        all.filter { clipboardMatches(it, tab, groups) }.let { shown ->
            // A group's tab shows its records in the order they were dragged to (user 11-14).
            (tab as? ClipboardTab.Group)?.let { groups.inRecordOrder(it.group.id, shown) } ?: shown
        }.let { shown ->
            // 「全部」只留最新几张没固定的图片（用户 11-17）；「图片」页照旧全部显示。
            if ((tab as? ClipboardTab.Category)?.filter == ClipboardFilter.ALL) withRecentImageCount(shown, pins, imageCount)
            else shown
        }
    }
    // 等数据库列表带回这次复制，再决定是否恢复旧分类。主动点选的分类和专用入口优先。
    val newCopy = remember(newCopyAt, textItems) {
        newCopyAt?.let { at -> textItems.firstOrNull { it.timestamp == at && !it.sensitive && !it.isKept } }
    }
    val latestKey = newCopy?.let { ClipboardCard.Text(it).key }
    LaunchedEffect(newCopy, tab.key) {
        val card = ClipboardCard.Text(newCopy ?: return@LaunchedEffect)
        if (!clipboardMatches(card, tab, groups)) {
            // 当前主动浏览别的分类时不抢位置，留到下次普通打开再定位。
            if (initialPosition == null || manuallyChosen || selecting) return@LaunchedEffect
            chosenTab = tabs.first() // 全部
            pinsExpanded = false
        }
    }
    val keyboard = LocalClipboardKeyboardNavigation.current
    var focusedKey by remember(keyboard?.active, tab.key) { mutableStateOf<String?>(null) }
    // Switching categories or photo feeds must discard outgoing lazy item animations.
    // Keep the grid alive for ordinary history updates and in-category pin folding.
    val gridState = key(tab.key, searchQuery, listLayout, photoAccess, galleryPhotosEnabled) {
        rememberLazyStaggeredGridState()
    }
    // Near the end of what is loaded, read the next page of older history (again after each page
    // arrives, so a sparse category keeps filling until the whole history is read).
    val nearEnd by remember(gridState) { derivedStateOf {
        val info = gridState.layoutInfo
        info.totalItemsCount > 0 && (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 30
    } }
    LaunchedEffect(gridState, nearEnd, textItems.size) { if (nearEnd) onLoadMore() }
    val scope = rememberCoroutineScope()
    fun menuPosition(anchorInRoot: Rect, preferSide: Boolean): ClipboardMenuAnchor {
        val boardOrigin = boardCoordinates[0]?.boundsInRoot()?.topLeft ?: Offset.Zero
        val records = recordsCoordinates[0]?.boundsInRoot() ?: Rect.Zero
        val visible = gridState.layoutInfo.visibleItemsInfo.mapNotNull { cell ->
            if (all.none { it.key == cell.key }) return@mapNotNull null
            val rect = Rect(records.left + cell.offset.x, records.top + cell.offset.y,
                records.left + cell.offset.x + cell.size.width, records.top + cell.offset.y + cell.size.height)
                .intersect(records)
            rect.takeIf { it.width > 0 && it.height > 0 }?.translate(-boardOrigin)
        }
        return ClipboardMenuAnchor(anchorInRoot.translate(-boardOrigin), visible, preferSide)
    }
    fun changePinsExpansion(value: Boolean) {
        scope.launch {
            // Reset the scroll anchor before changing the keyed rows. A scrollToItem
            // after removal would reset the lazy item animator and discard fade-out.
            if (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0) {
                gridState.scrollToItem(0)
            }
            pinsExpanded = value
        }
    }
    LaunchedEffect(cards) {
        selected = selected.intersect(cards.mapTo(mutableSetOf()) { it.key })
    }
    LaunchedEffect(all, tab.key, pinsExpanded, failure) {
        // Anchors capture the visible grid at opening time. A background copy/update
        // can move a surviving record too; do not keep an obsolete source rectangle.
        menu = false; itemMenu = null; groupMenu = null; deleting = null
    }
    // A group keeps its records (never cleared or trimmed with history) without fixing them.
    fun assignGroup(keys: Set<String>, groupId: String?) = onAssignGroup(keys, groupId)
    val addPinned = onAddPinned?.let { add -> { onFormOpen(tab, true); add() } }
    val editText = onEditText?.let { edit -> { id: Long, text: String, code: String -> onFormOpen(tab, false); edit(id, text, code) } }
    DisposableEffect(keyboard) { onDispose { keyboard?.attach(null) } }
    CompositionLocalProvider(LocalClipboardFeedback provides onFeedback) {
    BoxWithConstraints(modifier.fillMaxSize().keyboardPanelBackground(colors.surface).testTag("clipboard-board")
        .onGloballyPositioned { boardCoordinates[0] = it }) {
        val menuDensity = LocalDensity.current
        // 仅在菜单确实打开且几何发生变化时关闭，避免剪贴板高刷拖动期间每像素取消并重建协程。
        val lastMenuBounds = remember { arrayOfNulls<List<Number>>(1) }
        val currentMenuBounds = listOf(constraints.maxWidth, constraints.maxHeight, menuDensity.density, menuDensity.fontScale)
        if (lastMenuBounds[0] != currentMenuBounds) {
            lastMenuBounds[0] = currentMenuBounds
            if (menu || itemMenu != null || groupMenu != null || deleting != null) {
                SideEffect {
                    menu = false; itemMenu = null; groupMenu = null; deleting = null
                }
            }
        }
        val list = remember(cards, listLayout) { clipboardListLayout(listLayout, cards) }
        val columns = if (list) 1 else clipboardColumnCount(maxWidth.value)
        val measuredWidth = maxWidth.value
        SideEffect { if (boardWidthDp != measuredWidth) boardWidthDp = measuredWidth }
        val compactControls = maxWidth.value / LocalDensity.current.fontScale < 360f
        val content = remember(cards, pins, columns, pinsExpanded) {
            clipboardBoardContent(cards, pins, columns, pinsExpanded)
        }
        val pinsActuallyExpanded = pinsExpanded && content.pinsCollapsible
        // 列表: recent pictures share one sideways row (user 11-14).
        val strip = remember(content, list) { if (list) clipboardImageStrip(content.recent) else null }
        val visibleCards = remember(content, strip) { if (strip == null) content.visible else content.pinned + strip.ordered }
        fun inStrip(key: String?) = strip?.images?.any { it.key == key } == true
        /** The grid cell showing [key]: its own, or the picture row for a picture in it. */
        fun visibleCell(key: String) = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key == key || (inStrip(key) && it.key == CLIPBOARD_IMAGE_STRIP_KEY)
        }
        val focused = focusedKey?.takeIf { key -> visibleCards.any { it.key == key } }
            ?: visibleCards.firstOrNull()?.key
        val showScreenshotAccess = screenshotAccess && searchQuery == null &&
            (tab as? ClipboardTab.Category)?.filter.let { it == ClipboardFilter.ALL || it == ClipboardFilter.IMAGE }
        val gridKeys = remember(content, strip, failure != null, full, incognito, showScreenshotAccess, selecting) {
            buildList {
                if (incognito) add("incognito")
                if (full) add("full")
                if (failure != null) add("failure")
                if (showScreenshotAccess) add("screenshot-access")
                if (selecting && content.pinned.isNotEmpty()) add("select-fixed")
                addAll(content.pinned.map { it.key })
                if (content.pinned.isNotEmpty() && content.recent.isNotEmpty()) add("pins-end")
                if (selecting && content.recent.isNotEmpty()) add("select-recent")
                if (strip == null) addAll(content.recent.map { it.key })
                else {
                    addAll(strip.before.map { it.key })
                    if (strip.images.isNotEmpty()) add(CLIPBOARD_IMAGE_STRIP_KEY)
                    addAll(strip.after.map { it.key })
                }
            }
        }
        // 换分类本身就会新建 gridState。只在第一次打开时按记录而非旧序号定位，避免新复制的内容顶走原位。
        var pending by remember { mutableStateOf(initialPosition) }
        LaunchedEffect(gridState, gridKeys, unpinnedTextTotal, textItems.size, keyboard?.active) {
            val saved = pending ?: return@LaunchedEffect
            if (saved.tabKey != tab.key || keyboard?.active == true || searchQuery != null || gridState.isScrollInProgress) {
                pending = null
                return@LaunchedEffect
            }
            if (saved.anchor != null && saved.anchor !in gridKeys &&
                textItems.count { !it.isPinned && !it.grouped } < minOf(saved.historySize, unpinnedTextTotal)) return@LaunchedEffect
            val index = saved.indexIn(gridKeys)
            if (index >= 0 && (index > 0 || saved.offset > 0)) gridState.scrollToItem(index, saved.offset)
            pending = null
        }
        // 位置恢复完成、卡片实际可见才算看过。停留在旧记录又收起时，下次仍能跳到新复制。
        val latestVisible by remember(gridState, latestKey) { derivedStateOf {
            latestKey != null && gridState.layoutInfo.visibleItemsInfo.any { it.key == latestKey }
        } }
        LaunchedEffect(pending, newCopy, latestVisible) {
            if (pending == null && latestVisible && newCopy != null) onCopyLocated(newCopy.timestamp)
        }
        val savePosition by rememberUpdatedState(onRememberPosition)
        val expandedPins by rememberUpdatedState(pinsExpanded)
        val currentItems by rememberUpdatedState(textItems)
        DisposableEffect(gridState) {
            onDispose {
                val save = savePosition
                if (save != null && pending == null) {
                    val index = gridState.firstVisibleItemIndex
                    val offset = gridState.firstVisibleItemScrollOffset
                    val anchor = if (index == 0 && offset == 0) null else
                        gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
                    save(ClipboardBoardPosition(tab.key, expandedPins, anchor, index, offset,
                        if (anchor == null) 0 else currentItems.count { !it.isPinned && !it.grouped }))
                }
            }
        }
        LaunchedEffect(focused, keyboard?.active, gridKeys) {
            if (keyboard?.active == true) {
                val index = gridKeys.indexOf(if (inStrip(focused)) CLIPBOARD_IMAGE_STRIP_KEY else focused)
                val visible = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == gridKeys.getOrNull(index) }
                if (index >= 0 && (visible == null || visible.offset.y < gridState.layoutInfo.viewportStartOffset ||
                    visible.offset.y + visible.size.height > gridState.layoutInfo.viewportEndOffset)) gridState.scrollToItem(index)
            }
        }
        fun openItemMenu(card: ClipboardCard, oneLine: Boolean) {
            val cell = visibleCell(card.key) ?: return
            val region = recordsCoordinates[0]?.boundsInRoot() ?: return
            val bounds = (cardBounds[card.key] ?: Rect(region.left + cell.offset.x, region.top + cell.offset.y,
                region.left + cell.offset.x + cell.size.width, region.top + cell.offset.y + cell.size.height))
                .intersect(region)
            menuFocus = 0
            itemMenu = ClipboardItemMenuAnchor(card, menuPosition(bounds, true).copy(corner = clipboardCardCorner(oneLine)))
        }
        SideEffect {
            keyboard?.attach { action ->
                val focusedCard = visibleCards.firstOrNull { it.key == (focusedKey?.takeIf { key -> key in gridKeys } ?: focused) }
                // Physical keys: Space opens the record menu, arrows move inside it, Enter runs the
                // highlighted action, Delete asks to delete the record, Esc closes the menu first.
                val openMenu = itemMenu ?: groupMenu
                if (openMenu != null || deleting != null) {
                    val entries = keyboardMenuEntries[0]
                    when (action) {
                        ClipboardNavigation.UP, ClipboardNavigation.LEFT ->
                            menuFocus = (menuFocus - 1).coerceAtLeast(0)
                        ClipboardNavigation.DOWN, ClipboardNavigation.RIGHT ->
                            menuFocus = (menuFocus + 1).coerceAtMost((entries.size - 1).coerceAtLeast(0))
                        ClipboardNavigation.CONFIRM -> entries.getOrNull(menuFocus)?.takeIf { it.enabled }?.let { entry ->
                            itemMenu = null; groupMenu = null; deleting = null; menuFocus = 0; entry.onClick()
                        }
                        ClipboardNavigation.CANCEL -> { itemMenu = null; groupMenu = null; deleting = null }
                        else -> Unit
                    }
                    return@attach true
                }
                if (menu && action == ClipboardNavigation.CANCEL) { menu = false; return@attach true }
                if (!menu && !selecting && action == ClipboardNavigation.MENU) {
                    focusedCard?.let { card -> openItemMenu(card, content.pinned.any { it.key == card.key }) }
                    return@attach true
                }
                if (!menu && !selecting && action == ClipboardNavigation.DELETE) {
                    focusedCard?.let { card ->
                        val cell = visibleCell(card.key)
                        val region = recordsCoordinates[0]?.boundsInRoot()
                        if (cell != null && region != null) {
                            deleteAnchor = menuPosition(Rect(region.left + cell.offset.x, region.top + cell.offset.y,
                                region.left + cell.offset.x + cell.size.width, region.top + cell.offset.y + cell.size.height)
                                .intersect(region), true)
                            menuFocus = 0
                            clearingAll = false; clearingCategory = null; deleting = listOf(card)
                        }
                    }
                    return@attach true
                }
                if (!menu && !selecting && itemMenu == null && groupMenu == null && deleting == null) {
                    if (action == ClipboardNavigation.CONFIRM) {
                        visibleCards.firstOrNull { it.key == (focusedKey?.takeIf { key -> key in gridKeys } ?: focused) }?.let { card ->
                            when (card) {
                                is ClipboardCard.Text -> onSelectText(card.item.text)
                                is ClipboardCard.Image -> onSelectImage(card.item)
                            }
                            keyboard.close()
                        }
                    } else {
                        focusedKey = nextClipboardKey(visibleCards.map { it.key }, focusedKey?.takeIf { it in gridKeys } ?: focused, action, columns,
                            gridState.layoutInfo.visibleItemsInfo.map { ClipboardCell(it.key.toString(),
                                it.offset.x, it.offset.y, it.size.width, it.size.height) })
                    }
                }
                false
            }
        }

        Column(Modifier.fillMaxSize()) {
            if (showControls) Row(Modifier.fillMaxWidth().clipboardPanelExpandGesture()
                .testTag("clipboard-controls").padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (selecting) {
                    CompactClipboardAction(Icons.Default.Close, "退出多选", {
                        selecting = false
                        selected = emptySet()
                    }, "clipboard-exit-selection")
                    // 全选圈挪到每一栏的分栏处（下面的 select-fixed / select-recent），「已选」靠后放（用户 11-11）。
                    Spacer(Modifier.weight(1f))
                    Text("已选 ${selected.size}", color = colors.onSurface,
                        fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp)
                            .testTag("clipboard-selected-count"))
                    val unpin = selected.isNotEmpty() && selected.all { it in pins }
                    CompactClipboardAction(if (unpin) Icons.Default.LockOpen else Icons.Default.PushPin,
                        if (unpin) "取消固定所选" else "固定所选", {
                        onPinsChange(if (unpin) pins - selected else pins + selected)
                        selecting = false
                        selected = emptySet()
                    }, "clipboard-pin", enabled = selected.isNotEmpty(),
                        label = if (compactControls) null else if (unpin) "取消固定" else "固定")
                    CompactClipboardAction(Icons.Default.DeleteOutline, "删除所选",
                        { deleteAnchor = menuPosition(deleteBounds[0], false); clearingAll = false; clearingCategory = null; deleting = cards.filter { it.key in selected } }, "clipboard-delete",
                        enabled = selected.isNotEmpty(), label = if (compactControls) null else "删除",
                        modifier = Modifier.onGloballyPositioned { deleteBounds[0] = it.boundsInRoot() })
                } else {
                    // 保留深处的阅读位置，也能一步回到最新记录。
                    val latestIndex = remember(gridKeys, latestKey) { latestKey?.let(gridKeys::indexOf) ?: -1 }
                    if (latestIndex >= 0 && !latestVisible && pending == null && searchQuery == null) {
                        CompactClipboardAction(Icons.Default.VerticalAlignTop, "查看刚复制的内容", {
                            pending = null
                            scope.launch { gridState.scrollToItem(latestIndex) }
                        }, "clipboard-latest", label = "最新")
                    }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        searchQuery?.takeIf { searchChip }?.let { query ->
                            CompactClipboardFilter("🔍 $query ✕", true, onClearSearch,
                                Modifier.testTag("clipboard-search-chip"))
                        }
                        tabs.forEach { item ->
                            CompactClipboardFilter(item.label, tab.key == item.key, { chooseTab(item) },
                                Modifier.testTag("clipboard-filter:${item.key}"))
                        }
                    }
                    if (content.pinsCollapsible) {
                        Box(Modifier.heightIn(min = PanelCategoryHeight).clip(RoundedCornerShape(50))
                            .semantics { stateDescription = if (pinsActuallyExpanded) "已展开" else "已收起" }
                            .clickable(role = Role.Button,
                                onClickLabel = if (pinsActuallyExpanded) "收起" else "展开全部 ${content.pinnedCount} 条固定内容") {
                                onFeedback?.invoke()
                                changePinsExpansion(!pinsExpanded)
                            }.testTag("clipboard-pins-toggle").padding(horizontal = 2.dp),
                            contentAlignment = Alignment.Center) {
                            PinsFoldPill(if (pinsActuallyExpanded) "收起"
                                else if (compactControls) "${content.pinnedCount}" else "固定 ${content.pinnedCount}",
                                pinsActuallyExpanded, colors.onSurface)
                        }
                    }
                    onListLayoutChange?.let { change ->
                        // The icon shows the layout a tap switches to.
                        CompactClipboardAction(if (listLayout) Icons.Default.GridView else Icons.Default.ViewAgenda,
                            if (listLayout) "切换为平铺" else "切换为列表", { change(!listLayout) }, "clipboard-layout")
                    }
                    onOpenSearch?.let {
                        CompactClipboardAction(Icons.Default.Search, "搜索剪贴板", it, "clipboard-search")
                    }
                    addPinned?.let {
                        CompactClipboardAction(Icons.Default.Add,
                            (tab as? ClipboardTab.Group)?.let { group -> "新增到「${group.label}」" } ?: "新增固定内容",
                            it, "clipboard-add-pinned")
                    }
                    CompactClipboardAction(Icons.Default.MoreHoriz, "更多操作", {
                        moreAnchor = menuPosition(moreBounds[0], false); menu = !menu
                    }, "clipboard-more", modifier = Modifier.onGloballyPositioned { moreBounds[0] = it.boundsInRoot() })
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().testTag("clipboard-records-region")
                .onGloballyPositioned { recordsCoordinates[0] = it }
                .clipboardPanelCollapseGesture(!selecting && !menu && itemMenu == null && groupMenu == null && deleting == null) {
                    !gridState.canScrollBackward
                }
                .clipboardCategorySwipe(!selecting && !menu && itemMenu == null && groupMenu == null && deleting == null) { delta ->
                    chooseTab(tabs.afterSwipe(tab, delta))
                }) {
                val expansion = LocalClipboardPanelExpansion.current
                val density = LocalDensity.current
                // Expanding exposes more records, not taller cards. Use the normal keyboard's
                // records area even at the expanded endpoint, so releasing cannot reflow the grid.
                val chromeHeight = remember(expansion, maxWidth, density.fontScale) {
                    expansion?.let { kotlin.math.round(it.height) - maxHeight.value } ?: 0f
                }
                val stableRecordsHeight = expansion?.let { (it.collapsedHeight - chromeHeight).coerceAtLeast(0f) }
                    ?: maxHeight.value
                val pinnedHeight = clipboardPinnedPreviewHeight(stableRecordsHeight).dp
                // The list layout's picture row: every picture the same small square, the row scrolls sideways.
                val stripHeight = pinnedHeight.coerceAtLeast(ClipboardImageMinHeight.dp)
                val lines = if (cardMaxLines == CLIPBOARD_AUTO)
                    clipboardAutoCardLines(stableRecordsHeight, cardTextPercent, density.fontScale, list, listPreviewLines) else cardMaxLines
                @Composable
                fun RecordCard(card: ClipboardCard, fixedRecords: Boolean, previewHeight: Dp?, modifier: Modifier) {
                    val chosen = card.key in selected
                    val cardDensity = if (cardTextPercent == 100) density
                        else androidx.compose.ui.unit.Density(density.density, density.fontScale * cardTextPercent / 100f)
                    androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides cardDensity) {
                    ClipboardRecordCard(card = card, pinned = card.key in pins, chosen = chosen, maxLines = lines,
                        masked = card is ClipboardCard.Text && card.item.sensitive && card.key !in revealed,
                        selecting = selecting, keyboardFocused = keyboard?.active == true && card.key == focused,
                        previewHeight = previewHeight,
                        // 记下的密码不拆；折起来的固定行、多选时不画。
                        onSnippet = (card as? ClipboardCard.Text)?.takeIf { !it.item.sensitive && !selecting && previewHeight == null }
                            ?.let { text -> onSelectPart?.let { select -> { part: String -> select(part, text.item.text) } } },
                        imageHeight = imageHeight, recordsHeightDp = stableRecordsHeight,
                        modifier = modifier.onGloballyPositioned { cardBounds[card.key] = it.boundsInRoot() },
                        onClick = {
                            focusedKey = card.key
                            if (selecting) selected = if (chosen) selected - card.key else selected + card.key
                            else when (card) {
                                is ClipboardCard.Text -> onSelectText(card.item.text)
                                is ClipboardCard.Image -> onSelectImage(card.item)
                            }
                        }, onLongClick = {
                            if (selecting) {
                                selected = if (chosen) selected - card.key else selected + card.key
                            } else openItemMenu(card, fixedRecords)
                        })
                    }
                }
                // 多选时在自定义分组里：记录排成「排列」面板那样的一条一行，点选、长按拖动排序（用户 11-14）。
                val sortGroup = (tab as? ClipboardTab.Group)?.group?.id?.takeIf { selecting && onReorderGroup != null }
                // 「全部」里排序固定内容：只列固定的（折起来的也列全），拖完松手就存（用户 12-01）。
                val sortPins = selecting && sortingPins && onReorderPins != null && sortGroup == null &&
                    (tab as? ClipboardTab.Category)?.filter == ClipboardFilter.ALL
                if (sortGroup != null) ClipboardGroupSortList(cards, selected, revealed,
                    onToggle = { key -> selected = if (key in selected) selected - key else selected + key },
                    onToggleAll = { selected = toggleClipboardSection(selected, cards.mapTo(mutableSetOf()) { it.key }) },
                    onSave = { onReorderGroup?.invoke(sortGroup, it) })
                else if (sortPins) {
                    val fixed = cards.filter { it.key in pins }
                    ClipboardGroupSortList(fixed, selected, revealed,
                        onToggle = { key -> selected = if (key in selected) selected - key else selected + key },
                        onToggleAll = { selected = toggleClipboardSection(selected, fixed.mapTo(mutableSetOf()) { it.key }) },
                        onSave = { onReorderPins?.invoke(it) })
                }
                // A different category or photo feed must own a different lazy composition.
                // Merely clearing records does not immediately clear fade-out item layers.
                else key(tab.key, searchQuery, listLayout, photoAccess, galleryPhotosEnabled) {
                    LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(columns), Modifier.fillMaxSize().testTag("clipboard-records"),
                    state = gridState,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalItemSpacing = 6.dp) {
                    if (incognito) item(key = "incognito", span = StaggeredGridItemSpan.FullLine) {
                        ClipboardIncognitoNotice(onIncognitoOff)
                    }
                    if (phrasesMissingGroup && searchQuery == null && groups.groups.isEmpty() &&
                        (tab as? ClipboardTab.Category)?.filter == ClipboardFilter.ALL) {
                        item(key = "phrases-no-group", span = StaggeredGridItemSpan.FullLine) {
                            ClipboardPhrasesNoGroupNotice(onManageGroups?.let { manage -> { manage(null) } })
                        }
                    }
                    if (full) item(key = "full", span = StaggeredGridItemSpan.FullLine) {
                        Text("固定和分组的记录占满了剪贴板，新复制的内容存不下。删掉一些后恢复。",
                            Modifier.padding(horizontal = 4.dp, vertical = 6.dp).testTag("clipboard-full"),
                            color = colors.error, fontSize = 13.sp)
                    }
                    if (failure != null) item(key = "failure", span = StaggeredGridItemSpan.FullLine) {
                        ClipboardImageFailureNotice(failure, onSystemPaste, onShare, onDismissFailure)
                    }
                    if (showScreenshotAccess) item(key = "screenshot-access", span = StaggeredGridItemSpan.FullLine) {
                        ClipboardScreenshotAccessNotice(onAllowScreenshots, onHideScreenshots)
                    }
                    if (cards.isEmpty()) item(span = StaggeredGridItemSpan.FullLine) {
                        Text(if (searchQuery != null) "没有找到「$searchQuery」" else when (val shown = tab) {
                            is ClipboardTab.Group -> "「${shown.label}」里还没有内容。长按记录选「分组」放进来，或点 + 新增。"
                            is ClipboardTab.Category ->
                                "暂无${if (shown.filter == ClipboardFilter.ALL) "剪贴板记录" else shown.label}，复制后会显示在这里。"
                        },
                            Modifier.padding(vertical = 24.dp), color = colors.onSurfaceVariant, fontSize = 14.sp)
                    }
                    fun LazyStaggeredGridScope.records(records: List<ClipboardCard>, fixedRecords: Boolean) {
                        items(records, key = { it.key }) { card ->
                            RecordCard(card, fixedRecords,
                                // Pins are one line; a recent picture follows 「图片高度」 (user 11-09), never
                                // taller than part of the board, so a tall screenshot does not fill it.
                                previewHeight = if (fixedRecords) ClipboardPinnedRowHeight
                                    else if (card is ClipboardCard.Image && imageHeight == ClipboardImageHeight.LOW) pinnedHeight
                                    else null,
                                // Lazy layout retains removed keyed items through fade-out. Keep one
                                // grid so collapsing pins does not flash or replace recent history.
                                modifier = Modifier.animateItem(
                                    fadeInSpec = keyboardPanelMotion(true),
                                    placementSpec = keyboardPanelMotion(pinsActuallyExpanded),
                                    fadeOutSpec = keyboardPanelMotion(false)))
                        }
                    }
                    // 多选时每一栏前面一行自己的全选圈（用户 11-11）。
                    fun LazyStaggeredGridScope.sectionSelectAll(fixed: Boolean) {
                        item(key = if (fixed) "select-fixed" else "select-recent", span = StaggeredGridItemSpan.FullLine) {
                            val section = clipboardSectionKeys(cards, pins, fixed)
                            val all = section.isNotEmpty() && selected.containsAll(section)
                            ClipboardSectionSelectAll(
                                label = when {
                                    fixed -> "全选固定"
                                    content.pinned.isEmpty() -> "全选"
                                    else -> "全选未固定"
                                } + " ${section.size}",
                                all = all, tag = if (fixed) "clipboard-select-fixed" else "clipboard-select-recent",
                                modifier = Modifier.animateItem(placementSpec = keyboardPanelMotion(pinsActuallyExpanded))) {
                                selected = toggleClipboardSection(selected, section)
                                // Folded pins: show what was selected before it can be deleted.
                                if (fixed && !all && content.pinsCollapsible) changePinsExpansion(true)
                            }
                        }
                    }
                    if (selecting && content.pinned.isNotEmpty()) sectionSelectAll(fixed = true)
                    records(content.pinned, fixedRecords = true)
                    if (content.pinned.isNotEmpty() && content.recent.isNotEmpty()) {
                        item(key = "pins-end", span = StaggeredGridItemSpan.FullLine) {
                            val motion = Modifier.animateItem(placementSpec = keyboardPanelMotion(pinsActuallyExpanded))
                            if (!content.pinsCollapsible) HorizontalDivider(motion.testTag("clipboard-pins-divider"), thickness = .5.dp,
                                color = colors.onSurface.copy(alpha = .18f))
                            else PinsFoldDivider(pinsActuallyExpanded, content.pinnedCount - content.pinned.size,
                                colors.onSurface, motion) { changePinsExpansion(!pinsExpanded) }
                        }
                    }
                    if (selecting && content.recent.isNotEmpty()) sectionSelectAll(fixed = false)
                    if (strip == null) records(content.recent, fixedRecords = false)
                    else {
                        records(strip.before, fixedRecords = false)
                        if (strip.images.isNotEmpty()) item(key = CLIPBOARD_IMAGE_STRIP_KEY, span = StaggeredGridItemSpan.FullLine) {
                            androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().height(stripHeight)
                                .animateItem(fadeInSpec = keyboardPanelMotion(true),
                                    placementSpec = keyboardPanelMotion(pinsActuallyExpanded),
                                    fadeOutSpec = keyboardPanelMotion(false))
                                .testTag("clipboard-image-strip"),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(strip.images.size, key = { strip.images[it].key }) { index ->
                                    RecordCard(strip.images[index], fixedRecords = false, previewHeight = stripHeight,
                                        modifier = Modifier.width(stripHeight))
                                }
                            }
                        }
                        records(strip.after, fixedRecords = false)
                    }
                    }
                }
            }
        }
        itemMenu?.let { anchor ->
            val card = anchor.card
            val actions = buildList {
                add(LongPressMenuEntry(Icons.Default.PushPin, if (card.key in pins) "取消固定" else "固定") {
                    onPinsChange(if (card.key in pins) pins - card.key else pins + card.key)
                })
                // 删除放在第二个（#414：最常用，放最底下要滑才看得到；点了还有确认）。
                add(LongPressMenuEntry(Icons.Default.DeleteOutline, "删除", colors.error) {
                    deleteAnchor = anchor.position; clearingAll = false; clearingCategory = null; deleting = listOf(card)
                })
                if (groups.groups.isNotEmpty() || onManageGroups != null) {
                    add(LongPressMenuEntry(Icons.Default.Folder, groups.groupOf(card.key)?.let { "分组：${it.name}" } ?: "分组",
                        tag = "clipboard-item-group") { menuFocus = 0; groupMenu = anchor })
                }
                if (card is ClipboardCard.Text && card.item.sensitive) {
                    // A kept password: no 分词 (its pieces would be ordinary records), shown only on request.
                    val shown = card.key in revealed
                    add(LongPressMenuEntry(if (shown) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        if (shown) "隐藏" else "显示", tag = "clipboard-item-reveal") {
                        revealed = if (shown) revealed - card.key else revealed + card.key
                    })
                    // Ordinary text hidden by mistake (user 11-09): back to an ordinary record, kept past the hour.
                    add(LongPressMenuEntry(Icons.Default.NoEncryption, "不是密码", tag = "clipboard-item-not-password") {
                        revealed = revealed - card.key
                        ClipboardManager.getInstance(appContext).markNotSensitive(card.item.id, card.item.text)
                    })
                } else if (card is ClipboardCard.Text) {
                    add(LongPressMenuEntry(Icons.Default.ContentCut, "分词") { onSplit(card.item.text, card.item.id) })
                    editText?.let { edit -> add(LongPressMenuEntry(Icons.Default.Edit, "编辑") {
                        edit(card.item.id, card.item.text, card.item.code)
                    }) }
                    onTranslateText?.let { translate -> add(LongPressMenuEntry(Icons.Default.Translate, "翻译",
                        tag = "clipboard-item-translate") { translate(card.item.text) }) }
                    // 朗读走全应用共用的系统 TTS 入口；正在读这一条时变成「停止朗读」。
                    val reading = speakingKey == card.key
                    add(LongPressMenuEntry(if (reading) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                        if (reading) "停止朗读" else "朗读", tag = "clipboard-item-speak") {
                        if (reading) speaker.stop(SpeechSource.CLIPBOARD)
                        else AppSpeech.speakForUser(appContext, SpeechRequest(card.item.text, SpeechSource.CLIPBOARD, tag = card.key))
                    })
                }
                add(LongPressMenuEntry(Icons.Default.DoneAll, "多选") {
                    selecting = true; selected = setOf(card.key)
                })
                // 固定的记录在「全部」里可以排序：拖成自己要的先后（用户 12-01）。
                if (onReorderPins != null && card.key in pins && (tab as? ClipboardTab.Category)?.filter == ClipboardFilter.ALL &&
                    content.pinnedCount > 1) {
                    add(LongPressMenuEntry(Icons.Default.SwapVert, "排序", tag = "clipboard-item-sort-pins") {
                        selecting = true; sortingPins = true; selected = emptySet()
                    })
                }
            }
            keyboardMenuEntries[0] = actions
            LongPressMenuOverlay(anchor.position.bounds, anchor.position.occupied,
                onDismiss = { itemMenu = null }, menuItems = actions, highlightCorner = anchor.position.corner,
                focusedIndex = menuFocus.takeIf { keyboard?.active == true })
        }
        groupMenu?.let { anchor ->
            val key = anchor.card.key
            val current = groups.groupOf(key)?.id
            val actions = buildList {
                groups.groups.forEach { group ->
                    add(LongPressMenuEntry(if (group.id == current) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        group.name, tag = "clipboard-group:${group.id}") { assignGroup(setOf(key), group.id) })
                }
                if (current != null) add(LongPressMenuEntry(Icons.Default.Close, "移出分组", tag = "clipboard-group-leave") {
                    assignGroup(setOf(key), null)
                })
                onManageGroups?.let { manage ->
                    // No group yet: the group made on the settings page takes this record (tablet 11-05).
                    val creating = groups.groups.isEmpty()
                    add(LongPressMenuEntry(if (creating) Icons.Default.Add else Icons.Default.Settings,
                        if (creating) "新建分组" else "管理分组", tag = "clipboard-group-manage") {
                        manage(key.takeIf { creating })
                    })
                }
            }
            keyboardMenuEntries[0] = actions
            LongPressMenuOverlay(anchor.position.bounds, anchor.position.occupied,
                onDismiss = { groupMenu = null }, menuItems = actions, title = "放入分组",
                highlightCorner = anchor.position.corner, tag = "clipboard-group-menu",
                focusedIndex = menuFocus.takeIf { keyboard?.active == true })
        }
        if (menu) {
            val actions = buildList {
                add(CompactActionMenuEntry(Icons.Default.DoneAll, "多选", enabled = cards.isNotEmpty(), tag = "clipboard-select") {
                    selecting = true; selected = emptySet()
                })
                // 「新增固定内容」顶栏已有 + 按钮，菜单里不再重复一条（12-07 菜单走查）。
                add(CompactActionMenuEntry(Icons.Default.Image, "添加图片", tag = "clipboard-pick", onClick = onPick))
                onRecognizeDocument?.let { action -> add(CompactActionMenuEntry(Icons.Default.DocumentScanner,
                    "拍照识别", tag = "clipboard-ocr", onClick = action)) }
                add(CompactActionMenuEntry(Icons.Default.PhotoLibrary, if (photoAccess) "关闭最近截图" else "启用最近截图",
                    tag = "clipboard-photos", onClick = onPhotoAccess))
                onPullRemote?.let { action -> add(CompactActionMenuEntry(Icons.Default.Sync, "同步", tag = "clipboard-sync", onClick = action)) }
                onManageGroups?.let { action -> add(CompactActionMenuEntry(Icons.Default.Folder, "管理分组",
                    tag = "clipboard-manage-groups") { action(null) }) }
                onOpenSettings?.let { action -> add(CompactActionMenuEntry(Icons.Default.Settings, "剪贴板设置",
                    tag = "clipboard-settings", onClick = action)) }
                closeAfterPaste?.let { on -> add(CompactActionMenuEntry(
                    if (on) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank, "上屏后自动关闭剪贴板",
                    tag = "clipboard-close-after-paste") { onCloseAfterPasteChange(!on) }) }
                // Records in a group stay, like fixed ones.
                // 在「电话」「邮箱」这类分类里，清空只清这一类（群友 12-13：只想删「电话」下面的）；
                // 在「全部」「未分类」和自建分组里照旧是清空所有没固定的。
                val category = (tab as? ClipboardTab.Category)?.filter?.takeIf { it.clearable }
                if (category != null) {
                    val unfixed = cards.filterNot { it.key in pins || it.key in groups.members }
                    // 历史分页读：读到的里面没有，没读到的页里可能还有。
                    val moreUnread = category != ClipboardFilter.IMAGE && unpinnedTextTotal >
                        textItems.count { !it.isPinned && !it.grouped }
                    add(CompactActionMenuEntry(Icons.Default.DeleteOutline, "清空「${category.label}」", colors.error,
                        enabled = unfixed.isNotEmpty() || moreUnread, tag = "clipboard-clear-category") {
                        deleteAnchor = moreAnchor; clearingAll = false; clearingCategory = category
                        deleting = unfixed
                    })
                } else {
                    add(CompactActionMenuEntry(Icons.Default.DeleteOutline, "清空未固定", colors.error,
                        enabled = all.any { it.key !in pins && it.key !in groups.members }, tag = "clipboard-clear") {
                        deleteAnchor = moreAnchor; clearingAll = onClearUnpinned != null; clearingCategory = null
                        deleting = all.filterNot { it.key in pins || it.key in groups.members }
                    })
                }
                add(CompactActionMenuEntry(Icons.Default.Close, "关闭菜单", tag = "clipboard-close-menu") {})
            }
            // 「…」菜单固定在按钮下方靠右（#414）：不再绕开当时看得到的记录找空位，记录一变位置就跟着变。
            CompactActionMenu(moreAnchor.bounds, actions, onDismiss = { menu = false },
                occupiedBounds = emptyList(), preferSide = false, minWidthFraction = 0.5f, tag = "clipboard-more-menu",
                surfaceTag = "clipboard-board-action-card")
        }
        deleting?.let { records ->
            val imageCount = records.count { it is ClipboardCard.Image }
            val category = clearingCategory
            val loadedText = records.size - imageCount
            // 清空一类：整个历史里这一类有几条（没读进面板的页也算），数出来之前先说读到的。
            val categoryText by produceState(loadedText, category, records) {
                if (category != null && countCategory != null) value = maxOf(loadedText, countCategory(category))
            }
            // Clearing all counts the whole unfixed history, including pages not read yet.
            val textCount = when {
                category != null -> categoryText
                clearingAll && unpinnedTextTotal >= 0 -> unpinnedTextTotal
                else -> loadedText
            }
            val where = category?.let { "「${it.label}」里" }.orEmpty()
            val title = when {
                imageCount == 0 -> "删除${where} $textCount 条文本记录？"
                textCount == 0 -> "删除${where} $imageCount 条图片记录？"
                else -> "删除${where} $textCount 条文本和 $imageCount 条图片记录？"
            }
            val actions = listOf(
                CompactActionMenuEntry(Icons.Default.DeleteOutline, "删除", colors.error, tag = "clipboard-confirm-delete") {
                    val clearAll = clearingAll && onClearUnpinned != null
                    val clearCategory = clearingCategory?.takeIf { onClearCategory != null }
                    clearingAll = false; clearingCategory = null
                    val keys = records.mapTo(mutableSetOf()) { it.key }
                    removing = removing + keys
                    when {
                        clearCategory != null -> onClearCategory?.invoke(clearCategory, records)
                        clearAll -> onClearUnpinned?.invoke(records)
                        else -> onRemove(records)
                    }
                    onPinsChange(pins - keys)
                    // A deleted record leaves its group.
                    keys.filter { it in groups.members }.takeIf { it.isNotEmpty() }?.let { onAssignGroup(it.toSet(), null) }
                    selected = emptySet(); selecting = false
                },
                CompactActionMenuEntry(Icons.Default.Close, "取消", tag = "clipboard-cancel-delete") {},
            )
            // Same anchored card as the record actions, in the same place, at full touch size.
            if (itemMenu == null) keyboardMenuEntries[0] = actions
            LongPressMenuOverlay(deleteAnchor.bounds, deleteAnchor.occupied,
                onDismiss = { deleting = null; clearingAll = false; clearingCategory = null },
                menuItems = actions, title = title, focusedIndex = menuFocus.takeIf { keyboard?.active == true },
                highlightCorner = deleteAnchor.corner,
                message = listOfNotNull(
                    "固定的和分组里的保留，删除后无法恢复。".takeIf { category != null },
                    // #1230：分组只是给记录贴的标签，删除删的是记录本身；只想拿出分组的人别误删。
                    "「全部」里也会删掉；只移出请点「分组」。"
                        .takeIf { !clearingAll && category == null && records.any { it.key in groups.members } },
                    "只移除剪贴板记录，保留原始图片。".takeIf { imageCount > 0 },
                ).joinToString("").ifEmpty { null },
                tag = "clipboard-delete-menu", surfaceTag = "clipboard-board-action-card")
        }
    }
    }
}

@Composable
private fun CompactClipboardFilter(label: String, isSelected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val feedback = LocalClipboardFeedback.current
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(isSelected) {
        if (isSelected) {
            // 重新打开时分类栏可能尚未测量，等首帧后再让靠右的当前分组露出来。
            withFrameNanos { }
            bringIntoView.bringIntoView()
        }
    }
    Box(modifier.bringIntoViewRequester(bringIntoView).heightIn(min = PanelCategoryHeight).clip(RoundedCornerShape(6.dp))
        .background(if (isSelected) frostedKeyColor(colors.secondaryContainer, colors.onSurface, glass) else Color.Transparent)
        .semantics { selected = isSelected }
        .clickable(role = Role.Tab) { feedback?.invoke(); onClick() }
        .padding(horizontal = 6.dp, vertical = PanelCategoryVerticalPadding), contentAlignment = Alignment.Center) {
        Text(label, color = if (isSelected) colors.onSecondaryContainer else colors.onSurfaceVariant,
            fontSize = 13.sp, lineHeight = 18.sp, fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipboardRecordCard(
    card: ClipboardCard, pinned: Boolean, chosen: Boolean, selecting: Boolean,
    keyboardFocused: Boolean, previewHeight: Dp?, maxLines: Int = 4,
    /** A recent picture without [previewHeight]: how tall, from its width, the records area and the picture. */
    imageHeight: ClipboardImageHeight = ClipboardImageHeight.STANDARD, recordsHeightDp: Float = Float.MAX_VALUE,
    /** A kept password not asked to be shown: dots instead of its text (#95). */
    masked: Boolean = false,
    /** 点记录下的一小块（他 12-13）；null 不画那一排。 */
    onSnippet: ((String) -> Unit)? = null,
    onClick: () -> Unit, onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val feedback = LocalClipboardFeedback.current
    val highlighted = chosen || keyboardFocused
    val shape = RoundedCornerShape(clipboardCardCorner(previewHeight == ClipboardPinnedRowHeight))
    val oneLine = previewHeight == ClipboardPinnedRowHeight
    val liquid = com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn()
    BoxWithConstraints(modifier.fillMaxWidth()
        .then(if (previewHeight != null) Modifier.height(previewHeight) else Modifier)
        .clip(shape)
        .background(frostedKeyColor(if (highlighted) colors.secondaryContainer else clipboardCardColor(),
            colors.onSurface, glass))
        // 黑白主题深色是纯黑底：卡片不铺灰，靠描边看出边界（与设置页卡片的 idleBorderAlpha 一致，#82）。
        // 液态玻璃：没选中的卡片用按键同款细亮边代替淡描边；选中、键盘焦点的 2dp 强调色描边不变。
        .then(if (!highlighted && liquid) Modifier.liquidGlassEdge(clipboardCardCorner(oneLine))
            else Modifier.border(if (highlighted) 2.dp else .5.dp,
                if (highlighted) colors.primary
                else colors.onSurface.copy(alpha = if (colors.surface.isNearBlack()) idleBorderAlpha(colors.surface) else .08f), shape))
        .semantics { focused = keyboardFocused; if (selecting) selected = chosen }
        .testTag("clipboard-card:${card.key}")
        .combinedClickable(role = if (selecting) Role.Checkbox else Role.Button,
            onClick = { feedback?.invoke(); onClick() }, onLongClick = onLongClick,
            onLongClickLabel = if (selecting) "切换选择" else "更多操作")) {
        when (card) {
            is ClipboardCard.Text -> {
                val text = card.item.text
                // 只在要画时拆，放到后台线程（长的一条手机上可能要几毫秒），拆过的从缓存直接拿，卡片高度不跳。
                val snippets by produceState(
                    if (onSnippet == null) emptyList() else com.kingzcheung.xime.clipboard.ClipboardSnippets.cached(text).orEmpty(),
                    text, onSnippet != null) {
                    value = if (onSnippet == null) emptyList()
                        else com.kingzcheung.xime.clipboard.ClipboardSnippets.cached(text)
                            ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                com.kingzcheung.xime.clipboard.ClipboardSnippets.of(text)
                            }
                }
                Column(Modifier.align(Alignment.CenterStart).fillMaxWidth()) {
                    Text(if (masked) com.kingzcheung.xime.clipboard.ClipboardLinkChoices.SENSITIVE_MASK
                        else clipboardPreviewText(text),
                        // A one-line record is as tall as a pinned row and its line sits in the middle; the old
                        // 48dp floor left a strip under the text (user 10-30). Longer text grows the card.
                        Modifier.fillMaxWidth()
                            .heightIn(min = if (previewHeight == null && snippets.isEmpty()) ClipboardPinnedRowHeight else 0.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                            .padding(start = if (selecting || pinned) 28.dp else 8.dp,
                                // 右下角「⋯」只让出 16dp（三个点画在最右边一窄条），一行记录照旧一行高（让 36dp 时 400dp 宽两列十个字就折成两行）。
                                end = if (!selecting) 16.dp else if (pinned) 26.dp else 8.dp,
                                top = if (oneLine) 0.dp else 8.dp,
                                bottom = if (oneLine) 0.dp else if (snippets.isNotEmpty()) 4.dp else 8.dp),
                        color = if (highlighted) colors.onSecondaryContainer else colors.onSurface,
                        fontSize = 16.sp, lineHeight = 23.sp,
                        maxLines = if (oneLine) 1 else if (previewHeight != null) 3 else maxLines,
                        overflow = TextOverflow.Ellipsis)
                    if (snippets.isNotEmpty() && onSnippet != null) ClipboardSnippetRow(snippets, card.key, onSnippet,
                        Modifier.padding(start = if (pinned) 28.dp else 8.dp, end = 24.dp, bottom = 8.dp))
                }
            }
            is ClipboardCard.Image -> {
                val context = LocalContext.current
                val density = LocalDensity.current
                val widthPx = constraints.maxWidth.coerceAtLeast(1)
                val uri = card.item.uri
                // Only 「完整」「按图片比例」 read the picture's size; a known one is used at once, so reopening never jumps.
                val aspect by produceState(ClipboardImageAspect.cached(uri), uri, imageHeight) {
                    if (imageHeight.followsPicture && value == null)
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            ClipboardImageAspect.read(context, uri)
                        }
                }
                val cardHeight = previewHeight ?: clipboardImageCardHeight(imageHeight,
                    with(density) { widthPx.toDp().value }, recordsHeightDp, aspect).dp
                val heightPx = with(density) { cardHeight.roundToPx() }
                val thumbnail = remember(context, card.item.uri, widthPx, heightPx) {
                    ImageRequest.Builder(context).data(card.item.uri)
                        .size(widthPx, heightPx.coerceAtLeast(1)).build()
                }
                // 「完整」fills the card's width like the others (user 11-18: a tall screenshot shown whole left wide
                // empty strips on both sides). The card already follows the picture's shape, so only a picture taller
                // than the board is cut, and it keeps its top (a screenshot's top is what tells it apart).
                val keepTop = previewHeight == null && imageHeight == ClipboardImageHeight.FULL
                AsyncImage(thumbnail, card.item.label, contentScale = ContentScale.Crop,
                    alignment = if (keepTop) Alignment.TopCenter else Alignment.Center,
                    modifier = if (previewHeight == null) Modifier.fillMaxWidth().height(cardHeight)
                    else Modifier.fillMaxSize())
                Canvas(Modifier.matchParentSize().testTag("clipboard-image-hatch:${card.key}")) {
                    val spacing = 36.dp.toPx()
                    var x = -size.height
                    while (x < size.width) {
                        val start = Offset(x, size.height)
                        val end = Offset(x + size.height, 0f)
                        drawLine(Color.Black.copy(alpha = .14f), start, end, 1.5.dp.toPx())
                        drawLine(Color.White.copy(alpha = .16f), start, end, .5.dp.toPx())
                        x += spacing
                    }
                }
            }
        }
        if (pinned) {
            val atStart = !selecting && card is ClipboardCard.Text
            val corner = if (atStart) Alignment.CenterStart else if (oneLine) Alignment.CenterEnd else Alignment.TopEnd
            ClipboardCardBadge(Icons.Default.Lock, "已固定",
                Modifier.align(corner).padding(4.dp), "clipboard-pin:${card.key}")
        }
        if (!selecting && card is ClipboardCard.Text) {
            Box(Modifier.align(Alignment.BottomEnd).size(28.dp, 40.dp)
                .testTag("clipboard-card-more:${card.key}")
                .clickable(role = Role.Button, onClick = onLongClick), contentAlignment = Alignment.CenterEnd) {
                Icon(Icons.Default.MoreVert, "更多操作", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
        }
        if (selecting) {
            ClipboardCardBadge(if (chosen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                if (chosen) "已选" else "未选", Modifier.align(Alignment.TopStart).padding(4.dp)
                    .semantics { selected = chosen; role = Role.Checkbox }, "clipboard-selection:${card.key}")
        }
    }
}

/**
 * 记录下面的小块（他 12-13，参照微信输入法）：点一块只上屏那一段，小块自己吃掉点击，不会同时上屏整条记录。
 * 不做成左右滑的一排：记录区左右滑是换分类（clipboardCategorySwipe 在 Initial 阶段先拿手势），会抢掉横滑；
 * 所以折行排，最多两行，放不下的不显示（最多 [com.kingzcheung.xime.clipboard.ClipboardSnippets.MAX_SNIPPETS] 块）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClipboardSnippetRow(snippets: List<String>, key: String, onSnippet: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val feedback = LocalClipboardFeedback.current
    FlowRow(modifier.fillMaxWidth().testTag("clipboard-snippets:$key"), maxLines = 2,
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        snippets.forEachIndexed { index, part ->
            Box(Modifier.heightIn(min = 30.dp).widthIn(max = 220.dp).clip(RoundedCornerShape(8.dp))
                .background(colors.onSurface.copy(alpha = .07f))
                .clickable(role = Role.Button, onClickLabel = "只上屏这一段") { feedback?.invoke(); onSnippet(part) }
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .testTag("clipboard-snippet:$key:$index"), contentAlignment = Alignment.CenterStart) {
                Text(part, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun CompactClipboardAction(icon: ImageVector, description: String, onClick: () -> Unit, tag: String,
    enabled: Boolean = true, label: String? = null, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else .38f)
    val feedback = LocalClipboardFeedback.current
    Row(modifier.heightIn(min = PanelCategoryHeight).widthIn(min = 28.dp).clip(RoundedCornerShape(6.dp))
        .testTag(tag).clickable(enabled = enabled, role = Role.Button) { feedback?.invoke(); onClick() }
        .padding(horizontal = 4.dp), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, description, Modifier.size(16.dp), tint = color)
        if (label != null) Text(label, color = color, fontSize = 12.sp, lineHeight = 18.sp,
            maxLines = 1, modifier = Modifier.padding(start = 2.dp))
    }
}

/**
 * 自定义分组里多选（用户 11-14：多选时长按可以排序，交互照「排列」面板）：一条一行，左边选择圈，点一下选中或取消，
 * 长按拖到新位置，松手就存；拖着的那条和「排列」一样带强调色描边。固定的在分组页照旧排在上面，
 * 它们之间、没固定的之间按这里的顺序。
 */
@Composable
private fun ClipboardGroupSortList(cards: List<ClipboardCard>, chosenKeys: Set<String>, revealed: Set<String>,
    onToggle: (String) -> Unit, onToggleAll: () -> Unit, onSave: (List<String>) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val rowColor = clipboardCardColor()
    val byKey = remember(cards) { cards.associateBy { it.key } }
    val drag = rememberDragOrder(cards.map { it.key }, onSave)
    val rows = drag.order.mapNotNull(byKey::get)
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().testTag("clipboard-sort-list"), state = drag.list,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item(key = "#sort-header") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val all = cards.isNotEmpty() && chosenKeys.containsAll(cards.map { it.key })
                ClipboardSectionSelectAll("全选 ${cards.size}", all, "clipboard-select-group", Modifier.weight(1f), onToggleAll)
                Text("长按拖动排序", color = colors.onSurfaceVariant.copy(alpha = .8f), fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp))
            }
        }
        items(rows.size, key = { rows[it].key }) { index ->
            val card = rows[index]
            val chosen = card.key in chosenKeys
            val dragging = drag.dragging == card.key
            val shape = RoundedCornerShape(12.dp)
            Row(Modifier.fillMaxWidth().then(dragOrderItem(drag, card.key)).clip(shape)
                .background(if (dragging) androidx.compose.ui.graphics.lerp(rowColor, colors.primary, .2f) else rowColor)
                .border(if (dragging) 2.dp else 0.dp, if (dragging) colors.primary else Color.Transparent, shape)
                .semantics { selected = chosen }
                .clickable(role = Role.Checkbox, onClickLabel = if (chosen) "取消选择" else "选择") { onToggle(card.key) }
                .heightIn(min = ClipboardPinnedRowHeight).padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("clipboard-sort:${card.key}"),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(if (chosen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    if (chosen) "已选" else "未选", Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                when (card) {
                    is ClipboardCard.Text -> Text(
                        if (card.item.sensitive && card.key !in revealed) com.kingzcheung.xime.clipboard.ClipboardLinkChoices.SENSITIVE_MASK
                        else clipboardPreviewText(card.item.text).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                        Modifier.weight(1f), color = colors.onSurface, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    is ClipboardCard.Image -> {
                        AsyncImage(card.item.uri, card.item.label, Modifier.size(32.dp).clip(RoundedCornerShape(4.dp)),
                            contentScale = ContentScale.Crop)
                        Text(card.item.label, Modifier.weight(1f).padding(start = 8.dp), color = colors.onSurface,
                            fontSize = 15.sp, maxLines = 1)
                    }
                }
                Icon(Icons.Default.DragIndicator, "长按拖动", Modifier.size(20.dp), tint = colors.onSurfaceVariant.copy(alpha = .6f))
            }
        }
    }
}

/** 多选时一栏的全选：圈 + 「全选固定 3」，整行可点。 */
@Composable
private fun ClipboardSectionSelectAll(label: String, all: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().heightIn(min = 32.dp).clip(RoundedCornerShape(6.dp))
        .semantics { selected = all }
        .clickable(role = Role.Checkbox, onClickLabel = if (all) "取消这一栏的全选" else "全选这一栏", onClick = onClick)
        .testTag(tag).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (all) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, Modifier.size(18.dp), tint = color)
        Text(label, color = color, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun ClipboardCardBadge(icon: ImageVector, description: String, modifier: Modifier, tag: String) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.testTag(tag).clip(RoundedCornerShape(4.dp))
        .background(frostedKeyColor(clipboardCardColor(), colors.onSurface,
            LocalKeyboardInputPreferences.current.frostedGlass)).padding(2.dp)) {
        Icon(icon, description, Modifier.size(16.dp), tint = colors.onSurface)
    }
}

/**
 * 固定内容折叠时，分隔线中间放一个带箭头的标签（“展开 N 条”/“收起”），整条线都可点：
 * 一眼能看出下面还有内容、这里可以展开；展开后箭头朝上，点一下收起。
 */
@androidx.compose.runtime.Composable
private fun PinsFoldDivider(expanded: Boolean, hidden: Int, content: androidx.compose.ui.graphics.Color,
    modifier: Modifier, onToggle: () -> Unit) {
    val line = content.copy(alpha = .22f)
    androidx.compose.foundation.layout.Row(
        modifier.fillMaxWidth().heightIn(min = 24.dp).testTag("clipboard-pins-divider")
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(role = androidx.compose.ui.semantics.Role.Button,
                onClickLabel = if (expanded) "收起" else "展开 $hidden 条", onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), thickness = .5.dp, color = line)
        PinsFoldPill(if (expanded) "收起" else "展开 $hidden 条", expanded, content,
            Modifier.padding(horizontal = 8.dp).testTag("clipboard-pins-fold"))
        HorizontalDivider(Modifier.weight(1f), thickness = .5.dp, color = line)
    }
}

/** 固定内容的展开/收起胶囊：分隔线中间和工具栏右上角共用同一个样子。 */
@Composable
private fun PinsFoldPill(label: String, expanded: Boolean, content: Color, modifier: Modifier = Modifier) {
    val line = content.copy(alpha = .22f)
    val tint = content.copy(alpha = .78f)
    Row(modifier.clip(RoundedCornerShape(50)).border(.5.dp, line, RoundedCornerShape(50))
        .padding(start = 10.dp, end = 6.dp, top = 1.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null,
            Modifier.size(18.dp), tint = tint)
    }
}

/** One fixed height for a pinned record: a single line of text, or a thin strip of a picture. */
internal val ClipboardPinnedRowHeight = 40.dp

/**
 * Cards sit just above the panel in the theme's own colors (dark panel → slightly lighter dark
 * card, light panel → slightly darker light card), instead of a fixed mid gray.
 */
@Composable
private fun clipboardCardColor(): Color {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    return androidx.compose.ui.graphics.lerp(colors.surface, colors.onSurface, if (dark) .10f else .06f)
        .copy(alpha = 1f)
}
