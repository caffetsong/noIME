package com.kingzcheung.xime.service

import com.kingzcheung.xime.rime.CandidateRefinements
import com.kingzcheung.xime.rime.RimeCandidate
import org.junit.Assert.*
import org.junit.Test

class CandidateTapTest {
    private val old = CandidateState(
        candidates = listOf("你", "泥", "尼"), candidateComments = List(3) { "ni" },
        inputText = "ni", isComposing = true, engineRevision = 7
    )
    private val moved = old.copy(candidates = listOf("泥", "你", "妮"), engineRevision = 8)
    private val menu = moved.candidates.map { RimeCandidate(it, "ni") }

    @Test fun tapArrivesAfterTheEngineRefinedButBeforeTheNewFrame() {
        val revisions = CandidateRefinements().apply { record(7, 8) }
        val revision = revisions.resolve(old.engineRevision, 8)
        assertEquals(8L, revision)
        assertEquals(1, old.refinedTapGlobalIndex(0, false) { _, _ -> menu })
        assertNull(old.refinedTapGlobalIndex(0, false) { _, _ -> null }) // another key won
        assertNull(revisions.resolve(old.engineRevision, 9))
    }

    @Test fun newFrameKeepsTheWordUnderTheFingerWithoutRelaxingDeletion() {
        assertFalse(old.hasSameSelectionSource(moved))
        assertFalse(old.stillOffers(moved, 0, null))
        assertEquals(1, old.updatedTapIndex(moved, 0, false, 8))
        assertEquals(0, old.updatedTapIndex(moved, 1, false, 8))
        assertNull(old.updatedTapIndex(moved, 2, false, 8))
        assertNull(old.updatedTapIndex(moved, 0, false, null))
        assertNull(old.updatedTapIndex(moved.copy(inputText = "nin"), 0, false, 8))
        assertNull(old.updatedTapIndex(moved.copy(engineRevision = 9), 0, false, 8))
    }

    @Test fun lettersStillQueuedWhenTheFingerLandedKeepTheTappedWord() {
        // #1125 #1228：看着「ni」的候选点「你」，这时「h」还在排队；轮到点击时候选已经是「nih」的。
        val ahead = old.copy(candidates = listOf("你好", "你会", "你", "泥"),
            candidateComments = listOf("ni hao", "ni hui", "ni", "ni"), inputText = "nih", engineRevision = 8)
        assertEquals(2, old.typedAheadTapIndex(ahead, 0, false))
        assertEquals(3, old.typedAheadTapIndex(ahead, 1, false))
        // 点的词在新候选里没有：不选，不拿同一格的别的词顶替。
        assertNull(old.typedAheadTapIndex(ahead, 2, false))
        // 退格、换成别的编码、同一编码、读音不同、有两个一样的：都不算接着打。
        assertNull(ahead.typedAheadTapIndex(old, 2, false))
        assertNull(old.typedAheadTapIndex(ahead.copy(inputText = "na"), 0, false))
        assertNull(old.typedAheadTapIndex(moved, 0, false))
        assertNull(old.typedAheadTapIndex(ahead.copy(candidateComments = List(4) { "ni hao" }), 0, false))
        assertNull(old.typedAheadTapIndex(ahead.copy(candidates = List(4) { "你" }, candidateComments = List(4) { "ni" }), 0, false))
        // 剪贴板、插件等不是引擎候选的不接。
        assertNull(old.copy(isShowingRecentClipboard = true).typedAheadTapIndex(ahead, 0, false))
        assertNull(old.copy(isComposing = false).typedAheadTapIndex(ahead, 0, false))
        // 严格的那条（空格、删除用）不放宽。
        assertNull(old.updatedTapIndex(ahead, 0, false, null))
    }

    @Test fun expandedRowsFollowLettersTypedAhead() {
        val expanded = old.copy(expandedCandidates = listOf(RimeCandidate("你", "ni"), RimeCandidate("腻", "ni")))
        val ahead = expanded.copy(inputText = "nih", engineRevision = 9, expandedCandidates =
            listOf(RimeCandidate("你好", "ni hao"), RimeCandidate("你", "ni"), RimeCandidate("腻", "ni")))
        assertEquals(2, expanded.typedAheadTapIndex(ahead, 1, true))
        assertNull(expanded.typedAheadTapIndex(ahead.copy(expandedCandidates = emptyList()), 1, true))
    }

    @Test fun changingOnlyOtherRowsKeepsAnUnchangedFirstChoice() {
        val other = old.copy(candidates = listOf("你", "泥", "妮"))
        assertEquals(0, old.updatedTapIndex(other, 0, false, null))
        assertEquals(0, old.updatedTapIndex(other.copy(engineRevision = 8), 0, false, 8))
        assertNull(old.updatedTapIndex(other, 2, false, null))
    }

    @Test fun missingAmbiguousOrDifferentReadingNeverFallsBackToTheOriginalSlot() {
        val different = listOf(RimeCandidate("你", "other"))
        for (rows in listOf(menu.take(1), menu + menu[1], different)) {
            assertNull(old.refinedTapGlobalIndex(0, false) { _, _ -> rows })
        }
        assertNull(old.updatedTapIndex(moved.copy(candidates = listOf("你", "你")), 0, false, 8))
        assertNull(old.updatedTapIndex(moved.copy(candidateComments = listOf("ni", "other")), 0, false, 8))
    }

    @Test fun expandedIndicesAreGlobalAndUseTheReadingOfTheExpandedRow() {
        val rows = List(40) { RimeCandidate("第$it", "x") }
        val expanded = old.copy(expandedCandidates = rows)
        val updated = rows.toMutableList().apply { add(26, removeAt(25)) }
        assertEquals(26, expanded.updatedTapIndex(moved.copy(expandedCandidates = updated), 25, true, 8))
        assertEquals(26, expanded.refinedTapGlobalIndex(25, true) { start, count ->
            updated.drop(start).take(count)
        })
        assertNull(expanded.updatedTapIndex(moved, 25, true, 8))
    }

    @Test fun pluginClipboardGlideAndNonComposingRowsCannotBecomeNativeSelections() {
        val actions = listOf(CandidateAction.plugin("你"), CandidateAction.contact("你"), CandidateAction.glide("你", "ni"))
        val special = actions.map { old.copy(candidateActions = listOf(it)) } + listOf(
            old.copy(isShowingRecentClipboard = true), old.copy(isComposing = false),
            old.copy(pendingEnglishText = "ni"), old.copy(calculatorCandidates = old.candidates),
            old.copy(hasPrevPage = true)
        )
        for (state in special) {
            assertNull(state.updatedTapIndex(moved, 0, false, 8))
            assertNull(state.refinedTapGlobalIndex(0, false) { _, _ -> error("must not read the menu") })
        }
        assertNull(old.updatedTapIndex(moved.copy(candidateActions = listOf(
            CandidateAction.engine(0), CandidateAction.plugin("你"))), 0, false, 8))
    }
}
