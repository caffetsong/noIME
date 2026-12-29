package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.CornerVariant
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.QwertySwipeSymbols
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.settings.QwertySymbolEditor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 「自定义按键」26 键页（用户 11-15）：「键上显示」里的三个开关切到哪种情形就编辑哪一套。设了 CYIME_RENDER_OUT 时另存截图。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SymbolEditorVariantsRenderTest {
    // 用 v2 的规则：页面里的协程和真机一样，在界面线程上接着跑。旧规则让它在读文件的后台线程上直接接着跑，读得快时
    // 「读完了」正好写在页面第一次排版的当口，那块界面还没登记，刷新通知就丢了，页面一直灰着（#1190，真机没有这回事）。
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String) {
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        val bounds = rule.onNodeWithTag("settings-root").fetchSemanticsNode().boundsInRoot
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        val crop = Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(),
            bounds.width.toInt().coerceAtMost(bitmap.width - bounds.left.toInt()),
            bounds.height.toInt().coerceAtMost(bitmap.height - bounds.top.toInt()))
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        crop.recycle(); bitmap.recycle()
    }

    /** 后台线程池每条线程停在哪（不限本应用代码）。 */
    private fun workers(): String = Thread.getAllStackTraces().filter { (thread, _) ->
        thread.name.startsWith("DefaultDispatcher") || thread.name.startsWith("kotlinx")
    }.entries.groupBy({ (thread, stack) -> "${thread.state} " + stack.take(5).joinToString(" < ") {
        "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } }, { it.key.name })
        .entries.take(6).joinToString(" | ") { "${it.value.size} 条 ${it.key}" }.ifEmpty { "没有" }

    /** 负责刷新页面的几个刷新器各是什么状态：停了、出错退出了，还是有活没干。 */
    private fun recomposers(): String = androidx.compose.runtime.Recomposer.runningRecomposers.value.joinToString("；") {
        "${kotlinx.coroutines.runBlocking { it.state.first() }} 有活 ${it.hasPendingWork} 刷新过 ${it.changeCount} 次" }.ifEmpty { "没有" } +
        "，界面所在窗口 ${rule.activity.lifecycle.currentState}"

    /** 页面读取时做的几步，在这里各做一遍：哪一步抛异常、哪一步慢，后台线程池还接不接活。 */
    private fun probe(app: android.content.Context): String {
        fun step(name: String, run: () -> Any?): String {
            val start = System.nanoTime()
            val end = runCatching(run).fold({ "好" }, { "出错 $it" })
            return "$name $end ${(System.nanoTime() - start) / 1_000_000} 毫秒"
        }
        val ran = java.util.concurrent.CountDownLatch(1)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { ran.countDown() }
        return listOf(
            "线程池" + if (ran.await(3, java.util.concurrent.TimeUnit.SECONDS)) "接活" else "不接活",
            step("配置") { KeysConfigHelper.loadConfig(app) },
            step("自建布局") { com.kingzcheung.xime.settings.CustomKeyboardLayouts.load(app) },
            step("符号") { KeysConfigHelper.qwertySymbolEditorValues(app, false, CornerVariant.BOTH) },
            step("改动") { QwertySwipeSymbols.load(app, false, CornerVariant.BOTH) },
            step("全半角") { QwertySwipeSymbols.loadFollows(app, false, CornerVariant.BOTH) },
            step("版本") { QwertySwipeSymbols.versions(app, false) },
        ).joinToString("，")
    }

    /** 等到编辑的是 [variant] 这一套并且读完。等不到时说清楚停在哪（#1190）。 */
    private fun waitForVariant(variant: CornerVariant) {
        fun shown() = rule.onAllNodesWithText(variant.label, substring = true).fetchSemanticsNodes().isNotEmpty()
        fun button() = rule.onAllNodesWithTag("symbol-row-input").fetchSemanticsNodes().firstOrNull()
        fun enabled() = button()?.config?.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == false
        var rounds = 0
        try { rule.waitUntil(20_000) {
            rounds++; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); shown() && enabled() } }
        catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            val now = rule.onAllNodesWithTag("symbol-variant").fetchSemanticsNodes().joinToString {
                it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).toString() }
            val app = rule.activity
            val text = "页面写着 $now，整排输入按钮 ${if (button() == null) "没有" else if (enabled()) "能点" else "灰着（没读完）"}"
            throw AssertionError("等不到「${variant.label}」：$text，" +
                "数字行 ${SettingsPreferences.isNumberRowEnabled(app)}，上角标 ${SettingsPreferences.isSwipeUpHintsEnabled(app)}，" +
                "下角标 ${SettingsPreferences.isSwipeDownHintsEnabled(app)}。看了 $rounds 次，测试时钟 ${rule.mainClock.currentTime}。页面日志：${org.robolectric.shadows.ShadowLog.getLogsForTag("SymbolEditor").joinToString { it.msg + (it.throwable?.let { e -> " " + e.stackTraceToString().take(600) } ?: "") }.ifEmpty { "没有" }}。刷新器：${recomposers()}。后台线程：${workers()}。逐步重做：${probe(app)}", timeout)
        }
    }

    @Test fun switchesPickTheLayoutAndEditsStayInIt() {
        val app = rule.activity
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
        rule.setContent {
            MaterialTheme {
                Surface(Modifier.requiredSize(400.dp, 1300.dp).testTag("settings-root")) { QwertySymbolEditor(onBack = {}) }
            }
        }
        waitForVariant(CornerVariant.BOTH)
        shot("symbol-editor-both")

        // 打开数字行：换到另一套，第一排上方不再是数字。
        // 页底浮着「显示键盘」按钮，刚滚进来的行在按钮底下，按坐标点会点到按钮：走语义点击。
        rule.onNodeWithTag("symbol-switch-number-row").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForVariant(CornerVariant.NR_BOTH)
        assertTrue(SettingsPreferences.isNumberRowEnabled(app))
        assertTrue(rule.onAllNodesWithText("“", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        shot("symbol-editor-number-row-both")

        // 关掉下方角标：又是另一套（12-07 合并为「键上显示的角标」四选一）。
        rule.onNodeWithTag("corner-hints:up").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForVariant(CornerVariant.NR_UP)
        shot("symbol-editor-number-row-up")

        // 只换了设置页看的那一套，没有往任何一套里写东西。
        for (variant in CornerVariant.entries) assertEquals(emptyMap<String, String>(), QwertySwipeSymbols.load(app, false, variant))
        // 弹框（整排输入、单键修改）在这个测试环境里等不到空闲，不在这里点；整排文字的读写见 CornerVariantSymbolsTest。
    }
}
