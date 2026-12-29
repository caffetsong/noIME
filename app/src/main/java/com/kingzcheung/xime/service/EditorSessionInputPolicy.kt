package com.kingzcheung.xime.service

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kingzcheung.xime.keyboard.KeyboardPanelLaunch
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.viewmodel.KeyboardUiState

/** Field constraints belong to one editor session, never to the user's saved language/profile. */
internal data class EditorFieldPolicy(
    val kind: Kind = Kind.TEXT,
    val signed: Boolean = false,
    val decimal: Boolean = false,
) {
    enum class Kind { TEXT, PASSWORD, VISIBLE_PASSWORD, NUMBER_PASSWORD, NUMBER, PHONE, DATE, TIME, DATETIME, ADDRESS, SEARCH_OR_ADDRESS }

    val scoped: Boolean get() = kind != Kind.TEXT
    val isAddressField: Boolean get() = kind == Kind.ADDRESS || kind == Kind.SEARCH_OR_ADDRESS
    val numberPanel: Boolean get() = kind in setOf(Kind.NUMBER_PASSWORD, Kind.NUMBER, Kind.PHONE, Kind.DATE, Kind.TIME, Kind.DATETIME)
    /**
     * 进框时弹不弹数字键盘：数字密码框一定弹（只收数字）；号码、数字、日期时间框跟着「数字框自动数字键盘」。
     * 以前这些框一律弹，开关关了也照样弹（11-29 群友：关了开关，登录手机号框还是数字键盘）。关着时给字母键盘，123 键切数字。
     */
    fun wantsNumberPanel(autoNumberKeyboard: Boolean): Boolean = kind == Kind.NUMBER_PASSWORD || numberPanel && autoNumberKeyboard
    /**
     * 可见密码（VISIBLE_PASSWORD）先给英文，但语言键能切回中文，只在这个框里有效（用户 11-13：写代码的软件被锁成英文切不回中文）。
     * 文字密码框（PASSWORD / WEB_PASSWORD）也一样（用户 11-16：压缩包的密码是中文，密码框里切不了中文）：
     * 进框还是英文 26 键，切到中文只在这个框里有效，离开就回原来的语言。数字密码照旧只给数字。
     * 无论切没切，仍按密码框处理：不学词、不联想、不进剪贴板历史（EditorInfoClassifier.isSecretEditor、
     * IncognitoState 不变）；文字密码框也不开语音（[blocksVoice]）。
     */
    val allowsNativeInput: Boolean get() = isAddressField || kind == Kind.VISIBLE_PASSWORD || kind == Kind.PASSWORD
    val locksNativeInput: Boolean get() = scoped && !allowsNativeInput
    /** 密码框不开麦：说出来的密码会经过识别（可能是在线识别）。可见密码（代码编辑器）照旧能说。 */
    val blocksVoice: Boolean get() = locksNativeInput || kind == Kind.PASSWORD

    /** Only a newly typed key is converted. Existing content and explicit paste never enter here. */
    fun typedLiteral(text: String): String {
        val ascii = buildString {
            text.forEach { c ->
                append(when {
                    c == '\u3000' -> ' '
                    c in '\uff01'..'\uff5e' -> (c.code - 0xfee0).toChar()
                    else -> punctuationWidth(c.toString(), false, false)
                })
            }
        }
        val accepted: (Char) -> Boolean = when (kind) {
            Kind.NUMBER_PASSWORD -> { c -> c in '0'..'9' }
            // 小数点、逗号交给输入框自己判断：不少应用声明纯数字框，却自己接受小数（#92 Weex 价格框）。
            Kind.NUMBER -> { c -> c in '0'..'9' || c in ".," || signed && c in "+-" }
            Kind.PHONE -> { c -> c in '0'..'9' || c in "+*#,; ()-.N" }
            Kind.DATE -> { c -> c in '0'..'9' || c in "/-. " }
            Kind.TIME -> { c -> c in '0'..'9' || c in ":. aApPmM" }
            Kind.DATETIME -> { c -> c in '0'..'9' || c in "/-:. aApPmM" }
            Kind.PASSWORD, Kind.VISIBLE_PASSWORD, Kind.ADDRESS -> { c -> c in ' '..'~' }
            Kind.TEXT, Kind.SEARCH_OR_ADDRESS -> { _ -> true }
        }
        // Do not partially deliver a generated non-ASCII word/candidate.
        return ascii.takeIf { it.all(accepted) }.orEmpty()
    }

    companion object {
        private val searchHint = Regex("""\bsearch\b|搜索|搜尋|搜寻|検索|검색""", RegexOption.IGNORE_CASE)
        private val addressHint = Regex("""https?://|\b(?:url|uri|website|web address|link)\b|网址|網址|地址|链接|連結""", RegexOption.IGNORE_CASE)
        private val alternative = Regex("""\bor\b|或|または|하거나""", RegexOption.IGNORE_CASE)
        // Match a dedicated prompt as a whole. A translated omnibox hint may also contain "URL".
        private val addressOnlyHint = Regex(
            """(?:(?:https?://|www\.)\S*|""" +
                """(?:(?:enter|paste|type)\s+(?:(?:an?|the|your)\s+)?)?(?:(?:website|server|callback|search engine)\s+)?(?:url|uri|website|(?:web )?address|link)|""" +
                """(?:请|請)?(?:输入|輸入|填写|填寫|粘贴|貼上)?\s*(?:网站|網站|服务器|伺服器|回调|回呼|搜索引擎|搜尋引擎)?\s*(?:网址|網址|地址|链接|連結|url|uri))[:：]?""",
            RegexOption.IGNORE_CASE,
        )

        fun from(info: EditorInfo?): EditorFieldPolicy {
            val type = info?.inputType ?: InputType.TYPE_NULL
            val policy = fromInputType(type)
            if ((policy.kind == Kind.PASSWORD || policy.kind == Kind.VISIBLE_PASSWORD) &&
                EditorInfoClassifier.isTerminalEditor(info)) return EditorFieldPolicy()
            if (info == null || policy.kind != Kind.ADDRESS ||
                type and InputType.TYPE_MASK_VARIATION != InputType.TYPE_TEXT_VARIATION_URI) return policy

            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            if (action == EditorInfo.IME_ACTION_SEARCH) return EditorFieldPolicy(Kind.SEARCH_OR_ADDRESS)
            val hint = info.hintText?.take(256)?.toString()?.trim().orEmpty()
            val namesAddress = addressHint.containsMatchIn(hint)
            val offersSearch = searchHint.containsMatchIn(hint) && (!namesAddress || alternative.containsMatchIn(hint))
            // A URI keyboard with a Go button may submit a search or a URL. Web editors can
            // omit the hint altogether. Do not force ASCII unless the purpose is explicit.
            val purpose = hint.ifEmpty { info.fieldName?.substringAfterLast('/')?.replace('_', ' ').orEmpty() }
            val mixed = offersSearch || (action == EditorInfo.IME_ACTION_GO && !addressOnlyHint.matches(purpose))
            return if (mixed) EditorFieldPolicy(Kind.SEARCH_OR_ADDRESS) else policy
        }

        fun fromInputType(inputType: Int): EditorFieldPolicy {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> when (variation) {
                    // 多行的「密码框」是借密码类型关掉联想、自动改正的代码编辑器（真正的密码框只有一行）：
                    // 和可见密码一样先给英文、能切中文、能说话（用户 11-13：写代码、命令行一类的应用都要能打中文）。
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> EditorFieldPolicy(
                        if (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) Kind.VISIBLE_PASSWORD else Kind.PASSWORD)
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> EditorFieldPolicy(Kind.VISIBLE_PASSWORD)
                    InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_URI -> EditorFieldPolicy(Kind.ADDRESS)
                    else -> EditorFieldPolicy()
                }
                InputType.TYPE_CLASS_NUMBER -> if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
                    EditorFieldPolicy(Kind.NUMBER_PASSWORD)
                else EditorFieldPolicy(Kind.NUMBER,
                    signed = inputType and InputType.TYPE_NUMBER_FLAG_SIGNED != 0,
                    decimal = inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0)
                InputType.TYPE_CLASS_PHONE -> EditorFieldPolicy(Kind.PHONE)
                InputType.TYPE_CLASS_DATETIME -> EditorFieldPolicy(when (variation) {
                    InputType.TYPE_DATETIME_VARIATION_DATE -> Kind.DATE
                    InputType.TYPE_DATETIME_VARIATION_TIME -> Kind.TIME
                    else -> Kind.DATETIME
                })
                else -> EditorFieldPolicy()
            }
        }
    }
}

internal data class EditorSessionPresentation(val isAsciiMode: Boolean, val currentSchemaId: String)

/** 试没部署的布局：键盘照 [schemaId] 画，输入那边的状态不变（见 [EditorSessionInputPolicy.trialKeys]）。 */
internal fun KeyboardUiState.showingTrialKeys(schemaId: String?): KeyboardUiState = if (schemaId == null) this
    else copy(currentSchemaId = schemaId, isAsciiMode = false, schemaName = InputProfiles.current(schemaId).layout.displayName)

internal class EditorSessionInputPolicy {
    @Volatile var field = EditorFieldPolicy(); private set
    @Volatile var asciiOverride: Boolean? = null; private set
    @Volatile var schemaOverride: String? = null; private set
    @Volatile private var restoreAscii: Boolean? = null
    /** Search-or-address bars, and email/URL fields when 「网址、邮箱框自动切英文」 is off, keep the current language. */
    @Volatile private var keepsLanguage = false
    private var original: EditorSessionPresentation? = null
    private var editorIdentity: Triple<String?, Int, Int>? = null

    /** 设置页「试键盘」指定的布局（他 12-18）：和地址栏一样只在这个框里有效，离开就回原来的语言和方案。 */
    @Volatile private var trial: KeyboardPanelLaunch.Trial? = null
    /** 试的布局没部署时只画它的键（引擎照用原来的方案，直接出字母）；在框里另选了布局就不画了。键盘界面读它。 */
    var trialKeys by mutableStateOf<String?>(null); private set
    /** 试英文键盘、或只画键：字母直接上屏，不经过方案。 */
    val trialTypesLetters: Boolean get() = trial != null && asciiOverride == true

    /** 这个框里换的语言、布局只在框里有效，不写进设置。 */
    val scoped: Boolean get() = this.field.scoped || trial != null
    val locksNativeInput: Boolean get() = this.field.locksNativeInput
    val directInput: Boolean get() = this.field.scoped && this.field.kind != EditorFieldPolicy.Kind.SEARCH_OR_ADDRESS && asciiOverride == true

    fun begin(info: EditorInfo?, restarting: Boolean, currentAscii: Boolean, currentSchema: String,
        addressEnglish: Boolean = true, trial: KeyboardPanelLaunch.Trial? = null): EditorSessionPresentation {
        val identity = info?.let { Triple(it.packageName, it.fieldId, it.inputType) }
        val next = EditorFieldPolicy.from(info)
        // Browsers can restart a named navigation bar as a new connection and change
        // suggestion flags, even though the user is still typing in the same view.
        val sameNavigationBar = next.kind == EditorFieldPolicy.Kind.SEARCH_OR_ADDRESS && field == next &&
            identity != null && !identity.first.isNullOrEmpty() && (restarting || identity.second > 0) &&
            editorIdentity?.first == identity.first && editorIdentity?.second == identity.second
        if (trial == this.trial && ((restarting && identity == editorIdentity && field == next) || sameNavigationBar)) {
            editorIdentity = identity
            return EditorSessionPresentation(asciiOverride ?: currentAscii, schemaOverride ?: currentSchema)
        }
        val wasScoped = scoped
        val previous = original ?: EditorSessionPresentation(currentAscii, currentSchema)
        field = next
        this.trial = trial
        trialKeys = trial?.schemaId?.takeIf { trial.keysOnly }
        editorIdentity = identity
        schemaOverride = trial?.schemaId?.takeIf { !trial.keysOnly && it != InputModes.ENGLISH }
        keepsLanguage = next.kind == EditorFieldPolicy.Kind.SEARCH_OR_ADDRESS ||
            next.kind == EditorFieldPolicy.Kind.ADDRESS && !addressEnglish
        asciiOverride = when {
            trial != null -> schemaOverride == null
            !next.scoped -> null
            keepsLanguage -> previous.isAsciiMode.takeIf { wasScoped }
            else -> true
        }
        restoreAscii = previous.isAsciiMode.takeIf { wasScoped && !scoped }
        original = previous.takeIf { scoped }
        return EditorSessionPresentation(asciiOverride ?: previous.isAsciiMode, schemaOverride ?: previous.currentSchemaId)
    }

    /** Explicit internationalized email/URL input is allowed, and remains local to this field. */
    fun choose(ascii: Boolean, schema: String? = null): Boolean {
        if (locksNativeInput && !ascii) return false
        if (scoped) {
            asciiOverride = ascii
            if (!schema.isNullOrEmpty()) schemaOverride = schema
            trialKeys = null
        }
        restoreAscii = null
        return true
    }

    fun engineAsciiOverride(): Boolean? = asciiOverride ?: restoreAscii

    fun completePreparation(engineAscii: Boolean, engineSchema: String) {
        // On a cold start the saved language and layout are available only after Rime is ready.
        if (keepsLanguage && asciiOverride == null)
            original = EditorSessionPresentation(engineAscii, engineSchema)
        if (!scoped) restoreAscii = null
    }
}
