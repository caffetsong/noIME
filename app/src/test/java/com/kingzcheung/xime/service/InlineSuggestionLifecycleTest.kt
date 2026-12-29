package com.kingzcheung.xime.service

import android.app.Application
import android.util.Size
import android.view.inputmethod.InlineSuggestion
import android.widget.inline.InlineContentView
import androidx.test.core.app.ApplicationProvider
import java.util.function.Consumer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InlineSuggestionLifecycleTest {
    @Test fun dismissedSuggestionCannotAttachAfterEmailSuffixesTakeOver() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val suggestion = mock<InlineSuggestion>()
        val callback = argumentCaptor<Consumer<InlineContentView>>()
        val manager = InlineSuggestionManager(context)
        try {
            repeat(2) { InlineSuggestionViews.inflate(suggestion, context, Size(200, 44)) }
            verify(suggestion).inflate(eq(context), any(), any(), callback.capture())
            assertTrue(InlineSuggestionViews.contains(suggestion))
            manager.clear()
            callback.firstValue.accept(mock<InlineContentView>())
            assertFalse(InlineSuggestionViews.contains(suggestion))
        } finally {
            manager.clear()
        }
    }

    /** Android 14+ 上 InlineSuggestion.inflate() 会改变实例 hashCode()（#834/#920）；缓存与查找仍须命中同一实例。 */
    @Test fun hashMutatingSuggestionDuringInflateStillAttachesAndReleasesCleanly() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        var currentHash = 101
        var capturedCallback: Consumer<InlineContentView>? = null
        var inflateCalls = 0
        val suggestion = Mockito.mock(InlineSuggestion::class.java) { invocation ->
            when (invocation.method.name) {
                "hashCode" -> currentHash
                "equals" -> invocation.arguments.firstOrNull() === invocation.mock
                "inflate" -> {
                    inflateCalls++
                    // 模拟平台在 inflate 内部写入回调字段导致 hashCode 突变
                    currentHash = 999_888
                    @Suppress("UNCHECKED_CAST")
                    capturedCallback = invocation.arguments[3] as Consumer<InlineContentView>
                    null
                }
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val manager = InlineSuggestionManager(context)
        try {
            InlineSuggestionViews.inflate(suggestion, context, Size(200, 44))
            assertEquals(1, inflateCalls)
            assertTrue(InlineSuggestionViews.contains(suggestion))
            assertNotNull(capturedCallback)

            // 哈希已变，重复 inflate 仍应命中同一身份缓存而不二次调用平台 inflate
            InlineSuggestionViews.inflate(suggestion, context, Size(200, 44))
            assertEquals(1, inflateCalls)

            val contentView = mock<InlineContentView>()
            capturedCallback!!.accept(contentView)
            assertSame(contentView, InlineSuggestionViews[suggestion])

            InlineSuggestionViews.retain(listOf(suggestion))
            assertSame(contentView, InlineSuggestionViews[suggestion])

            InlineSuggestionViews.retain(emptyList())
            assertFalse(InlineSuggestionViews.contains(suggestion))
        } finally {
            manager.clear()
        }
    }

    /**
     * #834 / #943：ColorOS / OriginOS / Samsung Pass 等密码本要求多条非零尺寸规格（高度匹配 44dp 候选栏而非 400px），
     * 且系统密码本与 WebView 常在 doFinishInput() -> onStartInput() 之前先回调 onInlineSuggestionsResponse，
     * 焦点建立窗口期内的 onFinishInput() 不能把刚送达的建议清空，跨应用切换则必须立即清空。
     */
    @Test fun requestProvidesMultipleBarSizedSpecsAndSurvivesPreStartFinishInputRace() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        var nowMs = 1_000L
        val manager = InlineSuggestionManager(context, clock = { nowMs })
        try {
            val req = manager.onCreateInlineSuggestionsRequest(android.os.Bundle(), hostPackageName = "com.example.login")
            assertNotNull(req)
            assertEquals(MAX_INLINE_SUGGESTION_SPECS, req!!.maxSuggestionCount)
            assertEquals(MAX_INLINE_SUGGESTION_SPECS, req.inlinePresentationSpecs.size)
            val spec = req.inlinePresentationSpecs.first()
            assertTrue("minSize must be non-zero: ${spec.minSize}", spec.minSize.width > 0 && spec.minSize.height > 0)
            assertEquals("min/max height should match candidate bar height", spec.minSize.height, spec.maxSize.height)
            assertTrue("maxHeight must not be hardcoded 400px on standard density: ${spec.maxSize}", spec.maxSize.height < 300)

            val chip1 = mock<InlineSuggestion>()
            val chip2 = mock<InlineSuggestion>()
            val response = mock<android.view.inputmethod.InlineSuggestionsResponse> {
                on { inlineSuggestions } doReturn listOf(chip1, chip2)
            }
            nowMs = 1_015L
            assertTrue(manager.onInlineSuggestionsResponse(response))
            assertEquals(2, manager.suggestions.size)

            // 模拟 25ms 时框架或 WebView 触发 doFinishInput() -> onStartInput()（同应用）
            nowMs = 1_025L
            manager.onFinishInput()
            manager.onStartInput("com.example.login")
            assertEquals("同应用焦点建立窗口内不应清空刚到达的自动填充建议", 2, manager.suggestions.size)

            // 切到别的应用时立即清空，绝不跨应用泄漏上一应用的建议条
            manager.onStartInput("com.other.app")
            assertTrue(manager.suggestions.isEmpty())
        } finally {
            manager.clear()
        }
    }

    /** Compose AndroidView 挂载后会覆盖 contentView.layoutParams 为 -1；真实宽度须在 inflate 完成时缓存保留。 */
    @Test fun intrinsicWidthRemainsStableAfterAndroidViewOverwritesLayoutParams() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val suggestion = mock<InlineSuggestion>()
        val callback = argumentCaptor<Consumer<InlineContentView>>()
        try {
            InlineSuggestionViews.inflate(suggestion, context, Size(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 88))
            verify(suggestion).inflate(eq(context), any(), any(), callback.capture())
            val view = Mockito.mock(InlineContentView::class.java)
            var lp = android.view.ViewGroup.LayoutParams(312, 88)
            whenever(view.layoutParams).thenAnswer { lp }
            callback.firstValue.accept(view)

            assertEquals(312, InlineSuggestionViews.exactWidthPx(suggestion))
            assertEquals(312, InlineSuggestionViews.inflatedWidth(suggestion, fallbackWidthPx = 180))

            // 模拟 Compose AndroidViewHolder.addView 覆盖 layoutParams 为 MATCH_PARENT (-1)
            lp = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            assertEquals(312, InlineSuggestionViews.exactWidthPx(suggestion))
            assertEquals(312, InlineSuggestionViews.inflatedWidth(suggestion, fallbackWidthPx = 180))
        } finally {
            InlineSuggestionViews.releaseAll()
        }
    }
}
