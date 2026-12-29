package com.kingzcheung.xime.clipboard.sync

/**
 * 记着当前设备上次查连接的结果，判断「刚刚重新连上」。
 *
 * 换网络（比如电脑改连手机热点）后，打开键盘那次拉取打的还是旧地址，必然失败；几秒后自动发现或以前的地址
 * 让它重新连上，这时要再拉一次，不然电脑在断开期间复制的那条要等下一次复制才跟着过来。
 */
internal class LinkWatch {
    private var link: Pair<String, String>? = null
    private var pending = false

    /** 要查一次连接了。 */
    fun asked() { pending = true }

    /** 查完了；true = 刚连上（之前不通、换了地址，或进程起来后第一次），该补拉一次。 */
    fun checked(id: String, origin: String, ok: Boolean): Boolean {
        pending = false
        val now = if (ok) id to origin else null
        val restored = now != null && now != link
        link = now
        return restored
    }

    /** 刚才推或拉没成：下一次查通就算重新连上。 */
    fun lost() { link = null }

    /** 停下来不查了；true = 还有一次没查完，下次打开键盘要补上。 */
    fun stopped(): Boolean = pending.also { pending = false }

    companion object {
        /**
         * 已配对的 [peer] 刚从 [remote] 连到本机：它现在就在这个地址上，端口不变。返回换好地址的记录，没换或地址不合规返回 null。
         * 手机自己开热点时系统不报换网络，自动发现也常常不通，电脑主动连过来是唯一的线索。证书指纹和钥匙照旧，不因此放宽。
         */
        fun movedTo(peer: WindowsPeer, remote: String): WindowsPeer? = runCatching {
            val address = remote.substringBefore('%')
            val host = if (address.contains(':')) "[$address]" else address
            val origin = WindowsPairingProtocol.localOrigin("https://$host:${java.net.URI(peer.origin).port}")
            if (origin == peer.origin) null else peer.copy(origin = origin)
        }.getOrNull()
    }
}
