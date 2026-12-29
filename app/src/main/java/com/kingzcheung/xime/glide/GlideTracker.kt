package com.kingzcheung.xime.glide

import com.kingzcheung.xime.keyboard.LetterKeyRect
import kotlin.math.abs

/**
 * 判断一次触摸是不是滑行。只有确认是滑行后才接管手势，静止时仍可点按、长按。
 *
 * - 必须从字母键起手；按住超过 [HOLD_MS] 才移动的留给长按，不再接管。
 * - 距离按实际键宽高计算，单手/悬浮缩小时也不必横跨整个键。
 * - 跨入另一字母并达到解码最短距离就接管，各方向相同。
 */
class GlideTracker(
    private val keys: Map<Char, LetterKeyRect>,
    private val touchSlop: Float,
    x: Float, y: Float, private val downTime: Long,
    /** 按住这么久才移动的留给长按；「长按输入」角标设得更短时跟着缩短，见 KeyboardInputPreferences.glideHoldMs。 */
    private val holdMs: Long = HOLD_MS,
) {
    private val keyWidth = keys.values.map { it.width }.sorted().let { it.getOrNull(it.size / 2) } ?: 1f
    private val keyHeight = keys.values.map { it.height }.sorted().let { it.getOrNull(it.size / 2) } ?: 1f
    private val startX = x
    private val startY = y
    private var minX = x; private var maxX = x; private var minY = y; private var maxY = y
    private var moved = false
    private val visited = LinkedHashSet<Char>()
    private val pointsX = ArrayList<Float>()
    private val pointsY = ArrayList<Float>()
    private val pointsT = ArrayList<Long>()

    val startsOnLetter: Boolean = keyAt(x, y) != null
    var claimed = false
        private set
    /** 已判定不是滑行（按住后才移动、离开键盘区等），本次触摸不再接管。 */
    var abandoned = !startsOnLetter
        private set

    init { add(x, y, downTime) }

    fun xs(): FloatArray = pointsX.toFloatArray()
    fun ys(): FloatArray = pointsY.toFloatArray()
    /** 与坐标一一对应的采样时刻，供全拼识别和轨迹贡献使用。 */
    fun ts(): LongArray = pointsT.toLongArray()

    /** 加入一个轨迹点；返回本次是否刚刚确认为滑行。 */
    fun move(x: Float, y: Float, time: Long, eventTime: Long = time): Boolean {
        if (abandoned) return false
        if (!moved && (abs(x - startX) > touchSlop || abs(y - startY) > touchSlop)) {
            moved = true
            // 批量历史采样到达时，长按可能已经触发；不能用较早的采样时间反过来抢走它。
            if (eventTime - downTime > holdMs && !claimed) { abandoned = true; return false }
        }
        add(x, y, time)
        if (claimed) return false
        val spanX = (maxX - minX) / keyWidth
        val spanY = (maxY - minY) / keyHeight
        claimed = moved && visited.size >= 2 && kotlin.math.hypot(spanX, spanY) >= MIN_SPAN_KEYS
        return claimed
    }

    fun abandon() { if (!claimed) abandoned = true }

    private fun add(x: Float, y: Float, time: Long) {
        pointsX += x; pointsY += y; pointsT += time
        minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y)
        keyAt(x, y)?.let { visited += it }
    }

    private fun keyAt(x: Float, y: Float): Char? = keys.entries.firstOrNull { (_, rect) ->
        x >= rect.x && x < rect.x + rect.width && y >= rect.y && y < rect.y + rect.height
    }?.key

    companion object {
        const val HOLD_MS = 300L
        // 不低于解码器的最短轨迹，否则接管后会吞掉没有候选的短划。
        const val MIN_SPAN_KEYS = GlideDecoder.MIN_PATH_KEYS

        /** 由实际渲染的物理按键列表（含 14/17/18 键、乱序十七、分体及自建合并键）构造触摸追踪器。 */
        fun fromPhysicalKeys(
            physicalKeys: List<GlidePhysicalKey>,
            touchSlop: Float,
            x: Float,
            y: Float,
            downTime: Long,
            holdMs: Long = HOLD_MS,
        ): GlideTracker {
            val map = LinkedHashMap<Char, LetterKeyRect>(physicalKeys.size)
            physicalKeys.forEachIndexed { index, key ->
                map[(0x0100 + index).toChar()] = key.rect
            }
            return GlideTracker(map, touchSlop, x, y, downTime, holdMs)
        }
    }
}

/** 物理键版短划误触还原：轨迹过短且未能高置信成词时，还原为起点命中的物理按键（供 26 键与合并键统一回退点按）。 */
fun shortGlideTapPhysicalKey(
    physicalKeys: List<GlidePhysicalKey>,
    xs: FloatArray,
    ys: FloatArray,
): GlidePhysicalKey? {
    if (xs.isEmpty() || xs.size != ys.size || physicalKeys.isEmpty()) return null
    val unit = physicalKeys.map { minOf(it.rect.width, it.rect.height) }.sorted().let { it.getOrNull(it.size / 2) } ?: return null
    if (unit <= 0f) return null
    var length = 0f
    for (i in 1 until xs.size) length += kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    if (length >= SHORT_GLIDE_TAP_KEYS * unit) return null
    return physicalKeys.firstOrNull { k ->
        val r = k.rect
        xs[0] >= r.x && xs[0] < r.x + r.width && ys[0] >= r.y && ys[0] < r.y + r.height
    }
}

/**
 * 滑行接管了、却认不出词，而且只划了很短一段（不到 [SHORT_GLIDE_TAP_KEYS] 个键）：多半是快打时手指一抖被当成了滑行，
 * 按点了起点那个键算，返回那个键；划得长或起点不在键上返回空，照旧什么都不出（用户 11-11「打两个字第二个字被吞」）。
 * 键的大小取各键短边的中位数（26 键是键宽，九键是键高）。
 */
fun shortGlideTapKey(keys: Map<Char, LetterKeyRect>, xs: FloatArray, ys: FloatArray): Char? {
    if (xs.isEmpty() || xs.size != ys.size) return null
    val unit = keys.values.map { minOf(it.width, it.height) }.sorted().let { it.getOrNull(it.size / 2) } ?: return null
    if (unit <= 0f) return null
    var length = 0f
    for (i in 1 until xs.size) length += kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    if (length >= SHORT_GLIDE_TAP_KEYS * unit) return null
    return keys.entries.firstOrNull { (_, r) -> xs[0] >= r.x && xs[0] < r.x + r.width && ys[0] >= r.y && ys[0] < r.y + r.height }?.key
}

/** 认不出词时按点按算的滑行最长多少个键。 */
const val SHORT_GLIDE_TAP_KEYS = 1.5f

/**
 * 滑行整词上屏的文字：前面紧挨字母、数字或句末标点时补一个空格，
 * 开头、空白后、左括号或左引号后不补。
 */
fun glideCommitText(word: String, before: Char?): String =
    if (before == null || before.isWhitespace() || before in "([{<\"'“‘（【《「『") word else " $word"

/** 按 Shift 状态决定大小写：单次大写只改首字母，锁定时全部大写。 */
fun glideCased(word: String, shifted: Boolean, capsLocked: Boolean): String = when {
    capsLocked -> word.uppercase()
    shifted -> word.replaceFirstChar { it.uppercaseChar() }
    else -> word
}

/** 中文滑行出码用的编码：[doublePinyin] 为空是全拼，否则按这套双拼换码。 */
class ChineseGlideEncoding(val doublePinyin: com.kingzcheung.xime.settings.DoublePinyinScheme?)

/**
 * 中文滑行适用的键盘：全拼、双拼的字母键盘（26 键、分体、自定义字母排列）。
 * 哪些布局滑行由 [com.kingzcheung.xime.settings.LayoutFeatures] 定：26 个字母各占一个键的都滑；
 * 合并键（14/17/18 键、自建十八键）还没做、九键用九键滑行，都登记在那里。注音、日文、五笔不滑行；双拼只认得出键位表的方案。
 * 导入的自定义编码方案（字母键盘）在用户给它选了编码时也滑行（#303，见 [ExternalGlideEncodings]），[external] 是这份选择。
 * 不滑行时为空。
 */
fun chineseGlideEncoding(profile: com.kingzcheung.xime.settings.InputProfile, schemaId: String,
    external: Map<String, String> = emptyMap()): ChineseGlideEncoding? {
    if (!com.kingzcheung.xime.settings.LayoutFeatures.supports(
            com.kingzcheung.xime.settings.LayoutFeature.CHINESE_GLIDE, profile)) return null
    if (profile.scheme == com.kingzcheung.xime.settings.InputScheme.EXTERNAL) {
        val encoding = external[schemaId] ?: return null
        if (encoding == ExternalGlideEncodings.PINYIN) return ChineseGlideEncoding(null)
        return com.kingzcheung.xime.settings.DoublePinyinSchemes.find(encoding)?.let { ChineseGlideEncoding(it) }
    }
    if (profile.language != com.kingzcheung.xime.settings.InputLanguage.CHINESE) return null
    return when (profile.scheme) {
        com.kingzcheung.xime.settings.InputScheme.PINYIN -> ChineseGlideEncoding(null)
        com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN ->
            com.kingzcheung.xime.settings.DoublePinyinSchemes.find(schemaId)?.let { ChineseGlideEncoding(it) }
        else -> null
    }
}

fun chineseGlideSupported(profile: com.kingzcheung.xime.settings.InputProfile, schemaId: String,
    external: Map<String, String> = emptyMap()): Boolean = chineseGlideEncoding(profile, schemaId, external) != null
