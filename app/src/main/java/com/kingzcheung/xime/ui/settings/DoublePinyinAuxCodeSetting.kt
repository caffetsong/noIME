package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.SpellingPatches
import com.kingzcheung.xime.ui.keyboard.InputGestureLock
import com.kingzcheung.xime.ui.keyboard.InputGestureLocks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 形码表（用户 11-15 双拼辅助码；12-01 搬到「语言与方案 › 辅助码」，全拼也能用，键名不变）：关 / 自然码辅助码 / 小鹤形码，
 * 三选一，默认关。形码不再写进方案（AuxCodeController 交给引擎筛），这里改完照旧跑一遍 [SpellingPatches.apply]，把以前写进去的清掉；
 * 改完在后台写方案补丁再重新部署（[SpellingPatches.apply]），和「双拼简拼」同一条路。
 * 首次选表默认开启「双拼直接辅助」（不自动开启「大写字母输入形码」或「候选栏显示『辅』键」，避免抢占组词中 Shift 中英混输）。
 */
@Composable
internal fun DoublePinyinAuxCodeSetting(keyboardPrefs: KeyboardInputPreferences) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember(context) { mutableStateOf(SpellingPatches.auxCode(context)) }
    DisposableEffect(context) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SpellingPatches.AUX_CODE_KEY) selected = SpellingPatches.auxCode(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("double-pinyin-aux-code")) {
        Text("形码表", style = MaterialTheme.typography.bodyLarge)
        Text("全拼与双拼通用（26 键、14 键及自建字母/合并键）；选择形码表本身不会强制显示候选栏「辅」键，请配合下方触发方式使用。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.selectableGroup()) {
            (listOf(null) + SpellingPatches.AuxCode.entries).forEach { code ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("double-pinyin-aux-code:${code?.id ?: "off"}")
                    .selectable(selected == code, enabled = true, role = Role.RadioButton) {
                        if (selected == code) return@selectable
                        val prefs = SettingsPreferences.getPrefsPublic(context)
                        // 首次选用形码表时默认启用双拼直接辅助与分号引导，不改动 26 键布局开关，也不自动开大写形码或弹「辅」键。
                        if (code != null) {
                            val editor = prefs.edit()
                            if (!prefs.contains(com.kingzcheung.xime.service.AuxCodeController.AUTO_KEY)) {
                                editor.putBoolean(com.kingzcheung.xime.service.AuxCodeController.AUTO_KEY, true)
                            }
                            if (!prefs.contains(com.kingzcheung.xime.service.AuxCodeController.SEMICOLON_KEY)) {
                                editor.putBoolean(com.kingzcheung.xime.service.AuxCodeController.SEMICOLON_KEY, true)
                            }
                            editor.apply()
                        }
                        selected = code
                        SpellingPatches.setAuxCode(context, code)
                        com.kingzcheung.xime.rime.AuxCodeComments.prepare(context)
                        scope.launch(Dispatchers.IO) { runCatching { SpellingPatches.apply(context) } }
                    }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == code, onClick = null, enabled = true)
                    Column(Modifier.weight(1f)) {
                        Text(code?.title ?: "关", style = MaterialTheme.typography.bodyMedium)
                        if (code != null) Text(code.example, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
