package com.kingzcheung.xime.settings

import android.content.Context
import android.content.SharedPreferences
import com.kingzcheung.xime.ui.settings.CustomLayoutUsageResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

class SchemaAndLayoutOverhaulTest {
    @get:Rule val temp = TemporaryFolder()

    private fun mockContext(filesDir: File): Context {
        val prefs = mock<SharedPreferences>()
        val editor = mock<SharedPreferences.Editor>()
        whenever(prefs.edit()).thenReturn(editor)
        whenever(editor.putString(org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull())).thenReturn(editor)
        whenever(editor.putLong(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(editor)
        whenever(editor.remove(org.mockito.kotlin.any())).thenReturn(editor)
        val ctx = mock<Context>()
        whenever(ctx.filesDir).thenReturn(filesDir)
        whenever(ctx.getSharedPreferences("kime_settings", Context.MODE_PRIVATE)).thenReturn(prefs)
        return ctx
    }

    @Test
    fun `internal compilation dependencies including stroke_cells are filtered from discoverSchemas`() {
        val files = temp.newFolder()
        val rime = File(files, "rime").apply { mkdirs() }
        // 写入导致用户事故的「笔画导入词库依赖」和其他常见内部编译依赖
        File(rime, "stroke_cells.schema.yaml").writeText(StrokeCellDictionary.schema)
        File(rime, "stroke_phrase.schema.yaml").writeText("schema:\n  schema_id: stroke_phrase\n  name: 笔画词表依赖\n")
        File(rime, "cyime_aux_shouyou.schema.yaml").writeText("schema:\n  schema_id: cyime_aux_shouyou\n  name: 首右辅助码\n")
        File(rime, "cyime_pause_double_pinyin_flypy.schema.yaml").writeText("schema:\n  schema_id: cyime_pause_double_pinyin_flypy\n  name: 双拼停顿纠错索引\n")
        File(rime, "cyime_layout_eng_custom_pinyin_1.schema.yaml").writeText("schema:\n  schema_id: cyime_layout_eng_custom_pinyin_1\n  name: 布局英文拼写\n")
        File(rime, "user_cyime_cells_en26.schema.yaml").writeText(CellDictionaryEnglish.schema(CellDictionaryEnglish.Kind.ALPHABETIC))
        // 未来新增带内部依赖注释或 cyime_internal 标记的任意方案也必须被过滤
        File(rime, "future_helper.schema.yaml").writeText(
            "# Internal compilation dependency, not a user-visible input mode.\nschema:\n  schema_id: future_helper\n  name: 未来内部词表依赖\n"
        )
        // 正常用户方案
        File(rime, "cyime_zhuyin.schema.yaml").writeText(
            "schema:\n  schema_id: cyime_zhuyin\n  name: 注音\n  version: \"1.0\"\n  dependencies:\n    - melt_eng\n"
        )
        File(rime, "third_party_sb.schema.yaml").writeText(
            "schema:\n  schema_id: third_party_sb\n  name: 声笔飞码\n  version: \"2.0\"\n"
        )

        val discovered = SchemaManager.discoverSchemas(mockContext(files))
        val ids = discovered.map { it.schemaId }.toSet()
        assertEquals(setOf("cyime_zhuyin", "third_party_sb"), ids)
        assertFalse("stroke_cells" in ids)
        assertFalse("future_helper" in ids)
        assertTrue(CyimeInputDefaults.isDependency("stroke_cells"))
        assertTrue(CyimeInputDefaults.isDependency("cyime_aux_future"))
        assertEquals(listOf("melt_eng"), discovered.first { it.schemaId == "cyime_zhuyin" }.dependencies)
        // 即使直接解析，内部依赖也绝不能标记为 languageAssignable
        val parsedStrokeCells = SchemaManager.parseSchemaYaml(File(rime, "stroke_cells.schema.yaml"))
        assertNotNull(parsedStrokeCells)
        assertFalse(parsedStrokeCells!!.languageAssignable)
    }

    @Test
    fun `schema display names eliminate duplicate layout suffixes and fix ambiguous wubi names`() {
        KeysConfigHelper.clearSchemaBindingsForTest()
        assertEquals("小鹤双拼", SchemaInfo("double_pinyin_flypy_t9", "小鹤双拼九键", "1", "", "").cleanDisplayName)
        assertEquals("微软双拼", SchemaInfo("double_pinyin_microsoft_t9", "微软双拼九键", "1", "", "").cleanDisplayName)
        assertEquals("拼音加加", SchemaInfo("double_pinyin_jiajia_t9", "拼音加加九键", "1", "", "").cleanDisplayName)
        assertEquals("智能 ABC 双拼", SchemaInfo("double_pinyin_znabc_t9", "智能ABC双拼九键", "1", "", "").cleanDisplayName)
        assertEquals("自然码双拼", SchemaInfo("double_pinyin_ziranma_t9", "自然码九键", "1", "", "").cleanDisplayName)
        assertEquals("五笔拼音混输（繁体）", SchemaInfo("wubi86_trad_pinyin", "拼音混输繁体", "1.0", "", "").cleanDisplayName)
        assertEquals("五笔（简入繁出）", SchemaInfo("wubi86_trad", "简入繁出", "1.0", "", "").cleanDisplayName)
        assertEquals("双指拼音", SchemaInfo("custom_old", "双指", "", "", "").cleanDisplayName)
        // resourceLabel 也绝不再出现「九键 · 九键」重复
        assertEquals("小鹤双拼 · 九键", SchemaInfo("double_pinyin_flypy_t9", "小鹤双拼九键", "1", "", "").resourceLabel)
        assertEquals("智能 ABC 双拼 · 九键", SchemaInfo("double_pinyin_znabc_t9", "智能ABC双拼九键", "1", "", "").resourceLabel)
    }

    @Test
    fun `schema source cleanly distinguishes builtin imported and custom`() {
        assertEquals(SchemaSource.BUILTIN, SchemaSource.of("cyime_zhuyin"))
        assertEquals(SchemaSource.BUILTIN, SchemaSource.of("rime_ice"))
        assertEquals(SchemaSource.BUILTIN, SchemaSource.of("double_pinyin_flypy_t9"))
        assertEquals(SchemaSource.BUILTIN, SchemaSource.of(ClearFlowLayout.ID))
        assertEquals(SchemaSource.CUSTOM, SchemaSource.of("custom_pinyin_1234567890abcdef"))
        assertEquals(SchemaSource.CUSTOM, SchemaSource.of("double_pinyin_custom_1", isCustomDoublePinyin = true))
        assertEquals(SchemaSource.IMPORTED, SchemaSource.of("wanxiang_pro", isImportedPackage = true))
        assertEquals(SchemaSource.IMPORTED, SchemaSource.of("unknown_third_party"))
    }

    @Test
    fun `rime file catalog protects internal files and userdb and resolves chinese subtitles`() {
        val rimeDir = temp.newFolder("rime")
        File(rimeDir, "cyime_zhuyin.schema.yaml").writeText("schema:\n  schema_id: cyime_zhuyin\n  name: 注音\ntranslator:\n  dictionary: cyime_zhuyin\n")
        val customLayout = CustomKeyboardLayout(
            "custom_pinyin_11223344556677889900aabbccddeeff",
            "我的 18 键",
            CustomKeyboardLayout.BASE.map { it.map(Char::toString) },
        )
        val schemas = listOf(
            SchemaMeta("cyime_zhuyin", "注音", dependencies = listOf("melt_eng")),
            SchemaMeta(customLayout.id, customLayout.name),
        )
        val index = RimeFileCatalog.buildIndex(rimeDir, schemas, listOf(customLayout))

        // 1. 内部维护文件默认隐藏且禁止删除
        for (dotFile in listOf(".cyime-bundled-manifest", ".cyime-bundled-revision", ".cyime-missing-glyphs")) {
            val meta = RimeFileCatalog.classify(dotFile, isDirectory = false, index = index)
            assertTrue("$dotFile should be hidden by default", meta.hiddenByDefault)
            assertFalse("$dotFile must NOT be deletable", meta.canDelete)
            assertEquals(RimeFileCategory.INTERNAL_SYSTEM_PROTECTED, meta.category)
        }

        // 2. 用户数据库 *.userdb 默认隐藏且禁止删除
        val wubiDb = RimeFileCatalog.classify("wubi86.userdb", isDirectory = true, index = index)
        assertTrue(wubiDb.hiddenByDefault)
        assertFalse(wubiDb.canDelete)
        assertEquals(RimeFileCategory.USER_DATA_PROTECTED, wubiDb.category)

        // 3. 编译目录与二进制产物默认隐藏且禁止删除；用户导入的 .gram 语法模型可见且可删（#1249）
        val buildMeta = RimeFileCatalog.classify("build", isDirectory = true, index = index)
        assertTrue(buildMeta.hiddenByDefault)
        assertFalse(buildMeta.canDelete)
        val binMeta = RimeFileCatalog.classify("build/rime_ice.table.bin", isDirectory = false, index = index)
        assertTrue(binMeta.hiddenByDefault)
        assertFalse(binMeta.canDelete)
        val gramMeta = RimeFileCatalog.classify("wanxiang-lts-zh-hans.gram", isDirectory = false, index = index)
        assertFalse(gramMeta.hiddenByDefault)
        assertTrue(gramMeta.canDelete)
        assertEquals(RimeFileCategory.USER_CONFIG, gramMeta.category)

        // 4. 内部依赖方案默认隐藏且禁止删除
        val strokeCellsMeta = RimeFileCatalog.classify("stroke_cells.schema.yaml", isDirectory = false, index = index)
        assertTrue(strokeCellsMeta.hiddenByDefault)
        assertFalse(strokeCellsMeta.canDelete)

        // 5. 核心系统配置默认可见但禁止删除
        val defaultYaml = RimeFileCatalog.classify("default.yaml", isDirectory = false, index = index)
        assertFalse(defaultYaml.hiddenByDefault)
        assertFalse(defaultYaml.canDelete)

        // 6. 真实中文归属：注音与 UUID 自定义布局映射回清晰中文名
        val zhuyinMeta = RimeFileCatalog.classify("cyime_zhuyin.schema.yaml", isDirectory = false, index = index)
        assertFalse(zhuyinMeta.hiddenByDefault)
        assertTrue(zhuyinMeta.canDelete)
        assertEquals("注音 · 主配置", zhuyinMeta.subtitle)

        val customMeta = RimeFileCatalog.classify("${customLayout.id}.schema.yaml", isDirectory = false, index = index)
        assertEquals("自定义布局「我的 18 键」· 主配置", customMeta.subtitle)
        assertEquals("我的 18 键", customMeta.ownerDisplayName)

        val zhuyinDictMeta = RimeFileCatalog.classify("cyime_zhuyin.dict.yaml", isDirectory = false, index = index)
        assertEquals("注音 · 词典", zhuyinDictMeta.subtitle)

        // 7. 异常带空格短语文件明确警示
        val normalPhrase = RimeFileCatalog.classify("custom_phrase.txt", isDirectory = false, index = index)
        assertNull(normalPhrase.warning)
        assertFalse(normalPhrase.canDelete)
        val spacePhrase = RimeFileCatalog.classify("custom_phrase .txt", isDirectory = false, index = index)
        assertNotNull(spacePhrase.warning)
        assertTrue(spacePhrase.canDelete)
    }

    @Test
    fun `custom layout usage resolver accurately reports active users and unused state`() {
        val layoutId = "custom_pinyin_11223344556677889900aabbccddeeff"
        val used = CustomLayoutUsageResolver.usedByLabels(
            layoutId = layoutId,
            currentSchema = layoutId,
            enabledSchemas = listOf("rime_ice", layoutId),
            letterLanguages = listOf(InputLanguage.ENGLISH),
        )
        assertEquals(listOf("拼音", "英文"), used)
        assertEquals("拼音、英文正在使用", CustomLayoutUsageResolver.statusSummary(used, isCurrent = true))

        val unused = CustomLayoutUsageResolver.usedByLabels(
            layoutId = layoutId,
            currentSchema = "rime_ice",
            enabledSchemas = listOf("rime_ice"),
            letterLanguages = emptyList(),
        )
        assertTrue(unused.isEmpty())
        assertEquals("未使用", CustomLayoutUsageResolver.statusSummary(unused, isCurrent = false))
    }

    @Test
    fun `related file lookup finds schema custom dict and dependencies`() {
        val rimeDir = temp.newFolder("rime_rel")
        File(rimeDir, "cyime_zhuyin.schema.yaml").writeText("schema:\n  schema_id: cyime_zhuyin\n  name: 注音\ntranslator:\n  dictionary: cyime_zhuyin\n")
        File(rimeDir, "cyime_zhuyin.custom.yaml").writeText("patch: {}\n")
        File(rimeDir, "cyime_zhuyin.dict.yaml").writeText("name: cyime_zhuyin\n")
        File(rimeDir, "melt_eng.schema.yaml").writeText("schema:\n  schema_id: melt_eng\n")

        val meta = SchemaMeta("cyime_zhuyin", "注音", dependencies = listOf("melt_eng"))
        val files = RimeFileCatalog.relatedFileNames(rimeDir, meta)
        assertTrue("cyime_zhuyin.schema.yaml" in files)
        assertTrue("cyime_zhuyin.custom.yaml" in files)
        assertTrue("cyime_zhuyin.dict.yaml" in files)
        assertTrue("melt_eng.schema.yaml" in files)
    }
}
