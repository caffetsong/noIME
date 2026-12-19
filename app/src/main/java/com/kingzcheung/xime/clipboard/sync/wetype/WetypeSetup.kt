package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 微信输入法互通的新身份与入组流程（协议移植自 mkdir700/wx-ime-sdk）：
 *
 *  生成新身份：本地做 secp128r1 长期密钥 + SDK 格式设备码 → /oauth_pubkey_v2 → /gen_uin_v2 拿新 uin
 *    └ 在 PC 微信输入法「关联设备」出 6 位匹配码 → cmd31 提交 → 轮询 cmd38 直到配对上
 */
object WetypeSetup {
    /** 上报的设备名：手机真实型号（Build.MODEL）。 */
    private fun deviceName(): String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"

    suspend fun coldStart(context: Context): Result<WetypeCredentials.Credential> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val identity = WetypeCredentials.newIdentity(app, deviceName())
            WetypeCredentials.saveIdentity(app, identity)
            try {
                WxClient(app).register()
            } catch (e: Exception) {
                WetypeCredentials.clear(app)
                throw e
            }
            WetypeCredentials.load(app) ?: throw IllegalStateException("保存新身份失败")
        }
    }

    suspend fun bindByCode(context: Context, code: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            WxClient(context.applicationContext).join(code)
            Unit
        }
    }
}
