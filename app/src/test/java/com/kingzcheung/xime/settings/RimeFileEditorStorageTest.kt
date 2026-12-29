package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * A07 Rime 文件编辑器数据安全回归测试：
 * - 读取失败 / 超限 / 二进制 / 非法 UTF-8 均返回 Failure（绝不变成空串可保存）；
 * - 写入前检测外部修改，冲突时不静默覆盖，明确允许重载或强覆盖；
 * - 磁盘空间不足或写入中断时，原文件字节级完好且不残留临时文件；
 * - 保留 UTF-8 BOM 并在成功写入后刷新快照。
 */
class RimeFileEditorStorageTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test fun loadRejectsMissingOversizedBinaryAndMalformedUtf8Files() {
        val missing = File(tempDir.root, "does_not_exist.yaml")
        assertTrue(RimeFileEditorStorage.load(missing) is RimeFileEditorStorage.LoadResult.Failure)

        val oversized = tempDir.newFile("huge.yaml").apply { writeBytes(ByteArray(2048) { 'a'.code.toByte() }) }
        val overRes = RimeFileEditorStorage.load(oversized, maxBytes = 1024L)
        assertTrue(overRes is RimeFileEditorStorage.LoadResult.Failure)

        val binary = tempDir.newFile("bin.yaml").apply { writeBytes(byteArrayOf(0x61, 0x00, 0x62)) }
        assertTrue(RimeFileEditorStorage.load(binary) is RimeFileEditorStorage.LoadResult.Failure)

        val malformed = tempDir.newFile("bad_utf8.yaml").apply { writeBytes(byteArrayOf(0xC3.toByte(), 0x28.toByte())) }
        assertTrue(RimeFileEditorStorage.load(malformed) is RimeFileEditorStorage.LoadResult.Failure)
    }

    @Test fun saveDetectsExternalModificationAndAllowsExplicitForceOverwrite() {
        val file = tempDir.newFile("rime_ice.custom.yaml").apply {
            writeText("patch:\n  menu/page_size: 8\n", Charsets.UTF_8)
        }
        val loaded = RimeFileEditorStorage.load(file) as RimeFileEditorStorage.LoadResult.Success

        // External process modifies the file after editor opened it
        val externalContent = "patch:\n  menu/page_size: 12\n"
        file.writeText(externalContent, Charsets.UTF_8)

        val conflict = RimeFileEditorStorage.save(file, "patch:\n  menu/page_size: 5\n", loaded.snapshot)
        assertTrue("must detect external change instead of silent clobber", conflict is RimeFileEditorStorage.SaveResult.ExternalConflict)
        assertEquals("external file must stay untouched on conflict", externalContent, file.readText(Charsets.UTF_8))

        // Explicit force overwrite succeeds and refreshes snapshot
        val forced = RimeFileEditorStorage.save(
            file = file,
            content = "patch:\n  menu/page_size: 5\n",
            expected = loaded.snapshot,
            forceOverwriteExternal = true,
        )
        assertTrue(forced is RimeFileEditorStorage.SaveResult.Success)
        assertEquals("patch:\n  menu/page_size: 5\n", file.readText(Charsets.UTF_8))
    }

    @Test fun saveProtectsOriginalFileOnInsufficientDiskSpaceAndInterruptedWrite() {
        val original = "patch:\n  translator/enable_user_dict: true\n"
        val file = tempDir.newFile("default.custom.yaml").apply { writeText(original, Charsets.UTF_8) }
        val loaded = RimeFileEditorStorage.load(file) as RimeFileEditorStorage.LoadResult.Success

        // Simulated low disk space (< payload + 64 KiB)
        val noSpace = RimeFileEditorStorage.save(
            file = file,
            content = "patch:\n  translator/enable_user_dict: false\n",
            expected = loaded.snapshot,
            usableSpaceProvider = { 1024L },
        )
        assertTrue(noSpace is RimeFileEditorStorage.SaveResult.Failure)
        assertEquals(original, file.readText(Charsets.UTF_8))
        assertTrue("no temp files left after disk-full failure", tempDir.root.listFiles().orEmpty().none { it.name.contains(".cyime-tmp-") })

        // Simulated crash / IO interruption right after staging temp file, before atomic replace
        val interrupted = RimeFileEditorStorage.save(
            file = file,
            content = "patch:\n  translator/enable_user_dict: false\n",
            expected = loaded.snapshot,
            beforeReplaceHook = { throw IOException("simulated ENOSPC / crash") },
        )
        assertTrue(interrupted is RimeFileEditorStorage.SaveResult.Failure)
        assertEquals("original file must survive write interruption intact", original, file.readText(Charsets.UTF_8))
        assertTrue("temp file must be cleaned up after interruption", tempDir.root.listFiles().orEmpty().none { it.name.contains(".cyime-tmp-") })

        // Subsequent normal save succeeds cleanly
        val ok = RimeFileEditorStorage.save(
            file = file,
            content = "patch:\n  translator/enable_user_dict: false\n",
            expected = loaded.snapshot,
        )
        assertTrue(ok is RimeFileEditorStorage.SaveResult.Success)
        assertEquals("patch:\n  translator/enable_user_dict: false\n", file.readText(Charsets.UTF_8))
    }

    @Test fun loadAndSavePreservesUtf8BomWithoutExposingItInEditorText() {
        val file = tempDir.newFile("bom.yaml").apply {
            writeBytes("\uFEFFschema:\n  schema_id: test\n".toByteArray(Charsets.UTF_8))
        }
        val loaded = RimeFileEditorStorage.load(file) as RimeFileEditorStorage.LoadResult.Success
        assertTrue(loaded.snapshot.hasBom)
        assertFalse(loaded.snapshot.text.startsWith('\uFEFF'))

        val saved = RimeFileEditorStorage.save(file, "schema:\n  schema_id: updated\n", loaded.snapshot)
        assertTrue(saved is RimeFileEditorStorage.SaveResult.Success)
        assertTrue("UTF-8 BOM must be preserved on disk", file.readText(Charsets.UTF_8).startsWith('\uFEFF'))
    }
}
