package com.kingzcheung.xime.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.LinearLayout
import android.widget.TextView
import com.kingzcheung.xime.platform.AndroidPlatform
import kotlin.math.roundToInt

/** 锁屏密码键盘的大小写状态：点一下大写一字母，再点一下锁定大写，第三下回小写。 */
internal enum class DirectBootShiftState(val label: String) {
    LOWER("⇧"),
    ONE_SHOT("⇧•"),
    CAPS_LOCK("⇪");

    val isUpper: Boolean get() = this != LOWER

    fun nextOnTap(): DirectBootShiftState = when (this) {
        LOWER -> ONE_SHOT
        ONE_SHOT -> CAPS_LOCK
        CAPS_LOCK -> LOWER
    }

    fun afterLetterCommit(): DirectBootShiftState = when (this) {
        ONE_SHOT -> LOWER
        LOWER, CAPS_LOCK -> this
    }
}

internal enum class DirectBootPage { LETTERS, SYMBOLS_1, SYMBOLS_2 }

internal sealed interface DirectBootKeyAction {
    data class Commit(val text: String) : DirectBootKeyAction
    data object Backspace : DirectBootKeyAction
    data object Enter : DirectBootKeyAction
    data object Shift : DirectBootKeyAction
    data class SwitchPage(val page: DirectBootPage) : DirectBootKeyAction
}

internal enum class DirectBootKeyRole { NORMAL, FUNCTION, ACCENT }

internal data class DirectBootKey(
    val label: String,
    val action: DirectBootKeyAction,
    val weight: Float = 1f,
    val role: DirectBootKeyRole = DirectBootKeyRole.NORMAL,
)

/**
 * 首次解锁前（Direct Boot）的纯数据键位表与回车动作规则。
 *
 * 覆盖全部 95 个可打印 ASCII 字符（`0x20..0x7E`：数字、大小写字母、空格与全部 32 个 ASCII 标点符号），
 * 确保任意复杂锁屏密码无需外部键盘或 ADB 即可完整输入。
 */
internal object DirectBootPasswordLayout {
    private fun charRow(chars: String): List<DirectBootKey> =
        chars.map { ch -> DirectBootKey(ch.toString(), DirectBootKeyAction.Commit(ch.toString())) }

    private val backspaceKey = DirectBootKey(
        label = "⌫",
        action = DirectBootKeyAction.Backspace,
        weight = 1.5f,
        role = DirectBootKeyRole.FUNCTION,
    )

    fun enterLabel(editorInfo: EditorInfo?): String = when (EnterKeyAction.editorAction(editorInfo?.imeOptions ?: 0)) {
        EditorInfo.IME_ACTION_GO -> "前往"
        EditorInfo.IME_ACTION_SEARCH -> "搜索"
        EditorInfo.IME_ACTION_NEXT -> "下一项"
        EditorInfo.IME_ACTION_DONE -> "完成"
        else -> "⏎"
    }

    /**
     * 锁屏密码框回车提交：
     * 1. 若宿主显式指定自定义 `actionId`，优先执行该动作；
     * 2. 若 `imeOptions` 声明了 `DONE / GO / NEXT / SEARCH / SEND` 且未设 `IME_FLAG_NO_ENTER_ACTION`，执行对应 EditorAction；
     * 3. 否则（或宿主未消费时）回退发送标准 `KEYCODE_ENTER` 按键事件，兼容原生 Keyguard 与各厂商锁屏。
     */
    fun performEnter(
        connection: InputConnection?,
        editorInfo: EditorInfo?,
        sendEnterKey: () -> Unit,
    ) {
        if (connection == null) {
            sendEnterKey()
            return
        }
        val customActionId = editorInfo?.actionId ?: 0
        if (customActionId != 0 && connection.performEditorAction(customActionId)) {
            return
        }
        val imeOptions = editorInfo?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val hasEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
            action in setOf(
                EditorInfo.IME_ACTION_DONE,
                EditorInfo.IME_ACTION_GO,
                EditorInfo.IME_ACTION_NEXT,
                EditorInfo.IME_ACTION_SEARCH,
                EditorInfo.IME_ACTION_SEND,
            )
        if (hasEnterAction && connection.performEditorAction(action)) {
            return
        }
        sendEnterKey()
    }

    fun rows(
        page: DirectBootPage,
        shift: DirectBootShiftState,
        enterText: String = "⏎",
    ): List<List<DirectBootKey>> {
        val enterKey = DirectBootKey(
            label = enterText,
            action = DirectBootKeyAction.Enter,
            weight = 1.6f,
            role = DirectBootKeyRole.ACCENT,
        )
        val spaceKey = DirectBootKey(
            label = "空格",
            action = DirectBootKeyAction.Commit(" "),
            weight = 3.4f,
        )
        return when (page) {
            DirectBootPage.LETTERS -> {
                fun letters(raw: String) = charRow(if (shift.isUpper) raw.uppercase() else raw)
                val shiftRole = if (shift.isUpper) DirectBootKeyRole.ACCENT else DirectBootKeyRole.FUNCTION
                listOf(
                    charRow("1234567890"),
                    letters("qwertyuiop"),
                    letters("asdfghjkl"),
                    listOf(
                        DirectBootKey(shift.label, DirectBootKeyAction.Shift, weight = 1.5f, role = shiftRole),
                    ) + letters("zxcvbnm") + backspaceKey,
                    listOf(
                        DirectBootKey("?123", DirectBootKeyAction.SwitchPage(DirectBootPage.SYMBOLS_1), weight = 1.5f, role = DirectBootKeyRole.FUNCTION),
                        DirectBootKey("_", DirectBootKeyAction.Commit("_")),
                        DirectBootKey("@", DirectBootKeyAction.Commit("@")),
                        spaceKey,
                        DirectBootKey(".", DirectBootKeyAction.Commit(".")),
                        enterKey,
                    ),
                )
            }

            DirectBootPage.SYMBOLS_1 -> listOf(
                charRow("1234567890"),
                charRow("!@#$%^&*()"),
                charRow("-_=+/\\|;:'"),
                listOf(
                    DirectBootKey("=\\<", DirectBootKeyAction.SwitchPage(DirectBootPage.SYMBOLS_2), weight = 1.5f, role = DirectBootKeyRole.FUNCTION),
                ) + charRow("\",.?<>~") + backspaceKey,
                listOf(
                    DirectBootKey("ABC", DirectBootKeyAction.SwitchPage(DirectBootPage.LETTERS), weight = 1.5f, role = DirectBootKeyRole.FUNCTION),
                    DirectBootKey("[", DirectBootKeyAction.Commit("[")),
                    DirectBootKey("]", DirectBootKeyAction.Commit("]")),
                    spaceKey,
                    DirectBootKey("{", DirectBootKeyAction.Commit("{")),
                    DirectBootKey("}", DirectBootKeyAction.Commit("}")),
                    enterKey,
                ),
            )

            DirectBootPage.SYMBOLS_2 -> listOf(
                charRow("`~\\|{}[]<>"),
                charRow("!@#$%^&*()"),
                charRow("-_=+/?;:'\""),
                listOf(
                    DirectBootKey("?123", DirectBootKeyAction.SwitchPage(DirectBootPage.SYMBOLS_1), weight = 1.5f, role = DirectBootKeyRole.FUNCTION),
                ) + charRow(",._-+=/") + backspaceKey,
                listOf(
                    DirectBootKey("ABC", DirectBootKeyAction.SwitchPage(DirectBootPage.LETTERS), weight = 1.5f, role = DirectBootKeyRole.FUNCTION),
                    DirectBootKey("`", DirectBootKeyAction.Commit("`")),
                    DirectBootKey("~", DirectBootKeyAction.Commit("~")),
                    spaceKey,
                    DirectBootKey("^", DirectBootKeyAction.Commit("^")),
                    enterKey,
                ),
            )
        }
    }
}

/**
 * 首次解锁前（Direct Boot）使用的纯原生 Android 视图锁屏密码键盘。
 *
 * 不依赖 Jetpack Compose、EmojiCompat、Rime JNI 或任何凭据加密区存储，
 * 冷启动瞬时挂载，避免任何未解锁阶段 Provider / 字体缓存 / 偏好读取异常。
 */
@SuppressLint("ViewConstructor")
internal class DirectBootPasswordView(
    context: Context,
    private val onText: (String) -> Unit,
    private val onBackspace: () -> Unit,
    private val onEnter: () -> Unit,
    private val canSwitchIme: () -> Boolean,
    private val onSwitchIme: () -> Unit,
    private val onHide: () -> Unit,
) : LinearLayout(context) {

    companion object {
        private const val BACKSPACE_INITIAL_DELAY_MS = 400L
        private const val BACKSPACE_REPEAT_INTERVAL_MS = 55L

        fun estimatedTotalHeightPx(context: Context): Int {
            val dm = context.resources.displayMetrics
            val landscape = context.resources.configuration.screenWidthDp > context.resources.configuration.screenHeightDp
            val totalDp = if (landscape) 204 else 260
            return (totalDp * dm.density).roundToInt()
        }
    }

    private var page: DirectBootPage = DirectBootPage.LETTERS
    private var shift: DirectBootShiftState = DirectBootShiftState.LOWER
    private var enterLabel: String = "⏎"
    private var navBottomInsetPx: Int = 0

    private val repeatHandler = Handler(Looper.getMainLooper())
    private var backspaceRepeating = false
    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (!backspaceRepeating) return
            onBackspace()
            repeatHandler.postDelayed(this, BACKSPACE_REPEAT_INTERVAL_MS)
        }
    }

    private val rowsContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    val backgroundColorArgb: Int
        get() = if (isNightMode()) 0xFF1B1C1F.toInt() else 0xFFE8EAED.toInt()

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = false
        setOnApplyWindowInsetsListener { _, insets ->
            val bottom = if (AndroidPlatform.windowInsetTypes) {
                insets.getInsets(WindowInsets.Type.systemBars()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }.coerceAtLeast(0)
            if (bottom != navBottomInsetPx) {
                navBottomInsetPx = bottom
                applyContainerPadding()
            }
            insets
        }
        addView(rowsContainer)
        rebuild()
    }

    fun updateEditorInfo(info: EditorInfo?) {
        val nextEnter = DirectBootPasswordLayout.enterLabel(info)
        if (nextEnter != enterLabel) {
            enterLabel = nextEnter
            rebuild()
        }
    }

    fun onShown(info: EditorInfo?) {
        enterLabel = DirectBootPasswordLayout.enterLabel(info)
        rebuild()
    }

    fun onConfigurationUpdated(newConfig: Configuration) {
        stopBackspaceRepeat()
        rebuild(newConfig)
    }

    override fun onDetachedFromWindow() {
        stopBackspaceRepeat()
        super.onDetachedFromWindow()
    }

    private fun stopBackspaceRepeat() {
        backspaceRepeating = false
        repeatHandler.removeCallbacks(backspaceRepeatRunnable)
    }

    private fun isNightMode(cfg: Configuration = resources.configuration): Boolean =
        (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun applyContainerPadding(cfg: Configuration = resources.configuration) {
        val landscape = cfg.screenWidthDp > cfg.screenHeightDp
        val horizontal = dp(if (landscape) 6f else 4f)
        val top = dp(4f)
        val baseBottom = dp(if (landscape) 4f else 6f)
        setPadding(horizontal, top, horizontal, baseBottom + navBottomInsetPx)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun rebuild(cfg: Configuration = resources.configuration) {
        stopBackspaceRepeat()
        val dark = isNightMode(cfg)
        val landscape = cfg.screenWidthDp > cfg.screenHeightDp
        val bgColor = if (dark) 0xFF1B1C1F.toInt() else 0xFFE8EAED.toInt()
        val normalKeyBg = if (dark) 0xFF2E3036.toInt() else 0xFFFFFFFF.toInt()
        val normalKeyPressed = if (dark) 0xFF43464F.toInt() else 0xFFD2D6DC.toInt()
        val funcKeyBg = if (dark) 0xFF23252A.toInt() else 0xFFDADCE0.toInt()
        val funcKeyPressed = if (dark) 0xFF383B43.toInt() else 0xFFC2C6CC.toInt()
        val accentKeyBg = if (dark) 0xFF3B66D4.toInt() else 0xFF2B57D0.toInt()
        val accentKeyPressed = if (dark) 0xFF517BE3.toInt() else 0xFF1F45B0.toInt()
        val keyTextColor = if (dark) 0xFFF1F3F5.toInt() else 0xFF1F1F1F.toInt()
        val hintColor = if (dark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()

        setBackgroundColor(bgColor)
        applyContainerPadding(cfg)
        rowsContainer.removeAllViews()

        // 顶部状态与逃生栏（说明未解锁状态、多输入法时允许切输入法、可收起键盘看清锁屏界面）
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(if (landscape) 26f else 30f))
            setPadding(dp(6f), 0, dp(4f), dp(2f))
        }
        val statusView = TextView(context).apply {
            text = "设备未解锁 · 解锁后自动载入完整键盘"
            setTextColor(hintColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(statusView)
        if (canSwitchIme()) {
            header.addView(buildHeaderAction("换输入法", keyTextColor, funcKeyPressed) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onSwitchIme()
            })
        }
        header.addView(buildHeaderAction("收起", keyTextColor, funcKeyPressed) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onHide()
        })
        rowsContainer.addView(header)

        val rowHeightPx = dp(if (landscape) 34f else 44f)
        val keyGapX = dp(2.5f)
        val keyGapY = dp(if (landscape) 2.5f else 3.5f)
        val cornerRadius = dp(6f).toFloat()

        val rows = DirectBootPasswordLayout.rows(page, shift, enterLabel)
        rows.forEachIndexed { rowIndex, keys ->
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, rowHeightPx).apply {
                    topMargin = keyGapY
                    bottomMargin = if (rowIndex == rows.lastIndex) keyGapY else 0
                }
                // 字母页第三排（asdfghjkl 9 键）两侧略收半键，贴近标准 26 键肌肉记忆
                if (page == DirectBootPage.LETTERS && rowIndex == 2) {
                    val inset = dp(14f)
                    setPadding(inset, 0, inset, 0)
                }
            }
            keys.forEach { key ->
                val (normalBg, pressedBg, textColor) = when (key.role) {
                    DirectBootKeyRole.NORMAL -> Triple(normalKeyBg, normalKeyPressed, keyTextColor)
                    DirectBootKeyRole.FUNCTION -> Triple(funcKeyBg, funcKeyPressed, keyTextColor)
                    DirectBootKeyRole.ACCENT -> Triple(accentKeyBg, accentKeyPressed, 0xFFFFFFFF.toInt())
                }
                val cell = TextView(context).apply {
                    text = key.label
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(textColor)
                    val isSingleChar = key.label.length == 1 && key.role == DirectBootKeyRole.NORMAL
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, when {
                        isSingleChar -> if (landscape) 16f else 18.5f
                        key.label.length >= 3 -> 12.5f
                        else -> 14f
                    })
                    typeface = if (key.role == DirectBootKeyRole.ACCENT) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    background = keyDrawable(normalBg, pressedBg, cornerRadius)
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, key.weight.coerceAtLeast(0.5f)).apply {
                        leftMargin = keyGapX
                        rightMargin = keyGapX
                    }
                }
                if (key.action is DirectBootKeyAction.Backspace) {
                    cell.setOnTouchListener { v, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                v.isPressed = true
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                onBackspace()
                                stopBackspaceRepeat()
                                backspaceRepeating = true
                                repeatHandler.postDelayed(backspaceRepeatRunnable, BACKSPACE_INITIAL_DELAY_MS)
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                v.isPressed = false
                                stopBackspaceRepeat()
                                true
                            }
                            else -> false
                        }
                    }
                } else {
                    cell.setOnClickListener { v ->
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        handleKeyAction(key.action)
                    }
                }
                rowLayout.addView(cell)
            }
            rowsContainer.addView(rowLayout)
        }
    }

    private fun buildHeaderAction(label: String, textColor: Int, pressedBg: Int, onClick: () -> Unit): View =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            background = keyDrawable(0x00000000, pressedBg, dp(4f).toFloat())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                leftMargin = dp(4f)
            }
            setOnClickListener { onClick() }
        }

    private fun keyDrawable(normalColor: Int, pressedColor: Int, radiusPx: Float): StateListDrawable {
        fun shape(color: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(color)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(pressedColor))
            addState(intArrayOf(), shape(normalColor))
        }
    }

    private fun handleKeyAction(action: DirectBootKeyAction) {
        when (action) {
            is DirectBootKeyAction.Commit -> {
                onText(action.text)
                val isAsciiLetter = action.text.length == 1 && action.text[0].isLetter()
                if (isAsciiLetter) {
                    val nextShift = shift.afterLetterCommit()
                    if (nextShift != shift) {
                        shift = nextShift
                        rebuild()
                    }
                }
            }
            DirectBootKeyAction.Backspace -> onBackspace()
            DirectBootKeyAction.Enter -> onEnter()
            DirectBootKeyAction.Shift -> {
                shift = shift.nextOnTap()
                rebuild()
            }
            is DirectBootKeyAction.SwitchPage -> {
                if (page != action.page) {
                    page = action.page
                    rebuild()
                }
            }
        }
    }
}
