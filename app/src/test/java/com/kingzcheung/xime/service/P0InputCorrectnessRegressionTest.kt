package com.kingzcheung.xime.service

import com.kingzcheung.xime.keyboard.LetterKeyRect
import com.kingzcheung.xime.keyboard.LiveMergedKeys
import com.kingzcheung.xime.keyboard.LiveTouch
import com.kingzcheung.xime.ocr.OcrTemporaryDraft
import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.ui.keyboard.KeyLongPressCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0 真实输入正确性（A01 / A02 / A04 / A05）与 OCR 临时草稿（B08）回归测试。
 */
class P0InputCorrectnessRegressionTest {

    /**
     * A01: 九键快速两指交接打「温度」(93638 擦边成 93668)：
     * 前指还在 6 键中心时，后指瞄准 3 键却略低落到 6 键上沿。
     * LiveTouch 必须按 FIFO 保留两拍坐标，前指弹出中心坐标，后指弹出上沿坐标（带近邻 '3' 边缘代价），绝不覆盖或丢失！
     */
    @Test fun a01_liveTouchPreservesBothTapsInFifoOrderOnSameKeyHandover() {
        val t9Keys = mapOf(
            '2' to LetterKeyRect(100f, 0f, 100f, 60f),
            '3' to LetterKeyRect(200f, 0f, 100f, 60f),
            '4' to LetterKeyRect(0f, 60f, 100f, 60f),
            '5' to LetterKeyRect(100f, 60f, 100f, 60f),
            '6' to LetterKeyRect(200f, 60f, 100f, 60f),
            '7' to LetterKeyRect(0f, 120f, 100f, 60f),
            '8' to LetterKeyRect(100f, 120f, 100f, 60f),
            '9' to LetterKeyRect(200f, 120f, 100f, 60f),
        )
        LiveMergedKeys.nine.publish(t9Keys)
        LiveTouch.clearForTest()
        try {
            // Thumb 1 lands dead-center on key 6 (250, 90)
            LiveTouch.record('6', 250f, 90f)
            // Thumb 2 aiming for key 3 lands on top border of key 6 (250, 62) before Thumb 1 lifts
            LiveTouch.record('6', 250f, 62f)

            // Speculation peeks Thumb 1 without popping
            val spec = LiveTouch.entryFor('6', use = false, merged = LiveMergedKeys.nine)
            assertNotNull(spec)

            // Thumb 1 handover pops Thumb 1 (center of 6)
            val firstEntry = LiveTouch.entryFor('6', use = true, merged = LiveMergedKeys.nine)
            assertNotNull("first tap on 6 must have touch entry", firstEntry)

            // Thumb 2 lift MUST STILL pop Thumb 2 (top border of 6 near 3), NOT null!
            val secondEntry = LiveTouch.entryFor('6', use = true, merged = LiveMergedKeys.nine)
            assertNotNull("second tap on 6 must NOT lose touch entry after handover", secondEntry)

            fun neighborCost(entry: String, key: Char): Int? =
                entry.split(',').drop(1).firstOrNull { it.startsWith(key) }?.substring(1)?.toIntOrNull()

            val firstCost3 = neighborCost(firstEntry!!, '3')
            val secondCost3 = neighborCost(secondEntry!!, '3')
            assertNotNull("first entry should encode neighbor 3: $firstEntry", firstCost3)
            assertNotNull("second entry near top edge of 6 must encode neighbor 3: $secondEntry", secondCost3)
            assertTrue(
                "FIFO must deliver center tap first ($firstEntry) and low-cost top-edge tap second ($secondEntry)",
                secondCost3!! < firstCost3!! && secondCost3 <= 10,
            )
        } finally {
            LiveTouch.clearForTest()
            LiveMergedKeys.nine.clear()
        }
    }

    /**
     * A02: 点击「书后面」期间异步停顿重排把「树后面」换到首位（包括九键回显变化）：
     * - 唯一存在时重定位到新下标（选中「书后面」）；
     * - 原词消失或同字同注释重复无法唯一定位时返回 null（取消），绝不按旧下标提交「树后面」。
     */
    @Test fun a02_candidateTapRelocatesShuHouMianAcrossT9RefineAndNeverCommitsShuHouMianWrong() {
        val atDown = CandidateState(
            candidates = listOf("书后面", "树后面", "数后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian", "shu hou mian"),
            inputText = "shuhoumian",
            engineInput = "7484686426",
            isComposing = true,
            engineRevision = 10L,
        )
        // Async refine swaps "树后面" into slot 0 and also changes T9 pinyin echo slightly
        val atUp = atDown.copy(
            candidates = listOf("树后面", "书后面", "数后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian", "shu hou mian"),
            inputText = "shu'houmian",
            engineInput = "7484686426",
            engineRevision = 11L,
        )
        assertEquals(
            "must relocate tap on slot 0 ('书后面') to its new slot 1 even when T9 inputText echo changed",
            1,
            atDown.updatedTapIndex(atUp, index = 0, global = false, refinedRevision = 11L),
        )

        // If "书后面" vanished completely after refine -> MUST return null, NEVER commit slot 0 ("树后面")
        val vanished = atUp.copy(
            candidates = listOf("树后面", "数后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian"),
        )
        assertNull(
            "vanished candidate must cancel tap, never commit replacement at old index",
            atDown.updatedTapIndex(vanished, index = 0, global = false, refinedRevision = 11L),
        )

        // Same text with different comment -> distinguish by comment, relocate to matching comment only
        val diffCommentDown = CandidateState(
            candidates = listOf("行", "行"),
            candidateComments = listOf("xing", "hang"),
            inputText = "xing",
            engineInput = "9464",
            isComposing = true,
            engineRevision = 20L,
        )
        val diffCommentUp = diffCommentDown.copy(
            candidates = listOf("行", "行"),
            candidateComments = listOf("hang", "xing"),
            engineRevision = 21L,
        )
        assertEquals(
            1,
            diffCommentDown.updatedTapIndex(diffCommentUp, index = 0, global = false, refinedRevision = 21L),
        )
    }

    /**
     * A05: 英文主键盘底排同时有独立逗号键和句号键（alternate = ""）时：
     * 长按逗号的默认锚点必须是 ","（绝不能悄悄变成 "."），句号与其他标点留在滑选菜单中。
     */
    @Test fun a05_englishCommaLongPressAnchorStaysCommaWhenPeriodHasOwnKey() {
        val twoKeyMenu = KeyLongPressCatalog.bottomPunctuationMenu(
            primary = ",",
            alternate = "",
            rightSide = false,
            asciiMode = true,
        )
        assertEquals("resting finger on English comma must NEVER silently commit period", ",", twoKeyMenu.anchor)
        assertTrue("period remains reachable by sliding in the popup", "." in twoKeyMenu.items)
        assertTrue("comma itself is selectable at anchor", "," in twoKeyMenu.items)

        // Single-punctuation mode (qwertyPeriodKey = false): keycap explicitly shows "." as alternate -> anchor stays "."
        val singleKeyMenu = KeyLongPressCatalog.bottomPunctuationMenu(
            primary = ",",
            alternate = ".",
            rightSide = false,
            asciiMode = true,
        )
        assertEquals(".", singleKeyMenu.anchor)
    }

    /**
     * B08 (O01-O04): OCR 临时草稿仅限同一安全宿主短时内存恢复，密码框/无痕/切应用/超时/取消一律清空。
     */
    @Test fun b08_ocrTemporaryDraftRestoresInSameSafeFieldAndClearsOnUnsafeBoundary() {
        OcrTemporaryDraft.clear()
        OcrTemporaryDraft.stash("识别正文第一行", "com.example.notes", 42, secret = false, incognito = false, nowMs = 1_000L)
        assertEquals("识别正文第一行", OcrTemporaryDraft.peek("com.example.notes", 42, secret = false, incognito = false, nowMs = 60_000L))

        // Different app clears draft immediately
        assertNull(OcrTemporaryDraft.peek("com.other.app", 42, secret = false, incognito = false, nowMs = 61_000L))
        assertNull("cleared after mismatch", OcrTemporaryDraft.peek("com.example.notes", 42, secret = false, incognito = false, nowMs = 62_000L))

        // Secret/password field or incognito never stores or restores
        OcrTemporaryDraft.stash("secret", "com.example.bank", 1, secret = true, incognito = false, nowMs = 100L)
        assertNull(OcrTemporaryDraft.peek("com.example.bank", 1, secret = false, incognito = false, nowMs = 200L))
        OcrTemporaryDraft.stash("incognito", "com.example.chat", 1, secret = false, incognito = true, nowMs = 100L)
        assertNull(OcrTemporaryDraft.peek("com.example.chat", 1, secret = false, incognito = false, nowMs = 200L))

        // TTL expiry (> 5 min) clears draft
        OcrTemporaryDraft.stash("short lived", "com.example.notes", 7, secret = false, incognito = false, nowMs = 1_000L)
        assertEquals("short lived", OcrTemporaryDraft.peekCurrent(incognito = false, nowMs = 60_000L))
        assertNull("incognito immediately clears active draft", OcrTemporaryDraft.peekCurrent(incognito = true, nowMs = 60_001L))

        OcrTemporaryDraft.stash("field scoped", "com.example.notes", 7, secret = false, incognito = false, nowMs = 1_000L)
        OcrTemporaryDraft.onEditorBoundary("com.example.notes", fieldId = 8, secret = false, incognito = false)
        assertNull("different fieldId in same app clears draft", OcrTemporaryDraft.peekCurrent(incognito = false, nowMs = 2_000L))

        OcrTemporaryDraft.stash("short lived", "com.example.notes", 7, secret = false, incognito = false, nowMs = 1_000L)
        assertNull(OcrTemporaryDraft.peek("com.example.notes", 7, secret = false, incognito = false, nowMs = 1_000L + OcrTemporaryDraft.TTL_MS + 1L))
    }

    /**
     * A02: CandidatePressSnapshot 锁定 ACTION_DOWN 瞬间的候选态，抬手时即便 UI 已更新到重排后的新态，
     * consume 仍返回按下时的旧快照并清空（一次性消费），超时或换槽位则安全回退。
     */
    @Test fun a02_candidatePressSnapshotLocksDownStateUntilUpAndExpiresSafely() {
        val atDown = CandidateState(
            candidates = listOf("书后面", "树后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian"),
            inputText = "shuhoumian",
            engineInput = "7484686426",
            isComposing = true,
            engineRevision = 10L,
        )
        val atUp = atDown.copy(
            candidates = listOf("树后面", "书后面"),
            engineRevision = 11L,
        )
        CandidatePressSnapshot.clear()
        CandidatePressSnapshot.capture(index = 0, global = false, state = atDown, nowMs = 100L)
        val consumed = CandidatePressSnapshot.consume(index = 0, global = false, fallback = atUp, nowMs = 170L)
        assertEquals(10L, consumed.engineRevision)
        assertEquals("书后面", consumed.candidates[0])
        assertEquals(1, consumed.updatedTapIndex(atUp, index = 0, global = false, refinedRevision = 11L))

        // Consumed once -> second consume falls back to current state
        assertEquals(11L, CandidatePressSnapshot.consume(index = 0, global = false, fallback = atUp, nowMs = 171L).engineRevision)

        // Expired (> 1500ms) -> falls back to current state
        CandidatePressSnapshot.capture(index = 0, global = false, state = atDown, nowMs = 100L)
        assertEquals(11L, CandidatePressSnapshot.consume(index = 0, global = false, fallback = atUp, nowMs = 2_000L).engineRevision)
    }

    /**
     * 防「伸手点第一个候选时一瞬间被异步重排偷换」：
     * 旧帧（rev=20，「尝试」）已在屏幕上显示 310 ms（>= 250 ms，眼睛已看清并伸手），
     * t=310 ms 时停顿重排突然把 0 号换成「唱是」（rev=21，「尝试」退到 1 号），
     * 用户手指在 t=365 ms（换帧后仅 55 ms < 250 ms，生理上不可能急停）落点 0 号（ACTION_DOWN），
     * 必须捕获换帧前看清的 rev=20 快照并精准重定位到「尝试」（index=1），绝不误上屏刚跳出来的「唱是」。
     */
    @Test fun preTouchFlightSwapWithinReactionWindowStillSelectsWhatTheUserSaw() {
        val frame = ShownFrame()
        val seenState = CandidateState(
            candidates = listOf("尝试", "粮食", "常识"),
            candidateComments = listOf("chang shi", "liang shi", "chang shi"),
            inputText = "chang shi",
            engineInput = "24264744",
            isComposing = true,
            engineRevision = 20L,
        )
        val swappedState = seenState.copy(
            candidates = listOf("唱是", "尝试", "粮食", "常识"),
            candidateComments = listOf("chang shi", "chang shi", "liang shi", "chang shi"),
            engineRevision = 21L,
        )
        frame.onShown(20L, now = 0L, state = seenState)
        frame.onShown(21L, now = 310L, state = swappedState)

        // Finger touches Slot #0 at t=365 ms (55 ms after sudden swap) -> locks onto seenState ("尝试")
        CandidatePressSnapshot.clear()
        val effectiveAtDown = resolveTappedCandidateSnapshot(swappedState, frame, global = false, nowMs = 365L)
        CandidatePressSnapshot.capture(index = 0, global = false, state = effectiveAtDown, nowMs = 365L)
        val consumed = CandidatePressSnapshot.consume(index = 0, global = false, fallback = swappedState, nowMs = 410L)
        assertEquals(20L, consumed.engineRevision)
        assertEquals("尝试", consumed.candidates[0])
        assertEquals(1, consumed.updatedTapIndex(swappedState, index = 0, global = false, refinedRevision = 21L))

        // Once the new frame has been stably visible >= 250 ms (t=600 ms), tapping Slot #0 selects the new frame normally
        val settledAtDown = resolveTappedCandidateSnapshot(swappedState, frame, global = false, nowMs = 600L)
        assertEquals(21L, settledAtDown.engineRevision)
    }
}
