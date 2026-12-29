package com.kingzcheung.xime.ui.keyboard

import android.os.Build
import android.util.Size
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestion
import android.widget.inline.InlineContentView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import com.kingzcheung.xime.service.InlineSuggestionViews
import com.kingzcheung.xime.platform.AndroidPlatform

/**
 * 一条自动填充建议。
 *
 * [maxWidthPx]：最宽这么多（像素），多出来的裁掉。建议是贴在单独图层上的，Compose 外面的裁剪管不到它，
 * 只有它自己这个 View 的边界能裁住，所以宽度要在这里限住（12-02：长账号伸出去盖住收起键）。
 *
 * 那层图一直显示，不藏不放（12-07：藏起再放出来，SurfaceView 换了新图层，密码管理器那层没接回去，建议全黑）。
 * 放不下的由 [AutofillSuggestionBar] 分页，不靠藏。
 */
@Composable
fun InlineSuggestionView(
    suggestion: Any?,
    modifier: Modifier = Modifier,
    maxWidthPx: Int = 0,
) {
    if (!AndroidPlatform.inlineSuggestions) return

    val realSuggestion = suggestion as? InlineSuggestion ?: return
    val context = LocalContext.current
    val density = LocalDensity.current

    // 建议那层图按要到的高度画在 View 顶上：候选栏比 44dp 高时格子比图高，图靠上、比两边的箭头偏高（12-14 模拟器）。
    // 格子里上下居中，View 只给图那么高。
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val targetHeightPx = with(density) { maxHeight.toPx().toInt() }

        // InlineSuggestion#inflate 对同一对象只能调用一次（平台限制），
        // 已 inflate 的结果由进程级缓存保存，避免重组/进出组合时重复 inflate 崩溃。
        // 宽度按内容（WRAP_CONTENT）：原来每条固定 180dp，账号、邮箱长一点就被截掉（GitHub #117）。
        // 最宽多少由请求建议时的 InlinePresentationSpec 定（InlineSuggestionManager，按「<」和收起键之间的宽度）。
        LaunchedEffect(realSuggestion) {
            InlineSuggestionViews.inflate(
                realSuggestion,
                context,
                Size(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, targetHeightPx),
            )
        }

        val view = InlineSuggestionViews[realSuggestion]
        if (view != null) {
            val exactPx = InlineSuggestionViews.exactWidthPx(realSuggestion)
            val cappedPx = if (exactPx != null && maxWidthPx > 0) exactPx.coerceAtMost(maxWidthPx) else exactPx
            val widthModifier = when {
                cappedPx != null && cappedPx > 0 -> Modifier.width(with(density) { cappedPx.toDp() })
                maxWidthPx > 0 -> Modifier.widthIn(max = with(density) { maxWidthPx.toDp() })
                else -> Modifier
            }
            val heightModifier = InlineSuggestionViews.inflatedHeightPx(realSuggestion)
                ?.takeIf { it in 1 until targetHeightPx }
                ?.let { Modifier.height(with(density) { it.toDp() }) } ?: Modifier.fillMaxHeight()
            key(System.identityHashCode(realSuggestion)) {
                AndroidView(
                    factory = {
                        (view.parent as? ViewGroup)?.removeView(view)
                        view
                    },
                    modifier = heightModifier.then(widthModifier),
                    update = { it.keepSurfaceVisible() },
                )
            }
        }
    }
}

/**
 * 保证建议那层图是显示着的（12-02 到 12-07 的版本会把它设成 INVISIBLE，进程里缓存的 View 可能还留着那个状态）。
 * 本来就显示着时什么都不改，不会让 SurfaceView 换图层。
 */
@RequiresApi(Build.VERSION_CODES.R)
private fun InlineContentView.keepSurfaceVisible() {
    if (visibility != View.VISIBLE) visibility = View.VISIBLE
    fun walk(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            when (val child = group.getChildAt(i)) {
                is SurfaceView -> if (child.visibility != View.VISIBLE) child.visibility = View.VISIBLE
                is ViewGroup -> walk(child)
            }
        }
    }
    walk(this)
}
