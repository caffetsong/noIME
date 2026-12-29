package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class RimePathsSourceTest {
    /** 新写的代码也要先想清楚用的是哪一份：除 [RimePaths] 外不许自己拼 rime/build。 */
    @Test fun `编译目录只从 RimePaths 取`() {
        val sources = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        val direct = Regex("""File\([^\n]*"(?:rime/)?build(?:"|/)""")
        val found = sources.walkTopDown().filter { it.extension == "kt" && it.name != "RimePaths.kt" }.flatMap { file ->
            file.readLines().withIndex().filter { direct.containsMatchIn(it.value) }.map { "${file.name}:${it.index + 1}" }
        }.toList()
        assertEquals(emptyList<String>(), found)
    }
}
