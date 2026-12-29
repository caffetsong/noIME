package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 12-13 P0 排查里备份那几条：恢复后用不了能整份退回、解压有上限、JSON 备份识别不限 64 KB 且不依赖一次 read() 读满。
 */
class BackupP0SafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos -> entries.forEach { (n, c) -> zos.putNextEntry(ZipEntry(n)); zos.write(c); zos.closeEntry() } }
        return bos.toByteArray()
    }

    private val settings = mutableMapOf("kime_settings" to "{}")
    private val store = object : BackupPreferenceStore {
        override fun validate(json: ByteArray) { BackupManager.parsePrefs(json) }
        override fun snapshot(name: String) = (settings[name] ?: "{}").toByteArray()
        override fun restore(name: String, json: ByteArray, replace: Boolean, replaceKeyPrefs: Boolean) {
            settings[name] = json.decodeToString()
        }
    }

    private fun archive(extra: Map<String, ByteArray> = emptyMap()) = zip(linkedMapOf(
        "default.custom.yaml" to "new".toByteArray(),
        "added.yaml" to "added".toByteArray(),
        BackupManager.META_PREFIX + "settings.json" to """{"k":{"t":"s","v":"backup"}}""".toByteArray(),
    ) + extra)

    @Test
    fun `写进去以后用不了可以整份退回：旧文件、旧设置回来，新加的文件删掉`() {
        val files = tmp.newFolder("files")
        val old = File(files, "rime/default.custom.yaml").apply { parentFile.mkdirs(); writeText("old") }
        settings["kime_settings"] = """{"k":{"t":"s","v":"mine"}}"""
        val receipt = BackupRestoreTransaction.begin(files, store, archive()).getOrThrow()
        assertEquals("new", old.readText())
        assertTrue(File(files, "rime/added.yaml").isFile)
        assertTrue(settings.getValue("kime_settings").contains("backup"))

        assertTrue(receipt.rollback().isSuccess)
        assertEquals("old", old.readText())
        assertFalse(File(files, "rime/added.yaml").exists())
        assertTrue(settings.getValue("kime_settings").contains("mine"))
        assertTrue("暂存目录退回后清掉", files.listFiles().orEmpty().none { it.name.startsWith(".restore-") })
        assertTrue("同一份回执不能再退或再确认", receipt.rollback().isFailure)
    }

    @Test
    fun `确认能用以后才删暂存，确认后内容保持恢复的`() {
        val files = tmp.newFolder("files")
        val receipt = BackupRestoreTransaction.begin(files, store, archive()).getOrThrow()
        assertTrue(files.listFiles().orEmpty().any { it.name.startsWith(".restore-") })
        receipt.discard()
        assertEquals("new", File(files, "rime/default.custom.yaml").readText())
        assertTrue(files.listFiles().orEmpty().none { it.name.startsWith(".restore-") })
    }

    @Test
    fun `条目太多、单条太大、总量太大、空间不够都拒绝，一个文件都不动`() {
        val cases = listOf(
            RestoreLimits(maxEntries = 2) to archive(),
            RestoreLimits(maxEntryBytes = 4) to archive(mapOf("big.yaml" to ByteArray(5))),
            RestoreLimits(maxTotalBytes = 20) to archive(mapOf("a.yaml" to ByteArray(10), "b.yaml" to ByteArray(10))),
            RestoreLimits(maxJsonBytes = 8) to archive(),
        )
        for ((limits, bytes) in cases) {
            val files = tmp.newFolder()
            val old = File(files, "rime/default.custom.yaml").apply { parentFile.mkdirs(); writeText("old") }
            val result = BackupRestoreTransaction.restore(files, store, bytes, limits)
            assertTrue(limits.toString(), result.isFailure)
            assertEquals("old", old.readText())
            assertFalse(File(files, "rime/added.yaml").exists())
            assertTrue(files.listFiles().orEmpty().none { it.name.startsWith(".restore-") })
        }
        val files = tmp.newFolder()
        val noSpace = BackupRestoreTransaction.restore(files, store, archive(), RestoreLimits(minFreeBytes = 100), freeSpace = { 50L })
        assertTrue(noSpace.exceptionOrNull()?.message.orEmpty().contains("存储空间不足"))
        assertFalse(File(files, "rime/default.custom.yaml").exists())
    }

    /** 每次 read() 只给 1 个字节：照样要认得出（read() 一次不保证读满）。 */
    private class Trickle(private val bytes: ByteArray) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= bytes.size) return -1
            if (len == 0) return 0
            b[off] = bytes[at++]
            return 1
        }
    }

    private fun json(size: Int, head: String): ByteArray {
        val prefix = "{$head,\"pad\":\""
        val suffix = "\"}"
        val pad = size - prefix.length - suffix.length
        require(pad >= 0)
        return (prefix + "a".repeat(pad) + suffix).toByteArray()
    }

    @Test
    fun `按键备份 JSON 不论大小都认得出，64 KB 前后和 1 MB 都一样`() {
        val head = "\"format\":\"${KeySettingsBackup.FORMAT}\""
        for (size in listOf(200, 65_535, 65_536, 65_537, 1 shl 20)) {
            val bytes = json(size, head)
            assertEquals(size, bytes.size)
            assertEquals("size $size", KeySettingsBackup.FORMAT, BackupManager.probeJsonBackupKind(bytes.inputStream()))
            assertEquals("trickle $size", KeySettingsBackup.FORMAT, BackupManager.probeJsonBackupKind(Trickle(bytes)))
        }
    }

    @Test
    fun `跨端备份 JSON 认得出，ZIP 和别的文件不当 JSON，超过上限不认`() {
        val portable = json(70_000, "\"schema\":1,\"phrases\":[]")
        assertEquals(BackupManager.PORTABLE_JSON_KIND, BackupManager.probeJsonBackupKind(Trickle(portable)))
        assertNull(BackupManager.probeJsonBackupKind(archive().inputStream()))
        assertNull(BackupManager.probeJsonBackupKind("hello".toByteArray().inputStream()))
        assertNull(BackupManager.probeJsonBackupKind(ByteArray(0).inputStream()))
        val huge = json(PortableBackup.MAX_BYTES + 1, "\"schema\":1,\"phrases\":[]")
        assertNull(BackupManager.probeJsonBackupKind(huge.inputStream()))
    }

    @Test
    fun `剪贴板和统计等跳过的元数据条目也计入解压总量上限`() {
        val base = archive()
        val withClipboard = archive(mapOf(BackupManager.CLIPBOARD_ENTRY to ByteArray(200) { 'x'.code.toByte() }))
        val filesOk = tmp.newFolder("files-clip-ok")
        assertTrue(BackupRestoreTransaction.restore(filesOk, store, base, RestoreLimits(maxTotalBytes = 120)).isSuccess)
        val filesBlocked = tmp.newFolder("files-clip-blocked")
        val blocked = BackupRestoreTransaction.restore(filesBlocked, store, withClipboard, RestoreLimits(maxTotalBytes = 120))
        assertTrue("带大剪贴板条目的 ZIP 超总量必须拒绝", blocked.isFailure)
        assertFalse(File(filesBlocked, "rime/default.custom.yaml").exists())
    }

    @Test
    fun `关闭个人学习导出时剔除英文直上屏学习键且保留普通设置`() {
        val raw = """{"theme":{"t":"s","v":"dark"},"direct_word_learning_en":{"t":"s","v":"hello\t3"},"direct_word_learning_ko":{"t":"s","v":"안녕\t2"}}"""
        val stripped = BackupManager.stripPersonalLearningPrefs(raw)
        assertTrue(stripped.contains("\"theme\""))
        assertFalse(stripped.contains("direct_word_learning_en"))
        assertFalse(stripped.contains("direct_word_learning_ko"))
    }

    @Test
    fun `回滚后重部署失败时不再误报键盘照旧可用`() {
        val okMsg = BackupManager.rollbackFailureMessage("输入方案重新部署失败", Result.success(Unit), rollbackDeployed = true)
        assertTrue(okMsg.contains("键盘照旧可用"))
        val deployFailedMsg = BackupManager.rollbackFailureMessage("输入方案重新部署失败", Result.success(Unit), rollbackDeployed = false)
        assertFalse(deployFailedMsg.contains("键盘照旧可用"))
        assertTrue(deployFailedMsg.contains("重新部署未完成"))
        val undoFailedMsg = BackupManager.rollbackFailureMessage("输入方案重新部署失败", Result.failure(IllegalStateException("io")), rollbackDeployed = false)
        assertTrue(undoFailedMsg.contains("退回恢复前的设置也没成功"))
    }
}
