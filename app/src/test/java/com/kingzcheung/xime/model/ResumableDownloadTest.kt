package com.kingzcheung.xime.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** A10 断点续传：下到一半断了，下次从断的地方接着下，而不是从 0 开始。 */
class ResumableDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    private val content = ByteArray(300_000) { (it * 31 + 7).toByte() }

    /** 只肯给 [cutAt] 之前字节、之后断开的流。 */
    private fun cutStream(bytes: ByteArray, cutAt: Int): InputStream = object : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos >= cutAt) throw IOException("connection reset") else bytes[pos++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= cutAt) throw IOException("connection reset")
            val n = minOf(len, cutAt - pos, bytes.size - pos)
            if (n <= 0) return -1
            System.arraycopy(bytes, pos, b, off, n)
            pos += n
            return n
        }
    }

    /** 认 Range 的服务器：第一次在 [firstCut] 断开，之后正常。 */
    private class RangeServer(val bytes: ByteArray, val firstCut: Int, val test: ResumableDownloadTest) {
        val offsets = mutableListOf<Long>()
        fun open(offset: Long): RangeResponse {
            offsets += offset
            val rest = bytes.copyOfRange(offset.toInt(), bytes.size)
            val body = if (offsets.size == 1) test.cutStream(rest, firstCut) else ByteArrayInputStream(rest)
            return if (offset > 0) RangeResponse(206, "bytes $offset-${bytes.size - 1}/${bytes.size}", rest.size.toLong(), body)
            else RangeResponse(200, null, bytes.size.toLong(), body)
        }
    }

    @Test fun anInterruptedDownloadContinuesWhereItStopped() {
        val partial = folder.root.resolve(".partial/x.part")
        val server = RangeServer(content, 120_000, this)
        try {
            resumeInto(partial, content.size.toLong(), server::open)
            fail("the first request is cut off")
        } catch (e: IOException) {
            // 断了也留着已下的部分
        }
        assertEquals(120_000L, partial.length())
        val written = resumeInto(partial, content.size.toLong(), server::open)
        assertEquals(listOf(0L, 120_000L), server.offsets)
        assertEquals((content.size - 120_000).toLong(), written)
        assertArrayEquals(content, partial.readBytes())
    }

    @Test fun aServerThatIgnoresRangeStartsOverInsteadOfAppending() {
        val partial = folder.root.resolve("p.part").apply { writeBytes(content.copyOfRange(0, 1000)) }
        resumeInto(partial, content.size.toLong(), { RangeResponse(200, null, content.size.toLong(), ByteArrayInputStream(content)) })
        assertArrayEquals(content, partial.readBytes())
    }

    @Test fun aRangeThatDoesNotStartAtOurOffsetIsNeverAppended() {
        val partial = folder.root.resolve("p.part").apply { writeBytes(content.copyOfRange(0, 1000)) }
        try {
            resumeInto(partial, content.size.toLong(), {
                RangeResponse(206, "bytes 0-${content.size - 1}/${content.size}", content.size.toLong(), ByteArrayInputStream(content))
            })
            fail("mismatched Content-Range must not be appended")
        } catch (e: RangeMismatchException) {
            assertFalse(partial.exists())
        }
    }

    @Test fun aChangedFileOnTheServerStartsOver() {
        val partial = folder.root.resolve("p.part").apply { writeBytes(content.copyOfRange(0, 1000)) }
        try {
            resumeInto(partial, content.size.toLong(), {
                RangeResponse(206, "bytes 1000-1999/2000", 1000, ByteArrayInputStream(ByteArray(1000)))
            })
            fail("a different total size is a different file")
        } catch (e: RangeMismatchException) {
            assertFalse(partial.exists())
        }
    }

    @Test fun aCompletePartIsNotRequestedAgain() {
        val partial = folder.root.resolve("p.part").apply { writeBytes(content) }
        var asked = false
        assertEquals(0L, resumeInto(partial, content.size.toLong(), { asked = true; error("no request") }))
        assertFalse(asked)
    }

    @Test fun routesOfTheSameFileShareOnePartAndUnknownFilesDoNot() {
        val root = folder.root
        val sha = "a".repeat(64)
        assertEquals(PartialDownloads.partialFile(root, sha, "https://a/x"), PartialDownloads.partialFile(root, sha.uppercase(), "https://b/x"))
        assertNotEquals(PartialDownloads.partialFile(root, "", "https://a/x"), PartialDownloads.partialFile(root, "", "https://b/x"))
        assertTrue(PartialDownloads.partialFile(root, sha, "u").parentFile!!.name == PartialDownloads.DIR)
    }

    @Test fun stalePartsArePrunedAndFreshOnesKept() {
        val root = folder.root
        val old = PartialDownloads.partialFile(root, "b".repeat(64), "").apply { parentFile!!.mkdirs(); writeText("x") }
        val fresh = PartialDownloads.partialFile(root, "c".repeat(64), "").apply { writeText("y") }
        val now = 100L * 24 * 60 * 60 * 1000
        old.setLastModified(now - PartialDownloads.STALE_MS - 1000)
        fresh.setLastModified(now - 1000)
        PartialDownloads.prune(root, now)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test fun contentRangeIsParsed() {
        assertEquals(Triple(5L, 9L, 10L), parseContentRange("bytes 5-9/10"))
        assertEquals(Triple(5L, 9L, -1L), parseContentRange("bytes 5-9/*"))
        assertEquals(null, parseContentRange(null))
    }
}
