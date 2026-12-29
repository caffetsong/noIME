package com.kingzcheung.xime.settings

import java.io.BufferedReader
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.Normalizer

/**
 * Plain-text word lists as other input methods export them, one word per line:
 * `词 拼音`, `拼音 词` (Sogou/QQ exports, `'ni'hao 你好`), `词<TAB>pin yin<TAB>权重` (Rime), `你好<TAB>ni'hao'<TAB>1`
 * (Baidu), `你好(ni|hao) 20000` (Baidu mobile), `nihao<TAB>你好<TAB>zh-CN` (Gboard's dictionary.txt), Rime user
 * dictionary snapshots (`ni hao<TAB>你好<TAB>c=3 d=0.9 t=12`). Fields are
 * separated by tabs, spaces or commas; pinyin may be written with spaces, apostrophes or run
 * together (nihao). A count column of another input method is ignored: those words get the same weight as SCEL
 * imports. A Rime .dict.yaml keeps its own weight column (#773), read by the `columns:` of its header (default text,
 * code, weight); a line without a weight gets 100. The Frost Fcitx5 export uses a recognizable
 * linear frequency scale. Ordinary Fcitx5 scores and other plain-text counts remain unscaled.
 * Lines without pinyin are skipped and counted, unless an [Annotator] reads them from the built-in dictionary. UTF-8, UTF-16 (with BOM) and GB18030 are read.
 * A line without Chinese characters is an English word (`Ame`, `Team Spirit`, `Ame<TAB>ame<TAB>100`): its text
 * before the first tab, kept as written, goes to the English candidates of every keyboard.
 * Tone marks are read too (万象 writes `阿爸<TAB>ā bà<TAB>716`). The file is read line by line, never whole: 万象's base
 * list is 49 MB with 1.49 million words (11-03: the old 16 MB in-memory read refused it).
 */
object TxtCellDictionary {
    private val letters = Regex("[a-zv' ]+")

    const val MAX_BYTES = 128 * 1024 * 1024
    const val MAX_ENTRIES = 2_000_000

    /**
     * [stroke]：笔画词库的词（「词 笔画编码」，没有拼音），只给笔画方案用（[StrokeCellDictionary]）。
     * [annotated]：没写拼音、按内置词库注上的词（已算在 [count] 里）；[known]：内置词库里本来就有的单字，不重复导入。
     */
    data class Summary(val count: Int, val skipped: Int, val english: List<String>, val stroke: Int = 0,
        val annotated: Int = 0, val known: Int = 0, val mixed: Int = 0)

    /** 没写拼音的词按内置词库注音（[PinyinAnnotation]）：给要查的文字，返回它们在词库里的读音。 */
    fun interface Annotator {
        fun readings(wanted: Set<String>): Map<String, String>
        fun rareReadings(missing: Set<String>): Map<String, String> = emptyMap()
    }

    fun parse(bytes: ByteArray): ScelDictionary.Parsed {
        require(bytes.size <= MAX_BYTES) { "词库超过 128 MB，请拆分后导入" }
        val entries = ArrayList<DictEntry>()
        val mixed = ArrayList<DictEntry>()
        val summary = read({ bytes.inputStream() }, mixed = { mixed += it }) { entries += it }
        // 这条路不存笔画词（只有 installFile 存），只有笔画编码时照旧报没读到词，不装一个空词库。
        require(entries.isNotEmpty() || summary.english.isNotEmpty() || mixed.isNotEmpty()) {
            "没有读到带拼音的词条（每行“词 拼音”或“拼音 词”）"
        }
        return ScelDictionary.Parsed("", entries, summary.skipped, summary.english, mixed)
    }

    /**
     * Streams the file twice (encoding and Rime header check, then the words). [sink] gets each word and pinyin
     * once, in file order. Duplicates are found by a 64-bit key, so 1.5 million words take 16 MB, not a map of all.
     * A line with no pinyin but a stroke code (`猫娘 pz`, h s p n z) goes to [stroke] once instead of being skipped.
     * Mixed Latin+Han words with an explicit code (`U盘\tu pan`, `B站\tb zhan`) go to [mixed] once.
     */
    fun read(open: () -> InputStream, stroke: (String) -> Unit = {}, annotator: Annotator? = null,
             mixed: (DictEntry) -> Unit = {}, sink: (DictEntry) -> Unit): Summary {
        val (charset, bom) = charset(open)
        // A Rime .dict.yaml: only the entries after its header, the first "..." line after line one.
        var header = -1
        val headerLines = ArrayList<String>()
        lines(open, charset, bom) { index, line ->
            // librime DictSettings::LoadDictHeader trims the right edge before testing the marker.
            if (header < 0 && index > 0 && line.startsWith("...") && line.trimEnd() == "...") header = index
            if (header < 0 && headerLines.size < 1000) headerLines += line
        }
        val columns = if (header >= 0) rimeColumns(headerLines) else null
        val frost = columns == null && isFrostExport(headerLines)
        val seen = LongSet()
        val english = LinkedHashSet<String>()
        // 没有 tab 的英文行：行尾用空格隔开的数字可能是词频列（life 0），读完按整份文件判断（[withoutCountColumn]）。
        val spaced = HashSet<String>()
        val strokeSeen = LongSet()
        val mixedSeen = LongSet()
        var skipped = 0
        // 有 [annotator] 时，读不出拼音的中文词和单字先记下，读完再按内置词库一起注音（11-26）。
        val pending = LinkedHashSet<String>()
        val singleCodes = HashMap<String, String>()
        // Rime 词典自己写的权重（#773）：没写拼音、读完才注音的词也带着。
        val pendingWeights = HashMap<String, Int>()
        lines(open, charset, bom) { index, raw ->
            if (index <= header) return@lines
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@lines
            val userdb = if (columns == null && !frost) userdbRow(raw) else null
            if (userdb != null) {
                if (userdb.deleted) return@lines
                if (userdb.english != null) {
                    englishWord(userdb.english)?.let { english += it } ?: run { skipped++ }
                    return@lines
                }
            }
            val effectiveRaw = userdb?.line ?: raw
            val effectiveTrimmed = userdb?.line ?: trimmed
            val latin = if (userdb != null) null else englishWord(effectiveTrimmed)
            if (latin != null) { english += latin; if ('\t' !in effectiveTrimmed) spaced += latin; return@lines }
            val row = if (frost) frostRow(effectiveTrimmed) else columns?.let { rimeRow(effectiveRaw, it) }
            // Rime 行只看词和拼音两列，权重、stem 等列不混进拼音；显式写了编码和权重的 Rime 单字保留自身权重（不拿默认 100 顶生僻字）。
            val line = row?.line ?: effectiveTrimmed
            val weight = row?.weight ?: DEFAULT_WEIGHT
            val explicitRimeSingle = columns != null && columns.code >= 0 && row?.weight != null
            val entry = if (frost && row != null) {
                // Avoid splitting all three columns again on the ~1.9 million standard rows.
                val space = line.indexOf(' ')
                val text = line.substring(0, space)
                if (text.isDictionaryHanWord()) {
                    val code = line.substring(space + 1)
                    if (code.all { it in 'a'..'z' || it == '\'' })
                        syllables(code, text.codePointLength())?.let { DictEntry(text, it, weight) }
                    else parseLine(line, weight)
                } else null
            } else parseLine(line, weight, minChars = if (explicitRimeSingle) 1 else 2)
            if (entry == null) {
                val mixedWord = mixedEntry(line, weight)
                if (mixedWord != null) {
                    if (mixedSeen.add(key(mixedWord.word, mixedWord.code))) mixed(mixedWord)
                    require(seen.size + pending.size + english.size + strokeSeen.size + mixedSeen.size <= MAX_ENTRIES) {
                        "词库超过 200 万条词语，请拆分后导入"
                    }
                    return@lines
                }
                val strokeWord = strokeWord(line)
                if (strokeWord != null) {
                    if (strokeSeen.add(key(strokeWord, "\u0001"))) stroke(strokeWord)
                    return@lines
                }
                val text = if (annotator == null) null else chineseText(line)
                if (text == null) { skipped++; return@lines }
                pending += text
                if (weight != DEFAULT_WEIGHT && text !in pendingWeights) pendingWeights[text] = weight
                if (text.codePointLength() == 1) singleCode(line, text)?.let { singleCodes[text] = it }
                require(seen.size + pending.size + english.size + strokeSeen.size + mixedSeen.size <= MAX_ENTRIES) {
                    "词库超过 200 万条词语，请拆分后导入"
                }
                return@lines
            }
            if (seen.add(key(entry.word, entry.code))) sink(entry)
            require(seen.size + english.size + strokeSeen.size + mixedSeen.size <= MAX_ENTRIES) {
                "词库超过 200 万条词语，请拆分后导入"
            }
        }
        var annotated = 0
        var known = 0
        if (pending.isNotEmpty() && annotator != null) {
            val wanted = PinyinAnnotation.wanted(pending)
            val readings = annotator.readings(wanted)
            // 只给缺读音的词补单字音。带拼音的单字仍按主词库去重，不误删用户手动补的生僻字。
            val missing = wanted.filterTo(HashSet()) { it.codePointLength() == 1 && it !in readings }
            val rare = if (missing.isEmpty()) emptyMap() else annotator.rareReadings(missing)
            for (text in pending) {
                // 单字：内置词库里有的不再导入一份（导入的权重会把生僻读音、生僻字顶上来）；没有的照文件写的拼音导入。
                val code = if (text.codePointLength() == 1) {
                    if (text in readings) { known++; continue }
                    singleCodes[text]
                } else PinyinAnnotation.annotate(text, readings, rare)?.also { annotated++ }
                if (code == null) { skipped++; continue }
                if (seen.add(key(text, code))) sink(DictEntry(text, code, pendingWeights[text] ?: DEFAULT_WEIGHT))
            }
        }
        require(seen.size > 0 || english.isNotEmpty() || strokeSeen.size > 0 || mixedSeen.size > 0 || known > 0) {
            "没有读到带拼音或笔画编码的词条（每行“词 拼音”“拼音 词”或“词 笔画编码”）"
        }
        return Summary(seen.size, skipped, withoutCountColumn(english.toList()) { it in spaced }, strokeSeen.size,
            annotated, known, mixedSeen.size)
    }

    /** 英文行尾用空格隔开的整数（`life 0`、`the 23135851` 的词频列）。 */
    private val countTail = Regex(" [0-9]{1,18}$")

    /**
     * 12-19 群友：导入的词库每行写成「词 权重」（`life 0`），英文补全就出「life 0」。行尾的数字是词频列还是词的一部分
     * （RTX 4090、Llama 3、Dota 2），一行看不出来，按整份文件看：至少 5 行、且过半的英文行都以「空格+整数」结尾，
     * 这份文件就写了词频列，每行末尾的数字都去掉；否则原样保留。[spaced]：这一行的数字只用空格隔开（tab 分列的行，
     * 权重本来就在 tab 后面，不会进词里）。导入时和读已导入的英文词（[CellDictionaryStore.englishWords]）用同一条。
     */
    fun withoutCountColumn(words: List<String>, spaced: (String) -> Boolean = { true }): List<String> {
        val counted = words.count { spaced(it) && countTail.containsMatchIn(it) }
        if (counted < 5 || counted * 2 <= words.size) return words
        return words.mapNotNull { word ->
            if (!spaced(word) || !countTail.containsMatchIn(word)) word
            else englishWord(word.replace(countTail, ""))
        }.distinct()
    }

    /** 行里的中文词（一到 32 个字），没有是 null。 */
    private fun chineseText(line: String): String? =
        line.split('\t', ' ', ',', '，', '(', ')', '|').firstOrNull { it.isDictionaryHanWord(min = 1) }

    /** 单字行写的拼音（`沢 ze`），读不出一个音节是 null。 */
    private fun singleCode(line: String, text: String): String? {
        val fields = line.split('\t', ' ', ',', '，', '(', ')', '|').filter { it.isNotEmpty() && !notPinyin.matches(it) }
        val pinyin = toneless(fields.filter { it != text && it.any(Char::isLetter) }.joinToString(" ").lowercase())
            .replace('ü', 'v').replace("u:", "v")
        if (pinyin.isEmpty() || !letters.matches(pinyin)) return null
        return syllables(pinyin, 1)
    }

    private val latin = Regex("[A-Za-z0-9][A-Za-z0-9 '._&+-]{0,62}")

    /** 搜狗格式的编码一列：每个字母前一个撇号（`'a'b'o'u't`）。 */
    private val spelledCode = Regex("(?:'[A-Za-z0-9]+)+")

    /**
     * 英文词带着搜狗格式的编码（#560，深蓝词库转换的 `'a'b'o'u't about`，或词在前 `about 'a'b'o'u't`）：
     * 编码的字母和词一样时只要词，不把编码当成词的一部分。别的行原样返回。
     */
    internal fun withoutSpelledCode(line: String): String {
        val parts = line.trim().split(Regex("[ \t]+"), limit = 2)
        if (parts.size != 2) return line
        val (code, word) = when {
            spelledCode.matches(parts[0]) -> parts[0] to parts[1]
            else -> parts[1].substringAfterLast(' ').let { tail ->
                if (!spelledCode.matches(tail)) return line
                tail to (parts[0] + " " + parts[1]).removeSuffix(tail).trim()
            }
        }
        return word.takeIf { it.isNotEmpty() && CellDictionaryEnglish.letters(code) == CellDictionaryEnglish.letters(it) } ?: line
    }

    /** The English word of a line without Chinese characters, or null. A bare number or one letter is no word. */
    internal fun englishWord(line: String): String? {
        if (line.any { it.code > 0x7f }) return null
        val text = withoutSpelledCode(line).substringBefore('\t').trim().replace(Regex(" +"), " ")
        if (!latin.matches(text) || text.none(Char::isLetter)) return null
        return text.takeIf { CellDictionaryEnglish.letters(it).length >= 2 }
    }

    /** Columns that are no pinyin: Gboard's language (`zh-CN`), Rime user dictionary stats (`c=3 d=0.9 t=12`). */
    private val notPinyin = Regex("[a-z]{2,3}[-_][A-Za-z]{2,4}|[a-z]=.*|[+-]?[0-9]+(?:\\.[0-9]+)?[eE][+-]?[0-9]+")
    private val userdbStats = Regex("""c=(-?\d+)(?:\s+[a-z]=[^\s]+)*""")
    private val mixedCode = Regex("[a-z0-9' ]+")
    private const val USERDB_ENCODED_PREFIX = "\u007Fenc\u001F"

    private data class UserdbRow(val line: String? = null, val english: String? = null, val deleted: Boolean = false)

    /**
     * Rime 用户词典快照（`*.userdb.txt`）的一行：`编码<TAB>词<TAB>c=次数 d=… t=…`（也兼容词在前、编码在后）。
     * - `c < 0` 是用户删掉的词条，跳过不再导入；
     * - 纯英文/ASCII 词条按实际词那一列取（避免把标准 userdb 第一列的小写编码当成词）。
     */
    private fun userdbRow(raw: String): UserdbRow? {
        val fields = raw.split('\t')
        if (fields.size != 3) return null
        val stats = userdbStats.matchEntire(fields[2].trim()) ?: return null
        val commits = stats.groupValues[1].toIntOrNull()
        if (commits != null && commits < 0) return UserdbRow(deleted = true)
        val col0 = fields[0].removePrefix(USERDB_ENCODED_PREFIX)
        val col1 = fields[1]
        val c0Han = col0.containsHan()
        val c1Han = col1.containsHan()
        if (!c0Han && !c1Han) {
            // Rime 导出的编码列末尾通常带一个空格；词在前时 col1 带尾空格、col0 不带，否则按标准「编码<TAB>词」取 col1。
            val word = if (col1.endsWith(' ') && !col0.endsWith(' ')) col0.trim() else col1.trim()
            return UserdbRow(english = word)
        }
        val text = if (c0Han && !c1Han) col0.trim() else col1.trim()
        val code = if (c0Han && !c1Han) col1.trim() else col0.trim()
        if (text.isEmpty() || code.isEmpty()) return UserdbRow(line = text)
        return UserdbRow(line = "$text\t$code")
    }

    private fun String.containsHan(): Boolean {
        var i = 0
        while (i < length) {
            val cp = codePointAt(i)
            if (isDictionaryHan(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun String.isMixedHanWord(): Boolean {
        var count = 0
        var hasHan = false
        var hasAsciiAlnum = false
        var i = 0
        while (i < length) {
            val cp = codePointAt(i)
            val han = isDictionaryHan(cp)
            val alnum = cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || cp in '0'.code..'9'.code
            val allowedPunct = cp == '-'.code || cp == '_'.code || cp == '+'.code || cp == '.'.code || cp == '\''.code
            if (!han && !alnum && !allowedPunct) return false
            if (han) hasHan = true
            if (alnum) hasAsciiAlnum = true
            if (++count > 32) return false
            i += Character.charCount(cp)
        }
        return count >= 2 && hasHan && hasAsciiAlnum
    }

    /**
     * 带显式编码的中英混合词（如 Rime userdb / dict.yaml 里的 `U盘\tu pan`、`I盘\ti pan`、`B站\tb zhan`）。
     * 中文主词库包不认单字母音节（u/i/b），交由中英混输词表（[CellDictionaryEnglish]）承载。
     */
    internal fun mixedEntry(line: String, weight: Int = DEFAULT_WEIGHT): DictEntry? {
        val parts = (if ('\t' in line) line.split('\t') else line.split(' ', ',', '，'))
            .map(String::trim)
            .filter { it.isNotEmpty() && !notPinyin.matches(it) }
        val word = parts.firstOrNull { it.isMixedHanWord() } ?: return null
        val rawCode = parts.filter { it != word && !number.matches(it) && it.any(Char::isLetter) }
            .joinToString(" ")
        if (rawCode.isEmpty()) return null
        val normalized = toneless(rawCode.lowercase()).replace('ü', 'v').replace("u:", "v")
        if (!mixedCode.matches(normalized)) return null
        val typed = CellDictionaryEnglish.letters(normalized)
        if (typed.length !in 2..32 || typed.none { it in 'a'..'z' }) return null
        return DictEntry(word, typed, weight)
    }

    internal fun parseLine(line: String, weight: Int = DEFAULT_WEIGHT, minChars: Int = 2): DictEntry? {
        // Baidu mobile writes `你好(ni|hao) 20000`.
        val fields = line.split('\t', ' ', ',', '，', '(', ')', '|').filter { it.isNotEmpty() && !notPinyin.matches(it) }
        val text = fields.firstOrNull { it.isDictionaryHanWord(min = minChars) }
        if (text == null) return symbolPinyinLine(line, weight)
        val pinyin = toneless(fields.filter { it != text && it.any(Char::isLetter) }
            .joinToString(" ").lowercase()).replace('ü', 'v').replace("u:", "v")
        if (pinyin.isEmpty() || !letters.matches(pinyin)) return null
        val code = syllables(pinyin, text.codePointLength()) ?: return null
        return DictEntry(text, code, weight)
    }

    /**
     * 符号词条（#1247，如 Unicode 易经卦符 U+4DC0–U+4DFF `䷀\tqian wei tian`）：
     * 词列为非 ASCII Unicode 符号串（1–16 个码点、含符号字符、不含 ASCII 字母/数字/空白），
     * 编码列为明确以空格或撇号分隔的 1–16 个有效拼音音节；允许单符号对应多音节拼音。
     */
    internal fun symbolPinyinLine(line: String, weight: Int = DEFAULT_WEIGHT): DictEntry? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith('#')) return null
        val columns = trimmed.split('\t').map { it.trim() }.filter { it.isNotEmpty() }
        val (text, rawCode) = if (columns.size >= 2) {
            columns[0] to columns[1]
        } else {
            val split = trimmed.split(Regex("[ \t]+"), limit = 2)
            if (split.size < 2) return null
            split[0] to split[1]
        }
        if (!isDictionarySymbolWord(text)) return null
        val normalized = toneless(rawCode.lowercase()).replace('ü', 'v').replace("u:", "v")
        if (normalized.isEmpty() || !letters.matches(normalized)) return null
        val given = normalized.split(' ', '\'').filter { it.isNotEmpty() }
            .map { if (it == "lue" || it == "nue") it.replace('u', 'v') else it }
        if (given.size !in 1..16 || !given.all { it in SYLLABLES }) return null
        return DictEntry(text, given.joinToString(" "), weight)
    }

    private fun isDictionarySymbolWord(text: String): Boolean {
        if (text.isEmpty()) return false
        var count = 0
        var hasSymbol = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            count++
            // 汉字、字母是字（OTHER_LETTER）：「张三★ zhang」这类混着字的行不当符号词收，读音和字数对不上。
            if (count > 16 || cp < 0x80 || Character.isWhitespace(cp) || Character.isISOControl(cp) || Character.isLetter(cp)) return false
            val type = Character.getType(cp)
            if (type == Character.OTHER_SYMBOL.toInt() || type == Character.MATH_SYMBOL.toInt() ||
                type == Character.CURRENCY_SYMBOL.toInt() || type == Character.MODIFIER_SYMBOL.toInt() ||
                cp in 0x4DC0..0x4DFF) {
                hasSymbol = true
            }
        }
        return hasSymbol
    }

    /** 没写权重的词（别的输入法的词频列不读，SCEL 也一样）。 */
    const val DEFAULT_WEIGHT = 100

    // gaboolic/rime-frost, others/program/release/generate_dict_for_fcitx5.py:
    // freq / 15184272, not the logarithmic score of generic Fcitx5 dictionaries.
    private const val FROST_SCALE = 15_184_272

    /** Identify the file from several distinct nontrivial ratios, never from arbitrary decimals or 0/1. */
    private fun isFrostExport(sample: List<String>): Boolean {
        val weights = HashSet<Int>()
        var rows = 0
        var matching = 0
        for (raw in sample) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            rows++
            val row = frostRow(line) ?: continue
            val weight = row.weight ?: continue
            val space = row.line.indexOf(' ')
            if (!row.line.substring(0, space).isDictionaryHanWord() ||
                row.line.indexOf('\'', space + 1) < 0) continue
            matching++
            // 0.5, 0.25 and 0.125 also land on integer counts. Require the precision of the export.
            if (weight in 1 until FROST_SCALE && line.length - row.line.length > 12) weights += weight
        }
        return weights.size >= 3 && matching * 10 >= rows * 9
    }

    private fun frostRow(line: String): RimeRow? {
        val end = line.lastIndexOf(' ')
        if (end <= 0 || line.length - end !in 2..33) return null
        val space = line.indexOf(' ')
        if (space <= 0 || end <= space + 1 || line.indexOf(' ', space + 1) != end) return null
        val fraction = line.substring(end + 1)
        if (fraction.any { it !in '0'..'9' && it != '.' && it != 'e' && it != 'E' && it != '-' && it != '+' }) return null
        val scaled = (fraction.toDoubleOrNull() ?: return null) * FROST_SCALE
        if (scaled !in 0.0..FROST_SCALE.toDouble()) return null
        val weight = (scaled + 0.5).toInt()
        if (kotlin.math.abs(scaled - weight) > 1e-6) return null
        return RimeRow(line.substring(0, end), weight)
    }

    /** Rime 词典的列（表头 `columns:`），没写时是 text、code、weight。 */
    internal data class RimeColumns(val text: Int, val code: Int, val weight: Int)

    internal fun rimeColumns(header: List<String>): RimeColumns {
        var names: List<String>? = null
        for ((i, raw) in header.withIndex()) {
            val line = raw.substringBefore('#').trimEnd()
            if (!line.startsWith("columns:")) continue
            val inline = line.removePrefix("columns:").trim()
            names = if (inline.startsWith("[")) inline.trim('[', ']').split(',').map { it.trim().trim('"', '\'') }
            else header.asSequence().drop(i + 1).map { it.substringBefore('#').trim() }
                .filter { it.isNotEmpty() }.takeWhile { it.startsWith("-") }
                .map { it.removePrefix("-").trim().trim('"', '\'') }.toList()
            break
        }
        val list = names?.takeIf { "text" in it } ?: return RimeColumns(0, 1, 2)
        return RimeColumns(list.indexOf("text"), list.indexOf("code"), list.indexOf("weight"))
    }

    internal class RimeRow(val line: String, val weight: Int?)

    /** Rime 的一行（只用 tab 分列）：词和拼音拼回「词<TAB>拼音」，权重另给；没有 text 列的行是 null。 */
    internal fun rimeRow(raw: String, columns: RimeColumns): RimeRow? {
        val fields = raw.split('\t')
        val text = fields.getOrNull(columns.text)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val code = if (columns.code >= 0) fields.getOrNull(columns.code)?.trim().orEmpty() else ""
        val weight = if (columns.weight >= 0) rimeWeight(fields.getOrNull(columns.weight)?.trim().orEmpty()) else null
        return RimeRow(if (code.isEmpty()) text else "$text\t$code", weight)
    }

    private val number = Regex("\\d{1,18}(?:\\.\\d+)?")

    /** Rime 权重：整数原样，小数四舍五入；百分数（相对预设词表，导入的词库不带预设词表）和别的写法当没写。 */
    internal fun rimeWeight(value: String): Int? {
        if (!number.matches(value)) return null
        return value.toBigDecimal().setScale(0, java.math.RoundingMode.HALF_UP)
            .min(Int.MAX_VALUE.toBigDecimal()).toInt()
    }

    private val strokeCode = Regex("[hspnz']+")

    /**
     * 笔画词库的一行（11-19 贡献者）：词后面（或前面）跟 h s p n z 笔画编码，每字首笔（`猫娘 pz`）、整串笔画或用 ' 隔开都行，
     * 词频数字不读。拼音读不出来时才这样认。返回词，不是笔画行返回 null。编码不留：用的时候按笔画码表现算（[StrokeCellDictionary]）。
     */
    internal fun strokeWord(line: String): String? {
        val fields = line.split('\t', ' ', ',', '，').filter { it.isNotEmpty() }
        val text = fields.firstOrNull { it.isDictionaryHanWord() } ?: return null
        val codes = fields.filter { it != text && it.any(Char::isLetter) }
        if (codes.isEmpty() || !codes.all { strokeCode.matches(it.lowercase()) }) return null
        return text
    }

    /** Space-separated syllables, one per character, or null when the pinyin does not spell them. */
    internal fun syllables(pinyin: String, count: Int): String? {
        // Rime spells 略/虐 lve/nve.
        val given = pinyin.split(' ', '\'').filter { it.isNotEmpty() }
            .map { if (it == "lue" || it == "nue") it.replace('u', 'v') else it }
        if (given.size == count && given.all { it in SYLLABLES }) return given.joinToString(" ")
        // Run together (nihao) or partly separated: split the letters into exactly `count` syllables.
        val run = given.joinToString("")
        val split = Array(count + 1) { arrayOfNulls<List<String>>(run.length + 1) }
        split[0][0] = emptyList()
        for (n in 0 until count) for (start in 0 until run.length) {
            val head = split[n][start] ?: continue
            for (end in start + 1..minOf(run.length, start + 6)) {
                val syllable = run.substring(start, end)
                if (syllable in SYLLABLES && split[n + 1][end] == null) split[n + 1][end] = head + syllable
            }
        }
        return split[count][run.length]?.joinToString(" ")
    }

    private val marks = Regex("\\p{Mn}+")

    /** ā bà → a ba, lǜ/lǚ → lv. Plain pinyin passes through untouched. */
    internal fun toneless(pinyin: String): String {
        if (pinyin.all { it.code < 0x80 }) return pinyin
        return Normalizer.normalize(pinyin, Normalizer.Form.NFD).replace("u\u0308", "v").replace(marks, "")
    }

    /** UTF-16 and UTF-8 by their BOM; otherwise UTF-8 when the whole file decodes as UTF-8, else GB18030. */
    private fun charset(open: () -> InputStream): Pair<Charset, Int> {
        val head = open().use { input -> ByteArray(3).let { it.copyOf(input.readNBytesCompat(it)) } }
        val b = head.map { it.toInt() and 255 }
        return when {
            b.size >= 2 && b[0] == 0xFF && b[1] == 0xFE -> Charsets.UTF_16LE to 2
            b.size >= 2 && b[0] == 0xFE && b[1] == 0xFF -> Charsets.UTF_16BE to 2
            b.size >= 3 && b[0] == 0xEF && b[1] == 0xBB && b[2] == 0xBF -> Charsets.UTF_8 to 3
            else -> try { lines(open, Charsets.UTF_8, 0) { _, _ -> }; Charsets.UTF_8 to 0 }
                catch (_: CharacterCodingException) { Charset.forName("GB18030") to 0 }
        }
    }

    private fun InputStream.readNBytesCompat(buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val count = read(buffer, total, buffer.size - total)
            if (count < 0) break
            total += count
        }
        return total
    }

    /** Strict decoding: a byte that does not fit [charset] throws instead of becoming a replacement character. */
    private inline fun lines(open: () -> InputStream, charset: Charset, skip: Int, action: (Int, String) -> Unit) {
        open().use { input ->
            var skipped = 0L
            while (skipped < skip) { val n = input.skip(skip - skipped); if (n <= 0) break; skipped += n }
            val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            BufferedReader(java.io.InputStreamReader(input, decoder), 1 shl 16).use { reader ->
                var index = 0
                while (true) action(index++, reader.readLine() ?: break)
            }
        }
    }

    /** FNV-1a over word, tab and pinyin. */
    private fun key(word: String, code: String): Long {
        var hash = -0x340d631b7bdddcdbL
        for (c in word) hash = (hash xor c.code.toLong()) * 0x100000001b3L
        hash = (hash xor '\t'.code.toLong()) * 0x100000001b3L
        for (c in code) hash = (hash xor c.code.toLong()) * 0x100000001b3L
        return hash
    }

    /** Open-addressing set of 64-bit keys (0 is the empty slot, so key 0 is stored as 1). */
    internal class LongSet {
        private var slots = LongArray(1 shl 12)
        var size = 0
            private set

        fun add(value: Long): Boolean {
            val key = if (value == 0L) 1L else value
            if ((size + 1) * 4L > slots.size * 3L) {
                val old = slots
                slots = LongArray(old.size * 2)
                for (slot in old) if (slot != 0L) insert(slots, slot)
            }
            return insert(slots, key).also { if (it) size++ }
        }

        private fun insert(table: LongArray, key: Long): Boolean {
            val mask = table.size - 1
            val mixed = key * -0x61c8864680b583ebL
            var at = (mixed xor (mixed ushr 32)).toInt() and mask
            while (true) {
                val slot = table[at]
                if (slot == 0L) { table[at] = key; return true }
                if (slot == key) return false
                at = (at + 1) and mask
            }
        }
    }

    private val SYLLABLES = ("a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu ca cai can " +
        "cang cao ce cei cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui " +
        "chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu " +
        "dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fiao fo fou fu ga gai gan gang gao ge gei " +
        "gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai " +
        "huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei " +
        "ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie " +
        "lin ling liu lo long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming " +
        "miu mo mou mu na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nun nuo " +
        "nv nve o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin " +
        "qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao " +
        "se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si " +
        "song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo " +
        "wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang " +
        "yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao " +
        "zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo")
        .split(' ').toHashSet()
}
