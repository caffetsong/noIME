package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.advanceT9Candidate
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.NineKeyFuzzyReadings
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.SpellingPatches
import com.kingzcheung.xime.ui.keyboard.*
import com.kingzcheung.xime.ui.settings.FuzzyPinyinSection
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w440dp-h700dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NineFuzzyRailTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    /** 模糊音 11-01 起只放在「语言与方案」一处，九键也用这一份。 */
    @Test fun nineKeySettingsCanEnableAReadingGroup() {
        SettingsPreferences.setCurrentSchema(rule.activity, "t9_pinyin")
        rule.setContent {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { FuzzyPinyinSection() }
        }
        rule.onNodeWithText("模糊音", useUnmergedTree = true).performScrollTo()
        val hint = rule.onNodeWithTag("fuzzy-nine-key-hint", useUnmergedTree = true)
        hint.assertDoesNotExist()
        rule.onNodeWithText("z 和 zh", useUnmergedTree = true).performScrollTo().performTouchInput { click() }
        rule.runOnIdle { org.junit.Assert.assertTrue(SpellingPatches.Fuzzy.Z in SpellingPatches.fuzzy(rule.activity)) }
        hint.performScrollTo().assertIsDisplayed()
        System.getenv("CYIME_RENDER_OUT")?.let {
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(Canvas(bitmap)) }
            File(it, "nine-fuzzy-settings.png").outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
        rule.onNodeWithText("九键按数字也模糊", useUnmergedTree = true).performScrollTo().performTouchInput { click() }
        hint.assertDoesNotExist()
    }

    @Test fun doublePinyinOffShowsOnlyTheRelevantHint() {
        SettingsPreferences.setCurrentSchema(rule.activity, DoublePinyinScheme.t9Id(DoublePinyinScheme.FLYPY.id))
        SpellingPatches.setFuzzy(rule.activity, SpellingPatches.Fuzzy.IN, true)
        SpellingPatches.setFuzzyDoublePinyin(rule.activity, false)
        rule.setContent {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { FuzzyPinyinSection() }
        }
        rule.onNodeWithTag("fuzzy-nine-key-hint", true).assertDoesNotExist()
        rule.onNodeWithTag("fuzzy-double-pinyin-hint", true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("模糊音也用于双拼", useUnmergedTree = true).performScrollTo().performTouchInput { click() }
        rule.onNodeWithTag("fuzzy-nine-key-hint", true).performScrollTo().assertIsDisplayed()
    }

    @Test fun mingShowsOneMinAndNinAndTapsUseTheExactThreeKeys() {
        KeysConfigHelper.loadConfig(rule.activity.application)
        AppFonts.initialize(rule.activity.application)
        val ui = KeyboardUiState(currentSchemaId = "t9_pinyin")
        val options = T9InputController.railOptions(
            listOf("ming" to 4, "ning" to 4, "min" to 3, "nin" to 3, "mi" to 2, "ni" to 2),
            "6464", NineKeyFuzzyReadings(null, setOf(SpellingPatches.Fuzzy.IN)))
        val controller = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.INPUT
            on { firstOptions } doReturn options
            on { inputBuffer } doReturn "6464"
        }
        val state = mutableStateOf(CandidateState(inputText = "ming", candidates = listOf("明", "民", "您"),
            candidateComments = listOf("ming", "min", "nin"), isComposing = true))
        rule.setContent {
            T9KeyboardLayout({}, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                ui, controller, Color.DarkGray, Color.White, Color.Gray,
                modifier = Modifier.width(384.dp).height(260.dp).testTag("keyboard"), candidateState = state)
        }
        fun item(index: Int) = rule.onNodeWithTag("t9-pinyin-option:$index", true)
        for (reading in listOf("ming", "ning", "min", "nin")) {
            rule.onAllNodesWithText(reading, useUnmergedTree = true).assertCountEquals(1)
            rule.onNodeWithContentDescription("相近读音 $reading", useUnmergedTree = true).assertDoesNotExist()
        }
        System.getenv("CYIME_RENDER_OUT")?.let {
            File(it).mkdirs()
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val bounds = rule.onNodeWithTag("keyboard").fetchSemanticsNode().boundsInWindow
            rule.runOnIdle { root.draw(Canvas(bitmap)) }
            File(it, "nine-fuzzy-ming.png").outputStream().use { out ->
                Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
                    .compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        rule.runOnIdle { state.value = state.value.advanceT9Candidate(ui.inputProfile) }
        item(2).assertIsSelected()
        item(3).assertIsNotSelected()
        item(2).performTouchInput { click() }
        verify(controller).onChoiceSelected(T9InputController.SyllableOption("min", 3))
        rule.runOnIdle { state.value = state.value.advanceT9Candidate(ui.inputProfile) }
        item(2).assertIsNotSelected()
        item(3).assertIsSelected()
        item(3).performTouchInput { click() }
        verify(controller).onChoiceSelected(T9InputController.SyllableOption("nin", 3))
    }

    @Test fun groupedReadingKeepsItsKeyCountAndHighlightsBothWords() {
        KeysConfigHelper.loadConfig(rule.activity.application)
        AppFonts.initialize(rule.activity.application)
        val ui = KeyboardUiState(currentSchemaId = "t9_pinyin")
        val options = T9InputController.railOptions(
            listOf("qiu" to 3, "shu" to 3, "pi" to 2, "qi" to 2, "ri" to 2, "si" to 2),
            "748743", NineKeyFuzzyReadings(null, setOf(SpellingPatches.Fuzzy.S)))
        val controller = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.INPUT
            on { firstOptions } doReturn options
            on { inputBuffer } doReturn "748743"
        }
        val state = mutableStateOf(CandidateState(inputText = "748743", candidates = listOf("秋色", "宿舍", "属蛇"),
            candidateComments = listOf("qiu se", "su she", "shu she"), isComposing = true))
        rule.setContent {
            T9KeyboardLayout({}, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}), ui, controller,
                Color.DarkGray, Color.White, Color.Gray, modifier = Modifier.width(360.dp).height(240.dp).testTag("keyboard"),
                candidateState = state)
        }
        rule.onNodeWithText("shu", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("su", useUnmergedTree = true).assertDoesNotExist()
        val group = rule.onNodeWithTag("t9-pinyin-option:1", true)
        repeat(2) {
            rule.runOnIdle { state.value = state.value.advanceT9Candidate(ui.inputProfile) }
            group.assertIsSelected()
        }
        System.getenv("CYIME_RENDER_OUT")?.let {
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val bounds = rule.onNodeWithTag("keyboard").fetchSemanticsNode().boundsInWindow
            rule.runOnIdle { root.draw(Canvas(bitmap)) }
            File(it, "nine-fuzzy-shu.png").outputStream().use { out ->
                Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
                    .compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        group.performTouchInput { click() }
        verify(controller).onChoiceSelected(T9InputController.SyllableOption("shu", 3, aliases = listOf("su")))
    }

    @Test fun groupedReadingSendsTheCorrespondingFlypyKeys() {
        AppFonts.initialize(rule.activity.application)
        val options = T9InputController.railOptions(emptyList(), "7454",
            NineKeyFuzzyReadings(DoublePinyinScheme.FLYPY, setOf(SpellingPatches.Fuzzy.S)))
        val selected = options.single { it.label == "si" && it.spelling == "si" }
        val controller = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.INPUT
            on { firstOptions } doReturn options
        }
        val state = mutableStateOf(CandidateState(inputText = "7454", candidates = listOf("司机", "日记", "奇迹"), isComposing = true))
        rule.setContent {
            Column(Modifier.width(384.dp).testTag("keyboard")) {
                CandidateBar(CandidateBarState.ChineseCandidates(state.value.candidates, inputText = "7454"),
                    visuals = CandidateBarVisuals(Color.DarkGray, Color.White, Color.Gray),
                    callbacks = CandidateBarCallbacks(onCandidateSelect = {}), showPreeditPreview = false)
                T9KeyboardLayout({}, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                    KeyboardUiState(currentSchemaId = "double_pinyin_flypy_t9"), controller, Color.DarkGray, Color.White, Color.Gray,
                    modifier = Modifier.height(260.dp), candidateState = state)
            }
        }
        rule.onNodeWithTag("t9-pinyin-options").performScrollToNode(hasText("si"))
        rule.onAllNodesWithText("≈", substring = true, useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithText("si", useUnmergedTree = true).performTouchInput { click() }
        verify(controller).onChoiceSelected(selected)
        System.getenv("CYIME_RENDER_OUT")?.let {
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val bounds = rule.onNodeWithTag("keyboard").fetchSemanticsNode().boundsInWindow
            rule.runOnIdle { root.draw(Canvas(bitmap)) }
            File(it, "nine-fuzzy-rail.png").outputStream().use { out ->
                Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
                    .compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }
}
