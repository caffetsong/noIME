package com.kingzcheung.xime.keyboard

/** 收起键盘时可以记住的页：数字键盘、常用符号面板、符号面板。字母页不用记（默认就是它）。 */
enum class RememberedPage { NUMBER, COMMON_SYMBOL, SYMBOL }

/**
 * 这一页收起后要记成什么。工具页（剪贴板、表情……）开着时看它背后那层，因为关掉它回到的是背后那层；
 * 从符号面板再打开的工具页关掉回文字键盘（returnToTextOnClose），记字母页。
 */
internal fun KeyboardPage.rememberedPage(): RememberedPage? = when (this) {
    is KeyboardPage.Main -> null
    is KeyboardPage.Panel -> when (type) {
        PanelType.NUMBER -> RememberedPage.NUMBER
        PanelType.COMMON_SYMBOL -> RememberedPage.COMMON_SYMBOL
    }
    is KeyboardPage.Overlay -> when {
        route == OverlayRoute.Symbol -> RememberedPage.SYMBOL
        returnToTextOnClose -> null
        else -> behind.rememberedPage()
    }
}

/**
 * 「记住上次停在的数字/符号页」（群友 12-13：关键盘时在数字键，下次打开也在数字键）。目的：少切一次键盘，行为可以预期。
 *
 * 规矩：
 * - 按应用分开记：在微信停在数字页，回到微信还是数字页；换到别的应用是那个应用自己上次的页（没用过就是字母页）。
 *   一个应用里打数字（记账、填单）不该把另一个应用的聊天也带成数字页。
 * - 只记人自己停的页：数字框、电话框、日期框（输入框要数字键盘）、网址/邮箱框（输入框要英文）、密码框都不记，
 *   也不往这些框里放记住的页，照输入框的要求显示。
 * - 收起那一下记一次（[leave]），弹出（[shown]）以后才再记：收起按钮先关工具页、再收键盘，后面那几步把页面打回字母页，
 *   不能把记住的那页冲掉。
 * - 只在内存里：不写文件（不留应用名单），输入法进程重启后都从字母页开始。
 */
internal class KeyboardPageMemory(private val capacity: Int = 32) {
    private val pages = object : LinkedHashMap<String, RememberedPage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RememberedPage>?): Boolean = size > capacity
    }

    /** 当前输入框属于哪个应用；这个框不归记忆管（密码、数字框、网址框、设置里的试打框）时为 null。 */
    private var app: String? = null

    /** 这次弹出已经记过了：收起过程里后面的回调不再记。 */
    private var recorded = false

    /** 进了一个新输入框（onStartInput）。 */
    fun enterField(packageName: String?, eligible: Boolean) {
        app = if (eligible) packageName.orEmpty() else null
        recorded = false
    }

    /** 键盘弹出（onStartInputView）：这次收起时再记。 */
    fun shown() {
        recorded = false
    }

    /** 收起键盘、离开输入框：记下这时停在哪页；停在字母页就忘掉这个应用记过的页。 */
    fun leave(page: KeyboardPage, enabled: Boolean) {
        if (recorded) return
        recorded = true
        val key = app ?: return
        if (!enabled) return
        val remembered = page.rememberedPage()
        if (remembered == null) pages.remove(key) else pages[key] = remembered
    }

    /** 当前输入框该回到哪页；没记过、关着、这个框不归记忆管时为 null（照常字母页或输入框要的页）。 */
    fun recall(enabled: Boolean): RememberedPage? = if (!enabled) null else app?.let { pages[it] }
}
