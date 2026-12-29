package com.kingzcheung.xime.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.association.DirectWordLearning
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * 12-17 发版前红队审计回归：
 * 1) 同一进程恢复含英文学习记录的备份后，再选一次英文词不得用旧内存缓存抹掉刚恢复的记录；
 * 2) 关闭「包含词库和学习记录」导出时，settings.json 不得携带 direct_word_learning_*。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class DirectWordLearningBackupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun resetBefore() {
        DirectWordLearning.clearCache()
        context.getSharedPreferences(BackupManager.PREFS_NAME_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun resetAfter() {
        DirectWordLearning.clearCache()
    }

    private fun readSettingsEntry(zipBytes: ByteArray): String {
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == BackupManager.META_PREFIX + "settings.json") {
                    return zis.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
        error("settings.json missing from backup archive")
    }

    @Test
    fun `same-process restore invalidates DirectWordLearning cache before next pick`() {
        // 设备 B 先选一次英文补全，载入内存缓存
        DirectWordLearning.record(context, "en", "deviceb")
        assertEquals(1, DirectWordLearning.counts(context, "en").count("deviceb"))

        // 恢复来自设备 A 的设置备份（含 devicea = 5）
        val backupSettings = """{"direct_word_learning_en":{"t":"s","v":"devicea\t5"}}""".toByteArray(Charsets.UTF_8)
        BackupManager.preferenceStore(context).restore(
            BackupManager.PREFS_NAME_SETTINGS,
            backupSettings,
            replace = false,
            replaceKeyPrefs = false,
        )

        // 不重启进程直接再选一次英文词：设备 A 的记录必须保留，不能被设备 B 的旧缓存覆盖
        DirectWordLearning.record(context, "en", "afterrestore")
        val counts = DirectWordLearning.counts(context, "en")
        assertEquals(5, counts.count("devicea"))
        assertEquals(1, counts.count("afterrestore"))
        assertEquals(0, counts.count("deviceb"))

        // 清空缓存重读磁盘，确认写回 SharedPreferences 的内容也保留了 devicea
        DirectWordLearning.clearCache()
        val persisted = DirectWordLearning.counts(context, "en")
        assertEquals(5, persisted.count("devicea"))
        assertEquals(1, persisted.count("afterrestore"))
    }

    @Test
    fun `writeLocalBackup strips direct word learning when includePersonal is false`() {
        DirectWordLearning.record(context, "en", "secretword")

        val noPersonal = ByteArrayOutputStream().also {
            BackupManager.writeLocalBackup(context, it, includePersonal = false)
        }.toByteArray()
        val settingsWithoutPersonal = readSettingsEntry(noPersonal)
        assertFalse("关闭个人学习时不得导出英文学习记录", settingsWithoutPersonal.contains("direct_word_learning_en"))
        assertFalse("关闭个人学习时不得带出英文词明文", settingsWithoutPersonal.contains("secretword"))

        val withPersonal = ByteArrayOutputStream().also {
            BackupManager.writeLocalBackup(context, it, includePersonal = true)
        }.toByteArray()
        val settingsWithPersonal = readSettingsEntry(withPersonal)
        assertTrue("开启个人学习时应导出英文学习记录", settingsWithPersonal.contains("direct_word_learning_en"))
        assertTrue(settingsWithPersonal.contains("secretword"))
    }
}
