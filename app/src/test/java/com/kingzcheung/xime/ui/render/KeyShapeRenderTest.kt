package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.TypewiseLayout
import com.kingzcheung.xime.ui.keyboard.EditKeyboardLayout
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardKeyColors
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutScreen
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState
import com.kingzcheung.xime.ui.keyboard.KeyboardView
import com.kingzcheung.xime.ui.keyboard.LocalDeleteKeyColors
import com.kingzcheung.xime.ui.keyboard.LocalEnterKeyColors
import com.kingzcheung.xime.ui.keyboard.LocalKeyCornerRadius
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardExplicitWidth
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SymbolKeyboardLayout
import com.kingzcheung.xime.ui.keyboard.legibleForTheme
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.ui.settings.KeyShapePicker
import com.kingzcheung.xime.ui.settings.ThemeKeyboardPreview
import com.kingzcheung.xime.ui.settings.VisualStylePicker
import com.kingzcheung.xime.ui.theme.FlatThemes
import com.kingzcheung.xime.ui.theme.KeyShape
import com.kingzcheung.xime.ui.theme.KeyShapes
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.LocalThemeLook
import com.kingzcheung.xime.ui.theme.ThemeLooks
import com.kingzcheung.xime.ui.theme.VisualStyle
import com.kingzcheung.xime.ui.theme.VisualStyles
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.ui.theme.keyboardBackground
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 按键形状（圆角 / 方形 / 直角）× 每个主题 × 深浅 × 玻璃开关，各出一张总图：
 * 行是 26 键、14 键、九键、Typewise、数字、常用符号、符号、编辑面板，列是三种形状。
 * 另出视觉样式 × 形状两张，和设置页的选择卡片。只在设了 CYIME_RENDER_OUT 时出图；
 * CYIME_RENDER_THEMES（逗号分隔）只画其中几个主题。每次渲染前在 progress.txt 记下组合和堆占用，卡住时看最后一行。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w420dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyShapeRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @After fun reset() {
        KeyShapes.current = KeyShape.ROUNDED
        VisualStyles.current = VisualStyle.ORIGINAL
        ThemeLooks.current = null
    }

    private val layouts = listOf("26", "14", "t9", "typewise", "num", "common", "symbol", "edit")
    private val themes = listOf("transparent_glass", "pure_black", "lavender_purple", "soft_blue", "sakura_pink",
        "sunset_gradient", "aurora_gradient", "mint_green", "cream_beige", "olivcelso_desert")

    private fun schemaFor(layout: String) = when (layout) {
        "14" -> "pinyin_14jian"
        "t9", "num" -> "t9_pinyin"
        "typewise" -> TypewiseLayout.ID
        else -> "rime_ice"
    }

    // A fresh activity per group: a stall in one group leaves the other groups' sheets, and progress.txt names it.
    @Test fun renderCoolThemes() = renderKeyShapes(themes.take(5), styles = false)
    @Test fun renderWarmThemes() = renderKeyShapes(themes.drop(5), styles = false)
    @Test fun renderVisualStyles() = renderKeyShapes(emptyList(), styles = true)
    /** 12-15 扁平主题试做：两套扁平主题自带圆角、无阴影、加粗字母。 */
    @Test fun renderFlatThemes() = renderKeyShapes(listOf(com.kingzcheung.xime.ui.theme.FlatThemes.SAGE_ID,
        com.kingzcheung.xime.ui.theme.FlatThemes.AMBER_ID), styles = false)

    private fun renderKeyShapes(group: List<String>, styles: Boolean) {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        val only = System.getenv("CYIME_RENDER_THEMES")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app); KeyboardThemes.reload(app)
        KeysConfigHelper.applyLetterLayouts()
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(app)
        val vm = KeyboardViewModel(app)
        val t9 = org.mockito.kotlin.mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        var theme by mutableStateOf("soft_blue")
        var dark by mutableStateOf(false)
        var glass by mutableStateOf(false)
        var layout by mutableStateOf("26")
        var revision by mutableStateOf(0)
        rule.setContent {
            @Suppress("UNUSED_EXPRESSION") revision
            val palette = resolveKeyboardPalette(theme, dark)
            val config = FrostedGlassConfig.defaults(dark, enabled = glass).legibleForTheme(theme, dark)
            val kbKey = KeysConfigHelper.getKeyboardKeyConfig()
            val kbShadow = KeysConfigHelper.getKeyboardShadow()
            val scheme = KeyboardThemes.getRenderingScheme(theme)
            // KeyboardView provides the key radius around every layout and overlay; do the same here.
            CompositionLocalProvider(
                LocalKeyboardExplicitWidth provides true,
                LocalKeyboardPalette provides palette,
                LocalThemeLook provides scheme.look,
                LocalEnterKeyColors provides KeyboardKeyColors(
                    KeyboardThemes.getEnterKeyColor(theme, dark),
                    KeyboardThemes.getEnterKeyTextColor(theme, dark),
                ),
                LocalDeleteKeyColors provides KeyboardKeyColors(
                    KeyboardThemes.getDeleteKeyColor(theme, dark),
                    KeyboardThemes.getDeleteKeyTextColor(theme, dark),
                ),
                LocalKeyCornerRadius provides kbKey.cornerRadius.dp,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = config),
            ) {
                MaterialTheme {
                    Box(Modifier.requiredSize(400.dp, 280.dp).testTag("shape-body")
                        // 玻璃时垫一块彩色宿主，看得出键帽透出的边。
                        .then(if (glass) Modifier.background(Brush.linearGradient(listOf(Color(0xFF2E7D32),
                            Color(0xFFF9A825), Color(0xFFC62828), Color(0xFF1565C0)))) else Modifier)
                        .keyboardBackground(KeyboardThemes.getRenderingScheme(theme).keyboardBackground, dark,
                            palette.background, config)) {
                        val schema = schemaFor(layout)
                        val ui = KeyboardUiState(currentSchemaId = schema, themeId = theme, isDarkTheme = dark)
                        val body = Modifier.requiredSize(400.dp, 280.dp)
                        when (layout) {
                            "symbol" -> SymbolKeyboardLayout(onSelect = {}, onBack = {}, backgroundColor = palette.background,
                                textColor = palette.text, accentColor = palette.accent, keyBgColor = palette.key,
                                onNumber = {}, shadowEnabled = kbShadow.enabled, shadowElevation = kbShadow.elevation.dp,
                                shadowShapeRadius = kbShadow.shapeRadius.dp, modifier = body)
                            "edit" -> EditKeyboardLayout(onAction = {}, onBack = {}, backgroundColor = palette.background,
                                textColor = palette.text, accentColor = palette.accent, keyBgColor = palette.key,
                                keyCornerRadius = kbKey.cornerRadius.dp, shadowEnabled = kbShadow.enabled,
                                shadowElevation = kbShadow.elevation.dp, shadowShapeRadius = kbShadow.shapeRadius.dp,
                                modifier = body)
                            else -> KeyboardLayoutScreen(
                                keyboardState = when (layout) {
                                    "t9" -> KeyboardLayoutState.T9Pinyin
                                    "num" -> KeyboardLayoutState.Number
                                    "common" -> KeyboardLayoutState.CommonSymbol
                                    else -> KeyboardLayoutState.Chinese
                                },
                                uiState = ui, viewModel = vm,
                                callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                                onKeyPress = {}, modifier = body, t9Controller = t9)
                        }
                    }
                }
            }
        }
        val dir = File(out!!).apply { mkdirs() }
        fun grab(tag: String): Bitmap {
            val bounds = rule.onNodeWithTag(tag, true).fetchSemanticsNode().boundsInRoot
            val root = rule.activity.window.decorView
            val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(Canvas(full)) }
            val crop = Bitmap.createBitmap(full, bounds.left.toInt().coerceAtLeast(0), bounds.top.toInt().coerceAtLeast(0),
                bounds.width.toInt().coerceAtMost(full.width), bounds.height.toInt().coerceAtMost(full.height))
            if (crop !== full) full.recycle()
            return crop
        }
        // The step about to render, so a stall names its combination.
        val progress = File(dir, "progress.txt")
        fun show(t: String, d: Boolean, g: Boolean, l: String, shape: KeyShape) {
            progress.appendText("$t ${if (d) "dark" else "light"} ${if (g) "glass" else "solid"} $l ${shape.id} " +
                "${VisualStyles.current.id} heap=${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) shr 20}MB\n")
            val s = schemaFor(l)
            KeysConfigHelper.setActiveKeyboardSchema(s)
            SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", t).commit()
            rule.runOnIdle {
                KeyShapes.current = shape
                vm.resetKeyboard(false, s); theme = t; dark = d; glass = g; layout = l; revision++
            }
            rule.waitForIdle()
        }
        for (t in group.filter { only == null || it in only }) for (d in listOf(false, true)) for (g in listOf(false, true)) {
            val sheet = Sheet(layouts, KeyShape.entries.map { it.id })
            layouts.forEachIndexed { r, l -> KeyShape.entries.forEachIndexed { c, shape ->
                show(t, d, g, l, shape); sheet.put(r, c, grab("shape-body"))
            } }
            sheet.save(File(dir, "$t-${if (d) "dark" else "light"}-${if (g) "glass" else "solid"}.png"))
        }
        // 视觉样式：键帽材质按同一半径画，换形状后描边、高光都要跟着键角走。
        if (styles) for ((t, d) in listOf("soft_blue" to false, "pure_black" to true)) {
            val looks = VisualStyle.entries
            val sheet = Sheet(looks.map { it.id }, KeyShape.entries.map { it.id })
            looks.forEachIndexed { r, style ->
                rule.runOnIdle { VisualStyles.current = style }
                KeyShape.entries.forEachIndexed { c, shape -> show(t, d, false, "26", shape); sheet.put(r, c, grab("shape-body")) }
            }
            rule.runOnIdle { VisualStyles.current = VisualStyle.ORIGINAL }
            sheet.save(File(dir, "styles-$t-${if (d) "dark" else "light"}.png"))
        }
    }

    /** 设置页「主题与外观」里视觉样式和按键形状两组卡片，浅色 / 深色，各选中一种形状。 */
    @Test fun renderShapePicker() {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app); KeyboardThemes.reload(app)
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(app)
        var theme by mutableStateOf("soft_blue")
        var dark by mutableStateOf(false)
        rule.setContent {
            val palette = resolveKeyboardPalette(theme, dark)
            CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Column(Modifier.requiredWidth(360.dp).testTag("picker-body")
                        .background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
                        VisualStylePicker(VisualStyles.current) {}
                        Box(Modifier.padding(top = 16.dp)) { KeyShapePicker(KeyShapes.current) {} }
                    }
                }
            }
        }
        val dir = File(out!!).apply { mkdirs() }
        for ((t, d) in listOf("soft_blue" to false, "pure_black" to true)) for (shape in KeyShape.entries) {
            rule.runOnIdle { KeyShapes.current = shape; theme = t; dark = d }
            rule.waitForIdle()
            val bounds = rule.onNodeWithTag("picker-body", true).fetchSemanticsNode().boundsInRoot
            val root = rule.activity.window.decorView
            val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(Canvas(full)) }
            val crop = Bitmap.createBitmap(full, bounds.left.toInt().coerceAtLeast(0), bounds.top.toInt().coerceAtLeast(0),
                bounds.width.toInt().coerceAtMost(full.width), bounds.height.toInt().coerceAtMost(full.height))
            File(dir, "picker-$t-${shape.id}.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** 设计主题完整键盘（含工具栏、候选栏、浮动拼音泡、14/26 键）与预览面板实染图输出，用于与参考图逐项并排核对。 */
    @Test fun renderDesignThemeShowcase() {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.reload(app)
        KeysConfigHelper.applyLetterLayouts()
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(app)
        val vm = KeyboardViewModel(app)
        val mockT9 = org.mockito.kotlin.mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        KeyboardViewModel::class.java.getDeclaredField("retainedT9Controller").apply {
            isAccessible = true
            set(vm, mockT9)
        }
        var themeId by mutableStateOf(FlatThemes.SAGE_ID)
        var dark by mutableStateOf(false)
        var schema by mutableStateOf("pinyin_14jian")
        var upper by mutableStateOf(true)
        var spaceZero by mutableStateOf(false)
        var composing by mutableStateOf(false)
        var previewMode by mutableStateOf(false)
        var cardGridMode by mutableStateOf(false)
        var effectPreviewMode by mutableStateOf(false)
        var rev by mutableStateOf(0)

        val candState = mutableStateOf(CandidateState())
        rule.setContent {
            @Suppress("UNUSED_EXPRESSION") rev
            val scheme = KeyboardThemes.getRenderingScheme(themeId)
            val prefs = KeyboardInputPreferences(
                frostedGlass = FrostedGlassConfig.defaults(dark, enabled = false),
                uppercaseKeyLabels = upper,
                chineseUppercaseKeyLabels = upper,
                swipeUpHints = true,
                swipeDownHints = true,
                t9SpaceSwipeUpZero = spaceZero,
                t9MergeZeroIntoEnter = spaceZero,
            )
            XimeTheme(darkTheme = dark, themeId = themeId) {
                CompositionLocalProvider(
                    LocalThemeLook provides scheme.look,
                    LocalKeyboardInputPreferences provides prefs,
                ) {
                    if (effectPreviewMode) {
                        Box(
                            Modifier
                                .requiredWidth(380.dp)
                                .testTag("design-shot")
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(14.dp),
                        ) {
                            com.kingzcheung.xime.ui.settings.KeyEffectThemedMiniPreview(
                                com.kingzcheung.xime.viewmodel.KeyEffectUiState(
                                    keyHighlightEnabled = true,
                                    keyGlowEnabled = true,
                                    keyAnimationEnabled = true,
                                    gapLight = com.kingzcheung.xime.settings.KeyGapLightConfig(enabled = true),
                                ),
                            )
                        }
                    } else if (cardGridMode) {
                        androidx.compose.foundation.layout.Row(
                            Modifier
                                .requiredWidth(380.dp)
                                .testTag("design-shot")
                                .background(Color(0xFF141418))
                                .padding(12.dp),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                        ) {
                            for (id in listOf("lavender_purple", FlatThemes.SAGE_ID, FlatThemes.AMBER_ID)) {
                                val cardTheme = KeyboardThemes.getThemeById(id)
                                com.kingzcheung.xime.ui.settings.KeyboardThemeCard(
                                    theme = cardTheme,
                                    glass = com.kingzcheung.xime.settings.FrostedGlassPreferences.readProfiles(app),
                                    isSelected = id == FlatThemes.SAGE_ID,
                                    onClick = {},
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    } else if (previewMode) {
                        Box(Modifier.requiredSize(380.dp, 240.dp).testTag("design-shot")) {
                            ThemeKeyboardPreview(scheme, isDark = dark, modifier = Modifier.requiredSize(380.dp, 240.dp))
                        }
                    } else {
                        Box(
                            Modifier
                                .requiredSize(390.dp, 290.dp)
                                .testTag("design-shot")
                                .keyboardBackground(scheme.keyboardBackground, dark, KeyboardThemes.getKeyboardBackgroundColor(themeId, dark), prefs.frostedGlass)
                        ) {
                            KeyboardView(
                                viewModel = vm,
                                state = KeyboardUiState(
                                    currentSchemaId = schema,
                                    themeId = themeId,
                                    isDarkTheme = dark,
                                    enterKeyText = "回车",
                                    keyboardWidthDp = 390,
                                    keyboardHeightDp = 290,
                                ),
                                callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                                modifier = Modifier.requiredSize(390.dp, 290.dp),
                                candidateState = candState,
                                previewLetterLayout = true,
                            )
                        }
                    }
                }
            }
        }
        val dir = File(out!!).apply { mkdirs() }
        fun capture(fileName: String) {
            rule.waitForIdle()
            val bounds = rule.onNodeWithTag("design-shot", true).fetchSemanticsNode().boundsInRoot
            val root = rule.activity.window.decorView
            val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(Canvas(full)) }
            val crop = Bitmap.createBitmap(
                full,
                bounds.left.toInt().coerceAtLeast(0),
                bounds.top.toInt().coerceAtLeast(0),
                bounds.width.toInt().coerceAtMost(full.width),
                bounds.height.toInt().coerceAtMost(full.height),
            )
            File(dir, fileName).outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (crop !== full) crop.recycle()
            full.recycle()
        }

        // 1) 柔光·鼠尾草（14 键空闲工具栏 + 26 键，浅色主验收 & 深色配套，及主题预览卡）
        KeyboardInputPreferences.read(app, false).copy(
            uppercaseKeyLabels = true,
            chineseUppercaseKeyLabels = true,
        ).save(app)
        try {
            for ((d, suffix) in listOf(false to "light", true to "dark")) {
                for ((sc, scName) in listOf("pinyin_14jian" to "14key", "rime_ice" to "26key", "t9_pinyin" to "t9")) {
                    KeysConfigHelper.setActiveKeyboardSchema(sc)
                    SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", FlatThemes.SAGE_ID).commit()
                    ThemeLooks.select(FlatThemes.SAGE_ID)
                    rule.runOnIdle {
                        effectPreviewMode = false; previewMode = false; cardGridMode = false; themeId = FlatThemes.SAGE_ID; dark = d; schema = sc; upper = true
                        composing = false; candState.value = CandidateState()
                        vm.resetKeyboard(false, sc); rev++
                    }
                    capture("sage-$suffix-$scName.png")
                }
                rule.runOnIdle { previewMode = true; cardGridMode = false; themeId = FlatThemes.SAGE_ID; dark = d; rev++ }
                capture("sage-$suffix-preview.png")
            }

            // 2) 几何·琥珀（26 键打字候选胶囊态 & 空闲态，深色主验收 & 浅色配套，及主题预览卡）
            for ((d, suffix) in listOf(true to "dark", false to "light")) {
                KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
                SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", FlatThemes.AMBER_ID).commit()
                ThemeLooks.select(FlatThemes.AMBER_ID)
                rule.runOnIdle {
                    previewMode = false; cardGridMode = false; themeId = FlatThemes.AMBER_ID; dark = d; schema = "rime_ice"; upper = true
                    candState.value = CandidateState(
                        isComposing = true,
                        inputText = "hajimi",
                        preeditText = "ha ji mi",
                        candidates = listOf("哈基米", "哈", "😄", "铪", "虾", "🦐"),
                        hasNextPage = true,
                    )
                    vm.resetKeyboard(false, "rime_ice"); rev++
                }
                capture("amber-$suffix-composing.png")
                rule.runOnIdle {
                    candState.value = CandidateState()
                    rev++
                }
                capture("amber-$suffix-idle.png")
                rule.runOnIdle { previewMode = true; cardGridMode = false; themeId = FlatThemes.AMBER_ID; dark = d; rev++ }
                capture("amber-$suffix-preview.png")
            }

            // 3) 默认小写字母模式下的实染核对（确保用户未开大写开关时几何字形与鼠尾草圆体同样成立）+ 主题卡片缩略图
            KeyboardInputPreferences.read(app, false).copy(
                uppercaseKeyLabels = false,
                chineseUppercaseKeyLabels = false,
            ).save(app)
            KeysConfigHelper.setActiveKeyboardSchema("pinyin_14jian")
            SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", FlatThemes.SAGE_ID).commit()
            ThemeLooks.select(FlatThemes.SAGE_ID)
            rule.runOnIdle {
                previewMode = false; cardGridMode = false; themeId = FlatThemes.SAGE_ID; dark = false
                schema = "pinyin_14jian"; upper = false; candState.value = CandidateState()
                vm.resetKeyboard(false, "pinyin_14jian"); rev++
            }
            capture("sage-light-14key-lowercase.png")

            KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
            SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", FlatThemes.AMBER_ID).commit()
            ThemeLooks.select(FlatThemes.AMBER_ID)
            rule.runOnIdle {
                previewMode = false; cardGridMode = false; themeId = FlatThemes.AMBER_ID; dark = true
                schema = "rime_ice"; upper = false; candState.value = CandidateState()
                vm.resetKeyboard(false, "rime_ice"); rev++
            }
            capture("amber-dark-lowercase.png")

            rule.runOnIdle {
                previewMode = false; cardGridMode = true; dark = true; rev++
            }
            capture("theme-cards-tier.png")

            // 柔光·鼠尾草九键开启「空格上滑输入 0 + 去掉 0 键回车加高」，核对胶囊空格右上角 0 不被半圆边遮挡
            KeysConfigHelper.setActiveKeyboardSchema("t9_pinyin")
            SettingsPreferences.getPrefsPublic(app).edit()
                .putString("keyboard_theme", FlatThemes.SAGE_ID)
                .putBoolean(KeyboardInputPreferences.T9_SPACE_UP_ZERO_KEY, true)
                .putBoolean(KeyboardInputPreferences.T9_MERGE_ZERO_ENTER_KEY, true)
                .commit()
            ThemeLooks.select(FlatThemes.SAGE_ID)
            rule.runOnIdle {
                effectPreviewMode = false; previewMode = false; cardGridMode = false
                themeId = FlatThemes.SAGE_ID; dark = false; schema = "t9_pinyin"; upper = true; spaceZero = true
                candState.value = CandidateState()
                vm.resetKeyboard(false, "t9_pinyin"); rev++
            }
            capture("sage-light-t9-space-zero.png")
            SettingsPreferences.getPrefsPublic(app).edit()
                .putBoolean(KeyboardInputPreferences.T9_SPACE_UP_ZERO_KEY, false)
                .putBoolean(KeyboardInputPreferences.T9_MERGE_ZERO_ENTER_KEY, false)
                .commit()
            rule.runOnIdle { spaceZero = false }

            // 柔光·鼠尾草浅色「按键效果」迷你预览：长按 W 键 240ms 捕获浅色炫光 + 圆角长按进度轮廓
            SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", FlatThemes.SAGE_ID).commit()
            ThemeLooks.select(FlatThemes.SAGE_ID)
            rule.runOnIdle {
                effectPreviewMode = true; previewMode = false; cardGridMode = false
                themeId = FlatThemes.SAGE_ID; dark = false; rev++
            }
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            val wNode = rule.onNode(hasText("W"), useUnmergedTree = true)
            wNode.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(240L)
            rule.waitForIdle()
            capture("sage-light-keyeffect-hold.png")
            wNode.performTouchInput { up() }
            rule.mainClock.advanceTimeBy(120L)
            rule.mainClock.autoAdvance = true
            rule.runOnIdle { effectPreviewMode = false; rev++ }

            // 4) 交流群反馈核对：柔和蓝 26 键角标大小 100%（默认）vs 130%（接近 Gboard 清晰大角标）
            KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
            SettingsPreferences.getPrefsPublic(app).edit().putString("keyboard_theme", "soft_blue").commit()
            ThemeLooks.select("soft_blue")
            for ((scale, label) in listOf(1.0f to "100", 1.30f to "130")) {
                KeyboardInputPreferences.read(app, false).copy(
                    uppercaseKeyLabels = false,
                    chineseUppercaseKeyLabels = false,
                ).withCornerHintScale(scale).save(app)
                rule.runOnIdle {
                    previewMode = false; cardGridMode = false; themeId = "soft_blue"; dark = false
                    schema = "rime_ice"; upper = false; candState.value = CandidateState()
                    vm.resetKeyboard(false, "rime_ice"); rev++
                }
                capture("corner-scale-$label.png")
            }
        } finally {
            KeyboardInputPreferences.read(app, false).copy(
                uppercaseKeyLabels = false,
                chineseUppercaseKeyLabels = false,
            ).withCornerHintScale(1f).save(app)
        }
    }

    /** Rows × columns of cells, drawn as they come so only one sheet is held; ASCII labels (Paint has no CJK font here). */
    private class Sheet(private val rows: List<String>, private val columns: List<String>) {
        private var out: Bitmap? = null
        private var w = 0
        private var h = 0
        private val label = 120
        private val head = 48
        private val gap = 8
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; color = android.graphics.Color.WHITE }

        fun put(row: Int, column: Int, cell: Bitmap) {
            val sheet = out ?: run {
                w = cell.width; h = cell.height
                Bitmap.createBitmap(label + columns.size * (w + gap), head + rows.size * (h + gap), Bitmap.Config.ARGB_8888).also {
                    val canvas = Canvas(it)
                    canvas.drawColor(android.graphics.Color.rgb(128, 128, 128))
                    columns.forEachIndexed { c, name -> canvas.drawText(name, (label + c * (w + gap) + 12).toFloat(), 36f, paint) }
                    rows.forEachIndexed { r, name -> canvas.drawText(name, 8f, (head + r * (h + gap) + 40).toFloat(), paint) }
                    out = it
                }
            }
            Canvas(sheet).drawBitmap(cell, (label + column * (w + gap)).toFloat(), (head + row * (h + gap)).toFloat(), null)
            cell.recycle()
        }

        fun save(file: File) {
            val sheet = out ?: return
            file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
            sheet.recycle()
        }
    }
}
