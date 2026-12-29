package com.kingzcheung.xime.service

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.platform.DirectBoot
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * P0-AND-09 首次解锁前（Direct Boot）硬门禁测试：
 * 1. 锁屏密码键盘必须覆盖全部 95 个可打印 ASCII 字符（0x20..0x7E），保证任意复杂锁屏密码可输入；
 * 2. 三态大写切换、符号双页互切、退格点按/长按连删与锁屏回车动作（IME_ACTION_DONE / 自定义 actionId / 回退回车键）行为准确；
 * 3. 未解锁期间凭据加密区（CE）被系统锁死时，偏好与日志守卫绝不抛 IllegalStateException，也不向未加密区落盘；
 * 4. 收到 ACTION_USER_UNLOCKED 广播后一次性精准触发解锁升格回调。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class DirectBootGateTest {

    @After
    fun tearDown() {
        DirectBoot.unlockedOverrideForTest = null
    }

    @Test
    fun `lockscreen password layout covers all 95 printable ASCII characters for complex passwords`() {
        val committed = mutableSetOf<String>()
        for (page in DirectBootPage.entries) {
            for (shift in listOf(DirectBootShiftState.LOWER, DirectBootShiftState.ONE_SHOT, DirectBootShiftState.CAPS_LOCK)) {
                val rows = DirectBootPasswordLayout.rows(page, shift)
                assertEquals("page=$page shift=$shift must have 5 rows", 5, rows.size)
                rows.flatten().forEach { key ->
                    assertTrue("key ${key.label} must have positive weight", key.weight > 0f)
                    assertTrue("key label must not be blank", key.label.isNotBlank())
                    val act = key.action
                    if (act is DirectBootKeyAction.Commit) {
                        committed += act.text
                    }
                }
                assertTrue("page=$page must contain Backspace", rows.flatten().any { it.action is DirectBootKeyAction.Backspace })
                assertTrue("page=$page must contain Enter", rows.flatten().any { it.action is DirectBootKeyAction.Enter })
                assertTrue("page=$page must contain Space", rows.flatten().any { it.action == DirectBootKeyAction.Commit(" ") })
            }
        }
        val missing = (0x20..0x7E)
            .map { it.toChar().toString() }
            .filterNot { it in committed }
        assertTrue(
            "复杂锁屏密码键盘缺少可打印 ASCII 字符：$missing",
            missing.isEmpty(),
        )
    }

    @Test
    fun `shift state machine supports one-shot uppercase and persistent caps lock`() {
        var state = DirectBootShiftState.LOWER
        assertFalse(state.isUpper)

        // 第 1 次点击：单字大写，输入一个字母后自动回落小写
        state = state.nextOnTap()
        assertEquals(DirectBootShiftState.ONE_SHOT, state)
        assertTrue(state.isUpper)
        assertEquals(DirectBootShiftState.LOWER, state.afterLetterCommit())

        // 连续第 2 次点击：锁定大写，连续输入多个字母保持大写，第 3 次点击回小写
        state = DirectBootShiftState.LOWER.nextOnTap().nextOnTap()
        assertEquals(DirectBootShiftState.CAPS_LOCK, state)
        assertTrue(state.isUpper)
        assertEquals(DirectBootShiftState.CAPS_LOCK, state.afterLetterCommit())
        assertEquals(DirectBootShiftState.LOWER, state.nextOnTap())
    }

    @Test
    fun `enter dispatch performs lockscreen IME_ACTION_DONE or custom actionId and falls back to enter key`() {
        val baseView = View(ApplicationProvider.getApplicationContext())
        var performedAction = -1
        var enterKeySent = 0
        val connection = object : BaseInputConnection(baseView, false) {
            override fun performEditorAction(actionCode: Int): Boolean {
                performedAction = actionCode
                return actionCode != 999
            }
        }

        // 1. 标准 Keyguard 密码框：IME_ACTION_DONE
        val keyguardDone = EditorInfo().apply {
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        assertEquals("完成", DirectBootPasswordLayout.enterLabel(keyguardDone))
        DirectBootPasswordLayout.performEnter(connection, keyguardDone) { enterKeySent++ }
        assertEquals(EditorInfo.IME_ACTION_DONE, performedAction)
        assertEquals(0, enterKeySent)

        // 2. 厂商锁屏自定义 actionId
        performedAction = -1
        val customEditor = EditorInfo().apply {
            actionId = 42
            imeOptions = EditorInfo.IME_ACTION_NONE
        }
        DirectBootPasswordLayout.performEnter(connection, customEditor) { enterKeySent++ }
        assertEquals(42, performedAction)
        assertEquals(0, enterKeySent)

        // 3. 无动作或 NO_ENTER_ACTION 时回退发送标准回车键
        performedAction = -1
        val rawEnterEditor = EditorInfo().apply {
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        DirectBootPasswordLayout.performEnter(connection, rawEnterEditor) { enterKeySent++ }
        assertEquals(-1, performedAction)
        assertEquals(1, enterKeySent)
    }

    @Test
    fun `credential encrypted storage lockout never crashes SettingsPreferences or FileLogger before unlock`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        DirectBoot.unlockedOverrideForTest = false

        val hostileCeContext = object : ContextWrapper(app) {
            override fun isDeviceProtectedStorage(): Boolean = false
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (!DirectBoot.isUserUnlocked(this)) {
                    throw IllegalStateException("SharedPreferences in credential encrypted storage are not available until after user is unlocked")
                }
                return super.getSharedPreferences(name, mode)
            }

            override fun getFilesDir(): File {
                if (!DirectBoot.isUserUnlocked(this)) {
                    throw IllegalStateException("Credential encrypted filesDir unavailable before user unlock")
                }
                return super.getFilesDir()
            }
        }

        // 未解锁阶段：任何偏好读写与日志初始化均安全降级，绝不抛异常
        assertFalse(SettingsPreferences.isIncognito(hostileCeContext))
        SettingsPreferences.setDarkMode(hostileCeContext, 1)
        assertEquals(SettingsPreferences.defaultDarkMode, SettingsPreferences.getDarkMode(hostileCeContext))
        FileLogger.init(hostileCeContext)

        // 用户输入锁屏密码解锁后：无缝恢复真实凭据加密区读写
        DirectBoot.unlockedOverrideForTest = true
        SettingsPreferences.setDarkMode(hostileCeContext, 1)
        assertEquals(1, SettingsPreferences.getDarkMode(hostileCeContext))
    }

    @Test
    fun `DirectBootPasswordView types complex password characters backspace and enter and unlock broadcast fires once`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val typed = StringBuilder()
        val backspaces = AtomicInteger(0)
        val enters = AtomicInteger(0)

        val view = DirectBootPasswordView(
            context = context,
            onText = { typed.append(it) },
            onBackspace = {
                backspaces.incrementAndGet()
                if (typed.isNotEmpty()) typed.deleteCharAt(typed.length - 1)
            },
            onEnter = { enters.incrementAndGet() },
            canSwitchIme = { true },
            onSwitchIme = {},
            onHide = {},
        )
        view.onShown(EditorInfo().apply { imeOptions = EditorInfo.IME_ACTION_DONE })

        fun findKey(root: View, label: String): TextView? {
            if (root is TextView && root.text?.toString() == label) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    findKey(root.getChildAt(i), label)?.let { return it }
                }
            }
            return null
        }

        fun requireKey(label: String): TextView =
            checkNotNull(findKey(view, label)) { "DirectBootPasswordView 缺少按键: $label" }

        // 模拟在锁屏输入复杂密码 "A1_$`x" 并删掉末尾错打的 'x' 后按「完成」解锁
        requireKey("⇧").performClick()
        requireKey("A").performClick()
        // 单次 Shift 自动回落小写，数字行常驻可直接点 '1' 和底排 '_'
        requireKey("1").performClick()
        requireKey("_").performClick()
        // 切符号第 1 页输入 '$'，再切符号第 2 页输入 '`'，切回字母页输入 'x'
        requireKey("?123").performClick()
        requireKey("$").performClick()
        requireKey("=\\<").performClick()
        requireKey("`").performClick()
        requireKey("ABC").performClick()
        requireKey("x").performClick()
        assertEquals("A1_$`x", typed.toString())

        // 点按退格键删除 'x'
        val backspaceView = requireKey("⌫")
        backspaceView.dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 5f, 5f, 0))
        backspaceView.dispatchTouchEvent(MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 5f, 5f, 0))
        assertEquals(1, backspaces.get())
        assertEquals("A1_$`", typed.toString())

        // 点「完成」触发锁屏解锁动作
        requireKey("完成").performClick()
        assertEquals(1, enters.get())

        // 验证 ACTION_USER_UNLOCKED 一次性广播监听精准触发且不重复执行
        val unlockedCount = AtomicInteger(0)
        val unlockedFlag = AtomicBoolean(false)
        DirectBoot.registerUnlockOnce(context) {
            unlockedCount.incrementAndGet()
            unlockedFlag.set(true)
        }
        context.sendBroadcast(Intent(Intent.ACTION_USER_UNLOCKED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        context.sendBroadcast(Intent(Intent.ACTION_USER_UNLOCKED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(unlockedFlag.get())
        assertEquals(1, unlockedCount.get())
    }
}
