package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class SpaceLanguageFlashTest {
    @Before
    fun reset() = SpaceLanguageFlash.resetForTest()

    @Test
    fun `first keyboard show does not flash`() {
        SpaceLanguageFlash.observe("拼音", 0L)
        assertNull(SpaceLanguageFlash.current)
    }

    @Test
    fun `switching chinese to english flashes the new name then fades`() {
        SpaceLanguageFlash.observe("拼音", 0L)
        SpaceLanguageFlash.observe("英文", 1_000L)
        val flash = SpaceLanguageFlash.current
        assertEquals("英文", flash?.name)
        assertEquals(1f, SpaceLanguageFlash.alpha(flash, "英文", 1_000L), 0f)
        assertEquals(1f, SpaceLanguageFlash.alpha(flash, "英文", 1_000L + SpaceLanguageFlash.HOLD_MS - 1), 0f)
        assertEquals(0.5f, SpaceLanguageFlash.alpha(flash, "英文",
            1_000L + SpaceLanguageFlash.HOLD_MS + SpaceLanguageFlash.FADE_MS / 2), 0.01f)
        assertEquals(0f, SpaceLanguageFlash.alpha(flash, "英文",
            1_000L + SpaceLanguageFlash.HOLD_MS + SpaceLanguageFlash.FADE_MS), 0f)
    }

    @Test
    fun `reopening keyboard in the same language does not flash`() {
        SpaceLanguageFlash.observe("拼音", 0L)
        SpaceLanguageFlash.observe("拼音", 5_000L)
        assertNull(SpaceLanguageFlash.current)
    }

    @Test
    fun `number and symbol keyboards and split right half do not count as a language`() {
        SpaceLanguageFlash.observe("拼音", 0L)
        SpaceLanguageFlash.observe("空格", 100L)
        SpaceLanguageFlash.observe("", 200L)
        SpaceLanguageFlash.observe("拼音", 300L)
        assertNull(SpaceLanguageFlash.current)
    }

    @Test
    fun `a space key showing another name draws nothing`() {
        SpaceLanguageFlash.observe("拼音", 0L)
        SpaceLanguageFlash.observe("英文", 10L)
        assertEquals(0f, SpaceLanguageFlash.alpha(SpaceLanguageFlash.current, "拼音", 10L), 0f)
        assertEquals(0f, SpaceLanguageFlash.alpha(null, "英文", 10L), 0f)
    }

    @Test
    fun `only the fade switch decides whether the space bar keeps the name`() {
        // 他 12-13：默认「换布局后淡出」开，平时只留图标；关掉就一直写名字。
        // 12-17 他：「这个设置是不生效的」：以前「功能键不显示提示字」开着时这个开关拨了没反应，现在只看它自己。
        assertEquals(true, SpaceLanguageFlash.alwaysShowsName(spaceNameFade = false))
        assertEquals(false, SpaceLanguageFlash.alwaysShowsName(spaceNameFade = true))
    }

    @Test
    fun `switching between chinese layouts flashes the layout name for one to two seconds`() {
        SpaceLanguageFlash.observe("中文26键", 0L)
        SpaceLanguageFlash.observe("中文14键", 1_000L)
        val flash = SpaceLanguageFlash.current
        assertEquals("中文14键", flash?.name)
        val total = SpaceLanguageFlash.HOLD_MS + SpaceLanguageFlash.FADE_MS
        assertEquals(true, total in 1_000L..2_000L)
        assertEquals(1f, SpaceLanguageFlash.alpha(flash, "中文14键", 1_000L + SpaceLanguageFlash.HOLD_MS - 1), 0f)
        assertEquals(0f, SpaceLanguageFlash.alpha(flash, "中文14键", 1_000L + total), 0f)
    }

    @Test
    fun `switching back flashes again`() {
        SpaceLanguageFlash.observe("拼音", 0L)
        SpaceLanguageFlash.observe("英文", 10L)
        SpaceLanguageFlash.observe("拼音", 5_000L)
        assertEquals(SpaceLanguageFlash.Flash("拼音", 5_000L), SpaceLanguageFlash.current)
    }
}
