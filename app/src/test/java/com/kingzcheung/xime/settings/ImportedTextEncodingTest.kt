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
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 电脑上存成 GBK、Big5、UTF-16 的方案和词库，导入时转成 UTF-8；认不准的不乱转，说一句（2026-12-24）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ImportedTextEncodingTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var rime: File
    private lateinit var work: File

    @Before fun setUp() {
        rime = SchemaManager.getRimeDir(app).apply { deleteRecursively(); mkdirs() }
        work = File(app.cacheDir, "encoding-test").apply { deleteRecursively(); mkdirs() }
        File(rime, "default.custom.yaml").writeText("patch:\n  schema_list:\n    - schema: luna_pinyin\n")
    }

    @After fun tearDown() { rime.deleteRecursively(); work.deleteRecursively() }

    private val dict = "# Rime dictionary\n---\nname: mywubi\nversion: \"1\"\nsort: by_weight\n...\n" +
        "中\tk\n中国\tkhlg\n我们\ttrwu\n这个\tpwhj\n是不是\tjgjh\n你好\twqvb\n地址是\tfdjg\n餐馆\thqqn\n"
    private val traditional = "# Rime dictionary\n---\nname: mytw\n...\n我們\two\n這個\tzhe\n是不是\tshi\n國家\tguo\n時間\tshi\n說話\tshuo\n"

    private fun file(name: String, bytes: ByteArray) = File(work, name).apply { writeBytes(bytes) }
    private fun utf8(f: File) = f.readText(Charsets.UTF_8)

    @Test fun gbkBig5AndUtf16AreConverted() {
        val gbk = file("a.dict.yaml", dict.toByteArray(Charset.forName("GBK")))
        assertEquals(ImportedTextEncoding.Kind.GBK, ImportedTextEncoding.fixInPlace(gbk))
        assertEquals(dict, utf8(gbk))
        val big5 = file("b.dict.yaml", traditional.toByteArray(Charset.forName("Big5")))
        assertEquals(ImportedTextEncoding.Kind.BIG5, ImportedTextEncoding.fixInPlace(big5))
        assertEquals(traditional, utf8(big5))
        // 记事本「Unicode」：UTF-16 带 BOM，转完不留 BOM。
        val utf16 = file("c.txt", "你好\tnh\r\n谢谢\txx\r\n".toByteArray(Charsets.UTF_16))
        assertEquals(ImportedTextEncoding.Kind.UTF16, ImportedTextEncoding.fixInPlace(utf16))
        assertEquals("你好\tnh\r\n谢谢\txx\r\n", utf8(utf16))
        assertEquals(emptyList<String>(), work.list().orEmpty().filter { it.startsWith(".encoding.") })
    }

    @Test fun utf8AndWhatCannotBeToldApartAreLeftAlone() {
        for ((name, bytes) in listOf(
            "utf8.dict.yaml" to dict.toByteArray(),
            "bom.txt" to "\uFEFF你好\n".toByteArray(),
            "ascii.yaml" to "schema:\n  schema_id: x\n".toByteArray(),
            "empty.txt" to ByteArray(0),
        )) {
            val f = file(name, bytes)
            assertEquals(name, ImportedTextEncoding.Kind.UTF8, ImportedTextEncoding.fixInPlace(f))
            assertArrayEquals(name, bytes, f.readBytes())
            assertNull(ImportedTextEncoding.note(name, ImportedTextEncoding.Kind.UTF8))
        }
        // 好好的 UTF-8 里坏了两个字节：是坏了的 UTF-8，不当成 GBK 整份转乱。
        val damaged = dict.repeat(20).toByteArray().also { it[200] = 0xFF.toByte(); it[900] = 0xFE.toByte() }
        val d = file("damaged.dict.yaml", damaged)
        assertEquals(ImportedTextEncoding.Kind.DAMAGED_UTF8, ImportedTextEncoding.fixInPlace(d))
        assertArrayEquals(damaged, d.readBytes())
        // 一个生僻字，GBK、Big5 都解得开，分不出来：不猜。
        val one = "词\n".toByteArray(Charset.forName("GBK"))
        val o = file("one.txt", one)
        assertEquals(ImportedTextEncoding.Kind.UNKNOWN, ImportedTextEncoding.fixInPlace(o))
        assertArrayEquals(one, o.readBytes())
        assertTrue("UTF-8" in ImportedTextEncoding.note("one.txt", ImportedTextEncoding.Kind.UNKNOWN)!!)
        // 日文 Shift_JIS 解得开 GBK，但一个常用汉字也解不出：不当成 GBK 转。
        val sjis = "こんにちは\tkonnichiha\nありがとう\tarigatou\n".toByteArray(Charset.forName("Shift_JIS"))
        val j = file("ja.txt", sjis)
        assertTrue(ImportedTextEncoding.fixInPlace(j) != ImportedTextEncoding.Kind.GBK)
        assertArrayEquals(sjis, j.readBytes())
        // 韩文 EUC-KR 按 GBK 解得开，还解出一成多常用汉字（审查查出，以前会当成 GBK 转掉，改不回去）。
        val euckr = "안녕하세요\tannyeong\n감사합니다\tgamsa\n학교에 갑니다\thakgyo\n".repeat(30).toByteArray(Charset.forName("EUC-KR"))
        val k = file("ko.dict.yaml", euckr)
        val kind = ImportedTextEncoding.fixInPlace(k)
        assertTrue(kind.toString(), kind != ImportedTextEncoding.Kind.GBK && kind != ImportedTextEncoding.Kind.BIG5)
        assertArrayEquals(euckr, k.readBytes())
        // UTF-32LE 的 BOM 是 FF FE 00 00，开头和 UTF-16LE 一样：不当成 UTF-16 转（会夹进一串 U+0000）。
        val utf32 = "\uFEFF中国\tzhongguo\n".toByteArray(Charset.forName("UTF-32LE"))
        val u = file("u32.txt", utf32)
        assertEquals(ImportedTextEncoding.Kind.UNKNOWN, ImportedTextEncoding.fixInPlace(u))
        assertArrayEquals(utf32, u.readBytes())
    }

    /** 短的 GBK 方案文件，字节碰巧凑成几个 UTF-8 字：仍认成 GBK，不说成「坏了几个字节」。 */
    @Test fun shortGbkSchemaIsNotTakenForDamagedUtf8() {
        val text = "schema:\n  schema_id: flypy\n  name: 小鹤双拼\n"
        val f = file("flypy.schema.yaml", text.toByteArray(Charset.forName("GBK")))
        assertEquals(ImportedTextEncoding.Kind.GBK, ImportedTextEncoding.fixInPlace(f))
        assertEquals(text, utf8(f))
    }

    @Test fun onlyTextFilesAreLookedAt() {
        assertTrue(ImportedTextEncoding.isText("a.dict.yaml"))
        assertTrue(ImportedTextEncoding.isText("custom_phrase.TXT"))
        assertFalse(ImportedTextEncoding.isText("lua/x.lua"))
        assertFalse(ImportedTextEncoding.isText("words.gram"))
    }

    /** 整个方案包导进来：装上的是 UTF-8，提示里说转了哪个。 */
    @Test fun aGbkPackageIsInstalledAsUtf8() {
        val schema = "schema:\n  schema_id: mywubi\n  name: 我的五笔\ntranslator:\n  dictionary: mywubi\n"
        val zip = File(work, "mywubi.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, text) in listOf("mywubi.schema.yaml" to schema, "mywubi.dict.yaml" to dict)) {
                out.putNextEntry(ZipEntry(name)); out.write(text.toByteArray(Charset.forName("GBK"))); out.closeEntry()
            }
        }
        val result = runBlocking { ImportManager.import(app, Uri.fromFile(zip)) as ImportManager.ImportResult.Content }
        assertTrue(result.message, result.success)
        assertEquals(dict, File(rime, "mywubi.dict.yaml").readText())
        assertEquals(schema, File(rime, "mywubi.schema.yaml").readText())
        assertTrue(result.message, "mywubi.dict.yaml" in result.message && "GBK" in result.message)
    }

    /** 单独导一个短语文件（直接放进 rime 目录的那条路）也转。 */
    @Test fun aSingleGbkFileIsConvertedToo() {
        val text = "你好\tnh\t1\n地址是\tdzs\t1\n"
        val source = file("custom_phrase.txt", text.toByteArray(Charset.forName("GBK")))
        val result = runBlocking { ImportManager.import(app, Uri.fromFile(source)) as ImportManager.ImportResult.Content }
        assertTrue(result.message, result.success && result.installedDirect)
        assertEquals(text, File(rime, "custom_phrase.txt").readText())
        assertTrue(result.message, "GBK" in result.message)
    }
}
