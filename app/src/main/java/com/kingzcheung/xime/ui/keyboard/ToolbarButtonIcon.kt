package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.AutoFixHigh
import androidx.compose.material.icons.twotone.DarkMode
import androidx.compose.material.icons.twotone.LightMode
import androidx.compose.material.icons.twotone.Quickreply
import androidx.compose.material.icons.twotone.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.kingzcheung.xime.keyboard.ToolbarBlanks
import com.kingzcheung.xime.keyboard.ToolbarButtonItem
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 工具栏按钮图标统一渲染：内置按钮用 ImageVector 图标（简繁是画成矢量图标的「简」「繁」字）；
 * 自家 AI 回复、AI 改写、翻译插件用宿主的图标（[ownPluginButtonIcon]）；
 * 其它插件按钮优先显示其资源图标（本地文件，coil 加载），无图标用 label 文字兜底。
 */
@Composable
fun ToolbarButtonIcon(
    item: ToolbarButtonItem,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    fontSize: TextUnit = 16.sp,
    /** 开关按钮当前是否开启；全角/半角、简繁、深色模式按状态换图标。 */
    active: Boolean = false,
    /** 离线语音模型已在内存就绪：麦克风由空心换成同轮廓实心。 */
    voiceReady: Boolean = false,
) {
    val themeIconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
    val ownPluginIcon = (item as? ToolbarButtonItem.Plugin)?.let {
        com.kingzcheung.xime.ui.theme.ThemeIcons.ownPlugin(it.id, themeIconStyle) ?: ownPluginButtonIcon(it.id)
    }
    when {
        // 空位：虚线方框，只在排列页、编辑中的工具栏和菜单里画出来，好让人看见、拖得动；平时工具栏上那一格什么都不画。
        item is ToolbarButtonItem.Blank -> BlankSlotIcon(tint, modifier)
        // 简繁：图标是当前输出的字「简」或「繁」（用户 2026-11-11），画成矢量图标，和旁边图标一样高（11-17）。
        item is ToolbarButtonItem.Builtin && item.button == com.kingzcheung.xime.keyboard.ToolbarButton.TRADITIONAL -> Icon(
            imageVector = if (active) com.kingzcheung.xime.keyboard.TraditionalGlyphIcon
                else com.kingzcheung.xime.keyboard.SimplifiedGlyphIcon,
            contentDescription = contentDescription ?: item.stateLabel(active),
            tint = tint,
            modifier = modifier,
        )
        item is ToolbarButtonItem.Builtin -> Icon(
            imageVector = com.kingzcheung.xime.ui.theme.ThemeIcons.toolbar(item.button, active, voiceReady, themeIconStyle)
                ?: builtinStateIcon(item.button, active, voiceReady),
            contentDescription = contentDescription ?: item.stateLabel(active),
            tint = tint,
            modifier = modifier,
        )
        ownPluginIcon != null -> Icon(
            imageVector = ownPluginIcon,
            contentDescription = contentDescription ?: item.label,
            tint = tint,
            modifier = modifier,
        )
        item is ToolbarButtonItem.Plugin -> {
            val context = LocalContext.current
            val icon = item.icon
            when {
                icon?.assetName != null -> AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(icon.assetName)
                        .crossfade(true)
                        .build(),
                    contentDescription = contentDescription ?: item.label,
                    modifier = modifier,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
                else -> Box(modifier = modifier, contentAlignment = Alignment.Center) {
                    Text(
                        text = icon?.text ?: item.label,
                        color = tint,
                        fontSize = fontSize,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** 空位的图标：比普通图标小一圈的虚线圆角方框。 */
@Composable
internal fun BlankSlotIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = ToolbarBlanks.LABEL }) {
        val inset = size.minDimension * .18f
        val stroke = 1.5.dp.toPx()
        drawRoundRect(
            color = tint,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2, size.height - inset * 2),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.5.dp.toPx()))),
        )
    }
}

/**
 * 自家 AI 回复、AI 改写、翻译插件的按钮：用和内置按钮同一套 TwoTone 图标，
 * 不再显示插件 manifest 里的单字（应、改、译；用户 2026-11-11 嫌丑）。按按钮 id 认，别人的插件照旧。
 */
internal fun ownPluginButtonIcon(buttonId: String): ImageVector? = when (buttonId) {
    "com.kingzcheung.xime.plugin.ai_reply:open" -> Icons.TwoTone.Quickreply
    "com.kingzcheung.xime.plugin.ai_rewrite:open" -> Icons.TwoTone.AutoFixHigh
    "com.kingzcheung.xime.plugin.translate:open" -> Icons.TwoTone.Translate
    else -> null
}

/** 按状态换图标的内置按钮：全角满圆 / 半角月牙；深色模式月亮 / 太阳；语音按模型就绪或听写中切空心 / 实心。 */
internal fun builtinStateIcon(
    button: com.kingzcheung.xime.keyboard.ToolbarButton,
    active: Boolean,
    voiceReady: Boolean = false,
): ImageVector = when (button) {
    com.kingzcheung.xime.keyboard.ToolbarButton.FULL_SHAPE -> if (active) com.kingzcheung.xime.keyboard.FullWidthIcon else button.icon
    com.kingzcheung.xime.keyboard.ToolbarButton.DAY_NIGHT -> if (active) Icons.TwoTone.DarkMode else Icons.TwoTone.LightMode
    com.kingzcheung.xime.keyboard.ToolbarButton.VOICE -> voiceMicIcon(active || voiceReady)
    else -> button.icon
}

/** 键盘上显示的名称：全角/半角、简繁、深色/浅色模式按当前状态显示，其余按钮用原名称。 */
internal fun ToolbarButtonItem.stateLabel(active: Boolean): String = when {
    this is ToolbarButtonItem.Builtin && button == com.kingzcheung.xime.keyboard.ToolbarButton.FULL_SHAPE ->
        if (active) "全角" else "半角"
    this is ToolbarButtonItem.Builtin && button == com.kingzcheung.xime.keyboard.ToolbarButton.TRADITIONAL ->
        if (active) "繁体" else "简体"
    this is ToolbarButtonItem.Builtin && button == com.kingzcheung.xime.keyboard.ToolbarButton.DAY_NIGHT ->
        if (active) "深色模式" else "浅色模式"
    else -> label
}
