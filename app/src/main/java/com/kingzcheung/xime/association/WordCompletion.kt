package com.kingzcheung.xime.association

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.settings.LetterLanguage
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 一种语言的补全词表：[words] 按词频从高到低（tools/wordlists/build_words.py 生成）。
 * 打字不用打重音和变音：cancion 给出 canción、uber 给出 über、strasse 给出 Straße、еще 给出 ещё、nguoi 给出 người；
 * 打了重音的那一位只认这个重音（越南语打了变音还没打声调时，带声调的也算：viê 给出 việt）。
 */
internal class WordLexicon(private val words: List<String>) {
    /** 词的下标按去重音小写排好，前缀查找用二分。 */
    private val keys: Array<String>
    private val byKey: IntArray

    init {
        val folded = Array(words.size) { fold(words[it]) }
        byKey = words.indices.sortedWith(compareBy({ folded[it] }, { it })).toIntArray()
        keys = Array(byKey.size) { folded[byKey[it]] }
    }

    /**
     * 打到一半的 [typed] 可以补成的词，最多 [limit] 个：去掉重音后整词一样的排前面（esta → está），
     * 再按词频排补全。不含与 [typed] 完全相同的词（它已经在候选栏第一个）。首字母大写时候选也大写。
     */
    fun complete(typed: String, limit: Int): List<String> {
        if (typed.isEmpty() || limit <= 0) return emptyList()
        val prefix = fold(typed)
        val lower = typed.lowercase()
        val exact = mutableListOf<Int>()
        val longer = mutableListOf<Int>()
        var position = lowerBound(prefix)
        while (position < keys.size && keys[position].startsWith(prefix)) {
            val index = byKey[position]
            if (keepsTypedAccents(lower, words[index].lowercase())) {
                if (keys[position].length == prefix.length) exact += index else longer += index
            }
            position++
        }
        exact.sort()
        longer.sort()
        return (exact + longer).asSequence().map { cased(words[it], typed) }
            .filter { it != typed }.distinct().take(limit).toList()
    }

    /**
     * 「拼错时给正确的词」：[typed] 本身不是词时，按同一套纠错原则（[TypoCorrection]：这块键盘上的键距 + 词频）给只差一处的词
     * 和拆开的连写词，和英文是同一段代码，只是这里没有上文表（只按词频）。比对用去重音小写（打 cancoin 给 canción），
     * 给出的词照 [cased] 跟着打的大小写。带分数（nat，小的在前）。
     */
    fun corrections(typed: String, limit: Int, distance: TypoCorrection.KeyDistance): List<Pair<String, Double>> {
        if (typed.isEmpty() || limit <= 0 || typed.any { !it.isLetter() }) return emptyList()
        return TypoCorrection.scored(fold(typed), alphabet, limit = limit, splits = true, keys = distance,
            singleLetterWords = singleLetterWords, rank = ::rankOf).map { (word, cost) -> cased(word, typed) to cost }
    }

    /** 这个词本身的代价（nat，按词频排名估）；不在词表里为 null。 */
    fun wordCost(word: String): Double? = rankOf(fold(word))?.let { TypoCorrection.rankCost(it.second) }

    /**
     * 选过的词排前面（[DirectWordLearning]，同英文）：先按词频多取一些补全，连同学过的、去重音后以打的字母开头的词，
     * 按「词频代价 − 学到的加成」重排。没学过任何相关的词时同 [complete]。
     */
    fun completeLearned(typed: String, limit: Int, learned: WordPickCounts?, correct: TypoCorrection.KeyDistance?): List<String> {
        val folded = fold(typed)
        val extra = learned?.let { counts ->
            if (typed.isEmpty() || counts.isEmpty()) emptyList()
            else counts.startingWith("").filter { it.length > typed.length && fold(it).startsWith(folded) }.map { cased(it, typed) }
        }.orEmpty()
        val pool = if (extra.isEmpty()) limit else maxOf(limit, LEARNED_POOL)
        val base = if (correct != null) completeAndCorrect(typed, pool, correct) else complete(typed, pool)
        if (learned == null || (extra.isEmpty() && base.none { learned.count(it) > 0 })) return base.take(limit)
        return WordPickCounts.rerank((base + extra).distinctBy { it.lowercase() }, learned, ::wordCost).take(limit)
    }

    /** 只要改正词（测试、只纠错不补全时用）。 */
    fun correct(typed: String, limit: Int, distance: TypoCorrection.KeyDistance): List<String> =
        corrections(typed, limit, distance).map { it.first }

    /**
     * 补全词和改正词放在一起按同一个分数排（[TypoCorrection.merge]）：还能补全时也给改正（同英文 thr → the），
     * 补全词的分数是它的词频代价。最多 [limit] 个，改正词最多 [TypoCorrection.LIMIT] 个。
     */
    fun completeAndCorrect(typed: String, limit: Int, distance: TypoCorrection.KeyDistance): List<String> {
        val completions = complete(typed, limit)
        if (typed.length < TypoCorrection.MIN_LENGTH) return completions
        val fixes = corrections(typed, minOf(limit, TypoCorrection.LIMIT), distance)
        return TypoCorrection.merge(completions, fixes, limit) { word -> rankOf(fold(word))?.let { TypoCorrection.rankCost(it.second) } }
    }

    /** 去重音小写正好是 [key] 的词里最常用的一个和它的词频名次；没有时为 null。 */
    private fun rankOf(key: String): Pair<String, Int>? {
        val position = lowerBound(key)
        if (position >= keys.size || keys[position] != key) return null
        val index = byKey[position]
        return words[index] to index
    }

    /** 纠错时可以换上、插进去的字母：这种语言词表里出现的字母（去重音后）。 */
    private val alphabet: String by lazy {
        keys.flatMapTo(sortedSetOf()) { key -> key.filter { it.isLetter() }.toList() }.joinToString("")
    }

    /** 能单独成词的单个字母（拆连写词时用）：常用的前 [SINGLE_LETTER_SCAN] 个词里只有一个字母的。 */
    private val singleLetterWords: Set<String> by lazy {
        words.asSequence().take(SINGLE_LETTER_SCAN).map { fold(it) }.filter { it.length == 1 && it[0].isLetter() }.toSet()
    }

    private fun lowerBound(prefix: String): Int {
        var low = 0
        var high = keys.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (keys[middle] < prefix) low = middle + 1 else high = middle
        }
        return low
    }

    companion object {
        private const val SINGLE_LETTER_SCAN = 1000
        private const val LEARNED_POOL = 30
        private fun foldChar(char: Char): String = when (char) {
            'á', 'à', 'â', 'ä', 'ã', 'å' -> "a"; 'é', 'è', 'ê', 'ë' -> "e"; 'í', 'ì', 'î', 'ï' -> "i"
            'ó', 'ò', 'ô', 'ö', 'õ' -> "o"; 'ú', 'ù', 'û', 'ü' -> "u"; 'ñ' -> "n"; 'ç' -> "c"; 'ÿ' -> "y"
            'ß' -> "ss"; 'œ' -> "oe"; 'æ' -> "ae"; 'ё' -> "е"
            in '\uAC00'..'\uD7A3' -> hangulKeys(char)
            else -> COMPOUND_JAMO[char] ?: VIETNAMESE_BASE[char]?.toString() ?: char.toString()
        }

        /**
         * 韩语（12-14）：一个音节拆成两벌식键盘上打它的键（한 → ㅎㅏㄴ、과 → ㄱㅗㅏ、없 → ㅇㅓㅂㅅ），补全和纠错都按键比：
         * 打到一半时最后一个音节常带着下一个音节的声母（안녕핫 → ㅇㅏㄴㄴㅕㅇㅎㅏㅅ），照样补出 안녕하세요；
         * 按偏也是一个键一个键算距离，和别的语言同一套（[TypoCorrection]）。
         */
        private fun hangulKeys(syllable: Char): String {
            val index = syllable.code - 0xAC00
            val initial = HANGUL_INITIALS[index / (21 * 28)]
            val medial = HANGUL_MEDIALS[index / 28 % 21]
            val final = HANGUL_FINALS[index % 28]
            return buildString {
                append(initial)
                append(COMPOUND_JAMO[medial] ?: medial.toString())
                if (final != '\u0000') append(COMPOUND_JAMO[final] ?: final.toString())
            }
        }
        private const val HANGUL_INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
        private const val HANGUL_MEDIALS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
        private const val HANGUL_FINALS = "\u0000ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"
        /** 两个键打出的韩文字母（겹모음、겹받침）拆回那两个键。 */
        private val COMPOUND_JAMO: Map<Char, String> = mapOf(
            'ㅘ' to "ㅗㅏ", 'ㅙ' to "ㅗㅐ", 'ㅚ' to "ㅗㅣ", 'ㅝ' to "ㅜㅓ", 'ㅞ' to "ㅜㅔ", 'ㅟ' to "ㅜㅣ", 'ㅢ' to "ㅡㅣ",
            'ㄳ' to "ㄱㅅ", 'ㄵ' to "ㄴㅈ", 'ㄶ' to "ㄴㅎ", 'ㄺ' to "ㄹㄱ", 'ㄻ' to "ㄹㅁ", 'ㄼ' to "ㄹㅂ", 'ㄽ' to "ㄹㅅ",
            'ㄾ' to "ㄹㅌ", 'ㄿ' to "ㄹㅍ", 'ㅀ' to "ㄹㅎ", 'ㅄ' to "ㅂㅅ")

        /** 韩文音节和两个键打的韩文字母：拆成键比，不算「打了重音」。 */
        private fun isHangul(char: Char): Boolean = char in '\uAC00'..'\uD7A3' || char in COMPOUND_JAMO

        /** 越南语带声调、变音的字母（小写，上面已有的 á à â ã 这些除外）→ 底下的拉丁字母。 */
        private val VIETNAMESE_BASE: Map<Char, Char> = buildMap {
            for (char in VIETNAMESE_TONED + "ăâêôơưđ") {
                val base = if (char == 'đ') 'd' else java.text.Normalizer.normalize(char.toString(), java.text.Normalizer.Form.NFD)[0]
                put(char, base)
            }
        }

        /** 越南语元音（含变音）各带五个声调，NFC。 */
        private const val VIETNAMESE_TONED = "áàảãạắằẳẵặấầẩẫậéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ"

        /** 越南语带声调的字母去掉声调，变音留着（ệ → ê、ữ → ư）；不是这些字母原样返回。 */
        private fun withoutVietnameseTone(char: Char): Char {
            if (char !in VIETNAMESE_TONED) return char
            val parts = java.text.Normalizer.normalize(char.toString(), java.text.Normalizer.Form.NFD)
                .filter { it !in "\u0300\u0301\u0303\u0309\u0323" }
            return java.text.Normalizer.normalize(parts, java.text.Normalizer.Form.NFC)[0]
        }

        fun fold(text: String): String = buildString(text.length) { for (char in text.lowercase()) append(foldChar(char)) }

        /**
         * 打了重音（或 ñ、ß、ё）的位置，词在这一位必须是同一个字母；没打重音的位置哪个都行。
         * 位置按去重音后的字符算：ß 占两位（ss），strasse 和 straße 对得上。
         */
        private fun keepsTypedAccents(typed: String, word: String): Boolean {
            val starts = HashMap<Int, Char>(word.length * 2)
            var offset = 0
            for (char in word) {
                starts[offset] = char
                offset += foldChar(char).length
            }
            offset = 0
            for (char in typed) {
                val folded = foldChar(char)
                val inWord = starts[offset]
                if (folded != char.toString() && !isHangul(char) && inWord != char &&
                    (inWord == null || withoutVietnameseTone(inWord) != char)) return false
                offset += folded.length
            }
            return true
        }

        /** Cancion → Canción，CANC → CANCIÓN；词表里本来大写的（Madrid、Haus）保持大写。 */
        fun cased(word: String, typed: String): String = when {
            typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
            typed.first().isUpperCase() -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }
    }
}

/**
 * 各语言的补全词表：商店里的下载包（[LetterLanguage.wordsModel]），第一次用到时在 IO 线程读入。
 * 语言开着却还没下载（例如从随包词表的旧版升级）时在后台下载一次，下完后下一个字母就有补全。
 */
internal object WordCompletion {
    private const val TAG = "WordCompletion"
    private val loading = Mutex()
    private val lexicons = ConcurrentHashMap<LetterLanguage, Pair<String, WordLexicon>>()
    private val downloadRequested = ConcurrentHashMap.newKeySet<LetterLanguage>()

    fun file(context: Context, language: LetterLanguage): File? {
        val model = language.wordsModel ?: return null
        return File(com.kingzcheung.xime.model.ModelStorage.getModelDir(context, model), language.wordsFile!!)
    }

    fun isInstalled(context: Context, language: LetterLanguage): Boolean =
        file(context, language)?.let { it.isFile && it.length() > 0 } ?: true

    /** 在后台下载词表；已在下载或已装好时什么都不做。 */
    fun download(context: Context, language: LetterLanguage) {
        if (isInstalled(context, language)) return
        val model = com.kingzcheung.xime.model.ModelManager.getModel(language.wordsModel ?: return) ?: return
        com.kingzcheung.xime.model.ModelManager.downloadModelInBackground(context.applicationContext, model)
    }

    /** [correct] 开着时（「拼错时给正确的词」），打的不是词就把改对的词和补全词一起排（[WordLexicon.completeAndCorrect]）。 */
    suspend fun complete(context: Context, language: LetterLanguage, typed: String, limit: Int, correct: Boolean = false): List<String> {
        val source = file(context, language) ?: return emptyList()
        if (!source.isFile) {
            if (downloadRequested.add(language)) download(context, language)
            return emptyList()
        }
        val signature = "${source.length()}:${source.lastModified()}"
        val loaded = lexicons[language]?.takeIf { it.first == signature }?.second ?: loading.withLock {
            lexicons[language]?.takeIf { it.first == signature }?.second ?: withContext(Dispatchers.IO) {
                runCatching {
                    WordLexicon(source.bufferedReader().useLines { lines ->
                        lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    })
                }.onFailure { Log.e(TAG, "${language.name} word list could not load", it) }.getOrNull()
            }?.also { lexicons[language] = signature to it }
        } ?: return emptyList()
        return withContext(Dispatchers.Default) {
            loaded.completeLearned(typed, limit, DirectWordLearning.counts(context, language.language.id),
                if (correct) AssociationService.keyDistance() else null)
        }
    }
}
