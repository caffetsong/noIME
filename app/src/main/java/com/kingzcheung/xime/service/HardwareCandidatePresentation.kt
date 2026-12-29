package com.kingzcheung.xime.service

/** Hardware and screen keyboards share candidate data and selection semantics. */
internal data class HardwareCandidatePresentation(
    val words: List<String>,
    val comments: List<String> = emptyList(),
    val association: Boolean = false,
    val hasPreviousPage: Boolean = false,
    val hasNextPage: Boolean = false,
) {
    // Suggestions belong to the draggable toolbar. Only active composition uses
    // the separate caret-following candidate window.
    val standaloneWords: List<String> get() = if (association) emptyList() else words

    /**
     * 「联想也显示在候选窗」打开时，联想和打字候选在同一个浮窗里，不在浮窗和工具条之间来回换位置
     * （B 站反馈 10-31，外接便携键盘）。默认关：联想仍在工具条。
     */
    fun windowWords(associationInWindow: Boolean): List<String> = if (associationInWindow) words else standaloneWords

    /**
     * The physical-keyboard toolbar numbers at most [HARDWARE_PAGE_SIZE] candidates. A longer engine
     * page is shown as consecutive windows; paging moves through them before turning the engine page.
     * [step] is how many of them the row actually shows in full: the rest of the page still lies ahead.
     */
    fun window(
        start: Int,
        step: Int = HARDWARE_PAGE_SIZE,
        balanceTail: Boolean = true,
    ): HardwareCandidatePresentation {
        val stride = step.coerceIn(1, HARDWARE_PAGE_SIZE)
        if (association || (start == 0 && words.size <= stride)) return this
        val remaining = (words.size - start).coerceAtLeast(0)
        val size = if (balanceTail) hardwareWindowSize(remaining, stride) else remaining.coerceAtMost(stride)
        return copy(words = words.drop(start).take(size),
            comments = comments.drop(start).take(size),
            hasPreviousPage = start > 0 || hasPreviousPage,
            hasNextPage = start + size < words.size || hasNextPage)
    }
}

/**
 * 一页引擎候选（默认 20 个）在工具条上分几组显示，每组放得下 [fit] 个。前面的组放满；只剩两组的量时
 * 两组平分：放得下 9 个时是 9、6、5，不再 9、9、2 那样最后一组空一大片（11-16 用户反馈，平板接蓝牙键盘输 yi）。
 * 第一组照旧放满：原来整页平分成 7、7、6，每打一个字候选条先按 10 个画满、量完缩成 7 个，宽度来回跳（用户 11-19）。
 */
internal fun hardwareWindowSize(remaining: Int, fit: Int): Int {
    if (remaining <= 0) return 0
    val f = fit.coerceIn(1, HARDWARE_PAGE_SIZE)
    if (remaining <= f) return remaining
    if (remaining >= 2 * f) return f
    return (remaining + 1) / 2
}

internal const val HARDWARE_PAGE_SIZE = 10

internal fun hardwareCandidatePresentation(
    state: CandidateState,
    english: Boolean,
    predictionPending: Boolean = false,
    associationLimit: Int = 10,
): HardwareCandidatePresentation {
    if (!english && (state.isComposing || state.inputText.isNotEmpty())) {
        return HardwareCandidatePresentation(state.candidates, state.candidateComments,
            hasPreviousPage = state.candidates.isNotEmpty() && state.hasPrevPage,
            hasNextPage = state.candidates.isNotEmpty() && state.hasNextPage)
    }
    // The shared state may still contain the previous association while the next
    // request runs. Hide its text and click targets only in the physical toolbar.
    if (state.isDeletionRecovery || (!english && predictionPending)) return HardwareCandidatePresentation(emptyList(), association = true)
    val words = if (state.showsTypedEnglishWord)
        listOf(state.pendingEnglishText) + state.associationCandidates
    else state.associationCandidates
    return HardwareCandidatePresentation(words.take(associationLimit.coerceAtLeast(0)), association = true)
}

/**
 * 连接实体键盘时，若当前界面根本没有激活真实可编辑输入框（`EditorInfo == null`、`InputConnection == null`
 * 或 `inputType` 为 `TYPE_NULL` 且宿主未带 `SHOW_EXPLICIT` 主动唤出键盘），输入法不弹出工具条也不拦截实体按键，
 * 直接将按键透传给宿主应用做键盘操作；应用显式请求输入法或内部搜索/翻译框除外。
 */
internal fun isHardwareNoEditorPassthrough(
    hasHardwareKeyboard: Boolean,
    inputType: Int,
    hasEditorInfo: Boolean,
    hasInputConnection: Boolean,
    isInputViewShown: Boolean,
    explicitShow: Boolean,
    internalTarget: Boolean,
): Boolean {
    if (!hasHardwareKeyboard || internalTarget) return false
    if (!hasEditorInfo || !hasInputConnection) return true
    if ((inputType and android.text.InputType.TYPE_MASK_CLASS) != android.text.InputType.TYPE_NULL) return false
    return !isInputViewShown && !explicitShow
}
