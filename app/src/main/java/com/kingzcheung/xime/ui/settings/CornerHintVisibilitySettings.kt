package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.anyKeySlide
import com.kingzcheung.xime.ui.keyboard.rememberSwipeHintsEnabled

/**
 * 两处入口共用原有显示开关；与输入方式、角标方向独立，保留用户已保存的选择。
 * 「上下滑输入符号」关着时符号角标滑不出来，键上也不画（KeyButton 的 upCornerOff），这两项变灰不能点，
 * 存的值不动，功能打开后照原来的显示（用户 11-16）。
 */
@Composable
internal fun CornerHintVisibilitySettings(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val hints = rememberSwipeHintsEnabled()
    val symbolsOn = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences().anyKeySlide(com.kingzcheung.xime.ui.keyboard.KeySlide.CORNER)
    // 12-07：「上方角标提示」「下方角标提示」两个开关合成一行四选一，一眼看到键上会画哪几个角标；存的仍是两个值。
    val choice = CornerHintChoice.of(hints.up, hints.down)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.settingsSearchAnchor("键上显示的角标").fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val alpha = if (symbolsOn) 1f else 0.38f
            Text("键上显示的角标", style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            Text(if (!symbolsOn) "每种键盘的「输入角标」都关着" else when (choice) {
                CornerHintChoice.BOTH -> "右上角和左下角的小符号都画"
                CornerHintChoice.UP -> "只画右上角的小符号"
                CornerHintChoice.DOWN -> "只画左下角的小符号"
                CornerHintChoice.NONE -> "键上只有主字，干净；滑动照样能输入符号"
            }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
            SettingsSegmented(CornerHintChoice.entries, choice, { it.label }, "corner-hints", enabled = symbolsOn,
                key = { it.name.lowercase() }) {
                SettingsPreferences.setSwipeUpHintsEnabled(context, it.up)
                SettingsPreferences.setSwipeDownHintsEnabled(context, it.down)
            }
        }
        // 11-11 曾在开着 26 键滑行时不画下角标；现在滑行时长按弹出上下两个角标（withGlideCornerMenu），下角标照这个开关显示。
    }
}

/** 「键上显示的角标」的四种：上下都画、只上、只下、都不画。 */
internal enum class CornerHintChoice(val label: String, val up: Boolean, val down: Boolean) {
    BOTH("都显示", true, true),
    UP("只上方", true, false),
    DOWN("只下方", false, true),
    NONE("不显示", false, false);

    companion object {
        fun of(up: Boolean, down: Boolean): CornerHintChoice = entries.first { it.up == up && it.down == down }
    }
}
