package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.kingzcheung.xime.clipboard.ClipboardImage
import com.kingzcheung.xime.clipboard.ClipboardImages
import com.kingzcheung.xime.clipboard.ClipboardManager as NoImeClipboardManager
import java.io.File
import java.util.UUID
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
 * 文本：≤256KiB 内联、更大的走 SDK 的 COS 文本通道。
 * 图片：≤16MiB，AES-128-CTR 加密后走 COS（type=6），收到后存进剪贴板图片历史并放到系统剪贴板。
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
    @Volatile private var lastSentImageKey: String? = null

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

    /** 本机复制了一张图片（不是从别的设备收到的）：异步发到微信输入法的设备组。 */
    fun onLocalImageCopy(context: Context, uri: Uri, mimeType: String, timestamp: Long) {
        attach(context)
        if (!enabled) return
        val key = "$timestamp|${uri}"
        if (key == lastSentImageKey) return
        lastSentImageKey = key
        scope.launch {
            try {
                val bytes = prepareImageBytes(context.applicationContext, uri, mimeType, timestamp)
                mutex.withLock { sendImageLocked(context.applicationContext, bytes) }
            } catch (e: Exception) {
                _status.value = "图片发送失败：${e.message?.take(60)}"
            }
        }
    }

    /** 把系统剪贴板里的图片落到应用自己的剪贴板图片目录（与本地复制同一条路），再读出来。 */
    private suspend fun prepareImageBytes(context: Context, uri: Uri, mimeType: String, timestamp: Long): ByteArray {
        val images = ClipboardImages.getInstance(context)
        val prepared = images.prepare(ClipboardImage(uri.toString(), mimeType, timestamp))
        val name = Uri.parse(prepared.uri).lastPathSegment ?: throw IllegalStateException("图片文件名无效")
        val file = File(File(context.filesDir, "clipboard_images"), name)
        val bytes = file.readBytes()
        if (bytes.isEmpty() || bytes.size > (16 shl 20)) throw IllegalStateException("图片需在 1B~16MiB 之间")
        return bytes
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
            if (text == null && result.kind == "image" && result.image != null) {
                deliverReceivedImage(context, result.image, result.imageMime ?: "image/png", result.sourceName)
                return
            }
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

    private fun sendImageLocked(context: Context, bytes: ByteArray) {
        val c = wxClient(context)
        try {
            c.sendImage(bytes)
        } catch (e: Exception) {
            c.invalidateSession()
            throw e
        }
        _status.value = "已发送图片"
    }

    /** 收到的图片：写进剪贴板图片目录 → 交给 ClipboardImages 记历史/预览 → 放到系统剪贴板（内部标签，不再回传）。 */
    private fun deliverReceivedImage(context: Context, bytes: ByteArray, mime: String, sourceName: String) {
        val dir = File(context.filesDir, "clipboard_images").apply { mkdirs() }
        val ext = when (mime) {
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            else -> "png"
        }
        val file = File(dir, "${UUID.randomUUID()}.$ext")
        file.outputStream().use { it.write(bytes) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val now = System.currentTimeMillis()
        ClipboardImages.getInstance(context).capture(uri, now, mime)
        runCatching {
            NoImeClipboardManager.getInstance(context)
                .copyImageUriToSystemClipboard(ClipboardImage(uri.toString(), mime, now))
        }
        _status.value = "已连接（收到来自 ${sourceName.ifBlank { "其他设备" }} 的图片）"
    }
}
