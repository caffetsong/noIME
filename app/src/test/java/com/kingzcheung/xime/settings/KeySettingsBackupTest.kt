package com.kingzcheung.xime.settings

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.keyboard.GestureAction
import com.kingzcheung.xime.ui.keyboard.CornerMode
import com.kingzcheung.xime.ui.keyboard.CornerModes
import com.kingzcheung.xime.ui.keyboard.CursorGestureMode
import com.kingzcheung.xime.ui.keyboard.KeySlideMode
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LayoutGestures
import com.kingzcheung.xime.ui.keyboard.SideSymbolTarget
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.SpaceHoldAction
import com.kingzcheung.xime.ui.keyboard.SymbolInputMode
import com.kingzcheung.xime.ui.keyboard.editGestures
import com.kingzcheung.xime.ui.keyboard.withCornerMode
import com.kingzcheung.xime.ui.keyboard.withOwnGestures
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * GitHub #918 自定义按键独立备份与新版 ZIP 快照恢复全矩阵测试（T01–T18）。
 * 同时校验持久化键值与重载后 KeysConfigHelper / KeyboardInputPreferences 的实际输出语义。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeySettingsBackupTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun clean() {
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        File(app.filesDir, "custom-keyboard-layouts.json").delete()
        File(app.filesDir, DoublePinyinSchemes.FILE).delete()
        File(app.filesDir, "rime").deleteRecursively()
        KeysConfigHelper.clearSchemaBindingsForTest()
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
        KeysConfigHelper.cornerFullWidth = true
        KeysConfigHelper.loadConfig(app)
    }

    /** T01 · 中英文全部十二套角标：各套配置互不覆盖，恢复后逐套读取与实时手势一致。 */
    @Test
    fun t01_allTwelveVariantsRoundTripIndependently() {
        for (english in listOf(false, true)) {
            CornerVariant.entries.forEachIndexed { index, variant ->
                val tag = "${if (english) "E" else "Z"}$index"
                QwertySwipeSymbols.save(
                    app,
                    english = english,
                    values = mapOf("up.q" to "↑$tag", "down.m" to "↓$tag"),
                    variant = variant,
                )
            }
        }

        val exported = KeySettingsBackup.encode(app)

        // 备份后把全部 12 套改乱并额外污染 up.w
        for (english in listOf(false, true)) {
            for (variant in CornerVariant.entries) {
                QwertySwipeSymbols.save(
                    app,
                    english = english,
                    values = mapOf("up.q" to "WRONG", "up.w" to "EXTRA", "down.m" to "WRONG"),
                    variant = variant,
                )
            }
        }

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")

        for (english in listOf(false, true)) {
            CornerVariant.entries.forEachIndexed { index, variant ->
                val tag = "${if (english) "E" else "Z"}$index"
                val loaded = QwertySwipeSymbols.load(app, english, variant)
                assertEquals(mapOf("up.q" to "↑$tag", "down.m" to "↓$tag"), loaded)
                KeysConfigHelper.cornerVariant = variant
                assertEquals("↑$tag", KeysConfigHelper.getKeyGesture("q", english)!!.swipeUp!!.value)
                assertEquals("↓$tag", KeysConfigHelper.getKeyGesture("m", english)!!.swipeDown!!.value)
                assertEquals(
                    QwertySwipeSymbols.up(english, variant).getValue("w"),
                    KeysConfigHelper.getKeyGesture("w", english)!!.swipeUp!!.value,
                )
            }
        }
    }

    /** T02 · 默认值（键不存在）、显式空字符串 "" 与显式符号 "★" 三态严格保持，无关设置不丢。 */
    @Test
    fun t02_defaultAbsentExplicitEmptyAndCustomSymbolStayDistinct() {
        val prefs = SettingsPreferences.getPrefsPublic(app)
        prefs.edit()
            .remove("qwerty_symbols_zh_up.q")
            .putString("qwerty_symbols_zh_up.w", "★")
            .putString("qwerty_symbols_zh_down.q", "")
            .commit()

        val before = KeySettingsBackup.encode(app)

        prefs.edit()
            .putString("qwerty_symbols_zh_up.q", "#")
            .putString("qwerty_symbols_zh_up.w", "!")
            .putString("qwerty_symbols_zh_down.q", "?")
            .putString("unrelated_setting", "keep")
            .commit()

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(before))
        KeysConfigHelper.cornerVariant = CornerVariant.BOTH
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")

        assertFalse(prefs.contains("qwerty_symbols_zh_up.q"))
        assertEquals("★", prefs.getString("qwerty_symbols_zh_up.w", null))
        assertEquals("", prefs.getString("qwerty_symbols_zh_down.q", null))
        assertEquals("keep", prefs.getString("unrelated_setting", null))

        // 验证真实手势解析：默认键回到 "1" (COMMIT)，显式空串为 NONE（不出默认 "!"），自定义键为 "★"
        val qGesture = KeysConfigHelper.getKeyGesture("q", false)!!
        assertEquals("1", qGesture.swipeUp!!.value)
        assertEquals(GestureAction.COMMIT, qGesture.swipeUp.action)
        assertEquals("", qGesture.swipeDown!!.value)
        assertEquals(GestureAction.NONE, qGesture.swipeDown.action)
        assertEquals("★", KeysConfigHelper.getKeyGesture("w", false)!!.swipeUp!!.value)
    }

    /** T03 · 命名符号预设与控制字符：中英文预设顺序、空槽位及控制符净化后完整往返。 */
    @Test
    fun t03_namedSymbolPresetsPreserveOrderEmptySlotsAndControlSeparators() {
        val presetA = QwertySwipeSymbols.slotIds.associateWith { if (it == "down.q") "" else "A-$it" }
        val presetB = QwertySwipeSymbols.slotIds.associateWith { "B-$it\u001E\u001F" }
        val presetEn = QwertySwipeSymbols.slotIds.associateWith { "EN-$it" }

        QwertySwipeSymbols.saveVersion(app, "第一套\u001E\u001F", presetA, english = false)
        QwertySwipeSymbols.saveVersion(app, "第二套", presetB, english = false)
        QwertySwipeSymbols.saveVersion(app, "CodeSet", presetEn, english = true)
        val expectedZh = QwertySwipeSymbols.versions(app, english = false)
        val expectedEn = QwertySwipeSymbols.versions(app, english = true)

        val exported = KeySettingsBackup.encode(app)

        QwertySwipeSymbols.deleteVersion(app, "第一套", english = false)
        QwertySwipeSymbols.saveVersion(app, "残留预设", presetEn, english = false)
        QwertySwipeSymbols.deleteVersion(app, "CodeSet", english = true)

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))

        val actualZh = QwertySwipeSymbols.versions(app, english = false)
        val actualEn = QwertySwipeSymbols.versions(app, english = true)
        assertEquals(listOf(QwertySwipeSymbols.LEGACY_VERSION, QwertySwipeSymbols.V1012_VERSION, "第一套", "第二套"), actualZh.keys.toList())
        assertEquals(expectedZh, actualZh)
        assertEquals("", actualZh.getValue("第一套").getValue("down.q"))
        assertEquals(listOf("CodeSet"), actualEn.keys.toList())
        assertEquals(expectedEn, actualEn)
    }

    /** T04 · 四方向字母滑动动作与手势开关（方向反转、角标输入模式、键盘滑动模式、长按缩放）。 */
    @Test
    fun t04_fourWayLetterSwipesAndGestureSwitchesRoundTrip() {
        val zhSwipes = mapOf(
            "z.down" to "undo",
            "c.up" to "copy",
            "x.left" to "cut",
            "v.right" to "text:https://cyletix.example",
        )
        val enSwipes = mapOf(
            "a.left" to "select_all",
            "e.right" to "text:Hello, world!",
        )
        QwertySwipeSymbols.save(app, english = false, values = emptyMap(), swipes = zhSwipes)
        QwertySwipeSymbols.save(app, english = true, values = emptyMap(), swipes = enSwipes)
        KeyboardInputPreferences.read(app).copy(
            reverseSymbolSwipe = true,
            symbolInputMode = SymbolInputMode.LONG_PRESS,
            symbolLongPressSeconds = 0.35f,
            longPressScalesAll = true,
            symbolSwipeDp = 62f,
            keySlideMode = KeySlideMode.STROKE_ASSIST,
            strokeAssistSlide = true,
            cursorGesture = CursorGestureMode.SPACE,
            spaceHold = SpaceHoldAction.CURSOR,
        ).save(app)

        val exported = KeySettingsBackup.encode(app)

        QwertySwipeSymbols.save(app, english = false, values = emptyMap(), swipes = mapOf("q.up" to "paste"))
        QwertySwipeSymbols.save(app, english = true, values = emptyMap(), swipes = emptyMap())
        KeyboardInputPreferences.read(app).copy(
            reverseSymbolSwipe = false,
            symbolInputMode = SymbolInputMode.SWIPE_UP,
            symbolLongPressSeconds = 0.8f,
            longPressScalesAll = false,
            symbolSwipeDp = 34f,
            keySlideMode = KeySlideMode.CORNER_SYMBOL,
            strokeAssistSlide = false,
        ).save(app)

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))

        assertEquals(zhSwipes, LetterSwipeBindings.load(app, false))
        assertEquals(enSwipes, LetterSwipeBindings.load(app, true))
        val restored = KeyboardInputPreferences.read(app)
        assertTrue(restored.reverseSymbolSwipe)
        assertEquals(SymbolInputMode.LONG_PRESS, restored.symbolInputMode)
        assertEquals(0.35f, restored.symbolLongPressSeconds, 1e-4f)
        assertTrue(restored.longPressScalesAll)
        assertEquals(62f, restored.symbolSwipeDp, 1e-4f)
        // 12-13：恢复的是每类键盘的「键上滑动」选择。
        assertTrue(com.kingzcheung.xime.ui.keyboard.KeySlide.STROKE in restored.keySlides.chineseLetters)
        assertTrue(restored.strokeAssistSlideActive)
        // reverse=true 时 upperDirection="up"，c.up=copy 应显示在上方角标
        assertEquals("复制" to null, LetterSwipeBindings.cornerLabels(restored.chineseLetterSwipes, "c", restored.reverseSymbolSwipe))
    }

    /** T05 · 全角半角跟随：恢复后全角/半角切换实时改变跟随槽位，不跟随槽位保持固定字符。 */
    @Test
    fun t05_fullHalfWidthFollowRulesRoundTripAndAffectLiveGestures() {
        // BOTH 默认全不跟随：打开 up.a ("！") 跟随，保持 down.z ("-") 不跟随
        // UP 默认第二三排标点跟随：关掉 up.s ("～") 的默认跟随
        QwertySwipeSymbols.save(
            app,
            english = false,
            values = mapOf("up.a" to "！"),
            variant = CornerVariant.BOTH,
            follows = mapOf("up.a" to true, "down.z" to false),
        )
        QwertySwipeSymbols.save(
            app,
            english = false,
            values = emptyMap(),
            variant = CornerVariant.UP,
            follows = mapOf("up.s" to false),
        )

        val exported = KeySettingsBackup.encode(app)

        QwertySwipeSymbols.save(app, false, emptyMap(), variant = CornerVariant.BOTH, follows = mapOf("up.a" to false))
        QwertySwipeSymbols.save(app, false, emptyMap(), variant = CornerVariant.UP, follows = mapOf("up.s" to true))

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")

        KeysConfigHelper.cornerVariant = CornerVariant.BOTH
        KeysConfigHelper.cornerFullWidth = true
        assertEquals("！", KeysConfigHelper.getKeyGesture("a", false)!!.swipeUp!!.value)
        KeysConfigHelper.cornerFullWidth = false
        assertEquals("!", KeysConfigHelper.getKeyGesture("a", false)!!.swipeUp!!.value)

        KeysConfigHelper.cornerVariant = CornerVariant.UP
        KeysConfigHelper.cornerFullWidth = false
        // up.s 被用户关闭了跟随，半角模式下仍保持全角 "～"；同排未改的 up.z ("！") 默认跟随变成 "!"
        assertEquals("～", KeysConfigHelper.getKeyGesture("s", false)!!.swipeUp!!.value)
        assertEquals("!", KeysConfigHelper.getKeyGesture("z", false)!!.swipeUp!!.value)
    }

    /** T06 · 14 键角标与九键数字键动作：合并键符号、空值及九键动作精确还原。 */
    @Test
    fun t06_fourteenKeyCornersAndT9SwipesRoundTrip() {
        FourteenKeySymbols.save(app, mapOf("up.qw" to "①", "down.er" to ""))
        LetterSwipeBindings.saveMerged(app, InputLayout.MERGED14.id,
            mapOf("as.down" to "select_all", "df.down" to "expand_candidates"), FourteenKeySymbols.keys)
        LetterSwipeBindings.saveT9(app, mapOf("2.lower" to "paste", "9.lower" to "select_all"))
        KeyboardInputPreferences.read(app).copy(
            fourteenLetterSwipe = false,
            fourteenLetterSwipeDp = 36f,
            t9FlickLetters = true,
            t9GlideTyping = false,
        ).save(app)

        val exported = KeySettingsBackup.encode(app)

        FourteenKeySymbols.save(app, mapOf("up.qw" to "9", "up.ty" to "残留", "down.er" to "@"))
        LetterSwipeBindings.saveMerged(app, InputLayout.MERGED14.id, mapOf("zx.up" to "cut"), FourteenKeySymbols.keys)
        LetterSwipeBindings.saveT9(app, mapOf("5.lower" to "cut"))
        KeyboardInputPreferences.read(app).copy(fourteenLetterSwipe = true, t9FlickLetters = false).save(app)

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))

        assertEquals(mapOf("up.qw" to "①", "down.er" to ""), FourteenKeySymbols.load(app))
        assertEquals(mapOf("as.down" to "select_all", "df.down" to "expand_candidates"),
            LetterSwipeBindings.loadMerged(app, InputLayout.MERGED14.id))
        assertEquals(mapOf("2.lower" to "paste", "9.lower" to "select_all"), LetterSwipeBindings.loadT9(app))
        val restoredPrefs = KeyboardInputPreferences.read(app)
        assertFalse(restoredPrefs.fourteenLetterSwipe)
        assertEquals(36f, restoredPrefs.fourteenLetterSwipeDp, 1e-4f)
        assertTrue(restoredPrefs.t9FlickLetters)

        KeysConfigHelper.setActiveKeyboardSchema("pinyin_14jian")
        assertEquals("①", KeysConfigHelper.getKeyGesture("qw", false)!!.swipeUp!!.value)
        assertEquals(GestureAction.NONE, KeysConfigHelper.getKeyGesture("er", false)!!.swipeDown!!.action)
        assertEquals(FourteenKeySymbols.up.getValue("ty"), KeysConfigHelper.getKeyGesture("ty", false)!!.swipeUp!!.value)
    }

    /** T07 · 七类固定符号栏：内容、顺序与尾部空格（如 ", "）原样保留。 */
    @Test
    fun t07_allSevenSideSymbolTargetsPreserveOrderAndTrailingSpaces() {
        val prefs = SettingsPreferences.getPrefsPublic(app)
        val expected = mapOf(
            SideSymbolTarget.T9 to listOf(", ", ". ", "？！"),
            SideSymbolTarget.STROKE to listOf("一", "丨", "； "),
            SideSymbolTarget.HANDWRITING to listOf("、", "，", "。"),
            SideSymbolTarget.HANDWRITING_ROW to listOf("1", "2", "3", "4", "5", "6"),
            SideSymbolTarget.COMMON to listOf("★", "☆", "→ "),
            SideSymbolTarget.NUMBER_ROW to listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9"),
            SideSymbolTarget.NUMBER to listOf("+", "-", "×", "÷", "="),
        )
        val edit = prefs.edit().putString("fixed_symbols", "legacy1\nlegacy2")
        expected.forEach { (target, cells) -> edit.putString(target.prefKey, cells.joinToString("\n")) }
        edit.commit()

        val exported = KeySettingsBackup.encode(app)

        // 修改 T9 栏并删除 COMMON 栏
        prefs.edit()
            .putString(SideSymbolTarget.T9.prefKey, "wrong")
            .remove(SideSymbolTarget.COMMON.prefKey)
            .putString("fixed_symbols", "changed")
            .commit()

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))

        expected.forEach { (target, cells) ->
            assertEquals(target.name, cells, SideSymbolTarget.parse(prefs.getString(target.prefKey, null)))
        }
        assertEquals("legacy1\nlegacy2", prefs.getString("fixed_symbols", null))
    }

    /** T08 · 自建合并键布局角标：布局匹配时精确还原且不影响备份后新建的其他布局；不匹配时拒绝导入。 */
    @Test
    fun t08_customMergedLayoutSymbolsMatchSucceedsAndMismatchIsRejected() {
        val rimeDir = File(app.filesDir, "rime").apply { mkdirs() }
        File(rimeDir, "rime_ice.schema.yaml").writeText(
            """
            schema:
              schema_id: rime_ice
              name: 雾凇拼音
            speller:
              alphabet: abcdefghijklmnopqrstuvwxyz
              algebra:
                - abbrev/^(.*[A-Z].*)$/\L$1/
            translator:
              dictionary: rime_ice
            """.trimIndent()
        )
        val layout1 = CustomKeyboardLayout(
            id = "custom_pinyin_11111111111111111111111111111111",
            name = "自建合并A",
            rows = CustomKeyboardLayout.BASE.map { it.map(Char::toString) },
        ).merge("q")
        CustomKeyboardLayouts.save(app, layout1)
        CustomLayoutSymbols.save(app, layout1, mapOf("up.qw" to "★", "down.qw" to ""))

        val exported = KeySettingsBackup.encode(app)

        // 备份后：污染 layout1，并新建另一个合并布局 layout2
        val layout2 = CustomKeyboardLayout(
            id = "custom_pinyin_22222222222222222222222222222222",
            name = "自建合并B",
            rows = CustomKeyboardLayout.BASE.map { it.map(Char::toString) },
        ).merge("a")
        CustomKeyboardLayouts.save(app, layout2)
        CustomLayoutSymbols.save(app, layout1, mapOf("up.qw" to "!", "up.e" to "残留"))
        CustomLayoutSymbols.save(app, layout2, mapOf("up.as" to "保留B"))

        val plan = KeySettingsBackup.decode(exported)
        KeySettingsBackup.apply(app, plan)

        assertEquals(mapOf("up.qw" to "★", "down.qw" to ""), CustomLayoutSymbols.load(app, layout1))
        assertEquals(mapOf("up.as" to "保留B"), CustomLayoutSymbols.load(app, layout2))

        // 把 layout1 的合并结构改掉（拆开 qw 再合并 e/r），再次导入应拒绝且不破坏现有值
        val alteredLayout1 = layout1.split("qw").merge("e")
        CustomKeyboardLayouts.save(app, alteredLayout1)
        CustomLayoutSymbols.save(app, alteredLayout1, mapOf("up.er" to "当前值"))

        assertThrows(IllegalArgumentException::class.java) {
            KeySettingsBackup.apply(app, plan)
        }
        assertEquals(mapOf("up.er" to "当前值"), CustomLayoutSymbols.load(app, alteredLayout1))
    }

    /** T09 · 旧版迁移标记：恢复到全新环境后再次 loadConfig 不会重跑历史迁移清空用户角标。 */
    @Test
    fun t09_migrationFlagsPreventLegacyMigrationsFromWipingRestoredOverrides() {
        val prefs = SettingsPreferences.getPrefsPublic(app)
        // 模拟尚未完成 zxcv 迁移但已有角标修改的状态，encode 应先完成迁移并写入规范标记
        prefs.edit()
            .putString("qwerty_symbols_zh_up.q", "★")
            .putBoolean(LetterSwipeBindings.LEGACY_ZXCV_KEY, true)
            .commit()

        val exported = KeySettingsBackup.encode(app)
        val plan = KeySettingsBackup.decode(exported)

        // 模拟一台全新安装的设备（无任何迁移标记）直接导入该按键备份
        prefs.edit().clear().commit()
        KeySettingsBackup.apply(app, plan)
        // 再次触发多次配置加载与滑动读取，确认角标不被清空、旧布局迁移不再重复触发
        KeysConfigHelper.loadConfig(app)
        LetterSwipeBindings.load(app, false)

        assertEquals("★", QwertySwipeSymbols.load(app, false)["up.q"])
        assertTrue(LetterSwipeBindings.hasEditPreset(LetterSwipeBindings.load(app, false), reverse = false))
        assertFalse(prefs.contains(LetterSwipeBindings.LEGACY_ZXCV_KEY))
    }

    /** T10 · 幂等性：同一份按键备份连续恢复两次，第二次不产生任何额外键值变化。 */
    @Test
    fun t10_applyingSameBackupTwiceIsIdempotent() {
        QwertySwipeSymbols.save(app, false, mapOf("up.q" to "★", "down.z" to ""), swipes = mapOf("a.left" to "undo"))
        FourteenKeySymbols.save(app, mapOf("up.qw" to "①"))
        val plan = KeySettingsBackup.decode(KeySettingsBackup.encode(app))

        KeySettingsBackup.apply(app, plan)
        val afterFirst = JSONObject(BackupManager.prefsToJson(SettingsPreferences.getPrefsPublic(app))).toString()
        val encodedFirst = JSONObject(KeySettingsBackup.encode(app).decodeToString()).getJSONObject("settings").toString()

        KeySettingsBackup.apply(app, plan)
        val afterSecond = JSONObject(BackupManager.prefsToJson(SettingsPreferences.getPrefsPublic(app))).toString()
        val encodedSecond = JSONObject(KeySettingsBackup.encode(app).decodeToString()).getJSONObject("settings").toString()

        assertEquals(afterFirst, afterSecond)
        assertEquals(encodedFirst, encodedSecond)
    }

    /** T11 & T12 · 旧版 ZIP 保持合并兼容；新版 ZIP（keySettingsSnapshot=1）精确清除备份后新增的按键覆盖值并保留设备状态。 */
    @Test
    fun t11_t12_oldZipMergesWhileNewZipSnapshotRemovesPostBackupKeyOverrides() {
        val prefs = SettingsPreferences.getPrefsPublic(app)
        QwertySwipeSymbols.save(app, false, mapOf("up.w" to "★", "down.q" to ""))
        prefs.edit()
            .putBoolean("deployment_done", true)
            .putString("custom_non_key_pref", "from_backup")
            .commit()

        val zipOut = ByteArrayOutputStream()
        BackupManager.writeLocalBackup(app, zipOut, includePersonal = false)
        val newZipBytes = zipOut.toByteArray()

        // 确认新版 ZIP manifest 写入了 keySettingsSnapshot = 1
        val manifestText = readZipEntry(newZipBytes, BackupManager.META_PREFIX + "manifest.json")!!
        assertEquals(1, JSONObject(manifestText).getInt("keySettingsSnapshot"))

        // 备份后：新增多个按键覆盖值、修改本机其他未备份运行态
        QwertySwipeSymbols.save(app, false, mapOf("up.q" to "残留Q", "up.w" to "改坏W", "down.q" to "?"))
        FourteenKeySymbols.save(app, mapOf("up.qw" to "残留14"))
        LetterSwipeBindings.saveT9(app, mapOf("3.lower" to "cut"))
        prefs.edit()
            .putString("later_non_key_pref", "stay_merged")
            .commit()

        assertTrue(restoreZipInJvm(newZipBytes).isSuccess)
        KeysConfigHelper.loadConfig(app)

        // T12：新版 ZIP 恢复后，备份后多出来的按键覆盖值全部被清除，非按键设置与设备状态保留
        assertFalse(prefs.contains("qwerty_symbols_zh_up.q"))
        assertEquals("★", prefs.getString("qwerty_symbols_zh_up.w", null))
        assertEquals("", prefs.getString("qwerty_symbols_zh_down.q", null))
        assertTrue(FourteenKeySymbols.load(app).isEmpty())
        assertTrue(LetterSwipeBindings.loadT9(app).isEmpty())
        assertTrue(prefs.getBoolean("deployment_done", false))
        assertEquals("from_backup", prefs.getString("custom_non_key_pref", null))
        assertEquals("stay_merged", prefs.getString("later_non_key_pref", null))

        // T11：旧版 ZIP（无 keySettingsSnapshot）恢复时保持原有合并行为，不清除旧备份中未出现的键
        QwertySwipeSymbols.save(app, false, mapOf("up.q" to "旧包应保留", "up.w" to "旧包被覆盖"))
        val legacyZip = buildZip(
            mapOf(
                BackupManager.META_PREFIX + "manifest.json" to """{"app":"CyIME","format":2}""",
                BackupManager.META_PREFIX + "settings.json" to """{"qwerty_symbols_zh_up.w":{"t":"s","v":"旧包值"}}""",
            )
        )
        assertTrue(restoreZipInJvm(legacyZip).isSuccess)
        assertEquals("旧包应保留", prefs.getString("qwerty_symbols_zh_up.q", null))
        assertEquals("旧包值", prefs.getString("qwerty_symbols_zh_up.w", null))
    }

    /** T13 · 自定义双拼和自建布局键宽在手机 ZIP 恢复后编码与布局完全一致。 */
    @Test
    fun t13_customDoublePinyinAndLayoutWidthsRoundTripInPhoneZip() {
        val rimeDir = File(app.filesDir, "rime").apply { mkdirs() }
        File(rimeDir, "rime_ice.schema.yaml").writeText(
            """
            schema:
              schema_id: rime_ice
              name: 雾凇拼音
            speller:
              alphabet: abcdefghijklmnopqrstuvwxyz
              algebra:
                - abbrev/^(.*[A-Z].*)$/\L$1/
            translator:
              dictionary: rime_ice
            """.trimIndent()
        )
        val layout = CustomKeyboardLayout(
            id = "custom_pinyin_33333333333333333333333333333333",
            name = "宽键合并",
            rows = CustomKeyboardLayout.BASE.map { it.map(Char::toString) },
        ).merge("q").withWidth("qw", 2.4f).withWidth(CustomKeyboardLayout.SHIFT, 1.8f)
        CustomKeyboardLayouts.save(app, layout)

        val flypy = DoublePinyinScheme.ALL_BUILTINS.first { it.id == "double_pinyin_flypy" }
        val customDp = DoublePinyinScheme.fresh(flypy, "自建双拼测试")
        val dpJson = org.json.JSONArray().put(
            JSONObject()
                .put("id", customDp.id)
                .put("name", customDp.name)
                .put("initials", JSONObject(customDp.initials.mapValues { it.value.toString() }))
                .put("finals", JSONObject(customDp.finals.mapValues { it.value.toString() }))
                .put("zero", JSONObject(customDp.zero))
        ).toString()
        File(app.filesDir, DoublePinyinSchemes.FILE).writeText(dpJson)

        val zipBytes = ByteArrayOutputStream().also { BackupManager.writeLocalBackup(app, it, includePersonal = false) }.toByteArray()

        File(app.filesDir, "custom-keyboard-layouts.json").delete()
        File(app.filesDir, DoublePinyinSchemes.FILE).delete()
        CustomKeyboardLayouts.load(app)
        DoublePinyinSchemes.load(app)

        assertTrue(restoreZipInJvm(zipBytes).isSuccess)
        val restoredLayout = CustomKeyboardLayouts.load(app).single { it.id == layout.id }
        val restoredDp = DoublePinyinSchemes.load(app).single { it.id == customDp.id }

        assertEquals(layout.rows, restoredLayout.rows)
        assertEquals(2.4f, restoredLayout.widthOf("qw"), 1e-4f)
        assertEquals(1.8f, restoredLayout.sideWidth(CustomKeyboardLayout.SHIFT)!!, 1e-4f)
        assertEquals(customDp.name, restoredDp.name)
        assertEquals(customDp.initials, restoredDp.initials)
        assertEquals(customDp.finals, restoredDp.finals)
        assertEquals(customDp.zero, restoredDp.zero)
    }

    /** T14 · WebDAV ZIP 归档（archiveBytes + checkDownloadedBackup）与本地 ZIP 快照恢复结果一致。 */
    @Test
    fun t14_webDavArchiveBytesParityWithLocalSnapshotRestore() {
        QwertySwipeSymbols.save(app, false, mapOf("up.p" to "§"), swipes = mapOf("p.left" to "home"))
        val uploaded = BackupManager.archiveBytes(app, includePersonal = false, includeClipboardHistory = false)
        val checked = BackupManager.checkDownloadedBackup(uploaded)

        QwertySwipeSymbols.save(app, false, mapOf("up.p" to "X", "up.o" to "残留O"), swipes = mapOf("p.left" to "end"))

        assertTrue(restoreZipInJvm(checked).isSuccess)
        KeysConfigHelper.loadConfig(app)

        assertEquals(mapOf("up.p" to "§"), QwertySwipeSymbols.load(app, false))
        assertEquals(mapOf("p.left" to "home"), LetterSwipeBindings.load(app, false))
    }

    /** T15 · 跨端 JSON 隔离性：仍不导出本机按键角标、滑动动作与自建布局，合并跨端 JSON 也不抹掉本机按键配置。 */
    @Test
    fun t15_portableJsonStillExcludesLocalKeyLayoutsAndPreservesThemOnMerge() {
        QwertySwipeSymbols.save(app, false, mapOf("up.q" to "★"), swipes = mapOf("q.left" to "undo"))
        QwertySwipeSymbols.saveVersion(app, "本机预设", QwertySwipeSymbols.slotIds.associateWith { "P" })
        FourteenKeySymbols.save(app, mapOf("up.qw" to "①"))

        val portableJson = PortablePreferences.export(app).toString()
        assertFalse(portableJson.contains("qwerty_symbols"))
        assertFalse(portableJson.contains("letter_swipes"))
        assertFalse(portableJson.contains("k14_symbols"))
        assertFalse(portableJson.contains("本机预设"))

        val incoming = PortableBackup.decode("""{"schema":1,"preferences":{"Theme":"dark","SwipeUpHints":false},"phrases":[]}""")
        PortablePreferences.apply(app, incoming.typing, incoming.changes)

        assertEquals(mapOf("up.q" to "★"), QwertySwipeSymbols.load(app, false))
        assertEquals(mapOf("q.left" to "undo"), LetterSwipeBindings.load(app, false))
        assertTrue("本机预设" in QwertySwipeSymbols.versions(app))
        assertEquals(mapOf("up.qw" to "①"), FourteenKeySymbols.load(app))
    }

    /** T16 · 恶意或损坏 JSON：严格拒绝非法键、错误类型、越界数值、非法动作、损坏预设与超大文件。 */
    @Test
    fun t16_malformedAndMaliciousPayloadsAreRejected() {
        val validRoot = JSONObject(KeySettingsBackup.encode(app).decodeToString())

        fun assertRejected(mutator: (JSONObject) -> ByteArray) {
            assertThrows(Exception::class.java) {
                KeySettingsBackup.decode(mutator(JSONObject(validRoot.toString())))
            }
        }

        // 超大文件
        assertThrows(IllegalArgumentException::class.java) {
            KeySettingsBackup.decode(ByteArray(KeySettingsBackup.MAX_BYTES + 1) { ' '.code.toByte() })
        }
        // 错误 format / version
        assertRejected { it.put("format", "portable").toString().toByteArray() }
        assertRejected { it.put("version", 2).toString().toByteArray() }
        // 非按键白名单键（如密码或主题）
        assertRejected {
            it.getJSONObject("settings").put("webdav_password", JSONObject().put("t", "s").put("v", "leak"))
            it.toString().toByteArray()
        }
        // 类型标注不符或值类型伪造（字符串冒充布尔/浮点数）
        assertRejected {
            it.getJSONObject("settings").put("reverse_symbol_swipe", JSONObject().put("t", "s").put("v", "true"))
            it.toString().toByteArray()
        }
        assertRejected {
            it.getJSONObject("settings").put("reverse_symbol_swipe", JSONObject().put("t", "b").put("v", "true"))
            it.toString().toByteArray()
        }
        assertRejected {
            it.getJSONObject("settings").put("symbol_swipe_dp", JSONObject().put("t", "f").put("v", "50"))
            it.toString().toByteArray()
        }
        // 越界浮点数
        assertRejected {
            it.getJSONObject("settings").put("symbol_swipe_dp", JSONObject().put("t", "f").put("v", 9999.0))
            it.toString().toByteArray()
        }
        // 非法滑动动作与重复槽位
        assertRejected {
            it.getJSONObject("settings").put(
                LetterSwipeBindings.CHINESE,
                JSONObject().put("t", "ss").put("v", org.json.JSONArray(listOf("q.left\texec_cmd"))),
            )
            it.toString().toByteArray()
        }
        assertRejected {
            it.getJSONObject("settings").put(
                LetterSwipeBindings.CHINESE,
                JSONObject().put("t", "ss").put("v", org.json.JSONArray(listOf("q.left\tundo", "q.left\tcopy"))),
            )
            it.toString().toByteArray()
        }
        // 非法九键槽位与全角半角跟随项
        assertRejected {
            it.getJSONObject("settings").put(
                LetterSwipeBindings.T9,
                JSONObject().put("t", "ss").put("v", org.json.JSONArray(listOf("0.lower\tundo"))),
            )
            it.toString().toByteArray()
        }
        assertRejected {
            it.getJSONObject("settings").put(
                "qwerty_symbol_follow_zh_",
                JSONObject().put("t", "ss").put("v", org.json.JSONArray(listOf("up.q=2"))),
            )
            it.toString().toByteArray()
        }
        // 损坏的符号预设记录（字段数不足 53）
        assertRejected {
            it.getJSONObject("settings").put(
                "qwerty_symbol_versions",
                JSONObject().put("t", "s").put("v", "坏预设\u001F1\u001F2"),
            )
            it.toString().toByteArray()
        }
        // 缺少迁移标记
        assertRejected {
            it.getJSONObject("settings").remove("qwerty_symbol_variants_adopted")
            it.toString().toByteArray()
        }
    }

    /** T17 · 写入失败回滚：恢复提交失败时，原有的按键配置不被破坏。 */
    @Test
    fun t17_commitFailureLeavesExistingKeySettingsIntact() {
        QwertySwipeSymbols.save(app, false, mapOf("up.q" to "新备份值"))
        val plan = KeySettingsBackup.decode(KeySettingsBackup.encode(app))

        // 先设成恢复前的配置
        QwertySwipeSymbols.save(app, false, mapOf("up.q" to "恢复前Q", "up.z" to "恢复前Z"))
        val realPrefs = SettingsPreferences.getPrefsPublic(app)

        // 构造一个首次 commit 返回 false、回滚 commit 放行的 Context 包装器
        var failFirstCommit = true
        val failingPrefs = object : SharedPreferences by realPrefs {
            override fun edit(): SharedPreferences.Editor {
                val delegate = realPrefs.edit()
                return object : SharedPreferences.Editor by delegate {
                    override fun commit(): Boolean {
                        if (failFirstCommit) {
                            failFirstCommit = false
                            return false
                        }
                        return delegate.commit()
                    }
                }
            }
        }
        val failingContext = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == BackupManager.PREFS_NAME_SETTINGS) failingPrefs else super.getSharedPreferences(name, mode)
        }

        assertThrows(IllegalStateException::class.java) {
            KeySettingsBackup.apply(failingContext, plan)
        }
        assertEquals(mapOf("up.q" to "恢复前Q", "up.z" to "恢复前Z"), QwertySwipeSymbols.load(app, false))
    }

    /** T18 · 模拟进程重启：清空内存方案缓存后重新加载，所有角标、动作与手势开关仍然完全正确。 */
    @Test
    fun t18_simulatedProcessRestartPreservesAllRestoredKeyBehaviors() {
        QwertySwipeSymbols.save(
            app,
            english = false,
            values = mapOf("up.k" to "⌘", "down.l" to ""),
            swipes = mapOf("k.left" to "clipboard"),
            variant = CornerVariant.NR_UP,
        )
        SettingsPreferences.setNumberRowEnabled(app, true)
        SettingsPreferences.setSwipeUpHintsEnabled(app, true)
        SettingsPreferences.setSwipeDownHintsEnabled(app, false)

        val exported = KeySettingsBackup.encode(app)

        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))

        // 模拟进程重启后的冷启动顺序
        KeysConfigHelper.clearSchemaBindingsForTest()
        KeysConfigHelper.cornerVariant = CornerVariant.BOTH
        KeysConfigHelper.loadConfig(app)
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
        val prefsAfterRestart = KeyboardInputPreferences.read(app)

        assertEquals(CornerVariant.NR_UP, KeysConfigHelper.cornerVariant)
        assertTrue(prefsAfterRestart.numberRow)
        assertTrue(prefsAfterRestart.swipeUpHints)
        assertFalse(prefsAfterRestart.swipeDownHints)
        assertEquals("⌘", KeysConfigHelper.getKeyGesture("k", false)!!.swipeUp!!.value)
        assertEquals(GestureAction.NONE, KeysConfigHelper.getKeyGesture("l", false)!!.swipeDown!!.action)
        assertEquals(mapOf("k.left" to "clipboard"), prefsAfterRestart.chineseLetterSwipes)
    }

    private val fourModes = CornerModes(CornerMode.SWIPE_BUBBLE, CornerMode.SWIPE_LONG, CornerMode.LONG_ONLY, CornerMode.SWIPE)

    private fun saveCorners(modes: CornerModes, longOnlyBubble: Boolean, otherPages: Boolean) {
        val now = KeyboardInputPreferences.read(app)
        now.copy(cornerSettings = now.cornerSettings.copy(modes = modes, longOnlyBubble = longOnlyBubble,
            otherPagesCorners = otherPages)).save(app)
    }

    private fun assertCorners(modes: CornerModes, longOnlyBubble: Boolean, otherPages: Boolean) {
        val now = KeyboardInputPreferences.read(app).cornerSettings
        assertEquals(modes, now.modes)
        assertEquals(longOnlyBubble, now.longOnlyBubble)
        assertEquals(otherPages, now.otherPagesCorners)
    }

    /** 导出的文件去掉「角标输入方式」那一组，就是 12-18 以前导出的样子。 */
    private fun withoutCornerModes(settings: JSONObject) {
        SlideKeyboard.entries.forEach { settings.remove(CornerModes.prefKey(it)) }
        listOf(CornerModes.MIGRATED_KEY, KeyboardInputPreferences.OTHER_PAGES_CORNERS_KEY,
            KeyboardInputPreferences.LONG_ONLY_BUBBLE_KEY).forEach { settings.remove(it) }
    }

    /** T19 · 角标输入方式：每个键盘各自的方式导出再导入原样回来；清空的手机上导入也一样。 */
    @Test
    fun t19_cornerModesRoundTrip() {
        saveCorners(fourModes, longOnlyBubble = true, otherPages = false)
        val exported = KeySettingsBackup.encode(app)

        saveCorners(CornerModes.all(CornerMode.SWIPE), longOnlyBubble = false, otherPages = true)
        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))
        assertCorners(fourModes, longOnlyBubble = true, otherPages = false)

        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))
        assertCorners(fourModes, longOnlyBubble = true, otherPages = false)
    }

    /** T20 · 老备份没有这一项：别的按键设置照备份换，本机选的角标方式不动（按键备份、手机 ZIP 都一样）。 */
    @Test
    fun t20_oldBackupsKeepTheCurrentCornerModes() {
        val prefs = SettingsPreferences.getPrefsPublic(app)
        prefs.edit().putString("qwerty_symbols_zh_up.w", "★").commit()
        val root = JSONObject(KeySettingsBackup.encode(app).toString(Charsets.UTF_8))
        withoutCornerModes(root.getJSONObject("settings"))

        saveCorners(fourModes, longOnlyBubble = true, otherPages = false)
        prefs.edit().putString("qwerty_symbols_zh_up.w", "wrong").commit()
        KeySettingsBackup.apply(app, KeySettingsBackup.decode(root.toString().toByteArray(Charsets.UTF_8)))
        assertEquals("★", prefs.getString("qwerty_symbols_zh_up.w", null))
        assertCorners(fourModes, longOnlyBubble = true, otherPages = false)

        val out = ByteArrayOutputStream()
        BackupManager.writeLocalBackup(app, out, includePersonal = false)
        val zip = out.toByteArray()
        val settings = JSONObject(readZipEntry(zip, BackupManager.META_PREFIX + "settings.json")!!)
        withoutCornerModes(settings)
        val oldZip = buildZip(mapOf(BackupManager.META_PREFIX + "manifest.json" to readZipEntry(zip, BackupManager.META_PREFIX + "manifest.json")!!,
            BackupManager.META_PREFIX + "settings.json" to settings.toString()))
        prefs.edit().putString("qwerty_symbols_zh_up.w", "wrong").commit()
        restoreZipInJvm(oldZip).getOrThrow()
        assertEquals("★", prefs.getString("qwerty_symbols_zh_up.w", null))
        assertCorners(fourModes, longOnlyBubble = true, otherPages = false)
    }

    /** T21 · 旧版本升上来、还没动过设置就导出：导出的是现在键盘上用的方式，导进已经选过别的方式的手机也对。 */
    @Test
    fun t21_notYetMigratedSettingsExportTheEffectiveCornerModes() {
        val prefs = SettingsPreferences.getPrefsPublic(app)
        prefs.edit().putBoolean(KeyboardInputPreferences.CORNER_SYMBOL_INPUT_KEY, true)
            .putString("symbol_input_mode", SymbolInputMode.LONG_PRESS.name).commit()
        val before = KeyboardInputPreferences.read(app)
        assertFalse(prefs.contains(CornerModes.MIGRATED_KEY))
        val exported = KeySettingsBackup.encode(app)
        assertEquals(before.cornerModes, KeyboardInputPreferences.read(app).cornerModes)

        saveCorners(fourModes, longOnlyBubble = true, otherPages = false)
        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))
        assertEquals(CornerModes.all(CornerMode.SWIPE_LONG), KeyboardInputPreferences.read(app).cornerModes)
    }

    /**
     * T22 · 单独设置的布局：导出再导入原样回来，备份里没有单独设置的就清掉本机的；还没有这个功能时导出的（没有这一项）不动本机的。
     * 手机 ZIP 一样；写坏的值不收。
     */
    @Test
    fun t22_separatelySetLayoutsTravelWithTheBackup() {
        val merged = SlideKeyboard.MERGED
        fun layouts() = KeyboardInputPreferences.read(app).cornerSettings.layouts
        val none = KeySettingsBackup.encode(app)
        KeyboardInputPreferences.read(app).withOwnGestures(merged, "zh/qwerty_17")
            .editGestures(merged, "zh/qwerty_17") { withCornerMode(merged, CornerMode.LONG_ONLY) }.save(app)
        val own = layouts()
        assertEquals(setOf("zh/qwerty_17"), own.keys)
        val exported = KeySettingsBackup.encode(app)
        val out = ByteArrayOutputStream()
        BackupManager.writeLocalBackup(app, out, includePersonal = false)

        KeySettingsBackup.apply(app, KeySettingsBackup.decode(none))
        assertTrue(layouts().isEmpty())
        KeySettingsBackup.apply(app, KeySettingsBackup.decode(exported))
        assertEquals(own, layouts())
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
        restoreZipInJvm(out.toByteArray()).getOrThrow()
        assertEquals(own, layouts())

        val old = JSONObject(none.toString(Charsets.UTF_8))
        old.getJSONObject("settings").remove(LayoutGestures.KEY)
        KeySettingsBackup.apply(app, KeySettingsBackup.decode(old.toString().toByteArray(Charsets.UTF_8)))
        assertEquals(own, layouts())

        old.getJSONObject("settings").put(LayoutGestures.KEY, JSONObject().put("t", "s").put("v", "zh/qwerty_17\tMERGED\tGLIDE+KEY_LETTERS\tSWIPE"))
        assertThrows(IllegalArgumentException::class.java) { KeySettingsBackup.decode(old.toString().toByteArray(Charsets.UTF_8)) }
    }

    private fun restoreZipInJvm(bytes: ByteArray): Result<Unit> =
        BackupRestoreTransaction.restore(app.filesDir, BackupManager.preferenceStore(app), bytes)

    private fun readZipEntry(zipBytes: ByteArray, entryName: String): String? {
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: return null
                if (entry.name == entryName) return zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
    }

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, text) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(text.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** 冷启动快路不走启动时的完整核对：自建双拼的键位表得随键盘配置读进来，不然 ; 键、滑行、键上提示都没了。 */
    @Test
    fun keyboardConfigAloneBringsBackCustomDoublePinyin() {
        val scheme = DoublePinyinScheme.fresh(DoublePinyinScheme.ALL_BUILTINS.first { it.id == "double_pinyin_flypy" }, "自建")
        val json = org.json.JSONArray().put(
            JSONObject().put("id", scheme.id).put("name", scheme.name)
                .put("initials", JSONObject(scheme.initials.mapValues { it.value.toString() }))
                .put("finals", JSONObject(scheme.finals.mapValues { it.value.toString() }))
                .put("zero", JSONObject(scheme.zero)),
        ).toString()
        DoublePinyinSchemes.load(app)  // 文件还没有：进程刚起来时内存里就是空的
        assertEquals(null, DoublePinyinSchemes.find(scheme.id))
        File(app.filesDir, DoublePinyinSchemes.FILE).writeText(json)
        KeysConfigHelper.loadConfig(app)
        assertEquals("自建", DoublePinyinSchemes.find(scheme.id)?.name)
    }
}
