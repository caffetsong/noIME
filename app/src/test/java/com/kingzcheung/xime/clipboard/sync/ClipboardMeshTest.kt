package com.kingzcheung.xime.clipboard.sync

import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import com.kingzcheung.xime.plugin.core.sync.ClipboardSyncSession
import com.kingzcheung.xime.plugin.core.sync.SyncClipboardPort
import com.kingzcheung.xime.plugin.core.sync.SyncClipboardSnapshot
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Three devices pushing to each other (用户 11-02 选的做法 A). */
class ClipboardMeshTest {
    private val computer = WindowsPeer("computer", "电脑", "https://127.0.0.1:18740", "a".repeat(64), "b".repeat(43))
    private val tablet = WindowsPeer("tablet", "平板", "https://127.0.0.2:18741", "c".repeat(64), "d".repeat(43))
    private fun json(text: String, stamp: Long?): JSONObject {
        val profile = ClipboardProfile.fromText(text)
        return JSONObject().put("type", "text").put("text", text).put("hash", profile.hash)
            .put("size", profile.size).put("has_data", false).put("data_name", JSONObject.NULL)
            .also { if (stamp != null) it.put("stamp", stamp) }
    }
    private fun unique(text: String) = "$text ${System.nanoTime()}"

    @Test fun newerItemWinsAndAnOlderOneIsNotWritten() {
        val local = ClipboardProfile.fromText(unique("本机"))
        val held = ClipboardClock.noteLocal(local.hash, 0)
        assertFalse("older", ClipboardClock.accept(ClipboardProfile.fromText(unique("旧")).hash, held - 1))
        assertFalse("same text", ClipboardClock.accept(local.hash, held + 5))
        assertFalse("same text is not marked received", ClipboardClock.isReceived(local.hash))
        val newer = ClipboardProfile.fromText(unique("新"))
        assertTrue(ClipboardClock.accept(newer.hash, held + 10))
        assertTrue("received copies are never forwarded", ClipboardClock.isReceived(newer.hash))
        assertEquals("a received copy keeps the sender's number", held + 10, ClipboardClock.noteLocal(newer.hash, 1))
        val legacy = ClipboardProfile.fromText(unique("旧版电脑"))
        assertTrue("an older CyIME without numbers counts as newest", ClipboardClock.accept(legacy.hash, 0))
    }

    @Test fun catchingUpReadsEveryDeviceAndKeepsTheNewest() = runBlocking {
        val now = ClipboardClock.noteLocal(ClipboardProfile.fromText(unique("手机原有")).hash, 0)
        val fromComputer = unique("电脑的")
        val fromTablet = unique("平板的")
        val transport = WindowsSecureTransport({ peer, path, body, _, _ ->
            assertEquals("/api/clipboard", path); assertNull(body)
            if (peer.id == computer.id) 200 to json(fromComputer, now + 1_000) else 200 to json(fromTablet, now + 2_000)
        }, { computer }, { listOf(computer, tablet) })
        assertEquals(fromTablet, transport.pull()?.text)
        assertEquals("not written yet, so it is offered again", fromTablet, transport.pull()?.text)
        transport.acknowledgePull(ClipboardProfile.fromText(fromTablet).hash)
        assertNull("both are now seen and the newest is held", transport.pull())
    }

    @Test fun aCopyGoesToEveryDeviceButAReceivedOneIsNotSentOn() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<String>())
        val tabletGot = CountDownLatch(1)
        val transport = WindowsSecureTransport({ peer, _, body, _, _ ->
            if (body != null) { sent += peer.id; if (peer.id == tablet.id) tabletGot.countDown() }
            200 to body
        }, { computer }, { listOf(computer, tablet) })
        val copy = ClipboardProfile.fromText(unique("手机复制"))
        ClipboardClock.noteLocal(copy.hash, 0)
        assertTrue(transport.push(copy))
        assertTrue("the tablet gets it too", tabletGot.await(3, TimeUnit.SECONDS))
        assertEquals(setOf(computer.id, tablet.id), sent.toSet())
        sent.clear()
        val received = ClipboardProfile.fromText(unique("平板推来的"))
        assertTrue(ClipboardClock.accept(received.hash, System.currentTimeMillis() + 60_000))
        assertTrue(transport.push(received))
        Thread.sleep(200)
        assertTrue("nothing is forwarded", sent.isEmpty())
    }

    /** 剪贴板在内存里；[transport] 按电脑的规矩答：带着它手头这条的 ETag 来就答 304。 */
    private inner class Phone(text: String) {
        var clip = SyncClipboardSnapshot(unique("手机原有"), 1)
        /** 比手机手头那条新。ClipboardClock 是全程共用的，写死成将来的时间会让别的测试收不到。 */
        private val stamp = ClipboardClock.noteLocal(ClipboardProfile.fromText(clip.text!!).hash, 0) + 10
        var failWrites = false
        val transport = WindowsSecureTransport({ _, _, _, _, etag ->
            if (etag == ClipboardProfile.fromText(text).hash) 304 to null else 200 to json(text, stamp)
        }, { computer })
        val session = ClipboardSyncSession(transport, object : SyncClipboardPort {
            override fun read() = clip
            override fun writeIfUnchanged(expected: SyncClipboardSnapshot, text: String): Boolean {
                if (failWrites || expected != clip) return false
                clip = SyncClipboardSnapshot(text, clip.revision + 1)
                return true
            }
        }, { 0L })
    }

    @Test fun aCopyPulledWhileTheKeyboardClosesArrivesNextTime() = runBlocking {
        val copied = unique("电脑复制的")
        val phone = Phone(copied)
        var asked = 0
        phone.session.pump { asked++ == 0 } // 问的时候键盘开着，答回来时已经收起。
        assertNotEquals("nothing is written once the keyboard is hidden", copied, phone.clip.text)
        phone.session.pump { true }
        assertEquals("the computer's copy can be pasted after reopening the keyboard", copied, phone.clip.text)
        assertTrue(ClipboardClock.isReceived(ClipboardProfile.fromText(copied).hash))
    }

    @Test fun aCopyThatCouldNotBeWrittenIsOfferedAgain() = runBlocking {
        val copied = unique("电脑复制的")
        val phone = Phone(copied)
        phone.failWrites = true
        phone.session.pump { true }
        phone.failWrites = false
        phone.session.pump { true }
        assertEquals(copied, phone.clip.text)
    }

    @Test fun aPushedCopyCountsAsReceivedOnlyOnceWritten() {
        val hash = ClipboardProfile.fromText(unique("电脑推来的")).hash
        val stamp = ClipboardClock.noteLocal(ClipboardProfile.fromText(unique("手机原有")).hash, 0) + 10
        assertTrue(runCatching { ClipboardClock.receive(hash, stamp) { throw IllegalStateException("clipboard busy") } }.isFailure)
        var writes = 0
        assertTrue("the retry is written", ClipboardClock.receive(hash, stamp) { writes++ })
        assertFalse("a repeat is not", ClipboardClock.receive(hash, stamp) { writes++ })
        assertEquals(1, writes)
        assertTrue(ClipboardClock.isReceived(hash))
    }
}
