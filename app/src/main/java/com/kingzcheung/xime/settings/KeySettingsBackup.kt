package com.kingzcheung.xime.settings

import android.content.Context
import android.net.Uri
import com.kingzcheung.xime.ui.keyboard.CornerMode
import com.kingzcheung.xime.ui.keyboard.CornerModes
import com.kingzcheung.xime.ui.keyboard.CursorGestureMode
import com.kingzcheung.xime.ui.keyboard.KeySlideMode
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LayoutGestures
import com.kingzcheung.xime.ui.keyboard.SideSymbolTarget
import com.kingzcheung.xime.ui.keyboard.SpaceHoldAction
import com.kingzcheung.xime.ui.keyboard.SymbolInputMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * 自定义按键独立备份与快照恢复：
 * - 覆盖中英文 26 键全部六种 [CornerVariant]（12 × 52 个角标位）及全角半角跟随、中英文符号预设、
 *   四向字母键滑动动作、九键数字滑动动作、中文 14 键角标、自建合并键布局角标、七类固定符号栏及必要的滑动/长按手势开关；
 * - 严格保留「键不存在 = 默认」「空串 "" = 用户显式清空」「非空字符串 = 用户显式符号」三态语义；
 * - 恢复时按本次备份范围精确删除源备份中不存在的覆盖键，不影响其他设置、词库、主题和未涉及的其他自建布局。
 */
internal object KeySettingsBackup {
    const val FORMAT = "cyime-key-settings"
    const val VERSION = 1
    const val SNAPSHOT_VERSION = 1
    const val MAX_BYTES = 4 * 1024 * 1024
    const val FILE_SUFFIX = ".cyime-keys.json"

    private const val RECORD = '\u001E'
    private const val FIELD = '\u001F'
    private val CUSTOM_ID_REGEX = Regex("custom_pinyin_[a-f0-9]{32}")
    private val customPattern = Regex("""custom_layout_symbols_(.+)_(up|down)\.([a-z]{1,2})""")

    private val migrationKeys = setOf(
        "qwerty_symbol_versions_legacy_saved",
        "qwerty_symbol_fixed_preset_adopted",
        "qwerty_symbol_variants_adopted",
    )

    private val validSlots: Set<String> by lazy { QwertySwipeSymbols.slotIds.toSet() }
    private val symbolInputModes: Set<String> by lazy { SymbolInputMode.entries.map { it.name }.toSet() }
    private val cursorGestureModes: Set<String> by lazy { CursorGestureMode.entries.map { it.name }.toSet() }
    private val spaceHoldActions: Set<String> by lazy { SpaceHoldAction.entries.map { it.name }.toSet() }
    private val keySlideModes: Set<String> by lazy { KeySlideMode.entries.map { it.name }.toSet() }
    private val keySlidePrefKeys: Set<String> by lazy { com.kingzcheung.xime.ui.keyboard.SlideKeyboard.entries.map { it.prefKey }.toSet() }
    private val cornerModePrefKeys: Set<String> by lazy {
        com.kingzcheung.xime.ui.keyboard.SlideKeyboard.entries.map { CornerModes.prefKey(it) }.toSet()
    }

    /** 「角标输入方式」这一组（12-18）：每个键盘一个方式，加记号和两个跟着它走的开关。要么一起进备份，要么都不进。 */
    private val cornerModeGroup: Set<String> by lazy {
        cornerModePrefKeys + setOf(CornerModes.MIGRATED_KEY, KeyboardInputPreferences.OTHER_PAGES_CORNERS_KEY,
            KeyboardInputPreferences.LONG_ONLY_BUBBLE_KEY)
    }

    private val types: Map<String, String> = buildMap {
        for (language in listOf("zh", "en")) {
            for (variant in CornerVariant.entries) {
                val suffix = if (variant.id.isEmpty()) "" else "${variant.id}:"
                for (slot in QwertySwipeSymbols.slotIds) {
                    put("qwerty_symbols_${language}_$suffix$slot", "s")
                }
                put("qwerty_symbol_follow_${language}_${variant.id}", "ss")
            }
        }
        FourteenKeySymbols.slotIds.forEach { put("k14_symbols_zh_$it", "s") }
        SideSymbolTarget.entries.forEach { put(it.prefKey, "s") }
        listOf(
            "qwerty_symbol_versions",
            "qwerty_symbol_versions_en",
            "fixed_symbols",
            "symbol_input_mode",
            "cursor_gesture_mode",
            "space_hold_action",
            KeyboardInputPreferences.KEY_SLIDE_MODE_KEY,
            // 12-13 键上滑动按键盘选，每类键盘一个（[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.prefKey]）。
            *com.kingzcheung.xime.ui.keyboard.SlideKeyboard.entries.map { it.prefKey }.toTypedArray(),
            // 12-18 角标输入方式，每类键盘一个。
            *com.kingzcheung.xime.ui.keyboard.SlideKeyboard.entries.map { CornerModes.prefKey(it) }.toTypedArray(),
            // 12-18 单独设置过的布局。
            LayoutGestures.KEY,
            // 12-14 英文长按弹出哪些分类。
            EnglishLongPress.PREF_KEY,
        ).forEach { put(it, "s") }
        listOf(
            LetterSwipeBindings.CHINESE,
            LetterSwipeBindings.ENGLISH,
            LetterSwipeBindings.T9,
        ).forEach { put(it, "ss") }
        (migrationKeys + setOf(
            LetterSwipeBindings.LEGACY_ZXCV_KEY,
            "number_row",
            "swipe_up_hints_enabled",
            "swipe_down_hints_enabled",
            "reverse_symbol_swipe",
            KeyboardInputPreferences.CORNER_SYMBOL_INPUT_KEY,
            "fourteen_letter_swipe",
            "letter_long_press_menu",
            "glide_typing",
            "glide_typing_v2",
            KeyboardInputPreferences.CHINESE_GLIDE_KEY,
            KeyboardInputPreferences.KEYBOARD_HANDWRITING_KEY,
            "t9_glide_typing",
            "t9_flick_letters",
            KeyboardInputPreferences.STROKE_ASSIST_SLIDE_KEY,
            KeyboardInputPreferences.LONG_PRESS_SCALES_ALL_KEY,
            // 12-17 键上滑动能多选：key_slide_* 已是多选存法的标记，跟着备份走（没有它的旧备份按 1.16.12 单选换算）。
            com.kingzcheung.xime.ui.keyboard.KeySlides.SETS_KEY,
            CornerModes.MIGRATED_KEY,
            KeyboardInputPreferences.OTHER_PAGES_CORNERS_KEY,
            KeyboardInputPreferences.LONG_ONLY_BUBBLE_KEY,
        )).forEach { put(it, "b") }
        listOf(
            KeyboardInputPreferences.SYMBOL_SWIPE_DP_KEY,
            "fourteen_letter_swipe_dp",
            "symbol_long_press_seconds",
            "symbol_long_press_seconds_v2",
        ).forEach { put(it, "f") }
    }

    data class Plan(
        val settings: String,
        val layouts: Map<String, String>,
    )

    internal fun isValidLayoutId(id: String): Boolean =
        id in BuiltinLetterLayouts.ids || CUSTOM_ID_REGEX.matches(id)

    private fun customKeyParts(key: String): Pair<String, String>? {
        val match = customPattern.matchEntire(key) ?: return null
        val id = match.groupValues[1]
        if (!isValidLayoutId(id)) return null
        return id to match.groupValues[3]
    }

    internal fun isValidMergedSwipeId(id: String): Boolean =
        id in InputLayout.BUILTIN_MERGED.map { it.id } || isValidLayoutId(id)

    private fun mergedSwipeLayoutId(key: String): String? =
        key.removePrefix(LetterSwipeBindings.MERGED_PREFIX).takeIf {
            key.startsWith(LetterSwipeBindings.MERGED_PREFIX) && isValidMergedSwipeId(it)
        }

    internal fun layoutId(key: String): String? =
        customKeyParts(key)?.first ?: mergedSwipeLayoutId(key)?.takeIf { isValidLayoutId(it) }

    internal fun typeOf(key: String): String? = types[key]
        ?: if (mergedSwipeLayoutId(key) != null) "ss" else if (layoutId(key) != null) "s" else null

    internal fun owns(key: String): Boolean = typeOf(key) != null

    /**
     * 恢复前要清掉的本机按键设置（[existing] 里归这里管的）。备份里没有「角标输入方式」（12-18 以前导出的）时那一组不清，
     * 本机选的方式保持原样，不会因为导入老备份变回默认。单独设置的布局同理：备份里没有这一项的（还没有这个功能时导出的）不清本机的。
     */
    internal fun replacedKeys(existing: Set<String>, incoming: Set<String>): Set<String> {
        val hasCornerModes = CornerModes.MIGRATED_KEY in incoming
        return existing.filterTo(HashSet()) { owns(it) && (hasCornerModes || it !in cornerModeGroup) &&
            (it != LayoutGestures.KEY || it in incoming) }
    }

    internal fun canonical(settings: String): Boolean {
        val root = JSONObject(settings)
        return migrationKeys.all { root.optJSONObject(it)?.opt("v") == true } &&
            !root.has(LetterSwipeBindings.LEGACY_ZXCV_KEY)
    }

    private fun layoutSignature(layout: CustomKeyboardLayout): String =
        layout.rows.joinToString("/") { it.joinToString(",") }

    private fun layouts(context: Context): Map<String, String> =
        CustomKeyboardLayouts.load(context)
            .filter(CustomLayoutSymbols::editable)
            .associate { layout -> layout.id to layoutSignature(layout) }

    /** 解析自建合并键布局的行签名，返回该布局允许编辑的字母键/合并键集合。 */
    internal fun parseLayoutCells(rowsSpec: String): Set<String> {
        require(rowsSpec.isNotBlank() && rowsSpec.length <= 256) { "自建布局签名无效" }
        val rows = rowsSpec.split('/')
        require(rows.size in 3..4) { "自建布局行数无效" }
        val cells = rows.flatMap { row ->
            require(row.isNotEmpty()) { "自建布局存在空行" }
            row.split(',')
        }
        require(cells.all { cell ->
            cell == CustomKeyboardLayout.EMPTY_SLOT || cell == ";" ||
                (cell.length in 1..2 && cell.all { it in 'a'..'z' })
        }) { "自建布局包含非法键位" }
        val letterCells = cells.filter { cell -> cell.isNotEmpty() && cell.all { it in 'a'..'z' } }
        require(letterCells.any { it.length > 1 }) { "自建布局不包含合并键" }
        val allLetters = letterCells.joinToString("")
        require(allLetters.length == 26 && allLetters.toSet().size == 26) { "自建布局未完整覆盖 26 个字母" }
        return letterCells.toSet()
    }

    private fun inScope(key: String, layouts: Map<String, String>): Boolean {
        if (!owns(key)) return false
        val parts = customKeyParts(key) ?: return true
        val spec = layouts[parts.first] ?: return false
        return parts.second in parseLayoutCells(spec)
    }

    /** 清理本机历史遗留的无效条目（如空文本动作 "text:"），不改动任何有效值或空串角标。 */
    private fun sanitizeOwnedSettingsForExport(rawJson: String): String {
        val root = JSONObject(rawJson)
        for (key in root.keys().asSequence().toList()) {
            val entry = root.optJSONObject(key) ?: continue
            when {
                key == LetterSwipeBindings.CHINESE || key == LetterSwipeBindings.ENGLISH -> {
                    val arr = entry.optJSONArray("v") ?: continue
                    val cleaned = LinkedHashMap<String, String>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "")
                        val slot = item.substringBefore('\t')
                        val value = item.substringAfter('\t', "")
                        if (isValidLetterSwipe(slot, value)) cleaned[slot] = "$slot\t$value"
                    }
                    entry.put("v", JSONArray(cleaned.values.toList()))
                }
                mergedSwipeLayoutId(key) != null -> {
                    val arr = entry.optJSONArray("v") ?: continue
                    val cleaned = LinkedHashMap<String, String>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "")
                        val slot = item.substringBefore('\t')
                        val value = item.substringAfter('\t', "")
                        if (LetterSwipeBindings.isValidMergedSlot(slot, value)) cleaned[slot] = "$slot\t$value"
                    }
                    entry.put("v", JSONArray(cleaned.values.toList()))
                }
                key == LetterSwipeBindings.T9 -> {
                    val arr = entry.optJSONArray("v") ?: continue
                    val cleaned = LinkedHashMap<String, String>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "")
                        val slot = item.substringBefore('\t')
                        val value = item.substringAfter('\t', "")
                        if (isValidT9Swipe(slot, value)) cleaned[slot] = "$slot\t$value"
                    }
                    entry.put("v", JSONArray(cleaned.values.toList()))
                }
                key.startsWith("qwerty_symbol_follow_") -> {
                    val arr = entry.optJSONArray("v") ?: continue
                    val cleaned = LinkedHashMap<String, String>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "")
                        val parts = item.split('=')
                        if (parts.size == 2 && parts[0] in validSlots && (parts[1] == "0" || parts[1] == "1")) {
                            cleaned[parts[0]] = item
                        }
                    }
                    entry.put("v", JSONArray(cleaned.values.toList()))
                }
            }
        }
        return root.toString()
    }

    private fun isValidLetterSwipe(slot: String, value: String): Boolean =
        slot.length > 2 && slot[0] in 'a'..'z' && slot[1] == '.' &&
            slot.substring(2) in LetterSwipeBindings.directions &&
            (value in LetterSwipeBindings.actions || (value.startsWith("text:") && value.length > 5))

    private fun isValidT9Swipe(slot: String, value: String): Boolean =
        slot.substringBefore('.') in LetterSwipeBindings.t9Digits &&
            slot.substringAfter('.', "") == "lower" &&
            value in LetterSwipeBindings.actions

    private fun validateEntry(key: String, entry: JSONObject, strictEnumsAndRanges: Boolean) {
        val expectedType = typeOf(key) ?: error("不支持的按键设置：$key")
        require(entry.has("t") && entry.get("t") is String && entry.getString("t") == expectedType) {
            "按键设置类型不正确：$key"
        }
        require(entry.has("v") && !entry.isNull("v")) { "按键设置缺少值：$key" }
        val raw = entry.get("v")
        when (expectedType) {
            "b" -> require(raw is Boolean) { "布尔按键设置值无效：$key" }
            "f" -> {
                require(raw is Number) { "数值按键设置值无效：$key" }
                val number = raw.toDouble()
                require(number.isFinite()) { "数值按键设置不是有限数：$key" }
                if (strictEnumsAndRanges) {
                    val ok = when (key) {
                        KeyboardInputPreferences.SYMBOL_SWIPE_DP_KEY -> number in 10.0..200.0
                        "fourteen_letter_swipe_dp" -> number in 4.0..150.0
                        "symbol_long_press_seconds", "symbol_long_press_seconds_v2" -> number in 0.05..5.0
                        else -> true
                    }
                    require(ok) { "数值按键设置超出允许范围：$key" }
                }
            }
            "s" -> {
                require(raw is String) { "文本按键设置值无效：$key" }
                when (key) {
                    "qwerty_symbol_versions", "qwerty_symbol_versions_en" -> validateVersionsString(raw, key)
                    "symbol_input_mode" -> if (strictEnumsAndRanges) require(raw in symbolInputModes) { "角标输入模式无效：$raw" }
                    "cursor_gesture_mode" -> if (strictEnumsAndRanges) require(raw in cursorGestureModes) { "光标手势模式无效：$raw" }
                    "space_hold_action" -> if (strictEnumsAndRanges) require(raw in spaceHoldActions) { "长按空格动作无效：$raw" }
                    KeyboardInputPreferences.KEY_SLIDE_MODE_KEY ->
                        if (strictEnumsAndRanges) require(raw in keySlideModes) { "键盘滑动模式无效：$raw" }
                    in keySlidePrefKeys -> if (strictEnumsAndRanges) require(com.kingzcheung.xime.ui.keyboard.decodeSlideSet(raw) != null) { "键上滑动选择无效：$raw" }
                    in cornerModePrefKeys -> if (strictEnumsAndRanges) require(CornerMode.fromName(raw) != null) { "角标输入方式无效：$raw" }
                    LayoutGestures.KEY -> if (strictEnumsAndRanges) require(LayoutGestures.isValidStored(raw)) { "单独设置的布局无效：$raw" }
                        else require(raw.length <= 16_384) { "按键设置内容过长：$key" }
                    EnglishLongPress.PREF_KEY ->
                        if (strictEnumsAndRanges) require(EnglishLongPress.isValidStored(raw)) { "英文长按分类无效：$raw" }
                        else require(raw.length <= 256) { "按键设置内容过长：$key" }
                    else -> require(raw.length <= 16_384) { "按键设置内容过长：$key" }
                }
            }
            "ss" -> {
                require(raw is JSONArray) { "集合按键设置值无效：$key" }
                val items = (0 until raw.length()).map { index ->
                    val elem = raw.get(index)
                    require(elem is String) { "集合按键设置包含非字符串项：$key" }
                    elem
                }
                when {
                    key == LetterSwipeBindings.CHINESE || key == LetterSwipeBindings.ENGLISH -> {
                        val seenSlots = HashSet<String>()
                        for (item in items) {
                            require('\t' in item) { "字母滑动动作格式错误：$key" }
                            val slot = item.substringBefore('\t')
                            val action = item.substringAfter('\t', "")
                            require(isValidLetterSwipe(slot, action)) { "不支持的字母滑动动作：$item" }
                            require(seenSlots.add(slot)) { "重复的字母滑动槽位：$slot" }
                        }
                    }
                    mergedSwipeLayoutId(key) != null -> {
                        val seenSlots = HashSet<String>()
                        for (item in items) {
                            require('\t' in item) { "合并键滑动动作格式错误：$key" }
                            val slot = item.substringBefore('\t')
                            val action = item.substringAfter('\t', "")
                            require(LetterSwipeBindings.isValidMergedSlot(slot, action)) { "不支持的合并键滑动动作：$item" }
                            require(seenSlots.add(slot)) { "重复的合并键滑动槽位：$slot" }
                        }
                    }
                    key == LetterSwipeBindings.T9 -> {
                        val seenSlots = HashSet<String>()
                        for (item in items) {
                            require('\t' in item) { "九键滑动动作格式错误：$key" }
                            val slot = item.substringBefore('\t')
                            val action = item.substringAfter('\t', "")
                            require(isValidT9Swipe(slot, action)) { "不支持的九键滑动动作：$item" }
                            require(seenSlots.add(slot)) { "重复的九键滑动槽位：$slot" }
                        }
                    }
                    key.startsWith("qwerty_symbol_follow_") -> {
                        val seenSlots = HashSet<String>()
                        for (item in items) {
                            val parts = item.split('=')
                            require(parts.size == 2 && parts[0] in validSlots && (parts[1] == "0" || parts[1] == "1")) {
                                "全角半角跟随项无效：$item"
                            }
                            require(seenSlots.add(parts[0])) { "重复的全角半角跟随槽位：${parts[0]}" }
                        }
                    }
                }
            }
        }
    }

    private fun validateVersionsString(raw: String, key: String) {
        if (raw.isEmpty()) return
        val expectedFields = QwertySwipeSymbols.slotIds.size + 1
        val seenNames = HashSet<String>()
        for (record in raw.split(RECORD)) {
            val fields = record.split(FIELD)
            require(fields.size == expectedFields && fields[0].trim().isNotEmpty()) {
                "符号预设记录格式无效：$key"
            }
            require(seenNames.add(fields[0])) { "符号预设名称重复：${fields[0]}" }
        }
    }

    /** 校验完整设置 JSON（如手机 ZIP 的 settings.json）中属于按键配置的子集。 */
    internal fun validateOwnedInPrefsJson(json: ByteArray, requireCanonical: Boolean) {
        val text = json.toString(Charsets.UTF_8)
        val root = JSONObject(text)
        for (key in root.keys().asSequence()) {
            if (!owns(key)) continue
            val entry = root.optJSONObject(key) ?: error("按键设置项格式错误：$key")
            validateEntry(key, entry, strictEnumsAndRanges = false)
        }
        if (requireCanonical) {
            require(canonical(text)) { "备份缺少必要的按键迁移状态" }
        }
    }

    internal fun canSnapshotInArchive(settingsJson: String): Boolean =
        runCatching {
            validateOwnedInPrefsJson(settingsJson.toByteArray(Charsets.UTF_8), requireCanonical = true)
        }.isSuccess

    fun encode(context: Context): ByteArray {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        if (!canonical(BackupManager.prefsToJson(prefs))) {
            KeysConfigHelper.loadConfig(context)
            LetterSwipeBindings.load(context, false)
        }
        // 旧版本升上来、还没改过设置的：存盘里没有「角标输入方式」，先按现在键盘上用的换算存好，不然导出的文件里没有这一项。
        if (!prefs.getBoolean(CornerModes.MIGRATED_KEY, false) || !prefs.contains(LayoutGestures.KEY)) KeyboardInputPreferences.read(context).save(context)
        val refs = layouts(context)
        val keys = prefs.all.keys.filter { inScope(it, refs) }.toSet()
        val settings = sanitizeOwnedSettingsForExport(BackupManager.keepKeys(BackupManager.prefsToJson(prefs), keys))
        require(canonical(settings)) { "按键配置尚未完成初始化" }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("layouts", JSONObject(refs))
            .put("settings", JSONObject(settings))
            .toString(2)
            .toByteArray(Charsets.UTF_8)
            .also { require(it.size <= MAX_BYTES) { "按键备份文件过大" } }
    }

    fun decode(bytes: ByteArray): Plan {
        require(bytes.isNotEmpty()) { "按键备份文件为空" }
        require(bytes.size <= MAX_BYTES) { "按键备份文件过大" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        val root = JSONObject(text)
        require(root.has("format") && root.get("format") is String && root.getString("format") == FORMAT) {
            "不是 NoIME 自定义按键备份"
        }
        require(root.has("version") && root.get("version") is Int && root.getInt("version") == VERSION) {
            "不支持此按键备份版本"
        }
        require(root.has("layouts") && root.get("layouts") is JSONObject) { "按键备份缺少布局声明" }
        require(root.has("settings") && root.get("settings") is JSONObject) { "按键备份缺少设置内容" }
        val refs = root.getJSONObject("layouts")
        val layoutMap = LinkedHashMap<String, String>()
        for (id in refs.keys().asSequence()) {
            require(isValidLayoutId(id)) { "不支持的自建布局标识：$id" }
            val rowsSpec = refs.get(id)
            require(rowsSpec is String) { "自建布局声明格式无效：$id" }
            parseLayoutCells(rowsSpec)
            layoutMap[id] = rowsSpec
        }
        val settings = root.getJSONObject("settings")
        for (key in settings.keys().asSequence()) {
            require(inScope(key, layoutMap)) { "不支持的按键设置：$key" }
            val entry = settings.optJSONObject(key) ?: error("按键设置项格式无效：$key")
            validateEntry(key, entry, strictEnumsAndRanges = true)
        }
        val settingsBytes = settings.toString().toByteArray(Charsets.UTF_8)
        BackupManager.parsePrefs(settingsBytes)
        require(canonical(settings.toString())) { "备份缺少必要的迁移状态" }
        return Plan(settings.toString(), layoutMap)
    }

    fun checkLayouts(context: Context, plan: Plan) {
        val current = layouts(context)
        require(plan.layouts.all { (id, rows) -> current[id] == rows }) {
            "存在不匹配的自建布局，请先恢复对应手机备份"
        }
    }

    fun apply(context: Context, plan: Plan) {
        checkLayouts(context, plan)
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val incoming = BackupManager.parsePrefs(plan.settings.toByteArray(Charsets.UTF_8))
        val ownedKeys = replacedKeys(prefs.all.keys, incoming.keys).filter { inScope(it, plan.layouts) }.toSet()
        val previous = BackupManager.keepKeys(BackupManager.prefsToJson(prefs), ownedKeys)
        try {
            BackupManager.restorePrefsJson(
                prefs,
                plan.settings.toByteArray(Charsets.UTF_8),
                removeKeys = ownedKeys,
            )
        } catch (failure: Exception) {
            runCatching {
                BackupManager.restorePrefsJson(
                    prefs,
                    previous.toByteArray(Charsets.UTF_8),
                    removeKeys = ownedKeys + incoming.keys,
                )
            }.onFailure { failure.addSuppressed(it) }
            throw failure
        }
        val revision = KeysConfigHelper.configVersion.value
        KeysConfigHelper.loadConfig(context)
        check(KeysConfigHelper.configVersion.value != revision) { "按键设置已恢复，但键盘配置重新加载失败" }
    }

    fun exportTo(context: Context, uri: Uri): String {
        val bytes = encode(context)
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入所选位置")
        output.use { it.write(bytes) }
        return "自定义按键备份已导出"
    }

    fun readFrom(context: Context, uri: Uri): Plan {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                require(total <= MAX_BYTES) { "按键备份文件过大" }
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        } ?: error("无法读取所选文件")
        val plan = decode(bytes)
        checkLayouts(context, plan)
        return plan
    }
}
