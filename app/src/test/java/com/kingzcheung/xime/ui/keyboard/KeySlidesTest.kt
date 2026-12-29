package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.LayoutKeyProbe
import com.kingzcheung.xime.settings.LayoutKind
import com.kingzcheung.xime.settings.LayoutTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 键上滑动按键盘选，不冲突的能同时开（他 12-17「把所有排列组合、所有冲突都列出来，不冲突的都可以自由选择」；
 * 12-13「不同语言、不同键盘被一起锁住是 bug」）。
 * 守的是：冲突表和 README key-slide-coexist-1217 第五节一字不差；键盘上同时开着的几样各占各的手势；改一个键盘不动别的键盘；
 * 升级后每个键盘和 1.16.11 实际手感一样（1.16.12 被挪去长按的角标还回来）；只改旧开关的地方也换算得对。
 */
class KeySlidesTest {
    private val probe = object : LayoutKeyProbe {
        override fun tapsLowercaseLetters(layoutId: String) = layoutId.startsWith("custom")
        override fun hasMergedKeys(layoutId: String) = layoutId.startsWith("custom")
    }
    private fun traits(layout: InputLayout) = LayoutTraits.of(layout, probe)
    private val qwerty = traits(InputLayout.QWERTY)
    private val t9 = traits(InputLayout.T9)
    private val k14 = traits(InputLayout.MERGED14)
    private val custom18 = traits(InputLayout("custom_pinyin_x", "自建十八键", LayoutKind.MERGED))
    private val flags = LegacySlideFlags(false, false, false, false, true, false, false, false)
    private val C = KeySlide.CORNER; private val L = KeySlide.KEY_LETTERS; private val G = KeySlide.GLIDE
    private val S = KeySlide.STROKE; private val H = KeySlide.HANDWRITING; private val U = KeySlide.CURSOR

    @Test fun keyboardIsDecidedByWhatIsOnTheKeysNotByName() {
        assertEquals(SlideKeyboard.CHINESE_LETTERS, SlideKeyboard.of(InputLanguage.CHINESE, false, true, qwerty))
        assertEquals(SlideKeyboard.MERGED, SlideKeyboard.of(InputLanguage.CHINESE, false, true, k14))
        assertEquals(SlideKeyboard.MERGED, SlideKeyboard.of(InputLanguage.CHINESE, false, true, custom18))
        assertEquals(SlideKeyboard.T9, SlideKeyboard.of(InputLanguage.CHINESE, false, true, t9))
        // 中文键盘切到英文（ascii）、英文语言：英文键盘那一行，和中文那一行互不相干。
        assertEquals(SlideKeyboard.OTHER_LETTERS, SlideKeyboard.of(InputLanguage.CHINESE, true, true, qwerty))
        assertEquals(SlideKeyboard.OTHER_LETTERS, SlideKeyboard.of(InputLanguage.ENGLISH, false, true, qwerty))
        // 假名九键、注音、笔画、手写、数字和符号页：没有这个选择（GitHub 999 假名九键被笔画滑动占走）。
        assertNull(SlideKeyboard.of(InputLanguage.JAPANESE, false, true, traits(InputLayout.KANA)))
        assertNull(SlideKeyboard.of(InputLanguage.CHINESE, false, true, traits(InputLayout.ZHUYIN)))
        assertNull(SlideKeyboard.of(InputLanguage.CHINESE, false, true, traits(InputLayout.STROKE)))
        assertNull(SlideKeyboard.of(InputLanguage.CHINESE, false, false, qwerty))
    }

    /**
     * 12-18 他批的规格：「输入角标」和哪样都不冲突（上下滑被占着时角标临时只长按）；其余只有光标+笔画、笔画+手写能同时开。
     */
    @Test fun conflictTableIsTheOneHeApproved() {
        val ok = setOf(setOf(U, S), setOf(S, H))
        for (kb in SlideKeyboard.entries) for (a in kb.features) for (b in kb.features) if (a != b) {
            val expected = a == C || b == C || setOf(a, b) in ok
            assertEquals("$kb $a+$b", expected, kb.compatible(a, b))
        }
        assertTrue(SlideKeyboard.T9.compatible(C, L))
        assertTrue(SlideKeyboard.CHINESE_LETTERS.compatible(C, G))
        assertFalse(SlideKeyboard.CHINESE_LETTERS.compatible(G, U))
    }

    /** 每类键盘能选的组合数（含全关）：别的几样合法的组合 × 输入角标开/关。26 键 14、合并键 16（已支持合并键滑行）、九键 12、英文 6。 */
    @Test fun everyKeyboardOffersExactlyTheListedCombinations() {
        fun combos(kb: SlideKeyboard): List<Set<KeySlide>> {
            val f = kb.features
            return (0 until (1 shl f.size)).map { mask -> f.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet() }
                .filter { kb.legal(it) }
        }
        assertEquals(14, combos(SlideKeyboard.CHINESE_LETTERS).size)
        assertEquals(16, combos(SlideKeyboard.MERGED).size)
        assertEquals(12, combos(SlideKeyboard.T9).size)
        assertEquals(6, combos(SlideKeyboard.OTHER_LETTERS).size)
        assertTrue(setOf(C, U, S) in combos(SlideKeyboard.CHINESE_LETTERS))
        assertTrue(setOf(S, H) in combos(SlideKeyboard.MERGED))
        assertFalse(combos(SlideKeyboard.CHINESE_LETTERS).any { G in it && (it - C).size > 1 })
    }

    @Test fun turningOneOnTurnsOffOnlyWhatClashes() {
        var s = KeySlides()
        s = s.with(SlideKeyboard.CHINESE_LETTERS, U)
        assertEquals(setOf(C, U), s.chineseLetters)
        s = s.with(SlideKeyboard.CHINESE_LETTERS, S)
        assertEquals(setOf(C, U, S), s.chineseLetters)
        // 手写和光标冲突，和笔画、角标不冲突。
        s = s.with(SlideKeyboard.CHINESE_LETTERS, H)
        assertEquals(setOf(C, S, H), s.chineseLetters)
        // 滑行和角标以外的都冲突。
        assertEquals(setOf(C, G), s.with(SlideKeyboard.CHINESE_LETTERS, G).chineseLetters)
        // 「关」全关；点开着的开关是关掉它。
        assertEquals(emptySet<KeySlide>(), s.with(SlideKeyboard.CHINESE_LETTERS, KeySlide.OFF).chineseLetters)
        assertEquals(setOf(C, H), s.toggle(SlideKeyboard.CHINESE_LETTERS, S).chineseLetters)
        assertEquals(setOf(S, H), s.toggle(SlideKeyboard.CHINESE_LETTERS, C).chineseLetters)
        // 这个键盘没有的不收；不合法的整组不收。
        assertEquals(s, s.with(SlideKeyboard.OTHER_LETTERS, S))
        assertEquals(s, s.set(SlideKeyboard.CHINESE_LETTERS, setOf(G, U)))
        // 合并键：光标和选字母冲突，和角标不冲突。
        assertEquals(setOf(C, U), KeySlides().with(SlideKeyboard.MERGED, U).merged)
    }

    @Test fun keyboardRunsEveryChosenSlideOnItsOwnGesture() {
        val prefs = KeyboardInputPreferences(keySlides = KeySlides(chineseLetters = setOf(C, U, S))).withLegacyFromSlides()
        val view = prefs.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS)
        // 上下滑归角标（不挪去长按）、左右横扫归光标、打拼音时归笔画（KeyButton 那时才读 LocalStrokeAssistSlideActive）。
        assertFalse(view.cornersOnLongPress)
        assertEquals(CursorGestureMode.KEYBOARD, view.cursorGesture)
        assertTrue(view.strokeAssistSlide)
        assertFalse(view.chineseGlideTyping || view.keyboardHandwriting)
        // 别的键盘不受影响：英文键盘照旧只有角标。
        val english = prefs.forSlideKeyboard(SlideKeyboard.OTHER_LETTERS)
        assertFalse(english.cornersOnLongPress || english.strokeAssistSlide || english.cursorGesture == CursorGestureMode.KEYBOARD)
        // 角标 + 笔画 + 手写：都开；上下滑被手写占着，角标临时只长按（存着的方式不改）。
        val inkPrefs = KeyboardInputPreferences(keySlides = KeySlides(chineseLetters = setOf(C, S, H))).withLegacyFromSlides()
        val ink = inkPrefs.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS)
        assertTrue(ink.strokeAssistSlide && ink.keyboardHandwriting && ink.cornerSymbolInput)
        assertEquals(CornerMode.LONG_ONLY, inkPrefs.effectiveCornerMode(SlideKeyboard.CHINESE_LETTERS))
        assertEquals(CornerMode.SWIPE, inkPrefs.cornerModes.chineseLetters)
        // 不开输入角标：这个键盘一个角标都没有。
        val noCorner = KeyboardInputPreferences(keySlides = KeySlides(chineseLetters = setOf(S, H))).withLegacyFromSlides()
            .forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS)
        assertFalse(noCorner.cornerSymbolInput || noCorner.cornersOnLongPress)
        val none = prefs.forSlideKeyboard(null)
        assertFalse(none.strokeAssistSlide || none.chineseGlideTyping || none.keyboardHandwriting || none.t9FlickLetters)
        assertFalse(none.cornersOnLongPress)
        // #1198：笔画、注音、数字页、符号页没有自己的开关，别的键盘开了移光标就能滑；假名九键左右滑是打字，不给。
        assertEquals(CursorGestureMode.KEYBOARD, prefs.forSlideKeyboard(null, pageCursor = true).cursorGesture)
        assertTrue(none.cursorGesture != CursorGestureMode.KEYBOARD)
        val noCursor = KeyboardInputPreferences(keySlides = KeySlides(chineseLetters = setOf(C, S))).withLegacyFromSlides()
        assertTrue(noCursor.forSlideKeyboard(null, pageCursor = true).cursorGesture != CursorGestureMode.KEYBOARD)
    }

    @Test fun mergedKeyLettersKeepCornersOnSwipe() {
        val view = KeyboardInputPreferences().forSlideKeyboard(SlideKeyboard.MERGED)
        assertTrue(view.fourteenLetterSwipe)
        assertFalse(view.cornersOnLongPress)
        // 只留选字母、关掉输入角标：没有角标（滑动、长按都不出）。
        val lettersOnly = KeyboardInputPreferences(keySlides = KeySlides(merged = setOf(L))).forSlideKeyboard(SlideKeyboard.MERGED)
        assertTrue(lettersOnly.fourteenLetterSwipe)
        assertFalse(lettersOnly.cornerSymbolInput || lettersOnly.cornersOnLongPress)
        // 选字母 + 角标「仅长按」：左右选字母，角标长按出。
        val longOnly = KeyboardInputPreferences().withCornerMode(SlideKeyboard.MERGED, CornerMode.LONG_ONLY).forSlideKeyboard(SlideKeyboard.MERGED)
        assertTrue(longOnly.fourteenLetterSwipe && longOnly.cornersOnLongPress)
    }

    @Test fun choosingOnOneKeyboardLeavesTheOthersAlone() {
        val before = KeyboardInputPreferences(keySlides = KeySlides(otherLetters = setOf(G))).withLegacyFromSlides()
        val after = before.withKeySlide(SlideKeyboard.T9, S)
        assertEquals(setOf(G), after.keySlides.otherLetters)
        assertEquals(setOf(C), after.keySlides.chineseLetters)
        assertEquals(setOf(C, L), after.keySlides.merged)
        assertEquals(setOf(C, S), after.keySlides.t9)
        // 英文滑行开着，中文 26 键的角标照样是滑动（12-13 前被英文滑行整个锁成长按）。
        assertFalse(after.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).cornersOnLongPress)
        // 这个键盘没有的选项不收。
        assertEquals(after, after.withKeySlide(SlideKeyboard.OTHER_LETTERS, S))
    }

    @Test fun upgradeKeepsWhatEachKeyboardDidIn11611() {
        assertEquals(KeySlides(), KeySlides.migrate(flags, cornerOn = true))
        // 14 键默认左右选字母开着，笔画辅助在 14 键上 1.16.11 从来没生效（GitHub 1044）：升级后 14 键仍是选字母 + 角标。
        val stroke = KeySlides.migrate(flags.copy(stroke = true), cornerOn = true)
        assertEquals(setOf(C, L), stroke.merged)
        // 1.16.11 笔画只在打拼音时接手，平时上下滑照样出角标。
        assertEquals(setOf(C, S), stroke.chineseLetters)
        assertEquals(setOf(C, S), stroke.t9)
        assertEquals(setOf(C), stroke.otherLetters)
        // 九键拂动开着时九键的笔画滑动被拂动吃掉了：升级后九键仍是拂动。
        assertEquals(setOf(L), KeySlides.migrate(flags.copy(stroke = true, t9Flick = true), true).t9)
        // 整个键盘移光标 1.16.11 压过滑行、手写、拂动、选字母、笔画，但角标照样上下滑（群友 12-17：原来能共存）。
        val cursor = KeySlides.migrate(flags.copy(cursor = true, englishGlide = true, stroke = true), true)
        assertTrue(SlideKeyboard.entries.all { cursor[it] == setOf(C, U) })
        // 英文滑行只管英文键盘。
        assertEquals(KeySlides(otherLetters = setOf(G)), KeySlides.migrate(flags.copy(englishGlide = true), true))
        // 手写和笔画 1.16.11 能一起开（手写只在没打拼音时起笔）。
        assertEquals(setOf(H, S), KeySlides.migrate(flags.copy(handwriting = true, stroke = true), true).chineseLetters)
        assertEquals(emptySet<KeySlide>(), KeySlides.migrate(flags.copy(mergedLetters = false), cornerOn = false).merged)
    }

    /** 1.16.12 的单选：被挪去长按的角标还回来（光标、笔画），合并键选字母带角标；其余原样。 */
    @Test fun upgradeFrom11612GivesCornersBack() {
        for (kb in SlideKeyboard.entries) {
            if (U in kb.features) assertEquals(setOf(C, U), KeySlides.upgradeSingle(kb, U, cornerOn = true))
            if (S in kb.features) assertEquals(setOf(C, S), KeySlides.upgradeSingle(kb, S, cornerOn = true))
            assertEquals(setOf(U), KeySlides.upgradeSingle(kb, U, cornerOn = false))
            assertEquals(setOf(G), KeySlides.upgradeSingle(kb, G, cornerOn = true))
            assertEquals(emptySet<KeySlide>(), KeySlides.upgradeSingle(kb, KeySlide.OFF, cornerOn = true))
        }
        assertEquals(setOf(C, L), KeySlides.upgradeSingle(SlideKeyboard.MERGED, L, cornerOn = true))
        assertEquals(setOf(L), KeySlides.upgradeSingle(SlideKeyboard.T9, L, cornerOn = true))
        assertEquals(setOf(H), KeySlides.upgradeSingle(SlideKeyboard.CHINESE_LETTERS, H, cornerOn = true))
    }

    @Test fun storedTextRoundTrips() {
        for (kb in SlideKeyboard.entries) {
            val f = kb.features
            for (mask in 0 until (1 shl f.size)) {
                val set = f.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
                assertEquals(set, decodeSlideSet(set.encode()))
            }
        }
        // 只开一样时和 1.16.12 写的一样；全关写 OFF。
        assertEquals("CURSOR", setOf(U).encode())
        assertEquals("OFF", emptySet<KeySlide>().encode())
        assertEquals("CORNER+CURSOR", setOf(U, C).encode())
        assertNull(decodeSlideSet("CORNER+NOPE"))
        assertNull(decodeSlideSet(null))
    }

    @Test fun oldSwitchWrittenElsewhereIsFoldedBack() {
        val stored = KeySlides(chineseLetters = setOf(H), merged = setOf(H))
        val written = stored.legacy()
        // 只把中文滑行写成开（旧版本、旧备份）：只有中文字母键盘换成滑行，合并键的手写不动。
        val glide = KeySlides.reconcile(stored, written.copy(chineseGlide = true), cornerOn = true)
        assertEquals(setOf(G), glide.chineseLetters)
        assertEquals(setOf(H), glide.merged)
        // 关掉键盘手写：用它的键盘一样不剩，回到角标（合并键是角标 + 选字母）。
        val off = KeySlides.reconcile(stored, written.copy(handwriting = false), cornerOn = true)
        assertEquals(setOf(C), off.chineseLetters)
        assertEquals(setOf(C, L), off.merged)
        // 关掉光标：角标留着。
        val both = KeySlides(chineseLetters = setOf(C, U))
        assertEquals(setOf(C), KeySlides.reconcile(both, both.legacy().copy(cursor = false), true).chineseLetters)
        assertEquals(stored, KeySlides.reconcile(stored, written, true))
    }

    @Test fun legacySwitchesFollowTheChoicesAndSettle() {
        val prefs = KeyboardInputPreferences(keySlides = KeySlides(t9 = setOf(L), merged = setOf(C, S)))
            .withLegacyFromSlides()
        assertTrue(prefs.t9FlickLetters)
        assertTrue(prefs.strokeAssistSlide)
        assertFalse(prefs.fourteenLetterSwipe)
        assertEquals(prefs, prefs.withLegacyFromSlides())
        assertEquals(prefs.keySlides, KeySlides.reconcile(prefs.keySlides, prefs.legacySlideFlags, prefs.cornerSymbolInput))
    }

    @Test fun spaceHoldCursorSurvivesAKeyboardChoosingCursor() {
        val space = KeyboardInputPreferences(spaceHold = SpaceHoldAction.CURSOR, cursorGesture = CursorGestureMode.SPACE)
        val t9Cursor = space.withKeySlide(SlideKeyboard.T9, U)
        assertEquals(CursorGestureMode.KEYBOARD, t9Cursor.cursorGesture)
        // 别的键盘照旧长按空格移光标。
        assertEquals(CursorGestureMode.SPACE, t9Cursor.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).cursorGesture)
        assertEquals(CursorGestureMode.KEYBOARD, t9Cursor.forSlideKeyboard(SlideKeyboard.T9).cursorGesture)
        // 九键不再移光标：回到长按空格移光标。
        assertEquals(CursorGestureMode.SPACE, t9Cursor.toggleKeySlide(SlideKeyboard.T9, U, false).cursorGesture)
    }

    @Test fun singleSwitchTogglesOnlyItsKeyboard() {
        val base = KeyboardInputPreferences(keySlides = KeySlides(merged = setOf(H))).withLegacyFromSlides()
        val on = base.toggleKeySlide(SlideKeyboard.MERGED, S, true)
        assertEquals(setOf(H, S), on.keySlides.merged)
        assertEquals(setOf(C), on.keySlides.chineseLetters)
        // 关：拿掉它；一样不剩就是都关（12-18 起不再自动补回角标）；没开着就不动。
        assertEquals(setOf(H), on.toggleKeySlide(SlideKeyboard.MERGED, S, false).keySlides.merged)
        assertEquals(emptySet<KeySlide>(), base.toggleKeySlide(SlideKeyboard.MERGED, H, false).keySlides.merged)
        assertEquals(on, on.toggleKeySlide(SlideKeyboard.T9, G, false))
        assertEquals(setOf(C), base.withKeySlide(SlideKeyboard.T9, G).toggleKeySlide(SlideKeyboard.T9, G, false).keySlides.t9)
    }

    /**
     * 「上下滑输入符号」关着的老用户升级：各键盘迁成「关」，键盘上那一份不能把角标改成长按，否则打字键算作滑动被接管，
     * 「滑到哪个键就按哪个键」（他 11-14）和字母上自设的上下滑动作都没了（KeyButton 的 slideTaps / nonCornerSlide）。
     * 这里守的是 slideTaps 读的偏好那几项：没有角标滑动、不是长按角标、没有别的滑动、整个键盘不移光标。
     */
    @Test fun upgradeWithCornersOffKeepsSlideToAnotherKey() {
        val legacy = flags.copy(mergedLetters = false)
        val prefs = KeyboardInputPreferences(cornerSymbolInput = false,
            keySlides = KeySlides.migrate(legacy, cornerOn = false)).withLegacyFromSlides()
        for (kb in SlideKeyboard.entries) {
            assertEquals("$kb 迁成关", emptySet<KeySlide>(), prefs.keySlides[kb])
            val view = prefs.forSlideKeyboard(kb)
            assertFalse("$kb 不能把角标改成长按", view.cornersOnLongPress)
            assertFalse("$kb 没有角标滑动", view.cornerSwipeActive)
            assertFalse(view.glideTyping || view.chineseGlideTyping || view.t9GlideTyping || view.t9FlickLetters ||
                view.fourteenLetterSwipe || view.strokeAssistSlide || view.keyboardHandwriting)
            assertTrue(view.cursorGesture != CursorGestureMode.KEYBOARD)
        }
        // 总开关开着、只有九键选了「关」：迁成输入角标开 + 仅长按，长按照旧弹角标。
        val cornersOn = KeyboardInputPreferences(keySlides = KeySlides(t9 = emptySet())).migrateCornerModes(setsStored = true)
        assertEquals(CornerMode.LONG_ONLY, cornersOn.cornerModes.t9)
        assertTrue(cornersOn.forSlideKeyboard(SlideKeyboard.T9).cornersOnLongPress)
    }
}
