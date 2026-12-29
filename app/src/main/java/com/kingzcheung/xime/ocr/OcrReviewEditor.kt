package com.kingzcheung.xime.ocr

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.kingzcheung.xime.clipboard.ClipboardDraftSaveResult
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.ui.keyboard.QuickSendFormArea

internal fun saveOcrDraft(context: Context, text: String): ClipboardDraftSaveResult {
    if (text.isBlank()) return ClipboardDraftSaveResult.EMPTY_TEXT
    val manager = ClipboardManager.getInstance(context)
    manager.copyToSystemClipboard(text)
    manager.addItem(text)
    return ClipboardDraftSaveResult.ACCEPTED
}

/**
 * 拍照识字临时草稿（B08 / O01-O04）：
 * - 仅存内存，不落盘、不自动进剪贴板、不触发同步；
 * - 限时 5 分钟，仅允许在同一个安全宿主（packageName + fieldId）恢复；
 * - 取消、复制全文、插入、重拍、切换应用、密码框或无痕模式一律清空。
 */
internal object OcrTemporaryDraft {
    const val TTL_MS: Long = 5 * 60_000L

    data class Entry(
        val text: String,
        val packageName: String,
        val fieldId: Int,
        val savedAtMs: Long,
    )

    @Volatile
    private var current: Entry? = null

    @Synchronized
    fun stash(
        text: String,
        packageName: String?,
        fieldId: Int,
        secret: Boolean,
        incognito: Boolean,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ) {
        if (text.isBlank() || secret || incognito || packageName.isNullOrEmpty()) {
            current = null
            return
        }
        current = Entry(text, packageName, fieldId, nowMs)
    }

    @Synchronized
    fun peek(
        packageName: String?,
        fieldId: Int,
        secret: Boolean,
        incognito: Boolean,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): String? {
        val entry = current ?: return null
        if (secret || incognito || packageName.isNullOrEmpty() ||
            entry.packageName != packageName || entry.fieldId != fieldId ||
            nowMs - entry.savedAtMs > TTL_MS || nowMs < entry.savedAtMs) {
            current = null
            return null
        }
        return entry.text
    }

    @Synchronized
    fun peekCurrent(
        incognito: Boolean,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): String? {
        val entry = current ?: return null
        if (incognito || nowMs - entry.savedAtMs > TTL_MS || nowMs < entry.savedAtMs) {
            current = null
            return null
        }
        return entry.text
    }

    @Synchronized
    fun onEditorBoundary(packageName: String?, fieldId: Int, secret: Boolean, incognito: Boolean) {
        val entry = current ?: return
        if (secret || incognito ||
            (!packageName.isNullOrEmpty() && (entry.packageName != packageName || entry.fieldId != fieldId))) {
            current = null
        }
    }

    @Synchronized
    fun clear() {
        current = null
    }
}

/**
 * 拍照识别从透明宿主（相册选图）返回原应用输入框时的待上屏队列：
 * - 仅存内存，不落盘、不进剪贴板、不触发同步；
 * - 限时 8 秒，仅允许回落到发起前的同一外部应用且非密码框；
 * - 切到其他应用、密码框或超时一律清空，避免误提交。
 */
internal object OcrPendingCommit {
    const val TTL_MS: Long = 8_000L

    data class Entry(
        val token: Long,
        val text: String,
        val expectedPackage: String?,
        val armedAtMs: Long,
    )

    private var nextToken: Long = 0L

    @Volatile
    private var current: Entry? = null

    @Synchronized
    fun arm(
        text: String,
        expectedPackage: String?,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): Long {
        if (text.isBlank()) {
            current = null
            return 0L
        }
        val token = ++nextToken
        current = Entry(
            token = token,
            text = text,
            expectedPackage = expectedPackage?.takeIf { it.isNotBlank() },
            armedAtMs = nowMs,
        )
        return token
    }

    @Synchronized
    fun consumeIfReady(
        packageName: String?,
        ownPackage: String,
        secret: Boolean,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): String? {
        val entry = current ?: return null
        if (nowMs - entry.armedAtMs > TTL_MS || nowMs < entry.armedAtMs) {
            current = null
            return null
        }
        if (packageName == ownPackage) return null
        if (secret || packageName.isNullOrBlank()) {
            current = null
            return null
        }
        if (entry.expectedPackage != null && entry.expectedPackage != packageName) {
            current = null
            return null
        }
        current = null
        return entry.text
    }

    @Synchronized
    fun consumeIfUnconsumed(token: Long): String? {
        val entry = current ?: return null
        if (token == 0L || entry.token != token) return null
        current = null
        return entry.text
    }

    @Synchronized
    fun clear() {
        current = null
    }
}

/**
 * 拍照识别确认与编辑表单：
 * 明确标注「复制」与「上屏」（有效宿主输入框内直接提交到正文，不碰剪贴板），
 * 选中文字时仍保留选区「全选 / 复制 / 剪切 / 粘贴」以及「重拍 / 取消」。
 */
@Composable
internal fun OcrReviewEditor(
    text: String,
    textColor: Color,
    background: Color,
    accent: Color,
    onFocus: (Boolean) -> Unit,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
    onRetake: () -> Unit,
    onInsert: ((String) -> Unit)? = null,
) {
    QuickSendFormArea(
        backgroundColor = Color.Transparent,
        textColor = textColor,
        accentColor = accent,
        isFocused = true,
        initialText = text,
        cardBgColor = background,
        onClose = { edited, _ -> onSave(edited) },
        onCancel = onCancel,
        onFocusChange = onFocus,
        onCodeFocusChange = {},
        title = null,
        showCode = false,
        onRetake = onRetake,
        saveText = "复制",
        onInsert = onInsert,
        insertText = "上屏",
    )
}
