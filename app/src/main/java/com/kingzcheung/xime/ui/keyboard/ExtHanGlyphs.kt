package com.kingzcheung.xime.ui.keyboard

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.em
import java.util.concurrent.ConcurrentHashMap

/**
 * 手机字体没有字形的汉字，候选里优先用内置补字字体画（12-14「biang 打不出来」：词库早有 𰻝 biang，
 * 三星等手机的系统字体没有扩展 G 区，候选是方框，等于打不出）；若内置补字字体也没有（如部件拆字词典里的
 * 扩展 B–I 区生僻字），则用与单字等宽的 Unicode 码位方框兜底，避免系统空白 `.notdef` 让候选栏出现大片留白。
 *
 * - 只换真缺字形的那几个字：先看候选字体（用户选的或系统默认，含系统回退链）有没有，有就照旧，一个像素不变。
 * - 绝大多数候选没有扩展区字，[mayNeed] 直接返回 false，不查字体、不建 AnnotatedString。
 * - 字体 assets/cyime_han_ext.ttf 由 tools/fonts/build_han_ext_font.py 从遍黑体（SIL OFL 1.1）取主词库里
 *   扩展 B 区以后的字和它们的简繁对应字做成；主词库里这类字缺一个，Gradle 缺字门禁就构建失败。
 * - 兜底码位方框只换画法：AnnotatedString 原文与 UTF-16 下标不变，点击仍上屏原始 Unicode 字符，读屏与拖选偏移不受影响。
 * - 上屏以后在对方应用里怎么显示归那个应用的字体，输入法管不到。
 */
internal object ExtHanGlyphs {
    // 放在 assets 根目录：单测里 assets 在 classpath 上，多一个 fonts/ 目录会顶掉 Robolectric 自带的系统字体。
    const val FONT_ASSET = "cyime_han_ext.ttf"
    internal const val MISSING_GLYPH_INLINE_ID = "cyime-missing-hanzi"

    // 与 Compose appendInlineContent 使用同一注解标签，在不改原文与既有 SpanStyle 的前提下挂接占位。
    internal val INLINE_CONTENT_TAG: String by lazy {
        buildAnnotatedString { appendInlineContent("x", "x") }
            .getStringAnnotations(0, 1)
            .firstOrNull()?.tag ?: "androidx.compose.foundation.text.inlineContent"
    }

    /** 缺字兜底格：约一个汉字宽（1.02em 见方），避免挤压或推走后续可见候选，也不让选中胶囊缩成细条。 */
    internal val MISSING_PLACEHOLDER = Placeholder(1.02.em, 1.02.em, PlaceholderVerticalAlign.TextCenter)

    @Volatile private var assets: AssetManager? = null
    @Volatile private var family: FontFamily? = null
    @Volatile private var familyFailed = false
    @Volatile private var bundledChars: Set<Int>? = null
    @Volatile private var checkedWith: Typeface? = null
    private val lacking = ConcurrentHashMap<Int, Boolean>()

    fun initialize(assetManager: AssetManager) {
        assets = assetManager
    }

    /** 补充平面（扩展 B–J）、URO 末尾后加的字、扩展 A 区才可能缺字形；普通常用字直接跳过。 */
    fun mayNeed(text: CharSequence): Boolean {
        for (c in text) {
            if (Character.isHighSurrogate(c) || c in '\u9FA6'..'\u9FFF' || c in '\u3400'..'\u4DBF') return true
        }
        return false
    }

    internal fun isRiskyCodePoint(cp: Int): Boolean =
        cp >= 0x20000 || cp in 0x9FA6..0x9FFF || cp in 0x3400..0x4DBF

    internal data class MissingSplit(
        /** 可由内置补字字体 [FONT_ASSET] 绘制的 UTF-16 区间（相邻已合并）。 */
        val bundledRanges: List<IntRange>,
        /** 系统与内置补字字体都缺字形的单个码位 UTF-16 区间（逐字独立，供码位方框占位）。 */
        val unrenderableRanges: List<IntRange>,
    )

    /** [text] 里 [lacks] 为真的字所在的 UTF-16 区间（相邻的合成一段）。 */
    internal fun missingRanges(text: String, lacks: (Int) -> Boolean): List<IntRange> {
        val out = ArrayList<IntRange>(1)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val next = i + Character.charCount(cp)
            if (isRiskyCodePoint(cp) && lacks(cp)) {
                val last = out.lastOrNull()
                if (last != null && last.last + 1 == i) out[out.size - 1] = last.first until next else out += i until next
            }
            i = next
        }
        return out
    }

    /** 将系统缺字形的字按「内置补字字体有 / 都没有」拆成两组。 */
    internal fun splitMissing(
        text: String,
        lacks: (Int) -> Boolean,
        hasBundled: (Int) -> Boolean,
    ): MissingSplit {
        val bundled = ArrayList<IntRange>(1)
        val unrenderable = ArrayList<IntRange>(1)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val next = i + Character.charCount(cp)
            if (isRiskyCodePoint(cp) && lacks(cp)) {
                if (hasBundled(cp)) {
                    val last = bundled.lastOrNull()
                    if (last != null && last.last + 1 == i) bundled[bundled.size - 1] = last.first until next
                    else bundled += i until next
                } else {
                    unrenderable += i until next
                }
            }
            i = next
        }
        return MissingSplit(bundled, unrenderable)
    }

    private fun lacks(cp: Int): Boolean {
        val typeface = AppFonts.candidateTypeface
        if (checkedWith !== typeface) {
            lacking.clear()
            checkedWith = typeface
        }
        return lacking.getOrPut(cp) {
            runCatching { !Paint().apply { this.typeface = typeface }.hasGlyph(String(Character.toChars(cp))) }.getOrDefault(false)
        }
    }

    private fun bundledCodePoints(): Set<Int> {
        bundledChars?.let { return it }
        val manager = assets ?: return emptySet()
        val parsed = runCatching {
            manager.open(FONT_ASSET).use { parseTtfCmapCodePoints(it.readBytes()) }
        }.getOrDefault(emptySet())
        bundledChars = parsed
        return parsed
    }

    private fun hasBundled(cp: Int): Boolean = cp in bundledCodePoints()

    private fun fontFamily(): FontFamily? {
        family?.let { return it }
        if (familyFailed) return null
        val manager = assets ?: return null
        return runCatching { FontFamily(Typeface.createFromAsset(manager, FONT_ASSET)) }
            .onFailure { familyFailed = true }
            .getOrNull()?.also { family = it }
    }

    fun styled(text: String): AnnotatedString = styled(AnnotatedString(text))

    /**
     * 在 [text] 已有样式上，给缺字形的字加补字字体或码位方框占位；没有要补的原样返回。
     */
    fun styled(text: AnnotatedString): AnnotatedString {
        if (!mayNeed(text.text)) return text
        return applyMissingStyles(text, ::lacks, ::hasBundled, ::fontFamily)
    }

    internal fun applyMissingStyles(
        text: AnnotatedString,
        lacks: (Int) -> Boolean,
        hasBundled: (Int) -> Boolean,
        bundledFont: () -> FontFamily?,
    ): AnnotatedString {
        val split = splitMissing(text.text, lacks, hasBundled)
        if (split.bundledRanges.isEmpty() && split.unrenderableRanges.isEmpty()) return text
        val font = if (split.bundledRanges.isNotEmpty()) bundledFont() else null
        // 补字字体加载失败时，本应走补字字体的字符同样退回到码位方框，避免留白。
        val fallbackToBox = if (split.bundledRanges.isNotEmpty() && font == null) {
            splitMissing(text.text, lacks) { false }.unrenderableRanges
        } else {
            split.unrenderableRanges
        }
        return AnnotatedString.Builder(text).apply {
            if (font != null) {
                // 后加的样式盖过前面的 fontFamily（候选字体、展开候选里的 SpanStyle）。
                split.bundledRanges.forEach { addStyle(SpanStyle(fontFamily = font), it.first, it.last + 1) }
            }
            fallbackToBox.forEach { addStringAnnotation(INLINE_CONTENT_TAG, MISSING_GLYPH_INLINE_ID, it.first, it.last + 1) }
        }.toAnnotatedString()
    }

    /** 检查 [text] 是否含缺字占位，没有时调用方可直接传 emptyMap()，零分配。 */
    internal fun hasMissingPlaceholder(text: AnnotatedString): Boolean =
        text.getStringAnnotations(INLINE_CONTENT_TAG, 0, text.length).any { it.item == MISSING_GLYPH_INLINE_ID }

    /** 提取 [text] 中的缺字占位列表，供 [CandidateTextWidths] 与 [androidx.compose.ui.text.TextMeasurer] 准确测量宽度。 */
    internal fun placeholdersFor(text: AnnotatedString): List<AnnotatedString.Range<Placeholder>> {
        val annotations = text.getStringAnnotations(INLINE_CONTENT_TAG, 0, text.length)
        if (annotations.isEmpty()) return emptyList()
        val out = ArrayList<AnnotatedString.Range<Placeholder>>(annotations.size)
        for (a in annotations) {
            if (a.item == MISSING_GLYPH_INLINE_ID) {
                out += AnnotatedString.Range(MISSING_PLACEHOLDER, a.start, a.end)
            }
        }
        return out
    }

    /** 和 [styled] 配套传给 Text / BasicText 的 inlineContent；无缺字占位时返回空表。 */
    @Composable
    internal fun inlineContent(text: AnnotatedString, color: Color): Map<String, InlineTextContent> {
        if (!hasMissingPlaceholder(text)) return emptyMap()
        return remember(color) {
            mapOf(MISSING_GLYPH_INLINE_ID to InlineTextContent(MISSING_PLACEHOLDER) { alternateText ->
                MissingHanziGlyphBox(alternateText, color)
            })
        }
    }

    /** 将 Unicode 码位拆成两行十六进制文本（如 U+23DB0 -> "23D"/"B0"，U+9FA6 -> "9F"/"A6"）。 */
    internal fun missingHexLines(codePoint: Int): Pair<String, String> {
        val hex = codePoint.toString(16).uppercase().padStart(4, '0')
        val split = (hex.length + 1) / 2
        return hex.substring(0, split) to hex.substring(split)
    }

    /** 解析 TTF/OTF `cmap`（Format 4 与 Format 12），获取字体实际包含的全部 Unicode 码位。 */
    internal fun parseTtfCmapCodePoints(bytes: ByteArray): Set<Int> {
        if (bytes.size < 12) return emptySet()
        fun u16(off: Int): Int = ((bytes[off].toInt() and 0xFF) shl 8) or (bytes[off + 1].toInt() and 0xFF)
        fun s16(off: Int): Int = u16(off).toShort().toInt()
        fun u32(off: Int): Long =
            ((bytes[off].toLong() and 0xFF) shl 24) or
                ((bytes[off + 1].toLong() and 0xFF) shl 16) or
                ((bytes[off + 2].toLong() and 0xFF) shl 8) or
                (bytes[off + 3].toLong() and 0xFF)

        val numTables = u16(4)
        var cmapOffset = -1
        for (i in 0 until numTables) {
            val rec = 12 + i * 16
            if (rec + 16 > bytes.size) break
            if (bytes[rec] == 'c'.code.toByte() && bytes[rec + 1] == 'm'.code.toByte() &&
                bytes[rec + 2] == 'a'.code.toByte() && bytes[rec + 3] == 'p'.code.toByte()
            ) {
                val off = u32(rec + 8)
                if (off in 0 until bytes.size.toLong()) cmapOffset = off.toInt()
                break
            }
        }
        if (cmapOffset < 0 || cmapOffset + 4 > bytes.size) return emptySet()

        val numSubtables = u16(cmapOffset + 2)
        val out = HashSet<Int>(256)
        for (i in 0 until numSubtables) {
            val rec = cmapOffset + 4 + i * 8
            if (rec + 8 > bytes.size) break
            val subOffLong = cmapOffset.toLong() + u32(rec + 4)
            if (subOffLong < 0 || subOffLong + 2 > bytes.size) continue
            val pos = subOffLong.toInt()
            when (u16(pos)) {
                12 -> {
                    if (pos + 16 > bytes.size) continue
                    val numGroups = u32(pos + 12)
                    val maxGroups = ((bytes.size - (pos + 16)) / 12).toLong().coerceAtLeast(0L)
                    val count = minOf(numGroups, maxGroups).toInt()
                    for (g in 0 until count) {
                        val gOff = pos + 16 + g * 12
                        val start = u32(gOff)
                        val end = u32(gOff + 4)
                        val startGid = u32(gOff + 8)
                        if (end < start || end > 0x10FFFFL) continue
                        var cp = start
                        var gid = startGid
                        while (cp <= end) {
                            if (gid != 0L) out.add(cp.toInt())
                            cp++
                            gid++
                        }
                    }
                }
                4 -> {
                    if (pos + 14 > bytes.size) continue
                    val segCount = u16(pos + 6) / 2
                    val endCodeOff = pos + 14
                    val startCodeOff = endCodeOff + segCount * 2 + 2
                    val idDeltaOff = startCodeOff + segCount * 2
                    val idRangeOff = idDeltaOff + segCount * 2
                    if (idRangeOff + segCount * 2 > bytes.size) continue
                    for (s in 0 until segCount) {
                        val end = u16(endCodeOff + s * 2)
                        val start = u16(startCodeOff + s * 2)
                        if (start == 0xFFFF && end == 0xFFFF) continue
                        if (end < start) continue
                        val delta = s16(idDeltaOff + s * 2)
                        val rangeOff = u16(idRangeOff + s * 2)
                        for (cp in start..end) {
                            val gid = if (rangeOff == 0) {
                                (cp + delta) and 0xFFFF
                            } else {
                                val gAddr = idRangeOff + s * 2 + rangeOff + (cp - start) * 2
                                if (gAddr + 2 > bytes.size) 0
                                else {
                                    val raw = u16(gAddr)
                                    if (raw == 0) 0 else (raw + delta) and 0xFFFF
                                }
                            }
                            if (gid != 0) out.add(cp)
                        }
                    }
                }
            }
        }
        return out
    }
}

/**
 * 缺字形汉字的 1em 码位方框（风格同 Unicode Hex Tofu）：细圆角框内分两行显示紧凑等宽十六进制码位，
 * 既明确提示「此处是手机字体缺少字形的汉字」，又保持与正常单字相同宽度、且相邻不同缺字可一眼区分。
 */
@Composable
private fun MissingHanziGlyphBox(alternateText: String, color: Color) {
    val cp = remember(alternateText) {
        if (alternateText.isEmpty()) 0xFFFD else alternateText.codePointAt(0)
    }
    val (topHex, bottomHex) = remember(cp) { ExtHanGlyphs.missingHexLines(cp) }
    val paint = remember(color) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
            this.color = color.copy(alpha = 0.86f).toArgb()
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(size.width, size.height)
        val inset = side * 0.07f
        val boxW = (size.width - inset * 2f).coerceAtLeast(1f)
        val boxH = (size.height - inset * 2f).coerceAtLeast(1f)
        val strokeW = (side * 0.055f).coerceAtLeast(1f)
        val radius = side * 0.14f
        drawRoundRect(
            color = color.copy(alpha = 0.05f),
            topLeft = Offset(inset, inset),
            size = Size(boxW, boxH),
            cornerRadius = CornerRadius(radius, radius),
        )
        drawRoundRect(
            color = color.copy(alpha = 0.52f),
            topLeft = Offset(inset, inset),
            size = Size(boxW, boxH),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = strokeW),
        )
        val innerW = (boxW - strokeW * 2f - side * 0.10f).coerceAtLeast(1f)
        val baseTextSize = (boxH * 0.36f).coerceAtLeast(1f)
        paint.textSize = baseTextSize
        val widest = maxOf(paint.measureText(topHex), paint.measureText(bottomHex))
        if (widest > innerW) {
            paint.textSize = (baseTextSize * innerW / widest).coerceAtLeast(1f)
        }
        val fm = paint.fontMetrics
        val baselineShift = -(fm.ascent + fm.descent) / 2f
        val cx = size.width / 2f
        val topCenterY = inset + boxH * 0.31f
        val bottomCenterY = inset + boxH * 0.71f
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawText(topHex, cx, topCenterY + baselineShift, paint)
            canvas.nativeCanvas.drawText(bottomHex, cx, bottomCenterY + baselineShift, paint)
        }
    }
}
