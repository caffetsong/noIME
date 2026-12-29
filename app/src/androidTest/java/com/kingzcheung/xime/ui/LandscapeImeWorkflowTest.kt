package com.kingzcheung.xime.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.*
import com.kingzcheung.xime.settings.SettingsPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LandscapeImeWorkflowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @Test fun landscapeDefaultsAndResizeStayAttachedToTheActualFloatingCard(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val saved = prefs.all.toMap()
        val previousIme = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val engine = RimeEngine.getInstance()
        lateinit var editor: EditText
        val previousAutofill = instrumentation.suspendAutofillService()
        // 后面要切 japanese（26 键日语）：日语默认关，不先打开就切不过去，只会留在中文 26 键上。
        val restoreLanguages = turnJapaneseOn(context)
        try {
            instrumentation.freezeOrientation(landscape = true)
            val (user, shared) = RimeConfigHelper.initializeRimeDataAsync(context)
            engine.initialize(user, shared); assertTrue(RimeConfigHelper.ensureDeployment(context)); assertTrue(engine.ensureSession())
            assertTrue(context.resources.configuration.screenWidthDp > context.resources.configuration.screenHeightDp)
            assertTrue(engine.switchSchema("t9_pinyin")); engine.setOption("ascii_mode", false)
            engine.setUserConfigBool("var/option/ascii_mode", false)
            SettingsPreferences.setCurrentSchema(context, "t9_pinyin")
            // 横屏新装默认固定、不透明（用户 10-31）；本用例测横屏悬浮流程，自己开悬浮、设半透明。
            prefs.edit().remove("landscape_layout_v2").remove("keyboard_opacity_landscape").remove("floating_keyboard_opacity_landscape")
                .remove("floating_mode_landscape").remove("keyboard_height_screen_landscape")
                .also { edit -> prefs.all.keys.filter { it.startsWith("keyboard_height_dp_landscape_sw") }.forEach(edit::remove) }
                .putInt("keyboard_height_dp_landscape", 60).commit()
            assertFalse(SettingsPreferences.isFloatingMode(context, true))
            assertEquals(1f, SettingsPreferences.getKeyboardOpacity(context), 0.001f)
            // 老数据只有一份透明度、当时存着悬浮：这份归悬浮（固定/悬浮分开存之前写的人保留原值）。
            prefs.edit().putBoolean("floating_mode_landscape", true).putFloat("keyboard_opacity_landscape", 0.5f)
                .remove("floating_keyboard_opacity_landscape").commit()
            assertTrue(SettingsPreferences.isFloatingMode(context, true))
            assertEquals(0.5f, SettingsPreferences.getKeyboardOpacity(context), 0.001f)
            // 存的横屏高度太矮（60dp）时拉回下限。11-22 起下限按这块屏的物理尺寸算（最多 244dp，大屏平板更低），
            // 不再是固定的 228/244：12-15 的模拟器平板下限低于 228，原来的断言在这里必挂。
            val landscapeFloor = com.kingzcheung.xime.ui.keyboard.keyboardHeightBounds(
                context.resources.configuration.screenHeightDp, true,
                minHeightDp = com.kingzcheung.xime.ui.keyboard.keyboardHeightFloorDp(context)).first
            assertTrue("下限 $landscapeFloor 要比存的 60dp 高", landscapeFloor > 60)
            assertEquals(landscapeFloor, SettingsPreferences.getKeyboardHeightDp(context, true))
            shell("ime enable ${context.packageName}/com.kingzcheung.xime.service.XimeInputMethodService")
            shell("ime set ${context.packageName}/com.kingzcheung.xime.service.XimeInputMethodService")
            rule.setContent { AndroidView(factory = { EditText(it).also { editor = it; it.hint = "横屏悬浮输入回归" } }, modifier = Modifier.fillMaxWidth().height(60.dp)) }
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            rule.runOnUiThread { editor.requestFocus(); imm.restartInput(editor); imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
            rule.waitUntil(30000) { rule.onAllNodesWithTag("floating-drag-bar").fetchSemanticsNodes().isNotEmpty() }
            val density = context.resources.displayMetrics.density
            fun cardWidth(): Float = rule.onNodeWithTag("floating-keyboard-card").fetchSemanticsNode().size.width.toFloat()
            val nineWidth = cardWidth()
            // 九键左下的模式键（!@#）。t9-symbol-key 这个标记早没了，模式键统一标 mode-slot-1/2。
            val symbol = rule.onNodeWithTag("mode-slot-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("横屏最低行高保持可用: $symbol density=$density", symbol.height >= 40 * density)
            screenshot("landscape-t9")
            rule.onNodeWithTag("toolbar-leading").performClick()
            rule.waitForIdle()
            // 菜单格子按入口 id 标记（menu-item:float），不按显示的字；不在这一页就往后翻。
            val resizeItem = "menu-item:${com.kingzcheung.xime.keyboard.ToolbarButton.FLOAT.id}"
            repeat(3) {
                if (rule.onAllNodesWithTag(resizeItem).fetchSemanticsNodes().isEmpty()) {
                    rule.onNodeWithTag("menu-pages", useUnmergedTree = true).performTouchInput { swipeLeft() }
                    rule.waitForIdle()
                }
            }
            rule.onNodeWithTag(resizeItem).performClick()
            rule.onNodeWithTag("keyboard-opacity-slider").assertIsDisplayed()
            val before = rule.onNodeWithContentDescription("确认").fetchSemanticsNode().positionOnScreen
            // 调节面板开着时没有底部拖动条（FloatingKeyboardContainer：previewRect 不为空就不画 DragBar），
            // 移动悬浮键盘是拖调节框的内部（它的说明就是「拖动内部移动悬浮键盘」）。
            // 调节框铺满整个输入法窗口，框的正中不一定在卡片上；按在卡片外不算移动（KeyboardResizeOverlay「框外不是移动区域」），
            // 卡片正中又是调节面板。按在卡片左侧、躲开边角热区（36dp）的地方。
            // 用系统的 input swipe 拖（屏幕坐标），和 12-15 模拟器上的手动试验同一种注入：那次卡片和「确认」一起移了约 86px，
            // 拖动条对照组约 88px；同样的位置用 Compose 的 performTouchInput 分步拖，卡片 701→701 一点不动（26ui4b）。
            // positionOnScreen 是每次读都现算的属性（SemanticsNode 的 getter），留着节点拖完再读，读到的是拖完的位置。
            // 26ui6 就是这样：按在 1054 = 拖前 958 + 96，断言里「拖前」却读成拖完的 844，把移了 114px 报成没动。所以先把数取出来。
            val cardNode = rule.onNodeWithTag("floating-keyboard-card", useUnmergedTree = true).fetchSemanticsNode()
            val cardBefore = cardNode.positionOnScreen
            val grabX = (cardBefore.x + 48f * density).toInt()
            val grabY = (cardBefore.y + cardNode.size.height / 2f).toInt()
            shell("input swipe $grabX $grabY ${grabX - (65f * density).toInt()} ${grabY - (30f * density).toInt()} 600")
            rule.waitForIdle()
            val after = rule.onNodeWithContentDescription("确认").fetchSemanticsNode().positionOnScreen
            val cardAfter = rule.onNodeWithTag("floating-keyboard-card", useUnmergedTree = true).fetchSemanticsNode().positionOnScreen
            // 分开报：卡片没动 = 拖动没被认出来；卡片动了面板没跟 = 产品问题。
            assertTrue("拖调节框内部要能移动悬浮卡片：卡片 x ${cardBefore.x} → ${cardAfter.x}，按在屏幕 ($grabX,$grabY)",
                kotlin.math.abs(cardAfter.x - cardBefore.x) > 10 * density)
            assertTrue("调节面板必须随键盘左右移动：确认 x ${before.x} → ${after.x}，卡片 x ${cardBefore.x} → ${cardAfter.x}",
                kotlin.math.abs(after.x - before.x) > 10 * density)
            val confirm = rule.onNodeWithContentDescription("确认").fetchSemanticsNode()
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            val nav = editor.rootWindowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            assertTrue("确认不被导航栏挡住", confirm.positionOnScreen.y + confirm.size.height < bitmap.height - nav)
            bitmap.recycle()
            screenshot("landscape-resize-moved")
            // 调节面板里没有拖动条：切回悬浮后看悬浮卡片在（同 ResizeTransactionImeTest，26 上已过）。
            rule.onNodeWithContentDescription("悬浮键盘").performClick()
            rule.onNodeWithTag("keyboard-opacity-slider").assertIsDisplayed()
            rule.onNodeWithContentDescription("悬浮键盘").performClick()
            rule.onNodeWithTag("floating-keyboard-card", useUnmergedTree = true).assertExists()
            rule.onNodeWithContentDescription("确认").performClick()
            assertTrue(engine.switchSchema("japanese"))
            SettingsPreferences.setCurrentSchema(context, "japanese")
            rule.runOnUiThread { imm.restartInput(editor); imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
            rule.waitUntil(10000) { rule.onAllNodesWithText("Q").fetchSemanticsNodes().isNotEmpty() || rule.onAllNodesWithText("q").fetchSemanticsNodes().isNotEmpty() }
            assertEquals("26键横屏宽约为九键1.2倍", 1.2f, cardWidth() / nineWidth, 0.06f)
            screenshot("landscape-qwerty")
        } catch (t: Throwable) { screenshot("landscape-failure"); throw t }
        finally {
            instrumentation.unfreezeOrientation()
            instrumentation.restoreAutofillService(previousAutofill)
            restoreLanguages()
            engine.clearComposition()
            prefs.edit().clear().also { edit -> saved.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Int -> edit.putInt(k,v); is Float -> edit.putFloat(k,v); is Long -> edit.putLong(k,v); is Boolean -> edit.putBoolean(k,v); is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet()) } } }.commit()
            if (!previousIme.isNullOrBlank()) shell("ime set $previousIme")
        }
    }
    private fun shell(cmd: String): String = ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)).bufferedReader().use { it.readText() }
    private fun screenshot(name: String) {
        val i = InstrumentationRegistry.getInstrumentation()
        val dir = File(i.targetContext.getExternalFilesDir(null), "round4").apply { mkdirs() }
        i.uiAutomation.takeScreenshot().also { bitmap -> File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle() }
    }
}
