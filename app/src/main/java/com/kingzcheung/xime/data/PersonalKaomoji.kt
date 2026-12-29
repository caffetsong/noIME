package com.kingzcheung.xime.data

import android.content.Context
import com.kingzcheung.xime.settings.IncognitoState
import org.json.JSONArray

/** 用户主动保存的自定义颜文字，与有条数上限的「最近」分开存储。 */
internal object PersonalKaomoji {
    private const val KEY = "personal_kaomoji"
    const val MAX_CODE_POINTS = 48
    val privateInput get() = IncognitoState.active || IncognitoState.passwordField

    enum class RejectReason(val message: String) {
        EMPTY("请输入颜文字"),
        MULTILINE("颜文字不能包含换行"),
        TOO_LONG("颜文字过长（最多 $MAX_CODE_POINTS 个字符）"),
        NOT_KAOMOJI("请输入颜文字，不能添加普通文字或链接"),
        DUPLICATE("已添加过这枚颜文字"),
        PRIVATE_MODE("无痕输入时不能添加颜文字"),
    }

    sealed interface ValidationResult {
        data class Valid(val face: String) : ValidationResult
        data class Invalid(val reason: RejectReason) : ValidationResult {
            val message: String get() = reason.message
        }
    }

    private val CLASSIC_LETTER_FACES = setOf(
        "QAQ", "TAT", "QwQ", "QvQ", "OvO", "OwO", "UwU", "TwT", "ToT",
        "orz", "Orz", "OTZ", "XD", "xD", "T^T", "Q^Q",
        "O_O", "o_o", "O_o", "o_O", "0_0", "x_x", "X_X",
        "-_-", "=_=", "^_^", "^o^", "^.^", ">_<", ">.<", "+_+", "*_*", "~_~",
    )

    private val CLASSIC_WESTERN_REGEX = Regex(
        """^(?:[oO\}*]?\s*[:;=8BxX][-^',‑~]{0,2}[)(DPpOo0*$|\\/\[\]!3<>Xx]|[)(][:;=][-^']?|\*\\0/\*)$"""
    )

    private val SYMMETRIC_ASCII_ENCLOSED_REGEX = Regex(
        """^[\(\uFF08\[](?:[TQoO0xX\^><\.\-;:+=*])[_\.\-\s]?(?:[TQoO0xX\^><\.\-;:+=*])?[\)\uFF09\]]$"""
    )

    private val URL_OR_EMAIL_REGEX = Regex(
        """(?:https?://|www\.|mailto:|content://|file://|[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}|\b[a-zA-Z0-9-]+\.(?:com|cn|net|org|io|jp|dev|app|me|tv|cc)\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val PLAIN_PROSE_PUNCT = setOf(
        ',', '.', '!', '?', ':', ';', '\'', '"', '“', '”', '‘', '’',
        '，', '。', '！', '？', '：', '；', '、', '…', '—', '-', '~',
        '(', ')', '[', ']', '{', '}', '（', '）', '【', '】', '「', '」', '『', '』', '《', '》', '〈', '〉',
        '/', '\\', '|', '@', '#', '$', '%', '&', '+', '=', '*', '¥', '€', '£',
    ).map { it.code }.toHashSet()

    private val KAOMOJI_KANA_GLYPHS = setOf(
        'ノ', 'ﾉ', 'ヽ', 'ヾ', 'ミ', 'っ', 'つ', 'ッ', 'ヘ', 'へ', 'し', 'メ', 'ゞ', 'ｰ', 'く', 'コ', 'ロ',
    ).map { it.code }.toHashSet()

    private val FACE_OPENERS = intArrayOf('('.code, '（'.code, 'ʕ'.code, '꒰'.code, '⊂'.code, '༼'.code, '['.code, '【'.code)
    private val FACE_CLOSERS = intArrayOf(')'.code, '）'.code, 'ʔ'.code, '꒱'.code, '⊃'.code, '༽'.code, ']'.code, '】'.code)

    fun get(context: Context): List<String> = RecentUsageStore.get(context, KEY)

    fun validate(context: Context, raw: String): ValidationResult =
        validate(raw, get(context), privateInput)

    fun isValidKaomoji(raw: String): Boolean =
        validate(raw, emptyList(), isPrivate = false) is ValidationResult.Valid

    fun validate(
        raw: String,
        existing: Collection<String> = emptyList(),
        isPrivate: Boolean = false,
    ): ValidationResult {
        if (isPrivate) return ValidationResult.Invalid(RejectReason.PRIVATE_MODE)
        val edgeTrimmed = raw.trim { it == ' ' || it == '\t' }
        if (edgeTrimmed.any { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' || it.isISOControl() }) {
            return ValidationResult.Invalid(RejectReason.MULTILINE)
        }
        val face = edgeTrimmed.trim()
        if (face.isEmpty()) return ValidationResult.Invalid(RejectReason.EMPTY)
        val cpCount = face.codePointCount(0, face.length)
        if (cpCount > MAX_CODE_POINTS) return ValidationResult.Invalid(RejectReason.TOO_LONG)
        if (!looksLikeKaomoji(face, cpCount)) return ValidationResult.Invalid(RejectReason.NOT_KAOMOJI)
        if (face in existing) return ValidationResult.Invalid(RejectReason.DUPLICATE)
        return ValidationResult.Valid(face)
    }

    private fun looksLikeKaomoji(face: String, cpCount: Int): Boolean {
        if (cpCount < 2 || face.equals("delete", ignoreCase = true)) return false
        if (URL_OR_EMAIL_REGEX.containsMatchIn(face)) return false
        if (face in CLASSIC_LETTER_FACES || CLASSIC_WESTERN_REGEX.matches(face) ||
            SYMMETRIC_ASCII_ENCLOSED_REGEX.matches(face)
        ) return true

        var hanCount = 0
        var hanRun = 0
        var maxHanRun = 0
        var latinCount = 0
        var latinRun = 0
        var maxLatinRun = 0
        var proseKanaRun = 0
        var maxProseKanaRun = 0
        var digitCount = 0
        var bmpSymbolCount = 0
        var expressiveGlyphs = 0
        var hasOpener = false
        var hasCloser = false

        var i = 0
        while (i < face.length) {
            val cp = face.codePointAt(i)
            i += Character.charCount(cp)

            if (cp in FACE_OPENERS) hasOpener = true
            if (cp in FACE_CLOSERS) hasCloser = true

            val script = Character.UnicodeScript.of(cp)
            val isHan = script == Character.UnicodeScript.HAN
            val isAsciiLatin = cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code
            val isProseKana = (script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) &&
                cp !in KAOMOJI_KANA_GLYPHS
            val isDigit = cp in '0'.code..'9'.code || cp in '０'.code..'９'.code

            if (isHan) {
                hanCount++
                hanRun++
                if (hanRun > maxHanRun) maxHanRun = hanRun
            } else {
                hanRun = 0
            }

            if (isAsciiLatin) {
                latinCount++
                latinRun++
                if (latinRun > maxLatinRun) maxLatinRun = latinRun
            } else {
                latinRun = 0
            }

            if (isProseKana) {
                proseKanaRun++
                if (proseKanaRun > maxProseKanaRun) maxProseKanaRun = proseKanaRun
            } else {
                proseKanaRun = 0
            }

            if (isDigit) digitCount++

            val isWhitespace = Character.isWhitespace(cp)
            val isVariationOrJoiner = cp == 0xFE0F || cp == 0xFE0E || cp == 0x200D
            if (cp <= 0xFFFF && !isHan && !isAsciiLatin && !isProseKana && !isDigit &&
                !isWhitespace && !isVariationOrJoiner
            ) {
                bmpSymbolCount++
                if (cp !in PLAIN_PROSE_PUNCT) {
                    expressiveGlyphs++
                }
            }
        }

        // Reject pure supplementary-plane Emoji strings (those belong in Emoji, not Kaomoji)
        if (bmpSymbolCount == 0) return false
        // Reject Chinese/English/Japanese prose phrases and sentences
        if (maxHanRun > 1 || hanCount > 2) return false
        if (maxLatinRun > 3 || latinCount > 4) return false
        if (maxProseKanaRun >= 3) return false

        val hasFaceEnclosure = hasOpener && hasCloser
        // Reject plain punctuation strings ("???", "...", "()", "【】") and plain numbers/dates/math ("2026-12-12", "(123)")
        if (expressiveGlyphs == 0) return false
        if (hanCount > 0 || latinCount > 0 || digitCount > 0) {
            return hasFaceEnclosure || expressiveGlyphs >= 2
        }
        return true
    }

    fun add(context: Context, raw: String): List<String> {
        val previous = get(context)
        val checked = validate(raw, previous, privateInput)
        if (checked !is ValidationResult.Valid) return previous
        val next = listOf(checked.face) + previous
        context.getSharedPreferences(ExpressionPanelMemory.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY, JSONArray(next).toString()).apply()
        return next
    }

    fun remove(context: Context, face: String): List<String> {
        val previous = get(context)
        if (face !in previous) return previous
        val next = previous - face
        val edit = context.getSharedPreferences(ExpressionPanelMemory.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY, JSONArray(next).toString())
        // 内置表情即使从「我的」移除，原有的使用记录也不应消失。
        if (KaomojiData.categories.none { face in it.faces }) {
            val key = RecentUsageStore.KEY_RECENT_KAOMOJI
            val recent = RecentUsageStore.get(context, key)
            if (face in recent) edit.putString(key, JSONArray(recent - face).toString())
        }
        edit.apply()
        return next
    }
}
