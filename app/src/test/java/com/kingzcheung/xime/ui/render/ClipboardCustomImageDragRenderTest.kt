package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.BackgroundConfig
import com.kingzcheung.xime.settings.BackgroundMotionEffect
import com.kingzcheung.xime.settings.BackgroundMotionSpeed
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.ui.keyboard.KeyboardBackgroundMotionLayer
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.theme.BackgroundImageSlot
import com.kingzcheung.xime.ui.theme.KeyboardBackdropHost
import com.kingzcheung.xime.ui.theme.KeyboardBackgroundMotion
import com.kingzcheung.xime.ui.theme.LocalSharedKeyboardBackdrop
import com.kingzcheung.xime.ui.theme.clearThemeImageCachesForTest
import com.kingzcheung.xime.ui.theme.keyboardBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

/**
 * 复现并验证一加 Ace 3 Pro（ColorOS 16 / 1.16.13）反馈的两个核心问题：
 * 1. 自定义图片背景（毛玻璃开/关、动态背景开/关）在剪贴板向上拖动及松手瞬间不得出现全盘闪白或纹理重建；
 * 2. 拖动过程中依赖 liveBackdropHeightDp 与 layout 阶段驱动高度，不触发子内容反复重组。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w420dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardCustomImageDragRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun writeCustomBgFile(context: Context, name: String, topColor: Int, bottomColor: Int): String {
        val dir = File(SchemaManager.getRimeDir(context), "themes").apply { mkdirs() }
        val file = File(dir, name)
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 640f, 480f, topColor, bottomColor, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 640f, 480f, paint)
        // 叠几道高对比彩带，确保渲染截图能直观分辨拉伸、裁切与闪白。
        paint.shader = null
        paint.color = 0xFFE63946.toInt()
        canvas.drawRect(0f, 200f, 640f, 260f, paint)
        paint.color = 0xFF2A9D8F.toInt()
        canvas.drawCircle(320f, 240f, 110f, paint)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
        return "themes/$name"
    }

    private fun captureRootBitmap(): Bitmap {
        lateinit var out: Bitmap
        rule.runOnIdle {
            val content = rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            val view = content.getChildAt(0) ?: content
            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(out))
        }
        return out
    }

    private fun captureImmediateBitmap(): Bitmap {
        lateinit var out: Bitmap
        rule.runOnUiThread {
            val content = rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            val view = content.getChildAt(0) ?: content
            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(out))
        }
        return out
    }

    private fun saveRenderPng(bitmap: Bitmap, fileName: String) {
        val outDir = File("C:/Users/Administrator/.gemini/antigravity/brain/24a68ec7-9b97-47f1-b4b2-7c370df26d9b/clipboard_drag_renders")
        outDir.mkdirs()
        File(outDir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun fractionNearWhite(bitmap: Bitmap, topY: Int, bottomY: Int): Float {
        val y0 = topY.coerceIn(0, bitmap.height - 1)
        val y1 = bottomY.coerceIn(y0 + 1, bitmap.height)
        var white = 0
        var total = 0
        for (y in y0 until y1 step 4) {
            for (x in 8 until bitmap.width - 8 step 4) {
                val p = bitmap.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (r > 235 && g > 235 && b > 235) white++
                total++
            }
        }
        return if (total == 0) 0f else white.toFloat() / total
    }

    @Test fun customImageGlassDragAndReleaseHasZeroWhiteFlashAndZeroDragRecomposition() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearThemeImageCachesForTest()
        val src = writeCustomBgFile(context, "custom-keyboard-bg-drag-test.jpg", 0xFF1D3557.toInt(), 0xFF457B9D.toInt())
        val bg = BackgroundConfig(
            type = "image",
            src = src,
            fit = "cover",
            overlayAlpha = 0.25f,
            overlayColor = 0xFFFFFFL,
        )
        val glass = FrostedGlassConfig(enabled = true, blurRadiusDp = 12f, backgroundOpacity = 0.25f, keyOpacity = 0.35f)
        val lightFallback = Color(0xFFF5F6F8)

        var liveHeightDp by mutableFloatStateOf(260f)
        var settledHeightDp by mutableIntStateOf(260)
        var inMotion by mutableStateOf(false)
        var observedBackdropImage: ImageBitmap? = null
        var innerRecomposeCount = 0

        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = glass),
            ) {
                Box(Modifier.fillMaxSize().background(Color(0xFF111111))) {
                    KeyboardBackdropHost(
                        enabled = true,
                        background = bg,
                        isDark = false,
                        fallback = lightFallback,
                        glass = glass,
                        backdropHeight = settledHeightDp.dp,
                        clipboardInMotion = inMotion,
                        liveBackdropHeightDp = { liveHeightDp },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val shared = LocalSharedKeyboardBackdrop.current
                        SideEffect { observedBackdropImage = shared?.image }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .layout { measurable, constraints ->
                                    val h = (liveHeightDp * density).roundToInt().coerceIn(0, constraints.maxHeight)
                                    val p = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                                    layout(p.width, h) { p.placeRelative(0, 0) }
                                }
                                .align(Alignment.BottomCenter)
                                .keyboardBackground(bg, isDark = false, fallbackColor = lightFallback, frostedGlass = glass)
                        ) {
                            SideEffect { innerRecomposeCount++ }
                            Text(
                                text = "剪贴板 · 自定义图片 + 毛玻璃",
                                color = Color.White,
                                fontSize = 14.sp,
                                modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                            )
                        }
                    }
                }
            }
        }

        rule.waitUntil(timeoutMillis = 5_000) {
            rule.waitForIdle()
            observedBackdropImage != null
        }
        val imageBeforeDrag = observedBackdropImage
        assertNotNull("初始自定义图片底图必须就绪", imageBeforeDrag)
        val collapsedBmp = captureRootBitmap()
        saveRenderPng(collapsedBmp, "custom-glass-1-collapsed.png")
        assertTrue(
            "收起态不得露出大片浅白兜底",
            fractionNearWhite(collapsedBmp, collapsedBmp.height - 220, collapsedBmp.height - 20) < 0.05f,
        )

        // 进入拖动并连续更新 5 帧实时高度：子内容重组次数必须严格保持不变，且底图实例不变。
        inMotion = true
        rule.waitForIdle()
        val countAtDragStart = innerRecomposeCount
        for (h in listOf(310f, 360f, 420f, 470f, 520f)) {
            liveHeightDp = h
            rule.waitForIdle()
        }
        assertEquals("拖动过程不得触发子内容重组", countAtDragStart, innerRecomposeCount)
        assertSame("拖动中应持续复用同一张持久底图实例", imageBeforeDrag, observedBackdropImage)
        val midDragBmp = captureRootBitmap()
        saveRenderPng(midDragBmp, "custom-glass-2-dragging.png")
        assertTrue(
            "拖动中展开区域不得闪白",
            fractionNearWhite(midDragBmp, midDragBmp.height - 480, midDragBmp.height - 20) < 0.05f,
        )

        // 模拟松手瞬间：settledHeightDp 更新、inMotion 切为 false。
        settledHeightDp = 520
        inMotion = false
        rule.waitForIdle()
        assertSame("松手瞬间不得替换为新位图实例", imageBeforeDrag, observedBackdropImage)
        val releasedBmp = captureRootBitmap()
        saveRenderPng(releasedBmp, "custom-glass-3-released.png")
        assertTrue(
            "松手瞬间不得出现整片闪白",
            fractionNearWhite(releasedBmp, releasedBmp.height - 480, releasedBmp.height - 20) < 0.05f,
        )
    }

    @Test fun motionLayerNeverFlashesWhiteOnDragReleaseOrSlideSwitch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearThemeImageCachesForTest()
        val slide1 = writeCustomBgFile(context, "custom-keyboard-bg-motion-1.jpg", 0xFF0B3954.toInt(), 0xFF087E8B.toInt())
        val slide2 = writeCustomBgFile(context, "custom-keyboard-bg-motion-2.jpg", 0xFF3C096C.toInt(), 0xFF7B2CBF.toInt())
        val glass = FrostedGlassConfig(enabled = true, blurRadiusDp = 10f, backgroundOpacity = 0.25f, keyOpacity = 0.35f)
        val lightFallback = Color(0xFFF5F6F8)

        var activeSrc by mutableStateOf(slide1)
        var liveHeightDp by mutableFloatStateOf(260f)
        var settledHeightDp by mutableIntStateOf(260)
        var inMotion by mutableStateOf(false)
        val slotRef = arrayOfNulls<BackgroundImageSlot>(1)

        rule.setContent {
            val bg = BackgroundConfig(type = "image", src = activeSrc, fit = "cover", overlayAlpha = 0.2f, overlayColor = 0xFFFFFFL)
            val motion = remember { KeyboardBackgroundMotion(BackgroundMotionEffect.CYCLE, BackgroundMotionSpeed.NORMAL.shotMs) }
            val slot = remember { BackgroundImageSlot().also { slotRef[0] = it } }
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = glass),
            ) {
                Box(Modifier.fillMaxSize().background(lightFallback)) {
                    KeyboardBackdropHost(
                        enabled = true,
                        background = bg,
                        isDark = false,
                        fallback = lightFallback,
                        glass = glass,
                        backdropHeight = settledHeightDp.dp,
                        clipboardInMotion = inMotion,
                        motion = motion,
                        liveBackdropHeightDp = { liveHeightDp },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .layout { measurable, constraints ->
                                    val h = (liveHeightDp * density).roundToInt().coerceIn(0, constraints.maxHeight)
                                    val p = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                                    layout(p.width, h) { p.placeRelative(0, 0) }
                                }
                                .align(Alignment.BottomCenter)
                                .keyboardBackground(bg, isDark = false, fallbackColor = lightFallback, frostedGlass = glass, imageSlot = slot)
                        ) {
                            KeyboardBackgroundMotionLayer(slot, motion, splitGap = null, glass = true)
                            Text("动态背景 + 剪贴板松手", color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }

        rule.waitUntil(timeoutMillis = 5_000) {
            rule.waitForIdle()
            slotRef[0]?.draw != null
        }

        inMotion = true
        liveHeightDp = 500f
        rule.waitForIdle()
        settledHeightDp = 500
        inMotion = false
        rule.waitForIdle()

        val slot = requireNotNull(slotRef[0])
        assertEquals("剪贴板拖动松手后动态背景 fade 必须保持 1f", 1f, slot.fade.floatValue, 0f)
        assertEquals("剪贴板拖动松手不得触发换图淡入", 0, slot.fadeToken)
        val afterReleaseBmp = captureRootBitmap()
        saveRenderPng(afterReleaseBmp, "custom-motion-4-released.png")
        assertTrue(
            "动态背景剪贴板松手不得出现整片白屏",
            fractionNearWhite(afterReleaseBmp, afterReleaseBmp.height - 460, afterReleaseBmp.height - 20) < 0.05f,
        )

        // 真正轮播切换第二张图：即使在淡入起始帧（fade == 0），底层 previousDraw 必须立刻垫底，不闪白。
        activeSrc = slide2
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.waitForIdle()
            slot.fadeToken >= 1
        }
        val duringSlideFadeBmp = captureRootBitmap()
        assertTrue(
            "轮播换图首帧也不得闪白",
            fractionNearWhite(duringSlideFadeBmp, duringSlideFadeBmp.height - 460, duringSlideFadeBmp.height - 20) < 0.05f,
        )
    }

    @Test fun nonGlassCustomImageRemountHitsMemoryCacheSynchronouslyWithNoWhiteFrame() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearThemeImageCachesForTest()
        val src = writeCustomBgFile(context, "custom-keyboard-bg-noglass.jpg", 0xFF1B4332.toInt(), 0xFF2D6A4F.toInt())
        val bg = BackgroundConfig(type = "image", src = src, fit = "cover", overlayAlpha = 0.2f, overlayColor = 0xFFFFFFL)
        val noGlass = FrostedGlassConfig(enabled = false)
        val lightFallback = Color(0xFFF5F6F8)
        var show by mutableStateOf(true)

        rule.setContent {
            CompositionLocalProvider(LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = noGlass)) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (show) {
                        Box(
                            Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                                .layout { measurable, constraints ->
                                    val h = (420f * density).roundToInt().coerceIn(0, constraints.maxHeight)
                                    val p = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                                    layout(p.width, h) { p.placeRelative(0, 0) }
                                }
                                .keyboardBackground(bg, isDark = false, fallbackColor = lightFallback, frostedGlass = noGlass)
                        )
                    }
                }
            }
        }

        // 等待首次解码入缓存
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.waitForIdle()
            val bmp = captureRootBitmap()
            fractionNearWhite(bmp, bmp.height - 380, bmp.height - 20) < 0.05f
        }

        // 卸载再重新挂载：首帧即命中内存缓存，不得先闪一帧浅白 fallback。
        show = false
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        show = true
        rule.mainClock.advanceTimeByFrame()
        val firstFrameBmp = captureImmediateBitmap()
        rule.mainClock.autoAdvance = true
        assertTrue(
            "非毛玻璃自定义图片重建首帧必须命中内存缓存，不得闪白",
            fractionNearWhite(firstFrameBmp, firstFrameBmp.height - 380, firstFrameBmp.height - 20) < 0.05f,
        )
    }
}
