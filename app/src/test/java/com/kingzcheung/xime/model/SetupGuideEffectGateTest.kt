package com.kingzcheung.xime.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.service.HapticMode
import com.kingzcheung.xime.settings.CandidateRightKey
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.CandidateEdgeRules
import com.kingzcheung.xime.ui.keyboard.CornerInputChoice
import com.kingzcheung.xime.ui.keyboard.CursorChoices
import com.kingzcheung.xime.ui.keyboard.KeySlide
import com.kingzcheung.xime.ui.keyboard.KeySlides
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.forSlideKeyboard
import com.kingzcheung.xime.ui.keyboard.toggleKeySlide
import com.kingzcheung.xime.ui.keyboard.withLegacyFromSlides
import com.kingzcheung.xime.ui.keyboard.withKeySlide
import com.kingzcheung.xime.ui.keyboard.effectiveCornerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 新手页门禁（12-13 他：「新手设置页有的设置项根本没生效，比如左边 < 取消按钮」）。
 * 目的：新手页每个选项选了就真的生效，和设置页同名项是同一份存储、同一个效果。
 *
 * 只查「存进去、读得回」不够（SetupMoreSyncTest 一直是绿的，取消键照样没生效：候选栏是「经典」时左边根本不画「‹」）。
 * 这里对「更多配置」页面上真正显示的每一题（[SetupMore.shown]）、每一个选项，在几种起始设置下：
 * 1. 用页面同一个写法 [SetupGuide.applyMore] 写进去；
 * 2. 用**键盘自己的判断**读回（候选栏 [CandidateEdgeRules]、每类键盘上用的那份设置 [forSlideKeyboard] 的 *Active 和
 *    cornersOnLongPress、[CornerInputChoice.of]、反馈的 HapticMode……），
 *    必须等于这个选项说的效果——不生效的题就不该出现在页面上；
 * 3. 改到的每个设置键，键盘要么在 [KeyboardInputPreferences.watchedKeys] 里监听，要么在 [LIVE_ELSEWHERE] 里登记了
 *    在哪个文件监听或每次现读（文件里真有那个名字，测试会去源码里找）——否则就是「要重启才生效」；
 * 4. [SetupGuide.readMoreChoices]（设置页读的同一处）读回来就是选的值。
 * [SetupMoreChoices] 多一个字段却没登记到 [MoreQuestion]、或 [MoreQuestion] 多一题这里没写怎么查，都会失败。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class SetupGuideEffectGateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = SettingsPreferences.getPrefsPublic(context)
    private fun keys() = KeyboardInputPreferences.read(context)

    /** 一题：可选项、怎么改答案、键盘那边实际效果、这个选项该有的效果。 */
    private class Probe<T>(
        val options: (SetupMoreFacts) -> List<T>,
        val set: (SetupMoreChoices, T) -> SetupMoreChoices,
        val read: (SetupMoreChoices) -> T,
        val effect: (Context) -> Any?,
        val expected: (T) -> Any? = { it },
    )

    private fun probe(q: MoreQuestion): Probe<*> = when (q) {
        // 英文键盘、中文字母键盘上用的那份设置里滑行开没开（键盘按 SlideKeyboard 换算，KeyboardView 用的同一个函数）。
        MoreQuestion.GLIDE -> Probe<GlideChoice>({ SetupMore.glideChoices(it.current.glide) }, { c, v -> c.copy(glide = v) }, { it.glide },
            { val k = keys(); GlideChoice.of(k.forSlideKeyboard(SlideKeyboard.OTHER_LETTERS).englishGlideActive,
                k.forSlideKeyboard(SlideKeyboard.CHINESE_LETTERS).chineseGlideActive) })
        // 角标方式在哪些键盘上真的照它输入：开着输入角标、上下滑没被占着的键盘，各自存着的方式（12-18 每个键盘单独存）。
        // 一个都没有却问了这题，效果是空集合，失败。
        MoreQuestion.CORNER -> Probe<CornerInputChoice>({ CornerInputChoice.entries }, { c, v -> c.copy(corner = v) }, { it.corner },
            { val k = keys(); SetupMore.cornerKeyboards(k.keySlides).map { kb -> when (k.effectiveCornerMode(kb)) {
                com.kingzcheung.xime.ui.keyboard.CornerMode.SWIPE -> CornerInputChoice.SWIPE
                com.kingzcheung.xime.ui.keyboard.CornerMode.SWIPE_BUBBLE -> CornerInputChoice.SWIPE_BUBBLE
                else -> CornerInputChoice.LONG_PRESS } }.toSet() },
            { setOf(it) })
        MoreQuestion.REVERSE_SWIPE -> Probe<Boolean>({ listOf(false, true) }, { c, v -> c.copy(reverseSwipe = v) }, { it.reverseSwipe },
            { keys().reverseSymbolSwipe })
        // 候选栏打字时左边画不画「‹」：CandidateBar 用的同一个判断。
        MoreQuestion.CANCEL_BUTTON -> Probe<Boolean>({ listOf(true, false) }, { c, v -> c.copy(cancelButton = v) }, { it.cancelButton },
            { CandidateEdgeRules.typingCancelAtLeft(SettingsPreferences.shouldShowCandidateCancelButton(it),
                SettingsPreferences.isCandidateSwipeExpand(it), SettingsPreferences.isCandidateCloseOnRight(it)) })
        MoreQuestion.SPACE_HOLD -> Probe<com.kingzcheung.xime.ui.keyboard.SpaceHoldAction>({ CursorChoices.spaceHoldChoices }, { c, v -> c.copy(spaceHold = v) }, { it.spaceHold },
            // 键盘上读的是各键盘那一份（forSlideKeyboard）：不管该键盘是否开了「键上滑动 → 移动光标」，长按空格都必须照选的做。
            { val k = keys(); (SlideKeyboard.entries + null).map { k.forSlideKeyboard(it).effectiveSpaceHold }.toSet() },
            { setOf(it) })
        // 键盘每次按退格现读（ImeKeyRouter）。
        MoreQuestion.DELETE_SKIPS_ASSOCIATION -> Probe<Boolean>({ listOf(false, true) }, { c, v -> c.copy(deleteSkipsAssociation = v) },
            { it.deleteSkipsAssociation }, { SettingsPreferences.isDeleteSkipsAssociation(it) })
        MoreQuestion.CLEAR_BEFORE_CURSOR -> Probe<Boolean>({ listOf(false, true) }, { c, v -> c.copy(clearBeforeCursorOnly = v) },
            { it.clearBeforeCursorOnly }, { keys().clearBeforeCursorOnly })
        MoreQuestion.TEXT_SIZE -> Probe<TextSizeChoice>({ SetupMore.textSizeChoices(it.current.textSize).filter { s -> s != TextSizeChoice.CUSTOM } },
            { c, v -> c.copy(textSize = v) }, { it.textSize },
            { SettingsPreferences.getCandidateTextSize(it) to keys().keyTextScale }, { it.candidateSp to it.keyScale })
        // 键盘出声看 sound_enabled，振动看 haptic_mode（FeedbackManager）。
        MoreQuestion.FEEDBACK -> Probe<FeedbackChoice>({ SetupMore.feedbackChoices(it.current.feedback) }, { c, v -> c.copy(feedback = v) }, { it.feedback },
            { SettingsPreferences.isSoundEnabled(it) to (HapticMode.fromValue(SettingsPreferences.getHapticMode(it)) != HapticMode.Disabled) },
            { it.sound to it.vibration })
        // 深色、浅色两套都得跟着（键盘按当前深浅读其中一套）。
        MoreQuestion.GLASS -> Probe<Boolean>({ listOf(false, true) }, { c, v -> c.copy(glass = v) }, { it.glass },
            { listOf(true, false).map { dark -> KeyboardInputPreferences.read(it, dark).frostedGlass.enabled }.distinct() },
            { listOf(it) })
        // 语音每次出结果现读（VoiceRecognitionHandler）。
        MoreQuestion.AUTO_PUNCTUATION -> Probe<Boolean>({ listOf(false, true) }, { c, v -> c.copy(autoPunctuation = v) }, { it.autoPunctuation },
            { SettingsPreferences.isSttAutoPunctuation(it) })
    }

    /** 起始设置：默认，以及让某些题「选了不生效」的几种（这些情况下题要么不显示，要么真生效）。 */
    private val scenarios: List<Pair<String, () -> Unit>> = listOf(
        "默认" to {},
        "候选栏右侧「经典」" to { SettingsPreferences.setCandidateRightKey(context, CandidateRightKey.CLOSE) },
        "候选栏右侧「右侧收起」" to { SettingsPreferences.setCandidateRightKey(context, CandidateRightKey.HIDE) },
        "四个键盘输入角标都关" to { keys().let { k -> k.copy(keySlides = SlideKeyboard.entries.fold(k.keySlides) { acc, kb ->
            acc.without(kb, KeySlide.CORNER) }).withLegacyFromSlides() }.save(context) },
        // 只改旧开关的写法（工具栏、旧备份）：save() 按「新打开的说了算」换算进各键盘。
        "键盘手写开" to { keys().copy(keyboardHandwriting = true).save(context) },
        "中英文滑行开" to { keys().copy(glideTyping = true, chineseGlideTyping = true).save(context) },
        // 每个键盘只开一样（KeySlides.single）：这样「不用角标」是真没开角标，不是和别的一起开着。
        "中文字母键盘手写、其余键盘都不用角标" to { keys().copy(keySlides = KeySlides.single(chineseLetters = KeySlide.HANDWRITING,
            merged = KeySlide.STROKE, t9 = KeySlide.GLIDE, otherLetters = KeySlide.CURSOR)).withLegacyFromSlides().save(context) },
        "只有中文字母键盘用角标" to { keys().copy(keySlides = KeySlides.single(merged = KeySlide.STROKE,
            t9 = KeySlide.GLIDE, otherLetters = KeySlide.GLIDE)).withLegacyFromSlides().save(context) },
        "角标、光标、笔画一起开" to { keys().withKeySlide(SlideKeyboard.CHINESE_LETTERS, KeySlide.CURSOR)
            .withKeySlide(SlideKeyboard.CHINESE_LETTERS, KeySlide.STROKE).withKeySlide(SlideKeyboard.MERGED, KeySlide.STROKE).save(context) },
        "长按空格=语音" to { CursorChoices.withSpaceHold(keys(), com.kingzcheung.xime.ui.keyboard.SpaceHoldAction.VOICE_TOGGLE).save(context) },
    )

    @Before fun clean() { prefs.edit().clear().commit() }

    /** 把键盘设置和这几题用到的设置都先写一遍当前值，后面比较时只剩真改了的键（缺省→同值不算改）。 */
    private fun materialize() {
        keys().save(context)
        val now = SetupGuide.readMoreChoices(context)
        SettingsPreferences.setShowCandidateCancelButton(context, now.cancelButton)
        SettingsPreferences.setDeleteSkipsAssociation(context, now.deleteSkipsAssociation)
        SettingsPreferences.setCandidateTextSize(context, SettingsPreferences.getCandidateTextSize(context))
        SettingsPreferences.setSoundEnabled(context, SettingsPreferences.isSoundEnabled(context))
        prefs.edit().putString("haptic_mode", SettingsPreferences.getHapticMode(context)).commit()
        SettingsPreferences.setSttAutoPunctuation(context, now.autoPunctuation)
        com.kingzcheung.xime.settings.FrostedGlassPreferences.let { it.saveProfiles(context, it.readProfiles(context)) }
        SettingsPreferences.setCandidateRightKey(context, SettingsPreferences.candidateRightKey(context))
    }

    private fun changedKeys(before: Map<String, *>): Set<String> {
        val after = prefs.all
        return (before.keys + after.keys).filter { before[it] != after[it] }.toSet()
    }

    @Test fun everyShownOptionReallyTakesEffect() {
        val failures = mutableListOf<String>()
        for ((name, setUp) in scenarios) for (q in MoreQuestion.entries) {
            prefs.edit().clear().commit()
            setUp()
            materialize()
            val facts = SetupGuide.readMore(context)
            if (q !in SetupMore.shown(facts, facts.current)) continue
            @Suppress("UNCHECKED_CAST") val p = probe(q) as Probe<Any?>
            for (option in p.options(facts)) {
                prefs.edit().clear().commit(); setUp(); materialize()
                val from = SetupGuide.readMoreChoices(context)
                val before = prefs.all
                SetupGuide.applyMore(context, from, p.set(from, option))
                val where = "[$name] ${q.name}=$option"
                val effect = p.effect(context)
                if (effect != p.expected(option)) failures += "$where：页面显示这一项，键盘实际是 $effect，选了不生效"
                val back = p.read(SetupGuide.readMoreChoices(context))
                if (back != option) failures += "$where：设置页读回 $back"
                changedKeys(before).filterNot(::isLive).forEach { failures += "$where：改了 $it，键盘没监听也不现读（要重启才生效）" }
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    /** 「经典」时不问左边取消键（问了也不生效），其余两种问。 */
    @Test fun cancelQuestionOnlyWhereItWorks() {
        CandidateRightKey.entries.forEach { mode ->
            prefs.edit().clear().commit()
            SettingsPreferences.setCandidateRightKey(context, mode)
            val facts = SetupGuide.readMore(context)
            assertEquals(mode.name, mode != CandidateRightKey.CLOSE, MoreQuestion.CANCEL_BUTTON in SetupMore.shown(facts, facts.current))
        }
    }

    /** 推荐配置页「候选栏右侧按键」：选哪种，候选栏真按哪种画（CandidateBar 的同一个判断），改的键键盘都在听。 */
    @Test fun rightKeyChoiceTakesEffect() {
        for (from in CandidateRightKey.entries) for (to in CandidateRightKey.entries) {
            prefs.edit().clear().commit()
            SettingsPreferences.setCandidateRightKey(context, from)
            materialize()
            val before = prefs.all
            SetupGuide.applyCandidateRightKey(context, to)
            val swipe = SettingsPreferences.isCandidateSwipeExpand(context)
            val closes = CandidateEdgeRules.rightCloses(swipe, SettingsPreferences.isCandidateCloseOnRight(context))
            val hides = swipe && prefs.getBoolean(SettingsPreferences.KEY_CANDIDATE_RIGHT_HIDES, false) && !closes
            assertEquals("$from→$to", to == CandidateRightKey.CLOSE, closes)
            assertEquals("$from→$to", to == CandidateRightKey.HIDE, hides)
            assertEquals("$from→$to", to, SettingsPreferences.candidateRightKey(context))
            changedKeys(before).forEach { assertTrue("$from→$to 改了 $it，键盘没监听", isLive(it)) }
        }
    }

    /**
     * 滑行和设置页「英文滑行」「中文滑行」同一个写法（toggleKeySlide）：只改英文键盘、中文字母键盘，
     * 合并键、九键的键上滑动不动（每类键盘各管各的，不再互相锁）。
     */
    @Test fun glideWritesLikeSettingsPage() {
        keys().copy(keySlides = KeySlides.single(chineseLetters = KeySlide.HANDWRITING, merged = KeySlide.HANDWRITING,
            t9 = KeySlide.KEY_LETTERS)).withLegacyFromSlides().save(context)
        for (glide in listOf(GlideChoice.ENGLISH, GlideChoice.BOTH, GlideChoice.OFF, GlideChoice.CHINESE)) {
            val before = keys()
            val settingsPage = before.toggleKeySlide(SlideKeyboard.OTHER_LETTERS, KeySlide.GLIDE, glide.english)
                .toggleKeySlide(SlideKeyboard.CHINESE_LETTERS, KeySlide.GLIDE, glide.chinese).keySlides
            val from = SetupGuide.readMoreChoices(context)
            SetupGuide.applyMore(context, from, from.copy(glide = glide))
            assertEquals("$glide", settingsPage, keys().keySlides)
            assertEquals("$glide", SetupMore.slidesAfter(before.keySlides, glide), keys().keySlides)
            assertEquals("$glide", before.keySlides.merged, keys().keySlides.merged)
            assertEquals("$glide", before.keySlides.t9, keys().keySlides.t9)
        }
    }

    /** [SetupMoreChoices] 每个字段都登记成一题，每题都有上面的查法（when 穷举，漏写编译不过）。 */
    @Test fun everyChoiceIsRegistered() {
        val fields = SetupMoreChoices::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }.toSet()
        assertEquals(fields, MoreQuestion.entries.map { it.field }.toSet())
        MoreQuestion.entries.forEach { probe(it) }
    }

    /** [LIVE_ELSEWHERE] 里写的文件里真有那个名字（文件或名字改了就失败，免得登记成空话）。 */
    @Test fun liveElsewhereIsReal() {
        LIVE_ELSEWHERE.forEach { (key, at) ->
            val file = File("src/main/java/com/kingzcheung/xime/${at.file}")
            assertTrue("$key: ${at.file} 不存在", file.isFile)
            val text = file.readText()
            assertTrue("$key: ${at.file} 里找不到 ${at.token}", at.token in text)
            if (at.listener) assertTrue("$key: ${at.file} 里没有监听", "OnSharedPreferenceChangeListener" in text)
        }
    }

    private fun isLive(key: String): Boolean = key in KeyboardInputPreferences.watchedKeys || key in LIVE_ELSEWHERE || key in BOOKKEEPING

    private data class LiveAt(val file: String, val token: String, val listener: Boolean)

    private companion object {
        /** 不在 watchedKeys 里、但键盘也马上跟着变的键：在哪个文件监听（listener）或每次用时现读。 */
        val LIVE_ELSEWHERE = mapOf(
            SettingsPreferences.KEY_SHOW_CANDIDATE_CANCEL_BUTTON to LiveAt("ui/keyboard/CandidateBar.kt", "KEY_SHOW_CANDIDATE_CANCEL_BUTTON", true),
            SettingsPreferences.KEY_CANDIDATE_CLOSE_ON_RIGHT to LiveAt("ui/keyboard/CandidateBar.kt", "KEY_CANDIDATE_CLOSE_ON_RIGHT", true),
            SettingsPreferences.KEY_CANDIDATE_RIGHT_HIDES to LiveAt("ui/keyboard/CandidateBar.kt", "KEY_CANDIDATE_RIGHT_HIDES", true),
            "candidate_text_size" to LiveAt("ui/keyboard/CandidateCommentVisibility.kt", "\"candidate_text_size\"", true),
            "sound_enabled" to LiveAt("service/FeedbackManager.kt", "\"sound_enabled\"", true),
            "haptic_mode" to LiveAt("service/FeedbackManager.kt", "\"haptic_mode\"", true),
            "delete_skips_association" to LiveAt("service/ImeKeyRouter.kt", "isDeleteSkipsAssociation", false),
            SettingsPreferences.KEY_STT_AUTO_PUNCTUATION to LiveAt("service/VoiceRecognitionHandler.kt", "isSttAutoPunctuation", false),
        )
        /** 只是记账、键盘不读的键（写明为什么）。 */
        val BOOKKEEPING = setOf(
            "haptic_mode_before_mute",          // 关振动前是哪种模式，再打开时恢复
            "sound_before_mute",                // 同上，声音
            SettingsPreferences.KEY_CANDIDATE_SWIPE_BEFORE_CLOSE, // 离开「默认」前左右滑开没开，回「默认」时恢复
        )
    }
}
