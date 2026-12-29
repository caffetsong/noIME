package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.twotone.SwapHoriz
import androidx.compose.material.icons.twotone.OpenWith
import androidx.compose.material.icons.twotone.SpaceBar
import androidx.compose.material.icons.twotone.ContentCut
import androidx.compose.material.icons.twotone.KeyboardCapslock
import androidx.compose.material.icons.twotone.Gesture
import androidx.compose.material.icons.twotone.Abc
import androidx.compose.material.icons.twotone.Spellcheck
import androidx.compose.material.icons.twotone.Hearing
import androidx.compose.material.icons.automirrored.twotone.KeyboardReturn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.SpellingPatches
import com.kingzcheung.xime.settings.TypoEffects
import com.kingzcheung.xime.settings.TypoStrength
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.kingzcheung.xime.ui.keyboard.anyKeySlide
import com.kingzcheung.xime.ui.keyboard.editGestures
import com.kingzcheung.xime.ui.keyboard.englishGestureLayoutKey
import com.kingzcheung.xime.ui.keyboard.gestureLayoutKey
import com.kingzcheung.xime.ui.keyboard.ownGestures
import com.kingzcheung.xime.ui.keyboard.viewedAs
import com.kingzcheung.xime.ui.keyboard.normalizeLetterSwipeDistance
import com.kingzcheung.xime.ui.keyboard.normalizeCandidateDragPercent
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.toggleKeySlide

internal enum class LayoutInputCategory(val route: String, val title: String, val description: String) {
    Qwerty("layout_input_qwerty", "26 键", "中英混输、字母错位、标点键、分词键"),
    Nine("layout_input_nine", "九键与 14 键", "中英混输、拂动选字母、双字母键、假名提示"),
    /** 英文、中文 26 键和九键滑行原来分在 26 键、九键两页三个开关（用户 11-09「三个入口太乱」），合到这一页；存的值不变。 */
    Glide("layout_input_glide", "滑行输入", "英文、中文、九键滑行"),
    ;

    /** 没开日语时不提假名提示（那一项不显示，用户 11-22）。 */
    fun description(japanese: Boolean): String = if (this == Nine && !japanese) "中英混输、拂动选字母、双字母键" else description
}

/** 日语 26 键的长音 ー 放在哪：三张带图例的卡片，默认 L 键（见 JapaneseLongVowelKey）。 */
@Composable
internal fun JapaneseLongVowelKeySettings(
    settings: com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences,
    onChange: (com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences) -> Unit,
) {
    Column(Modifier.settingsSearchAnchor("长音键").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("长音键", style = MaterialTheme.typography.titleSmall)
        Text("日语 26 键上输入 ー 的键",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().choiceCardRowHeight(108.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.kingzcheung.xime.ui.keyboard.JapaneseLongVowelKey.entries.forEach { mode ->
                IllustratedChoiceCard(mode.label, settings.japaneseLongVowelKey == mode,
                    onClick = { onChange(settings.copy(japaneseLongVowelKey = mode)) },
                    modifier = Modifier.weight(1f), tag = "long-vowel-key:${mode.name}") {
                    JapaneseLongVowelIllustration(mode)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LayoutInputSettingsContent(category: LayoutInputCategory, onBack: () -> Unit, onNavigate: (String) -> Unit = {}) {
    val context = LocalContext.current
    val saved = rememberKeyboardInputPreferences()
    var settings by remember(saved) { mutableStateOf(saved) }
    KeyboardSettingsScaffold(category.title, onBack, preview = true, example = when (category) {
        LayoutInputCategory.Qwerty -> com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Example.Letters
        LayoutInputCategory.Nine -> com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Example.Keypad
        LayoutInputCategory.Glide -> com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Example.Letters
    }) { modifier ->
        Column(modifier.settingsVerticalScroll().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when (category) {
                LayoutInputCategory.Qwerty -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // 邻键纠错、模糊音 11-01 搬到「语言与方案」（跟着方案走，九键和 26 键页不再各放一份）。
                SettingsSection(title = "大小写", content = {
                    SettingsToggleItem(Icons.TwoTone.Abc, "首字母大写",
                        "英文等键盘句首字母自动大写",
                        checked = settings.englishSentenceCaps, onCheckedChange = {
                            settings = settings.copy(englishSentenceCaps = it); settings.save(context)
                        })
                    // 大小写的项放在一组（12-20，以前这一项在「按键排列与分词」最后）。
                    HorizontalDivider()
                    // 用户 11-23 转群友：想点一下 Shift 就一直大写。默认关，关着照旧（点一下大写一个字母，连点两下锁定）。
                    SettingsToggleItem(Icons.TwoTone.KeyboardCapslock, "单击 Shift 锁定大写",
                        if (settings.shiftTapLocks) "单击锁定大写，再次点击切换为小写" else "单击仅大写下一个字母，双击锁定大写",
                        checked = settings.shiftTapLocks, onCheckedChange = {
                            settings = settings.copy(shiftTapLocks = it); settings.save(context)
                        })
                })
                // 中英混输 12-01 起全拼、双拼、14 键都有（引擎 mixed_input.cc），九键与 14 键页放同一个开关。
                SettingsSection(title = "混输", content = {
                    SettingsToggleItem(Icons.TwoTone.Abc, "中英混输",
                        // 12-04 他：「中英混输就应该控制那些不常用的词 就不能打出来」。关着时中文候选里只出中文里常用的英文和
                        // 中英混合词（candidate_policy.cc UncommonEnglish），开着全都能打。
                        "全拼和双拼支持中英文整句输入。关闭后，仅保留中文中常用的英文词，如 ok、bug、B站。",
                        checked = settings.mixedInput, onCheckedChange = {
                            settings = settings.copy(mixedInput = it); settings.save(context)
                        }, costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.MIXED_INPUT)
                })
                SettingsSection(title = "按键排列与分词", content = {
                    val activeSchemaId = remember(context) { SettingsPreferences.getCurrentSchema(context) }
                    val schemeUsesSemicolon = remember(activeSchemaId) {
                        com.kingzcheung.xime.settings.DoublePinyinSchemes.usesSemicolon(activeSchemaId)
                    }
                    val middleRowSemicolonOn = if (schemeUsesSemicolon) !settings.doublePinyinSemicolonOnShift else settings.qwertySemicolonKey
                    val semicolonShiftLock = if (schemeUsesSemicolon && middleRowSemicolonOn) {
                        com.kingzcheung.xime.ui.keyboard.InputGestureLocks.lockFor(
                            settings, com.kingzcheung.xime.ui.keyboard.InputGestureLock.Option.SEMICOLON_ON_SHIFT, true
                        )?.message
                    } else null
                    QwertyStaggerSettings(
                        settings = settings,
                        semicolonAlignedLock = when {
                            schemeUsesSemicolon && middleRowSemicolonOn -> "当前双拼方案默认在中排显示分号键，第一排与第二排同为 10 键，自动锁定对齐排列"
                            middleRowSemicolonOn -> "已开启「中排显示分号键」，第一排与第二排同为 10 键，自动锁定对齐排列"
                            else -> null
                        },
                    ) { settings = it; it.save(context) }
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.SpaceBar, "中排显示分号键",
                        if (schemeUsesSemicolon)
                            "微软双拼等需用分号打 ing 的方案默认开启；关闭后将 ing 移至 Shift 键（第二排与第一排同为 10 键时自动锁定对齐排列）"
                        else
                            "在 L 右侧增加分号键（第二排与第一排同为 10 键，自动锁定对齐排列；可用于标点、微软双拼或辅助码引导）",
                        checked = middleRowSemicolonOn,
                        lockMessage = semicolonShiftLock,
                        onCheckedChange = { on ->
                            if (schemeUsesSemicolon) {
                                com.kingzcheung.xime.settings.KeysConfigHelper.setSemicolonOnShift(!on)
                                settings = settings.copy(doublePinyinSemicolonOnShift = !on); settings.save(context)
                            } else {
                                com.kingzcheung.xime.settings.KeysConfigHelper.setQwertySemicolonKey(on)
                                settings = settings.copy(qwertySemicolonKey = on); settings.save(context)
                            }
                        })
                    HorizontalDivider()
                    Column(Modifier.settingsSearchAnchor("空格两侧的标点").padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("空格两侧的标点", style = MaterialTheme.typography.titleSmall)
                        Text("空格左右各放一个标点键", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        SpacePunctuationIllustration(settings.qwertyCommaKey, settings.qwertyPeriodKey)
                    }
                    SettingsToggleItem(Icons.TwoTone.SpaceBar, "空格左侧逗号键", "关闭后空格向左加宽。",
                        checked = settings.qwertyCommaKey, onCheckedChange = {
                            settings = settings.copy(qwertyCommaKey = it); settings.save(context)
                        })
                    SettingsToggleItem(Icons.TwoTone.SpaceBar, "空格右侧句号键", "开启后空格让出一个键宽。",
                        checked = settings.qwertyPeriodKey, onCheckedChange = {
                            settings = settings.copy(qwertyPeriodKey = it); settings.save(context)
                        })
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.SpaceBar, "123 和 !@# 对调",
                        "底排 123 在左、!@# 在右，符号页和数字页跟着对调",
                        checked = settings.swapModeKeys, onCheckedChange = {
                            settings = settings.copy(swapModeKeys = it); settings.save(context)
                        })
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.Gesture, "底排标点固定上滑",
                        "空格两侧的标点键总是上滑输入角标",
                        checked = settings.bottomPunctuationSwipeUp, onCheckedChange = {
                            settings = settings.copy(bottomPunctuationSwipeUp = it); settings.save(context)
                        })
                    HorizontalDivider()
                    // 逗号键分词（默认关）：带分词的标点键不跟角标方向翻，' 画在左下角，分词总是下滑、上滑是副标点
                    //（KeyboardLayout PunctuationKey 的 swipeDownText）。说明以前按「反转上下滑方向」写成上滑，和键盘不符（#1032）。
                    SettingsToggleItem(Icons.TwoTone.ContentCut, "逗号键分词",
                        "打拼音、仓颉时在逗号键上下滑插入分词符 '",
                        checked = settings.syllableSplitKey, onCheckedChange = {
                            settings = settings.copy(syllableSplitKey = it); settings.save(context)
                        })
                    SyllableSplitKeyLegend(settings.syllableSplitKey, settings.qwertyCommaKey, settings.qwertyPeriodKey,
                        reversed = true)
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.ContentCut, "Shift 键分词",
                        "打拼音时 Shift 键变成分词键（仓颉组字时默认开启）",
                        checked = settings.shiftSyllableSplit, onCheckedChange = {
                            settings = settings.copy(shiftSyllableSplit = it); settings.save(context)
                        },
                        // 和微软双拼的「ing 放在 Shift 键上」互锁：打字时都要占 Shift 键。
                        lockMessage = com.kingzcheung.xime.ui.keyboard.InputGestureLocks.lockFor(settings, com.kingzcheung.xime.ui.keyboard.InputGestureLock.Option.SHIFT_SYLLABLE_SPLIT, true)
                            ?.takeIf { !settings.shiftSyllableSplit }?.message)
                    ShiftSyllableSplitLegend(settings.shiftSyllableSplit)
                    // 长音键只有日语 26 键用：没开日语不显示（用户 11-22）。
                    if (com.kingzcheung.xime.settings.LanguagePreferences.japaneseOn(context)) {
                        HorizontalDivider()
                        JapaneseLongVowelKeySettings(settings) { settings = it; it.save(context) }
                    }
                })
                }
                LayoutInputCategory.Nine -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    // 和 26 键页是同一个开关（九键还没有中英混输）。
                    SettingsSection(title = "14 键混输", content = {
                        SettingsToggleItem(Icons.TwoTone.Abc, "中英混输",
                            "14 键支持中英文整句输入，九键不支持。关闭后，九键和 14 键仅保留中文中常用的英文词，如 ok、bug、B站。",
                            checked = settings.mixedInput, onCheckedChange = {
                                settings = settings.copy(mixedInput = it); settings.save(context)
                            }, costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.MIXED_INPUT)
                    })
                    SettingsSection(title = "九键按键", content = {
                        // 用户 11-15：很多人要去掉 0 键换大回车。默认关，原来的排法不变；说明照开关和角标设置写实际能做什么。
                        // 12-07：原来九键、笔画各一个同名开关（笔画那个 11-17 照九键加的），两种键盘用的是同一个 0 键位置，
                        // 合成一个，九键和笔画一起生效（各种布局默认都有，不一个一个加）。存的仍是两个值，键盘读法不变。
                        SettingsToggleItem(Icons.AutoMirrored.TwoTone.KeyboardReturn, "去掉 0 键，回车加高",
                            "九键和笔画都生效。" + t9MergeZeroSubtitle(com.kingzcheung.xime.ui.keyboard.KeySlide.CORNER in settings.keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9], settings.reverseSymbolSwipe),
                            checked = settings.t9MergeZeroIntoEnter || settings.strokeMergeZeroIntoEnter, onCheckedChange = {
                                settings = settings.copy(t9MergeZeroIntoEnter = it, strokeMergeZeroIntoEnter = it); settings.save(context)
                            })
                        HorizontalDivider()
                        // 别人提、他要进 1.15.105（11-22），默认关。和「上滑取消」互锁：都用空格往上滑（见 InputGestureLocks）。
                        SettingsToggleItem(Icons.TwoTone.SpaceBar, "空格上滑输入 0",
                            t9SpaceUpZeroSubtitle(settings.t9MergeZeroIntoEnter),
                            checked = settings.t9SpaceSwipeUpZero, onCheckedChange = {
                                settings = settings.copy(t9SpaceSwipeUpZero = it); settings.save(context)
                            },
                            lockMessage = com.kingzcheung.xime.ui.keyboard.InputGestureLocks.lockFor(settings,
                                com.kingzcheung.xime.ui.keyboard.InputGestureLock.Option.T9_SPACE_UP_ZERO, true)
                                ?.takeIf { !settings.t9SpaceSwipeUpZero }?.message)
                    })
                    // 用户 11-17 转来：笔画键盘的 0 键用的也是九键那个键，给它一个同款开关。默认关，原来的排法不变。
                    SettingsSection(title = "笔画按键", content = {
                        // 「去掉 0 键，回车加高」12-07 并进上面九键那一个，笔画跟着生效。
                        StrokeGlyphPreeditToggle()
                    })
                    SettingsSection(title = "九键手势", content = {
                        // 12-13：就是「按键与手势 › 键上手势」里九键的「拂动选字母」，只改九键（12-18 输入角标照留，上下滑被占时角标只长按）。
                        SettingsToggleItem(Icons.TwoTone.OpenWith, "拂动选字母",
                            "上下左右滑出这个键的字母，数字改为长按；和九键滑行、左右滑移动光标不能同时开，开它会关掉它们",
                            checked = com.kingzcheung.xime.ui.keyboard.KeySlide.KEY_LETTERS in settings.keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9], onCheckedChange = {
                                settings = settings.toggleKeySlide(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9, com.kingzcheung.xime.ui.keyboard.KeySlide.KEY_LETTERS, it)
                                settings.save(context)
                            })
                        HorizontalDivider()
                        KeyEditorJumpRow(
                            title = "九键滑动动作与左栏符号",
                            detail = "1–9 键上下滑动作、左栏符号与反转上下滑方向，都在「$KEY_EDITOR_TITLE」里",
                            tag = "t9-key-editor-jump",
                            symbolTarget = com.kingzcheung.xime.ui.keyboard.SideSymbolTarget.T9.key,
                        )
                        HorizontalDivider()
                        Column(Modifier.settingsSearchAnchor("拖到候选选词的距离").padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text("拖到候选选词的距离：键盘的 ${settings.candidateDragPercent.toInt()}%", style = MaterialTheme.typography.titleSmall)
                            Slider(value = settings.candidateDragPercent,
                                modifier = Modifier.testTag("t9-candidate-drag-percent"),
                                // 去掉了 0 键就没有「下一项」可拖，这项不起作用：置灰并写明。
                                enabled = !settings.t9MergeZeroIntoEnter,
                                valueRange = 20f..80f, steps = 5,
                                onValueChange = { settings = settings.copy(candidateDragPercent = normalizeCandidateDragPercent(it)) },
                                onValueChangeFinished = { settings.save(context) })
                            Text(if (settings.t9MergeZeroIntoEnter) "已去掉 0 键，这项不起作用"
                                else "拖动「下一项」超过设定距离时选词",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    })
                    SettingsSection(title = "双字母键", content = {
                        // 正在用的合并键布局单独设置过就改它自己那份，否则改整个合并键（12-18）。
                        val mergedKey = remember { com.kingzcheung.xime.settings.InputProfiles.current(SettingsPreferences.getCurrentSchema(context)).gestureLayoutKey }
                        val mergedOwn = settings.ownGestures(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.MERGED, mergedKey) != null
                        SettingsToggleItem(Icons.TwoTone.SwapHoriz, "左右滑选字母",
                            "双字母键左滑输入左边的字母，右滑输入右边的，上下滑照常出角标；和打拼音时划笔画、键上手写、左右滑移动光标不能同时开" +
                                if (mergedOwn) "。现在改的是单独设置过的「${gestureLayoutName(mergedKey)}」" else "",
                            checked = com.kingzcheung.xime.ui.keyboard.KeySlide.KEY_LETTERS in settings.viewedAs(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.MERGED, mergedKey).keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.MERGED], onCheckedChange = { on ->
                                settings = settings.editGestures(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.MERGED, mergedKey) { toggleKeySlide(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.MERGED, com.kingzcheung.xime.ui.keyboard.KeySlide.KEY_LETTERS, on) }
                                settings.save(context)
                            })
                        SettingsJumpText("每个键盘开哪几种键上手势、角标怎么输入、选字母与拂动距离在「按键与手势 › 键上手势」。",
                            jumps = listOf("按键与手势 › 键上手势"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 56.dp, end = 16.dp, bottom = 12.dp))
                    })
                    InputExperienceSettings(setOf(InputExperiencePart.FLICK_DISC, InputExperiencePart.KANA),
                        if (com.kingzcheung.xime.settings.LanguagePreferences.japaneseOn(context)) "拂动与假名提示" else "拂动提示")
                }
                LayoutInputCategory.Glide -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // 三个布局各一行，存的还是原来三个开关（glide_typing_v2、glide_typing_chinese、t9_glide_typing），默认值不变。
                // 12-13：三行就是三个键盘各自「键上滑动」选「滑行」；开一个只换掉那个键盘原来的滑动，别的键盘不变，没有锁。
                SettingsSection(title = "布局", content = {
                    val englishKey = remember { englishGestureLayoutKey() }
                    SettingsToggleItem(Icons.TwoTone.Gesture, "英文滑行",
                        "在英文键盘上划过字母输入整个单词；英文键盘的角标改为长按",
                        // 英文键盘单独设置过就改它自己那份（12-18）。
                        checked = com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE in settings.viewedAs(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.OTHER_LETTERS, englishKey).keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.OTHER_LETTERS], onCheckedChange = { on ->
                            settings = settings.editGestures(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.OTHER_LETTERS, englishKey) { toggleKeySlide(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.OTHER_LETTERS, com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE, on) }
                            settings.save(context)
                        },
                        costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.GLIDE_TYPING)
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.Gesture, "中文滑行",
                        "在全拼、双拼 26 键上划过拼音输入词语；这个键盘的角标改为长按，笔画、手写不再在它上面",
                        checked = com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE in settings.keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.CHINESE_LETTERS], onCheckedChange = {
                            settings = settings.toggleKeySlide(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.CHINESE_LETTERS, com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE, it)
                            settings.save(context)
                        },
                        costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.CHINESE_GLIDE)
                    ExternalGlideSchemeItems(settings) { settings = it; it.save(context) }
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.Gesture, "九键滑行",
                        "在九键上一笔划过几个键输入词语，2～9 键的角标改为长按输入",
                        checked = com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE in settings.keySlides[com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9], onCheckedChange = {
                            settings = settings.toggleKeySlide(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9, com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE, it)
                            settings.save(context)
                        },
                        costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.T9_GLIDE)
                })
                SettingsSection(title = "选项", content = {
                    // 别的用户 11-02 提的（用惯 Gboard）：默认关；英文、中文、九键滑行都没开时没有作用，关着就置灰。
                    SettingsToggleItem(Icons.TwoTone.Gesture, "滑行时实时显示词",
                        "滑行时边划边显示认出的词",
                        checked = settings.glidePreview, onCheckedChange = {
                            settings = settings.copy(glidePreview = it); settings.save(context)
                        },
                        lockMessage = "需先打开任意滑行输入"
                            .takeIf { !settings.glidePreview && !settings.anyKeySlide(com.kingzcheung.xime.ui.keyboard.KeySlide.GLIDE) },
                        costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.GLIDE_PREVIEW)
                    HorizontalDivider()
                    SettingsToggleItem(Icons.TwoTone.Gesture, "逐字删除中文滑行",
                        "删除键一次删掉滑行输入的一个字",
                        checked = settings.deleteChineseGlideCharacter, onCheckedChange = {
                            settings = settings.copy(deleteChineseGlideCharacter = it); settings.save(context)
                        })
                })
                SettingsSection(title = "贡献", content = { GlidePracticeItem { onNavigate(SettingsRoutes.GlideContribute) } })
                }
            }
            SettingsJumpText((if (category == LayoutInputCategory.Glide) "" else "滑行在「键盘布局 › 滑行输入」；") +
                "分体见「键盘布局」；改键、角标见「键盘布局 › 自定义按键」；光标见「按键与手势」；字号见「主题与外观 › 按键字号」；纠错、模糊音见「语言与方案 › 中文输入」。",
                jumps = listOf("键盘布局 › 滑行输入", "键盘布局", "键盘布局 › 自定义按键", "按键与手势", "主题与外观 › 按键字号", "语言与方案 › 中文输入"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


/**
 * 拼音纠错（11-03 统一）：每种纠错一行，全拼、双拼共用，不再各管各的（以前「邻键纠错」只管全拼、双拼另有一行，
 * 顺序、多键、漏键藏在「邻键纠错」里看不见）。存的值不变：「邻键纠错」「双拼邻键纠错」沿用原来的键；顺序、多键、漏键
 * 是新键，默认开，同以前的效果。哪种在哪个键盘起作用见 [TypoCorrectionSupport]；用不上的灰掉并写原因。
 */
@Composable
internal fun NeighborCorrectionSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = rememberKeyboardInputPreferences()
    val support = remember { runCatching { TypoCorrectionSupport.of(context) }.getOrDefault(TypoCorrectionSupport.ALL) }
    val defaults = com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences()
    // 「双拼邻键纠错」只给用双拼的人，或改过它的人（方便关回去）。
    val showDouble = support.doublePinyin || settings.doublePinyinCorrection != defaults.doublePinyinCorrection
    var typos by remember { mutableStateOf(SpellingPatches.Typo.entries.associateWith { SpellingPatches.typo(context, it) }) }
    val needsNeighbor = if (settings.neighborCorrection) null else "要先打开「邻键纠错」"
    // 双拼 26 键停一下后也补顺序、多键（只有同一个键多按一下）、漏键三种（11-16）。
    // 14 键全拼停一下后也补顺序、多键、漏键三种（11-20）。
    val fullOrDouble = if (support.fullPinyin || support.doublePinyin || support.merged14) null else "只用于 26 键全拼、双拼、14 键"
    // 九键全拼停一下后也补邻键、顺序、漏键三种（多键没有）。
    val anyKeyboard = if (support.fullPinyin || support.doublePinyin || support.nineKey || support.merged14) null
        else "只用于 26 键全拼、双拼、九键、14 键"
    // 强度（11-16）：邻键纠错和九键各一条滑条，每一档下面写实测效果；最后几行是现在这种开关和强度组合测出来的效果。
    val on = typos.filterValues { it }.keys
    var lead by remember { mutableStateOf(TypoStrength.lead(context)) }
    var digit by remember { mutableStateOf(TypoStrength.digit(context)) }
    val effects by produceState<TypoEffects.Table?>(null) {
        value = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { TypoEffects.table(context) }.getOrNull() }
    }
    SettingsSection(title = "拼音纠错", content = {
        Text("打错时也给出想打的词，原来的候选还在", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        SettingsToggleItem(Icons.TwoTone.Spellcheck, "邻键纠错",
            "按到旁边的键时也能出想打的词",
            checked = settings.neighborCorrection, onCheckedChange = {
                settings.copy(neighborCorrection = it).save(context)
            }, lockMessage = anyKeyboard,
            costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.NEIGHBOR_CORRECTION)
        if (settings.neighborCorrection && (support.fullPinyin || support.merged14 || (support.doublePinyin && settings.doublePinyinCorrection))) {
            TypoLevelSlider("邻键纠错强度", TypoStrength.Lead.entries, lead, { it.title },
                "越保守，纠正的词越少排到第一",
                effect = { level -> if (support.fullPinyin) effects?.let { TypoEffects.leadText(it.fullPinyin, level, on) } else null },
                tag = "typo-lead-strength") { chosen ->
                TypoStrength.setLead(context, chosen)
                lead = chosen
                scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
            }
        }
        if (showDouble) {
            HorizontalDivider()
            SettingsToggleItem(Icons.TwoTone.Spellcheck, "双拼邻键纠错",
                "双拼按到旁边的键时也能出想打的词",
                checked = settings.doublePinyinCorrection, onCheckedChange = {
                    settings.copy(doublePinyinCorrection = it).save(context)
                    scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
                }, lockMessage = needsNeighbor,
                costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.DOUBLE_PINYIN_CORRECTION)
        }
        SpellingPatches.Typo.entries.forEach { typo ->
            HorizontalDivider()
            SettingsToggleItem(Icons.TwoTone.Spellcheck, typo.title, typoCaption(typo),
                checked = typos.getValue(typo), onCheckedChange = { on ->
                    SpellingPatches.setTypo(context, typo, on)
                    typos = typos + (typo to on)
                    scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
                }, lockMessage = (if (typo == SpellingPatches.Typo.EXTRA) fullOrDouble else anyKeyboard)
                    ?: if (typo == SpellingPatches.Typo.OMISSION) null else needsNeighbor,
                costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.typo(typo),
                extraCost = {
                    val text = if (support.fullPinyin) effects?.let { TypoEffects.typoText(it.fullPinyin, typo, settings.neighborCorrection, lead, on) } else null
                    if (text != null) TypoEffectNote(text, "typo-effect:${typo.key}")
                })
        }
        if (support.nineKey) {
            HorizontalDivider()
            // 11-30 他要的：做成开关，说明里写打字慢多少（性能表里这一项的中位数，平板实测后更新）。
            val typingCost = rememberPerformanceCostSource()?.device?.items
                ?.get(com.kingzcheung.xime.settings.PerformanceCosts.Item.T9_TYPING_CORRECTION.id)?.keyMs
            SettingsToggleItem(Icons.TwoTone.Spellcheck, "九键打字时纠错",
                "按到旁边的键、多按一下，不用停下就纠回" +
                    (typingCost?.let { "；打字约慢 ${kotlin.math.round(it).toInt().coerceAtLeast(1)} ms" } ?: ""),
                checked = settings.t9TypingCorrection, onCheckedChange = {
                    settings.copy(t9TypingCorrection = it).save(context)
                },
                costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.T9_TYPING_CORRECTION)
            HorizontalDivider()
            TypoLevelSlider("九键纠错强度", TypoStrength.Digit.entries, digit, { it.title },
                "九键停顿后给出纠正的多少",
                effect = { level -> effects?.let { TypoEffects.digitText(it.nineKey, level) } }, tag = "typo-t9-strength") { chosen ->
                TypoStrength.setDigit(context, chosen)
                digit = chosen
                scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
            }
        }
        val summary = if (!support.fullPinyin) emptyList<String>() else effects?.let {
            TypoEffects.summary(it.fullPinyin, settings.neighborCorrection, lead, on)
        }.orEmpty()
        if (summary.isNotEmpty()) {
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(16.dp).testTag("typo-effect-summary"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("当前设置的效果", style = MaterialTheme.typography.bodyMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                summary.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                // 速度只跟开关有关，强度不改每键的工作量（各档实测每键耗时一样）。
                val costs = buildSet<com.kingzcheung.xime.settings.PerformanceCosts.Item> {
                    if (settings.neighborCorrection) add(com.kingzcheung.xime.settings.PerformanceCosts.Item.NEIGHBOR_CORRECTION)
                    on.forEach { typo ->
                        if (typo == SpellingPatches.Typo.OMISSION || settings.neighborCorrection)
                            add(com.kingzcheung.xime.settings.PerformanceCosts.Item.typo(typo))
                    }
                }
                PerformanceCostTotalNote(costs, label = "性能开销(开着的 ${costs.size} 种合计)", tag = "typo-correction")
            }
        }
    })
}

/** 开关说明下面的实测效果一行，样式同 [PerformanceCostNote]。 */
@Composable
private fun TypoEffectNote(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp).testTag(tag))
}

/**
 * 纠错强度的滑条：标题 + 当前档名，一句说明，滑条，两端档名，最下面是滑到的那一档的实测效果（拖动中就换）。
 * 写法同「性能与省电」里空闲释放的滑条（松手时按滑块位置取值）。
 */
@Composable
private fun <T> TypoLevelSlider(
    title: String, levels: List<T>, current: T, label: (T) -> String, description: String,
    effect: (T) -> String?, tag: String, onChoose: (T) -> Unit,
) {
    var position by remember(current) { mutableStateOf(levels.indexOf(current).coerceAtLeast(0).toFloat()) }
    val shown = levels[position.roundToInt().coerceIn(levels.indices)]
    Column(Modifier.settingsSearchAnchor(title).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Text(label(shown), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = position, onValueChange = { position = it }, modifier = Modifier.testTag(tag),
            onValueChangeFinished = {
                val chosen = levels[position.roundToInt().coerceIn(levels.indices)]
                if (chosen != current) onChoose(chosen)
            },
            valueRange = 0f..(levels.size - 1).toFloat(), steps = levels.size - 2)
        Row(Modifier.fillMaxWidth()) {
            Text(label(levels.first()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(label(levels.last()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        effect(shown)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("$tag-effect"))
        }
    }
}

private fun typoCaption(typo: SpellingPatches.Typo): String = when (typo) {
    SpellingPatches.Typo.TRANSPOSITION -> "两个字母打反也能出想打的词，如 shenem 出“什么”"
    SpellingPatches.Typo.EXTRA -> "多按了一个键也能出想打的词，如 woomen 出“我们”"
    SpellingPatches.Typo.OMISSION -> "漏打一个字母也能出想打的词，如 chengong 出“成功”"
}

/** 已启用的中文方案里有没有 26 键全拼、26 键双拼、九键全拼、14 键全拼：纠错只在这几种上起作用（九键只有邻键、顺序、漏键，停一下才出；双拼、14 键的顺序、多键、漏键也是停一下才出），都没有时对应的开关灰掉。 */
internal data class TypoCorrectionSupport(val fullPinyin: Boolean, val doublePinyin: Boolean, val nineKey: Boolean = false,
                                          val merged14: Boolean = false) {
    companion object {
        val ALL = TypoCorrectionSupport(fullPinyin = true, doublePinyin = true, nineKey = true, merged14 = true)

        fun of(context: android.content.Context): TypoCorrectionSupport =
            of(com.kingzcheung.xime.settings.SchemaManager.getEnabledSchemas(context) + SettingsPreferences.getCurrentSchema(context))

        fun of(schemas: Collection<String>): TypoCorrectionSupport {
            val chinese = schemas.distinct().map { com.kingzcheung.xime.settings.InputProfiles.describe(it) }
                .filter { it.language == com.kingzcheung.xime.settings.InputLanguage.CHINESE }
            val profiles = chinese.filter { it.layout.kind == com.kingzcheung.xime.settings.LayoutKind.ALPHABETIC }
            return TypoCorrectionSupport(
                fullPinyin = profiles.any { it.scheme == com.kingzcheung.xime.settings.InputScheme.PINYIN },
                doublePinyin = profiles.any { it.scheme == com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN },
                // 九键双拼不算：它不用九键全拼的数字纠错表。
                nineKey = chinese.any { it.layout.kind == com.kingzcheung.xime.settings.LayoutKind.T9 &&
                    it.scheme == com.kingzcheung.xime.settings.InputScheme.PINYIN },
                // 14 键双拼不算：它没有停顿纠错索引。
                merged14 = chinese.any { it.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14 &&
                    it.scheme == com.kingzcheung.xime.settings.InputScheme.PINYIN })
        }
    }
}

/** 模糊音：每组一行开关，默认全关；改了在后台写方案补丁，输入法重新部署后生效（见 [SpellingPatches]）。放在「语言与方案」。 */
@Composable
internal fun FuzzyPinyinSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(SpellingPatches.fuzzy(context)) }
    var doublePinyin by remember { mutableStateOf(SpellingPatches.fuzzyDoublePinyin(context)) }
    var t9Digits by remember { mutableStateOf(SpellingPatches.fuzzyT9Digits(context)) }
    // 现在打的是双拼而开关关着：下面各组对双拼不起作用（10-31 反馈小鹤 bkgr 出不来宾馆）。
    val usingDoublePinyin = remember { runCatching { SpellingPatches.usingDoublePinyin(context) }.getOrDefault(false) }
    // 「模糊音也用于双拼」默认开；11-01 起只给关掉过它的人显示，好让他们开回来（用户 11-01 批准）。
    val showDoublePinyinSwitch = remember { !doublePinyin }
    // 正在用九键、开了模糊音组却没开「九键按数字也模糊」：按数字时候选不模糊，只在左栏多给近音读音（11-25 群友「模糊音设置无效」）。
    val usingNineKey = remember { runCatching { SpellingPatches.usingNineKey(context) }.getOrDefault(false) }
    Column(Modifier.settingsSearchAnchor("模糊音")) {
        SettingsSection(title = "模糊音", content = {
            Text("九键左栏会合并同键近音读法，点对应音节就能同时选模糊音候选。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            // 用户 11-02：九键按数字也模糊很耗性能，做成开关、默认关，开关和每组下面写实测代价，卡了自己关。
            SettingsToggleItem(Icons.TwoTone.Hearing, "九键按数字也模糊",
                "九键按数字时也用下面开着的模糊音，开得越多越慢",
                checked = t9Digits, onCheckedChange = { on ->
                    SpellingPatches.setFuzzyT9Digits(context, on)
                    t9Digits = on
                    scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
                },
                // 它只把下面开着的组用到数字上；一组都没开时没有效果，置灰写明（存的值不变）。
                lockMessage = if (enabled.isEmpty()) "下面至少开一组才起作用" else null,
                extraCost = {
                    PerformanceCostTotalNote(enabled.mapTo(linkedSetOf()) { com.kingzcheung.xime.settings.PerformanceCosts.Item.t9Fuzzy(it) },
                        label = "性能开销(已开的 ${enabled.size} 组合计)", tag = "t9-fuzzy-digits")
                })
            if (usingNineKey && (!usingDoublePinyin || doublePinyin) && !t9Digits && enabled.isNotEmpty()) Text(
                "现在点左栏才会合并近音。打开后，直接按数字也会列出近音词。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp).testTag("fuzzy-nine-key-hint"))
            if (showDoublePinyinSwitch) {
                HorizontalDivider()
                SettingsToggleItem(Icons.TwoTone.Hearing, "模糊音也用于双拼",
                    "双拼也用下面的模糊音",
                    checked = doublePinyin, onCheckedChange = { on ->
                        SpellingPatches.setFuzzyDoublePinyin(context, on)
                        doublePinyin = on
                        scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
                    })
                if (usingDoublePinyin && !doublePinyin) Text("打开上面的开关后，双拼才用模糊音",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp).testTag("fuzzy-double-pinyin-hint"))
            }
            SpellingPatches.Fuzzy.entries.forEach { item ->
                HorizontalDivider()
                SettingsToggleItem(Icons.TwoTone.Hearing, item.title, item.example,
                    checked = item in enabled, onCheckedChange = { on ->
                        SpellingPatches.setFuzzy(context, item, on)
                        enabled = SpellingPatches.fuzzy(context)
                        scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
                    }, costItem = com.kingzcheung.xime.settings.PerformanceCosts.Item.fuzzy(item),
                    // 「九键按数字也模糊」开着时，再写这一组在九键上的代价（另在九键上实测）。
                    extraCost = if (!t9Digits) null else {
                        { PerformanceCostNote(com.kingzcheung.xime.settings.PerformanceCosts.Item.t9Fuzzy(item), label = "九键性能开销") }
                    })
            }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QwertyStaggerSettings(
    settings: com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences,
    semicolonAlignedLock: String? = null,
    onChange: (com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences) -> Unit,
) {
    val modes = com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.entries
    val locked = semicolonAlignedLock != null
    val shownMode = if (locked) com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.PHONE else settings.qwertyStagger
    Column(Modifier.settingsSearchAnchor("三行字母错位").padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("三行字母错位", style = MaterialTheme.typography.titleSmall)
        Text(semicolonAlignedLock ?: "三行字母左右错开的方式", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().choiceCardRowHeight(108.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            modes.forEach { mode ->
                IllustratedChoiceCard(mode.label, shownMode == mode,
                    onClick = { if (!locked) onChange(settings.copy(qwertyStagger = mode)) },
                    enabled = !locked,
                    modifier = Modifier.weight(1f), tag = "qwerty-stagger:${mode.name}") {
                    QwertyStaggerIllustration(when (mode) {
                        com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.PHYSICAL -> 1f
                        com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.PHONE -> 0f
                        com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.CUSTOM -> settings.qwertyStaggerCustom
                        com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.AUTO -> 0.5f
                    })
                }
            }
        }
        if (!locked && settings.qwertyStagger == com.kingzcheung.xime.ui.keyboard.QwertyStaggerMode.CUSTOM) {
            var custom by remember(settings.qwertyStaggerCustom) { mutableStateOf(settings.qwertyStaggerCustom) }
            var sliderWidth by remember { mutableIntStateOf(0) }
            var draggingEdge by remember { mutableStateOf<Float?>(null) }
            val currentSettings by rememberUpdatedState(settings)
            val currentOnChange by rememberUpdatedState(onChange)
            fun Modifier.edgeDrag(endpoint: Float): Modifier {
                if (draggingEdge != endpoint && kotlin.math.abs(-custom - endpoint) > 0.0001f) return this
                return pointerInput(sliderWidth, endpoint) {
                    var sliderValue = endpoint
                    detectHorizontalDragGestures(
                        onDragStart = { draggingEdge = endpoint; sliderValue = -custom },
                        onHorizontalDrag = { change, distance ->
                            if (sliderWidth > 0) {
                                sliderValue = (sliderValue + 2f * distance / sliderWidth).coerceIn(-1f, 1f)
                                custom = com.kingzcheung.xime.ui.keyboard.customStaggerFromSlider(sliderValue)
                                change.consume()
                            }
                        },
                        onDragEnd = {
                            currentOnChange(currentSettings.copy(qwertyStaggerCustom = custom))
                            draggingEdge = null
                        },
                        onDragCancel = { draggingEdge = null },
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Box(Modifier.height(48.dp).edgeDrag(-1f), contentAlignment = Alignment.Center) {
                    Text("向左", style = MaterialTheme.typography.bodySmall)
                }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Slider(value = -custom, onValueChange = { custom = com.kingzcheung.xime.ui.keyboard.customStaggerFromSlider(it) },
                            onValueChangeFinished = { onChange(settings.copy(qwertyStaggerCustom = custom)) },
                            valueRange = com.kingzcheung.xime.ui.keyboard.QWERTY_STAGGER_MIN..com.kingzcheung.xime.ui.keyboard.QWERTY_STAGGER_MAX,
                            track = { sliderState -> SliderDefaults.Track(sliderState = sliderState, drawStopIndicator = {}) },
                            modifier = Modifier.fillMaxWidth().onSizeChanged { sliderWidth = it.width }.testTag("qwerty-stagger-custom"))
                        Box(Modifier.size(4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
                    }
                    Text("S 与 Z 对齐", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.height(48.dp).edgeDrag(1f), contentAlignment = Alignment.Center) {
                    Text("向右", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/**
 * 「去掉 0 键，回车加高」的说明：照实写开了以后少了什么、0 去哪打。
 * 回车上打 0 和 1～9 的数字角标同一个方向（跟「反转上下滑方向」），关了「上下滑输入符号」就不接。
 */
/** 笔画键盘「去掉 0 键，回车加高」的说明：笔画的 0 键打字时也是「下一项」（11-18），去掉后和九键一样没有。 */
internal fun strokeMergeZeroSubtitle(cornerSymbolInput: Boolean, reverseSymbolSwipe: Boolean): String {
    val zero = if (cornerSymbolInput) "0 改在回车上${if (reverseSymbolSwipe) "上滑" else "下滑"}输入" else "0 到数字键盘里打"
    return "没有「下一项」键，$zero"
}

internal fun t9MergeZeroSubtitle(cornerSymbolInput: Boolean, reverseSymbolSwipe: Boolean): String {
    val zero = if (cornerSymbolInput) "0 改在回车上${if (reverseSymbolSwipe) "上滑" else "下滑"}输入" else "0 到数字键盘里打"
    return "没有「下一项」键，$zero"
}

/** 「空格上滑输入 0」的说明：去掉了 0 键时没有右边那个键，只说空格。 */
internal fun t9SpaceUpZeroSubtitle(mergeZero: Boolean): String =
    if (mergeZero) "九键空格上滑打 0"
    else "九键空格上滑打 0；0 键变成「→」，没有候选时点它移动光标"

/**
 * 笔画编码显示成 一丨丿丶乛（默认开，11-27 他定；关掉显示 h s p n z，11-18 贡献者偏向全用字母）。
 * 存在 [SpellingPatches.STROKE_GLYPH_PREEDIT_KEY]，改完写方案补丁重新部署；另一处改动或备份恢复时跟着变。
 */
@Composable
internal fun StrokeGlyphPreeditToggle() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(context) { mutableStateOf(SpellingPatches.strokeGlyphPreedit(context)) }
    DisposableEffect(context) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SpellingPatches.STROKE_GLYPH_PREEDIT_KEY) enabled = SpellingPatches.strokeGlyphPreedit(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    SettingsToggleItem(Icons.TwoTone.Abc, "笔画编码显示成 一丨丿丶乛",
        "笔画编码显示成笔画，不显示 hspnz",
        checked = enabled, onCheckedChange = { on ->
            SpellingPatches.setStrokeGlyphPreedit(context, on)
            enabled = on
            scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
        })
}
