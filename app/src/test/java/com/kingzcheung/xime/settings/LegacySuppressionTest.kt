package com.kingzcheung.xime.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 旧版九键长按删掉的词，升级后放回，名单留底（群友 12-21「可爱」打不出，他 12-22 定）。 */
class LegacySuppressionTest {
    @get:Rule val folder = TemporaryFolder()
    private val list get() = File(folder.root, LegacySuppression.FILE_NAME)
    private val released get() = File(folder.root, LegacySuppression.RELEASED_NAME)

    @Test fun `every old deletion comes back and the list is kept`() {
        list.writeText("\"t9_pinyin\"\t\"可爱\"\n\"t9_pinyin\"\t\"西安\"\n")
        val hidden = File(folder.root, "cyime-hidden-candidates.txt").apply { writeText("粗口\n") }
        assertEquals(2, LegacySuppression.release(folder.root))
        assertFalse(list.exists())
        assertEquals(listOf("\"t9_pinyin\"\t\"可爱\"", "\"t9_pinyin\"\t\"西安\""), released.readLines())
        assertEquals(2, LegacySuppression.releasedCount(folder.root))
        assertEquals("查词页删掉的不动", "粗口\n", hidden.readText())
        assertEquals("第二次启动没有事做", 0, LegacySuppression.release(folder.root))
        assertEquals(2, LegacySuppression.releasedCount(folder.root))
    }

    @Test fun `restoring an old backup releases its list too, without losing the first`() {
        list.writeText("\"t9_pinyin\"\t\"可爱\"\n")
        LegacySuppression.release(folder.root)
        list.writeText("\"t9_pinyin\"\t\"可爱\"\n\"t9_pinyin\"\t\"子女\"\n")
        assertEquals(2, LegacySuppression.release(folder.root))
        assertFalse(list.exists())
        assertEquals(2, LegacySuppression.releasedCount(folder.root))
    }

    @Test fun `nothing to do for new installs and empty lists`() {
        assertEquals(0, LegacySuppression.release(folder.root))
        list.writeText("\n")
        assertEquals(0, LegacySuppression.release(folder.root))
        assertFalse(released.exists())
        assertEquals(0, LegacySuppression.releasedCount(folder.root))
    }

    @Test fun `the old list stays when the copy cannot be written`() {
        list.writeText("\"t9_pinyin\"\t\"可爱\"\n")
        File(folder.root, LegacySuppression.RELEASED_NAME).mkdir()
        File(released, "in the way").writeText("x")
        assertEquals(0, LegacySuppression.release(folder.root))
        assertTrue(list.exists())
    }

    @Test fun `both lists travel with a backup`() {
        assertTrue(BackupManager.isRimePersonalFile(LegacySuppression.FILE_NAME))
        assertTrue(BackupManager.isRimePersonalFile(LegacySuppression.RELEASED_NAME))
    }
}
