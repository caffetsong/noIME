package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.keyboard.KeyboardPanelLaunch
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.i18n.tr
import com.kingzcheung.xime.ui.keyboard.CornerMode
import com.kingzcheung.xime.ui.keyboard.KeyGesturePlan
import com.kingzcheung.xime.ui.keyboard.KeyGestureSample
import com.kingzcheung.xime.ui.keyboard.KeyOutcome
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.LayoutGestures
import com.kingzcheung.xime.ui.keyboard.editGestures
import com.kingzcheung.xime.ui.keyboard.effectiveCornerMode
import com.kingzcheung.xime.ui.keyboard.label
import com.kingzcheung.xime.ui.keyboard.limitedTo
import com.kingzcheung.xime.ui.keyboard.normalizeSymbolLongPressSeconds
import com.kingzcheung.xime.ui.keyboard.ownGestures
import com.kingzcheung.xime.ui.keyboard.planKeyGestures
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.toggleKeySlide
import com.kingzcheung.xime.ui.keyboard.viewedAs
import com.kingzcheung.xime.ui.keyboard.withCornerMode
import com.kingzcheung.xime.ui.keyboard.withOwnGestures
import com.kingzcheung.xime.ui.keyboard.withoutOwnGestures

/** 比这窄（小屏，或字大，宽度按字号折算）：选键盘改 2×2，角标卡改一列。 */
private val COMPACT_WIDTH = 300.dp

/**
 * 「按键与手势」上半页（结构 12-18 他批的，样子照他认可的效果图）：顶上四格选键盘（26 键、合并键、九键、更多）；
 * 「键上手势」「角标输入方式」只管选中的这个键盘；选到具体布局（合并键下面的 14／17／18 键、「更多」里的）时先跟着它那一类、
 * 变灰不能点，点「单独设置此布局」后才有自己的一份，「恢复默认」再跟回去（12-18，存法见 [LayoutGestures]）；「所有键盘共用」放角标滑动方向、长按时长、滑动距离、自定义按键入口；
 * 最下面「试一下」是能真按的示例键。图和说明都由 [planKeyGestures] 算，不手写结果。
 */
@Composable
internal fun KeyGestureSettingsSections(
    trailing: @Composable () -> Unit = {},
    /** 一打开选中哪个键盘（演示图、测试用；设置页默认 26 键）。 */
    initialKeyboard: SlideKeyboard = SlideKeyboard.CHINESE_LETTERS,
) {
    val context = LocalContext.current
    val saved = rememberKeyboardInputPreferences()
    var settings by remember { mutableStateOf(saved) }
    LaunchedEffect(saved) { settings = saved }
    var keyboardName by rememberSaveable { mutableStateOf(initialKeyboard.name) }
    // 「更多」里选过的布局（[ALL_OTHERS] 是整个「其他语言」），第四格写它的名字；后来停用了就当没选过。
    var moreSchema by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetOpen by remember { mutableStateOf(false) }
    val moreLayouts = rememberMoreGestureLayouts()
    val more = moreLayouts.firstOrNull { it.schemaId == moreSchema }
    // 合并键下面选着哪个布局，null 是「全部」。
    var mergedName by rememberSaveable { mutableStateOf<String?>(null) }
    val merged = MergedLayout.entries.firstOrNull { it.name == mergedName }
    val mergedLayout = rememberMergedGestureLayout(merged)
    val picked = when (keyboardName) {
        SlideKeyboard.OTHER_LETTERS.name -> more
        SlideKeyboard.MERGED.name -> mergedLayout
        else -> null
    }
    // 点名选了布局时，设置跟着它那一类走；null 是这页的设置都不管它。
    val keyboard = if (picked != null) picked.keyboard else SlideKeyboard.valueOf(keyboardName)
    val scope = picked?.full ?: keyboard?.rowTitle()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth / LocalDensity.current.fontScale < COMPACT_WIDTH
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                SettingsGroupTitle("选键盘")
                Column(Modifier.settingsSearchAnchor("选键盘"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val allOthers = moreSchema == ALL_OTHERS
                    KeyboardPicker(compact, SlideKeyboard.valueOf(keyboardName),
                        more?.short ?: if (allOthers) SlideKeyboard.OTHER_LETTERS.rowTitle() else null) { kb ->
                        if (kb == SlideKeyboard.OTHER_LETTERS) sheetOpen = true
                        if (kb != SlideKeyboard.OTHER_LETTERS || more != null || allOthers) keyboardName = kb.name
                    }
                    if (keyboardName == SlideKeyboard.MERGED.name) {
                        MergedLayoutSegments(merged) { mergedName = it?.name }
                        if (merged == null) Text("适用于 14、17、18 键布局", Modifier.testTag("merged-keys-note"),
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (keyboard != null) LayoutOwnRow(settings, keyboard, picked, compact) { settings = it; it.save(context) }
                }
            }
            if (keyboard == null) NoGestureSection(scope, picked?.typesBySwipe == true)
            else GestureSections(settings, keyboard, picked, scope, compact) { settings = it; it.save(context) }

            val shared = keyboard ?: SlideKeyboard.CHINESE_LETTERS
            val typeLayout = rememberSlideLayout(shared)
            val layout = if (picked != null && keyboard != null) picked.slideLayout(keyboard) else typeLayout
            val sample = rememberKeyGestureSample(shared, layout.schemaId)
            OfferKeyboardTrial(picked?.schemaId ?: layout.schemaId)
            SettingsSection(title = "所有键盘共用") {
                SharedGestureSettings(settings, onChange = { settings = it }, onCommit = { settings.save(context) }, keySample = sample)
                HorizontalDivider()
                trailing()
            }
            if (keyboard != null) SettingsSection(title = "试一下") {
                TryKey(settings.viewedAs(keyboard, picked?.layoutKey).limitedTo(keyboard, layout.features), keyboard, sample)
            }
        }
    }
    if (sheetOpen) MoreLayoutSheet(moreLayouts, moreSchema.takeIf { keyboardName == SlideKeyboard.OTHER_LETTERS.name },
        { layout -> layout.keyboard?.let { settings.ownGestures(it, layout.layoutKey) } != null }, onDismiss = { sheetOpen = false }) {
        moreSchema = it
        keyboardName = SlideKeyboard.OTHER_LETTERS.name
        sheetOpen = false
    }
}

/** 标题栏「试键盘」弹出这一页选中的布局；方案没部署（没启用）时只画键、试手势。 */
@Composable
private fun OfferKeyboardTrial(schemaId: String) {
    val trial = LocalKeyboardTrial.current ?: return
    val context = LocalContext.current
    val version by KeysConfigHelper.configVersion.collectAsState()
    val option = remember(schemaId, version) {
        KeyboardPanelLaunch.Trial(schemaId, keysOnly = schemaId != InputModes.ENGLISH &&
            !SchemaManager.isSchemaCompiled(context, schemaId)).option
    }
    LaunchedEffect(trial, option) { trial.value = option }
}

/** 「更多」里的「全部其他语言」：没单独设置过的别的语言都用这一份。 */
private const val ALL_OTHERS = "*"

/** 合并键下面的「全部 / 14 键 / 17 键 / 18 键」；null 是全部。 */
@Composable
private fun MergedLayoutSegments(selected: MergedLayout?, onPick: (MergedLayout?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(scheme.surfaceContainerLow).border(1.dp, scheme.outlineVariant, shape)
        .padding(3.dp).selectableGroup()) {
        for (layout in listOf(null) + MergedLayout.entries) {
            val on = layout == selected
            Box(Modifier.weight(1f).gesturePick(on, RoundedCornerShape(47.dp), scheme.surfaceContainerLow)
                .selectable(on, role = Role.RadioButton) { onPick(layout) }.heightIn(min = 40.dp).padding(horizontal = 4.dp, vertical = 6.dp)
                .testTag("gesture-merged:${layout?.name ?: "ALL"}"), contentAlignment = Alignment.Center) {
                Text(layout?.title ?: "全部", fontSize = 14.sp, maxLines = 1, color = if (on) scheme.primary else scheme.onSurface,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
            }
        }
    }
}

/**
 * 选着具体布局时：没单独设置写「跟着谁」，给「单独设置此布局」；单独设置过写「已单独设置」，给「恢复默认」。
 * 选着一类时：这一类里有单独设置过的布局就点名，说清改这里它们不变。
 */
@Composable
private fun LayoutOwnRow(settings: KeyboardInputPreferences, keyboard: SlideKeyboard, picked: GestureLayout?, compact: Boolean,
                         change: (KeyboardInputPreferences) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    if (picked == null) {
        val own = settings.cornerSettings.layouts.filterValues { it.keyboard == keyboard }.keys
        if (own.isNotEmpty()) Text(own.joinToString("、") { gestureLayoutName(it) } + " 已单独设置，改这里不影响",
            Modifier.testTag("gesture-own-list"), fontSize = 13.sp, color = scheme.onSurfaceVariant)
        return
    }
    val own = settings.ownGestures(keyboard, picked.layoutKey) != null
    val name = picked.short
    val words: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(if (own) "已单独设置" else "跟着「${keyboard.rowTitle()}」的设置", Modifier.testTag("gesture-own-state"),
                style = MaterialTheme.typography.titleSmall, color = if (own) scheme.primary else scheme.onSurface)
            Text(if (own) "下面只改「$name」。恢复默认后重新跟着「${keyboard.rowTitle()}」，自定义的角标符号不变"
                else "想让「$name」不一样，先单独设置", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
    val button: @Composable () -> Unit = {
        if (own) TextButton(onClick = { change(settings.withoutOwnGestures(picked.layoutKey)) }, Modifier.testTag("gesture-own-reset")) {
            Text("恢复默认", maxLines = 1)
        } else OutlinedButton(onClick = { change(settings.withOwnGestures(keyboard, picked.layoutKey)) }, Modifier.testTag("gesture-own-set"),
            contentPadding = PaddingValues(horizontal = 14.dp)) { Text("单独设置此布局", maxLines = 1) }
    }
    // 小屏、大字时按钮另起一行，不挤字。
    val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(scheme.surfaceContainerLow)
        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp).testTag("gesture-own-row")
    if (compact) Column(card, Arrangement.spacedBy(4.dp)) { words(Modifier.fillMaxWidth()); button() }
    else Row(card, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { words(Modifier.weight(1f)); button() }
}

/** 只管选中这个键盘的两组：键上手势、角标输入方式。跟着一类走的具体布局只能看，不能点。 */
@Composable
private fun GestureSections(settings: KeyboardInputPreferences, keyboard: SlideKeyboard, picked: GestureLayout?, scope: String?,
                            compact: Boolean, change: (KeyboardInputPreferences) -> Unit) {
    val typeLayout = rememberSlideLayout(keyboard)
    val layout = picked?.slideLayout(keyboard) ?: typeLayout
    val sample = rememberKeyGestureSample(keyboard, layout.schemaId)
    val enabled = picked == null || settings.ownGestures(keyboard, picked.layoutKey) != null
    val viewed = settings.viewedAs(keyboard, picked?.layoutKey)
    fun edit(block: KeyboardInputPreferences.() -> KeyboardInputPreferences) = change(settings.editGestures(keyboard, picked?.layoutKey, block))
    // 画的是举例那个布局上真的会发生的；改设置仍改存着的那份。
    val shown = viewed.limitedTo(keyboard, layout.features)
    var note by remember(keyboard, picked) { mutableStateOf<String?>(null) }
    SettingsSection(title = "键上手势", scope = scope) {
        val on = viewed.keySlides[keyboard]
        layout.offered.forEachIndexed { index, slide ->
            if (index > 0) HorizontalDivider()
            val title = slide.labelOn(keyboard)
            val pair = sample.pair.takeIf { slide == KeySlide.KEY_LETTERS }
            val picture: (@Composable () -> Unit)? = if (pair == null) null else {
                { LetterSlideArt(sample, pair, LocalDensity.current.fontScale.coerceIn(1f, 1.3f), Modifier.padding(top = 2.dp)) }
            }
            GestureSwitchRow(title, slide.gestureSubtitle(keyboard), slide in on,
                "key-gesture-${keyboard.name.lowercase()}:${slide.name}", enabled,
                art = picture) { turnOn ->
                val closed = if (turnOn) keyboard.conflicts(on, slide).filter { it in layout.offered } else emptyList()
                note = if (closed.isEmpty()) null
                    else "已关掉" + closed.joinToString("、") { "「${it.labelOn(keyboard)}」" } + "：和「$title」不能同时开"
                edit { toggleKeySlide(keyboard, slide, turnOn) }
            }
        }
        note?.let {
            Text(it, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("key-gesture-conflict-note"),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    SettingsSection(title = "角标输入方式", scope = scope) {
        CornerModeCards(shown, keyboard, sample, compact, enabled) { mode -> edit { withCornerMode(keyboard, mode) } }
    }
}

/** 这页的手势、角标都用不上的布局：说清楚为什么，不摆一堆点了没用的开关。 */
@Composable
private fun NoGestureSection(scope: String?, typesBySwipe: Boolean) {
    SettingsSection(title = "键上手势", scope = scope) {
        Row(Modifier.fillMaxWidth().padding(16.dp).testTag("gesture-not-used"), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (typesBySwipe) KanaFlickArt(1f)
            Text(if (typesBySwipe) "这个布局的上下左右滑都用来打假名，所以没有角标、光标和笔画这些选项。"
                else "这个布局不用这里的键上手势和角标输入方式。", Modifier.weight(1f), fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 「键上手势」每项下面那行：写清在这个键盘上做什么。 */
private fun KeySlide.gestureSubtitle(keyboard: SlideKeyboard): String = when (this) {
    KeySlide.CORNER -> "关掉后键上不画角标，滑动、长按都不出角标"
    KeySlide.KEY_LETTERS -> if (keyboard == SlideKeyboard.T9) "上下左右滑出这个键的字母，数字改为长按"
        else "左右滑出双字母键的左边、右边字母"
    KeySlide.GLIDE -> "手指连着划过几个字母打出整个词"
    KeySlide.STROKE -> "打拼音时在键上划横竖撇点折筛字"
    KeySlide.HANDWRITING -> "没在打拼音时直接在键盘上写字"
    KeySlide.CURSOR, KeySlide.OFF -> ""
}

@Composable
private fun GestureSwitchRow(title: String, subtitle: String, checked: Boolean, tag: String, enabled: Boolean,
                             /** 代替副标题的小图。 */ art: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    // 搜索定位到「键上手势」这一组（每项的名字随键盘变，见 SettingsSearch 的「键上手势」）。
    Row(Modifier.fillMaxWidth().clickable(enabled) { onChange(!checked) }
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).alpha(if (enabled) 1f else 0.4f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (art != null) art()
            else if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, enabled = enabled, colors = settingsSwitchColors(), modifier = Modifier.testTag(tag), onCheckedChange = onChange)
    }
}

/** 顶上四格：等宽等高，名字一行；放不下时整体改成 2×2，不让单格撑高。 */
@Composable
private fun KeyboardPicker(compact: Boolean, selected: SlideKeyboard, more: String?, onPick: (SlideKeyboard) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().testTag("gesture-keyboard-picker"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SlideKeyboard.entries.chunked(if (compact) 2 else 4).forEach { row ->
            Row(Modifier.fillMaxWidth().choiceCardRowHeight(74.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { kb ->
                    val isMore = kb == SlideKeyboard.OTHER_LETTERS
                    val on = kb == selected
                    val color = if (on) scheme.primary else scheme.onSurface
                    Column(Modifier.weight(1f).fillMaxHeight().gesturePick(on, RoundedCornerShape(14.dp), scheme.surfaceContainerLow)
                        .selectable(on, role = Role.RadioButton) { onPick(kb) }.padding(horizontal = 4.dp, vertical = 10.dp)
                        .testTag("gesture-keyboard:${kb.name}"), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                        KeyboardRowsIcon(when (kb) {
                            SlideKeyboard.MERGED -> listOf(5, 5, 4)
                            SlideKeyboard.T9 -> listOf(3, 3, 3)
                            else -> listOf(10, 9, 7)
                        }, globe = isMore, color = color, behind = scheme.surfaceContainerLow, modifier = Modifier.size(40.dp, 25.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (isMore) more ?: "更多" else kb.rowTitle(), Modifier.weight(1f, fill = false), fontSize = 13.sp,
                                lineHeight = 16.sp, color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
                            if (isMore) Icon(Icons.Filled.ExpandMore, contentDescription = null, Modifier.size(14.dp), tint = color)
                        }
                    }
                }
            }
        }
    }
}

/** 「更多」的底部面板：启用着的别的布局，右边写它现在跟哪一类的设置；最上面是「其他语言」这一类本身。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreLayoutSheet(layouts: List<GestureLayout>, selected: String?, hasOwn: (GestureLayout) -> Boolean,
                            onDismiss: () -> Unit, onPick: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.windowInsetsPadding(SheetOuterInsets),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), contentWindowInsets = sheetContentInsets) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text("选择布局", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            val all = if (layouts.any { it.keyboard == SlideKeyboard.OTHER_LETTERS }) listOf(Triple(ALL_OTHERS, "全部其他语言", "一起设置")) else emptyList()
            (all + layouts.map { Triple(it.schemaId, it.full, if (hasOwn(it)) "已单独设置" else it.follows) }).forEach { (id, title, detail) ->
                val on = id == selected
                Row(Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton) { onPick(id) }.heightIn(min = 52.dp)
                    .padding(horizontal = 20.dp, vertical = 10.dp).testTag("gesture-more:$id"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(title, Modifier.weight(1f),
                        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Text(detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 占着上下滑、让角标临时只长按的那一样（滑行、键上手写、九键拂动），没有就是 null。 */
internal fun KeyboardInputPreferences.cornerOccupier(keyboard: SlideKeyboard): KeySlide? {
    val set = keySlides[keyboard]
    return when {
        KeySlide.GLIDE in set -> KeySlide.GLIDE
        KeySlide.HANDWRITING in set -> KeySlide.HANDWRITING
        keyboard == SlideKeyboard.T9 && KeySlide.KEY_LETTERS in set -> KeySlide.KEY_LETTERS
        else -> null
    }
}

/**
 * 四张卡只画图（[CornerModeArt]），下面一处说明写选着的这种现在真的出什么。上下滑被占着时「仅长按」标「正在用」、
 * 画的是现在键盘上出的；别的卡画的是上下滑空着时选它的样子。四张卡的键一样大、在同一高度。
 */
@Composable
private fun CornerModeCards(settings: KeyboardInputPreferences, keyboard: SlideKeyboard, sample: KeyGestureSample, compact: Boolean,
                            /** 跟着一类走的具体布局：只看不能点。 */ enabled: Boolean, onPick: (CornerMode) -> Unit) {
    val hints = com.kingzcheung.xime.ui.keyboard.rememberSwipeHintsEnabled()
    val scheme = MaterialTheme.colorScheme
    val cornerOn = KeySlide.CORNER in settings.keySlides[keyboard]
    val occupier = settings.cornerOccupier(keyboard)
    val stored = settings.cornerModes[keyboard]
    val effective = settings.effectiveCornerMode(keyboard)
    val temporary = cornerOn && occupier != null && effective != stored
    val tag = keyboard.name.lowercase()
    // 卡上画的是「输入角标」开着、上下滑空着时选这种的样子。
    val free = settings.copy(keySlides = settings.keySlides.set(keyboard, (settings.keySlides[keyboard] + KeySlide.CORNER)
        .filter { occupier == null || it != occupier }.toSet()))
    val arts = CornerMode.entries.associateWith { mode ->
        cornerArt(sample, if (temporary && mode == effective) settings.planKeyGestures(keyboard, sample)
            else free.withCornerMode(keyboard, mode).planKeyGestures(keyboard, sample), mode)
    }
    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().alpha(if (cornerOn && enabled) 1f else 0.4f)) {
            val columns = if (compact) 1 else 2
            val inner = (maxWidth - 8.dp * (columns - 1)) / columns - 12.dp
            // 照最宽的那张放得下算，四张用同一个比例。
            val unit = minOf(LocalDensity.current.fontScale.coerceIn(1f, 1.3f), inner.value / arts.values.maxOf { it.right - it.left + 4f })
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CornerMode.entries.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { mode ->
                            val on = mode == stored
                            Box(Modifier.weight(1f).gesturePick(on, RoundedCornerShape(14.dp), scheme.surface)
                                .selectable(on, enabled = cornerOn && enabled, role = Role.RadioButton) { onPick(mode) }
                                .testTag("corner-mode-$tag:${mode.name}")) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    CornerModeArt(arts.getValue(mode), unit, hints.up, hints.down,
                                        Modifier.testTag("corner-mode-plan-$tag:${mode.name}"))
                                    Text(mode.label, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1,
                                        color = if (on) scheme.primary else scheme.onSurface,
                                        fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
                                }
                                if (temporary && mode == effective) Text("正在用", Modifier.align(Alignment.TopEnd).padding(7.dp)
                                    .clip(RoundedCornerShape(50)).background(IN_USE_YELLOW).padding(horizontal = 7.dp, vertical = 1.dp)
                                    .testTag("corner-mode-badge-$tag:${mode.name}"), fontSize = 11.sp, lineHeight = 15.sp, color = IN_USE_INK)
                            }
                        }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surface)
            .padding(horizontal = 12.dp, vertical = 10.dp).testTag("corner-mode-description"),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!cornerOn) Text("关了「${KeySlide.CORNER.label}」：键上不画角标，滑动和长按都不出角标", Modifier.testTag("corner-mode-off-note"),
                fontSize = 14.sp)
            else {
                val plan = settings.planKeyGestures(keyboard, sample)
                for (line in listOf(gestureSentences(plan), sideSentences(plan))) if (line.isNotEmpty())
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) { line.forEach { GestureSentenceText(it) } }
                if (temporary) Text("上下滑现在给了「${occupier.labelOn(keyboard)}」，先按「${CornerMode.LONG_ONLY.label}」出角标；" +
                    "关掉它就回到「${stored.label}」", Modifier.testTag("corner-mode-temporary-note"), fontSize = 13.sp,
                    color = if (scheme.surface.luminance() < 0.5f) IN_USE_YELLOW else IN_USE_DARK_YELLOW)
                if (KeySlide.STROKE in settings.keySlides[keyboard]) {
                    val long = settings.planKeyGestures(keyboard, sample, composing = true).longPress.label()
                    Text("开着「${KeySlide.STROKE.label}」：打拼音时滑动都归笔画，长按 $long", Modifier.testTag("corner-mode-stroke-note"),
                        fontSize = 13.sp, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 「正在用」的黄：标签底色；写成字时浅色界面用深一点的，看得清。 */
private val IN_USE_YELLOW = Color(0xFFFBBF24)
private val IN_USE_INK = Color(0xFF3A2500)
private val IN_USE_DARK_YELLOW = Color(0xFF8A5A00)

@Composable
private fun GestureSentenceText(sentence: GestureSentence) {
    val value = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
    val lead = tr(sentence.lead)
    val tail = if (sentence.tail.isEmpty()) "" else tr(sentence.tail)
    Text(buildAnnotatedString {
        append(lead)
        if (sentence.value.isNotEmpty()) { append(" "); withStyle(value) { append(sentence.value) } }
        if (tail.isNotEmpty()) { append(tail); append(" "); withStyle(value) { append(sentence.last) } }
    }, fontSize = 14.sp, lineHeight = 20.sp)
}

/** 「所有键盘共用」：角标滑动方向（同向 / 反向）、长按时长、两个滑动距离。 */
@Composable
internal fun SharedGestureSettings(
    settings: KeyboardInputPreferences,
    onChange: (KeyboardInputPreferences) -> Unit,
    onCommit: () -> Unit,
    /** 自定义按键页传这一套里 A 键的真实符号（键名、上方、下方）。 */
    cornerSample: Triple<String, String, String>? = null,
    /** 「按键与手势」页传上面选着的键盘的真键；没传用 26 键的 w。 */
    keySample: KeyGestureSample? = null,
    withSliders: Boolean = true,
) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.settingsSearchAnchor("角标滑动方向", bleed = 16.dp, bleedVertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("角标滑动方向", style = MaterialTheme.typography.titleSmall)
            val real = keySample ?: rememberKeyGestureSample(SlideKeyboard.CHINESE_LETTERS)
            val key = if (cornerSample == null) real else real.copy(label = cornerSample.first,
                upper = cornerSample.second.ifEmpty { null }, lower = cornerSample.third.ifEmpty { null })
            DirectionSegments(key, settings.reverseSymbolSwipe) { onChange(settings.copy(reverseSymbolSwipe = it)); onCommit() }
            Text("删除键的方向在「删除键」里单独设", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!withSliders) return@Column
        HorizontalDivider()
        Column(Modifier.settingsSearchAnchor("长按时长", bleed = 16.dp, bleedVertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("长按时长：${symbolLongPressLabel(settings.symbolLongPressSeconds)} 秒", style = MaterialTheme.typography.titleSmall)
            val cornerUsesLongPress: (CornerMode) -> Boolean = { it == CornerMode.SWIPE_LONG || it == CornerMode.LONG_ONLY }
            Text(longPressDurationNote(settings, SlideKeyboard.entries.any { cornerUsesLongPress(settings.effectiveCornerMode(it)) } ||
                settings.cornerSettings.layouts.any { (key, own) -> cornerUsesLongPress(settings.viewedAs(own.keyboard, key).effectiveCornerMode(own.keyboard)) }),
                style = MaterialTheme.typography.bodySmall)
            Slider(value = settings.symbolLongPressSeconds, modifier = Modifier.testTag("symbol-long-press-slider"),
                onValueChange = { onChange(settings.copy(symbolLongPressSeconds = normalizeSymbolLongPressSeconds(it), longPressScalesAll = true)) },
                onValueChangeFinished = onCommit, valueRange = 0.1f..1f, steps = 17)
        }
        HorizontalDivider()
        Column(Modifier.settingsSearchAnchor("角标与动作滑动距离", bleed = 16.dp, bleedVertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("角标与动作滑动距离：${settings.symbolSwipeDp.toInt()} dp", style = MaterialTheme.typography.titleSmall)
            Text("滑多远出角标或按键滑动动作，越大越不容易误触", style = MaterialTheme.typography.bodySmall)
            Slider(value = settings.symbolSwipeDp, modifier = Modifier.testTag("symbol-swipe-distance-slider"),
                onValueChange = { onChange(settings.copy(symbolSwipeDp = com.kingzcheung.xime.ui.keyboard.normalizeSymbolSwipeDistance(it))) },
                onValueChangeFinished = onCommit, valueRange = 30f..90f, steps = 14)
        }
        HorizontalDivider()
        Column(Modifier.settingsSearchAnchor("选字母与拂动距离", bleed = 16.dp, bleedVertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("选字母与拂动距离：${settings.fourteenLetterSwipeDp.toInt()} dp", style = MaterialTheme.typography.titleSmall)
            Text("双字母键左右滑、九键拂动、日语假名拂动选字母的距离", style = MaterialTheme.typography.bodySmall)
            Slider(value = settings.fourteenLetterSwipeDp, modifier = Modifier.testTag("fourteen-letter-distance"),
                onValueChange = { onChange(settings.copy(fourteenLetterSwipeDp = com.kingzcheung.xime.ui.keyboard.normalizeLetterSwipeDistance(it))) },
                onValueChangeFinished = onCommit, valueRange = 12f..72f, steps = 29)
        }
    }
}

/** 「同向 ↑2 ↓@｜反向 ↑@ ↓2」两段切换；字从键上来。[same]：true 是同向。放不下时名字和例子分两行。 */
@Composable
private fun DirectionSegments(key: KeyGestureSample, same: Boolean, onPick: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth / LocalDensity.current.fontScale < 270.dp
        val shape = RoundedCornerShape(if (stacked) 18.dp else 50.dp)
        Row(Modifier.fillMaxWidth().clip(shape).background(scheme.surface).border(1.dp, scheme.outlineVariant, shape)
            .padding(3.dp).selectableGroup()) {
            for (direction in listOf(true, false)) {
                val on = same == direction
                val up = if (direction) key.upper else key.lower
                val down = if (direction) key.lower else key.upper
                val example = listOfNotNull(up?.let { "↑$it" }, down?.let { "↓$it" }).joinToString(" ")
                val cell = Modifier.weight(1f).gesturePick(on, RoundedCornerShape(if (stacked) 15.dp else 47.dp), scheme.surface)
                    .selectable(on, role = Role.RadioButton) { onPick(direction) }.heightIn(min = 44.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp).testTag("corner-direction:${if (direction) "SAME" else "REVERSE"}")
                val label: @Composable () -> Unit = {
                    Text(if (direction) "同向" else "反向", fontSize = 14.sp, maxLines = 1, color = if (on) scheme.primary else scheme.onSurface,
                        fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
                    Text(example, fontSize = 13.sp, maxLines = 1, color = if (on) scheme.onSurface else scheme.onSurfaceVariant)
                }
                if (stacked) Column(cell, Arrangement.Center, Alignment.CenterHorizontally) { label() }
                else Row(cell, Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { label() }
            }
        }
    }
}

/**
 * 「试一下」：能真按的示例键（点、上下左右滑、长按），按完在上面写出了什么。各方向出什么只在角标卡下面写一处。
 * 都由 [planKeyGestures] 算（和键盘、卡片同一个函数）。
 */
@Composable
private fun TryKey(settings: KeyboardInputPreferences, keyboard: SlideKeyboard, sample: KeyGestureSample) {
    val plan = settings.planKeyGestures(keyboard, sample)
    val sides = sideOutcome(settings, keyboard, plan)
    var last by remember(keyboard, settings) { mutableStateOf<String?>(null) }
    val swipePx = with(androidx.compose.ui.platform.LocalDensity.current) { (settings.symbolSwipeDp * 0.6f).dp.toPx() }
    val longMs = settings.symbolLongPressMs
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(last ?: "按一下、滑一下或长按这个键", Modifier.testTag("try-key-result"),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Box(Modifier.size(width = 72.dp, height = 72.dp).testTag("try-key")
            .pointerInput(plan, sides, swipePx, longMs) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var position = down.position
                    var end = down.uptimeMillis
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        position = change.position
                        end = change.uptimeMillis
                        change.consume()
                        if (!change.pressed) break
                    }
                    val dx = position.x - down.position.x
                    val dy = position.y - down.position.y
                    last = when {
                        maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) >= swipePx -> when {
                            kotlin.math.abs(dy) >= kotlin.math.abs(dx) && dy < 0 -> "上滑 → " + plan.up.label()
                            kotlin.math.abs(dy) >= kotlin.math.abs(dx) -> "下滑 → " + plan.down.label()
                            dx < 0 -> "左滑 → " + (plan.left?.label() ?: sides)
                            else -> "右滑 → " + (plan.right?.label() ?: sides)
                        }
                        end - down.uptimeMillis >= longMs -> "长按 → " + plan.longPress.label()
                        else -> "点按 → " + plan.tap.label()
                    }
                }
            }) {
            SettingsKeyFace(sample.label, plan.drawnUpper, plan.drawnLower, Modifier.fillMaxSize(),
                mainSize = if (sample.label.length > 2) 18.sp else 26.sp, cornerSize = 13.sp)
        }
    }
}

/** 左右滑：开着左右滑移动光标就是它，否则是「无」。 */
private fun sideOutcome(settings: KeyboardInputPreferences, keyboard: SlideKeyboard, plan: KeyGesturePlan): String =
    if (KeySlide.CURSOR in settings.keySlides[keyboard]) KeySlide.CURSOR.label else KeyOutcome.None.label()
