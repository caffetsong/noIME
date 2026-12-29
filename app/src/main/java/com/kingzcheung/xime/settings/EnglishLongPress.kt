package com.kingzcheung.xime.settings

/**
 * 英文键盘长按字母弹出哪些东西，按分类由用户自己选（他 12-14「英文长按给一个设置页面出什么符号，
 * 主要涉及上下角标符号、数字、各种西欧键盘字母，分类选择」；起因 GitHub 983 想在英文键盘长按出拼音声调）。
 *
 * 目的：英文长按出什么不再写死。默认只开「西欧字母」，结果和 xime.yaml 里 qwerty_en 那张表一模一样（他 12-01 定的：
 * 英文键盘 = 大小写 + à á â ã ä å æ / è é ê ë / ì í î ï / ò ó ô õ ö ø / ù ú û ü / ÿ ç ñ ß），不动设置的人照旧。
 *
 * 规则（[apply]）：
 * - 大小写和不属于任何分类的项（xime.custom.yaml 里自己加的）原样留着，排在最前。
 * - 属于某个分类的项只在这个分类勾着时出现；按下面枚举的顺序接在后面，同一个字符只出一次。
 * - xime.custom.yaml 里给某个键自己写了 long_press 的，那个键照自己写的，不套分类（[KeysConfigHelper.getKeyGesture]）。
 * - 只管英文键盘（英文 ascii、英文单词方案）。中文 26 键（大小写 + 拼音四声 + ø）和西班牙、德、法等语言键盘的长按各有定论，不动。
 * - 所有字母布局都管（26 键、AZERTY 等排列、自建排列、合并键）：数字和数字上下标跟着「位置」走，和角标的数字同一格；
 *   字母类跟着键上的字母走；合并键（qw）每个字母各算一遍。见 [LayoutFeature.ENGLISH_LONG_PRESS_CHOICES]。
 * - 长按弹不弹列表仍由「按键角标的符号和数字」三选一决定（选「滑动＋字母气泡」才弹），这里只管弹出来里面有什么。
 */
enum class EnglishLongPressGroup(val title: String, val sample: String, val defaultOn: Boolean) {
    /** 第一排 q–p 长按出 1–0（和角标数字同一格）。 */
    DIGITS("数字", "第一排 Q→1 … P→0", false),
    /** 拼音四声（GitHub 983）。排在西欧字母前面：两样都开时 a 先出 ā á ǎ à，再出 â ã ä…，声调的顺序不被打乱。 */
    PINYIN_TONES("拼音声调", "ā á ǎ à  ǖ ǘ ǚ ǜ", false),
    /** 西欧语言键盘的字母（法、德、西、葡、意、北欧），就是 12-01 定下的那套，默认开。 */
    WESTERN("西欧字母", "à é ñ ç ß ø", true),
    /** 中东欧、北欧冰岛、土耳其等其余拉丁字母和法语 œ。 */
    MORE_LATIN("更多拉丁字母", "œ ł č ő ş ž", false),
    /** 第一排数字的上标、下标（m²、H₂O），上标在前、下标在后（同符号面板 Xⁿ 页）。 */
    DIGIT_SCRIPTS("数字上下标", "第一排 ¹ ₁ … ⁰ ₀", false),
    /** 字母自己的上标、下标（ᵃ ₐ、ⁿ ₓ），上标在前。没有对应字符的字母（q 没有、很多字母没有下标）不出。 */
    LETTER_SCRIPTS("字母上下标", "ᵃ ₐ  ⁿ ₙ  ˣ ₓ", false);

    /** 这个分类给字母 [letter]（小写 a–z）的字符；[position] 是这个键占的 26 键那一格的字母（数字类用）。 */
    fun itemsFor(letter: Char, position: Char): List<String> = when (this) {
        DIGITS -> EnglishLongPress.digitAt(position)?.let { listOf(it.toString()) }.orEmpty()
        DIGIT_SCRIPTS -> EnglishLongPress.digitAt(position)?.let { d ->
            listOf(EnglishLongPress.SUPERSCRIPT_DIGITS[d - '0'].toString(), EnglishLongPress.SUBSCRIPT_DIGITS[d - '0'].toString())
        }.orEmpty()
        PINYIN_TONES -> EnglishLongPress.PINYIN[letter].orEmpty()
        WESTERN -> EnglishLongPress.WESTERN[letter].orEmpty()
        MORE_LATIN -> EnglishLongPress.MORE_LATIN[letter].orEmpty()
        LETTER_SCRIPTS -> listOfNotNull(EnglishLongPress.SUPERSCRIPT_LETTERS[letter], EnglishLongPress.SUBSCRIPT_LETTERS[letter])
    }
}

object EnglishLongPress {
    /** 存在 KeyboardInputPreferences 里的键：勾着的分类名，逗号分开；没存过 = [DEFAULT]，存的是空串 = 全不勾。 */
    const val PREF_KEY = "english_long_press_groups"

    val DEFAULT: Set<EnglishLongPressGroup> = EnglishLongPressGroup.entries.filter { it.defaultOn }.toSet()

    fun encode(groups: Set<EnglishLongPressGroup>): String =
        EnglishLongPressGroup.entries.filter { it in groups }.joinToString(",") { it.name }

    /** 认不得的名字跳过（以后删了分类、备份来自新版本），null（没存过）是默认。 */
    fun decode(raw: String?): Set<EnglishLongPressGroup> {
        if (raw == null) return DEFAULT
        return raw.split(',').mapNotNull { name -> EnglishLongPressGroup.entries.firstOrNull { it.name == name.trim() } }.toSet()
    }

    fun isValidStored(raw: String): Boolean =
        raw.isEmpty() || raw.split(',').all { name -> EnglishLongPressGroup.entries.any { it.name == name.trim() } }

    private const val FIRST_ROW = "qwertyuiop"
    private const val DIGITS_IN_ROW = "1234567890"
    internal const val SUPERSCRIPT_DIGITS = "⁰¹²³⁴⁵⁶⁷⁸⁹"
    internal const val SUBSCRIPT_DIGITS = "₀₁₂₃₄₅₆₇₈₉"

    /** 26 键第一排那一格的数字（q→1 … p→0），别的格没有。 */
    fun digitAt(position: Char): Char? = FIRST_ROW.indexOf(position).takeIf { it >= 0 }?.let { DIGITS_IN_ROW[it] }

    private fun table(vararg rows: Pair<Char, String>): Map<Char, List<String>> =
        rows.associate { (k, v) -> k to v.split(' ').filter { it.isNotEmpty() } }

    /** 和 xime.yaml qwerty_en 原来那张表逐字一样（顺序也一样），默认结果才和以前相同。 */
    internal val WESTERN: Map<Char, List<String>> = table(
        'a' to "à á â ã ä å æ", 'e' to "è é ê ë", 'i' to "ì í î ï", 'o' to "ò ó ô õ ö ø", 'u' to "ù ú û ü",
        'y' to "ÿ", 'c' to "ç", 'n' to "ñ", 's' to "ß",
    )

    /** 和中文 26 键长按的拼音四声一样（v 键是 ü 和它的四声）。 */
    internal val PINYIN: Map<Char, List<String>> = table(
        'a' to "ā á ǎ à", 'e' to "ē é ě è", 'i' to "ī í ǐ ì", 'o' to "ō ó ǒ ò", 'u' to "ū ú ǔ ù ü", 'v' to "ü ǖ ǘ ǚ ǜ",
    )

    /** 西欧那套以外常用的拉丁字母：法语 œ，冰岛 ð þ ý，中东欧 ą ć č ď đ ę ě ł ľ ń ň ő ř ś š ť ů ű ź ż ž，罗马尼亚 ă ș ț，土耳其 ğ ı ş。 */
    internal val MORE_LATIN: Map<Char, List<String>> = table(
        'a' to "ą ă", 'c' to "ć č", 'd' to "ď đ ð", 'e' to "ę ė", 'g' to "ğ", 'i' to "ı į", 'l' to "ł ľ ĺ",
        'n' to "ń ň", 'o' to "œ ő", 'r' to "ř ŕ", 's' to "ś š ş ș", 't' to "ť ț þ", 'u' to "ů ű ų", 'y' to "ý",
        'z' to "ź ż ž",
    )

    /** Unicode 里字母的上标（修饰字母）；q 没有常用字体都有的上标。 */
    internal val SUPERSCRIPT_LETTERS: Map<Char, String> = "abcdefghijklmnoprstuvwxyz".toList().zip(
        listOf("ᵃ", "ᵇ", "ᶜ", "ᵈ", "ᵉ", "ᶠ", "ᵍ", "ʰ", "ⁱ", "ʲ", "ᵏ", "ˡ", "ᵐ", "ⁿ", "ᵒ", "ᵖ", "ʳ", "ˢ", "ᵗ", "ᵘ", "ᵛ", "ʷ", "ˣ", "ʸ", "ᶻ"),
    ).toMap()

    /** Unicode 里有的字母下标。 */
    internal val SUBSCRIPT_LETTERS: Map<Char, String> = "aehijklmnoprstuvx".toList().zip(
        listOf("ₐ", "ₑ", "ₕ", "ᵢ", "ⱼ", "ₖ", "ₗ", "ₘ", "ₙ", "ₒ", "ₚ", "ᵣ", "ₛ", "ₜ", "ᵤ", "ᵥ", "ₓ"),
    ).toMap()

    /**
     * 按勾着的分类重排一个英文键的长按列表。[key] 是键 id（q，合并键 qw）；[position] 给出键上每个字母占的 26 键那一格
     * （换了排列的 AZERTY、自建排列，数字跟着格走，和角标一样）。勾的就是 [DEFAULT] 时原样返回同一个对象。
     */
    fun apply(config: LongPressConfig?, key: String, groups: Set<EnglishLongPressGroup>,
              position: (Char) -> Char = { it }): LongPressConfig? {
        if (groups == DEFAULT) return config
        val letters = key.lowercase().filter { it in 'a'..'z' }
        if (letters.isEmpty() || letters.length != key.length) return config
        val base = config?.values.orEmpty()
        // 这个键所有分类的字符（不管勾没勾）：列表里属于它们的项由分类决定出不出。
        val categorized = HashSet<String>()
        for (c in letters) for (g in EnglishLongPressGroup.entries) categorized += g.itemsFor(c, position(c))
        val kept = base.filter { it.label !in categorized }
        val seen = kept.mapTo(HashSet()) { it.label }
        val added = buildList {
            for (g in EnglishLongPressGroup.entries) if (g in groups) for (c in letters) for (item in g.itemsFor(c, position(c)))
                if (seen.add(item)) add(GestureDef(label = item, value = item))
        }
        if (kept.isEmpty() && added.isEmpty()) return config
        return LongPressConfig(display = config?.display ?: "bubble", values = kept + added)
    }
}
