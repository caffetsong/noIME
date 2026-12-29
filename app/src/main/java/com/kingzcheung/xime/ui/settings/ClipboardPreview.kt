package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.clipboard.ClipboardCardLineHeightSp
import com.kingzcheung.xime.clipboard.clipboardAutoCardLines

/** 设置页顶上的剪贴板样子里放什么图：不放、只放截图、截图和相册照片。 */
internal enum class ClipboardRecentImages { OFF, SCREENSHOTS, WITH_PHOTOS }

/**
 * 设置 › 剪贴板顶上的实时样子（用户 12-07：「1 行 2 行 4 行 8 行」这种数字档位不像产品，要所见即所得）。
 * 照键盘里剪贴板面板的样子画一个缩小的面板：顶栏、一条固定内容、几张文字卡、一张最近截图。
 * 下面改「排列」「文字大小」「最近图片」时这里马上跟着变，行数按面板里同一条规则（[clipboardAutoCardLines]）算，
 * 所以这里看到几行，键盘里就是几行。只是画出来看，不能点。
 */
@Composable
internal fun ClipboardLivePreview(
    textPercent: Int,
    list: Boolean,
    recentImages: ClipboardRecentImages,
    listPreviewLines: Int = 1,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val panel = lerp(colors.surface, colors.onSurface, if (dark) .04f else .03f)
    val card = lerp(colors.surface, colors.onSurface, if (dark) .10f else .06f)
    val fontScale = LocalDensity.current.fontScale
    // 预览的记录区按常见手机键盘算（约 220dp），和面板用同一条行数规则。
    val lines = clipboardAutoCardLines(PreviewRecordsHeightDp, textPercent, fontScale, list, listPreviewLines)
    val textSize = (16f * textPercent / 100f).sp
    val lineHeight = (ClipboardCardLineHeightSp * textPercent / 100f).sp
    val outline = colors.onSurface.copy(alpha = .08f)
    @Composable
    fun TextCard(text: String, modifier: Modifier = Modifier, pinned: Boolean = false, maxLines: Int = lines) {
        Row(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(card)
            .border(.5.dp, outline, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = if (maxLines == 1) 9.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (pinned) {
                Icon(Icons.Default.Lock, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
            }
            // 卡片里是「用户复制的内容」，不随界面语言翻译，所以用原生 Text。
            androidx.compose.material3.Text(text, color = colors.onSurface, fontSize = textSize, lineHeight = lineHeight,
                maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
    @Composable
    fun PictureCard(label: String, height: Dp, modifier: Modifier = Modifier, photo: Boolean = false) {
        val top = if (photo) Color(0xFF7FB3D5) else lerp(colors.primary, colors.surface, .55f)
        val bottom = if (photo) Color(0xFFF5CBA7) else lerp(colors.tertiary, colors.surface, .65f)
        Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(10.dp))
            .background(Brush.verticalGradient(listOf(top, bottom))), contentAlignment = Alignment.BottomStart) {
            // 截图：画几条横线当成截下来的聊天；照片：一块天空和沙滩的渐变。
            if (!photo) Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(.7f, .45f, .8f, .5f).forEach { w ->
                    Box(Modifier.fillMaxWidth(w).height(8.dp).clip(RoundedCornerShape(4.dp))
                        .background(Color.White.copy(alpha = .55f)))
                }
            }
            com.kingzcheung.xime.ui.i18n.Text(label, Modifier.padding(6.dp).clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = .35f)).padding(horizontal = 4.dp, vertical = 1.dp),
                color = Color.White, fontSize = 10.sp)
        }
    }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(panel)
        .border(.5.dp, outline, RoundedCornerShape(16.dp)).padding(8.dp)
        .semantics { contentDescription = "剪贴板预览" }.testTag("clipboard-live-preview"),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // 顶栏：分类 + 右边几个按钮，和面板一样。
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("全部", "文字", "链接", "图片").forEachIndexed { i, tab ->
                val on = i == 0
                com.kingzcheung.xime.ui.i18n.Text(tab, Modifier.clip(RoundedCornerShape(6.dp))
                    .background(if (on) colors.secondaryContainer else Color.Transparent)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant, fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
            }
            Spacer(Modifier.weight(1f))
            listOf(if (list) Icons.Default.GridView else Icons.Default.ViewAgenda, Icons.Default.Search,
                Icons.Default.Add, Icons.Default.MoreHoriz).forEach {
                Icon(it, null, Modifier.padding(horizontal = 3.dp).size(14.dp), tint = colors.onSurfaceVariant)
            }
        }
        TextCard("收货地址：上海市徐汇区漕溪北路 88 号", pinned = true, maxLines = 1)
        val long = "明天下午三点在三楼会议室开会，记得带上周的数据和打印好的方案，会后一起去吃饭，地点我再发你。"
        val link = "https://cyletix.github.io/CyIME/"
        val showPhoto = recentImages == ClipboardRecentImages.WITH_PHOTOS
        if (list) {
            TextCard(long)
            TextCard(link)
            if (recentImages != ClipboardRecentImages.OFF) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PictureCard("截图", 64.dp, Modifier.width(64.dp))
                if (showPhoto) PictureCard("照片", 64.dp, Modifier.width(64.dp), photo = true)
            }
            TextCard("验证码 482916，5 分钟内有效")
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextCard(long)
                    TextCard("验证码 482916，5 分钟内有效")
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextCard(link)
                    if (recentImages != ClipboardRecentImages.OFF) PictureCard("截图", 120.dp)
                    if (showPhoto) PictureCard("照片", 72.dp, photo = true)
                }
            }
        }
    }
}

private const val PreviewRecordsHeightDp = 220f
