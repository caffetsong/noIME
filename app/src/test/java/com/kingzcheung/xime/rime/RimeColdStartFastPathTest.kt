package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RimeColdStartFastPathTest {
    private fun healthy(
        deploymentDone: Boolean = true,
        storedHashNotEmpty: Boolean = true,
        apkStamp: String = "20261627:1766000000000",
        deployedApkStamp: String = "20261627:1766000000000",
        osFingerprint: String = "samsung/e3qzcx/e3q:16/BP2A/1",
        deployedOsFingerprint: String = "samsung/e3qzcx/e3q:16/BP2A/1",
        defaultCustomMigrated: Boolean = true,
        hasInstallMarker: Boolean = false,
        activeBuildHealthy: Boolean = true,
        hasRequiredArtifacts: Boolean = true,
        compiledCoversEnabled: Boolean = true,
        changedSinceHash: String = "none",
        cellDictPending: Boolean = false,
        candidateModelPending: Boolean = false,
        japaneseDictPending: Boolean = false,
    ): Boolean = RimeConfigHelper.shouldUseColdStartFastPath(
        deploymentDone = deploymentDone,
        storedHashNotEmpty = storedHashNotEmpty,
        apkStamp = apkStamp,
        deployedApkStamp = deployedApkStamp,
        osFingerprint = osFingerprint,
        deployedOsFingerprint = deployedOsFingerprint,
        defaultCustomMigrated = defaultCustomMigrated,
        hasInstallMarker = hasInstallMarker,
        activeBuildHealthy = activeBuildHealthy,
        hasRequiredArtifacts = hasRequiredArtifacts,
        compiledCoversEnabled = compiledCoversEnabled,
        changedSinceHash = changedSinceHash,
        cellDictPending = cellDictPending,
        candidateModelPending = candidateModelPending,
        japaneseDictPending = japaneseDictPending,
    )

    @Test fun allowsFastPathWhenAllInvariantsHold() {
        assertTrue(healthy())
    }

    @Test fun blocksFastPathOnApkOrOsUpdateOrPendingMigration() {
        assertFalse(healthy(apkStamp = "20261628:1766000099999"))
        assertFalse(healthy(apkStamp = ""))
        assertFalse(healthy(deployedApkStamp = ""))
        assertFalse(healthy(osFingerprint = "samsung/e3qzcx/e3q:16/BP2A/2"))
        assertFalse(healthy(deployedOsFingerprint = ""))
        assertFalse(healthy(defaultCustomMigrated = false))
    }

    @Test fun blocksFastPathWhenDeploymentIncompleteOrDirty() {
        assertFalse(healthy(deploymentDone = false))
        assertFalse(healthy(storedHashNotEmpty = false))
        assertFalse(healthy(hasInstallMarker = true))
        assertFalse(healthy(activeBuildHealthy = false))
        assertFalse(healthy(hasRequiredArtifacts = false))
        assertFalse(healthy(compiledCoversEnabled = false))
        assertFalse(healthy(changedSinceHash = "default.custom.yaml"))
        assertFalse(healthy(changedSinceHash = "unknown"))
    }

    @Test fun blocksFastPathWhenDictionariesOrModelsArePendingInstall() {
        assertFalse(healthy(cellDictPending = true))
        assertFalse(healthy(candidateModelPending = true))
        assertFalse(healthy(japaneseDictPending = true))
    }

    /** 引擎每次选方案都重写 user.yaml；只有它变了时照样走快路，别的 yaml 变了照旧要重新检查。 */
    @Test
    fun engineStateFileIsNotADeploymentInput() {
        val rime = java.nio.file.Files.createTempDirectory("rime").toFile()
        try {
            val since = 1_700_000_000_000L
            fun write(name: String, at: Long) = java.io.File(rime, name).apply { parentFile!!.mkdirs(); writeText("a: 1"); setLastModified(at) }
            write("default.custom.yaml", since - 60_000)
            write("user.yaml", since + 60_000)
            write("build/default.yaml", since + 60_000)
            assertEquals("none", RimeConfigHelper.changedSince(rime, since))
            write("cn_dicts/user.yaml", since + 60_000)
            assertEquals("cn_dicts/user.yaml", RimeConfigHelper.changedSince(rime, since))
            write("default.custom.yaml", since + 60_000)
            assertEquals("cn_dicts/user.yaml,default.custom.yaml", RimeConfigHelper.changedSince(rime, since))
            assertEquals("unknown", RimeConfigHelper.changedSince(rime, 0L))
            assertEquals("手机日期往回调过", "unknown", RimeConfigHelper.changedSince(rime, System.currentTimeMillis() + 86_400_000L))
            write("custom_phrase.txt", since + 200_000)
            write("custom_phrase_t9.txt", since + 200_000)
            assertEquals("换算出来的那几份不算，原稿算", "custom_phrase.txt", RimeConfigHelper.changedSince(rime, since + 100_000))
        } finally { rime.deleteRecursively() }
    }
}
