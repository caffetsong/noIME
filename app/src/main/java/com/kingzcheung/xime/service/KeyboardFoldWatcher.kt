package com.kingzcheung.xime.service

import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.WindowMetricsCalculator
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.ui.keyboard.KeyboardFold
import com.kingzcheung.xime.ui.keyboard.KeyboardFoldState
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 折叠屏的折痕和姿态（摊平、半折）交给键盘（[KeyboardFoldState]）：分体两半居中在折痕两边、半折时键盘铺满下半屏。
 * 读不到（不是折叠屏、系统没有 WindowManager 扩展、Android 12 以下输入法不是 UiContext）就一直是 null，键盘照旧。
 */
internal object KeyboardFoldWatcher {
    fun start(service: InputMethodService, scope: CoroutineScope): Job? {
        if (!AndroidPlatform.foldPosture) return null
        // Android 11+ CDD 7.3.13：真实折叠屏必声明物理铰链角传感器特性；直板平板无此硬件特性，屏蔽部分厂商扩展误报的虚拟折痕。
        if (!service.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)) {
            KeyboardFoldState.fold = null
            return null
        }
        return scope.launch {
            try {
                WindowInfoTracker.getOrCreate(service).windowLayoutInfo(service).collect { info ->
                    val fold = keyboardFold(service, info)
                    if (fold != KeyboardFoldState.fold) {
                        KeyboardFoldState.fold = fold
                        FileLogger.i("KeyboardFold", fold?.toString() ?: "none")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 厂商扩展出错不影响打字：当作没有折痕。
                KeyboardFoldState.fold = null
                FileLogger.w("KeyboardFold", "unavailable: ${e.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        KeyboardFoldState.fold = null
    }

    /** 第一个折痕（目前的折叠屏都只有一条），换成输入法窗口里的 dp。 */
    private fun keyboardFold(service: InputMethodService, info: WindowLayoutInfo): KeyboardFold? {
        val feature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull() ?: return null
        val density = service.resources.displayMetrics.density.takeIf { it > 0f } ?: return null
        val window = runCatching { WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(service).bounds }
            .getOrNull()
        val windowWidth = window?.width() ?: service.resources.displayMetrics.widthPixels
        val windowHeight = window?.height() ?: service.resources.displayMetrics.heightPixels
        if (windowWidth <= 0 || windowHeight <= 0) return null
        val bounds = feature.bounds
        return KeyboardFold(
            left = bounds.left / density, top = bounds.top / density,
            right = bounds.right / density, bottom = bounds.bottom / density,
            windowWidth = windowWidth / density, windowHeight = windowHeight / density,
            vertical = feature.orientation == FoldingFeature.Orientation.VERTICAL,
            halfOpened = feature.state == FoldingFeature.State.HALF_OPENED,
        )
    }
}
