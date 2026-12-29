package com.kingzcheung.xime.clipboard.sync

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.plugin.SecureValueCipher
import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import com.kingzcheung.xime.webdav.WebDav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * 跨网络同步（经用户自己的网盘），和「手机与电脑互联」一起开着时才跑：
 * 本机复制的上传；打开键盘时拉一次，键盘开着时每 [INTERVAL_MS] 再拉一次（不在后台常驻轮询）。
 * 收到的按 [ClipboardClock] 的序号规则写进剪贴板（和局域网同一套，同一条两条路都到只写一次），不再上传。
 * 网盘账号用「WebDAV 同步与备份」那一处（[WebDav.config]，只填一次，密码在那边用 Keystore 加密）；
 * 组密钥用 Android Keystore 加密保存（[SecureValueCipher]）。都不写日志。
 */
object ClipboardRelayChannel {
    /** 键盘开着时多久拉一次。坚果云免费账号约 30 分钟 600 次请求，电脑 10 秒一次后给手机留足余量。 */
    const val INTERVAL_MS = 30_000L
    /** 键盘反复弹出收起（切聊天框）时，离上次拉取不到这么久不再拉。 */
    private const val SHOW_THROTTLE_MS = 10_000L
    private const val BACKOFF_MS = 60_000L
    const val DEFAULT_URL = "https://dav.jianguoyun.com/dav/"
    private const val TAG = "ClipboardRelay"

    private lateinit var prefs: SharedPreferences
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private var clipboard: ClipboardManager? = null
    private var sync: RelaySync? = null
    private var loop: Job? = null
    private var visible = false
    private var lastPollAt = Long.MIN_VALUE
    private var retryAt = Long.MIN_VALUE

    private val _status = MutableStateFlow("未开启")
    val status = _status.asStateFlow()
    private val _failed = MutableStateFlow(false)
    val failed = _failed.asStateFlow()
    private val _configured = MutableStateFlow(false)
    val configured = _configured.asStateFlow()
    private val _enabled = MutableStateFlow(false)
    val enabled = _enabled.asStateFlow()
    /** 「扫码连接」扫到的同步码，交给设置页填进表单。 */
    val scannedCode = MutableStateFlow<String?>(null)

    fun initialize(context: Context) {
        if (::prefs.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("clipboard_relay", Context.MODE_PRIVATE)
        _configured.value = isConfigured()
        _enabled.value = prefs.getBoolean(KEY_ENABLED, false) && _configured.value
        if (_enabled.value) _status.value = "已开启，等打开键盘时连接网盘"
    }

    private fun isConfigured() = WebDav.isConfigured(appContext) &&
        prefs.getString(KEY_GROUP, "").orEmpty().isNotEmpty() && prefs.getString(KEY_KEY, "").orEmpty().isNotEmpty()

    /** 网盘地址：和备份共用「WebDAV 同步与备份」里填的那一个。 */
    val url: String get() = if (::appContext.isInitialized) WebDav.config(appContext).url else ""

    /** 别的设备加入这个同步组用的同步码。它就是钥匙，只在用户点「显示同步码」时给。 */
    fun code(): String? {
        if (!::prefs.isInitialized || !isConfigured()) return null
        val key = openKey() ?: return null
        return RelayCode(prefs.getString(KEY_GROUP, "").orEmpty(), key, url).toString()
    }

    private fun openKey(): ByteArray? = prefs.getString(KEY_KEY, null)?.let(SecureValueCipher::decrypt)
        ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }?.takeIf { it.size == RelayEnvelope.KEY_SIZE }

    private fun createSync(): RelaySync? {
        val key = openKey() ?: return null
        val account = WebDav.config(appContext).takeIf { it.configured && it.password.isNotEmpty() } ?: return null
        val group = prefs.getString(KEY_GROUP, "").orEmpty()
        val store = runCatching { WebDavRelayStore(account.url, group, account.user, account.password) }.getOrNull() ?: return null
        return RelaySync(store, key, group, deviceId(), prefs.getLong(KEY_SEEN, 0))
    }

    private fun deviceId(): String = prefs.getString(KEY_DEVICE, null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString(KEY_DEVICE, it).apply()
    }

    /**
     * 用「WebDAV 同步与备份」里的网盘账号开始同步（填了同步码就加入那个组，否则沿用或新建一个组），
     * 先连一次确认能读写，再开始。失败抛 [IllegalArgumentException] 或 [RelayFailure]，消息可以直接给用户看。
     * 要新建组而网盘里已有别的组时抛 [RelayGroupExists]，除非 [newGroup]（用户看过提示、确定要另起一组）。
     */
    suspend fun configure(context: Context, code: String, newGroup: Boolean = false) {
        initialize(context)
        val account = WebDav.config(context)
        val address = account.url.trim()
        if (!account.configured || account.user.isBlank() || account.password.isEmpty())
            throw IllegalArgumentException("先在「WebDAV 同步与备份」填好网盘地址、账号和应用密码。")
        if (!address.startsWith("https://", ignoreCase = true))
            throw IllegalArgumentException("网盘地址要以 https:// 开头，在「WebDAV 同步与备份」里改。")
        val joined = code.trim().takeIf { it.isNotEmpty() }?.let(RelayCode::parse)
        // 同步码来自另一个网盘地址：两边各写各的网盘，永远互不相通。
        if (joined != null && joined.url.isNotBlank() && !sameStorage(address, joined.url))
            throw IllegalArgumentException("这个同步码来自另一个网盘地址（${joined.url}）。两台设备要填同一个网盘地址和账号才能互通，在「WebDAV 同步与备份」里改。")
        val group: String
        val key: ByteArray
        var making = false
        if (joined != null) { group = joined.groupId; key = joined.key }
        else {
            val keep = openKey()?.takeIf { prefs.getString(KEY_GROUP, "").orEmpty().isNotEmpty() }
            making = keep == null
            group = if (keep != null) prefs.getString(KEY_GROUP, "").orEmpty() else UUID.randomUUID().toString()
            key = keep ?: ByteArray(RelayEnvelope.KEY_SIZE).also(SecureRandom()::nextBytes)
        }
        val store = WebDavRelayStore(address, group, account.user, account.password)
        if (making && !newGroup) {
            val existing = store.listGroups()
            if (existing.isNotEmpty()) throw RelayGroupExists(existing.size)
        }
        store.ensureFolder()
        store.list()
        lock.withLock {
            val sameGroup = prefs.getString(KEY_GROUP, "") == group
            val editor = prefs.edit().putString(KEY_GROUP, group)
                .putString(KEY_KEY, SecureValueCipher.encrypt(Base64.getEncoder().encodeToString(key)))
                .putBoolean(KEY_ENABLED, true)
            // 换了组：之前见过的序号不算数，从头看。
            if (!sameGroup) editor.putLong(KEY_SEEN, 0)
            editor.apply()
            deviceId()
            _configured.value = true
            _enabled.value = true
            sync = if (clipboard != null) createSync() else null
            retryAt = Long.MIN_VALUE
        }
        succeed("已连接网盘")
        if (visible) pollSoon(force = true)
    }

    /** 「WebDAV 同步与备份」里改了网盘账号：开着的跨网络同步换用新账号，键盘开着就马上连一次。 */
    fun accountChanged(context: Context) {
        initialize(context)
        scope.launch {
            lock.withLock {
                _configured.value = isConfigured()
                _enabled.value = prefs.getBoolean(KEY_ENABLED, false) && _configured.value
                sync = if (clipboard != null && _enabled.value) createSync() else null
                retryAt = Long.MIN_VALUE
                if (!_enabled.value) { _status.value = "未开启"; _failed.value = false }
            }
            if (_enabled.value && visible) pollSoon(force = true)
        }
    }

    fun setEnabled(context: Context, on: Boolean) {
        initialize(context)
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on && isConfigured()
        if (_enabled.value) {
            if (clipboard != null && sync == null) sync = createSync()
            _status.value = "已开启，等打开键盘时连接网盘"
            if (visible) pollSoon(force = true)
        } else {
            sync = null; loop?.cancel(); loop = null
            _status.value = "未开启"; _failed.value = false
        }
    }

    /** 剪贴板同步（手机与电脑互联）开始时由 [ClipboardSyncBridge] 调用。 */
    fun attach(context: Context, manager: ClipboardManager) {
        initialize(context)
        clipboard = manager
        sync = if (_enabled.value) createSync() else null
        if (_enabled.value && sync == null) fail("网盘同步的密码或密钥读不出来，请重新填写。")
    }

    fun detach() {
        clipboard = null; sync = null; visible = false
        loop?.cancel(); loop = null
    }

    fun setKeyboardVisible(shown: Boolean) {
        visible = shown
        if (!shown) { loop?.cancel(); loop = null; return }
        if (sync == null || loop?.isActive == true) return
        loop = scope.launch {
            val now = SystemClock.elapsedRealtime()
            if (lastPollAt != Long.MIN_VALUE && now - lastPollAt < SHOW_THROTTLE_MS)
                delay(SHOW_THROTTLE_MS - (now - lastPollAt))
            while (isActive && visible) {
                poll()
                delay(INTERVAL_MS)
            }
        }
    }

    private fun pollSoon(force: Boolean) {
        if (force) lastPollAt = Long.MIN_VALUE
        loop?.cancel(); loop = null
        setKeyboardVisible(true)
    }

    /**
     * 本机复制了 [text]（已排除敏感内容、无痕模式）。收到的那条不再上传。
     * [copiedAt] 是系统记的复制时间，作为这条的序号（和局域网互推同一个）。
     */
    fun localCopied(text: String, copiedAt: Long) {
        val current = sync ?: return
        if (text.isBlank()) return
        val profile = ClipboardProfile.fromText(text)
        if (profile.size > RelayItem.MAX_TEXT_BYTES || ClipboardClock.isReceived(profile.hash)) return
        val stamp = ClipboardClock.stampOf(profile.hash) ?: ClipboardClock.noteLocal(profile.hash, copiedAt)
        if (stamp <= current.seen) return
        val item = RelayItem.fromText(text, stamp, DeviceHost.deviceName().ifBlank { Build.MODEL })
        scope.launch {
            try {
                lock.withLock { current.upload(item) }
                saveSeen(current)
                succeed("已上传到网盘")
            } catch (e: RelayFailure) { fail(e.message ?: "上传失败") }
            catch (e: IllegalArgumentException) { fail(e.message ?: "上传失败") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed(e, "上传失败") }
        }
    }

    /** 本机复制了非敏感图片：以不可变 CYB1 加密块先传 .blob 再更新 .cyr；收到的图片不再回传。 */
    fun localCopiedImage(hash: String, mimeType: String, bytes: ByteArray, copiedAt: Long) {
        val current = sync ?: return
        if (bytes.isEmpty() || bytes.size > RelayItem.MAX_IMAGE_BYTES || ClipboardClock.isReceived(hash)) return
        val mime = when (mimeType) {
            "image/jpeg" -> "image/jpeg"
            "image/webp" -> "image/webp"
            else -> "image/png"
        }
        val stamp = ClipboardClock.stampOf(hash) ?: ClipboardClock.noteLocal(hash, copiedAt)
        if (stamp <= current.seen) return
        val item = RelayItem.fromImage(hash, bytes.size.toLong(), stamp, DeviceHost.deviceName().ifBlank { Build.MODEL }, deviceId(), mime)
        scope.launch {
            try {
                lock.withLock { current.upload(item, bytes) }
                saveSeen(current)
                succeed("图片已上传到网盘")
            } catch (e: RelayFailure) { fail(e.message ?: "图片上传失败") }
            catch (e: IllegalArgumentException) { fail(e.message ?: "图片上传失败") }
        }
    }

    private suspend fun poll() {
        val current = sync ?: return
        val now = SystemClock.elapsedRealtime()
        if (retryAt != Long.MIN_VALUE && now < retryAt) return
        lastPollAt = now
        try {
            // 先写进剪贴板再记「看过」：写不进去时这条留到下一轮再取，不会就此再也收不到。
            var receivedKind: String? = null
            val got = lock.withLock {
                current.pollWithBlob { entry ->
                    val item = entry.item
                    if (item.type == "image" && entry.blobBytes != null) {
                        val dataName = when (item.mime) {
                            "image/jpeg" -> "clipboard.jpg"
                            "image/webp" -> "clipboard.webp"
                            else -> "clipboard.png"
                        }
                        val outcome = ClipboardClock.receiveChecked(item.hash, item.stamp) {
                            val mgr = clipboard ?: return@receiveChecked false
                            mgr.receiveSyncedImage(entry.blobBytes, dataName, item.hash)
                        }
                        when (outcome) {
                            ClipboardClock.ReceiveOutcome.ACCEPTED -> receivedKind = "image"
                            ClipboardClock.ReceiveOutcome.IGNORED_STALE -> Unit
                            ClipboardClock.ReceiveOutcome.WRITE_FAILED ->
                                throw IllegalStateException("synced image receive failed")
                        }
                    } else if (item.type == "text") {
                        val accepted = ClipboardClock.receive(item.hash, item.stamp) {
                            val mgr = clipboard ?: throw IllegalStateException("clipboard manager unavailable")
                            mgr.copyReceivedToSystemClipboard(item.text)
                        }
                        if (accepted) receivedKind = "text"
                    }
                }
            }
            saveSeen(current)
            when (if (got != null) receivedKind else null) {
                "image" -> succeed("已从网盘取回新图片")
                "text" -> succeed("已从网盘取回新内容")
                else -> {
                    // 说出同组还有没有别人：两台设备各建一组时，以前两边都只写「网盘已连通」。
                    val peers = current.peers
                    succeed(if (peers == 0) "网盘已连通 · 这组同步里还没有别的设备传过内容" else "网盘已连通 · 同组另有 $peers 台设备")
                }
            }
        } catch (e: RelayFailure) {
            // 不记 URL、账号和内容。
            Log.w(TAG, "relay poll failed (HTTP-${e.status})")
            fail(e.message ?: "读取失败")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 比如取回来了、系统剪贴板不让写。没有人接的话键盘会退出，还每弹一次键盘来一回。
            failed(e, "读取失败")
        }
    }

    private fun failed(e: Exception, text: String) {
        // 只记类型：异常文字可能带网址、账号或内容。
        Log.w(TAG, "relay failed: ${e.javaClass.simpleName}")
        fail(text)
    }

    private fun saveSeen(current: RelaySync) {
        if (sync === current && prefs.getLong(KEY_SEEN, 0) < current.seen) prefs.edit().putLong(KEY_SEEN, current.seen).apply()
    }

    private fun succeed(text: String) { retryAt = Long.MIN_VALUE; _failed.value = false; _status.value = text }

    private fun fail(text: String) {
        retryAt = SystemClock.elapsedRealtime() + BACKOFF_MS
        _failed.value = true
        _status.value = "网盘同步失败：$text"
    }

    private const val KEY_ENABLED = "enabled"
    private const val KEY_GROUP = "group"
    private const val KEY_KEY = "group_key"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_SEEN = "seen"
}
