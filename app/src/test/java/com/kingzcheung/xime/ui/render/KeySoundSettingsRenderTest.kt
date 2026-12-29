package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.service.CustomKeySounds
import com.kingzcheung.xime.service.FeedbackManager
import com.kingzcheung.xime.service.KeySoundSlot
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.i18n.ProvideUiTranslations
import com.kingzcheung.xime.ui.settings.KeyEffectSettingsContent
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "zh-rCN-w360dp-h1100dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeySoundSettingsRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun `arctic fox and custom sound options switch preferences and render cleanly on narrow phone`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeyboardThemes.initFromConfig(context)
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(context)
        val prefs = SettingsPreferences.getPrefsPublic(context)
        prefs.edit().putBoolean("sound_enabled", true).remove(FeedbackManager.KEY_SOUND_STYLE).commit()

        // 预置一个自定义普通键样本，方便校验已导入文件名/时长与「未单独设置（跟随普通键）」同时展示
        val soundDir = CustomKeySounds.dir(context.filesDir).apply { mkdirs() }
        val sample = FloatArray(6100) { i -> (0.25 * sin(2.0 * PI * 1800.0 * i / 44100.0)).toFloat() }
        File(soundDir, KeySoundSlot.STANDARD.fileName).writeBytes(CustomKeySounds.encodePcm16MonoWav(sample))
        File(soundDir, CustomKeySounds.META_FILE).writeText("""{"standard":{"name":"录音 (34).m4a","durationMs":139}}""")

        rule.setContent {
            ProvideUiTranslations {
                XimeTheme(darkTheme = false) {
                    Box(Modifier.width(360.dp).fillMaxHeight()) {
                        KeyEffectSettingsContent(onBack = {})
                    }
                }
            }
        }
        rule.waitForIdle()

        // 默认选中 Rain75 紫薇轴，四张音色卡全部可见
        rule.onNodeWithTag("key-sound-style:mahjong").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithTag("key-sound-style:arctic_fox").assertIsDisplayed()
        rule.onNodeWithTag("key-sound-style:default").assertIsDisplayed()
        rule.onNodeWithTag("key-sound-style:custom").assertIsDisplayed()

        // 切到极地狐轴
        rule.onNodeWithTag("key-sound-style:arctic_fox").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-sound-style:arctic_fox").assertIsSelected()
        assertEquals("arctic_fox", prefs.getString(FeedbackManager.KEY_SOUND_STYLE, null))
        saveOptionalScreenshot("key-sound-arctic-fox.png")

        // 点卡片下面的名称和点卡片一样
        rule.onNodeWithText("经典音色", useUnmergedTree = true).performTouchInput { click() }
        rule.waitForIdle()
        rule.onNodeWithTag("key-sound-style:default").assertIsSelected()
        assertEquals("default", prefs.getString(FeedbackManager.KEY_SOUND_STYLE, null))

        // 切到自定义音效，展开导入面板与四个按键槽位
        rule.onNodeWithTag("key-sound-style:custom").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-sound-style:custom").assertIsSelected()
        assertEquals("custom", prefs.getString(FeedbackManager.KEY_SOUND_STYLE, null))
        rule.onNodeWithText("从录音生成整套").assertIsDisplayed()
        rule.onNodeWithText("录音 (34).m4a · 139 ms").assertIsDisplayed()
        rule.onNodeWithText("普通键").assertIsDisplayed()
        rule.onNodeWithText("空格").assertIsDisplayed()
        rule.onNodeWithText("回车").assertIsDisplayed()
        rule.onNodeWithText("删除").assertIsDisplayed()
        saveOptionalScreenshot("key-sound-custom-panel.png")
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h1100dp-mdpi")
    fun `english locale renders translated arctic fox and custom sound options`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeyboardThemes.initFromConfig(context)
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(context)
        val prefs = SettingsPreferences.getPrefsPublic(context)
        prefs.edit().putBoolean("sound_enabled", true).putString(FeedbackManager.KEY_SOUND_STYLE, "custom").commit()

        rule.setContent {
            ProvideUiTranslations {
                XimeTheme(darkTheme = true) {
                    Box(Modifier.width(360.dp).fillMaxHeight()) {
                        KeyEffectSettingsContent(onBack = {})
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Arctic Fox switch").assertIsDisplayed()
        rule.onNodeWithText("Custom sound").assertIsDisplayed()
        rule.onNodeWithText("Generate full set from recording").assertIsDisplayed()
        saveOptionalScreenshot("key-sound-custom-panel-en-dark.png")
    }

    private fun saveOptionalScreenshot(fileName: String) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        if (out.isBlank()) return
        File(out).mkdirs()
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        File(out, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
