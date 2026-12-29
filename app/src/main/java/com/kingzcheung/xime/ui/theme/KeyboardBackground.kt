package com.kingzcheung.xime.ui.theme

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.BackgroundConfig
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 角度制 → 渐变起始终止点（归一化坐标 0..1）。 */
private fun angleToFractionalPoints(angleDeg: Int): Pair<Offset, Offset> {
    val rad = Math.toRadians(angleDeg.toDouble())
    val cosA = cos(rad)
    val sinA = sin(rad)
    val divisor = (abs(cosA) + abs(sinA)).coerceAtLeast(1e-10)
    return Offset(
        (0.5f - (cosA / divisor * 0.5f)).toFloat().coerceIn(0f, 1f),
        (0.5f - (sinA / divisor * 0.5f)).toFloat().coerceIn(0f, 1f),
    ) to Offset(
        (0.5f + (cosA / divisor * 0.5f)).toFloat().coerceIn(0f, 1f),
        (0.5f + (sinA / divisor * 0.5f)).toFloat().coerceIn(0f, 1f),
    )
}

/**
 * 固定键盘卡片下方连续延伸到屏幕底边的导航区高度（dp）。
 * 卡片背景与导航区共享同一块「卡片高 + 底部延伸高」整图画布，不再在底边做上下翻转镜像。
 */
val LocalKeyboardBackdropBottomExtensionDp = compositionLocalOf { 0.dp }

/** 从 BackgroundConfig 解析出像素色值，供不支持渐变/图片的场景使用。 */
fun resolveSolidColorHex(config: BackgroundConfig, isDark: Boolean): Long? {
    return when (config.type) {
        "solid", "radial_glow" -> if (isDark) config.colorDark ?: config.color else config.color
        "gradient" -> {
            val hexes = if (isDark) config.colorsDark ?: config.colors else config.colors
            hexes?.firstOrNull()
        }
        else -> null
    }
}

/** 从 BackgroundConfig 解析出 Compose Color。 */
fun resolveSolidColor(config: BackgroundConfig, isDark: Boolean): Color? {
    return resolveSolidColorHex(config, isDark)?.let { Color(0xFF000000 or it) }
}

/**
 * 解析背景最底边中心（0.5, 1.0）处的真实落点色（不含图片像素采样，图片需配合 [sampleImageBottomEdgeColor]）。
 */
fun resolveBottomEdgeColor(config: BackgroundConfig?, isDark: Boolean, fallbackColor: Color): Color {
    if (config == null) return fallbackColor.copy(alpha = 1f)
    return when (config.type) {
        "solid" -> {
            val hex = if (isDark) config.colorDark ?: config.color else config.color
            hex?.let { Color(0xFF000000 or it) } ?: fallbackColor.copy(alpha = 1f)
        }
        "radial_glow" -> {
            val baseHex = if (isDark) config.colorDark ?: config.color else config.color
            val base = baseHex?.let { Color(0xFF000000 or it) } ?: fallbackColor.copy(alpha = 1f)
            val glows = if (isDark) config.colorsDark ?: config.colors else config.colors
            val secondary = glows?.getOrNull(1)?.let { Color(0xFF000000 or it) }
                ?: glows?.firstOrNull()?.let { Color(0xFF000000 or it) }
                ?: return base
            // 底部靠近第二团光晕 (0.20, 0.78)，混入约 20% 近似底边观感。
            lerp(base, secondary, 0.2f).copy(alpha = 1f)
        }
        "gradient" -> {
            val colors = gradientColors(config, isDark) ?: return fallbackColor.copy(alpha = 1f)
            sampleLinearGradientAt(colors, config.angle ?: 0, 0.5f, 1.0f).copy(alpha = 1f)
        }
        else -> fallbackColor.copy(alpha = 1f)
    }
}

internal fun sampleLinearGradientAt(colors: List<Color>, angleDeg: Int, nx: Float, ny: Float): Color {
    if (colors.isEmpty()) return Color.Black
    if (colors.size == 1) return colors[0]
    val (start, end) = angleToFractionalPoints(angleDeg)
    val dx = end.x - start.x
    val dy = end.y - start.y
    val lenSq = (dx * dx + dy * dy).coerceAtLeast(1e-6f)
    val t = (((nx - start.x) * dx + (ny - start.y) * dy) / lenSq).coerceIn(0f, 1f)
    val scaled = t * (colors.size - 1)
    val idx = scaled.toInt().coerceAtLeast(0).coerceAtMost((colors.size - 2).coerceAtLeast(0))
    return lerp(colors[idx], colors[idx + 1], (scaled - idx).coerceIn(0f, 1f))
}

/** 叠加图片遮罩层后的不透明最终色。 */
internal fun compositeImageOverlayColor(base: Color, background: BackgroundConfig, isDark: Boolean): Color {
    val overlayAlpha = (if (isDark) background.overlayAlphaDark ?: background.overlayAlpha else background.overlayAlpha)
        ?.coerceIn(0f, 1f) ?: 0f
    if (overlayAlpha <= 0f) return base.copy(alpha = 1f)
    val overlayColor = (if (isDark) background.overlayColorDark ?: background.overlayColor
        else background.overlayColor)?.let { Color(0xFF000000 or it) } ?: Color.Black
    return lerp(base.copy(alpha = 1f), overlayColor.copy(alpha = 1f), overlayAlpha).copy(alpha = 1f)
}

/**
 * 采样图片按当前缩放/对齐裁切后，最底边 12% 区域的平均色，再叠上遮罩层。
 * 用于导航栏图标明暗与系统栏兜底色，确保深色图片在浅色系统下也保持浅色图标与深色底栏。
 */
internal fun sampleImageBottomEdgeColor(
    bitmap: android.graphics.Bitmap,
    background: BackgroundConfig,
    isDark: Boolean,
    fallbackColor: Color,
    aspectW: Float = 1080f,
    aspectH: Float = 720f,
): Color {
    val srcW = bitmap.width
    val srcH = bitmap.height
    if (srcW <= 0 || srcH <= 0) return compositeImageOverlayColor(fallbackColor, background, isDark)
    val fit = background.fit ?: "cover"
    val frame = when (fit) {
        "fill", "none" -> ThemeImageFrame(0f, 0f, aspectW, aspectH)
        else -> placeThemeImage(srcW.toFloat(), srcH.toFloat(), aspectW, aspectH, fit, background.zoom, background.alignX, background.alignY)
    }
    if (frame.width <= 0f || frame.height <= 0f) return compositeImageOverlayColor(fallbackColor, background, isDark)
    val sampleCols = 16
    val sampleRows = 4
    var sumR = 0.0
    var sumG = 0.0
    var sumB = 0.0
    var count = 0
    val fbArgb = fallbackColor.copy(alpha = 1f).toArgb()
    for (row in 0 until sampleRows) {
        val dstY = aspectH * (0.88f + 0.11f * (row + 0.5f) / sampleRows)
        val normY = (dstY - frame.top) / frame.height
        for (col in 0 until sampleCols) {
            val dstX = aspectW * ((col + 0.5f) / sampleCols)
            val normX = (dstX - frame.left) / frame.width
            val argb = if (normX in 0f..1f && normY in 0f..1f) {
                val px = (normX * (srcW - 1)).roundToInt().coerceAtLeast(0).coerceAtMost((srcW - 1).coerceAtLeast(0))
                val py = (normY * (srcH - 1)).roundToInt().coerceAtLeast(0).coerceAtMost((srcH - 1).coerceAtLeast(0))
                val raw = bitmap.getPixel(px, py)
                val a = (raw ushr 24) and 0xFF
                if (a >= 250) raw else {
                    val alpha = a / 255f
                    val r = (((raw shr 16) and 0xFF) * alpha + ((fbArgb shr 16) and 0xFF) * (1f - alpha)).roundToInt()
                    val g = (((raw shr 8) and 0xFF) * alpha + ((fbArgb shr 8) and 0xFF) * (1f - alpha)).roundToInt()
                    val b = ((raw and 0xFF) * alpha + (fbArgb and 0xFF) * (1f - alpha)).roundToInt()
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            } else fbArgb
            sumR += (argb shr 16) and 0xFF
            sumG += (argb shr 8) and 0xFF
            sumB += argb and 0xFF
            count++
        }
    }
    if (count == 0) return compositeImageOverlayColor(fallbackColor, background, isDark)
    val avg = Color(
        red = (sumR / count / 255.0).toFloat().coerceIn(0f, 1f),
        green = (sumG / count / 255.0).toFloat().coerceIn(0f, 1f),
        blue = (sumB / count / 255.0).toFloat().coerceIn(0f, 1f),
        alpha = 1f,
    )
    return compositeImageOverlayColor(avg, background, isDark)
}

private object BottomEdgeColorCache {
    private val cache = android.util.LruCache<String, Int>(8)
    @Synchronized fun get(key: String): Int? = cache.get(key)
    @Synchronized fun put(key: String, argb: Int) { cache.put(key, argb) }
    @Synchronized fun clearForTest() { cache.evictAll() }
}

/** 供窗口与导航栏读取当前背景底边最终渲染色（图片解码完成即自动刷新）。 */
@Composable
fun rememberKeyboardBottomEdgeColor(
    background: BackgroundConfig?,
    isDark: Boolean,
    fallbackColor: Color,
): Color {
    @Suppress("NAME_SHADOWING") val background = background.withCurrentSlide()
    if (background == null || background.type != "image") {
        return resolveBottomEdgeColor(background, isDark, fallbackColor)
    }
    val src = themeImageSource(background, isDark)
    if (src.isNullOrBlank()) return fallbackColor.copy(alpha = 1f)
    val loaded = rememberThemeImage(src)
    val context = LocalContext.current
    val stamp = remember(context, src) { themeImageFileStamp(context, src) }
    val overlayKey = if (isDark) "${background.overlayColorDark ?: background.overlayColor}:${background.overlayAlphaDark ?: background.overlayAlpha}"
        else "${background.overlayColor}:${background.overlayAlpha}"
    val key = "$src|$stamp|$isDark|${background.fit}|${background.zoom}|${background.alignX}|${background.alignY}|$overlayKey|${fallbackColor.toArgb()}"
    val cached = BottomEdgeColorCache.get(key)
    if (cached != null) return Color(cached)
    val still = loaded?.second?.still ?: return compositeImageOverlayColor(fallbackColor, background, isDark)
    return remember(key, still) {
        runCatching {
            val sampled = sampleImageBottomEdgeColor(still.asAndroidBitmap(), background, isDark, fallbackColor)
            BottomEdgeColorCache.put(key, sampled.toArgb())
            sampled
        }.getOrElse { compositeImageOverlayColor(fallbackColor, background, isDark) }
    }
}

/**
 * 应用 BackgroundConfig 背景到 Composable。
 *
 * - solid / gradient：直接用 [Modifier.background]
 * - image：用 [Modifier.drawWithContent] 在内容下方绘制图片
 */
@Composable
fun Modifier.keyboardBackground(
    background: BackgroundConfig?,
    isDark: Boolean,
    fallbackColor: Color = Color(0xFFE3E4E8),
    frostedGlass: FrostedGlassConfig = rememberKeyboardInputPreferences(isDark).frostedGlass,
    translucentSurface: Boolean = false,
    /**
     * 动态背景：图片交给 [BackgroundImageSlot] 那一层画（KeyboardBackgroundMotionLayer），这里只画图以外的底色。
     * 只有键盘本体传；别处不传时照原样画。
     */
    imageSlot: BackgroundImageSlot? = null,
): Modifier {
    @Suppress("NAME_SHADOWING") val background = background.withCurrentSlide()
    val bottomExtPx = with(LocalDensity.current) { LocalKeyboardBackdropBottomExtensionDp.current.toPx() }.coerceAtLeast(0f)
    if (frostedGlass.enabled) {
        return frostedGlassBackground(background, isDark, fallbackColor, frostedGlass.forBackground(background), translucentSurface, imageSlot)
    }
    if (imageSlot != null && background?.type != "image") SideEffect { imageSlot.update(null, { null }, null) }
    if (background == null) return this.then(Modifier.background(fallbackColor))

    when (background.type) {
        "solid" -> {
            val hex = if (isDark) background.colorDark ?: background.color else background.color
            val color = hex?.let { Color(0xFF000000 or it) }
            return if (color != null) this.then(Modifier.background(color))
            else this.then(Modifier.background(fallbackColor))
        }
        "radial_glow" -> {
            val baseHex = if (isDark) background.colorDark ?: background.color else background.color
            val baseColor = baseHex?.let { Color(0xFF000000 or it) } ?: fallbackColor
            val glowHexes = if (isDark) background.colorsDark ?: background.colors else background.colors
            if (glowHexes.isNullOrEmpty()) return this.then(Modifier.background(baseColor))
            val primaryGlow = Color(0xFF000000 or glowHexes[0])
            val secondaryGlow = glowHexes.getOrNull(1)?.let { Color(0xFF000000 or it) } ?: primaryGlow
            return this.then(
                Modifier.drawWithCache {
                    val fullSize = Size(size.width, size.height + bottomExtPx)
                    val r1 = (fullSize.maxDimension * 0.72f).coerceAtLeast(1f)
                    val c1 = Offset(fullSize.width * 0.82f, fullSize.height * 0.24f)
                    val brush1 = Brush.radialGradient(
                        colors = listOf(primaryGlow.copy(alpha = 0.88f), primaryGlow.copy(alpha = 0.35f), Color.Transparent),
                        center = c1,
                        radius = r1,
                    )
                    val r2 = (fullSize.maxDimension * 0.58f).coerceAtLeast(1f)
                    val c2 = Offset(fullSize.width * 0.20f, fullSize.height * 0.78f)
                    val brush2 = Brush.radialGradient(
                        colors = listOf(secondaryGlow.copy(alpha = 0.52f), Color.Transparent),
                        center = c2,
                        radius = r2,
                    )
                    onDrawWithContent {
                        clipRect {
                            drawRect(color = baseColor, size = fullSize)
                            drawRect(brush = brush1, size = fullSize)
                            drawRect(brush = brush2, size = fullSize)
                        }
                        drawContent()
                    }
                }
            )
        }
        "gradient" -> {
            val hexes = if (isDark) background.colorsDark ?: background.colors else background.colors
            if (hexes != null && hexes.size >= 2) {
                val colors = hexes.map { Color(0xFF000000 or it) }
                val (startRatio, endRatio) = angleToFractionalPoints(background.angle ?: 0)
                return this.then(
                    Modifier.drawWithContent {
                        val fullH = size.height + bottomExtPx
                        val start = Offset(size.width * startRatio.x, fullH * startRatio.y)
                        val end = Offset(size.width * endRatio.x, fullH * endRatio.y)
                        drawRect(
                            brush = Brush.linearGradient(colors, start, end),
                            size = size,
                        )
                        drawContent()
                    }
                )
            }
            return this.then(Modifier.background(fallbackColor))
        }
        "image" -> {
            val src = themeImageSource(background, isDark)
            if (src.isNullOrBlank()) {
                if (imageSlot != null) SideEffect { imageSlot.update(null, { null }, null) }
                return this.then(Modifier.background(fallbackColor))
            }

            val loaded = rememberThemeImage(src)
            val bitmap = loaded?.second
            // 轮播换图时，新图解出来之前接着画旧图：摆放、遮罩也得是旧图的，不然旧图先跳一下再换（#864）。
            val placed = remember { arrayOf<BackgroundConfig>(background) }
            if (loaded == null || loaded.first == src) placed[0] = background
            val shown = placed[0]
            if (imageSlot != null) SideEffect {
                val draw: (androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit)? = if (bitmap == null) null else ({
                    val fullH = size.height + bottomExtPx
                    clipRect {
                        drawImageBackground(bitmap, shown, fallbackColor, size.width, fullH)
                        drawImageOverlay(shown, isDark, Size(size.width, fullH))
                    }
                })
                // 按图片来源路径做逻辑身份，同一张图重排或重包时不触发 800ms 淡入置零闪白。
                imageSlot.update(if (bitmap == null) null else src, { null }, draw)
            }
            if (bitmap != null && imageSlot != null) return this
            if (bitmap != null) {
                return this.then(
                    Modifier.drawWithContent {
                        val fullH = size.height + bottomExtPx
                        clipRect {
                            drawImageBackground(bitmap, shown, fallbackColor, size.width, fullH)
                            drawImageOverlay(shown, isDark, Size(size.width, fullH))
                        }
                        drawContent()
                    }
                )
            }
            return this.then(Modifier.background(fallbackColor))
        }
        else -> return this.then(Modifier.background(fallbackColor))
    }
}

private fun themeImageSource(background: BackgroundConfig, isDark: Boolean): String? =
    if (isDark) background.srcDark ?: background.src else background.src

private class ThemeImage(val still: ImageBitmap? = null, val gif: KeyboardGif? = null)

private object ThemeImageMemoryCache {
    private val cache = android.util.LruCache<String, ImageBitmap>(3)

    fun key(context: android.content.Context, src: String, target: Int): String =
        "$src|$target|${themeImageFileStamp(context, src)}"

    @Synchronized fun get(key: String): ImageBitmap? = cache.get(key)

    @Synchronized fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }

    @Synchronized fun clearForTest() {
        cache.evictAll()
    }
}

/** 文件长度与修改时间戳；内置资源用常量标记，避免换图覆写同名文件时命中过期缓存。 */
internal fun themeImageFileStamp(context: android.content.Context, src: String): String {
    val file = themeImageFile(context, src) ?: return "asset"
    return "${file.length()}:${file.lastModified()}"
}

internal fun clearThemeImageCachesForTest() {
    ThemeImageMemoryCache.clearForTest()
    BottomEdgeColorCache.clearForTest()
    clearFrostedBackdropCachesForTest()
}

@Composable
private fun rememberThemeImage(src: String): Pair<String, ThemeImage>? {
    val gif = LocalKeyboardGif.current?.takeIf { it.src == src }
    if (gif != null) return remember(gif) { src to ThemeImage(gif = gif) }
    val context = LocalContext.current
    val target = context.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }
    val cacheKey = remember(context, src, target) { ThemeImageMemoryCache.key(context, src, target) }
    val cached = remember(cacheKey) { ThemeImageMemoryCache.get(cacheKey)?.let { src to it } }
    var decoded by remember { mutableStateOf(cached) }
    LaunchedEffect(cacheKey) {
        if (cached != null) {
            decoded = cached
            return@LaunchedEffect
        }
        decoded = try {
            withContext(Dispatchers.Default) {
                ThemeImageMemoryCache.get(cacheKey)?.let { return@withContext it }
                // 按屏幕宽度降采样：4000 px 的主题图整张解码要占几十 MB，键盘只铺满一屏宽。
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                openThemeImageStream(context, src)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target / 2) sample *= 2
                openThemeImageStream(context, src)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                }?.also { ThemeImageMemoryCache.put(cacheKey, it) }
            }
        } catch (e: Exception) { null }?.let { src to it }
    }
    val active = cached ?: decoded
    return remember(active) { active?.let { (from, image) -> from to ThemeImage(still = image) } }
}

/** 半透明遮罩（默认黑色）压住图片，提升按键与候选字对比度。 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawImageOverlay(
    background: BackgroundConfig, isDark: Boolean, area: androidx.compose.ui.geometry.Size = size,
) {
    val overlayAlpha = if (isDark) background.overlayAlphaDark ?: background.overlayAlpha else background.overlayAlpha
    if (overlayAlpha == null || overlayAlpha <= 0f) return
    val overlayColor = (if (isDark) background.overlayColorDark ?: background.overlayColor
        else background.overlayColor)?.let { Color(0xFF000000 or it) } ?: Color.Black
    drawRect(color = overlayColor.copy(alpha = overlayAlpha.coerceIn(0f, 1f)), size = area)
}

/**
 * 键盘卡片下面那条导航区的背景：接着卡片底边往下铺，而不是按这条自己的尺寸重新铺一遍。
 *
 * 各铺各的时，渐变在卡片底下从头色重新开始，图片另截中间一小块，底下那 1 厘米左右
 * 跟键盘断开，看起来像键盘悬空了（2026-10-30 用户反馈：换了渐变/图片主题后底下悬空）。
 * 渐变按卡片的同一条线性渐变延伸过去；图片没有卡片以外的部分，沿卡片底边镜像过来。
 * 两种接缝处都和卡片最后一行同色。纯色和毛玻璃（已共用一张窗口坐标背景）照旧。
 *
 * [card] 是卡片在窗口里的位置；还没量到时退回按这条自身尺寸铺。
 */
@Composable
fun Modifier.keyboardBackgroundBelowCard(
    background: BackgroundConfig?,
    isDark: Boolean,
    fallbackColor: Color,
    card: () -> Rect?,
    frostedGlass: FrostedGlassConfig = rememberKeyboardInputPreferences(isDark).frostedGlass,
    /** 「填满留空处」开着：两侧的图是卡片左右镜像，这条在两侧下面也接着镜像。 */
    filledSides: Boolean = false,
): Modifier {
    @Suppress("NAME_SHADOWING") val background = background.withCurrentSlide()
    val continued = background != null && !frostedGlass.enabled && when (background.type) {
        "gradient" -> gradientColors(background, isDark) != null
        "radial_glow" -> true
        "image" -> !themeImageSource(background, isDark).isNullOrBlank()
        else -> false
    }
    if (!continued || background == null) return keyboardBackground(background, isDark, fallbackColor, frostedGlass)
    val bitmap = if (background.type == "image") rememberThemeImage(themeImageSource(background, isDark)!!)?.second else null
    val motion = LocalKeyboardBackgroundMotion.current
    val view = LocalView.current
    val windowLoc = remember { IntArray(2) }
    var rootOrigin by remember { mutableStateOf<Offset?>(null) }
    val bottomExtPx = with(LocalDensity.current) { LocalKeyboardBackdropBottomExtensionDp.current.toPx() }.coerceAtLeast(0f)
    return onGloballyPositioned { rootOrigin = it.positionInRoot() }.drawWithContent {
        val frame = rootOrigin?.let { r ->
            val o = view.liveWindowPosition(r, windowLoc)
            card()?.takeIf { it.width > 0f && it.height > 0f }?.translate(-o.x, -o.y)
        }
        val stripExt = if (bottomExtPx > 0f) bottomExtPx else size.height
        if (background.type == "gradient") {
            val colors = gradientColors(background, isDark)!!
            // 当卡片已共享整高延伸时，导航区沿同一整高画布继续；独立调用（未设延伸）时沿卡片原有直线继续。
            val fullFrame = frame?.let {
                if (bottomExtPx > 0f) Rect(it.left, it.top, it.right, it.bottom + stripExt) else it
            }
            val (start, end) = gradientLine(background, fullFrame ?: Rect(Offset.Zero, size))
            drawRect(Brush.linearGradient(colors, start, end), size = size)
        } else if (background.type == "radial_glow") {
            val baseHex = if (isDark) background.colorDark ?: background.color else background.color
            val baseColor = baseHex?.let { Color(0xFF000000 or it) } ?: fallbackColor
            val glowHexes = if (isDark) background.colorsDark ?: background.colors else background.colors
            if (glowHexes.isNullOrEmpty() || frame == null) {
                drawRect(baseColor, size = size)
            } else {
                val primaryGlow = Color(0xFF000000 or glowHexes[0])
                val secondaryGlow = glowHexes.getOrNull(1)?.let { Color(0xFF000000 or it) } ?: primaryGlow
                val fullSize = Size(frame.width, frame.height + stripExt)
                val r1 = (fullSize.maxDimension * 0.72f).coerceAtLeast(1f)
                val c1 = Offset(fullSize.width * 0.82f, fullSize.height * 0.24f)
                val r2 = (fullSize.maxDimension * 0.58f).coerceAtLeast(1f)
                val c2 = Offset(fullSize.width * 0.20f, fullSize.height * 0.78f)
                clipRect {
                    drawRect(baseColor, size = size)
                    translate(frame.left, frame.top) {
                        drawRect(
                            Brush.radialGradient(
                                listOf(primaryGlow.copy(alpha = 0.88f), primaryGlow.copy(alpha = 0.35f), Color.Transparent),
                                center = c1, radius = r1,
                            ),
                            size = fullSize,
                        )
                        drawRect(
                            Brush.radialGradient(
                                listOf(secondaryGlow.copy(alpha = 0.52f), Color.Transparent),
                                center = c2, radius = r2,
                            ),
                            size = fullSize,
                        )
                    }
                }
            }
        } else if (frame != null && bitmap != null) {
            // 窄于整宽的固定卡片两侧没有图，先铺底边代表色。
            drawRect(fallbackColor)
            clipRect {
                // 单张连续整图从卡片顶边直铺到屏幕底边，不再沿卡片底边做上下翻转镜像。
                val fullH = frame.height + stripExt
                val transform = motion?.transform
                translate(frame.left, frame.top) {
                    drawMovingImageBackground(bitmap, background, fallbackColor, frame.width, fullH, transform)
                }
                // 「填满留空处」开启时：左右两侧只做水平镜像，竖向与主图保持连续不翻转。
                if (filledSides) for (x in listOf(frame.left, frame.right + frame.width)) {
                    translate(x, frame.top) {
                        scale(-1f, 1f, pivot = Offset.Zero) {
                            drawMovingImageBackground(bitmap, background, fallbackColor, frame.width, fullH, transform)
                        }
                    }
                }
            }
            drawImageOverlay(background, isDark)
        } else {
            drawRect(fallbackColor)
        }
        drawContent()
    }
}

/**
 * 固定卡片窄于整宽时两侧的留空（设置「填满留空处」打开时）：只在卡片那一段高度里铺满整宽。
 * 渐变沿卡片同一条线延伸；图片没有卡片以外的部分，沿卡片左右边镜像过来（和导航条沿底边镜像同一做法），
 * 接缝处和卡片边上那一列同色，两侧比卡片还宽时更远处铺主题底色；
 * 纯色和毛玻璃照卡片的画法，毛玻璃的模糊由服务把卡片那块模糊窗口放宽到整宽。
 * 只画卡片左右两块，卡片底下不画：半透明的底色和玻璃叠两层，卡片会比两侧深一截（2026-10-31 平板截图）。
 * 整条的外角（贴着屏幕边）照顶部/底部圆角设置圆，和整宽键盘一样；卡片那边的角由卡片画成直角。
 * [card] 是卡片在窗口里的位置；还没量到时什么也不画。
 */
@Composable
fun Modifier.keyboardBackgroundBesideCard(
    background: BackgroundConfig?,
    isDark: Boolean,
    fallbackColor: Color,
    card: () -> Rect?,
    frostedGlass: FrostedGlassConfig = rememberKeyboardInputPreferences(isDark).frostedGlass,
    topCorner: Dp = 0.dp,
    bottomCorner: Dp = 0.dp,
): Modifier {
    @Suppress("NAME_SHADOWING") val background = background.withCurrentSlide()
    val view = LocalView.current
    val windowLoc = remember { IntArray(2) }
    var rootOrigin by remember { mutableStateOf<Offset?>(null) }
    val gradient = background?.takeIf { !frostedGlass.enabled && it.type == "gradient" }?.let { gradientColors(it, isDark) }
    val image = !frostedGlass.enabled && background?.type == "image"
    val imageBackground = background?.takeIf { image }
    val bitmap = imageBackground?.let { themeImageSource(it, isDark) }?.takeIf { it.isNotBlank() }?.let { rememberThemeImage(it)?.second }
    val motion = LocalKeyboardBackgroundMotion.current
    fun frame(): Rect? = rootOrigin?.let { r ->
        val o = view.liveWindowPosition(r, windowLoc)
        card()?.takeIf { it.width > 0f && it.height > 0f }?.translate(-o.x, -o.y)
    }
    val band = onGloballyPositioned { rootOrigin = it.positionInRoot() }.drawWithContent {
        val f = frame() ?: return@drawWithContent
        val top = CornerRadius(topCorner.toPx())
        val bottom = CornerRadius(bottomCorner.toPx())
        val outline = Path().apply {
            addRoundRect(RoundRect(0f, f.top, size.width, f.bottom,
                topLeftCornerRadius = top, topRightCornerRadius = top,
                bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom))
        }
        clipPath(outline) {
            clipRect(f.left, f.top, f.right, f.bottom, ClipOp.Difference) {
                when {
                    gradient != null -> {
                        val (start, end) = gradientLine(background!!, f)
                        drawRect(Brush.linearGradient(gradient, start, end), size = size)
                    }
                    image -> {
                        drawRect(fallbackColor)
                        if (bitmap != null && imageBackground != null) {
                            val transform = motion?.transform
                            for (x in listOf(f.left, f.right + f.width)) {
                                translate(x, f.top) {
                                    scale(-1f, 1f, pivot = Offset.Zero) {
                                        drawMovingImageBackground(bitmap, imageBackground, fallbackColor, f.width, f.height, transform)
                                    }
                                }
                            }
                            drawImageOverlay(imageBackground, isDark)
                        }
                    }
                    else -> this@drawWithContent.drawContent()
                }
            }
        }
    }
    return if (gradient != null || image) band
        else band.keyboardBackground(background, isDark, fallbackColor, frostedGlass)
}

private fun gradientColors(background: BackgroundConfig, isDark: Boolean): List<Color>? =
    (if (isDark) background.colorsDark ?: background.colors else background.colors)
        ?.takeIf { it.size >= 2 }?.map { Color(0xFF000000 or it) }

/** 渐变在 [frame] 里的起止点（[Modifier.keyboardBackground] 按自身尺寸算的同一条线）。 */
internal fun gradientLine(background: BackgroundConfig, frame: Rect): Pair<Offset, Offset> {
    val (startRatio, endRatio) = angleToFractionalPoints(background.angle ?: 0)
    return Offset(frame.left + frame.width * startRatio.x, frame.top + frame.height * startRatio.y) to
        Offset(frame.left + frame.width * endRatio.x, frame.top + frame.height * endRatio.y)
}

/** 镜像出去的那几块：在卡片自己的坐标里按动态背景当前的样子画，裁在卡片那么大。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMovingImageBackground(
    bitmap: ThemeImage, background: BackgroundConfig, fallbackColor: Color, dstW: Float, dstH: Float,
    transform: BackgroundMotionTransform?,
) {
    if (transform == null || transform.isIdentity) { drawImageBackground(bitmap, background, fallbackColor, dstW, dstH); return }
    clipRect(right = dstW, bottom = dstH) {
        withBackgroundMotion(transform, Rect(0f, 0f, dstW, dstH)) {
            drawImageBackground(bitmap, background, fallbackColor, dstW, dstH)
        }
    }
}

/**
 * 在 DrawScope 内绘制图片背景。cover/contain/fit_width/fit_height 按 [placeThemeImage] 摆
 * （含「我的图片」调整页存下的缩放与对齐）；图片没盖满时空出的地方先铺 [fallbackColor]。
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawImageBackground(
    picture: ThemeImage,
    background: BackgroundConfig,
    fallbackColor: Color,
    dstW: Float = size.width,
    dstH: Float = size.height,
) {
    picture.gif?.let { return it.draw(this, background, fallbackColor, dstW, dstH) }
    val bitmap = picture.still ?: return
    val srcW = bitmap.width.toFloat()
    val srcH = bitmap.height.toFloat()
    if (srcW <= 0f || srcH <= 0f || dstW <= 0f || dstH <= 0f) return

    when (val fit = background.fit ?: "cover") {
        "fill" -> {
            drawImage(
                bitmap,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(dstW.roundToInt(), dstH.roundToInt()),
            )
        }
        "none" -> {
            drawImage(
                bitmap,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(srcW.roundToInt(), srcH.roundToInt()),
            )
        }
        else -> {
            val frame = placeThemeImage(srcW, srcH, dstW, dstH, fit, background.zoom, background.alignX, background.alignY)
            clipRect(right = dstW, bottom = dstH) {
                if (!frame.covers(dstW, dstH)) drawRect(fallbackColor, size = androidx.compose.ui.geometry.Size(dstW, dstH))
                drawImage(
                    bitmap,
                    dstOffset = IntOffset(frame.left.roundToInt(), frame.top.roundToInt()),
                    dstSize = IntSize(frame.width.roundToInt(), frame.height.roundToInt()),
                )
            }
        }
    }
}
