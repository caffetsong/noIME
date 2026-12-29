package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 门禁（12-13 他：「排查所有设置项和实际功能不符的都改了」）：设置里写什么，键盘就真做到什么。
 *
 * 1. 设置页写下的每个键，设置页以外必须有代码读它（键盘、输入法服务、引擎补丁……）。只在设置页自己用的
 *    （备份页的「包含…」、关于页的彩蛋）写进 [exempt] 并写理由。新加的设置没接上，这里直接失败并列出写在哪。
 * 2. 正在显示的键盘（KeyboardInputPreferences.read）读的每个键都要在 watchedKeys 里，不然设置页改了要等输入法重启才生效。
 * 3. 「语言与方案 › 中文输入 › 中文输出」的每个开关，每个随应用带的中文方案都接上（方案里有读这个选项的过滤器），
 *    接不了的在 [notWired] 写理由。GitHub 1002：笔画开了繁体输出打字还是简体，就是方案里没接。
 *
 * 只看源码和方案文件，不编译、不跑界面（同 SettingsSearchCoverageTest）。
 */
class SettingsEffectGateTest {
    private val scanner by lazy { SettingsSourceScanner(File("src/main/java")) }

    private fun isUi(file: String) = file.startsWith("ui/settings/") || file == "MainActivity.kt" || file == "CustomLayoutActivity.kt"
    /** 设置读写的封装（SettingsPreferences、各 *Preferences）：从这里继续往调用方找。 */
    private fun isStore(file: String) = file.startsWith("settings/")

    /** 设置页写的键：写它的函数被设置页调用（中间隔着几层封装也算）。 */
    private val settingKeys: Map<String, SettingsSourceScanner.Site> by lazy {
        scanner.writes.mapNotNull { (key, sites) ->
            sites.firstNotNullOfOrNull { site -> scanner.reach(site, through = { !isUi(it) }, hit = ::isUi) }?.let { key to it }
        }.toMap()
    }

    /** 设置页以外读这个键的地方（读它的封装函数被键盘、服务调用也算）。 */
    private fun runtimeReader(key: String): SettingsSourceScanner.Site? = scanner.reads[key].orEmpty().firstNotNullOfOrNull { site ->
        if (isUi(site.file)) null
        else if (!isStore(site.file) || site.fn == null) site
        else scanner.reach(site, through = { isStore(it) }, hit = { !isUi(it) && !isStore(it) })
    }

    @Test fun scannerSeesTheSettings() {
        // 扫描器坏了时这一条先失败，免得下面「全都接上了」是假的。
        assertTrue("只认出 ${settingKeys.size} 个设置键", settingKeys.size > 250)
        for (key in listOf("neighbor_correction", "enter_sends", "number_history_candidates", "typo_lead_strength"))
            assertTrue("没认出设置键 $key", key in settingKeys)
        assertTrue("没认出 enter_sends 在键盘里的读取", runtimeReader("enter_sends") != null)
    }

    @Test fun everySettingIsReadOutsideTheSettingsPages() {
        val unread = settingKeys.filterKeys { it !in exempt && runtimeReader(it) == null }
        assertTrue("这些设置只有设置页自己读，键盘那边没接上（改了没效果）。接上它；真的只在设置页用的写进 exempt 并写理由：\n" +
            unread.entries.joinToString("\n") { (key, site) -> "$key（设置页 $site 写入）" }, unread.isEmpty())
    }

    @Test fun exemptionsAreStillNeeded() {
        val stale = exempt.keys.filter { it in settingKeys && runtimeReader(it) != null }
        assertEquals("这些键键盘那边已经在读了，从 exempt 删掉：", emptyList<String>(), stale)
    }

    @Test fun keyboardRereadsEveryKeyItReads() {
        val text = scanner.sources.getValue("ui/keyboard/KeyboardInputPreferences.kt")
        val watchedBlock = text.substring(text.indexOf("val watchedKeys"), text.indexOf("fun read(context"))
        val readBlock = text.substring(text.indexOf("fun read(context"), text.indexOf("fun save(context"))
        // 整个对象都在监听里的（FrostedGlassPreferences.keys 这种）：它读的键都算。
        val watchedOwners = Regex("""(\w+)\.keys\b""").findAll(watchedBlock).map { it.groupValues[1] }.toSet()
        val watched = Regex("""(?<![\w.])(?:[\w]+\.)*([A-Z][A-Z0-9_]+)\b|"([^"$]+)"""").findAll(watchedBlock)
            .flatMap { m -> if (m.groupValues[2].isNotEmpty()) sequenceOf(m.groupValues[2]) else scanner.constants[m.groupValues[1]].orEmpty().asSequence() }
            .toSet()
        val readsHere = scanner.reads.filterValues { sites -> sites.any { it.file == "ui/keyboard/KeyboardInputPreferences.kt" && it.fn?.name == "read" } }.keys
        // read() 里调用的各个设置封装（SettingsPreferences.isX(context)、AuxCodeController.enabled(prefs)……）读的键。
        val called = Regex("""\b([A-Z]\w+)\.(\w+)\(""").findAll(readBlock).map { it.groupValues[1] to it.groupValues[2] }.toSet()
        val viaHelpers = scanner.reads.filterValues { sites ->
            sites.any { s -> s.fn != null && (s.fn.owner to s.fn.name) in called && s.fn.owner !in watchedOwners }
        }.keys
        val unwatched = (readsHere + viaHelpers) - watched - keyboardReadsNotWatched.keys
        assertTrue("正在显示的键盘读这些键，但不在 watchedKeys 里：设置页改了要等输入法重启才生效。加进 watchedKeys：\n" +
            unwatched.sorted().joinToString("\n"), unwatched.isEmpty())
    }

    @Test fun chineseOutputSwitchesReachEveryBuiltInChineseSchema() {
        // 上游子模块 assets/rime 里的方案（五笔等）也算：rime_chinese 里同名的随安装清单装上、盖掉它（tasks-rime-manifest、BundledRimeSync），
        // 没覆盖的就是装到手机上的那份。五笔 12-14 才发现一个中文输出都没接（开了繁体、表情也不出）。
        val upstream = File("src/main/assets/rime")
        assertTrue("assets/rime 子模块没检出：先 git submodule update --init", upstream.listFiles()?.isNotEmpty() == true)
        val schemas = listOf(upstream, File("src/main/assets/rime_chinese")).flatMap { dir ->
            dir.listFiles { f -> f.name.endsWith(".schema.yaml") }!!.map { it.name.removeSuffix(".schema.yaml") to it.readText() }
        }.toMap()
        val unknown = schemas.keys - chineseKeyboards - notKeyboards.keys
        assertEquals("新的中文方案：写进 chineseKeyboards（中文输出要接上）或 notKeyboards（写理由）", emptySet<String>(), unknown)
        // 输入法按键前写给引擎的中文输出选项都要在 [chineseOutput] 里登记（新加一个选项就得说清哪些方案接）。
        val session = File("src/main/java/com/kingzcheung/xime/service/ImeSessionController.kt").readText()
        val sent = Regex("""add\("(\w+)" to""").findAll(session).map { it.groupValues[1] }.toSet()
        val unregistered = sent - chineseOutput.values.flatMap { it.options }.toSet() - engineOnlyOptions.keys
        assertEquals("applyCandidateOptions 新写的引擎选项：登记进 chineseOutput 或 engineOnlyOptions（写理由）",
            emptySet<String>(), unregistered)
        val missing = mutableListOf<String>()
        for ((setting, need) in chineseOutput) for (schema in chineseKeyboards) {
            if ((setting to schema) in notWired) continue
            val text = schemas.getValue(schema)
            val filters = text.substringAfter("\nengine:", "").substringBefore("\n\n")
            val wired = need.components.any { it in filters } ||
                need.options.any { opt -> Regex("""option_name:\s*$opt\b|- name:\s*$opt\b""").containsMatchIn(text) &&
                    componentsUsing(text, opt).any { it in filters } }
            if (!wired) missing += "$schema：「$setting」"
        }
        assertTrue("这些中文方案没接上「中文输出」的开关（开了也不出）。在方案的 filters 里接上，接不了的写进 notWired 并写理由：\n" +
            missing.joinToString("\n"), missing.isEmpty())
        val staleNotWired = notWired.keys.filter { (setting, schema) ->
            val text = schemas[schema] ?: return@filter true
            val filters = text.substringAfter("\nengine:", "").substringBefore("\n\n")
            chineseOutput.getValue(setting).components.any { it in filters }
        }
        assertEquals("这些已经接上了，从 notWired 删掉：", emptyList<Pair<String, String>>(), staleNotWired)
    }

    /** 方案里声明了 option_name 为 [option] 的那些块，被 filters 引用时写成 simplifier@块名；块名就叫 simplifier 时直接写 simplifier。 */
    private fun componentsUsing(schema: String, option: String): List<String> =
        Regex("""(?m)^(\w+):\n(?:  .*\n)*?  option_name:\s*$option\b""").findAll(schema).flatMap {
            val block = it.groupValues[1]
            if (block == "simplifier") listOf("- simplifier\n", "- simplifier@simplifier") else listOf("simplifier@$block")
        }.toList()

    private data class Need(val options: List<String>, val components: List<String> = emptyList())

    private companion object {
        /** 只在设置页自己用的键（理由）。 */
        val exempt = mapOf(
            "backup_include_personal" to "备份页「包含词库和学习记录」：只在备份页、WebDAV 页点备份时用，备份就在设置页里做",
            "backup_include_clipboard_history" to "备份页「包含剪贴板历史」：同上",
            "launch_ad_easter_egg" to "关于页的开屏彩蛋：只在设置 App 自己打开时用",
            "schema_import_warning_dismissed" to "方案页导入提示「不再提示」：只管设置页这一条提示",
            "device_model_defaults_tier" to "机型默认档位的记录（设置页、新手页写），性能档位由耗电线程的补丁处理（低配=中配）",
            "previous" to "MainActivity 导入方案时的临时键名，扫描器把同名字面量当成了设置",
            "codec" to "同上，扫描器把字面量当成了设置",
            "builtin" to "方案清单里的字段名，不是设置",
            "excluded" to "词库贡献页排除列表的字段名，只在贡献页用",
            "handwriting_training" to "方案页排序用的方案 id，不是设置",
            "在线语音" to "方案页排序用的显示名，不是设置",
            // 旧键：save() 还写/删它们，只为装回旧版时不丢设置；现在读的是 _v2 或别的键。
            "zhuyin_simplified" to "旧版注音简繁开关，已并进「繁体输出」，save() 只删它",
            "flick_direction_disc" to "旧键，现在读 flick_direction_disc_v2；save() 同时写旧键给降级用",
            "glide_typing" to "旧键，键上滑动只存 key_slide_*；save() 只删它，读到时（旧备份）换算一次",
            "handwriting_external_engine" to "旧键，save() 只删它",
            "qwerty_period_key" to "旧键，现在读 qwerty_period_key_v2；save() 同时写旧键给降级用",
            "custom_keyboard_layout_status" to "自建布局页的结果提示文字（键盘那边写、布局页读），不是开关",
            "contributor" to "词库贡献文件里的匿名编号，只在贡献页生成和用",
            "zh" to "语言 id（InputLanguage.CHINESE），存在 enabled_input_languages 集合值里，不是单独的偏好键",
        )

        /** read() 读了但不必监听的键（理由）。 */
        val keyboardReadsNotWatched = mapOf(
            "zxcv_edit_shortcuts" to "旧开关，第一次读时换成字母滑动预设（写进 letter_swipes_*，那两个键在监听里）再删掉；设置页已经没有它",
        )

        /** 随应用带的中文打字方案（assets/rime_chinese 和上游 assets/rime）。雾凇派生的 26 键全拼、双拼在 tasks-chinese.gradle.kts 里生成，那里用 check 守着。 */
        val chineseKeyboards = setOf("t9_pinyin", "pinyin_14jian", "double_pinyin_flypy_14jian", "cyime_zhuyin",
            "cyime_cangjie", "cyime_quick", "stroke", "wubi86", "wubi98", "wubi86_trad", "wubi86_pinyin", "wubi86_trad_pinyin")
        val notKeyboards = mapOf(
            "stroke_phrase" to "笔画方案查词组用的词典，不直接打字",
            "cyime_aux_flypy" to "辅助码形码表，不直接打字",
            "cyime_aux_zrm" to "同上",
            "cyime_aux_shouyou" to "同上（首右辅助码）",
            "cyime_aux_shouyou_plus" to "同上（首右 Plus）",
            "cyime_english" to "英文",
            "cyime_k14_english" to "英文",
            "cyime_t9_english" to "英文",
            "pinyin_simp" to "旧版简体拼音：装了雾凇就换成 26 键全拼（CyimeInputDefaults.canonicalIds），只剩五笔反查和九键旧词典用它",
            "handwriting" to "手写板的候选来自手写识别，这个方案只给手写查五笔码（CyimeInputDefaults.dependencies）",
            "numbers" to "数字键盘，不出汉字",
        )

        /** 中文输出页的开关 → 方案里读它的选项名或过滤器。 */
        val chineseOutput = mapOf(
            "繁体输出" to Need(listOf("traditionalization", "simplification", "zhuyin_simplified", "zh_tw")),
            "时间日期候选" to Need(listOf("_cyime_datetime_off"), listOf("cyime_datetime")),
            "候选里显示表情" to Need(listOf("emoji")),
            "候选显示全部表情" to Need(listOf("cyime_emoji_all")),
            "打符号名出符号" to Need(listOf("cyime_symbol_names")),
            "化学式" to Need(listOf("cyime_chemical_formulas")),
            "希腊字母" to Need(listOf("cyime_greek_letters"), listOf("cyime_greek_letters")),
            "生僻字" to Need(listOf("cyime_rare_chars"), listOf("cyime_rare_chars")),
            "日文汉字/韩文汉字/粤语字" to Need(listOf("cyime_japanese_kanji", "cyime_korean_hanja", "cyime_cantonese_chars"),
                listOf("cyime_char_lists", "cyime_rare_chars")),
            "中英混输" to Need(listOf("cyime_mixed_input"), listOf("cyime_mixed_input")),
            "全拼长句备选" to Need(listOf("cyime_cylm_alternative"), listOf("cyime_cylm_alternative")),
        )

        /** 引擎选项里不是「中文输出」开关的（纠错、九键、日语长音键……各有自己的门禁）。 */
        val engineOnlyOptions = mapOf(
            "_cyime_digit_tap_off" to "九键邻键纠错", "_cyime_digit_swap_off" to "九键顺序纠错",
            "_cyime_digit_omission_off" to "九键漏键纠错", "cyime_t9_typing_correction" to "九键打字时纠错",
            "_cyime_pause_omission_off" to "双拼停顿纠错", "_cyime_pause_extra_off" to "双拼停顿纠错",
            "_cyime_pause_swap_off" to "双拼停顿纠错", "_cyime_merged_neighbor_off" to "14 键邻键纠错",
            "_cyime_l_letter" to "日语长音键",
        )

        /** 方案接不了的（设置, 方案）和理由。 */
        val notWired = mapOf(
            ("希腊字母" to "cyime_zhuyin") to "按拼音编码认（xita、pi），注音键码对不上",
            ("希腊字母" to "cyime_cangjie") to "按拼音编码认，仓颉打的是字根",
            ("希腊字母" to "cyime_quick") to "同上",
            ("希腊字母" to "stroke") to "按拼音编码认，笔画打的是笔画",
            ("生僻字" to "cyime_cangjie") to "生僻字是按读音补在同音字后面；仓颉码表本身就有全部字，按码出字",
            ("生僻字" to "cyime_quick") to "同上",
            ("生僻字" to "stroke") to "同上，笔画码表本身就有全部字",
            ("中英混输" to "t9_pinyin") to "设置说明写明九键不支持（数字键打不出英文字母串）",
            ("中英混输" to "cyime_zhuyin") to "注音键盘没有英文字母",
            ("中英混输" to "cyime_cangjie") to "仓颉的字母是字根",
            ("中英混输" to "cyime_quick") to "同上",
            ("中英混输" to "stroke") to "笔画键盘没有英文字母",
            ("全拼长句备选" to "t9_pinyin") to "开关写明「全拼」：整句模型备选只接 26 键全拼",
            ("全拼长句备选" to "pinyin_14jian") to "同上",
            ("全拼长句备选" to "double_pinyin_flypy_14jian") to "同上",
            ("全拼长句备选" to "cyime_zhuyin") to "同上",
            ("全拼长句备选" to "cyime_cangjie") to "同上",
            ("全拼长句备选" to "cyime_quick") to "同上",
            ("全拼长句备选" to "stroke") to "同上",
            ("希腊字母" to "wubi86") to "按拼音编码认，五笔打的是字根（五笔拼音的拼音那半边接了）",
            ("希腊字母" to "wubi98") to "按拼音编码认，五笔打的是字根（五笔拼音的拼音那半边接了）",
            ("希腊字母" to "wubi86_trad") to "按拼音编码认，五笔打的是字根（五笔拼音的拼音那半边接了）",
            ("生僻字" to "wubi86") to "生僻字是按读音补在同音字后面；五笔码表按字形收了 2 万多字（含扩展区），按码出字",
            ("生僻字" to "wubi98") to "生僻字是按读音补在同音字后面；五笔码表按字形收了 2 万多字（含扩展区），按码出字",
            ("生僻字" to "wubi86_trad") to "生僻字是按读音补在同音字后面；五笔码表按字形收了 2 万多字（含扩展区），按码出字",
            ("生僻字" to "wubi86_pinyin") to "生僻字是按读音补在同音字后面；五笔码表按字形收了 2 万多字（含扩展区），按码出字",
            ("生僻字" to "wubi86_trad_pinyin") to "生僻字是按读音补在同音字后面；五笔码表按字形收了 2 万多字（含扩展区），按码出字",
            ("中英混输" to "wubi86") to "五笔的字母是字根，英文词会和四码字抢同一串字母",
            ("中英混输" to "wubi98") to "五笔的字母是字根，英文词会和四码字抢同一串字母",
            ("中英混输" to "wubi86_trad") to "五笔的字母是字根，英文词会和四码字抢同一串字母",
            ("中英混输" to "wubi86_pinyin") to "五笔的字母是字根，英文词会和四码字抢同一串字母",
            ("中英混输" to "wubi86_trad_pinyin") to "五笔的字母是字根，英文词会和四码字抢同一串字母",
            ("全拼长句备选" to "wubi86") to "开关写明「全拼」：整句模型备选只接 26 键全拼",
            ("全拼长句备选" to "wubi98") to "开关写明「全拼」：整句模型备选只接 26 键全拼",
            ("全拼长句备选" to "wubi86_trad") to "开关写明「全拼」：整句模型备选只接 26 键全拼",
            ("全拼长句备选" to "wubi86_pinyin") to "开关写明「全拼」：整句模型备选只接 26 键全拼",
            ("全拼长句备选" to "wubi86_trad_pinyin") to "开关写明「全拼」：整句模型备选只接 26 键全拼",
            ("繁体输出" to "wubi86_trad") to "方案本身就是五笔繁体（zh_trad 默认开，出香港繁体）；要简体选五笔 86",
            ("繁体输出" to "wubi86_trad_pinyin") to "方案本身就是五笔繁体（zh_trad 默认开，出香港繁体）；要简体选五笔 86",
        )
    }
}
