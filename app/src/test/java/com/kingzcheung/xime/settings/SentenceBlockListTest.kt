package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SentenceBlockListTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun lines(dir: File) = File(dir, SentenceBlockList.FILE_NAME).readLines()

    @Test
    fun blockWritesNormalizedCodeAndText() {
        val dir = tempDir.root
        assertTrue(SentenceBlockList.block(dir, "ce'shi ce", "测试策"))
        assertEquals(listOf("ceshice\t测试策"), lines(dir))
        assertFalse(File(dir, "${SentenceBlockList.FILE_NAME}.tmp").exists())
    }

    @Test
    fun blockingTwiceKeepsOneLineAtTheEnd() {
        val dir = tempDir.root
        SentenceBlockList.block(dir, "aa", "甲")
        SentenceBlockList.block(dir, "bb", "乙")
        SentenceBlockList.block(dir, "a'a", "甲")
        assertEquals(listOf("bb\t乙", "aa\t甲"), lines(dir))
    }

    @Test
    fun nineKeyDigitsAreStoredAsTyped() {
        val dir = tempDir.root
        assertTrue(SentenceBlockList.block(dir, "2378'2378", "测试测试"))
        assertEquals(listOf("23782378\t测试测试"), lines(dir))
    }

    @Test
    fun capDropsTheOldest() {
        val dir = tempDir.root
        val file = File(dir, SentenceBlockList.FILE_NAME)
        file.writeText((1..SentenceBlockList.MAX_LINES).joinToString("") { "c$it\t句$it\n" })
        assertTrue(SentenceBlockList.block(dir, "new", "新句"))
        val kept = lines(dir)
        assertEquals(SentenceBlockList.MAX_LINES, kept.size)
        assertEquals("c2\t句2", kept.first())
        assertEquals("new\t新句", kept.last())
    }

    @Test
    fun badInputIsRefused() {
        val dir = tempDir.root
        assertFalse(SentenceBlockList.block(dir, "", "句"))
        assertFalse(SentenceBlockList.block(dir, "ab", ""))
        assertFalse(SentenceBlockList.block(dir, "ab", "有\t制表"))
        assertFalse(SentenceBlockList.block(dir, "'' ", "句"))
        assertFalse(File(dir, SentenceBlockList.FILE_NAME).exists())
    }

    @Test
    fun unblockRemovesOnlyThatLine() {
        val dir = tempDir.root
        SentenceBlockList.block(dir, "aa", "甲")
        SentenceBlockList.block(dir, "bb", "甲")
        assertTrue(SentenceBlockList.unblock(dir, "a'a", "甲"))
        assertEquals(listOf("bb\t甲"), lines(dir))
        assertFalse(SentenceBlockList.unblock(dir, "aa", "甲"))
    }

    @Test
    fun unblockingTheLastLineRemovesTheFile() {
        val dir = tempDir.root
        SentenceBlockList.block(dir, "aa", "甲")
        assertTrue(SentenceBlockList.unblock(dir, "aa", "甲"))
        assertFalse(File(dir, SentenceBlockList.FILE_NAME).exists())
    }

    @Test
    fun pickingTheSentenceAgainBringsItBack() {
        val dir = tempDir.root
        SentenceBlockList.block(dir, "aa", "错句")
        SentenceBlockList.block(dir, "bb", "别的")
        assertFalse(SentenceBlockList.unblockCommitted(dir, "没记过"))
        assertTrue(SentenceBlockList.unblockCommitted(dir, "错句"))
        assertEquals(listOf("bb\t别的"), lines(dir))
        // 文件变了（又记了一条）要重读，不能用旧的缓存。
        SentenceBlockList.block(dir, "cc", "错句")
        assertTrue(SentenceBlockList.unblockCommitted(dir, "错句"))
        assertEquals(listOf("bb\t别的"), lines(dir))
    }

    @Test
    fun undoPutsTheFileBackAsItWas() {
        // RimeEngine.ForgetSnapshot 存的是删除前整份文件，撤销时原样写回：删除前没有这个文件，撤销就删掉它。
        val dir = tempDir.root
        val file = File(dir, SentenceBlockList.FILE_NAME)
        SentenceBlockList.block(dir, "bb", "别的")
        val before = file.readBytes()
        SentenceBlockList.block(dir, "aa", "错句")
        file.writeBytes(before)
        assertEquals(listOf("bb\t别的"), lines(dir))
        assertFalse(SentenceBlockList.unblockCommitted(dir, "错句"))
    }

    @Test
    fun commentsAndBrokenLinesAreDropped() {
        val dir = tempDir.root
        File(dir, SentenceBlockList.FILE_NAME).writeText("# note\nbroken\naa\t甲\r\n\tnocode\n")
        SentenceBlockList.block(dir, "bb", "乙")
        assertEquals(listOf("aa\t甲", "bb\t乙"), lines(dir))
    }
}
