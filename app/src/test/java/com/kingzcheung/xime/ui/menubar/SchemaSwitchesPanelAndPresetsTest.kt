package com.kingzcheung.xime.ui.menubar

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.CornerVariant
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.QwertySwipeSymbols
import com.kingzcheung.xime.settings.SchemaInfo
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import com.kingzcheung.xime.viewmodel.SchemaSwitchUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w700dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SchemaSwitchesPanelAndPresetsTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val schemas = listOf("rime_ice", "t9_pinyin", "double_pinyin_flypy")
        .map { SchemaInfo(it, it, "", "", "") }

    @Test
    fun `SchemaListView展示方案开关并点击触发切换且不收起面板`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.reload(app)

        val switches = listOf(
            SchemaSwitchUiState(name = "ascii_mode", states = listOf("中", "Ａ"), currentIndex = 0),
            SchemaSwitchUiState(name = "traditionalization", states = listOf("简", "繁"), currentIndex = 0),
            SchemaSwitchUiState(name = "full_shape", states = listOf("半角", "全角"), currentIndex = 1),
            SchemaSwitchUiState(name = "emoji", states = listOf("💀", "😄"), currentIndex = 1),
            SchemaSwitchUiState(name = "search_single_char", states = listOf("正常", "单字"), currentIndex = 0),
            SchemaSwitchUiState(options = listOf("zh_simp", "zh_tw", "zh_hk"), states = listOf("简体", "台湾", "香港"), currentIndex = 1),
        )
        val toggled = mutableListOf<String>()
        var closed = false

        val allSchemes = listOf(
            SchemaInfo("rime_ice", "拼音", "", "", ""),
            SchemaInfo("t9_pinyin", "九键", "", "", ""),
            SchemaInfo("pinyin_14jian", "14键", "", "", ""),
            SchemaInfo("double_pinyin_flypy", "小鹤双拼", "", "", ""),
            SchemaInfo("double_pinyin_microsoft", "微软双拼", "", "", ""),
            SchemaInfo("double_pinyin_jiajia", "拼音加加", "", "", ""),
            SchemaInfo("double_pinyin_znabc", "智能ABC双拼", "", "", ""),
            SchemaInfo("double_pinyin_ziranma", "自然码", "", "", ""),
        )

        rule.setContent {
            MaterialTheme {
                SchemaListView(
                    schemas = allSchemes,
                    currentSchemaId = "rime_ice",
                    backgroundColor = Color(0xFF1B1C1E),
                    accentColor = Color(0xFFD6DCE5),
                    keyTextColor = Color(0xFFE8EAED),
                    keyBgColor = Color(0xFF33363B),
                    onSelectSchema = {},
                    onClose = { closed = true },
                    schemaSwitches = switches,
                    onToggleSchemaSwitch = { toggled.add(schemaSwitchKey(it)) },
                    modifier = Modifier.requiredSize(640.dp, 240.dp),
                )
            }
        }

        rule.onNodeWithTag("profile-switch-list", useUnmergedTree = true).assertExists()
        System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { outDir ->
            rule.waitForIdle()
            val node = rule.onNodeWithTag("input-profile-panel", true).fetchSemanticsNode().boundsInRoot
            val root = rule.activity.window.decorView
            val full = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(android.graphics.Canvas(full)) }
            val crop = Bitmap.createBitmap(
                full,
                node.left.toInt().coerceAtLeast(0),
                node.top.toInt().coerceAtLeast(0),
                node.width.toInt().coerceIn(1, full.width),
                node.height.toInt().coerceIn(1, full.height),
            )
            val dir = File(outDir).apply { mkdirs() }
            File(dir, "schema-switches-panel.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        rule.onNodeWithTag("panel-switch:traditionalization", useUnmergedTree = true).assertIsDisplayed().performClick()
        rule.onNodeWithTag("profile-switch-list:list", useUnmergedTree = true).performScrollToKey("zh_simp,zh_tw,zh_hk")
        rule.onNodeWithTag("panel-switch:zh_simp,zh_tw,zh_hk", useUnmergedTree = true).performClick()

        assertEquals(listOf("traditionalization", "zh_simp,zh_tw,zh_hk"), toggled)
        assertFalse("点击方案开关不应自动收起面板", closed)
    }

    @Test
    fun `方案开关文案统一规范化不暴露骷髅头和反向状态`() {
        val emojiOff = presentSchemaSwitch(SchemaSwitchUiState(name = "emoji", states = listOf("💀", "😄"), currentIndex = 0))
        assertEquals(
            SwitchPresentation.FeatureToggle("表情", false, "候选表情已关闭", "开启候选表情"),
            emojiOff,
        )
        val singleChar = presentSchemaSwitch(SchemaSwitchUiState(name = "search_single_char", states = listOf("正常", "单字"), currentIndex = 1))
        assertEquals(
            SwitchPresentation.FeatureToggle("辅码单字", true, "辅码单字优先已开启", "关闭辅码单字优先"),
            singleChar,
        )
        val ascii = presentSchemaSwitch(SchemaSwitchUiState(name = "ascii_mode", states = listOf("中", "Ａ"), currentIndex = 0))
        assertEquals(
            SwitchPresentation.PairToggle("中", "英", 0, "中文", "英文"),
            ascii,
        )
        val cangjieSimp = presentSchemaSwitch(SchemaSwitchUiState(name = "simplification", states = listOf("繁", "简"), currentIndex = 1))
        assertEquals(
            SwitchPresentation.PairToggle("简", "繁", 0, "简体", "繁体"),
            cangjieSimp,
        )
        val fullWidth = presentSchemaSwitch(SchemaSwitchUiState(name = "full_shape", states = listOf("半角", "全角"), currentIndex = 1))
        assertEquals(
            SwitchPresentation.PairToggle("全角", "半角", 0, "全角标点", "半角标点"),
            fullWidth,
        )
        val multi = presentSchemaSwitch(SchemaSwitchUiState(options = listOf("a", "b", "c"), states = listOf("简体", "台湾", "香港"), currentIndex = 1))
        assertEquals(
            SwitchPresentation.MultiCycle("台湾", 1, 3, "台湾", "香港"),
            multi,
        )
    }

    @Test
    fun `未传方案开关时不渲染开关行`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.reload(app)

        rule.setContent {
            MaterialTheme {
                SchemaListView(
                    schemas = schemas,
                    currentSchemaId = "rime_ice",
                    backgroundColor = Color.White,
                    accentColor = Color.Blue,
                    keyTextColor = Color.Black,
                    keyBgColor = Color(0xFFEEEEEE),
                    onSelectSchema = {},
                    modifier = Modifier.requiredSize(400.dp, 280.dp),
                )
            }
        }

        rule.onNodeWithTag("profile-switch-list", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `Gboard与Fcitx5Android内置角标预设键位与全半角规则正确`() {
        val zhPresets = QwertySwipeSymbols.builtinPresets(english = false, variant = CornerVariant.BOTH)
        assertEquals(listOf(QwertySwipeSymbols.GBOARD_PRESET, QwertySwipeSymbols.FCITX5_ANDROID_PRESET), zhPresets.map { it.name })

        val gboardZh = zhPresets.first { it.name == QwertySwipeSymbols.GBOARD_PRESET }
        assertEquals("1", gboardZh.values["up.q"])
        assertEquals("0", gboardZh.values["up.p"])
        assertEquals("@", gboardZh.values["up.a"])
        assertEquals("#", gboardZh.values["up.s"])
        assertEquals("￥", gboardZh.values["up.d"])
        assertEquals("_", gboardZh.values["up.f"])
        assertEquals("&", gboardZh.values["up.g"])
        assertEquals("-", gboardZh.values["up.h"])
        assertEquals("+", gboardZh.values["up.j"])
        assertEquals("（", gboardZh.values["up.k"])
        assertEquals("）", gboardZh.values["up.l"])
        assertEquals("*", gboardZh.values["up.z"])
        assertEquals("“", gboardZh.values["up.x"])
        assertEquals("‘", gboardZh.values["up.c"])
        assertEquals("：", gboardZh.values["up.v"])
        assertEquals("；", gboardZh.values["up.b"])
        assertEquals("！", gboardZh.values["up.n"])
        assertEquals("？", gboardZh.values["up.m"])
        assertEquals(true, gboardZh.follows["up.d"])
        assertEquals(true, gboardZh.follows["up.m"])

        val f5aZh = zhPresets.first { it.name == QwertySwipeSymbols.FCITX5_ANDROID_PRESET }
        assertEquals("@", f5aZh.values["up.a"])
        assertEquals("*", f5aZh.values["up.s"])
        assertEquals("+", f5aZh.values["up.d"])
        assertEquals("-", f5aZh.values["up.f"])
        assertEquals("=", f5aZh.values["up.g"])
        assertEquals("/", f5aZh.values["up.h"])
        assertEquals("#", f5aZh.values["up.j"])
        assertEquals("（", f5aZh.values["up.k"])
        assertEquals("）", f5aZh.values["up.l"])
        assertEquals("‘", f5aZh.values["up.z"])
        assertEquals("：", f5aZh.values["up.x"])
        assertEquals("“", f5aZh.values["up.c"])
        assertEquals("？", f5aZh.values["up.v"])
        assertEquals("！", f5aZh.values["up.b"])
        assertEquals("～", f5aZh.values["up.n"])
        assertEquals("、", f5aZh.values["up.m"])
        assertEquals("Fcitx5-Android 的 h 键固定出斜杠不跟随变顿号", false, f5aZh.follows["up.h"])
        assertEquals(true, f5aZh.follows["up.m"])

        val f5aEn = QwertySwipeSymbols.builtinPresets(english = true, variant = CornerVariant.BOTH)
            .first { it.name == QwertySwipeSymbols.FCITX5_ANDROID_PRESET }
        assertEquals("'", f5aEn.values["up.z"])
        assertEquals(":", f5aEn.values["up.x"])
        assertEquals("\"", f5aEn.values["up.c"])
        assertEquals("?", f5aEn.values["up.v"])
        assertEquals("!", f5aEn.values["up.b"])
        assertEquals("~", f5aEn.values["up.n"])
        assertEquals("\\", f5aEn.values["up.m"])
        assertTrue(f5aEn.follows.values.none { it })

        // 只显示下方角标时，预设主排自动落到 down.*
        val gboardDownOnly = QwertySwipeSymbols.builtinPresets(english = true, variant = CornerVariant.DOWN)
            .first { it.name == QwertySwipeSymbols.GBOARD_PRESET }
        assertEquals("@", gboardDownOnly.values["down.a"])
        assertEquals("?", gboardDownOnly.values["down.m"])
    }
}
