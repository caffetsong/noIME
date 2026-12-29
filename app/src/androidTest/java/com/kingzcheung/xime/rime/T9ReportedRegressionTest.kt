package com.kingzcheung.xime.rime

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Replays the supplied evidence in an isolated user directory, with real Rime. */
class T9ReportedRegressionTest {
    @Test fun reportedRankingsAndEditing() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val engine = RimeEngine.getInstance()
        val (user, shared) = RimeConfigHelper.initializeRimeDataAsync(context)
        engine.initialize(user, shared)
        assertTrue(RimeConfigHelper.ensureDeployment(context))
        val previousSchema = engine.getCurrentSchema()
        engine.destroy()
        val fixture = File(context.filesDir, "ime-lab/t9-reported-${System.currentTimeMillis()}").apply { mkdirs() }
        val results = File(context.filesDir, "ime-lab/t9-reported-results.jsonl")
        results.writeText("")
        val manifest = context.assets.open("rime-bundled-manifest.tsv").bufferedReader().use { it.readText() }
        manifest.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val fields = line.split('\t')
            File(fixture, fields[3]).apply {
                parentFile?.mkdirs()
                if (fields[3].endsWith(".gram")) {
                    // Copy only immutable bytes, not a resource fallback root:
                    // a fallback root can silently supply an existing user DB.
                    // Buffered copy also works across scoped-storage mounts.
                    File(user, fields[3]).inputStream().use { i -> outputStream().use { i.copyTo(it) } }
                } else {
                    context.assets.open(fields[2]).use { i -> outputStream().use { i.copyTo(it) } }
                }
            }
        }
        for (name in listOf("default.yaml", "symbols.yaml", "punctuation.yaml")) {
            try { context.assets.open("rime/$name").use { i -> File(fixture, name).outputStream().use { i.copyTo(it) } } }
            catch (_: java.io.FileNotFoundException) { }
        }
        // The shipped sentence model (rime/t9_ngram.lm and the pause rerank beside it) ranks these cases in the app;
        // the fixture used to take only the manifest's files, so the cases ran without it (12-14 emulator).
        File(user).listFiles()?.filter { it.isFile && (it.name.startsWith("t9_ngram") || it.name.startsWith("t9_rerank")) }
            ?.forEach { source -> File(fixture, source.name).outputStream().use { o -> source.inputStream().use { it.copyTo(o) } } }
        assertTrue("整句模型不在 ${'$'}user：测试包要像正式包一样带 t9_ngram.lm", File(fixture, "t9_ngram.lm").isFile)
        File(fixture, "default.custom.yaml").writeText("patch:\n  schema_list:\n    - schema: t9_pinyin\n    - schema: rime_ice\n")
        val baseline = InstrumentationRegistry.getArguments().getString("t9_baseline") == "true"
        val learned = InstrumentationRegistry.getArguments().getString("t9_learned") == "true"
        val measureOnly = InstrumentationRegistry.getArguments().getString("t9_measure_only") == "true"
        File(fixture, "t9_pinyin.custom.yaml").writeText("patch:\n  translator/enable_user_dict: $learned\n" +
            (if (baseline) "  t9/joint_decoder: false\n  translator/max_homophones: 1\n  grammar/language: ''\n" else "") +
            InstrumentationRegistry.getArguments().getString("t9_overrides", ""))
        val compiled = File(fixture, "build").apply { mkdirs() }
        for (dictionary in listOf("rime_ice", "melt_eng", "radical_pinyin", "cyime_t9_english")) {
            for (suffix in listOf("table.bin", "reverse.bin")) {
                val source = File(user, "build/$dictionary.$suffix")
                if (source.isFile) source.copyTo(File(compiled, source.name))
            }
        }
        val evidenceFile = InstrumentationRegistry.getArguments().getString("t9_fixture", "t9_reported_cases.json")!!
        val evidence = JSONObject(instrumentation.context.assets.open("ime_lab/$evidenceFile")
            .bufferedReader().use { it.readText() })
        val cases = evidence.getJSONArray("constructed_and_historical_replays")
        val violations = mutableListOf<String>()
        val lockCount = InstrumentationRegistry.getArguments().getString("t9_lock_count", "0")!!.toInt()
        var lockedReadings = emptyList<String>()
        fun snapshot(): Array<Array<String>> {
            engine.awaitT9Refinement()
            return engine.inspectCandidates(100)
        }
        fun input(keys: String) {
            engine.clearQueuedT9Composition()
            keys.forEach { engine.processQueuedT9Key(it.code) }
            lockedReadings.forEach { reading ->
                assertTrue("manual pinyin selection: $reading", engine.selectQueuedT9Pinyin(reading, reading.length)?.processed == true)
            }
            if (lockedReadings.isNotEmpty()) {
                val suffix = keys.drop(lockedReadings.sumOf { it.length })
                assertTrue("locking pinyin must retain the unselected suffix: $suffix / ${engine.getInput()}",
                    engine.getInput().endsWith(suffix))
            }
        }
        try {
            engine.initialize(fixture.path, fixture.path)
            assertTrue(engine.deploy())
            assertTrue(engine.ensureSession())
            assertTrue(engine.switchSchema("t9_pinyin"))
            engine.setOption("ascii_mode", false)
            if (InstrumentationRegistry.getArguments().getString("t9_equivalence") == "true") {
                val streams = listOf("7".repeat(63),
                    "746928374625938472635927483629".repeat(3).take(63),
                    "9642633464942649869464748723294".repeat(3).take(63),
                    "964'263'346'494'264'986'".repeat(3).take(63))
                val expected = mutableListOf<List<List<String>>>()
                var checked = 0
                for (cache in listOf(false, true)) {
                    engine.destroy()
                    File(fixture, "t9_pinyin.custom.yaml").writeText("patch:\n  translator/enable_user_dict: false\n  t9/decoded_cache: $cache\n")
                    engine.initialize(fixture.path, fixture.path)
                    assertTrue(engine.deploy())
                    assertTrue(engine.switchSchema("t9_pinyin"))
                    engine.setOption("ascii_mode", false)
                    var index = 0
                    for (keys in streams) {
                        engine.clearQueuedT9Composition()
                        keys.forEach { digit ->
                            engine.processQueuedT9KeyAndGetResult(digit.code)
                            val actual = engine.inspectCandidates(20).map { it.toList() }
                            if (!cache) expected += actual
                            else {
                                assertEquals("incremental query must equal a full decode at prefix $index", expected[index], actual)
                                checked++
                            }
                            index++
                        }
                    }
                }
                File(context.filesDir, "ime-lab/t9-equivalence.json").writeText(JSONObject()
                    .put("comparedPrefixes", checked).put("candidatesPerPrefix", 20).put("allFieldsEqual", true).toString())
                return@runBlocking
            }
            if (learned) repeat(5) {
                assertTrue(engine.t9Memorize("图书馆", "tu shu guan"))
                assertTrue(engine.t9Memorize("觉得", "jue de"))
            }
            for (i in 0 until cases.length()) {
                val case = cases.getJSONObject(i)
                val id = case.getString("id")
                val selectedCases = InstrumentationRegistry.getArguments().getString("t9_cases", "")
                if (selectedCases.isNotEmpty() && id !in selectedCases.split(',')) continue
                val keys = case.optString("full_digit_keys", case.optString("raw_keys"))
                val readings = case.optString("pinyin").split(' ').filter { it.isNotEmpty() }
                if (lockCount > 0 && (readings.isEmpty() || readings.sumOf { it.length } != keys.length)) continue
                lockedReadings = readings.take(lockCount)
                val targets = if (case.has("target_any")) case.getJSONArray("target_any") else JSONArray().put(case.getString("target"))
                val variants = linkedMapOf((if (lockCount > 0) "locked_$lockCount" else "digits") to keys)
                if (lockCount == 0 && case.has("with_explicit_separator_key_1")) variants["separated"] = case.getString("with_explicit_separator_key_1")
                for ((variant, replay) in variants) {
                    val started = SystemClock.elapsedRealtimeNanos()
                    input(replay)
                    val rows = snapshot()
                    val texts = rows.map { it[0] }
                    val rank = texts.indexOfFirst { text -> (0 until targets.length()).any { targets.getString(it) == text } } + 1
                    val record = JSONObject().put("id", id).put("variant", variant).put("keys", replay)
                        .put("engine_input", engine.getInput()).put("target_rank", rank).put("baseline", baseline)
                        .put("learned_fixture", learned).put("ranking_enforced", !measureOnly && !baseline)
                        .put("scoring_status", engine.t9ScoringStatus())
                        .put("latency_ms", (SystemClock.elapsedRealtimeNanos() - started) / 1e6)
                        .put("candidates", JSONArray(rows.map { JSONArray(it.toList()) }))
                    results.appendText(record.toString() + "\n")
                    if (rank == 0) violations += "$id/$variant missing ${targets}"
                    if (!case.isNull("target_rank_requirement") && case.has("target_rank_requirement") && rank != case.getInt("target_rank_requirement"))
                        violations += "$id/$variant rank=$rank expected=${case.getInt("target_rank_requirement")} top=${texts.take(5)}"
                    val lower = case.optJSONArray("pairwise_lower_priority_in_this_fixture") ?: JSONArray()
                    for (j in 0 until lower.length()) {
                        val other = texts.indexOf(lower.getString(j)) + 1
                        if (other > 0 && (rank == 0 || rank >= other)) violations += "$id/$variant loses to ${lower.getString(j)}"
                    }
                    if (lockedReadings.isNotEmpty()) {
                        // Full-syllable left selection uses the existing segment-undo
                        // contract: backspace unlocks the last syllable before deleting
                        // digits. Replay that selection, rather than appending a digit.
                        val beforeInput = engine.getInput()
                        engine.processQueuedT9Key(0xff08)
                        val releasedSuffix = replay.drop(lockedReadings.dropLast(1).sumOf { it.length })
                        assertTrue("undo pinyin preserves digits: $id", engine.getInput().endsWith(releasedSuffix))
                        val reading = lockedReadings.last()
                        assertTrue(engine.selectQueuedT9Pinyin(reading, reading.length)?.processed == true)
                        assertEquals(beforeInput, engine.getInput())
                        if (texts != snapshot().map { it[0] }) violations += "$id/$variant reselected pinyin changed order"
                    } else if (replay.isNotEmpty()) {
                        engine.processQueuedT9Key(0xff08)
                        engine.processQueuedT9Key(replay.last().code)
                        if (texts != snapshot().map { it[0] }) violations += "$id/$variant backspace replay changed order"
                    }
                    input(replay)
                    if (texts != snapshot().map { it[0] }) violations += "$id/$variant fresh composition changed order"
                    assertEquals("native/global list identity: $id", texts, engine.getAllCandidates(100).map { it.text })
                }
            }
            lockedReadings = emptyList()
            // Check before engine destruction resets the scorer lifecycle.
            if (!baseline && InstrumentationRegistry.getArguments().getString("t9_cases", "").isEmpty())
                // The nine-key grammar model (.gram) is retired (CandidateModelCatalog: 已停用) and no edition ships it; the
                // sentence model is checked above, where the fixture is made.
                assertFalse(engine.t9ScoringStatus(), engine.t9ScoringStatus().contains("sentence=unavailable"))
            // Long-press delete forgets learning only: a dictionary word without a learning
            // record stays in place (result 2), and a stale revision is rejected (result 0).
            input("6364986743663")
            run {
                val before = snapshot().map { it[0] }
                assertTrue(before.size > 4)
                val revision = engine.readQueuedComposition()!!.engineRevision
                for (global in listOf(false, true)) {
                    assertEquals("another candidate occupies this position", 0,
                        engine.forgetCandidateAtRevision(0, revision, before[1], global))
                    assertTrue(engine.isCandidateRevisionCurrent(revision))
                    assertEquals(before, snapshot().map { it[0] })
                }
                assertEquals("no learning record to forget", 2, engine.forgetCandidateAtRevision(0, revision, before.first(), global = true))
                assertEquals("stale revision rejected", 0, engine.forgetCandidateAtRevision(0, revision, before.first(), global = true))
                val after = snapshot().map { it[0] }
                assertTrue("unlearned word is not hidden", before.first() in after)
                assertEquals(after, engine.getAllCandidates(100).map { it.text })
            }
            engine.destroy()
            engine.initialize(fixture.path, fixture.path)
            assertTrue(engine.ensureSession())
            assertTrue(engine.switchSchema("t9_pinyin"))
            engine.setOption("ascii_mode", false)
            input("6364986743663")

            // Real native selection, both APIs, after a reorder.
            val selectedTexts = snapshot().take(5).map { it[0] }
            selectedTexts.forEach { text ->
                input("6364986743663")
                val row = snapshot().first { it[0] == text }
                assertTrue(engine.selectCandidateByGlobalIndex(row[4].toInt()))
                assertEquals("global selection commits displayed text", text, engine.commit())
                input("6364986743663")
                val firstPage = engine.getCandidates().toList()
                val index = firstPage.indexOf(text)
                if (index >= 0) {
                    assertTrue(engine.selectCandidate(index))
                    assertEquals("page selection commits displayed text", text, engine.commit())
                }
            }
            if (learned && !baseline) {
                // Cache a query BEFORE changing a shared user dictionary through
                // the processor's separate UserDictionary instance. Both learning
                // and forgetting (which does not advance tick) must match a new
                // translator, including native scores, codes and component spans.
                fun coldSnapshot(): List<List<String>> {
                    engine.clearQueuedT9Composition()
                    assertTrue(engine.switchSchema("rime_ice"))
                    assertTrue(engine.switchSchema("t9_pinyin"))
                    engine.setOption("ascii_mode", false)
                    input("5833")
                    return snapshot().map { it.toList() }
                }
                input("5833")
                val beforeLearning = snapshot().map { it.toList() }
                repeat(5) { assertTrue(engine.t9Memorize("觉得", "jue de")) }
                input("5833")
                val afterLearning = snapshot().map { it.toList() }
                assertNotEquals("learning must invalidate previously cached scores", beforeLearning, afterLearning)
                assertEquals("warm learned result equals cold translator", afterLearning, coldSnapshot())
                assertTrue(engine.t9Forget("觉得", "jue de"))
                input("5833")
                val afterForgetting = snapshot().map { it.toList() }
                assertNotEquals("forget must invalidate even without tick increment", afterLearning, afterForgetting)
                assertEquals("warm forgotten result equals cold translator", afterForgetting, coldSnapshot())

                // Only the isolated fixture is writable. Reopen it to exercise persisted
                // learning, then check the actual rows rather than assuming rank == count.
                fun learnedRows(stage: String): Map<String, String> {
                    val file = File(fixture, "$stage.userdb.txt")
                    assertTrue(engine.exportUserDict(file.path))
                    return file.readLines().filter { !it.startsWith("#") && it.count { ch -> ch == '\t' } == 2 }
                        .associate { it.substringBeforeLast('\t') to it.substringAfterLast('\t') }
                }
                // Keep the existing model and real left-context API. No user
                // entry is needed for a model to prefer the wrong character.
                fun contextualFirst(left: String?, digits: String): String {
                    engine.clearQueuedT9Composition()
                    for (key in digits) {
                        val start = SystemClock.uptimeMillis()
                        assertTrue(engine.processQueuedT9KeyAndGetResult(key.code, left)?.state?.processed == true)
                        SystemClock.sleep((50L - (SystemClock.uptimeMillis() - start)).coerceAtLeast(0L))
                    }
                    return snapshot().first().first()
                }
                val withWordModel = File(fixture, "t9_ngram.lm").isFile
                if (withWordModel) {
                    assertEquals("封", contextualFirst("解", "3364"))
                    assertNotEquals("葑", contextualFirst("了解", "3364"))
                    assertEquals("磺", contextualFirst("硫", "48264"))
                    assertNotEquals("葑", contextualFirst(null, "3364"))
                }
                assertTrue(engine.t9Memorize("葑", "feng"))
                repeat(3) { assertTrue(engine.t9Memorize("指导", "zhi dao")) }
                val saved = learnedRows("saved")
                assertTrue(saved.containsKey("feng \t葑"))
                assertTrue(saved.containsKey("zhi dao \t指导"))
                engine.destroy()
                engine.initialize(fixture.path, fixture.path)
                assertTrue(engine.ensureSession())
                assertTrue(engine.switchSchema("t9_pinyin"))
                engine.setOption("ascii_mode", false)
                input("3364")
                val rows = snapshot().map { it.first() }
                assertEquals(saved, learnedRows("reopened"))
                val position = rows.indexOf("葑")
                assertTrue("one-off pick remains available", position > 0)
                val rev = engine.readQueuedComposition()!!.engineRevision
                assertEquals(1, engine.forgetCandidateAtRevision(position, rev, "葑", global = true))
                assertEquals(saved - "feng \t葑", learnedRows("forgotten"))
                if (withWordModel) {
                    assertEquals("封", contextualFirst("解", "3364"))
                    // 在截图相同的前文下确认重复选择能学到首位，原地忘记立刻恢复，重开后不反弹。
                    repeat(2) { assertTrue(engine.t9Memorize("葑", "feng")) }
                    assertEquals("葑", contextualFirst("解", "3364"))
                    val learnedRev = engine.readQueuedComposition()!!.engineRevision
                    assertEquals(1, engine.forgetCandidateAtRevision(0, learnedRev, "葑", global = false))
                    assertEquals("封", snapshot().first().first())
                    val remaining = learnedRows("forgotten-inline")
                    assertEquals(saved - "feng \t葑", remaining)
                    engine.destroy()
                    engine.initialize(fixture.path, fixture.path)
                    assertTrue(engine.ensureSession())
                    assertTrue(engine.switchSchema("t9_pinyin"))
                    engine.setOption("ascii_mode", false)
                    assertEquals("封", contextualFirst("解", "3364"))
                    assertEquals(remaining, learnedRows("restarted"))

                    // The same isolated dictionary also backs full pinyin. Check the immediate
                    // native menu before any pause refinement, including a cancelled composition.
                    engine.clearQueuedT9Composition()
                    assertTrue(engine.switchSchema("rime_ice"))
                    engine.setOption("ascii_mode", false)
                    fun letterFirst(left: String?, keys: String): String {
                        engine.clearQueuedComposition()
                        var first = ""
                        keys.forEachIndexed { index, key ->
                            val start = SystemClock.uptimeMillis()
                            val result = if (index == 0)
                                engine.processQueuedLetterKeyAndGetResult(key.code, 0, left)
                            else engine.processQueuedKeyAndGetResult(key.code, 0)
                            assertTrue(result.processed)
                            first = result.candidates.firstOrNull()?.text.orEmpty()
                            SystemClock.sleep((50L - (SystemClock.uptimeMillis() - start)).coerceAtLeast(0L))
                        }
                        return first
                    }
                    val neutral = letterFirst(null, "feng")
                    assertEquals("封", letterFirst("解", "feng"))
                    assertNotEquals("封", letterFirst("了解", "feng"))
                    assertEquals(neutral, letterFirst("解。", "feng"))
                    assertEquals(neutral, letterFirst(null, "feng"))
                    assertEquals("磺", letterFirst("硫", "huang"))
                    assertEquals("嗦", letterFirst("啰", "suo"))
                    assertEquals("花费", letterFirst("这次旅行的总", "huafei"))
                    assertEquals("话费", letterFirst("我刚给手机充了", "huafei"))
                    assertTrue(engine.selectCandidateByGlobalIndex(0))
                    assertEquals("话费", engine.commit())
                }
            }
            android.util.Log.i("T9ReportedRegression", violations.joinToString("\n"))
            if (!baseline && !measureOnly) assertTrue(violations.joinToString("\n"), violations.isEmpty())
        } finally {
            android.util.Log.i("T9ReportedRegression", "RESULT_FILE=${results.path}")
            engine.destroy()
            engine.initialize(user, shared)
            engine.ensureSession()
            if (previousSchema.isNotEmpty()) engine.switchSchema(previousSchema)
            // Evidence is outside this private fixture; release large copied
            // dictionaries after the native engine has closed its mappings.
            assertTrue("remove isolated replay fixture", fixture.deleteRecursively())
        }
    }
}
