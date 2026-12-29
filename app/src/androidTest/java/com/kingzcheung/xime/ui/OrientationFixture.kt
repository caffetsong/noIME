package com.kingzcheung.xime.ui

import android.app.Instrumentation
import android.app.UiAutomation
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display

/**
 * Turns the screen portrait or landscape whatever the device's natural orientation, and keeps it there until
 * [unfreezeOrientation]. ROTATION_FREEZE_90 means landscape only on a phone: a tablet's natural orientation is
 * landscape, so 90 turned the 12-14 emulator tablet (sw1200dp) portrait and the landscape test failed at once,
 * and the portrait-only round-three test never saw its floating keyboard in landscape.
 */
internal fun Instrumentation.freezeOrientation(landscape: Boolean) {
    fun isLandscape() = targetContext.resources.configuration.let { it.screenWidthDp > it.screenHeightDp }
    if (isLandscape() != landscape) {
        val display = targetContext.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        uiAutomation.setRotation(when ((display.rotation + 1) % 4) {
            0 -> UiAutomation.ROTATION_FREEZE_0
            1 -> UiAutomation.ROTATION_FREEZE_90
            2 -> UiAutomation.ROTATION_FREEZE_180
            else -> UiAutomation.ROTATION_FREEZE_270
        })
        val until = SystemClock.uptimeMillis() + 5_000
        while (isLandscape() != landscape && SystemClock.uptimeMillis() < until) {
            waitForIdleSync()
            Thread.sleep(100)
        }
        check(isLandscape() == landscape) { "screen did not turn " + if (landscape) "landscape" else "portrait" }
    } else {
        uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_CURRENT)
    }
}

internal fun Instrumentation.unfreezeOrientation() {
    uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
}
