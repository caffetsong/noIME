package com.kingzcheung.xime.ui.keyboard

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.vector.ImageVector
import com.kingzcheung.xime.speech.VoiceModelResidency

/**
 * 语音图标「离线模型是否已在内存」用同一套 24×24 轮廓的空心 / 实心区分（用户 12-18）：
 * - 未加载（或已卸载）：[VoiceMicUnloadedIcon]（`Icons.Outlined.MicNone`，空心麦头）；
 * - 模型已在内存就绪或正在听写：[VoiceMicLoadedIcon]（`Icons.Outlined.Mic`，同轮廓实心麦头）。
 * 两者外框、2dp 支架与底座坐标完全一致，切换时零抖动，且完全沿用主题色，不与任何主题冲突。
 */
internal val VoiceMicUnloadedIcon: ImageVector = Icons.Outlined.MicNone
internal val VoiceMicLoadedIcon: ImageVector = Icons.Outlined.Mic

internal fun voiceMicIcon(loaded: Boolean): ImageVector =
    if (loaded) VoiceMicLoadedIcon else VoiceMicUnloadedIcon

/** 现在按麦克风是否不用等模型加载（见 [VoiceModelResidency]）。 */
@Composable
internal fun voiceModelReady(): Boolean = VoiceModelResidency.ready.collectAsState().value

/** 读屏念的状态。 */
internal const val VOICE_READY_DESCRIPTION = "离线语音已就绪"
