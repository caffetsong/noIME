package com.kingzcheung.xime.service

import com.kingzcheung.xime.rime.AuxCodeSession
import com.kingzcheung.xime.rime.AuxCodeTables
import com.kingzcheung.xime.rime.merged14Groups
import com.kingzcheung.xime.settings.CustomKeyboardLayout
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.EngineProfile
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.InputMode
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.InputScheme
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DirectAuxCodeTest {
    private val flypy = "cyime_aux_flypy"
    private val profile = InputProfile(InputLanguage.CHINESE, InputScheme.DOUBLE_PINYIN, InputLayout.QWERTY,
        EngineProfile.Rime(DoublePinyinScheme.FLYPY.id))

    @Test fun directCodesBelongOnlyToNativeDoublePinyinWithAShapeTable() {
        assertEquals(DirectAuxLayout(flypy, emptyList(), false), DirectAuxLayout.resolve(profile, flypy))
        assertNull(DirectAuxLayout.resolve(profile, null))
        assertNull(DirectAuxLayout.resolve(profile.copy(scheme = InputScheme.PINYIN), flypy))
        assertNull(DirectAuxLayout.resolve(profile.copy(layout = InputLayout.T9), flypy))
        assertNull(DirectAuxLayout.resolve(profile.copy(mode = InputMode.HANDWRITING), flypy))
        assertNull(DirectAuxLayout.resolve(profile.copy(language = InputLanguage.ENGLISH), flypy))
        val imported = profile.copy(engineProfile = EngineProfile.Rime("wanxiang_pro"))
        assertNull(DirectAuxLayout.resolve(imported, flypy))
        assertNull(DirectAuxLayout.resolve(imported.copy(scheme = InputScheme.EXTERNAL), flypy))
        assertTrue(DirectAuxLayout.resolve(profile.copy(layout = InputLayout.MERGED14,
            engineProfile = EngineProfile.Rime(DoublePinyinScheme.k14Id(DoublePinyinScheme.FLYPY.id))), flypy)!!.fourteen)
    }

    /** 12-13 全拼直接辅助：只在本机全拼 26 键、开了开关时有，表头 #qp；默认关、合并键、双拼开关都不影响它。 */
    @Test fun fullPinyinDirectCodesOnlyWhenItsOwnSwitchIsOn() {
        val pinyin = InputProfile(InputLanguage.CHINESE, InputScheme.PINYIN, InputLayout.QWERTY, EngineProfile.Rime("rime_ice"))
        assertNull(DirectAuxLayout.resolve(pinyin, flypy))
        assertEquals(DirectAuxLayout(flypy, emptyList(), false, fullPinyin = true),
            DirectAuxLayout.resolve(pinyin, flypy, doublePinyin = false, fullPinyin = true))
        assertNull(DirectAuxLayout.resolve(pinyin.copy(layout = InputLayout.MERGED14), flypy, fullPinyin = true))
        assertNull(DirectAuxLayout.resolve(pinyin.copy(layout = InputLayout.T9), flypy, fullPinyin = true))
        assertNull(DirectAuxLayout.resolve(pinyin, null, fullPinyin = true))
        // 全拼开关不让双拼直接辅助跟着开；双拼开关关了双拼就没有。
        assertNull(DirectAuxLayout.resolve(profile, flypy, doublePinyin = false, fullPinyin = true))
        assertFalse(DirectAuxLayout.resolve(profile, flypy, fullPinyin = true)!!.fullPinyin)
        val data = AuxCodeTables.directTable({ path -> File("src/main/assets", path).inputStream() },
            flypy, emptyList(), false, fullPinyin = true).toString(Charsets.UTF_8)
        assertTrue(data.startsWith("#qp\n"))
        assertTrue('小' in rows(data).getValue("ld"))
    }

    private fun rows(table: String): Map<String, String> = table.lineSequence().filter { '\t' in it }
        .associate { it.substringBefore('\t') to it.substringAfter('\t') }

    @Test fun realFlypyShapeTableSuppliesDvyAndDvycWithoutLoadingStrokesOrTones() {
        assertEquals("dv", DoublePinyinScheme.FLYPY.code("dui"))
        assertEquals("he", DoublePinyinScheme.FLYPY.code("he"))
        val data = AuxCodeTables.directTable({ path ->
            assertEquals("rime_chinese/cyime_aux_flypy.dict.yaml", path)
            File("src/main/assets", path).inputStream()
        }, flypy, emptyList(), false)
        val map = rows(data.toString(Charsets.UTF_8))
        assertTrue('对' in map.getValue("y"))
        assertTrue('对' in map.getValue("yc"))
        assertTrue('鹤' in map.getValue("d"))
        assertTrue('鹤' in map.getValue("dn"))
        assertTrue('小' in map.getValue("ld"))
        assertTrue('括' in map.getValue("fk"))
        assertFalse('对' in map.getValue("t"))
        assertFalse(map.containsKey("T"))
    }

    @Test fun directEnabledDefaultsOnWhenShapeTableIsAlreadySelectedAndHonorsExplicitOff() {
        val backing = HashMap<String, Any?>()
        val prefs = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "contains" -> backing.containsKey(args[0] as String)
                "getString" -> (backing[args[0] as String] as? String) ?: (args[1] as? String)
                "getBoolean" -> (backing[args[0] as String] as? Boolean) ?: (args[1] as Boolean)
                else -> error("Unexpected call: ${method.name}")
            }
        } as android.content.SharedPreferences

        assertFalse(AuxCodeController.directEnabled(prefs))
        assertFalse(AuxCodeController.semicolonEnabled(prefs))
        assertFalse(AuxCodeController.strokeEnabled(prefs))
        assertFalse(AuxCodeController.toneEnabled(prefs))
        // 已选形码表但尚未写过 aux_code_auto / aux_code_semicolon 的老配置：默认开启双拼直接辅助与分号引导，不强绑笔画/声调或中排分号键。
        backing[com.kingzcheung.xime.settings.SpellingPatches.AUX_CODE_KEY] = "flypy"
        assertTrue(AuxCodeController.directEnabled(prefs))
        assertTrue(AuxCodeController.semicolonEnabled(prefs))
        assertFalse(AuxCodeController.strokeEnabled(prefs))
        assertFalse(AuxCodeController.toneEnabled(prefs))
        // 旧版合并开关 aux_code_enabled=true 升级后兼容拆分为笔画与声调各自可独立关闭。
        backing[AuxCodeController.ENABLED_KEY] = true
        assertTrue(AuxCodeController.strokeEnabled(prefs))
        assertTrue(AuxCodeController.toneEnabled(prefs))
        backing[AuxCodeController.TONE_KEY] = false
        assertTrue(AuxCodeController.strokeEnabled(prefs))
        assertFalse(AuxCodeController.toneEnabled(prefs))
        // 左右手对称数字声调映射：1–5 与 6–9、0 对称对应 1–5 声。
        assertEquals("12345", "12345".mapNotNull(AuxCodeController::toneOfDigit).joinToString(""))
        assertEquals("12345", "67890".mapNotNull(AuxCodeController::toneOfDigit).joinToString(""))
        assertNull(AuxCodeController.toneOfDigit('a'))
        // 用户手动关掉双拼直接辅助后必须保持关闭。
        backing[AuxCodeController.AUTO_KEY] = false
        assertFalse(AuxCodeController.directEnabled(prefs))
        // 手动重新打开后恢复开启。
        backing[AuxCodeController.AUTO_KEY] = true
        assertTrue(AuxCodeController.directEnabled(prefs))
    }

    /** 筛第一个字时：在候选里挑的键不收起引导；回车、标点等别的键照旧收起。 */
    @Test fun pickingACandidateKeepsTheFirstCharacterGuideOpen() {
        for (key in listOf("space", "1", "9")) assertTrue(key, AuxCodeController.picksCandidate(key, null))
        assertTrue(AuxCodeController.picksCandidate("", android.view.KeyEvent.KEYCODE_PAGE_DOWN))
        for (key in listOf("enter", ",", "。", "A")) assertFalse(key, AuxCodeController.picksCandidate(key, null))
        assertFalse(AuxCodeController.picksCandidate("enter", android.view.KeyEvent.KEYCODE_ENTER))
    }

    @Test fun strokeDirectTableSuppliesDepAndDepsForDeWhenNoSeparateShapeTableIsChosen() {
        assertEquals("de", DoublePinyinScheme.SHOUDAO.code("de"))
        val strokeFile = File("build/generated/stroke-assets/rime_chinese/stroke.dict.yaml")
            .takeIf { it.isFile } ?: File(".gradle/stroke-data").listFiles()?.firstOrNull { it.name.endsWith(".stroke.dict.yaml") }
        if (strokeFile != null) {
            val data = AuxCodeTables.directTable({ strokeFile.inputStream() },
                AuxCodeController.STROKE_DIRECT_SCHEMA, emptyList(), false)
            val map = rows(data.toString(Charsets.UTF_8))
            assertTrue('的' in map.getValue("p"))
            assertTrue('的' in map.getValue("ps"))
        }
    }

    private val tiny = AuxCodeTables(mapOf("对" to 16, "台" to 4, "云" to 4), emptyMap(),
        mapOf("对" to listOf("yc"), "台" to listOf("tc"), "云" to listOf("yv", "yc")))

    @Test fun merged19And18AcceptBothSidesOnTapAndOneSideOnSwipe() {
        val nineteen = listOf("q", "e", "t", "a", "g", "c", "b").fold(CustomKeyboardLayout.fresh()) { l, k -> l.merge(k) }
        for ((size, layout) in listOf(19 to nineteen, 18 to nineteen.merge("u"))) {
            assertEquals(size, layout.rows.flatten().size)
            assertEquals("dct", layout.encode("dvy"))
            val map = rows(tiny.autoTable(layout.mergedGroups))
            assertEquals("对台云", map["t"])
            assertEquals("台", map["T"])
            assertEquals("对云", map["y"])
            assertEquals("对台云", map["tc"])
            assertEquals("云", map["tv"])
            assertEquals("对云", map["yC"])
            assertNull(map["Tv"])
        }
    }

    @Test fun fourteenUsesCapitalTForThePairAndLowercaseForExactLetters() {
        val text = tiny.autoTable(merged14Groups, fourteen = true)
        assertTrue(text.startsWith("#14\n"))
        val map = rows(text)
        assertEquals("对台云", map["T"])
        assertEquals("台", map["t"])
        assertEquals("对云", map["y"])
        assertEquals("对台云", map["TC"])
    }

    @Test fun indirectMergedCodeKeepsTheSelectedPositionAndCanBeDeletedSeparately() {
        val session = AuxCodeSession()
        val pairs = listOf("ty", "cv")
        session.toggle("dv")
        assertTrue(session.add(AuxCodeSession.mergedShape('t')))
        assertEquals("辅 t_", session.label())
        assertEquals("2\t对台云", session.spec { tiny.allowed(it, pairs) })
        assertTrue(session.add('v'))
        assertEquals(2, session.shapeCount())
        assertEquals("2\t云", session.spec { tiny.allowed(it, pairs) })
        assertTrue(session.backspace("dv"))
        assertEquals("2\t对台云", session.spec { tiny.allowed(it, pairs) })
        assertTrue(session.backspace("dv"))
        assertTrue(session.add('t'))
        assertEquals("2\t台", session.spec { tiny.allowed(it, pairs) })
        session.close()
        session.prune("dvyi")
        assertEquals("2\t台", session.spec { tiny.allowed(it, pairs) })
        session.prune("d")
        assertTrue(session.isEmpty)
    }

    @Test fun shapeAuxSupportsBothFullPinyinAndDoublePinyinWhileDirectStaysDoublePinyinOnly() {
        val fullQwerty = InputProfile(InputLanguage.CHINESE, InputScheme.PINYIN, InputLayout.QWERTY, EngineProfile.Rime("rime_ice"))
        val full14 = InputProfile(InputLanguage.CHINESE, InputScheme.PINYIN, InputLayout.MERGED14, EngineProfile.Rime("rime_ice_k14"))
        val fullT9 = InputProfile(InputLanguage.CHINESE, InputScheme.PINYIN, InputLayout.T9, EngineProfile.Rime("t9_pinyin"))
        assertTrue(AuxCodeController.shapeAuxSupports(fullQwerty))
        assertTrue(AuxCodeController.shapeAuxSupports(full14))
        assertTrue(AuxCodeController.shapeAuxSupports(profile))
        assertFalse(AuxCodeController.shapeAuxSupports(fullT9, hardwareConnected = false))
        assertTrue(AuxCodeController.shapeAuxSupports(fullT9, hardwareConnected = true))
        // 无引导直接拆码仅限双拼：全拼不能触发四键直接拆码。
        assertNull(DirectAuxLayout.resolve(fullQwerty, flypy))
        assertNull(DirectAuxLayout.resolve(full14, flypy))
        assertNotNull(DirectAuxLayout.resolve(profile, flypy))
    }

    @Test fun uppercaseShapeAtEndDoesNotSwallowNextLowercaseSyllableAndDeletesCleanly() {
        val session = AuxCodeSession()
        assertTrue(session.addShapeAtEnd("xiao", 'y'))
        assertFalse(session.isOpen)
        assertEquals(1, session.shapeCountAtEnd("xiao"))
        assertEquals("辅 y", session.label())
        assertTrue(session.addShapeAtEnd("xiao", 'c'))
        assertEquals(2, session.shapeCountAtEnd("xiao"))
        assertEquals("辅 yc", session.label())
        // 同一音节最多 2 个形码，第 3 个大写字母不吞。
        assertFalse(session.addShapeAtEnd("xiao", 'v'))
        // 退格逐码回删形码，再退才删拼音；继续打下一字小写音节时保留首字条件。
        assertTrue(session.backspace("xiao"))
        assertEquals("辅 y", session.label())
        session.prune("xiaopeng")
        assertEquals("4\t对云", session.spec { tiny.allowed(it, emptyList()) })
    }
}
