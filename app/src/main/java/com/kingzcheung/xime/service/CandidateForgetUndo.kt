package com.kingzcheung.xime.service

import android.os.Handler
import android.os.Looper
import com.kingzcheung.xime.rime.RimeEngine
import java.io.File

/**
 * 长按删除候选后的「撤销」（12-07，他的目的：删错了马上能找回来，不用再去设置里翻）。
 *
 * 删掉以后键盘顶上一行「已忘记…  撤销」，[UNDO_MILLIS] 后或下一次按键、选字时收起；收起后快照作废。
 * 没有可撤销的提示只留 [NOTICE_MILLIS]（12-21 群友：提示和撤销停太久，连着删几个怪词要一直等）。
 * 真正放回时引擎还要再核对一遍方案和编码没变（[RimeEngine.undoForget]），所以晚到的点击不会改错地方。
 */
internal class CandidateForgetUndo(private val service: XimeInputMethodService) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var pending: RimeEngine.ForgetSnapshot? = null
    private val expire = Runnable { dismiss() }

    /** 快照只留一份：下一次删除直接覆盖。 */
    val snapshotFile: File get() = File(service.cacheDir, "forget-undo/userdb.txt")

    /** 删掉成功、快照也留成了：显示这一行，并允许点「撤销」。 */
    fun offer(snapshot: RimeEngine.ForgetSnapshot, message: String) = onMain {
        main.removeCallbacks(expire)
        pending = snapshot
        canUndo.value = true
        service.uiState.value = service.uiState.value.copy(forgetUndoMessage = message)
        main.postDelayed(expire, UNDO_MILLIS)
    }

    /** 未改动词库或不可撤销的结果（如动态组句、基础词库无个人词频）：同样在候选区给出明确提示，不显示「撤销」按钮。 */
    fun notice(message: String) = onMain {
        main.removeCallbacks(expire)
        pending = null
        canUndo.value = false
        service.uiState.value = service.uiState.value.copy(forgetUndoMessage = message)
        main.postDelayed(expire, NOTICE_MILLIS)
    }

    /** 下一次按键、选字或到时间：收起，快照作废。没有在显示时什么都不做（每个键都会调）。 */
    fun dismiss() {
        if (pending == null && service.uiState.value.forgetUndoMessage == null) return
        pending = null
        onMain {
            main.removeCallbacks(expire)
            canUndo.value = false
            if (pending == null && service.uiState.value.forgetUndoMessage != null)
                service.uiState.value = service.uiState.value.copy(forgetUndoMessage = null)
        }
    }

    /** 点了「撤销」：拿走快照（只能用一次）并收起。 */
    fun take(): RimeEngine.ForgetSnapshot? = pending.also { dismiss() }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    companion object {
        /** 带「撤销」的一行留多久：12-07 定的 3 秒，12-21 群友嫌占时间，缩到 2 秒（按键、选字、滑走仍立刻收）。 */
        const val UNDO_MILLIS = 2000L
        /** 只有提示、没有「撤销」的一行留多久：没有要点的东西，读完就走。 */
        const val NOTICE_MILLIS = 1500L
        /** 当前提示条是否带可执行的「撤销」快照；默认 true 兼容独立渲染单测。 */
        val canUndo = androidx.compose.runtime.mutableStateOf(true)
    }
}
