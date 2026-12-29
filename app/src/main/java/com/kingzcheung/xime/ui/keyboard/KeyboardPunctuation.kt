package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.kingzcheung.xime.service.keyboardLiteralWidth

internal data class KeyboardPunctuation(val full: Boolean, val japanese: Boolean, val numberPanel: Boolean = false,
    val chinese: Boolean = false)
internal val LocalKeyboardPunctuation = staticCompositionLocalOf<KeyboardPunctuation?> { null }

/** Render literal key labels through the exact same policy used by commitLiteralText. */
@Composable
internal fun punctuationKeyLabel(raw: String): String {
    val policy = LocalKeyboardPunctuation.current ?: return raw
    return keyboardLiteralWidth(raw, policy.full, policy.japanese, policy.numberPanel, chineseKeyboard = policy.chinese)
}

/**
 * 字母键上下角标显示策略：非日语键盘的角标已由 [com.kingzcheung.xime.settings.KeysConfigHelper] 按本套方案与
 * 「跟随全角半角」规则定好最终字符（如英文 26 键允许自定义全角符号，#1267），不再按语言二次强转半角；
 * 日语键盘仍按当前全角/半角策略转换。
 */
@Composable
internal fun cornerPunctuationKeyLabel(raw: String): String {
    val policy = LocalKeyboardPunctuation.current ?: return raw
    if (!policy.japanese) return raw
    return keyboardLiteralWidth(raw, policy.full, japanese = true, policy.numberPanel, chineseKeyboard = false)
}
