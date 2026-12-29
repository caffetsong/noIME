package com.kingzcheung.xime.association

import org.junit.Assert.*
import org.junit.Test

/** 用户 12-21「学了十万条 还是巨他妈笨 没用 无效学习」（待办 A144）：联想记下的词接词要数进打字的学习，只数一次。 */
class TypedPhrasePlacesTest {
    private fun row(context: String, text: String, count: Int) = PersonalContinuation(context, text, count)

    @Test fun mostTypedFirstAndTheSameCommitIsCountedOnce() {
        val rows = TypedPhrasePlaces.rows(listOf(
            row("明天", "开会", 3),
            row("我们明天", "开会", 2),   // 同几次上屏，多带了一个词：打字那边和上一条是同一个位置
            row("学校明天", "放假", 1),   // 没有「明天 → 放假」：这条自己数
            row("今天", "开会", 5),
        ))
        assertEquals(listOf("今天\t开会\t5", "明天\t开会\t3", "学校明天\t放假\t1"), rows)
    }

    @Test fun oneCharacterBeforeSaysNothingOfTheOneBeforeIt() {
        assertEquals(listOf("\u001a的\t时候\t4"), TypedPhrasePlaces.rows(listOf(row("的", "时候", 4))))
    }

    @Test fun onlyWhatTheTableItselfLearnsIsCounted() {
        val rows = TypedPhrasePlaces.rows(listOf(
            row("明天", "开", 2),        // 后一段一个字：联想不按词记
            row("ok", "开会", 2),
            row("明天", "开会\t1\n今天", 2),
            row("明天", "放假", 0),
        ))
        assertTrue(rows.toString(), rows.isEmpty())
    }

    @Test fun countedInBatchesAndMarkedOnce() {
        val rows = TypedPhrasePlaces.rows((1..1200).map { row("明天", "词" + String(Character.toChars(0x4E00 + it)), it) })
        assertEquals(1200, rows.size)
        val batches = mutableListOf<Int>()
        var marked = 0
        val counted = TypedPhrasePlaces.bring(rows, { batch -> batch.count { it == '\n' }.plus(1).also(batches::add) }) { marked++ }
        assertEquals(listOf(500, 500, 200), batches)
        assertEquals(1200, counted)
        assertEquals(1, marked)
    }

    @Test fun anEngineThatCannotCountNowIsAskedAgainNextTime() {
        var marked = 0
        assertEquals(-1, TypedPhrasePlaces.bring(listOf("明天\t开会\t1"), { -1 }) { marked++ })
        assertEquals(0, marked)
    }

    @Test fun cutOffHalfwayIsNotStartedOver() {
        val rows = (1..1200).map { "明天\t开会\t1" }
        var calls = 0
        var marked = 0
        val counted = TypedPhrasePlaces.bring(rows, { if (++calls == 1) 480 else -1 }) { marked++ }
        assertEquals(480, counted)
        assertEquals(1, marked)
    }

    @Test fun nothingLearnedYetIsMarkedToo() {
        var marked = 0
        assertEquals(0, TypedPhrasePlaces.bring(emptyList(), { error("no rows, no call") }) { marked++ })
        assertEquals(1, marked)
    }
}
