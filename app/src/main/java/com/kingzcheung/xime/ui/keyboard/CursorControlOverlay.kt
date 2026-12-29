package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.shownPreedit
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.SettingsPreferences

/**
 * 纯展示层：不消费触摸，长按中的空格继续接收移动和松手。
 * 不铺底色：下面就是键盘自己的背景（纯色、渐变、图片、毛玻璃照旧），按键由 [hiddenDuringCursorControl] 压淡。
 * [background] 保留给调用方，不再用来铺底。
 */
@Composable
fun CursorControlOverlay(@Suppress("UNUSED_PARAMETER") background: Color, foreground: Color, modifier: Modifier = Modifier) {
    Box(modifier.testTag("cursor-control-overlay"), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Swipe, contentDescription = null, tint = foreground, modifier = Modifier.size(36.dp))
            Text("光标调整", color = foreground, fontSize = 18.sp)
        }
    }
}

/** 单独封装成顶层函数供 KeyboardView 调用，避免在 KeyboardView 大作用域内增加寄存器占用。 */
@Composable
internal fun KeyboardCursorOverlayLayer(
    voiceLock: SpaceVoiceLockState,
    enabled: Boolean,
    background: Color,
    foreground: Color,
    modifier: Modifier = Modifier,
) {
    if (enabled && voiceLock.cursorActive) {
        CursorControlOverlay(background, foreground, modifier)
    }
}

/** 光标调整时按键和候选留下的不透明度：看得出还是这块键盘，又不和「光标调整」叠字。 */
internal const val CURSOR_CONTROL_KEY_ALPHA = 0.22f

/**
 * 光标调整时下面的按键和候选压淡，仍在原处接收长按空格的拖动和松手。
 * 只压淡不藏：键盘背景不在这一层，照常显示，整块键盘不会变成一块纯色。
 */
internal fun Modifier.hiddenDuringCursorControl(active: Boolean): Modifier =
    if (active) graphicsLayer { alpha = CURSOR_CONTROL_KEY_ALPHA } else this

/**
 * 在绘制阶段读取 [SpaceVoiceLockState.cursorActive]，日常打字不触发整盘重组，也不占用 KeyboardView 局部变量寄存器。
 * 当「整行」拼音栏正在组词时保留顶部候选与拼音栏清晰可见（#162），仅压淡下方按键区。
 */
internal fun Modifier.hiddenDuringCursorControl(
    voiceLock: SpaceVoiceLockState,
    preferences: KeyboardInputPreferences,
    candidateState: State<CandidateState>,
    profile: InputProfile,
    underlayOnly: Boolean,
): Modifier {
    if (!preferences.spaceCursorOverlay) return this
    return graphicsLayer {
        if (!voiceLock.cursorActive) {
            alpha = 1f
        } else {
            val stripComposing = preferences.showCodeInCandidateBar &&
                preferences.preeditStyle == SettingsPreferences.PREEDIT_STYLE_STRIP &&
                candidateState.value.shownPreedit(profile).isNotEmpty()
            val shouldDim = if (underlayOnly) stripComposing else !stripComposing
            alpha = if (shouldDim) CURSOR_CONTROL_KEY_ALPHA else 1f
        }
    }
}
