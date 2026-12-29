package com.kingzcheung.xime.tts

/**
 * 输入法里唯一的「把文字读出来」的口。
 *
 * 剪贴板、翻译、回复、自动调用方都只拿这个接口，不各自去碰系统朗读引擎：
 * 谁先谁后、谁能打断谁、什么字不能读、自动调用方读多少，都在 [SpeechHub] 里统一定，用的地方不用管。
 * 进程里只有一个实现（[AppSpeech] 建一次），所以不会两处同时出声。
 */
interface Speaker {
    /** 读一段字。马上返回：开始读了（或排上队了）给 [SpeechResult.Started]，不读给 [SpeechResult.Refused]。 */
    fun speak(request: SpeechRequest): SpeechResult

    /** 停下。[source] 为 null 停掉全部；否则只停这个来源正在读的和排着的。 */
    fun stop(source: SpeechSource? = null)

    /** 现在正在读的是谁（没在读为 null）。只给来源和调用方自己的标记，不给原文。 */
    val speaking: SpeechNow?

    /** 听开始、读完、被停、出错、被拒这些事。关掉返回的对象就不再听。事件里没有原文。 */
    fun listen(listener: SpeechListener): AutoCloseable
}

/**
 * 一次朗读请求。
 *
 * @param language BCP-47 语言（"zh"、"ja"、"en-US"…）；null 按文字自动判断（中、日、韩、英），判断不出交给引擎默认语言。
 *   引擎没有这种语言的离线语音时，由引擎退回默认语音，不会去下载。
 * @param sensitive 密码框、密码记录这类字：一律不读。调用方知道是敏感的就必须填 true。
 * @param queue false（默认）：顶掉正在读的，马上读这段；true：排在后面。自动调用方永远不会顶掉用户自己点的朗读，见 [SpeechHub]。
 * @param tag 调用方自己的标记（比如剪贴板记录的 key），只在内存里用来认出「正在读的是哪一条」，不记账、不进日志。
 */
data class SpeechRequest(
    val text: String,
    val source: SpeechSource,
    val language: String? = null,
    val sensitive: Boolean = false,
    val queue: Boolean = false,
    val tag: String? = null,
) {
    // 原文不进 toString，免得哪里顺手打日志把字打出去。
    override fun toString(): String =
        "SpeechRequest(${text.length} 字, source=$source, language=$language, sensitive=$sensitive, queue=$queue)"
}

/**
 * 谁在要求朗读。[byUser] = 用户亲手点的（剪贴板长按「朗读」、翻译面板的朗读按钮…）；
 * false = 自动调用方（不是用户亲手点的），受次数和字数限制，也不能打断用户点的朗读。
 */
enum class SpeechSource(val label: String, val byUser: Boolean) {
    CLIPBOARD("剪贴板", true),
    TRANSLATE("翻译", true),
    REPLY("回复", true),
    OTHER("其他", true),
    AUTOMATION("自动调用方", false),
}

enum class SpeechRefusal(val message: String) {
    EMPTY("没有能读的字"),
    SENSITIVE("密码之类的内容不朗读"),
    TOO_LONG("内容太长，不朗读"),
    RATE_LIMITED("朗读太频繁，稍后再试"),
    NO_ENGINE("手机上没有可用的朗读引擎"),
}

sealed interface SpeechResult {
    data class Started(val handle: SpeechHandle) : SpeechResult
    data class Refused(val reason: SpeechRefusal) : SpeechResult
}

/** 一次已经接下的朗读。[stop] 只停这一次（正在读就停，排着队就撤掉）。 */
interface SpeechHandle {
    val source: SpeechSource
    val tag: String?
    /** 还在读或还排着队。 */
    val active: Boolean
    fun stop()
}

/** 正在读的是谁。 */
data class SpeechNow(val source: SpeechSource, val tag: String?)

enum class SpeechEventKind { STARTED, FINISHED, STOPPED, FAILED, REFUSED }

/**
 * 朗读的一件事。故意没有原文这一栏：记账、日志、界面拿到的只有来源、字数和结果。
 * [refusal] 在 REFUSED 时是拒的理由，FAILED 时可能是 [SpeechRefusal.NO_ENGINE]（引擎中途没了）。
 */
data class SpeechEvent(
    val kind: SpeechEventKind,
    val source: SpeechSource,
    val tag: String?,
    val chars: Int,
    val refusal: SpeechRefusal? = null,
)

fun interface SpeechListener {
    fun onSpeech(event: SpeechEvent)
}
