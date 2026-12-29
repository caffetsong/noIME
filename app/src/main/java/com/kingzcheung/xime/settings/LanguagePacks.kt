package com.kingzcheung.xime.settings

import com.kingzcheung.xime.model.BuiltinModelCatalog

/**
 * 每种语言打字要下载的数据（他 12-14：「为什么西班牙语、德语、法语的补全词表在模型分页里，日语却在插件里」）。
 *
 * 摆放规则，按「它是什么」分，同一类只放一个地方：
 * - 语言本身（能不能打这种语言）：只在「语言与方案」里开关。语言不是插件，插件市场不放语言。
 * - 语言要下载的数据（补全词表、词库、转换引擎、手写模板）：「扩展 › 模型」的「语言」一栏
 *   （[com.kingzcheung.xime.model.ModelCategory.LANGUAGE]），开这种语言时自动下载，删也在那里删。
 * - 同一种语言的另一种打法（五笔、仓颉、导入的方案）：「扩展 › 方案」。
 * - 语音、翻译模型给好几种语言用，不算哪一种语言的数据，留在「语音」「其他」。
 *
 * 新加语言、或给语言加一份下载的数据，就在这里登记；LanguagePackPlacementTest 对照模型目录和插件市场目录，
 * 登记的不在「语言」一栏、「语言」一栏里有没登记的、名字以语言名开头却不在「语言」一栏、插件市场里出现语言，都会失败。
 *
 * 11-11 日语曾做成只有开关的「日语」插件（[JapanesePlugin]），12-14 下架：市场不列，已装的启动时收掉，
 * 日语开没开、下载的词库都不动。
 */
object LanguagePacks {
    /** 语言 → 它要下载的模型 id。字母逐字上屏的语言用 [LetterLanguage.wordsModel]，日语见 [JapanesePack]。 */
    val models: Map<InputLanguage, List<String>> = buildMap {
        put(InputLanguage.JAPANESE, listOf(
            BuiltinModelCatalog.JAPANESE_DICTIONARY,
            BuiltinModelCatalog.JAPANESE_ENGINE,
            BuiltinModelCatalog.JAPANESE_HANDWRITING,
        ))
        LetterLanguage.entries.forEach { letter -> letter.wordsModel?.let { put(letter.language, listOf(it)) } }
    }

    /** 这份模型是哪种语言的；不是语言数据时为 null。 */
    fun languageOf(modelId: String): InputLanguage? = models.entries.firstOrNull { modelId in it.value }?.key
}
