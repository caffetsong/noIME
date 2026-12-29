package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 按键间距档位（独立状态，不增加 KeyboardInputPreferences 寄存器）：
 * - 紧凑：收窄键缝，键帽更饱满（约 4.5 / 5.1dp）；
 * - 标准（默认）：参照讯飞等小屏防误触比例拉开视觉键缝（26 键横缝 5.8dp、纵缝 6.5dp）；
 * - 宽松：小尺寸屏幕进一步拉开键帽间隙，触控命中区域仍为整格无死区。
 */
enum class KeySpacingPreset(val id: String, val title: String, val factor: Float) {
    COMPACT("compact", "紧凑", 0.78f),
    STANDARD("standard", "标准", 1.0f),
    RELAXED("relaxed", "宽松", 1.2f);

    companion object {
        fun fromId(id: String?): KeySpacingPreset = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

object KeySpacings {
    var current by mutableStateOf(KeySpacingPreset.STANDARD)
        internal set
}
