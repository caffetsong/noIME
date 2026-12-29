package com.kingzcheung.xime.ui.render

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutScreen
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SpaceLanguageFlash
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 「空格上的布局名换布局后淡出」在真正的键盘上起作用（12-17 他：「这个设置是不生效的」）。
 *
 * 以前两处让它拨了没反应：「功能键不显示提示字」开着时布局名也被它藏掉（两个开关同管一处），
 * 笔画键盘的空格写死「空格」、从来不写布局名。这里在 26 键、14 键、九键、笔画上分别拨开关，看空格上有没有布局名；
 * 「功能键不显示提示字」一直开着，它不该再影响布局名。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-sw360dp-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceNameSettingRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun fadeSwitchDecidesTheSpaceNameOnEveryLayout() {
        val app = rule.activity.application
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        SpaceLanguageFlash.resetForTest()
        val prefs = SettingsPreferences.getPrefsPublic(app)
        prefs.edit().putBoolean(KeyboardInputPreferences.HIDE_FUNCTION_KEY_HINTS_KEY, true)
            .putBoolean(KeyboardInputPreferences.SPACE_NAME_FADE_KEY, false).commit()
        val vm = KeyboardViewModel(app)
        val controller = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {})
        val layout = mutableStateOf<KeyboardLayoutState>(KeyboardLayoutState.Chinese)
        val schema = mutableStateOf("rime_ice")
        val name = mutableStateOf("中文26键")
        rule.setContent {
            XimeTheme(darkTheme = true, themeId = "lavender_purple") {
                CompositionLocalProvider(LocalKeyboardInputPreferences provides rememberKeyboardInputPreferences(true)) {
                    Box(Modifier.requiredSize(360.dp, 250.dp)) {
                        KeyboardLayoutScreen(layout.value,
                            KeyboardUiState(currentSchemaId = schema.value, schemaName = name.value,
                                themeId = "lavender_purple", isDarkTheme = true),
                            vm, callbacks, onKeyPress = {},
                            modifier = Modifier.requiredSize(360.dp, 250.dp), t9Controller = controller)
                    }
                }
            }
        }
        // 空格闪名字用 SystemClock 记起点、Compose 时钟走延时，记起点的 LaunchedEffect 排在主线程 Looper 上：三样按一帧一帧一起走。
        // 只拨 Compose 时钟的话，Looper 上的效果要等 waitForIdle 才跑，闪示起点被记成「刚刚」，拨开关重建空格时又从头闪。
        fun advance(ms: Long) {
            var left = ms
            while (left > 0) {
                val step = minOf(16L, left)
                rule.mainClock.advanceTimeBy(step)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
                left -= step
            }
        }
        fun nameShown(text: String) = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size
        fun check(label: String, id: String, state: KeyboardLayoutState, shown: String) {
            rule.runOnIdle {
                prefs.edit().putBoolean(KeyboardInputPreferences.SPACE_NAME_FADE_KEY, false).commit()
                KeysConfigHelper.setActiveKeyboardSchema(id)
                schema.value = id
                layout.value = state
                name.value = label
            }
            // 换了布局会闪一下：等闪完再看平时的样子。
            advance(SpaceLanguageFlash.HOLD_MS + SpaceLanguageFlash.FADE_MS + 500)
            rule.waitForIdle()
            assertEquals("$label：淡出关着（提示字也关着）时空格应一直写「$shown」", 1, nameShown(shown))
            rule.runOnIdle { prefs.edit().putBoolean(KeyboardInputPreferences.SPACE_NAME_FADE_KEY, true).commit() }
            rule.waitForIdle()
            assertEquals("$label：淡出开着时空格平时只有图标", 0, nameShown(shown))
        }
        check("中文26键", "rime_ice", KeyboardLayoutState.Chinese, "中文26键")
        check("中文14键", "pinyin_14jian", KeyboardLayoutState.Chinese, "中文14键")
        check("中文九键", "t9_pinyin", KeyboardLayoutState.T9Pinyin, "中文九键")
        check("笔画", "stroke", KeyboardLayoutState.Stroke, "笔画")

        // 淡出开着：换到别的布局，新布局名先写出来，1.8 秒后淡掉。
        rule.mainClock.autoAdvance = false
        rule.runOnIdle {
            KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
            schema.value = "rime_ice"
            layout.value = KeyboardLayoutState.Chinese
            name.value = "中文26键"
        }
        advance(100)
        assertEquals("换回 26 键时空格应闪出布局名", 1,
            rule.onAllNodesWithTag("space-language-flash", useUnmergedTree = true).fetchSemanticsNodes().size)
        advance(SpaceLanguageFlash.HOLD_MS + SpaceLanguageFlash.FADE_MS + 500)
        assertEquals("闪完应淡掉", 0,
            rule.onAllNodesWithTag("space-language-flash", useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.mainClock.autoAdvance = true
    }
}
