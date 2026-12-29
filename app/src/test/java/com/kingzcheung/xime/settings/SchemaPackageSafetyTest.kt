package com.kingzcheung.xime.settings

import android.content.Context
import android.content.res.AssetManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.io.File

class SchemaPackageSafetyTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var rime: File

    @Before fun prepare() {
        val directory = temporary.newFolder("files")
        val assets: AssetManager = mock()
        val cache = temporary.newFolder("cache")
        context = mock { on { filesDir } doReturn directory; on { cacheDir } doReturn cache; on { getAssets() } doReturn assets }
        rime = File(directory, "rime").apply { mkdirs() }
    }
    private fun write(name: String, text: String): File = File(rime, name).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun own(id: String, vararg names: String) = runBlocking {
        assertTrue(SchemaManifestManager.createManifest(context, id, id, extractedFiles = names.toList()))
    }
    private fun install(id: String, vararg files: Pair<String, String>) = runBlocking {
        val staged = temporary.newFolder()
        files.forEach { (name, text) -> File(staged, name).apply { parentFile!!.mkdirs(); writeText(text) } }
        SchemaManifestManager.installStagedFiles(context, id, id, "1", true, staged, files.map { it.first })
    }
    private fun uninstall(id: String) = runBlocking { SchemaManifestManager.uninstallWithManifest(context, id) }
    private fun entry(name: String) = runBlocking { SchemaManifestManager.loadRegistry(context).getJSONObject("files").getJSONObject(name) }

    @Test fun twoLooseFilesPickedTogetherHaveIndependentPackages() = runBlocking {
        val schema = SchemaManager.saveImportedFile(context, "sample.schema.yaml",
            "schema:\n  schema_id: sample\n  name: Sample".byteInputStream(), stageSchemeFiles = true)
        val dict = SchemaManager.saveImportedFile(context, "sample.dict.yaml",
            "dictionary".byteInputStream(), stageSchemeFiles = true)
        assertNotNull(schema.packageId)
        assertNotNull(dict.packageId)
        assertNotEquals(schema.packageId, dict.packageId)
        assertFalse(File(rime, "sample.schema.yaml").exists())
        for (id in listOf(schema.packageId!!, dict.packageId!!)) {
            assertTrue(SchemaManager.installPackageFromMarketDir(context, id, "sample", switchEnabled = false).success)
        }
        assertEquals("dictionary", File(rime, "sample.dict.yaml").readText())
        assertEquals("sample", SchemaManager.discoverSchemas(context).single().schemaId)
    }

    @Test fun invalidReplacementExplainsProblemAndKeepsOriginal() = runBlocking {
        val name = "current.schema.yaml"
        val original = write(name, "schema:\n  schema_id: current\n  name: Original")
        val market = SchemaManager.getMarketDir(context, "replacement").apply { mkdirs() }
        for ((content, reason) in listOf("not a schema" to "schema/schema_id",
                "schema:\n  schema_id: other" to "other.schema.yaml")) {
            File(market, name).writeText(content)
            val result = SchemaManager.installPackageFromMarketDir(context, "replacement", "sample",
                switchEnabled = false, replaceConflictingFiles = true)
            assertFalse(result.success)
            assertTrue(result.failureReason.orEmpty().contains(reason))
            assertTrue(original.readText().endsWith("Original"))
            assertNull(SchemaManifestManager.loadManifest(context, "replacement"))
        }
    }

    @Test fun identicalFilesShareWithoutConflictAndSurviveEitherPackage() = runBlocking {
        write("shared.yaml", "same"); own("builtin", "shared.yaml")
        assertTrue(SchemaManifestManager.detectConflicts(context, "rime-ice", listOf("shared.yaml"),
            mapOf("shared.yaml" to SchemaManager.sha256Hex("same".toByteArray()))).isEmpty())
        install("rime-ice", "shared.yaml" to "same")
        assertEquals(listOf("builtin", "rime-ice"), SchemaManifestManager.jsonArrayToList(entry("shared.yaml").getJSONArray("claimedBy")))
        assertTrue(uninstall("rime-ice").success)
        assertEquals("same", File(rime, "shared.yaml").readText())
    }

    @Test fun replacingOneFileKeepsJapaneseAndRestoresBuiltinOnUninstall() = runBlocking {
        write("shared.dict.yaml", "old"); write("japanese_kana.schema.yaml", "Japanese")
        own("builtin", "shared.dict.yaml", "japanese_kana.schema.yaml")
        val conflicts = SchemaManifestManager.detectConflicts(context, "rime-ice", listOf("shared.dict.yaml", "new.schema.yaml"),
            mapOf("shared.dict.yaml" to SchemaManager.sha256Hex("new".toByteArray())))
        assertEquals(listOf("shared.dict.yaml"), conflicts.map { it.fileName })
        install("rime-ice", "shared.dict.yaml" to "new", "new.schema.yaml" to "new schema")
        assertEquals("Japanese", File(rime, "japanese_kana.schema.yaml").readText())
        assertTrue(uninstall("rime-ice").success)
        assertEquals("old", File(rime, "shared.dict.yaml").readText())
        assertTrue(File(rime, "japanese_kana.schema.yaml").exists())
        assertFalse(File(rime, "new.schema.yaml").exists())
    }

    @Test fun removingMiddlePackageDoesNotResurrectIt() {
        write("shared.yaml", "builtin"); own("builtin", "shared.yaml")
        install("A", "shared.yaml" to "A")
        install("B", "shared.yaml" to "B")
        assertTrue(uninstall("A").success)
        assertEquals("B", File(rime, "shared.yaml").readText())
        assertTrue(uninstall("B").success)
        assertEquals("builtin", File(rime, "shared.yaml").readText())
    }

    @Test fun upgradingSamePackageDoesNotRestoreItsOlderVersionAfterRemoval() {
        write("shared.yaml", "builtin"); own("builtin", "shared.yaml")
        install("A", "shared.yaml" to "A1")
        install("A", "shared.yaml" to "A2")
        assertTrue(uninstall("A").success)
        assertEquals("builtin", File(rime, "shared.yaml").readText())
    }

    @Test fun userModifiedInstalledFileIsNotDeletedOnUninstall() {
        install("A", "custom.dict.yaml" to "package")
        write("custom.dict.yaml", "my edits")
        assertTrue(uninstall("A").success)
        assertEquals("my edits", File(rime, "custom.dict.yaml").readText())
    }

    @Test fun userPatchesAndLearnedDataAreNotReplacedOrRemoved() {
        write("test.custom.yaml", "my patch"); write("custom_phrase.txt", "my phrase")
        write("test.userdb/00001.log", "learned")
        install("A", "test.custom.yaml" to "package", "custom_phrase.txt" to "bad", "test.userdb/00001.log" to "bad")
        assertEquals("my patch", File(rime, "test.custom.yaml").readText())
        assertEquals("my phrase", File(rime, "custom_phrase.txt").readText())
        assertEquals("learned", File(rime, "test.userdb/00001.log").readText())
        assertTrue(uninstall("A").success)
        assertEquals("my patch", File(rime, "test.custom.yaml").readText())
    }

    @Test fun unknownExistingFileIsBackedUpAndRestored() {
        write("local.dict.yaml", "personal")
        install("A", "local.dict.yaml" to "market")
        assertTrue(uninstall("A").success)
        assertEquals("personal", File(rime, "local.dict.yaml").readText())
        assertFalse(SchemaManifestManager.jsonArrayToList(entry("local.dict.yaml").getJSONArray("claimedBy")).contains("builtin"))
    }

    @Test fun failedInstallRollsBackEarlierCopiedFilesAndOwnership() = runBlocking {
        write("shared.yaml", "old"); own("builtin", "shared.yaml")
        val registryBefore = SchemaManifestManager.loadRegistry(context).toString()
        val staged = temporary.newFolder()
        File(staged, "shared.yaml").writeText("new")
        try {
            SchemaManifestManager.installStagedFiles(context, "A", "A", "1", true, staged,
                listOf("shared.yaml", "../outside.yaml"))
            fail("unsafe path must fail")
        } catch (_: IllegalArgumentException) { }
        assertEquals("old", File(rime, "shared.yaml").readText())
        assertEquals(registryBefore, SchemaManifestManager.loadRegistry(context).toString())
        assertNull(SchemaManifestManager.loadManifest(context, "A"))
    }

    /** 文件都写好了，还在下载依赖时离开页面：协程已经取消，照样整个退回（2026-12-26）。 */
    @Test fun leavingWhileDependenciesDownloadPutsEverythingBack() = runBlocking {
        write("shared.yaml", "old"); own("builtin", "shared.yaml")
        val registryBefore = SchemaManifestManager.loadRegistry(context).toString()
        val staged = temporary.newFolder()
        File(staged, "shared.yaml").writeText("new")
        File(staged, "new.schema.yaml").writeText("new")
        val written = CompletableDeferred<List<String>>()
        val job = launch {
            SchemaManifestManager.installStagedFiles(context, "A", "A", "1", true, staged,
                listOf("shared.yaml", "new.schema.yaml")) { files -> written.complete(files); awaitCancellation() }
        }
        assertEquals(listOf("shared.yaml", "new.schema.yaml"), written.await())
        assertEquals("new", File(rime, "shared.yaml").readText())
        job.cancelAndJoin()
        assertEquals("old", File(rime, "shared.yaml").readText())
        assertFalse(File(rime, "new.schema.yaml").exists())
        assertEquals(registryBefore, SchemaManifestManager.loadRegistry(context).toString())
        assertNull(SchemaManifestManager.loadManifest(context, "A"))
    }

    @Test fun missingRecoveryVersionAbortsUninstallBeforeAnyDeletion() = runBlocking {
        write("shared.yaml", "old"); own("builtin", "shared.yaml")
        install("A", "new.schema.yaml" to "new", "shared.yaml" to "market")
        File(context.filesDir, ".schema-file-versions").deleteRecursively()
        assertFalse(uninstall("A").success)
        assertTrue(File(rime, "new.schema.yaml").exists())
        assertEquals("market", File(rime, "shared.yaml").readText())
        assertNotNull(SchemaManifestManager.loadManifest(context, "A"))
    }

    @Test fun builtinCannotBeUninstalled() {
        write("japanese_kana.schema.yaml", "Japanese"); own("builtin", "japanese_kana.schema.yaml")
        assertFalse(uninstall("builtin").success)
        assertTrue(File(rime, "japanese_kana.schema.yaml").exists())
    }

    @Test fun assetUpdateCannotClobberMarketOwnerOrLocalEdits() {
        val entry = JSONObject().put("sha256", "original").put("claimedBy", JSONArray(listOf("builtin")))
        assertTrue(SchemaManifestManager.canUpdateBuiltinFile(entry, "original"))
        assertFalse(SchemaManifestManager.canUpdateBuiltinFile(entry, "personal edit"))
        entry.put("claimedBy", JSONArray(listOf("builtin", "rime-ice")))
        assertFalse(SchemaManifestManager.canUpdateBuiltinFile(entry, "original"))
        assertFalse(SchemaManifestManager.canUpdateBuiltinFile(null, "original"))
    }

    @Test fun refreshDoesNotClaimUntrackedPersonalFilesAsBuiltin() = runBlocking {
        write("personal.schema.yaml", "personal scheme")
        SchemaManifestManager.refreshBuiltinManifest(context)
        assertFalse(SchemaManifestManager.loadRegistry(context).getJSONObject("files").has("personal.schema.yaml"))
    }
    @Test fun publicInstallerRequiresOnlyActualFileConflictsAndRestoresOnUninstall() = runBlocking {
        write("dictionary.dict.yaml", "builtin dictionary")
        write("japanese.schema.yaml", "schema:\n  schema_id: japanese\n  name: Japanese")
        own("builtin", "dictionary.dict.yaml", "japanese.schema.yaml")
        val market = SchemaManager.getMarketDir(context, "marketA").apply { mkdirs() }
        File(market, "dictionary.dict.yaml").writeText("market dictionary")
        val rejected = SchemaManager.installPackageFromMarketDir(context, "marketA", "Market A", switchEnabled = false)
        assertFalse(rejected.success)
        assertEquals(listOf("dictionary.dict.yaml"), rejected.conflicts.map { it.fileName })
        assertEquals("builtin dictionary", File(rime, "dictionary.dict.yaml").readText())
        val installed = SchemaManager.installPackageFromMarketDir(context, "marketA", "Market A",
            switchEnabled = false, replaceConflictingFiles = true)
        assertTrue(installed.failureReason, installed.success)
        assertEquals("market dictionary", File(rime, "dictionary.dict.yaml").readText())
        assertTrue(File(rime, "japanese.schema.yaml").exists())
        assertTrue(uninstall("marketA").success)
        assertEquals("builtin dictionary", File(rime, "dictionary.dict.yaml").readText())
    }

    @Test fun publicInstallerDoesNotTreatAnUnrelatedInstalledSchemaAsConflict() = runBlocking {
        write("japanese.schema.yaml", "schema:\n  schema_id: japanese\n  name: Japanese")
        own("builtin", "japanese.schema.yaml")
        val market = SchemaManager.getMarketDir(context, "marketA").apply { mkdirs() }
        File(market, "another.dict.yaml").writeText("new dictionary")
        val result = SchemaManager.installPackageFromMarketDir(context, "marketA", "Market A", switchEnabled = false)
        assertTrue(result.failureReason, result.success)
        assertTrue(result.conflicts.isEmpty())
        assertTrue(File(rime, "japanese.schema.yaml").exists())
        assertTrue(File(rime, "another.dict.yaml").exists())
    }

    @Test fun controlledBuiltinMigrationUpdatesOwnershipAndBackup() = runBlocking {
        write("t9_pinyin.schema.yaml", "old"); own("builtin", "t9_pinyin.schema.yaml")
        val updated = write("t9_pinyin.schema.yaml", "new built-in")
        SchemaManifestManager.recordBuiltinReplacement(context, "t9_pinyin.schema.yaml", updated)
        val expected = SchemaManifestManager.fileSha256(updated)
        assertEquals(expected, entry("t9_pinyin.schema.yaml").getString("sha256"))
        assertEquals(expected, SchemaManifestManager.loadManifest(context, "builtin")!!.getJSONObject("files")
            .getJSONObject("t9_pinyin.schema.yaml").getString("sha256"))
        assertEquals("new built-in", File(SchemaManager.getMarketDir(context, "builtin"), "t9_pinyin.schema.yaml").readText())
    }

    @Test fun controlledBuiltinMigrationCannotClaimMarketOwnership() {
        write("t9_pinyin.schema.yaml", "market"); own("rime-ice", "t9_pinyin.schema.yaml")
        SchemaManifestManager.recordBuiltinReplacement(context, "t9_pinyin.schema.yaml", File(rime, "t9_pinyin.schema.yaml"))
        assertEquals(listOf("rime-ice"), SchemaManifestManager.jsonArrayToList(entry("t9_pinyin.schema.yaml").getJSONArray("claimedBy")))
    }

    @Test fun failedPublicUninstallDoesNotChangeMetadataOrDeleteDownload(): Unit = runBlocking {
        write("shared.yaml", "old"); own("builtin", "shared.yaml")
        install("A", "new.schema.yaml" to "new", "shared.yaml" to "market")
        val downloaded = File(SchemaManager.getMarketDir(context, "A"), "package.zip").apply {
            parentFile!!.mkdirs(); writeText("downloaded archive")
        }
        File(context.filesDir, ".schema-file-versions").deleteRecursively()
        val before = SchemaManifestManager.loadRegistry(context).toString()
        val result = SchemaManager.uninstallPackage(context, "A")
        assertFalse(result.success)
        assertTrue(result.message.contains("恢复文件缺失"))
        assertEquals(before, SchemaManifestManager.loadRegistry(context).toString())
        assertNotNull(SchemaManifestManager.loadManifest(context, "A"))
        assertTrue(downloaded.exists())
        org.mockito.kotlin.verify(context, org.mockito.kotlin.never()).getSharedPreferences(
            org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test fun legacyDeleteApiReportsBuiltinUninstallFailure() = runBlocking {
        write("japanese.schema.yaml", "japanese"); own("builtin", "japanese.schema.yaml")
        assertFalse(SchemaManager.deleteSchemaFiles(context, "builtin"))
        assertTrue(File(rime, "japanese.schema.yaml").exists())
        assertNotNull(SchemaManifestManager.loadManifest(context, "builtin"))
    }

    private fun zipPackage(id: String, vararg files: Pair<String, String>) {
        val market = SchemaManager.getMarketDir(context, id).apply { mkdirs() }
        java.util.zip.ZipOutputStream(File(market, "$id.zip").outputStream()).use { zip ->
            for ((name, text) in files) {
                zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
    }

    @Test fun reimportedZipDetectsUserConfigConflictAndSupportsKeepOrReplace() = runBlocking {
        val schema = "double_pinyin_luan17.schema.yaml" to "schema:\n  schema_id: double_pinyin_luan17\n  name: Luan17"
        write("default.custom.yaml", "patch:\n  schema_list: [{schema: rime_ice}]")
        zipPackage("import_1", schema, "xime.custom.yaml" to "skin: v1")
        assertTrue(SchemaManager.installPackageFromMarketDir(context, "import_1", "first", switchEnabled = false).success)
        assertEquals("skin: v1", File(rime, "xime.custom.yaml").readText())
        zipPackage("import_2", schema, "xime.custom.yaml" to "skin: v2", "themes/bg.png" to "new image",
            "default.custom.yaml" to "patch:\n  schema_list: []")
        write("themes/bg.png", "old image")

        // 本地导入含不同个人配置时必须先报冲突，不得静默整份替换（#1122）。
        val blocked = SchemaManager.installPackageFromMarketDir(context, "import_2", "second", switchEnabled = false)
        assertFalse(blocked.success)
        assertEquals(setOf("xime.custom.yaml", "themes/bg.png"), blocked.conflicts.map { it.fileName }.toSet())
        assertTrue(blocked.canInstallWithoutUserConfig)
        assertEquals("skin: v1", File(rime, "xime.custom.yaml").readText())
        assertEquals("old image", File(rime, "themes/bg.png").readText())

        // 用户选择保留个人配置时，仅安装其余文件并明确告知保留列表。
        val kept = SchemaManager.installPackageFromMarketDir(
            context, "import_2", "second", switchEnabled = false,
            replaceConflictingFiles = true, overwriteUserConfig = false,
        )
        assertTrue(kept.failureReason, kept.success)
        assertEquals("skin: v1", File(rime, "xime.custom.yaml").readText())
        assertEquals("old image", File(rime, "themes/bg.png").readText())
        assertTrue(kept.keptExistingFiles.containsAll(listOf("xime.custom.yaml", "themes/bg.png", "default.custom.yaml")))

        // 用户确认备份并覆盖时，才替换个人配置；default.custom.yaml 仍保留不覆盖。
        val replaced = SchemaManager.installPackageFromMarketDir(
            context, "import_2", "second", switchEnabled = false,
            replaceConflictingFiles = true, overwriteUserConfig = true,
        )
        assertTrue(replaced.failureReason, replaced.success)
        assertEquals("skin: v2", File(rime, "xime.custom.yaml").readText())
        assertEquals("new image", File(rime, "themes/bg.png").readText())
        // 启用方案列表不随压缩包覆盖，但要告诉用户没覆盖。
        assertTrue(File(rime, "default.custom.yaml").readText().contains("rime_ice"))
        assertEquals(listOf("default.custom.yaml"), replaced.keptExistingFiles)
        // 卸载任一导入包都不删个人配置。
        assertTrue(uninstall("import_2").success)
        assertEquals("skin: v2", File(rime, "xime.custom.yaml").readText())
    }

    @Test fun singleUserConfigZipReportsConflictWithoutKeepOption() = runBlocking {
        write("xime.custom.yaml", "keyboard:\n  qwerty_14:\n    keys:\n      qw: { tap: { label: USER, value: q } }")
        zipPackage("import_only_custom", "xime.custom.yaml" to "keyboard:\n  t9:\n    schemas: [lince_t9]")
        val blocked = SchemaManager.installPackageFromMarketDir(context, "import_only_custom", "only custom", switchEnabled = false)
        assertFalse(blocked.success)
        assertEquals(listOf("xime.custom.yaml"), blocked.conflicts.map { it.fileName })
        assertEquals(listOf("个人配置"), blocked.conflicts.single().claimedBy)
        assertFalse(blocked.canInstallWithoutUserConfig)
        assertTrue(File(rime, "xime.custom.yaml").readText().contains("USER"))
    }

    @Test fun marketUpdateKeepsUserKeyboardConfigAndDoesNotReportConflict() = runBlocking {
        write("xime.custom.yaml", "my skin")
        val conflicts = SchemaManifestManager.detectConflicts(
            context, "marketA", listOf("xime.custom.yaml"),
            mapOf("xime.custom.yaml" to SchemaManager.sha256Hex("market skin".toByteArray())),
            overwriteUserConfig = false,
        )
        assertTrue(conflicts.isEmpty())
        val installed = install("marketA", "xime.custom.yaml" to "market skin", "a.dict.yaml" to "dict")
        assertEquals("my skin", File(rime, "xime.custom.yaml").readText())
        assertEquals(listOf("a.dict.yaml"), installed)
    }

    // #1139：包里的 default.yaml 不覆盖 CyIME 的，只抽出标点表另存成包自己的文件，包里方案从它读；随包卸载。
    @Test fun packagePunctuationIsKeptBesideAndRemovedWithThePackage() = runBlocking {
        val defaults = "schema_list:\n  - schema: lince\nswitcher:\n  hotkeys: [F4]\npunctuator:\n  half_shape:\n    '/' : '/'\n"
        val schema = "schema:\n  schema_id: lince\n  name: L\npunctuator:\n  half_shape:\n    __include: default:/punctuator/half_shape\n"
        write("default.yaml", "ours")
        zipPackage("import_full", "lince.schema.yaml" to schema, "default.yaml" to defaults,
            // 包自己带的同名文件不收：这个名字只给 CyIME 抽出来的标点表用。
            PackageDefaults.fileName("import_other") to "punctuator:\n  half_shape:\n    '/' : 'X'\n")
        val result = SchemaManager.installPackageFromMarketDir(context, "import_full", "lince", switchEnabled = false)
        assertTrue(result.failureReason, result.success)
        assertEquals("ours", File(rime, "default.yaml").readText())
        assertFalse(File(rime, PackageDefaults.fileName("import_other")).exists())
        val kept = File(rime, PackageDefaults.fileName("import_full"))
        assertEquals(PackageDefaults.extract(defaults), kept.readText())
        assertFalse(kept.readText().contains("switcher"))
        assertTrue(SchemaManifestManager.loadManifest(context, "import_full")!!.getJSONObject("files").has(kept.name))
        val custom = File(rime, "lince.custom.yaml")
        assertTrue(custom.readText().contains("${kept.name.removeSuffix(".yaml")}:/punctuator/half_shape"))
        assertTrue(uninstall("import_full").success)
        assertFalse(kept.exists())
        PackageDefaults.sync(context)
        assertFalse("卸载后不留指向已删文件的补丁", custom.exists() && custom.readText().contains(PackageDefaults.START))
        // 只有方案列表、没有标点的 default.yaml（CyIME 专用包就是这样）不另存。
        zipPackage("import_list", "other.schema.yaml" to "schema:\n  schema_id: other\n  name: O\n",
            "default.yaml" to "schema_list:\n  - schema: other\n")
        assertTrue(SchemaManager.installPackageFromMarketDir(context, "import_list", "other", switchEnabled = false).success)
        assertFalse(File(rime, PackageDefaults.fileName("import_list")).exists())
    }

    // 同一个方案已经由别的包给了不同的标点表：导入时当冲突列出来，确认后才换；包自带的表用不上时导入结果写明原因。
    @Test fun differentPackagePunctuationForTheSameSchemaIsAskedAndUnusableTablesAreExplained() = runBlocking {
        val schema = "schema:\n  schema_id: lince\n  name: L\npunctuator:\n  half_shape:\n    __include: default:/punctuator/half_shape\n"
        zipPackage("import_a", "lince.schema.yaml" to schema, "default.yaml" to "punctuator:\n  half_shape:\n    '/' : '/'\n")
        assertTrue(SchemaManager.installPackageFromMarketDir(context, "import_a", "a", switchEnabled = false).success)
        zipPackage("import_b", "lince.schema.yaml" to schema, "default.yaml" to "punctuator:\n  half_shape:\n    '/' : '÷'\n")
        val asked = SchemaManager.installPackageFromMarketDir(context, "import_b", "b", switchEnabled = false)
        assertFalse(asked.success)
        assertEquals(listOf("lince 的标点表"), asked.conflicts.map { it.fileName })
        assertTrue(File(rime, "lince.custom.yaml").readText().contains("cyime_pkgdefault_import_a:"))
        val replaced = SchemaManager.installPackageFromMarketDir(context, "import_b", "b", switchEnabled = false,
            replaceConflictingFiles = true)
        assertTrue(replaced.failureReason, replaced.success)
        assertTrue(File(rime, "lince.custom.yaml").readText().contains("cyime_pkgdefault_import_b:"))
        // 卸载后改回原来那个包的。
        assertTrue(uninstall("import_b").success)
        PackageDefaults.sync(context)
        assertTrue(File(rime, "lince.custom.yaml").readText().contains("cyime_pkgdefault_import_a:"))

        zipPackage("import_ref", "other.schema.yaml" to schema.replace("lince", "other"),
            "default.yaml" to "punctuator:\n  half_shape:\n    __include: elsewhere:/x\n")
        val explained = SchemaManager.installPackageFromMarketDir(context, "import_ref", "ref", switchEnabled = false)
        assertTrue(explained.failureReason, explained.success)
        assertEquals(listOf(PackageDefaults.rejectNote("标点表引用了别的配置")), explained.notes)
    }
}
