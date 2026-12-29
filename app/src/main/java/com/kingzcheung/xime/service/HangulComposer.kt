package com.kingzcheung.xime.service

/**
 * 韩语两벌식组字：按下的字母（兼容字母 ㄱ ㅏ…）拼成音节（가 각 갃），换音节时把上一个音节交出去。
 * 只记当前这个音节按过的字母，退格一次去掉一个字母（각 → 가 → ㄱ → 空）。
 * 元音跟在收音后面时收音移到下一个音节（갑 + ㅏ → 가바，닭 + ㅏ → 달가）。
 */
internal class HangulComposer {
    private val keys = mutableListOf<Char>()

    /** 正在拼的音节；没在拼时为空。 */
    @Volatile var composing: String = ""
        private set

    val isActive: Boolean get() = composing.isNotEmpty()

    /** 打一个字母，返回因此拼完、该交出去的文字（可能为空）。 */
    fun input(jamo: Char): String {
        require(isJamo(jamo)) { "not a hangul letter: $jamo" }
        val joined = compose(keys + jamo)
        if (joined != null) {
            keys += jamo
            composing = joined
            return ""
        }
        // 元音接在收音后：最后一个辅音带走去做下一个音节的声母。
        if (jamo in VOWELS && keys.size >= 3 && keys.last() in CONSONANTS) {
            val moved = keys.last()
            val done = compose(keys.dropLast(1)).orEmpty()
            keys.clear()
            keys += moved
            keys += jamo
            composing = compose(keys).orEmpty()
            return done
        }
        val done = composing
        keys.clear()
        keys += jamo
        composing = jamo.toString()
        return done
    }

    /** 去掉最后打的一个字母；没在拼时返回 false（交给普通退格）。 */
    fun backspace(): Boolean {
        if (keys.isEmpty()) return false
        keys.removeAt(keys.lastIndex)
        composing = compose(keys).orEmpty()
        return true
    }

    fun reset() {
        keys.clear()
        composing = ""
    }

    companion object {
        private const val INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
        private const val MEDIALS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
        /** 下标 0 是没有收音。 */
        private const val FINALS = "\u0000ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"
        private const val CONSONANTS = INITIALS
        /** 键盘上能单独打的元音（复合元音由两个拼成）。 */
        private const val VOWELS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅛㅜㅠㅡㅣ"
        private val COMPOUND_VOWELS = mapOf(
            "ㅗㅏ" to 'ㅘ', "ㅗㅐ" to 'ㅙ', "ㅗㅣ" to 'ㅚ', "ㅜㅓ" to 'ㅝ', "ㅜㅔ" to 'ㅞ', "ㅜㅣ" to 'ㅟ', "ㅡㅣ" to 'ㅢ')
        private val COMPOUND_FINALS = mapOf(
            "ㄱㅅ" to 'ㄳ', "ㄴㅈ" to 'ㄵ', "ㄴㅎ" to 'ㄶ', "ㄹㄱ" to 'ㄺ', "ㄹㅁ" to 'ㄻ', "ㄹㅂ" to 'ㄼ',
            "ㄹㅅ" to 'ㄽ', "ㄹㅌ" to 'ㄾ', "ㄹㅍ" to 'ㄿ', "ㄹㅎ" to 'ㅀ', "ㅂㅅ" to 'ㅄ')
        /** Shift 打出的双辅音和 ㅒ ㅖ。 */
        val SHIFTED = mapOf('ㅂ' to 'ㅃ', 'ㅈ' to 'ㅉ', 'ㄷ' to 'ㄸ', 'ㄱ' to 'ㄲ', 'ㅅ' to 'ㅆ', 'ㅐ' to 'ㅒ', 'ㅔ' to 'ㅖ')

        fun isJamo(char: Char): Boolean = char in CONSONANTS || char in VOWELS

        /** 这些字母正好拼成一个音节（或单独一个字母、一个复合元音）时返回它，否则 null。 */
        private fun compose(keys: List<Char>): String? {
            if (keys.isEmpty()) return null
            // 先读元音：一个或两个拼成的复合元音。
            fun vowel(at: Int): Pair<Char, Int>? {
                val first = keys.getOrNull(at)?.takeIf { it in VOWELS } ?: return null
                val second = keys.getOrNull(at + 1)
                COMPOUND_VOWELS["$first$second"]?.let { return it to 2 }
                return first to 1
            }
            if (keys[0] in VOWELS) {
                val (medial, used) = vowel(0) ?: return null
                return if (used == keys.size) medial.toString() else null
            }
            val initial = keys[0]
            if (keys.size == 1) return initial.toString()
            val (medial, used) = vowel(1) ?: return null
            val rest = keys.drop(1 + used)
            val final = when (rest.size) {
                0 -> '\u0000'
                1 -> rest[0].takeIf { it != '\u0000' && FINALS.indexOf(it) > 0 } ?: return null
                2 -> COMPOUND_FINALS["${rest[0]}${rest[1]}"] ?: return null
                else -> return null
            }
            val code = 0xAC00 + (INITIALS.indexOf(initial) * 21 + MEDIALS.indexOf(medial)) * 28 + FINALS.indexOf(final)
            return code.toChar().toString()
        }
    }
}

/** 单次韩文字母输入的结算结果：[continued] 为 true 表示接在上一音节上，false 表示已从头另起新词。 */
internal data class HangulEditorStep(
    val done: String,
    val composing: String,
    val continued: Boolean,
)

/**
 * 韩语两벌식编辑器会话（#1062）：
 * 普通宿主输入框使用标准 Android `InputConnection.setComposingText` 组合当前音节，
 * 避免每键都在主线程同步调用 `getSelectedText` / `getTextBeforeCursor` / `deleteSurroundingText`
 * 阻塞触摸事件，也避免富文本/异步编辑器回读滞后导致 `ㅇㅏㄴ` 拼不成 `안`。
 * 内部 EditText、终端或拒绝 `setComposingText` 的输入框自动回退到光标前替换/直接上屏。
 */
internal class HangulEditorSession {
    private val composer = HangulComposer()

    /** 当前音节是否由宿主 InputConnection 的组合区（setComposingText）承载。 */
    @Volatile var inComposingSpan: Boolean = false
        private set
    private var spanReportedByHost: Boolean = false

    val composing: String get() = composer.composing
    val isActive: Boolean get() = composer.isActive || inComposingSpan

    /** 输入一个韩文字母（主线程调用）；返回 null 表示宿主拒绝上屏。 */
    fun input(
        jamo: Char,
        ic: android.view.inputmethod.InputConnection?,
        useComposingSpan: Boolean,
        replaceBeforeCursor: (expected: String, replacement: String) -> Boolean,
        commitFallback: (text: String) -> Boolean,
    ): HangulEditorStep? {
        val previous = composer.composing
        val done = composer.input(jamo)
        val current = composer.composing

        if (useComposingSpan && ic != null) {
            if (done.isEmpty()) {
                if (previous.isEmpty() || inComposingSpan) {
                    val accepted = runCatching { ic.setComposingText(current, 1) }.getOrDefault(false)
                    if (accepted) {
                        if (previous.isEmpty()) spanReportedByHost = false
                        inComposingSpan = true
                        return HangulEditorStep(done = "", composing = current, continued = previous.isNotEmpty())
                    }
                }
            } else if (inComposingSpan) {
                val ok = runCatching {
                    ic.beginBatchEdit()
                    try {
                        if (!ic.commitText(done, 1)) false
                        else if (ic.setComposingText(current, 1)) {
                            inComposingSpan = true
                            spanReportedByHost = false
                            true
                        } else {
                            inComposingSpan = false
                            spanReportedByHost = false
                            ic.commitText(current, 1)
                        }
                    } finally {
                        ic.endBatchEdit()
                    }
                }.getOrDefault(false)
                if (ok) return HangulEditorStep(done = done, composing = current, continued = true)
            }
        }

        if (inComposingSpan) {
            runCatching { ic?.finishComposingText() }
            inComposingSpan = false
            spanReportedByHost = false
        }
        if (previous.isNotEmpty() && replaceBeforeCursor(previous, done + current)) {
            return HangulEditorStep(done = done, composing = current, continued = true)
        }
        composer.reset()
        composer.input(jamo)
        val fresh = composer.composing
        if (!commitFallback(fresh)) {
            composer.reset()
            return null
        }
        return HangulEditorStep(done = "", composing = fresh, continued = false)
    }

    /** 退格拆掉当前音节最后一个字母（안→아→ㅇ→空）；返回 (退格前音节, 退格后音节)，未处理时返回 null。 */
    fun backspace(
        ic: android.view.inputmethod.InputConnection?,
        useComposingSpan: Boolean,
        replaceBeforeCursor: (expected: String, replacement: String) -> Boolean,
    ): Pair<String, String>? {
        val previous = composer.composing
        if (previous.isEmpty()) {
            inComposingSpan = false
            spanReportedByHost = false
            return null
        }
        composer.backspace()
        val remaining = composer.composing
        if (inComposingSpan && useComposingSpan && ic != null) {
            val ok = runCatching {
                if (remaining.isNotEmpty()) ic.setComposingText(remaining, 1)
                else ic.commitText("", 1)
            }.getOrDefault(false)
            if (ok) {
                if (remaining.isEmpty()) {
                    inComposingSpan = false
                    spanReportedByHost = false
                }
                return previous to remaining
            }
            composer.reset()
            inComposingSpan = false
            spanReportedByHost = false
            return null
        }
        if (!replaceBeforeCursor(previous, remaining)) {
            composer.reset()
            inComposingSpan = false
            spanReportedByHost = false
            return null
        }
        return previous to remaining
    }

    /** 结束当前韩语音节组合；[finishSpan] 为 true 时定格宿主组合区。 */
    fun finish(ic: android.view.inputmethod.InputConnection?, finishSpan: Boolean = true) {
        val hadSpan = inComposingSpan
        composer.reset()
        inComposingSpan = false
        spanReportedByHost = false
        if (hadSpan && finishSpan) {
            runCatching { ic?.finishComposingText() }
        }
    }

    /** 同框重启且排队按键保留时，框架已将旧组合区定格为正文；仅摘掉组合区标记。 */
    fun onSameFieldRestarted() {
        inComposingSpan = false
        spanReportedByHost = false
    }

    /** 宿主选区更新：用户点出组合区、拉出选区、或宿主定格/清空组合区后同步重置，避免下一键错拼。 */
    fun onSelectionChanged(
        ic: android.view.inputmethod.InputConnection?,
        selStart: Int,
        selEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        if (!inComposingSpan) return
        if (selStart >= 0 && selEnd >= 0 && selStart != selEnd) {
            finish(ic, finishSpan = true)
            return
        }
        if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
            spanReportedByHost = true
            if (inlineCaretOutsideSpan(selStart, selEnd, candidatesStart, candidatesEnd)) {
                finish(ic, finishSpan = true)
            }
        } else if (spanReportedByHost) {
            finish(ic, finishSpan = false)
        }
    }
}
