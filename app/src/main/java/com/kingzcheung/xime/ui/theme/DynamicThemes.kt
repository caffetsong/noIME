package com.kingzcheung.xime.ui.theme

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.content.Context
import android.provider.Settings
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.SchemeMonochrome
import com.google.android.material.color.utilities.SchemeTonalSpot
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.util.FileLogger
import kotlin.math.max
import kotlin.math.min

/**
 * 莫奈取色（Material You 动态配色，Android 12+）：
 *
 * 1. 当系统莫奈调色板已开启时（原生 Pixel/AOSP、或三星「调色板」已开、或系统已下发
 *    `theme_customization_overlay_packages` 莫奈叠加层），直接读取 Jetpack Compose Material 3 的
 *    [dynamicLightColorScheme] / [dynamicDarkColorScheme]：
 *    - Android 14+ 自动走系统语义 token（`system_surface_container_*`、`system_primary_*`、
 *      `system_secondary_container_*` 等），完整跟随系统选定的莫奈风格与对比度。
 *    - Android 12–13 严格对齐五组 system_accent/neutral 阶梯色。
 * 2. 当系统未启用莫奈调色板时（典型场景：三星 One UI 默认关闭「调色板」`wallpapertheme_state=0`，
 *    此时 `android.R.color.system_accent1_*` 停留在静态默认蓝、完全不跟壁纸变），
 *    免权限读取 `WallpaperManager.getWallpaperColors(FLAG_SYSTEM)` 的真实壁纸主色，
 *    通过 Google 官方 Material Color Utilities HCT 算法（[SchemeTonalSpot]；纯黑白/低彩度壁纸走
 *    [SchemeMonochrome]）生成与原生 Android 莫奈一致的浅/深两套完整 Material 3 色板。
 * 3. 键盘与设置页共用同一套浅/深 Material 3 [ColorScheme]，不再经过手写 HSL 色相偏移，
 *    也不再向深色功能键混入写死的冷蓝灰 `#30343C`。
 */
object DynamicThemes {
    private const val TAG = "DynamicThemes"

    /** 内置动态配色方案的 id；xime.custom.yaml 里 style.color_scheme 也可以写 dynamic。 */
    const val THEME_ID = "dynamic"

    /** 配色方案列表里的名字（用户的叫法）。 */
    const val NAME = "莫奈取色"

    /** HCT 彩度低于此阈值视为黑白/中性壁纸，改用 SchemeMonochrome 避免给纯黑壁纸硬配蓝色。 */
    private const val MONOCHROME_CHROMA_THRESHOLD = 14.0

    /** 动态配色仅在 Android 12+ 可用。 */
    fun isSupported(): Boolean = AndroidPlatform.dynamicColor

    internal data class DynamicSignature(
        val systemMonetActive: Boolean,
        val lightPrimary: Color,
        val darkPrimary: Color,
        val lightBg: Color,
        val darkBg: Color,
        val lightSpecial: Color,
        val darkSpecial: Color,
    )

    internal enum class PaletteSource { SYSTEM_MONET, WALLPAPER_HCT, SYSTEM_FALLBACK }

    internal data class ResolvedSchemes(
        val light: ColorScheme,
        val dark: ColorScheme,
        val source: PaletteSource,
        val seedHex: String? = null,
    )

    internal data class WallpaperSeed(val argb: Int, val monochrome: Boolean)

    /**
     * 判断系统当前是否真的启用了莫奈调色板叠加层。
     * 三星 One UI 默认关闭「壁纸和样式 › 调色板」（`wallpapertheme_state == 0`），此时
     * `system_accent1_*` 是写死的默认蓝色而非壁纸色；除非另有第三方莫奈叠加层
     * （如 `theme_customization_overlay_packages` 里的 `system_palette`/`accent_color`），
     * 否则返回 false 以改由真实壁纸提色。
     */
    internal fun isSystemMonetActive(
        overlayPackagesJson: String?,
        samsungWallpaperThemeState: Int,
    ): Boolean {
        if (!overlayPackagesJson.isNullOrBlank()) {
            val hasExplicitMonet = overlayPackagesJson.contains("system_palette") ||
                overlayPackagesJson.contains("accent_color") ||
                overlayPackagesJson.contains("theme_style")
            if (hasExplicitMonet) return true
        }
        if (samsungWallpaperThemeState == 1) return true
        if (samsungWallpaperThemeState == 0) return false
        return true
    }

    internal fun isSystemMonetActive(context: Context): Boolean {
        val resolver = context.contentResolver
        val overlays = runCatching {
            Settings.Secure.getString(resolver, "theme_customization_overlay_packages")
        }.getOrNull()
        val samsungState = runCatching {
            Settings.System.getInt(resolver, "wallpapertheme_state", -1)
        }.getOrDefault(-1)
        return isSystemMonetActive(overlays, samsungState)
    }

    /**
     * 从壁纸返回的主/辅/第三色中挑选最能代表壁纸的种子色。
     * 主色若为纯黑/纯白而辅色有明显彩度（如深黑夜空配彩色主体），取首个有彩度的颜色；
     * 全部接近黑白灰时标记 [WallpaperSeed.monochrome] = true。
     */
    @SuppressLint("RestrictedApi")
    internal fun pickWallpaperSeed(primaryArgb: Int, secondaryArgb: Int?, tertiaryArgb: Int?): WallpaperSeed {
        val candidates = listOfNotNull(primaryArgb, secondaryArgb, tertiaryArgb)
        for (argb in candidates) {
            if (Hct.fromInt(argb).chroma >= MONOCHROME_CHROMA_THRESHOLD) {
                return WallpaperSeed(argb, monochrome = false)
            }
        }
        return WallpaperSeed(primaryArgb, monochrome = true)
    }

    /** 使用 Google Material Color Utilities HCT 算法从种子色生成完整的浅/深 Material 3 色板。 */
    @SuppressLint("RestrictedApi")
    internal fun schemesFromSeed(seed: WallpaperSeed): Pair<ColorScheme, ColorScheme> {
        val hct = Hct.fromInt(seed.argb)
        val lightScheme: DynamicScheme = if (seed.monochrome) {
            SchemeMonochrome(hct, false, 0.0)
        } else {
            SchemeTonalSpot(hct, false, 0.0)
        }
        val darkScheme: DynamicScheme = if (seed.monochrome) {
            SchemeMonochrome(hct, true, 0.0)
        } else {
            SchemeTonalSpot(hct, true, 0.0)
        }
        return lightScheme.toLightColorScheme() to darkScheme.toDarkColorScheme()
    }

    /** 直接由任意浅/深 Material 3 [ColorScheme] 构建键盘配色（便于单元测试与渲染验收）。 */
    internal fun fromMaterialSchemes(
        light: ColorScheme,
        dark: ColorScheme,
        id: String = THEME_ID,
        name: String = NAME,
    ): KeyboardColorScheme {
        // 浅色底取 surfaceContainerHigh（tone 92，清晰带壁纸色相且与白色字母键保持约 1.25:1 以上对比）；
        // 若部分旧系统/单色主题下 surfaceContainerHigh 与背景同色，回退 surfaceContainer。
        val bgLight = light.surfaceContainerHigh
        val keyLight = light.surfaceContainerLowest
        // 功能键用柔和的 secondaryContainer（tone 90）；若与键盘底几乎同色则微压明度拉开层次。
        val specialLight = if (contrastRatio(light.secondaryContainer, bgLight) < 1.06f &&
            colorDistance(light.secondaryContainer, bgLight) < 0.03f
        ) {
            lerp(light.secondaryContainer, light.onSecondaryContainer, 0.08f)
        } else {
            light.secondaryContainer
        }
        val specialTextLight = light.onSecondaryContainer
        // 浅色回车图标沿用深色功能键文字色：优先选明度足够、与深字对比 >= 4.5:1 且区别于功能键的主色容器。
        val enterLight = chooseLightEnterKey(light, dark, specialLight, specialTextLight)

        // 深色底取 surfaceContainerLow（tone 10），字母键取 surfaceContainerHighest（tone 22），
        // 功能键直接用莫奈原生的 secondaryContainer（tone 30），不再混入写死的冷蓝灰。
        val bgDark = dark.surfaceContainerLow
        val keyDark = dark.surfaceContainerHighest
        val specialDark = dark.secondaryContainer
        val specialTextDark = dark.onSecondaryContainer
        // 深色回车图标沿用白色功能键文字色：确保底色偏暗且与白图标对比 >= 4.5:1。
        val enterDark = chooseDarkEnterKey(dark, specialDark)

        // 同步微调设置页 ColorScheme 的 background/surface 与键盘主表面一致，保留全部真实 M3 token。
        val syncedLight = light.copy(
            background = light.surface,
            surface = light.surface,
        )
        val syncedDark = dark.copy(
            background = dark.surface,
            surface = dark.surface,
        )

        return KeyboardColorScheme(
            id = id,
            name = if (id == THEME_ID) NAME else name,
            specialKeyLight = specialLight,
            specialKeyDark = specialDark,
            enterKeyLight = enterLight,
            enterKeyDark = enterDark,
            specialKeyTextColorLight = specialTextLight,
            specialKeyTextColorDark = specialTextDark,
            accentLight = light.primary,
            accentDark = dark.primary,
            primaryLight = light.primary,
            primaryDark = dark.primary,
            primaryContainerLight = light.primaryContainer,
            primaryContainerDark = dark.primaryContainer,
            surfaceLight = bgLight,
            surfaceDark = bgDark,
            keyboardBgLight = bgLight,
            keyboardBgDark = bgDark,
            keyBgLight = keyLight,
            keyBgDark = keyDark,
            candidateBarBgLight = bgLight,
            candidateBarBgDark = bgDark,
            keyTextColorLight = light.onSurface,
            keyTextColorDark = dark.onSurface,
            candidateTextColorLight = light.onSurfaceVariant,
            candidateTextColorDark = dark.onSurfaceVariant,
            candidateSelectedTextColorLight = light.primary,
            candidateSelectedTextColorDark = dark.primary,
            dividerColorLight = light.outlineVariant,
            dividerColorDark = dark.outlineVariant,
            isDynamic = true,
            useThemeColors = true,
            materialLight = syncedLight,
            materialDark = syncedDark,
        )
    }

    internal fun currentSignature(context: Context): DynamicSignature? {
        if (!isSupported()) return null
        val resolved = resolveMaterialSchemes(context) ?: return null
        val built = fromMaterialSchemes(resolved.light, resolved.dark)
        return DynamicSignature(
            systemMonetActive = resolved.source == PaletteSource.SYSTEM_MONET,
            lightPrimary = built.accentLight,
            darkPrimary = built.accentDark,
            lightBg = built.keyboardBgLight,
            darkBg = built.keyboardBgDark,
            lightSpecial = built.specialKeyLight,
            darkSpecial = built.specialKeyDark,
        )
    }

    internal fun signatureOf(scheme: KeyboardColorScheme, systemMonetActive: Boolean): DynamicSignature =
        DynamicSignature(
            systemMonetActive = systemMonetActive,
            lightPrimary = scheme.accentLight,
            darkPrimary = scheme.accentDark,
            lightBg = scheme.keyboardBgLight,
            darkBg = scheme.keyboardBgDark,
            lightSpecial = scheme.specialKeyLight,
            darkSpecial = scheme.specialKeyDark,
        )

    /** 兼容保留：返回浅/深主强调色。 */
    fun currentAccentColors(context: Context): Pair<Color, Color>? {
        val sig = currentSignature(context) ?: return null
        return sig.lightPrimary to sig.darkPrimary
    }

    internal fun fallback(id: String = THEME_ID, name: String = NAME) =
        SoftBlueTheme.create(id, if (id == THEME_ID) NAME else name)

    /**
     * 构建动态配色键盘主题。
     * Android 12 以下返回固定柔和蓝兼容配色，保留同一主题入口。
     */
    fun create(context: Context, id: String = THEME_ID, name: String = NAME): KeyboardColorScheme? {
        if (!isSupported()) return fallback(id, name)
        val resolved = resolveMaterialSchemes(context) ?: return fallback(id, name)
        val built = fromMaterialSchemes(resolved.light, resolved.dark, id, name)
        FileLogger.i(
            TAG,
            "create($id): source=${resolved.source} seed=${resolved.seedHex ?: "system"} " +
                "light[bg=${built.keyboardBgLight.hex()} special=${built.specialKeyLight.hex()} enter=${built.enterKeyLight?.hex()} primary=${built.accentLight.hex()}] " +
                "dark[bg=${built.keyboardBgDark.hex()} special=${built.specialKeyDark.hex()} enter=${built.enterKeyDark?.hex()} primary=${built.accentDark.hex()}]"
        )
        return built
    }

    private fun resolveMaterialSchemes(context: Context): ResolvedSchemes? {
        if (!AndroidPlatform.dynamicColor) return null
        val systemActive = isSystemMonetActive(context)
        if (systemActive) {
            readSystemDynamicSchemes(context)?.let { (l, d) ->
                return ResolvedSchemes(l, d, PaletteSource.SYSTEM_MONET)
            }
        }
        // 系统未开启莫奈调色板（如三星调色板关闭）时，直接从真实壁纸提色并用 HCT 生成莫奈色板。
        readWallpaperSeed(context)?.let { seed ->
            val (l, d) = schemesFromSeed(seed)
            return ResolvedSchemes(
                l, d, PaletteSource.WALLPAPER_HCT,
                seedHex = "#%06X${if (seed.monochrome) "(mono)" else ""}".format(seed.argb and 0xFFFFFF),
            )
        }
        // 壁纸无色板信息（如某些动态壁纸）时仍回退系统动态色，避免退成写死主题。
        readSystemDynamicSchemes(context)?.let { (l, d) ->
            return ResolvedSchemes(l, d, PaletteSource.SYSTEM_FALLBACK)
        }
        return null
    }

    private fun readSystemDynamicSchemes(context: Context): Pair<ColorScheme, ColorScheme>? {
        if (!AndroidPlatform.dynamicColor) return null
        return runCatching {
            dynamicLightColorScheme(context) to dynamicDarkColorScheme(context)
        }.getOrNull()
    }

    private fun readWallpaperSeed(context: Context): WallpaperSeed? = runCatching {
        val wm = WallpaperManager.getInstance(context)
        val colors = wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            ?: wm.getWallpaperColors(WallpaperManager.FLAG_LOCK)
            ?: return@runCatching null
        pickWallpaperSeed(
            primaryArgb = colors.primaryColor.toArgb(),
            secondaryArgb = colors.secondaryColor?.toArgb(),
            tertiaryArgb = colors.tertiaryColor?.toArgb(),
        )
    }.getOrNull()

    private fun chooseLightEnterKey(
        light: ColorScheme,
        dark: ColorScheme,
        specialLight: Color,
        iconColor: Color,
    ): Color {
        // 优先用 tone 80（dark.primary = primaryFixedDim），视觉上像 Gboard 莫奈/TonalThemes 一样突出回车，
        // 同时要求与深色图标保持 >= 4.5:1 对比度且不与浅色单色模式冲突。
        val accentTint = dark.primary
        if (accentTint.luminance() >= 0.35f &&
            contrastRatio(accentTint, iconColor) >= 4.5f &&
            colorDistance(accentTint, specialLight) >= 0.04f &&
            colorDistance(accentTint, light.surfaceContainerLowest) >= 0.05f
        ) {
            return accentTint
        }
        if (light.primaryContainer.luminance() >= 0.45f &&
            contrastRatio(light.primaryContainer, iconColor) >= 4.5f
        ) {
            return light.primaryContainer
        }
        // 单色浅色模式 primaryContainer 为深灰：回退柔和浅灰容器，确保深色图标清晰可读。
        return lerp(specialLight, light.onSurface, 0.08f)
    }

    private fun chooseDarkEnterKey(dark: ColorScheme, specialDark: Color): Color {
        val primaryCont = dark.primaryContainer
        if (primaryCont.luminance() <= 0.30f &&
            contrastRatio(primaryCont, Color.White) >= 4.5f
        ) {
            return primaryCont
        }
        // 单色深色模式 primaryContainer 偏亮：回退深灰容器，保证白色回车图标清晰可读。
        return lerp(specialDark, Color.White, 0.08f)
    }

    @SuppressLint("RestrictedApi")
    private fun DynamicScheme.toLightColorScheme(): ColorScheme = lightColorScheme(
        primary = Color(primary),
        onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer),
        onPrimaryContainer = Color(onPrimaryContainer),
        inversePrimary = Color(inversePrimary),
        secondary = Color(secondary),
        onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer),
        onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary),
        onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer),
        onTertiaryContainer = Color(onTertiaryContainer),
        background = Color(background),
        onBackground = Color(onBackground),
        surface = Color(surface),
        onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant),
        onSurfaceVariant = Color(onSurfaceVariant),
        surfaceTint = Color(surfaceTint),
        inverseSurface = Color(inverseSurface),
        inverseOnSurface = Color(inverseOnSurface),
        error = Color(error),
        onError = Color(onError),
        errorContainer = Color(errorContainer),
        onErrorContainer = Color(onErrorContainer),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
        scrim = Color(scrim),
        surfaceBright = Color(surfaceBright),
        surfaceDim = Color(surfaceDim),
        surfaceContainer = Color(surfaceContainer),
        surfaceContainerHigh = Color(surfaceContainerHigh),
        surfaceContainerHighest = Color(surfaceContainerHighest),
        surfaceContainerLow = Color(surfaceContainerLow),
        surfaceContainerLowest = Color(surfaceContainerLowest),
    )

    @SuppressLint("RestrictedApi")
    private fun DynamicScheme.toDarkColorScheme(): ColorScheme = darkColorScheme(
        primary = Color(primary),
        onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer),
        onPrimaryContainer = Color(onPrimaryContainer),
        inversePrimary = Color(inversePrimary),
        secondary = Color(secondary),
        onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer),
        onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary),
        onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer),
        onTertiaryContainer = Color(onTertiaryContainer),
        background = Color(background),
        onBackground = Color(onBackground),
        surface = Color(surface),
        onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant),
        onSurfaceVariant = Color(onSurfaceVariant),
        surfaceTint = Color(surfaceTint),
        inverseSurface = Color(inverseSurface),
        inverseOnSurface = Color(inverseOnSurface),
        error = Color(error),
        onError = Color(onError),
        errorContainer = Color(errorContainer),
        onErrorContainer = Color(onErrorContainer),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
        scrim = Color(scrim),
        surfaceBright = Color(surfaceBright),
        surfaceDim = Color(surfaceDim),
        surfaceContainer = Color(surfaceContainer),
        surfaceContainerHigh = Color(surfaceContainerHigh),
        surfaceContainerHighest = Color(surfaceContainerHighest),
        surfaceContainerLow = Color(surfaceContainerLow),
        surfaceContainerLowest = Color(surfaceContainerLowest),
    )

    internal fun contrastRatio(a: Color, b: Color): Float {
        val l1 = a.luminance()
        val l2 = b.luminance()
        return (max(l1, l2) + 0.05f) / (min(l1, l2) + 0.05f)
    }

    private fun colorDistance(a: Color, b: Color): Float {
        val dr = a.red - b.red
        val dg = a.green - b.green
        val db = a.blue - b.blue
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }

    private fun Color.hex(): String = "#%06X".format(toArgb() and 0xFFFFFF)
}
