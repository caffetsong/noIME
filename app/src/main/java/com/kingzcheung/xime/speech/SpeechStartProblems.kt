package com.kingzcheung.xime.speech

/**
 * 语音起不来时给用户看的话：说清是哪种原因、该去哪弄好，不再只说「启动语音引擎失败」
 * （11-25 用户：没下载就告诉人去下载，不知道咋失败的没法办）。
 *
 * 以 [OPEN_SETTINGS] 结尾的提示，键盘上点一下就打开 设置 → 语音转文本（模型下载、换模型都在那页）。
 */
internal object SpeechStartProblems {
    const val OPEN_SETTINGS = "前往设置"

    fun opensSettings(message: String): Boolean = message.trimEnd().endsWith(OPEN_SETTINGS)

    /** 选的模型没下载或没下载完（含两遍识别缺第二个模型）。 */
    fun modelMissing(languageName: String?): String =
        "${languageName.orEmpty()}语音模型还没下载（或没下载完），下载好才能说话。$OPEN_SETTINGS"

    /** 选的模型不认当前语言。 */
    fun languageUnsupported(languageName: String): String =
        "现在选的语音模型不支持${languageName}，换一个支持的模型。$OPEN_SETTINGS"

    /** 文件都在，加载时出错：多半是文件坏了或内存不够。 */
    fun loadFailed(detail: String?): String =
        "语音模型加载出错${detail?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()}，文件可能坏了，删掉重新下载这个模型。$OPEN_SETTINGS"

    /** 识别用的运行库没装上或这台手机加载不了。 */
    fun runtimeMissing(detail: String?): String =
        "语音识别运行库加载不了${detail?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()}，请重新安装 NoIME 再试；还不行请把手机型号反馈给我们"

    /** 绑不上语音进程：系统拦了后台启动。 */
    const val SERVICE_UNAVAILABLE = "语音服务没能启动：系统可能拦了 NoIME 在后台启动，请在手机设置里允许 NoIME 自启动、后台运行后再试"

    /** 语音进程加载模型时退出了：内存不够或模型文件坏了。 */
    const val PROCESS_DIED = "加载语音模型时进程意外退出。请关闭部分应用释放内存。若问题仍然存在，请重新下载语音模型。$OPEN_SETTINGS"

    /** 本地离线语音被关掉、又没有可用的在线接口。 */
    const val LOCAL_OFF = "本地语音已关闭，又没有能用的在线语音。$OPEN_SETTINGS"

    /** 按下话筒时没有能用的识别后端：本地模型没准备好，或选了在线又没配好。 */
    const val NOT_READY = "语音没能准备好：本地语音模型还没下载好，或在线语音没配置。$OPEN_SETTINGS"

    /** 原因没报上来时的兜底：仍然告诉人去哪查。 */
    const val UNKNOWN = "语音引擎启动失败。请重试，若问题仍然存在，请检查语音模型是否下载完整。$OPEN_SETTINGS"
}
