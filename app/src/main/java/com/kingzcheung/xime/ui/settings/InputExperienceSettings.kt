package com.kingzcheung.xime.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import com.kingzcheung.xime.ui.keyboard.normalizeHandwritingPause
import com.kingzcheung.xime.ui.keyboard.normalizeCursorHoldSeconds
import com.kingzcheung.xime.ui.keyboard.normalizeLanguageMenuHoldSeconds
import com.kingzcheung.xime.ui.keyboard.normalizeSymbolKeyHoldSeconds
import com.kingzcheung.xime.ui.keyboard.normalizeSymbolLongPressSeconds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.ui.keyboard.SpaceHoldAction
import com.kingzcheung.xime.ui.keyboard.FormulaDelimiter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.kingzcheung.xime.ui.keyboard.CursorGestureMode
import com.kingzcheung.xime.ui.keyboard.cursorDistanceMillimeters
import com.kingzcheung.xime.ui.keyboard.normalizeCursorSwipeLines
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.InputGestureLock
import com.kingzcheung.xime.ui.keyboard.InputGestureLocks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.keyboardHandwritingActive
import com.kingzcheung.xime.settings.SettingsPreferences

// Groups of [InputExperienceSettings]; the 布局与显示 sub-pages each show some of them.
/**
 * [SYMBOLS]：角标怎么输入（上下滑输入符号、三选一、长按时长、反转方向）；[CORNER_HINTS]：键上画不画上下角标。
 * 12-04 两样都放进「自定义按键」页（用户：自定义按键相关的设置都放到一起），分成「怎么输入」「键上显示」两组。
 * 12-14 用户：只想换触发方式、不改键的人在「自定义按键」里找不到 → 原来的「按键与手势 › 角标与长按」放回 [SYMBOLS]，
 * 「主题与外观 › 角标与气泡」放回显示和不透明度。两处是同一个组件、读写同一份 KeyboardInputPreferences，不另存。
 */
internal enum class InputExperiencePart { SYMBOLS, CORNER_HINTS, DELETE, FLICK_DISC, KANA, CURSOR, EDGE, TIMING, HANDWRITING, KEY_TEXT }

/** 「时长与距离」里的几项（设置搜索点中其中一项时自动展开，见 [InputExperienceSettings] 的 collapsedSummary）。 */
internal val TIMING_SEARCH_KEYS = setOf("长按空格多久开始", "从中间滑到边缘走几行", "光标每移动一字所需距离",
    "长按语言键", "符号键变 Ctrl 的时长", "时长与距离")

@Composable
internal fun InputExperienceSettings(
    parts: Set<InputExperiencePart> = InputExperiencePart.entries.toSet(),
    title: String = "共通输入",
    /** 默认收起，点标题行展开（用户 10-31：「按键与手势」的时长、距离滑条收起来）；设置搜索点中里面的项时自动展开。 */
    collapsedSummary: String? = null,
    /** 角标三选一卡片里画哪个键和它的两个角标；自定义按键页传这一套里 A 键的真实符号，和上面的键盘图对得上。 */
    cornerSample: Triple<String, String, String>? = null,
    /** 组尾附加的一行（在内容的 16dp 边距外，整行可点），比如指去别的页。 */
    trailing: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val saved = rememberKeyboardInputPreferences()
    var settings by remember(saved) { mutableStateOf(saved) }
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(collapsedSummary == null) }
    val searchRequest = SettingsSearchFocus.request
    LaunchedEffect(searchRequest) {
        if (searchRequest != null && searchRequest.keys.any { it in TIMING_SEARCH_KEYS } &&
            InputExperiencePart.TIMING in parts) expanded = true
    }
    SettingsSection(title = title, content = {
        if (collapsedSummary != null) {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(16.dp)
                .testTag("settings-fold:$title"), verticalAlignment = Alignment.CenterVertically) {
                Text(if (expanded) "收起" else collapsedSummary, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(if (expanded) androidx.compose.material.icons.Icons.Default.ExpandLess
                    else androidx.compose.material.icons.Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起$title" else "展开$title")
            }
        }
        if (expanded) Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var first = true
            @Composable fun divider() { if (!first) HorizontalDivider(); first = false }
            if (InputExperiencePart.SYMBOLS in parts) {
            divider()
            // 12-18：「自定义按键 › 怎么输入」只放所有键盘共用的角标滑动方向；每个键盘怎么出角标在「按键与手势」里选。
            SharedGestureSettings(settings, onChange = { settings = it }, onCommit = { settings.save(context) },
                cornerSample = cornerSample, withSliders = false)
            Text("每个键盘的角标输入方式（滑动、长按……）在「$KEY_SLIDE_JUMP」那一页选。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (InputExperiencePart.CORNER_HINTS in parts) {
            divider()
            // 显示开关和上面的手势各管各的（用户 11-14）；12-04 在「自定义按键」里单成「键上显示」一组。
            CornerHintVisibilitySettings()
            }
            if (InputExperiencePart.DELETE in parts) {
            // 删除键的几种行为放一组（11-01，B站评论找「删除跳过候选」找不到）：原来分在「角标与长按」和「智能联想」两页。
            val clearSwipe = if (settings.deleteSwipeReversed) "上滑" else "下滑"
            val undoSwipe = if (settings.deleteSwipeReversed) "下滑" else "上滑"
            divider()
            Row(Modifier.settingsSearchAnchor("左右滑动删除", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("左右滑动删除", style = MaterialTheme.typography.titleSmall)
                    Text("按住删除键左右滑动，连续删除光标前后的字",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.swipeDistanceDelete, colors = settingsSwitchColors(),
                    modifier = Modifier.testTag("swipe-distance-delete"), onCheckedChange = {
                        settings = settings.copy(swipeDistanceDelete = it); settings.save(context)
                    })
            }
            divider()
            // 长按删除速度（11-03 别人提的需求）：连删间隔和振动间隔一起换档，默认标准即原来的手感。
            Column(Modifier.settingsSearchAnchor("长按删除速度", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("长按删除速度：${settings.deleteRepeatSpeed.label}")
                Slider(value = settings.deleteRepeatSpeed.ordinal.toFloat(), modifier = Modifier.testTag("delete-repeat-speed"),
                    onValueChange = { settings = settings.copy(deleteRepeatSpeed =
                        com.kingzcheung.xime.keyboard.DeleteRepeatSpeed.fromIndex(kotlin.math.round(it).toInt())) },
                    onValueChangeFinished = { settings.save(context) },
                    valueRange = 0f..com.kingzcheung.xime.keyboard.DeleteRepeatSpeed.entries.lastIndex.toFloat(),
                    steps = com.kingzcheung.xime.keyboard.DeleteRepeatSpeed.entries.size - 2)
                Text("按住删除键时连续删除的快慢", style = MaterialTheme.typography.bodySmall)
            }
            divider()
            // 删除键单独反向（11-05 别人的评论）：12-18 起删除键的方向只看它，不跟角标滑动方向走；默认关是下滑清空、上滑撤回。
            Row(Modifier.settingsSearchAnchor("删除键单独反向", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("删除键单独反向", style = MaterialTheme.typography.titleSmall)
                    Text("开：上滑清空、下滑撤回；关：下滑清空、上滑撤回。和角标方向无关", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.reverseDeleteSwipe, colors = settingsSwitchColors(),
                    modifier = Modifier.testTag("reverse-delete-swipe"), onCheckedChange = {
                        settings = settings.copy(reverseDeleteSwipe = it); settings.save(context)
                    })
            }
            divider()
            // 清空滑动距离（11-05 别人的评论：键盘矮时滑到屏幕边也不够 80dp）：只给 70%–120% 微调，默认 100% 不变。
            Column(Modifier.settingsSearchAnchor("清空滑动距离", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val percent = com.kingzcheung.xime.ui.keyboard.normalizeClearSwipePercent(settings.clearSwipePercent).toInt()
                Text("清空滑动距离：${if (percent == 100) "标准" else "$percent%"}")
                Slider(value = percent.toFloat(), modifier = Modifier.testTag("clear-swipe-percent"),
                    onValueChange = { settings = settings.copy(clearSwipePercent =
                        com.kingzcheung.xime.ui.keyboard.normalizeClearSwipePercent(it)) },
                    onValueChangeFinished = { settings.save(context) }, valueRange = 70f..120f, steps = 4)
                Text("删除键滑动清空要滑多远", style = MaterialTheme.typography.bodySmall)
            }
            divider()
            Column(Modifier.settingsSearchAnchor("打字中清空整个输入框", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("打字中清空整个输入框", style = MaterialTheme.typography.titleSmall)
                        Text("打字时滑动清空，输入框里的字也清掉",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = settings.clearAllWhileComposing, colors = settingsSwitchColors(),
                        modifier = Modifier.testTag("clear-all-while-composing"), onCheckedChange = {
                            settings = settings.copy(clearAllWhileComposing = it); settings.save(context)
                        })
                }
                ClearWhileComposingLegend(settings.clearAllWhileComposing, settings.deleteSwipeReversed)
            }
            divider()
            Column(Modifier.settingsSearchAnchor("只清空光标前的内容", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("只清空光标前的内容", style = MaterialTheme.typography.titleSmall)
                        Text("清空时保留光标后面的字", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = settings.clearBeforeCursorOnly, colors = settingsSwitchColors(),
                        modifier = Modifier.testTag("clear-before-cursor-only"), onCheckedChange = {
                            settings = settings.copy(clearBeforeCursorOnly = it); settings.save(context)
                        })
                }
                ClearBeforeCursorLegend(settings.clearBeforeCursorOnly, settings.deleteSwipeReversed)
            }
            // 下面两项存在 SettingsPreferences（原在「智能联想 › 联想行为」），值不变，只是换了地方。
            // 原「滑动清空时跳过联想」（11-08 用户删掉）并进「退格直接删字」：一个开关同时管退格和滑动清空，旧值由 SettingsPreferences 迁过来。
            var deleteSkipsAssociation by remember { mutableStateOf(SettingsPreferences.isDeleteSkipsAssociation(context)) }
            var deleteRecovery by remember { mutableStateOf(SettingsPreferences.isDeleteRecovery(context)) }
            val predictionOn = remember { SettingsPreferences.isSmartPredictionEnabled(context) }
            divider()
            Column(Modifier.settingsSearchAnchor("退格直接删字", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("退格直接删字", style = MaterialTheme.typography.titleSmall)
                        Text("有联想词时，退格直接删字",
                            style = MaterialTheme.typography.bodySmall)
                        if (!predictionOn) Text("「智能联想」关着，这项不起作用。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = deleteSkipsAssociation, colors = settingsSwitchColors(),
                        modifier = Modifier.testTag("delete-skips-association"), onCheckedChange = {
                            deleteSkipsAssociation = it; SettingsPreferences.setDeleteSkipsAssociation(context, it)
                        })
                }
                DeleteSkipsAssociationLegend(deleteSkipsAssociation)
            }
            divider()
            Column(Modifier.settingsSearchAnchor("删字后给同音字", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("删字后给同音字", style = MaterialTheme.typography.titleSmall)
                        Text("单删汉字时短暂显示其他同音字，连删不显示",
                            style = MaterialTheme.typography.bodySmall)
                        PerformanceCostNote(com.kingzcheung.xime.settings.PerformanceCosts.Item.DELETE_RECOVERY)
                    }
                    Switch(checked = deleteRecovery, colors = settingsSwitchColors(),
                        modifier = Modifier.testTag("delete-recovery"), onCheckedChange = {
                            deleteRecovery = it; SettingsPreferences.setDeleteRecovery(context, it)
                        })
                }
                DeleteRecoveryLegend(deleteRecovery)
            }
            }
            if (InputExperiencePart.FLICK_DISC in parts) {
            divider()
            Row(Modifier.settingsSearchAnchor("拂动时显示方向圆盘", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("拂动时显示方向圆盘", style = MaterialTheme.typography.titleSmall)
                    Text("拂动时在键上方显示方向圆盘",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.flickDirectionDisc,
                    modifier = Modifier.testTag("flick-direction-disc"), onCheckedChange = {
                        settings = settings.copy(flickDirectionDisc = it); settings.save(context)
                    })
            }
            }
            // 假名方向提示只对日语假名九键有用：没开日语不显示（用户 11-22）。
            if (InputExperiencePart.KANA in parts && com.kingzcheung.xime.settings.LanguagePreferences.japaneseOn(context)) {
            divider()
            Row(Modifier.settingsSearchAnchor("假名方向提示", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("假名方向提示", style = MaterialTheme.typography.titleSmall)
                    Text("日语九键按键四周显示各方向的假名",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.kanaDirectionHints,
                    modifier = Modifier.testTag("kana-direction-hints"), onCheckedChange = {
                        settings = settings.copy(kanaDirectionHints = it); settings.save(context)
                    })
            }
            }
            if (InputExperiencePart.EDGE in parts) {
            divider()
            // 11-20 荣耀用户：系统边缘手势吞掉贴边按键。默认关，打开后键盘两边不再能侧滑返回。
            Row(Modifier.settingsSearchAnchor("贴边按键不触发返回手势", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("贴边按键不触发返回手势", style = MaterialTheme.typography.titleSmall)
                    Text(if (com.kingzcheung.xime.platform.AndroidPlatform.gestureExclusion)
                        "打开后在键盘两边不能侧滑返回"
                        else "需要 Android 10 及以上",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.edgeGestureExclusion, enabled = com.kingzcheung.xime.platform.AndroidPlatform.gestureExclusion,
                    colors = settingsSwitchColors(), modifier = Modifier.testTag("edge-gesture-exclusion-switch"),
                    onCheckedChange = { settings = settings.copy(edgeGestureExclusion = it); settings.save(context) })
            }
            }
            if (InputExperiencePart.CURSOR in parts) {
            divider()
            // 原「滑动移动光标」（长按空格／键盘滑动／关闭）和「长按空格」两处都能选“长按空格移动光标”（11-01 合并）：
            // 长按空格三选一 + 「键盘面板滑动光标」开关，存的值不变，见 CursorChoices。
            Column(Modifier.settingsSearchAnchor("长按空格", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("长按空格", style = MaterialTheme.typography.titleSmall)
                val spaceHold = com.kingzcheung.xime.ui.keyboard.CursorChoices.spaceHold(settings)
                Row(Modifier.fillMaxWidth().choiceCardRowHeight(132.dp).testTag("space-hold-options"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.kingzcheung.xime.ui.keyboard.CursorChoices.spaceHoldChoices.forEach { action ->
                        IllustratedChoiceCard(action.label, spaceHold == action,
                            onClick = { settings = com.kingzcheung.xime.ui.keyboard.CursorChoices.withSpaceHold(settings, action); settings.save(context) },
                            modifier = Modifier.weight(1f), tag = "space-hold:${action.name}") {
                            SpaceHoldChoiceIllustration(action)
                        }
                    }
                }
                // 语音总开关关着时，这里选了语音也不会开麦（键盘上只提示去打开），写明，免得以为没生效。
                if (spaceHold == SpaceHoldAction.VOICE_TOGGLE && !SettingsPreferences.isSttEnabled(context)) {
                    SettingsLockNote("打开「语音转文本」后可用")
                }
                // 上滑取消只在按住说话时起作用，选了语音开关才显示（别人提的需求，默认关，11-02）。
                if (spaceHold == SpaceHoldAction.VOICE_TOGGLE) {
                    // 和「九键与 14 键 › 空格上滑输入 0」互锁（他 11-22）：被锁时置灰、写明被谁锁，点名字跳过去。
                    val swipeCancelLock = com.kingzcheung.xime.ui.keyboard.InputGestureLocks.lockFor(settings,
                        com.kingzcheung.xime.ui.keyboard.InputGestureLock.Option.VOICE_SWIPE_CANCEL, true)
                        ?.takeIf { !settings.voiceSwipeCancel }
                    Row(Modifier.settingsSearchAnchor("上滑取消").fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("上滑取消", style = MaterialTheme.typography.titleSmall)
                            Text("说话时上滑松手，不上屏", style = MaterialTheme.typography.bodySmall)
                            if (swipeCancelLock != null) SettingsLockNote(swipeCancelLock.message)
                        }
                        Switch(checked = settings.voiceSwipeCancel, enabled = swipeCancelLock == null,
                            colors = settingsSwitchColors(), modifier = Modifier.testTag("voice-swipe-cancel"),
                            onCheckedChange = { settings = settings.copy(voiceSwipeCancel = it); settings.save(context) })
                    }
                }
                Row(Modifier.settingsSearchAnchor("光标调整遮罩").fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("光标调整遮罩", style = MaterialTheme.typography.titleSmall)
                        Text("移动光标时压淡按键并显示光标调整图标，关闭后仅在空格键上提示", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = settings.spaceCursorOverlay, colors = settingsSwitchColors(),
                        modifier = Modifier.testTag("space-cursor-overlay-switch"),
                        onCheckedChange = { settings = settings.withSpaceCursorOverlay(it); settings.save(context) })
                }
            }
            HorizontalDivider()
            run {
                val on = com.kingzcheung.xime.ui.keyboard.CursorChoices.keyboardSwipe(settings)
                val lock = com.kingzcheung.xime.ui.keyboard.CursorChoices.keyboardSwipeLock(settings)
                Column(Modifier.settingsSearchAnchor("左右滑移动光标", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("左右滑移动光标", style = MaterialTheme.typography.titleSmall)
                            Text("所有键盘一起开：在键盘上左右横扫移光标，按住 Shift 滑是选中，上下滑角标照旧；和它冲突的滑行输入、左右滑选字母、拂动选字母、键上手写会关掉，关这个开关不会自动开回来。只想某个键盘移光标，在「按键与手势 › 键上手势」单独开", style = MaterialTheme.typography.bodySmall)
                            if (lock != null) SettingsLockNote(lock)
                        }
                        Switch(checked = on, enabled = lock == null, colors = settingsSwitchColors(),
                            modifier = Modifier.testTag("keyboard-swipe-cursor"), onCheckedChange = {
                                settings = com.kingzcheung.xime.ui.keyboard.CursorChoices.withKeyboardSwipe(settings, it); settings.save(context)
                            })
                    }
                    KeyboardSwipeCursorLegend(on)
                }
            }
            // 底部留白滑动和上面两项互不影响，单独一行开关（用户 10-31 要求新增，默认关）。
            Row(Modifier.settingsSearchAnchor("底部留白滑动移动光标", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("底部留白滑动移动光标", style = MaterialTheme.typography.titleSmall)
                    SettingsJumpText("在「键盘尺寸与位置」里拖出底部留白后，在留白处左右滑动移动光标，按住 Shift 滑动是选中文字",
                        jumps = listOf("键盘尺寸与位置"), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.bottomLiftCursor, modifier = Modifier.testTag("bottom-lift-cursor-switch"),
                    onCheckedChange = { settings = settings.copy(bottomLiftCursor = it); settings.save(context) })
            }
            if (settings.cursorGesture != CursorGestureMode.NONE || settings.bottomLiftCursor) {
                // 只在总开关打开时显示：「按键效果」里关了振动或按键音，这里的开关不起作用。
                @Composable fun cursorStepSwitch(title: String, description: String, checked: Boolean, tag: String,
                    update: (Boolean) -> KeyboardInputPreferences) {
                    Row(Modifier.settingsSearchAnchor(title, bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            Text(description, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = checked, modifier = Modifier.testTag(tag), onCheckedChange = {
                            settings = update(it); settings.save(context)
                        })
                    }
                }
                if (SettingsPreferences.getHapticMode(context) != "disabled") cursorStepSwitch("移动光标时振动",
                    "光标每移一字振动一下", settings.cursorStepHaptic, "cursor-step-haptic") { settings.copy(cursorStepHaptic = it) }
                if (SettingsPreferences.isSoundEnabled(context)) cursorStepSwitch("移动光标时播放按键音",
                    "光标每移一字响一下", settings.cursorStepSound, "cursor-step-sound") { settings.copy(cursorStepSound = it) }
            }
            }
            if (InputExperiencePart.TIMING in parts) {
            divider()
            // 触发时长跟着空格当前的长按功能放，标题写明它控制的是哪个功能。
            @Composable fun spaceHoldSlider() {
                val actionText = when (settings.effectiveSpaceHold) {
                    SpaceHoldAction.CURSOR -> "移动光标"; SpaceHoldAction.REPEAT -> "连续输入空格"; SpaceHoldAction.VOICE_TOGGLE -> "说话"
                }
                Column(Modifier.settingsSearchAnchor("长按空格多久开始", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("长按空格多久开始$actionText：${"%.1f".format(settings.cursorHoldSeconds)} 秒")
                    Slider(value = settings.cursorHoldSeconds, modifier = Modifier.testTag("cursor-hold-slider"),
                        onValueChange = { settings = settings.copy(cursorHoldSeconds = normalizeCursorHoldSeconds(it)) },
                        onValueChangeFinished = { settings.save(context) }, valueRange = 0.1f..1f, steps = 8)
                }
            }
            spaceHoldSlider()
            // 只显示当前生效的项：滑动移动光标关闭且底部留白滑动也关着时不显示光标距离。
            if (settings.cursorGesture != CursorGestureMode.NONE || settings.bottomLiftCursor) {
                Column(Modifier.settingsSearchAnchor("从中间滑到边缘走几行", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("从中间滑到屏幕边缘走：${"%.2f".format(settings.cursorSwipeLines).trimEnd('0').trimEnd('.')} 行")
                    Text("按输入框宽度算", style = MaterialTheme.typography.bodySmall)
                    Slider(value = settings.cursorSwipeLines, onValueChange = { settings = settings.copy(cursorSwipeLines = normalizeCursorSwipeLines(it)) },
                        onValueChangeFinished = { settings.save(context) }, valueRange = 0.5f..3f, steps = 9)
                }
                Column(Modifier.settingsSearchAnchor("光标每移动一字所需距离", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("光标移动一字的距离：${settings.cursorStepDp.toInt()} 档(约 ${"%.1f".format(cursorDistanceMillimeters(settings.cursorStepDp))} 毫米)")
                    Text("仅在应用未提供行宽时生效，越小越灵敏", style = MaterialTheme.typography.bodySmall)
                    Slider(value = settings.cursorStepDp, onValueChange = { settings = settings.copy(cursorStepDp = it) },
                        onValueChangeFinished = { settings.save(context) }, valueRange = 6f..24f, steps = 17)
                }
            }
            // 长按语言键（12-07 合并）：原来是「长按语言键切换输入法」开关 + 「长按语言键弹出列表」时长滑条两行，
            // 管的是同一个动作（长按语言键弹出什么、按多久弹），合成一行：上面选弹什么，下面调按多久。
            // 弹系统输入法列表（GitHub #60 #68，默认关）时，语言靠点按语言键轮换。
            Column(Modifier.settingsSearchAnchor("长按语言键", bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("长按语言键", style = MaterialTheme.typography.titleSmall)
                Text(if (settings.languageKeyImePicker) "弹出系统的输入法列表，换到别的输入法；语言靠点按语言键轮换"
                    else "弹出语言列表，选要打的语言", style = MaterialTheme.typography.bodySmall)
                SettingsSegmented(listOf(false, true), settings.languageKeyImePicker,
                    { if (it) "输入法列表" else "语言列表" }, "language-key-ime-picker", key = { if (it) "on" else "off" }) {
                    settings = settings.copy(languageKeyImePicker = it); settings.save(context)
                }
                if (settings.languageKeyImePicker) PerformanceCostNote(com.kingzcheung.xime.settings.PerformanceCosts.Item.LANGUAGE_KEY_IME_PICKER)
                Text("按住 ${"%.2f".format(settings.languageMenuHoldSeconds)} 秒弹出", style = MaterialTheme.typography.bodySmall)
                Slider(value = settings.languageMenuHoldSeconds, modifier = Modifier.testTag("language-menu-hold-slider"),
                    onValueChange = { settings = settings.copy(languageMenuHoldSeconds = normalizeLanguageMenuHoldSeconds(it)) },
                    onValueChangeFinished = { settings.save(context) }, valueRange = 0.05f..1f, steps = 18)
            }
            Column(Modifier.settingsSearchAnchor("符号键变 Ctrl 的时长", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("符号键变 Ctrl 的时长：${"%.1f".format(settings.symbolKeyHoldSeconds)} 秒")
                Text("长按 !@# 达到设定时间后切换为 Ctrl", style = MaterialTheme.typography.bodySmall)
                Slider(value = settings.symbolKeyHoldSeconds, modifier = Modifier.testTag("symbol-key-hold-slider"),
                    onValueChange = { settings = settings.copy(symbolKeyHoldSeconds = normalizeSymbolKeyHoldSeconds(it)) },
                    onValueChangeFinished = { settings.save(context) }, valueRange = 0.1f..2f, steps = 18)
            }
            }
            if (InputExperiencePart.KEY_TEXT in parts) {
            divider()
            Column(Modifier.settingsSearchAnchor("按键字号", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // 用户 11-28：能调到 104% 却没有 105%。浮点 1.05 存成 1.0499…，截断显示成 104；
                // 按四舍五入显示，滑块值也落到 5% 一档上再存。
                Text("按键字号：${kotlin.math.round(settings.keyTextScale * 100).toInt()}%")
                Text("a b c  A B C  拼音", fontSize = (16f * settings.keyTextScale).sp)
                Slider(value = settings.keyTextScale, onValueChange = { settings = settings.copy(keyTextScale = kotlin.math.round(it * 20) / 20f) },
                    onValueChangeFinished = { settings.save(context) }, valueRange = 0.8f..1.6f, steps = 15)
            }
            divider()
            Row(Modifier.settingsSearchAnchor("盲打模式", bleed = 16.dp, bleedVertical = 6.dp)
                .fillMaxWidth()
                .toggleable(value = settings.blindTyping, role = Role.Switch) {
                    settings = settings.copy(blindTyping = it)
                    settings.save(context)
                }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("盲打模式", style = MaterialTheme.typography.titleSmall)
                    Text("隐藏字母、数字和角标，保留功能键", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.blindTyping, onCheckedChange = null)
            }
            divider()
            // 原「字母键显示大写」「中文键盘字母显示大写」两个互锁开关合成三选一（11-01），存的值不变，见 KeyLabelCaseChoice。
            Column(Modifier.settingsSearchAnchor("键帽字母大小写", bleed = 16.dp, bleedVertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("键帽字母大小写", style = MaterialTheme.typography.titleSmall)
                val case = com.kingzcheung.xime.ui.keyboard.KeyLabelCaseChoice.of(settings)
                Row(Modifier.fillMaxWidth().choiceCardRowHeight(104.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.kingzcheung.xime.ui.keyboard.KeyLabelCaseChoice.entries.forEach { choice ->
                        IllustratedChoiceCard(choice.label, case == choice,
                            onClick = { settings = choice.applyTo(settings); settings.save(context) },
                            modifier = Modifier.weight(1f), tag = "key-label-case:${choice.name}") {
                            KeyLabelCaseIllustration(choice)
                        }
                    }
                }
                if (case != com.kingzcheung.xime.ui.keyboard.KeyLabelCaseChoice.LOWER)
                    Text("只改键上显示，不改输入", style = MaterialTheme.typography.bodySmall)
            }
            }
        }
        // 组尾附一行（如「按键与手势 › 角标与长按」末尾指去「自定义按键」改每个键）；收起时不画。
        if (expanded && trailing != null) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            trailing()
        }
    })
}

/**
 * 「长按时长」下面那行：现在各种长按实际按多久（所有键盘共用）。角标不是「长按输入」时不写角标；
 * 删除键连删、空格、候选和工具栏的长按不归这根滑条管，写明免得以为坏了。
 */
internal fun longPressDurationNote(settings: com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences, cornerLongPress: Boolean): String {
    val letters = millisLabel(settings.scaledLongPressMs(com.kingzcheung.xime.ui.keyboard.LETTER_BUBBLE_LONG_PRESS_MS))
    val digits = millisLabel(settings.scaledLongPressMs(com.kingzcheung.xime.ui.keyboard.T9_DIGIT_LONG_PRESS_MS))
    // 每种情况一整句字面量：界面英文表按整句匹配（en.tsv）。
    return if (cornerLongPress) {
        val corners = symbolLongPressLabel(settings.symbolLongPressSeconds)
        "长按输入角标 $corners 秒，字母键长按列表 $letters 秒，九键长按数字 $digits 秒。所有键盘共用；删除键连删、空格、候选和工具栏的长按另算"
    } else "字母键长按列表 $letters 秒，九键长按数字 $digits 秒。所有键盘共用；删除键连删、空格、候选和工具栏的长按另算"
}

private fun millisLabel(ms: Long): String =
    String.format(java.util.Locale.ROOT, "%.2f", ms / 1000f).trimEnd('0').trimEnd('.')

/** 0.3、0.25、1：去掉多余的 0。 */
internal fun symbolLongPressLabel(seconds: Float): String =
    String.format(java.util.Locale.ROOT, "%.2f", normalizeSymbolLongPressSeconds(seconds)).trimEnd('0').trimEnd('.')

/** 用笔的三个开关一行一个（同「手写边写边识别」的排法）。 */
@Composable
private fun PenSwitchRow(title: String, summary: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.settingsSearchAnchor(title, bleed = 16.dp, bleedVertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, colors = settingsSwitchColors(), modifier = Modifier.testTag(tag), onCheckedChange = onChange)
    }
}
