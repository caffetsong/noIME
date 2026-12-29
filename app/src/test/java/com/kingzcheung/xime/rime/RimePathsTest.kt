package com.kingzcheung.xime.rime

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.settings.DoublePinyinSchemes
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SchemaManifestManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.StorageStats
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 正在用的成品和正在编的分开放时，清理只动正在编的，键盘只看正在用的。
 * 现在两份在同一个文件夹，走错了也看不出来，所以这里把它们放到两个文件夹里查。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RimePathsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val rime get() = SchemaManager.getRimeDir(app).apply { mkdirs() }

    @After fun reset() {
        RimePaths.activeSet = RimePaths::edit
        RimePaths.candidateSet = RimePaths::edit
    }

    private fun separate() {
        RimePaths.activeSet = { File(it, "set-in-use") }
        RimePaths.candidateSet = { File(it, "set-being-built") }
        RimePaths.activeBuild(app).mkdirs()
        RimePaths.candidateBuild(app).mkdirs()
    }

    private fun inBoth(name: String) = listOf(RimePaths.activeBuild(app), RimePaths.candidateBuild(app))
        .forEach { File(it, name).writeText("compiled") }

    private fun assertOnlyCandidateLost(name: String) {
        assertTrue("$name 是正在用的，不能删", File(RimePaths.activeBuild(app), name).isFile)
        assertFalse("$name 应该从正在编的里删掉", File(RimePaths.candidateBuild(app), name).exists())
    }

    @Test fun `现在四处都在原来的位置`() {
        val rime = File(app.filesDir, "rime")
        for (dir in listOf(RimePaths.edit(app), RimePaths.user(app), RimePaths.active(app), RimePaths.candidate(app.filesDir))) assertEquals(rime, dir)
        assertEquals(File(rime, "build"), RimePaths.activeBuild(app))
        assertEquals(File(rime, "build"), RimePaths.candidateBuild(app))
        assertEquals(rime, SchemaManager.getRimeDir(app))
    }

    @Test fun `清除编译缓存不碰正在用的`() {
        separate()
        inBoth("rime_ice.table.bin")
        StorageStats.clearCategory(app, StorageStats.ID_SCHEMA_CACHE)
        assertOnlyCandidateLost("rime_ice.table.bin")
        assertEquals("", SettingsPreferences.getDeploymentHash(app))
    }

    @Test fun `卸载方案只清正在编的`() = runBlocking<Unit> {
        separate()
        val staged = File(app.cacheDir, "staged").apply { mkdirs() }
        File(staged, "my_pinyin.schema.yaml").writeText("schema:\n  schema_id: my_pinyin\n  name: my\n")
        SchemaManifestManager.installStagedFiles(app, "pkg", "test", "1", true, staged, listOf("my_pinyin.schema.yaml"))
        inBoth("my_pinyin.schema.yaml")
        val result = SchemaManager.uninstallPackage(app, "pkg")
        assertTrue(result.message, result.success)
        assertOnlyCandidateLost("my_pinyin.schema.yaml")
    }

    @Test fun `清理旧的双拼纠错索引只动正在编的`() {
        separate()
        File(rime, "cyime_edit_old.schema.yaml").writeText("schema:\n  name: 双拼纠错索引\n")
        inBoth("cyime_edit_old.prism.bin")
        DoublePinyinSchemes.retireOldCorrectionIndexes(rime, RimePaths.candidateBuild(app))
        assertOnlyCandidateLost("cyime_edit_old.prism.bin")
    }

    @Test fun `键盘问方案编好没有，只看正在用的`() {
        separate()
        File(RimePaths.candidateBuild(app), "new_one.schema.yaml").writeText("schema: {}")
        assertFalse(SchemaManager.isSchemaCompiled(app, "new_one"))
        File(RimePaths.activeBuild(app), "new_one.schema.yaml").writeText("schema: {}")
        assertTrue(SchemaManager.isSchemaCompiled(app, "new_one"))
        File(RimePaths.activeBuild(app), "default.yaml").writeText("schema_list:\n  - schema: in_use\n")
        File(RimePaths.candidateBuild(app), "default.yaml").writeText("schema_list:\n  - schema: being_built\n")
        assertEquals(listOf("in_use"), RimeConfigHelper.compiledSchemaList(app))
    }

    @Test fun `编译结果放在别处时，缺方案文件还是到编辑区找`() {
        separate()
        File(rime, "my_pinyin.schema.yaml").writeText("schema:\n  schema_id: my_pinyin\n")
        assertEquals("没有编译出 my_pinyin.schema.yaml",
            RimeConfigHelper.missingBuildArtifact(RimePaths.activeBuild(app), "my_pinyin", RimePaths.edit(app)))
        assertEquals("这台设备上没有 gone.schema.yaml，请重新导入这个方案",
            RimeConfigHelper.missingBuildArtifact(RimePaths.activeBuild(app), "gone", RimePaths.edit(app)))
    }
}
