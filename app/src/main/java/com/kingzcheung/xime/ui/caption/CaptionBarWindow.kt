package com.kingzcheung.xime.ui.caption

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager

/**
 * Window placement of the subtitle bar over other apps, shared by the call caption service (its
 * accessibility window) and the playback capture service (an ordinary overlay window).
 *
 * Floating over a landscape video the bar is about seven tenths of the screen wide and centred
 * (悬浮字幕, 11-20), so it covers less of the picture; portrait and the call bar stay full width.
 */
internal object CaptionBarWindow {
    private const val LANDSCAPE_SHARE = .7f
    private const val PREFS = "caption_mode"
    private const val DEFAULT_FLOAT_Y_DP = 80f
    private const val DEFAULT_CALL_Y_DP = 120f
    private const val DEFAULT_BAR_HEIGHT_DP = 88f
    private const val TOP_SAFE_MARGIN_DP = 32f

    fun params(context: Context, type: Int, floating: Boolean): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = savedY(context, floating)
            horizontalMargin = 0.03f
            if (floating) fitWidth(context, this)
        }
    }

    /** Restores the last dragged vertical offset (px from bottom) for the current orientation, clamped to screen bounds. */
    fun savedY(context: Context, floating: Boolean, viewHeightPx: Int = 0): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = positionKey(context, floating)
        val fallbackDp = if (floating) DEFAULT_FLOAT_Y_DP else DEFAULT_CALL_Y_DP
        val savedDp = if (prefs.contains(key)) prefs.getFloat(key, fallbackDp) else fallbackDp
        return clampY(context, dpToPx(context, savedDp), viewHeightPx)
    }

    /** Persists the current vertical offset (px from bottom) for the active orientation and bar kind. */
    fun saveY(context: Context, floating: Boolean, yPx: Int, viewHeightPx: Int = 0) {
        val clampedPx = clampY(context, yPx, viewHeightPx)
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(positionKey(context, floating), clampedPx / density)
            .apply()
    }

    /** Applies a vertical drag delta (positive = down) and clamps inside the visible screen area. */
    fun dragBy(context: Context, params: WindowManager.LayoutParams, dy: Float, viewHeightPx: Int = 0): Int {
        val next = clampY(context, (params.y - dy).toInt(), viewHeightPx)
        params.y = next
        return next
    }

    /** Keeps the bar between the bottom edge (0) and below the top safe margin. */
    fun clampY(context: Context, yPx: Int, viewHeightPx: Int = 0): Int {
        val screenHeight = context.resources.displayMetrics.heightPixels
        if (screenHeight <= 0) return yPx.coerceAtLeast(0)
        val barHeight = if (viewHeightPx > 0) viewHeightPx else dpToPx(context, DEFAULT_BAR_HEIGHT_DP)
        val topMargin = dpToPx(context, TOP_SAFE_MARGIN_DP)
        val maxY = (screenHeight - barHeight - topMargin).coerceAtLeast(0)
        return yPx.coerceIn(0, maxY)
    }

    /** Width and remembered vertical position for the current orientation; returns whether layout changed. */
    fun fit(context: Context, params: WindowManager.LayoutParams, floating: Boolean = true, viewHeightPx: Int = 0): Boolean {
        val widthChanged = fitWidth(context, params)
        val restoredY = savedY(context, floating, viewHeightPx)
        val yChanged = params.y != restoredY
        params.y = restoredY
        return widthChanged || yChanged
    }

    private fun fitWidth(context: Context, params: WindowManager.LayoutParams): Boolean {
        if (params.width == WindowManager.LayoutParams.WRAP_CONTENT) return false // the quiet pill keeps its size
        val (width, margin) = widthFor(context)
        if (params.width == width && params.horizontalMargin == margin) return false
        params.width = width
        params.horizontalMargin = margin
        return true
    }

    /**
     * Nothing playing (悬浮字幕): the bar becomes a small pill at the bottom right, and the window shrinks
     * with it, so the rest of the row is the app's again (a wide see-through window still eats touches).
     */
    fun compact(context: Context, params: WindowManager.LayoutParams, on: Boolean) {
        if (on) {
            params.width = WindowManager.LayoutParams.WRAP_CONTENT
            params.gravity = Gravity.BOTTOM or Gravity.END
            params.horizontalMargin = 0f
            params.x = dpToPx(context, 12f)
        } else {
            val (width, margin) = widthFor(context)
            params.width = width
            params.horizontalMargin = margin
            params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            params.x = 0
        }
    }

    private fun positionKey(context: Context, floating: Boolean): String {
        val kind = if (floating) "float" else "call"
        val orient = if (isLandscape(context)) "land" else "port"
        return "bar_y_${kind}_${orient}"
    }

    private fun isLandscape(context: Context): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun dpToPx(context: Context, dp: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.resources.displayMetrics).toInt()

    private fun widthFor(context: Context): Pair<Int, Float> {
        return if (isLandscape(context)) (context.resources.displayMetrics.widthPixels * LANDSCAPE_SHARE).toInt() to 0f
            else WindowManager.LayoutParams.MATCH_PARENT to 0.03f
    }
}
