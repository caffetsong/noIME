package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.planKeyGestures
import com.kingzcheung.xime.ui.keyboard.toggleKeySlideEverywhere

/** 「按键与手势」的键盘小图、名字、别的页上一次管所有键盘的开关（新页面见 [KeyGestureSettingsSections]）。 */
/** 行上的名字（短，不带括号）。 */
internal fun SlideKeyboard.rowTitle(): String = when (this) {
    SlideKeyboard.CHINESE_LETTERS -> "26 键"
    SlideKeyboard.MERGED -> "合并键"
    SlideKeyboard.T9 -> "九键"
    SlideKeyboard.OTHER_LETTERS -> "其他语言"
}

/**
 * 别的页上「打拼音时划笔画」「左右滑移动光标」这类一次管所有键盘的开关（12-18 一件事一个名字）：
 * 开关开着 = 能开它的键盘都开着；拨开 = 都加上（冲突的跟着关，[toggleKeySlideEverywhere]），拨关 = 都拿掉。单独设置过的布局也算、也改。
 * 说明只写现在哪几个键盘开着，分键盘去「按键与手势 › 键上手势」选。
 */
internal fun KeyboardInputPreferences.keySlideKeyboards(slide: KeySlide): List<SlideKeyboard> =
    SlideKeyboard.entries.filter { slide in it.features && slide in keySlides[it] }

internal fun KeyboardInputPreferences.keySlideOnAll(slide: KeySlide): Boolean =
    SlideKeyboard.entries.filter { slide in it.features }.all { slide in keySlides[it] } &&
        cornerSettings.layouts.values.all { slide !in it.keyboard.features || slide in it.slides }

internal fun KeyboardInputPreferences.withKeySlideOnAll(slide: KeySlide, on: Boolean): KeyboardInputPreferences =
    toggleKeySlideEverywhere(slide, on)

/** 「26 键、合并键（17 键除外）、英文 26键」：单独设置过的布局和它那一类不一样时点名写出来。 */
private fun KeyboardInputPreferences.keySlideOnNames(slide: KeySlide): String {
    val own = cornerSettings.layouts.entries.filter { slide in it.value.keyboard.features }
    val types = keySlideKeyboards(slide).map { kb ->
        val except = own.filter { it.value.keyboard == kb && slide !in it.value.slides }.joinToString("、") { gestureLayoutName(it.key) }
        kb.rowTitle() + if (except.isEmpty()) "" else "（${except}除外）"
    }
    val extra = own.filter { slide in it.value.slides && slide !in keySlides[it.value.keyboard] }.map { gestureLayoutName(it.key) }
    return (types + extra).joinToString("、")
}

/** 「已开：26 键、九键。开关管所有键盘，分键盘在「按键与手势 › 键上手势」选」；跳转名见 [KEY_SLIDE_JUMP]。 */
internal fun KeyboardInputPreferences.keySlideAllSubtitle(slide: KeySlide): String =
    "已开：" + keySlideOnNames(slide).ifEmpty { "无" } +
        "。开关管所有键盘，分键盘在「$KEY_SLIDE_JUMP」选"

internal const val KEY_SLIDE_JUMP = "按键与手势 › 键上手势"
