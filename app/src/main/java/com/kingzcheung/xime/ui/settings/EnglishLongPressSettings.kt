package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.EnglishLongPress
import com.kingzcheung.xime.settings.EnglishLongPressGroup
import com.kingzcheung.xime.settings.GestureDef
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.InputProfiles
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.LongPressConfig
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.keyboard.SlideKeyboard
import com.kingzcheung.xime.ui.keyboard.forSlideKeyboard
import com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences

/**
 * 「按键与手势 › 英文长按弹出」（他 12-14：英文长按出什么给一个设置页面，按分类选；上下角标、数字、各种西欧字母）。
 * 每个分类一个勾选框，下面实时写出长按 A、Q 会弹出什么。默认只勾「西欧字母」，和原来一样。
 * 和键盘读同一份 KeyboardInputPreferences.englishLongPress；改了立刻交给 KeysConfigHelper，正在显示的键盘也跟着变。
 */
@Composable
internal fun EnglishLongPressSettings() {
    val context = LocalContext.current
    val saved = rememberKeyboardInputPreferences()
    var settings by remember(saved) { mutableStateOf(saved) }
    SettingsSection(title = "英文长按弹出", content = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("英文键盘长按字母弹出的一排里有什么。大小写总在，下面勾几类就多几类。中文键盘和西班牙、德、法等语言键盘不受影响。",
                style = MaterialTheme.typography.bodySmall)
            // 长按弹不弹列表看英文键盘的「角标输入方式」（英文滑行开着时也弹），这里写明，免得勾了以为没用。
            val english = settings.forSlideKeyboard(SlideKeyboard.OTHER_LETTERS, InputProfiles.current(InputModes.ENGLISH))
            if (!english.letterLongPressMenu && !english.glideTyping) Text(
                "英文键盘现在长按字母不弹这一排。在「更多」里选英文，把「角标输入方式」改成「滑动＋气泡」才会弹出。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        EnglishLongPressGroup.entries.forEachIndexed { index, group ->
            if (index > 0) HorizontalDivider()
            val checked = group in settings.englishLongPress
            Row(Modifier.fillMaxWidth()
                .toggleable(checked, role = Role.Checkbox, onValueChange = { on ->
                    val groups = if (on) settings.englishLongPress + group else settings.englishLongPress - group
                    settings = settings.copy(englishLongPress = groups)
                    settings.save(context)
                    KeysConfigHelper.setEnglishLongPress(groups)
                })
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("english-long-press:${group.name}"),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = null)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(group.title, style = MaterialTheme.typography.titleSmall)
                    Text(group.sample, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (letter in listOf('a', 'q')) Text(
                "长按 ${letter.uppercaseChar()}：" + englishLongPressPreview(letter, settings.englishLongPress).joinToString(" "),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("english-long-press-preview:$letter"))
            Text("勾得多，弹出的一排会收窄。xime.custom.yaml 里给某个键自己写了 long_press 的，那个键照你写的。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    })
}

/** 26 键英文排法下长按 [letter] 弹出的项（内置表 = 大小写 + 西欧字母，再按勾的分类排）。 */
internal fun englishLongPressPreview(letter: Char, groups: Set<EnglishLongPressGroup>): List<String> {
    val builtIn = listOf(letter.toString(), letter.uppercase()) + EnglishLongPressGroup.WESTERN.itemsFor(letter, letter)
    val config = LongPressConfig("bubble", builtIn.map { GestureDef(label = it, value = it) })
    return EnglishLongPress.apply(config, letter.toString(), groups)?.values.orEmpty().map { it.label }
}
