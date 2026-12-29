package com.kingzcheung.xime.settings

/**
 * 功能按布局开不开，只在这里定（12-07 他：「不能每个功能、每个自定义布局一个一个地加」）。
 *
 * 规矩：
 * 1. 功能默认对所有布局都开：内置的、自建的、合并键的，以后新加的也一样。
 * 2. 功能要布局有什么，写在 [LayoutFeature.needs] 里（键上是不是字母、按的键能不能原样接到编码后面……）。
 *    这些能力从键上实际送出的东西推出来（[LayoutTraits.of]），不看布局叫什么：新建的布局有这个能力就自动有这个功能。
 * 3. 真做不了的，在 [LayoutFeatures.exceptions] 里写一条：哪个功能、哪种布局、为什么，
 *    是「做不了」「这种布局另有入口」还是「还没做」（还没做的就是待办，不是借口）。
 * 4. 别处不许直接拿布局种类、布局 id 判断来开关功能：LayoutCheckGuardTest 会失败。
 *    LayoutFeatureMatrixTest 把所有布局 × 所有功能跑一遍：没理由的「不开」、新布局没进样例、例外不再用得上，都会失败。
 *
 * 只有画键盘形状（行数、键宽、分体切法）和编码换算（14 键大写代表字母、九键数字）可以按布局写，
 * 那些地方在 LayoutCheckGuardTest 的基线里逐个文件登记了用途；功能开关不算这两类。
 */
enum class LayoutFeature(
    val title: String,
    /** 这个功能管哪些输入方案。方案不对不算「布局不支持」，矩阵里记作不适用。 */
    val schemes: Set<InputScheme>,
    /** 布局要有的能力；缺哪个，哪个的说明就是不开的原因。 */
    val needs: Set<LayoutNeed>,
) {
    /** 长按首选横拖选一段，只改这一段（九键是上拖单字/横拖重选，同一个功能的九键入口）。 */
    SENTENCE_DRAG_EDIT("首选上拖选改局部", PINYIN_FAMILY, setOf(LayoutNeed.TAP_EXTENDS_CODE)),
    /** 打着拼音停一下，引擎补漏打的键、两个键打反的读法。 */
    PAUSE_CORRECTION("停一下后补漏键、打反", PINYIN_FAMILY, setOf(LayoutNeed.LETTER_KEYS)),
    /** 打拼音时左边一列列出读音，点一个固定这个音节。 */
    SYLLABLE_RAIL("左栏选读音", PINYIN_FAMILY, setOf(LayoutNeed.LETTER_KEYS)),
    /** 「辅」键 / 实体键盘 ` 后面接形码、笔画、声调筛字。 */
    AUX_CODE("辅助码", PINYIN_FAMILY, setOf(LayoutNeed.LETTER_OR_DIGIT_KEYS)),
    /** 中文滑行输入（字母键、14/17/18 键、乱序十七与自建合并键上划过一串编码出词）。 */
    CHINESE_GLIDE("中文滑行输入", PINYIN_FAMILY + InputScheme.EXTERNAL, setOf(LayoutNeed.LETTER_KEYS, LayoutNeed.TAP_EXTENDS_CODE)),
    /** 键上滑动选了「笔画筛选」：打拼音时在键上划横竖撇点折筛字（12-13 按键盘选，见 ui/keyboard/KeySlides）。 */
    KEY_SLIDE_STROKE("打拼音时划笔画", PINYIN_FAMILY, setOf(LayoutNeed.LETTER_OR_DIGIT_KEYS)),
    /** 键上滑动选了「键盘手写」：在字母键上直接写字（12-13 起合并键也能，GitHub 1044）。 */
    KEYBOARD_HANDWRITING("键上手写", PINYIN_FAMILY, setOf(LayoutNeed.LETTER_KEYS)),
    /**
     * 键盘上用笔写字（12-13 他「手指打字、笔写字，不用手动切换」）：笔划过就是写字，手指照常打字、照常做这个键盘的滑动。
     * 只要键盘有键就行（中/英/日 26 键、九键、14 键、笔画、注音、自建全开）：笔写字按当前语言调度识别，不限死中文。
     */
    PEN_KEYBOARD_INK("键盘上用笔写字", ALL_SCHEMES, setOf(LayoutNeed.TYPED_KEYS)),
    /** 按住删除键连删以后下滑撤回，放回这次连删掉的字（12-07 长按优化）。每种布局都有删除键，什么都不要求。 */
    HELD_DELETE_UNDO("按住删除连删后下滑撤回", ALL_SCHEMES, emptySet()),
    /** 长按删除候选以后键盘顶上 2 秒「撤销」（12-07 长按优化）。候选栏各布局共用。 */
    FORGET_UNDO("删除候选后撤销", ALL_SCHEMES, emptySet()),
    /**
     * 记住上次停在的数字/符号页（群友 12-13）：数字键盘、符号面板是各布局共用的同一块，记的是页不是键，
     * 什么都不要求，所有布局都开（手写、笔画上进的数字页也记）。开关在 XimeInputMethodService.keyboardPageMemoryOn 读这里。
     */
    KEYBOARD_PAGE_MEMORY("记住上次停在的数字/符号页", ALL_SCHEMES, emptySet()),
    /**
     * 收起再在同一个输入框弹出，键盘原样回来：数字页、常用符号页、符号面板还在，大写锁定还锁着（他 12-14）。
     * 记的是页和 Shift 状态，各布局共用，什么都不要求，所有布局都开。XimeInputMethodService.restoreKeptKeyboard 读这里。
     */
    KEEP_STATE_ON_HIDE("收起再打开保留数字页和大写锁定", ALL_SCHEMES, emptySet()),
    /**
     * 候选里的表情：最多一个、最早排第三（引擎 emoji_limit.h，接在每个方案后面，和布局无关），长按换肤色
     * （KeyboardView emojiTones）。不要求布局有什么：所有布局都开。
     */
    CANDIDATE_EMOJI("候选里的表情（最多一个、最早第三、长按换肤色）",
        PINYIN_FAMILY + InputScheme.EXTERNAL + InputScheme.ZHUYIN, emptySet()),
    /**
     * 空格上的布局名换布局后淡出（他 12-13）：每种布局的空格都是同一个 SpaceKeyButton，什么都不要求，所有布局都开
     * （笔画键盘的空格 12-17 前写死「空格」，没接上；现在和九键一样传布局名）。
     * 开关在 KeyboardView 读这里（KeyboardInputPreferences.spaceNameFade）。
     */
    SPACE_NAME_FADE("空格上的布局名换布局后淡出", ALL_SCHEMES, emptySet()),
    /**
     * 键盘调节面板里的「单手」按钮（他 12-13「单手按钮加上吧」）：和菜单「单手模式」同一个开关，调节面板是整块键盘共用的，
     * 什么都不要求，所有布局都开。
     */
    ONE_HANDED_RESIZE_BUTTON("键盘调节里的单手按钮", ALL_SCHEMES, emptySet()),
    /**
     * 英文长按弹出哪些分类（他 12-14：数字、上下标、西欧字母、拼音声调……自己勾）：英文键盘（直接输入、单词）上的字母键都管，
     * 26 键、各种排列、自建、合并键（每个字母各算）都开；数字跟着 26 键那一格走。开关在 KeysConfigHelper.getKeyGesture 读这里。
     */
    ENGLISH_LONG_PRESS_CHOICES("英文长按按分类选出什么", setOf(InputScheme.DIRECT, InputScheme.WORDS), setOf(LayoutNeed.LETTER_KEYS)),
    /** 「键上手势 › 输入角标」（12-18）：上下滑不是打字本身的布局都能出角标。接在 ui/keyboard/KeySlides 的 featuresOn。 */
    KEY_CORNERS("输入角标", ALL_SCHEMES, setOf(LayoutNeed.TYPED_KEYS, LayoutNeed.FREE_UP_DOWN)),
    /** 「键上手势 › 左右滑移动光标」（12-18）：在字母键、九键上横扫。 */
    KEY_CURSOR("左右滑移动光标", ALL_SCHEMES, setOf(LayoutNeed.LETTER_OR_DIGIT_KEYS, LayoutNeed.FREE_LEFT_RIGHT)),
    /** 「键上手势 › 左右滑选字母 / 拂动选字母」（12-18）：一个键上有几个字母，滑出其中一个。 */
    KEY_LETTER_SLIDE("键上滑出选字母", CHINESE_SCHEMES, setOf(LayoutNeed.SLIDE_OUT_LETTERS)),
    /**
     * 打着中文时字母键上滑、下滑、长按打的数字接在打的字母后面原样上屏（群友 12-19：h2o、bo1bo2、s1s 连着打，
     * 打 h 上滑 2 成了「和2」）。数字行照旧先上屏候选（11-21 误触），见 ImeTextCommit.literalSubmission。
     * 要 26 个字母各占一个键：合并键、九键、笔画、注音送进引擎的是键码，原样上屏不是用户按的字母，照旧先上屏候选。
     */
    CORNER_DIGIT_AFTER_LETTERS("打着中文时角标数字接在字母后面", LETTER_CODE_SCHEMES, setOf(LayoutNeed.ONE_KEY_PER_LETTER)),
}

/** 编码就是键上字母的中文方案（拼音、双拼、五笔、导入方案）；仓颉键上是字根，不算。 */
private val LETTER_CODE_SCHEMES: Set<InputScheme> get() = setOf(InputScheme.PINYIN, InputScheme.DOUBLE_PINYIN, InputScheme.WUBI,
    InputScheme.WUBI_PINYIN, InputScheme.EXTERNAL)

private val PINYIN_FAMILY: Set<InputScheme> get() = setOf(InputScheme.PINYIN, InputScheme.DOUBLE_PINYIN)

/** 打中文的方案（笔写出来的是汉字）。 */
private val CHINESE_SCHEMES: Set<InputScheme> get() = setOf(InputScheme.PINYIN, InputScheme.DOUBLE_PINYIN, InputScheme.WUBI,
    InputScheme.WUBI_PINYIN, InputScheme.STROKE, InputScheme.EXTERNAL, InputScheme.ZHUYIN, InputScheme.CANGJIE)

/** 和输入方案无关的功能（删除键、候选栏、工具栏上的）。 */
private val ALL_SCHEMES: Set<InputScheme> get() = InputScheme.entries.toSet()

/** 功能对布局的要求。[text] 是缺这项时给人看的原因。 */
enum class LayoutNeed(val text: String, val met: (LayoutTraits) -> Boolean) {
    LETTER_KEYS("键上不是拼音字母", { it.letterKeys }),
    LETTER_OR_DIGIT_KEYS("键上既不是字母也不是九键数字", { it.letterKeys || it.tap == TapCode.DIGIT }),
    TAP_EXTENDS_CODE("按的键不能原样接到编码后面（键送大写、符号，或不送编码）",
        { it.tap == TapCode.LOWERCASE_LETTER || it.tap == TapCode.MERGED_CAPITAL || it.tap == TapCode.DIGIT }),
    ONE_KEY_PER_LETTER("不是 26 个字母各占一个键", { it.oneKeyPerLetter }),
    TYPED_KEYS("键不送编码（手写板本来就用笔写，数字键盘点数字）", { it.tap != TapCode.NONE }),
    SLIDE_OUT_LETTERS("键上没有几个字母可以滑出来选", { it.slideOutLetters || it.tap == TapCode.DIGIT }),
    FREE_UP_DOWN("上下滑就是打字（假名）", { KeyDirection.UP !in it.baseSwipes && KeyDirection.DOWN !in it.baseSwipes }),
    FREE_LEFT_RIGHT("左右滑就是打字（假名）", { KeyDirection.LEFT !in it.baseSwipes && KeyDirection.RIGHT !in it.baseSwipes }),
}

/** 点一下键，送进编码的是什么。 */
enum class TapCode {
    /** 一个小写字母：26 键；合并键送组里第一个字母（自建十八键 we 送 w、内置 17/18 键、乱序十七）。 */
    LOWERCASE_LETTER,
    /** 合并键送大写代表字母（内置 14 键 qw 送 Q，见 MergedLetterInput），单字母键 l、m 送小写。 */
    MERGED_CAPITAL,
    /** 数字 2–9（九键）。 */
    DIGIT,
    /** 别的符号：注音、假名、笔画；或者导入布局的键送大写、数字、符号。 */
    OTHER,
    /** 键不送编码：手写板、数字键盘。 */
    NONE,
}

/** 在键上滑的四个方向。 */
enum class KeyDirection { UP, DOWN, LEFT, RIGHT }

/**
 * 打字本身占着的手势（12-18）：别的功能不能拿走，拿走了字就打不出来。
 * [swipes] 是方向（假名九键上下左右拂出假名）；[longPress] 是长按（韩语 ㅃ、德语 ü、法语 é 只能长按打）。
 * 用户自己开关的不算在内（九键拂动、合并键左右选字母），那些按 [LayoutFeature] 和冲突规则走。
 */
data class BaseInput(val swipes: Set<KeyDirection>, val longPress: Boolean)

/** 一种布局在功能上有什么，全从键上实际送出的东西推出来。 */
data class LayoutTraits(
    val layoutId: String,
    /** 键上是拉丁字母（26 键、14/17/18 键、乱序十七、自建字母布局、各语言字母键盘）。 */
    val letterKeys: Boolean,
    /** 至少有一个键上不止一个字母（14 键 qw、自建十八键 we）。 */
    val mergedKeys: Boolean,
    /** 26 个字母各占一个键（26 键式，含 AZERTY、自建的单字母排列）。乱序十七只有 17 个字母键，不算。 */
    val oneKeyPerLetter: Boolean,
    val tap: TapCode,
    /** 双字母键左右滑能滑出左边、右边的字母（14 键、自建合并键）。内置 17/18 键没接（见 [LayoutFeatures.exceptions]）。 */
    val slideOutLetters: Boolean = false,
    /** 打字本身占着的滑动方向，见 [BaseInput]。 */
    val baseSwipes: Set<KeyDirection> = emptySet(),
) {
    companion object {
        /**
         * 按布局推能力。这是全仓库里唯一按布局种类分支来开关功能的地方。
         * 14 键送大写代表字母是它自己的编码约定（MergedLetterInput），只能按它认。
         */
        fun of(layout: InputLayout, keys: LayoutKeyProbe = LayoutKeyProbe.Installed): LayoutTraits = when (layout.kind) {
            LayoutKind.ALPHABETIC -> LayoutTraits(layout.id, letterKeys = true, mergedKeys = false, oneKeyPerLetter = true,
                tap = TapCode.LOWERCASE_LETTER)
            LayoutKind.MERGED -> {
                val capital = layout == InputLayout.MERGED14
                LayoutTraits(layout.id, letterKeys = true, mergedKeys = capital || keys.hasMergedKeys(layout.id),
                    oneKeyPerLetter = false, tap = when {
                        capital -> TapCode.MERGED_CAPITAL
                        keys.tapsLowercaseLetters(layout.id) -> TapCode.LOWERCASE_LETTER
                        else -> TapCode.OTHER
                    }, slideOutLetters = capital || keys.slidesOutLetters(layout.id))
            }
            LayoutKind.T9 -> LayoutTraits(layout.id, letterKeys = false, mergedKeys = false, oneKeyPerLetter = false, tap = TapCode.DIGIT)
            LayoutKind.KANA_KEYPAD -> LayoutTraits(layout.id, letterKeys = false, mergedKeys = false, oneKeyPerLetter = false,
                tap = TapCode.OTHER, baseSwipes = KeyDirection.entries.toSet())
            LayoutKind.ZHUYIN, LayoutKind.STROKE_KEYPAD ->
                LayoutTraits(layout.id, letterKeys = false, mergedKeys = false, oneKeyPerLetter = false, tap = TapCode.OTHER)
            LayoutKind.HANDWRITING, LayoutKind.NUMBER ->
                LayoutTraits(layout.id, letterKeys = false, mergedKeys = false, oneKeyPerLetter = false, tap = TapCode.NONE)
        }
    }
}

/** 读合并键布局的键（xime.yaml 段、自建布局）。测试换成假的，不用起 Android。 */
interface LayoutKeyProbe {
    fun tapsLowercaseLetters(layoutId: String): Boolean
    fun hasMergedKeys(layoutId: String): Boolean
    /** 和键盘认的一样（ui/keyboard 的 letterSwipeAvailable）：自建布局有合并格就能左右滑选字母。 */
    fun slidesOutLetters(layoutId: String): Boolean = false

    object Installed : LayoutKeyProbe {
        override fun tapsLowercaseLetters(layoutId: String) = KeysConfigHelper.tapsSingleLetters(layoutId)
        override fun hasMergedKeys(layoutId: String) = KeysConfigHelper.hasMergedKeys(layoutId)
        override fun slidesOutLetters(layoutId: String) =
            CustomKeyboardLayouts.find(layoutId)?.mergedGroups?.isNotEmpty() == true
    }
}

/** 例外的种类：说清楚是真做不了，还是只是还没做。 */
enum class LayoutExceptionKind(val label: String) {
    CANNOT("做不了"),
    OTHER_ENTRY("这种布局另有入口"),
    NOT_YET("还没做（待办）"),
}

data class LayoutException(
    val feature: LayoutFeature,
    /** 给人看的：哪些布局。 */
    val layouts: String,
    val kind: LayoutExceptionKind,
    val reason: String,
    val applies: (LayoutTraits, InputScheme) -> Boolean,
)

data class LayoutDecision(val supported: Boolean, val reason: String?, val schemeApplies: Boolean)

object LayoutFeatures {
    /**
     * 所有例外都在这里。每条要写清楚原因；「还没做」的同时进待办（todo-master），做完就删掉这条。
     * 一条例外如果样例里没有布局再用得上，LayoutFeatureMatrixTest 会失败，提醒删掉。
     */
    val exceptions: List<LayoutException> = listOf(
        LayoutException(LayoutFeature.SENTENCE_DRAG_EDIT, "九键双拼", LayoutExceptionKind.NOT_YET,
            "引擎给的读音是全拼，九键双拼按的是双拼数字键，字界对不上；要先把读音换成双拼数字再对字") { t, s ->
            t.tap == TapCode.DIGIT && s == InputScheme.DOUBLE_PINYIN
        },
        LayoutException(LayoutFeature.PAUSE_CORRECTION, "九键", LayoutExceptionKind.OTHER_ENTRY,
            "九键用自己的纠错（设置里「九键纠错」），按数字键算") { t, _ -> t.tap == TapCode.DIGIT },
        LayoutException(LayoutFeature.PAUSE_CORRECTION, "有合并键的布局（除 14 键全拼）：17/18 键、自建十八键等、14 键双拼",
            LayoutExceptionKind.NOT_YET,
            "引擎补漏键、打反是按每键一个字母（或 14 键全拼的大写代表字母）写的；合并键送代表字母，补进去的字母要换成代表字母，引擎还没做。14 键双拼、自建合并键停一下照样整理整句，只是不补查") { t, s ->
            t.mergedKeys && !(t.tap == TapCode.MERGED_CAPITAL && s == InputScheme.PINYIN)
        },
        LayoutException(LayoutFeature.SYLLABLE_RAIL, "九键", LayoutExceptionKind.OTHER_ENTRY,
            "九键左边本来就是拼音栏，读音在那里选") { t, _ -> t.tap == TapCode.DIGIT },
        LayoutException(LayoutFeature.CHINESE_GLIDE, "九键", LayoutExceptionKind.OTHER_ENTRY,
            "九键有自己的「九键滑行」") { t, _ -> t.tap == TapCode.DIGIT },
        LayoutException(LayoutFeature.ENGLISH_LONG_PRESS_CHOICES, "九键", LayoutExceptionKind.OTHER_ENTRY,
            "九键英文一个键三四个字母，长按出这个键的大写、数字、小写，是九键自己的一套") { t, _ ->
            t.tap == TapCode.DIGIT
        },
        LayoutException(LayoutFeature.KEY_LETTER_SLIDE, "内置 17/18 键、导入的合并键布局", LayoutExceptionKind.NOT_YET,
            "这些方案的编码要么整条是原字母、要么整条换成每个键的代表字母，滑出的右边字母和别的键混在一个音节里对不上，引擎还没做") { t, _ ->
            t.mergedKeys && !t.slideOutLetters
        },
    )

    /** [profile] 打字本身占着哪些手势。长按看语言：变音字母、韩语双辅音是这个语言的字母，换了排列也还在长按上。 */
    fun baseInput(profile: InputProfile): BaseInput = BaseInput(LayoutTraits.of(profile.layout).baseSwipes,
        LetterLanguage.of(profile.language)?.extraLetters?.isNotEmpty() == true)

    fun supports(feature: LayoutFeature, profile: InputProfile): Boolean =
        decide(feature, profile.scheme, LayoutTraits.of(profile.layout)).supported

    fun supports(feature: LayoutFeature, profile: InputProfile, traits: LayoutTraits): Boolean =
        decide(feature, profile.scheme, traits).supported

    /** 开不开、为什么。方案不归这个功能管时 schemeApplies 为假（不算布局的问题）。 */
    fun decide(feature: LayoutFeature, scheme: InputScheme, traits: LayoutTraits): LayoutDecision {
        if (scheme !in feature.schemes) return LayoutDecision(false, "方案不归这个功能管", schemeApplies = false)
        exceptions.firstOrNull { it.feature == feature && it.applies(traits, scheme) }?.let {
            return LayoutDecision(false, "${it.kind.label}：${it.reason}", schemeApplies = true)
        }
        feature.needs.firstOrNull { !it.met(traits) }?.let {
            return LayoutDecision(false, it.text, schemeApplies = true)
        }
        return LayoutDecision(true, null, schemeApplies = true)
    }
}
