package com.kingzcheung.xime.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One letter arrangement per language for input typed letter by letter: English (direct and words),
 * Japanese romaji, and Chinese double pinyin and code tables (五笔 and imported tables such as 音形
 * share the Chinese choice; pinyin itself carries its layout in the schema). The choices include saved
 * arrangements even when their Chinese pinyin entries are off. Rows, names, swipe positions and
 * moved-letter colours all come from that same [CustomKeyboardLayout]. Layouts with merged keys are
 * left out: a two-letter key cannot type one letter directly, and romaji and double pinyin have no
 * decoder that splits it (double pinyin types merged keys on its 14-key versions and on its versions
 * generated for each merged custom layout, see DoublePinyinSchemes.isOnLayout).
 */
object LetterLayouts {
    private const val PREFIX = "letter_layout_"
    private var chosen by mutableStateOf<Map<InputLanguage, String>>(emptyMap())

    fun appliesTo(language: InputLanguage, scheme: InputScheme): Boolean =
        language == InputLanguage.ENGLISH && (scheme == InputScheme.DIRECT || scheme == InputScheme.WORDS) ||
            language == InputLanguage.JAPANESE && scheme == InputScheme.ROMAJI ||
            language == InputLanguage.CHINESE && scheme in LETTER_CODED_CHINESE

    /** 导入方案即使主动声明全拼，也没有内置拼音那套随布局切换的词库副本。 */
    fun appliesTo(profile: InputProfile): Boolean {
        if (appliesTo(profile.language, profile.scheme)) return true
        if (profile.language != InputLanguage.CHINESE || profile.scheme != InputScheme.PINYIN) return false
        val engine = profile.engineProfile as? EngineProfile.Rime ?: return false
        return InputProfiles.builtin(engine.schemaId).scheme == InputScheme.EXTERNAL
    }

    /** Chinese schemes typed letter by letter on 26 keys besides pinyin: double pinyin and code tables (五笔、仓颉、音形等导入的码表). */
    private val LETTER_CODED_CHINESE = setOf(InputScheme.DOUBLE_PINYIN, InputScheme.WUBI, InputScheme.WUBI_PINYIN,
        InputScheme.CANGJIE, InputScheme.EXTERNAL)

    fun typable(layout: CustomKeyboardLayout): Boolean = layout.mergedGroups.isEmpty()

    /** 法语 AZERTY（法国、比利时的排法，用户 11-16）：xime.yaml 里的 azerty_french。 */
    const val AZERTY_FRENCH = "azerty_french"

    /**
     * 字母语言自带的另一套键盘（xime.yaml 里不绑方案的 section）：法语可以换成 AZERTY。
     * 选了才用，存的键和上面的排列一样（letter_layout_<语言>），没选时照旧用语言自己的键盘。
     */
    private val SECTION_LAYOUTS: Map<InputLanguage, List<String>> = mapOf(InputLanguage.FRENCH to listOf(AZERTY_FRENCH))
    val sectionLayoutIds: Set<String> get() = SECTION_LAYOUTS.values.flatten().toSet()

    fun sectionChoices(language: InputLanguage): List<String> = SECTION_LAYOUTS[language].orEmpty()

    /** 这个语言换用的那套键盘；null 用语言自己的键盘。 */
    fun chosenSection(language: InputLanguage): String? = chosen[language]?.takeIf { it in sectionChoices(language) }

    /** null keeps the language's own 26 keys; a deleted custom layout falls back the same way. */
    fun chosen(language: InputLanguage): CustomKeyboardLayout? =
        chosen[language]?.let(CustomKeyboardLayouts::find)?.takeIf(::typable)

    /** Keep enabled presets in order. A saved arrangement needs no enabled Chinese decoder to type letters. */
    fun choices(entries: List<SchemaInfo>, language: InputLanguage): List<CustomKeyboardLayout> =
        (entries.filter { it.language == InputLanguage.CHINESE }.mapNotNull { CustomKeyboardLayouts.find(it.schemaId) } +
            CustomKeyboardLayouts.saved.filterNot { it.id in BuiltinLetterLayouts.ids } +
            listOfNotNull(chosen(language))).filter(::typable).distinctBy { it.id }

    fun load(context: Context) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        chosen = InputLanguage.entries.mapNotNull { language ->
            prefs.getString(PREFIX + language.id, null)?.let { language to it }
        }.toMap()
    }

    /** [layoutId] that is not a typable letter layout (the language's own 26 keys) clears the choice. */
    fun select(context: Context, language: InputLanguage, layoutId: String) {
        val id = layoutId.takeIf { it in sectionChoices(language) } ?: CustomKeyboardLayouts.find(layoutId)?.takeIf(::typable)?.id
        // 横竖屏分开记布局开着时，记到这个方向（用户 11-20）。
        OrientationLayouts.recordLetters(context, language, id, chosen[language])
        SettingsPreferences.getPrefsPublic(context).edit().apply {
            if (id == null) remove(PREFIX + language.id) else putString(PREFIX + language.id, id)
        }.apply()
        chosen = if (id == null) chosen - language else chosen + (language to id)
        KeysConfigHelper.applyLetterLayouts()
    }

    /**
     * 横竖屏分开记布局开着时，换成这个方向记的字母排列（转屏后打开键盘时调）。只换，不再记录。
     * 返回是否换了。
     */
    fun restoreForOrientation(context: Context): Boolean {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val changes = OrientationLayouts.lettersToRestore(prefs, OrientationLayouts.isLandscape(context), chosen,
            usable = { language, id -> id in sectionChoices(language) || CustomKeyboardLayouts.find(id)?.let(::typable) == true },
            tag = OrientationLayouts.currentTag(context))
        if (changes.isEmpty()) return false
        prefs.edit().apply {
            changes.forEach { (language, id) -> if (id == null) remove(PREFIX + language.id) else putString(PREFIX + language.id, id) }
        }.apply()
        chosen = changes.entries.fold(chosen) { map, (language, id) -> if (id == null) map - language else map + (language to id) }
        KeysConfigHelper.applyLetterLayouts()
        return true
    }

    /** A layout tap resolved to [entry]; Chinese entries carry their layout in the schema itself. */
    fun selectFor(context: Context, entry: SchemaInfo, layoutId: String) {
        val base = entry.baseProfile
        if (base.layout.kind == LayoutKind.ALPHABETIC &&
            (appliesTo(base) || sectionChoices(base.language).isNotEmpty()))
            select(context, base.language, layoutId)
    }

    internal fun setForTest(language: InputLanguage, layoutId: String?) {
        chosen = if (layoutId == null) chosen - language else chosen + (language to layoutId)
    }

    /** 删除自建布局时，把引用它的语言字母排列清回默认 26 键。 */
    fun clearIfUsing(context: Context, layoutId: String) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val affected = InputLanguage.entries.filter { lang ->
            chosen[lang] == layoutId || prefs.getString(PREFIX + lang.id, null) == layoutId
        }
        if (affected.isEmpty()) return
        prefs.edit().apply { affected.forEach { remove(PREFIX + it.id) } }.apply()
        chosen = chosen - affected.toSet()
        KeysConfigHelper.applyLetterLayouts()
    }

    /** 当前把 [layoutId] 当作字母排列使用的语言列表（用于布局卡片与删除影响提示）。 */
    fun languagesUsing(context: Context, layoutId: String): List<InputLanguage> {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        return InputLanguage.entries.filter { lang ->
            chosen[lang] == layoutId || prefs.getString(PREFIX + lang.id, null) == layoutId
        }
    }
}
