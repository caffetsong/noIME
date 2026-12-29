package com.kingzcheung.xime.ui.render

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.service.CandidatePressSnapshot
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.updatedTapIndex
import com.kingzcheung.xime.ui.keyboard.CandidateBar
import com.kingzcheung.xime.ui.keyboard.CandidateBarCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidateBarState
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.LocalCandidatePressCapture
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A02 端到端 UI 时序回归：手指在候选栏按下「书后面」（ACTION_DOWN）后、尚未抬起（ACTION_UP）之前，
 * 异步停顿重排将 0 号位换成了「树后面」。抬手瞬间必须仍锁定按下瞬间的快照并重定位到「书后面」，
 * 原词消失时必须取消点击，绝不误上屏「树后面」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w900dp-h1400dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CandidateTapAsyncSwapTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        KeyboardThemes.initFromConfig(context)
        CandidatePressSnapshot.clear()
    }

    @Test fun a02_downUpAcrossAsyncSwapRelocatesToShuHouMian() {
        val atDown = CandidateState(
            candidates = listOf("书后面", "树后面", "数后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian", "shu hou mian"),
            inputText = "shuhoumian",
            engineInput = "7484686426",
            isComposing = true,
            engineRevision = 10L,
        )
        val atUp = atDown.copy(
            candidates = listOf("树后面", "书后面", "数后面"),
            inputText = "shu'houmian",
            engineRevision = 11L,
        )
        var liveState by mutableStateOf(atDown)
        var resolvedTarget: String? = null
        var tappedIndex = -1

        rule.setContent {
            CompositionLocalProvider(
                LocalCandidatePressCapture provides { index, global ->
                    CandidatePressSnapshot.capture(index, global, liveState)
                },
            ) {
                Box(Modifier.width(400.dp).height(44.dp)) {
                    CandidateBar(
                        state = CandidateBarState.ChineseCandidates(
                            candidates = liveState.candidates,
                            inputText = liveState.inputText,
                        ),
                        visuals = CandidateBarVisuals(Color.White, Color.Black, Color.Gray),
                        callbacks = CandidateBarCallbacks(
                            onCandidateSelect = { index ->
                                tappedIndex = index
                                val snapshot = CandidatePressSnapshot.consume(index, global = false, fallback = liveState)
                                val relocated = snapshot.updatedTapIndex(liveState, index, global = false, refinedRevision = 11L)
                                resolvedTarget = relocated?.let { liveState.candidates.getOrNull(it) }
                            },
                        ),
                        showPreeditPreview = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // ACTION_DOWN while slot 0 shows「书后面」
        val slot0 = rule.onNodeWithTag("bar-candidate:0", useUnmergedTree = true)
        slot0.performTouchInput { down(center) }
        // Async pause rerank swaps slot 0 to「树后面」while finger is still held down
        rule.runOnUiThread { liveState = atUp }
        rule.waitForIdle()
        // ACTION_UP on slot 0 (which now displays「树后面」)
        slot0.performTouchInput { up() }
        rule.waitForIdle()

        assertEquals(0, tappedIndex)
        assertNotNull("tap must relocate instead of dropping when「书后面」moved to slot 1", resolvedTarget)
        assertEquals("must commit「书后面」, NEVER「树后面」", "书后面", resolvedTarget)
    }

    @Test fun a02_downUpWhenOriginalVanishesCancelsInsteadOfCommittingReplacement() {
        val atDown = CandidateState(
            candidates = listOf("书后面", "树后面", "数后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian", "shu hou mian"),
            inputText = "shuhoumian",
            engineInput = "7484686426",
            isComposing = true,
            engineRevision = 20L,
        )
        val atUp = atDown.copy(
            candidates = listOf("树后面", "数后面"),
            candidateComments = listOf("shu hou mian", "shu hou mian"),
            engineRevision = 21L,
        )
        var liveState by mutableStateOf(atDown)
        var resolvedTarget: String? = "UNSET"

        rule.setContent {
            CompositionLocalProvider(
                LocalCandidatePressCapture provides { index, global ->
                    CandidatePressSnapshot.capture(index, global, liveState)
                },
            ) {
                Box(Modifier.width(400.dp).height(44.dp)) {
                    CandidateBar(
                        state = CandidateBarState.ChineseCandidates(
                            candidates = liveState.candidates,
                            inputText = liveState.inputText,
                        ),
                        visuals = CandidateBarVisuals(Color.White, Color.Black, Color.Gray),
                        callbacks = CandidateBarCallbacks(
                            onCandidateSelect = { index ->
                                val snapshot = CandidatePressSnapshot.consume(index, global = false, fallback = liveState)
                                val relocated = snapshot.updatedTapIndex(liveState, index, global = false, refinedRevision = 21L)
                                resolvedTarget = relocated?.let { liveState.candidates.getOrNull(it) }
                            },
                        ),
                        showPreeditPreview = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        val slot0 = rule.onNodeWithTag("bar-candidate:0", useUnmergedTree = true)
        slot0.performTouchInput { down(center) }
        rule.runOnUiThread { liveState = atUp }
        rule.waitForIdle()
        slot0.performTouchInput { up() }
        rule.waitForIdle()

        assertNull("when original candidate vanished during tap, MUST cancel and NEVER commit「树后面」", resolvedTarget)
    }
}
