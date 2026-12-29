package com.kingzcheung.xime.keyboard

/**
 * 收起键盘再在同一个输入框弹出时，键盘原样回来：停在数字页还是数字页，英文大写锁定还锁着（他 12-14）。
 * 目的：收起只是把键盘藏起来，不算换输入框，不该把人切好的状态打回去。
 *
 * 规矩：
 * - 收起那一下记一次（[hide]）：收起按钮、onFinishInputView、onWindowHidden 都会来，只记第一下；后面那几步会关符号面板、
 *   把键盘复位成字母页（#334）、清大写，不能把记下的冲掉。弹出（[shown]）以后才再记。
 * - 只放回同一个输入框（包名 + 控件 id + 输入类型，和 onStartInput 的 sameField 一样）：收着时换到别的框（[fieldStarted]）
 *   就丢掉，那边照原来的规矩（输入框类型、「记住上次停在的数字/符号页」开关、#334 收起回字母页）。
 * - 停的页：收起后一分钟内（[KEEP_PAGE_MS]）再打开一律原样，临时收起看一眼内容的手感不变；超过一分钟就照
 *   「记住上次停在的数字/符号页」开关（[pageExpired]），关着的回字母页（#1233，他 12-22 选的）。大写锁定不看时间。
 * - 放回一次就用掉。收着时宿主重开了这个框，弹出后还有一次引擎准备，准备完会再复位键盘，所以这次弹出等准备完再放一次
 *   （[prepared]）。只认这次弹出的输入会话：之后宿主又重开输入框、用户自己切了页，都不会被旧状态盖回去。
 * - 只在内存里。
 *
 * [F] 是输入框身份，[S] 是键盘状态（KeyboardViewModel.HiddenKeyboard）；这里不碰安卓类，单测直接跑。
 */
internal class KeepStateOnHide<F : Any, S : Any>(private val clock: () -> Long = { 0L }) {
    private var field: F? = null
    private var hiddenAt = 0L

    /** 最近一次弹出时，离收起已经超过 [KEEP_PAGE_MS]：停的页要不要放回，看开关。 */
    var pageExpired = false
        private set
    private var state: S? = null

    /** 这次弹出已经记过了：收起过程里后面的回调不再记。 */
    private var recorded = false

    /** 弹出时放回过、还等这次弹出的引擎准备：准备完再放一次。 */
    private var waitingSession: Long? = null

    /** 收起键盘：记下这个框（null = 不归这里管，例如设置里的试打框）此刻键盘的样子。 */
    fun hide(field: F?, take: () -> S?) {
        if (recorded) return
        recorded = true
        clear()
        if (field == null) return
        val taken = take() ?: return
        this.field = field
        state = taken
        hiddenAt = clock()
    }

    /** 收着时宿主开始了一个输入框（onStartInput）：不是同一个框就丢掉。 */
    fun fieldStarted(field: F?) {
        if (field == null || field != this.field) clear()
    }

    /**
     * 键盘弹出（onStartInputView）：同一个框就交回记下的状态。[preparationPending] = 这次弹出后还有引擎准备要跑，
     * 那就留着等 [prepared]；否则这次就用掉。
     */
    fun shown(field: F?, session: Long, preparationPending: Boolean): S? {
        recorded = false
        val kept = state ?: return null
        if (field == null || field != this.field || waitingSession != null) {
            clear()
            return null
        }
        pageExpired = clock() - hiddenAt > KEEP_PAGE_MS
        if (preparationPending) waitingSession = session else clear()
        return kept
    }

    /** 这次弹出的引擎准备复位完键盘：同一个输入会话就再交回一次，然后用掉。 */
    fun prepared(session: Long): S? {
        if (waitingSession == null || waitingSession != session) return null
        val kept = state
        clear()
        return kept
    }

    private fun clear() {
        field = null
        state = null
        waitingSession = null
    }

    companion object {
        /** 收起后这么久以内再打开，算临时收起。 */
        const val KEEP_PAGE_MS = 60_000L
    }
}

/**
 * 收起时停的页拆成两层：底下那层（字母页 / 数字页 / 常用符号页）和上面有没有开着符号面板。
 * 工具页（剪贴板、表情……）收起时会关掉，记它关掉后回到的那层；从符号面板再打开的工具页关掉回文字键盘，记字母页。
 */
internal data class HiddenPage(val base: KeyboardPage, val symbol: Boolean)

internal fun KeyboardPage.hiddenPage(): HiddenPage = when (this) {
    is KeyboardPage.Main, is KeyboardPage.Panel -> HiddenPage(this, false)
    is KeyboardPage.Overlay -> when {
        route == OverlayRoute.Symbol -> HiddenPage(behind.underlyingPage(), true)
        returnToTextOnClose -> HiddenPage(KeyboardPage.Main(textMainType()), false)
        else -> HiddenPage(behind.underlyingPage(), false)
    }
}
