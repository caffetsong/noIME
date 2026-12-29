package com.kingzcheung.xime.ui.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.theme.MaterialLevel
import com.kingzcheung.xime.ui.theme.VisualStyles
import com.kingzcheung.xime.ui.theme.visualMaterial
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 语音设置多层级子页推拉转场（一级总览 0 ↔ 二级子页 1 ↔ 在线服务三级页 2），
 * 复用全局 [SettingsPageMotion] 的 300 ms 水平推入/退出动画与预测性返回手势。
 */
@Composable
internal fun <T> SpeechLayeredSubPages(
    page: T?,
    depthOf: (T?) -> Int,
    parentOf: (T) -> T?,
    onBack: () -> Unit,
    content: @Composable (T?) -> Unit,
) {
    val motion = rememberSettingsMotionEnabled()
    val state = remember { SeekableTransitionState(page) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(page, motion) {
        if (state.currentState == page && state.targetState == page) return@LaunchedEffect
        if (motion) state.animateTo(page) else state.snapTo(page)
    }
    if (motion) {
        PredictiveBackHandler(enabled = page != null) { events ->
            val current = page ?: return@PredictiveBackHandler
            val parent = parentOf(current)
            try {
                events.collect { state.seekTo(it.progress, targetState = parent) }
                onBack()
            } catch (e: CancellationException) {
                scope.launch { state.animateTo(current) }
                throw e
            }
        }
    } else {
        BackHandler(enabled = page != null, onBack = onBack)
    }
    rememberTransition(state).AnimatedContent(
        transitionSpec = {
            if (!motion) {
                SettingsPageMotion.none
            } else if (depthOf(targetState) < depthOf(initialState)) {
                SettingsPageMotion.pop
            } else {
                SettingsPageMotion.push
            }
        },
        contentKey = { it },
    ) { target ->
        content(target)
    }
}

/** 原生设置风格的可折叠参考区块。 */
@Composable
internal fun SpeechCollapsibleDetails(
    summary: String,
    initiallyExpanded: Boolean = false,
    tag: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val primary = MaterialTheme.colorScheme.primary
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = primary,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = primary,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

/** 原生设置风格的预览卡片（与 SettingsSection 同圆角与材质层级）。 */
@Composable
internal fun SpeechNativePreviewCard(
    headerIcon: ImageVector,
    headerLabel: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .visualMaterial(VisualStyles.current, 12.dp, level = MaterialLevel.RAISED)
                .padding(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 10.dp),
            ) {
                Icon(
                    imageVector = headerIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = headerLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            content()
        }
    }
}
