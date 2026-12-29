package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 打快了误输入（12-20 群友：「温度」打快了四次有三次变「温奴」）：两只拇指交替快打 wendu，
 * 各种交叠（后按的先抬、先按的手指轻微挪动、后按的手指轻微滑动），在默认设置、开着左右滑移动光标、
 * 开着中文滑行时都要原样出 wendu，不丢键、不换键。用例把每种组合出的字一起列出来，哪种不对一眼看见。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-xhdpi")
class FastTwoThumbWordTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val typed = StringBuilder()
    private var touchSlop = 0f
    /** 现在摆着的键盘；一个用例里换设置时只换它，界面只能设一次。 */
    private var shown by mutableStateOf<Triple<String, KeyboardInputPreferences, KeyboardViewModel>?>(null)

    private fun show(schema: String, prefs: KeyboardInputPreferences) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeysConfigHelper.setActiveKeyboardSchema(schema)
        com.kingzcheung.xime.ui.theme.KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val first = shown == null
        shown = Triple(schema, prefs, KeyboardViewModel(app))
        if (first) setBoard()
        rule.waitForIdle()
    }

    private fun setBoard() {
        val onKeyPress: (String) -> Unit = { key -> typed.append(key) }
        rule.setContent {
            val (schema, prefs, vm) = shown ?: return@setContent
            key(shown) {
            touchSlop = LocalViewConfiguration.current.touchSlop
            CompositionLocalProvider(LocalKeyboardExplicitWidth provides true,
                LocalKeyboardInputActions provides KeyboardInputActions(
                    onLetterSwipeAction = { typed.append("[" + it.removePrefix("text:") + "]") },
                    onCursorMove = { typed.append(if (it < 0) "<" else ">") }),
                LocalKeyboardInputPreferences provides prefs) {
                MaterialTheme {
                    Box(Modifier.requiredSize(360.dp, 240.dp)) {
                        KeyboardLayout(onKeyPress, vm, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {},
                            glide = GlideCallbacks(onGlideWord = { _, _ -> }, onGlideCode = { w, _, _ -> typed.append("{$w}") },
                                onGlidePreviewHold = { typed.append("{glide}"); null })),
                            KeyboardUiState(currentSchemaId = schema, isAsciiMode = false), false,
                            Modifier.requiredSize(360.dp, 240.dp))
                    }
                }
            }
            }
        }
    }

    private fun point(letter: Char): Offset {
        val single = "qwerty-key:$letter"
        val tag = if (runCatching { rule.onNodeWithTag(single, true).fetchSemanticsNode() }.isSuccess) single
            else "qwerty-key:" + listOf("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "zx", "cv", "bn").first { letter in it }
        val bounds = rule.onNodeWithTag(tag, true).fetchSemanticsNode().boundsInRoot
        val pair = tag.substringAfter(':')
        return if (pair.length == 2) Offset(bounds.left + bounds.width * (pair.indexOf(letter) * 2 + 1) / 4f, bounds.center.y)
            else bounds.center
    }

    private fun touches(gap: Long, block: TouchInjectionScope.(step: () -> Unit) -> Unit) {
        rule.onRoot().performTouchInput { block { advanceEventTime(gap) } }
        rule.waitForIdle()
    }

    /** 一种打法：w e 左拇指，n 右拇指，d 左拇指，u 右拇指。[overlap] 决定 n/d、d/u 怎么交叠。 */
    private enum class Pattern { SEPARATE, OVERLAP, NESTED, NESTED_N_DRIFTS_UP, NESTED_N_DRIFTS_SIDE, OVERLAP_D_SLIDES, OVERLAP_D_DRIFTS_DOWN }

    private fun typeWendu(pattern: Pattern, gap: Long) {
        val w = point('w'); val e = point('e'); val n = point('n'); val d = point('d'); val u = point('u')
        val drift = touchSlop + 4f
        touches(gap) { step ->
            down(0, w); step(); up(0); step()
            down(0, e); step(); up(0); step()
            when (pattern) {
                Pattern.SEPARATE -> { down(1, n); step(); up(1); step(); down(0, d); step(); up(0); step() }
                Pattern.OVERLAP -> { down(1, n); step(); down(0, d); step(); up(1); step(); up(0); step() }
                Pattern.NESTED -> { down(1, n); step(); down(0, d); step(); up(0); step(); up(1); step() }
                Pattern.NESTED_N_DRIFTS_UP -> { down(1, n); step(); moveTo(1, n + Offset(0f, -drift)); step()
                    down(0, d); step(); up(0); step(); up(1); step() }
                Pattern.NESTED_N_DRIFTS_SIDE -> { down(1, n); step(); moveTo(1, n + Offset(drift, 0f)); step()
                    down(0, d); step(); up(0); step(); up(1); step() }
                Pattern.OVERLAP_D_SLIDES -> { down(1, n); step(); down(0, d); step(); up(1); step()
                    moveTo(0, d + Offset(drift, 0f)); step(); up(0); step() }
                Pattern.OVERLAP_D_DRIFTS_DOWN -> { down(1, n); step(); down(0, d); step(); up(1); step()
                    moveTo(0, d + Offset(0f, drift)); step(); up(0); step() }
            }
            down(1, u); step(); up(1)
        }
    }

    private fun runAll(schema: String, prefs: KeyboardInputPreferences, label: String): List<String> {
        show(schema, prefs)
        val bad = ArrayList<String>()
        for (gap in listOf(15L, 30L, 60L)) for (p in Pattern.entries) {
            typed.clear()
            typeWendu(p, gap)
            if (typed.toString() != "wendu") bad += "$label $p ${gap}ms -> $typed"
            rule.mainClock.advanceTimeBy(1000)
        }
        return bad
    }

    /** 键盘上真正用的那一份（KeyboardView 一样换算）：「没有动作的方向滑出键」这些只在这一份里开着。 */
    private fun board(edit: (KeyboardInputPreferences) -> KeyboardInputPreferences = { it }) =
        edit(KeyboardInputPreferences().withLegacyFromSlides()).forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS)

    private val defaults = board()
    private val cursorOn = board { it.withKeySlide(SlideKeyboard.CHINESE_LETTERS, KeySlide.CURSOR) }
    private val glideOn = board { it.withKeySlide(SlideKeyboard.CHINESE_LETTERS, KeySlide.GLIDE) }
    private val longOnly = board { it.withCornerMode(SlideKeyboard.CHINESE_LETTERS, CornerMode.LONG_ONLY) }
    private val cornersOff = board { it.toggleKeySlideCard(SlideKeyboard.CHINESE_LETTERS, KeySlide.CORNER) }

    @Test fun wenduDefault26() = assertEquals("", runAll("rime_ice", defaults, "26").joinToString("\n"))
    @Test fun wenduCursor26() = assertEquals("", runAll("rime_ice", cursorOn, "26+光标").joinToString("\n"))
    @Test fun wenduGlide26() = assertEquals("", runAll("rime_ice", glideOn, "26+滑行").joinToString("\n"))
    @Test fun wenduLongOnly26() = assertEquals("", runAll("rime_ice", longOnly, "26+仅长按").joinToString("\n"))
    @Test fun wenduCornersOff26() = assertEquals("", runAll("rime_ice", cornersOff, "26+角标关").joinToString("\n"))

    /** #1203：打 dian 时手指落在 i 的下半、往 a 走时擦出 i 的下沿（不到半个键），出的还是 i。 */
    @Test fun driftOffTheEdgeStillTypesThePressedKey() {
        val bad = ArrayList<String>()
        for ((label, prefs) in listOf("26" to defaults, "26+光标" to cursorOn, "26+仅长按" to longOnly, "26+角标关" to cornersOff)) {
            show("rime_ice", prefs)
            val i = point('i'); val o = point('o'); val j = point('j')
            val row = j.y - i.y
            // 按在键中间偏下一点，往左下擦出下沿：竖着只走了半个键高左右，横着更少。
            for ((word, first) in listOf("i" to i, "o" to o)) {
                typed.clear()
                touches(30L) { step -> down(0, first + Offset(0f, row * 0.1f)); step(); moveTo(0, first + Offset(-row * 0.1f, row * 0.58f)); step(); up(0) }
                if (typed.toString() != word) bad += "$label $word -> $typed"
                rule.mainClock.advanceTimeBy(1000)
            }
        }
        assertEquals("", bad.joinToString("\n"))
    }

    /** 真的从 i 滑到下面的 j（一整个键）松手：没有动作的那一边照旧按 j（12-18「无」不吞按键）。 */
    @Test fun deliberateSlideToTheKeyBelowStillTypesIt() {
        val bad = ArrayList<String>()
        for ((label, prefs) in listOf("26+仅长按" to longOnly, "26+角标关" to cornersOff)) {
            show("rime_ice", prefs)
            val i = point('i'); val j = point('j')
            typed.clear()
            touches(30L) { step -> down(0, i); step(); moveTo(0, (i + j) / 2f); step(); moveTo(0, j); step(); up(0) }
            if (typed.toString() != "j") bad += "$label -> $typed"
            rule.mainClock.advanceTimeBy(1000)
        }
        assertEquals("", bad.joinToString("\n"))
    }

    /** 两只拇指同时在滑出各自的键：各按各手指下的键，先抬的不按后挪那根手指下的键。 */
    @Test fun twoFingersSlidingAtOnceEachTypeTheirOwnKey() {
        show("rime_ice", cornersOff)
        val e = point('e'); val d = point('d'); val i = point('i'); val k = point('k')
        touches(30L) { step ->
            down(0, e); step(); down(1, i); step()
            moveTo(0, (e + d) / 2f); step(); moveTo(1, (i + k) / 2f); step()
            moveTo(0, d); step(); moveTo(1, k); step()
            up(0); step(); up(1)
        }
        assertEquals("dk", typed.toString())
    }
}
