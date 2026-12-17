package com.kingzcheung.xime.clipboard.sync.wetype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 真实服务端联调（凭证文件存在时才跑）：
 * 冷启动无账号生成新 uin → 二次握手 → 用新身份打 /api_v2 4814/34（未入组也应 200）。
 */
class WetapColdStartLiveTest {
    @Test
    fun coldStartCreatesNewUin() {
        val csFile = File(System.getenv("WETYPE_COLD_START_FILE") ?: "E:/kaifa/wetype/out/cold_start.json")
        val blobFile = File(System.getenv("WETYPE_BLOB_FILE") ?: "E:/kaifa/wetype/out/dev_blob.bin")
        assumeTrue("缺少凭证文件，跳过", csFile.exists() && blobFile.exists())
        val json = csFile.readText()
        val deviceCode = Regex("\"device_code\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?: WetapHandshake.DEFAULT_DEVICE_CODE
        val blob = blobFile.readBytes()

        val result = WetapHandshake.coldStart(deviceCode)
        assertTrue(result.uin > 0)
        assertEquals(32, result.key.length)

        // 未入组的新 uin 也能通过鉴权（服务端返回 200，只是组信息为空）。
        WetapApi.fetchText(result.uin, result.key, result.key.takeLast(4), blob)
        println("LIVE coldStart uin=${result.uin}")
    }
}
