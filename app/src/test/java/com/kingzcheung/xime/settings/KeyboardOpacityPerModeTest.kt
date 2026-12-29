package com.kingzcheung.xime.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 键盘透明度：固定、悬浮各存一份，切换模式谁都不改写（12-14 他设 10% 从悬浮切回固定被写回 100%）。
 * 老版本只有一份时归给当时存着的模式，另一种 100%，和以前切过去看到的一样。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeyboardOpacityPerModeTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = SettingsPreferences.getPrefsPublic(app)

    @Before fun clean() {
        prefs.edit().clear().commit()
    }

    @Test fun fixedAndFloatingKeepTheirOwnValues() {
        for (landscape in listOf(false, true)) {
            SettingsPreferences.setKeyboardOpacity(app, false, landscape, 0.9f)
            SettingsPreferences.setKeyboardOpacity(app, true, landscape, 0.5f)
            assertEquals(0.9f, SettingsPreferences.getKeyboardOpacity(app, false, landscape), 0f)
            assertEquals(0.5f, SettingsPreferences.getKeyboardOpacity(app, true, landscape), 0f)
        }
    }

    @Test fun switchingModeBackAndForthNeverRewritesOpacity() {
        SettingsPreferences.setKeyboardOpacity(app, false, false, 0.9f)
        SettingsPreferences.setKeyboardOpacity(app, true, false, 0.6f)
        repeat(3) {
            SettingsPreferences.setFloatingMode(app, true, false)
            assertEquals(0.6f, SettingsPreferences.getKeyboardOpacity(app), 0f)
            SettingsPreferences.setFloatingMode(app, false, false)
            assertEquals(0.9f, SettingsPreferences.getKeyboardOpacity(app), 0f)
        }
        assertEquals(0.9f, SettingsPreferences.getKeyboardOpacity(app, false, false), 0f)
        assertEquals(0.6f, SettingsPreferences.getKeyboardOpacity(app, true, false), 0f)
    }

    @Test fun orientationsDoNotShareValues() {
        SettingsPreferences.setKeyboardOpacity(app, false, false, 0.9f)
        SettingsPreferences.setKeyboardOpacity(app, false, true, 0.7f)
        assertEquals(0.9f, SettingsPreferences.getKeyboardOpacity(app, false, false), 0f)
        assertEquals(0.7f, SettingsPreferences.getKeyboardOpacity(app, false, true), 0f)
        assertEquals(1f, SettingsPreferences.getKeyboardOpacity(app, true, false), 0f)
    }

    @Test fun legacySingleValueBelongsToStoredFloatingMode() {
        prefs.edit().putFloat("keyboard_opacity_landscape", 0.5f).putBoolean("floating_mode_landscape", true).commit()
        assertEquals(0.5f, SettingsPreferences.getKeyboardOpacity(app, true, true), 0f)
        assertEquals(1f, SettingsPreferences.getKeyboardOpacity(app, false, true), 0f)
    }

    @Test fun legacySingleValueBelongsToStoredFixedMode() {
        prefs.edit().putFloat("keyboard_opacity", 0.9f).putBoolean("floating_mode", false).commit()
        assertEquals(0.9f, SettingsPreferences.getKeyboardOpacity(app, false, false), 0f)
        assertEquals(1f, SettingsPreferences.getKeyboardOpacity(app, true, false), 0f)
    }

    @Test fun legacySplitHappensOnceThenModesAreIndependent() {
        prefs.edit().putFloat("keyboard_opacity", 0.8f).putBoolean("floating_mode", false).commit()
        SettingsPreferences.setKeyboardOpacity(app, false, false, 0.4f)
        assertEquals(0.4f, SettingsPreferences.getKeyboardOpacity(app, false, false), 0f)
        assertEquals(1f, SettingsPreferences.getKeyboardOpacity(app, true, false), 0f)
        SettingsPreferences.setFloatingMode(app, true, false)
        SettingsPreferences.setKeyboardOpacity(app, true, false, 0.6f)
        assertEquals(0.4f, SettingsPreferences.getKeyboardOpacity(app, false, false), 0f)
    }

    @Test fun valuesStayInsideTheSliderRange() {
        SettingsPreferences.setKeyboardOpacity(app, true, false, 0.1f)
        assertEquals(0.3f, SettingsPreferences.getKeyboardOpacity(app, true, false), 0f)
    }
}
