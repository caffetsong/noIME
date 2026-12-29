package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.keyboard.GestureAction
import com.kingzcheung.xime.rime.RimeComposition
import com.kingzcheung.xime.rime.RimeProcessResult
import com.kingzcheung.xime.viewmodel.SchemaSwitchUiState

/**
 * 键盘的全部回调。不常用的几类分在 [GlideCallbacks]、[T9Callbacks] 等小类里，这里留同名的转发属性，读的地方照旧
 * 写 `callbacks.onXxx`；构造时那几类要包在对应的小类里传（`clipboard = ClipboardCallbacks(onClipboardSelect = …)`）。
 *
 * 为什么拆：原来 146 个参数全在一个构造函数里，正式包里 R8 处理后这个构造函数用到 253 个寄存器，再加几个回调就过 256。
 * 带参数的方法过 256 个寄存器时 R8（AGP 9.1.0）会把 v256 写进只有 8 位寄存器号的指令，截成 v0，ART 校验失败、整个类
 * 加载不了（11-30 九键闪退就是这样）。这个类一加载不了所有键盘都打不开。新回调加进对应的小类，不要再往这里堆；
 * 哪一类都不合适就新开一个小类。
 */
data class KeyboardCallbacks(
    val onKeyPress: (String, Boolean) -> Unit,
    val onLetterNeighbors: ((String, String) -> Unit)? = null,
    val inputAdmissionTicket: () -> Long? = { 0L },
    val captureInputContext: () -> kotlin.coroutines.CoroutineContext = { kotlin.coroutines.EmptyCoroutineContext },
    val inputCommands: com.kingzcheung.xime.rime.InputCommandQueue? = null,
    val onKeyPressDown: ((String) -> Unit)? = null,
    val onKeyRelease: ((String) -> Unit)? = null,
    val onCandidateSelect: (Int) -> Unit,
    val onNextCandidate: (com.kingzcheung.xime.service.CandidateState) -> Unit = {},
    val onPreviousCandidate: (com.kingzcheung.xime.service.CandidateState) -> Unit = {},
    val onRetryRejectedCommit: () -> Unit = {},
    val onCancelRejectedCommit: () -> Unit = {},
    /** Validate the rendered list again when a tap or delayed deletion is delivered. */
    val isCandidateSnapshotCurrent: (com.kingzcheung.xime.service.CandidateState) -> Boolean = { true },
    val onAssociationSelect: ((Int) -> Unit)? = null,
    val onClearAssociation: (() -> Unit)? = null,
    val onToggleDarkMode: (() -> Unit)? = null,
    val onCommitText: ((String) -> Unit)? = null,
    /** 数字行点的字（和 [onCommitText] 同一条路，只是打着中文时数字先上屏候选，见 ImeTextCommit.literalSubmission）；null 时走 [onCommitText]。 */
    val onNumberRowText: ((String) -> Unit)? = null,
    val onDeleteText: ((Int) -> Unit)? = null,
    val onKeyboardResize: (() -> Unit)? = null,
    val onReloadConfig: (() -> Unit)? = null,
    val onSettings: (() -> Unit)? = null,
    val onSettingsPage: ((String) -> Unit)? = null,
    /** 菜单「打错了」：记下正在打的键和候选，打开「打错的句子」页。 */
    val onTypoReport: (() -> Unit)? = null,
    /** 菜单「录日志」：开始录；正在录时结束并打开「问题反馈」。 */
    val onFeedbackLog: (() -> Unit)? = null,
    val onSwitchSchema: ((String) -> Unit)? = null,
    /** 在「布局」一排点了布局：和 [onSwitchSchema] 一样换方案，但开着手写时回到键盘，不再重开手写。 */
    val onSwitchSchemaForLayout: ((String) -> Unit)? = null,
    val onHandwritingExpand: ((Boolean) -> Unit)? = null,
    val onHandwritingToggle: (() -> Unit)? = null,
    val onToggleSchemaSwitch: ((SchemaSwitchUiState) -> Unit)? = null,
    val onHideKeyboard: (() -> Unit)? = null,
    val onSwitchKeyboard: (() -> Unit)? = null,
    /** 引擎起不来时的基础键盘：文字直接上屏、删除回车发系统按键、「重试」马上再准备一次（12-13 P0 排查 R02）。 */
    val onBasicText: ((String) -> Unit)? = null,
    val onBasicKeyCode: ((Int) -> Unit)? = null,
    val onRetryEngine: (() -> Unit)? = null,
    /** 「正在准备」时点「先不换」：不等了，留在现在的键盘。 */
    val onCancelSchemePreparing: (() -> Unit)? = null,
    val onToolbarEditingAction: ((String) -> Unit)? = null,
    val onCommitImage: ((String) -> Unit)? = null,
    val onVoiceModeChange: ((Boolean) -> Unit)? = null,
    val onVoiceStickyToggle: (() -> Unit)? = null,
    val onVoiceHoldEnd: (() -> Unit)? = null,
    val onVoiceHoldCancel: (() -> Unit)? = null,
    val onPageDown: (() -> Unit)? = null,
    val onPageUp: (() -> Unit)? = null,
    val onCursorMove: ((Int) -> Unit)? = null,
    val onCursorMoveVertical: ((Int) -> Unit)? = null,
    val onGestureAction: ((GestureAction, String) -> Unit)? = null,
    val onUpdateToolbarButtons: ((List<String>) -> Unit)? = null,
    /** 工具栏与菜单同时更新：排列编辑器跨区拖动后一次保存。 */
    val onUpdateQuickActions: ((com.kingzcheung.xime.keyboard.QuickActionLayout) -> Unit)? = null,
    val onKeyboardModeChange: ((Boolean) -> Unit)? = null,
    val onDismissDeploying: (() -> Unit)? = null,
    /**
     * 切到语音/手写前调用。
     * 服务层负责上屏首位候选词或待确认英文，再由键盘层切换布局。
     */
    val onCommitCandidateBeforeModeChange: (() -> Unit)? = null,
    /** 打拼音时切到数字面板、按中/英键：按打的字母原样上屏（不上屏首选，Gboard 规则，用户 2026-10-24）。 */
    val onCommitTypedBeforeModeChange: (() -> Unit)? = null,
    /** 假名按序进入 Rime；变音仅修改仍在组合中的末尾编码。 */
    val onJapaneseKanaAction: ((JapaneseKanaAction) -> Unit)? = null,
    /** Explicit symbol categories commit the chosen glyph without width conversion. */
    val onCommitExactText: ((String) -> Unit)? = null,
    val onDeleteKaomoji: ((String?) -> String?)? = null,
    /** Create a gesture-local editor; its argument is the net number of characters to remove
     *  before the caret, or minus the number to remove after it (right swipe = forward delete). */
    val startDeleteDrag: (() -> DeleteDragSession)? = null,
    val isDeleteDragging: () -> Boolean = { false },
    val glide: GlideCallbacks = GlideCallbacks(),
    val t9: T9Callbacks = T9Callbacks(),
    val preeditEdit: PreeditEditCallbacks = PreeditEditCallbacks(),
    val candidateMenu: CandidateMenuCallbacks = CandidateMenuCallbacks(),
    val clipboard: ClipboardCallbacks = ClipboardCallbacks(),
    val toolPanel: ToolPanelCallbacks = ToolPanelCallbacks(),
    val floating: FloatingCallbacks = FloatingCallbacks(),
    val undo: UndoCallbacks = UndoCallbacks(),
) {
    // UndoCallbacks
    val startDeleteHold: (() -> DeleteHoldSession)? get() = undo.startDeleteHold
    val onUndoForget: (() -> Unit)? get() = undo.onUndoForget
    /** 左右滑走「已忘记…」那一行（12-11）：只收起提示，刚删的词库结果不动。 */
    val onDismissForgetUndo: (() -> Unit)? get() = undo.onDismissForgetUndo
    // GlideCallbacks
    val onGlideWord: ((List<com.kingzcheung.xime.glide.GlideCandidate>, (String) -> String) -> Unit)? get() = glide.onGlideWord
    val onGlideCode: ((String, List<String>, Long?) -> Unit)? get() = glide.onGlideCode
    val onT9GlideAlternatives: ((String, List<String>) -> Unit)? get() = glide.onT9GlideAlternatives
    val glidePreviewer: (() -> ((List<com.kingzcheung.xime.glide.GlideCandidate>, (String) -> String) -> GlideEnglishPreview)?)? get() = glide.glidePreviewer
    val onGlideEnglishPreview: ((GlideEnglishPreview, Long) -> Unit)? get() = glide.onGlideEnglishPreview
    val onGlidePreviewCode: ((String, Long, Int) -> Unit)? get() = glide.onGlidePreviewCode
    val onGlidePreviewText: ((String, Long) -> Unit)? get() = glide.onGlidePreviewText
    val onGlidePreviewEnd: (() -> Unit)? get() = glide.onGlidePreviewEnd
    val onGlidePreviewHold: (() -> Long?)? get() = glide.onGlidePreviewHold
    val onEnglishGlidePreviewHold: (() -> Long?)? get() = glide.onEnglishGlidePreviewHold
    val onGlidePreviewFinish: ((Long, Boolean) -> Unit)? get() = glide.onGlidePreviewFinish
    val t9GlideComposition: () -> String get() = glide.t9GlideComposition
    val glideLeftContext: () -> String? get() = glide.glideLeftContext
    val handwritingOutput: () -> ((String) -> String)? get() = glide.handwritingOutput
    // T9Callbacks
    val t9LeftContext: () -> String? get() = t9.t9LeftContext
    val onT9CommitIdleOne: (suspend () -> Boolean)? get() = t9.onT9CommitIdleOne
    val onT9ConsumeAuxDelete: (() -> Boolean)? get() = t9.onT9ConsumeAuxDelete
    val onT9UnconsumedDelete: (suspend (com.kingzcheung.xime.keyboard.RepeatInput?) -> Unit)? get() = t9.onT9UnconsumedDelete
    var onT9RefreshAfterPreeditEdit: (() -> Unit)?
        get() = t9.onT9RefreshAfterPreeditEdit
        set(value) { t9.onT9RefreshAfterPreeditEdit = value }
    val onT9ReplaceFullPinyin: ((String) -> Unit)? get() = t9.onT9ReplaceFullPinyin
    val onT9RightCommitUndone: ((Int) -> Unit)? get() = t9.onT9RightCommitUndone
    var onT9RightCandidateWillBeSelected: (suspend (String?, String?, Int, Long) -> Boolean?)?
        get() = t9.onT9RightCandidateWillBeSelected
        set(value) { t9.onT9RightCandidateWillBeSelected = value }
    val onT9SwitchAway: (() -> Unit)? get() = t9.onT9SwitchAway
    var onT9ForceSendToRime: (suspend () -> Unit)?
        get() = t9.onT9ForceSendToRime
        set(value) { t9.onT9ForceSendToRime = value }
    var onT9RunLiteralInput: ((suspend () -> Unit) -> Unit)?
        get() = t9.onT9RunLiteralInput
        set(value) { t9.onT9RunLiteralInput = value }
    var onT9CompositionCleared: (() -> Unit)?
        get() = t9.onT9CompositionCleared
        set(value) { t9.onT9CompositionCleared = value }
    var onFilterT9Candidates: ((List<String>, List<String>) -> Pair<List<String>, List<String>>)?
        get() = t9.onFilterT9Candidates
        set(value) { t9.onFilterT9Candidates = value }
    var onT9RefreshComposition: ((RimeComposition, List<com.kingzcheung.xime.service.T9CandidateInjection>) -> Unit)?
        get() = t9.onT9RefreshComposition
        set(value) { t9.onT9RefreshComposition = value }
    val onTCandidateTransform: ((RimeProcessResult) -> List<com.kingzcheung.xime.service.T9CandidateInjection>?)? get() = t9.onTCandidateTransform
    // PreeditEditCallbacks
    val onOpenPreeditEditor: (((com.kingzcheung.xime.rime.PinyinEditSession?) -> Unit) -> Unit)? get() = preeditEdit.onOpenPreeditEditor
    val onOpenSentenceEdit: ((Int, Int, Long, (com.kingzcheung.xime.service.SentenceEditSession?) -> Unit) -> Unit)? get() = preeditEdit.onOpenSentenceEdit
    val onSentenceCandidates: ((com.kingzcheung.xime.service.SentenceEditSession, String, List<com.kingzcheung.xime.rime.PinyinSyllableOption>, String, (com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidates) -> Unit) -> Unit)? get() = preeditEdit.onSentenceCandidates
    val onApplySentenceEdit: ((com.kingzcheung.xime.service.SentenceEditSession, List<com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate>, Boolean, (Boolean) -> Unit) -> Unit)? get() = preeditEdit.onApplySentenceEdit
    val onSentencePreview: ((com.kingzcheung.xime.service.SentenceEditSession, String) -> Unit)? get() = preeditEdit.onSentencePreview
    val onSentenceDragPreview: ((com.kingzcheung.xime.service.SentenceEditSession?) -> Unit)? get() = preeditEdit.onSentenceDragPreview
    val onEndSentencePreview: ((com.kingzcheung.xime.service.SentenceEditSession) -> Unit)? get() = preeditEdit.onEndSentencePreview
    var onDismissPreeditEditor: (() -> Unit)?
        get() = preeditEdit.onDismissPreeditEditor
        set(value) { preeditEdit.onDismissPreeditEditor = value }
    var onExitPreeditEditor: (() -> Unit)?
        get() = preeditEdit.onExitPreeditEditor
        set(value) { preeditEdit.onExitPreeditEditor = value }
    var onPreeditKeyInput: ((String) -> Boolean)?
        get() = preeditEdit.onPreeditKeyInput
        set(value) { preeditEdit.onPreeditKeyInput = value }
    var onConsumeStrokeDelete: (() -> Boolean)?
        get() = preeditEdit.onConsumeStrokeDelete
        set(value) { preeditEdit.onConsumeStrokeDelete = value }
    /** 笔画筛选开着时空格上屏筛出来的首选（#991）；返回 true 表示已处理。 */
    var onStrokeFilterSpace: (() -> Boolean)?
        get() = preeditEdit.onStrokeFilterSpace
        set(value) { preeditEdit.onStrokeFilterSpace = value }
    var onSentenceHorizontalDelete: (() -> Unit)?
        get() = preeditEdit.onSentenceHorizontalDelete
        set(value) { preeditEdit.onSentenceHorizontalDelete = value }
    var onPreeditCursorMove: ((String) -> Boolean)?
        get() = preeditEdit.onPreeditCursorMove
        set(value) { preeditEdit.onPreeditCursorMove = value }
    val onLivePreeditEdit: ((com.kingzcheung.xime.rime.PinyinEditSession, String?, Int?, String?, (com.kingzcheung.xime.rime.PinyinEditSession?) -> Unit) -> Unit)? get() = preeditEdit.onLivePreeditEdit
    val onRequestPinyinSyllables: ((Long, (com.kingzcheung.xime.rime.PinyinSyllableChoices?) -> Unit) -> Unit)? get() = preeditEdit.onRequestPinyinSyllables
    val onSelectPinyinSyllable: ((com.kingzcheung.xime.rime.PinyinSyllableChoices, Int, (com.kingzcheung.xime.rime.PinyinSyllableChoices?) -> Unit) -> Unit)? get() = preeditEdit.onSelectPinyinSyllable
    val onUndoPinyinSyllable: ((com.kingzcheung.xime.rime.PinyinSyllableChoices, () -> Unit, (com.kingzcheung.xime.rime.PinyinSyllableChoices?) -> Unit) -> Unit)? get() = preeditEdit.onUndoPinyinSyllable
    // CandidateMenuCallbacks
    val onCandidateDelete: ((Int) -> Unit)? get() = candidateMenu.onCandidateDelete
    val onGlobalCandidateSelect: ((Int) -> Unit)? get() = candidateMenu.onGlobalCandidateSelect
    val onGlobalCandidateDelete: ((Int) -> Unit)? get() = candidateMenu.onGlobalCandidateDelete
    val onAssociationDelete: ((String) -> Unit)? get() = candidateMenu.onAssociationDelete
    val onEmojiCandidateTone: ((Int, Boolean, String, String) -> Unit)? get() = candidateMenu.onEmojiCandidateTone
    val candidatePinState: (String) -> Boolean? get() = candidateMenu.candidatePinState
    val onCandidatePin: ((String, Boolean) -> Unit)? get() = candidateMenu.onCandidatePin
    val candidatePinPlaces: (String) -> IntArray? get() = candidateMenu.candidatePinPlaces
    val onCandidatePinAt: ((String, Int) -> Unit)? get() = candidateMenu.onCandidatePinAt
    val sentenceWords: (String) -> List<String>? get() = candidateMenu.sentenceWords
    val onReselectSentenceWord: ((List<String>, Int) -> Unit)? get() = candidateMenu.onReselectSentenceWord
    val onReselectSentenceRange: ((String, Int, Int) -> Unit)? get() = candidateMenu.onReselectSentenceRange
    val onRequestExpandedCandidates: (() -> Unit)? get() = candidateMenu.onRequestExpandedCandidates
    val onExtendCandidateStrip: (() -> Unit)? get() = candidateMenu.onExtendCandidateStrip
    val onSingleCharFilterOn: (() -> Unit)? get() = candidateMenu.onSingleCharFilterOn
    // ClipboardCallbacks
    val onClipboard: (() -> Unit)? get() = clipboard.onClipboard
    val onDismissClipboardPreview: (() -> Unit)? get() = clipboard.onDismissClipboardPreview
    val onDismissInlineSuggestions: (() -> Unit)? get() = clipboard.onDismissInlineSuggestions
    val onClipboardSelect: ((String) -> Unit)? get() = clipboard.onClipboardSelect
    val onClipboardPartSelect: ((String, String) -> Unit)? get() = clipboard.onClipboardPartSelect
    val onClipboardRecordCommitted: (() -> Unit)? get() = clipboard.onClipboardRecordCommitted
    val onClipboardImageSelect: ((com.kingzcheung.xime.clipboard.ClipboardImage) -> Unit)? get() = clipboard.onClipboardImageSelect
    val onClipboardImageShare: ((com.kingzcheung.xime.clipboard.ClipboardImage, String?) -> Unit)? get() = clipboard.onClipboardImageShare
    val onClipboardImageSystemPaste: (() -> Unit)? get() = clipboard.onClipboardImageSystemPaste
    val onExpandClipboardImages: (() -> Unit)? get() = clipboard.onExpandClipboardImages
    val onCollapseClipboardImages: (() -> Unit)? get() = clipboard.onCollapseClipboardImages
    val onClipboardSearchOpen: (() -> Unit)? get() = clipboard.onClipboardSearchOpen
    val onClipboardSearchClose: (() -> Unit)? get() = clipboard.onClipboardSearchClose
    val onClipboardSearchSubmit: (() -> Unit)? get() = clipboard.onClipboardSearchSubmit
    val onClipboardSearchSelect: ((String) -> Unit)? get() = clipboard.onClipboardSearchSelect
    val onClipboardSearchImageSelect: ((com.kingzcheung.xime.clipboard.ClipboardImage) -> Unit)? get() = clipboard.onClipboardSearchImageSelect
    val onEmojiSearchOpen: (() -> Unit)? get() = clipboard.onEmojiSearchOpen
    val onEmojiSearchSelect: ((String) -> Unit)? get() = clipboard.onEmojiSearchSelect
    val onClipboardTranslate: ((String) -> Unit)? get() = clipboard.onClipboardTranslate
    val clipboardTranslateAvailable: () -> Boolean get() = clipboard.clipboardTranslateAvailable
    val onClipboardTranslateCopy: ((String) -> Unit)? get() = clipboard.onClipboardTranslateCopy
    val onOpenTranslateSettings: (() -> Unit)? get() = clipboard.onOpenTranslateSettings
    val onClipboardPullRemote: (() -> Unit)? get() = clipboard.onClipboardPullRemote
    // ToolPanelCallbacks
    val onOpenToolPanel: ((pluginId: String) -> Unit)? get() = toolPanel.onOpenToolPanel
    val onToolPanelClose: (() -> Unit)? get() = toolPanel.onToolPanelClose
    val onToolPanelItemClick: ((com.kingzcheung.xime.plugin.core.api.PluginResultItem) -> Unit)? get() = toolPanel.onToolPanelItemClick
    val onToolPanelAction: ((actionId: String) -> Unit)? get() = toolPanel.onToolPanelAction
    val onToolPanelQuickOptions: (suspend (pluginId: String) -> com.kingzcheung.xime.keyboard.PressMenuOptions?)? get() = toolPanel.onToolPanelQuickOptions
    val onToolPanelQuickSelect: ((pluginId: String, key: String, option: String) -> Unit)? get() = toolPanel.onToolPanelQuickSelect
    val onToolPanelFocusChange: ((Boolean) -> Unit)? get() = toolPanel.onToolPanelFocusChange
    val onToolPanelTextChange: ((String) -> Unit)? get() = toolPanel.onToolPanelTextChange
    val onShowQuickSendForm: (() -> Unit)? get() = toolPanel.onShowQuickSendForm
    val onReviewOcrText: ((String) -> Unit)? get() = toolPanel.onReviewOcrText
    val onCommitOcrText: ((String) -> Unit)? get() = toolPanel.onCommitOcrText
    val onCloseOcrReview: (() -> Unit)? get() = toolPanel.onCloseOcrReview
    val canCommitOcrToHost: (() -> Boolean)? get() = toolPanel.canCommitOcrToHost
    val onHideQuickSendForm: (() -> Unit)? get() = toolPanel.onHideQuickSendForm
    val onQuickSendEditItem: ((Long, String, String) -> Unit)? get() = toolPanel.onQuickSendEditItem
    val onQuickSendFormFocusChange: ((Boolean) -> Unit)? get() = toolPanel.onQuickSendFormFocusChange
    val onQuickSendCodeFocusChange: ((Boolean) -> Unit)? get() = toolPanel.onQuickSendCodeFocusChange
    val onAddPersonalKaomoji: (() -> Unit)? get() = toolPanel.onAddPersonalKaomoji
    // FloatingCallbacks
    val onFloatingModeChange: ((Boolean) -> Unit)? get() = floating.onFloatingModeChange
    val onFloatingKeyboardDrag: ((dx: Float, dy: Float) -> Unit)? get() = floating.onFloatingKeyboardDrag
    val onFloatingKeyboardDragEnd: (() -> Unit)? get() = floating.onFloatingKeyboardDragEnd
    val onFloatingKeyboardRotate: ((degrees: Float) -> Unit)? get() = floating.onFloatingKeyboardRotate
    val onFloatingKeyboardResize: ((widthDp: Int, heightDp: Int, offsetXDp: Int, bottomOffsetDp: Int) -> Unit)? get() = floating.onFloatingKeyboardResize
    val onOneHandedToggle: (() -> Unit)? get() = floating.onOneHandedToggle
    val onOneHandedSwitchSide: (() -> Unit)? get() = floating.onOneHandedSwitchSide
    val onOneHandedExpand: (() -> Unit)? get() = floating.onOneHandedExpand
}

/** 滑行（英文、中文、九键）：识别结果、实时预览和排序用的上文。见 [KeyboardCallbacks]。 */
data class GlideCallbacks(
    /**
     * 英文滑行：识别出的候选（去撇号的小写写法和轨迹代价）与按 Shift 改大小写的规则；
     * 输入法按上下文（连着划时连同上一个词）选出上屏的词，其余作为可替换的英文候选。
     */
    val onGlideWord: ((List<com.kingzcheung.xime.glide.GlideCandidate>, (String) -> String) -> Unit)? = null,
    /** 中文滑行：识别出的一个词的编码（全拼或双拼），按点按同一路径接进当前编码；其后几个编码作候选栏里的备选。 */
    val onGlideCode: ((String, List<String>, Long?) -> Unit)? = null,
    /** 九键滑行：这一笔要打入的数字串和同一笔的备选词，在打入之前登记；候选栏在首选之后给出（#214）。 */
    val onT9GlideAlternatives: ((String, List<String>) -> Unit)? = null,
    /** 英文滑行实时预览：每笔开头取一次，返回按上下文算“现在抬手会上屏什么”的函数（可在后台线程调用）。 */
    val glidePreviewer: (() -> ((List<com.kingzcheung.xime.glide.GlideCandidate>, (String) -> String) -> GlideEnglishPreview)?)? = null,
    val onGlideEnglishPreview: ((GlideEnglishPreview, Long) -> Unit)? = null,
    val onGlidePreviewCode: ((String, Long, Int) -> Unit)? = null,
    val onGlidePreviewText: ((String, Long) -> Unit)? = null,
    val onGlidePreviewEnd: (() -> Unit)? = null,
    val onGlidePreviewHold: (() -> Long?)? = null,
    val onEnglishGlidePreviewHold: (() -> Long?)? = null,
    val onGlidePreviewFinish: ((Long, Boolean) -> Unit)? = null,
    /**
     * 九键滑行抬手时组合里已有的数字（先打 hua 再划 xing 时是 482）；分段上屏过一部分、不是纯数字、没在打字时为空。
     * 同一条线上的编码按它挑（[com.kingzcheung.xime.glide.T9Glide.preferJoint]）。
     */
    val t9GlideComposition: () -> String = { "" },
    /** 滑行（九键、中文 26 键）按前文排序用的上文：光标前已上屏的字，正在组合时再接上组合里排第一的那句；null 表示未知。 */
    val glideLeftContext: () -> String? = { null },
    /** 中文手写候选显示、上屏的写法：开着「繁體輸出」时是简转台湾正体，否则 null 原样（#1295；和前文一样，滑行、手写共用这一类）。 */
    val handwritingOutput: () -> ((String) -> String)? = { null },
    val onCalibratedGlide: ((String, List<String>, Long?, com.kingzcheung.xime.glide.GlideEndpoints?) -> Unit)? = null,
)

/** 九键控制器和服务层之间的往来。见 [KeyboardCallbacks]。 */
data class T9Callbacks(
    /** 九键组句和中文滑行选编码的上文：组合为空时光标前的已上屏文字；null 表示未知或正在组合。 */
    val t9LeftContext: () -> String? = { null },
    /** 在原按键队列里提交空闲状态的 1，返回 false 时仍按分词键处理。 */
    val onT9CommitIdleOne: (suspend () -> Boolean)? = null,
    /** 九键退格前先退当前末尾的辅助码（声调、笔画或引导态），返回 true 表示本次退格已消费。 */
    val onT9ConsumeAuxDelete: (() -> Boolean)? = null,
    val onT9UnconsumedDelete: (suspend (com.kingzcheung.xime.keyboard.RepeatInput?) -> Unit)? = null,
    var onT9RefreshAfterPreeditEdit: (() -> Unit)? = null,
    val onT9ReplaceFullPinyin: ((String) -> Unit)? = null,
    /**
     * 回退最近一次 T9 半提交：清除累积的半提交文本（及输入框中已上屏的文字）。
     * @param count 需回删的文本长度（由 C++ T9UndoManager 计算并消费）
     */
    val onT9RightCommitUndone: ((Int) -> Unit)? = null,
    /**
     * 右侧候选词即将被 RIME select 前同步通知 T9 控制器。
     * 返回 true 表示控制器判断输入序列已被该候选词完整消费。
     * @param pinyin RIME 候选词注释
     * @param text 候选词文本（可空），用于 C++ (comment, text) 双条件精确定位
     * @param textLength 候选词文字长度（汉字数），0 表示未知
     */
    var onT9RightCandidateWillBeSelected: (suspend (String?, String?, Int, Long) -> Boolean?)? = null,
    /**
     * T9 键盘切换离开（至数字/英文键盘）时调用。
     * 服务层负责提交首位候选词并清理 T9 状态。
     */
    val onT9SwitchAway: (() -> Unit)? = null,
    /**
     * 强制 T9 控制器重新发送当前 inputBuffer 到 RIME。
     * 用于右侧候选 partial commit 后，RIME composition 被清除需要重新构建。
     */
    var onT9ForceSendToRime: (suspend () -> Unit)? = null,
    /** 与普通九键触摸共用 FIFO，字面提交也等待之前的输入。 */
    var onT9RunLiteralInput: ((suspend () -> Unit) -> Unit)? = null,
    /** 引擎已在队列中清空，仅同步复位 T9 控制器显示状态。 */
    var onT9CompositionCleared: (() -> Unit)? = null,
    /**
     * T9 候选词过滤器。服务层在获取 RIME 候选词后调用，由键盘层根据
     * [com.kingzcheung.xime.rime.T9InputController.selectionHistory] 过滤不匹配的候选词。
     * @param candidates 候选词文本列表
     * @param comments 候选词拼音注释列表
     * @return 过滤后的 (候选词列表, 注释列表)
     */
    var onFilterT9Candidates: ((List<String>, List<String>) -> Pair<List<String>, List<String>>)? = null,
    /**
     * T9 键盘状态变更后通知服务层刷新 UI（候选区、preedit 等）。
     * 携带 flush 后一次取回的 composition，服务层直接应用，避免内部重复 getComposition。
     */
    var onT9RefreshComposition: ((RimeComposition, List<com.kingzcheung.xime.service.T9CandidateInjection>) -> Unit)? = null,
    /** T9 候选词变换（hotPath 插件能力）：T9 控制器后台取数后调用，
     *  返回带引擎锚点的插件候选注入列表（text 追加项），null/空 = 不干预。 */
    val onTCandidateTransform: ((RimeProcessResult) -> List<com.kingzcheung.xime.service.T9CandidateInjection>?)? = null,
)

/** 拼音条编辑、整句编辑、选音节。见 [KeyboardCallbacks]。 */
data class PreeditEditCallbacks(
    val onOpenPreeditEditor: (((com.kingzcheung.xime.rime.PinyinEditSession?) -> Unit) -> Unit)? = null,
    val onOpenSentenceEdit: ((Int, Int, Long, (com.kingzcheung.xime.service.SentenceEditSession?) -> Unit) -> Unit)? = null,
    val onSentenceCandidates: ((com.kingzcheung.xime.service.SentenceEditSession, String, List<com.kingzcheung.xime.rime.PinyinSyllableOption>, String, (com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidates) -> Unit) -> Unit)? = null,
    val onApplySentenceEdit: ((com.kingzcheung.xime.service.SentenceEditSession, List<com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate>, Boolean, (Boolean) -> Unit) -> Unit)? = null,
    val onSentencePreview: ((com.kingzcheung.xime.service.SentenceEditSession, String) -> Unit)? = null,
    val onSentenceDragPreview: ((com.kingzcheung.xime.service.SentenceEditSession?) -> Unit)? = null,
    val onEndSentencePreview: ((com.kingzcheung.xime.service.SentenceEditSession) -> Unit)? = null,
    /** Installed by the visible editor; the IME service consumes Back before hiding. */
    var onDismissPreeditEditor: (() -> Unit)? = null,
    /**
     * 用户自己关掉拼音编辑条（点 ×、返回键）：先把引擎光标放回编码末尾再关。只关不放回时，
     * 光标留在编码中间看不见，之后退格删的是光标前的字母、删到开头就没反应（12-06 平板 ni|hao）。
     * 选候选、九键左栏、下一项、滑行等照旧用 [onDismissPreeditEditor]，光标位置有意义。
     */
    var onExitPreeditEditor: (() -> Unit)? = null,
    var onPreeditKeyInput: ((String) -> Boolean)? = null,
    var onConsumeStrokeDelete: (() -> Boolean)? = null,
    var onStrokeFilterSpace: (() -> Boolean)? = null,
    var onSentenceHorizontalDelete: (() -> Unit)? = null,
    /** Touch cursor gestures can enter preedit editing; physical arrows never call this. */
    var onPreeditCursorMove: ((String) -> Boolean)? = null,
    val onLivePreeditEdit: ((com.kingzcheung.xime.rime.PinyinEditSession, String?, Int?, String?, (com.kingzcheung.xime.rime.PinyinEditSession?) -> Unit) -> Unit)? = null,
    val onRequestPinyinSyllables: ((Long, (com.kingzcheung.xime.rime.PinyinSyllableChoices?) -> Unit) -> Unit)? = null,
    val onSelectPinyinSyllable: ((com.kingzcheung.xime.rime.PinyinSyllableChoices, Int,
        (com.kingzcheung.xime.rime.PinyinSyllableChoices?) -> Unit) -> Unit)? = null,
    /** Takes back the last chosen syllable; the second lambda runs when nothing was taken back. */
    val onUndoPinyinSyllable: ((com.kingzcheung.xime.rime.PinyinSyllableChoices, () -> Unit,
        (com.kingzcheung.xime.rime.PinyinSyllableChoices?) -> Unit) -> Unit)? = null,
)

/** 撤回、撤销（12-07 长按优化）。见 [KeyboardCallbacks]。 */
data class UndoCallbacks(
    /** 删除键按住连删开始：返回的会话在松手时结束，这次删掉的字能下滑撤回。 */
    val startDeleteHold: (() -> DeleteHoldSession)? = null,
    /** 长按删除候选后键盘顶上的「撤销」：把刚删的放回。 */
    val onUndoForget: (() -> Unit)? = null,
    /** 左右滑走「已忘记…」那一行：只收起提示（和 3 秒到时、按键收起同一条路），词库结果不动。 */
    val onDismissForgetUndo: (() -> Unit)? = null,
)

/** 候选长按卡片（删除、固定、拆词重选）和候选展开页。见 [KeyboardCallbacks]。 */
data class CandidateMenuCallbacks(
    // 长按候选删除自造词：index 为候选栏显示索引（候选栏→服务层透传）
    val onCandidateDelete: ((Int) -> Unit)? = null,
    /**
     * 候选展开页点选（本地分页）：globalIndex 为跨页全量候选列表中的索引，
     * 服务层走 select_candidate 全局索引（区别于候选栏的当前页内索引）。
     */
    val onGlobalCandidateSelect: ((Int) -> Unit)? = null,
    /** Revalidate only a short tap when the rendered list has since been replaced. */
    val updatedTapIndex: (com.kingzcheung.xime.service.CandidateState, Int, Boolean) -> Int? = { _, _, _ -> null },
    /** 同上，另外接住「点的时候又打进了字母」：只给手指点候选用，空格不用，见 typedAheadTapIndex。 */
    val movedTapIndex: (com.kingzcheung.xime.service.CandidateState, Int, Boolean) -> Int? = updatedTapIndex,
    /** 候选展开页长按删除自造词：globalIndex 为跨页全量候选列表中的索引。 */
    val onGlobalCandidateDelete: ((Int) -> Unit)? = null,
    /** 长按联想词或英文补全词选「忘记」：word 为要忘掉的词。 */
    val onAssociationDelete: ((String) -> Unit)? = null,
    /**
     * 长按候选里的表情选了一个肤色：照常选这个候选（index；global 为真时是展开列表的全局索引），上屏时表情换成 toned
     * （原表情 base）。null＝不出肤色。
     */
    val onEmojiCandidateTone: ((index: Int, global: Boolean, base: String, toned: String) -> Unit)? = null,
    /** 长按卡片的「固定」：这个词在当前编码下是否已固定；null＝不能固定（不显示按钮）。 */
    val candidatePinState: (String) -> Boolean? = { null },
    /** 固定（true）或取消固定（false）当前编码下的这个词。 */
    val onCandidatePin: ((String, Boolean) -> Unit)? = null,
    /**
     * 长按卡片的位置：[固定在第几位（-1 没固定、0 排第一、N 第 N 位）, 现在排第几（0 没找到）]；
     * null＝不能固定。
     */
    val candidatePinPlaces: (String) -> IntArray? = { null },
    /** 固定在第 N 位：当前编码下这个词锁在这个位置，没固定的词照常学习。 */
    val onCandidatePinAt: ((String, Int) -> Unit)? = null,
    /** 长按首选时拆出的词：首选是引擎组出来的整句（两个词以上）才有，否则 null。 */
    val sentenceWords: (String) -> List<String>? = { null },
    /** 长按卡片里点了整句的第几个词：只重选这个词，前后的字不动。 */
    val onReselectSentenceWord: ((List<String>, Int) -> Unit)? = null,
    /** 九键首选上拖选了第 start 到 end 个字（首选、start、end）：从这里重选，见 [usesT9DragReselect]。 */
    val onReselectSentenceRange: ((String, Int, Int) -> Unit)? = null,
    /** 用户展开候选页时请求服务层拉取跨页全量候选（本地分页数据源）。 */
    val onRequestExpandedCandidates: (() -> Unit)? = null,
    /** 收起的候选栏滑到最后几个：服务层把展开列表接到候选栏后面。 */
    val onExtendCandidateStrip: (() -> Unit)? = null,
    /** 展开页已开「单字」且列表将尽时，服务层从当前引擎偏移继续读。 */
    val onSingleCharFilterOn: (() -> Unit)? = null,
)

/** 剪贴板面板、剪贴板搜索和表情搜索。见 [KeyboardCallbacks]。 */
data class ClipboardCallbacks(
    val onClipboard: (() -> Unit)? = null,
    val onDismissClipboardPreview: (() -> Unit)? = null,
    /** 密码框、账号框顶上自动填充建议栏的「<」：收起这次的建议，回到工具栏。 */
    val onDismissInlineSuggestions: (() -> Unit)? = null,
    val onClipboardSelect: ((String) -> Unit)? = null,
    /** 剪贴板分词面板里选好的几段上屏（text, 原来那条剪贴板）：按粘贴上屏，不算打字。 */
    val onClipboardPartSelect: ((String, String) -> Unit)? = null,
    /** A clipboard record (text or picture) was put into the text from the clipboard board. */
    val onClipboardRecordCommitted: (() -> Unit)? = null,
    val onClipboardImageSelect: ((com.kingzcheung.xime.clipboard.ClipboardImage) -> Unit)? = null,
    val onClipboardImageShare: ((com.kingzcheung.xime.clipboard.ClipboardImage, String?) -> Unit)? = null,
    val onClipboardImageSystemPaste: (() -> Unit)? = null,
    val onExpandClipboardImages: (() -> Unit)? = null,
    val onCollapseClipboardImages: (() -> Unit)? = null,
    /** Clipboard search bar: open (from the clipboard board), close, submit to the board, paste a result. */
    val onClipboardSearchOpen: (() -> Unit)? = null,
    val onClipboardSearchClose: (() -> Unit)? = null,
    val onClipboardSearchSubmit: (() -> Unit)? = null,
    val onClipboardSearchSelect: ((String) -> Unit)? = null,
    val onClipboardSearchImageSelect: ((com.kingzcheung.xime.clipboard.ClipboardImage) -> Unit)? = null,
    /** 表情搜索：同一个搜索框（打开、关闭、回车同剪贴板搜索），[onEmojiSearchSelect] 上屏点中的表情。 */
    val onEmojiSearchOpen: (() -> Unit)? = null,
    val onEmojiSearchSelect: ((String) -> Unit)? = null,
    /** 剪贴板长按「翻译」：打开输入法自带的独立翻译面板；[clipboardTranslateAvailable] 为 false 时菜单里没有这一项。 */
    val onClipboardTranslate: ((String) -> Unit)? = null,
    val clipboardTranslateAvailable: () -> Boolean = { true },
    /** 剪贴板翻译面板「复制」：把译文写入系统剪贴板并提示。 */
    val onClipboardTranslateCopy: ((String) -> Unit)? = null,
    /** 剪贴板翻译面板「配置在线接口 / 接口设置」：跳转到翻译接口设置页。 */
    val onOpenTranslateSettings: (() -> Unit)? = null,
    /**
     * 从剪贴板面板主动拉取远端剪贴板内容（仅剪贴板同步已启用时非空）。
     * 由剪贴板面板导航头的「拉取」按钮触发。
     */
    val onClipboardPullRemote: (() -> Unit)? = null,
)

/** 插件工具面板和快捷发送表单。见 [KeyboardCallbacks]。 */
data class ToolPanelCallbacks(
    /**
     * 插件工具栏按钮点击（manifest 声明的 action，如 open_panel）触发。
     * 宿主据此打开对应插件的通用面板。
     */
    val onOpenToolPanel: ((pluginId: String) -> Unit)? = null,
    /**
     * 通用工具面板关闭。
     */
    val onToolPanelClose: (() -> Unit)? = null,
    /**
     * 通用工具面板候选条目点击（AI 生成结果上屏，宿主处理选区替换/追加）。
     */
    val onToolPanelItemClick: ((com.kingzcheung.xime.plugin.core.api.PluginResultItem) -> Unit)? = null,
    /**
     * passive 纯展示面板的 action 节点点击（InfoPanel）：通知插件 actionId 并刷新面板数据。
     */
    val onToolPanelAction: ((actionId: String) -> Unit)? = null,
    /** 工具栏长按插件按钮：取插件给的长按列表（翻译的目标语言）；没有就是 null。 */
    val onToolPanelQuickOptions: (suspend (pluginId: String) -> com.kingzcheung.xime.keyboard.PressMenuOptions?)? = null,
    /** 长按列表里选了一项：翻译栏开着就换，没开就打开再换。 */
    val onToolPanelQuickSelect: ((pluginId: String, key: String, option: String) -> Unit)? = null,
    /**
     * 通用工具面板输入框焦点变化。
     */
    val onToolPanelFocusChange: ((Boolean) -> Unit)? = null,
    /** 翻译栏（display: live）里的字变了。 */
    val onToolPanelTextChange: ((String) -> Unit)? = null,
    val onShowQuickSendForm: (() -> Unit)? = null,
    val onReviewOcrText: ((String) -> Unit)? = null,
    /** 将拍照识别确认后的文本直接上屏到当前（或返回后的原外部）宿主输入框。 */
    val onCommitOcrText: ((String) -> Unit)? = null,
    /** 关闭拍照识别确认浮窗并收尾（不跳转剪贴板面板，同时结束透明宿主）。 */
    val onCloseOcrReview: (() -> Unit)? = null,
    /** 当前是否具备可直接上屏的目标宿主输入框。 */
    val canCommitOcrToHost: (() -> Boolean)? = null,
    val onHideQuickSendForm: (() -> Unit)? = null,
    val onQuickSendEditItem: ((Long, String, String) -> Unit)? = null,
    val onQuickSendFormFocusChange: ((Boolean) -> Unit)? = null,
    /** 快捷发送表单"触发编码"输入框焦点变化（决定按键输入路由到编码框）。 */
    val onQuickSendCodeFocusChange: ((Boolean) -> Unit)? = null,
    /** 打开「添加颜文字」键盘输入框，保存或取消后回到「颜文字 › 我的」。 */
    val onAddPersonalKaomoji: (() -> Unit)? = null,
)

/** 悬浮键盘：切换、拖动、旋转、改大小。见 [KeyboardCallbacks]。 */
data class FloatingCallbacks(
    val onFloatingModeChange: ((Boolean) -> Unit)? = null,
    val onFloatingKeyboardDrag: ((dx: Float, dy: Float) -> Unit)? = null,
    val onFloatingKeyboardDragEnd: (() -> Unit)? = null,
    /** 调节界面确认：保存新的悬浮旋转角（度）。位置随调节结果一起保存。 */
    val onFloatingKeyboardRotate: ((degrees: Float) -> Unit)? = null,
    /** 普通悬浮态拖四角角标松手：保存新的悬浮宽高与位置（不经过调节界面）。 */
    val onFloatingKeyboardResize: ((widthDp: Int, heightDp: Int, offsetXDp: Int, bottomOffsetDp: Int) -> Unit)? = null,
    val onOneHandedToggle: (() -> Unit)? = null,
    val onOneHandedSwitchSide: (() -> Unit)? = null,
    val onOneHandedExpand: (() -> Unit)? = null,
)
