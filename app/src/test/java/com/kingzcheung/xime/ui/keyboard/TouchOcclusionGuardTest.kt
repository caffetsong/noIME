package com.kingzcheung.xime.ui.keyboard

import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 输入法自己的键盘窗口是受信任的，但它开出来的子窗口（拼音气泡、Compose Popup、模糊垫底窗）不是。
 * 这种窗口「不接触摸、整窗又不透明」地压在别的应用上，点在那块的触摸会被系统丢掉，三星还弹
 * 「CyIME 未针对最新版本的 Android 进行优化。屏幕触摸可能会延迟或无法识别」（12-14）。
 *
 * 规矩：每个用 FLAG_NOT_TOUCHABLE 的文件都要登记在 [allowed] 里写清为什么不会压着应用；
 * 拼音气泡每个窗口藏起来时都要把整窗透明度设成 0（[ImeChildWindow] 的 hidden）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TouchOcclusionGuardTest {
    private val root = File("src/main/java")

    private val allowed = mapOf(
        "com/kingzcheung/xime/ui/keyboard/CandidateBar.kt" to
            "拼音气泡藏起来时不接触摸，同时整窗透明度设 0（ImeChildWindow），系统当它不存在",
        "com/kingzcheung/xime/ui/keyboard/SwipeBubbleOverlay.kt" to
            "滑动/长按/拂动气泡只在手指按着键时出现，手指在键盘上，不会同时点应用",
        "com/kingzcheung/xime/service/ImeGlassBlurWindow.kt" to
            "模糊垫底窗只铺在键盘卡片、气泡、菜单底下（上面是接触摸的窗口），藏起来时透明度 0",
    )

    @Test
    fun everyNotTouchableWindowIsRegistered() {
        val users = root.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .filter { file -> file.readLines().any { "FLAG_NOT_TOUCHABLE" in it.substringBefore("//") } }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toSet()
        val unregistered = users - allowed.keys
        assertTrue("这些文件开了不接触摸的窗口，先确认它不会不透明地压在别的应用上，再登记到 allowed 写明原因：\n" +
            unregistered.joinToString("\n"), unregistered.isEmpty())
    }

    @Test
    fun everyPreeditWindowPassesHiddenToTheWindowItself() {
        val source = File(root, "com/kingzcheung/xime/ui/keyboard/CandidateBar.kt").readText()
        val windows = Regex("""(?<![\w.\[])ImeChildWindow\(""").findAll(source).count()
        val passing = Regex("""ImeChildWindow\(positionProvider, preeditWindowFlags\(hidden[^\n]*\), hidden\) \{""").findAll(source).count()
        assertTrue("没找到拼音气泡的窗口，检查本测试的匹配", windows > 0)
        assertEquals("每个拼音气泡窗口都要把 hidden 交给 ImeChildWindow（整窗透明度设 0）", windows, passing)
    }

    @get:org.junit.Rule
    val compose = androidx.compose.ui.test.junit4.createComposeRule()

    /** 藏起来：真窗口的整窗透明度是 0、不接触摸；再显示时回到 1、接触摸；窗口还是同一个。 */
    @Test
    fun hiddenWindowAlphaReachesTheWindowParams() {
        val hidden = mutableStateOf(false)
        var window: View? = null
        val provider = object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize) = IntOffset(3, 5)
        }
        compose.setContent {
            ImeChildWindow(provider, preeditWindowFlags(hidden.value), hidden.value) {
                val view = LocalView.current
                SideEffect { window = view.rootView }
                Box(Modifier.size(20.dp))
            }
        }
        fun check(alpha: Float, touchable: Boolean) = compose.runOnIdle {
            val params = window!!.layoutParams as WindowManager.LayoutParams
            assertEquals(alpha, params.alpha)
            assertEquals(touchable, params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0)
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertEquals(3 to 5, params.x to params.y)
        }
        check(1f, true)
        val first = window
        hidden.value = true
        check(0f, false)
        hidden.value = false
        check(1f, true)
        assertTrue(first === window)
    }
}
