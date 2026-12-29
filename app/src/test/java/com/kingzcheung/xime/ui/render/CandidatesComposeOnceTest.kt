package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardView
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 候选栏从联想换成打字候选（每个词的第一个字母）、从候选换成联想（上屏）时，每个候选只组合一遍。
 * 12-15：选中底色就位时翻的那个标记在组合里读，词首 6 个候选要组合 12 次。
 */
@OptIn(InternalComposeTracingApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w900dp-h1400dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CandidatesComposeOnceTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @After fun stopTracing() = Composer.setTracer(null)

    @Test fun eachCandidateComposesOnceWhenAWordStartsOrCommits() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app); KeyboardThemes.initFromConfig(app); AppFonts.initialize(app)
        val viewModel = spy(KeyboardViewModel(app))
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}, onAssociationSelect = {})
        doReturn(mock<T9InputController>()).whenever(viewModel).bindT9Controller(callbacks)
        val associations = listOf("的", "了", "吗")
        val words = listOf("你", "那", "呢", "年")
        val snapshot = mutableStateOf(CandidateState(associationCandidates = associations, engineRevision = 1))
        rule.setContent {
            KeyboardView(viewModel, KeyboardUiState(currentSchemaId = "rime_ice", isDarkTheme = true), callbacks,
                modifier = Modifier.width(600.dp).height(280.dp), candidateState = snapshot, inputSessionManagedByHost = true)
        }
        rule.waitForIdle()
        var items = 0
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress() = true
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                if ("ui.keyboard.CandidateItem (" in info) items++
            }
            override fun traceEventEnd() = Unit
        })
        fun step(next: CandidateState): Int { items = 0; snapshot.value = next; rule.waitForIdle(); return items }
        fun composing(revision: Long) = CandidateState(candidates = words, candidateComments = words.map { "" }, inputText = "n",
            preeditText = "n", isComposing = true, engineRevision = revision)
        // 键盘刚显示时在后台读的表（笔画筛选等）读完会让候选栏多画一次，落在哪一步看机器快慢（#1190）。同样的几步走三轮，
        // 每步取最少的一次：每个字都多画一遍的毛病三轮都会多，照样不过。
        val rounds = (0 until 3).map { round ->
            val revision = 2L + round * 2
            step(composing(revision)) to
                step(CandidateState(associationCandidates = if (round % 2 == 0) associations.reversed() else associations,
                    engineRevision = revision + 1))
        }
        assertEquals("词首（三轮：$rounds）", words.size, rounds.minOf { it.first })
        assertEquals("上屏（三轮：$rounds）", associations.size, rounds.minOf { it.second })
    }
}
