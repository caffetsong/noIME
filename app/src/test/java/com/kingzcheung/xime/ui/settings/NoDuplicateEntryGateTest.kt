package com.kingzcheung.xime.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 门禁（他 12-14：「什么功能冗余 重复 查」，不想再一个个指出「这个重复了」）：不许新加重复。
 *
 * 按他 12-14 设计原则第 4 条，多个入口调用同一个功能不算问题；这里拦的是：
 * - 一个开关同时存两个值（同一个意思两份存储，迟早对不上）；
 * - 换了新实现、旧的界面函数没删（主代码里没人调用）；
 * - 工具栏按钮编号、名字重复，或两个按钮共用一个图标；
 * - 物理键盘工具栏上的表情、剪贴板、语音、手写、设置不从工具栏按钮表来（自己写名字、图标）；
 * - 插件里又写一份连 AI 接口的代码（宿主内置 cyime_ai.lua 一份）；
 * - 插件的工具栏按钮和内置按钮、别的插件同名。
 *
 * 确实该这样的写进 [SettingsDuplicateAllow] 并写理由；例外表对不上了也失败。只读源码，不编译界面。
 */
class NoDuplicateEntryGateTest {
    // 单测在 app 目录下跑（和 SettingsSearchCoverageTest 一样用相对路径）；插件在仓库根的 plugins。
    private val main = File("src/main/java/com/kingzcheung/xime")
    private val pluginDir = File("../plugins")
    private val sources by lazy { DuplicateEntryScanner.sources(File("src/main/java")) }
    private val settingsPages by lazy { DuplicateEntryScanner.sources(File(main, "ui/settings")) }
    private val buttons by lazy { DuplicateEntryScanner.toolbarButtons(File(main, "keyboard/ToolbarButton.kt").readText()) }

    @Test fun scannerSeesEverything() {
        // 扫描器坏了（认不出东西）时先失败，免得下面「没有重复」是假的。
        assertTrue("只读到 ${sources.size} 个源文件", sources.size > 800)
        assertTrue("只读到 ${settingsPages.size} 个设置页文件", settingsPages.size > 80)
        assertTrue("只认出 ${buttons.size} 个工具栏按钮", buttons.size >= 20)
    }

    @Test fun oneSwitchStoresOneValue() {
        val fields = DuplicateEntryScanner.keyboardFields(File(main, "ui/keyboard/KeyboardInputPreferences.kt").readText())
        assertTrue("只认出 ${fields.size} 个键盘设置字段", fields.size > 100)
        val found = DuplicateEntryScanner.doubleStores(settingsPages, fields)
        val bad = found.filter { it.target !in SettingsDuplicateAllow.doubleStores }
        assertTrue("这些地方一个开关同时存两个值，同一个意思只存一份（确实该分开存的写进 SettingsDuplicateAllow.doubleStores 并写理由）：\n" +
            bad.joinToString("\n"), bad.isEmpty())
        assertEquals("例外表里这些已经不是一个开关存两份了，删掉：", emptyList<String>(),
            SettingsDuplicateAllow.doubleStores.keys.filter { k -> found.none { it.target == k } })
    }

    @Test fun noLeftoverOldImplementations() {
        val found = DuplicateEntryScanner.uncalledComposables(sources)
        val bad = found.filter { it !in SettingsDuplicateAllow.uncalledComposables }
        assertTrue("这些界面函数主代码里没人调用（换了新实现旧的没删），删掉（连只测它的测试）：\n" + bad.joinToString("\n"), bad.isEmpty())
        assertEquals("例外表里这些已经删了或又有人用了，删掉：", emptyList<String>(),
            SettingsDuplicateAllow.uncalledComposables.keys.filter { it !in found })
    }

    @Test fun toolbarButtonsAreDistinct() {
        for ((what, key) in listOf<Pair<String, (DuplicateEntryScanner.Button) -> String>>(
            "编号" to { it.id }, "名字" to { it.label })) {
            val dup = buttons.groupBy(key).filterValues { it.size > 1 }
            assertTrue("工具栏按钮$what 重复：$dup", dup.isEmpty())
        }
        val icons = buttons.groupBy { it.icon }.filterValues { it.size > 1 }
        val bad = icons.filterKeys { it !in SettingsDuplicateAllow.sharedToolbarIcons }
        assertTrue("这些工具栏按钮共用一个图标，看图分不出是哪个（确实不会同时出现的写进 sharedToolbarIcons）：\n" +
            bad.entries.joinToString("\n") { (k, v) -> "$k → ${v.map { it.name }}" }, bad.isEmpty())
        assertEquals("例外表里这些图标已经不共用了，删掉：", emptyList<String>(),
            SettingsDuplicateAllow.sharedToolbarIcons.keys.filter { it !in icons })
    }

    /** 物理键盘浮条上的工具按钮只从按钮表画（HardwareToolbarButtons.kt，每个对应一个 ToolbarButton），不再自己写名字和图标。 */
    @Test fun hardwareToolbarUsesTheToolbarTable() {
        val byName = buttons.associateBy { it.name }
        val byLabel = buttons.associateBy { it.label }
        val table = DuplicateEntryScanner.hardwareToolbarTable(File(main, "ui/keyboard/HardwareToolbarButtons.kt").readText())
        assertTrue("物理键盘按钮表一个也没认出来，扫描坏了", table.size >= 5)
        val unknown = table.filter { it.value !in byName }
        assertTrue("物理键盘按钮表里这些不是工具栏按钮：$unknown", unknown.isEmpty())
        val actions = DuplicateEntryScanner.hardwareActions(File(main, "ui/keyboard/HardwareKeyboardToolbar.kt").readText())
        assertTrue("物理键盘工具栏一个按钮也没认出来，扫描坏了", actions.isNotEmpty())
        val bad = actions.filter { it.label in byLabel }.map {
            "HardwareKeyboardToolbar.kt:${it.line}「${it.label}」自己写了名字和图标，改成放进 HardwareToolbarButton 表"
        }
        assertTrue("同一个按钮又写了一份：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun pluginButtonsDontShadowBuiltins() {
        val plugins = pluginDir.listFiles().orEmpty().mapNotNull { dir ->
            File(dir, "manifest.yaml").takeIf { it.isFile }?.let { dir.name to DuplicateEntryScanner.pluginButtonLabels(it.readText()) }
        }
        assertTrue("没找到插件 manifest", plugins.isNotEmpty())
        val builtin = buttons.map { it.label }.toSet()
        val clash = plugins.flatMap { (p, labels) -> labels.filter { it in builtin }.map { "$p「$it」" } }
        assertTrue("插件按钮和内置工具栏按钮同名，菜单里会出现两个一样的：$clash", clash.isEmpty())
        val dup = plugins.flatMap { (p, labels) -> labels.map { it to p } }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }
        assertTrue("两个插件的工具栏按钮同名：$dup", dup.isEmpty())
    }

    /**
     * 连 AI 接口的代码只有宿主内置的一份（plugin-core 资源 builtin/cyime_ai.lua，插件里 require("cyime_ai")）：
     * 插件自己再写请求地址、出错提示、temperature 重试、请求头这些，就又成了两套（12-14 翻译、AI 改写、AI 回复各抄一份）。
     */
    @Test fun pluginsUseTheOneAiConnection() {
        val shared = File("../plugin-core/src/main/resources/com/kingzcheung/xime/plugin/core/builtin/cyime_ai.lua")
        assertTrue("没找到宿主内置的 AI 接口模块：${shared.path}", shared.isFile)
        // 这几样只该在宿主那份里（providerKey、translate 这类名字插件可以包一层自己的，不算）
        val hostOnly = setOf("chat", "chatParts", "contentOf", "endpoint", "serverMessage", "httpErrorText",
            "rejectsTemperature", "withCustomHeaders", "translateMessages", "userMessage", "detectLang")
        val provided = Regex("""(?m)^function M\.(\w+)""").findAll(shared.readText()).map { it.groupValues[1] }.toSet()
        assertTrue("cyime_ai.lua 里少了：${hostOnly - provided}", provided.containsAll(hostOnly))
        val copies = pluginDir.walkTopDown().filter { it.isFile && it.extension == "lua" }.flatMap { file ->
            val code = DuplicateEntryScanner.luaCodeOnly(file.readText())
            val defined = Regex("""(?m)^\s*(?:local\s+)?function\s+(?:\w+\.)?(\w+)\s*\(""").findAll(code)
                .map { it.groupValues[1] }.filter { it in hostOnly }.map { "${file.parentFile.name}/${file.name} 自己写了 $it" }
            val endpoint = if ("/chat/completions" in code) sequenceOf("${file.parentFile.name}/${file.name} 自己拼了 /chat/completions 请求") else emptySequence()
            defined + endpoint
        }.toList()
        assertTrue("插件里又有一份 AI 接口代码，改用 require(\"cyime_ai\")：$copies", copies.isEmpty())
    }
}
