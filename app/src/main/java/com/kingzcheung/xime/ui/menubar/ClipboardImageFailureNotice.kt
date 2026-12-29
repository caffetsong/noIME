package com.kingzcheung.xime.ui.menubar

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.clipboard.ClipboardImage
import com.kingzcheung.xime.clipboard.ImagePasteFailure
import com.kingzcheung.xime.ui.keyboard.keyboardPanelBackground

/** Compact, dismissible fallback; full-width grid slot does not mean a full-width card. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClipboardImageFailureNotice(
    failure: ImagePasteFailure,
    onSystemPaste: () -> Unit,
    onShare: (ClipboardImage, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(8.dp))
            .keyboardPanelBackground(colors.surfaceContainerHigh)
            .padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
            .testTag("images-paste-notice"), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("未能粘贴图片", color = colors.onSurfaceVariant, fontSize = 12.sp,
                    lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 5.dp))
                NoticeAction("系统粘贴", "images-system-paste", onSystemPaste)
                NoticeAction("分享图片", "images-share") { onShare(failure.image, failure.packageName) }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp).testTag("images-dismiss-failure")) {
                Icon(Icons.Default.Close, "关闭图片提示", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * 手动无痕开着时剪贴板顶上的一行：新复制的内容不记录，已有记录照常用，一点「关闭无痕」就恢复记录。
 * 和图片粘贴失败提示同一种小条，不另起样式。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClipboardIncognitoNotice(onIncognitoOff: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(8.dp))
            .keyboardPanelBackground(colors.surfaceContainerHigh)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .testTag("clipboard-incognito"), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("无痕模式已开启，新复制的内容不会保存到历史记录", color = colors.onSurfaceVariant, fontSize = 12.sp,
                    lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 5.dp))
                NoticeAction("关闭无痕", "clipboard-incognito-off", onIncognitoOff)
            }
        }
    }
}

/**
 * 最近截图默认开着、还没给相册权限时「全部」「图片」顶上的一行：「允许」弹系统权限框，× 关掉最近截图（⋯ 菜单里还能再开）。
 * 和图片粘贴失败提示同一种小条，不另起样式。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClipboardScreenshotAccessNotice(onAllow: () -> Unit, onHide: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(8.dp))
            .keyboardPanelBackground(colors.surfaceContainerHigh)
            .padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
            .testTag("clipboard-screenshot-access"), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("显示最近截图需要相册权限", color = colors.onSurfaceVariant, fontSize = 12.sp,
                    lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 5.dp))
                NoticeAction("允许", "clipboard-screenshot-allow", onAllow)
            }
            IconButton(onClick = onHide, modifier = Modifier.size(32.dp).testTag("clipboard-screenshot-hide")) {
                Icon(Icons.Default.Close, "不显示最近截图", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * 工具栏点「常用语」打开但还没有自定义分组时「全部」顶上的一行提示（#1135）：
 * 说明常用语以剪贴板分组保存，并提供一键「新建分组」入口，不再让人误以为按钮错开了剪贴板。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClipboardPhrasesNoGroupNotice(onCreateGroup: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(8.dp))
            .keyboardPanelBackground(colors.surfaceContainerHigh)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .testTag("clipboard-phrases-no-group"), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("还没有常用语分组，新建分组后点「常用语」会直接打开", color = colors.onSurfaceVariant, fontSize = 12.sp,
                    lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 5.dp))
                onCreateGroup?.let { NoticeAction("新建分组", "clipboard-phrases-create-group", it) }
            }
        }
    }
}

@Composable
private fun NoticeAction(label: String, tag: String, onClick: () -> Unit) {
    Text(label, color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, lineHeight = 18.sp,
        maxLines = 1, modifier = Modifier.clip(RoundedCornerShape(4.dp)).testTag(tag)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 2.dp, vertical = 5.dp))
}
