package com.kingzcheung.xime.model

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.*

class CandidateModelUnknownFileTest {
    @get:Rule val temporary = TemporaryFolder()

    private class Stores(private val root: File) {
        private val preferences = mutableMapOf<String, SharedPreferences>()
        fun context(): Context = mock<Context>().also { context ->
            whenever(context.filesDir).thenReturn(root)
            whenever(context.applicationContext).thenReturn(context)
            whenever(context.getSharedPreferences(any(), any())).thenAnswer { call ->
                preferences.getOrPut(call.getArgument(0)) {
                    val values = mutableMapOf<String, Any>()
                    mock<SharedPreferences>().also { prefs ->
                        whenever(prefs.getString(any(), anyOrNull())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<String?>(1) }
                        whenever(prefs.getBoolean(any(), any())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1) }
                        whenever(prefs.edit()).thenAnswer {
                            val pending = mutableMapOf<String, Any?>()
                            val editor = mock<SharedPreferences.Editor>()
                            fun change(call: org.mockito.invocation.InvocationOnMock): SharedPreferences.Editor {
                                pending[call.getArgument(0)] = call.getArgument(1)
                                return editor
                            }
                            whenever(editor.putString(any(), anyOrNull())).thenAnswer(::change)
                            whenever(editor.putBoolean(any(), any())).thenAnswer(::change)
                            whenever(editor.remove(any())).thenAnswer { pending[it.getArgument(0)] = null; editor }
                            fun save() { pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value } }
                            whenever(editor.commit()).thenAnswer { save(); true }
                            doAnswer { save(); null }.whenever(editor).apply()
                            editor
                        }
                    }
                }
            }
        }
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

    /** 11-28：目录里有认不出版本的同名文件时，模型页要认出它；用户确认后才替换，自动安装照旧不动它。 */
    @Test fun unknownSameNameFileIsListedAndReplacedOnlyWhenTheUserConfirms() = runBlocking {
        val context = Stores(temporary.newFolder()).context()
        val version = ModelVersion("fixture", files = listOf(ModelFile("t9_unknown.lm", "not-a-download-url", hash("model"), 5)))
        val model = ModelInfo("candidate-unknown-${System.nanoTime()}", "fixture", "", ModelCategory.CANDIDATE, listOf(version))
        val runtime = File(context.filesDir, "rime").apply { mkdirs() }
        val target = File(runtime, "t9_unknown.lm").apply { writeText("mine!") }
        // 上次下载完装不上，下载的那份留在模型目录里：重试不联网（URL 无效，联网就会失败）。
        ModelStorage.getModelDir(context, model.id).apply { mkdirs(); File(this, "t9_unknown.lm").writeText("model") }

        assertEquals(listOf("t9_unknown.lm"), ModelManager.unknownRuntimeFiles(context, model))
        val refused = mutableListOf<ModelDownloadState>()
        ModelManager.downloadModel(context, model, refused::add)
        assertTrue((refused.last() as ModelDownloadState.Error).message.contains("点重试可以替换"))
        assertEquals("mine!", target.readText())
        assertFalse(ModelManager.isModelDownloaded(context, model))

        val replaced = mutableListOf<ModelDownloadState>()
        ModelManager.downloadModel(context, model, replaced::add, replaceUnknown = true)
        assertEquals(ModelDownloadState.Complete, replaced.last())
        assertEquals("model", target.readText())
        assertTrue(ModelManager.isModelDownloaded(context, model))
        assertEquals(emptyList<String>(), ModelManager.unknownRuntimeFiles(context, model))
    }

    /** 自己放的同名模型留着不换：试过一次就不算「还有没装上的」，不然每次冷启动都走不上快路；那份变了再试。 */
    @Test fun aKeptUserModelIsNotPendingForEver() {
        val context = Stores(temporary.newFolder()).context()
        val version = ModelVersion("fixture", files = listOf(ModelFile("t9_kept.lm", "not-a-download-url", hash("model"), 5)))
        val model = ModelInfo("candidate-kept-${System.nanoTime()}", "fixture", "", ModelCategory.CANDIDATE, listOf(version))
        val target = File(File(context.filesDir, "rime").apply { mkdirs() }, "t9_kept.lm").apply { writeText("my own") }
        ModelStorage.getModelDir(context, model.id).apply { mkdirs(); File(this, "t9_kept.lm").writeText("model") }

        assertTrue("没试过之前要完整走一遍", CandidateModelAssets.hasPendingInstall(context, listOf(model)))
        CandidateModelAssets.installAvailable(context, listOf(model))
        assertEquals("my own", target.readText())
        assertFalse(CandidateModelAssets.hasPendingInstall(context, listOf(model)))
        target.writeText("something else")
        assertTrue("那份换过了，再试一次", CandidateModelAssets.hasPendingInstall(context, listOf(model)))
        target.delete()
        assertTrue(CandidateModelAssets.hasPendingInstall(context, listOf(model)))
        CandidateModelAssets.installAvailable(context, listOf(model))
        assertEquals("model", target.readText())
        assertFalse(CandidateModelAssets.hasPendingInstall(context, listOf(model)))
    }

    @Test fun deletingTheUnknownFileLeavesRecognisedFilesAlone() {
        val context = Stores(temporary.newFolder()).context()
        val version = ModelVersion("fixture", files = listOf(
            ModelFile("t9_unknown.onnx", "not-a-download-url", hash("model"), 5),
            ModelFile("t9_unknown.vocab", "not-a-download-url", hash("words"), 5),
        ))
        val model = ModelInfo("candidate-unknown-${System.nanoTime()}", "fixture", "", ModelCategory.CANDIDATE, listOf(version))
        val runtime = File(context.filesDir, "rime").apply { mkdirs() }
        val custom = File(runtime, "t9_unknown.onnx").apply { writeText("mine!") }
        val known = File(runtime, "t9_unknown.vocab").apply { writeText("words") }

        assertEquals(listOf("t9_unknown.onnx"), ModelManager.unknownRuntimeFiles(context, model))
        assertTrue(ModelManager.deleteUnknownRuntimeFiles(context, model))
        assertFalse(custom.exists())
        assertEquals("words", known.readText())
        assertEquals(emptyList<String>(), ModelManager.unknownRuntimeFiles(context, model))
    }
}
