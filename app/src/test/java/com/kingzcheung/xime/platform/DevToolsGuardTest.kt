package com.kingzcheung.xime.platform

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 作者的设备装的就是公开发布的那个包，不另做一版（作者 11-24，设计原则）。自用版（-PdevTools=true）只许多几页开发者工具，
 * 不许改用户走的路：模型自动更新、App 更新安装、更新提示这些在自用版里另走一条，作者就永远碰不到公开用户遇到的问题。
 * 12-14 审计查到三处（ModelAutoUpdater 词组模型不自动更新、AppUpdater 只查不装、ReleaseNotes 默认不提示）。
 * 这里只认下面这些文件里出现 BuildConfig.DEV_TOOLS：开发者页面、开发者调试入口。别处出现就失败。
 */
class DevToolsGuardTest {
    private val allowed = setOf(
        "ui/settings/",                       // 开发者页面、设置里的开发者分组
        "ui/keyboard/HandwritingKeyboardLayout.kt", // 提示去手写训练页（只在有那一页时）
        "service/DevLearningReceiver.kt",     // adb 学习注入，电脑回放用
        "service/XimeInputMethodService.kt",  // EnterProbe 调试探针
        "stats/TouchStatsStore.kt",           // 触点统计，开发者采样
        "settings/SettingsPreferences.kt",    // 语音调优录音（开发者工具）
    )

    @Test
    fun devToolsOnlyAddsDeveloperPages() {
        val root = listOf(File("src/main/java/com/kingzcheung/xime"), File("app/src/main/java/com/kingzcheung/xime"))
            .first { it.isDirectory }
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { "BuildConfig.DEV_TOOLS" in it.readText() }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .filterNot { path -> allowed.any { if (it.endsWith("/")) path.startsWith(it) else path == it } }
            .toList()
        assertTrue("自用版不许改用户走的路（作者的设备和公开版一样）：$offenders", offenders.isEmpty())
    }
}
