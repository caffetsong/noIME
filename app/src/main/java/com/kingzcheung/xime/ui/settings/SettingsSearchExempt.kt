package com.kingzcheung.xime.ui.settings

/**
 * 设置搜索的例外表（12-08）：设置页上的每一行都必须能在 [SettingsSearchIndex] 里搜到，
 * SettingsSearchCoverageTest 扫设置页源码，没进索引又不在这里的行会让测试失败。
 *
 * 新加设置时正常做法是在 [SettingsSearchIndex] 补一条，不是往这里加。
 * 只有确实不该搜到的才写在这里，并写清为什么；行删了或改名了，这里对不上也会失败。
 */
internal object SettingsSearchExempt {
    /** 标题写死、故意不进搜索的行：标题 → 理由。 */
    val rows: Map<String, String> = mapOf(
        "输入偏好" to "跨端备份恢复时弹出的对话框里的选项，不在设置页上",
        "外观与显示" to "跨端备份恢复时弹出的对话框里的选项，不在设置页上",
        "个人数据" to "跨端备份恢复时弹出的对话框里的选项，不在设置页上",
        "已更新提示" to "更新后首页临时出现的提示，看过就没了；更新内容搜「更新内容」",
        "等连上 Wi-Fi 再下载模型" to "首页临时提示，只在有模型等 Wi-Fi 时出现",
        "整句模型还没装好" to "首页临时提示，只在轻量版还没装好整句模型时出现，装好就没了",
        "启用输入法" to "首页引导，只在输入法还没启用时出现，启用后这一行不在",
        "选择输入法" to "首页引导，只在没选中本输入法时出现，选中后这一行不在",
        "启用" to "每个插件自己页面上的开关，插件名才是搜索词；插件页从「已安装的插件」进",
        "上面填的接口" to "在线语音服务列表里的一项（选哪一路），搜「在线语音」到那一组",
        "分组" to "剪贴板分组页的列表标题，整页「剪贴板分组」能搜到",
        "桌面图标" to "图标设置子页里的选择卡片，搜「桌面图标」走「图标设置」那一条",
        "表情" to "物理键盘「工具栏按钮」下的子开关，搜「工具栏按钮」定位到这一组",
        "语音" to "物理键盘「工具栏按钮」下的子开关，搜「工具栏按钮」定位到这一组",
        "打开录音转文字" to "录音转文字插件页里的按钮，搜「录音转文字」到语音设置的入口",
        "桌面显示“录音转文字”图标" to "录音转文字插件页里的开关，没装插件时不显示",
        "调试日志" to "仅调试构建显示的开发开关，正式包不出现",
        *(if (com.kingzcheung.xime.BuildConfig.DEV_TOOLS || com.kingzcheung.xime.BuildConfig.DEBUG)
            arrayOf("贡献手写样本" to "开发包里贡献题并进「手写训练」，公版包在 SettingsSearchIndex 里")
        else arrayOf("手写训练" to "开发包专用工具，公版包显示「贡献手写样本」")),
    )

    /**
     * 标题是拼出来的行（键为「文件名: 源码里的表达式」）→ 这一行可能出现的全部标题，每个都要能搜到。
     */
    val dynamicTitles: Map<String, () -> List<String>> = mapOf(
        "LayoutInputSettingsScreen.kt: typo.title" to { com.kingzcheung.xime.settings.SpellingPatches.Typo.entries.map { it.title } },
        "LayoutInputSettingsScreen.kt: title" to { listOf("邻键纠错强度", "九键纠错强度") },
        "LayoutDisplaySettingsScreen.kt: category.title" to { LayoutInputCategory.entries.map { it.title } },
        "LayoutDisplaySettingsScreen.kt: KEY_EDITOR_TITLE" to { listOf(KEY_EDITOR_TITLE) },
        "LayoutDisplaySettingsScreen.kt: keyboardPanelTitle(com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Panel.RESIZE)" to
            { listOf(keyboardPanelTitle(com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Panel.RESIZE)) },
        "LayoutDisplaySettingsScreen.kt: keyboardPanelTitle(com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Panel.ARRANGE)" to
            { listOf(keyboardPanelTitle(com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Panel.ARRANGE)) },
        "GlidePractice.kt: mode.switchTitle" to { GlideContributeMode.entries.map { it.switchTitle } },
    )

    /** 标题是拼出来的、故意不进搜索的行 → 理由。 */
    val dynamicReasons: Map<String, String> = mapOf(
        "LayoutInputSettingsScreen.kt: item.title" to "模糊音每一对一行（z 和 zh…），搜「模糊音」或「zh」定位到模糊音那一组",
        "AppUpdateSettings.kt: \"改下\${editionName(other)}\"" to "版本更新里换另一种安装包的按钮，名字跟着当前版本变；搜「检查更新」到那一组",
        "AppUpdateSettings.kt: \"NoIME \${release.version} 可以更新\"" to "有新版本时才出现的提示",
        "LanguageSettingsScreen.kt: \"导入方案的语言:\${schema.schemaId}\"" to "每个导入的方案一行，名字是用户自己的方案；搜「导入方案的语言」到语言与方案页",
        "SpeechToTextSettingsScreen.kt: pluginNames[id] ?: id" to "每个装了的语音插件一行，名字来自插件",
        "ClipboardGroupSettingsScreen.kt: tab.label" to "用户自己建的剪贴板分组，名字是用户起的",
        "ExternalGlideSettings.kt: \"导入方案滑行 \$id\"" to "每个导入方案一行，名字来自方案",
    )
}
