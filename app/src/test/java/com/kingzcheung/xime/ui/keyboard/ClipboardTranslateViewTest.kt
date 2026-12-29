package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.translate.ClipboardTranslateResult
import com.kingzcheung.xime.translate.TranslateEngineChoice
import com.kingzcheung.xime.translate.TranslateEngineUsed
import com.kingzcheung.xime.translate.TranslateLanguage
import com.kingzcheung.xime.tts.AppSpeech
import com.kingzcheung.xime.tts.EngineAvailability
import com.kingzcheung.xime.tts.SpeechChunk
import com.kingzcheung.xime.tts.SpeechHub
import com.kingzcheung.xime.tts.SpeechNow
import com.kingzcheung.xime.tts.SpeechSource
import com.kingzcheung.xime.tts.TtsEngine
import com.kingzcheung.xime.tts.TtsEngineEvents
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 剪贴板独立翻译面板 UI 与交互回归：
 * - 不再出现「AI 改写」标题或按钮；
 * - 手机标准键盘高度（360×270dp）下，多行长原文不挤走译文，顶栏/原文条/译文区/底栏全部可见；
 * - 支持在线/离线切换、语言对调、朗读原文/译文、复制、上屏与失败改用离线。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardTranslateViewTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @After fun cleanup() {
        AppSpeech.setForTest(null)
    }

    private fun fakeSpeaker(): Pair<SpeechHub, MutableList<SpeechChunk>> {
        val spoken = mutableListOf<SpeechChunk>()
        val engine = object : TtsEngine {
            override val maxChunkLength: Int = 500
            override val availability: EngineAvailability = EngineAvailability.READY
            override fun attach(events: TtsEngineEvents) {}
            override fun say(chunks: List<SpeechChunk>, flush: Boolean) { spoken += chunks }
            override fun halt() {}
        }
        return SpeechHub(engine).also { AppSpeech.setForTest(it) } to spoken
    }

    private fun dumpRender(name: String) {
        val out = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotEmpty() } ?: return
        val root = rule.activity.window.decorView
        val full = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(full)) }
        val panel = rule.onNodeWithTag("clipboard-translate-panel").fetchSemanticsNode().boundsInRoot
        val img = android.graphics.Bitmap.createBitmap(
            full,
            panel.left.toInt().coerceAtLeast(0),
            panel.top.toInt().coerceAtLeast(0),
            panel.width.toInt().coerceAtMost(full.width),
            panel.height.toInt().coerceAtMost(full.height),
        )
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use { img.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun phoneHeightShowsTranslationClearlyWithoutAiRewrite() {
        val (hub, spoken) = fakeSpeaker()
        val copied = mutableListOf<String>()
        val inserted = mutableListOf<String>()
        val choices = mutableListOf<TranslateEngineChoice>()
        val longSource = "CyIME Resuming Incomplete Claude Tasks Conversation Log\n" +
            "我判断你的真实目的是：大目标是在 Android 1.16.13 与 Windows 桌面版封版前，持续清空真正未修的高优 Bug 与剪贴板翻译体验问题。"

        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(),
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.requiredSize(360.dp, 270.dp)) {
                        ClipboardTranslateView(
                            text = longSource,
                            backgroundColor = Color(0xFF14161A),
                            textColor = Color(0xFFE8ECF2),
                            accentColor = Color(0xFF7CA6FF),
                            cardBgColor = Color(0xFF22262E),
                            onBack = {},
                            onInsert = { inserted += it },
                            onCopy = { copied += it },
                            onOpenApiSettings = {},
                            initialOnlineConfigured = true,
                            translator = { _, _, target, choice ->
                                choices += choice
                                val engine = if (choice == TranslateEngineChoice.OFFLINE) {
                                    TranslateEngineUsed.OFFLINE
                                } else {
                                    TranslateEngineUsed.ONLINE
                                }
                                ClipboardTranslateResult.Success(
                                    text = if (engine == TranslateEngineUsed.ONLINE) {
                                        "Online translation: Clear high-priority bugs and fix clipboard translation cleanly."
                                    } else {
                                        "Offline translation: Clear high-priority bugs."
                                    },
                                    engine = engine,
                                    targetLanguage = target,
                                )
                            },
                        )
                    }
                }
            }
        }
        rule.waitForIdle()

        // 绝不跳进 AI 改写
        assertEquals(0, rule.onAllNodesWithText("AI 改写", substring = true).fetchSemanticsNodes().size)
        // 返回按钮、语言栏、在线标、译文、底部三按钮全部同屏可见
        rule.onNodeWithContentDescription("返回").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-source").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-target").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-engine").assertTextEquals("在线").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-result").assertTextContains("Online translation", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-speak-result").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-copy").assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-insert").assertIsDisplayed()
        dumpRender("clipboard-translate-online-phone")

        // 点朗读译文 → 开始读并切换成「停止」，再点停掉
        rule.onNodeWithTag("clipboard-translate-speak-result").performClick()
        rule.waitForIdle()
        assertEquals(SpeechNow(SpeechSource.TRANSLATE, "translate:result"), hub.speaking)
        assertTrue(spoken.isNotEmpty())
        rule.onNodeWithTag("clipboard-translate-speak-result").performClick()
        rule.waitForIdle()
        assertNull(hub.speaking)

        // 点复制与上屏
        rule.onNodeWithTag("clipboard-translate-copy").performClick()
        rule.onNodeWithTag("clipboard-translate-insert").performClick()
        rule.waitForIdle()
        assertEquals(1, copied.size)
        assertEquals(1, inserted.size)
        assertTrue(copied.first().startsWith("Online translation"))

        // 点右上「在线」一键切到离线重翻
        rule.onNodeWithTag("clipboard-translate-engine").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-translate-engine").assertTextEquals("离线")
        rule.onNodeWithTag("clipboard-translate-result").assertTextContains("Offline translation", substring = true)
        assertTrue(TranslateEngineChoice.OFFLINE in choices)
    }

    @Test fun apiErrorOffersOneTapSwitchToOffline() {
        var openSettingsCount = 0
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(),
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.requiredSize(360.dp, 270.dp)) {
                        ClipboardTranslateView(
                            text = "Hello world",
                            backgroundColor = Color(0xFF14161A),
                            textColor = Color(0xFFE8ECF2),
                            accentColor = Color(0xFF7CA6FF),
                            cardBgColor = Color(0xFF22262E),
                            onBack = {},
                            onInsert = {},
                            onCopy = {},
                            onOpenApiSettings = { openSettingsCount++ },
                            initialOnlineConfigured = true,
                            translator = { _, _, target, choice ->
                                if (choice == TranslateEngineChoice.OFFLINE) {
                                    ClipboardTranslateResult.Success("你好世界", TranslateEngineUsed.OFFLINE, target)
                                } else {
                                    ClipboardTranslateResult.Error(
                                        message = "密钥不对或没有权限（401）",
                                        canSwitchOffline = true,
                                        canOpenSettings = true,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-translate-error").assertTextContains("401", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("clipboard-translate-settings").assertIsDisplayed().performClick()
        assertEquals(1, openSettingsCount)
        dumpRender("clipboard-translate-error-phone")

        rule.onNodeWithTag("clipboard-translate-use-offline").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("clipboard-translate-result").assertTextEquals("你好世界")
        rule.onNodeWithTag("clipboard-translate-engine").assertTextEquals("离线")
    }
}
