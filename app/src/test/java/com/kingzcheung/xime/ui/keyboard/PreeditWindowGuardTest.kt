package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 打字时一直在的浮窗（拼音气泡、拼音小签）不能用 Compose 的 Popup（12-14 平板 1.16.12 实测）：
 * Popup 在组合里就每个 vsync 叫醒一次主线程查位置，120 Hz 屏上每键多约 9.5 次空跑的帧。用 [ImeChildWindow]。
 */
class PreeditWindowGuardTest {
    @Test fun typingTimeBubblesDoNotUseComposePopup() {
        val file = listOf("src/main/java", "app/src/main/java").map { File(it) }.first { it.isDirectory }
            .resolve("com/kingzcheung/xime/ui/keyboard/CandidateBar.kt")
        val offenders = file.readLines().mapIndexedNotNull { i, line ->
            val code = line.substringBefore("//").trimStart()
            if (!code.startsWith("*") && Regex("""(^|[^\w.])Popup\(""").containsMatchIn(code)) "CandidateBar.kt:${i + 1}" else null
        }
        assertTrue("拼音气泡、小签改用 ImeChildWindow，不用 Popup：$offenders", offenders.isEmpty())
    }
}
