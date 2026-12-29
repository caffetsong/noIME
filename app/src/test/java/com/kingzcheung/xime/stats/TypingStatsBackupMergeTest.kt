package com.kingzcheung.xime.stats

import com.kingzcheung.xime.stats.TypingStatsData.BackupMerge
import com.kingzcheung.xime.stats.TypingStatsData.Day
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打字统计跟着备份走（用户 12-13 转述：1.16.10 回退要卸载重装，统计全没了）：
 * 备份恢复要合并、不覆盖重装后新打的，同一份备份恢复几次不重复加，自己备份恢复回自己不翻倍。
 */
class TypingStatsBackupMergeTest {
    private fun stats(lineage: String, day: Int, chars: Long, combo: String = "zh/pinyin/k14"): TypingStatsData =
        TypingStatsData().apply {
            this.lineage = lineage
            add(day, Day.CHARS, chars)
            hours[9] += chars
            sources[TypingStatsData.Source.PINYIN.ordinal] += chars
            val c = combo(combo, "中文 · 拼音 · 14 键")!!
            c.counts[TypingStatsData.Combo.CHARS] += chars
            markComboDay(c, day)
        }

    @Test
    fun lineageAndMergedListSurviveTheFile() {
        val data = stats("a-1", 20000, 10).apply { mergedLineages += "b-2"; mergedLineages += "c3" }
        val back = TypingStatsData.decode(data.encode())
        assertEquals("a-1", back.lineage)
        assertEquals(listOf("b-2", "c3"), back.mergedLineages.toList())
        assertEquals(data.encode(), back.encode())
    }

    @Test
    fun oldFileWithoutLineageStillReads() {
        val old = stats("", 20000, 10).encode()
        assertTrue("id=" !in old)
        val back = TypingStatsData.decode(old)
        assertEquals("", back.lineage)
        assertEquals(10, back.total[Day.CHARS])
    }

    @Test
    fun badLineageLinesAreDropped() {
        val back = TypingStatsData.decode("v=1\nid=../x y\nmerged=ok-1,,bad id,${"z".repeat(80)}\n")
        assertEquals("", back.lineage)
        assertEquals(listOf("ok-1"), back.mergedLineages.toList())
    }

    @Test
    fun reinstallThenRestoreAddsTheOldStatsOnceOnly() {
        val old = stats("old", 20000, 1000)
        val fresh = stats("new", 20005, 30)
        val (merged, how) = fresh.mergeBackup(TypingStatsData.decode(old.encode()))
        assertEquals(BackupMerge.ADDED, how)
        assertEquals(1030, merged.total[Day.CHARS])
        assertEquals(1000, merged.chars(20000))
        assertEquals(30, merged.chars(20005))
        assertEquals(1030, merged.hours[9])
        assertEquals(1030, merged.combos.getValue("zh/pinyin/k14").chars)
        assertEquals(2, merged.combos.getValue("zh/pinyin/k14").days)
        assertEquals(1000, merged.bestDayChars)
        assertEquals("new", merged.lineage)
        // 同一份备份再恢复一次：不变。
        val (again, how2) = merged.mergeBackup(TypingStatsData.decode(old.encode()))
        assertEquals(BackupMerge.ALREADY, how2)
        assertEquals(1030, again.total[Day.CHARS])
    }

    @Test
    fun restoringOwnOlderBackupDoesNotDouble() {
        val backup = stats("me", 20000, 100)
        val now = backup.copy().apply { add(20001, Day.CHARS, 50) }
        val (merged, how) = now.mergeBackup(TypingStatsData.decode(backup.encode()))
        assertEquals(BackupMerge.SAME, how)
        assertEquals(150, merged.total[Day.CHARS])
        assertEquals(100, merged.chars(20000))
        assertEquals(50, merged.chars(20001))
    }

    @Test
    fun aChainOfReinstallsKeepsEveryGenerationOnce() {
        val a = stats("a", 20000, 100)
        val (b, _) = stats("b", 20010, 10).mergeBackup(TypingStatsData.decode(a.encode()))
        val (c, how) = stats("c", 20020, 1).mergeBackup(TypingStatsData.decode(b.encode()))
        assertEquals(BackupMerge.ADDED, how)
        assertEquals(111, c.total[Day.CHARS])
        // 再拿最早那份 a 的备份来恢复：c 里已经有了，不再加。
        val (c2, how2) = c.mergeBackup(TypingStatsData.decode(a.encode()))
        assertEquals(BackupMerge.ALREADY, how2)
        assertEquals(111, c2.total[Day.CHARS])
    }

    @Test
    fun backupThatAlreadyHoldsThisDeviceIsTakenAsTheBiggerOfTheTwo() {
        val phone = stats("phone", 20000, 100)
        // 平板恢复过手机的备份，又打了 20 字；再把平板的备份恢复到手机上：不能把手机那 100 字算两遍。
        val (tablet, _) = stats("tablet", 20001, 20).mergeBackup(TypingStatsData.decode(phone.encode()))
        val (merged, how) = phone.mergeBackup(TypingStatsData.decode(tablet.encode()))
        assertEquals(BackupMerge.SAME, how)
        assertEquals(120, merged.total[Day.CHARS])
        val (again, _) = merged.mergeBackup(TypingStatsData.decode(tablet.encode()))
        assertEquals(120, again.total[Day.CHARS])
    }

    @Test
    fun backupWithoutLineageIsAddedOnceByItsContent() {
        val hand = stats("", 20000, 40)
        val (merged, how) = stats("me", 20003, 5).mergeBackup(TypingStatsData.decode(hand.encode()))
        assertEquals(BackupMerge.ADDED, how)
        val (again, how2) = merged.mergeBackup(TypingStatsData.decode(hand.encode()))
        assertEquals(BackupMerge.ALREADY, how2)
        assertEquals(45, again.total[Day.CHARS])
    }

    @Test
    fun emptyBackupChangesNothing() {
        val me = stats("me", 20000, 7)
        val (merged, how) = me.mergeBackup(TypingStatsData())
        assertEquals(BackupMerge.EMPTY, how)
        assertEquals(me.encode(), merged.encode())
    }
}
