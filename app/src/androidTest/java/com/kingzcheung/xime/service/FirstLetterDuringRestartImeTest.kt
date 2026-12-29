package com.kingzcheung.xime.service

import android.content.Context
import android.content.ContextWrapper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 应用重设输入框文字（聊天软件点发送后清空）会让系统重启一次输入，通知晚一点才到键盘。这时刚打下的头一个字母，
 * 引擎已经收了、候选栏还没画出来：不能丢（SpaceAfterTypingImeTest 的 51735722906、51744696230 各丢过一次）。
 * 靠时机碰不准，这里占住主线程等引擎算完，再送重启的通知，每次都正好落在那一小段里。只用虚构的拼音。
 */
@SdkSuppress(minSdkVersion = 29)
class FirstLetterDuringRestartImeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun theLetterTypedJustBeforeTheRestartStays(): Unit = runBlocking {
        rule.runOnUiThread { rule.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val enabled = SchemaManager.getEnabledSchemas(context)
        val location = SettingsPreferences.getInputTextLocation(context)
        SchemaManager.setEnabledSchemas(context, enabled + listOf("rime_ice", "pinyin_14jian"))
        assertTrue(RimeConfigHelper.prepareEngine(context))
        assertTrue(RimeConfigHelper.ensureDeployment(context))
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeId = "${context.packageName}/com.kingzcheung.xime.service.XimeInputMethodService"
        shell("ime enable $imeId"); shell("ime set $imeId")
        lateinit var editor: EditText
        rule.setContent {
            AndroidView(factory = { FrameLayout(it).also { frame ->
                editor = EditText(it).apply {
                    id = 701
                    inputType = InputType.TYPE_CLASS_TEXT
                    imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
                frame.addView(editor, FrameLayout.LayoutParams(-1, 180))
            } })
        }
        rule.waitForIdle()
        rule.runOnUiThread { editor.requestFocus(); imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
        var found: XimeInputMethodService? = null
        rule.waitUntil(60_000) {
            rule.runOnUiThread { found = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::findService) }
            found?.inputReadiness?.ticket() != null && found?.keyboardCallbacks != null
        }
        val service = checkNotNull(found)
        fun drain() {
            val done = java.util.concurrent.atomic.AtomicBoolean(false)
            rule.runOnUiThread { service.keyRouter.postRimeJob { withContext(Dispatchers.Main) { done.set(true) } } }
            rule.waitUntil(20_000) { done.get() }
        }
        // 引擎正忙（在整理候选）时读编码会读成空的，等它闲下来。
        fun code(): String {
            val limit = SystemClock.uptimeMillis() + 5000
            var value = service.rimeEngine.getInput()
            while (value.isEmpty() && SystemClock.uptimeMillis() < limit) { SystemClock.sleep(50); value = service.rimeEngine.getInput() }
            return value
        }
        val failures = ArrayList<String>()
        var inTheGap = 0
        try {
            for (place in listOf(SettingsPreferences.INPUT_TEXT_CANDIDATE_BAR, SettingsPreferences.INPUT_TEXT_INPUT_BOX))
                for ((schema, keys) in listOf("rime_ice" to listOf("n", "i", "h", "a", "o"),
                    "pinyin_14jian" to listOf("bn", "ui", "gh", "as", "op"))) {
                    SettingsPreferences.setInputTextLocation(context, place)
                    rule.runOnUiThread { service.schemaController.switchSchema(schema) }
                    drain(); SystemClock.sleep(1500); drain()
                    fun type(rest: List<String>) = rest.forEach { key ->
                        rule.runOnUiThread { service.keyboardCallbacks!!.onKeyPress(key, false) }
                        SystemClock.sleep(80)
                    }
                    fun clear() {
                        rule.runOnUiThread { service.keyboardCallbacks!!.onKeyPress("clear_composition", false) }
                        drain(); SystemClock.sleep(300); drain()
                        rule.runOnUiThread { editor.setText("") }
                        SystemClock.sleep(500); drain()
                    }
                    clear()
                    type(keys); drain(); SystemClock.sleep(300)
                    val whole = code()
                    if (whole.isEmpty()) failures.add("$place $schema 对照没读到编码，测不了")
                    repeat(5) { round ->
                        clear()
                        var gap = false
                        rule.runOnUiThread {
                            service.keyboardCallbacks!!.onKeyPress(keys.first(), false)
                            // 主线程占着，候选画不上去；引擎那边照常把这个字母算完。
                            val limit = SystemClock.uptimeMillis() + 3000
                            while (service.inputCommands.hasPendingCommands && SystemClock.uptimeMillis() < limit) SystemClock.sleep(1)
                            gap = !service.inputCommands.hasPendingCommands && !service.candidateState.value.isComposing
                            // 系统重启输入时两步连着来；清编码的是第二步排进队列的引擎准备。
                            val info = service.currentInputEditorInfo
                            service.onStartInput(info, true)
                            service.onStartInputView(info, true)
                        }
                        if (gap) inTheGap++
                        drain()
                        type(keys.drop(1)); drain(); SystemClock.sleep(300); drain()
                        val input = code()
                        val shown = service.candidateState.value.candidates.firstOrNull().orEmpty()
                        Log.i(TAG, "$place $schema round=$round gap=$gap input=$input whole=$whole first=$shown")
                        if (input != whole) failures.add("$place $schema 第 $round 次：剩「$input」，该是「$whole」")
                        if (!gap) failures.add("$place $schema 第 $round 次：没落在那一小段里，测不了")
                    }
                    clear()
                }
        } finally {
            SettingsPreferences.setInputTextLocation(context, location)
            SchemaManager.setEnabledSchemas(context, enabled)
        }
        Log.i(TAG, "RESULT restart gap=$inTheGap failed=${failures.size}")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText() }

    private fun findService(view: View): XimeInputMethodService? {
        var context: Context? = view.context
        while (context != null) {
            if (context is XimeInputMethodService) return context
            context = (context as? ContextWrapper)?.baseContext?.takeUnless { it === context }
        }
        if (view is ViewGroup) for (index in 0 until view.childCount) findService(view.getChildAt(index))?.let { return it }
        return null
    }

    private companion object { const val TAG = "FirstLetterDuringRestartImeTest" }
}
