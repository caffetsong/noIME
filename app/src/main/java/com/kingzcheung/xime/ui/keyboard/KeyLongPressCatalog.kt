package com.kingzcheung.xime.ui.keyboard

/**
 * 全键盘统一的非字母键长按数据目录与双侧就近均衡排布器。
 *
 * 规则：
 * 1. 数字键 `0–9` 在主键盘顶部数字行、`123` 数字键盘、`!@#` 常用符号页首排共享同一份「上标默认居中 + 同分子预组分数」表：
 *    原地长按松手输出上标（`¹`～`⁹`、`⁰`），左右横滑选预组分数（`1` → `½…⅒`，`2` → `⅔ ⅖`，`3` → `¾ ⅗ ⅜`，
 *    `4` → `⅘`，`5` → `⅚ ⅝`，`7` → `⅞`，`0` → `↉`）。
 * 2. 多选项围绕正对按键中心的默认锚点 [ResolvedLongPressMenu.anchor] 向左右两侧交替就近分配
 *    （左半区优先 `+1右, -1左, +2右…`，右半区优先 `-1左, +1右, -2左…`，触及外侧边界时自动折向键盘内侧），
 *    保证最高频项始终位于手指 `0～1` 格范围内。
 */
internal data class ResolvedLongPressMenu(
    val items: List<String>,
    val anchor: String,
) {
    val centerItems: List<String> get() = listOf(anchor)
}

internal object KeyLongPressCatalog {

    private data class Spec(val anchor: String, val extras: List<String> = emptyList())

    /** 用户明确拍板的数字键长按表：原地松手出上标，滑选同分子预组分数。 */
    private val DIGIT_SPECS: Map<String, Spec> = mapOf(
        "1" to Spec("¹", listOf("½", "⅓", "¼", "⅕", "⅙", "⅐", "⅛", "⅑", "⅒")),
        "2" to Spec("²", listOf("⅔", "⅖")),
        "3" to Spec("³", listOf("¾", "⅗", "⅜")),
        "4" to Spec("⁴", listOf("⅘")),
        "5" to Spec("⁵", listOf("⅚", "⅝")),
        "6" to Spec("⁶"),
        "7" to Spec("⁷", listOf("⅞")),
        "8" to Spec("⁸"),
        "9" to Spec("⁹"),
        "0" to Spec("⁰", listOf("↉")),
    )

    /**
     * 围绕 [anchor] 双侧交替就近展开：
     * - 左半区（[rightHalf] = false）：内侧在右、外侧在左；依次放入 `+1内, -1外, +2内, -2外…`；
     * - 右半区（[rightHalf] = true）：内侧在左、外侧在右；依次放入 `+1内, -1外, +2内, -2外…`；
     * - 外侧最多放 [maxOutwardSlots] 格，超出后全部顺延到内侧，避免靠边键把选项挤出屏幕边缘。
     */
    fun bilateralOrder(
        anchor: String,
        extras: List<String>,
        rightHalf: Boolean,
        maxOutwardSlots: Int = Int.MAX_VALUE,
    ): List<String> {
        val cleanExtras = extras.filter { it.isNotEmpty() && it != anchor }.distinct()
        if (cleanExtras.isEmpty()) return listOf(anchor)
        val outwardCap = maxOutwardSlots.coerceAtLeast(0)
        val inward = ArrayList<String>(cleanExtras.size)
        val outward = ArrayList<String>(minOf(cleanExtras.size, outwardCap))
        var preferInward = true
        for (item in cleanExtras) {
            if (preferInward || outward.size >= outwardCap) {
                inward.add(item)
                if (outward.size < outwardCap) preferInward = false
            } else {
                outward.add(item)
                preferInward = true
            }
        }
        // 离锚点越近的项越挨着 anchor：左列表需要逆序（最靠近 anchor 的排在左列表末尾），右列表保持正序。
        return if (!rightHalf) {
            outward.asReversed() + anchor + inward
        } else {
            inward.asReversed() + anchor + outward
        }
    }

    /** 数字键长按菜单；非 `0–9` 键返回 null。 */
    fun digitMenu(key: String, colIndex: Int = 0, colCount: Int = 10): ResolvedLongPressMenu? {
        val spec = DIGIT_SPECS[key] ?: return null
        val safeCount = colCount.coerceAtLeast(1)
        val clampedCol = colIndex.coerceIn(0, safeCount - 1)
        val rightHalf = safeCount > 1 && clampedCol >= (safeCount + 1) / 2
        val outwardSlots = when {
            // `1` 在左半区一律向右侧按 1/2 → 1/10 单调递增展开，不把 1/3 拆到左侧打乱分母顺序。
            key == "1" && !rightHalf -> 0
            safeCount <= 1 -> 1
            rightHalf -> safeCount - 1 - clampedCol
            else -> clampedCol
        }
        val items = bilateralOrder(spec.anchor, spec.extras, rightHalf = rightHalf, maxOutwardSlots = outwardSlots)
        return ResolvedLongPressMenu(items = items, anchor = spec.anchor)
    }

    /** 数字键原地默认项（上标）。 */
    fun digitDefaultSuperscript(key: String): String? = DIGIT_SPECS[key]?.anchor

    /** 数字键可滑选的预组分数列表（按规范顺序）。 */
    fun digitFractions(key: String): List<String>? = DIGIT_SPECS[key]?.extras

    /**
     * 主键盘底排空格两侧标点键长按快捷标点条（收口 D25，中英全布局通用）：
     * 默认锚点保持为该键的副标点（原地松手与上滑副标点语义一致），左右 1–2 格直接滑选高频标点。
     */
    fun bottomPunctuationMenu(
        primary: String,
        alternate: String,
        rightSide: Boolean,
        asciiMode: Boolean,
    ): ResolvedLongPressMenu {
        // A05: 英文主底排同时有独立逗号键和句号键时（alternate 为空），逗号长按默认锚点保持为逗号本身，
        // 绝不静默把原地稍长按的逗号变成句号；句号及高频标点仍保留在左右 1–2 格滑选。
        val fallbackAnchor = when (primary) {
            "。" -> "."
            "，", "、" -> ","
            "." -> if (asciiMode) "," else "。"
            "," -> if (asciiMode) "," else "，"
            else -> primary
        }
        val anchor = alternate.ifEmpty { fallbackAnchor }
        val pool = when {
            primary == "。" -> listOf("？", "！", "、", "…", "；", "：")
            primary == "，" || primary == "、" -> listOf("、", "？", "！", "；", "：", "。")
            primary == "." -> listOf("?", "!", "…", ";", ":", "/", "-")
            primary == "," && asciiMode -> listOf(".", "?", "!", ";", ":", "'", "\"")
            primary == "," -> listOf("?", "!", ";", ":", "'", "\"")
            asciiMode -> listOf("?", "!", ";", ":", "…")
            else -> listOf("？", "！", "、", "…", "；", "：")
        }.filter { it != anchor && (it != primary || anchor == primary) }
        val items = bilateralOrder(anchor, pool, rightHalf = rightSide, maxOutwardSlots = 2)
        return ResolvedLongPressMenu(items = items, anchor = anchor)
    }

    /**
     * `!@#` 常用符号页的长按：只有数字键，和数字行、123 页同一张表（A45a）。
     * 其余符号键长按不弹菜单，同 1.16.11（12-13 顺带加的同族变体菜单 12-14 撤掉，说明里没写、没人要过）。
     */
    fun commonSymbolMenu(
        symbol: String,
        @Suppress("UNUSED_PARAMETER") asciiMode: Boolean,
        colIndex: Int,
        colCount: Int,
    ): ResolvedLongPressMenu? = digitMenu(symbol, colIndex, colCount)
}
