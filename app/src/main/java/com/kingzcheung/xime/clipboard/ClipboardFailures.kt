package com.kingzcheung.xime.clipboard

import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen

/**
 * 剪贴板在后台读写库和图片。存储写满、读写出错、库坏了时，抛出来的异常以前没有人接，整个输入法进程跟着退出：
 * 每复制一次键盘就没一次，启动时就读不了的，键盘一弹出就退。现在只丢这一次操作、记进日志，打字不受影响。
 * 内存耗尽这类 [Error] 照旧往外抛。
 */
internal val clipboardFailures = CoroutineExceptionHandler { _, error ->
    if (error !is Exception) throw error
    FileLogger.e("Clipboard", "A clipboard operation failed; the keyboard goes on", error)
}

/** 一直看着库的那几条流：读出错时隔几秒再接着看，连着 [tries] 次都不行才停（下次启动再来）。 */
internal fun <T> Flow<T>.keepWatching(tries: Long = 5, pauseMs: Long = 2_000): Flow<T> = retryWhen { error, attempt ->
    if (error !is Exception || attempt >= tries) return@retryWhen false
    FileLogger.e("Clipboard", "Could not read the clipboard database; trying again", error)
    delay(pauseMs * (attempt + 1))
    true
}
