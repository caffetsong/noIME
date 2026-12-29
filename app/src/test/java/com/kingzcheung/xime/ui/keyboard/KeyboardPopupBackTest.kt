package com.kingzcheung.xime.ui.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 键盘上开着弹出列表时按返回：只收起最上面那个，没有开着的就不管（交给键盘原来的返回）。12-14。 */
class KeyboardPopupBackTest {
    private val closed = mutableListOf<String>()
    private val unregister = mutableListOf<() -> Unit>()

    @After fun clear() { unregister.forEach { it() } }

    @Test fun nothingOpenLeavesBackAlone() {
        assertFalse(KeyboardPopupBack.hasOpen)
        assertFalse(KeyboardPopupBack.dismissTop())
    }

    @Test fun backClosesTheNewestFirstOncePerPress() {
        unregister += KeyboardPopupBack.register { closed += "a" }
        unregister += KeyboardPopupBack.register { closed += "b" }
        assertTrue(KeyboardPopupBack.hasOpen)
        assertTrue(KeyboardPopupBack.dismissTop())
        assertEquals(listOf("b"), closed)
        assertTrue(KeyboardPopupBack.dismissTop())
        assertEquals(listOf("b", "a"), closed)
        assertFalse(KeyboardPopupBack.hasOpen)
    }

    @Test fun closedPopupNoLongerCatchesBack() {
        val off = KeyboardPopupBack.register { closed += "a" }
        off()
        assertFalse(KeyboardPopupBack.hasOpen)
        assertFalse(KeyboardPopupBack.dismissTop())
        assertTrue(closed.isEmpty())
    }
}
