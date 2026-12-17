package com.kingzcheung.xime.clipboard.sync.wetype

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 微信输入法互通的新身份与入组流程（对齐 wetype 仓库 docs §42/§43）：
 *
 *  冷启动（无账号、无官方 App）→ 新 uin + 会话 key
 *    └ 4814/31 提交 PC 微信输入法「关联设备」生成的 6 位匹配码 → 得到 bind_id
 *    └ 34 f7 → 42 → 34 f32 → 38 → 44 → 34 f1 → 组里能看到本机
 *
 * 这两步只会覆盖本机的 uin/key；dev_blob 与设备码沿用已存的，缺 dev_blob 时需要先导入一次。
 */
object WetypeSetup {
    /** 入组时上报的设备名：手机真实型号（Build.MODEL）。 */
    private fun deviceName(): String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"

    suspend fun coldStart(context: Context): Result<WetypeCredentials.Credential> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            if (WetypeCredentials.devBlob(app) == null) {
                throw IllegalStateException("缺少 dev_blob：先导入 dev_blob.bin（或旧凭证）")
            }
            val deviceCode = WetypeCredentials.deviceCode(app)
            val groupId = WetypeCredentials.groupId(app)
            val result = WetapHandshake.coldStart(deviceCode)
            WetypeCredentials.saveSession(app, result.uin, result.key, result.serverPub, groupId, deviceCode)
            WetypeCredentials.load(app) ?: throw IllegalStateException("保存新身份失败")
        }
    }

    suspend fun bindByCode(context: Context, code: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val trimmed = code.trim()
            if (!trimmed.matches(Regex("\\d{6}"))) throw IllegalArgumentException("匹配码是 6 位数字")
            val cred = WetypeCredentials.load(app)
                ?: throw IllegalStateException("还没有身份：先生成新身份或导入凭证")
            WetapApi.bindByCode(
                uin = cred.uin,
                key = cred.key,
                suffix = cred.suffix,
                devBlob = cred.devBlob,
                code = trimmed,
                groupId = cred.groupId,
                deviceName = deviceName(),
            )
        }
    }
}
