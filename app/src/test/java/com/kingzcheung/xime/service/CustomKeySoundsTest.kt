package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.BackupManager
import com.kingzcheung.xime.settings.BackupPreferenceStore
import com.kingzcheung.xime.settings.BackupRestoreTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin

class CustomKeySoundsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun makeStereoPcm16Wav(left: FloatArray, right: FloatArray, sampleRate: Int = 48_000): ByteArray {
        val frames = minOf(left.size, right.size)
        val dataBytes = frames * 4
        val out = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(2)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 4)
        header.putShort(4)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())
        val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            pcm.putShort((left[i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
            pcm.putShort((right[i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        out.write(pcm.array())
        return out.toByteArray()
    }

    private fun synthClickStroke(
        out: FloatArray,
        fs: Int,
        startSec: Double,
        dtReleaseMs: Double,
        freqHz: Double,
        pressAmp: Double,
        releaseAmp: Double,
    ) {
        fun addBurst(atSec: Double, amp: Double, f: Double) {
            val s0 = (atSec * fs).roundToInt()
            val len = (0.018 * fs).roundToInt()
            for (i in 0 until len) {
                val idx = s0 + i
                if (idx !in out.indices) break
                val t = i.toDouble() / fs
                val env = exp(-t / 0.0038)
                out[idx] += (amp * env * (0.75 * sin(2.0 * PI * f * t) + 0.25 * sin(2.0 * PI * f * 1.65 * t))).toFloat()
            }
        }
        addBurst(startSec, pressAmp, freqHz)
        addBurst(startSec + dtReleaseMs / 1000.0, releaseAmp, freqHz * 1.05)
    }

    @Test fun `stereo recording with inactive secondary mic selects active channel without 6dB loss`() {
        val fs = 48_000
        val left = FloatArray(fs / 2)
        val right = FloatArray(fs / 2) { 0.0005f * sin(2.0 * PI * 300.0 * it / fs).toFloat() } // -66 dBFS dead mic
        synthClickStroke(left, fs, startSec = 0.12, dtReleaseMs = 60.0, freqHz = 2100.0, pressAmp = 0.20, releaseAmp = 0.18)

        val wav = makeStereoPcm16Wav(left, right, fs)
        val decoded = CustomKeySounds.decodeWavStreamToCleanMono44k(wav.inputStream())
        assertNotNull(decoded)
        val peak = decoded!!.maxOf { abs(it) }
        // 若被错误混音 (L+R)/2，峰值会掉到 ~0.10；选左声道则保持 ~0.19~0.20
        assertTrue("expected active channel peak ~0.19, got $peak", peak > 0.16f)
    }

    @Test fun `single stroke processor trims silence keeps press and release and calibrates loudness`() {
        val fs = CustomKeySounds.TARGET_SR
        val raw = FloatArray((1.4 * fs).roundToInt()) { i ->
            // -56 dBFS 模拟房间底噪
            (0.0015 * sin(2.0 * PI * 190.0 * i / fs)).toFloat()
        }
        synthClickStroke(raw, fs, startSec = 0.48, dtReleaseMs = 62.0, freqHz = 2050.0, pressAmp = 0.08, releaseAmp = 0.07)

        val processed = CustomKeySounds.processSingleClip(raw)
        val durMs = processed.size * 1000.0 / fs
        assertTrue("duration=$durMs ms should trim 1.4s silence yet keep press+release", durMs in 115.0..160.0)

        val peakDb = 20.0 * log10(processed.maxOf { abs(it) }.toDouble().coerceAtLeast(1e-12))
        assertTrue("peakDb=$peakDb should be audible and <= -1 dBFS", peakDb in -12.0..-0.95)

        assertEquals(KeySoundLoudness.targetDb(KeySoundSlot.STANDARD), KeySoundLoudness.levelDb(processed), 0.2)
    }

    @Test fun `multi stroke recording auto extracts 4 distinct slots by acoustic profile`() {
        val fs = CustomKeySounds.TARGET_SR
        val raw = FloatArray((3.2 * fs).roundToInt())
        // 4 个声学特征不同的击键 + 最末尾 80 ms 停止录音触屏杂音
        synthClickStroke(raw, fs, startSec = 0.45, dtReleaseMs = 60.0, freqHz = 2400.0, pressAmp = 0.16, releaseAmp = 0.15) // 清脆 1u
        synthClickStroke(raw, fs, startSec = 0.95, dtReleaseMs = 64.0, freqHz = 560.0, pressAmp = 0.18, releaseAmp = 0.17)  // 低沉空格
        synthClickStroke(raw, fs, startSec = 1.45, dtReleaseMs = 56.0, freqHz = 950.0, pressAmp = 0.17, releaseAmp = 0.16)  // 次低沉回车
        synthClickStroke(raw, fs, startSec = 1.95, dtReleaseMs = 55.0, freqHz = 1850.0, pressAmp = 0.21, releaseAmp = 0.13) // 强起音删除
        synthClickStroke(raw, fs, startSec = 3.12, dtReleaseMs = 25.0, freqHz = 400.0, pressAmp = 0.12, releaseAmp = 0.04)  // 尾部停录触碰

        val pack = CustomKeySounds.extractPackFromMono44k(raw)
        assertEquals(KeySoundSlot.entries.toSet(), pack.keys)
        for ((slot, clip) in pack) {
            val durMs = clip.size * 1000.0 / fs
            assertTrue("$slot dur=$durMs", durMs in 110.0..155.0)
            assertEquals("$slot", KeySoundLoudness.targetDb(slot), KeySoundLoudness.levelDb(clip), 0.2)
        }
    }

    @Test fun `the same strokes recorded near or far come out equally loud and never clip`() {
        val fs = CustomKeySounds.TARGET_SR
        for (volume in doubleArrayOf(0.01, 0.1, 0.9)) for (hz in doubleArrayOf(400.0, 1200.0, 3500.0)) for (slot in KeySoundSlot.entries) {
            val raw = FloatArray(fs)
            synthClickStroke(raw, fs, startSec = 0.4, dtReleaseMs = 62.0, freqHz = hz, pressAmp = volume, releaseAmp = volume * 0.8)
            val out = CustomKeySounds.processSingleClip(raw, slot)
            assertEquals("volume=$volume hz=$hz $slot", KeySoundLoudness.targetDb(slot), KeySoundLoudness.levelDb(out), 0.5)
            assertTrue(out.maxOf { abs(it) } <= KeySoundLoudness.PEAK_CEILING)
        }
    }

    @Test fun `sounds imported before are leveled once and keep their names`() {
        val files = tmp.newFolder("old")
        val base = CustomKeySounds.dir(files).apply { mkdirs() }
        val x = FloatArray(6100)
        synthClickStroke(x, CustomKeySounds.TARGET_SR, startSec = 0.01, dtReleaseMs = 62.0, freqHz = 2000.0, pressAmp = 0.9, releaseAmp = 0.8)
        val standard = CustomKeySounds.slotFile(files, KeySoundSlot.STANDARD)
        val space = CustomKeySounds.slotFile(files, KeySoundSlot.SPACE)
        val enter = CustomKeySounds.slotFile(files, KeySoundSlot.ENTER)
        standard.writeBytes(CustomKeySounds.encodePcm16MonoWav(x))
        space.writeBytes(CustomKeySounds.encodePcm16MonoWav(x))
        enter.writeText("not a wav, only long enough to look like a file")
        File(base, CustomKeySounds.META_FILE).writeText("""{"standard":{"name":"fox.m4a","durationMs":138}}""")

        CustomKeySounds.relevelStored(files)
        fun level(file: File) = KeySoundLoudness.levelDb(CustomKeySounds.decodeWavStreamToCleanMono44k(file.inputStream())!!)
        assertEquals(KeySoundLoudness.targetDb(KeySoundSlot.STANDARD), level(standard), 0.2)
        assertEquals(KeySoundLoudness.targetDb(KeySoundSlot.SPACE), level(space), 0.2)
        assertEquals("not a wav, only long enough to look like a file", enter.readText())
        assertEquals("fox.m4a", CustomKeySounds.readStatus(files)[KeySoundSlot.STANDARD]?.sourceName)
        assertEquals("space.wav", CustomKeySounds.readStatus(files)[KeySoundSlot.SPACE]?.sourceName)

        val marked = CustomKeySounds.encodePcm16MonoWav(x)
        standard.writeBytes(marked)
        CustomKeySounds.relevelStored(files)
        assertTrue("already leveled files are left alone", standard.readBytes().contentEquals(marked))
        CustomKeySounds.relevelStored(tmp.newFolder("none"))
    }

    @Test fun `local backup exports and atomically restores custom key sounds and rejects invalid wav`() {
        val srcFiles = tmp.newFolder("src")
        val soundDir = CustomKeySounds.dir(srcFiles).apply { mkdirs() }
        val clip = FloatArray(4410) { i -> (0.2 * sin(2.0 * PI * 1000.0 * i / 44100.0)).toFloat() }
        File(soundDir, "standard.wav").writeBytes(CustomKeySounds.encodePcm16MonoWav(clip))
        File(soundDir, "meta.json").writeText("""{"standard":{"name":"fox.m4a","durationMs":100}}""")
        // 导入时断电留下的空文件：恢复时通不过校验，导出就不带它，免得整份备份恢复不了。
        File(soundDir, "space.wav").writeBytes(ByteArray(0))

        val exported = BackupManager.localBackupFiles(srcFiles, includePersonal = false)
        val entryNames = exported.map { it.first }.toSet()
        assertTrue("_xime_backup/key_sounds/standard.wav" in entryNames)
        assertTrue("_xime_backup/key_sounds/meta.json" in entryNames)
        assertFalse("坏的音效文件不导出", "_xime_backup/key_sounds/space.wav" in entryNames)

        val settings = mutableMapOf("kime_settings" to """{"key_sound_style":{"t":"s","v":"custom"}}""")
        val store = object : BackupPreferenceStore {
            override fun validate(json: ByteArray) { BackupManager.parsePrefs(json) }
            override fun snapshot(name: String) = (settings[name] ?: "{}").toByteArray()
            override fun restore(name: String, json: ByteArray, replace: Boolean, replaceKeyPrefs: Boolean) {
                settings[name] = json.decodeToString()
            }
        }

        val zipBytes = ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { zos ->
                zos.putNextEntry(ZipEntry("_xime_backup/settings.json"))
                zos.write(settings.getValue("kime_settings").toByteArray())
                zos.closeEntry()
                for ((entryName, file) in exported) {
                    zos.putNextEntry(ZipEntry(entryName))
                    zos.write(file.readBytes())
                    zos.closeEntry()
                }
            }
        }.toByteArray()

        val dstFiles = tmp.newFolder("dst")
        assertTrue(BackupRestoreTransaction.restore(dstFiles, store, zipBytes).isSuccess)
        val restoredStatus = CustomKeySounds.readStatus(dstFiles)
        assertEquals("fox.m4a", restoredStatus[KeySoundSlot.STANDARD]?.sourceName)
        assertEquals(100, restoredStatus[KeySoundSlot.STANDARD]?.durationMs)

        // 坏 WAV 条目整包拒绝，不覆盖已有自定义音效
        val badZip = ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { zos ->
                zos.putNextEntry(ZipEntry("_xime_backup/settings.json"))
                zos.write(settings.getValue("kime_settings").toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("_xime_backup/key_sounds/standard.wav"))
                zos.write("NOT_A_WAV_FILE_AT_ALL_123456789012345678901234567890".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()
        assertTrue(BackupRestoreTransaction.restore(dstFiles, store, badZip).isFailure)
        assertFalse(dstFiles.listFiles().orEmpty().any { it.name.startsWith(".restore-") })
        assertEquals("fox.m4a", CustomKeySounds.readStatus(dstFiles)[KeySoundSlot.STANDARD]?.sourceName)
    }

    // ---- 坏输入：只准给出「太短」「几乎静音」这类提示或读不出来，不准崩 ----

    /** 手写一个 WAV：声明的声道数、采样率、数据长度都可以和实际内容对不上。 */
    private fun rawWav(
        data: ByteArray,
        channels: Int = 1,
        sampleRate: Int = 44_100,
        bits: Int = 16,
        format: Int = 1,
        declaredDataBytes: Int = data.size,
    ): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + declaredDataBytes)
        header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        header.putShort(format.toShort()).putShort(channels.toShort()).putInt(sampleRate)
        header.putInt(sampleRate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(declaredDataBytes)
        return header.array() + data
    }

    private fun clickPcm16(seconds: Double = 0.4): ByteArray {
        val fs = CustomKeySounds.TARGET_SR
        val x = FloatArray((seconds * fs).roundToInt())
        synthClickStroke(x, fs, startSec = 0.1, dtReleaseMs = 60.0, freqHz = 2000.0, pressAmp = 0.3, releaseAmp = 0.25)
        return CustomKeySounds.encodePcm16MonoWav(x).drop(44).toByteArray()
    }

    /** 和导入走同一条路。返回 true = 做成了音效，false = 正常拒绝；其他异常原样抛出，测试就会失败。 */
    private fun imports(wav: ByteArray): Boolean {
        val mono = CustomKeySounds.decodeWavStreamToCleanMono44k(wav.inputStream()) ?: return false
        return processes(mono)
    }

    private fun processes(mono: FloatArray): Boolean {
        val single = try { CustomKeySounds.processSingleClip(mono) } catch (e: IllegalArgumentException) {
            assertFalse("the reason is shown to the user", e.message.isNullOrBlank()); null
        }
        val pack = try { CustomKeySounds.extractPackFromMono44k(mono) } catch (e: IllegalArgumentException) {
            assertFalse("the reason is shown to the user", e.message.isNullOrBlank()); null
        }
        single?.let { assertTrue(it.isNotEmpty() && it.all { v -> v.isFinite() }) }
        pack?.values?.forEach { assertTrue(it.isNotEmpty() && it.all { v -> v.isFinite() }) }
        assertEquals("both import buttons agree", single == null, pack == null)
        return single != null
    }

    @Test fun `empty and header only files are rejected`() {
        assertFalse(imports(ByteArray(0)))
        assertFalse(imports(rawWav(ByteArray(0))))
        assertFalse("no data chunk at all", imports(rawWav(ByteArray(0)).copyOf(36)))
        assertFalse("says it has data, has none", imports(rawWav(ByteArray(0), declaredDataBytes = 88_200)))
    }

    @Test fun `one sample and very short clips are rejected`() {
        assertFalse(imports(rawWav(byteArrayOf(0, 64))))
        for (n in intArrayOf(0, 1, 2, 3, 15, 16, 100, 440)) assertFalse("$n samples", processes(FloatArray(n) { 0.5f }))
    }

    @Test fun `silence and constant level are rejected`() {
        assertFalse(imports(rawWav(ByteArray(88_200))))
        assertFalse("constant level is no sound", processes(FloatArray(44_100) { 0.5f }))
        assertFalse("not a number", processes(FloatArray(44_100) { Float.NaN }))
    }

    @Test fun `zero channels or zero sample rate are rejected`() {
        val pcm = clickPcm16()
        assertTrue("the same data is fine with a good header", imports(rawWav(pcm)))
        assertFalse(imports(rawWav(pcm, channels = 0)))
        assertFalse(imports(rawWav(pcm, sampleRate = 0)))
        assertFalse(imports(rawWav(pcm, sampleRate = -1)))
        assertFalse(imports(rawWav(pcm, bits = 0)))
    }

    @Test fun `data length larger than the file uses what is there`() {
        val pcm = clickPcm16()
        for (declared in intArrayOf(pcm.size + 1, pcm.size * 10, Int.MAX_VALUE, -1)) {
            val mono = CustomKeySounds.decodeWavStreamToCleanMono44k(rawWav(pcm, declaredDataBytes = declared).inputStream())
            assertEquals("declared=$declared", pcm.size / 2, mono?.size)
            assertTrue(processes(mono!!))
        }
    }

    @Test fun `every sample format decodes with one two and three channels`() {
        for ((format, bits) in listOf(1 to 8, 1 to 16, 1 to 24, 3 to 32)) for (channels in 1..3) {
            val data = ByteArray(4410 * channels * bits / 8) { (it * 37 % 251).toByte() }
            val mono = CustomKeySounds.decodeWavStreamToCleanMono44k(rawWav(data, channels, bits = bits, format = format).inputStream())
            assertEquals("$bits bit, $channels channels", 4410, mono?.size)
            processes(mono!!)
        }
    }

    @Test fun `cut off and damaged files never crash the import`() {
        val good = rawWav(clickPcm16())
        for (length in 0..200) imports(good.copyOf(length))
        val random = java.util.Random(20261223)
        repeat(300) {
            val bad = good.copyOf()
            repeat(1 + random.nextInt(4)) { bad[random.nextInt(44)] = random.nextInt(256).toByte() }
            imports(bad)
        }
        repeat(200) { processes(FloatArray(441 + random.nextInt(9000)) { (random.nextGaussian() * 0.2).toFloat().coerceIn(-1f, 1f) }) }
    }
}
