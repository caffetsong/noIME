package com.kingzcheung.xime.settings

import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlScalar
import org.junit.Assert.*
import org.junit.Test

class SpellingPatchesTest {
    private val schema = """
        |schema:
        |  schema_id: rime_ice
        |speller:
        |  alphabet: zyxwvutsrqponmlkjihgfedcba
        |  algebra:
        |    - erase/^hm$/
        |    - abbrev/^([a-z]).+$/${'$'}1/
        |    - derive/^([nl])ve$/${'$'}1ue/
        |translator:
        |  dictionary: rime_ice
        |""".trimMargin()

    private fun algebraIn(custom: String): List<String> {
        val root = SchemaManager.yaml.parseToYamlNode(custom) as YamlMap
        val patch = root.entries.entries.single { it.key.content == "patch" }.value as YamlMap
        val list = patch.entries.entries.single { it.key.content == "speller/algebra" }.value as YamlList
        return list.items.map { (it as YamlScalar).content }
    }

    @Test fun particleShortcutsUseActualDoublePinyinSpansAndRespectAbbreviationSwitch() {
        val source = java.io.File("src/main/assets/rime_chinese/cyime_particle_shortcuts.yaml").readText()
        val phrases = SpellingPatches.particlePhrases(source)
        val on = SpellingPatches.particleLines(DoublePinyinScheme.FLYPY, phrases, true)
        val off = SpellingPatches.particleLines(DoublePinyinScheme.FLYPY, phrases, false)
        val other = SpellingPatches.particleLines(DoublePinyinScheme.SHOUDAO, phrases, true)
        assertTrue(on.any { "来了 lai:ld le:l" in it })
        assertTrue(on.any { "好的 hao:h de:d" in it })
        assertTrue(on.any { "是的 shi:u de:d" in it })
        assertTrue(on.any { "是的 shi:s de:d" in it })
        assertTrue(other.any { "来了 lai:ll le:l" in it })
        assertTrue(other.any { "是的 shi:e de:d" in it })
        assertFalse(other.any { "嗯 en:u" in it })
        assertTrue(listOf(on, off, other).all { "  double_pinyin_tails: true" in it })
        assertTrue(off.any { "ldl 来了" in it })
        assertTrue(off.none { "hd 好的" in it || "encoded" in it || "lai:" in it })
        assertEquals(on.distinct(), on)
        val original = "patch:\n  translator/user_dict: my_words\n"
        val first = SpellingPatches.patch(original, on)!!
        assertEquals(first, SpellingPatches.patch(first, on))
        assertEquals(SpellingPatches.patch(original, off), SpellingPatches.patch(first, off))
        assertEquals(original, SpellingPatches.patch(first, emptyList()))
    }

    @Test fun readsTheSchemaAlgebraInOrder() {
        assertEquals(listOf("erase/^hm$/", "abbrev/^([a-z]).+$/\$1/", "derive/^([nl])ve$/\$1ue/"),
            SpellingPatches.algebraOf(schema))
        assertNull(SpellingPatches.algebraOf("translator:\n  dictionary: x\n"))
    }

    @Test fun fuzzyRulesComeBeforeTheOriginalRulesAndSurviveYamlQuoting() {
        val algebra = SpellingPatches.algebraOf(schema)!!
        val items = linkedSetOf(SpellingPatches.Fuzzy.Z, SpellingPatches.Fuzzy.AN)
        val custom = SpellingPatches.patch("", SpellingPatches.fuzzyLines(algebra, items))!!
        assertEquals(listOf("erase/^hm$/") + SpellingPatches.Fuzzy.Z.penalized + SpellingPatches.Fuzzy.AN.penalized + algebra, algebraIn(custom))
    }

    @Test fun otherPatchesAreKeptAndTurningEverythingOffRestoresTheFile() {
        val original = "patch:\n  \"engine/translators/+\":\n    - table_translator@custom_phrase\n  custom_phrase:\n    user_dict: custom_phrase\n"
        val lines = SpellingPatches.fuzzyLines(listOf("erase/^hm$/"), setOf(SpellingPatches.Fuzzy.NL))
        val patched = SpellingPatches.patch(original, lines)!!
        assertTrue(patched.contains("table_translator@custom_phrase"))
        assertEquals(listOf("erase/^hm$/", "fuzz/^n/l/", "fuzz/^l/n/", "erase/^hm$/"), algebraIn(patched))
        // 再写一次只换掉自己那一段，不重复。
        val again = SpellingPatches.patch(patched, lines)!!
        assertEquals(patched, again)
        assertEquals(original, SpellingPatches.patch(patched, emptyList()))
    }

    @Test fun aFileWithoutPatchGetsOneAndBrokenMarkersAreLeftAlone() {
        val patched = SpellingPatches.patch("# 用户注释\n", SpellingPatches.fuzzyLines(listOf("erase/^hm$/"), setOf(SpellingPatches.Fuzzy.IN)))!!
        assertTrue(patched.startsWith("# 用户注释\npatch:\n"))
        assertEquals(listOf("erase/^hm$/", "fuzz/ing$/in/", "fuzz/in$/ing/", "erase/^hm$/"), algebraIn(patched))
        assertNull(SpellingPatches.patch("patch:\n  # BEGIN CYIME SPELLING\n", listOf("\"translator/enable_correction\": true")))
    }

    @Test fun doublePinyinCorrectionIsOneTranslatorKey() {
        val patched = SpellingPatches.patch("", listOf("\"translator/enable_correction\": true"))!!
        val root = SchemaManager.yaml.parseToYamlNode(patched) as YamlMap
        val patch = root.entries.entries.single { it.key.content == "patch" }.value as YamlMap
        assertEquals("true", (patch.entries.entries.single { it.key.content == "translator/enable_correction" }.value as YamlScalar).content)
        assertEquals("", SpellingPatches.patch(patched, emptyList())!!.replace("patch:\n", ""))
    }

    @Test fun doublePinyinFuzzyAndCorrectionShareOneBlock() {
        val flypy = listOf("erase/^xx$/", "derive/^([jqxy])u$/\$1v/", "xform/ing$/Ⓚ/", "xlit/Ⓚ/k/")
        val lines = SpellingPatches.fuzzyLines(flypy, setOf(SpellingPatches.Fuzzy.IN)) + "\"translator/enable_correction\": true"
        val patched = SpellingPatches.patch("", lines)!!
        assertEquals(listOf("erase/^xx$/") + SpellingPatches.Fuzzy.IN.penalized + flypy, algebraIn(patched))
        val root = SchemaManager.yaml.parseToYamlNode(patched) as YamlMap
        val patch = root.entries.entries.single { it.key.content == "patch" }.value as YamlMap
        assertEquals("true", (patch.entries.entries.single { it.key.content == "translator/enable_correction" }.value as YamlScalar).content)
        // 关掉模糊音只留纠错：同一段整段换掉，不留旧规则。
        val correctionOnly = SpellingPatches.patch(patched, listOf("\"translator/enable_correction\": true"))!!
        assertFalse(correctionOnly.contains("speller/algebra"))
        assertEquals(SpellingPatches.patch("", listOf("\"translator/enable_correction\": true")), correctionOnly)
    }

    /** 编码显示双拼键：编码显示规则清空，原来的规则原样抄给希腊字母；关掉时整段去掉，文件回到原样。 */
    @Test fun doublePinyinRawPreeditEmptiesTheFormatAndKeepsACopy() {
        val flypy = schema.replace("translator:\n  dictionary: rime_ice\n",
            "translator:\n  dictionary: rime_ice\n  preedit_format:\n    - xform/([bpmfdtnljqx])n/${'$'}1iao/\n    - \"xform/(?<=[A-Z])\\\\s(?=[A-Z])//\"\n")
        val format = SpellingPatches.preeditFormatOf(flypy)!!
        assertEquals(listOf("xform/([bpmfdtnljqx])n/\$1iao/", "xform/(?<=[A-Z])\\s(?=[A-Z])//"), format)
        assertNull(SpellingPatches.preeditFormatOf(schema))
        val patched = SpellingPatches.patch("", SpellingPatches.rawPreeditLines(format))!!
        val root = SchemaManager.yaml.parseToYamlNode(patched) as YamlMap
        val patch = root.entries.entries.single { it.key.content == "patch" }.value as YamlMap
        assertEquals(0, (patch.entries.entries.single { it.key.content == "translator/preedit_format" }.value as YamlList).items.size)
        val copy = patch.entries.entries.single { it.key.content == SpellingPatches.DOUBLE_PINYIN_READING }.value as YamlList
        assertEquals(format, copy.items.map { (it as YamlScalar).content })
        // 方案没有编码显示规则时只清空，不抄空表。
        assertEquals(listOf("\"translator/preedit_format\": []"), SpellingPatches.rawPreeditLines(emptyList()))
        assertEquals("", SpellingPatches.patch(patched, emptyList())!!.replace("patch:\n", ""))
    }

    /** 双拼在自建合并键布局上的版本也写模糊音：只认这些版本的方案文件，不认全拼布局、14 键和补丁文件。 */
    @Test fun doublePinyinLayoutVariantsAreListedFromTheRimeDirectory() {
        val dir = kotlin.io.path.createTempDirectory("spelling").toFile()
        try {
            val layout = "custom_pinyin_" + "2".repeat(32)
            val flypy = DoublePinyinScheme.layoutVariantId(DoublePinyinScheme.FLYPY.id, layout)
            val ziranma = DoublePinyinScheme.layoutVariantId(DoublePinyinScheme.ZIRANMA_ID, layout)
            for (id in listOf("rime_ice", DoublePinyinScheme.FLYPY.id, layout, ziranma, flypy, DoublePinyinScheme.k14Id(DoublePinyinScheme.ZIRANMA_ID)))
                java.io.File(dir, "$id.schema.yaml").writeText("schema:\n  schema_id: $id\n")
            java.io.File(dir, "$flypy.custom.yaml").writeText("patch:\n")
            assertEquals(listOf(flypy, ziranma), SpellingPatches.doublePinyinLayoutVariants(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 11-23 群里：导入的 18 键全拼开了模糊音不生效。认得出的中文全拼（不是九键、不是查表用的）也写模糊音。 */
    @Test fun importedFullPinyinSchemasAlsoGetFuzzyRules() {
        InputProfiles.updateInstalled(emptyList())
        val dir = kotlin.io.path.createTempDirectory("spelling").toFile()
        try {
            for (id in listOf("rime_ice", "pinyin_18jian", "luna_pinyin", "t9_pinyin", "cyime_cn_en", "wubi86", "my_import"))
                java.io.File(dir, "$id.schema.yaml").writeText("schema:\n  schema_id: $id\n")
            assertEquals(listOf("luna_pinyin", "pinyin_18jian"), SpellingPatches.otherFullPinyinSchemas(dir, setOf("rime_ice")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun importedFullPinyinUsesMeasuredNeighborsOnlyOnAlphabeticLayout() {
        fun patch(id: String, lead: TypoStrength.Lead = TypoStrength.LEAD_DEFAULT) =
            SpellingPatches.importedCorrectionParts(InputProfiles.describe(id).layout.kind, lead).flatMap { it.lines }
        assertEquals(listOf("\"translator/enable_correction\": true", "\"translator/cyime_neighbor_correction\": true",
            "\"t9/correction_lead_bias\": 2.3"), patch("luna_pinyin"))
        assertEquals("\"t9/correction_lead_bias\": 99.0", patch("luna_pinyin", TypoStrength.Lead.NEVER).last())
        assertTrue(patch("pinyin_18jian").isEmpty())
        assertTrue(patch("t9_pinyin").isEmpty())
    }

    @Test fun anAndAngLeaveIanAndUanToTheirOwnGroups() {
        val toAn = Regex("(^|[^iu])ang$")
        val toAng = Regex("(^|[^iu])an$")
        assertTrue(toAn.containsMatchIn("fang") && toAn.containsMatchIn("ang") && toAn.containsMatchIn("zhang"))
        assertFalse(toAn.containsMatchIn("xiang") || toAn.containsMatchIn("guang"))
        assertTrue(toAng.containsMatchIn("fan") && toAng.containsMatchIn("an") && toAng.containsMatchIn("yan"))
        assertFalse(toAng.containsMatchIn("xian") || toAng.containsMatchIn("guan"))
        assertEquals("derive/(^|[^iu])ang$/\$1an/", SpellingPatches.Fuzzy.AN.rules[0])
    }

    @Test fun everyGroupDerivesBothWaysAndHasAStableId() {
        for (item in SpellingPatches.Fuzzy.entries) {
            assertEquals(item.title, 2, item.rules.size)
            assertTrue(item.title, item.rules.all { it.startsWith("derive/") })
        }
        assertEquals(SpellingPatches.Fuzzy.entries.size, SpellingPatches.Fuzzy.entries.map { it.id }.toSet().size)
    }

    /** 14 键全拼也写模糊音（11-01 反馈：设置在「九键与 14 键」页，14 键开了却不模糊）：规则排在合并键派生前面。 */
    @Test fun builtinFourteenKeyPinyinGetsFuzzyRulesBeforeItsMergedKeyRules() {
        assertTrue("pinyin_14jian" in SpellingPatches.builtinFullPinyinSchemas)
        val algebra = SpellingPatches.algebraOf(java.io.File("src/main/assets/rime_chinese/pinyin_14jian.schema.yaml").readText())!!
        assertTrue(algebra.any { it.contains("[as]") })
        val items = linkedSetOf(SpellingPatches.Fuzzy.S, SpellingPatches.Fuzzy.AN, SpellingPatches.Fuzzy.EN)
        val custom = SpellingPatches.patch("", SpellingPatches.fuzzyLines(algebra, items))!!
        val erased = algebra.takeWhile { !it.startsWith("xform/") && !it.startsWith("xlit/") }.filter { it.startsWith("erase/") && it != "erase/^[-=].*$/" }
        assertEquals(erased + items.flatMap { it.penalized } + algebra, algebraIn(custom))
    }

    /** 按 Rime 的意思跑一遍拼写规则（xform 改、derive/abbrev 加、erase 删、xlit 换字），只用于检查规则之间的先后。 */
    private fun spellingsOf(rules: List<String>, syllable: String): Set<String> = rules.fold(setOf(syllable)) { spellings, rule ->
        val parts = rule.split('/')
        val (op, from, to) = Triple(parts[0], parts[1], parts[2])
        when (op) {
            "xlit" -> spellings.mapTo(linkedSetOf()) { s ->
                s.map { c -> from.indexOf(c).let { if (it < 0) c else to[it] } }.joinToString("")
            }
            "erase" -> spellings.filterTo(linkedSetOf()) { !Regex(from).matches(it) }
            "xform" -> spellings.mapTo(linkedSetOf()) { it.replace(Regex(from), to) }
            else -> spellings + spellings.map { it.replace(Regex(from), to) }
        }
    }

    /**
     * #1237：14 键打 hulue 出不了「忽略」。雾凇词库的略、虐写作 lve、nve，方案要补 lue、nue；14 键那条规则方向写反过，
     * 一条也派生不出来。26 键、九键一直是对的，这里一起看住。照打的 lve 仍然能用，列、捏（lie、nie）不受影响。
     */
    @Test fun lueAndNueReachTheDictionarysLveAndNve() {
        val k14 = SpellingPatches.algebraOf(java.io.File("src/main/assets/rime_chinese/pinyin_14jian.schema.yaml").readText())!!
        for ((syllable, codes) in listOf("lve" to listOf("lue", "lUE", "lve", "lCE"), "nve" to listOf("nue", "BUE", "nve", "BCE"))) {
            val spellings = spellingsOf(k14, syllable)
            for (code in codes) assertTrue("14 键 $syllable 应能打 $code", code in spellings)
        }
        assertTrue("lUE" in spellingsOf(k14, "lie"))
        assertFalse("lCE" in spellingsOf(k14, "lie"))
        val nine = SpellingPatches.algebraOf(java.io.File("src/main/assets/rime_chinese/t9_pinyin.schema.yaml").readText())!!
        assertTrue("九键 lve 应能打 583", "583" in spellingsOf(nine, "lve"))
    }

    /** 儿化只打一个 r：这儿 = -zhe 打 zher，14 键、九键、26 键都认，开着模糊音也认；=tou（头儿）只有 26 键认；注音的 - 键是 ㄦ，一条不留。 */
    @Test fun erhuaIsTypedWithOneR() {
        fun rules(name: String) = SpellingPatches.algebraOf(java.io.File("src/main/assets/rime_chinese/$name.schema.yaml").readText())!!
        val fuzzy = linkedSetOf(SpellingPatches.Fuzzy.NL, SpellingPatches.Fuzzy.RL)
        val k14 = rules("pinyin_14jian")
        val nine = rules("t9_pinyin")
        val letters = listOf("abbrev/^([a-z]).+$/\$1/", "abbrev/^[-=](.+)$/\$1r/", "erase/^[-=].*$/")
        for (plain in listOf(false, true)) {
            fun with(algebra: List<String>) = if (plain) algebra
                else algebraIn(SpellingPatches.patch("", SpellingPatches.fuzzyLines(algebra, fuzzy))!!)
            assertTrue(spellingsOf(with(k14), "-zhe").containsAll(listOf("zher", "ZGEE")))
            assertTrue("9437" in spellingsOf(with(nine), "-zhe"))
            assertTrue("tour" in spellingsOf(with(letters), "=tou"))
            for (algebra in listOf(k14, nine)) assertTrue(spellingsOf(with(algebra), "=tou").isEmpty())
            for (algebra in listOf(k14, nine, letters))
                assertTrue(spellingsOf(with(algebra), "-zhe").none { it.startsWith("-") || it.length < 3 })
        }
        val zhuyin = rules("cyime_zhuyin").takeWhile { it.startsWith("erase/") }
        for (syllable in listOf("-dian", "-ming", "=tou")) assertTrue(spellingsOf(zhuyin, syllable).isEmpty())
    }

    /**
     * #635（Windows 同一个原因）：雾凇用 erase/^n$/ 删掉「嗯 n」，单个 n 留给简拼。模糊音原来排在它前面，
     * 开了 n/l、r/l 后 n 先派生成 l、再成 r，erase 只删得掉 n：jiar 切成 jia'r 出「加嗯」，单个 l、r 也被嗯占住。
     */
    @Test fun schemaErasedSyllablesAreGoneBeforeFuzzyRules() {
        val ice = listOf("erase/^hm$/", "erase/^m$/", "erase/^n$/", "erase/^ng$/",
            "abbrev/^([a-z]).+$/\$1/", "abbrev/^([zcs]h).+$/\$1/", "derive/^([nl])ve$/\$1ue/")
        val items = linkedSetOf(SpellingPatches.Fuzzy.NL, SpellingPatches.Fuzzy.RL)
        val rules = algebraIn(SpellingPatches.patch("", SpellingPatches.fuzzyLines(ice, items))!!)
        for (syllable in listOf("n", "ng", "m", "hm")) assertTrue(syllable, spellingsOf(rules, syllable).isEmpty())
        // 模糊音照常：lan 也是 nan，ru 也是 lu，单个 l 仍是简拼（la、lu 的首字母）。
        assertTrue(spellingsOf(rules, "lan").containsAll(listOf("lan", "nan", "ran")))
        assertTrue(spellingsOf(rules, "ru").containsAll(listOf("ru", "lu", "l", "r")))
        // 原来的先后（模糊音在 erase 前）正是这个问题。
        val old = items.flatMap { it.penalized } + ice
        assertTrue(spellingsOf(old, "n").containsAll(listOf("l", "r")))
        // 九键按数字模糊时也一样先删。
        val nine = SpellingPatches.nineKeyRules(ice, items, emptyList(), digits = true)
        assertTrue(spellingsOf(nine, "n").isEmpty())
        // 按数字模糊的那段降权（fuzz），打准的读音排前面，同 26 键。
        assertTrue(nine.none { it.startsWith("derive/^n/") || it.startsWith("derive/^l/") })
        assertTrue(nine.containsAll(listOf("fuzz/^n/l/", "fuzz/^l/n/")))
        // 没开模糊音：规则表和方案一样。
        assertEquals(emptyList<String>(), SpellingPatches.erasedFirst(ice, emptyList()))
    }

    /**
     * 双拼简拼（11-02）：按拼音首字母打（zh 也能打 z），也能打本方案 zh 所在的键；a、o、e 开头的字的简拼不被零声母规则改成 aa、oo、ee；
     * 完整双拼编码和原来的 ' 分词拼写都还在，不留 # 记号。
     */
    @Test fun doublePinyinAbbreviationAddsInitialsAroundTheSchemeRules() {
        val scheme = DoublePinyinScheme.FLYPY
        val original = scheme.algebra() + scheme.separatorRules()
        val (before, after) = SpellingPatches.abbreviationRules(scheme)
        val rules = before + original + after
        for (syllable in listOf("zhong", "guo", "ai", "an", "e", "er", "shi", "chi", "a")) {
            val old = spellingsOf(original, syllable)
            val new = spellingsOf(rules, syllable)
            assertTrue(syllable, new.containsAll(old))
            assertTrue(syllable, new.none { '#' in it })
        }
        assertTrue(spellingsOf(rules, "zhong").containsAll(listOf("vs", "z", "v")))
        assertTrue(spellingsOf(rules, "shi").containsAll(listOf("ui", "s", "u")))
        assertTrue(spellingsOf(rules, "guo").containsAll(listOf("go", "g")))
        assertEquals(spellingsOf(original, "ai") + "a", spellingsOf(rules, "ai"))
        // 单字母的音节也有简拼（用户 11-19：开着简拼打 a 出不来啊）：e 是 ee，也是 e；a、o 一样。
        assertEquals(spellingsOf(original, "e") + "e", spellingsOf(rules, "e"))
        assertEquals(spellingsOf(original, "a") + "a", spellingsOf(rules, "a"))
        assertEquals(spellingsOf(original, "o") + "o", spellingsOf(rules, "o"))
        // 方案不明时只按拼音首字母。
        assertEquals(listOf("abbrev/^([a-z]).*$/\$1#/"), SpellingPatches.abbreviationRules(null).first)
    }

    @Test fun doublePinyinAbbreviationSitsBetweenFuzzyRulesAndTheSchemeRules() {
        val algebra = listOf("erase/^xx$/", "xform/^zh/V/")
        val abbreviation = SpellingPatches.abbreviationRules(DoublePinyinScheme.FLYPY)
        val lines = SpellingPatches.doublePinyinLines(algebra, linkedSetOf(SpellingPatches.Fuzzy.IN), abbreviation)
        assertEquals("\"speller/algebra\":", lines.first())
        val expected = listOf("erase/^xx$/") + SpellingPatches.Fuzzy.IN.penalized + abbreviation.first + algebra + abbreviation.second
        assertEquals(expected.map { "  - \"" + it.replace("\\", "\\\\") + "\"" }, lines.drop(1))
    }

    /**
     * 14 键双拼（11-15）：模糊音、简拼和 26 键双拼一样写在最前，派生出的近音拼音、简拼都再换成合并键，
     * 所以 zi 也能打出 zhi 的 14 键编码，zhong 能打 Z。
     */
    @Test fun fourteenKeyDoublePinyinGetsFuzzyAndAbbreviationBeforeItsMergedKeys() {
        val base = java.io.File("src/main/assets/rime_chinese/double_pinyin_flypy_14jian.schema.yaml").readText()
        for (scheme in listOf(DoublePinyinScheme.FLYPY, DoublePinyinScheme.BUILTINS.first { it.id == DoublePinyinScheme.ZIRANMA_ID })) {
            val algebra = if (scheme == DoublePinyinScheme.FLYPY) SpellingPatches.algebraOf(base)!!
                else SpellingPatches.algebraOf(scheme.k14Schema(base).lineSequence().drop(1).joinToString("\n"))!!
            val abbreviation = SpellingPatches.abbreviationRules(scheme)
            val rules = SpellingPatches.Fuzzy.Z.penalized + abbreviation.first + algebra + abbreviation.second
            assertTrue(scheme.id, spellingsOf(rules, "zi").containsAll(spellingsOf(algebra, "zhi")))
            assertTrue(scheme.id, "Z" in spellingsOf(rules, "zhong"))
            assertTrue(scheme.id, spellingsOf(rules, "zhong").none { '#' in it })
        }
    }

    /** 11-03 统一纠错：顺序、多键、漏键默认开（不写补丁，同以前）；关了只写方案里本来有的键。 */
    @Test fun typoSwitchesWriteOnlyWhatIsTurnedOffAndPresent() {
        val iceSchema = schema + "  enable_correction: true\n  cyime_neighbor_correction: true\n" +
            "  cyime_doubled_letter_correction: true\n  cyime_transposition_correction: true\n" +
            "  cyime_extra_letter_correction: true\n  cyime_stray_initial_correction: true\n" +
            "cyime_omission_schema: cyime_omission\ncyime_edit_schema: cyime_letter_swap\n"
        val all = SpellingPatches.Typo.entries.toSet()
        assertTrue(SpellingPatches.typoParts(iceSchema, all).all { it.lines.isEmpty() })
        val lines = SpellingPatches.typoParts(iceSchema, emptySet()).flatMap { it.lines }
        assertEquals(listOf("\"translator/cyime_transposition_correction\": false", "\"cyime_edit_schema\": \"\"",
            "\"translator/cyime_extra_letter_correction\": false", "\"translator/cyime_doubled_letter_correction\": false",
            "\"cyime_omission_schema\": \"\""), lines)
        // 只关顺序：停顿后的打反补查也关，漏键、多键不动。
        assertEquals(listOf("\"translator/cyime_transposition_correction\": false", "\"cyime_edit_schema\": \"\""),
            SpellingPatches.typoParts(iceSchema, all - SpellingPatches.Typo.TRANSPOSITION).flatMap { it.lines })
        // 没有这些键的方案什么都不写。
        assertTrue(SpellingPatches.typoParts(schema, emptySet()).all { it.lines.isEmpty() })
        // 14 键（11-20）：停顿纠错一个索引管三种，开关由会话选项各管各的，关了漏键也不把索引写成空名。
        val k14 = schema + "cyime_omission_schema: cyime_pause_14jian\ncyime_pause_correction:\n  margin: 3.0\n  letters: true\n"
        assertTrue(SpellingPatches.typoParts(k14, emptySet()).all { it.lines.isEmpty() })
        // 本来就是空名的（合并键布局停一下只整理、不补查）不再写一遍，免得多部署一次。
        assertTrue(SpellingPatches.typoParts(schema + "cyime_omission_schema: \"\"\n", emptySet()).all { it.lines.isEmpty() })
        // 写出来是合法补丁，Rime 读到的是 false 和空名。
        val custom = SpellingPatches.patch("", lines)!!
        val patch = (SchemaManager.yaml.parseToYamlNode(custom) as YamlMap).entries.entries.single { it.key.content == "patch" }.value as YamlMap
        fun value(key: String) = (patch.entries.entries.single { it.key.content == key }.value as YamlScalar).content
        assertEquals("false", value("translator/cyime_transposition_correction"))
        assertEquals("", value("cyime_omission_schema"))
        assertEquals("", value("cyime_edit_schema"))
    }

    private val doublePinyinSchema = """
        |schema:
        |  schema_id: double_pinyin_flypy
        |  dependencies:
        |    - melt_eng
        |    - radical_pinyin
        |engine:
        |  filters:
        |    - simplifier@traditionalize_user
        |    - lua_filter@*search@radical_pinyin
        |    - uniquifier
        |key_binder:
        |  search: "`"
        |""".trimMargin()

    private fun patchedList(custom: String, key: String): List<String>? {
        val root = SchemaManager.yaml.parseToYamlNode(custom) as YamlMap
        val patch = root.entries.entries.single { it.key.content == "patch" }.value as YamlMap
        val list = patch.entries.entries.singleOrNull { it.key.content == key }?.value as? YamlList ?: return null
        return list.items.map { (it as YamlScalar).content }
    }

    /** 11-15 双拼辅助码：只把部件拼音那道筛选换成形码表，别的滤镜顺序不动，码表方案加进依赖一起编，再留个标记给输入法读。 */
    @Test fun auxCodeSwapsOnlyTheRadicalSearchAndAddsItsTable() {
        val parts = SpellingPatches.auxCodeParts(doublePinyinSchema, SpellingPatches.AuxCode.FLYPY)
        val custom = SpellingPatches.patch("", parts.flatMap { it.lines })!!
        assertEquals(listOf("simplifier@traditionalize_user", "lua_filter@*search@cyime_aux_flypy", "uniquifier"),
            patchedList(custom, "engine/filters"))
        assertEquals(listOf("melt_eng", "radical_pinyin", "cyime_aux_flypy"), patchedList(custom, "schema/dependencies"))
        assertTrue(custom.contains("\"${SpellingPatches.AUX_CODE_MARK}\": flypy"))
    }

    @Test fun switchingAuxTablesDoesNotPileUpDependencies() {
        val withZrm = doublePinyinSchema.replace("    - radical_pinyin\n", "    - radical_pinyin\n    - cyime_aux_zrm\n")
        val parts = SpellingPatches.auxCodeParts(withZrm, SpellingPatches.AuxCode.FLYPY)
        val custom = SpellingPatches.patch("", parts.flatMap { it.lines })!!
        assertEquals(listOf("melt_eng", "radical_pinyin", "cyime_aux_flypy"), patchedList(custom, "schema/dependencies"))
    }

    /** 关着、或者方案自己改过没有部件拼音筛选时，一行都不写，方案原样。 */
    @Test fun auxCodeOffOrUnknownSchemaWritesNothing() {
        val off = SpellingPatches.auxCodeParts(null, null)
        assertTrue(off.all { it.lines.isEmpty() })
        assertTrue(SpellingPatches.auxCodeParts(doublePinyinSchema, null).all { it.lines.isEmpty() })
        val noSearch = doublePinyinSchema.replace("    - lua_filter@*search@radical_pinyin\n", "")
        assertTrue(SpellingPatches.auxCodeParts(noSearch, SpellingPatches.AuxCode.ZRM).all { it.lines.isEmpty() })
        assertTrue(SpellingPatches.auxCodeParts("not: [yaml", SpellingPatches.AuxCode.ZRM).all { it.lines.isEmpty() })
        // 开过再关：补丁段整段拿掉，回到原文件。
        val original = "patch:\n  \"translator/enable_correction\": true\n"
        val on = SpellingPatches.patch(original, SpellingPatches.auxCodeParts(doublePinyinSchema, SpellingPatches.AuxCode.ZRM).flatMap { it.lines })!!
        assertEquals(original, SpellingPatches.patch(on, off.flatMap { it.lines }))
    }

    @Test fun auxCodeIdsAndTablesStayStable() {
        // 存的值是 id，改了旧设置就读不出来。
        assertEquals(listOf("zrm", "flypy", "shouyou", "shouyou_plus"), SpellingPatches.AuxCode.entries.map { it.id })
        assertEquals(setOf("cyime_aux_zrm", "cyime_aux_flypy", "cyime_aux_shouyou", "cyime_aux_shouyou_plus"), SpellingPatches.AuxCode.schemaIds)
        assertNull(SpellingPatches.AuxCode.of(null))
        assertNull(SpellingPatches.AuxCode.of("off"))
        assertEquals("`", SpellingPatches.AUX_CODE_TRIGGER)
    }

    /** 纠错强度（11-16）：和出厂方案一样的档不写也不读方案文件，没有这个键的方案不写，别的档写成方案补丁。 */
    @Test fun correctionStrengthIsWrittenOnlyWhenItDiffersFromTheShippedScheme() {
        val ice = "t9:\n  slip_correction_margin: 9.2\n  correction_lead_bias: ${TypoStrength.LEAD_DEFAULT.bias}\n"
        var read = 0
        assertTrue(SpellingPatches.leadLines({ read++; ice }, TypoStrength.LEAD_DEFAULT).isEmpty())
        assertEquals(0, read)
        assertEquals(listOf("\"t9/correction_lead_bias\": 99.0"), SpellingPatches.leadLines({ ice }, TypoStrength.Lead.NEVER))
        assertEquals(listOf("\"t9/correction_lead_bias\": 1.5"), SpellingPatches.leadLines({ ice }, TypoStrength.Lead.STANDARD))
        assertEquals(listOf("\"t9/correction_lead_bias\": -2.3"), SpellingPatches.leadLines({ ice }, TypoStrength.Lead.EAGER))
        // 不纠错的方案（没有 bias，也没有纠错门槛）什么都不写。
        assertTrue(SpellingPatches.leadLines({ schema }, TypoStrength.Lead.NEVER).isEmpty())
        // 14 键：方案里只有 slip_correction_margin（在默认档上调的），写和默认档的差；默认档不写（12-14 审计：原来滑条管不到 14 键）。
        val k14 = "t9:\n  slip_correction_margin: 7.0\n  slip_whole_words: true\n"
        assertTrue(SpellingPatches.leadLines({ k14 }, TypoStrength.LEAD_DEFAULT).isEmpty())
        assertEquals(listOf("\"t9/correction_lead_bias\": -0.8"), SpellingPatches.leadLines({ k14 }, TypoStrength.Lead.STANDARD))
        assertEquals(listOf("\"t9/correction_lead_bias\": 2.3"), SpellingPatches.leadLines({ k14 }, TypoStrength.Lead.CAREFUL_MORE))
        assertEquals(listOf("\"t9/correction_lead_bias\": 96.7"), SpellingPatches.leadLines({ k14 }, TypoStrength.Lead.NEVER))
        assertEquals(listOf("\"t9/correction_lead_bias\": -4.6"), SpellingPatches.leadLines({ k14 }, TypoStrength.Lead.EAGER))
        // 出厂 14 键方案真有这道门槛（防止以后改名后这条又悄悄失效）。
        val shipped14 = listOf(java.io.File("src/main/assets/rime_chinese/pinyin_14jian.schema.yaml"),
            java.io.File("app/src/main/assets/rime_chinese/pinyin_14jian.schema.yaml")).first { it.isFile }.readText()
        assertFalse(SpellingPatches.leadLines({ shipped14 }, TypoStrength.Lead.STANDARD).isEmpty())
        val nine = "t9:\n  joint_decoder: true\n  digit_edit_margin: ${TypoStrength.DIGIT_DEFAULT.margin}\n"
        assertTrue(SpellingPatches.digitLines({ nine }, TypoStrength.DIGIT_DEFAULT).isEmpty())
        assertEquals(listOf("\"t9/digit_edit_margin\": 6.0"), SpellingPatches.digitLines({ nine }, TypoStrength.Digit.STRICT))
        assertTrue(SpellingPatches.digitLines({ schema }, TypoStrength.Digit.STRICT).isEmpty())
        // 写出来是合法补丁，Rime 读到的是数。
        val custom = SpellingPatches.patch("", SpellingPatches.leadLines({ ice }, TypoStrength.Lead.EAGER))!!
        val patch = (SchemaManager.yaml.parseToYamlNode(custom) as YamlMap).entries.entries.single { it.key.content == "patch" }.value as YamlMap
        assertEquals("-2.3", (patch.entries.entries.single { it.key.content == "t9/correction_lead_bias" }.value as YamlScalar).content)
        // 存的档名认不出来时回到默认档。
        assertEquals(TypoStrength.LEAD_DEFAULT, TypoStrength.Lead.of("gone"))
        assertEquals(TypoStrength.LEAD_DEFAULT, TypoStrength.Lead.of(null))
        assertEquals(TypoStrength.DIGIT_DEFAULT, TypoStrength.Digit.of(null))
    }

    /**
     * 14 键按权重让容错读音领先（12-08 DO 出 都）：开着模糊音时写成 0，照打的词照旧第一（n/l 开着 ne 不出 了）。
     * 模糊音关着不读方案文件；方案里没有这个键（雾凇等）不写。出厂 14 键方案里有这个键。
     */
    @Test fun fuzzyPinyinTurnsTheFourteenKeyWeightLeadOff() {
        val k14 = java.io.File("src/main/assets/rime_chinese/pinyin_14jian.schema.yaml").readText()
        assertTrue(Regex("(?m)^  cyime_fuzzy_lead_margin: [1-9]").containsMatchIn(k14))
        var read = 0
        assertTrue(SpellingPatches.fuzzyLeadLines({ read++; k14 }, emptySet()).isEmpty())
        assertEquals(0, read)
        val nl = setOf(SpellingPatches.Fuzzy.NL)
        assertEquals(listOf("\"translator/cyime_fuzzy_lead_margin\": 0"), SpellingPatches.fuzzyLeadLines({ k14 }, nl))
        assertTrue(SpellingPatches.fuzzyLeadLines({ schema }, nl).isEmpty())
        val custom = SpellingPatches.patch("", SpellingPatches.fuzzyLeadLines({ k14 }, nl))!!
        val patch = (SchemaManager.yaml.parseToYamlNode(custom) as YamlMap).entries.entries.single { it.key.content == "patch" }.value as YamlMap
        assertEquals("0", (patch.entries.entries.single { it.key.content == "translator/cyime_fuzzy_lead_margin" }.value as YamlScalar).content)
    }

    /**
     * 开着模糊音时告诉引擎是用户开的（12-25）：方案自带的 fuzz/ 规则在引擎里是同一种读法，没写这个键的候选不变。
     * 关掉时这一行跟着拿掉。
     */
    @Test fun fuzzyPinyinTellsTheEngineTheUserTurnedItOn() {
        assertTrue(SpellingPatches.userFuzzyLines(emptySet()).isEmpty())
        val on = SpellingPatches.patch("", SpellingPatches.userFuzzyLines(setOf(SpellingPatches.Fuzzy.Z)))!!
        val patch = (SchemaManager.yaml.parseToYamlNode(on) as YamlMap).entries.entries.single { it.key.content == "patch" }.value as YamlMap
        assertEquals("true", (patch.entries.entries.single { it.key.content == SpellingPatches.USER_FUZZY }.value as YamlScalar).content)
        assertFalse(SpellingPatches.patch(on, emptyList())!!.contains(SpellingPatches.USER_FUZZY))
        // 出厂方案自己不能带着它。
        for (name in listOf("pinyin_14jian", "t9_pinyin", "double_pinyin_flypy_14jian"))
            assertFalse(java.io.File("src/main/assets/rime_chinese/$name.schema.yaml").readText().contains("cyime_user_fuzzy"))
    }

    /** 默认档就是出厂方案里写的数：改了一边忘了另一边，默认档的人会拿到别的强度。 */
    @Test fun defaultStrengthMatchesTheShippedSchemes() {
        val gradle = java.io.File("build-logic/tasks-chinese.gradle.kts").readText()
        assertTrue(gradle.contains("\"  correction_lead_bias: ${TypoStrength.LEAD_DEFAULT.bias}\\n\""))
        val nine = java.io.File("src/main/assets/rime_chinese/t9_pinyin.schema.yaml").readText()
        assertTrue(nine.contains("\n  digit_edit_margin: ${TypoStrength.DIGIT_DEFAULT.margin}\n"))
        assertTrue(nine.contains("\ncyime_edit_schema: cyime_digit_edit\n"))
        assertTrue(nine.contains("    - cyime_digit_edit\n    - cyime_digit_tap\n"))
    }

    /** 分类词库那一段和拼写这一段同在一个文件里：各写各的不能把对方挤来挤去，否则每次冷启动都互相重写一遍、快路走不上。 */
    @Test fun blocksOfTwoWritersStayWhereTheyAre() {
        val rules = listOf("\"translator/enable_correction\": true")
        val pack = "user_cyime_cells_26f4c5df42679b62"
        for (user in listOf("", "patch:\n  \"menu/page_size\": 7\n", "patch:\r\n  \"menu/page_size\": 7\r\n")) {
            var text = CellDictionaryRime.patch(SpellingPatches.patch(user, rules)!!, pack)
            repeat(3) {
                assertEquals(text, SpellingPatches.patch(text, rules))
                assertEquals(text, CellDictionaryRime.patch(text, pack))
            }
            // 开关变了：只换自己那一段，词库那段原样；关掉以后只剩词库那段。
            val changed = SpellingPatches.patch(text, listOf("\"translator/enable_correction\": false"))!!
            assertEquals(text.replace("enable_correction\": true", "enable_correction\": false"), changed)
            assertEquals(CellDictionaryRime.patch(user, pack), SpellingPatches.patch(changed, emptyList()))
        }
    }
}
