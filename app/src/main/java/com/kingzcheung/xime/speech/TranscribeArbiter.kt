package com.kingzcheung.xime.speech

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * `:asr` 进程内的优先级仲裁器：键盘语音输入与实时字幕拥有最高优先级。
 * 当键盘麦克风或实时字幕启动时，后台「录音转文字」的 Qwen3-ASR 深度精修在当前分块结束后立即让路并卸载权重，
 * 待键盘空闲后再自动续跑，杜绝多模型并发争抢内存与算力。
 */
internal object TranscribeArbiter {
    private val _keyboardBusy = MutableStateFlow(false)
    val keyboardBusy: StateFlow<Boolean> = _keyboardBusy

    fun setKeyboardBusy(busy: Boolean) {
        _keyboardBusy.value = busy
    }

    suspend fun awaitKeyboardIdle(onPaused: (() -> Unit)? = null) {
        if (!_keyboardBusy.value) return
        onPaused?.invoke()
        while (_keyboardBusy.value) {
            delay(350)
        }
    }
}
