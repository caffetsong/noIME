package com.kingzcheung.xime.service

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.mutableStateOf
import com.kingzcheung.xime.CoroutineTestRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.*

/**
 * 审计 F05：编辑面板的动作按点的顺序执行。全选、复制、剪切、粘贴、撤销、重做与选择/移光标
 * 进同一个按键队列，不能抢在排队中的扩选前面直接作用于输入框。
 */
class ToolbarEditingOrderTest {
    @get:Rule val coroutines = CoroutineTestRule()

    private val actions = listOf("select_begin", "select_arrow_left", "cut", "copy", "paste",
        "select_all", "undo", "redo", "select_reset")

    @Test fun everyEditingActionWaitsInTheInputQueue() {
        val service = mock<XimeInputMethodService>()
        val router = mock<ImeKeyRouter>()
        val connection = mock<InputConnection>()
        whenever(service.keyRouter).thenReturn(router)
        whenever(service.uiState).thenReturn(mutableStateOf(InputUIState()))
        whenever(service.currentInputConnection).thenReturn(connection)
        val controller = ImeSchemaController(service)

        actions.forEach(controller::handleToolbarEditingAction)

        // 一个动作一个排队任务，谁都没有在排队前直接碰输入框。
        verify(router, times(actions.size)).postRimeJob(any(), any())
        verifyNoInteractions(connection)
        verify(service, never()).dismissPredictionsForPaste()
        verify(service, never()).sendUndoShortcut(any(), any())
    }

    @Test fun nothingIsQueuedWithoutAnEditor() {
        val service = mock<XimeInputMethodService>()
        val router = mock<ImeKeyRouter>()
        whenever(service.keyRouter).thenReturn(router)
        whenever(service.uiState).thenReturn(mutableStateOf(InputUIState()))
        val controller = ImeSchemaController(service)

        actions.forEach(controller::handleToolbarEditingAction)

        verify(router, never()).postRimeJob(any(), any())
    }

    /**
     * #654：谷歌通讯录的输入框类型漏了文本类别，按终端处理；没选字时点「复制」，它把空串写进剪贴板，之后粘贴没反应。
     * 读得出光标、没选字就不发；真终端读不出文字，它自己的选区照旧交给它复制。
     */
    @Test fun copyInATerminalTypedFieldWithNothingSelectedIsNotSent() {
        TerminalEditor.active = true
        try {
            val caret = ExtractedText().apply { text = "张三"; selectionStart = 2; selectionEnd = 2 }
            val selected = ExtractedText().apply { text = "张三"; selectionStart = 0; selectionEnd = 2 }
            for ((extracted, sent) in listOf(caret to 0, selected to 1, null to 1)) {
                val connection = mock<InputConnection> { on { getExtractedText(any(), any()) } doReturn extracted }
                val service = mock<XimeInputMethodService>()
                // 排队的任务当场执行。
                val router = mock<ImeKeyRouter> {
                    on { postRimeJob(any(), any()) } doAnswer {
                        @Suppress("UNCHECKED_CAST") val job = it.arguments[1] as suspend CoroutineScope.() -> Unit
                        runBlocking { job() }
                    }
                }
                whenever(service.keyRouter).thenReturn(router)
                whenever(service.uiState).thenReturn(mutableStateOf(InputUIState()))
                whenever(service.candidateState).thenReturn(mutableStateOf(CandidateState()))
                whenever(service.currentInputConnection).thenReturn(connection)
                whenever(service.isTerminalEditor()).thenReturn(true)

                ImeSchemaController(service).handleToolbarEditingAction("copy")

                verify(connection, times(sent)).performContextMenuAction(android.R.id.copy)
            }
        } finally {
            TerminalEditor.active = false
        }
    }
}
