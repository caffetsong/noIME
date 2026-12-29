package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 统一辅助码（12-01）：键盘这边记的条件，和字表算出的“对得上的字”。引擎那边见 tools/ime_lab/host_replay/AuxCodeProbe.java。 */
class AuxCodeSessionTest {
    // 这个问题我们需要再讨论一下（全拼）：zai 结束在第 23 个字母。
    private val sentence = "zhegewentiwomenxuyaozaitaolunyixia"
    private val upToZai = sentence.substring(0, 23)

    @Test fun conditionSitsAtTheSyllableWhereAuxWasPressed() {
        val s = AuxCodeSession()
        assertTrue(s.toggle(upToZai))
        assertTrue(s.isOpen)
        assertTrue(s.add('k')); assertTrue(s.add('y'))
        assertFalse("形码最多两码", s.add('x'))
        s.close()
        assertEquals(listOf(AuxCodeSession.Condition(23, "ky")), s.conditions())
        assertEquals("23\tKY", s.spec { it.uppercase() })
        // 接着打后面的拼音，条件还在原处。
        assertFalse(s.prune(sentence))
        assertEquals(23, s.conditions().single().offset)
    }

    /** 12-13（GitHub 991）：键盘上划的笔画、展开页笔画行走同一条条件，不打开补码态，后面的字母照常是拼音，退格一笔一笔退。 */
    @Test fun swipedStrokesJoinTheSameConditionWithoutOpeningAux() {
        val s = AuxCodeSession()
        assertTrue(s.addStrokeAtEnd("zai", 'H'))
        assertTrue(s.addStrokeAtEnd("zai", 'S'))
        assertFalse(s.isOpen)
        assertEquals(listOf(AuxCodeSession.Condition(3, "HS")), s.conditions())
        assertEquals("辅 一丨", s.label())
        assertFalse(s.addStrokeAtEnd("zai", 'x'))
        assertFalse(s.addStrokeAtEnd("", 'H'))
        // 接着打下一个字：条件留在「在」上。
        assertTrue(s.addStrokeAtEnd("zaitao", 'P'))
        assertEquals(listOf(AuxCodeSession.Condition(3, "HS"), AuxCodeSession.Condition(6, "P")), s.conditions())
        assertTrue(s.backspace("zaitao"))
        assertEquals(listOf(AuxCodeSession.Condition(3, "HS")), s.conditions())
        // 「辅」开着时划的笔画加进开着的那条。
        val open = AuxCodeSession()
        assertTrue(open.toggle("zai"))
        assertTrue(open.addStrokeAtEnd("zai", 'N'))
        assertTrue(open.isOpen)
        assertEquals(listOf(AuxCodeSession.Condition(3, "N")), open.conditions())
    }

    /** 12-22 他：1.15.109 的筛法——筛第一个字，选一次清一次码，引导开着接着筛下一个字。 */
    @Test fun fromFirstFiltersTheFirstCharacterAndStaysOpenAfterEachChoice() {
        val s = AuxCodeSession()
        val input = "hcdejmtm"
        assertTrue(s.toggle(input, fromFirst = true))
        assertTrue(s.isLeadingOpen)
        assertEquals("", s.spec { it })
        assertTrue(s.add('n')); assertTrue(s.add('z'))
        assertFalse("形码最多两码", s.add('x'))
        assertEquals("^\tNZ", s.spec { it.uppercase() })
        assertEquals("辅 nz_", s.label())
        s.autoClose()
        assertTrue("打满两码不收起", s.isLeadingOpen)
        assertFalse("输入没变，条件还在", s.prune(input))
        // 26 键选掉一段，编码不变：码清空，引导还开着。
        assertTrue(s.chosen(input))
        assertTrue(s.isLeadingOpen)
        assertEquals("", s.spec { it })
        assertEquals("辅 _", s.label())
        assertTrue(s.add('r'))
        assertEquals("^\tr", s.spec { it })
        // 选完上屏：全部收起。
        assertTrue(s.prune(""))
        assertTrue(s.isEmpty)
        assertEquals("", s.label())
    }

    @Test fun fromFirstFollowsTheKeysLeftAfterANineKeyChoice() {
        val s = AuxCodeSession()
        s.toggle("4263334", fromFirst = true); s.add('H')
        assertTrue(s.chosen("3334"))
        assertTrue(s.isLeadingOpen)
        assertTrue(s.openCodesEmpty())
        assertTrue(s.add('P'))
        assertEquals("^\tP", s.spec { it })
        assertFalse(s.prune("3334"))
        // 全选完时编码空了，跟着收起。
        assertTrue(s.chosen(""))
        assertTrue(s.isEmpty)
    }

    @Test fun fromFirstBackspaceAndClose() {
        val s = AuxCodeSession()
        s.toggle("hcde", fromFirst = true); s.add('n'); s.add('z')
        assertTrue(s.backspace("hcde"))
        assertEquals("^\tn", s.spec { it })
        assertTrue(s.backspace("hcde"))
        assertTrue("码删空了，引导还开着", s.isLeadingOpen)
        assertTrue(s.backspace("hcde"))
        assertTrue(s.isEmpty)
        assertFalse("再退就是删拼音", s.backspace("hcde"))
        // 自己收起（再按一次分号、「辅」）：筛过的留到选字，选完不再接着筛。
        s.toggle("hcde", fromFirst = true); s.add('n')
        assertTrue(s.toggle("hcde", fromFirst = true))
        assertFalse(s.isOpen)
        assertEquals("^\tn", s.spec { it })
        assertTrue(s.chosen("hcde"))
        assertTrue(s.isEmpty)
    }

    @Test fun fromFirstDropsTheCodeWhenThePinyinChanges() {
        val s = AuxCodeSession()
        s.toggle("hcde", fromFirst = true); s.add('n')
        assertTrue(s.prune("hcd"))
        assertTrue("删拼音：引导还开着，码作废", s.isLeadingOpen)
        assertEquals("", s.spec { it })
        assertTrue("换成别的输入就收起", s.prune("woda"))
        assertTrue(s.isEmpty)
        // 收起之后又接着打拼音：条件跟着没了，和引擎一样。
        s.toggle("hcde", fromFirst = true); s.add('n'); s.close()
        assertTrue(s.prune("hcdej"))
        assertTrue(s.isEmpty)
    }

    /** 不用引导的条件（大写形码、划笔画、数字声调）照旧管最后一个字，能和筛第一个字同时在。 */
    @Test fun fromFirstKeepsConditionsAlreadyOnOtherCharacters() {
        val s = AuxCodeSession()
        s.addShapeAtEnd("hcde", 'r')
        s.toggle("hcde", fromFirst = true); s.add('n')
        assertEquals("^\tn\n4\tr", s.spec { it })
        assertEquals("辅 n_·r", s.label())
        s.chosen("hcde")
        assertEquals("4\tr", s.spec { it })
        // 默认的筛法一点没变：选候选不动它。
        val last = AuxCodeSession()
        last.toggle("hcde"); last.add('r')
        assertFalse(last.chosen("hcde"))
        assertEquals("4\tr", last.spec { it })
    }

    @Test fun padStaysOpenAcrossDeletingPinyin() {
        // 12-13 走查 N3：小键盘删空码后不收，删拼音后在新的结尾重开（控制器按 openCodesEmpty 决定，prune+toggle 挪位置）。
        val s = AuxCodeSession()
        assertTrue(s.toggle("shi"))
        assertTrue(s.openCodesEmpty())
        assertTrue(s.add('P'))
        assertFalse(s.openCodesEmpty())
        assertTrue(s.backspace("shi"))
        assertTrue(s.isOpen)
        assertTrue(s.openCodesEmpty())
        assertEquals("辅 _", s.label())
        // 控制器把这一下交给拼音：删成 sh，条件位置够不着，收起；再在新结尾开。
        assertTrue(s.prune("sh"))
        assertFalse(s.isOpen)
        assertFalse(s.openCodesEmpty())
        assertTrue(s.toggle("sh"))
        assertEquals(2, s.openOffset)
        // 上屏后（输入为空）全部清掉，标签为空。
        assertTrue(s.prune(""))
        assertTrue(s.isEmpty)
        assertEquals("", s.label())
    }

    @Test fun backspacePastTheConditionDropsIt() {
        val s = AuxCodeSession()
        s.toggle(upToZai); s.add('4'); s.close()
        assertTrue(s.prune(upToZai.dropLast(1)))
        assertTrue(s.isEmpty)
        // 再打回来也不会回来。
        assertFalse(s.prune(upToZai))
        assertTrue(s.isEmpty)
    }

    @Test fun changedInputBeforeTheConditionDropsIt() {
        val s = AuxCodeSession()
        s.toggle(upToZai); s.add('4'); s.close()
        assertTrue(s.prune("x" + upToZai.drop(1)))
        assertTrue(s.isEmpty)
    }

    @Test fun commitClearsEverything() {
        val s = AuxCodeSession()
        s.toggle(upToZai); s.add('H')
        assertTrue(s.prune(""))
        assertTrue(s.isEmpty)
        assertEquals("", s.label())
    }

    @Test fun backspaceRemovesAuxCodesBeforePinyin() {
        val s = AuxCodeSession()
        s.toggle(upToZai); s.add('H'); s.add('S'); s.add('3')
        assertTrue(s.backspace(upToZai))
        assertEquals("HS", s.conditions().single().codes)
        assertTrue(s.backspace(upToZai)); assertTrue(s.backspace(upToZai))
        assertTrue("退空后再退一次收起", s.backspace(upToZai))
        assertFalse(s.isOpen)
        assertFalse("没东西可退，删拼音", s.backspace(upToZai))
        // 收起的条件就在输入结尾：退格先退它。
        s.toggle(upToZai); s.add('4'); s.close()
        assertTrue(s.backspace(upToZai))
        assertTrue(s.isEmpty)
        // 数字键直接打声调（如 ma3 / ma8）：退格第一下只删声调、不删字母，第二下才返回 false 让引擎删字母。
        assertTrue(s.addToneAtEnd("ma", '3'))
        assertEquals("辅 ˇ", s.label())
        assertTrue(s.backspace("ma"))
        assertTrue(s.isEmpty)
        assertFalse(s.backspace("ma"))
        // 大写字母直接打形码（如 xiaoLD）：两码形码按退格逐码回删，两下后才返回 false 删字母。
        assertTrue(s.addShapeAtEnd("xiao", 'l'))
        assertTrue(s.addShapeAtEnd("xiao", 'd'))
        assertEquals("辅 ld", s.label())
        assertTrue(s.backspace("xiao"))
        assertEquals("辅 l", s.label())
        assertTrue(s.backspace("xiao"))
        assertTrue(s.isEmpty)
        assertFalse(s.backspace("xiao"))
        // 分号引导输满两码自动收起（如 he;dn）：第一下退格删 n 并重开补码（可立即改输 k），第二下删 d，第三下退出引导态。
        assertTrue(s.toggle("he"))
        assertTrue(s.add('d')); assertTrue(s.add('n')); s.autoClose()
        assertFalse(s.isOpen)
        assertEquals("辅 dn", s.label())
        assertTrue(s.backspace("he"))
        assertTrue("自动收起后退格重开补码，可直接改第二码", s.isOpen)
        assertEquals("辅 d_", s.label())
        assertTrue(s.backspace("he"))
        assertEquals("辅 _", s.label())
        assertTrue(s.backspace("he"))
        assertTrue(s.isEmpty)
        assertFalse(s.backspace("he"))
    }

    @Test fun toneReplacesToneAndTwoConditionsCoexist() {
        val s = AuxCodeSession()
        s.toggle(sentence.substring(0, 17)); s.add('2'); s.add('1'); s.close()
        s.toggle(upToZai); s.add('4'); s.close()
        assertEquals(listOf(AuxCodeSession.Condition(17, "1"), AuxCodeSession.Condition(23, "4")), s.conditions())
        assertEquals("辅 ˉ·ˋ", s.label())
        assertTrue(s.addToneAtEnd(upToZai, '3'))
        assertEquals("3", s.conditions().last().codes)
    }

    @Test fun labelShowsStrokesTonesAndTheOpenOne() {
        val s = AuxCodeSession()
        s.toggle(upToZai)
        assertEquals("辅 _", s.label())
        s.add('H'); s.add('N'); s.add('4')
        assertEquals("辅 一丶ˋ_", s.label())
        s.close()
        assertEquals("辅 一丶ˋ", s.label())
    }

    @Test fun emptyOpenConditionWritesNothing() {
        val s = AuxCodeSession()
        s.toggle(upToZai)
        assertEquals("", s.spec { it })
        s.close()
        assertTrue(s.isEmpty)
    }

    private fun asset(path: String): java.io.InputStream {
        val generated = File("build/generated/stroke-assets/$path")
        if (generated.isFile) return generated.inputStream()
        val file = File("src/main/assets/$path")
        return if (file.isFile) file.inputStream() else java.io.ByteArrayInputStream(ByteArray(0))
    }

    @Test fun toneTableReadsEveryReading() {
        assertEquals("在" to (1 shl 4), AuxCodeTables.parseToneLine("在\tzài"))
        assertEquals(5, AuxCodeTables.toneOf("de"))
        val bits = AuxCodeTables.parseToneLine("了\tle/liǎo")!!.second
        assertEquals((1 shl 5) or (1 shl 3), bits)
        assertNull(AuxCodeTables.parseToneLine("# 注释"))
    }

    @Test fun tonesFilterCharacters() {
        val t = AuxCodeTables.load(::asset, null)
        val fourth = t.allowed("4")!!
        assertTrue('在' in fourth && '再' in fourth && '是' in fourth)
        assertFalse('时' in fourth)
        assertNull("没选形码表时形码对不上任何字", t.allowed("ky"))
        assertNull(t.allowed(""))
    }

    @Test fun shapeTablesFilterCharacters() {
        val zrm = AuxCodeTables.load(::asset, "cyime_aux_zrm")
        assertTrue(zrm.hasShapes)
        assertTrue('好' in zrm.allowed("nz")!!)   // 自然码：女子
        val flypy = AuxCodeTables.load(::asset, "cyime_aux_flypy")
        assertTrue('我' in flypy.allowed("pd")!!)
        assertTrue('好' in flypy.allowed("nz")!!)
        // 形码 + 声调一起：3 声的 hao 留着好，4 声的号去掉。
        val both = flypy.allowed("n3")!!
        assertTrue('好' in both)
    }

    @Test fun autoTableListsTwoLetterAndFirstLetterCodes() {
        val rows = AuxCodeTables.load(::asset, "cyime_aux_flypy").autoTable().lineSequence()
            .filter { it.isNotEmpty() }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        assertTrue('再' in rows.getValue("ar"))   // 小鹤形码：再 ar
        assertTrue('再' in rows.getValue("a"))
        assertTrue(rows.keys.all { it.length in 1..2 && it.all { c -> c in 'a'..'z' } })
        assertEquals("", AuxCodeTables.load(::asset, null).autoTable())
    }

    @Test fun strokesFilterCharacters() {
        assumeTrue("笔画表是构建时生成的", File("build/generated/stroke-assets/rime_chinese/stroke.dict.yaml").isFile)
        val t = AuxCodeTables.load(::asset, null)
        assertTrue('再' in t.allowed("H")!!)
        assertFalse('再' in t.allowed("S")!!)
        assertTrue('再' in t.allowed("HS4")!!)
    }

    /** TouchPal 风格逐字笔画筛选（34269428426 diao zha tian → 刁栅添）：左到右逐字筛、选定后自动清笔画、后缀保持自由、退格先清笔画。 */
    @Test fun perCharacterStrokeFilterFlowsLeftToRightAndClearsAfterEachPick() {
        val s = AuxCodeSession()
        // Step 1: full T9 code 34269428426 (diao zha tian), swipe/tap 乛 (Z) in per-character mode
        assertTrue(s.addStroke("34269428426", 'Z', fromFirst = true))
        assertTrue(s.isLeading)
        assertFalse("stroke buttons/gestures do not lock open aux pad", s.isOpen)
        assertTrue("key-slide-only users must retain leading stroke across presses", s.strokesOnly())
        assertEquals("^\t刁", s.spec { if (it == "Z") "刁" else null })
        assertEquals("辅 乛", s.label())

        // Step 2: user selects 刁 -> remaining digits 9428426 re-segment freely as zha tian, stroke cleared
        assertTrue(s.chosen("9428426"))
        assertTrue(s.isEmpty)
        assertEquals("", s.spec { it })

        // Step 3: stroke 一 (H), then 丨 (S) for 栅 -> multi-stroke narrows first undecided syllable
        assertTrue(s.addStroke("9428426", 'H', fromFirst = true))
        assertTrue(s.addStroke("9428426", 'S', fromFirst = true))
        assertEquals("辅 一丨", s.label())
        assertEquals("^\t栅", s.spec { if (it == "HS") "栅" else null })

        // Backspace removes one stroke at a time before deleting pinyin
        assertTrue(s.backspace("9428426"))
        assertEquals("辅 一", s.label())
        assertTrue(s.addStroke("9428426", 'S', fromFirst = true))

        // Step 4: select 栅 -> remaining 8426 (tian), stroke cleared
        assertTrue(s.chosen("8426"))
        assertTrue(s.isEmpty)

        // Step 5: stroke 丶 (N) for 添 -> select 添 -> empty input resets session
        assertTrue(s.addStroke("8426", 'N', fromFirst = true))
        assertEquals("^\t添", s.spec { if (it == "N") "添" else null })
        assertTrue(s.chosen(""))
        assertTrue(s.isEmpty)
    }

    /** 逐字筛选无匹配时送私有区占位符触发明确无匹配，绝不突然放行未筛选整句，退格删去多划笔画即恢复。 */
    @Test fun perCharacterNoMatchEmitsSentinelAndRecoversOnBackspace() {
        val s = AuxCodeSession()
        assertTrue(s.addStroke("34269428426", 'Z', fromFirst = true))
        assertTrue(s.addStroke("34269428426", 'Z', fromFirst = true))
        assertEquals("^\t${AuxCodeSession.NO_MATCH_SENTINEL}", s.spec { if (it == "Z") "刁" else null })
        assertTrue(s.backspace("34269428426"))
        assertEquals("^\t刁", s.spec { if (it == "Z") "刁" else null })
    }

    /** 末字筛选模式保持原有行为：笔画挂在当前输入结尾，不因选前半段而走 leading 路径。 */
    @Test fun tailStrokeFilterKeepsExistingEndOffsetSemantics() {
        val s = AuxCodeSession()
        assertTrue(s.addStroke("diaozhatian", 'N', fromFirst = false))
        assertFalse(s.isLeading)
        assertEquals("11\t添", s.spec { if (it == "N") "添" else null })
    }

    /** 逐字筛选预编辑区着色：已确认前缀置灰、当前首个未确定音节主题强调色、后缀保持正常、无锁形图标。 */
    @Test fun leadingAuxPreeditStylesConfirmedPrefixAndActiveSyllable() {
        val text = androidx.compose.ui.graphics.Color.Black
        val accent = androidx.compose.ui.graphics.Color.Blue
        val styled = com.kingzcheung.xime.ui.keyboard.styleLeadingAuxPreedit("刁 zha tian 辅 一", text, accent)
        assertEquals("刁 zha tian 辅 一", styled.text)
        assertFalse("must not inject lock emoji", styled.text.contains("🔒"))
        // "刁" (0..1) muted gray
        assertTrue(styled.spanStyles.any { it.start == 0 && it.end == 1 && it.item.color == text.copy(alpha = 0.55f) })
        // "zha" (2..5) accent color
        assertTrue(styled.spanStyles.any { it.start == 2 && it.end == 5 && it.item.color == accent })
        // "辅 一" (11..14) accent color
        assertTrue(styled.spanStyles.any { it.start == 11 && it.end == 14 && it.item.color == accent })
    }
}
