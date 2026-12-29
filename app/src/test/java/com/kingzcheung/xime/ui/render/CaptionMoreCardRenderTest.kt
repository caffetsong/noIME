package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.FrostedGlassProfiles
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.caption.CallCaptionBar
import com.kingzcheung.xime.ui.caption.CallRoute
import com.kingzcheung.xime.ui.caption.CaptionController
import com.kingzcheung.xime.ui.caption.CaptionDisplay
import com.kingzcheung.xime.ui.caption.CaptionFontSize
import com.kingzcheung.xime.ui.caption.CaptionThemed
import com.kingzcheung.xime.ui.caption.MoreMenuCard
import com.kingzcheung.xime.ui.caption.SegmentUi
import com.kingzcheung.xime.ui.caption.SpeakerUi
import com.kingzcheung.xime.ui.keyboard.LocalFrostedGlassPreview
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the redesigned floating MoreMenuCard across themes, orientations, and states, plus
 * floating CallCaptionBar font-size comparison. Runs only when CYIME_RENDER_OUT is set.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CaptionMoreCardRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun phonePortraitPureBlackDark() = renderCard("more-card-pureblack-dark-port.png", "pure_black", dark = true, speakersOn = false)

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun phonePortraitPureBlackChinese() = renderCard("more-card-pureblack-zh-port.png", "pure_black", dark = true, speakersOn = false, chinese = true)

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun phonePortraitPureBlackDarkSpeakersOn() = renderCard("more-card-pureblack-dark-speakers.png", "pure_black", dark = true, speakersOn = true)

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun phonePortraitSoftBlueLight() = renderCard("more-card-softblue-light-port.png", "soft_blue", dark = false, speakersOn = false)

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun phoneLandscapePureBlackDark() = renderCard("more-card-phone-land.png", "pure_black", dark = true, speakersOn = false)

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w1280dp-h800dp-land-xhdpi")
    @Test fun tabletLandscapeSoftBlueDark() = renderCard("more-card-tablet-land.png", "soft_blue", dark = true, speakersOn = true)

    @Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h1050dp-port-xxhdpi")
    @Test fun floatingBarFontSizes() {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeyboardThemes.initFromConfig(context)
        context.getSharedPreferences("caption_mode", Context.MODE_PRIVATE).edit().clear().commit()
        CaptionFontSize.resetCache()
        val controller = CaptionController(context).also { c ->
            c.speakers.add(SpeakerUi(1, 1))
            c.segments.add(SegmentUi(1L, 0L).apply {
                text = "这一行字幕会跟着字号一起缩放，方便随时看清楚。"
                confirmed = true; reveal.showAll(); speakerId = 1
            })
        }
        CaptionFontSize.set(context, 0)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val level = CaptionFontSize.get(context)
            Column(
                Modifier.fillMaxWidth().background(Color(0xFF202630)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("${CaptionController.FONT_LABEL[level]} · ${CaptionController.FONT_SP[level]}sp", color = Color(0xFFB8C4D4), fontSize = 13.sp)
                CallCaptionBar(controller, CallRoute.Speaker, onDrag = {}, onClose = {}, floating = true)
            }
        }
        val strips = ArrayList<Bitmap>()
        val density = context.resources.displayMetrics.density
        for (level in CaptionController.FONT_LABEL.indices) {
            rule.runOnUiThread {
                CaptionFontSize.set(context, level)
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            }
            rule.mainClock.advanceTimeByFrame()
            rule.mainClock.advanceTimeBy(600)
            rule.waitForIdle()
            val root = rule.activity.window.decorView
            val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { root.draw(android.graphics.Canvas(full)) }
            val bandHeight = ((92 + CaptionController.FONT_SP[level] * 2.8f) * density).toInt().coerceAtMost(full.height)
            strips += Bitmap.createBitmap(full, 0, 0, full.width, bandHeight)
        }
        val totalHeight = strips.sumOf { it.height }
        val combined = Bitmap.createBitmap(strips.first().width, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(combined)
        var y = 0f
        for (strip in strips) {
            canvas.drawBitmap(strip, 0f, y, null)
            y += strip.height
        }
        File(out!!).mkdirs()
        File(out, "float-bar-font-sizes.png").outputStream().use { combined.compress(Bitmap.CompressFormat.PNG, 100, it) }
        controller.release()
    }

    private fun renderCard(filename: String, theme: String, dark: Boolean, speakersOn: Boolean, chinese: Boolean = false) {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeyboardThemes.initFromConfig(context)
        SettingsPreferences.setKeyboardTheme(context, theme)
        SettingsPreferences.setDarkMode(context, if (dark) 1 else 0)
        context.getSharedPreferences("caption_mode", Context.MODE_PRIVATE).edit()
            .clear()
            .putBoolean("optional_models_dismissed", true)
            .putBoolean("separate_speakers", speakersOn)
            .putString("display", if (speakersOn) CaptionDisplay.CHAT.key else CaptionDisplay.CONTINUOUS.key)
            .putInt("font_size", 2)
            .putBoolean("background_float", true)
            .commit()
        CaptionFontSize.resetCache()
        val controller = CaptionController(context)
        if (chinese) controller.chooseLanguage(com.kingzcheung.xime.ui.caption.CaptionLanguage.CHINESE)
        setState(controller, "status\$delegate", CaptionController.Status.Listening)
        setState(controller, "speakerModelReady\$delegate", true)
        val glassConfig = FrostedGlassConfig.defaults(dark, enabled = false)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardPalette provides resolveKeyboardPalette(theme, dark),
                LocalFrostedGlassPreview provides FrostedGlassProfiles(glassConfig, glassConfig),
            ) {
                CaptionThemed(dark) {
                    Box(Modifier.fillMaxSize().background(if (dark) Color.Black else Color(0xFFEAEEF5))) {
                        // Simulated caption text behind the dimmed scrim.
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 48.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "每次金融泡沫破裂之后，金融资本就应该逐渐退居辅助地位，让生产资本重新获得主导权，推动新技术改造实体产业。",
                                fontSize = 20.sp,
                                lineHeight = 28.sp,
                                color = if (dark) Color(0xFFD8D8D8) else Color(0xFF20242C),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = if (dark) 0.58f else 0.36f))
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            MoreMenuCard(
                                controller = controller,
                                onDismiss = {},
                                onPickLanguage = {},
                                onPickSource = {},
                                onPickModel = {},
                                onSave = {},
                                onSearch = {},
                                onNewSegment = {},
                                onExit = {},
                                modifier = Modifier.widthIn(max = 540.dp),
                            )
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { root.draw(android.graphics.Canvas(bitmap)) }
        File(out!!).mkdirs()
        File(out, filename).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        controller.release()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setState(controller: CaptionController, fieldName: String, value: T) {
        val field = CaptionController::class.java.getDeclaredField(fieldName).apply { isAccessible = true }
        (field.get(controller) as MutableState<T>).value = value
    }
}
