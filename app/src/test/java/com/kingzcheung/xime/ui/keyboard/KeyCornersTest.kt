package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.LayoutKeyProbe
import com.kingzcheung.xime.settings.LayoutKind
import com.kingzcheung.xime.settings.LayoutTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画出来的角标一定打得到（他 12-13：上下角标都画着就是告诉人两个都能输，开了滑行遇到过只能输上角标）。
 * 每个布局 × 这个键盘能选的每一种键上滑动 × 上/下角标有没有 × 「长按输入」开没开，全部跑一遍：
 * - 有的角标一律画、一律打得到，不会只剩一个；
 * - 键盘选的不是角标时，上下滑都不出角标（一个键盘一种滑动），两个角标都在长按那一排里。
 */
class KeyCornersTest {
    private val customId = "custom_pinyin_" + "0123456789abcdef".repeat(2)
    private class Sample(val name: String, val layout: InputLayout, val custom: Boolean = false)

    /** 和 LayoutFeatureMatrixTest 同一批代表布局里带键上滑动选择的那些（注音、假名、笔画、手写、数字键盘没有这项选择）。 */
    private val samples = listOf(
        Sample("26键", InputLayout.QWERTY),
        Sample("各语言字母键盘", InputLayout("azerty_french", "AZERTY", LayoutKind.ALPHABETIC)),
        Sample("自建单字母排列", InputLayout(customId, "自建", LayoutKind.ALPHABETIC), custom = true),
        Sample("九键", InputLayout.T9),
        Sample("14键", InputLayout.MERGED14),
        Sample("17键", InputLayout("qwerty_17", "17键", LayoutKind.MERGED), custom = true),
        Sample("18键", InputLayout("qwerty_18", "18键", LayoutKind.MERGED), custom = true),
        Sample("自建合并键", InputLayout(customId, "自建十八键", LayoutKind.MERGED), custom = true),
    )

    private fun traits(sample: Sample) = LayoutTraits.of(sample.layout, object : LayoutKeyProbe {
        override fun tapsLowercaseLetters(layoutId: String) = sample.custom
        override fun hasMergedKeys(layoutId: String) = sample.custom
    })

    @Test fun everyDrawnCornerCanBeTypedOnEveryLayoutAndEverySlideChoice() {
        var cases = 0
        for (sample in samples) for (language in listOf(InputLanguage.CHINESE, InputLanguage.ENGLISH)) {
            val keyboard = SlideKeyboard.of(language, false, true, traits(sample)) ?: continue
            val t9Key = keyboard == SlideKeyboard.T9
            for (slide in keyboard.options) for (up in listOf(true, false)) for (down in listOf(true, false))
                for (longPressInput in listOf(true, false)) {
                    val owner = keySlideOwner(slide, t9Key)
                    val routes = keyCornerRoutes(owner, up, down, longPressInput = longPressInput)
                    val case = "${sample.name}/$language/${keyboard.title}/${slide.label} 上$up 下$down 长按输入$longPressInput"
                    assertEquals("$case：有上角标就要画、要打得到", up, routes.drawnUp)
                    assertEquals("$case：有下角标就要画、要打得到", down, routes.drawnDown)
                    if (owner != KeySlideOwner.CORNER) {
                        assertTrue("$case：键上滑动不是角标时上下滑不能出角标", CornerRoute.SWIPE !in listOf(routes.up, routes.down))
                        if (up) assertEquals(case, CornerRoute.MENU, routes.up)
                        if (down) assertEquals(case, CornerRoute.MENU, routes.down)
                    } else {
                        if (down) assertEquals("$case：角标模式下角标照样下滑出", CornerRoute.SWIPE, routes.down)
                    }
                    cases++
                }
        }
        assertTrue(cases > 100)
    }

    @Test fun nineKeyFlickPutsBothCornersOnLongPress() {
        // 以前：九键拂动长按只出数字（上角标），下角标画着打不出。
        val routes = keyCornerRoutes(keySlideOwner(KeySlide.KEY_LETTERS, t9Key = true), upPresent = true, downPresent = true)
        assertEquals(KeyCornerRoutes(CornerRoute.MENU, CornerRoute.MENU), routes)
        // 合并键的「滑出键上的字」只占左右，上下照旧是角标。
        assertEquals(KeySlideOwner.CORNER, keySlideOwner(KeySlide.KEY_LETTERS, t9Key = false))
    }

    @Test fun glideKeepsBothCorners() {
        for (keyboard in listOf(SlideKeyboard.CHINESE_LETTERS, SlideKeyboard.T9, SlideKeyboard.OTHER_LETTERS)) {
            val routes = keyCornerRoutes(keySlideOwner(KeySlide.GLIDE, keyboard == SlideKeyboard.T9), true, true)
            assertTrue("${keyboard.title} 开滑行两个角标都在长按里", routes.drawnUp && routes.drawnDown && routes.inMenu)
        }
    }

    @Test fun switchedOffCornersAreNotDrawn() {
        val routes = keyCornerRoutes(KeySlideOwner.OTHER, upPresent = true, downPresent = true, upEnabled = false, downEnabled = false)
        assertEquals(KeyCornerRoutes(CornerRoute.HIDDEN, CornerRoute.HIDDEN), routes)
    }
}
