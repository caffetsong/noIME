package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.popup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.roundToInt

/**
 * 输入法窗口的子浮窗（拼音气泡、拼音小签用），代替 Compose 的 Popup（12-14）。
 *
 * 和 Popup 一样：TYPE_APPLICATION_PANEL 子窗口，挂在输入法窗口上，共用外层组合（CompositionLocal 照样往里传），
 * 位置由 [PopupPositionProvider] 按锚点（调用处的父布局在输入法窗口里的位置）算，坐标系、窗口尺寸取法都同 Popup。
 *
 * 和 Popup 不一样的只有两处：
 * 1. 不每帧轮询位置。Popup 只要还在组合里，就每个 vsync 跑一次 withInfiniteAnimationFrameNanos +
 *    pollForLocationOnScreenChange（防应用窗口被 adjustPan 平移）。12-14 平板 1.16.12 实测：拼音气泡在的时候主线程
 *    跟着 120 Hz 屏幕每帧醒一次，每键约 9.5 次空跑的 doFrame。输入法窗口全屏、不会被系统平移，锚点只随布局变，
 *    onGloballyPositioned 就够；位置、flags、透明度都只在真变了时才 updateViewLayout（Popup 每次都调）。
 * 2. 藏起来（[hidden]）时整窗透明度设 0：系统只把「整窗透明度 0 且不接触摸」的别家窗口当不存在，
 *    否则压在应用上会吃掉点在下面的触摸（安卓 12 起的触摸遮挡，logcat：`Untrusted touch due to occlusion by <包名>`，
 *    跟 targetSdk 无关；三星还会弹「未针对最新版本的 Android 进行优化」）。只画透明内容不算数。
 *
 * [flags] 是窗口 flags（不抢焦点、不接触摸等），原样用；父窗口带 FLAG_SECURE 时跟着带（同 Popup 默认）。
 * 不带 FLAG_LAYOUT_NO_LIMITS 时按 getWindowVisibleDisplayFrame 给窗口尺寸，带时按屏幕尺寸（同 Popup）。
 */
@Composable
internal fun ImeChildWindow(
    positionProvider: PopupPositionProvider,
    flags: Int,
    hidden: Boolean,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val layoutDirection = LocalLayoutDirection.current
    val parent = rememberCompositionContext()
    val currentContent by rememberUpdatedState(content)
    val window = remember(view) {
        ImeChildWindowView(view).apply {
            // 加窗口之前就带上 flags：不然头一下是可聚焦、接触摸的窗口，会抢走应用输入框的焦点。
            update(positionProvider, flags, hidden, layoutDirection)
            setContent(parent) {
                CompositionLocalProvider(LocalLayoutDirection provides parentLayoutDirection) {
                    Box(Modifier.semantics { popup() }
                        .onSizeChanged { contentSize = it; updatePosition() }
                        // 位置算出来之前不画，免得在左上角闪一下（同 Popup）。
                        .graphicsLayer { alpha = if (positioned) 1f else 0f }) {
                        currentContent()
                    }
                }
            }
        }
    }
    DisposableEffect(window) {
        window.show()
        onDispose { window.dismiss() }
    }
    SideEffect { window.update(positionProvider, flags, hidden, layoutDirection) }
    // 锚点：调用处的父布局在输入法窗口里的位置和大小（同 Popup 不嵌套时用 positionInWindow）。
    Layout(content = {}, modifier = Modifier.onGloballyPositioned { coordinates ->
        val anchor = coordinates.parentLayoutCoordinates ?: return@onGloballyPositioned
        val position = anchor.positionInWindow()
        window.updateAnchor(IntRect(IntOffset(position.x.roundToInt(), position.y.roundToInt()), anchor.size))
    }) { _, _ -> layout(0, 0) {} }
}

private class ImeChildWindowView(private val host: View) : AbstractComposeView(host.context) {
    private val windowManager = host.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val params = WindowManager.LayoutParams().apply {
        gravity = Gravity.START or Gravity.TOP
        type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
        width = WindowManager.LayoutParams.WRAP_CONTENT
        height = WindowManager.LayoutParams.WRAP_CONTENT
        format = PixelFormat.TRANSLUCENT
        title = "CyIME preedit"
    }
    private var content: @Composable () -> Unit by mutableStateOf({})
    private var positionProvider: PopupPositionProvider? = null
    private var anchor: IntRect? = null
    private var added = false
    private var pendingAttach: OnAttachStateChangeListener? = null
    private val frame = Rect()

    var parentLayoutDirection by mutableStateOf(LayoutDirection.Ltr)
    var contentSize: IntSize? = null
    var positioned by mutableStateOf(false)
        private set

    init {
        // 同一个输入法窗口里可能同时有好几块（拼音气泡、编辑条、键盘本身）：可保存状态的登记键按 view id 分，id 必须各不相同。
        id = View.generateViewId()
        setViewTreeLifecycleOwner(host.findViewTreeLifecycleOwner())
        setViewTreeViewModelStoreOwner(host.findViewTreeViewModelStoreOwner())
        setViewTreeSavedStateRegistryOwner(host.findViewTreeSavedStateRegistryOwner())
        // 同 Popup：给阴影留地方，内容自己画阴影。
        clipChildren = false
        elevation = 8f * host.resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRect(0, 0, view.width, view.height)
                outline.alpha = 0f
            }
        }
    }

    fun setContent(parent: CompositionContext, content: @Composable () -> Unit) {
        setParentCompositionContext(parent)
        this.content = content
    }

    @Composable
    override fun Content() {
        content()
    }

    override fun setLayoutDirection(layoutDirection: Int) {
        // 方向跟外层组合走（见 parentLayoutDirection），不跟系统给窗口的。
    }

    fun show() {
        if (added) return
        val token = host.applicationWindowToken
        if (token == null) {
            // 输入法窗口还没挂上：挂上再加（Popup 这时会直接抛 BadToken）。
            if (pendingAttach == null) pendingAttach = object : OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    host.removeOnAttachStateChangeListener(this)
                    pendingAttach = null
                    show()
                }
                override fun onViewDetachedFromWindow(v: View) {}
            }.also(host::addOnAttachStateChangeListener)
            return
        }
        params.token = token
        // 窗口刚好在收起时会说这个窗口已经没了（BadTokenException）：这次不显示，不让键盘退出。
        try { windowManager.addView(this, params) }
        catch (e: android.view.WindowManager.BadTokenException) {
            com.kingzcheung.xime.util.FileLogger.w("ImeChildWindow", "The keyboard window was gone")
            return
        }
        added = true
    }

    fun dismiss() {
        pendingAttach?.let(host::removeOnAttachStateChangeListener)
        pendingAttach = null
        disposeComposition()
        setViewTreeLifecycleOwner(null)
        if (added) {
            added = false
            runCatching { windowManager.removeViewImmediate(this) }
        }
    }

    fun update(provider: PopupPositionProvider, flags: Int, hidden: Boolean, direction: LayoutDirection) {
        parentLayoutDirection = direction
        var changed = false
        val nextFlags = withSecureFlag(flags)
        if (params.flags != nextFlags) { params.flags = nextFlags; changed = true }
        val alpha = if (hidden) 0f else 1f
        if (params.alpha != alpha) { params.alpha = alpha; changed = true }
        if (positionProvider !== provider) {
            positionProvider = provider
            if (place()) changed = true
        }
        if (changed) commit()
    }

    fun updateAnchor(bounds: IntRect) {
        if (anchor == bounds) return
        anchor = bounds
        updatePosition()
    }

    fun updatePosition() {
        if (place()) commit()
    }

    /** 按锚点和内容大小算位置，写进窗口参数；返回位置变没变。 */
    private fun place(): Boolean {
        val provider = positionProvider ?: return false
        val anchor = anchor ?: return false
        val size = contentSize ?: return false
        if (params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS == 0) host.getWindowVisibleDisplayFrame(frame)
        else host.resources.displayMetrics.let { frame.set(0, 0, it.widthPixels, it.heightPixels) }
        val offset = provider.calculatePosition(anchor, IntSize(frame.width(), frame.height()), parentLayoutDirection, size)
        positioned = true
        if (params.x == offset.x && params.y == offset.y) return false
        params.x = offset.x
        params.y = offset.y
        return true
    }

    private fun commit() {
        if (added && isAttachedToWindow) runCatching { windowManager.updateViewLayout(this, params) }
    }

    private fun withSecureFlag(flags: Int): Int {
        val parentFlags = (host.rootView.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
        return if (parentFlags and WindowManager.LayoutParams.FLAG_SECURE != 0) flags or WindowManager.LayoutParams.FLAG_SECURE
        else flags
    }
}
