package com.kingzcheung.xime.clipboard

/**
 * 剪贴板记录下面那一排可点的小块（他 12-13，参照微信输入法）。
 *
 * 他的目的：复制一大段以后，直接点出里面的一小段上屏，不用再去编辑框里删。
 * 比如「官方网站 https://…」给「官方网站」和链接两块；「0:00 Phone Kisses 2:02 Maybe 4:50 Novocaine」
 * 给三个歌名，时间戳不要。
 *
 * 规则（只看这一条文字，不读词库、不联网，一条记录几毫秒内算完）：
 * - 网址、邮箱、长号码（7 位以上，手机号、单号、卡号）整段一块，不拆开；网址给去掉跟踪参数的干净链接，
 *   号码去掉中间的空格横线（和候选栏剪贴板胶囊的提取项同一套，见 [ClipboardLinkChoices]）。
 * - 时间戳（0:00、12:30、1:02:03）、日期去掉，当分隔。
 * - 其余按换行、中英文标点、连续空格分段。中文一段是一个短语（2–[MAX_HAN] 个字，比如人名、地名、标题）；
 *   英文一段是一个词组（最多 [MAX_WORDS] 个词，比如歌名、vibe coding）。中英夹在一起又很长的一段，只拿出里面的英文词组。
 *   太长的整句不给（那就是原文，点卡片本身就行）。按词细拆中文要读词库、拆不准（11-23 量过），留给长按「分词」。
 * - 冒号前的短标签（电话：、邮箱：）、纯数字短串、单个字、标点不给；和整条原文一样的不给；最多 [MAX_SNIPPETS] 块，
 *   网址、邮箱、长号码这类高价值项排在普通短语前面（同类内部按原文先后），避免被前面的短语挤出两行展示区。
 */
internal object ClipboardSnippets {
    /** 只看前这么多字：很长的一条（文章、日志）后面的部分不拆。电脑 JVM 上 2000 字约 1.5 ms 一条。 */
    const val MAX_TEXT = 1000
    const val MAX_SNIPPETS = 12
    const val MAX_HAN = 12
    const val MAX_WORDS = 6
    /** 冒号前这么短的一段算标签（电话：、Note:）。 */
    private const val MAX_LABEL = 6

    private const val MASK = '\n'
    private val emailPattern = Regex("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", RegexOption.IGNORE_CASE)
    /** 时间戳：0:00、12:30、1:02:03、[02:15.50]；前后不能连着数字或冒号。 */
    private val timePattern = Regex("(?<![0-9:])(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}(?:[.,][0-9]{1,3})?(?![0-9:])")
    /**
     * 分段处：换行、制表、中英文句读和括号引号、连续两个以上空格、前后有空格的横线；英文句号、冒号要后面跟空格或在末尾
     * （v1.16.11、a.b.com、12:30 不在这里断）。
     */
    private val separator = Regex(
        "[\\n\\r\\t\\u2028\\u2029]|[，。；：！？、,;!?|｜／·•…—–()（）\\[\\]【】「」『』《》<>〈〉“”\"‘’〔〕{}]|\\s{2,}|\\s[-~～]\\s|[.:](?=\\s|$)")
    /** 段首的列表记号：1. 2) ① - * # ；数字后紧跟小数点+数字（1.28、8.25）不当作列表序号。 */
    private val listMarker = Regex("^(?:[0-9]{1,3}(?:\\.(?![0-9])|[)、])|[①-⑳]|[-*#>]+)\\s*")
    private val hanPattern = Regex("\\p{script=Han}")
    private val latinPhrase = Regex("[A-Za-z][A-Za-z0-9'’&+.\\-]*(?:\\s+[A-Za-z0-9][A-Za-z0-9'’&+.\\-]*)*")

    private const val PRIORITY_LINK = 0
    private const val PRIORITY_EMAIL = 1
    private const val PRIORITY_NUMBER = 2
    private const val PRIORITY_PHRASE = 3

    private data class Found(val at: Int, val text: String, val priority: Int = PRIORITY_PHRASE)

    /** 拆过的记最近 [CACHE_SIZE] 条：重开面板、滚回来时直接给，卡片高度不跳。 */
    private const val CACHE_SIZE = 200
    private val cache = object : LinkedHashMap<String, List<String>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > CACHE_SIZE
    }

    /** 拆过的直接给；没拆过的为 null（面板放到后台线程拆，[of] 会记下）。 */
    fun cached(text: String): List<String>? = synchronized(cache) { cache[text] }

    /** 同 [split]，并记进缓存。 */
    fun of(text: String): List<String> = cached(text) ?: split(text).also { synchronized(cache) { cache[text] = it } }

    /** 这条剪贴板文字能拆出的小块；拆不出（或只拆出原文本身）时为空，卡片下面就不画那一排。 */
    internal fun split(text: String): List<String> {
        val whole = text.trim()
        if (whole.length < 4) return emptyList()
        val chars = text.take(MAX_TEXT).toCharArray()
        val found = mutableListOf<Found>()
        fun mask(range: IntRange) { for (i in range) if (i < chars.size) chars[i] = MASK }
        fun current() = String(chars)

        // 1. 整段保留的：网址、邮箱、长号码。先找到先挖掉，后面的规则看不到它们。
        ClipboardLinkChoices.linkPattern.findAll(current()).forEach { match ->
            // 链接后面直接接中文（「https://a.com/x里有…」）：中文不算链接。
            val raw = match.value.takeWhile { !hanPattern.matches(it.toString()) }
            val link = ClipboardLinkChoices.trimTrailing(raw)
            if (link.length > 4) found += Found(match.range.first, ClipboardLinkChoices.cleanLink(link), PRIORITY_LINK)
            mask(match.range.first until match.range.first + raw.length)
        }
        emailPattern.findAll(current()).forEach { match ->
            found += Found(match.range.first, match.value, PRIORITY_EMAIL)
            mask(match.range)
        }
        // 2. 日期、时间戳：不给，当分隔。日期要在号码之前去掉，不然 2024-12-13 会连成一串假号码。
        ClipboardLinkChoices.datePattern.findAll(current()).forEach { mask(it.range) }
        timePattern.findAll(current()).forEach { mask(it.range) }
        ClipboardLinkChoices.numberPattern.findAll(current()).forEach { match ->
            val value = match.value
            val digits = value.count { it.isDigit() }
            if (digits >= 7) {
                found += Found(match.range.first, (if (value.startsWith('+')) "+" else "") + value.filter { it.isDigit() }, PRIORITY_NUMBER)
                mask(match.range)
            }
        }

        // 3. 其余按分隔切段，每段看是中文短语还是英文词组。
        var start = 0
        val rest = current()
        // 「电话：」「邮箱：」「Title:」这种冒号前的短标签不给，给的是冒号后面的内容。
        fun take(from: Int, to: Int, label: Boolean = false) {
            if (to <= from) return
            if (label && rest.substring(from, to).trim().length <= MAX_LABEL) return
            val raw = rest.substring(from, to)
            val lead = raw.length - raw.trimStart().length
            val body = raw.trim()
            val marker = listMarker.find(body)?.value?.length ?: 0
            val piece = body.substring(marker).trim()
            if (piece.isNotEmpty()) phrases(piece, from + lead + marker, found)
        }
        separator.findAll(rest).forEach { match ->
            take(start, match.range.first, label = match.value == "：" || match.value == ":")
            start = match.range.last + 1
        }
        take(start, rest.length)

        return found.sortedWith(compareBy<Found>({ it.priority }, { it.at })).map { it.text.trim() }
            .filter { it.isNotEmpty() && it != whole }.distinct().take(MAX_SNIPPETS)
    }

    /** 英文一块至少两个字母（Maybe、vibe coding），或一个字母带数字凑够三个（v1.16、A12）；单个字母不给。 */
    private fun worthy(value: String): Boolean {
        val letters = value.count { it in 'A'..'Z' || it in 'a'..'z' }
        return letters >= 2 || (letters == 1 && value.count { it.isLetterOrDigit() } >= 3)
    }

    /** 一段文字里能给的：短的中文短语、短的英文词组整段给；中英夹杂的长段只给里面的英文词组。 */
    private fun phrases(piece: String, at: Int, into: MutableList<Found>) {
        val han = hanPattern.findAll(piece).count()
        val letters = piece.count { it.isLetter() }
        if (letters == 0) return
        if (han == 0) {
            val words = piece.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size <= MAX_WORDS && worthy(piece)) into += Found(at, piece)
            return
        }
        if (han >= 2 && piece.length <= MAX_HAN) {
            into += Found(at, piece)
            return
        }
        // 只有中文（夹着空格、数字）的长段按空格再分一次（「张三 李四 王五」）；整句不给。
        if (piece.none { it in 'A'..'Z' || it in 'a'..'z' }) {
            if (!piece.contains(' ')) return
            var offset = 0
            piece.split(' ').forEach { part ->
                val trimmed = part.trim()
                if (trimmed.isNotEmpty()) phrases(trimmed, at + piece.indexOf(part, offset), into)
                offset += part.length + 1
            }
            return
        }
        // 中英夹杂的长段：只拿英文词组（「我在用 vibe coding 写代码」给 vibe coding）。
        latinPhrase.findAll(piece).forEach { match ->
            val value = match.value.trimEnd('.', '-')
            val words = value.split(Regex("\\s+")).size
            if (worthy(value) && words <= MAX_WORDS) into += Found(at + match.range.first, value)
        }
    }
}
