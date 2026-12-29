package com.kingzcheung.xime

import android.os.Bundle
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import com.kingzcheung.xime.ui.settings.settingsSwitchColors
import kotlin.math.roundToInt
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import com.kingzcheung.xime.ui.keyboard.ShiftKeyIcons
import androidx.compose.material.icons.automirrored.filled.Backspace
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.letterKeySpan
import com.kingzcheung.xime.ui.keyboard.letterKeyboardFrame
import com.kingzcheung.xime.ui.keyboard.resolvedQwertyStagger
import androidx.compose.material.icons.filled.MoreVert
import com.kingzcheung.xime.ui.settings.DictionaryEmptyLine
import com.kingzcheung.xime.ui.settings.SettingsListRow
import com.kingzcheung.xime.ui.settings.SettingsNote
import com.kingzcheung.xime.ui.settings.SettingsRowDivider
import com.kingzcheung.xime.ui.settings.SettingsSection
import com.kingzcheung.xime.ui.settings.settingsVerticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.settings.*
import com.kingzcheung.xime.ui.keyboard.customLayoutKeyColors
import com.kingzcheung.xime.ui.theme.XimeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CustomLayoutActivity : ComponentActivity() {
    companion object {
        const val EXTRA_LANGUAGE = "layout_menu_language"
        const val EXTRA_EDIT_LAYOUT_ID = "edit_layout_id"
        const val EXTRA_COPY_BUILTIN_ID = "copy_builtin_id"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { com.kingzcheung.xime.ui.i18n.ProvideUiTranslations {
            var darkMode by remember { mutableIntStateOf(SettingsPreferences.getDarkMode(this)) }
            var themeId by remember { mutableStateOf(SettingsPreferences.getKeyboardTheme(this)) }
            DisposableEffect(Unit) {
                val prefs = SettingsPreferences.getPrefsPublic(this@CustomLayoutActivity)
                val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                    darkMode = SettingsPreferences.getDarkMode(this@CustomLayoutActivity)
                    themeId = SettingsPreferences.getKeyboardTheme(this@CustomLayoutActivity)
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            val dark = when (darkMode) { 0 -> false; 1 -> true; else -> isSystemInDarkTheme() }
            SideEffect {
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            // Match MainActivity and the IME: do not fall back to the YAML dark-theme ID.
            XimeTheme(darkTheme = dark, themeId = themeId) {
                Surface(Modifier.fillMaxSize()) { com.kingzcheung.xime.ui.settings.SettingsWidthLimit {
                    CustomLayoutManager(themeId, dark,
                        initialLanguage = intent.getStringExtra(EXTRA_LANGUAGE)?.let(InputLanguage::fromId),
                        editSymbols = intent.getBooleanExtra("edit_symbols", false),
                        symbolTarget = intent.getStringExtra("symbol_target"),
                        createNew = savedInstanceState == null && intent.getBooleanExtra("create_layout", false),
                        initialEditLayoutId = if (savedInstanceState == null) intent.getStringExtra(EXTRA_EDIT_LAYOUT_ID) else null,
                        initialCopyBuiltinId = if (savedInstanceState == null) intent.getStringExtra(EXTRA_COPY_BUILTIN_ID) else null) { finish() }
                } }
            }
        }}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomLayoutManager(themeId: String, dark: Boolean, createNew: Boolean = false,
    editSymbols: Boolean = false, symbolTarget: String? = null, initialLanguage: InputLanguage? = null,
    initialEditLayoutId: String? = null, initialCopyBuiltinId: String? = null, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var layouts by remember { mutableStateOf<List<CustomKeyboardLayout>>(emptyList()) }
    var enabledSchemas by remember { mutableStateOf<List<String>>(emptyList()) }
    var currentSchema by remember { mutableStateOf("") }
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var rowText by rememberSaveable { mutableStateOf("") }
    var widthText by rememberSaveable { mutableStateOf("") }
    var red by rememberSaveable { mutableStateOf(false) }
    var redMoved by rememberSaveable { mutableStateOf(true) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var importedExactSwipe by remember { mutableStateOf(DoublePinyinSchemes.importedExactSwipe(context)) }
    var deleteTarget by remember { mutableStateOf<CustomKeyboardLayout?>(null) }
    var renameTarget by remember { mutableStateOf<CustomKeyboardLayout?>(null) }
    var discard by remember { mutableStateOf(false) }
    var symbols by rememberSaveable { mutableStateOf(editSymbols) }
    // 首次读取期间旋转也要继续新建。恢复已有草稿时，不能再用空白布局覆盖它。
    var pendingCreate by rememberSaveable { mutableStateOf(createNew) }
    var pendingEditId by rememberSaveable { mutableStateOf(initialEditLayoutId) }
    var pendingCopyId by rememberSaveable { mutableStateOf(initialCopyBuiltinId) }
    if (symbols) {
        com.kingzcheung.xime.ui.settings.QwertySymbolEditor(
            onBack = { if (editSymbols) close() else symbols = false }, initialTarget = symbolTarget)
        return
    }
    fun edit(layout: CustomKeyboardLayout) {
        id = layout.id; name = layout.name; rowText = layout.withSpareSlot().rows.joinToString("/") { it.joinToString(",") }
        widthText = encodeWidths(layout.widths)
        red = layout.redVowels; redMoved = layout.redMoved; selected = null; message = ""
    }
    fun refreshState() {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    Triple(
                        CustomKeyboardLayouts.load(context),
                        SchemaManager.getEnabledSchemas(context),
                        SettingsPreferences.getCurrentSchema(context),
                    )
                }
            }.onSuccess { (loaded, enabled, current) ->
                layouts = loaded
                enabledSchemas = enabled
                currentSchema = current
                if (id == null) {
                    when {
                        pendingEditId != null -> {
                            loaded.firstOrNull { it.id == pendingEditId }?.let(::edit)
                            pendingEditId = null
                        }
                        pendingCopyId != null -> {
                            pendingCopyId?.let { copyId ->
                                BuiltinLetterLayouts.find(copyId)?.let { preset ->
                                    edit(preset.copy(id = CustomKeyboardLayout.fresh().id, name = (preset.name.take(27) + " 副本")))
                                }
                            }
                            pendingCopyId = null
                        }
                        pendingCreate -> {
                            edit(CustomKeyboardLayout.fresh())
                            pendingCreate = false
                        }
                    }
                }
            }.onFailure { message = "无法读取布局：${it.message}" }
        }
    }
    fun draft() = CustomKeyboardLayout(id.orEmpty(), name.trim(), rowText.split('/').map { it.split(',') }, red, redMoved,
        decodeWidths(widthText))
    fun update(layout: CustomKeyboardLayout) {
        rowText = layout.rows.joinToString("/") { it.joinToString(",") }
        widthText = encodeWidths(layout.widths)
    }
    fun back() { if (id != null) discard = true else close() }
    BackHandler { back() }
    LaunchedEffect(Unit) { refreshState() }
    DisposableEffect(context) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == CustomKeyboardLayouts.STATUS) message = prefs.getString(key, "").orEmpty()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(if (id == null) "自定义布局" else "编辑布局") },
                navigationIcon = {
                    IconButton(onClick = { back() }, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (id == null) {
                        IconButton(onClick = { if (!busy) edit(CustomKeyboardLayout.fresh()) }, enabled = !busy) {
                            Icon(Icons.Default.Add, contentDescription = "新建布局")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface)
            )
        },
    ) { paddingValues ->
    val page = Modifier.fillMaxSize().padding(paddingValues).imePadding()
    if (id == null) {
        com.kingzcheung.xime.ui.settings.LayoutMenuManagement(initialLanguage, message, page) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                com.kingzcheung.xime.ui.settings.SettingsGroupTitle("我创建的布局")
                if (layouts.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        DictionaryEmptyLine("还没有自定义布局，点下方按钮新建或复制内置布局")
                    }
                } else {
                    layouts.forEach { layout ->
                        val usedBy = com.kingzcheung.xime.ui.settings.CustomLayoutUsageResolver.usedByLabels(
                            layoutId = layout.id,
                            currentSchema = currentSchema,
                            enabledSchemas = enabledSchemas,
                            letterLanguages = LetterLayouts.languagesUsing(context, layout.id),
                        )
                        com.kingzcheung.xime.ui.settings.CustomLayoutPreviewCard(
                            layout = layout,
                            usedBy = usedBy,
                            isCurrent = currentSchema == layout.id,
                            enabled = !busy,
                            onEdit = { edit(layout) },
                            onRename = { renameTarget = layout },
                            onCopy = { edit(layout.copy(id = CustomKeyboardLayout.fresh().id, name = (layout.name.take(27) + " 副本"))) },
                            onViewFiles = {
                                val encodedName = android.net.Uri.encode(layout.name)
                                val route = "${com.kingzcheung.xime.ui.settings.SettingsRoutes.RimeFileBrowser}?schemaId=${layout.id}&schemaName=$encodedName"
                                context.startActivity(com.kingzcheung.xime.service.settingsActivityIntent(context, route))
                            },
                            onDelete = { deleteTarget = layout },
                        )
                    }
                }
                com.kingzcheung.xime.ui.settings.AddCustomLayoutButton(enabled = !busy) {
                    edit(CustomKeyboardLayout.fresh())
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                com.kingzcheung.xime.ui.settings.SettingsGroupTitle("内置特色布局")
                BuiltinLetterLayouts.all.forEach { preset ->
                    val presetEnabled = preset.id in enabledSchemas
                    com.kingzcheung.xime.ui.settings.BuiltinLayoutPreviewCard(
                        layout = preset,
                        enabledInMenu = presetEnabled,
                        isCurrent = currentSchema == preset.id,
                        busy = busy,
                        onToggleEnabled = { turnOn ->
                            busy = true
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        val list = SchemaManager.getEnabledSchemas(context).toMutableList()
                                        if (turnOn) {
                                            if (preset.id !in list) list.add(preset.id)
                                        } else {
                                            if (list.size <= 1) error("至少保留一个启用方案")
                                            list.remove(preset.id)
                                        }
                                        SchemaManager.setEnabledSchemas(context, list)
                                        if (!turnOn) com.kingzcheung.xime.rime.RimeConfigHelper.moveOffDisabledSchema(context)
                                        com.kingzcheung.xime.rime.SchemaChangeApplier.request(context)
                                    }
                                }.onSuccess {
                                    message = if (turnOn) "已启用「${preset.name}」" else "已停用「${preset.name}」"
                                    refreshState()
                                }.onFailure { message = it.message ?: "切换失败" }
                                busy = false
                            }
                        },
                        onCopyToCustom = {
                            edit(preset.copy(id = CustomKeyboardLayout.fresh().id, name = (preset.name.take(27) + " 副本")))
                        },
                    )
                }
            }
            SettingsSection(title = com.kingzcheung.xime.ui.settings.KEY_EDITOR_TITLE) {
                SettingsListRow("26键", "固定字母排列 · 各输入方案共用符号") {
                    TextButton(onClick = { symbols = true }) { Text("编辑符号") }
                }
            }
            if (layouts.any { it.mergedGroups.isNotEmpty() }) SettingsSection(title = "导入方案配合并键") {
                com.kingzcheung.xime.ui.settings.SettingsToggleItem(Icons.Filled.MoreVert, "滑动精确选字母",
                    "导入的方案（如万象 Pro）用在合并键布局上时，左滑、右滑只选键上的那一个字母。" +
                        "打开后每次部署要多编一份很大的拼写索引，带辅助码的方案可能多等几分钟；" +
                        "关着时点按和滑动都按键上任一字母查词，部署和 26 键一样快。自带拼音和双拼不受这个开关影响",
                    checked = importedExactSwipe,
                    lockMessage = if (busy) "正在应用更改" else null,
                    onCheckedChange = { on ->
                        importedExactSwipe = on
                        busy = true
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { CustomKeyboardLayouts.setImportedExactSwipe(context, on) } }
                                .onFailure { message = "无法应用：${it.message}"; importedExactSwipe = !on }
                            busy = false
                        }
                    })
            }
            SettingsNote("可调整字母排列和键宽，保留原词库。自建的单字母布局可用于英文直接输入、英文单词和日文罗马字。")
            if (message.isNotBlank()) SettingsNote(message)
        }
    } else {
        Column(page.settingsVerticalScroll().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsSection(title = "布局名称") {
            OutlinedTextField(value = name, onValueChange = { name = it.take(32) }, label = { Text("布局名称") },
                modifier = Modifier.fillMaxWidth().padding(16.dp), singleLine = true, enabled = !busy)
            }
            val layout = draft()
            SettingsSection(title = "按键排列") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("长按字母键 0.3 秒后拖动换位。点按可调宽、合并或拆分。", style = MaterialTheme.typography.bodySmall)
            if (layout.mergedGroups.isNotEmpty()) Text("左滑输入合并键的前一个字母，右滑输入后一个字母，可在「按键与手势」里关闭。",
                style = MaterialTheme.typography.bodySmall)
            Text("调宽后，同排其他键会缩窄。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val prefs = rememberKeyboardInputPreferences()
            var autoShift by remember { mutableFloatStateOf(1.5f) }
            var autoDelete by remember { mutableFloatStateOf(1.5f) }
            if (!layout.specialGrid) Text("Shift 和退格可单独调宽，默认跟随方案和屏宽。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CustomLayoutGrid(layout, selected, !busy, themeId, dark, prefs, { shift, delete ->
                autoShift = shift
                autoDelete = delete
            }, { selected = it }, { from, to ->
                val changed = layout.swap(from, to)
                if (changed == layout && from != to) message = "跨行交换需要相同宽度；请先拆分合并键。"
                update(changed)
            })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("中排显示分号键")
                    Text("在第二排增加分号键，也可长按拖到其他位置", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = layout.hasSemicolon(), onCheckedChange = { update(layout.setSemicolonEnabled(it)); selected = null }, enabled = !busy,
                    colors = settingsSwitchColors())
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { selected?.let { update(layout.merge(it)) }; selected = null },
                    enabled = !busy && selected?.let { layout.merge(it) != layout } == true) { Text("合并右侧") }
                OutlinedButton(onClick = { selected?.let { update(layout.split(it)) }; selected = null },
                    enabled = !busy && selected?.length == 2) { Text("拆分") }
                TextButton(onClick = { update(layout.copy(rows = listOf("qwertyuiop", "asdfghjkl_", "zxcvbnm").map { it.map(Char::toString) }, widths = emptyMap())); selected = null }, enabled = !busy) { Text("恢复原位") }
            }
            val adjusting = selected?.takeIf { key -> key != CustomKeyboardLayout.EMPTY_SLOT && (layout.supportsSideKey(key) || layout.rows.any { key in it }) }
            if (adjusting != null) {
                val side = layout.supportsSideKey(adjusting)
                val min = if (side) CustomKeyboardLayout.MIN_SIDE_WIDTH else CustomKeyboardLayout.MIN_WIDTH
                val value = layout.widths[adjusting] ?: when (adjusting) {
                    CustomKeyboardLayout.SHIFT -> autoShift
                    CustomKeyboardLayout.DELETE -> autoDelete
                    else -> adjusting.length.toFloat()
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("「${layoutKeyName(adjusting)}」键宽", modifier = Modifier.weight(1f))
                    Text(if (side && adjusting !in layout.widths) "自动" else "${"%.1f".format(value)} 格", style = MaterialTheme.typography.labelLarge)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("窄", style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = value.coerceIn(min, CustomKeyboardLayout.MAX_WIDTH),
                        onValueChange = { update(layout.withWidth(adjusting, it)) },
                        valueRange = min..CustomKeyboardLayout.MAX_WIDTH,
                        steps = ((CustomKeyboardLayout.MAX_WIDTH - min) * 10).roundToInt() - 1, enabled = !busy,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    Text("宽", style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = { update(layout.copy(widths = layout.widths - adjusting)) },
                        enabled = !busy && adjusting in layout.widths) { Text("默认") }
                }
            }
            }
            }
            SettingsSection(title = "按键强调") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("强调元音 A E I O U", modifier = Modifier.weight(1f))
                Switch(checked = red, onCheckedChange = { red = it }, enabled = !busy, colors = settingsSwitchColors())
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("强调改位字母", modifier = Modifier.weight(1f))
                Switch(checked = redMoved, onCheckedChange = { redMoved = it }, enabled = !busy, colors = settingsSwitchColors())
            }
            Text("开启后，对应字母的文字和按键底色随主题强调；两个选项均关闭时使用普通按键颜色。备用空位不显示在键盘中。只有开启“中排显示分号键”才增加分号按键。", style = MaterialTheme.typography.bodySmall)
            }
            }
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && layout.valid(), onClick = {
                busy = true; message = "正在保存布局…"
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { CustomKeyboardLayouts.save(context, layout); CustomKeyboardLayouts.load(context) } }
                        .onSuccess { layouts = it; id = null; message = SettingsPreferences.getPrefsPublic(context).getString(CustomKeyboardLayouts.STATUS, "已保存").orEmpty(); refreshState() }
                        .onFailure { message = "保存失败：${it.message}" }
                    busy = false
                }
            }) { Text(if (busy) "保存中…" else "保存布局") }
            if (message.isNotBlank()) SettingsNote(message)
        }
    }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("放弃未保存的修改？") },
        confirmButton = { TextButton(onClick = { discard = false; id = null }) { Text("放弃") } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } })
    deleteTarget?.let { target ->
        val usedBy = com.kingzcheung.xime.ui.settings.CustomLayoutUsageResolver.usedByLabels(
            layoutId = target.id,
            currentSchema = currentSchema,
            enabledSchemas = enabledSchemas,
            letterLanguages = LetterLayouts.languagesUsing(context, target.id),
        )
        com.kingzcheung.xime.ui.settings.DeleteCustomLayoutDialog(
            layoutName = target.name,
            usedBy = usedBy,
            onConfirm = {
                deleteTarget = null; busy = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            CustomKeyboardLayouts.delete(context, target.id)
                            com.kingzcheung.xime.rime.SchemaChangeApplier.request(context)
                        }
                    }.onSuccess {
                        message = "已删除「${target.name}」"
                        refreshState()
                    }.onFailure { message = "删除失败：${it.message}" }
                    busy = false
                }
            },
            onDismiss = { deleteTarget = null },
        )
    }
    renameTarget?.let { target ->
        com.kingzcheung.xime.ui.settings.RenameCustomLayoutDialog(
            currentName = target.name,
            onConfirm = { newName ->
                renameTarget = null; busy = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            CustomKeyboardLayouts.rename(context, target.id, newName)
                            com.kingzcheung.xime.rime.SchemaChangeApplier.request(context)
                        }
                    }.onSuccess {
                        message = "已重命名为「$newName」"
                        refreshState()
                    }.onFailure { message = "重命名失败：${it.message}" }
                    busy = false
                }
            },
            onDismiss = { renameTarget = null },
        )
    }
}

// 编辑器里一个按键的位置和实际宽度；单独调过宽度的键在网格里也是那个宽窄。
private fun layoutKeyName(key: String) = when (key) {
    CustomKeyboardLayout.SHIFT -> "Shift"
    CustomKeyboardLayout.DELETE -> "退格"
    else -> key.uppercase()
}

private data class LayoutKeyPlacement(val key: String, val x: Dp, val y: Dp, val width: Dp)

@Composable
private fun CustomLayoutGrid(layout: CustomKeyboardLayout, selected: String?, enabled: Boolean, theme: String, dark: Boolean,
    prefs: com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences, onDefaults: (Float, Float) -> Unit,
    onSelect: (String) -> Unit, onSwap: (String, String) -> Unit) {
    val accent = com.kingzcheung.xime.ui.theme.KeyboardThemes.getPrimaryColor(theme, dark)
    val keyBackground = com.kingzcheung.xime.ui.theme.KeyboardThemes.getKeyBackgroundColor(theme, dark)
    val keyForeground = com.kingzcheung.xime.ui.theme.KeyboardThemes.getKeyTextColor(theme, dark)
    val bounds = remember { mutableMapOf<String, Rect>() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var anchor by remember { mutableStateOf(Offset.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val currentSwap by rememberUpdatedState(onSwap)
    val config = LocalViewConfiguration.current
    val density = LocalDensity.current
    val dragConfig = remember(config) { object : ViewConfiguration by config { override val longPressTimeoutMillis = 300L } }
    CompositionLocalProvider(LocalViewConfiguration provides dragConfig) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val gridHeight = (layout.rows.size * 64 - 6).coerceAtLeast(186).dp
            BoxWithConstraints(Modifier.fillMaxWidth().height(gridHeight).onGloballyPositioned { origin = it.boundsInRoot().topLeft }) {
                val slot = (maxWidth - 27.dp) / 10
                val pitch = slot + 3.dp
                val frame = letterKeyboardFrame(layout.typingRows())
                val stagger = resolvedQwertyStagger(prefs.qwertyStagger, prefs.qwertyStaggerCustom, pitch.value, null)
                val geometry = frame?.geometry(pitch.value, stagger)
                if (geometry != null) SideEffect { onDefaults(geometry.outerKeyWeight, geometry.deleteKeyWeight) }
                val positions = layout.rows.flatMapIndexed { rowIndex, row ->
                    val bottom = geometry?.takeIf { rowIndex == 2 }
                    val shift = bottom?.let { layout.sideWidth(CustomKeyboardLayout.SHIFT) ?: it.outerKeyWeight } ?: 0f
                    val delete = bottom?.let { layout.sideWidth(CustomKeyboardLayout.DELETE) ?: it.deleteKeyWeight } ?: 0f
                    val letters = bottom?.bottomLetterWeight ?: row.sumOf { it.length }.toFloat()
                    val scale = if (bottom != null) 10f / (shift + letters + delete) else 1f
                    val spans = row.map { layout.widths[it] ?: letterKeySpan(it, true, prefs.evenMergedKeys) }
                    val perSpan = letters / spans.sum().coerceAtLeast(.001f)
                    var column = if (bottom == null) (10 - letters) / 2f else 0f
                    buildList<LayoutKeyPlacement> {
                        fun place(key: String, units: Float) {
                            val width = units * scale
                            add(LayoutKeyPlacement(key, pitch * column, 64.dp * rowIndex,
                                (pitch * width - 3.dp).coerceAtLeast(1.dp)))
                            column += width
                        }
                        if (bottom != null) place(CustomKeyboardLayout.SHIFT, shift)
                        row.forEachIndexed { index, key -> place(key, spans[index] * perSpan) }
                        if (bottom != null) place(CustomKeyboardLayout.DELETE, delete)
                    }
                }
                positions.forEach { placement ->
                    val letter = placement.key
                    key(letter) {
                        val side = layout.supportsSideKey(letter)
                        val isDragging = dragging == letter
                        val position by animateOffsetAsState(
                            if (isDragging) pointer - origin - anchor else with(density) { Offset(placement.x.toPx(), placement.y.toPx()) },
                            animationSpec = if (isDragging) snap() else tween(180), label = "layout-key-position")
                        val scale by animateFloatAsState(if (isDragging) 1.06f else 1f, tween(120), label = "layout-key-lift")
                        val emptyOutline = if (target == letter || selected == letter) accent else MaterialTheme.colorScheme.outlineVariant
                        val colors = customLayoutKeyColors(layout, letter, keyBackground, keyForeground, accent)
                        Surface(color = if (letter == CustomKeyboardLayout.EMPTY_SLOT) androidx.compose.ui.graphics.Color.Transparent else colors.first, contentColor = colors.second, shape = RoundedCornerShape(9.dp),
                            shadowElevation = if (isDragging) 6.dp else 0.dp,
                            border = if (letter == CustomKeyboardLayout.EMPTY_SLOT) null else BorderStroke(if (target == letter || selected == letter) 2.dp else 1.dp,
                                if (target == letter || selected == letter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
                                .drawBehind {
                                    if (letter == CustomKeyboardLayout.EMPTY_SLOT) drawRoundRect(emptyOutline,
                                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(9.dp.toPx()),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx(),
                                            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
                                }
                                .width(placement.width).height(58.dp)
                                .zIndex(if (isDragging) 1f else 0f).graphicsLayer { scaleX = scale; scaleY = scale }
                                .semantics { contentDescription = if (side) "${layoutKeyName(letter)}，点按调宽" else if (letter == CustomKeyboardLayout.EMPTY_SLOT) "备用空位，长按拖动" else "按键${letter.uppercase()}，长按拖动" }
                                .onGloballyPositioned { bounds[letter] = it.boundsInRoot() }
                                .clickable(enabled) { onSelect(letter) }
                                .pointerInput(letter, enabled, layout.rows) {
                                    if (enabled && !side) detectDragGesturesAfterLongPress(
                                        onDragStart = { local -> anchor = local; pointer = (bounds[letter]?.topLeft ?: Offset.Zero) + local; dragging = letter },
                                        onDragEnd = { target?.let { currentSwap(letter, it) }; dragging = null; target = null },
                                        onDragCancel = { dragging = null; target = null },
                                        onDrag = { change, delta -> change.consume(); pointer += delta
                                            target = bounds.entries.firstOrNull { it.key != letter && it.key in layout.rows.flatten() && it.value.contains(pointer) }?.key })
                                }) {
                            Box(contentAlignment = Alignment.Center) {
                                if (side) Icon(
                                    if (letter == CustomKeyboardLayout.SHIFT) ShiftKeyIcons.Off else Icons.AutoMirrored.Filled.Backspace,
                                    contentDescription = null, modifier = Modifier.padding(3.dp).size(20.dp), tint = keyForeground)
                                else LayoutKeyLabel(layout, letter, placement.width, colors, accent, keyForeground)
                            }
                        }
                    }
                }
            }
            dragging?.let { dragKey ->
                Text("${dragKey.uppercase()} → ${target?.uppercase() ?: "拖到目标按键"}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun LayoutKeyLabel(layout: CustomKeyboardLayout, letter: String, width: Dp,
    colors: Pair<androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color>,
    accent: androidx.compose.ui.graphics.Color, keyForeground: androidx.compose.ui.graphics.Color) {
    val density = LocalDensity.current
    val label = if (letter == CustomKeyboardLayout.EMPTY_SLOT) "空位" else letter.uppercase()
    // 单字符被裁也不会换行，直接按键帽内宽设字号；双字符按排版结果缩小。
    val fontSize = if (label.length == 1) with(density) {
        (width - 3.dp).toSp().value.coerceIn(3f, 19f).sp
    } else 17.sp
    androidx.compose.foundation.text.BasicText(
        com.kingzcheung.xime.ui.keyboard.customLayoutLabel(layout, label, colors.first, accent, keyForeground),
        style = LocalTextStyle.current.copy(color = colors.second, fontSize = fontSize),
        autoSize = if (label.length == 1) null else androidx.compose.foundation.text.TextAutoSize.StepBased(
            minFontSize = 3.sp, maxFontSize = 17.sp, stepSize = 1.sp),
        modifier = Modifier.padding(horizontal = 1.dp), maxLines = 1)
}

/** 编辑器里的键宽明细：以 `键=格数` 用分号连接，能直接放进 rememberSaveable。 */
private fun encodeWidths(widths: Map<String, Float>): String =
    widths.entries.joinToString(";") { "${it.key}=${it.value}" }

// 旧草稿中「;=1.5」的分号是键名，只有后面不跟等号的分号才分隔条目。
private val widthEntrySeparator = Regex(";(?!=)")

private fun decodeWidths(text: String): Map<String, Float> = buildMap {
    text.split(widthEntrySeparator).forEach { entry ->
        val at = entry.indexOf('=')
        if (at <= 0) return@forEach
        entry.substring(at + 1).toFloatOrNull()?.let { put(entry.substring(0, at), it) }
    }
}
