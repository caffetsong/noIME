package com.kingzcheung.xime.ui.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.i18n.Text

/*
 * 「自定义按键」（原「按键符号」）的入口和搬进去的设置（12-04 用户：自定义按键要直观，相关设置都放到一起，
 * 不同页面里的按键图示要统一）。角标怎么输入、键上画不画角标、角标不透明度原来分在「按键与手势」「主题与外观 › 角标与气泡」
 * 和「按键符号」三处（上下角标提示开关出现了三次），12-04 都放进「自定义按键」页，原来的地方只留一行指路。
 * 12-14 用户：只想换触发方式、不改键的人找不到 → 「按键与手势 › 角标与长按」「主题与外观 › 角标与气泡」放回原样的设置，
 * 「自定义按键」里照留。几处调的是同一个组件（InputExperienceSettings / CornerHintVisibilitySettings / CornerHintOpacitySetting），
 * 读写同一份 KeyboardInputPreferences，一处改了别处跟着变；不许另存一份。
 */

/** 页面名：键盘布局里的入口、各处指路和设置搜索都用它。 */
internal const val KEY_EDITOR_TITLE = "自定义按键"
internal const val SEARCH_TARGET_KEY_EDITOR_PREFIX = "activity:key_editor:"

internal fun isKeyEditorTarget(target: String): Boolean =
    target == SEARCH_TARGET_KEY_EDITOR || target.startsWith(SEARCH_TARGET_KEY_EDITOR_PREFIX)

/** 打开「自定义按键」页（在布局编辑那个 Activity 里），[symbolTarget] 不为空时直达对应页签（如九键 `"t9"`）。 */
internal fun openKeyEditor(context: Context, symbolTarget: String? = null) {
    context.startActivity(Intent(context, com.kingzcheung.xime.CustomLayoutActivity::class.java)
        .putExtra("edit_symbols", true)
        .apply { if (symbolTarget != null) putExtra("symbol_target", symbolTarget) })
}

internal fun openKeyEditorTarget(context: Context, target: String) {
    val tab = target.removePrefix(SEARCH_TARGET_KEY_EDITOR_PREFIX)
        .takeIf { target.startsWith(SEARCH_TARGET_KEY_EDITOR_PREFIX) && it.isNotEmpty() }
    openKeyEditor(context, tab)
}

/** 原来放这些设置的地方只留这一行：标题 + 一句「在哪」，点了打开「自定义按键」（可指定直达页签）。 */
@Composable
internal fun KeyEditorJumpRow(
    title: String,
    detail: String,
    tag: String,
    modifier: Modifier = Modifier,
    symbolTarget: String? = null,
) {
    val context = LocalContext.current
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { openKeyEditor(context, symbolTarget) }.testTag(tag)
        .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 角标大小（75%–150%，5% 一档，默认 100%）：独立调节键上标点与数字角标字号，不影响主字符大小。 */
@Composable
internal fun CornerHintScaleSetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val keyPrefs = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences()
    var cornerScale by remember(keyPrefs.cornerHintScale) { mutableStateOf(keyPrefs.cornerHintScale) }
    Column(modifier.settingsSearchAnchor("角标大小").fillMaxWidth()) {
        Text("角标大小：${kotlin.math.round(cornerScale * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
        Slider(value = cornerScale,
            onValueChange = { cornerScale = com.kingzcheung.xime.ui.keyboard.normalizeCornerHintScale(it) },
            onValueChangeFinished = {
                com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.read(context)
                    .withCornerHintScale(cornerScale).save(context)
            },
            valueRange = 0.75f..1.5f, steps = 14, modifier = Modifier.testTag("corner-hint-scale"))
    }
}

/** 角标不透明度（GitHub #7 #60）：乘在原来的淡化上，100% 就是原样；开了玻璃也起作用。原在「主题与外观 › 角标与气泡」。 */
@Composable
internal fun CornerHintOpacitySetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val keyPrefs = com.kingzcheung.xime.ui.keyboard.rememberKeyboardInputPreferences()
    var cornerOpacity by remember(keyPrefs.cornerHintOpacity) { mutableStateOf(keyPrefs.cornerHintOpacity) }
    Column(modifier.settingsSearchAnchor("角标不透明度").fillMaxWidth()) {
        Text("角标不透明度：${kotlin.math.round(cornerOpacity * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
        Slider(value = cornerOpacity,
            onValueChange = { cornerOpacity = com.kingzcheung.xime.ui.keyboard.normalizeCornerHintOpacity(it) },
            onValueChangeFinished = {
                com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.read(context)
                    .copy(cornerHintOpacity = cornerOpacity).save(context)
            },
            valueRange = 0.1f..1f, steps = 17, modifier = Modifier.testTag("corner-hint-opacity"))
    }
}
