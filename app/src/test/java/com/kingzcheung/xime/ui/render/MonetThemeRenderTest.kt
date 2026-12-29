package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.theme.DynamicThemes
import com.kingzcheung.xime.ui.theme.KeyboardColorScheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w440dp-h920dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MonetThemeRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun renderWallpaperPalettesLightAndDark() {
        val cases = listOf(
            "酒红壁纸 #792D34" to DynamicThemes.pickWallpaperSeed(0xFF792D34.toInt(), 0xFF5B3E7D.toInt(), null),
            "深紫壁纸 #5B3E7D" to DynamicThemes.pickWallpaperSeed(0xFF5B3E7D.toInt(), null, null),
            "森林绿壁纸 #2E7D32" to DynamicThemes.pickWallpaperSeed(0xFF2E7D32.toInt(), null, null),
            "纯黑壁纸 #000000" to DynamicThemes.pickWallpaperSeed(0xFF000000.toInt(), null, null),
        )
        rule.setContent {
            Column(
                Modifier
                    .width(420.dp)
                    .background(Color(0xFFF5F5F5))
                    .padding(10.dp)
                    .testTag("monet-sheet"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                cases.forEach { (label, seed) ->
                    val (light, dark) = DynamicThemes.schemesFromSeed(seed)
                    val theme = DynamicThemes.fromMaterialSchemes(light, dark)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.width(14.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(Color(seed.argb)))
                            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF202020))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MiniKeyboardSample(theme, dark = false, Modifier.weight(1f))
                            MiniKeyboardSample(theme, dark = true, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val out = System.getenv("CYIME_RENDER_OUT") ?: return
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        val bounds = rule.onNodeWithTag("monet-sheet", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        File(out).mkdirs()
        File(out, "monet-wallpapers-comparison.png").outputStream().use {
            Bitmap.createBitmap(bitmap, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}

@Composable
private fun MiniKeyboardSample(theme: KeyboardColorScheme, dark: Boolean, modifier: Modifier) {
    val bg = if (dark) theme.keyboardBgDark else theme.keyboardBgLight
    val keyBg = if (dark) theme.keyBgDark else theme.keyBgLight
    val keyText = if (dark) theme.keyTextColorDark else theme.keyTextColorLight
    val specialBg = if (dark) theme.specialKeyDark else theme.specialKeyLight
    val specialText = if (dark) Color.White else (theme.specialKeyTextColorLight ?: theme.keyTextColorLight)
    val enterBg = if (dark) (theme.enterKeyDark ?: specialBg) else (theme.enterKeyLight ?: specialBg)
    val candSelected = if (dark) theme.candidateSelectedTextColorDark else theme.candidateSelectedTextColorLight
    val candNormal = if (dark) theme.candidateTextColorDark else theme.candidateTextColorLight
    MaterialTheme(colorScheme = (if (dark) theme.materialDark else theme.materialLight) ?: MaterialTheme.colorScheme) {
        Column(
            modifier
                .clip(RoundedCornerShape(10.dp))
                .background(bg)
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("莫奈", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = candSelected)
                Text("取色", fontSize = 11.sp, color = candNormal)
                Text("配色", fontSize = 11.sp, color = candNormal)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf("Q", "W", "E", "R", "T", "Y").forEach { k ->
                    Box(
                        Modifier.weight(1f).height(22.dp).clip(RoundedCornerShape(5.dp)).background(keyBg),
                        contentAlignment = Alignment.Center,
                    ) { Text(k, fontSize = 10.sp, color = keyText) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(
                    Modifier.weight(1.3f).height(22.dp).clip(RoundedCornerShape(5.dp)).background(specialBg),
                    contentAlignment = Alignment.Center,
                ) { Text("123", fontSize = 9.sp, color = specialText) }
                Box(
                    Modifier.weight(2.4f).height(22.dp).clip(RoundedCornerShape(5.dp)).background(keyBg),
                    contentAlignment = Alignment.Center,
                ) { Text("空格", fontSize = 9.sp, color = keyText) }
                Box(
                    Modifier.weight(1.1f).height(22.dp).clip(RoundedCornerShape(5.dp)).background(specialBg),
                    contentAlignment = Alignment.Center,
                ) { Text("⌫", fontSize = 9.sp, color = specialText) }
                Box(
                    Modifier.weight(1.3f).height(22.dp).clip(RoundedCornerShape(5.dp)).background(enterBg),
                    contentAlignment = Alignment.Center,
                ) { Text("↵", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = specialText) }
            }
        }
    }
}
