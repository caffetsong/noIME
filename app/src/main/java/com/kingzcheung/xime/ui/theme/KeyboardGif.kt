package com.kingzcheung.xime.ui.theme

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import com.kingzcheung.xime.settings.BackgroundConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 主图、底栏和镜像边缘共用一个解码器。只在键盘窗口提供，设置页缩略图保持静态。 */
internal val LocalKeyboardGif = staticCompositionLocalOf<KeyboardGif?> { null }

@Composable
internal fun rememberKeyboardGif(background: BackgroundConfig?, dark: Boolean, running: Boolean): KeyboardGif? {
    if (!CustomImageTheme.isCustomImage(background) || background == null) return null
    val src = (if (dark) background.srcDark ?: background.src else background.src)
        ?.takeIf { it.endsWith(".gif", ignoreCase = true) } ?: return null
    val context = LocalContext.current.applicationContext
    var gif by remember(context, src) { mutableStateOf<KeyboardGif?>(null) }
    LaunchedEffect(context, src) {
        gif = withContext(Dispatchers.IO) {
            try {
                val file = themeImageFile(context, src) ?: return@withContext null
                val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) as? AnimatedImageDrawable
                    ?: return@withContext null
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                KeyboardGif(src, drawable)
            } catch (_: Exception) {
                null // 单帧 GIF 或平台解码器不支持时，保留原来的静态背景路径。
            }
        }
    }
    val player = gif ?: return null
    // 记忆型调用先无条件取值，再参与 &&：放在短路后面，条件一变 remember 槽位就错位（1.16.11 手写闪退同类）。
    val screenInteractive = rememberScreenInteractive()
    val motionAllowed = rememberSystemAllowsBackgroundMotion(true)
    val playing = running && screenInteractive && motionAllowed
    DisposableEffect(player, playing) {
        if (playing) player.start()
        onDispose { if (playing) player.stop() }
    }
    return player
}

/** Android 9 起由系统按 GIF 的帧间隔解码，不用每帧重组键盘或另存整屏位图。 */
internal class KeyboardGif(val src: String, private val drawable: Drawable) : Drawable.Callback {
    private val animation = drawable as Animatable
    private val handler = Handler(Looper.getMainLooper())
    private val generation = mutableIntStateOf(0)

    fun start() {
        drawable.callback = this
        animation.start()
    }

    fun stop() {
        drawable.callback = null
        animation.stop()
        handler.removeCallbacksAndMessages(this)
    }

    override fun invalidateDrawable(who: Drawable) { generation.intValue++ }
    override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) {
        handler.postAtTime(what, this, time)
    }
    override fun unscheduleDrawable(who: Drawable, what: Runnable) { handler.removeCallbacks(what, this) }

    fun draw(scope: DrawScope, background: BackgroundConfig, fallback: Color, width: Float, height: Float) = with(scope) {
        if (width <= 0f || height <= 0f) return@with
        // 在绘制阶段订阅软件画布的 invalidateSelf，硬件画布的动画由 RenderThread 驱动。
        generation.intValue
        val w = drawable.intrinsicWidth.coerceAtLeast(1)
        val h = drawable.intrinsicHeight.coerceAtLeast(1)
        val frame = placeThemeImage(w.toFloat(), h.toFloat(), width, height, background.fit ?: "cover",
            background.zoom, background.alignX, background.alignY)
        drawRect(fallback, size = Size(width, height))
        clipRect(right = width, bottom = height) {
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                val save = native.save()
                try {
                    native.translate(frame.left, frame.top)
                    native.scale(frame.width / w, frame.height / h)
                    drawable.setBounds(0, 0, w, h)
                    drawable.draw(native)
                } finally { native.restoreToCount(save) }
            }
        }
    }
}
