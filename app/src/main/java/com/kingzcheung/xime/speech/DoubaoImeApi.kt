package com.kingzcheung.xime.speech

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 豆包输入法在线语音（frontier-audio-ime-ws，独立于语音插件「豆包语音」）。
 *
 * 流程：StartTask → StartSession(audio_info format=raw 16k mono) → TaskRequest×N（20ms 的 PCM 640B）→
 * 末帧静音 + finish_audio → FinishSession → SessionFinished。文本在响应 ResultJSON 的 results[].text（累计全文）。
 * 凭证由 [DoubaoImeCreds] 自动注册设备并取 token，不走账号、不依赖官方 App。
 */
object DoubaoImeApi {
    const val BUILTIN_ID = "builtin:doubao_ime"
    private const val SAMPLE_RATE = 16000
    private const val FRAME_MS = 20
    private const val FRAME_BYTES = SAMPLE_RATE * 2 * FRAME_MS / 1000

    private val client: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    fun isSelected(context: Context): Boolean =
        com.kingzcheung.xime.settings.SettingsPreferences.getSttOnlinePluginId(context) == BUILTIN_ID

    fun newSession(context: Context, onPartial: (String) -> Unit = {}): LiveSession {
        val app = context.applicationContext
        return LiveSession(client, { DoubaoImeCreds.ensure(app) }, onPartial)
    }

    class LiveSession internal constructor(
        private val client: OkHttpClient,
        private val credProvider: () -> DoubaoImeCreds.Creds,
        private val onPartial: (String) -> Unit,
    ) {
        private val lock = Any()
        private val requestId = UUID.randomUUID().toString()
        private val t0 = System.currentTimeMillis()
        private val pending = ByteArrayOutputStream()
        private val queued = ArrayList<ByteArray>()
        private var socket: WebSocket? = null
        private var connecting = false
        private var sessionReady = false
        private var lastSent = false
        private var firstFrameQueued = false
        private var frameIndex = 0
        @Volatile private var token = ""
        @Volatile private var deviceId = ""
        private val ended = AtomicBoolean(false)
        private val done = CountDownLatch(1)
        /** 握手阶段（拿到 SessionStarted 之前）的失败：换一份新 token 重连一次可能就好了。 */
        @Volatile var retryableWithNewToken: Boolean = false
            private set
        @Volatile private var text: String? = null
        @Volatile private var failure: String? = null
        @Volatile private var finalCandidate: String? = null
        @Volatile var latestTranscript: String = ""
            private set

        private fun end(result: String?, error: String?, retryable: Boolean = false) {
            if (!ended.compareAndSet(false, true)) return
            text = result
            failure = error
            if (retryable) retryableWithNewToken = true
            done.countDown()
        }

        private fun taskFrame(pcm: ByteArray, state: Int, finish: Boolean): ByteArray {
            val extra = if (finish) JSONObject().apply {
                put("finish_audio", true)
                put("force_asr_twopass", true)
            } else JSONObject()
            val payload = JSONObject().apply {
                put("extra", extra)
                put("timestamp_ms", t0 + frameIndex * FRAME_MS)
            }.toString()
            frameIndex++
            return DoubaoImeProto.encodeRequest(
                method = DoubaoImeProto.METHOD_TASK_REQUEST,
                requestId = requestId,
                payload = payload,
                audio = pcm,
                frameState = state,
            )
        }

        /** 拿锁调用。 */
        private fun queueOrSend(frame: ByteArray) {
            val ws = socket
            if (sessionReady && ws != null) {
                if (!ws.send(frame.toByteString())) {
                    end(null, "录音太长，发不出去")
                    ws.cancel()
                }
            } else {
                queued.add(frame)
            }
        }

        /** 拿锁调用。凭证获取和建连放在后台线程，feed 不阻塞。 */
        private fun startConnectingIfNeeded() {
            if (socket != null || connecting) return
            connecting = true
            Thread({
                try {
                    val creds = credProvider()
                    android.util.Log.i("DoubaoIme", "creds did=" + creds.deviceId + " tokenLen=" + creds.token.length)
                    val url = "${DoubaoImeCreds.WS_URL}?aid=${DoubaoImeCreds.AID}&device_id=${creds.deviceId}"
                    val req = Request.Builder().url(url)
                        .header("User-Agent", DoubaoImeCreds.UA)
                        .header("proto-version", "v2")
                        .header("x-custom-keepalive", "true")
                        .build()
                    synchronized(lock) {
                        token = creds.token
                        deviceId = creds.deviceId
                        socket = client.newWebSocket(req, listener)
                    }
                } catch (e: Exception) {
                    synchronized(lock) { connecting = false }
                    end(null, "获取凭证失败：${e.message}")
                }
            }, "doubao-ime-ws").apply { isDaemon = true }.start()
        }

        fun feed(pcm: ByteArray) {
            if (pcm.isEmpty() || ended.get()) return
            synchronized(lock) {
                if (lastSent) return
                startConnectingIfNeeded()
                pending.write(pcm)
                if (pending.size() < FRAME_BYTES) return
                val bytes = pending.toByteArray()
                pending.reset()
                var from = 0
                while (bytes.size - from >= FRAME_BYTES) {
                    val chunk = bytes.copyOfRange(from, from + FRAME_BYTES)
                    from += FRAME_BYTES
                    val state = if (!firstFrameQueued) {
                        firstFrameQueued = true
                        DoubaoImeProto.FRAME_FIRST
                    } else DoubaoImeProto.FRAME_MIDDLE
                    queueOrSend(taskFrame(chunk, state, finish = false))
                }
                if (from < bytes.size) pending.write(bytes, from, bytes.size - from)
            }
        }

        /** 发末帧并等 SessionFinished；最多等 [timeoutMs]。 */
        fun finish(timeoutMs: Long = 25_000L): String {
            synchronized(lock) {
                if (!lastSent) {
                    startConnectingIfNeeded()
                    lastSent = true
                    val rem = pending.toByteArray()
                    pending.reset()
                    if (rem.isNotEmpty()) {
                        val padded = ByteArray(FRAME_BYTES)
                        System.arraycopy(rem, 0, padded, 0, minOf(rem.size, FRAME_BYTES))
                        val state = if (!firstFrameQueued) {
                            firstFrameQueued = true
                            DoubaoImeProto.FRAME_FIRST
                        } else DoubaoImeProto.FRAME_MIDDLE
                        queueOrSend(taskFrame(padded, state, finish = false))
                    }
                    queueOrSend(taskFrame(ByteArray(FRAME_BYTES), DoubaoImeProto.FRAME_LAST, finish = true))
                    queueOrSend(
                        DoubaoImeProto.encodeRequest(
                            method = DoubaoImeProto.METHOD_FINISH_SESSION,
                            requestId = requestId,
                            token = token,
                        )
                    )
                }
            }
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                android.util.Log.w("DoubaoIme", "finish timeout")
                synchronized(lock) { socket?.cancel() }
                end(null, "等识别结果超时")
            }
            failure?.let { throw IllegalStateException(it) }
            return (text ?: latestTranscript).trim()
        }

        fun cancel() {
            synchronized(lock) {
                lastSent = true
                socket?.cancel()
            }
            end(null, "已取消")
        }

        private fun handleResult(json: String) {
            val root = try {
                JSONObject(json)
            } catch (e: Exception) {
                return
            }
            if (root.optJSONObject("extra")?.optBoolean("vad_start", false) == true) return
            val results = root.optJSONArray("results") ?: return
            var best: JSONObject? = null
            var bestStart = 0.0
            var bestEnd = 0.0
            var bestIndex = 0
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val t = item.optString("text")
                if (t.isEmpty()) continue
                val st = item.optDouble("start_time", 0.0)
                val en = item.optDouble("end_time", 0.0)
                val idx = item.optInt("index", 0)
                if (best == null || st > bestStart ||
                    (st == bestStart && (en > bestEnd || (en == bestEnd && idx >= bestIndex)))
                ) {
                    best = item
                    bestStart = st
                    bestEnd = en
                    bestIndex = idx
                }
            }
            val item = best ?: return
            val t = item.optString("text")
            if (t.isEmpty()) return
            android.util.Log.i("DoubaoIme", "result len=" + t.length + " interim=" + item.optBoolean("is_interim", true))
            latestTranscript = t
            onPartial(t)
            if (!item.optBoolean("is_interim", true)) finalCandidate = t
        }

        private fun startSessionPayload(): String {
            val extra = JSONObject().apply {
                put("app_name", "com.android.chrome")
                put("cell_compress_rate", 8)
                put("did", deviceId)
                put("enable_asr_threepass", true)
                put("enable_asr_twopass", true)
                put("input_mode", "tool")
                put("strong_ddc", true)
                put("use_twopass_retry", true)
                put("remove_space_between_han_num", true)
                put("remove_space_between_han_eng", true)
                put("enable_print_chinese", false)
                put("disable_user_words", false)
                put("context", buildContext())
            }
            return JSONObject().apply {
                put(
                    "audio_info",
                    JSONObject().apply {
                        put("channel", 1)
                        put("format", "raw")
                        put("sample_rate", SAMPLE_RATE)
                    }
                )
                put("enable_punctuation", true)
                put("enable_speech_rejection", false)
                put("extra", extra)
            }.toString()
        }

        private fun buildContext(): String {
            val info = JSONObject().apply {
                put("chat", JSONArray())
                put(
                    "ime_info",
                    JSONObject().apply {
                        put("app_apk_name", "com.android.chrome")
                        put("input_type", "")
                    }
                )
            }
            return java.util.Base64.getEncoder().encodeToString(info.toString().toByteArray(Charsets.UTF_8))
        }

        private val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                android.util.Log.i("DoubaoIme", "ws open")
                synchronized(lock) {
                    val frame = DoubaoImeProto.encodeRequest(
                        method = DoubaoImeProto.METHOD_START_TASK,
                        requestId = requestId,
                        token = token,
                    )
                    webSocket.send(frame.toByteString())
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val resp = try {
                    DoubaoImeProto.decodeResponse(bytes.toByteArray())
                } catch (e: Exception) {
                    return
                }
                synchronized(lock) {
                    if (ended.get()) return
                    when (resp.messageType) {
                        "TaskStarted" -> {
                            android.util.Log.i("DoubaoIme", "TaskStarted code=" + resp.statusCode + " " + resp.statusMessage)
                            if (resp.statusCode != 0L && resp.statusCode != DoubaoImeProto.STATUS_OK) {
                                end(null, "Task 失败：${resp.statusMessage}（${resp.statusCode}）", retryable = true)
                                return
                            }
                            val frame = DoubaoImeProto.encodeRequest(
                                method = DoubaoImeProto.METHOD_START_SESSION,
                                requestId = requestId,
                                token = token,
                                payload = startSessionPayload(),
                            )
                            webSocket.send(frame.toByteString())
                        }
                        "SessionStarted" -> {
                            android.util.Log.i("DoubaoIme", "SessionStarted code=" + resp.statusCode + " queued=" + queued.size)
                            if (resp.statusCode != 0L && resp.statusCode != DoubaoImeProto.STATUS_OK) {
                                end(null, "Session 失败：${resp.statusMessage}（${resp.statusCode}）", retryable = true)
                                return
                            }
                            sessionReady = true
                            for (frame in queued) {
                                if (!webSocket.send(frame.toByteString())) {
                                    queued.clear()
                                    end(null, "录音太长，发不出去")
                                    webSocket.cancel()
                                    return
                                }
                            }
                            queued.clear()
                        }
                        "SessionFinished" -> {
                            android.util.Log.i("DoubaoIme", "SessionFinished")
                            if (resp.resultJson.isNotEmpty()) handleResult(resp.resultJson)
                            end(finalCandidate ?: latestTranscript.ifEmpty { null }, null)
                        }
                        "TaskFailed", "SessionFailed" -> {
                            android.util.Log.w("DoubaoIme", resp.messageType + " " + resp.statusCode + " " + resp.statusMessage)
                            val msg = resp.statusMessage.ifBlank { "识别失败" }
                            end(null, "$msg（${resp.statusCode}）", retryable = !sessionReady)
                        }
                        else -> {
                            if (resp.resultJson.isNotEmpty()) handleResult(resp.resultJson)
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                android.util.Log.w("DoubaoIme", "ws failure: " + t.message, t)
                synchronized(lock) { connecting = false }
                end(null, "连接断开：${t.message ?: t.javaClass.simpleName}",
                    retryable = response != null || !sessionReady)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!ended.get()) end(null, "连接已关闭", retryable = !sessionReady)
            }
        }
    }
}
