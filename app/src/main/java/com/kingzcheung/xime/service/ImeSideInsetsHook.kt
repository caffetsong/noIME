package com.kingzcheung.xime.service

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * 把 [ImeSideInsets] 写进键盘窗口报给系统的内边距左右两边（见 [imeSideInsets]）。
 *
 * InputMethodService 在窗口的 ViewTreeObserver 上挂了一个计算监听，只写 contentInsets.top / visibleInsets.top；
 * 这里在同一个观察者上再挂一个，只写 left / right，顶线和触摸区都不碰。
 * 监听接口和 InternalInsetsInfo 的字段是隐藏 API（@UnsupportedAppUsage，非 SDK 灰名单，反射可用）；
 * 哪一步拿不到就什么都不做，跟以前一样只报顶线。
 *
 * 两个监听谁先跑看挂上的先后：本监听先跑时用的是上一次算的值，跑完检查一次，跟最新的不一样就再排一次布局。
 */
internal class ImeSideInsetsHook(
    private val wanted: () -> ImeSideInsets,
    private val computeSeq: () -> Int,
) {
    private class Api(
        val listenerClass: Class<*>,
        val add: Method,
        val remove: Method,
        val content: Field,
        val visible: Field,
    )

    private var installedOn: ViewTreeObserver? = null
    private var listener: Any? = null
    private var host: View? = null
    private var lastSeq = Int.MIN_VALUE
    private var recheckPosted = false

    /** 上一次真正写进去的左右值。 */
    var applied: ImeSideInsets = ImeSideInsets.NONE
        private set

    /** 窗口已挂上（attach）后调用；同一个观察者只挂一次。 */
    fun install(decor: View) {
        if (!decor.isAttachedToWindow) return
        val observer = decor.viewTreeObserver
        if (!observer.isAlive || installedOn === observer) return
        val api = reflected ?: return
        runCatching {
            installedOn?.takeIf { it.isAlive }?.let { old -> listener?.let { api.remove.invoke(old, it) } }
            val l = listener ?: newListener(api).also { listener = it }
            api.add.invoke(observer, l)
            installedOn = observer
            host = decor
            decor.requestLayout()
        }.onFailure { installedOn = null }
    }

    fun uninstall() {
        val api = reflected ?: return
        runCatching { installedOn?.takeIf { it.isAlive }?.let { o -> listener?.let { api.remove.invoke(o, it) } } }
        installedOn = null
        host = null
        applied = ImeSideInsets.NONE
    }

    private fun newListener(api: Api): Any = Proxy.newProxyInstance(
        api.listenerClass.classLoader, arrayOf(api.listenerClass),
        InvocationHandler { self, method, args ->
            when (method.name) {
                "onComputeInternalInsets" -> { args?.getOrNull(0)?.let { write(api, it) }; null }
                "equals" -> self === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "ImeSideInsetsHook"
                else -> null
            }
        },
    )

    private fun write(api: Api, info: Any) {
        val seq = computeSeq()
        // 上次写完以后输入法还没重新算过：这一轮是本监听先跑，用的是旧值。
        val stale = seq == lastSeq
        lastSeq = seq
        val sides = wanted()
        runCatching {
            (api.content.get(info) as? Rect)?.let { it.left = sides.left; it.right = sides.right }
            (api.visible.get(info) as? Rect)?.let { it.left = sides.left; it.right = sides.right }
            applied = sides
        }
        if (stale && !recheckPosted) {
            val view = host ?: return
            recheckPosted = true
            view.post {
                recheckPosted = false
                if (wanted() != applied) view.requestLayout()
            }
        }
    }

    private companion object {
        val reflected: Api? by lazy {
            runCatching {
                val listenerClass = Class.forName("android.view.ViewTreeObserver\$OnComputeInternalInsetsListener")
                val infoClass = Class.forName("android.view.ViewTreeObserver\$InternalInsetsInfo")
                Api(
                    listenerClass,
                    ViewTreeObserver::class.java.getMethod("addOnComputeInternalInsetsListener", listenerClass),
                    ViewTreeObserver::class.java.getMethod("removeOnComputeInternalInsetsListener", listenerClass),
                    infoClass.getField("contentInsets"),
                    infoClass.getField("visibleInsets"),
                )
            }.getOrNull()
        }
    }
}
