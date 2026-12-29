package com.kingzcheung.xime.clipboard.sync

import android.content.ClipboardManager as AndroidClipboardManager
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.clipboard.VerificationCodeSmsReceiver
import com.kingzcheung.xime.plugin.SecureValueCipher
import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import com.kingzcheung.xime.settings.IncognitoState
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Date
import java.util.UUID
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.security.auth.x500.X500Principal

/** A phone or tablet this device lets read and write its clipboard. */
data class HostedDevice(val deviceId: String, val clientId: String, val name: String, val tokenHash: String)

/**
 * Lets another CyIME phone or tablet pair with this device and sync clipboards directly,
 * without a computer. It speaks the same pairing v2 protocol as CyIME for Windows
 * (`/api/pair`, `/api/status`, `/api/clipboard`), so the other device uses its normal
 * computer-connection code and simply saves this device as one more peer.
 *
 * Off by default. While on, it listens on the local network only, pins a device-bound
 * TLS key from Android Keystore, and serves the clipboard only to paired devices with a
 * valid access token. Sensitive or incognito clipboard content is never served.
 *
 * While clipboard sync is on it also listens without announcing itself, so the devices this
 * one registered with (`POST /api/peer`, see [WindowsDevices]) can push their copies here.
 */
object DeviceHost {
    private const val TAG = "DeviceHost"
    private const val KEY_ALIAS = "cyime_device_host_tls"
    private const val PREFERRED_PORT = 18741
    private const val OFFER_MS = 120_000L
    private const val MAX_DEVICES = 8
    private const val MAX_BODY = 72 * 1024
    private const val MAX_TEXT = 65536
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_LARGE_BODIES = 2
    private const val MAX_CACHED_BLOBS = 4
    private const val IMAGE_CAP_HEADER = "x-cyime-clip-caps"
    private const val IMAGE_CAP_VALUE = "image-v1"
    private const val REOPEN_DELAY_MS = 2_000L

    private lateinit var context: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    private val _enabled = MutableStateFlow(false)
    val enabled = _enabled.asStateFlow()
    private val _devices = MutableStateFlow<List<HostedDevice>>(emptyList())
    val devices = _devices.asStateFlow()
    private val _status = MutableStateFlow("")
    val status = _status.asStateFlow()
    /** The QR text of the pairing window that is currently open, or null. */
    private val _offer = MutableStateFlow<String?>(null)
    val offer = _offer.asStateFlow()

    private class Offer(val pairingId: String, val secret: String, val deadline: Long) { var failures = 0 }
    private class PendingBlob(val hash: String, val size: Long, val dataName: String, val stamp: Long, val expiresAt: Long)
    private var pending: Offer? = null
    private val blobLock = Any()
    private val imageBlobs = LinkedHashMap<String, ByteArray>(8, 0.75f, true)
    private var pendingBlob: PendingBlob? = null
    private val largeBodies = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var localCachedImage: Pair<Long, ClipboardProfile>? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var acceptor: Job? = null
    private var fingerprint = ""
    private var nsdListener: NsdManager.RegistrationListener? = null
    /** Clipboard sync is on: keep listening for pushes even when this device is not offering pairing. */
    private var receiving = false
    private val lock = Any()
    private val prefs get() = context.getSharedPreferences("device_host", Context.MODE_PRIVATE)

    fun initialize(value: Context) {
        if (::context.isInitialized) return
        context = value.applicationContext
        _devices.value = runCatching { loadDevices() }.getOrDefault(emptyList())
        _enabled.value = prefs.getBoolean("enabled", false)
        if (_enabled.value) start()
    }

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        _enabled.value = on
        refresh()
    }

    /** Clipboard sync started or stopped. */
    fun setReceiving(on: Boolean) {
        if (!::context.isInitialized) return
        receiving = on
        refresh()
    }

    @Synchronized
    private fun refresh() {
        if (!_enabled.value && !receiving) { stop(); return }
        // 端口看着开着、其实已经不收了（等连接的循环出错退出、套接字被关）：丢掉重开，
        // 不然一直把旧端口报给对方，对方推来全被拒，界面还显示已连接。
        if (server != null && !listening()) { FileLogger.w(TAG, "listener was down, reopening"); closeServer() }
        if (server == null) start()
        val socket = server ?: return
        // Only “允许其他设备连接本机” announces this device and offers a code.
        if (_enabled.value && nsdListener == null) register(socket.localPort)
        if (!_enabled.value) { unregister(); closeOffer(); _status.value = "" }
    }

    /** Port and certificate pin other devices push to, or null when this device cannot listen. */
    fun receiver(): Pair<Int, String>? {
        if (!listening()) refresh()
        val socket = server ?: return null
        return socket.localPort to fingerprint.ifEmpty { return null }
    }

    /** The socket is open and its accept loop is running. */
    private fun listening(): Boolean = server?.isClosed == false && acceptor?.isActive == true

    /**
     * Keyboard shown, screen on or network changed: make sure this device is really listening.
     * True when the listener had to be reopened, so the caller checks in with the other devices
     * again (the port may have changed, and their pushes failed meanwhile).
     */
    @Synchronized
    fun ensureListening(): Boolean {
        if (!::context.isInitialized || (!_enabled.value && !receiving) || listening()) return false
        refresh()
        return listening()
    }

    /** The id this device announces and pairs as. */
    fun hostId(): String = serverId()

    /**
     * A key for [clientId] (a device this one registered with), replacing an earlier one.
     * Null when the list is full.
     */
    fun grantFor(clientId: String, name: String): String? = synchronized(lock) {
        val existing = _devices.value.firstOrNull { it.clientId == clientId }
        if (existing == null && _devices.value.size >= MAX_DEVICES) return null
        val token = token()
        val device = HostedDevice(existing?.deviceId ?: UUID.randomUUID().toString(), clientId,
            name.filterNot { it.isISOControl() }.take(64).ifBlank { "CyIME 设备" }, hash(token))
        val updated = listOf(device) + _devices.value.filterNot { it.clientId == clientId }
        saveDevices(updated); _devices.value = updated
        token
    }

    fun revokeClient(clientId: String) {
        synchronized(lock) {
            if (_devices.value.none { it.clientId == clientId }) return
            val updated = _devices.value.filterNot { it.clientId == clientId }
            saveDevices(updated); _devices.value = updated
        }
    }

    private fun serverId(): String = prefs.getString("server_id", null) ?: UUID.randomUUID().toString().also {
        check(prefs.edit().putString("server_id", it).commit())
    }

    fun deviceName(): String {
        val name = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        return (name?.takeIf { it.isNotBlank() } ?: Build.MODEL).filterNot { it.isISOControl() }.take(64)
    }

    @Synchronized
    private fun start() {
        if (server != null) return
        try {
            val ssl = SSLContext.getInstance("TLS")
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!keyStore.containsAlias(KEY_ALIAS)) createKey()
            val certificate = keyStore.getCertificate(KEY_ALIAS)
            fingerprint = ClipboardProfile.sha256Hex(certificate.encoded)
            val privateKey = keyStore.getKey(KEY_ALIAS, null) as PrivateKey
            val chain = arrayOf(certificate as X509Certificate)
            // The Keystore key never leaves secure hardware; TLS signs through it by alias.
            val keys = object : X509ExtendedKeyManager() {
                override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = null
                override fun chooseClientAlias(type: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = null
                override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(KEY_ALIAS)
                override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = KEY_ALIAS
                override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = KEY_ALIAS
                override fun getCertificateChain(alias: String?) = chain
                override fun getPrivateKey(alias: String?) = privateKey
            }
            ssl.init(arrayOf(keys), null, random)
            val socket = ssl.serverSocketFactory.createServerSocket() as SSLServerSocket
            socket.reuseAddress = true
            // Keep the same port across restarts so saved peers find this device without discovery.
            val port = prefs.getInt("port", PREFERRED_PORT)
            try { socket.bind(InetSocketAddress(port), 8) } catch (_: Exception) { socket.bind(InetSocketAddress(0), 8) }
            if (socket.localPort != port) prefs.edit().putInt("port", socket.localPort).apply()
            server = socket
            acceptor = scope.launch { accept(socket) }
            FileLogger.w(TAG, "listening on port ${socket.localPort}")
            if (_enabled.value) {
                register(socket.localPort)
                _status.value = "已开启，同一 Wi-Fi 的其他设备可连接本机"
            }
        } catch (e: Exception) {
            Log.w(TAG, "host start failed (${e.javaClass.simpleName})")
            _status.value = "无法开启本机连接，请稍后重试"
            stop()
        }
    }

    @Synchronized
    fun stop() {
        closeServer()
        closeOffer()
        if (!_enabled.value) _status.value = ""
    }

    /** Drops the socket (and its announcement, which names the port) but keeps an open pairing window. */
    @Synchronized
    private fun closeServer() {
        acceptor?.cancel(); acceptor = null
        runCatching { server?.close() }; server = null
        unregister()
    }

    /** [dead] no longer takes connections: open a new socket (after [wait] ms) and tell the peers. */
    private fun reopen(dead: ServerSocket, wait: Long) {
        scope.launch {
            if (wait > 0) delay(wait)
            val reopened = synchronized(this@DeviceHost) {
                if (server !== dead) return@launch
                closeServer()
                refresh()
                listening()
            }
            if (reopened) withContext(Dispatchers.Main) { WindowsDevices.listenerReopened() }
        }
    }

    /**
     * Screen on or network changed: knock on this device's own port over loopback. A refusal means
     * the socket stopped listening without the accept loop noticing (12-08: phone up for 11 hours,
     * port gone, every push from the computer and the tablet refused while it showed connected).
     * Costs one local connection per screen-on.
     */
    fun probe() {
        if (!::context.isInitialized || (!_enabled.value && !receiving)) return
        val socket = server ?: return
        scope.launch {
            val alive = runCatching {
                Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort), 500) }
            }.isSuccess
            if (alive) return@launch
            FileLogger.w(TAG, "own port refused, reopening")
            reopen(socket, 0)
        }
    }

    private fun unregister() {
        nsdListener?.let { listener -> runCatching { context.getSystemService(NsdManager::class.java).unregisterService(listener) } }
        nsdListener = null
    }

    private fun createKey() {
        val now = System.currentTimeMillis()
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal("CN=CyIME Device"))
            .setCertificateSerialNumber(BigInteger(64, random).abs().add(BigInteger.ONE))
            .setCertificateNotBefore(Date(now - 86_400_000L))
            .setCertificateNotAfter(Date(now + 30L * 365 * 86_400_000L))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
    }

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = "CyIME-" + serverId().replace("-", "")
            serviceType = "_cyime-clip._tcp."
            this.port = port
            setAttribute("v", "2"); setAttribute("id", serverId()); setAttribute("kind", "android")
            setAttribute("name", deviceName())
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w(TAG, "nsd register failed ($code)") }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        nsdListener = listener
        runCatching { context.getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    /** Opens a two-minute pairing window and returns the QR text another device scans. */
    fun openOffer(): String? {
        if (!_enabled.value) return null
        if (server == null) start()
        val socket = server ?: return null
        val endpoints = JSONArray()
        localAddresses().take(8).forEach { endpoints.put("https://$it:${socket.localPort}") }
        if (endpoints.length() == 0) { _status.value = "未连接 Wi-Fi，无法显示二维码"; return null }
        val offer = Offer(UUID.randomUUID().toString(), token(), SystemClock.elapsedRealtime() + OFFER_MS)
        synchronized(lock) { pending = offer }
        val json = JSONObject().put("v", 2).put("server_id", serverId()).put("name", deviceName())
            .put("endpoints", endpoints).put("certificate_sha256", fingerprint)
            .put("pairing_id", offer.pairingId).put("secret", offer.secret)
            .put("expires_at", System.currentTimeMillis() / 1000 + OFFER_MS / 1000)
        val text = "cyime://pair?v=2&data=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toString().toByteArray(Charsets.UTF_8))
        _offer.value = text
        return text
    }

    fun closeOffer() { synchronized(lock) { pending = null }; _offer.value = null }

    fun remove(device: HostedDevice) {
        synchronized(lock) {
            val updated = _devices.value.filterNot { it.deviceId == device.deviceId }
            saveDevices(updated); _devices.value = updated
        }
        // It also stops getting this device's copies.
        WindowsDevices.forgetRegistered(device.clientId)
    }

    fun cacheLocalImage(profile: ClipboardProfile, bytes: ByteArray, copiedAt: Long) {
        if (!profile.isValidImageOffer() || bytes.size.toLong() != profile.size) return
        synchronized(blobLock) {
            imageBlobs[profile.hash] = bytes
            while (imageBlobs.size > MAX_CACHED_BLOBS) {
                val eldest = imageBlobs.keys.firstOrNull() ?: break
                imageBlobs.remove(eldest)
            }
        }
        localCachedImage = copiedAt to profile
    }

    private fun isCellularInterface(netIf: NetworkInterface): Boolean {
        val n = netIf.name.orEmpty().lowercase()
        return n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("wwan") ||
            n.startsWith("pdp") || n.startsWith("clat") || n.startsWith("ril")
    }

    private fun trustedUnauthenticatedIngress(remoteAddr: InetAddress?, localAddr: InetAddress?): Boolean {
        if (remoteAddr == null) return false
        val b = remoteAddr.address
        val allowed = remoteAddr.isLoopbackAddress || remoteAddr.isSiteLocalAddress || remoteAddr.isLinkLocalAddress ||
            WindowsPairingProtocol.isOverlayAddress(remoteAddr) || (b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc)
        if (!allowed) return false
        if (WindowsPairingProtocol.isOverlayAddress(remoteAddr) && localAddr != null) {
            val cellular = runCatching { NetworkInterface.getByInetAddress(localAddr)?.let(::isCellularInterface) }.getOrNull() == true
            if (cellular) return false
        }
        return true
    }

    private fun localAddresses(): List<String> = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual }
        val lan = interfaces.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
            .map { it.hostAddress.orEmpty() }.filter { it.isNotEmpty() }
        val overlay = interfaces.filterNot(::isCellularInterface).flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().filter(WindowsPairingProtocol::isOverlayAddress)
            .map { it.hostAddress.orEmpty() }.filter { it.isNotEmpty() }
        (lan + overlay).distinct()
    }.getOrDefault(emptyList())

    private fun token(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { random.nextBytes(it) })
    private fun hash(token: String) = ClipboardProfile.sha256Hex(token.toByteArray(Charsets.UTF_8))

    private fun loadDevices(): List<HostedDevice> {
        val stored = prefs.getString("devices", null) ?: return emptyList()
        val array = JSONArray(requireNotNull(SecureValueCipher.decrypt(stored)))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            HostedDevice(o.getString("device_id"), o.getString("client_id"), o.getString("name"), o.getString("token_hash"))
        }
    }

    private fun saveDevices(list: List<HostedDevice>) {
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("device_id", it.deviceId).put("client_id", it.clientId)
            .put("name", it.name).put("token_hash", it.tokenHash)) }
        check(prefs.edit().putString("devices", SecureValueCipher.encrypt(array.toString())).commit()) { "保存失败" }
    }

    private suspend fun accept(socket: ServerSocket) {
        val ended = acceptLoop(
            accept = { socket.accept() as SSLSocket },
            closed = { socket.isClosed },
            onClient = { client ->
                scope.launch {
                    // runCatching 在最外面：对方断线后关连接本身也会报错。
                    runCatching {
                        client.use {
                            it.soTimeout = 15_000
                            it.startHandshake()
                            serve(it.inputStream, it.outputStream, it.inetAddress, it.localAddress)
                        }
                    }
                }
            },
            onError = { e -> FileLogger.w(TAG, "accept failed (${e.javaClass.simpleName})") },
        )
        // stop() cancels this coroutine; anything else that ends the loop must not leave a dead
        // socket behind that still looks open to refresh()/receiver().
        if (ended && currentCoroutineContext().isActive) {
            FileLogger.w(TAG, "listener stopped, reopening")
            reopen(socket, REOPEN_DELAY_MS)
        }
    }

    private class Response(
        val code: Int,
        val body: JSONObject? = null,
        val etag: String? = null,
        val rawBytes: ByteArray? = null,
        val contentType: String = "application/json; charset=utf-8",
    )

    private fun serve(input: InputStream, output: OutputStream, remoteAddr: InetAddress?, localAddr: InetAddress?) {
        val head = readHead(input) ?: return
        val lines = head.split("\r\n")
        val parts = lines.first().split(" ")
        if (parts.size < 2) { write(output, Response(400)); return }
        val headers = lines.drop(1).mapNotNull { line ->
            line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim().lowercase() to line.substring(it + 1).trim() }
        }.toMap()
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        // 只有已配对设备送图片才收大的正文，而且同时最多收两份：先看凭证再开内存。
        val imageUpload = parts[0] == "PUT" && parts[1].startsWith("/api/clipboard/blob/") &&
            authorize(headers["authorization"]) != null
        val maxAllowed = if (imageUpload) MAX_IMAGE_BYTES else MAX_BODY
        if (length !in 0..maxAllowed) { write(output, Response(413)); return }
        val large = length > MAX_BODY
        if (large && largeBodies.incrementAndGet() > MAX_LARGE_BODIES) {
            largeBodies.decrementAndGet(); write(output, Response(503)); return
        }
        try {
            val body = ByteArray(length).also { buffer ->
                var read = 0
                while (read < length) { val n = input.read(buffer, read, length - read); if (n < 0) return; read += n }
            }
            val remote = remoteAddr?.hostAddress.orEmpty()
            val response = runCatching { route(parts[0], parts[1], headers, body, remote, remoteAddr, localAddr) }.getOrElse { Response(400) }
            write(output, response)
        } finally {
            if (large) largeBodies.decrementAndGet()
        }
    }

    private fun readHead(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        var tail = 0
        while (bytes.size() < 8192) {
            val b = input.read()
            if (b < 0) return null
            bytes.write(b)
            tail = (tail shl 8 or b) and 0xffffffff.toInt()
            if (tail == 0x0d0a0d0a) return bytes.toString("UTF-8").removeSuffix("\r\n\r\n")
        }
        return null
    }

    private fun write(output: OutputStream, response: Response) {
        val payload = response.rawBytes ?: response.body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val reason = when (response.code) { 200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 304 -> "Not Modified"; else -> "Error" }
        val head = buildString {
            append("HTTP/1.1 ${response.code} $reason\r\n")
            append("Cache-Control: no-store\r\nConnection: close\r\n")
            if (payload.isNotEmpty()) append("Content-Type: ${response.contentType}\r\n")
            append("Content-Length: ${payload.size}\r\n")
            response.etag?.let { append("ETag: \"$it\"\r\n") }
            append("\r\n")
        }
        output.write(head.toByteArray(Charsets.US_ASCII)); output.write(payload); output.flush()
    }

    private fun route(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray,
        remote: String,
        remoteAddr: InetAddress?,
        localAddr: InetAddress?,
    ): Response {
        if (method == "POST" && path == "/api/pair") {
            if (!trustedUnauthenticatedIngress(remoteAddr, localAddr)) return Response(403)
            return pair(body)
        }
        val device = authorize(headers["authorization"]) ?: return Response(401)
        scope.launch(Dispatchers.Main) { WindowsDevices.heardFrom(device.clientId, remote) }
        return when {
            method == "GET" && path == "/api/status" -> {
                // What this device holds for the caller, so it registers again only when that changed.
                val back = runBlocking(Dispatchers.Main) { WindowsDevices.registeredBy(device.clientId) }
                Response(200, JSONObject().put("v", 2).put("connected", true)
                    .put("send_enabled", true).put("receive_enabled", true).put("device_id", device.deviceId)
                    // This device pushes its copies only while its own clipboard sync is on.
                    .put("push", receiving)
                    .put("push_pin", back?.fingerprint ?: JSONObject.NULL)
                    .put("push_port", back?.let { runCatching { java.net.URI(it.origin).port }.getOrNull() } ?: JSONObject.NULL)
                    .put("push_failed", back != null && WindowsDevices.transport.pushFailed(back.id)))
            }
            method == "POST" && path == "/api/peer" -> {
                val peer = WindowsPairingProtocol.registration(JSONObject(body.toString(Charsets.UTF_8)), remote)
                    .copy(clientId = device.clientId)
                val saved = runBlocking(Dispatchers.Main) { WindowsDevices.addRegisteredPeer(peer) }
                if (saved) Response(200, JSONObject().put("v", 2).put("push", receiving)) else Response(409)
            }
            // 配对一次进组：两台都信任的设备（通常是电脑）替另一台要一把钥匙，再把它介绍过来。
            method == "POST" && path == "/api/grant" -> {
                val request = JSONObject(body.toString(Charsets.UTF_8))
                require(request.getInt("v") == 2)
                val clientId = UUID.fromString(request.getString("client_id")).toString()
                if (clientId == serverId()) return Response(400)
                val token = grantFor(clientId, request.optString("name")) ?: return Response(409)
                Response(200, JSONObject().put("v", 2).put("token", token))
            }
            method == "POST" && path == "/api/introduce" -> {
                val request = JSONObject(body.toString(Charsets.UTF_8))
                require(request.getInt("v") == 2)
                val token = request.getString("token")
                require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
                val peer = WindowsPeer(UUID.fromString(request.getString("id")).toString(),
                    request.optString("name").filterNot { it.isISOControl() }.take(64).ifBlank { "CyIME 设备" },
                    WindowsPairingProtocol.localOrigin(request.getString("origin")),
                    WindowsPairingProtocol.fingerprint(request.getString("fingerprint")), token)
                if (peer.id == serverId()) return Response(400)
                val added = runBlocking(Dispatchers.Main) { WindowsDevices.addIntroducedPeer(peer) }
                if (added) Response(200, JSONObject().put("v", 2)) else Response(409)
            }
            method == "GET" && path == "/api/clipboard" -> {
                val supportsImage = headers[IMAGE_CAP_HEADER]?.contains(IMAGE_CAP_VALUE) == true
                val profile = readClipboard(supportsImage) ?: return Response(204)
                val match = headers["if-none-match"]?.trim('"')
                if (match == profile.first.hash) Response(304, etag = profile.first.hash)
                else Response(200, json(profile.first, profile.second), profile.first.hash)
            }
            method == "GET" && path.startsWith("/api/clipboard/blob/") -> {
                val hash = path.removePrefix("/api/clipboard/blob/")
                if (!hash.matches(Regex("[0-9a-f]{64}"))) return Response(400)
                val blob = synchronized(blobLock) { imageBlobs[hash] } ?: return Response(404)
                Response(200, etag = hash, rawBytes = blob, contentType = "application/octet-stream")
            }
            method == "PUT" && path == "/api/clipboard" -> {
                val payload = JSONObject(body.toString(Charsets.UTF_8))
                val incoming = WindowsPairingProtocol.profileOrImage(payload)
                val stamp = WindowsPairingProtocol.stamp(payload)
                if (incoming.type == "image") {
                    if (incoming.size > MAX_IMAGE_BYTES) return Response(413)
                    val existing = synchronized(blobLock) { imageBlobs[incoming.hash] }
                    if (existing != null) {
                        val status = receiveSyncedImageStatus(incoming.hash, stamp) {
                            runBlocking {
                                ClipboardManager.getInstance(context).receiveSyncedImage(
                                    existing,
                                    incoming.dataName ?: "clipboard.png",
                                    incoming.hash,
                                )
                            }
                        }
                        if (status != 200) return Response(status)
                        return Response(200, json(incoming, ClipboardClock.stampOf(incoming.hash) ?: stamp, needBlob = false), incoming.hash)
                    }
                    if (!ClipboardClock.wouldAccept(incoming.hash, stamp)) {
                        return Response(200, json(incoming, ClipboardClock.stampOf(incoming.hash) ?: stamp, needBlob = false), incoming.hash)
                    }
                    synchronized(blobLock) {
                        pendingBlob = PendingBlob(incoming.hash, incoming.size, incoming.dataName ?: "clipboard.png", stamp, SystemClock.elapsedRealtime() + 30_000L)
                    }
                    return Response(200, json(incoming, stamp, needBlob = true), incoming.hash)
                }
                if (incoming.size > MAX_TEXT) return Response(413)
                // 只收比手头新的；旧的不写，照样回“收到了”，对方也就不再重试。
                // 系统这会儿不让写：答 503，对方过一会儿再推；答 400 它就不再试了。
                val written = runCatching {
                    runBlocking(Dispatchers.Main) {
                        ClipboardClock.receive(incoming.hash, stamp) {
                            ClipboardManager.getInstance(context).copyReceivedToSystemClipboard(incoming.text)
                        }
                    }
                }
                if (written.isFailure) return Response(503)
                Response(200, json(incoming, ClipboardClock.stampOf(incoming.hash) ?: stamp), incoming.hash)
            }
            method == "PUT" && path.startsWith("/api/clipboard/blob/") -> {
                val hash = path.removePrefix("/api/clipboard/blob/")
                if (!hash.matches(Regex("[0-9a-f]{64}"))) return Response(400)
                val reservation = synchronized(blobLock) {
                    pendingBlob?.takeIf { it.hash == hash && SystemClock.elapsedRealtime() <= it.expiresAt }
                } ?: return Response(404)
                if (body.size.toLong() != reservation.size || ClipboardProfile.sha256Hex(body) != hash) return Response(400)
                synchronized(blobLock) {
                    imageBlobs[hash] = body
                    while (imageBlobs.size > MAX_CACHED_BLOBS) {
                        val eldest = imageBlobs.keys.firstOrNull() ?: break
                        imageBlobs.remove(eldest)
                    }
                    if (pendingBlob?.hash == hash) pendingBlob = null
                }
                val status = receiveSyncedImageStatus(hash, reservation.stamp) {
                    runBlocking { ClipboardManager.getInstance(context).receiveSyncedImage(body, reservation.dataName, hash) }
                }
                if (status != 200) return Response(status)
                val profile = ClipboardProfile.fromImage(hash, reservation.size, reservation.dataName, "CyIME-Android")
                Response(200, json(profile, ClipboardClock.stampOf(hash) ?: reservation.stamp, needBlob = false), hash)
            }
            // 已配对设备发来的短信验证码：写进剪贴板标成验证码（不进历史、不转发），到时清掉。
            method == "POST" && path == VerificationCodeRelay.PATH -> {
                val (code, ttl) = VerificationCodeRelay.parse(JSONObject(body.toString(Charsets.UTF_8))) ?: return Response(400)
                runBlocking(Dispatchers.Main) { ClipboardManager.getInstance(context).copyReceivedCodeToSystemClipboard(code, ttl) }
                Response(200, JSONObject().put("v", 2))
            }
            else -> Response(404)
        }
    }

    /**
     * 同步图片写入与时钟原子联动：只有比手头新且本地写入成功时才推进 [ClipboardClock] 并答 200；
     * 写入返回 false 或抛异常时绝不推进时钟，统一答 503 让发送方按重试队列补推。
     */
    internal fun receiveSyncedImageStatus(hash: String, stamp: Long, write: () -> Boolean): Int {
        val outcome = runCatching {
            ClipboardClock.receiveChecked(hash, stamp, write)
        }.getOrElse {
            ClipboardClock.ReceiveOutcome.WRITE_FAILED
        }
        return if (outcome == ClipboardClock.ReceiveOutcome.WRITE_FAILED) 503 else 200
    }

    private fun json(profile: ClipboardProfile, stamp: Long, needBlob: Boolean = false) = JSONObject()
        .put("type", profile.type)
        .put("text", if (profile.type == "image") "" else profile.text)
        .put("hash", profile.hash)
        .put("size", profile.size)
        .put("has_data", profile.type == "image")
        .put("data_name", if (profile.type == "image") (profile.dataName ?: "clipboard.png") else JSONObject.NULL)
        .put("source", "CyIME-Android")
        .put("stamp", stamp)
        .apply { if (needBlob) put("need_blob", true) }

    /** 电脑轮询时剪贴板没换（复制时间只看描述，不算读取）就给上次的结果，不再读内容（用户 11-01 嫌读剪贴板太多）。 */
    @Volatile private var lastServed: Pair<Long, ClipboardProfile?>? = null

    /** The clipboard with its order number ([ClipboardClock]). Legacy clients without image capability receive 204 when holding an image. */
    private fun readClipboard(supportsImage: Boolean): Pair<ClipboardProfile, Long>? {
        val textProfile = readClipboardText()
        if (textProfile != null) {
            val copiedAt = lastServed?.first ?: 0L
            return textProfile to ClipboardClock.noteLocal(textProfile.hash, copiedAt)
        }
        if (!supportsImage || IncognitoState.active || SettingsPreferences.isIncognito(context)) return null
        val cached = localCachedImage ?: return null
        val hasBlob = synchronized(blobLock) { imageBlobs.containsKey(cached.second.hash) }
        if (!hasBlob) return null
        val currentDesc = runBlocking(Dispatchers.Main) {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as AndroidClipboardManager
            runCatching { manager.primaryClipDescription }.getOrNull()
        } ?: return null
        val isImageClip = (0 until currentDesc.mimeTypeCount).any { currentDesc.getMimeType(it).startsWith("image/") }
        if (!isImageClip || currentDesc.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return null
        return cached.second to ClipboardClock.noteLocal(cached.second.hash, cached.first)
    }

    /** 主线程上只读系统剪贴板本身（几次系统调用）；读到的原文。 */
    private sealed class RawClip {
        object Blocked : RawClip()
        class Cached(val profile: ClipboardProfile?) : RawClip()
        class Fresh(val stamp: Long, val text: String?) : RawClip()
    }

    /**
     * Only plain, non-sensitive text is served; incognito and password-manager copies stay local.
     * 电脑来取时（G9c）主线程只做系统剪贴板那几次读取；算哈希、查通讯录、量大小都在服务线程上做，
     * 原来整段放在 runBlocking(Main) 里，复制了大段文字时每次被取都要在主线程上把全文编码两遍、算 SHA-256，键盘跟着卡。
     * 超过 [MAX_TEXT] 的先按字数挡掉，不再先编码再比大小。
     */
    private fun readClipboardText(): ClipboardProfile? {
        val raw = runBlocking(Dispatchers.Main) { readSystemClip() }
        return when (raw) {
            RawClip.Blocked -> null
            is RawClip.Cached -> raw.profile
            is RawClip.Fresh -> profileOf(raw.text).also { lastServed = raw.stamp to it }
        }
    }

    private fun readSystemClip(): RawClip {
        if (IncognitoState.active || SettingsPreferences.isIncognito(context)) return RawClip.Blocked
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as AndroidClipboardManager
        val stamp = try { manager.primaryClipDescription?.timestamp ?: 0L } catch (_: SecurityException) { return RawClip.Blocked }
        lastServed?.takeIf { stamp != 0L && it.first == stamp }?.let { return RawClip.Cached(it.second) }
        val clip = try { manager.primaryClip } catch (_: SecurityException) { null } ?: return RawClip.Blocked
        val description = clip.description
        val timestamp = description?.timestamp ?: 0L
        if (description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true ||
            description?.label == VerificationCodeSmsReceiver.CLIP_LABEL) return RawClip.Fresh(timestamp, null)
        return RawClip.Fresh(timestamp, clip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString())
    }

    private fun profileOf(text: String?): ClipboardProfile? {
        if (text.isNullOrBlank() || text.length > MAX_TEXT || text.contains('\u0000')) return null
        if (com.kingzcheung.xime.contacts.ContactSuggestions.isContactText(text)) return null
        return ClipboardProfile.fromText(text).takeIf { it.size <= MAX_TEXT }
    }

    private fun authorize(header: String?): HostedDevice? {
        val token = header?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim() ?: return null
        if (!token.matches(Regex("[A-Za-z0-9_-]{43}"))) return null
        val digest = hash(token).toByteArray()
        return _devices.value.firstOrNull { MessageDigest.isEqual(it.tokenHash.toByteArray(), digest) }
    }

    private fun pair(body: ByteArray): Response = synchronized(lock) {
        if (body.size > 4096) return Response(413)
        val offer = pending ?: return Response(410)
        if (SystemClock.elapsedRealtime() > offer.deadline) { closeOffer(); return Response(410) }
        val request = runCatching { JSONObject(body.toString(Charsets.UTF_8)) }.getOrNull() ?: return Response(400)
        if (request.optInt("v") != 2 || request.optString("pairing_id") != offer.pairingId) return Response(400)
        if (!MessageDigest.isEqual(request.optString("secret").toByteArray(), offer.secret.toByteArray())) {
            if (++offer.failures >= 10) closeOffer()
            return Response(401)
        }
        val clientId = runCatching { UUID.fromString(request.getString("client_id")).toString() }.getOrNull() ?: return Response(400)
        val name = request.optString("client_name").filterNot { it.isISOControl() }.take(64).ifBlank { "CyIME 设备" }
        val existing = _devices.value.firstOrNull { it.clientId == clientId }
        if (existing == null && _devices.value.size >= MAX_DEVICES) return Response(409)
        val token = token()
        // Re-pairing the same client rotates its token and keeps its device id.
        val device = HostedDevice(existing?.deviceId ?: UUID.randomUUID().toString(), clientId, name, hash(token))
        val updated = listOf(device) + _devices.value.filterNot { it.clientId == clientId }
        saveDevices(updated); _devices.value = updated
        closeOffer()
        _status.value = "已连接 $name"
        return Response(201, JSONObject().put("v", 2).put("server_id", serverId()).put("server_name", deviceName())
            .put("device_id", device.deviceId).put("access_token", token))
    }
}

/**
 * Accepts connections until the socket closes or [accept] keeps failing. A single failure
 * (out of file handles, an aborted connection) waits a moment and goes on instead of ending the
 * loop, which used to leave the device unreachable while it still looked connected.
 * Returns true when the loop ended on its own (closed socket or [maxFailures] failures in a row),
 * false when cancelled.
 */
internal suspend fun <T> acceptLoop(
    accept: () -> T,
    closed: () -> Boolean,
    onClient: (T) -> Unit,
    onError: (Exception) -> Unit = {},
    maxFailures: Int = 5,
    retryDelayMs: Long = 500,
): Boolean {
    var failures = 0
    while (currentCoroutineContext().isActive) {
        val client = try { accept() } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) return false
            if (closed()) return true
            onError(e)
            if (++failures >= maxFailures) return true
            delay(retryDelayMs * failures)
            continue
        }
        failures = 0
        onClient(client)
    }
    return false
}
