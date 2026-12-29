package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.LayoutKind
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 发版前 P0 门禁：键盘尺寸相关的纯计算在任何宿主尺寸下都不抛异常、不出 NaN/负尺寸、框不出界。
 *
 * 1.16.10 首帧宿主宽 0 时 coerceIn(1.dp, maxWidth) 抛异常，很多人键盘打不开。当时的测试只量了 411、960 两种宽，
 * 0 宽、半像素、动画中间帧都没量过。这里把每个函数在同一张尺寸表上全部跑一遍：
 * 0、0.5、1、411、960、2048 dp，三种密度，加上从 0 长到真实尺寸、从真实尺寸缩回 0 的动画中间帧和弹簧回弹的微小负值。
 * 新加尺寸计算函数时把它加进来（见 /mnt/project-files/quality-1213/release-gate.md）。
 */
class KeyboardSizePropertyTest {
    private val sizesDp = listOf(0f, 0.5f, 1f, 411f, 960f, 2048f)
    private val densities = listOf(1f, 2.625f, 4f)

    /** 动画中间帧：0 → 411 → 0，十分之一一步；弹簧回弹会短暂给出 -0.5 这种值。 */
    private val animationDp = (0..10).map { 411f * it / 10f } + listOf(-0.5f, 410.5f, 411.4f)

    private val allDp = (sizesDp + animationDp).distinct()

    private fun Float.ok() = isFinite()

    private fun check(what: String, condition: Boolean) {
        if (!condition) fail(what)
    }

    private fun run(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is AssertionError) throw e
            throw AssertionError("$what 抛了 ${e::class.simpleName}: ${e.message}", e)
        }
    }

    private fun ResizeRect.sane(what: String, hostWidth: Float, hostHeight: Float) {
        check("$what 有 NaN/无穷：$this", left.ok() && top.ok() && right.ok() && bottom.ok())
        check("$what 宽高为负：$this", width >= 0f && height >= 0f)
        if (hostWidth >= 1f && hostHeight >= 1f) {
            val slack = 0.01f
            check("$what 左右出界（宿主 $hostWidth×$hostHeight）：$this", left >= -slack && right <= hostWidth + slack)
            check("$what 上下出界（宿主 $hostWidth×$hostHeight）：$this", top >= -slack && bottom <= hostHeight + slack)
        }
    }

    @Test fun viewportAndKeyboardFramesSurviveEveryHostSize() {
        for (density in densities) for (wDp in allDp) for (hDp in allDp) {
            val w = wDp * density
            val h = hDp * density
            val tag = "宿主 ${wDp}×${hDp}dp @${density}x"
            run("floatingViewportBounds $tag") {
                floatingViewportBounds(w, h, 48f * density).sane("floatingViewportBounds $tag", w, h)
            }
            for (cardDp in listOf(0f, 0.5f, 335f, 411f, 2048f)) {
                val card = cardDp * density
                run("floatingCardRect $tag 卡宽 $cardDp") {
                    floatingCardRect(w, h, card, 290f * density, 38f * density, 16f * density, 48f * density)
                        .sane("floatingCardRect $tag 卡宽 $cardDp", w, h)
                }
                run("fixedKeyboardRect $tag 卡宽 $cardDp") {
                    fixedKeyboardRect(w, h, 290f * density, 8f * density, 48f * density, card, 38f * density, density)
                        .sane("fixedKeyboardRect $tag 卡宽 $cardDp", w, h)
                }
            }
            run("KeyboardDockTarget.rectInHost $tag") {
                KeyboardDockTarget(335, 290, 38, 8, 48).rectInHost(w, h, density).sane("rectInHost $tag", w, h)
            }
            run("resizeControlsRect $tag") {
                val frame = fixedKeyboardRect(w, h, 290f * density, 8f * density, 48f * density, density = density)
                for (floating in listOf(false, true)) {
                    val controls = resizeControlsRect(frame, density, floating, 24f * density)
                    check("resizeControlsRect $tag 有 NaN：$controls",
                        controls.left.ok() && controls.top.ok() && controls.right.ok() && controls.bottom.ok())
                }
            }
        }
    }

    @Test fun panelGridsAndControlScaleSurviveEverySize() {
        for (wDp in allDp) for (hDp in allDp) {
            val tag = "${wDp}×${hDp}dp"
            run("symbolGridGeometry $tag") {
                val g = symbolGridGeometry(wDp, hDp)
                check("symbolGridGeometry $tag：$g", g.columns >= 1 && g.rowHeightDp.ok() && g.rowHeightDp > 0f)
            }
            run("emojiGridGeometry $tag") {
                val g = emojiGridGeometry(wDp, hDp)
                check("emojiGridGeometry $tag：$g", g.columns >= 1 && g.rowHeightDp.ok() && g.rowHeightDp > 0f)
            }
            run("resizeControlScale $tag") {
                val s = resizeControlScale(wDp, hDp)
                check("resizeControlScale $tag = $s", s.ok() && s > 0f)
            }
        }
    }

    @Test fun savedAndDefaultKeyboardSizesFitEveryAvailableWidth() {
        val widths = allDp.map { it.toInt() }.distinct() + listOf(-1)
        val limits = LayoutKind.entries.flatMap { kind ->
            listOf(false, true).map { split -> "$kind split=$split" to KeyboardAspectLimits.forLayout(kind, split) }
        }
        for (available in widths) for ((name, limit) in limits) for (requested in listOf(0, 1, 335, 411, 5000))
            for (height in listOf(0, 1, 290, 5000)) for (custom in listOf(false, true)) {
                val tag = "$name 可用宽 $available 要 ${requested}×$height custom=$custom"
                run("protectKeyboardSize $tag") {
                    val p = protectKeyboardSize(available, requested, height, 38, limit, customSize = custom)
                    check("protectKeyboardSize $tag → $p", p.width >= 1 && p.height >= 1 &&
                        p.width <= maxOf(1, available))
                }
            }
        for (available in widths) for (availableHeight in listOf(-1, 0, 1, 200, 440, 520, 2048))
            for (calibrated in listOf(null, 0f, Float.NaN, 9f)) {
                val tag = "可用 ${available}×$availableHeight 校准 $calibrated"
                run("defaultLetterKeyboardSize $tag") {
                    val defaults = LetterKeyboardDefaults(availableHeight, calibratedMaxCellWidthDp = calibrated)
                    val p = protectKeyboardSize(available, available, 290, 0, KeyboardAspectLimits.Letters,
                        letterDefaults = defaults)
                    check("defaultLetterKeyboardSize $tag → $p", p.width >= 1 && p.height >= 1)
                }
            }
    }

    @Test fun clipboardPanelBoundsSurviveEveryScreen() {
        val heights = listOf(-1, 0, 1, 290, 640, 2048)
        for (normal in heights) for (screen in heights) for (reserved in heights) {
            val tag = "normal $normal screen $screen reserved $reserved"
            run("clipboardPanelBounds $tag") {
                val b = clipboardPanelBounds(normal, screen, reserved)
                assertTrue("clipboardPanelBounds $tag → $b", b.collapsed >= 1 && b.expanded >= b.collapsed)
            }
        }
    }
}
