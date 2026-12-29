package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.SettingsPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 12-18 角标改成每个键盘「输入角标」+ [CornerMode]：旧版本存的设置换算一次，手感不变（他批的迁移表）。
 * 每种旧存法一条，另有一条守「只换算一次」、一条守「仅长按保留气泡」（他 12-18 选「保留气泡」）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class CornerModeMigrationTest {
    private val C = KeySlide.CORNER; private val L = KeySlide.KEY_LETTERS; private val G = KeySlide.GLIDE
    private val U = KeySlide.CURSOR; private val S = KeySlide.STROKE

    private fun old(slides: KeySlides = KeySlides(), master: Boolean = true, mode: SymbolInputMode = SymbolInputMode.SWIPE_UP,
        bubble: Boolean = false) = KeyboardInputPreferences(keySlides = slides, cornerSymbolInput = master,
            symbolInputMode = mode, letterLongPressMenu = bubble)

    private val defaults = KeySlides(setOf(C), setOf(C, L), setOf(C), setOf(C))

    @Test fun `old master switch off turns corners off on all four keyboards`() {
        val m = old(defaults, master = false).migrateCornerModes(setsStored = true)
        for (kb in SlideKeyboard.entries) {
            assertFalse("$kb", C in m.keySlides[kb])
            val view = m.forSlideKeyboard(kb)
            assertFalse("$kb 键上不画、不出角标", view.cornerSymbolInput)
        }
        assertEquals(setOf(L), m.keySlides[SlideKeyboard.MERGED])
        // 没有「键上手势」的页（数字、笔画键盘……）照原来的总开关。
        assertFalse(m.forSlideKeyboard(null).cornerSymbolInput)
    }

    @Test fun `old master off with bubble keeps the letter bubble`() {
        val m = old(defaults, master = false, bubble = true).migrateCornerModes(setsStored = true)
        for (kb in SlideKeyboard.entries) assertTrue("$kb", m.forSlideKeyboard(kb).letterLongPressMenu)
    }

    @Test fun `a single keyboard set to off becomes corners on with long press only`() {
        val slides = defaults.set(SlideKeyboard.CHINESE_LETTERS, emptySet())
        val m = old(slides).migrateCornerModes(setsStored = true)
        assertEquals(setOf(C), m.keySlides[SlideKeyboard.CHINESE_LETTERS])
        assertEquals(CornerMode.LONG_ONLY, m.cornerModes[SlideKeyboard.CHINESE_LETTERS])
        val view = m.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS)
        assertTrue(view.cornersOnLongPress)
        assertFalse(view.cornerSwipeActive)
        // 别的键盘照原来的滑动。
        assertEquals(CornerMode.SWIPE, m.cornerModes[SlideKeyboard.T9])
        assertFalse(m.forSlideKeyboard(SlideKeyboard.T9).cornersOnLongPress)
    }

    @Test fun `cursor or stroke only keyboards become long press only too`() {
        val slides = KeySlides(setOf(U), setOf(L), setOf(S), setOf(C))
        val m = old(slides).migrateCornerModes(setsStored = true)
        assertEquals(setOf(C, U), m.keySlides[SlideKeyboard.CHINESE_LETTERS])
        assertEquals(setOf(C, L), m.keySlides[SlideKeyboard.MERGED])
        assertEquals(setOf(C, S), m.keySlides[SlideKeyboard.T9])
        for (kb in listOf(SlideKeyboard.CHINESE_LETTERS, SlideKeyboard.MERGED, SlideKeyboard.T9))
            assertEquals("$kb", CornerMode.LONG_ONLY, m.cornerModes[kb])
        assertEquals(CornerMode.SWIPE, m.cornerModes[SlideKeyboard.OTHER_LETTERS])
    }

    @Test fun `off plus old bubble keeps the bubble on long press only (he chose keep bubble)`() {
        val slides = defaults.set(SlideKeyboard.CHINESE_LETTERS, emptySet())
        val m = old(slides, bubble = true).migrateCornerModes(setsStored = true)
        assertEquals(CornerMode.LONG_ONLY, m.cornerModes[SlideKeyboard.CHINESE_LETTERS])
        assertTrue(m.longOnlyBubble)
        val view = m.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS)
        assertTrue(view.cornersOnLongPress)
        assertTrue("长按照旧带字母气泡", view.letterLongPressMenu)
        // 新用户选「仅长按」不带气泡。
        val fresh = KeyboardInputPreferences().withCornerMode(SlideKeyboard.CHINESE_LETTERS, CornerMode.LONG_ONLY)
        assertFalse(fresh.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).letterLongPressMenu)
    }

    @Test fun `old global long press becomes swipe plus long press on all four keyboards`() {
        val m = old(defaults, mode = SymbolInputMode.LONG_PRESS).migrateCornerModes(setsStored = false)
        for (kb in SlideKeyboard.entries) {
            assertEquals("$kb", CornerMode.SWIPE_LONG, m.cornerModes[kb])
            assertTrue("$kb", C in m.keySlides[kb])
            assertEquals("$kb", SymbolInputMode.LONG_PRESS, m.forSlideKeyboard(kb).symbolInputMode)
        }
    }

    @Test fun `1_16_13 long press written into the corner cards converts back`() {
        // 1.16.13 选「长按」时四个键盘都去掉了角标（有多选存法）。
        val stripped = KeySlides(emptySet(), setOf(L), emptySet(), setOf(G))
        val m = old(stripped, mode = SymbolInputMode.LONG_PRESS).migrateCornerModes(setsStored = true)
        for (kb in SlideKeyboard.entries) {
            assertTrue("$kb", C in m.keySlides[kb])
            assertEquals("$kb", CornerMode.SWIPE_LONG, m.cornerModes[kb])
        }
        assertEquals(SymbolInputMode.LONG_PRESS, m.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).symbolInputMode)
        assertEquals(setOf(C, G), m.keySlides[SlideKeyboard.OTHER_LETTERS])
    }

    @Test fun `old bubble or swipe choice is copied to all four keyboards`() {
        val bubble = old(defaults, bubble = true).migrateCornerModes(setsStored = true)
        for (kb in SlideKeyboard.entries) assertEquals("$kb", CornerMode.SWIPE_BUBBLE, bubble.cornerModes[kb])
        val swipe = old(defaults).migrateCornerModes(setsStored = true)
        for (kb in SlideKeyboard.entries) assertEquals("$kb", CornerMode.SWIPE, swipe.cornerModes[kb])
    }

    @Test fun `keyboards whose swipes were taken keep bubble plus corners on long press`() {
        // 原来开滑行的键盘没勾角标、长按弹气泡＋角标：加上输入角标，被占着时临时按「仅长按」走，手感同原来。
        val slides = defaults.set(SlideKeyboard.CHINESE_LETTERS, setOf(G)).set(SlideKeyboard.T9, setOf(L))
        val m = old(slides).migrateCornerModes(setsStored = true)
        assertEquals(setOf(C, G), m.keySlides[SlideKeyboard.CHINESE_LETTERS])
        assertEquals(setOf(C, L), m.keySlides[SlideKeyboard.T9])
        assertEquals(CornerMode.SWIPE, m.cornerModes[SlideKeyboard.CHINESE_LETTERS])
        assertEquals(CornerMode.LONG_ONLY, m.effectiveCornerMode(SlideKeyboard.CHINESE_LETTERS))
        // 关掉滑行就回到存着的「滑动输入」。
        val off = m.toggleKeySlide(SlideKeyboard.CHINESE_LETTERS, G, false)
        assertEquals(CornerMode.SWIPE, off.effectiveCornerMode(SlideKeyboard.CHINESE_LETTERS))
        assertTrue(off.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).cornerSwipeActive)
    }

    @Test fun `delete key keeps its old direction when it stops following the corner direction`() {
        for (reverse in listOf(false, true)) for (deleteAlone in listOf(false, true)) {
            val before = KeyboardInputPreferences(reverseSymbolSwipe = reverse, reverseDeleteSwipe = deleteAlone)
            val oldDirection = reverse != deleteAlone
            val m = before.migrateCornerModes(setsStored = true)
            assertEquals("反转$reverse 删除键单独反向$deleteAlone", oldDirection, m.deleteSwipeReversed)
            assertEquals(reverse, m.reverseSymbolSwipe)
            // 迁移后改角标方向不再带着删除键走。
            assertEquals(oldDirection, m.copy(reverseSymbolSwipe = !reverse).deleteSwipeReversed)
        }
    }

    @Test fun `migration runs only once`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = SettingsPreferences.getPrefsPublic(app)
        prefs.edit().clear()
            .putBoolean(KeySlides.SETS_KEY, true)
            .putString(SlideKeyboard.CHINESE_LETTERS.prefKey, "OFF")
            .putString(SlideKeyboard.MERGED.prefKey, "CORNER+KEY_LETTERS")
            .putString(SlideKeyboard.T9.prefKey, "CORNER")
            .putString(SlideKeyboard.OTHER_LETTERS.prefKey, "CORNER")
            .putBoolean(KeyboardInputPreferences.CORNER_SYMBOL_INPUT_KEY, true)
            .putBoolean("reverse_symbol_swipe", false)
            .commit()
        val first = KeyboardInputPreferences.read(app)
        assertEquals(setOf(C), first.keySlides[SlideKeyboard.CHINESE_LETTERS])
        assertEquals(CornerMode.LONG_ONLY, first.cornerModes[SlideKeyboard.CHINESE_LETTERS])
        first.save(app)
        assertTrue(prefs.getBoolean(CornerModes.MIGRATED_KEY, false))
        // 迁移后用户把中文 26 键的输入角标关掉：再读不能又被当成旧版本换算回「开、仅长按」。
        first.toggleKeySlide(SlideKeyboard.CHINESE_LETTERS, C, false).save(app)
        val second = KeyboardInputPreferences.read(app)
        assertEquals(emptySet<KeySlide>(), second.keySlides[SlideKeyboard.CHINESE_LETTERS])
        assertEquals(CornerMode.LONG_ONLY, second.cornerModes[SlideKeyboard.CHINESE_LETTERS])
        // 再存一次、再读一次，结果不变。
        second.save(app)
        assertEquals(second.keySlides, KeyboardInputPreferences.read(app).keySlides)
        assertEquals(second.cornerModes, KeyboardInputPreferences.read(app).cornerModes)
    }

    @Test fun `saving the keyboard view copy keeps the stored values`() {
        val stored = KeyboardInputPreferences(cornerSettings = CornerSettings(modes = CornerModes.all(CornerMode.SWIPE_LONG)), letterLongPressMenu = false)
        val view = stored.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).copy(slideView = true)
        assertEquals(SymbolInputMode.LONG_PRESS, view.symbolInputMode)
        val app = ApplicationProvider.getApplicationContext<Application>()
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        view.copy(keyTextScale = 1.2f).save(app)
        val back = KeyboardInputPreferences.read(app)
        assertEquals(CornerModes.all(CornerMode.SWIPE_LONG), back.cornerModes)
        assertEquals(SymbolInputMode.SWIPE_UP, back.symbolInputMode)
        assertEquals(1.2f, back.keyTextScale, 0f)
    }
}
