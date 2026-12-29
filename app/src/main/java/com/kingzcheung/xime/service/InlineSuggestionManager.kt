package com.kingzcheung.xime.service

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.SurfaceControl
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.ImageView
import android.widget.inline.InlineContentView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kingzcheung.xime.R
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import com.kingzcheung.xime.platform.AndroidPlatform

/**
 * 进程内共享的 InlineSuggestion 视图缓存。
 *
 * [InlineSuggestion.inflate] 对同一个对象实例只能调用一次，重复调用会抛出
 * `IllegalStateException("Already called #inflate()")`。这里按对象缓存已
 * inflate 的 [InlineContentView]，跨重组/进出组合复用，并在建议更新或清除时
 * 释放旧视图对应的 surface。
 */
internal class InlineSuggestionKey(val suggestion: InlineSuggestion) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is InlineSuggestionKey && suggestion === other.suggestion)
    override fun hashCode(): Int = System.identityHashCode(suggestion)
}

internal const val MAX_INLINE_SUGGESTION_SPECS = 9
internal const val INLINE_FOCUS_SETTLE_MS = 1500L

/**
 * 一条自动填充建议 inflate 时一边（宽或高，像素）要给的大小：落在这条建议自己的规格 [min]..[max] 里，
 * 系统才不抛 IllegalArgumentException（#1056 #989：平板/调过高度的候选栏不是 44dp，点账号框输入法就崩）。
 * WRAP_CONTENT（-2）系统照收，原样返回；规格反了（max < min）按 min。
 */
internal fun fitInlineSuggestionSide(actual: Int, min: Int, max: Int): Int =
    if (actual == android.view.ViewGroup.LayoutParams.WRAP_CONTENT) actual else actual.coerceIn(min, maxOf(min, max))

internal object InlineSuggestionViews {
    // Android 14+ 上 InlineSuggestion.inflate() 会修改参与自身 hashCode() 的内部字段（#834/#920）；
    // 必须按实例引用身份作为键，否则异步 inflate 回调及重组读取会因哈希变化而丢失已生成的视图。
    val views = mutableStateMapOf<InlineSuggestionKey, InlineContentView?>()
    // Compose AndroidView 挂载时会用自己的 LayoutParams(-1/-2) 覆盖 contentView.layoutParams，
    // 必须在 inflate 回调第一时间记下系统报来的真实像素宽度，避免重组后丢失宽度变成占满整行或 0 宽。
    val widths = mutableStateMapOf<InlineSuggestionKey, Int>()
    /** 向系统要的高度（像素，已夹进这条建议的规格）。候选栏比 44dp 高时比格子矮，显示时靠它上下居中。 */
    private val heights = mutableStateMapOf<InlineSuggestionKey, Int>()

    /** 这条建议实际要到的高度（像素）；还没要过是 null。 */
    fun inflatedHeightPx(suggestion: Any?): Int? = (suggestion as? InlineSuggestion)?.let { heights[InlineSuggestionKey(it)] }

    operator fun get(suggestion: InlineSuggestion): InlineContentView? =
        views[InlineSuggestionKey(suggestion)]

    fun contains(suggestion: InlineSuggestion): Boolean =
        views.containsKey(InlineSuggestionKey(suggestion))

    fun exactWidthPx(suggestion: InlineSuggestion): Int? {
        val key = InlineSuggestionKey(suggestion)
        return widths[key] ?: views[key]?.layoutParams?.width?.takeIf { it > 0 }
    }

    /**
     * 候选栏现在的样子，由键盘报上来（[CandidateBar] 每次重组时更新）；下次向系统要建议时按它画胶囊。
     * 字色、强调色用键盘真正在用的颜色（背景图、玻璃下的字色和主题表里的不一定一样）；
     * [chipMaxWidthPx] 是「<」和收起键之间那块的宽度：一条建议最宽到这里，不会伸出去压住收起键（12-02）。
     * 0 表示还没报过，用主题表的颜色和按屏宽估的宽度。
     */
    @Volatile var textColorArgb: Int = 0
    @Volatile var accentColorArgb: Int = 0
    @Volatile var chipMaxWidthPx: Int = 0

    private val inflateExecutor: Executor =
        Executor { command -> Handler(Looper.getMainLooper()).post(command) }

    /**
     * 这条建议向系统要好后的宽度（像素）：优先取 inflate 完成时记下的真实像素宽；
     * 还没要好是 null，宽度为 WRAP_CONTENT 等非正数时使用 [fallbackWidthPx]（未给则按 [Int.MAX_VALUE] 单独占页）。
     */
    fun inflatedWidth(suggestion: Any?, fallbackWidthPx: Int = 0): Int? {
        val real = suggestion as? InlineSuggestion ?: return null
        val key = InlineSuggestionKey(real)
        val view = views[key] ?: return null
        return widths[key]
            ?: view.layoutParams?.width?.takeIf { it > 0 }
            ?: fallbackWidthPx.takeIf { it > 0 }
            ?: Int.MAX_VALUE
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun inflate(suggestion: InlineSuggestion, context: Context, size: Size) {
        val key = InlineSuggestionKey(suggestion)
        if (views.containsKey(key)) return
        // null 表示已向系统请求。撤下建议时会移除此项，迟到的回调不能把它加回来。
        views[key] = null
        // 系统要求 inflate 的大小落在请求时给的规格里（高 44dp），超出直接抛 IllegalArgumentException 把输入法带崩
        // （1.16.11 #1056：调过候选栏高度或平板横屏时候选栏不是 44dp，「size is neither between min:110x110 and max:2213x110」）。
        // 高度夹到这条建议自己的规格里；还是不行就不显示这一条，不崩。
        // 宽也夹（窄的悬浮小窗、分体时比 min 窄同样会抛）；WRAP_CONTENT 系统本来就收，原样给。
        val fitted = runCatching { suggestion.info.inlinePresentationSpec }.getOrNull()?.let { spec ->
            Size(fitInlineSuggestionSide(size.width, spec.minSize.width, spec.maxSize.width),
                fitInlineSuggestionSide(size.height, spec.minSize.height, spec.maxSize.height))
        } ?: size
        try {
            inflateFitted(suggestion, context, fitted, key)
            heights[key] = fitted.height
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("InlineSuggestion", "inflate rejected size $fitted: ${e.message}")
            views.remove(key)
            widths.remove(key)
            heights.remove(key)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun inflateFitted(suggestion: InlineSuggestion, context: Context, size: Size, key: InlineSuggestionKey) {
        suggestion.inflate(context, size, inflateExecutor) { contentView ->
            if (!views.containsKey(key)) return@inflate
            if (contentView == null) {
                views.remove(key)
                widths.remove(key)
                return@inflate
            }
            val intrinsic = contentView.layoutParams?.width?.takeIf { it > 0 }
                ?: contentView.measuredWidth.takeIf { it > 0 }
            if (intrinsic != null) {
                widths[key] = intrinsic
            } else {
                runCatching {
                    contentView.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                        val measured = (right - left).takeIf { it > 0 }
                        if (measured != null && widths[key] == null && views.containsKey(key)) {
                            widths[key] = measured
                        }
                    }
                }
            }
            views[key] = contentView
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun retain(keep: Collection<InlineSuggestion>) {
        val keepSet = keep.mapTo(HashSet()) { InlineSuggestionKey(it) }
        views.keys.filter { it !in keepSet }.forEach { release(it) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun releaseAll() {
        views.keys.toList().forEach { release(it) }
        widths.clear()
        heights.clear()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun release(key: InlineSuggestionKey) {
        widths.remove(key)
        heights.remove(key)
        views.remove(key)?.surfaceControl?.let { sc ->
            SurfaceControl.Transaction().reparent(sc, null).apply()
        }
    }
}

class InlineSuggestionManager(
    private val context: Context,
    internal var clock: () -> Long = { SystemClock.uptimeMillis() },
) {

    var suggestions by mutableStateOf<List<InlineSuggestion>>(emptyList())
        private set

    var isAvailable: Boolean = false
        private set

    var candidateTextColorArgb: Int = Color.BLACK
    var isDarkTheme: Boolean = false

    private var lastRequestUptimeMs: Long = 0L
    private var lastResponseUptimeMs: Long = 0L
    private var requestPackageName: String? = null

    @RequiresApi(Build.VERSION_CODES.R)
    fun onCreateInlineSuggestionsRequest(uiExtras: Bundle, hostPackageName: String? = null): InlineSuggestionsRequest? {
        return try {
            // 新输入框开始请求内联自动填充时，先清掉上一个输入框可能残留的旧胶囊，并开启焦点切换保护窗。
            if (suggestions.isNotEmpty()) clear()
            lastRequestUptimeMs = clock()
            requestPackageName = hostPackageName

            val textColor = InlineSuggestionViews.textColorArgb.takeIf { it != 0 } ?: candidateTextColorArgb
            val altTextColor = (textColor and 0x00FFFFFF) or (0x99 shl 24)
            // 和剪贴板胶囊同一个样子（他 12-02「剪贴板怎么做 密码就怎么做」）：两头圆、强调色细边、淡淡的强调色底。
            // 只能整张染一个色，所以描边和底的深浅写在图里（见 bg_inline_suggestion_*）。
            val accent = InlineSuggestionViews.accentColorArgb.takeIf { it != 0 } ?: textColor
            val chipDrawable = if (isDarkTheme) {
                R.drawable.bg_inline_suggestion_dark
            } else {
                R.drawable.bg_inline_suggestion_light
            }
            val chipBg = Icon.createWithResource(context, chipDrawable).apply {
                setTint(accent)
            }
            val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 2.75f
            val iconStyle = ImageViewStyle.Builder()
                .setScaleType(ImageView.ScaleType.FIT_CENTER)
                .build()
            val style = InlineSuggestionUi.newStyleBuilder()
                .setSingleIconChipStyle(
                    ViewStyle.Builder()
                        .setBackgroundColor(Color.TRANSPARENT)
                        .setPadding(0, 0, 0, 0)
                        .build()
                )
                .setChipStyle(
                    ViewStyle.Builder()
                        .setBackground(chipBg)
                        .setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
                        .build()
                )
                .setStartIconStyle(iconStyle)
                .setEndIconStyle(iconStyle)
                .setTitleStyle(
                    TextViewStyle.Builder()
                        .setTextColor(textColor)
                        .setTextSize(15f)
                        .build()
                )
                .setSubtitleStyle(
                    TextViewStyle.Builder()
                        .setTextColor(altTextColor)
                        .setTextSize(12f)
                        .build()
                )
                .build()
            val styleBundle = UiVersions.newStylesBuilder()
                .addStyle(style)
                .build()
            // 按候选栏真实高度（44dp）与非零最小宽度给齐多条规格：
            // 1. ColorOS / OriginOS / Samsung Pass 等密码本至少需要 2 条规格（账号胶囊 + 固定密码本入口），单条规格 + UNLIMITED 会被直接拒绝或越界（#943）；
            // 2. maxHeight 以前写成 400px，部分系统密码管理器按 400px 居中排版，放进 44dp 候选栏后文字被裁到视野下方只剩空白（#834）。
            val screenWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast((240 * density).roundToInt())
            val chipHeightPx = (44 * density).roundToInt().coerceAtLeast(1)
            val minChipWidthPx = (44 * density).roundToInt().coerceAtLeast(1)
            val fallbackMaxWidth = (screenWidth - (2 * 64 + 24) * density).roundToInt()
            val rawMaxWidth = InlineSuggestionViews.chipMaxWidthPx.takeIf { it >= (160 * density).roundToInt() }
                ?: fallbackMaxWidth
            val maxChipWidth = rawMaxWidth.coerceIn((160 * density).roundToInt(), screenWidth)
            val spec = InlinePresentationSpec.Builder(
                Size(minChipWidthPx, chipHeightPx),
                Size(maxChipWidth, chipHeightPx),
            ).setStyle(styleBundle).build()
            InlineSuggestionsRequest.Builder(List(MAX_INLINE_SUGGESTION_SPECS) { spec })
                .setMaxSuggestionCount(MAX_INLINE_SUGGESTION_SPECS)
                .build()
        } catch (e: Throwable) {
            Log.w("InlineSuggestionManager", "onCreateInlineSuggestionsRequest failed", e)
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        isAvailable = true
        val newSuggestions = response.inlineSuggestions
        if (newSuggestions.isEmpty()) {
            lastRequestUptimeMs = 0L
            lastResponseUptimeMs = 0L
            if (suggestions.isEmpty()) return true
        } else {
            lastResponseUptimeMs = clock()
        }
        suggestions = newSuggestions
        InlineSuggestionViews.retain(newSuggestions)
        return true
    }

    /**
     * 系统聚焦输入框或 WebView 从外层容器切到虚拟 `<input>` 时，`onCreateInlineSuggestionsRequest` /
     * `onInlineSuggestionsResponse` 往往早于 `doFinishInput() -> onStartInput()` 到达（#834/#943）：
     * 焦点建立窗口期内保留刚到达的自动填充建议，跨应用切换则在 [onStartInput] 中立即清理。
     */
    fun onFinishInput() {
        val latest = maxOf(lastRequestUptimeMs, lastResponseUptimeMs)
        if (latest > 0L && clock() - latest in 0L until INLINE_FOCUS_SETTLE_MS) {
            return
        }
        clear()
    }

    fun onStartInput(editorPackageName: String?) {
        if (!requestPackageName.isNullOrEmpty() && !editorPackageName.isNullOrEmpty() &&
            editorPackageName != requestPackageName) {
            clear()
        }
    }

    fun clear() {
        lastRequestUptimeMs = 0L
        lastResponseUptimeMs = 0L
        requestPackageName = null
        suggestions = emptyList()
        isAvailable = false
        if (AndroidPlatform.inlineSuggestions) {
            InlineSuggestionViews.releaseAll()
        }
    }
}
