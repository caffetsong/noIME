package com.kingzcheung.xime.rime

import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RimeRecreationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun assertChineseWorks(engine: RimeEngine) {
        assertTrue(engine.ensureSession(10_000L))
        val schemas = engine.getAvailableSchemas().toSet()
        assertTrue("Chinese schemas disappeared: $schemas", schemas.containsAll(listOf("rime_ice", "t9_pinyin")))
        for ((schema, code) in listOf("rime_ice" to "zenme", "t9_pinyin" to "93663")) {
            assertTrue("Cannot select $schema", engine.switchSchema(schema))
            engine.setOption("ascii_mode", false)
            engine.clearQueuedComposition()
            engine.setInput(code)
            assertTrue("No Chinese candidates for $schema/$code: ${engine.getCandidates().toList()}",
                engine.getCandidates().any { it == "怎么" })
        }
        engine.clearQueuedComposition()
    }

    @Test fun preparationRecreatesDestroyedEngineInsteadOfTrustingProcessCache(): Unit = runBlocking {
        assertTrue(RimeConfigHelper.prepareEngine(context))
        val engine = RimeEngine.getInstance()
        assertChineseWorks(engine)
        repeat(3) {
            engine.destroy() // Same native lifecycle as switching away and destroying the IME service.
            assertFalse(RimeEngine.isInitialized())
            assertTrue(RimeConfigHelper.prepareEngine(context))
            assertTrue("Preparation reported success with a destroyed engine (round $it)", RimeEngine.isInitialized())
            assertChineseWorks(engine)
        }
    }

    @Test fun buildFilesAloneCannotReportReadyAfterEngineDestruction(): Unit = runBlocking {
        assertTrue(RimeConfigHelper.prepareEngine(context))
        RimeEngine.getInstance().destroy()
        try {
            assertFalse("A build hash cannot prove a live input engine", RimeConfigHelper.ensureDeployment(context))
            assertFalse(SettingsPreferences.isDeploymentDone(context))
        } finally {
            assertTrue(RimeConfigHelper.prepareEngine(context))
        }
    }

    @Test fun settingsDeploymentRepairsDestroyedEngineAndPublishesRefresh(): Unit = runBlocking {
        assertTrue(RimeConfigHelper.prepareEngine(context))
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val previous = prefs.getLong(RimeConfigHelper.DEPLOYMENT_REVISION, 0L)
        RimeEngine.getInstance().destroy()
        assertTrue(RimeConfigHelper.redeploy(context))
        assertTrue(SettingsPreferences.isDeploymentDone(context))
        assertTrue(prefs.getLong(RimeConfigHelper.DEPLOYMENT_REVISION, 0L) > previous)
        assertChineseWorks(RimeEngine.getInstance())
    }

    /**
     * 装好、部署过、换过几次方案以后，进程被收掉再起来要走快路（不再把词典整个读一遍算哈希），打字照常；改过的开关还在。
     * 以前换方案重写 user.yaml 就被当成「部署输入变了」，快路从来走不上（2026-12-25）。
     */
    @Test fun coldStartTakesTheFastPathAndKeepsSwitches(): Unit = runBlocking {
        assertTrue(RimeConfigHelper.prepareEngine(context))
        val engine = RimeEngine.getInstance()
        val key = "var/option/cold_start_probe"
        val prefs = SettingsPreferences.getPrefsPublic(context)
        // 刚装好那次部署以后补丁还会再写一遍；再完整起一次（哈希核对过、没变），以后才该走快路。
        Thread.sleep(200L)
        engine.destroy()
        val rime = RimePaths.edit(context)
        fun patches() = rime.listFiles().orEmpty().filter { it.name.endsWith(".custom.yaml") }.associate { it.name to (it.lastModified() to it.readText()) }
        val before = patches()
        val began = System.currentTimeMillis()
        assertTrue(RimeConfigHelper.prepareEngine(context))
        val ready = System.currentTimeMillis()
        val prepared = patches()
        val hashAt = prefs.getLong("rime_deployment_hash_at", 0L)
        Thread.sleep(200L)
        assertChineseWorks(engine)
        fun evidence(): String {
            val now = patches()
            val rows = now.keys.sorted().map { name ->
                fun step(from: Pair<Long, String>?, to: Pair<Long, String>?) = if (from?.first == to?.first) "-" else if (from?.second == to?.second) "rewritten" else "changed"
                "$name ${now.getValue(name).first - hashAt}ms prepare=${step(before[name], prepared[name])} typing=${step(prepared[name], now[name])}"
            }
            val log = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "4000")).inputStream.bufferedReader().readLines()
                .filter { "prepareEngine" in it || "Deployment hash" in it || "applySchemaChanges" in it || "Incremental" in it }.takeLast(8)
            return "hashAt=${hashAt - began}ms ready=${ready - began}ms after start\n" + rows.joinToString("\n") + "\n" + log.joinToString("\n") +
                "\n" + now["pinyin_simp.custom.yaml"]?.second.orEmpty().take(600)
        }
        engine.setUserConfigBool(key, true)
        assertTrue("A switch must be on disk while the engine is open",
            java.io.File(RimePaths.user(context), "user.yaml").readText().contains("cold_start_probe: true"))
        assertEquals("Only engine state changed; " + evidence(), "none", RimeConfigHelper.changedSinceHash(context))
        assertEquals("The next cold start has to take the fast path", null, RimeConfigHelper.coldStartBlocker(context))
        suspend fun restart(fast: Boolean): Long {
            engine.destroy()
            val at = prefs.getLong("rime_deployment_hash_at", 0L)
            if (!fast) prefs.edit().putLong("rime_deployment_hash_at", 1L).commit()  // 都算变过：老路
            val began = android.os.SystemClock.elapsedRealtime()
            assertTrue(RimeConfigHelper.prepareEngine(context))
            val took = android.os.SystemClock.elapsedRealtime() - began
            if (!fast) prefs.edit().putLong("rime_deployment_hash_at", at).commit()
            assertChineseWorks(engine)
            assertTrue("The switch is lost after a restart", engine.getUserConfigBool(key))
            return took
        }
        val slow = List(3) { restart(false) }
        val fast = List(3) { restart(true) }
        android.util.Log.w("RimeRecreationTest", "COLD_START slow=$slow fast=$fast ms")
        engine.setUserConfigBool(key, false)
    }
}
