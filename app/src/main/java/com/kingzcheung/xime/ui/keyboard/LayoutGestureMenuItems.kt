package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.LayoutKind
import com.kingzcheung.xime.settings.SettingsPreferences

/**
 * 布局手势开关（[ToolbarButton.LAYOUT_GESTURES]）和普通入口一样可在「排列」里隐藏、排序；
 * 只在适用的布局出现（排列页同样只列出当前键盘会出现的）；这里决定适用布局、开关状态和存储键。
 * 「滑行输入」按当前键盘管两个开关：英文 26 键是英文滑行，中文全拼、双拼 26 键（[chinese] 为真）是「中文滑行输入」，
 * 两个开关各自独立，开英文不会顺带开中文（用户 10-31）。九键（[nine] 为真）上它管「九键滑行」：
 * 以前九键菜单里没有滑行开关，开了九键滑行在键盘上关不掉（用户 11-09）。
 */
internal fun ToolbarButton.appliesTo(kind: LayoutKind): Boolean {
    val t9 = kind == LayoutKind.T9
    val merged = kind == LayoutKind.MERGED
    val kana = kind == LayoutKind.KANA_KEYPAD
    return when (this) {
        ToolbarButton.GLIDE -> kind == LayoutKind.ALPHABETIC || merged || t9
        ToolbarButton.T9_FLICK -> t9
        ToolbarButton.FOURTEEN_SWIPE -> merged
        ToolbarButton.KANA_HINTS -> kana
        ToolbarButton.FLICK_DISC -> t9 || merged || kana
        else -> true
    }
}

internal fun ToolbarButton.gestureOn(prefs: KeyboardInputPreferences, chinese: Boolean = false, nine: Boolean = false): Boolean = when (this) {
    ToolbarButton.GLIDE -> if (nine) prefs.t9GlideActive else if (chinese) prefs.chineseGlideActive else prefs.englishGlideActive
    ToolbarButton.T9_FLICK -> prefs.t9FlickLettersActive
    ToolbarButton.FOURTEEN_SWIPE -> prefs.fourteenLetterSwipeActive
    ToolbarButton.KANA_HINTS -> prefs.kanaDirectionHints
    ToolbarButton.FLICK_DISC -> prefs.flickDirectionDisc
    else -> false
}

/**
 * 不归「键上滑动」管的开关的存储键（旧键随新键一起写，保持读取兼容）。
 * 滑行、拂动、左右选字母走 [keySlideTarget]，只存 key_slide_* 一份，这里不列（12-14 查重复）。
 */
internal fun ToolbarButton.gestureKeys(): List<String> = when (this) {
    ToolbarButton.KANA_HINTS -> listOf("kana_direction_hints")
    ToolbarButton.FLICK_DISC -> listOf("flick_direction_disc_v2", "flick_direction_disc")
    else -> emptyList()
}

/** 菜单里滑行、拂动、左右选字母三个开关就是当前键盘「键上滑动」的一项（12-13）：管哪个键盘、哪一项。 */
internal fun ToolbarButton.keySlideTarget(
    chinese: Boolean = false,
    nine: Boolean = false,
    profile: InputProfile? = null,
): Pair<SlideKeyboard, KeySlide>? = when (this) {
    ToolbarButton.GLIDE -> {
        val board = when {
            nine -> SlideKeyboard.T9
            chinese && profile != null -> SlideKeyboard.of(profile, asciiMode = false, mainLetterPage = true) ?: SlideKeyboard.CHINESE_LETTERS
            chinese -> SlideKeyboard.CHINESE_LETTERS
            else -> SlideKeyboard.OTHER_LETTERS
        }
        board to KeySlide.GLIDE
    }
    ToolbarButton.T9_FLICK -> SlideKeyboard.T9 to KeySlide.KEY_LETTERS
    ToolbarButton.FOURTEEN_SWIPE -> SlideKeyboard.MERGED to KeySlide.KEY_LETTERS
    else -> null
}

/**
 * 滑行、拂动、左右选字母：读存着的设置，只改这一个键盘的「键上滑动」（开 = 加上它、冲突的关掉，关 = 拿掉它，一样不剩退回角标），
 * 别的键盘不动，没有锁。[profile] 是屏幕上的布局：它单独设置过就改它自己那份，不碰整个一类（12-18）。
 * 其余开关只改这一项的键，避免用整份偏好覆盖其他设置刚写入的值。
 */
internal fun ToolbarButton.flipGesture(context: Context, prefs: KeyboardInputPreferences, chinese: Boolean = false, nine: Boolean = false,
                                         profile: InputProfile? = null) {
    keySlideTarget(chinese, nine, profile)?.let { (keyboard, slide) ->
        val stored = KeyboardInputPreferences.read(context)
        val layout = profile?.gestureLayoutKey
        val on = slide in stored.viewedAs(keyboard, layout).keySlides[keyboard]
        stored.editGestures(keyboard, layout) { toggleKeySlide(keyboard, slide, !on) }.save(context)
        return
    }
    val next = !gestureOn(prefs, chinese, nine)
    val edit = SettingsPreferences.getPrefsPublic(context).edit()
    gestureKeys().forEach { edit.putBoolean(it, next) }
    edit.apply()
}
