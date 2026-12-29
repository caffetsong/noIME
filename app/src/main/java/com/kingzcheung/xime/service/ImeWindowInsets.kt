package com.kingzcheung.xime.service

import android.content.Context
import android.util.Log
import android.view.Window
import android.view.WindowInsets
import android.view.View
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.doOnPreDraw
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlin.math.roundToInt
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.platform.DeviceVendor

private const val INSETS_TAG = "ImeWindowInsets"
private val imeRomLabel by lazy { AndroidPlatform.rom?.label }

/** 只给固定键盘卡片正下方兜底。窗口其余位置必须透明，窄键盘两侧也不能挡住应用。 */
internal class ImeNavigationUnderlay : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint()
    var color: Int
        get() = paint.color
        set(value) { paint.color = value; invalidateSelf() }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }

    private var card: android.graphics.Rect? = null

    fun setCard(value: android.graphics.Rect?) {
        if (card == value) return
        val prev = card
        val bottomChanged = prev == null || value == null ||
            prev.left != value.left || prev.right != value.right || prev.bottom != value.bottom
        card = value?.let { android.graphics.Rect(it) }
        // draw() 只画卡片底边以下的导航区兜底，竖向拖动改变 top 时不必每帧重绘整个 DecorView 背景。
        if (bottomChanged) invalidateSelf()
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val area = card ?: return
        if (area.isEmpty || area.bottom <= bounds.top || area.bottom >= bounds.bottom) return
        canvas.drawRect(area.left.toFloat(), area.bottom.toFloat(), area.right.toFloat(), bounds.bottom.toFloat(), paint)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** 获取导航栏高度（dp）。 */
internal fun tryGetNavBarHeightDp(context: Context, imeWindow: Window?): Int {
    return try {
        if (AndroidPlatform.windowInsetTypes) {
            val decorView = imeWindow?.decorView
            if (decorView != null) {
                val insets = decorView.rootWindowInsets
                if (insets != null) {
                    val px = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.navigationBars()
                    ).bottom
                    val dp = (px / context.resources.displayMetrics.density).roundToInt()
                    return dp
                }
            }
        }
        val resId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val dp = if (resId > 0) (context.resources.getDimensionPixelSize(resId) / context.resources.displayMetrics.density).roundToInt() else 0
        return dp
    } catch (e: Exception) {
        Log.w(INSETS_TAG, "NavBar: error", e)
        0
    }
}

/** 获取可见导航栏高度（dp）；手势导航时只算手势条，与 [extractBottomInset] 同一规则。 */
internal fun tryGetVisibleNavBarHeightDp(context: Context, imeWindow: Window?): Int {
    return try {
        if (AndroidPlatform.windowInsetTypes) {
            val decorView = imeWindow?.decorView
            if (decorView != null) {
                val insets = decorView.rootWindowInsets
                if (insets != null) {
                    val px = visibleBottomPx(readBottomNav(insets, context, imeWindow),
                        insets.getInsets(WindowInsets.Type.navigationBars()).bottom)
                    val dp = if (px > 0) (px / context.resources.displayMetrics.density).roundToInt() else 0
                    return dp
                }
            }
        }
        0
    } catch (e: Exception) {
        Log.w(INSETS_TAG, "NavBar: visibleOnly error", e)
        0
    }
}

/** 获取状态栏高度（dp）。 */
internal fun tryGetStatusBarHeightDp(context: Context, imeWindow: Window?): Int {
    return try {
        if (AndroidPlatform.windowInsetTypes) {
            val decorView = imeWindow?.decorView
            if (decorView != null) {
                val insets = decorView.rootWindowInsets
                if (insets != null) {
                    val px = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.statusBars()
                    ).top
                    if (px > 0) return (px / context.resources.displayMetrics.density).roundToInt()
                }
            }
        }
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) (context.resources.getDimensionPixelSize(resId) / context.resources.displayMetrics.density).roundToInt() else 0
    } catch (e: Exception) { 0 }
}

/**
 * 底部导航是哪一种。键盘高度、系统建议值、悬浮键盘下限、调节把手都用同一个结论（11-19 盘点：原来三处各有一套判断，
 * 自动档又把五条线索用「或」叠在一起，修一次「有缝」就多一台被挡的机型）。
 */
internal enum class BottomNavKind(val label: String) {
    TASKBAR("任务栏"), IME_BUTTONS("系统按钮条"), SYSTEM_BUTTONS("系统盖在键盘上的按钮"), BUTTONS("三键"), GESTURE("手势"), UNKNOWN("说不清")
}

/** 一次读到的底部数值（px）和系统开关；读不到的开关为 null。 */
internal data class BottomNavReading(
    val navPx: Int,
    val tappablePx: Int,
    val mandatoryPx: Int,
    val cutoutPx: Int,
    /** Android 14/15+ IME caption bar 高度（px）。 */
    val captionPx: Int = 0,
    /** 本窗口里系统画的「切换输入法 / 收起键盘」按钮条高度。 */
    val imeButtonsPx: Int = 0,
    val navigationMode: Int? = null,
    /** 厂商自己的全面屏手势开关（仅用于排除三键误报与诊断，不作为按品牌分支主路径）。 */
    val vendorGesture: Boolean? = null,
    /** navigation_mode 写得可靠的厂商（保留兼容签名）。 */
    val verifiedVendor: Boolean = false,
    val largeScreen: Boolean = false,
    /** 三星旧系统「显示隐藏键盘按钮」开关（仅在未报 tappablePx 时的保守诊断/兼容）。 */
    val samsungHideButton: Boolean = false,
    /** 横屏。 */
    val landscape: Boolean = false,
    /** 手势导航时系统给的手势条高度。 */
    val gestureBarPx: Int = 0,
    val density: Float = 1f,
    val vendor: DeviceVendor = DeviceVendor.OTHER,
    val keyboardButton: Boolean? = null,
)

/** 判断结果和命中的规则编号（保留供诊断与兼容调用）。 */
internal data class BottomNavDecision(val kind: BottomNavKind, val step: Int)

/**
 * 统一当帧窗口几何避让计算（px）：
 * 不再按品牌/机型做 8 步猜谜分支，只看当前 IME 窗口内真实可见且相交的底部占用。
 * 1) 合并所有显式可点/按钮/缺口区域（tappableElement、captionBar、实测 NavigationBarFrame、displayCutout），
 *    取最高上沿；绝不因发现较矮的按钮框而丢掉更高的 tappablePx。
 * 2) 仅在显式控件全为 0 时，对大屏可见任务栏（严格 > gestureBarMax，不误伤展开折叠屏手势细条）
 *    以及真实三键导航（navPx > gestureBarMax 且无更矮手势区/厂商手势开启反证）做保守保护。
 * 3) 其余情况（手势提示隐藏、仅手势细条、无可见系统按钮）：按键额外避让为 0，由连续背景直铺到屏幕最底边。
 */
internal fun computeFixedSafeBottomPx(r: BottomNavReading): Int {
    val gestureBarMax = (GESTURE_BAR_MAX_DP * r.density).roundToInt()
    val slack = (4 * r.density).roundToInt()
    val confirmedThreeButton = r.navPx > gestureBarMax && (r.navigationMode == 0 || r.navigationMode == 1) &&
        r.vendorGesture != true &&
        (r.vendorGesture == false || r.mandatoryPx == 0 || r.mandatoryPx >= r.navPx - slack)
    val explicitControls = maxOf(r.cutoutPx, r.tappablePx, r.captionPx, r.imeButtonsPx)
    if (explicitControls > 0) {
        return maxOf(explicitControls, if (confirmedThreeButton) r.navPx else 0)
    }
    if (r.largeScreen && r.navPx > gestureBarMax) return r.navPx
    if (confirmedThreeButton) return r.navPx
    if (r.samsungHideButton && !r.landscape && r.navPx > 0) return r.navPx
    return 0
}

/** 依据统一几何模型归类底部状态（供悬浮下限与窗口按钮可见性复用）。 */
internal fun classifyBottomNav(r: BottomNavReading): BottomNavDecision {
    val gestureBarMax = (GESTURE_BAR_MAX_DP * r.density).roundToInt()
    val slack = (4 * r.density).roundToInt()
    val confirmedThreeButton = r.navPx > gestureBarMax && (r.navigationMode == 0 || r.navigationMode == 1) &&
        r.vendorGesture != true &&
        (r.vendorGesture == false || r.mandatoryPx == 0 || r.mandatoryPx >= r.navPx - slack)
    fun at(kind: BottomNavKind, step: Int) = BottomNavDecision(kind, step)
    return when {
        r.largeScreen && r.navPx > gestureBarMax -> at(BottomNavKind.TASKBAR, 1)
        confirmedThreeButton -> at(BottomNavKind.BUTTONS, 2)
        r.tappablePx > 0 && r.tappablePx >= r.navPx - slack && r.navPx > gestureBarMax &&
            r.navigationMode != 2 && r.vendorGesture != true ->
            at(BottomNavKind.BUTTONS, 2)
        r.imeButtonsPx > 0 -> at(BottomNavKind.IME_BUTTONS, 3)
        r.tappablePx > 0 || r.captionPx > 0 || (r.samsungHideButton && !r.landscape && r.navPx > 0) ->
            at(BottomNavKind.SYSTEM_BUTTONS, 4)
        else -> at(BottomNavKind.GESTURE, 5)
    }
}

private fun WindowInsets.navBottomPx(): Int = if (AndroidPlatform.windowInsetTypes)
    getInsets(WindowInsets.Type.navigationBars()).bottom else @Suppress("DEPRECATION") systemWindowInsetBottom

private fun WindowInsets.tappableBottomPx(): Int = when {
    AndroidPlatform.windowInsetTypes -> getInsets(WindowInsets.Type.tappableElement()).bottom
    AndroidPlatform.gestureInsets -> @Suppress("DEPRECATION") tappableElementInsets.bottom
    else -> 0
}

private fun WindowInsets.captionBottomPx(): Int = if (AndroidPlatform.windowInsetTypes)
    getInsets(WindowInsets.Type.captionBar()).bottom else 0

private fun WindowInsets.mandatoryBottomPx(): Int = when {
    AndroidPlatform.windowInsetTypes -> getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom
    AndroidPlatform.gestureInsets -> @Suppress("DEPRECATION") mandatorySystemGestureInsets.bottom
    else -> 0
}

/** 读一次底部数值和系统开关。[window] 为 null 时看不到系统按钮条。 */
internal fun readBottomNav(insets: WindowInsets, context: Context, window: Window?): BottomNavReading {
    val resolver = context.contentResolver
    val vendor = AndroidPlatform.vendor
    val gestureHint = readSetting { android.provider.Settings.Global.getInt(resolver, "navigation_bar_gesture_hint") }
    val hideButton = vendor == DeviceVendor.SAMSUNG && gestureHint != 0 &&
        readSetting { android.provider.Settings.Global.getInt(resolver, "navigation_bar_button_to_hide_keyboard") } == 1
    return BottomNavReading(
        navPx = insets.navBottomPx(),
        tappablePx = insets.tappableBottomPx(),
        mandatoryPx = insets.mandatoryBottomPx(),
        cutoutPx = insets.displayCutout?.safeInsetBottom ?: 0,
        captionPx = insets.captionBottomPx(),
        imeButtonsPx = window?.let(::imeNavButtonHeightPx) ?: 0,
        navigationMode = readSetting { android.provider.Settings.Secure.getInt(resolver, "navigation_mode") },
        vendorGesture = vendorGestureNavigationOn(vendor) { global, key ->
            readSetting {
                if (global) android.provider.Settings.Global.getInt(resolver, key)
                else android.provider.Settings.Secure.getInt(resolver, key)
            }
        },
        verifiedVendor = gestureStripVerifiedVendor(vendor),
        largeScreen = context.resources.configuration.smallestScreenWidthDp >= 600,
        samsungHideButton = hideButton,
        vendor = vendor,
        keyboardButton = if (vendor == DeviceVendor.VIVO || vendor == DeviceVendor.OPPO)
            readSetting { android.provider.Settings.Secure.getInt(resolver, "show_keyboard_button") }?.let { it == 1 }
        else null,
        landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE,
        gestureBarPx = gestureBarHeightPx(context, hintHidden = gestureHint == 0),
        density = context.resources.displayMetrics.density,
    )
}

/**
 * 多类型检测底部 inset（系统建议值）。
 * 与主流输入法一致：navigationBars、mandatorySystemGestures 与 tappableElement 取最大，
 * 全部为空时再回退 systemGestures。手势导航下只留手势条，见 [visibleBottomPx]。
 */
internal fun extractBottomInset(
    insets: WindowInsets,
    imeWindow: Window? = null,
): Int {
    if (!AndroidPlatform.windowInsetTypes) {
        @Suppress("DEPRECATION")
        return insets.systemWindowInsetBottom.coerceAtLeast(0)
    }
    val nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
    val tappable = insets.getInsets(WindowInsets.Type.tappableElement()).bottom
    val mandatory = insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom
    val gestures = insets.getInsets(WindowInsets.Type.systemGestures()).bottom
    val primary = maxOf(nav, mandatory, tappable)
    val full = if (primary > 0) primary else gestures
    val pick = if (imeWindow == null || full <= 0) full
        else visibleBottomPx(readBottomNav(insets, imeWindow.context, imeWindow), full)
    Log.d(INSETS_TAG, "bottom: nav=$nav tappable=$tappable mandatory=$mandatory gestures=$gestures pick=$pick")
    return pick
}

/**
 * 系统建议值里底部系统栏留多高：判断是手势、又是 navigation_mode 写得可靠的厂商（三星）、键盘下面没画隐藏键盘按钮时，
 * 只留手势条；其余整条。vivo 等手势导航时也在键盘下面画「切换输入法」按钮，没核对过的厂商建议值照旧整条。
 */
internal fun visibleBottomPx(r: BottomNavReading, fullPx: Int): Int {
    if (fullPx <= 0) return 0
    val kind = classifyBottomNav(r).kind
    if (kind != BottomNavKind.GESTURE || !r.verifiedVendor || r.samsungHideButton || r.gestureBarPx <= 0) return fullPx
    return minOf(fullPx, r.gestureBarPx)
}

/**
 * 手势导航时能不能把建议值缩到手势条：只认核对过底部有没有系统按钮、navigation_mode 写得可靠的厂商（三星）。
 * 其他厂商（如 vivo 在键盘下面画「切换输入法」按钮）建议值整条留着。
 */
internal fun gestureStripVerifiedVendor(vendor: DeviceVendor): Boolean =
    vendor == DeviceVendor.SAMSUNG

/** 手势导航时键盘下面最多留多高（dp）：手势条本身；也是「整条只有手势条高」的上限。 */
internal const val GESTURE_BAR_MAX_DP = 24

/** 手势提示（手势条）隐藏时只留一小截，让最下一排避开屏幕圆角。 */
internal const val GESTURE_HINT_HIDDEN_DP = 12

/** 系统的手势条高度：手势导航时 navigation_bar_height 是手势条那一小条，限制在 [GESTURE_BAR_MAX_DP] 内。 */
private fun gestureBarHeightPx(context: Context, hintHidden: Boolean): Int {
    val max = ((if (hintHidden) GESTURE_HINT_HIDDEN_DP else GESTURE_BAR_MAX_DP) *
        context.resources.displayMetrics.density).roundToInt()
    val resId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
    val px = if (resId > 0) runCatching { context.resources.getDimensionPixelSize(resId) }.getOrDefault(0) else 0
    return if (px in 1..max) px else max
}

/** Pixel 等机型手势导航时，系统在输入法窗口底部自己画返回/切换输入法按钮（NavigationBarFrame）。 */
private fun imeNavButtonHeightPx(imeWindow: Window): Int = imeNavButtonHeightInDecorPx(imeWindow.decorView)

/**
 * 系统在输入法窗口里画的那条「切换输入法 / 收起键盘」按钮的上沿（px，[view] 所在窗口的坐标）；没画时为 null。
 * 键盘调节的底边把手要放在它上面：落在按钮那条里会被系统按钮盖住，也按不到（11-10 用户截图）。
 */
internal fun imeNavButtonsTopInWindowPx(view: View): Int? {
    val decor = view.rootView
    return imeNavButtonHeightInDecorPx(decor).takeIf { it > 0 }?.let { decor.height - it }
}

private fun imeNavButtonHeightInDecorPx(decor: View): Int {
    fun find(view: android.view.View): Int {
        val name = view.javaClass.name
        if ((name == "android.inputmethodservice.navigationbar.NavigationBarFrame" ||
                name == "android.inputmethodservice.NavigationBarFrame") && view.isShown && view.width >= view.height) {
            val frame = android.graphics.Rect()
            val windowBounds = android.graphics.Rect()
            if (view.getGlobalVisibleRect(frame) && decor.getGlobalVisibleRect(windowBounds)) {
                return minOf(maxOf(windowBounds.bottom - frame.top, 0), maxOf(windowBounds.height(), 0))
            }
        }
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
            val height = find(view.getChildAt(i))
            if (height > 0) return height
        }
        return 0
    }
    return runCatching { find(decor) }.getOrDefault(0)
}

/**
 * 系统切换输入法时可以先派发 insets，过几帧才添加、移动或移除导航按钮，且不再派发。
 * 按钮是键盘的兄弟视图，键盘自己的宽高没变也要查。只在窗口布局时比对，读数没变不更新状态。
 */
internal fun View.observeKeyboardBottomInsets(window: Window?, update: (WindowInsets) -> Unit) =
    observeKeyboardBottomInsets(window, update, onWindowOriginChanged = null)

internal fun View.observeKeyboardBottomInsets(
    window: Window?,
    update: (WindowInsets) -> Unit,
    onWindowOriginChanged: (() -> Unit)?,
) {
    var pending: OneShotPreDrawListener? = null
    var lastInsets: WindowInsets? = null
    var lastButtons = -1
    var lastHostGap = -1
    var lastOriginX = Int.MIN_VALUE
    var lastOriginY = Int.MIN_VALUE
    val originTmp = IntArray(2)

    fun checkWindowOrigin() {
        if (!isAttachedToWindow) return
        getLocationInWindow(originTmp)
        val changed = originTmp[0] != lastOriginX || originTmp[1] != lastOriginY
        lastOriginX = originTmp[0]
        lastOriginY = originTmp[1]
        if (changed) onWindowOriginChanged?.invoke()
    }

    fun read(dispatched: WindowInsets? = null) {
        // 全屏 IME 自己处理系统栏。父布局可能已消费子视图的那一份，不能让它覆盖窗口原值。
        val current = rootWindowInsets ?: dispatched ?: lastInsets ?: return
        val buttons = window?.let(::imeNavButtonHeightPx) ?: 0
        val hostGap = bottomGapInWindowPx(window)
        if (dispatched == null && buttons == lastButtons && current == lastInsets && hostGap == lastHostGap) return
        lastHostGap = hostGap
        lastInsets = current
        lastButtons = buttons
        update(current)
    }

    val layout = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        checkWindowOrigin()
        // 窗口显示标记可能晚于这次布局；键盘已经挂载并显示时就以实测值为准。
        if (isShown) read()
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            v.viewTreeObserver.addOnGlobalLayoutListener(layout)
        }
        override fun onViewDetachedFromWindow(v: View) {
            v.viewTreeObserver.removeOnGlobalLayoutListener(layout)
            pending?.removeListener()
            pending = null
            lastInsets = null
            lastButtons = -1
            lastHostGap = -1
            lastOriginX = Int.MIN_VALUE
            lastOriginY = Int.MIN_VALUE
        }
    })
    if (isAttachedToWindow) {
        viewTreeObserver.addOnGlobalLayoutListener(layout)
        checkWindowOrigin()
    }
    setOnApplyWindowInsetsListener { view, insets ->
        pending?.removeListener()
        read(insets)
        if (window != null) pending = view.doOnPreDraw {
            pending = null
            read()
        }
        view.onApplyWindowInsets(insets)
    }
}

/** 部分系统先把 IME 内容区抬到按钮条上方，rootWindowInsets 仍报告整条。只抵扣已经让出的部分。 */
internal fun View.bottomGapInWindowPx(window: Window?): Int {
    if (!isAttachedToWindow || !isLaidOut || height <= 0 || !isShown) return 0
    val location = IntArray(2)
    val bottom = if (window != null && window.decorView === rootView && AndroidPlatform.windowMetrics) {
        // 也可能连输入法窗口本身都已被抬高。只测一次总差，不能再加一遍窗口内的差值。
        getLocationOnScreen(location)
        window.windowManager.currentWindowMetrics.bounds.bottom
    } else {
        getLocationInWindow(location)
        rootView.height
    }
    return imeWindowBottomGapPx(bottom, location[1] + height)
}

internal fun remainingBottomInsetPx(
    requested: Int,
    gap: Int,
    reported: Int,
    density: Float = 1f,
): Int {
    // 旋转、进出多窗口时的旧布局高度可能相差半屏，不能当作导航条；
    // 但比 reported 多出 2..16 dp 的正常 OEM 间距/取整误差必须照常抵扣，绝不再跳回整条留白。
    val slackPx = (16 * density).roundToInt().coerceAtLeast(16)
    val maxPlausibleBarPx = maxOf(reported + slackPx, (96 * density).roundToInt())
    val reserved = if (gap in 1..maxPlausibleBarPx) gap else 0
    return (requested - reserved).coerceAtLeast(0)
}

/** 切屏后容器可能还多出一截。只有实测卡片的高度和底边都属于当前布局，才按卡片顶边避让。 */
internal fun fixedKeyboardTopPx(hostTop: Int, hostHeight: Int, targetHeight: Int, windowHeight: Int,
    card: android.graphics.Rect?, cardHeight: Int, bottomSpace: Int): Int {
    if (targetHeight > 0 && targetHeight != hostHeight) return (windowHeight - targetHeight).coerceAtLeast(0)
    val top = hostTop.coerceAtLeast(0)
    if (card == null || cardHeight <= 0 || card.top <= top + 1 ||
        kotlin.math.abs(card.height() - cardHeight) > 1 ||
        kotlin.math.abs(card.bottom + bottomSpace - (hostTop + hostHeight)) > 1) return top
    return card.top
}

/**
 * 剪贴板可拖动展开期间固定键盘容器预先撑到最大可拖高度，避免拖动每帧重排窗口；
 * 报给系统的避让顶线始终以当前可见卡片顶边为准（尚未量到新尺寸时按预期内容高推算），
 * 防止打开剪贴板首帧把宿主页顶到 80% 屏高，并确保卡片上方透明区域继续把触摸透传给宿主应用。
 */
internal fun clipboardPreExpandedTopPx(
    decorHeight: Int,
    expectedCardHeightPx: Int,
    expectedBottomSpacePx: Int,
    card: android.graphics.Rect?,
): Int {
    val safeDecor = decorHeight.coerceAtLeast(0)
    val fallbackTop = minOf(maxOf(safeDecor - expectedCardHeightPx - expectedBottomSpacePx, 0), safeDecor)
    if (card == null || expectedCardHeightPx <= 0) return fallbackTop
    return if (kotlin.math.abs(card.height() - expectedCardHeightPx) <= 2) {
        minOf(maxOf(card.top, 0), safeDecor)
    } else {
        fallbackTop
    }
}

/**
 * 固定键盘底部安全下限（px）：统一按当帧真实窗口几何 [computeFixedSafeBottomPx] 计算。
 * 旧的「贴到最底 / 留出导航按钮」枚举仅保留迁移兼容，默认与主路径全走统一自动算法。
 */
internal fun fixedKeyboardMinimumInsetPx(insets: WindowInsets, window: Window, normalPx: Int,
    position: SettingsPreferences.KeyboardBottomPosition = SettingsPreferences.KeyboardBottomPosition.AUTO,
    reading: BottomNavReading = readBottomNav(insets, window.context, window)): Int {
    if (!AndroidPlatform.gestureInsets) return maxOf(normalPx, insets.displayCutout?.safeInsetBottom ?: 0)
    val r = reading
    val safe = computeFixedSafeBottomPx(r)
    Log.d(INSETS_TAG, "bottom-geom: safe=$safe nav=${r.navPx} tap=${r.tappablePx} cap=${r.captionPx} " +
        "mand=${r.mandatoryPx} ime=${r.imeButtonsPx} cutout=${r.cutoutPx} mode=${r.navigationMode}")
    return when (position) {
        SettingsPreferences.KeyboardBottomPosition.FLUSH -> r.cutoutPx
        SettingsPreferences.KeyboardBottomPosition.KEEP_BUTTONS -> maxOf(normalPx, safe, r.navPx)
        SettingsPreferences.KeyboardBottomPosition.AUTO -> safe
    }
}

/**
 * 在输入法窗口创建或重建时一次性配齐 edge-to-edge 窗口属性，避免在布局回调里反复改写窗口参数。
 */
internal fun configureImeWindowEdges(window: Window) {
    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    @Suppress("DEPRECATION")
    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
    window.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
    window.statusBarColor = android.graphics.Color.TRANSPARENT
    if (AndroidPlatform.barContrast) {
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
    }
    if (AndroidPlatform.windowInsetTypes) {
        val attributes = window.attributes
        val bottom = WindowInsets.Side.BOTTOM
        if (attributes.fitInsetsSides and bottom != 0) {
            attributes.fitInsetsSides = attributes.fitInsetsSides and bottom.inv()
            window.attributes = attributes
        }
    }
}

/**
 * 纯只读测量输入法窗口底边离屏幕底边的缺口（px）；不再在布局回调中改写 window.attributes。
 */
internal fun checkImeWindowReachesScreenBottom(window: Window): Int {
    val decor = window.decorView
    if (!decor.isAttachedToWindow || decor.height <= 0) return 0
    val location = IntArray(2)
    decor.getLocationOnScreen(location)
    return imeWindowBottomGapPx(screenBottomPx(window), location[1] + decor.height)
}

/** 窗口底边离屏幕底边的缺口（px）；1 px 以内是取整误差，不算。 */
internal fun imeWindowBottomGapPx(screenBottomPx: Int, windowBottomPx: Int): Int =
    (screenBottomPx - windowBottomPx).takeIf { it > 1 } ?: 0

private fun screenBottomPx(window: Window): Int =
    if (AndroidPlatform.windowMetrics) window.windowManager.currentWindowMetrics.bounds.bottom
    else android.graphics.Point().also {
        @Suppress("DEPRECATION") window.windowManager.defaultDisplay.getRealSize(it)
    }.y

/** 固定键盘底部保留高度（px）：以系统安全下限 [minimumPx] 为底线，允许旧负调低最多压到 0（正向额外抬高另存 keyboardBottomPaddingDp）。 */
internal fun fixedKeyboardBottomInsetPx(insets: WindowInsets, window: Window, normalPx: Int,
    minimumPx: Int = fixedKeyboardMinimumInsetPx(insets, window, normalPx)): Int {
    val context = window.context
    val adjustment = SettingsPreferences.getKeyboardBottomAdjustmentDp(context).coerceAtMost(0)
    return (minimumPx + adjustment * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(0)
}

/**
 * 手势导航或系统按钮存在时底部保护区上沿（px，窗口坐标），用于防止调节把手落在系统按钮或上滑手势区里。
 */
internal fun bottomGestureZoneTopInWindowPx(view: android.view.View): Int? {
    if (!AndroidPlatform.gestureInsets) return null
    val insets = view.rootWindowInsets ?: return null
    return runCatching {
        val r = readBottomNav(insets, view.context, null)
        val safe = computeFixedSafeBottomPx(r)
        val kind = classifyBottomNav(r).kind
        when (kind) {
            BottomNavKind.GESTURE -> view.rootView.height - maxOf(r.mandatoryPx, (GESTURE_ZONE_MIN_DP * r.density).roundToInt())
            BottomNavKind.SYSTEM_BUTTONS -> view.rootView.height -
                maxOf(safe, r.mandatoryPx, (GESTURE_ZONE_MIN_DP * r.density).roundToInt())
            else -> null
        }
    }.getOrNull()
}

/**
 * 悬浮键盘最低能放到哪（px）：避开所有真实系统按钮/任务栏/缺口以及底部上滑手势区，拖条整段都能拖。
 */
internal fun floatingMinimumInsetPx(window: Window, insets: WindowInsets, normalPx: Int,
    reading: BottomNavReading = readBottomNav(insets, window.context, window)): Int {
    if (!AndroidPlatform.gestureInsets) return maxOf(normalPx, insets.displayCutout?.safeInsetBottom ?: 0)
    val r = reading
    val safeButtons = computeFixedSafeBottomPx(r)
    val gestureZone = if (r.mandatoryPx > 0) r.mandatoryPx
        else if (r.navPx > 0 || r.navigationMode == 2) (GESTURE_ZONE_MIN_DP * r.density).roundToInt()
        else 0
    return maxOf(safeButtons, gestureZone)
}

/** 手势导航时底部手势区至少按这么高（dp）算；系统没报或报得比这小时用它。 */
internal const val GESTURE_ZONE_MIN_DP = 32f

/**
 * 反馈底部问题时的真实运行时诊断行：记录机型、系统、窗口底边缺口、各类型可见 insets、最终留白、栏色与图标明暗请求。
 */
internal fun bottomNavDiagnostic(
    context: Context,
    r: BottomNavReading,
    position: SettingsPreferences.KeyboardBottomPosition = SettingsPreferences.KeyboardBottomPosition.AUTO,
    adjustmentDp: Int = 0,
    keptPx: Int = 0,
    reservedPx: Int = 0,
    windowGapPx: Int = 0,
    navBarColorArgb: Int? = null,
    lightNavIcons: Boolean? = null,
): String {
    val decision = classifyBottomNav(r)
    val safePx = computeFixedSafeBottomPx(r)
    fun dp(px: Int) = if (r.density > 0f) (px / r.density).roundToInt() else px
    val landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val parts = mutableListOf(
        AndroidPlatform.deviceLabel,
        imeRomLabel ?: r.vendor.label,
        "Android ${android.os.Build.VERSION.RELEASE}",
        android.os.Build.DISPLAY.orEmpty(),
        "NoIME ${com.kingzcheung.xime.BuildConfig.VERSION_NAME}",
        if (landscape) "横屏" else "竖屏",
        "mode=${r.navigationMode ?: "无"}",
        "nav=${dp(r.navPx)} tap=${dp(r.tappablePx)} cap=${dp(r.captionPx)} mand=${dp(r.mandatoryPx)} btn=${dp(r.imeButtonsPx)} cut=${dp(r.cutoutPx)} dp",
        "${decision.kind.label}(safe=${dp(safePx)}dp)",
        "winGap=${windowGapPx}px hostGap=${reservedPx}px kept=${dp(keptPx)}dp extra=${adjustmentDp}dp",
    )
    if (navBarColorArgb != null) {
        parts += String.format(java.util.Locale.US, "navBg=#%08X", navBarColorArgb)
    }
    if (lightNavIcons != null) {
        parts += "lightIcons=$lightNavIcons"
    }
    if (position != SettingsPreferences.KeyboardBottomPosition.AUTO) {
        parts += "legacyPos=${position.name}"
    }
    return parts.joinToString(" · ")
}

/**
 * 厂商自己的全面屏手势开关：开着为 true，关着为 false，不是这些厂商或读不到为 null。
 * 小米 force_fsg_nav_bar（Global）、vivo navigation_gesture_on、OPPO/一加/realme hide_navigationbar_enable、
 * 华为/荣耀 secure_gesture_navigation（Secure）、三星 navigation_bar_gesture_while_hidden（Global）；值非 0 即手势。
 */
internal fun vendorGestureNavigationOn(
    vendor: DeviceVendor,
    read: (global: Boolean, key: String) -> Int?,
): Boolean? {
    val (global, key) = when (vendor) {
        DeviceVendor.XIAOMI -> true to "force_fsg_nav_bar"
        DeviceVendor.VIVO -> false to "navigation_gesture_on"
        DeviceVendor.OPPO -> false to "hide_navigationbar_enable"
        DeviceVendor.HUAWEI, DeviceVendor.HONOR -> false to "secure_gesture_navigation"
        // 三星「滑动手势」：One UI 的 navigation_bar_gesture_while_hidden（Global），三键导航时为 0。
        DeviceVendor.SAMSUNG -> true to "navigation_bar_gesture_while_hidden"
        DeviceVendor.OTHER -> return null
    }
    return read(global, key)?.let { it != 0 }
}

private inline fun readSetting(read: () -> Int): Int? = try { read() } catch (_: Exception) { null }

/** 获取当前活跃的底部 inset（px）。 */
internal fun getActiveBottomInsetPx(imeWindow: Window?): Int {
    return try {
        val decorView = imeWindow?.decorView ?: return 0
        val insets = decorView.rootWindowInsets ?: return 0
        val px = extractBottomInset(insets, imeWindow)
        Log.d(INSETS_TAG, "getActiveBottomInsetPx=$px (rootWindowInsets)")
        px
    } catch (e: Exception) { 0 }
}
