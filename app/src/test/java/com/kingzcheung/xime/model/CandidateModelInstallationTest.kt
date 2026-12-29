package com.kingzcheung.xime.model

import com.kingzcheung.xime.settings.BundledRimeSync
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CandidateModelInstallationTest {
    @Test fun anImportedSchemeKeepsTheGrammarAfterNineKeyMigratesToNgram() {
        val runtime = temporary.newFolder()
        val grammar = listOf("wanxiang-lts-zh-hans.gram")
        val bytes = "grammar:\n  language: wanxiang-lts-zh-hans".toByteArray()
        File(runtime, "t9_pinyin.schema.yaml").writeBytes(bytes)
        val manifest = "${hash(bytes)}\t${bytes.size}\trime_chinese/t9_pinyin.schema.yaml\tt9_pinyin.schema.yaml\n"
        assertFalse(hasExternalGrammarConsumer(runtime, File(runtime, "build"), manifest, grammar))
        File(runtime, "wanxiang.schema.yaml").writeText("schema:\n  schema_id: wanxiang\n")
        File(runtime, "build/wanxiang.schema.yaml").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        assertTrue(hasExternalGrammarConsumer(runtime, File(runtime, "build"), manifest, grammar))
    }
    @get:Rule val temporary = TemporaryFolder()
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun version() = ModelVersion("v1", files = listOf(
        ModelFile("t9_sentence.onnx", "", hash("model".toByteArray()), 5),
        ModelFile("t9_sentence.vocab", "", hash("words".toByteArray()), 5),
    ))
    private fun source() = temporary.newFolder().apply {
        File(this, "t9_sentence.onnx").writeText("model")
        File(this, "t9_sentence.vocab").writeText("words")
    }

    @Test fun verifiedDownloadBecomesReadableAtRimePathsAndCanBeReused() {
        val source = source()
        val runtime = temporary.newFolder()
        assertTrue(installCandidateModel(source, runtime, version()))
        assertEquals("model", File(runtime, "t9_sentence.onnx").readText())
        assertEquals("words", File(runtime, "t9_sentence.vocab").readText())
        assertFalse(installCandidateModel(source, runtime, version()))
        assertEquals(setOf("t9_sentence.onnx", "t9_sentence.vocab"), runtime.list()!!.toSet())
    }

    @Test fun sameContentCopyBecomesALinkToTheDownload() {
        val source = source()
        val runtime = temporary.newFolder()
        File(runtime, "t9_sentence.onnx").writeText("model")
        File(runtime, "t9_sentence.vocab").writeText("words")
        assertFalse(installCandidateModel(source, runtime, version()))
        for (name in listOf("t9_sentence.onnx", "t9_sentence.vocab"))
            assertTrue(java.nio.file.Files.isSameFile(File(source, name).toPath(), File(runtime, name).toPath()))
        assertEquals("model", File(runtime, "t9_sentence.onnx").readText())
        assertEquals(setOf("t9_sentence.onnx", "t9_sentence.vocab"), runtime.list()!!.toSet())
    }

    @Test fun corruptedDownloadPublishesNothingAndLeavesUserFilesAlone() {
        val source = source()
        File(source, "t9_sentence.vocab").writeText("wrong")
        val runtime = temporary.newFolder()
        File(runtime, "custom_phrase.txt").writeText("personal")
        assertThrows(IOException::class.java) { installCandidateModel(source, runtime, version()) }
        assertEquals(listOf("custom_phrase.txt"), runtime.list()!!.toList())
        assertEquals("personal", File(runtime, "custom_phrase.txt").readText())
    }

    @Test fun differentExistingModelIsNotOverwrittenOrPartiallyInstalled() {
        val runtime = temporary.newFolder()
        File(runtime, "t9_sentence.onnx").writeText("custom model")
        assertThrows(IOException::class.java) { installCandidateModel(source(), runtime, version()) }
        assertEquals("custom model", File(runtime, "t9_sentence.onnx").readText())
        assertFalse(File(runtime, "t9_sentence.vocab").exists())
    }

    @Test fun knownOldFileIsReplacedOnlyAfterTheNewOneVerifies() {
        val runtime = temporary.newFolder()
        File(runtime, "t9_sentence.onnx").writeText("old model")
        assertTrue(installCandidateModel(source(), runtime, version()) { name, _ -> name == "t9_sentence.onnx" })
        assertEquals("model", File(runtime, "t9_sentence.onnx").readText())
        assertEquals("words", File(runtime, "t9_sentence.vocab").readText())

        val broken = source().apply { File(this, "t9_sentence.vocab").writeText("wrong") }
        val other = temporary.newFolder().apply { File(this, "t9_sentence.onnx").writeText("old model") }
        assertThrows(IOException::class.java) { installCandidateModel(broken, other, version()) { _, _ -> true } }
        assertEquals("old model", File(other, "t9_sentence.onnx").readText())
    }

    @Test fun retiredVersionsStayRecognizableButAreNotOfferedForDownload() {
        val full = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.NGRAM }
        assertEquals(listOf("v11b-190m-r7pro", "v10d-r6pro", "v10d-dr5pro"), full.downloadableVersions.map { it.version })
        assertEquals("v11b-190m-r7pro", full.resolvedVersion()?.version)
        assertTrue(full.versions.any { it.retired && it.files.single().sizeBytes == 367598664L })
        val enhanced = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.NGRAM_ENHANCED }
        assertEquals("v11b-67m-r7pro", enhanced.resolvedVersion()?.version)
        val balanced = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.NGRAM_SMALL }
        assertEquals("v11b-34m-dr6pro", balanced.resolvedVersion()?.version)
        val lite = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.NGRAM_LITE }
        assertEquals("v11b-9m-rs2pro", lite.resolvedVersion()?.version)
        val second = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.SECOND_OPINION }
        assertEquals("v2-orth35", second.resolvedVersion()?.version)
        assertFalse(CandidateModelCatalog.SECOND_OPINION in CandidateModelCatalog.NGRAM_TIERS)
        val sentence = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.SENTENCE }
        assertTrue(sentence.downloadableVersions.isEmpty())
        // 语法增强被九键词组模型取代：不再提供下载，但最新一份仍认得出来（可删、可被自动清理）。
        val grammar = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.GRAMMAR }
        assertTrue(grammar.downloadableVersions.isEmpty())
        assertTrue(grammar.versions.any { it.files.single().sizeBytes == 418078764L })
    }

    @Test fun lighterBundleDoesNotDeletePreviouslyInstalledEnhancements() {
        val runtime = temporary.newFolder()
        val model = File(runtime, "t9_sentence.onnx").apply { writeText("previous model") }
        val grammar = File(runtime, "wanxiang-lts-zh-hans.gram").apply { writeText("previous grammar") }
        val bytes = "dictionary".toByteArray()
        val manifest = "${hash(bytes)}\t${bytes.size}\trime_chinese/basic.dict.yaml\tbasic.dict.yaml\n"
        BundledRimeSync.install(runtime, temporary.newFolder(), manifest) { bytes.inputStream() }
        assertEquals("previous model", model.readText())
        assertEquals("previous grammar", grammar.readText())
    }

    @Test fun immutableGithubAssetDownloadsRequestBinaryWithoutAffectingOtherHosts() {
        val grammar = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.GRAMMAR }
        val assetUrl = grammar.versions.flatMap { it.files }.map { it.downloadUrl }.first { "/releases/assets/" in it }
        assertEquals("application/octet-stream", modelDownloadRequest(assetUrl).build().header("Accept"))
        assertNull(modelDownloadRequest("https://example.org/repos/a/b/releases/assets/1").build().header("Accept"))
        assertNull(modelDownloadRequest("https://api.github.com/repos/a/b").build().header("Accept"))
        assertTrue(CandidateModelCatalog.models.all { it.category == ModelCategory.CANDIDATE })
    }
}
