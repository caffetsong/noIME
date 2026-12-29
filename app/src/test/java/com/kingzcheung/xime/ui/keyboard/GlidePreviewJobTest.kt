package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1：实时预览弧长防抖与轨迹去重，保持 60ms 间隔同时避免停留 jitter 触发冗余解码。 */
class GlidePreviewJobTest {
    @Test fun skipsDuplicateOrTinyJitterFramesAndAcceptsRealMotion() {
        val job = GlidePreviewJob()
        job.start(1)
        assertTrue(job.needsDecode(floatArrayOf(10f, 30f), floatArrayOf(10f, 10f), longArrayOf(0L, 20L)))
        // 点数、时间未推进时不重复算。
        assertFalse(job.needsDecode(floatArrayOf(10f, 30f), floatArrayOf(10f, 10f), longArrayOf(0L, 35L)))
        // 仅抖动 3px (< 8px) 且未到两倍间隔窗口时不重复算。
        assertFalse(job.needsDecode(floatArrayOf(10f, 30f, 32f), floatArrayOf(10f, 10f, 11f), longArrayOf(0L, 20L, 60L)))
        // 位移超出 8px 时立即解码。
        assertTrue(job.needsDecode(floatArrayOf(10f, 30f, 55f), floatArrayOf(10f, 10f, 10f), longArrayOf(0L, 20L, 80L)))
        // 新一笔重置状态。
        job.start(2)
        assertTrue(job.needsDecode(floatArrayOf(55f), floatArrayOf(10f), longArrayOf(100L)))
    }
}
