package com.kingzcheung.xime.ui.menubar

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.clipboard.ClipboardItem
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 剪贴板面板点击分类标签、顶栏按钮与记录卡片时统一触发按键反馈（声音/振动）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h800dp-hdpi")
class ClipboardFeedbackTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun tappingCategoryActionAndCardTriggersFeedback() {
        KeyboardThemes.initFromConfig(rule.activity)
        var feedbacks = 0
        var selectedText: String? = null
        val items = listOf(
            ClipboardItem(1L, "测试剪贴板反馈", timestamp = 1000L),
        )
        rule.setContent {
            XimeTheme(darkTheme = false) {
                CompositionLocalProvider(LocalKeyboardInputPreferences provides KeyboardInputPreferences()) {
                    Box(Modifier.width(400.dp).height(300.dp)) {
                        ClipboardBoardView(
                            textItems = items,
                            images = emptyList(),
                            initialImages = false,
                            expanded = false,
                            pins = emptySet(),
                            photoAccess = false,
                            failure = null,
                            onBack = {},
                            onQuickSend = {},
                            onSelectText = { selectedText = it },
                            onSelectImage = {},
                            onSplit = { _, _ -> },
                            onAddQuick = {},
                            onPinsChange = {},
                            onRemove = {},
                            onPhotoAccess = {},
                            onPick = {},
                            onSystemPaste = {},
                            onShare = { _, _ -> },
                            onPullRemote = null,
                            onFeedback = { feedbacks++ },
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("clipboard-filter:TEXT").performClick()
        assertEquals(1, feedbacks)
        rule.onNodeWithTag("clipboard-card:text:1").performClick()
        assertEquals(2, feedbacks)
        assertEquals("测试剪贴板反馈", selectedText)
        rule.onNodeWithTag("clipboard-more").performClick()
        assertEquals(3, feedbacks)
    }
}
