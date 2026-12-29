package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrefetchResourcesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun file(dir: File, name: String): String {
        val file = File(dir, name)
        requireNotNull(file.parentFile).mkdirs()
        file.writeText("resource")
        return file.canonicalPath
    }

    @Test fun compiledFilesComeOnlyFromTheSetInUseAndModelsFromTheUserDirectoryFirst() {
        val user = temp.newFolder("user")
        val shared = temp.newFolder("shared")
        val prism = file(shared, "build/t9.prism.bin")
        val table = file(shared, "build/main.table.bin")
        val pack = file(shared, "build/extra.table.bin")
        val model = file(shared, "models/custom.lm")
        // 编辑区里另一份编译结果（不是引擎打开的那份）不预读。
        file(user, "build/main.table.bin")
        file(user, "t9_ngram.lm")
        val resources = PrefetchResources("main", "t9", listOf("extra", "missing", "extra"), "models/custom")
        assertEquals(listOf(prism, table, pack, model), resources.paths(user.path, shared.path))
        val override = file(user, "models/custom.lm")
        assertEquals(listOf(prism, table, pack, override), resources.paths(user.path, shared.path))
    }

    @Test fun missingPrismUsesDictionaryAndAnUnconfiguredModelIsNeverRead() {
        val dir = temp.newFolder("data")
        val prism = file(dir, "build/words.prism.bin")
        val table = file(dir, "build/words.table.bin")
        file(dir, "build/other.prism.bin")
        file(dir, "t9_ngram.lm")
        val resources = PrefetchResources("words", null, listOf("words"), null)
        assertEquals(listOf(prism, table), resources.paths(dir.path, dir.path))
    }

    @Test fun rejectsNamesOutsideTheDataOrBuildDirectory() {
        val dir = temp.newFolder("data")
        file(dir, "escaped.table.bin")
        file(dir, "escaped.prism.bin")
        file(temp.root, "other.lm")
        file(dir, "other.lm")
        for (name in listOf("../other", "/other", "..\\other", "C:/other")) {
            val resources = PrefetchResources("../escaped", null, listOf("../escaped"), name)
            assertEquals(emptyList<String>(), resources.paths(dir.path, dir.path))
        }
    }
}
