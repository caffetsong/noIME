package com.kingzcheung.xime.verification

import android.content.Context
import android.content.res.AssetManager
import com.kingzcheung.xime.settings.PackageDefaults
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SchemaManifestManager
import com.kingzcheung.xime.settings.SpellingPatches
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * 第三方 Rime 方案包多包生命周期有状态模型测试（Stateful Testing + Delta-Debugging 收缩）。
 *
 * 覆盖注册表约束：RIME-001、RIME-002、RIME-005、RIME-006、RIME-007。
 * 随机交错执行安装、冲突覆盖、重装升级、卸载、用户手改文件/补丁、拼写补丁开关、坏包故障注入与部署同步，
 * 每一步对照参考模型校验隔离性与一致性不变量；失败时自动将长序列收缩至最短复现步骤。
 */
class RimePackageLifecycleStatefulTest {

    private sealed interface Cmd {
        data class Install(
            val pkg: String,
            val schema: String,
            val slash: String,
            val hasPunctTable: Boolean,
            val replaceConflicts: Boolean,
            val alsoBundlesBuiltin: Boolean,
        ) : Cmd

        data class Uninstall(val pkg: String) : Cmd
        data class UserEditCustom(val schema: String, val mode: Int) : Cmd
        data class ToggleSpelling(val schema: String, val on: Boolean) : Cmd
        data class UserEditInstalledDict(val schema: String, val content: String) : Cmd
        data class InjectBadInstall(val pkg: String, val badSchema: String) : Cmd
        data object Sync : Cmd
    }

    private fun writeFile(dir: File, rel: String, text: String): File =
        File(dir, rel).apply { parentFile!!.mkdirs(); writeText(text) }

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

    @Test
    fun statefulPackageLifecyclePreservesIsolationAndConsistency() {
        val packages = listOf("pkg_alpha", "pkg_beta", "pkg_gamma")
        val schemas = listOf("lince", "flythird")
        val slashes = listOf("/", "÷", "|")

        ContractProperty.stateful(
            invariantId = "RIME-006",
            propertyName = "statefulPackageLifecyclePreservesIsolationAndConsistency",
            defaultSeed = 2026121910L,
            defaultSequences = 35,
            minSteps = 8,
            maxSteps = 18,
            generateStep = { r ->
                val pkg = packages[r.nextInt(packages.size)]
                val schema = schemas[r.nextInt(schemas.size)]
                when (r.nextInt(10)) {
                    0, 1, 2 -> Cmd.Install(
                        pkg = pkg,
                        schema = schema,
                        slash = slashes[r.nextInt(slashes.size)],
                        hasPunctTable = r.nextInt(5) != 0,
                        replaceConflicts = r.nextBoolean(),
                        alsoBundlesBuiltin = r.nextInt(4) == 0,
                    )
                    3, 4 -> Cmd.Uninstall(pkg)
                    5 -> Cmd.UserEditCustom(schema, r.nextInt(4))
                    6 -> Cmd.ToggleSpelling(schema, r.nextBoolean())
                    7 -> Cmd.UserEditInstalledDict(schema, "user-edited-${r.nextInt(100)}")
                    8 -> Cmd.InjectBadInstall("bad_${r.nextInt(3)}", schema)
                    else -> Cmd.Sync
                }
            },
        ) { sequence ->
            val root = Files.createTempDirectory("rime-fsm-").toFile()
            try {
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

                // 初始化内置方案与受保护系统基线
                val builtinSchemaText =
                    "schema:\n  schema_id: rime_ice\n  name: 雾凇\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n"
                writeFile(rime, "default.yaml", "schema_list:\n  - schema: rime_ice\npunctuator:\n  half_shape:\n    '/': '、'\n")
                writeFile(rime, "default.custom.yaml", "patch:\n  schema_list:\n    - schema: rime_ice\n  menu:\n    page_size: 20\n")
                writeFile(rime, "xime.yaml", "system: true\n")
                writeFile(rime, "custom_phrase.txt", "mine\tmy\t1\n")
                writeFile(rime, "rime_ice.userdb/00001.log", "learned-v1\n")
                writeFile(rime, "rime_ice.schema.yaml", builtinSchemaText)
                runBlocking {
                    SchemaManifestManager.createManifest(context, SchemaManifestManager.BUILTIN_PACKAGE_ID, "内置", extractedFiles = listOf("rime_ice.schema.yaml"))
                }

                val protectedBaseline = listOf(
                    "default.yaml",
                    "default.custom.yaml",
                    "xime.yaml",
                    "custom_phrase.txt",
                    "rime_ice.userdb/00001.log",
                ).associateWith { SchemaManager.sha256Hex(File(rime, it).readBytes()) }

                // 参考模型状态
                // pkg -> (该包清单累计拥有的 schema 集合, punctTextOrNull)；
                // SchemaManifestManager.createManifest 升级同包时保留历史 files 并集。
                val activePunctProviders = linkedMapOf<String, Pair<MutableSet<String>, String>>()
                // schema -> (0=none, 1=userWholePunct, 2=userBrokenYaml, 3=userOtherKey)
                val userCustomMode = mutableMapOf<String, Int>().withDefault { 0 }
                val userBrokenSnapshot = mutableMapOf<String, String>()
                val spellingEnabled = mutableMapOf<String, Boolean>().withDefault { false }
                val userEditedDict = mutableMapOf<String, String>()

                fun assertInvariants(stepIndex: Int, cmd: Cmd) {
                    val tag = "step=${stepIndex + 1} cmd=$cmd"
                    // 1. 受保护系统文件与学习数据字节级恒等
                    for ((rel, hash) in protectedBaseline) {
                        assertEquals("$tag 受保护文件 $rel 遭到修改", hash, SchemaManager.sha256Hex(File(rime, rel).readBytes()))
                    }

                    // 2. 内置方案永不被第三方包标点污染
                    val builtinCustom = File(rime, "rime_ice.custom.yaml")
                    if (builtinCustom.isFile) {
                        assertFalse("$tag 内置方案被第三方标点污染", builtinCustom.readText().contains("cyime_pkgdefault_"))
                    }

                    // 3. 每个第三方方案的包标点块一致性 & 无悬空引用 & 拼写块正交性
                    for (s in schemas) {
                        val customFile = File(rime, "$s.custom.yaml")
                        val customText = if (customFile.isFile) customFile.readText() else ""
                        val mode = userCustomMode.getValue(s)
                        val providers = activePunctProviders.filterValues { s in it.first }.keys
                        val schemaFileExists = File(rime, "$s.schema.yaml").isFile

                        if (mode == 2) {
                            assertEquals("$tag 损坏的用户 custom.yaml 被改写", userBrokenSnapshot[s], customText)
                            continue
                        }
                        if (mode == 1) {
                            assertFalse("$tag 用户写了整段 punctuator 却仍被包标点覆盖", customText.contains("cyime_pkgdefault_"))
                        }

                        if (spellingEnabled.getValue(s)) {
                            assertTrue("$tag $s 的拼写补丁块丢失", customText.contains("CYIME SPELLING"))
                        }

                        if (customText.contains(PackageDefaults.START)) {
                            // 绝不允许悬空引用！块里引用的 cyime_pkgdefault_*.yaml 必须真实存在且归属仍在安装的包
                            val refMatch = Regex("""(cyime_pkgdefault_[A-Za-z0-9_]+):/punctuator/""").find(customText)
                            assertTrue("$tag 存在空/非法包标点块:\n$customText", refMatch != null)
                            val refConfig = refMatch!!.groupValues[1]
                            val refFile = File(rime, "$refConfig.yaml")
                            assertTrue("$tag 存在悬空引用 $refConfig.yaml（文件不存在）", refFile.isFile)
                            assertTrue(
                                "$tag 补丁引用了已卸载或非提供包 $refConfig，当前合法提供包=$providers",
                                providers.any { PackageDefaults.fileName(it).removeSuffix(".yaml") == refConfig },
                            )
                        } else if (providers.isNotEmpty() && schemaFileExists && mode != 1) {
                            // 若有提供包、方案文件存在且用户未覆盖整段 punctuator，则 sync 后必然生效
                            if (cmd is Cmd.Sync || cmd is Cmd.Install || cmd is Cmd.Uninstall) {
                                assertTrue(
                                    "$tag 方案 $s 有合法提供包 $providers 但未生成标点补丁块",
                                    customText.contains(PackageDefaults.START),
                                )
                            }
                        }

                        // 若无任何提供包，在 Sync/Uninstall 之后绝不能残留包标点块或空壳 patch:
                        if (providers.isEmpty() && (cmd is Cmd.Sync || cmd is Cmd.Uninstall)) {
                            assertFalse("$tag 全部提供包卸载后仍残留包标点块", customText.contains(PackageDefaults.START))
                            if (customFile.isFile) {
                                val nonEmptyMeaningful = customText.lineSequence().any {
                                    it.isNotBlank() && !it.trimStart().startsWith('#') && it.trim() != "patch:"
                                }
                                assertTrue("$tag 残留了仅含空 patch: 的无效文件 $s.custom.yaml", nonEmptyMeaningful)
                            }
                        }

                        // 4. 用户手改过的词典文件在任何卸载后都必须保留用户编辑内容
                        val edited = userEditedDict[s]
                        if (edited != null) {
                            val dictFile = File(rime, "$s.dict.yaml")
                            assertTrue("$tag 用户手改的 $s.dict.yaml 被删除", dictFile.isFile)
                            assertEquals("$tag 用户手改的 $s.dict.yaml 内容丢失", edited, dictFile.readText())
                        }
                    }
                }

                for ((stepIndex, cmd) in sequence.withIndex()) {
                    when (cmd) {
                        is Cmd.Install -> {
                            val marketDir = SchemaManager.getMarketDir(context, cmd.pkg).apply { mkdirs() }
                            marketDir.listFiles().orEmpty().forEach { it.delete() }
                            val schemaText =
                                "schema:\n  schema_id: ${cmd.schema}\n  name: ${cmd.schema}\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n"
                            val entries = linkedMapOf<String, ByteArray>(
                                "${cmd.schema}.schema.yaml" to schemaText.toByteArray(),
                                "${cmd.schema}.dict.yaml" to "dict-from-${cmd.pkg}-${cmd.slash}\n".toByteArray(),
                            )
                            val defaultsText = if (cmd.hasPunctTable) {
                                "punctuator:\n  half_shape:\n    '/': '${cmd.slash}'\n"
                            } else {
                                "schema_list:\n  - schema: ${cmd.schema}\n"
                            }
                            entries["default.yaml"] = defaultsText.toByteArray()
                            if (cmd.alsoBundlesBuiltin) {
                                entries["rime_ice.schema.yaml"] = builtinSchemaText.toByteArray()
                            }
                            writeZip(File(marketDir, "${cmd.pkg}.zip"), entries)

                            // 检查是否应触发标点表冲突（另一已安装包对同方案给出了不同标点表）
                            val existingDifferentProvider = if (cmd.hasPunctTable) {
                                val incomingExtracted = PackageDefaults.extract(defaultsText)!!
                                val currentSource = PackageDefaults.bySchema(context, rime)[cmd.schema]
                                currentSource != null && currentSource.packageId != cmd.pkg && currentSource.text != incomingExtracted
                            } else false

                            val res = runBlocking {
                                SchemaManager.installPackageFromMarketDir(
                                    context = context,
                                    packageId = cmd.pkg,
                                    displayName = cmd.pkg,
                                    fromMarket = true,
                                    switchEnabled = false,
                                    replaceConflictingFiles = cmd.replaceConflicts,
                                )
                            }

                            if (existingDifferentProvider && !cmd.replaceConflicts) {
                                assertFalse("step=${stepIndex + 1} 不同包标点冲突未经确认却静默安装", res.success)
                                assertTrue(
                                    "step=${stepIndex + 1} 标点冲突未列入 conflicts",
                                    res.conflicts.any { it.fileName == "${cmd.schema} 的标点表" },
                                )
                            }
                            if (res.success) {
                                val manifestFiles = runBlocking { SchemaManifestManager.loadManifest(context, cmd.pkg) }
                                    ?.optJSONObject("files")?.keys()?.asSequence()?.toList().orEmpty()
                                val ownedSchemas = manifestFiles
                                    .filter { '/' !in it && it.endsWith(".schema.yaml") && it != "rime_ice.schema.yaml" }
                                    .mapTo(linkedSetOf()) { it.removeSuffix(".schema.yaml") }
                                val punctFile = manifestFiles.firstOrNull { PackageDefaults.isPackageDefaultsFile(it) }
                                if (punctFile != null && File(rime, punctFile).isFile) {
                                    activePunctProviders[cmd.pkg] = ownedSchemas to File(rime, punctFile).readText()
                                } else {
                                    activePunctProviders.remove(cmd.pkg)
                                }
                                // 如果此次覆盖安装了用户改过的词典，模型随之更新（说明用户明确点了 replaceConflicts）
                                if (cmd.replaceConflicts && userEditedDict.containsKey(cmd.schema)) {
                                    userEditedDict.remove(cmd.schema)
                                }
                            }
                        }

                        is Cmd.Uninstall -> {
                            val res = runBlocking { SchemaManager.uninstallPackage(context, cmd.pkg) }
                            if (res.success) {
                                activePunctProviders.remove(cmd.pkg)
                            }
                        }

                        is Cmd.UserEditCustom -> {
                            val customFile = File(rime, "${cmd.schema}.custom.yaml")
                            val existing = if (customFile.isFile) customFile.readText() else ""
                            when (cmd.mode) {
                                0 -> {
                                    customFile.delete()
                                    userCustomMode[cmd.schema] = 0
                                    spellingEnabled[cmd.schema] = false
                                }
                                1 -> {
                                    val text = "patch:\n  \"punctuator\": {\"half_shape\": {\"/\": \"USER_WHOLE\"}}\n"
                                    customFile.writeText(text)
                                    userCustomMode[cmd.schema] = 1
                                    spellingEnabled[cmd.schema] = false
                                }
                                2 -> {
                                    val broken = "patch:\n  \"user_broken\": [unclosed\n"
                                    customFile.writeText(broken)
                                    userCustomMode[cmd.schema] = 2
                                    userBrokenSnapshot[cmd.schema] = broken
                                    spellingEnabled[cmd.schema] = false
                                }
                                else -> {
                                    val outside = if (userCustomMode.getValue(cmd.schema) == 2) "" else existing
                                    val base = if (outside.contains("patch:")) outside else "patch:\n  \"menu/page_size\": 9\n"
                                    customFile.writeText(base)
                                    userCustomMode[cmd.schema] = 3
                                    if (!base.contains("CYIME SPELLING")) spellingEnabled[cmd.schema] = false
                                }
                            }
                            PackageDefaults.sync(context, rime)
                        }

                        is Cmd.ToggleSpelling -> {
                            if (userCustomMode.getValue(cmd.schema) != 2) {
                                val customFile = File(rime, "${cmd.schema}.custom.yaml")
                                val current = if (customFile.isFile) customFile.readText() else ""
                                val rules = if (cmd.on) listOf("\"speller/algebra/+\": [derive/^z/zh/]") else emptyList()
                                val patched = SpellingPatches.patch(current, rules)
                                if (patched != null) {
                                    if (patched.isBlank()) customFile.delete() else customFile.writeText(patched)
                                    spellingEnabled[cmd.schema] = cmd.on
                                }
                            }
                        }

                        is Cmd.UserEditInstalledDict -> {
                            val dictFile = File(rime, "${cmd.schema}.dict.yaml")
                            if (dictFile.isFile) {
                                dictFile.writeText(cmd.content)
                                userEditedDict[cmd.schema] = cmd.content
                            }
                        }

                        is Cmd.InjectBadInstall -> {
                            val m = SchemaManager.getMarketDir(context, cmd.pkg).apply { mkdirs() }
                            writeZip(File(m, "broken.zip"), mapOf("${cmd.badSchema}.schema.yaml" to "invalid_yaml_without_schema_id: 1\n".toByteArray()))
                            val res = runBlocking {
                                SchemaManager.installPackageFromMarketDir(
                                    context, cmd.pkg, cmd.pkg, switchEnabled = false, replaceConflictingFiles = true,
                                )
                            }
                            assertFalse("坏包导入必须失败", res.success)
                        }

                        Cmd.Sync -> {
                            PackageDefaults.sync(context, rime)
                        }
                    }

                    assertInvariants(stepIndex, cmd)
                }
            } finally {
                root.deleteRecursively()
            }
        }
    }
}
