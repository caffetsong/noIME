package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.*
import org.junit.Test

class LetterSwipeBindingsTest {
    @Test fun aPhysicalDirectionOverridesOnlyItsOwnKeyAndDirection() {
        val sent = mutableListOf<String>()
        val base = KeyGestureActions("a", { sent += "a" }, {}, {}, {},
            downText = "1", onDown = { sent += it })
        val overrides = mapOf("a.left" to "home", "a.up" to "text:@", "s.right" to "clipboard")
        val bound = base.withLetterSwipes("a", overrides, sent::add)
        bound.onTap()
        bound.onLeft!!()
        bound.onUp!!(bound.upText!!)
        bound.onDown!!("1")
        assertEquals(listOf("a", "home", "text:@", "1"), sent)
        assertNull(bound.onRight)
        assertSame(base, base.withLetterSwipes("b", overrides, sent::add))
    }

    @Test fun mergedKeySwipesBindVerticalShortcutsWithoutTouchingHorizontalLetters() {
        val parsed = com.kingzcheung.xime.settings.LetterSwipeBindings.parseMerged(setOf(
            "as.down\tselect_all",
            "df.down\texpand_candidates",
            "gh.down\tclear_composition",
            "l.down\thide_keyboard",
            "zx.up\tcopy",
            "qw.left\tpaste", // 合并键左右滑选字母，横向不收进合并键动作表
        ))
        assertEquals(mapOf(
            "as.down" to "select_all",
            "df.down" to "expand_candidates",
            "gh.down" to "clear_composition",
            "l.down" to "hide_keyboard",
            "zx.up" to "copy",
        ), parsed)
        assertEquals("全选" to null,
            com.kingzcheung.xime.settings.LetterSwipeBindings.cornerLabels(parsed, "as", reverse = false))
        assertEquals(null to "复制",
            com.kingzcheung.xime.settings.LetterSwipeBindings.cornerLabels(parsed, "zx", reverse = false))

        val sent = mutableListOf<String>()
        val base = KeyGestureActions("as", { sent += "tap" }, {}, {}, {},
            leftText = "a", onLeft = { sent += "a" },
            rightText = "s", onRight = { sent += "s" },
            upText = "-", onUp = { sent += it },
            downText = "6", onDown = { sent += it })
        val bound = base.withLetterSwipes("as", parsed, sent::add)
        bound.onLeft!!()
        bound.onRight!!()
        bound.onDown!!(bound.downText!!)
        bound.onUp!!("-")
        assertEquals("全选", bound.downText)
        assertEquals(listOf("a", "s", "select_all", "-"), sent)
    }
}
