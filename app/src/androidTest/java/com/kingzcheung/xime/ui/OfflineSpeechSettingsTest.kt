package com.kingzcheung.xime.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.settings.SpeechDictationModelSubPage
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Rule
import org.junit.Test

/** 语音设置只说明怎么认、给出语音包下载，不让用户选模型（speech-arch-1214）。 */
class OfflineSpeechSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun screen() = rule.setContent { XimeTheme(darkTheme = true) { Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { SpeechDictationModelSubPage() }
    } } }

    @Test fun everyLanguageIsAutomaticWithoutModelPickers() = withJapaneseOn(rule.activity) {
        screen()
        listOf("zh", "en", "ja").forEach { rule.onNodeWithTag("speech-language:$it").performScrollTo().assertIsDisplayed() }
        rule.onAllNodes(hasTestTag("speech-finish:zh:none")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("speech-choice:zh:paraformer-zh-en-int8")).assertCountEquals(0)
        listOf("Paraformer", "SenseVoice", "X-ASR", "Zipformer").forEach {
            rule.onAllNodes(hasText(it, substring = true)).assertCountEquals(0)
        }
    }
}
