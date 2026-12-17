package com.kingzcheung.xime.clipboard.sync.wetype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 真实服务端联调（不在仓库里的凭证文件存在时才跑）：
 * 自举握手 → 新会话 → /api_v2 4814/34 拉组信息。
 * 凭证路径用环境变量 WETYPE_KEY_FILE / WETYPE_BLOB_FILE 指定，缺省用本机 wetype 仓库的 out/。
 */
class WetapHandshakeLiveTest {
    @Test
    fun handshakeThenFetchClipboard() {
        val keyFile = File(System.getenv("WETYPE_KEY_FILE") ?: "E:/kaifa/wetype/out/cur_key.json")
        val blobFile = File(System.getenv("WETYPE_BLOB_FILE") ?: "E:/kaifa/wetype/out/dev_blob.bin")
        assumeTrue("缺少凭证文件，跳过", keyFile.exists() && blobFile.exists())
        val json = keyFile.readText()
        val uin = Regex("\"uin\"\\s*:\\s*\"?(\\d+)").find(json)!!.groupValues[1].toLong()
        val blob = blobFile.readBytes()

        val session = WetapHandshake.handshake(uin)
        assertEquals(32, session.key.length)
        assertNotNull(session.serverPub)

        val text = WetapApi.fetchText(uin, session.key, session.key.takeLast(4), blob)
        println("LIVE fetch len=${text?.length ?: -1}")
    }
}
