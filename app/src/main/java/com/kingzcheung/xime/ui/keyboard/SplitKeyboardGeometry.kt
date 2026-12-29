package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import com.kingzcheung.xime.ui.theme.liveWindowPosition
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp

/**
 * 分体键盘：两半贴住键盘左右两边，中间留一条缝。
 *
 * 字母仍按正常 26 键的十单位网格排列，只在每行五单位中线处插入同一宽度的缝，
 * 所以上下行之间的错位与正常键盘完全一致。
 * 缝宽用整张键盘宽度的比例保存，横竖屏各一份；未调整过时按标定键距自动给出。
 */
internal object SplitKeyboardGeometry {
    const val MIDLINE_UNITS = 5f
    const val MIN_GAP_FRACTION = 0.05f
    /** 调节中向内拉到这里开始吸合，留给动画一段可见的行程。旧设置仍按原来的范围读取。 */
    const val JOIN_GAP_FRACTION = 0.08f
    const val MAX_GAP_FRACTION = 0.6f
    /** 从多窄的缝开始拖，都要再往里拖这么多（占键盘宽）才合拢。 */
    const val JOIN_TRAVEL_FRACTION = 0.03f

    /**
     * 这次拖动拉到多窄开始合拢：一般是 [JOIN_GAP_FRACTION]；已存的缝本来就比它窄（0.05–0.08）时，
     * 从起点再往里拖 [JOIN_TRAVEL_FRACTION] 才合拢，不会一碰就合上。
     */
    fun joinAt(startFraction: Float): Float = minOf(JOIN_GAP_FRACTION, startFraction - JOIN_TRAVEL_FRACTION)
    /** 自动缝宽的范围：窄屏仍留出两拇指之间的空隙，宽屏不把两半挤成两小块。 */
    const val AUTO_MIN_GAP_FRACTION = 0.12f
    const val AUTO_MAX_GAP_FRACTION = 0.4f
    const val FALLBACK_GAP_FRACTION = 0.25f
    /** 每半至少保留的单键宽度。 */
    const val MIN_UNIT_DP = 28f
    /** 屏幕宽度不到这个值时分体太窄，自动用完整键盘；转到够宽的方向再分开（用户 11-05）。 */
    const val MIN_SCREEN_WIDTH_DP = 600
    /** 较短边不到这个值的设备算手机（Android 平板、折叠屏内屏的较短边都在 600dp 以上）。 */
    const val PHONE_MAX_SMALLEST_WIDTH_DP = 600
    /** 竖折痕离窗口中线超过窗口宽的这个比例，不当作「窗口跨在折痕两边」（三折叠只露一块、副屏）。 */
    private const val MAX_FOLD_OFFCENTER = 0.2f

    /**
     * 这块屏幕上分体能不能分开（他 12-07「竖屏禁用，除非折叠屏」与 12-10 平板竖屏纠偏）：
     * - 窗口跨在一条竖折痕两边（折叠屏展开，系统通过 FoldingFeature 报告）：分体；
     * - 其余竖屏（高不小于宽，含手机竖屏与直板平板竖屏）：不分体，自动回退完整/单手键盘与常规边界调节；
     * - 横屏（宽大于高）：屏宽够 [MIN_SCREEN_WIDTH_DP] 就分体。分体两半贴边占满屏宽，按屏宽判断。
     * 普通手机与直板平板不报物理铰链折痕；折叠屏合上用外屏时也不报，竖着都不分体。
     */
    @Suppress("UNUSED_PARAMETER")
    fun fitsScreen(screenWidthDp: Int, screenHeightDp: Int, smallestWidthDp: Int, fold: KeyboardFold?): Boolean {
        if (spansVerticalFold(fold)) return true
        if (screenHeightDp >= screenWidthDp) return false
        return screenWidthDp >= MIN_SCREEN_WIDTH_DP
    }

    /** 用系统配置和当前折痕判断（[KeyboardFoldState.fold] 只在输入法服务里有值，设置页等其他地方是 null）。 */
    fun fitsScreen(configuration: android.content.res.Configuration, fold: KeyboardFold? = KeyboardFoldState.fold): Boolean =
        fitsScreen(configuration.screenWidthDp, configuration.screenHeightDp, configuration.smallestScreenWidthDp, fold)

    /** 输入法窗口横跨一条竖折痕：折痕在窗口里面、靠近中线（左右两块屏都有键盘）。 */
    fun spansVerticalFold(fold: KeyboardFold?): Boolean {
        if (fold == null || !fold.vertical) return false
        val width = fold.windowWidth
        if (!width.isFinite() || width <= 0f) return false
        if (fold.left <= 0f || fold.right >= width) return false
        val middle = (fold.left + fold.right) / 2f
        return kotlin.math.abs(middle - width / 2f) <= width * MAX_FOLD_OFFCENTER
    }

    /** 取消键宽上限后，键区左右仍保留的外边距（与 [keyboardGridMetrics] 的 gutter 一致）。 */
    fun gutterDp(floating: Boolean, horizontalInsetDp: Float = 8f): Float {
        val policy = KeyVisualPolicy.Qwerty
        val floor = if (floating) minOf(policy.minGutter, KeyVisualPolicy.FloatingGutter) else policy.minGutter
        return maxOf(floor, horizontalInsetDp)
    }

    fun gapRange(widthDp: Float, gutterDp: Float): ClosedFloatingPointRange<Float> {
        if (!widthDp.isFinite() || widthDp <= 0f) return MIN_GAP_FRACTION..MIN_GAP_FRACTION
        val usable = (widthDp - 2f * gutterDp - 10f * MIN_UNIT_DP) / widthDp
        return MIN_GAP_FRACTION..usable.coerceIn(MIN_GAP_FRACTION, MAX_GAP_FRACTION)
    }

    /**
     * 宽 [widthDp] 的分体键盘居中铺在输入法窗口里时，竖折痕左右两块屏的宽（[FoldKeyboardGeometry.splitPanels]）；
     * 不是折叠屏内屏、键盘没铺满窗口（悬浮）时为 null，一切照旧。
     */
    fun foldPanels(widthDp: Float, fold: KeyboardFold? = KeyboardFoldState.fold): Pair<Float, Float>? {
        val current = fold ?: return null
        val left = (current.windowWidth - widthDp) / 2f
        return FoldKeyboardGeometry.splitPanels(current, left, left + widthDp)
    }

    /**
     * 拖中缝内侧边时，缝宽（两半之外的全部空余）每像素变几倍：平常两边各让一半，是 2；
     * 折叠屏两半居中在各自那块屏时，空余一半给中缝、一半给外侧留白，中缝的边只走四分之一，要 4 倍才跟手。
     */
    fun gapDragFactor(widthDp: Float, outerDp: Float? = null): Float =
        // 用户拖过外侧边（[SplitPlacement]）后两边留白固定，中缝两边各让一半，和平常一样是 2。
        if (outerDp == null && foldPanels(widthDp) != null) 4f else 2f

    /**
     * 自动缝宽：让每半的按键回到标定的实体键距；屏幕不够宽时只留最小可用缝。
     * 折叠屏内屏（[foldPanels] 不为 null）每半占较窄那块屏的 [FoldKeyboardGeometry.DEFAULT_HALF_PANEL_FRACTION]。
     */
    fun defaultGap(widthDp: Float, gutterDp: Float, pitchDp: Float?,
        panels: Pair<Float, Float>? = foldPanels(widthDp)): Float {
        val range = gapRange(widthDp, gutterDp)
        if (panels != null) return FoldKeyboardGeometry.defaultGap(widthDp, gutterDp, panels)
            .coerceIn(range.start, range.endInclusive)
        val wanted = if (pitchDp == null || !pitchDp.isFinite() || pitchDp <= 0f) FALLBACK_GAP_FRACTION
            else (widthDp - 2f * gutterDp - 10f * pitchDp) / widthDp
        return wanted.coerceIn(AUTO_MIN_GAP_FRACTION, AUTO_MAX_GAP_FRACTION)
            .coerceIn(range.start, range.endInclusive)
    }

    fun resolvedGap(saved: Float?, widthDp: Float, gutterDp: Float, pitchDp: Float?,
        panels: Pair<Float, Float>? = foldPanels(widthDp)): Float {
        val range = gapRange(widthDp, gutterDp)
        return saved?.takeIf { it.isFinite() && it > 0f }?.coerceIn(range.start, range.endInclusive)
            ?: defaultGap(widthDp, gutterDp, pitchDp, panels)
    }

    /** 键区（去掉外边距后）留给按键的宽度比例。 */
    fun keyWidthFraction(widthDp: Float, gapFraction: Float, gutterDp: Float): Float {
        val body = (widthDp - 2f * gutterDp).coerceAtLeast(1f)
        return ((body - gapFraction * widthDp) / body).coerceIn(0.1f, 1f)
    }

    /**
     * 一行左半的按键个数：键中心落在五单位中线左侧（含中线）的留在左边。
     * 标准错位下即 qwert|yuiop、asdfg|hjkl、zxcv|bnm，每个键只出现一次。
     */
    fun leftCount(keys: List<String>, startUnits: Float, weighted: Boolean, widths: List<Float>? = null): Int {
        var x = startUnits
        var count = 0
        for ((index, key) in keys.withIndex()) {
            // 自定义布局调过键宽时按实际宽度找中线，分体缝才落在手指实际的分界上。
            val w = widths?.getOrNull(index) ?: if (weighted) key.length.toFloat() else 1f
            if (x + w / 2f > MIDLINE_UNITS + 0.001f) break
            count++
            x += w
        }
        return count
    }

    /**
     * 14 键分体：跨过中线的双字母键拆成两个单字母键（ty→t、y），左右手与 26 键一致。
     * 拆出的单键按精确字母输入；总宽不变，错位与列宽不受影响。
     */
    fun splitStraddlingPairs(keys: List<String>, startUnits: Float): List<String> {
        var x = startUnits
        return keys.flatMap { key ->
            val start = x
            x += key.length
            if (key.length == 2 && start < MIDLINE_UNITS - 0.001f && x > MIDLINE_UNITS + 0.001f)
                listOf(key.take(1), key.drop(1)) else listOf(key)
        }
    }

    /**
     * 分体「右半边也放 G」（设置，默认关）：中排是 a s d f g | h j k l 时，右半开头再放一个 G，
     * 右半外边距 [endInset] 与左半保持对称，h j k l 留在原位，补上的 G 对称探入中缝（中缝收窄一个键宽）。
     * 只认 26 键这一种中排（九个单字母键、左五右四、第五个是 g）：14 键、注音、自定义十键中排、不分体一律原样。
     * 缝窄到放不下一个键时也原样。尺寸都是 dp 数值。
     */
    fun homeRowWithRightG(
        keys: List<String>,
        splitAt: Int,
        enabled: Boolean,
        gap: Float,
        endInset: Float,
        unitWidth: Float,
    ): SplitHomeRow {
        val plain = SplitHomeRow(keys, -1, gap, endInset)
        if (!enabled || splitAt != 5 || keys.size != 9 || keys.any { it.length != 1 } ||
            !keys[4].equals("g", ignoreCase = true)) return plain
        val narrowed = gap - unitWidth
        if (!narrowed.isFinite() || narrowed < 0f) return plain
        return SplitHomeRow(keys.take(splitAt) + keys[4] + keys.drop(splitAt), splitAt, narrowed, endInset)
    }

    /** 底排在空格键内部分开：左侧空格补足到中线，其余归右侧。[leftFixed] 是空格左边各键的总宽。 */
    /**
     * 两半靠中缝那侧的圆角半径：和卡片外侧四角同一圆角。上角只在中缝通到卡片顶边（工具栏／候选栏也分到两侧）时有，
     * 栏是整条时两半挂在栏下面，那里是内角，保持直角；下角跟卡片底角（悬浮四角圆，固定看「底部圆角」）。
     * 圆角放在两半上，不碰中缝本身的宽度；缝太矮放不下时两角平分高度。返回 (上角, 下角)。
     */
    fun innerCornerRadii(
        radius: Float,
        roundedTop: Boolean,
        roundedBottom: Boolean,
        reachesTop: Boolean,
        holeHeight: Float,
    ): Pair<Float, Float> {
        if (!radius.isFinite() || radius <= 0f || !holeHeight.isFinite() || holeHeight <= 0f) return 0f to 0f
        val top = if (roundedTop && reachesTop) radius else 0f
        val bottom = if (roundedBottom) radius else 0f
        val scale = if (top + bottom > holeHeight) holeHeight / (top + bottom) else 1f
        return top * scale to bottom * scale
    }

    fun spaceSplit(
        bottom: QwertyBottomRowWeights,
        space: Float = bottom.space,
        leftFixed: Float = bottom.mode * 2f + bottom.punctuation,
    ): Pair<Float, Float> {
        val left = (bottom.total / 2f - leftFixed).coerceIn(space * 0.2f, space * 0.8f)
        return left to space - left
    }
}

/** 中排实际排出的键：[keys] 含补上的 G，[mirrorIndex] 是它的位置（-1 没补），[gap]、[endInset] 为这一行的缝宽和行尾留白（dp）。 */
internal data class SplitHomeRow(val keys: List<String>, val mirrorIndex: Int, val gap: Float, val endInset: Float)

/**
 * 分体中缝的实际位置（窗口像素坐标），由每行的缝占位上报。
 * 键盘背景挖空、触摸区让给宿主、玻璃模糊避开中缝，三处共用这一份测量。
 */
@Stable
internal class SplitKeyboardGap {
    private val rows = mutableStateMapOf<Int, Rect>()
    private var areaTop by mutableFloatStateOf(Float.NaN)
    /** 工具栏／候选栏也分到两侧时，中缝从栏顶开始；NaN 表示栏仍是整条。 */
    private var barTop by mutableFloatStateOf(Float.NaN)
    /** 底部快捷按钮与滑动区共用的整行高度，单位 px。中缝只能让出这行上方的触摸。 */
    private var footerHeightPx by mutableFloatStateOf(0f)
    /** 面板、候选展开等盖住字母键盘时，中缝不能再挖空它们。 */
    var exposed by mutableStateOf(true)
        private set
    var onChanged: (() -> Unit)? = null

    fun reportRow(row: Int, bounds: Rect?) {
        val next = bounds?.takeIf { it.width > 0f && it.height > 0f }
        if (rows[row] == next) return
        if (next == null) rows.remove(row) else rows[row] = next
        onChanged?.invoke()
    }

    /** 只在吸合起点取一次，之后图层移动不会反过来改变这次的裁切范围。 */
    fun joinRows(origin: Offset): List<Rect> =
        rows.values.sortedBy { it.top }.map { it.translate(-origin) }

    fun reportBarTop(top: Float?) {
        val next = top ?: Float.NaN
        if (barTop == next || (barTop.isNaN() && next.isNaN())) return
        barTop = next
        onChanged?.invoke()
    }

    /** 输入法窗口上沿/左沿伸缩（如状态栏显隐）而键盘未重排时，同步平移已记下的窗口坐标。 */
    fun shiftWindowOrigin(dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        var changed = false
        if (rows.isNotEmpty()) {
            val shifted = rows.mapValues { (_, r) -> r.translate(dx, dy) }
            rows.clear()
            rows.putAll(shifted)
            changed = true
        }
        if (!areaTop.isNaN() && dy != 0f) {
            areaTop += dy
            changed = true
        }
        if (!barTop.isNaN() && dy != 0f) {
            barTop += dy
            changed = true
        }
        outerX?.let { (l, r) ->
            if (dx != 0f) {
                outerX = (l + dx) to (r + dx)
                changed = true
            }
        }
        if (changed) onChanged?.invoke()
    }

    fun updateFooterHeight(heightPx: Float) {
        if (footerHeightPx == heightPx) return
        footerHeightPx = heightPx
        onChanged?.invoke()
    }

    /** 中缝左右边（窗口横坐标）；没有分体或被面板盖住时为 null。 */
    fun gapX(): Pair<Float, Float>? {
        if (!exposed || rows.isEmpty()) return null
        val left = rows.values.maxOf { it.left }
        val right = rows.values.minOf { it.right }
        return if (right - left < 1f) null else left to right
    }

    /**
     * 各行缝量到的公共左右边（窗口横坐标），不管中缝此刻挖不挖、填不填。调节界面打开时中缝算被盖住、
     * 开了「填满留空处」时中缝被填上，[hole] 都是 null，但两半的内侧边还在那里，调节框的两条竖线要落在它上面
     * （12-07 折叠屏内屏视频：竖线按居中估算画在了按键里面）。
     */
    fun rowEdgesX(): Pair<Float, Float>? {
        if (rows.isEmpty()) return null
        val left = rows.values.maxOf { it.left }
        val right = rows.values.minOf { it.right }
        return if (right - left < 1f) null else left to right
    }

    /**
     * 正在挖中缝（[cutout] 不为空）：挖法是用 Clear 清掉键盘自己画的底色，键盘外层必须是一张单独的离屏图，
     * 否则会连窗口里垫在下面的东西一起清掉。只读状态，可在 graphicsLayer 块里读。
     */
    val cutsKeyboard: Boolean get() = !filled && gapX() != null

    fun reportAreaTop(top: Float) {
        if (areaTop == top) return
        areaTop = top
        onChanged?.invoke()
    }

    /**
     * 键盘里盖在整块键盘上、要点的层（长按候选的卡、无痕确认、加载词库、文字没上屏的提示）开着的个数。
     * 开着时中缝照样画、照样看得见后面的应用，但触摸不再让给应用：卡片居中，横屏分体时正好落在中缝里，
     * 点上去全给了后面的应用，删不掉也关不掉（12-01 群友平板横屏截图）。只在主线程改、读。
     */
    private var touchCovers = 0

    fun coverTouches() {
        touchCovers++
        onChanged?.invoke()
    }

    fun releaseTouches() {
        if (touchCovers == 0) return
        touchCovers--
        onChanged?.invoke()
    }

    /** 触摸要让给应用的中缝；有要点的层盖着时为 null（画法和玻璃仍按 [hole]）。 */
    fun touchHole(bottom: Float): Rect? = if (touchCovers > 0) null else hole(bottom)

    fun updateExposed(value: Boolean) {
        if (exposed == value) return
        exposed = value
        onChanged?.invoke()
    }

    /**
     * 两半最外侧的边（窗口横坐标 px）：两半外侧留白（折叠屏居中在折痕两边、用户拖过外侧边）时才有，平常为 null（两半贴着键盘边）。
     * 候选栏／工具栏整行按它让开两边（[splitBarOuterInsets]），不把图标、候选排进留白里。
     */
    var outerX by mutableStateOf<Pair<Float, Float>?>(null)
        private set
    /** 最后写 [outerX] 的那份键盘（26 键／九键分体）；别的键盘退场时不能把它的值清掉。 */
    private var outerOwner: Any? = null

    fun updateOuter(owner: Any, value: Pair<Float, Float>?) {
        outerOwner = owner
        if (outerX == value) return
        outerX = value
    }

    fun releaseOuter(owner: Any) {
        if (outerOwner !== owner) return
        outerOwner = null
        outerX = null
    }

    /** 卡片外侧圆角（像素）和上下两角是否圆；两半靠中缝的那侧照这个画圆角（GitHub #78）。 */
    private var cornerRadius by mutableFloatStateOf(0f)
    private var cornerTop by mutableStateOf(false)
    private var cornerBottom by mutableStateOf(false)

    fun updateCorners(radiusPx: Float, roundedTop: Boolean, roundedBottom: Boolean) {
        if (cornerRadius == radiusPx && cornerTop == roundedTop && cornerBottom == roundedBottom) return
        cornerRadius = radiusPx
        cornerTop = roundedTop
        cornerBottom = roundedBottom
        onChanged?.invoke()
    }

    /**
     * 要清掉的形状（窗口坐标）：中缝矩形，加上两半靠中缝四个角圆角外的那一小块。
     * 没有圆角时就是 [hole] 本身。触摸区仍按 [hole] 的矩形让出，角上那几个像素不影响按键。
     */
    fun cutoutCornerRadii(bottom: Float): Pair<Float, Float>? {
        val hole = hole(bottom) ?: return null
        return SplitKeyboardGeometry.innerCornerRadii(cornerRadius, cornerTop, cornerBottom,
            reachesTop = !barTop.isNaN(), holeHeight = hole.height)
    }

    fun cutout(bottom: Float): Path? {
        val hole = hole(bottom) ?: return null
        val (rt, rb) = cutoutCornerRadii(bottom) ?: (0f to 0f)
        return Path().apply {
            val l = hole.left; val r = hole.right; val t = hole.top; val b = hole.bottom
            moveTo(l - rt, t)
            lineTo(r + rt, t)
            if (rt > 0f) arcTo(Rect(r, t, r + 2f * rt, t + 2f * rt), 270f, -90f, false)
            lineTo(r, b - rb)
            if (rb > 0f) arcTo(Rect(r, b - 2f * rb, r + 2f * rb, b), 180f, -90f, false)
            lineTo(l - rb, b)
            if (rb > 0f) arcTo(Rect(l - 2f * rb, b - 2f * rb, l, b), 90f, -90f, false)
            lineTo(l, t + rt)
            if (rt > 0f) arcTo(Rect(l - 2f * rt, t, l, t + 2f * rt), 0f, -90f, false)
            close()
        }
    }

    /** 中缝用键盘底色填满：仍分两侧排布，但不挖空、不让出触摸、玻璃整块。 */
    var filled by mutableStateOf(false)
        private set

    fun updateFilled(value: Boolean) {
        if (filled == value) return
        filled = value
        onChanged?.invoke()
    }

    /**
     * 中缝矩形：各行缝的公共部分，两半因此是两块矩形面板（键在面板内照常错位）。
     * 上沿补到键区顶边，下沿补到整宽底栏上沿；没有底栏时延伸至卡片底边 [bottom]。
     */
    fun hole(bottom: Float): Rect? {
        if (!exposed || filled || rows.isEmpty()) return null
        val all = rows.values
        val left = all.maxOf { it.left }
        val right = all.minOf { it.right }
        if (right - left < 1f) return null
        val top = all.minOf { it.top }.let { if (areaTop.isNaN()) it else minOf(it, areaTop) }
            .let { if (barTop.isNaN()) it else minOf(it, barTop) }
        // 刚打开底栏时各行可能仍是上一帧的坐标，也不能把底栏的触摸交给后方应用。
        val end = if (footerHeightPx > 0f) bottom - footerHeightPx else maxOf(all.maxOf { it.bottom }, bottom)
        return if (end > top) Rect(left, top, right, end) else null
    }
}

internal val LocalSplitKeyboardGap = staticCompositionLocalOf<SplitKeyboardGap?> { null }

/** 放在要点的覆盖层里：它在的时候中缝不让出触摸（见 [SplitKeyboardGap.touchHole]）。 */
@Composable
internal fun SplitGapTouchCover() {
    val gap = LocalSplitKeyboardGap.current ?: return
    DisposableEffect(gap) {
        gap.coverTouches()
        onDispose { gap.releaseTouches() }
    }
}

/** 调节会话中的缝宽预览；null 表示沿用已保存值。 */
internal val LocalSplitGapPreview = staticCompositionLocalOf<MutableState<Float?>?> { null }

/** 调节会话中的外侧边预览（dp）；null 表示沿用已保存值，负数表示「重置」回自动。 */
internal val LocalSplitOuterPreview = staticCompositionLocalOf<MutableState<Float?>?> { null }

/** 现在生效的外侧边设置（dp，见 [SplitPlacement]）：调节中先用预览值；null 为自动（平常贴边，折叠屏居中在折痕两边）。 */
internal fun splitOuterSetting(preview: Float?, saved: Float?): Float? =
    if (preview != null) preview.takeIf { it >= 0f } else saved

/** 每行插入的缝；row 0 带旧测试标签，其余按行号区分。 */
@Composable
internal fun SplitGapSpacer(row: Int, width: Dp) {
    val gap = LocalSplitKeyboardGap.current
    if (gap != null) DisposableEffect(gap, row) { onDispose { gap.reportRow(row, null) } }
    Spacer(Modifier.width(width).fillMaxHeight()
        .testTag(if (row == 0) "split-keyboard-gap" else "split-keyboard-gap:$row")
        .then(if (gap != null) Modifier.onGloballyPositioned { gap.reportRow(row, it.boundsInWindow()) } else Modifier))
}

/**
 * 在背景之后、按键之前清掉中缝像素，让宿主内容透出来。
 * 只清背景层：按键气泡、长按候选越过中缝时照常绘制。
 */
@Composable
internal fun Modifier.splitGapCutout(gap: SplitKeyboardGap?): Modifier {
    if (gap == null) return this
    val view = LocalView.current
    val windowLoc = remember(gap) { IntArray(2) }
    var rootOrigin by remember(gap) { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { rootOrigin = it.positionInRoot() }.drawBehind {
        val origin = view.liveWindowPosition(rootOrigin, windowLoc)
        val cutout = gap.cutout(origin.y + size.height) ?: return@drawBehind
        cutout.translate(Offset(-origin.x, -origin.y))
        drawPath(cutout, Color.Transparent, blendMode = BlendMode.Clear)
    }
}

/** 标定的实体键距（dp）；读不到屏幕物理尺寸时为 null。 */
@Composable
internal fun rememberCalibratedKeyPitchDp(): Float? {
    val context = LocalContext.current
    val display = LocalView.current.display
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current.density
    return remember(context, display, configuration, density) {
        keyboardPhysicalMetrics(context, display, density)?.dpFromMillimeters(CALIBRATED_QWERTY_PITCH_MM)
    }
}

/**
 * 只按中缝的横向范围裁掉本节点（含背景与子内容）；用于分到两侧的工具栏和候选栏。
 * 给了 [gap] 且键盘在挖中缝时按同一形状裁，两半靠中缝的上角和键盘一样是圆的。
 */
internal fun Modifier.clipSplitGapColumn(
    gapWindowX: Pair<Float, Float>?,
    gap: SplitKeyboardGap? = null,
    topInsetPx: Float = 0f,
    origin: () -> Offset,
): Modifier =
    if (gapWindowX == null) this else drawWithContent {
        val o = origin()
        val cutout = gap?.cutout(o.y + size.height)
        if (cutout != null) {
            cutout.translate(Offset(-o.x, -o.y))
            clipPath(cutout, ClipOp.Difference) { this@drawWithContent.drawContent() }
        } else clipRect(gapWindowX.first - o.x, topInsetPx, gapWindowX.second - o.x, size.height, ClipOp.Difference) {
            this@drawWithContent.drawContent()
        }
    }

/**
 * 把一行内容分到中缝两侧：[left] 占中缝左边的宽度，[right] 从中缝右边开始到行尾。
 * 两侧宽度以 dp 传给内容，便于各自排布。
 */
@Composable
internal fun SplitGapRow(
    gapWindowX: Pair<Float, Float>,
    modifier: Modifier = Modifier,
    /** 两半最外侧的边（窗口横坐标，[SplitKeyboardGap.outerX]）；给了就只排在两半上面，外侧留白空着。 */
    outerWindowX: Pair<Float, Float>? = LocalSplitKeyboardGap.current?.outerX,
    left: @Composable (leftWidth: Dp, rightWidth: Dp) -> Unit,
    right: @Composable (leftWidth: Dp, rightWidth: Dp) -> Unit,
) {
    val view = LocalView.current
    val windowLoc = remember { IntArray(2) }
    var rootOriginX by remember { mutableFloatStateOf(Float.NaN) }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.onGloballyPositioned { rootOriginX = it.positionInRoot().x }) {
        val originX = if (rootOriginX.isNaN()) Float.NaN else view.liveWindowPosition(Offset(rootOriginX, 0f), windowLoc).x
        val density = LocalDensity.current.density
        val width = constraints.maxWidth.toFloat()
        val leftPx = if (originX.isNaN()) width / 2f else (gapWindowX.first - originX).coerceIn(0f, width)
        val rightStart = if (originX.isNaN()) width / 2f else (gapWindowX.second - originX).coerceIn(leftPx, width)
        val leftStart = if (originX.isNaN() || outerWindowX == null) 0f else (outerWindowX.first - originX).coerceIn(0f, leftPx)
        val rightEnd = if (originX.isNaN() || outerWindowX == null) width else (outerWindowX.second - originX).coerceIn(rightStart, width)
        val leftDp = ((leftPx - leftStart) / density).dp
        val rightDp = ((rightEnd - rightStart) / density).dp
        androidx.compose.foundation.layout.Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(leftStart.toInt(), 0) }
            .width(leftDp).fillMaxHeight()) { left(leftDp, rightDp) }
        androidx.compose.foundation.layout.Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(rightStart.toInt(), 0) }
            .width(rightDp).fillMaxHeight()) { right(leftDp, rightDp) }
    }
}
