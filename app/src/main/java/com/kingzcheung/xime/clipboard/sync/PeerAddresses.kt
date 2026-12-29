package com.kingzcheung.xime.clipboard.sync

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

/**
 * 每台已配对设备用过的几个地址（最近连通的在前）。
 *
 * 配对记录里只有一个地址：电脑在家和公司之间来回带、网络又屏蔽自动发现（校园、公司 Wi-Fi 常见）时，
 * 换一处就连不上，只能重新扫码。现在当前地址连不上时，把这台设备以前连通过的地址挨个试一遍。
 *
 * 只记两种地址：真正连通过的（证书和钥匙都对上了），和扫码时电脑自己给出的。
 * 局域网广播里看到的地址谁都能发，不记进来，免得假地址把真的挤掉。
 * 组网软件（Tailscale、ZeroTier 等）的地址另放一份（[overlay]）：电脑开了「允许通过组网软件连接」才给，关了就忘掉，
 * 排在局域网地址后面试（#1234）。
 * 试地址不放宽信任：证书对不上，握手就断，钥匙不会发出去。
 */
internal class PeerAddresses(private val save: (String) -> Unit = {}) {
    private val known = LinkedHashMap<String, List<String>>()
    private val overlays = LinkedHashMap<String, List<String>>()

    fun load(text: String?) {
        known.clear()
        overlays.clear()
        if (text.isNullOrBlank()) return
        val json = JSONObject(text)
        for (id in json.keys()) {
            val array = json.optJSONArray(id) ?: continue
            put(id, (0 until array.length()).map { array.optString(it) })
        }
        val overlay = json.optJSONObject(OVERLAY) ?: return
        for (id in overlay.keys()) overlays[id] = overlayOrigins(overlay.optJSONArray(id)).ifEmpty { continue }
    }

    /** [origin] 刚刚连通：排到最前。组网地址不算进来，免得把局域网的挤掉、关了以后还留着。 */
    fun connected(id: String, origin: String) {
        if (!isOverlay(id, origin)) change(id, listOf(origin) + known[id].orEmpty())
    }

    /** 电脑这次报的组网地址（`/api/status` 的 `overlay`）；没有这一项（旧版电脑）或空的就忘掉以前的。 */
    fun overlay(id: String, origins: JSONArray?) {
        val valid = overlayOrigins(origins)
        if (valid == overlays[id].orEmpty()) return
        if (valid.isEmpty()) overlays.remove(id) else overlays[id] = valid
        save(encode())
    }

    /** 走的是组网地址：电脑推不过来，要靠手机去取。 */
    fun isOverlay(id: String, origin: String): Boolean = origin in overlays[id].orEmpty()

    /** 扫码时电脑给出的全部地址；没连过，排在连通过的后面。 */
    fun offered(id: String, origins: List<String>) = change(id, known[id].orEmpty() + origins)

    /** [current] 连不上时可以再试的地址。 */
    fun others(id: String, current: String): List<String> = (known[id].orEmpty() + overlays[id].orEmpty()).distinct().filter { it != current }

    /** 只留还配对着的设备。 */
    fun keep(ids: Set<String>) {
        val dropped = known.keys.retainAll(ids)
        if (overlays.keys.retainAll(ids) || dropped) save(encode())
    }

    private fun change(id: String, origins: List<String>) {
        val before = known[id]
        put(id, origins)
        if (known[id] != before) save(encode())
    }

    private fun put(id: String, origins: List<String>) {
        val valid = origins.filter { origin -> runCatching { WindowsPairingProtocol.localOrigin(origin) == origin }.getOrDefault(false) }
            .distinct().take(MAX_PER_DEVICE)
        if (valid.isEmpty()) known.remove(id) else known[id] = valid
    }

    private fun overlayOrigins(array: JSONArray?): List<String> = if (array == null) emptyList() else
        (0 until minOf(array.length(), 16)).map { array.optString(it) }
            .filter { origin -> runCatching { WindowsPairingProtocol.peerOrigin(origin) == origin }.getOrDefault(false) }
            .distinct().take(MAX_OVERLAY)

    // 组网地址放在一个对象里：以前的版本只读数组，会跳过它。
    private fun encode(): String = JSONObject().apply {
        known.forEach { (id, origins) -> put(id, JSONArray(origins)) }
        if (overlays.isNotEmpty()) put(OVERLAY, JSONObject().apply { overlays.forEach { (id, origins) -> put(id, JSONArray(origins)) } })
    }.toString()

    companion object {
        const val MAX_PER_DEVICE = 5
        const val MAX_OVERLAY = 4
        private const val OVERLAY = "overlay"

        /** 同时试 [origins]，返回排得最前的能用的那个；都不行返回 null。 */
        suspend fun firstReachable(origins: List<String>, reachable: suspend (String) -> Boolean): String? = coroutineScope {
            val tries = origins.map { origin -> origin to async { reachable(origin) } }
            tries.firstOrNull { it.second.await() }?.first.also { tries.forEach { it.second.cancel() } }
        }
    }
}
