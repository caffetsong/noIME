package com.kingzcheung.xime.service

import org.junit.Assert.*
import org.junit.Test

class HardwareCandidatePresentationTest {
    @Test fun pendingChinesePredictionHidesOldWordsUntilTheRequestFinishes() {
        val state = CandidateState(associationCandidates = listOf("旧联想"))
        val waiting = hardwareCandidatePresentation(state, false, predictionPending = true)
        assertTrue(waiting.association)
        assertTrue(waiting.words.isEmpty())
        assertEquals(listOf("新联想"), hardwareCandidatePresentation(
            state.copy(associationCandidates = listOf("新联想")), false).words)
        assertTrue(hardwareCandidatePresentation(state.copy(associationCandidates = emptyList()), false).words.isEmpty())
    }

    @Test fun pendingPredictionDoesNotHideCompositionOrEnglishCompletion() {
        assertEquals(listOf("测试"), hardwareCandidatePresentation(CandidateState(
            inputText = "ceshi", candidates = listOf("测试")), false, predictionPending = true).words)
        assertEquals(listOf("tes", "test"), hardwareCandidatePresentation(CandidateState(
            pendingEnglishText = "tes", associationCandidates = listOf("test")), true, predictionPending = true).words)
    }

    @Test fun englishUsesTheSameTypedWordAndCompletionIndicesAsScreenKeyboard() {
        val result = hardwareCandidatePresentation(CandidateState(pendingEnglishText = "tes",
            associationCandidates = listOf("test", "testing", "tests")), true)
        assertEquals(listOf("tes", "test", "testing", "tests"), result.words)
        assertTrue(result.association)
        assertTrue(result.standaloneWords.isEmpty())
        assertFalse(result.hasNextPage)
    }
    @Test fun idleEnglishNeverExposesStaleChinesePagesOrClipboard() {
        val result = hardwareCandidatePresentation(CandidateState(candidates = listOf("旧候选"),
            hasNextPage = true, hasPrevPage = true, isShowingRecentClipboard = true), true)
        assertTrue(result.words.isEmpty())
        assertFalse(result.hasNextPage)
        assertFalse(result.hasPreviousPage)
    }
    @Test fun unsupportedReplacementDoesNotOfferTypedTextAsAReplacement() {
        assertTrue(hardwareCandidatePresentation(CandidateState(pendingEnglishText = "secret",
            englishReplaceSupported = false), true).words.isEmpty())
    }
    @Test fun chineseCompositionRetainsEnginePagingAndComments() {
        val result = hardwareCandidatePresentation(CandidateState(candidates = listOf("敬酒"),
            candidateComments = listOf("jing jiu"), inputText = "jingjiu", hasNextPage = true), false)
        assertFalse(result.association)
        assertEquals(result.words, result.standaloneWords)
        assertTrue(result.hasNextPage)
        assertEquals(listOf("jing jiu"), result.comments)
    }

    @Test fun chineseSuggestionsStayInTheToolbarAndDoNotCreateACaretWindow() {
        val result = hardwareCandidatePresentation(CandidateState(
            associationCandidates = listOf("你好", "世界", "朋友")), false)
        assertEquals(listOf("你好", "世界", "朋友"), result.words)
        assertTrue(result.association)
        assertTrue(result.standaloneWords.isEmpty())
    }

    @Test fun associationJoinsTheCandidateWindowOnlyWhenTheOptionIsOn() {
        val result = hardwareCandidatePresentation(CandidateState(
            associationCandidates = listOf("你好", "世界", "朋友")), false)
        assertTrue(result.windowWords(associationInWindow = false).isEmpty())
        assertEquals(listOf("你好", "世界", "朋友"), result.windowWords(associationInWindow = true))
        val composing = hardwareCandidatePresentation(CandidateState(candidates = listOf("敬酒"), inputText = "jingjiu"), false)
        assertEquals(composing.words, composing.windowWords(associationInWindow = false))
        assertEquals(composing.words, composing.windowWords(associationInWindow = true))
    }

    @Test fun horizontalSuggestionsIncludeTenSelectableWordsRatherThanThree() {
        val words = (1..20).map { "词$it" }
        assertEquals(words.take(10), hardwareCandidatePresentation(CandidateState(associationCandidates = words), false).words)
    }

    @Test fun hardwareNoEditorPassthroughSkipsNonEditableScreensWhilePreservingRealAndExplicitEditors() {
        // 无输入框界面（TYPE_NULL 且未显式弹出键盘）：直通给应用，不弹输入法、不拦按键
        assertTrue(isHardwareNoEditorPassthrough(
            hasHardwareKeyboard = true,
            inputType = android.text.InputType.TYPE_NULL,
            hasEditorInfo = true,
            hasInputConnection = true,
            isInputViewShown = false,
            explicitShow = false,
            internalTarget = false,
        ))
        // EditorInfo 或 InputConnection 缺失时同样直通
        assertTrue(isHardwareNoEditorPassthrough(
            hasHardwareKeyboard = true,
            inputType = android.text.InputType.TYPE_CLASS_TEXT,
            hasEditorInfo = false,
            hasInputConnection = true,
            isInputViewShown = false,
            explicitShow = false,
            internalTarget = false,
        ))
        // 正常文本输入框（即便键盘当前收起，如按过 Esc 后继续打字）：不直通，正常由输入法接管
        assertFalse(isHardwareNoEditorPassthrough(
            hasHardwareKeyboard = true,
            inputType = android.text.InputType.TYPE_CLASS_TEXT,
            hasEditorInfo = true,
            hasInputConnection = true,
            isInputViewShown = false,
            explicitShow = false,
            internalTarget = false,
        ))
        // 声明 TYPE_NULL 但用户/应用显式点开键盘的输入框（如终端、部分直播评论框）：正常允许输入
        assertFalse(isHardwareNoEditorPassthrough(
            hasHardwareKeyboard = true,
            inputType = android.text.InputType.TYPE_NULL,
            hasEditorInfo = true,
            hasInputConnection = true,
            isInputViewShown = true,
            explicitShow = true,
            internalTarget = false,
        ))
    }

    @Test fun repairWubi86SortOrderFixesStandardCodePriorityOverWeightedExtraEntries() {
        val tmp = java.nio.file.Files.createTempDirectory("wubi86-sort-test").toFile()
        try {
            val buildDir = java.io.File(tmp, "build").apply { mkdirs() }
            val staleBin = java.io.File(buildDir, "wubi86.table.bin").apply { writeText("stale") }
            val dict = java.io.File(tmp, "wubi86.dict.yaml")
            dict.writeText(
                """
                ---
                name: wubi86
                version: "4.3"
                sort: by_weight
                use_preset_vocabulary: false
                import_tables:
                  - wubi86_extra
                ...
                子	bb
                """.trimIndent(),
                Charsets.UTF_8,
            )
            assertTrue(com.kingzcheung.xime.rime.RimeConfigHelper.repairWubi86SortOrder(tmp, java.io.File(tmp, "build")))
            val repaired = dict.readText(Charsets.UTF_8)
            assertTrue(repaired.contains("sort: original"))
            assertTrue(repaired.contains("version: \"4.4\""))
            assertFalse(staleBin.exists())
            // 幂等：修过一次不再重复改动
            assertFalse(com.kingzcheung.xime.rime.RimeConfigHelper.repairWubi86SortOrder(tmp, java.io.File(tmp, "build")))
        } finally {
            tmp.deleteRecursively()
        }
    }
}
