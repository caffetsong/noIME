package com.kingzcheung.xime.service

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.compose.ui.unit.IntOffset
import com.kingzcheung.xime.util.FileLogger
import com.kingzcheung.xime.ui.theme.SamsungWindowBlur
import java.util.function.Consumer
import com.kingzcheung.xime.platform.AndroidPlatform

/**
 * A non-interactive blur surface behind the IME, bounded by the visible keyboard card.
 *
 * Window background blur uses the whole DecorView bounds; a smaller drawable outline only
 * changes its corner radius. A sized TYPE_APPLICATION_MEDIA child supplies the correct bounds
 * without changing the full-screen IME host, its insets, or its touch region. Android composes
 * this child below its parent, so the keyboard's text and keys never enter the blur.
 *
 * Android and optional One UI window blur operate on the live background. No app screenshot,
 * frozen bitmap, hidden-API exemption or global setting is used.
 *
 * A popup over the keyboard (language menu) passes TYPE_APPLICATION_PANEL instead: that child sits
 * above the keyboard, so the keys beneath the popup are blurred too. Add it before the popup window;
 * panels of the same type stack in the order they are added.
 */
@MainThread
internal class ImeGlassBlurWindow(
    private val context: Context,
    private val role: String = "keyboard",
    private val windowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
    /**
     * Where the view that measured [setRegion] bounds sits in the IME window now. The IME window can
     * grow or shrink at the top (status bar shown/hidden) while the keyboard stays put on screen:
     * the keyboard's window-space y changes but Compose sends no position callback, and the blur
     * stayed at the old y, over the app above the keyboard (user 11-03). Null keeps bounds as given.
     */
    private val anchorOrigin: () -> IntOffset? = { null },
    private val parentDecor: () -> View?,
) {
    private var enabled = false
    private var visible = false
    private var disposed = false
    private var blurRadiusPx = 0
    private var cornerRadiusPx = 0f
    private var cornerRadiiPx: FloatArray? = null
    private var region: Rect? = null
    private var regionMeasuredAt: IntOffset? = null
    private var dialog: Dialog? = null
    private var background: GradientDrawable? = null
    private var boundToken: IBinder? = null
    private var failedToken: IBinder? = null
    private var appliedRegion: Rect? = null
    private var appliedBlurRadius = -1
    private var appliedCornerRadius = -1f
    private var appliedCornerRadii: FloatArray? = null
    private var appliedSamsungBlur = false
    private var opacity = 1f
    private var appliedOpacity = -1f
    private var observedParent: View? = null
    private var availabilityManager: WindowManager? = null
    private var availabilityListener: Consumer<Boolean>? = null
    private var availabilityGeneration = 0
    private var registeringAvailability = false
    private var availabilityRegistrationFailed = false
    private var blurAvailable = false
    /** 键盘收着：窗口留着、内容设成 GONE（系统收回它的画面缓冲），下次弹出直接用，不再整个重建。 */
    private var parked = false

    private val parentAttachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = refresh()
        override fun onViewDetachedFromWindow(view: View) {
            removeWindow()
            failedToken = null
        }
    }
    private val parentLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        refresh()
    }

    /**
     * The rectangle is in the parent IME window's coordinates, as returned by positionInWindow.
     * [measuredAt] is [anchorOrigin] when those coordinates were measured; the window follows the
     * anchor from there on every parent layout.
     */
    fun setRegion(bounds: Rect?, measuredAt: IntOffset? = null) {
        val next = bounds?.takeUnless { it.isEmpty }?.let(::Rect)
        if (region == next && regionMeasuredAt == measuredAt) return
        region = next
        regionMeasuredAt = measuredAt
        refresh()
    }

    /**
     * Radius values are physical pixels. When [cornerRadiiPx] (8 floats: `[tl,tl, tr,tr, br,br, bl,bl]`)
     * is supplied, the outline clips each corner independently (e.g. square bottom corners flush with CandidateBar).
     */
    fun configure(enabled: Boolean, blurRadiusPx: Int, cornerRadiusPx: Float = 0f, cornerRadiiPx: FloatArray? = null) {
        val radius = blurRadiusPx.coerceAtLeast(0)
        val corner = cornerRadiusPx.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        val radii = cornerRadiiPx?.takeIf { it.size == 8 }?.let { src ->
            FloatArray(8) { i -> src[i].takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f }
        }
        if (this.enabled == enabled && this.blurRadiusPx == radius && this.cornerRadiusPx == corner &&
            this.cornerRadiiPx.contentEquals(radii)) return
        if (this.enabled != enabled) failedToken = null
        this.enabled = enabled
        this.blurRadiusPx = radius
        this.cornerRadiusPx = corner
        this.cornerRadiiPx = radii
        refresh()
    }

    /** Whole-keyboard opacity fades the blur with the keys, so lowering it reveals sharp host text. */
    fun setOpacity(alpha: Float) {
        val next = alpha.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        if (opacity == next) return
        opacity = next
        refresh()
    }

    fun setVisible(visible: Boolean) {
        if (this.visible != visible) failedToken = null
        this.visible = visible
        refresh()
    }

    /** Call after a parent-window replacement or show; repeated unchanged calls do no relayout. */
    fun refresh() {
        if (disposed || !AndroidPlatform.windowBlur || !enabled || blurRadiusPx == 0) {
            stopObservingAvailability()
            observeParent(null)
            removeWindow()
            return
        }
        if (!visible) {
            // 12-13 平板实测：每次收起都拆掉、弹出再新建这块窗口（Dialog、DecorView、画面队列全来一遍），
            // 30 分钟切 120 次应用，每次切换 CyIME 约 145 ms CPU，另外每次多出约 1.6 MB 大对象垃圾。
            // 只藏不拆：同一个输入法窗口下次弹出接着用；输入法窗口换了、被拆了（下面的 detach 监听）才真拆。
            park()
            return
        }
        observeAvailability()
        if (!blurAvailable && !SamsungWindowBlur.usableFor(context)) {
            observeParent(null)
            removeWindow()
            return
        }
        val parent = parentDecor()
        observeParent(parent)
        val token = parent?.windowToken
        val bounds = region?.let { measured ->
            val shift = blurAnchorShift(regionMeasuredAt, anchorOrigin())
            if (shift == IntOffset.Zero) measured else Rect(measured).apply { offset(shift.x, shift.y) }
        }
        if (parent == null || !parent.isAttachedToWindow || token == null || bounds == null) {
            removeWindow()
            return
        }
        if (token == failedToken) return
        if (dialog != null && boundToken != token) removeWindow()

        // A media child is positioned in its attached parent's frame. Compose already reports
        // that window-local space; adding the parent's screen origin here applies it twice.
        try {
            val current = dialog ?: createWindow(parent, token).also {
                dialog = it
                boundToken = token
            }
            val window = current.window ?: return
            updateWindow(window, bounds)
            if (parked) {
                window.decorView.visibility = View.VISIBLE
                parked = false
            }
            if (!current.isShowing) {
                current.show()
                FileLogger.i(TAG, "Keyboard blur child shown: role=$role, parentBounds=${bounds.toShortString()}, radius=$blurRadiusPx")
            }
        } catch (error: RuntimeException) {
            failedToken = token
            removeWindow()
            FileLogger.w(TAG, "Keyboard blur unavailable; retaining live transparency", error)
        }
    }

    /** 收起时把窗口藏起来（不拆）。没有窗口、或它属于已经没了的输入法窗口时照旧拆掉。 */
    private fun park() {
        val current = dialog ?: return
        val parent = parentDecor()
        if (parent == null || !parent.isAttachedToWindow || parent.windowToken != boundToken) {
            removeWindow()
            return
        }
        if (parked) return
        observeParent(parent)
        current.window?.decorView?.visibility = View.GONE
        parked = true
    }

    fun dispose() {
        disposed = true
        visible = false
        stopObservingAvailability()
        observeParent(null)
        removeWindow()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun observeAvailability() {
        if (availabilityListener != null || availabilityRegistrationFailed) return
        registeringAvailability = true
        try {
            val manager = checkNotNull(context.getSystemService(WindowManager::class.java))
            val generation = ++availabilityGeneration
            val listener = Consumer<Boolean> { available ->
                // A queued callback from a removed listener must not recreate a hidden window.
                if (generation != availabilityGeneration || disposed) return@Consumer
                val changed = blurAvailable != available
                blurAvailable = available
                if (available && changed) failedToken = null
                // Registration can invoke the initial callback synchronously. The outer refresh
                // consumes that value; another refresh here would register/create recursively.
                if (changed && !registeringAvailability) refresh()
            }
            availabilityManager = manager
            availabilityListener = listener
            // Query once per visible/enabled lifecycle; pointer updates use the cached value.
            blurAvailable = manager.isCrossWindowBlurEnabled
            manager.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        } catch (error: RuntimeException) {
            stopObservingAvailability()
            // Avoid retrying a rejected registration on every position/layout update.
            availabilityRegistrationFailed = true
            FileLogger.w(TAG, "Unable to observe keyboard blur; retaining live transparency", error)
        } finally {
            registeringAvailability = false
        }
    }

    private fun stopObservingAvailability() {
        val manager = availabilityManager
        val listener = availabilityListener
        availabilityManager = null
        availabilityListener = null
        availabilityGeneration++
        blurAvailable = false
        availabilityRegistrationFailed = false
        if (AndroidPlatform.windowBlur && manager != null && listener != null) {
            try {
                manager.removeCrossWindowBlurEnabledListener(listener)
            } catch (error: RuntimeException) {
                FileLogger.w(TAG, "Unable to remove keyboard blur availability listener", error)
            }
        }
    }
    private fun observeParent(parent: View?) {
        if (observedParent === parent) return
        observedParent?.removeOnAttachStateChangeListener(parentAttachListener)
        observedParent?.removeOnLayoutChangeListener(parentLayoutListener)
        observedParent = parent
        parent?.addOnAttachStateChangeListener(parentAttachListener)
        parent?.addOnLayoutChangeListener(parentLayoutListener)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun createWindow(parent: View, token: IBinder): Dialog {
        // This public platform theme is floating, translucent, titleless and does not dim.
        val windowContext = parent.display?.let(context::createDisplayContext) ?: context
        val child = Dialog(windowContext, android.R.style.Theme_InputMethod)
        child.setCancelable(false)
        child.setCanceledOnTouchOutside(false)
        val window = checkNotNull(child.window)
        window.requestFeature(Window.FEATURE_NO_TITLE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.TRANSPARENT)
        }
        window.setBackgroundDrawable(background)
        window.setDecorFitsSystemWindows(false)
        window.setDimAmount(0f)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply {
            type = windowType
            this.token = token
            gravity = Gravity.TOP or Gravity.LEFT
            flags = (flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED) and
                (WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN).inv()
            format = PixelFormat.TRANSLUCENT
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
            setTitle("NoIME keyboard blur: $role")
        }
        window.decorView.setPadding(0, 0, 0, 0)
        window.decorView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        window.setContentView(View(windowContext))
        // Decor inflation can restore the theme animation when the prior value was zero.
        window.setWindowAnimations(0)
        return child
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun updateWindow(window: Window, bounds: Rect) {
        if (appliedRegion != bounds) {
            window.attributes = window.attributes.apply {
                x = bounds.left
                y = bounds.top
                width = bounds.width()
                height = bounds.height()
            }
            appliedRegion = Rect(bounds)
        }
        if (appliedOpacity != opacity) {
            window.attributes = window.attributes.apply { alpha = opacity }
            appliedOpacity = opacity
        }
        val maxCorner = minOf(bounds.width(), bounds.height()) / 2f
        val corner = cornerRadiusPx.coerceAtMost(maxCorner)
        val clampedRadii = cornerRadiiPx?.let { src -> FloatArray(8) { i -> src[i].coerceAtMost(maxCorner) } }
        val useSamsung = !blurAvailable && SamsungWindowBlur.usableFor(context)
        val effectiveCorner = if (useSamsung) corner else aospBlurCornerRadius(corner, clampedRadii)
        val effectiveRadii = if (useSamsung) clampedRadii else null
        val cornerChanged = appliedCornerRadius != effectiveCorner || !appliedCornerRadii.contentEquals(effectiveRadii)
        if (cornerChanged) {
            if (effectiveRadii != null) {
                background?.cornerRadii = effectiveRadii
            } else {
                // Standard Android Window.setBackgroundBlurRadius reads Outline.getRadius() from
                // DecorView's background drawable. GradientDrawable.cornerRadii puts Outline into
                // MODE_PATH (getRadius() == -1), causing DecorView to drop blur corners to 0 (sharp
                // rectangle). Assigning uniform cornerRadius clears mRadiusArray and keeps MODE_ROUND_RECT.
                background?.cornerRadius = effectiveCorner
            }
            window.decorView.invalidateOutline()
            window.decorView.invalidate()
            appliedCornerRadius = effectiveCorner
            appliedCornerRadii = effectiveRadii
        }
        if (appliedBlurRadius != blurRadiusPx || appliedSamsungBlur != useSamsung ||
            (useSamsung && cornerChanged)) {
            // DecorView itself listens for cross-window blur availability changes and switches
            // to radius zero when the device disables blur, preserving the transparent fallback.
            if (useSamsung) {
                window.setBackgroundBlurRadius(0)
                check(SamsungWindowBlur.apply(window.decorView, blurRadiusPx, corner, clampedRadii)) { "One UI window blur rejected" }
            } else {
                if (appliedSamsungBlur) SamsungWindowBlur.clear(window.decorView)
                window.setBackgroundBlurRadius(blurRadiusPx)
            }
            appliedSamsungBlur = useSamsung
            appliedBlurRadius = blurRadiusPx
        }
    }

    private fun removeWindow() {
        val previous = dialog
        dialog = null
        background = null
        boundToken = null
        appliedRegion = null
        appliedBlurRadius = -1
        appliedCornerRadius = -1f
        appliedCornerRadii = null
        appliedOpacity = -1f
        parked = false
        if (previous != null) {
            if (appliedSamsungBlur) previous.window?.decorView?.let(SamsungWindowBlur::clear)
            try {
                if (AndroidPlatform.windowBlur) previous.window?.setBackgroundBlurRadius(0)
            } catch (error: RuntimeException) {
                FileLogger.w(TAG, "Unable to clear detached keyboard blur", error)
            }
            try {
                previous.dismiss()
            } catch (error: RuntimeException) {
                FileLogger.w(TAG, "Unable to dismiss detached keyboard blur", error)
            }
        }
        appliedSamsungBlur = false
    }

    private companion object {
        const val TAG = "ImeGlassBlurWindow"
    }
}

/** How far the measuring view moved inside the IME window since the region was measured. */
internal fun blurAnchorShift(measuredAt: IntOffset?, now: IntOffset?): IntOffset =
    if (measuredAt == null || now == null) IntOffset.Zero else now - measuredAt

/**
 * Uniform corner radius for Android's standard `Window.setBackgroundBlurRadius`, which only reads
 * `Outline.MODE_ROUND_RECT` (`GradientDrawable.cornerRadius`). Using the maximum requested corner
 * radius ensures blur never leaks past any rounded keyboard corner as a sharp rectangle (#1053).
 */
internal fun aospBlurCornerRadius(cornerRadiusPx: Float, cornerRadiiPx: FloatArray?): Float {
    if (cornerRadiiPx == null || cornerRadiiPx.size < 8) {
        return cornerRadiusPx.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    }
    var maxRadius = 0f
    for (i in 0 until 8) {
        val v = cornerRadiiPx[i]
        if (v.isFinite() && v > maxRadius) maxRadius = v
    }
    return maxRadius
}

/**
 * When a fixed keyboard has square bottom corners and sits flush above an equal-width navigation
 * strip, merging both into one blur rect removes the separate bottom blur layer and boundary seam.
 */
internal fun mergeFlushNavigationBlur(
    card: Rect,
    cardOrigin: IntOffset?,
    nav: Rect?,
    navOrigin: IntOffset?,
): Rect? {
    if (nav == null || nav.isEmpty || card.isEmpty) return null
    val merged = mergeFlushNavigationBlur(
        androidx.compose.ui.unit.IntRect(card.left, card.top, card.right, card.bottom),
        cardOrigin,
        androidx.compose.ui.unit.IntRect(nav.left, nav.top, nav.right, nav.bottom),
        navOrigin,
    ) ?: return null
    return Rect(merged.left, merged.top, merged.right, merged.bottom)
}

internal fun mergeFlushNavigationBlur(
    card: androidx.compose.ui.unit.IntRect,
    cardOrigin: IntOffset?,
    nav: androidx.compose.ui.unit.IntRect?,
    navOrigin: IntOffset?,
): androidx.compose.ui.unit.IntRect? {
    if (nav == null || nav.isEmpty || card.isEmpty) return null
    val shift = blurAnchorShift(navOrigin, cardOrigin)
    val navLeft = nav.left + shift.x
    val navTop = nav.top + shift.y
    val navRight = nav.right + shift.x
    val navBottom = nav.bottom + shift.y
    if (kotlin.math.abs(navLeft - card.left) > 2 ||
        kotlin.math.abs(navRight - card.right) > 2 ||
        kotlin.math.abs(navTop - card.bottom) > 2 ||
        navBottom <= card.bottom
    ) return null
    return androidx.compose.ui.unit.IntRect(card.left, card.top, card.right, navBottom)
}
