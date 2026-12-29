package com.kingzcheung.xime.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.association.AssociationManager
import com.kingzcheung.xime.association.PersonalContinuation
import com.kingzcheung.xime.association.PersonalLearningData
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class PortablePreferencesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun settingsOnlyExportDoesNotReadOrLeakPersonalOrDeviceData() = runBlocking {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        prefs.edit().putString("password", "secret").putString("current_schema", "private_layout")
            .putInt("dark_mode", 2).putBoolean("sound_enabled", false)
            .putBoolean(KeyboardInputPreferences.CANDIDATE_EMOJI_KEY, false).commit()
        PersonalDictManager.saveCustomPhrases(context, entries = listOf(DictEntry("私有短语", "dz", 321)))
        val text = PortableBackupIO.build(context, false).bytes.decodeToString()
        val json = JSONObject(text)
        assertFalse(json.has("personal"))
        assertFalse(listOf("secret", "private_layout", "私有短语").any { it in text })
        assertTrue(json.isNull("preferences"))
        assertEquals("system", json.getJSONObject("shared").getString("Theme"))
        assertFalse(json.getJSONObject("shared").getBoolean("CandidateEmoji"))
        assertFalse(json.getJSONObject("shared").getBoolean("KeySound"))
        assertFalse(json.getJSONObject("shared").has("ChinesePunctuation"))
    }

    @Test fun sparseMobileAndDesktopPreferencesOnlyChangeSelectedFields() = runBlocking {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        prefs.edit().putBoolean("mixed_input", true).putString("current_schema", "keep")
            .putInt("dark_mode", 1).putBoolean("paired_symbols", false).commit()
        val mobile = PortableBackup.decode("""{"schema":1,"source":"ios","preferences":null,"phrases":[],
            "shared":{"Prediction":false,"Theme":"light","KeyVibration":false,"current_schema":"wrong"}}""")
        PortableBackupIO.merge(context, mobile.select(true, false, false))
        assertTrue(prefs.getBoolean("mixed_input", false))
        assertFalse(SettingsPreferences.isSmartPredictionEnabled(context))
        assertEquals(1, SettingsPreferences.getDarkMode(context))
        assertFalse(SettingsPreferences.isVibrationEnabled(context))
        val desktop = PortableBackup.decode("""{"schema":1,"preferences":{"Theme":"system","Accent":"blue",
            "FontSize":22,"PairedSymbols":true,"PreeditPosition":"inline","CandidateComments":"hide",
            "CandidateEmoji":false,"LearnedMarkPen":true,"BackupIncludePersonal":true},"phrases":[]}""")
        PortableBackupIO.merge(context, desktop.select(false, true, false))
        assertEquals("soft_blue", SettingsPreferences.getKeyboardTheme(context))
        assertEquals(2, SettingsPreferences.getDarkMode(context))
        assertEquals(22, SettingsPreferences.getCandidateTextSize(context))
        assertEquals(SettingsPreferences.INPUT_TEXT_INPUT_BOX, SettingsPreferences.getInputTextLocation(context))
        assertEquals(CandidateCommentMode.HIDE, SettingsPreferences.candidateCommentMode(context))
        assertFalse(SettingsPreferences.isPairedSymbolsEnabled(context))
        PortableBackupIO.merge(context, desktop)
        assertTrue(SettingsPreferences.isPairedSymbolsEnabled(context))
        assertFalse(prefs.getBoolean(KeyboardInputPreferences.CANDIDATE_EMOJI_KEY, true))
        assertEquals("keep", prefs.getString("current_schema", null))
        assertFalse(prefs.contains("backup_include_personal"))
    }

    // 内存里的学习记录可以暂时超过上限，下次存盘才裁剪。以前备份导出的是没裁剪的，导出成功、恢复时整份被拒。
    @Test fun learningOverTheStorageLimitStillMakesABackupThatCanBeRestored() = runBlocking {
        val rows = List(PersonalLearningData.PHRASES_HIGH_WATER + 1) {
            PersonalContinuation("明天", String(charArrayOf('\u4e00' + it / 200, '\u5200' + it % 200)), 1 + it % 7)
        }
        AssociationManager.importLearningData(context, PersonalLearningData(phrases = rows), merge = false)
        val plan = PortableBackup.decode(PortableBackupIO.build(context, true).bytes.decodeToString())
        assertEquals(PersonalLearningData.PHRASES_KEPT, plan.learning!!.phrases.size)
        AssociationManager.importLearningData(context, PersonalLearningData(), merge = false)
    }
}
