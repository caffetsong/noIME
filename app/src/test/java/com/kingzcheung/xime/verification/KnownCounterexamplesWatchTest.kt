package com.kingzcheung.xime.verification

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.EditorSessionInputPolicy
import com.kingzcheung.xime.service.ImeKeyRouter
import com.kingzcheung.xime.service.ImeTextCommit
import com.kingzcheung.xime.service.InputUIState
import com.kingzcheung.xime.service.XimeInputMethodService
import com.kingzcheung.xime.settings.GestureDef
import com.kingzcheung.xime.settings.KeyGestureConfig
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.PackageDefaults
import com.kingzcheung.xime.settings.RimeYamlCheck
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SchemaManifestManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.SpellingPatches
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.forSlideKeyboard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 已知真实反例监测测试（对应 verification/counterexamples.yaml 中的 CE-001..CE-005）。
 *
 * 试点自动化验证抓出的 5 条生产代码反例都已修好（2026-12-25、12-26），这里留着防回归。
 * 以后再立档的反例：没修时断言「仍可复现」，修好后改成断言正确的行为，并更新 counterexamples.yaml。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class KnownCounterexamplesWatchTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    /** 2026-12-26 已修：键盘用的那一份自己带着记号，直接存盘也不动别的键盘的手势。留着防回归。 */
    @Test
    fun ce001_savingTheKeyboardsOwnCopyKeepsOtherKeyboardsGestures() {
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
        val initial = KeyboardInputPreferences()
        initial.save(app)
        assertTrue(KeySlide.KEY_LETTERS in KeyboardInputPreferences.read(app).keySlides.merged)

        // 直接拿 forSlideKeyboard 结果存盘
        val runtime = KeyboardInputPreferences.read(app)
            .forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS, InputProfiles.current("rime_ice"))
        runtime.save(app)
        assertEquals(initial.keySlides, KeyboardInputPreferences.read(app).keySlides)
    }

    /** 2026-12-25 已修：说清哪一行有控制字符，不再抛异常。留着防回归。 */
    @Test
    fun ce002_rimeYamlCheckReportsControlCharactersInsteadOfThrowing() {
        assertTrue(RimeYamlCheck.problem("\u0000")!!.contains("第 1 行"))
        assertTrue(RimeYamlCheck.problem("patch:\n  a: 1\n  b: \u0001x\n")!!.contains("第 3 行"))
        assertEquals(null, RimeYamlCheck.problem("patch:\n  a: \"\\0\"\n"))
    }

    /** 2026-12-26 已修：没标语言的导入方案，屏幕键盘上的符号也是印什么上屏什么；实体键盘照旧跟全角/半角。留着防回归。 */
    @Test
    fun ce003_unspecifiedExternalSchemaCommitsSymbolsAsPrinted() {
        val service = mock<XimeInputMethodService>()
        val uiState = mutableStateOf(InputUIState(currentSchemaId = "external_lince", isAsciiMode = false))
        val candidateState = mutableStateOf(CandidateState())
        val policy = EditorSessionInputPolicy()
        val router = ImeKeyRouter(service)
        doReturn(uiState).`when`(service).uiState
        doReturn(candidateState).`when`(service).candidateState
        doReturn(policy).`when`(service).editorInputPolicy
        doReturn(router).`when`(service).keyRouter
        doAnswer { inv -> app.getSharedPreferences(inv.getArgument(0), inv.getArgument(1)) }
            .`when`(service).getSharedPreferences(org.mockito.kotlin.any(), org.mockito.kotlin.any())

        val commit = ImeTextCommit(service)
        for (full in listOf(true, false)) {
            SettingsPreferences.setPunctuationFullWidth(app, full)
            for (symbol in listOf("』", "/", "@", "，", "、", "(")) assertEquals(symbol, commit.keyboardLiteral(symbol, hardware = false))
        }
        assertEquals("/", commit.keyboardLiteral("／", hardware = true))
        // 键上滑的角标：画着「（」就上屏「（」；逗号键画「，」送 , 。
        KeysConfigHelper.loadConfig(app)
        val raw = KeyGestureConfig(swipeUp = GestureDef(label = "（", value = "("), swipeDown = GestureDef(label = "@", value = "@"))
        assertEquals("（", KeysConfigHelper.cornersAsPrinted(raw).swipeUp?.value)
        assertEquals("@", KeysConfigHelper.cornersAsPrinted(raw).swipeDown?.value)
        // 半角时画的、送的都是半角的那个；逗号键（画「，」送 ,）键面也画 ,，不再画着「，」送 ,。
        val half = KeysConfigHelper.cornersAsPrinted(raw.copy(tap = GestureDef(label = "，", value = ",")), fullWidth = false)
        assertEquals("(", half.swipeUp?.value)
        assertEquals("(", half.swipeUp?.label)
        assertEquals("@", half.swipeDown?.value)
        assertEquals(",", half.tap?.label)
        assertEquals(",", half.tap?.value)
        assertEquals("，", KeysConfigHelper.cornersAsPrinted(raw.copy(tap = GestureDef(label = "，", value = ","))).tap?.label)
        assertEquals("，", KeysConfigHelper.fullWidthFace(","))
        assertEquals(null, KeysConfigHelper.fullWidthFace("/"))
    }

    /** 2026-12-25 已修：有自己那一段就原地换，不再挪到最前面。留着防回归。 */
    @Test
    fun ce004_alternatingSpellingAndPackageSyncDoesNotRewrite() {
        val root = Files.createTempDirectory("ce004-").toFile()
        try {
            val files = File(root, "files").apply { mkdirs() }
            val rime = File(files, "rime").apply { mkdirs() }
            val context: Context = mock { on { filesDir } doReturn files }
            File(rime, "demo_p.schema.yaml").writeText(
                "schema:\n  schema_id: demo_p\npunctuator:\n  __include: default:/punctuator\n  half_shape:\n    __include: default:/punctuator/half_shape\n",
            )
            val kept = PackageDefaults.fileName("pkg_ce4")
            File(rime, kept).writeText(PackageDefaults.extract("punctuator:\n  half_shape:\n    '/': '/'\n")!!)
            File(SchemaManifestManager.getManifestsDir(context).apply { mkdirs() }, "pkg_ce4.json")
                .writeText("""{"installedAt":"2026-12-18T12:00:00+0900","files":{"demo_p.schema.yaml":{},"$kept":{}}}""")
            val custom = File(rime, "demo_p.custom.yaml")
            val rules = listOf("\"speller/algebra/+\": [derive/^n/l/]")

            custom.writeText(SpellingPatches.patch("", rules)!!)
            assertTrue(PackageDefaults.sync(context, rime))
            // 用完全相同的拼写规则再次 patch（以前块被移回 patch: 首行，两边每次启动都互相重写一遍）
            val settled = custom.readText()
            assertEquals("拼写规则没变，不该动文件", settled, SpellingPatches.patch(settled, rules))
            assertFalse("包标点没变，不该动文件", PackageDefaults.sync(context, rime))
            assertEquals(settled, custom.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    /** 2026-12-26 已修：文件装好以后的步骤（登记、启用、下载依赖）出错也整个退回。留着防回归。 */
    @Test
    fun ce005_postInstallExceptionRollsBackThePackage() {
        val root = Files.createTempDirectory("ce005-").toFile()
        try {
            val files = File(root, "files").apply { mkdirs() }
            val cache = File(root, "cache").apply { mkdirs() }
            val rime = File(files, "rime").apply { mkdirs() }
            val assets: AssetManager = mock()
            // 故障注入：模拟安装后写 SharedPreferences 失败
            val context: Context = mock {
                on { filesDir } doReturn files
                on { cacheDir } doReturn cache
                on { getAssets() } doReturn assets
                on { getSharedPreferences(org.mockito.kotlin.any(), org.mockito.kotlin.any()) } doAnswer {
                    throw IllegalStateException("injected post-install prefs failure")
                }
            }
            val market = SchemaManager.getMarketDir(context, "pkg_ce5").apply { mkdirs() }
            ZipOutputStream(FileOutputStream(File(market, "pkg_ce5.zip"))).use { z ->
                z.putNextEntry(ZipEntry("half_schema.schema.yaml"))
                z.write("schema:\n  schema_id: half_schema\n  name: Half\n".toByteArray())
                z.closeEntry()
            }
            val result = runBlocking {
                SchemaManager.installPackageFromMarketDir(
                    context, "pkg_ce5", "Half", fromMarket = true, switchEnabled = false,
                )
            }
            assertFalse(result.success)
            assertFalse(File(rime, "half_schema.schema.yaml").exists())
            assertFalse(SchemaManifestManager.getManifestFile(context, "pkg_ce5").exists())
            assertFalse("half_schema" in SchemaManifestManager.getRegistryFile(context).takeIf { it.exists() }?.readText().orEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
