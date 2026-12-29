package com.kingzcheung.xime.settings

/**
 * 一套双拼键位：zh/ch/sh 各占一个键，每个韵母（按词库里的拼写，如 jue 的 ue、lüe 的 ve）占一个键，
 * 零声母音节各有两键编码。由它生成 Rime 拼写规则和编码显示规则；词库、符号和按键排列沿用小鹤双拼方案
 * （26 键、九键、14 键各一个版本）。
 */
data class DoublePinyinScheme(
    val id: String,
    val name: String,
    val initials: Map<String, Char>,
    val finals: Map<String, Char>,
    val zero: Map<String, String>,
    /**
     * 普通声母换到别的键（乱序十七：p 在 H 键、k 在 J 键、r 在 N 键、z 在 W 键、c 在 F 键、s 在 M 键）；
     * 没写的声母按它本身那个字母。键位表编辑器不改它，自定义方案都是空的，生成的规则和以前一字不差。
     */
    val plainInitials: Map<Char, Char> = emptyMap(),
    /**
     * 自带键盘：打字用 xime.yaml 里这个键盘段（乱序十七是 qwerty_lxsq17 的 17 个键），不用 26 键和所选字母排列，
     * 也不生成九键、14 键和自建布局上的版本（那些键位是给 26 键双拼排的）。null 是普通双拼。
     */
    val ownLayout: String? = null,
) {
    /** 微软、搜狗双拼把 ing 放在分号键上：Rime 字母表加分号，26 键第二排补一个分号键，不生成九键、14 键版本。 */
    val usesSemicolon: Boolean get() = ';' in finals.values

    /** 音节的双拼编码；表里缺键或不是标准音节时为空。 */
    fun code(syllable: String): String? {
        zero[syllable]?.let { return it }
        val initial = SPECIAL_INITIALS.firstOrNull { syllable.startsWith(it) }
            ?: syllable.take(1).takeIf { it.isNotEmpty() && it[0] in PLAIN_INITIALS } ?: return null
        val key = finals[syllable.substring(initial.length)] ?: return null
        val first = if (initial.length == 2) initials[initial] ?: return null else plainKey(initial[0])
        return "$first$key"
    }

    /** 普通声母实际按的键（见 [plainInitials]）。 */
    private fun plainKey(initial: Char): Char = plainInitials[initial] ?: initial

    /** 同一编码对应多个音节（如首道双拼 dk = den/dia）；音节按常用程度排列，词库负责区分。 */
    fun collisions(): Map<String, List<String>> = SYLLABLES.groupBy { code(it) }
        .filterKeys { it != null }.filterValues { it.size > 1 }.mapKeys { it.key!! }

    /** 不能保存的问题；编码重复只提示，不阻止保存。 */
    fun problems(): List<String> = buildList {
        if (name.isBlank() || name.length > 32) add("方案名称需要 1 至 32 个字")
        if (!id.matches(ID_PATTERN)) add("方案编号无效")
        for (initial in SPECIAL_INITIALS) {
            val key = initials[initial]
            if (key == null || key !in 'a'..'z') add("$initial 还没有按键")
            else if (PLAIN_INITIALS.any { plainKey(it) == key }) add("$initial 不能用 ${key.uppercaseChar()} 键：${key.uppercaseChar()} 本身是声母")
        }
        if (SPECIAL_INITIALS.mapNotNull { initials[it] }.toSet().size < SPECIAL_INITIALS.size) add("zh、ch、sh 需要三个不同的键")
        FINALS.filter { finals[it]?.let { key -> key in 'a'..'z' || key == ';' } != true }.takeIf { it.isNotEmpty() }
            ?.let { add("这些韵母还没有按键：${it.joinToString("、")}") }
        ZERO_SYLLABLES.filter { zero[it]?.matches(Regex("[a-z]{2}")) != true }.takeIf { it.isNotEmpty() }
            ?.let { add("这些零声母音节需要两个字母的编码：${it.joinToString("、")}") }
    }

    fun valid() = problems().isEmpty()

    /** 键位图：每个键上的翘舌声母和韵母。 */
    fun keyLabels(): Map<Char, Pair<String?, List<String>>> = (('a'..'z') + listOfNotNull(';'.takeIf { usesSemicolon })).associateWith { key ->
        SPECIAL_INITIALS.firstOrNull { initials[it] == key } to FINALS.filter { finals[it] == key }
    }

    /** 方案选择卡片上的示例编码。 */
    fun preview(): String = listOf("shuang", "pin").map { code(it) ?: "?" }.joinToString("'")

    /**
     * 拼写规则：先把零声母音节、韵母、翘舌声母换成占位符（带圈字母），最后统一换回字母，
     * 这样每条规则只匹配原始拼音，不会把前一条的结果再改一次。
     */
    fun algebra(): List<String> = buildList {
        add("erase/^xx$/")
        umlautInitials().takeIf { it.isNotEmpty() }?.let { add("derive/^([$it])u$/\$1v/") }
        for (syllable in ZERO_SYLLABLES) add("xform/^$syllable$/${zero.getValue(syllable).upperCircled()}/")
        for (final in FINALS) add("xform/^(zh|ch|sh|[$PLAIN_INITIALS])$final$/\$1${finals.getValue(final).upperCircled()}/")
        for (initial in SPECIAL_INITIALS) add("xform/^$initial/${initials.getValue(initial).upperCircled()}/")
        // 换了键的普通声母放在翘舌声母后面：zh 已经换成占位符，^z 只会碰到平舌的 z。
        for ((initial, key) in plainInitials.toSortedMap()) add("xform/^$initial/${key.upperCircled()}/")
        add(if (usesSemicolon) "xlit/$UPPER_CIRCLED$SEMICOLON_PLACEHOLDER/$LETTERS;/" else "xlit/$UPPER_CIRCLED/$LETTERS/")
    }

    /**
     * ju、qu、xu、yu 的 u 读 ü：除了按 u 的键，也能按 ü（v）的键打（首道、自然码 jv 出居），与 Rime 官方双拼方案和
     * 内置小鹤双拼的 derive/^([jqxy])u$/$1v/ 相同。ü 和 u 同键、或 j/q/x/y 加 ü 键已是别的音节的编码时不加，不多出同码。
     */
    private fun umlautInitials(): String {
        val key = finals["v"] ?: return ""
        if (key == finals["u"]) return ""
        val taken = SYLLABLES.mapNotNullTo(HashSet()) { code(it) }
        return "jqxy".filter { "$it$key" !in taken }
    }

    /**
     * 手动分词 '（Shift 键分词、逗号键分词）：双拼两键一字，' 只在单个键后面才有用。
     * a'、o'、e' 是这个零声母字本身（a've 出啊这），其他单个键加 ' 是这个键开头的字（v'vs 出这种，同全拼的简拼）。
     * 拼写里带着 '，只有真打了 ' 才对得上；不打 ' 的输入一个拼写也不多，选词不变。
     * 雾凇的双拼方案特意关着简拼（不打 ' 时 kjx 会被拆成 k'jx），所以只放在 ' 后面。
     * 加在本方案的拼写规则之后，作用在已经换好的双拼编码上；内置小鹤双拼在打包时加同样几条（tasks-chinese.gradle.kts）。
     */
    fun separatorRules(): List<String> =
        listOf("a", "o", "e").map { "derive/^${zero.getValue(it)}$/$it'/" } + "abbrev/^(.).+$/\$1'/"

    /**
     * 编码显示：按两个字母一组换回拼音（同码多音节时显示较常用的那个）；
     * 结果先写成带圈小写字母，避免被后面的规则再次匹配。
     */
    fun preeditFormat(): List<String> = buildList {
        // 编码里的键：字母，ing 在分号键上的方案还有分号。
        val keys = if (usesSemicolon) "[a-z;]" else "[a-z]"
        // 连续输入的字母按两个一组隔开，与 Rime 在音节间插入的分隔符一样处理。
        add("xform/($keys{2})(?=$keys)/\$1 /")
        for (syllable in ZERO_SYLLABLES) add("xform/(^|[ '])${zero.getValue(syllable)}(?=$|[ '])/\$1${syllable.lowerCircled()}/")
        val readings = LinkedHashMap<Pair<Char, Char>, String>()
        for (syllable in SYLLABLES) {
            if (syllable in zero) continue
            val code = code(syllable) ?: continue
            val initial = SPECIAL_INITIALS.firstOrNull { syllable.startsWith(it) } ?: syllable.take(1)
            readings.putIfAbsent(code[0] to code[1], syllable.substring(initial.length))
        }
        if (plainInitials.isEmpty()) readings.entries.groupBy({ it.key.second to it.value }, { it.key.first }).forEach { (keyAndFinal, firsts) ->
            val (key, final) = keyAndFinal
            add("xform/(^|[ '])([${firsts.sorted().joinToString("")}])$key(?=$|[ '])/\$1\$2${final.lowerCircled()}/")
        } else {
            // 一个键上有几个声母（乱序十七 H 键是 h 和 p）：两键编码整个换成较常用的那个音节，键上的字母不一定是声母。
            // 翘舌声母照旧留着键字母，由下面那条换成 zh/ch/sh。
            val syllables = LinkedHashMap<String, String>()
            for (syllable in SYLLABLES) if (syllable !in zero) code(syllable)?.let { syllables.putIfAbsent(it, syllable) }
            for ((pair, syllable) in syllables) {
                val special = SPECIAL_INITIALS.firstOrNull { syllable.startsWith(it) }
                val shown = if (special != null) pair[0] + syllable.substring(special.length).lowerCircled()
                    else syllable.lowerCircled()
                add("xform/(^|[ '])$pair(?=$|[ '])/\$1$shown/")
            }
        }
        // jv（ju 按 ü 键打）显示 ju。
        umlautInitials().takeIf { it.isNotEmpty() }?.let { firsts ->
            add("xform/(^|[ '])([$firsts])${finals.getValue("v")}(?=$|[ '])/\$1\$2${"u".lowerCircled()}/")
        }
        for (initial in SPECIAL_INITIALS) add("xform/(^|[ '])${initials.getValue(initial)}(?!$keys)/\$1${initial.lowerCircled()}/")
        add("xlit/$LOWER_CIRCLED/$LETTERS/")
        add("xform/(?<=[A-Z])\\s(?=[A-Z])//")
    }

    /**
     * 以已部署的小鹤双拼方案为底，换掉编号、名称、拼写规则、编码显示和中英混输词表；
     * 其余配置（词库、符号、纠错、候选策略）保持一致。
     */
    fun schema(base: String): String {
        require(valid())
        var text = base.replace("\r\n", "\n")
        val header = Regex("(?ms)^schema:\\n.*?(?=^\\S)").find(text) ?: error("小鹤双拼方案缺少 schema 段")
        val schemaBlock = header.value
            .replaceFirst(Regex("(?m)^  schema_id: .*$"), "  schema_id: $id\n  language: zh\n  input_scheme: double_pinyin")
            .replaceFirst(Regex("(?m)^  name: .*$"), Regex.escapeReplacement("  name: ${org.json.JSONObject.quote(name)}"))
            .replaceFirst(Regex("(?m)^  description: \\|\\n(?:    .*\\n)*"),
                if (ownLayout == null) "  description: |\n    NoIME 双拼方案（由键位表生成），词库、符号与按键排列和小鹤双拼相同。\n"
                else "  description: |\n    NoIME 双拼方案（由键位表生成），自带键盘；词库、符号和小鹤双拼相同。\n")
        check(schemaBlock.contains("  schema_id: $id\n")) { "小鹤双拼方案缺少 schema_id" }
        text = text.replaceRange(header.range, schemaBlock)
        text = replaceList(text, "speller", "algebra", algebra() + separatorRules())
        if (usesSemicolon) {
            // 分号只进字母表、不进 initials：没在打字时按分号仍是标点。
            val alphabet = Regex("(?m)^(  alphabet: )(\"?)([^\\s#\"]+)(\"?)").find(text) ?: error("小鹤双拼方案缺少 alphabet")
            if (';' !in alphabet.groupValues[3]) text = text.replaceRange(alphabet.range,
                alphabet.groupValues[1] + alphabet.groupValues[2] + alphabet.groupValues[3] + ";" + alphabet.groupValues[4])
        }
        text = replaceList(text, "translator", "preedit_format", preeditFormat())
        val prism = Regex("(?m)^  prism: double_pinyin_flypy\\b.*$")
        check(prism.containsMatchIn(text)) { "小鹤双拼方案缺少 prism" }
        text = text.replace(prism, "  prism: $id")
        text = text.replace("user_dict: en_dicts/cn_en_flypy", "user_dict: en_dicts/${cnEnName(id)}")
        // 12-04 起混合词表是带用户词典的编译词典（选过的记住，[cnEnDict]）：词典名和依赖都指向本方案的那份。
        text = text.replace(FLYPY_CN_EN_DICT, cnEnDictName(id))
        // 停一下后的纠错索引按本方案的键位另有一份（[pauseSchema]），依赖和 cyime_omission_schema 都指过去。
        text = text.replace(pauseId(FLYPY.id), pauseId(id))
        // uU 部件拆字的索引同样按本方案的键位另有一份（[radicalSchema]）。
        text = text.replace(radicalId(FLYPY.id), radicalId(id))
        // ing 在分号上的方案：uU 后面也认分号（拆字 晶 = 日日日 之外，京 = 亠口小 里的 jing 要打 j;）。
        if (usesSemicolon) text = text.replace("radical_lookup: \"^uU[a-z]+\$\"", "radical_lookup: \"^uU[a-z;]+\$\"")
        return "$GENERATED_MARK$id\n$text"
    }

    /**
     * uU 部件拆字的索引（#593，12-14）：部件读音按本方案的双拼编（暃 = 日 + 非，小鹤 uUrifw）。以前拆字只有部件拆字方案
     * 自己的全拼索引，双拼方案里 uU 后只认全拼。词典仍是 radical_pinyin；部件读音是 ri'fei 这样用 ' 连起来的一整串，
     * [BY_PART] 让引擎把拼写规则用在 ' 隔开的每个音节上，再拼成整串（jni/cyime_rime/algebra_by_part.cc）。
     * 不能把规则改写成作用在整串上：5.9 万个整串逐条试 66 条规则，电脑上每个方案也要约 4 秒；
     * 平板开着 6 个双拼方案，更新后在后台编译了 3 分多钟，编译期间键盘不能打字（12-14）。
     * 内置小鹤双拼打包时生成同样一份，用部件拆字方案自带的小鹤规则（tasks-chinese.gradle.kts）。
     */
    fun radicalSchema(): String {
        require(this == FLYPY || valid())
        val radical = radicalId(id)
        val alphabet = "zyxwvutsrqponmlkjihgfedcba" + if (usesSemicolon) ";" else ""
        return "$GENERATED_MARK$radical\nschema:\n  schema_id: $radical\n  name: 双拼部件拆字索引\n  version: '1'\n" +
            "translator:\n  dictionary: radical_pinyin\n  prism: $radical\n  enable_user_dict: false\n" +
            "speller:\n  alphabet: \"$alphabet\"\n  delimiter: \" '\"\n$BY_PART  algebra:\n" +
            algebra().joinToString("") { "    - \"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n" }
    }

    /**
     * 停一下后的纠错索引（11-16）：本方案每个两键编码再读成少打一个键、同一个键多按一下、两个键打反的样子，只在停顿后查，
     * 引擎按词模型的门槛决定给不给（candidate_policy.cc 的 cyime_pause_correction）。内置小鹤双拼打包时生成同样的一份
     * （tasks-chinese.gradle.kts）。带分号的编码（微软双拼的 ing）不派生，输入里有分号时停顿后也不查。
     */
    fun pauseSchema(): String {
        require(this == FLYPY || valid())
        val pause = pauseId(id)
        return "$GENERATED_MARK$pause\nschema:\n  schema_id: $pause\n  name: 双拼停顿纠错索引\n  version: '1'\n" +
            "translator:\n  dictionary: rime_ice\n  prism: $pause\n  enable_user_dict: false\n  enable_correction: true\n" +
            "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcba\n  delimiter: \" '\"\n  algebra:\n" +
            (algebra() + separatorRules() + PAUSE_RULES).joinToString("") {
                "    - \"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n"
            }
    }

    /**
     * 九键版本：每个音节的两个双拼键换成所在的数字键（如小鹤 zhong = vs → 87）。
     * 只用 Rime 的拼写运算和词库，不开九键拼音的整句解码与左侧拼音栏（它们按全拼计算）。
     * 词库、学习记录与 26 键双拼共用 rime_ice。
     */
    fun t9Schema(): String {
        require(this == FLYPY || valid())
        val t9 = t9Id(id)
        // ing 在分号上的方案（微软双拼）：分号和 L 同在 5 键上（键盘上分号紧挨着 L）。
        // 分词键（1）跟 26 键一样认单个键加 '（4' 是这个键开头的字）：以前没有这几条，单个数字后按分词，
        // 那一段一个拼写都对不上，候选只到分词前，后面打什么都不变，看着像卡死（11-18）。
        val algebra = algebra() + separatorRules() + t9Digits().map { (letters, digit) -> "derive/[$letters]/$digit/" }
        val laiLe = listOfNotNull(code("lai"), code("le")).takeIf { it.size == 2 }?.joinToString("")
            ?.takeIf { keys -> keys.all { it in 'a'..'z' } }
            ?.map { key -> t9Digits().first { key in it.first }.second }?.joinToString("")
        val particleChoice = laiLe?.let { "cyime_particle_shortcuts:\n  exact: [\"$it 来了\"]" }.orEmpty()
        return """
            |$GENERATED_MARK$t9
            |$particleChoice
            |schema:
            |  schema_id: $t9
            |  language: zh
            |  input_scheme: double_pinyin
            |  name: ${org.json.JSONObject.quote(name + "九键")}
            |  version: "1"
            |  description: |
            |    CyIME 双拼方案（由键位表生成）的九键版本：每个字按它的两个双拼键所在的数字键输入。
            |  dependencies:
            |    - cyime_t9_english
            |    - melt_eng
            |
            |switches:
            |  - name: ascii_mode
            |    reset: 0
            |    states: [ 中文, 西文 ]
            |  - name: full_shape
            |    states: [ 半角, 全角 ]
            |  - name: ascii_punct
            |    reset: 0
            |    states: [ 。，, ．， ]
            |  - name: traditionalization
            |    states: [ 简, 繁 ]
            |  - name: emoji
            |    reset: 0
            |    states: [ 无表情, 表情 ]
            |
            |engine:
            |  processors:
            |    - t9_processor
            |    - ascii_composer
            |    - recognizer
            |    - key_binder
            |    - speller
            |    - punctuator
            |    - selector
            |    - navigator
            |    - express_editor
            |  segmentors:
            |    - ascii_segmentor
            |    - matcher
            |    - abc_segmentor
            |    - punct_segmentor
            |    - fallback_segmentor
            |  translators:
            |    - punct_translator
            |    - script_translator
            |    - table_translator@melt_eng
            |    - t9_english_translator@t9_english
            |  filters:
            |    - cyime_candidate_policy
            |    - t9_filter
            |    - simplifier@cyime_emoji_all
            |    - simplifier@emoji
            |    - simplifier@cyime_symbols
            |    - simplifier@cyime_chemistry
            |    - simplifier@traditionalize
            |    - simplifier@traditionalize_user
            |    - uniquifier
            |
            |speller:
            |  alphabet: zyxwvutsrqponmlkjihgfedcba9876543210${if (usesSemicolon) ";" else ""}
            |  initials: zyxwvutsrqponmlkjihgfedcba9876543210
            |  delimiter: " '"
            |  algebra:
            |${algebra.joinToString("") { "    - \"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n" }}
            |translator:
            |  dictionary: rime_ice
            |  prism: $t9
            |  max_homophones: 32
            |  spelling_hints: 100
            |  always_show_comments: true
            |  comment_format: []
            |
            |t9:
            |  # 左侧拼音栏的读音由输入法按本方案的两个键算（NineKeyFuzzyReadings），引擎只负责点选后锁定；
            |  # 以前写 none，没开模糊音时双拼九键没有拼音栏，选不了读音（11-15）。候选上方按双拼两键一字显示拼音。
            |  left_panel_mode: pinyin
            |  double_pinyin: true
            |  isDisplayOriginalPreedit: false
            |
            |cyime:
            |  candidate_policy: true
            |
            |# 候选里的表情、符号名、化学式、繁体输出：和九键全拼（t9_pinyin.schema.yaml）同一组过滤器和表，
            |# 只换候选文字，不看编码，九键双拼照样生效（#1070：以前这里只有符号名，表情、繁体等设置在九键双拼上不起作用）。
            |emoji:
            |  option_name: emoji
            |  opencc_config: emoji.json
            |  inherit_comment: false
            |
            |cyime_emoji_all:
            |  option_name: cyime_emoji_all
            |  opencc_config: cyime_emoji_all.json
            |  inherit_comment: false
            |
            |cyime_symbols:
            |  option_name: cyime_symbol_names
            |  opencc_config: cyime_symbols.json
            |  inherit_comment: false
            |
            |cyime_chemistry:
            |  option_name: cyime_chemical_formulas
            |  opencc_config: cyime_chemistry.json
            |  inherit_comment: false
            |
            |traditionalize:
            |  option_name: traditionalization
            |  opencc_config: cyime_s2tw.json
            |  tips: none
            |  excluded_types: [user_table]
            |
            |traditionalize_user:
            |  option_name: traditionalization
            |  opencc_config: cyime_s2tw_user.json
            |  tips: none
            |  excluded_types: [simplified]
            |
            |punctuator:
            |  import_preset: default
            |
            |recognizer:
            |  patterns:
            |    punct: "^/([0-9]|10|[A-Za-z]*?)${'$'}"
            |
            |key_binder:
            |  bindings:
            |    - { when: has_menu, accept: 1, send: apostrophe }
            |
            |editor:
            |  bindings:
            |    space: confirm
            |
            |# 拂动直接送字母（school），点按送数字（724665）。字母只查完整单词，避免数字前缀触发英文补全。
            |# initial_quality 要在 0 和 1 之间：引擎里打全的字词是 1 加词频，现拼的句子是 0。和 26 键双拼一样，英文排在
            |# 打全的字词后面、现拼的句子前面（拂 dd 先出「带」，拂 this 仍先出 this）。以前照抄 26 键的 1.1，可这里的
            |# translator 没有 26 键那份 1.2，dd、so、do、he 都是英文首选（群友 2026-12-22）。
            |melt_eng:
            |  dictionary: melt_eng
            |  enable_completion: false
            |  enable_sentence: false
            |  enable_user_dict: false
            |  initial_quality: 0.9
            |  comment_format:
            |    - xform/.*//
            |
            |t9_english:
            |  dictionary: cyime_t9_english
            |  enable_completion: false
            |  enable_sentence: false
            |  enable_user_dict: true
            |  initial_quality: 0.2
            |  exact_quality: 1.01
            |  comment_format: []
            |  digit_suffixes: false
            |  completion_limit: 3
            |""".trimMargin()
    }

    /**
     * 14 键版本：以已部署的 14 键小鹤双拼方案为底，换上本方案的拼写规则。每个字两个键，每一位都可以是
     * 精确字母（侧滑选的字母）或合并键（点按，大写代表字母），与 14 键小鹤双拼相同；词库和学习记录共用 rime_ice。
     */
    fun k14Schema(base: String): String {
        require(valid())
        val k14 = k14Id(id)
        var text = base.replace("\r\n", "\n")
        val header = Regex("(?ms)^schema:\\n.*?(?=^\\S)").find(text) ?: error("14 键小鹤双拼方案缺少 schema 段")
        val schemaBlock = header.value
            .replaceFirst(Regex("(?m)^  schema_id: .*$"), "  schema_id: $k14")
            .replaceFirst(Regex("(?m)^  name: .*$"), Regex.escapeReplacement("  name: ${org.json.JSONObject.quote(name)}"))
            .replaceFirst(Regex("(?m)^  description: \\|\\n(?:    .*\\n)*"),
                "  description: |\n    NoIME 双拼方案（由键位表生成）的 14 键版本，词库和按键排列与 14 键小鹤双拼相同。\n")
        check(schemaBlock.contains("  schema_id: $k14\n")) { "14 键小鹤双拼方案缺少 schema_id" }
        text = text.replaceRange(header.range, schemaBlock)
        // 每个字的两位各自可以换成合并键；词库里的单个大写字母音节与合并键的大写编码同形，14 键用不到，先删掉。
        val merged = (0..1).flatMap { position -> K14_GROUPS.map { (letters, key) -> "derive/^(.{$position})[$letters](.*)$/\$1$key\$2/" } }
        text = replaceList(text, "speller", "algebra", listOf("erase/^[A-Z]$/") + algebra() + semicolonOnL() + merged)
        if (usesSemicolon) {
            // 14 键上微软双拼同时支持 L 键（derive/;/l/）与直接输入分号键（外接键盘/角标，#1259）。
            // 分号只进字母表、不进 initials（同 26 键）：方案没写 initials 时 librime 拿字母表当起码，没在打字时按分号就不出「；」。
            val alphabet = Regex("(?m)^  alphabet: ([^\\r\\n;#\\s]+)").find(text)?.groupValues?.get(1)
            if (alphabet != null && !Regex("(?m)^  initials:").containsMatchIn(text))
                text = text.replaceFirst(Regex("(?m)^(  alphabet: .*)$"), "$1\n  initials: $alphabet")
            text = text.replaceFirst(Regex("(?m)^(  alphabet: [^\\r\\n;#]*?)([ \\t]*(?:#.*)?)$"), "$1;$2")
        }
        val prism = Regex("(?m)^  prism: double_pinyin_flypy_14jian\\b.*$")
        check(prism.containsMatchIn(text)) { "14 键小鹤双拼方案缺少 prism" }
        text = text.replace(prism, "  prism: $k14")
        return "$GENERATED_MARK$k14\n$text"
    }

    /**
     * 自建合并键布局上的版本（如自己排的 20 键）：以本方案的 26 键配置 [base26] 为底，每个字的两位各自可以是
     * 精确字母（长按气泡选的字母）或合并键（点按送的代表字母，即键上第一个字母），和 14 键版本同一个做法。
     * 合并键的代表字母是小写，和精确字母同形，不能再套 26 键的编码显示（会把 we 键的 w 显示成另一个音节），
     * 屏上编码按首选读音换成本方案的双拼键（同 14 键）。临键纠错按 26 键位置算，合并键上不开。
     */
    fun layoutSchema(
        base26: String,
        layoutVariantId: String,
        layoutName: String,
        groups: List<String>,
        englishPrism: String? = null,
    ): String {
        require(this == FLYPY || valid())
        var text = base26.replace("\r\n", "\n").lineSequence().dropWhile { it.startsWith(GENERATED_MARK) }.joinToString("\n")
        val header = Regex("(?ms)^schema:\\n.*?(?=^\\S)").find(text) ?: error("双拼方案缺少 schema 段")
        val schemaBlock = header.value
            .replaceFirst(Regex("(?m)^  schema_id: .*$"), "  schema_id: $layoutVariantId")
            .replaceFirst(Regex("(?m)^  description: \\|\\n(?:    .*\\n)*"), Regex.escapeReplacement(
                "  description: |\n    NoIME 双拼方案（由键位表生成）在自建布局「$layoutName」上的版本，词库与 26 键双拼相同。\n"))
        check(schemaBlock.contains("  schema_id: $layoutVariantId\n")) { "双拼方案缺少 schema_id" }
        text = text.replaceRange(header.range, schemaBlock)
        // 原有规则一字不动，合并键的派生接在最后（作用在已经换好的双拼编码上）。
        val speller = Regex("(?ms)^speller:\\n.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\\z)").find(text) ?: error("双拼方案缺少 speller 段")
        val exact = MergedLetterSpelling(groups, MergedLetterSpelling.reservedKeys(speller.value))
        val merged = semicolonOnL() + exact.derives(0..1) + mergedDerives(groups)
        val algebra = Regex("(?m)^  algebra:[^\\n]*\\n(?:    [^\\n]*\\n)*").find(speller.value) ?: error("双拼方案缺少 algebra")
        val appended = speller.value.replaceRange(algebra.range, algebra.value + merged.joinToString("") { "    - \"$it\"\n" })
        text = text.replaceRange(speller.range, appended.replaceFirst("speller:",
            "speller:\n  cyime_exact_letters: \"${exact.aliases}\""))
        val translator = Regex("(?ms)^translator:\\n.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\\z)").find(text) ?: error("双拼方案缺少 translator 段")
        val prism = Regex("(?m)^  prism: \\S+.*$")
        check(prism.containsMatchIn(translator.value)) { "双拼方案缺少 prism" }
        val translatorBlock = translator.value
            .replace(Regex("(?m)^  (enable_correction|cyime_neighbor_correction|spelling_hints|always_show_comments):.*\\n"), "")
            .replace(Regex("(?m)^  preedit_format:[^\\n]*\\n(?:    [^\\n]*\\n)*"), "  preedit_format: []\n")
            .replaceFirst(prism, "  prism: $layoutVariantId\n  spelling_hints: 8\n  always_show_comments: true")
        text = text.replaceRange(translator.range, translatorBlock)
        // 停顿后的纠错和邻键纠错一样不开：合并键上一个键是几个字母，少一个键、两键打反的读法太多；
        // 但保留空哨兵 cyime_omission_schema: "" 并对齐合并键的 sentence_beam / learned_evidence_share，保证停顿整句重排照常执行（F3）。
        text = text.replace(Regex("(?m)^    - ${Regex.escape(PAUSE_PREFIX)}\\S+[ \\t]*\\n"), "")
            .replace(Regex("(?m)^cyime_pause_correction:[ \\t]*\\n(?:  .*\\n)*"), "")
            .replace(Regex("(?m)^  sentence_beam: \\d+$"), "  sentence_beam: 16")
            .replace(Regex("(?m)^  learned_evidence_share: [0-9.]+$"), "  learned_evidence_share: 0")
        // 自建合并键双拼同步改绑英文词拼写表（F8），避免 ok/hello/good 在合并键上打不出。
        if (!englishPrism.isNullOrEmpty()) {
            text = CustomKeyboardLayout.rewireLayoutEnglish(text, englishPrism)
        }
        text = CustomKeyboardLayout.refineOnly(text)
        return "$GENERATED_MARK$layoutVariantId\n$text"
    }

    /**
     * 14 键、自建合并键布局没有分号键：ing 在分号上的方案（微软双拼）把分号并到 L 键上（键盘上分号紧挨着 L），
     * 排在合并键派生前面，L 和别的字母合成一个键时一起跟过去。只加拼写，原来的分号拼写不动。
     */
    private fun semicolonOnL(): List<String> = if (usesSemicolon) listOf("derive/;/l/") else emptyList()

    /** 九键的字母分组；ing 在分号上的方案，分号和 L 同在 5 键。 */
    internal fun t9Digits(): List<Pair<String, Int>> =
        if (usesSemicolon) T9_DIGITS.map { (letters, digit) -> (if (digit == 5) "$letters;" else letters) to digit } else T9_DIGITS

    /** 换掉 [section] 段里 [key] 列表的全部条目（含其间的注释行）。 */
    private fun replaceList(text: String, section: String, key: String, items: List<String>): String {
        val block = Regex("(?ms)^$section:\\n.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\\z)").find(text) ?: error("小鹤双拼方案缺少 $section 段")
        val list = Regex("(?m)^  $key:[^\\n]*\\n(?:    [^\\n]*\\n)*").find(block.value) ?: error("小鹤双拼方案缺少 $key")
        val replaced = "  $key:\n" + items.joinToString("") { "    - \"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n" }
        return text.replaceRange(block.range, block.value.replaceRange(list.range, replaced))
    }

    /**
     * 中英混输词表（如 T恤、B站）：小鹤双拼的词表按字母原样、每个汉字或数字两键的规则拆开，
     * 换成本方案的编码。拆不开的行跳过。
     */
    fun cnEnTable(flypy: String): String = flypy.replace("\r\n", "\n").lines().mapNotNull { line ->
        if (line.startsWith("#@/db_name")) return@mapNotNull "#@/db_name\t${cnEnName(id)}.txt"
        if (line.startsWith("#") || '\t' !in line) return@mapNotNull line
        val (word, code) = line.split('\t', limit = 2)
        convertCnEnCode(word, code)?.let { "$word\t$it" }
    }.joinToString("\n")

    /**
     * 小鹤双拼的混合词词典（打包时生成的 cyime_cn_en_flypy.dict.yaml：词、小鹤码、权重）转成本方案的一份，
     * 词典名 [cnEnDictName]；本方案的键位编不出的词丢掉（同 [cnEnTable]）。
     */
    fun cnEnDict(flypyDict: String): String {
        var body = false
        return flypyDict.replace("\r\n", "\n").lines().mapNotNull { line ->
            if (!body) {
                if (line == "...") body = true
                return@mapNotNull if (line.startsWith("name: ")) "name: ${cnEnDictName(id)}" else line
            }
            val fields = line.split('\t')
            if (fields.size < 2) return@mapNotNull line.takeIf { it.isBlank() || it.startsWith("#") }
            val converted = convertCnEnCode(fields[0], fields[1]) ?: return@mapNotNull null
            (listOf(fields[0], converted) + fields.drop(2)).joinToString("\t")
        }.joinToString("\n")
    }

    /** 混合词词典的编译依赖方案（不是输入方式），同打包时的 cyime_cn_en_flypy.schema.yaml。 */
    fun cnEnDictSchema(): String = cnEnDictName(id).let { name ->
        "# NoIME 双拼方案生成：$name\n" +
            "schema:\n  schema_id: $name\n  name: 双拼中英混合词依赖\n  version: \"1\"\n" +
            "engine:\n  processors: [speller, selector, express_editor]\n  segmentors: [abc_segmentor]\n" +
            "  translators: [table_translator]\n" +
            "speller:\n  alphabet: \"zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA\"\n  algebra: []\n" +
            "translator:\n  dictionary: $name\n  enable_completion: true\n  enable_sentence: false\n"
    }

    /** 一个混合词的小鹤码换成本方案的码：字母照抄，汉字的两键按小鹤解成音节再按本方案编；编不出时 null。 */
    private fun convertCnEnCode(word: String, code: String): String? {
        val converted = StringBuilder()
        var i = 0
        for (c in word) {
            when {
                c in 'a'..'z' || c in 'A'..'Z' -> {
                    if (i >= code.length || !code[i].equals(c, ignoreCase = true)) return null
                    converted.append(code[i]); i++
                }
                c in "·.-" -> if (i < code.length && code[i] == c) { converted.append(c); i++ }
                else -> {
                    val pair = code.substring(i, minOf(i + 2, code.length))
                    val syllable = FLYPY_DECODE[pair.lowercase()] ?: return null
                    val encoded = code(syllable) ?: return null
                    converted.append(if (pair[0].isUpperCase()) encoded.replaceFirstChar(Char::uppercaseChar) else encoded)
                    i += 2
                }
            }
        }
        return if (i != code.length) null else converted.toString()
    }

    companion object {
        const val GENERATED_MARK = "# NoIME 双拼方案生成："
        const val SHOUDAO_ID = "double_pinyin_shoudao"
        const val CUSTOM_PREFIX = "custom_shuangpin_"
        const val ZIRANMA_ID = "double_pinyin_ziranma"
        const val ZNABC_ID = "double_pinyin_znabc"
        const val JIAJIA_ID = "double_pinyin_jiajia"
        /** 不用 Rime 的 double_pinyin_mspy，免得和导入的同名方案冲突。 */
        const val MICROSOFT_ID = "double_pinyin_microsoft"
        /** 乱序十七：17 键乱序双拼，自带 17 键键盘（xime.yaml qwerty_lxsq17）。不用 lxsq17，免得和群里流传的导入方案同名。 */
        const val LXSQ17_ID = "double_pinyin_lxsq17"
        private val ID_PATTERN = Regex("$SHOUDAO_ID|$ZIRANMA_ID|$ZNABC_ID|$JIAJIA_ID|$MICROSOFT_ID|$LXSQ17_ID|${CUSTOM_PREFIX}[a-f0-9]{32}")
        val SPECIAL_INITIALS = listOf("zh", "ch", "sh")
        const val PLAIN_INITIALS = "bpmfdtnlgkhjqxrzcsyw"
        /** 按词库拼写列出的韵母；jue 的 ue 与 lüe 的 ve、ju 的 u 与 lü 的 v 分开设置。 */
        val FINALS = listOf("a", "o", "e", "i", "u", "v", "ai", "ei", "ui", "ao", "ou", "iu", "ie", "ue", "ve",
            "an", "en", "in", "un", "ang", "eng", "ing", "ong", "ia", "ua", "uo", "iao", "ian", "uan", "iang", "uang",
            "iong", "uai")
        val ZERO_SYLLABLES = listOf("a", "o", "e", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "er")
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"
        private val UPPER_CIRCLED = String(CharArray(26) { (0x24B6 + it).toChar() })
        private val LOWER_CIRCLED = String(CharArray(26) { (0x24D0 + it).toChar() })
        /** 分号的占位符（带圈字母只有 26 个）。 */
        private const val SEMICOLON_PLACEHOLDER = '\u24EA'
        private fun Char.upperCircled() = if (this == ';') SEMICOLON_PLACEHOLDER else UPPER_CIRCLED[this - 'a']
        private fun String.upperCircled() = map { it.upperCircled() }.joinToString("")
        private fun String.lowerCircled() = map { LOWER_CIRCLED[it - 'a'] }.joinToString("")
        fun cnEnName(id: String) = "cn_en_$id"
        /** 打包时生成的小鹤双拼混合词词典（带用户词典，选过的记住；12-04 以前是只读的 en_dicts/cn_en_flypy）。 */
        const val FLYPY_CN_EN_DICT = "cyime_cn_en_flypy"
        /** 各方案混合词词典名的前缀；这些是编译依赖，不是输入方式（CyimeInputDefaults.isDependency）。 */
        const val CN_EN_DICT_PREFIX = "cyime_cn_en_"
        fun cnEnDictName(id: String) = CN_EN_DICT_PREFIX + id
        /** 停一下后的纠错索引（[pauseSchema]）：每个 26 键双拼方案一个，名字是这个前缀加方案 id。不是输入方式。 */
        const val PAUSE_PREFIX = "cyime_pause_"
        fun pauseId(id: String) = PAUSE_PREFIX + id
        /** uU 部件拆字的索引（[radicalSchema]）：每个 26 键双拼方案一个，名字是这个前缀加方案 id。不是输入方式。 */
        const val RADICAL_PREFIX = "cyime_radical_"
        fun radicalId(id: String) = RADICAL_PREFIX + id

        /** speller 里的一行：拼写规则按 ' 隔开的单个音节算。只有 CyIME 的引擎认得。 */
        private const val BY_PART = "  cyime_algebra_by_part: \"'\"\n"
        /** 两键编码的另外五种读法：只留第一键、只留第二键、第一键多按一下、第二键多按一下、两键打反。 */
        private val PAUSE_RULES = listOf("\$1", "\$2", "\$1\$1\$2", "\$1\$2\$2", "\$2\$1").map { "fuzz/^([a-z])([a-z])\$/$it/" }
        const val T9_SUFFIX = "_t9"
        fun t9Id(id: String) = id + T9_SUFFIX
        /** 14 键版本，与 14 键小鹤双拼 double_pinyin_flypy_14jian 同样的后缀。 */
        const val K14_SUFFIX = "_14jian"
        fun k14Id(id: String) = id + K14_SUFFIX
        /** 合并键的派生：双拼两键编码里每一位，组里后面的字母都能用组里第一个字母（点按送的那个）代替。 */
        internal fun mergedDerives(groups: List<String>, positions: IntRange = 0..1): List<String> = positions.flatMap { position ->
            groups.filter { it.length > 1 }.map { group -> "derive/^(.{$position})[${group.drop(1)}](.*)$/\$1${group[0]}\$2/" }
        }

        /**
         * 引用原方案和它的 .custom.yaml，使用独立 prism；保留原词库、用户词典、辅助码及编码类型。
         * 双拼的后两位可能是直接辅助码（dv+y）；万象等还可以在方案内部切换到最长六位的全拼。
         *
         * [exactSwipe] 关（默认，见 [DoublePinyinSchemes.importedExactSwipe]）：只用一条 xlit 把合并键的字母都换成键上第一个字母，
         * 点按、左右滑都当「这个键上的任一字母」，拼写数量不增加。开：每一位都能混用点按和滑动精确字母，
         * 拼写按位数翻倍。12-08 群友万象 Pro 配 14 键：144 条派生规则，拼写索引 7.8 MB → 61 MB，
         * 只改一行补丁的部署 3 秒 → 89 秒（云端 x86；手机上是十分钟），1.16.8 起一直这样。
         */
        fun importedLayoutSchema(baseId: String, baseName: String, variantId: String, layoutName: String,
            groups: List<String>, semicolon: Boolean, reservedKeys: String = "",
            scheme: InputScheme = InputScheme.DOUBLE_PINYIN, exactSwipe: Boolean = true): String {
            val name = "\"" + baseName.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            val exact = MergedLetterSpelling(groups, reservedKeys)
            val positions = if (scheme == InputScheme.DOUBLE_PINYIN) 0..3 else 0..5
            val derives = (if (semicolon) listOf("derive/;/l/") else emptyList()) +
                if (exactSwipe) exact.derives(positions) + mergedDerives(groups, positions) else listOfNotNull(mergedCollapse(groups))
            return buildString {
                append("$GENERATED_MARK$variantId\n")
                append("schema:\n  schema_id: $variantId\n  name: $name\n  language: zh\n  input_scheme: ${scheme.id}\n")
                append("  description: |\n    导入方案在自建布局「${layoutName.replace('\n', ' ')}」上的版本（由 NoIME 生成），词库与原方案相同。\n")
                append("__include: $baseId.schema:/\n")
                append("__patch:\n")
                append("  - schema/schema_id: $variantId\n")
                append("    schema/name: $name\n")
                append("    translator/prism: $variantId\n")
                // 原方案要是 CyIME 自己那份改名来的，带着按每键一个字母编的纠错索引，合并键上不能用（见 CustomKeyboardLayout.refineOnly）。
                if (groups.any { it.length > 1 }) append("    cyime_omission_schema: \"\"\n    cyime_edit_schema: \"\"\n")
                if (scheme == InputScheme.DOUBLE_PINYIN) {
                    append("    translator/enable_correction: false\n")
                    append("    translator/preedit_format: []\n")
                }
                // 没有这一项时原生层把左滑当普通字母送（rime_jni.cc processMarkedKey），不查精确码。
                if (exactSwipe) append("    speller/cyime_exact_letters: \"${exact.aliases}\"\n")
                if (derives.isNotEmpty()) {
                    append("    speller/algebra/+:\n")
                    derives.forEach { append("      - \"$it\"\n") }
                }
            }
        }

        /** 合并键只点按时的一条规则：每个键上后面的字母都换成第一个字母（点按送的那个）；没有合并键时为 null。 */
        internal fun mergedCollapse(groups: List<String>): String? {
            val merged = groups.filter { it.length > 1 && it.all { c -> c in 'a'..'z' } }
            if (merged.isEmpty()) return null
            return "xlit/" + merged.joinToString("") { it.drop(1) } + "/" +
                merged.joinToString("") { it.take(1).repeat(it.length - 1) } + "/"
        }

        /** 用户可以新建布局，也可以直接在内置字母排列上合并按键，保存后沿用它的布局 ID。 */
        fun layoutVariantId(id: String, layoutId: String) = "${id}_$layoutId"
        private val LAYOUT_VARIANT by lazy {
            val presets = BuiltinLetterLayouts.ids.joinToString("|") { Regex.escape(it) }
            Regex("(.+)_(custom_pinyin_[a-f0-9]{32}|$presets)")
        }
        /** 拆出 (双拼方案 id, 布局 id)；不是布局版本的 id 为 null。 */
        fun splitLayoutVariant(id: String): Pair<String, String>? =
            LAYOUT_VARIANT.matchEntire(id)?.let { it.groupValues[1] to it.groupValues[2] }
        /** 14 键的合并键（与 xime.yaml qwerty_14 和 14 键小鹤双拼的拼写运算相同）：点按送大写代表字母，l、m 单独一键。 */
        private val K14_GROUPS = listOf("qw" to 'Q', "er" to 'E', "ty" to 'T', "ui" to 'U', "op" to 'O', "as" to 'A',
            "df" to 'D', "gh" to 'G', "jk" to 'J', "zx" to 'Z', "cv" to 'C', "bn" to 'B')
        /** 九键的字母分组，与中文九键 t9_pinyin 的拼写运算相同。 */
        private val T9_DIGITS = listOf("abc" to 2, "def" to 3, "ghi" to 4, "jkl" to 5, "mno" to 6, "pqrs" to 7,
            "tuv" to 8, "wxyz" to 9)

        /** 词库里的音节，按常用程度排列（雾凇拼音 8105 字表的字频合计）。 */
        val SYLLABLES: List<String> = (
        "de shi yi ji wo ta you zai zhi ren li zhe ge zi zhei qi xiang wei di da dao lai jiu zhong shang qing " +
        "shen jian ye xiao ma huo guo na hui shuo mei jing xi he er wu sheng dan yao yu hai fang jin xia en si " +
        "shou hou qu eng jie hao ba yan xing fu kan jia zuo hua dui ran tian yuan dei bu zhang xie chang cheng " +
        "xian fa qian bei zhu zheng ming a lian jiao gong bian an liang chu dian yin ru ci wen xin wang dong tou " +
        "shu bi zhen tong gan duo ying hu wan mian fan ju hen ke guan yang jiang kai ban xue yong jue bao cai le " +
        "feng ting ling fen bai lao suo dang dai fei nan xu bing gao nian gu o mo la shan zhao mu liu ding shai " +
        "zui tai cong shui lu ti que chi quan nv san ya zhan zou rang sui ben gei hang du tu deng huan yue shao " +
        "man guang su ai kou zen han kong luo chen qiang gen chuan zu yun kuai qin gai wai tiao lin lei tan ping " +
        "mi huang gui zao qie se ni e bie zhou chao duan cha hong zong gang qiu long ri xiu zhuan geng bo ku " +
        "zhuang sha biao che meng chong pai tao dou xiong she hei xuan song ze po gou pa rong pi nei men diao " +
        "pian bang suan mao tuo mang te tui kuang hun leng xun wa pao qiao jun mai lan guai shuang lun nao lv min " +
        "can chan ruo lang shei chuang ceng cao pu cuo chou lou pin pang cun pei ha chun dun nu liao nai zhuo " +
        "zhun pan piao nong tang peng re luan tie miao tuan lie shun zan heng cang ce zha juan mou niang kao zhui " +
        "ning qun sun niu ken ao kang reng gua rou sai nin ka huai cui kui shuai fo ou die fou chui lve teng kun " +
        "rao sao cu rui kuo sang mie zun kuan bin gun nuo zhai zeng ruan sa sou sen niao kua zang qiong chai diu " +
        "ne ca za nie pen tun beng shua zei zhua nuan ga zuan jiong run ang cou weng keng cuan pie seng nang nen " +
        "neng yo chuai zhuai chuo nve miu shuan cen pou qia tei me lo cei dia ei nou kei lia den chua biang fiao " +
        "rua"
            ).split(' ')

        val FLYPY = DoublePinyinScheme("double_pinyin_flypy", "小鹤双拼", mapOf("zh" to 'v', "ch" to 'i', "sh" to 'u'),
            mapOf("a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'v', "ai" to 'd', "ei" to 'w',
                "ui" to 'v', "ao" to 'c', "ou" to 'z', "iu" to 'q', "ie" to 'p', "ue" to 't', "ve" to 't', "an" to 'j',
                "en" to 'f', "in" to 'b', "un" to 'y', "ang" to 'h', "eng" to 'g', "ing" to 'k', "ong" to 's', "ia" to 'x',
                "ua" to 'x', "uo" to 'o', "iao" to 'n', "ian" to 'm', "uan" to 'r', "iang" to 'l', "uang" to 'l',
                "iong" to 's', "uai" to 'k'),
            mapOf("a" to "aa", "o" to "oo", "e" to "ee", "ai" to "ai", "ei" to "ei", "ao" to "ao", "ou" to "ou",
                "an" to "an", "en" to "en", "ang" to "ah", "eng" to "eg", "er" to "er"))

        /** 首道双拼：zh→V、ch→I、sh→E，零声母 12 组独立双键（口诀：美尊红票样，娃向团；恳求来年，搜到风怪）。 */
        val SHOUDAO = DoublePinyinScheme(SHOUDAO_ID, "首道双拼", mapOf("zh" to 'v', "ch" to 'i', "sh" to 'e'),
            mapOf("a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'v', "ai" to 'l', "ei" to 'm',
                "ui" to 'v', "ao" to 'd', "ou" to 's', "iu" to 'q', "ie" to 'r', "ue" to 'l', "ve" to 'b', "an" to 'j',
                "en" to 'k', "in" to 'c', "un" to 'z', "ang" to 'y', "eng" to 'f', "ing" to 'g', "ong" to 'h', "ia" to 'k',
                "ua" to 'w', "uo" to 'o', "iao" to 'p', "ian" to 'n', "uan" to 't', "iang" to 'x', "uang" to 'x',
                "iong" to 'h', "uai" to 'g'),
            mapOf("a" to "aa", "o" to "oo", "e" to "ue", "ai" to "ai", "ei" to "ui", "ao" to "ao", "ou" to "ou",
                "an" to "an", "en" to "en", "ang" to "ay", "eng" to "uf", "er" to "er"))

        /** 自然码：zh→V、ch→I、sh→U；零声母取首字母加韵母键（ang→AH、eng→EG），a、o、e 双写。 */
        val ZIRANMA = DoublePinyinScheme(ZIRANMA_ID, "自然码", mapOf("zh" to 'v', "ch" to 'i', "sh" to 'u'),
            mapOf("a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'v', "ai" to 'l', "ei" to 'z',
                "ui" to 'v', "ao" to 'k', "ou" to 'b', "iu" to 'q', "ie" to 'x', "ue" to 't', "ve" to 't', "an" to 'j',
                "en" to 'f', "in" to 'n', "un" to 'p', "ang" to 'h', "eng" to 'g', "ing" to 'y', "ong" to 's', "ia" to 'w',
                "ua" to 'w', "uo" to 'o', "iao" to 'c', "ian" to 'm', "uan" to 'r', "iang" to 'd', "uang" to 'd',
                "iong" to 's', "uai" to 'y'),
            mapOf("a" to "aa", "o" to "oo", "e" to "ee", "ai" to "ai", "ei" to "ei", "ao" to "ao", "ou" to "ou",
                "an" to "an", "en" to "en", "ang" to "ah", "eng" to "eg", "er" to "er"))

        /** 智能ABC双拼：zh→A、ch→E、sh→V；零声母一律以 O 开头再加韵母键（ai→OL、er→OR）。 */
        val ZNABC = DoublePinyinScheme(ZNABC_ID, "智能ABC双拼", mapOf("zh" to 'a', "ch" to 'e', "sh" to 'v'),
            mapOf("a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'v', "ai" to 'l', "ei" to 'q',
                "ui" to 'm', "ao" to 'k', "ou" to 'b', "iu" to 'r', "ie" to 'x', "ue" to 'm', "ve" to 'm', "an" to 'j',
                "en" to 'f', "in" to 'c', "un" to 'n', "ang" to 'h', "eng" to 'g', "ing" to 'y', "ong" to 's', "ia" to 'd',
                "ua" to 'd', "uo" to 'o', "iao" to 'z', "ian" to 'w', "uan" to 'p', "iang" to 't', "uang" to 't',
                "iong" to 's', "uai" to 'c'),
            mapOf("a" to "oa", "o" to "oo", "e" to "oe", "ai" to "ol", "ei" to "oq", "ao" to "ok", "ou" to "ob",
                "an" to "oj", "en" to "of", "ang" to "oh", "eng" to "og", "er" to "or"))

        /** 拼音加加：zh→V、ch→U、sh→I；零声母 a、e 开头的双写首字母再加韵母键（ai→AS、er→EQ），o、ou 打 OO、OP。 */
        val JIAJIA = DoublePinyinScheme(JIAJIA_ID, "拼音加加", mapOf("zh" to 'v', "ch" to 'u', "sh" to 'i'),
            mapOf("a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'v', "ai" to 's', "ei" to 'w',
                "ui" to 'v', "ao" to 'd', "ou" to 'p', "iu" to 'n', "ie" to 'm', "ue" to 'x', "ve" to 'x', "an" to 'f',
                "en" to 'r', "in" to 'l', "un" to 'z', "ang" to 'g', "eng" to 't', "ing" to 'q', "ong" to 'y', "ia" to 'b',
                "ua" to 'b', "uo" to 'o', "iao" to 'k', "ian" to 'j', "uan" to 'c', "iang" to 'h', "uang" to 'h',
                "iong" to 'y', "uai" to 'x'),
            mapOf("a" to "aa", "o" to "oo", "e" to "ee", "ai" to "as", "ei" to "ew", "ao" to "ad", "ou" to "op",
                "an" to "af", "en" to "er", "ang" to "ag", "eng" to "et", "er" to "eq"))

        /** 微软双拼：zh→V、ch→I、sh→U，ing 在分号键；零声母以 O 开头再加韵母键（爱 OL、而 OR），与 Windows 自带的微软拼音一致。 */
        val MICROSOFT = DoublePinyinScheme(MICROSOFT_ID, "微软双拼", mapOf("zh" to 'v', "ch" to 'i', "sh" to 'u'),
            mapOf("a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'y', "ai" to 'l', "ei" to 'z',
                "ui" to 'v', "ao" to 'k', "ou" to 'b', "iu" to 'q', "ie" to 'x', "ue" to 't', "ve" to 't', "an" to 'j',
                "en" to 'f', "in" to 'n', "un" to 'p', "ang" to 'h', "eng" to 'g', "ing" to ';', "ong" to 's', "ia" to 'w',
                "ua" to 'w', "uo" to 'o', "iao" to 'c', "ian" to 'm', "uan" to 'r', "iang" to 'd', "uang" to 'd',
                "iong" to 's', "uai" to 'y'),
            mapOf("a" to "oa", "o" to "oo", "e" to "oe", "ai" to "ol", "ei" to "oz", "ao" to "ok", "ou" to "ob",
                "an" to "oj", "en" to "of", "ang" to "oh", "eng" to "og", "er" to "or"))

        val BUILTINS = listOf(FLYPY, SHOUDAO, ZIRANMA, ZNABC, JIAJIA, MICROSOFT)

        /**
         * 乱序十七（17 键乱序双拼，群友 11-22 整理的键位）：3 排 6/6/5 共 17 个键，每个键只出一个字母，
         * 声母和韵母都换了位置，零声母一律先按 Q 再按韵母键。按 lxsq17 v4.2 的拼写规则逐条对过。
         *   第一排 H(h p) S(sh en in) Z(zh ang iao) B(ao iong) X(o ü uai uan) M(s ie uo)
         *   第二排 L(ai ue) D(u) Y(eng ing) W(z e) J(k i) N(r an)
         *   第三排 C(ch ui iang) Q(零声母 ian uang) G(ei un) F(c iu ou) T(ong er)
         */
        val LXSQ17 = DoublePinyinScheme(LXSQ17_ID, "乱序十七", mapOf("zh" to 'z', "ch" to 'c', "sh" to 's'),
            mapOf("a" to 'h', "o" to 'x', "e" to 'w', "i" to 'j', "u" to 'd', "v" to 'x', "ai" to 'l', "ei" to 'g',
                "ui" to 'c', "ao" to 'b', "ou" to 'f', "iu" to 'f', "ie" to 'm', "ue" to 'l', "ve" to 'l', "an" to 'n',
                "en" to 's', "in" to 's', "un" to 'g', "ang" to 'z', "eng" to 'y', "ing" to 'y', "ong" to 't', "ia" to 'h',
                "ua" to 'h', "uo" to 'm', "iao" to 'z', "ian" to 'q', "uan" to 'x', "iang" to 'c', "uang" to 'q',
                "iong" to 'b', "uai" to 'x'),
            mapOf("a" to "qh", "o" to "qx", "e" to "qw", "ai" to "ql", "ei" to "qg", "ao" to "qb", "ou" to "qf",
                "an" to "qn", "en" to "qs", "ang" to "qz", "eng" to "qy", "er" to "qt"),
            plainInitials = mapOf('p' to 'h', 'k' to 'j', 'r' to 'n', 'z' to 'w', 'c' to 'f', 's' to 'm'),
            ownLayout = "qwerty_lxsq17")

        /**
         * 自带键盘的内置双拼（乱序十七）：和 [BUILTINS] 一样随应用生成、在双拼方案页列出，但不算进默认补进方案栏的
         * 那几种（[CyimeInputDefaults.doublePinyin]），也不在设置向导里问，用的人自己在双拼方案页打开。
         */
        val OWN_LAYOUT_BUILTINS = listOf(LXSQ17)
        val ALL_BUILTINS = BUILTINS + OWN_LAYOUT_BUILTINS

        /** 小鹤双拼编码 → 音节；lo 与 luo 同码时取 luo。 */
        private val FLYPY_DECODE: Map<String, String> = HashMap<String, String>().apply {
            for (syllable in SYLLABLES.sortedBy { it.length }) FLYPY.code(syllable)?.let { put(it, syllable) }
        }

        fun fresh(from: DoublePinyinScheme, name: String) = from.copy(
            id = CUSTOM_PREFIX + java.util.UUID.randomUUID().toString().replace("-", ""), name = name)
    }
}
