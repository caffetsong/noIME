package com.kingzcheung.xime.util

import java.io.IOException
import okhttp3.Interceptor

/** 系统不让联网：按「连不上」处理，不是程序出错。 */
internal class NetworkForbidden(cause: SecurityException) : IOException("没有联网权限", cause)

/**
 * 加在所有异步请求（enqueue、WebSocket、SSE）的客户端上。
 *
 * 系统或用户不让输入法联网时（部分系统可以按应用断网；离线版没有联网权限），解析域名抛的是 SecurityException。
 * OkHttp 的异步请求只认 IOException，别的异常会在它自己的线程上再抛一次，外面的 try 接不到，键盘整个退出。
 */
internal val networkPermissionGuard = Interceptor { chain ->
    try {
        chain.proceed(chain.request())
    } catch (denied: SecurityException) {
        throw NetworkForbidden(denied)
    }
}
