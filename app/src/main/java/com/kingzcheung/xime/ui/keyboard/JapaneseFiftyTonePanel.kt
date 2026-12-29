package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 五十音直出表数据（MOJi 辞書同款：清音 + 浊音 + 半浊音 + 小假名/长音，单格同时显示平/片假名，点按直接上屏）。
 */
internal data class FiftyToneRow(
    val consonant: String,
    /** 固定 5 列（a / i / u / e / o），空位为 null，非空为 Pair(平假名, 片假名)。 */
    val cells: List<Pair<String, String>?>,
)

internal val japaneseFiftyToneRows: List<FiftyToneRow> = listOf(
    FiftyToneRow("-", listOf("あ" to "ア", "い" to "イ", "う" to "ウ", "え" to "エ", "お" to "オ")),
    FiftyToneRow("k", listOf("か" to "カ", "き" to "キ", "く" to "ク", "け" to "ケ", "こ" to "コ")),
    FiftyToneRow("s", listOf("さ" to "サ", "し" to "シ", "す" to "ス", "せ" to "セ", "そ" to "ソ")),
    FiftyToneRow("t", listOf("た" to "タ", "ち" to "チ", "つ" to "ツ", "て" to "テ", "と" to "ト")),
    FiftyToneRow("n", listOf("な" to "ナ", "に" to "ニ", "ぬ" to "ヌ", "ね" to "ネ", "の" to "ノ")),
    FiftyToneRow("h", listOf("は" to "ハ", "ひ" to "ヒ", "ふ" to "フ", "へ" to "ヘ", "ほ" to "ホ")),
    FiftyToneRow("m", listOf("ま" to "マ", "み" to "ミ", "む" to "ム", "め" to "メ", "も" to "モ")),
    FiftyToneRow("y", listOf("や" to "ヤ", null, "ゆ" to "ユ", null, "よ" to "ヨ")),
    FiftyToneRow("r", listOf("ら" to "ラ", "り" to "リ", "る" to "ル", "れ" to "レ", "ろ" to "ロ")),
    FiftyToneRow("w", listOf("わ" to "ワ", "を" to "ヲ", "ん" to "ン", "ー" to "ー", "っ" to "ッ")),
    FiftyToneRow("g", listOf("が" to "ガ", "ぎ" to "ギ", "ぐ" to "グ", "げ" to "ゲ", "ご" to "ゴ")),
    FiftyToneRow("z", listOf("ざ" to "ザ", "じ" to "ジ", "ず" to "ズ", "ぜ" to "ゼ", "ぞ" to "ゾ")),
    FiftyToneRow("d", listOf("だ" to "ダ", "ぢ" to "ヂ", "づ" to "ヅ", "で" to "デ", "ど" to "ド")),
    FiftyToneRow("b", listOf("ば" to "バ", "び" to "ビ", "ぶ" to "ブ", "べ" to "ベ", "ぼ" to "ボ")),
    FiftyToneRow("p", listOf("ぱ" to "パ", "ぴ" to "ピ", "ぷ" to "プ", "ぺ" to "ペ", "ぽ" to "ポ")),
    FiftyToneRow("小", listOf("ぁ" to "ァ", "ぃ" to "ィ", "ぅ" to "ゥ", "ぇ" to "ェ", "ぉ" to "ォ")),
    FiftyToneRow("拗", listOf("ゃ" to "ャ", "ゅ" to "ュ", "ょ" to "ョ", "ゎ" to "ヮ", "ゔ" to "ヴ")),
)

/** 五十音直出面板：可滚动 5 列假名格 + 顶部 a/i/u/e/o 栏 + 平/片假名一键切换。点按任意假名直接上屏。 */
@Composable
internal fun JapaneseFiftyTonePanel(
    katakana: Boolean,
    onToggleKatakana: () -> Unit,
    onSwitchToHandwriting: () -> Unit,
    onCommitKana: (String) -> Unit,
    keyBackgroundColor: Color,
    keyTextColor: Color,
    specialKeyBackgroundColor: Color,
    specialKeyTextColor: Color,
    modifier: Modifier = Modifier,
) {
    val corner = LocalKeyCornerRadius.current
    Column(modifier.fillMaxSize().testTag("japanese-fifty-tone-panel")) {
        // 顶部栏：手写 / 五十音 切换 + あ/ア 切换（与 MOJi 辞書五十音页同构）
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onSwitchToHandwriting,
                shape = RoundedCornerShape(50),
                color = specialKeyBackgroundColor.copy(alpha = 0.85f),
                contentColor = specialKeyTextColor,
                modifier = Modifier.testTag("fifty-tone-tab-handwriting"),
            ) {
                Text("手写", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
            }
            Spacer(Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("fifty-tone-tab-active"),
            ) {
                Text("五十音", fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
            }
            Spacer(Modifier.weight(1f))
            Surface(
                onClick = onToggleKatakana,
                shape = RoundedCornerShape(50),
                color = specialKeyBackgroundColor.copy(alpha = 0.95f),
                contentColor = specialKeyTextColor,
                modifier = Modifier.testTag("fifty-tone-kana-script-toggle")
                    .semantics { contentDescription = if (katakana) "切换为平假名" else "切换为片假名" },
            ) {
                Text(
                    text = if (katakana) "ア/あ" else "あ/ア",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        // a i u e o 元音列标
        Row(
            Modifier.fillMaxWidth().padding(start = 26.dp, end = 4.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (v in listOf("a", "i", "u", "e", "o")) {
                Text(
                    text = v,
                    color = keyTextColor.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("fifty-tone-grid"),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(japaneseFiftyToneRows, key = { it.consonant }) { row ->
                Row(
                    Modifier.fillMaxWidth().height(42.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = row.consonant,
                        color = keyTextColor.copy(alpha = 0.55f),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(20.dp),
                    )
                    row.cells.forEach { cell ->
                        if (cell == null) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            val primary = if (katakana) cell.second else cell.first
                            val secondary = if (katakana) cell.first else cell.second
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(corner))
                                    .background(keyBackgroundColor)
                                    .clickable(role = Role.Button) { onCommitKana(primary) }
                                    .testTag("fifty-tone-key:$primary")
                                    .semantics { contentDescription = primary },
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    if (secondary != primary) {
                                        Text(
                                            text = secondary,
                                            color = keyTextColor.copy(alpha = 0.45f),
                                            fontSize = 9.sp,
                                            lineHeight = 10.sp,
                                        )
                                    }
                                    Text(
                                        text = primary,
                                        color = keyTextColor,
                                        fontSize = 16.sp,
                                        lineHeight = 18.sp,
                                        fontFamily = AppFonts.keyFontFamily,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
