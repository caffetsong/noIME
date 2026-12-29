package com.kingzcheung.xime.clipboard.sync

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 电脑在几处之间来回带：记住连通过的地址，当前地址连不上时能换回去。 */
class PeerAddressesTest {
    private val home = "https://192.168.1.20:18740"
    private val office = "https://10.0.0.5:18740"

    @Test fun theOtherPlaceIsTriedWhenTheCurrentAddressFails() {
        val book = PeerAddresses()
        book.connected("pc", home)
        book.connected("pc", office)
        assertEquals(listOf(home), book.others("pc", office))
        // 自动发现给了一个没连通过的新地址：两处旧地址都还在，最近的在前。
        assertEquals(listOf(office, home), book.others("pc", "https://192.168.43.7:18740"))
        assertTrue(book.others("别的设备", home).isEmpty())
    }

    @Test fun survivesARestartAndSavesOnlyChanges() {
        val saves = mutableListOf<String>()
        val book = PeerAddresses(saves::add)
        book.connected("pc", home)
        book.connected("pc", office)
        repeat(5) { book.connected("pc", office) }
        assertEquals(2, saves.size)
        val restarted = PeerAddresses().apply { load(saves.last()) }
        assertEquals(listOf(home), restarted.others("pc", office))
        PeerAddresses().load(null)
    }

    @Test fun qrAddressesNeverPushOutOnesThatWorked() {
        val book = PeerAddresses()
        book.connected("pc", home)
        book.offered("pc", (1..8).map { "https://192.168.56.$it:18740" })
        val rest = book.others("pc", office)
        assertEquals(home, rest.first())
        assertEquals(PeerAddresses.MAX_PER_DEVICE, rest.size)
    }

    @Test fun publicOrMalformedAddressesAreIgnored() {
        val book = PeerAddresses()
        book.offered("pc", listOf("https://8.8.8.8:18740", "http://192.168.1.20:18740", "https://pc.example.com:18740", "", home))
        assertEquals(listOf(home), book.others("pc", office))
        book.load("""{"pc":["https://8.8.4.4:18740","$office"],"bad":3}""")
        assertEquals(listOf(office), book.others("pc", home))
    }

    @Test fun forgettingADeviceForgetsItsAddresses() {
        val saves = mutableListOf<String>()
        val book = PeerAddresses(saves::add)
        book.connected("pc", home); book.connected("tablet", office)
        book.keep(setOf("tablet"))
        assertTrue(book.others("pc", "").isEmpty())
        assertEquals(listOf(office), PeerAddresses().apply { load(saves.last()) }.others("tablet", ""))
    }

    /** 组网软件的地址（#1234）：排在局域网后面试，连通了也不挤掉局域网的，电脑关了开关就忘掉。 */
    @Test fun overlayAddressesAreTriedLastAndForgottenWhenSwitchedOff() {
        val tailscale = "https://100.101.102.103:18740"
        val zerotier = "https://10.147.17.5:18740"
        val saves = mutableListOf<String>()
        val book = PeerAddresses(saves::add)
        book.connected("pc", home)
        book.overlay("pc", org.json.JSONArray(listOf(tailscale, zerotier, "https://8.8.8.8:18740", "http://100.101.102.103:18740")))
        assertEquals(listOf(home, tailscale, zerotier), book.others("pc", office))
        assertTrue(book.isOverlay("pc", tailscale) && !book.isOverlay("pc", home))
        book.connected("pc", tailscale); book.connected("pc", zerotier)
        assertEquals(listOf(home, zerotier), book.others("pc", tailscale))
        val count = saves.size
        book.overlay("pc", org.json.JSONArray(listOf(tailscale, zerotier)))
        assertEquals("没变就不存", count, saves.size)
        assertEquals(listOf(home, tailscale, zerotier), PeerAddresses().apply { load(saves.last()) }.others("pc", office))
        book.overlay("pc", null)
        assertEquals(listOf(home), book.others("pc", office))
        assertEquals(listOf(home), PeerAddresses().apply { load(saves.last()) }.others("pc", office))
        book.overlay("pc", org.json.JSONArray(listOf(tailscale)))
        book.keep(emptySet())
        assertTrue(book.others("pc", "").isEmpty())
    }

    /** 100.64.0.0/10 只在已配对的连接里放行；二维码、自动发现用的 localOrigin 照旧拒绝。 */
    @Test fun sharedRangeIsOnlyForPairedPeers() {
        for (ok in listOf("https://100.64.0.1:18740", "https://100.127.255.254:18740", home))
            assertEquals(ok, WindowsPairingProtocol.peerOrigin(ok))
        for (bad in listOf("https://100.63.0.1:18740", "https://100.128.0.1:18740", "https://8.8.8.8:18740", "https://pc.tailnet.ts.net:18740"))
            assertTrue(bad, runCatching { WindowsPairingProtocol.peerOrigin(bad) }.isFailure)
        assertTrue(runCatching { WindowsPairingProtocol.localOrigin("https://100.64.0.1:18740") }.isFailure)
        // 二维码、自动发现、扫码记下的地址里混进来也不算数。
        val book = PeerAddresses()
        book.offered("pc", listOf("https://100.64.0.1:18740", home))
        assertEquals(listOf(home), book.others("pc", office))
    }

    @Test fun picksTheFirstThatAnswersWithoutWaitingOneByOne() = runBlocking {
        val started = System.nanoTime()
        val found = PeerAddresses.firstReachable(listOf("a", "b", "c")) { delay(300); it != "a" }
        assertEquals("b", found)
        assertTrue("挨个等会超过 600 毫秒", System.nanoTime() - started < 550_000_000L)
        assertNull(PeerAddresses.firstReachable(listOf("a")) { false })
        assertNull(PeerAddresses.firstReachable(emptyList()) { true })
    }
}
