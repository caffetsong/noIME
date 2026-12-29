package com.kingzcheung.xime.model

import com.kingzcheung.xime.settings.CandidateRightKey
import com.kingzcheung.xime.ui.keyboard.CornerInputChoice
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.KeySlides
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.SpaceHoldAction
import kotlin.math.abs

/**
 * 「更多配置」：按设备推荐配置之后可以跳过的一页，问大家最常问的几项（角标滑动还是长按、上下滑方向、滑行输入、
 * 候选栏取消按钮、长按空格、删除键、字大小、声音振动、玻璃效果、语音标点；前四项用户 11-12 加，说问的人最多）。每题先选着现在的值，只改用户点过的项，不动默认值。读写设置在 [SetupGuide.readMore]、[SetupGuide.applyMore]。
 */
enum class TextSizeChoice(val title: String, val candidateSp: Int, val keyScale: Float) {
    STANDARD("标准", 19, 1.2f),
    LARGE("大字", 22, 1.4f),
    /** 自己调过、和上面两档都不一样：只用来显示「保持现在的」，不会写进设置。 */
    CUSTOM("保留当前设置", 0, 0f),
}

enum class FeedbackChoice(val title: String, val sound: Boolean, val vibration: Boolean) {
    SOUND_AND_VIBRATION("声音和振动", true, true),
    VIBRATION_ONLY("仅振动", false, true),
    /** 只在现在就是这样时列出。 */
    SOUND_ONLY("仅声音", true, false),
    NONE("全部关闭", false, false),
}

/** 26 键滑行：英文、中文两个开关（设置页「滑行输入」里的前两行）合成一题。 */
enum class GlideChoice(val title: String, val english: Boolean, val chinese: Boolean) {
    OFF("不用滑行", false, false),
    ENGLISH("仅英文滑行", true, false),
    /** 只在现在就是这样时列出。 */
    CHINESE("仅中文滑行", false, true),
    BOTH("中英文滑行", true, true);

    companion object {
        fun of(english: Boolean, chinese: Boolean): GlideChoice = entries.first { it.english == english && it.chinese == chinese }
    }
}

data class SetupMoreChoices(
    val spaceHold: SpaceHoldAction,
    val deleteSkipsAssociation: Boolean,
    val clearBeforeCursorOnly: Boolean,
    val textSize: TextSizeChoice,
    val feedback: FeedbackChoice,
    val glass: Boolean,
    val autoPunctuation: Boolean,
    /** 按键角标：滑动、滑动＋字母气泡、长按（设置页「按键角标的符号和数字」三张卡）。 */
    val corner: CornerInputChoice = CornerInputChoice.SWIPE,
    /** 「角标滑动方向」：真 = 同向（上滑出上角标），假 = 反向（下滑出上角标）。 */
    val reverseSwipe: Boolean = false,
    val glide: GlideChoice = GlideChoice.OFF,
    /** 「候选栏取消按钮」：打字时候选栏最左边的左箭头，默认开。 */
    val cancelButton: Boolean = true,
)

/** 现在的设置，以及决定哪些题要问、怎么说的情况。 */
data class SetupMoreFacts(
    val current: SetupMoreChoices,
    val sttEnabled: Boolean = true,
    /** 智能联想关着就没有联想词，不问删除键第一下做什么。 */
    val predictionEnabled: Boolean = true,
    /** 反转了上下滑：上滑清空、下滑撤销。 */
    val reverseSwipe: Boolean = false,
    /** 现在的候选字号和按键字号（百分比），字大小是「保持现在的」时写出来。 */
    val candidateSp: Int = TextSizeChoice.STANDARD.candidateSp,
    val keyScalePercent: Int = 120,
    /** 「性能与省电」里实测的玻璃效果代价；没测过为 null，不写估计值。 */
    val glassCost: String? = null,
    /** 删除键单独反向开着：清空、撤回的方向和角标相反。 */
    val reverseDeleteSwipe: Boolean = false,
    /** 滑行被「左右滑移动光标」锁住时那句锁的说明（同设置页）；没锁为 null。 */
    val glideLock: String? = null,
    /**
     * 「键盘滑动 › 角标符号」开着没有（12-13）：关着时字母键滑不出、长按也不出角标，设置页不显示角标方式三张卡，
     * 这里也不问「角标输入方式」，免得选了没用。
     */
    val cornerSymbolInput: Boolean = true,
    /** 每类键盘的「键上滑动」现在选的什么（[KeySlides]）：哪个键盘还在用角标，角标方式就在哪个键盘上生效。 */
    val keySlides: KeySlides = KeySlides(),
    /** 候选栏右侧按键现在是哪种：「经典」时左边不放「‹」，「要不要左边的取消键」这题不问。 */
    val candidateRightKey: CandidateRightKey = CandidateRightKey.EXPAND,
)

/**
 * 「更多配置」的每一题（12-13 他：新手页每一项选了都要真的生效）。[field] 是它在 [SetupMoreChoices] 里的字段名：
 * 门禁测试 SetupGuideEffectGateTest 按这张表逐题、逐个选项写设置，再用键盘自己的判断读回，看是不是真生效；
 * [SetupMoreChoices] 多了字段没登记到这里，测试就失败。
 */
enum class MoreQuestion(val field: String) {
    GLIDE("glide"),
    CORNER("corner"),
    REVERSE_SWIPE("reverseSwipe"),
    CANCEL_BUTTON("cancelButton"),
    SPACE_HOLD("spaceHold"),
    DELETE_SKIPS_ASSOCIATION("deleteSkipsAssociation"),
    CLEAR_BEFORE_CURSOR("clearBeforeCursorOnly"),
    TEXT_SIZE("textSize"),
    FEEDBACK("feedback"),
    GLASS("glass"),
    AUTO_PUNCTUATION("autoPunctuation"),
}

object SetupMore {
    /** 滑行列哪几项：「只中文滑行」只在现在就是它时列出。 */
    fun glideChoices(current: GlideChoice): List<GlideChoice> =
        GlideChoice.entries.filter { it != GlideChoice.CHINESE || current == GlideChoice.CHINESE }

    /**
     * 选了 [glide] 之后各键盘的「键上滑动」：和 SetupGuide.applyMore、设置页「英文滑行」「中文滑行」同一个写法
     * （[com.kingzcheung.xime.ui.keyboard.toggleKeySlide]）：开 = 英文键盘 / 中文字母键盘开滑行（冲突的跟着关）；关 = 正在用滑行的
     * 那个键盘拿掉滑行（12-18 起输入角标和滑行能同时开，开滑行不去掉角标，关滑行也不补）。别的键盘不动。
     */
    fun slidesAfter(slides: KeySlides, glide: GlideChoice): KeySlides {
        fun KeySlides.toggle(keyboard: SlideKeyboard, on: Boolean): KeySlides = when {
            on -> this.with(keyboard, KeySlide.GLIDE)
            KeySlide.GLIDE in this[keyboard] -> this.without(keyboard, KeySlide.GLIDE)
            else -> this
        }
        return slides.toggle(SlideKeyboard.OTHER_LETTERS, glide.english).toggle(SlideKeyboard.CHINESE_LETTERS, glide.chinese)
    }

    /** 角标方式在哪个键盘上管用：开着「输入角标」、上下滑也没被滑行、键上手写、九键拂动占着的键盘（12-18）。 */
    fun cornerKeyboards(slides: KeySlides): List<SlideKeyboard> = SlideKeyboard.entries.filter { kb ->
        val set = slides[kb]
        KeySlide.CORNER in set && KeySlide.GLIDE !in set && KeySlide.HANDWRITING !in set &&
            !(kb == SlideKeyboard.T9 && KeySlide.KEY_LETTERS in set)
    }

    /** 选完这一页以后，还有没有哪个键盘照「角标输入方式」输入角标。 */
    fun cornerTakesEffect(facts: SetupMoreFacts, answers: SetupMoreChoices): Boolean =
        facts.cornerSymbolInput && cornerKeyboards(slidesAfter(facts.keySlides, answers.glide)).isNotEmpty()

    /**
     * 这一页真正给人选的题：选了也不生效的题不问（12-13 他：新手页选了要真生效）。规则和设置页一样：
     * 滑行被锁住不问滑行；角标符号关着、或没有哪个键盘照角标方式输入角标（[cornerKeyboards]）时不问角标方式；
     * 候选栏是「经典」时不问左边的取消键；关着智能联想不问联想时的退格；关着语音不问标点。
     * 不问的题界面上写一句为什么（见 SetupGuideScreen 的 MoreQuestions）。
     */
    fun shown(facts: SetupMoreFacts, answers: SetupMoreChoices): Set<MoreQuestion> = buildSet {
        if (facts.glideLock == null || answers.spaceHold == SpaceHoldAction.CURSOR) add(MoreQuestion.GLIDE)
        if (cornerTakesEffect(facts, answers)) add(MoreQuestion.CORNER)
        add(MoreQuestion.REVERSE_SWIPE)
        if (com.kingzcheung.xime.ui.keyboard.CandidateEdgeRules.leftCancelSwitchWorks(facts.candidateRightKey))
            add(MoreQuestion.CANCEL_BUTTON)
        add(MoreQuestion.SPACE_HOLD)
        if (facts.predictionEnabled) add(MoreQuestion.DELETE_SKIPS_ASSOCIATION)
        add(MoreQuestion.CLEAR_BEFORE_CURSOR)
        add(MoreQuestion.TEXT_SIZE)
        add(MoreQuestion.FEEDBACK)
        add(MoreQuestion.GLASS)
        if (facts.sttEnabled) add(MoreQuestion.AUTO_PUNCTUATION)
    }

    fun textSizeOf(candidateSp: Int, keyScale: Float): TextSizeChoice = TextSizeChoice.entries.firstOrNull {
        it != TextSizeChoice.CUSTOM && it.candidateSp == candidateSp && abs(it.keyScale - keyScale) < 0.01f
    } ?: TextSizeChoice.CUSTOM

    fun feedbackOf(sound: Boolean, vibration: Boolean): FeedbackChoice =
        FeedbackChoice.entries.first { it.sound == sound && it.vibration == vibration }

    /** 声音振动列哪几项：「只有声音」只在现在就是它时列出。 */
    fun feedbackChoices(current: FeedbackChoice): List<FeedbackChoice> =
        FeedbackChoice.entries.filter { it != FeedbackChoice.SOUND_ONLY || current == FeedbackChoice.SOUND_ONLY }

    /** 字大小列哪几项：自己调过的多一项「保持现在的」。 */
    fun textSizeChoices(current: TextSizeChoice): List<TextSizeChoice> =
        TextSizeChoice.entries.filter { it != TextSizeChoice.CUSTOM || current == TextSizeChoice.CUSTOM }

    /** 从 [from] 改到 [to] 要改的项，白话一句一项；没改的不列。完成页照这个写，也只改这些。 */
    fun changes(from: SetupMoreChoices, to: SetupMoreChoices): List<String> = buildList {
        if (to.glide != from.glide) add(when (to.glide) {
            GlideChoice.OFF -> "已关闭滑行输入。"
            else -> "滑行输入已设为「${to.glide.title}」，开了滑行的键盘角标临时只长按输入。"
        })
        if (to.corner != from.corner) add("角标输入方式已设为「${to.corner.label}」。")
        if (to.reverseSwipe != from.reverseSwipe)
            add(if (to.reverseSwipe) "角标滑动方向已设为「同向」：上滑输入上角标，下滑输入下角标。"
                else "角标滑动方向已设为「反向」：下滑输入上角标，上滑输入下角标。")
        if (to.cancelButton != from.cancelButton)
            add(if (to.cancelButton) "已显示候选栏左侧的取消键，点击可取消当前输入。"
                else "已隐藏取消键，候选词从左侧开始排列。")
        if (to.spaceHold != from.spaceHold) add("长按空格键的操作已设为「${to.spaceHold.label}」。")
        if (to.deleteSkipsAssociation != from.deleteSkipsAssociation)
            add(if (to.deleteSkipsAssociation) "已开启「退格直接删字」。显示联想词时，按一次退格键即可删除文字。"
                else "已关闭「退格直接删字」。按一次退格键先收起联想词。")
        if (to.clearBeforeCursorOnly != from.clearBeforeCursorOnly)
            add(if (to.clearBeforeCursorOnly) "已开启「只清空光标前的内容」。" else "清空范围已改为整个输入框。")
        if (to.textSize != from.textSize && to.textSize != TextSizeChoice.CUSTOM)
            add("字大小改成${to.textSize.title}：候选字 ${to.textSize.candidateSp}，按键字号 ${kotlin.math.round(to.textSize.keyScale * 100).toInt()}%。")
        if (to.feedback != from.feedback) add("按键声音和振动已设为「${to.feedback.title}」。")
        if (to.glass != from.glass) add(if (to.glass) "已开启「玻璃效果」。" else "已关闭「玻璃效果」。")
        if (to.autoPunctuation != from.autoPunctuation)
            add(if (to.autoPunctuation) "语音输入已开启「自动加标点」。" else "语音输入已关闭「自动加标点」。")
    }
}
