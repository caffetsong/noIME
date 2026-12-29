package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.keyboard.GestureAction
import com.kingzcheung.xime.settings.FourteenKeySymbols
import com.kingzcheung.xime.settings.GestureDef
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.LayoutFeatures
import com.kingzcheung.xime.settings.MergedKeySymbols
import com.kingzcheung.xime.settings.QwertySwipeSymbols

/**
 * 一个键按下、上滑、下滑、长按各出什么（他 12-18：看任意一个设置页就能准确预测）。
 *
 * 键盘执行和设置页的图都从这里来：
 * - [keySwipeRoute] 是 KeyButton 定「上下滑归谁、角标用哪种方式」的那一步，键盘和这里调同一个函数；
 * - [planKeyGestures] 在它上面按键上的角标、气泡、拂动字母算出四个结果，设置页每张卡照它画四行。
 * KeyGesturePlanGateTest 在真键盘上逐个组合按、滑、长按，和这里算的一一比对，对不上就不过。
 *
 * 方向（读代码容易读反，12-18 平板实测为准）：键面右上是上方角标、左下是下方角标；没开「反转上下滑方向」时
 * 下滑出上方角标、上滑出下方角标（[withSymbolSwipeDirection] 在没反转时对调）。26 键 w 上方是 2、下方是 @，
 * 所以下滑出 2、上滑出 @。设置页的示例键一律取真键的角标（[keyGestureSample]），不再用编出来的「a / @ / 1」。
 */
sealed interface KeyOutcome {
    /** 什么都不出。 */
    data object None : KeyOutcome
    /** 上屏这个字（按满长按时立刻上屏也是它）。 */
    data class Commit(val text: String) : KeyOutcome
    /** 长按弹出一排，[default] 是不挪手松开出的那一个。 */
    data class Popup(val items: List<String>, val default: String) : KeyOutcome
    /** 这一下交给别的功能（滑行、手写、笔画、滑到哪个键就按哪个键）。 */
    data class Feature(val name: String) : KeyOutcome
}

/** 设置页一行写的字：没有写「无」（滑到别的键松手按那个键也是「无」，这个方向没绑角标），弹一排写「弹出 X Y」。 */
fun KeyOutcome.label(): String = when (this) {
    KeyOutcome.None -> "无"
    is KeyOutcome.Feature -> if (name == SLIDE_TAP) "无" else name
    is KeyOutcome.Commit -> text
    is KeyOutcome.Popup -> "弹出 " + items.joinToString(" ")
}

data class KeyGesturePlan(
    val tap: KeyOutcome,
    val up: KeyOutcome,
    val down: KeyOutcome,
    val longPress: KeyOutcome,
    /** 左右滑（合并键选字母、九键拂动）；没有时 null，设置页不画这一行。 */
    val left: KeyOutcome? = null,
    val right: KeyOutcome? = null,
    /** 键面上画着的上方、下方角标（不画时 null）。 */
    val drawnUpper: String? = null,
    val drawnLower: String? = null,
)

/**
 * 设置页拿来举例的那个真键。[upper]/[lower] 是上屏的字（和键面上画的一样），[bubble] 是这个键的字母气泡
 * （开「滑动＋字母气泡」或滑行时长按弹的那一排，先后和键盘上一样），[flick] 是九键拂动左、上、右、下四个方向的字母。
 */
data class KeyGestureSample(
    val label: String,
    val tap: String,
    val upper: String?,
    val lower: String?,
    val bubble: List<String> = emptyList(),
    val bubbleDefault: String? = null,
    val flick: List<String?> = emptyList(),
    /** 左右滑出的两个字母；布局不支持左右滑选字母的双字母键（内置 17/18 键）是 null。 */
    val pair: Pair<String, String>? = null,
    /** 键上有两个字母：整键拖动不归滑行、键上手写。 */
    val twoLetters: Boolean = pair != null,
    /** 长按打的是这个语言自己的字母（德语 ü、韩语 ㅃ，[com.kingzcheung.xime.settings.BaseInput.longPress]）：总是先出它们。 */
    val letterLongPress: Boolean = false,
    /** 键在键盘右半边：长按那一排从右往左排。 */
    val rightHalf: Boolean = false,
)

/**
 * KeyButton 定上下滑归谁的那一步（键盘和设置页同用）。
 * [letterGlide]：26 键字母滑行或键盘手写接管拖动；[t9Glide]：九键滑行；[flick]：九键拂动；[strokeOn]：这个键盘开着笔画；
 * [cornersOnLongPress]：键盘上用的那份里这个键盘的角标挪去长按（[forSlideKeyboard]）。
 */
internal data class KeySwipeRoute(
    /** 上下滑不归角标（滑行、手写、拂动、没勾角标）。 */
    val nonCornerSlide: Boolean,
    /** 角标实际用的方式：上下滑被占时一律长按。 */
    val mode: SymbolInputMode,
    /** 角标 + 笔画：上下滑照旧出角标，长按另给上下两格。 */
    val strokeKeepsCorners: Boolean,
    /** 笔画接管拖动（没勾角标的键盘开着笔画）。 */
    val strokeSlideOwnsDrag: Boolean,
)

internal fun keySwipeRoute(
    letterGlide: Boolean,
    t9Glide: Boolean,
    flick: Boolean,
    strokeOn: Boolean,
    cornersOnLongPress: Boolean,
    isTypingKey: Boolean,
    symbolInputMode: SymbolInputMode,
): KeySwipeRoute {
    val strokeKeepsCorners = strokeOn && !cornersOnLongPress
    val strokeSlideOwnsDrag = strokeOn && cornersOnLongPress
    val nonCornerSlide = letterGlide || t9Glide || flick || strokeSlideOwnsDrag || cornersOnLongPress && isTypingKey
    val mode = if (nonCornerSlide && !t9Glide) SymbolInputMode.LONG_PRESS else symbolInputMode
    return KeySwipeRoute(nonCornerSlide, mode, strokeKeepsCorners, strokeSlideOwnsDrag)
}

/** [feature] 名字：设置页「上滑 → 滑行」这一类写什么。 */
private fun SlideSet.verticalFeature(keyboard: SlideKeyboard, composing: Boolean): String? = when {
    KeySlide.GLIDE in this -> KeySlide.GLIDE.label
    KeySlide.HANDWRITING in this && !composing -> KeySlide.HANDWRITING.label
    keyboard == SlideKeyboard.T9 && KeySlide.KEY_LETTERS in this -> null
    else -> null
}

/**
 * 存着的设置（设置页那份）下，[keyboard] 上的 [key] 四个手势各出什么。[composing]：正在打拼音（笔画只在这时接手）。
 * 和 KeyButton 同一套判断（[keySwipeRoute] → 角标方式 → 方向对调），只看普通打字键：自定义按键动作、
 * 空格两侧的标点不在这里。
 */
fun KeyboardInputPreferences.planKeyGestures(
    keyboard: SlideKeyboard,
    key: KeyGestureSample,
    composing: Boolean = false,
): KeyGesturePlan {
    val plan = planLeftToRight(keyboard, key, composing)
    val menu = plan.longPress
    // 右半边的键往左展开（KeyboardKeyMetrics.longPressMenuOrder）；九键那一排固定先后。
    return if (!key.rightHalf || keyboard == SlideKeyboard.T9 || menu !is KeyOutcome.Popup) plan
        else plan.copy(longPress = menu.copy(items = menu.items.reversed()))
}

private fun KeyboardInputPreferences.planLeftToRight(
    keyboard: SlideKeyboard,
    key: KeyGestureSample,
    composing: Boolean,
): KeyGesturePlan {
    val kp = forSlideKeyboard(keyboard)
    val slides = keySlides[keyboard]
    val english = keyboard == SlideKeyboard.OTHER_LETTERS
    val t9 = keyboard == SlideKeyboard.T9
    val singleLetter = !t9 && !key.twoLetters
    // KeyboardLayout 的 LocalLetterGlide：这个键盘开着滑行（单字母键与合并键拖动均归滑行）或键盘手写（仅单字母键拖动归手写）。
    val glideOn = !t9 && (english && kp.glideTyping || !english && kp.chineseGlideTyping)
    val localLetterGlide = glideOn || (!t9 && !english && kp.keyboardHandwriting)
    val letterGlide = glideOn || (singleLetter && localLetterGlide)
    val t9Glide = t9 && kp.t9GlideTyping
    val flick = t9 && kp.t9FlickLettersActive && key.flick.isNotEmpty()
    val mergedLetters = keyboard == SlideKeyboard.MERGED && kp.fourteenLetterSwipeActive && key.pair != null
    val strokeOn = kp.strokeAssistSlideActive && !english && !mergedLetters
    val route = keySwipeRoute(letterGlide, t9Glide, flick, strokeOn, kp.cornersOnLongPress, true, kp.symbolInputMode)
    val corners = kp.cornerSymbolInput
    val upper = key.upper?.takeIf { it.isNotBlank() }
    val lower = key.lower?.takeIf { it.isNotBlank() }
    val tap = KeyOutcome.Commit(key.tap)
    val pairLeft = if (mergedLetters) key.pair?.first?.let { KeyOutcome.Commit(it) } else null
    val pairRight = if (mergedLetters) key.pair?.second?.let { KeyOutcome.Commit(it) } else null
    // 打拼音时笔画在外层先接走所有方向的短划（KeyboardView 的 strokeSlideOn），角标只剩长按。
    val strokeTakes = composing && strokeOn
    val feature = slides.verticalFeature(keyboard, composing)
    // 字母气泡：开「滑动＋字母气泡」或这个键盘开着滑行（26 键滑行时 LocalLetterGlide 也打开气泡；九键滑行另有一排）。
    val bubbleShown = key.bubble.isNotEmpty() && (kp.letterLongPressMenu || localLetterGlide || t9Glide || key.letterLongPress)
    val bubble = if (bubbleShown) key.bubble else emptyList()
    val bubbleDefault = key.bubbleDefault ?: bubble.firstOrNull()
    // 「无」不吞按键（KeyButton 的 slideTaps，12-18）：没有动作的上下方向滑出键松手按手指下的键。
    // 合并键开着左右选字母时也算（左右照旧选字母，只有竖着滑出没有动作的上下边才按别的键）。
    val slideTaps = !flick && !localLetterGlide && !kp.t9GlideTyping &&
        (kp.vacantSlideTaps || !corners && !route.nonCornerSlide && kp.cursorGesture != CursorGestureMode.KEYBOARD)
    fun KeyOutcome.orSlideTap(): KeyOutcome = if (slideTaps && this == KeyOutcome.None) KeyOutcome.Feature(SLIDE_TAP) else this
    fun KeyGesturePlan.withSlideTaps(): KeyGesturePlan = copy(up = up.orSlideTap(), down = down.orSlideTap())

    if (flick) {
        val (left, up, right, down) = (key.flick + List(4) { null }).take(4)
        val menu = listOfNotNull(upper, lower?.takeIf { it != upper })
        // 只有数字一个时：「长按输入」按满立刻出，否则弹一格松手出（KeyButton 的 flickLongPressNow）。
        val longPress = when {
            menu.isEmpty() -> KeyOutcome.None
            menu.size == 1 && kp.symbolInputMode == SymbolInputMode.LONG_PRESS -> KeyOutcome.Commit(menu.single())
            else -> KeyOutcome.Popup(menu, menu.first())
        }
        // 拂动的方向固定对应字母，不跟「反转上下滑方向」走。
        return KeyGesturePlan(tap,
            up = up?.let { KeyOutcome.Commit(it) } ?: KeyOutcome.None,
            down = down?.let { KeyOutcome.Commit(it) } ?: KeyOutcome.None,
            longPress = longPress,
            left = left?.let { KeyOutcome.Commit(it) }, right = right?.let { KeyOutcome.Commit(it) },
            drawnUpper = upper, drawnLower = lower)
    }

    if (route.nonCornerSlide) {
        val swipe = when {
            strokeTakes -> KeyOutcome.Feature(KeySlide.STROKE.label)
            feature != null -> KeyOutcome.Feature(feature)
            else -> KeyOutcome.None
        }
        val menuCorners = if (corners) listOfNotNull(upper, lower?.takeIf { it != upper }) else emptyList()
        val longPress = when {
            // 长按本来就打字的键：角标排在字母后面，默认还是字母。
            (t9Glide || key.letterLongPress) && bubble.isNotEmpty() -> {
                val items = (bubble + menuCorners).distinct()
                KeyOutcome.Popup(items, bubbleDefault ?: items.first())
            }
            menuCorners.isNotEmpty() -> {
                val items = (menuCorners + bubble).distinct()
                if (items.size == 1) KeyOutcome.Commit(items.single()) else KeyOutcome.Popup(items, menuCorners.first())
            }
            bubble.isNotEmpty() -> KeyOutcome.Popup(bubble, bubbleDefault ?: bubble.first())
            else -> KeyOutcome.None
        }
        return KeyGesturePlan(tap, swipe, swipe, longPress, pairLeft, pairRight,
            drawnUpper = upper.takeIf { corners }, drawnLower = lower.takeIf { corners }).withSlideTaps()
    }

    if (!corners) {
        // 「输入角标」关着：上下滑、长按都不出角标；滑到哪个键松手就按哪个键（KeyButton 的 slideTaps）。
        // 合并键开着左右选字母时键上有左右手势，不走「滑到哪个键」。
        val longPress = if (bubble.isNotEmpty()) KeyOutcome.Popup(bubble, bubbleDefault ?: bubble.first()) else KeyOutcome.None
        return KeyGesturePlan(tap, KeyOutcome.None, KeyOutcome.None, longPress, pairLeft, pairRight).withSlideTaps()
    }

    // 上下滑归角标：上方角标走「下滑」那一格（没反转时），下方角标走「上滑」那一格。
    val longPressInput = route.mode == SymbolInputMode.LONG_PRESS
    var topSlot: KeyOutcome = upper?.let { KeyOutcome.Commit(it) } ?: KeyOutcome.None
    val bottomSlot: KeyOutcome = lower?.let { KeyOutcome.Commit(it) } ?: KeyOutcome.None
    var longPress: KeyOutcome = KeyOutcome.None
    if (key.letterLongPress) {
        // 长按本来就打字的键：三种滑动方式都一样，上下滑照出角标，长按只出字母。
        longPress = KeyOutcome.Popup(bubble, bubbleDefault ?: bubble.first())
    } else if (longPressInput && upper != null) {
        longPress = KeyOutcome.Commit(upper)
        topSlot = KeyOutcome.None
    } else if (!longPressInput && bubble.isNotEmpty()) {
        longPress = KeyOutcome.Popup((bubble + listOfNotNull(upper, lower)).distinct(), bubbleDefault ?: bubble.first())
    } else if (bubble.isNotEmpty()) {
        longPress = KeyOutcome.Popup(bubble, bubbleDefault ?: bubble.first())
    }
    if (route.strokeKeepsCorners && longPress == KeyOutcome.None) {
        val items = listOfNotNull(upper, lower?.takeIf { it != upper })
        longPress = when (items.size) {
            0 -> KeyOutcome.None
            1 -> KeyOutcome.Commit(items.single())
            else -> KeyOutcome.Popup(items, items.first())
        }
    }
    val up = if (strokeTakes) KeyOutcome.Feature(KeySlide.STROKE.label) else if (reverseSymbolSwipe) topSlot else bottomSlot
    val down = if (strokeTakes) KeyOutcome.Feature(KeySlide.STROKE.label) else if (reverseSymbolSwipe) bottomSlot else topSlot
    return KeyGesturePlan(tap, up, down, longPress, pairLeft, pairRight, drawnUpper = upper, drawnLower = lower).withSlideTaps()
}

/** 这个方向没有动作、滑出键松手按手指下的键（设置页写「无」）。 */
const val SLIDE_TAP = "按松手处的键"

/**
 * 设置页举例用的真键（他 12-18）：从 [schemaId] 那个布局的键盘上取（不用先切过去），角标是键盘现在用的那一套（含自定义）；
 * 读不到（配置还没载入）时用预设。26 键用 w，合并键用第一个双字母键（14 键 qw、17/18 键和自建十八键 we），九键用 2，
 * 没有 w 的键盘（俄语、韩语）用第一个上下角标都有的键。
 */
fun keyGestureSample(keyboard: SlideKeyboard, schemaId: String = keyboard.defaultSchema): KeyGestureSample {
    if (keyboard == SlideKeyboard.T9) {
        val gesture = runCatching { KeysConfigHelper.getT9KeyGesture("2") }.getOrNull()
        val upper = gesture?.swipeUp?.let { symbolInputValue(it.value.ifEmpty { it.label }, it.action ?: GestureAction.COMMIT) } ?: "2"
        val lower = gesture?.swipeDown?.let { symbolInputValue(it.value.ifEmpty { it.label }, it.action) }
        return KeyGestureSample("ABC", "2", upper, lower, t9LongPressMenu(listOf("a", "b", "c"), "2"), bubbleDefault = "2",
            flick = listOf("A", "B", "C", null))
    }
    val ascii = schemaId == InputModes.ENGLISH
    val profile = InputProfiles.current(schemaId)
    val merged = keyboard == SlideKeyboard.MERGED
    val rows = runCatching { KeysConfigHelper.getKeyRows(schemaId, ascii) }.getOrNull().orEmpty()
        .takeIf { r -> r.isNotEmpty() && (!merged || r.any { row -> row.any { it.length > 1 } }) }
        ?: if (merged) FourteenKeySymbols.rows else QwertySwipeSymbols.rows.map { row -> row.map { it.toString() } }
    val cells = rows.flatten().filter { it.isNotEmpty() && it != ";" }
    fun gesture(key: String) = runCatching { KeysConfigHelper.previewKeyGesture(schemaId, key, ascii) }.getOrNull()
        ?.takeIf { it.swipeUp != null || it.swipeDown != null }
    fun corner(def: GestureDef?) = def?.let { symbolInputValue(it.value.ifEmpty { it.label }, it.action) }
    fun hasBoth(key: String) = gesture(key)?.let { corner(it.swipeUp) != null && corner(it.swipeDown) != null } == true
    val key = if (merged) cells.filter { it.length > 1 }.let { pairs -> pairs.firstOrNull { !inRightHalf(rows, it) } ?: pairs.first() }
        else "w".takeIf { it in cells } ?: cells.firstOrNull(::hasBoth) ?: cells.first()
    val config = gesture(key)
    val upper = if (config != null) corner(config.swipeUp) else if (merged) MergedKeySymbols.up(cells)[key] else QwertySwipeSymbols.up(ascii)[key]
    val lower = if (config != null) corner(config.swipeDown) else if (merged) MergedKeySymbols.down(cells)[key] else QwertySwipeSymbols.down(ascii)[key]
    val labels = if (config == null) key.map { it.toString() } + key.map { it.uppercase() }
        else config.longPress?.takeIf { it.display == "bubble" }?.values?.map { it.label }?.filter { it.isNotEmpty() }.orEmpty()
    val letterLongPress = !ascii && labels.isNotEmpty() && LayoutFeatures.baseInput(profile).longPress
    // 键盘上大写排在手指底下（默认项），其余往后排：同一个 [letterMenuCenterItems]。
    val lead = if (letterLongPress) emptyList() else letterMenuCenterItems(key, labels, false, "")
    return KeyGestureSample(config?.tap?.label?.takeIf { it.isNotEmpty() } ?: key,
        config?.tap?.value?.takeIf { it.isNotEmpty() } ?: key.take(1), upper, lower, (lead + labels).distinct(),
        bubbleDefault = lead.firstOrNull() ?: labels.firstOrNull(),
        pair = if (key.length == 2 && KeySlide.KEY_LETTERS in keyboard.featuresOn(profile, ascii)) key.take(1) to key.drop(1) else null,
        twoLetters = key.length > 1, letterLongPress = letterLongPress, rightHalf = inRightHalf(rows, key))
}

/** 这个键的中心在不在键盘右半边（双字母键按两格宽算）：在的话长按那一排往左展开，默认项在最右。 */
private fun inRightHalf(rows: List<List<String>>, key: String): Boolean {
    val row = rows.firstOrNull { key in it } ?: return false
    val before = row.takeWhile { it != key }.sumOf { it.length }
    return (before + key.length / 2f) / row.sumOf { it.length } > 0.5f
}

/** 门禁测试用：每个打字键把最后挂上的手势报出来（键名、手势）。平时为 null。 */
internal val LocalKeyActionsProbe = androidx.compose.runtime.staticCompositionLocalOf<((String, KeyGestureActions) -> Unit)?> { null }
