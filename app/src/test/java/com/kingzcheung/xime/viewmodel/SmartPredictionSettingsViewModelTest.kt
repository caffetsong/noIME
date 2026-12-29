package com.kingzcheung.xime.viewmodel

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.association.AssociationManager
import com.kingzcheung.xime.association.NgramFusionEngine
import com.kingzcheung.xime.association.PersonalContinuation
import com.kingzcheung.xime.association.PersonalLearningData
import com.kingzcheung.xime.association.UserNgramCache
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartPredictionSettingsViewModelTest {
    @Test fun importingWhileDisabledAlwaysUsesTheCurrentLearningDirectory() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun editor(dir: File) = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir() = dir
        }
        val first = editor(File(app.cacheDir, "first").apply { mkdirs() })
        val second = editor(File(app.cacheDir, "second").apply { mkdirs() })
        val data = PersonalLearningData(continuations = listOf(PersonalContinuation("明天", "开会", 2)))
        AssociationManager.release()
        AssociationManager.importLearningData(first, data, merge = true)
        assertTrue(AssociationManager.learningData(second).continuations.isEmpty())
        AssociationManager.importLearningData(second, PersonalLearningData(), merge = false)
        assertEquals(data.continuations, AssociationManager.learningData(first).continuations)
    }

    @Test fun txtImportPersists() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        SettingsPreferences.setSmartPredictionEnabled(app, false)
        AssociationManager.release()
        val previous = PersonalContinuation("下周", "出差", 3)
        runBlocking {
            AssociationManager.importLearningData(app, PersonalLearningData(continuations = listOf(previous)), merge = false)
        }
        val page = SmartPredictionSettingsViewModel(app)
        val source = File(app.cacheDir, "personal.txt").apply {
            writeText("明天开会。明天开会。北京大学生活动中心。数据结构")
        }
        // 即使从「替换」入口选到普通文本，也不能抹掉用户已有的搭配。
        page.importLearningData(Uri.fromFile(source), merge = false)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (page.uiState.value.toastMessage == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val state = page.uiState.value
        assertTrue(state.toString(), state.learningStatus.contains("文字文件只新增"))
        val expected = setOf(previous, PersonalContinuation("明天", "开会", 2),
            PersonalContinuation("北京", "大学生", 1), PersonalContinuation("大学生", "活动", 1),
            PersonalContinuation("活动", "中心", 1), PersonalContinuation("数据", "结构", 1),
            // 前两个完整词合起来也作上文（TypedPhraseTable.wordContext）。
            PersonalContinuation("北京大学生", "活动", 1), PersonalContinuation("大学生活动", "中心", 1))
        assertEquals(expected.size, state.profileSize)
        assertTrue(!AssociationManager.isInitialized())

        // 从磁盘重读，避免只验证导入过程里的临时内存。
        val engine = NgramFusionEngine(app, UserNgramCache(app))
        runBlocking { assertTrue(engine.initialize()) }
        assertEquals(expected, engine.learningData().continuations.toSet())
        assertEquals("开会", engine.fuseCandidates("明天", afterWholeWord = true).first().text)
    }

    @Test fun phrasePairsCountMatchesLearnedPhrases() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        SettingsPreferences.setSmartPredictionEnabled(app, false)
        AssociationManager.release()
        val data = PersonalLearningData(
            phrases = listOf(
                PersonalContinuation("明天", "开会", 2),
                PersonalContinuation("晚上", "吃火锅", 1),
            ),
        )
        runBlocking { AssociationManager.importLearningData(app, data, merge = false) }
        val page = SmartPredictionSettingsViewModel(app)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (page.uiState.value.phrasePairs != 2 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(2, page.uiState.value.phrasePairs)
    }
}
