package com.kingzcheung.xime.ui.caption

import android.content.Context
import android.content.res.Configuration
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-port-xxhdpi")
class CaptionFloatAndMenuTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("caption_mode", Context.MODE_PRIVATE).edit().clear().commit()
        CaptionFontSize.resetCache()
    }

    @Test
    fun floatingBarRemembersVerticalPositionAndClamps() {
        val initial = CaptionBarWindow.params(context, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, floating = true)
        val density = context.resources.displayMetrics.density
        assertEquals((80f * density).toInt(), initial.y)

        val draggedY = (260f * density).toInt()
        CaptionBarWindow.saveY(context, floating = true, yPx = draggedY, viewHeightPx = (90f * density).toInt())

        val reopened = CaptionBarWindow.params(context, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, floating = true)
        assertEquals(draggedY, reopened.y)

        // Call bar keeps its own remembered offset separate from the floating bar.
        val callParams = CaptionBarWindow.params(context, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, floating = false)
        assertEquals((120f * density).toInt(), callParams.y)

        // Dragging past top or bottom stays within visible screen bounds.
        val topClamped = CaptionBarWindow.dragBy(context, reopened, dy = -100_000f, viewHeightPx = (90f * density).toInt())
        assertTrue(topClamped < context.resources.displayMetrics.heightPixels)
        val bottomClamped = CaptionBarWindow.dragBy(context, reopened, dy = 100_000f, viewHeightPx = (90f * density).toInt())
        assertEquals(0, bottomClamped)
    }

    @Test
    fun floatingBarPositionIsRememberedPerOrientation() {
        val density = context.resources.displayMetrics.density
        val portY = (300f * density).toInt()
        CaptionBarWindow.saveY(context, floating = true, yPx = portY, viewHeightPx = (80f * density).toInt())

        val landConfig = Configuration(context.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 891
            screenHeightDp = 411
        }
        val landContext = context.createConfigurationContext(landConfig).apply {
            resources.displayMetrics.widthPixels = (891 * density).toInt()
            resources.displayMetrics.heightPixels = (411 * density).toInt()
        }
        val landParams = CaptionBarWindow.params(landContext, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, floating = true)
        // Landscape starts at default rather than taking portrait's high offset.
        assertEquals((80f * density).toInt(), landParams.y)

        val landDraggedY = (140f * density).toInt()
        CaptionBarWindow.saveY(landContext, floating = true, yPx = landDraggedY, viewHeightPx = (80f * density).toInt())

        // Rotating back to portrait restores portrait's remembered position.
        val fittedPort = CaptionBarWindow.fit(context, landParams, floating = true, viewHeightPx = (80f * density).toInt())
        assertTrue(fittedPort)
        assertEquals(portY, landParams.y)

        // Rotating back to landscape restores landscape's remembered position.
        val fittedLand = CaptionBarWindow.fit(landContext, landParams, floating = true, viewHeightPx = (80f * density).toInt())
        assertTrue(fittedLand)
        assertEquals(landDraggedY, landParams.y)
    }

    @Test
    fun fontSizeSharedAcrossControllersAndMigratesLegacyKey() {
        context.getSharedPreferences("caption_mode", Context.MODE_PRIVATE).edit().putInt("font", 0).commit()
        CaptionFontSize.resetCache()
        assertEquals(2, CaptionFontSize.get(context)) // legacy 0 (大) -> new index 2 (24sp)
        assertEquals(24, CaptionFontSize.sp(context))

        val pageController = CaptionController(context)
        val callController = CaptionController(context)
        pageController.chooseFont(0)
        assertEquals(0, callController.fontLevel)
        assertEquals(16, CaptionFontSize.sp(context))

        pageController.chooseFont(4)
        assertEquals(4, callController.fontLevel)
        assertEquals(44, CaptionFontSize.sp(context))
        pageController.release()
        callController.release()
    }

    @Test
    fun speakerSeparationAndDisplayModeStayConsistent() {
        // Legacy state: separateSpeakers=false while display=chat should fall back to continuous.
        context.getSharedPreferences("caption_mode", Context.MODE_PRIVATE).edit()
            .putBoolean("separate_speakers", false)
            .putString("display", CaptionDisplay.CHAT.key)
            .commit()

        val controller = CaptionController(context)
        assertFalse(controller.separateSpeakers)
        assertEquals(CaptionDisplay.CONTINUOUS, controller.display)

        // Picking 分人对话 turns speaker separation on automatically.
        controller.chooseDisplay(CaptionDisplay.CHAT)
        assertTrue(controller.separateSpeakers)
        assertEquals(CaptionDisplay.CHAT, controller.display)

        // Turning speaker separation off returns to 连续字幕.
        controller.chooseSeparateSpeakers(false)
        assertFalse(controller.separateSpeakers)
        assertEquals(CaptionDisplay.CONTINUOUS, controller.display)
        controller.release()
    }
}
