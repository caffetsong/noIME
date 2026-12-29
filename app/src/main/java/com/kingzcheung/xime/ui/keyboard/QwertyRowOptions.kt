package com.kingzcheung.xime.ui.keyboard

/**
 * 26 键三行字母的错位方式。
 * - 实体键盘：A 行比 Q 行右移 1/4 键，Z 行右移 3/4 键（ANSI 键盘）。
 * - 手机常见：A 行右移半键，Z 与 S 上下对齐。
 * - 按尺寸自动：手机宽度用手机排布，键宽接近实体键距时逐渐过渡到实体排布（原有行为）。
 */
enum class QwertyStaggerMode(val label: String) {
    AUTO("按尺寸自动"), PHYSICAL("实体键盘"), PHONE("手机常见"), CUSTOM("自定义")
}

/** 自定义可从手机常见位置继续向右；1 仍为实体键盘。 */
internal const val QWERTY_STAGGER_MIN = -1f
internal const val QWERTY_STAGGER_MAX = 1f

/** 滑块向右表示键行向右；接近手机常见位置时吸附到中点。 */
internal fun customStaggerFromSlider(value: Float): Float =
    if (kotlin.math.abs(value) < 0.05f) 0f else -value.coerceIn(QWERTY_STAGGER_MIN, QWERTY_STAGGER_MAX)

/** 0 = 手机常见（s 与 z 对齐），1 = 实体键盘。 */
internal fun resolvedQwertyStagger(
    mode: QwertyStaggerMode, custom: Float, cellWidthDp: Float, targetCellDp: Float?,
): Float = when (mode) {
    QwertyStaggerMode.AUTO -> wideQwertyStagger(cellWidthDp, targetCellDp)
    QwertyStaggerMode.PHYSICAL -> 1f
    QwertyStaggerMode.PHONE -> 0f
    QwertyStaggerMode.CUSTOM -> custom.takeIf { it.isFinite() }?.coerceIn(QWERTY_STAGGER_MIN, QWERTY_STAGGER_MAX) ?: 0.5f
}

/**
 * 注音键盘的逗号键长按出的标点气泡（xime.yaml keyboard.zhuyin 的 "'" long_press，注音用户 11-26 要直角引号）。
 * 空格两侧的标点键不读按键配置，所以要单独接上；别的布局、英文状态照旧没有长按气泡。
 */
internal fun zhuyinCommaLongPressItems(zhuyin: Boolean, ascii: Boolean,
    gesture: com.kingzcheung.xime.settings.KeyGestureConfig?): List<String>? =
    if (!zhuyin || ascii) null
    else gesture?.longPress?.takeIf { it.display == "bubble" }?.values?.map { it.label }?.filter { it.isNotEmpty() }
        ?.ifEmpty { null }

/** 空格两侧的一个标点键：点按输入 [primary]，滑动输入 [alternate]。 */
internal data class SpacePunctuationKey(val primary: String, val alternate: String)

/**
 * 空格左侧逗号、右侧句号，各自独立开关；整个键盘只有这两个键跟随全角/半角。
 * - 两个都开：点按输入当前宽度，滑动输入另一种宽度（日文的全角逗号是 、）。
 * - 只开一个：角标（滑动/长按）换成缺的那个符号，同宽度，保证逗号句号都能打（默认只开逗号）。
 * 英文输入不分全角半角：两个都开时只有 , 和 .，没有副字符；只开一个时角标是另一个。
 */
internal fun spacePunctuationKeys(comma: Boolean, period: Boolean, fullWidth: Boolean, english: Boolean = false,
    japanese: Boolean = false): Pair<SpacePunctuationKey?, SpacePunctuationKey?> {
    val fullComma = if (japanese) "、" else "，"
    val wide = fullWidth && !english
    val commaText = if (wide) fullComma else ","
    val periodText = if (wide) "。" else "."
    if (comma != period) {
        return if (comma) Pair(SpacePunctuationKey(commaText, periodText), null)
        else Pair(null, SpacePunctuationKey(periodText, commaText))
    }
    if (!comma) return Pair(null, null)
    val commaKey = when {
        english -> SpacePunctuationKey(",", "")
        fullWidth -> SpacePunctuationKey(fullComma, ",")
        else -> SpacePunctuationKey(",", fullComma)
    }
    val periodKey = when {
        english -> SpacePunctuationKey(".", "")
        fullWidth -> SpacePunctuationKey("。", ".")
        else -> SpacePunctuationKey(".", "。")
    }
    return Pair(commaKey, periodKey)
}

/** 拼音的音节分隔符，Rime 方案的 delimiter 里就是它（xi'an）。 */
internal const val SYLLABLE_SEPARATOR = "'"

/**
 * 仓颉（五代、速成）：连打造句时短码字会与后字黏成别字（如「人」+「分」=「人金尸竹」→「份」），方案 delimiter 已支持 ' 分词。
 * 仓颉字根无大小写，组字中默认把点按 Shift 变为「分词」键，开箱即用；空闲态及按住/拖动 Shift 打大写不受影响。
 */
internal fun cangjieComposingSplitActive(ascii: Boolean, profile: com.kingzcheung.xime.settings.InputProfile): Boolean =
    !ascii && profile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE &&
        profile.scheme == com.kingzcheung.xime.settings.InputScheme.CANGJIE

/**
 * 「逗号键分词」「Shift 键分词」（默认关）管中文全拼、双拼与仓颉：英文、日文、注音等没有 ' 分词，照旧。
 * 开着时：空格旁的标点键左下角是 '；组字时它是分词，空闲时上屏 '（印什么出什么）。
 */
internal fun syllableSplitActive(setting: Boolean, ascii: Boolean, profile: com.kingzcheung.xime.settings.InputProfile): Boolean =
    setting && !ascii && profile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE &&
        (profile.capabilities.editablePinyin || profile.scheme == com.kingzcheung.xime.settings.InputScheme.CANGJIE)

/**
 * 英文（含中文键盘的英文状态）和西、德、法、意语也用「逗号键分词」「Shift 键分词」这两个开关（用户 11-16：英文打 what's 时撇号不顺手）：
 * 打单词时它们打的是撇号 '，接进这个词（what's、l'eau，见 apostropheJoinsWord）。英文单词方案（字母先进组字区）、俄语、韩语、越南语不算。
 */
internal fun apostropheSplitActive(setting: Boolean, ascii: Boolean, profile: com.kingzcheung.xime.settings.InputProfile): Boolean =
    setting && (ascii || profile.typesLettersDirectly && profile.language != com.kingzcheung.xime.settings.InputLanguage.RUSSIAN &&
        profile.language != com.kingzcheung.xime.settings.InputLanguage.KOREAN &&
        profile.language != com.kingzcheung.xime.settings.InputLanguage.VIETNAMESE)

/** 正在打一个英文（西、德、法、意…）词：光标前是这个词的字母，Shift 键这时是撇号。 */
internal fun typingWord(pending: String): Boolean = pending.lastOrNull()?.isLetter() == true

/**
 * 字母键帽这次显示大写吗（只管显示，送出的字母不变）：韩语的 Shift 是另一个字母，只能看真实按键状态。
 * 「中文键盘字母显示大写」只在中文（非英文模式）时大写，英文照 Shift，一看键帽就知道是中文还是英文。
 */
internal fun letterLabelsUppercase(prefs: KeyboardInputPreferences, ascii: Boolean, profile: com.kingzcheung.xime.settings.InputProfile): Boolean =
    prefs.uppercaseKeyLabels && (ascii || profile.language != com.kingzcheung.xime.settings.InputLanguage.KOREAN) ||
        prefs.chineseUppercaseKeyLabels && !ascii &&
        profile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE

/** 哪个标点键带分词角标：有逗号键放逗号键，只开句号键放句号键，两个都关就没有（first 左、second 右）。 */
internal fun syllableSplitOnPunctuation(active: Boolean, left: SpacePunctuationKey?, right: SpacePunctuationKey?): Pair<Boolean, Boolean> =
    if (!active) false to false else if (left != null) true to false else false to (right != null)

/**
 * 字母键角标里的 '（26 键 F 的下角标）在分词开着时走按键：打拼音时是分词，不再把字母原样上屏再接 '；
 * 没在打拼音时照旧上屏 '。其他角标符号不受影响。
 */
internal fun cornerTypesSeparator(active: Boolean, value: String): Boolean = active && value == SYLLABLE_SEPARATOR

/**
 * 「Shift 键分词」（默认关，B 站评论要的）：只在打拼音时把点按 Shift 换成分词；没在打拼音时、
 * 按住 Shift 打大写、拖到字母上都照旧。生效范围和逗号键分词一样，见 [syllableSplitActive]。
 */
internal fun shiftTapTypesSeparator(active: Boolean, composing: Boolean): Boolean = active && composing
