package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Test
import com.kingzcheung.xime.platform.DeviceVendor

class ImeBottomSpaceTest {
    @Test fun navigationAndTaskbarKeepTheirFullHeight() {
        for (height in listOf(16, 24, 48, 80, 128)) assertEquals(height, imeBottomSpaceDp(height * 3, 3f))
    }
    @Test fun fractionalPixelsRoundUpRatherThanLeaveAnUnpaintedStrip() {
        assertEquals(19, imeBottomSpaceDp(50, 2.75f))
    }
    @Test fun hiddenNavigationDoesNotInventBottomPadding() {
        assertEquals(0, imeBottomSpaceDp(0, 3f))
        assertEquals(0, imeBottomSpaceDp(-1, 3f))
        assertEquals(0, imeBottomSpaceDp(48, 0f))
    }

    // 密度 3：48dp = 144px，手势条 24dp = 72px。决策表见 classifyBottomNav（11-19 统一规则）。
    private fun reading(nav: Int = 144, tappable: Int = 0, mandatory: Int = 0, mode: Int? = null, vendor: Boolean? = null,
        verified: Boolean = false, large: Boolean = false, ime: Int = 0, hide: Boolean = false, landscape: Boolean = false) =
        BottomNavReading(navPx = nav, tappablePx = tappable, mandatoryPx = mandatory, cutoutPx = 0, imeButtonsPx = ime,
            navigationMode = mode, vendorGesture = vendor, verifiedVendor = verified, largeScreen = large,
            samsungHideButton = hide, landscape = landscape, gestureBarPx = 72, density = 3f)
    private fun decide(r: BottomNavReading) = classifyBottomNav(r).let { it.kind to it.step }

    @Test fun decisionTableStepsInOrder() {
        // 1 大屏可见任务栏（严格 > gestureBarMax）：平板 SM-X800 三键导航实测 nav = tappable = mandatory = 90px。
        assertEquals(BottomNavKind.TASKBAR to 1, decide(reading(nav = 90, tappable = 90, mandatory = 90, mode = 0, large = true)))
        // 展开折叠屏只有 48px (16dp <= 24dp) 手势横条，不得误判为任务栏。
        assertEquals(BottomNavKind.GESTURE to 5, decide(reading(nav = 48, tappable = 0, mandatory = 48, mode = 2, large = true)))
        assertEquals(0, computeFixedSafeBottomPx(reading(nav = 48, tappable = 0, mandatory = 48, mode = 2, large = true)))
        // 2 真实三键导航（navigation_mode=0 且厂商手势未开启）：即使未报 tappable 也整条保留。
        assertEquals(BottomNavKind.BUTTONS to 2, decide(reading(mode = 0, vendor = false, verified = true)))
        assertEquals(BottomNavKind.BUTTONS to 2, decide(reading(mode = 0, verified = true)))
        assertEquals(BottomNavKind.BUTTONS to 2, decide(reading(mode = 0, vendor = false)))
        // 真实三键时就算本窗口里看到了更矮的系统按钮条，仍按整条三键保留。
        assertEquals(BottomNavKind.BUTTONS to 2, decide(reading(mode = 0, verified = true, ime = 66)))
        assertEquals(144, computeFixedSafeBottomPx(reading(mode = 0, verified = true, ime = 66)))
        // 3 本窗口里系统画了按钮条（NavigationBarFrame）：且合并更高的 tappablePx 绝不丢失。
        assertEquals(BottomNavKind.IME_BUTTONS to 3, decide(reading(mode = 2, ime = 144)))
        assertEquals(BottomNavKind.IME_BUTTONS to 3, decide(reading(ime = 144)))
        assertEquals(96, computeFixedSafeBottomPx(reading(mode = 2, ime = 66, tappable = 96)))
        // 4 系统在窗口外报告了可点区域或 captionBar（如 One UI 8.5 / ColorOS 键盘按钮条）：保护全部可点高度。
        assertEquals(BottomNavKind.SYSTEM_BUTTONS to 4, decide(reading(nav = 45, tappable = 144, mandatory = 144, mode = 2, verified = true)))
        assertEquals(BottomNavKind.SYSTEM_BUTTONS to 4, decide(reading(nav = 45, tappable = 144, mandatory = 144)))
        assertEquals(144, computeFixedSafeBottomPx(reading(nav = 45, tappable = 144, mandatory = 144, mode = 2)))
        assertEquals(BottomNavKind.SYSTEM_BUTTONS to 4, decide(reading(mode = 2, vendor = true, verified = true, hide = true)))
        assertEquals(BottomNavKind.GESTURE to 5, decide(reading(mode = 2, vendor = true, verified = true, hide = true, landscape = true)))
        assertEquals(BottomNavKind.BUTTONS to 2, decide(reading(tappable = 144, mandatory = 144, mode = 0, vendor = false, verified = true, hide = true)))
        // 5 手势导航且无可见可点区域：贴底（0）。
        assertEquals(BottomNavKind.GESTURE to 5, decide(reading(mode = 2, tappable = 0)))
        assertEquals(BottomNavKind.GESTURE to 5, decide(reading(mode = 0, vendor = true, tappable = 0)))
        assertEquals(BottomNavKind.GESTURE to 5, decide(reading(mode = 0, mandatory = 54)))
        assertEquals(0, computeFixedSafeBottomPx(reading(mode = 0, mandatory = 54)))
        // 手势导航但系统明确报告了可点按钮区（tappable > 0）：保护可点区而非忽略。
        assertEquals(BottomNavKind.SYSTEM_BUTTONS to 4, decide(reading(mode = 2, tappable = 144)))
        assertEquals(144, computeFixedSafeBottomPx(reading(mode = 2, tappable = 144)))
    }

    @Test fun suggestionShrinksToTheGestureBarOnlyOnVerifiedGesturePhones() {
        assertEquals(72, visibleBottomPx(reading(mode = 2, verified = true), 144))
        assertEquals(40, visibleBottomPx(reading(nav = 40, mode = 2, verified = true), 40))
        // 三键、系统按钮条、显式可点按钮区、三星隐藏键盘按钮、未核对厂商：整条。
        assertEquals(144, visibleBottomPx(reading(mode = 0, verified = true), 144))
        assertEquals(144, visibleBottomPx(reading(mode = 2, tappable = 144, verified = true), 144))
        assertEquals(144, visibleBottomPx(reading(mode = 2, verified = true, ime = 144), 144))
        assertEquals(144, visibleBottomPx(reading(mode = 2, verified = true, hide = true), 144))
        assertEquals(144, visibleBottomPx(reading(mode = 2), 144))
        assertEquals(0, visibleBottomPx(reading(nav = 0, mode = 2, verified = true), 0))
    }

    // vivo 手势导航时键盘下面有「切换输入法」按钮（10-31 用户反馈压住了）：建议值只有三星缩到手势条。
    @Test fun onlyVerifiedVendorsShrinkToTheGestureBar() {
        assertEquals(true, gestureStripVerifiedVendor(DeviceVendor.of("samsung")))
        assertEquals(true, gestureStripVerifiedVendor(DeviceVendor.of("Samsung")))
        for (vendor in listOf("vivo", "Xiaomi", "OPPO", "HONOR", "HUAWEI", "Google", "", null)) {
            assertEquals(vendor.toString(), false, gestureStripVerifiedVendor(DeviceVendor.of(vendor)))
        }
    }

    @Test fun vendorGestureKeysPerManufacturer() {
        val settings = mapOf(
            (true to "force_fsg_nav_bar") to 1,
            (false to "navigation_gesture_on") to 1,
            (false to "hide_navigationbar_enable") to 0,
            (false to "secure_gesture_navigation") to 1,
            (true to "navigation_bar_gesture_while_hidden") to 1,
        )
        val read: (Boolean, String) -> Int? = { global, key -> settings[global to key] }
        assertEquals(true, vendorGestureNavigationOn(DeviceVendor.of("Xiaomi"), read))
        assertEquals(true, vendorGestureNavigationOn(DeviceVendor.of("vivo"), read))
        assertEquals(false, vendorGestureNavigationOn(DeviceVendor.of("OPPO"), read))
        assertEquals(true, vendorGestureNavigationOn(DeviceVendor.of("HONOR"), read))
        assertEquals(true, vendorGestureNavigationOn(DeviceVendor.of("samsung"), read))
        // 平板实测：三键导航时三星这项为 0。
        assertEquals(false, vendorGestureNavigationOn(DeviceVendor.of("samsung")) { global, key ->
            if (global && key == "navigation_bar_gesture_while_hidden") 0 else null })
        assertEquals(null, vendorGestureNavigationOn(DeviceVendor.of("Google"), read))
        assertEquals(null, vendorGestureNavigationOn(DeviceVendor.of(null), read))
        assertEquals(null, vendorGestureNavigationOn(DeviceVendor.of("vivo")) { _, _ -> null })
    }
}
