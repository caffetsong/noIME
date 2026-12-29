package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.LayoutFeature
import com.kingzcheung.xime.settings.LayoutFeatures
import com.kingzcheung.xime.settings.LayoutTraits
import com.kingzcheung.xime.settings.TapCode

/**
 * 键上滑动按键盘选，不冲突的可以同时开（他 12-17：「五选一的目的就是防止冲突，但不冲突的也误伤了。
 * 把所有排列组合、所有冲突都列出来，不冲突的都可以自由选择」）。
 *
 * 每个功能占的手势和时机（冲突就是同一个时机抢同一种手势，见 [SlideKeyboard.compatible]）：
 * - 角标：上下滑，任何时候。
 * - 光标：左右横扫（[keyboardSwipeHorizontal]，过 [KEYBOARD_SWIPE_CURSOR_START_DP]），任何时候。
 * - 笔画：任意方向短划，只在打拼音时（KeyboardView 的 strokeSlideOn，外层先接走）；和角标一起开时长按另给上下两格（KeyButton 的 strokeKeepsCorners）。
 * - 手写：任意形状，只在没打拼音时起笔（[KeyboardInk.canStart]）。
 * - 滑行：一笔划过几个键，任何时候。
 * - 选字母：合并键左右短滑出左右字母；九键上下左右拂出字母。都是打字本身，任何时候。
 * 能同时开的：输入角标和任何一项（12-18）、光标+笔画、笔画+手写；其余都冲突。
 *
 * 12-13 他「不同语言、不同键盘被一起锁住是纯纯的 bug」：仍是每类键盘各一组选择，键盘之间互不影响。
 * 键盘按「键上长什么」分（[SlideKeyboard.of]，从 [LayoutTraits] 推，不看布局名字）：新建布局自动归到其中一类。
 * 注音、假名九键、笔画键盘、手写板、数字和符号页不在这里：它们没有这个选择，滑行、笔画筛选、键盘手写永远不会出现在上面。
 *
 * 存法：每类键盘一个字符串（[SlideKeyboard.prefKey]），几样用「+」连（CORNER+CURSOR），全关写 OFF；
 * 只开一样时和 1.16.12 写的一样。[SETS_KEY] 记「已经是能多选的存法」：没有它而 key_slide_* 有值的是 1.16.12 存的，
 * 读的时候按 [upgradeSingle] 换算一次（1.16.12 把「整键盘光标」「笔画」当成占满所有方向，角标被挪去长按，见 README 12-17）。
 * 旧开关（glide_typing_v2、glide_typing_chinese、t9_glide_typing、t9_flick_letters、fourteen_letter_swipe、stroke_assist_slide、
 * keyboard_handwriting、cursor_gesture_mode=KEYBOARD）只用来升级和恢复旧备份：save() 只删不写。
 * 程序里改键上滑动只走 [withKeySlide] / [toggleKeySlide] / [KeySlides.toggle]。
 *
 * 角标（12-18 他批的规格）：「输入角标」是每个键盘的一个开关，和别的任何一项都能同时开；关掉 = 这个键盘完全没有角标
 * （键上不画，滑动、长按都不出）。开着时怎么出看这个键盘自己的 [CornerMode]（[CornerModes]，每个键盘单独存）。
 * 上下滑被滑行、键上手写、九键拂动占着时这个键盘临时按「仅长按」走（长按照旧弹气泡＋角标），存着的方式不改，冲突解除后自动恢复。
 * 没有「上下滑输入符号」总开关了；旧版本的总开关、三选一、各键盘的「关」在读的时候换算一次（[migrateCornerModes]）。
 */
/** [label]：这项功能在所有地方的名字（「键上手势」的开关、辅助码页、工具栏、新手页都用它，12-18 一件事一个名字）。 */
enum class KeySlide(val label: String) {
    /** 输入角标：关掉 = 这个键盘完全没有角标。开着时按这个键盘的 [CornerMode] 出。 */
    CORNER("输入角标"),
    /** 合并键：左右滑出左右字母（「左右滑选字母」）；九键：上下左右滑出字母（「拂动选字母」），见 [labelOn]。 */
    KEY_LETTERS("选字母"),
    GLIDE("滑行输入"),
    /** 打拼音时在键上划横竖撇点折筛字；没在打字时不接手。 */
    STROKE("打拼音时划笔画"),
    HANDWRITING("键上手写"),
    /** 在键盘上左右横扫移光标，按住 Shift 滑是选中。 */
    CURSOR("左右滑移动光标"),
    /** 全都不开，只用来读旧版本存的 OFF；设置页没有这一项了（全部关掉就是都关）。 */
    OFF("关");

    /** 在 [keyboard] 上叫什么：选字母在合并键上是「左右滑选字母」，九键是「拂动选字母」。 */
    fun labelOn(keyboard: SlideKeyboard): String = when {
        this != KEY_LETTERS -> label
        keyboard == SlideKeyboard.T9 -> "拂动选字母"
        else -> "左右滑选字母"
    }

    companion object {
        fun fromName(name: String?): KeySlide? = entries.firstOrNull { it.name == name }
    }
}

/** 一个键盘开着的那组：OFF 不在里面，空 = 关。按 [KeySlide] 的先后存。 */
typealias SlideSet = Set<KeySlide>

/** 存成字符串：CORNER+CURSOR；空写 OFF。 */
fun SlideSet.encode(): String = if (isEmpty()) KeySlide.OFF.name
    else KeySlide.entries.filter { it in this }.joinToString("+") { it.name }

/** 读存着的字符串；认不出（别的版本写的乱值）返回 null。 */
fun decodeSlideSet(raw: String?): SlideSet? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split('+').map { KeySlide.fromName(it.trim()) ?: return null }
    return parts.filter { it != KeySlide.OFF }.toSet()
}

enum class SlideKeyboard(val title: String, val prefKey: String, val options: List<KeySlide>) {
    CHINESE_LETTERS("中文 26 键（及自建单字母）", "key_slide_chinese_letters",
        listOf(KeySlide.CORNER, KeySlide.CURSOR, KeySlide.STROKE, KeySlide.HANDWRITING, KeySlide.GLIDE, KeySlide.OFF)),
    MERGED("14 键、17/18 键（合并键）", "key_slide_merged",
        listOf(KeySlide.CORNER, KeySlide.KEY_LETTERS, KeySlide.CURSOR, KeySlide.STROKE, KeySlide.HANDWRITING, KeySlide.GLIDE, KeySlide.OFF)),
    T9("中文九键", "key_slide_t9",
        listOf(KeySlide.CORNER, KeySlide.CURSOR, KeySlide.STROKE, KeySlide.KEY_LETTERS, KeySlide.GLIDE, KeySlide.OFF)),
    OTHER_LETTERS("英文及其他语言", "key_slide_other_letters",
        listOf(KeySlide.CORNER, KeySlide.CURSOR, KeySlide.GLIDE, KeySlide.OFF));

    /** 这个键盘上能选的功能（不含「关」）。 */
    val features: List<KeySlide> get() = options.filter { it != KeySlide.OFF }

    /**
     * 两样能不能在这个键盘上同时开（他 12-17 要的冲突表；12-18 起「输入角标」和任何一项都不冲突）。
     * 不冲突：输入角标+任何一项（上下滑被占着时角标临时只长按）、笔画+手写（打拼音时 / 没打拼音时）、
     * 光标+笔画（只在打拼音时重叠，那时归笔画）。其余都冲突。
     */
    fun compatible(a: KeySlide, b: KeySlide): Boolean {
        if (a == b) return true
        // 「输入角标」和别的任何一项都能同时开（12-18）：上下滑被占着时角标临时按「仅长按」走，不用二选一。
        if (a == KeySlide.CORNER || b == KeySlide.CORNER) return true
        return setOf(a, b) in ALWAYS_COMPATIBLE
    }

    /** [current] 里和 [slide] 冲突的那几样（设置页卡片下面写「和谁冲突」，开它时关掉这几样）。 */
    fun conflicts(current: SlideSet, slide: KeySlide): List<KeySlide> =
        if (slide == KeySlide.OFF) current.toList() else features.filter { it in current && !compatible(it, slide) }

    /** 一组选择里每两样都不冲突、都是这个键盘有的。 */
    fun legal(set: SlideSet): Boolean = set.all { it in features } && set.all { a -> set.all { b -> compatible(a, b) } }

    /**
     * 某样关掉后这个键盘一样都不剩时回到哪：角标（合并键是角标+选字母）；[cornerOn] 为 false（「上下滑输入符号」关着，
     * 或三选一是「长按」）时合并键只留选字母、其余是关。
     */
    fun fallback(cornerOn: Boolean): SlideSet = when {
        this == MERGED -> if (cornerOn) setOf(KeySlide.CORNER, KeySlide.KEY_LETTERS) else setOf(KeySlide.KEY_LETTERS)
        cornerOn -> setOf(KeySlide.CORNER)
        else -> emptySet()
    }

    companion object {
        private val ALWAYS_COMPATIBLE = setOf(
            setOf(KeySlide.CURSOR, KeySlide.STROKE),
            setOf(KeySlide.STROKE, KeySlide.HANDWRITING),
        )

        /**
         * 屏幕上这一刻显示的是哪类键盘：只有字母主键盘和九键算；数字、符号页、笔画键盘、注音、假名、手写板返回 null。
         * [mainLetterPage] 是不是字母/九键主键盘页（不是数字页、符号页）。
         */
        fun of(profile: InputProfile, asciiMode: Boolean, mainLetterPage: Boolean): SlideKeyboard? =
            of(profile.language, asciiMode, mainLetterPage, LayoutTraits.of(profile.layout))

        fun of(language: InputLanguage, asciiMode: Boolean, mainLetterPage: Boolean, traits: LayoutTraits): SlideKeyboard? {
            if (!mainLetterPage) return null
            if (asciiMode || language != InputLanguage.CHINESE) {
                return if (traits.letterKeys || asciiMode) OTHER_LETTERS else null
            }
            return when {
                traits.tap == TapCode.DIGIT -> T9
                traits.mergedKeys -> MERGED
                traits.letterKeys -> CHINESE_LETTERS
                else -> null
            }
        }
    }
}

/**
 * 这类键盘的选项里，[profile] 的布局真能用的那几样（12-18）：由布局自己声明（[LayoutFeatures]），不看布局名字。
 * 只管布局做不做得到；输入方案不归那个功能管的（五笔没有笔画筛选）照旧列着。
 */
fun SlideKeyboard.featuresOn(profile: InputProfile, asciiMode: Boolean): List<KeySlide> {
    val traits = LayoutTraits.of(profile.layout)
    fun can(feature: LayoutFeature) = LayoutFeatures.decide(feature, profile.scheme, traits).let { it.supported || !it.schemeApplies }
    return features.filter { slide ->
        when (slide) {
            KeySlide.CORNER -> can(LayoutFeature.KEY_CORNERS)
            KeySlide.CURSOR -> can(LayoutFeature.KEY_CURSOR)
            KeySlide.KEY_LETTERS -> can(LayoutFeature.KEY_LETTER_SLIDE)
            KeySlide.STROKE -> can(LayoutFeature.KEY_SLIDE_STROKE)
            KeySlide.HANDWRITING -> can(LayoutFeature.KEYBOARD_HANDWRITING)
            // 九键有自己的滑行；英文滑行支持所有拉丁字母键盘（含单字母、自定义排列与合并键布局）。
            KeySlide.GLIDE -> when (this) {
                SlideKeyboard.T9 -> true
                SlideKeyboard.OTHER_LETTERS -> asciiMode && traits.letterKeys && traits.tap != TapCode.OTHER
                else -> can(LayoutFeature.CHINESE_GLIDE)
            }
            KeySlide.OFF -> false
        }
    }
}

/**
 * 设置页讲某类键盘时用哪个布局举例（12-18 他「角标示意图必须使用当前布局的真实按键数据」）。
 * [features] 是举例的这个布局能用的；[offered] 是用户启用的这类布局里至少一个能用的，页面列这几样。
 */
data class SlideLayout(val schemaId: String, val features: List<KeySlide>, val offered: List<KeySlide>)

/** 没启用这类布局时拿哪个方案举例。 */
val SlideKeyboard.defaultSchema: String get() = when (this) {
    SlideKeyboard.CHINESE_LETTERS -> "rime_ice"
    SlideKeyboard.MERGED -> "pinyin_14jian"
    SlideKeyboard.T9 -> "t9_pinyin"
    SlideKeyboard.OTHER_LETTERS -> InputModes.ENGLISH
}

/** 正在用的布局（[currentSchema]）属于这类就用它，否则用 [defaultSchema]（启用着的话），再否则是启用着的第一个。 */
fun SlideKeyboard.shownLayout(currentSchema: String, enabledSchemas: List<String>): SlideLayout {
    val enabled = (enabledSchemas + currentSchema + InputModes.ENGLISH).filter { it.isNotBlank() }.distinct()
    val mine = (listOf(currentSchema, defaultSchema).filter { it in enabled } + enabled).distinct()
        .map { it to InputProfiles.current(it) }
        .filter { (id, profile) -> SlideKeyboard.of(profile, id == InputModes.ENGLISH, true) == this }
        .ifEmpty { listOf(defaultSchema to InputProfiles.current(defaultSchema)) }
        .map { (id, profile) -> id to featuresOn(profile, id == InputModes.ENGLISH) }
    return SlideLayout(mine.first().first, mine.first().second, features.filter { f -> mine.any { f in it.second } })
}

/** 只留 [supported] 里的键上手势：布局做不到的存着也不起作用，设置页照键盘上真的会发生的画。 */
fun KeyboardInputPreferences.limitedTo(keyboard: SlideKeyboard, supported: List<KeySlide>): KeyboardInputPreferences {
    val set = keySlides[keyboard]
    return if (set.all { it in supported }) this else copy(keySlides = keySlides.set(keyboard, set.filter { it in supported }.toSet()))
}

/** 四类键盘各自开着的那一组。 */
data class KeySlides(
    val chineseLetters: SlideSet = setOf(KeySlide.CORNER),
    val merged: SlideSet = setOf(KeySlide.CORNER, KeySlide.KEY_LETTERS),
    val t9: SlideSet = setOf(KeySlide.CORNER),
    val otherLetters: SlideSet = setOf(KeySlide.CORNER),
) {
    operator fun get(keyboard: SlideKeyboard): SlideSet = when (keyboard) {
        SlideKeyboard.CHINESE_LETTERS -> chineseLetters
        SlideKeyboard.MERGED -> merged
        SlideKeyboard.T9 -> t9
        SlideKeyboard.OTHER_LETTERS -> otherLetters
    }

    /** 整组换掉（只收这个键盘有的、互不冲突的；不合法的不收）。 */
    fun set(keyboard: SlideKeyboard, slides: SlideSet): KeySlides {
        val clean = slides - KeySlide.OFF
        if (!keyboard.legal(clean)) return this
        return when (keyboard) {
            SlideKeyboard.CHINESE_LETTERS -> copy(chineseLetters = clean)
            SlideKeyboard.MERGED -> copy(merged = clean)
            SlideKeyboard.T9 -> copy(t9 = clean)
            SlideKeyboard.OTHER_LETTERS -> copy(otherLetters = clean)
        }
    }

    /** 开一样：和它冲突的那几样关掉（[SlideKeyboard.conflicts]）；OFF = 全关。这个键盘没有的不收。只改这个键盘。 */
    fun with(keyboard: SlideKeyboard, slide: KeySlide): KeySlides {
        if (slide !in keyboard.options) return this
        if (slide == KeySlide.OFF) return set(keyboard, emptySet())
        val current = this[keyboard]
        return set(keyboard, current - keyboard.conflicts(current, slide).toSet() + slide)
    }

    /** 关一样（可以关到一样不剩 = 关）。 */
    fun without(keyboard: SlideKeyboard, slide: KeySlide): KeySlides = set(keyboard, this[keyboard] - slide)

    /** 设置页点一张卡：开着就关，关着就开（冲突的跟着关）。 */
    fun toggle(keyboard: SlideKeyboard, slide: KeySlide): KeySlides =
        if (slide != KeySlide.OFF && slide in this[keyboard]) without(keyboard, slide) else with(keyboard, slide)

    fun any(slide: KeySlide): Boolean = SlideKeyboard.entries.any { slide in this[it] }

    /** 按这些选择算出来的旧开关（设置页读「任一键盘开着」、和存储里的旧键比对时用）。 */
    fun legacy(): LegacySlideFlags = LegacySlideFlags(
        englishGlide = KeySlide.GLIDE in otherLetters,
        chineseGlide = KeySlide.GLIDE in chineseLetters,
        t9Glide = KeySlide.GLIDE in t9,
        t9Flick = KeySlide.KEY_LETTERS in t9,
        mergedLetters = KeySlide.KEY_LETTERS in merged,
        stroke = any(KeySlide.STROKE),
        handwriting = any(KeySlide.HANDWRITING),
        cursor = any(KeySlide.CURSOR),
    )

    companion object {
        /** 记「key_slide_* 已经是能多选的存法」（12-17）。没有它时 key_slide_* 里的是 1.16.12 的单选，读时换算一次。 */
        const val SETS_KEY = "key_slide_sets"

        /**
         * 只开一样的写法（1.16.12 的单选，测试和旧备份用）：合并键的「选字母」在 1.16.12 带着上下滑角标，这里照样带上；
         * 「关」是空。
         */
        fun single(
            chineseLetters: KeySlide = KeySlide.CORNER,
            merged: KeySlide = KeySlide.KEY_LETTERS,
            t9: KeySlide = KeySlide.CORNER,
            otherLetters: KeySlide = KeySlide.CORNER,
        ): KeySlides = KeySlides(
            chineseLetters = setOf(chineseLetters) - KeySlide.OFF,
            merged = if (merged == KeySlide.KEY_LETTERS) setOf(KeySlide.CORNER, KeySlide.KEY_LETTERS) else setOf(merged) - KeySlide.OFF,
            t9 = setOf(t9) - KeySlide.OFF,
            otherLetters = setOf(otherLetters) - KeySlide.OFF,
        )

        /**
         * 1.16.12 存的单选换成能多选的（只做一次，见 [SETS_KEY]）：1.16.12 把整键盘光标、笔画当成占满所有方向，
         * 选了它们的键盘角标被挪去长按；这些人几乎都是从 1.16.11 迁过来的，1.16.11 上角标照样上下滑出（群友 12-17 反馈）。
         * 所以「上下滑输入符号」开着时，光标、笔画都加回角标；合并键「选字母」本来就带角标，照写出来。其余原样。
         */
        fun upgradeSingle(keyboard: SlideKeyboard, stored: KeySlide, cornerOn: Boolean): SlideSet = when (stored) {
            KeySlide.OFF -> emptySet()
            KeySlide.KEY_LETTERS -> if (keyboard == SlideKeyboard.MERGED) setOf(KeySlide.CORNER, KeySlide.KEY_LETTERS) else setOf(stored)
            KeySlide.CURSOR, KeySlide.STROKE -> if (cornerOn) setOf(KeySlide.CORNER, stored) else setOf(stored)
            else -> setOf(stored)
        }

        /**
         * 没存过（1.16.11 及以前升上来）：每个键盘取 1.16.11 在它上面实际起作用的那几样，升级后手感不变。
         * 1.16.11：整个键盘移光标开着时滑行、手写、拂动、左右选字母、笔画都让位，但角标照样上下滑出（光标只认横向）；
         * 笔画只在打拼音时接手，平时角标照样上下滑出；手写只在没打拼音时起笔，和笔画能一起开。
         */
        fun migrate(flags: LegacySlideFlags, cornerOn: Boolean): KeySlides {
            val corner = if (cornerOn) setOf(KeySlide.CORNER) else emptySet()
            val cursor = corner + KeySlide.CURSOR
            val stroke = corner + KeySlide.STROKE
            return KeySlides(
                chineseLetters = when {
                    flags.cursor -> cursor
                    flags.chineseGlide -> setOf(KeySlide.GLIDE)
                    flags.handwriting -> if (flags.stroke) setOf(KeySlide.HANDWRITING, KeySlide.STROKE) else setOf(KeySlide.HANDWRITING)
                    flags.stroke -> stroke
                    else -> corner
                },
                merged = when {
                    flags.cursor -> cursor
                    flags.mergedLetters -> corner + KeySlide.KEY_LETTERS
                    flags.stroke -> stroke
                    else -> corner
                },
                t9 = when {
                    flags.cursor -> cursor
                    flags.t9Glide -> setOf(KeySlide.GLIDE)
                    flags.t9Flick -> setOf(KeySlide.KEY_LETTERS)
                    flags.stroke -> stroke
                    else -> corner
                },
                otherLetters = when {
                    flags.cursor -> cursor
                    flags.englishGlide -> setOf(KeySlide.GLIDE)
                    else -> corner
                },
            )
        }

        /**
         * 存着的选择和旧键对不上：说明有地方只改了旧键（旧版本、恢复的旧备份）。新打开的那个说了算，只改它能管到的键盘：
         * 新关掉的从正在用它的键盘里拿掉（一样不剩就回 [SlideKeyboard.fallback]）；新打开的加进能用它的键盘（冲突的跟着关）。
         */
        fun reconcile(stored: KeySlides, flags: LegacySlideFlags, cornerOn: Boolean): KeySlides {
            val written = stored.legacy()
            if (written == flags) return stored
            var next = stored
            fun turnedOn(now: Boolean, before: Boolean) = now && !before
            fun turnedOff(now: Boolean, before: Boolean) = !now && before
            fun drop(kb: SlideKeyboard, slide: KeySlide) {
                if (slide !in next[kb]) return
                val left = next[kb] - slide
                next = next.set(kb, if (left.isEmpty()) kb.fallback(cornerOn) else left)
            }
            if (turnedOff(flags.chineseGlide, written.chineseGlide)) drop(SlideKeyboard.CHINESE_LETTERS, KeySlide.GLIDE)
            if (turnedOff(flags.t9Glide, written.t9Glide)) drop(SlideKeyboard.T9, KeySlide.GLIDE)
            if (turnedOff(flags.englishGlide, written.englishGlide)) drop(SlideKeyboard.OTHER_LETTERS, KeySlide.GLIDE)
            if (turnedOff(flags.mergedLetters, written.mergedLetters)) drop(SlideKeyboard.MERGED, KeySlide.KEY_LETTERS)
            if (turnedOff(flags.t9Flick, written.t9Flick)) drop(SlideKeyboard.T9, KeySlide.KEY_LETTERS)
            if (turnedOff(flags.stroke, written.stroke)) SlideKeyboard.entries.forEach { drop(it, KeySlide.STROKE) }
            if (turnedOff(flags.handwriting, written.handwriting)) SlideKeyboard.entries.forEach { drop(it, KeySlide.HANDWRITING) }
            if (turnedOff(flags.cursor, written.cursor)) SlideKeyboard.entries.forEach { drop(it, KeySlide.CURSOR) }
            if (turnedOn(flags.chineseGlide, written.chineseGlide)) next = next.with(SlideKeyboard.CHINESE_LETTERS, KeySlide.GLIDE)
            if (turnedOn(flags.englishGlide, written.englishGlide)) next = next.with(SlideKeyboard.OTHER_LETTERS, KeySlide.GLIDE)
            if (turnedOn(flags.t9Glide, written.t9Glide)) next = next.with(SlideKeyboard.T9, KeySlide.GLIDE)
            if (turnedOn(flags.t9Flick, written.t9Flick)) next = next.with(SlideKeyboard.T9, KeySlide.KEY_LETTERS)
            if (turnedOn(flags.mergedLetters, written.mergedLetters)) next = next.with(SlideKeyboard.MERGED, KeySlide.KEY_LETTERS)
            if (turnedOn(flags.handwriting, written.handwriting)) {
                next = next.with(SlideKeyboard.CHINESE_LETTERS, KeySlide.HANDWRITING).with(SlideKeyboard.MERGED, KeySlide.HANDWRITING)
            }
            if (turnedOn(flags.stroke, written.stroke)) {
                listOf(SlideKeyboard.CHINESE_LETTERS, SlideKeyboard.MERGED, SlideKeyboard.T9).forEach { next = next.with(it, KeySlide.STROKE) }
            }
            if (turnedOn(flags.cursor, written.cursor)) SlideKeyboard.entries.forEach { next = next.with(it, KeySlide.CURSOR) }
            return next
        }
    }
}

/** 旧开关里和键上滑动有关的那几个（「任一键盘开着」的意思）。 */
data class LegacySlideFlags(
    val englishGlide: Boolean,
    val chineseGlide: Boolean,
    val t9Glide: Boolean,
    val t9Flick: Boolean,
    val mergedLetters: Boolean,
    val stroke: Boolean,
    val handwriting: Boolean,
    val cursor: Boolean,
)

internal val KeyboardInputPreferences.legacySlideFlags: LegacySlideFlags get() = LegacySlideFlags(
    englishGlide = glideTyping,
    chineseGlide = chineseGlideTyping,
    t9Glide = t9GlideTyping,
    t9Flick = t9FlickLetters,
    mergedLetters = fourteenLetterSwipe,
    stroke = strokeAssistSlide,
    handwriting = keyboardHandwriting,
    cursor = cursorGesture == CursorGestureMode.KEYBOARD,
)

/**
 * 角标怎么出（12-18 他批的规格，每个键盘单独存，[CornerModes]）。上下滑被滑行、键上手写、九键拂动占着时临时按 [LONG_ONLY] 走
 * （[KeySwipeRoute.nonCornerSlide]），存着的不改。
 */
enum class CornerMode(val label: String) {
    /** 上滑、下滑各出一个角标（方向看「角标滑动方向」），长按无。 */
    SWIPE("滑动输入"),
    /** 滑动同上，长按弹字母气泡并附带角标。 */
    SWIPE_BUBBLE("滑动＋气泡"),
    /** 长按出上角标；下角标照方向滑出，另一个方向无（原来的「长按输入」）。 */
    SWIPE_LONG("滑动＋长按"),
    /** 上下滑都不出角标，长按弹出两格（九键出数字）；原来开着字母气泡的老用户还带气泡（longOnlyBubble）。 */
    LONG_ONLY("仅长按");

    companion object {
        fun fromName(name: String?): CornerMode? = entries.firstOrNull { it.name == name }
    }
}

/** 四类键盘各自的 [CornerMode]。 */
data class CornerModes(
    val chineseLetters: CornerMode = CornerMode.SWIPE,
    val merged: CornerMode = CornerMode.SWIPE,
    val t9: CornerMode = CornerMode.SWIPE,
    val otherLetters: CornerMode = CornerMode.SWIPE,
) {
    operator fun get(keyboard: SlideKeyboard): CornerMode = when (keyboard) {
        SlideKeyboard.CHINESE_LETTERS -> chineseLetters
        SlideKeyboard.MERGED -> merged
        SlideKeyboard.T9 -> t9
        SlideKeyboard.OTHER_LETTERS -> otherLetters
    }

    fun set(keyboard: SlideKeyboard, mode: CornerMode): CornerModes = when (keyboard) {
        SlideKeyboard.CHINESE_LETTERS -> copy(chineseLetters = mode)
        SlideKeyboard.MERGED -> copy(merged = mode)
        SlideKeyboard.T9 -> copy(t9 = mode)
        SlideKeyboard.OTHER_LETTERS -> copy(otherLetters = mode)
    }

    companion object {
        fun all(mode: CornerMode) = CornerModes(mode, mode, mode, mode)

        /** 存角标方式的键：key_corner_mode_chinese_letters 这样，跟 [SlideKeyboard.prefKey] 对得上。 */
        fun prefKey(keyboard: SlideKeyboard): String = keyboard.prefKey.replace("key_slide_", "key_corner_mode_")

        /** 记「已经是每个键盘各存角标方式」（12-18）：没有它的是旧版本存的，读时按 [migrateCornerModes] 换算一次。 */
        const val MIGRATED_KEY = "key_corner_modes_v1"
    }
}

/** 旧版本（1.16.13 及以前）里会把这个键盘的上下滑占掉、角标被挪去长按的功能（迁移时用）。 */
private fun SlideKeyboard.oldVerticalOwner(slide: KeySlide): Boolean =
    slide == KeySlide.GLIDE || slide == KeySlide.HANDWRITING || this == SlideKeyboard.T9 && slide == KeySlide.KEY_LETTERS

/**
 * 旧版本存的角标设置换成每个键盘的「输入角标」+ [CornerMode]，只做一次（[CornerModes.MIGRATED_KEY]），手感不变：
 * - 「上下滑输入符号」总开关关着 → 四个键盘「输入角标」都关（方式照原来的三选一记着，打开就是原来的样子）；
 * - 勾着角标的键盘 → 方式照原来的三选一（滑动 / 滑动＋气泡 / 长按 → 滑动＋长按）；
 * - 某个键盘选了「关」，或只开光标、笔画、合并键选字母（原来长按弹两格，滑动不出）→ 输入角标开、「仅长按」；
 *   原来开着字母气泡的，那时长按是气泡＋角标 → 「仅长按」也带气泡（[KeyboardInputPreferences.longOnlyBubble]，他 12-18 选「保留气泡」）；
 * - 开着滑行、键上手写、九键拂动的键盘（原来长按弹气泡＋角标）→ 输入角标开、照原来的三选一，被占着时临时按仅长按走，和原来一样；
 * - 1.16.13 内部版选「长按」时把四个键盘的角标都去掉了（[setsStored]，有多选存法、方式是长按、一个键盘都没勾角标），
 *   那时上下滑空着的键盘照「长按」打 → 输入角标开、「滑动＋长按」。
 * 删除键的方向原来是「反转上下滑方向」和「删除键单独反向」合起来算的，改成只看「删除键单独反向」：换算成同一个方向。
 * [otherPagesCorners]（数字、符号、注音、笔画键盘这些没有「键上手势」的页）照旧跟原来的总开关。
 */
internal fun KeyboardInputPreferences.migrateCornerModes(setsStored: Boolean): KeyboardInputPreferences {
    val global = when {
        symbolInputMode == SymbolInputMode.LONG_PRESS -> CornerMode.SWIPE_LONG
        letterLongPressMenu -> CornerMode.SWIPE_BUBBLE
        else -> CornerMode.SWIPE
    }
    val masterOff = !cornerSymbolInput
    val strippedLongPress = setsStored && !masterOff && symbolInputMode == SymbolInputMode.LONG_PRESS && !keySlides.any(KeySlide.CORNER)
    var slides = keySlides
    var modes = CornerModes.all(global)
    for (kb in SlideKeyboard.entries) {
        val set = keySlides[kb]
        when {
            masterOff -> slides = slides.set(kb, set - KeySlide.CORNER)
            KeySlide.CORNER in set -> Unit
            set.any { kb.oldVerticalOwner(it) } || strippedLongPress -> slides = slides.set(kb, set + KeySlide.CORNER)
            else -> {
                slides = slides.set(kb, set + KeySlide.CORNER)
                modes = modes.set(kb, CornerMode.LONG_ONLY)
            }
        }
    }
    return copy(keySlides = slides, cornerSymbolInput = true,
        cornerSettings = cornerSettings.copy(modes = modes, otherPagesCorners = cornerSymbolInput, longOnlyBubble = letterLongPressMenu),
        reverseDeleteSwipe = reverseSymbolSwipe != reverseDeleteSwipe)
}

/** 把旧开关写成和 [KeyboardInputPreferences.keySlides] 一致（存盘、设置页读「任一键盘开着」时用）。 */
internal fun KeyboardInputPreferences.withLegacyFromSlides(): KeyboardInputPreferences {
    val l = keySlides.legacy()
    // 长按空格移光标（cursorGesture=SPACE）和某个键盘开「移动光标」（KEYBOARD）共用一个枚举：转成 KEYBOARD 时把空格那一项记在
    // spaceHold 里，没开移动光标的键盘照旧长按空格移光标（[forSlideKeyboard] 的 keepCursorSpace）。
    val hold = if (l.cursor && cursorGesture == CursorGestureMode.SPACE) SpaceHoldAction.CURSOR else spaceHold
    return copy(
        spaceHold = hold,
        glideTyping = l.englishGlide,
        chineseGlideTyping = l.chineseGlide,
        t9GlideTyping = l.t9Glide,
        t9FlickLetters = l.t9Flick,
        fourteenLetterSwipe = l.mergedLetters,
        strokeAssistSlide = l.stroke,
        keyboardHandwriting = l.handwriting,
        cursorGesture = when {
            l.cursor -> CursorGestureMode.KEYBOARD
            cursorGesture == CursorGestureMode.KEYBOARD -> if (hold == SpaceHoldAction.CURSOR) CursorGestureMode.SPACE else CursorGestureMode.NONE
            else -> cursorGesture
        },
        keySlideMode = null,
    )
}

/** 设置页、新手页：给某类键盘开一样（冲突的跟着关，[SlideKeyboard.conflicts]），旧开关跟着写好。 */
fun KeyboardInputPreferences.withKeySlide(keyboard: SlideKeyboard, slide: KeySlide): KeyboardInputPreferences =
    copy(keySlides = keySlides.with(keyboard, slide)).withLegacyFromSlides()

/** 设置页点一个开关：开着就关、关着就开（[KeySlides.toggle]，冲突的跟着关）。 */
fun KeyboardInputPreferences.toggleKeySlideCard(keyboard: SlideKeyboard, slide: KeySlide): KeyboardInputPreferences =
    copy(keySlides = keySlides.toggle(keyboard, slide)).withLegacyFromSlides()

/** 「角标输入方式」：只改 [keyboard] 这一个键盘（12-18 每个键盘单独存）。 */
fun KeyboardInputPreferences.withCornerMode(keyboard: SlideKeyboard, mode: CornerMode): KeyboardInputPreferences =
    copy(cornerSettings = cornerSettings.copy(modes = cornerModes.set(keyboard, mode)))

/** 新手页那一题（滑动 / 滑动＋气泡 / 长按）：四个键盘一起改。 */
fun KeyboardInputPreferences.withCornerModeAll(mode: CornerMode): KeyboardInputPreferences =
    copy(cornerSettings = cornerSettings.copy(modes = CornerModes.all(mode)))

/**
 * 别处的单项开关（「拂动选字母」「中文滑行」「打拼音时划笔画」「左右滑移动光标」……）：开 = 这个键盘加上它（冲突的关掉）；
 * 关 = 从这个键盘拿掉（全部关掉就是都关，不再自动补回角标，12-18）。只改 [keyboard] 这一类。
 */
fun KeyboardInputPreferences.toggleKeySlide(keyboard: SlideKeyboard, slide: KeySlide, on: Boolean): KeyboardInputPreferences {
    if (on) return withKeySlide(keyboard, slide)
    if (slide !in keySlides[keyboard]) return this
    return copy(keySlides = keySlides.without(keyboard, slide)).withLegacyFromSlides()
}

/** 这个键盘现在实际用的角标方式：上下滑被占着时临时是「仅长按」（[KeySwipeRoute]），否则是存着的。设置页卡片标「现在临时用」。 */
fun KeyboardInputPreferences.effectiveCornerMode(keyboard: SlideKeyboard): CornerMode {
    val set = keySlides[keyboard]
    val occupied = KeySlide.GLIDE in set || KeySlide.HANDWRITING in set || keyboard == SlideKeyboard.T9 && KeySlide.KEY_LETTERS in set
    return if (occupied) CornerMode.LONG_ONLY else cornerModes[keyboard]
}

/** 存盘时恢复存着的那几项（键盘上用的那份把它们按当前键盘改过，[forSlideKeyboard]）。 */
data class StoredCornerFields(val cornerSymbolInput: Boolean, val symbolInputMode: SymbolInputMode, val letterLongPressMenu: Boolean)

/**
 * 角标相关的几项（[KeyboardInputPreferences.cornerSettings]）：存着的是 [modes]、[longOnlyBubble]、[otherPagesCorners]；
 * 后三项只在键盘上用的那份（[forSlideKeyboard]）里有值，不存盘。
 */
data class CornerSettings(
    /** 每个键盘的角标方式（12-18，见 [CornerMode]）。 */
    val modes: CornerModes = CornerModes(),
    /**
     * 「仅长按」的长按也带字母气泡（他 12-18 选「保留气泡」）：原来全局选「滑动＋字母气泡」、某个键盘又是「关」的老用户，
     * 那个键盘长按一直是气泡＋角标，迁成「仅长按」后照旧。迁移时照原来的气泡开关定，新用户为假；设置页的卡和试一下照实画。
     */
    val longOnlyBubble: Boolean = false,
    /** 数字、符号、注音、笔画键盘这些没有「键上手势」的页出不出角标：照原来的「上下滑输入符号」总开关，换算后不再改（12-18）。 */
    val otherPagesCorners: Boolean = true,
    /** 只在键盘上用的换算结果里为真：这个键盘角标「仅长按」，长按弹出两格（不存盘）。 */
    val cornersOnLongPress: Boolean = false,
    /** 只在键盘上用的那份里为真（四类键盘）：上下滑没有动作的方向滑出键松手按手指下的键（KeyButton 的 slideTaps）。 */
    val vacantSlideTaps: Boolean = false,
    /** 只在键盘上用的那份里有：被 [forSlideKeyboard] 按当前键盘改掉之前存着的三项，存盘时写回它们。 */
    val slideStored: StoredCornerFields? = null,
    /** 单独设置过的布局（12-18 他要的「单独设置此布局」），键是 [gestureLayoutKey]。没有的布局照它那一类的设置走。 */
    val layouts: Map<String, LayoutGestures> = emptyMap(),
    /** 角标大小倍率（75%–150%，5% 一档，默认 100% = 1f）；收进 CornerSettings，不占 KeyboardInputPreferences 构造寄存器。 */
    val hintScale: Float = 1f,
    /** 长按或拖动空格移动光标时压淡按键并居中显示「光标调整」遮罩与图标（默认开）；收进 CornerSettings，不占构造寄存器。 */
    val spaceCursorOverlay: Boolean = true,
)

/**
 * 某个具体布局自己的「键上手势」和「角标输入方式」（12-18）：整份单独存，和它那一类的设置互不影响。
 * [keyboard] 是存的时候它归哪一类；布局后来改了样子、归了别的类，这一份就不算数，照新的那一类走。
 * 没单独设置的布局不存，切布局时才查一次（[forSlideKeyboard]），按键代码不碰。
 */
data class LayoutGestures(val keyboard: SlideKeyboard, val slides: SlideSet, val mode: CornerMode) {
    companion object {
        /** 存全部单独设置的那一个键；每个布局一行：布局、类、手势、角标方式，用 Tab 隔开。没有就是空串。 */
        const val KEY = "key_gesture_layouts"

        fun encode(layouts: Map<String, LayoutGestures>): String = layouts.toSortedMap().entries.joinToString("\n") { (key, own) ->
            listOf(key, own.keyboard.name, own.slides.encode(), own.mode.name).joinToString("\t")
        }

        /** 认不出的行（别的版本写的）跳过，那个布局照它那一类走。 */
        fun decode(raw: String?): Map<String, LayoutGestures> =
            raw.orEmpty().lines().mapNotNull(::decodeLine).toMap()

        /** 备份校验用：每一行都认得。 */
        fun isValidStored(raw: String): Boolean = raw.isEmpty() || raw.lines().all { decodeLine(it) != null }

        private fun decodeLine(line: String): Pair<String, LayoutGestures>? {
            val parts = line.split('\t')
            if (parts.size != 4 || !parts[0].matches(LAYOUT_KEY)) return null
            val keyboard = SlideKeyboard.entries.firstOrNull { it.name == parts[1] } ?: return null
            val slides = decodeSlideSet(parts[2])?.takeIf(keyboard::legal) ?: return null
            return parts[0] to LayoutGestures(keyboard, slides, CornerMode.fromName(parts[3]) ?: return null)
        }

        private val LAYOUT_KEY = Regex("[^/\\t\\n\\r]+/[^\\t\\n\\r]+")
    }
}

/** 单独设置按「语言/布局」记：同一个布局上的全拼、双拼是同一份，14、17、18 键各是各的。 */
val InputProfile.gestureLayoutKey: String get() = "${language.id}/${layout.id}"

/** 英文键盘现在用的排列（26 键或自己选的）。 */
internal fun englishGestureLayoutKey(): String = InputProfiles.current(InputModes.ENGLISH).gestureLayoutKey

/** [layoutKey] 这个布局单独设置的那份；没单独设置、或已不归 [keyboard] 这一类时是 null。 */
fun KeyboardInputPreferences.ownGestures(keyboard: SlideKeyboard, layoutKey: String?): LayoutGestures? =
    layoutKey?.let { cornerSettings.layouts[it] }?.takeIf { it.keyboard == keyboard }

private fun KeyboardInputPreferences.withLayouts(layouts: Map<String, LayoutGestures>): KeyboardInputPreferences =
    copy(cornerSettings = cornerSettings.copy(layouts = layouts))

/** 「单独设置此布局」：把它现在跟着的那一类的设置抄一份给它，之后各改各的。 */
fun KeyboardInputPreferences.withOwnGestures(keyboard: SlideKeyboard, layoutKey: String): KeyboardInputPreferences =
    if (ownGestures(keyboard, layoutKey) != null) this
    else withLayouts(cornerSettings.layouts + (layoutKey to LayoutGestures(keyboard, keySlides[keyboard], cornerModes[keyboard])))

/** 「恢复默认」：只删这个布局单独设置的手势和角标方式，重新跟着它那一类；自定义的角标符号、按键动作不动。 */
fun KeyboardInputPreferences.withoutOwnGestures(layoutKey: String): KeyboardInputPreferences =
    withLayouts(cornerSettings.layouts - layoutKey)

/**
 * 看 [layoutKey] 这个布局时的样子：它单独设置过，就把那份当成 [keyboard] 这一类的。只拿来画、拿来判断，不能存
 * （存了会写到整个一类上）；要改走 [editGestures]。
 */
fun KeyboardInputPreferences.viewedAs(keyboard: SlideKeyboard, layoutKey: String?): KeyboardInputPreferences {
    val own = ownGestures(keyboard, layoutKey) ?: return this
    return copy(keySlides = keySlides.set(keyboard, own.slides), cornerSettings = cornerSettings.copy(modes = cornerModes.set(keyboard, own.mode)))
        .withLegacyFromSlides()
}

/**
 * 在 [layoutKey] 这个布局上改手势或角标方式：它单独设置过就只改它那份，否则改整个一类（工具栏开关、设置页都走这里）。
 * [edit] 用 [toggleKeySlide]、[withCornerMode]，只看 [keyboard] 这一类。
 */
fun KeyboardInputPreferences.editGestures(
    keyboard: SlideKeyboard,
    layoutKey: String?,
    edit: KeyboardInputPreferences.() -> KeyboardInputPreferences,
): KeyboardInputPreferences {
    if (layoutKey == null || ownGestures(keyboard, layoutKey) == null) return edit()
    val next = viewedAs(keyboard, layoutKey).edit()
    return withLayouts(cornerSettings.layouts + (layoutKey to LayoutGestures(keyboard, next.keySlides[keyboard], next.cornerModes[keyboard])))
}

/** 「所有键盘一起开、一起关」的总开关：四类和单独设置过的布局都改，不然关了还有布局开着。 */
fun KeyboardInputPreferences.toggleKeySlideEverywhere(slide: KeySlide, on: Boolean): KeyboardInputPreferences {
    val types = SlideKeyboard.entries.filter { slide in it.features }.fold(this) { acc, kb -> acc.toggleKeySlide(kb, slide, on) }
    return cornerSettings.layouts.filterValues { slide in it.keyboard.features }
        .entries.fold(types) { acc, (key, own) -> acc.editGestures(own.keyboard, key) { toggleKeySlide(own.keyboard, slide, on) } }
}

/** 有没有哪类键盘、哪个单独设置过的布局开着它。 */
fun KeyboardInputPreferences.anyKeySlide(slide: KeySlide): Boolean =
    keySlides.any(slide) || cornerSettings.layouts.values.any { slide in it.slides }

/**
 * 键盘上用的那一份：只留 [keyboard] 这类键盘开着的那几样，其余滑动开关全关；角标照这个键盘的「输入角标」和 [CornerMode]：
 * - 输入角标关：[KeyboardInputPreferences.cornerSymbolInput] 为假，键上不画角标，滑动、长按都不出；滑到别的键松手按那个键（KeyButton 的 slideTaps）；
 * - 滑动 / 滑动＋气泡 / 滑动＋长按：照旧的 SWIPE_UP、字母气泡、LONG_PRESS 那几条路走；
 * - 仅长按：[KeyboardInputPreferences.cornersOnLongPress]，长按弹两格，上下滑不出角标、滑出键松手按那个键。
 * 开着角标又开着笔画时，打拼音那一笔由外层笔画手势先接走，长按另给上下两格（KeyButton 的 strokeKeepsCorners）；
 * 开着角标又开着光标时上下滑归角标、左右横扫归光标。null（数字、符号页、笔画、注音、假名……）时所有键上滑动功能都关，
 * 只有移光标例外：这些页没有自己的开关，[pageCursor] 时跟着别的键盘，任一键盘开了就能滑（用户 10-31；1.16.12 按键盘分开时
 * 漏了，笔画、数字页滑不动光标，#1198）。假名九键左右滑就是打字，不能给。角标照 [KeyboardInputPreferences.otherPagesCorners] 和存着的方式。按键代码只读这一份，换键盘自动换规则。
 * [profile] 是屏幕上的布局：它单独设置过（[ownGestures]）就用它自己那份，没有就用这一类的。
 * 存着的 [KeyboardInputPreferences.keySlides]、[KeyboardInputPreferences.cornerModes] 不动，拿这一份存盘也不会写到别的布局上。
 */
fun KeyboardInputPreferences.forSlideKeyboard(keyboard: SlideKeyboard?, profile: InputProfile? = null,
    pageCursor: Boolean = false): KeyboardInputPreferences {
    val own = if (keyboard == null || profile == null || cornerSettings.layouts.isEmpty()) null
        else ownGestures(keyboard, profile.gestureLayoutKey)
    val slides = own?.slides ?: keyboard?.let { keySlides[it] }
    fun on(slide: KeySlide) = slides != null && slide in slides
    val keepCursorSpace = if (cursorGesture == CursorGestureMode.KEYBOARD)
        (if (spaceHold == SpaceHoldAction.CURSOR) CursorGestureMode.SPACE else CursorGestureMode.NONE) else cursorGesture
    val stored = slideStored ?: StoredCornerFields(cornerSymbolInput, symbolInputMode, letterLongPressMenu)
    val mode = own?.mode ?: keyboard?.let { cornerModes[it] }
    val corner = if (keyboard == null) otherPagesCorners else on(KeySlide.CORNER)
    return copy(
        glideTyping = on(KeySlide.GLIDE) && keyboard == SlideKeyboard.OTHER_LETTERS,
        chineseGlideTyping = on(KeySlide.GLIDE) && (keyboard == SlideKeyboard.CHINESE_LETTERS || keyboard == SlideKeyboard.MERGED),
        t9GlideTyping = on(KeySlide.GLIDE) && keyboard == SlideKeyboard.T9,
        t9FlickLetters = on(KeySlide.KEY_LETTERS) && keyboard == SlideKeyboard.T9,
        fourteenLetterSwipe = on(KeySlide.KEY_LETTERS) && keyboard == SlideKeyboard.MERGED,
        strokeAssistSlide = on(KeySlide.STROKE),
        keyboardHandwriting = on(KeySlide.HANDWRITING),
        cursorGesture = if (on(KeySlide.CURSOR) ||
            keyboard == null && pageCursor && cursorGesture == CursorGestureMode.KEYBOARD) CursorGestureMode.KEYBOARD else keepCursorSpace,
        // 只有这个布局开着移光标时，长按空格那一项还记在 cursorGesture=SPACE 里：改成 KEYBOARD 前先挪到 spaceHold（同 withLegacyFromSlides）。
        spaceHold = if (on(KeySlide.CURSOR) && cursorGesture == CursorGestureMode.SPACE) SpaceHoldAction.CURSOR else spaceHold,
        cornerSymbolInput = corner,
        symbolInputMode = when (mode) {
            null -> stored.symbolInputMode
            CornerMode.SWIPE_LONG -> SymbolInputMode.LONG_PRESS
            else -> SymbolInputMode.SWIPE_UP
        },
        // 输入角标关着时气泡照旧（气泡不是角标，原来关总开关的人长按照样弹气泡）；「仅长按」带不带气泡看 longOnlyBubble。
        letterLongPressMenu = if (mode == null) stored.letterLongPressMenu
            else mode == CornerMode.SWIPE_BUBBLE || mode == CornerMode.LONG_ONLY && longOnlyBubble,
        // 四类键盘上上下滑没有动作的方向不吞按键：滑出键松手按手指下的键（KeyButton 的 slideTaps，12-18）。
        cornerSettings = cornerSettings.copy(cornersOnLongPress = corner && mode == CornerMode.LONG_ONLY,
            vacantSlideTaps = keyboard != null, slideStored = stored),
        keySlideMode = null,
        // 拿这一份去存盘时，滑动开关照存着的写，不把别的键盘的选择清掉（已知反例 CE-001）。
        slideView = true,
    )
}
