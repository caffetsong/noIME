package com.kingzcheung.xime.ui.render

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.settings.CustomImageVeilSlider
import com.kingzcheung.xime.ui.theme.CustomImageTheme
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageVeilSliderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun bothSlidersCanReturnToDefaultWithoutChangingTheOther() {
        val context = rule.activity
        KeyboardThemes.initFromConfig(context)
        CustomImageTheme.setVeil(context, false, 0.55f)
        CustomImageTheme.setVeil(context, true, 0.80f)
        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                Surface { Column {
                    CustomImageVeilSlider(false) {}
                    CustomImageVeilSlider(true) {}
                } }
            }
        }
        fun restore(label: String, target: Float) {
            rule.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.SetProgress) { it(target) }
            rule.waitForIdle()
        }
        restore("浅色遮罩", 0.301f)
        rule.onNodeWithText("30%").assertExists()
        assertEquals(0.30f, CustomImageTheme.veil(context, false), 0.0001f)
        assertEquals(0.80f, CustomImageTheme.veil(context, true), 0.0001f)
        restore("深色遮罩", 0.701f)
        rule.onNodeWithText("70%").assertExists()
        assertEquals(0.70f, CustomImageTheme.veil(context, true), 0.0001f)
        System.getenv("CYIME_RENDER_OUT")?.let { dir ->
            val root = context.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(Canvas(bitmap)) }
            File(dir, "veil-72.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
