package com.kingzcheung.xime.settings

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlScalar
import com.kingzcheung.xime.rime.flypySyllable
import org.junit.Assert.*
import org.junit.Test

class DoublePinyinSchemeTest {
    /** Rime 拼写运算里用到的三种规则，按顺序作用在一个字符串上（与 librime 的 xform/xlit/erase 同义）。 */
    private fun apply(rules: List<String>, input: String): String {
        var text = input
        for (rule in rules) {
            val parts = rule.split('/')
            when (parts[0]) {
                "erase" -> if (Regex(parts[1]).matches(text)) return ""
                "xform" -> text = Regex(parts[1]).replace(text, parts[2])
                "xlit" -> text = text.map { c -> parts[1].indexOf(c).let { if (it >= 0) parts[2][it] else c } }.joinToString("")
                else -> fail(rule)
            }
        }
        return text
    }

    /** 自定义方案的例子：小鹤双拼把 sh 改到 E 键。 */
    private val custom = DoublePinyinScheme.fresh(DoublePinyinScheme.FLYPY, "我的双拼").let {
        it.copy(initials = it.initials + ("sh" to 'e'))
    }

    /** 键位表上的编码；ju、qu、xu、yu 另外也能按 ü 的键打（首道 jv 出居），ü 和 u 同键时只有一个。 */
    private fun codes(scheme: DoublePinyinScheme, syllable: String): Set<String> {
        val code = scheme.code(syllable)!!
        val umlaut = scheme.finals.getValue("v")
        return if (syllable.matches(Regex("[jqxy]u")) && umlaut != scheme.finals["u"]) setOf(code, "${syllable[0]}$umlaut") else setOf(code)
    }

    @Test fun flypyTableMatchesTheShippedFlypyRules() {
        for (syllable in DoublePinyinScheme.SYLLABLES)
            assertEquals(syllable, flypySyllable(syllable), DoublePinyinScheme.FLYPY.code(syllable))
    }

    @Test fun shoudaoFollowsItsKeyMap() {
        val s = DoublePinyinScheme.SHOUDAO
        assertEquals(emptyList<String>(), s.problems())
        // 紫框：zh→V、ch→I、sh→E；零声母 12 组独立双键。
        assertEquals(listOf("vi", "ii", "ei"), listOf("zhi", "chi", "shi").map { s.code(it) })
        assertEquals(listOf("aa", "ai", "an", "ay", "ao", "ue", "ui", "en", "uf", "er", "oo", "ou"),
            listOf("a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng", "er", "o", "ou").map { s.code(it) })
        // 口诀字所在的键：美尊红票样，娃（ua）向团；恳求来年，搜到风怪。
        assertEquals(listOf("mm", "zz", "hh", "pp", "yy", "hw", "xx", "tt", "kk", "qq", "ll", "nn", "ss", "dd", "ff", "gg"),
            listOf("mei", "zun", "hong", "piao", "yang", "hua", "xiang", "tuan", "ken", "qiu", "lai", "nian", "sou", "dao", "feng", "guai")
                .map { s.code(it) })
        // ue（jue）在 L，üe（lüe）在 B，ü 和 ui 在 V。
        assertEquals(listOf("jl", "lb", "lv", "dv", "ju", "xh", "ex"),
            listOf("jue", "lve", "lv", "dui", "ju", "xiong", "shuang").map { s.code(it) })
        assertEquals(mapOf("dk" to listOf("dia", "den"), "lo" to listOf("luo", "lo")), s.collisions())
        assertEquals("ex'pc", s.preview())
    }

    @Test fun shoudaoPreeditAndMixedEnglish() {
        val s = DoublePinyinScheme.SHOUDAO
        val rules = s.preeditFormat()
        assertEquals("zhong guo", apply(rules, "vhgo"))
        assertEquals("eng e ang ei er", apply(rules, "ufueayuier"))
        assertEquals("lve jue", apply(rules, "lbjl"))
        assertEquals("zhong sh", apply(rules, "vhe"))
        val table = s.cnEnTable("#@/db_name\tcn_en_flypy.txt\nX光\tXgl\nB站\tbvj\n4S店\tsiSdm\n").lines()
        assertEquals(listOf("#@/db_name\tcn_en_double_pinyin_shoudao.txt", "X光\tXgx", "B站\tbvj", "4S店\tsiSdn"), table.take(4))
    }

    @Test fun algebraTurnsEverySyllableIntoItsCode() {
        for (scheme in DoublePinyinScheme.BUILTINS + custom) {
            val rules = scheme.algebra()
            for (syllable in DoublePinyinScheme.SYLLABLES) assertEquals(syllable, codes(scheme, syllable), spellings(rules, syllable))
        }
    }

    /**
     * 反馈 11-09：首道双拼 ü 在 V 上，jv 打不出居。ju、qu、xu、yu 的 u 读 ü，也能按 ü 的键打，与 Rime 官方双拼方案和
     * 内置小鹤双拼相同；lü、nü 和 lu、nu 不受影响，屏上编码显示 ju。
     */
    @Test fun juCanAlsoBeTypedOnTheUmlautKey() {
        val s = DoublePinyinScheme.SHOUDAO
        val rules = s.algebra()
        for (syllable in listOf("ju", "qu", "xu", "yu")) assertEquals(setOf(syllable, "${syllable[0]}v"), spellings(rules, syllable))
        for (syllable in listOf("lv", "nv", "lu", "nu", "jue", "juan", "jun", "dui")) assertEquals(syllable, setOf(s.code(syllable)), spellings(rules, syllable))
        assertEquals("ju qu xu yu lv dui", apply(s.preeditFormat(), "jvqvxvyvlvdv"))
        assertEquals("ju", apply(s.preeditFormat(), "ju"))
        // 自然码、智能ABC、拼音加加同样是 jv；微软双拼 ü 在 Y 上，是 jy。
        for (scheme in listOf(DoublePinyinScheme.ZIRANMA, DoublePinyinScheme.ZNABC, DoublePinyinScheme.JIAJIA))
            assertEquals(scheme.name, setOf("ju", "jv"), spellings(scheme.algebra(), "ju"))
        assertEquals(setOf("ju", "jy"), spellings(DoublePinyinScheme.MICROSOFT.algebra(), "ju"))
        assertEquals("ju xu", apply(DoublePinyinScheme.MICROSOFT.preeditFormat(), "jyxy"))
        // 自定义方案：ü 和 u 同键不多派生；j/q/x 加 ü 键已是别的字（ü 放到 ia 的 X 上，jx 是加）时只给 y 加。
        assertEquals(setOf("ju"), spellings(custom.copy(finals = custom.finals + ("v" to 'u')).algebra(), "ju"))
        val onX = custom.copy(finals = custom.finals + ("v" to 'x'))
        assertEquals(setOf("ju"), spellings(onX.algebra(), "ju"))
        assertEquals(setOf("yu", "yx"), spellings(onX.algebra(), "yu"))
        assertEquals("jia yu", apply(onX.preeditFormat(), "jxyx"))
    }

    @Test fun preeditShowsPinyin() {
        val rules = custom.preeditFormat()
        assertEquals("zhong guo", apply(rules, "vsgo"))
        assertEquals("zhong guo", apply(rules, "vs go"))
        assertEquals("shuang'pin", apply(rules, "el'pb"))
        assertEquals("eng e ang ei", apply(rules, "egeeahei"))
        assertEquals("lve jue", apply(rules, "ltjt"))
        // 最后一个只打了声母键时显示声母。
        assertEquals("zhong sh", apply(rules, "vse"))
        assertEquals("Txu", apply(rules, "Txu"))
    }

    @Test fun invalidKeysAreReported() {
        assertTrue(custom.valid())
        assertFalse(custom.copy(initials = custom.initials + ("zh" to 'b')).valid())
        assertFalse(custom.copy(initials = custom.initials + ("zh" to 'i')).valid())
        assertFalse(custom.copy(finals = custom.finals - "iang").valid())
        assertFalse(custom.copy(zero = custom.zero + ("ang" to "a")).valid())
        assertFalse(custom.copy(name = " ").valid())
        assertFalse(custom.copy(id = "double_pinyin_flypy").valid())
    }

    @Test fun schemaReplacesOnlyTheEncoding() {
        val base = """
            # Rime schema
            schema:
              schema_id: double_pinyin_flypy
              name: 小鹤双拼
              version: "1"
              author:
                - Dvel
              description: |
                雾凇拼音 - 小鹤双拼
              dependencies:
                - melt_eng

            translator:
              dictionary: rime_ice
              prism: double_pinyin_flypy    # 注释
              preedit_format:               # 注释
                - xform/(^|[ '])aa/${'$'}1a/
                - xform/(\w)g/${'$'}1eng/
              # dictionary_exclude: []

            cn_en:
              user_dict: en_dicts/cn_en_flypy

            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
              algebra:
                - erase/^xx${'$'}/
                - xform/iu${'$'}/Ⓠ/
                # - abbrev/^(.).+${'$'}/${'$'}1/
            """.trimIndent() + "\n"
        val text = custom.schema(base)
        assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + custom.id + "\n"))
        assertTrue(text.contains("  schema_id: ${custom.id}\n  language: zh\n  input_scheme: double_pinyin\n"))
        assertTrue(text.contains("  name: \"我的双拼\"\n"))
        assertTrue(text.contains("  author:\n    - Dvel\n"))
        assertTrue(text.contains("  prism: ${custom.id}\n"))
        assertTrue(text.contains("  user_dict: en_dicts/cn_en_${custom.id}\n"))
        assertTrue(text.contains("  dictionary: rime_ice\n"))
        assertTrue(text.contains("  # dictionary_exclude: []\n"))
        assertFalse(text.contains("xform/iu${'$'}/Ⓠ/") || text.contains("# - abbrev") || text.contains("(\\w)g"))
        val algebra = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
        assertEquals(custom.algebra().size + custom.separatorRules().size, algebra.size)
        assertEquals("    - \"abbrev/^(.).+${'$'}/${'$'}1'/\"", algebra.last())
        assertEquals("    - \"xform/(?<=[A-Z])\\\\s(?=[A-Z])//\"", text.substringAfter("  preedit_format:\n")
            .lines().takeWhile { it.startsWith("    - ") }.last())
    }

    /** 停一下后的纠错索引：本方案的拼写规则后面，每个两键编码再读成少一个键、同一个键多按一下、两个键打反。 */
    @Test fun pauseSchemaSpellsEachCodeWithOneSlip() {
        for (scheme in DoublePinyinScheme.BUILTINS + custom) {
            val id = DoublePinyinScheme.pauseId(scheme.id)
            assertEquals("cyime_pause_" + scheme.id, id)
            val text = scheme.pauseSchema()
            assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + id + "\n"))
            assertTrue(text.contains("  schema_id: $id\n"))
            assertTrue(text.contains("  dictionary: rime_ice\n  prism: $id\n  enable_user_dict: false\n  enable_correction: true\n"))
            val rules = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
                .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
            assertEquals(scheme.algebra() + scheme.separatorRules(), rules.dropLast(5))
            val slips = rules.takeLast(5).map { it.split('/') }
            assertTrue(slips.all { it[0] == "fuzz" })
            val code = scheme.code("zhong")!!
            assertEquals(setOf("${code[0]}", "${code[1]}", "${code[0]}${code[0]}${code[1]}", "${code[0]}${code[1]}${code[1]}", "${code[1]}${code[0]}"),
                slips.map { Regex(it[1]).replace(code, it[2]) }.toSet())
            // 三个键的拼写（已经是多按一下的）和带分号的编码不再派生。
            assertTrue(slips.none { Regex(it[1]).containsMatchIn("${code}s") || Regex(it[1]).containsMatchIn("y;") })
        }
    }

    /**
     * uU 拆字索引（#593）：部件读音 ri'zhong'ju 这样一整串，引擎按 cyime_algebra_by_part 把规则用在每个音节上再拼起来，
     * 所以规则就是本方案自己的，每个音节换成两键编码（同在本方案里打这几个字）。规则不能写成作用在整串上的：
     * 5.9 万个整串逐条试，电脑上每个方案也要约 4 秒（12-14）。拼接本身见 jni/cyime_rime/test/algebra_by_part_test.cc。
     */
    @Test fun radicalSchemaSpellsEachComponentWithTheSchemeKeys() {
        for (scheme in DoublePinyinScheme.ALL_BUILTINS + custom) {
            val id = DoublePinyinScheme.radicalId(scheme.id)
            assertEquals("cyime_radical_" + scheme.id, id)
            val text = scheme.radicalSchema()
            assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + id + "\n"))
            assertTrue(text.contains("  dictionary: radical_pinyin\n  prism: $id\n  enable_user_dict: false\n"))
            assertEquals(scheme.usesSemicolon, text.contains("  alphabet: \"zyxwvutsrqponmlkjihgfedcba;\"\n"))
            assertTrue(text.contains("\n  cyime_algebra_by_part: \"'\"\n  algebra:\n"))
            val rules = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
                .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
            assertEquals(scheme.algebra(), rules)
        }
    }

    /** 生成的双拼方案把依赖和索引名换成自己的那一份；自建布局（合并键）上不开停顿纠错。 */
    @Test fun pauseCorrectionFollowsTheSchemeAndStaysOffMergedKeys() {
        val base = """
            schema:
              schema_id: double_pinyin_flypy
              name: 小鹤双拼
              description: |
                雾凇拼音 - 小鹤双拼
              dependencies:
                - cyime_pause_double_pinyin_flypy
                - melt_eng

            translator:
              dictionary: rime_ice
              prism: double_pinyin_flypy
              preedit_format:
                - xform/(\w)g/${'$'}1eng/

            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
              algebra:
                - erase/^xx${'$'}/

            cyime_omission_schema: cyime_pause_double_pinyin_flypy

            cyime_pause_correction:
              margin: 3.0
              max_keys: 24
            """.trimIndent() + "\n"
        val pause = DoublePinyinScheme.pauseId(custom.id)
        val text = custom.schema(base)
        assertTrue(text.contains("  dependencies:\n    - $pause\n    - melt_eng\n"))
        assertTrue(text.contains("\ncyime_omission_schema: $pause\n"))
        assertTrue(text.contains("\ncyime_pause_correction:\n  margin: 3.0\n  max_keys: 24\n"))
        assertFalse(text.contains(DoublePinyinScheme.pauseId(DoublePinyinScheme.FLYPY.id)))
        val layout = DoublePinyinScheme.layoutVariantId(custom.id, "custom_pinyin_" + "2".repeat(32))
        val merged = custom.layoutSchema(text, layout, "二十键", listOf("q", "we", "r"))
        assertFalse(merged.contains(DoublePinyinScheme.PAUSE_PREFIX) ||
            merged.contains("cyime_pause_correction") || merged.contains("max_keys"))
        // 不补查，停一下照样整理整句：补查方案是空名（12-25）。
        assertEquals(1, Regex("(?m)^cyime_omission_schema: \"\"$").findAll(merged).count())
        assertTrue(merged.contains("  dependencies:\n    - melt_eng\n"))
    }

    /** 带 derive 的拼写运算：derive（和 abbrev/fuzz）保留原拼写并加上改写后的拼写；没匹配上的不算新拼写。 */
    private fun spellings(rules: List<String>, input: String): Set<String> = rules.fold(setOf(input)) { set, rule ->
        val parts = rule.split('/')
        if (parts[0] == "derive" || parts[0] == "abbrev" || parts[0] == "fuzz")
            set + set.filter { Regex(parts[1]).containsMatchIn(it) }.map { Regex(parts[1]).replace(it, parts[2]) }
        else set.map { apply(listOf(rule), it) }.filter { it.isNotEmpty() }.toSet()
    }

    /** 模糊音（[SpellingPatches.Fuzzy]）写在双拼拼写规则前面：先按读音派生，再换成本方案的双拼编码。 */
    @Test fun fuzzyPinyinReachesEveryDoublePinyinScheme() {
        for (scheme in DoublePinyinScheme.BUILTINS + custom) {
            fun typed(fuzzy: SpellingPatches.Fuzzy, syllable: String) = spellings(fuzzy.rules + scheme.algebra(), syllable)
            fun code(syllable: String) = scheme.code(syllable)!!
            assertTrue(scheme.id, code("xin") in typed(SpellingPatches.Fuzzy.IN, "xing"))
            assertTrue(scheme.id, code("xing") in typed(SpellingPatches.Fuzzy.IN, "xin"))
            assertTrue(scheme.id, code("yin") in typed(SpellingPatches.Fuzzy.IN, "ying"))
            assertTrue(scheme.id, code("zi") in typed(SpellingPatches.Fuzzy.Z, "zhi"))
            assertTrue(scheme.id, code("shi") in typed(SpellingPatches.Fuzzy.S, "si"))
            assertTrue(scheme.id, code("lan") in typed(SpellingPatches.Fuzzy.NL, "nan"))
            assertTrue(scheme.id, code("fan") in typed(SpellingPatches.Fuzzy.AN, "fang"))
            assertFalse(scheme.id, code("xian") in typed(SpellingPatches.Fuzzy.AN, "xiang"))
            // 用户 10-31：小鹤 bkgr（bing guan）要出宾馆（bin guan）；en/eng 两个方向同样。
            assertTrue(scheme.id, code("bing") in typed(SpellingPatches.Fuzzy.IN, "bin"))
            assertTrue(scheme.id, code("chen") in typed(SpellingPatches.Fuzzy.EN, "cheng"))
            assertTrue(scheme.id, code("cheng") in typed(SpellingPatches.Fuzzy.EN, "chen"))
            // 不开模糊音：每个音节只有自己的编码。
            assertEquals(scheme.id, setOf(code("xing")), spellings(scheme.algebra(), "xing"))
            // 11 组全开：每个音节派生出的拼写仍然都是两键编码，不多出没换成双拼的长拼写。
            val all = SpellingPatches.Fuzzy.entries.flatMap { it.rules } + scheme.algebra()
            for (syllable in DoublePinyinScheme.SYLLABLES) {
                val odd = spellings(all, syllable).filterNot { it.matches(Regex("[a-z;]{2}")) }
                assertTrue("${scheme.id} $syllable $odd", odd.isEmpty())
            }
        }
    }

    /** 随应用内置的 26 键小鹤双拼（雾凇 double_pinyin_flypy.schema.yaml）的拼写规则原文，不是由键位表生成的那份。 */
    private val shippedFlypy = """
        erase/^xx$/
        derive/^([jqxy])u$/$1v/
        derive/^([aoe])([ioun])$/$1$1$2/
        xform/^([aoe])(ng)?$/$1$1$2/
        xform/iu$/Ⓠ/
        xform/(.)ei$/$1Ⓦ/
        xform/uan$/Ⓡ/
        xform/[uv]e$/Ⓣ/
        xform/un$/Ⓨ/
        xform/^sh/Ⓤ/
        xform/^ch/Ⓘ/
        xform/^zh/Ⓥ/
        xform/uo$/Ⓞ/
        xform/ie$/Ⓟ/
        xform/(.)i?ong$/$1Ⓢ/
        xform/ing$|uai$/Ⓚ/
        xform/(.)ai$/$1Ⓓ/
        xform/(.)en$/$1Ⓕ/
        xform/(.)eng$/$1Ⓖ/
        xform/[iu]ang$/Ⓛ/
        xform/(.)ang$/$1Ⓗ/
        xform/ian$/Ⓜ/
        xform/(.)an$/$1Ⓙ/
        xform/(.)ou$/$1Ⓩ/
        xform/[iu]a$/Ⓧ/
        xform/iao$/Ⓝ/
        xform/(.)ao$/$1Ⓒ/
        xform/ui$/Ⓥ/
        xform/in$/Ⓑ/
        xlit/ⓆⓌⓇⓉⓎⓊⒾⓄⓅⓈⒹⒻⒼⒽⒿⓀⓁⓏⓍⒸⓋⒷⓃⓂ/qwrtyuiopsdfghjklzxcvbnm/
    """.trimIndent().lines()

    /** 用户 10-31：小鹤双拼打 bkgr 出不来宾馆。打开 in/ing 模糊音（并打开「模糊音也用于双拼」）后，宾 bin 也能按 bk 打。 */
    @Test fun shippedFlypyTypesBinguanAsBkgrWithInIngFuzzy() {
        assertEquals(setOf("bb"), spellings(shippedFlypy, "bin"))
        assertEquals(setOf("gr"), spellings(shippedFlypy, "guan"))
        assertEquals(setOf("bb", "bk"), spellings(SpellingPatches.Fuzzy.IN.rules + shippedFlypy, "bin"))
        // 11 组全开时同样，每个音节仍然只派生出两键编码。
        val all = SpellingPatches.Fuzzy.entries.flatMap { it.rules } + shippedFlypy
        assertTrue("bk" in spellings(all, "bin") && "gr" in spellings(all, "guan"))
        assertTrue(DoublePinyinScheme.FLYPY.code("cheng") in spellings(all, "chen"))
        for (syllable in DoublePinyinScheme.SYLLABLES) {
            val odd = spellings(all, syllable).filterNot { it.matches(Regex("[a-z]{2}")) }
            assertTrue("$syllable $odd", odd.isEmpty())
        }
        // 键位表上的编码内置规则都能打（内置的另外多出 jv、ew 这类写法）。
        for (syllable in DoublePinyinScheme.SYLLABLES)
            assertTrue(syllable, DoublePinyinScheme.FLYPY.code(syllable) in spellings(shippedFlypy, syllable))
    }

    /**
     * 反馈 10-31（1.15.24）：双拼开了 Shift 键分词，a've 出的是 ave 不是啊这。双拼两键一字，单个键加 ' 以前没有拼写对得上。
     * a' o' e' 是零声母字本身，其他单键加 ' 是这个键开头的字；不打 ' 时每个音节仍只有自己的两键编码。
     */
    @Test fun separatorAfterOneKeyTypesThatSyllable() {
        val schemes = DoublePinyinScheme.BUILTINS + custom
        for (scheme in schemes) {
            val rules = scheme.algebra() + scheme.separatorRules()
            assertTrue(scheme.id, "a'" in spellings(rules, "a") && "e'" in spellings(rules, "e") && "o'" in spellings(rules, "o"))
            for (syllable in DoublePinyinScheme.SYLLABLES) {
                val code = scheme.code(syllable)!!
                val typed = spellings(rules, syllable)
                assertEquals("${scheme.id} $syllable", codes(scheme, syllable), typed.filterNot { '\'' in it }.toSet())
                assertTrue("${scheme.id} $syllable $typed", "${code[0]}'" in typed)
            }
        }
        val flypy = DoublePinyinScheme.FLYPY
        assertEquals(listOf("derive/^aa$/a'/", "derive/^oo$/o'/", "derive/^ee$/e'/", "abbrev/^(.).+$/${'$'}1'/"), flypy.separatorRules())
        assertEquals(setOf("aa", "a'"), spellings(shippedFlypy + flypy.separatorRules(), "a"))
        assertEquals(setOf("ve", "v'"), spellings(shippedFlypy + flypy.separatorRules(), "zhe"))
        assertEquals("derive/^oa$/a'/", DoublePinyinScheme.MICROSOFT.separatorRules().first())
        // 内置小鹤双拼在打包时加同样几条（雾凇原文的规则不在 DoublePinyinScheme 里）。
        val gradle = java.io.File("build-logic/tasks-chinese.gradle.kts").readText().replace("\\${'$'}", "${'$'}")
        for (rule in flypy.separatorRules()) assertTrue(rule, gradle.contains("\"$rule\""))
    }

    @Test fun t9VersionTypesEachSyllableOnTwoDigitKeys() {
        // 微软双拼 ing 的分号和 L 同在 5 键。
        val digits = mapOf("abc" to '2', "def" to '3', "ghi" to '4', "jkl;" to '5', "mno" to '6', "pqrs" to '7', "tuv" to '8', "wxyz" to '9')
        fun t9(code: String) = code.map { c -> digits.entries.first { c in it.key }.value }.joinToString("")
        for (scheme in DoublePinyinScheme.BUILTINS + custom) {
            val id = DoublePinyinScheme.t9Id(scheme.id)
            val text = scheme.t9Schema()
            // 点选拼音栏的读音会把双拼键送进输入，微软双拼的 x; 也要认。
            assertEquals(scheme.id, scheme.usesSemicolon, text.contains("  alphabet: zyxwvutsrqponmlkjihgfedcba9876543210;\n"))
            val laiLe = t9(scheme.code("lai")!! + scheme.code("le")!!)
            assertTrue("来了 follows this scheme's own two-key codes", "exact: [\"$laiLe 来了\"]" in text)
            assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + id + "\n"))
            assertTrue(text.contains("  schema_id: $id\n  language: zh\n  input_scheme: double_pinyin\n"))
            assertTrue(text.contains("  prism: $id\n"))
            assertTrue(text.contains("  left_panel_mode: pinyin\n  double_pinyin: true\n  isDisplayOriginalPreedit: false\n"))
            assertTrue(text.contains("    - t9_processor\n") && text.contains("    - t9_filter\n"))
            assertFalse(text.contains("joint_decoder") || text.contains("cylm"))
            val rules = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
                .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
            assertEquals(scheme.algebra().size + scheme.separatorRules().size + 8, rules.size)
            for (syllable in DoublePinyinScheme.SYLLABLES) {
                val code = scheme.code(syllable)!!
                val result = spellings(rules, syllable)
                assertTrue("$syllable $result", code in result && t9(code) in result)
                // 分词键后的单个数字是这个键开头的字（4' 出好、吃），不按分词时拼写一个不多。
                assertTrue("$syllable $result", t9(code.take(1)) + "'" in result)
                assertTrue("$syllable $result", result.filterNot { it.endsWith("'") }.all { it.length == 2 })
            }
        }
        assertEquals("87", t9(DoublePinyinScheme.FLYPY.code("zhong")!!))
        assertEquals("95", t9(DoublePinyinScheme.MICROSOFT.code("xing")!!))
        assertEquals("小鹤双拼九键", DoublePinyinScheme.FLYPY.t9Schema().substringAfter("  name: \"").substringBefore('"'))
    }

    @Test fun t9FlickLettersAndTappedDigitsUseTheirOwnEnglishDictionaries() {
        // school 和 724665 是同一个词的两种输入。数字词典不能反查拂动送来的原始字母。
        fun YamlMap.list(key: String) = get<YamlList>(key)!!.items.map { (it as YamlScalar).content }
        for (scheme in DoublePinyinScheme.BUILTINS + custom) {
            val root = Yaml.default.parseToYamlNode(scheme.t9Schema()) as YamlMap
            val dependencies = root.get<YamlMap>("schema")!!.list("dependencies")
            val engine = root.get<YamlMap>("engine")!!
            val translators = engine.list("translators")
            assertTrue(scheme.id, dependencies.containsAll(listOf("melt_eng", "cyime_t9_english")))
            assertTrue(scheme.id, "table_translator@melt_eng" in translators)
            // 细胞词库通过 @before last 插在数字英文词库前面。
            assertEquals("t9_english_translator@t9_english", translators.last())
            assertTrue("cyime_candidate_policy" in engine.list("filters"))
            val letters = root.get<YamlMap>("melt_eng")!!
            assertEquals("melt_eng", letters.get<YamlScalar>("dictionary")!!.content)
            assertEquals("false", letters.get<YamlScalar>("enable_completion")!!.content)
            assertEquals("false", letters.get<YamlScalar>("enable_sentence")!!.content)
            // 拂动打全的中文字词（1 加词频）在英文前面，英文在现拼的句子（0）前面：dd 是「带」，不是 D&D。
            val full = 1 + (root.get<YamlMap>("translator")!!.get<YamlScalar>("initial_quality")?.content?.toDouble() ?: 0.0)
            assertTrue(scheme.id, letters.get<YamlScalar>("initial_quality")!!.content.toDouble().let { it > 0 && it < full })
            val digits = root.get<YamlMap>("t9_english")!!
            assertEquals("cyime_t9_english", digits.get<YamlScalar>("dictionary")!!.content)
            assertEquals("true", digits.get<YamlScalar>("enable_user_dict")!!.content)
        }
    }

    @Test fun mixedEnglishTableFollowsTheScheme() {
        val flypy = "# Rime table\n#@/db_name\tcn_en_flypy.txt\n# 此行之后不能写注释\nX光\tXgl\n4S店\tsiSdm\nJ.K.罗琳\tJKlolb\n上网\tuhwh\n坏\tz\n"
        val table = custom.cnEnTable(flypy).lines()
        assertEquals("#@/db_name\tcn_en_${custom.id}.txt", table[1])
        assertEquals(listOf("X光\tXgl", "4S店\tsiSdm", "J.K.罗琳\tJKlolb", "上网\tehwh"), table.drop(3).take(4))
        // 拆不开的行（编码与汉字数对不上）跳过。
        assertFalse(table.any { it.startsWith("坏") })
        assertEquals(8, table.size)
    }

    /**
     * 12-04（B站：小鹤打过的混合词下次不记得，uu远程 打不出）：双拼混合词表换成带用户词典的编译词典，
     * 生成的方案各转一份 cyime_cn_en_<方案>，权重照抄，方案文件的词典名和依赖跟着换。
     */
    @Test fun mixedWordDictionaryFollowsTheSchemeAndLearns() {
        val flypy = "# Generated\n---\nname: cyime_cn_en_flypy\nversion: \"1\"\nsort: by_weight\n...\n" +
            "UU远程\tUUyrig\t5000\nUU远程\tuuyrig\t5000\nB站\tbvj\t2788\n坏\tz\t1\n"
        val dict = DoublePinyinScheme.SHOUDAO.cnEnDict(flypy).lines()
        assertTrue(dict.contains("name: cyime_cn_en_double_pinyin_shoudao"))
        assertTrue(dict.contains("B站\tbvj\t2788"))
        assertTrue(dict.any { it.startsWith("UU远程\tUU") && it.endsWith("\t5000") })
        assertTrue(dict.any { it.startsWith("UU远程\tuu") && it.endsWith("\t5000") })
        assertFalse(dict.any { it.startsWith("坏") })
        assertEquals("cyime_cn_en_${custom.id}", DoublePinyinScheme.cnEnDictName(custom.id))
        assertTrue(CyimeInputDefaults.isDependency(DoublePinyinScheme.cnEnDictName(custom.id)))
        assertTrue(CyimeInputDefaults.isDependency(DoublePinyinScheme.FLYPY_CN_EN_DICT))
        assertFalse(CyimeInputDefaults.isDependency("double_pinyin_flypy"))
        val schema = custom.cnEnDictSchema()
        assertTrue(schema.contains("  schema_id: cyime_cn_en_${custom.id}\n"))
        assertTrue(schema.contains("  dictionary: cyime_cn_en_${custom.id}\n"))
        val base = "schema:\n  schema_id: double_pinyin_flypy\n  name: 小鹤双拼\n  dependencies:\n" +
            "    - cyime_pause_double_pinyin_flypy\n    - cyime_cn_en_flypy\n" +
            "translator:\n  dictionary: rime_ice\n  prism: double_pinyin_flypy\n  preedit_format:\n    - xform/a/a/\n" +
            "cn_en:\n  dictionary: cyime_cn_en_flypy\n  enable_user_dict: true\n" +
            "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcba\n  algebra:\n    - erase/^xx$/\n"
        val text = custom.schema(base)
        assertTrue(text.contains("    - cyime_cn_en_${custom.id}\n"))
        assertTrue(text.contains("  dictionary: cyime_cn_en_${custom.id}\n  enable_user_dict: true\n"))
        assertFalse(text.contains("cyime_cn_en_flypy"))
    }

    /** Rime 官方 rime-double-pinyin 的拼写运算（自然码 double_pinyin、智能ABC double_pinyin_abc、拼音加加 double_pinyin_pyjj）。 */
    private val upstream = mapOf(
        DoublePinyinScheme.ZIRANMA to """
            erase/^xx$/
            derive/^([jqxy])u$/$1v/
            derive/^([aoe])([ioun])$/$1$1$2/
            xform/^([aoe])(ng)?$/$1$1$2/
            xform/iu$/Q/
            xform/[iu]a$/W/
            xform/[uv]an$/R/
            xform/[uv]e$/T/
            xform/ing$|uai$/Y/
            xform/^sh/U/
            xform/^ch/I/
            xform/^zh/V/
            xform/uo$/O/
            xform/[uv]n$/P/
            xform/i?ong$/S/
            xform/[iu]ang$/D/
            xform/(.)en$/$1F/
            xform/(.)eng$/$1G/
            xform/(.)ang$/$1H/
            xform/ian$/M/
            xform/(.)an$/$1J/
            xform/iao$/C/
            xform/(.)ao$/$1K/
            xform/(.)ai$/$1L/
            xform/(.)ei$/$1Z/
            xform/ie$/X/
            xform/ui$/V/
            xform/(.)ou$/$1B/
            xform/in$/N/
            xlit/QWRTYUIOPSDFGHMJCKLZXVBN/qwrtyuiopsdfghmjcklzxvbn/
        """,
        DoublePinyinScheme.ZNABC to """
            erase/^xx$/
            derive/^([jqxy])u$/$1v/
            xform/^zh/A/
            xform/^ch/E/
            xform/^sh/V/
            xform/^([aoe].*)$/O$1/
            xform/ei$/Q/
            xform/ian$/W/
            xform/er$|iu$/R/
            xform/[iu]ang$/T/
            xform/ing$/Y/
            xform/uo$/O/
            xform/uan$/P/
            xform/i?ong$/S/
            xform/[iu]a$/D/
            xform/en$/F/
            xform/eng$/G/
            xform/ang$/H/
            xform/an$/J/
            xform/iao$/Z/
            xform/ao$/K/
            xform/in$|uai$/C/
            xform/ai$/L/
            xform/ie$/X/
            xform/ou$/B/
            xform/un$/N/
            xform/[uv]e$|ui$/M/
            xlit/QWERTYOPASDFGHJKLZXCVBNM/qwertyopasdfghjklzxcvbnm/
        """,
        DoublePinyinScheme.JIAJIA to """
            erase/^xx$/
            derive/^([jqxy])u$/$1v/
            derive/^([aoe].*)$/o$1/
            xform/^([ae])(.*)$/$1$1$2/
            xform/iu$/N/
            xform/[iu]a$/B/
            xform/er$|ing$/Q/
            xform/[uv]an$/C/
            xform/[uv]e$|uai$/X/
            xform/^sh/I/
            xform/^ch/U/
            xform/^zh/V/
            xform/uo$/O/
            xform/[uv]n$/Z/
            xform/i?ong$/Y/
            xform/[iu]ang$/H/
            xform/(.)en$/$1R/
            xform/(.)eng$/$1T/
            xform/(.)ang$/$1G/
            xform/ian$/J/
            xform/(.)an$/$1F/
            xform/iao$/K/
            xform/(.)ao$/$1D/
            xform/(.)ai$/$1S/
            xform/(.)ei$/$1W/
            xform/ie$/M/
            xform/ui$/V/
            xform/(.)ou$/$1P/
            xform/in$/L/
            xlit/QWRTYUIOPSDFGHMJCKLZXVBN/qwrtyuiopsdfghmjcklzxvbn/
        """,
        DoublePinyinScheme.MICROSOFT to """
            erase/^xx$/
            derive/^([jqxy])u$/$1v/
            derive/^([aoe].*)$/o$1/
            xform/^([ae])(.*)$/$1$1$2/
            xform/iu$/Q/
            xform/[iu]a$/W/
            xform/er$|[uv]an$/R/
            xform/[uv]e$/T/
            xform/v$|uai$/Y/
            xform/^sh/U/
            xform/^ch/I/
            xform/^zh/V/
            xform/uo$/O/
            xform/[uv]n$/P/
            xform/i?ong$/S/
            xform/[iu]ang$/D/
            xform/(.)en$/$1F/
            xform/(.)eng$/$1G/
            xform/(.)ang$/$1H/
            xform/ian$/M/
            xform/(.)an$/$1J/
            xform/iao$/C/
            xform/(.)ao$/$1K/
            xform/(.)ai$/$1L/
            xform/(.)ei$/$1Z/
            xform/ie$/X/
            xform/ui$/V/
            derive/T$/V/
            xform/(.)ou$/$1B/
            xform/in$/N/
            xform/ing$/;/
            xlit/QWRTYUIOPSDFGHMJCKLZXVBN/qwrtyuiopsdfghmjcklzxvbn/
        """,
    ).mapValues { (_, rules) -> rules.trimIndent().lines().filter { it.isNotBlank() } }

    @Test fun builtinsTypeWhatTheOfficialRimeSchemesType() {
        for ((scheme, rules) in upstream) {
            assertEquals(scheme.name, emptyList<String>(), scheme.problems())
            for (syllable in DoublePinyinScheme.SYLLABLES) {
                val official = spellings(rules, syllable)
                assertTrue("${scheme.name} $syllable ${scheme.code(syllable)} $official", scheme.code(syllable) in official)
            }
            // 官方方案的 ju 也能按 ü 的键打（自然码 jv、微软 jy），生成的同样。
            for (syllable in listOf("ju", "qu", "xu", "yu"))
                assertEquals("${scheme.name} $syllable", spellings(rules, syllable), spellings(scheme.algebra(), syllable))
        }
        val z = DoublePinyinScheme.ZIRANMA
        assertEquals(listOf("vs", "ih", "ud", "sr", "jp", "ly", "xy", "lz", "lv", "lt"),
            listOf("zhong", "chang", "shuang", "suan", "jun", "ling", "xing", "lei", "lv", "lve").map { z.code(it) })
        assertEquals("ud'pn", z.preview())
        assertEquals(listOf("oa", "ol", "or"), listOf("a", "ai", "er").map { DoublePinyinScheme.ZNABC.code(it) })
        assertEquals(listOf("as", "eq", "op"), listOf("ai", "er", "ou").map { DoublePinyinScheme.JIAJIA.code(it) })
        val m = DoublePinyinScheme.MICROSOFT
        assertTrue(m.usesSemicolon)
        assertFalse(DoublePinyinScheme.BUILTINS.filter { it != m }.any { it.usesSemicolon })
        assertEquals(listOf("l;", "x;", "ud", "vs", "ly", "lt", "iy", "ol", "or", "ob"),
            listOf("ling", "xing", "shuang", "zhong", "lv", "lve", "chuai", "ai", "er", "ou").map { m.code(it) })
        assertEquals("ud'pn", m.preview())
        assertEquals(setOf("ing"), m.keyLabels().getValue(';').second.toSet())
    }

    @Test fun microsoftPreeditAndSchemaTakeTheSemicolon() {
        val m = DoublePinyinScheme.MICROSOFT
        val rules = m.preeditFormat()
        assertEquals("ling xing", apply(rules, "l;x;"))
        assertEquals("shuang'pin", apply(rules, "ud'pn"))
        assertEquals("ai er ou", apply(rules, "ol or ob"))
        assertEquals("zhong sh", apply(rules, "vsu"))
        // 分号进字母表（引号里的也认），不进 initials；其他方案的字母表不变。
        val base = "schema:\n  schema_id: double_pinyin_flypy\n  name: 小鹤双拼\n  description: |\n    x\n" +
            "translator:\n  prism: double_pinyin_flypy\n  preedit_format:\n    - xform/a/b/\n" +
            "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA`  # 注释\n" +
            "  initials: zyxwvutsrqponmlkjihgfedcba\n  algebra:\n    - erase/^xx$/\n"
        val text = m.schema(base)
        assertTrue(text.contains("  alphabet: zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA`;  # 注释\n"))
        assertTrue(text.contains("  initials: zyxwvutsrqponmlkjihgfedcba\n"))
        assertTrue(m.schema(base.replace("alphabet: zyx", "alphabet: \"zyx").replace("`  #", "`\"  #")).contains("A`;\"  #"))
        assertTrue(DoublePinyinScheme.ZIRANMA.schema(base).contains("A`  # 注释\n"))
    }

    @Test fun builtinPreeditShowsPinyin() {
        val rules = DoublePinyinScheme.ZIRANMA.preeditFormat()
        assertEquals("zhong guo", apply(rules, "vsgo"))
        assertEquals("shuang'pin", apply(rules, "ud'pn"))
        assertEquals("ang eng er", apply(rules, "aheger"))
        assertEquals("lve jue", apply(rules, "ltjt"))
        assertEquals("zhong sh", apply(rules, "vsu"))
    }

    private val base14 = listOf("src/main/assets", "app/src/main/assets").map { java.io.File(it, "rime_chinese/double_pinyin_flypy_14jian.schema.yaml") }
        .first { it.isFile }.readText()

    /** 14 键、合并键布局没有分号键：分号（微软双拼的 ing）也能用 L 键打。 */
    private fun onL(code: String) = setOf(code, code.replace(';', 'l'))

    private fun text14(scheme: DoublePinyinScheme) = scheme.k14Schema(base14).substringAfter("  algebra:\n").lines()
        .takeWhile { it.startsWith("    - ") }.map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }

    /**
     * #1286：14 键双拼单打英文词，和 14 键全拼同一张英文表、同一段设置；由键位表生成的各家 14 键双拼也带上。
     * 英文表在中文翻译器前面（Rime 只比相邻翻译器的候选），依赖里有它才会部署。
     */
    @Test fun fourteenKeyDoublePinyinTypesEnglishWordsLikeFourteenKeyPinyin() {
        val pinyin14 = listOf("src/main/assets", "app/src/main/assets").map { java.io.File(it, "rime_chinese/pinyin_14jian.schema.yaml") }
            .first { it.isFile }.readText()
        fun section(text: String) = Regex("(?ms)^k14_english:\\n.*?(?=^\\S)").find(text)?.value
        val expected = section(pinyin14)
        assertTrue(expected != null && expected.contains("  dictionary: cyime_k14_english\n"))
        for (text in listOf(base14) + (DoublePinyinScheme.BUILTINS.drop(1) + custom).map { it.k14Schema(base14) }) {
            assertEquals(expected, section(text))
            val translators = text.substringAfter("  translators:\n").lines().takeWhile { it.startsWith("    ") }
                .filter { it.startsWith("    - ") }.map { it.removePrefix("    - ") }
            assertTrue(translators.toString(), translators.indexOf("t9_english_translator@k14_english") in 0 until translators.indexOf("script_translator"))
            assertTrue(Regex("(?m)^  dependencies:\\n(?:    - .*\\n)*    - cyime_k14_english\\n").containsMatchIn(text))
        }
    }

    @Test fun fourteenKeyVersionTypesEachKeyExactlyOrMerged() {
        val groups = mapOf("qw" to 'Q', "er" to 'E', "ty" to 'T', "ui" to 'U', "op" to 'O', "as" to 'A', "df" to 'D',
            "gh" to 'G', "jk" to 'J', "zx" to 'Z', "cv" to 'C', "bn" to 'B')
        fun merged(c: Char) = groups.entries.firstOrNull { c in it.key }?.value ?: c
        // 14 键没有分号键：微软双拼的 ing（分号）并到 L 键，x; 也能打 xl、Zl。
        for (scheme in DoublePinyinScheme.BUILTINS.drop(1) + custom) {
            val id = DoublePinyinScheme.k14Id(scheme.id)
            val text = scheme.k14Schema(base14)
            assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + id + "\n"))
            assertTrue(text.contains("  schema_id: $id\n"))
            assertTrue(text.contains("  name: ${org.json.JSONObject.quote(scheme.name)}\n"))
            assertTrue(text.contains("  language: zh\n  input_scheme: double_pinyin\n"))
            assertTrue(text.contains("  prism: $id\n"))
            assertFalse(text.contains("double_pinyin_flypy_14jian"))
            // 词库、候选规则、符号和编码显示照 14 键小鹤双拼；使用分号的方案（微软双拼）字母表补上分号（#1259）。
            val expectedAlphabet = "  alphabet: zyxwvutsrqponmlkjihgfedcbaQETUOADGJZCB" + (if (scheme.usesSemicolon) ";" else "") + "\n"
            for (line in listOf("  dictionary: rime_ice\n", "    - cyime_candidate_policy\n", expectedAlphabet,
                "    - xlit/QETUOADGJZCB/qetuoadgjzcb/\n", "  __include: cyime_punctuator:/punctuator\n"))
                assertTrue(line, text.contains(line))
            val rules = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
                .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
            assertEquals("erase/^[A-Z]$/", rules.first())
            assertEquals(1 + scheme.algebra().size + (if (scheme.usesSemicolon) 1 else 0) + 24, rules.size)
            for (syllable in DoublePinyinScheme.SYLLABLES) {
                val result = spellings(rules, syllable)
                val expected = codes(scheme, syllable).flatMap(::onL).flatMap { setOf(it, "${merged(it[0])}${it[1]}", "${it[0]}${merged(it[1])}", "${merged(it[0])}${merged(it[1])}") }.toSet()
                assertEquals(syllable, expected, result)
            }
        }
        // 自然码 zhong = VS：点 CV 键、AS 键，或侧滑出 V、S。
        assertEquals("CA", DoublePinyinScheme.ZIRANMA.code("zhong")!!.map(::merged).joinToString(""))
        assertTrue("Zl" in spellings(text14(DoublePinyinScheme.MICROSOFT), "xing"))
    }

    /** 自己排的 20 键（we、yu、op、as、jk、cv 合并）上的双拼：每一位都可以点合并键（送键上第一个字母）或长按选精确字母。 */
    @Test fun layoutVersionTypesEachKeyExactlyOrMerged() {
        val base = """
            schema:
              schema_id: double_pinyin_flypy
              name: 小鹤双拼
              description: |
                雾凇拼音 - 小鹤双拼

            translator:
              dictionary: rime_ice
              prism: double_pinyin_flypy    # 注释
              enable_correction: true
              cyime_neighbor_correction: true
              preedit_format:
                - xform/(\w)g/${'$'}1eng/

            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
              algebra:
                - erase/^xx${'$'}/
            """.trimIndent() + "\n"
        val groups = listOf("q", "we", "r", "t", "yu", "i", "op", "as", "d", "f", "g", "h", "jk", "l", "z", "x", "cv", "b", "n", "m")
        fun merged(c: Char) = groups.firstOrNull { c in it }?.get(0) ?: c
        val layout = "custom_pinyin_" + "2".repeat(32)
        for (scheme in DoublePinyinScheme.BUILTINS.drop(1) + custom) {
            val id = DoublePinyinScheme.layoutVariantId(scheme.id, layout)
            assertEquals(scheme.id to layout, DoublePinyinScheme.splitLayoutVariant(id))
            val text = scheme.layoutSchema(scheme.schema(base), id, "二十键", groups)
            assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + id + "\n"))
            assertEquals(1, text.lines().count { it.startsWith(DoublePinyinScheme.GENERATED_MARK) })
            assertTrue(text.contains("  schema_id: $id\n  language: zh\n  input_scheme: double_pinyin\n"))
            // 名称和 26 键双拼相同：方案栏里同一个方案，换布局时保持。
            assertTrue(text.contains("  name: ${org.json.JSONObject.quote(scheme.name)}\n"))
            assertTrue(text.contains("自建布局「二十键」"))
            assertTrue(text.contains("  prism: $id\n  spelling_hints: 8\n  always_show_comments: true\n"))
            // 代表字母是小写，26 键的编码显示会把它显示成别的音节；临键纠错按 26 键位置算，合并键上不开。
            assertTrue(text.contains("  preedit_format: []\n"))
            assertFalse(text.contains("enable_correction") || text.contains("cyime_neighbor_correction"))
            val rules = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
                .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
            val baseRules = scheme.algebra() + scheme.separatorRules() + listOfNotNull("derive/;/l/".takeIf { scheme.usesSemicolon })
            assertEquals(baseRules, rules.take(baseRules.size))
            val pairs = groups.filter { it.length == 2 }
            val taps = listOf(0, 1).flatMap { p -> pairs.map { "derive/^(.{$p})[${it[1]}](.*)$/\$1${it[0]}\$2/" } }
            assertEquals(taps, rules.takeLast(taps.size))
            val aliases = text.substringAfter("  cyime_exact_letters: \"").substringBefore('"')
                .chunked(2).associate { it.first() to it.last() }
            assertEquals(pairs.map { it.first() }.toSet(), aliases.keys)
            assertEquals(pairs.size, aliases.values.toSet().size)
            assertTrue(aliases.values.none { it.isLetterOrDigit() || it in "';#" })
            // 点按取组首字母，右滑仍用原字母。只有真正的左字母才允许精确别名。
            fun choices(c: Char) = setOfNotNull(c, merged(c), aliases[c])
            for (syllable in DoublePinyinScheme.SYLLABLES) {
                val expected = codes(scheme, syllable).flatMap(::onL).flatMap { code ->
                    choices(code[0]).flatMap { first -> choices(code[1]).map { last -> "$first$last" } }
                }.toSet()
                assertEquals(syllable, expected, spellings(rules, syllable).filterNot { '\'' in it }.toSet())
            }
        }
        assertEquals(null, DoublePinyinScheme.splitLayoutVariant(DoublePinyinScheme.k14Id(DoublePinyinScheme.ZIRANMA_ID)))
        assertEquals(null, DoublePinyinScheme.splitLayoutVariant("custom_pinyin_" + "2".repeat(32)))
    }

    @Test fun flypyFourteenKeyAssetMatchesTheGeneratedRules() {
        // 随应用内置的 14 键小鹤双拼和由键位表生成的 14 键版本打出同样的编码（两边都有 ju→jv 的写法）。
        val asset = base14.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") || it.startsWith("    #") }
            .filter { it.startsWith("    - ") }.map { it.removePrefix("    - ").removeSurrounding("\"") }
        val generated = DoublePinyinScheme.FLYPY.copy(id = DoublePinyinScheme.ZIRANMA_ID).k14Schema(base14)
            .substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
            .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
        for (syllable in DoublePinyinScheme.SYLLABLES) {
            val fromAsset = spellings(asset, syllable)
            val fromTable = spellings(generated, syllable)
            assertTrue("$syllable $fromTable $fromAsset", fromAsset.containsAll(fromTable))
        }
    }

    /**
     * 乱序十七（群里 11-22 用的 lxsq17 v4.2）：每个音节的编码和它的拼写规则逐条算出来的一样（这里抄了几组有代表性的）；
     * 普通声母也换了键（p→H、k→J、r→N、z→W、c→F、s→M），零声母先按 Q。
     */
    @Test fun lxsq17FollowsTheGroupsKeyMap() {
        val s = DoublePinyinScheme.LXSQ17
        assertEquals(emptyList<String>(), s.problems())
        mapOf("shuang" to "sq", "pin" to "hs", "zhong" to "zt", "guo" to "gm", "ri" to "nj", "zi" to "wj", "ci" to "fj",
            "si" to "mj", "kan" to "jn", "lv" to "lx", "lve" to "ll", "jue" to "jl", "chuang" to "cq", "xiong" to "xb",
            "a" to "qh", "o" to "qx", "e" to "qw", "er" to "qt", "ang" to "qz", "ou" to "qf", "wo" to "wx", "ha" to "hh", "pa" to "hh")
            .forEach { (syllable, code) -> assertEquals(syllable, code, s.code(syllable)) }
        val rules = s.algebra()
        for (syllable in DoublePinyinScheme.SYLLABLES) assertEquals(syllable, setOf(s.code(syllable)!!), spellings(rules, syllable))
        // 17 个键之外的字母一个都用不到。
        assertEquals("bcdfghjlmnqstwxyz".toSet(), DoublePinyinScheme.SYLLABLES.flatMap { s.code(it)!!.toList() }.toSet())
        assertEquals("sq'hs", s.preview())
        val format = s.preeditFormat()
        assertEquals("zhong guo", apply(format, "ztgm"))
        assertEquals("ni hao", apply(format, "njhb"))
    }

    /** 乱序十七自带 17 键：不进默认补进方案栏的那几种双拼，九键、14 键版本也不生成；小鹤等六种的规则一字不变。 */
    @Test fun lxsq17IsBuiltinButNotADefaultDoublePinyin() {
        assertFalse(DoublePinyinScheme.LXSQ17_ID in CyimeInputDefaults.doublePinyin)
        assertEquals(DoublePinyinScheme.BUILTINS + DoublePinyinScheme.LXSQ17, DoublePinyinScheme.ALL_BUILTINS)
        assertEquals(DoublePinyinScheme.LXSQ17, DoublePinyinSchemes.find(DoublePinyinScheme.LXSQ17_ID))
        assertEquals("qwerty_lxsq17", DoublePinyinScheme.LXSQ17.ownLayout)
        for (scheme in DoublePinyinScheme.BUILTINS) {
            assertNull(scheme.ownLayout)
            assertTrue(scheme.plainInitials.isEmpty())
        }
        assertEquals(InputScheme.DOUBLE_PINYIN, InputProfiles.builtin(DoublePinyinScheme.LXSQ17_ID).scheme)
        assertEquals(InputLayout("qwerty_lxsq17", "乱序17键", LayoutKind.MERGED), InputProfiles.builtin(DoublePinyinScheme.LXSQ17_ID).layout)
    }

    /** #1237 + #1253：14 键全拼支持 lve→lue（hulue），支持精确 v 打 ju/qu/xu/yu（yvce/Tvce），且不把 v 并入 C 导致 QC 与 JQC 冲突。 */
    @Test fun fourteenKeyPinyinSupportsLueAndExactUmlautVWithoutCCollision() {
        val text = java.io.File("src/main/assets/rime_chinese/pinyin_14jian.schema.yaml").readText()
        val rules = text.substringAfter("  algebra:\n").lines()
            .takeWhile { it.startsWith("    - ") || it.startsWith("    #") || it.isBlank() }
            .filter { it.startsWith("    - ") }
            .map { it.removePrefix("    - ").trim().removeSurrounding("\"") }
        val lve = spellings(rules, "lve")
        assertTrue("hulue 需识别 lue: $lve", "lue" in lve && "lUE" in lve && "lve" in lve && "lCE" in lve)
        val nve = spellings(rules, "nve")
        assertTrue("nve 需识别 nue: $nve", "nue" in nve && "BUE" in nve)
        val yu = spellings(rules, "yu")
        assertTrue("yu 需支持精确 v（yv / Tv）: $yu", "yv" in yu && "Tv" in yu && "yu" in yu && "TU" in yu)
        assertFalse("yu 绝不能并入 C（TC）导致与合并键 C 冲突: $yu", "TC" in yu || "yC" in yu)
        val qu = spellings(rules, "qu")
        assertTrue("qu 需支持精确 v（qv / Qv）: $qu", "qv" in qu && "Qv" in qu)
        assertFalse("qu 绝不能派生 QC（破坏 JQC=讲清楚）: $qu", "QC" in qu || "qC" in qu)
        val ju = spellings(rules, "ju")
        assertTrue("ju 需支持精确 v（jv / Jv）: $ju", "jv" in ju && "Jv" in ju)
        assertFalse("ju 绝不能派生 JC: $ju", "JC" in ju || "jC" in ju)
        val xu = spellings(rules, "xu")
        assertTrue("xu 需支持精确 v（xv / Zv）: $xu", "xv" in xu && "Zv" in xu)
        assertFalse("xu 绝不能派生 ZC: $xu", "ZC" in xu || "xC" in xu)
    }

    /** #1259：微软双拼 14 键同时保留分号字母表并映射 ;→l，Bl 与 B; 均能打出 bing（冰）。 */
    @Test fun microsoftFourteenKeyAcceptsLAndSemicolonForIng() {
        val text = DoublePinyinScheme.MICROSOFT.k14Schema(base14)
        assertTrue("alphabet 应含分号", Regex("(?m)^  alphabet: .*;").containsMatchIn(text))
        // 分号不当起码：没在打字时按分号（外接键盘）仍出「；」，同 26 键。
        assertTrue(text.contains("  initials: zyxwvutsrqponmlkjihgfedcbaQETUOADGJZCB\n"))
        assertEquals(1, Regex("(?m)^  initials:").findAll(text).count())
        // 不用分号的方案不加起码表（有的方案没有 14 键版，k14Schema 会拒绝）。
        val others = DoublePinyinScheme.BUILTINS.filter { !it.usesSemicolon }.mapNotNull { runCatching { it.k14Schema(base14) }.getOrNull() }
        assertTrue(others.isNotEmpty() && others.none { it.contains("  initials:") })
        val rules = text.substringAfter("  algebra:\n").lines().takeWhile { it.startsWith("    - ") }
            .map { it.removePrefix("    - \"").removeSuffix("\"").replace("\\\"", "\"").replace("\\\\", "\\") }
        val bing = spellings(rules, "bing")
        assertTrue("微软 14 键 bing 应含 bl/Bl/b;/B;: $bing", setOf("bl", "Bl", "b;", "B;").all { it in bing })
        val jing = spellings(rules, "jing")
        assertTrue("微软 14 键 jing 应含 jl/Jl/j;/J;: $jing", setOf("jl", "Jl", "j;", "J;").all { it in jing })
    }
}
