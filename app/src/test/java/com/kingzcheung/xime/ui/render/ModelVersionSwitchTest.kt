package com.kingzcheung.xime.ui.render

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.model.CandidateModelCatalog
import com.kingzcheung.xime.model.ModelAutoUpdater
import com.kingzcheung.xime.model.ModelDownloadState
import com.kingzcheung.xime.ui.settings.ModelTrailingButton
import com.kingzcheung.xime.ui.settings.ModelVersionDownloadButton
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.ModelItemState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w360dp-h680dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModelVersionSwitchTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val ngramModel = CandidateModelCatalog.models.first { it.id == CandidateModelCatalog.NGRAM }
    private val latest = ngramModel.downloadableVersions.first { it.version == "v11b-190m-r7pro" }
    private val r5 = ngramModel.downloadableVersions.first { it.version == "v10d-dr5pro" }
    private val r6 = ngramModel.downloadableVersions.first { it.version == "v10d-r6pro" }

    @After fun cleanUp() {
        app.getSharedPreferences("model_auto_update", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun marketCardShowsSwitchWhenSelectingR6WithR5Installed() {
        var clicked = false
        val item = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = r5.version,
        )
        rule.setContent {
            XimeTheme {
                ModelTrailingButton(
                    item = item,
                    selectedVersion = r6.version,
                    onDownload = { clicked = true },
                )
            }
        }
        rule.onNodeWithText("切换").assertIsDisplayed().performClick()
        assertTrue(clicked)
        rule.onNodeWithText(r5.version).assertIsDisplayed()
    }

    @Test fun marketCardShowsInstalledWhenSelectedVersionMatchesInstalled() {
        val r5Item = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = r5.version,
        )
        rule.setContent {
            XimeTheme {
                ModelTrailingButton(
                    item = r5Item,
                    selectedVersion = r5.version,
                    onDownload = {},
                )
            }
        }
        rule.onNodeWithText("已安装").assertIsDisplayed()
    }

    @Test fun marketCardShowsInstalledForPinnedR6WhenR6Selected() {
        val r6Item = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = r6.version,
            isPinned = true,
        )
        rule.setContent {
            XimeTheme {
                ModelTrailingButton(
                    item = r6Item,
                    selectedVersion = r6.version,
                    onDownload = {},
                )
            }
        }
        rule.onNodeWithText("已安装").assertIsDisplayed()
    }

    @Test fun marketCardShowsUpdateForPinnedLegacyWhenDefaultSelected() {
        val legacy = ngramModel.versions.first { it.version == "v3-ls-tri-jue1105-c3" }
        val legacyItem = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = legacy.version,
            isPinned = true,
        )
        var clicked = false
        rule.setContent {
            XimeTheme {
                ModelTrailingButton(
                    item = legacyItem,
                    selectedVersion = latest.version,
                    onDownload = { clicked = true },
                )
            }
        }
        rule.onNodeWithText("更新").assertIsDisplayed().performClick()
        assertTrue(clicked)
    }

    @Test fun marketCardShowsUpdateForUnpinnedOlderVersion() {
        val legacy = ngramModel.versions.first { it.version == "v3-ls-tri-jue1105-c3" }
        val legacyItem = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = legacy.version,
            isPinned = false,
        )
        var clicked = false
        rule.setContent {
            XimeTheme {
                ModelTrailingButton(
                    item = legacyItem,
                    selectedVersion = legacy.version,
                    onDownload = { clicked = true },
                )
            }
        }
        rule.onNodeWithText("更新").assertIsDisplayed().performClick()
        assertTrue(clicked)
    }

    @Test fun detailButtonShowsInstalledForR6AndSwitchForR5() {
        var switchedToR5 = false
        val item = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = r6.version,
            downloadState = ModelDownloadState.Idle,
        )
        rule.setContent {
            XimeTheme {
                androidx.compose.foundation.layout.Column {
                    ModelVersionDownloadButton(item = item, version = r5, onDownload = { switchedToR5 = true })
                    ModelVersionDownloadButton(item = item, version = r6, onDownload = {})
                }
            }
        }
        rule.onNodeWithText("已安装").assertIsDisplayed()
        rule.onNodeWithText("切换").assertIsDisplayed().performClick()
        assertTrue(switchedToR5)
    }

    @Test fun detailButtonShowsInstalledForR5AndSwitchForR6() {
        var switchedToR6 = false
        val item = ModelItemState(
            model = ngramModel,
            isDownloaded = true,
            installedVersion = r5.version,
            downloadState = ModelDownloadState.Idle,
        )
        rule.setContent {
            XimeTheme {
                androidx.compose.foundation.layout.Column {
                    ModelVersionDownloadButton(item = item, version = r5, onDownload = {})
                    ModelVersionDownloadButton(item = item, version = r6, onDownload = { switchedToR6 = true })
                }
            }
        }
        rule.onNodeWithText("已安装").assertIsDisplayed()
        rule.onNodeWithText("切换").assertIsDisplayed().performClick()
        assertTrue(switchedToR6)
    }

    @Test fun detailButtonShowsDownloadWhenNotInstalled() {
        val item = ModelItemState(
            model = ngramModel,
            isDownloaded = false,
            installedVersion = null,
            downloadState = ModelDownloadState.Idle,
        )
        rule.setContent {
            XimeTheme {
                ModelVersionDownloadButton(item = item, version = r6, onDownload = {})
            }
        }
        rule.onNodeWithText("下载").assertIsDisplayed()
    }

    @Test fun installingR5PinsVersionSoAutoUpdaterDoesNotRevertToR6() {
        ModelAutoUpdater.onUserInstalled(app, ngramModel, r5)
        val pinned = ModelAutoUpdater.pinnedVersion(app, ngramModel.id)
        assertEquals(r5.version, pinned)
        assertNull(ModelAutoUpdater.pendingUpdate(ngramModel, r5, pinned))

        ModelAutoUpdater.onUserInstalled(app, ngramModel, r6)
        assertEquals(r6.version, ModelAutoUpdater.pinnedVersion(app, ngramModel.id))

        ModelAutoUpdater.onUserInstalled(app, ngramModel, latest)
        assertNull(ModelAutoUpdater.pinnedVersion(app, ngramModel.id))
    }
}
