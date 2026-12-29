package com.kingzcheung.xime.settings

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 导入语法模型（.gram，#1249）：说清楚有没有方案用它；没下完、不是模型的不换上；换掉时不动引擎正在读的那份。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class GrammarModelImportTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var rime: File
    private lateinit var source: File

    @Before fun setUp() {
        rime = SchemaManager.getRimeDir(app).apply { deleteRecursively(); mkdirs() }
        source = File(app.cacheDir, "words.gram")
        File(rime, "default.custom.yaml").writeText("patch:\n  schema_list:\n    - schema: long\n")
    }

    @After fun tearDown() { rime.deleteRecursively(); source.delete() }

    private fun scheme(grammar: String) =
        File(rime, "long.schema.yaml").writeText("schema:\n  schema_id: long\n  name: 长句方案\n$grammar")

    /** librime-octagram 的文件：格式名 32 字节，校验 4，词表项数 4，词表位置 4（相对这一格），再是每项 4 字节的词表。 */
    private fun model(units: Int = 256, fill: Byte = 1): ByteArray {
        val bytes = ByteBuffer.allocate(44 + units * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("Rime::Grammar/1.0".toByteArray()).position(36)
        bytes.putInt(units).putInt(4)
        while (bytes.hasRemaining()) bytes.put(fill)
        return bytes.array()
    }

    private fun import(file: File = source) = runBlocking {
        ImportManager.import(app, Uri.fromFile(file)) as ImportManager.ImportResult.Content
    }

    private fun noLeftovers() = assertEquals(emptyList<String>(), rime.list().orEmpty().filter { it.endsWith(".installing") })

    @Test fun theSchemeThatUsesTheModelIsNamed() {
        scheme("grammar:\n  language: words\n")
        source.writeBytes(model())
        val result = import()
        assertTrue(result.message, result.success && result.installedDirect)
        assertTrue(result.message, "长句方案" in result.message)
        assertArrayEquals(source.readBytes(), File(rime, source.name).readBytes())
        assertNull(ImportManager.progress.value)
        noLeftovers()
    }

    @Test fun aModelNoSchemeUsesSaysSo() {
        scheme("")
        source.writeBytes(model())
        val result = import()
        assertTrue(result.message, result.success && "没有用到" in result.message)
        // 压缩成 zip 导入也一样说清楚（用户就是这么试的）。
        val zip = File(app.cacheDir, "model.zip")
        ZipOutputStream(zip.outputStream()).use { it.putNextEntry(ZipEntry("words.gram")); it.write(model()); it.closeEntry() }
        scheme("grammar:\n  language: words\n")
        val zipped = import(zip)
        assertTrue(zipped.message, zipped.success && "长句方案" in zipped.message)
        zip.delete()
    }

    private fun zipOf(vararg files: Pair<String, ByteArray>) = File(app.cacheDir, "model.zip").also { zip ->
        ZipOutputStream(zip.outputStream()).use { out ->
            files.forEach { (name, bytes) -> out.putNextEntry(ZipEntry(name)); out.write(bytes); out.closeEntry() }
        }
    }

    /** 包里的模型没下完：不换掉能用的那份，也不说「已导入」。 */
    @Test fun aBrokenModelInsideAPackageIsRefusedToo() {
        scheme("grammar:\n  language: words\n")
        val whole = model()
        val alone = import(zipOf("words.gram" to whole.copyOf(whole.size / 2)))
        assertFalse(alone.message, alone.success)
        assertTrue(alone.message, "words.gram" in alone.message)
        assertFalse(File(rime, "words.gram").exists())
        val withOthers = import(zipOf("words.gram" to whole.copyOf(whole.size / 2), "extra.txt" to "x".toByteArray()))
        assertTrue(withOthers.message, withOthers.success && "words.gram" in withOthers.message && "没有导入" in withOthers.message)
        assertEquals(emptyList<String>(), withOthers.grammarModels)
        assertFalse(File(rime, "words.gram").exists())
        assertTrue(File(rime, "extra.txt").exists())
    }

    /** 引擎只认小写的扩展名；名字很长的照样导得进。 */
    @Test fun upperCaseExtensionsAndLongNamesWork() {
        scheme("grammar:\n  language: words\n")
        val upper = File(app.cacheDir, "words.GRAM").apply { writeBytes(model()) }
        assertTrue(import(upper).message.contains("长句方案"))
        assertTrue(File(rime, "words.gram").isFile)
        upper.delete()
        val long = File(app.cacheDir, "长".repeat(80) + ".txt").apply { writeText("x") }
        assertTrue(import(long).success)
        assertTrue(File(rime, long.name).isFile)
        long.delete()
    }

    @Test fun aBrokenModelIsRefusedAndTheWorkingOneStays() {
        scheme("grammar:\n  language: words\n")
        val working = model(fill = 7)
        File(rime, source.name).writeBytes(working)
        val whole = model()
        for (broken in listOf(whole.copyOf(whole.size / 2), ByteArray(0), ByteArray(4096) { 'x'.code.toByte() })) {
            source.writeBytes(broken)
            val result = import()
            assertFalse(result.message, result.success)
            assertTrue(result.message, source.name in result.message)
            assertArrayEquals(working, File(rime, source.name).readBytes())
        }
        noLeftovers()
    }

    /** 引擎映射着旧文件：换上新的以后，已经打开的那份内容不能变，也不能变短（原地改写时会读到文件以外，整个输入法崩溃）。 */
    @Test fun replacingAFileLeavesTheOpenOneIntact() {
        org.junit.Assume.assumeFalse(
            "POSIX open-file rename semantics apply on Android/Linux; Windows NTFS blocks replacing an unshared FileInputStream",
            System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true),
        )
        val target = File(rime, source.name).apply { writeBytes(model(fill = 7)) }
        FileInputStream(target).use { open ->
            assertNull(SchemaManager.replaceFile(target, model(units = 8, fill = 9).inputStream()))
            assertArrayEquals(model(fill = 7), open.readBytes())
        }
        assertArrayEquals(model(units = 8, fill = 9), target.readBytes())
    }

    @Test fun aSourceThatFailsHalfwayLeavesNothingBehind() {
        val target = File(rime, source.name).apply { writeBytes(model(fill = 7)) }
        val failing = object : InputStream() {
            private var left = 1000
            override fun read(): Int = if (left-- > 0) 1 else throw IOException("write failed: ENOSPC (No space left on device)")
        }
        val result = runBlocking { SchemaManager.saveImportedFile(app, source.name, failing) }
        assertFalse(result.success)
        assertEquals("手机存储空间不够", result.reason)
        assertArrayEquals(model(fill = 7), target.readBytes())
        noLeftovers()
    }

    /** 装着整句模型的九键不读语法模型，不能说它会用上。 */
    @Test fun nineKeyWithTheSentenceModelDoesNotCount() {
        scheme("t9:\n  ngram_model: t9_ngram.lm\ngrammar:\n  language: words\n")
        assertEquals(listOf("长句方案"), GrammarModelFile.usedBy(app, "words.gram"))
        File(rime, "t9_ngram.lm").writeText("model")
        assertEquals(emptyList<String>(), GrammarModelFile.usedBy(app, "words.gram"))
    }
}
