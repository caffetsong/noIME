import groovy.json.JsonSlurper
import java.util.TreeSet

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
    // 音节表（他 12-14「biang 打不出来」）：九键左栏的音节表是手抄的，漏了 biang、cei，词库里有的字在九键选不到读音。
    // 主词库 8105 字表里出现的每个音节，下面每张手抄的音节表都要有（多出来的不管，比如 nun）。新抄一张音节表就登记在这里。
    // ScelDictionary.kt 的表不登记：那是搜狗 .scel 文件格式里按下标对应的 413 个音节，加一个就全错位。
    val syllableLists = listOf(
        "src/main/jni/librime-t9/src/t9_pinyin_map.cc",                      // 九键左栏、数字切音节
        "src/main/java/com/kingzcheung/xime/settings/DoublePinyinScheme.kt", // 自定义双拼
        "src/main/java/com/kingzcheung/xime/settings/TxtCellDictionary.kt",  // 导入拼音连写的词库
        "src/main/assets/rime_chinese/lua/cyime_wubi_topup.lua",             // 五笔拼音混输顶屏
        "data/cyime_single_syllable.lua",                                    // 整音节单字靠前
        "src/main/assets/glide_pinyin.txt",                                  // 滑行
    ).map(::file)
    inputs.files(syllableLists)
    // 补字字体：主词库里扩展 B 区以后的字（𰻝 biang 这类），系统字体常没有字形，候选成了方框。
    // tools/fonts/build_han_ext_font.py 从遍黑体取这些字做成小字体，候选栏缺字形时用它画（ExtHanGlyphs.kt）。
    val hanExtFont = file("src/main/assets/cyime_han_ext.ttf")
    inputs.files(hanExtFont)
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
        /** TrueType 字体 cmap 里的码位（格式 4 和 12，够读 tools/fonts 生成的字体）。 */
        fun ttfCodePoints(font: ByteArray): Set<Int> {
            val b = java.nio.ByteBuffer.wrap(font)
            fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
            fun u32(at: Int) = b.getInt(at).toLong() and 0xFFFFFFFFL
            val cmap = (0 until u16(4)).map { 12 + it * 16 }.firstOrNull { String(font, it, 4, Charsets.US_ASCII) == "cmap" }
                ?.let { u32(it + 8).toInt() } ?: return emptySet()
            val out = HashSet<Int>()
            for (i in 0 until u16(cmap + 2)) {
                val sub = cmap + u32(cmap + 4 + i * 8 + 4).toInt()
                when (u16(sub)) {
                    12 -> for (g in 0 until u32(sub + 12).toInt()) {
                        val at = sub + 16 + g * 12
                        for (cp in u32(at)..u32(at + 4)) out += cp.toInt()
                    }
                    4 -> {
                        val segments = u16(sub + 6) / 2
                        for (s in 0 until segments) {
                            val end = u16(sub + 14 + s * 2)
                            val start = u16(sub + 16 + segments * 2 + s * 2)
                            if (start != 0xFFFF) for (cp in start..end) out += cp
                        }
                    }
                }
            }
            return out
        }
        // 音节表：雾凇 8105 字表（主词库的单字）里出现的音节。
        val dictSyllables = TreeSet<String>()
        run {
            var body = false
            File(chinese, "cn_dicts/8105.dict.yaml").forEachLine { line ->
                if (!body) { body = line.trimEnd() == "..."; return@forEachLine }
                val fields = line.split('\t')
                if (!line.startsWith("#") && fields.size >= 2) fields[1].split(' ').filter { it.matches(Regex("[a-z]+")) }.forEach { dictSyllables += it }
            }
        }
        check("biang" in dictSyllables && dictSyllables.size > 400) { "8105.dict.yaml syllables: ${dictSyllables.size}" }
        syllableLists.forEach { list ->
            val listed = Regex("[a-z]+").findAll(list.readText()).map { it.value }.toHashSet()
            gaps["音节表缺音节（${list.name}）"] = dictSyllables.filter { it !in listed }
        }
        // 补字字体：主词库（import_tables，不含默认关的生僻字表）里补充平面的字都要在字体的 cmap 里。
        val mainTables = Regex("(?m)^  - ([^\\s#]+)").findAll(File(chinese, "rime_ice.dict.yaml").readText()
            .substringAfter("import_tables:").substringBefore("\n...")).map { it.groupValues[1] }.toList()
        check("cn_dicts/8105" in mainTables) { "rime_ice.dict.yaml import_tables: $mainTables" }
        val supplementary = TreeSet<Int>()
        mainTables.forEach { name ->
            var body = false
            File(chinese, "$name.dict.yaml").forEachLine { line ->
                if (!body) { body = line.trimEnd() == "..."; return@forEachLine }
                if (!line.startsWith("#")) line.substringBefore('\t').codePoints().filter { it >= 0x20000 }.forEach { supplementary += it }
            }
        }
        val fontChars = if (hanExtFont.isFile) ttfCodePoints(hanExtFont.readBytes()) else emptySet()
        gaps["补字字体缺字（${hanExtFont.name}，重跑 tools/fonts/build_han_ext_font.py）"] =
            supplementary.filter { it !in fontChars }.map { String(Character.toChars(it)) }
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
