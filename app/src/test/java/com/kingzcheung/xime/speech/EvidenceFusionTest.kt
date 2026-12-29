package com.kingzcheung.xime.speech

import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class EvidenceFusionTest {
    private fun asset(name: String): String =
        listOf(File("src/main/assets/speech/$name"), File("app/src/main/assets/speech/$name")).first { it.isFile }.readText()
    private val model by lazy { FusionModel.parse(asset("fusion-model.json")) }
    private val policy by lazy { SpeechPolicy.parse(asset("speech-policy.json")) }

    /**
     * 金标准（bench/export.py 从训练脚本导出，Windows 端同一份）：同样的两段文字和每处 dA，
     * 对齐出的分歧、每处概率、换不换回、最终文字都必须一致。
     */
    @Test fun goldenCases_matchTheTrainingScript() {
        val golden = JSONObject(javaClass.classLoader!!.getResource("speech/fusion-golden.json")!!.readText())
        assertEquals(golden.getDouble("threshold"), model.threshold, 1e-9)
        val cases = golden.getJSONArray("cases")
        var regions = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val first = c.getString("first"); val second = c.getString("second")
            val f = EvidenceFusion.units(first); val s = EvidenceFusion.units(second)
            val found = diffRegions(f.keys, s.keys)
            val rs = c.getJSONArray("regions")
            assertEquals("case $i regions", rs.length(), found.size)
            val keep = ArrayList<Region>()
            for (j in 0 until rs.length()) {
                val g = rs.getJSONObject(j); val r = g.getJSONArray("r")
                val expected = Region(r.getInt(0), r.getInt(1), r.getInt(2), r.getInt(3))
                assertEquals("case $i region $j", expected, found[j])
                val dA = if (g.isNull("dA")) null else g.getDouble("dA")
                val x = EvidenceFusion.features(model, first, second, f, s, expected, dA, c.getDouble("dur"), rs.length(),
                    c.getString("first_model"), c.getString("second_model"))
                val want = g.getJSONArray("features")
                for (k in x.indices) assertEquals("case $i region $j feature ${model.features[k]}", want.getDouble(k), x[k], 1e-9)
                val p = model.probability(x)
                assertEquals("case $i region $j p", g.getDouble("p"), p, 1e-5)
                if (abs(p - model.threshold) > 1e-6) assertEquals("case $i region $j back", g.getBoolean("back"), p > model.threshold)
                if (g.getBoolean("back")) keep.add(expected)
                regions++
            }
            val out = if (keep.isEmpty()) second else EvidenceFusion.splice(first, second, f, s, keep)
            assertEquals("case $i text", c.getString("out").filterNot { it == ' ' }, out.filterNot { it == ' ' })
        }
        assertTrue(regions > 500)
    }

    // ── 声音证据：CTC 前向（从原 AcousticFusionTest 搬来）──
    private fun frame(vararg p: Pair<Int, Float>) = CtcHotwordSearch.Frame(
        p.map { it.first }.toIntArray(), p.map { it.second }.toFloatArray(), p.firstOrNull { it.first == 0 }?.second ?: -20f)

    @Test fun ctcScorer_sumsAllAlignments() {
        val fs = listOf(frame(1 to ln(0.6f), 0 to ln(0.4f)), frame(1 to ln(0.3f), 0 to ln(0.7f)))
        val expected = ln(0.6 * 0.3 + 0.6 * 0.7 + 0.4 * 0.3)
        assertEquals(expected, CtcScorer(fs, 0).logLikelihood(intArrayOf(1)), 1e-5)
        assertEquals(ln(0.4 * 0.7), CtcScorer(fs, 0).logLikelihood(IntArray(0)), 1e-5)
    }

    @Test fun ctcScorer_tokensOutsideTopK_takeTheLastKeptValue() {
        val fs = listOf(frame(1 to -0.1f, 2 to -3f, 0 to -5f))
        assertEquals(-5.0, CtcScorer(fs, 0).logLikelihood(intArrayOf(7)), 1e-6)
    }

    @Test fun noAcousticEvidence_stillDecidesEveryRegion() {
        // 声音分算不了时 dA 记为缺失，照样交给判定模型，不退回整句替换。
        val d = EvidenceFusion.fuse(model, "我在说", "我再说", "paraformer", "sensevoice", 1.0) { null }
        assertEquals(1, d.regions)
    }

    @Test fun identicalResults_needNoDecision() {
        val d = EvidenceFusion.fuse(model, "我在说。", "我在说", "paraformer", "sensevoice", 1.0) { 0.0 }
        assertEquals("我在说", d.text); assertEquals(0, d.regions)
    }

    // ── 调度：方案由调度表的实测数定 ──
    private fun plan(s: SpeechScenario, tier: DeviceTier, vararg installed: String) =
        SpeechPlanner.plan(policy, s, "zh", tier, installed.toSet())

    @Test fun phoneDictation_withXasr_usesItsResultDirectly() {
        // Paraformer>X-ASR 逐处融合 8.09% 不如直接用 X-ASR 7.98%；千问在手机上 10 秒音频要约 11 秒，超出预算。
        val p = plan(SpeechScenario.DICTATION, DeviceTier.PHONE, "paraformer", "sensevoice", "xasr", "qwen3")!!
        assertEquals("paraformer", p.draft); assertEquals(listOf(SpeechPlan.Step("xasr", false)), p.steps)
    }

    @Test fun phoneDictation_withoutXasr_fusesSenseVoiceWithTheDraft() {
        val p = plan(SpeechScenario.DICTATION, DeviceTier.PHONE, "paraformer", "sensevoice")!!
        assertEquals(listOf(SpeechPlan.Step("sensevoice", true)), p.steps)
    }

    @Test fun streamingXasr_becomesTheDraftOnceDownloaded() {
        val p = plan(SpeechScenario.DICTATION, DeviceTier.PHONE, "xstream", "paraformer", "sensevoice")!!
        assertEquals("xstream", p.draft); assertEquals(listOf(SpeechPlan.Step("sensevoice", true)), p.steps)
    }

    @Test fun pcContinuous_fusesXasrWithQwen() {
        val p = plan(SpeechScenario.CONTINUOUS, DeviceTier.PC, "xstream", "sensevoice", "xasr", "qwen3")!!
        assertEquals(listOf(SpeechPlan.Step("xasr", false), SpeechPlan.Step("qwen3", true)), p.steps)
    }

    @Test fun phoneCaptions_neverRunQwen() {
        val p = plan(SpeechScenario.CAPTION, DeviceTier.PHONE, "paraformer", "sensevoice", "xasr", "qwen3")!!
        assertTrue(p.steps.none { it.model == "qwen3" })
    }

    @Test fun phoneFile_mayRunQwen() {
        val p = plan(SpeechScenario.FILE, DeviceTier.PHONE, "paraformer", "sensevoice", "xasr", "qwen3")!!
        assertEquals("qwen3", p.finalModel)
    }

    @Test fun withoutSenseVoice_thereIsNoAcousticEvidence_soNothingIsFused() {
        val p = plan(SpeechScenario.CONTINUOUS, DeviceTier.PC, "paraformer", "xasr", "qwen3")!!
        assertTrue(p.steps.none { it.fuse })
    }

    @Test fun measuredDeviceSpeed_overridesThePrior() {
        // 本机千问很快（每秒音频 0.1 秒）：即时输入也能用上。
        val p = SpeechPlanner.plan(policy, SpeechScenario.DICTATION, "zh", DeviceTier.PC, setOf("xstream", "sensevoice", "xasr", "qwen3")) {
            if (it == "qwen3") 0.1 else null
        }!!
        assertEquals("qwen3", p.finalModel)
    }

    @Test fun pcCaptions_fuseQwenWithSenseVoice() {
        // 实测：千问>SenseVoice 逐处融合 7.65%，比 SenseVoice>千问 7.77%、Paraformer>千问 7.90% 都好。
        val p = plan(SpeechScenario.CAPTION, DeviceTier.PC, "paraformer", "sensevoice", "qwen3")!!
        assertEquals(listOf(SpeechPlan.Step("qwen3", false), SpeechPlan.Step("sensevoice", true)), p.steps)
    }

    @Test fun unmeasuredLanguages_areLeftToTheExistingDefaults() {
        assertEquals(null, SpeechPlanner.plan(policy, SpeechScenario.DICTATION, "ko", DeviceTier.PHONE, setOf("sensevoice")))
    }

    // 日语（短句听写实测，四组公开数据和真实会议录音方向一致）：SenseVoice 比千问好，表里日语就不选千问。这是数据，不是代码里的规则。
    @Test fun japanese_keepsSenseVoice_andQwenDoesNotRewriteIt() {
        val pc = SpeechPlanner.plan(policy, SpeechScenario.MEETING, "ja", DeviceTier.PC, setOf("sensevoice", "qwen3"))!!
        assertFalse(pc.uses("qwen3")); assertEquals("sensevoice", pc.finalModel)
        val file = SpeechPlanner.plan(policy, SpeechScenario.FILE, "ja", DeviceTier.PHONE, setOf("zipformer-ja-int8", "sensevoice", "qwen3"))!!
        assertFalse(file.uses("qwen3"))
        assertTrue("no Japanese pair was measured, so nothing Japanese is fused", file.steps.none { it.fuse })
        assertTrue(SpeechPlanner.plan(policy, SpeechScenario.MEETING, "zh", DeviceTier.PC, setOf("sensevoice", "qwen3"))!!.uses("qwen3"))
    }

    // 日语听写选哪个模型是表里日语短句听写的数（FLEURS + Common Voice），不是代码写死（与 Windows FusionTests 同一组）。
    @Test fun japaneseDictation_followsTheTable() {
        fun ja(vararg installed: String) = SpeechPlanner.plan(policy, SpeechScenario.DICTATION, "ja", DeviceTier.PHONE, installed.toSet())!!
        ja("zipformer-ja-int8", "zipformer-ja-fp32", "sensevoice").let { assertEquals("zipformer-ja-fp32", it.draft); assertTrue(it.steps.isEmpty()) }
        ja("zipformer-ja-int8", "sensevoice").let { assertEquals("zipformer-ja-int8", it.draft); assertTrue(it.steps.isEmpty()) }
        ja("sensevoice").let { assertEquals(null, it.draft); assertEquals("sensevoice", it.finalModel) }
        assertEquals("zipformer-ja-fp32", SpeechPlanner.policyId(SpeechModelCatalog.ZIPFORMER_JA))
        assertEquals("zipformer-ja-int8", SpeechPlanner.policyId(SpeechModelCatalog.ZIPFORMER_JA_INT8))
    }

    @Test fun detectedLanguage_decides() {
        assertEquals("ja", SpeechPlanner.languageOf(listOf("Yeah.", "次に二つ目の発見です。", "ここでは関係性を見ます。")))
        assertEquals("zh", SpeechPlanner.languageOf(listOf("我买了优の良品的零食，今天到货了。", "用 Python 写的")))
        assertEquals("en", SpeechPlanner.languageOf(listOf("We use the API.")))
        assertEquals("ko", SpeechPlanner.languageOf(listOf("안녕하세요 여러분")))
        assertEquals("", SpeechPlanner.languageOf(listOf("", "。")))
        assertEquals("ja", SpeechPlanner.spoken("auto", "ja")); assertEquals("zh", SpeechPlanner.spoken("auto"))
    }

    @Test fun qwenRefinesOnlyWhereItMeasuredBetter() {
        fun refines(lang: String) = SpeechPlanner.plan(policy, SpeechScenario.FILE, lang, DeviceTier.PHONE, setOf("sensevoice", "qwen3"))?.uses("qwen3") == true
        assertTrue(refines("zh")); assertTrue(refines("en")); assertFalse(refines("ja")); assertFalse(refines("ko"))
    }

    // 手动指定（他 12-14 22:47：要自己试过才知道哪个好）：指定了照指定，数字照表算（与 Windows FusionTests 同一组）。
    @Test fun manualChoice_isUsedAsChosen_withTheTablesNumbers() {
        val pinned = SpeechPlanner.choose(policy, SpeechScenario.DICTATION, "ja", DeviceTier.PHONE,
            setOf("zipformer-ja-int8", "zipformer-ja-fp32", "sensevoice"), "zipformer-ja-int8:")!!
        assertEquals("zipformer-ja-int8", pinned.draft); assertTrue(pinned.steps.isEmpty()); assertEquals(9.3, pinned.expectedCer, 1e-9)
        assertEquals("zipformer-ja-int8", SpeechPlanner.choose(policy, SpeechScenario.DICTATION, "ja", DeviceTier.PHONE,
            setOf("zipformer-ja-int8", "sensevoice"), SpeechPlanner.AUTO)!!.draft)
        val fused = SpeechPlanner.evaluate(policy, "zh", "paraformer:sensevoice", true)
        assertTrue(fused.steps[0].fuse); assertEquals(8.88, fused.expectedCer, 1e-9)
        assertEquals("错字率 8.9% · 参照人工文稿（公开录音） · 每秒语音算 0.21 秒", SpeechPlanner.numbers(policy, fused, DeviceTier.PC, "zh"))
        assertEquals("错字率 8.9% · 参照人工文稿（公开录音） · 每秒语音算 0.27 秒", SpeechPlanner.numbers(policy, fused, DeviceTier.PHONE, "zh"))
        assertTrue(SpeechPlanner.numbers(policy, SpeechPlanner.evaluate(policy, "en", "paraformer:", true), DeviceTier.PC, "en").startsWith("错字率没测过 · 每秒语音算"))
        assertTrue(SpeechPlanner.numbers(policy, SpeechPlanner.evaluate(policy, "ja", "zipformer-ja-fp32:", true), DeviceTier.PHONE, "ja").endsWith("速度没测过"))
        assertEquals("千问 0.6B → SenseVoice", SpeechPlanner.label(":qwen3,sensevoice"))
        assertEquals(null to listOf("sensevoice"), SpeechPlanner.parseId(":sensevoice"))
        assertEquals("paraformer:sensevoice,xasr", SpeechPlanner.idOf("paraformer", listOf("sensevoice", "xasr")))
        // 不融合（没有 SenseVoice 做声音证据）时用表里「直接用后一个」的数。
        assertEquals(8.96, SpeechPlanner.evaluate(policy, "zh", "paraformer:sensevoice", false).expectedCer, 1e-9)
        assertEquals(7.77, SpeechPlanner.evaluate(policy, "zh", ":sensevoice,qwen3", true).expectedCer, 1e-9)
    }

    // 小字按实际走的路径取数（Windows 0007 在电脑上发现：没有融合那一步时仍按融合取数）。安卓千问走把关器替换、不融合。
    @Test fun pathNumbers_followTheRealPath() {
        assertEquals("错字率 中文 8.0% / 英文 5.5% / 日语 17.3% · 参照人工文稿（公开录音） · 每秒语音算 1.37 秒",
            SpeechPlanner.numbersByLanguage(policy, SpeechScenario.CAPTION, "paraformer:sensevoice,qwen3", false, DeviceTier.PHONE))
        assertEquals("错字率 中文 8.9% / 英文 7.5% / 日语 11.2% · 参照人工文稿（公开录音） · 每秒语音算 0.27 秒",
            SpeechPlanner.numbersByLanguage(policy, SpeechScenario.CAPTION, "paraformer:sensevoice", true, DeviceTier.PHONE))
        assertEquals("错字率 中文 9.0% / 英文 7.5% / 日语 11.2% · 参照人工文稿（公开录音） · 每秒语音算 0.27 秒",
            SpeechPlanner.numbersByLanguage(policy, SpeechScenario.CAPTION, "paraformer:sensevoice", false, DeviceTier.PHONE))
        // 录音转文字是长录音：日语查 ja-long 那一栏（会议录音上的实测），不拿短句听写的数。
        assertEquals("错字率 中文 9.0% / 英文 7.5% / 日语 37.9% · 中文、英文参照人工文稿（公开录音）；日语参照 Whisper large-v3 机器稿（一段日语会议，不是人工稿，turbo 的错字率会显得偏低） · 每秒语音算 0.27 秒",
            SpeechPlanner.numbersByLanguage(policy, SpeechScenario.FILE, "paraformer:sensevoice", false, DeviceTier.PHONE))
        assertEquals("错字率 中文 8.0% / 英文 5.5% / 日语 59.2% · 中文、英文参照人工文稿（公开录音）；日语参照 Whisper large-v3 机器稿（一段日语会议，不是人工稿，turbo 的错字率会显得偏低） · 每秒语音算 1.37 秒",
            SpeechPlanner.numbersByLanguage(policy, SpeechScenario.FILE, "paraformer:sensevoice,qwen3", false, DeviceTier.PHONE))
    }

    // 长录音一栏（与 Windows FusionTests 同一组）：会议、录音转写查 ja-long，听写、字幕照旧查短句那一栏。
    @Test fun longRecordings_useTheirOwnColumn() {
        assertEquals("ja-long", SpeechPlanner.column(policy, SpeechScenario.FILE, "ja"))
        assertEquals("ja", SpeechPlanner.column(policy, SpeechScenario.DICTATION, "ja"))
        assertEquals("zh", SpeechPlanner.column(policy, SpeechScenario.MEETING, "zh"))
        val file = SpeechPlanner.plan(policy, SpeechScenario.FILE, "ja", DeviceTier.PHONE, setOf("sensevoice", "qwen3"))!!
        assertFalse(file.uses("qwen3")); assertEquals(34.1, file.expectedCer, 1e-9)
        val pc = SpeechPlanner.plan(policy, SpeechScenario.MEETING, "ja", DeviceTier.PC, setOf("sensevoice", "qwen3", "whisper-turbo"))!!
        assertEquals(listOf("sensevoice", "whisper-turbo"), pc.steps.map { it.model }); assertEquals(25.1, pc.expectedCer, 1e-9)
        assertEquals("gate", policy.pair("ja-long", "sensevoice", "whisper-turbo")!!.how)
        assertEquals(0.3, policy.pair("ja-long", "sensevoice", "whisper-turbo")!!.minSimilarity, 1e-9)
        assertEquals(28.0, policy.scenarios.getValue("meeting").windowSec.getValue("ja-long"), 1e-9)
        // 手机上没有 turbo 的速度（只在电脑显卡上量过），装了也不会被选。
        assertFalse(SpeechPlanner.plan(policy, SpeechScenario.FILE, "ja", DeviceTier.PHONE, setOf("sensevoice", "whisper-turbo"))!!.uses("whisper-turbo"))
    }
}
