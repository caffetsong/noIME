package com.kingzcheung.xime.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThirdPassWindowTest {
    private val drafts = listOf("第一世界模型本体", "二零二五年的布姆在测试上", "比之前高了不少", "自举循环是核心")

    @Test fun windowThatSkippedAStretchIsLost() {
        // 千问只认出了第一段和最后一段：中间两段落到哪里说不准，整窗留初稿。
        assertTrue(ThirdPassGate.windowLost(drafts, "第一，世界模型本体。自举循环是核心。"))
    }

    @Test fun windowWithNormalEditsIsKept() {
        assertFalse(ThirdPassGate.windowLost(drafts, "第一，世界模型本体。2025年的BOOM在测试上比之前高了不少，自举循环是核心。"))
        // 去掉口头的嗯啊、改几个字不算漏。
        assertFalse(ThirdPassGate.windowLost(listOf("嗯嗯那个我们先看一下这个"), "那个我们先看一下这个"))
        // 初稿本来就很短：不判。
        assertFalse(ThirdPassGate.windowLost(listOf("好的"), ""))
    }
}
