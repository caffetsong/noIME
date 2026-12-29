package com.kingzcheung.xime.ui.keyboard

/**
 * 键上画出来的上、下角标怎么打出来（他 12-13：上下角标都画着，就是告诉人两个都能输；开了滑行以后遇到过只能输上角标）。
 *
 * 规矩：画出来的角标一定打得到；打不到的不画。一个键盘只有一种滑动（[KeySlides]）：
 * - 这个键盘选了「角标」：上下滑各出各的（「长按输入」时上角标改成长按立刻出，下角标照旧下滑）。
 * - 选了别的（滑行、笔画、手写、光标、关）：上下滑都让给那个功能，两个角标一起放进长按弹出的那一排，往哪格挪松手出哪个。
 *   键本来就有长按气泡（九键滑行的「大写 数字 小写」、外语变音字母）时角标排在后面，默认项不变。
 * - 九键拂动：四个方向都是字母，长按原来只出上角标（数字），下角标画着却打不出来 → 长按弹出上下两个，默认上角标。
 *
 * 以前出错的组合（读 28f528114 代码确认）：九键拂动 + 下角标（长按只出数字）；九键滑行把下角标藏掉；外语键盘开滑行时
 * 带变音气泡的键上角标画着打不出；角标设成动作（撤销、复制）时开了滑行进不了长按那一排。
 */
internal enum class CornerRoute { SWIPE, LONG_PRESS, MENU, HIDDEN }

/** 这个键的上下滑归谁（由当前键盘的 [KeySlide] 和键的种类定）。 */
internal enum class KeySlideOwner {
    /** 角标：上下滑出角标。 */
    CORNER,
    /** 九键拂动：上下左右都是字母。 */
    FLICK,
    /** 滑行、笔画、手写、光标、关：上下滑都不是角标。 */
    OTHER,
}

internal data class KeyCornerRoutes(val up: CornerRoute, val down: CornerRoute) {
    val drawnUp: Boolean get() = up != CornerRoute.HIDDEN
    val drawnDown: Boolean get() = down != CornerRoute.HIDDEN
    /** 长按弹出的那一排里要放哪几个角标。 */
    val inMenu: Boolean get() = up == CornerRoute.MENU || down == CornerRoute.MENU
}

/**
 * [upPresent]/[downPresent]：这一角有东西（符号或用户设的动作）且有处理；[enabled]：「上下滑输入符号」开着或这一角是用户设的动作；
 * [longPressInput]：角标输入方式选了「长按输入」。
 */
internal fun keyCornerRoutes(
    owner: KeySlideOwner,
    upPresent: Boolean,
    downPresent: Boolean,
    upEnabled: Boolean = true,
    downEnabled: Boolean = true,
    longPressInput: Boolean = false,
): KeyCornerRoutes {
    val up = upPresent && upEnabled
    val down = downPresent && downEnabled
    return when (owner) {
        KeySlideOwner.CORNER -> KeyCornerRoutes(
            up = if (!up) CornerRoute.HIDDEN else if (longPressInput) CornerRoute.LONG_PRESS else CornerRoute.SWIPE,
            down = if (!down) CornerRoute.HIDDEN else CornerRoute.SWIPE,
        )
        // 只有一个角标时长按立刻出它（和「长按输入」一样），有两个时弹一排；都算 MENU（KeyButton 按个数定弹不弹）。
        KeySlideOwner.FLICK, KeySlideOwner.OTHER -> KeyCornerRoutes(
            up = if (up) CornerRoute.MENU else CornerRoute.HIDDEN,
            down = if (down) CornerRoute.MENU else CornerRoute.HIDDEN,
        )
    }
}

/** 键盘上选的那一种滑动，落到一个打字键上是谁在管上下滑。[t9Key]：九键 2–9 这种带字母的数字键。 */
internal fun keySlideOwner(slide: KeySlide, t9Key: Boolean): KeySlideOwner = when (slide) {
    KeySlide.CORNER -> KeySlideOwner.CORNER
    // 合并键「滑出键上的字」只占左右，上下还是角标；九键的是四向拂动。
    KeySlide.KEY_LETTERS -> if (t9Key) KeySlideOwner.FLICK else KeySlideOwner.CORNER
    KeySlide.GLIDE, KeySlide.STROKE, KeySlide.HANDWRITING, KeySlide.CURSOR, KeySlide.OFF -> KeySlideOwner.OTHER
}
