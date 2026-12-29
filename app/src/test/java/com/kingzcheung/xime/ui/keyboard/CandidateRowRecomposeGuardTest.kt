package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 跟着列表排版（layoutInfo）变的 derivedStateOf，不能在组合里直接 `.value` 读出来（12-15 平板采样）：
 * 候选行每键是新的 LazyListState，组合时还没量过，量完数一变就把整行再重组、重量一遍，每键多一帧。
 * 要用就在 SideEffect / snapshotFlow 里读，或者只在单个候选（item）里读。
 */
class CandidateRowRecomposeGuardTest {
    private val start = Regex("""remember\([^)]*\)\s*\{\s*(androidx\.compose\.runtime\.)?derivedStateOf\s*\{""")

    @Test fun layoutDerivedStateIsNotReadWhileComposing() {
        val root = listOf("src/main/java", "app/src/main/java").map { File(it) }.first { it.isDirectory }
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            start.findAll(text).mapNotNull { m ->
                // 从 remember 的 { 开始数括号，找到它的 }，看后面是不是紧跟 .value。
                var depth = 0
                var end = -1
                for (i in (m.range.first + text.substring(m.range.first).indexOf('{')) until text.length) {
                    when (text[i]) {
                        '{' -> depth++
                        '}' -> if (--depth == 0) { end = i; break }
                    }
                }
                if (end < 0) return@mapNotNull null
                val body = text.substring(m.range.first, end)
                if ("layoutInfo" in body && text.startsWith(".value", end + 1))
                    "${file.name}:${text.substring(0, m.range.first).count { it == '\n' } + 1}" else null
            }
        }.toList()
        assertTrue("这些跟着排版变的 derivedStateOf 在组合里读了 .value，量完会让整行再重组一遍：$offenders", offenders.isEmpty())
    }
}
