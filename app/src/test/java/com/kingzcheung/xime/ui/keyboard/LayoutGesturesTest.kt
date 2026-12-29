package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.settings.MergedLayout
import com.kingzcheung.xime.ui.settings.gestureLayoutName
import com.kingzcheung.xime.ui.settings.keySlideAllSubtitle
import com.kingzcheung.xime.ui.settings.keySlideOnAll
import com.kingzcheung.xime.ui.settings.withKeySlideOnAll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 「单独设置此布局 / 恢复默认」（他 12-18）：没单独设置的布局跟着它那一类；单独设置过的只认自己那份，改哪边都不影响另一边；
 * 恢复默认只删这一份，自定义的角标符号不动；旧入口当前布局单独设置过就改它，总开关两层一起改。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class LayoutGesturesTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val merged = SlideKeyboard.MERGED
    private val k14 = "zh/qwerty_14"
    private val k17 = "zh/qwerty_17"
    private val k18 = "zh/qwerty_18"

    @Before fun load() {
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
    }

    private fun onKeyboard(prefs: KeyboardInputPreferences, schema: String): KeyboardInputPreferences {
        val profile = InputProfiles.current(schema)
        return prefs.forSlideKeyboard(SlideKeyboard.of(profile, schema == InputModes.ENGLISH, true), profile)
    }

    private fun stored() = KeyboardInputPreferences.read(app)

    /** 他举的例子：14 键左右滑选字母，18 键移动光标，17 键关掉滑动，互不影响。 */
    private fun hisExample() = KeyboardInputPreferences()
        .withOwnGestures(merged, k17).editGestures(merged, k17) { withKeySlide(merged, KeySlide.OFF) }
        .withOwnGestures(merged, k18).editGestures(merged, k18) { toggleKeySlide(merged, KeySlide.CURSOR, true).withCornerMode(merged, CornerMode.LONG_ONLY) }

    @Test fun layoutKeysComeFromLanguageAndLayout() {
        assertEquals(listOf(k14, k17, k18, "zh/qwerty", "zh/t9", "en/qwerty"),
            listOf("pinyin_14jian", "pinyin_17jian", "pinyin_18jian", "rime_ice", "t9_pinyin", InputModes.ENGLISH)
                .map { InputProfiles.current(it).gestureLayoutKey })
        assertEquals("同一布局上的双拼和全拼是同一份", k14, InputProfiles.current("double_pinyin_flypy_14jian").gestureLayoutKey)
    }

    /** 设置页「合并键」下面的三个，改的就是键盘上这三个布局读的那份。 */
    @Test fun mergedPagesEditWhatTheKeyboardReads() {
        assertEquals(listOf(k14, k17, k18), MergedLayout.entries.map { it.layoutKey })
        assertEquals(listOf("14 键", "17 键", "18 键"), MergedLayout.entries.map { gestureLayoutName(it.layoutKey) })
    }

    @Test fun eachMergedLayoutCanWorkDifferently() {
        val prefs = hisExample()
        val on14 = onKeyboard(prefs, "pinyin_14jian")
        assertTrue(on14.fourteenLetterSwipe && on14.cornerSymbolInput)
        assertEquals(CursorGestureMode.SPACE, on14.cursorGesture)
        val on17 = onKeyboard(prefs, "pinyin_17jian")
        assertFalse(on17.fourteenLetterSwipe || on17.cornerSymbolInput || on17.cursorGesture == CursorGestureMode.KEYBOARD)
        val on18 = onKeyboard(prefs, "pinyin_18jian")
        assertEquals(CursorGestureMode.KEYBOARD, on18.cursorGesture)
        assertTrue("长按空格移光标照旧", on18.effectiveSpaceHold == SpaceHoldAction.CURSOR)
        assertTrue(on18.cornersOnLongPress && !on18.fourteenLetterSwipe)
    }

    @Test fun withoutOwnSettingsEveryLayoutFollowsItsType() {
        val prefs = KeyboardInputPreferences().toggleKeySlide(merged, KeySlide.CURSOR, true).withCornerMode(merged, CornerMode.SWIPE_LONG)
        for (schema in listOf("pinyin_14jian", "pinyin_17jian", "pinyin_18jian"))
            assertEquals(prefs.forSlideKeyboard(merged), onKeyboard(prefs, schema))
        for (schema in listOf("rime_ice", "t9_pinyin", InputModes.ENGLISH)) {
            val profile = InputProfiles.current(schema)
            assertEquals(KeyboardInputPreferences().forSlideKeyboard(SlideKeyboard.of(profile, schema == InputModes.ENGLISH, true)),
                onKeyboard(KeyboardInputPreferences(), schema))
        }
    }

    @Test fun settingSeparatelyCopiesTheTypeThenBothGoTheirOwnWay() {
        val type = KeyboardInputPreferences().withCornerMode(merged, CornerMode.SWIPE_BUBBLE)
        val own = type.withOwnGestures(merged, k17)
        assertEquals("刚单独设置时手感不变", onKeyboard(type, "pinyin_17jian"), onKeyboard(own, "pinyin_17jian").let {
            it.copy(cornerSettings = it.cornerSettings.copy(layouts = emptyMap())) })
        val typeChanged = own.withCornerMode(merged, CornerMode.LONG_ONLY).toggleKeySlide(merged, KeySlide.CURSOR, true)
        assertEquals(CornerMode.SWIPE_BUBBLE, typeChanged.viewedAs(merged, k17).cornerModes.merged)
        assertEquals(CornerMode.LONG_ONLY, typeChanged.viewedAs(merged, k14).cornerModes.merged)
        val ownChanged = own.editGestures(merged, k17) { withCornerMode(merged, CornerMode.SWIPE_LONG) }
        assertEquals(CornerMode.SWIPE_BUBBLE, ownChanged.cornerModes.merged)
        assertEquals(type.keySlides, ownChanged.keySlides)
        assertEquals("再点一次单独设置不会盖掉已经改的", ownChanged, ownChanged.withOwnGestures(merged, k17))
    }

    @Test fun restoringDefaultsFollowsTheTypeAgainAndKeepsCustomSymbols() {
        val symbols = mapOf("k14_symbols_zh_up.qw" to "★", "qwerty_symbols_zh_up.w" to "☆")
        SettingsPreferences.getPrefsPublic(app).edit().also { e -> symbols.forEach { (k, v) -> e.putString(k, v) } }.commit()
        hisExample().withOwnGestures(merged, k14).editGestures(merged, k14) { withKeySlide(merged, KeySlide.HANDWRITING) }.save(app)
        assertEquals(setOf(k14, k17, k18), stored().cornerSettings.layouts.keys)
        stored().withoutOwnGestures(k14).save(app)
        val now = stored()
        assertEquals(setOf(k17, k18), now.cornerSettings.layouts.keys)
        assertNull(now.ownGestures(merged, k14))
        assertTrue(onKeyboard(now, "pinyin_14jian").fourteenLetterSwipe)
        val prefs = SettingsPreferences.getPrefsPublic(app)
        symbols.forEach { (k, v) -> assertEquals(v, prefs.getString(k, null)) }
    }

    /** 键盘上用的那份（切布局时换算出来的）拿去存盘，存的仍是原来的两层。 */
    @Test fun savingTheKeyboardCopyKeepsBothLayers() {
        val prefs = hisExample()
        prefs.save(app)
        val before = stored()
        for (schema in listOf("pinyin_14jian", "pinyin_17jian", "pinyin_18jian")) {
            onKeyboard(stored(), schema).copy(slideView = true).save(app)
            assertEquals(schema, before.keySlides, stored().keySlides)
            assertEquals(schema, before.cornerSettings, stored().cornerSettings)
            assertEquals(schema, before.cursorGesture, stored().cursorGesture)
            assertEquals(schema, before.effectiveSpaceHold, stored().effectiveSpaceHold)
        }
    }

    @Test fun toolbarSwitchChangesTheLayerInUse() {
        KeyboardInputPreferences().withOwnGestures(merged, k14).save(app)
        val on14 = InputProfiles.current("pinyin_14jian")
        ToolbarButton.FOURTEEN_SWIPE.flipGesture(app, stored(), profile = on14)
        assertFalse(KeySlide.KEY_LETTERS in stored().viewedAs(merged, k14).keySlides.merged)
        assertTrue("整个合并键不动", KeySlide.KEY_LETTERS in stored().keySlides.merged)
        assertFalse("键盘上马上看到关了", ToolbarButton.FOURTEEN_SWIPE.gestureOn(onKeyboard(stored(), "pinyin_14jian")))
        ToolbarButton.FOURTEEN_SWIPE.flipGesture(app, stored(), profile = on14)
        assertTrue(KeySlide.KEY_LETTERS in stored().viewedAs(merged, k14).keySlides.merged)

        // 没单独设置的布局：改整个合并键，单独设置过的不动。
        ToolbarButton.FOURTEEN_SWIPE.flipGesture(app, stored(), profile = InputProfiles.current("pinyin_18jian"))
        assertFalse(KeySlide.KEY_LETTERS in stored().keySlides.merged)
        assertTrue(KeySlide.KEY_LETTERS in stored().viewedAs(merged, k14).keySlides.merged)

        // 中文键盘里切到英文时，屏幕上是英文键盘的布局。
        stored().withOwnGestures(SlideKeyboard.OTHER_LETTERS, "en/qwerty").save(app)
        ToolbarButton.GLIDE.flipGesture(app, stored(), profile = InputProfiles.current("pinyin_14jian", asciiMode = true))
        assertTrue(KeySlide.GLIDE in stored().viewedAs(SlideKeyboard.OTHER_LETTERS, englishGestureLayoutKey()).keySlides.otherLetters)
        assertFalse(KeySlide.GLIDE in stored().keySlides.otherLetters)
    }

    @Test fun switchesForAllKeyboardsChangeBothLayers() {
        val prefs = hisExample()
        assertTrue("只有 18 键开着也算开着", CursorChoices.keyboardSwipe(prefs))
        val allOn = CursorChoices.withKeyboardSwipe(prefs, true)
        assertTrue(SlideKeyboard.entries.all { KeySlide.CURSOR in allOn.keySlides[it] } &&
            allOn.cornerSettings.layouts.values.all { KeySlide.CURSOR in it.slides })
        val allOff = CursorChoices.withKeyboardSwipe(allOn, false)
        assertFalse(CursorChoices.keyboardSwipe(allOff) || allOff.anyKeySlide(KeySlide.CURSOR))

        val strokes = KeyboardInputPreferences().withOwnGestures(merged, k17).withKeySlideOnAll(KeySlide.STROKE, true)
        assertTrue(strokes.keySlideOnAll(KeySlide.STROKE))
        val except = strokes.editGestures(merged, k17) { toggleKeySlide(merged, KeySlide.STROKE, false) }
        assertFalse("17 键关着，总开关就不算全开", except.keySlideOnAll(KeySlide.STROKE))
        assertTrue(except.keySlideAllSubtitle(KeySlide.STROKE).startsWith("已开：26 键、合并键（17 键除外）、九键。"))
        val only = KeyboardInputPreferences().withOwnGestures(merged, k17).editGestures(merged, k17) { toggleKeySlide(merged, KeySlide.STROKE, true) }
        assertTrue(only.keySlideAllSubtitle(KeySlide.STROKE).startsWith("已开：17 键。"))
    }

    /** 旧配置没有这一项：读出来没有单独设置；写坏的行跳过；布局归了别的类，那一份不算数。 */
    @Test fun oldAndBrokenValuesFallBackToTheType() {
        KeyboardInputPreferences().save(app)
        val prefs = SettingsPreferences.getPrefsPublic(app)
        prefs.edit().remove(LayoutGestures.KEY).commit()
        assertEquals(emptyMap<String, LayoutGestures>(), stored().cornerSettings.layouts)
        val good = "$k17\tMERGED\tOFF\tLONG_ONLY"
        val bad = listOf("", "x", "$k14\tMERGED\tCORNER", "$k14\tNOPE\tCORNER\tSWIPE", "$k14\tOTHER_LETTERS\tSTROKE\tSWIPE", "$k14\tMERGED\tCURSOR+KEY_LETTERS\tSWIPE",
            "$k14\tMERGED\tCORNER\tNOPE", "qwerty_14\tMERGED\tCORNER\tSWIPE")
        prefs.edit().putString(LayoutGestures.KEY, (bad + good).joinToString("\n")).commit()
        assertEquals(mapOf(k17 to LayoutGestures(merged, emptySet(), CornerMode.LONG_ONLY)), stored().cornerSettings.layouts)
        assertTrue(LayoutGestures.isValidStored(good) && LayoutGestures.isValidStored(""))
        // 导入方案的段名可以带中文、空格：单独设置要存得住，备份也导得回来。
        assertTrue(LayoutGestures.isValidStored("zh/我的 布局\tMERGED\tOFF\tLONG_ONLY"))
        bad.drop(1).forEach { assertFalse(it, LayoutGestures.isValidStored(it)) }
        val all = hisExample().cornerSettings.layouts
        assertEquals(all, LayoutGestures.decode(LayoutGestures.encode(all)))

        val moved = KeyboardInputPreferences(cornerSettings = CornerSettings(layouts = mapOf("zh/custom_a" to LayoutGestures(SlideKeyboard.CHINESE_LETTERS, emptySet(), CornerMode.SWIPE))))
        assertNull(moved.ownGestures(merged, "zh/custom_a"))
    }
}
