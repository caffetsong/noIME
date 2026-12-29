package com.kingzcheung.xime.keyboard

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.DarkMode
import androidx.compose.material.icons.twotone.LightMode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.builtinStateIcon
import com.kingzcheung.xime.ui.keyboard.stateLabel
import com.kingzcheung.xime.ui.settings.SettingsRoutes
import com.kingzcheung.xime.ui.settings.menuSettingsEntry
import com.kingzcheung.xime.ui.settings.searchSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 菜单里的「深色模式」（用户 12-08：免得每次都进设置里找）：
 * 点一下换深色/浅色，图标跟着现在的明暗变，长按进「显示模式」，新装和已保存过的菜单都有。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class DayNightMenuButtonTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before fun clean() {
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
    }

    @Test fun isAToggleInTheDefaultMenuRightAfterGlass() {
        assertTrue(ToolbarButton.DAY_NIGHT in ToolbarButton.TOGGLES)
        assertTrue(ToolbarButton.DAY_NIGHT in ToolbarButton.CUSTOMIZABLE)
        val menu = QuickActionLayout.defaultMenu(emptyList())
        assertEquals(menu.indexOf(ToolbarButton.GLASS.id) + 1, menu.indexOf(ToolbarButton.DAY_NIGHT.id))
        // 已经放在工具栏上的，默认菜单里不重复。
        assertFalse(ToolbarButton.DAY_NIGHT.id in QuickActionLayout.defaultMenu(listOf(ToolbarButton.DAY_NIGHT.id)))
    }

    @Test fun iconShowsTheCurrentBrightness() {
        val item = ToolbarButtonItem.Builtin(ToolbarButton.DAY_NIGHT)
        assertEquals(Icons.TwoTone.DarkMode, builtinStateIcon(ToolbarButton.DAY_NIGHT, active = true))
        assertEquals(Icons.TwoTone.LightMode, builtinStateIcon(ToolbarButton.DAY_NIGHT, active = false))
        assertEquals("深色模式", item.stateLabel(active = true))
        assertEquals("浅色模式", item.stateLabel(active = false))
        // 别的按钮不受影响
        assertEquals(ToolbarButton.GLASS.icon, builtinStateIcon(ToolbarButton.GLASS, active = true))
        assertEquals(FullWidthIcon, builtinStateIcon(ToolbarButton.FULL_SHAPE, active = true))
    }

    @Test fun longPressOpensDisplayModeAndSearchFindsIt() {
        val entry = menuSettingsEntry(ToolbarButtonItem.Builtin(ToolbarButton.DAY_NIGHT))
        assertEquals("显示模式", entry?.anchor)
        assertEquals(SettingsRoutes.Theme, entry?.target)
        assertEquals("显示模式", searchSettings("深色模式").first().title)
        assertEquals("显示模式", searchSettings("夜间模式").first().title)
    }

    /** 已保存过菜单的人：放进去一次，紧跟玻璃；拿掉以后不再放回。 */
    @Test fun savedMenuGetsItOnceAfterGlass() {
        SettingsPreferences.setQuickActions(app, QuickActionLayout(listOf("voice"), listOf("settings", "glass", "sound", "arrange")))
        val menu = SettingsPreferences.getMenuButtons(app)
        assertEquals(menu.indexOf("glass") + 1, menu.indexOf(ToolbarButton.DAY_NIGHT.id))

        SettingsPreferences.setQuickActions(app, QuickActionLayout(listOf("voice"), menu - ToolbarButton.DAY_NIGHT.id))
        assertFalse(ToolbarButton.DAY_NIGHT.id in SettingsPreferences.getMenuButtons(app))
    }

    /** 自己放到工具栏上的，不再往菜单里塞一个。 */
    @Test fun notAddedToTheMenuWhenAlreadyOnTheToolbar() {
        SettingsPreferences.setQuickActions(app, QuickActionLayout(listOf("voice", ToolbarButton.DAY_NIGHT.id),
            listOf("settings", "glass", "arrange")))
        assertFalse(ToolbarButton.DAY_NIGHT.id in SettingsPreferences.getMenuButtons(app))
        assertTrue(ToolbarButton.DAY_NIGHT.id in SettingsPreferences.getToolbarButtons(app))
    }
}
