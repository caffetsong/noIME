package com.kingzcheung.xime.clipboard.sync

import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import java.util.UUID

/**
 * A06 同步图片接收失败重试回归（4 条全链路）：
 * 1) ClipboardClock.receiveChecked 写入返回 false/抛异常绝不推进时钟，后续重试成功且旧图不反盖新图；
 * 2) WebDAV Relay (RelaySync.pollWithBlob) 落盘失败不推进 seen / versions，下次轮询重送；
 * 3) LAN Pull (WindowsSecureTransport.pull) 落盘失败不推进 ETag / ClipboardClock，下次 pull 重试；
 * 4) LAN Push (DeviceHost.receiveSyncedImageStatus) 落盘失败返 503 且不推进时钟，重试成功返 200。
 */
class ClipboardSyncImageFaultInjectionTest {
    private val key = ByteArray(32) { (it + 5).toByte() }
    private val group = UUID.randomUUID().toString()
    private val pc = UUID.randomUUID().toString()
    private val phone = UUID.randomUUID().toString()
    private val computer = WindowsPeer("pc-img", "电脑", "https://127.0.0.1:18740", "a".repeat(64), "b".repeat(43))
    private val tablet = WindowsPeer("tab-img", "平板", "https://127.0.0.2:18741", "c".repeat(64), "d".repeat(43))

    private fun fakePng(seed: Int): ByteArray = ByteArray(256) { ((it * 13 + seed) and 0xff).toByte() }

    private fun imageJson(profile: ClipboardProfile, stamp: Long): JSONObject = JSONObject()
        .put("type", "image")
        .put("text", "")
        .put("hash", profile.hash)
        .put("size", profile.size)
        .put("has_data", true)
        .put("data_name", profile.dataName ?: "clipboard.png")
        .put("source", "PC")
        .put("stamp", stamp)

    private class MemoryStore : RelayStore {
        val files = LinkedHashMap<String, ByteArray>()
        val blobs = LinkedHashMap<String, ByteArray>()
        override suspend fun ensureFolder() {}
        override suspend fun put(deviceId: String, file: ByteArray) { files[deviceId] = file }
        override suspend fun list() = files.map { (device, data) ->
            RelayEntry(device, MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }.take(12), data.size.toLong())
        }
        override suspend fun get(deviceId: String): ByteArray? = files[deviceId]
        override suspend fun putBlob(blobName: String, file: ByteArray) { blobs[blobName] = file }
        override suspend fun getBlob(blobName: String): ByteArray? = blobs[blobName]
    }

    @Test fun receiveCheckedDoesNotAdvanceClockOnFailureAndAllowsRetryWithoutStaleOverwrite() {
        val base = ClipboardProfile.fromText("local-${System.nanoTime()}")
        val baseStamp = ClipboardClock.noteLocal(base.hash, 0)
        val imgBytes = fakePng(1)
        val imgHash = ClipboardProfile.sha256Hex(imgBytes)
        val imgStamp = baseStamp + 100

        // Simulate disk-full returning false: clock must NOT advance
        var attempts = 0
        val failed = ClipboardClock.receiveChecked(imgHash, imgStamp) {
            attempts++
            false
        }
        assertEquals(ClipboardClock.ReceiveOutcome.WRITE_FAILED, failed)
        assertFalse("failed write must not mark received", ClipboardClock.isReceived(imgHash))
        assertTrue("failed item must remain acceptable for retry", ClipboardClock.wouldAccept(imgHash, imgStamp))

        // Retry with same stamp succeeds once and advances clock
        val accepted = ClipboardClock.receiveChecked(imgHash, imgStamp) {
            attempts++
            true
        }
        assertEquals(ClipboardClock.ReceiveOutcome.ACCEPTED, accepted)
        assertEquals(2, attempts)
        assertTrue(ClipboardClock.isReceived(imgHash))
        assertFalse(ClipboardClock.wouldAccept(imgHash, imgStamp))

        // Duplicate delivery is ignored without re-writing
        val dup = ClipboardClock.receiveChecked(imgHash, imgStamp) {
            attempts++
            true
        }
        assertEquals(ClipboardClock.ReceiveOutcome.IGNORED_STALE, dup)
        assertEquals("duplicate must not rewrite", 2, attempts)

        // Newer item arrives; older image cannot overwrite it
        val newerHash = ClipboardProfile.fromText("newer-${System.nanoTime()}").hash
        assertTrue(ClipboardClock.accept(newerHash, imgStamp + 50))
        val oldImgHash = ClipboardProfile.sha256Hex(fakePng(2))
        val stale = ClipboardClock.receiveChecked(oldImgHash, imgStamp + 10) {
            attempts++
            true
        }
        assertEquals(ClipboardClock.ReceiveOutcome.IGNORED_STALE, stale)
        assertEquals("older image must never overwrite newer clipboard", 2, attempts)
    }

    @Test fun relayImageFailureDoesNotAdvanceSeenOrClockAndSucceedsOnRetry() = runBlocking {
        val baseStamp = ClipboardClock.noteLocal(ClipboardProfile.fromText("relay-base-${System.nanoTime()}").hash, 0)
        val imgBytes = fakePng(7)
        val imgHash = ClipboardProfile.sha256Hex(imgBytes)
        val imgStamp = baseStamp + 200

        val store = MemoryStore()
        RelaySync(store, key, group, pc).upload(
            RelayItem.fromImage(imgHash, imgBytes.size.toLong(), imgStamp, "PC", pc, "image/png"),
            imgBytes,
        )

        val phoneSync = RelaySync(store, key, group, phone)
        var diskFull = true
        var savedCount = 0

        val firstTry = runCatching {
            phoneSync.pollWithBlob { entry ->
                val outcome = ClipboardClock.receiveChecked(entry.item.hash, entry.item.stamp) {
                    if (diskFull) false else { savedCount++; true }
                }
                if (outcome == ClipboardClock.ReceiveOutcome.WRITE_FAILED) {
                    throw IllegalStateException("disk full")
                }
            }
        }
        assertTrue("first poll must fail when image save returns false", firstTry.isFailure)
        assertEquals("seen must not advance on write failure", 0L, phoneSync.seen)
        assertFalse("clock must not advance on write failure", ClipboardClock.isReceived(imgHash))
        assertEquals(0, savedCount)

        // Disk space freed -> next poll retries the exact same item and succeeds
        diskFull = false
        val secondTry = phoneSync.pollWithBlob { entry ->
            val outcome = ClipboardClock.receiveChecked(entry.item.hash, entry.item.stamp) {
                savedCount++; true
            }
            assertEquals(ClipboardClock.ReceiveOutcome.ACCEPTED, outcome)
        }
        assertNotNull(secondTry)
        assertEquals(imgStamp, phoneSync.seen)
        assertTrue(ClipboardClock.isReceived(imgHash))
        assertEquals(1, savedCount)

        // Third poll sees nothing new and does not duplicate
        assertNull(phoneSync.pollWithBlob { fail("already received image must not redeliver") })
        assertEquals(1, savedCount)
    }

    @Test fun lanPullImageFailureDoesNotAdvanceEtagOrClockAndSucceedsOnRetry() = runBlocking {
        val baseStamp = ClipboardClock.noteLocal(ClipboardProfile.fromText("pull-base-${System.nanoTime()}").hash, 0)
        val imgBytes = fakePng(19)
        val imgHash = ClipboardProfile.sha256Hex(imgBytes)
        val imgStamp = baseStamp + 300
        val imgProfile = ClipboardProfile.fromImage(imgHash, imgBytes.size.toLong(), "clipboard.png", "PC")

        var requests = 0
        val seenEtags = mutableListOf<String?>()
        val transport = WindowsSecureTransport(
            exchange = { _, _, _, _, etag ->
                requests++
                seenEtags += etag
                if (etag == imgHash) 304 to null else 200 to imageJson(imgProfile, imgStamp)
            },
            peer = { computer },
            fetchBlob = { _, hash, _ -> if (hash == imgHash) imgBytes else null },
        )

        // 1) Null handler -> retryable 503, neither ETag nor clock advances
        val nullRes = runCatching { transport.pull() }
        assertTrue(nullRes.exceptionOrNull() is WindowsSecureTransport.TransferFailure)
        assertEquals(503, (nullRes.exceptionOrNull() as WindowsSecureTransport.TransferFailure).status)
        assertFalse(ClipboardClock.isReceived(imgHash))

        // 2) Handler returns false (storage failure) -> retryable 503, ETag still null, clock still unadvanced
        var saveFails = true
        var saves = 0
        transport.onImagePulled = { _, _ ->
            if (saveFails) false else { saves++; true }
        }
        val failRes = runCatching { transport.pull() }
        assertTrue(failRes.exceptionOrNull() is WindowsSecureTransport.TransferFailure)
        assertEquals(503, (failRes.exceptionOrNull() as WindowsSecureTransport.TransferFailure).status)
        assertNull("ETag must not have been sent after failed pull", seenEtags.last())
        assertFalse(ClipboardClock.isReceived(imgHash))
        assertEquals(0, saves)

        // 3) Handler succeeds on retry -> clock + ETag advance cleanly
        saveFails = false
        assertNull(transport.pull())
        assertNull("retry pull must not carry stale ETag", seenEtags.last())
        assertTrue(ClipboardClock.isReceived(imgHash))
        assertEquals(1, saves)

        // 4) Subsequent pull sends ETag -> 304, no duplicate save
        assertNull(transport.pull())
        assertEquals(imgHash, seenEtags.last())
        assertEquals(1, saves)
    }

    @Test fun lanPushImageStatusReturns503OnWriteFailureAnd200OnRetrySuccess() {
        val baseStamp = ClipboardClock.noteLocal(ClipboardProfile.fromText("push-base-${System.nanoTime()}").hash, 0)
        val imgBytes = fakePng(31)
        val imgHash = ClipboardProfile.sha256Hex(imgBytes)
        val imgStamp = baseStamp + 400

        var saves = 0
        assertEquals(503, DeviceHost.receiveSyncedImageStatus(imgHash, imgStamp) { false })
        assertFalse("503 failure must not advance clock", ClipboardClock.isReceived(imgHash))
        assertEquals(503, DeviceHost.receiveSyncedImageStatus(imgHash, imgStamp) { throw RuntimeException("ENOSPC") })
        assertFalse("exception failure must not advance clock", ClipboardClock.isReceived(imgHash))

        assertEquals(200, DeviceHost.receiveSyncedImageStatus(imgHash, imgStamp) { saves++; true })
        assertTrue(ClipboardClock.isReceived(imgHash))
        assertEquals(1, saves)

        // Duplicate push returns 200 without re-saving
        assertEquals(200, DeviceHost.receiveSyncedImageStatus(imgHash, imgStamp) { saves++; true })
        assertEquals(1, saves)
    }

    @Test fun pullingImageFromSecondaryPeerDoesNotCorruptPrimaryEtag() = runBlocking {
        val baseStamp = ClipboardClock.noteLocal(ClipboardProfile.fromText("mesh-base-${System.nanoTime()}").hash, 0)
        val imgBytes = fakePng(42)
        val imgHash = ClipboardProfile.sha256Hex(imgBytes)
        val imgStamp = baseStamp + 500
        val imgProfile = ClipboardProfile.fromImage(imgHash, imgBytes.size.toLong(), "clipboard.png", "Tablet")

        var primaryEtagSeen: String? = "unset"
        val transport = WindowsSecureTransport(
            exchange = { peer, _, _, _, etag ->
                if (peer.id == computer.id) {
                    primaryEtagSeen = etag
                    204 to null
                } else {
                    if (etag == imgHash) 304 to null else 200 to imageJson(imgProfile, imgStamp)
                }
            },
            peer = { computer },
            others = { listOf(computer, tablet) },
            fetchBlob = { peer, hash, _ -> if (peer.id == tablet.id && hash == imgHash) imgBytes else null },
        )
        transport.onImagePulled = { _, _ -> true }
        transport.pull()
        transport.pull()
        assertNull("primary ETag must remain null when image came from secondary peer", primaryEtagSeen)
    }
}
