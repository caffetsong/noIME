package com.kingzcheung.xime.viewmodel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ShiftMode {
    OFF, SINGLE, CAPS, HELD;

    val isShifted: Boolean get() = this != OFF

    /** 快速连按时键面可能尚未重组，提交字母以当前状态为准；动作名不参与转换。 */
    fun applyToKey(key: String): String =
        if (key.length == 1 && (key[0] in 'a'..'z' || key[0] in 'A'..'Z')) {
            if (isShifted) key.uppercase() else key.lowercase()
        } else key
}

/** 图标、键帽与输入共用一个状态，避免大小写开关和锁定状态脱节。 */
internal class KeyboardShiftState {
    private val _mode = MutableStateFlow(ShiftMode.OFF)
    val mode = _mode.asStateFlow()

    /** 句首自动大写当前在键帽与 Shift 图标上的显示状态（不改变手动 [mode]，避免影响空格移光标选区、英文单词 _cyime_autocap 等）。 */
    private val _autoCaps = MutableStateFlow(false)
    val autoCaps = _autoCaps.asStateFlow()

    /** 用户在当前句首位置主动点 Shift 取消了本次自动大写；移光标、换框或打完字后清除。 */
    @Volatile private var autoCapsSuppressed = false
    val isAutoCapsSuppressed: Boolean get() = autoCapsSuppressed

    private var beforeHold = ShiftMode.OFF
    private var usedWhileHeld = false

    fun setAutoCaps(active: Boolean) {
        if (!active) {
            _autoCaps.value = false
            autoCapsSuppressed = false
        } else {
            _autoCaps.value = !autoCapsSuppressed
        }
    }

    fun clearAutoCapsSuppression() {
        autoCapsSuppressed = false
    }

    fun beginHold() {
        if (_mode.value == ShiftMode.HELD) return
        beforeHold = _mode.value
        usedWhileHeld = false
        _mode.value = ShiftMode.HELD
    }

    /** Returns whether another key used the held modifier; the button then suppresses its tap. */
    fun endHold(): Boolean {
        val used = usedWhileHeld
        if (_mode.value == ShiftMode.HELD) {
            _mode.value = if (used && beforeHold == ShiftMode.SINGLE) ShiftMode.OFF else beforeHold
        }
        usedWhileHeld = false
        return used
    }

    fun singleTap() {
        if (_mode.value == ShiftMode.OFF && _autoCaps.value) {
            // 句首自动大写亮着时点一下 Shift：取消本次自动大写，键面回到小写。
            _autoCaps.value = false
            autoCapsSuppressed = true
            return
        }
        if (_mode.value == ShiftMode.OFF) {
            autoCapsSuppressed = false
            _mode.value = ShiftMode.SINGLE
        } else {
            _mode.value = ShiftMode.OFF
            _autoCaps.value = false
            autoCapsSuppressed = true
        }
    }

    fun doubleTap() {
        if (_mode.value == ShiftMode.CAPS) {
            _mode.value = ShiftMode.OFF
            _autoCaps.value = false
            autoCapsSuppressed = true
        } else {
            autoCapsSuppressed = false
            _autoCaps.value = false
            _mode.value = ShiftMode.CAPS
        }
    }

    fun setShifted(shifted: Boolean) {
        if (!shifted) reset()
        else if (_mode.value == ShiftMode.OFF) {
            autoCapsSuppressed = false
            _mode.value = ShiftMode.SINGLE
        }
    }

    /** 放回大写锁定（收起再弹出，KeepStateOnHide）。手指还按着 Shift 时松手后回到锁定。 */
    fun lockCaps() {
        autoCapsSuppressed = false
        _autoCaps.value = false
        if (_mode.value == ShiftMode.HELD) beforeHold = ShiftMode.CAPS else _mode.value = ShiftMode.CAPS
    }

    fun onCharacterTyped() {
        _autoCaps.value = false
        autoCapsSuppressed = false
        if (_mode.value == ShiftMode.HELD) usedWhileHeld = true
        else if (_mode.value == ShiftMode.SINGLE) reset()
    }

    /**
     * 清掉单次大写和大写锁定。手指还按着 Shift 时保持按住（引擎部署完、换输入框、切中英都会重置键盘，
     * 不能替用户松开 Shift，用户 10-25：CyLM 的 M 变小写），松手后回到小写。
     */
    fun reset() {
        beforeHold = ShiftMode.OFF
        autoCapsSuppressed = false
        if (_mode.value == ShiftMode.HELD) return
        usedWhileHeld = false
        _mode.value = ShiftMode.OFF
    }
}

/** 键盘显示用的有效 Shift 状态：手动为 OFF 且处于句首自动大写时，按 SINGLE 渲染键帽与 Shift 图标。 */
internal fun visualShiftMode(shiftMode: ShiftMode, autoCaps: Boolean): ShiftMode =
    if (shiftMode == ShiftMode.OFF && autoCaps) ShiftMode.SINGLE else shiftMode
