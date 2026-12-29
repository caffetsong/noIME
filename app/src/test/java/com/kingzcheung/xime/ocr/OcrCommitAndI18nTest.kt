package com.kingzcheung.xime.ocr

import com.kingzcheung.xime.ui.i18n.UiTranslations
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class OcrCommitAndI18nTest {
    @After
    fun tearDown() {
        OcrPendingCommit.clear()
    }

    @Test
    fun pendingCommitWaitsThroughOwnTransparentHostAndCommitsOnceToExternalApp() {
        val token = OcrPendingCommit.arm(
            text = "Z×Cbnm",
            expectedPackage = "com.tencent.mm",
            nowMs = 1_000L,
        )
        assertFalse(token == 0L)

        // Still inside DocumentOcrActivity transparent host -> keep waiting without clearing.
        assertNull(
            OcrPendingCommit.consumeIfReady(
                packageName = "com.kingzcheung.xime",
                ownPackage = "com.kingzcheung.xime",
                secret = false,
                nowMs = 1_200L,
            ),
        )

        // Focus returns to WeChat -> commit once and clear.
        assertEquals(
            "Z×Cbnm",
            OcrPendingCommit.consumeIfReady(
                packageName = "com.tencent.mm",
                ownPackage = "com.kingzcheung.xime",
                secret = false,
                nowMs = 1_500L,
            ),
        )
        assertNull(OcrPendingCommit.consumeIfUnconsumed(token))
        assertNull(
            OcrPendingCommit.consumeIfReady(
                packageName = "com.tencent.mm",
                ownPackage = "com.kingzcheung.xime",
                secret = false,
                nowMs = 1_600L,
            ),
        )
    }

    @Test
    fun pendingCommitClearsOnWrongAppSecretOrExpiryAndSupportsFallbackToken() {
        // Switching to a different app clears to avoid committing into an unintended field.
        OcrPendingCommit.arm("hello", expectedPackage = "com.tencent.mm", nowMs = 1_000L)
        assertNull(
            OcrPendingCommit.consumeIfReady(
                packageName = "com.other.app",
                ownPackage = "com.kingzcheung.xime",
                secret = false,
                nowMs = 1_200L,
            ),
        )
        assertNull(
            OcrPendingCommit.consumeIfReady(
                packageName = "com.tencent.mm",
                ownPackage = "com.kingzcheung.xime",
                secret = false,
                nowMs = 1_300L,
            ),
        )

        // Password/secret field clears immediately.
        OcrPendingCommit.arm("secret", expectedPackage = "com.tencent.mm", nowMs = 2_000L)
        assertNull(
            OcrPendingCommit.consumeIfReady(
                packageName = "com.tencent.mm",
                ownPackage = "com.kingzcheung.xime",
                secret = true,
                nowMs = 2_100L,
            ),
        )

        // TTL expiry clears.
        OcrPendingCommit.arm("expired", expectedPackage = "com.tencent.mm", nowMs = 3_000L)
        assertNull(
            OcrPendingCommit.consumeIfReady(
                packageName = "com.tencent.mm",
                ownPackage = "com.kingzcheung.xime",
                secret = false,
                nowMs = 3_000L + OcrPendingCommit.TTL_MS + 1L,
            ),
        )

        // Unconsumed timeout fallback recovers text once for clipboard copy so no text is lost.
        val token = OcrPendingCommit.arm("fallback text", expectedPackage = "com.tencent.mm", nowMs = 4_000L)
        assertNull(OcrPendingCommit.consumeIfUnconsumed(token + 1L))
        assertEquals("fallback text", OcrPendingCommit.consumeIfUnconsumed(token))
        assertNull(OcrPendingCommit.consumeIfUnconsumed(token))
    }

    @Test
    fun englishTableCoversOcrPanelAndReviewActions() {
        val tsvFile = listOf(
            File("src/main/assets/i18n/en.tsv"),
            File("app/src/main/assets/i18n/en.tsv"),
        ).first { it.isFile }
        val table = UiTranslations.parse(tsvFile.readText(Charsets.UTF_8))

        assertEquals("Insert", table.translate("上屏"))
        assertEquals("Copy", table.translate("复制"))
        assertEquals("Retake", table.translate("重拍"))
        assertEquals("Cancel", table.translate("取消"))
        assertEquals("Select all", table.translate("全选"))
        assertEquals("Cut", table.translate("剪切"))
        assertEquals("Paste", table.translate("粘贴"))
        assertEquals("Photo text recognition", table.translate("拍照识别"))

        val mustTranslate = listOf(
            "允许相机后，在键盘内拍照识别",
            "将文字对准中间框",
            "将整张表格放进框内",
            "正在识别…",
            "正在读取图片…",
            "相册",
            "文字",
            "表格",
            "表格 · Markdown",
            "表格 · CSV",
            "表格 · 空格分隔",
            "已复制到剪贴板",
            "未能自动回到输入框，已复制到剪贴板",
            "当前输入框暂不支持直接上屏，已复制到剪贴板",
        )
        for (zh in mustTranslate) {
            val translated = table.translate(zh)
            assertFalse("Missing English translation for: $zh", UiTranslations.hasHan(translated))
        }
    }
}
