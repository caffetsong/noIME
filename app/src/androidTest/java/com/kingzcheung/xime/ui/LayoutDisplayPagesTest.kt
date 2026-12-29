package com.kingzcheung.xime.ui

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.ui.settings.LayoutDisplayPages
import com.kingzcheung.xime.ui.settings.LayoutDisplaySettingsContent
import com.kingzcheung.xime.ui.settings.LayoutInputCategory
import com.kingzcheung.xime.ui.settings.LayoutInputSettingsContent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 「键盘布局」页：各布局入口、自定义布局、按键符号、分体键盘、数字框。候选词、按键与手势从首页直接进入，返回回首页。
 *  14 键、九键、假名提示和拂动圆盘合在「九键与 14 键」一页。 */
class LayoutDisplayPagesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** 这两页是 LazyColumn，屏幕外的项还没生成，先让列表滚到它，再滚到它自己那一行。 */
    private fun scrollTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
        return rule.onNode(matcher).performScrollTo()
    }

    @Test fun layoutIndexHoldsLayoutsSymbolsSplitAndNumberKeyboard() {
        rule.setContent { MaterialTheme { LayoutDisplaySettingsContent(onBack = {}) } }
        rule.onNodeWithText("键盘布局").assertExists()
        rule.onNodeWithText("九键与 14 键").assertExists()
        scrollTo(hasText("布局管理")).assertIsDisplayed()
        scrollTo(hasText("自定义按键")).assertIsDisplayed()
        scrollTo(hasText("分体键盘")).assertIsDisplayed()
        scrollTo(hasText("数字框自动数字键盘")).assertIsDisplayed()
        save("index")
    }

    @Test fun pagesOpenedFromHomeGoBackHome() {
        val route = androidx.compose.runtime.mutableStateOf(LayoutDisplayPages.first().first)
        var backs = 0
        rule.setContent {
            MaterialTheme {
                androidx.compose.runtime.key(route.value) {
                    LayoutDisplaySettingsContent(onBack = { backs++ }, initialPage = route.value)
                }
            }
        }
        for ((id, title, _) in LayoutDisplayPages) {
            rule.runOnIdle { route.value = id; backs = 0 }
            rule.onNodeWithText(title).assertExists()
            save("page-$title")
            rule.onNodeWithContentDescription("返回").performClick()
            rule.runOnIdle { assertEquals("$title 返回首页", 1, backs) }
        }
    }

    /** 12-14 他：不改键、只想换角标触发方式的人，在原来的「按键与手势」里就能换，不用进「自定义按键」。 */
    @Test fun gesturesPageChangesCornerTriggerWithoutKeyEditor() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.read(context).copy(cornerSymbolInput = true).save(context)
        rule.setContent { MaterialTheme { LayoutDisplaySettingsContent(onBack = {}, initialPage = "gestures") } }
        scrollTo(hasTestTag("fourteen-letter-distance")).assertIsDisplayed()
        scrollTo(hasTestTag("corner-symbol-input")).assertIsDisplayed()
        scrollTo(hasTestTag("corner-input:LONG_PRESS")).assertIsDisplayed()
        scrollTo(hasTestTag("symbol-long-press-slider")).assertIsDisplayed()
        scrollTo(hasTestTag("reverse-symbol-swipe")).assertIsDisplayed()
        scrollTo(hasTestTag("gestures-key-editor-jump")).assertIsDisplayed()
        save("page-gestures-corner")
    }

    @Test fun nineKeyPageHoldsFourteenKeyFlickAndKanaSettings() = withJapaneseOn(
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext) {
        rule.setContent { MaterialTheme { LayoutInputSettingsContent(LayoutInputCategory.Nine, onBack = {}) } }
        rule.onNodeWithText("拂动选字母").assertExists()
        rule.onNodeWithText("左右滑动选字母").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("flick-direction-disc").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("kana-direction-hints").performScrollTo().assertIsDisplayed()
        save("page-nine-fourteen")
    }

    private fun save(name: String) {
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "layout-display-pages").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
    }
}
