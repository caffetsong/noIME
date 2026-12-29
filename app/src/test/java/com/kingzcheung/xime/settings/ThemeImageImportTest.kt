package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

/** #1038：分享进来的背景图单张、累计都有上限，超了不留半个文件。 */
class ThemeImageImportTest {
    private fun dir(): File = Files.createTempDirectory("themes").toFile()

    @Test fun copiesWithinLimit() {
        val d = dir(); val t = File(d, "custom_1.png")
        assertTrue(ThemeImageImport.copyBounded(ByteArrayInputStream(ByteArray(1000)), t, 1000))
        assertEquals(1000L, t.length())
    }

    @Test fun overLimitLeavesNoPartialFile() {
        val d = dir(); val t = File(d, "custom_2.png")
        assertFalse(ThemeImageImport.copyBounded(ByteArrayInputStream(ByteArray(200_000)), t, 100_000))
        assertFalse(t.exists())
    }

    @Test fun quotaCountsOnlySharedImages() {
        val d = dir()
        File(d, "custom_a.jpg").writeBytes(ByteArray(5000))
        File(d, "mytheme.png").writeBytes(ByteArray(9000))
        assertEquals(5000L, ThemeImageImport.usedBytes(d))
        assertEquals(ThemeImageImport.MAX_FILE_BYTES, ThemeImageImport.room(d))
        assertFalse(ThemeImageImport.copyBounded(ByteArrayInputStream(ByteArray(10)), File(d, "custom_b.jpg"), 0))
    }
}
