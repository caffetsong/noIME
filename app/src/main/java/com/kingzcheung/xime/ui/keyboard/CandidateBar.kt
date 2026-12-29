package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.ui.theme.LocalSelectedCandidateWeight
import com.kingzcheung.xime.ui.common.secondaryClick
import com.kingzcheung.xime.ui.common.wheelScroll
import com.kingzcheung.xime.service.displaySelection
import androidx.compose.foundation.magnifier

import com.kingzcheung.xime.ui.theme.VisualStyles
import com.kingzcheung.xime.ui.theme.visualMaterial
import com.kingzcheung.xime.ui.theme.drawUnderTopFeather
import com.kingzcheung.xime.ui.theme.liquidGlassEdge
import com.kingzcheung.xime.ui.theme.liveWindowPosition
import com.kingzcheung.xime.ui.theme.withSharedBackdropMotion

import com.kingzcheung.xime.service.PredictionManager
import android.annotation.SuppressLint
import android.content.SharedPreferences
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.core.tween
import com.kingzcheung.xime.ui.theme.cySwapFadeIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardDoubleArrowDown
import androidx.compose.material.icons.outlined.HighlightOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.FirstBaseline
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.R
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.settings.CandidateCommentMode
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.speech.RecognitionState

@Immutable
data class CandidateBarVisuals(
    val backgroundColor: Color,
    val textColor: Color,
    val dividerColor: Color,
    val accentColor: Color = Color(0xFF1A73E8),
    val selectedTextColor: Color = Color(0xFF1A73E8),
    val isDarkTheme: Boolean = false,
    val preeditBackgroundColor: Color = Color.Unspecified,
    val opaqueComments: Boolean = false,
    val textShadow: androidx.compose.ui.graphics.Shadow? = null,
    val glassControlBackground: Color? = null,
)

private val NoSentenceSelection: androidx.compose.runtime.State<com.kingzcheung.xime.service.SentenceEditSession?> =
    androidx.compose.runtime.mutableStateOf(null)
/** 交的是 State：只有读 `.value` 的拼音条随拖选重绘。 */
internal val LocalSentenceSelection =
    androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<com.kingzcheung.xime.service.SentenceEditSession?>> { NoSentenceSelection }

/** Highlight the replacement in the first sentence while its local editor is open. */
internal data class SentenceCandidateHighlight(val sentence: String, val start: Int, val end: Int)
internal val LocalSentenceCandidateHighlight = androidx.compose.runtime.staticCompositionLocalOf<SentenceCandidateHighlight?> { null }

internal enum class CandidatePrimaryMode { PLAIN, HIGHLIGHT, EDITABLE }

/** 编辑器打开时暂停拖选，但首项仍要显示替换范围。普通项不需要逐字命中布局。 */
internal fun candidatePrimaryMode(
    text: String, index: Int, interactive: Boolean, hasSelectionHandler: Boolean,
    active: SentenceCandidateHighlight?,
): CandidatePrimaryMode = when {
    interactive && hasSelectionHandler && text.isNotEmpty() -> CandidatePrimaryMode.EDITABLE
    index == 0 && active != null && text.endsWith(active.sentence) -> CandidatePrimaryMode.HIGHLIGHT
    else -> CandidatePrimaryMode.PLAIN
}

private class CandidateSentenceDrag {
    // 只有长按命中时读取，排版结果本身不参与组合。
    var layout: androidx.compose.ui.text.TextLayoutResult? = null
    var selection by mutableStateOf<IntRange?>(null)
    var magnifier by mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified)
}

internal fun sentenceCandidateText(text: String, index: Int, drag: IntRange?,
                                   active: SentenceCandidateHighlight?, color: Color): AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        val selected = drag ?: active?.takeIf { index == 0 && text.endsWith(it.sentence) }
            ?.let { item ->
                val prefix = text.length - item.sentence.length
                (prefix + item.start) until (prefix + item.end)
            }
        selected?.takeIf { !it.isEmpty() && it.first >= 0 && it.last < text.length }?.let {
            addStyle(androidx.compose.ui.text.SpanStyle(background = color.copy(alpha = 0.3f)), it.first, it.last + 1)
        }
    }

data class CandidateBarCallbacks(
    val onCandidateSelect: (Int) -> Unit,
    val onVisibleCandidatesChanged: ((List<String>) -> Unit)? = null,
    val onVisibleAssociationsChanged: ((List<String>) -> Unit)? = null,
    val onLogoClick: (() -> Unit)? = null,
    val onBack: (() -> Unit)? = null,
    val onHideKeyboard: (() -> Unit)? = null,
    val onShowMoreCandidates: (() -> Unit)? = null,
    val onClearAssociation: (() -> Unit)? = null,
    val onInputTextClick: (() -> Unit)? = null,
    val onAssociationSelect: ((Int) -> Unit)? = null,
    val onDismissClipboardPreview: (() -> Unit)? = null,
    /** 自动填充建议栏的「<」，见 [AutofillSuggestionBar]。 */
    val onDismissInlineSuggestions: (() -> Unit)? = null,
    val onOpenClipboard: (() -> Unit)? = null,
    val onClipboardImageSelect: ((com.kingzcheung.xime.clipboard.ClipboardImage) -> Unit)? = null,
    val onExpandClipboardImages: (() -> Unit)? = null,
    val onCancelInput: (() -> Unit)? = null,
    /** 展开着在候选栏上往右划过门槛：收回展开页，打的字留着（11-21；没展开时往左划展开，同合并前）。 */
    val onCollapseCandidates: (() -> Unit)? = null,
    val onReorderToolbar: ((List<String>) -> Unit)? = null,
    // 长按候选：抛事件给宿主（键盘视图内弹确认覆盖层，不弹独立窗口——
    // 焦点型弹窗会抢焦点导致 IME 被系统收起）。
    val onCandidateLongPress: ((Int) -> Unit)? = null,
    /** 长按联想词或英文补全词：index 为当前联想栏（rowAssociation）内的下标。 */
    val onAssociationLongPress: ((Int) -> Unit)? = null,
    /** A long press followed by a drag selects a range within the first sentence. */
    val onSentenceSelection: ((Int, Int) -> Unit)? = null,
    val onSentenceSelectionChange: ((Int, Int) -> Unit)? = null,
    val onSentenceSelectionEnd: (() -> Unit)? = null,
    /** 手指开始左右滑打字候选。 */
    val onCandidateStripScrolled: (() -> Unit)? = null,
    /** 打字候选滑到最后几个了。 */
    val onCandidateStripNearEnd: (() -> Unit)? = null,
    val onSaveQuickActions: (() -> Unit)? = null,
    val onEditQuickActions: (() -> Unit)? = null,
    val allowSingleCharacterEdit: Boolean = false,
)

@Composable
fun CandidateBar(
    state: CandidateBarState,
    page: KeyboardPage = KeyboardPage.Main(com.kingzcheung.xime.keyboard.MainType.FULL),
    candidatePageExpanded: Boolean = false,
    strokeFilterLabel: String = "",
    /** 已输入的笔画筛选串（如「一丨」）：直接拼接在顶部拼音栏显示，不再塞进候选栏左上角取消按钮或展开页右下角。 */
    strokePreedit: String = "",
    /** 改局部时左边那个键上的字（「取消」）：不看「显示 ‹ 取消键」开关，总显示（#860），点了走 onCancelInput。 */
    editCancelLabel: String = "",
    toolbarActions: List<ToolbarAction> = emptyList(),
    visuals: CandidateBarVisuals,
    callbacks: CandidateBarCallbacks,
    inlineSuggestions: List<*> = listOf<Any>(),
    @SuppressLint("ModifierParameter") modifier: Modifier = Modifier,
    isFloatingMode: Boolean = false,
    isVoiceSticky: Boolean = false,
    voiceAmplitude: Float = 0f,
    voiceSpectrum: FloatArray = FloatArray(16),
    voiceRecognitionState: RecognitionState = RecognitionState.IDLE,
    voicePluginName: String = "",
    /** 点拼音打开编辑；参数是点在第几个字母后面（算不出来是 null，光标照旧）。 */
    onEditPreedit: ((Int?) -> Unit)? = null,
    showPreeditPreview: Boolean = true,
    showNumberLabels: Boolean = false,
    inlinePreeditEditor: (@Composable () -> Unit)? = null,
    commentsAreGlosses: Boolean = false,
    glidePreviewText: String = "",
    isGlidePreview: Boolean = false,
    directEnglishInput: Boolean = false,
    /** 栏里是中文手写候选（手写板或键盘上手写）：注释是读音，「自动」也显示。 */
    handwritingReadings: Boolean = false,
    /** 统一辅助码入口（12-08）：各布局打拼音时在候选栏右侧显示「辅」，不再占 26/14 键 Shift 或九键「符」。 */
    auxCodeShown: Boolean = false,
    auxCodeOpen: Boolean = false,
    onAuxCode: (() -> Unit)? = null,
    /**
     * 被隐藏在工具栏之外（放在菜单或不使用）且当前开启的独立面板工具，按触发顺序从底到顶排列；
     * 非空时显示在空闲栏最左侧菜单按钮位（多个时叠层显示），点击关闭最顶层工具。
     */
    hiddenActivePanels: List<ToolbarAction> = emptyList(),
) {
    // 自动填充建议（密码框、账号框里密码管理器给的账号）在未开始输入时优先显示，不被 30 秒内复制过的旧剪贴板预览挡住；点「<」收起后仍可看到剪贴板或工具栏。
    // 例外：栏里是刚到或刚复制的验证码时验证码优先（见 verificationCodeFirst）。
    val autofillChips = if (state is CandidateBarState.Idle ||
        (state is CandidateBarState.ClipboardDisplay && !CandidateBarState.verificationCodeFirst(state))) inlineSuggestions
        else emptyList<Any>()
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    val glassEnabled = glass.enabled
    val themeSurface = com.kingzcheung.xime.ui.theme.LocalMaterialPalette.current?.surface
        ?: visuals.preeditBackgroundColor.takeUnless { it == Color.Unspecified || it.alpha == 0f }
        ?: if (visuals.isDarkTheme) Color(0xFF202020) else Color(0xFFF2F2F2)
    val themeKey = com.kingzcheung.xime.ui.theme.LocalKeyboardPalette.current?.key ?: themeSurface
    val shadowRadius = with(LocalDensity.current) { 1.dp.toPx() }
    // 候选栏/工具栏这一条跟按键一样厚：浅色玻璃默认底色 20%、按键 80%，栏里原来只有 20% 底色，
    // 后面是深色应用时整条透出应用的深底，深字只能靠白光晕撑着（GitHub #40/#55，平板 11-01 复现）。
    // 按键比底色厚时给这一条补一层同样的底色，补到按键的厚度；深色玻璃（底色比按键厚）和不透明主题都不变。
    val glassNormalized = glass.normalized()
    val panelOpacity = com.kingzcheung.xime.ui.theme.LocalSharedKeyboardBackdrop.current?.opacity
        ?: glassNormalized.backgroundOpacity
    // 浅色页亲手调过背景不透明度时，工具栏跟着键盘底色走，不再单独补厚（用户反馈 11-03）。
    val stripBoost = if (glassEnabled && !glass.lightPanelCustom) glassStripBoostAlpha(panelOpacity, glassNormalized.keyOpacity) else 0f
    val stripOpacity = frostedCandidateStripOpacity(glass, panelOpacity)
    val stripGlass = if (stripBoost > 0f) glass.copy(backgroundOpacity = stripOpacity) else glass
    val textSurface = remember(stripGlass, themeSurface, themeKey, shadowRadius, visuals.textColor, visuals.selectedTextColor, visuals.accentColor) {
        if (glassEnabled) resolveFrostedTextSurface(themeSurface, visuals.textColor,
            visuals.selectedTextColor, visuals.accentColor, stripGlass, themeKey, shadowRadius) else null
    }
    val protectedVisuals = visuals.withTextSurface(textSurface)
    val configuration = LocalConfiguration.current
    val isLandscape = !isFloatingMode && configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val horizontalPadding = 8.dp
    val context = LocalContext.current

    // Toolbar and keys share the selected keyboard palette, including in previews.
    val iconButtonContainer = protectedVisuals.glassControlBackground ?: androidx.compose.ui.graphics.lerp(
        protectedVisuals.backgroundColor,
        protectedVisuals.accentColor,
        0.15f
    )
    val iconButtonTint = protectedVisuals.textColor
    // 候选栏两端的返回、展开按钮平时垫一层淡底，不画边框（用户 10-20）。从中间工具按钮按下时的底推出来，
    // 只取一半左右的浓度，处在候选栏底和中间按钮之间：玻璃时是同一种键帽玻璃（半透明，跟键帽一致），
    // 非玻璃时是同一种白/灰叠色，所以黑白主题也只是比底色稍亮或稍暗一点，不会冒出一块别的颜色。
    val edgeStrength = LocalEdgeButtonStrength.current
    val designThemeLook = com.kingzcheung.xime.ui.theme.currentThemeLook()
    val edgeButtonFill = if (designThemeLook?.ownsSurfaceMaterial == true && !glassEnabled) Color.Transparent
        else protectedVisuals.glassControlBackground?.let { it.copy(alpha = it.alpha * edgeStrength) }
            ?: if (protectedVisuals.isDarkTheme) Color.White.copy(alpha = 0.25f * edgeStrength)
            else Color(0xFFE0E0E0).copy(alpha = edgeStrength)
    val preferences = remember(context) { SettingsPreferences.getPrefsPublic(context) }
    var showCancelButton by remember(preferences) {
        mutableStateOf(SettingsPreferences.shouldShowCandidateCancelButton(context))
    }
    var associationCancelCross by remember(preferences) {
        mutableStateOf(SettingsPreferences.isAssociationCancelCross(context))
    }
    var swipeExpand by remember(preferences) {
        mutableStateOf(SettingsPreferences.isCandidateSwipeExpand(context))
    }
    var closeOnRight by remember(preferences) {
        mutableStateOf(SettingsPreferences.isCandidateCloseOnRight(context))
    }
    var hidesOnRight by remember(preferences) {
        mutableStateOf(preferences.getBoolean(SettingsPreferences.KEY_CANDIDATE_RIGHT_HIDES, false))
    }
    // 两端按钮按下时的底色。原来「候选栏按钮按压高亮」开着时更深一档；那个开关 11-24 去掉了（关着也亮，他说有没有都一样），
    // 存着的旧值不再读，大家都是原来的默认样子。
    val edgePressedFill = iconButtonContainer
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SettingsPreferences.KEY_SHOW_CANDIDATE_CANCEL_BUTTON || key == null) {
                showCancelButton = SettingsPreferences.shouldShowCandidateCancelButton(context)
            }
            if (key == SettingsPreferences.KEY_ASSOCIATION_CANCEL_CROSS || key == null) {
                associationCancelCross = SettingsPreferences.isAssociationCancelCross(context)
            }
            if (key == SettingsPreferences.KEY_CANDIDATE_SWIPE_EXPAND || key == null) {
                swipeExpand = SettingsPreferences.isCandidateSwipeExpand(context)
            }
            if (key == SettingsPreferences.KEY_CANDIDATE_CLOSE_ON_RIGHT || key == null) {
                closeOnRight = SettingsPreferences.isCandidateCloseOnRight(context)
            }
            if (key == SettingsPreferences.KEY_CANDIDATE_RIGHT_HIDES || key == null) {
                hidesOnRight = preferences.getBoolean(SettingsPreferences.KEY_CANDIDATE_RIGHT_HIDES, false)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // 候选栏两端最多两个按钮（用户 11-03）：左边取消，最右展开候选，位置固定。左边打字和联想都是「<」，
    // 设置「关联想用 ⊗」打开后联想时才是 ⊗（用户 11-03：两种状态图标不一样）；
    // 收起键盘只在空闲（没有候选）时有。手写候选也是纯联想态，但那里的取消是撤销当前字，仍用「<」。
    val closesAssociation = state is CandidateBarState.AssociationOnly &&
        !(page is KeyboardPage.Main && page.type == MainType.HANDWRITING)
    // 两个开关分开管（11-24 用户反馈：关掉取消键后联想就没办法关了）：「显示 ‹ 取消键」管打字时左边的「‹」，
    // 「关联想用 ⊗」管联想时左边的 ⊗——取消键关着、⊗ 开着，联想时左边照样有 ⊗。两个都关时联想左边不放键（和以前一样）；
    // 取消键开着、⊗ 关着时联想左边仍是「‹」（和以前一样）。
    // 展开页正在按笔画筛选（[strokeFilterLabel] 不空）时左边总有「‹」：点它清掉笔画。
    // 删字后的临时候选不吃退格，必须留一个出口。只影响这一排，不改普通候选的偏好。
    val recoveryCross = state is CandidateBarState.AssociationOnly && state.deletionRecovery && !showCancelButton
    val showCompositionCancel = state !is CandidateBarState.Idle && callbacks.onCancelInput != null &&
        (showCancelButton || strokeFilterLabel.isNotEmpty() || editCancelLabel.isNotEmpty() ||
            (closesAssociation && (associationCancelCross || recoveryCross)))
    // 开了「候选滑到头回弹展开」又选了「关闭键位置：右边」（11-22 他）：取消／关联想画成「×」放在右边收起键盘那一格，
    // 左边不放；打字时点它取消、出联想时点它关联想、回到空闲后同一个位置是收起键盘。开关关着时和 1.15.101 一样。
    // 「右边一处关」= 左右滑展开开着且关闭键放右边：右边那一格只用来关，▾/▴ 不放（展开、收回只靠滑）。
    // 其余（「经典」，滑不滑都一样）右边照 1.15.101 放 ▾/▴（11-23 他选：左右滑单独做开关，经典也能滑）。
    val rightCloses = CandidateEdgeRules.rightCloses(swipeExpand, closeOnRight)
    // 「收键盘」（= 1.15.103，11-24 他：还有人要）：右边打字、联想、展开着都是收起键盘，左边「‹」照取消按钮开关，展开靠滑。
    val rightHides = swipeExpand && hidesOnRight && !rightCloses
    // 「经典」不看「显示 ‹ 取消键」「关联想用 ⊗」：那两个开关只管左边（11-23 设置改版，「经典」下不显示它们）。
    val closeAtRight = rightCloses && state !is CandidateBarState.Idle && callbacks.onCancelInput != null
    val cancelAtLeft = showCompositionCancel && !rightCloses
    // 「<」右边那 4dp：开了「候选滑到头回弹展开」、后面是候选行时算拉动区的一部分（11-21 平板上按在空白处拉不动）；
    // 开关关着时和 1.15.101 一样画在拉动区外面。
    val pullLeadingGap = if (swipeExpand && cancelAtLeft && autofillChips.isEmpty()) 4.dp else 0.dp
    // 手写候选的注释是读音，单字也放得下：「自动」在手写里照样显示，只有「隐藏」才不显示
    // （用户 10-31：手机竖屏「自动」把手写读音藏掉了，忘了读音的字正要靠它）。
    val commentsAllowed = rememberCandidateCommentsAllowed().let {
        // 键盘上手写（12-04）认出的字也一样：以前只认手写板，手机竖屏「自动」把键盘上手写的读音藏掉了。
        if (it == CandidateCommentMode.AUTO && (handwritingReadings || page is KeyboardPage.Main && page.type == MainType.HANDWRITING))
            CandidateCommentMode.SHOW else it
    }
    // 终端里编码一律显示在候选栏（见 TerminalEditor）。
    // 超过 22sp 的部分由 ScaledCandidateBar 整条放大，这里写 22sp 那一档（见 candidateBarTextSp）。
    val candidateTextSize = candidateBarTextSp(rememberCandidateTextSize())
    val candidateItemPadding = rememberCandidateItemPadding(candidateTextSize.sp)
    val candidateFontFamily = AppFonts.candidateFontFamily
    val commentFontFamily = AppFonts.commentFontFamily

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val itemPaddingPx = with(density) { 8.dp.toPx() }
    val spacingPx = with(density) { 4.dp.toPx() }

    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val rowPaddingPx = with(density) { 16.dp.toPx() }
    val rightSidePx = with(density) {
        val moreBtn = if (callbacks.onShowMoreCandidates != null) 38.dp.toPx() else 0f
        val clearBtn = if (callbacks.onClearAssociation != null) 38.dp.toPx() else 0f
        val hideBtn = if (callbacks.onHideKeyboard != null) 28.dp.toPx() else 0f
        rowPaddingPx + maxOf(moreBtn, clearBtn) + hideBtn + 8.dp.toPx()
    }

    // 候选行滚动状态：需在 state 分支前声明——ChineseCandidates 的 hasAnyMore
    // 叠加 canScrollForward 判断（见分支内注释）
    val candidateListState = rememberLazyListState()

    val displayCandidates: List<String>
    val displayAssociation: List<String>
    val displayComments: List<String>
    val hasAnyMore: Boolean
    val showInputTextRow: Boolean
    val showLeftIcon: Boolean

    when (val s = state) {
        is CandidateBarState.Idle -> {
            displayCandidates = emptyList()
            displayAssociation = emptyList()
            displayComments = emptyList()
            hasAnyMore = false
            showLeftIcon = true
        }
        is CandidateBarState.ChineseCandidates -> {
            // 候选栏只排放得下的几个，其余可左右滑动查看；展开列表接到候选栏时也全部可滑到（只排可见的几个）。
            displayCandidates = s.candidates
            displayComments = s.comments

            hasAnyMore = CandidateBarState.showsExpand(s)
            showLeftIcon = false
            displayAssociation = s.associationCandidates.take(PredictionManager.MAX_ASSOCIATION_COUNT)
        }
        is CandidateBarState.AssociationOnly -> {
            displayCandidates = emptyList()
            // 展开时和打字候选一样：栏里能放几个放几个，展开页从放不下的那个接着排（用户 11-03：只显示一个「除」）。
            displayAssociation = s.candidates.take(maxOf(PredictionManager.MAX_ASSOCIATION_COUNT, s.highlightIndex + 1))
            hasAnyMore = CandidateBarState.showsExpand(s)
            showLeftIcon = false
            displayComments = s.comments
        }
        is CandidateBarState.EnglishCandidates -> {
            displayCandidates = s.candidates.take(20)
            displayComments = s.comments
            displayAssociation = emptyList()
            hasAnyMore = false
            showLeftIcon = false
        }
        is CandidateBarState.ClipboardDisplay -> {
            displayCandidates = s.candidates.take(20)
            displayComments = emptyList()
            displayAssociation = emptyList()
            hasAnyMore = false
            showLeftIcon = true
        }
        is CandidateBarState.Calculator -> {
            displayCandidates = s.candidates.take(20)
            displayComments = s.comments
            displayAssociation = emptyList()
            hasAnyMore = false
            showLeftIcon = false
        }
    }
    showInputTextRow = when (page) {
        is KeyboardPage.Overlay -> page.route !is OverlayRoute.Clipboard && page.route !is OverlayRoute.Phrases
        else -> true
    }

    // 在候选栏上往左拉开展开页：有更多候选、还没展开、不是滑行预览时才拉得动；展开着往右拉收回（11-21，合并后方向反了改回）。
    // 只在设置「候选滑到头回弹展开」打开时有（11-21 他：默认关，关着时和 1.15.101 一样只有 ▾/▴）。
    val pullExpand = callbacks.onShowMoreCandidates
    // 栏里已经全部露全、后面也没有了：不让拉开一个空的展开页（11-22 平板分体：上屏「你好」后联想只有 6 个，全在栏里，
    // 往左一拉展开页是空的）。露全了几个由候选行报上来（-1 是还没报），换一组候选就重新算。只管开关打开时，▾ 照旧。
    var barShownCandidates by remember(state) { mutableStateOf(-1) }
    var barShownAssociations by remember(state) { mutableStateOf(-1) }
    var associationsAllFit by remember(state) { mutableStateOf(false) }
    val barShowsAll = swipeExpand && when (state) {
        is CandidateBarState.ChineseCandidates -> !state.hasMore && barShownCandidates >= displayCandidates.size &&
            (displayAssociation.isEmpty() || barShownAssociations >= displayAssociation.size)
        is CandidateBarState.AssociationOnly -> associationsAllFit ||
            (barShownAssociations >= 0 && barShownAssociations >= displayAssociation.size)
        else -> false
    }
    val pullExpands = swipeExpand && pullExpand != null && !candidatePageExpanded && hasAnyMore && !barShowsAll && !isGlidePreview
    val pullCollapse = callbacks.onCollapseCandidates?.takeIf { swipeExpand && candidatePageExpanded && !isGlidePreview }
    val associationHighlight = (state as? CandidateBarState.AssociationOnly)?.highlightIndex
        ?.takeIf { it in displayAssociation.indices }
    // 换了一组候选回到最前；「下一项」移动联想高亮时，高亮已完整露出就不滚，移出栏外才滚到刚好露出，
    // 和打字候选同一规矩（用户 10-30：原来每按一下都把高亮滚到最左，像在翻页，看着永远是第一个）。
    // 纯联想态栏里只有联想词，联想序号就是 LazyRow 的序号。
    val associationSpacingPx = with(density) { 4.dp.roundToPx() }
    LaunchedEffect(displayCandidates, displayAssociation, associationHighlight) {
        if (associationHighlight == null) candidateListState.scrollToItem(0)
        else candidateListState.revealItem(associationHighlight, associationSpacingPx)
    }

    // Keep this animation outside the conditional button branches so changing pages
    // does not discard the previous angle and jump directly to the destination.
    val expansionRotation by animateFloatAsState(
        targetValue = if (candidatePageExpanded) CANDIDATE_EXPANSION_ARROW_EXPANDED_DEGREES else 0f,
        animationSpec = tween(200, easing = FastOutSlowInEasing), label = "candidateExpansion",
    )
    val previewPrefs = LocalKeyboardInputPreferences.current
    val chineseCandidates = state as? CandidateBarState.ChineseCandidates
    val existingPreedit = if (previewPrefs.showCodeInCandidateBar) {
        chineseCandidates?.let {
            it.preeditText.ifEmpty { it.inputText }
        }.orEmpty()
    } else {
        chineseCandidates?.let { com.kingzcheung.xime.service.extractTrailingAuxCodeLabel(it.preeditText) }.orEmpty()
    }
    // 滑行预览只看拼音显示在哪：放输入框时候选栏不出；「拼音预览」关着时照 1.16.11 仍显示，不按那个开关藏。
    val visibleGlidePreview = if (com.kingzcheung.xime.service.TerminalEditor.inputTextLocation { previewPrefs.inputTextLocation } ==
        SettingsPreferences.INPUT_TEXT_CANDIDATE_BAR) glidePreviewText else ""
    val preeditText = listOf(existingPreedit, strokePreedit, visibleGlidePreview)
        .filter { it.isNotBlank() }.joinToString(" ")
    // 编码只显示在选中的一处：显示在输入框时不再另浮拼音气泡，但正在输入辅助码/声调（辅 …）或笔画筛选（strokePreedit 不空）时仍在顶部预编辑区显示状态。
    val showPreedit = showPreeditPreview && showInputTextRow && preeditText.isNotEmpty()
    // 分体时工具栏和候选栏也分到中缝两侧；剪贴板预览与自动填充建议仍是整条。
    // 浮窗不受中缝裁剪影响，排进键盘的整行编码也要完整保留（#805）。
    val splitGap = LocalSplitKeyboardGap.current
    val joining = LocalSplitJoinMotion.current?.active
    val splitGapX = splitGap?.gapX()?.takeIf {
        joining?.joined != true && state !is CandidateBarState.ClipboardDisplay && autofillChips.isEmpty()
    }
    val barView = LocalView.current
    val barWindowLoc = remember { IntArray(2) }
    var barRootOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var barMeasured by remember { mutableStateOf(false) }
    // 候选栏连内边距的整宽＝键盘卡片宽：「键盘顶上一行」要和卡片一样宽。
    var barWidthPx by remember { mutableStateOf(0) }
    // 根布局坐标：Shift 拖线和候选位置都用这个坐标系。
    val dragSpace = LocalKeyDragSpace.current
    var barDragOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    DisposableEffect(splitGap) { onDispose { splitGap?.reportBarTop(null) } }

    // 「紧贴候选上方」（11-20 他按微信那张图定的）：拼音是贴在键盘边框正上方的一张同色小签，键盘边框、候选栏、
    // 按键都不动；和原来的气泡一样浮在应用上，但不隔开、不挡太多。转过角度的悬浮键盘改用气泡。
    // 点开编辑时小签收起，由浮在同一处的编辑条接替（KeyboardView 画）。
    val tabRotated = isFloatingRotated(LocalFloatingKeyboardRotation.current)
    val pinyinTabMode = showPreedit && previewPrefs.preeditOnTopLine && inlinePreeditEditor == null && !tabRotated
    val candidateRowHeight = 44.dp
    val cardTopCorner = LocalKeyboardCardTopCorner.current
    // 「整行」（11-23 他：开了以后高度没变、圆角突兀、背景没延伸）：拼音行是键盘自己多出来的一行，排在候选栏上面、
    // 和候选栏同一块底（背景图、玻璃、描边都铺过去，上两角就是键盘卡片的圆角），整块键盘加高这一行，不挡翻译栏、候选和按键。
    // 只有主候选栏有这一行（键盘按 [LocalPreeditStripRow] 留出高度）；高度按真实 dp 算，候选栏放大时要除掉放大倍数。
    val stripRowHeight = LocalPreeditStripRow.current / LocalCandidateBarScale.current
    val stripInRow = stripRowHeight > 0.dp && previewPrefs.preeditStyle == SettingsPreferences.PREEDIT_STYLE_STRIP
    // 中缝从候选行开始，避免居中的短拼音被整段挖掉，点击拼音也不能穿到宿主。
    // 只在这一行有字（拼音、点开的编辑条）时这样；没在打字时这一行是空的，跟着候选栏一起挖开，
    // 不然空闲时一条底色横跨中缝（#848）。行高照留，键盘不跳。
    val stripHoldsText = stripRowHeight > 0.dp && ((stripInRow && pinyinTabMode) || inlinePreeditEditor != null)
    val stripHeightPx = with(LocalDensity.current) { stripRowHeight.roundToPx().toFloat() }
    val gapTopInsetPx = if (stripHoldsText) stripHeightPx else 0f
    SideEffect {
        val liveTop = if (splitGapX != null && barMeasured) {
            barView.liveWindowPosition(barRootOrigin, barWindowLoc).y + gapTopInsetPx
        } else null
        splitGap?.reportBarTop(liveTop)
    }
    // 「拼音显示声调」（11-20）：按高亮候选的读音给拼音标调，只改这里画出来的字，上屏和编辑还是原来的字母。
    val toneData = LocalPreeditToneData.current
    val apostropheSeparator = rememberPreeditApostropheSeparator()
    val toneCandidate = (state as? CandidateBarState.ChineseCandidates)?.let { it.candidates.getOrNull(it.highlightIndex) }
    val toneText: ((String) -> String)? = remember(toneData, toneCandidate) {
        if (toneData == null || toneCandidate.isNullOrEmpty()) null
        else ({ text: String -> com.kingzcheung.xime.rime.PinyinTones.mark(text, toneCandidate, toneData) })
    }
    val themeLook = com.kingzcheung.xime.ui.theme.currentThemeLook()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (state is CandidateBarState.ClipboardDisplay) Modifier.heightIn(min = 44.dp + stripRowHeight)
                else Modifier.height(44.dp + stripRowHeight))
            .onGloballyPositioned {
                barRootOrigin = it.positionInRoot()
                barMeasured = true
                if (barWidthPx != it.size.width) barWidthPx = it.size.width
                barDragOrigin = dragSpace.point(it)
            }
            .shiftDragOverlay({ barDragOrigin }, protectedVisuals.accentColor)
            .clipSplitGapColumn(splitGapX, splitGap, gapTopInsetPx) { barView.liveWindowPosition(barRootOrigin, barWindowLoc) }
            .background(if (glassEnabled) Color.Transparent else protectedVisuals.backgroundColor)
            .then(if (!glassEnabled && themeLook?.toolbarBottomHairline == true && state is CandidateBarState.Idle) {
                val hairlineColor = protectedVisuals.dividerColor
                Modifier.drawBehind {
                    val strokePx = 0.8.dp.toPx()
                    drawLine(
                        color = hairlineColor,
                        start = androidx.compose.ui.geometry.Offset(12.dp.toPx(), size.height - strokePx / 2f),
                        end = androidx.compose.ui.geometry.Offset((size.width - 12.dp.toPx()).coerceAtLeast(12.dp.toPx()), size.height - strokePx / 2f),
                        strokeWidth = strokePx,
                    )
                }
            } else Modifier)
            .then(if (stripBoost > 0f) Modifier.glassStripBoost(stripBoost) else Modifier)
            // Glass rails inherit the keyboard background; only individual controls get a material.
            // 描边的上两角跟键盘卡片同一圆角，否则直角描边在卡片圆角处被切掉（用户 10-31）。
            .then(if (glassEnabled) Modifier else Modifier.visualMaterial(VisualStyles.current, cardTopCorner,
                level = if (state is CandidateBarState.Idle) com.kingzcheung.xime.ui.theme.MaterialLevel.FLOATING
                    else com.kingzcheung.xime.ui.theme.MaterialLevel.BASE, bottomRadius = 0.dp)),
    ) {
    if (stripRowHeight > 0.dp) {
        // 留着的这一行一直在（不是打字时才有），免得每打一个词键盘和应用就上下跳一次；没在打字时是空的一截键盘。
        Box(Modifier.fillMaxWidth().height(stripRowHeight).glassTextHalo(textSurface?.halo).testTag("preedit-strip-row")) {
            if (stripInRow && pinyinTabMode) {
                androidx.compose.runtime.CompositionLocalProvider(LocalPreeditToneText provides toneText) {
                    val (label, corrected) = preeditLineLabel(state, preeditText, protectedVisuals.textColor,
                        protectedVisuals.accentColor, apostropheSeparator)
                    PreeditStripRow(LocalPreeditToneText.current?.let { label.withSameLengthText(it) } ?: label,
                        protectedVisuals.textColor, previewPrefs.preeditAlign, horizontalPadding + 8.dp, onEditPreedit, corrected)
                }
            }
        }
    }
    // 候选栏本身：照旧 44dp，内容在里面竖着居中。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (state is CandidateBarState.ClipboardDisplay) Modifier.heightIn(min = 44.dp)
                else Modifier.height(44.dp))
            .padding(horizontal = horizontalPadding)
            // 玻璃太薄时字和图标垫反色光晕，宿主是黑是白都看得清（用户 10-31 黑色背景截图）。
            .glassTextHalo(textSurface?.halo),
        verticalArrangement = Arrangement.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalPreeditToneText provides toneText) {
            // 气泡：默认；选了小签但悬浮键盘转了角度时也用气泡（「候选栏左侧」11-20 他要求去掉）。
            PreeditBubbleHost(showPreedit && (!previewPrefs.preeditOnTopLine || tabRotated)) { hidden ->
                PreeditPreview(preeditText, protectedVisuals, onEditPreedit,
                    floatingPreeditColor(themeSurface, visuals.preeditBackgroundColor), hidden, previewPrefs.preeditAlign)
            }
            // 整行排进了上面那一行时不再另弹小窗。
            PreeditBubbleHost(pinyinTabMode && !stripInRow) { hidden ->
                // 首选是纠错来的：小签显示纠正后的读音，改动的字母标红。
                val tabColor = preeditTabColor(themeSurface)
                val tabText = readableThemeText(protectedVisuals.textColor, tabColor.copy(alpha = 1f))
                val (tabLabel, corrected) = preeditLineLabel(state, preeditText, tabText,
                    protectedVisuals.accentColor, apostropheSeparator)
                PreeditTab(LocalPreeditToneText.current?.let { tabLabel.withSameLengthText(it) } ?: tabLabel,
                    tabText, tabColor, previewPrefs.preeditStyle, previewPrefs.preeditAlign, horizontalPadding, cardTopCorner,
                    with(LocalDensity.current) { barWidthPx.toDp() }, onEditPreedit, hidden, corrected)
            }
        }

        // 空闲工具栏：菜单、收起与中间各图标同为等宽一格，胶囊同尺寸（分体时扣除中缝）。
        val rowDensity = LocalDensity.current
        var toolbarRowWidth by remember { mutableStateOf(0.dp) }
        val effectiveRowWidth = if (toolbarRowWidth > 0.dp) toolbarRowWidth
            else with(rowDensity) { (barWidthPx - 2 * horizontalPadding.roundToPx()).coerceAtLeast(0).toDp() }
        // 联想态不放收起键盘按钮，最右只有展开按钮（用户 11-02）。
        val idleToolbarCell = if (autofillChips.isEmpty() && effectiveRowWidth > 0.dp) {
            val gap = splitGapX?.let { (l, r) -> with(rowDensity) { (r - l).toDp() } } ?: 0.dp
            // 空闲时左侧菜单／返回总在，固定格＝它加收起按钮。
            val fixed = (if (callbacks.onHideKeyboard != null) 1 else 0) + 1
            // 悬浮小窗里格子随宽度收窄（最窄 36dp），图标都留在面板内，不再横向溢出压住边框。
            maxOf((effectiveRowWidth - 8.dp - gap) / (toolbarActions.size + fixed).coerceAtLeast(1), 36.dp)
        } else null
        // 打字时两端「<」「^」用和空闲工具栏同样宽的格子：宽屏下同样变成胶囊（用户 10-20）。
        val edgeStyle = LocalEdgeButtonStyle.current
        val edgeSlot = if (edgeStyle == EdgeButtonStyle.CIRCLE || effectiveRowWidth <= 0.dp) null else {
            val gap = splitGapX?.let { (l, r) -> with(rowDensity) { (r - l).toDp() } } ?: 0.dp
            val baseSlot = maxOf((effectiveRowWidth - 8.dp - gap) / (toolbarActions.size + 2).coerceAtLeast(1), 36.dp)
            // 手机（含横屏）和平板竖屏都保持正圆；候选栏宽过 940dp 才开始拉长，到 1400dp（平板横屏）
            // 拉到最宽 52dp（用户 10-21：原来手机上就开始拉，太早）。悬浮小窗格子窄时照旧缩小的圆。
            val stretch = ((effectiveRowWidth - EDGE_STRETCH_START) / (EDGE_STRETCH_FULL - EDGE_STRETCH_START)).coerceIn(0f, 1f)
            if (baseSlot < 44.dp) baseSlot else 44.dp + 20.dp * stretch
        }
        // 同心：胶囊圆角 = 键盘卡片圆角 - 胶囊离栏边的距离（上下各 6dp），和卡片四角同心。
        val edgeCorner = if (edgeStyle == EdgeButtonStyle.CONCENTRIC) FloatingKeyboardCardCorner - 6.dp else null
        // 报给自动填充：下次要建议时，胶囊按键盘现在的字色、强调色画，最宽到「<」和收起键之间那块（见 [AutofillSuggestionBar]）。
        val autofillTextArgb = protectedVisuals.textColor.takeIf { it.isSpecified }?.toArgb() ?: 0
        val autofillAccentArgb = protectedVisuals.accentColor.takeIf { it.isSpecified }?.toArgb() ?: 0
        val autofillRoomPx = with(rowDensity) {
            (effectiveRowWidth - (edgeSlot ?: 40.dp) * 2 - AUTOFILL_ROW_PADDING * 2).roundToPx()
        }
        SideEffect {
            com.kingzcheung.xime.service.InlineSuggestionViews.textColorArgb = autofillTextArgb
            com.kingzcheung.xime.service.InlineSuggestionViews.accentColorArgb = autofillAccentArgb
            if (autofillRoomPx > 0) com.kingzcheung.xime.service.InlineSuggestionViews.chipMaxWidthPx = autofillRoomPx
        }

        if (autofillChips.isNotEmpty()) {
            AutofillSuggestionBar(autofillChips, protectedVisuals, callbacks, iconButtonContainer,
                edgeSlot = edgeSlot, edgeCorner = edgeCorner)
            return@Column
        }
        if (state is CandidateBarState.ClipboardDisplay) {
            ClipboardPreviewBar(state.candidates, protectedVisuals, callbacks, iconButtonContainer, state.image,
                extractedCount = state.extractedCount, edgeSlot = edgeSlot, edgeCorner = edgeCorner)
            return@Column
        }
        // 窄键盘两端锚定在候选箭头的中心，中间工具均分余宽。宽键盘的所有工具仍各占完整一格。
        // 两者之间不再在 600dp 一步跳变：收起键从展开键的圆按宽度逐渐拉成等分格胶囊（用户 11-09，#263）。
        val toolbarSlot = when {
            state !is CandidateBarState.Idle || idleToolbarCell == null -> null
            else -> {
                val blend = ((toolbarRowWidth - TOOLBAR_SLOT_BLEND_START) /
                    (TOOLBAR_SLOT_BLEND_FULL - TOOLBAR_SLOT_BLEND_START)).coerceIn(0f, 1f)
                androidx.compose.ui.unit.lerp(edgeSlot ?: 40.dp, idleToolbarCell, blend)
            }
        }
        // 分体两半外侧留白（折叠屏居中在折痕两边、拖过外侧边）时整行让开两边：菜单键、收起键、工具图标和候选都只排在两半上面
        // （12-08 平板验收截图：外侧边调过以后工具栏没缩，最左的菜单键落在留白上）。留白处照旧铺栏底色，和键盘那块一样。
        // 只在有留白时才读栏的位置，平常（含悬浮拖动）不因栏移动重排。
        val splitOuterX = splitGap?.outerX?.takeIf { joining?.joined != true }
        val outerInsets = if (splitOuterX == null) 0f to 0f
            else splitBarOuterInsets(splitOuterX, barView.liveWindowPosition(barRootOrigin, barWindowLoc).x, barWidthPx.toFloat())
        androidx.compose.runtime.CompositionLocalProvider(
            LocalCandidateRowHeight provides candidateRowHeight,
            LocalArrangingToolbar provides ((page as? KeyboardPage.Overlay)?.route == OverlayRoute.ToolbarCustomize),
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (outerInsets.first <= 0f && outerInsets.second <= 0f) Modifier else with(rowDensity) {
                    Modifier.absolutePadding(left = outerInsets.first.toDp(), right = outerInsets.second.toDp())
                })
                // 让开留白之后的宽：空闲工具栏每格、两端「<」「^」的宽都按它算（[idleToolbarCell]、[edgeSlot]）。
                .onSizeChanged { toolbarRowWidth = with(rowDensity) { it.width.toDp() } }
                // 工具栏和候选互换（开始打字、上屏回到空闲）时新内容快速淡入，和键盘换页同一套；
                // 只淡这一行的图标和字，不淡栏底色，候选从第一帧起就能点。
                // 「候选出现动效」默认关（他 12-13 嫌晃）：关着时直接换。
                .then(if (directEnglishInput || !LocalKeyboardInputPreferences.current.candidateMotionEnabled) Modifier
                    else Modifier.cySwapFadeIn(state is CandidateBarState.Idle, slideDp = 8.dp)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (cancelAtLeft && strokeFilterLabel.isNotEmpty()) {
                KeyboardToolbarButton({ callbacks.onCancelInput?.invoke() }, edgePressedFill,
                    slotWidth = null, restingFill = edgeButtonFill, cornerRadius = edgeCorner, continuousPill = true,
                    modifier = Modifier.padding(horizontal = 2.dp)) {
                    Text("$strokeFilterLabel ✕", color = protectedVisuals.textColor, fontSize = 12.sp, lineHeight = 14.sp,
                        maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp))
                }
                Spacer(Modifier.width(4.dp).fillMaxHeight().candidateGapTaps())
            } else if (cancelAtLeft && editCancelLabel.isNotEmpty()) {
                KeyboardToolbarButton({ callbacks.onCancelInput?.invoke() }, edgePressedFill,
                    modifier = Modifier.testTag("sentence-edit-cancel"),
                    slotWidth = edgeSlot, restingFill = edgeButtonFill, cornerRadius = edgeCorner, continuousPill = true) {
                    Text(editCancelLabel, color = protectedVisuals.textColor, fontSize = 13.sp, maxLines = 1)
                }
                Spacer(Modifier.width(4.dp).fillMaxHeight().candidateGapTaps())
            } else if (cancelAtLeft && closesAssociation && (associationCancelCross || recoveryCross)) {
                KeyboardToolbarButton({ callbacks.onCancelInput?.invoke() }, edgePressedFill,
                    modifier = Modifier.testTag("association-cancel-cross"), restingFill = edgeButtonFill,
                    slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true) {
                    Icon(Icons.Outlined.HighlightOff, contentDescription = "关闭联想",
                        tint = protectedVisuals.textColor, modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current))
                }
                // 这 4dp 铺满栏高、自己接点按，免得点在第一个候选左边被这个键放大的触摸范围接走（#274）。
                // 后面是候选行时这 4dp 放进拉动区里（[PullToExpandCandidates] 的 leadingGap），按在空白处也拉得动（11-21）。
                if (pullLeadingGap == 0.dp) Spacer(Modifier.width(4.dp).fillMaxHeight().candidateGapTaps())
            } else if (cancelAtLeft) {
                KeyboardBackButton({ callbacks.onCancelInput?.invoke() }, edgePressedFill, protectedVisuals.textColor,
                    label = if (closesAssociation) "关闭联想" else "取消输入",
                    modifier = if (closesAssociation) Modifier.testTag("association-cancel") else Modifier,
                    restingFill = edgeButtonFill, slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true)
                // 同上：点在「<」和第一个候选之间算点候选，不算取消输入（#274）；后面是候选行时放进拉动区。
                if (pullLeadingGap == 0.dp) Spacer(Modifier.width(4.dp).fillMaxHeight().candidateGapTaps())
            }
            if (showLeftIcon) {
                when (state) {
                    is CandidateBarState.Idle -> {
                        val panelHasToolbarBack = page is KeyboardPage.Overlay &&
                            (page.route is OverlayRoute.Menu || page.route is OverlayRoute.SchemaList || page.route is OverlayRoute.Edit ||
                                page.route is OverlayRoute.Emoji || page.route is OverlayRoute.Clipboard || page.route is OverlayRoute.Phrases)
                        if (hiddenActivePanels.isNotEmpty()) {
                            StackedHiddenPanelLeadingButton(
                                panels = hiddenActivePanels,
                                visuals = protectedVisuals,
                                iconTint = iconButtonTint,
                                voiceAmplitude = voiceAmplitude,
                                voiceState = voiceRecognitionState,
                                slotWidth = toolbarSlot,
                                modifier = Modifier.testTag("toolbar-leading"),
                            )
                        } else if ((page is KeyboardPage.Main && page.type == MainType.HANDWRITING || panelHasToolbarBack) && callbacks.onBack != null) {
                            KeyboardBackButton(callbacks.onBack, iconButtonContainer, protectedVisuals.textColor,
                                modifier = Modifier.testTag("toolbar-leading"), slotWidth = toolbarSlot)
                        } else {
                            val leadingDisc = themeLook?.toolbarLeadingDisc(protectedVisuals.isDarkTheme)
                            KeyboardToolbarButton(
                                { callbacks.onLogoClick?.invoke() },
                                iconButtonContainer,
                                restingFill = Color.Transparent,
                                modifier = Modifier.testTag("toolbar-leading"),
                                slotWidth = toolbarSlot,
                            ) {
                                if (leadingDisc != null) {
                                    // 柔光·鼠尾草参考图左端紧凑超椭圆圆润鹅卵石徽标（与工具栏图标等量级）+ 柔和底影 + 中心纯白圆点
                                    val sizeFactor = LocalCandidateSizeFactor.current
                                    val pebbleCorner = 7.8.dp * sizeFactor
                                    val shadowAlpha = if (protectedVisuals.isDarkTheme) 0.24f else 0.085f
                                    Box(
                                        modifier = Modifier
                                            .size(width = 18.0.dp * sizeFactor, height = 19.0.dp * sizeFactor)
                                            .drawBehind {
                                                val cr = androidx.compose.ui.geometry.CornerRadius(pebbleCorner.toPx())
                                                drawRoundRect(
                                                    color = Color.Black.copy(alpha = shadowAlpha),
                                                    topLeft = androidx.compose.ui.geometry.Offset(0f, (1.35.dp * sizeFactor).toPx()),
                                                    size = size,
                                                    cornerRadius = cr,
                                                )
                                            }
                                            .clip(RoundedCornerShape(pebbleCorner))
                                            .background(leadingDisc),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            Modifier
                                                .size(5.2.dp * sizeFactor)
                                                .drawBehind { drawCircle(Color.White.copy(alpha = 0.96f)) }
                                        )
                                    }
                                } else {
                                    // 图标照旧用 CyIME 标志，只把读屏说明改成它的作用「展开菜单」。
                                    Icon(painterResource(R.drawable.cyime_toolbar_mark), contentDescription = "展开菜单",
                                        tint = iconButtonTint, modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    is CandidateBarState.ClipboardDisplay -> {
                        Row(
                            modifier = Modifier.padding(end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "剪切板",
                                tint = protectedVisuals.accentColor,
                                modifier = Modifier.size(16.dp * LocalCandidateSizeFactor.current)
                            )
                        }
                    }
                    else -> {}
                }
            }

            // 11-21 恢复 1.15.101 的候选行（他：「原来的方案你还强制改了」）：打字候选照旧能左右滑看后面的，联想照旧走下面能滑的那行，
            // 展开靠右边 ▾。往左拉展开只是附加，设置「候选滑到头回弹展开」打开才有：滑到头再往左拉过门槛松手展开（[PullToExpandCandidates]）。
            if (state is CandidateBarState.ChineseCandidates || (isGlidePreview && state is CandidateBarState.AssociationOnly) ||
                (splitGapX != null && state !is CandidateBarState.Idle) ||
                (candidatePageExpanded && state is CandidateBarState.AssociationOnly &&
                    (state.hasMore || strokePreedit.isNotEmpty() || strokeFilterLabel.isNotEmpty()))) {
                val previewAssociations = isGlidePreview && state is CandidateBarState.AssociationOnly
                val stripCallbacks = if (isGlidePreview) callbacks.copy(
                    onVisibleCandidatesChanged = null,
                    onVisibleAssociationsChanged = null,
                    onCandidateSelect = if (previewAssociations) { index -> callbacks.onAssociationSelect?.invoke(index); Unit }
                        else callbacks.onCandidateSelect,
                ) else if (swipeExpand) callbacks.copy(
                    // 记下栏里露全了几个（见 barShowsAll），再照常往上报。
                    onVisibleCandidatesChanged = { shown -> barShownCandidates = shown.size; callbacks.onVisibleCandidatesChanged?.invoke(shown) },
                    onVisibleAssociationsChanged = { shown -> barShownAssociations = shown.size; callbacks.onVisibleAssociationsChanged?.invoke(shown) },
                ) else callbacks
                PullToExpandCandidates(pullExpands, { pullExpand?.invoke() }, protectedVisuals.textColor,
                    Modifier.weight(1f).fillMaxHeight(), onCollapse = pullCollapse, leadingGap = pullLeadingGap) {
                FixedCandidateStrip(
                    candidates = if (previewAssociations) displayAssociation else displayCandidates,
                    associations = if (previewAssociations) emptyList() else displayAssociation,
                    comments = displayComments,
                    visuals = protectedVisuals, callbacks = stripCallbacks,
                    fontSize = candidateTextSize.sp,
                    // 铺满栏高：候选上下的留白、候选之间的空隙点下去也算点最近的候选（#274）。
                    modifier = Modifier.fillMaxSize().candidateGapTaps(),
                    commentMode = commentsAllowed,
                    commentsAreGlosses = commentsAreGlosses && state is CandidateBarState.ChineseCandidates,
                    highlightIndex = (state as? CandidateBarState.ChineseCandidates)?.highlightIndex ?: 0,
                    // 纯联想：高亮跟着「下一项」走，没有高亮时一个都不标（和原来的联想行一样）。
                    associationHighlight = (state as? CandidateBarState.AssociationOnly)?.highlightIndex
                        ?.takeUnless { previewAssociations },
                    showNumberLabels = showNumberLabels,
                    gapWindowX = splitGapX,
                    scrollable = state is CandidateBarState.ChineseCandidates && !isGlidePreview && (swipeExpand || !candidatePageExpanded),
                    // 开了「候选滑到头回弹展开」：栏里只排一屏（11-22 他：「一个屏幕就是一页」）——一开始露出来的候选，
                    // 加上栏尾露半截的那一个；把它露全就到头，再往左拉就展开。不用滑完「每页候选词数」那 20 个（群里：「划到头太费时间」）。
                    // 一屏没排满（平板宽屏）时接上展开列表把这一屏填满，多出来的照样不排，尾巴不会越滑越远。
                    // 也不因为滑了一下收起展开页：展开、收回只靠拉。
                    firstScreenOnly = swipeExpand,
                    onUserScroll = callbacks.onCandidateStripScrolled.takeUnless { swipeExpand },
                    onNearEnd = callbacks.onCandidateStripNearEnd,
                    scrollKey = (state as? CandidateBarState.ChineseCandidates)?.let { it.inputText to it.candidates.firstOrNull() },
                    itemPadding = candidateItemPadding,
                )
                }
            } else if (state !is CandidateBarState.Idle) PullToExpandCandidates(pullExpands, { pullExpand?.invoke() },
                protectedVisuals.textColor, Modifier.weight(1f), leadingGap = pullLeadingGap) { BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showComments = candidateCommentsVisible(maxWidth.value, density.fontScale,
                    candidateTextSize.toFloat(), commentsAllowed)
                val showDividers = candidateDividersShown(4.dp, candidateItemPadding)
                val itemDividerColor = candidateDividerColor(protectedVisuals.textColor)
                // 开了「候选滑到头回弹展开」，上屏后的纯联想也只排一屏（11-22 他）：露全的几个加栏尾露半截的那一个，
                // 露全它就到头，再往左拉就展开。键盘「下一项」在联想里走时照旧全排。
                val capAssociations = swipeExpand && displayCandidates.isEmpty() && associationHighlight == null
                val associationFitting = rememberFirstScreenCount(displayAssociation, capAssociations,
                    constraints.maxWidth, candidateTextSize.sp, candidateFontFamily, candidateItemPadding, 4.dp,
                    numbered = showNumberLabels && state is CandidateBarState.AssociationOnly)
                val associationShown = (associationFitting + 1).coerceAtMost(displayAssociation.size)
                // 联想全都放得下：拉不开（见 barShowsAll）。
                val allFit = capAssociations && displayAssociation.isNotEmpty() && associationFitting >= displayAssociation.size
                SideEffect { associationsAllFit = allFit }
                val rowAssociation = if (associationShown < displayAssociation.size)
                    displayAssociation.subList(0, associationShown) else displayAssociation
                LazyRow(
                    modifier = Modifier.fillMaxWidth().wheelScroll(candidateListState),
                    state = candidateListState,
                    flingBehavior = rememberCandidateFlingBehavior(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    overscrollEffect = null,
                ) {
                    itemsIndexed(displayCandidates, key = { index, _ -> index }) { index, candidate ->
                        CandidateItem(
                            text = candidate,
                            index = index,
                            onClick = { callbacks.onCandidateSelect(index) },
                            onLongClick = if (callbacks.onCandidateLongPress != null) {
                                { callbacks.onCandidateLongPress(index) }
                            } else null,
                            textColor = protectedVisuals.textColor,
                            comment = if (showComments) {
                                when (val s = state) {
                                    is CandidateBarState.ChineseCandidates -> s.comments.getOrElse(index) { "" }
                                    is CandidateBarState.EnglishCandidates -> s.comments.getOrElse(index) { "" }
                                    else -> ""
                                }
                            } else "",
                            isSelected = index == 0,
                            accentColor = protectedVisuals.accentColor,
                            selectedTextColor = protectedVisuals.selectedTextColor,
                            opaqueComment = protectedVisuals.opaqueComments,
                            textShadow = protectedVisuals.textShadow,
                            fontSize = candidateTextSize.sp,
                            candidateFontFamily = candidateFontFamily,
                            commentFontFamily = commentFontFamily,
                            learned = state is CandidateBarState.ChineseCandidates && candidate in LocalLearnedCandidates.current,
                            correction = if (showComments && state is CandidateBarState.ChineseCandidates) LocalCorrectedCandidates.current[candidate].orEmpty() else "",
                            modifier = if (showDividers && index > 0) Modifier.candidateLeadingDivider(itemDividerColor,
                                4.dp, candidateTextSize.sp) else Modifier,
                            horizontalPadding = candidateItemPadding,
                        )
                    }

                    // 仅当左侧存在打字候选时才需要分隔线；纯联想态（无打字候选）下
                    // 该竖线会孤悬列表最左缘，属多余元素。
                    // 注意：分隔线在条件内，联想词 items 必须在条件外——纯联想态
                    // displayCandidates 为空，若一并包进条件会导致联想词整个不渲染。
                    if (displayCandidates.isNotEmpty() && displayAssociation.isNotEmpty()) {
                        item(key = "divider") {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(20.dp)
                                    .background(protectedVisuals.dividerColor.copy(alpha = 0.5f))
                                    .padding(horizontal = 4.dp)
                            )
                        }
                    }

                    itemsIndexed(rowAssociation, key = { index, _ -> "assoc-$index" }) { index, candidate ->
                        val assocState = state as? CandidateBarState.AssociationOnly
                        CandidateItem(
                            text = candidateNumberedText(candidate, index, showNumberLabels && assocState != null),
                            index = -1,
                            onClick = { callbacks.onAssociationSelect?.invoke(index) },
                            onLongClick = callbacks.onAssociationLongPress?.let { action -> { action(index) } },
                            textColor = protectedVisuals.textColor,
                            comment = if (showComments) displayComments.getOrElse(index) { "" } else "",
                            isSelected = assocState?.highlightIndex == index,
                            accentColor = protectedVisuals.accentColor,
                            selectedTextColor = protectedVisuals.selectedTextColor,
                            opaqueComment = protectedVisuals.opaqueComments,
                            textShadow = protectedVisuals.textShadow,
                            fontSize = candidateTextSize.sp,
                            candidateFontFamily = candidateFontFamily,
                            commentFontFamily = commentFontFamily,
                            modifier = Modifier.testTag("bar-association:$index").then(
                                if (showDividers && index > 0) Modifier.candidateLeadingDivider(itemDividerColor,
                                    4.dp, candidateTextSize.sp) else Modifier),
                            horizontalPadding = candidateItemPadding,
                        )
                    }
                }
            } }

            if (state !is CandidateBarState.Idle) Spacer(modifier = Modifier.width(8.dp))

            when {
                state is CandidateBarState.Idle -> {
                    // 有自动填充建议时上面已经换成 [AutofillSuggestionBar]，这里只有工具栏。
                    // 左右两栏切换为单栏时槽位数会变。随中缝淡出，整行就位后再显现。
                    val joinFade = if (joining == null) Modifier else {
                        val reveal = animateFloatAsState(if (joining.joined) 1f else 0f,
                            animationSpec = tween(90), label = "joinedToolbar")
                        Modifier.graphicsLayer {
                            alpha = if (joining.joined) reveal.value else 1f - joining.travel * joining.travel
                        }
                    }
                    if (splitGapX != null) {
                        // 分体：图标按两侧宽度比例分到中缝左右，各自整格可点。
                        val editor = LocalInlineQuickActionEditor.current
                        SplitGapRow(splitGapX, Modifier.weight(1f).fillMaxHeight().then(joinFade).onGloballyPositioned {
                            editor?.toolbarArea = it.boundsInRoot()
                        }, left = { leftWidth, rightWidth ->
                            ToolbarHalf(toolbarActions, protectedVisuals, iconButtonTint, voiceAmplitude, voiceRecognitionState,
                                callbacks.onReorderToolbar, leftWidth, rightWidth, rightSide = false)
                        }, right = { leftWidth, rightWidth ->
                            ToolbarHalf(toolbarActions, protectedVisuals, iconButtonTint, voiceAmplitude, voiceRecognitionState,
                                callbacks.onReorderToolbar, leftWidth, rightWidth, rightSide = true)
                        })
                    } else {
                        val editor = LocalInlineQuickActionEditor.current
                        ReorderableToolbar(toolbarActions, protectedVisuals.accentColor, callbacks.onReorderToolbar,
                            modifier = Modifier.weight(1f).then(joinFade).onGloballyPositioned {
                                editor?.toolbarArea = it.boundsInRoot()
                            }) { action ->
                            ToolbarActionButton(action, protectedVisuals, iconButtonTint, voiceAmplitude, voiceRecognitionState,
                                modifier = Modifier.fillMaxWidth())
                        }
                    }

                    val editor = LocalInlineQuickActionEditor.current
                    if (editor?.active == true && callbacks.onSaveQuickActions != null) {
                        val iconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
                        Spacer(modifier = Modifier.width(4.dp))
                        KeyboardToolbarButton(callbacks.onSaveQuickActions, iconButtonContainer,
                            modifier = Modifier.testTag("toolbar-save").onGloballyPositioned {
                                editor.saveBounds = it.boundsInRoot()
                            }, slotWidth = toolbarSlot) {
                            Icon(com.kingzcheung.xime.ui.theme.ThemeIcons.check(iconStyle) ?: Icons.Default.Check,
                                contentDescription = "保存排列", tint = protectedVisuals.textColor,
                                modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current))
                        }
                    } else if (page is KeyboardPage.Overlay && page.route is OverlayRoute.Menu &&
                        callbacks.onEditQuickActions != null) {
                        val iconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
                        Spacer(modifier = Modifier.width(4.dp))
                        KeyboardToolbarButton(callbacks.onEditQuickActions, iconButtonContainer,
                            modifier = Modifier.testTag("toolbar-edit"), slotWidth = toolbarSlot) {
                            Icon(com.kingzcheung.xime.ui.theme.ThemeIcons.railEdit(iconStyle) ?: Icons.Default.Edit,
                                contentDescription = "编辑排列", tint = protectedVisuals.textColor,
                                modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current))
                        }
                    } else if (callbacks.onHideKeyboard != null) {
                        Spacer(modifier = Modifier.width(4.dp))
                        HideKeyboardButton(callbacks.onHideKeyboard, iconButtonContainer, isVoiceSticky,
                            protectedVisuals.textColor, toolbarSlot)
                    }
                }
                !candidatePageExpanded && displayAssociation.isNotEmpty() && callbacks.onClearAssociation != null && callbacks.onCancelInput == null -> {
                    val clearInteractionSource = remember { MutableInteractionSource() }
                    val isClearPressed by clearInteractionSource.collectIsPressedAsState()

                    Spacer(modifier = Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(28.dp)
                            .background(protectedVisuals.dividerColor).padding(end = 1.dp)
                    )
                    Box(
                        modifier = Modifier
                            .width(30.dp)
                            .height(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isClearPressed) (if (protectedVisuals.isDarkTheme) Color.White.copy(alpha = 0.15f) else Color.Black.copy(
                                    alpha = 0.1f
                                ))
                                else Color.Transparent
                            )
                            .clickable(
                                interactionSource = clearInteractionSource,
                                indication = null,
                                onClick = { callbacks.onClearAssociation() }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "清空",
                            color = if (isClearPressed) protectedVisuals.textColor.copy(alpha = 0.6f) else protectedVisuals.textColor,
                            fontSize = 11.sp
                        )
                    }
                }
            }
            // 打字时候选栏只放候选：亮着的开关（悬浮、繁体、全角等）只在空闲工具栏里显示，
            // 不再挤到候选右边（11-03：悬浮键盘里一直多一个蓝色悬浮按钮，候选只剩一个）。
            // 右边 ▾ 展开、▴ 收回，同 1.15.101（11-21 恢复）。
            // 「右边一处关」（11-22 他定）：右边那一格先是 ×，关掉候选或联想后同一格是收起键盘，不放 ▾/▴，展开、收回只靠滑。
            // 「经典」开了左右滑也照旧放 ▾/▴，滑只是多一种展开办法（11-23）。别的宿主（没有「<」时）右边放「清空」，这时不再放收起。
            val rightClearShown = !candidatePageExpanded && displayAssociation.isNotEmpty() &&
                callbacks.onClearAssociation != null && callbacks.onCancelInput == null
            if (auxCodeShown && onAuxCode != null && state !is CandidateBarState.Idle) {
                AuxCodeBarChip(
                    opened = auxCodeOpen,
                    onClick = onAuxCode,
                    accentColor = protectedVisuals.accentColor,
                    textColor = protectedVisuals.textColor,
                    restingFill = edgeButtonFill,
                    pressedFill = edgePressedFill,
                    slotWidth = edgeSlot,
                    cornerRadius = edgeCorner,
                )
            }
            if (rightCloses || rightHides) {
                val iconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
                if (closeAtRight) {
                    // 和下面收起键盘、空闲时的收起键同一格：同一个位置先关候选／联想，再点就收起键盘。
                    KeyboardToolbarButton({ callbacks.onCancelInput?.invoke() }, edgePressedFill,
                        modifier = Modifier.testTag("candidate-close-right"), restingFill = edgeButtonFill,
                        slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true) {
                        Icon(com.kingzcheung.xime.ui.theme.ThemeIcons.close(iconStyle) ?: Icons.Default.Close,
                            contentDescription = if (closesAssociation) "关闭联想" else "取消输入",
                            tint = protectedVisuals.textColor, modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current))
                    }
                } else if (state !is CandidateBarState.Idle && !rightClearShown && callbacks.onHideKeyboard != null) {
                    KeyboardToolbarButton(callbacks.onHideKeyboard, edgePressedFill,
                        modifier = Modifier.testTag("candidate-hide"), restingFill = edgeButtonFill,
                        slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true) {
                        val hideIcon = com.kingzcheung.xime.ui.theme.ThemeIcons.hideKeyboard(isVoiceSticky, iconStyle)
                            ?: if (isVoiceSticky) Icons.Default.KeyboardDoubleArrowDown else Icons.Default.KeyboardArrowDown
                        val hideSize = (if (iconStyle != null) 22.dp else 24.dp) * LocalCandidateSizeFactor.current
                        Icon(hideIcon,
                            contentDescription = if (isVoiceSticky) "收起成悬浮条" else "收起键盘",
                            tint = protectedVisuals.textColor, modifier = Modifier.size(hideSize))
                    }
                }
            } else if (state !is CandidateBarState.Idle && (candidatePageExpanded || hasAnyMore || isGlidePreview)) {
                val action = if (candidatePageExpanded) callbacks.onBack else callbacks.onShowMoreCandidates
                action?.let {
                    if (isGlidePreview && !candidatePageExpanded && !hasAnyMore) {
                        Spacer(Modifier.width(edgeSlot ?: 40.dp))
                    } else {
                        CandidateExpansionButton(it, edgePressedFill, protectedVisuals.accentColor,
                            expanded = candidatePageExpanded, rotation = expansionRotation, restingFill = edgeButtonFill,
                            slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true)
                    }
                }
            }
        }
        }
    }
    }
}

@Composable
private fun AuxCodeBarChip(
    opened: Boolean,
    onClick: () -> Unit,
    accentColor: Color,
    textColor: Color,
    restingFill: Color,
    pressedFill: Color,
    slotWidth: androidx.compose.ui.unit.Dp?,
    cornerRadius: androidx.compose.ui.unit.Dp?,
) {
    val scale = LocalCandidateSizeFactor.current
    KeyboardToolbarButton(
        onClick = onClick,
        background = pressedFill,
        modifier = Modifier
            .testTag(if (opened) "candidate-aux-code-open" else "candidate-aux-code")
            .semantics {
                role = Role.Button
                contentDescription = if (opened) "收起辅助码" else "辅助码"
            },
        restingFill = if (opened) accentColor.copy(alpha = 0.22f) else restingFill,
        slotWidth = slotWidth,
        cornerRadius = cornerRadius,
        continuousPill = true,
    ) {
        Text(
            text = "辅",
            color = if (opened) accentColor else textColor,
            fontSize = (14f * scale).sp,
            fontWeight = if (opened) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 收起键盘；语音听写中收起成底部悬浮条，语音继续。 */
@Composable
private fun HideKeyboardButton(
    onHide: () -> Unit,
    background: Color,
    isVoiceSticky: Boolean,
    tint: Color,
    slotWidth: androidx.compose.ui.unit.Dp?,
) {
    val iconStyle = com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
    val hideIcon = com.kingzcheung.xime.ui.theme.ThemeIcons.hideKeyboard(isVoiceSticky, iconStyle)
        ?: if (isVoiceSticky) Icons.Default.KeyboardDoubleArrowDown else Icons.Default.KeyboardArrowDown
    val hideSize = (if (iconStyle != null) 22.dp else 24.dp) * LocalCandidateSizeFactor.current
    KeyboardToolbarButton(onHide, background, modifier = Modifier.testTag("toolbar-hide"), slotWidth = slotWidth) {
        Icon(hideIcon,
            contentDescription = if (isVoiceSticky) "收起成悬浮条" else "收起键盘",
            tint = tint, modifier = Modifier.size(hideSize))
    }
}

/**
 * 工具栏一格里的胶囊：随格宽向两边拉长（参照 Gboard 大屏），窄格退为圆。
 * 中间按钮的按下/开启底色、菜单与收起按钮的底色、拖动排序的外框共用这一尺寸。
 */
internal fun toolbarPillSize(slot: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.DpSize {
    // 高 32dp，在 44dp 的栏里上下各留 6dp；窄格（悬浮小窗）缩成圆，左右至少留 4dp，不压面板边框。
    val width = (slot - 12.dp).coerceIn(28.dp, 112.dp)
    return if (width > 40.dp) androidx.compose.ui.unit.DpSize(width, 32.dp)
        else androidx.compose.ui.unit.DpSize(minOf(width, 32.dp), minOf(width, 32.dp))
}

@Composable
internal fun ToolbarActionButton(
    action: ToolbarAction, visuals: CandidateBarVisuals, tint: Color,
    amplitude: Float, voiceState: RecognitionState,
    source: MutableInteractionSource = remember { MutableInteractionSource() },
    modifier: Modifier = Modifier,
) {
    val inlineEditor = LocalInlineQuickActionEditor.current
    if (action.item is com.kingzcheung.xime.keyboard.ToolbarButtonItem.Blank) {
        ToolbarBlankSlot(action.item.id, tint, modifier)
        return
    }
    val voiceActive = action.active && action.item.id == "voice"
    // 外圈（胶囊底色）固定，内圈只跟随实时音量；峰值按分贝映射，正常说话也能明显撑开。
    val voiceLevel by animateFloatAsState(
        if (voiceActive && voiceState == RecognitionState.LISTENING) microphoneLevel(amplitude) else 0f,
        animationSpec = tween(100), label = "microphoneLevel")
    val pressed by source.collectIsPressedAsState()
    // Hover/focus events must not cancel a release fade and leave a permanent glow.
    val pressAlpha by animateFloatAsState(if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) 0 else 300), label = "toolbar-press")
    // The disc appears only while pressed or on (no resting disc, glass or not). Under glass
    // the active tool is filled solidly with an inverted glyph; voice keeps its pulsing glow.
    val glassActiveFill = visuals.glassControlBackground?.takeIf { action.active && !voiceActive }?.let { fill ->
        val surface = fill.copy(alpha = 1f)
        if (textContrast(visuals.accentColor, surface) >= 3f) visuals.accentColor.copy(alpha = 1f) else tint.copy(alpha = 1f)
    }
    // 离线语音模型已在内存、按下就能说：麦克风由空心换成同轮廓实心，颜色保持主题原色（用户 12-18，见 VoiceReadyMark）。
    val voiceReady = action.item.id == com.kingzcheung.xime.keyboard.ToolbarButton.VOICE.id &&
        !action.active && voiceModelReady()
    val iconTint = when {
        glassActiveFill != null -> if (glassActiveFill.luminance() > 0.5f) Color.Black else Color.White
        action.active -> visuals.accentColor
        else -> tint
    }
    // 大屏参照 Gboard：整格都可点，按下/开启的底色是随格宽向两边拉长的胶囊；窄格仍是圆形。
    val listening = voiceActive && voiceState == RecognitionState.LISTENING
    // 液态玻璃：胶囊露出来时（开启常亮，按下随底色淡出）加按键同款细亮边；听写音量光圈不加。
    val liquidEdge = com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn() && !listening
    val pressMenu = action.pressMenu
    val pressMenuState = remember { ToolbarPressMenuState() }
    val pressMenuScope = rememberCoroutineScope()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val currentPressMenu by rememberUpdatedState(pressMenu)
    val currentClick by rememberUpdatedState(action.onClick)
    BoxWithConstraints(
        modifier.widthIn(min = 36.dp).height(40.dp).inlineQuickActionTarget(action.item.id)
            .graphicsLayer { alpha = if (inlineEditor?.dragging == action.item.id) 0f else 1f }
            // 音量光圈画在不裁切的外层：始终正圆、比图标大，宽格也不会被拉成胶囊。
            .then(if (listening) Modifier.microphoneLevelHalo({ voiceLevel }, visuals.accentColor) else Modifier)
            .semantics {
                selected = action.active
                if (voiceActive) stateDescription = if (voiceState == RecognitionState.PROCESSING) "正在转录" else "正在聆听，点击结束"
                else if (voiceReady) stateDescription = VOICE_READY_DESCRIPTION
            }
            .then(if (inlineEditor?.active == true || LocalArrangingToolbar.current) Modifier else if (pressMenu != null) Modifier
                // 读屏照样能点（clickable 那条路自带，这里补上）。
                .semantics { onClick { currentClick(); true } }
                .toolbarPressMenu({ currentPressMenu }, pressMenuState, source, pressMenuScope,
                onLongPress = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) },
                onClick = { currentClick() },
                handOffAfterMillis = TOOLBAR_REORDER_HOLD_MS - TOOLBAR_MENU_HAND_OFF_MARGIN_MS)
            else Modifier.clickable(interactionSource = source, indication = null, onClick = action.onClick)),
        contentAlignment = Alignment.Center,
    ) {
    if (pressMenu != null) ToolbarPressMenuPopup(pressMenuState)
    Box(
        Modifier.inlineQuickActionMotion(action.item.id).testTag("toolbar-visual:${action.item.id}")
            .size(if (listening) androidx.compose.ui.unit.DpSize(36.dp, 36.dp) else toolbarPillSize(maxWidth))
            .clip(CircleShape)
            .background(if (listening) Color.Transparent else glassActiveFill ?: visuals.glassControlBackground?.let { fill ->
                if (action.active) androidx.compose.ui.graphics.lerp(fill, visuals.accentColor, 0.18f).copy(alpha = fill.alpha)
                else fill.copy(alpha = fill.alpha * pressAlpha)
            } ?: if (action.active) visuals.accentColor.copy(alpha = 0.28f)
                else if (visuals.isDarkTheme) Color.White.copy(alpha = 0.25f * pressAlpha)
                else Color(0xFFE0E0E0).copy(alpha = pressAlpha))
            .then(if (liquidEdge) Modifier.liquidGlassEdge(CAPSULE_RADIUS) { if (action.active) 1f else pressAlpha }
                else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (voiceActive && voiceState == RecognitionState.PROCESSING) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(36.dp), color = visuals.accentColor, strokeWidth = 2.dp)
        }
        ToolbarButtonIcon(action.item, tint = iconTint, active = action.active, voiceReady = voiceReady,
            modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current)
                .then(if (voiceReady) Modifier.testTag("voice-ready-mark") else Modifier))
    }
    }
}

/**
 * 空闲工具栏最左侧的「隐藏独立面板开启态」按钮：
 * - 单个开启时直接以高亮激活态显示该工具图标，点击即关闭；
 * - 多个同时开启时按触发顺序先后叠层显示（最早在最底、最新在最顶），点击关闭最顶层工具后露出下一层。
 */
@Composable
internal fun StackedHiddenPanelLeadingButton(
    panels: List<ToolbarAction>,
    visuals: CandidateBarVisuals,
    iconTint: Color,
    voiceAmplitude: Float,
    voiceState: RecognitionState,
    slotWidth: androidx.compose.ui.unit.Dp?,
    modifier: Modifier = Modifier,
) {
    val top = panels.lastOrNull() ?: return
    val visibleLayers = panels.takeLast(3)
    val stackDepth = visibleLayers.lastIndex
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val pressAlpha by animateFloatAsState(
        if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) 0 else 300),
        label = "hidden-panel-leading-press",
    )
    val voiceActive = top.item.id == com.kingzcheung.xime.keyboard.ToolbarButton.VOICE.id
    val voiceLevel by animateFloatAsState(
        if (voiceActive && voiceState == RecognitionState.LISTENING) microphoneLevel(voiceAmplitude) else 0f,
        animationSpec = tween(100),
        label = "hidden-panel-mic-level",
    )
    val listening = voiceActive && voiceState == RecognitionState.LISTENING
    val pillSize = if (listening) androidx.compose.ui.unit.DpSize(36.dp, 36.dp)
        else slotWidth?.let(::toolbarPillSize) ?: androidx.compose.ui.unit.DpSize(32.dp, 32.dp)
    val glassActiveFill = visuals.glassControlBackground?.takeIf { !voiceActive }?.let { fill ->
        val surface = fill.copy(alpha = 1f)
        if (textContrast(visuals.accentColor, surface) >= 3f) visuals.accentColor.copy(alpha = 1f) else iconTint.copy(alpha = 1f)
    }
    val topIconTint = when {
        glassActiveFill != null -> if (glassActiveFill.luminance() > 0.5f) Color.Black else Color.White
        else -> visuals.accentColor
    }
    val topBaseFill = when {
        listening -> Color.Transparent
        glassActiveFill != null -> glassActiveFill
        visuals.glassControlBackground != null -> androidx.compose.ui.graphics.lerp(
            visuals.glassControlBackground, visuals.accentColor, 0.18f
        ).copy(alpha = visuals.glassControlBackground.alpha)
        else -> visuals.accentColor.copy(alpha = 0.28f)
    }
    // 多层叠放时顶层卡片用不透明混色底，彻底遮住下层卡片，避免上下图标重叠发花。
    val stackBackdrop = if (visuals.isDarkTheme) Color(0xFF23242C) else Color(0xFFF3F4F8)
    val effectiveTopBaseFill = if (stackDepth > 0 && !listening && topBaseFill.alpha < 0.99f) {
        topBaseFill.compositeOver(stackBackdrop)
    } else {
        topBaseFill
    }
    val topFill = if (listening || pressAlpha <= 0f) effectiveTopBaseFill else {
        val overlay = if (visuals.isDarkTheme) Color.White.copy(alpha = 0.12f * pressAlpha)
            else Color.Black.copy(alpha = 0.08f * pressAlpha)
        overlay.compositeOver(effectiveTopBaseFill)
    }
    val liquidEdge = com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn() && !listening
    val label = top.item.stateLabel(true)
    val closeDesc = if (panels.size > 1) "关闭${label}（共${panels.size}个已开工具）" else "关闭$label"
    val containerModifier = if (slotWidth != null) modifier.width(slotWidth).height(40.dp)
        else modifier.size(40.dp)
    Box(
        containerModifier
            .then(if (listening) Modifier.microphoneLevelHalo({ voiceLevel }, visuals.accentColor) else Modifier)
            .semantics {
                selected = true
                contentDescription = closeDesc
                if (voiceActive) stateDescription = if (voiceState == RecognitionState.PROCESSING) "正在转录" else "正在聆听，点击结束"
            }
            .clickable(interactionSource = source, indication = null, onClick = top.onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.testTag("toolbar-leading-hidden:${top.item.id}"))
        val centerShiftX = (stackDepth * 1.5f).dp
        val centerShiftY = (-stackDepth * 0.75f).dp
        visibleLayers.forEachIndexed { index, layerAction ->
            val depth = stackDepth - index
            val offsetX = centerShiftX - (depth * 3.5f).dp
            val offsetY = centerShiftY + (depth * 1.5f).dp
            if (depth > 0) {
                val layerScale = (1f - depth * 0.05f).coerceAtLeast(0.86f)
                val layerFill = visuals.accentColor.copy(alpha = (0.18f - depth * 0.04f).coerceAtLeast(0.09f))
                    .compositeOver(stackBackdrop)
                val layerBorder = visuals.accentColor.copy(alpha = (0.50f - depth * 0.12f).coerceAtLeast(0.24f))
                Box(
                    Modifier
                        .offset(x = offsetX, y = offsetY)
                        .size(pillSize.width * layerScale, pillSize.height * layerScale)
                        .clip(CircleShape)
                        .background(layerFill)
                        .border(0.85.dp, layerBorder, CircleShape)
                        .testTag("toolbar-leading-stack-layer:${layerAction.item.id}"),
                )
            } else {
                Box(
                    Modifier
                        .offset(x = offsetX, y = offsetY)
                        .size(pillSize)
                        .clip(CircleShape)
                        .background(topFill)
                        .then(
                            if (stackDepth > 0 && !listening) Modifier.border(1.dp, visuals.accentColor.copy(alpha = 0.65f), CircleShape)
                            else if (liquidEdge) Modifier.liquidGlassEdge(CAPSULE_RADIUS) { 1f }
                            else Modifier
                        )
                        .testTag("toolbar-leading-stack:${panels.size}"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (voiceActive && voiceState == RecognitionState.PROCESSING) {
                        androidx.compose.material3.CircularProgressIndicator(
                            Modifier.size(36.dp),
                            color = visuals.accentColor,
                            strokeWidth = 2.dp,
                        )
                    }
                    ToolbarButtonIcon(
                        top.item,
                        tint = topIconTint,
                        active = true,
                        modifier = Modifier.size(22.dp * LocalCandidateSizeFactor.current),
                    )
                }
            }
        }
    }
}

/**
 * 工具栏上的空位：和按钮占一样宽的一格，平时什么都不画、不能点、读屏跳过；
 * 在菜单里直接编辑时画出虚线框，才拖得动（拖动、排位和按钮走同一套）。
 */
@Composable
private fun ToolbarBlankSlot(id: String, tint: Color, modifier: Modifier) {
    val inlineEditor = LocalInlineQuickActionEditor.current
    Box(modifier.widthIn(min = 36.dp).height(40.dp).inlineQuickActionTarget(id)
        .graphicsLayer { alpha = if (inlineEditor?.dragging == id) 0f else 1f }
        .clearAndSetSemantics { }.testTag("toolbar-blank:$id"),
        contentAlignment = Alignment.Center) {
        if (inlineEditor?.active == true || LocalArrangingToolbar.current) {
            BlankSlotIcon(tint.copy(alpha = .7f), Modifier.inlineQuickActionMotion(id).size(28.dp))
        }
    }
}

/** 胶囊的圆角：比任何胶囊的半高都大，细亮边按半高画成全圆头。 */
private val CAPSULE_RADIUS = 999.dp

/** 麦克风峰值（0~1 线性）转成 0~1 的显示音量：-50 dB 以下当静音，-15 dB 以上算满，小声说话也能明显撑开。 */
internal fun microphoneLevel(peak: Float): Float {
    if (peak <= 0f) return 0f
    val db = 20f * kotlin.math.log10(peak.coerceAtMost(1f))
    return ((db + 50f) / 35f).coerceIn(0f, 1f)
}

/**
 * 麦克风音量光圈：以控件中心画正圆，静音 30dp（比 22dp 图标大一圈），满音量 42dp。
 * 展开键盘的工具栏和收起后的悬浮条共用，外观一致。
 */
internal fun Modifier.microphoneLevelHalo(level: () -> Float, color: Color): Modifier = drawBehind {
    val value = level()
    drawCircle(color.copy(alpha = 0.30f + 0.30f * value), radius = (30.dp.toPx() + 12.dp.toPx() * value) / 2f)
}

@Composable
private fun ClipboardPreviewBar(
    candidates: List<String>,
    visuals: CandidateBarVisuals,
    callbacks: CandidateBarCallbacks,
    iconButtonContainer: Color,
    image: com.kingzcheung.xime.clipboard.ClipboardImage? = null,
    /** [candidates] 开头这几项是提取出来的链接、长数字：单独放在前面的短胶囊，后面的长胶囊放原文（用户 11-08）。 */
    extractedCount: Int = 0,
    edgeSlot: androidx.compose.ui.unit.Dp? = null,
    edgeCorner: androidx.compose.ui.unit.Dp? = null,
) {
    val previews = remember(candidates) { candidates.map { it.replace(Regex("[\\r\\n]+"), " ") } }
    // 有图片时照旧只有图片那一个胶囊。
    val splitAt = if (image != null) 0 else extractedCount.coerceIn(0, previews.size)
    val extracted = previews.subList(0, splitAt)
    val originals = previews.subList(splitAt, previews.size)
    val textMeasurer = rememberTextMeasurer()
    val textStyle = LocalTextStyle.current.merge(
        TextStyle(
            fontSize = 15.sp,
            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        )
    )
    val density = LocalDensity.current
    val tallestPreviewPx = previews.maxOfOrNull {
        textMeasurer.measure(it.take(80), style = textStyle, maxLines = 1, softWrap = false).size.height
    } ?: 0
    // 胶囊与工具栏其他胶囊同高（32dp，在 44dp 栏里上下各留 6dp 外边距），避免大屏缩小时贴边、气泡内部上下过空。
    val verticalTextPadding = with(density) {
        ((CLIPBOARD_CAPSULE_HEIGHT - tallestPreviewPx.toDp()) / 2).coerceIn(2.dp, 4.dp)
    }
    val capsuleColor = visuals.preeditBackgroundColor.takeIf { it != Color.Unspecified }
        ?: MaterialTheme.colorScheme.surfaceContainer
    val liquidEdge = com.kingzcheung.xime.ui.theme.LiquidGlass.surfacesOn()
    val capsuleModifier = Modifier.heightIn(min = CLIPBOARD_CAPSULE_HEIGHT)
        .clip(CircleShape)
        .background(capsuleColor)
        // 液态玻璃：强调色描边换成按键同款细亮边。
        .then(if (liquidEdge) Modifier.liquidGlassEdge(CAPSULE_RADIUS)
            else Modifier.border(1.dp, visuals.accentColor.copy(alpha = 0.45f), CircleShape))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        KeyboardBackButton({ callbacks.onDismissClipboardPreview?.invoke() },
            iconButtonContainer, visuals.textColor, label = "返回工具栏",
            slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true)
        BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
            val itemGapPx = with(density) { 16.dp.roundToPx() }
            /** 一串预览排成一行要多宽；超过 [limitPx] 或有很长的一项就按 [limitPx] 算（反正要横滑）。 */
            fun rowTextWidth(items: List<String>, limitPx: Int): Int {
                var width = 0
                for ((index, preview) in items.withIndex()) {
                    if (width >= limitPx || preview.length > 80) return limitPx
                    val itemWidth = textMeasurer.measure(preview, style = textStyle,
                        maxLines = 1, softWrap = false).size.width
                    width = (width + itemWidth + if (index == 0) 0 else itemGapPx).coerceAtMost(limitPx)
                }
                return width
            }
            // Reserve space for both icons and the scroll area's padding. Short previews
            // size the capsule to their text; long previews keep the full scroll viewport.
            val chromeWidth = 82.dp
            val extractedChrome = 24.dp
            val availablePx = with(density) { maxWidth.roundToPx() }
            val capsuleGapPx = if (extracted.isEmpty()) 0 else with(density) { CLIPBOARD_CAPSULE_GAP.roundToPx() }
            val chromePx = with(density) { chromeWidth.roundToPx() }
            val extractedChromePx = with(density) { extractedChrome.roundToPx() }
            val originalWantPx = chromePx + if (image != null) with(density) { 64.dp.roundToPx() }
                .coerceAtMost((availablePx - chromePx).coerceAtLeast(0)) else rowTextWidth(originals, availablePx)
            val extractedWantPx = if (extracted.isEmpty()) 0 else extractedChromePx + rowTextWidth(extracted, availablePx)
            val (extractedWidthPx, originalWidthPx) = clipboardCapsuleWidths(availablePx, capsuleGapPx, extractedWantPx, originalWantPx)
            Row(horizontalArrangement = Arrangement.spacedBy(CLIPBOARD_CAPSULE_GAP), verticalAlignment = Alignment.CenterVertically) {
                if (extracted.isNotEmpty()) {
                    // 前面的短胶囊：提取出来的链接、长数字，太长同样可以左右拖着看。
                    LazyRow(capsuleModifier.width(with(density) { extractedWidthPx.toDp() })
                        .testTag("clipboard-extracted-pill").padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, overscrollEffect = null) {
                        itemsIndexed(extracted) { index, preview ->
                            Text(preview, color = visuals.accentColor, style = textStyle, maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("clipboard-preview-text:$index")
                                    .clickable { callbacks.onCandidateSelect(index) }
                                    .padding(vertical = verticalTextPadding, horizontal = if (index == 0) 0.dp else 8.dp))
                        }
                    }
                }
                Row(
                    capsuleModifier.width(with(density) { originalWidthPx.toDp() }).testTag("clipboard-preview-pill")
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null,
                        tint = visuals.textColor, modifier = Modifier.size((18.dp * LocalCandidateSizeFactor.current).coerceAtMost(20.dp)))
                    if (image != null) {
                        ClipboardImagePreview(image,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            onPaste = { callbacks.onClipboardImageSelect?.invoke(image) })
                    } else LazyRow(Modifier.weight(1f).padding(horizontal = 8.dp).testTag("clipboard-preview-scroll"),
                        verticalAlignment = Alignment.CenterVertically,
                        overscrollEffect = null) {
                        itemsIndexed(originals) { index, preview ->
                            // 预览可横向滚动全部内容；换行仅在显示时折成空格，粘贴仍使用原文。
                            val candidateIndex = splitAt + index
                            Text(preview, color = visuals.textColor, style = textStyle, maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("clipboard-preview-text:$candidateIndex")
                                    .clickable { callbacks.onCandidateSelect(candidateIndex) }
                                    .padding(vertical = verticalTextPadding, horizontal = if (index == 0) 0.dp else 8.dp))
                        }
                    }
                    Box(Modifier.size(28.dp).clip(CircleShape)
                        .then(if (image != null) Modifier.testTag("clipboard-image-more") else Modifier)
                        .clickable {
                            (callbacks.onOpenClipboard ?: if (image != null) callbacks.onExpandClipboardImages else null)?.invoke()
                        },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "打开剪贴板",
                            tint = visuals.accentColor, modifier = Modifier.size((20.dp * LocalCandidateSizeFactor.current).coerceAtMost(22.dp)))
                    }
                }
            }
        }
        if (callbacks.onHideKeyboard != null) {
            KeyboardToolbarButton(callbacks.onHideKeyboard, iconButtonContainer,
                modifier = Modifier.testTag("toolbar-hide"), slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "收起键盘",
                    tint = visuals.textColor, modifier = Modifier.size(24.dp * LocalCandidateSizeFactor.current))
            }
        } else {
            Spacer(Modifier.size(edgeSlot ?: 40.dp))
        }
    }
}

private val CLIPBOARD_CAPSULE_HEIGHT = 32.dp
private val CLIPBOARD_CAPSULE_GAP = 8.dp

/** 自动填充建议那块左右各留的空，和剪贴板胶囊离两端按钮一样远。 */
private val AUTOFILL_ROW_PADDING = 12.dp

/** 自动填充建议分页时右边「›」占的宽，和 [KeyboardToolbarButton] 不给格宽时一样。 */
private val AUTOFILL_MORE_BUTTON = 40.dp

/**
 * 自动填充建议分页：[widths] 是每条的宽（像素，还没向系统要好的是 null，先不排），
 * 一页放得下几条放几条，每条最宽按 [roomPx] 算；返回每页放哪几条（下标）。
 */
internal fun autofillPages(widths: List<Int?>, roomPx: Int, gapPx: Int): List<List<Int>> {
    if (roomPx <= 0) return emptyList()
    val pages = mutableListOf<List<Int>>()
    var current = mutableListOf<Int>()
    var used = 0
    widths.forEachIndexed { index, raw ->
        val width = (raw ?: return@forEachIndexed).coerceIn(1, roomPx)
        val need = if (current.isEmpty()) width else used + gapPx + width
        if (current.isNotEmpty() && need > roomPx) {
            pages += current
            current = mutableListOf(index)
            used = width
        } else {
            current += index
            used = need
        }
    }
    if (current.isNotEmpty()) pages += current
    return pages
}

/**
 * 密码框、账号框顶上的自动填充建议（系统里的密码管理器给的已存账号）：照剪贴板预览的样子排（他 12-02「剪贴板怎么做 密码就怎么做」）——
 * 左边「<」收起这次的建议、回到工具栏，中间是建议胶囊，右边收起键盘。原来左边是菜单键、没有关掉建议的键。
 *
 * 建议胶囊是密码管理器画好、贴在单独图层上的，Compose 的裁剪管不到它：原来一条最宽到整屏，
 * 长账号伸出去盖住右边的收起键，字和按钮叠在一起（12-02 截图）。现在每条最宽到中间这块的宽度，
 * 放不下的不横滑，分页：右边出「›」，点一下换下一页。每条都整条在这块里面，不会越过两端的按钮。
 *
 * 12-07 他：建议全是黑的、看不见。12-02 那版横滑时把露一截的那条图层藏起来（SurfaceView 设 INVISIBLE），
 * 每条建议一出来第一帧还没排版就先被藏、下一帧再放出来；SurfaceView 藏起时自己的图层被销毁，
 * 再放出来是一块新图层，密码管理器那层图不一定接回去，留下一块空图层。所以现在不藏也不放，图层一直在。
 *
 * 胶囊里的字是密码管理器自己画的，键盘读不到内容，也不记、不存；剪贴板里的东西不会出现在这里。
 */
@Composable
private fun AutofillSuggestionBar(
    suggestions: List<*>,
    visuals: CandidateBarVisuals,
    callbacks: CandidateBarCallbacks,
    iconButtonContainer: Color,
    edgeSlot: androidx.compose.ui.unit.Dp? = null,
    edgeCorner: androidx.compose.ui.unit.Dp? = null,
) {
    Row(Modifier.fillMaxWidth().testTag("autofill-bar"), verticalAlignment = Alignment.CenterVertically) {
        KeyboardBackButton({ callbacks.onDismissInlineSuggestions?.invoke() },
            iconButtonContainer, visuals.textColor, modifier = Modifier.testTag("autofill-dismiss"),
            label = "收起账号建议", slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true)
        BoxWithConstraints(Modifier.weight(1f).height(44.dp).padding(horizontal = AUTOFILL_ROW_PADDING)) {
            val roomPx = constraints.maxWidth
            val heightPx = constraints.maxHeight
            val context = LocalContext.current
            val density = LocalDensity.current
            val gapPx = with(density) { CLIPBOARD_CAPSULE_GAP.roundToPx() }
            val moreButtonPx = with(density) { AUTOFILL_MORE_BUTTON.roundToPx() }
            // 先全部向系统要好（只能要一次，见 InlineSuggestionViews），才知道每条多宽、怎么分页。
            // 高度和 [InlineSuggestionView] 里一样，谁先要都是同一个大小。
            androidx.compose.runtime.LaunchedEffect(suggestions, heightPx) {
                if (heightPx > 0 && com.kingzcheung.xime.platform.AndroidPlatform.inlineSuggestions) suggestions.forEach { suggestion ->
                    (suggestion as? android.view.inputmethod.InlineSuggestion)?.let {
                        com.kingzcheung.xime.service.InlineSuggestionViews.inflate(it, context,
                            android.util.Size(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, heightPx))
                    }
                }
            }
            val fallbackChipPx = with(density) { 180.dp.roundToPx() }
            val widths = suggestions.map { com.kingzcheung.xime.service.InlineSuggestionViews.inflatedWidth(it, fallbackChipPx) }
            var pages = autofillPages(widths, roomPx, gapPx)
            val chipRoomPx = if (pages.size > 1) (roomPx - moreButtonPx - gapPx).coerceAtLeast(0) else roomPx
            if (pages.size > 1) pages = autofillPages(widths, chipRoomPx, gapPx)
            var page by remember(suggestions) { mutableStateOf(0) }
            val shown = pages.getOrNull(page.coerceIn(0, (pages.size - 1).coerceAtLeast(0))).orEmpty()
            Row(Modifier.fillMaxSize().testTag("autofill-row"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CLIPBOARD_CAPSULE_GAP)) {
                for (index in shown) {
                    androidx.compose.runtime.key(index) {
                        InlineSuggestionView(
                            suggestion = suggestions[index],
                            modifier = Modifier.fillMaxHeight().testTag("autofill-chip:$index"),
                            maxWidthPx = chipRoomPx,
                        )
                    }
                }
                if (pages.size > 1) {
                    Spacer(Modifier.weight(1f))
                    KeyboardToolbarButton({ page = (page + 1) % pages.size }, iconButtonContainer,
                        modifier = Modifier.testTag("autofill-next-page")) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一页账号",
                            tint = visuals.textColor, modifier = Modifier.size(24.dp * LocalCandidateSizeFactor.current))
                    }
                }
            }
        }
        if (callbacks.onHideKeyboard != null) {
            KeyboardToolbarButton(callbacks.onHideKeyboard, iconButtonContainer,
                modifier = Modifier.testTag("toolbar-hide"), slotWidth = edgeSlot, cornerRadius = edgeCorner, continuousPill = true) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "收起键盘",
                    tint = visuals.textColor, modifier = Modifier.size(24.dp * LocalCandidateSizeFactor.current))
            }
        } else {
            Spacer(Modifier.size(edgeSlot ?: 40.dp))
        }
    }
}

/**
 * 剪贴板两个胶囊各占多宽（像素）：放得下就各按内容宽；放不下时提取胶囊最多拿 40%（原文短就多给它一些），
 * 剩下的给原文胶囊，两边内容多出来的都靠左右拖着看。没有提取项时提取胶囊为 0，原文胶囊和以前一样。
 */
internal fun clipboardCapsuleWidths(availablePx: Int, gapPx: Int, extractedWantPx: Int, originalWantPx: Int): Pair<Int, Int> {
    if (extractedWantPx <= 0) return 0 to originalWantPx.coerceIn(0, availablePx.coerceAtLeast(0))
    val room = (availablePx - gapPx).coerceAtLeast(0)
    if (extractedWantPx + originalWantPx <= room) return extractedWantPx to originalWantPx
    val extractedCap = maxOf((room * 0.4f).toInt(), room - originalWantPx)
    val extracted = extractedWantPx.coerceAtMost(extractedCap)
    return extracted to (room - extracted).coerceAtMost(originalWantPx)
}

/** Use the exact same explicit primary style for rendering and width measurement. */
internal fun candidatePrimaryTextStyle(
    fontSize: androidx.compose.ui.unit.TextUnit,
    fontFamily: androidx.compose.ui.text.font.FontFamily,
    weight: FontWeight,
) = TextStyle(
    fontSize = fontSize,
    fontFamily = fontFamily,
    fontWeight = weight,
    lineHeight = (fontSize.value * 1.35f).sp,
    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
)

/** 长候选缩到两行时：同一字体，行距收紧，量宽和绘制共用。 */
internal fun candidateTwoLineTextStyle(primary: TextStyle, fontSize: androidx.compose.ui.unit.TextUnit) =
    primary.copy(fontSize = fontSize, lineHeight = (fontSize.value * CANDIDATE_TWO_LINE_SPACING).sp)

/** 当前候选中用户以前打过的词（按文字），由键盘根部提供。 */
internal val LocalLearnedCandidates = androidx.compose.runtime.compositionLocalOf<Set<String>> { emptySet() }

/** 「学习标记」选了笔：学过的词画小铅笔；否则画小圆点（默认）。 */
internal val LocalLearnedMarkPen = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalCorrectedCandidates = androidx.compose.runtime.compositionLocalOf<Map<String, String>> { emptyMap() }
internal val LocalCorrectionFullScheme = androidx.compose.runtime.compositionLocalOf<com.kingzcheung.xime.settings.DoublePinyinScheme?> { null }
/** 「紧贴候选上方」小签用的纠错读音：不受「显示纠错标记」影响，由键盘根部提供。 */
internal val LocalPreeditLineCorrections = androidx.compose.runtime.compositionLocalOf<Map<String, String>> { emptyMap() }
/** 「拼音显示声调」用的读音表：开关关着、表还没读完、双拼显示按键时为 null（不标调），由键盘根部提供。 */
internal val LocalPreeditToneData = androidx.compose.runtime.compositionLocalOf<com.kingzcheung.xime.rime.PinyinTones.Data?> { null }
/** 气泡和小签画拼音时套上的标调（按高亮候选的读音），null 时原样，见 [PreeditLabel]。 */
internal val LocalPreeditToneText = androidx.compose.runtime.compositionLocalOf<((String) -> String)?> { null }

/** 换成同样长度的文字（标调只把元音换成带调字母），颜色、光标这些按位置的样式原样保留。 */
internal fun AnnotatedString.withSameLengthText(transform: (String) -> String): AnnotatedString {
    val replaced = transform(text)
    return if (replaced == text || replaced.length != text.length) this else AnnotatedString(replaced, spanStyles, paragraphStyles)
}

/** 候选行的高度（44dp），两行长候选按它收字号。 */
internal val LocalCandidateRowHeight = androidx.compose.runtime.staticCompositionLocalOf { 44.dp }
/** 「紧贴候选上方」小签：高 26dp、拼音 16sp（11-20 他定：16sp 才够、要点得到），跟「候选字大小」一起缩放。 */
internal val PREEDIT_TAB_HEIGHT = 26.dp
/** 「贴边方块」的高度（11-21，照他第二张图：比小签高，字和气泡一样大）。 */
internal val PREEDIT_BLOCK_HEIGHT = 36.dp
internal const val PREEDIT_TAB_TEXT_SP = 16f

/** 「整行」时键盘加高的那一行有多高（dp，真实尺寸，不跟候选栏放大）。和小签同高，字 16sp，点得到。 */
internal const val PREEDIT_STRIP_ROW_DP = 26

/**
 * 键盘给「整行」留的那一行（dp）；没选整行，或这时排不进键盘里（[available] 为 false：悬浮键盘转了角度改用气泡、
 * 手写全屏、实体键盘的小条、语音收起、调节尺寸中）时是 0。窗口高度（服务）和候选栏里画的那一行用同一个数。
 */
internal fun preeditStripRowDp(prefs: KeyboardInputPreferences, available: Boolean): Int =
    if (available && prefs.preeditOnTopLine && prefs.preeditStyle == SettingsPreferences.PREEDIT_STYLE_STRIP) PREEDIT_STRIP_ROW_DP else 0

/** 键盘留给「整行」拼音的高度（真实 dp）；只有键盘本身的主候选栏读到非 0，别处的候选栏照旧。 */
internal val LocalPreeditStripRow = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

/** A02: 候选按下（ACTION_DOWN）时通知宿主锁定当刻候选快照，防按下至抬起期间异步重排换词误选。 */
internal val LocalCandidatePressCapture =
    androidx.compose.runtime.staticCompositionLocalOf<((index: Int, global: Boolean) -> Unit)?> { null }

/**
 * 逐字筛选激活时的预编辑区层次着色（无锁形图标）：
 * - 已确定的汉字前缀置灰（降低对比度表示已固定）；
 * - 当前正在筛选的首个未确定音节用主题强调色加粗标出；
 * - 其余未确定音节保持正常正文色；
 * - 尾部 `辅 ...` 条件标签用主题强调色轻标。
 */
internal fun styleLeadingAuxPreedit(
    preeditText: String,
    textColor: Color,
    accentColor: Color,
): AnnotatedString {
    if (preeditText.isEmpty()) return AnnotatedString("")
    val auxIdx = when {
        preeditText.startsWith("辅 ") -> 0
        else -> preeditText.lastIndexOf(" 辅 ").let { if (it >= 0) it + 1 else -1 }
    }
    val body = if (auxIdx >= 0) preeditText.substring(0, auxIdx) else preeditText
    val auxSuffix = if (auxIdx >= 0) preeditText.substring(auxIdx) else ""
    var confirmedEnd = 0
    while (confirmedEnd < body.length) {
        val cp = body.codePointAt(confirmedEnd)
        val isAsciiCode = cp in 'a'.code..'z'.code || cp in 'A'.code..'Z'.code || cp in '0'.code..'9'.code
        if (isAsciiCode || cp == ' '.code || cp == '\''.code) break
        confirmedEnd += Character.charCount(cp)
    }
    var firstStart = confirmedEnd
    while (firstStart < body.length && (body[firstStart] == ' ' || body[firstStart] == '\'' || body[firstStart] == '\u200B')) {
        firstStart++
    }
    var firstEnd = firstStart
    while (firstEnd < body.length && body[firstEnd] != ' ' && body[firstEnd] != '\'') {
        firstEnd++
    }
    return androidx.compose.ui.text.buildAnnotatedString {
        if (confirmedEnd > 0) {
            withStyle(androidx.compose.ui.text.SpanStyle(color = textColor.copy(alpha = 0.55f))) {
                append(body.substring(0, confirmedEnd))
            }
        }
        if (firstStart > confirmedEnd) {
            append(body.substring(confirmedEnd, firstStart))
        }
        if (firstEnd > firstStart) {
            withStyle(androidx.compose.ui.text.SpanStyle(color = accentColor, fontWeight = FontWeight.Medium)) {
                append(body.substring(firstStart, firstEnd))
            }
        }
        if (firstEnd < body.length) {
            append(body.substring(firstEnd))
        }
        if (auxSuffix.isNotEmpty()) {
            withStyle(androidx.compose.ui.text.SpanStyle(color = accentColor)) {
                append(auxSuffix)
            }
        }
    }
}

/** 小签、整行里显示的拼音：首选是纠错来的就显示纠正后的读音（改动的字母标红），否则是拼音（拖选或逐字筛选的那段标出来）。第二个值：是不是纠错。 */
@Composable
private fun preeditLineLabel(state: CandidateBarState, preeditText: String, textColor: Color,
    accentColor: Color, apostropheSeparator: Boolean = false): Pair<androidx.compose.ui.text.AnnotatedString, Boolean> {
    val chinese = state as? CandidateBarState.ChineseCandidates
    val highlighted = chinese?.let { it.candidates.getOrNull(it.highlightIndex) }
    val corrected = highlighted?.let { LocalPreeditLineCorrections.current[it] }.orEmpty()
    if (corrected.isNotEmpty()) {
        return correctionAnnotatedString(corrected, textColor, LocalCorrectionFullScheme.current,
            separator = if (apostropheSeparator) '\'' else ' ') to true
    }
    val selection = LocalSentenceSelection.current.value
    val base = if (selection == null && chinese?.auxCodeLeading == true) {
        styleLeadingAuxPreedit(preeditText, textColor, accentColor)
    } else {
        AnnotatedString(preeditText)
    }
    return sentenceSelectionText(preeditText, selection, accentColor, base = base) to false
}

/**
 * 「整行」的拼音：画在键盘里候选栏上面那一行，没有自己的底色、圆角和描边（底就是键盘），字色和候选字一样。
 * 拼音按 [align] 靠左、居中或靠右，长句只露出正在打的结尾。整行都能点开拼音编辑，编辑条从这一行渐渐长成原样。
 */
@Composable
private fun PreeditStripRow(text: androidx.compose.ui.text.AnnotatedString, textColor: Color, align: String,
    horizontalInset: androidx.compose.ui.unit.Dp, onEdit: ((Int?) -> Unit)?, corrected: Boolean) {
    val bounds = remember { mutableStateOf<IntRect?>(null) }
    val tap = remember { PreeditTapPoint() }
    val slop = with(LocalDensity.current) { PreeditTapSlop.toPx() }
    val sizeSp = PREEDIT_TAB_TEXT_SP * LocalCandidateSizeFactor.current
    val barScale = LocalCandidateBarScale.current
    val origin = LocalPreeditOrigin.current
    val edit: (() -> Unit)? = onEdit?.let { open -> {
        // 编辑条在候选栏外面、不跟候选栏放大，字号按放大后的实际大小记。
        origin?.value = bounds.value?.let { PreeditOrigin(it, Color.Transparent, sizeSp * barScale) }
        // 纠错读音和打的字母不是一回事，对不上位置，光标照旧。
        open(if (corrected) null else tap.lettersBefore(slop))
    } }
    val placed = bounds.value
    Box(Modifier.fillMaxSize()
        .onGloballyPositioned { coordinates ->
            val r = coordinates.boundsInWindow()
            val next = IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
            if (bounds.value != next) bounds.value = next
        }
        .then(if (edit != null) tap.record().clickable(role = Role.Button, onClickLabel = "编辑拼音", onClick = edit) else Modifier)
        .padding(horizontal = horizontalInset).testTag("preedit-strip")
        .then(if (placed != null) Modifier.semantics { this[PreeditPopupBoundsKey] = placed } else Modifier),
        contentAlignment = when (align) {
            SettingsPreferences.PREEDIT_ALIGN_RIGHT -> Alignment.CenterEnd
            SettingsPreferences.PREEDIT_ALIGN_CENTER -> Alignment.Center
            else -> Alignment.CenterStart
        }) {
        Text(text, color = textColor, fontSize = sizeSp.sp, maxLines = 1, softWrap = false,
            overflow = TextOverflow.StartEllipsis, onTextLayout = tap::layout,
            modifier = tap.textModifier().testTag(if (corrected) "preedit-tab-correction" else "preedit-tab-text"))
    }
}

private val CorrectionRed = Color(0xFFE53935)

/** 纠错候选的拼音只显示改正后的读音（所打字母已在输入框里），改动的字母标红：补上的、换成的、对调的；多打的不再显示。 */
internal fun correctionAnnotatedString(marks: String, plain: Color,
    fullScheme: com.kingzcheung.xime.settings.DoublePinyinScheme? = null,
    separator: Char = ' '): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        val keep = androidx.compose.ui.text.SpanStyle(color = plain)
        val changed = androidx.compose.ui.text.SpanStyle(color = CorrectionRed)
        val parsed = if (fullScheme == null) com.kingzcheung.xime.rime.CorrectionMarks.parse(marks)
            else com.kingzcheung.xime.rime.CorrectionMarks.doublePinyinFull(marks, fullScheme)
        for (mark in parsed) when (mark) {
            is com.kingzcheung.xime.rime.CorrectionMark.Keep -> withStyle(keep) { append(mark.letter) }
            is com.kingzcheung.xime.rime.CorrectionMark.Extra -> Unit
            is com.kingzcheung.xime.rime.CorrectionMark.Missing -> withStyle(changed) { append(mark.letter) }
            is com.kingzcheung.xime.rime.CorrectionMark.Replace -> withStyle(changed) { append(mark.correct) }
            is com.kingzcheung.xime.rime.CorrectionMark.Swap -> withStyle(changed) { append(mark.correct) }
            com.kingzcheung.xime.rime.CorrectionMark.Gap -> withStyle(keep) { append(separator) }
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CandidateItem(
    text: String,
    index: Int,
    onClick: () -> Unit,
    textColor: Color,
    comment: String = "",
    isSelected: Boolean = false,
    accentColor: Color = Color(0xFF1A73E8),
    selectedTextColor: Color = Color(0xFF1A73E8),
    @SuppressLint("ModifierParameter") modifier: Modifier = Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 19.sp,
    candidateFontFamily: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily.Default,
    commentFontFamily: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily.Default,
    onLongClick: (() -> Unit)? = null,
    onSentenceSelection: ((Int, Int) -> Unit)? = null,
    onSentenceSelectionChange: ((Int, Int) -> Unit)? = null,
    onSentenceSelectionEnd: (() -> Unit)? = null,
    opaqueComment: Boolean = false,
    textShadow: androidx.compose.ui.graphics.Shadow? = null,
    /** 用户以前打过的词：文字右上角画一个小编辑图标。 */
    learned: Boolean = false,
    /** 纠错来的候选：引擎给的逐音节纠正，代替拼音注释标出怎么改的。 */
    correction: String = "",
    /**
     * 候选栏统一画选中底色时（滑动、Shift 拖动指着别的候选），这里先不画，保证只亮一个；null 表示这里一直自己画。
     * 只在绘制时读：整条底色第一次就位时它会翻一次，组合时读会让每个词的第一个字母把整排候选多重组一遍（12-15）。
     */
    selectionFill: (() -> Boolean)? = null,
    /** 候选栏还没滑动时藏起来的候选：不能点，也不接 Shift 拖动。 */
    interactive: Boolean = true,
    /** 左右留白（含在点按范围和选中底色里），见 [rememberCandidateItemPadding]。 */
    horizontalPadding: androidx.compose.ui.unit.Dp = CANDIDATE_ITEM_PADDING,
    /** 比整条还宽的长候选缩小后的字号／两行，见 [CandidateFit]；平常为空。 */
    fit: CandidateFit? = null,
    allowSingleCharacterEdit: Boolean = false,
) {
    val candidateSpeech = LocalCandidateSpeech.current
    // 登记位置给 Shift 拖动：从 Shift 拖到这里松手，按住 Shift 选它（释义模式上屏英文）。
    val dragSpace = LocalKeyDragSpace.current
    val dropBounds = remember(dragSpace) { CandidateHitBounds(dragSpace::bounds) }
    val currentClick by rememberUpdatedState(onClick)
    val currentLongClick by rememberUpdatedState(onLongClick)
    val pressCapture by rememberUpdatedState(LocalCandidatePressCapture.current)
    val currentIndex by rememberUpdatedState(index)
    // A02: 按下瞬间锁定当前候选快照回调，防止 ACTION_DOWN→ACTION_UP 期间异步重排换词导致误提交新候选。
    var pressedClick by remember { mutableStateOf<(() -> Unit)?>(null) }
    DisposableEffect(dropBounds, interactive) {
        if (interactive) CandidateDropTargets.shared.register(dropBounds, dropBounds::read) { currentClick() }
        onDispose {
            CandidateDropTargets.shared.remove(dropBounds)
            dropBounds.placed(null)
        }
    }
    val highlight = if (index == 0) LocalSentenceCandidateHighlight.current else null
    val mode = candidatePrimaryMode(text, index, interactive, onSentenceSelection != null, highlight)
    val drag = if (mode == CandidatePrimaryMode.EDITABLE) remember(text) { CandidateSentenceDrag() } else null
    var textOriginInRow by remember(text, mode) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val currentSentenceSelection by rememberUpdatedState(onSentenceSelection)
    val currentSentenceSelectionChange by rememberUpdatedState(onSentenceSelectionChange)
    val currentSentenceSelectionEnd by rememberUpdatedState(onSentenceSelectionEnd)
    val rowSentenceGesture = if (drag == null) Modifier else Modifier
        .magnifier(sourceCenter = {
            if (drag.magnifier == androidx.compose.ui.geometry.Offset.Unspecified) drag.magnifier
            else drag.magnifier + textOriginInRow
        })
        .sentenceCandidateGesture(
            text, allowSingleCharacterEdit, { drag.layout }, { drag.magnifier = it },
            preview = { range ->
                drag.selection = range
                if (range == null) currentSentenceSelectionEnd?.invoke()
                else currentSentenceSelectionChange?.invoke(range.first, range.last + 1)
            },
            select = { from, to -> currentSentenceSelection?.invoke(from, to) },
            showMenu = { currentLongClick?.invoke() },
            pointOffset = { textOriginInRow },
        )
    val itemLook = com.kingzcheung.xime.ui.theme.currentThemeLook()
    val pillHighlight = itemLook?.candidatePillShape == true
    val selectedFillColor = itemLook?.candidateSelectedFill(textColor.luminance() > 0.5f) ?: accentColor.copy(alpha = 0.2f)
    val effectiveHorizontalPadding = if (pillHighlight && isSelected) maxOf(horizontalPadding, 12.dp) else horizontalPadding
    Row(
        modifier = modifier
            .then(if (interactive) Modifier.onGloballyPositioned(dropBounds::placed) else Modifier)
            // 手柄：从键盘第一行往上走进候选栏，A 上屏（1.16）。藏在栏边的那个不登记，走到边时栏先滑一格。
            .then(if (interactive) gamepadTarget(GamepadTargetKind.CANDIDATE) else Modifier)
            .height(if (fit?.twoLines == true) maxOf(candidateItemHeight(fontSize), LocalCandidateRowHeight.current - 4.dp)
                else candidateItemHeight(fontSize) + if (pillHighlight) 2.dp else 0.dp)
            .then(when {
                !isSelected -> Modifier
                selectionFill == null -> Modifier
                    .clip(if (pillHighlight) CircleShape else RoundedCornerShape(5.dp))
                    .background(selectedFillColor)
                else -> Modifier.drawBehind {
                    if (selectionFill()) {
                        val cr = if (pillHighlight) size.height / 2f else 5.dp.toPx()
                        drawRoundRect(selectedFillColor, cornerRadius = androidx.compose.ui.geometry.CornerRadius(cr))
                    }
                }
            })
            // 读屏念「按钮」。只写 selected、不写角色时，系统把它当成能勾选的，每个候选都念「单选按钮，未选中」（#1217）；
            // 没高亮的干脆不写 selected，念完字就完。
            .semantics {
                role = Role.Button
                if (isSelected) selected = true
            }
            // 鼠标右键 = 长按（出固定 / 删除卡片），见 secondaryClick。
            .then(if (interactive && onLongClick != null) Modifier.secondaryClick { currentLongClick?.invoke() } else Modifier)
            // 首候选可拖选改词时，整格 Row 共用 sentenceCandidateGesture，点边距/注释也不吞长按。
            .then(rowSentenceGesture)
            .then(if (interactive) Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (event.changes.any { it.pressed && !it.previousPressed }) {
                            pressCapture?.invoke(currentIndex, false)
                            pressedClick = currentClick
                        }
                    }
                }
            } else Modifier)
            .then(if (interactive) Modifier.combinedClickable(
                onClick = {
                    val tap = pressedClick ?: currentClick
                    pressedClick = null
                    tap()
                },
                onLongClick = if (drag == null) onLongClick?.let { { pressedClick = null; currentLongClick?.invoke() } } else null
            ) else Modifier)
            .padding(horizontal = effectiveHorizontalPadding, vertical = CANDIDATE_ITEM_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val textSize = fit?.fontSize ?: fontSize
        val twoLineWidth = fit?.takeIf { it.twoLines }?.textWidth
        val baseSelectedWeight = itemLook?.chineseLabelWeight ?: LocalSelectedCandidateWeight.current
        val weight = if (isSelected) baseSelectedWeight else (itemLook?.chineseLabelWeight ?: FontWeight.Normal)
        val foreground = when {
            !isSelected -> textColor
            pillHighlight || LocalSelectedCandidateWeight.current != FontWeight.Normal -> selectedTextColor
            else -> {
                // 同一套字体的 400 和 500 可能落到同一个中文字形。只保留底色时也使用普通字色。
                val surface = com.kingzcheung.xime.ui.theme.LocalMaterialPalette.current?.surface
                remember(surface, accentColor, textColor) {
                    if (surface == null || surface == Color.Unspecified) textColor
                    else readableThemeText(textColor, accentColor.copy(alpha = 0.2f).compositeOver(surface))
                }
            }
        }
        val primaryStyle = candidatePrimaryTextStyle(textSize, candidateFontFamily, weight).let {
            if (twoLineWidth != null) candidateTwoLineTextStyle(it, textSize) else it
        }.copy(shadow = textShadow).withInputTextLocale()
        // 两行时高度不受候选行限制：差一两个像素也画出第二行，不把它挤成「…」。
        // 单字读屏时念「张，紧张的张」，同音字才分得开。写在字自己身上：写在外面那层，读屏会连里面的字再念一遍。
        val spoken = candidateSpeech?.invoke(text)
        val textModifier = (if (twoLineWidth != null) Modifier.width(with(LocalDensity.current) { twoLineWidth.toDp() })
            .wrapContentHeight(unbounded = true) else Modifier.candidateBaseline(textSize))
            .then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken })
        val lines = if (twoLineWidth != null) 2 else 1
        if (mode == CandidatePrimaryMode.PLAIN) {
            // 手机字体缺字形的字（𰻝 biang 等）优先用内置补字字体画，补字字体也没有时画 1em 码位方框，见 ExtHanGlyphs；其余候选照旧走纯文字。
            if (ExtHanGlyphs.mayNeed(text)) {
                val styled = ExtHanGlyphs.styled(text)
                Text(text = styled, modifier = textModifier, color = foreground,
                    fontSize = textSize, maxLines = lines, fontFamily = candidateFontFamily,
                    style = primaryStyle, overflow = TextOverflow.Ellipsis,
                    inlineContent = ExtHanGlyphs.inlineContent(styled, foreground))
            } else Text(text = text, modifier = textModifier, color = foreground, fontSize = textSize,
                maxLines = lines, fontFamily = candidateFontFamily, style = primaryStyle, overflow = TextOverflow.Ellipsis)
        } else androidx.compose.runtime.key(mode) {
            val modifierWithOrigin = if (drag == null) textModifier else textModifier.then(
                Modifier.onPlaced { coords -> textOriginInRow = coords.positionInParent() }
            )
            val styled = ExtHanGlyphs.styled(sentenceCandidateText(text, index, drag?.selection, highlight, accentColor))
            Text(text = styled,
                modifier = modifierWithOrigin, onTextLayout = { if (drag != null) drag.layout = it },
                color = foreground, fontSize = textSize, maxLines = lines, fontFamily = candidateFontFamily,
                style = primaryStyle, overflow = TextOverflow.Ellipsis,
                inlineContent = ExtHanGlyphs.inlineContent(styled, foreground))
        }
        val followed = fit?.hideSecondary != true && (correction.isNotEmpty() || comment.isNotEmpty())
        if (learned) {
            // 画在字的右边外面、空出一点，不压字（用户 11-27：不要跟这个词重叠；以前候选留白不够时往字里挪，压到字的右上角）。
            // 先用候选右边自己的留白，不够才把候选加宽一点，候选之间的距离尽量和没标记时一样（用户 11-19：编辑按钮太宽）。
            // 11-25 小铅笔缩到字高 0.3 像一道斜线，改成了实心小圆点；11-27 他要笔／点／关自己选，笔比原来大一点。
            val pen = LocalLearnedMarkPen.current
            val markModifier = Modifier.align(Alignment.Top)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val box = learnedMarkBox(fontSize, pen)
                    layout(learnedMarkReservedPx(fontSize, pen, horizontalPadding, followed), placeable.height) {
                        placeable.place((learnedMarkGap(fontSize) - box.inset.toPx()).roundToInt(), box.top.toPx().roundToInt())
                    }
                }
                .size(with(LocalDensity.current) { learnedMarkBox(fontSize, pen).size.toDp() })
                .testTag("candidate-learned:$index")
            if (pen) androidx.compose.material3.Icon(Icons.Filled.Edit, contentDescription = null, tint = accentColor, modifier = markModifier)
            else androidx.compose.foundation.layout.Box(markModifier.background(accentColor, androidx.compose.foundation.shape.CircleShape))
        }
        if (followed) {
            Spacer(modifier = Modifier.width(3.dp))
            val commentColor = if (isSelected) foreground.copy(alpha = if (opaqueComment) 1f else 0.6f) else textColor.copy(alpha = if (opaqueComment) 1f else 0.5f)
            Text(
                text = if (correction.isNotEmpty()) correctionAnnotatedString(correction, commentColor, LocalCorrectionFullScheme.current)
                    else androidx.compose.ui.text.AnnotatedString(comment),
                modifier = Modifier.candidateBaseline(fontSize),
                color = commentColor,
                fontSize = (fontSize.value * 11f / 19f).sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                fontFamily = commentFontFamily,
                style = LocalTextStyle.current.copy(shadow = textShadow),
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 学习标记看得见的那部分有多大（跟着候选字号）：点的直径是字高 0.18（11-23 定的大小，没变）；
 * 笔是 0.3，原来缩小后的笔只有 0.225，像一道斜线（用户 11-27：再稍微大一点点）。
 */
internal fun learnedMarkSize(fontSize: androidx.compose.ui.unit.TextUnit, pen: Boolean = false): androidx.compose.ui.unit.TextUnit =
    (fontSize.value * if (pen) LEARNED_PEN_RATIO else LEARNED_DOT_RATIO).sp

/**
 * 画标记用的方块：[size] 边长，[inset] 方块左边到看得见的标记的空（铅笔图标四边各空 3/24），
 * [top] 方块顶边离字行顶边多远（点往下放一点，落在汉字顶端那一带；不抬进候选上面的留白，免得被候选的圆角切掉）。
 */
internal class LearnedMarkBox(val size: androidx.compose.ui.unit.TextUnit, val inset: androidx.compose.ui.unit.TextUnit,
    val top: androidx.compose.ui.unit.TextUnit)

internal fun learnedMarkBox(fontSize: androidx.compose.ui.unit.TextUnit, pen: Boolean): LearnedMarkBox =
    if (pen) {
        val box = learnedMarkSize(fontSize, true).value * 24f / 18f
        LearnedMarkBox(box.sp, (box * 3f / 24f).sp, 0.sp)
    } else LearnedMarkBox(learnedMarkSize(fontSize), 0.sp, (fontSize.value * 0.06f).sp)

/** 字和标记之间的空：字高 0.1，至少 1.5dp。 */
internal fun androidx.compose.ui.unit.Density.learnedMarkGap(fontSize: androidx.compose.ui.unit.TextUnit): Float =
    maxOf((fontSize.value * 0.1f).sp.toPx(), 1.5.dp.toPx())

/**
 * 有学习标记的候选在字后面多占的宽（像素）。画和量候选宽度共用，两边一样才不会量少了被栏边切掉。
 * 后面跟着拼音／纠错时整个让出来（再空 3dp 才是注释）；不跟时先用候选右边的留白 [padding]，不够的才加。
 */
internal fun androidx.compose.ui.unit.Density.learnedMarkReservedPx(fontSize: androidx.compose.ui.unit.TextUnit, pen: Boolean,
    padding: androidx.compose.ui.unit.Dp, followed: Boolean): Int {
    val advance = learnedMarkGap(fontSize) + learnedMarkSize(fontSize, pen).toPx()
    val extra = if (followed) advance else maxOf(0f, advance - padding.toPx())
    return kotlin.math.ceil(extra - 0.01f).toInt().coerceAtLeast(0)
}

private const val LEARNED_DOT_RATIO = 0.18f
private const val LEARNED_PEN_RATIO = 0.3f

/** 候选上下的留白。 */
private val CANDIDATE_ITEM_VERTICAL_PADDING = 2.dp

/** 候选后面那段小字：有纠错显示纠错，否则显示注释（和 [CandidateItem] 一致）。 */
internal fun candidateSecondaryText(comment: String, correction: String,
    fullScheme: com.kingzcheung.xime.settings.DoublePinyinScheme? = null): AnnotatedString =
    if (correction.isNotEmpty()) correctionAnnotatedString(correction, Color.Unspecified, fullScheme) else AnnotatedString(comment)

/** 候选两侧的默认留白。 */
internal val CANDIDATE_ITEM_PADDING = 4.dp

/** 两个候选之间的空白（间隔加两边留白）到这么宽才画分隔竖线：默认约 12dp 不画，「候选词间距加宽」约 23dp 画。 */
internal val CANDIDATE_DIVIDER_MIN_GAP = 18.dp

/** 候选之间空得开时，像 Gboard 那样中间画一条浅色竖线；挤的时候不画（用户 11-09）。 */
internal fun candidateDividersShown(itemSpacing: androidx.compose.ui.unit.Dp, itemPadding: androidx.compose.ui.unit.Dp): Boolean =
    itemSpacing + itemPadding * 2 >= CANDIDATE_DIVIDER_MIN_GAP

/** 分隔竖线的颜色：候选文字色压到很淡，随主题；和展开页格子之间的竖线同一个颜色。 */
internal fun candidateDividerColor(textColor: Color): Color = textColor.copy(alpha = 0.12f)

/**
 * 在这个候选左边那段 [spacing] 宽的间隔正中画竖线，约一个字高，上下居中。
 * 画在候选自己的位置之外，不占宽度、不挡点按，候选怎么排都不变。按整像素画，细线不发虚。
 */
internal fun Modifier.candidateLeadingDivider(color: Color, spacing: androidx.compose.ui.unit.Dp,
    fontSize: androidx.compose.ui.unit.TextUnit): Modifier = drawBehind {
    val width = 1.dp.toPx().roundToInt().coerceAtLeast(1)
    val left = (-spacing.toPx() / 2f - width / 2f).roundToInt().toFloat()
    val height = minOf(fontSize.toPx(), size.height).roundToInt().toFloat()
    val top = ((size.height - height) / 2f).roundToInt().toFloat()
    drawRect(color, androidx.compose.ui.geometry.Offset(left, top),
        androidx.compose.ui.geometry.Size(width.toFloat(), height))
}

/** 「候选词间距加宽」时每侧留白：按字号加大，两个候选之间（含 4dp 间隔）约空出 1.2 个字。 */
internal fun wideCandidateItemPadding(fontSize: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
    CANDIDATE_ITEM_PADDING + fontSize * 0.3f

/** 候选两侧留白，随设置「候选词间距加宽」实时变化（默认关，B站反馈 10-31）。 */
@Composable
internal fun rememberCandidateItemPadding(fontSize: androidx.compose.ui.unit.TextUnit): androidx.compose.ui.unit.Dp {
    val context = LocalContext.current
    val preferences = remember(context) { SettingsPreferences.getPrefsPublic(context) }
    var wide by remember(preferences) { mutableStateOf(SettingsPreferences.isWideCandidateSpacing(context)) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == SettingsPreferences.KEY_WIDE_CANDIDATE_SPACING)
                wide = SettingsPreferences.isWideCandidateSpacing(context)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val fontDp = with(LocalDensity.current) { fontSize.toDp() }
    return if (wide) wideCandidateItemPadding(fontDp) else CANDIDATE_ITEM_PADDING
}

/** Reserve the same text height before asynchronous candidates arrive. */
@Composable
internal fun candidateItemHeight(fontSize: androidx.compose.ui.unit.TextUnit): androidx.compose.ui.unit.Dp =
    with(LocalDensity.current) { (fontSize.value * 1.35f).sp.toDp() } + 4.dp

/**
 * ▾ 展开时箭头尖从左边转上去，收回时从左边转下来（0.1.5 起就是这个方向）。
 * 11-01 把图标从 ▴ 换成 ▾ 时角度没跟着改号，尖变成从右边转了（11-22 他：「应该从左侧旋转，远古版本就修了」）。
 * 换图标就要同时改这个角度：CandidateExpansionArrowTest 按图标和角度算尖走哪边。
 */
internal val CANDIDATE_EXPANSION_ARROW get() = Icons.Default.KeyboardArrowDown
internal const val CANDIDATE_EXPANSION_ARROW_EXPANDED_DEGREES = 180f

/** 候选词和联想词共用：向下展开，向上返回键盘。 */
@Composable
private fun CandidateExpansionButton(
    onClick: () -> Unit,
    background: Color,
    foreground: Color,
    expanded: Boolean,
    rotation: Float,
    restingFill: Color = Color.Transparent,
    slotWidth: androidx.compose.ui.unit.Dp? = null,
    cornerRadius: androidx.compose.ui.unit.Dp? = null,
    continuousPill: Boolean = false,
) {
    val chevronIcon = com.kingzcheung.xime.ui.theme.ThemeIcons.expandChevron(
        com.kingzcheung.xime.ui.theme.currentThemeLook()?.iconStyle
    ) ?: CANDIDATE_EXPANSION_ARROW
    KeyboardToolbarButton(onClick, background, restingFill = restingFill, slotWidth = slotWidth, cornerRadius = cornerRadius,
        continuousPill = continuousPill,
        modifier = Modifier.testTag("candidate-expansion").semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            // 手柄：候选栏里往右走到头、或再往上走，就是按它（1.16）。
            .then(gamepadTarget(GamepadTargetKind.CANDIDATE, GamepadRole.EXPAND))) {
        Icon(chevronIcon,
            contentDescription = if (expanded) "返回键盘" else "展开候选词",
            tint = foreground, modifier = Modifier.size(24.dp * LocalCandidateSizeFactor.current).rotate(rotation))
    }
}

/**
 * 候选栏这一条在键盘玻璃底色上再补多少同样的底色，才和按键一样厚：
 * 1 − (1 − 底色)(1 − 补) = 按键 ⇒ 补 = 1 − (1 − 按键)/(1 − 底色)。底色不比按键薄（深色玻璃、「我的图片」）时不补。
 */
internal fun glassStripBoostAlpha(panelOpacity: Float, keyOpacity: Float): Float {
    val panel = panelOpacity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: return 0f
    val key = keyOpacity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: return 0f
    if (key <= panel || panel >= 1f) return 0f
    return (1f - (1f - key) / (1f - panel)).coerceIn(0f, 1f)
}

/** 磨砂模式下候选栏实际呈现的底色不透明度：小标签/方块与候选栏紧贴一体，必须用同一有效不透明度避免连接处深浅断层。 */
internal fun frostedCandidateStripOpacity(
    glass: com.kingzcheung.xime.settings.FrostedGlassConfig,
    sharedBackdropOpacity: Float? = null,
): Float {
    val normalized = glass.normalized()
    val rawPanel = sharedBackdropOpacity?.takeIf { it.isFinite() } ?: normalized.backgroundOpacity
    val panel = rawPanel.coerceIn(0f, 1f)
    return if (glass.enabled && !glass.lightPanelCustom) maxOf(panel, normalized.keyOpacity) else panel
}

/**
 * 给候选栏这一条补底色：画的是键盘同一张玻璃底图（同一窗口坐标），只是再叠 [alpha]，
 * 所以纯色、渐变、图片主题都还是原来的样子，只是不再透出后面的应用。「柔化顶部边缘」照样渐隐。
 */
@Composable
private fun Modifier.glassStripBoost(alpha: Float): Modifier {
    val shared = com.kingzcheung.xime.ui.theme.LocalSharedKeyboardBackdrop.current
    val view = LocalView.current
    val root = view.rootView
    val backdrop = shared?.takeIf { it.windowRoot === root }
    val useRoot = backdrop?.composeRoot === view
    val feather = com.kingzcheung.xime.ui.theme.LocalGlassTopFeather.current?.takeIf { it.windowRoot === root }
    val fallback = backdrop?.fallback ?: com.kingzcheung.xime.ui.theme.LocalMaterialPalette.current?.surface
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val windowLoc = remember { IntArray(2) }
    val surfaceKey = remember { Any() }
    if (backdrop != null) DisposableEffect(backdrop.reportSurfaceTop, surfaceKey) {
        onDispose { backdrop.reportSurfaceTop(surfaceKey, null) }
    }
    if (fallback == null) return this
    return onGloballyPositioned {
        origin = if (useRoot) it.positionInRoot() else it.positionInWindow()
        backdrop?.reportSurfaceTop?.invoke(surfaceKey, origin.y)
    }.then(com.kingzcheung.xime.ui.theme.motionRedrawIsolation(backdrop?.motion)).drawBehind {
        val featherTop = if (useRoot) feather?.localTop(view, origin.y, windowLoc)
            else feather?.top?.value?.minus(origin.y)
        drawUnderTopFeather(featherTop, feather?.heightPx ?: 0f) {
            val activeFrame = backdrop?.currentFrame
            val image = backdrop?.image?.takeIf { activeFrame != null && activeFrame.size.width > 0 && activeFrame.size.height > 0 }
            if (image == null || activeFrame == null) drawRect(fallback.copy(alpha = 1f), alpha = alpha)
            else {
                val offset = activeFrame.offsetIn(origin)
                clipRect(offset.x, offset.y, offset.x + activeFrame.size.width,
                    offset.y + activeFrame.size.height, androidx.compose.ui.graphics.ClipOp.Difference) {
                    drawRect(fallback.copy(alpha = 1f), alpha = alpha)
                }
                clipRect {
                    // 动态背景：和键盘本体同一个样子动。
                    withSharedBackdropMotion(backdrop, offset) {
                        translate(offset.x, offset.y) {
                            drawImage(image, dstSize = activeFrame.size, alpha = alpha,
                                filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium)
                        }
                    }
                }
            }
        }
    }
}

/** 非聚焦窗口提供真实触控区域，点击编码不会抢走宿主编辑框焦点。 */
@Composable
private fun PreeditPreview(text: String, visuals: CandidateBarVisuals, onEdit: ((Int?) -> Unit)?, bubbleColor: Color,
    /** 编码清空、窗口留着等下一个词：气泡画成全透明，不能点、不接触摸，模糊也同时调成全透明（见 [PreeditBubbleHost]）。 */
    hidden: Boolean = false,
    /** 靠左（默认，和原来一样）、居中、靠右（用户 11-21：四种样式都能选左中右）。 */
    align: String = SettingsPreferences.PREEDIT_ALIGN_LEFT) {
    val density = LocalDensity.current
    // 放大后的候选栏里 dp 变大了，按屏宽限宽要换回同样的像素宽度。
    val screenWidth = (LocalConfiguration.current.screenWidthDp / LocalCandidateBarScale.current).dp
    val margin = with(density) { 4.dp.roundToPx() }
    val gap = with(density) { 2.dp.roundToPx() }
    val rotation = LocalFloatingKeyboardRotation.current
    if (isFloatingRotated(rotation)) {
        RotatedPreeditPreview(text, visuals, onEdit.takeUnless { hidden }, rotation, gap, screenWidth, bubbleColor,
            if (hidden) HiddenPreeditBubble else Modifier, hidden)
        return
    }
    // 气泡在键盘外面（上方），键盘的玻璃模糊盖不到它：开玻璃时给气泡单独垫一块同样的实时模糊（用户反馈 10-31
    // 「字母显示栏的模糊会消失」：气泡底色和按键一样半透明，后面却是没模糊的应用）。区域按气泡在输入法窗口里的位置算。
    // 弹窗在输入法窗口里的位置，和气泡在弹窗里的位置：弹窗按档留宽（见 [PreeditStableWindow]），比气泡宽，模糊和编辑条要按气泡本身算。
    val popupOffset = remember { mutableStateOf<IntOffset?>(null) }
    val labelRect = remember { mutableStateOf<IntRect?>(null) }
    val bubbleBounds = remember { androidx.compose.runtime.derivedStateOf {
        val offset = popupOffset.value ?: return@derivedStateOf null
        labelRect.value?.let { IntRect(offset + it.topLeft, it.size) }
    } }
    // 气泡最宽不超过输入法窗口实际的像素宽（两边各留 margin），整块留在屏幕里。原来按 screenWidthDp 换的 dp 限宽、按弹窗量到的
    // 窗口宽摆位置：平板横屏长句时气泡比屏幕宽，又从键盘左边开始，第一行右边被屏幕切掉（11-30 平板 r9 截图）。
    val root = LocalView.current.rootView
    val rootWidthPx = { root.width.takeIf { it > 0 } }
    // 开着翻译栏、工具面板时摆到它们上面，不压在上面（见 [LocalPreeditPopupLiftPx]）。
    val lift = LocalPreeditPopupLiftPx.current
    // 气泡默认贴着键盘左边（用户 10-20 要求恢复）：不跟光标，所有应用位置一样；11-21 起可选居中、靠右。
    val positionProvider = remember(margin, gap, align, lift) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val x = when (align) {
                    SettingsPreferences.PREEDIT_ALIGN_CENTER -> anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
                    SettingsPreferences.PREEDIT_ALIGN_RIGHT -> anchorBounds.right - popupContentSize.width
                    else -> anchorBounds.left
                }
                // 弹窗量到的窗口可能比输入法窗口宽：右边按两者里窄的那个收，气泡整块留在屏幕里。
                val width = minOf(windowSize.width, rootWidthPx() ?: windowSize.width)
                return IntOffset(
                    x.coerceIn(margin,
                        (width - popupContentSize.width - margin).coerceAtLeast(margin)),
                    (anchorBounds.top - lift - popupContentSize.height - gap).coerceIn(0,
                        (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
                ).also { offset -> if (popupOffset.value != offset) popupOffset.value = offset }
            }
        }
    }
    val glass = LocalKeyboardInputPreferences.current.frostedGlass.normalized()
    if (floatingPreeditBlurBehind(glass)) {
        // 气泡内容最少 44dp 高、上下各留 6dp，真正的底色块在中间，圆角 4dp（见下面 PreeditLabel）。
        val inset = with(density) { 6.dp.roundToPx() }
        // 气泡位置只在模糊那里读（见 [PreeditBubbleBlurAt]）：这里读的话，气泡每键变宽都会让这一层连同弹窗再重组、再画一帧。
        PreeditBubbleBlurAt({ bubbleBounds.value?.let { IntRect(it.left, it.top + inset, it.right, it.bottom - inset) } },
            glass.blurRadiusDp, with(density) { 4.dp.toPx() }, hidden)
    }
    val origin = LocalPreeditOrigin.current
    val fontSp = PreeditStyle.FontSize.value
    val vertical = with(density) { 6.dp.roundToPx() }
    val edit: ((Int?) -> Unit)? = onEdit?.let { open -> { letters: Int? ->
        // 编辑条从气泡的底色块处渐渐变长（用户 11-21：原来的样式只要逐渐变长）。
        origin?.value = bubbleBounds.value?.let {
            PreeditOrigin(IntRect(it.left, it.top + vertical, it.right, it.bottom - vertical), bubbleColor, fontSp)
        }
        open(letters)
    } }
    ImeChildWindow(positionProvider, preeditWindowFlags(hidden), hidden) {
        // 弹窗里的 dp 按弹窗自己的 density：像素宽在这里换，不用外面候选栏（可能放大过）的 dp。
        val popupDensity = LocalDensity.current
        val maxWidth = rootWidthPx()?.let { px -> with(popupDensity) { (px - 2 * margin).coerceAtLeast(0).toDp() } }
            ?: (screenWidth - 16.dp)
        PreeditStableWindow(align, with(popupDensity) { maxWidth.roundToPx() },
            with(popupDensity) { PREEDIT_WINDOW_STEP.roundToPx() }, labelRect) {
            PreeditLabel(text, visuals, edit.takeUnless { hidden }, Modifier.widthIn(max = maxWidth)
                .heightIn(min = 44.dp).padding(vertical = 6.dp).then(if (hidden) HiddenPreeditBubble else Modifier),
                solidBackground = bubbleColor, maxLines = PREEDIT_BUBBLE_MAX_LINES, hidden = hidden)
        }
    }
}

/** 拼音气泡弹窗按这么宽一档一档放宽（见 [PreeditStableWindow]）。 */
private val PREEDIT_WINDOW_STEP = 64.dp

/**
 * 拼音气泡的弹窗不跟着每个字母改大小（12-13 平板 1.16.11 实测）：Compose 的 Popup 内容一变大小、甚至只是重新排版，
 * 就调一次 WindowManager.updateViewLayout，打 1000 键弹窗重排 2990 次、模糊底窗 1155 次；改成「编码显示在输入框」后
 * 每键 CyIME 少 18 ms CPU、system_server 少 32 ms、surfaceflinger 少 11 ms，日志少 87%。
 *
 * 这里把弹窗定成一个固定大小（宽按 [stepPx] 一档档只放不收，最多 [maxWidthPx]；高按内容只放不收），气泡在里面按 [align] 靠左、居中或靠右摆，
 * 外面的 Box 用 propagateMinConstraints 把固定大小传进来：字母变了只在这一层里重排，不再往上叫整个弹窗重新布局，
 * 也就不再每键动窗口。超过这一档时才放宽一次（那一帧气泡右边可能被切一下，下一帧放宽）。
 * 编码清空（[PreeditLabel] hidden）时窗口照旧留着、透明且不接触摸，下一个词接着用。
 * [labelRect] 写气泡在弹窗里的位置和大小，模糊底窗、编辑条按它算。
 */
@Composable
private fun PreeditStableWindow(align: String, maxWidthPx: Int, stepPx: Int,
    labelRect: androidx.compose.runtime.MutableState<IntRect?>, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    var windowWidth by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var windowHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val fixed = windowWidth > 0 && windowHeight > 0
    Box(if (fixed) with(density) { Modifier.size(windowWidth.toDp(), windowHeight.toDp()) } else Modifier,
        propagateMinConstraints = true) {
        androidx.compose.ui.layout.Layout(content) { measurables, constraints ->
            val child = measurables.firstOrNull()?.measure(androidx.compose.ui.unit.Constraints(
                maxWidth = maxOf(maxWidthPx, 1),
                maxHeight = if (constraints.hasBoundedHeight) maxOf(constraints.maxHeight, windowHeight, 1)
                    else androidx.compose.ui.unit.Constraints.Infinity))
            val childWidth = child?.width ?: 0
            val childHeight = child?.height ?: 0
            val width = if (constraints.hasFixedWidth) constraints.maxWidth else childWidth
            val height = if (constraints.hasFixedHeight) constraints.maxHeight else childHeight
            layout(width, height) {
                val x = when (align) {
                    SettingsPreferences.PREEDIT_ALIGN_CENTER -> (width - childWidth) / 2
                    SettingsPreferences.PREEDIT_ALIGN_RIGHT -> width - childWidth
                    else -> 0
                }.coerceAtLeast(0)
                val y = (height - childHeight).coerceAtLeast(0)
                child?.place(x, y)
                val placed = IntRect(IntOffset(x, y), IntSize(childWidth, childHeight))
                if (labelRect.value != placed) labelRect.value = placed
                // 只放不收：比现在这档宽、高才放宽，下一帧窗口换成新的大小。
                if (childWidth > 1 && childHeight > 1) {
                    val wanted = ((childWidth + stepPx - 1) / stepPx * stepPx).coerceAtMost(maxOf(maxWidthPx, childWidth))
                    if (wanted > windowWidth) windowWidth = wanted
                    if (childHeight > windowHeight) windowHeight = childHeight
                }
            }
        }
    }
}

/**
 * 贴在键盘边框上的拼音（11-20 起）：和键盘同色，底边正好贴在候选栏顶上（键盘边框外），键盘本身不动、不加高。
 * 整块都能点开拼音编辑，点开是和气泡一样的原来那条编辑条，从这里渐渐长大（11-21）。三种样子（用户 11-21「总共 4 种样式」，另一种是气泡）：
 * - [SettingsPreferences.PREEDIT_STYLE_LINE] 圆角小签：高 26dp、16sp，宽度跟拼音走；
 * - [SettingsPreferences.PREEDIT_STYLE_BLOCK] 贴边方块：直角，高 36dp，字和气泡一样大；
 * - [SettingsPreferences.PREEDIT_STYLE_STRIP] 顶上一行：和键盘卡片一样宽、上两角跟卡片同一圆角，像键盘往上多出一行，拼音在行里按 [align] 摆。
 * 小签和方块按 [align] 靠左、居中或靠右。靠左、靠右时贴死键盘卡片边缘，贴边那一角是直角，卡片在它下面的那个圆角用同色补平
 * （他：「贴边就要处理圆角，不能圆角又露出来，上面再放一个标签会很丑」）；顶上一行两边都补。
 */
@Composable
private fun PreeditTab(text: androidx.compose.ui.text.AnnotatedString, textColor: Color, color: Color,
    style: String, align: String, barPadding: androidx.compose.ui.unit.Dp, cardCorner: androidx.compose.ui.unit.Dp,
    cardWidth: androidx.compose.ui.unit.Dp, onEdit: ((Int?) -> Unit)?, hidden: Boolean, corrected: Boolean) {
    val density = LocalDensity.current
    val screenWidth = (LocalConfiguration.current.screenWidthDp / LocalCandidateBarScale.current).dp
    val tabBounds = remember { mutableStateOf<IntRect?>(null) }
    val strip = style == SettingsPreferences.PREEDIT_STYLE_STRIP
    val block = style == SettingsPreferences.PREEDIT_STYLE_BLOCK
    val left = align == SettingsPreferences.PREEDIT_ALIGN_LEFT
    val right = align == SettingsPreferences.PREEDIT_ALIGN_RIGHT
    // 挂在候选栏内边距里面：往外退回内边距才是键盘卡片的边缘。
    val shift = with(density) { barPadding.roundToPx() }
    // 贴边时在下面补卡片圆角的缺口；这一块伸进栏顶下面，本身的底边仍正好贴着栏顶。
    val fillLeft = cardCorner > 0.dp && (strip || left)
    val fillRight = cardCorner > 0.dp && (strip || right)
    // 弹窗里用的是屏幕本来的 density，不是候选栏放大后的（平板上候选栏放大 1.18 倍时，整行按放大后的 dp 换回去
    // 只剩 85% 宽，右边停在 ▾ 左边，11-22 平板 105 实测）。卡片宽、卡片圆角先在这里换成像素，进弹窗再按弹窗的 density 换回 dp。
    val cardCornerPx = with(density) { cardCorner.toPx() }
    val stripWidthPx = with(density) { (if (cardWidth > 0.dp) cardWidth else screenWidth).toPx() }
    val notch = if (fillLeft || fillRight) cardCornerPx.roundToInt() else 0
    // 开着翻译栏、工具面板时贴在它们顶上（键盘最上沿），不压住它们（见 [LocalPreeditPopupLiftPx]）。
    val lift = LocalPreeditPopupLiftPx.current
    val positionProvider = remember(strip, align, shift, notch, lift) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val tabHeight = popupContentSize.height - notch
                val x = when {
                    strip || left -> anchorBounds.left - shift
                    right -> anchorBounds.right + shift - popupContentSize.width
                    else -> anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
                }
                return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                    (anchorBounds.top - lift - tabHeight).coerceIn(0,
                        (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
                    .also { offset ->
                        val bounds = IntRect(offset, IntSize(popupContentSize.width, tabHeight))
                        if (tabBounds.value != bounds) tabBounds.value = bounds
                    }
            }
        }
    }
    val platformDensity = LocalContext.current.resources.displayMetrics.density
    // 键盘上的标签不描边（11-28 他：「键盘都没有白色边框你凭什么给他加白色边框」）；
    // 设置里的图例照旧描边分出三种形状（11-21「有什么区别?」）。
    val glass = LocalKeyboardInputPreferences.current.frostedGlass.normalized()
    if (floatingPreeditBlurBehind(glass)) {
        val baseCornerPx = if (strip) cardCornerPx else if (block) 0f else 8f * platformDensity
        val startPx = if (strip || !left) baseCornerPx else 0f
        val endPx = if (strip || !right) baseCornerPx else 0f
        val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
        val topLeftPx = if (isRtl) endPx else startPx
        val topRightPx = if (isRtl) startPx else endPx
        // 底边紧贴候选栏，下两角必须为 0f 直角，与候选栏顶边无缝拼接不留未模糊圆角缺口。
        PreeditBubbleBlurAt(
            { tabBounds.value }, glass.blurRadiusDp, baseCornerPx, hidden,
            cornerRadiiPx = floatArrayOf(topLeftPx, topLeftPx, topRightPx, topRightPx, 0f, 0f, 0f, 0f),
        )
    }
    val sizeSp = (if (block) 18f else PREEDIT_TAB_TEXT_SP) * LocalCandidateSizeFactor.current
    val size = sizeSp.sp
    val height = if (block) PREEDIT_BLOCK_HEIGHT else PREEDIT_TAB_HEIGHT
    val origin = LocalPreeditOrigin.current
    val tap = remember { PreeditTapPoint() }
    val slop = with(density) { PreeditTapSlop.toPx() }
    val edit: (() -> Unit)? = onEdit?.let { open -> {
        // 记下拼音在哪、什么底色字号，编辑条从这里渐渐长成原来的样子。
        origin?.value = tabBounds.value?.let { PreeditOrigin(it, color, sizeSp) }
        // 点在哪个字母后面，打开后光标就在哪（纠错读音对不上打的字母，光标照旧）。
        open(if (corrected) null else tap.lettersBefore(slop))
    } }
    ImeChildWindow(positionProvider, preeditWindowFlags(hidden), hidden) {
        val popupDensity = LocalDensity.current
        val stripWidth = with(popupDensity) { stripWidthPx.toDp() }
        val notchDp = with(popupDensity) { notch.toDp() }
        val popupScreenWidth = LocalConfiguration.current.screenWidthDp.dp
        val corner = when {
            strip -> with(popupDensity) { cardCornerPx.toDp() }
            block -> 0.dp
            else -> 8.dp
        }
        val startCorner = if (strip || !left) corner else 0.dp
        val endCorner = if (strip || !right) corner else 0.dp
        val shape = RoundedCornerShape(topStart = startCorner, topEnd = endCorner)
        // 清空后透明的那几帧要整块透明：透明层放在最外面。以前放在底色、描边之后，只把字藏了，底色和描边照画，
        // 拼音一空小签缩成最小宽度的空壳；窗口拆掉时系统又拿这一帧放约半秒的退出动画（11-23 他：上屏、清空后
        // 「先清空内容、标签还在、最小宽度，等一会才消失」）。
        Column(Modifier.then(if (hidden) HiddenPreeditBubble else Modifier),
            horizontalAlignment = if (right && !strip) Alignment.End else Alignment.Start) {
        Box(Modifier.then(if (strip) Modifier.width(stripWidth) else Modifier.widthIn(max = popupScreenWidth))
            .heightIn(min = height).clip(shape).background(color)
            .then(if (edit != null && !hidden) tap.record().clickable(role = Role.Button, onClickLabel = "编辑拼音", onClick = edit) else Modifier)
            // 藏起来（窗口留着等下一个词）时不挂标签：清空语义只管合并树，不合并的树里子节点照样在，测试和无障碍要当小签已经没了。
            .padding(horizontal = if (strip) 12.dp else 8.dp).then(if (hidden) Modifier else Modifier.testTag("preedit-tab"))
            .semantics { if (!hidden) tabBounds.value?.let { this[PreeditPopupBoundsKey] = it } },
            contentAlignment = when {
                !strip || left -> Alignment.CenterStart
                right -> Alignment.CenterEnd
                else -> Alignment.Center
            }) {
            // 笔画编码自己画，粗细、大小统一（11-23，见 StrokeGlyphInline.kt）。
            Text(text.withDrawnStrokes(LocalStrokeGlyphDrawing.current), color = textColor, fontSize = size, maxLines = 1, softWrap = false,
                // 长句只露出正在打的结尾。
                overflow = TextOverflow.StartEllipsis, inlineContent = strokeInlineContent(textColor), onTextLayout = tap::layout,
                modifier = tap.textModifier().then(if (hidden) Modifier
                    else Modifier.testTag(if (corrected) "preedit-tab-correction" else "preedit-tab-text")))
        }
        if (notchDp > 0.dp) {
            if (strip) Row(Modifier.width(stripWidth)) {
                PreeditTabCornerFill(notchDp, color, mirrored = false)
                Spacer(Modifier.weight(1f))
                PreeditTabCornerFill(notchDp, color, mirrored = true)
            } else PreeditTabCornerFill(notchDp, color, mirrored = right)
        }
        }
    }
}

internal const val PREEDIT_TAB_OUTLINE_ALPHA = 0.28f

/** 沿上边和两侧描 1dp 细线，上两角按 [startCorner]/[endCorner] 的圆角走；底边接着键盘，不描。 */
internal fun Modifier.preeditTabOutline(color: Color, startCorner: androidx.compose.ui.unit.Dp,
    endCorner: androidx.compose.ui.unit.Dp): Modifier = drawWithContent {
    drawContent()
    val stroke = 1.dp.toPx()
    val half = stroke / 2f
    val w = size.width
    val h = size.height
    val r1 = startCorner.toPx().coerceAtMost(minOf(w, h) / 2f)
    val r2 = endCorner.toPx().coerceAtMost(minOf(w, h) / 2f)
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(half, h)
        if (r1 > 0f) {
            lineTo(half, r1)
            arcTo(androidx.compose.ui.geometry.Rect(half, half, half + 2f * (r1 - half), half + 2f * (r1 - half)), 180f, 90f, false)
        } else lineTo(half, half)
        if (r2 > 0f) {
            lineTo(w - r2, half)
            arcTo(androidx.compose.ui.geometry.Rect(w - half - 2f * (r2 - half), half, w - half, half + 2f * (r2 - half)), 270f, 90f, false)
        } else lineTo(w - half, half)
        lineTo(w - half, h)
    }
    drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
}

/**
 * 小签贴死卡片边缘时，卡片上角的圆角在小签下面留出的缺口，用小签同色补上：只补圆弧外那一块，半透明时不和卡片叠色。
 * [mirrored] 为 false 补左上角（小签靠左），true 补右上角（小签靠右）。
 */
@Composable
internal fun PreeditTabCornerFill(radius: androidx.compose.ui.unit.Dp, color: Color, mirrored: Boolean,
    modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier.size(radius).testTag("preedit-tab-corner-fill")) {
        val w = size.width
        val h = size.height
        val notch = androidx.compose.ui.graphics.Path().apply {
            if (!mirrored) {
                // 圆心在右下 (w, h)：从左上角沿上边到 (w, 0)，顺着圆弧逆时针回到 (0, h)。
                moveTo(0f, 0f)
                lineTo(w, 0f)
                arcTo(androidx.compose.ui.geometry.Rect(0f, 0f, 2 * w, 2 * h), 270f, -90f, false)
            } else {
                // 圆心在左下 (0, h)：从右上角沿上边到 (0, 0)，顺着圆弧顺时针到 (w, h)。
                moveTo(w, 0f)
                lineTo(0f, 0f)
                arcTo(androidx.compose.ui.geometry.Rect(-w, 0f, w, 2 * h), 270f, 90f, false)
            }
            close()
        }
        drawPath(notch, color)
    }
}

/**
 * 小签和拼音编辑条在键盘窗口里的位置（像素，和候选栏、键盘节点的 boundsInWindow 同一坐标）。
 * 它们是单独的弹窗，节点自己的 boundsInWindow 是弹窗里的坐标，测试要用这个和候选栏、键盘比位置。
 */
internal val PreeditPopupBoundsKey = androidx.compose.ui.semantics.SemanticsPropertyKey<IntRect>("PreeditPopupBounds")

/** 小签的底色：键盘面板的底色、不透明，看上去是键盘往上长出来的一块；开玻璃时与候选栏条带同色同不透明度，连接处无深浅割裂。 */
@Composable
internal fun preeditTabColor(fallbackSurface: Color): Color {
    val root = LocalView.current.rootView
    val shared = com.kingzcheung.xime.ui.theme.LocalSharedKeyboardBackdrop.current?.takeIf { it.windowRoot === root }
    val surface = (shared?.fallback ?: com.kingzcheung.xime.ui.theme.LocalMaterialPalette.current?.surface ?: fallbackSurface)
        .copy(alpha = 1f)
    val glass = LocalKeyboardInputPreferences.current.frostedGlass
    return if (glass.enabled) surface.copy(alpha = frostedCandidateStripOpacity(glass, shared?.opacity))
        else preeditBubbleColor(surface, Color.Unspecified, blurBehind = false)
}

/**
 * 拼音气泡是单独的 Popup 小窗口。窗口一拆，系统会拿它最后一帧放退出动画：先往下沉一小段，约半秒才没
 * （用户 11-06 转来的反馈）；开窗口又要等系统加窗口、建画面。所以编码清空时只把气泡画成全透明、不接触摸
 * （整窗透明度也设 0，不然系统会吃掉点在它底下应用上的触摸，见 [ImeChildWindow]），
 * 连打时复用，停顿后拆掉透明窗口。退出动画播的是空白。位置、底色、不透明度都不变。
 */
@Composable
internal fun PreeditBubbleHost(visible: Boolean, bubble: @Composable (hidden: Boolean) -> Unit) {
    // 编辑剪贴板、常用语的窗口开在候选栏正上方。同一层的窗口后开的在上面：留着复用的气泡窗口比它早开，
    // 接着打的拼音就一直压在它底下看不见（#1182，1.16.12 起）。它一开就换新的气泡窗口。
    androidx.compose.runtime.key(LocalPreeditBelowWindow.current) { ReusedPreeditBubble(visible, bubble) }
}

/** 候选栏上方正开着的编辑窗口（哪一条）；没开时为 null。见 [PreeditBubbleHost]。 */
internal val LocalPreeditBelowWindow = androidx.compose.runtime.compositionLocalOf<Any?> { null }

@Composable
private fun ReusedPreeditBubble(visible: Boolean, bubble: @Composable (hidden: Boolean) -> Unit) {
    // 透明窗口不能一直留着（占着一个系统窗口）；但 500 ms 太短，词和词之间稍一停顿窗口就拆了，
    // 下个词的第一个字母又要等系统新开窗口（撤回了 12-02 fb7141e95 的效果）。留 [PREEDIT_WINDOW_KEEP_MS]：
    // 连着打字时一直复用，真停下来才拆。再次输入时离开这个分支，自动取消上一个词的延迟释放。
    var windowOpen by remember { mutableStateOf(false) }
    if (visible) {
        SideEffect { windowOpen = true }
    } else if (windowOpen) {
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(PREEDIT_WINDOW_KEEP_MS)
            windowOpen = false
        }
    }
    if (visible || windowOpen) bubble(!visible)
}

/** 编码清空后透明气泡窗口留多久等下一个词（兼顾连打复用与两秒内停顿不断窗）。 */
internal const val PREEDIT_WINDOW_KEEP_MS = 5_000L

/**
 * 拼音气泡、小签的浮窗 flags（窗口见 [ImeChildWindow]）：不抢焦点；藏起来（透明、留着窗口等下一个词）时也不接触摸，
 * 点到那块的手指照常落到应用上（整窗透明度同时设 0，见 [ImeChildWindow]）。改 flags 不换窗口，只更新窗口参数。
 * [clipped] = false 时可以超出屏幕可见区（悬浮键盘转过时的气泡）。
 */
internal fun preeditWindowFlags(hidden: Boolean, clipped: Boolean = true): Int {
    var flags = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_IGNORE_CHEEK_PRESSES
    if (!clipped) flags = flags or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    if (hidden) flags = flags or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    return flags
}

/** 透明且没有语义节点：测试和无障碍都当气泡已经没了。 */
private val HiddenPreeditBubble = Modifier.alpha(0f).clearAndSetSemantics {}

/** 半透明拼音底色上的字要不要垫光晕：实底或没有底色时不垫。 */
internal fun floatingPreeditHalo(text: Color, background: Color?): GlassTextHalo? =
    background?.takeIf { it.alpha < 1f }?.let { glassTextHalo(listOf(text), it.copy(alpha = 1f), it.alpha) }

/** 拼音气泡最多排几行；再长就在气泡里上下滚，始终露出光标所在的那行（没有光标时露出最后一行）。 */
private const val PREEDIT_BUBBLE_MAX_LINES = 3

/**
 * 拼音气泡的底色：按键颜色叠在键盘底色上、不透明，和键盘上的按键一个样（用户 10-31：原来是按键色再打六折，
 * 应用画面在气泡后面时拼音看不清；三星、Gboard 的气泡都是实底）。开着玻璃、气泡下面垫了实时模糊时最多 0.9。
 * [opacity] 是设置里的「拼音气泡不透明度」（默认 1，喜欢透的可以调低，用户 11-01）。
 */
internal fun preeditBubbleColor(surface: Color, key: Color, blurBehind: Boolean, opacity: Float = 1f): Color {
    val base = surface.copy(alpha = 1f)
    val solid = if (key == Color.Unspecified || key.alpha == 0f) base
        else key.compositeOver(base).copy(alpha = 1f)
    val alpha = opacity.coerceIn(0f, 1f).let { if (blurBehind) minOf(it, PREEDIT_BUBBLE_GLASS_ALPHA) else it }
    return solid.copy(alpha = alpha)
}

internal const val PREEDIT_BUBBLE_GLASS_ALPHA = 0.9f

/** 开着玻璃且模糊半径够大时，浮在应用上的拼音气泡、拼音编辑条下面都垫一块实时模糊。 */
internal fun floatingPreeditBlurBehind(glass: com.kingzcheung.xime.settings.FrostedGlassConfig): Boolean =
    glass.normalized().let { it.enabled && it.blurRadiusDp >= 1f }

/**
 * 浮在应用上面的拼音底色：键盘上方的拼音气泡和点开后的拼音编辑条用同一个颜色、同一个不透明度
 * （设置里的「拼音气泡不透明度」，默认 80%），点拼音编辑时不会从实底忽然变透（用户 11-16）。
 */
@Composable
internal fun floatingPreeditColor(surface: Color, key: Color): Color {
    val prefs = LocalKeyboardInputPreferences.current
    return preeditBubbleColor(surface, key, floatingPreeditBlurBehind(prefs.frostedGlass), prefs.preeditBubbleOpacity)
}

/**
 * 编码清空、气泡变透明的那几帧里模糊窗口的透明度。模糊也是单独的小窗口，原来这一刻就拆掉，
 * 系统拿它最后一帧放退出动画，模糊比拼音晚一拍才没（用户 11-08 转来的反馈）。现在同一帧调成全透明，
 * 跟气泡窗口一起拆，退出动画播的也是空白。
 */
internal fun preeditBubbleBlurAlpha(hidden: Boolean): Float = if (hidden) 0f else 1f

/**
 * Compose [Popup] 的 [PopupPositionProvider] 按宿主 `getWindowVisibleDisplayFrame` 计算 `anchorBounds`，
 * 返回值本身已经是输入法窗口内坐标，与去掉 `FLAG_LAYOUT_IN_SCREEN` 的 [com.kingzcheung.xime.service.ImeGlassBlurWindow] 同一坐标系。
 * 用 `view.getLocationInWindow` 记录测量时的锚点：状态栏显隐使窗口上沿伸缩、Compose 尚未重排的那一帧，
 * [com.kingzcheung.xime.service.blurAnchorShift] 按同一窗口内位移同步挪动模糊窗，绝不能再减一次 `getLocationOnScreen` 状态栏高度。
 */
internal fun popupWindowBounds(popupWindowBounds: IntRect): IntRect = popupWindowBounds

/** 拼音气泡下面的实时模糊：和键盘卡片的玻璃同一种子窗口，放在输入法窗口下面，只模糊气泡那一块应用画面。 */
@Composable
internal fun PreeditBubbleBlur(
    region: IntRect?,
    blurRadiusDp: Float,
    cornerRadiusPx: Float,
    hidden: Boolean = false,
    cornerRadiiPx: FloatArray? = null,
) {
    val current = androidx.compose.runtime.rememberUpdatedState(region)
    PreeditBubbleBlurAt({ current.value }, blurRadiusDp, cornerRadiusPx, hidden, cornerRadiiPx)
}

/**
 * 同 [PreeditBubbleBlur]，位置给成一个读状态的函数，只在这里读：位置变了直接挪模糊窗，不让调用的那一层重组。
 * 12-14 平板 1.16.12 实测：气泡位置（labelRect/tabBounds）在弹窗排版时写，原来在气泡外层组合里读，
 * 每按一键外层（键盘窗口里的候选栏那一块）和气泡弹窗都要再重组、再画一帧。
 */
@Composable
internal fun PreeditBubbleBlurAt(
    region: () -> IntRect?,
    blurRadiusDp: Float,
    cornerRadiusPx: Float,
    hidden: Boolean = false,
    cornerRadiiPx: FloatArray? = null,
) {
    val view = LocalView.current
    val rootView = view.rootView
    val context = LocalContext.current
    // 模糊半径按屏幕真实密度算，和键盘卡片那块一样；候选栏放大只放大气泡，不改模糊强度。
    val radiusPx = (blurRadiusDp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    val blur = remember(view, rootView) {
        com.kingzcheung.xime.service.ImeGlassBlurWindow(
            context,
            "preedit-bubble",
            anchorOrigin = {
                if (!view.isAttachedToWindow) null else {
                    val loc = IntArray(2)
                    view.getLocationInWindow(loc)
                    IntOffset(loc[0], loc[1])
                }
            },
        ) { rootView }
    }
    DisposableEffect(blur) {
        blur.setVisible(true)
        onDispose { blur.dispose() }
    }
    fun place(area: IntRect?) {
        val loc = IntArray(2)
        val attached = view.isAttachedToWindow
        if (attached) view.getLocationInWindow(loc)
        val windowBounds = area?.let(::popupWindowBounds)
        val windowRect = windowBounds?.let { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
        val measuredAt = if (attached && windowRect != null) IntOffset(loc[0], loc[1]) else null
        blur.setRegion(windowRect, measuredAt)
    }
    SideEffect {
        blur.setOpacity(preeditBubbleBlurAlpha(hidden))
        blur.configure(true, radiusPx, cornerRadiusPx, cornerRadiiPx)
        // 第一次和透明度、半径变了时照原样按当前位置摆一次；之后位置变了由下面的收集接着挪。
        place(region())
    }
    val currentRegion = androidx.compose.runtime.rememberUpdatedState(region)
    LaunchedEffect(blur) {
        androidx.compose.runtime.snapshotFlow { currentRegion.value() }.collect { place(it) }
    }
}

/**
 * 悬浮键盘转过时的拼音气泡：仍贴在候选栏左上方，但跟键盘一起倾斜。
 * Popup 的锚点是转过后的候选栏原点，气泡中心按同一角度转到窗口坐标；窗口取转后的外接框，里面再把气泡转过去。
 */
@Composable
private fun RotatedPreeditPreview(text: String, visuals: CandidateBarVisuals, onEdit: ((Int?) -> Unit)?,
    rotation: Float, gap: Int, screenWidth: androidx.compose.ui.unit.Dp, bubbleColor: Color,
    labelModifier: Modifier = Modifier, hidden: Boolean = false) {
    val labelSize = remember { IntArray(2) }
    val positionProvider = remember(rotation, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val (cx, cy) = rotatePoint(labelSize[0] / 2f, -(labelSize[1] / 2f + gap), 0f, 0f, rotation)
                return IntOffset((anchorBounds.left + cx - popupContentSize.width / 2f).roundToInt(),
                    (anchorBounds.top + cy - popupContentSize.height / 2f).roundToInt())
            }
        }
    }
    ImeChildWindow(positionProvider, preeditWindowFlags(hidden, clipped = false), hidden) {
        Box(Modifier.layout { measurable, _ ->
            val placeable = measurable.measure(androidx.compose.ui.unit.Constraints())
            labelSize[0] = placeable.width
            labelSize[1] = placeable.height
            val c = kotlin.math.abs(kotlin.math.cos(Math.toRadians(rotation.toDouble()))).toFloat()
            val s = kotlin.math.abs(kotlin.math.sin(Math.toRadians(rotation.toDouble()))).toFloat()
            val boxWidth = kotlin.math.ceil(placeable.width * c + placeable.height * s).toInt().coerceAtLeast(1)
            val boxHeight = kotlin.math.ceil(placeable.width * s + placeable.height * c).toInt().coerceAtLeast(1)
            layout(boxWidth, boxHeight) {
                placeable.placeWithLayer((boxWidth - placeable.width) / 2, (boxHeight - placeable.height) / 2) {
                    rotationZ = rotation
                }
            }
        }) {
            PreeditLabel(text, visuals, onEdit, Modifier.widthIn(max = screenWidth - 16.dp)
                .heightIn(min = 44.dp).padding(vertical = 6.dp).then(labelModifier),
                solidBackground = bubbleColor, maxLines = PREEDIT_BUBBLE_MAX_LINES, hidden = hidden)
        }
    }
}

private const val CARET_HALF_PERIOD_MS = 530L

/** 没有编辑光标的普通组词、透明的备用气泡和收起的键盘都不计时。回到词中按原节拍继续闪。 */
@Composable
internal fun preeditCaretAlpha(visible: Boolean): Float {
    val origin = remember { android.os.SystemClock.uptimeMillis() }
    if (!visible) return 1f
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var on by remember { mutableStateOf(true) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            val elapsed = android.os.SystemClock.uptimeMillis() - origin
            on = elapsed / CARET_HALF_PERIOD_MS % 2 == 0L
            kotlinx.coroutines.delay(CARET_HALF_PERIOD_MS - elapsed % CARET_HALF_PERIOD_MS)
            while (true) {
                on = !on
                kotlinx.coroutines.delay(CARET_HALF_PERIOD_MS)
            }
        }
    }
    return if (on) 1f else 0f
}

/** Shared by the screen keyboard preview and the hardware caret surface. */
@Composable
internal fun PreeditLabel(text: String, visuals: CandidateBarVisuals,
    /** 点拼音打开编辑；参数是点在第几个字母后面（算不出来是 null）。 */
    onEdit: ((Int?) -> Unit)? = null,
    modifier: Modifier = Modifier, followTextTail: Boolean = false,
    /** 键盘上方的拼音气泡：给了就用这个实底（不再打折），字色按它调到看得清。 */
    solidBackground: Color? = null,
    /** 大于 1 时放不下就折行，最多这么多行，再多在里面上下滚。 */
    maxLines: Int = 1, hidden: Boolean = false) {
    // 窗口等待复用期间已不可见：跳过滚动状态、文本排版与字符测量，只绘制最小透明占位以减少 RenderThread 开销。
    if (hidden) {
        Spacer(modifier.size(1.dp))
        return
    }
    val scrollState = rememberScrollState()
    // The input preview must expose newly typed syllables once it reaches the available width.
    // A manual scroll remains untouched until the text or viewport changes.
    LaunchedEffect(text, followTextTail, scrollState.maxValue) {
        if (followTextTail && scrollState.maxValue != Int.MAX_VALUE) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }
    val themeLook = com.kingzcheung.xime.ui.theme.currentThemeLook()
    val pillPreedit = themeLook?.candidatePillShape == true
    val background = if (visuals.preeditBackgroundColor != Color.Unspecified) visuals.preeditBackgroundColor
        else if (visuals.textColor.luminance() > 0.5f) Color(0xFF2D2F31) else Color(0xFFFAFAFA)
    val surface = solidBackground?.let {
        Modifier.heightIn(min = PreeditStyle.SurfaceHeight)
            .clip(RoundedCornerShape(if (pillPreedit) 12.dp else 4.dp))
            .background(it)
            .padding(horizontal = if (pillPreedit) 12.dp else 8.dp)
    } ?: Modifier.preeditSurface(background)
    val basePreeditText = if (pillPreedit && visuals.selectedTextColor != Color.Unspecified) visuals.selectedTextColor else visuals.textColor
    val textColor = solidBackground?.let { readableThemeText(basePreeditText, it.copy(alpha = 1f)) }
        ?: basePreeditText.copy(alpha = if (visuals.opaqueComments) 1f else 0.9f)
    // 半透明的气泡：后面是白是黑都按最坏情况算，拼音不够 4.5:1 时垫和候选栏玻璃同一种柔光托底。
    val halo = remember(textColor, solidBackground) { floatingPreeditHalo(textColor, solidBackground) }
    val tap = remember { PreeditTapPoint() }
    val slop = with(LocalDensity.current) { PreeditTapSlop.toPx() }
    Box(modifier.then(surface).glassTextHalo(halo)
        .testTag("candidate-preedit")
        .then(if (onEdit != null) tap.record().clickable(role = Role.Button,
            onClickLabel = "编辑拼音", onClick = { onEdit(tap.lettersBefore(slop)) }) else Modifier),
        contentAlignment = Alignment.CenterStart) {
        // 编码已区分自动分割（空格）和手动分词号（'），九键见 t9MarkedPreedit、字母键盘见 editablePreeditText；
        // 气泡里不要再合并成同一种符号（用户 12-06）。
        val shownText = text
        val caret = com.kingzcheung.xime.service.PREEDIT_CARET in shownText
        val caretAlpha = preeditCaretAlpha(caret)
        // 折行时在隔音符后面垫零宽空格：tou'ming'du 整串没有空格，不垫就只能从音节中间断开。
        val displayText = if (maxLines > 1 && '\'' in shownText) shownText.replace("'", "'\u200B") else shownText
        val selection = LocalSentenceSelection.current.value
        val toneText = LocalPreeditToneText.current
        val drawStrokes = LocalStrokeGlyphDrawing.current
        val annotated = if (!caret && selection == null && toneText == null && !drawStrokes) {
            androidx.compose.ui.text.AnnotatedString(displayText)
        } else {
            val plainAnnotated = sentenceSelectionText(displayText, selection, visuals.accentColor,
                preeditWithCaret(displayText, visuals.accentColor, textColor, visuals.selectedTextColor, caretAlpha))
            (toneText?.let { plainAnnotated.withSameLengthText(it) } ?: plainAnnotated)
                .withDrawnStrokes(drawStrokes)
        }
        val strokeContent = strokeInlineContent(textColor)
        val textStyle = LocalTextStyle.current.copy(shadow = visuals.textShadow)
        if (maxLines <= 1) {
            Text(annotated, color = textColor, fontSize = PreeditStyle.FontSize, maxLines = 1,
                softWrap = false, style = textStyle, inlineContent = strokeContent, onTextLayout = tap::layout,
                modifier = Modifier.horizontalScroll(scrollState).then(tap.textModifier()).testTag("candidate-preedit-text"))
        } else {
            // 长拼音折成几行，不再一行横穿整个应用、后半截被切掉（用户 10-31 截图）。
            val density = LocalDensity.current
            val lineHeight = PreeditStyle.FontSize * 1.35f
            val viewportPx = with(density) { (lineHeight * maxLines).roundToPx() }
            val lines = rememberScrollState()
            var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
            if (lines.maxValue > 0 && lines.maxValue != Int.MAX_VALUE) {
                LaunchedEffect(displayText, layout, lines.maxValue) {
                    val result = layout ?: return@LaunchedEffect
                    val caretPos = displayText.indexOf(com.kingzcheung.xime.service.PREEDIT_CARET)
                    val target = if (caretPos < 0 || caretPos >= result.layoutInput.text.length) lines.maxValue else {
                        val line = result.getLineForOffset(caretPos)
                        val top = result.getLineTop(line).roundToInt()
                        val bottom = result.getLineBottom(line).roundToInt()
                        when {
                            top < lines.value -> top
                            bottom > lines.value + viewportPx -> bottom - viewportPx
                            else -> lines.value
                        }
                    }
                    lines.scrollTo(target.coerceIn(0, lines.maxValue))
                }
            }
            Text(annotated, color = textColor, fontSize = PreeditStyle.FontSize, lineHeight = lineHeight,
                softWrap = true, style = textStyle, inlineContent = strokeContent, onTextLayout = { layout = it; tap.layout(it) },
                modifier = Modifier.padding(vertical = 4.dp)
                    .heightIn(max = with(density) { viewportPx.toDp() })
                    .verticalScroll(lines).then(tap.textModifier()).testTag("candidate-preedit-text"))
        }
    }
}

/** 选中底色上一次对应的候选组和选中项；只是记录，不触发重组。 */
private class HighlightMove {
    var candidates: List<String>? = null
    var index = -1
    var animateNext = false
}

/** Layout history only; updating it after composition must not schedule another recomposition. */
private class CandidateStripViewport { var firstIndex: Int = 0 }

/** [completeCount] 个候选连同注释完整可读，展开页从它们之后接着排。
 * [tailPadding]：能滑的候选行末尾补的空白（像素），滑到最末时最后一屏也从一个完整的候选开始。 */
private class CandidateStripWindow(val split: CandidateWindowSplit, val completeCount: Int, val tailPadding: Int = 0,
    val glossBodyWidthAt: ((Int) -> Int?)? = null, val fits: Map<Int, CandidateFit> = emptyMap(),
    /** 能滑的那一行排前几个；只排一屏时比 all 少。 */
    val shownCount: Int = Int.MAX_VALUE)

/**
 * 一屏完整放得下几个（[enabled] 为假时返回全部个数）。按字宽估，不等排版。
 * 用在「候选滑到头回弹展开」打开时的联想行：再加栏尾露半截的那一个就是一屏，露全它就到头。
 */
@Composable
private fun rememberFirstScreenCount(texts: List<String>, enabled: Boolean, availablePx: Int,
    fontSize: androidx.compose.ui.unit.TextUnit, fontFamily: androidx.compose.ui.text.font.FontFamily,
    itemPadding: androidx.compose.ui.unit.Dp, spacing: androidx.compose.ui.unit.Dp, numbered: Boolean): Int {
    val density = LocalDensity.current
    val fontFamilyResolver = androidx.compose.ui.platform.LocalFontFamilyResolver.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val textWidths = remember(density, fontFamilyResolver, layoutDirection) {
        candidateTextWidths(density, fontFamilyResolver, layoutDirection)
    }
    return remember(texts, enabled, availablePx, fontSize, fontFamily, itemPadding, spacing, numbered, textWidths) {
        if (!enabled || texts.isEmpty()) texts.size else {
            val padding = with(density) { 2 * itemPadding.roundToPx() }
            val style = candidatePrimaryTextStyle(fontSize, fontFamily, FontWeight.Normal)
            val fitting = candidatePrefixCount(texts.size, availablePx, with(density) { spacing.roundToPx() }) { index ->
                val raw = candidateNumberedText(texts[index], index, numbered)
                val measuredWidth = if (ExtHanGlyphs.mayNeed(raw)) textWidths.of(ExtHanGlyphs.styled(raw), style)
                    else textWidths.of(raw, style)
                measuredWidth + padding
            }
            fitting.coerceAtMost(texts.size)
        }
    }
}

/**
 * 比整条候选栏还宽的长候选（多为整句）怎么放下：先缩小字号，最小到原字号的 3/4；还放不下就缩到两行。
 * 两行也放不下的仍照旧一行，滑着看完。放得下的候选不受影响。[textWidth] 只在两行时用于折行。
 */
class CandidateFit(val fontSize: androidx.compose.ui.unit.TextUnit, val twoLines: Boolean,
    val textWidth: Int, val totalWidth: Int,
    /** 带着拼音注释（或纠错）怎么缩都放不下：这个候选不画注释，字本身缩字或折两行露全。拼音在拼音栏里还看得到。 */
    val hideSecondary: Boolean = false)

/** 两行时的行高（字号的倍数）。 */
private const val CANDIDATE_TWO_LINE_SPACING = 1.2f

/** 长候选一行缩字的下限（原字号的倍数）。 */
private const val CANDIDATE_SHRINK_FLOOR = 0.75f

/** 长候选缩到两行时字号的下限（原字号的倍数）：再小就照旧一行、滑着看。 */
private const val CANDIDATE_TWO_LINE_FLOOR = 0.6f

/** One measured row. Keyboard focus can move its window without changing candidate identities. */
@Composable
internal fun FixedCandidateStrip(
    candidates: List<String>, associations: List<String> = emptyList(), comments: List<String>, visuals: CandidateBarVisuals,
    callbacks: CandidateBarCallbacks, fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier = Modifier,
    highlightIndex: Int = 0,
    /** 只有联想（[candidates] 为空）时高亮第几个联想；-1 不高亮。不传就按 [highlightIndex] 规矩。 */
    associationHighlight: Int? = null,
    showNumberLabels: Boolean = false,
    itemSpacing: androidx.compose.ui.unit.Dp = 4.dp,
    /** 分体中缝（窗口横坐标）；候选先排左侧，越过中缝接着排右侧。 */
    gapWindowX: Pair<Float, Float>? = null,
    /** 能左右滑动看后面的候选；右边放不下的候选照常显示、被栏边裁掉，滑过去看全。分体中缝时不滑。 */
    scrollable: Boolean = false,
    /** 手指开始滑候选栏（展开着的话收起展开页，免得同一个候选出现两次）。 */
    onUserScroll: (() -> Unit)? = null,
    /** 滑到最后几个候选了（接着加载展开列表）。 */
    onNearEnd: (() -> Unit)? = null,
    /** 换了这个值（新的编码）就回到最前面。 */
    scrollKey: Any? = null,
    /** 每个候选左右的留白，见 [rememberCandidateItemPadding]。 */
    itemPadding: androidx.compose.ui.unit.Dp = CANDIDATE_ITEM_PADDING,
    /** 候选栏已按页面定好的注释显示方式（手写里「自动」按显示）；不传就按设置。 */
    commentMode: CandidateCommentMode? = null,
    commentsAreGlosses: Boolean = false,
    /**
     * 最右一个候选字放得下、只有释义被栏边裁掉时也算「显示了」（实体键盘按这个数分组翻页）。
     * 不算的话每画一次少报一个，下一组少给一个，一路缩到只剩一个（用户 11-19：开「拼音显示英文」只剩一个候选）。
     */
    glossEdgeCounts: Boolean = false,
    /**
     * 只排一屏（「候选滑到头回弹展开」打开时）：能滑的那一行只放一开始露出来的候选和栏尾露半截的那一个，
     * 露全它就滑到头了；一屏没排满时调 [onNearEnd] 接上后面的。
     */
    firstScreenOnly: Boolean = false,
) {
    // 首尾长候选连同注释会试十多种换行排版，候选列表局部更新时复用这些结果。
    val measurer = rememberTextMeasurer(cacheSize = 32)
    var stripOriginX by remember { mutableStateOf(Float.NaN) }
    val density = LocalDensity.current
    // 排窗口只要宽度：只算固有宽度、跨按键记着（见 CandidateTextWidths）；两行排版仍用 measurer。
    val fontFamilyResolver = androidx.compose.ui.platform.LocalFontFamilyResolver.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val textWidths = remember(density, fontFamilyResolver, layoutDirection) {
        candidateTextWidths(density, fontFamilyResolver, layoutDirection)
    }
    val inheritedTextStyle = LocalTextStyle.current
    val commentsAllowed = rememberCandidateCommentsAllowed().let { commentMode ?: it }
    // 选中底色由整条统一画，换选中的候选时从旧候选滑到新候选（用户 10-21 选 1）；
    // 候选一变（打字、翻页）就直接落到新位置，打字时什么都不动。
    var stripRootOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var focusedBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // 滑动时选中的候选滑出了候选栏：底色先不画，滑回来再画。
    var focusedOnScreen by remember { mutableStateOf(true) }
    val highlightBox = remember { androidx.compose.animation.core.Animatable(androidx.compose.ui.geometry.Rect.Zero,
        androidx.compose.ui.geometry.Rect.VectorConverter) }
    var highlightShown by remember { mutableStateOf(false) }
    // 只有同一组候选里换了选中项才滑；在组合时记下，等新位置量出来再决定滑还是直接落。
    val highlightMove = remember { HighlightMove() }
    if (highlightMove.candidates != candidates) highlightMove.animateNext = false
    else if (highlightMove.index != highlightIndex) highlightMove.animateNext = true
    highlightMove.candidates = candidates
    highlightMove.index = highlightIndex
    // 位置只在这里读，不让候选栏因为量位置而多重组一次。
    androidx.compose.runtime.LaunchedEffect(highlightBox) {
        androidx.compose.runtime.snapshotFlow { focusedBounds }.collectLatest { target ->
            if (target == null) return@collectLatest
            if (highlightShown && highlightMove.animateNext) {
                highlightMove.animateNext = false
                highlightBox.animateTo(target, androidx.compose.animation.core.tween(CANDIDATE_SLIDE_MS * 2,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing))
            } else { highlightBox.snapTo(target); highlightShown = true }
        }
    }
    val stripLook = com.kingzcheung.xime.ui.theme.currentThemeLook()
    val stripPillHighlight = stripLook?.candidatePillShape == true
    val highlightFill = stripLook?.candidateSelectedFill(visuals.isDarkTheme) ?: visuals.accentColor.copy(alpha = 0.2f)
    val associationFocus = associationHighlight?.takeIf { candidates.isEmpty() }
    val highlightVisible = candidates.isNotEmpty() || associationFocus in associations.indices
    // 候选栏里这条铺满栏高（见 candidateGapTaps），候选照旧上下居中。
    BoxWithConstraints(modifier.clipToBounds().testTag("candidate-fixed-strip")
        .onGloballyPositioned { stripOriginX = it.positionInWindow().x; stripRootOrigin = it.boundsInRoot().topLeft }
        .drawBehind {
            val rect = highlightBox.value
            if (highlightShown && highlightVisible && focusedOnScreen && CandidateDropTargets.shared.hoveredBounds == null && rect.width > 0f) {
                val cr = if (stripPillHighlight) rect.height / 2f else 5.dp.toPx()
                drawRoundRect(highlightFill, rect.topLeft - stripRootOrigin, rect.size,
                    androidx.compose.ui.geometry.CornerRadius(cr))
            }
        }, contentAlignment = Alignment.CenterStart) {
        // 中缝在本条内的位置（像素）；未测到位置前按整条排。
        val localGap = gapWindowX?.takeUnless { stripOriginX.isNaN() }?.let { (l, r) ->
            val left = (l - stripOriginX).coerceIn(0f, constraints.maxWidth.toFloat())
            val right = (r - stripOriginX).coerceIn(left, constraints.maxWidth.toFloat())
            if (right - left >= 1f && left > 0f) left.toInt() to right.toInt() else null
        }
        val commentsShown = candidateCommentsVisible(maxWidth.value, density.fontScale, fontSize.value, commentsAllowed)
        val shownComments = if (commentsShown) comments else emptyList()
        val all = candidates + associations
        val focused = associationFocus?.takeIf { it in associations.indices }
            ?: highlightIndex.takeIf { it in candidates.indices } ?: 0
        // 画成选中的那一个（纯联想没有高亮时是 -1，一个都不标）。
        val selectedIndex = if (associationFocus != null && associationFocus !in associations.indices) -1 else focused
        val viewport = remember(candidates, shownComments) { CandidateStripViewport() }
        // 小图标、纠错和画出来的一样算进宽度，否则放不下的最后一个候选也算「显示了」，「下一项」移到它时被栏边切掉。
        val learnedCandidates = LocalLearnedCandidates.current
        val learnedPen = LocalLearnedMarkPen.current
        val correctedCandidates = shownCorrections(LocalCorrectedCandidates.current, commentsShown)
        val fullCorrectionScheme = LocalCorrectionFullScheme.current
        val twoLineHeight = LocalCandidateRowHeight.current - 4.dp
        val selectedWeight = LocalSelectedCandidateWeight.current
        val window = remember(selectedWeight, twoLineHeight, viewport, all, candidates.size, shownComments, commentsAreGlosses, scrollable, focused, selectedIndex, fontSize, density, measurer, textWidths, inheritedTextStyle, showNumberLabels, itemSpacing, itemPadding, constraints.maxWidth, AppFonts.candidateFontFamily, AppFonts.commentFontFamily, localGap, learnedCandidates, learnedPen, correctedCandidates, fullCorrectionScheme, firstScreenOnly) {
            fun weightAt(index: Int) = if (index == selectedIndex) selectedWeight else FontWeight.Normal
            val bodyWidths = HashMap<Int, Int>()
            fun bodyWidth(index: Int): Int = bodyWidths.getOrPut(index) {
                val numbered = index < candidates.size
                val text = candidateNumberedText(all[index], index, showNumberLabels && numbered)
                val style = candidatePrimaryTextStyle(fontSize, AppFonts.candidateFontFamily, weightAt(index))
                val primary = if (ExtHanGlyphs.mayNeed(text)) textWidths.of(ExtHanGlyphs.styled(text), style)
                    else textWidths.of(text, style)
                primary + with(density) { 2 * itemPadding.roundToPx() }
            }
            // 学习标记画在字后面，不往字里挪，量宽度时一样算上（[learnedMarkReservedPx]）。
            fun markWidth(index: Int, followed: Boolean): Int =
                if (index < candidates.size && all[index] in learnedCandidates)
                    with(density) { learnedMarkReservedPx(fontSize, learnedPen, itemPadding, followed) } else 0
            val fullWidths = HashMap<Int, Int>()
            fun widthAt(index: Int): Int = fullWidths.getOrPut(index) {
                val secondaryText = candidateSecondaryText(shownComments.getOrElse(index) { "" },
                    if (index < candidates.size) correctedCandidates[all[index]].orEmpty() else "", fullCorrectionScheme)
                val secondary = if (secondaryText.isEmpty()) 0 else textWidths.of(secondaryText,
                    inheritedTextStyle.merge(TextStyle(fontSize = (fontSize.value * 11f / 19f).sp,
                        fontWeight = FontWeight.Normal, fontFamily = AppFonts.commentFontFamily))) + with(density) { 3.dp.roundToPx() }
                bodyWidth(index) + markWidth(index, secondaryText.isNotEmpty()) + secondary
            }
            // 纠错标记和拼音仍要完整。只有释义可以越过本段右边界。
            val glossBodyWidthAt: ((Int) -> Int?)? = if (commentsAreGlosses && shownComments.isNotEmpty()) { index ->
                if (index !in candidates.indices || shownComments.getOrNull(index).isNullOrEmpty() || !correctedCandidates[all[index]].isNullOrEmpty()) null
                else bodyWidth(index) + markWidth(index, true)
            } else null
            fun fitIn(index: Int, text: AnnotatedString, primary: Int, others: Int, hideSecondary: Boolean): CandidateFit? {
                val room = constraints.maxWidth - others
                if (room <= 0) return null
                // 一行：按比例缩，每级 0.5sp，不低于原字号 3/4。
                var size = kotlin.math.floor(fontSize.value * room / primary * 2f) / 2f
                while (size >= fontSize.value * CANDIDATE_SHRINK_FLOOR) {
                    val width = textWidths.of(text, candidatePrimaryTextStyle(size.sp, AppFonts.candidateFontFamily,
                        weightAt(index)))
                    if (width <= room) return CandidateFit(size.sp, twoLines = false, width, others + width, hideSecondary)
                    size -= 0.5f
                }
                // 两行：字号最大取原字号 3/4，两行要真的放进候选的高度（扣掉上下留白）。
                // 11-27 他：整句只露一行带「…」、后面看不到——按公式算的字号在大字体、中文回退字体下两行实际比留的高度高一两个像素，
                // 第二行被挤掉成了省略号。这里按实际排版量高度，放不下就再缩半号，最小到原字号的 [CANDIDATE_TWO_LINE_FLOOR]。
                // 两行还放不下就照旧一行，滑着看。
                val twoLineRoom = with(density) { (twoLineHeight - CANDIDATE_ITEM_VERTICAL_PADDING * 2).roundToPx() }
                val twoLineCap = with(density) { ((twoLineHeight - 4.dp) / (2 * CANDIDATE_TWO_LINE_SPACING)).toSp().value }
                var twoSize = kotlin.math.floor(minOf(fontSize.value * CANDIDATE_SHRINK_FLOOR, twoLineCap) * 2f) / 2f
                while (twoSize >= fontSize.value * CANDIDATE_TWO_LINE_FLOOR) {
                    val wrapped = measurer.measure(text, candidateTwoLineTextStyle(candidatePrimaryTextStyle(twoSize.sp,
                        AppFonts.candidateFontFamily, weightAt(index)), twoSize.sp)
                            .let { st -> inheritedTextStyle.localeList?.let { st.copy(localeList = it) } ?: st },
                        placeholders = ExtHanGlyphs.placeholdersFor(text),
                        maxLines = 2,
                        constraints = androidx.compose.ui.unit.Constraints(maxWidth = room))
                    if (!wrapped.hasVisualOverflow && wrapped.size.height <= twoLineRoom)
                        return CandidateFit(twoSize.sp, twoLines = true, room, others + room, hideSecondary)
                    twoSize -= 0.5f
                }
                return null
            }
            fun measureFit(index: Int): CandidateFit? {
                val full = widthAt(index)
                if (full <= constraints.maxWidth) return null
                val raw = candidateNumberedText(all[index], index, showNumberLabels && index < candidates.size)
                val text = if (ExtHanGlyphs.mayNeed(raw)) ExtHanGlyphs.styled(raw) else AnnotatedString(raw)
                val primary = textWidths.of(text, candidatePrimaryTextStyle(fontSize, AppFonts.candidateFontFamily,
                    weightAt(index)))
                if (primary <= 0) return null
                // 先带着注释缩；带着注释怎么缩都放不下（平板横屏 35 字整句后面跟着 35 个音节的拼音，注释比整条还宽，
                // 留给字的地方是负的，以前直接放弃，整句一行被栏边切掉、没有「…」），就不画注释再缩一次。
                fitIn(index, text, primary, full - primary, hideSecondary = false)?.let { return it }
                val bare = bodyWidth(index) + markWidth(index, false)
                if (bare == full) return null
                if (bare <= constraints.maxWidth) return CandidateFit(fontSize, twoLines = false, primary, bare, hideSecondary = true)
                return fitIn(index, text, primary, bare - primary, hideSecondary = true)
            }
            // 比整条还宽的长候选先缩字、再缩到两行（用户 11-01：整句候选后半截看不到）。分体中缝时照旧。
            val fits = HashMap<Int, CandidateFit?>()
            fun fitAt(index: Int): CandidateFit? = when {
                localGap != null -> null
                index in fits -> fits[index]
                else -> measureFit(index).also { fits[index] = it }
            }
            fun shownWidth(index: Int): Int = fitAt(index)?.totalWidth ?: widthAt(index)
            // The transparent tap padding may cross the edge without clipping the label.
            val edgeWidthAt: ((Int) -> Int)? = if (scrollable && localGap == null) { index ->
                ((glossBodyWidthAt?.invoke(index) ?: shownWidth(index)) - with(density) { itemPadding.roundToPx() })
                    .coerceAtLeast(0)
            } else glossBodyWidthAt?.let { body -> { index: Int -> body(index) ?: shownWidth(index) } }
            val spacing = with(density) { itemSpacing.roundToPx() }
            val split = if (localGap != null) {
                splitCandidateWindow(all.size, focused, localGap.first, constraints.maxWidth - localGap.second,
                    spacing, viewport.firstIndex, edgeWidthAt, ::widthAt)
            } else {
                val range = candidateWindow(all.size, focused, constraints.maxWidth,
                    spacing, windowStart = viewport.firstIndex, edgeWidthAt = edgeWidthAt, widthAt = ::shownWidth)
                CandidateWindowSplit(range, Int.MAX_VALUE)
            }
            val canScroll = scrollable && localGap == null
            val completeCount = if (canScroll) 0 else {
                var available = localGap?.first ?: constraints.maxWidth
                var count = 0
                for (index in split.range) {
                    if (localGap != null && count == split.leftCount) available = constraints.maxWidth - localGap.second
                    val width = shownWidth(index)
                    if (width > available) {
                        if (glossEdgeCounts && localGap == null && (glossBodyWidthAt?.invoke(index) ?: Int.MAX_VALUE) <= available) count++
                        break
                    }
                    available -= width + spacing
                    count++
                }
                count
            }
            // 只排一屏：露全的这些再加栏尾露半截的那一个（见 firstScreenOnly）。
            val shownCount = if (firstScreenOnly && canScroll && !split.range.isEmpty())
                (split.range.last + 2).coerceAtMost(all.size) else all.size
            CandidateStripWindow(split, completeCount, if (canScroll)
                candidateTailPadding(shownCount, constraints.maxWidth, spacing, ::shownWidth) else 0, glossBodyWidthAt,
                fits.mapNotNull { (index, fit) -> fit?.let { index to it } }.toMap(), shownCount)
        }
        val visibleIndices = window.split.range
        val splitLeftCount = window.split.leftCount
        androidx.compose.runtime.SideEffect {
            viewport.firstIndex = visibleIndices.first.takeUnless { visibleIndices.isEmpty() } ?: 0
            // Expanded pagination removes a prefix only. A shifted window must not hide earlier items.
            // 栏里放不全的长候选不算已显示：展开页从它开始排，能看到全文。
            if (!scrollable || localGap != null) {
                callbacks.onVisibleCandidatesChanged?.invoke(if (visibleIndices.first == 0)
                    candidates.take(window.completeCount) else emptyList())
                val completeEnd = visibleIndices.first + window.completeCount
                callbacks.onVisibleAssociationsChanged?.invoke(if (candidates.size >= visibleIndices.first && candidates.size < completeEnd)
                    associations.take(completeEnd - candidates.size)
                    else emptyList())
            }
        }
        // 分体：前半段排在中缝左边，后半段从中缝右边开始。
        val leftCount = splitLeftCount
        val segments = if (localGap == null) listOf(visibleIndices.toList() to 0)
            else listOf(visibleIndices.take(leftCount) to 0, visibleIndices.drop(leftCount) to localGap.second)
        // Shift 拖动指着候选时，选中底色改由候选栏画在手指指着的那个上，原来的先不画。
        val itemDrawsFill = remember { { CandidateDropTargets.shared.hoveredBounds == null && !highlightShown } }
        if (scrollable && localGap == null) {
            // 只排一屏而这一屏没排满（候选都放得下、后面还有）：接上展开列表填满这一屏。
            if (firstScreenOnly && all.isNotEmpty() && visibleIndices.last >= all.size - 1) {
                val fill by rememberUpdatedState(onNearEnd)
                LaunchedEffect(all.size) { fill?.invoke() }
            }
            val rowItems = if (window.shownCount < all.size) all.subList(0, window.shownCount) else all
            ScrollableCandidateRow(candidates, rowItems, shownComments, visuals, callbacks, fontSize, focused, showNumberLabels,
                itemSpacing, itemPadding, visibleIndices, window.tailPadding, window.glossBodyWidthAt, window.fits, scrollKey, onUserScroll, onNearEnd,
                corrections = correctedCandidates,
                selectionFill = itemDrawsFill,
                onFocusedBounds = { focusedBounds = it; focusedOnScreen = true },
                onFocusedGone = { focusedOnScreen = false },
                firstScreenOnly = firstScreenOnly)
            return@BoxWithConstraints
        }
        val showDividers = candidateDividersShown(itemSpacing, itemPadding)
        val itemDividerColor = candidateDividerColor(visuals.textColor)
        segments.forEach { (segmentIndices, offsetPx) ->
        val segmentPx = if (offsetPx == 0 && localGap != null) localGap.first else constraints.maxWidth - offsetPx
        Row(Modifier.offset { androidx.compose.ui.unit.IntOffset(offsetPx, 0) }
            .widthIn(max = with(density) { segmentPx.toDp() }).clipToBounds(),
            horizontalArrangement = Arrangement.spacedBy(itemSpacing), verticalAlignment = Alignment.CenterVertically) {
            segmentIndices.forEachIndexed { position, index ->
                // 联想按词定身份：按下后联想换了一组，手指松开不选中换上来的那个词（和展开页一样）。
                androidx.compose.runtime.key(index, if (index < candidates.size) "" else all[index]) {
                CandidateItem(candidateNumberedText(all[index], index, showNumberLabels && index < candidates.size), index, {
                    if (index < candidates.size) callbacks.onCandidateSelect(index)
                    else callbacks.onAssociationSelect?.invoke(index - candidates.size)
                }, visuals.textColor,
                    comment = shownComments.getOrElse(index) { "" }, isSelected = index == selectedIndex,
                    accentColor = visuals.accentColor, selectedTextColor = visuals.selectedTextColor,
                    opaqueComment = visuals.opaqueComments,
                    textShadow = visuals.textShadow,
                    fontSize = fontSize, candidateFontFamily = AppFonts.candidateFontFamily,
                    commentFontFamily = AppFonts.commentFontFamily,
                    // 纯联想（没有打字候选）沿用联想行原来的标记。
                    modifier = Modifier.testTag(if (candidates.isEmpty()) "bar-association:$index" else "bar-candidate:$index")
                        // 分体时中缝两边各自从头排，中缝那里不画竖线。
                        .then(if (showDividers && position > 0) Modifier.candidateLeadingDivider(itemDividerColor,
                            itemSpacing, fontSize) else Modifier)
                        .then(if (index == focused) Modifier.onGloballyPositioned { focusedBounds = it.boundsInRoot(); focusedOnScreen = true } else Modifier),
                    onLongClick = if (index < candidates.size) callbacks.onCandidateLongPress?.let { action -> { action(index) } }
                        else callbacks.onAssociationLongPress?.let { action -> { action(index - candidates.size) } },
                    allowSingleCharacterEdit = callbacks.allowSingleCharacterEdit,
                    onSentenceSelection = callbacks.onSentenceSelection.takeIf { index == 0 && !showNumberLabels },
                    onSentenceSelectionChange = callbacks.onSentenceSelectionChange.takeIf { index == 0 && !showNumberLabels },
                    onSentenceSelectionEnd = callbacks.onSentenceSelectionEnd.takeIf { index == 0 && !showNumberLabels },
                    learned = index < candidates.size && all[index] in learnedCandidates,
                    correction = if (index < candidates.size) correctedCandidates[all[index]].orEmpty() else "",
                    selectionFill = itemDrawsFill, horizontalPadding = itemPadding, fit = window.fits[index])
                }
            }
        }
        }
    }
}

/**
 * 能左右滑的候选行：用实际排版判断文字是否放得下，[shown] 指定初始焦点窗口；
 * 可以一直滑到展开列表里的候选。长候选不截断，滑过去就能看完。
 * 右边放不下的候选照常显示，被栏边裁掉一截（用户 11-11：长候选后面的候选被藏起来，要拖一下才出来）；
 * 松手后对齐到候选开头，停下时左边被切掉一半的候选先藏起来（用户 10-31：滑动后左边的候选显示不全）；
 * 末尾补 [tailPaddingPx] 的空白，滑到最末时也能从一个完整的候选开始。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScrollableCandidateRow(
    candidates: List<String>, all: List<String>, comments: List<String>, visuals: CandidateBarVisuals,
    callbacks: CandidateBarCallbacks, fontSize: androidx.compose.ui.unit.TextUnit, focused: Int,
    showNumberLabels: Boolean, itemSpacing: androidx.compose.ui.unit.Dp, itemPadding: androidx.compose.ui.unit.Dp,
    shown: IntRange, tailPaddingPx: Int, glossBodyWidthAt: ((Int) -> Int?)?, fits: Map<Int, CandidateFit>, scrollKey: Any?,
    onUserScroll: (() -> Unit)?, onNearEnd: (() -> Unit)?,
    /** 已按注释显示与否过滤过的纠错标记（注释不显示时为空）。 */
    corrections: Map<String, String>,
    selectionFill: () -> Boolean,
    onFocusedBounds: (androidx.compose.ui.geometry.Rect) -> Unit,
    onFocusedGone: () -> Unit,
    firstScreenOnly: Boolean = false,
) {
    val start = shown.first.takeUnless { shown.isEmpty() } ?: 0
    val showDividers = candidateDividersShown(itemSpacing, itemPadding)
    val itemDividerColor = candidateDividerColor(visuals.textColor)
    // 新编码或键盘焦点换了一屏：直接从那一屏开始，不带上一次滑到的位置。
    val listState = remember(scrollKey, start) { androidx.compose.foundation.lazy.LazyListState(start) }
    var revealed by remember(listState) { mutableStateOf(false) }
    var lastKeyboardFocus by remember(listState) { mutableStateOf(focused) }
    LaunchedEffect(listState, focused) {
        if (focused != lastKeyboardFocus) {
            lastKeyboardFocus = focused
            if (focused in all.indices) {
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == focused }
                val viewportSpan = info.viewportEndOffset - info.viewportStartOffset
                if (item == null || item.offset < info.viewportStartOffset ||
                    (item.size <= viewportSpan && item.offset + item.size > info.viewportEndOffset)) {
                    listState.animateScrollToItem(focused)
                }
            }
        }
    }
    val currentUserScroll by rememberUpdatedState(onUserScroll)
    val currentNearEnd by rememberUpdatedState(onNearEnd)
    val candidateCount by rememberUpdatedState(candidates.size)
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is androidx.compose.foundation.interaction.DragInteraction.Start) {
                revealed = true
                currentUserScroll?.invoke()
            }
        }
    }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            revealed && (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= candidateCount - 4
        }.collect { if (it) currentNearEnd?.invoke() }
    }
    // 停稳后被左边栏边切掉一部分的候选（滑动、对齐途中为空，全部照常显示）。右边放不下的照常显示、被裁掉。
    // 比整条还宽的长候选不算，要能滑着看完。
    val labelPadding = with(LocalDensity.current) { itemPadding.roundToPx() }
    val cutAtEdge by remember(listState, labelPadding) {
        androidx.compose.runtime.derivedStateOf {
            if (listState.isScrollInProgress) emptySet<Int>() else {
                val info = listState.layoutInfo
                val viewport = info.viewportEndOffset - info.viewportStartOffset
                info.visibleItemsInfo.filter {
                    it.size <= viewport && candidateLabelCutAtStart(it.offset, labelPadding, info.viewportStartOffset)
                }.mapTo(HashSet()) { it.index }
            }
        }
    }
    // The expanded page skips only the actual readable prefix. Resting estimates include touch padding.
    // 这个数跟着量出来的排版变，只在上报时读、不在组合里读：每键都是新的 listState，组合时还没量过（是 0），
    // 量完变成几个，组合里读就要把这一行再重组、重量一遍，每键多一帧（12-15 平板采样）。量完的变化由下面的 snapshotFlow 报。
    val readablePrefix = remember(listState, labelPadding) {
        androidx.compose.runtime.derivedStateOf {
            val info = listState.layoutInfo
            val items = info.visibleItemsInfo
            if (listState.isScrollInProgress || items.firstOrNull()?.index != 0) 0 else {
                val clipped = items.indexOfFirst { !candidateLabelFits(it.offset, it.size, labelPadding,
                    info.viewportStartOffset, info.viewportEndOffset) }
                if (clipped < 0) items.size else clipped
            }
        }
    }
    // 只排一屏时，展开页跳过的固定是这一屏：停在开头时量出来记住，拖动中、拖到栏尾都照这个数，
    // 不然露出最后一个、把第一个拖出去时展开页的起点和格数跟着跳（11-22 他：「拖回左边又多一个 一直在跳变」）。
    val restingPrefix = remember(listState, all) { intArrayOf(-1) }
    val reportVisible = rememberUpdatedState {
        val layout = listState.layoutInfo
        if (all.isEmpty() || (layout.viewportEndOffset > layout.viewportStartOffset && layout.visibleItemsInfo.isNotEmpty())) {
            val readable = readablePrefix.value
            val prefix = if (!firstScreenOnly) readable else {
                if (!listState.isScrollInProgress && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0)
                    restingPrefix[0] = readable
                restingPrefix[0].takeIf { it >= 0 } ?: readable
            }
            callbacks.onVisibleCandidatesChanged?.invoke(candidates.take(prefix))
            callbacks.onVisibleAssociationsChanged?.invoke(if (prefix > candidates.size)
                all.subList(candidates.size, prefix.coerceAtMost(all.size)) else emptyList())
        }
    }
    // 每次组合照旧报一次（候选换了、引擎版本换了）；量完、滑动中露全的个数变了，再报一次，不用重组这一行。
    SideEffect { reportVisible.value() }
    LaunchedEffect(readablePrefix) {
        androidx.compose.runtime.snapshotFlow {
            val layout = listState.layoutInfo
            readablePrefix.value to (layout.viewportEndOffset > layout.viewportStartOffset && layout.visibleItemsInfo.isNotEmpty())
        }.collect { reportVisible.value() }
    }
    // 露出长候选时不对齐，停在手指松开的地方，才能看到长候选中间的字。
    val longVisible by remember(listState) {
        androidx.compose.runtime.derivedStateOf {
            val info = listState.layoutInfo
            val viewport = info.viewportEndOffset - info.viewportStartOffset
            info.visibleItemsInfo.any { it.size > viewport }
        }
    }
    // 松手后很快停住，方便马上点中候选（用户 11-05：惯性太大）。
    val snapFling = rememberCandidateSnapFlingBehavior(listState,
        androidx.compose.foundation.gestures.snapping.SnapPosition.Start)
    val freeFling = rememberCandidateFlingBehavior()
    val tailPadding = with(LocalDensity.current) { tailPaddingPx.toDp() }
    // 候选栏不要边缘拉伸回弹（这个文件里的几条横滑行都一样）：回弹没收完时，列表把每次按下都当成接着滑，
    // 点候选选不上，按着时栏尾藏起来的半截候选还会露出来（用户录屏 11-05：有的手机回弹一直收不完，
    // 横滑一下才恢复）。
    LazyRow(Modifier.fillMaxWidth().wheelScroll(listState).gamepadScrollRegion(listState, horizontal = true)
        .testTag("candidate-scroll-row"), state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(end = tailPadding),
        flingBehavior = if (longVisible) freeFling else snapFling,
        overscrollEffect = null,
        horizontalArrangement = Arrangement.spacedBy(itemSpacing), verticalAlignment = Alignment.CenterVertically) {
        items(all.size) { index ->
            val hidden = index in cutAtEdge
            // 栏边藏起来的候选两边不画竖线，免得竖线孤零零挂在栏边。
            val divided = showDividers && index > 0 && !hidden && (index - 1) !in cutAtEdge
            val numbered = index < candidates.size
            if (index == focused) DisposableEffect(Unit) { onDispose { onFocusedGone() } }
            // 选中的候选停在栏边被藏起来：选中底色也先不画。
            if (index == focused && hidden) SideEffect { onFocusedGone() }
            CandidateItem(candidateNumberedText(all[index], index, showNumberLabels && numbered), index, {
                if (numbered) callbacks.onCandidateSelect(index)
                else callbacks.onAssociationSelect?.invoke(index - candidates.size)
            }, visuals.textColor,
                comment = comments.getOrElse(index) { "" }, isSelected = index == focused,
                accentColor = visuals.accentColor, selectedTextColor = visuals.selectedTextColor,
                opaqueComment = visuals.opaqueComments,
                textShadow = visuals.textShadow,
                fontSize = fontSize, candidateFontFamily = AppFonts.candidateFontFamily,
                commentFontFamily = AppFonts.commentFontFamily,
                modifier = if (hidden) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier.testTag("bar-candidate:$index")
                    .then(if (divided) Modifier.candidateLeadingDivider(itemDividerColor, itemSpacing, fontSize) else Modifier)
                    .then(if (index == focused) Modifier.onGloballyPositioned { onFocusedBounds(it.boundsInRoot()) } else Modifier),
                onLongClick = if (numbered) callbacks.onCandidateLongPress?.let { action -> { action(index) } }
                    else callbacks.onAssociationLongPress?.let { action -> { action(index - candidates.size) } },
                allowSingleCharacterEdit = callbacks.allowSingleCharacterEdit,
                onSentenceSelection = callbacks.onSentenceSelection.takeIf { index == 0 && !showNumberLabels },
                    onSentenceSelectionChange = callbacks.onSentenceSelectionChange.takeIf { index == 0 && !showNumberLabels },
                    onSentenceSelectionEnd = callbacks.onSentenceSelectionEnd.takeIf { index == 0 && !showNumberLabels },
                learned = numbered && all[index] in LocalLearnedCandidates.current,
                correction = if (numbered) corrections[all[index]].orEmpty() else "",
                selectionFill = selectionFill,
                interactive = !hidden, horizontalPadding = itemPadding, fit = fits[index])
        }
    }
}

// Latin and CJK fallback fonts have different ascents. Anchor actual baselines,
// not just differently sized text boxes, to the same position in the candidate row.
private fun Modifier.candidateBaseline(fontSize: androidx.compose.ui.unit.TextUnit): Modifier = layout { measurable, constraints ->
    val child = measurable.measure(constraints.copy(minHeight = 0))
    val height = (fontSize.toPx() * 1.35f).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
    val baseline = child[FirstBaseline]
    layout(child.width, height) {
        child.placeRelative(0, (fontSize.toPx() * 1.05f).roundToInt() - baseline)
    }
}

/** 分体工具栏的一侧：按两侧宽度比例分配图标；拖动排序后合回整条顺序保存。 */
@Composable
private fun ToolbarHalf(
    actions: List<ToolbarAction>, visuals: CandidateBarVisuals, tint: Color, amplitude: Float,
    voiceState: RecognitionState, onReorder: ((List<String>) -> Unit)?,
    leftWidth: androidx.compose.ui.unit.Dp, rightWidth: androidx.compose.ui.unit.Dp, rightSide: Boolean,
) {
    val total = (leftWidth.value + rightWidth.value).coerceAtLeast(1f)
    val leftCount = kotlin.math.round(actions.size * leftWidth.value / total).toInt().coerceIn(0, actions.size)
    val left = actions.take(leftCount)
    val right = actions.drop(leftCount)
    val mine = if (rightSide) right else left
    if (mine.isEmpty()) return
    val save: ((List<String>) -> Unit)? = onReorder?.let { persist ->
        { ids: List<String> ->
            persist(if (rightSide) left.map { it.item.id } + ids else ids + right.map { it.item.id })
        }
    }
    ReorderableToolbar(mine, visuals.accentColor, save, modifier = Modifier.fillMaxSize()) { action ->
        ToolbarActionButton(action, visuals, tint, amplitude, voiceState, modifier = Modifier.fillMaxWidth())
    }
}

/** 两端按钮平时的底相对中间按钮按下时的浓度；渲染对比测试里可以换值。 */
internal val LocalEdgeButtonStrength = androidx.compose.runtime.staticCompositionLocalOf { 0.45f }

/** 两端按钮的形状：圆（原样）、和空闲工具栏一样宽的胶囊、与键盘卡片同心的圆角胶囊。 */
internal enum class EdgeButtonStyle { CIRCLE, CAPSULE, CONCENTRIC }
internal val LocalEdgeButtonStyle = androidx.compose.runtime.staticCompositionLocalOf { EdgeButtonStyle.CAPSULE }

/** Shift 拖到候选时选中底色滑过去的时长；换选中候选时用它的两倍。 */
private const val CANDIDATE_SLIDE_MS = 120

/**
 * Shift 拖到候选上时（用户 10-21）：在候选栏里画出拖线的那一段（键盘那边只画到字母区为止），
 * 并把选中底色挪到手指指着的候选上（与平时选中候选同一样式，任何时候只亮一个）；换候选时底色滑过去（120ms）。
 * 只在绘制时读取拖动状态，不让候选栏重组。
 */
@Composable
private fun Modifier.shiftDragOverlay(rootOrigin: () -> androidx.compose.ui.geometry.Offset, accent: Color): Modifier {
    val drops = CandidateDropTargets.shared
    val hovered = drops.hoveredBounds
    // 底色和选中候选一样（强调色两成、5dp 圆角），不加边框；第一次指到候选时直接出现，之后换候选时滑过去。
    val box = remember { androidx.compose.animation.core.Animatable(androidx.compose.ui.geometry.Rect.Zero,
        androidx.compose.ui.geometry.Rect.VectorConverter) }
    var hadTarget by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(hovered) {
        if (hovered == null) { hadTarget = false; return@LaunchedEffect }
        if (!hadTarget) { box.snapTo(hovered); hadTarget = true }
        else box.animateTo(hovered, androidx.compose.animation.core.tween(CANDIDATE_SLIDE_MS))
    }
    return drawWithContent {
        drawContent()
        val origin = rootOrigin()
        val rect = box.value
        if (drops.hoveredBounds != null && rect.width > 0f) {
            drawRoundRect(accent.copy(alpha = 0.2f), rect.topLeft - origin, rect.size,
                androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
        }
        drops.dragLine?.let { (from, to) ->
            clipRect {
                drawLine(accent, from - origin, to - origin, strokeWidth = 6.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
        }
    }
}

/** 候选栏两端按钮从圆开始拉长成胶囊的候选栏宽度，和拉到最宽 52dp 的宽度。 */
private val EDGE_STRETCH_START = 940.dp
private val EDGE_STRETCH_FULL = 1400.dp

/** 空闲时收起键从「和展开键同形同位」开始过渡的候选栏宽度，和过渡到等分格胶囊的宽度。 */
private val TOOLBAR_SLOT_BLEND_START = 600.dp
private val TOOLBAR_SLOT_BLEND_FULL = 840.dp

/**
 * 拼音里的编辑光标“|”用主题强调色加粗画，和拼音字母区分开（用户 10-21）。其余文字照旧。
 * 柔和蓝、黑白这类强调色和拼音几乎同色的主题，改用首选候选的选中字色；光标只是一道线，不垫底色（用户 10-21）。
 * [alpha] 是闪烁的当前亮度。
 */
internal fun sentenceSelectionText(text: String, owner: com.kingzcheung.xime.service.SentenceEditSession?,
    accent: Color, base: AnnotatedString = AnnotatedString(text)): AnnotatedString {
    val plain = text.replace("\u200B", "")
    val range = owner?.displaySelection(plain) ?: return base
    fun displayOffset(offset: Int): Int {
        var plainCount = 0
        for (index in text.indices) {
            if (plainCount == offset) return index
            if (text[index] != '\u200B') plainCount++
        }
        return text.length
    }
    val start = displayOffset(range.first)
    val end = displayOffset(range.last + 1)
    return androidx.compose.ui.text.buildAnnotatedString {
        append(base)
        addStyle(androidx.compose.ui.text.SpanStyle(background = accent.copy(alpha = 0.3f)), start, end)
    }
}

internal fun preeditWithCaret(text: String, accent: Color, textColor: Color = Color.Unspecified,
                              selectedText: Color = accent, alpha: Float = 1f): AnnotatedString {
    val caret = text.indexOf(com.kingzcheung.xime.service.PREEDIT_CARET)
    if (caret < 0) return AnnotatedString(text)
    val style = if (textColor != Color.Unspecified && colorsClose(accent, textColor))
        androidx.compose.ui.text.SpanStyle(color = selectedText.copy(alpha = selectedText.alpha * alpha),
            fontWeight = FontWeight.Bold)
    else androidx.compose.ui.text.SpanStyle(color = accent.copy(alpha = accent.alpha * alpha), fontWeight = FontWeight.Bold)
    return androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        addStyle(style, caret, caret + 1)
    }
}

/** 两个颜色肉眼几乎分不开（RGB 各分量差都很小）。 */
private fun colorsClose(a: Color, b: Color): Boolean =
    kotlin.math.abs(a.red - b.red) < 0.12f && kotlin.math.abs(a.green - b.green) < 0.12f &&
        kotlin.math.abs(a.blue - b.blue) < 0.12f

/** 列表里一项当前所占的横向范围（像素，相对视口）。 */
internal data class CandidateItemSpan(val index: Int, val start: Int, val end: Int)

/**
 * 让第 [index] 项完整露出还要滚多少像素：已完整露出是 0，往前露出是负数；紧挨在最后一个可见项后面、还没排出来时
 * 先滚到它露头（下一轮按量出的宽度补齐）；离得更远（如从最后一个绕回第一个）返回 null，直接跳到那一项。
 */
internal fun candidateRevealDelta(index: Int, visible: List<CandidateItemSpan>, viewportStart: Int, viewportEnd: Int,
    spacing: Int): Int? {
    visible.firstOrNull { it.index == index }?.let { item ->
        return when {
            item.start < viewportStart -> item.start - viewportStart
            item.end > viewportEnd -> minOf(item.end - viewportEnd, item.start - viewportStart)
            else -> 0
        }
    }
    val last = visible.lastOrNull() ?: return null
    return if (index == last.index + 1) maxOf(last.end - viewportEnd, 0) + spacing + 1 else null
}

private suspend fun androidx.compose.foundation.lazy.LazyListState.revealItem(index: Int, spacing: Int) {
    // 等这一帧排完再量：高亮换了的那一项字重会变，宽度以新排的为准。
    androidx.compose.runtime.withFrameNanos { }
    repeat(3) {
        val info = layoutInfo
        val spans = info.visibleItemsInfo.map { CandidateItemSpan(it.index, it.offset, it.offset + it.size) }
        when (val delta = candidateRevealDelta(index, spans, info.viewportStartOffset, info.viewportEndOffset, spacing)) {
            null -> { scrollToItem(index); return }
            0 -> return
            else -> scrollBy(delta.toFloat())
        }
    }
}
