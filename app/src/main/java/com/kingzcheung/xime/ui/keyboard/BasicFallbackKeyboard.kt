package com.kingzcheung.xime.ui.keyboard

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 基础键盘的按键：[text] 直接上屏；[keyCode] 发系统按键（删除、回车）；[toggle] 切换大写/符号页。 */
internal data class BasicFallbackKey(val label: String, val text: String? = null, val keyCode: Int? = null,
    val toggle: BasicFallbackToggle? = null, val weight: Float = 1f)

internal enum class BasicFallbackToggle { SHIFT, SYMBOLS, LETTERS }

/**
 * 引擎起不来时用的键盘（[com.kingzcheung.xime.service.EngineStartupRecovery]）。不经过引擎、按键队列和任何插件：
 * 字母、数字、常用符号直接上屏，删除和回车发系统按键。键位是纯数据，单测能逐键核对。
 */
internal object BasicFallbackLayout {
    private fun row(chars: String) = chars.map { BasicFallbackKey(it.toString(), text = it.toString()) }
    private val delete = BasicFallbackKey("⌫", keyCode = KeyEvent.KEYCODE_DEL, weight = 1.5f)
    private val enter = BasicFallbackKey("⏎", keyCode = KeyEvent.KEYCODE_ENTER, weight = 1.5f)
    private val space = BasicFallbackKey("空格", text = " ", weight = 4f)

    fun letters(upper: Boolean): List<List<BasicFallbackKey>> {
        fun r(s: String) = row(if (upper) s.uppercase() else s)
        return listOf(
            r("qwertyuiop"),
            r("asdfghjkl"),
            listOf(BasicFallbackKey(if (upper) "⇧●" else "⇧", toggle = BasicFallbackToggle.SHIFT, weight = 1.5f)) + r("zxcvbnm") + delete,
            listOf(BasicFallbackKey("?123", toggle = BasicFallbackToggle.SYMBOLS, weight = 1.5f),
                BasicFallbackKey("，", text = "，"), space, BasicFallbackKey("。", text = "。"), enter),
        )
    }

    val symbols: List<List<BasicFallbackKey>> = listOf(
        row("1234567890"),
        row("@#%&*-+=()"),
        row("!?:;\"'/,.") + delete,
        listOf(BasicFallbackKey("ABC", toggle = BasicFallbackToggle.LETTERS, weight = 1.5f),
            BasicFallbackKey("、", text = "、"), space, BasicFallbackKey("？", text = "？"), enter),
    )
}

@Composable
internal fun BasicFallbackKeyboard(
    message: String,
    keyTextColor: Color,
    keyboardBgColor: Color,
    onText: (String) -> Unit,
    onKeyCode: (Int) -> Unit,
    onRetry: (() -> Unit)?,
    onSwitchKeyboard: (() -> Unit)?,
) {
    var upper by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    val rows = if (symbols) BasicFallbackLayout.symbols else BasicFallbackLayout.letters(upper)
    Column(Modifier.fillMaxSize().background(keyboardBgColor).padding(4.dp).testTag("basic-fallback-keyboard")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = keyTextColor.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
            if (onRetry != null) TextButton(onClick = onRetry, modifier = Modifier.testTag("basic-fallback-retry")) {
                Text("重试", color = keyTextColor)
            }
            if (onSwitchKeyboard != null) TextButton(onClick = onSwitchKeyboard) { Text("换输入法", color = keyTextColor) }
        }
        rows.forEach { keys ->
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                keys.forEach { key ->
                    BasicFallbackKeyCell(key, keyTextColor) {
                        when {
                            key.toggle == BasicFallbackToggle.SHIFT -> upper = !upper
                            key.toggle == BasicFallbackToggle.SYMBOLS -> symbols = true
                            key.toggle == BasicFallbackToggle.LETTERS -> symbols = false
                            key.text != null -> { onText(key.text); if (upper && !symbols) upper = false }
                            key.keyCode != null -> onKeyCode(key.keyCode)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.BasicFallbackKeyCell(key: BasicFallbackKey, keyTextColor: Color, onClick: () -> Unit) {
    Box(Modifier.weight(key.weight).fillMaxSize().padding(vertical = 3.dp)
        .clip(RoundedCornerShape(6.dp)).background(keyTextColor.copy(alpha = 0.10f))
        .clickable(onClick = onClick).testTag("basic-key-${key.label}"),
        contentAlignment = Alignment.Center) {
        Text(key.label, color = keyTextColor, fontSize = 18.sp, maxLines = 1)
    }
}
