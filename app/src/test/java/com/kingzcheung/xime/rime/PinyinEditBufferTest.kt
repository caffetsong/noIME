package com.kingzcheung.xime.rime

import org.junit.Assert.*
import org.junit.Test

class PinyinEditBufferTest {
    @Test fun nineKeyEditsPreserveManualSeparatorsButSkipAutomaticSpaces() {
        assertEquals("64" to 2, editT9Keys("ni'", 3, "delete"))
        assertEquals("64" to 2, editT9Keys("ni h", 4, "delete"))
        assertEquals("64'" to 3, editT9Keys("ni'h", 4, "delete"))
        assertEquals("64'42" to 5, editT9Keys("ni'h", 4, "2"))
        assertEquals("64426" to 2, editT9Keys("ni'hao", 3, "delete"))
    }

    @Test fun limitsEditingToPhoneticChineseModes() {
        listOf("rime_ice", "t9_pinyin", "pinyin_14jian", "double_pinyin_flypy").forEach { assertTrue(PinyinEditBuffer.supports(it)) }
        listOf("japanese", "japanese_kana", "wubi86", "english").forEach { assertFalse(PinyinEditBuffer.supports(it)) }
    }
    /** 11-22：笔画编码也能打开编辑条改；左栏选音节、逗号键分词这些拼音专用的不跟着开。 */
    @Test fun strokeCodeIsEditableButNotPinyin() {
        assertTrue(PinyinEditBuffer.supports("stroke"))
        assertTrue(PinyinEditBuffer.isStrokeCode("stroke"))
        assertFalse(PinyinEditBuffer.isStrokeCode("rime_ice"))
        assertFalse(com.kingzcheung.xime.settings.InputProfiles.describe("stroke").capabilities.editablePinyin)
    }
    @Test fun strokeCodeKeepsWildcardsAndEverySeparator() {
        assertEquals("hs*''h", PinyinEditBuffer.normalized("hs*''h", false, false, true))
        assertEquals("*h*", PinyinEditBuffer.normalized("*h*", false, false, true))
        assertEquals("hs''h", PinyinEditBuffer.normalized("hs*''h", false, false, false))
    }
    /** 编辑条跟组字区一样：组字区显示笔画时编辑条也是笔画（折是乛），关着时是字母；一个换一个，长度不变。 */
    @Test fun strokeEditorFollowsTheShownPreedit() {
        assertEquals("⼀⼁*'乛", strokeEditorText("hs*'z", "⼀⼁*'乛"))
        assertEquals("hs*'z", strokeEditorText("hs*'z", "hs*'z"))
        assertEquals("hspnz*'", strokeLetters(strokeGlyphs("hspnz*'")))
        assertEquals("hspnz".length, strokeGlyphs("hspnz").length)
    }
    /** 输入框里显示的是笔画时，点在第几个笔画上，编辑光标就在第几个字母上。 */
    @Test fun strokeHostCaretMapsGlyphsToLetters() {
        val session = PinyinEditSession(1, "stroke", "hs*h", "", "", "hs*h", 2, false)
        assertEquals(2, session.inlineOffset("⼀⼁*⼀"))
        assertEquals(3, session.editOffset("⼀⼁*⼀", 3))
        assertEquals(2, session.inlineOffset("hs*h"))
    }
    @Test fun keepsRealBoundariesAndUmlautAsV() {
        assertEquals("nv'er", PinyinEditBuffer.normalized("Nü er"))
        assertEquals("ni'hao", PinyinEditBuffer.normalized("ni hao"))
    }
    @Test fun mergingAdjacentSeparatorsPreservesTheCaret() {
        assertEquals("a'b" to 2, PinyinEditBuffer.mergeSeparators("a''b", 2))
        assertEquals("a'b" to 2, PinyinEditBuffer.mergeSeparators("a'''b", 4))
        assertEquals("a'b" to 3, PinyinEditBuffer.mergeSeparators("a'''b", 5))
        assertEquals("a'b" to 0, PinyinEditBuffer.mergeSeparators("a'b", 0))
    }
    /** 11-09 平板：ni'hao 在 ni 后面连删两下，剩下的开头分隔符显示成「‘hao」，光标在它后面也删不掉。 */
    @Test fun leadingSeparatorsLeftByDeletingAreDropped() {
        assertEquals("hao" to 0, PinyinEditBuffer.dropLeadingSeparators("'hao", 0))
        assertEquals("hao" to 0, PinyinEditBuffer.dropLeadingSeparators("''hao", 1))
        assertEquals("hao" to 2, PinyinEditBuffer.dropLeadingSeparators("'hao", 3))
        assertEquals("" to 0, PinyinEditBuffer.dropLeadingSeparators("'", 1))
        // 中间和末尾的分隔符不动。
        assertEquals("n'hao" to 1, PinyinEditBuffer.dropLeadingSeparators("n'hao", 1))
        assertEquals("ni'" to 3, PinyinEditBuffer.dropLeadingSeparators("ni'", 3))
    }
    @Test fun mapsCaretOnBothSidesOfASeparator() {
        assertEquals(2, mapCodeOffset("ni'hao", "ni'hao", 2))
        assertEquals(3, mapCodeOffset("ni'hao", "ni'hao", 3))
        assertEquals(2, mapCodeOffset("ni'hao", "nihao", 3))
        assertEquals(3, mapCodeOffset("ni''hao", "ni'hao", 4))
    }
    @Test fun engineBoundariesAreVisibleButDoNotChangeTheEditableCode() {
        val display = PinyinEditDisplay("xiugaishuru", "xiu'gai'shu'ru")
        assertEquals("xiu'gai'shu'ru", display.text)
        assertEquals(3, display.rawOffset(3))
        assertEquals(3, display.rawOffset(4))
        assertEquals(4, display.displayOffset(3))
        assertEquals(11, display.rawOffset(display.text.length))
        val explicit = PinyinEditDisplay("ni''hao", "ni'hao")
        assertEquals("ni''hao", explicit.text)
        assertEquals(4, explicit.rawOffset(4))
    }
    @Test fun incompatibleOrOldPreeditNeverRewritesRawKeys() {
        assertEquals("nih", PinyinEditDisplay("nih", "ni'hao").text)
        assertEquals("nihk", PinyinEditDisplay("nihk", "ni'hao").text)
        assertEquals("ni'426", PinyinEditBuffer.normalizedT9("ni 426"))
    }
    @Test fun nineKeyDigitsShowEngineReadingWithReversibleCaretOffsets() {
        val display = PinyinEditDisplay("ni'426", "ni'hao", true)
        assertEquals("ni'hao", display.text)
        for (i in 0..6) assertEquals(i, display.rawOffset(display.displayOffset(i)))
        assertEquals("ni'hen", PinyinEditDisplay("ni436", "ni'hen", true).text)
        // A stale reading cannot replace literal letters the user explicitly entered.
        assertEquals("ni'426", PinyinEditDisplay("ni'426", "mi'hao", true).text)
    }

    @Test fun editorKeepsItsEditableSeparatorsWhenEngineCaretChangesSegmentation() {
        assertEquals("ni'hao", PinyinEditDisplay("ni'hao", "ni h ao", includeAutomaticBoundaries = false).text)
        assertEquals("nihao", PinyinEditDisplay("nihao", "ni hao", includeAutomaticBoundaries = false).text)
        assertEquals("你ni'hao", pinyinPreviewText("你ni hao"))
        assertEquals("xiu'gai'shu'ru", pinyinPreviewText("xiu gai shu ru"))
        assertEquals("ni'hao", editablePreeditText("ni hao", "double_pinyin_flypy", false))
        assertEquals("ni hao", editablePreeditText("ni hao", "double_pinyin_flypy", true))
        assertEquals("ni hao", editablePreeditText("ni hao", "english", false))
        // 带原始输入时按它分自动、手动（12-06）：自动是空格，手动是 '。
        assertEquals("ni hao", editablePreeditText("ni hao", "rime_ice", false, "nihao"))
        assertEquals("xi'an", editablePreeditText("xi an", "rime_ice", false, "xi'an"))
    }

    @Test fun nineKeyCaretInsideTheReadingMapsToTheKeysBeforeIt() {
        // xu'yao|jia'ge: candidates must cover the five keys of xu yao, not the whole code.
        val text = "xu'yao'jia'ge"
        assertEquals(5, codeKeysBefore(text, 6))
        assertEquals(5, codeKeysBefore(text, 7))
        assertEquals(5, offsetAfterCodeKeys("9892654243", 5))
        // Manual delimiters in the code are skipped both ways; the caret stays before them.
        assertEquals(5, offsetAfterCodeKeys("98926'54243", 5))
        assertEquals(6, offsetAfterCodeKeys(text, codeKeysBefore("98926'54243", 5)))
        assertEquals(0, offsetAfterCodeKeys("9892654243", codeKeysBefore(text, 0)))
        assertEquals(10, offsetAfterCodeKeys("9892654243", codeKeysBefore(text, text.length)))
        assertEquals(text.length, offsetAfterCodeKeys(text, 99))
    }

    @Test fun keysLeftAfterAPartialChoiceKeepTheReadingTheUserSaw() {
        // xu'ya|o'jia'ge: 需 takes xu, the rest still reads yao jia ge; 呀 then leaves o jia ge.
        assertEquals("yao jia ge", dropReadingKeys("xu yao jia ge", 2))
        assertEquals("ao jia ge", dropReadingKeys("xu yao jia ge", 3))
        assertEquals("o jia ge", dropReadingKeys("yao jia ge", 2))
        assertEquals("", dropReadingKeys("xu yao", 5))
    }

    @Test fun doublePinyinTapInTheInputBoxMovesTheEditCaretToThoseKeys() {
        // 11-08: 小鹤双拼, tapping after shuang and deleting removed the last key instead.
        val session = PinyinEditSession(1, "double_pinyin_flypy", "ulpb", "", "", "ulpb", 4, false)
        assertEquals(2, session.editOffset("shuang pin", 6))
        assertEquals(2, session.editOffset("shuang'pin", 7))
        assertEquals(4, session.editOffset("shuang'pin", 10))
        assertEquals(6, session.copy(caret = 2).inlineOffset("shuang'pin"))
        val confirmed = PinyinEditSession(1, "double_pinyin_flypy", "nihcul", "nihc", "你好", "ul", 2, false)
        assertEquals(0, confirmed.editOffset("你好shuang", 2))
        assertEquals(2, confirmed.editOffset("你好shuang", 8))
        // Full pinyin keeps its own one-to-one path; unrelated text is still rejected.
        assertNull(PinyinEditSession(1, "rime_ice", "ulpb", "", "", "ulpb", 4, false).editOffset("shuang'pin", 6))
        assertNull(session.editOffset("ni'hao", 2))
    }

    @Test fun microsoftDoublePinyinSemicolonStaysInTheEditableCode() {
        // #365: 微软双拼 p;vg（凭证）里的分号被当成不认识的字符，前面的 p 改不了。
        assertEquals("p;vg", PinyinEditBuffer.normalized("p;vg", false, true))
        assertEquals("p;'vg", PinyinEditBuffer.normalized("p; vg", false, true))
        assertEquals("pvg", PinyinEditBuffer.normalized("p;vg", false, false))
        assertTrue(PinyinEditBuffer.keepsSemicolon("double_pinyin_mspy"))
        assertFalse(PinyinEditBuffer.keepsSemicolon("rime_ice"))
        // 编码里的分号也能对上输入框里显示的全拼，点 ping 后面落在 p; 后面。
        val session = PinyinEditSession(1, "double_pinyin_mspy", "p;vg", "", "", "p;vg", 4, false)
        assertEquals(2, session.editOffset("ping'zheng", 4))
        assertEquals(0, session.editOffset("ping'zheng", 0))
    }

    /** 点屏上拼音打开编辑：按「点在第几个字母后面」对位置，带声调、空格、隔音符、汉字前缀都不影响（11-23）。 */
    @Test fun shownPreeditLettersMapBackToTheCode() {
        assertEquals(5, preeditLettersBefore("wǒ'men shi", 7))
        assertEquals(0, preeditLettersBefore("我们 shi", 3))
        assertEquals("跳过前面选好的汉字", 3, offsetAfterPreeditLetters("我们 shi hao", 0))
        assertEquals(6, offsetAfterPreeditLetters("我们 shi hao", 3))
        assertEquals(10, offsetAfterPreeditLetters("wo men shi", 99))
        assertFalse(isPreeditLetter('|'))
        assertFalse(isPreeditLetter('\u200B'))
        assertTrue(isPreeditLetter(';'))
        assertTrue(isPreeditLetter('7'))
    }

    /**
     * 12-06 他：九键 zheduima 光标在中间时编码条不分割。「用空格表示自动分割，分词号表示手动分割，后者占用删除」。
     * 编辑条按引擎读音找自动分割画成空格，缓冲里只有手动分词号。
     */
    @Test fun editorShowsAutomaticBreaksAsSpacesAndKeepsManualSeparators() {
        fun t9(a: Char, b: Char) = t9KeyOf(a) == t9KeyOf(b)
        val breaks = automaticEditBreaks("zheduima", "zhe dui ma", ::t9)
        assertEquals(listOf(3, 6), breaks)
        val shown = PreeditEditorText("zheduima", breaks)
        assertEquals("zhe dui ma", shown.text)
        // 光标在 dui 后面：画在空格前，紧贴 i；点空格两边都落在同一个键位上。
        assertEquals(7, shown.displayOffset(6))
        assertEquals(6, shown.rawOffset(7))
        assertEquals(6, shown.rawOffset(8))
        assertEquals(10, shown.displayOffset(8))
        // 还没换成字母的数字也对得上。
        assertEquals(listOf(3, 6), automaticEditBreaks("94338462", "zhe dui ma", ::t9))
        // 手动分词号在缓冲里，不再算自动；引擎把它画成空格也一样。
        assertEquals(listOf(6), automaticEditBreaks("zhe'duima", "zhe'dui ma", ::t9))
        assertEquals(listOf(6), automaticEditBreaks("zhe'duima", "zhe dui ma", ::t9))
        assertEquals("zhe'dui ma", PreeditEditorText("zhe'duima", listOf(6)).text)
        // 读音和键数对不上（纠错、截短）时不画，不猜。
        assertEquals(emptyList<Int>(), automaticEditBreaks("zheduima", "zhe dui m", ::t9))
        // 14 键：显示层把自动分割也画成 '，缓冲里没有 ' 的位置都是自动分割。
        fun k14(a: Char, b: Char) = groupRepresentative(a, merged14Groups) == groupRepresentative(b, merged14Groups)
        assertEquals(listOf(3, 6), automaticEditBreaks("zheduima", "zhe'dui'ma", ::k14))
        assertEquals(listOf(6), automaticEditBreaks("zhe'duima", "zhe'dui'ma", ::k14))
        // 九键双拼：双拼键每个字之间都有 '，读音里空格是自动、' 是手动。
        assertEquals(listOf(2, 4), t9DoublePinyinEditBreaks("ve'dv'ma", "zhe dui ma"))
        assertEquals(listOf(4), t9DoublePinyinEditBreaks("ve'dv'ma", "zhe'dui ma"))
    }

    /** 26 键在 zhe dui|ma 中间改键：Rime 读成 zhe duima（光标后原样），光标后的分界沿用改之前的。 */
    @Test fun letterLayoutEditInsideTheCodeKeepsBreaksAfterTheCaret() {
        // 删掉 dui 的 i：光标前用新读音（zhe du），光标后 ma 前的分界从 6 挪到 5。
        assertEquals(listOf(3, 5), mergeEditBreaks(listOf(3), listOf(3, 6), "zheduima", 6, "zhedu" + "ma", 5))
        // 插一个手动分词号：那里不再算自动分割。
        assertEquals(listOf(3), mergeEditBreaks(listOf(3), listOf(3, 6), "zheduima", 6, "zhedui'ma", 7))
        // 光标在分界上删掉 e：zhe 和 dui 之间的分界跟着挪到 zh 后面。
        assertEquals(listOf(2, 5), mergeEditBreaks(emptyList(), listOf(3, 6), "zheduima", 3, "zhduima", 2))
        // 在 zhe 里插键：后面的分界整体往后挪一个键。
        assertEquals(listOf(4, 7), mergeEditBreaks(emptyList(), listOf(3, 6), "zheduima", 2, "zhxeduima", 3))
        // 14 键（12-07 平板 f6 zhedu| ma）：显示用的读音在光标在中间时就是缓冲本身，没分割；
        // 按 Rime 原始读音找（合并键是大写原码），光标前的 zhe 后面照样有分割。
        fun k14(a: Char, b: Char) = groupRepresentative(a, merged14Groups) == groupRepresentative(b, merged14Groups)
        assertEquals(emptyList<Int>(), automaticEditBreaks("zheduma", "zheduma", ::k14))
        val fresh = automaticEditBreaks("zheduma", "ZGE DU mA", ::k14)
        assertEquals(listOf(3, 5), fresh)
        assertEquals(listOf(3, 5), mergeEditBreaks(fresh, listOf(3, 6), "zheduima", 6, "zheduma", 5))
        assertEquals("zhe du ma", PreeditEditorText("zheduma", listOf(3, 5)).text)
    }

    /** 手动分词号占一次删除；自动分割不在缓冲里，退格删的是它前面的字母。 */
    @Test fun backspaceDeletesManualSeparatorButNeverAnAutomaticBreak() {
        assertEquals("94338462" to 3, editT9Keys("zhe'duima", 4, "delete"))
        assertEquals("9433862" to 5, editT9Keys("zheduima", 6, "delete"))
    }

    /** 字母键盘的气泡同样：按原始输入里手动 ' 的位置分，自动分割画空格（12-06）。 */
    @Test fun letterLayoutPreeditMarksManualSeparatorsFromTheInput() {
        fun same(a: Char, b: Char) = a.lowercaseChar() == b.lowercaseChar()
        assertEquals("zhe dui ma", markPreeditSeparators("zhe'dui'ma", "zheduima", ::same))
        assertEquals("xi'an", markPreeditSeparators("xi an", "xi'an", ::same))
        assertEquals("zhe'dui ma", markPreeditSeparators("zhe'dui ma", "zhe'duima", ::same))
        assertEquals("末尾的分词号照原样", "zhe'", markPreeditSeparators("zhe'", "zhe'", ::same))
        assertEquals("这对 ma'ya", markPreeditSeparators("这对 ma'ya", "zheduima'ya", ::same))
        // 双拼显示全拼：字母和键对不上，返回 null，照旧显示。
        assertNull(markPreeditSeparators("zhe'dui'ma", "vedvma", ::same))
        // 14 键：读音字母和合并键按组对。
        fun k14(a: Char, b: Char) = groupRepresentative(a, merged14Groups) == groupRepresentative(b, merged14Groups)
        assertEquals("zhe'dui ma", markPreeditSeparators("zhe'dui'ma", "ZHE'DUIMA".lowercase(), ::k14))
    }

    /** 14 键与九键在改字后读音字母变化、或宿主带不间断空格时，输入框内光标映射仍与编辑缓冲逐位对齐。 */
    @Test fun merged14AndT9InlineCaretMapsAcrossMergedLetterChangesAndNbsp() {
        val k14Session = PinyinEditSession(
            inputSessionId = 1L,
            schemaId = "pinyin_14jian",
            expectedInput = "zhe",
            protectedInput = "",
            protectedText = "",
            text = "xgr",
            caret = 2,
            isT9 = false,
        )
        assertEquals(2, k14Session.inlineOffset("zhe"))
        assertEquals(2, k14Session.editOffset("zhe", 2))

        val nbspSession = PinyinEditSession(
            inputSessionId = 1L,
            schemaId = "rime_ice",
            expectedInput = "nihaoshijian",
            protectedInput = "nihao",
            protectedText = "你好",
            text = "shijian",
            caret = 3,
            isT9 = false,
        )
        assertEquals(5, nbspSession.inlineOffset("你好shi\u00A0jian"))
        assertEquals(3, nbspSession.editOffset("你好shi\u00A0jian", 5))
    }

    /** 合并键局部改词确认态 C++ 返回纯拼音时，不再把已确认汉字重复拼到前面。 */
    @Test fun resolveMergedPreeditPrefixDropsStaleHanziWhenPreeditIsPurePinyin() {
        assertEquals(2 to "明天", resolveMergedPreeditPrefix("明天qu", 2, "明天"))
        assertEquals(0 to "", resolveMergedPreeditPrefix("ming tian qu", 4, "明天去"))
        assertEquals(0 to "", resolveMergedPreeditPrefix("ming tian", 0, ""))
    }

    /** 「拼音用分词号分隔」（12-18）：默认关保留自动空格；打开后全拼/双拼/14 键/九键用 ' 分隔，英文/西文/非拼音不变。 */
    @Test fun apostropheSeparatorOptionAppliesToPinyinLayoutsAndSkipsNonPinyin() {
        assertEquals("zhe'dui'ma", editablePreeditText("zhe dui ma", "rime_ice", false, "zheduima", apostropheSeparator = true))
        assertEquals("zhe'dui'ma", editablePreeditText("zhe'dui ma", "rime_ice", false, "zhe'duima", apostropheSeparator = true))
        assertEquals("zhe'dui'ma", editablePreeditText("zhe dui ma", "pinyin_14jian", false, "zheduima", apostropheSeparator = true))
        assertEquals("p;'vg", editablePreeditText("p; vg", "double_pinyin_mspy", false, "p;vg", apostropheSeparator = true))
        assertEquals("ni|'hao", editablePreeditText("ni| hao", "rime_ice", false, "nihao", apostropheSeparator = true))
        assertEquals("ni'hao'6", editablePreeditText("ni hao 6", "t9_pinyin", false, "644266", apostropheSeparator = true))
        assertEquals("ni'gan'ma", editablePreeditText("ni gan'ma", "t9_pinyin", false, "64426'62", apostropheSeparator = true))
        assertEquals("你好 shi'jie", editablePreeditText("你好 shi jie", "rime_ice", false, "shijie", apostropheSeparator = true))
        // 反例：英文、英文单词、西文模式、笔画与辅助码后缀都不改。
        assertEquals("hello world", editablePreeditText("hello world", "english", false, "hello world", apostropheSeparator = true))
        assertEquals("hello world", editablePreeditText("hello world", "english_words", false, "hello world", apostropheSeparator = true))
        assertEquals("ni hao", editablePreeditText("ni hao", "rime_ice", true, "nihao", apostropheSeparator = true))
        assertEquals("ni'hao 辅 ky", pinyinPreviewText("ni hao 辅 ky"))
        // 编辑条开分词号：自动分割画成 ' 但仍不在缓冲里，光标与点按偏移照旧不占删除。
        val shown = PreeditEditorText("zheduima", listOf(3, 6), separator = '\'')
        assertEquals("zhe'dui'ma", shown.text)
        assertEquals(7, shown.displayOffset(6))
        assertEquals(6, shown.rawOffset(7))
        assertEquals(6, shown.rawOffset(8))
        assertEquals("zhe'dui'ma", PreeditEditorText("zhe'duima", listOf(6), separator = '\'').text)
    }

    /**
     * 12-25 反馈：输入 hobgmeng 移光标删 b 改 n 为 hongmeng 后，不能保留旧的 hon g 分割。
     * 改码后用引擎整串读音重算自动分割，且光标移回末尾（未改字）也按整串读音刷新，仅在中间挪光标时保留旧分界。
     */
    @Test fun fixingMidWordTypoRecomputesFullAutomaticBreaksWithoutStaleSpace() {
        fun same(a: Char, b: Char) = a.lowercaseChar() == b.lowercaseChar()
        // 1. 初始输入 hobgmeng（例如切成 ho b g meng -> [2, 3, 4]）
        val initialBreaks = automaticEditBreaks("hobgmeng", "ho b g meng", ::same)
        assertEquals(listOf(2, 3, 4), initialBreaks)
        // 2. 光标移到 b 后（3）：未改码且不在末尾，fullBreaks 为 null，保留旧分界
        val movedToB = resolveLetterEditBreaks(
            changed = false, fullBreaks = null, oldBreaks = initialBreaks,
            oldText = "hobgmeng", oldCaret = 8, text = "hobgmeng", caret = 3,
        ) { error("caret move inside code should not query fallback") }
        assertEquals(listOf(2, 3, 4), movedToB)
        // 3. 删 b -> hogmeng（光标 2），引擎整串读音 ho g meng -> [2, 3]
        val afterDeleteB = resolveLetterEditBreaks(
            changed = true,
            fullBreaks = automaticEditBreaks("hogmeng", "ho g meng", ::same),
            oldBreaks = movedToB, oldText = "hobgmeng", oldCaret = 3, text = "hogmeng", caret = 2,
        ) { emptyList() }
        assertEquals(listOf(2, 3), afterDeleteB)
        assertEquals("ho g meng", PreeditEditorText("hogmeng", afterDeleteB).text)
        // 4. 补 n -> hongmeng（光标仍在 3），引擎整串读音 hong meng -> [4]，hong 合并为一音节，中间无空格
        val afterInsertN = resolveLetterEditBreaks(
            changed = true,
            fullBreaks = automaticEditBreaks("hongmeng", "hong meng", ::same),
            oldBreaks = afterDeleteB, oldText = "hogmeng", oldCaret = 2, text = "hongmeng", caret = 3,
        ) { emptyList() }
        assertEquals(listOf(4), afterInsertN)
        val shownMid = PreeditEditorText("hongmeng", afterInsertN)
        assertEquals("hong meng", shownMid.text)
        assertEquals(3, shownMid.displayOffset(3))
        // 5. 光标移回末尾（changed = false，引擎已回到末尾给出整串读音 hong meng）：即使曾残留 [3, 4] 也会立即刷新为 [4]
        val recoveredAtEnd = resolveLetterEditBreaks(
            changed = false,
            fullBreaks = automaticEditBreaks("hongmeng", "hong meng", ::same),
            oldBreaks = listOf(3, 4), oldText = "hongmeng", oldCaret = 3, text = "hongmeng", caret = 8,
        ) { emptyList() }
        assertEquals(listOf(4), recoveredAtEnd)
        assertEquals("hong meng", PreeditEditorText("hongmeng", recoveredAtEnd).text)
        // 6. 反例：手动分词号保留，不额外插自动空格；单音节 hong 整串无分界 -> 空列表
        assertEquals(
            emptyList<Int>(),
            resolveLetterEditBreaks(
                changed = true,
                fullBreaks = automaticEditBreaks("hong'meng", "hong meng", ::same),
                oldBreaks = listOf(3, 4), oldText = "hongmeng", oldCaret = 4, text = "hong'meng", caret = 5,
            ) { emptyList() },
        )
        assertEquals(
            emptyList<Int>(),
            resolveLetterEditBreaks(
                changed = true,
                fullBreaks = automaticEditBreaks("hong", "hong", ::same),
                oldBreaks = listOf(3), oldText = "hobg", oldCaret = 2, text = "hong", caret = 3,
            ) { emptyList() },
        )
        // 7. 兜底：若改码未拿到整串读音（fullBreaks == null），仍回退 mergeEditBreaks 保留光标后分界
        assertEquals(
            listOf(3, 5),
            resolveLetterEditBreaks(
                changed = true, fullBreaks = null, oldBreaks = listOf(3, 6),
                oldText = "zheduima", oldCaret = 6, text = "zheduma", caret = 5,
            ) { listOf(3) },
        )
    }
}
