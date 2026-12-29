package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kingzcheung.xime.model.SentenceModelGuarantee
import com.kingzcheung.xime.service.CandidateState
import kotlinx.coroutines.delay

/** 打开键盘后提示显示多久。 */
private const val NOTICE_MS = 5_000L

/**
 * 轻量版整句模型还没装好时，键盘顶上一行提示（12-14 他：轻量版必定装上整句模型，没下完之前键盘上要明显看得到）。
 * 写着在下、多大、是不是走移动数据；点一下打开 设置 → 模型管理 看进度。
 *
 * 每次打开键盘显示 [NOTICE_MS] 毫秒就收起：它盖在工具栏上，一直挂着时下载多久工具栏就多久点不到。
 * 这一行有候选、联想或剪贴板内容时不显示；和语音提示、「已忘记…撤销」同一个位置、同一个样子，那两条在时让给它们。
 * 所有布局（九键、14 键、26 键、双拼、手写、英文）都显示：几种布局读同一个整句模型。
 * 每次打开键盘顺便叫一次 [SentenceModelGuarantee.wakeUp]：在等重试的马上再试（两次至少隔 30 秒）。
 */
@Composable
internal fun BoxScope.KeyboardSentenceModelNoticeLayer(
    candidateState: State<CandidateState>,
    inputSessionId: Long,
    allowed: Boolean,
    keyTextColor: Color,
    keyboardBgColor: Color,
    keyboardContext: android.content.Context,
) {
    var fresh by remember { mutableStateOf(false) }
    LaunchedEffect(inputSessionId) {
        SentenceModelGuarantee.wakeUp(keyboardContext)
        fresh = true
        delay(NOTICE_MS)
        fresh = false
    }
    val status by SentenceModelGuarantee.status.collectAsState()
    val notice = SentenceModelGuarantee.noticeText(status) ?: return
    val rowInUse = candidateState.value.let { it.isComposing || it.inputText.isNotEmpty() ||
        it.candidates.isNotEmpty() || it.associationCandidates.isNotEmpty() }
    if (!allowed || !fresh || rowInUse) return
    Box(Modifier.matchParentSize().then(Modifier.zIndex(21f)), contentAlignment = Alignment.TopCenter) {
        Text(notice, color = keyTextColor, fontSize = 13.sp, maxLines = 2,
            modifier = Modifier.padding(8.dp).background(keyboardBgColor.copy(alpha = 0.95f), RoundedCornerShape(8.dp))
                .clickable {
                    keyboardContext.startActivity(com.kingzcheung.xime.service.settingsActivityIntent(keyboardContext,
                        com.kingzcheung.xime.ui.settings.SettingsRoutes.ModelLocal))
                }
                .padding(horizontal = 12.dp, vertical = 6.dp).testTag("sentence-model-notice"))
    }
}
