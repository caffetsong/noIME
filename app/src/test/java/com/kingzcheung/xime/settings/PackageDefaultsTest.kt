package com.kingzcheung.xime.settings

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.io.File

/**
 * #1139：第三方完整配置包（原版猞猁拼音等）的方案用包自己 default.yaml 里的标点表，CyIME 内置方案照旧用 CyIME 的。
 * 这些补丁只在导入、卸载、部署前写，和模糊音、纠错那一段分开；云端 rime_deployer 的部署结果见 rime-pkg-1216/README。
 */
class PackageDefaultsTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var rime: File

    // 原版猞猁拼音 lince.schema.yaml 的标点段（雾凇系方案都这样写）。
    private val lince = """
        |schema:
        |  schema_id: lince
        |punctuator:
        |  __include: default:/punctuator               # 从 default.yaml 导入 punctuator 的所有配置
        |  full_shape:
        |    __include: default:/punctuator/full_shape  # 从 default.yaml 导入配置
        |  half_shape:
        |    __include: default:/punctuator/half_shape  # 从 default.yaml 导入配置
        |  symbols:
        |    __include: symbols_v:/symbols
        |""".trimMargin()

    private val packageDefaults = """
        |schema_list:
        |  - schema: lince
        |switcher:
        |  hotkeys: [F4]
        |punctuator:
        |  digit_separators: ",.:"
        |  full_shape:
        |    '/' : [ ／, ÷ ]
        |  half_shape:
        |    ',' : '，'
        |    '/' : '/'
        |    '\' : '、'
        |""".trimMargin()

    @Before fun prepare() {
        val directory = temporary.newFolder("files")
        context = mock { on { filesDir } doReturn directory }
        rime = File(directory, "rime").apply { mkdirs() }
    }

    private fun write(name: String, text: String) = File(rime, name).apply { writeText(text) }
    private fun custom(id: String = "lince") = File(rime, "$id.custom.yaml").takeIf { it.isFile }?.readText()

    /** 像导入那样装一个包：方案文件、抽出的标点表、清单。返回另存的文件名（没另存为 null）。 */
    private fun installPackage(id: String, defaults: String?, vararg schemas: Pair<String, String>,
                               installedAt: String = "2026-12-18T08:00:00+0900"): String? {
        val names = schemas.map { (schemaId, text) -> write("$schemaId.schema.yaml", text).name }.toMutableList()
        val kept = defaults?.let(PackageDefaults::extract)?.let { text ->
            PackageDefaults.fileName(id).also { write(it, text); names += it }
        }
        val files = JSONObject().apply { names.forEach { put(it, JSONObject()) } }
        File(SchemaManifestManager.getManifestsDir(context).apply { mkdirs() }, "$id.json")
            .writeText(JSONObject().put("installedAt", installedAt).put("files", files).toString())
        return kept
    }

    private fun uninstallPackage(id: String, kept: String?) {
        File(SchemaManifestManager.getManifestsDir(context), "$id.json").delete()
        kept?.let { File(rime, it).delete() }
    }

    @Test fun extractKeepsOnlyTheSelfContainedPunctuationSection() {
        val kept = PackageDefaults.extract(packageDefaults)!!
        assertTrue(kept.contains("'/' : '/'"))
        assertFalse("其他公共配置不带过来", kept.contains("switcher") || kept.contains("schema_list"))
        assertEquals("抽出来的再抽一次不变（部署前据此认出是 CyIME 自己写的）", kept, PackageDefaults.extract(kept))
    }

    @Test fun extractRefusesReferencesHugeBrokenOrMissingTables() {
        for (text in listOf(
            "schema_list:\n  - schema: lince\n",
            "punctuator:\n  half_shape:\n    __include: other:/x\n",
            "punctuator:\n  __include: default:/punctuator\n",
            "punctuator:\n  import_preset: symbols\n  half_shape: {\"/\": \"/\"}\n",
            "punctuator:\n  half_shape: {\"/\": [\n",
            "punctuator:\n  half_shape:\n" + (0 until 8000).joinToString("") { "    \"k$it\": \"v$it\"\n" },
        )) assertNull(text.take(60), PackageDefaults.extract(text))
    }

    @Test fun inheritedTablesReadThePackageTable() {
        val lines = PackageDefaults.punctuationParts(lince, packageDefaults, "cyime_pkgdefault_p").flatMap { it.lines }
        assertEquals(listOf(
            "\"punctuator/full_shape\": {__include: \"cyime_pkgdefault_p:/punctuator/full_shape\"}",
            "\"punctuator/half_shape\": {__include: \"cyime_pkgdefault_p:/punctuator/half_shape\"}",
            "\"punctuator/digit_separators\": \",.:\"",
        ), lines)
    }

    @Test fun keysTheSchemaChangesOnTheSameLayerStay() {
        val schema = lince.replace("    __include: default:/punctuator/half_shape  # 从 default.yaml 导入配置\n",
            "    __include: default:/punctuator/half_shape\n    '?': {commit: 'QQ'}\n    '/': ['A', 'B']\n")
        val lines = PackageDefaults.punctuationParts(schema, packageDefaults, "p").flatMap { it.lines }
        // 值是表的键写成更深一层（放进带 __include 的表里 librime 会把整张表退回 default 的），带 / 的键只能放进表里。
        assertTrue(lines.contains("\"punctuator/half_shape\": {__include: \"p:/punctuator/half_shape\", \"/\": [\"A\", \"B\"]}"))
        assertTrue(lines.contains("\"punctuator/half_shape/?\": {\"commit\": \"QQ\"}"))
        // 带 / 的键值是表：表示不出来，这一层不动。
        val unrepresentable = lince.replace("    __include: default:/punctuator/half_shape  # 从 default.yaml 导入配置\n",
            "    __include: default:/punctuator/half_shape\n    '/': {commit: 'X'}\n")
        assertTrue(PackageDefaults.punctuationParts(unrepresentable, packageDefaults, "p").none { it.key.startsWith("punctuator/half_shape") })
    }

    @Test fun ownTablesAndOtherReferencesAreLeftAlone() {
        val own = "punctuator:\n  half_shape:\n    '/': '/'\n"
        assertTrue(PackageDefaults.punctuationParts(own, packageDefaults, "p").isEmpty())
        val other = "punctuator:\n  half_shape:\n    __include: mine:/punctuator/half_shape\n"
        assertTrue(PackageDefaults.punctuationParts(other, packageDefaults, "p").isEmpty())
        val preset = "punctuator:\n  import_preset: default\n"
        assertEquals(setOf("punctuator/full_shape", "punctuator/half_shape", "punctuator/digit_separators"),
            PackageDefaults.punctuationParts(preset, packageDefaults, "p").map { it.key }.toSet())
    }

    @Test fun syncWritesOnceAndNotAgainWhenNothingChanged() {
        installPackage("import_a", packageDefaults, "lince" to lince)
        assertTrue(PackageDefaults.sync(context, rime))
        val text = custom()!!
        assertTrue(text.contains(PackageDefaults.START) && text.contains("cyime_pkgdefault_import_a:/punctuator/half_shape"))
        val stamp = File(rime, "lince.custom.yaml").lastModified()
        assertFalse(PackageDefaults.sync(context, rime))
        assertEquals(stamp, File(rime, "lince.custom.yaml").lastModified())
    }

    @Test fun builtinSchemasAndPackagesWithoutPunctuationAreUntouched() {
        write("rime_ice.schema.yaml", lince.replace("lince", "rime_ice"))
        installPackage("import_list", "schema_list:\n  - schema: other\n", "other" to lince.replace("lince", "other"))
        assertFalse(PackageDefaults.sync(context, rime))
        assertNull(custom("rime_ice"))
        assertNull(custom("other"))
    }

    @Test fun spellingSectionAndPackageSectionDoNotTouchEachOther() {
        installPackage("import_a", packageDefaults, "lince" to lince)
        val file = File(rime, "lince.custom.yaml")
        file.writeText(SpellingPatches.patch("", listOf("\"speller/algebra/+\": [derive/^n/l/]"))!!)
        assertTrue(PackageDefaults.sync(context, rime))
        // 关掉模糊音（拼写那一段清空）：包标点那一段还在。
        file.writeText(SpellingPatches.patch(file.readText(), emptyList())!!)
        assertFalse(file.readText().contains("CYIME SPELLING"))
        assertTrue(file.readText().contains("cyime_pkgdefault_import_a:/punctuator/half_shape"))
        assertFalse(PackageDefaults.sync(context, rime))
    }

    @Test fun userPatchesWin() {
        installPackage("import_a", packageDefaults, "lince" to lince)
        write("lince.custom.yaml", "patch:\n  \"punctuator/half_shape\": {\"/\": \"USER\"}\n")
        PackageDefaults.sync(context, rime)
        assertFalse(custom()!!.contains("cyime_pkgdefault_import_a:/punctuator/half_shape"))
        assertTrue(custom()!!.contains("\"/\": \"USER\""))
        // 只改一个键的：包的整张表照写，用户的键 Rime 后套（rime_deployer 实测）。
        write("lince.custom.yaml", "patch:\n  \"punctuator/half_shape/?\": \"USER\"\n")
        PackageDefaults.sync(context, rime)
        assertTrue(custom()!!.contains("cyime_pkgdefault_import_a:/punctuator/half_shape"))
        // 用户的文件读不出来：不动。
        val broken = "patch:\n  \"a\": [unclosed\n"
        write("lince.custom.yaml", broken)
        PackageDefaults.sync(context, rime)
        assertEquals(broken, custom())
    }

    @Test fun uninstallRemovesTheSectionAndReimportPointsToTheNewestPackage() {
        val first = installPackage("import_a", packageDefaults, "lince" to lince)
        val second = installPackage("import_b", packageDefaults, "lince" to lince, installedAt = "2026-12-18T09:00:00+0900")
        PackageDefaults.sync(context, rime)
        assertTrue(custom()!!.contains("cyime_pkgdefault_import_b:"))
        uninstallPackage("import_b", second)
        assertTrue(PackageDefaults.sync(context, rime))
        assertTrue(custom()!!.contains("cyime_pkgdefault_import_a:"))
        uninstallPackage("import_a", first)
        assertTrue(PackageDefaults.sync(context, rime))
        assertNull("只剩空的 patch: 时整个文件删掉", custom())
    }

    @Test fun keptFilesThatWereEditedAreNotUsed() {
        val kept = installPackage("import_a", packageDefaults, "lince" to lince)!!
        File(rime, kept).appendText("evil:\n  __include: nowhere:/x\n")
        assertFalse(PackageDefaults.sync(context, rime))
        assertNull(custom())
    }

    @Test fun unusableTablesSayWhyAndPackagesWithoutATableSayNothing() {
        assertEquals("标点表引用了别的配置", PackageDefaults.rejectReason("punctuator:\n  half_shape:\n    __include: other:/x\n"))
        assertEquals("标点表超过 64 KB", PackageDefaults.rejectReason(
            "punctuator:\n  half_shape:\n" + (0 until 8000).joinToString("") { "    \"k$it\": \"v$it\"\n" }))
        assertEquals("标点表读不出来", PackageDefaults.rejectReason("punctuator:\n  half_shape: {\"/\": [\n"))
        assertNull("CyIME 专用包只写方案列表：本来就用 CyIME 的标点，不提示", PackageDefaults.rejectReason("schema_list:\n  - schema: lince\n"))
        assertNull(PackageDefaults.rejectReason(packageDefaults))
    }

    @Test fun userBeatsSchemaBeatsPackageBeatsCyime() {
        // 方案同层自己改了 ?，用户在 custom.yaml 也改了 ?：用户的留着，方案那个键不再写；其余用包的表，包没有的回落到 CyIME。
        val schema = lince.replace("    __include: default:/punctuator/half_shape  # 从 default.yaml 导入配置\n",
            "    __include: default:/punctuator/half_shape\n    '?': {commit: 'SCHEMA'}\n    '[': 'SCHEMA'\n")
        installPackage("import_a", packageDefaults, "lince" to schema)
        write("lince.custom.yaml", "patch:\n  \"punctuator/half_shape/?\": \"USER\"\n")
        PackageDefaults.sync(context, rime)
        val text = custom()!!
        assertTrue(text.contains("\"punctuator/half_shape/?\": \"USER\""))
        assertFalse(text.contains("\"punctuator/half_shape/?\": {\"commit\": \"SCHEMA\"}"))
        assertTrue(text.contains("\"punctuator/half_shape/[\": \"SCHEMA\""))
        assertTrue(text.contains("cyime_pkgdefault_import_a:/punctuator/half_shape"))
    }

    @Test fun anotherPackageWithADifferentTableIsAConflictNotASilentSwitch() {
        installPackage("import_a", packageDefaults, "lince" to lince)
        val other = packageDefaults.replace("'/' : '/'", "'/' : '÷'")
        val conflicts = PackageDefaults.conflicts(context, rime, "import_b", other, listOf("lince", "unrelated"))
        assertEquals(listOf("lince 的标点表"), conflicts.map { it.fileName })
        assertEquals(listOf("import_a"), conflicts.single().claimedBy)
        assertTrue(PackageDefaults.conflicts(context, rime, "import_b", packageDefaults, listOf("lince")).isEmpty())
        assertTrue("新包没有可用的表：照旧用原来那个包的，不算冲突",
            PackageDefaults.conflicts(context, rime, "import_b", "schema_list: []\n", listOf("lince")).isEmpty())
        assertTrue("重新安装同一个包不算冲突", PackageDefaults.conflicts(context, rime, "import_a", other, listOf("lince")).isEmpty())
    }

    @Test fun schemasSharedWithTheBuiltinSetKeepCyimePunctuation() {
        installPackage("import_a", packageDefaults, "rime_ice" to lince.replace("lince", "rime_ice"))
        File(SchemaManifestManager.getManifestsDir(context), "builtin.json")
            .writeText(JSONObject().put("files", JSONObject().put("rime_ice.schema.yaml", JSONObject())).toString())
        assertFalse(PackageDefaults.sync(context, rime))
        assertNull(custom("rime_ice"))
    }

    @Test fun oldImportsWithATableInTheirStoredArchiveAreFound() {
        installPackage("import_old", null, "lince" to lince)
        val market = SchemaManager.getMarketDir(context, "import_old").apply { mkdirs() }
        java.util.zip.ZipOutputStream(File(market, "rime-lince-main.zip").outputStream()).use { zip ->
            for ((name, text) in listOf("rime-lince-main/lince.schema.yaml" to lince, "rime-lince-main/default.yaml" to packageDefaults)) {
                zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
        assertEquals(listOf("import_old"), PackageDefaults.packagesMissingPunctuation(context, rime))
        // 包里只有方案列表（CyIME 专用包）：不提示。
        File(market, "rime-lince-main.zip").delete()
        java.util.zip.ZipOutputStream(File(market, "cyime.zip").outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("lince.schema.yaml")); zip.write(lince.toByteArray()); zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("default.yaml")); zip.write("schema_list:\n  - schema: lince\n".toByteArray()); zip.closeEntry()
        }
        assertTrue(PackageDefaults.packagesMissingPunctuation(context, rime).isEmpty())
    }
}
