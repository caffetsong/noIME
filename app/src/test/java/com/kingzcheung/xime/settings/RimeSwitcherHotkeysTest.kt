package com.kingzcheung.xime.settings

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 覆盖 GitHub #1121：
 * - Rime `switcher/hotkeys`（含 `build/default.yaml`、扁平 `switcher/hotkeys:`、`switcher/hotkeys/+` 与空列表）解析与按键匹配；
 * - 未配置的快捷键（如 Ctrl+C / Ctrl+V / F5）绝不误拦截；
 * - `SchemaManager.resolveSchemaSwitches` 优先读取部署产物 `build/<schema>.schema.yaml`（含 `.custom.yaml` 补丁）。
 */
class RimeSwitcherHotkeysTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `解析标准热键并精确匹配修饰键`() {
        val f4 = RimeSwitcherHotkeys.parseHotkey("F4")!!
        val ctrlGrave = RimeSwitcherHotkeys.parseHotkey("Control+grave")!!
        val shiftCtrl0 = RimeSwitcherHotkeys.parseHotkey("Shift+Control+0")!!

        assertTrue(f4.matches(KeyEvent.KEYCODE_F4, ctrl = false, shift = false, alt = false, meta = false))
        assertFalse("Alt+F4 不应匹配裸 F4", f4.matches(KeyEvent.KEYCODE_F4, ctrl = false, shift = false, alt = true, meta = false))
        assertTrue(ctrlGrave.matches(KeyEvent.KEYCODE_GRAVE, ctrl = true, shift = false, alt = false, meta = false))
        assertFalse("裸反引号不应匹配 Control+grave", ctrlGrave.matches(KeyEvent.KEYCODE_GRAVE, ctrl = false, shift = false, alt = false, meta = false))
        assertTrue(shiftCtrl0.matches(KeyEvent.KEYCODE_0, ctrl = true, shift = true, alt = false, meta = false))
        assertFalse("未配置的 Ctrl+C 不匹配", listOf(f4, ctrlGrave, shiftCtrl0).any {
            it.matches(KeyEvent.KEYCODE_C, ctrl = true, shift = false, alt = false, meta = false)
        })
        assertEquals(null, RimeSwitcherHotkeys.parseHotkey("Release+Control_L"))
    }

    @Test
    fun `优先从build_default读取编译后的switcher_hotkeys`() {
        val buildDefault = temp.newFile("build_default.yaml").apply {
            writeText(
                """
                __build_info:
                  rime_version: 1.11.2
                switcher:
                  caption: "〔方案选单〕"
                  hotkeys:
                    - F4
                    - Control+grave
                    - Control+0
                """.trimIndent()
            )
        }
        val custom = temp.newFile("default.custom.yaml").apply {
            writeText("patch:\n  switcher/hotkeys:\n    - Alt+F9\n")
        }
        val base = temp.newFile("default.yaml")

        val hotkeys = RimeSwitcherHotkeys.resolveFromFiles(buildDefault, custom, base)
        assertEquals(
            listOf(
                RimeHotkey(KeyEvent.KEYCODE_F4),
                RimeHotkey(KeyEvent.KEYCODE_GRAVE, ctrl = true),
                RimeHotkey(KeyEvent.KEYCODE_0, ctrl = true),
            ),
            hotkeys,
        )
    }

    @Test
    fun `未部署时支持default_custom扁平switcher_hotkeys与追加语法`() {
        val missingBuild = temp.root.resolve("missing_build.yaml")
        val base = temp.newFile("default.yaml").apply {
            writeText("switcher:\n  hotkeys:\n    - Control+grave\n")
        }
        val flatCustom = temp.newFile("flat_default.custom.yaml").apply {
            writeText(
                """
                patch:
                  switcher/hotkeys:
                    - F4
                    - Control+grave
                    - Control+0
                """.trimIndent()
            )
        }
        assertEquals(
            listOf(
                RimeHotkey(KeyEvent.KEYCODE_F4),
                RimeHotkey(KeyEvent.KEYCODE_GRAVE, ctrl = true),
                RimeHotkey(KeyEvent.KEYCODE_0, ctrl = true),
            ),
            RimeSwitcherHotkeys.resolveFromFiles(missingBuild, flatCustom, base),
        )

        val appendCustom = temp.newFile("append_default.custom.yaml").apply {
            writeText("patch:\n  switcher/hotkeys/+:\n    - F4\n")
        }
        assertEquals(
            listOf(
                RimeHotkey(KeyEvent.KEYCODE_GRAVE, ctrl = true),
                RimeHotkey(KeyEvent.KEYCODE_F4),
            ),
            RimeSwitcherHotkeys.resolveFromFiles(missingBuild, appendCustom, base),
        )
    }

    @Test
    fun `显式清空hotkeys返回空列表不强行兜底`() {
        val buildDefault = temp.newFile("empty_build_default.yaml").apply {
            writeText("switcher:\n  hotkeys: []\n")
        }
        val missing = temp.root.resolve("none.yaml")
        assertTrue(RimeSwitcherHotkeys.resolveFromFiles(buildDefault, missing, missing).isEmpty())
    }

    @Test
    fun `resolveSchemaSwitches优先读build产物中的patched开关`() {
        val source = temp.newFile("demo.schema.yaml").apply {
            writeText(
                """
                schema:
                  schema_id: demo
                  name: Demo
                switches:
                  - name: ascii_mode
                    states: [ 中文, 英文 ]
                """.trimIndent()
            )
        }
        val build = temp.newFile("build_demo.schema.yaml").apply {
            writeText(
                """
                __build_info:
                  rime_version: 1.11.2
                schema:
                  schema_id: demo
                  name: Demo
                switches:
                  - name: ascii_mode
                    states: [ 中文, 英文 ]
                  - name: custom_filter
                    states: [ 正常, 滤镜开 ]
                    reset: 1
                  - options: [ zh_simp, zh_tw, zh_hk ]
                    states: [ 简, 臺, 港 ]
                    reset: 1
                """.trimIndent()
            )
        }

        val resolved = SchemaManager.resolveSchemaSwitches(build, source)
        assertEquals(3, resolved.size)
        assertEquals("custom_filter", resolved[1].name)
        assertEquals(listOf("正常", "滤镜开"), resolved[1].states)
        assertEquals(1, resolved[1].reset)
        assertEquals(listOf("zh_simp", "zh_tw", "zh_hk"), resolved[2].options)
        assertEquals(1, resolved[2].reset)

        val fallback = SchemaManager.resolveSchemaSwitches(temp.root.resolve("absent.yaml"), source)
        assertEquals(listOf("ascii_mode"), fallback.map { it.name })
    }
}
