package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareToolbarGeometryTest {
    @Test fun candidateRoutingUsesTheSameVisibleSurfaceAsTheToolbar() {
        for (width in listOf(336f, 600f, 1400f)) {
            assertTrue(hardwareToolbarCanShowCandidates(width, 600f, HardwareToolbarPosition(), true))
            assertTrue(hardwareToolbarCanShowCandidates(width, 600f, HardwareToolbarPosition(.5f, .4f), true))
            for (side in listOf(0f, 1f)) {
                assertTrue(!hardwareToolbarCanShowCandidates(width, 600f, HardwareToolbarPosition(side, .4f), true))
                assertTrue(hardwareToolbarCanShowCandidates(width, 600f, HardwareToolbarPosition(side, 1f), true))
                assertTrue(hardwareToolbarCanShowCandidates(width, 600f, HardwareToolbarPosition(side, .4f), false))
            }
        }
        assertTrue(!hardwareToolbarCanShowCandidates(335f, 600f, HardwareToolbarPosition(), true))
    }
    @Test fun defaultIsBottomCenteredWithinRealHost() {
        val geometry = hardwareToolbarGeometry(900, 600, 232, 56, 8)
        assertEquals(HardwareToolbarOffset(334f, 536f), geometry.offset(HardwareToolbarPosition()))
    }

    @Test fun releaseOnlySnapsNearEdgesOrCenterAndKeepsFreeTravel() {
        val geometry = hardwareToolbarGeometry(900, 600, 232, 56, 8)
        for ((fraction, dock) in listOf(0.03f to 0f, 0.24f to 0.24f, 0.49f to 0.5f, 0.7f to 0.7f, 0.76f to 0.76f, 0.98f to 1f)) {
            val offset = geometry.offset(HardwareToolbarPosition(fraction, 0.35f))
            val result = geometry.positionAt(offset.x, offset.y, HardwareToolbarPosition())
            assertEquals(dock, result.xFraction, 0.0001f)
            assertEquals(0.35f, result.yFraction, 0.0001f)
        }
    }

    @Test fun movingBeforeReleaseDoesNotSnapOrLeaveHost() {
        val geometry = hardwareToolbarGeometry(900, 600, 232, 56, 8)
        val offset = geometry.offset(HardwareToolbarPosition(0.37f, 0.62f))
        val result = geometry.positionAt(offset.x, offset.y, HardwareToolbarPosition(), snapX = false)
        assertEquals(0.37f, result.xFraction, 0.0001f)
        assertEquals(0.62f, result.yFraction, 0.0001f)
        assertEquals(HardwareToolbarOffset(8f, 536f), geometry.constrain(-300f, 3000f))
    }

    @Test fun savedPositionAdaptsToRotationSplitAndToolbarExpansion() {
        val position = HardwareToolbarPosition(1f, 0.4f)
        for ((width, height) in listOf(900 to 600, 600 to 900, 260 to 480)) {
            for (toolbarHeight in listOf(56, 104)) {
                val geometry = hardwareToolbarGeometry(width, height, 232, toolbarHeight, 8)
                val offset = geometry.offset(position)
                assertEquals((width - 232 - 8).toFloat(), offset.x, 0.0001f)
                assertTrue(offset.y >= 8f && offset.y + toolbarHeight <= height - 8f)
                val restored = geometry.positionAt(offset.x, offset.y, position)
                assertEquals(position.xFraction, restored.xFraction, 0.0001f)
                assertEquals(position.yFraction, restored.yFraction, 0.0001f)
            }
        }
    }

    @Test fun noTravelPreservesExistingDockAndTinyHostsStayValid() {
        val geometry = hardwareToolbarGeometry(48, 48, 48, 48, 8)
        val position = HardwareToolbarPosition(1f, 0.7f)
        assertEquals(HardwareToolbarOffset(0f, 0f), geometry.offset(position))
        assertEquals(position, geometry.positionAt(50f, 50f, position))
        assertEquals(HardwareToolbarOffset(0f, 0f), hardwareToolbarGeometry(0, 0, 232, 56, 8).offset(position))
        assertEquals(HardwareToolbarOffset(1f, 2f), hardwareToolbarGeometry(50, 52, 48, 48, 8).offset(position))
    }

    @Test fun restoredInvalidFractionsReturnToSafeDefaults() {
        val geometry = hardwareToolbarGeometry(900, 600, 232, 56, 8)
        assertEquals(geometry.offset(HardwareToolbarPosition()), geometry.offset(HardwareToolbarPosition(Float.NaN, Float.POSITIVE_INFINITY)))
        assertEquals(HardwareToolbarOffset(8f, 536f), geometry.offset(HardwareToolbarPosition(-3f, 7f)))
    }

    @Test fun narrowLayoutsAlwaysRetainKeyboardRecovery() {
        assertEquals(HardwareToolbarMode.FULL, hardwareToolbarMode(232f))
        assertEquals(HardwareToolbarMode.COMPACT, hardwareToolbarMode(231f))
        assertEquals(HardwareToolbarMode.COMPACT, hardwareToolbarMode(184f))
        assertEquals(HardwareToolbarMode.KEYBOARD_ONLY, hardwareToolbarMode(183f))
        assertEquals(HardwareToolbarMode.KEYBOARD_ONLY, hardwareToolbarMode(48f))
        assertEquals(HardwareToolbarMode.KEYBOARD_ONLY, hardwareToolbarMode(0f))
    }
    @org.junit.Test fun editorAvoidanceMovesOnlyWhenNeededAndStaysInsideHost() {
        val g = hardwareToolbarGeometry(800, 600, 232, 56, 8)
        val start = g.offset(HardwareToolbarPosition())
        val far = HardwareCandidateExclusion(10, 10, 100, 50)
        org.junit.Assert.assertEquals(start, avoidHardwareEditor(g, start, 232, 56, far, 12))
        val editor = HardwareCandidateExclusion(250, 500, 550, 590)
        val moved = avoidHardwareEditor(g, start, 232, 56, editor, 12)
        org.junit.Assert.assertTrue(moved.y + 56 <= editor.top - 12)
        org.junit.Assert.assertTrue(moved.x in g.minX..g.maxX && moved.y in g.minY..g.maxY)
        org.junit.Assert.assertEquals(start, g.offset(HardwareToolbarPosition()))
        val covered = avoidHardwareEditor(g, start, 232, 56, HardwareCandidateExclusion(0, 0, 800, 600), 12)
        org.junit.Assert.assertTrue(covered.x in g.minX..g.maxX && covered.y in g.minY..g.maxY)
    }

    // 他 12-16：平板分屏，Obsidian 正文只占半屏。工具条在底部、光标在第 4 行，工具条不该被挤到正文上面去。
    @Test fun tallEditorsOnlyAvoidTheTypingLine() {
        val note = com.kingzcheung.xime.service.HardwareCursorAnchor(430f, 330f, 1380f, 1180f)     // 分屏里的笔记正文：半屏宽、几乎整屏高
        val caret = com.kingzcheung.xime.service.HardwareCursorAnchor(500f, 350f, 502f, 390f)      // 正在打字的第 4 行
        val area = hardwareToolbarAvoidArea(note, caret, 2000f, 1250f, 36f)!!
        assertEquals(350f, area.top)
        assertEquals(390f, area.bottom)
        val g = hardwareToolbarGeometry(2000, 1250, 466, 64, 16)
        val bottom = g.offset(HardwareToolbarPosition())
        val exclusion = HardwareCandidateExclusion(area.left.toInt(), area.top.toInt(), area.right.toInt(), area.bottom.toInt())
        assertEquals(bottom, avoidHardwareEditor(g, bottom, 466, 64, exclusion, 24))
        // 矮的聊天框照旧整个避开。
        val chat = com.kingzcheung.xime.service.HardwareCursorAnchor(1410f, 950f, 1980f, 1090f)
        assertEquals(chat, hardwareToolbarAvoidArea(chat, com.kingzcheung.xime.service.HardwareCursorAnchor(1430f, 990f, 1432f, 1030f), 2000f, 1250f, 36f))
        // 不知道光标时退回整个输入框。
        assertEquals(note, hardwareToolbarAvoidArea(note, null, 2000f, 1250f, 36f))
    }

    @Test fun bottomDockOnlyNearTheBottomCentreAndCornersStayOnTheSides() {
        val geometry = hardwareToolbarGeometry(900, 600, 232, 56, 8)
        val middle = (geometry.minX + geometry.maxX) / 2
        for (x in listOf(middle - 30f, middle, middle + 30f)) {
            assertEquals(HardwareToolbarPosition(), geometry.positionAt(x, geometry.maxY - 20f, HardwareToolbarPosition()))
            assertEquals(HardwareToolbarPosition(), geometry.positionAt(x, geometry.maxY, HardwareToolbarPosition()))
        }
        // Lower corners dock to the side, the rest of the bottom edge stays where it was dropped.
        for ((x, dock) in listOf(geometry.minX to 0f, geometry.maxX to 1f, 150f to null, middle - 60f to null)) {
            for (y in listOf(geometry.maxY - 20f, geometry.maxY)) {
                val result = geometry.positionAt(x, y, HardwareToolbarPosition())
                assertTrue(!result.isBottomDocked(true))
                if (dock != null) assertEquals(dock, result.xFraction, 0f)
                else assertTrue(result.xFraction > 0f && result.xFraction < 1f && result.xFraction != 0.5f)
                assertTrue(result.yFraction > 0.9f)
            }
        }
        val free = geometry.positionAt(200f, geometry.maxY - 40f, HardwareToolbarPosition())
        assertTrue(!free.isBottomDocked(true))
        assertTrue(free.xFraction > 0f && free.xFraction < 1f)
        val unsnapped = geometry.positionAt(200f, geometry.maxY - 1f, HardwareToolbarPosition(), snapX = false)
        assertTrue(unsnapped.yFraction < 1f)
        assertTrue(!HardwareToolbarPosition().isBottomDocked(false))
    }

    @Test fun bottomStripFitsPortraitLandscapeAndSplitHosts() {
        for (width in listOf(336, 600, 1400)) {
            val stripWidth = minOf(720, width - 16)
            val geometry = hardwareToolbarGeometry(width, 500, stripWidth, 56, 8)
            val offset = geometry.offset(HardwareToolbarPosition())
            assertEquals(width / 2f, offset.x + stripWidth / 2f, 0.01f)
            assertEquals(492f, offset.y + 56f, 0.01f)
            assertTrue(offset.x >= 8 && offset.x + stripWidth <= width - 8)
            val released = geometry.positionAt(offset.x, offset.y - 100f, HardwareToolbarPosition())
            assertTrue(!released.isBottomDocked(true))
        }
    }

    @Test
    fun phonePortraitStripFoldsAuxiliaryActionsButTabletKeepsThem() {
        // S23 Ultra 竖屏 411dp 去掉边距约 395dp；平板竖屏条宽取上限 720dp。
        assertTrue(hardwareCandidateStripIsCompact(395f))
        assertTrue(!hardwareCandidateStripIsCompact(720f))
    }
}
