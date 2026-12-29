package com.kingzcheung.xime.clipboard.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 换网络后第一次复制就要能粘：重新连上时补拉一次，但平时不多拉。 */
class LinkWatchTest {
    private val home = "https://192.168.1.5:18740"
    private val hotspot = "https://192.168.43.20:18740"

    @Test fun comingBackAtANewAddressCatchesUpOnce() {
        val link = LinkWatch()
        link.checked("pc", home, true)
        assertFalse("old address after the network change", link.checked("pc", home, false))
        assertTrue("found at the hotspot address", link.checked("pc", hotspot, true))
        assertFalse("still connected: nothing more to fetch", link.checked("pc", hotspot, true))
    }

    @Test fun aNewAddressCatchesUpEvenIfNoCheckFailed() {
        val link = LinkWatch()
        link.checked("pc", home, true)
        assertTrue(link.checked("pc", hotspot, true))
    }

    @Test fun aFailedTransferMakesTheNextSuccessCatchUp() {
        val link = LinkWatch()
        link.checked("pc", home, true)
        link.lost()
        assertTrue(link.checked("pc", home, true))
        assertFalse(link.checked("pc", home, true))
    }

    @Test fun aCheckCutShortByClosingTheKeyboardIsOwed() {
        val link = LinkWatch()
        link.asked()
        assertTrue(link.stopped())
        assertFalse("owed once", link.stopped())
        link.asked()
        link.checked("pc", home, false)
        assertFalse("a finished check is not repeated", link.stopped())
    }

    @Test fun theComputerCallingFromANewAddressIsFollowedThere() {
        val pc = WindowsPeer("pc", "电脑", home, "a".repeat(64), "b".repeat(43))
        val moved = LinkWatch.movedTo(pc, "192.168.43.20")
        assertEquals("the port, certificate and key stay", pc.copy(origin = hotspot), moved)
        assertNull("same address", LinkWatch.movedTo(pc, "192.168.1.5"))
        assertNull("not a local address", LinkWatch.movedTo(pc, "8.8.8.8"))
        assertNull(LinkWatch.movedTo(pc, ""))
    }
}
