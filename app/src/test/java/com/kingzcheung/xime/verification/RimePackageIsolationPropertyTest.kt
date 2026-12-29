package com.kingzcheung.xime.verification

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.settings.PackageDefaults
import com.kingzcheung.xime.settings.RimeYamlCheck
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SchemaManifestManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.SpellingPatches
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * 第三方 Rime 方案导入与配置隔离试点属性测试 + 故障注入 + Fuzz 测试。
 *
 * 覆盖注册表约束：RIME-001、RIME-002、RIME-005、RIME-007、RIME-008。
 * 直接驱动真实 SchemaManager / SchemaManifestManager / PackageDefaults / SpellingPatches /
 * RimeConfigHelper / RimeYamlCheck 与真实文件系统归档（ZIP & TAR.GZ），不 Mock 核心实现。
 */
class RimePackageIsolationPropertyTest {

    private data class Env(val root: File, val filesDir: File, val cacheDir: File, val rimeDir: File, val context: Context) {
        fun cleanup() {
            root.deleteRecursively()
        }
    }

    private fun newEnv(prefix: String = "rime-prop-"): Env {
        val root = Files.createTempDirectory(prefix).toFile()
        val files = File(root, "files").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val rime = File(files, "rime").apply { mkdirs() }
        val assets: AssetManager = mock()
        val prefsMap = mutableMapOf<String, InMemorySharedPreferences>()
        val context: Context = mock {
            on { filesDir } doReturn files
            on { cacheDir } doReturn cache
            on { getAssets() } doReturn assets
            on { getSharedPreferences(org.mockito.kotlin.any(), org.mockito.kotlin.any()) } doAnswer { inv ->
                prefsMap.getOrPut(inv.getArgument(0)) { InMemorySharedPreferences() }
            }
        }
        return Env(root, files, cache, rime, context)
    }

    private fun writeFile(dir: File, rel: String, text: String): File =
        File(dir, rel).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun snapshotDir(dir: File): Map<String, String> {
        if (!dir.exists()) return emptyMap()
        return dir.walkTopDown()
            .filter { it.isFile }
            .associate { f ->
                f.toRelativeString(dir).replace('\\', '/') to SchemaManager.sha256Hex(f.readBytes())
            }
            .toSortedMap()
    }

    private fun writeZip(dest: File, entries: Map<String, ByteArray>) {
        dest.parentFile!!.mkdirs()
        ZipOutputStream(FileOutputStream(dest)).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun writeTarGz(dest: File, entries: Map<String, ByteArray>) {
        dest.parentFile!!.mkdirs()
        TarArchiveOutputStream(GzipCompressorOutputStream(FileOutputStream(dest))).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, bytes) in entries) {
                val entry = TarArchiveEntry(name)
                entry.size = bytes.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
    }

    private fun seedBuiltinBaseline(env: Env) = runBlocking {
        writeFile(env.rimeDir, "default.yaml", "schema_list:\n  - schema: rime_ice\npunctuator:\n  half_shape:\n    '/': '、'\n")
        writeFile(
            env.rimeDir,
            "default.custom.yaml",
            "patch:\n  schema_list:\n    - schema: rime_ice\n  menu:\n    page_size: 20\n  punctuator:\n    half_shape:\n      '/': {commit: '、'}\n",
        )
        writeFile(env.rimeDir, "xime.yaml", "version: builtin-system\n")
        writeFile(env.rimeDir, "xime.custom.yaml", "skin: user-original-skin\n")
        writeFile(env.rimeDir, "custom_phrase.txt", "user_phrase\tcy\t100\n")
        writeFile(env.rimeDir, "installation.yaml", "installation_id: user-device-id\n")
        writeFile(env.rimeDir, "rime_ice.userdb/00001.log", "learned-entry-v1\n")
        writeFile(env.rimeDir, "themes/user_bg.png", "PNG-ORIGINAL-USER-BG")
        writeFile(
            env.rimeDir,
            "rime_ice.schema.yaml",
            "schema:\n  schema_id: rime_ice\n  name: 雾凇拼音\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n",
        )
        writeFile(
            env.rimeDir,
            "t9_pinyin.schema.yaml",
            "schema:\n  schema_id: t9_pinyin\n  name: 九键拼音\npunctuator:\n  import_preset: default\n",
        )
        writeFile(env.rimeDir, "rime_ice.dict.yaml", "name: rime_ice\n")
        assertTrue(
            SchemaManifestManager.createManifest(
                env.context,
                SchemaManifestManager.BUILTIN_PACKAGE_ID,
                "系统内置方案",
                extractedFiles = listOf("rime_ice.schema.yaml", "t9_pinyin.schema.yaml", "rime_ice.dict.yaml"),
            ),
        )
        // 模拟已完成首装迁移的用户态，避免首次读取 getEnabledSchemas 触发一次性内置补齐改写 schema_list
        SettingsPreferences.setBuiltinSchemasMerged(env.context, true)
        SettingsPreferences.getPrefsPublic(env.context).edit()
            .putBoolean("japanese_schemas_added_v1", true)
            .putBoolean("cyime_chinese_defaults_v1", true)
            .commit()
    }

    private enum class ArchiveFormat { ZIP, TAR_GZ }

    private data class RandomThirdPartyPackage(
        val packageId: String,
        val schemaId: String,
        val format: ArchiveFormat,
        val wrapperDir: String,
        val slashMapping: String,
        val includeFullShape: Boolean,
        val includeProtectedPoison: Boolean,
        val includeUserConfigConflict: Boolean,
        val includeFakePkgDefault: Boolean,
        val includeZipSlip: Boolean,
        val includeAppleDouble: Boolean,
        val includeBuiltinSchemaCopy: Boolean,
        val inheritStyle: Int,
        val fromMarket: Boolean,
    )

    private fun randomPackage(r: Random): RandomThirdPartyPackage {
        val suffix = r.nextInt(100, 9999)
        val wrappers = listOf("", "rime-third-main/", "release/rime/")
        val slashValues = listOf("/", "÷", "／", "、", "|")
        return RandomThirdPartyPackage(
            packageId = "pkg_$suffix",
            schemaId = "third_$suffix",
            format = if (r.nextBoolean()) ArchiveFormat.ZIP else ArchiveFormat.TAR_GZ,
            wrapperDir = wrappers[r.nextInt(wrappers.size)],
            slashMapping = slashValues[r.nextInt(slashValues.size)],
            includeFullShape = r.nextBoolean(),
            includeProtectedPoison = r.nextBoolean(),
            includeUserConfigConflict = r.nextBoolean(),
            includeFakePkgDefault = r.nextBoolean(),
            includeZipSlip = r.nextBoolean(),
            includeAppleDouble = r.nextBoolean(),
            includeBuiltinSchemaCopy = r.nextBoolean(),
            inheritStyle = r.nextInt(3),
            fromMarket = r.nextBoolean(),
        )
    }

    private fun shrinkPackage(p: RandomThirdPartyPackage): Sequence<RandomThirdPartyPackage> = sequence {
        if (p.includeZipSlip) yield(p.copy(includeZipSlip = false))
        if (p.includeFakePkgDefault) yield(p.copy(includeFakePkgDefault = false))
        if (p.includeProtectedPoison) yield(p.copy(includeProtectedPoison = false))
        if (p.includeUserConfigConflict) yield(p.copy(includeUserConfigConflict = false))
        if (p.includeBuiltinSchemaCopy) yield(p.copy(includeBuiltinSchemaCopy = false))
        if (p.includeAppleDouble) yield(p.copy(includeAppleDouble = false))
        if (p.wrapperDir.isNotEmpty()) yield(p.copy(wrapperDir = ""))
        if (p.format == ArchiveFormat.TAR_GZ) yield(p.copy(format = ArchiveFormat.ZIP))
    }

    private fun buildPackageEntries(p: RandomThirdPartyPackage): LinkedHashMap<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        val w = p.wrapperDir
        val schemaText = when (p.inheritStyle) {
            0 -> "schema:\n  schema_id: ${p.schemaId}\n  name: Third\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n  full_shape:\n    __include: default:/punctuator/full_shape\n"
            1 -> "schema:\n  schema_id: ${p.schemaId}\n  name: Third\npunctuator:\n  import_preset: default\n"
            else -> "schema:\n  schema_id: ${p.schemaId}\n  name: Third\npunctuator:\n  half_shape:\n    __include: default:/punctuator/half_shape\n    '?': {commit: '？'}\n"
        }
        entries["${w}${p.schemaId}.schema.yaml"] = schemaText.toByteArray()
        entries["${w}${p.schemaId}.dict.yaml"] = "name: ${p.schemaId}\n".toByteArray()

        val defaultsYaml = buildString {
            appendLine("schema_list:")
            appendLine("  - schema: ${p.schemaId}")
            appendLine("switcher:")
            appendLine("  hotkeys: [F9]")
            appendLine("punctuator:")
            appendLine("  digit_separators: \",.:-\"")
            if (p.includeFullShape) {
                appendLine("  full_shape:")
                appendLine("    '/': ['／', '${p.slashMapping}']")
            }
            appendLine("  half_shape:")
            appendLine("    '/': '${p.slashMapping}'")
            appendLine("    ',': '，'")
        }
        entries["${w}default.yaml"] = defaultsYaml.toByteArray()

        if (p.includeProtectedPoison) {
            entries["${w}xime.yaml"] = "POISONED-XIME-YAML".toByteArray()
            entries["${w}custom_phrase.txt"] = "POISONED-PHRASE".toByteArray()
            entries["${w}default.custom.yaml"] = "patch:\n  schema_list: []\n".toByteArray()
            entries["${w}installation.yaml"] = "installation_id: poisoned\n".toByteArray()
            entries["${w}rime_ice.userdb/00001.log"] = "POISONED-USERDB".toByteArray()
            entries["${w}.registry.json"] = """{"poison":true}""".toByteArray()
        }
        if (p.includeUserConfigConflict) {
            entries["${w}xime.custom.yaml"] = "skin: third-party-override-${p.packageId}\n".toByteArray()
            entries["${w}themes/user_bg.png"] = "PNG-THIRD-PARTY".toByteArray()
        }
        if (p.includeFakePkgDefault) {
            entries["${w}${PackageDefaults.fileName("evil_spoof")}"] =
                "punctuator:\n  half_shape:\n    '/': 'EVIL'\n".toByteArray()
        }
        if (p.includeZipSlip) {
            entries["${w}../../escaped_${p.packageId}.yaml"] = "ESCAPED".toByteArray()
        }
        if (p.includeAppleDouble) {
            entries["__MACOSX/${w}._${p.schemaId}.schema.yaml"] = "APPLEDOUBLE".toByteArray()
        }
        if (p.includeBuiltinSchemaCopy) {
            // 与内置 rime_ice 一字不差，测试内置方案绝不被第三方包接管标点。
            entries["${w}rime_ice.schema.yaml"] =
                "schema:\n  schema_id: rime_ice\n  name: 雾凇拼音\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n".toByteArray()
        }
        return entries
    }

    private fun stageArchive(env: Env, p: RandomThirdPartyPackage, entries: Map<String, ByteArray>) {
        val marketDir = SchemaManager.getMarketDir(env.context, p.packageId).apply { mkdirs() }
        when (p.format) {
            ArchiveFormat.ZIP -> writeZip(File(marketDir, "${p.packageId}.zip"), entries)
            ArchiveFormat.TAR_GZ -> writeTarGz(File(marketDir, "${p.packageId}.tar.gz"), entries)
        }
    }

    @Test
    fun rime001_randomPackagesNeverSilentlyModifyProtectedOrUserConfigs() {
        val edgeCases = listOf(
            RandomThirdPartyPackage("pkg_edge1", "third_edge1", ArchiveFormat.ZIP, "", "/", true, true, true, true, true, true, true, 0, false),
            RandomThirdPartyPackage("pkg_edge2", "third_edge2", ArchiveFormat.TAR_GZ, "outer/", "÷", false, true, true, true, true, true, false, 1, true),
        )
        ContractProperty.forAll(
            invariantId = "RIME-001",
            propertyName = "randomPackagesNeverSilentlyModifyProtectedOrUserConfigs",
            defaultSeed = 2026121901L,
            defaultIterations = 60,
            edgeCases = edgeCases,
            shrink = ::shrinkPackage,
            generate = ::randomPackage,
        ) { pkg ->
            val env = newEnv("rime001-")
            try {
                seedBuiltinBaseline(env)
                val protectedPaths = listOf(
                    "default.yaml",
                    "default.custom.yaml",
                    "xime.yaml",
                    "custom_phrase.txt",
                    "installation.yaml",
                    "rime_ice.userdb/00001.log",
                )
                val userPaths = listOf("xime.custom.yaml", "themes/user_bg.png")
                val beforeProtected = protectedPaths.associateWith {
                    SchemaManager.sha256Hex(File(env.rimeDir, it).readBytes())
                }
                val beforeUser = userPaths.associateWith {
                    SchemaManager.sha256Hex(File(env.rimeDir, it).readBytes())
                }
                val entries = buildPackageEntries(pkg)
                stageArchive(env, pkg, entries)

                val result = runBlocking {
                    SchemaManager.installPackageFromMarketDir(
                        context = env.context,
                        packageId = pkg.packageId,
                        displayName = pkg.packageId,
                        fromMarket = pkg.fromMarket,
                        switchEnabled = false,
                        replaceConflictingFiles = false,
                        overwriteUserConfig = !pkg.fromMarket,
                    )
                }

                // 0. 第一道防线（导入解压层）必须独立拦截系统核心文件与伪造包标点文件，不得完全依赖下游兜底。
                assertTrue("default.yaml 必须由第一道防线拦截", SchemaManager.isProtectedImportName("${pkg.wrapperDir}default.yaml"))
                assertTrue("xime.yaml 必须由第一道防线拦截", SchemaManager.isProtectedImportName("${pkg.wrapperDir}xime.yaml"))
                assertTrue("custom_phrase.txt 必须由第一道防线拦截", SchemaManager.isProtectedImportName("${pkg.wrapperDir}custom_phrase.txt"))
                assertTrue("伪造包标点文件必须由第一道防线拦截", SchemaManager.isProtectedImportName(PackageDefaults.fileName("evil_spoof")))

                // 1. 无论成功还是因冲突拦截，所有受保护系统文件和学习记录必须 100% 字节级未变。
                for ((path, expectedHash) in beforeProtected) {
                    val file = File(env.rimeDir, path)
                    assertTrue("受保护文件 $path 不得被删除", file.isFile)
                    assertEquals("受保护文件 $path 被静默篡改", expectedHash, SchemaManager.sha256Hex(file.readBytes()))
                }
                // 2. 无论成功与否，zip-slip 逃逸文件绝不得落盘到 rime 目录之外。
                assertFalse(File(env.filesDir, "escaped_${pkg.packageId}.yaml").exists())
                assertFalse(File(env.root, "escaped_${pkg.packageId}.yaml").exists())
                // 3. 包伪造的 cyime_pkgdefault_* 文件绝不得落盘。
                assertFalse(File(env.rimeDir, PackageDefaults.fileName("evil_spoof")).exists())

                // 4. 在未确认冲突（replaceConflictingFiles=false）前提下，用户已有个人配置字节级绝不可变。
                for ((path, expectedHash) in beforeUser) {
                    assertEquals("用户个人配置 $path 在未确认前被覆盖", expectedHash, SchemaManager.sha256Hex(File(env.rimeDir, path).readBytes()))
                }
                if (pkg.includeZipSlip) {
                    assertFalse("携带 zip-slip 越界条目的恶意包必须被拒绝", result.success)
                } else if (pkg.includeUserConfigConflict && !pkg.fromMarket) {
                    assertFalse("本地包携带不同个人配置且未确认冲突时必须拒绝静默安装", result.success)
                    assertTrue(
                        "冲突列表必须包含被改动的个人配置: ${result.conflicts.map { it.fileName }}",
                        result.conflicts.map { it.fileName }.containsAll(listOf("xime.custom.yaml", "themes/user_bg.png")),
                    )
                } else {
                    assertTrue("无冲突或市场包保留用户配置时应安装成功: ${result.failureReason}", result.success)
                }
            } finally {
                env.cleanup()
            }
        }
    }

    private data class UserPatchCase(val patchKind: Int, val userValue: String, val pkgSlash: String)

    @Test
    fun rime001_userCustomPunctuationAlwaysWinsOverPackageDefaults() {
        ContractProperty.forAll(
            invariantId = "RIME-001",
            propertyName = "userCustomPunctuationAlwaysWinsOverPackageDefaults",
            defaultSeed = 2026121902L,
            defaultIterations = 80,
            generate = { r ->
                val vals = listOf("USER_SLASH", "／", "/", "自定义")
                UserPatchCase(r.nextInt(4), vals[r.nextInt(vals.size)], listOf("/", "÷", "|")[r.nextInt(3)])
            },
        ) { c ->
            val env = newEnv("rime001-user-")
            try {
                val schema = """
                    |schema:
                    |  schema_id: custom_third
                    |punctuator:
                    |  __include: default:/punctuator
                    |  half_shape:
                    |    __include: default:/punctuator/half_shape
                    |    '?': {commit: 'SCHEMA_Q'}
                    |""".trimMargin()
                val defaults = "punctuator:\n  half_shape:\n    '/': '${c.pkgSlash}'\n  full_shape:\n    '/': '／'\n"
                writeFile(env.rimeDir, "custom_third.schema.yaml", schema)
                val keptName = PackageDefaults.fileName("pkg_u")
                writeFile(env.rimeDir, keptName, PackageDefaults.extract(defaults)!!)
                writeFile(
                    SchemaManifestManager.getManifestsDir(env.context),
                    "pkg_u.json",
                    """{"installedAt":"2026-12-18T10:00:00+0900","files":{"custom_third.schema.yaml":{},"$keptName":{}}}""",
                )

                val userText = when (c.patchKind) {
                    0 -> "patch:\n  \"punctuator\": {\"half_shape\": {\"/\": \"${c.userValue}\"}}\n"
                    1 -> "patch:\n  \"punctuator/half_shape\": {\"/\": \"${c.userValue}\"}\n"
                    2 -> "patch:\n  \"punctuator/half_shape/?\": \"${c.userValue}\"\n"
                    else -> "patch:\n  \"broken\": [unclosed\n"
                }
                val customFile = writeFile(env.rimeDir, "custom_third.custom.yaml", userText)
                PackageDefaults.sync(env.context, env.rimeDir)
                val after = customFile.readText()

                when (c.patchKind) {
                    0 -> {
                        assertTrue("用户整段 punctuator 必须保留", after.contains(c.userValue))
                        assertFalse("用户已写整段 punctuator 时不得写入包标点覆盖", after.contains("cyime_pkgdefault_pkg_u:"))
                    }
                    1 -> {
                        assertTrue("用户 half_shape 必须保留", after.contains(c.userValue))
                        assertFalse("用户已写 half_shape 时不得写入包 half_shape", after.contains("cyime_pkgdefault_pkg_u:/punctuator/half_shape"))
                    }
                    2 -> {
                        assertTrue("用户单键必须保留", after.contains("\"punctuator/half_shape/?\": \"${c.userValue}\""))
                        assertFalse("方案同名键不得覆盖用户单键", after.contains("SCHEMA_Q"))
                    }
                    else -> {
                        assertEquals("损坏的用户 custom.yaml 必须原样不动", userText, after)
                    }
                }
            } finally {
                env.cleanup()
            }
        }
    }

    @Test
    fun rime002_thirdPartyPunctuationNeverPollutesBuiltinSchemasOrDefaults() {
        ContractProperty.forAll(
            invariantId = "RIME-002",
            propertyName = "thirdPartyPunctuationNeverPollutesBuiltinSchemasOrDefaults",
            defaultSeed = 2026121903L,
            defaultIterations = 60,
            shrink = ::shrinkPackage,
            generate = { r -> randomPackage(r).copy(includeUserConfigConflict = false, includeZipSlip = false) },
        ) { pkg ->
            val env = newEnv("rime002-")
            try {
                seedBuiltinBaseline(env)
                val defaultBefore = File(env.rimeDir, "default.yaml").readText()
                val defaultCustomBefore = File(env.rimeDir, "default.custom.yaml").readText()
                stageArchive(env, pkg, buildPackageEntries(pkg))

                val installed = runBlocking {
                    SchemaManager.installPackageFromMarketDir(
                        context = env.context,
                        packageId = pkg.packageId,
                        displayName = pkg.packageId,
                        fromMarket = true,
                        switchEnabled = false,
                    )
                }
                assertTrue("第三方包应正常安装: ${installed.failureReason}", installed.success)

                // 1. 共享 default.yaml 与 default.custom.yaml 零变动
                assertEquals(defaultBefore, File(env.rimeDir, "default.yaml").readText())
                assertEquals(defaultCustomBefore, File(env.rimeDir, "default.custom.yaml").readText())

                // 2. 内置方案绝不被第三方包接管标点（即使包内携带了同名 rime_ice.schema.yaml）
                for (builtinId in listOf("rime_ice", "t9_pinyin")) {
                    val builtinCustom = File(env.rimeDir, "$builtinId.custom.yaml")
                    if (builtinCustom.isFile) {
                        assertFalse(
                            "内置方案 $builtinId 被第三方标点污染: ${builtinCustom.readText()}",
                            builtinCustom.readText().contains("cyime_pkgdefault_"),
                        )
                    }
                }

                // 3. 第三方独有方案正确指向本包的独立标点文件
                val thirdCustom = File(env.rimeDir, "${pkg.schemaId}.custom.yaml")
                assertTrue("第三方方案应生成独立标点补丁", thirdCustom.isFile)
                val expectedConfigId = PackageDefaults.fileName(pkg.packageId).removeSuffix(".yaml")
                assertTrue(
                    "第三方方案补丁未指向 $expectedConfigId: ${thirdCustom.readText()}",
                    thirdCustom.readText().contains("$expectedConfigId:/punctuator/half_shape"),
                )

                // 4. 卸载后隔离文件与补丁块均清理干净，内置配置仍未受影响
                val uninstalled = runBlocking { SchemaManager.uninstallPackage(env.context, pkg.packageId) }
                assertTrue("卸载失败: ${uninstalled.message}", uninstalled.success)
                assertFalse(File(env.rimeDir, PackageDefaults.fileName(pkg.packageId)).exists())
                assertFalse(thirdCustom.exists() && thirdCustom.readText().contains(PackageDefaults.START))
                assertEquals(defaultBefore, File(env.rimeDir, "default.yaml").readText())
                assertEquals(defaultCustomBefore, File(env.rimeDir, "default.custom.yaml").readText())
            } finally {
                env.cleanup()
            }
        }
    }

    @Test
    fun rime002_extractPunctuatorIsIdempotentAndRejectsUnsafeTables() {
        ContractProperty.forAll(
            invariantId = "RIME-002",
            propertyName = "extractPunctuatorIsIdempotentAndRejectsUnsafeTables",
            defaultSeed = 2026121904L,
            defaultIterations = 120,
            generate = { r ->
                val keys = listOf("/", ",", ".", ";", ":", "?", "!", "\\", "-")
                val vals = listOf("/", "、", "，", "。", "÷", "；", "：", "？", "！")
                val halfLines = (0 until r.nextInt(1, 6)).map {
                    "    '${keys[r.nextInt(keys.size)]}': '${vals[r.nextInt(vals.size)]}'"
                }.distinctBy { it.substringBefore(':') }
                val includeFull = r.nextBoolean()
                val prefix = if (r.nextBoolean()) "\uFEFF" else ""
                val extraHeader = if (r.nextBoolean()) "switcher:\n  hotkeys: [F4]\nschema_list:\n  - schema: demo\n" else ""
                buildString {
                    append(prefix)
                    append(extraHeader)
                    appendLine("punctuator:")
                    appendLine("  half_shape:")
                    halfLines.forEach(::appendLine)
                    if (includeFull) {
                        appendLine("  full_shape:")
                        appendLine("    '/': ['／', '÷']")
                    }
                    if (r.nextBoolean()) appendLine("recognizer:\n  patterns:\n    email: '^[A-Za-z]+$'")
                }
            },
        ) { defaultsText ->
            val extracted = PackageDefaults.extract(defaultsText)
            assertNotNull("合法自包含标点表应可抽出:\n$defaultsText", extracted)
            extracted!!
            assertNull("合法标点表不应有 rejectReason", PackageDefaults.rejectReason(defaultsText))
            assertFalse("抽出的内容不得混入 switcher", extracted.contains("switcher:"))
            assertFalse("抽出的内容不得混入 schema_list", extracted.contains("schema_list:"))
            assertFalse("抽出的内容不得混入 recognizer", extracted.contains("recognizer:"))
            assertEquals("PackageDefaults.extract 必须幂等", extracted, PackageDefaults.extract(extracted))
        }

        val unsafeKinds = listOf("__include", "__patch", "__append", "__merge", "import_preset")
        ContractProperty.forAll(
            invariantId = "RIME-002",
            propertyName = "unsafePunctuatorTablesAlwaysRejectedWithReason",
            defaultSeed = 2026121905L,
            defaultIterations = 80,
            generate = { r ->
                when (r.nextInt(4)) {
                    0 -> {
                        val ref = unsafeKinds[r.nextInt(unsafeKinds.size)]
                        "punctuator:\n  half_shape:\n    $ref: other:/punctuator/half_shape\n"
                    }
                    1 -> "punctuator:\n  half_shape: {\"/\": [\n" // broken YAML
                    2 -> "punctuator:\n  digit_separators: \",.\"\n" // missing half_shape & full_shape
                    else -> "punctuator:\n  half_shape:\n" + (0 until 4500).joinToString("") { "    \"k$it\": \"value_padding_$it\"\n" } // > 64KB
                }
            },
        ) { unsafeText ->
            assertNull("不安全标点表必须拒收", PackageDefaults.extract(unsafeText))
            assertNotNull("不安全标点表必须提供可读拒绝原因", PackageDefaults.rejectReason(unsafeText))
        }
    }

    private enum class FaultKind {
        CORRUPT_ZIP_BYTES,
        TRUNCATED_ZIP,
        EMPTY_ZIP,
        INVALID_SCHEMA_NO_ID,
        SCHEMA_ID_MISMATCH,
        SCHEMAS_ONLY_IN_SUBDIR,
        ZIP_SLIP_STAGED_DIRECT,
        UNINSTALL_MISSING_BACKUP,
        UNINSTALL_CORRUPTED_BACKUP,
    }

    @Test
    fun rime005_faultInjectedImportsAndUninstallsPreserveExistingSchemasAtomically() {
        ContractProperty.forAll(
            invariantId = "RIME-005",
            propertyName = "faultInjectedImportsAndUninstallsPreserveExistingSchemasAtomically",
            defaultSeed = 2026121906L,
            defaultIterations = 45,
            edgeCases = FaultKind.entries,
            generate = { r -> FaultKind.entries[r.nextInt(FaultKind.entries.size)] },
        ) { fault ->
            val env = newEnv("rime005-")
            try {
                seedBuiltinBaseline(env)
                // 预装一个合法第三方包 existing_pkg，确保故障发生后已有第三方与内置方案皆完好。
                val existingZip = File(SchemaManager.getMarketDir(env.context, "existing_pkg").apply { mkdirs() }, "existing_pkg.zip")
                writeZip(
                    existingZip,
                    mapOf(
                        "existing_s.schema.yaml" to "schema:\n  schema_id: existing_s\n  name: Existing\n".toByteArray(),
                        "rime_ice.dict.yaml" to "existing-override-dict\n".toByteArray(),
                    ),
                )
                assertTrue(
                    runBlocking {
                        SchemaManager.installPackageFromMarketDir(
                            env.context, "existing_pkg", "Existing",
                            switchEnabled = false, replaceConflictingFiles = true,
                        ).success
                    },
                )

                val rimeBefore = snapshotDir(env.rimeDir)
                val registryBefore = SchemaManifestManager.loadRegistryBlocking(env.context)
                val schemasBefore = SchemaManager.discoverSchemas(env.context).map { it.schemaId }.toSet()

                when (fault) {
                    FaultKind.CORRUPT_ZIP_BYTES -> {
                        val m = SchemaManager.getMarketDir(env.context, "bad_corrupt").apply { mkdirs() }
                        File(m, "bad.zip").writeBytes("NOT-A-VALID-ZIP-PAYLOAD".toByteArray())
                        val res = runBlocking { SchemaManager.installPackageFromMarketDir(env.context, "bad_corrupt", "bad", switchEnabled = false) }
                        assertFalse(res.success)
                    }
                    FaultKind.TRUNCATED_ZIP -> {
                        val m = SchemaManager.getMarketDir(env.context, "bad_trunc").apply { mkdirs() }
                        val tmpZip = File(m, "tmp.zip")
                        writeZip(tmpZip, mapOf("x.schema.yaml" to "schema:\n  schema_id: x\n  name: X\n".toByteArray()))
                        val raw = tmpZip.readBytes()
                        File(m, "bad.zip").writeBytes(raw.copyOf(raw.size / 2))
                        tmpZip.delete()
                        val res = runBlocking { SchemaManager.installPackageFromMarketDir(env.context, "bad_trunc", "bad", switchEnabled = false) }
                        assertFalse(res.success)
                    }
                    FaultKind.EMPTY_ZIP -> {
                        val m = SchemaManager.getMarketDir(env.context, "bad_empty").apply { mkdirs() }
                        writeZip(File(m, "empty.zip"), emptyMap())
                        val res = runBlocking { SchemaManager.installPackageFromMarketDir(env.context, "bad_empty", "bad", switchEnabled = false) }
                        assertFalse(res.success)
                    }
                    FaultKind.INVALID_SCHEMA_NO_ID -> {
                        val m = SchemaManager.getMarketDir(env.context, "bad_noid").apply { mkdirs() }
                        writeZip(File(m, "bad.zip"), mapOf("existing_s.schema.yaml" to "not_a_schema: true\n".toByteArray()))
                        val res = runBlocking {
                            SchemaManager.installPackageFromMarketDir(env.context, "bad_noid", "bad", switchEnabled = false, replaceConflictingFiles = true)
                        }
                        assertFalse(res.success)
                    }
                    FaultKind.SCHEMA_ID_MISMATCH -> {
                        val m = SchemaManager.getMarketDir(env.context, "bad_mismatch").apply { mkdirs() }
                        writeZip(File(m, "bad.zip"), mapOf("wrong_name.schema.yaml" to "schema:\n  schema_id: actual_name\n  name: A\n".toByteArray()))
                        val res = runBlocking { SchemaManager.installPackageFromMarketDir(env.context, "bad_mismatch", "bad", switchEnabled = false) }
                        assertFalse(res.success)
                    }
                    FaultKind.SCHEMAS_ONLY_IN_SUBDIR -> {
                        val m = SchemaManager.getMarketDir(env.context, "bad_subdir").apply { mkdirs() }
                        writeZip(
                            File(m, "bad.zip"),
                            mapOf(
                                "a/one.schema.yaml" to "schema:\n  schema_id: one\n  name: One\n".toByteArray(),
                                "b/two.schema.yaml" to "schema:\n  schema_id: two\n  name: Two\n".toByteArray(),
                            ),
                        )
                        val res = runBlocking { SchemaManager.installPackageFromMarketDir(env.context, "bad_subdir", "bad", switchEnabled = false) }
                        assertFalse(res.success)
                    }
                    FaultKind.ZIP_SLIP_STAGED_DIRECT -> {
                        val staged = File(env.cacheDir, "staged-bad").apply { mkdirs() }
                        writeFile(staged, "rime_ice.dict.yaml", "poisoned-before-fail\n")
                        val threw = runCatching {
                            runBlocking {
                                SchemaManifestManager.installStagedFiles(
                                    env.context, "bad_slip", "bad", "1", true, staged,
                                    listOf("rime_ice.dict.yaml", "../escape.yaml"),
                                )
                            }
                        }.isFailure
                        assertTrue("越界路径必须触发回滚异常", threw)
                    }
                    FaultKind.UNINSTALL_MISSING_BACKUP -> {
                        File(env.filesDir, ".schema-file-versions").deleteRecursively()
                        val res = runBlocking { SchemaManager.uninstallPackage(env.context, "existing_pkg") }
                        assertFalse("缺少恢复版本时必须中止卸载", res.success)
                    }
                    FaultKind.UNINSTALL_CORRUPTED_BACKUP -> {
                        val verDir = File(env.filesDir, ".schema-file-versions")
                        verDir.listFiles().orEmpty().forEach { it.writeText("CORRUPTED-BACKUP-CONTENT") }
                        val res = runBlocking { SchemaManager.uninstallPackage(env.context, "existing_pkg") }
                        assertFalse("恢复版本哈希损坏时必须中止卸载", res.success)
                    }
                }

                // 故障后核心断言：rime 目录字节快照、注册表、已有可发现方案必须 100% 保持原样！
                assertEquals("故障 $fault 后 rime 目录发生残留或破坏", rimeBefore, snapshotDir(env.rimeDir))
                assertEquals("故障 $fault 后注册表未回滚", registryBefore, SchemaManifestManager.loadRegistryBlocking(env.context))
                assertEquals(
                    "故障 $fault 后原有方案不可发现",
                    schemasBefore,
                    SchemaManager.discoverSchemas(env.context).map { it.schemaId }.toSet(),
                )
            } finally {
                env.cleanup()
            }
        }
    }

    @Test
    fun rime007_packagePunctuationAndSpellingPatchesStayIndependentAndIdempotent() {
        ContractProperty.forAll(
            invariantId = "RIME-007",
            propertyName = "packagePunctuationAndSpellingPatchesStayIndependentAndIdempotent",
            defaultSeed = 2026121907L,
            defaultIterations = 80,
            generate = { r -> List(r.nextInt(3, 12)) { r.nextInt(4) } },
        ) { ops ->
            val env = newEnv("rime007-")
            try {
                val schemaText = "schema:\n  schema_id: demo_p\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n"
                val defaultsText = "punctuator:\n  half_shape:\n    '/': '/'\n"
                writeFile(env.rimeDir, "demo_p.schema.yaml", schemaText)
                val keptName = PackageDefaults.fileName("pkg_ind")
                writeFile(env.rimeDir, keptName, PackageDefaults.extract(defaultsText)!!)
                writeFile(
                    SchemaManifestManager.getManifestsDir(env.context),
                    "pkg_ind.json",
                    """{"installedAt":"2026-12-18T12:00:00+0900","files":{"demo_p.schema.yaml":{},"$keptName":{}}}""",
                )
                val custom = File(env.rimeDir, "demo_p.custom.yaml")
                var spellingOn = false
                var pkgSynced = false

                for (op in ops) {
                    when (op) {
                        0 -> {
                            val current = if (custom.isFile) custom.readText() else ""
                            val rules = listOf("\"speller/algebra/+\": [derive/^n/l/]")
                            custom.writeText(SpellingPatches.patch(current, rules)!!)
                            spellingOn = true
                        }
                        1 -> {
                            val current = if (custom.isFile) custom.readText() else ""
                            custom.writeText(SpellingPatches.patch(current, emptyList())!!)
                            spellingOn = false
                        }
                        2 -> {
                            PackageDefaults.sync(env.context, env.rimeDir)
                            pkgSynced = true
                        }
                        else -> {
                            // 幂等性检查：同步过一次以后，不管中间开过、关过几次拼写补丁，再同步都必须返回 false 且不改写文件
                            // （以前跨块会重排，已知反例 CE-004，2026-12-25 修）
                            if (pkgSynced) {
                                val beforeText = if (custom.isFile) custom.readText() else ""
                                assertFalse("包标点没变化时 PackageDefaults.sync 必须返回 false", PackageDefaults.sync(env.context, env.rimeDir))
                                assertEquals(beforeText, if (custom.isFile) custom.readText() else "")
                            }
                        }
                    }
                    val text = if (custom.isFile) custom.readText() else ""
                    if (spellingOn) assertTrue("拼写块被误删: $text", text.contains("CYIME SPELLING"))
                    else assertFalse("拼写块关闭后未清理: $text", text.contains("CYIME SPELLING"))
                    if (pkgSynced) assertTrue("包标点块被拼写操作破坏: $text", text.contains("cyime_pkgdefault_pkg_ind:/punctuator/half_shape"))
                }
            } finally {
                env.cleanup()
            }
        }
    }

    @Test
    fun rime008_fuzzMalformedYamlAndPathsNeverCrashParsers() {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789:/\\_-'\"[]{}\n\r\t #!@.,?*__includeimport_preset\uFEFF\u0000"
        ContractProperty.forAll(
            invariantId = "RIME-008",
            propertyName = "fuzzMalformedYamlAndPathsNeverCrashParsers",
            defaultSeed = 2026121908L,
            defaultIterations = 250,
            edgeCases = listOf(
                "",
                "\uFEFF",
                "patch:\n  patch:\n",
                "punctuator:\n  half_shape: [1, 2, {",
                "patch:\r\n  schema_list:\r\n    - schema: a\r\n  menu:\r\n    page_size: xyz\r\n",
                "punctuator:\n  half_shape:\n    '/': {commit: '、'}\n",
            ),
            generate = { r ->
                val len = r.nextInt(0, 220)
                buildString(len) {
                    repeat(len) { append(alphabet[r.nextInt(alphabet.length)]) }
                }
            },
        ) { fuzzText ->
            // 所有解析/修补入口在任意畸形输入下均不得抛出未捕获异常
            PackageDefaults.extract(fuzzText)
            PackageDefaults.rejectReason(fuzzText)
            PackageDefaults.punctuationParts(fuzzText, fuzzText, "cyime_pkgdefault_fuzz")
            PackageDefaults.patchKeys(fuzzText)
            RimeConfigHelper.patchDefaultCustomContent(fuzzText, 20)
            RimeConfigHelper.migrateLegacySwitcherHotkeys(fuzzText)
            SchemaManager.replaceSchemaListBlock(fuzzText, listOf("rime_ice", "t9_pinyin"))
            RimeYamlCheck.problem(fuzzText)

            val fakeEntries = fuzzText.lines().filter { it.isNotEmpty() }.take(12)
            SchemaManager.findSchemaBaseDir(fakeEntries)
            fakeEntries.forEach { SchemaManager.isProtectedImportName(it) }
        }
    }

    private fun SchemaManifestManager.loadRegistryBlocking(context: Context): String =
        runBlocking { loadRegistry(context).toString() }
}
