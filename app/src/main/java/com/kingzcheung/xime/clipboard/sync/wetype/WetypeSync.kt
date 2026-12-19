package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.kingzcheung.xime.clipboard.ClipboardManager as NoImeClipboardManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 微信输入法跨设备剪贴板同步（协议实现移植自 mkdir700/wx-ime-sdk）。
 *
 * 只做纯文本：≤256KiB 内联、更大的走 SDK 的 COS 文本通道；图片/其它类型跳过（推进游标）。
 * 轮询只在输入法键盘显示（亮屏）期间进行，3 秒一次；收起键盘即停。
 * 身份存在应用私有 SharedPreferences（wetype_sync），不进备份、不上传。
 */
object WetypeSync {
    private const val POLL_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _status = MutableStateFlow("未启用")
    val status: StateFlow<String> = _status

    @Volatile private var appContext: Context? = null
    @Volatile private var keyboardVisible = false
    @Volatile private var enabled = false
    private var pollJob: Job? = null
    private var client: WxClient? = null

    /** 服务启动/键盘弹出时调用：记下应用上下文并同步开关状态。 */
    fun attach(context: Context) {
        appContext = context.applicationContext
        enabled = WetypeCredentials.enabled(context)
    }

    fun setKeyboardVisible(context: Context, shown: Boolean) {
        attach(context)
        keyboardVisible = shown
        if (shown && enabled) startPolling() else if (!shown) stopPolling()
    }

    fun setEnabled(context: Context, on: Boolean) {
        WetypeCredentials.setEnabled(context, on)
        enabled = on
        if (on) {
            if (keyboardVisible) startPolling()
            _status.value = if (WetypeCredentials.identity(context) == null) "未生成身份" else "已启用"
        } else {
            stopPolling()
            _status.value = "未启用"
        }
    }

    /** 本机复制了一条文本（不是从别的设备收到的）：异步发到微信输入法的设备组。 */
    fun onLocalCopy(context: Context, text: String) {
        attach(context)
        if (!enabled || text.isBlank()) return
        scope.launch {
            try {
                mutex.withLock { sendLocked(context.applicationContext, text) }
            } catch (e: Exception) {
                _status.value = "发送失败：${e.message?.take(60)}"
            }
        }
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive && keyboardVisible && enabled) {
                val ctx = appContext ?: break
                try {
                    mutex.withLock { pollLocked(ctx) }
                } catch (e: Exception) {
                    client?.invalidateSession()
                    _status.value = "离线：${e.message?.take(60)}"
                }
                delay(POLL_MS)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun wxClient(context: Context): WxClient =
        client ?: WxClient(context.applicationContext).also { client = it }

    private fun pollLocked(context: Context) {
        val c = wxClient(context)
        val result = try {
            c.pollOnce()
        } catch (e: Exception) {
            c.invalidateSession()
            throw e
        }
        if (result != null) {
            val text = result.text
            if (text != null) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val current = cm.primaryClip?.let { clip ->
                    if (clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
                }
                if (current != text) {
                    // 收到的文本直接写系统剪贴板，用「来自其他设备」标签让剪贴板历史记下来源。
                    cm.setPrimaryClip(ClipData.newPlainText(NoImeClipboardManager.RECEIVED_CLIP_LABEL, text))
                }
                _status.value = "已连接（收到来自 ${result.sourceName.ifBlank { "其他设备" }} 的文字）"
            } else {
                _status.value = if (result.kind == "image") "已连接（收到图片，已跳过）"
                else "已连接（收到其它内容，已跳过）"
            }
        } else {
            val gid = WetypeCredentials.groupId(context)
            _status.value = if (gid > 0L) "已连接（组 $gid）" else "已连接"
        }
    }

    private fun sendLocked(context: Context, text: String) {
        val c = wxClient(context)
        try {
            c.sendText(text)
        } catch (e: Exception) {
            c.invalidateSession()
            throw e
        }
        _status.value = "已发送"
    }
}
