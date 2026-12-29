package com.kingzcheung.xime.settings

/**
 * Legacy package layout identifiers. Product code uses [InputLayout].
 */
enum class KeyboardLayout(val id: String, val displayName: String) {
    FULL("full", "26键"),
    NINEKEY("ninekey", "九键");

    companion object {
        fun fromId(id: String): KeyboardLayout =
            entries.find { it.id == id } ?: FULL
    }
}

/** 方案来源分类：内置资源、第三方导入/市场安装、用户自建布局或双拼。 */
enum class SchemaSource(val label: String) {
    BUILTIN("内置"),
    IMPORTED("已导入"),
    CUSTOM("自定义");

    companion object {
        fun of(
            schemaId: String,
            isBundled: Boolean = false,
            isCustomLayout: Boolean = schemaId.startsWith("custom_pinyin_"),
            isCustomDoublePinyin: Boolean = false,
            isImportedPackage: Boolean = false,
        ): SchemaSource = when {
            isCustomLayout || isCustomDoublePinyin -> CUSTOM
            isImportedPackage -> IMPORTED
            schemaId in BuiltinLetterLayouts.ids ||
                schemaId in CyimeInputDefaults.recommended ||
                schemaId in CyimeInputDefaults.listedWhenOff ||
                schemaId in CyimeInputDefaults.doublePinyin ||
                schemaId in setOf("wubi86_pinyin", "wubi86_trad", "wubi86_trad_pinyin", "japanese", "japanese_kana",
                    "pinyin_17jian", "pinyin_18jian", InputModes.ENGLISH, InputModes.ENGLISH_WORDS) ||
                DoublePinyinScheme.BUILTINS.any {
                    schemaId == it.id || schemaId == DoublePinyinScheme.t9Id(it.id) ||
                        schemaId == DoublePinyinScheme.k14Id(it.id)
                } ||
                LetterLanguage.ofSchema(schemaId) != null ||
                isBundled -> BUILTIN
            else -> IMPORTED
        }
    }
}

data class SchemaInfo(
    val schemaId: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val isDownloaded: Boolean = false,
    val needsUpdate: Boolean = false,
    /** 方案声明支持的键盘布局，默认只有全键盘 */
    val supportedLayouts: List<KeyboardLayout> = listOf(KeyboardLayout.FULL),
    /** 展开多布局时，标记此条目对应的布局 ID（null 表示单条目） */
    val displayLayoutId: String? = null,
    val language: InputLanguage = InputLanguage.forSchema(schemaId),
    val scheme: InputScheme = InputProfiles.describe(schemaId).scheme,
) {
    /** Rime/package identity is retained for compatibility, not exposed as an encoding scheme. */
    val profile: InputProfile get() = InputProfiles.arranged(baseProfile)
    /** Before English/Japanese romaji take their language's letter arrangement: the layout is the language's own. */
    val baseProfile: InputProfile get() = if (KeysConfigHelper.hasLoadedLayoutBindings)
        InputProfiles.current(schemaId, language = language, scheme = scheme, arranged = false)
        else InputProfiles.describe(schemaId, language, scheme)
    /** Encoding choices must not inherit legacy keyboard labels such as 中文26键. */
    val schemeLabel: String get() = when (scheme) {
        InputScheme.PINYIN -> if (LetterLayouts.appliesTo(baseProfile) || DoublePinyinSchemes.importedLayoutBase(schemaId) != null)
            name.ifBlank { schemaId } else scheme.displayName
        // 仓颉五代和仓颉速成同一编码类，方案行里按方案名分开
        InputScheme.EXTERNAL, InputScheme.DOUBLE_PINYIN, InputScheme.WUBI, InputScheme.WUBI_PINYIN, InputScheme.CANGJIE ->
            name.ifBlank { schemaId }
        else -> scheme.displayName
    }
    val selectionLabel: String get() = when (scheme) {
        InputScheme.EXTERNAL, InputScheme.DOUBLE_PINYIN, InputScheme.WUBI, InputScheme.WUBI_PINYIN, InputScheme.CANGJIE ->
            "${dedupLayoutName(name, profile.layout.displayName)} · ${profile.layout.displayName}"
        else -> profile.summary
    }
    /** Resource entries represent installed engines: distinguish encoding, actual layout and ownership. */
    val resourceLabel: String get() = when {
        schemaId.startsWith("custom_pinyin_") -> "$name · 自定义"
        schemaId in BuiltinLetterLayouts.ids -> "$name · 内置"
        scheme == InputScheme.DOUBLE_PINYIN -> "${dedupLayoutName(name, profile.layout.displayName)} · ${profile.layout.displayName}"
        else -> name
    }

    /**
     * 方案管理页与详情页用的干净主标题：去掉重复的布局后缀（如「小鹤双拼九键 · 九键」→「小鹤双拼」）
     * 和来源尾标（来源改用独立徽标展示），修复五笔繁体/双指等歧义旧名。
     */
    val cleanDisplayName: String get() {
        val raw = ChineseSchemas.displayName(schemaId, name.ifBlank { schemaId }).trim()
        val normalized = when {
            raw == "双指" -> "双指拼音"
            raw == "拼音混输繁体" -> "五笔拼音混输（繁体）"
            raw == "简入繁出" -> "五笔（简入繁出）"
            raw == "智能ABC双拼" -> "智能 ABC 双拼"
            else -> raw
        }
        return when (scheme) {
            InputScheme.DOUBLE_PINYIN -> dedupLayoutName(normalized, profile.layout.displayName)
            else -> normalized
        }
    }

    private fun dedupLayoutName(base: String, layoutName: String): String {
        val stripped = if (layoutName.isNotEmpty() && base.endsWith(layoutName) && base.length > layoutName.length) {
            base.removeSuffix(layoutName).trimEnd(' ', '·', '-', '（', '(').trim()
        } else base
        return if (stripped == "智能ABC双拼") "智能 ABC 双拼" else stripped
    }
}
