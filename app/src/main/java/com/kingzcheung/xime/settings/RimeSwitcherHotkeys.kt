package com.kingzcheung.xime.settings

import android.content.Context
import android.view.KeyEvent
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlScalar
import java.io.File

/**
 * Rime `switcher/hotkeys` 的单条按键定义，用于按用户实际配置决定是否拦截
 * `F4`、`Control+grave`、`Control+0` 等组合唤起方案选单，未配置的组合继续放行给宿主应用（GitHub #1121）。
 */
internal data class RimeHotkey(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
) {
    fun matches(keyCode: Int, ctrl: Boolean, shift: Boolean, alt: Boolean, meta: Boolean): Boolean =
        this.keyCode == keyCode && this.ctrl == ctrl && this.shift == shift && this.alt == alt && this.meta == meta
}

internal object RimeSwitcherHotkeys {
    val DEFAULT_HOTKEYS: List<RimeHotkey> = listOf(
        RimeHotkey(KeyEvent.KEYCODE_F4),
        RimeHotkey(KeyEvent.KEYCODE_GRAVE, ctrl = true),
        RimeHotkey(KeyEvent.KEYCODE_0, ctrl = true),
        RimeHotkey(KeyEvent.KEYCODE_0, ctrl = true, shift = true),
    )

    @Volatile private var cachedKey: String = ""
    @Volatile private var cachedHotkeys: List<RimeHotkey> = DEFAULT_HOTKEYS

    /** 读取当前生效的 `switcher/hotkeys`（带文件 mtime 缓存，可在主线程安全调用）。 */
    fun load(context: Context): List<RimeHotkey> {
        val buildDefault = File(SchemaManager.getBuildDir(context), "default.yaml")
        val rimeDir = SchemaManager.getRimeDir(context)
        val defaultCustom = File(rimeDir, "default.custom.yaml")
        val defaultYaml = File(rimeDir, "default.yaml")
        val stamp = buildString {
            for (f in listOf(buildDefault, defaultCustom, defaultYaml)) {
                append(f.path).append(':')
                if (f.isFile) append(f.lastModified()).append(':').append(f.length()) else append('-')
                append('|')
            }
        }
        if (stamp == cachedKey) return cachedHotkeys
        val resolved = resolveFromFiles(buildDefault, defaultCustom, defaultYaml)
        cachedHotkeys = resolved
        cachedKey = stamp
        return resolved
    }

    /** 主动失效缓存（部署或配置更新后调用）。 */
    fun invalidateCache() {
        cachedKey = ""
    }

    internal fun resolveFromFiles(buildDefault: File, defaultCustom: File, defaultYaml: File): List<RimeHotkey> {
        if (buildDefault.isFile) {
            runCatching { extractRawHotkeys(buildDefault.readText()) }.getOrNull()?.let { raw ->
                return raw.mapNotNull(::parseHotkey).distinct()
            }
        }
        val base = if (defaultYaml.isFile) {
            runCatching { extractRawHotkeys(defaultYaml.readText()) }.getOrNull()
        } else null
        if (defaultCustom.isFile) {
            runCatching { extractCustomHotkeys(defaultCustom.readText(), base) }.getOrNull()?.let { raw ->
                return raw.mapNotNull(::parseHotkey).distinct()
            }
        }
        if (base != null) return base.mapNotNull(::parseHotkey).distinct()
        return DEFAULT_HOTKEYS
    }

    /**
     * 从标准 YAML（如 `build/default.yaml` 或 `default.yaml`）读取 `switcher/hotkeys`。
     * 返回 null 表示文件里未声明该键；返回空列表表示显式配置为空列表 `[]`。
     */
    internal fun extractRawHotkeys(yamlText: String): List<String>? {
        val cleaned = yamlText.trimStart('\uFEFF')
        val root = runCatching { SchemaManager.yaml.parseToYamlNode(cleaned) as? YamlMap }.getOrNull()
        if (root != null) {
            findNestedHotkeys(root)?.let { return it }
        }
        return extractHotkeysByScan(cleaned)
    }

    /**
     * 从 `default.custom.yaml` 读取 `patch` 下的 `switcher/hotkeys`、`switcher/hotkeys/+` 或嵌套 `switcher.hotkeys`。
     */
    internal fun extractCustomHotkeys(yamlText: String, base: List<String>? = null): List<String>? {
        val cleaned = yamlText.trimStart('\uFEFF')
        val root = runCatching { SchemaManager.yaml.parseToYamlNode(cleaned) as? YamlMap }.getOrNull()
        if (root != null) {
            val holder = (root.entry("patch") as? YamlMap) ?: root
            holder.entry("switcher/hotkeys")?.let { return yamlStringList(it) }
            holder.entry("switcher/hotkeys/+")?.let { added ->
                return (base.orEmpty() + yamlStringList(added)).distinct()
            }
            findNestedHotkeys(holder)?.let { return it }
        }
        return extractHotkeysByScan(cleaned)
    }

    private fun findNestedHotkeys(map: YamlMap): List<String>? {
        val switcher = map.entry("switcher") as? YamlMap ?: return null
        val hotkeys = switcher.entry("hotkeys") ?: return null
        return yamlStringList(hotkeys)
    }

    private fun YamlMap.entry(key: String): YamlNode? =
        entries.entries.firstOrNull { it.key.content == key }?.value

    private fun yamlStringList(node: YamlNode): List<String> = when (node) {
        is YamlList -> node.items.mapNotNull { (it as? YamlScalar)?.content?.trim()?.takeIf(String::isNotEmpty) }
        is YamlScalar -> listOfNotNull(node.content.trim().takeIf(String::isNotEmpty))
        else -> emptyList()
    }

    /** YAML 解析失败（例如文件含非标准键）时的纯文本降级扫描。 */
    private fun extractHotkeysByScan(yamlText: String): List<String>? {
        val lines = yamlText.lines()
        var inSwitcher = false
        var switcherIndent = -1
        for (i in lines.indices) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = line.takeWhile { it == ' ' }.length
            if (inSwitcher && indent <= switcherIndent) inSwitcher = false
            if (trimmed.startsWith("switcher/hotkeys:") || (inSwitcher && trimmed.startsWith("hotkeys:"))) {
                val inline = trimmed.substringAfter(':').substringBefore('#').trim()
                if (inline.startsWith("[") && inline.endsWith("]")) {
                    return inline.removePrefix("[").removeSuffix("]").split(',')
                        .map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
                }
                val result = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size) {
                    val next = lines[j]
                    val nt = next.trim()
                    if (nt.isEmpty() || nt.startsWith("#")) { j++; continue }
                    val ni = next.takeWhile { it == ' ' }.length
                    if (ni <= indent && !nt.startsWith("-")) break
                    if (nt.startsWith("-")) {
                        val value = nt.removePrefix("-").substringBefore('#').trim().trim('"', '\'')
                        if (value.isNotEmpty()) result.add(value)
                    } else break
                    j++
                }
                return result
            }
            if (trimmed == "switcher:") {
                inSwitcher = true
                switcherIndent = indent
            }
        }
        return null
    }

    /** 解析 Rime 按键描述，如 `F4`、`Control+grave`、`Shift+Control+0`、`Alt+F4`。 */
    internal fun parseHotkey(spec: String): RimeHotkey? {
        val tokens = spec.trim().split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        var ctrl = false
        var shift = false
        var alt = false
        var meta = false
        var keyToken: String? = null
        for (token in tokens) {
            when (token.lowercase()) {
                "release" -> return null // 松手修饰键不走按下拦截
                "control", "ctrl", "control_l", "control_r" -> ctrl = true
                "shift", "shift_l", "shift_r" -> shift = true
                "alt", "alt_l", "alt_r" -> alt = true
                "super", "meta", "super_l", "super_r", "meta_l", "meta_r" -> meta = true
                else -> {
                    if (keyToken != null) return null
                    keyToken = token
                }
            }
        }
        val main = keyToken ?: return null
        val (keyCode, impliedShift) = resolveKeyToken(main) ?: return null
        return RimeHotkey(
            keyCode = keyCode,
            ctrl = ctrl,
            shift = shift || impliedShift,
            alt = alt,
            meta = meta,
        )
    }

    private fun resolveKeyToken(token: String): Pair<Int, Boolean>? {
        val lower = token.lowercase()
        when (lower) {
            "f1" -> return KeyEvent.KEYCODE_F1 to false
            "f2" -> return KeyEvent.KEYCODE_F2 to false
            "f3" -> return KeyEvent.KEYCODE_F3 to false
            "f4" -> return KeyEvent.KEYCODE_F4 to false
            "f5" -> return KeyEvent.KEYCODE_F5 to false
            "f6" -> return KeyEvent.KEYCODE_F6 to false
            "f7" -> return KeyEvent.KEYCODE_F7 to false
            "f8" -> return KeyEvent.KEYCODE_F8 to false
            "f9" -> return KeyEvent.KEYCODE_F9 to false
            "f10" -> return KeyEvent.KEYCODE_F10 to false
            "f11" -> return KeyEvent.KEYCODE_F11 to false
            "f12" -> return KeyEvent.KEYCODE_F12 to false
            "grave", "`" -> return KeyEvent.KEYCODE_GRAVE to false
            "asciitilde", "~" -> return KeyEvent.KEYCODE_GRAVE to true
            "space" -> return KeyEvent.KEYCODE_SPACE to false
            "tab" -> return KeyEvent.KEYCODE_TAB to false
            "escape", "esc" -> return KeyEvent.KEYCODE_ESCAPE to false
            "return", "enter" -> return KeyEvent.KEYCODE_ENTER to false
            "backspace" -> return KeyEvent.KEYCODE_DEL to false
            "minus", "-" -> return KeyEvent.KEYCODE_MINUS to false
            "equal", "=" -> return KeyEvent.KEYCODE_EQUALS to false
            "bracketleft", "[" -> return KeyEvent.KEYCODE_LEFT_BRACKET to false
            "bracketright", "]" -> return KeyEvent.KEYCODE_RIGHT_BRACKET to false
            "backslash", "\\" -> return KeyEvent.KEYCODE_BACKSLASH to false
            "semicolon", ";" -> return KeyEvent.KEYCODE_SEMICOLON to false
            "apostrophe", "'" -> return KeyEvent.KEYCODE_APOSTROPHE to false
            "comma", "," -> return KeyEvent.KEYCODE_COMMA to false
            "period", "." -> return KeyEvent.KEYCODE_PERIOD to false
            "slash", "/" -> return KeyEvent.KEYCODE_SLASH to false
        }
        if (token.length == 1) {
            val c = token[0]
            if (c in '0'..'9') return (KeyEvent.KEYCODE_0 + (c - '0')) to false
            if (c in 'a'..'z') return (KeyEvent.KEYCODE_A + (c - 'a')) to false
            if (c in 'A'..'Z') return (KeyEvent.KEYCODE_A + (c - 'A')) to true
        }
        return null
    }
}
