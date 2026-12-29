package com.kingzcheung.xime.settings

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class HardwareKeyboardPreferencesTest {
    private val context = mock<Context>()
    private val prefs = mock<SharedPreferences>()
    private val editor = mock<SharedPreferences.Editor>()
    private val values = mutableMapOf<String, Boolean>()
    private val sets = mutableMapOf<String, Set<String>>()
    private val strings = mutableMapOf<String, String>()

    @Before fun setUp() {
        whenever(context.getSharedPreferences(any(), any())).thenReturn(prefs)
        whenever(prefs.edit()).thenReturn(editor)
        whenever(prefs.getBoolean(any(), any())).thenAnswer {
            values[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1)
        }
        whenever(editor.putBoolean(any(), any())).thenAnswer {
            values[it.getArgument(0)] = it.getArgument<Boolean>(1)
            editor
        }
        whenever(prefs.getStringSet(any(), org.mockito.kotlin.anyOrNull())).thenAnswer { sets[it.getArgument<String>(0)] }
        whenever(editor.putStringSet(any(), any())).thenAnswer {
            sets[it.getArgument(0)] = it.getArgument<Set<String>>(1).toSet()
            editor
        }
        whenever(prefs.getString(any(), org.mockito.kotlin.anyOrNull())).thenAnswer { strings[it.getArgument<String>(0)] }
        whenever(editor.putString(any(), any())).thenAnswer {
            strings[it.getArgument(0)] = it.getArgument<String>(1)
            editor
        }
    }

    @Test fun passthroughAppsAreEmptyByDefaultAndToggle() {
        // #265：默认没有单独直通的应用。
        assertEquals(emptySet<String>(), HardwareKeyboardPreferences.read(context).passthroughApps)
        HardwareKeyboardPreferences.setPassthroughApp(context, "com.example.remote", true)
        HardwareKeyboardPreferences.setPassthroughApp(context, "com.example.emu", true)
        assertEquals(setOf("com.example.remote", "com.example.emu"), HardwareKeyboardPreferences.read(context).passthroughApps)
        HardwareKeyboardPreferences.setPassthroughApp(context, "com.example.remote", false)
        assertEquals(setOf("com.example.emu"), HardwareKeyboardPreferences.read(context).passthroughApps)
    }

    @Test fun toolbarPositionSurvivesAndStaysInRange() {
        // #849：拖到的位置记在设置里，换输入法、进程重启后还在；不带实体键盘设置的前缀，拖一下不重读设置。
        assertNull(HardwareKeyboardPreferences.toolbarPosition(context))
        HardwareKeyboardPreferences.setToolbarPosition(context, 0.25f, 0.4f)
        assertEquals(0.25f to 0.4f, HardwareKeyboardPreferences.toolbarPosition(context))
        assertTrue(strings.keys.none { it.startsWith(HardwareKeyboardPreferences.PREFIX) })
        HardwareKeyboardPreferences.setToolbarPosition(context, 1.5f, -1f)
        assertEquals(1f to 0f, HardwareKeyboardPreferences.toolbarPosition(context))
        strings["hardware_toolbar_position"] = "x,0.5"
        assertNull(HardwareKeyboardPreferences.toolbarPosition(context))
    }

    @Test fun lastAppIsRememberedForTheSettingsPage() {
        assertNull(HardwareKeyboardPreferences.lastApp(context))
        HardwareKeyboardPreferences.noteLastApp(context, "com.example.remote")
        assertEquals("com.example.remote", HardwareKeyboardPreferences.lastApp(context))
    }

    @Test fun existingUsersKeepAllPagingGroupsWithoutWritingPreferences() {
        values[HardwareKeyboardPreferences.PREFIX + "shift_tap"] = false
        values[HardwareKeyboardPreferences.PREFIX + "follow_cursor"] = false
        val original = values.toMap()

        assertEquals(HardwareKeyboardOptions(shiftTap = false, followCursor = false),
            HardwareKeyboardPreferences.read(context))
        assertEquals(original, values)
    }

    @Test fun associationInWindowIsOnByDefaultAndPersists() {
        assertTrue(HardwareKeyboardPreferences.read(context).associationInWindow)
        HardwareKeyboardPreferences.set(context, "association_in_window", false)
        assertEquals(HardwareKeyboardOptions(associationInWindow = false), HardwareKeyboardPreferences.read(context))
        HardwareKeyboardPreferences.set(context, "association_in_window", true)
        assertEquals(HardwareKeyboardOptions(), HardwareKeyboardPreferences.read(context))
    }

    @Test fun candidateModeAndPositionPersistIndependentlyOfToolbar() {
        whenever(editor.remove(any())).thenAnswer {
            strings.remove(it.getArgument<String>(0))
            values.remove(it.getArgument<String>(0))
            editor
        }
        assertEquals(HardwareCandidateMode.FOLLOW_CURSOR, HardwareKeyboardPreferences.read(context).candidateMode)
        assertNull(HardwareKeyboardPreferences.candidatePosition(context))

        HardwareKeyboardPreferences.setToolbarPosition(context, 0.9f, 0.95f)
        HardwareKeyboardPreferences.setCandidatePosition(context, 0.2f, 0.3f)
        assertEquals(0.9f to 0.95f, HardwareKeyboardPreferences.toolbarPosition(context))
        assertEquals(0.2f to 0.3f, HardwareKeyboardPreferences.candidatePosition(context))

        for (mode in listOf(
            HardwareCandidateMode.FIXED_BOTTOM,
            HardwareCandidateMode.FREE_FLOAT,
            HardwareCandidateMode.FIXED_TOP,
            HardwareCandidateMode.FOLLOW_CURSOR,
        )) {
            HardwareKeyboardPreferences.setCandidateMode(context, mode)
            val opts = HardwareKeyboardPreferences.read(context)
            assertEquals(mode, opts.candidateMode)
            assertEquals(mode == HardwareCandidateMode.FOLLOW_CURSOR, opts.followCursor)
        }
    }

    /** 手柄操作（1.16，用户 11-29 定默认开）：关掉后存下来。 */
    @Test fun gamepadIsOnByDefaultAndPersists() {
        assertTrue(HardwareKeyboardPreferences.read(context).gamepad)
        HardwareKeyboardPreferences.set(context, "gamepad", false)
        assertEquals(HardwareKeyboardOptions(gamepad = false), HardwareKeyboardPreferences.read(context))
        HardwareKeyboardPreferences.set(context, "gamepad", true)
        assertEquals(HardwareKeyboardOptions(), HardwareKeyboardPreferences.read(context))
    }

    @Test fun gamePassthroughIsOffByDefaultAndPersists() {
        assertFalse(HardwareKeyboardPreferences.read(context).gamePassthrough)
        HardwareKeyboardPreferences.set(context, "game_passthrough", true)
        assertEquals(HardwareKeyboardOptions(gamePassthrough = true), HardwareKeyboardPreferences.read(context))
        HardwareKeyboardPreferences.set(context, "game_passthrough", false)
        assertEquals(HardwareKeyboardOptions(), HardwareKeyboardPreferences.read(context))
    }

    @Test fun toolShortcutsAreOnByDefaultAndPersist() {
        assertTrue(HardwareKeyboardPreferences.read(context).toolShortcuts)
        HardwareKeyboardPreferences.set(context, "tool_shortcuts", false)
        assertEquals(HardwareKeyboardOptions(toolShortcuts = false), HardwareKeyboardPreferences.read(context))
        HardwareKeyboardPreferences.set(context, "tool_shortcuts", true)
        assertEquals(HardwareKeyboardOptions(), HardwareKeyboardPreferences.read(context))
    }

    @Test fun showScreenKeyboardIsOffByDefaultAndPersists() {
        assertFalse(HardwareKeyboardPreferences.read(context).showScreenKeyboard)
        HardwareKeyboardPreferences.set(context, "show_screen_keyboard", true)
        assertEquals(HardwareKeyboardOptions(showScreenKeyboard = true), HardwareKeyboardPreferences.read(context))
        HardwareKeyboardPreferences.set(context, "show_screen_keyboard", false)
        assertEquals(HardwareKeyboardOptions(), HardwareKeyboardPreferences.read(context))
    }

    @Test fun arrowKeysDefaultToCandidateSelectionAndPersistAllModes() {
        whenever(editor.remove(any())).thenAnswer {
            strings.remove(it.getArgument<String>(0))
            values.remove(it.getArgument<String>(0))
            editor
        }
        assertEquals(HardwareArrowKeys.CANDIDATE, HardwareKeyboardPreferences.read(context).arrowKeys)
        HardwareKeyboardPreferences.setArrowKeys(context, HardwareArrowKeys.SPELLING)
        assertEquals(HardwareArrowKeys.SPELLING, HardwareKeyboardPreferences.read(context).arrowKeys)
        HardwareKeyboardPreferences.setArrowKeys(context, HardwareArrowKeys.EDITOR)
        assertEquals(HardwareArrowKeys.EDITOR, HardwareKeyboardPreferences.read(context).arrowKeys)
        HardwareKeyboardPreferences.setArrowKeys(context, HardwareArrowKeys.CANDIDATE)
        assertEquals(HardwareArrowKeys.CANDIDATE, HardwareKeyboardPreferences.read(context).arrowKeys)
        assertFalse(strings.containsKey(HardwareKeyboardPreferences.PREFIX + "arrow_keys"))
    }

    @Test fun toolbarCollapseAndCustomSymbolsPersistCleanly() {
        whenever(editor.remove(any())).thenAnswer {
            strings.remove(it.getArgument<String>(0))
            values.remove(it.getArgument<String>(0))
            editor
        }
        val initial = HardwareKeyboardPreferences.read(context)
        assertFalse(initial.toolbarExpanded)
        assertTrue(initial.toolbarPunctuation)
        assertFalse(initial.toolbarSettings)
        assertEquals(emptyList<String>(), initial.toolbarSymbols)
        assertFalse(initial.toolbarSymbolsCollapsed)

        HardwareKeyboardPreferences.set(context, "toolbar_expanded", true)
        HardwareKeyboardPreferences.set(context, "toolbar_settings", true)
        HardwareKeyboardPreferences.set(context, "toolbar_symbols_collapsed", true)
        HardwareKeyboardPreferences.setToolbarSymbols(context, listOf("、", "「」", ",", "、", "  "))
        val updated = HardwareKeyboardPreferences.read(context)
        assertTrue(updated.toolbarExpanded)
        assertTrue(updated.toolbarSettings)
        assertTrue(updated.toolbarSymbolsCollapsed)
        assertEquals(listOf("、", "「」", ","), updated.toolbarSymbols)

        HardwareKeyboardPreferences.setToolbarSymbols(context, emptyList())
        assertEquals(emptyList<String>(), HardwareKeyboardPreferences.read(context).toolbarSymbols)
        assertFalse(strings.containsKey(HardwareKeyboardPreferences.PREFIX + "toolbar_symbols"))
    }

    @Test fun eachPagingChoicePersistsIndependentlyAndDoesNotChangeShortcuts() {
        for (mask in 0..7) {
            HardwareKeyboardPreferences.set(context, "page_minus_equals", mask and 1 != 0)
            HardwareKeyboardPreferences.set(context, "page_brackets", mask and 2 != 0)
            HardwareKeyboardPreferences.set(context, "page_comma_period", mask and 4 != 0)
            assertEquals(HardwareKeyboardOptions(
                pageMinusEquals = mask and 1 != 0,
                pageBrackets = mask and 2 != 0,
                pageCommaPeriod = mask and 4 != 0,
            ), HardwareKeyboardPreferences.read(context))
        }
        assertEquals(3, values.size)
    }
}
