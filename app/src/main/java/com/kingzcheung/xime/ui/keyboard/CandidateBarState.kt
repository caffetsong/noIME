package com.kingzcheung.xime.ui.keyboard

sealed interface CandidateBarState {

    data object Idle : CandidateBarState

    data class ChineseCandidates(
        val candidates: List<String> = emptyList(),
        val comments: List<String> = emptyList(),
        val inputText: String = "",
        val preeditText: String = "",
        val hasMore: Boolean = false,
        val associationCandidates: List<String> = emptyList(),
        val highlightIndex: Int = 0,
        val auxCodeLeading: Boolean = false,
    ) : CandidateBarState

    data class AssociationOnly(
        val candidates: List<String> = emptyList(),
        val comments: List<String> = emptyList(),
        val hasMore: Boolean = false,
        val highlightIndex: Int = -1,
        val deletionRecovery: Boolean = false,
    ) : CandidateBarState

    data class EnglishCandidates(
        val candidates: List<String> = emptyList(),
        val comments: List<String> = emptyList(),
        val pendingText: String = "",
    ) : CandidateBarState

    data class ClipboardDisplay(
        val candidates: List<String> = emptyList(),
        val smsVerificationCode: String? = null,
        val image: com.kingzcheung.xime.clipboard.ClipboardImage? = null,
        /** [candidates] 开头这几项是提取出来的链接、长数字，放在前面的短胶囊；0 时只有原文一个胶囊。 */
        val extractedCount: Int = 0,
    ) : CandidateBarState

    data class Calculator(
        val candidates: List<String> = emptyList(),
        val comments: List<String> = emptyList(),
        val expression: String = "",
        val result: String = "",
    ) : CandidateBarState

    companion object {
        /**
         * 栏里正摆着刚到的短信验证码，或刚复制的一串 4–8 位纯数字验证码：它比密码管理器的账号建议更急，
         * 先给它，不必先点「<」收起账号提示再选验证码（12-12 用户反馈）。点「<」收起剪贴板后照旧出账号建议。
         */
        fun verificationCodeFirst(state: CandidateBarState): Boolean {
            val display = state as? ClipboardDisplay ?: return false
            if (display.smsVerificationCode != null) return true
            return display.candidates.take(display.extractedCount + 1)
                .any { com.kingzcheung.xime.clipboard.VerificationCodeExtractor.isCode(it.trim()) }
        }

        /**
         * 候选栏右边出不出 ▾：所有语言、所有打法同一条规矩——打字候选不止一个或后面还有一页，联想（含英文等直接上屏的补全）
         * 不止一个。不许在别处按语言另开关（12-14 英文就是被单独关掉的），LanguageFeatureMatrixTest 按每种语言跑这条。
         */
        fun showsExpand(state: CandidateBarState): Boolean = when (state) {
            is ChineseCandidates -> state.hasMore || state.candidates.size > 1
            is AssociationOnly -> state.hasMore
            else -> false
        }

        /** 只留刚到的短信验证码，别的复制内容都不出；没有验证码就是空栏。 */
        fun smsCodeOnly(display: ClipboardDisplay): CandidateBarState =
            display.smsVerificationCode?.let { ClipboardDisplay(candidates = listOf(it), smsVerificationCode = it) } ?: Idle

        fun from(
            candidates: List<String>,
            candidateComments: List<String>,
            inputText: String,
            preeditText: String = "",
            isComposing: Boolean,
            associationCandidates: List<String>,
            isShowingRecentClipboard: Boolean,
            hasNextPage: Boolean,
            isCalculatorActive: Boolean = false,
            smsVerificationCode: String? = null,
            clipboardImage: com.kingzcheung.xime.clipboard.ClipboardImage? = null,
            clipboardExtractedCount: Int = 0,
            highlightIndex: Int = 0,
            hardwareHighlightIndex: Int? = null,
            associationHighlightIndex: Int? = null,
            deletionRecovery: Boolean = false,
            auxCodeLeading: Boolean = false,
        ): CandidateBarState {
            val hasCandidates = candidates.isNotEmpty()
            val hasAssociations = associationCandidates.isNotEmpty()
            val hasInput = inputText.isNotEmpty()
            return when {
                isShowingRecentClipboard && (hasCandidates || clipboardImage != null) ->
                    ClipboardDisplay(candidates = candidates, smsVerificationCode = smsVerificationCode, image = clipboardImage,
                        extractedCount = clipboardExtractedCount.coerceIn(0, candidates.size))
                isCalculatorActive && hasCandidates ->
                    Calculator(candidates = candidates, comments = candidateComments)
                isComposing && (hasCandidates || hasInput) ->
                    ChineseCandidates(
                        candidates = candidates,
                        comments = candidateComments,
                        inputText = inputText,
                        preeditText = preeditText,
                        hasMore = hasCandidates && hasNextPage,
                        associationCandidates = associationCandidates,
                        highlightIndex = hardwareHighlightIndex ?: highlightIndex,
                        auxCodeLeading = auxCodeLeading,
                    )
                !isComposing && !hasInput && hasAssociations && !hasCandidates ->
                    AssociationOnly(
                        candidates = associationCandidates,
                        // 不分中文、英文、别的语言：候选不止一个就有 ▾（12-14 他：英文展不开；以前英文补全单独关掉了 ▾）。
                        hasMore = !deletionRecovery && associationCandidates.size > 1,
                        deletionRecovery = deletionRecovery,
                        highlightIndex = hardwareHighlightIndex ?: associationHighlightIndex ?: -1,
                    )
                hasCandidates || hasInput ->
                    ChineseCandidates(
                        candidates = candidates,
                        comments = candidateComments,
                        inputText = inputText,
                        preeditText = preeditText,
                        hasMore = hasCandidates && hasNextPage,
                        highlightIndex = hardwareHighlightIndex ?: highlightIndex,
                    )
                else -> Idle
            }
        }
    }
}
