package com.kingzcheung.xime.rime

/**
 * 日语假名输入直出引擎（不经过 Rime/azooKey 汉字转换，直接上屏平假名或片假名，类似 MOJi 查词与纯假名场景）。
 *
 * 支持两种入口：
 * 1. 日语十二键（[romajiToKana] / [cycleKanaModifier]）：单键拂动立即上屏假名，点「小゛゜」原地循环切换清/浊/半浊/小假名；
 * 2. 日语 26 键罗马字（[DirectRomajiSession]）：逐键输入罗马音，拼完音节立即上屏假名，未拼完辅音以 composing text 暂留。
 */
object JapaneseDirectKana {
    private val ROMAJI_TO_HIRA: Map<String, String> = mapOf(
        "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
        "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
        "sa" to "さ", "si" to "し", "shi" to "し", "su" to "す", "se" to "せ", "so" to "そ",
        "ta" to "た", "ti" to "ち", "chi" to "ち", "tu" to "つ", "tsu" to "つ", "te" to "て", "to" to "と",
        "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
        "ha" to "は", "hi" to "ひ", "hu" to "ふ", "fu" to "ふ", "he" to "へ", "ho" to "ほ",
        "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
        "ya" to "や", "yu" to "ゆ", "yo" to "よ",
        "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
        "wa" to "わ", "wi" to "ゐ", "we" to "ゑ", "wo" to "を", "nn" to "ん", "xn" to "ん",
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "vu" to "ゔ", "va" to "ゔぁ", "vi" to "ゔぃ", "ve" to "ゔぇ", "vo" to "ゔぉ",
        "xa" to "ぁ", "xi" to "ぃ", "xu" to "ぅ", "xe" to "ぇ", "xo" to "ぉ",
        "la" to "ぁ", "li" to "ぃ", "lu" to "ぅ", "le" to "ぇ", "lo" to "ぉ",
        "xya" to "ゃ", "xyu" to "ゅ", "xyo" to "ょ", "lya" to "ゃ", "lyu" to "ゅ", "lyo" to "ょ",
        "xtu" to "っ", "xtsu" to "っ", "ltu" to "っ", "ltsu" to "っ",
        "xwa" to "ゎ", "lwa" to "ゎ", "xka" to "ヵ", "xke" to "ヶ",
        "kya" to "きゃ", "kyi" to "きぃ", "kyu" to "きゅ", "kye" to "きぇ", "kyo" to "きょ",
        "sya" to "しゃ", "syi" to "しぃ", "syu" to "しゅ", "sye" to "しぇ", "syo" to "しょ",
        "sha" to "しゃ", "shi" to "し", "shu" to "しゅ", "she" to "しぇ", "sho" to "しょ",
        "tya" to "ちゃ", "tyi" to "ちぃ", "tyu" to "ちゅ", "tye" to "ちぇ", "tyo" to "ちょ",
        "cha" to "ちゃ", "chi" to "ち", "chu" to "ちゅ", "che" to "ちぇ", "cho" to "ちょ",
        "cya" to "ちゃ", "cyu" to "ちゅ", "cyo" to "ちょ",
        "nya" to "にゃ", "nyi" to "にぃ", "nyu" to "にゅ", "nye" to "にぇ", "nyo" to "にょ",
        "hya" to "ひゃ", "hyi" to "ひぃ", "hyu" to "ひゅ", "hye" to "ひぇ", "hyo" to "ひょ",
        "mya" to "みゃ", "myi" to "みぃ", "myu" to "みゅ", "mye" to "みぇ", "myo" to "みょ",
        "rya" to "りゃ", "ryi" to "りぃ", "ryu" to "りゅ", "rye" to "りぇ", "ryo" to "りょ",
        "gya" to "ぎゃ", "gyi" to "ぎぃ", "gyu" to "ぎゅ", "gye" to "ぎぇ", "gyo" to "ぎょ",
        "zya" to "じゃ", "zyi" to "じぃ", "zyu" to "じゅ", "zye" to "じぇ", "zyo" to "じょ",
        "ja" to "じゃ", "jya" to "じゃ", "ju" to "じゅ", "jyu" to "じゅ", "je" to "じぇ", "jye" to "じぇ", "jo" to "じょ", "jyo" to "じょ",
        "dya" to "ぢゃ", "dyi" to "ぢぃ", "dyu" to "ぢゅ", "dye" to "ぢぇ", "dyo" to "ぢょ",
        "bya" to "びゃ", "byi" to "びぃ", "byu" to "びゅ", "bye" to "びぇ", "byo" to "びょ",
        "pya" to "ぴゃ", "pyi" to "ぴぃ", "pyu" to "ぴゅ", "pye" to "ぴぇ", "pyo" to "ぴょ",
        "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ", "fyu" to "ふゅ",
        "thi" to "てぃ", "dhi" to "でぃ", "thu" to "てゅ", "dhu" to "でゅ", "twu" to "とぅ", "dwu" to "どぅ",
        "tsa" to "つぁ", "tsi" to "つぃ", "tse" to "つぇ", "tso" to "つぉ",
        "wha" to "うぁ", "whi" to "うぃ", "whe" to "うぇ", "who" to "うぉ",
        "kwa" to "くぁ", "gwa" to "ぐぁ",
        "-" to "ー",
    )

    private val VALID_PREFIXES: Set<String> = buildSet {
        for (k in ROMAJI_TO_HIRA.keys) {
            for (len in 1 until k.length) add(k.substring(0, len))
        }
    }

    private val HIRA_MODIFIER_CYCLES: List<String> = listOf(
        "あぁ", "いぃ", "うゔぅ", "えぇ", "おぉ",
        "かが", "きぎ", "くぐ", "けげ", "こご",
        "さざ", "しじ", "すず", "せぜ", "そぞ",
        "ただ", "ちぢ", "つっづ", "てで", "とど",
        "はばぱ", "ひびぴ", "ふぶぷ", "へべぺ", "ほぼぽ",
        "やゃ", "ゆゅ", "よょ", "わゎ",
    )

    private val KATA_MODIFIER_CYCLES: List<String> = HIRA_MODIFIER_CYCLES.map { toKatakana(it) }

    /** 平假名转片假名（ぁ..ゔ → ァ..ヴ，其余字符保持不变）。 */
    fun toKatakana(text: String): String = buildString(text.length) {
        for (ch in text) {
            append(if (ch in '\u3041'..'\u3096') (ch.code + 0x60).toChar() else ch)
        }
    }

    /** 单个十二键罗马音编码（如 "ka"、"nn"、"-"）转直出假名。 */
    fun romajiToKana(romaji: String, katakana: Boolean): String? {
        val hira = ROMAJI_TO_HIRA[romaji.lowercase()] ?: return null
        return if (katakana) toKatakana(hira) else hira
    }

    /** 十二键直出模式下点「小゛゜」时，对刚上屏的单个假名做浊音/半浊音/小假名循环替换。 */
    fun cycleKanaModifier(lastChar: Char): Char? {
        for (cycle in HIRA_MODIFIER_CYCLES) {
            val idx = cycle.indexOf(lastChar)
            if (idx >= 0) return cycle[(idx + 1) % cycle.length]
        }
        for (cycle in KATA_MODIFIER_CYCLES) {
            val idx = cycle.indexOf(lastChar)
            if (idx >= 0) return cycle[(idx + 1) % cycle.length]
        }
        return null
    }

    /** 26 键罗马字假名直出状态机：保存未拼完的辅音缓冲，拼完即输出假名。 */
    class DirectRomajiSession {
        data class Step(val committed: String, val pending: String)

        private var buffer = StringBuilder()
        private var bufferKatakana = false

        val pending: String get() = buffer.toString()
        val hasPending: Boolean get() = buffer.isNotEmpty()

        fun reset() {
            buffer.clear()
            bufferKatakana = false
        }

        /** 喂入一个 ASCII 罗马音按键（字母或 '-'）；[katakana] 为直出片假名或按住 Shift 强制片假名。 */
        fun feed(ch: Char, katakana: Boolean, lIsLongVowel: Boolean): Step {
            val lower = ch.lowercaseChar()
            if (lower == '-' || (lIsLongVowel && lower == 'l')) {
                val flushed = flushPendingN(katakana)
                return Step(committed = flushed + "ー", pending = "")
            }
            if (lower !in 'a'..'z') {
                val flushed = flushAll()
                return Step(committed = flushed + ch, pending = "")
            }
            if (buffer.isEmpty()) bufferKatakana = katakana
            else if (katakana) bufferKatakana = true

            val out = StringBuilder()
            // 处理缓冲末尾的 'n' 后接非元音、非 y、非 n 辅音：先输出 ん
            if (buffer.length == 1 && buffer[0] == 'n' && lower !in "aiueoyn") {
                out.append(if (bufferKatakana) "ン" else "ん")
                buffer.clear()
                bufferKatakana = katakana
            }

            buffer.append(lower)

            // 促音：相同辅音双写（非 a/i/u/e/o/n）→ 前一个变 っ，保留后一个辅音继续拼
            if (buffer.length == 2 && buffer[0] == buffer[1] && buffer[0] !in "aiueon") {
                out.append(if (bufferKatakana) "ッ" else "っ")
                buffer.deleteCharAt(0)
                return Step(committed = out.toString(), pending = buffer.toString())
            }

            val cur = buffer.toString()
            val exact = ROMAJI_TO_HIRA[cur]
            if (exact != null) {
                out.append(if (bufferKatakana) toKatakana(exact) else exact)
                buffer.clear()
                bufferKatakana = false
                return Step(committed = out.toString(), pending = "")
            }

            if (cur in VALID_PREFIXES) {
                return Step(committed = out.toString(), pending = cur)
            }

            // 当前组合不是合法前缀：若仅最后一个字符本身是合法音节/前缀，保留它并把前面无法拼出的部分原样落盘
            val lastStr = lower.toString()
            val prefixPart = cur.dropLast(1)
            val flushedPrefix = if (prefixPart == "n") (if (bufferKatakana) "ン" else "ん") else prefixPart
            out.append(flushedPrefix)
            buffer.clear()
            val lastExact = ROMAJI_TO_HIRA[lastStr]
            return if (lastExact != null) {
                out.append(if (katakana) toKatakana(lastExact) else lastExact)
                bufferKatakana = false
                Step(committed = out.toString(), pending = "")
            } else if (lastStr in VALID_PREFIXES) {
                buffer.append(lower)
                bufferKatakana = katakana
                Step(committed = out.toString(), pending = lastStr)
            } else {
                out.append(lower)
                bufferKatakana = false
                Step(committed = out.toString(), pending = "")
            }
        }

        /** 退格删除 1 个未拼完字母；返回 true 表示消费了本次退格。 */
        fun backspace(): Boolean {
            if (buffer.isEmpty()) return false
            buffer.deleteCharAt(buffer.length - 1)
            if (buffer.isEmpty()) bufferKatakana = false
            return true
        }

        /** 提交/切焦点/按空格或标点前冲刷缓冲：单独的 n 转为 ん/ン，其余原样输出。 */
        fun flushAll(): String {
            if (buffer.isEmpty()) return ""
            val cur = buffer.toString()
            val kata = bufferKatakana
            buffer.clear()
            bufferKatakana = false
            return if (cur == "n") (if (kata) "ン" else "ん") else cur
        }

        private fun flushPendingN(katakana: Boolean): String {
            if (buffer.isEmpty()) return ""
            val cur = buffer.toString()
            val kata = bufferKatakana || katakana
            buffer.clear()
            bufferKatakana = false
            return if (cur == "n") (if (kata) "ン" else "ん") else cur
        }
    }
}
