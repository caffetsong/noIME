package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import com.kingzcheung.xime.settings.BuiltinLetterLayouts
import com.kingzcheung.xime.settings.CustomKeyboardLayouts
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.InputMode
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.LayoutFeatures
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.KeyGesturePlan
import com.kingzcheung.xime.ui.keyboard.KeyGestureSample
import com.kingzcheung.xime.ui.keyboard.KeyOutcome
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.SlideLayout
import com.kingzcheung.xime.ui.keyboard.defaultSchema
import com.kingzcheung.xime.ui.keyboard.featuresOn
import com.kingzcheung.xime.ui.keyboard.gestureLayoutKey
import com.kingzcheung.xime.ui.keyboard.keyGestureSample
import com.kingzcheung.xime.ui.keyboard.label
import com.kingzcheung.xime.ui.keyboard.planKeyGestures
import com.kingzcheung.xime.ui.keyboard.shownLayout

/**
 * 设置页画「这个键按下、上滑、下滑、长按各出什么」的地方（他 12-18）：字全由 [planKeyGestures] 算，不手写。
 * 键面画真键（[keyGestureSample]）：上方角标在右上、下方角标在左下，和键盘上一样。
 */
@Composable
internal fun rememberKeyGestureSample(keyboard: SlideKeyboard, schemaId: String = keyboard.defaultSchema): KeyGestureSample {
    val version by KeysConfigHelper.configVersion.collectAsState()
    return remember(keyboard, schemaId, version) { keyGestureSample(keyboard, schemaId) }
}

/** 这类键盘拿哪个布局举例、列哪几样手势：看正在用的和启用着的方案（[shownLayout]）。 */
@Composable
internal fun rememberSlideLayout(keyboard: SlideKeyboard): SlideLayout {
    val context = LocalContext.current
    val version by KeysConfigHelper.configVersion.collectAsState()
    return remember(keyboard, version) {
        keyboard.shownLayout(SettingsPreferences.getCurrentSchema(context),
            runCatching { SchemaManager.getEnabledSchemas(context) }.getOrDefault(emptyList()))
    }
}

/** 「更多」里的一个布局（他 12-18）。[keyboard] 是它现在跟着哪一类的设置，null 是这页的设置都不管它。 */
internal data class GestureLayout(
    val schemaId: String,
    /** 第四格上的短名。 */
    val short: String,
    val full: String,
    val keyboard: SlideKeyboard?,
    /** 上下左右滑就是打字（假名九键）。 */
    val typesBySwipe: Boolean,
    /** 单独设置按它记（[gestureLayoutKey]）。 */
    val layoutKey: String = InputProfiles.current(schemaId).gestureLayoutKey,
) {
    val follows: String get() = when {
        typesBySwipe -> "上下左右滑打假名"
        keyboard == null -> "不用这里的设置"
        else -> "跟「${keyboard.rowTitle()}」"
    }
}

/** 「合并键」下面能单独看的三个布局：顺序同 [InputLayout.BUILTIN_MERGED]；后面是没启用时拿哪个方案举例。 */
internal enum class MergedLayout(val title: String, private val sampleSchema: String) {
    K14("14 键", "pinyin_14jian"),
    K17("17 键", "pinyin_17jian"),
    K18("18 键", "pinyin_18jian");

    val layoutKey: String get() = "${InputLanguage.CHINESE.id}/${InputLayout.BUILTIN_MERGED[ordinal].id}"

    /** 举例、列手势都用它自己的键：正在用的、启用着的方案里用这个布局的优先。 */
    fun gestureLayout(schemaIds: List<String>): GestureLayout = GestureLayout(
        schemaIds.firstOrNull { it.isNotBlank() && InputProfiles.current(it).gestureLayoutKey == layoutKey } ?: sampleSchema,
        short = title, full = title, keyboard = SlideKeyboard.MERGED, typesBySwipe = false, layoutKey = layoutKey)
}

@Composable
internal fun rememberMergedGestureLayout(layout: MergedLayout?): GestureLayout? {
    val context = LocalContext.current
    val version by KeysConfigHelper.configVersion.collectAsState()
    return remember(layout, version) {
        layout?.gestureLayout(listOf(SettingsPreferences.getCurrentSchema(context)) +
            runCatching { SchemaManager.getEnabledSchemas(context) }.getOrDefault(emptyList()))
    }
}

/** 单独设置过的布局叫什么：「17 键」「英文 26键」；自建布局删了就写「已删除的布局」。 */
internal fun gestureLayoutName(layoutKey: String): String {
    MergedLayout.entries.firstOrNull { it.layoutKey == layoutKey }?.let { return it.title }
    val language = InputLanguage.entries.firstOrNull { it.id == layoutKey.substringBefore('/') }
    val id = layoutKey.substringAfter('/')
    val custom = CustomKeyboardLayouts.find(id)
    val layout = if (custom == null && CustomKeyboardLayouts.isCustom(id)) "已删除的布局"
        else InputProfiles.resolveLayout(id, custom).displayName
    return if (language == null || language == InputLanguage.CHINESE) layout else "${language.displayName} $layout"
}

/** 启用着的布局里前三格没有的（导入的别的合并键、乱序十七也算）：别的语言、自建排列、笔画、注音……同一语言同一布局只列一次，手写板没有键不列。 */
internal fun moreGestureLayouts(schemaIds: List<String>): List<GestureLayout> {
    val rows = schemaIds.filter { it.isNotBlank() }.map { it to InputProfiles.current(it) }
        .filter { (_, profile) -> profile.mode == InputMode.KEYBOARD }
        .map { (id, profile) -> Triple(id, profile, SlideKeyboard.of(profile, id == InputModes.ENGLISH, true)) }
        .filter { (_, profile, keyboard) -> keyboard == null || keyboard == SlideKeyboard.OTHER_LETTERS ||
            InputLayout.GESTURE_FRONT.none { it.id == profile.layout.id } }
        .distinctBy { (_, profile, _) -> profile.language to profile.layout.id }
    return rows.map { (id, profile, keyboard) ->
        val language = profile.language.displayName
        val layout = profile.layout.displayName
        val chinese = profile.language == InputLanguage.CHINESE
        val own = CustomKeyboardLayouts.isCustom(profile.layout.id) && BuiltinLetterLayouts.find(profile.layout.id) == null
        GestureLayout(id,
            short = when {
                chinese -> layout
                rows.count { it.second.language == profile.language } == 1 -> language
                rows.count { it.second.layout.displayName == layout } == 1 && keyboard == null -> layout
                else -> "$language $layout"
            },
            full = if (chinese && own) "自定义 · $layout" else "$language · $layout",
            keyboard = keyboard,
            typesBySwipe = LayoutFeatures.baseInput(profile).swipes.isNotEmpty())
    }
}

@Composable
internal fun rememberMoreGestureLayouts(): List<GestureLayout> {
    val context = LocalContext.current
    val version by KeysConfigHelper.configVersion.collectAsState()
    return remember(version) {
        moreGestureLayouts(runCatching { SchemaManager.getEnabledSchemas(context) }.getOrDefault(emptyList()) + InputModes.ENGLISH)
    }
}

/** 点名看某个布局时：举例、列的手势都是它自己的。 */
internal fun GestureLayout.slideLayout(keyboard: SlideKeyboard): SlideLayout =
    keyboard.featuresOn(InputProfiles.current(schemaId), schemaId == InputModes.ENGLISH).let { SlideLayout(schemaId, it, it) }

/** 说明区的一句：[lead] 后面跟着加粗的 [value]，再接 [tail] 和加粗的 [last]。 */
internal data class GestureSentence(val lead: String, val value: String = "", val tail: String = "", val last: String = "") {
    /** 「长按弹出 W w 2 @，不挪手出 W」。 */
    val plain: String get() = listOf(lead, value).filter { it.isNotEmpty() }.joinToString(" ") +
        if (tail.isEmpty()) "" else "$tail $last"
}

/** 四张卡下面那一处说明：选着的方式现在在这个键盘上真的出什么（[plan] 和键盘同一套解析）。 */
internal fun gestureSentences(plan: KeyGesturePlan): List<GestureSentence> = buildList {
    val up = (plan.up as? KeyOutcome.Commit)?.text
    val down = (plan.down as? KeyOutcome.Commit)?.text
    up?.let { add(GestureSentence("↑ 上滑输入", it)) }
    down?.let { add(GestureSentence("↓ 下滑输入", it)) }
    add(when (val long = plan.longPress) {
        is KeyOutcome.Popup -> if (long.items.size > 1) GestureSentence("长按弹出", long.items.joinToString(" "), "，不挪手出", long.default)
            else GestureSentence("长按直接输入", long.default)
        is KeyOutcome.Commit -> GestureSentence("长按直接输入", long.text)
        else -> GestureSentence("长按没有气泡")
    })
    if (up == null && down == null) add(GestureSentence("上下滑不出角标"))
}

/** 说明里的左右滑，单独一行，两句不拆开。 */
internal fun sideSentences(plan: KeyGesturePlan): List<GestureSentence> = buildList {
    (plan.left as? KeyOutcome.Commit)?.let { add(GestureSentence("← 左滑", it.text)) }
    (plan.right as? KeyOutcome.Commit)?.let { add(GestureSentence("→ 右滑", it.text)) }
}

/** 上下左右四个方向以外这组功能还管的手势（不写成说明句，照 [KeySlide] 的名字写一行）。 */
internal fun extraGestures(keyboard: SlideKeyboard, slides: Set<KeySlide>): List<Pair<String, String>> = buildList {
    if (KeySlide.CURSOR in slides) add("←→横扫" to KeySlide.CURSOR.label)
    if (KeySlide.STROKE in slides) add("拼音时划" to KeySlide.STROKE.label)
    if (KeySlide.GLIDE in slides) add("连划几键" to KeySlide.GLIDE.label)
    if (KeySlide.HANDWRITING in slides) add("空闲时写" to KeySlide.HANDWRITING.label)
}
