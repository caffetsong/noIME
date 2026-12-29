package com.kingzcheung.xime.service

internal enum class DeletionTarget { WAIT, COMPOSITION, ENGLISH, CANDIDATES, DOCUMENT }

/** UI can lag the engine. An unavailable engine is never evidence that the editor is idle. */
internal fun deletionTarget(engineComposing: Boolean?, uiComposing: Boolean, partialSegments: Boolean,
    pendingEnglish: Boolean, candidatesVisible: Boolean, predictionPending: Boolean): DeletionTarget = when {
    engineComposing == null -> DeletionTarget.WAIT
    engineComposing || uiComposing || partialSegments -> DeletionTarget.COMPOSITION
    pendingEnglish -> DeletionTarget.ENGLISH
    candidatesVisible || predictionPending -> DeletionTarget.CANDIDATES
    else -> DeletionTarget.DOCUMENT
}

/**
 * 长按退格把拼音删完就停，不接着删输入框里原有的字（fd790a91）。只有拼音（组合）算：收起联想词、剪贴板胶囊不算，
 * 否则刚上屏有联想时长按退格，第一下收起联想后整次长按就停了，一个字都不删（1.15.38 平板压力测试）。
 */
internal val DeletionTarget.consumesImeContent: Boolean get() = this == DeletionTarget.COMPOSITION

/**
 * 设置「退格直接删字」打开时，只有联想词（含在途的联想）挡着的那一下退格改成删字。
 * 剪贴板建议条不算挡退格的候选（#929）。
 */
internal fun DeletionTarget.skippingAssociation(enabled: Boolean, clipboardShown: Boolean): DeletionTarget =
    if (enabled && this == DeletionTarget.CANDIDATES && !clipboardShown) DeletionTarget.DOCUMENT else this

/**
 * 删字后候选栏该留下的：只有剪贴板建议条（条目、验证码、图片原样带着），别的候选清空。
 * 条没在显示时就是空状态。退格删的是输入框里的内容，不能顺手把条也删掉（#929）。
 */
internal fun clipboardStripOnly(state: CandidateState): CandidateState =
    if (!state.isShowingRecentClipboard) CandidateState()
    else CandidateState(
        candidates = state.candidates,
        candidateComments = state.candidateComments,
        isShowingRecentClipboard = true,
        clipboardImage = state.clipboardImage,
        clipboardExtractedCount = state.clipboardExtractedCount,
        smsVerificationCode = state.smsVerificationCode,
    )
