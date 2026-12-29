package com.kingzcheung.xime.keyboard

import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.Assignment
import androidx.compose.material.icons.twotone.EmojiEmotions
import androidx.compose.material.icons.twotone.KeyboardAlt
import androidx.compose.material.icons.twotone.LastPage
import androidx.compose.material.icons.twotone.Paid
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.twotone.Tune
import androidx.compose.material.icons.twotone.Draw
import androidx.compose.material.icons.twotone.OpenWith
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.material.icons.twotone.Subtitles
import androidx.compose.material.icons.twotone.VolumeUp
import androidx.compose.material.icons.twotone.PictureInPictureAlt
import androidx.compose.material.icons.twotone.Smartphone
import androidx.compose.material.icons.twotone.BlurOn
import androidx.compose.material.icons.twotone.DarkMode
import androidx.compose.material.icons.twotone.VisibilityOff
import androidx.compose.material.icons.twotone.WidthFull
import androidx.compose.material.icons.twotone.Padding
import androidx.compose.material.icons.twotone.Explore
import androidx.compose.material.icons.twotone.SwipeRight
import androidx.compose.material.icons.twotone.Translate
import androidx.compose.material.icons.twotone.ReportProblem
import androidx.compose.material.icons.twotone.BugReport
import androidx.compose.material.icons.twotone.Bookmarks
import androidx.compose.material.icons.twotone.GraphicEq
import androidx.compose.ui.graphics.vector.ImageVector

enum class ToolbarButton(
    val id: String,
    val label: String,
    val icon: ImageVector
) {
    EMOJI("emoji", "表情", Icons.TwoTone.EmojiEmotions),
    CLIPBOARD("clipboard", "剪贴板", Icons.AutoMirrored.TwoTone.Assignment),
    OCR("ocr", "拍照识别", Icons.Default.DocumentScanner),
    SCHEMA("schema", "输入方式", Icons.TwoTone.KeyboardAlt),
    SYMBOL("symbol", "符号", Icons.TwoTone.Paid),
    // 保留已保存的旧 ID，悬浮模式统一在键盘调节中设置。
    FLOAT("float", "键盘调节", Icons.TwoTone.Tune),
    HANDWRITING_LOOKUP("handwriting_lookup", "手写", Icons.TwoTone.Draw),
    EDIT("edit", "编辑", Icons.TwoTone.OpenWith),
    VOICE("voice", "语音", Icons.Outlined.MicNone),
    // 以下原为菜单专属；工具栏与菜单共用一组入口，可放在任一处或不使用。
    SETTINGS("settings", "设置", Icons.TwoTone.Settings),
    // 整屏实时字幕（给听力不好的人看周围人说话），打开独立页面。装了「字幕」插件才出现（CaptionPlugin）。
    CAPTION("caption", "字幕", Icons.TwoTone.Subtitles),
    // 录音转文字：边录边转、导入音视频，离线识别。装了「录音转文字」插件才出现（TranscribePlugin）。
    TRANSCRIBE("transcribe", "录音转文字", Icons.TwoTone.GraphicEq),
    SOUND("sound", "声音振动", Icons.TwoTone.VolumeUp),
    FLOATING("floating", "悬浮", Icons.TwoTone.PictureInPictureAlt),
    ONE_HANDED("one_handed", "单手模式", Icons.TwoTone.Smartphone),
    GLASS("glass", "玻璃", Icons.TwoTone.BlurOn),
    INCOGNITO("incognito", "无痕", Icons.TwoTone.VisibilityOff),
    // 图标随状态切换（半角月牙 / 全角满圆），见 WidthShapeIcons.kt。
    // 名称用于自定义列表；键盘上按当前状态显示“全角”或“半角”（见 [stateLabel]）。
    FULL_SHAPE("full_shape", "全角/半角", HalfWidthIcon),
    // 切换当前方案的输出字形；注音使用独立的简体设置。
    // 键盘上按当前状态显示“繁体”或“简体”（见 [stateLabel]）；图标随状态换「简」或「繁」（TraditionalGlyphIcons.kt、ToolbarButtonIcon）。
    TRADITIONAL("traditional", "简繁", SimplifiedGlyphIcon),
    // 布局手势开关：只在对应布局里出现（见 LayoutGestureMenuItems.kt），其他布局自动隐藏。
    GLIDE("glide", "滑行输入", Icons.Outlined.Gesture),
    T9_FLICK("t9_flick", "拂动选字母", Icons.TwoTone.SwipeRight),
    FOURTEEN_SWIPE("fourteen_swipe", "左右滑选字母", Icons.TwoTone.SwipeRight),
    KANA_HINTS("kana_hints", "假名提示", Icons.TwoTone.Translate),
    FLICK_DISC("flick_disc", "拂动圆盘", Icons.TwoTone.Explore),
    // 「输入纠错记录」：正在打时点它记下这串键和候选，再打开那一页（report/TypoReports）。
    // 不在默认菜单里；打开「自动记录输入错误」时放进菜单一次（TypoReports.setRecording）。
    TYPO_REPORT("typo_report", "错词反馈", Icons.TwoTone.ReportProblem),
    // 「问题反馈」：点一下开始录日志，再点结束并打开填问题的页面（feedback/Feedbacks）。
    // 不在默认菜单里；第一次在「问题反馈」页开始记录时放进菜单一次。
    FEEDBACK_LOG("feedback_log", "记录日志", Icons.TwoTone.BugReport),
    // 独立常用语面板（与剪贴板隔离，默认自带「常用」分组，支持快捷码和前 3 字自动联想）。
    PHRASES("phrases", "常用语", Icons.TwoTone.Bookmarks),
    // 深色模式（用户 12-08：免得每次都进设置里找）：点一下在深色、浅色之间换，存的是「显示模式」同一项（dark_mode）。
    // 开关类：开着＝现在是深色。图标随状态换：深色是月亮，浅色是太阳（ToolbarButtonIcon）。
    // 「跟随系统」时也按现在实际的明暗显示，点一下改成固定的另一种；长按进「显示模式」可改回跟随系统。
    // 所有布局都有，不看布局。
    DAY_NIGHT("day_night", "深色模式", Icons.TwoTone.DarkMode),
    ARRANGE("arrange", "排列", Icons.TwoTone.Padding);

    companion object {
        // 仅在用户还没有保存工具栏偏好时使用，保留已有选择及顺序。
        val DEFAULT_VISIBLE = linkedSetOf(SCHEMA, EMOJI, EDIT, CLIPBOARD, VOICE)

        /** 菜单默认一页 8 项（另加末尾的“排列”）：只放打字时会临时调整的入口，其余可在“排列”中加入。 */
        // 字幕不在这份清单里：它是「字幕」插件的按钮，插件装上并启用时才放进菜单（CaptionPlugin）。
        val DEFAULT_MENU = listOf(SETTINGS, PHRASES, FLOAT, OCR, SOUND, GLASS, INCOGNITO, FULL_SHAPE, ARRANGE)
        /** 布局手势开关：默认排在菜单的“排列”之前（见 QuickActionLayout.defaultMenu），每个布局只显示适用的一两个。 */
        val LAYOUT_GESTURES = listOf(GLIDE, T9_FLICK, FOURTEEN_SWIPE, KANA_HINTS, FLICK_DISC)
        /** 开关类入口：菜单中显示开/关状态，工具栏中开启时高亮。 */
        val TOGGLES = setOf(SOUND, FLOATING, ONE_HANDED, GLASS, DAY_NIGHT, INCOGNITO, FULL_SHAPE, TRADITIONAL) + LAYOUT_GESTURES

        val CUSTOMIZABLE = entries.toList()

        /** 已移除的旧版“固定内容”（quick_phrase）并入剪贴板。 */
        private const val LEGACY_QUICK_PHRASE = "quick_phrase"

        /**
         * 已移除的全选、复制、粘贴、段首、段尾入口（用户 2026-10-31：编辑面板里都有）：
         * 放过它们的位置换成“编辑”，同一处已有“编辑”就只留一个。
         */
        private val LEGACY_EDITING = setOf("select_all", "copy", "paste", "home", "end")

        fun normalizeIds(ids: List<String>): List<String> =
            ids.map { when (it) { LEGACY_QUICK_PHRASE -> CLIPBOARD.id; in LEGACY_EDITING -> EDIT.id; else -> it } }
                // 手写已移除：老偏好里存过的「手写」按钮读出来时直接丢掉，不再显示。
                .filterNot { it == HANDWRITING_LOOKUP.id }
                .distinct()

        fun fromId(id: String): ToolbarButton? =
            entries.find { it.id == id }
    }
}

data class ToolbarAction(
    val item: ToolbarButtonItem,
    val active: Boolean = false,
    /** 菜单里长按：打开这一项在设置里的对应页；没有对应设置时为 null。 */
    val onLongClick: (() -> Unit)? = null,
    /** 工具栏上长按弹出、滑到一项松手就选它的列表（插件按钮，如「翻译」选目标语言）；null 时没有。 */
    val pressMenu: ToolbarPressMenu? = null,
    val onClick: () -> Unit
)

/** 长按列表：[load] 在长按时才取选项（插件给的），[onChoose] 收到选中的那一项。 */
class ToolbarPressMenu(
    val load: suspend () -> PressMenuOptions?,
    val onChoose: (key: String, option: String) -> Unit,
)

/** 一组选项：[key] 是插件里这一项设置的名字，[selected] 是现在选着的。 */
data class PressMenuOptions(
    val key: String,
    val title: String,
    val options: List<String>,
    val selected: String?,
    /** 选项显示成什么（插件的 optionLabels，如「英文」→「英」）；没有的照原值画。 */
    val labels: Map<String, String> = emptyMap(),
)
