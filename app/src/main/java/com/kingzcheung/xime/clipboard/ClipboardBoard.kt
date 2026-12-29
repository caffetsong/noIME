package com.kingzcheung.xime.clipboard

enum class ClipboardFilter(val label: String) {
    ALL("全部"), TEXT("文本"), LINK("链接"), UNGROUPED("未分类"), ADDRESS("地址"), PHONE("电话"), EMAIL("邮箱"), IMAGE("图片")
}

/** 只在进程内记住普通剪贴板的位置。没有卡片内容、搜索词、选中项或解锁状态。 */
internal data class ClipboardBoardPosition(
    val tabKey: String,
    val pinsExpanded: Boolean,
    val anchor: String?,
    val index: Int,
    val offset: Int,
    val historySize: Int,
) {
    fun indexIn(keys: List<String>): Int =
        anchor?.let { keys.indexOf(it).takeIf { i -> i >= 0 } } ?: index.coerceAtMost(keys.lastIndex)
}

sealed interface ClipboardCard {
    val key: String
    val timestamp: Long
    data class Text(val item: ClipboardItem) : ClipboardCard {
        override val key = "text:${item.id}"
        override val timestamp = item.timestamp
    }
    data class Image(val item: ClipboardImage) : ClipboardCard {
        override val key = "image:${item.uri}"
        override val timestamp = item.timestamp
    }
}

private val emailPattern = Regex("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", RegexOption.IGNORE_CASE)
private val linkPattern = Regex("(?:https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
/**
 * 地址：日本的邮编、都道府县…市区町村、丁目番地；中国的省/市/区/县 后面不远处跟路街巷弄，或者「数字+号」。
 * 12-13 起「号」前面必须是数字（88号、十二号）：「工号」「型号」「市场部工号」不再算地址；跨度限 30 字，长文章里
 * 前面一个「市」、很后面一个「路」不再连成地址。
 */
private val addressPattern = Regex("〒\\s*[0-9]{3}|[都道府県].{0,30}?[市区町村]|[省市区县].{0,30}?(?:[路街巷弄]|[0-9０-９一二三四五六七八九十百]+号)|[0-9]+丁目|[0-9]+番地")

/**
 * 认得出的电话号码（群友 12-13：工号、QQ 邮箱都被归进「电话」）。以前只看「8 位以上数字、空格、横线、括号连成一串，
 * 数字 10–15 个」，所以 1234569016@qq.com 的前半截、2024 开头的工号、十几位的单号都算电话。
 * 现在按号码格式和位数认，前后不能紧挨着字母、数字、@ 或「点+数字」（日期 2024.12.13、小数、邮箱、网址里的号都不算）：
 * - 中国手机号：1[3-9] 开头 11 位，可分成 3-4-4，可带 +86 / 0086；
 * - 中国座机：0 开头区号 3–4 位（含 0）+ 7–8 位号码，区号可加括号，可带「转」/ext 分机；
 * - 400 / 800 客服号：10 位，可分成 3-3-4；
 * - 日本号：0X0-XXXX-XXXX 手机、0 开头带横线的固话（他在日本，群友也有）；
 * - 其他国家：必须写了「+国家码」，号码 8–15 位。
 * 一条记录里同时有电话和邮箱（比如名片），两个分类都会有它；邮箱和网址先整段挖掉，里面的数字不再当电话看。
 */
// 前面不能紧挨着字母、数字、@ 等，也不能是「数字+空格/横线」（6222 0212 3456 7890 这种分组的卡号后半截不是座机）。
private const val PHONE_BEFORE = "(?<![0-9A-Za-z@_%/=#.+＋-])(?<![0-9][ -])"
private const val PHONE_AFTER = "(?![0-9A-Za-z@_%/=#]|[.．][0-9])"
/** 每种号码的格式和它该有的数字个数（含国家码、分机）。 */
private val phonePatterns: List<Pair<Regex, IntRange>> = listOf(
    // 中国手机号（可带 +86 / 0086，可 3-4-4 分开）
    Regex(PHONE_BEFORE + "(?:(?:\\+|＋|00)86[ -]?)?1[3-9][0-9](?:[ -]?[0-9]{4}){2}" + PHONE_AFTER) to 11..15,
    // 中国座机：(0xx) / 0xx- / 0xxx- 区号 + 7–8 位（不以 0、1 开头），可带分机
    Regex(PHONE_BEFORE + "(?:(?:\\+|＋|00)86[ -]?)?(?:\\(0[1-9][0-9]{1,2}\\)|（0[1-9][0-9]{1,2}）|0[1-9][0-9]{1,2}[ -])[ -]?" +
        "[2-9][0-9]{2,3}[ -]?[0-9]{4}(?:(?:转|-|ext\\.?|#)[0-9]{1,5})?" + PHONE_AFTER, RegexOption.IGNORE_CASE) to 10..20,
    // 没写分隔的座机：010 / 02x 区号 + 8 位
    Regex(PHONE_BEFORE + "0(?:10|2[0-9])[2-9][0-9]{7}" + PHONE_AFTER) to 11..11,
    // 400 / 800 客服号
    Regex(PHONE_BEFORE + "[48]00[ -]?[0-9]{3}[ -]?[0-9]{4}" + PHONE_AFTER) to 10..10,
    // 日本手机 050/070/080/090
    Regex(PHONE_BEFORE + "0[5789]0[ -]?[0-9]{4}[ -]?[0-9]{4}" + PHONE_AFTER) to 11..11,
    // 日本固话：0 开头、两道横线、一共 10 位（02-12-2024 这种日期只有 8 位，不算）
    Regex(PHONE_BEFORE + "0[1-9][0-9]{0,3}-[0-9]{1,4}-[0-9]{4}" + PHONE_AFTER) to 10..10,
    // 其他国家：写了 + 国家码
    Regex(PHONE_BEFORE + "(?:\\+|＋)[1-9][0-9]{0,2}[ -]?(?:\\([0-9]{1,4}\\)[ -]?)?[0-9][0-9 -]{5,16}[0-9]" + PHONE_AFTER) to 8..15,
)

/** 这段文字里有没有电话号码：邮箱、网址先挖掉，再按 [phonePatterns] 的格式和位数认。 */
internal fun containsPhoneNumber(text: String): Boolean {
    val rest = linkPattern.replace(blankEmails(text), " ")
    return phonePatterns.any { (pattern, digits) ->
        pattern.findAll(rest).any { match -> match.value.count { it in '0'..'9' } in digits }
    }
}

/** 一条文字记录算不算 [filter] 这一类（全部、未分类、图片之外的分类）。剪贴板面板和「按类型清空」都用它。 */
internal fun clipboardTextMatches(text: String, filter: ClipboardFilter): Boolean = when (filter) {
    ClipboardFilter.ALL, ClipboardFilter.TEXT -> true
    ClipboardFilter.LINK -> linkPattern.containsMatchIn(text)
    ClipboardFilter.EMAIL -> containsEmail(text)
    ClipboardFilter.ADDRESS -> containsAddress(text)
    ClipboardFilter.PHONE -> containsPhoneNumber(text)
    ClipboardFilter.UNGROUPED, ClipboardFilter.IMAGE -> false
}

/*
 * 分类在打开剪贴板时于主线程逐条判断（12-14 #1016 #1023：点「邮箱」立即闪退）。邮箱和地址的正则在一条很长、
 * 没有 @ 的记录（一段 base64、长日志）上要从每个位置重试到行尾，耗时是长度的平方：2 万字 2.8 秒、5 万字 18 秒
 * （电脑 JDK 实测），主线程卡住，系统判无响应把输入法杀掉。现在邮箱只在每个 @ 前后一小段里找（「电话」先挖掉邮箱
 * 也一样，原来整段 emailPattern.replace 同样是平方），耗时和记录长度成正比；短记录的判断结果不变。
 * 地址的正则 12-13 起跨度限 30 字，本身就是线性的，整段照查，不截行。
 */
private const val EMAIL_LOCAL_CHARS = 64
private const val EMAIL_DOMAIN_CHARS = 255
private const val EMAIL_AT_LIMIT = 64

internal fun containsEmail(text: String): Boolean {
    var at = text.indexOf('@')
    var checked = 0
    while (at >= 0 && checked < EMAIL_AT_LIMIT) {
        val window = text.substring(maxOf(0, at - EMAIL_LOCAL_CHARS), minOf(text.length, at + 1 + EMAIL_DOMAIN_CHARS))
        if (emailPattern.containsMatchIn(window)) return true
        at = text.indexOf('@', at + 1)
        checked++
    }
    return false
}

/** 把每个 @ 前后那一小段里的邮箱换成空格（电话分类用，邮箱里的数字不当电话）。 */
private fun blankEmails(text: String): String {
    if (text.indexOf('@') < 0) return text
    val out = StringBuilder(text)
    var at = text.indexOf('@')
    var checked = 0
    while (at >= 0 && checked < EMAIL_AT_LIMIT) {
        val from = maxOf(0, at - EMAIL_LOCAL_CHARS)
        val window = text.substring(from, minOf(text.length, at + 1 + EMAIL_DOMAIN_CHARS))
        for (m in emailPattern.findAll(window)) for (i in m.range) out.setCharAt(from + i, ' ')
        at = text.indexOf('@', at + 1)
        checked++
    }
    return out.toString()
}

internal fun containsAddress(text: String): Boolean = addressPattern.containsMatchIn(text)

internal fun clipboardMatches(card: ClipboardCard, filter: ClipboardFilter): Boolean {
    if (filter == ClipboardFilter.ALL) return true
    if (filter == ClipboardFilter.UNGROUPED) return card !is ClipboardCard.Text || !card.item.grouped
    if (card is ClipboardCard.Image) return filter == ClipboardFilter.IMAGE
    return clipboardTextMatches((card as ClipboardCard.Text).item.text, filter)
}

/**
 * 能「清空这一类」的分类（12-13 群友：只想删「电话」下面的，删不了）。全部、未分类就是「清空未固定」；
 * 自建分组里的记录本来就不随清空删。
 */
internal val ClipboardFilter.clearable: Boolean
    get() = this != ClipboardFilter.ALL && this != ClipboardFilter.UNGROUPED

/** Fixed records first, in the order the user dragged them to ([pinOrder]); the rest newest first. */
internal fun clipboardCards(text: List<ClipboardItem>, images: List<ClipboardImage>, filter: ClipboardFilter,
    pinned: Set<String>, pinOrder: List<String> = emptyList()): List<ClipboardCard> =
    (text.map { ClipboardCard.Text(it) } + images.map { ClipboardCard.Image(it) })
        .distinctBy { it.key }.filter { clipboardMatches(it, filter) }
        .sortedWith(compareByDescending<ClipboardCard> { it.key in pinned }.thenByDescending { it.timestamp })
        .let { cards ->
            if (pinOrder.isEmpty()) cards
            else cards.partition { it.key in pinned }.let { (fixed, rest) -> inPinOrder(fixed, pinOrder) + rest }
        }

/**
 * 固定内容手动排序（用户 12-01：收藏要能排序）：[order] 是拖好的顺序。之后新固定的排在最前（新的在上），
 * 拖过的按拖的顺序；粘贴、再复制、编辑都不再改它们的先后。
 */
internal fun inPinOrder(fixed: List<ClipboardCard>, order: List<String>): List<ClipboardCard> {
    val index = order.withIndex().associate { it.value to it.index }
    val (added, sorted) = fixed.partition { it.key !in index }
    return added + sorted.sortedBy { index.getValue(it.key) }
}

/** Preference (board prefs): the dragged order of the fixed records, one record key per line. */
internal const val CLIPBOARD_PIN_ORDER_KEY = "pin_order"

internal fun decodePinOrder(raw: String?): List<String> = raw.orEmpty().lines().filter { it.isNotBlank() }.distinct()

internal fun encodePinOrder(keys: List<String>): String = keys.distinct().joinToString("\n")

/** Text pins live in Room; the board preferences retain only image identities. */
internal fun clipboardPinnedKeys(text: List<ClipboardItem>, storedPins: Set<String>,
    pendingTextPins: Map<Long, Boolean> = emptyMap()): Set<String> = buildSet {
    addAll(storedPins.filter { it.startsWith("image:") })
    text.forEach { item ->
        if (pendingTextPins[item.id] ?: item.isPinned) add("text:${item.id}")
    }
}

/** Keep immediate feedback until the observed database state acknowledges the change. */
internal fun pendingClipboardTextPins(text: List<ClipboardItem>, pending: Map<Long, Boolean>): Map<Long, Boolean> {
    val stored = text.associate { it.id to it.isPinned }
    return pending.filter { (id, pinned) -> id in stored && stored[id] != pinned }
}

internal fun legacyClipboardTextPinIds(storedPins: Set<String>): Set<Long> = storedPins
    .filter { it.startsWith("text:") }.mapNotNull { it.removePrefix("text:").toLongOrNull() }
    .filter { it > 0 }.toSet()

internal fun clipboardColumnCount(widthDp: Float): Int = (widthDp / 160f).toInt().coerceIn(1, 5)

/**
 * Preference (board prefs): 列表显示（用户 11-14：有人想要剪贴板文字一条一横排；平铺 / 列表用顶栏按钮切换，记住上次）。
 * 列表每条记录占一整行；没固定的图片不一张占一行，拼成一排左右滑。默认 false：照旧按宽度分几列的瀑布流平铺。
 */
internal const val CLIPBOARD_LIST_LAYOUT_KEY = "list_layout"

/** Key of the one row holding the recent pictures in the list layout. */
internal const val CLIPBOARD_IMAGE_STRIP_KEY = "image-strip"

/** The list layout only where there is text: a tab of nothing but pictures keeps its columns. */
internal fun clipboardListLayout(wanted: Boolean, cards: List<ClipboardCard>): Boolean =
    wanted && cards.any { it is ClipboardCard.Text }

/** Recent records in the list layout: the text [before] the newest picture, all recent [images] in one row, then the rest of the text. */
internal data class ClipboardImageStrip(
    val before: List<ClipboardCard>,
    val images: List<ClipboardCard.Image>,
    val after: List<ClipboardCard>,
) {
    /** The order shown, for keyboard focus and selection. */
    val ordered: List<ClipboardCard> get() = before + images + after
}

internal fun clipboardImageStrip(recent: List<ClipboardCard>): ClipboardImageStrip {
    val first = recent.indexOfFirst { it is ClipboardCard.Image }
    if (first < 0) return ClipboardImageStrip(recent, emptyList(), emptyList())
    return ClipboardImageStrip(recent.take(first), recent.filterIsInstance<ClipboardCard.Image>(),
        recent.drop(first).filterIsInstance<ClipboardCard.Text>())
}

// Keep the existing placeholder shape for the whole thumbnail lifetime. Decoding
// must not change masonry geometry as more images enter the viewport.
internal const val ClipboardThumbnailAspectRatio = .8f

internal data class ClipboardBoardContent(
    val pinned: List<ClipboardCard>,
    val recent: List<ClipboardCard>,
    val pinnedCount: Int,
    /** Folding pins only makes room for unpinned records; with none below there is nothing to fold. */
    val pinsCollapsible: Boolean = false,
) {
    val visible: List<ClipboardCard> get() = pinned + recent
}

/** Collapsing pins is presentation only: neither persistence nor recent history is truncated. */
internal fun clipboardBoardContent(cards: List<ClipboardCard>, pins: Set<String>, columns: Int,
    pinsExpanded: Boolean): ClipboardBoardContent {
    val (fixed, recent) = cards.partition { it.key in pins }
    val collapsible = fixed.size > columns.coerceAtLeast(1) && recent.isNotEmpty()
    return ClipboardBoardContent(
        pinned = if (pinsExpanded || !collapsible) fixed else fixed.take(columns.coerceAtLeast(1)),
        recent = recent,
        pinnedCount = fixed.size,
        pinsCollapsible = collapsible,
    )
}

/** A tall picture or long text must not turn the collapsed row into the whole panel. */
internal fun clipboardPinnedPreviewHeight(recordsHeightDp: Float): Float =
    (recordsHeightDp.coerceAtLeast(0f) * .35f).coerceAtMost(112f)

/**
 * 剪贴板里（没固定的）图片卡片多高。11-09 起是个四选一的「图片高度」设置，用户 12-07 说这类数字档位不像产品，
 * 去掉了：面板一律用「完整」（11-17 他定的默认）——铺满卡片宽度，按图片比例定高，长图最高到整个记录区，超出的
 * 下半截裁掉（11-18：缩小整张显示两边空一大块，不行），点开照旧看原图。想一屏多看几条的用顶栏的「列表」，
 * 图片拼成一排小方块。其余几种只在下面的高度计算里留着（测试用），界面上不再出现。
 */
internal enum class ClipboardImageHeight {
    FULL,
    STANDARD,
    RATIO,
    LOW,
}

/** 这种高度要读图片的宽高比。 */
internal val ClipboardImageHeight.followsPicture: Boolean
    get() = this == ClipboardImageHeight.RATIO || this == ClipboardImageHeight.FULL

/**
 * 「全部」里放几张没固定的图片（用户 11-17：一打开全是图片，挤掉后面的文字）。原来是 2/4/8/不限 的设置，
 * 12-07 改成自己算：平铺时最多占两行（每列两张，手机两列 = 4 张，和原来的默认一样；平板四列 = 8 张），
 * 列表时图片拼成一排左右滑，不挤文字，放 8 张。其余照旧在「图片」页，图片本身不删。
 */
internal fun clipboardAutoImageCount(boardWidthDp: Float, list: Boolean): Int =
    if (list) 8 else clipboardColumnCount(boardWidthDp) * 2

/**
 * 列表模式下每张文字卡片最多显示几行（#940 / #941）。
 * 默认 1 行以保留 #300 紧凑列表体验；可选 1、2、4、8（界面显示「自动」，按可用空间自适应）。
 */
internal const val CLIPBOARD_LIST_PREVIEW_LINES_KEY = "list_preview_lines"
internal val CLIPBOARD_LIST_PREVIEW_CHOICES = listOf(1, 2, 4, 8)
internal fun clipboardListPreviewLines(raw: Int): Int =
    if (raw in CLIPBOARD_LIST_PREVIEW_CHOICES) raw else 1

/**
 * 文字卡片最多几行。平铺按记录区高度和字号自动在 2..8 行间自适应；
 * 列表模式按 [listPreviewLines] 限高（默认 1 行，8 = 自动按可用高度自适应到 1..8 行）。
 */
internal fun clipboardAutoCardLines(
    recordsHeightDp: Float,
    textPercent: Int,
    fontScale: Float,
    list: Boolean,
    listPreviewLines: Int = 1,
): Int {
    val line = ClipboardCardLineHeightSp * fontScale.coerceAtLeast(.5f) * textPercent / 100f
    val available = (((recordsHeightDp.coerceAtLeast(0f) * .5f) - 16f) / line).toInt()
    return if (list) available.coerceIn(1, clipboardListPreviewLines(listPreviewLines))
    else available.coerceIn(2, 8)
}

/** 卡片文字的行高（sp），和卡片里 Text 的 lineHeight 一致。 */
internal const val ClipboardCardLineHeightSp = 23f

/**
 * 12-07 去掉「卡片显示行数」「图片高度」「显示几张图片」三个设置后，把旧值收拾掉一次。
 * 选过「1 行」的人要的是一条一行（#300），给他换成列表；其余旧值直接删。返回是否该用列表。
 */
internal fun migrateClipboardDisplayPrefs(prefs: android.content.SharedPreferences): Boolean {
    val oneLine = prefs.getInt("card_max_lines", 4) == 1
    if (prefs.contains("card_max_lines") || prefs.contains("image_height") || prefs.contains("recent_image_count")) {
        prefs.edit().apply {
            if (oneLine && !prefs.contains(CLIPBOARD_LIST_LAYOUT_KEY)) putBoolean(CLIPBOARD_LIST_LAYOUT_KEY, true)
            remove("card_max_lines"); remove("image_height"); remove("recent_image_count")
        }.apply()
    }
    return prefs.getBoolean(CLIPBOARD_LIST_LAYOUT_KEY, false)
}

/** 剪贴板图片从哪来：真的复制过的、系统截图、相册里最近的照片。 */
internal enum class ClipboardImageKind { COPIED, SCREENSHOT, PHOTO }

internal val ClipboardImage.kind: ClipboardImageKind
    get() = when {
        // 复制进历史的（含粘过的截图）带着来源和哈希，算复制的。
        source != null || sha256 != null -> ClipboardImageKind.COPIED
        label == ScreenshotImageSource.SCREENSHOT_LABEL -> ClipboardImageKind.SCREENSHOT
        label == ScreenshotImageSource.PHOTO_LABEL -> ClipboardImageKind.PHOTO
        else -> ClipboardImageKind.COPIED
    }

/**
 * [cards] with only [count] unfixed pictures (0 keeps them all). Text and fixed pictures stay.
 * 每种来源先留它最新的一张（复制的、截图、照片，位置不够时按这个先后），剩下的位置按新旧补满：
 * 4 张、连拍了一串照片时是 3 张照片 + 1 张截图（用户 11-19）。只有一种来源时就是最新的几张，和以前一样。
 */
internal fun withRecentImageCount(cards: List<ClipboardCard>, pins: Set<String>, count: Int): List<ClipboardCard> {
    if (count <= 0) return cards
    // Cards are fixed first, then newest first, so the unfixed pictures met here are newest first.
    val unfixed = cards.filterIsInstance<ClipboardCard.Image>().filter { it.key !in pins }
    val kept = LinkedHashSet<String>()
    for (kind in ClipboardImageKind.entries) {
        if (kept.size >= count) break
        unfixed.firstOrNull { it.item.kind == kind }?.let { kept += it.key }
    }
    for (card in unfixed) {
        if (kept.size >= count) break
        kept += card.key
    }
    return cards.filter { it !is ClipboardCard.Image || it.key in pins || it.key in kept }
}

/** A picture card at least this tall stays easy to tap, however wide the picture. */
internal const val ClipboardImageMinHeight = 80f

/**
 * One recent picture card's height in dp. [aspect] is the picture's width / height, null while
 * not yet read (it then keeps the standard shape, so nothing jumps unless the picture differs).
 */
internal fun clipboardImageCardHeight(mode: ClipboardImageHeight, widthDp: Float, recordsHeightDp: Float,
    aspect: Float?): Float {
    if (mode == ClipboardImageHeight.LOW) return clipboardPinnedPreviewHeight(recordsHeightDp)
    val share = if (mode == ClipboardImageHeight.FULL) 1f else .6f
    val most = (recordsHeightDp.coerceAtLeast(0f) * share).coerceAtLeast(ClipboardImageMinHeight)
    val shape = if (mode.followsPicture) aspect?.takeIf { it > 0f } ?: ClipboardThumbnailAspectRatio
        else ClipboardThumbnailAspectRatio
    return (widthDp.coerceAtLeast(0f) / shape).coerceIn(ClipboardImageMinHeight, most)
}
