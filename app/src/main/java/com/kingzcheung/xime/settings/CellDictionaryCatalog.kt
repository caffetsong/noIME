package com.kingzcheung.xime.settings

/**
 * Curated links verified against Sogou's public index on 2026-10-02; no word data bundled.
 * [aliases]: other words people search for it by (测绘学 for 测绘词汇大全), separated by spaces; never shown.
 */
data class CellDictionaryOffer(
    val sourceId: Int, val name: String, val category: String, val entryCount: Int, val downloadBytes: Int,
    val aliases: String = "",
) {
    val id: String get() = "sogou_$sourceId"
    val sourceUrl: String get() = "https://pinyin.sogou.com/dict/detail/index/$sourceId"
    val downloadUrl: String get() = "https://pinyin.sogou.com/d/dict/download_cell.php?id=$sourceId&name=$id"
}

/**
 * Dictionaries shipped in the APK: assets/cell_dictionaries/cell_<id>.dict.yaml, and cell_<id>.en.txt for
 * their English words. Only [defaultOn] ones are switched on by themselves (once).
 */
data class BuiltinCellDictionary(
    val id: String, val name: String, val category: String, val sourceUrl: String = "", val defaultOn: Boolean = false,
) {
    val asset: String get() = "cell_dictionaries/cell_$id.dict.yaml"
    val englishAsset: String get() = "cell_dictionaries/cell_$id.en.txt"
}

object CellDictionaryCatalog {
    const val BUILTIN_CATEGORY = "内置词库"
    const val AI_CATEGORY = "编程与 AI"
    // Built-ins share the big categories of the Sogou offers, so a category lists both.
    // None is default-on since 2026-11-08 (用户反馈「默认只开一个游戏字库」): new installs start with only the
    // main dictionary; installs that already saw 明日方舟 keep their switch (CellDictionaryStore.installBuiltin seeds once).
    val builtins = listOf(
        BuiltinCellDictionary("builtin_arknights", "明日方舟", "电子游戏", "https://wiki.arkrec.com/"),
        // tools/dictionaries/topics/build_topic_dict.py; Chinese words with their English names and IDs.
        BuiltinCellDictionary("builtin_dota2", "Dota2", "电子游戏"),
        BuiltinCellDictionary("builtin_cs2", "CS2 / CSGO", "电子游戏"),
        // Gacha-game slang shared by all of them; each game's own words are its Sogou dictionary below.
        BuiltinCellDictionary("builtin_gacha", "抽卡游戏", "电子游戏"),
        BuiltinCellDictionary("builtin_genshin", "原神", "电子游戏"),
        BuiltinCellDictionary("builtin_hsr", "崩坏：星穹铁道", "电子游戏"),
        BuiltinCellDictionary("builtin_wuwa", "鸣潮", "电子游戏"),
        BuiltinCellDictionary("builtin_endfield", "明日方舟：终末地", "电子游戏"),
        BuiltinCellDictionary("builtin_zzz", "绝区零", "电子游戏"),
        BuiltinCellDictionary("builtin_honkai3", "崩坏3", "电子游戏"),
        BuiltinCellDictionary("builtin_bluearchive", "蔚蓝档案", "电子游戏"),
        BuiltinCellDictionary("builtin_onmyoji", "阴阳师", "电子游戏"),
        BuiltinCellDictionary("builtin_programming", "编程常用", AI_CATEGORY),
        BuiltinCellDictionary("builtin_llm", "大模型", AI_CATEGORY),
        BuiltinCellDictionary("builtin_ml", "机器学习", AI_CATEGORY),
        BuiltinCellDictionary("builtin_math", "数学", "自然科学"),
        BuiltinCellDictionary("builtin_wenshi", "文史", "人文科学"),
        BuiltinCellDictionary("builtin_movie", "电影", "娱乐"),
        BuiltinCellDictionary("builtin_anime", "动漫", "娱乐"),
    )
    const val SOURCE_URL = "https://pinyin.sogou.com/dict/"
    val offers = listOf(
        CellDictionaryOffer(807, "全国省市区县地名", "城市信息大全", 2595, 77674),
        CellDictionaryOffer(11508, "风景名胜精选", "城市信息大全", 1279, 53140),
        CellDictionaryOffer(73918, "王者荣耀", "电子游戏", 740, 33810),
        CellDictionaryOffer(53593, "英雄联盟", "电子游戏", 1173, 45970),
        // One dictionary per game, so only the games someone plays are switched on (counts and sizes from each
        // detail page, downloads checked, 2026-10-24). Topics the built-ins cover are not offered twice.
        CellDictionaryOffer(78390, "碧蓝航线", "电子游戏", 3375, 128008),
        CellDictionaryOffer(83081, "少女前线", "电子游戏", 433, 23892),
        CellDictionaryOffer(169094, "恋与深空", "电子游戏", 385, 22206),
        CellDictionaryOffer(171456, "无限暖暖", "电子游戏", 961, 44810),
        CellDictionaryOffer(158615, "光·遇", "电子游戏", 378, 21480),
        CellDictionaryOffer(83711, "第五人格", "电子游戏", 326, 19556),
        CellDictionaryOffer(135643, "永劫无间", "电子游戏", 119, 13178),
        CellDictionaryOffer(177368, "三角洲行动", "电子游戏", 323, 19484),
        CellDictionaryOffer(174142, "守望先锋：归来", "电子游戏", 596, 29308),
        CellDictionaryOffer(172302, "金铲铲之战", "电子游戏", 464, 25162),
        CellDictionaryOffer(72606, "炉石传说", "电子游戏", 2032, 80850),
        CellDictionaryOffer(171005, "魔兽世界", "电子游戏", 48687, 1796992),
        CellDictionaryOffer(61481, "我的世界（Minecraft）", "电子游戏", 1576, 64688),
        CellDictionaryOffer(15203, "物理词汇大全", "自然科学", 13107, 455528, "物理学"),
        CellDictionaryOffer(15205, "化学化工词汇大全", "自然科学", 13264, 479284, "化学 化工"),
        CellDictionaryOffer(15124, "生物词汇大全", "自然科学", 43514, 1551662, "生物学 生理 生理学 微生物 病毒 解剖 解剖学"),
        CellDictionaryOffer(15204, "天文词汇大全", "自然科学", 2383, 89866, "天文学"),
        CellDictionaryOffer(15208, "地理地质词汇大全", "自然科学", 3124, 116362, "地理学 地质学"),
        CellDictionaryOffer(15120, "气象词汇大全", "自然科学", 1230, 48112, "大气 大气科学 气象学"),
        CellDictionaryOffer(15206, "动物词汇大全", "自然科学", 37092, 1365112, "动物学"),
        CellDictionaryOffer(15207, "植物词汇大全", "自然科学", 27245, 936602, "植物学 本草"),
        CellDictionaryOffer(1389, "古生物学常用词汇", "自然科学", 125, 13706, "化石"),
        CellDictionaryOffer(15097, "成语俗语", "人文科学", 46785, 1645056),
        CellDictionaryOffer(2, "古诗词名句", "人文科学", 16948, 632054),
        CellDictionaryOffer(15128, "法律词汇大全", "社会科学", 4560, 171542),
        CellDictionaryOffer(15127, "财经金融词汇大全", "社会科学", 11379, 408968),
        CellDictionaryOffer(15117, "计算机词汇大全", "工程与应用科学", 10300, 363014),
        CellDictionaryOffer(15118, "建筑词汇大全", "工程与应用科学", 7479, 260250),
        // Subject dictionaries (2026-12-01, he asked for 测绘、船舶、大气科学、GIS…; ids, counts and sizes from each
        // detail page, downloads checked). Sogou's own 词汇大全 where there is one; GIS and 古生物 only have user uploads.
        CellDictionaryOffer(20660, "测绘词汇大全", "工程与应用科学", 2586, 103312, "测绘学"),
        CellDictionaryOffer(65759, "GIS行业词库", "工程与应用科学", 1800, 84182, "地理信息 地理信息系统 测绘"),
        CellDictionaryOffer(15152, "船舶港口词汇大全", "工程与应用科学", 4277, 153392, "船舶工程 港口 航运"),
        CellDictionaryOffer(15121, "电力词汇大全", "工程与应用科学", 19133, 738802, "电气 电气工程"),
        CellDictionaryOffer(15122, "电子词汇大全", "工程与应用科学", 5596, 202236, "电子工程 电子学"),
        CellDictionaryOffer(15154, "道路词汇大全", "工程与应用科学", 4237, 143036, "公路 公路运输 交通"),
        CellDictionaryOffer(15149, "农业词汇大全", "农林渔畜", 8874, 289030, "三农 农学 种植 农业"),
        CellDictionaryOffer(1345, "林业树种名词库", "农林渔畜", 4111, 143186, "林业 树木"),
        CellDictionaryOffer(8165, "常见畜禽品种", "农林渔畜", 363, 21994, "畜牧 畜牧业 家畜 家禽 养殖 三农"),
        CellDictionaryOffer(12947, "兽药饲料", "农林渔畜", 224, 17700, "兽医 兽医学 兽药 畜牧 饲料"),
        CellDictionaryOffer(24696, "动物疫病病名", "农林渔畜", 155, 15998, "兽医 兽医学 传染病 传染病学 动物疫病 畜牧"),
        CellDictionaryOffer(15125, "医学词汇大全", "医学", 90047, 3747198, "解剖 解剖学 生理 生理学 病理 病毒 传染病 传染病学 临床"),
        CellDictionaryOffer(20666, "中外药品名称大全", "医学", 49952, 1861020, "药学 西药 药物 药品 兽药"),
        CellDictionaryOffer(20664, "中医中药大全", "医学", 28428, 994272, "中草药 中药 本草 中药材 方剂"),
        CellDictionaryOffer(173496, "医学中常见寄生虫", "医学", 972, 41476, "寄生虫 寄生虫学 传染病"),
        CellDictionaryOffer(15141, "绘画美术词汇大全", "艺术", 6317, 199374),
        CellDictionaryOffer(20649, "摄影大全", "艺术", 19627, 711412),
        CellDictionaryOffer(15191, "篮球", "运动休闲", 2237, 89004),
        CellDictionaryOffer(15188, "足球", "运动休闲", 8929, 333554),
        CellDictionaryOffer(15201, "饮食大全", "生活", 6918, 251884),
        CellDictionaryOffer(15183, "旅游词汇大全", "生活", 2902, 110862),
        CellDictionaryOffer(20656, "日剧、动漫大全", "娱乐", 15544, 539902),
        CellDictionaryOffer(15153, "汽车词汇大全", "娱乐", 2401, 93744),
    )
}
