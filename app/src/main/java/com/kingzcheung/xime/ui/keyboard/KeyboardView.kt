package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.service.originalRemainingStart
import com.kingzcheung.xime.service.retypedOriginal
import com.kingzcheung.xime.service.reselectRange
import com.kingzcheung.xime.service.shownCode
import com.kingzcheung.xime.service.isSingleCharacter
import androidx.compose.ui.zIndex

import androidx.compose.ui.draw.drawWithContent
import com.kingzcheung.xime.util.InputLatencyTrace

import androidx.compose.ui.platform.testTag

import android.content.res.Configuration
import com.kingzcheung.xime.clipboard.ClipboardDraftSaveResult
import com.kingzcheung.xime.clipboard.ClipboardFormSubmission
import com.kingzcheung.xime.service.QuickSendFormEditTextHolder
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kingzcheung.xime.keyboard.textMainType
import com.kingzcheung.xime.keyboard.underlyingPage
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import com.kingzcheung.xime.rime.PinyinSyllableChoices
import com.kingzcheung.xime.rime.RimeProcessResult
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.keyboard.ToolbarButtonItem
import com.kingzcheung.xime.keyboard.QuickActionLayout
import com.kingzcheung.xime.keyboard.resolveToolbarButtonItem
import com.kingzcheung.xime.keyboard.holdOpensList
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.highlightedCandidateIndex
import com.kingzcheung.xime.service.shownPreedit
import com.kingzcheung.xime.service.focusedT9AssociationIndex
import com.kingzcheung.xime.service.usesT9CandidateNavigation
import com.kingzcheung.xime.service.showsTypedEnglishWord
import com.kingzcheung.xime.service.isDeletionRecovery
import com.kingzcheung.xime.service.isDigitPhraseList
import com.kingzcheung.xime.service.isFieldPhraseList
import com.kingzcheung.xime.service.ExpandedCandidatePager
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.gloss.CandidateGlossary
import com.kingzcheung.xime.ui.menubar.ClipboardView
import com.kingzcheung.xime.ui.menubar.SchemaListView
import com.kingzcheung.xime.ui.menubar.ToolbarCustomizeView
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.CyMotion
import com.kingzcheung.xime.ui.theme.keyboardBackground
import com.kingzcheung.xime.ui.theme.cySwapFadeIn
import com.kingzcheung.xime.util.FileLogger
import com.kingzcheung.xime.util.PermissionHelper
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import kotlin.math.abs
import kotlin.math.roundToInt

val LocalStretchFactor = compositionLocalOf { 1f }
val LocalSuppressCursorMove = compositionLocalOf { mutableStateOf(false) }
internal val LocalDeleteDrag = staticCompositionLocalOf<(() -> DeleteDragSession?)?> { null }
/** 删除键按住连删开始时调；松手后这次删掉的字能下滑撤回（12-07）。 */
internal val LocalDeleteHold = staticCompositionLocalOf<(() -> DeleteHoldSession?)?> { null }

/** 加载页多久没有进展（准备没换步、没写新文件）算卡住，给出「重新启动输入法」；和设置向导的超时一样长。 */
internal const val DEPLOY_STALL_MS = 180_000L

/** 加载页盖了多久算「比平时久」：自动显示停在哪一步的那一行并写日志（用户 12-08：一分钟没好就是哪里出问题了）。 */
internal const val DEPLOY_SLOW_MS = 60_000L

/** 这次加载页从什么时候盖上的（整个进程一份）：键盘收起再弹出、视图重建都不重新计时，撤掉时清零。 */
private var deployOverlaySince = 0L

/** How long startup may take before the loading panel shows "正在加载词库" and its progress bar. */
internal const val DEPLOY_NOTICE_DELAY_MS = 600L

/**
 * 首选上拖选改局部（PR #363）：26 键全拼和双拼都有（11-18 全拼也接上，原来只有双拼，全拼上找不到）；
 * 内置 14 键全拼、双拼也有（11-20：引擎按合并键编码对字，已能换词；按键换成合并键的大写代表字母，见 [sentenceEditKey]）。
 * 合并键布局里每个键点按只送一个小写字母的也有：乱序十七（PR #516）、自建的双字母合并键布局（十八键、二十键，we 键送 w）。
 * 12-07 群友（自建均匀十八键 + 自然码）：长按候选不能局部修改，开关开着也没用，是这里只放了每键一个字母的布局。
 * 引擎按同一套合并键拼写对字（和 14 键一样），改的时候按的键原样接到编码后面，不用换。
 * 九键、送大写或符号的导入布局等其它方案照旧用长按首选里的拆词重选，两种入口不同时出现。
 * 开不开由 [com.kingzcheung.xime.settings.LayoutFeatures] 按布局能力定（12-07 起），这里不再列布局名单：
 * 新建的布局只要按的键能原样接到编码后面，自动就有。
 */
internal fun usesSentenceDragEdit(profile: com.kingzcheung.xime.settings.InputProfile): Boolean =
    com.kingzcheung.xime.settings.LayoutTraits.of(profile.layout).let { traits ->
        traits.tap != com.kingzcheung.xime.settings.TapCode.DIGIT && com.kingzcheung.xime.settings.LayoutFeatures.supports(
            com.kingzcheung.xime.settings.LayoutFeature.SENTENCE_DRAG_EDIT, profile, traits)
    }

/**
 * 九键全拼：上拖单字用原句的字界和真实读音查同音字，不开第二个九键会话。
 * 横拖多字保留 11-20 的操作，从开头所在的词起重选，光标放到拖选最后一个字后面。
 * 和 26 键一样，有了拖选就不再出长按拆词。九键双拼的注释是全拼、对不上数字键数，不打开。
 */
internal fun usesT9DragReselect(profile: com.kingzcheung.xime.settings.InputProfile): Boolean =
    com.kingzcheung.xime.settings.LayoutTraits.of(profile.layout).let { traits ->
        traits.tap == com.kingzcheung.xime.settings.TapCode.DIGIT && com.kingzcheung.xime.settings.LayoutFeatures.supports(
            com.kingzcheung.xime.settings.LayoutFeature.SENTENCE_DRAG_EDIT, profile, traits)
    }

/**
 * 首选上拖选改局部默认开（11-24 他：「默认打开 你只能在6个字以上生效」；11-26 他：5 个字也要能改，门槛放到 5 个字），
 * 只给 5 个字以上的首选：更短的长按要能调词频、删词、固定位置，
 * 所以开关关着或首选不到 [SENTENCE_DRAG_MIN_CHARS] 个字时不接拖选，长按照旧出调词频的卡片，卡片上面那排分词点哪一段就从哪一段重选。
 */
internal const val SENTENCE_DRAG_MIN_CHARS = 5

internal fun sentenceDragApplies(firstCandidate: String?, enabled: Boolean): Boolean =
    enabled && (firstCandidate?.length ?: 0) >= SENTENCE_DRAG_MIN_CHARS

/**
 * 拖选改局部时按下的键接到编码后面的样子；不是编码键时为 null。26 键是小写字母；内置 14 键的合并键（qw）
 * 换成大写代表字母（Q），同打字时送给引擎的一样，l、m 和点选的单个字母照旧小写。
 */
internal fun sentenceEditKey(key: String, merged14: Boolean): String? = when {
    com.kingzcheung.xime.rime.MergedLetterInput.isGroup(key, merged14) -> key.first().uppercase()
    key.length == 1 && (key[0].lowercaseChar() in 'a'..'z' || key == ";" || key == "'") -> key.lowercase()
    else -> null
}

/**
 * 改局部时编码泡里的编码（见 [shownCode]）：合并键布局（14 键、自建十八键等）上原句那段换成读音，
 * 双拼按这个方案的双拼键对键数；「双拼编码显示全拼」开着时和编码条一样显示全拼。26 键照原样显示。
 */
internal fun sentenceShownCode(owner: com.kingzcheung.xime.service.SentenceEditSession, code: String, confirmedCode: String,
    profile: com.kingzcheung.xime.settings.InputProfile, ascii: Boolean, context: android.content.Context): String {
    if (ascii || profile.layout.kind != com.kingzcheung.xime.settings.LayoutKind.MERGED) return code
    val doublePinyin = profile.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN
    return owner.shownCode(code, confirmedCode, mergedKeys = true,
        keysOf = if (doublePinyin) ({ reading -> com.kingzcheung.xime.rime.doublePinyinReading(reading, owner.schema) }) else ({ reading -> reading }),
        fullPinyin = doublePinyin && !com.kingzcheung.xime.settings.SpellingPatches.doublePinyinRawPreedit(context))
}

/** Keep choices for the unconfirmed suffix when an earlier candidate is selected. */
internal fun remainingSentenceSyllables(
    selected: List<com.kingzcheung.xime.rime.PinyinSyllableOption>, consumed: Int,
): List<com.kingzcheung.xime.rime.PinyinSyllableOption> = selected
    .filter { it.start >= consumed }
    .map { it.copy(start = it.start - consumed, end = it.end - consumed) }

private class PendingSyllableEdit(val owner: PinyinSyllableChoices, var deletes: Int)

@Composable
fun KeyboardView(
    viewModel: KeyboardViewModel,
    state: KeyboardUiState,
    callbacks: KeyboardCallbacks,
    modifier: Modifier = Modifier,
    inlineSuggestions: List<*> = listOf<Any>(),
    resizeOverlay: (@Composable () -> Unit)? = null,
    onCardPositioned: (left: Int, top: Int, right: Int, bottom: Int) -> Unit = { _: Int, _: Int, _: Int, _: Int -> },
    /** 悬浮卡片外四角角标把手的热区（窗口坐标），宿主并进触摸区；角标没亮时为空表。 */
    onCornerHandlesPositioned: (List<android.graphics.Rect>) -> Unit = {},
    onSideControlsPositioned: (List<android.graphics.Rect>) -> Unit = {},
    candidateState: State<CandidateState> = remember { mutableStateOf(CandidateState()) },
    predictionTransition: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
    glideCandidatePreview: State<String> = remember { mutableStateOf("") },
    glideRimePreview: State<RimeProcessResult?> = remember { mutableStateOf(null) },
    glideEnglishPreview: State<GlideEnglishPreview?> = remember { mutableStateOf(null) },
    voiceAmplitudeState: State<Float> = remember { mutableFloatStateOf(0f) },
    voiceSpectrumState: State<FloatArray> = remember { mutableStateOf(FloatArray(16)) },
    /**
     * 非按键交互（符号/表情面板、菜单栏、候选栏按钮等）的振动钩子。
     * 按键本身的反馈走 onKeyPressDown 回调（服务层 FeedbackManager），
     * 此处只覆盖没有经过按键回调链路的点击交互，宿主按按键振动同款语义实现。
     */
    onHapticFeedback: (() -> Unit)? = null,
    /** 固定键盘底边的系统留白，与 Service 正常显示分支完全相同。 */
    fixedBottomInsetDp: Int = 0,
    fixedHeightRange: IntRange? = null,
    inputSessionManagedByHost: Boolean = false,
    /** Index in the displayed candidate source, including the expanded page's optional filter. */
    hardwareCandidateHighlight: Int? = null,
    /** Number shortcuts are useful only while a physical keyboard is connected. */
    hardwareKeyboardConnected: Boolean = false,
    /** Exact fixed-mode destination supplied by the service; absent means docking is unavailable. */
    dockTarget: KeyboardDockTarget? = null,
    onPreviewArrangePositioned: ((android.graphics.Rect) -> Unit)? = null,
    previewLetterLayout: Boolean = false,
    // Older hosts can discard the separate window touch region when the lock moves into the footer.
    onFloatingLockPositioned: ((android.graphics.Rect?) -> Unit)? = null,
) {
    if (onFloatingLockPositioned != null) {
        LaunchedEffect(onFloatingLockPositioned) { onFloatingLockPositioned(null) }
    }
    // 状态栏按钮走一次完整按键反馈，声音和振动均由用户设置控制。
    val toolbarFeedback = { callbacks.onKeyPressDown?.invoke("toolbar"); Unit }
    // Docking defaults also depend on reloaded gaps when the visible size stays unchanged.
    KeysConfigHelper.configVersion.collectAsStateWithLifecycle().value
    val pageKeyboardState by viewModel.keyboardState.collectAsStateWithLifecycle()
    // The host publishes language and scheme together. Navigation can still carry the previous
    // letter keyboard for a frame after a switch. Use the host for both key routing and rendering.
    val hostLetterLayout = inputSessionManagedByHost && state.currentSchemaId.isNotEmpty() &&
        (pageKeyboardState == KeyboardLayoutState.English || pageKeyboardState == KeyboardLayoutState.Chinese)
    val keyboardState = if (previewLetterLayout || hostLetterLayout) initialKeyboardLayoutState(state.isAsciiMode, state.currentSchemaId) else pageKeyboardState
    val pickedKaomoji = remember(state.inputSessionId) { ArrayDeque<String>() }
    val sessionPage by viewModel.page.collectAsStateWithLifecycle()
    val page = if (previewLetterLayout) KeyboardPage.Main(MainType.FULL) else sessionPage
    val underlyingPage = page.underlyingPage()
    val overlayVisibility = remember { MutableTransitionState(false) }
    overlayVisibility.targetState = page is KeyboardPage.Overlay
    val overlayVisible = overlayVisibility.currentState || overlayVisibility.targetState || !overlayVisibility.isIdle
    // The same host also retains the toolbar and panel throughout the closing animation.
    var retainedOverlay by remember { mutableStateOf<KeyboardPage.Overlay?>(null) }
    (page as? KeyboardPage.Overlay)?.let { if (retainedOverlay != it) retainedOverlay = it }
    val textLayout by viewModel.lastMainLayout.collectAsStateWithLifecycle()
    val candidatePageExpanded by viewModel.candidatePageExpanded.collectAsStateWithLifecycle()
    var candidatePageOpening by remember { mutableIntStateOf(0) }
    val candidateStripExtended by viewModel.candidateStripExtended.collectAsStateWithLifecycle()
    // 符号页与数字页同属键盘页：直接换页，不走工具覆盖层的揭幕动画，也不在动画期间吞掉点击。
    val symbolPageSwap = ((page as? KeyboardPage.Overlay) ?: retainedOverlay)?.route is OverlayRoute.Symbol
    val overlayReveal = rememberKeyboardPanelRevealState(page is KeyboardPage.Overlay, overlayVisibility,
        instant = symbolPageSwap)
    val candidateReveal = rememberKeyboardPanelRevealState(candidatePageExpanded)
    val singleCharFilter by viewModel.singleCharFilter.collectAsStateWithLifecycle()

    // 候选展开页自动收起：编码删空（无候选也无联想）时不留空页。
    // 展开态是候选栏的在位扩展（非 Overlay），删除实时更新页内候选，删空即回到键盘。
    CollapseEmptyCandidatePage(candidatePageExpanded, candidateState, callbacks.isDeleteDragging) {
        viewModel.setCandidatePageExpanded(false)
    }
    val viewState by viewModel.viewState.collectAsStateWithLifecycle()
    val isLandscape = if (state.isFloatingMode) false
        else LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    SideEffect {
        val isHandwriting = underlyingPage is KeyboardPage.Main && underlyingPage.type == MainType.HANDWRITING
        val active = isHandwriting || (
            (keyboardState is KeyboardLayoutState.Chinese || keyboardState is KeyboardLayoutState.Stroke || keyboardState is KeyboardLayoutState.T9Pinyin)
            && underlyingPage is KeyboardPage.Main && underlyingPage.type == MainType.FULL
        )
        if (!previewLetterLayout) callbacks.onKeyboardModeChange?.invoke(active)
    }

    val t9Controller = remember(viewModel) {
        viewModel.bindT9Controller(callbacks)
    }
    val nineFuzzyReadings = rememberNineKeyFuzzyReadings(state.currentSchemaId, state.inputProfile)
    SideEffect {
        viewModel.bindT9Controller(callbacks)
        t9Controller.fuzzyReadings = nineFuzzyReadings
    }

    LaunchedEffect(inputSessionManagedByHost, state.inputSessionId, state.t9ResetSignal) {
        // The service synchronizes before accepting input. A delayed effect from an old
        // composition must not roll that editor boundary back to an obsolete session.
        if (!inputSessionManagedByHost) viewModel.synchronizeInputSession(
            state.inputSessionId, state.t9ResetSignal, state.isAsciiMode, state.currentSchemaId
        )
    }

    LaunchedEffect(state.isAsciiMode, state.currentSchemaId, previewLetterLayout) {
        if (previewLetterLayout) return@LaunchedEffect
        FileLogger.i("XimeKeyboard", "AsciiModeChanged: isAsciiMode=${state.isAsciiMode}, schemaId=${state.currentSchemaId}, kb=$keyboardState, vs=$viewState, page=$page")
        viewModel.dispatch(
            KeyboardDispatchAction.AsciiModeChanged(state.isAsciiMode, state.currentSchemaId)
        )
    }

    // 键盘 ascii 同步点（attach/detach）：键盘上下文切换时，
    // 先保存离开键盘的记忆，再按进入键盘的记忆同步引擎。
    var lastAsciiContext by remember { mutableStateOf<AsciiKeyboardContext?>(null) }
    val inSettingsPreview = onPreviewArrangePositioned != null
    val arrangePreview = if (inSettingsPreview && (page as? KeyboardPage.Overlay)?.route == OverlayRoute.ToolbarCustomize)
        remember { ArrangePreviewBounds() } else null
    LaunchedEffect(viewState, inSettingsPreview) {
        val prevContext = lastAsciiContext
        val curContext = viewState.asciiContext()
        lastAsciiContext = curContext
        if (inSettingsPreview || prevContext == null || prevContext == curContext) return@LaunchedEffect
        viewModel.asciiStateMachine.saveMemory(prevContext, state.isAsciiMode)
        val target = viewModel.asciiStateMachine.targetFor(curContext, state.isAsciiMode)
        if (target != null) {
            FileLogger.i("XimeKeyboard", "ascii sync: ${prevContext.name}(${state.isAsciiMode}) -> ${curContext.name}($target)")
            callbacks.onKeyPress("ime_switch", false)
        }
    }

    LaunchedEffect(keyboardState) {
        FileLogger.i("XimeKeyboard", "keyboardState switched: $keyboardState, vs=$viewState, page=$page, ascii=${state.isAsciiMode}")
    }

    val kbShadow = KeysConfigHelper.getKeyboardShadow()
    val kbKey = KeysConfigHelper.getKeyboardKeyConfig()
    val palette = com.kingzcheung.xime.ui.theme.resolveKeyboardPalette(state.themeId, state.isDarkTheme)
    val keyboardBgColor = palette.background
    val keyBgColor = palette.key
    val keyTextColor = palette.text
    val accentColor = palette.accent
    val themeScheme = KeyboardThemes.getRenderingScheme(state.themeId)
    val themeSpecialKeyColor = KeyboardThemes.getSpecialKeyColor(state.themeId, state.isDarkTheme)
    // 悬浮拖动条颜色：键盘背景（渐变取各色平均，纯色取本色）与按键文字色各半，始终不透明。
    val floatingDragIndicatorColor = remember(themeScheme, state.isDarkTheme, keyboardBgColor, keyTextColor) {
        val bg = themeScheme.keyboardBackground
        val hexes = if (bg != null && bg.type == "gradient") (if (state.isDarkTheme) bg.colorsDark ?: bg.colors else bg.colors) else null
        val base = if (!hexes.isNullOrEmpty()) {
            val colors = hexes.map { Color(0xFF000000 or it) }
            Color(colors.map { it.red }.average().toFloat(), colors.map { it.green }.average().toFloat(),
                colors.map { it.blue }.average().toFloat())
        } else keyboardBgColor.copy(alpha = 1f)
        lerp(base, keyTextColor.copy(alpha = 1f), 0.5f)
    }
    val specialKeyBgColor = palette.function
    val specialKeyTextColor = palette.functionText
    val candidateTextColor = palette.candidateText
    val candidateSelectedTextColor = palette.selectedText
    val dividerColor = if (themeScheme.look != null) KeyboardThemes.getDividerColor(state.themeId, state.isDarkTheme)
        else if (state.isDarkTheme) androidx.compose.ui.graphics.Color(0xFF3C4043) else androidx.compose.ui.graphics.Color(0xFFDADCE0)

    val clipboardTab = (page as? KeyboardPage.Overlay)?.let {
        (it.route as? OverlayRoute.Clipboard)?.tab
    } ?: 0
    val footerDp = LocalConfiguration.current.floatingFooterHeightDp
    val screenW = LocalConfiguration.current.screenWidthDp
    val screenH = LocalConfiguration.current.screenHeightDp
    val wideFloating = !isT9Schema(state.currentSchemaId) && state.inputProfile.layout.kind != com.kingzcheung.xime.settings.LayoutKind.KANA_KEYPAD && keyboardState !is KeyboardLayoutState.Stroke
    val keyboardContext = androidx.compose.ui.platform.LocalContext.current
    val portraitHeight = SettingsPreferences.getKeyboardHeightDp(androidx.compose.ui.platform.LocalContext.current, false)
    // Service resolves normal geometry before sizing the IME window; expanded panels keep that width.
    val cardWidthDp = state.keyboardWidthDp.takeIf { it > 0 } ?: resolvedFloatingWidth(
        screenWidth = screenW,
        screenHeight = screenH,
        height = LocalClipboardPanelExpansion.current?.collapsedHeight ?: state.keyboardHeightDp,
        portraitHeight = portraitHeight,
        wide = wideFloating,
        overrideWidth = if (state.resizePreviewWidthDp > 0) state.resizePreviewWidthDp else state.floatingWidthDp,
    )
    val floatScaleFactor = if (state.isFloatingMode) cardWidthDp.toFloat() / screenW.toFloat() else 0.85f
    // 调节态不再读取 window 坐标，也不再依赖 onGloballyPositioned 回灌。
    // 预览矩形直接使用 KeyboardView 根容器的本地坐标；真实卡片、边框、命中共用这一份 Rect。
    val resizeActive = resizeOverlay != null
    val opacityEditingState = remember(resizeActive) { mutableStateOf(false) }
    val resizeControlDensity = LocalDensity.current
    val storedInputPreferences = rememberKeyboardInputPreferences(state.isDarkTheme)
    // 手机竖屏、屏幕太窄时分体自动用完整键盘：整个键盘（字母区、中缝、调节框）都按不分体排；
    // 转到够宽的方向、折叠屏展开（窗口跨折痕）再分开。存着的「分体键盘」不改。读折痕：开合时跟着重组。
    val splitFitsScreen = SplitKeyboardGeometry.fitsScreen(LocalConfiguration.current, KeyboardFoldState.fold)
    // 键上滑动按键盘选（他 12-13）：屏幕上是哪类键盘就只留那类键盘选的一种（这个布局单独设置过就用它自己的，切布局时算一次），下面所有按键代码读这一份（见 KeySlides）。
    // 数字、符号页、注音、假名、笔画键盘为 null：键上滑行、笔画筛选、键盘手写都关，角标照存着的方式；移光标除了假名九键都照旧能滑。
    val slideKeyboard = SlideKeyboard.of(state.inputProfile, state.isAsciiMode, keyboardState.isFullKeyboard)
    // 空格上的布局名换布局后淡出（他 12-13）：开关和布局矩阵都在这里定，空格键只看合出来的一个值。
    val spaceNameFade = storedInputPreferences.spaceNameFade && com.kingzcheung.xime.settings.LayoutFeatures.supports(
        com.kingzcheung.xime.settings.LayoutFeature.SPACE_NAME_FADE, state.inputProfile)
    val pageCursor = !keyboardState.isFullKeyboard || state.isAsciiMode ||
        com.kingzcheung.xime.settings.KeyDirection.LEFT !in com.kingzcheung.xime.settings.LayoutFeatures.baseInput(state.inputProfile).swipes
    val inputPreferences = remember(storedInputPreferences, splitFitsScreen, slideKeyboard, spaceNameFade, state.inputProfile, pageCursor) {
        (if (storedInputPreferences.splitKeyboardEnabled && !splitFitsScreen)
            storedInputPreferences.copy(splitKeyboardEnabled = false) else storedInputPreferences)
            .forSlideKeyboard(slideKeyboard, state.inputProfile, pageCursor).copy(spaceNameFade = spaceNameFade)
    }
    // 「ing 放在 Shift 键上」与「中排显示分号键」决定 26 键第二排补不补分号键；只由输入法自己的键盘交给 KeysConfigHelper（设置页的预览不改它）。
    LaunchedEffect(inputPreferences.doublePinyinSemicolonOnShift, inputPreferences.qwertySemicolonKey) {
        com.kingzcheung.xime.settings.KeysConfigHelper.setSemicolonOnShift(inputPreferences.doublePinyinSemicolonOnShift)
        com.kingzcheung.xime.settings.KeysConfigHelper.setQwertySemicolonKey(inputPreferences.qwertySemicolonKey)
    }
    // 英文长按弹出哪些分类（他 12-14）：同上，只由输入法自己的键盘交给 KeysConfigHelper，长按列表在那里按分类排。
    LaunchedEffect(inputPreferences.englishLongPress) {
        com.kingzcheung.xime.settings.KeysConfigHelper.setEnglishLongPress(inputPreferences.englishLongPress)
    }
    // 分体中缝：服务提供同一份测量，触摸区与玻璃模糊也据此避开中缝。
    val splitKeyboardGap = LocalSplitKeyboardGap.current ?: remember { SplitKeyboardGap() }
    val splitGapPreview = remember(resizeActive) { mutableStateOf<Float?>(null) }
    // 外侧边（dp）：调节中的预览；负数是「重置」回自动。
    val splitOuterPreview = remember(resizeActive) { mutableStateOf<Float?>(null) }
    // 面板或展开候选盖住字母键盘时，不能在它们上面挖出中缝。
    // 两半靠中缝的角和卡片外侧四角同一圆角：悬浮四角圆，固定看「顶部圆角」「底部圆角」（GitHub #78）。
    val splitCornerPx = with(LocalDensity.current) { FloatingKeyboardCardCorner.toPx() }
    val splitRoundedTop = rememberRoundedKeyboardTop()
    val splitRoundedBottom = rememberRoundedKeyboardBottom()
    SideEffect {
        splitKeyboardGap.updateExposed(!(candidatePageExpanded || overlayVisible))
        splitKeyboardGap.updateFilled(inputPreferences.fillBlankAreas)
        splitKeyboardGap.updateFooterHeight(with(resizeControlDensity) { state.bottomRowDp.dp.roundToPx().toFloat() })
        splitKeyboardGap.updateCorners(splitCornerPx, state.isFloatingMode || splitRoundedTop,
            state.isFloatingMode || splitRoundedBottom)
    }
    val keyboardLayerOpacity = state.keyboardOpacity
    val previewModifier = if (resizeOverlay != null && !state.isFloatingMode) Modifier.graphicsLayer {
        alpha = keyboardLayerOpacity
        compositingStrategy = CompositingStrategy.Offscreen
    } else Modifier
    // 动态背景：背景图换到最底下单独一层（KeyboardBackgroundMotionLayer），每帧只动这一层；面板或展开候选盖住键盘时钟停。
    val backgroundMotion = com.kingzcheung.xime.ui.theme.LocalKeyboardBackgroundMotion.current
        ?.takeIf { !state.handwritingExpanded }
    val backgroundImageSlot = remember(backgroundMotion != null) {
        if (backgroundMotion != null) com.kingzcheung.xime.ui.theme.BackgroundImageSlot() else null
    }
    if (backgroundMotion != null) SideEffect { backgroundMotion.covered = candidatePageExpanded || overlayVisible }
    // Compose background and keys into the same layer before applying opacity.
    // 动态背景开着：键盘本体单独一层。背景每动一帧，导航条、玻璃键这些按动态背景画的地方要重画，
    // 每次都会让整个界面的根重新录一遍；不在这层里时整块键盘（每个键的底、阴影）都跟着重录（11-23 平板：每帧主线程约 10 ms）。
    // 单独一层后根只录一句「画这一层」，这层本身不动就不重录。不改样子：没有透明度、不离屏。
    val motionIsolation = if (backgroundMotion != null) Modifier.graphicsLayer() else Modifier
    val contentModifier = if (state.handwritingExpanded) previewModifier else motionIsolation.then(previewModifier)
    // 背景单独一段：悬浮时在卡片里往下画到拖动条底（bleedBottomOut/In），整张卡片一张图。
    val contentPaint = if (state.handwritingExpanded) null else Modifier
        .keyboardBackground(themeScheme.keyboardBackground, state.isDarkTheme, keyboardBgColor,
            imageSlot = backgroundImageSlot)
        .splitGapCutout(splitKeyboardGap)
    val panelMaterial = Modifier.inheritKeyboardBackground(!state.handwritingExpanded)
    // 面板透出键盘本身的背景时（玻璃，或图片、渐变主题），面板下面的按键要挖掉；见 panelSeesKeyboardBackground。
    val panelsSeeKeyboardBackground = panelSeesKeyboardBackground(inputPreferences.frostedGlass.enabled,
        themeScheme.keyboardBackground)
    // 手写已移除：不再有全屏手写面板需要计算槽位，保留类型给既有分支判断。
    val handwritingOverlaySlot: com.kingzcheung.xime.ui.keyboard.HandwritingOverlaySlot? = null
    val floatingBottomClearance = remember(state.isFloatingMode) { mutableFloatStateOf(0f) }
    // 上拉变悬浮后接着跟手：换模式时这一层不变，由它接着读手指。
    val undockFollow = remember { KeyboardUndockFollow() }
    // 键缝动效的语音音量条：只交给光层一个取音量的函数，音量在光层里读，变了不重组键盘。没在听时是 0。
    val gapLightListening = androidx.compose.runtime.rememberUpdatedState(
        state.voiceRecognitionState == com.kingzcheung.xime.speech.RecognitionState.LISTENING)
    val gapLightVoice: () -> Float = remember(voiceAmplitudeState) {
        { if (gapLightListening.value) microphoneLevel(voiceAmplitudeState.value) else 0f }
    }
    val inlineMotionScope = rememberCoroutineScope()
    val inlineEditor = remember(state.inputSessionId) { InlineQuickActionEditor(inlineMotionScope) }
    var showInlineSaveHint by remember(state.inputSessionId) { mutableStateOf(false) }
    LaunchedEffect(inlineEditor.active) {
        showInlineSaveHint = inlineEditor.active
        if (inlineEditor.active) {
            kotlinx.coroutines.delay(2500)
            showInlineSaveHint = false
        }
    }
    LaunchedEffect(page) {
        if ((page as? KeyboardPage.Overlay)?.route != OverlayRoute.Menu && inlineEditor.active) inlineEditor.cancel()
    }
    // 设置里「在菜单里直接编辑」关着时，菜单右上角不出编辑按钮，和以前一样；编辑中被关掉就放弃这次编辑。
    val inlineEditingEnabled = rememberInlineQuickActionEditing()
    LaunchedEffect(inlineEditingEnabled) { if (!inlineEditingEnabled && inlineEditor.active) inlineEditor.cancel() }
    LaunchedEffect(
        state.isAsciiMode,
        state.currentSchemaId,
        state.inputProfile,
        state.inputSessionId,
        inputPreferences.englishSentenceCaps,
    ) {
        viewModel.requestAutoCapsRefresh()
    }
    LaunchedEffect(candidateState) {
        snapshotFlow { candidateState.value.isComposing to candidateState.value.pendingEnglishText.isEmpty() }
            .distinctUntilChanged()
            .collect { viewModel.requestAutoCapsRefresh() }
    }
    val punctuationFull = !state.isAsciiMode && !state.inputProfile.language.typesLettersDirectly && (state.schemaSwitches.firstOrNull { it.name == "full_shape" }?.currentIndex?.let { it == 1 }
        ?: SettingsPreferences.punctuationFullWidth(androidx.compose.ui.platform.LocalContext.current, true))
    // 打开了「跟随全角半角」的字母键角标按它换写法（KeysConfigHelper.getKeyGesture）；在画键之前更新。
    com.kingzcheung.xime.settings.KeysConfigHelper.cornerFullWidth = punctuationFull
    // 按住空格说话滑到右上角锁定：空格和键区右上角浮出的锁按钮共用这一份状态（SpaceVoiceLock）。
    val spaceVoiceLock = remember { SpaceVoiceLockState() }
    val handwritingBlocksHostDelete = remember { booleanArrayOf(false) }
    CompositionLocalProvider(
        LocalInlineQuickActionEditor provides inlineEditor,
        LocalSpaceVoiceLock provides spaceVoiceLock,
        LocalKeyGapLightVoice provides gapLightVoice,
        LocalKeyboardUndockFollow provides undockFollow,
        LocalKeyboardResizeOpacityEditing provides opacityEditingState.takeIf { resizeActive },
        LocalSplitKeyboardGap provides splitKeyboardGap,
        LocalDpPerMillimeter provides rememberDpPerMillimeter(),
        LocalSplitGapPreview provides splitGapPreview.takeIf { resizeActive },
        LocalSplitOuterPreview provides splitOuterPreview.takeIf { resizeActive },
        LocalSplitJoinMotion provides if (resizeActive) remember(state.isFloatingMode, screenW, screenH) {
            SplitJoinMotion()
        } else null,
        LocalFloatingBottomClearance provides if (state.isFloatingMode) floatingBottomClearance else null,
        com.kingzcheung.xime.ui.theme.LocalMaterialPalette provides
            com.kingzcheung.xime.ui.theme.MaterialPalette(keyboardBgColor, accentColor),
        LocalKeyboardExplicitWidth provides (state.keyboardWidthDp > 0 || (!state.isFloatingMode && (state.fixedWidthDp > 0 || resizeActive))),
        LocalModeSlotWeight provides if (
            page.textMainType() != MainType.HANDWRITING &&
            (textLayout is KeyboardLayoutState.Chinese || textLayout is KeyboardLayoutState.English) &&
            (state.isAsciiMode || state.inputProfile.layout.kind != com.kingzcheung.xime.settings.LayoutKind.KANA_KEYPAD) &&
            !(inputPreferences.splitKeyboardEnabled && supportsSplitKeyboard(state.currentSchemaId, state.isAsciiMode))
        ) 0.5f else 0.8f,
        LocalKeyCornerRadius provides kbKey.cornerRadius.dp,
        // 汉字按当前输入语言的写法画（见 inputTextLocaleTag）：注音按台湾字形（#371：大陆字形把 ㄧ 画成竖线），
        // 简体按大陆字形，日语、韩语各按自己的；日文系统上打中文不再是日本写法。系统字体没有那种字形时不变。
        androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.let { base ->
            inputTextLocaleTag(state.inputProfile.language, state.inputProfile.scheme, inputPreferences.traditionalOutput)
                ?.let { base.copy(localeList = remember(it) { androidx.compose.ui.text.intl.LocaleList(it) }) } ?: base
        },
        LocalTextModeLabel provides when {
            page.textMainType() == MainType.HANDWRITING -> state.inputProfile.language.displayName
            textLayout is KeyboardLayoutState.English -> "ABC"
            state.inputProfile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.KANA_KEYPAD ||
                com.kingzcheung.xime.service.JapaneseTyping.usesKanaCase(state.currentSchemaId, false) -> "あいう"
            else -> state.inputProfile.language.displayName
        },
        LocalKeyboardPunctuation provides if (state.isCalculatorMode &&
            state.inputProfile.language != com.kingzcheung.xime.settings.InputLanguage.JAPANESE) null else KeyboardPunctuation(
            // 全角/半角只作用于中文与日文：英文键盘（含不开 ascii 的英文单词方案）的键面提示与上滑标点保持半角
            full = punctuationFull,
            japanese = state.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.JAPANESE,
            chinese = !state.isAsciiMode && state.inputProfile.language.symbolsAsPrinted),
        LocalKeyboardInputPreferences provides inputPreferences,
        // 键盘手写活跃状态由下文实时写入，避免变更 CompositionLocal 导致整棵键盘重组。
        LocalDeleteDrag provides callbacks.startDeleteDrag.takeUnless {
            (page is KeyboardPage.Main && page.type == MainType.HANDWRITING) || !inputPreferences.swipeDistanceDelete
        }?.let { start -> { if (handwritingBlocksHostDelete[0]) null else start() } },
        LocalDeleteHold provides callbacks.startDeleteHold?.let { start ->
            { if (handwritingBlocksHostDelete[0]) null else start() }
        },
        com.kingzcheung.xime.ui.theme.LocalThemeLook provides themeScheme.look,
        LocalEnterKeyColors provides KeyboardKeyColors(
            KeyboardThemes.getEnterKeyColor(state.themeId, state.isDarkTheme),
            KeyboardThemes.getEnterKeyTextColor(state.themeId, state.isDarkTheme),
        ),
        LocalDeleteKeyColors provides KeyboardKeyColors(
            KeyboardThemes.getDeleteKeyColor(state.themeId, state.isDarkTheme),
            KeyboardThemes.getDeleteKeyTextColor(state.themeId, state.isDarkTheme),
        ),
        LocalFunctionKeyColors provides KeyboardKeyColors(specialKeyBgColor, specialKeyTextColor),
        LocalEnterKeyText provides state.enterKeyText,
        LocalEnterLongPressNewline provides callbacks.onGestureAction?.let { action ->
            { action(com.kingzcheung.xime.keyboard.GestureAction.COMMAND, com.kingzcheung.xime.keyboard.CtrlShortcuts.SHIFT_ENTER_COMMAND) }
        },
        LocalKeyboardInputActions provides KeyboardInputActions(
            englishLetters = state.isAsciiMode,
            onLetterSwipeAction = { action ->
                when {
                    action.startsWith("text:") -> callbacks.onCommitText?.invoke(action.removePrefix("text:"))
                    action == "clipboard" -> viewModel.showOverlay(OverlayRoute.Clipboard(0))
                    action == "expand_candidates" -> {
                        val cs = candidateState.value
                        if (viewModel.candidatePageExpanded.value || cs.candidates.isNotEmpty() || cs.associationCandidates.isNotEmpty()) {
                            viewModel.setCandidatePageExpanded(!viewModel.candidatePageExpanded.value)
                        }
                    }
                    action == "clear_composition" -> {
                        val cs = candidateState.value
                        if (cs.isComposing || cs.inputText.isNotEmpty() || cs.pendingEnglishText.isNotEmpty()) {
                            callbacks.onKeyPress("clear_composition", false)
                        } else {
                            callbacks.onClearAssociation?.invoke()
                        }
                    }
                    action == "hide_keyboard" -> callbacks.onHideKeyboard?.invoke()
                    else -> callbacks.onToolbarEditingAction?.invoke(action)
                }
            },
            onCursorMove = callbacks.onCursorMove,
            onCursorMoveVertical = callbacks.onCursorMoveVertical,
            // 开启「光标调整遮罩」（默认开）时压淡按键并居中显示「光标调整」图标；关闭时仅在空格键上提示。
            onCursorModeChange = {
                spaceVoiceLock.cursorActive = it
                if (it) callbacks.onPreeditCursorMove?.invoke("preedit_cursor:0")
            },
            onVoiceModeChange = callbacks.onVoiceModeChange,
            onVoiceToggle = callbacks.onVoiceStickyToggle,
            onVoiceHoldEnd = callbacks.onVoiceHoldEnd,
            onVoiceHoldCancel = callbacks.onVoiceHoldCancel,
            isSttEnabled = state.isSttEnabled,
            schemas = com.kingzcheung.xime.settings.InputModes.available(state.schemas),
            currentInputModeId = com.kingzcheung.xime.settings.InputModes.selectedId(state.currentSchemaId, state.isAsciiMode),
            fieldNativeModeId = state.currentSchemaId.takeIf { state.isAddressField },
            onSwitchSchema = callbacks.onSwitchSchema,
            onCommitText = callbacks.onCommitText,
            onCommitExactText = callbacks.onCommitExactText,
            isVoiceMode = state.isVoiceMode,
            voiceSticky = state.voiceSticky,
        ),
    ) {
    // 调节态的坐标宿主。Service 在“悬浮 + 调节”时把这一层扩成整个可用 IME 区域；
    // 因而这里的 (0,0) 就是卡片与调节框共同使用的唯一坐标原点。
    BoxWithConstraints(modifier = Modifier.undockFollowTracker(undockFollow).then(modifier).fillMaxSize()) {
        val hostWidthPx = with(resizeControlDensity) { maxWidth.toPx() }
        val hostHeightPx = with(resizeControlDensity) { maxHeight.toPx() }
        val dragBarPx = with(resizeControlDensity) { footerDp.dp.toPx() }

        val hostLandscape = screenW > screenH
        val hostHeightDp = maxHeight.value.roundToInt().coerceAtLeast(1)
        val heightFloorDp = rememberKeyboardHeightFloorDp()
        val fixedRange = fixedHeightRange ?: keyboardHeightBounds(screenH, hostLandscape, minHeightDp = heightFloorDp)
        val minBottomPx = state.floatingMinOffsetY.coerceAtLeast(0) * resizeControlDensity.density
        val normalFloatingRect = floatingCardRect(
            hostWidthPx = hostWidthPx,
            hostHeightPx = hostHeightPx,
            widthPx = (state.keyboardWidthDp.takeIf { it > 0 }?.toFloat()
                ?: (maxWidth.value * floatScaleFactor)) * resizeControlDensity.density,
            totalHeightPx = state.keyboardHeightDp * resizeControlDensity.density + dragBarPx,
            horizontalOffsetPx = state.floatingOffsetX * resizeControlDensity.density,
            bottomOffsetPx = state.floatingOffsetY * resizeControlDensity.density,
            minBottomInsetPx = minBottomPx,
        )
        // 转着的悬浮键盘按旋转规则摆的位置可能超出直角限位；调节从它真实所在的位置开始。
        val rotatedFloatingRect = if (state.isFloatingMode) floatingRotatedCardRect(hostWidthPx, hostHeightPx,
            normalFloatingRect.width, normalFloatingRect.height, state.floatingOffsetX.toFloat(),
            state.floatingOffsetY.toFloat(), state.floatingMinOffsetY.coerceAtLeast(0).toFloat(),
            state.floatingRotation, resizeControlDensity.density, footerDp) else null
        val seedPreviewRect = if (state.isFloatingMode) rotatedFloatingRect ?: normalFloatingRect else fixedKeyboardRect(
            hostWidthPx, hostHeightPx,
            state.keyboardHeightDp * resizeControlDensity.density,
            state.keyboardBottomPaddingDp.coerceAtLeast(0) * resizeControlDensity.density,
            fixedBottomInsetDp.coerceAtLeast(0) * resizeControlDensity.density,
            widthPx = (state.keyboardWidthDp.takeIf { it > 0 }
                ?: resolvedFixedKeyboardWidth(maxWidth.value.roundToInt(), state.fixedWidthDp)) * resizeControlDensity.density,
            horizontalOffsetPx = state.fixedOffsetX * resizeControlDensity.density,
            density = resizeControlDensity.density,
        )
        // 调节里关掉分体时退回的非分体位置：分体期间服务不改存着的宽度和水平位置（见 onGeometryChange），
        // 所以一进调节就是分体的也能退回原来的窄键盘。悬浮没存过宽度时为 null，保持原样。
        val nonSplitPreviewRect = if (state.isFloatingMode)
            (state.resizePreviewWidthDp.takeIf { it > 0 } ?: state.floatingWidthDp.takeIf { it > 0 })?.let { widthDp ->
                floatingCardRect(
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                    widthPx = widthDp * resizeControlDensity.density,
                    totalHeightPx = state.keyboardHeightDp * resizeControlDensity.density + dragBarPx,
                    horizontalOffsetPx = state.floatingOffsetX * resizeControlDensity.density,
                    bottomOffsetPx = state.floatingOffsetY * resizeControlDensity.density,
                    minBottomInsetPx = minBottomPx,
                )
            }
        else fixedKeyboardRect(
            hostWidthPx, hostHeightPx,
            state.keyboardHeightDp * resizeControlDensity.density,
            state.keyboardBottomPaddingDp.coerceAtLeast(0) * resizeControlDensity.density,
            fixedBottomInsetDp.coerceAtLeast(0) * resizeControlDensity.density,
            widthPx = resolvedFixedKeyboardWidth(maxWidth.value.roundToInt(), state.fixedWidthDp) * resizeControlDensity.density,
            horizontalOffsetPx = state.fixedOffsetX * resizeControlDensity.density,
            density = resizeControlDensity.density,
        )
        // 只在进入调节、切模式或视口变化时创建事务。主题/透明度/偏好监听不能重置它。
        val sessionKey = listOf(resizeActive, state.isFloatingMode, maxWidth, maxHeight, fixedBottomInsetDp,
            state.keyboardBottomPaddingDp)
        val initialPreviewRect = remember(sessionKey) { seedPreviewRect }
        val initialPadding = remember(sessionKey) { state.keyboardBottomPaddingDp }
        val resizePreviewRect = remember(sessionKey) { mutableStateOf(initialPreviewRect) }
        val previewPaddingDp = remember(sessionKey) { mutableIntStateOf(initialPadding) }
        // 调节界面里转动的角度：只在本次调节里改，确认才写回，取消即丢。
        val resizeRotation = remember(sessionKey) { mutableFloatStateOf(if (state.isFloatingMode) state.floatingRotation else 0f) }
        // 按钮栏已包含底部留白，各键盘页和展开候选不再各自留第二行。
        val renderedBottomPaddingDp = when {
            resizeActive && !state.isFloatingMode -> previewPaddingDp.intValue
            state.bottomRowDp > 0 -> 0
            else -> state.keyboardBottomPaddingDp
        }
        // 调节键盘时底部留白在被拖动改高度，不当移光标区。
        val bottomLiftCursorOn = inputPreferences.bottomLiftCursor && !resizeActive && !state.isFloatingMode

    FloatingKeyboardContainer(
        isFloatingMode = state.isFloatingMode,
        opacity = keyboardLayerOpacity,
        scaleFactor = floatScaleFactor,
        // KeyButton already fits text to the actual key bounds; do not shrink it again against the tablet screen.
        fontScaleFactor = 1f,
        offsetX = state.floatingOffsetX,
        offsetY = state.floatingOffsetY,
        minOffsetY = state.floatingMinOffsetY,
        availableHeightDp = state.floatingScreenHeightDp,
        // A floating card holds the search results and bar above its keys; without them in its height
        // the results squeezed the keys.
        contentHeightDp = state.keyboardHeightDp + clipboardSearchExtraHeight(
            state.isFloatingMode && state.clipboardSearchVisible, state.clipboardSearchResultsHeight,
            state.clipboardSearchInline) + state.preeditStripDp,
        temporaryExtraHeightDp = clipboardSearchExtraHeight(
            state.isFloatingMode && state.clipboardSearchVisible, state.clipboardSearchResultsHeight,
            state.clipboardSearchInline) + state.preeditStripDp,
        bottomContentPaddingDp = renderedBottomPaddingDp,
        bottomKeyClearance = floatingBottomClearance,
        fixedWidthDp = state.fixedWidthDp,
        fixedOffsetX = state.fixedOffsetX,
        resolvedWidthDp = state.keyboardWidthDp,
        dockTarget = dockTarget,
        backgroundColor = keyboardBgColor,
        dragIndicatorColor = floatingDragIndicatorColor,
        onDrag = { dx, dy -> callbacks.onFloatingKeyboardDrag?.invoke(dx, dy) },
        onDragEnd = { callbacks.onFloatingKeyboardDragEnd?.invoke() },
        onDock = { callbacks.onFloatingModeChange?.invoke(false) },
        // 固定键盘顶边的把手：往上拉变悬浮，和工具栏「悬浮」同一个切换。平板都有；手机上卡片比屏幕窄时也有
        // （横屏收窄居中、两边露出应用，看着就像悬浮，用户往上拽就该真的变悬浮，GitHub #155 等好几人当成悬浮）。
        onUndock = callbacks.onFloatingModeChange?.takeIf {
            val configuration = LocalConfiguration.current
            val cardWidthDp = state.keyboardWidthDp.takeIf { w -> w > 0 }
                ?: resolvedFixedKeyboardWidth(configuration.screenWidthDp, state.fixedWidthDp)
            !state.isFloatingMode && !resizeActive && !state.isHandwritingMode &&
                (configuration.smallestScreenWidthDp >= 600 || cardWidthDp < configuration.screenWidthDp - 1)
        }?.let { change -> { change(true) } },
        rotationDegrees = state.floatingRotation,
        previewRotationState = if (resizeActive && state.isFloatingMode) resizeRotation else null,
        previewRectState = if (resizeActive) resizePreviewRect else null,
        onCardPositioned = onCardPositioned,
        // 普通悬浮：亮着的四角角标拖动即调大小，点一下打开调节界面。剪贴板搜索临时撑高卡片时不调。
        onCornerResize = callbacks.onFloatingKeyboardResize?.takeIf {
            state.isFloatingMode && !resizeActive && !state.clipboardSearchVisible && !state.handwritingExpanded
        }?.let { save -> { g: ResizeGeometry -> save(g.widthDp, g.heightDp, g.horizontalOffsetDp, g.bottomOffsetDp) } },
        cornerResizeAspect = KeyboardAspectLimits.forLayout(state.inputProfile.layout.kind),
        cornerResizeHeightOnly = inputPreferences.splitKeyboardEnabled &&
            supportsSplitKeyboard(state.currentSchemaId, state.isAsciiMode),
        onCornerTap = callbacks.onKeyboardResize,
        onCornerHandlesPositioned = onCornerHandlesPositioned,
        onOneHandedSwitchSide = callbacks.onOneHandedSwitchSide,
        onOneHandedExpand = callbacks.onOneHandedExpand,
        onOneHandedResize = callbacks.onKeyboardResize,
        onOneHandedHaptic = onHapticFeedback,
        onSideControlsPositioned = onSideControlsPositioned,
        oneHandedAllowed = !state.handwritingExpanded &&
            !(inputPreferences.splitKeyboardEnabled && splitsFullWidth(state.currentSchemaId, state.isAsciiMode, state.isFloatingMode)),
        sidesFilled = inputPreferences.fillBlankAreas && !state.handwritingExpanded,
        unifiedSideBackdrop = if (!state.handwritingExpanded && backgroundMotion == null) {
            Modifier.keyboardBackground(themeScheme.keyboardBackground, state.isDarkTheme, keyboardBgColor,
                imageSlot = backgroundImageSlot)
        } else null,
        // 分体两半按屏幕对称：挖孔或横屏导航栏只在一边时，另一边也往里让同样多。
        symmetricSides = inputPreferences.splitKeyboardEnabled && !state.handwritingExpanded &&
            splitsFullWidth(state.currentSchemaId, state.isAsciiMode, state.isFloatingMode),
    ) {
        // 候选栏随键盘半速放大：按卡片实际尺寸算，调节尺寸时跟着预览走；剪贴板上拉和搜索时卡片临时变高，不跟。
        val barScaleFrozen = LocalClipboardPanelExpansion.current != null || state.clipboardSearchVisible
        // 翻译栏、工具面板是撑在键盘上面多出来的一截，卡片变高了按键没变大：候选栏不能跟着放大。以前开翻译栏时
        // 候选栏被放大一点、按键行被压矮往下挪（12-02 平板九键实测第一行下移 7 px，工具栏图标变大）。
        val toolPanelAboveDp = toolPanelExtraHeight(state.toolPanelVisible, state.toolPanelDisplay, state.toolPanelCompact)
        val candidateBarScaleState = remember {
            mutableFloatStateOf(candidateBarScale(
                (if (state.isFloatingMode) cardWidthDp else state.keyboardWidthDp.takeIf { it > 0 }
                    ?: state.fixedWidthDp.takeIf { it > 0 } ?: screenW).toFloat(),
                state.keyboardHeightDp.toFloat()))
        }
        // 「候选字大小」超过 22sp 时候选栏整条放大的倍数（11-22）；面板让开候选栏时要按放大后的高度算。
        val candidateZoom = candidateTextZoom(rememberCandidateTextSize())
        // 候选栏上面那一截的高度（翻译栏、工具面板、剪贴板搜索、拼音编辑条）；菜单等面板据此让开工具栏，见 belowCandidateBar。
        val aboveCandidateBarPx = remember { mutableIntStateOf(0) }
        val backgroundBleed = LocalFloatingBackgroundBleed.current?.takeIf { state.isFloatingMode }
        val bleedPx = if (contentPaint != null) backgroundBleed?.px ?: 0 else 0
        SideEffect { backgroundBleed?.consumed = contentPaint != null }
        // 手写笔画筛选已移除：候选页不再画笔迹。
        Box(modifier = Modifier.fillMaxSize().then(contentModifier)
            .then(if (contentPaint == null) Modifier else Modifier.bleedBottomOut(bleedPx).then(contentPaint).bleedBottomIn(bleedPx))
            .inlineQuickActionGestures(inlineEditor)
            .drawWithContent {
                drawContent()
            }.onSizeChanged { size ->
            if (!barScaleFrozen && size.width > 0 && size.height > 0) {
                candidateBarScaleState.floatValue = candidateBarScale(size.width / resizeControlDensity.density,
                    candidateBarScalePanelHeightDp(size.height / resizeControlDensity.density, renderedBottomPaddingDp + state.bottomRowDp, toolPanelAboveDp))
            }
        }) {
        if (backgroundMotion != null && backgroundImageSlot != null) {
            KeyboardBackgroundMotionLayer(backgroundImageSlot, backgroundMotion, splitKeyboardGap,
                glass = inputPreferences.frostedGlass.enabled, bleedPx = bleedPx)
        }
        // 长按候选删除自造词：确认覆盖层状态（键盘视图内渲染，不弹独立
        // 窗口——焦点型弹窗会抢焦点导致 IME 被系统收起）
        // 长按删除待确认项：词文本 + 确认后执行（候选栏/展开页共用同一确认覆盖层）
        // 换输入框、关掉再打开键盘或候选变化后，未确认的删除自动取消，避免回来后误点。
        var deletePending by remember(state.inputSessionId) { mutableStateOf<DeletePendingWord?>(null) }
        // 候选变化就取消待确认的删除。用观察代替把候选状态当 remember 的 key：在这一层读候选状态，
        // 每按一个键都会让整块键盘重组（1.12.36 实测每键约 30 帧）。
        LaunchedEffect(state.inputSessionId) {
            snapshotFlow { candidateState.value.engineRevision to candidateState.value.inputText }
                .drop(1).collect { deletePending = null }
        }
        var preeditEditSession by remember(state.inputSessionId, state.currentSchemaId, state.isAsciiMode) {
            mutableStateOf<com.kingzcheung.xime.rime.PinyinEditSession?>(null)
        }
        // 放在笔画筛选前面：划笔画时要看是不是在改句子里的词（addCandidateStroke）。
        var sentenceEdit by remember(state.inputSessionId, state.currentSchemaId, state.isAsciiMode) {
            mutableStateOf<com.kingzcheung.xime.service.SentenceEditSession?>(null)
        }
        val strokeTable = rememberCandidateStrokeTable()
        var strokeCode by remember(state.inputSessionId, state.currentSchemaId) { mutableStateOf("") }
        var strokeWindow by remember { mutableStateOf(false) }
        var strokeDrawing by remember { mutableStateOf(false) }
        var strokeRevision by remember { mutableIntStateOf(0) }
        fun clearCandidateStroke() { strokeCode = ""; strokeWindow = false }
        fun addCandidateStroke(code: Char) {
            // 12-13（GitHub 991，他：两套笔画筛选要统一）：正在打拼音时，键盘上划的笔画、展开页笔画行点的笔画都交给引擎，
            // 和「辅」小键盘的笔画是同一条条件：整句候选都筛，空格上屏的是筛过的，退格一笔一笔退。
            // 只剩联想词（已上屏）或在改句子里某个词时，没有引擎输入可挂，照旧在界面上筛眼前这几个词。
            if (candidateState.value.isComposing && sentenceEdit == null) {
                callbacks.onKeyPress(com.kingzcheung.xime.service.AuxCodeController.STROKE_FILTER_PREFIX + code.lowercaseChar(), false)
                return
            }
            if (strokeTable == null) return
            strokeCode += code
            strokeWindow = true
            strokeRevision++
            val current = candidateState.value
            if (!candidatePageExpanded && current.isComposing && current.hasNextPage &&
                !current.hasPrevPage && current.candidateFocus == null) {
                viewModel.setCandidateStripExtended(true)
                callbacks.onExtendCandidateStrip?.invoke()
            }
        }
        LaunchedEffect(strokeRevision, strokeDrawing) {
            if (strokeWindow && !strokeDrawing) { kotlinx.coroutines.delay(1000); strokeWindow = false }
        }
        LaunchedEffect(inputPreferences.auxCodeStroke, inputPreferences.strokeAssistSlideActive, state.inputSessionId, state.currentSchemaId) {
            if (!inputPreferences.auxCodeStroke && !inputPreferences.strokeAssistSlideActive) {
                strokeCode = ""
                strokeWindow = false
            }
        }
        LaunchedEffect(state.inputSessionId) {
            snapshotFlow { candidateState.value.inputText to candidateState.value.associationCandidates }
                .drop(1).collect { strokeCode = ""; strokeWindow = false }
        }
        // 拖选范围只给拼音条读：把 State 本身交下去，拖动每换一个字只重绘拼音条，不重绘整块键盘（1.15.100 放大镜卡）。
        val sentenceDragOwnerState = remember { mutableStateOf<com.kingzcheung.xime.service.SentenceEditSession?>(null) }
        var sentenceDragOwner by sentenceDragOwnerState
        var sentenceDragRange by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var sentenceDragRequest by remember { mutableIntStateOf(0) }
        var sentenceDragLoading by remember { mutableStateOf(false) }
        fun showSentenceDrag(owner: com.kingzcheung.xime.service.SentenceEditSession) {
            val range = sentenceDragRange ?: return
            val current = candidateState.value
            if (current.engineRevision != owner.snapshot.revision || current.candidates.firstOrNull() != owner.snapshot.sentence ||
                range.first < 0 || range.first >= range.second || range.second >= owner.snapshot.boundaries.size) return
            val next = owner.copy(start = range.first, end = range.second)
            sentenceDragOwner = next
            callbacks.onSentenceDragPreview?.invoke(next)
        }
        fun updateSentenceDrag(start: Int, end: Int, revision: Long) {
            sentenceDragRange = start to end
            val owner = sentenceDragOwner
            if (owner != null) { showSentenceDrag(owner); return }
            if (sentenceDragLoading) return
            sentenceDragLoading = true
            val request = ++sentenceDragRequest
            callbacks.onOpenSentenceEdit?.invoke(start, end, revision) { result ->
                if (request == sentenceDragRequest) {
                    sentenceDragLoading = false
                    if (result != null && sentenceDragRange != null) showSentenceDrag(result)
                }
            } ?: run { sentenceDragLoading = false }
        }
        fun endSentenceDrag() {
            sentenceDragRequest++
            sentenceDragLoading = false
            sentenceDragRange = null
            sentenceDragOwner = null
            callbacks.onSentenceDragPreview?.invoke(null)
        }
        var sentenceCode by remember { mutableStateOf("") }
        var sentenceWord by remember { mutableStateOf("") }
        var sentenceWordCode by remember { mutableStateOf("") }
        var sentenceConfirmed by remember { mutableStateOf(emptyList<com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate>()) }
        LaunchedEffect(sentenceEdit, sentenceCode) { clearCandidateStroke() }
        var sentenceWords by remember { mutableStateOf(emptyList<com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate>()) }
        var sentenceWordsCode by remember { mutableStateOf<String?>(null) }
        var sentenceWordsSelection by remember { mutableStateOf(emptyList<com.kingzcheung.xime.rime.PinyinSyllableOption>()) }
        var sentenceOptions by remember { mutableStateOf(emptyList<com.kingzcheung.xime.rime.PinyinSyllableOption>()) }
        var sentenceSelected by remember { mutableStateOf(emptyList<com.kingzcheung.xime.rime.PinyinSyllableOption>()) }
        var sentenceChoicesCode by remember { mutableStateOf("") }
        var sentenceReplaceOnType by remember { mutableStateOf(false) }
        var sentenceJustSelected by remember { mutableStateOf(false) }
        var sentenceRequest by remember { mutableIntStateOf(0) }
        var sentenceApplying by remember { mutableStateOf(false) }
        fun sentenceReplacement(owner: com.kingzcheung.xime.service.SentenceEditSession): String =
            if (sentenceConfirmed.isNotEmpty()) sentenceConfirmed.joinToString("") { it.text } + sentenceWord
            else if (sentenceCode.isEmpty()) "" else sentenceWord.ifEmpty {
                if (sentenceCode == owner.originalCode) owner.originalWord else ""
            }
        val sentenceContext = LocalContext.current
        fun refreshSentenceWords(owner: com.kingzcheung.xime.service.SentenceEditSession) {
            val code = sentenceCode
            if (sentenceChoicesCode != code) {
                sentenceChoicesCode = code
                sentenceSelected = emptyList()
            }
            val selected = sentenceSelected
            // Typing or deleting clears sentenceWordCode. Restore the original
            // synchronously so Space cannot race a lookup or accept a stale prefix.
            val original = owner.retypedOriginal(code, sentenceConfirmed.isNotEmpty(), selected.isNotEmpty())
            if (original != null) {
                sentenceWord = original.text
                sentenceWordCode = original.code
            }
            val request = ++sentenceRequest
            callbacks.onSentenceCandidates?.invoke(owner, code, selected, sentenceConfirmed.joinToString("") { it.code }) { result ->
                if (sentenceEdit === owner && request == sentenceRequest) {
                    sentenceWords = result.words
                    sentenceWordsCode = code
                    sentenceWordsSelection = selected
                    sentenceOptions = result.options
                    if (original == null) {
                        val preferred = result.words.firstOrNull { it.code == code } ?: result.words.firstOrNull()
                        sentenceWord = preferred?.text.orEmpty()
                        sentenceWordCode = preferred?.code.orEmpty()
                    }
                }
            }
        }
        fun closeSentenceEdit() {
            sentenceEdit?.let { callbacks.onEndSentencePreview?.invoke(it) }
            clearCandidateStroke()
            sentenceEdit = null
            callbacks.onSentenceHorizontalDelete = null
            sentenceWords = emptyList()
            sentenceWordsCode = null
            sentenceWordsSelection = emptyList()
            sentenceConfirmed = emptyList()
            sentenceOptions = emptyList()
            sentenceSelected = emptyList()
            sentenceChoicesCode = ""
            sentenceJustSelected = false
            sentenceRequest++
            sentenceApplying = false
        }
        fun previewSentenceCode(owner: com.kingzcheung.xime.service.SentenceEditSession) {
            callbacks.onSentencePreview?.invoke(owner, sentenceConfirmed.joinToString("") { it.code } + sentenceCode)
        }
        fun finishSentenceEdit(commit: Boolean, segments: List<com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate>) {
            val owner = sentenceEdit ?: return
            if (sentenceApplying) return
            val code = segments.joinToString("") { it.code }
            val word = segments.joinToString("") { it.text }
            if (owner.t9SameReading && candidateState.value.let { it.engineRevision != owner.snapshot.revision ||
                    it.candidates.firstOrNull() != owner.snapshot.sentence }) {
                closeSentenceEdit()
                viewModel.setCandidatePageExpanded(false)
                return
            }
            if (code == owner.originalCode && word == owner.originalWord) {
                closeSentenceEdit()
                viewModel.setCandidatePageExpanded(false)
                if (commit) callbacks.onCandidateSelect(0)
                return
            }
            sentenceApplying = true
            callbacks.onApplySentenceEdit?.invoke(owner, segments, commit) { success ->
                if (sentenceEdit === owner) {
                    sentenceApplying = false
                    if (success) { closeSentenceEdit(); viewModel.setCandidatePageExpanded(false) }
                    else android.widget.Toast.makeText(sentenceContext, "选词状态已变化，请重试", android.widget.Toast.LENGTH_SHORT).show()
                }
            } ?: run { sentenceApplying = false }
        }
        fun selectSentenceCandidate(candidate: com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate, commit: Boolean = false) {
            val owner = sentenceEdit ?: return
            if (sentenceApplying || candidate.code.isEmpty() || !sentenceCode.startsWith(candidate.code)) return
            clearCandidateStroke()
            if (owner.t9SameReading) {
                if (candidate.code != owner.originalCode || candidate.text.length != 1) return
                // A tap previews the whole sentence. Cancel/delete still leaves
                // the original T9 buffer, undo history and learning untouched.
                if (commit) finishSentenceEdit(true, listOf(candidate))
                else {
                    sentenceWord = candidate.text
                    sentenceWordCode = candidate.code
                }
                return
            }
            val segments = sentenceConfirmed + candidate
            val remaining = sentenceCode.drop(candidate.code.length).trimStart('\'')
            if (remaining.isEmpty()) {
                finishSentenceEdit(commit, segments)
            } else {
                val previousWord = sentenceWord
                val originalSuffix = owner.originalRemainingStart(remaining, segments.joinToString("") { it.code })
                    ?.let { owner.snapshot.sentence.substring(it, owner.end) }.orEmpty()
                val consumed = sentenceCode.length - remaining.length
                sentenceSelected = remainingSentenceSyllables(sentenceSelected, consumed)
                sentenceChoicesCode = remaining
                sentenceConfirmed = segments
                sentenceJustSelected = true
                sentenceCode = remaining
                sentenceWord = if (previousWord.startsWith(candidate.text)) previousWord.drop(candidate.text.length) else originalSuffix
                sentenceWordCode = ""
                sentenceReplaceOnType = false
                previewSentenceCode(owner)
                refreshSentenceWords(owner)
            }
        }
        fun applySentenceEdit(commit: Boolean) {
            if (sentenceApplying) return
            val owner = sentenceEdit ?: return
            // 选了前半、后半还是原来的字（候选栏上显示的就是原来的字）：按原来的字逐字确认。以前这时回车、空格什么都不做。
            // 回车只确认修改、回到候选，不上屏（他 12-06）。
            val restStart = if (sentenceCode.isNotEmpty() && sentenceWordCode.isEmpty() && sentenceConfirmed.isNotEmpty())
                owner.originalRemainingStart(sentenceCode, sentenceConfirmed.joinToString("") { it.code }) else null
            if (sentenceCode.isEmpty()) {
                finishSentenceEdit(commit, sentenceConfirmed)
            } else if (restStart != null && !owner.t9SameReading) {
                val bounds = owner.snapshot.boundaries
                finishSentenceEdit(commit, sentenceConfirmed + (restStart until owner.end).map {
                    com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate(owner.snapshot.sentence[it].toString(),
                        owner.snapshot.input.substring(bounds[it], bounds[it + 1]).trim('\'', ' '))
                })
            } else if (sentenceWord.isNotEmpty() && sentenceWordCode.isNotEmpty()) {
                selectSentenceCandidate(
                    sentenceWords.firstOrNull { it.text == sentenceWord && it.code == sentenceWordCode &&
                        sentenceWordsCode == sentenceCode && sentenceWordsSelection == sentenceSelected }
                        ?: com.kingzcheung.xime.rime.RimeEngine.SentenceEditCandidate(sentenceWord, sentenceWordCode), commit)
            }
        }
        var preeditRequest by remember(state.inputSessionId, state.currentSchemaId) { mutableIntStateOf(0) }
        var preeditFrame by remember { mutableStateOf<com.kingzcheung.xime.rime.PinyinEditSession?>(null) }
        var preeditOpening by remember(state.inputSessionId, state.currentSchemaId, state.isAsciiMode) { mutableStateOf(false) }
        val pendingPreeditMoves = remember(state.inputSessionId, state.currentSchemaId, state.isAsciiMode) { mutableListOf<String>() }
        fun editPreedit(key: String? = null, caret: Int? = null, text: String? = null) {
            val owner = preeditEditSession ?: return
            callbacks.onLivePreeditEdit?.invoke(owner, key, caret, text) { next ->
                if (owner.isActive() && preeditEditSession === owner) {
                    preeditFrame = next
                    if (next == null || next.text.isEmpty()) { preeditEditSession = null; preeditFrame = null; preeditRequest++ }
                }
            }
        }
        fun closePreeditEditor() {
            // Queued keystrokes must finish before a following commit/candidate event.
            // Ownership checks still reject work after a host or schema change.
            preeditEditSession = null
            callbacks.onPreeditKeyInput = null
            callbacks.onDismissPreeditEditor = null
            callbacks.onExitPreeditEditor = null
            preeditFrame = null
            preeditOpening = false
            pendingPreeditMoves.clear()
            preeditRequest++
        }
        // 进入改局部（长按拖选打开、改词时直接拖另一段重选共用）：从这一段原来的字和编码开始。
        fun beginSentenceEdit(owner: com.kingzcheung.xime.service.SentenceEditSession) {
            closePreeditEditor()
            sentenceEdit = owner
            sentenceCode = owner.originalCode
            sentenceWord = owner.originalWord
            sentenceWordCode = owner.originalCode
            sentenceReplaceOnType = true
            sentenceJustSelected = false
            callbacks.onSentencePreview?.invoke(owner, sentenceCode)
            refreshSentenceWords(owner)
            viewModel.setCandidatePageExpanded(true)
        }
        // 九键长按卡片上点一个字（他 12-07「九键也能长按换字」）：和首选上拖单字同一条路，用原句的字界和读音换同音字。
        fun openT9SameReading(start: Int, end: Int, cs: com.kingzcheung.xime.service.CandidateState) {
            callbacks.onOpenSentenceEdit?.invoke(start, end, cs.engineRevision) { owner ->
                if (owner != null && callbacks.isCandidateSnapshotCurrent(cs)) beginSentenceEdit(owner)
                else if (callbacks.isCandidateSnapshotCurrent(cs))
                    android.widget.Toast.makeText(sentenceContext, "这句话暂时无法按字对应编码", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        // #860 改词时选错了位置：不用先退出，直接在首选上长按拖另一段。这次没确认的修改放弃，换到新的一段从原文开始改。
        fun reselectSentenceEdit(displayStart: Int, displayEnd: Int) {
            val owner = sentenceEdit ?: return
            if (sentenceApplying || owner.t9SameReading) return
            val range = owner.reselectRange(displayStart, displayEnd, sentenceReplacement(owner).length) ?: return
            if (range.first == owner.start && range.second == owner.end) return
            val next = owner.copy(start = range.first, end = range.second)
            closeSentenceEdit()
            beginSentenceEdit(next)
        }
        fun openPreeditEditor() {
            val open = callbacks.onOpenPreeditEditor ?: return
            if (preeditOpening) return
            preeditOpening = true
            val request = ++preeditRequest
            open { session ->
                if (request == preeditRequest) {
                    preeditOpening = false
                    preeditEditSession = session
                    preeditFrame = session
                    val moves = pendingPreeditMoves.toList()
                    pendingPreeditMoves.clear()
                    if (session != null) {
                        viewModel.setCandidatePageExpanded(false)
                        moves.forEach { editPreedit(key = it) }
                    }
                }
            }
        }
        // 点 ×、返回键：引擎光标先回编码末尾（排在已按的键后面），再关。回执到时编辑条已关，不再画。
        fun exitPreeditEditor() {
            if (preeditEditSession != null) editPreedit(key = "preedit_cursor:end")
            closePreeditEditor()
        }
        SideEffect {
            callbacks.onSentenceHorizontalDelete = if (sentenceEdit != null) ({
                if (sentenceEdit != null) callbacks.onPreeditKeyInput?.invoke("clear_all")
            }) else null
            callbacks.onPreeditCursorMove = { key ->
                when {
                    state.quickSendFormFocused || state.toolPanelInputFocused -> false
                    sentenceEdit != null -> false
                    preeditEditSession != null -> { editPreedit(key = key); true }
                    !state.isAsciiMode && state.inputProfile.capabilities.editableCode &&
                        callbacks.onOpenPreeditEditor != null &&
                        (preeditOpening || candidateState.value.isComposing || candidateState.value.inputText.isNotEmpty()) -> {
                        // Opening is asynchronous. Retain every step, and never leak it to
                        // the host even if this composition cannot currently be edited.
                        pendingPreeditMoves.add(key)
                        openPreeditEditor()
                        true
                    }
                    else -> false
                }
            }
            callbacks.onDismissPreeditEditor = when {
                sentenceEdit != null -> ({ closeSentenceEdit(); viewModel.setCandidatePageExpanded(false) })
                preeditEditSession != null || preeditOpening -> ({ closePreeditEditor() })
                else -> null
            }
            callbacks.onExitPreeditEditor = if (sentenceEdit == null && (preeditEditSession != null || preeditOpening))
                ({ exitPreeditEditor() }) else null
            callbacks.onPreeditKeyInput = if (sentenceEdit != null) ({ key ->
                val owner = sentenceEdit
                val typed = sentenceEditKey(key,
                    state.inputProfile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14 && !state.isAsciiMode)
                when {
                    owner == null -> false
                    sentenceApplying -> true
                    owner.t9SameReading -> when (key) {
                        "space", "enter" -> { applySentenceEdit(true); true }
                        else -> {
                            closeSentenceEdit()
                            viewModel.setCandidatePageExpanded(false)
                            key == "delete" || key == "clear_all" || key == "clear_composition"
                        }
                    }
                    key == "space" || key == "enter" -> { applySentenceEdit(false); true }
                    key == "clear_all" || key == "clear_composition" -> {
                        sentenceCode = ""
                        sentenceWord = ""
                        sentenceWordCode = ""
                        sentenceConfirmed = emptyList()
                        sentenceReplaceOnType = false
                        sentenceJustSelected = false
                        previewSentenceCode(owner)
                        refreshSentenceWords(owner)
                        if (!callbacks.isDeleteDragging()) viewModel.setCandidatePageExpanded(false)
                        true
                    }
                    key == "delete" -> {
                        if ((sentenceJustSelected || sentenceCode.isEmpty()) && sentenceConfirmed.isNotEmpty()) {
                            val previous = sentenceConfirmed.last()
                            val prefixLength = previous.code.length
                            sentenceSelected = previous.selected + sentenceSelected.map {
                                it.copy(start = it.start + prefixLength, end = it.end + prefixLength)
                            }
                            sentenceCode = previous.code + sentenceCode
                            sentenceChoicesCode = sentenceCode
                            sentenceConfirmed = sentenceConfirmed.dropLast(1)
                            sentenceWord = previous.text + sentenceWord
                        } else {
                            sentenceCode = if (sentenceReplaceOnType) "" else sentenceCode.dropLast(1)
                            if (sentenceCode.isEmpty()) sentenceWord = ""
                        }
                        sentenceJustSelected = false
                        sentenceReplaceOnType = false
                        sentenceWordCode = ""
                        previewSentenceCode(owner)
                        refreshSentenceWords(owner)
                        if (sentenceCode.isEmpty()) viewModel.setCandidatePageExpanded(false)
                        true
                    }
                    typed != null -> {
                        sentenceCode = (if (sentenceReplaceOnType) "" else sentenceCode) + typed
                        sentenceJustSelected = false
                        sentenceReplaceOnType = false
                        sentenceWordCode = ""
                        previewSentenceCode(owner)
                        refreshSentenceWords(owner)
                        true
                    }
                    else -> true
                }
            }) else if (preeditEditSession != null) ({ key ->
                val t9 = preeditEditSession?.isT9 == true
                // 笔画键盘：分词键插分词号，通配键插 *，和笔画一样插在光标处（11-22）。
                val strokeCode = !t9 && state.inputProfile.capabilities.editableStrokeCode
                if (key.startsWith("preedit_cursor:")) {
                    editPreedit(key = key); true
                } else if (strokeCode && (key == "word_separator" || key == "*")) {
                    editPreedit(key = if (key == "*") "*" else "'"); true
                } else if (key == "delete" || key == "'" || key.length == 1 &&
                    (key[0].lowercaseChar() in 'a'..'z' || t9 && key[0] in '1'..'9') ||
                    // 14 键的合并键（qw）：挪过光标后接着点，插在光标处（11-13：原来关掉编辑，插到哪、显示什么都乱）。
                    com.kingzcheung.xime.rime.MergedLetterInput.isGroup(key,
                        state.inputProfile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14 && !state.isAsciiMode)) {
                    editPreedit(key = key); true
                } else { closePreeditEditor(); false }
            }) else null
            callbacks.onConsumeStrokeDelete = if (strokeCode.isNotEmpty()) ({
                strokeCode = strokeCode.dropLast(1)
                if (strokeCode.isEmpty()) strokeWindow = false
                true
            }) else null
        }
        DisposableEffect(callbacks) {
            onDispose {
                callbacks.onDismissPreeditEditor = null
                callbacks.onExitPreeditEditor = null
                callbacks.onPreeditKeyInput = null
                callbacks.onConsumeStrokeDelete = null
                callbacks.onStrokeFilterSpace = null
                callbacks.onSentenceHorizontalDelete = null
                callbacks.onPreeditCursorMove = null
                preeditRequest++
                pendingPreeditMoves.clear()
                preeditEditSession?.invalidate()
                endSentenceDrag()
                closeSentenceEdit()
            }
        }
        LaunchedEffect(underlyingPage, resizeOverlay != null, inputPreferences.showCodeInCandidateBar) { closePreeditEditor() }
        val closePreeditOnEmpty by rememberUpdatedState { closePreeditEditor() }
        LaunchedEffect(Unit) {
            snapshotFlow { candidateState.value.isComposing || candidateState.value.inputText.isNotEmpty() }
                .collect { composing -> if (!composing) closePreeditOnEmpty() }
        }
        LaunchedEffect(state.inputSessionId) {
            snapshotFlow { candidateState.value.engineRevision }.collect { revision ->
                val owner = sentenceEdit
                if (owner != null && !sentenceApplying && revision != owner.snapshot.revision) closeSentenceEdit()
            }
        }
        LaunchedEffect(state.inputSessionId) {
            snapshotFlow { callbacks.isDeleteDragging() }.collect { dragging ->
                if (!dragging && sentenceEdit != null && sentenceCode.isEmpty()) viewModel.setCandidatePageExpanded(false)
            }
        }

        // 工具栏与菜单共用一组入口：动作、开/关状态和按键反馈相同，放在哪一处都一样。
        val quickContext = LocalContext.current
        val quickToggles = rememberQuickToggleStates()
        // 开无痕前先确认：菜单里一碰就开，之后复制的内容不再进剪贴板，用户不知道为什么。关掉不用确认。
        var incognitoConfirm by remember(state.inputSessionId) { mutableStateOf(false) }
        // 中文全拼、双拼 26 键：菜单里的「滑行输入」开关的是「中文滑行输入」（其他中文键盘不滑行，不出现）。
        val chineseGlideMenu = !state.isAsciiMode &&
            com.kingzcheung.xime.glide.chineseGlideSupported(state.inputProfile, state.currentSchemaId,
                inputPreferences.externalGlideEncodings)
        // 九键：菜单里的「滑行输入」开关「九键滑行」（用户 11-09：开了以后键盘上找不到地方关）。
        val nineGlideMenu = state.inputProfile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.T9
        val traditionalSwitchApplies = !state.isAsciiMode && !state.isHandwritingMode &&
            state.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE &&
            state.inputProfile.scheme in setOf(com.kingzcheung.xime.settings.InputScheme.PINYIN,
                com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN, com.kingzcheung.xime.settings.InputScheme.CANGJIE,
                com.kingzcheung.xime.settings.InputScheme.ZHUYIN)
        fun quickAction(id: String): ToolbarAction? {
            val item = resolveToolbarButtonItem(id, state.toolbarPluginButtons) ?: return null
            val widthSwitch = if (state.isAsciiMode) null else state.schemaSwitches.firstOrNull { it.name == "full_shape" }
            val onClick: () -> Unit = when (item) {
                is ToolbarButtonItem.Builtin -> when (item.button) {
                    ToolbarButton.EMOJI -> ({ viewModel.toggleOverlay(OverlayRoute.Emoji) })
                    ToolbarButton.CLIPBOARD -> ({
                        // 从「常用语」直接切到「剪贴板」时，定位到「全部」（#874）。
                        if (((page as? KeyboardPage.Overlay)?.route as? OverlayRoute.Clipboard)?.phrases == true) {
                            com.kingzcheung.xime.clipboard.ClipboardManager.getInstance(quickContext).clearBoardPosition()
                        }
                        viewModel.toggleOverlay(OverlayRoute.Clipboard(0))
                    })
                    ToolbarButton.PHRASES -> ({
                        // 独立常用语面板（不再套壳剪贴板），再次点击收起。
                        viewModel.toggleOverlay(OverlayRoute.Phrases)
                    })
                    ToolbarButton.OCR -> ({
                        com.kingzcheung.xime.ocr.OcrGallerySelection.uri.value = null
                        val resumedDraft = com.kingzcheung.xime.ocr.OcrTemporaryDraft.peekCurrent(
                            incognito = com.kingzcheung.xime.settings.IncognitoState.active,
                        )
                        if (resumedDraft != null && !state.showQuickSendForm &&
                            (page as? KeyboardPage.Overlay)?.route != OverlayRoute.Ocr) {
                            callbacks.onReviewOcrText?.invoke(resumedDraft)
                        } else {
                            viewModel.toggleOverlay(OverlayRoute.Ocr)
                        }
                    })
                    ToolbarButton.SCHEMA -> ({ viewModel.toggleOverlay(OverlayRoute.SchemaList) })
                    ToolbarButton.SYMBOL -> ({ viewModel.toggleOverlay(OverlayRoute.Symbol) })
                    ToolbarButton.FLOAT -> ({ viewModel.closeOverlay(); callbacks.onKeyboardResize?.invoke() })
                    ToolbarButton.HANDWRITING_LOOKUP -> ({
                        if (!state.isHandwritingMode && !viewModel.hasTemporaryHandwriting) {
                            if (keyboardState is KeyboardLayoutState.T9Pinyin) callbacks.onT9SwitchAway?.invoke()
                            else callbacks.onCommitCandidateBeforeModeChange?.invoke()
                        }
                        callbacks.onHandwritingToggle?.invoke()
                    })
                    ToolbarButton.EDIT -> ({ viewModel.toggleOverlay(OverlayRoute.Edit) })
                    ToolbarButton.SETTINGS -> ({ callbacks.onSettings?.invoke(); viewModel.closeOverlay() })
                    // 字幕是独立全屏页面，键盘随之收起，麦克风交给字幕页。没装「字幕」插件就不出现（排列页也不列）。
                    ToolbarButton.CAPTION -> if (com.kingzcheung.xime.ui.caption.CaptionPlugin.isActive(quickContext))
                        ({ viewModel.closeOverlay(); com.kingzcheung.xime.ui.caption.CaptionActivity.open(quickContext) }) else return null
                    ToolbarButton.TRANSCRIBE -> if (com.kingzcheung.xime.transcribe.TranscribePlugin.isActive(quickContext))
                        ({ viewModel.closeOverlay(); com.kingzcheung.xime.transcribe.TranscribeActivity.open(quickContext) }) else return null
                    ToolbarButton.ARRANGE -> ({ viewModel.showOverlay(OverlayRoute.ToolbarCustomize) })
                    ToolbarButton.TYPO_REPORT -> ({ viewModel.closeOverlay(); callbacks.onTypoReport?.invoke() })
                    ToolbarButton.FEEDBACK_LOG -> ({ viewModel.closeOverlay(); callbacks.onFeedbackLog?.invoke() })
                    // 布局手势开关只在适用的布局出现；排列页用同一规则（[quickAction] 为 null 即不列出）。
                    ToolbarButton.GLIDE, ToolbarButton.T9_FLICK, ToolbarButton.FOURTEEN_SWIPE,
                    ToolbarButton.KANA_HINTS, ToolbarButton.FLICK_DISC ->
                        if (item.button.appliesTo(state.inputProfile.layout.kind) &&
                            // 滑行开关：英文 26 键开关英文滑行，中文全拼、双拼 26 键开关中文滑行，九键开关九键滑行；
                            // 12-13：点它就是把当前键盘的「键上滑动」换成滑行（关掉退回角标），不再因别的滑动被占而隐藏。
                            (item.button != ToolbarButton.GLIDE || nineGlideMenu || state.isAsciiMode || chineseGlideMenu))
                            ({ item.button.flipGesture(quickContext, inputPreferences, chineseGlideMenu, nineGlideMenu, state.inputProfile) }) else return null
                    ToolbarButton.SOUND -> ({
                        SettingsPreferences.setSoundAndVibrationEnabled(quickContext, !(quickToggles.sound || quickToggles.vibration))
                    })
                    ToolbarButton.FLOATING -> ({
                        viewModel.closeOverlay()
                        callbacks.onFloatingModeChange?.invoke(!state.isFloatingMode)
                    })
                    ToolbarButton.ONE_HANDED -> ({
                        viewModel.closeOverlay()
                        callbacks.onOneHandedToggle?.invoke()
                    })
                    ToolbarButton.GLASS -> ({
                        val glass = com.kingzcheung.xime.settings.FrostedGlassPreferences.read(quickContext)
                        com.kingzcheung.xime.settings.FrostedGlassPreferences.save(quickContext, glass.copy(enabled = !glass.enabled))
                    })
                    // 深色模式：现在是深色就换成浅色，反之亦然；跟随系统时改成固定的另一种（service.toggleDarkMode）。
                    // 设置页里的键盘预览没有服务回调，直接改同一项设置。
                    ToolbarButton.DAY_NIGHT -> callbacks.onToggleDarkMode
                        ?: ({ SettingsPreferences.setDarkMode(quickContext, if (state.isDarkTheme) 0 else 1) })
                    ToolbarButton.INCOGNITO -> ({
                        if (quickToggles.incognito) SettingsPreferences.setIncognito(quickContext, false)
                        else incognitoConfirm = true
                    })
                    // 英文状态标点固定半角，入口不出现，避免“点了看不到变化，实际却改了状态”。
                    ToolbarButton.FULL_SHAPE -> widthSwitch?.let { sw -> { callbacks.onToggleSchemaSwitch?.invoke(sw) } } ?: return null
                    // 拼音、双拼、仓颉、注音共用一个简繁开关。
                    ToolbarButton.TRADITIONAL -> if (traditionalSwitchApplies) ({
                        inputPreferences.copy(traditionalOutput = !inputPreferences.traditionalOutput).save(quickContext)
                    }) else return null
                    // 「语音转文本」关着时麦克风入口不出现（工具栏和菜单都是），不再显示一个点了只弹提示的图标。
                    ToolbarButton.VOICE -> if (!state.isSttEnabled) return null else ({
                        if (PermissionHelper.hasRecordAudioPermission(quickContext)) {
                            if (!state.isVoiceMode) {
                                if (keyboardState is KeyboardLayoutState.T9Pinyin) callbacks.onT9SwitchAway?.invoke()
                                else callbacks.onCommitCandidateBeforeModeChange?.invoke()
                            }
                            callbacks.onVoiceStickyToggle?.invoke()
                        } else {
                            android.widget.Toast.makeText(quickContext, "需要麦克风权限才能使用语音输入", android.widget.Toast.LENGTH_SHORT).show()
                            PermissionHelper.requestRecordAudioPermission(quickContext)
                        }
                    })
                }
                is ToolbarButtonItem.Plugin -> ({
                    if (item.action == "open_panel") {
                        // 这个插件的面板开着时再点一次是关上（翻译栏原来点了又重新打开一遍，只能点叉关）。
                        if (toolPanelOpenFor(state.toolPanelVisible, state.toolPanelPluginId, item.pluginId))
                            callbacks.onToolPanelClose?.invoke()
                        else callbacks.onOpenToolPanel?.invoke(item.pluginId)
                    }
                })
                // 空位只占一格：工具栏、菜单里都不画按钮也不能点（见 ToolbarActionButton、MenuItemButton）。
                is ToolbarButtonItem.Blank -> ({})
            }
            val settingsEntry = com.kingzcheung.xime.ui.settings.menuSettingsEntry(item)
            val openSettings: (() -> Unit)? = settingsEntry?.let { entry -> {
                toolbarFeedback()
                com.kingzcheung.xime.ui.settings.SettingsSearchFocus.open(entry)
                callbacks.onSettingsPage?.invoke(entry.target)
                viewModel.closeOverlay()
            } }
            // 工具栏长按只有两种（12-14，他：「我之前不是长按是拖动顺序吗」）：插件自己要的列表（翻译选目标语言，他 11-14 要的），
            // 其余按钮按满两秒拖动排序。内置按钮不弹任何列表，见 ToolbarButtonItem.holdOpensList。
            val pressMenu = (item as? ToolbarButtonItem.Plugin)?.takeIf { it.holdOpensList() }?.let { plugin ->
                val load = callbacks.onToolPanelQuickOptions ?: return@let null
                val choose = callbacks.onToolPanelQuickSelect ?: return@let null
                com.kingzcheung.xime.keyboard.ToolbarPressMenu(load = { load(plugin.pluginId) },
                    onChoose = { key, option -> toolbarFeedback(); choose(plugin.pluginId, key, option) })
            }
            return ToolbarAction(item, onLongClick = openSettings, pressMenu = pressMenu, active = if (item is ToolbarButtonItem.Plugin)
                item.action == "open_panel" && toolPanelOpenFor(state.toolPanelVisible, state.toolPanelPluginId, item.pluginId)
                else item is ToolbarButtonItem.Builtin && when (item.button) {
                ToolbarButton.EDIT -> (page as? KeyboardPage.Overlay)?.route == OverlayRoute.Edit
                ToolbarButton.EMOJI -> (page as? KeyboardPage.Overlay)?.route == OverlayRoute.Emoji
                ToolbarButton.CLIPBOARD -> (page as? KeyboardPage.Overlay)?.route is OverlayRoute.Clipboard
                ToolbarButton.PHRASES -> (page as? KeyboardPage.Overlay)?.route == OverlayRoute.Phrases
                ToolbarButton.OCR -> (page as? KeyboardPage.Overlay)?.route == OverlayRoute.Ocr
                ToolbarButton.SYMBOL -> (page as? KeyboardPage.Overlay)?.route == OverlayRoute.Symbol
                ToolbarButton.SCHEMA -> (page as? KeyboardPage.Overlay)?.route == OverlayRoute.SchemaList
                // 表情、剪贴板等面板盖住手写板时只亮面板那个按钮（#185）
                ToolbarButton.HANDWRITING_LOOKUP -> false
                ToolbarButton.VOICE -> state.voiceSticky
                ToolbarButton.SOUND -> quickToggles.sound || quickToggles.vibration
                ToolbarButton.FLOATING -> state.isFloatingMode
                ToolbarButton.ONE_HANDED -> oneHandedMenuActive(state, screenW, inputPreferences.splitKeyboardEnabled &&
                    splitsFullWidth(state.currentSchemaId, state.isAsciiMode, state.isFloatingMode))
                ToolbarButton.GLASS -> inputPreferences.frostedGlass.enabled
                ToolbarButton.DAY_NIGHT -> state.isDarkTheme
                ToolbarButton.INCOGNITO -> quickToggles.incognito
                in ToolbarButton.LAYOUT_GESTURES -> item.button.gestureOn(inputPreferences, chineseGlideMenu, nineGlideMenu)
                ToolbarButton.FULL_SHAPE -> widthSwitch?.let { it.states.getOrNull(it.currentIndex) == "全角" } == true
                ToolbarButton.TRADITIONAL -> inputPreferences.traditionalOutput
                else -> false
            }) {
                toolbarFeedback()
                onClick()
            }
        }
        // 无痕只在它自己的位置（工具栏或菜单）显示开启状态，不额外插入图标。
        val toolbarQuickActions = (if (inlineEditor.active) inlineEditor.toolbar else state.toolbarButtons).mapNotNull(::quickAction)
        // 隐藏在工具栏之外（放在菜单或不使用）的独立面板工具：开启时按触发顺序叠层显示到最左侧菜单按钮，点击快速关闭。
        val hiddenPanelTracker = remember { HiddenActivePanelTracker() }
        val visibleToolbarIds = remember(toolbarQuickActions) { toolbarQuickActions.mapTo(HashSet()) { it.item.id } }
        val hiddenPanelCandidateIds = remember(state.toolbarPluginButtons) {
            (DEDICATED_PANEL_TOOLBAR_BUTTONS.map { it.id } +
                state.toolbarPluginButtons.filter { it.hasDedicatedPanel() }.map { it.id }).distinct()
        }
        val activeHiddenPanelMap = buildMap<String, ToolbarAction> {
            for (id in hiddenPanelCandidateIds) {
                if (id in visibleToolbarIds) continue
                val action = quickAction(id) ?: continue
                if (!action.item.hasDedicatedPanel()) continue
                // 手写面板即使被其它浮层盖住也保持在叠层栈中，关闭顶层浮层后顺势露出手写按钮。
                val panelOpen = action.active ||
                    (action.item is ToolbarButtonItem.Builtin &&
                        action.item.button == ToolbarButton.HANDWRITING_LOOKUP &&
                        (state.isHandwritingMode || viewModel.hasTemporaryHandwriting))
                if (panelOpen) put(id, if (action.active) action else action.copy(active = true))
            }
        }
        val orderedHiddenActivePanels = hiddenPanelTracker.sync(activeHiddenPanelMap.keys).mapNotNull { activeHiddenPanelMap[it] }
        val suppressHiddenLeading = inlineEditor.active ||
            (page as? KeyboardPage.Overlay)?.route.let { it is OverlayRoute.Menu || it is OverlayRoute.ToolbarCustomize }
        val hiddenLeadingPanels = if (suppressHiddenLeading) emptyList() else orderedHiddenActivePanels
        // 底部按钮栏开着却显示不出来（横屏、悬浮、高度不够）时，那几个按钮放进菜单「排列」前面；直接编辑时不放（底部那排原样保留）。
        val menuQuickActions = (if (inlineEditor.active) inlineEditor.menu
            else if (state.bottomRowDp > 0) state.menuButtons
            else QuickActionLayout.menuWithBottom(state.menuButtons, state.bottomButtons)).mapNotNull(::quickAction)
        val unusedQuickActions = if (inlineEditor.active) inlineEditor.unused.mapNotNull(::quickAction) else emptyList()
        val startInlineEditing: (() -> Unit)? = callbacks.onUpdateQuickActions?.takeIf { inlineEditingEnabled }?.let { {
            toolbarFeedback()
            inlineEditor.start(QuickActionLayout(state.toolbarButtons, state.menuButtons, state.bottomButtons),
                toolbarQuickActions.map { it.item.id }, state.menuButtons.mapNotNull(::quickAction).map { it.item.id },
                (ToolbarButton.CUSTOMIZABLE.map { it.id } + state.toolbarPluginButtons.map { it.id })
                    .distinct().filter { quickAction(it) != null } +
                    // 「不使用」里放一个空位，可以加进菜单当占位。
                    listOfNotNull(com.kingzcheung.xime.keyboard.ToolbarBlanks.nextFree(
                        state.toolbarButtons + state.menuButtons + state.bottomButtons)))
        } }
        // 面板高度包含工具栏/候选栏；按键区只分配剩余高度。
        // Service 以整张卡片顶部上报避让区域，不能只上报按键区。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (onPreviewArrangePositioned != null) Modifier.clearAndSetSemantics {} else Modifier)
                .hiddenDuringCursorControl(spaceVoiceLock, inputPreferences, candidateState, state.inputProfile, underlayOnly = false)
        ) {
            // 手写已移除：候选队列、键盘笔迹、读音注释一并下线；下游引用保留成空常量，候选栏不再出现手写候选。
            val handwritingCandidates: List<String> = emptyList()
            val handwritingClearSignal = 0
            val isHandwritingPage = false
            val showHandwritingCandidates = false
            val handwritingComments: List<String> = emptyList()
            val handwritingChinese = false
            val handwritingContext = LocalContext.current
            fun clearHandwriting() {}
            fun selectHandwriting(index: Int) {}
            fun confirmHandwriting() {}

            if (state.showQuickSendForm && state.ocrDraft) {
                val ocrContext = LocalContext.current
                val canInsertToHost = callbacks.canCommitOcrToHost?.invoke()
                    ?: (callbacks.onCommitOcrText != null || callbacks.onCommitText != null)
                com.kingzcheung.xime.ocr.OcrReviewEditor(
                    text = state.quickSendEditingItemText, textColor = keyTextColor, background = keyBgColor, accent = accentColor,
                    onFocus = { callbacks.onQuickSendFormFocusChange?.invoke(it) },
                    onSave = { text ->
                        val result = com.kingzcheung.xime.ocr.saveOcrDraft(ocrContext, text)
                        if (result == ClipboardDraftSaveResult.ACCEPTED) {
                            com.kingzcheung.xime.ocr.OcrTemporaryDraft.clear()
                            com.kingzcheung.xime.ui.i18n.UiToast.makeText(
                                ocrContext,
                                "已复制到剪贴板",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                            val closeReview = callbacks.onCloseOcrReview
                            if (closeReview != null) closeReview()
                            else {
                                callbacks.onHideQuickSendForm?.invoke()
                                viewModel.closeOverlay()
                            }
                        } else QuickSendFormEditTextHolder.editText?.error =
                            result.errorMessage?.let { com.kingzcheung.xime.ui.i18n.UiTexts.text(ocrContext, it) }
                    },
                    onInsert = if (canInsertToHost) { edited ->
                        val commitOcr = callbacks.onCommitOcrText
                        if (commitOcr != null) {
                            commitOcr(edited)
                        } else {
                            com.kingzcheung.xime.ocr.OcrTemporaryDraft.clear()
                            callbacks.onHideQuickSendForm?.invoke()
                            viewModel.closeOverlay()
                            callbacks.onCommitText?.invoke(edited)
                        }
                    } else null,
                    onCancel = {
                        val closeReview = callbacks.onCloseOcrReview
                        if (closeReview != null) {
                            closeReview()
                        } else {
                            com.kingzcheung.xime.ocr.OcrTemporaryDraft.clear()
                            callbacks.onHideQuickSendForm?.invoke()
                            viewModel.closeOverlay()
                        }
                    },
                    onRetake = {
                        com.kingzcheung.xime.ocr.OcrTemporaryDraft.clear()
                        callbacks.onHideQuickSendForm?.invoke()
                        viewModel.showOverlay(OverlayRoute.Ocr)
                    },
                )
            } else if (state.showQuickSendForm && state.kaomojiDraft) {
                val kaomojiContext = LocalContext.current
                QuickSendFormArea(
                    title = "添加颜文字",
                    hintText = "直接输入颜文字，如 ( ᗜ ˬ ᗜ )",
                    saveText = "添加",
                    singleLineEditor = true,
                    emptyErrorText = com.kingzcheung.xime.data.PersonalKaomoji.RejectReason.EMPTY.message,
                    backgroundColor = Color.Transparent,
                    textColor = keyTextColor,
                    accentColor = accentColor,
                    isFocused = state.quickSendFormFocused,
                    initialText = state.quickSendEditingItemText,
                    cardBgColor = keyBgColor,
                    onClose = { text: String, _: String ->
                        when (val checked = com.kingzcheung.xime.data.PersonalKaomoji.validate(kaomojiContext, text)) {
                            is com.kingzcheung.xime.data.PersonalKaomoji.ValidationResult.Valid -> {
                                com.kingzcheung.xime.data.PersonalKaomoji.add(kaomojiContext, checked.face)
                                callbacks.onHideQuickSendForm?.invoke()
                            }
                            is com.kingzcheung.xime.data.PersonalKaomoji.ValidationResult.Invalid -> {
                                QuickSendFormEditTextHolder.editText?.apply {
                                    error = checked.message
                                    requestFocus()
                                }
                            }
                        }
                    },
                    onCancel = { callbacks.onHideQuickSendForm?.invoke() },
                    onFocusChange = { focused: Boolean ->
                        callbacks.onQuickSendFormFocusChange?.invoke(focused)
                    },
                    onCodeFocusChange = { focused: Boolean ->
                        callbacks.onQuickSendCodeFocusChange?.invoke(focused)
                    },
                )
            } else if (state.showQuickSendForm && com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(LocalContext.current).activeDraft() != null) {
                val phraseStore = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(LocalContext.current)
                val draft = remember(state.showQuickSendForm, state.quickSendEditingItemText, state.quickSendEditingItemCode) {
                    phraseStore.activeDraft()
                }
                when (draft) {
                    is com.kingzcheung.xime.phrases.QuickPhraseDraft.Phrase -> {
                        val groupName = phraseStore.state.value.groupById(draft.groupId).name
                        QuickSendFormArea(
                            title = if (draft.editId != null) "编辑常用语" else "新增常用语到「$groupName」",
                            backgroundColor = Color.Transparent,
                            textColor = keyTextColor,
                            accentColor = accentColor,
                            isFocused = state.quickSendFormFocused,
                            initialText = draft.initialText,
                            initialCode = draft.initialCode,
                            cardBgColor = keyBgColor,
                            editingItemId = draft.editId?.hashCode()?.toLong(),
                            showCode = true,
                            hintText = "输入常用语内容",
                            onClose = { text: String, code: String ->
                                val result = if (draft.editId == null) {
                                    phraseStore.addPhrase(text, code, draft.groupId)
                                } else {
                                    phraseStore.updatePhrase(draft.editId, text, code, draft.groupId)
                                }
                                result.onSuccess {
                                    phraseStore.clearDraft()
                                    callbacks.onHideQuickSendForm?.invoke()
                                }.onFailure { err ->
                                    QuickSendFormEditTextHolder.editText?.apply {
                                        error = err.message ?: "无法保存常用语"
                                        requestFocus()
                                    }
                                }
                            },
                            onCancel = {
                                phraseStore.clearDraft()
                                callbacks.onHideQuickSendForm?.invoke()
                            },
                            onFocusChange = { focused: Boolean ->
                                callbacks.onQuickSendFormFocusChange?.invoke(focused)
                            },
                            onCodeFocusChange = { focused: Boolean ->
                                callbacks.onQuickSendCodeFocusChange?.invoke(focused)
                            },
                        )
                    }
                    is com.kingzcheung.xime.phrases.QuickPhraseDraft.Group -> {
                        QuickSendFormArea(
                            title = if (draft.editId != null) "重命名分组" else "新建常用语分组",
                            backgroundColor = Color.Transparent,
                            textColor = keyTextColor,
                            accentColor = accentColor,
                            isFocused = state.quickSendFormFocused,
                            initialText = draft.initialName,
                            cardBgColor = keyBgColor,
                            showCode = false,
                            singleLineEditor = true,
                            hintText = "输入分组名称（最多10字）",
                            emptyErrorText = "请输入分组名称",
                            onClose = { name: String, _: String ->
                                val result = if (draft.editId == null) {
                                    phraseStore.addGroup(name)
                                } else {
                                    phraseStore.renameGroup(draft.editId, name)
                                }
                                result.onSuccess {
                                    phraseStore.clearDraft()
                                    callbacks.onHideQuickSendForm?.invoke()
                                }.onFailure { err ->
                                    QuickSendFormEditTextHolder.editText?.apply {
                                        error = err.message ?: "分组名称不可用"
                                        requestFocus()
                                    }
                                }
                            },
                            onCancel = {
                                phraseStore.clearDraft()
                                callbacks.onHideQuickSendForm?.invoke()
                            },
                            onFocusChange = { focused: Boolean ->
                                callbacks.onQuickSendFormFocusChange?.invoke(focused)
                            },
                            onCodeFocusChange = { focused: Boolean ->
                                callbacks.onQuickSendCodeFocusChange?.invoke(focused)
                            },
                        )
                    }
                    null -> Unit
                }
            } else if (state.showQuickSendForm) {
                val clipboardGroups = com.kingzcheung.xime.clipboard.ClipboardGroupStore.getInstance(LocalContext.current)
                // Keep the title tied to the destination selected when opening the form.
                val formGroup = remember(state.quickSendEditingItemId) {
                    if (state.quickSendEditingItemId == null) clipboardGroups.addTargetGroup() else null
                }
                val formTitle = if (state.quickSendEditingItemId != null) "编辑剪贴板"
                    else formGroup?.let { "新增到「${it.name}」" } ?: "新增固定"
                val formScope = rememberCoroutineScope()
                val submission = remember(state.quickSendEditingItemId) { ClipboardFormSubmission() }
                QuickSendFormArea(
                    title = formTitle,
                    backgroundColor = Color.Transparent,
                    textColor = keyTextColor,
                    accentColor = accentColor,
                    isFocused = state.quickSendFormFocused,
                    initialText = state.quickSendEditingItemText,
                    initialCode = state.quickSendEditingItemCode,
                    cardBgColor = keyBgColor,
                    editingItemId = state.quickSendEditingItemId,
                    onClose = { text: String, code: String ->
                        formScope.launch {
                            val result = submission.save(text, code, state.quickSendEditingItemId,
                                add = { body, trigger -> viewModel.savePinnedText(body, trigger, formGroup?.id) },
                                update = viewModel::updateClipboardItem,
                            ) ?: return@launch
                            if (result == ClipboardDraftSaveResult.ACCEPTED) {
                                clipboardGroups.takeAddTarget()
                                formGroup?.let { clipboardGroups.setReturnTab("group:${it.id}") }
                                callbacks.onHideQuickSendForm?.invoke()
                            } else QuickSendFormEditTextHolder.editText?.apply {
                                error = result.errorMessage
                                requestFocus()
                            }
                        }
                    },
                    onCancel = { clipboardGroups.takeAddTarget(); callbacks.onHideQuickSendForm?.invoke() },
                    onFocusChange = { focused: Boolean ->
                        callbacks.onQuickSendFormFocusChange?.invoke(focused)
                    },
                    onCodeFocusChange = { focused: Boolean ->
                        callbacks.onQuickSendCodeFocusChange?.invoke(focused)
                    },
                )
            }

            // ACTIVE 输入面板在候选栏上方（需要 EditText 输入，保留候选栏可见）；
            // PASSIVE 纯展示面板走 Overlay 全屏（KeyboardView 底部 Overlay 分支渲染 InfoPanel）
            if (state.toolPanelVisible && state.toolPanelDisplay == "LIVE") {
                // 翻译栏：一行，圆钮和提示由插件给（第一个按钮、第一段文字）
                val nodes = state.toolPanelUiNodes.orEmpty()
                // 插件给了语言选择就画「源 ⇄ 目标」，标成 fallback 的圆钮（给旧版本用的换语言钮）和箭头不当圆钮
                val selects = nodes.filter { it.type == com.kingzcheung.xime.plugin.core.config.UiNodeType.SELECT && !it.key.isNullOrBlank() }
                val swap = nodes.firstOrNull { it.type == com.kingzcheung.xime.plugin.core.config.UiNodeType.BUTTON && it.style == "swap" }
                val chip = nodes.firstOrNull { it.type == com.kingzcheung.xime.plugin.core.config.UiNodeType.BUTTON &&
                    it.style != "swap" && (selects.isEmpty() || it.style != "fallback") }
                val hintNode = nodes.firstOrNull { it.type == com.kingzcheung.xime.plugin.core.config.UiNodeType.TEXT }
                ToolPanelBar(
                    chipLabel = chip?.label,
                    hint = hintNode?.value ?: state.toolPanelTitle,
                    isFocused = state.toolPanelInputFocused,
                    isLoading = state.toolPanelLoading,
                    textColor = keyTextColor,
                    accentColor = accentColor,
                    cardBgColor = keyBgColor,
                    onChipClick = { chip?.key?.let { callbacks.onToolPanelAction?.invoke(it) } },
                    onClose = { callbacks.onToolPanelClose?.invoke() },
                    onFocusChange = { focused -> callbacks.onToolPanelFocusChange?.invoke(focused) },
                    onTextChange = { text -> callbacks.onToolPanelTextChange?.invoke(text) },
                    selects = selects.take(2),
                    showSwap = swap?.key != null && selects.size >= 2,
                    onSelect = { key, option ->
                        callbacks.onToolPanelAction?.invoke(com.kingzcheung.xime.service.toolPanelSelectAction(key, option))
                    },
                    onSwap = { swap?.key?.let { callbacks.onToolPanelAction?.invoke(it) } },
                    downloadProgress = state.toolPanelDownloadProgress,
                )
            } else if (state.toolPanelVisible && state.toolPanelDisplay != "PASSIVE") {
                ToolPanel(
                    title = state.toolPanelTitle,
                    isFocused = state.toolPanelInputFocused,
                    isLoading = state.toolPanelLoading,
                    initialText = state.toolPanelPrefillText,
                    backgroundColor = Color.Transparent,
                    textColor = keyTextColor,
                    accentColor = accentColor,
                    cardBgColor = keyBgColor,
                    onClose = { callbacks.onToolPanelClose?.invoke() },
                    onFocusChange = { focused -> callbacks.onToolPanelFocusChange?.invoke(focused) },
                    // 手机横屏：一行的面板（高度和窗口用同一个数，见 toolPanelExtraHeight）。
                    heightDp = if (state.toolPanelCompact) TOOL_PANEL_COMPACT_HEIGHT else TOOL_PANEL_HEIGHT,
                    statusText = if (state.toolPanelCompact) "" else null,
                    singleLine = state.toolPanelCompact,
                    inline = state.toolPanelCompact,
                )
            }

            // 剪贴板搜索：键盘尺寸和位置不变。搜索框就是工具面板（同一组件、同一位置）；
            // 上面是剪贴板，用剪贴板上拉展开的高度和动画打开，只显示搜索结果。
            // 表情搜索用同一个搜索框、同一套边打边筛（11-29「剪贴板搜索应该是同一套」），上面换成表情。
            if (state.clipboardSearchVisible) {
                val clipboardContext = androidx.compose.ui.platform.LocalContext.current
                val clipboard = remember(clipboardContext) {
                    com.kingzcheung.xime.clipboard.ClipboardManager.getInstance(clipboardContext) }
                if (state.emojiSearch) EmojiSearchResults(clipboard, candidateState, isT9Schema(state.currentSchemaId),
                    state.inputProfile, keyboardBgColor, keyTextColor,
                    onSelect = { emoji ->
                        val down = callbacks.onKeyPressDown
                        if (down != null) down(emoji) else onHapticFeedback?.invoke()
                        callbacks.onEmojiSearchSelect?.invoke(emoji)
                    },
                    modifier = Modifier.fillMaxWidth().height(state.clipboardSearchResultsHeight.dp))
                else ClipboardSearchResults(clipboard, candidateState, isT9Schema(state.currentSchemaId), state.inputProfile,
                    state.clipboardItems, callbacks, viewModel::removeClipboardItems,
                    Modifier.fillMaxWidth().height(state.clipboardSearchResultsHeight.dp),
                    showControls = !state.clipboardSearchInline)
                ToolPanel(
                    title = if (state.emojiSearch) "搜索表情" else "搜索剪贴板",
                    isFocused = true,
                    backgroundColor = Color.Transparent,
                    textColor = keyTextColor,
                    accentColor = accentColor,
                    cardBgColor = keyBgColor,
                    onClose = { callbacks.onClipboardSearchClose?.invoke() },
                    onFocusChange = { focused -> callbacks.onToolPanelFocusChange?.invoke(focused) },
                    heightDp = clipboardSearchPanelHeight(state.clipboardSearchInline),
                    hint = if (state.emojiSearch) "中文、拼音首字母或英文" else "文字或拼音首字母",
                    statusText = "",
                    singleLine = true,
                    onTextChange = { clipboard.boardQuery.value = it },
                    inline = state.clipboardSearchInline,
                )
            }

            val editFrame = preeditFrame.takeIf { inputPreferences.showCodeInCandidateBar && preeditEditSession != null }
            // 点小签、气泡时记下拼音原来在哪，编辑条从那里渐渐长成原样（11-21）；编辑条关掉就清掉。
            val preeditOrigin = remember { mutableStateOf<PreeditOrigin?>(null) }
            val drawPreeditEditor: (@Composable () -> Unit)? = if (editFrame == null) null else ({
                DisposableEffect(Unit) { onDispose { preeditOrigin.value = null } }
                PreeditEditorBar(editFrame, keyBgColor, candidateTextColor, accentColor,
                    onClose = { exitPreeditEditor() },
                    onCaret = { editPreedit(caret = it) },
                    onReplace = { editPreedit(text = it) },
                    preedit = candidateState.value.preeditText,
                    openFrom = preeditOrigin.value)
            })
            // 候选栏上面撑着的翻译栏、工具面板、搜索栏：拼音气泡、小签、编辑条摆到它们上面。
            val preeditLiftPx = with(LocalDensity.current) {
                preeditPopupLiftDp(state.toolPanelVisible, state.toolPanelDisplay, state.toolPanelCompact,
                    state.clipboardSearchVisible, state.clipboardSearchResultsHeight, state.clipboardSearchInline).dp.roundToPx()
            }
            // 气泡和「紧贴候选上方」的小签点开后，都是同一个原来的编辑条，浮在键盘上方（11-21 他要求小签点开也恢复原样，不缩小）。
            CompositionLocalProvider(LocalPreeditPopupLiftPx provides preeditLiftPx) { drawPreeditEditor?.invoke() }

            // 候选栏与展开页共用：展开页从同一版本中实际显示的候选之后接着排。
            var visibleBarAssociations by remember(singleCharFilter, strokeCode) { mutableStateOf(emptyList<String>()) }
            var visibleBarCandidates by remember(singleCharFilter, strokeCode) { mutableStateOf(emptyList<String>()) }
            var visibleBarCandidateRevision by remember(singleCharFilter, strokeCode) { mutableLongStateOf(Long.MIN_VALUE) }
            var visibleBarUsesExpanded by remember(singleCharFilter, strokeCode) { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                snapshotFlow { candidateState.value.inputText }.drop(1).collect {
                    visibleBarAssociations = emptyList()
                }
            }
            // 上屏后换了一组联想：栏里上一组放下了几个不再作数，展开页按新的一组重新接。
            LaunchedEffect(Unit) {
                snapshotFlow { candidateState.value.associationCandidates }.drop(1).collect {
                    visibleBarAssociations = emptyList()
                }
            }
            // 候选状态只在候选栏自己的组合范围里读：每次按键只重组候选栏，不再连带整块键盘
            // （Box/Column 是内联的，在外层读候选状态会让整个键盘一起重组）。
            val renderCandidateBar: @Composable (KeyboardPage) -> Unit = { barPage ->
            // 收起的候选栏滑到后面接上展开列表时，数据源同展开态（不打开展开页）。
            val expandedDataMode = (candidatePageExpanded || candidateStripExtended) &&
                candidateState.value.expandedCandidatesLoaded

            val cs = candidateState.value
            val strokeActive = expandedStrokeFilterShown(
                isAsciiMode = state.isAsciiMode,
                showHandwritingCandidates = showHandwritingCandidates,
                hasStrokeTable = strokeTable != null,
                isChinese = state.inputProfile.language == InputLanguage.CHINESE,
                strokeToneEnabled = inputPreferences.auxCodeStroke,
                strokeAssistSlideEnabled = inputPreferences.strokeAssistSlideActive,
            ) && strokeCode.isNotEmpty() && strokeTable != null
            val barStrokeIndices = if (!expandedDataMode && strokeActive) {
                cs.candidates.indices.filter { strokeTable!!.matches(cs.candidates[it], strokeCode) }
            } else null
            val sentenceWordIndices = sentenceWords.indices.filter {
                !strokeActive || strokeTable!!.matches(sentenceWords[it].text, strokeCode)
            }
            val associationIndices = cs.associationCandidates.indices.filter {
                !strokeActive || strokeTable!!.matches(cs.associationCandidates[it], strokeCode)
            }
            val visibleAssociations = associationIndices.map { cs.associationCandidates[it] }
            val liveGlide = glideRimePreview.value
            val englishGlide = glideEnglishPreview.value
            androidx.compose.runtime.SideEffect { com.kingzcheung.xime.service.KeyLatencyProbe.composed() }
            // 展开态候选栏数据源：全量列表（筛选态取单字子列表，仍是同源关系）。
            // 每项携带全量原索引：筛选态过滤掉词组后位置索引 ≠ 全局索引，
            // 点选/长按必须经 first 换算回全局索引，与展开页 globalIndices 同口径
            val railExpanded = if (expandedDataMode) {
                if (singleCharFilter) {
                    cs.expandedCandidates.withIndex()
                        .mapNotNull { (i, c) -> if (!c.expandedOnly && c.text.isSingleCharacter() && (!strokeActive || strokeTable!!.matches(c.text, strokeCode))) i to c else null }
                } else {
                    cs.expandedCandidates.withIndex().filter { !it.value.expandedOnly && (!strokeActive || strokeTable!!.matches(it.value.text, strokeCode)) }.map { it.index to it.value }
                }
            } else {
                emptyList()
            }
            // 笔画筛选后按空格：上屏筛出来的第一个（所见首选），不是引擎原来的首选（#991：hc 首选「号」，筛横折后首选「好」，
            // 空格却上了「号」）。和点栏里第一个候选走同一条换算；筛完首选本来就是原首选时照旧走空格自己的路。
            val strokeSpaceGlobal = !showHandwritingCandidates && expandedDataMode && !cs.showsCalculator
            val strokeSpaceOriginal = when {
                !strokeActive || sentenceEdit != null || showHandwritingCandidates || liveGlide != null || englishGlide != null -> null
                strokeSpaceGlobal -> railExpanded.firstOrNull()?.first
                else -> barStrokeIndices?.firstOrNull()?.takeIf { it != 0 }
            }
            androidx.compose.runtime.SideEffect {
                callbacks.onStrokeFilterSpace = strokeSpaceOriginal?.let { original -> {
                    val selected = if (callbacks.isCandidateSnapshotCurrent(cs)) original
                        else callbacks.candidateMenu.updatedTapIndex(cs, original, strokeSpaceGlobal)
                    if (selected == null) false
                    else if (strokeSpaceGlobal) {
                        callbacks.onGlobalCandidateSelect?.let { closePreeditEditor(); clearCandidateStroke(); it(selected); true } ?: false
                    } else {
                        closePreeditEditor(); clearCandidateStroke(); callbacks.onCandidateSelect(selected); true
                    }
                } }
            }
            // 释义 / 辅助码模式只换显示用注释；点选仍按索引回到原候选数据（九键靠其中的拼音定位）。
            val glossRevision = CandidateGlossary.revision
            val japaneseDictRevision = com.kingzcheung.xime.gloss.JapaneseDictionary.revision
            val japaneseKanjiRevision = com.kingzcheung.xime.handwriting.JapaneseKanjiReadings.revision
            val auxCommentRevision = com.kingzcheung.xime.rime.AuxCodeComments.revision
            val auxCommentActive = com.kingzcheung.xime.rime.AuxCodeComments.isActive
            val glossChinese = !state.isAsciiMode && state.inputProfile.language == InputLanguage.CHINESE
            val japaneseCandidateReadings = rememberJapaneseCandidateReadings()
            val glossJapanese = !state.isAsciiMode && state.inputProfile.language == InputLanguage.JAPANESE &&
                japaneseCandidateReadings
            LaunchedEffect(glossJapanese) {
                if (glossJapanese) {
                    com.kingzcheung.xime.gloss.JapaneseDictionary.load(handwritingContext)
                    com.kingzcheung.xime.handwriting.JapaneseKanjiReadings.load(handwritingContext)
                }
            }
            // 按住 Shift（屏幕键、物理键或九键长按“下一项”）时有英文的候选中英对调，此时点选上屏英文。
            val shiftModeNow by viewModel.shiftMode.collectAsStateWithLifecycle()
            val glossSwap = glossChinese &&
                CandidateGlossary.swapHeld(shiftModeNow == com.kingzcheung.xime.viewmodel.ShiftMode.HELD)
            val preeditApostropheSeparator = rememberPreeditApostropheSeparator()
            val candidateBarState = remember(
                cs.candidates, cs.candidateComments, cs.inputText, cs.preeditText, cs.isComposing,
                cs.associationCandidates, cs.pendingEnglishText, cs.englishFirstCompletionPending, cs.isShowingRecentClipboard, cs.hasNextPage, cs.hasExpandedExtras,
                cs.calculatorCandidates, handwritingCandidates, handwritingComments, showHandwritingCandidates,
                railExpanded, expandedDataMode, isHandwritingPage, cs.smsVerificationCode, cs.clipboardImage, cs.clipboardExtractedCount,
                cs.candidateFocus, cs.engineRevision, cs.candidateActions, state.inputProfile,
                hardwareCandidateHighlight, glossRevision, japaneseDictRevision, japaneseKanjiRevision,
                auxCommentRevision, auxCommentActive, glossChinese, glossJapanese, glossSwap, preeditApostropheSeparator,
                liveGlide, englishGlide, sentenceEdit, sentenceCode, sentenceWord, sentenceWords, sentenceConfirmed,
                strokeActive, strokeCode, barStrokeIndices, visibleAssociations, sentenceWordIndices, cs.auxCodeLabel, cs.auxCodeLeading, cs.isDeletionRecovery,
            ) {
                if (sentenceEdit != null) {
                    val owner = sentenceEdit!!
                    CandidateBarState.ChineseCandidates(
                        candidates = listOf(owner.sentence(sentenceReplacement(owner))) + sentenceWordIndices.map { sentenceWords[it].text },
                        comments = emptyList(), inputText = sentenceCode,
                        preeditText = sentenceShownCode(owner, sentenceCode, sentenceConfirmed.joinToString("") { it.code },
                            state.inputProfile, state.isAsciiMode, keyboardContext),
                        hasMore = sentenceWordIndices.isNotEmpty(),
                    )
                } else if (showHandwritingCandidates) {
                    CandidateBarState.AssociationOnly(
                        candidates = handwritingCandidates,
                        comments = handwritingComments,
                        highlightIndex = 0,
                    )
                } else if (isHandwritingPage) {
                    // 笔迹确认后与拼音共用上屏联想；新笔迹的识别候选仍由上面的分支优先显示。
                    if (handwritingChinese && visibleAssociations.isNotEmpty())
                        CandidateBarState.AssociationOnly(candidates = visibleAssociations)
                    // 还没写字时出刚到的短信验证码（下面交给候选栏前只留验证码，见 smsCodeOnly）：以前手写页一律空着，
                    // 停在手写页收验证码就看不到（用户 12-08「不太稳定」）。
                    else if (cs.isShowingRecentClipboard && (cs.candidates.isNotEmpty() || cs.clipboardImage != null))
                        CandidateBarState.ClipboardDisplay(candidates = cs.candidates, smsVerificationCode = cs.smsVerificationCode,
                            image = cs.clipboardImage, extractedCount = cs.clipboardExtractedCount.coerceIn(0, cs.candidates.size))
                    else CandidateBarState.Idle
                } else if (englishGlide != null) {
                    CandidateBarState.AssociationOnly(candidates = englishGlide.candidates, highlightIndex = 0)
                } else if (liveGlide != null) {
                    val texts = liveGlide.candidates.map { it.text }
                    val comments = liveGlide.candidates.map { it.comment }
                    val (shownTexts, shownComments) = when {
                        glossSwap -> CandidateGlossary.swapped(texts, comments)
                        glossChinese && auxCommentActive -> texts to com.kingzcheung.xime.rime.AuxCodeComments.annotate(texts, comments)
                        glossChinese -> texts to CandidateGlossary.annotate(texts, comments)
                        else -> texts to comments
                    }
                    CandidateBarState.ChineseCandidates(
                        candidates = shownTexts, comments = shownComments,
                        inputText = liveGlide.inputText, preeditText = liveGlide.preeditText,
                        hasMore = liveGlide.hasNextPage,
                    )
                } else if (cs.englishFirstCompletionPending && cs.pendingEnglishText.isNotEmpty() &&
                    (state.isAsciiMode || state.inputProfile.typesLettersDirectly)) {
                    CandidateBarState.Idle
                } else {
                    // 计算器结果只看候选状态自己带的标记（GitHub #289），不受展开页数据影响。
                    val calculator = cs.showsCalculator
                    val expandedBar = expandedDataMode && !calculator
                    val barTexts = if (expandedBar) railExpanded.map { it.second.text }
                        else barStrokeIndices?.map { cs.candidates[it] } ?: cs.candidates
                    val barComments = if (expandedBar) railExpanded.map { it.second.comment }
                        else barStrokeIndices?.map { cs.candidateComments.getOrElse(it) { "" } } ?: cs.candidateComments
                    val (shownTexts, shownComments) = when {
                        glossSwap -> CandidateGlossary.swapped(barTexts, barComments)
                        glossChinese && auxCommentActive -> barTexts to com.kingzcheung.xime.rime.AuxCodeComments.annotate(barTexts, barComments)
                        glossChinese -> barTexts to CandidateGlossary.annotate(barTexts, barComments)
                        glossJapanese -> barTexts to com.kingzcheung.xime.gloss.JapaneseDictionary.annotate(barTexts, barComments)
                        else -> barTexts to barComments
                    }
                    if (strokeActive && !cs.isComposing && cs.associationCandidates.isNotEmpty() && visibleAssociations.isEmpty())
                        CandidateBarState.AssociationOnly(candidates = emptyList())
                    else CandidateBarState.from(
                        candidates = shownTexts,
                        candidateComments = shownComments,
                        inputText = cs.inputText,
                        // 辅助码只显示在拼音后面（“辅 ky·ˋ”），不进编码、不随回车上屏；无拼音展示串时也保留辅助码标签。
                        preeditText = cs.shownPreedit(state.inputProfile, preeditApostropheSeparator).ifEmpty { cs.inputText }.let { shown ->
                            when {
                                cs.auxCodeLabel.isEmpty() -> shown
                                shown.isEmpty() -> cs.auxCodeLabel
                                else -> "$shown ${cs.auxCodeLabel}"
                            }
                        },
                        isComposing = cs.isComposing,
                        associationCandidates = if (cs.showsTypedEnglishWord) {
                            listOf(cs.pendingEnglishText) + cs.associationCandidates
                        } else {
                            visibleAssociations
                        },
                        isShowingRecentClipboard = cs.isShowingRecentClipboard,
                        hasNextPage = cs.hasNextPage || (cs.candidates.isNotEmpty() &&
                            (cs.hasExpandedExtras || (expandedDataMode && cs.expandedCandidates.any { it.expandedOnly }))),
                        isCalculatorActive = calculator,
                        smsVerificationCode = cs.smsVerificationCode,
                        clipboardImage = cs.clipboardImage,
                        clipboardExtractedCount = cs.clipboardExtractedCount,
                        highlightIndex = if (expandedDataMode || !cs.usesT9CandidateNavigation(state.inputProfile)) 0
                            else cs.highlightedCandidateIndex,
                        hardwareHighlightIndex = hardwareCandidateHighlight,
                        associationHighlightIndex = cs.focusedT9AssociationIndex,
                        deletionRecovery = cs.isDeletionRecovery,
                        auxCodeLeading = cs.auxCodeLeading,
                    )
                }
            }

            val predictionPending = predictionTransition?.collectAsStateWithLifecycle()?.value == true
            var previousBar by remember(state.inputSessionId) { mutableStateOf<CandidateBarState?>(null) }
            SideEffect {
                if (candidateBarState is CandidateBarState.ChineseCandidates || candidateBarState is CandidateBarState.AssociationOnly) {
                    previousBar = candidateBarState.takeUnless { it is CandidateBarState.AssociationOnly && it.deletionRecovery }
                } else if (candidateBarState is CandidateBarState.Idle && !predictionPending) {
                    previousBar = null
                }
            }
            val holdingBar = predictionPending && candidateBarState is CandidateBarState.Idle && previousBar != null
            val correctionVisible = rememberCorrectionMarksVisible()
            val doublePinyinKeysShown = rememberDoublePinyinKeysShown()
            val correctionScheme = remember(state.currentSchemaId) {
                com.kingzcheung.xime.settings.DoublePinyinSchemes.find(state.currentSchemaId)
            }
            // 候选上方那行拼音不管「显示纠错标记」开没开都显示首选的纠正读音；候选旁边的只在开着时显示。
            val allCorrectionMarks = remember(cs.correctedCandidates, correctionScheme, doublePinyinKeysShown) {
                when {
                    correctionScheme == null || !doublePinyinKeysShown -> cs.correctedCandidates
                    else -> cs.correctedCandidates.mapValues { (_, marks) ->
                        com.kingzcheung.xime.rime.CorrectionMarks.doublePinyin(marks, correctionScheme)
                    }
                }
            }
            val correctionMarks = if (correctionVisible) allCorrectionMarks else emptyMap()
            // 贴边拼音的纠正读音可以关（#586）：关掉时照打的字母显示，和气泡一样。
            val lineCorrected = rememberPreeditLineCorrected()
            // 「拼音显示声调」：双拼显示按键时拼音是按键不是拼法，不标。
            val preeditToneData = rememberPreeditToneData(inputPreferences.preeditTones &&
                !(correctionScheme != null && doublePinyinKeysShown))
            // 「学习标记」选了关时不画，候选宽度也按没标记算；学习照常。选了笔画小铅笔，否则小圆点。
            val learnedMarkStyle = rememberLearnedMarkStyle()
            androidx.compose.runtime.CompositionLocalProvider(
                LocalLearnedCandidates provides if (learnedMarkStyle != com.kingzcheung.xime.settings.LearnedMarkStyle.OFF)
                    cs.learnedCandidates else emptySet(),
                LocalLearnedMarkPen provides (learnedMarkStyle == com.kingzcheung.xime.settings.LearnedMarkStyle.PEN),
                LocalCorrectedCandidates provides correctionMarks,
                LocalPreeditLineCorrections provides if (lineCorrected) allCorrectionMarks else emptyMap(),
                LocalPreeditToneData provides preeditToneData,
                // 笔画方案的编码在组字区里自己画（11-23）。
                LocalStrokeGlyphDrawing provides (!state.isAsciiMode &&
                    state.inputProfile.scheme == com.kingzcheung.xime.settings.InputScheme.STROKE),
                LocalSentenceSelection provides sentenceDragOwnerState,
                LocalPreeditOrigin provides preeditOrigin,
                LocalPreeditPopupLiftPx provides preeditLiftPx,
                LocalPreeditBelowWindow provides (state.quickSendEditingItemId ?: "new").takeIf { state.showQuickSendForm },
                LocalSentenceCandidateHighlight provides sentenceEdit?.let { owner ->
                    val replacement = sentenceReplacement(owner)
                    SentenceCandidateHighlight(owner.sentence(replacement), owner.start, owner.start + replacement.length)
                },
                LocalCorrectionFullScheme provides correctionScheme.takeIf { !doublePinyinKeysShown }) {
            val shapeAuxActive = inputPreferences.doublePinyinAuxCode &&
                com.kingzcheung.xime.service.AuxCodeController.shapeAuxSupports(state.inputProfile, hardwareKeyboardConnected)
            val auxBarChipShown = auxCodeChipShown(
                layoutSupports = com.kingzcheung.xime.service.AuxCodeController.layoutSupports(state.inputProfile),
                isAsciiMode = state.isAsciiMode,
                isComposing = cs.isComposing,
                inputText = cs.inputText,
                auxCodeOpen = cs.auxCodeOpen,
                chipTriggerEnabled = inputPreferences.auxCodeShowChip,
                strokeToneEnabled = inputPreferences.auxCodeStroke || inputPreferences.auxCodeTone,
                shapeAuxActive = shapeAuxActive,
            )
            val effectiveCandidateBarState = if (barPage is KeyboardPage.Overlay) CandidateBarState.Idle
                // 语音常驻时只出刚到的短信验证码；手写面板（拔笔自动打开的临时手写与手写方案）照常显示复制内容气泡。
                else if (candidateBarState is CandidateBarState.ClipboardDisplay && state.voiceSticky)
                    CandidateBarState.smsCodeOnly(candidateBarState)
                else if (holdingBar) previousBar!! else candidateBarState
            val guardCandidateBar = (isHandwritingPage || strokeDrawing) &&
                effectiveCandidateBarState !is CandidateBarState.Idle &&
                effectiveCandidateBarState !is CandidateBarState.ClipboardDisplay
            ScaledCandidateBar(candidateBarScaleState.floatValue) {
            CandidateBar(
                // 手写触摸守卫已随手写移除；笔画辅助仍由键区滑动接管，候选栏不拦横向滚动（12-08）。
                modifier = Modifier
                    .then(if (holdingBar) Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                .changes.forEach { it.consume() }
                        }
                    }
                } else Modifier)
                    .then(if (arrangePreview == null || onPreviewArrangePositioned == null) Modifier
                        else Modifier.onGloballyPositioned { arrangePreview.positioned(it, true, onPreviewArrangePositioned) })
                    .clipboardPanelExpandGesture().drawWithContent {
                    drawContent()
                    InputLatencyTrace.finish(candidateState.value.traceEventId, "draw-submitted")
                },
                state = effectiveCandidateBarState,
                glidePreviewText = glideCandidatePreview.value,
                isGlidePreview = liveGlide != null || englishGlide != null,
                directEnglishInput = state.isAsciiMode || state.inputProfile.typesLettersDirectly,
                handwritingReadings = false,
                auxCodeShown = auxBarChipShown,
                auxCodeOpen = cs.auxCodeOpen,
                onAuxCode = {
                    onHapticFeedback?.invoke()
                    callbacks.onKeyPress(com.kingzcheung.xime.service.AuxCodeController.KEY, false)
                },
                page = barPage,
                candidatePageExpanded = candidatePageExpanded,
                strokeFilterLabel = "",
                strokePreedit = if (strokeActive) candidateStrokeLabel(strokeCode) else "",
                // #860 改局部时左边总有一个写着「取消」的键：放弃这次修改，回到改之前的整句（不上屏、不清空）。
                editCancelLabel = if (sentenceEdit != null && !strokeActive) "取消" else "",
                commentsAreGlosses = glossChinese && CandidateGlossary.isLoaded,
                showNumberLabels = hardwareKeyboardConnected && !state.isAsciiMode && cs.pendingEnglishText.isEmpty() &&
                    !showHandwritingCandidates && !expandedDataMode,
                isFloatingMode = state.isFloatingMode,
                isVoiceSticky = state.voiceSticky,
                voiceAmplitude = voiceAmplitudeState.value,
                voiceSpectrum = voiceSpectrumState.value,
                voiceRecognitionState = state.voiceRecognitionState,
                voicePluginName = state.voicePluginName,
                toolbarActions = toolbarQuickActions,
                hiddenActivePanels = hiddenLeadingPanels,
                visuals = CandidateBarVisuals(
                    backgroundColor = if (themeScheme.look?.candidateBarDistinctSurface == true) {
                        KeyboardThemes.getCandidateBarBackgroundColor(state.themeId, state.isDarkTheme)
                    } else Color.Transparent,
                    textColor = candidateTextColor,
                    dividerColor = dividerColor,
                    accentColor = accentColor,
                    selectedTextColor = candidateSelectedTextColor,
                    isDarkTheme = state.isDarkTheme,
                    preeditBackgroundColor = keyBgColor,
                ),
                callbacks = CandidateBarCallbacks(
                    onVisibleCandidatesChanged = {
                        visibleBarCandidates = it
                        visibleBarCandidateRevision = cs.engineRevision
                        visibleBarUsesExpanded = expandedDataMode
                    },
                    onVisibleAssociationsChanged = { visibleBarAssociations = it },
                    onReorderToolbar = if (inlineEditor.active) null else callbacks.onUpdateToolbarButtons?.let { save ->
                        { ids -> save(reorderVisibleToolbar(state.toolbarButtons, ids)) }
                    },
                    onCancelInput = {
                        if (sentenceApplying && sentenceEdit?.t9SameReading == true) return@CandidateBarCallbacks
                        if (cs.isDeletionRecovery && cs.deletionRecovery !== candidateState.value.associationCandidates) return@CandidateBarCallbacks
                        if (strokeActive) { clearCandidateStroke(); return@CandidateBarCallbacks }
                        if (sentenceEdit != null) {
                            closeSentenceEdit()
                            viewModel.setCandidatePageExpanded(false)
                            return@CandidateBarCallbacks
                        }
                        closePreeditEditor()
                        toolbarFeedback()
                        viewModel.setCandidatePageExpanded(false)
                        if (showHandwritingCandidates) {
                            clearHandwriting()
                        } else if (candidateBarState is CandidateBarState.AssociationOnly &&
                            cs.pendingEnglishText.isEmpty() && callbacks.onClearAssociation != null) {
                            callbacks.onClearAssociation.invoke()
                        } else {
                            callbacks.onKeyPress("clear_composition", false)
                        }
                    },
                    onDismissClipboardPreview = {
                        toolbarFeedback()
                        callbacks.onDismissClipboardPreview?.invoke()
                    },
                    onDismissInlineSuggestions = {
                        toolbarFeedback()
                        callbacks.onDismissInlineSuggestions?.invoke()
                    },
                    onOpenClipboard = {
                        toolbarFeedback()
                        callbacks.onDismissClipboardPreview?.invoke()
                        viewModel.showOverlay(OverlayRoute.Clipboard(0))
                    },
                    onClipboardImageSelect = callbacks.onClipboardImageSelect,
                    onExpandClipboardImages = callbacks.onExpandClipboardImages,
                    onCandidateSelect = select@{ index ->
                        if (sentenceEdit != null) {
                            if (index == 0) applySentenceEdit(true)
                            else if (sentenceWordsCode == sentenceCode && sentenceWordsSelection == sentenceSelected)
                                sentenceWordIndices.getOrNull(index - 1)?.let { sentenceWords.getOrNull(it) }?.let { selectSentenceCandidate(it) }
                            return@select
                        }
                        if (liveGlide != null || englishGlide != null) return@select
                        val global = !showHandwritingCandidates && expandedDataMode && !cs.showsCalculator
                        // 单字/笔画筛选后的栏内位置要先还原成所见列表的全局或原页位置，再核对这一个词。
                        val original = if (global) railExpanded.getOrNull(index)?.first ?: return@select
                            else if (barStrokeIndices != null) (barStrokeIndices.getOrNull(index) ?: return@select)
                            else index
                        val selected = if (showHandwritingCandidates || callbacks.isCandidateSnapshotCurrent(cs)) original
                            else callbacks.candidateMenu.movedTapIndex(cs, original, global) ?: return@select
                        closePreeditEditor()
                        if (showHandwritingCandidates && index in handwritingCandidates.indices) {
                            selectHandwriting(index)
                        } else if (global) {
                            callbacks.onGlobalCandidateSelect?.let { clearCandidateStroke(); it(selected) }
                        } else {
                            clearCandidateStroke()
                            callbacks.onCandidateSelect(selected)
                        }
                    },
                    onCandidateStripScrolled = {
                        if (sentenceEdit != null) return@CandidateBarCallbacks
                        // 展开着滑候选栏：收起展开页，候选栏接着用展开列表滑下去，同一个候选不出现两次。
                        if (candidatePageExpanded) {
                            viewModel.setCandidateStripExtended(true)
                            viewModel.setCandidatePageExpanded(false)
                        }
                    },
                    onCandidateStripNearEnd = {
                        // 只在引擎第一页、没有键盘焦点时接：展开列表从第一个候选排起，位置才对得上。
                        if (!candidatePageExpanded && !showHandwritingCandidates && cs.hasNextPage &&
                            !cs.hasPrevPage && cs.candidateFocus == null) callbacks.onExtendCandidateStrip?.invoke()
                    },
                    onCandidateLongPress = { index ->
                        if (sentenceEdit != null) return@CandidateBarCallbacks
                        if (cs.showsCalculator) return@CandidateBarCallbacks
                        // 手写候选：读手写列表（不是引擎列表），长按＝忘掉这个字从手写里学到的笔迹
                        val handwritingWord = if (showHandwritingCandidates) handwritingCandidates.getOrNull(index) else null
                        val railEntry = if (expandedDataMode && !showHandwritingCandidates) railExpanded.getOrNull(index) else null
                        val localIdx = barStrokeIndices?.getOrNull(index) ?: index
                        val word = railEntry?.second?.text
                            ?: cs.candidates.getOrNull(localIdx)
                        if (!word.isNullOrEmpty()) {
                            val first = (railEntry?.first ?: index) == 0
                            val parts = sentenceParts(callbacks, cs, word, first = first, state.inputProfile, inputPreferences.sentenceDragEdit)
                            val swap = if (glossSwap) null else t9SameReadingSwap(callbacks, cs, word, first, state.inputProfile,
                                state.isAsciiMode) { start, end -> openT9SameReading(start, end, cs) }
                            val tones = emojiTones(callbacks, cs, word, state.inputProfile) { toned ->
                                if (callbacks.isCandidateSnapshotCurrent(cs)) callbacks.onEmojiCandidateTone?.invoke(
                                    railEntry?.first ?: index, railEntry != null, word, toned)
                            }
                            deletePending = DeletePendingWord(word, pin = pinChoice(callbacks, cs, word), parts = parts, swap = swap, tones = tones) {
                                if (!callbacks.isCandidateSnapshotCurrent(cs)) {
                                    android.widget.Toast.makeText(keyboardContext, "选词状态已变化，请重试", android.widget.Toast.LENGTH_SHORT).show()
                                    return@DeletePendingWord
                                }
                                if (railEntry != null) {
                                    callbacks.onGlobalCandidateDelete?.invoke(railEntry.first)
                                } else {
                                    callbacks.onCandidateDelete?.invoke(localIdx)
                                }
                            }
                        }
                    },
                    onAssociationLongPress = { index ->
                        if (sentenceEdit != null || cs.isShowingRecentClipboard || cs.isDeletionRecovery ||
                            cs.isDigitPhraseList || cs.isFieldPhraseList) return@CandidateBarCallbacks
                        if (cs.showsTypedEnglishWord) {
                            // 下标 0 是正在输入的原词，下标 >= 1 才是英文/字母补全候选。
                            val word = if (index >= 1) cs.associationCandidates.getOrNull(index - 1) else null
                            if (!word.isNullOrEmpty()) {
                                deletePending = DeletePendingWord(word, "忘掉英文补全「$word」？个人学过的会被删掉，词库词会排到后面。") {
                                    callbacks.onAssociationDelete?.invoke(word)
                                }
                            }
                        } else {
                            val word = visibleAssociations.getOrNull(index)
                            if (!word.isNullOrEmpty()) {
                                deletePending = DeletePendingWord(word, "忘掉联想词「$word」？当前上文后不再推荐它，以后手动输入会自动恢复。") {
                                    callbacks.onAssociationDelete?.invoke(word)
                                }
                            }
                        }
                    },
                    allowSingleCharacterEdit = usesSentenceDragEdit(state.inputProfile) || usesT9DragReselect(state.inputProfile),
                    // 改词时重新拖选只在首选上标出范围，松手才换段；不去动输入框里的预览。
                    onSentenceSelectionChange = { start, end -> if (sentenceEdit == null) updateSentenceDrag(start, end, cs.engineRevision) },
                    onSentenceSelectionEnd = { if (sentenceEdit == null) endSentenceDrag() },
                    onSentenceSelection = if (sentenceEdit != null && sentenceEdit?.t9SameReading == false) { start, end ->
                        reselectSentenceEdit(start, end)
                    } else if (sentenceEdit == null && !showHandwritingCandidates && !glossSwap &&
                        !state.isAsciiMode && (usesSentenceDragEdit(state.inputProfile) ||
                            usesT9DragReselect(state.inputProfile) && callbacks.onReselectSentenceRange != null) &&
                        !expandedDataMode && sentenceDragApplies(cs.candidates.firstOrNull(), inputPreferences.sentenceDragEdit)) { start, end ->
                        // 按字数不按 UTF-16 长度：补充平面的生僻字（𠮷）占两个 char，仍是一个字，走单字改。
                        if (usesT9DragReselect(state.inputProfile) && spansSeveralCharacters(cs.candidates.firstOrNull(), start, end)) {
                            val sentence = cs.candidates.firstOrNull()
                            if (sentence != null && callbacks.isCandidateSnapshotCurrent(cs))
                                callbacks.onReselectSentenceRange?.invoke(sentence, start, end)
                        } else callbacks.onOpenSentenceEdit?.invoke(start, end, cs.engineRevision) { owner ->
                            if (owner != null && callbacks.isCandidateSnapshotCurrent(cs)) {
                                beginSentenceEdit(owner)
                            } else if (callbacks.isCandidateSnapshotCurrent(cs)) {
                                android.widget.Toast.makeText(quickContext, "这句话暂时无法按字对应编码", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else null,
                    onClearAssociation = {
                        toolbarFeedback()
                        if (showHandwritingCandidates) {
                            clearHandwriting()
                        } else {
                            callbacks.onClearAssociation?.invoke()
                        }
                    },
                    onLogoClick = {
                        if (arrangePreview != null) return@CandidateBarCallbacks
                        toolbarFeedback()
                        viewModel.showOverlay(OverlayRoute.Menu)
                    },
                    onBack = {
                        toolbarFeedback()
                        if (inlineEditor.active) inlineEditor.cancel()
                        if (page is KeyboardPage.Overlay) {
                            viewModel.backFromOverlay()
                        } else if (isHandwritingPage) {
                            callbacks.onHandwritingToggle?.invoke()
                        } else if (showHandwritingCandidates) {
                            clearHandwriting()
                        } else if (page is KeyboardPage.Panel) {
                            viewModel.exitPanel()
                        } else {
                            viewModel.setCandidatePageExpanded(false)
                        }
                    },
                    onHideKeyboard = {
                        if (arrangePreview != null) return@CandidateBarCallbacks
                        toolbarFeedback()
                        callbacks.onHideKeyboard?.invoke()
                        viewModel.resetKeyboard(state.isAsciiMode, state.currentSchemaId)
                    },
                    onSaveQuickActions = {
                        toolbarFeedback()
                        callbacks.onUpdateQuickActions?.invoke(inlineEditor.finish())
                    },
                    onEditQuickActions = startInlineEditing,
                    onCollapseCandidates = {
                        toolbarFeedback()
                        viewModel.setCandidatePageExpanded(false)
                    },
                    onShowMoreCandidates = {
                        toolbarFeedback()
                        candidatePageOpening++
                        viewModel.setCandidatePageExpanded(true)
                        // 拉取跨页全量候选（展开页数据源，含首次展开）
                        if (sentenceEdit == null && candidateBarState !is CandidateBarState.AssociationOnly) callbacks.onRequestExpandedCandidates?.invoke()
                    },
                    onInputTextClick = {
                        if (candidateState.value.inputText.isNotEmpty()) {
                            callbacks.onClipboardSelect?.invoke(candidateState.value.inputText)
                        }
                    },
                    onAssociationSelect = select@{ index ->
                        if (englishGlide != null || liveGlide != null) return@select
                        if (showHandwritingCandidates && index in handwritingCandidates.indices) {
                            selectHandwriting(index)
                        } else {
                            val sourceIndex = if (strokeActive) associationIndices.getOrNull(index) ?: return@select else index
                            val current = candidateState.value
                            if ((cs.isDeletionRecovery || current.isDeletionRecovery) &&
                                cs.associationCandidates !== current.associationCandidates) return@select
                            callbacks.onAssociationSelect?.let { clearCandidateStroke(); it(sourceIndex) }
                            // 展开着点栏里的联想和点展开页里的一样：上屏后收起。
                            if (candidatePageExpanded) viewModel.setCandidatePageExpanded(false)
                        }
                    },
                ),
                inlineSuggestions = if (barPage is KeyboardPage.Overlay) emptyList<Any>() else inlineSuggestions,
                showPreeditPreview = preeditEditSession == null,
                inlinePreeditEditor = drawPreeditEditor,
                onEditPreedit = if (liveGlide == null && englishGlide == null && glideCandidatePreview.value.isEmpty() && !state.isAsciiMode && !isHandwritingPage &&
                    com.kingzcheung.xime.rime.PinyinEditBuffer.supports(state.currentSchemaId) &&
                    callbacks.onOpenPreeditEditor != null) ({ letters: Int? ->
                    // 点在拼音哪里，打开后光标就放在哪里（排在打开之后执行，和打开前按的方向键同一条队列）。
                    if (letters != null) pendingPreeditMoves.add("preedit_cursor:letters:$letters")
                    openPreeditEditor()
                }) else null,
            )
            }
            }
            }
            // 量候选栏的顶边：不占地方的标记，位置就是上面各栏加起来的高度。
            Spacer(Modifier.onPlaced { aboveCandidateBarPx.intValue = it.positionInParent().y.roundToInt() })
            // Opening a tool must not insert a row and shrink the underlying handwriting canvas.
            // 「整行」拼音是候选栏上面多出来的一行，只给这条主候选栏（键盘已按 preeditStripDp 加高）。
            if (!state.handwritingExpanded || candidatePageExpanded) {
                CompositionLocalProvider(LocalPreeditStripRow provides state.preeditStripDp.dp) { renderCandidateBar(page) }
            }

            val renderExpandedCandidates: @Composable () -> Unit = {
                val cs = candidateState.value
                // 候选展开页：候选栏的在位展开态（顶部即真实候选栏，实时跟随编码/删除变化）。
                // 数据源为服务层的跨页全量候选（expandedCandidates），行分组惰性渲染
                // （LazyColumn 只画可见行），可上下滑动 + 翻页键滚动一屏，不驱动 rime 翻页。
                val allExpanded = candidateState.value.expandedCandidates
                val expandedStrokeFilterAllowed = expandedStrokeFilterShown(
                    isAsciiMode = state.isAsciiMode,
                    showHandwritingCandidates = showHandwritingCandidates,
                    hasStrokeTable = strokeTable != null,
                    isChinese = state.inputProfile.language == InputLanguage.CHINESE,
                    strokeToneEnabled = inputPreferences.auxCodeStroke,
                    strokeAssistSlideEnabled = inputPreferences.strokeAssistSlideActive,
                )
                val strokeActive = expandedStrokeFilterAllowed && strokeCode.isNotEmpty() && strokeTable != null
                val associationIndices = cs.associationCandidates.indices.filter {
                    !strokeActive || strokeTable!!.matches(cs.associationCandidates[it], strokeCode)
                }
                val visibleAssociations = associationIndices.map { cs.associationCandidates[it] }
                // 左栏符号复刻当前键盘左栏：九键/笔画各自的可自定义 side_symbols
                // （configVersion 参与重组，保证设置改动后刷新）；其余布局用默认快捷符号
                val configVersion by KeysConfigHelper.configVersion.collectAsStateWithLifecycle()
                // 默认标点跟着全角/半角，和键盘左栏同一份（SideSymbolTarget.defaults，GitHub 620）。
                val railFullWidth = LocalKeyboardPunctuation.current?.full ?: true
                val customRailSymbols = remember(configVersion, keyboardState, railFullWidth) {
                    when (keyboardState) {
                        is KeyboardLayoutState.T9Pinyin -> SideSymbolTarget.T9.defaults(railFullWidth)
                        is KeyboardLayoutState.Stroke -> SideSymbolTarget.STROKE.defaults(railFullWidth)
                        else -> null
                    }
                }
                val isT9Layout = keyboardState is KeyboardLayoutState.T9Pinyin
                val syllableRevision = candidateState.value.engineRevision
                // 九键左边本来就是拼音栏（LayoutFeatures 里登记的例外）；别的布局，内置、自建、合并键都有。
                val canChooseSyllable = sentenceEdit == null && !isT9Layout && !state.isAsciiMode &&
                    com.kingzcheung.xime.settings.LayoutFeatures.supports(
                        com.kingzcheung.xime.settings.LayoutFeature.SYLLABLE_RAIL, state.inputProfile) &&
                    state.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE &&
                    state.inputProfile.capabilities.editablePinyin && candidateState.value.isComposing
                val merged14 = state.inputProfile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14
                // 选音和撤销已经返回新一版读音，保留到下一帧，避免等第二次查询时退格误删原码。
                var syllableSnapshot by remember(state.inputSessionId, state.currentSchemaId, state.inputProfile.layout, canChooseSyllable) {
                    mutableStateOf<PinyinSyllableChoices?>(null)
                }
                val syllableChoices = syllableSnapshot?.takeIf { it.engineRevision == syllableRevision }
                // 查询简拼读音时不能短暂露出会直接上屏的符号，也不能沿用上一次输入的可点选项。
                var syllablePending by remember(state.inputSessionId, state.currentSchemaId, state.inputProfile.layout, syllableRevision, canChooseSyllable) {
                    mutableStateOf(canChooseSyllable && syllableChoices == null && callbacks.onRequestPinyinSyllables != null)
                }
                var syllableRequest by remember { mutableIntStateOf(0) }
                var pendingEdit by remember { mutableStateOf<PendingSyllableEdit?>(null) }
                DisposableEffect(state.inputSessionId, state.currentSchemaId, state.inputProfile.layout, canChooseSyllable) {
                    onDispose { pendingEdit = null }
                }
                fun currentSyllable(owner: PinyinSyllableChoices): Boolean {
                    val current = candidateState.value
                    return current.isComposing && owner.inputSessionId == state.inputSessionId && owner.schemaId == state.currentSchemaId &&
                        owner.engineRevision == current.engineRevision && owner.inputText == current.inputText
                }
                // index 为空表示撤销。每次只发一个编辑，连按退格需等上一个编辑返回最新的锁定数。
                fun editSyllable(owner: PinyinSyllableChoices, index: Int?, deletes: Int = 0) {
                    val edit = PendingSyllableEdit(owner, deletes)
                    pendingEdit = edit
                    fun finish(updated: PinyinSyllableChoices?, notConsumed: Boolean = false) {
                        if (pendingEdit !== edit) return
                        pendingEdit = null
                        // 拒绝选音时原快照仍有效。换码后到达的失败回调不能触发普通删除。
                        val next = updated ?: owner
                        if (!currentSyllable(next)) return
                        syllableSnapshot = next
                        if (owner.inputText != next.inputText) return
                        if (notConsumed) edit.deletes++
                        if (edit.deletes == 0) return
                        if (!notConsumed && next.chosen > 0 && callbacks.onUndoPinyinSyllable != null) {
                            editSyllable(next, null, edit.deletes - 1)
                        } else repeat(edit.deletes) {
                            if (currentSyllable(next)) callbacks.onKeyPress("delete", false)
                        }
                    }
                    if (index != null) callbacks.onSelectPinyinSyllable?.invoke(owner, index) { finish(it) }
                    else callbacks.onUndoPinyinSyllable?.invoke(owner, { finish(null, notConsumed = true) }) { finish(it) }
                }
                LaunchedEffect(canChooseSyllable, syllableRevision, state.inputSessionId, state.currentSchemaId, state.inputProfile.layout) {
                    val request = ++syllableRequest
                    if (pendingEdit?.owner?.engineRevision != syllableRevision) pendingEdit = null
                    if (syllablePending) callbacks.onRequestPinyinSyllables?.invoke(syllableRevision) { choices ->
                        if (request == syllableRequest && candidateState.value.engineRevision == syllableRevision) {
                            syllableSnapshot = choices
                            syllablePending = false
                        }
                    }
                    try { kotlinx.coroutines.awaitCancellation() }
                    finally { if (request == syllableRequest) syllableRequest++ }
                }
                val railPinyinOptions =
                    if (isT9Layout) t9Controller.firstOptions.map { it.label }
                    else syllableChoices?.labels.orEmpty()
                val railPinyinNear = if (isT9Layout) t9Controller.firstOptions.map { it.near } else emptyList()
                val railSelectedPinyinIndex =
                    if (isT9Layout && t9Controller.leftPanelState ==
                        T9InputController.LeftPanelState.SELECTION
                    ) t9Controller.firstOptions.indexOf(t9Controller.selectedOption)
                    else if (!isT9Layout) syllableChoices?.selectedIndex ?: -1 else -1
                // 仅过滤并保留引擎索引；换行在候选区测得实际可用宽度后进行。
                val glossExpanded = !state.isAsciiMode && state.inputProfile.language == InputLanguage.CHINESE
                val expandedGlossRevision = CandidateGlossary.revision
                val expandedAuxRevision = com.kingzcheung.xime.rime.AuxCodeComments.revision
                val expandedAuxActive = com.kingzcheung.xime.rime.AuxCodeComments.isActive
                val expandedJapaneseCandidateReadings = rememberJapaneseCandidateReadings()
                val glossExpandedJapanese = !state.isAsciiMode && state.inputProfile.language == InputLanguage.JAPANESE &&
                    expandedJapaneseCandidateReadings
                val expandedJaRevision = com.kingzcheung.xime.gloss.JapaneseDictionary.revision
                val japaneseKanjiRevision = com.kingzcheung.xime.handwriting.JapaneseKanjiReadings.revision
                val currentEntries = remember(allExpanded, singleCharFilter, visibleBarCandidates, glossExpanded, glossExpandedJapanese, expandedGlossRevision, expandedJaRevision, japaneseKanjiRevision, expandedAuxRevision, expandedAuxActive, strokeCode, strokeTable, strokeActive) {
                    ExpandedCandidatePager.filterIndices(allExpanded, singleCharFilter).filter { gi ->
                        !strokeActive || strokeTable!!.matches(allExpanded[gi].text, strokeCode)
                    }.map { gi ->
                        val comment = allExpanded[gi].comment
                        CandidateEntry(allExpanded[gi].text,
                            when {
                                glossExpanded && expandedAuxActive -> com.kingzcheung.xime.rime.AuxCodeComments.annotate(allExpanded[gi].text, comment)
                                glossExpanded -> CandidateGlossary.annotate(allExpanded[gi].text, comment)
                                glossExpandedJapanese -> com.kingzcheung.xime.gloss.JapaneseDictionary.annotate(listOf(allExpanded[gi].text), listOf(comment)).first()
                                else -> comment
                            }, gi)
                    }.let { entries ->
                        // Exclude only the exact rendered bar prefix while keeping expanded-only extras the bar skipped.
                        val expandedOnlyIndices = allExpanded.indices.filterTo(HashSet()) { allExpanded[it].expandedOnly }
                        remainingCandidates(entries, visibleBarCandidates, expandedOnlyIndices)
                    }
                }
                var lastExpandedFrame by remember(candidatePageOpening, state.inputSessionId, singleCharFilter, strokeCode) {
                    mutableStateOf(0L to emptyList<CandidateEntry>())
                }
                val expandedReady = cs.expandedCandidatesLoaded && visibleBarUsesExpanded &&
                    visibleBarCandidateRevision == cs.engineRevision
                SideEffect {
                    if (expandedReady) lastExpandedFrame = cs.engineRevision to currentEntries
                }
                // Keep the previous frame until both sides have measured the new revision.
                val expandedEntries = if (!expandedReady && cs.candidates.isNotEmpty()) lastExpandedFrame.second else currentEntries
                val displayedExpandedRevision = if (!expandedReady && cs.candidates.isNotEmpty()) lastExpandedFrame.first else cs.engineRevision
                val candidateQwerty = remember(configVersion, keyboardState, state.inputProfile,
                    inputPreferences.splitKeyboardEnabled, underlyingPage) {
                    val ascii = keyboardState is KeyboardLayoutState.English
                    val usesQwerty = underlyingPage == KeyboardPage.Main(MainType.FULL) &&
                        (ascii || keyboardState is KeyboardLayoutState.Chinese &&
                            state.inputProfile.layout.kind in setOf(
                                com.kingzcheung.xime.settings.LayoutKind.ALPHABETIC,
                                com.kingzcheung.xime.settings.LayoutKind.MERGED))
                    if (!usesQwerty) null else {
                        val custom = KeysConfigHelper.letterLayout(state.currentSchemaId, ascii)
                        candidateQwertyGeometry(custom?.typingRows() ?: KeysConfigHelper.getKeyRows(state.currentSchemaId, ascii),
                            fourteenKey = !ascii && state.inputProfile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14,
                            custom = custom != null,
                            split = inputPreferences.splitKeyboardEnabled && supportsSplitKeyboard(state.currentSchemaId, ascii))
                    }
                }
                val barAssociationCount = visibleBarAssociations.size
                // 栏里的联想序号：英文打字时第一个是已打的原词（[associationWordAt] 同一规矩），展开页接着往下排。
                val barAssociationWords = if (cs.showsTypedEnglishWord)
                    listOf(cs.pendingEnglishText) + visibleAssociations else visibleAssociations
                val auxPrefs = remember(keyboardContext) {
                    com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(keyboardContext)
                }
                var strokeFilterFromFirst by remember(auxPrefs, state.inputProfile) {
                    mutableStateOf(
                        com.kingzcheung.xime.service.AuxCodeController.isFromFirst(auxPrefs, state.inputProfile),
                    )
                }
                DisposableEffect(auxPrefs, state.inputProfile) {
                    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, k ->
                        if (k == com.kingzcheung.xime.service.AuxCodeController.FROM_FIRST_KEY) {
                            strokeFilterFromFirst =
                                com.kingzcheung.xime.service.AuxCodeController.isFromFirst(p, state.inputProfile)
                        }
                    }
                    auxPrefs.registerOnSharedPreferenceChangeListener(listener)
                    onDispose { auxPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
                }
                CandidatePage(
                    state = CandidatePageState(
                        candidates = sentenceEdit?.let {
                            sentenceWords.mapIndexedNotNull { index, word ->
                                if (!strokeActive || strokeTable!!.matches(word.text, strokeCode)) CandidateEntry(word.text, globalIndex = index) else null
                            }
                        } ?: expandedEntries,
                        barHasCandidates = sentenceEdit == null && visibleBarCandidates.isNotEmpty(),
                        engineRevision = displayedExpandedRevision,
                        associationCandidates = if (sentenceEdit != null) emptyList() else barAssociationWords.drop(barAssociationCount),
                        // 笔画筛选仅在开启了「笔画与声调辅助」或「笔画辅助」时显示，关闭后不干扰双拼直接辅助或普通展开选词。
                        onStroke = if (expandedStrokeFilterAllowed) ::addCandidateStroke else null,
                        strokeCode = strokeCode,
                        auxCodeActive = cs.auxCodeLabel.isNotEmpty(),
                        strokeFilterFromFirst = strokeFilterFromFirst,
                        onToggleStrokeFilterMode = if (expandedStrokeFilterAllowed && cs.isComposing && sentenceEdit == null) {
                            {
                                onHapticFeedback?.invoke()
                                callbacks.onKeyPress(com.kingzcheung.xime.service.AuxCodeController.TOGGLE_MODE_KEY, false)
                            }
                        } else null,
                        onClearStrokes = ::clearCandidateStroke,
                        backgroundColor = keyboardBgColor,
                        textColor = candidateTextColor,
                        keyBackgroundColor = keyBgColor,
                        bottomPaddingDp = renderedBottomPaddingDp,
                        singleCharFilter = singleCharFilter,
                        // 拼音还在组字、却查不出能改的读音（导入方案的编码对不上、打了辅助码）：左栏空着，
                        // 不换成会直接上屏的标点（#847）；不在组字时 canChooseSyllable 为假，照旧是快捷标点。
                        railSymbols = if (sentenceEdit != null || syllablePending || canChooseSyllable && (merged14 || syllableChoices == null))
                            emptyList() else customRailSymbols?.takeIf { it.isNotEmpty() },
                        railPinyinOptions = if (sentenceEdit != null) sentenceOptions.map { it.pinyin } else railPinyinOptions,
                        railSyllableStart = syllableChoices?.options?.firstOrNull()?.start,
                        railPinyinNear = railPinyinNear,
                        choosingMergedLetter = syllableChoices?.letterGroup != null,
                        railSelectedPinyinIndex = if (sentenceEdit != null) sentenceOptions.indexOfFirst { it.selected } else railSelectedPinyinIndex,
                        railAccentColor = accentColor,
                        enterKeyText = state.enterKeyText,
                        matchT9Geometry = isT9Layout,
                        qwertyGeometry = candidateQwerty,
                        floating = state.isFloatingMode,
                        singleCharacterSourceSize = if (singleCharFilter) allExpanded.size else 0,
                    ),
                    callbacks = CandidatePageCallbacks(
                        // 纵向展开候选列表只做上下滚动，禁止列表区左右横滑拖拽（候选栏顶条自身的左右拉收起不受影响）。
                        onCollapse = null,
                        onCandidateSelect = { entry ->
                            if (sentenceEdit != null) {
                                if (sentenceWordsCode == sentenceCode && sentenceWordsSelection == sentenceSelected) sentenceWords.getOrNull(entry.globalIndex)?.let {
                                    selectSentenceCandidate(it)
                                }
                                return@CandidatePageCallbacks
                            }
                            if (!expandedReady || !candidateState.value.expandedCandidatesLoaded) return@CandidatePageCallbacks
                            val selected = if (callbacks.isCandidateSnapshotCurrent(cs)) entry.globalIndex
                                else callbacks.candidateMenu.movedTapIndex(cs, entry.globalIndex, true) ?: return@CandidatePageCallbacks
                            callbacks.onGlobalCandidateSelect?.let { clearCandidateStroke(); it(selected) }
                        },
                        onCandidateLongPress = { entry ->
                            if (sentenceEdit != null || cs.showsCalculator ||
                                state.inputProfile.language == com.kingzcheung.xime.settings.InputLanguage.JAPANESE) return@CandidatePageCallbacks
                            if (!expandedReady || !candidateState.value.expandedCandidatesLoaded) return@CandidatePageCallbacks
                            // 长按删除自造词：与候选栏共用确认弹窗
                            val word = cs.expandedCandidates
                                .getOrNull(entry.globalIndex)?.text
                            if (!word.isNullOrEmpty()) {
                                onHapticFeedback?.invoke()
                                val parts = sentenceParts(callbacks, cs, word, first = entry.globalIndex == 0, state.inputProfile, inputPreferences.sentenceDragEdit)
                                val swap = t9SameReadingSwap(callbacks, cs, word, entry.globalIndex == 0,
                                    state.inputProfile, state.isAsciiMode) { start, end -> openT9SameReading(start, end, cs) }
                                val tones = emojiTones(callbacks, cs, word, state.inputProfile) { toned ->
                                    if (callbacks.isCandidateSnapshotCurrent(cs))
                                        callbacks.onEmojiCandidateTone?.invoke(entry.globalIndex, true, word, toned)
                                }
                                deletePending = DeletePendingWord(word, pin = pinChoice(callbacks, cs, word), parts = parts, swap = swap, tones = tones) {
                                    if (!callbacks.isCandidateSnapshotCurrent(cs)) {
                                        android.widget.Toast.makeText(keyboardContext, "选词状态已变化，请重试", android.widget.Toast.LENGTH_SHORT).show()
                                        return@DeletePendingWord
                                    }
                                    callbacks.onGlobalCandidateDelete?.invoke(entry.globalIndex)
                                }
                            }
                        },
                        onToggleSingleCharFilter = {
                            onHapticFeedback?.invoke()
                            viewModel.toggleSingleCharFilter()
                        }.takeIf { sentenceEdit == null && (cs.isComposing || cs.candidates.isNotEmpty()) },
                        onMoreSingleCharacters = callbacks.onSingleCharFilterOn.takeIf {
                            sentenceEdit == null && singleCharFilter && cs.expandedCandidatesLoaded &&
                                (expandedReady || currentEntries.isEmpty())
                        },
                        onAssociationSelect = select@{ index ->
                            val rawIndex = index + barAssociationCount
                            val englishPrefix = if (cs.pendingEnglishText.isNotEmpty() && cs.englishReplaceSupported) 1 else 0
                            val sourceIndex = if (strokeActive && rawIndex >= englishPrefix) {
                                (associationIndices.getOrNull(rawIndex - englishPrefix) ?: return@select) + englishPrefix
                            } else {
                                rawIndex
                            }
                            val word = barAssociationWords.getOrNull(rawIndex) ?: return@select
                            val current = candidateState.value
                            if (cs.pendingEnglishText != current.pendingEnglishText ||
                                com.kingzcheung.xime.service.associationWordAt(current, sourceIndex) != word) return@select
                            callbacks.onAssociationSelect?.let { clearCandidateStroke(); it(sourceIndex) }
                            viewModel.setCandidatePageExpanded(false)
                        },
                        onRailPinyinSelect = { index ->
                            if (sentenceEdit != null) {
                                val owner = sentenceEdit
                                val option = sentenceOptions.getOrNull(index).takeIf { sentenceWordsCode == sentenceCode }
                                if (owner != null && option != null) {
                                    clearCandidateStroke()
                                    sentenceSelected = sentenceSelected.takeWhile { it.end <= option.start } + option
                                    refreshSentenceWords(owner)
                                }
                            } else if (isT9Layout) {
                                // 与九键键盘左栏同语义：切换音节选项，引擎重组后
                                // 服务层重拉全量候选，展开页内容随之刷新
                                t9Controller.firstOptions.getOrNull(index)?.let {
                                    t9Controller.onChoiceSelected(it)
                                }
                            } else {
                                val snapshot = syllableChoices
                                if (snapshot != null && currentSyllable(snapshot) && pendingEdit == null &&
                                    callbacks.onSelectPinyinSyllable != null) {
                                    editSyllable(snapshot, index)
                                }
                            }
                        },
                        onCommitText = { text ->
                            if (customRailSymbols != null) {
                                // 九键/笔画左栏符号：与键盘本体左栏同路径（onKeyPress，
                                // 由 rime punctuator 决定顶屏/上屏行为）
                                callbacks.onKeyPress(text, false)
                            } else {
                                callbacks.onCommitText?.invoke(text)
                            }
                        },
                        onDelete = {
                            if (strokeCode.isNotEmpty()) {
                                strokeCode = strokeCode.dropLast(1)
                                if (strokeCode.isEmpty()) strokeWindow = false
                            } else if (sentenceEdit?.t9SameReading == true) {
                                // Expanded T9 normally deletes directly in the controller.
                                // A draft owns this press; the underlying digits must not be edited.
                                if (!sentenceApplying) {
                                    closeSentenceEdit()
                                    viewModel.setCandidatePageExpanded(false)
                                }
                            } else if (isT9Layout) {
                                t9Controller.onDeleted { result ->
                                    when (result) {
                                        T9InputController.DeleteResult.UNDO_COMMIT ->
                                            t9Controller.clearRimeAndResend()
                                        T9InputController.DeleteResult.NOT_CONSUMED ->
                                            callbacks.onKeyPress("delete", false)
                                        else -> {}
                                    }
                                }
                            } else {
                                // 与九键左栏同一规则：选过拼音且当前未处于辅助码补码/筛字态时，删除键先撤销最后选的那个拼音。
                                val snapshot = syllableSnapshot
                                val edit = pendingEdit
                                val hasAux = candidateState.value.auxCodeOpen || candidateState.value.auxCodeLabel.isNotEmpty()
                                if (!hasAux && edit != null && edit.owner.letterGroup == null && currentSyllable(edit.owner)) {
                                    edit.deletes++
                                } else if (!hasAux && snapshot != null && snapshot.chosen > 0 && currentSyllable(snapshot) &&
                                    callbacks.onUndoPinyinSyllable != null) {
                                    editSyllable(snapshot, null)
                                } else {
                                    callbacks.onKeyPress("delete", false)
                                }
                            }
                        },
                        onClearStrokeFilter = if (strokeCode.isNotEmpty()) ::clearCandidateStroke else null,
                        onClear = { clearCandidateStroke(); callbacks.onKeyPress("clear_all", false) },
                        onEnter = {
                            callbacks.onKeyPress("enter", false)
                        },
                        onKeyPressDown = callbacks.onKeyPressDown,
                        onKeyRelease = callbacks.onKeyRelease,
                        onClearComposition = { clearCandidateStroke(); callbacks.onKeyPress("clear_composition", false) },
                        onUndoClear = { callbacks.onKeyPress("undo_clear", false) },
                    ),
                    pageScrollEvents = viewModel.expandedPageScrollEvents,
                    onHapticFeedback = onHapticFeedback,
                    modifier = panelMaterial.fillMaxSize()
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()
                .hiddenDuringCursorControl(spaceVoiceLock, inputPreferences, candidateState, state.inputProfile, underlayOnly = true)
                .testTag("keyboard-underlay")) {
            val clipboardPanel = LocalClipboardPanelExpansion.current
            val stableUnderlayState = if (clipboardPanel != null) {
                val normal = state.copy(keyboardHeightDp = clipboardPanel.collapsedHeight)
                remember(normal) { normal }
            } else state
            // 换布局（26/14/9、全键/手写/语音）或进出数字、常用符号页时新键盘快速淡入；不吞连点。
            // 中英切换不算换布局：直接换字，不淡入（深色主题下淡入看起来像黑了一下）。
            // 符号页收起（直接换页，没有揭幕）回到键盘时，键盘也同样淡入。
            val symbolPageShown = (page as? KeyboardPage.Overlay)?.route is OverlayRoute.Symbol
            val underlaySwapKey = when (underlyingPage) {
                is KeyboardPage.Main -> listOf(underlyingPage.type, state.inputProfile.layout, symbolPageShown)
                is KeyboardPage.Panel -> listOf(underlyingPage.type, symbolPageShown)
                else -> null
            }
            Column(Modifier.clipboardUnderlaySize(clipboardPanel, state.keyboardHeightDp).fillMaxSize()
                .then(if (state.themeId == com.kingzcheung.xime.ui.theme.TransparentGlassTheme.ID) Modifier
                    else Modifier.cySwapFadeIn(underlaySwapKey, instantKey = listOf(state.isAsciiMode, state.inputProfile.language)))
                // 展开候选页和按键是同一格、同样大（剪贴板拉高、全屏手写除外）：按它的进度在本层坐标里挖，铺满时整层不画，不靠量出来的窗口位置。
                .excludeRevealedKeyboardPanels(panelsSeeKeyboardBackground, candidateReveal, overlayReveal,
                    covering = candidateReveal.takeIf { clipboardPanel == null && !state.handwritingExpanded }).then(
                if (candidatePageExpanded || overlayVisible) Modifier.clearAndSetSemantics {}
                // 读屏：字母、数字、符号键盘里的键标成「打字键」，见 ScreenReaderKeys。手写和语音没有这样的键。
                else if (underlyingPage is KeyboardPage.Panel || (underlyingPage as? KeyboardPage.Main)?.type == MainType.FULL) Modifier.keyArea()
                else Modifier
            // 全屏手写开着工具面板时书写区仍露在面板上方，照旧不动它。
            ).blockCoveredKeyboardTouches((candidatePageExpanded || overlayVisible) && !state.handwritingExpanded)) {
            val isMainKeyboard = underlyingPage is KeyboardPage.Main
            if (isMainKeyboard) {
                val mainType = (underlyingPage as KeyboardPage.Main).type
                when (mainType) {
                    MainType.FULL -> {
                        val suppressCursorMove = remember { mutableStateOf(false) }
                        val cursorMod = keyboardSwipeCursor(callbacks.onCursorMove, inputPreferences, suppressCursorMove)

                        val fullScreenOnKeyPress: (String) -> Unit = { key ->
                            when {
                                key == "delete" && strokeCode.isNotEmpty() -> {
                                    strokeCode = strokeCode.dropLast(1)
                                    if (strokeCode.isEmpty()) strokeWindow = false
                                }
                                key == "shift" -> viewModel.toggleShift()
                                key == "shift_single" -> viewModel.singleTapShift()
                                key == "shift_caps" -> viewModel.doubleTapShift()
                                // 拼音留在候选栏，点符号时连同字母原样上屏（和九键一致）。
                                key == "symbol" || key == "mode_change" || key == "mode_change_symbol" -> viewModel.showOverlay(OverlayRoute.Symbol)
                                key == "number" || key == "mode_change_number" -> {
                                    callbacks.onCommitTypedBeforeModeChange?.invoke()
                                    viewModel.enterPanel(PanelType.NUMBER)
                                }
                                // Keep legacy configuration commands compatible; default keys use the direct symbol route.
                                key == "mode_change_common_symbol" -> {
                                    callbacks.onCommitTypedBeforeModeChange?.invoke()
                                    viewModel.enterPanel(PanelType.COMMON_SYMBOL)
                                }
                                key == "emoji" -> viewModel.showOverlay(OverlayRoute.Emoji)
                                else -> {
                                    // 连续触摸可能早于下一次重组，提交时读取真实 Shift 状态。
                                    val shift = viewModel.shiftMode.value
                                    if (!shift.isShifted && viewModel.isAutoCapsSuppressed &&
                                        key.length == 1 && key[0].isLowerCase()) {
                                        com.kingzcheung.xime.service.ExplicitLowercase.mark(key)
                                    }
                                    val (shiftedKey, shifted) = shiftedKeyPress(key, shift,
                                        com.kingzcheung.xime.service.ExplicitLowercase.isPending(key))
                                    callbacks.onKeyPress(shiftedKey, shifted)
                                    if (shift == com.kingzcheung.xime.viewmodel.ShiftMode.HELD ||
                                        !com.kingzcheung.xime.service.JapaneseTyping.usesKanaCase(state.currentSchemaId, state.isAsciiMode)) {
                                        viewModel.onCharacterTyped()
                                    }
                                }
                            }
                        }
                        val numberOnKeyPress: (String) -> Unit = { key ->
                            when (key) {
                                "abc" -> viewModel.returnToTextKeyboard()
                                "symbol" -> {
                                    viewModel.showOverlay(OverlayRoute.Symbol)
                                }
                                "emoji" -> {
                                    viewModel.showOverlay(OverlayRoute.Emoji)
                                }
                                else -> callbacks.onKeyPress(key, false)
                            }
                        }
                        val symbolOnKeyPress: (String) -> Unit = { key ->
                            when (key) {
                                "abc" -> viewModel.returnToTextKeyboard()
                                "?123" -> {
                                    callbacks.onCommitTypedBeforeModeChange?.invoke()
                                    viewModel.enterPanel(PanelType.NUMBER)
                                    callbacks.onKeyPress("clear_composition", false)
                                }
                                else -> callbacks.onKeyPress(key, false)
                            }
                        }
                        val commonSymbolOnKeyPress: (String) -> Unit = { key ->
                            when (key) {
                                "abc" -> viewModel.returnToTextKeyboard()
                                "number" -> {
                                    viewModel.enterPanel(PanelType.NUMBER)
                                }
                                "symbol" -> {
                                    viewModel.showOverlay(OverlayRoute.Symbol)
                                }
                                "emoji" -> {
                                    viewModel.showOverlay(OverlayRoute.Emoji)
                                }
                                else -> callbacks.onKeyPress(key, false)
                            }
                        }
                        val strokeOnKeyPress: (String) -> Unit = { key ->
                            when (key) {
                                "abc" -> viewModel.setKeyboardState(keyboardState.transition(
                                    KeyboardLayoutAction.SwitchToFull, state.isAsciiMode
                                ))
                                "number" -> viewModel.enterPanel(PanelType.NUMBER)
                                "symbol" -> viewModel.showOverlay(OverlayRoute.Symbol)
                                "emoji" -> viewModel.showOverlay(OverlayRoute.Emoji)
                                else -> callbacks.onKeyPress(key, false)
                            }
                        }
                        val t9OnKeyPress: (String) -> Unit = { key ->
                            when {
                                key == "delete" && strokeCode.isNotEmpty() -> {
                                    strokeCode = strokeCode.dropLast(1)
                                    if (strokeCode.isEmpty()) strokeWindow = false
                                }
                                key == "abc" -> viewModel.setKeyboardState(
                                    initialKeyboardLayoutState(state.isAsciiMode, state.currentSchemaId)
                                )
                                key == "number" -> {
                                    callbacks.onCommitTypedBeforeModeChange?.invoke()
                                    viewModel.enterPanel(PanelType.NUMBER)
                                }
                                key == "symbol" -> viewModel.showOverlay(OverlayRoute.Symbol)
                                key == "emoji" -> viewModel.showOverlay(OverlayRoute.Emoji)
                                key == "ime_switch" -> {
                                    callbacks.onCommitTypedBeforeModeChange?.invoke()
                                    callbacks.onKeyPress(key, false)
                                }
                                else -> callbacks.onKeyPress(key, false)
                            }
                        }
                        // 键盘上手写已移除：键区按键直接走键盘按键处理。
                        val inkAwareOnKeyPress: (String) -> Unit = { key -> fullScreenOnKeyPress(key) }
                        val currentOnKeyPress = when (keyboardState) {
                            is KeyboardLayoutState.Chinese -> inkAwareOnKeyPress
                            is KeyboardLayoutState.English -> fullScreenOnKeyPress
                            is KeyboardLayoutState.Number -> numberOnKeyPress
                            is KeyboardLayoutState.CommonSymbol -> commonSymbolOnKeyPress
                            is KeyboardLayoutState.Stroke -> strokeOnKeyPress
                            is KeyboardLayoutState.T9Pinyin -> t9OnKeyPress
                            is KeyboardLayoutState.Symbol -> symbolOnKeyPress
                        }
                        CompositionLocalProvider(
                            LocalSuppressCursorMove provides suppressCursorMove,
                            // 符号页收起时主键盘从「返回」那个位置扩开（键缝动效的切换扩散，用户 11-22）。
                            LocalKeyboardCoveredBySymbols provides symbolPageShown,
                        ) {
                            // 辅助码的笔画 + 声调小键盘盖在键区上（AuxCodeController 开了「辅」且用小键盘时）。
                            val auxPad by remember(candidateState) {
                                androidx.compose.runtime.derivedStateOf { candidateState.value.auxCodePad }
                            }
                            val layoutTraits = remember(state.inputProfile.layout) {
                                com.kingzcheung.xime.settings.LayoutTraits.of(state.inputProfile.layout)
                            }
                            val isMergedLetterSwipeTyping = layoutTraits.mergedKeys && inputPreferences.fourteenLetterSwipeActive
                            val isChineseGlideTyping = !state.isAsciiMode && inputPreferences.chineseGlideActive &&
                                com.kingzcheung.xime.glide.chineseGlideEncoding(
                                    state.inputProfile, state.currentSchemaId, inputPreferences.externalGlideEncodings,
                                ) != null
                            val isT9DragTyping = layoutTraits.tap == com.kingzcheung.xime.settings.TapCode.DIGIT &&
                                (inputPreferences.t9GlideActive || inputPreferences.t9FlickLettersActive)
                            val strokeSlideOn by remember(
                                candidateState,
                                inputPreferences.strokeAssistSlideActive,
                                state.isAsciiMode,
                                auxPad,
                                strokeTable,
                                showHandwritingCandidates,
                                isMergedLetterSwipeTyping,
                                isChineseGlideTyping,
                                isT9DragTyping,
                            ) {
                                androidx.compose.runtime.derivedStateOf {
                                    // 只在中文拼音、双拼且布局能用辅助码时（GitHub 999：假名九键打一个假名后上滑被当成笔画）。
                                    inputPreferences.strokeAssistSlideActive && !state.isAsciiMode && !auxPad &&
                                        com.kingzcheung.xime.settings.LayoutFeatures.supports(
                                            com.kingzcheung.xime.settings.LayoutFeature.KEY_SLIDE_STROKE, state.inputProfile) &&
                                        strokeTable != null && !showHandwritingCandidates &&
                                        !isMergedLetterSwipeTyping && !isChineseGlideTyping && !isT9DragTyping &&
                                        candidateState.value.isComposing
                                }
                            }
                            androidx.compose.runtime.CompositionLocalProvider(LocalStrokeAssistSlideActive provides strokeSlideOn) {
                            androidx.compose.foundation.layout.Box(
                                Modifier.weight(1f).keyboardStrokeAssistGesture(
                                    enabled = strokeSlideOn,
                                    onStroke = ::addCandidateStroke,
                                    onDrawing = { strokeDrawing = it },
                                )
                            ) {
                            KeyboardLayoutScreen(
                                keyboardState = keyboardState,
                                uiState = stableUnderlayState,
                                candidateState = candidateState,
                                viewModel = viewModel,
                                callbacks = if (previewLetterLayout) remember { KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}) }
                                    else callbacks,
                                onKeyPress = currentOnKeyPress,
                                modifier = Modifier.fillMaxSize().then(cursorMod),
                                t9Controller = t9Controller,
                            )
                            if (auxPad && !previewLetterLayout) AuxCodePad(
                                onKeyPress = { key -> callbacks.onKeyPress(key, false) },
                                onKeyPressDown = callbacks.onKeyPressDown,
                                onKeyRelease = callbacks.onKeyRelease,
                                onDelete = {
                                    if (keyboardState !is KeyboardLayoutState.T9Pinyin) {
                                        callbacks.onKeyPress("delete", false)
                                    } else {
                                        t9Delete(t9Controller, callbacks) { callbacks.onKeyPress(it, false) }
                                    }
                                },
                                showStrokes = inputPreferences.auxCodeStroke,
                                showTones = inputPreferences.auxCodeTone,
                                keyBackgroundColor = keyBgColor, keyTextColor = keyTextColor,
                                specialKeyBackgroundColor = specialKeyBgColor, specialKeyTextColor = specialKeyTextColor,
                                panelColor = keyboardBgColor,
                                modifier = Modifier.matchParentSize(),
                            )
                            }
                            }
                            BottomLiftSpacer(renderedBottomPaddingDp, bottomLiftCursorOn, callbacks.onCursorMove)
                        }
                    }

                    // 手写键盘已移除：切到手写方案时只留空位，旧状态不再渲染手写板。
                    MainType.HANDWRITING -> { }


                    MainType.STROKE -> {
                        // Stroke is handled via keyboardState within FULL for now
                    }

                    MainType.VOICE -> {
                        VoiceKeyboardLayout(
                            keyBackgroundColor = keyBgColor,
                            keyTextColor = keyTextColor,
                            specialKeyBackgroundColor = specialKeyBgColor,
                            keyboardBackgroundColor = keyboardBgColor,
                            modifier = Modifier.weight(1f),
                            isDarkTheme = state.isDarkTheme,
                            themeId = state.themeId,
                            bottomActive = state.voiceBottomActive,
                            leftActive = state.voiceLeftActive,
                            rightActive = state.voiceRightActive,
                            pluginName = state.voicePluginName,
                            recognitionState = state.voiceRecognitionState,
                            recognizedText = state.voiceRecognizedText,
                            amplitude = voiceAmplitudeState.value,
                            spectrum = voiceSpectrumState.value
                        )
                    }
                }
            }

            val isPanelKeyboard = underlyingPage is KeyboardPage.Panel
            if (isPanelKeyboard) {
                val panelType = (underlyingPage as KeyboardPage.Panel).type
                val japaneseNumberPage = !state.isAsciiMode &&
                    state.inputProfile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.KANA_KEYPAD
                val numberSpacing = kbKey.spacingFor(numberKeyboardSpacingSection(state.inputProfile, state.isAsciiMode))
                val panelSuppressCursorMove = remember { mutableStateOf(false) }
                val panelCursorMod = keyboardSwipeCursor(callbacks.onCursorMove, inputPreferences, panelSuppressCursorMove)
                CompositionLocalProvider(LocalSuppressCursorMove provides panelSuppressCursorMove,
                    LocalKeyReleaseFeedback provides callbacks.onKeyRelease) {
                when (panelType) {
                    PanelType.NUMBER -> NumberKeyboardLayout(
                        onKeyPress = { key ->
                            when (key) {
                                "abc" -> viewModel.exitPanel()
                                "symbol" -> {
                                    viewModel.showOverlay(OverlayRoute.Symbol)
                                }
                                "emoji" -> {
                                    viewModel.showOverlay(OverlayRoute.Emoji)
                                }
                                else -> callbacks.onKeyPress(key, false)
                            }
                        },
                        keyBackgroundColor = keyBgColor,
                        keyTextColor = keyTextColor,
                        specialKeyBackgroundColor = specialKeyBgColor,
                        bubbleBackgroundColor = themeSpecialKeyColor,
                        keyboardBackgroundColor = keyboardBgColor,
                        shadowEnabled = kbShadow.enabled,
                        shadowElevation = kbShadow.elevation.dp,
                        shadowShapeRadius = kbShadow.shapeRadius.dp,
                        keyCornerRadius = kbKey.cornerRadius.dp,
                        keySpacingX = numberSpacing.first?.dp,
                        keySpacingY = numberSpacing.second?.dp,
                        isJapaneseKana = japaneseNumberPage,
                        enterKeyText = state.enterKeyText,
                        onKeyPressDown = callbacks.onKeyPressDown,
                        isFloatingMode = state.isFloatingMode,
                        specialKeyTextColor = specialKeyTextColor,
                        modifier = Modifier.weight(1f).fillMaxWidth().then(panelCursorMod)
                    )

                    PanelType.COMMON_SYMBOL -> CommonSymbolKeyboardLayout(
                        onKeyPress = { key ->
                            when (key) {
                                "abc" -> {
                                    viewModel.exitPanel()
                                }
                                "number" -> {
                                    viewModel.enterPanel(PanelType.NUMBER)
                                }
                                "symbol" -> {
                                    viewModel.showOverlay(OverlayRoute.Symbol)
                                }
                                "emoji" -> {
                                    viewModel.showOverlay(OverlayRoute.Emoji)
                                }
                                else -> callbacks.onKeyPress(key, false)
                            }
                        },
                        isAsciiMode = state.isAsciiMode,
                        enterKeyText = state.enterKeyText,
                        initialAsciiMode = viewModel.asciiStateMachine.targetFor(
                            AsciiKeyboardContext.SYMBOL_PANEL, state.isAsciiMode
                        ) ?: state.isAsciiMode,
                        keyBackgroundColor = keyBgColor,
                        keyTextColor = keyTextColor,
                        specialKeyBackgroundColor = specialKeyBgColor,
                        bubbleBackgroundColor = themeSpecialKeyColor,
                        keyboardBackgroundColor = keyboardBgColor,
                        shadowEnabled = kbShadow.enabled,
                        shadowElevation = kbShadow.elevation.dp,
                        shadowShapeRadius = kbShadow.shapeRadius.dp,
                        keyCornerRadius = kbKey.cornerRadius.dp,
                        keySpacingX = kbKey.spacingFor("symbol").first?.dp,
                        keySpacingY = kbKey.spacingFor("symbol").second?.dp,
                        onKeyPressDown = callbacks.onKeyPressDown,
                        isFloatingMode = state.isFloatingMode,
                        specialKeyTextColor = specialKeyTextColor,
                        modifier = Modifier.weight(1f).fillMaxWidth().then(panelCursorMod)
                    )

                }
                }
                BottomLiftSpacer(renderedBottomPaddingDp, bottomLiftCursorOn, callbacks.onCursorMove)
            }
            } // Full candidate panel reveals over the complete keyboard body.
            KeyboardPanelReveal(
                candidatePageExpanded,
                Modifier.matchParentSize()
                    .excludeRevealedKeyboardPanels(panelsSeeKeyboardBackground, overlayReveal)
                    .then(if (overlayVisible) Modifier.clearAndSetSemantics {} else Modifier),
                revealState = candidateReveal,
            ) {
                CompositionLocalProvider(LocalKeyCornerRadius provides kbKey.cornerRadius.dp,
                    LocalCandidateBarScale provides candidateBarScaleState.floatValue) {
                    // The closing curtain retains its content. A quick reopen must start a new list.
                    key(candidatePageOpening, state.inputSessionId) {
                        renderExpandedCandidates()
                    }
                }
            }
            // Expanded handwriting has its own bottom candidate bar. Tool navigation floats
            // above its canvas, so opening and closing a tool leave its geometry unchanged.
            if (state.handwritingExpanded && !candidatePageExpanded && overlayVisible) {
                retainedOverlay?.let { toolbarPage ->
                    // 面板的工具栏放在平时键盘的顶边（面板回到平时大小，上面留着全屏手写区）。
                    val toolbarSlot = handwritingOverlaySlot
                    Box((if (toolbarSlot == null) Modifier.align(Alignment.TopCenter).fillMaxWidth()
                        else Modifier.align(Alignment.BottomCenter)
                            .padding(bottom = (toolbarSlot.heightDp - candidateBarHeightDp(candidateBarScaleState.floatValue * candidateZoom)).coerceAtLeast(0f).dp)
                            .absoluteOffset(x = toolbarSlot.offsetXDp.dp).width(toolbarSlot.widthDp.dp))
                        .keyboardPanelBackground(keyboardBgColor)
                        .then(if (!overlayVisibility.targetState) Modifier.clearAndSetSemantics {} else Modifier)) {
                        renderCandidateBar(toolbarPage)
                        if (!overlayVisibility.targetState) {
                            Box(Modifier.matchParentSize().clickable(
                                interactionSource = remember { MutableInteractionSource() }, indication = null,
                            ) {})
                        }
                    }
                }
            }
            // 按住空格说话时键区右上角浮出的锁按钮（SpaceVoiceLock）：最上面一层，不接触摸、不占布局。
            SpaceVoiceLockLayer(spaceVoiceLock, accentColor, keyBgColor, Modifier.matchParentSize().zIndex(30f))
            }
            // 横条和快捷按钮共用卡片底部，系统导航区仍由宿主避让。
            if (state.bottomRowDp > 0) {
                // 外壳单独一个函数（KeyboardBottomRowHost）：写在这个大 lambda 里会让它在正式包里超过 256 个寄存器（R8 会写错指令，见 proguard-rules.pro）。
                // 这一排的按钮就地算，不留成整段都活着的局部变量（省寄存器）。
                KeyboardBottomRowHost(state, inlineEditor, state.bottomButtons.mapNotNull(::quickAction), candidateTextColor, dividerColor, accentColor,
                    candidateSelectedTextColor, keyBgColor, voiceAmplitudeState, callbacks)
            }

            val configuration = LocalConfiguration.current
            val isLandscapeBottom = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }

        KeyboardCursorOverlayLayer(spaceVoiceLock, inputPreferences.spaceCursorOverlay, keyboardBgColor, keyTextColor,
            Modifier.matchParentSize())

        // 下面三块盖在键盘上的提示（语音没起来、方案还在加载、正在加载词库）各自是单独的函数：写在这个大 lambda 里
        // 它在正式包里会超过 256 个寄存器，R8 会写错指令（见 proguard-rules.pro）。
        state.voiceNotice?.let { notice -> KeyboardVoiceNoticeLayer(notice, keyTextColor, keyboardBgColor, keyboardContext) }
        state.forgetUndoMessage?.let { message ->
            KeyboardForgetUndoLayer(
                message,
                keyTextColor,
                keyboardBgColor,
                callbacks.onUndoForget.takeIf { com.kingzcheung.xime.service.CandidateForgetUndo.canUndo.value },
                callbacks.onDismissForgetUndo,
            )
        }
        // 轻量版整句模型没装好：不打字时键盘顶上一行进度（12-14 他）。同上，单独一个函数。
        KeyboardSentenceModelNoticeLayer(candidateState, state.inputSessionId,
            !previewLetterLayout && !inSettingsPreview && !state.isVoiceMode && state.voiceNotice == null && state.forgetUndoMessage == null,
            keyTextColor, keyboardBgColor, keyboardContext)

        // 点了还在部署的方案：这块键盘就是那个方案在加载，和「正在加载词库」同一个样子，好了自动换上。
        // 不再在别的键盘上方挂一行一直转的提示：翻到数字、符号、手写、语音、英文时不显示；点「先不换」留在原来的键盘
        state.schemePreparing?.takeIf {
            schemePreparingShown(underlyingPage, overlayVisible, state.isVoiceMode, state.isHandwritingMode, state.isAsciiMode)
        }?.let { name -> KeyboardSchemePreparingLayer(name, keyTextColor, keyboardBgColor, callbacks.onCancelSchemePreparing) }

        state.rejectedCommitText?.let { rejected ->
            Box(Modifier.matchParentSize().then(Modifier.zIndex(20f))) {
                RejectedCommitOverlay(rejected, keyboardBgColor, keyTextColor,
                    callbacks.onRetryRejectedCommit, callbacks.onCancelRejectedCommit)
            }
        }

        KeyboardDeployOverlay(state.isDeploying, state.deploymentMessage, keyTextColor, keyboardBgColor,
            callbacks.onSwitchKeyboard, callbacks.onHideKeyboard,
            engineUnavailable = state.engineUnavailable, onBasicText = callbacks.onBasicText,
            onBasicKeyCode = callbacks.onBasicKeyCode, onRetryEngine = callbacks.onRetryEngine)

        // 长按候选忘掉学习记录：键盘视图内确认覆盖层（同窗口不夺焦点，
        // 避免焦点型弹窗导致 IME 被系统收起）；确认后按来源分发——
        // 候选栏走当前页索引，展开页走全局索引。
        deletePending?.let { pending ->
            ForgetLearningConfirm(pending.word, pending.message, Modifier.matchParentSize(),
                onCancel = { onHapticFeedback?.invoke(); deletePending = null },
                onConfirm = { onHapticFeedback?.invoke(); deletePending = null; pending.onConfirm() },
                pinned = pending.pin?.pinned,
                onPin = { onHapticFeedback?.invoke(); deletePending = null; pending.pin?.apply?.invoke() },
                pinnedPlace = pending.pin?.pinnedPlace ?: 0,
                placeHere = pending.pin?.placeHere ?: 0,
                onPinHere = { onHapticFeedback?.invoke(); deletePending = null; pending.pin?.applyHere?.invoke() },
                parts = pending.parts?.words,
                onPart = { part ->
                    onHapticFeedback?.invoke(); deletePending = null
                    pending.parts?.reselect?.invoke(part)
                    // 重选这个词：收起展开页，候选栏就是这个词的其它写法。
                    viewModel.setCandidatePageExpanded(false)
                },
                swapChars = pending.swap?.words,
                onSwapChar = { char ->
                    // 换同音字打开的是展开页里的同音字列表，不收起展开页。
                    onHapticFeedback?.invoke(); deletePending = null
                    pending.swap?.reselect?.invoke(char)
                },
                tones = pending.tones?.variants,
                onTone = { toned -> onHapticFeedback?.invoke(); deletePending = null; pending.tones?.pick?.invoke(toned) })
        }

        // A route change replaces only the panel content, never restarts the reveal host.
            KeyboardPanelReveal(
                visible = page is KeyboardPage.Overlay,
                modifier = (handwritingOverlaySlot?.let { slot ->
                    Modifier.align(Alignment.BottomCenter).absoluteOffset(x = slot.offsetXDp.dp).width(slot.widthDp.dp)
                        .height((slot.heightDp - candidateBarHeightDp(candidateBarScaleState.floatValue * candidateZoom)).coerceAtLeast(0f).dp)
                } ?: Modifier.fillMaxSize().padding(bottom = state.bottomRowDp.dp).belowCandidateBar(aboveCandidateBarPx,
                    (candidateBarHeightDp(candidateBarScaleState.floatValue * candidateZoom) + state.preeditStripDp).dp))
                    .testTag("keyboard-overlay"),
                visibility = overlayVisibility,
                revealState = overlayReveal,
                gamepadLayer = 2,
            ) {
            // 面板里换页（菜单进剪贴板、表情和符号互换等）新页快速淡入；符号页打开没有揭幕，打开本身也淡入。
            Box(Modifier.fillMaxSize().then(if (state.themeId == com.kingzcheung.xime.ui.theme.TransparentGlassTheme.ID &&
                retainedOverlay?.route is OverlayRoute.Symbol) Modifier else Modifier.cySwapFadeIn(retainedOverlay?.route?.let { it::class },
                fadeOnFirst = symbolPageSwap, slideDp = 8.dp))) {
            when (val p = retainedOverlay) {
                is KeyboardPage.Overlay -> when (p.route) {
                    is OverlayRoute.Menu -> MenuBar(
                        state = MenuBarState(
                            isVisible = true,
                            isDarkTheme = state.isDarkTheme,
                            darkMode = state.darkMode,
                            backgroundColor = keyboardBgColor,
                            keyBgColor = keyBgColor,
                            keyTextColor = keyTextColor,
                            isFloatingMode = state.isFloatingMode,
                            schemaSwitches = state.schemaSwitches,
                            isAsciiMode = state.isAsciiMode,
                        ),
                        actions = menuQuickActions,
                        hiddenActions = unusedQuickActions,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight(),
                    )
                    is OverlayRoute.Ocr -> com.kingzcheung.xime.ocr.OcrCameraPanel(
                        active = (page as? KeyboardPage.Overlay)?.route == OverlayRoute.Ocr,
                        background = keyboardBgColor, textColor = keyTextColor, accent = accentColor,
                        onClose = { viewModel.closeOverlay(); com.kingzcheung.xime.ocr.DocumentOcrActivity.finishHost() },
                        onConfirmed = { callbacks.onReviewOcrText?.invoke(it) },
                        modifier = Modifier.fillMaxSize().padding(bottom = renderedBottomPaddingDp.dp),
                    )
                    is OverlayRoute.SchemaList -> SchemaListView(
                        availableSchemas = state.schemas,
                        schemas = com.kingzcheung.xime.settings.InputModes.inCurrentLanguage(state.schemas,
                            com.kingzcheung.xime.settings.InputModes.selectedId(state.currentSchemaId, state.isAsciiMode)),
                        currentSchemaId = com.kingzcheung.xime.settings.InputModes.selectedId(state.currentSchemaId, state.isAsciiMode),
                        backgroundColor = keyboardBgColor,
                        accentColor = accentColor,
                        keyTextColor = keyTextColor,
                        keyBgColor = keyBgColor,
                        onSelectSchema = { schemaId ->
                            callbacks.onSwitchSchema?.invoke(schemaId)
                            viewModel.closeOverlay()
                        },
                        onSelectLayout = { schemaId ->
                            (callbacks.onSwitchSchemaForLayout ?: callbacks.onSwitchSchema)?.invoke(schemaId)
                            viewModel.closeOverlay()
                        },
                        listInstalled = true,
                        onClose = { viewModel.closeOverlay() },
                        schemaSwitches = state.schemaSwitches,
                        onToggleSchemaSwitch = callbacks.onToggleSchemaSwitch,
                        modifier = panelMaterial.fillMaxSize().padding(bottom = renderedBottomPaddingDp.dp)
                    )
                    is OverlayRoute.Phrases -> com.kingzcheung.xime.ui.menubar.QuickPhraseBoardView(
                        onSelectPhrase = { text, closeAfter ->
                            callbacks.onClipboardRecordCommitted?.invoke()
                            callbacks.onClipboardSelect?.invoke(text)
                            if (closeAfter) viewModel.leaveClipboard()
                        },
                        onOpenDraftForm = { draft ->
                            viewModel.closeOverlay()
                            when (draft) {
                                is com.kingzcheung.xime.phrases.QuickPhraseDraft.Phrase ->
                                    if (draft.editId != null) callbacks.onQuickSendEditItem?.invoke(0L, draft.initialText, draft.initialCode)
                                    else callbacks.onShowQuickSendForm?.invoke()
                                is com.kingzcheung.xime.phrases.QuickPhraseDraft.Group ->
                                    if (draft.editId != null) callbacks.onQuickSendEditItem?.invoke(0L, draft.initialName, "")
                                    else callbacks.onShowQuickSendForm?.invoke()
                            }
                        },
                        onFeedback = toolbarFeedback,
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight(),
                    )
                    is OverlayRoute.Clipboard -> ClipboardView(
                        clipboardItems = state.clipboardItems,
                        quickSendItems = state.quickSendItems,
                        selectedTab = p.route.tab,
                        backgroundColor = keyboardBgColor,
                        keyTextColor = keyTextColor,
                        keyBgColor = keyBgColor,
                        viewModel = viewModel,
                        onSelectItem = { text ->
                            callbacks.onClipboardRecordCommitted?.invoke()
                            callbacks.onClipboardSelect?.invoke(text)
                            // The board's "close after paste" switch (also in settings); off keeps it open.
                            if (com.kingzcheung.xime.ui.menubar.clipboardClosesAfterPaste(keyboardContext)) viewModel.leaveClipboard()
                        },
                        onSplitWords = { text, _ -> viewModel.pushOverlay(OverlayRoute.SplitWords(text)) },
                        onBack = { viewModel.leaveClipboard() },
                        onClipboardTabChange = { viewModel.pushOverlay(OverlayRoute.Clipboard(it)) },
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight(),
                        onQuickSendAddClick = {
                            viewModel.closeOverlay()
                            callbacks.onShowQuickSendForm?.invoke()
                        },
                        onQuickSendEditItem = { id, text, code ->
                            viewModel.closeOverlay()
                            callbacks.onQuickSendEditItem?.invoke(id, text, code)
                        },
                        onPullRemote = callbacks.onClipboardPullRemote,
                        pullRemoteAvailable = state.clipboardSyncEnabled,
                        onImageSelect = { image ->
                            callbacks.onClipboardRecordCommitted?.invoke()
                            callbacks.onClipboardImageSelect?.invoke(image)
                        },
                        onImageShare = callbacks.onClipboardImageShare,
                        onSystemImagePaste = callbacks.onClipboardImageSystemPaste,
                        imagesExpanded = state.clipboardImagesExpanded,
                        onExpandImages = callbacks.onExpandClipboardImages,
                        onCollapseImages = callbacks.onCollapseClipboardImages,
                        onRecognizeDocument = { viewModel.showOverlay(OverlayRoute.Ocr) },
                        onOpenSearch = callbacks.onClipboardSearchOpen,
                        onTranslateText = { text ->
                            val handler = callbacks.onClipboardTranslate
                            if (handler != null) handler(text)
                            else viewModel.pushOverlay(OverlayRoute.ClipboardTranslate(text))
                        },
                        phrases = p.route.phrases,
                        // 记录下的小块（他 12-13）：和整条一样按粘贴上屏、听「上屏后自动关闭」，带着原文判断固定/分组的私密上屏。
                        onSelectPart = callbacks.onClipboardPartSelect?.let { select -> { part: String, source: String ->
                            callbacks.onClipboardRecordCommitted?.invoke()
                            select(part, source)
                            if (com.kingzcheung.xime.ui.menubar.clipboardClosesAfterPaste(keyboardContext)) viewModel.leaveClipboard()
                        } },
                        onFeedback = toolbarFeedback,
                    )
                    is OverlayRoute.ToolbarCustomize -> ToolbarCustomizeView(
                        toolbarButtons = state.toolbarButtons,
                        menuButtons = state.menuButtons,
                        // 开着底部按钮栏时多一个「底部按钮栏」区（横屏等显示不出来时也照样能排，竖屏用）。
                        bottomButtons = state.bottomButtons,
                        bottomRowEnabled = com.kingzcheung.xime.settings.SettingsPreferences.isBottomRowEnabled(LocalContext.current),
                        // 排列页只列当前键盘工具栏／菜单里真会出现的入口，与菜单一致。
                        isShown = { quickAction(it) != null },
                        isActive = { quickAction(it)?.active == true },
                        pluginButtons = state.toolbarPluginButtons,
                        keyTextColor = keyTextColor,
                        backgroundColor = keyboardBgColor,
                        accentColor = accentColor,
                        keyBgColor = keyBgColor,
                        onUpdateQuickActions = callbacks.onUpdateQuickActions,
                        onDismiss = { viewModel.closeOverlay() },
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight().then(
                            if (arrangePreview == null || onPreviewArrangePositioned == null) Modifier
                            else Modifier.onGloballyPositioned { arrangePreview.positioned(it, false, onPreviewArrangePositioned) })
                    )
                    is OverlayRoute.Edit -> {
                        val editAction: (String) -> Unit = { action ->
                            if (action != "select_reset") callbacks.onKeyPressDown?.invoke(action)
                            when (action) {
                                "delete" -> callbacks.onKeyPress("delete", false)
                                "enter" -> callbacks.onKeyPress("enter", false)
                                else -> callbacks.onToolbarEditingAction?.invoke(action)
                            }
                        }
                        EditKeyboardLayout(
                            onAction = editAction,
                            showBackKey = false,
                            onBack = { toolbarFeedback(); viewModel.closeOverlay() },
                            backgroundColor = keyboardBgColor,
                            textColor = keyTextColor,
                            accentColor = accentColor,
                            keyBgColor = keyBgColor,
                            bottomPaddingDp = renderedBottomPaddingDp,
                            keyCornerRadius = kbKey.cornerRadius.dp,
                            shadowEnabled = kbShadow.enabled,
                            shadowElevation = kbShadow.elevation.dp,
                            shadowShapeRadius = kbShadow.shapeRadius.dp,
                            modifier = panelMaterial.fillMaxWidth().fillMaxHeight(),
                            enterKeyText = state.enterKeyText,
                        )
                    }
                    is OverlayRoute.Emoji -> EmojiKeyboardLayout(
                        onOpenSearch = callbacks.onEmojiSearchOpen?.let { open -> { toolbarFeedback(); open() } },
                        onAddPersonalKaomoji = callbacks.onAddPersonalKaomoji,
                        onDeleteFace = callbacks.onDeleteKaomoji,
                        pickedKaomoji = pickedKaomoji,
                        onAction = { callbacks.onKeyPress(it, false) },
                        onKeyPressDown = callbacks.onKeyPressDown,
                        onKeyRelease = callbacks.onKeyRelease,
                        enterKeyText = state.enterKeyText,
                        keyBgColor = keyBgColor,
                        specialKeyBackgroundColor = specialKeyBgColor,
                        specialKeyTextColor = specialKeyTextColor,
                        shadowEnabled = kbShadow.enabled,
                        shadowElevation = kbShadow.elevation.dp,
                        shadowShapeRadius = kbShadow.shapeRadius.dp,
                        onEmojiSelect = { emoji ->
                            // 点表情、颜文字同点符号面板的格子：松手出字时给按键音和振动。
                            val down = callbacks.onKeyPressDown
                            if (down != null) down(emoji) else onHapticFeedback?.invoke()
                            // 顔文字和表情插件的成品文本须保留原字符，不受标点全半角影响。
                            (callbacks.onCommitExactText ?: callbacks.onCommitText)?.invoke(emoji)
                        },
                        onImageEmojiSelect = callbacks.onCommitImage,
                        onBack = { viewModel.closeOverlay() },
                        backgroundColor = keyboardBgColor,
                        textColor = keyTextColor,
                        accentColor = accentColor,
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight(),
                        onHapticFeedback = onHapticFeedback,
                    )
                    // 底栏「中文」「123」是 KeyButton，松手震动靠 LocalKeyReleaseFeedback（11-23 平板实测只震一下）；
                    // 符号格是点按（松手才出字、才震），不走这里，不会震两次。
                    is OverlayRoute.Symbol -> CompositionLocalProvider(LocalKeyReleaseFeedback provides callbacks.onKeyRelease) { SymbolKeyboardLayout(
                        onKeyPressDown = callbacks.onKeyPressDown,
                        onKeyRelease = callbacks.onKeyRelease,
                        isFloatingMode = state.isFloatingMode,
                        onSelectExact = { symbol ->
                            (callbacks.onCommitExactText ?: callbacks.onCommitText)?.invoke(symbol)
                        },
                        onSelect = { symbol ->
                            // 删除键的清空、撤回同其他键盘（11-05「部分页面的删除键功能缺失」）；右边一列的空格、右下角回车同 26 键（12-04）。
                            // 按键音和振动已在删除键按下时给（onKeyPressDown），这里不再补一次振动。
                            if (symbol == "delete" || symbol == "clear_all" || symbol == "undo_clear" ||
                                symbol == "enter" || symbol == "space") {
                                callbacks.onKeyPress(symbol, false)
                            } else {
                                callbacks.onCommitText?.invoke(symbol)
                            }
                        },
                        onBack = { viewModel.returnToTextKeyboard() },
                        onNumber = {
                            callbacks.onCommitTypedBeforeModeChange?.invoke()
                            viewModel.enterPanel(PanelType.NUMBER)
                        },
                        enterKeyText = state.enterKeyText,
                        shadowEnabled = kbShadow.enabled,
                        shadowElevation = kbShadow.elevation.dp,
                        shadowShapeRadius = kbShadow.shapeRadius.dp,
                        specialKeyBackgroundColor = specialKeyBgColor,
                        specialKeyTextColor = specialKeyTextColor,
                        backgroundColor = keyboardBgColor,
                        textColor = keyTextColor,
                        accentColor = accentColor,
                        keyBgColor = keyBgColor,
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight(),
                        onHapticFeedback = onHapticFeedback,
                    ) }
                    is OverlayRoute.SplitWords -> SplitWordsView(
                        text = p.route.text,
                        backgroundColor = keyboardBgColor,
                        viewModel = viewModel,
                        onBack = { viewModel.popOverlay() },
                        onNavigateToQuickSend = { viewModel.pushOverlay(OverlayRoute.Clipboard(1)) },
                        // 分词面板的字来自剪贴板：按粘贴上屏，不算打出来的字（11-27 打字统计一天 1.5 万字）。
                        onConfirmText = { text ->
                            callbacks.onClipboardPartSelect?.invoke(text, p.route.text) ?: callbacks.onCommitText?.invoke(text)
                        },
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight()
                    )
                    is OverlayRoute.ClipboardTranslate -> ClipboardTranslateView(
                        text = p.route.text,
                        backgroundColor = keyboardBgColor,
                        textColor = keyTextColor,
                        accentColor = accentColor,
                        cardBgColor = keyBgColor,
                        onBack = { viewModel.backFromOverlay() },
                        onInsert = { translated ->
                            callbacks.onClipboardRecordCommitted?.invoke()
                            (callbacks.onCommitExactText ?: callbacks.onCommitText)?.invoke(translated)
                            if (com.kingzcheung.xime.ui.menubar.clipboardClosesAfterPaste(keyboardContext)) viewModel.leaveClipboard()
                            else viewModel.backFromOverlay()
                        },
                        onCopy = { translated ->
                            val copy = callbacks.onClipboardTranslateCopy
                            if (copy != null) copy(translated)
                            else com.kingzcheung.xime.clipboard.ClipboardManager.getInstance(keyboardContext)
                                .copyToSystemClipboard(translated)
                        },
                        onOpenApiSettings = callbacks.onOpenTranslateSettings,
                        bottomPaddingDp = renderedBottomPaddingDp,
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight()
                    )
                    is OverlayRoute.ToolPanel -> InfoPanel(
                        title = state.toolPanelTitle,
                        nodes = state.toolPanelUiNodes ?: emptyList(),
                        items = state.toolPanelItems,
                        isLoading = state.toolPanelLoading,
                        backgroundColor = keyboardBgColor,
                        textColor = keyTextColor,
                        accentColor = accentColor,
                        itemBgColor = keyBgColor,
                        bottomPaddingDp = renderedBottomPaddingDp,
                        onClose = { callbacks.onToolPanelClose?.invoke() },
                        onAction = { actionId -> callbacks.onToolPanelAction?.invoke(actionId) },
                        onItemClick = { item -> callbacks.onToolPanelItemClick?.invoke(item) },
                        modifier = panelMaterial.fillMaxWidth().fillMaxHeight()
                    )
                }
                else -> {}
            }
            }
        }
        InlineQuickActionOverlay(inlineEditor, toolbarQuickActions + menuQuickActions, showInlineSaveHint,
            keyBgColor, keyTextColor, accentColor)
        // 画在面板之后：从菜单或打开着的面板上点「无痕」时，确认卡也在最上面。
        if (incognitoConfirm) {
            KeyboardConfirmCard(
                title = "开启无痕模式？",
                message = "开启后打字不学新词、不调选词顺序，新复制的内容不会记进剪贴板；已有的剪贴板记录照常能用。再点一次「无痕」就关闭。",
                confirmLabel = "开启",
                destructive = false,
                tag = "incognito-confirm",
                modifier = Modifier.matchParentSize(),
                onCancel = { onHapticFeedback?.invoke(); incognitoConfirm = false },
                onConfirm = {
                    onHapticFeedback?.invoke()
                    incognitoConfirm = false
                    SettingsPreferences.setIncognito(quickContext, true)
                })
        }
    }
    } // FloatingKeyboardContainer: resize overlay must stay outside the floating card.
    resizeOverlay?.let { controls ->
        // 调节框按分体画（外侧贴边、拖中缝）：26/14 键和固定九键都是；比例上下限、正方形吸附仍只给 26/14 键按分体算。
        val splitActive = inputPreferences.splitKeyboardEnabled &&
            splitsFullWidth(state.currentSchemaId, state.isAsciiMode, state.isFloatingMode)
        val letterSplit = splitActive && supportsSplitKeyboard(state.currentSchemaId, state.isAsciiMode)
        val splitLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
        val splitContext = LocalContext.current
        val splitPitchDp = rememberCalibratedKeyPitchDp()
        val splitGapSetting = splitGapPreview.value
            ?: if (splitLandscape) inputPreferences.splitGapLandscape else inputPreferences.splitGapPortrait
        // 只订阅预览矩形的宽度：纯移动时位置变、宽度不变，不让整个 KeyboardView 重算。
        val resizePreviewWidthPx by remember(sessionKey) { derivedStateOf { resizePreviewRect.value.width } }
        val splitGapFraction = SplitKeyboardGeometry.resolvedGap(splitGapSetting,
            resizePreviewWidthPx / resizeControlDensity.density,
            SplitKeyboardGeometry.gutterDp(state.isFloatingMode), splitPitchDp)
        val resizeConfigVer by KeysConfigHelper.configVersion.collectAsStateWithLifecycle()
        val resizeThemeLook = themeScheme.look
        val resizeCandidateTextSize = rememberCandidateTextSize()
        KeyboardResizeControlsHost(
            previewRect = resizePreviewRect,
            initialRect = initialPreviewRect,
            previewPaddingDp = previewPaddingDp,
            fixedHeightRange = fixedRange,
            fixedBottomInsetDp = fixedBottomInsetDp,
            bounds = if (state.isFloatingMode) floatingViewportBounds(hostWidthPx, hostHeightPx, minBottomPx)
                else ResizeRect(0f, 0f, hostWidthPx,
                    (hostHeightPx - fixedBottomInsetDp * resizeControlDensity.density).coerceAtLeast(1f)),
            initialBottomPaddingDp = initialPadding,
            bottomKeyClearance = floatingBottomClearance,
            density = resizeControlDensity,
            aspectLimits = KeyboardAspectLimits.forLayout(state.inputProfile.layout.kind, letterSplit, splitGapFraction),
            squareSnap = remember(resizeConfigVer, state.inputProfile, state.currentSchemaId, state.isAsciiMode,
                keyboardState, letterSplit, splitGapFraction, inputPreferences.wideKeys, inputPreferences.numberRow,
                inputPreferences.numberRowFullHeight, inputPreferences.evenMergedKeys, inputPreferences.zhuyinAligned,
                resizeCandidateTextSize, resizeThemeLook) {
                KeyboardSquareSnap.forActiveKeyboard(
                    profile = state.inputProfile,
                    schemaId = state.currentSchemaId,
                    isAsciiMode = state.isAsciiMode,
                    keyboardState = keyboardState,
                    split = letterSplit,
                    gapFraction = splitGapFraction,
                    preferences = inputPreferences,
                    candidateZoom = candidateTextZoom(resizeCandidateTextSize),
                    gapScaleX = resizeThemeLook?.visualGapScaleX ?: 1f,
                    gapScaleY = resizeThemeLook?.visualGapScaleY ?: 1f,
                )
            },
            splitGapFraction = splitGapSetting,
            splitPitchDp = splitPitchDp,
            onSplitGapChange = { splitGapPreview.value = it },
            onSplitGapCommit = {
                splitGapPreview.value?.let { SettingsPreferences.setSplitGapFraction(splitContext, splitLandscape, it) }
                splitOuterPreview.value?.let { SettingsPreferences.setSplitOuterDp(splitContext, splitLandscape, it) }
            },
            splitOuterDp = splitOuterSetting(splitOuterPreview.value,
                if (splitLandscape) inputPreferences.splitOuterLandscape else inputPreferences.splitOuterPortrait),
            onSplitOuterChange = { splitOuterPreview.value = it },
            rotation = if (state.isFloatingMode) resizeRotation else null,
            nonSplitRect = nonSplitPreviewRect,
            controls = controls,
        )
    }
}
}
}

@Composable
private fun KeyboardResizeControlsHost(
    previewRect: androidx.compose.runtime.MutableState<ResizeRect>,
    initialRect: ResizeRect,
    previewPaddingDp: androidx.compose.runtime.MutableIntState,
    fixedHeightRange: IntRange,
    fixedBottomInsetDp: Int,
    bounds: ResizeRect,
    initialBottomPaddingDp: Int,
    bottomKeyClearance: State<Float>,
    density: androidx.compose.ui.unit.Density,
    aspectLimits: KeyboardAspectLimits,
    squareSnap: KeyboardSquareSnap?,
    splitGapFraction: Float?,
    splitPitchDp: Float?,
    onSplitGapChange: (Float) -> Unit,
    onSplitGapCommit: () -> Unit,
    splitOuterDp: Float?,
    onSplitOuterChange: (Float) -> Unit,
    rotation: androidx.compose.runtime.MutableFloatState?,
    nonSplitRect: ResizeRect?,
    controls: @Composable () -> Unit,
) {
    // The controls and measured keyboard share one live rectangle.
    val session = KeyboardResizePreviewState(
        rect = previewRect.value,
        initialRect = initialRect,
        onRectChange = { previewRect.value = it },
        bounds = bounds,
        fixedHeightRange = fixedHeightRange,
        fixedBottomInsetDp = fixedBottomInsetDp,
        bottomPaddingDp = previewPaddingDp.intValue,
        floatingBottomClearanceDp = bottomKeyClearance.value,
        initialBottomPaddingDp = initialBottomPaddingDp,
        onBottomPaddingChange = { previewPaddingDp.intValue = it },
        aspectLimits = aspectLimits,
        squareSnap = squareSnap,
        splitGapFraction = splitGapFraction,
        splitPitchDp = splitPitchDp,
        onSplitGapChange = onSplitGapChange,
        onSplitGapCommit = onSplitGapCommit,
        splitOuterDp = splitOuterDp,
        onSplitOuterChange = onSplitOuterChange,
        rotation = rotation,
        nonSplitRect = nonSplitRect,
    )
    CompositionLocalProvider(
        LocalDensity provides density,
        LocalKeyboardResizePreviewState provides session,
    ) {
        Box(Modifier.fillMaxSize()) { controls() }
    }
}

/**
 * 长按候选的卡片：忘掉学习记录；引擎候选还能固定（[pinned] 非空：false 显示「固定」，true 显示「取消固定」）。
 * 没固定、现在排第 2 位以后（[placeHere] ≥ 2）时多一个「固定在第 N 位」：锁在现在的位置，别的词照常学习；
 * 这时原来的「固定」写成「固定第一」。已固定时 [pinnedPlace] 说明固定在哪（0 排第一）。
 */
@Composable
internal fun ForgetLearningConfirm(word: String, message: String?, modifier: Modifier,
    onCancel: () -> Unit, onConfirm: () -> Unit, pinned: Boolean? = null, onPin: () -> Unit = {},
    parts: List<String>? = null, onPart: (Int) -> Unit = {},
    pinnedPlace: Int = 0, placeHere: Int = 0, onPinHere: () -> Unit = {},
    swapChars: List<String>? = null, onSwapChar: (Int) -> Unit = {},
    /** 长按候选里能换肤色的表情：原色和 5 种肤色，点一个上屏那个（[onTone]）。 */
    tones: List<String>? = null, onTone: (String) -> Unit = {}) {
    if (pinned == null && tones.isNullOrEmpty()) {
        KeyboardConfirmCard(
            title = "忘掉学习",
            message = message ?: "删除「$word」的学习记录？词库原有的词回到原来的位置，你自己造的新词会被删掉。",
            confirmLabel = "忘掉",
            destructive = true,
            tag = "forget-learning-confirm",
            modifier = modifier, onCancel = onCancel, onConfirm = onConfirm,
            parts = parts, onPart = onPart)
        return
    }
    // 用户 11-16：说明太长、按钮名不合适。改成图标加短名「固定首位」「固定当前位置(N)」「取消固定」「忘记」，
    // 一行排开都看得见；说明只在已固定时留一行「已固定在第 N 位」。
    val here = pinned == false && placeHere >= 2
    val actions = buildList {
        // 不能固定（[pinned] 为 null）时只有表情肤色才走到这里：不出固定按钮。
        when (pinned) {
            true -> add(PinCardAction("取消固定", "forget-learning-confirm-extra", PinCardIcon.Unpin, onClick = onPin))
            false -> {
                add(PinCardAction("固定首位", "forget-learning-confirm-extra", PinCardIcon.Pin, onClick = onPin))
                if (here) add(PinCardAction("固定当前位置($placeHere)", "forget-learning-confirm-extra2",
                    PinCardIcon.PinAt(placeHere), onClick = onPinHere))
            }
            null -> Unit
        }
        add(PinCardAction("忘记", "forget-learning-confirm-forget", PinCardIcon.Forget, destructive = true, onClick = onConfirm))
    }
    CandidatePinCard(word, message ?: if (pinned == true && pinnedPlace >= 1) "已固定在第 $pinnedPlace 位" else null,
        actions, modifier, onCancel, parts, onPart, swapChars, onSwapChar, tones, onTone)
}

private sealed interface PinCardIcon {
    data object Pin : PinCardIcon
    data class PinAt(val place: Int) : PinCardIcon
    data object Unpin : PinCardIcon
    data object Forget : PinCardIcon
}

private class PinCardAction(val label: String, val tag: String, val icon: PinCardIcon,
    val destructive: Boolean = false, val onClick: () -> Unit)

/** 长按引擎候选的卡片：标题、最多一行说明、一行等宽的图标按钮；右上角 × 和点卡片外面都是取消。 */
@Composable
private fun CandidatePinCard(word: String, note: String?, actions: List<PinCardAction>, modifier: Modifier,
    onCancel: () -> Unit, parts: List<String>?, onPart: (Int) -> Unit,
    swapChars: List<String>? = null, onSwapChar: (Int) -> Unit = {},
    tones: List<String>? = null, onTone: (String) -> Unit = {}) {
    SplitGapTouchCover()
    val cardColors = keyboardCardColors()
    val tag = "forget-learning-confirm"
    Box(
        modifier = modifier
            .background(cardColors.scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onCancel)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 360.dp),
            colors = CardDefaults.cardColors(containerColor = cardColors.card)
        ) {
            Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("「$word」", style = MaterialTheme.typography.titleMedium, color = cardColors.text,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    androidx.compose.material3.IconButton(onClick = onCancel) {
                        Icon(Icons.Default.Close, contentDescription = "取消", tint = cardColors.text.copy(alpha = .7f))
                    }
                }
                Column(Modifier.padding(end = 8.dp).weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    if (!tones.isNullOrEmpty()) {
                        Text("点一个肤色上屏", style = MaterialTheme.typography.bodySmall, color = cardColors.text.copy(alpha = .7f))
                        Spacer(Modifier.height(6.dp))
                        EmojiToneChips(tones, cardColors.text, tag, onTone)
                        Spacer(Modifier.height(8.dp))
                    }
                    if (!parts.isNullOrEmpty()) {
                        Text("点一个词重选", style = MaterialTheme.typography.bodySmall, color = cardColors.text.copy(alpha = .7f))
                        Spacer(Modifier.height(6.dp))
                        SentencePartChips(parts, cardColors.text, tag, onPart)
                        Spacer(Modifier.height(8.dp))
                    }
                    if (!swapChars.isNullOrEmpty()) {
                        Text("点一个字换同音字", style = MaterialTheme.typography.bodySmall, color = cardColors.text.copy(alpha = .7f))
                        Spacer(Modifier.height(6.dp))
                        SentencePartChips(swapChars, cardColors.text, "$tag-char", onSwapChar)
                        Spacer(Modifier.height(8.dp))
                    }
                    if (note != null) {
                        Text(note, style = MaterialTheme.typography.bodyMedium, color = cardColors.text.copy(alpha = .7f),
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                    }
                }
                Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    actions.forEach { action ->
                        val tint = if (action.destructive) MaterialTheme.colorScheme.error else cardColors.text
                        Column(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(cardColors.text.copy(alpha = .08f))
                                .clickable(onClick = action.onClick)
                                .padding(horizontal = 4.dp, vertical = 8.dp)
                                .testTag(action.tag),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            PinCardIconView(action.icon, tint)
                            Spacer(Modifier.height(4.dp))
                            Text(action.label, style = MaterialTheme.typography.labelMedium, color = tint,
                                textAlign = TextAlign.Center, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

/** 长按表情卡片里的一行肤色：等宽排开，一个格子一个表情，点了上屏它。 */
@Composable
private fun EmojiToneChips(tones: List<String>, textColor: Color, tag: String, onTone: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tones.forEachIndexed { i, tone ->
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(textColor.copy(alpha = .08f))
                    .clickable { onTone(tone) }
                    .padding(vertical = 8.dp)
                    .testTag("$tag-tone-$i"),
                contentAlignment = Alignment.Center
            ) { Text(tone, fontSize = 24.sp, lineHeight = 28.sp, maxLines = 1) }
        }
    }
}

@Composable
private fun PinCardIconView(icon: PinCardIcon, tint: Color) {
    val size = Modifier.size(22.dp)
    when (icon) {
        PinCardIcon.Pin -> Icon(Icons.Default.PushPin, null, size, tint)
        PinCardIcon.Forget -> Icon(Icons.Default.DeleteOutline, null, size, tint)
        // 取消固定：图钉上画一道斜杠。
        PinCardIcon.Unpin -> Icon(Icons.Outlined.PushPin, null, size.drawWithContent {
            drawContent()
            drawLine(tint, androidx.compose.ui.geometry.Offset(2.dp.toPx(), 2.dp.toPx()),
                androidx.compose.ui.geometry.Offset(this.size.width - 2.dp.toPx(), this.size.height - 2.dp.toPx()),
                strokeWidth = 2.dp.toPx())
        }, tint)
        // 固定到当前位置：图钉右下角带位置数字。
        is PinCardIcon.PinAt -> Box(size) {
            Icon(Icons.Default.PushPin, null, Modifier.size(18.dp).align(Alignment.TopStart), tint)
            Text("${icon.place}", color = tint, fontSize = 10.sp, lineHeight = 10.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.align(Alignment.BottomEnd))
        }
    }
}

/**
 * 键盘内的确认卡（忘掉学习、开启无痕）。和剪贴板删除确认同一套卡片颜色：按键色卡片、主题字色，
 * 不用 Material 底（深色 iOS 上曾是白卡）。点卡片外面等于取消。
 */
@Composable
internal fun KeyboardConfirmCard(title: String, message: String, confirmLabel: String, destructive: Boolean,
    tag: String, modifier: Modifier, onCancel: () -> Unit, onConfirm: () -> Unit,
    extraLabel: String? = null, onExtra: () -> Unit = {},
    /** 第二个附加按钮（长按候选的「固定在第 N 位」）；按钮多了一行放不下就换行。 */
    extra2Label: String? = null, onExtra2: () -> Unit = {},
    /** 长按首选整句时拆出的词；点一个只重选它。 */
    parts: List<String>? = null, onPart: (Int) -> Unit = {}) {
    SplitGapTouchCover()
    val cardColors = keyboardCardColors()
    Box(
        modifier = modifier
            .background(cardColors.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel
            )
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 300.dp),
            colors = CardDefaults.cardColors(containerColor = cardColors.card)
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = cardColors.text
                )
                // 说明和整句拆词放进能上下滑的一段，按钮固定在卡片底下：键盘矮、按钮多（加了「固定」「固定在第 N 位」）
                // 时说明再长也只是这段变短可滑，「忘掉」不会被挤出卡片（#391）。
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (!parts.isNullOrEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "点一个词重选",
                        style = MaterialTheme.typography.bodySmall,
                        color = cardColors.text.copy(alpha = .7f)
                    )
                    Spacer(Modifier.height(6.dp))
                    SentencePartChips(parts, cardColors.text, tag, onPart)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cardColors.text.copy(alpha = .7f)
                )
                }
                Spacer(Modifier.height(12.dp))
                ConfirmCardButtons {
                    TextButton(onClick = onCancel) {
                        Text("取消", color = cardColors.text.copy(alpha = .7f))
                    }
                    if (extraLabel != null) {
                        Spacer(Modifier.width(4.dp))
                        TextButton(onClick = onExtra, modifier = Modifier.testTag("$tag-extra")) {
                            Text(extraLabel, color = cardColors.text)
                        }
                    }
                    if (extra2Label != null) {
                        Spacer(Modifier.width(4.dp))
                        TextButton(onClick = onExtra2, modifier = Modifier.testTag("$tag-extra2")) {
                            Text(extra2Label, color = cardColors.text)
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    TextButton(onClick = onConfirm) {
                        Text(confirmLabel, color = if (destructive) MaterialTheme.colorScheme.error else cardColors.text)
                    }
                }
            }
        }
    }
}

/** 长按删除待确认项：词文本 + 用户确认后执行的删除动作（候选栏/展开页/物理键盘候选窗共用）。 */
internal data class DeletePendingWord(
    val word: String,
    /** 弹窗说明；为空时用词库学习的说明。 */
    val message: String? = null,
    /** 引擎候选的固定按钮；null＝不显示（手写候选、没在组词）。 */
    val pin: PinChoice? = null,
    /** 长按首选整句时拆出的词；null＝不是整句（不显示）。 */
    val parts: SentenceParts? = null,
    /** 九键长按首选：首选里能换同音字的每个字，点了就换那个字；null＝不显示。 */
    val swap: SentenceParts? = null,
    /** 长按候选里的表情：它的肤色（原色在前），点一个上屏那个肤色；null＝不是能换肤色的表情（不显示）。 */
    val tones: EmojiTones? = null,
    val onConfirm: () -> Unit,
)

/** 候选里的表情能换的肤色（[com.kingzcheung.xime.data.EmojiSkinTone.variants]），和点了某个肤色后怎么上屏。 */
internal class EmojiTones(val variants: List<String>, val pick: (String) -> Unit)

/**
 * 候选里的表情（「候选里显示表情」）长按换肤色（12-07 他：「调整颜色的那种 emoji 可以支持长按」）：候选栏上表情最多一个
 * （引擎 emoji_limit.h），肤色不一个个摆出来，长按这一个表情在卡片里选。不是能换肤色的表情、不在组词时不出。
 */
internal fun emojiTones(callbacks: KeyboardCallbacks, cs: com.kingzcheung.xime.service.CandidateState, word: String,
    profile: com.kingzcheung.xime.settings.InputProfile, pick: (String) -> Unit): EmojiTones? {
    if (callbacks.onEmojiCandidateTone == null || !cs.isComposing) return null
    // 所有布局都有（LayoutFeatures 里不对布局提要求），走同一个登记，布局矩阵测试才管得到它。
    if (!com.kingzcheung.xime.settings.LayoutFeatures.supports(com.kingzcheung.xime.settings.LayoutFeature.CANDIDATE_EMOJI, profile)) return null
    val variants = com.kingzcheung.xime.data.EmojiSkinTone.variants(word).takeIf { it.size > 1 } ?: return null
    return EmojiTones(variants, pick)
}

/** 长按首选整句：拆出的词，以及点了第几个词后去重选。 */
internal class SentenceParts(val words: List<String>, val reselect: (Int) -> Unit)

/**
 * 首选是引擎组出来的整句（两个词以上）时拆成词；其它候选、拿不到（引擎正忙）都不拆。
 * 26 键全拼和双拼用首选上的拖选改局部（PR #363），不再出拆词；其它方案或物理键盘候选窗没有拖选时出拆词。
 */
internal fun sentenceParts(callbacks: KeyboardCallbacks, cs: com.kingzcheung.xime.service.CandidateState,
    word: String, first: Boolean, profile: com.kingzcheung.xime.settings.InputProfile, dragEdit: Boolean): SentenceParts? {
    val reselect = callbacks.onReselectSentenceWord ?: return null
    // 开着拖选时只在长句上拖选；短句或开关关着没有拖选，回到卡片里拆词重选，两种入口仍不同时出现。
    if ((usesSentenceDragEdit(profile) || usesT9DragReselect(profile)) && sentenceDragApplies(word, dragEdit)) return null
    if (!first || !cs.isComposing || cs.candidates.firstOrNull() != word) return null
    val words = callbacks.sentenceWords(word)?.takeIf { it.size >= 2 } ?: return null
    return SentenceParts(words) { target ->
        if (callbacks.isCandidateSnapshotCurrent(cs)) reselect(words, target)
    }
}

/**
 * 九键长按首选（他 12-07「九键也能长按换字」）：卡片上多一排首选里的字，点一个字就用原句的读音换同音字。
 * 以前单字长按、短句长按只出「固定首位」卡片，换同音字只能在 5 个字以上的首选上往上拖。
 * 只给九键全拼正在组词的首选；没有能换的汉字（英文、数字）时为 null。
 */
private fun t9SameReadingSwap(callbacks: KeyboardCallbacks, cs: com.kingzcheung.xime.service.CandidateState,
    word: String, first: Boolean, profile: com.kingzcheung.xime.settings.InputProfile, asciiMode: Boolean,
    open: (Int, Int) -> Unit): SentenceParts? {
    if (asciiMode || !usesT9DragReselect(profile) || callbacks.onOpenSentenceEdit == null) return null
    if (!first || !cs.isComposing || cs.candidates.firstOrNull() != word) return null
    val spans = t9SwappableCharacters(word).takeIf { it.isNotEmpty() } ?: return null
    return SentenceParts(spans.map { word.substring(it.first, it.last + 1) }) { target ->
        val span = spans.getOrNull(target) ?: return@SentenceParts
        if (callbacks.isCandidateSnapshotCurrent(cs)) open(span.first, span.last + 1)
    }
}

/** 整句拆出的词，一行排不下就换行；每个词一个按钮。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SentencePartChips(parts: List<String>, textColor: Color, tag: String, onPart: (Int) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        parts.forEachIndexed { index, part ->
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(textColor.copy(alpha = .1f))
                    .clickable { onPart(index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("$tag-part-$index"),
                contentAlignment = Alignment.Center
            ) {
                Text(part, style = MaterialTheme.typography.titleMedium, color = textColor)
            }
        }
    }
}

/** 卡片底部的按钮，一行放不下（多了「固定在第 N 位」）就换行。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ConfirmCardButtons(content: @Composable () -> Unit) {
    // 和原来的 Row 一样按内容宽，放得下时位置不变；放不下才换行。
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.End,
        verticalArrangement = Arrangement.Center,
    ) { content() }
}

/** 固定在第几位最多到这里（三页九个），和 candidate_pins.h 的 kMaxPlace 一致。 */
private const val MAX_PIN_PLACE = 27

/**
 * 长按卡片的固定按钮：现在是否已固定（[pinnedPlace] 固定在第几位，0 排第一），按下后切换；
 * [placeHere] ≥ 2 时还能「固定在第 N 位」（[applyHere]）。
 */
internal class PinChoice(val pinned: Boolean, val pinnedPlace: Int = 0, val placeHere: Int = 0,
    val applyHere: (() -> Unit)? = null, val apply: () -> Unit)

/** 引擎候选长按时查一次固定状态；拿不到（没在组词、引擎正忙）就不显示固定按钮。 */
internal fun pinChoice(callbacks: KeyboardCallbacks, cs: com.kingzcheung.xime.service.CandidateState, word: String): PinChoice? {
    val onPin = callbacks.onCandidatePin ?: return null
    if (!cs.isComposing) return null
    val places = callbacks.candidatePinPlaces(word)
    val pinned = if (places != null) places.getOrElse(0) { -1 } >= 0 else callbacks.candidatePinState(word) ?: return null
    val menuPlace = places?.getOrNull(1) ?: 0
    val onPinAt = callbacks.onCandidatePinAt?.takeIf { !pinned && menuPlace in 2..MAX_PIN_PLACE }
    return PinChoice(pinned, pinnedPlace = places?.getOrNull(0)?.coerceAtLeast(0) ?: 0,
        placeHere = if (onPinAt != null) menuPlace else 0,
        applyHere = onPinAt?.let { at -> { if (callbacks.isCandidateSnapshotCurrent(cs)) at(word, menuPlace) } }) {
        if (callbacks.isCandidateSnapshotCurrent(cs)) onPin(word, !pinned)
    }
}

/**
 * The clipboard above the search field, showing what the field matches as it is typed: committed
 * text, plus the word still being composed (its pinyin initials; on the 9-key keypad, its keys).
 * The composition is read here, so each key recomposes only this board, not the whole keyboard.
 */
@Composable
private fun ClipboardSearchResults(
    clipboard: com.kingzcheung.xime.clipboard.ClipboardManager,
    candidateState: State<CandidateState>,
    t9: Boolean,
    profile: com.kingzcheung.xime.settings.InputProfile,
    items: List<com.kingzcheung.xime.clipboard.ClipboardItem>,
    callbacks: KeyboardCallbacks,
    onRemoveText: (List<Long>) -> Unit,
    modifier: Modifier,
    showControls: Boolean = true,
) {
    val field by clipboard.boardQuery.collectAsStateWithLifecycle()
    val composing = candidateState.value.let { if (it.isComposing) it.shownPreedit(profile) else "" }
    val query = remember(field, composing, t9) { com.kingzcheung.xime.clipboard.ClipboardLiveQuery(field, composing, t9) }
    // The space is there from the first frame; the results rise into it with the panel motion.
    // Only the layer moves, so nothing is measured or recomposed while it runs.
    val reveal = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, keyboardPanelMotion(true)) }
    Box(modifier.clipToBounds()) {
    com.kingzcheung.xime.ui.menubar.ConnectedClipboardBoard(
        items, initialImages = false, expanded = false,
        onBack = {}, onQuickSend = {},
        onSelectText = { text -> callbacks.onClipboardSearchSelect?.invoke(text) },
        onRemoveText = onRemoveText, onAddQuick = {}, onSplit = { _, _ -> },
        onImageSelect = { image -> callbacks.onClipboardSearchImageSelect?.invoke(image) },
        onImageShare = { _, _ -> }, onSystemPaste = {}, onPullRemote = null,
        onTranslateText = callbacks.onClipboardTranslate,
        keepQueryOnDispose = true, liveQuery = query, showControls = showControls,
        onFeedback = { callbacks.onKeyPressDown?.invoke("toolbar") },
        modifier = Modifier.fillMaxSize().graphicsLayer {
            translationY = (1f - reveal.value) * size.height
            alpha = reveal.value
        },
    )
    }
}

/**
 * 「键盘滑动」移光标：在键盘上横着滑过 60dp 后按格移动光标。字母键盘（含九键、笔画）和数字页、常用符号页共用这一套；
 * 以前只有字母键盘接了，切到数字页、常用符号页就滑不动（用户反馈 10-31「左右快捷横移在部分界面不可用」）。
 * [suppressCursorMove] 由页面里的 Shift、语言键、退格左滑等置位，按在这些键上的那根手指不当成移光标。
 * 一指按住 Shift、另一指在键盘上滑是选中文字，同长按空格移光标（用户 11-22）；跟哪根手指见 [KeyboardSwipeFingers]。
 * 只认真按着的 Shift：单次大写（含句首自动大写）亮着时滑动照旧只移光标，不变成选中。
 */
@Composable
internal fun keyboardSwipeCursor(onCursorMove: ((Int) -> Unit)?, inputPreferences: KeyboardInputPreferences,
    suppressCursorMove: androidx.compose.runtime.MutableState<Boolean>): Modifier {
    val currentOnCursorMove = rememberUpdatedState(onCursorMove)
    val cursorUnitPx = rememberCursorUnitPx()
    val cursorRootView = LocalView.current.rootView
    if (onCursorMove == null || inputPreferences.cursorGesture != CursorGestureMode.KEYBOARD) return Modifier
    return Modifier.pointerInput(inputPreferences.cursorStepDp, inputPreferences.cursorSwipeLines, cursorUnitPx) {
        val fallbackStepPx = inputPreferences.cursorStepDp * cursorUnitPx
        val activationThresholdPx = KEYBOARD_SWIPE_CURSOR_START_DP.dp.toPx()
        awaitEachGesture {
            suppressCursorMove.value = false
            val first = awaitFirstDown(requireUnconsumed = false)
            val fingers = KeyboardSwipeFingers<androidx.compose.ui.input.pointer.PointerId>()
            fingers.onEvent(listOf(first.id), suppressCursorMove.value, active = false)
            var trackedId = fingers.tracked
            var origin = first.position
            var isCursorGesture = false
            var cursorSteps = CursorStepAccumulator(fallbackStepPx)
            var lastX = first.position.x
            fun stopCursor(uptimeMillis: Long?) {
                if (isCursorGesture) {
                    uptimeMillis?.let { SpaceAfterCursorGuard.mark(it) }
                    SpaceCursorShift.end()
                }
                isCursorGesture = false
            }

            try {
                do {
                    // 未起滑前走 Main，让 Shift、语言键与键内手势先判；一旦进入移光标改走 Initial，
                    // 跨行纵向偏移时不丢失捕获，也防止子按键在抬手时误出字或误触角标（#933）。
                    val pass = if (isCursorGesture) androidx.compose.ui.input.pointer.PointerEventPass.Initial
                        else androidx.compose.ui.input.pointer.PointerEventPass.Main
                    val event = awaitPointerEvent(pass)
                    val downs = event.changes.filter { it.pressed && !it.previousPressed }
                    fingers.onEvent(downs.map { it.id }, suppressCursorMove.value, isCursorGesture)
                    if (fingers.tracked != trackedId) {
                        trackedId = fingers.tracked
                        downs.firstOrNull { it.id == trackedId }?.let {
                            origin = it.position
                            lastX = it.position.x
                            cursorSteps = CursorStepAccumulator(fallbackStepPx)
                        }
                    }
                    val change = trackedId?.let { id -> event.changes.firstOrNull { it.id == id } }
                    if (change != null && change !in downs) {
                        val dx = change.position.x - origin.x
                        val dy = change.position.y - origin.y
                        if (!change.pressed) {
                            if (isCursorGesture) change.consume()
                            stopCursor(change.uptimeMillis)
                            fingers.release(change.id)
                            trackedId = null
                        } else if (change.isConsumed && !isCursorGesture) {
                            // 键自己接走了这根手指（退格左滑、角标上下滑等）：这根不再移光标，同原来。
                            stopCursor(null)
                            fingers.release(change.id)
                            trackedId = null
                        } else if (isCursorGesture || keyboardSwipeHorizontal(dx, dy)) {
                            if (!isCursorGesture && kotlin.math.abs(dx) > activationThresholdPx) {
                                isCursorGesture = true
                                lastX = change.position.x
                                // 按住 Shift 滑是选中；单次大写不算（见上）。
                                SpaceCursorShift.begin(oneShotShift = false)
                                CursorLineMetrics.request()
                            }

                            if (isCursorGesture) {
                                change.consume()
                                cursorSteps.stepPx = lineCursorStepPx(cursorRootView.width / 2f,
                                    inputPreferences.cursorSwipeLines, CursorLineMetrics.charsPerLine, fallbackStepPx, cursorUnitPx)
                                val steps = cursorSteps.move(change.position.x - lastX)
                                lastX = change.position.x
                                if (steps != 0) currentOnCursorMove.value?.invoke(steps)
                            }
                        }
                    }
                    // 还有手指按着（比如按住 Shift 的那根）就接着等：松开滑动的手指再滑一次照样能移、能选。
                } while (event.changes.any { it.pressed })
            } finally {
                if (isCursorGesture) SpaceCursorShift.end()
            }
        }
    }
}

/** 工具栏上这个插件的按钮对应的面板正开着：再点是关，按钮亮着。 */
internal fun toolPanelOpenFor(visible: Boolean, openPluginId: String, pluginId: String): Boolean =
    visible && openPluginId == pluginId

/** 方案还在准备时，加载遮罩只盖在中文主键盘上；数字、符号、手写、语音、英文和其他面板照常用（用户 11-25）。 */
internal fun schemePreparingShown(page: KeyboardPage, overlayVisible: Boolean, voiceMode: Boolean,
    handwritingMode: Boolean, asciiMode: Boolean): Boolean =
    page is KeyboardPage.Main && (page.type == MainType.FULL || page.type == MainType.STROKE) &&
        !overlayVisible && !voiceMode && !handwritingMode && !asciiMode

/**
 * 键盘下方那排按钮的外壳（用户 12-01，默认关）：菜单里直接编辑时这一排变淡、不接触摸，也不当拖放目标。
 * 从 KeyboardView 的大 lambda 里挪出来的，行为不变；proguard-rules.pro 里钉住不让 R8 内联回去。
 */
@Composable
private fun KeyboardBottomRowHost(
    state: KeyboardUiState,
    inlineEditor: InlineQuickActionEditor,
    bottomQuickActions: List<ToolbarAction>,
    candidateTextColor: Color,
    dividerColor: Color,
    accentColor: Color,
    candidateSelectedTextColor: Color,
    keyBgColor: Color,
    voiceAmplitudeState: State<Float>,
    callbacks: KeyboardCallbacks,
) {
    val editingInline = inlineEditor.active
    val bottomLayout = QuickActionLayout(state.toolbarButtons, state.menuButtons, state.bottomButtons)
    // 菜单里直接编辑只管工具栏和菜单：这一排变淡、不接触摸，也不当拖放目标（不把编辑器传进去）。
    CompositionLocalProvider(LocalInlineQuickActionEditor provides null) {
        KeyboardBottomButtonRow(
            actions = bottomQuickActions,
            visuals = CandidateBarVisuals(
                backgroundColor = Color.Transparent,
                textColor = candidateTextColor,
                dividerColor = dividerColor,
                accentColor = accentColor,
                selectedTextColor = candidateSelectedTextColor,
                isDarkTheme = state.isDarkTheme,
                preeditBackgroundColor = keyBgColor,
            ),
            voiceAmplitude = voiceAmplitudeState.value,
            voiceState = state.voiceRecognitionState,
            // 长按两秒拖动换位后保存；这个键盘上没显示的（别的键盘专用、语音关着时的麦克风）按原位置放回。
            onCursorMove = if (LocalKeyboardInputPreferences.current.bottomLiftCursor) callbacks.onCursorMove else null,
            onReorder = if (editingInline) null else callbacks.onUpdateQuickActions?.let { save ->
                { ids: List<String> ->
                    save(QuickActionLayout.restoreHidden(
                        QuickActionLayout(bottomLayout.toolbar, bottomLayout.menu, ids), bottomLayout,
                        bottomLayout.bottom.toSet() - ids.toSet()))
                }
            },
            modifier = Modifier.fillMaxWidth().height(state.bottomRowDp.dp)
                .graphicsLayer { alpha = if (editingInline) .38f else 1f }
                .then(if (editingInline) Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                .changes.forEach { it.consume() }
                        }
                    }
                } else Modifier),
        )
    }
}

/** 语音没起来时盖在键盘顶上的一行提示；原因是模型没下载或坏了时点它直接打开 设置 → 语音转文本（11-25 用户）。 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.KeyboardVoiceNoticeLayer(
    notice: String, keyTextColor: Color, keyboardBgColor: Color, keyboardContext: android.content.Context,
) {
    val opensSettings = com.kingzcheung.xime.speech.SpeechStartProblems.opensSettings(notice)
    Box(Modifier.matchParentSize().then(Modifier.zIndex(21f)), contentAlignment = Alignment.TopCenter) {
        Text(notice, color = keyTextColor, fontSize = 13.sp, maxLines = 3,
            modifier = Modifier.padding(8.dp).background(keyboardBgColor.copy(alpha = 0.95f), RoundedCornerShape(8.dp))
                .then(if (opensSettings) Modifier.clickable {
                    keyboardContext.startActivity(com.kingzcheung.xime.service.settingsActivityIntent(keyboardContext,
                        com.kingzcheung.xime.ui.settings.SettingsRoutes.SpeechToText))
                } else Modifier)
                .padding(horizontal = 12.dp, vertical = 6.dp).testTag("voice-notice"),
            textDecoration = if (opensSettings) androidx.compose.ui.text.style.TextDecoration.Underline else null)
    }
}

/** 这条提示水平方向滑走多远算「滑走」（12-11）：跟手走到这里就收起，不到就弹回原位。 */
private const val FORGET_UNDO_SWIPE_DISMISS_DP = 48

/**
 * 长按删除候选后盖在键盘顶上的一行：说删掉了什么，右边「撤销」（12-07）。和语音提示同一个位置、同一个样子；
 * 只盖这一行，下面的键照常能按（按键、选字就收起，见 CandidateForgetUndo）。
 * 12-11：这一行能像通知一样左右滑走，向左向右都算；滑走只收起提示，刚删的词库结果不动。
 */
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.KeyboardForgetUndoLayer(
    message: String, keyTextColor: Color, keyboardBgColor: Color, onUndo: (() -> Unit)?,
    onDismiss: (() -> Unit)? = null,
) {
    // 手势挂在这一行上，不挂外面 matchParentSize 的 Box：那层是整块键盘的覆盖层，挂上去会吃掉下面按键的
    // 点击和滑动。跟手时只改平移、不淡出（用户 12-11：滑到后半段发涩，也不要透明度）；没滑够松手弹回原位。
    val swipeScope = rememberCoroutineScope()
    val dismissOnSwipe: () -> Unit = onDismiss ?: {}
    val dismissAtPx = with(LocalDensity.current) { FORGET_UNDO_SWIPE_DISMISS_DP.dp.toPx() }
    var swipeOffsetPx by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(message) { settleJob?.cancel(); swipeOffsetPx = 0f }
    Box(Modifier.matchParentSize().then(Modifier.zIndex(21f)), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.padding(8.dp)
            // 只改 graphicsLayer 的平移：每帧只重画，不重新测量/重新放置，也不加透明图层（12-11 用户：后半段发涩）。
            .graphicsLayer { translationX = swipeOffsetPx }
            .background(keyboardBgColor.copy(alpha = 0.95f), RoundedCornerShape(8.dp))
            .then(if (onDismiss == null) Modifier else Modifier.pointerInput(onDismiss) {
                detectHorizontalDragGestures(
                    // 起滑时先停掉上一次的回弹，免得动画和跟手抢着写同一个位置。
                    onDragStart = { settleJob?.cancel() },
                    onDragCancel = {
                        settleJob = swipeScope.launch {
                            animate(swipeOffsetPx, 0f, animationSpec = CyMotion.move()) { value, _ -> swipeOffsetPx = value }
                        }
                    },
                    onDragEnd = {
                        // 滑够阈值：收回提示（和到时、按键收起同一条路，dismiss() 本身幂等）。
                        if (abs(swipeOffsetPx) >= dismissAtPx) {
                            dismissOnSwipe()
                        } else {
                            settleJob = swipeScope.launch {
                                animate(swipeOffsetPx, 0f, animationSpec = CyMotion.move()) { value, _ -> swipeOffsetPx = value }
                            }
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        swipeOffsetPx += dragAmount
                    },
                )
            })
            .padding(start = 12.dp).testTag("forget-undo"), verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = keyTextColor, fontSize = 13.sp, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
            if (onUndo != null) TextButton(onClick = onUndo, modifier = Modifier.testTag("forget-undo-action")) {
                Text("撤销", color = keyTextColor, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            } else Spacer(Modifier.width(12.dp))
        }
    }
}

/** 点了还在部署的方案：这块键盘就是那个方案在加载，和「正在加载词库」同一个样子，好了自动换上。 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.KeyboardSchemePreparingLayer(
    name: String, keyTextColor: Color, keyboardBgColor: Color, onCancel: (() -> Unit)?,
) {
    SplitGapTouchCover()
    Box(Modifier.matchParentSize().zIndex(21f).background(keyboardBgColor.copy(alpha = 0.97f))
        .testTag("scheme-preparing").clickable {}, contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("正在加载「$name」", color = keyTextColor, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            androidx.compose.material3.LinearProgressIndicator(Modifier.width(180.dp),
                color = keyTextColor, trackColor = keyTextColor.copy(alpha = 0.18f))
            Spacer(Modifier.height(10.dp))
            Text("准备完成后自动切换", color = keyTextColor.copy(alpha = 0.85f),
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
            if (onCancel != null) TextButton(onClick = { onCancel() }) {
                Text("先不换", color = keyTextColor)
            }
        }
    }
}

/**
 * 「正在加载词库」盖板。A short startup (the IME service recreated, the engine still resident) must not flash
 * "正在加载词库" and a progress bar on every keyboard open. The plain panel still covers the keys at once (input
 * stays gated by InputReadiness); the words and bar follow only when loading really takes a while, or right away
 * for an error.
 */
@Composable
private fun KeyboardDeployOverlay(
    isDeploying: Boolean, deploymentMessage: String, keyTextColor: Color, keyboardBgColor: Color,
    onSwitchKeyboard: (() -> Unit)?, onHideKeyboard: (() -> Unit)?,
    engineUnavailable: Boolean = false,
    onBasicText: ((String) -> Unit)? = null,
    onBasicKeyCode: ((Int) -> Unit)? = null,
    onRetryEngine: (() -> Unit)? = null,
) {
    var deployNoticeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(isDeploying) {
        deployNoticeVisible = false
        if (isDeploying) {
            kotlinx.coroutines.delay(DEPLOY_NOTICE_DELAY_MS)
            deployNoticeVisible = true
        }
    }
    // 卡住了（12-07 群友：更新后一直在加载，等了大半天，重启手机才好）：三分钟没有任何进展就给「重新启动输入法」，
    // 效果和重启手机一样，不用真去重启手机。进展看准备的每一步、编译时 build 目录里的文件，正常编译会不断写文件，一般不会误给；真点了，librime 按校验和判断，编好的词库不重编。
    var stalled by remember { mutableStateOf(false) }
    // 只在盖着时看进展：平时设置里编译词库不该让键盘跟着重组。
    val progress = if (isDeploying)
        com.kingzcheung.xime.rime.PreparationProgress.state.collectAsStateWithLifecycle().value else null
    val lastProgressAt = progress?.lastChangeAt ?: 0L
    LaunchedEffect(isDeploying, lastProgressAt) {
        stalled = false
        if (!isDeploying) { deployOverlaySince = 0L; return@LaunchedEffect }
        val now = android.os.SystemClock.elapsedRealtime()
        if (deployOverlaySince == 0L) deployOverlaySince = now
        val quietSince = maxOf(deployOverlaySince, lastProgressAt)
        kotlinx.coroutines.delay((quietSince + DEPLOY_STALL_MS - now).coerceAtLeast(0L))
        stalled = true
        val seconds = (android.os.SystemClock.elapsedRealtime() - quietSince) / 1000
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.kingzcheung.xime.service.ImeRestart.logStall(seconds)
        }
    }
    // 等了多久，每秒走一次；只在盖着时走。
    var now by remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(isDeploying) {
        while (isDeploying) {
            now = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(1_000L)
        }
    }
    val since = deployOverlaySince
    // 这次盖上以后报过的进度才显示：上一次准备留下的记录不算。
    val freshProgress = progress?.takeIf { since > 0L && it.lastChangeAt >= since }
    val stepLine = freshProgress?.let { state ->
        val step = state.step?.takeIf { it != com.kingzcheung.xime.rime.PreparationProgress.Step.DONE }
        listOfNotNull(step?.let { "第 ${it.ordinal + 1}/${com.kingzcheung.xime.rime.PreparationProgress.Step.entries.size - 1} 步 ${it.label}" },
            state.detail.takeIf { it.isNotEmpty() }).joinToString("：")
    }.orEmpty()
    val slow = isDeploying && since > 0L && now - since >= DEPLOY_SLOW_MS
    val slowReport = if (slow && progress != null) com.kingzcheung.xime.rime.PreparationProgress.slowReport(
        progress, com.kingzcheung.xime.BuildConfig.VERSION_NAME, since, now) else ""
    val context = androidx.compose.ui.platform.LocalContext.current
    // 正在算的是导入方案在合并键布局上的拼写索引，而且开着「滑动精确选字母」：这就是慢的原因，直接告诉用户去哪关。
    val slowCause = if (!slow) "" else freshProgress?.detail?.let(com.kingzcheung.xime.rime.PreparationProgress::targetOf)
        ?.takeIf { com.kingzcheung.xime.settings.DoublePinyinSchemes.importedLayoutBase(it) != null &&
            com.kingzcheung.xime.settings.DoublePinyinSchemes.importedExactSwipe(context) }
        ?.let { "这是导入方案在合并键布局上的拼写索引，开着「滑动精确选字母」时要算几分钟。嫌慢可在「布局管理」里关掉这个开关" }.orEmpty()
    LaunchedEffect(slow) {
        if (slow) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.kingzcheung.xime.rime.PreparationProgress.logSlow(
                com.kingzcheung.xime.rime.PreparationProgress.slowReport(
                    com.kingzcheung.xime.rime.PreparationProgress.state.value,
                    com.kingzcheung.xime.BuildConfig.VERSION_NAME, since, android.os.SystemClock.elapsedRealtime()))
        }
    }
    if (!isDeploying) return
    SplitGapTouchCover()
    // 引擎连着失败或卡住：不再盖一张只能等的加载页，给不经过引擎的基础键盘，照样能打字（12-13 P0 排查 R02）。
    if (engineUnavailable && onBasicText != null && onBasicKeyCode != null) {
        Box(Modifier.fillMaxWidth().fillMaxHeight().testTag("deploy-overlay")) {
            BasicFallbackKeyboard(deploymentMessage.ifEmpty { "输入法引擎没能启动，先用基础键盘打字" },
                keyTextColor, keyboardBgColor.copy(alpha = 0.97f), onBasicText, onBasicKeyCode, onRetryEngine, onSwitchKeyboard)
        }
        return
    }
    val isError = deploymentMessage.contains("超时") || deploymentMessage.contains("失败")
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            // 不透明的键盘底色：玻璃下面板几乎透明，挡不住下面的按键和文字。
            .background(keyboardBgColor.copy(alpha = 0.97f))
            .testTag("deploy-overlay")
            .clickable {},
        contentAlignment = Alignment.Center
    ) {
        if (deployNoticeVisible || isError) Column(
            modifier = Modifier.padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "正在加载词库",
                color = keyTextColor,
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium
            )
            if (!isError) {
                Spacer(modifier = Modifier.height(10.dp))
                androidx.compose.material3.LinearProgressIndicator(
                    modifier = Modifier.width(180.dp).testTag("deploy-progress"),
                    color = keyTextColor, trackColor = keyTextColor.copy(alpha = 0.18f))
                Spacer(modifier = Modifier.height(10.dp))
            }
            Text(
                text = deploymentMessage.ifEmpty { "正在初始化..." },
                color = keyTextColor.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium
            )
            // 正在做哪一步、哪个文件（和设置向导第 2 步同一份进度）。
            if (stepLine.isNotEmpty()) Text(
                text = stepLine,
                color = keyTextColor.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("deploy-step")
            )
            if (isError) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "正在自动处理，未就绪前无法输入",
                    color = keyTextColor.copy(alpha = 0.5f),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            } else if (slowReport.isEmpty()) {
                // 等久了换成下面那一行定位信息，键盘高度有限，不两段都放。
                Text(
                    text = "首次使用或更新后需要一点时间，完成后自动恢复键盘；期间的按键不会补输入",
                    color = keyTextColor.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium
                )
            }
            if (slowReport.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "比平时久。把这一页截图发给开发者就能定位：\n$slowReport" +
                        if (slowCause.isEmpty()) "" else "\n$slowCause",
                    color = keyTextColor.copy(alpha = 0.85f),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("deploy-slow")
                )
            }
            if (stalled) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "好几分钟没有进展了。点「重新启动输入法」，和重启手机一样，词库和学习记录不会丢",
                    color = keyTextColor.copy(alpha = 0.85f),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (stalled) TextButton(onClick = { com.kingzcheung.xime.service.ImeRestart.restart() },
                    modifier = Modifier.testTag("deploy-restart")) {
                    Text("重新启动输入法", color = keyTextColor)
                }
                TextButton(onClick = { onSwitchKeyboard?.invoke() }) {
                    Text("切换输入法", color = keyTextColor)
                }
                TextButton(onClick = { onHideKeyboard?.invoke() }) {
                    Text("收起", color = keyTextColor)
                }
            }
        }
    }
}
