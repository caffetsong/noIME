package com.kingzcheung.xime.speech

import org.json.JSONObject

/** 用户只选场景（speech-arch-1214）；模型和处理阶段由 [SpeechPlanner] 按调度表定。 */
internal enum class SpeechScenario(val id: String) {
    DICTATION("dictation"), CONTINUOUS("continuous"), CAPTION("caption"), MEETING("meeting"), FILE("file"), TRANSLATE("translate")
}

internal enum class DeviceTier(val id: String) { PHONE("phone"), PC("pc") }

/**
 * 调度表 assets/speech/speech-policy.json（两端共用）：每个模型在每种语言上的实测错字率和速度先验、每种语言里每对模型
 * 逐处融合是否更好、各场景能等多久。数据换了方案跟着变，不改代码；语言也只是数据（日语千问比 SenseVoice 差，是表里
 * 日语那一栏的数，不是代码里的规则）。
 */
internal class SpeechPolicy(val models: Map<String, Model>, val pairs: Map<String, Map<String, Pair>>,
    val draftOrder: Map<String, List<String>>, val scenarios: Map<String, Scenario>,
    /** 每一栏的错字率拿什么当参照（人工文稿，还是别的模型的机器稿），设置里的小字照写。 */
    val reference: Map<String, String> = emptyMap()) {
    class Model(val id: String, val streaming: Boolean, val cer: Map<String, Double>, val rtf: Map<String, Double>) {
        fun supports(language: String) = language in cer
    }
    /** [how]：fusion = 逐处融合；gate = 按窗口把关（电脑上日语会议的 Whisper turbo，安卓没有这条路）。 */
    class Pair(val fuse: Boolean, val cer: Double, val secondAlone: Double, val how: String = "fusion", val minSimilarity: Double = 0.0)
    /** [long]：长录音（会议、录音转写），先查「语言-long」那一栏。[windowSec]：第二遍把相邻段合到多长再听。 */
    class Scenario(val budgetSec: Double, val segmentSec: Double, val background: Boolean, val long: Boolean = false,
        val windowSec: Map<String, Double> = emptyMap())

    fun pair(language: String, first: String, second: String): Pair? = pairs[language]?.get("$first>$second")

    companion object {
        const val ASSET = "speech/speech-policy.json"

        fun parse(json: String): SpeechPolicy {
            val o = JSONObject(json)
            val ms = o.getJSONObject("models")
            val models = ms.keys().asSequence().associateWith { id ->
                val m = ms.getJSONObject(id); val r = m.getJSONObject("rtf"); val c = m.getJSONObject("cer")
                Model(id, m.getString("kind") == "streaming", c.keys().asSequence().associateWith { c.getDouble(it) },
                    r.keys().asSequence().associateWith { r.getDouble(it) })
            }
            val ps = o.getJSONObject("pairs")
            val pairs = ps.keys().asSequence().associateWith { lang ->
                val l = ps.getJSONObject(lang)
                l.keys().asSequence().associateWith { k ->
                    l.getJSONObject(k).let { Pair(it.getBoolean("fuse"), it.getDouble("cer"), it.getDouble("secondAlone"),
                        it.optString("how", "fusion"), it.optDouble("minSimilarity", 0.0)) }
                }
            }
            val os = o.getJSONObject("draftOrder")
            val order = os.keys().asSequence().associateWith { lang -> os.getJSONArray(lang).let { a -> List(a.length()) { a.getString(it) } } }
            val ss = o.getJSONObject("scenarios")
            val scenarios = ss.keys().asSequence().associateWith { k ->
                ss.getJSONObject(k).let { s ->
                    val w = s.optJSONObject("windowSec")
                    Scenario(s.getDouble("budgetSec"), s.getDouble("segmentSec"), s.getBoolean("background"), s.optBoolean("long", false),
                        w?.keys()?.asSequence()?.associateWith { w.getDouble(it) } ?: emptyMap())
                }
            }
            val rs = o.optJSONObject("reference")
            val reference = rs?.keys()?.asSequence()?.associateWith { rs.getString(it) } ?: emptyMap()
            return SpeechPolicy(models, pairs, order, scenarios, reference)
        }

        @Volatile private var cached: SpeechPolicy? = null
        fun load(context: android.content.Context): SpeechPolicy = cached ?: synchronized(this) {
            cached ?: parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }).also { cached = it }
        }
    }
}

/**
 * 一个场景这次怎么认：[draft] 边说边出字（null = 停顿后才出字），然后依次过 [steps]；每一步 [Step.fuse] = 与上一步的
 * 结果逐处融合（[EvidenceFusion]），否则直接用这一步的结果。[expectedCer] 是调度表里这条组合的实测字错率。
 */
internal data class SpeechPlan(val draft: String?, val steps: List<Step>, val expectedCer: Double) {
    data class Step(val model: String, val fuse: Boolean)
    val finalModel: String? get() = steps.lastOrNull()?.model ?: draft
    fun uses(model: String): Boolean = draft == model || steps.any { it.model == model }
}

internal object SpeechPlanner {
    /** 融合要用 SenseVoice 的每帧概率当声音证据。 */
    const val ACOUSTIC_SCORER = "sensevoice"

    /** 模型目录里的 id → 调度表和判定模型里的名字；调度表不认识的模型返回 null。 */
    fun policyId(catalogId: String?): String? = when (catalogId) {
        SpeechModelCatalog.PARAFORMER -> "paraformer"
        SpeechModelCatalog.ZIPFORMER -> "zipformer"
        SpeechModelCatalog.SENSEVOICE -> "sensevoice"
        SpeechModelCatalog.XASR -> "xasr"
        SpeechModelCatalog.XSTREAM -> "xstream"
        SpeechModelCatalog.QWEN3_ASR_06B -> "qwen3"
        SpeechModelCatalog.ZIPFORMER_JA -> "zipformer-ja-fp32"
        SpeechModelCatalog.ZIPFORMER_JA_INT8 -> "zipformer-ja-int8"
        else -> null
    }

    /**
     * 这一场景查表里哪一栏：长录音（会议、录音转写）有「语言-long」那一栏就查它（ja-long：会议录音上的实测），没有就查短句那一栏。
     * 两把尺子不混着比。与 Windows SpeechPlanner.Column 同一规则。
     */
    fun column(policy: SpeechPolicy, scenario: SpeechScenario, language: String): String {
        val longer = "$language-long"
        return if (policy.scenarios[scenario.id]?.long == true && policy.models.values.any { it.supports(longer) }) longer else language
    }

    /** 调度用哪种语言：认出来的语言优先，否则用设置里的语言；「中英自动」没认出时按中文。 */
    fun spoken(setting: String, detected: String? = null): String =
        if (!detected.isNullOrEmpty()) detected else if (setting == "auto" || setting.isEmpty()) "zh" else setting

    /**
     * 初稿说的是哪种语言：按一段（录音转文字一个约 20 秒的窗口）的文字判断，免得夹着一声 "Yeah." 单独算成英文、
     * 中文里一个「の」算成日语。看不出（空、只有标点）返回 ""。与 Windows SpeechPlanner.LanguageOf 同一算法。
     */
    fun languageOf(drafts: List<String>): String {
        var kana = 0; var hangul = 0; var han = 0; var latinWords = 0; var word = false
        for (c in drafts.joinToString(" ")) {
            val latin = c in 'A'..'Z' || c in 'a'..'z'
            if (latin && !word) latinWords++
            word = latin
            when (c) {
                in '\u3041'..'\u309F', in '\u30A1'..'\u30FA' -> kana++
                in '\uAC00'..'\uD7A3' -> hangul++
                in '\u3400'..'\u9FFF' -> han++
            }
        }
        val all = kana + hangul + han + latinWords
        return when {
            all == 0 -> ""
            kana * 5 >= all && kana >= 2 -> "ja"
            hangul * 2 >= all -> "ko"
            latinWords > han + kana + hangul -> "en"
            else -> "zh"
        }
    }

    /**
     * [installed]：本机已下载完整的模型 id（调度表里的名字）；[rtf]：本机实测每秒音频的计算秒数，没测过返回 null 用先验。
     * 调度表没有这种语言的组合时返回 null，调用方照旧用现有的语言默认模型。
     */
    fun plan(policy: SpeechPolicy, scenario: SpeechScenario, language: String, tier: DeviceTier, installed: Set<String>,
        rtf: (String) -> Double? = { null }): SpeechPlan? {
        val sc = policy.scenarios[scenario.id] ?: return null
        @Suppress("NAME_SHADOWING") val language = column(policy, scenario, language)
        fun usable(id: String) = id in installed && policy.models[id]?.supports(language) == true
        fun speed(id: String) = rtf(id) ?: policy.models.getValue(id).rtf[tier.id] ?: Double.MAX_VALUE
        fun fits(id: String): Boolean {
            // 这类设备上没量过速度的（如 Whisper turbo 只在电脑显卡上量过）不排进去。
            if (rtf(id) == null && policy.models.getValue(id).rtf[tier.id] == null) return false
            val r = speed(id)
            if (sc.background && sc.budgetSec >= 0) return r < 1.0   // 后台改：只要跟得上录音
            return sc.budgetSec < 0 || r * sc.segmentSec <= sc.budgetSec
        }
        val draft = policy.draftOrder[language]?.firstOrNull(::usable)
        val refiners = policy.models.values.filter { !it.streaming && usable(it.id) && fits(it.id) }.map { it.id }
        if (draft == null && refiners.isEmpty()) return null
        val canFuse = usable(ACOUSTIC_SCORER)
        fun cer(id: String) = policy.models.getValue(id).cer.getValue(language)
        /** 前一个结果 [prev] 之后接 [next]：(字错率, 是否融合)；表里没有这一对就直接用 [next]。 */
        fun step(prev: String, next: String): kotlin.Pair<Double, Boolean> {
            val p = policy.pair(language, prev, next) ?: return cer(next) to false
            return if (p.fuse && canFuse) p.cer to true else p.secondAlone to false
        }
        val options = ArrayList<SpeechPlan>()
        if (draft != null) options.add(SpeechPlan(draft, emptyList(), cer(draft)))
        for (r1 in refiners) {
            val (c1, f1) = if (draft != null) step(draft, r1) else cer(r1) to false
            options.add(SpeechPlan(draft, listOf(SpeechPlan.Step(r1, f1)), c1))
            // 两步：第一步直接用 r1 的结果（不与初稿融合），第二步的实测（r1>r2 这一对）才成立。
            for (r2 in refiners) {
                // 同一个模型再听一遍（r2 == r1）只有表里量过这一对（如日语会议合窗再听）才算。
                val p = policy.pair(language, r1, r2) ?: continue
                val (c2, f2) = if (p.fuse && canFuse) p.cer to true else p.secondAlone to false
                options.add(SpeechPlan(draft, listOf(SpeechPlan.Step(r1, false), SpeechPlan.Step(r2, f2)), c2))
            }
        }
        // 字错率最低；相同时步骤少的、再相同时算得快的。
        return options.minWithOrNull(compareBy<SpeechPlan> { Math.round(it.expectedCer * 100) }
            .thenBy { it.steps.size }.thenBy { p -> p.steps.sumOf { speed(it.model) } })
    }

    // ── 手动指定（他 12-14 22:47：「我现在根本不知道哪个场景用哪个模型好，我必须自己试过、测试过才知道结果」）──
    // 每个场景默认「自动」（上面的 plan）；也可以指定一个组合，指定了就照它用。一个组合写成「初稿:第一步,第二步」，
    // 没有初稿时冒号前空着（":sensevoice"）。数字照表算，给他比较用；表里没测过的写「没测过」。与 Windows 同一写法。
    const val AUTO = "auto"

    fun idOf(draft: String?, steps: List<String>): String = (draft ?: "") + ":" + steps.joinToString(",")

    fun parseId(id: String): kotlin.Pair<String?, List<String>> {
        val i = id.indexOf(':')
        val d = if (i < 0) id else id.substring(0, i)
        val rest = if (i < 0) "" else id.substring(i + 1)
        return d.ifEmpty { null } to rest.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** 按表算一个指定组合：每步融不融合（和 [plan] 同一规则）、字错率（表里没有 = NaN）。 */
    fun evaluate(policy: SpeechPolicy, language: String, id: String, canFuse: Boolean): SpeechPlan {
        val (draft, steps) = parseId(id)
        fun cer(m: String) = policy.models[m]?.cer?.get(language) ?: Double.NaN
        var cer = if (draft != null) cer(draft) else Double.NaN
        var prev = draft
        val list = ArrayList<SpeechPlan.Step>()
        for (step in steps) {
            var fuse = false
            val p = prev?.let { policy.pair(language, it, step) }
            if (p != null) { if (p.fuse && canFuse) { cer = p.cer; fuse = true } else cer = p.secondAlone } else cer = cer(step)
            list.add(SpeechPlan.Step(step, fuse)); prev = step
        }
        return SpeechPlan(draft, list, cer)
    }

    /** 每秒语音一共要算多少秒（各步相加）；有一个模型表里没有这档速度 = NaN。 */
    fun speed(policy: SpeechPolicy, plan: SpeechPlan, tier: DeviceTier): Double =
        (listOfNotNull(plan.draft) + plan.steps.map { it.model }).sumOf { policy.models[it]?.rtf?.get(tier.id) ?: Double.NaN }

    /** 小字：表里的实测数。[column]：错字率查的是哪一栏（[column]），后面写这一栏拿什么当参照。 */
    fun numbers(policy: SpeechPolicy, plan: SpeechPlan, tier: DeviceTier, column: String): String {
        val speed = speed(policy, plan, tier)
        return (if (plan.expectedCer.isNaN()) "错字率没测过"
            else "错字率 %.1f%%".format(java.util.Locale.ROOT, plan.expectedCer) + (policy.reference[column]?.let { " · $it" } ?: "")) + " · " +
            (if (speed.isNaN()) "速度没测过" else "每秒语音算 %.2f 秒".format(java.util.Locale.ROOT, speed))
    }

    /**
     * 小字，几种语言并排（设置页不分语言的那几项用）：[canFuse] = 这条路径上有没有逐处融合（安卓录音转文字、字幕的千问
     * 走的是把关器替换，不是融合，传 false），错字率按实际走的路径取：没有融合就是最后一个模型单独的数。
     */
    fun numbersByLanguage(policy: SpeechPolicy, scenario: SpeechScenario, id: String, canFuse: Boolean, tier: DeviceTier,
        languages: List<kotlin.Pair<String, String>> = listOf("zh" to "中文", "en" to "英文", "ja" to "日语")): String {
        val measured = languages.map { (code, name) ->
            val col = column(policy, scenario, code)
            Triple(name, evaluate(policy, col, id, canFuse).expectedCer, policy.reference[col])
        }
        val cers = measured.joinToString(" / ") { (name, c, _) -> name + if (c.isNaN()) " 没测过" else " %.1f%%".format(java.util.Locale.ROOT, c) }
        // 参照：各语言一样就写一次，不一样就分开写（如日语录音转文字参照的是 Whisper 机器稿，不是人工稿）。
        val byReference = measured.filter { !it.second.isNaN() && it.third != null }.groupBy({ it.third!! }, { it.first })
        val references = if (byReference.size == 1) byReference.keys.single()
            else byReference.entries.joinToString("；") { (reference, names) -> names.joinToString("、") + reference }
        val speed = speed(policy, evaluate(policy, languages.first().first, id, canFuse), tier)
        return "错字率 $cers · " + (if (references.isEmpty()) "" else "$references · ") +
            if (speed.isNaN()) "速度没测过" else "每秒语音算 %.2f 秒".format(java.util.Locale.ROOT, speed)
    }

    /** 手动列表里的名字：这里是给要比较模型的人看的，写模型名。 */
    fun label(id: String): String {
        val (draft, steps) = parseId(id)
        fun name(m: String) = when (m) {
            "paraformer" -> "Paraformer"; "zipformer" -> "Zipformer 中文"; "sensevoice" -> "SenseVoice"
            "qwen3" -> "千问 0.6B"; "zipformer-ja-fp32" -> "日语 Zipformer 原版"; "zipformer-ja-int8" -> "日语 Zipformer 轻量"
            "xasr" -> "X-ASR 整句"; "xstream" -> "X-ASR 流式"; "whisper-turbo" -> "Whisper turbo（显卡）"; else -> m
        }
        return (listOfNotNull(draft) + steps).joinToString(" → ", transform = ::name)
    }

    /** 自动（[choice] 为空或 [AUTO]）= [plan]；指定了 = 照指定的组合。 */
    fun choose(policy: SpeechPolicy, scenario: SpeechScenario, language: String, tier: DeviceTier, installed: Set<String>,
        choice: String?, rtf: (String) -> Double? = { null }): SpeechPlan? =
        if (choice.isNullOrEmpty() || choice == AUTO) plan(policy, scenario, language, tier, installed, rtf)
        else evaluate(policy, column(policy, scenario, language), choice, ACOUSTIC_SCORER in installed)
}
