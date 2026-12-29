package com.kingzcheung.xime.service

/**
 * 应用把正在打字的文字框临时换成 TYPE_NULL 时，实体键盘的打字键先留在 CyIME 手里（他 12-17）。
 *
 * Claude 应用每发一条消息，都先把输入框重启成 inputType=0（TYPE_NULL），约 1.6 秒后再重启回文字框。
 * 这中间没有输入框，实体键盘的键照「非输入框直通」交给应用，应用把第一个字母原样写进框里：
 * 接着打 ranhou 就成了「r案后」。现在：同一个应用里上一个是文字框、刚换成 TYPE_NULL 时开一个约 2 秒的窗口，
 * 窗口里的打字键（字母、数字、标点、空格、退格，按下和抬起）按顺序存着：
 * - 同一个应用的文字框在窗口里回来了：按原顺序交给正常的按键处理，等于是在新框里按的（[Resolution.Replay]）。
 * - 窗口到了还没回来：照原样补发给应用，和以前直通一样（[Resolution.Release]）。
 * - 换到别的应用：这些键不是给它的，丢掉（[Resolution.Drop]）。
 *
 * 只在「文字框 → TYPE_NULL」这一跳之后开窗口：游戏、终端、本来就是 TYPE_NULL 的页面（列表页的快捷键）照旧直通。
 * 只在主线程用。[E] 是按键事件（测试里用别的类型）。
 */
internal class NullEditorKeyHold<E>(private val windowMs: Long = WINDOW_MS) {
    sealed interface Resolution<out E> {
        data object None : Resolution<Nothing>
        data class Replay<E>(val events: List<E>) : Resolution<E>
        data class Release<E>(val events: List<E>) : Resolution<E>
        data class Drop<E>(val events: List<E>) : Resolution<E>
    }

    /** 最近开始的文字框在哪个应用；随后开始的不是文字框就清掉，只认紧挨着的那一跳。 */
    private var lastTextPackage: String? = null
    private var holdPackage: String? = null
    private var holdUntil = 0L
    private val held = ArrayList<E>()
    /** 存着的按下：它们的抬起也要存，回放时成对。 */
    private val heldDowns = HashSet<Int>()

    val holdingPackage: String? get() = holdPackage
    val deadline: Long get() = holdUntil

    /**
     * 新输入框开始（onStartInput）。[textEditor]：文字类输入框；[nullEditor]：TYPE_NULL 或没有 EditorInfo；
     * [excluded]：终端、游戏这类不该开窗口的。返回之前存着的键怎么处理。
     */
    fun editorStarted(pkg: String?, textEditor: Boolean, nullEditor: Boolean, excluded: Boolean, now: Long): Resolution<E> {
        val resolution: Resolution<E> = when {
            holdPackage == null -> Resolution.None
            pkg == holdPackage && textEditor -> Resolution.Replay(takeHeld())
            // 同一个应用又重启成 TYPE_NULL（来回跳两次）：接着存，不延长窗口。
            pkg == holdPackage && nullEditor && now < holdUntil -> Resolution.None
            pkg == holdPackage && now >= holdUntil -> Resolution.Release(takeHeld())
            else -> Resolution.Drop(takeHeld())
        }
        if (holdPackage == null && nullEditor && !excluded && !pkg.isNullOrEmpty() && pkg == lastTextPackage) {
            holdPackage = pkg
            holdUntil = now + windowMs
        }
        lastTextPackage = if (textEditor && !excluded) pkg else null
        return resolution
    }

    /** 窗口开着时收下这个打字键（按下，或者存过按下的那个键的抬起）；收下返回 true。 */
    fun hold(event: E, keyCode: Int, down: Boolean, typingKey: Boolean, now: Long): Boolean {
        if (holdPackage == null || now >= holdUntil) return false
        if (down) {
            if (!typingKey) return false
            heldDowns += keyCode
        } else if (!heldDowns.remove(keyCode)) return false
        held += event
        return true
    }

    /** 窗口到时（主线程定时）：还没回来就把存着的键交出去补发；窗口没到或已经处理过返回空。 */
    fun expire(now: Long): List<E> {
        if (holdPackage == null || now < holdUntil) return emptyList()
        return takeHeld()
    }

    private fun takeHeld(): List<E> {
        val events = held.toList()
        held.clear()
        heldDowns.clear()
        holdPackage = null
        holdUntil = 0L
        return events
    }

    companion object {
        const val WINDOW_MS = 2_000L
    }
}

/** 窗口里要留下的打字键：字母、数字、标点、空格、退格，不带 Ctrl/Alt/Win（快捷键照旧交给应用）。 */
internal fun isHeldTypingKey(keyCode: Int, ctrl: Boolean, alt: Boolean, meta: Boolean): Boolean {
    if (ctrl || alt || meta) return false
    return keyCode in android.view.KeyEvent.KEYCODE_A..android.view.KeyEvent.KEYCODE_Z ||
        keyCode in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 ||
        keyCode in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 ||
        keyCode in heldPunctuationKeys
}

private val heldPunctuationKeys = setOf(
    android.view.KeyEvent.KEYCODE_SPACE, android.view.KeyEvent.KEYCODE_DEL,
    android.view.KeyEvent.KEYCODE_GRAVE, android.view.KeyEvent.KEYCODE_MINUS, android.view.KeyEvent.KEYCODE_EQUALS,
    android.view.KeyEvent.KEYCODE_LEFT_BRACKET, android.view.KeyEvent.KEYCODE_RIGHT_BRACKET,
    android.view.KeyEvent.KEYCODE_BACKSLASH, android.view.KeyEvent.KEYCODE_SEMICOLON,
    android.view.KeyEvent.KEYCODE_APOSTROPHE, android.view.KeyEvent.KEYCODE_COMMA,
    android.view.KeyEvent.KEYCODE_PERIOD, android.view.KeyEvent.KEYCODE_SLASH,
    android.view.KeyEvent.KEYCODE_NUMPAD_ADD, android.view.KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
    android.view.KeyEvent.KEYCODE_NUMPAD_MULTIPLY, android.view.KeyEvent.KEYCODE_NUMPAD_DIVIDE,
    android.view.KeyEvent.KEYCODE_NUMPAD_DOT,
)
