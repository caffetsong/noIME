package com.kingzcheung.xime.settings

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/** #160：写明双拼的导入方案也能用自建合并键布局。 */
class ImportedDoublePinyinLayoutTest {
    private val layout = "custom_pinyin_" + "3".repeat(32)

    @After fun clear() = InputProfiles.updateInstalled(emptyList())

    private fun schema(header: String, alphabet: String = "zyxwvutsrqponmlkjihgfedcba") = """
        |schema:
        |  schema_id: imported_sp
        |  name: 导入双拼
        |$header
        |speller:
        |  alphabet: $alphabet
        |  algebra:
        |    __include: imported_algebra:/flypy
        |""".trimMargin()

    @Test fun explicitDoublePinyinRemainsSupportedWithoutEngineMetadata() {
        val found = DoublePinyinSchemes.importedLayoutSource("imported_sp",
            schema("  language: zh\n  input_scheme: double_pinyin"))!!
        assertEquals("导入双拼", found.name)
        assertFalse(found.semicolon)
        // 没写语言也算；写了别的语言、没写双拼、id 对不上、CyIME 生成的都不算。
        assertEquals("imported_sp", DoublePinyinSchemes.importedLayoutSource("imported_sp", schema("  input_scheme: double_pinyin"))?.id)
        assertNull(DoublePinyinSchemes.importedLayoutSource("imported_sp", schema("  language: ja\n  input_scheme: double_pinyin")))
        assertNull(DoublePinyinSchemes.importedLayoutSource("imported_sp", schema("  language: zh")))
        assertNull(DoublePinyinSchemes.importedLayoutSource("other", schema("  input_scheme: double_pinyin")))
        assertNull(DoublePinyinSchemes.importedLayoutSource("imported_sp",
            DoublePinyinScheme.GENERATED_MARK + "imported_sp\n" + schema("  input_scheme: double_pinyin")))
        // ing 在分号上的方案（微软双拼）：合并键布局没有分号键，并到 L 上。
        assertTrue(DoublePinyinSchemes.importedLayoutSource("imported_sp",
            schema("  input_scheme: double_pinyin", alphabet = "zyxwvutsrqponmlkjihgfedcba;"))!!.semicolon)
    }

    @Test fun theLayoutVersionIncludesTheOriginalAndOnlyAppendsMergedKeys() {
        val id = DoublePinyinScheme.layoutVariantId("imported_sp", layout)
        val text = DoublePinyinScheme.importedLayoutSchema("imported_sp", "导入\"双拼\"", id, "我的布局", listOf("ui", "q", "we"), semicolon = true)
        assertTrue(text.startsWith(DoublePinyinScheme.GENERATED_MARK + id + "\n"))
        assertTrue(text.contains("  schema_id: $id\n  name: \"导入\\\"双拼\\\"\"\n  language: zh\n  input_scheme: double_pinyin\n"))
        assertTrue(text.contains("__include: imported_sp.schema:/\n"))
        assertTrue(text.contains("    translator/prism: $id\n"))
        assertTrue(text.contains("    translator/enable_correction: false\n"))
        // 原方案带着按每键一个字母编的纠错索引时，合并键上不用（12-25）。
        assertTrue(text.contains("    cyime_omission_schema: \"\"\n    cyime_edit_schema: \"\"\n"))
        val aliases = text.substringAfter("    speller/cyime_exact_letters: \"").substringBefore('"')
        assertEquals("uw", aliases.filter { it.isLetter() })
        val u = aliases[1]
        val w = aliases[3]
        assertTrue(text.contains("    speller/algebra/+:\n" +
            "      - \"derive/;/l/\"\n" +
            "      - \"derive/^(.{0})u(.*)$/\$1$u\$2/\"\n" +
            "      - \"derive/^(.{0})w(.*)$/\$1$w\$2/\"\n" +
            "      - \"derive/^(.{1})u(.*)$/\$1$u\$2/\"\n" +
            "      - \"derive/^(.{1})w(.*)$/\$1$w\$2/\"\n" +
            "      - \"derive/^(.{2})u(.*)$/\$1$u\$2/\"\n" +
            "      - \"derive/^(.{2})w(.*)$/\$1$w\$2/\"\n" +
            "      - \"derive/^(.{3})u(.*)$/\$1$u\$2/\"\n" +
            "      - \"derive/^(.{3})w(.*)$/\$1$w\$2/\"\n" +
            "      - \"derive/^(.{0})[i](.*)$/\$1u\$2/\"\n" +
            "      - \"derive/^(.{0})[e](.*)$/\$1w\$2/\"\n" +
            "      - \"derive/^(.{1})[i](.*)$/\$1u\$2/\"\n" +
            "      - \"derive/^(.{1})[e](.*)$/\$1w\$2/\"\n" +
            "      - \"derive/^(.{2})[i](.*)$/\$1u\$2/\"\n" +
            "      - \"derive/^(.{2})[e](.*)$/\$1w\$2/\"\n" +
            "      - \"derive/^(.{3})[i](.*)$/\$1u\$2/\"\n" +
            "      - \"derive/^(.{3})[e](.*)$/\$1w\$2/\"\n"))
        // CyIME 读方案列表时认得出它是中文双拼。
        val meta = SchemaManager.extractSchemaBlock(text)!!
        assertTrue(meta.contains("input_scheme: double_pinyin"))
    }

    @Test fun importedSpellingKeysAreNotReusedAsExactLetters() {
        val original = schema("  input_scheme: double_pinyin", "abcdefghijklmnopqrstuvwxyz!;")
            .replace("  algebra:", "  initials: abc%\n  delimiter: \" '+\"\n  algebra:")
        val found = checkNotNull(DoublePinyinSchemes.importedLayoutSource("imported_sp", original))
        val text = DoublePinyinScheme.importedLayoutSchema(found.id, found.name,
            DoublePinyinScheme.layoutVariantId(found.id, layout), "我的布局", listOf("we", "rt", "yu"),
            found.semicolon, found.reservedKeys)
        val pairs = text.substringAfter("    speller/cyime_exact_letters: \"").substringBefore('"').chunked(2)
        assertEquals("wry", pairs.map { it.first() }.joinToString(""))
        assertEquals(3, pairs.map { it.last() }.toSet().size)
        assertTrue(pairs.none { it.last() in "!%+;'" })
        assertFalse(text.contains("speller/alphabet"))
    }

    @Test fun aRegisteredImportedVersionIsACompanionOfItsSchemeAndLayout() {
        val id = DoublePinyinScheme.layoutVariantId("imported_sp", layout)
        assertFalse(DoublePinyinSchemes.isOnLayout(id))
        InputProfiles.updateInstalled(listOf(
            SchemaMeta("imported_sp", "导入双拼", language = InputLanguage.CHINESE, scheme = InputScheme.DOUBLE_PINYIN),
            SchemaMeta(id, "导入双拼", language = InputLanguage.CHINESE, scheme = InputScheme.DOUBLE_PINYIN, generatedLayout = true),
            // 同样的文件名，但不是 CyIME 生成的，不属于布局组合。
            SchemaMeta("someone_$layout", "别的", scheme = InputScheme.EXTERNAL)))
        assertTrue(DoublePinyinSchemes.isOnLayout(id))
        assertEquals("imported_sp", DoublePinyinSchemes.baseId(id))
        assertEquals(layout, DoublePinyinSchemes.layoutOf(id))
        assertEquals(listOf("imported_sp", layout), CyimeInputDefaults.companionNeeds(id))
        assertNull(CyimeInputDefaults.companionNeeds("someone_$layout"))
        // 导入方案没有键位表：键盘照旧按方案自己的规则，不借小鹤的编码。
        assertNull(DoublePinyinSchemes.find(id))
    }

    private val wanxiang = """
        schema:
          schema_id: wanxiang_pro
          name: 万象拼音PRO
        engine:
          translators:
            - script_translator  # 原方案自己切换全拼和双拼
            - table_translator@wanxiang_mixedcode
        translator:
          dictionary: wanxiang_pro
          prism: wanxiang_pro
        speller:
          alphabet: abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789;/
          algebra:
            __patch:
              - wanxiang_algebra:/pro/自然码
              - wanxiang_algebra:/pro/直接辅助
    """.trimIndent()

    @Test fun wanxiangProUsesItsOwnCodesOnNineteenKeys() {
        val source = checkNotNull(DoublePinyinSchemes.importedLayoutSource("wanxiang_pro", wanxiang))
        assertEquals(InputScheme.EXTERNAL, source.scheme)
        val id = DoublePinyinScheme.layoutVariantId(source.id, layout)
        val groups = listOf("qw", "er", "ty", "ui", "as", "gh", "jk")
        val text = DoublePinyinScheme.importedLayoutSchema(source.id, source.name, id, "首道19", groups,
            source.semicolon, source.reservedKeys, source.scheme)
        assertTrue(text.contains("__include: wanxiang_pro.schema:/"))
        assertTrue(text.contains("translator/prism: $id"))
        assertFalse(text.contains("translator/dictionary:"))
        assertFalse(text.contains("translator/preedit_format:"))
        assertFalse(text.contains("derive/;/l/"))
        // 输入 dvt 要能查到 dvy，同时 dvy 仍是原码，第四位也能独立合并。
        val rules = text.lineSequence().map { it.trim().trimStart('-', ' ').trim('"') }
            .filter { it.startsWith("derive/") }.map { it.split('/') }.toList()
        fun spellings(code: String) = rules.fold(setOf(code)) { current, rule ->
            val pattern = Regex(rule[1])
            current + current.map { pattern.replace(it, rule[2]) }
        }
        assertTrue(spellings("dvy").containsAll(listOf("dvy", "dvt")))
        assertTrue(spellings("dvyh").containsAll(listOf("dvyh", "dvth", "dvyg", "dvtg")))
        val file = File.createTempFile("imported19", ".schema.yaml")
        val variant = try {
            file.writeText(text)
            checkNotNull(SchemaManager.parseSchemaYaml(file))
        } finally { file.delete() }
        assertTrue(variant.generatedLayout)
        assertEquals(InputScheme.EXTERNAL, variant.scheme)
        val base = SchemaMeta(source.id, source.name, language = InputLanguage.CHINESE)
        InputProfiles.updateInstalled(listOf(base, variant))
        assertTrue(InputProfiles.describe(id).capabilities.editablePinyin)
        assertEquals(listOf("wanxiang_pro", layout), CyimeInputDefaults.companionNeeds(id))
        val available = setOf(base.schemaId, layout, id)
        assertEquals(listOf(base.schemaId, layout, id),
            CyimeInputDefaults.withCompanions(listOf(base.schemaId, layout), available))
        assertEquals(listOf(base.schemaId), CyimeInputDefaults.withCompanions(listOf(base.schemaId), available))
        assertEquals(listOf(layout), CyimeInputDefaults.withCompanions(listOf(layout), available))
        System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { out ->
            File(out).mkdirs()
            File(out, "imported19.schema.yaml").writeText(text)
        }
    }

    @Test fun respectsLanguageAndOnlyBuildsLetterTranslators() {
        fun read(text: String, chosen: InputLanguage? = null) =
            DoublePinyinSchemes.importedLayoutSource("wanxiang_pro", text, chosen)
        val unknown = wanxiang.replace("万象拼音PRO", "Example")
        assertNull(read(unknown))
        assertEquals(InputScheme.EXTERNAL, read(unknown, InputLanguage.CHINESE)?.scheme)
        assertNull(read(wanxiang, InputLanguage.JAPANESE))
        assertNull(read(wanxiang, InputLanguage.UNSPECIFIED))
        assertNull(read(wanxiang.replace("  name:", "  language: ja\n  name:"), InputLanguage.CHINESE))
        assertNull(read(wanxiang.replace("script_translator", "lua_translator@other")))
        assertNull(read(wanxiang.replace(Regex("alphabet: .*"), "alphabet: 123456789")))
        assertEquals(InputScheme.WUBI, read(wanxiang.replace("  name:", "  input_scheme: wubi\n  name:")
            .replace("script_translator", "table_translator"))?.scheme)
    }

    @Test fun layoutDeploymentKeepsOriginalFilesAndRemovesOnlyOwnedCombinations() {
        val root = kotlin.io.path.createTempDirectory("imported-layout").toFile()
        try {
            val context = mock<Context> { on { filesDir } doReturn root }
            val dir = SchemaManager.getRimeDir(context).apply { mkdirs() }
            val base = "wanxiang_pro"
            val id = DoublePinyinScheme.layoutVariantId(base, layout)
            val original = wanxiang.replace("  prism: wanxiang_pro", "  prism: wanxiang_pro\n  packs: [user_owner]") +
                "\ncustom_phrase:\n  dictionary: custom_phrase\n  user_dict: private_phrases\n"
            val data = mapOf(
                "$base.schema.yaml" to original,
                "$base.custom.yaml" to "patch:\n  translator/enable_user_dict: true\n",
                "$id.custom.yaml" to "patch:\n  menu/page_size: 8\n",
                "$base.dict.yaml" to "词库原文件",
                "user_owner.dict.yaml" to "用户词库原文件",
                "private_phrases.txt" to "原有置顶词\tdvy\t50\n",
                "custom_phrase.txt" to "我的短语\tdvy\t100\n",
                "$base.userdb/LOG" to "已学记录",
            )
            data.forEach { (name, text) -> File(dir, name).apply { parentFile!!.mkdirs(); writeText(text) } }
            val source = checkNotNull(DoublePinyinSchemes.importedLayoutSource(base, original))
            val plain = CustomKeyboardLayout.fresh().copy(id = layout)
            val merged = listOf("q", "e", "t", "u", "a", "g", "j").fold(plain) { row, key -> row.merge(key) }
            val target = File(dir, "$id.schema.yaml")
            fun sync(keys: CustomKeyboardLayout) = DoublePinyinSchemes.syncImportedLayoutFiles(dir, listOf(keys), listOf(source))
            sync(merged)
            val created = target.readText()
            assertTrue(created.contains("__include: wanxiang_pro.schema:/"))
            assertTrue(SpellingPatches.doublePinyinLayoutVariants(dir).isEmpty())
            assertEquals("wanxiang_pro", SchemaManager.getReferencedDictName(context, id))
            assertEquals("private_phrases", PersonalDictManager.getCustomPhraseDictName(dir, id))
            assertEquals(File(dir, "user_owner.dict.yaml"), PersonalDictManager.resolvePersonalDictFile(dir, id))
            runBlocking { PersonalDictManager.ensureSchemaPack(context, id) }
            val enabled = listOf(base, layout, id)
            val available = enabled.toSet()
            assertEquals(listOf(base), CyimeInputDefaults.withCompanions(enabled - layout, available))
            assertEquals(listOf(layout), CyimeInputDefaults.withCompanions(enabled - base, available))
            sync(merged)
            assertEquals(created, target.readText())
            sync(plain)
            assertFalse(target.exists())
            assertNull(CyimeInputDefaults.companionNeeds(id))
            assertEquals(listOf(base, layout), CyimeInputDefaults.canonicalIds(enabled, available - id))
            data.forEach { (name, text) -> assertEquals(name, text, File(dir, name).readText()) }
            val editedPreset = ColemakLayout.preset.merge("q")
            sync(editedPreset)
            val presetId = DoublePinyinScheme.layoutVariantId(base, editedPreset.id)
            assertEquals(listOf(base, editedPreset.id), CyimeInputDefaults.companionNeeds(presetId))
            sync(plain)
            assertFalse(File(dir, "$presetId.schema.yaml").exists())
            // 同名、未带生成标记的用户文件不能被覆盖，也不能当作组合删除。
            val userFile = "schema:\n  schema_id: $id\n  name: 用户方案\n"
            target.writeText(userFile)
            sync(merged)
            assertNull(CyimeInputDefaults.companionNeeds(id))
            DoublePinyinSchemes.syncImportedLayoutFiles(dir, emptyList(), emptyList())
            assertEquals(userFile, target.readText())
        } finally { root.deleteRecursively() }
    }

    /**
     * 12-08 群友：万象 Pro 配 14 键，改一下方案再部署要等十分钟（1.16.8 起）。每一位都能混用点按和精确字母，
     * 144 条派生规则，拼写索引 7.8 MB → 61 MB。「滑动精确选字母」关着（默认）时只有一条 xlit，拼写数量不增加。
     */
    @Test fun tapOnlyVariantHasOneCollapseRule() {
        val groups = listOf("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "l", "zx", "cv", "bn", "m")
        val source = checkNotNull(DoublePinyinSchemes.importedLayoutSource("wanxiang_pro", wanxiang))
        val id = DoublePinyinScheme.layoutVariantId(source.id, layout)
        fun rules(exactSwipe: Boolean) = DoublePinyinScheme.importedLayoutSchema(source.id, source.name, id, "14", groups,
            source.semicolon, source.reservedKeys, source.scheme, exactSwipe)
            .lineSequence().map { it.trim().trimStart('-', ' ').trim('"') }.filter { it.startsWith("derive/") || it.startsWith("xlit/") }.toList()
        assertEquals(listOf("xlit/wryipsfhkxvn/qetuoadgjzcb/"), rules(exactSwipe = false))
        assertEquals(144, rules(exactSwipe = true).size)
        val tapOnly = DoublePinyinScheme.importedLayoutSchema(source.id, source.name, id, "14", groups,
            source.semicolon, source.reservedKeys, source.scheme, exactSwipe = false)
        // 没有精确码表时原生层把左滑当普通字母送。
        assertFalse(tapOnly.contains("cyime_exact_letters"))
        assertTrue(tapOnly.contains("__include: wanxiang_pro.schema:/"))
        assertTrue(tapOnly.contains("translator/prism: $id"))
        // 三个字母的键：后两个都换成第一个；没有合并键时不加规则。
        assertEquals("xlit/bcy/aax/", DoublePinyinScheme.mergedCollapse(listOf("abc", "xy", "m")))
        assertNull(DoublePinyinScheme.mergedCollapse(listOf("a", "b")))
    }

    /** 只点按时索引里没有键上后一个字母的拼写：右滑送来的 w 键上 e 要换成 w，不在合并键上的字母不动。 */
    @Test fun tapOnlySendsTheFirstLetterOfTheKey() {
        val groups = listOf("we", "ui", "l")
        assertEquals("w", DoublePinyinSchemes.tapOnlyLetter(groups, "e"))
        assertEquals("w", DoublePinyinSchemes.tapOnlyLetter(groups, "w"))
        assertEquals("u", DoublePinyinSchemes.tapOnlyLetter(groups, "i"))
        assertEquals("l", DoublePinyinSchemes.tapOnlyLetter(groups, "l"))
        assertEquals("a", DoublePinyinSchemes.tapOnlyLetter(groups, "a"))
    }

    @Test fun syncWritesTheTapOnlyVariantWhenExactSwipeIsOff() {
        val dir = java.nio.file.Files.createTempDirectory("imported-tap-only").toFile()
        try {
            val source = checkNotNull(DoublePinyinSchemes.importedLayoutSource("wanxiang_pro", wanxiang))
            val merged = listOf("q", "e").fold(CustomKeyboardLayout.fresh().copy(id = layout)) { row, key -> row.merge(key) }
            val target = File(dir, DoublePinyinScheme.layoutVariantId("wanxiang_pro", layout) + ".schema.yaml")
            DoublePinyinSchemes.syncImportedLayoutFiles(dir, listOf(merged), listOf(source), exactSwipe = false)
            assertTrue(target.readText().contains("xlit/"))
            assertFalse(target.readText().contains("derive/"))
            // 打开开关后同一个文件换回完整规则，部署哈希跟着变。
            DoublePinyinSchemes.syncImportedLayoutFiles(dir, listOf(merged), listOf(source), exactSwipe = true)
            assertTrue(target.readText().contains("derive/"))
            assertTrue(target.readText().contains("cyime_exact_letters"))
        } finally { dir.deleteRecursively() }
    }
}
