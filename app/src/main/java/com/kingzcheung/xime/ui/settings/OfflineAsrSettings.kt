package com.kingzcheung.xime.ui.settings

/**
 * 离线语音设置支持状态。
 * 离线 ASR 已集成进主版本，始终支持。
 */
object OfflineAsrSettings {
    fun isSupported(): Boolean = true
}
