package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.kingzcheung.xime.keyboard.RepeatInput
import org.junit.Test

class DeletionTargetTest {
    @Test fun deletingCompositionCannotCrossIntoEditorTextUntilTheNextPress() {
        val hold = RepeatInput()
        repeat(3) { assertTrue(hold.allowsDeletion(imeContent = true)) }
        assertFalse(hold.allowsDeletion(imeContent = false))
        assertFalse(hold.isActive)
        val next = RepeatInput()
        repeat(3) { assertTrue(next.allowsDeletion(imeContent = false)) }
    }
    /** 刚上屏有联想时长按退格：第一下收起联想，接着照常删字，不能整次长按停住（1.15.38 平板压力测试）。 */
    @Test fun dismissingCandidatesDoesNotStopAHeldDelete() {
        val hold = RepeatInput()
        assertTrue(hold.allowsDeletion(DeletionTarget.CANDIDATES.consumesImeContent))
        repeat(3) { assertTrue(hold.allowsDeletion(DeletionTarget.DOCUMENT.consumesImeContent)) }
        assertTrue(hold.isActive)
        // 删拼音的那次长按，删完拼音照旧停住。
        val composing = RepeatInput()
        assertTrue(composing.allowsDeletion(DeletionTarget.COMPOSITION.consumesImeContent))
        assertFalse(composing.allowsDeletion(DeletionTarget.DOCUMENT.consumesImeContent))
    }
    @Test fun delayedCandidateBarCannotMakeCompositionDeleteTheDocument() {
        assertEquals(DeletionTarget.COMPOSITION, deletionTarget(true, false, false, false, false, false))
    }
    @Test fun partiallySelectedT9WordsStillBelongToTheIme() {
        assertEquals(DeletionTarget.COMPOSITION, deletionTarget(false, false, true, false, false, false))
    }
    @Test fun busyEngineNeverAuthorizesDocumentDeletion() {
        assertEquals(DeletionTarget.WAIT, deletionTarget(null, false, false, false, false, false))
    }
    @Test fun predictionBeforeAndAfterDeliveryHasTheSameDeleteTarget() {
        assertEquals(DeletionTarget.CANDIDATES, deletionTarget(false, false, false, false, false, true))
        assertEquals(DeletionTarget.CANDIDATES, deletionTarget(false, false, false, false, true, false))
    }
    /** 「退格直接删字」：联想挡着的那一下改成删字；关着、剪贴板胶囊、打字中都不变。 */
    @Test fun deleteSkipsAssociationOnlyForAssociations() {
        val association = deletionTarget(false, false, false, false, true, false)
        val inFlight = deletionTarget(false, false, false, false, false, true)
        assertEquals(DeletionTarget.CANDIDATES, association.skippingAssociation(enabled = false, clipboardShown = false))
        assertEquals(DeletionTarget.DOCUMENT, association.skippingAssociation(enabled = true, clipboardShown = false))
        assertEquals(DeletionTarget.DOCUMENT, inFlight.skippingAssociation(enabled = true, clipboardShown = false))
        assertEquals(DeletionTarget.CANDIDATES, association.skippingAssociation(enabled = true, clipboardShown = true))
        for (other in listOf(DeletionTarget.WAIT, DeletionTarget.COMPOSITION, DeletionTarget.ENGLISH, DeletionTarget.DOCUMENT))
            assertEquals(other, other.skippingAssociation(enabled = true, clipboardShown = false))
    }
    /** 删字后候选栏只留建议条：编码、联想、同音字都不留，条上的条目和验证码原样带回（#929）。 */
    @Test fun onlyTheClipboardStripSurvivesDocumentDeletion() {
        val strip = CandidateState(candidates = listOf("123456", "刚复制的"), candidateComments = listOf("", ""),
            isShowingRecentClipboard = true, clipboardExtractedCount = 0, smsVerificationCode = "123456")
        val kept = clipboardStripOnly(strip.copy(isComposing = true, inputText = "ni", associationCandidates = listOf("你")))
        assertEquals(listOf("123456", "刚复制的"), kept.candidates)
        assertEquals(listOf("", ""), kept.candidateComments)
        assertEquals("123456", kept.smsVerificationCode)
        assertTrue(kept.isShowingRecentClipboard)
        assertEquals("", kept.inputText)
        assertFalse(kept.isComposing)
        assertEquals(emptyList<String>(), kept.associationCandidates)
        // 条没显示：照旧给空状态，删字后候选栏不留东西。
        assertEquals(CandidateState(), clipboardStripOnly(strip.copy(isShowingRecentClipboard = false,
            associationCandidates = listOf("你好"))))
    }
    @Test fun idleEditorAndDirectEnglishStillDeleteNormally() {
        assertEquals(DeletionTarget.DOCUMENT, deletionTarget(false, false, false, false, false, false))
        assertEquals(DeletionTarget.ENGLISH, deletionTarget(false, false, false, true, false, true))
    }
}
