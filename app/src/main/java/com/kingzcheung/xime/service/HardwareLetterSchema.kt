package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.InputMode
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.InputScheme
import com.kingzcheung.xime.settings.LayoutKind

/**
 * 实体键盘打字用哪个方案（他 12-17：实体键盘以 Gboard 为准，不受屏幕布局影响）。
 *
 * 屏幕上选的是九键、14/17/18 键这类合并键布局时，实体键盘的 26 个字母各是各的，送进合并键方案就解错：
 * enter 成了「恩桃儿」，打大写字母时整串拼音被原样顶上屏。这时实体键盘改用同语言、同方案的 26 键方案：
 * 全拼用雾凇（rime_ice），双拼用它自己的 26 键版本。本来就是全字母的方案（26 键全拼、双拼、五笔、注音、仓颉……）
 * 返回 null，照旧。
 *
 * 只换引擎里的方案：存的设置（他选的布局）不动，屏幕键盘放出来时换回他选的那个。
 */
internal object HardwareLetterSchema {
    const val FULL_PINYIN = "rime_ice"

    private val mergedKinds = setOf(LayoutKind.T9, LayoutKind.MERGED)

    /** 这个布局的方案收不了实体键盘的 26 个字母，要给实体键盘换一个。 */
    fun needsLetterSchema(profile: InputProfile): Boolean =
        profile.mode == InputMode.KEYBOARD && profile.layout.kind in mergedKinds

    /**
     * [current] 是合并键布局时，实体键盘该用的 26 键方案；不用换、或者没有部署好的可换时返回 null。
     * [baseOf] 给双拼九键、14 键、自建布局版本的 26 键原方案（不是变体时 null）；
     * [deployed] 是引擎里能直接切过去的方案（不触发部署）；[enabled] 按他排的顺序，找不到原方案时从中挑第一个合适的。
     */
    fun choose(
        current: String,
        profileOf: (String) -> InputProfile,
        baseOf: (String) -> String?,
        deployed: Collection<String>,
        enabled: List<String>,
    ): String? {
        val profile = profileOf(current)
        if (!needsLetterSchema(profile)) return null
        fun fits(id: String): Boolean = id != current && id in deployed && profileOf(id).let {
            it.mode == InputMode.KEYBOARD && it.layout.kind == LayoutKind.ALPHABETIC &&
                it.language == profile.language && it.scheme == profile.scheme
        }
        val preferred = baseOf(current)?.takeIf { it != current }
            ?: FULL_PINYIN.takeIf { profile.scheme == InputScheme.PINYIN }
        return preferred?.takeIf(::fits) ?: enabled.firstOrNull(::fits)
    }
}
