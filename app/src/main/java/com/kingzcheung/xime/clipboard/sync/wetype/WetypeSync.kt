package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.kingzcheung.xime.clipboard.ClipboardManager as NoImeClipboardManager
import com.wetype.xclip.Messages
import com.wetype.xclip.Transport
import com.wetype.xclip.XClipClient
import com.wetype.xclip.transport.WetapTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 微信输入法跨设备剪贴板（自研客户端）。
 *
 * 只做纯文本：发 `4814/36`、轮询 `4814/34`；图片消息不处理（类型 2/6 直接跳过）。
 * 轮询只在输入法键盘显示（亮屏）期间进行，3 秒一次；收起键盘即停止。
 * 凭证（uin / 会话密钥 / dev_blob）是用户自己导入的，不走备份，也不写进 APK。
 *
 * 协议与认证细节见 wetype 仓库的 docs_xclip.md：签名 / 加密 / 头 / 自举握手都在
 * [WetapHandshake] 与 Java SDK（com.wetype.xclip）里。
 */
object WetypeSync {
    private const val TAG = "WetypeSync"
    private const val POLL_MS = 3_000L
    private const val TIMEOUT_MS = 8_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _status = MutableStateFlow("未启用")
    val status: StateFlow<String> = _status

    @Volatile private var appContext: Context? = null
    @Volatile private var keyboardVisible = false
    @Volatile private var enabled = false
    private var pollJob: Job? = null

    /** 服务启动/键盘弹出时调用：记下应用上下文并同步开关状态。 */
    fun attach(context: Context) {
        appContext = context.applicationContext
        enabled = WetypeCredentials.enabled(context)
    }

    fun setKeyboardVisible(context: Context, shown: Boolean) {
        attach(context)
        keyboardVisible = shown
        if (shown) startPolling() else stopPolling()
    }

    fun setEnabled(context: Context, on: Boolean) {
        WetypeCredentials.setEnabled(context, on)
        enabled = on
        if (on) {
            if (keyboardVisible) startPolling()
            _status.value = if (WetypeCredentials.load(context) == null) "未导入凭证" else "已启用"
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
                mutex.withLock { sendLocked(context, text) }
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
                    mutex.withLock { fetchLocked(ctx) }
                } catch (e: Exception) {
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

    private fun newClient(cred: WetypeCredentials.Credential): XClipClient {
        val transport = WetapTransport(cred.uin, cred.key, cred.suffix, cred.devBlob)
        return XClipClient(transport, cred.uin, cred.groupId).also { it.setTimeoutMs(TIMEOUT_MS) }
    }

    /** 会话密钥被轮换（HTTP 400 decrypt error）：用 secp128r1 自举握手拿新 key。 */
    private fun renewSession(context: Context, cred: WetypeCredentials.Credential) {
        val session = WetapHandshake.handshake(cred.uin, cred.oldServerPub)
        WetypeCredentials.saveSession(context, cred.uin, session.key, session.serverPub, cred.groupId)
        _status.value = "已握手（新会话）"
    }

    private fun isKeyError(e: Throwable): Boolean {
        val m = e.message.orEmpty()
        return m.contains("decrypt", ignoreCase = true) || m.contains("会话密钥", ignoreCase = true)
    }

    fun isKeyErrorForUi(e: Throwable): Boolean = isKeyError(e)

    private fun fetchLocked(context: Context) {
        var cred = WetypeCredentials.load(context)
        if (cred == null) {
            _status.value = "未导入凭证"
            return
        }
        try {
            fetchOnce(context, cred)
        } catch (e: Transport.TransportException) {
            if (!isKeyError(e)) throw e
            renewSession(context, cred)
            cred = WetypeCredentials.load(context) ?: return
            fetchOnce(context, cred)
        }
    }

    private fun fetchOnce(context: Context, cred: WetypeCredentials.Credential) {
        val group = newClient(cred).refreshGroup()
        val msg = group.clipboard
        if (msg == null) {
            _status.value = "已连接（组 ${cred.groupId}）"
            return
        }
        val version = msg.version
        val text = msg.textOf()
        // 只处理纯文本；图片/大文本（type 2/6）跳过。
        val isPlainText = msg.type == Messages.TYPE_TEXT_ORI && text.isNotBlank()
        if (version > cred.lastVersion) {
            if (isPlainText) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val current = cm.primaryClip?.let { c ->
                    if (c.itemCount > 0) c.getItemAt(0).text?.toString() else null
                }
                if (current != text) {
                    // 与 Windows/WebDAV 同步一致：收到的文本直接写系统剪贴板，
                    // 用「来自其他设备」标签让剪贴板历史以 fromDevice 记下它。
                    cm.setPrimaryClip(ClipData.newPlainText(NoImeClipboardManager.RECEIVED_CLIP_LABEL, text))
                }
                WetypeCredentials.markSeen(context, version, text)
            } else {
                // 图片/空文本：只推进版本，免得下次再处理。
                WetypeCredentials.markSeen(context, version, cred.lastText)
            }
        }
        _status.value = "已连接（组 ${cred.groupId}）"
    }

    private fun sendLocked(context: Context, text: String) {
        var cred = WetypeCredentials.load(context)
        if (cred == null) {
            _status.value = "未导入凭证"
            return
        }
        try {
            sendOnce(context, cred, text)
        } catch (e: Transport.TransportException) {
            if (!isKeyError(e)) throw e
            renewSession(context, cred)
            cred = WetypeCredentials.load(context) ?: return
            sendOnce(context, cred, text)
        }
    }

    private fun sendOnce(context: Context, cred: WetypeCredentials.Credential, text: String) {
        val version = newClient(cred).sendText(text)
        // 自己发出去的内容也会成为组内最新一条；记下版本，避免轮询再把它当新消息写回来。
        WetypeCredentials.markSeen(context, version, text)
        _status.value = "已发送"
    }
}
