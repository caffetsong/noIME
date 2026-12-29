package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val PanelCategoryHeight = 32.dp
internal val PanelCategoryVerticalPadding = 4.dp

/**
 * 表情、颜文字共用的分类栏，放在面板上面，右侧功能键不参与分类滚动。
 * 规矩（他 12-13）：从上面工具栏打开的面板（剪贴板、表情/颜文字）分类和操作栏在上面；
 * 从下面键打开的面板（符号、数字）栏在下面。
 */
@Composable
internal fun ExpressionPanelBar(
    textColor: Color,
    modifier: Modifier = Modifier,
    categories: @Composable RowScope.() -> Unit,
) {
    Row(modifier.fillMaxWidth().testTag("expression-controls")
        .padding(horizontal = 4.dp, vertical = 2.dp)
        .clip(RoundedCornerShape(8.dp)).background(textColor.copy(alpha = .06f)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        content = categories)
}

@Composable
internal fun ExpressionTab(label: String, chosen: Boolean, textColor: Color, accentColor: Color,
    modifier: Modifier = Modifier, description: String = label, onClick: () -> Unit) {
    Box(modifier.heightIn(min = PanelCategoryHeight).widthIn(min = 28.dp).clip(RoundedCornerShape(8.dp))
        .background(if (chosen) accentColor.copy(alpha = .22f) else Color.Transparent)
        .semantics { selected = chosen; contentDescription = description }
        .clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 6.dp, vertical = PanelCategoryVerticalPadding),
        contentAlignment = Alignment.Center) {
        Text(label, color = textColor, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
    }
}

/** 分类条上的图标按钮（表情面板的搜索）：和分类签一样高、一样的圆角。 */
@Composable
internal fun ExpressionIconAction(icon: ImageVector, description: String, textColor: Color,
    modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(PanelCategoryHeight).clip(RoundedCornerShape(8.dp))
        .semantics { contentDescription = description }
        .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(18.dp), tint = textColor.copy(alpha = .8f))
    }
}

/** 表情、颜文字、符号面板“最近”为空时同一句式、同一颜色（主题字色的一半）。 */
@Composable
internal fun PanelEmptyHint(text: String, textColor: Color, modifier: Modifier = Modifier) {
    Box(modifier.testTag("panel-empty-hint"), contentAlignment = Alignment.Center) {
        Text(text, color = textColor.copy(alpha = .5f), fontSize = 14.sp)
    }
}
