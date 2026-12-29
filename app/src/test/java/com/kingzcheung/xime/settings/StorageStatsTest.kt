package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * StorageStats 纯逻辑单测：目录递归求和、总计、可选类目隐藏与外部目录精确清理。
 */
class StorageStatsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `目录不存在返回0`() {
        assertEquals(0L, StorageStats.directorySize(File(tmp.root, "missing")))
        assertEquals(0L, StorageStats.directorySize(null))
    }

    @Test
    fun `单文件按文件大小统计`() {
        val f = tmp.newFile("a.bin").apply { writeText("12345") }
        assertEquals(5L, StorageStats.directorySize(f))
    }

    @Test
    fun `递归统计多级子目录求和`() {
        val sub1 = tmp.newFolder("sub1")
        val sub2 = tmp.newFolder("sub1", "sub2")
        File(sub1, "a").writeText("123")        // 3
        File(sub2, "b").writeText("1234567")    // 7
        File(sub2, "c").writeText("12")         // 2
        assertEquals(12L, StorageStats.directorySize(tmp.root))
    }

    @Test
    fun `空目录大小为0`() {
        tmp.newFolder("empty")
        assertEquals(0L, StorageStats.directorySize(tmp.newFolder("empty2")))
    }

    @Test
    fun `重叠目录跨类目只计一次`() {
        val rime = tmp.newFolder("rime")
        val build = tmp.newFolder("rime", "build")
        File(build, "a.bin").writeText("1234")      // 4，先计入编译缓存
        File(rime, "dict.yaml").writeText("123456") // 6
        val counter = StorageStats.SizeCounter()
        assertEquals(4L, counter.count(build))
        assertEquals(6L, counter.count(rime))
        assertEquals(0L, counter.count(rime))
    }

    @Test
    fun `硬链接只计入先统计的目录`() {
        val models = tmp.newFolder("models")
        val rime = tmp.newFolder("rime")
        val model = File(models, "t9_ngram.lm").apply { writeText("0123456789") }
        Files.createLink(File(rime, "t9_ngram.lm").toPath(), model.toPath())
        // Windows 拿不到 inode，只能按路径去重；这条在 Linux / Android 上验证。
        assumeNotNull(Files.readAttributes(model.toPath(), BasicFileAttributes::class.java).fileKey())
        val counter = StorageStats.SizeCounter()
        assertEquals(10L, counter.count(models))
        assertEquals(0L, counter.count(rime))
    }

    @Test
    fun `总大小为各类目求和`() {
        val categories = listOf(
            category(100L),
            category(250L, clearable = false),
            category(50L),
        )
        assertEquals(400L, StorageStats.totalSize(categories))
    }

    @Test
    fun `0字节可选外部类目自动隐藏但非零时展示且可清理`() {
        val visible = StorageStats.filterVisibleCategories(
            listOf(
                StorageStats.Category(StorageStats.ID_MODELS, "离线模型", "", 0L, clearable = true),
                StorageStats.Category(StorageStats.ID_SPEECH_TUNING, "语音调优录音", "", 0L, clearable = true),
                StorageStats.Category(StorageStats.ID_PERSONAL_HANDWRITING, "个人手写模型", "", 805_000_000L, clearable = true),
                StorageStats.Category(StorageStats.ID_OTHER, "其他数据", "", 1024L, clearable = false),
            )
        )
        assertEquals(
            listOf(StorageStats.ID_MODELS, StorageStats.ID_PERSONAL_HANDWRITING, StorageStats.ID_OTHER),
            visible.map { it.id }
        )
    }

    @Test
    fun `清理外部临时数据只删写明的快照和临时文件，不认识的一律留着`() {
        val ext = tmp.newFolder("ext")
        val speech = File(ext, "speech_tuning").apply { mkdirs(); File(this, "a.pcm").writeText("123") }
        val hw = File(ext, "handwriting_models").apply { mkdirs(); File(this, "m.onnx").writeText("456") }
        val dev = File(ext, "cyime-dev").apply { mkdirs(); File(this, "snap.tsv").writeText("789") }
        val learn = File(ext, "learn.tsv").apply { writeText("abc") }
        val unlearn = File(ext, "unlearn.tsv").apply { writeText("d") }
        // 本机实测代价表、以后的版本新加的目录、用户 adb 推进来的东西：不认识就不删（12-13 P0 排查 R03）。
        val perf = File(ext, "perf-costs.json").apply { writeText("{}") }
        val future = File(ext, "future_dir").apply { mkdirs(); File(this, "keep.bin").writeText("k") }
        val caption = File(ext, "caption-feed.wav").apply { writeText("w") }

        assertEquals(1L + 3 + 3, StorageStats.devExportTargets(ext).sumOf { StorageStats.directorySize(it) })
        assertTrue(StorageStats.clearDevExports(ext))
        assertFalse(dev.exists())
        assertFalse(learn.exists())
        assertFalse(unlearn.exists())
        assertTrue(perf.exists())
        assertTrue(File(future, "keep.bin").exists())
        assertTrue(caption.exists())
        assertTrue(File(speech, "a.pcm").exists())
        assertTrue(File(hw, "m.onnx").exists())
        assertTrue(StorageStats.clearDevExports(null))

        assertTrue(StorageStats.clearFileTargets(listOf(speech, hw, caption)))
        assertEquals(2L + 1, StorageStats.directorySize(ext))
    }

    private fun category(size: Long, clearable: Boolean = true) = StorageStats.Category(
        id = "test",
        title = "测试",
        description = "",
        sizeBytes = size,
        clearable = clearable,
    )
}
