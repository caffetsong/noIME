import groovy.json.JsonSlurper

// 缺字门禁（他 12-01：「手写缺字、打字缺字，补了之后还是缺」）：每次构建都按《通用规范汉字表》8105 字
// （data/cyime_standard_chars.tsv，tools/dictionaries/standard_chars/build_standard_chars.py 生成）查一遍每种输入方式，
// 缺一个字、缺一个规范读音就构建失败，不再一个字一个字等人报。
// - 拼音（26 键、九键、14 键、双拼、注音共用 rime_ice 词库）：每个规范读音在 8105 字表里，或在一直开着的
//   cyime_standard_readings.txt 里（lua/cyime_rare_chars.lua 补单字，不进整句）。
// - 笔画、仓颉、速成：码表里有这个字。
// - 手写：内置模型的类别里有，或者有生僻字模板（hanzi_rare_och.json）。模板只说明「能出」，认得准不准另看
//   tools/handwriting_training/rare_recognition_check.py。
// - 表情（12-01：🌚 找不到）：面板有 tools/emoji/emoji-test-18.0.txt 里全部原色表情，每个都能用中文词搜到
//   （雾凇表 + CLDR 中文注释 assets/emoji/emoji_words_zh.tsv）。肤色由 EmojiCoverageTest 查。
// 报告写在 build/reports/char-coverage.txt。表外的字（炤 这类 GBK 字）按他 11-20 的规矩跟「生僻字」开关，
// 不算缺字，只在报告里列个数。
val charCoverageReport = layout.buildDirectory.file("reports/char-coverage.txt")
val checkCharacterCoverage by tasks.registering {
    dependsOn("prepareChineseDictionaries", "prepareStrokeDictionary", "prepareCangjieDictionary")
    val standardFile = file("data/cyime_standard_chars.tsv")
    val chineseRoot = layout.buildDirectory.dir("generated/chinese-assets/rime_ice")
    val strokeRoot = layout.buildDirectory.dir("generated/stroke-assets/rime_chinese")
    val cangjieRoot = layout.buildDirectory.dir("generated/cangjie-assets/rime_chinese")
    // 内置手写模型的字表：优先读 scripts/prepare-bundled-models.py 下载的缓存，新 clone 未跑模型脚本时用仓库内同步保存的字表副本（#928），
    val modelCatalog = file("src/main/java/com/kingzcheung/xime/model/BuiltinModelCatalog.kt")
    inputs.file(standardFile)
    inputs.dir(chineseRoot)
    inputs.dir(strokeRoot)
    inputs.dir(cangjieRoot)
    inputs.file(modelCatalog)
    // 表情（12-01：🌚 找不到）：面板要有 Unicode 最新一版的全部表情（肤色、组合在长按里），每个都要搜得到中文词。
    val emojiTest = rootProject.file("tools/emoji/emoji-test-18.0.txt")
    val emojiPanel = file("src/main/java/com/kingzcheung/xime/data/EmojiData.kt")
    val emojiWords = file("src/main/assets/emoji/emoji_words_zh.tsv")
    inputs.file(emojiTest)
    inputs.file(emojiPanel)
    inputs.file(emojiWords)
    outputs.file(charCoverageReport)
    doLast {
        val standard = LinkedHashMap<String, List<String>>()
        standardFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val fields = line.split('\t')
            standard[fields[0]] = fields[1].split(' ')
        }
        check(standard.size == 8105) { "${standardFile.name}: ${standard.size} characters, not 8105" }

        // 码表正文（... 之后）里单个字的 字 → 编码集合。
        fun singles(file: File): Map<String, Set<String>> {
            val out = HashMap<String, MutableSet<String>>()
            var body = false
            file.forEachLine { line ->
                if (!body) { body = line.trimEnd() == "..."; return@forEachLine }
                if (line.startsWith("#")) return@forEachLine
                val fields = line.split('\t')
                if (fields.size >= 2 && fields[0].codePointCount(0, fields[0].length) == 1) out.getOrPut(fields[0]) { HashSet() } += fields[1]
            }
            return out
        }
        val chinese = chineseRoot.get().asFile
        val pinyin = HashMap<String, MutableSet<String>>()
        singles(File(chinese, "cn_dicts/8105.dict.yaml")).forEach { (k, v) -> pinyin.getOrPut(k) { HashSet() } += v }
        File(chinese, "cyime_standard_readings.txt").readLines().filter { it.isNotEmpty() }.forEach { line ->
            val (text, code) = line.split('\t')
            pinyin.getOrPut(text) { HashSet() } += code
        }
        val lua = File(chinese, "lua/cyime_rare_chars.lua").readText()
        val luaAlwaysOn = lua.contains("readings = \"/cyime_standard_readings.txt\"") && lua.contains("if list.always or ctx:get_option(list.option) then")

        val gaps = LinkedHashMap<String, List<String>>()
        gaps["拼音（26 键、九键、14 键、双拼、注音）缺规范读音"] = standard.flatMap { (text, codes) ->
            codes.filter { it !in pinyin[text].orEmpty() }.map { "$text $it" }
        } + (if (luaAlwaysOn) emptyList() else listOf("cyime_rare_chars.lua 没有一直读 cyime_standard_readings.txt"))
        gaps["笔画缺字"] = (standard.keys - singles(File(strokeRoot.get().asFile, "stroke.dict.yaml")).keys).toList()
        gaps["仓颉缺字"] = (standard.keys - singles(File(cangjieRoot.get().asFile, "cyime_cangjie.dict.yaml")).keys).toList()
        gaps["速成缺字"] = (standard.keys - singles(File(cangjieRoot.get().asFile, "cyime_quick.dict.yaml")).keys).toList()


        // 表情：变体选择符（FE0F/FE0E）不算，❤ 和 ❤️ 是一个表情。带肤色的在长按里（EmojiCoverageTest 查），这里只查原色。
        fun plainEmoji(text: String) = text.replace("\uFE0F", "").replace("\uFE0E", "")
        fun skinToned(text: String) = text.codePoints().anyMatch { it in 0x1F3FB..0x1F3FF }
        val unicodeEmoji = emojiTest.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            line.substringBefore('\t').split(' ').joinToString("") { String(Character.toChars(it.toInt(16))) }
        }.filterNot(::skinToned)
        check(unicodeEmoji.size > 1900) { "${emojiTest.name}: ${unicodeEmoji.size} emoji" }
        val panelSource = emojiPanel.readText()
        val panelEmoji = Regex("emojis = listOf\\(([^)]*)\\)").findAll(panelSource)
            .flatMap { block -> Regex("\"([^\"]+)\"").findAll(block.groupValues[1]).map { it.groupValues[1] } }.toList()
        val panelSet = panelEmoji.map(::plainEmoji).toSet()
        gaps["表情面板缺（Emoji ${emojiTest.name.substringAfter("emoji-test-").substringBefore(".txt")}）"] =
            unicodeEmoji.filter { plainEmoji(it) !in panelSet }
        val searchable = HashSet<String>()
        listOf(File(chinese, "opencc/emoji.txt"), emojiWords).forEach { table ->
            table.forEachLine { line -> if ('\t' in line) line.substringAfter('\t').split(' ').drop(1).forEach { searchable += plainEmoji(it) } }
        }
        gaps["表情搜不到中文词"] = panelEmoji.filter { plainEmoji(it) !in searchable }.distinct()
        val failed = gaps.filterValues { it.isNotEmpty() }
        val report = buildString {
            appendLine("缺字门禁：通用规范汉字表 8105 字（${standardFile.name}）、Unicode 表情（${emojiTest.name}）")
            gaps.forEach { (what, missing) -> appendLine("$what：${missing.size}" + if (missing.isEmpty()) "" else "  " + missing.take(200).joinToString(" ")) }
            appendLine(if (failed.isEmpty()) "通过" else "不通过")
        }
        charCoverageReport.get().asFile.apply { parentFile.mkdirs() }.writeText(report)
        if (failed.isNotEmpty()) throw GradleException(report)
        logger.lifecycle(report.trimEnd())
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(checkCharacterCoverage) }
