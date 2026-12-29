package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShownFrameTest {
    /** 打完马上按空格：候选刚换上，来不及看，上屏整理后的首选。 */
    @Test fun aSpaceRightAfterTheLastLetterDidNotReadTheCandidates() {
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L)
        assertFalse(frame.wasSeen(7L, 1_060L))
        assertFalse(frame.wasSeen(7L, 1_249L))
    }

    /** 看清了才按：上屏看见的那个。 */
    @Test fun aLaterSpaceCommitsWhatWasOnScreen() {
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L)
        assertTrue(frame.wasSeen(7L, 1_250L))
        assertTrue(frame.wasSeen(7L, 9_000L))
    }

    /** 又打了字母，时间从新的一版算起；还没画出来的那一版没人看过。 */
    @Test fun everyNewListStartsOver() {
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L)
        frame.onShown(8L, 1_500L)
        assertFalse(frame.wasSeen(8L, 1_600L))
        assertFalse(frame.wasSeen(9L, 5_000L))
        assertFalse(ShownFrame().wasSeen(3L, 5_000L))
    }

    /** 看着「参观」，整理刚换成「餐馆」就按下：看见的是「参观」。新的也看清了、或又打了字母，就不算。 */
    @Test fun aSpaceRightAfterARefinementCommitsWhatWasRead() {
        val before = CandidateState(candidates = listOf("参观"), inputText = "canguan")
        val after = CandidateState(candidates = listOf("餐馆"), inputText = "canguan")
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L, before)
        frame.onShown(8L, 1_400L, after)
        assertEquals(before, frame.seenBeforeReplaced(1_500L))
        assertNull(frame.seenBeforeReplaced(1_650L))
        // 又整理一次，中间那版没人看清，看见的还是最早那个。
        frame.onShown(9L, 1_450L, after)
        assertEquals(before, frame.seenBeforeReplaced(1_500L))
        frame.onShown(10L, 1_500L, CandidateState(inputText = "canguanl"))
        assertNull(frame.seenBeforeReplaced(1_510L))
    }

    /** 九键的回显是拼音，首选换了读音回显就变；按键还是那一串数字，看清的仍是换掉之前的那个。又按了键才不算。 */
    @Test fun nineKeysKeepWhatWasReadWhenTheReadingChanges() {
        val before = CandidateState(candidates = listOf("可莉"), inputText = "ke li", engineInput = "5354")
        val after = CandidateState(candidates = listOf("科技"), inputText = "ke ji", engineInput = "5354")
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L, before)
        frame.onShown(8L, 1_400L, after)
        assertEquals(before, frame.seenBeforeReplaced(1_500L))
        assertTrue(before.sameKeysAs(after))
        frame.onShown(9L, 1_700L, CandidateState(candidates = listOf("可乐"), inputText = "ke le", engineInput = "5353"))
        assertNull(frame.seenBeforeReplaced(1_710L))
    }

    /** 旧的一版还没看清就换了：上屏整理后的。 */
    @Test fun aListReplacedBeforeAnyoneReadItDoesNotCount() {
        val state = CandidateState(candidates = listOf("参观"), inputText = "canguan")
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L, state)
        frame.onShown(8L, 1_180L, state)
        assertNull(frame.seenBeforeReplaced(1_200L))
    }

    /** 打完 0.15 秒就按空格、整理 0.3 秒后才换上（慢的手机）：按的时候没看清，上屏整理后的。 */
    @Test fun aFastSpaceBeforeASlowRefinementReadNothing() {
        val state = CandidateState(candidates = listOf("把车星河车牌告诉我"), inputText = "bachexinghe")
        val frame = ShownFrame()
        frame.onShown(7L, 1_000L, state)
        frame.onShown(8L, 1_300L, state)
        assertNull(frame.seenBeforeReplaced(1_150L))
        // 看清以后才按、抬手前换掉的，仍是看见的那个。
        assertEquals(state, frame.seenBeforeReplaced(1_260L))
    }

    /** 整理后看见的那个多半退到第二；九键的拼音回显变了也认得，同一个字先认读音一样的。 */
    @Test fun theCandidateOnScreenIsFoundInTheRefinedList() {
        val shown = CandidateState(candidates = listOf("机点", "几点"), candidateComments = listOf("ji dian", "ji dian"), inputText = "ji dian")
        val latest = CandidateState(candidates = listOf("几点", "机点", "机点"),
            candidateComments = listOf("ji dian", "qi dian", "ji dian"), inputText = "ji'dian")
        assertEquals(2, shown.rowIn(latest, 0))
        assertEquals(0, shown.rowIn(latest, 1))
        assertNull(shown.rowIn(CandidateState(candidates = listOf("起点")), 0))
    }

    /** 看见的整句被换掉时照文字上屏；只用掉一部分拼音的词不行，剩下的拼音会丢。 */
    @Test fun onlyAWholeSentenceIsCommittedAsText() {
        val shown = CandidateState(candidates = listOf("取景点", "取"), preeditText = "qu jing dian")
        assertEquals("取景点", shown.wholeSentenceAt(0))
        assertNull(shown.wholeSentenceAt(1))
        assertEquals("你好", CandidateState(candidates = listOf("你好"), preeditText = "ni'hao").wholeSentenceAt(0))
        assertNull(CandidateState().wholeSentenceAt(0))
    }
}
