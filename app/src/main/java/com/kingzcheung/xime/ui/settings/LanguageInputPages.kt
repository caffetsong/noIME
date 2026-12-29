package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.AlternateEmail
import androidx.compose.material.icons.twotone.EmojiEmotions
import androidx.compose.material.icons.twotone.FontDownload
import androidx.compose.material.icons.twotone.Functions
import androidx.compose.material.icons.twotone.Link
import androidx.compose.material.icons.twotone.Schedule
import androidx.compose.material.icons.twotone.Science
import androidx.compose.material.icons.twotone.SpaceBar
import androidx.compose.material.icons.twotone.Spellcheck
import androidx.compose.material.icons.twotone.Translate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.SettingsPreferences

/*
 * 语言与方案 › 中文输入 / 英文输入（11-02 整理设置）：原来都排在「语言与方案」一页里，约 30 行，模糊音 13 行夹在中间；
 * 现在各占一页，语言与方案只留两行入口。各组、各开关原样搬来，名字、说明、存的值和行为都不变。
 */

/** 中文输入：中文输出、拼音纠错、模糊音。 */
@Composable
fun ChineseInputSettingsContent(onBack: () -> Unit) {
    val list = rememberLazyListState()
    KeyboardSettingsScaffold("中文输入", onBack, preview = true, modifier = Modifier.testTag("chinese-input-settings")) { modifier ->
        SettingsSearchAutoScroll(list)
        LazyColumn(modifier = modifier.settingsGutterScroll(list).testTag("chinese-input-settings-list")
            .padding(horizontal = 16.dp, vertical = 8.dp),
            state = list, verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = keyboardPreviewContentPadding()) {
            item(key = "chinese-output") { ChineseOutputSection() }
            item(key = "neighbor-correction") { NeighborCorrectionSection() }
            item(key = "fuzzy-pinyin") { FuzzyPinyinSection() }
        }
    }
}

/** 英文输入：网址邮箱切英文、自动加空格、邮箱后缀。 */
@Composable
fun EnglishInputSettingsContent(onBack: () -> Unit) {
    val list = rememberLazyListState()
    KeyboardSettingsScaffold("英文输入", onBack, preview = true, modifier = Modifier.testTag("english-input-settings")) { modifier ->
        SettingsSearchAutoScroll(list)
        LazyColumn(modifier = modifier.settingsGutterScroll(list).testTag("english-input-settings-list")
            .padding(horizontal = 16.dp, vertical = 8.dp),
            state = list, verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = keyboardPreviewContentPadding()) {
            item(key = "english-input") { EnglishInputSection() }
        }
    }
}

/** 日语输入：假名输入直出、长音键、日语手写笔顺容错与单字查字、离线日语查词读音。 */
@Composable
fun JapaneseInputSettingsContent(onBack: () -> Unit, onOpenLookup: () -> Unit = {}) {
    val list = rememberLazyListState()
    KeyboardSettingsScaffold("日语输入", onBack, preview = true, modifier = Modifier.testTag("japanese-input-settings")) { modifier ->
        SettingsSearchAutoScroll(list)
        LazyColumn(modifier = modifier.settingsGutterScroll(list).testTag("japanese-input-settings-list")
            .padding(horizontal = 16.dp, vertical = 8.dp),
            state = list, verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = keyboardPreviewContentPadding()) {
            item(key = "japanese-kana") { JapaneseKanaInputSection() }
            item(key = "japanese-handwriting") { JapaneseHandwritingSection() }
            item(key = "japanese-dictionary") { JapaneseDictionarySection(onOpenLookup) }
        }
    }
}

@Composable
private fun JapaneseKanaInputSection() {
    val context = LocalContext.current
    val input = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences()
    var directKana by remember { mutableStateOf(SettingsPreferences.isJapaneseDirectKanaEnabled(context)) }
    var directKatakana by remember { mutableStateOf(SettingsPreferences.isJapaneseDirectKanaKatakana(context)) }
    SettingsSection(title = "假名输入") {
        SettingsToggleItem(Icons.TwoTone.Translate, "假名输入直出",
            "假名键与日语 26 键直接输出假名，不经过汉字转换（适合查词与纯假名场景）",
            checked = directKana, onCheckedChange = {
                directKana = it
                SettingsPreferences.setJapaneseDirectKanaEnabled(context, it)
            })
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Translate, "假名直出默认片假名",
            "开启后直出片假名（アイウ），关闭时直出平假名（あいう）",
            checked = directKatakana,
            lockMessage = "需先打开「假名输入直出」".takeIf { !directKana && !directKatakana },
            onCheckedChange = {
                directKatakana = it
                SettingsPreferences.setJapaneseDirectKanaKatakana(context, it)
            })
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Translate, "假名方向提示",
            "在日语十二键键面上显示四个方向的假名提示",
            checked = input.kanaDirectionHints, onCheckedChange = {
                input.copy(kanaDirectionHints = it).save(context)
            })
        HorizontalDivider()
        JapaneseLongVowelKeySettings(input) { it.save(context) }
    }
}

@Composable
private fun JapaneseHandwritingSection() {
    val context = LocalContext.current
    var visualAssist by remember { mutableStateOf(SettingsPreferences.isJapaneseHandwritingVisualAssistEnabled(context)) }
    var keepInk by remember { mutableStateOf(SettingsPreferences.isJapaneseHandwritingKeepInkEnabled(context)) }
    var showReadings by remember { mutableStateOf(SettingsPreferences.isJapaneseHandwritingReadingsEnabled(context)) }
    SettingsSection(title = "日语手写") {
        SettingsToggleItem(Icons.TwoTone.Spellcheck, "日语手写笔顺容错识别",
            "融合 2D 字形与日本新字体模板，覆盖 3400+ 汉字与假名，写错笔顺或拆笔也能认出",
            checked = visualAssist, onCheckedChange = {
                visualAssist = it
                SettingsPreferences.setJapaneseHandwritingVisualAssistEnabled(context, it)
            })
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.FontDownload, "日语手写单字查字模式",
            "停顿不自动清空画板，边写边出候选与读音，点候选上屏后清空（类似 MOJi 手写）",
            checked = keepInk, onCheckedChange = {
                keepInk = it
                SettingsPreferences.setJapaneseHandwritingKeepInkEnabled(context, it)
            })
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Translate, "日语手写显示汉字读音",
            "在日语手写候选上方显示假名读音",
            checked = showReadings, onCheckedChange = {
                showReadings = it
                SettingsPreferences.setJapaneseHandwritingReadingsEnabled(context, it)
            })
    }
}

@Composable
private fun JapaneseDictionarySection(onOpenLookup: () -> Unit) {
    val context = LocalContext.current
    var candidateReadings by remember { mutableStateOf(SettingsPreferences.isJapaneseCandidateReadingsEnabled(context)) }
    SettingsSection(title = "日语词典") {
        SettingsToggleItem(Icons.TwoTone.Translate, "日语候选显示读音",
            "在日语打字候选旁显示离线词典假名读音（遵循候选注释开关）",
            checked = candidateReadings, onCheckedChange = {
                candidateReadings = it
                SettingsPreferences.setJapaneseCandidateReadingsEnabled(context, it)
            })
        HorizontalDivider()
        SettingsItem(Icons.TwoTone.Translate, "日语词典查词",
            "在词库查词页查看日语词条读音、汉字音训读、画数与联想词",
            onClick = onOpenLookup, showArrow = true)
    }
}

@Composable
private fun ChineseOutputSection() {
    val context = LocalContext.current
    val input = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences()
    val hasCylm = remember(context) {
        val dir = com.kingzcheung.xime.settings.SchemaManager.getRimeDir(context)
        dir.resolve("cylm_model.lm").isFile && dir.resolve("cylm_lexicon.cylx").isFile
    }
    SettingsSection(title = "中文输出") {
        if (hasCylm) {
            SettingsToggleItem(Icons.TwoTone.Translate, "全拼长句备选",
                "打长句时多给一个整句候选",
                checked = input.cylmLongAlternative, onCheckedChange = { input.copy(cylmLongAlternative = it).save(context) })
            HorizontalDivider()
        }
        SettingsToggleItem(Icons.TwoTone.Translate, "繁体输出",
            "候选和上屏都用繁体字",
            checked = input.traditionalOutput, onCheckedChange = { input.copy(traditionalOutput = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.TRADITIONAL)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.FontDownload, "生僻字",
            "在常用字后面给出中文生僻字",
            checked = input.rareCharacters, onCheckedChange = { input.copy(rareCharacters = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.RARE_CHARACTERS)
        CandidateExtraLegend("rare-characters-legend", "chan", listOf("缠", "馋", "产"), "瀺", input.rareCharacters,
            skipped = true)
        HorizontalDivider()
        // 11-20 从生僻字分出来（他：是日语的字就叫日语的字，是什么就叫什么），各自默认关，候选后面注「日」「韩」「粤」。
        SettingsToggleItem(Icons.TwoTone.FontDownload, "日文汉字",
            "在中文字后面给出日本用字和人名地名",
            checked = input.japaneseKanji, onCheckedChange = { input.copy(japaneseKanji = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.JAPANESE_KANJI)
        CandidateExtraLegend("japanese-kanji-legend", "ze", listOf("泽", "则", "责"), "沢", input.japaneseKanji,
            skipped = true)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.FontDownload, "韩文汉字",
            "在中文字后面给出韩国自造的汉字",
            checked = input.koreanHanja, onCheckedChange = { input.copy(koreanHanja = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.KOREAN_HANJA)
        CandidateExtraLegend("korean-hanja-legend", "jia", listOf("家", "加", "假"), "乫", input.koreanHanja,
            skipped = true)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.FontDownload, "粤语字",
            "在中文字后面给出粤语用字",
            checked = input.cantoneseCharacters, onCheckedChange = { input.copy(cantoneseCharacters = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.CANTONESE_CHARACTERS)
        CandidateExtraLegend("cantonese-characters-legend", "qu", listOf("去", "区", "取"), "佢", input.cantoneseCharacters,
            skipped = true)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Schedule, "时间日期候选",
            "打“时间”“日期”“星期”时给出当前时间，首栏最多一个、最早排第三，其余格式在展开页",
            checked = input.datetimeCandidates, onCheckedChange = { input.copy(datetimeCandidates = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.DATETIME)
        val now = remember { java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date()) }
        CandidateExtraLegend("datetime-candidates-legend", "shijian", listOf("时间", "事件"), now, input.datetimeCandidates)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.EmojiEmotions, "候选里显示表情",
            "给出对应的表情，最多一个、最早排第三，长按换肤色",
            checked = input.candidateEmoji, onCheckedChange = { input.copy(candidateEmoji = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.EMOJI)
        CandidateExtraLegend("candidate-emoji-legend", "kaixin", listOf("开心", "凯欣"), "😄", input.candidateEmoji)
        HorizontalDivider()
        var allEmoji by remember { mutableStateOf(SettingsPreferences.isCandidateAllEmojiEnabled(context)) }
        SettingsToggleItem(Icons.TwoTone.EmojiEmotions, "候选显示全部表情",
            "包含非常用及更多新表情（如 🧋、🕴）；关闭时只出常用表情",
            checked = allEmoji, onCheckedChange = {
                allEmoji = it
                SettingsPreferences.setCandidateAllEmojiEnabled(context, it)
            },
            lockMessage = if (input.candidateEmoji) null else "要先打开「候选里显示表情」")
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Functions, "打符号名出符号",
            "打符号名时给出符号，如 加号 +、平方 ²",
            checked = input.symbolNames, onCheckedChange = { input.copy(symbolNames = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.SYMBOL_NAMES)
        CandidateExtraLegend("symbol-names-legend", "sheshidu", listOf("摄氏度"), "℃", input.symbolNames)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Science, "化学式",
            "打物质名时给出化学式，如 硫酸亚铁 FeSO₄",
            checked = input.chemicalFormulas, onCheckedChange = { input.copy(chemicalFormulas = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.CHEMICAL_FORMULAS)
        CandidateExtraLegend("chemical-formulas-legend", "liusuanyatie", listOf("硫酸亚铁"), "FeSO₄", input.chemicalFormulas)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Functions, "希腊字母",
            "打 xita、pi、alpha 时给出 θ、π、α",
            checked = input.greekLetters, onCheckedChange = { input.copy(greekLetters = it).save(context) },
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.GREEK_LETTERS)
        CandidateExtraLegend("greek-letters-legend", "pi", listOf("批", "皮"), "π", input.greekLetters)
    }
}

/** 「英文输入」和「智能联想」共用两项设置，打字补全与空格后联想互不依赖。 */
@Composable
internal fun EnglishSuggestionToggles() {
    val context = LocalContext.current
    var completion by remember { mutableStateOf(SettingsPreferences.isDirectWordCompletionEnabled(context)) }
    SettingsToggleItem(Icons.TwoTone.Translate, "英文补全建议",
        "按已打字母补全英文等单词",
        checked = completion, onCheckedChange = {
            completion = it
            SettingsPreferences.setDirectWordCompletionEnabled(context, it)
        })
    HorizontalDivider()
    EnglishNextWordToggle()
}

/** #101 英文下一词（12-14 起默认开，同中文上屏联想）；输入法每次按空格时读这个开关，改了马上生效。 */
@Composable
private fun EnglishNextWordToggle() {
    val context = LocalContext.current
    val prefs = remember { com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context) }
    var on by remember { mutableStateOf(com.kingzcheung.xime.service.EnglishNextWords.isEnabled(context)) }
    SettingsToggleItem(Icons.TwoTone.Translate, "英文下一词",
        "按空格后提示下一个英文单词",
        checked = on, onCheckedChange = {
            on = it
            prefs.edit().putBoolean(com.kingzcheung.xime.service.EnglishNextWords.PREF_KEY, it).apply()
        })
}

/** #404 打开键盘时退出英文（默认关）；输入法每次进输入框时读这个开关。 */
@Composable
private fun LeaveEnglishOnOpenToggle() {
    val context = LocalContext.current
    val prefs = remember { com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context) }
    var on by remember { mutableStateOf(prefs.getBoolean(com.kingzcheung.xime.settings.LeaveEnglishOnOpen.PREF_KEY, false)) }
    SettingsToggleItem(Icons.TwoTone.Translate, "打开键盘时退出英文",
        "换输入框或回到应用时，从英文切回中文等原来的语言",
        checked = on, onCheckedChange = {
            on = it
            prefs.edit().putBoolean(com.kingzcheung.xime.settings.LeaveEnglishOnOpen.PREF_KEY, it).apply()
        })
}

@Composable
private fun EnglishInputSection() {
    val context = LocalContext.current
    val input = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences()
    SettingsSection(title = "英文输入") {
        SettingsToggleItem(Icons.TwoTone.Link, "网址、邮箱框自动切英文",
            "在网址和邮箱输入框里自动用英文",
            checked = input.addressFieldsEnglish, onCheckedChange = { input.copy(addressFieldsEnglish = it).save(context) })
        HorizontalDivider()
        LeaveEnglishOnOpenToggle()
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.SpaceBar, "选词后自动加空格",
            "英文选词后自动加一个空格",
            checked = input.englishAutoSpace, onCheckedChange = { input.copy(englishAutoSpace = it).save(context) })
        AutoSpaceLegend("english-auto-space-legend", "点 world", "hello world", "|", input.englishAutoSpace)
        HorizontalDivider()
        EnglishSuggestionToggles()
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.SpaceBar, "标点后自动加空格",
            "英文打 , . ? ! 后自动加一个空格",
            checked = input.englishPunctuationSpace, onCheckedChange = { input.copy(englishPunctuationSpace = it).save(context) })
        AutoSpaceLegend("english-punctuation-space-legend", "打 ,", "Hello,", "|", input.englishPunctuationSpace)
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.Spellcheck, "拼错时给正确的词",
            "按键盘上的键距给改对的词，如 fime → fine、thankyou → thank you；只进候选栏，空格照旧",
            checked = input.englishTypoCorrection, onCheckedChange = { input.copy(englishTypoCorrection = it).save(context) })
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.FontDownload, "单独的 i 改成 I",
            "句中单独打的 i 按空格时改成 I",
            checked = input.englishCapitalI, onCheckedChange = { input.copy(englishCapitalI = it).save(context) })
        HorizontalDivider()
        SettingsToggleItem(Icons.TwoTone.AlternateEmail, "打 @ 时给邮箱后缀",
            "打 @ 后给出 gmail.com 等常用后缀",
            checked = input.emailSuffixes, onCheckedChange = { input.copy(emailSuffixes = it).save(context) })
        EmailSuffixLegend(input.emailSuffixes)
    }
}
