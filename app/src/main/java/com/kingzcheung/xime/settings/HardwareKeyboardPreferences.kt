package com.kingzcheung.xime.settings

import android.content.Context

data class HardwareKeyboardOptions(
    val ctrlSpace: Boolean = true,
    val shiftTap: Boolean = true,
    val followCursor: Boolean = true,
    val avoidEditor: Boolean = true,
    val dockAtEdge: Boolean = true,
    val pageMinusEquals: Boolean = true,
    val pageBrackets: Boolean = true,
    val pageCommaPeriod: Boolean = true,
    /** 吸附到底边时使用三星式贴底通栏（整宽、九个带编号的候选）；关闭时保持原来的底部长条。 */
    val bottomBar: Boolean = false,
    /** 组词候选、联想词、英文补全默认统一在同一候选窗显示；关闭后联想词改在悬浮工具条上显示。默认开。 */
    val associationInWindow: Boolean = true,
    /** 游戏直通：游戏类应用里不显示工具条，实体按键直接交给游戏。默认关。 */
    val gamePassthrough: Boolean = false,
    /** 工具快捷键（Ctrl+. / Ctrl+回车 / Alt+V / Alt+H）。关掉后这些组合键交给应用。默认开。 */
    val toolShortcuts: Boolean = true,
    /** 锁定浮窗位置：工具条不能拖动，停在现在的位置（按钮照常能点）。默认关。 */
    val lockPosition: Boolean = false,
    /**
     * 浮窗固定在屏幕哪一边；null = 自由拖动（默认，和原来一样）。固定时工具条贴那一边、不能拖，
     * 不再跟着光标或避开输入区域挪动（用户 11-20 转来的反馈：接实体键盘打注音，浮窗乱飘、挡输入框）。
     * 候选卡照「候选跟随光标」出现在正在打字的那一行旁边、不挡这一行；不知道光标时才贴着工具条（用户 11-22）。
     */
    val fixedEdge: HardwareToolbarEdge? = null,
    /** 单独选了直通的应用包名（#265）：接着实体键盘时不显示工具条，按键直接给应用。默认空。 */
    val passthroughApps: Set<String> = emptySet(),
    /**
     * 浮窗上放哪些按钮（11-27 群友：接着实体键盘想一键进手写写公式；他：浮窗要不要直接自定义）。
     * 默认都放；语音还要「语音转文本」开着才有。展开屏幕键盘和语言键一直在，不能关。
     */
    val toolbarEmoji: Boolean = com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.EMOJI.defaultOn,
    val toolbarClipboard: Boolean = com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.CLIPBOARD.defaultOn,
    val toolbarVoice: Boolean = com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.VOICE.defaultOn,
    val toolbarHandwriting: Boolean = com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.HANDWRITING.defaultOn,
    /** 工具栏中英文标点切换按钮（Windows 同款 °，/ .,）：点按切换全半角标点。默认开（收起时折叠在 ⋯ 内）。 */
    val toolbarPunctuation: Boolean = true,
    /** 工具栏设置齿轮按钮（Windows 同款）：点按打开 CyIME 设置。默认关。 */
    val toolbarSettings: Boolean = com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.SETTINGS.defaultOn,
    /** 工具栏自定义快捷符号列表：展开时每个符号作为一个按钮，点按直接上屏（成对括号自动居中光标）。 */
    val toolbarSymbols: List<String> = emptyList(),
    /** 工具栏收起时仍保留显示自定义快捷符号。默认关（收起保持最短胶囊）。 */
    val toolbarSymbolsCollapsed: Boolean = false,
    /** 工具栏是否处于展开态（对齐 Windows ToolbarExpanded，默认 false = 收起短胶囊，点 ⋯ 展开、点 ‹ 收起，跨重启保留）。 */
    val toolbarExpanded: Boolean = false,
    /** 组字有候选时实体键盘方向键的作用，与 Windows 版对齐，默认「换候选」。 */
    val arrowKeys: HardwareArrowKeys = HardwareArrowKeys.CANDIDATE,
    /**
     * 鼠标侧键（外接鼠标的用户，11-26）：打字时「后退」删一个字母，「前进」等于按空格；没在打字时照旧交给系统。
     * 默认关（和原来一样，后退 = 返回）。不管接没接实体键盘都起作用。
     */
    val mouseSideButtons: Boolean = false,
    /**
     * 手柄操作（1.16，用户 11-29）：键盘显示着时用手柄打字（十字键挪焦点、A 按下、X 删除、Y 空格、B 返回）。
     * 默认开：只在接了手柄、键盘显示着、按了手柄的键时才起作用；键盘收起时手柄照旧交给游戏。
     */
    val gamepad: Boolean = true,
    /**
     * 显示工具条（注音用户 11-29：竖着的工具条放哪都挡内容，想关掉）。关掉后不画工具条，
     * 只在打字时出拼音和候选窗；联想也放进候选窗。快捷键照旧。默认开（和原来一样）。
     */
    val showToolbar: Boolean = true,
    /**
     * 连接物理键盘时仍显示完整屏幕键盘，不收起为悬浮工具栏（用户 12-10：连接物理键盘后总要有一个正常使用原来虚拟键盘的方法）。
     * 开启后保持完整虚拟键盘常驻，按物理键盘按键也不自动收起。默认关。
     */
    val showScreenKeyboard: Boolean = false,
    /**
     * 独立候选窗口位置模式（与工具栏位置彻底解耦）：
     * 默认跟随 [followCursor]（true → 跟随光标，false → 自由浮窗），也可显式固定底部或固定顶部。
     */
    val candidateMode: HardwareCandidateMode = if (followCursor) HardwareCandidateMode.FOLLOW_CURSOR else HardwareCandidateMode.FREE_FLOAT,
)

/**
 * 物理键盘独立候选窗口位置模式（与悬浮工具栏位置彻底解耦）：
 * - [FOLLOW_CURSOR]：显示在当前输入光标附近，光标信息缺失或跨屏越界时回退到候选窗记忆位置；
 * - [FIXED_BOTTOM]：始终显示在屏幕底部；
 * - [FREE_FLOAT]：用户自由拖动候选窗口并独立记忆位置；
 * - [FIXED_TOP]：始终显示在屏幕顶部。
 */
enum class HardwareCandidateMode(val key: String, val label: String) {
    FOLLOW_CURSOR("follow_cursor", "跟随光标"),
    FIXED_BOTTOM("bottom", "固定底部"),
    FREE_FLOAT("free", "自由浮窗"),
    FIXED_TOP("top", "固定顶部");

    companion object {
        fun fromKey(key: String?): HardwareCandidateMode? = entries.firstOrNull { it.key == key }
    }
}

/** 实体键盘浮窗可以固定的四条边；[key] 是存在设置里的值。 */
enum class HardwareToolbarEdge(val key: String, val label: String) {
    TOP("top", "顶部"), BOTTOM("bottom", "底部"), LEFT("left", "左侧"), RIGHT("right", "右侧");

    companion object {
        fun fromKey(key: String?): HardwareToolbarEdge? = entries.firstOrNull { it.key == key }
    }
}

/**
 * 实体键盘组字有候选时方向键的行为（对齐 Windows 版「实体键盘浮窗 › 方向键」）：
 * - [CANDIDATE]：← → 切换候选（到边界自动翻页），↑ ↓ 翻页，空格上屏高亮候选；Ctrl + ← → 移动拼音光标。
 * - [SPELLING]：← → 在拼音编码内移动光标，↑ ↓ 翻页。
 * - [EDITOR]：先将已输入的字母原样上屏，再移动正文光标。
 */
enum class HardwareArrowKeys(val key: String, val label: String) {
    CANDIDATE("composition", "换候选"),
    SPELLING("spelling", "改拼音"),
    EDITOR("editor", "移动光标");

    companion object {
        fun fromKey(key: String?): HardwareArrowKeys = entries.firstOrNull { it.key == key } ?: CANDIDATE
    }
}

object HardwareKeyboardPreferences {
    const val PREFIX = "hardware_keyboard_"
    private fun toolbarButtonOn(p: android.content.SharedPreferences, button: com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton) =
        p.getBoolean(PREFIX + button.key, button.defaultOn)

    fun read(context: Context): HardwareKeyboardOptions {
        val p = SettingsPreferences.getPrefsPublic(context)
        val followCursor = p.getBoolean(PREFIX + "follow_cursor", true)
        val storedMode = HardwareCandidateMode.fromKey(p.getString(PREFIX + CANDIDATE_MODE, null))
        val candidateMode = storedMode ?: if (followCursor) HardwareCandidateMode.FOLLOW_CURSOR else HardwareCandidateMode.FREE_FLOAT
        return HardwareKeyboardOptions(
            ctrlSpace = p.getBoolean(PREFIX + "ctrl_space", true),
            shiftTap = p.getBoolean(PREFIX + "shift_tap", true),
            followCursor = candidateMode == HardwareCandidateMode.FOLLOW_CURSOR,
            avoidEditor = p.getBoolean(PREFIX + "avoid_editor", true),
            dockAtEdge = p.getBoolean(PREFIX + "dock_edge", true),
            pageMinusEquals = p.getBoolean(PREFIX + "page_minus_equals", true),
            pageBrackets = p.getBoolean(PREFIX + "page_brackets", true),
            pageCommaPeriod = p.getBoolean(PREFIX + "page_comma_period", true),
            bottomBar = p.getBoolean(PREFIX + "bottom_bar", false),
            associationInWindow = p.getBoolean(PREFIX + "association_in_window", true),
            gamePassthrough = p.getBoolean(PREFIX + "game_passthrough", false),
            toolShortcuts = p.getBoolean(PREFIX + "tool_shortcuts", true),
            lockPosition = p.getBoolean(PREFIX + "lock_position", false),
            fixedEdge = HardwareToolbarEdge.fromKey(p.getString(PREFIX + FIXED_EDGE, null)),
            passthroughApps = p.getStringSet(PREFIX + PASSTHROUGH_APPS, null)?.toSet().orEmpty(),
            // 浮条上放哪些工具按钮：键名、默认开关都在按钮表里（HardwareToolbarButtons.kt），和浮条同一张
            toolbarEmoji = toolbarButtonOn(p, com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.EMOJI),
            toolbarClipboard = toolbarButtonOn(p, com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.CLIPBOARD),
            toolbarVoice = toolbarButtonOn(p, com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.VOICE),
            toolbarHandwriting = toolbarButtonOn(p, com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.HANDWRITING),
            toolbarPunctuation = p.getBoolean(PREFIX + "toolbar_punctuation", true),
            toolbarSettings = toolbarButtonOn(p, com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.SETTINGS),
            toolbarSymbols = parseToolbarSymbols(p.getString(PREFIX + TOOLBAR_SYMBOLS, null)),
            toolbarSymbolsCollapsed = p.getBoolean(PREFIX + "toolbar_symbols_collapsed", false),
            toolbarExpanded = p.getBoolean(PREFIX + "toolbar_expanded", false),
            arrowKeys = HardwareArrowKeys.fromKey(p.getString(PREFIX + ARROW_KEYS, null)),
            mouseSideButtons = p.getBoolean(PREFIX + "mouse_side_buttons", false),
            gamepad = p.getBoolean(PREFIX + "gamepad", true),
            showToolbar = p.getBoolean(PREFIX + "show_toolbar", true),
            showScreenKeyboard = p.getBoolean(PREFIX + "show_screen_keyboard", false),
            candidateMode = candidateMode,
        )
    }
    private const val PASSTHROUGH_APPS = "passthrough_apps"
    private const val LAST_APP = "last_app"
    /** 打开或关掉某个应用的直通；存一份新的集合，不改 getStringSet 返回的那份。 */
    fun setPassthroughApp(context: Context, packageName: String, enabled: Boolean) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val apps = prefs.getStringSet(PREFIX + PASSTHROUGH_APPS, null)?.toMutableSet() ?: mutableSetOf()
        if (enabled) apps += packageName else apps -= packageName
        prefs.edit().putStringSet(PREFIX + PASSTHROUGH_APPS, apps).apply()
    }
    /** 最近一次用实体键盘打字的应用，设置页拿来给用户勾直通；没记过时为 null。 */
    fun lastApp(context: Context): String? = SettingsPreferences.getPrefsPublic(context).getString(PREFIX + LAST_APP, null)
    fun noteLastApp(context: Context, packageName: String) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        if (prefs.getString(PREFIX + LAST_APP, null) != packageName) prefs.edit().putString(PREFIX + LAST_APP, packageName).apply()
    }
    private const val TYPED_DEVICES = "typed_devices"
    /**
     * 真从它打出过字母、数字或空格的实体键盘（InputDevice.descriptor）。只有这些才算接了实体键盘，
     * 车、遥控器、鼠标接收器这类只声明了字母键的设备不算（见 hasPhysicalTextKeyboard）。
     */
    fun typedKeyboards(context: Context): Set<String> =
        SettingsPreferences.getPrefsPublic(context).getStringSet(PREFIX + TYPED_DEVICES, null)?.toSet().orEmpty()
    /** 记下一台打过字的键盘；存一份新的集合，不改 getStringSet 返回的那份。 */
    fun noteTypedKeyboard(context: Context, descriptor: String) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val devices = prefs.getStringSet(PREFIX + TYPED_DEVICES, null)?.toMutableSet() ?: mutableSetOf()
        if (devices.add(descriptor)) prefs.edit().putStringSet(PREFIX + TYPED_DEVICES, devices).apply()
    }
    /**
     * 自由拖动时浮窗停在哪（横、竖都是 0～1 的比例，转屏、换窗口大小照样对得上）。不带 [PREFIX]：
     * 拖一下不该让服务当成「实体键盘设置改了」重读一遍。以前只记在服务里，切到别的输入法（密码框换系统键盘）
     * 或进程重启再回来就回到底部正中（#849）。没存过返回 null。
     */
    private const val TOOLBAR_POSITION = "hardware_toolbar_position"
    private const val CANDIDATE_POSITION = "hardware_candidate_position"
    private const val CANDIDATE_MODE = "candidate_mode"
    fun toolbarPosition(context: Context): Pair<Float, Float>? {
        val raw = SettingsPreferences.getPrefsPublic(context).getString(TOOLBAR_POSITION, null) ?: return null
        val x = raw.substringBefore(',').toFloatOrNull() ?: return null
        val y = raw.substringAfter(',', "").toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite()) return null
        return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
    }
    fun setToolbarPosition(context: Context, x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        val value = "${x.coerceIn(0f, 1f)},${y.coerceIn(0f, 1f)}"
        val prefs = SettingsPreferences.getPrefsPublic(context)
        if (prefs.getString(TOOLBAR_POSITION, null) != value) prefs.edit().putString(TOOLBAR_POSITION, value).apply()
    }
    /** 独立候选浮窗记忆位置（0～1 比例，与工具栏位置完全解耦）；未拖动保存过时返回 null。 */
    fun candidatePosition(context: Context): Pair<Float, Float>? {
        val raw = SettingsPreferences.getPrefsPublic(context).getString(CANDIDATE_POSITION, null) ?: return null
        val x = raw.substringBefore(',').toFloatOrNull() ?: return null
        val y = raw.substringAfter(',', "").toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite()) return null
        return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
    }
    fun setCandidatePosition(context: Context, x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        val value = "${x.coerceIn(0f, 1f)},${y.coerceIn(0f, 1f)}"
        val prefs = SettingsPreferences.getPrefsPublic(context)
        if (prefs.getString(CANDIDATE_POSITION, null) != value) prefs.edit().putString(CANDIDATE_POSITION, value).apply()
    }
    fun setCandidateMode(context: Context, mode: HardwareCandidateMode) {
        val editor = SettingsPreferences.getPrefsPublic(context).edit()
        if (mode == HardwareCandidateMode.FOLLOW_CURSOR) {
            editor.remove(PREFIX + CANDIDATE_MODE)
            editor.remove(PREFIX + "follow_cursor")
        } else {
            editor.putString(PREFIX + CANDIDATE_MODE, mode.key)
            editor.putBoolean(PREFIX + "follow_cursor", false)
        }
        editor.apply()
    }
    private const val FIXED_EDGE = "fixed_edge"
    private const val ARROW_KEYS = "arrow_keys"
    private const val TOOLBAR_SYMBOLS = "toolbar_symbols"
    private const val TOOLBAR_EXPANDED = "hardware_toolbar_expanded"
    const val MAX_TOOLBAR_SYMBOLS = 12
    const val MAX_TOOLBAR_SYMBOL_LENGTH = 8
    val PRESET_TOOLBAR_SYMBOLS: List<String> = listOf(
        "、", "·", "「」", "『』", "（）", "【】", "《》", "—", "～", "…", "/", "@", "#", "￥", "$",
    )

    fun parseToolbarSymbols(raw: String?): List<String> = raw
        ?.split('\n')
        ?.map { it.trim('\r').trim() }
        ?.filter { it.isNotEmpty() }
        ?.map { it.take(MAX_TOOLBAR_SYMBOL_LENGTH) }
        ?.distinct()
        ?.take(MAX_TOOLBAR_SYMBOLS)
        .orEmpty()

    fun serializeToolbarSymbols(symbols: List<String>): String =
        parseToolbarSymbols(symbols.joinToString("\n")).joinToString("\n")

    fun setToolbarSymbols(context: Context, symbols: List<String>) {
        val cleaned = parseToolbarSymbols(symbols.joinToString("\n"))
        val editor = SettingsPreferences.getPrefsPublic(context).edit()
        if (cleaned.isEmpty()) editor.remove(PREFIX + TOOLBAR_SYMBOLS)
        else editor.putString(PREFIX + TOOLBAR_SYMBOLS, cleaned.joinToString("\n"))
        editor.apply()
    }

    fun setArrowKeys(context: Context, mode: HardwareArrowKeys) {
        val editor = SettingsPreferences.getPrefsPublic(context).edit()
        if (mode == HardwareArrowKeys.CANDIDATE) editor.remove(PREFIX + ARROW_KEYS)
        else editor.putString(PREFIX + ARROW_KEYS, mode.key)
        editor.apply()
    }

    /** 浮窗展开/收起状态（对齐 Windows ToolbarExpanded，默认收起 = false，跨重启保留；不带 PREFIX 免重读整套设置）。 */
    fun toolbarExpanded(context: Context): Boolean =
        SettingsPreferences.getPrefsPublic(context).getBoolean(TOOLBAR_EXPANDED, false)

    fun setToolbarExpanded(context: Context, expanded: Boolean) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        if (prefs.getBoolean(TOOLBAR_EXPANDED, false) != expanded) {
            prefs.edit().putBoolean(TOOLBAR_EXPANDED, expanded).apply()
        }
    }

    /** null = 自由拖动：删掉这个键，回到原来的默认。 */
    fun setFixedEdge(context: Context, edge: HardwareToolbarEdge?) {
        val editor = SettingsPreferences.getPrefsPublic(context).edit()
        if (edge == null) editor.remove(PREFIX + FIXED_EDGE) else editor.putString(PREFIX + FIXED_EDGE, edge.key)
        editor.apply()
    }
    fun set(context: Context, key: String, enabled: Boolean) {
        require(key in setOf("ctrl_space", "shift_tap", "follow_cursor", "avoid_editor", "dock_edge",
            "page_minus_equals", "page_brackets", "page_comma_period", "bottom_bar", "association_in_window",
            "game_passthrough", "tool_shortcuts", "lock_position",
            "toolbar_punctuation", "toolbar_symbols_collapsed", "toolbar_expanded",
            "mouse_side_buttons", "gamepad",
            "show_toolbar", "show_screen_keyboard") ||
            com.kingzcheung.xime.ui.keyboard.HardwareToolbarButton.entries.any { it.key == key })
        val editor = SettingsPreferences.getPrefsPublic(context).edit().putBoolean(PREFIX + key, enabled)
        if (key == "follow_cursor") {
            if (enabled) editor.remove(PREFIX + CANDIDATE_MODE)
            else editor.putString(PREFIX + CANDIDATE_MODE, HardwareCandidateMode.FREE_FLOAT.key)
        }
        editor.apply()
    }
}
