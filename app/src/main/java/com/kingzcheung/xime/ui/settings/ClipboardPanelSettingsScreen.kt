package com.kingzcheung.xime.ui.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.twotone.ContentPaste
import androidx.compose.material.icons.twotone.Folder
import androidx.compose.material.icons.twotone.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kingzcheung.xime.clipboard.CLIPBOARD_LIST_LAYOUT_KEY
import com.kingzcheung.xime.clipboard.CLIPBOARD_LIST_PREVIEW_CHOICES
import com.kingzcheung.xime.clipboard.CLIPBOARD_LIST_PREVIEW_LINES_KEY
import com.kingzcheung.xime.clipboard.clipboardListPreviewLines
import com.kingzcheung.xime.clipboard.ClipboardGroupStore
import com.kingzcheung.xime.clipboard.ClipboardImages
import com.kingzcheung.xime.clipboard.ImageAccessActivity
import com.kingzcheung.xime.clipboard.migrateClipboardDisplayPrefs
import com.kingzcheung.xime.settings.PerformanceCosts
import com.kingzcheung.xime.clipboard.CLIPBOARD_BAR_KEEP_ON_DELETE_KEY
import com.kingzcheung.xime.clipboard.CLIPBOARD_SHOW_IN_BAR_KEY
import com.kingzcheung.xime.clipboard.clipboardShowsInCandidateBar
import com.kingzcheung.xime.ui.menubar.CLIPBOARD_CARD_TEXT_SIZE_CHOICES
import com.kingzcheung.xime.ui.menubar.CLIPBOARD_CARD_TEXT_SIZE_KEY
import com.kingzcheung.xime.ui.menubar.CLIPBOARD_CLOSE_AFTER_PASTE_KEY
import com.kingzcheung.xime.ui.menubar.CLIPBOARD_PASTE_TO_TOP_KEY
import com.kingzcheung.xime.ui.menubar.CLIPBOARD_SNIPPETS_KEY
import com.kingzcheung.xime.ui.menubar.clipboardShowsSnippets
import com.kingzcheung.xime.ui.menubar.clipboardCardTextPercent
import com.kingzcheung.xime.ui.menubar.clipboardClosesAfterPaste

/**
 * 设置 › 剪贴板。
 *
 * 12-07 重做（用户：「1 行 2 行 4 行 8 行四个选项、后面文字大小、图片高度……完全没有世界上最好的输入法的样子」）：
 * - 顶上是剪贴板面板的实时样子（[ClipboardLivePreview]），下面每改一项它马上变，不用回键盘试。
 * - 去掉三个本该自己定的选项：卡片行数（按记录区高度和字号算）、图片高度（固定「完整」）、「全部」里几张图片
 *   （平铺最多两行、列表一排）。规则在 clipboardAutoCardLines / clipboardAutoImageCount。
 * - 留下的选项不再一档一行：排列、最近图片、数量、时间、空间用分段按钮，文字大小用带样字的滑条。
 * - 「最近截图」和「也显示相册照片」两个开关合成「最近图片：不显示 / 截图 / 截图和照片」。
 * - 验证码和敏感内容合成一组「隐私」；同步、导出、导入合成一组「同步与备份」，导出的格式选择收进点「导出」后的对话框。
 * 每个值和面板 ⋯ 菜单、顶栏按钮读写的是同一个，哪边改都一样。
 *
 * 更早：用户 11-03 要剪贴板小菜单有实体设置页；11-15 改名「剪贴板」从首页直接进，验证码、敏感内容、导出导入从
 * 原「剪贴板与同步」挪来，同步本身是插件，这里只放入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipboardPanelSettingsContent(onBack: () -> Unit, onNavigateToGroups: () -> Unit, onNavigateToSync: () -> Unit = {}) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("剪贴板") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp).settingsVerticalScroll(),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            ClipboardLookSettings(onNavigateToGroups)
            ClipboardPasteSettings()
            ClipboardHistoryLimitsSetting()
            SettingsSection(title = "隐私", content = {
                VerificationCodeSettings(inSection = false)
                SettingsRowDivider()
                ClipboardSensitiveSetting(inSection = false)
            })
            SettingsSection(title = "同步与备份", content = {
                SettingsItem(
                    icon = Icons.TwoTone.Sync,
                    title = "微信输入法剪贴板同步",
                    subtitle = "微信输入法跨设备剪贴板（实验）",
                    onClick = onNavigateToSync,
                    showArrow = true,
                )
                SettingsRowDivider()
                ClipboardExportSetting()
                SettingsRowDivider()
                ClipboardImportSetting()
            })
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 顶上的实时样子 + 改它的三样：排列、文字大小、最近图片；最后是分组入口。 */
@Composable
private fun ClipboardLookSettings(onNavigateToGroups: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("clipboard_board", Context.MODE_PRIVATE) }
    var list by remember { mutableStateOf(migrateClipboardDisplayPrefs(prefs)) }
    var listPreviewLines by remember { mutableStateOf(clipboardListPreviewLines(prefs.getInt(CLIPBOARD_LIST_PREVIEW_LINES_KEY, 1))) }
    var textPercent by remember { mutableStateOf(clipboardCardTextPercent(prefs.getInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, 100))) }
    val groups by remember(context) { ClipboardGroupStore.getInstance(context) }.state.collectAsState()
    val images = remember(context) { ClipboardImages.getInstance(context) }
    // 和剪贴板 ⋯ 菜单里的「启用/关闭最近截图」是同一个值；去系统里给了权限回来时在 resume 里刷新。
    val screenshotsOn by images.photoAccess.collectAsState()
    var photosWanted by remember { mutableStateOf(images.recentPhotosWanted()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        images.refresh()
        list = prefs.getBoolean(CLIPBOARD_LIST_LAYOUT_KEY, false)
        listPreviewLines = clipboardListPreviewLines(prefs.getInt(CLIPBOARD_LIST_PREVIEW_LINES_KEY, 1))
        textPercent = clipboardCardTextPercent(prefs.getInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, 100))
        photosWanted = images.recentPhotosWanted()
    }
    val recent = when {
        !screenshotsOn -> ClipboardRecentImages.OFF
        photosWanted -> ClipboardRecentImages.WITH_PHOTOS
        else -> ClipboardRecentImages.SCREENSHOTS
    }
    SettingsSection(title = "外观", searchKey = "剪贴板外观", content = {
        Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
            ClipboardLivePreview(textPercent, list, recent, listPreviewLines)
        }
        SettingsChoiceRow("排列", if (list) "一条一行，图片排成一排左右滑" else "按宽度分几列，长文字多露几行") {
            SettingsSegmented(listOf(false, true), list, { if (it) "列表" else "平铺" }, "clipboard-layout-choice",
                key = { if (it) "list" else "grid" }) {
                list = it
                prefs.edit().putBoolean(CLIPBOARD_LIST_LAYOUT_KEY, it).apply()
            }
        }
        if (list) {
            val detail = if (listPreviewLines == 8) "按当前卡片高度和字号自动多行显示"
            else "每条记录最多显示 $listPreviewLines 行，短内容仍只占一行"
            SettingsChoiceRow("列表文字预览", detail) {
                SettingsSegmented(
                    CLIPBOARD_LIST_PREVIEW_CHOICES,
                    listPreviewLines,
                    { if (it == 8) "自动" else "$it 行" },
                    "clipboard-list-preview-lines",
                ) { lines ->
                    listPreviewLines = lines
                    prefs.edit().putInt(CLIPBOARD_LIST_PREVIEW_LINES_KEY, lines).apply()
                }
            }
        }
        // #497：给老人用时卡片的字太小。只放大卡片里的字，候选、按键的字不变。
        SettingsChoiceRow("文字大小", "只改剪贴板里的字，候选和按键不变") {
            SettingsStepSlider(CLIPBOARD_CARD_TEXT_SIZE_CHOICES, textPercent,
                label = { when (it) { 100 -> "标准"; 115 -> "较大"; 130 -> "大"; else -> "特大" } }, default = 100,
                tag = "clipboard-card-text", onChange = {
                    if (textPercent != it) {
                        textPercent = it
                        prefs.edit().putInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, it).apply()
                    }
                },
                onCommit = { prefs.edit().putInt(CLIPBOARD_CARD_TEXT_SIZE_KEY, it).apply() },
                start = { Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Text("A", fontSize = 13.sp) } },
                end = { Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Text("A", fontSize = 22.sp) } })
        }
        // 用户 11-14：不只截图，相册最近几张也要。照片默认不放：别人用键盘时不突然露出自己的照片。
        SettingsChoiceRow("最近图片", when (recent) {
            ClipboardRecentImages.OFF -> "只显示复制过的图片"
            ClipboardRecentImages.SCREENSHOTS -> "刚截的图不用复制，直接能贴"
            ClipboardRecentImages.WITH_PHOTOS -> "截图和相册里最新的照片都直接能贴"
        }) {
            Column {
                SettingsSegmented(ClipboardRecentImages.entries, recent, {
                    when (it) {
                        ClipboardRecentImages.OFF -> "不显示"
                        ClipboardRecentImages.SCREENSHOTS -> "截图"
                        ClipboardRecentImages.WITH_PHOTOS -> "截图和照片"
                    }
                }, "clipboard-recent-images", key = { it.name.lowercase() }) { choice ->
                    if (choice == ClipboardRecentImages.OFF) images.enableRecentScreenshots(false)
                    else {
                        val photos = choice == ClipboardRecentImages.WITH_PHOTOS
                        photosWanted = photos
                        images.includeRecentPhotos(photos)
                        if (images.hasPhotoAccess()) images.enableRecentScreenshots(true)
                        // 和菜单同一个权限页；给了权限它会把最近截图打开。
                        else context.startActivity(Intent(context, ImageAccessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                if (recent != ClipboardRecentImages.OFF) PerformanceCostNote(PerformanceCosts.Item.RECENT_SCREENSHOTS,
                    Modifier.padding(top = 6.dp))
            }
        }
        SettingsRowDivider()
        SettingsItem(
            icon = Icons.TwoTone.Folder,
            title = "剪贴板分组",
            subtitle = "分类和自建分组",
            onClick = onNavigateToGroups,
            showArrow = true,
            status = groups.groups.size.takeIf { it > 0 }?.let { "$it 个" },
        )
    })
}

@Composable
private fun ClipboardPasteSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("clipboard_board", Context.MODE_PRIVATE) }
    // Same switch as the clipboard's own ⋯ menu (same preference).
    var closeAfterPaste by remember { mutableStateOf(clipboardClosesAfterPaste(prefs)) }
    var keepBarOnDelete by remember { mutableStateOf(prefs.getBoolean(CLIPBOARD_BAR_KEEP_ON_DELETE_KEY, false)) }
    var showInBar by remember { mutableStateOf(clipboardShowsInCandidateBar(context)) }
    var pasteToTop by remember { mutableStateOf(prefs.getBoolean(CLIPBOARD_PASTE_TO_TOP_KEY, false)) }
    var snippets by remember { mutableStateOf(clipboardShowsSnippets(prefs)) }
    SettingsSection(title = "粘贴", content = {
        // #929：默认关＝和以前一样（退格先收起建议条）；打开后才是「只删字、同音字优先、框空才收、验证码 10 秒」。
        SettingsToggleItem(
            icon = Icons.TwoTone.ContentPaste,
            title = "退格不删建议条",
            subtitle = "打开后：框里有字时退格只删字，同音字优先，框空了才收起建议条；验证码建议条改常驻 10 秒",
            checked = keepBarOnDelete,
            onCheckedChange = {
                keepBarOnDelete = it
                prefs.edit().putBoolean(CLIPBOARD_BAR_KEEP_ON_DELETE_KEY, it).apply()
            },
        )
        // 用户 11-20 转来的反馈：最新复制的内容要能选不显示。默认开，和以前一样。
        SettingsToggleItem(
            icon = Icons.TwoTone.ContentPaste,
            title = "候选栏显示刚复制的内容",
            subtitle = "复制后打开键盘，候选栏先给出这条",
            checked = showInBar,
            onCheckedChange = {
                showInBar = it
                prefs.edit().putBoolean(CLIPBOARD_SHOW_IN_BAR_KEY, it).apply()
            },
        )
        SettingsToggleItem(
            icon = Icons.TwoTone.ContentPaste,
            title = "上屏后自动关闭剪贴板",
            subtitle = "关掉后可以连续粘贴多条",
            checked = closeAfterPaste,
            onCheckedChange = {
                closeAfterPaste = it
                prefs.edit().putBoolean(CLIPBOARD_CLOSE_AFTER_PASTE_KEY, it).apply()
            },
        )
        // #299：点选上屏后这条排回最前。默认关，顺序照复制时间。
        SettingsToggleItem(
            icon = Icons.TwoTone.ContentPaste,
            title = "粘贴后移到最前",
            subtitle = "点一条记录上屏后，这条排到最前面",
            checked = pasteToTop,
            onCheckedChange = {
                pasteToTop = it
                prefs.edit().putBoolean(CLIPBOARD_PASTE_TO_TOP_KEY, it).apply()
            },
        )
        // 他 12-13（参照微信输入法）：复制一大段后直接点出里面的一小段。默认开。
        SettingsToggleItem(
            icon = Icons.TwoTone.ContentPaste,
            title = "记录下显示可点的片段",
            subtitle = "网址、号码、邮箱、短语、英文词组拆成小块，点一下只上屏那一段",
            checked = snippets,
            onCheckedChange = {
                snippets = it
                prefs.edit().putBoolean(CLIPBOARD_SNIPPETS_KEY, it).apply()
            },
        )
    })
}
