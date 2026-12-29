package com.kingzcheung.xime.settings

import android.content.Context
import com.kingzcheung.xime.ui.keyboard.CANDIDATE_TEXT_SIZE_MAX_SP
import com.kingzcheung.xime.ui.keyboard.CANDIDATE_TEXT_SIZE_MIN_SP
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences as Keyboard
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import kotlinx.serialization.json.*

/** The wire keys are the desktop Preferences names. Never apply arbitrary backup keys to SharedPreferences. */
internal object PortablePreferences {
    private data class Flag(val key: String, val default: Boolean)
    private val input = mapOf(
        "TraditionalOutput" to Flag(Keyboard.TRADITIONAL_OUTPUT_KEY, false),
        "ChinesePunctuation" to Flag(SettingsPreferences.KEY_PUNCTUATION_FULL_WIDTH, true),
        "PairedSymbols" to Flag(SettingsPreferences.KEY_PAIRED_SYMBOLS, false),
        "AddressEnglish" to Flag(Keyboard.ADDRESS_FIELDS_ENGLISH_KEY, true),
        "SymbolNames" to Flag(Keyboard.SYMBOL_NAMES_KEY, true),
        "CandidateEmoji" to Flag(Keyboard.CANDIDATE_EMOJI_KEY, true),
        "CandidateAllEmoji" to Flag(SettingsPreferences.KEY_CANDIDATE_ALL_EMOJI, true),
        "GreekLetters" to Flag(Keyboard.GREEK_LETTERS_KEY, true),
        "DatetimeCandidates" to Flag(Keyboard.DATETIME_CANDIDATES_KEY, false),
        "SpaceCommitPrediction" to Flag("space_commit_association", false),
        "DeleteSkipsPrediction" to Flag("delete_skips_association", false),
        "DeletionHomophones" to Flag(SettingsPreferences.KEY_DELETE_RECOVERY, false),
        "UnlearnRejected" to Flag("unlearn_rejected_commit", false),
        "KeySound" to Flag("sound_enabled", true),
    )
    private val display = mapOf(
        "PreeditTones" to Flag(SettingsPreferences.KEY_PREEDIT_TONES, false),
        "CorrectedSpelling" to Flag(SettingsPreferences.KEY_PREEDIT_LINE_CORRECTED, true),
        "WideCandidateSpacing" to Flag(SettingsPreferences.KEY_WIDE_CANDIDATE_SPACING, false),
        "LearnedMarks" to Flag(SettingsPreferences.KEY_SHOW_LEARNED_MARK, true),
        "SwipeUpHints" to Flag(SettingsPreferences.KEY_SWIPE_UP_HINTS_ENABLED, true),
        "SwipeDownHints" to Flag(SettingsPreferences.KEY_SWIPE_DOWN_HINTS_ENABLED, true),
        "KeyPopup" to Flag(SettingsPreferences.KEY_SHOW_PRESS_BUBBLE, true),
    )
    private val partialTyping = mapOf(
        "Prediction" to SettingsPreferences.KEY_CHINESE_PREDICTION,
        "Continuous" to SettingsPreferences.KEY_ASSOCIATION_SINGLE_MODE,
        "MixedInput" to Keyboard.MIXED_INPUT_KEY,
        "NeighborCorrection" to "neighbor_correction",
    )
    private val modes = listOf("light", "dark", "system")
    private val accents = mapOf(
        "blue" to "soft_blue", "lavender" to "lavender_purple", "system" to "dynamic",
        com.kingzcheung.xime.ui.theme.FlatThemes.LEGACY_SAGE_ID to com.kingzcheung.xime.ui.theme.FlatThemes.SAGE_ID,
        com.kingzcheung.xime.ui.theme.FlatThemes.LEGACY_AMBER_ID to com.kingzcheung.xime.ui.theme.FlatThemes.AMBER_ID,
    ) + listOf("pure_black", "purple_gray", "sakura_pink", "mint_green", "cream_beige",
        "olivcelso_desert", "sunset_gradient", "aurora_gradient",
        com.kingzcheung.xime.ui.theme.FlatThemes.SAGE_ID, com.kingzcheung.xime.ui.theme.FlatThemes.AMBER_ID).associateWith { it }

    data class Changes(
        val input: JsonObject,
        val display: JsonObject,
    )

    fun export(context: Context): JsonObject = buildJsonObject {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        for ((name, flag) in input + display) {
            // Unset punctuation follows the active language. Do not freeze that into a global override.
            if (name == "ChinesePunctuation" && !prefs.contains(flag.key)) continue
            put(name, if (name == "DeleteSkipsPrediction") SettingsPreferences.isDeleteSkipsAssociation(context)
                else prefs.getBoolean(flag.key, flag.default))
        }
        put("KeyVibration", SettingsPreferences.isVibrationEnabled(context))
        modes.getOrNull(SettingsPreferences.getDarkMode(context))?.let { put("Theme", it) }
        val theme = SettingsPreferences.getKeyboardTheme(context)
        accents.entries.firstOrNull { it.value == theme }?.let { put("Accent", it.key) }
        put("FontSize", SettingsPreferences.getCandidateTextSize(context))
        put("CandidateComments", SettingsPreferences.candidateCommentMode(context).name.lowercase())
        put("CandidateCommentContent", SettingsPreferences.candidateCommentContent(context).name.lowercase())
        put("LearnedMarkPen", prefs.getString(SettingsPreferences.KEY_LEARNED_MARK_STYLE, null) == "pen")
        put("PreeditPosition", if (SettingsPreferences.getInputTextLocation(context) ==
            SettingsPreferences.INPUT_TEXT_INPUT_BOX) "inline" else "candidate")
    }

    fun read(fields: JsonObject?, allowPartialTyping: Boolean): Changes {
        val typing = mutableMapOf<String, JsonElement>()
        val appearance = mutableMapOf<String, JsonElement>()
        for ((name, value) in fields.orEmpty()) {
            val primitive = value as? JsonPrimitive ?: continue
            if (!primitive.isString && primitive.booleanOrNull != null) {
                when {
                    name in input || name == "KeyVibration" || (allowPartialTyping && name in partialTyping) ->
                        typing[name] = value
                    name in display || name == "LearnedMarkPen" -> appearance[name] = value
                }
            } else if (name == "FontSize" && !primitive.isString &&
                primitive.content.toIntOrNull()?.let { it in CANDIDATE_TEXT_SIZE_MIN_SP..CANDIDATE_TEXT_SIZE_MAX_SP } == true) {
                appearance[name] = value
            } else if (primitive.isString && when (name) {
                "Theme" -> primitive.content in modes
                "Accent" -> primitive.content in accents
                "CandidateComments" -> primitive.content in setOf("auto", "show", "hide")
                "CandidateCommentContent" -> primitive.content in setOf("pinyin", "gloss", "aux_code")
                "PreeditPosition" -> primitive.content in setOf("inline", "candidate")
                else -> false
            }) appearance[name] = value
        }
        return Changes(JsonObject(typing), JsonObject(appearance))
    }

    fun apply(context: Context, typing: PortableBackup.Typing?, changes: Changes) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val edit = prefs.edit()
        typing?.let {
            edit.putBoolean(SettingsPreferences.KEY_CHINESE_PREDICTION, it.Prediction)
                .putBoolean(SettingsPreferences.KEY_ASSOCIATION_SINGLE_MODE, !it.Continuous)
                .putBoolean(Keyboard.MIXED_INPUT_KEY, it.MixedInput)
                .putBoolean("neighbor_correction", it.NeighborCorrection)
        }
        for ((name, element) in changes.input + changes.display) {
            val value = element.jsonPrimitive
            val flag = input[name] ?: display[name]
            val key = partialTyping[name]
            when {
                flag != null -> edit.putBoolean(flag.key, value.boolean)
                key != null -> edit.putBoolean(key, if (name == "Continuous") !value.boolean else value.boolean)
                name == "Theme" -> edit.putInt("dark_mode", modes.indexOf(value.content))
                name == "FontSize" -> edit.putInt("candidate_text_size", value.int)
                name == "CandidateComments" -> edit.putString(SettingsPreferences.KEY_CANDIDATE_COMMENT_MODE, value.content.uppercase())
                    .putBoolean(SettingsPreferences.KEY_SHOW_CANDIDATE_COMMENTS, value.content != "hide")
                name == "CandidateCommentContent" -> edit.putString(SettingsPreferences.KEY_CANDIDATE_COMMENT_CONTENT, value.content.uppercase())
                name == "LearnedMarkPen" -> edit.putString(SettingsPreferences.KEY_LEARNED_MARK_STYLE, if (value.boolean) "pen" else "dot")
                name == "PreeditPosition" -> edit.putString(SettingsPreferences.KEY_INPUT_TEXT_LOCATION,
                    if (value.content == "inline") SettingsPreferences.INPUT_TEXT_INPUT_BOX else SettingsPreferences.INPUT_TEXT_CANDIDATE_BAR)
            }
        }
        if ("DeleteSkipsPrediction" in changes.input) edit.remove("clear_swipe_skips_association")
        check(edit.commit()) { "无法写入跨端偏好" }
        changes.input["KeyVibration"]?.let { SettingsPreferences.setVibrationEnabled(context, it.jsonPrimitive.boolean) }
        changes.display["Accent"]?.let { value ->
            val theme = accents.getValue(value.jsonPrimitive.content)
            if (KeyboardThemes.themes.any { it.id == theme }) SettingsPreferences.setKeyboardTheme(context, theme)
        }
    }
}
