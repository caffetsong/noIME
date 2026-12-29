package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardLayout
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SymbolInputMode
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #1083：德语等带变音长按气泡（ä/ö/ü/ß）的外语键盘，关闭「角标符号」后
 * u/o/a/s 上的角标（7/9/`/~）必须与其他键一样全部隐藏，不再残留。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GermanCornerOffRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun restoreSchema() {
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
    }

    @Test fun germanKeyboardHidesAllUpperCornerHintsWhenCornerSymbolInputIsOff() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppFonts.initialize(app)
        KeysConfigHelper.loadConfig(app)
        SettingsPreferences.setSwipeUpHintsEnabled(app, true)
        SettingsPreferences.setSwipeDownHintsEnabled(app, true)
        KeysConfigHelper.setActiveKeyboardSchema("german")

        var cornerSymbols by mutableStateOf(false)
        rule.setContent {
            val viewModel = remember { KeyboardViewModel(app) }
            MaterialTheme {
                CompositionLocalProvider(
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                        cornerSymbolInput = cornerSymbols,
                        symbolInputMode = SymbolInputMode.SWIPE_UP,
                    ),
                ) {
                    Box(Modifier.requiredSize(380.dp, 240.dp)) {
                        KeyboardLayout(
                            onKeyPress = {},
                            viewModel = viewModel,
                            callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                            uiState = KeyboardUiState(currentSchemaId = "german"),
                            isAsciiMode = false,
                            modifier = Modifier.requiredSize(380.dp, 240.dp),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        // 关闭「角标符号」后，德语带变音长按的 u/o/a/s 与其他字母键一样，不显示上角标 7/9/`/~。
        for (leakedHint in listOf("7", "9", "`", "~")) {
            rule.onAllNodesWithText(leakedHint, useUnmergedTree = true).assertCountEquals(0)
        }

        // 重新打开「角标符号」后，上角标正常恢复显示。
        rule.runOnIdle { cornerSymbols = true }
        rule.waitForIdle()
        rule.onAllNodesWithText("7", useUnmergedTree = true).assertCountEquals(1)
        rule.onAllNodesWithText("9", useUnmergedTree = true).assertCountEquals(1)
    }
}
