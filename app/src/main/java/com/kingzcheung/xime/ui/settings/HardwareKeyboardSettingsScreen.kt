package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.HardwareArrowKeys
import com.kingzcheung.xime.settings.HardwareCandidateMode
import com.kingzcheung.xime.settings.HardwareKeyboardPreferences

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwareKeyboardSettingsContent(onBack: () -> Unit) {
    val context = LocalContext.current
    var options by remember { mutableStateOf(HardwareKeyboardPreferences.read(context)) }
    fun save(key: String, value: Boolean) {
        HardwareKeyboardPreferences.set(context, key, value)
        options = HardwareKeyboardPreferences.read(context)
    }
    KeyboardSettingsScaffold("物理键盘", onBack, preview = true,
        example = com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Example.Hardware) { modifier ->
        Column(modifier.settingsVerticalScroll()
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("语言切换", style = MaterialTheme.typography.titleMedium)
            HardwareOption("Ctrl + 空格", "依次切换已启用的语言", options.ctrlSpace) { save("ctrl_space", it) }
            HardwareOption("单独轻按 Shift", "在当前语言和英文之间切换", options.shiftTap) { save("shift_tap", it) }
            Text("工具快捷键", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.settingsSearchAnchor("工具快捷键", bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth())
            HardwareOption("Ctrl / Alt 组合键", "关闭后，由当前应用处理以下组合键", options.toolShortcuts) { save("tool_shortcuts", it) }
            Text("Ctrl + .：切换中英文标点(英文模式固定半角)。\nCtrl + 回车：发送。\nAlt + V：打开或关闭剪贴板，方向键选择，回车粘贴并关闭，Esc 取消。\nAlt + H：开始或停止语音输入。\nSYM 键（有的全键盘手机）：打开或关闭符号页。", style = MaterialTheme.typography.bodyMedium)
            Text("候选翻页", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.settingsSearchAnchor("候选翻页", bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth())
            HardwareArrowKeysOption(options.arrowKeys) {
                HardwareKeyboardPreferences.setArrowKeys(context, it)
                options = HardwareKeyboardPreferences.read(context)
            }
            Text("有候选时用这些键翻页，可多选",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CandidatePageOption("减号和等号", "− 上一页 / = 下一页", "page_minus_equals", options.pageMinusEquals) {
                save("page_minus_equals", it)
            }
            CandidatePageOption("中括号", "[ 上一页 / ] 下一页", "page_brackets", options.pageBrackets) {
                save("page_brackets", it)
            }
            CandidatePageOption("逗号和句号", ", 上一页 / . 下一页(含 < / >)", "page_comma_period", options.pageCommaPeriod) {
                save("page_comma_period", it)
            }
            Text("组词时按 Shift + Delete 或 Shift + Backspace 可删除或降权高亮候选（2 秒内可撤销）；触屏长按或鼠标右键点击候选可打开固定、拆词与忘记菜单。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("候选窗口", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.settingsSearchAnchor("候选窗口", bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth())
            val screenKeyboardNote = if (options.showScreenKeyboard) "已开启显示屏幕键盘，不显示独立候选窗与悬浮工具栏" else null
            CandidateWindowModeOption(options.candidateMode, lockMessage = screenKeyboardNote) { mode ->
                HardwareKeyboardPreferences.setCandidateMode(context, mode)
                options = HardwareKeyboardPreferences.read(context)
            }
            if (!options.showScreenKeyboard && options.candidateMode == HardwareCandidateMode.FIXED_BOTTOM) {
                HardwareOption("底部候选", "固定在屏幕底部时，候选栏与屏幕等宽",
                    options.bottomBar) { save("bottom_bar", it) }
                BottomCandidatesLegend(options.bottomBar)
            }
            HardwareOption("在候选窗显示联想词",
                if (options.showToolbar) "组词候选、联想词和英文补全统一在同一候选窗显示；关闭后联想词在工具栏显示"
                else "组词候选、联想词和英文补全统一在同一候选窗显示；工具栏已隐藏，关闭后将不显示联想词和英文补全",
                options.associationInWindow,
                lockMessage = screenKeyboardNote) { save("association_in_window", it) }
            HardwareOption("自动避开输入区域", "自动调整位置，避免遮挡正在输入的文字", options.avoidEditor,
                lockMessage = screenKeyboardNote) { save("avoid_editor", it) }
            Text("悬浮工具栏", style = MaterialTheme.typography.titleMedium)
            // 连接物理键盘时允许始终使用原来的完整屏幕键盘，按物理键也不自动收起（用户 12-10）。
            HardwareOption("显示屏幕键盘", "连接物理键盘时仍使用完整屏幕键盘，不收起为悬浮工具栏", options.showScreenKeyboard) {
                save("show_screen_keyboard", it)
            }
            val fixedNote = options.fixedEdge?.let { "工具栏已固定在${it.label}，此选项不可用" }
            val hiddenNote = screenKeyboardNote ?: if (options.showToolbar) null else "工具栏已隐藏，此选项不可用"
            HardwareOption("显示工具栏", "关闭后仅在输入时显示候选窗，快捷键仍可使用", options.showToolbar,
                lockMessage = screenKeyboardNote) {
                save("show_toolbar", it)
            }
            FloatingBarEdgeOption(options.fixedEdge, lockMessage = hiddenNote) {
                HardwareKeyboardPreferences.setFixedEdge(context, it)
                options = HardwareKeyboardPreferences.read(context)
            }
            HardwareOption("靠边停靠", "将工具栏拖至屏幕边缘时自动停靠", options.dockAtEdge,
                lockMessage = hiddenNote ?: fixedNote) { save("dock_edge", it) }
            HardwareOption("锁定工具栏位置", "锁定后无法拖动工具栏", options.lockPosition,
                lockMessage = hiddenNote ?: fixedNote) { save("lock_position", it) }
            Text(if (options.lockPosition || options.fixedEdge != null) "长按语言键选择语言。" else "拖动可移动工具栏，长按语言键可选择语言。",
                style = MaterialTheme.typography.bodyMedium)
            // 浮窗上放哪些按钮（11-27）：展开屏幕键盘、语言键一直在；12-10 对齐 Windows 版收起/展开与自定义快捷符号。
            // 表情到设置这几个就是屏幕工具栏的按钮，存的键和默认值在按钮表里（HardwareToolbarButtons.kt）。
            Text("工具栏按钮", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.settingsSearchAnchor("工具栏按钮", bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth())
            HardwareOption("展开工具栏", "显示全部已启用按钮与自定义符号；也可点工具栏上的 ⋯ / ‹ 切换", options.toolbarExpanded,
                lockMessage = hiddenNote) { save("toolbar_expanded", it) }
            HardwareOption("中英文标点", "在工具栏显示 °，/ ., 标点切换按钮", options.toolbarPunctuation,
                lockMessage = hiddenNote) { save("toolbar_punctuation", it) }
            HardwareOption("表情", "在工具栏显示表情按钮", options.toolbarEmoji,
                lockMessage = hiddenNote) { save(HardwareToolbarButton.EMOJI.key, it) }
            HardwareOption("剪贴板", "在工具栏显示剪贴板按钮", options.toolbarClipboard,
                lockMessage = hiddenNote) { save(HardwareToolbarButton.CLIPBOARD.key, it) }
            HardwareOption("语音", "在工具栏显示语音按钮", options.toolbarVoice,
                lockMessage = hiddenNote) { save(HardwareToolbarButton.VOICE.key, it) }
            HardwareOption("手写", "在工具栏显示手写按钮，可在手写面板切换至公式输入", options.toolbarHandwriting,
                lockMessage = hiddenNote) { save(HardwareToolbarButton.HANDWRITING.key, it) }
            HardwareOption("设置按钮", "在工具栏显示设置齿轮按钮", options.toolbarSettings,
                lockMessage = hiddenNote) { save(HardwareToolbarButton.SETTINGS.key, it) }
            HardwareCustomSymbolsCard(
                symbols = options.toolbarSymbols,
                lockMessage = hiddenNote,
                onChange = { next ->
                    HardwareKeyboardPreferences.setToolbarSymbols(context, next)
                    options = HardwareKeyboardPreferences.read(context)
                },
            )
            HardwareOption(
                "收起时保留自定义符号",
                "工具栏收起时仍显示已添加的自定义符号",
                options.toolbarSymbolsCollapsed,
                lockMessage = hiddenNote ?: if (options.toolbarSymbols.isEmpty()) "请先添加自定义符号" else null,
            ) { save("toolbar_symbols_collapsed", it) }
            Text("鼠标", style = MaterialTheme.typography.titleMedium)
            HardwareOption("鼠标侧键", "输入时，后退键删除一个字母，前进键执行空格键操作", options.mouseSideButtons) {
                save("mouse_side_buttons", it)
            }
            Text("滚轮可滚动候选栏和分类栏，右键单击相当于长按。", style = MaterialTheme.typography.bodyMedium)
            Text("手柄", style = MaterialTheme.typography.titleMedium)
            HardwareOption("手柄操作", "使用手柄选择屏幕键盘上的按键", options.gamepad) { save("gamepad", it) }
            Text("十字键选键，A 按下，X 删除，Y 空格，B 返回；LB、RB 翻候选，LT 大写，RT 换语言，" +
                "Start 回车，Select 符号。手指碰屏幕就回到触屏。", style = MaterialTheme.typography.bodyMedium)
            Text("游戏", style = MaterialTheme.typography.titleMedium)
            HardwareOption("游戏直通", "游戏中隐藏屏幕键盘，按键由游戏直接处理",
                options.gamePassthrough) { save("game_passthrough", it) }
            PassthroughAppsSection(options.passthroughApps) { app, on ->
                HardwareKeyboardPreferences.setPassthroughApp(context, app, on)
                options = HardwareKeyboardPreferences.read(context)
            }
        }
    }
}

/**
 * 独立候选窗口位置模式：与悬浮工具栏位置彻底解耦。
 */
@Composable
private fun CandidateWindowModeOption(
    selected: HardwareCandidateMode,
    lockMessage: String? = null,
    onSelect: (HardwareCandidateMode) -> Unit,
) {
    val detail = when (selected) {
        HardwareCandidateMode.FOLLOW_CURSOR -> "显示在当前输入位置附近；光标信息缺失时回到候选窗记忆位置，也可直接拖动调节"
        HardwareCandidateMode.FIXED_BOTTOM -> "始终显示在屏幕底部，不受工具栏位置影响"
        HardwareCandidateMode.FREE_FLOAT -> "自由拖动候选窗口并独立记忆位置，不受工具栏位置影响"
        HardwareCandidateMode.FIXED_TOP -> "始终显示在屏幕顶部，不受工具栏位置影响"
    }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.settingsSearchAnchor("候选窗口位置", bleed = 8.dp, bleedVertical = 4.dp)
                .fillMaxWidth()
                .alpha(if (lockMessage == null) 1f else 0.6f)
                .padding(16.dp),
        ) {
            Text("候选窗口位置", style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            lockMessage?.let { SettingsLockNote(it) }
            SettingsSegmented(
                options = HardwareCandidateMode.entries,
                selected = selected,
                label = { it.label },
                tag = "hardware-candidate-mode",
                modifier = Modifier.padding(top = 10.dp),
                key = { it.key },
                onSelect = { if (lockMessage == null) onSelect(it) },
            )
        }
    }
}

/**
 * 浮窗位置：自由拖动（默认，和原来一样），或固定在顶部、底部、左侧、右侧。
 * 固定后工具条贴那一边、不能拖，不影响独立候选窗口的位置模式。
 */
@Composable
private fun FloatingBarEdgeOption(selected: com.kingzcheung.xime.settings.HardwareToolbarEdge?,
                                  lockMessage: String? = null,
                                  onSelect: (com.kingzcheung.xime.settings.HardwareToolbarEdge?) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.settingsSearchAnchor("工具栏位置", bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth()
            .alpha(if (lockMessage == null) 1f else 0.6f)
            .padding(16.dp)) {
            Text("工具栏位置", style = MaterialTheme.typography.titleSmall)
            Text("固定在屏幕边缘后，无法拖动工具栏",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            lockMessage?.let { SettingsLockNote(it) }
            // 12-07：五档一档一行的单选改成一条分段按钮。
            SettingsSegmented(listOf<com.kingzcheung.xime.settings.HardwareToolbarEdge?>(null) +
                com.kingzcheung.xime.settings.HardwareToolbarEdge.entries, selected,
                { it?.label ?: "自由拖动" }, "hardware-fixed-edge", Modifier.padding(top = 10.dp),
                key = { it?.key ?: "free" }, onSelect = { if (lockMessage == null) onSelect(it) })
        }
    }
}

/** 「底部候选」图例：屏幕底部，开着是整宽带编号的候选栏，关着是普通候选长条。 */
@Composable
private fun BottomCandidatesLegend(on: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    SettingsLegend("bottom-candidates-legend") {
        Box(Modifier.fillMaxWidth().height(64.dp).background(MaterialTheme.colorScheme.surface,
            androidx.compose.foundation.shape.RoundedCornerShape(4.dp))) {
            Text("屏幕底部", Modifier.align(Alignment.TopStart).padding(6.dp), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val words = listOf("你好", "拟好", "你号", "泥好", "倪浩")
            Row(
                (if (on) Modifier.fillMaxWidth() else Modifier.padding(bottom = 6.dp)).align(Alignment.BottomCenter)
                    .background(primary.copy(alpha = 0.22f), androidx.compose.foundation.shape.RoundedCornerShape(if (on) 0.dp else 6.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                words.forEachIndexed { index, word ->
                    Text(if (on) "${index + 1} $word" else word, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
        Text(if (on) "在屏幕底部显示，按数字键选词" else "标准候选栏",
            style = MaterialTheme.typography.labelSmall, color = primary)
    }
}

@Composable
private fun HardwareOption(title: String, detail: String, checked: Boolean,
                           /** 当前用不上时写原因：整行置灰、点不动，原因写在说明下面；存的值不变。 */
                           lockMessage: String? = null, onChange: (Boolean) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.settingsSearchAnchor(title, bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth()
            .toggleable(checked, enabled = lockMessage == null, role = Role.Switch, onValueChange = onChange)
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp).alpha(if (lockMessage == null) 1f else 0.6f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                lockMessage?.let { SettingsLockNote(it) }
            }
            Switch(checked = checked, onCheckedChange = null, enabled = lockMessage == null)
        }
    }
}

/**
 * 按应用直通（#265）：游戏直通认不出的应用（远程桌面、没标成游戏的模拟器）单独打开。
 * 列出最近用实体键盘打字的那个应用和已经打开直通的应用，每个一行开关；不读手机上装了哪些应用。
 */
@Composable
private fun PassthroughAppsSection(selected: Set<String>, onChange: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    // 进这一页时记下的最近应用；开关以后行不挪位置。
    val last = remember { HardwareKeyboardPreferences.lastApp(context) }
    val apps = remember(selected) { (listOfNotNull(last) + selected.sorted()).distinct() }
    Text("按应用直通", style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.settingsSearchAnchor("按应用直通", bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth())
    Text("已启用的应用会直接接收按键，不显示屏幕键盘。请先在目标应用中使用实体键盘输入，再返回此页启用。",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    apps.forEach { app ->
        val checked = app in selected
        val label = remember(app) { passthroughAppLabel(context, app) }
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().testTag("hardware-passthrough-app:$app")
                .toggleable(checked, role = Role.Switch) { onChange(app, it) }
                .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    androidx.compose.material3.Text(label, style = MaterialTheme.typography.titleSmall)
                    androidx.compose.material3.Text(app, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = checked, onCheckedChange = null)
            }
        }
    }
}

/** 应用名；查不到（看不到这个应用、已卸载）时用包名。 */
private fun passthroughAppLabel(context: android.content.Context, packageName: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
}.getOrDefault(packageName)

@Composable
private fun HardwareArrowKeysOption(
    selected: HardwareArrowKeys,
    onSelect: (HardwareArrowKeys) -> Unit,
) {
    val detail = when (selected) {
        HardwareArrowKeys.CANDIDATE -> "← → 切换候选（到边界自动翻页），↑ ↓ 翻页，空格上屏高亮候选；Ctrl + ← → 移动拼音光标"
        HardwareArrowKeys.SPELLING -> "← → 在拼音编码内逐字母移动光标，↑ ↓ 翻页"
        HardwareArrowKeys.EDITOR -> "先将已输入的字母原样上屏，再移动正文光标"
    }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.settingsSearchAnchor("方向键", bleed = 8.dp, bleedVertical = 4.dp)
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text("方向键", style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingsSegmented(
                options = HardwareArrowKeys.entries,
                selected = selected,
                label = { it.label },
                tag = "hardware-arrow-keys",
                modifier = Modifier.padding(top = 10.dp),
                key = { it.key },
                onSelect = onSelect,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HardwareCustomSymbolsCard(
    symbols: List<String>,
    lockMessage: String? = null,
    onChange: (List<String>) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val enabled = lockMessage == null
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.settingsSearchAnchor("自定义符号", bleed = 8.dp, bleedVertical = 4.dp)
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.6f)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("自定义符号", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "在工具栏添加快捷符号，点按直接上屏（成对括号自动居中光标）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (symbols.isNotEmpty()) {
                    TextButton(onClick = { onChange(emptyList()) }, enabled = enabled) {
                        Text("清空")
                    }
                }
            }
            lockMessage?.let { SettingsLockNote(it) }
            if (symbols.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    symbols.forEach { sym ->
                        InputChip(
                            selected = true,
                            enabled = enabled,
                            onClick = { onChange(symbols - sym) },
                            label = { androidx.compose.material3.Text(sym) },
                            trailingIcon = {
                                Icon(Icons.Default.Close, contentDescription = "移除", modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("hardware-custom-symbol-chip:$sym"),
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.replace("\n", "").replace("\r", "").take(HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOL_LENGTH) },
                    enabled = enabled && symbols.size < HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOLS,
                    singleLine = true,
                    placeholder = { Text("输入自定义符号") },
                    modifier = Modifier.weight(1f).testTag("hardware-custom-symbol-input"),
                )
                Button(
                    onClick = {
                        val clean = draft.trim().take(HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOL_LENGTH)
                        if (clean.isNotEmpty() && clean !in symbols && symbols.size < HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOLS) {
                            onChange(symbols + clean)
                            draft = ""
                        }
                    },
                    enabled = enabled && draft.trim().isNotEmpty() &&
                        draft.trim() !in symbols &&
                        symbols.size < HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOLS,
                    modifier = Modifier.testTag("hardware-custom-symbol-add"),
                ) {
                    Text("添加")
                }
            }
            Text(
                "点击下方常用符号可快速添加或移除（最多 12 个）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HardwareKeyboardPreferences.PRESET_TOOLBAR_SYMBOLS.forEach { preset ->
                    val active = preset in symbols
                    FilterChip(
                        selected = active,
                        enabled = enabled && (active || symbols.size < HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOLS),
                        onClick = {
                            if (active) onChange(symbols - preset)
                            else if (symbols.size < HardwareKeyboardPreferences.MAX_TOOLBAR_SYMBOLS) onChange(symbols + preset)
                        },
                        label = { androidx.compose.material3.Text(preset) },
                        modifier = Modifier.testTag("hardware-preset-symbol:$preset"),
                    )
                }
            }
        }
    }
}

@Composable
private fun CandidatePageOption(title: String, detail: String, key: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.settingsSearchAnchor(title, bleed = 8.dp, bleedVertical = 4.dp).fillMaxWidth().testTag("hardware-$key")
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Checkbox(checked = checked, onCheckedChange = null)
        }
    }
}
