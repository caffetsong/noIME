package com.kingzcheung.xime.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/**
 * 应用里拿朗读的唯一入口：进程里一个 [Speaker]（[SpeechHub] + 系统朗读引擎）。
 * 剪贴板、翻译、回复、自动调用方都从这里拿，规矩在 [SpeechHub] 里统一定。
 *
 * 日志只记来源、字数、结果，不记原文。
 */
object AppSpeech {
    private const val TAG = "Speech"
    @Volatile private var speaker: Speaker? = null
    private val main = Handler(Looper.getMainLooper())

    fun get(context: Context): Speaker = speaker ?: synchronized(this) {
        speaker ?: SpeechHub(SystemTtsEngine(context.applicationContext)).also { hub ->
            val appContext = context.applicationContext
            hub.listen { event ->
                log(event)
                if (event.kind == SpeechEventKind.FAILED) tellUser(appContext, event)
            }
            speaker = hub
        }
    }

    /** 已经建过才给（退出输入法停朗读用：不为了「停」去连引擎）。 */
    fun peek(): Speaker? = speaker

    /**
     * 用户亲手点的朗读用这个：和 [Speaker.speak] 一样，另外被拒时弹一句为什么（密码不读、没有朗读引擎…）。
     * 自动调用方不要用这个，自己把结果告诉调用方。
     */
    fun speakForUser(context: Context, request: SpeechRequest): SpeechResult {
        val result = get(context).speak(request)
        if (result is SpeechResult.Refused) toast(context.applicationContext, result.reason.message)
        return result
    }

    /** 仅测试用：替换当前 [Speaker] 实例，测完传 null 还原。 */
    internal fun setForTest(override: Speaker?) {
        synchronized(this) { speaker = override }
    }

    private fun tellUser(context: Context, event: SpeechEvent) {
        if (!event.source.byUser) return
        toast(context, event.refusal?.message ?: "朗读出错了")
    }

    private fun toast(context: Context, text: String) {
        main.post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }

    private fun log(event: SpeechEvent) {
        Log.i(TAG, "${event.kind} ${event.source} ${event.chars} 字" + (event.refusal?.let { " $it" } ?: ""))
    }
}
