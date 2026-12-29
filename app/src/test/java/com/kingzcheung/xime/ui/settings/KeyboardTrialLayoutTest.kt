package com.kingzcheung.xime.ui.settings

import android.app.Application
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.KeyboardPanelLaunch
import com.kingzcheung.xime.keyboard.KeyboardPanelLaunch.Trial
import com.kingzcheung.xime.rime.RimePaths
import com.kingzcheung.xime.service.showingTrialKeys
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** 他 12-18 选的「弹出选中的那种」：「按键与手势」里选着哪种键盘，试打框就带着哪个方案；他存的当前布局不变。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w411dp-h2200dp-xhdpi")
class KeyboardTrialLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun click(tag: String) {
        rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    private fun show(current: String, enabled: List<String>, deployed: List<String> = enabled) {
        val context = rule.activity
        Settings.Secure.putString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, "${context.packageName}/.Ime")
        val rime = SchemaManager.getRimeDir(context).apply { mkdirs() }
        enabled.forEach { File(rime, "$it.schema.yaml").writeText("schema:\n  schema_id: $it\n") }
        SchemaManager.setEnabledSchemas(context, enabled)
        RimePaths.activeBuild(context).mkdirs()
        deployed.forEach { File(RimePaths.activeBuild(context), "$it.schema.yaml").writeText("") }
        SettingsPreferences.setCurrentSchema(context, current)
        KeysConfigHelper.loadConfig(context)
        KeyboardThemes.initFromConfig(context)
        rule.setContent {
            XimeTheme(darkTheme = true, themeId = "soft_blue") {
                KeyboardSettingsScaffold("按键与手势", {}, preview = true, keyboardButtonInBar = true) { modifier ->
                    Column(modifier.verticalScroll(rememberScrollState())) { KeyGestureSettingsSections() }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun field(view: View): EditText? = if (view.tag == "typing-trial-field") view as EditText
        else (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { field(group.getChildAt(it)) } }

    /** 点「试键盘」，看试打框带着什么，再关掉。 */
    private fun tried(): Trial? {
        rule.onNodeWithText("试键盘").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        val trial = Trial.parse(rule.runOnIdle { field(rule.activity.window.decorView)!!.privateImeOptions })
        rule.onAllNodesWithTag("typing-trial-keys-only").assertCountEquals(if (trial?.keysOnly == true) 1 else 0)
        rule.runOnIdle { KeyboardPanelLaunch.closeTypingTrial!!.invoke() }
        rule.waitForIdle()
        rule.onAllNodesWithTag("typing-trial").assertCountEquals(0)
        return trial
    }

    @Test fun everyPickOpensItsOwnLayoutAndKeepsTheSavedOne() {
        show("rime_ice", listOf("rime_ice", "pinyin_14jian", "t9_pinyin", "japanese"))
        assertEquals(Trial("rime_ice"), tried())
        click("gesture-keyboard:T9")
        assertEquals(Trial("t9_pinyin"), tried())
        click("gesture-keyboard:MERGED")
        assertEquals("「全部」：没在用合并键时用启用着的", Trial("pinyin_14jian"), tried())
        click("gesture-merged:K14")
        assertEquals(Trial("pinyin_14jian"), tried())
        click("gesture-merged:K17")
        assertEquals("没启用的只画键", Trial("pinyin_17jian", keysOnly = true), tried())
        assertEquals("画的是 17 键", "qwerty_17",
            KeyboardUiState(isAsciiMode = true, currentSchemaId = "rime_ice").showingTrialKeys("pinyin_17jian").inputProfile.layout.id)
        click("gesture-merged:K18")
        assertEquals(Trial("pinyin_18jian", keysOnly = true), tried())
        click("gesture-keyboard:OTHER_LETTERS")
        click("gesture-more:japanese")
        assertEquals(Trial("japanese"), tried())
        click("gesture-keyboard:OTHER_LETTERS")
        click("gesture-more:${InputModes.ENGLISH}")
        assertEquals("英文不用部署", Trial(InputModes.ENGLISH), tried())
        assertEquals("rime_ice", SettingsPreferences.getCurrentSchema(rule.activity))
    }

    @Test fun layoutInUseWinsWithinItsKind() {
        show("pinyin_18jian", listOf("rime_ice", "pinyin_14jian", "pinyin_18jian", "t9_pinyin"))
        assertEquals("26 键", Trial("rime_ice"), tried())
        click("gesture-keyboard:MERGED")
        assertEquals("正在用的 18 键", Trial("pinyin_18jian"), tried())
        click("gesture-merged:K14")
        assertEquals(Trial("pinyin_14jian"), tried())
        assertEquals("pinyin_18jian", SettingsPreferences.getCurrentSchema(rule.activity))
    }

    /** 停用了、以前编译过的：引擎还能用它，照样能打字。 */
    @Test fun disabledButStillDeployedLayoutCanType() {
        show("rime_ice", listOf("rime_ice", "t9_pinyin"), deployed = listOf("rime_ice", "t9_pinyin", "pinyin_14jian"))
        click("gesture-keyboard:MERGED")
        assertEquals(Trial("pinyin_14jian"), tried())
    }
}
