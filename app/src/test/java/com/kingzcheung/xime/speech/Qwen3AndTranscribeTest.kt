package com.kingzcheung.xime.speech

import com.kingzcheung.xime.model.DownloadMirrors
import com.kingzcheung.xime.plugin.core.model.PluginCapabilities
import com.kingzcheung.xime.plugin.core.runtime.installer.XmlManager
import com.kingzcheung.xime.transcribe.AudioFileDecoder
import com.kingzcheung.xime.transcribe.SegmentStage
import com.kingzcheung.xime.transcribe.TaskPhase
import com.kingzcheung.xime.transcribe.TranscribeSegment
import com.kingzcheung.xime.transcribe.TranscribeStore
import com.kingzcheung.xime.transcribe.TranscribeTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.sin

class Qwen3AndTranscribeTest {

    @Test
    fun `qwen3 model catalog uses upstream release first and the domestic modelscope copy as mirror`() {
        val model = SpeechModelCatalog.models.firstOrNull { it.id == SpeechModelCatalog.QWEN3_ASR_06B }
        assertNotNull("SpeechModelCatalog 缺少 Qwen3-ASR 0.6B 条目", model)
        val version = model!!.versions.single()
        val archiveUrl = version.archiveUrl.orEmpty()
        assertTrue(
            "Qwen3-ASR 必须直接从上游官方仓库下载，当前地址：$archiveUrl",
            archiveUrl.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/"),
        )
        assertFalse("主地址保持上游，镜像只作备用", archiveUrl.contains("Cyletix", ignoreCase = true))
        // 他 12-13 要国内镜像：魔搭上是同一个归档的逐字节副本，同一个 sha256 校验。
        assertEquals(
            listOf(DownloadMirrors.CYIME_MODELSCOPE + "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2"),
            version.archiveMirrors,
        )
        assertEquals(64, version.sha256.length)
        val expectedFiles = setOf(
            "conv_frontend.onnx",
            "encoder.int8.onnx",
            "decoder.int8.onnx",
            "tokenizer/vocab.json",
            "tokenizer/merges.txt",
            "tokenizer/tokenizer_config.json",
        )
        assertEquals(expectedFiles, version.files.map { it.name }.toSet())
        assertTrue(version.files.all { it.sizeBytes > 0L && it.sha256.length == 64 })
    }

    @Test
    fun `third pass gate upgrades broken english terms while blocking repetition loops and truncation`() {
        val secondGate = SecondPassGate(
            model = null,
            enWords = setOf("sentiment", "analysis", "gemini", "claude", "codex", "exchange"),
        )
        val gate = ThirdPassGate(secondGate)

        // 1. 放行 Qwen3-ASR 对中英混输术语的跨词修复（ASCEND 真实案例：s体 analysis -> Sentiment Analysis）
        val upgraded = gate.refine(
            stage2Text = "今天我们做了一个 s体 analysis 的对比实验。",
            stage3Raw = "今天我们做了一个 Sentiment Analysis 的对比实验。",
        )
        assertTrue(upgraded.upgraded)
        assertEquals("今天我们做了一个 Sentiment Analysis 的对比实验。", upgraded.text)

        // 2. 拦截自回归重复循环幻觉
        val loop = gate.refine(
            stage2Text = "持续在线学习需要控制灾难性遗忘问题。",
            stage3Raw = "持续在线学习灾难性遗忘灾难性遗忘灾难性遗忘灾难性遗忘。",
        )
        assertFalse(loop.upgraded)
        assertEquals("repetition", loop.rejectReason)
        assertEquals("持续在线学习需要控制灾难性遗忘问题。", loop.text)

        // 3. 拦截严重截断
        val truncated = gate.refine(
            stage2Text = "今天下午三点在研究室讨论语音多阶段渐进识别架构。",
            stage3Raw = "今天下午。",
        )
        assertFalse(truncated.upgraded)
        assertEquals("truncated", truncated.rejectReason)
        assertEquals("今天下午三点在研究室讨论语音多阶段渐进识别架构。", truncated.text)

        // 4. 拦截已知英文多词被粘连成生造词（Gemini Claude -> Germanymanclo）
        val protectedEn = gate.refine(
            stage2Text = "我刚才对比了 Gemini Claude 的识别效果",
            stage3Raw = "我刚才对比了 Germanymanclo 的识别效果",
        )
        assertTrue(protectedEn.text.contains("Gemini Claude"))
    }

    @Test
    fun `streaming wav decoder resamples 48khz stereo splits natural pauses and transcribe store formats srt`() {
        val tempDir = Files.createTempDirectory("cyime_transcribe_test").toFile()
        try {
            // 构造一段 24 秒 48 kHz 双声道 WAV：0-9s 有声 -> 9-10.2s 静音 -> 10.2-20s 有声
            val sr = 48_000
            val totalSec = 20
            val frames = sr * totalSec
            val pcmBytes = ByteArray(frames * 4)
            val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                val sec = i.toDouble() / sr
                val active = sec < 9.0 || sec >= 10.2
                val v = if (active) (sin(2.0 * PI * 440.0 * sec) * 12_000).toInt().toShort() else 0.toShort()
                bb.putShort(v)
                bb.putShort(v)
            }
            val wavOut = ByteArrayOutputStream(44 + pcmBytes.size)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + pcmBytes.size)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(2) // Stereo
                putInt(sr)
                putInt(sr * 4)
                putShort(4)
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmBytes.size)
            }.array()
            wavOut.write(header)
            wavOut.write(pcmBytes)

            val targetWav = File(tempDir, "audio_demo.wav")
            val segmenter = AudioFileDecoder.StreamingChunkSegmenter()
            TranscribeStore.Wav16kWriter(targetWav).use { writer ->
                val ok = AudioFileDecoder.tryDecodeStandardWavStream(
                    ByteArrayInputStream(wavOut.toByteArray()),
                    writer,
                    segmenter,
                )
                assertTrue(ok)
                writer.flushHeader()
                val chunks = segmenter.finish(writer.totalSamples)
                assertEquals(20L * 16_000L, writer.totalSamples)
                assertEquals("应在 9–10.2 秒静音处自然切成 2 段", 2, chunks.size)
                val firstSlice = TranscribeStore.readWavSlice(targetWav, chunks[0].startSample, chunks[0].endSample)
                assertTrue(firstSlice.size in (8 * 16_000)..(11 * 16_000))
            }

            val task = TranscribeTask(
                id = "t1",
                title = "会议纪要",
                sourceKind = "file",
                createdAt = 1000L,
                durationMs = 20_000L,
                phase = TaskPhase.COMPLETED,
                segments = listOf(
                    TranscribeSegment(0, 0L, 9_500L, "第一段经 Qwen3 精修", "第一段初稿", SegmentStage.REFINED, "Qwen3-ASR 0.6B"),
                    TranscribeSegment(1, 10_200L, 20_000L, "第二段用户手改", "第二段初稿", SegmentStage.EDITED, "SenseVoice"),
                ),
            )
            TranscribeStore.saveTaskToDir(tempDir, task)
            val loaded = TranscribeStore.listTasksInDir(tempDir).single()
            assertEquals(2, loaded.segments.size)
            assertEquals(SegmentStage.EDITED, loaded.segments[1].stage)
            val srt = TranscribeStore.formatSrt(loaded)
            assertTrue(srt.contains("00:00:00,000 --> 00:00:09,500"))
            assertTrue(srt.contains("第一段经 Qwen3 精修"))
        } finally {
            tempDir.listFiles()?.forEach { it.delete() }
            tempDir.delete()
        }
    }

    @Test
    fun `transcribe plugin capability and bundled xipk match index digest`() {
        val cap = PluginCapabilities(transcribe = true)
        assertTrue(cap.transcribe)

        val repoRoot = listOf(File(".."), File(".")).first { File(it, "store/plugins/index.yaml").isFile }
        val xipk = File(repoRoot, "store/plugins/packages/transcribe-0.1.1.xipk")
        assertTrue("随包 transcribe-0.1.1.xipk 不存在", xipk.isFile)
        java.util.zip.ZipFile(xipk).use { zip ->
            val manifestEntry = zip.getEntry("manifest.yaml")
            assertNotNull("transcribe xipk 缺少 manifest.yaml", manifestEntry)
            val manifestText = zip.getInputStream(manifestEntry).bufferedReader(Charsets.UTF_8).readText()
            assertTrue(manifestText.contains("id: com.cyletix.cyime.plugin.transcribe"))
            assertTrue(manifestText.contains("transcribe: true"))
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(xipk.readBytes())
            .joinToString("") { "%02x".format(it) }
        val indexYaml = File(repoRoot, "store/plugins/index.yaml").readText(Charsets.UTF_8)
        assertTrue("store/plugins/index.yaml 未包含 transcribe 插件哈希 $sha", indexYaml.contains(sha))
    }

    @Test
    fun `qwen3 text is cut at the first end marker so made up text after it never reaches the transcript`() {
        // sherpa-onnx 1.13.8 decodes past <|endoftext|> (k2-fsa/sherpa-onnx#4294)
        assertEquals("我们下周一开会。", cleanQwen3Text("我们下周一开会。<|endoftext|> Yeni Yeni Yeni"))
        assertEquals("好的", cleanQwen3Text("好的<|im_end|>经过一番努力，终于成功。"))
        assertEquals("没有结束标记", cleanQwen3Text("没有结束标记"))
    }

    @Test
    fun `long qwen3 input is split into bounded parts instead of dropping its tail`() {
        val max = SherpaQwen3Recognizer.MAX_CHUNK_SAMPLES
        assertEquals(listOf(0 until 1000), SherpaQwen3Recognizer.splitRanges(1000))
        val ranges = SherpaQwen3Recognizer.splitRanges(max * 2 + 5)
        assertEquals(3, ranges.size)
        assertTrue(ranges.all { it.count() <= max })
        assertEquals(0, ranges.first().first)
        assertEquals(max * 2 + 4, ranges.last().last)
        ranges.zipWithNext().forEach { (a, b) -> assertEquals(a.last + 1, b.first) }
    }

    @Test
    fun `refined numbers follow the draft digits only where the draft has digits at the same place`() {
        val align = ThirdPassGate.Companion::alignNumbersToDraft
        assertEquals(
            "桥下垂直净空15米。该项目于2011年8月完工",
            align("桥下垂直净空15米，该项目于2011年8月完工", "桥下垂直净空十五米。该项目于二零一一年八月完工"),
        )
        assertEquals("增长了50%", align("增长了50%", "增长了百分之五十"))
        // 初稿不是数字的地方不动；「一样」「一起」这类词不会被改
        assertEquals("我们3点一起去，一样的", align("我们3点一起去，一样的", "我们三点一起去，一样的"))
        assertEquals("大家一起讨论", align("大家一起讨论2点", "大家一起讨论"))
        // 精修那段紧挨着别的汉字数字时不拆开改（初稿是半截写法「9十几」时不跟）
        assertEquals("才九十几", align("才9十几", "才九十几"))
        // 初稿没有数字时原样返回
        assertEquals("二零一一年", align("那一年", "二零一一年"))
    }

    @Test
    fun `third pass gate keeps draft number style after refinement`() {
        val gate = ThirdPassGate()
        val decision = gate.refine("他的床下颚上铺满了70多颗牙齿", "它的长下颚上布满了七十多颗牙齿")
        assertEquals("它的长下颚上布满了70多颗牙齿", decision.text)
    }

    @Test
    fun `refine windows group neighbours up to twenty seconds`() {
        val groups = RefineWindows.group(listOf(6_000L, 6_000L, 7_000L, 2_000L, 25_000L, 3_000L), { it })
        assertEquals(listOf(listOf(6_000L, 6_000L, 7_000L), listOf(2_000L), listOf(25_000L), listOf(3_000L)), groups)
    }

    @Test
    fun `window text is split back to segments at the draft boundaries`() {
        val split = RefineWindows::splitByDrafts
        assertEquals(
            listOf("这并不是告别，这是一个篇章的结束，也", "是新篇章的开始。", "钙、钾等元素属于金属，银和金等元素当然也是金属。"),
            split(
                listOf("这并不是告别，这是一个篇章的结束也。", "是新篇章的开始。", "钙甲等元素属于金属，银河金等元素当然也是金属。"),
                "这并不是告别，这是一个篇章的结束，也是新篇章的开始。钙、钾等元素属于金属，银和金等元素当然也是金属。",
            ),
        )
        // 精修把数字写成汉字、句末多了个逗号：句末标点归前一段
        assertEquals(
            listOf("桥下垂直净空十五米，该项目于二零一一年八月完工，", "但直到二零一七年三月才开始通车。"),
            split(listOf("桥下垂直净空15米，该项目于2011年8月完工。", "但直到2017年3月才开始通车。"),
                "桥下垂直净空十五米，该项目于二零一一年八月完工，但直到二零一七年三月才开始通车。"),
        )
        // 底噪被初稿认成英文词、精修没出字：这一段分到空
        assertEquals(
            listOf("科学家们可以得出结论：暗物质的影响方式与普通物质相同。", ""),
            split(listOf("科学作家们可以得出结论，暗物质的影响方式与普通物质相同。", "I."), "科学家们可以得出结论：暗物质的影响方式与普通物质相同。"),
        )
        // 全文一字不丢
        val drafts = listOf("今天我们讨论预算", "然后看一下项目进度", "最后定下周的里程碑")
        val refined = "今天我们讨论一下预算，然后看看项目进度，最后定下周的里程碑。"
        assertEquals(refined.replace(" ", ""), split(drafts, refined).joinToString(""))
        assertEquals(listOf("只有一段"), split(listOf("只一段"), " 只有一段 "))
        assertEquals(listOf("", ""), split(listOf("甲", "乙"), ""))
    }

    @Test
    fun `short english noise words are dropped when qwen hears nothing`() {
        val gate = ThirdPassGate()
        assertEquals("", gate.refine("The.", "").text)
        assertEquals("", gate.refine("I.", "").text)
        // 真有内容的初稿不丢
        assertEquals("好的", gate.refine("好的", "").text)
        assertEquals("Thank you.", gate.refine("Thank you.", "").text)
        assertFalse(ThirdPassGate.isNoiseWord("Claude说的"))
    }

    @Test
    fun `file import draft saves preserve already edited segments on disk`() {
        val dir = Files.createTempDirectory("cyime_transcribe_edit_preserve").toFile()
        try {
            val seg0 = TranscribeSegment(index = 0, startMs = 0L, endMs = 5_000L, text = "初稿第一段", stage = SegmentStage.DRAFT)
            val seg1 = TranscribeSegment(index = 1, startMs = 5_000L, endMs = 10_000L, text = "初稿第二段", stage = SegmentStage.DRAFT)
            val initial = TranscribeTask(
                id = "t1",
                title = "会议录音",
                sourceKind = "file",
                createdAt = 1_000L,
                phase = TaskPhase.DRAFTING,
                completedDrafts = 1,
                totalSegments = 2,
                segments = listOf(seg0),
            )
            TranscribeStore.saveTaskPreservingEditsToDir(dir, initial)

            // 用户在初稿仍生成后续段时手改了第一段
            val edited = TranscribeStore.updateSegmentTextInDir(dir, "t1", 0, "人工校订第一段")
            assertNotNull(edited)
            assertEquals(SegmentStage.EDITED, edited!!.segments[0].stage)

            // 后台服务拿着内存里的旧 seg0 + 新 seg1 落盘时，第一段手改内容和 EDITED 标记必须保留
            val saved = TranscribeStore.saveTaskPreservingEditsToDir(
                dir,
                initial.copy(completedDrafts = 2, segments = listOf(seg0, seg1)),
            )
            assertEquals(2, saved.segments.size)
            assertEquals("人工校订第一段", saved.segments[0].text)
            assertEquals(SegmentStage.EDITED, saved.segments[0].stage)
            assertEquals("初稿第二段", saved.segments[1].text)
            assertEquals(SegmentStage.DRAFT, saved.segments[1].stage)

            val reloaded = TranscribeStore.loadTaskFromFile(File(dir, "t1.json"))
            assertNotNull(reloaded)
            assertEquals("人工校订第一段", reloaded!!.segments[0].text)
            assertEquals(SegmentStage.EDITED, reloaded.segments[0].stage)
        } finally {
            dir.deleteRecursively()
        }
    }
}
