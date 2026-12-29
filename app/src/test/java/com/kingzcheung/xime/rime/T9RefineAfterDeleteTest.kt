package com.kingzcheung.xime.rime

import android.app.Application
import android.os.Looper
import com.kingzcheung.xime.ui.keyboard.KeyPressOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** 九键：多打一个键再退掉，停下来以后照样整理整句（2026-12-26 以前只有打数字才整理，退格以后停多久都不整理）。 */
@RunWith(RobolectricTestRunner::class)
// RimeEngine 一碰就要装载真引擎；交给 Robolectric 改写以后装载这一步什么也不做，才能在电脑上模拟它。
@Config(sdk = [34], application = Application::class, instrumentedPackages = ["com.kingzcheung.xime.rime"])
class T9RefineAfterDeleteTest {
    private var input = ""
    private var panel = "INPUT;;;;;0"
    private var revision = 0L
    private val shown = mutableListOf<RimeComposition>()

    private fun snapshot() = RimeProcessResult(true, "", input, input, emptyArray(), false, false, false,
        t9PanelState = panel, engineRevision = revision)

    private val engine = mock<RimeEngine> {
        on { processQueuedT9KeyAndGetResult(any(), anyOrNull(), anyOrNull()) } doAnswer {
            val code = it.getArgument<Int>(0)
            input = if (code == 0xff08) input.dropLast(1) else input + code.toChar()
            revision++
            RimeEngine.T9KeyResult(snapshot(), composingBefore = true, undoneSegments = 0)
        }
        on { readQueuedResult() } doAnswer { snapshot() }
        on { isCandidateRevisionCurrent(any()) } doAnswer { it.getArgument<Long>(0) == revision }
        on { t9RefinementState() } doAnswer { 0 }
    }
    private val controller = T9InputController(engine, onCompositionRefresh = { composition, _ -> shown += composition },
        inputCommands = InputCommandQueue(CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined))

    @After fun close() = controller.close()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun delete() { controller.onDeleted {}; idle(50) }

    @Test fun sentenceIsRefinedAfterAnExtraKeyIsDeleted() {
        "94664486732".forEach { controller.onDigitPressed(it.toString()); idle(50) }
        delete()
        val afterDelete = revision
        assertEquals("9466448673", input)
        verify(engine, never()).refineOmission(eq(afterDelete), any())
        idle(1_000)
        verify(engine).refineOmission(eq(afterDelete), any())
    }

    @Test fun onlyTheLastOfSeveralDeletesIsRefined() {
        "94664486732453".forEach { controller.onDigitPressed(it.toString()); idle(50) }
        delete(); val first = revision
        delete(); delete()
        idle(1_000)
        verify(engine, never()).refineOmission(eq(first), any())
        verify(engine).refineOmission(eq(revision), any())
    }

    @Test fun deletingTheLastKeyLeavesNothingToRefine() {
        controller.onDigitPressed("9"); idle(1_000)
        delete()
        idle(1_000)
        assertEquals("", input)
        verify(engine, never()).refineOmission(eq(revision), any())
        verify(engine, never()).refineWords(eq(revision))
    }

    /** 固定一个候选、切繁体：没有按键，候选却重排过了，停一下要再整理一次。 */
    @Test fun aMenuRemadeWithoutAKeyIsRefinedAgain() {
        "94664486732".forEach { controller.onDigitPressed(it.toString()); idle(50) }
        idle(1_000)
        val typed = revision
        verify(engine).refineOmission(eq(typed), any())
        revision++
        controller.refreshAfterPreeditEdit()
        idle(1_000)
        verify(engine).refineOmission(eq(revision), any())
    }

    /** 手指按了下一个键又滑开取消：先算的那一键没人来取，引擎一直说「还在算」。手指抬了就撤掉它，照样整理。 */
    @Test fun aKeySlidOffDoesNotLoseTheRefinement() {
        "9466448673".forEach { controller.onDigitPressed(it.toString()); idle(50) }
        var held = true
        whenever(engine.t9RefinementState()).thenAnswer { if (held) 1 else 0 }
        whenever(engine.settleAbandonedKey()).thenAnswer { held = false }
        val finger = KeyPressOrder.begin {}
        idle(600)
        verify(engine, never()).refineOmission(eq(revision), any())
        verify(engine, never()).settleAbandonedKey()
        KeyPressOrder.end(finger)
        idle(1_000)
        verify(engine).refineOmission(eq(revision), any())
    }

    @Test fun flickedSentenceIsHandedToTheKeyboard() {
        input = "womenquchifanx"; panel = "IDLE;;;;;0"; revision = 5
        delete()
        assertTrue(shown.last().t9LettersOnly)
        idle(1_000)
        verify(engine, never()).refineWords(any())
        verify(engine, never()).refineOmission(any(), any())
    }
}
