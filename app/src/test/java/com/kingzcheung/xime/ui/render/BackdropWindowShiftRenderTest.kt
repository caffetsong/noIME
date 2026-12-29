package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.keyboard.ToolbarButtonItem
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.CandidateBar
import com.kingzcheung.xime.ui.keyboard.CandidateBarCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidateBarState
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.theme.KeyboardBackdropHost
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.LocalMaterialPalette
import com.kingzcheung.xime.ui.theme.MaterialPalette
import com.kingzcheung.xime.ui.theme.TransparentGlassTheme
import com.kingzcheung.xime.ui.theme.keyboardBackground
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * 浏览器全屏视频切换后挂小窗呼出键盘、再点语音键（#1154，以及同源 #639/#955/#1055/#1064）：
 * 状态栏显隐或横屏侧边避让变化会让输入法窗口上沿/左沿伸缩，但键盘容器自身宽高不变，
 * AndroidComposeView 不重发外层 KeyboardBackdropHost 的 onGloballyPositioned；
 * 随后点语音键等切换内层面板触发局部重排时，顶部工具栏、底部与右侧均不得退回纯黑/纯白兜底色。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w640dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackdropWindowShiftRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun windowInsetShiftFollowedByVoiceToggleKeepsGradientAcrossToolbarBottomAndRight() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeysConfigHelper.loadConfig(context)
        KeyboardThemes.initFromConfig(context)
        AppFonts.initialize(context)

        var dark by mutableStateOf(true)
        var voiceMode by mutableStateOf(false)
        val cardInRoot = mutableStateOf<Rect?>(null)

        val kbWidthPx = 560
        val kbHeightPx = 240
        val statusShiftPx = 40
        val sideShiftPx = 36

        rule.setContent {
            val themeId = TransparentGlassTheme.ID
            val scheme = KeyboardThemes.getRenderingScheme(themeId)
            val palette = resolveKeyboardPalette(themeId, dark)
            val glass = FrostedGlassConfig(
                enabled = true,
                blurRadiusDp = 0f,
                backgroundOpacity = 0.97f,
                keyOpacity = if (dark) 0.73f else 0.5f,
                lightPanelCustom = true,
            )
            CompositionLocalProvider(
                LocalKeyboardPalette provides palette,
                LocalMaterialPalette provides MaterialPalette(palette.background, palette.accent),
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = glass),
            ) {
                KeyboardBackdropHost(
                    enabled = true,
                    background = scheme.keyboardBackground,
                    isDark = dark,
                    fallback = palette.background,
                    glass = glass,
                    backdropHeight = kbHeightPx.dp,
                    modifier = Modifier.fillMaxSize(),
                    fixedCard = cardInRoot,
                    fixedCardInRoot = true,
                ) {
                    Column(
                        Modifier.fillMaxSize()
                            .onGloballyPositioned { cardInRoot.value = it.boundsInRoot() }
                            .keyboardBackground(scheme.keyboardBackground, dark, palette.background, glass)
                    ) {
                        CandidateBar(
                            state = CandidateBarState.Idle,
                            toolbarActions = ToolbarButton.DEFAULT_VISIBLE.take(5).map {
                                ToolbarAction(ToolbarButtonItem.Builtin(it)) {}
                            },
                            visuals = CandidateBarVisuals(
                                backgroundColor = palette.background,
                                textColor = palette.candidateText,
                                dividerColor = Color.Transparent,
                                accentColor = palette.accent,
                                selectedTextColor = palette.selectedText,
                                isDarkTheme = dark,
                            ),
                            callbacks = CandidateBarCallbacks(onCandidateSelect = {}),
                            showPreeditPreview = false,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                        )
                        if (voiceMode) {
                            Box(
                                Modifier.fillMaxSize().padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("正在聆听…", color = palette.text, fontSize = 15.sp)
                            }
                        } else {
                            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                                repeat(3) { row ->
                                    Row(Modifier.weight(1f).fillMaxWidth().padding(vertical = 3.dp)) {
                                        repeat(8) { col ->
                                            Box(
                                                Modifier.weight(1f).height(36.dp).padding(horizontal = 3.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(palette.key.copy(alpha = 0.45f)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text("${('A' + row * 8 + col)}", color = palette.text, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
            }
        }

        // 把 Activity content 里的 ComposeView 固定为 560x240 并像输入法 mInputFrame 一样摆在窗口底部，
        // 后续只移动它在父窗口内的 leftMargin / topMargin，不改 ComposeView 自身宽高。
        lateinit var contentParent: ViewGroup
        lateinit var composeChild: android.view.View
        rule.runOnIdle {
            contentParent = rule.activity.findViewById(android.R.id.content)
            composeChild = contentParent.getChildAt(0)
            composeChild.layoutParams = FrameLayout.LayoutParams(kbWidthPx, kbHeightPx, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = sideShiftPx
                topMargin = 160
            }
            contentParent.requestLayout()
        }

        fun settleAndCapture(): Bitmap {
            rule.waitForIdle()
            Thread.sleep(450)
            rule.waitForIdle()
            val out = Bitmap.createBitmap(kbWidthPx, kbHeightPx, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { composeChild.draw(Canvas(out)) }
            return out
        }

        // 第 1 帧：全屏视频状态（无状态栏，mInputFrame 在窗口 top=160, left=36）完成首帧测量与背景图渲染。
        val initialDark = settleAndCapture()

        // 第 2 步（#1154 复现链）：退出全屏挂小窗，输入法窗口上沿缩进 statusShiftPx（top: 160 -> 120）
        // 且左侧避让缩进 sideShiftPx（left: 36 -> 0），ComposeView 自身宽高 560x240 不变；紧接着点击语音键触发内层重排。
        rule.runOnIdle {
            val lp = composeChild.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = 160 - statusShiftPx
            lp.leftMargin = 0
            composeChild.layoutParams = lp
            voiceMode = true
        }
        val afterShrinkAndVoice = settleAndCapture()

        // 再点一次语音键退回字母键盘：工具栏顶上 40px 与右侧 36px 仍须与初始渐变一致，不能出现纯黑条。
        rule.runOnIdle { voiceMode = false }
        val afterReturnToKeys = settleAndCapture()

        // 反向（#1055 浅色模式进入全屏：窗口上沿外扩 +statusShiftPx，top: 120 -> 200，再切语音触发内层重排）：
        // 键盘底部 40px 不能退回浅色纯白兜底条。
        rule.runOnIdle { dark = false }
        val initialLight = settleAndCapture()
        rule.runOnIdle {
            val lp = composeChild.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = 160 + statusShiftPx
            composeChild.layoutParams = lp
            voiceMode = true
        }
        val afterGrowLight = settleAndCapture()

        System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotEmpty() }?.let { dir ->
            File(dir).mkdirs()
            val sheet = Bitmap.createBitmap(kbWidthPx * 2 + 24, kbHeightPx * 2 + 24, Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            c.drawColor(0xFF181A20.toInt())
            c.drawBitmap(initialDark, 6f, 6f, null)
            c.drawBitmap(afterReturnToKeys, (kbWidthPx + 18).toFloat(), 6f, null)
            c.drawBitmap(initialLight, 6f, (kbHeightPx + 18).toFloat(), null)
            c.drawBitmap(afterGrowLight, (kbWidthPx + 18).toFloat(), (kbHeightPx + 18).toFloat(), null)
            File(dir, "backdrop-window-shift.png").outputStream().use {
                sheet.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }

        for (bmp in listOf(afterShrinkAndVoice, afterReturnToKeys)) {
            assertTrue(
                "窗口上沿收缩并点语音后，工具栏像素偏离原渐变: diff=${maxChannelDiff(initialDark.getPixel(4, 10), bmp.getPixel(4, 10))}",
                maxChannelDiff(initialDark.getPixel(4, 10), bmp.getPixel(4, 10)) <= 3,
            )
            assertTrue(
                "工具栏与键区交界处出现黑线断层: diff=${maxChannelDiff(bmp.getPixel(4, 38), bmp.getPixel(4, 46))}",
                maxChannelDiff(bmp.getPixel(4, 38), bmp.getPixel(4, 46)) <= 8,
            )
            assertTrue(
                "窗口左沿变化后，键盘右侧出现黑边断层: diff=${maxChannelDiff(initialDark.getPixel(kbWidthPx - 3, 120), bmp.getPixel(kbWidthPx - 3, 120))}",
                maxChannelDiff(initialDark.getPixel(kbWidthPx - 3, 120), bmp.getPixel(kbWidthPx - 3, 120)) <= 3,
            )
        }
        assertTrue(
            "浅色模式窗口上沿外扩并点语音后，键盘底部出现白条断层: diff=${maxChannelDiff(initialLight.getPixel(4, kbHeightPx - 10), afterGrowLight.getPixel(4, kbHeightPx - 10))}",
            maxChannelDiff(initialLight.getPixel(4, kbHeightPx - 10), afterGrowLight.getPixel(4, kbHeightPx - 10)) <= 3,
        )
    }

    private fun maxChannelDiff(a: Int, b: Int): Int = maxOf(
        abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)),
        abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)),
        abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)),
    )
}
