package com.kingzcheung.xime.rime

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.settings.SettingsPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 12-26 复查：在文件浏览器里删了 rime/ 里的文件（[RimeConfigHelper.requireFullStart]），正在跑的部署（开始得更早）
 * 记下结果时不能把「下次完整核对」的记号盖掉，否则删掉的文件还留在编好的词库里，冷启快路照样走。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FullStartMarkTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun hashAt() = SettingsPreferences.getPrefsPublic(app).getLong("rime_deployment_hash_at", 0L)

    @Test fun aDeployThatBeganBeforeTheDeletionKeepsTheMark() {
        val began = System.currentTimeMillis() - 5_000L
        RimeConfigHelper.requireFullStart(app)
        RimeConfigHelper.storeDeploymentHash(app, "hash", emptyMap(), checkedAt = began)
        assertEquals(1L, hashAt())
    }

    @Test fun aDeployThatBeganAfterTheDeletionClearsIt() {
        RimeConfigHelper.requireFullStart(app)
        Thread.sleep(80L)
        val began = System.currentTimeMillis()
        RimeConfigHelper.storeDeploymentHash(app, "hash", emptyMap(), checkedAt = began)
        assertEquals(began - 50L, hashAt())
        // 之后再存（开始得早也行）照常记时刻：记号已经用掉了。
        RimeConfigHelper.storeDeploymentHash(app, "hash", emptyMap(), checkedAt = began + 1_000L)
        assertNotEquals(1L, hashAt())
    }
}
