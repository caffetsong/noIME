package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 跟着「在不在组词」变的 CompositionLocal 不能是 static（12-14 平板 1.16.12 采样）：static 的值一变，下面整张键盘从根重组，
 * 每个词的第一个字母松手到出字 55–73 ms（其余键 24–27）。这里列出已知会随组词变化的 local，必须用 compositionLocalOf。
 */
class FirstLetterRecomposeGuardTest {
    private val composingLocals = listOf("LocalStrokeAssistSlideActive")

    @Test fun composingDependentLocalsAreNotStatic() {
        val root = listOf("src/main/java", "app/src/main/java").map { File(it) }.first { it.isDirectory }
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val name = composingLocals.firstOrNull { Regex("""val\s+$it\s*=""").containsMatchIn(line) }
                if (name != null && "staticCompositionLocalOf" in line) "${file.name}:${i + 1} $name" else null
            }
        }.toList()
        assertTrue("这些随组词变化的 CompositionLocal 改用 compositionLocalOf：$offenders", offenders.isEmpty())
    }
}
