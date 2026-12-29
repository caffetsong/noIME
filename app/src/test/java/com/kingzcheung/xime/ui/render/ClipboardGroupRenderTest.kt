package com.kingzcheung.xime.ui.render

import android.content.ClipData
import android.content.Context
import androidx.compose.runtime.collectAsState
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.ui.menubar.ConnectedClipboardBoard
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.ui.settings.ClipboardGroupSettingsContent
import androidx.compose.ui.test.onNodeWithText
import com.kingzcheung.xime.clipboard.clipboardTabs
import com.kingzcheung.xime.clipboard.ClipboardGroupStore
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import com.kingzcheung.xime.clipboard.ClipboardBoardPosition
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.clipboard.ClipboardFilter
import com.kingzcheung.xime.clipboard.ClipboardGroup
import com.kingzcheung.xime.clipboard.ClipboardGroupState
import com.kingzcheung.xime.clipboard.ClipboardItem
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.menubar.ClipboardBoardView
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 剪贴板自定义分组：分类栏里自带分类后面的分组、分组页的内容，以及长按记录后的「放入分组」菜单。
 * 手机和平板宽度、深浅色、玻璃各一张；记录全是假数据。
 * 只在设置了环境变量 CYIME_RENDER_OUT=<目录> 时出图（平时跳过）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w1400dp-h1600dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardGroupRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val phrases = listOf("好的，收到", "我在路上，十分钟到", "麻烦发一下发票抬头", "上海市南京东路100号 3楼")
    private val text = phrases.mapIndexed { i, t -> ClipboardItem(i + 1L, t, timestamp = 100L - i, isPinned = true) } +
        (11L..14L).map { ClipboardItem(it, "最近复制的示例文字 $it", timestamp = 1000 - it) }
    private val pins = (1L..4L).mapTo(mutableSetOf()) { "text:$it" }
    private val groups = ClipboardGroupState(
        groups = listOf(ClipboardGroup("g1", "常用语"), ClipboardGroup("g2", "工作")),
        members = mapOf("text:1" to "g1", "text:2" to "g1", "text:3" to "g2"),
        hidden = setOf(ClipboardFilter.EMAIL),
    )

    @Test fun dragGroupAheadOfTextThenRenameAndDeleteByButton() {
        val store = ClipboardGroupStore.getInstance(rule.activity)
        store.add("收藏", listOf("text:7"))
        val id = store.state.value.groups.single().id
        rule.setContent { XimeTheme(darkTheme = true) { ClipboardGroupSettingsContent(onBack = {}) } }
        val from = rule.onNodeWithTag("clipboard-order:group:$id").fetchSemanticsNode().boundsInRoot.center
        val to = rule.onNodeWithTag("clipboard-order:TEXT").fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
            for (i in 1..12) moveTo(from + (to - from) * (i / 12f))
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf("ALL", "group:$id", "TEXT"), clipboardTabs(store.state.value).take(3).map { it.key })
        rule.onNodeWithContentDescription("改名").performClick()
        rule.onNodeWithTag("clipboard-group-name").performTextReplacement("常用")
        rule.onNodeWithTag("clipboard-group-name-save").performClick()
        assertEquals("常用", clipboardTabs(store.state.value)[1].label)
        assertEquals(id, store.state.value.members["text:7"])
        rule.onNodeWithContentDescription("删除").performClick()
        rule.onNodeWithText("取消").performClick()
        assertEquals(id, store.state.value.groups.single().id)
        rule.onNodeWithContentDescription("删除").performClick()
        rule.onNodeWithTag("clipboard-group-delete-confirm").performClick()
        rule.waitForIdle()
        assertEquals("TEXT", clipboardTabs(store.state.value)[1].key)
    }

    @Test fun boardShowsAnInterleavedGroupAheadOfBuiltInFilters() {
        KeyboardThemes.initFromConfig(rule.activity)
        val moved = groups.reordered(listOf("group:g2", "IMAGE", "TEXT", "group:g1"))
        rule.setContent { ClipboardGroupTestBoard(800, text, pins, moved, "ALL") }
        val centers = listOf("ALL", "group:g2", "IMAGE", "TEXT", "group:g1").map {
            rule.onNodeWithTag("clipboard-filter:$it").fetchSemanticsNode().boundsInRoot.center.x
        }
        assertTrue(centers.zipWithNext().all { (a, b) -> a < b })
        rule.onNodeWithTag("clipboard-filter:group:g2").performClick()
        rule.onNodeWithTag("clipboard-card:text:3").assertExists()
        rule.onNodeWithTag("clipboard-card:text:1").assertDoesNotExist()
    }

    @Test fun moreButtonAsksBeforeDeletingOnlyThatRecord() {
        var removed = emptyList<String>()
        rule.setContent { ClipboardGroupTestBoard(360, text, pins, groups, "ALL",
            onPaste = { error("菜单不能触发粘贴") }, remove = { removed = it }) }
        rule.onNodeWithTag("clipboard-card-more:text:11").performTouchInput { click() }
        rule.onNodeWithText("删除").assertIsDisplayed().performTouchInput { click() }
        assertTrue(removed.isEmpty())
        rule.onNodeWithTag("clipboard-confirm-delete").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(listOf("text:11"), removed)
    }

    /** #1230：分组是贴在记录上的标签，在分组里删除会把「全部」里的也删掉，确认框要先说清楚；没分组的记录不多说。 */
    @Test fun deletingAGroupedRecordSaysItAlsoLeavesAll() {
        val warning = "「全部」里也会删掉；只移出请点「分组」。"
        rule.setContent { ClipboardGroupTestBoard(360, text, pins, groups, "ALL") }
        rule.onNodeWithTag("clipboard-card-more:text:11").performTouchInput { click() }
        rule.onNodeWithText("删除").performTouchInput { click() }
        rule.onNodeWithTag("clipboard-confirm-delete").assertIsDisplayed()
        rule.onNodeWithText(warning).assertDoesNotExist()
        rule.onNodeWithTag("clipboard-cancel-delete").performTouchInput { click() }
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-filter:group:g1").performClick()
        rule.onNodeWithTag("clipboard-card-more:text:1").performTouchInput { click() }
        rule.onNodeWithText("删除").performTouchInput { click() }
        rule.onNodeWithText(warning).assertIsDisplayed()
        rule.onNodeWithTag("clipboard-confirm-delete").assertIsDisplayed()
    }

    @Test fun restoredGroupIsVisibleInTheScrollableHeader() {
        rule.setContent { ClipboardGroupTestBoard(360, text, pins, groups, null,
            resume = ClipboardBoardPosition("group:g2", false, null, 0, 0, 0)) }
        rule.onNodeWithTag("clipboard-filter:group:g2").assertIsSelected().assertIsDisplayed()
        rule.onNodeWithTag("clipboard-card:text:3").assertIsDisplayed()
        System.getenv("CYIME_RENDER_OUT")?.let { saveBoard(File(it, "clipboard-restored-group.png")) }
    }

    @Test fun moreButtonDoesNotPasteAndMultiSelectHidesIt() {
        var pastes = 0
        rule.setContent { ClipboardGroupTestBoard(360, text, pins, groups, "ALL", onPaste = { pastes++ }) }
        rule.onNodeWithTag("clipboard-card-more:text:1").performTouchInput { click() }
        rule.onNodeWithTag("clipboard-item-group").assertExists()
        rule.onNodeWithText("多选").performScrollTo().assertIsDisplayed().performTouchInput { click() }
        rule.onNodeWithTag("clipboard-exit-selection").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-card-more:text:1").assertDoesNotExist()
        rule.onNodeWithTag("clipboard-card:text:1").performClick()
        assertEquals(0, pastes)
    }

    @Test fun systemCopyReachesHistoryAndOrdinaryBoardAfterLeavingAnEmptyFilter() {
        val context = rule.activity
        KeyboardThemes.initFromConfig(context)
        // 前面的测试可能留下绑着旧连接、旧 Context 的单例，它收不到这次的系统复制：前后各丢一次。
        com.kingzcheung.xime.clipboard.ClipboardTestReset.reset()
        val manager = ClipboardManager.getInstance(context)
        try { systemCopyReachesBoard(manager) } finally { com.kingzcheung.xime.clipboard.ClipboardTestReset.reset() }
    }

    private fun systemCopyReachesBoard(manager: ClipboardManager) {
        val context = rule.activity
        val system = context.getSystemService(android.content.ClipboardManager::class.java)
        manager.rememberBoardPosition(ClipboardBoardPosition("IMAGE", false, null, 0, 0, 0))
        val sample = "普通复制示例 1205"
        system.setPrimaryClip(ClipData.newPlainText("test", sample))
        rule.waitUntil(10_000) { manager.clipboardItems.value.any { it.text == sample } }
        assertEquals(sample, manager.getRecentItems().first().text)
        rule.setContent {
            XimeTheme(darkTheme = true) {
                ConnectedClipboardBoard(manager.clipboardItems.collectAsState().value, false, false,
                    onBack = {}, onQuickSend = {}, onSelectText = {}, onRemoveText = {}, onAddQuick = {},
                    onSplit = { _, _ -> }, onImageSelect = {}, onImageShare = { _, _ -> }, onSystemPaste = {},
                    onPullRemote = null, modifier = Modifier.width(360.dp).height(220.dp))
            }
        }
        rule.onNodeWithTag("clipboard-filter:ALL").assertIsSelected()
        rule.onNodeWithText(sample).assertIsDisplayed()
        assertEquals(null, manager.pendingBoardCopy.value)
        System.getenv("CYIME_RENDER_OUT")?.let { saveBoard(File(it, "clipboard-system-copy.png")) }
    }

    @Test fun freshCopyEscapesRestoredImageTabEvenWhenRoomArrivesLater() {
        val items = mutableStateOf(text)
        val remaining = mutableStateOf<Long?>(2000L)
        rule.setContent {
            ClipboardGroupTestBoard(360, items.value, pins, groups, null,
                resume = ClipboardBoardPosition("IMAGE", false, null, 0, 0, 0),
                newCopyAt = remaining.value, onCopyLocated = { remaining.value = null })
        }
        rule.onNodeWithTag("clipboard-filter:IMAGE").assertIsSelected()
        rule.runOnIdle { items.value = listOf(ClipboardItem(999, "刚复制的普通文字", timestamp = 2000L)) + text }
        rule.onNodeWithTag("clipboard-filter:ALL").assertIsSelected()
        rule.onNodeWithTag("clipboard-card:text:999").assertIsDisplayed()
        assertEquals(null, remaining.value)
        System.getenv("CYIME_RENDER_OUT")?.let { saveBoard(File(it, "clipboard-new-copy.png")) }
        rule.onNodeWithTag("clipboard-filter:IMAGE").performScrollTo().assertIsDisplayed().performTouchInput { click() }
        rule.onNodeWithTag("clipboard-filter:IMAGE").assertIsSelected()
    }

    @Test fun userChosenTabWinsOverDelayedCopy() {
        val copyAt = mutableStateOf<Long?>(null)
        rule.setContent {
            ClipboardGroupTestBoard(360, text, pins, groups, null,
                resume = ClipboardBoardPosition("group:g2", false, null, 0, 0, 0), newCopyAt = copyAt.value)
        }
        rule.onNodeWithTag("clipboard-filter:IMAGE").performScrollTo().assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { copyAt.value = text.last().timestamp }
        rule.onNodeWithTag("clipboard-filter:IMAGE").assertIsSelected()
    }

    @Test fun reopenAtSameRecordAfterPasteNewCopiesAndPageReload() {
        val history = (1L..380L).map { ClipboardItem(it, "历史消息 $it", timestamp = 1000L - it) }
        val visible = mutableStateOf(true)
        val items = mutableStateOf(history)
        val remaining = mutableStateOf<Long?>(2000L)
        var saved: ClipboardBoardPosition? = null
        var paste = ""
        rule.setContent {
            if (visible.value) ClipboardGroupTestBoard(360, items.value, emptySet(), groups, null,
                onPaste = { paste = it; visible.value = false }, resume = saved, save = { saved = it },
                list = true, total = 381, newCopyAt = remaining.value, onCopyLocated = { remaining.value = null })
        }
        rule.onNodeWithTag("clipboard-filter:UNGROUPED").performClick()
        rule.onNodeWithTag("clipboard-card:text:1").assertDoesNotExist()
        rule.onNodeWithTag("clipboard-records").performScrollToIndex(330)
        rule.waitForIdle()
        val key = rule.onNodeWithTag("clipboard-card:text:334")
        key.assertIsDisplayed()
        val top = key.fetchSemanticsNode().boundsInRoot.top
        key.performClick()
        rule.waitForIdle()
        assertEquals("历史消息 334", paste)
        assertEquals("UNGROUPED", saved?.tabKey)
        assertTrue(saved.toString(), (saved?.index ?: 0) >= 300)
        rule.runOnIdle { items.value = history.take(300); visible.value = true }
        rule.waitForIdle()
        rule.runOnIdle { items.value = listOf(ClipboardItem(999, "新复制的内容", timestamp = 2000L)) + history }
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-filter:UNGROUPED").assertIsSelected()
        key.assertIsDisplayed()
        assertEquals(top, key.fetchSemanticsNode().boundsInRoot.top, 2f)
        System.getenv("CYIME_RENDER_OUT")?.let { saveBoard(File(it, "clipboard-reopen.png")) }
        rule.onNodeWithTag("clipboard-latest").assertIsDisplayed()
        rule.runOnIdle { visible.value = false }
        rule.waitForIdle()
        assertEquals(2000L, remaining.value)
        rule.runOnIdle { visible.value = true }
        key.assertIsDisplayed()
        rule.onNodeWithTag("clipboard-latest").assertIsDisplayed().performClick()
        rule.onNodeWithTag("clipboard-card:text:999").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-latest").assertDoesNotExist()
        assertEquals(null, remaining.value)
    }

    @Test fun renderGroups() {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        KeyboardThemes.initFromConfig(ApplicationProvider.getApplicationContext<Context>())
        val frame = mutableIntStateOf(0)
        rule.setContent {
            Column(Modifier.background(Color(0xFF808080)).padding(4.dp)) {
                if (frame.intValue == 0) {
                    for (width in listOf(360, 800)) for (dark in listOf(true, false)) for (glass in listOf(false, true)) {
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Label(width, dark, glass)
                            Board(width, dark, glass, "group:g1")
                        }
                    }
                } else {
                    val (dark, glass) = listOf(false to false, true to true)[frame.intValue - 1]
                    Row { Label(360, dark, glass); Board(360, dark, glass, "ALL") }
                }
            }
        }
        rule.waitForIdle()
        File(out!!).mkdirs()
        save(File(out, "clipboard-groups-tabs.png"))
        for (index in 1..2) {
            rule.runOnIdle { frame.intValue = index }
            rule.waitForIdle()
            saveBoard(File(out, "clipboard-all-$index.png"))
            if (index == 1) rule.onNodeWithTag("clipboard-card:text:1").performTouchInput { longClick() }
            else rule.onNodeWithTag("clipboard-card-more:text:1").performTouchInput { click() }
            rule.waitForIdle()
            save(File(out, "clipboard-groups-item-menu-$index.png"))
            rule.onNodeWithTag("clipboard-item-group").performClick()
            rule.waitForIdle()
            save(File(out, "clipboard-groups-choose-$index.png"))
            rule.onNodeWithTag("clipboard-group-menu-dismiss").performClick()
            rule.waitForIdle()
        }
    }

    @Test fun phrasesButtonWithoutGroupsShowsCreateGroupNotice() {
        var manageCalls = 0
        val emptyGroups = mutableStateOf(ClipboardGroupState())
        val phrasesMissing = mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                ClipboardBoardView(text, emptyList(), false, false, pins, false, null,
                    onBack = {}, onQuickSend = {}, onSelectText = {}, onSelectImage = {},
                    onSplit = { _, _ -> }, onAddQuick = {}, onPinsChange = {}, onRemove = {},
                    onPhotoAccess = {}, onPick = {}, onSystemPaste = {}, onShare = { _, _ -> },
                    onPullRemote = null, onAddPinned = {}, onEditText = { _, _, _ -> },
                    groups = emptyGroups.value, phrasesMissingGroup = phrasesMissing.value,
                    onManageGroups = { if (it == null) manageCalls++ },
                    modifier = Modifier.width(360.dp).height(260.dp))
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-phrases-no-group").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-phrases-create-group").performClick()
        assertEquals(1, manageCalls)

        // 普通剪贴板入口打开（phrasesMissingGroup = false）或已有分组时，不显示该提示。
        rule.runOnIdle { phrasesMissing.value = false }
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-phrases-no-group").assertDoesNotExist()
        rule.runOnIdle {
            phrasesMissing.value = true
            emptyGroups.value = groups
        }
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-phrases-no-group").assertDoesNotExist()
    }

    @androidx.compose.runtime.Composable
    private fun Label(width: Int, dark: Boolean, glass: Boolean) =
        Text("${width}dp ${if (dark) "深" else "浅"} ${if (glass) "玻璃" else "实色"}", fontSize = 10.sp,
            color = Color.White, modifier = Modifier.width(90.dp))

    @androidx.compose.runtime.Composable
    private fun Board(width: Int, dark: Boolean, glass: Boolean, tab: String) {
        CompositionLocalProvider(LocalKeyboardInputPreferences provides
            KeyboardInputPreferences(frostedGlass = FrostedGlassConfig.defaults(dark, enabled = glass))) {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                ClipboardGroupTestBoard(width, text, pins, groups, tab)
            }
        }
    }

    private fun saveBoard(file: File) {
        val bounds = rule.onNodeWithTag("clipboard-board").fetchSemanticsNode().boundsInRoot
        val bitmap = Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(), Bitmap.Config.ARGB_8888)
        rule.runOnIdle {
            rule.activity.window.decorView.draw(android.graphics.Canvas(bitmap).apply {
                translate(-bounds.left, -bounds.top)
            })
        }
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun save(file: File) {
        // Robolectric 下 captureToImage 等不到 PixelCopy；直接把整个窗口画到位图上。
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

@androidx.compose.runtime.Composable
internal fun ClipboardGroupTestBoard(width: Int, text: List<ClipboardItem>, pins: Set<String>, groups: ClipboardGroupState,
    tab: String?, onPaste: (String) -> Unit = {}, resume: ClipboardBoardPosition? = null,
    save: ((ClipboardBoardPosition) -> Unit)? = null, list: Boolean = false, total: Int = -1,
    newCopyAt: Long? = null, onCopyLocated: (Long) -> Unit = {}, remove: (List<String>) -> Unit = {}) {
    ClipboardBoardView(text, emptyList(), false, false, pins, false, null,
        onBack = {}, onQuickSend = {}, onSelectText = onPaste, onSelectImage = {},
        onSplit = { _, _ -> }, onAddQuick = {}, onPinsChange = {}, onRemove = { cards -> remove(cards.map { it.key }) },
        onPhotoAccess = {}, onPick = {}, onSystemPaste = {}, onShare = { _, _ -> },
        onPullRemote = null, onAddPinned = {}, onEditText = { _, _, _ -> },
        groups = groups, initialTabKey = tab, onManageGroups = {},
        initialPosition = resume, newCopyAt = newCopyAt, onCopyLocated = onCopyLocated,
        onRememberPosition = save, listLayout = list, unpinnedTextTotal = total,
        modifier = Modifier.width(width.dp).height(220.dp))
}
