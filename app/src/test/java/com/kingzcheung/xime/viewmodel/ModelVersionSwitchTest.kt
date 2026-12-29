package com.kingzcheung.xime.viewmodel

import com.kingzcheung.xime.model.CandidateModelCatalog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #1214、#1229：装着整句模型的一版时，能换成另一版；装上增强版后不再提示「更新」回默认版。 */
class ModelVersionSwitchTest {
    private val ngram = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.NGRAM }
    private fun installed(version: String?) =
        ModelItemState(ngram, isDownloaded = version != null, installedVersion = version)

    @Test fun otherDownloadableVersionsCanBeSwitchedTo() {
        val r5 = installed("v10d-dr5pro")
        assertTrue(r5.canSwitchTo("v10d-r6pro"))
        assertFalse(r5.canSwitchTo("v10d-dr5pro"))
        assertTrue(installed("v10d-r6pro").canSwitchTo("v10d-dr5pro"))
        // 已退役的旧版不再提供；没装时走普通的「下载」。
        assertFalse(r5.canSwitchTo("v3-ls-tri-c3"))
        assertFalse(installed(null).canSwitchTo("v10d-r6pro"))
    }

    @Test fun enhancedVersionIsNotOfferedTheDefaultAsAnUpdate() {
        assertFalse(installed("v10d-r6pro").hasUpdate)
        assertFalse(installed("v10d-dr5pro").hasUpdate)
        assertTrue(installed("v3-ls-tri-jue1105-c3").hasUpdate)
    }
}
