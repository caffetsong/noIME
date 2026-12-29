import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

// Pinned upstream dictionaries; local schema/filter adaptations are recorded below.
val chineseRevision = "9e66b0729083b37d217312294f6d516c8d7234be"
val chineseArchiveSha = "85c66668255de755b51d3513ecdc612eada0e0b8d4ea27716a046257f17464e0"
val builtinNgramFile = "t9_ngram-v11b-builtin-4m.c3.lm"
val builtinNgramSha = "19e6270f6b027bb2aaebc95de3e719069aea55d9c40844374694457cabefa71f"
val chineseRoot = layout.buildDirectory.dir("generated/chinese-assets/rime_ice")
val chineseTopFiles = setOf("LICENSE", "README.md", "rime_ice.schema.yaml", "rime_ice.dict.yaml",
    "double_pinyin_flypy.schema.yaml", "melt_eng.schema.yaml", "melt_eng.dict.yaml",
    "radical_pinyin.schema.yaml", "radical_pinyin.dict.yaml", "symbols_v.yaml", "symbols_caps_v.yaml")
fun chineseSha(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(65536)
        while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
/** cyime_english.dict.yaml: english.txt frequency order, rime-ice spellings for the rest (see the call site). */
fun cyimeEnglishWords(englishTxt: List<String>, rimeIceLines: List<String>, contractionLines: List<String>,
                      extraWords: List<String> = emptyList(), everydayWords: List<Pair<String, Int>> = emptyList()): String {
    val wordPattern = Regex("[A-Za-z][A-Za-z']*")
    val literal = mutableListOf<String>()
    var body = false
    for (line in rimeIceLines) {
        if (line.startsWith("---")) body = false
        if (line.trim() == "...") { body = true; continue }
        if (!body || line.startsWith("#")) continue
        val fields = line.split('\t')
        if (fields.size < 2) continue
        val text = fields[0]
        // Only literal spellings: Jan -> January and similar aliases are for Chinese mixed input.
        if (text.length in 1..40 && wordPattern.matches(text) &&
            fields[1].lowercase(java.util.Locale.ROOT).filter { it in 'a'..'z' } ==
            text.lowercase(java.util.Locale.ROOT).filter { it in 'a'..'z' }) literal += text
    }
    val spelled = literal.toSet()
    val rows = linkedMapOf<String, Int>()
    fun add(text: String, weight: Int) {
        val code = text.lowercase(java.util.Locale.ROOT)
        for (c in listOf(code, code.replace("'", "")).distinct()) {
            if (c.isEmpty() || c.first() !in 'a'..'z') continue
            rows.merge(text + "\t" + c, weight, ::maxOf)
        }
    }
    // english.txt spells contractions without the apostrophe (dont, im). As in the direct-input completions
    // (EnglishContractionCompletion.kt) the contraction takes that rank; spellings that are words themselves
    // (its, well, cant) keep it and the contraction follows right after.
    val plainWords = setOf("its", "were", "well", "ill", "hell", "shell", "id", "wed", "shed", "lets", "cant", "wont")
    val contractions = contractionLines.filter { it.isNotBlank() && !it.startsWith("#") }.map { it.trim().split(Regex("\\s+")) }
        .filter { it.size >= 2 }.associate { it[0] to (it[1] to it.getOrNull(2)?.toIntOrNull()) }
    fun contraction(form: String) = if (form.startsWith("i'")) "I" + form.drop(1) else form
    fun spelling(lower: String) = when {
        lower == "i" -> "I"
        lower in spelled -> lower
        else -> listOf(lower.replaceFirstChar { it.uppercaseChar() }, lower.uppercase(java.util.Locale.ROOT))
            .firstOrNull { it in spelled } ?: lower
    }
    val words = englishTxt.map { it.trim() }.filter { wordPattern.matches(it) }
    val ranked = words.mapTo(mutableSetOf()) { it.lowercase(java.util.Locale.ROOT) }
    for ((plain, entry) in contractions) {
        val rank = entry.second
        if (plain !in ranked && rank != null) add(contraction(entry.first), maxOf(1, 10000 - rank))
    }
    words.withIndex().forEach { (index, word) ->
        val lower = word.lowercase(java.util.Locale.ROOT)
        val weight = maxOf(1, 10000 - index)
        contractions[lower]?.let { (form, _) ->
            if (lower in plainWords) { add(lower, weight); add(contraction(form), maxOf(1, weight - 1)) }
            else add(contraction(form), weight)
            return@forEach
        }
        add(spelling(lower), weight)
    }
    // Everyday words english.txt lacks (goodbye, embarrassed) take the rank english_completion_words.txt gives them.
    everydayWords.forEach { (word, rank) -> if (word !in ranked) add(spelling(word), maxOf(1, 10000 - rank)) }
    literal.forEach { add(it, 1) }
    // Letters-only words of data/cyime_mixed_words.tsv (PPT, CyIME), as spelled there.
    extraWords.forEach { add(it, 1) }
    return "# Generated from bundled english.txt (order) and rime-ice en_dicts (spellings); licenses retained alongside sources.\n" +
        "---\nname: cyime_english\nversion: \"1\"\nsort: by_weight\n...\n" +
        rows.entries.joinToString("\n", postfix = "\n") { (key, weight) -> key + "\t" + weight }
}

// GitHub 的下载时不时回 503、429（12-25 一天里几次云端测试没跑成都是它）：等一等再要，最多五次，约一分钟。
fun chineseConnect(url: String): HttpURLConnection {
    for (attempt in 1..5) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 30000
        connection.readTimeout = 600000
        val code = runCatching { connection.responseCode }.getOrElse { if (attempt == 5) throw it else -1 }
        if (code == 200) return connection
        connection.disconnect()
        check(attempt < 5 && (code == -1 || code == 429 || code >= 500)) { "HTTP $code: $url" }
        logger.lifecycle("HTTP $code, trying again: $url")
        Thread.sleep(4000L shl (attempt - 1))
    }
    error("unreachable")
}
val prepareChineseDictionaries by tasks.registering {
    group = "build setup"
    inputs.property("revision", chineseRevision)
    inputs.property("sha256", chineseArchiveSha)
    inputs.property("files", chineseTopFiles)
    inputs.property("qwjrtkPreset", 1)
    inputs.property("cyletix10Preset", 1)
    inputs.property("colemakPreset", 1)
    inputs.property("typewisePreset", 1)
    inputs.property("clearFlowPreset", 1)
    inputs.property("t9EnglishIndex", 10)
    inputs.file(file("src/main/assets/english.txt"))
    inputs.property("measuredNeighborCorrection", 3)
    inputs.property("idleSpellingEdits", 3)
    inputs.property("candidatePolicy", 4)
    inputs.property("learnedMixedWords", 2)
    inputs.property("sentenceMixedWords", 3)
    // 中英混合词按公开语料词频排（2026-11-11「都按权重算」），不再全是 1000。
    val mixedWordCounts = file("data/cyime_mixed_word_counts.tsv")
    inputs.file(mixedWordCounts)
    // cn_en 没有的混合词（AI漫剧、PPT、PDF），2026-11-13。
    val extraMixedWords = file("data/cyime_mixed_words.tsv")
    inputs.file(extraMixedWords)
    // 大小写混写的单位（mL、kW，2026-12-26）：只给 26 键、双拼查英文的 melt_eng。
    val casedUnits = file("data/cyime_units.txt")
    inputs.file(casedUnits)
    // english.txt 没有的日常词（#774）。
    val everydayEnglish = file("src/main/assets/english_completion_words.txt")
    inputs.file(everydayEnglish)
    // 中文里的英文词有多常用（2026-12-04），见 cyime_english_weights.txt。
    val englishChatMl = file("data/cyime_english_chat_ml.tsv")
    inputs.file(englishChatMl)
    inputs.property("particleShortcuts", 2)
    inputs.property("meltEngMixedLetterWords", 1)
    inputs.property("pinyinFinalNe", 1)
    inputs.property("pinyin26WordModel", 5)
    inputs.property("pinyinUAsV", 1)
    inputs.property("candidateComments", 1)
    inputs.property("cyimeTerms", 4)
    inputs.property("taiwanTraditional", 1)
    inputs.property("rareCharacters", 6)
    inputs.property("datetimeHints", 3)
    inputs.property("symbolNames", 1)
    inputs.property("chemicalFormulas", 1)
    inputs.property("greekLetters", 1)
    inputs.property("unicodeCodes", 2)
    inputs.property("doublePinyinSentences", 3)
    inputs.property("doublePinyinCandidatePolicy", 1)
    inputs.property("shortcutOrder", 2)
    inputs.property("englishWordsDictionary", 2)
    inputs.file(file("src/main/assets/english_contractions.txt"))
    val extWeights = file("data/rime_ice_ext_weights.tsv.gz")
    inputs.file(extWeights)
    val baseWeights = file("data/rime_ice_base_weights.tsv.gz")
    inputs.file(baseWeights)
    val charWeights = file("data/rime_ice_8105_weights.tsv.gz")
    inputs.file(charWeights)
    val tencentWeights = file("data/rime_ice_tencent_weights.tsv.gz")
    inputs.file(tencentWeights)
    val domainTerms = file("data/cyime_domain_terms.tsv")
    inputs.file(domainTerms)
    val userFixes = file("data/cyime_user_fixes.tsv")
    inputs.file(userFixes)
    // 游戏名、网络流行语（tools/dictionaries/new_words.py 生成，和 cyime_domain_terms.tsv 一样只往上提）。
    val newWords = file("data/cyime_new_words.tsv")
    inputs.file(newWords)
    // 常见的名（心怡、梓涵），词库里原来没有，tools/dictionaries/given_names/build.py 生成，同样只往上提。
    val givenNames = file("data/cyime_given_names.tsv")
    inputs.file(givenNames)
    // 雾凇删掉或压到最低的地名（金华、常州）和另一种写法（其它、作出），tools/dictionaries/restored_words.py 生成，同样只往上提。
    val restoredWords = file("data/cyime_restored_words.tsv")
    inputs.file(restoredWords)
    // 常被读错、口语异读的词照那个读音也打得出（着急 zhuo ji、这个 zhei ge），tools/dictionaries/misread/ 生成，见文件头。
    val misread = file("data/cyime_misread.tsv")
    inputs.file(misread)
    // 儿化的 儿 只打一个 r（这儿 zher、一会儿 yihuir），tools/dictionaries/erhua/ 生成。
    val erhua = file("data/cyime_erhua.tsv")
    inputs.file(erhua)
    // 口语「动作 + 时长/动量/结果」短语（讲半天、骂一下、问了一下），词典里没有，逐字拼会出 将半天。同样只往上提，选法见文件头。
    val spokenPhrases = file("data/cyime_spoken_phrases.tsv")
    inputs.file(spokenPhrases)
    // 被 70/30 聊天混合误压的常用词（日本、操作、来了、点赞），tools/ime_lab/chat_floor_table.py 生成，见文件头。同样只往上提。
    val chatFloor = file("data/cyime_chat_floor.tsv")
    inputs.file(chatFloor)
    val removedWords = file("data/cyime_removed_words.txt.gz")
    inputs.file(removedWords)
    val removedNames = file("data/cyime_removed_names.txt")
    inputs.file(removedNames)
    val removedPoetry = file("data/cyime_removed_poetry.txt")
    inputs.file(removedPoetry)
    val removedFragments = file("data/cyime_removed_fragments.txt")
    inputs.file(removedFragments)
    val removedParticleHomophones = file("data/cyime_removed_particle_homophones.txt")
    inputs.file(removedParticleHomophones)
    val acronymFilter = file("data/cyime_acronym_filter.lua")
    inputs.file(acronymFilter)
    val englishMemory = file("data/cyime_en_memory.lua")
    inputs.file(englishMemory)
    val singleSyllable = file("data/cyime_single_syllable.lua")
    inputs.file(singleSyllable)
    val rareChars = file("data/cyime_rare_chars.lua")
    inputs.file(rareChars)
    val rareOrder = file("data/cyime_rare_order.lua")
    inputs.file(rareOrder)
    // 通用规范汉字表 8105 字和规范读音（tools/dictionaries/standard_chars/build_standard_chars.py），缺字门禁用。
    val standardChars = file("data/cyime_standard_chars.tsv")
    inputs.file(standardChars)
    // 日文汉字、韩文汉字、粤语字（他 11-20：是什么就叫什么），各自一个默认关的开关，不进主词库也不算生僻字。
    val japaneseKanji = file("data/cyime_japanese_kanji.txt")
    inputs.file(japaneseKanji)
    val koreanChars = file("data/cyime_korean_chars.txt")
    inputs.file(koreanChars)
    val cantoneseChars = file("data/cyime_cantonese_chars.txt")
    inputs.file(cantoneseChars)
    val greekLetters = file("data/cyime_greek_letters.lua")
    inputs.file(greekLetters)
    val shortcutOrder = file("data/cyime_shortcut_order.lua")
    inputs.file(shortcutOrder)
    val finalParticles = file("data/sentence_final_particles.txt")
    inputs.file(finalParticles)
    val measureWords = file("data/sentence_measure_words.txt")
    inputs.file(measureWords)
    // Unicode 表情使用频率（2019 排名，分档）：候选里只出常用表情，见下面 cyime_emoji.txt。
    val emojiFrequency = file("data/emoji_frequency_unicode.tsv")
    inputs.file(emojiFrequency)
    // 频率表之后的新表情里，按同类算常用的（🥹 🥺 🫡 🫶），见文件头。
    val emojiNewer = file("data/emoji_newer_common.txt")
    inputs.file(emojiNewer)
    // 表情的常用叫法（黑脸 🌚、滑稽 🌚），和表情面板搜索共用。
    val emojiColloquial = file("data/emoji_colloquial_zh.tsv")
    inputs.file(emojiColloquial)
    inputs.property("builtinNgramSha", builtinNgramSha)
    outputs.dir(chineseRoot)
    doLast {
        val archive = File(rootProject.projectDir, ".gradle/chinese-data/$chineseRevision.zip")
        if (!archive.isFile || chineseSha(archive) != chineseArchiveSha) {
            check(!gradle.startParameter.isOffline) { "Run prepareChineseDictionaries once online." }
            archive.parentFile.mkdirs()
            val pending = File(archive.parentFile, "${archive.name}.download")
            val connection = chineseConnect("https://codeload.github.com/iDvel/rime-ice/zip/$chineseRevision")
            try {
                connection.inputStream.use { i -> pending.outputStream().use { i.copyTo(it) } }
                check(chineseSha(pending) == chineseArchiveSha) { "Chinese dictionary checksum mismatch" }
                pending.copyTo(archive, overwrite = true)
            } finally { connection.disconnect(); pending.delete() }
        }
        val root = chineseRoot.get().asFile.apply { mkdirs() }
        ZipFile(archive).use { zip ->
            zip.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                val relative = entry.name.substringAfter('/')
                if (relative in chineseTopFiles || listOf("cn_dicts/", "en_dicts/", "lua/", "opencc/").any { relative.startsWith(it) }) {
                    val target = File(root, relative)
                    check(target.canonicalPath.startsWith(root.canonicalPath + File.separator))
                    target.parentFile.mkdirs()
                    zip.getInputStream(entry).use { i -> target.outputStream().use { i.copyTo(it) } }
                }
            }
        }
        // 候选里显示表情只给表情（#496）。雾凇的 emoji.json 还套着 others.txt（英文月份、偏旁、化学式、数学和单位符号……），
        // 只开表情也出符号，开着「打符号名出符号」时加号、平方这些出两遍。只留 emoji.txt，再去掉里面的货币符号和 © ® ™
        // （符号表里有人民币符号、版权符号这些）。others.txt 里的偏旁部首名（提手旁 扌、三点水 氵）搬进了「打符号名出符号」的
        // opencc/cyime_symbols.txt（11-30 群友：打提手旁不出扌了），四种键盘都在词后面跟出部首。
        // 候选里的表情读 cyime_emoji.txt（下面从 emoji.txt 筛出常用的）；emoji.txt 留全，表情面板的搜索还读它（EmojiSearch）。
        File(root, "opencc/emoji.json").writeText("""
            {
              "name": "Chinese to Emoji (CyIME: common emoji only)",
              "segmentation": { "type": "mmseg", "dict": { "type": "text", "file": "cyime_emoji.txt" } },
              "conversion_chain": [ { "dict": { "type": "text", "file": "cyime_emoji.txt" } } ]
            }
        """.trimIndent() + "\n")
        // 「候选显示全部表情」开着时（默认关，Rime 选项 cyime_emoji_all）读全量 emoji.txt（与表情面板搜索共用，零额外体积）。
        File(root, "opencc/cyime_emoji_all.json").writeText("""
            {
              "name": "Chinese to Emoji (CyIME: all emoji)",
              "segmentation": { "type": "mmseg", "dict": { "type": "text", "file": "emoji.txt" } },
              "conversion_chain": [ { "dict": { "type": "text", "file": "emoji.txt" } } ]
            }
        """.trimIndent() + "\n")
        val emojiTable = File(root, "opencc/emoji.txt")
        fun isEmoji(value: String) = value.codePoints().anyMatch {
            it >= 0x1F000 || it in 0x2190..0x2BFF || it == 0xFE0F || it == 0x3030 || it == 0x303D || it == 0x3297 || it == 0x3299
        }
        var droppedSymbols = 0
        emojiTable.writeText(emojiTable.readLines().mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab < 0) return@mapNotNull line.takeIf { it.isNotEmpty() }
            // 第一个值是词本身，留着；后面只留表情，一个表情都不剩的行整行不要。
            val values = line.substring(tab + 1).split(' ')
            val kept = values.take(1) + values.drop(1).filter(::isEmoji)
            droppedSymbols += values.size - kept.size
            if (kept.size < 2) null else line.substring(0, tab + 1) + kept.joinToString(" ")
        }.joinToString("\n", postfix = "\n"))
        check(droppedSymbols in 1..100) { "Upstream emoji table changed: $droppedSymbols non-emoji values" }
        // 候选里只出常用表情（12-16 Cyletix：打 xuanfu 第三个出 🕴「不常用的全滚蛋」）。雾凇表按表情的名字配词（悬浮 🕴、
        // 浮在地面上的西装男 🕴），不管这个表情有没有人用。按 Unicode 公开的表情使用频率（data/emoji_frequency_unicode.tsv）
        // 统一定门槛，不逐个删：只留第 0–10 档（中位数以上，至少是 😂 的 1/2048）；频率表里没有的（档位太低只列了样本的、
        // 2017 年以后的新表情）没有常用的证据，也不出；其中同类全都常用的脸、爱心、手势除外（data/emoji_newer_common.txt，
        // #1189：委屈、求求、好热、敬礼都不跟表情了），只补给没有别的常用表情的词。肤色、性别、男女职业算同一个表情（频率表就是这么合并的）。
        // 一个词的表情全被筛掉，这个词就不跟表情。
        val usageGroup = HashMap<String, Int>()
        emojiFrequency.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val (group, emoji) = line.split('\t')
            usageGroup.putIfAbsent(emoji.replace("\uFE0F", ""), group.toInt())
        }
        check(usageGroup.size == 1467 && usageGroup["\uD83D\uDE02"] == 0) { "Emoji frequency table changed" }
        val genderSuffix = Regex("\u200D[\u2640\u2642]")
        fun usage(emoji: String): Int? {
            val plain = emoji.replace("\uFE0F", "").replace("\uFE0E", "")
            val toneless = plain.codePoints().filter { it !in 0x1F3FB..0x1F3FF }.toArray()
            val untoned = String(toneless, 0, toneless.size)
            val neutral = untoned.replace(genderSuffix, "")
            return listOf(plain, untoned, neutral, neutral.replace("\uD83D\uDC68", "\uD83D\uDC69"),
                neutral.replace("\uD83E\uDDD1", "\uD83D\uDC69")).firstNotNullOfOrNull { usageGroup[it] }
        }
        fun isCommon(emoji: String) = usage(emoji)?.let { it <= 10 } == true
        val newer = emojiNewer.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.replace("\uFE0F", "") }.toSet()
        check(newer.size == 28 && newer.none { usage(it) != null }) { "Newer emoji list and frequency table overlap" }
        var newerRows = 0
        val candidateEmoji = LinkedHashMap<String, List<String>>()
        emojiTable.readLines().forEach { line ->
            val tab = line.indexOf('\t')
            if (tab < 0) return@forEach
            val common = line.substring(tab + 1).split(' ').drop(1).filter(::isCommon)
            if (common.isNotEmpty()) candidateEmoji[line.substring(0, tab)] = common
            else line.substring(tab + 1).split(' ').drop(1).filter { it.replace("\uFE0F", "") in newer }
                .takeIf { it.isNotEmpty() }?.let { candidateEmoji[line.substring(0, tab)] = it; newerRows++ }
        }
        check(newerRows in 100..200) { "Newer emoji rows changed: $newerRows" }
        // 常用叫法（12-17 群友要打「黑脸」出 🌚；雾凇表只把 🌚 挂在 新月、朔月 后面）：这个叫法的表情排在这个词最前面，
        // 照样过使用频率门槛。
        emojiColloquial.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val (word, emoji) = line.split('\t')
            check(isCommon(emoji)) { "Colloquial emoji $emoji is not a common one" }
            candidateEmoji[word] = listOf(emoji) + candidateEmoji[word].orEmpty().filter { it != emoji }
        }
        val commonRows = candidateEmoji.size
        File(root, "opencc/cyime_emoji.txt").writeText(candidateEmoji.entries.joinToString("\n", postfix = "\n") { (word, emoji) ->
            "$word\t$word ${emoji.joinToString(" ")}"
        })
        check(commonRows in 1500..4000) { "Common emoji table changed: $commonRows rows" }
        fun reweight(name: String, table: File) {
            val estimated = java.util.zip.GZIPInputStream(table.inputStream()).bufferedReader().useLines { lines ->
                lines.associate { line -> line.substringBeforeLast('\t') to line.substringAfterLast('\t') }
            }
            val dict = File(root, "cn_dicts/$name.dict.yaml")
            var body = false
            var reweighted = 0
            dict.writeText(dict.readLines().joinToString("\n", postfix = "\n") { line ->
                if (line.trim() == "...") body = true
                val fields = line.split('\t')
                // text, code, weight; tencent has no code column (text, weight) and is keyed by text alone.
                val key = if (fields.size == 3) fields[0] + "\t" + fields[1] else fields[0]
                val weight = if (body && fields.size in 2..3) estimated[key] else null
                if (weight == null) line else { reweighted++; key + "\t" + weight }
            })
            check(reweighted > estimated.size * 99 / 100) { "$name.dict.yaml no longer matches ${table.name}" }
        }
        // Upstream ext.dict.yaml gives every entry the placeholder weight 100, so its phrases tie in
        // arbitrary order. Use corpus estimates on base.dict's count scale (tools/ime_lab/ext_weights.py).
        reweight("ext", extWeights)
        // base.dict.yaml weights are counts from written text (核心 over 好像 for hx); blend them (70% written, 30% chat)
        // with LCCC chat counts (tools/ime_lab/chat_word_counts.py + chat_base_weights.py, beta 0.3).
        // Where the blend flipped a code's first word and wiki + subtitles + LCCC agree with rime-ice (美国 over 没过:
        // LCCC drops 美国), that one entry goes back on top (tools/ime_lab/general_corpus_fix.py, 567 entries).
        reweight("base", baseWeights)
        // Single characters (8105.dict.yaml) also had written-text weights: 把 3.8M over 吧 2.4M although chat uses
        // 吧 seven times as often, so 下个月吧 came out as 下个月把. Same blend as base (chat_base_weights.py --dict 8105).
        reweight("8105", charWeights)
        // tencent.dict.yaml (about a million phrases) also gives every entry the placeholder 100, so 被嫌弃 and 被掀起
        // tied and the sentence took either. Same corpus estimate as ext, spread less (ext_weights.py tencent).
        reweight("tencent", tencentWeights)
        // IME vocabulary (app/data/cyime_domain_terms.tsv) gets at least its listed weight: the chat counts above
        // rate the IME's own words near zero (上屏 43, 出词 11), so 只输入声母 came out 只输入圣母 and 每个键
        // 每个见. Raise the existing rime-ice entries here; missing ones are added to cyime_terms below.
        // The user's must-pass words (app/data/cyime_user_fixes.tsv) use the same floor, one code each.
        val domainFloors = (restoredWords.readLines() + domainTerms.readLines() + userFixes.readLines() + newWords.readLines() + givenNames.readLines() + spokenPhrases.readLines()).filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t') }.groupingBy { it[0] + "\t" + it[1] }.fold(0) { most, row -> maxOf(most, row[2].toInt()) }.toMutableMap() // in two lists: the larger (飞书 1470 of user_fixes, 734 of new_words)
        chatFloor.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val (text, code, weight) = line.split('\t')
            domainFloors.merge(text + "\t" + code, weight.toInt(), ::maxOf)
        }
        // Sentence pattern verb + 完了/好了 + 吗/没 (user 2026-10-30: 测完了吗 came out 测验了吗 on nine-key): these
        // phrases sat near 200, below 洗澡了吗 and 吃药了吗 on the same keys; each one present gets at least 1000
        // (没 500). Generating the missing ones was tried and dropped: 上传完了吗 then read 上啊换完了吗.
        val resultQuestion = Regex("(.{1,3})(完了|好了)(吗|没)")
        for (name in listOf("base", "ext")) {
            var body = false
            for (line in File(root, "cn_dicts/$name.dict.yaml").readLines()) {
                if (line.trim() == "...") { body = true; continue }
                val fields = line.split('\t')
                if (!body || fields.size != 3) continue
                if (fields[2].toIntOrNull() == null) continue
                val text = fields[0]
                if (resultQuestion.matches(text)) {
                    domainFloors.merge(text + "\t" + fields[1], if (text.endsWith("吗")) 1000 else 500, ::maxOf)
                }
            }
        }
        // Web phrases that never occur in the subtitle, chat or wiki corpora (2026-10-30: 173,590, mostly from
        // tencent.dict: 玻璃打砂机, 未满十八岁勿进, 训练家) are dropped: nine-key 600 fresh SMS clauses 397 → 399 right,
        // 26-key unchanged. List built by D:/CyIME-Data/eval/junk-sweep-20261030 (count_all.py, remove-A.txt).
        val removed = java.util.zip.GZIPInputStream(removedWords.inputStream()).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.toHashSet()
        }
        // Names of people nobody knows (2026-11-14: guohaol showed 郭昊伦, tencent weight 50, and kept 过好了 from
        // being made). How the list was chosen is in its header: three-character ext/tencent words that start with a
        // common surname, appear whole in a public list of Chinese personal names, and are not famous (base.dict, the
        // chat and subtitle word model, or weight 150 and up keep them).
        removedNames.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapTo(removed) { it.trim() }
        // Classical poetry lines and rare four-character verses (2026-11-20: nine-key gezhileyi gave 何枝可依, not 搁置了一;
        // the word model scores 何枝可依 as one word, so one rare word beat three common ones). They belong in the
        // optional 古诗词名句 pack; how the list was chosen is in its header.
        removedPoetry.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapTo(removed) { it.trim() }
        // Phrase fragments: a dictionary word glued to a function character (逼一逼你, 比香港), rare (ext/tencent weight
        // under 150) and never in base.dict (2026-11-23: nine-key ai'zi'bing showed 逼一逼你 and 比香港 after 艾滋病).
        // Rime still composes them from the word and the character; how the list was chosen is in its header.
        removedFragments.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapTo(removed) { it.trim() }
        // A common word plus a homophone of a sentence-final particle that chat writes far less often than the word plus
        // the particle (2026-11-15: shengxiaoma gave 生肖马, not 生效吗, on every keyboard). One whole word beat 生效 + 吗 in
        // the sentence; the list is built by tools/ime_lab/particle_homophone_words.py, which never lists a base.dict word.
        removedParticleHomophones.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapTo(removed) { it.trim() }
        // 那 before 哪 (his rule: 那个 ahead of 哪个; ime5 2026-11-11 那几家 came after 哪几家). Where 那X and 哪X are both
        // words and X starts with a measure word or 几/些/一 (那几家, 那一种, 那些人), 那X gets at least 哪X's weight + 1.
        // A 那 form under 5% of its 哪 form is a misspelling, not a word of its own (那怕, 那一), and is left alone.
        val demonstrativeNext = (measureWords.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") } +
            listOf("几", "些", "一")).toSet()
        val naWeights = mutableMapOf<String, Pair<String, Int>>()
        for (name in listOf("base", "ext", "tencent")) {
            var body = false
            for (line in File(root, "cn_dicts/$name.dict.yaml").readLines()) {
                if (line.trim() == "...") { body = true; continue }
                val fields = line.split('\t')
                if (!body || fields.size !in 2..3 || !fields[0].contains('哪') && !fields[0].contains('那')) continue
                val weight = fields.last().toIntOrNull() ?: continue
                val code = if (fields.size == 3) fields[1] else ""
                val known = naWeights[fields[0]]
                if (known == null || known.second < weight) naWeights[fields[0]] = (code.ifEmpty { known?.first ?: "" }) to weight
            }
        }
        for ((text, which) in naWeights) {
            val at = text.indexOf('哪')
            if (at < 0 || at + 1 >= text.length || text.substring(at + 1, at + 2) !in demonstrativeNext) continue
            val that = text.substring(0, at) + "那" + text.substring(at + 1)
            val other = naWeights[that] ?: continue
            val code = which.first.ifEmpty { other.first }
            if (code.isEmpty() || that in removed || other.second * 20 < which.second || other.second > which.second) continue
            domainFloors.merge(that + "\t" + code, which.second + 1, ::maxOf)
        }
        val domainTexts = domainFloors.keys.associateBy { it.substringBefore('\t') }
        val domainPresent = mutableSetOf<String>()
        for (name in listOf("8105", "base", "ext", "tencent")) {
            val dict = File(root, "cn_dicts/$name.dict.yaml")
            var header = true
            val kept = if (name == "8105") dict.readLines() else dict.readLines().filter { line ->
                if (line.trim() == "...") header = false
                header || line.substringBefore('\t') !in removed
            }
            var body = false
            dict.writeText(kept.joinToString("\n", postfix = "\n") { line ->
                if (line.trim() == "...") body = true
                val fields = line.split('\t')
                // tencent has no code column (text, weight).
                val key = if (fields.size == 3) fields[0] + "\t" + fields[1] else domainTexts[fields[0]]
                val floor = if (body && fields.size in 2..3) key?.let(domainFloors::get) else null
                if (floor != null) domainPresent += key!!
                val weight = fields.last().toIntOrNull()
                if (floor == null || weight == null || weight >= floor) line
                else fields.dropLast(1).joinToString("\t") + "\t" + floor
            })
        }
        // 念错、口语念法：雾凇 others 表手收的（角色 jiao se、粘贴 nian tie）没写词频，算 0，九键上翻不到；提到表里的权重，
        // 词库里没有这个读音的（东莞 dong wan）加进 cyime_terms。不进 domainFloors：那张表按词找拼音，正确读音会被念错的顶掉。
        val misreadFloors = misread.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
            val (text, code, weight) = line.split('\t')
            text + "\t" + code to weight.toInt()
        }
        val misreadPresent = mutableSetOf<String>()
        for (name in listOf("base", "ext", "others")) {
            val dict = File(root, "cn_dicts/$name.dict.yaml")
            var body = false
            dict.writeText(dict.readLines().joinToString("\n", postfix = "\n") { line ->
                if (line.trim() == "...") body = true
                val fields = line.split('\t')
                val key = if (body && fields.size in 2..3) fields[0] + "\t" + fields[1] else ""
                val floor = misreadFloors[key]
                if (floor == null || !misreadPresent.add(key) || (fields.getOrNull(2)?.trim()?.toIntOrNull() ?: 0) >= floor) line
                else key + "\t" + floor
            })
        }
        // The upstream corrector clears ordinary spelling annotations after the
        // translator has generated them. Let the host retain that real spelling
        // for responsive candidate UI without disabling pronunciation corrections.
        // Lowercase short acronyms (kfc → KFC): upstream derives lowercase codes only from four letters up, so
        // a two/three-letter acronym needed its capitals. Derive them too; cyime_acronym_filter keeps such
        // an acronym out of the first four candidates (kfc is also the Chinese abbreviation 开发出).
        val meltEng = File(root, "melt_eng.schema.yaml")
        val lowerFour = "  - derive/^.{4,}\$/\\L\$0/\n"
        check(meltEng.readText().split(lowerFour).size == 2) { "Upstream melt_eng lowercase derivation changed" }
        meltEng.writeText(meltEng.readText().replace(lowerFour, lowerFour + "  - derive/^[A-Z]{2,3}\$/\\L\$0/\n"))
        acronymFilter.copyTo(File(root, "lua/cyime_acronym_filter.lua"), overwrite = true)
        // English words the user typed by hand come back as candidates (EnglishWordMemory.kt).
        englishMemory.copyTo(File(root, "lua/cyime_en_memory.lua"), overwrite = true)
        // One complete syllable (an, ai, en) keeps its single characters ahead of initial-letter words.
        singleSyllable.copyTo(File(root, "lua/cyime_single_syllable.lua"), overwrite = true)
        // 生僻字（瀺 chan…），Rime 选项 cyime_rare_chars 打开才出候选；设置默认关。表在下面生成。
        rareChars.copyTo(File(root, "lua/cyime_rare_chars.lua"), overwrite = true)
        // 生僻字排在同读音单字之后的过滤器（12-14），见 lua/cyime_rare_order.lua。
        rareOrder.copyTo(File(root, "lua/cyime_rare_order.lua"), overwrite = true)
        // 打希腊字母名出希腊字母（xita → θ），Rime 选项 cyime_greek_letters 打开才插入；设置默认关。
        greekLetters.copyTo(File(root, "lua/cyime_greek_letters.lua"), overwrite = true)
        // 时间日期快捷码（sj rq xq dt nl）不再占满第一屏：保前 2 个词，第一个格式第 3 位，其余格式仅在展开页显示。
        shortcutOrder.copyTo(File(root, "lua/cyime_shortcut_order.lua"), overwrite = true)
        val dateLua = File(root, "lua/date_translator.lua")
        val emptyCand = "local cand = Candidate('', seg.start, seg._end, text, '')"
        val timestampYield = "yield_cand(seg, string.format('%d', current_time))"
        val dateEntry = "function M.func(input, seg, env)"
        val dateSource = dateLua.readText()
        check(dateSource.split(emptyCand).size == 2 && dateSource.split(timestampYield).size == 2 && dateSource.split(dateEntry).size == 2) {
            "Upstream date translator changed"
        }
        dateLua.writeText(dateSource
            .replace(emptyCand, "local cand = Candidate('cyime_datetime', seg.start, seg._end, text, '')")
            .replace(dateEntry, "$dateEntry\n    if env.engine.context:get_option('_cyime_datetime_off') then return end")
            .replace(timestampYield, """
            local stamp = Candidate('timestamp', seg.start, seg._end, string.format('%d', current_time), '时间戳')
            stamp.quality = 100
            yield(stamp)
        """.trimIndent().replace("\n", "\n        ")))
        val lunarLua = File(root, "lua/lunar.lua")
        val lunarEntry = "function lunar_translator.func( input, seg, env )"
        val lunarSource = lunarLua.readText()
        check(lunarSource.split(lunarEntry).size == 2) { "Upstream lunar translator changed" }
        lunarLua.writeText(lunarSource.replace(lunarEntry,
            "$lunarEntry\n    if env.engine.context:get_option('_cyime_datetime_off') then return end"))
        // Unicode 码（雾凇 26 键大写 U 加十六进制，U2603 → ☃）：至少 4 位才出字符，U2、U23 这类不会被空格换成控制符、#；
        // 「再打一位」的 16 个字只列手机字体有的：基本平面（U260 → ☀☁☂☃…）和表情（U1f60 → 😀😁😂…）；
        // 别的 5 位码（U2603 后面的扩展 B 汉字、U62fc 后面的未分配码位）手机上是方框，不列。
        val unicodeLua = File(root, "lua/unicode.lua")
        val unicodeSource = unicodeLua.readText()
        val unicodeMinimum = "if ucodestr and #ucodestr > 1 then"
        val unicodeNext = "if code < 0x10000 then"
        check(unicodeSource.split(unicodeMinimum).size == 2 && unicodeSource.split(unicodeNext).size == 2) {
            "Upstream unicode translator changed"
        }
        unicodeLua.writeText(unicodeSource.replace(unicodeMinimum, "if ucodestr and #ucodestr >= 4 then")
            .replace(unicodeNext, "if code < 0x1000 or (code >= 0x1f00 and code <= 0x1faf) then"))
        val corrector = File(root, "lua/corrector.lua")
        val source = corrector.readText()
        val commentGate = "if env.keep_comment then"
        check(source.split(commentGate).size == 2) { "Upstream corrector comment gate changed" }
        corrector.writeText(source.replace(commentGate,
            "if env.keep_comment or env.engine.context:get_option(\"_cyime_candidate_comments\") then"))
        // 按键延迟（11-26）：这三个上游滤镜平常打拼音时原样放行每个候选，却要每个候选进一趟 Lua。
        // 加上 tags_match：用不上时 Rime 整个跳过滤镜（条件就是各自函数里「原样放行」的那个判断，候选不变）。
        fun gateLuaFilter(name: String, tail: String, gated: String) {
            val lua = File(root, "lua/$name.lua")
            val text = lua.readText()
            check(text.split(tail).size == 2) { "Upstream $name changed" }
            lua.writeText(text.replace(tail, gated))
        }
        gateLuaFilter("autocap_filter", "return autocap_filter", """
            -- CyIME：输入不是大写字母开头（或只有一个字符）时这个滤镜原样放行每个候选，让 Rime 整个跳过它，不进 Lua 循环。
            return { func = autocap_filter, tags_match = function(seg, env)
                local code = env.engine.context.input
                return #code > 1 and code:find("^%u") ~= nil
            end }
        """.trimIndent())
        gateLuaFilter("v_filter", "return v_filter", """
            -- CyIME：只有 v 加一个字符的输入才调整顺序，其余输入让 Rime 整个跳过这个滤镜。
            return { func = v_filter, tags_match = function(seg, env)
                local code = env.engine.context.input
                return #code == 2 and code:find("^v") ~= nil
            end }
        """.trimIndent())
        gateLuaFilter("reduce_english_filter", "return M", """
            -- CyIME：输入不在降频名单里时这个滤镜原样放行，让 Rime 整个跳过它。
            function M.tags_match(seg, env)
                return M.map[env.engine.context.input] == true
            end

            return M
        """.trimIndent())
        // Everyday words neither rime-ice list has (embarrassed, pizzas, pretending: 2,600 of them) join the full
        // list, so 26 键 offers them like any other word and 九键/14 键 index them below at the lowest weight. Five
        // letters and more: with four, hens and womb came before 很少 and 我们不 typed by initials. Words upstream
        // comments out (# mama) stay out.
        val everydayWords = everydayEnglish.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.trim().split(' ') }.map { it[0] to it[1].toInt() }
        run {
            val en = File(root, "en_dicts/en.dict.yaml")
            val known = listOf("en_ext", "en").flatMap { File(root, "en_dicts/$it.dict.yaml").readLines() }
                .map { it.removePrefix("#").substringBefore('\t').trim().lowercase(java.util.Locale.ROOT) }.toSet()
            val rows = everydayWords.map { it.first }.filter { w -> w.length >= 5 && w.all { it in 'a'..'z' } && w !in known }
            check(rows.size > 2000) { "english_completion_words.txt no longer adds words to en.dict.yaml" }
            en.appendText((if (en.readText().endsWith("\n")) "" else "\n") + rows.joinToString("\n", postfix = "\n") { "$it\t$it" })
        }
        // Re-index the pinned English word sources; never lowercase the displayed text.
        // Exact whole-word digits only: no abbreviation/completion collisions with Chinese.
        // Words of the bundled frequency-ordered english.txt, upstream's curated internet/brand list and
        // two-letter capitals are offered in Chinese T9, weighted by frequency rank. Beyond the 3000 most
        // common only words of five letters and more, at weight 1, so they never come before a commoner
        // word on the same keys and short ones (zoo, xi) do not sit among Chinese candidates of short
        // inputs (terminal used to be missing on nine keys).
        val greekNames4 = listOf(
            "alpha", "beta", "gamma", "delta", "epsilon", "zeta", "theta",
            "iota", "kappa", "lambda", "omicron", "sigma", "upsilon", "omega",
        )
        val commonEnglish = file("src/main/assets/english.txt").readLines().map { it.trim().lowercase(java.util.Locale.ROOT) }
            .filter { it.isNotEmpty() }.withIndex().filter { it.index < 3000 || it.value.length >= 5 }
            .associate { it.value to maxOf(1, 3000 - it.index) }
            .toMutableMap()
            .apply { greekNames4.forEach { this[it] = maxOf(this[it] ?: 0, 500) } }
        val english = linkedMapOf<String, String>()
        val english14 = linkedMapOf<String, String>()
        val digits = "22233344455566677778889999"
        // 14 keys: letter pairs share a key sent as its capital (qw → Q …); l and m are keys of their own.
        val keys14 = "ABCDEDGGUJJlmBOOQEATUCQZTZ"
        for (source in listOf("en_ext", "en")) {
            File(root, "en_dicts/$source.dict.yaml").useLines { lines ->
                var body = false
                lines.forEach { line ->
                    if (line.trim() == "...") body = true
                    else if (body && !line.startsWith("#")) {
                        val fields = line.split('\t')
                        if (fields.size >= 2 && fields[0].isNotBlank() &&
                            fields[1].length in 2..64 && fields[1].any { it in 'A'..'Z' || it in 'a'..'z' } &&
                            fields[1].all { it.code in 32..126 }) {
                            // Keep literal spelling as well as upstream aliases (Counter-Strike 2 -> CS2).
                            // Punctuation is implicit; literal digits retain their value. Do not lose
                            // an existing word's spelling when its upstream code is an abbreviation.
                            // en_ext is upstream's curated internet/brand list (ChatGPT, Minecraft); from the
                            // full word list keep common words and two-letter capitals (QQ, AI, PC).
                            // The rest of the full list (fuck, shit…: 26 keys type every one of them) at the lowest
                            // weight, from four letters up so short codes stay Chinese; before, 九键/14 键 could not
                            // type them at all.
                            val weight = commonEnglish[fields[0].lowercase(java.util.Locale.ROOT)]
                                ?: fields.getOrNull(2)?.toIntOrNull()?.takeIf { source == "en_ext" && it > 0 }
                                ?: 1000.takeIf { source == "en_ext" || fields[0].matches(Regex("[A-Z]{2}")) }
                                ?: 1.takeIf { fields[0].count { it in 'A'..'Z' || it in 'a'..'z' } >= 4 }
                                ?: return@forEach
                            for (spelling in listOf(fields[1], fields[0]).distinct()) {
                                if (spelling.length !in 2..64 || !spelling.all { it.code in 32..126 }) continue
                                val code = spelling.lowercase(java.util.Locale.ROOT).mapNotNull {
                                    when (it) { in 'a'..'z' -> digits[it - 'a']; in '0'..'9' -> it; else -> null }
                                }.joinToString("")
                                if (code.length < 2) continue
                                val row = fields[0] + "\t" + code + "\t" + weight
                                english.putIfAbsent(fields[0] + "\t" + code, row)
                                // 14 keys have no digit keys in letter mode: letters only.
                                val letters = spelling.lowercase(java.util.Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
                                if (letters.all { it in 'a'..'z' }) {
                                    val code14 = letters.map { keys14[it - 'a'] }.joinToString("")
                                    english14.putIfAbsent(fields[0] + "\t" + code14, fields[0] + "\t" + code14 + "\t" + weight)
                                }
                            }
                        }
                    }
                }
            }
        }
        // Mixed words' weights on the Chinese dictionary's scale (2026-11-11「都按权重算」: B站, 哆啦A梦, C罗 typed in
        // full sat 6th by a placing rule, off the candidate bar). data/cyime_mixed_word_counts.tsv holds each word's
        // public-corpus counts and the two scale factors; weight = lccc_scale × (LCCC + subs_to_lccc × subtitles), at
        // least 1 like the lowest base.dict entries. Ranking then follows Rime's own weight, no placing rule.
        val mixedWeights: Map<String, Long> = run {
            val lines = mixedWordCounts.readLines()
            fun factor(name: String) = lines.first { it.startsWith("#! $name\t") }.substringAfter('\t').trim().toDouble()
            val scale = factor("lccc_scale")
            val subs = factor("subs_to_lccc")
            lines.filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
                val f = line.split('\t')
                f[0] to maxOf(1L, Math.round(scale * (f[1].toLong() + subs * f[2].toLong())))
            }
        }
        check((mixedWeights["B站"] ?: 0) > 1000) { "Mixed word counts missing or rescaled" }
        // Words upstream's cn_en lacks (data/cyime_mixed_words.tsv: text, code as in cn_en.txt, least weight). The
        // public corpora predate them or seldom talk office software (AI漫剧 0 times in LCCC), so a floor as in
        // cyime_domain_terms.tsv keeps them typable; a larger corpus count still wins.
        val extraMixed: List<List<String>> = extraMixedWords.readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        check(extraMixed.all { it.size == 3 && it[1].all { c -> c in 'a'..'z' } && it[2].toLong() > 0 }) {
            "Bad row in data/cyime_mixed_words.tsv"
        }
        val mixedFloors = extraMixed.associate { it[0] to it[2].toLong() }
        fun mixedWeight(word: String) = maxOf(mixedWeights[word] ?: 1L, mixedFloors[word] ?: 1L)
        // The letters-only ones (CyIME, Cyletix, CySync, PPT, PDF) also go into melt_eng, the English that Chinese
        // 26 keys type without mixed input (off by default): 11-26 他「CyIME这个词英文打不出来」— before they were only
        // in cn_en (mixed input on) and the English words scheme. Spelled as in the file; melt_eng derives the
        // lowercase code. Words upstream already has are left alone.
        run {
            val enExt = File(root, "en_dicts/en_ext.dict.yaml")
            val known = listOf("en_ext", "en").flatMap { File(root, "en_dicts/$it.dict.yaml").readLines() }
                .map { it.substringBefore('\t') }.toSet()
            val rows = extraMixed.map { it[0] }.filter { w -> w.all { it in 'A'..'Z' || it in 'a'..'z' } && w !in known }
                .map { w -> w + "\t" + w + "\t" + mixedWeight(w) }
            if (rows.isNotEmpty()) enExt.appendText((if (enExt.readText().endsWith("\n")) "" else "\n") + rows.joinToString("\n", postfix = "\n"))
        }
        // cn_en.txt's lines, then the words it lacks, as "text<TAB>code".
        fun mixedSourceLines(): List<String> =
            File(root, "en_dicts/cn_en.txt").readLines() + extraMixed.map { it[0] + "\t" + it[1] }
        // Mixed Latin + Chinese words (B站, T恤, A股, 卡拉OK) from upstream's 26-key cn_en table (letters + full pinyin),
        // encoded the same way, so 九键 and 14 键 type them like English words and learn them the same way.
        mixedSourceLines().let { lines ->
            lines.forEach { line ->
                if (line.startsWith("#")) return@forEach
                val fields = line.split('\t')
                if (fields.size < 2 || fields[0].isBlank() || fields[1].length !in 2..64 ||
                    !fields[1].all { it in 'A'..'Z' || it in 'a'..'z' }) return@forEach
                val letters = fields[1].lowercase(java.util.Locale.ROOT)
                val code = letters.map { digits[it - 'a'] }.joinToString("")
                val weight = mixedWeight(fields[0])
                english.putIfAbsent(fields[0] + "\t" + code, fields[0] + "\t" + code + "\t" + weight)
                val code14 = letters.map { keys14[it - 'a'] }.joinToString("")
                english14.putIfAbsent(fields[0] + "\t" + code14, fields[0] + "\t" + code14 + "\t" + weight)
            }
        }
        // 26 keys' mixed words, learned (2026-11-09「打 bzhan 选了 B站 记不住」): upstream reads en_dicts/cn_en.txt as a
        // read-only stabledb, so a pick was never remembered. The same words and codes (both Bzhan and bzhan) become
        // the cyime_cn_en table with a user dictionary, compiled by its own dependency schema like cyime_t9_english;
        // weights from data/cyime_mixed_word_counts.tsv (above); a picked word gains weight like any learned word.
        val cnEnWords = linkedSetOf<String>()
        mixedSourceLines().let { lines ->
            lines.forEach { line ->
                if (line.startsWith("#")) return@forEach
                val fields = line.split('\t')
                if (fields.size < 2 || fields[0].isBlank() || fields[1].length !in 2..64 ||
                    !fields[1].all { it in 'A'..'Z' || it in 'a'..'z' }) return@forEach
                cnEnWords.add(fields[0] + "\t" + fields[1] + "\t" + mixedWeight(fields[0]))
            }
        }
        check(cnEnWords.any { it.startsWith("B站\tbzhan\t") }) { "Upstream cn_en table changed" }
        // Mixed words inside a sentence (2026-11-13 group chat: 「B站上面的视频很好看」「我C盘红了」): the cn_en table
        // matches only on its own, so the sentence maker never had B站 and read bzhan… as 不站…. Its acronym words
        // (capital letters and Chinese: B站, X光片, AD钙奶) also go into the pinyin dictionary with the same weights.
        // Capitals join the syllable after them (B站 = Bzhan, AD钙奶 = ADgai nai), or the one before when they end the
        // word; such a syllable is typed as its lowercase letters, spelled as an abbreviation (rime_ice speller
        // below): input of initials keeps the same syllable graph (bzd, xgp), and B站 against 霸占 for bzhan is
        // decided by weight. librime's stray-initial check counts such a long abbreviation as typed in full.
        val hanReadings = HashMap<Int, MutableSet<String>>()
        run {
            var body = false
            File(root, "cn_dicts/8105.dict.yaml").forEachLine { line ->
                if (line.trim() == "...") { body = true; return@forEachLine }
                val f = line.split('\t')
                if (body && f.size >= 2 && f[0].codePointCount(0, f[0].length) == 1 && f[1].matches(Regex("[a-z]+")))
                    hanReadings.getOrPut(f[0].codePointAt(0)) { linkedSetOf() }.add(f[1])
            }
        }
        fun capitalSyllables(text: String, code: String): String? {
            val points = text.codePoints().toArray()
            // Each character's piece of the code: a capital its own letter, a Chinese character one of its readings.
            fun walk(i: Int, at: Int): List<String>? {
                if (i == points.size) return if (at == code.length) emptyList() else null
                val c = points[i]
                if (c in 'A'.code..'Z'.code) {
                    if (at >= code.length || code[at] != c.toChar().lowercaseChar()) return null
                    return walk(i + 1, at + 1)?.let { listOf(c.toChar().toString()) + it }
                }
                for (s in hanReadings[c].orEmpty())
                    if (code.startsWith(s, at)) walk(i + 1, at + s.length)?.let { return listOf(s) + it }
                return null
            }
            val pieces = walk(0, 0) ?: return null
            val syllables = mutableListOf<String>()
            var capitals = ""
            for (piece in pieces) {
                if (piece[0] in 'A'..'Z') capitals += piece
                else { syllables += capitals + piece; capitals = "" }
            }
            if (capitals.isNotEmpty()) { if (syllables.isEmpty()) syllables += capitals else syllables[syllables.lastIndex] += capitals }
            return syllables.joinToString(" ")
        }
        // These acronyms stay out of sentences: on 14 keys their letters are the start of everyday pinyin (ACG = the keys
        // of chi f, xia ch), so 回家吃饭 showed 规矩ACG halfway (12-14, 29 of 2000 chat sentences; 0 without them, no final
        // first choice changed). Typed on their own they still come up, from cyime_cn_en and cyime_k14_english.
        val aloneOnly = setOf("ACG", "UED", "CET", "OOC")
        val sentenceMixedWords = cnEnWords.mapNotNull { row ->
            val (text, code, weight) = row.split('\t')
            if (text in aloneOnly) return@mapNotNull null
            // Capitals and Chinese (B站), or an acronym of capitals only (PPT), which no pinyin spells.
            val acronym = text.length >= 2 && text.all { it in 'A'..'Z' }
            if (code != code.lowercase(java.util.Locale.ROOT) || text.none { it in 'A'..'Z' } ||
                (!acronym && text.none { Character.isIdeographic(it.code) })) return@mapNotNull null
            // Only words that start with capitals, each capital at the start of its syllable (B站 = Bzhan, AI漫剧 =
            // AIman ju): nine keys share this dictionary. Until 2026-12-21 such a syllable had no spelling in digits,
            // so nine-key lookups never reached it; since then t9_pinyin.schema.yaml spells the common words'
            // syllables of capitals followed by pinyin as the keys of their lowercase letters (Bzhan = 29426), so B站
            // joins nine-key sentences too (待办 A146; the list is checked below, where "common" is computed), while
            // a syllable of capitals alone (PPT) stays without digits there.
            // 维生素C (wei sheng suC) or 阿Q精神 (a Qjing shen) would
            // hang under wei/a, and 维C (weiC, nine keys 934C) completes 934: both lengthened every nine-key lookup
            // (table_edges +0.69%). They stay whole words in cyime_cn_en, typed on their own as before.
            capitalSyllables(text, code)?.takeIf { s ->
                s[0] in 'A'..'Z' && s.split(' ').all { syllable -> syllable[0] in 'A'..'Z' || syllable.none { it in 'A'..'Z' } }
            }?.let { "$text\t$it\t$weight" }
        }.distinct()
        check(sentenceMixedWords.any { it.startsWith("B站\tBzhan\t") } && sentenceMixedWords.size > 150) {
            "Mixed words for sentences missing"
        }
        File(root, "cyime_mixed.dict.yaml").writeText(
            "# Generated from bundled rime-ice en_dicts/cn_en.txt; licenses retained alongside sources.\n" +
            "---\nname: cyime_mixed\nversion: \"1\"\nsort: by_weight\n...\n" +
            sentenceMixedWords.joinToString("\n", postfix = "\n"))
        File(root, "cyime_cn_en.dict.yaml").writeText(
            "# Generated from bundled rime-ice en_dicts/cn_en.txt; licenses retained alongside sources.\n" +
            "---\nname: cyime_cn_en\nversion: \"1\"\nsort: by_weight\n...\n" +
            cnEnWords.joinToString("\n", postfix = "\n"))
        File(root, "cyime_cn_en.schema.yaml").writeText(
            "# Internal compilation dependency, not a user-visible input mode.\n" +
            "schema:\n  schema_id: cyime_cn_en\n  name: 中英混合词依赖\n  version: \"1\"\n" +
            "engine:\n  processors: [speller, selector, express_editor]\n  segmentors: [abc_segmentor]\n" +
            "  translators: [table_translator]\n" +
            "speller:\n  alphabet: \"zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA\"\n  algebra: []\n" +
            "translator:\n  dictionary: cyime_cn_en\n  enable_completion: true\n  enable_sentence: false\n")
        // How common each English word and mixed word is in Chinese text, on the Chinese dictionary's scale (2026-12-04,
        // 他：「应该区分常用中英文 比如bug都在 不过 前面 这种就不合理 但是ok这种中文也常用的应该在前面」「中英混输就应该控制那些
        // 不常用的词 就不能打出来」). cyime_candidate_policy reads it (candidate_policy.cc, EnglishWeight): with 中英混输
        // off a Chinese layout lists only common ones, and an English word typed in full goes up past guessed Chinese
        // abbreviations only while they are less common than it (bug stays after 不过, ok goes before 偶看).
        // English: data/cyime_english_chat_ml.tsv (word model counts of English written next to Chinese,
        // tools/ime_lab/english_chat_ml.py), weight exp(ML + zh_scale). Mixed words: the weights above (public corpus
        // counts). The IME's own words (data/cyime_mixed_words.tsv: CyIME, PDF, UU远程) always count as common.
        // Common = at least the median weight of base.dict's two-character words (a word as common as a typical
        // Chinese word). Words not listed (en_ext's brand names, which the word model does not count) are not
        // measured, and keep their old place.
        run {
            val lines = englishChatMl.readLines()
            val scale = lines.first { it.startsWith("#! zh_scale\t") }.substringAfter('\t').trim().toDouble()
            val twoCharWeights = mutableListOf<Long>()
            var body = false
            File(root, "cn_dicts/base.dict.yaml").forEachLine { line ->
                if (line.trim() == "...") { body = true; return@forEachLine }
                val f = line.split('\t')
                if (body && f.size == 3 && f[0].codePointCount(0, f[0].length) == 2 && f[0].all { Character.isIdeographic(it.code) })
                    f[2].toLongOrNull()?.let { twoCharWeights += it }
            }
            check(twoCharWeights.size > 100000) { "base.dict.yaml two-character words missing" }
            twoCharWeights.sort()
            val common = twoCharWeights[twoCharWeights.size / 2]
            val weights = linkedMapOf<String, Long>()
            fun put(text: String, weight: Long) = weights.merge(text.lowercase(java.util.Locale.ROOT), maxOf(1L, weight), ::maxOf)
            lines.filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                val f = line.split('\t')
                put(f[0], Math.round(Math.exp(f[1].toDouble() + scale)))
            }
            mixedWeights.forEach { (text, weight) -> put(text, weight) }
            extraMixed.forEach { put(it[0], maxOf(mixedWeight(it[0]), common)) }
            greekNames4.forEach { put(it, common) }
            check((weights["ok"] ?: 0) >= common && (weights["b站"] ?: 0) >= common && (weights["meeting"] ?: common) < common) {
                "English chat weights rescaled: ok ${weights["ok"]}, B站 ${weights["b站"]}, meeting ${weights["meeting"]}, common $common"
            }
            // Nine keys spell the syllables of common mixed words only (2026-12-21, 待办 A146「B站过来的 也打不出来」):
            // capitals followed by pinyin (Bzhan, Txu, Cpan) of a word at least as common as above. Each spelling is
            // looked up on every nine-key press (host replay, 1823 keys: all 258 syllables table_edges +13.4%, the
            // common 139 +8.6%), and 他 12-04 asked that uncommon mixed words be held back. The rule is one line of
            // assets/rime_chinese/t9_pinyin.schema.yaml, which ships as written, so it is compared here.
            val nineKeySyllables = sentenceMixedWords.flatMap { row ->
                val (text, code, _) = row.split('\t')
                if ((weights[text.lowercase(java.util.Locale.ROOT)] ?: 0L) < common) emptyList()
                else code.split(' ').filter { it.matches(Regex("[A-Z]+[a-z]+")) }
            }.toSortedSet()
            val nineKeyRule = "    - derive/^(" + nineKeySyllables.joinToString("|") + ")\$/\\L\$1/"
            check(nineKeySyllables.contains("Bzhan") && nineKeySyllables.size in 50..400) {
                "Common mixed syllables for nine keys missing: ${nineKeySyllables.size}"
            }
            check(file("src/main/assets/rime_chinese/t9_pinyin.schema.yaml").readLines().contains(nineKeyRule)) {
                "t9_pinyin.schema.yaml: the nine-key spelling of common mixed words differs from the dictionary. " +
                    "Replace its derive line that lists Bzhan with:\n$nineKeyRule"
            }
            File(root, "cyime_english_weights.txt").writeText(
                "# 中文里英文词、中英混合词有多常用（和雾凇中文词同一把尺子），由 prepareChineseDictionaries 生成。\n" +
                "#! common\t$common\n" + weights.entries.joinToString("\n", postfix = "\n") { it.key + "\t" + it.value })
        }
        File(root, "cyime_t9_english.dict.yaml").writeText(
            "# Generated from bundled rime-ice en_dicts; licenses retained alongside sources.\n" +
            "---\nname: cyime_t9_english\nversion: \"1\"\nsort: by_weight\n...\n" +
            english.values.joinToString("\n", postfix = "\n"))
        File(root, "cyime_k14_english.dict.yaml").writeText(
            "# Generated from bundled rime-ice en_dicts; licenses retained alongside sources.\n" +
            "---\nname: cyime_k14_english\nversion: \"1\"\nsort: by_weight\n...\n" +
            english14.values.joinToString("\n", postfix = "\n"))
        // English words scheme (assets/rime_chinese/cyime_english.schema.yaml): letters compose first and the
        // word is chosen from candidates, like pinyin. The bundled frequency-ordered english.txt gives the common
        // words their order (rank 1 weighs 10000), spelled the way rime-ice spells them where it only has a
        // capitalised form (i -> I, january -> January); every other literal rime-ice word (letters and
        // apostrophes only, no abbreviation aliases) follows at weight 1. Codes are lowercase; contractions
        // also get their code without the apostrophe (dont -> don't). Capitals are derived in the schema.
        File(root, "cyime_english.dict.yaml").writeText(cyimeEnglishWords(
            file("src/main/assets/english.txt").readLines(),
            listOf("en_ext", "en").flatMap { File(root, "en_dicts/$it.dict.yaml").readLines() },
            file("src/main/assets/english_contractions.txt").readLines(),
            extraMixed.map { it[0] }.filter { w -> w.all { it in 'A'..'Z' || it in 'a'..'z' } }, everydayWords))

        // Units written in mixed capitals (data/cyime_units.txt): a table of their own that only melt_eng imports, so that
        // the nine-key and 14-key tables and the English words scheme above do not get them.
        run {
            val units = casedUnits.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            check(units.size > 30 && units.all { u -> u.all { it in 'A'..'Z' || it in 'a'..'z' } && u.any { it in 'A'..'Z' } }) {
                "Bad row in data/cyime_units.txt"
            }
            val known = listOf("en_ext", "en").flatMap { File(root, "en_dicts/$it.dict.yaml").readLines() }
                .map { it.substringBefore('\t') }.toSet()
            File(root, "en_dicts/cyime_units.dict.yaml").writeText(
                "---\nname: cyime_units\nversion: \"1\"\nsort: original\n...\n" +
                units.filter { it !in known }.joinToString("\n", postfix = "\n") { "$it\t$it" })
            val melt = File(root, "melt_eng.dict.yaml")
            val lastImport = Regex("(?m)^  - en_dicts/en\\b.*$")
            check(lastImport.findAll(melt.readText()).count() == 1) { "Upstream melt_eng imports changed" }
            melt.writeText(melt.readText().replace(lastImport) { it.value + "\n  - en_dicts/cyime_units" })
        }

        // Same engine, dictionary and options as Chinese26; only the keyboard arrangement differs.
        // A sentence-final particle (吧, 呗, 呢…, app/data/sentence_final_particles.txt) is penalised as the first
        // word of a composed sentence, and sentences may choose among four single-character homophones per
        // syllable (only one before, so 把地址给我 became 吧地址给我 once 吧 outweighed 把). Patched Poet /
        // ScriptTranslator, see docs/development/chat-base-weights-20261018.md.
        // Measure words (个, 只…, app/data/sentence_measure_words.txt) never start a sentence either (哥你好 → 个你好).
        val particles = (finalParticles.readLines() + measureWords.readLines()).map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        check(particles.isNotEmpty()) { "No sentence-final particles in ${finalParticles.name}" }
        // 简/繁 converts to Taiwan everyday forms (台灣, 計畫, 了解): assets/rime_chinese/opencc/cyime_s2tw.json,
        // built by tools/opencc/build_cyime_opencc.py. Upstream's s2t.json gives 臺灣 and was never bundled.
        // 时间, 日期 and 星期 are followed by the current time or date (librime-t9 datetime_filter.h), the same
        // filter as the nine-key and 14-key schemas; before traditionalize so 周六 converts with the rest.
        fun withDatetimeHints(schema: String) = schema.replace("\n    - simplifier@traditionalize",
            "\n    - cyime_datetime\n    - simplifier@traditionalize")
            .also { check(it.split("\n    - cyime_datetime\n").size == 2) { "Upstream traditionalize filter changed" } }
        // 候选显示全部表情 (default off, Rime option cyime_emoji_all): placed right before simplifier@emoji so common
        // and colloquial emoji stay first when both are enabled, while uncommon/newer emoji from emoji.txt still appear.
        fun withAllEmoji(schema: String) = schema.replace("\n    - simplifier@emoji",
            "\n    - simplifier@cyime_emoji_all\n    - simplifier@emoji")
            .also { check(it.split("\n    - simplifier@cyime_emoji_all\n").size == 2) { "Upstream emoji filter changed" } } +
            "\ncyime_emoji_all:\n  option_name: cyime_emoji_all\n  opencc_config: cyime_emoji_all.json\n  inherit_comment: false\n"
        // 打符号名出符号 (default off, Rime option cyime_symbol_names): 加号 is followed by +, 问号 by ？ and ?.
        // Table assets/rime_chinese/opencc/cyime_symbols.json, shared with the nine-key and 14-key schemas; after
        // the emoji filter so the symbols come right after the word, before traditionalize like datetime.
        fun withSymbolNames(schema: String) = schema.replace("\n    - simplifier@traditionalize",
            "\n    - simplifier@cyime_symbols\n    - simplifier@traditionalize")
            .also { check(it.split("\n    - simplifier@cyime_symbols\n").size == 2) { "Upstream traditionalize filter changed" } } +
            "\ncyime_symbols:\n  option_name: cyime_symbol_names\n  opencc_config: cyime_symbols.json\n  inherit_comment: false\n"
        // 化学式 (default off, Rime option cyime_chemical_formulas): 硫酸亚铁 is followed by FeSO₄, 高锰酸钾 by KMnO₄.
        // Table assets/rime_chinese/opencc/cyime_chemistry.json, shared with the nine-key, 14-key and Zhuyin schemas.
        fun withChemicalFormulas(schema: String) = schema.replace("\n    - simplifier@traditionalize",
            "\n    - simplifier@cyime_chemistry\n    - simplifier@traditionalize")
            .also { check(it.split("\n    - simplifier@cyime_chemistry\n").size == 2) { "Upstream traditionalize filter changed" } } +
            "\ncyime_chemistry:\n  option_name: cyime_chemical_formulas\n  opencc_config: cyime_chemistry.json\n  inherit_comment: false\n"
        // 打希腊字母名出希腊字母 (default off, Rime option cyime_greek_letters): xita, pi, alpha put θ Θ, π Π, α Α third,
        // after every reordering filter (acronym, single syllable) so the first two candidates stay; skipped while off.
        fun withGreekLetters(schema: String) = schema.replace("\n    - simplifier@traditionalize",
            "\n    - lua_filter@*cyime_greek_letters\n    - simplifier@traditionalize")
            .also { check(it.split("\n    - lua_filter@*cyime_greek_letters\n").size == 2) { "Upstream traditionalize filter changed" } }
        // 我的短语（user_table）里写的「余」照写的出（余宛如，用户 11-12）：traditionalize 跳过短语，
        // traditionalize_user 用 cyime_s2tw_user.json 转它们（没有词组管着的「余」不改）；别的候选照旧只转一次。
        // Same block in the nine-key and 14-key schemas (assets/rime_chinese); after the other filters wrap traditionalize.
        fun withUserPhraseForms(schema: String): String {
            val block = Regex("(?m)^traditionalize:\\n((?:  .*\\n)+)").find(schema)
                ?: error("Upstream traditionalize block changed")
            check(!block.value.contains("excluded_types")) { "Upstream traditionalize now excludes types" }
            // rime-ice writes the filter with a trailing comment (`- simplifier@traditionalize   # 简繁切换`).
            val filter = Regex("(?m)^    - simplifier@traditionalize(?![\\w_])[^\\n]*\\n")
            check(filter.findAll(schema).count() == 1 && schema.split("\ntraditionalize:\n").size == 2) {
                "Upstream traditionalize filter changed" }
            val tags = block.groupValues[1].lineSequence().firstOrNull { it.startsWith("  tags:") }
            return schema.replace(filter) { it.value + "    - simplifier@traditionalize_user\n" }
                .replace("\ntraditionalize:\n", "\ntraditionalize:\n  excluded_types: [user_table]\n") +
                "\ntraditionalize_user:\n  option_name: traditionalization\n  opencc_config: cyime_s2tw_user.json\n" +
                "  tips: none\n  excluded_types: [simplified]\n" + (tags?.let { "$it\n" } ?: "")
        }
        fun taiwanForms(schema: String) = schema.replace("  opencc_config: s2t.json ", "  opencc_config: cyime_s2tw.json ")
            .also { check(it.contains("  opencc_config: cyime_s2tw.json ")) { "Upstream traditionalize config changed" } }
        val vuRule = "    - derive/^([jqxy])v/\$1u/\n"
        val cnEnStable = "\ncn_en:\n  dictionary: \"\"\n  user_dict: en_dicts/cn_en\n  db_class: stabledb\n"
        val baseSchema = taiwanForms(File(root, "rime_ice.schema.yaml").readText())
            .also { check(it.split(cnEnStable).size == 2) { "Upstream cn_en translator changed" } }
            .replace(cnEnStable, "\ncn_en:\n  dictionary: cyime_cn_en\n  enable_user_dict: true\n")
            // Same footing as a fully typed pinyin word (script translator: initial_quality 1.2 + full coverage 1.0;
            // a table candidate gets neither), so the weight decides between B站 and 霸占 for bzhan (2026-11-11).
            .let { val q = "\n  initial_quality: 0.5\n  comment_format:\n    - xform/^.+\$//\n"
                check(it.split(q).size == 2) { "Upstream cn_en quality changed" }
                it.replace(q, "\n  initial_quality: 2.2\n  comment_format:\n    - xform/^.+\$//\n") }
            .replace("\ntranslator:\n",
            "\ntranslator:\n  enable_correction: true\n  cyime_neighbor_correction: true\n" +
            // One letter pressed five times or more is one character as often (hhhhh 哈哈哈哈哈, #1246). Longer runs were pieced
            // together from words (hhhhhhhhhhhh 红红火火恍恍惚惚红红火火). Made from the public LCCC chat counts and
            // the dictionary's weights by tools/ime_lab/repeated_letters.py; a letter without a row keeps the sentence.
            "  cyime_repeated_letters:\n" +
            "    a: 啊 a\n" +
            "    b: 不 bu 叭 ba 别 bie 棒 bang\n" +
            "    c: 吃 chi 猜 cai 冲 chong 蹭 ceng\n" +
            "    d: 等 deng 对 dui 嘟 du 当 dang\n" +
            "    e: 呃 e 鹅 e 额 e 饿 e\n" +
            "    f: 烦 fan 发 fa 飞 fei\n" +
            "    g: 给 gei 呱 gua 嘎 ga 过 guo\n" +
            "    h: 哈 ha 嘿 hei 好 hao 呵 he\n" +
            "    j: 啾 jiu 姐 jie 急 ji 剪 jian\n" +
            "    k: 快 kuai 咳 ke 咔 ka 看 kan\n" +
            "    l: 啦 la 来 lai 略 lve 六 liu\n" +
            "    m: 喵 miao 某 mou 没 mei 美 mei\n" +
            "    n: 你 ni 那 na 哪 na 呐 na\n" +
            "    o: 哦 o 噢 o\n" +
            "    p: 砰 peng 呸 pei 拍 pai 噗 pu\n" +
            "    q: 去 qu 钱 qian 前 qian 亲 qin\n" +
            "    r: 热 re 肉 rou 忍 ren\n" +
            "    s: 是 shi 刷 shua 帅 shuai 啥 sha\n" +
            "    t: 太 tai 突 tu 退 tui 甜 tian\n" +
            "    w: 呜 wu 哇 wa 汪 wang 喂 wei\n" +
            "    x: 嘻 xi 谢 xie 行 xing 笑 xiao\n" +
            "    y: 有 you 呀 ya 又 you 嘤 ying\n" +
            "    z: 走 zou 啧 ze 转 zhuan 最 zui\n" +
            // chen can also end a phrase as che + abbreviated ne (他在等车呢).
            "  preserve_final_ne: true\n" +
            // A doubled letter typed once where syllables meet (chengong → 成功 second, after the typed 陈宫), shown
            // only when the corrected word is 20 times as common as the typed reading (docs/development/typo-correction-20261021.md).
            "  cyime_doubled_letter_correction: true\n" +
            // Two neighbouring letters typed swapped (lnu → 论) read as one edit; full pinyin only, not double pinyin.
            "  cyime_transposition_correction: true\n" +
            // The swapped pair was only looked for in the last three letters of the input, so a swap typed earlier in
            // a sentence was never read (woxaing..., 22% of swapped clauses right). With this it is looked for in
            // every syllable. 2026-11-17 cloud engine, 6457 real SMS clauses nobody trained on, typed by the finger
            // model: clauses with one swap 19.2% -> 43.6% first choice; alone on 2000 clauses 39 fixed, none broken.
            "  cyime_transposition_anywhere: true\n" +
            // After a pause a sentence is also read with one letter left out, one too many or two in the wrong order, by both
            // models (T9DecodeJoint search_edits, 2026-12-25), each at the price of a tap this far off (ln). 4.6 finds more
            // (1302 of 2399 with a letter left out, against 1121; 449 without) and takes more from sentences with one key
            // pressed for the next (1847 without, 1778 at 4.6, 1822 now): tools/ime_lab/touch_sim/README.md.
            // Two keys swapped are cheaper (2026-12-26): one such place a key, against one for every key that may be missing.
            // Across two syllables too (t9_crossed_swap.h).
            "  cyime_pause_edit_cost: 6.6\n  cyime_pause_swap_cost: 3.5\n" +
            // One letter typed too many inside a syllable (zhonng → 中, shhi → 是), only as an extra key press
            // (same key twice or a neighbour); same 20x gate, never first (docs/development/typo-correction-20261021.md).
            "  cyime_extra_letter_correction: true\n" +
            // A word read through an extra letter never joined a sentence ("never first" above), so a key pressed
            // twice inside a sentence was never fixed (woomenquchifan: 0.4% right). With this the reading of the same
            // key pressed twice (not of a neighbour touched with it: dawojia must stay 大我家, not 到家) joins the
            // sentences and leads by t9/slip_correction_margin like any slip; not at the end of the input when the
            // letter is a syllable of its own (dianhuaa is 电话啊: 0.59% of 30772 real clauses end that way).
            // 2026-11-17, the same 6457 clauses: one key twice 0.4% -> 65.9%; all three options together, typed with
            // the finger model's errors 50.3% -> 56.6% first choice (429 fixed, 24 broken), neighbour keys only
            // 70.4% -> 70.7% (35 / 18), typed without error 2 fixed, 5 broken; must-pass 1193: none broken.
            "  cyime_extra_letter_sentences: true\n" +
            // Typed letters that read only with an initial standing alone before the last syllable (zhe'b'zhe'b'g), when
            // neighbour corrections read them in full (zhen'zheng): such an initial weighs as a slip and the corrected
            // sentence comes first; long input is corrected from its start (docs/development/typo-correction-20261021.md).
            "  cyime_stray_initial_correction: true\n" +
            // The final g left off (yianzhuan 已安装, xiwan 希望; 600 of the 1500 most common words end in ng): the
            // letters that end the input on -n are also read as the -ng syllable, as a correction. Such a word is
            // listed among the typed words by weight (0.01 like any correction: yijin 一斤 一进 已经) and leads a typed
            // word only when 2000 times as common, as other corrections do; against a typed sentence see
            // t9/final_g_word_margin below. 2026-11-12 cloud engine, the 600 words with the g left off: first 112 -> 306,
            // first three 115 -> 533, first five 116 -> 580; 3000 correctly typed words ending in -n all kept first.
            "  cyime_final_g_correction: true\n" +
            "  sentence_char_homophones: 4\n  sentence_position_penalty: -2.0\n" +
            "  sentence_position_final_only: [${particles.joinToString(", ")}]\n" +
            // 把/被 open a verb phrase and never end a sentence: shuoshuobei is 说说呗, not 说说被.
            "  sentence_position_initial_only: [把, 被]\n" +
            // Sixteen sentences for t9/sentence_rescore to choose from (the menu still shows one); the cutoff
            // keeps Rime from dropping alternatives whose weight is a word penalty away. Four until 2026-11-17: of 363
            // wrong first choices on 2000 correctly typed real SMS clauses, the right sentence was not among the
            // sentences in 9%. 6457 more such clauses: 16 (short input 32) fixed 75 and broke 20; with
            // t9/rescore_rime_weight 0.15, 8 / 16 fixed 107 and broke 33, 16 / 32 141 and 47, 32 / 64 167 and 58.
            // Sixteen cost 14.5% of a key (exact instruction counts; 21.8% before Poet::MakeSentences stopped
            // rebuilding each line's context for every word), and the whole 2026-11-17 batch together is still 5.8%
            // under the engine it replaces.
            // 32 since 2026-11-28 (16 before): the word model only sees the sentences Rime makes by dictionary weight,
            // and the right one was often ranked 17th or lower. tune-1127 (6457 SMS clauses, v10c, PC engine): first
            // choice 4963 -> 4990 on full pinyin, 4973 -> 4999 on double pinyin (30 gained, 3 lost); per key +8% (64: +42
            // sentences for +39% a key, 128: +45 for +92%).
            "  max_sentences: 32\n  sentence_cutoff_threshold: 100\n" +
            // Sentences of short input (four syllables at most) choose from two words per span, not one: liangkuaile
            // could only be 两块 + 了, 凉快 never reached a sentence. And after the four n-best, four more whose words
            // before the last differ (the n-best is often one word with four last characters: 语言过 语言国 语言果
            // 语言锅, no 预言过). 2026-11-12 cloud engine, 68843 two- to four-character phrases of 51 patterns typed in
            // full: first choice 48351 -> 50613 (2500 gained, 238 lost); long input keeps one word per span (with two,
            // 我用纸折成了一个纸船 became 我用指着成了一个只穿).
            "  sentence_word_homophones: 2\n  sentence_word_max_syllables: 4\n  sentence_other_prefixes: 4\n" +
            // sentence_near_homophone_margin: a sentence may also use the second dictionary word of a span of letters
            // when its dictionary weight is within this much (ln) of the first word's; such sentences are searched
            // in a beam of their own and come after the n-best, so no sentence made before is lost. Long input kept
            // one word per span, so the word model never saw 我妈 beside 我吗 or 充了 beside 冲了 (49707 : 13049).
            // The numbers are with t9/near_homophone_penalty below.
            "  sentence_near_homophone_margin: 3.5\n" +
            // Short input (the same four syllables) also gets eight sentences to choose from, not four, and long
            // input goes without the other-prefix sentences. Of the short phrases still wrong with four, the right
            // one was not among the sentences 1469 times in 1555 (shazhushi: 杀猪是 刹住是 啥注释 啥主食, no 杀猪时).
            // 68843 short phrases: first choice 50613 -> 50927 (348 gained, 34 lost; of the 36 the two-word change had
            // made clearly worse, all are right again). Sixteen sentences cost 8% on the per-key p95 of short input,
            // eight 2%; for all lengths eight cost 5% on long input (cloud engine, rough).
            // 32 since 2026-11-17, with max_sentences 16 above.
            "  sentence_short_max_sentences: 32\n")
            // rime-ice's force_gc translator runs a Lua collection step on every key. librime-lua already does one when
            // each of its translations is released and a full collection every 256, so this one only costs time:
            // 2026-11-17 host engine, exact instruction counts over 546 keys: 4.8% of a key; the Lua heap goes from
            // 0.78 to 0.98 MB, the process +0.4 MB (median), the candidates are the same on every key.
            .also { check(it.contains("\n    - lua_translator@*force_gc")) { "Upstream rime_ice translator list changed" } }
            .lineSequence().filterNot { it.contains("- lua_filter@*long_word_filter") || it.contains("- lua_translator@*force_gc") }
            .flatMap { if (it.contains("- lua_filter@*autocap_filter")) sequenceOf(it, "    - lua_filter@*cyime_shortcut_order", "    - lua_filter@*cyime_acronym_filter",
                "    - lua_filter@*cyime_single_syllable", "    - lua_filter@*cyime_en_memory")
                // 中英混输 (zhegefeaturemingtianreviewyixia → 这个feature明天review一下): the engine's cyime_mixed_input
                // translator and cyime_mixed_order filter (librime_jni/mixed_input.cc), Rime option cyime_mixed_input,
                // default off. The same two in double pinyin below and in the 14-key schemas (assets/rime_chinese).
                else if (it == "    - script_translator") sequenceOf(it, "    - cyime_mixed_input",
                    "    - lua_translator@*cyime_rare_chars") else sequenceOf(it) }
            .joinToString("\n")
            .replace("  filters:\n", "  filters:\n    - cyime_candidate_policy\n    - cyime_mixed_order\n    - lua_filter@*cyime_rare_order\n")
            // ü after n and l is typed v, as pinyin writes it (nv 女, lv 绿, nve 虐); nu and lu read only nu and lu.
            // From 11-03 to 12-01 nü and lü also read nu and lu as a fuzzy spelling, and since the fuzzy reading
            // counted as typed, nu showed 女 before 怒 努 and nuer 女儿 before 努尔 (26-key only).
            // A mixed word's syllable (B站 = Bzhan, cyime_mixed above) is typed in lowercase.
            .replace(vuRule, vuRule + "    - abbrev/^(.*[A-Z].*)\$/\\L\$1/\n" +
                // 儿化只打一个 r（cyime_erhua）：-zhe 打 zher，=tou（头儿）也是，只有 26 键收。
                "    - abbrev/^[-=](.+)\$/\$1r/\n    - erase/^[-=].*$/\n")
            .also { check(it.split("    - xform/^/［/\n").size == 2) { "Upstream rime_ice comment format changed" } }
            .replace("    - xform/^/［/\n", "    - xform/(^| )[-=]([a-z]+)/\$1\$2r/\n    - xform/^/［/\n")
            .also { check(it.split(vuRule).size == 2) { "Upstream v/u spelling rules changed" } }
            .let { withAllEmoji(withUserPhraseForms(withGreekLetters(withChemicalFormulas(withSymbolNames(withDatetimeHints(it)))))) } +
            "\ncyime:\n  candidate_policy: true\n" +
            // 26-key ranking by the nine-key word n-gram model (docs/development/pinyin26-word-model-20261018.md):
            // same decoder and model file; initials are not penalized (a letter names its initial, unlike a
            // keypad digit), a neighbour-corrected word pays t9/correction_penalty, the dictionary beam is
            // wider for all-initials input and whole-input dictionary words always compete. Learned words
            // keep their user entry and weigh more (one or two picks bring zdky's 这都可以 back to first).
            // Without t9_ngram.lm the ordinary Rime path is kept.
            // 1.14.11 used the nine-key budgets (source 128 / pool 64 / sentence beam 24) and raised tablet
            // per-key p95 from ~18 to ~55 ms; 16/16/8 is about 7x faster on the computer at nearly the same
            // accuracy (pinyin26-word-model-20261018.md). Keep only if the tablet p95 stays at the baseline.
            // Off in 1.14.14 until the tablet p95 has been measured with these budgets.
            // Since 2026-10-20 the word model only reorders Rime's four sentences (sentence_rescore): the
            // joint decoder above cost +40% per key, the rescoring +5% for most of the sentence gain. 26-key
            // never passes the committed text, so the first word is not scored as a sentence start.
            "\nt9:\n  sentence_rescore: true\n  joint_decoder: false\n  joint_requires_ngram: true\n  source_budget: 16\n  pool_budget: 16\n" +
            "  dictionary_beam: 64\n  sentence_beam: 8\n  result_budget: 12\n  display_sentences: 1\n" +
            // 2026-11-23: still one whole sentence (asked 10-10: a long input recommends one sentence), then the
            // first sentence cut at its word boundaries, longest first, so a wrong tail is fixed by picking the
            // right head instead of character by character. 2000 real SMS clauses, ten characters and more
            // four or more actions 22.8% -> 18.6%; the first candidate is the same at every key.
            "  menu_prefixes: 3\n" +
            // 2026-12-20 待办 A138「孤立的 打不出来 弗里德是什么鬼东西…点了忘记之后排第三了」（librime-t9/src/menu_likelihood.h）：
            // 首选后面原来先排所有读完全部字母的词库词，邻键纠错出来的也算（gulide：鼓励的｜弗里德；jiudianhui：酒店回｜馈线柜，
            // 差三个键），照字母能拼出的另一句话（孤立的、酒店会）不给。4193 截正常打字里 281 截（7%）第 2 到 4 位有差两个
            // 字母以上的纠错词。
            // menu_by_likelihood：首选后面读完全部字母的候选排成三队（照字母拼出的词库词和选过的词；照字母拼出的别的句子；
            // 纠错出来的），每个候选一个数 = 词语模型的 ln P(字) − 每个纠错音节 ln 100（Rime 纠错本来就按这个数扣），三队按
            // 这个数并成一队，词库词那队队内次序不动。比首选低 ln 1000 以上的纠错候选排到已读出的候选最后（照字母拼出的不挪）。首选不动。
            // menu_sentences / menu_sentence_chars：照字母拼出的别的句子最多再给 3 句，首选越长给得越少（两个字 3 句、三个字
            // 2 句、四个字 1 句、五个字以上不给）：没展开的候选栏不被整句占满（他 12-15；10-10 也说过长输入只推荐一句）。
            // menu_sentence_margin：多给的句子要和首选的解码分差在 ln 1000 以内，没人会要的读法不给（您不慢已）。原来就在
            // 候选栏里的句子不受它管：长句里另一种整句常比首选低一千倍以上，仍可能是他要的那句。
            // 不写这四行 = 原来的排法（云端 4193 截逐行相同）。只开 26 键全拼和 14 键；双拼、九键没量过，不开。
            // 云端回放（0ff900359 + 学习第 1、2 步；1000 条没进过训练的酒店评论切成 4193 截，接着前文一截一截打；再把每截
            // 换掉一个字母成相邻键；分数 = 目标排第 1/2/3/4 位各记 1、1/2、1/4、1/8）：
            // 打对的 87.36 → 88.29（首选 3574 截一截没变，目标进前 4 位 3805 → 3874 截），按偏一个键的 51.51 → 51.91。
            "  menu_by_likelihood: true\n" +
            "  menu_sentences: 5\n" +
            "  menu_sentence_chars: 9\n" +
            "  menu_sentence_margin: 6.9\n" +
            "  spelling_penalty: 0\n  word_penalty: 8.0\n  correction_penalty: -9.2\n  whole_input_phrases: 16\n" +
            "  prefer_user_entries: true\n  ngram_model: t9_ngram\n" +
            // rescore_rime_weight: share of Rime's own sentence weight added to the word model's score (0 = model alone).
            // 0.3: 11-10 sweep fixed 又发现一个问题; B站 and SMS together +3, homophone set +37, 26-key must-pass none lost.
            // 0.15 since 2026-11-17: of 363 wrong first choices on 2000 real SMS clauses, 29% were the word model's
            // choice overturned by a fixed rule, Rime's weight the largest of them. 6457 clauses, this alone: 45 fixed,
            // 16 broken; with sixteen sentences 141 / 47.
            "  ngram_sentence_start: false\n  rescore_rime_weight: 0.15\n  ngram_eos_weight: 0\n  ngram_user_weight: 0.3\n" +
            // 2026-12-14 P0「学了以后越打越差」(librime-t9/src/learned_evidence.h)：学过的词按「词库概率 + 他选过的次数」
            // 算分，不再占词库词的位置（EnrollEntries）、不再无条件排在词库词前面（PrepareCandidate）、不再让整句模型跳过
            // 这句（T9RescoreSentences kv_ok）、停顿后重拼句时不再有不看上下文的保底分（T9DecodeJoint 用户层 λ）。
            // learned_evidence_prior：整句里，词库的估计相当于他多少次上屏；learned_code_prior：同一串字母的几个词之间，
            // 词库的比例相当于几次选择；learned_evidence_share：在词组模型自己的估计上再加多少份学习带来的提升。
            // 他的真实学习记录回放（云端 d22d6713b + v10d，26 键）：公开聊天 650 句首选 新装 544、旧学习 507、现在 542；
            // 他 10-30 之后自己上屏的 2500 条（用 10-30 的学习记录预测）按次数加权首选 新装 87.5%、旧学习 88.8%、现在 89.1%。
            // learned_code_prior 2026-12-15 从 3 改成 10（选一次从同音词全部概率的三分之一降到十分之一，三种布局同一个数，
            // 理由和预置词库回放见 t9_pinyin.schema.yaml）：他自己的数据 3 / 10 / 30 / 100 = 89.1% / 89.1% / 89.1% / 87.8%。
            "  learned_evidence_prior: 3000\n  learned_code_prior: 10\n  learned_evidence_share: 0.5\n" +
            // 2026-12-20 待办 A126/A127（librime-t9/src/learned_context.h）：选过的词还按「前面两个字」「前面一个字」各记一份，
            // 整句打分和候选栏谁排第一都读它，所以改正一处，换一句前面的字一样的也对；手动选的记 1，首选直接上屏的记 0.1。
            // 不写或 false = 第 1 步（12-19）的排法，逐条一样。只开 26 键全拼和 14 键；双拼、九键没接（九键是待办 A128）。
            // 云端回放（0ff900359 + 第 1 步，26 键，62 组同音词、一个词一个词打）：每组教 3 处以后，教过的 186 处首选对
            // 84 → 158，没教过的 273 处 128 → 156（前两个字教过的 51 处 22 → 36），另一个词才对的 240 处被带坏 61 → 17。
            // 学习门禁（他的学习记录、预置词库）和第 1 步同数：新装 544、带学习 542。分量怎么定的见 learned_context.h。
            "  learned_context: true\n" +
            // 2026-12-04 停一下后让词组模型自己再拼句（同 14 键 model_sentences_on_pause）：打字途中 Rime 按词库权重拼句，词组模型
            // 只在那几句里挑，它会选对的那句常常不在里面（首选错的 485 句里 108 句）。只在停顿后算一次，每个键的候选和耗时不变。
            // 云端 3ec5d6b + v10d：tune 每 3 句取 1 句 2153 句首选 1668 → 1682（修好 14、改坏 0），hot 840 句 546 → 558（13/1）；
            // 4 / 8 / 16 句结果相同。reading_table 给拼句用（少见读音扣分，否则 kuai 会拼出「会」）。
            "  model_sentences: 16\n  model_sentences_on_pause: true\n  model_sentences_rime_weight: 0.15\n  reading_table: cyime_readings\n  person_names: cyime_given_names\n" +
            // 2026-12-25 开了模糊音时，停一下词组模型也拼经过模糊音读法的句子（同 14 键，见 pinyin_14jian.schema.yaml）；
            // 排不排第一由两个模型一起定（t9_sentence_rescore.cc 的 fuzzy_slip）。没开模糊音时结果不变。
            "  model_sentences_fuzzy_penalty: 1\n" +
            // 2026-12-23 整句重排的份量 2.05 → 4、门槛 1.15 → 1.7：34 MB 重排成了默认以后更可信，可以多听它的。公开对话（CrossWOZ）
            // tune 半 21591 句离线定、final 半 10820 句真引擎复核：首选对 34 MB 9037 → 9103（错句少 3.7%，变对 208、变错 142，p=5e-4），
            // 17 MB 8838 → 8913（少 3.8%），前 5 也多；停顿等待不变。学习门禁公开那一半过（新装首选 530 → 529）。双拼同改（下面）。
            "  sentence_model: t9_rerank\n  sentence_weight: 4\n  sentence_margin: 1.7\n  sentence_skip_margin: 4.5\n  sentence_min_syllables: 4\n  sentence_max_candidates: 24\n  sentence_use_context: true\n" +
                    // 2026-12-23 停一下时两个模型一起拼整句，见 t9_pinyin.schema.yaml 的 search_lines。
                    "  search_lines: 6\n  search_tried: 16\n  search_beside: 8\n" +
            // 2026-12-25 一句里夹着简拼（ws 为什么、最后一个字只打声母），见 pinyin_14jian.schema.yaml 的 shorthand_word。
            "  shorthand_word: 4\n  shorthand_tail: 4\n" +
            // 2026-12-14 停一下后整句再加句尾概率 ln P(</s> | 末两词)（t9/pause_eos_weight，见 T9ScriptOptions）：打字途中不加（句子可能
            // 还没完），停下时只像一句话开头的说法让位给在这里能结束的。typo-correction-1214 打对的长句：调参一半首选 +1/−0，
            // 留出一半 +3/−0（26 键）；每个键耗时不变（只在停顿那一次算）。
            "  pause_eos_weight: 1\n" +
            // 2026-12-04 上文（光标前已上屏的字，同九键）：整句重排时句子的分数往「接在上文后」的分数挪一半。输入框空着或上文以
            // 标点结尾 = 句首。云端 3ec5d6b + v10d：接真上文 tune 2000 句首选 +17（18/1），另 1146 句 +7（11/4）；空输入框
            // 2153 句 +9（10/1）；上文和这句无关（最坏）1146 句 −6（1/7）。1.0 改坏更多，0.3 改好更少。只打声母不用上文
            // （yggd 有关规定，必过表 1393 条不变）。每键耗时中位、p90 变化 ≤0.05 ms。0 = 不用。
            "  context_weight: 0.5\n" +
            // 2026-12-22 单打一个词时停一下后按前文重挑首选（同九键，见 t9_pinyin.schema.yaml 的 word_choice_weight）。公开对话
            // 3000 个词：首选对 91.8% → 95.1%，双拼一样。
            "  word_choice_weight: 0.75\n  word_choice_margin: 1.5\n" +
            // tail_correction_margin: a slip in the last syllable (nihso 你好, jintisn 今天, xiexir 谢谢) leads the typed
            // abbreviations when the corrected sentence beats them by this margin (ln units; ln 20 like the other typo gates).
            // 11-11 tablet: the typed readings 你受 / 近体是你 / 歇息人 came first. To be swept on the computer (0 = off).
            "  tail_correction_margin: 3.0\n" +
            // slip_correction_margin: a corrected sentence leads a typed one that reads in full when the word model finds
            // it more likely by this margin for every corrected syllable (ln 10000, like correction_penalty above). One
            // neighbour-key slip in a sentence nearly always still reads as something (nichifanoema: 你吃饭哦饿吗 led
            // 你吃饭了吗). 2026-11-13 cloud engine, this rule alone on main: 120 held-out everyday clauses, one slip at
            // five places each, first choice 382 -> 527 of 600; 4000 short phrases with one slip 2030 -> 2392. Of 68843
            // correctly typed short phrases 91 changed their first choice, 2 of them right before (nengzhaidao 能摘到 ->
            // 能找到, tuolaile 拖来了 -> 过来了). Swept on the short-sentence patches: ln 2000 broke 7 of them
            // (zaipushang 再铺上 -> 在路上) for 528 clauses, ln 100000 none for 509. 0 = off.
            "  slip_correction_margin: 9.2\n" +
            // Among corrected sentences every correction after the first pays the margin too (stray-initial input chose
            // by the word model alone, and a sentence that also dropped a doubled letter led for being a word shorter:
            // ...butinghuaa 不听话 over 不听话啊). Only matters with translator/cyime_extra_letter_sentences.
            "  extra_corrections_pay_margin: true\n" +
            // stray_correction_margin: with an initial standing alone before the last syllable
            // (translator/cyime_stray_initial_correction above) the corrected sentence led whatever the word model
            // said, so a word typed by its initials inside full pinyin (l for 了, g for 个, d for 打) lost to a
            // neighbour-key reading of those initials, more often with the word model than without. Now it leads only
            // when its score (word model + rescore_rime_weight of Rime's weight) beats the typed choice's by this
            // margin (ln units; unset: always, as before). correction_lead_bias does not shift it: the never-first
            // level's note (TypoStrength) relies on corrections still leading where the letters do not read in full by
            // normal spellings. 2026-11-24 cloud engine (107 + this), bundled model, chosen on 2000 held-out real
            // clauses: one word typed by its initials 34 -> 62 of 160, real typing 1142 -> 1152 (10 fixed, none
            // broken), touch and clean typing unchanged; real slips break from 3 on (2 at 3, 25 at 9.2). Confirmed on
            // 6457 others: initials 122 -> 180 of 600, real typing 3680 -> 3697 (22 fixed, 5 broken), touch 4615 ->
            // 4613, clean typing and the 1193 must-pass unchanged; the tablet's full model alike.
            "  stray_correction_margin: 2\n" +
            // correction_lead_bias: the keyboard's 邻键纠错强度 (TypoStrength.Lead; ln units), added to the three margins a
            // corrected reading must win by before it leads what was typed: the 2000 times of a corrected word
            // (candidate_policy.cc), slip_correction_margin and tail_correction_margin above. Not applied on the
            // omission prism read after a pause. 2.3 (ten times each) is the shipped default since 2026-11-16
            // (「不要把纠错的词组放到前面」): figures per level in assets/typo_effects.json.
            "  correction_lead_bias: 2.3\n" +
            // touch_joint_*: after a pause, with the points the finger came down on (keyboard/TouchCosts.kt), sentences read
            // through several slips are weighed against the typed one by one score: words and dictionary + the sentence
            // model's - touch_joint_weight for each nat the points say against them - touch_joint_slip for each slip
            // (T9ScriptOptions). They lead by touch_joint_margin, or by touch_joint_read_margin where the letters read in
            // full as typed; correction_lead_bias is added to both. 2026-12-22, simulated touches in the cloud, not on a
            // device: tools/ime_lab/touch_sim/README.md. read_margin 21.7 -> 16 on 2026-12-25, with the search by both
            // models: 2399 public sentences with one key pressed for the next 1831 -> 1859, 2399 typed right unchanged; at 12 one
            // of those lost its place, at 8 four.
            // 16 -> 20 on 2026-12-26, with the better of the two weights a sentence may have (T9RescoreSentences): at 16 six of
            // 7197 typed right lost their place then, at 20 three of 9596 did and two came right (Sentence Eval 51900259219).
            "  touch_joint_weight: 3.0\n" +
            "  touch_joint_slip: 4.0\n" +
            "  touch_joint_margin: 5.7\n" +
            "  touch_joint_read_margin: 20.0\n" +
            // translator/cyime_pause_edit_cost: the better the letters read without it, the less it is believed.
            "  pause_edit_reads: -15.0\n" +
            "  pause_edit_doubt: 2.0\n" +
            // initials_choices: input typed as initials only (wmjs, xydj) kept the dictionary's order and made no sentence
            // when a dictionary word had those initials. With a count above 0 the leading whole words and the sentences
            // made of words are ordered by the same score as full input (word model + rescore_rime_weight of Rime's
            // weight) and that many lead the menu; 0 keeps the dictionary order.
            // initials_lead_margin: the dictionary's first word with these initials keeps the first place unless another
            // candidate's score is higher by this much (ln 7.4). 2026-11-13 cloud engine, 1250 codes of 2-4 letters whose
            // most likely text is clear in the word model: first choice 1007 -> 1137 without a margin, but 14 of 300
            // common dictionary words lost the first place to a near tie (jyb 进一步 -> 加油吧, largest lead 1.43) and
            // the reported zdky 这都可以 to 真的可以 (1.71). With 2.0: 1007 -> 1068, none of them moves.
            "  initials_choices: 5\n" +
            "  initials_lead_margin: 2.0\n" +
            // near_homophone_penalty: what a sentence pays (ln) for each second dictionary word it uses (see
            // translator/sentence_near_homophone_margin); corrections are judged against the typed choice made
            // without those sentences, as before. 2026-11-15 cloud engine, 14k cases with public sentences added:
            // 2.0 lost three right first choices (看到他 -> 看到她, 偷一个 -> 头一个, 实战 -> 施展), 3.0 one, 3.5 pushed
            // one slip correction out of the first three, 4.0 none; 42 first choices gained (我妈/我吗, 又/有, 再/在).
            // 3.0 since 2026-11-17, with sixteen sentences and rescore_rime_weight 0.15: 6457 real SMS clauses 149 fixed
            // and 46 broken (4.0: 141 / 47; 0: 185 / 72); 26-key must-pass 1193: 996 pass (993 before), none broken.
            // 2.0 was tried on 2026-11-28 with thirty-two sentences (tune-1127 first choice +9 on full and double pinyin,
            // 11 gained, 2 lost; 1.0: 25 gained, 9 lost) and taken back the same day: the must-pass row 只输入声母 gave
            // 只输入圣母 (lexicon_regression with the word model 1235 of 1507 at 2.0, 1236 at 3.0, no other row moved).
            "  near_homophone_penalty: 3.0\n" +
            // final_g_word_margin: a dictionary word read with the final g added (cyime_final_g_correction) leads the
            // sentence of the typed letters when the word model finds it more likely by this margin (ln 100, the
            // weight of a correction): 已安装 -14.8 against 一按转 -22.2. Of 68843 correctly typed short phrases 12
            // changed (很聪敏 -> 很聪明, 灭完 -> 灭亡); at ln 20 it was 23. 0 = off.
            "  final_g_word_margin: 4.6\n" +
            "  ngram_dictionary_prior: 0.02\n  ngram_merge_segmentations: false\n" +
            // CyLM (CyIME-Windows tools/cylm) puts its best sentence first when its files are in the Rime user
            // directory. Only the 装到我的设备 package carries them; without them the open fails once and Rime's
            // sentence stays (cyime_rime/t9_cylm_sentence.cc). Same files and settings as t9_pinyin.schema.yaml.
            // The lexicon is not named *.bin: Rime's deploy (CleanupTrash) moves every *.bin in the user directory to trash/.
            // Phone-fast tier "D" (cy1-p1e-7, no reranker, beam 8) with the trimmed 45 MB lexicon. On the tablet the
            // light tier with its reranker missed the 12 ms budget on 97% of keys, the half-size full model on all
            // of them, and D/E with the 114 MB lexicon added ~5 ms per key and ~280 MB over CyLM off (2026-10-26).
            // cylm_adapt.tsv is the user's own trigram layer (only in 装到我的设备 packages); nbest 16 and the typo
            // readings let the replacement rule in t9_cylm_sentence.cc compare Rime's sentence with CyLM's.
            "\ncylm:\n  lexicon: cylm_lexicon.cylx\n  model: cylm_model.lm\n  adapt: cylm_adapt.tsv\n" +
            "  params: \"mu=0.04;eos=0.6;abbrev_full=-4;incremental=1;beam=8;per_span=8;per_span_abbrev=16;per_span1=24;" +
            "nbest=4;t9_beam=6;t9_per_span=6;skip_inner=1;hit_cap=5000;word_cap=50000;id_cap=50000;dec_cap=25000;" +
            "nbest=16;typo=-3;typo_first=8.4;adapt_add=1.0\"\n" +
            // With CyLM started while Rime builds its sentence most keys find it done; a key waits at most 6 ms.
            "  budget_ms: 6\n"
        check(baseSchema.contains("cyime_neighbor_correction: true"))
        check(baseSchema.contains("    - cyime_mixed_input\n    - lua_translator@*cyime_rare_chars\n")) {
            "Upstream rime_ice translator list changed"
        }
        // The 14-key and 注音 schemas (assets/rime_chinese) repeat these sentence rules; keep them the same list.
        // Compare complete lines so Windows checkouts and files without a final newline work too.
        for (schema in listOf("pinyin_14jian", "double_pinyin_flypy_14jian", "cyime_zhuyin")) check(file("src/main/assets/rime_chinese/$schema.schema.yaml").readLines()
            .contains("  sentence_position_final_only: [${particles.joinToString(", ")}]")) {
            "$schema.schema.yaml sentence_position_final_only differs from app/data particle lists"
        }
        // The nine-key decoder's sentence-final particles (t9/final_particles) are the same list without measure words.
        val finalOnly = finalParticles.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        check(file("src/main/assets/rime_chinese/t9_pinyin.schema.yaml").readLines()
            .contains("  final_particles: [${finalOnly.joinToString(", ")}]")) {
            "t9_pinyin.schema.yaml final_particles differs from ${finalParticles.name}"
        }
        val omissionId = "cyime_omission"
        val syllables = File(root, "cn_dicts/8105.dict.yaml").useLines { lines ->
            lines.filterNot { it.startsWith("#") }.mapNotNull { it.split('\t').getOrNull(1) }
                .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }.toSortedSet()
        }
        val algebra = baseSchema.substringAfter("\nspeller:\n").substringAfter("  algebra:\n")
            .lineSequence().takeWhile { it.isBlank() || it.startsWith(" ") || it.startsWith("#") }.joinToString("\n")
        check(algebra.contains("derive/"))
        File(root, "$omissionId.schema.yaml").writeText(buildString {
            append("schema:\n  schema_id: $omissionId\n  name: 全拼漏键候选\n  version: '1'\n")
            append("translator:\n  dictionary: rime_ice\n  prism: $omissionId\n  enable_user_dict: false\n")
            append("  enable_correction: true\n  cyime_neighbor_correction: true\n")
            append("speller:\n  algebra:\n").append(algebra.trimEnd()).append('\n')
            for (syllable in syllables.filter { it.length >= 3 }) {
                for (shorter in syllable.indices.map { syllable.removeRange(it, it + 1) }.distinct()) {
                    val rule = if (shorter in syllables) "derive/^$syllable$/$shorter/correction"
                               else "fuzz/^$syllable$/$shorter/"
                    append("    - ").append(rule).append('\n')
                }
            }
        })
        // Auxiliary prisms only used after a pause. Mark derived spellings until all
        // rules have run so that one edit on a syllable cannot feed another rule.
        val letters = "abcdefghijklmnopqrstuvwxyz"
        // The built-in T9 digit pad is 123/456/789. Only a shared edge admits a
        // substituted digit; a transposition is adjacency in the stream instead.
        val tapNeighbors = ('2'..'9').associateWith { digit ->
            val cell = digit - '1'
            ('2'..'9').filter { other ->
                val next = other - '1'
                kotlin.math.abs(cell / 3 - next / 3) + kotlin.math.abs(cell % 3 - next % 3) == 1
            }.joinToString("")
        }
        for (id in listOf("cyime_letter_swap", "cyime_digit_edit", "cyime_digit_tap")) {
            val numeric = id != "cyime_letter_swap"
            val taps = id == "cyime_digit_tap"
            File(root, "$id.schema.yaml").writeText(buildString {
                append("schema:\n  schema_id: $id\n  name: 拼音纠错索引\n  version: '1'\n")
                append("translator:\n  dictionary: rime_ice\n  prism: $id\n  enable_user_dict: false\n")
                append("  enable_completion: false\n  max_homophones: 8\n  max_sentences: 4\n")
                append("  sentence_cutoff_threshold: 100\n  spelling_hints: 100\n  always_show_comments: true\n")
                if (id == "cyime_digit_edit") append("cyime_tap_schema: cyime_digit_tap\n")
                if (taps) {
                    append("cyime_tap_neighbors:\n")
                    tapNeighbors.forEach { (digit, neighbors) -> append("  '$digit': '$neighbors'\n") }
                }
                append("speller:\n  alphabet: '").append(if (numeric) "23456789" else letters).append("'\n  algebra:\n")
                for (syllable in syllables.filter { it.length >= 3 }) {
                    val code = if (numeric) syllable.map { digits[letters.indexOf(it)] }.joinToString("") else syllable
                    if (taps) {
                        for (i in code.indices) for (near in tapNeighbors.getValue(code[i])) {
                            val variant = code.replaceRange(i, i + 1, near.toString())
                            append("    - fuzz/^$syllable$/~$variant/\n")
                        }
                    } else {
                        val variants = sortedSetOf<String>()
                        for (i in code.indices) {
                            if (numeric) variants.add(code.removeRange(i, i + 1))
                            if (i < code.lastIndex && code[i] != code[i + 1])
                                variants.add(code.replaceRange(i, i + 2, code.substring(i, i + 2).reversed()))
                        }
                        for (variant in variants) append("    - derive/^$syllable$/~$variant/\n")
                    }
                }
                if (numeric) append("    - xlit/$letters/$digits/\n")
                append("    - xform/^~//\n")
            })
        }
        val fullPinyinSchema = baseSchema.replace("  dependencies:\n", "  dependencies:\n    - $omissionId\n    - cyime_letter_swap\n    - cyime_cn_en\n") +
            // full_pinyin/offer_homophone_tails: a whole sentence that ends in a single character also offers the
            // same sentence with the other common characters of that last syllable (见了你吗 / 见了你妈), up to three
            // sentences; data/cyime_tail.cyt (public chat, subtitles, wiki). The first choice is never changed.
            "\nfull_pinyin:\n  offer_homophone_tails: true\n" +
            "\ncyime_omission_schema: $omissionId\ncyime_edit_schema: cyime_letter_swap\n" +
            "\ncyime_particle_shortcuts:\n  __include: cyime_particle_shortcuts:/common\n  alphabet: abcdefghijklmnopqrstuvwxyz\n  selected_tail: true\n"
        File(root, "rime_ice.schema.yaml").writeText(fullPinyinSchema)
        val doublePinyin = File(root, "double_pinyin_flypy.schema.yaml")
        // Manual syllable split ' (Shift/comma split keys): a' o' e' are 啊 哦 额, any other single key + ' is the
        // syllables that key starts (v'vs 这种). Spellings carry the ', so input without it is unchanged; same rules
        // as DoublePinyinScheme.separatorRules for the generated schemes. Upstream keeps abbreviations off.
        val flypyAbbrevOff = "    # - abbrev/^(.).+\$/\$1/"
        check(doublePinyin.readText().split(flypyAbbrevOff).size == 2) { "Upstream double_pinyin_flypy algebra changed" }
        val flypySeparatorRules = listOf("derive/^aa\$/a'/", "derive/^oo\$/o'/", "derive/^ee\$/e'/", "abbrev/^(.).+\$/\$1'/")
            .joinToString("") { "    - \"$it\"\n" }
        doublePinyin.writeText(doublePinyin.readText().replace(flypyAbbrevOff, flypySeparatorRules + flypyAbbrevOff))
        // Mixed words (B站, T恤, U盘) in double pinyin, 2026-11-30 (group chat, 首道双拼 with 双拼简拼 on: 「B站打不出来，
        // 候选也找不到，想固定都没办法」): upstream ranks its cn_en table at initial_quality 0.5 (a candidate total of
        // 1.0), below every pinyin word, and with abbreviations on each letter of bvj also reads as a syllable, so 霸占
        // 备战 不沾 … came first and B站 was the 123rd candidate. 1.6 (total 2.1) puts the table word ahead of words read
        // through abbreviations (1.87) and still behind words whose every syllable is typed in full (2.2): goig stays
        // 过程, not Go程. Full pinyin's 2.2 (above) would put Go程 first. Generated schemes (首道, 自然码 …) copy it.
        // Cloud host engine, model v10b: 514 mixed words typed by their codes, first 410 -> 490 (abbreviations on:
        // 256 -> 478, first three 306 -> 487); 6457 sentences and 5182 words typed clean, abbreviations off and on:
        // no first choice changes (while typing, 39 sentences show a mixed word first after an odd key, dzb 逗B).
        val flypyCnEn = "\ncn_en:\n  dictionary: \"\"\n  user_dict: en_dicts/cn_en_flypy\n  db_class: stabledb\n" +
            "  enable_completion: true\n  enable_sentence: false\n  initial_quality: 0.5\n"
        check(doublePinyin.readText().split(flypyCnEn).size == 2) { "Upstream double_pinyin_flypy cn_en changed" }
        // 2026-12-04 他定（B站：小鹤 uu'yr'ig 没有 uu远程，「自己打的……下次并不会被记住」）：双拼的混合词表原来就是上面
        // 雾凇的 cn_en_flypy（只读 stabledb），选过也不记，data/cyime_mixed_words.tsv 补的词也只进全拼。现在和全拼的
        // cyime_cn_en 一样编成带用户词典的 cyime_cn_en_flypy：雾凇那份的词和码，加补的词（码按小鹤编），权重同全拼
        // (mixedWeight)。stabledb 的条目自带 exp(weight) = 0.5（上面「total 1.0 / 2.1」），编译词典的条目只有
        // exp(log 概率) ≈ 0，所以 initial_quality 1.6 → 2.1，和以前同一档；混合词之间改由语料权重排，选过的往前。
        // 生成的双拼方案（首道、自然码……）由 DoublePinyinScheme.cnEnDict 按各自键位转一份 cyime_cn_en_<方案>。
        val flypyCnEnDict = "cyime_cn_en_flypy"
        doublePinyin.writeText(doublePinyin.readText().replace(flypyCnEn,
            "\ncn_en:\n  dictionary: $flypyCnEnDict\n  enable_user_dict: true\n" +
            "  enable_completion: true\n  enable_sentence: false\n  initial_quality: 2.1\n"))
        run {
            // 全拼音节 → 小鹤双拼两键（零声母：单韵母双写 aa oo ee，两字母韵母照写，ang eng 写 ah eg）。
            val flypyFinals = mapOf("iu" to "q", "ei" to "w", "uan" to "r", "van" to "r", "ue" to "t", "ve" to "t",
                "un" to "y", "vn" to "y", "u" to "u", "i" to "i", "uo" to "o", "o" to "o", "ie" to "p", "a" to "a",
                "ong" to "s", "iong" to "s", "ai" to "d", "en" to "f", "eng" to "g", "ang" to "h", "an" to "j",
                "ing" to "k", "uai" to "k", "iang" to "l", "uang" to "l", "ou" to "z", "ia" to "x", "ua" to "x",
                "ao" to "c", "ui" to "v", "v" to "v", "in" to "b", "iao" to "n", "ian" to "m", "e" to "e")
            fun flypy(syllable: String): String? {
                val zero = mapOf("a" to "aa", "o" to "oo", "e" to "ee", "ang" to "ah", "eng" to "eg")
                if (syllable.first() in "aoe") return zero[syllable] ?: syllable.takeIf { it.length == 2 }
                val initial = listOf("zh" to "v", "ch" to "i", "sh" to "u").firstOrNull { syllable.startsWith(it.first) }
                val head = initial?.second ?: syllable.take(1)
                val rest = syllable.drop(initial?.first?.length ?: 1)
                return flypyFinals[rest]?.let { head + it }
            }
            // 补的词：字母照写（大小写同雾凇两行：照词里的写一行、全小写一行），汉字按它在全拼码里的读音转两键。
            fun flypyCode(text: String, code: String): String? {
                val points = text.codePoints().toArray()
                fun walk(i: Int, at: Int): String? {
                    if (i == points.size) return if (at == code.length) "" else null
                    val c = points[i]
                    if (c < 128 && Character.isLetter(c)) {
                        if (at >= code.length || code[at] != Character.toLowerCase(c.toChar())) return null
                        return walk(i + 1, at + 1)?.let { c.toChar() + it }
                    }
                    for (s in hanReadings[c].orEmpty().sortedByDescending { it.length })
                        if (code.startsWith(s, at)) { val two = flypy(s) ?: continue; walk(i + 1, at + s.length)?.let { return two + it } }
                    return null
                }
                return walk(0, 0)
            }
            val rows = linkedSetOf<String>()
            File(root, "en_dicts/cn_en_flypy.txt").readLines().forEach { line ->
                if (line.startsWith("#")) return@forEach
                val f = line.split('\t')
                if (f.size < 2 || f[0].isBlank() || f[1].isBlank()) return@forEach
                rows.add(f[0] + "\t" + f[1] + "\t" + mixedWeight(f[0]))
            }
            val known = rows.map { it.substringBefore('\t') }.toSet()
            for ((text, code) in extraMixed.map { it[0] to it[1] }) {
                if (text in known || text.none { Character.isIdeographic(it.code) }) continue
                val typed = flypyCode(text, code) ?: error("data/cyime_mixed_words.tsv: $text $code has no 小鹤 code")
                for (variant in listOf(typed, typed.lowercase(java.util.Locale.ROOT)).distinct())
                    rows.add(text + "\t" + variant + "\t" + mixedWeight(text))
            }
            check(rows.any { it.startsWith("B站\tbvj\t") } && rows.any { it.startsWith("UU远程\tuuyrig\t") }) {
                "Double pinyin mixed words missing"
            }
            File(root, "$flypyCnEnDict.dict.yaml").writeText(
                "# Generated from bundled rime-ice en_dicts/cn_en_flypy.txt and data/cyime_mixed_words.tsv.\n" +
                "---\nname: $flypyCnEnDict\nversion: \"1\"\nsort: by_weight\n...\n" + rows.joinToString("\n", postfix = "\n"))
            File(root, "$flypyCnEnDict.schema.yaml").writeText(
                "# Internal compilation dependency, not a user-visible input mode.\n" +
                "schema:\n  schema_id: $flypyCnEnDict\n  name: 双拼中英混合词依赖\n  version: \"1\"\n" +
                "engine:\n  processors: [speller, selector, express_editor]\n  segmentors: [abc_segmentor]\n" +
                "  translators: [table_translator]\n" +
                "speller:\n  alphabet: \"zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA\"\n  algebra: []\n" +
                "translator:\n  dictionary: $flypyCnEnDict\n  enable_completion: true\n  enable_sentence: false\n")
        }
        // enable_correction: upstream flypy has no such line, so the replace below never applied and double pinyin had
        // no corrector at all. With it on, the keyboard decides: 双拼邻键纠错 on sends its layout (full correction), off
        // sends it marked "~;" so only a pair that spells nothing is corrected (wp for wo had no candidate at all).
        check(!doublePinyin.readText().contains("enable_correction")) { "Upstream double_pinyin_flypy now sets enable_correction" }
        // Sentences as in full pinyin (the same position rules, four single-character homophones per syllable, four
        // n-best) and the same word model choosing among them (t9/sentence_rescore): with Rime's one sentence by
        // character weights alone, 挺感谢 (tkgjxp) came out 听感谢 and 挺 + word could not be typed at all. Double
        // pinyin keys carry no vowels, so the rescoring counts a syllable per two keys (rescore_keys_per_syllable).
        // Without t9_ngram.lm the first sentence stays, as before. Generated double pinyin schemes copy all of it.
        // 2026-11-26: the word model chooses from as many sentences as in full pinyin. Full pinyin went from four to
        // sixteen (short input 32), two words per span of short input, other-prefix sentences and the second word of
        // near weight between 11-12 and 11-17; double pinyin stayed at four sentences of one word per span, so with the
        // same model the same sentences came out worse than in full pinyin (我吗让我早点回家, 她还在睡觉呢, 要是拖到起点).
        // Short input is counted in keys here (ScriptTranslation::ShortInput: t9/rescore_keys_per_syllable letters a
        // syllable; the vowel groups of full pinyin mean nothing in double pinyin). Cloud host engine, 107 lexicon,
        // public small model, 924 sentences typed clean (hot set both halves, everyday clauses, daily chat): first
        // choice 649 -> 676 (full model 648 -> 679); 8454 dictionary words and phrases: no first choice changes;
        // without the model nothing changes. Per key (cloud, rough): median 0.58 -> 0.68 ms, p90 1.03 -> 1.15.
        doublePinyin.writeText(taiwanForms(doublePinyin.readText()).replace("\ntranslator:\n",
            "\ntranslator:\n  enable_correction: true\n  cyime_neighbor_correction: true\n" +
            // 2026-12-25 落点只在停一下、八下以上时用（打字途中用会让认错键的常用词往后退，touch_sim/README.md），和打反的一起
            // 由两个模型找，同全拼（上面 26 键 cyime_pause_edit_cost）。
            // 打反 2026-12-26 单独定价：1.0 多救回 1%，但打对的「最低价格是」成了「在芝加哥时」。
            "  cyime_touch_on_pause_only: true\n  cyime_pause_edit_cost: 5.0\n  cyime_pause_swap_cost: 3.0\n" +
            "  sentence_char_homophones: 4\n  sentence_position_penalty: -2.0\n" +
            "  sentence_position_final_only: [${particles.joinToString(", ")}]\n" +
            "  sentence_position_initial_only: [把, 被]\n" +
            "  max_sentences: 32\n  sentence_cutoff_threshold: 100\n" +
            "  sentence_word_homophones: 2\n  sentence_word_max_syllables: 4\n  sentence_other_prefixes: 4\n" +
            "  sentence_near_homophone_margin: 3.5\n  sentence_short_max_sentences: 32\n")
            .replace("  filters:\n", "  filters:\n    - cyime_candidate_policy\n    - cyime_mixed_order\n    - lua_filter@*cyime_rare_order\n")
            // No force_gc translator, as in full pinyin above.
            .also { check(it.contains("\n    - lua_translator@*force_gc")) { "Upstream double_pinyin_flypy translator list changed" } }
            .also { check(it.contains("\n    - lua_filter@*autocap_filter")) { "Upstream double_pinyin_flypy filter list changed" } }
            // English memory as in full pinyin (11-25 他：双拼里打过的 Abc123 也要能补全): the letters typed are the word's.
            .lineSequence().filterNot { it.contains("- lua_translator@*force_gc") }
            .flatMap { if (it.contains("- lua_filter@*autocap_filter")) sequenceOf(it, "    - lua_filter@*cyime_en_memory")
                // 中英混输 as in full pinyin above.
                else if (it == "    - script_translator") sequenceOf(it, "    - cyime_mixed_input") else sequenceOf(it) }
            .joinToString("\n")
            .let { withAllEmoji(withUserPhraseForms(withGreekLetters(withChemicalFormulas(withSymbolNames(withDatetimeHints(it)))))) }
            // 生僻字 also for double pinyin (GitHub #72, same default-off switch): the Lua translator maps the two keys
            // through this scheme's preedit_format; DoublePinyinScheme copies both lines into every generated scheme.
            // menu_prefixes (2026-11-27): the first sentence cut at its word boundaries, as full pinyin since 11-23.
            // Cloud host engine, 108 lexicon, public small model, 924 sentences typed clean (hot set both halves,
            // everyday clauses, daily chat): first choice 0 changes; fewest picks to finish a sentence with the first
            // 8 candidates shown 1393 -> 1258, four or more picks 88 -> 40 sentences, not finished within those 8
            // 34 -> 38 (the dictionary words of the first letters move back three places; first 5 shown: 71 -> 104).
            .let { schema ->
                check(schema.split("    - script_translator\n").size == 2) { "Upstream double_pinyin_flypy translator list changed" }
                schema.replace("    - script_translator\n", "    - script_translator\n    - lua_translator@*cyime_rare_chars\n") +
                    "\ncyime_rare_double_pinyin: true\n" +
                    "\nt9:\n  sentence_rescore: true\n  rescore_keys_per_syllable: 2\n  ngram_model: t9_ngram\n" +
                    "  ngram_sentence_start: false\n  rescore_rime_weight: 0.15\n  near_homophone_penalty: 3.0\n" +
                    "  menu_prefixes: 3\n" +
                    // 2026-12-04 停顿后让词组模型自己再拼句，同全拼（上面 26 键 t9 段）；拼句设置值同 26 键。云端 3ec5d6b + v10d：
                    // tune 双拼 2153 句首选 1666 → 1680（修好 14、改坏 0）。每个键的候选和耗时不变。
                    "  model_sentences: 16\n  model_sentences_on_pause: true\n  model_sentences_rime_weight: 0.15\n" +
                    // 2026-12-25 开了模糊音时，停一下词组模型也拼经过模糊音读法的句子（同 14 键，见 pinyin_14jian.schema.yaml）；
                    // 排不排第一由两个模型一起定（t9_sentence_rescore.cc 的 fuzzy_slip）。没开模糊音时结果不变。
                    "  model_sentences_fuzzy_penalty: 1\n" +
                    // 2026-12-23 份量 4、门槛 1.7，同全拼（上面 26 键 t9 段）：小鹤 final 半 10820 句首选对 34 MB 9042 → 9108，17 MB 8843 → 8920。
                    "  sentence_model: t9_rerank\n  sentence_weight: 4\n  sentence_margin: 1.7\n  sentence_skip_margin: 4.5\n  sentence_min_syllables: 4\n  sentence_max_candidates: 24\n  sentence_use_context: true\n" +
                    // 2026-12-23 停一下时两个模型一起拼整句，见 t9_pinyin.schema.yaml 的 search_lines。
                    "  search_lines: 6\n  search_tried: 16\n  search_beside: 8\n" +
                    // 2026-12-14 停顿后加句尾概率，同全拼（上面 26 键 t9 段 pause_eos_weight）。小鹤打对的长句：调参一半 +2/−0，留出一半 +3/−0。
                    "  pause_eos_weight: 1\n" +
                    "  joint_requires_ngram: true\n  source_budget: 16\n  pool_budget: 16\n  dictionary_beam: 64\n  sentence_beam: 8\n" +
                    "  result_budget: 12\n  spelling_penalty: 0\n  word_penalty: 8.0\n  whole_input_phrases: 16\n" +
                    "  prefer_user_entries: true\n  ngram_dictionary_prior: 0.02\n  reading_table: cyime_readings\n  person_names: cyime_given_names\n" +
                    // 2026-12-14 学过的词按「词库概率 + 选过的次数」算分，同全拼（上面 26 键 t9 段 learned_evidence_prior）。
                    "  learned_evidence_prior: 3000\n  learned_code_prior: 10\n  learned_evidence_share: 0.5\n" +
                    // 2026-12-25 选过的词也按前面的字记（learned_context.h），同全拼（上面 26 键 t9 段 learned_context，A126/A127
                    // 当时只开了全拼）。小鹤边打边学（六种话题各 1000 句，错了动手改，34 MB 重排，主机真引擎）：变对 110、变错 11
                    // （CrossWOZ 896 → 947）；学完只看日常 230 句六份一句不变；马上换话题、一次不改约 1800 句变对 1、变错 18（景点 → 经典）。
                    "  learned_context: true\n" +
                    // 2026-12-04 上文同全拼（上面 26 键 t9 段 context_weight）。小鹤：接真上文 2000 句 +17（18/1），另 1146 句
                    // +7（11/4）；空输入框 2153 句 +9（10/1）；上文无关 1146 句 −5（1/6）。其他双拼方案由这份生成，同用此值。
                    "  context_weight: 0.5\n" +
                    // 2026-12-22 单打一个词时按前文重挑首选，同全拼。
                    "  word_choice_weight: 0.75\n  word_choice_margin: 1.5\n" +
                    // 2026-12-25 邻键纠错强度滑条默认值（F6：供 SpellingPatches.leadLines 写入双拼强度档位）。
                    "  correction_lead_bias: 2.3\n" +
                    // 2026-12-25 按偏、打反的整句停一下由两个模型找，同全拼（上面 26 键 t9 段 touch_joint_*、pause_edit_*）。双拼按错一个键
                    // 多半还是一个读得通的音节，照键读的要让得更难：打对的 9596 句，多赢 22 才换变错 11 句，28 变错 2 句；按错一个键的 2399 句
                    // 首选对 328 → 1202、1049（Sentence Eval 51773316653，云端模拟落点，没有真机）。
                    "  touch_joint_weight: 3.0\n  touch_joint_slip: 4.0\n  touch_joint_margin: 8.0\n  touch_joint_read_margin: 28.0\n" +
                    "  pause_edit_reads: -15.0\n  pause_edit_doubt: 2.0\n"
            })
        // Double pinyin after a pause (2026-11-16): one key left out, a key pressed twice, two keys swapped. A helper
        // prism spells every two-key code those ways as well; it is read only after a pause, and candidate_policy.cc
        // offers one of its readings when the word model finds it likelier than the first candidate by
        // cyime_pause_correction/margin (without the gate 22 of 670 correctly typed inputs gained a made-up sentence,
        // with 3.0 none; of 670 slips each, wanted word in the first three: key left out 1% -> 43%, swapped 0 -> 91%,
        // pressed twice 2% -> 96%). max_keys: the lookup grows with the input. The keyboard's 漏键, 多键, 顺序 switches
        // reach it as session options. DoublePinyinScheme.pauseSchema writes the same file for the generated schemes.
        val pauseId = "cyime_pause_double_pinyin_flypy"
        val flypyAlgebra = doublePinyin.readText().substringAfter("\nspeller:\n").substringAfter("  algebra:\n")
            .lineSequence().takeWhile { it.isBlank() || it.startsWith("    ") || it.trimStart().startsWith("#") }
            .filter { it.startsWith("    - ") }.joinToString("") { it + "\n" }
        check(flypyAlgebra.contains("xlit/") && flypyAlgebra.contains("\$1'/")) { "Upstream double_pinyin_flypy algebra changed" }
        File(root, "$pauseId.schema.yaml").writeText(
            "schema:\n  schema_id: $pauseId\n  name: 双拼停顿纠错索引\n  version: '1'\n" +
            "translator:\n  dictionary: rime_ice\n  prism: $pauseId\n  enable_user_dict: false\n  enable_correction: true\n" +
            "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcba\n  delimiter: \" '\"\n  algebra:\n" + flypyAlgebra +
            listOf("\$1", "\$2", "\$1\$1\$2", "\$1\$2\$2", "\$2\$1").joinToString("") { "    - fuzz/^([a-z])([a-z])\$/$it/\n" })
        // uU 部件拆字 (#593, 2026-12-14): radical_lookup had no prism of its own, so it read radical_pinyin's index, which
        // the radical schema spells in full pinyin: in 双拼 uU took only full pinyin (暃 uUrifei, not uUrifw). A helper
        // prism spells the component readings with the radical schema's own 小鹤 rules (its codes are ri'fei strings, so
        // the main speller's one-syllable rules do not fit). DoublePinyinScheme.radicalSchema writes the same index for the
        // generated schemes. cyime_algebra_by_part runs the rules on each reading once instead of on all 59k joined
        // strings (jni/cyime_rime/algebra_by_part.cc). Cloud host engine: uUrifw 暃, uUvsxb 忠, uUnvzi 好 (before: nothing for all three).
        val radicalId = "cyime_radical_double_pinyin_flypy"
        check(File(root, "radical_pinyin.schema.yaml").readText().contains("\nalgebra_double_pinyin_flypy:\n")) {
            "Upstream radical_pinyin flypy algebra changed" }
        File(root, "$radicalId.schema.yaml").writeText(
            "schema:\n  schema_id: $radicalId\n  name: 双拼部件拆字索引\n  version: '1'\n" +
            "translator:\n  dictionary: radical_pinyin\n  prism: $radicalId\n  enable_user_dict: false\n" +
            "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcba\n  delimiter: \" '\"\n" +
            "  cyime_algebra_by_part: \"'\"\n" +
            "  algebra:\n    __include: radical_pinyin.schema:/algebra_double_pinyin_flypy\n")
        val radicalLookup = "radical_lookup:\n  tag: radical_lookup\n  dictionary: radical_pinyin\n"
        check(doublePinyin.readText().split(radicalLookup).size == 2) { "Upstream double_pinyin_flypy radical_lookup changed" }
        doublePinyin.writeText(doublePinyin.readText().replace(radicalLookup, radicalLookup + "  prism: $radicalId\n"))
        check(doublePinyin.readText().split("  dependencies:\n").size == 2) { "Upstream double_pinyin_flypy dependencies changed" }
        doublePinyin.writeText(doublePinyin.readText().replace("  dependencies:\n", "  dependencies:\n    - $pauseId\n    - $radicalId\n    - $flypyCnEnDict\n") +
            "\ncyime:\n  candidate_policy: true\n" +
            // max_keys 24 → 80 (2026-12-14): a sentence often runs past 24 keys and then was never checked after a pause;
            // 80 is the app's own limit for the pause pass (ImeSessionController). Typo set (typo-correction-1214): omission
            // rescued in the first five 18%→20%, extra key 14%→18%, sentences typed right unchanged.
            "\ncyime_omission_schema: $pauseId\n\ncyime_pause_correction:\n  margin: 3.0\n  max_keys: 80\n")
        // 14-key full pinyin after a pause (2026-11-20, 九键14键纠错方案 A): 14 keys had no correction at all. The input
        // is merged keys (QETUOADGJZCB, l and m alone), so this prism spells every syllable with merged keys only and
        // adds it with one key left out, one key pressed twice and two keys typed in the wrong order, inside one
        // syllable, as fuzzy spellings like the double pinyin pause prism (the reading as typed keeps the lead). Marked
        // with ~ until all rules have run so that one edit cannot feed another (as cyime_digit_edit). It is read only
        // after a pause and gated by the word model (cyime_pause_correction in assets/rime_chinese/pinyin_14jian.schema.yaml);
        // letters: one key a letter, so the slip kind (and its switch) comes from the reading's letters against the keys.
        val k14PauseId = "cyime_pause_14jian"
        val k14Key = "[A-Zlm]"
        File(root, "$k14PauseId.schema.yaml").writeText(buildString {
            append("schema:\n  schema_id: $k14PauseId\n  name: 14键停顿纠错索引\n  version: '1'\n")
            append("translator:\n  dictionary: rime_ice\n  prism: $k14PauseId\n  enable_user_dict: false\n")
            append("speller:\n  alphabet: QETUOADGJZCBlm\n  delimiter: \" '\"\n  algebra:\n")
            append("    - erase/^[A-Z]\$/\n")
            append("    - xlit/qwertyuiopasdfghjkzxcvbn/QQEETTUUOOAADDGGJJZZCCBB/\n")
            for (i in 0..5) append("    - fuzz/^($k14Key{$i})$k14Key($k14Key${if (i == 0) "+" else "*"})\$/~\$1\$2/\n")
            for (i in 0..5) append("    - fuzz/^($k14Key{$i})($k14Key)($k14Key*)\$/~\$1\$2\$2\$3/\n")
            for (i in 0..4) append("    - fuzz/^($k14Key{$i})($k14Key)($k14Key)($k14Key*)\$/~\$1\$3\$2\$4/\n")
            append("    - xform/^~//\n")
        })
        // Built-in letter arrangements (settings/BuiltinLetterLayouts.kt): same schema, own ID and name.
        for ((id, name) in listOf("pinyin_qwjrtk" to "QWJRTK（双拇指）", "pinyin_cyletix10" to "Cyletix10（实验）",
                "pinyin_colemak" to "Colemak", "pinyin_typewise" to "Typewise",
                "pinyin_clearflow" to "ClearFlow")) {
            File(root, "$id.schema.yaml").writeText(fullPinyinSchema
                .replace("schema_id: rime_ice", "schema_id: $id")
                .replace("name: 雾凇拼音", "name: $name"))
        }

        // 用户 11-11（B 站）说打不出的字：8105 里没有，原来只在默认关着的生僻字开关里（读音取 rime-ice 41448）。
        // 直接进主词库，单字权重 1 排在同音字最后，不抢常用字；生僻字表不再重复带它们。雫 8105 只有 xia，补上 na。
        // 槻 榎 塁 原来也在这里，11-20 挪到「日文汉字」（日本的字，他：不该在主词库里）。
        val directRareChars = linkedSetOf("吔\tye", "蚵\tke",
            // 用户 11-19（蛇喰梦子）：can qi sun 都打不出喰，它只在词里（东京喰种）。补上字典里的三个读音。
            "喰\tcan", "喰\tqi", "喰\tsun")
        val directRareTexts = directRareChars.mapTo(HashSet()) { it.substringBefore('\t') }
        // Same IME vocabulary as CyIME-Windows data/rime/cyime_terms.dict.yaml; imported after upstream
        // tables so upstream weights win on duplicates.
        File(root, "cyime_terms.dict.yaml").writeText(
            "# CyIME vocabulary shared with CyIME-Windows.\n---\nname: cyime_terms\nversion: \"2026-10-01\"\nsort: by_weight\n...\n" +
            listOf("浮窗\tfu chuang\t10000", "悬浮工具栏\txuan fu gong ju lan\t5000", "语音上屏\tyu yin shang ping\t5000",
                "自动互联\tzi dong hu lian\t5000", "候选窗\thou xuan chuang\t5000", "候选框\thou xuan kuang\t5000",
                "流式识别\tliu shi shi bie\t5000", "语音转写\tyu yin zhuan xie\t5000", "九宫格输入\tjiu gong ge shu ru\t5000",
                "数字小键盘\tshu zi xiao jian pan\t5000",
                // Key and keyboard names the IME itself uses (2026-10-19: yuyanjian had no 语言键, so 语言见 won).
                "语言键\tyu yan jian\t5000", "换行键\thuan hang jian\t5000", "表情键\tbiao qing jian\t5000",
                "中英键\tzhong ying jian\t5000", "上档键\tshang dang jian\t5000", "大小写键\tda xiao xie jian\t5000",
                "逗号键\tdou hao jian\t5000", "句号键\tju hao jian\t5000", "剪贴板键\tjian tie ban jian\t5000",
                "收起键\tshou qi jian\t5000", "全选键\tquan xuan jian\t5000", "撤销键\tche xiao jian\t5000",
                "拼音键\tpin yin jian\t5000", "手写键\tshou xie jian\t5000", "地球键\tdi qiu jian\t5000",
                "搜索键\tsou suo jian\t5000", "十四键\tshi si jian\t5000", "悬浮键盘\txuan fu jian pan\t5000",
                "单手键盘\tdan shou jian pan\t5000", "键盘高度\tjian pan gao du\t5000",
                "雫\tna\t1", "吔屎\tye shi\t10", "蚵仔煎\tke zai jian\t50").joinToString("\n", postfix = "\n") +
            directRareChars.joinToString("\n", postfix = "\n") { "$it\t1" } +
            // Only words rime-ice lacks: a second copy of an existing entry is just more to look up.
            ((domainFloors.keys - domainPresent) + (misreadFloors.keys - misreadPresent)).joinToString("\n", postfix = "\n") {
                it + "\t" + maxOf(domainFloors[it] ?: 0, misreadFloors[it] ?: 0)
            })
        // rime-ice reads the adverbial 地 in 慢慢地/默默地 only as de; many people type it as di (manmandi), which
        // matched nothing and gave 慢慢滴. Offer every such entry under di too, at the same weight: a larger
        // (whole 的/地/得 family) weight was tried and pushed 有效地 over 有效的 for the initials yxd.
        val diVariants = listOf("base", "ext").flatMap { name ->
            var body = false
            File(root, "cn_dicts/$name.dict.yaml").readLines().mapNotNull { line ->
                if (line.trim() == "...") body = true
                val fields = line.split('\t')
                if (body && fields.size == 3 && fields[0].length >= 2 && fields[0].endsWith("地") && fields[1].endsWith(" de"))
                    fields[0] + "\t" + fields[1].dropLast(2) + "di\t" + fields[2] else null
            }
        }.distinct()
        check(diVariants.size > 500) { "Adverbial 地 entries not found in rime_ice base/ext" }
        File(root, "cyime_di.dict.yaml").writeText(
            "# Adverbial 地 typed as di (generated from rime_ice base/ext).\n---\nname: cyime_di\nversion: \"2026-10-19\"\nsort: by_weight\n...\n" +
            diVariants.joinToString("\n", postfix = "\n"))
        // Rare characters (user 2026-10-30: 瀺 chan had no candidate). 8105.dict.yaml is only the 通用规范汉字表;
        // upstream's large table 41448.dict.yaml (Unihan kMandarin + zdic readings) ships disabled. Importing all of
        // it cost the nine-key replay +140% dictionary entries per key at the same first candidates, so the
        // characters 8105 lacks go to cyime_rare.txt instead, read by lua/cyime_rare_chars.lua for full-pinyin 26 keys,
        // nine keys, double pinyin and 14 keys only while its switch is on. Keep newer extensions even if
        // the build JDK predates them. Android checks the actual font when installing these assets.
        // 常用字几乎不用的读音（他 11-29：九键打 de ni 首选成了「怎么做的呢」，呢 在 8105 里读 ni 的权重是 9，读 ne 的是
        // 150 万）：一个字的某个读音不到这个字最常用读音的万分之一，整句拿它凑字只会凑出没打的那个音。挪出主词库，和下面
        // 大字表的少见读音一样跟生僻字开关走（默认关）。词里的读音在词库里（呢喃 ni nan、呢子），不受影响。
        val faintReadings = ArrayList<String>()
        run {
            val charTable = File(root, "cn_dicts/8105.dict.yaml")
            val lines = charTable.readLines()
            var inBody = false
            val rows = lines.map { line ->
                if (!inBody) { inBody = line.trimEnd() == "..."; null }
                else line.split('\t').takeIf { !line.startsWith("#") && it.size >= 3 && it[2].trim().toLongOrNull() != null }
            }
            val best = HashMap<String, Long>()
            rows.forEach { f -> if (f != null) best.merge(f[0], f[2].trim().toLong()) { x, y -> maxOf(x, y) } }
            val kept = lines.filterIndexed { i, _ ->
                val f = rows[i]
                val faint = f != null && f[2].trim().toLong() * 10000 < best.getValue(f[0])
                if (faint) faintReadings += f!![0] + "\t" + f[1]
                !faint
            }
            check("呢\tni" in faintReadings && "了\tliao" !in faintReadings && faintReadings.size in 100..400) {
                "8105 faint readings changed: ${faintReadings.size}"
            }
            charTable.writeText(kept.joinToString("\n", postfix = "\n"))
            // 生僻字排在同读音单字之后（12-14，椛 在 14 键排到第 208：生僻字原来一律排在整段所有候选之后，14 键一串键对
            // 几个读音，前面压着别的读音的上百个字和词）。每个读音记下主词库里这个读音最少见的那个字（字频最低，同频取先出现的），
            // lua/cyime_rare_order.lua 在候选里等到这个字出来，就把这个读音的生僻字接在它后面。
            val least = java.util.TreeMap<String, Pair<String, Long>>()
            kept.forEach { line ->
                val f = line.split('\t')
                if (!line.startsWith("#") && f.size >= 3 && f[1].isNotEmpty() && f[1].all { it in 'a'..'z' } &&
                    f[0].codePointCount(0, f[0].length) == 1) {
                    val count = f[2].trim().toLongOrNull() ?: return@forEach
                    val known = least[f[1]]
                    if (known == null || count < known.second) least[f[1]] = f[0] to count
                }
            }
            check(least.size in 380..450 && least["hua"] != null) { "8105 readings changed: ${least.size}" }
            File(root, "cyime_rare_anchor.txt").writeText(
                least.entries.joinToString("\n", postfix = "\n") { it.key + "\t" + it.value.first })
        }
        val common = HashSet<String>()
        val commonCodes = HashSet<String>()
        val commonReadings = HashMap<String, MutableSet<String>>()
        var commonBody = false
        File(root, "cn_dicts/8105.dict.yaml").forEachLine { line ->
            if (!commonBody) { commonBody = line.trimEnd() == "..."; return@forEachLine }
            val fields = line.split('\t')
            if (!line.startsWith("#") && fields.size >= 2) {
                common += fields[0]; commonCodes += fields[1]
                commonReadings.getOrPut(fields[0]) { HashSet() } += fields[1]
            }
        }
        // 日文汉字（他 11-20：沢 这种字他从没见过，凭什么打得出来；是日语的字就叫日语的字，词组也一样）：
        // data/cyime_japanese_kanji.txt 里的字和日本人名、地名、作品名不进主词库，挪到 cyime_japanese.txt，
        // 「日文汉字」开着才出（lua/cyime_rare_chars.lua，默认关）。韩国自造的字、粤语字也各自一张表、一个开关。
        fun charList(file: File): Pair<Set<String>, Set<String>> {
            val chars = LinkedHashSet<String>()
            val words = LinkedHashSet<String>()
            file.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                if (line.startsWith("|")) words += line.drop(1)
                else line.codePoints().forEach { chars += String(Character.toChars(it)) }
            }
            return chars to words
        }
        val (japaneseChars, japaneseWords) = charList(japaneseKanji)
        val koreanSet = charList(koreanChars).first
        val cantoneseSet = charList(cantoneseChars).first
        check(japaneseChars.size > 400 && japaneseWords.isNotEmpty() && koreanSet.isNotEmpty() && cantoneseSet.size > 100) {
            "Character lists in data/ are empty"
        }
        val japaneseRows = mutableListOf<String>()
        for (name in listOf("base", "ext", "tencent", "others")) {
            val dict = File(root, "cn_dicts/$name.dict.yaml")
            var body = false
            val kept = dict.readLines().filter { line ->
                if (!body) { body = line.trim() == "..."; return@filter true }
                val fields = line.split('\t')
                val text = fields[0]
                val japanese = !line.startsWith("#") && fields.size >= 2 &&
                    (text in japaneseWords || text.codePoints().anyMatch { String(Character.toChars(it)) in japaneseChars })
                if (japanese) japaneseRows += text + "\t" + fields[1]
                !japanese
            }
            dict.writeText(kept.joinToString("\n", postfix = "\n"))
        }
        // 主词库里带日本字的词都要在表里（上游改了才会多出来，要人看过再分），表里的词也都要找到。
        val movedWords = japaneseRows.map { it.substringBefore('\t') }.toSet()
        check(movedWords == japaneseWords) {
            "Japanese words in rime-ice changed: not listed ${movedWords - japaneseWords}, not found ${japaneseWords - movedWords}"
        }
        val largeTable = File(root, "cn_dicts/41448.dict.yaml")
        // 常用字的少见读音（他 11-20：开了生僻字还缺不缺字？谜 读 mei，8105 只有 mi）：大字表里有、8105 这个字没有的读音，
        // 跟生僻字开关走（lua 里排在这个读音的生僻字前面，上屏不记次数）。雫 na 已经在 cyime_terms 里。
        var readingsBody = false
        val rareReadings = largeTable.readLines().filter { line ->
            if (!readingsBody) { readingsBody = line.trimEnd() == "..."; return@filter false }
            val fields = line.split('\t')
            !line.startsWith("#") && fields.size == 2 && fields[0] in common && fields[1] in commonCodes &&
                fields[1] !in commonReadings.getValue(fields[0]) && line != "雫\tna"
        }.distinct()
        check(rareReadings.any { it == "谜\tmei" } && rareReadings.size in 300..2000) { "Upstream readings changed: ${rareReadings.size}" }
        // 缺字门禁（他 12-01：手写、打字补了还缺）：通用规范汉字表 8105 字的每个规范读音（data/cyime_standard_chars.tsv，
        // 《通用规范汉字字典》）都要不开生僻字开关就能打出来。8105 字表里没有的规范读音（上面挪走的 单 shan、识 zhi、
        // 行 heng、尉 yu，雾凇本来就没收的 嗯 ng、呣 m）写进 cyime_standard_readings.txt，lua/cyime_rare_chars.lua 一直补：
        // 只在整段输入正好是这个读音（组词时是开头那个读音）时补成单字候选，排在同音字后面，不进整句，所以不会再出
        // 上面「怎么做的呢」那种整句拿它凑字的事。这些读音不再跟生僻字开关（开着时也不重复出）。
        val standardReadings = ArrayList<String>()
        val standardSet = HashSet<String>()
        standardChars.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val fields = line.split('\t')
            check(fields.size == 2 && fields[0].codePointCount(0, fields[0].length) == 1) { "Bad row in ${standardChars.name}: $line" }
            standardSet += fields[0]
            fields[1].split(' ').forEach { code ->
                if (code !in commonReadings[fields[0]].orEmpty()) standardReadings += fields[0] + "\t" + code
            }
        }
        check(standardSet.size == 8105) { "${standardChars.name} must list the 8105 characters: ${standardSet.size}" }
        check("单\tshan" in standardReadings && "呢\tne" !in standardReadings && standardReadings.size in 50..400) {
            "Standard readings missing from 8105.dict.yaml changed: ${standardReadings.size}"
        }
        File(root, "cyime_standard_readings.txt").writeText(standardReadings.joinToString("\n", postfix = "\n"))
        val standardReadingSet = standardReadings.toHashSet()
        File(root, "cyime_rare_readings.txt").writeText((rareReadings + faintReadings).distinct()
            .filter { it !in standardReadingSet }.joinToString("\n", postfix = "\n"))
        var largeBody = false
        val largeSingles = largeTable.readLines().filter { line ->
            if (!largeBody) { largeBody = line.trimEnd() == "..."; return@filter false }
            val fields = line.split('\t')
            val text = fields[0]
            !line.startsWith("#") && fields.size == 2 && text.codePointCount(0, text.length) == 1
        }
        val rare = largeSingles.filter { line ->
            val text = line.substringBefore('\t')
            text !in common && text !in directRareTexts
        }
        // The optional translator builds its own spelling index. 黁 nun and 𲰹 nia have no main-table syllable.
        val validReading = Regex("[a-z]+")
        check(rare.all { validReading.matches(it.substringAfter('\t')) }) { "Invalid character reading in 41448.dict.yaml" }
        val expected = largeSingles.mapTo(HashSet()) { it.substringBefore('\t') }
        check(expected.size >= 40423 && "瀺\tchan" in rare) { "Upstream 41448.dict.yaml changed" }
        // Stable within each group. Append supplementary characters after both existing groups.
        fun charGroup(row: String) = when {
            row[0].isHighSurrogate() -> 2
            row[0].code < 0x4E00 -> 1
            else -> 0
        }
        fun writeList(name: String, rows: List<String>) = File(root, name).writeText(
            rows.sortedBy(::charGroup).joinToString("\n", postfix = "\n"))
        val (japaneseCharRows, notJapanese) = rare.partition { it.substringBefore('\t') in japaneseChars }
        val (koreanRows, notKorean) = notJapanese.partition { it.substringBefore('\t') in koreanSet }
        val (cantoneseRows, chineseRows) = notKorean.partition { it.substringBefore('\t') in cantoneseSet }
        // 包括扩展 B 的 𠮟，仍由日文汉字开关控制。
        val found = (japaneseCharRows + koreanRows + cantoneseRows).map { it.substringBefore('\t') }.toSet()
        check(found == (japaneseChars + koreanSet + cantoneseSet) &&
            japaneseCharRows.any { it == "沢\tze" }) { "Character lists no longer match 41448.dict.yaml" }
        writeList("cyime_rare.txt", chineseRows)
        // Words keep their order (by reading as in rime-ice) after the characters.
        File(root, "cyime_japanese.txt").writeText((japaneseCharRows.sortedBy(::charGroup) +
            japaneseRows.distinct()).joinToString("\n", postfix = "\n"))
        writeList("cyime_korean.txt", koreanRows)
        writeList("cyime_cantonese.txt", cantoneseRows)
        expected.removeAll(common)
        expected.removeAll(directRareTexts)
        for (category in listOf("rare", "japanese", "korean", "cantonese")) {
            File(root, "cyime_$category.txt").forEachLine { expected.remove(it.substringBefore('\t')) }
        }
        check(expected.isEmpty()) { "Missing characters from 41448.dict.yaml: ${expected.take(12)}" }
        largeTable.delete()
        val iceDict = File(root, "rime_ice.dict.yaml")
        val othersImport = "  - cn_dicts/others   # 一些杂项\n"
        check(iceDict.readText().split(othersImport).size == 2) { "Upstream rime_ice import list changed" }
        iceDict.writeText(iceDict.readText().replace(othersImport, othersImport + "  - cyime_terms\n  - cyime_di\n  - cyime_mixed\n  - cyime_erhua\n"))
        // 儿化：前一个字的音节写成 -zhe（一个音节，两个字），26 键、14 键、九键的 speller 里各有一条规则让它打 zher，算打全的。
        // =tou（头儿）只有 26 键收。别的方案（双拼、注音、导入的）打不出这两个记号；注音的 - 键是 ㄦ，它的方案自己先删。
        val erhuaRows = erhua.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        check(erhuaRows.size > 100 && erhuaRows.all { it.matches(Regex("[^\t]*儿[^\t]*\t(?:[a-z]+ )*[-=][a-z]+(?: [a-z]+)*\t\\d+")) }) { "Bad row in data/cyime_erhua.tsv" }
        File(root, "cyime_erhua.dict.yaml").writeText(
            "# 儿化只打一个 r 的词（CyIME tools/dictionaries/erhua/）。\n---\nname: cyime_erhua\nversion: \"1\"\nsort: by_weight\n...\n" +
            erhuaRows.joinToString("\n", postfix = "\n"))
        // Minority readings for the joint decoder (t9/reading_table), same rule as tools/ime_lab/reading_table.py:
        // ln(count / count of the text's main reading) when below -1. The word model scores words, not readings,
        // so 的 (also di, as in 目的) took momodi from 默默地. The first imported table wins, as in Rime;
        // tencent has one reading per word and is skipped.
        val firstWeight = HashMap<String, HashMap<String, Double>>()
        val spelled = Regex("[a-z]+( [a-z]+)*")
        Regex("(?m)^  - ([^\\s#]+)").findAll(iceDict.readText().substringAfter("import_tables:").substringBefore("\n..."))
            .map { it.groupValues[1] }.filter { it != "cn_dicts/tencent" }.forEach { name ->
                var body = false
                File(root, "$name.dict.yaml").forEachLine { line ->
                    if (!body) { body = line.trimEnd() == "..."; return@forEachLine }
                    val fields = line.split('\t')
                    if (line.startsWith("#") || fields.size < 2 || !spelled.matches(fields[1])) return@forEachLine
                    firstWeight.getOrPut(fields[0]) { HashMap(2) }
                        .putIfAbsent(fields[1], fields.getOrNull(2)?.trim()?.toDoubleOrNull() ?: 0.0)
                }
            }
        val readings = firstWeight.flatMap { (text, codes) ->
            val top = codes.values.maxOrNull() ?: 0.0
            if (codes.size < 2 || top <= 0) emptyList() else codes.mapNotNull { (code, weight) ->
                val share = kotlin.math.ln(maxOf(weight, 1.0) / top)
                if (share < -1.0) "$text\t$code\t" + String.format(java.util.Locale.ROOT, "%.3f", share) else null
            }
        }.sorted()
        check(readings.any { it.startsWith("的\tdi\t") }) { "Minority reading 的 di not found" }
        File(root, "cyime_readings.txt").writeText(readings.joinToString("\n", postfix = "\n"))
        // Zero-download 3.84 MB built-in word trigram fallback (t9_ngram_builtin.lm): used when rime/t9_ngram.lm is
        // not downloaded yet or fails validation, while keeping SentenceModelGuarantee auto-download active.
        val cachedBuiltin = File(rootProject.projectDir, ".gradle/chinese-data/$builtinNgramFile")
        if (!cachedBuiltin.isFile || chineseSha(cachedBuiltin) != builtinNgramSha) {
            check(!gradle.startParameter.isOffline) { "Run prepareChineseDictionaries once online." }
            cachedBuiltin.parentFile.mkdirs()
            val pending = File(cachedBuiltin.parentFile, "${cachedBuiltin.name}.download")
            val urls = listOf(
                "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/models/sentence/$builtinNgramFile",
                "https://github.com/Cyletix/CyIME/releases/download/models/$builtinNgramFile",
            )
            var fetched = false
            for (url in urls) {
                val connection = URI(url).toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 30000
                connection.readTimeout = 300000
                try {
                    if (connection.responseCode == 200) {
                        connection.inputStream.use { i -> pending.outputStream().use { i.copyTo(it) } }
                        if (chineseSha(pending) == builtinNgramSha) {
                            pending.copyTo(cachedBuiltin, overwrite = true)
                            fetched = true
                            break
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    connection.disconnect()
                    pending.delete()
                }
            }
            check(fetched) { "Built-in N-gram model download or checksum failed ($builtinNgramFile)" }
        }
        cachedBuiltin.copyTo(File(root, "t9_ngram_builtin.lm"), overwrite = true)
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(prepareChineseDictionaries) }
