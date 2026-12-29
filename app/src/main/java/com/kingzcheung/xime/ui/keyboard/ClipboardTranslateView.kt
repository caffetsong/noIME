package com.kingzcheung.xime.ui.keyboard

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.model.ModelManager
import com.kingzcheung.xime.plugin.core.lua.OfflineTranslateHostApi
import com.kingzcheung.xime.service.finishedDownloads
import com.kingzcheung.xime.service.modelDownloadSignature
import com.kingzcheung.xime.translate.ClipboardTranslateResult
import com.kingzcheung.xime.translate.ClipboardTranslator
import com.kingzcheung.xime.translate.OfflineTranslation
import com.kingzcheung.xime.translate.TranslateDirectionState
import com.kingzcheung.xime.translate.TranslateEngineChoice
import com.kingzcheung.xime.translate.TranslateEngineUsed
import com.kingzcheung.xime.translate.TranslateLanguage
import com.kingzcheung.xime.tts.AppSpeech
import com.kingzcheung.xime.tts.SpeechRequest
import com.kingzcheung.xime.tts.SpeechSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val TAG_SPEAK_SOURCE = "translate:source"
private const val TAG_SPEAK_RESULT = "translate:result"

/**
 * 剪贴板独立翻译面板（彻底脱离「AI 改写」）。
 *
 * 布局按手机键盘高度优先展示译文：
 * - 顶栏：返回剪贴板 + 语言选择（自 ⇄ 英）+ 在线/离线切换；
 * - 原文条：默认折叠为 1~2 行摘要（可展开、可朗读原文），不挤占译文视野；
 * - 译文区：占满主体并支持滚动，加载/报错/离线下载进度直接就地呈现；
 * - 底栏：固定「朗读」「复制」「上屏」三个高频操作。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipboardTranslateView(
    text: String,
    backgroundColor: Color,
    textColor: Color,
    accentColor: Color,
    cardBgColor: Color,
    onBack: () -> Unit,
    onInsert: (String) -> Unit,
    onCopy: (String) -> Unit,
    onOpenApiSettings: (() -> Unit)? = null,
    bottomPaddingDp: Int = 0,
    modifier: Modifier = Modifier,
    /** 仅测试注入：替换实际翻译后端。 */
    translator: (suspend (String, TranslateLanguage, TranslateLanguage, TranslateEngineChoice) -> ClipboardTranslateResult)? = null,
    /** 仅测试注入：覆盖是否已配置在线接口的判断。 */
    initialOnlineConfigured: Boolean? = null,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val store = remember(appContext) { ClipboardTranslator.configStore(appContext) }
    val nativeLang = remember(context) { ClipboardTranslator.nativeLanguage(context) }

    var direction by remember(text) {
        val (savedSrc, savedDst) = ClipboardTranslator.readSavedLanguages(store)
        mutableStateOf(ClipboardTranslator.resolveInitialDirection(text, savedSrc, savedDst, nativeLang))
    }
    var engineChoice by remember(text) { mutableStateOf(TranslateEngineChoice.AUTO) }
    var requestVersion by remember(text) { mutableIntStateOf(0) }
    var loading by remember(text) { mutableStateOf(true) }
    var result by remember(text) { mutableStateOf<ClipboardTranslateResult?>(null) }
    var sourceExpanded by remember(text) { mutableStateOf(false) }

    val onlineConfigured = remember(store, requestVersion, initialOnlineConfigured) {
        initialOnlineConfigured ?: ClipboardTranslator.isOnlineConfigured(ClipboardTranslator.resolveOnlineProvider(store))
    }

    // 观察统一朗读状态，区分正在读原文还是译文。
    val speaker = remember(appContext) { AppSpeech.get(appContext) }
    var speakingTag by remember(speaker) {
        mutableStateOf(speaker.speaking?.takeIf { it.source == SpeechSource.TRANSLATE }?.tag)
    }
    DisposableEffect(speaker) {
        val main = Handler(Looper.getMainLooper())
        val listener = speaker.listen {
            main.post {
                speakingTag = speaker.speaking?.takeIf { it.source == SpeechSource.TRANSLATE }?.tag
            }
        }
        onDispose { listener.close() }
    }

    // 方向、引擎或手动重试变化时立即重新翻译（旧协程自动取消）。
    LaunchedEffect(text, direction, engineChoice, requestVersion) {
        loading = true
        // 这里抛出去没有人接，键盘会整个退出：出错就在面板上说，能重试。
        val res = try {
            if (translator != null) translator(text, direction.source, direction.target, engineChoice)
            else ClipboardTranslator.translate(appContext, text, direction.source, direction.target, engineChoice)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 异常文字可能带着请求内容或密钥，只记类型。
            com.kingzcheung.xime.util.FileLogger.e("ClipboardTranslate", "translate failed: ${e.javaClass.simpleName}")
            ClipboardTranslateResult.Error("翻译出错了，请重试")
        }
        result = res
        loading = false
    }

    // 离线模型下载中：实时刷新进度，下完自动重新翻译。
    val downloadingState = result as? ClipboardTranslateResult.DownloadingOfflineModel
    LaunchedEffect(downloadingState?.from, downloadingState?.to) {
        val dl = downloadingState ?: return@LaunchedEffect
        val fromCode = dl.from.code ?: return@LaunchedEffect
        val toCode = dl.to.code ?: return@LaunchedEffect
        var previous: Map<String, Int>? = null
        ModelManager.downloadStates
            .map { modelDownloadSignature(it) }
            .distinctUntilChanged()
            .collect { now ->
                val before = previous
                previous = now
                val st = OfflineTranslation.status(appContext, fromCode, toCode)
                when (st.state) {
                    OfflineTranslateHostApi.STATE_READY -> requestVersion++
                    OfflineTranslateHostApi.STATE_DOWNLOADING -> {
                        result = ClipboardTranslateResult.DownloadingOfflineModel(dl.from, dl.to, st.progress, st.sizeMb)
                    }
                    OfflineTranslateHostApi.STATE_MISSING -> {
                        if (before != null && finishedDownloads(before, now).isEmpty()) {
                            result = ClipboardTranslateResult.NeedOfflineModel(
                                dl.from, dl.to, st.sizeMb,
                                "离线翻译需要先下载模型（约 ${st.sizeMb} MB）",
                            )
                        }
                    }
                }
            }
    }

    val successResult = result as? ClipboardTranslateResult.Success
    val translatedText = successResult?.text?.takeIf { it.isNotBlank() }
    val activeEngine: TranslateEngineUsed = when {
        successResult != null -> successResult.engine
        engineChoice == TranslateEngineChoice.OFFLINE -> TranslateEngineUsed.OFFLINE
        engineChoice == TranslateEngineChoice.ONLINE -> TranslateEngineUsed.ONLINE
        onlineConfigured -> TranslateEngineUsed.ONLINE
        else -> TranslateEngineUsed.OFFLINE
    }
    val speakingSource = speakingTag == TAG_SPEAK_SOURCE
    val speakingResult = speakingTag == TAG_SPEAK_RESULT
    val onAccentColor = remember(accentColor) {
        if (accentColor.luminance() > 0.45f) Color(0xFF101318) else Color.White
    }
    val cardActionColors = ButtonDefaults.filledTonalButtonColors(
        containerColor = backgroundColor.copy(alpha = 0.85f),
        contentColor = textColor,
    )
    val cardPrimaryActionColors = ButtonDefaults.filledTonalButtonColors(
        containerColor = accentColor.copy(alpha = 0.2f),
        contentColor = accentColor,
    )

    fun updateDirection(next: TranslateDirectionState) {
        if (next == direction) return
        direction = next
        ClipboardTranslator.saveLanguages(store, next.source, next.target)
    }

    fun startOfflineDownload(from: TranslateLanguage, to: TranslateLanguage) {
        val fromCode = from.code ?: return
        val toCode = to.code ?: return
        val err = OfflineTranslation.download(appContext, fromCode, toCode)
        if (err != null) {
            Toast.makeText(appContext, err, Toast.LENGTH_SHORT).show()
            return
        }
        val st = OfflineTranslation.status(appContext, fromCode, toCode)
        if (st.state == OfflineTranslateHostApi.STATE_READY) {
            engineChoice = TranslateEngineChoice.OFFLINE
            requestVersion++
        } else {
            engineChoice = TranslateEngineChoice.OFFLINE
            result = ClipboardTranslateResult.DownloadingOfflineModel(from, to, st.progress, st.sizeMb)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .keyboardPanelBackground(backgroundColor)
            .then(
                if (LocalKeyboardInputPreferences.current.frostedGlass.enabled)
                    Modifier.background(backgroundColor.copy(alpha = 1f))
                else Modifier
            )
            .padding(bottom = bottomPaddingDp.dp)
            .testTag("clipboard-translate-panel"),
    ) {
        // 顶栏：返回 + 自 ⇄ 英 语言切换 + 在线/离线引擎切换（支持上拉展开）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clipboardPanelExpandGesture()
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "返回",
                    tint = accentColor,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            TranslateLanguageSwitcher(
                direction = direction,
                textColor = textColor,
                pillColor = cardBgColor,
                onSelectSource = { updateDirection(ClipboardTranslator.selectSource(direction, it)) },
                onSelectTarget = { updateDirection(ClipboardTranslator.selectTarget(direction, it)) },
                onSwap = { updateDirection(ClipboardTranslator.swapDirection(direction, text)) },
            )
            Spacer(Modifier.weight(1f))
            // 在线 / 离线切换胶囊：已配置在线接口时一键切换；未配置时点击直达接口设置
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(
                        if (activeEngine == TranslateEngineUsed.ONLINE) accentColor.copy(alpha = 0.16f)
                        else cardBgColor
                    )
                    .clickable {
                        if (onlineConfigured) {
                            engineChoice = if (activeEngine == TranslateEngineUsed.ONLINE) {
                                TranslateEngineChoice.OFFLINE
                            } else {
                                TranslateEngineChoice.ONLINE
                            }
                        } else if (onOpenApiSettings != null) {
                            onOpenApiSettings()
                        } else {
                            Toast.makeText(appContext, "可在「扩展 › 翻译」里配置在线接口", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(horizontal = 12.dp)
                    .testTag("clipboard-translate-engine"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = activeEngine.label,
                    color = if (activeEngine == TranslateEngineUsed.ONLINE) accentColor else textColor.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        // 原文折叠条：默认最多 2 行摘要，不把译文挤出屏幕；带独立朗读原文图标
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(cardBgColor.copy(alpha = 0.55f))
                .clickable { sourceExpanded = !sourceExpanded }
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                .testTag("clipboard-translate-source-card"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = text.trim(),
                    color = textColor.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = if (sourceExpanded) 6 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (text.length > 36 || '\n' in text) {
                Icon(
                    imageVector = if (sourceExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (sourceExpanded) "收起原文" else "展开原文",
                    tint = textColor.copy(alpha = 0.45f),
                    modifier = Modifier.size(18.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        if (speakingSource) {
                            speaker.stop(SpeechSource.TRANSLATE)
                        } else {
                            val lang = direction.source.code
                            AppSpeech.speakForUser(
                                appContext,
                                SpeechRequest(text, SpeechSource.TRANSLATE, language = lang, tag = TAG_SPEAK_SOURCE),
                            )
                        }
                    }
                    .semantics { contentDescription = if (speakingSource) "停止朗读原文" else "朗读原文" }
                    .testTag("clipboard-translate-speak-source"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (speakingSource) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = if (speakingSource) accentColor else textColor.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // 主体译文区：占据剩余全部空间，支持滚动
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(cardBgColor)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            when {
                loading -> {
                    Row(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .testTag("clipboard-translate-loading"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = accentColor,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (activeEngine == TranslateEngineUsed.ONLINE) "正在在线翻译…" else "正在离线翻译…",
                            color = textColor.copy(alpha = 0.7f),
                            fontSize = 14.sp,
                        )
                    }
                }
                successResult != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        successResult.fallbackNote?.let { note ->
                            Text(
                                text = note,
                                color = accentColor.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .padding(bottom = 4.dp)
                                    .testTag("clipboard-translate-fallback-note"),
                            )
                        }
                        Text(
                            text = successResult.text,
                            color = textColor,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.testTag("clipboard-translate-result"),
                        )
                    }
                }
                result is ClipboardTranslateResult.NeedOfflineModel -> {
                    val need = result as ClipboardTranslateResult.NeedOfflineModel
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = need.message,
                            color = textColor.copy(alpha = 0.85f),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.testTag("clipboard-translate-need-model"),
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { startOfflineDownload(need.from, need.to) },
                                colors = cardPrimaryActionColors,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .heightIn(min = 36.dp)
                                    .testTag("clipboard-translate-download"),
                            ) {
                                Text("下载离线模型", fontSize = 13.sp)
                            }
                            if (onOpenApiSettings != null) {
                                FilledTonalButton(
                                    onClick = onOpenApiSettings,
                                    colors = cardActionColors,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 36.dp)
                                        .testTag("clipboard-translate-settings"),
                                ) {
                                    Text("配置在线接口", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
                result is ClipboardTranslateResult.DownloadingOfflineModel -> {
                    val dl = result as ClipboardTranslateResult.DownloadingOfflineModel
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("clipboard-translate-download-progress"),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = "正在下载离线翻译模型 ${dl.progress}%（下完自动翻译）",
                            color = textColor.copy(alpha = 0.8f),
                            fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { (dl.progress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = accentColor,
                            trackColor = textColor.copy(alpha = 0.12f),
                        )
                    }
                }
                result is ClipboardTranslateResult.Error -> {
                    val err = result as ClipboardTranslateResult.Error
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = err.message,
                            color = textColor.copy(alpha = 0.85f),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.testTag("clipboard-translate-error"),
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { requestVersion++ },
                                colors = cardActionColors,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .heightIn(min = 36.dp)
                                    .testTag("clipboard-translate-retry"),
                            ) {
                                Text("重试", fontSize = 13.sp)
                            }
                            if (err.canSwitchOffline) {
                                FilledTonalButton(
                                    onClick = { engineChoice = TranslateEngineChoice.OFFLINE },
                                    colors = cardPrimaryActionColors,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 36.dp)
                                        .testTag("clipboard-translate-use-offline"),
                                ) {
                                    Text("改用离线", fontSize = 13.sp)
                                }
                            } else if (err.canDownloadOffline && err.offlineFrom != null && err.offlineTo != null) {
                                FilledTonalButton(
                                    onClick = { startOfflineDownload(err.offlineFrom, err.offlineTo) },
                                    colors = cardPrimaryActionColors,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 36.dp)
                                        .testTag("clipboard-translate-download"),
                                ) {
                                    Text("下载离线模型", fontSize = 13.sp)
                                }
                            }
                            if (err.canOpenSettings && onOpenApiSettings != null) {
                                FilledTonalButton(
                                    onClick = onOpenApiSettings,
                                    colors = cardActionColors,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 36.dp)
                                        .testTag("clipboard-translate-settings"),
                                ) {
                                    Text("接口设置", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 固定底部操作栏：朗读译文 · 复制 · 上屏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val hasOutput = translatedText != null
            FilledTonalButton(
                onClick = {
                    if (speakingResult) {
                        speaker.stop(SpeechSource.TRANSLATE)
                    } else if (translatedText != null) {
                        AppSpeech.speakForUser(
                            appContext,
                            SpeechRequest(
                                text = translatedText,
                                source = SpeechSource.TRANSLATE,
                                language = successResult?.targetLanguage?.code,
                                tag = TAG_SPEAK_RESULT,
                            ),
                        )
                    }
                },
                enabled = hasOutput || speakingResult,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (speakingResult) accentColor.copy(alpha = 0.18f) else cardBgColor,
                    contentColor = if (speakingResult) accentColor else textColor,
                    disabledContainerColor = cardBgColor.copy(alpha = 0.45f),
                    disabledContentColor = textColor.copy(alpha = 0.35f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .testTag("clipboard-translate-speak-result"),
            ) {
                Icon(
                    imageVector = if (speakingResult) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(if (speakingResult) "停止" else "朗读", fontSize = 13.sp, maxLines = 1)
            }

            FilledTonalButton(
                onClick = { translatedText?.let(onCopy) },
                enabled = hasOutput,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = cardBgColor,
                    contentColor = textColor,
                    disabledContainerColor = cardBgColor.copy(alpha = 0.45f),
                    disabledContentColor = textColor.copy(alpha = 0.35f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .testTag("clipboard-translate-copy"),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("复制", fontSize = 13.sp, maxLines = 1)
            }

            Button(
                onClick = { translatedText?.let(onInsert) },
                enabled = hasOutput,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = onAccentColor,
                    disabledContainerColor = cardBgColor.copy(alpha = 0.45f),
                    disabledContentColor = textColor.copy(alpha = 0.35f),
                ),
                modifier = Modifier
                    .weight(1.2f)
                    .height(38.dp)
                    .testTag("clipboard-translate-insert"),
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("上屏", fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TranslateLanguageSwitcher(
    direction: TranslateDirectionState,
    textColor: Color,
    pillColor: Color,
    onSelectSource: (TranslateLanguage) -> Unit,
    onSelectTarget: (TranslateLanguage) -> Unit,
    onSwap: () -> Unit,
) {
    var open by remember { mutableStateOf<String?>(null) }
    val taps = remember { LiveBarLangTaps() }
    val labels = remember {
        TranslateLanguage.entries.associate { it.displayName to it.shortLabel }
    }
    val sourceOptions = remember { TranslateLanguage.SOURCE_OPTIONS.map { it.displayName } }
    val targetOptions = remember { TranslateLanguage.TARGET_OPTIONS.map { it.displayName } }

    Row(verticalAlignment = Alignment.CenterVertically) {
        LangPill(
            key = "source",
            label = "原文",
            short = direction.source.shortLabel,
            selected = direction.source.displayName,
            options = sourceOptions,
            labels = labels,
            open = open == "source",
            taps = taps,
            textColor = textColor,
            pillColor = pillColor,
            tag = "clipboard-translate-source",
            onToggle = { open = liveBarLangTap(open, "source", taps.dismissedKey, taps.dismissedAt, taps.downAt["source"]) },
            onChoose = { name ->
                open = null
                TranslateLanguage.byDisplayName(name)?.let(onSelectSource)
            },
            onDismiss = {
                taps.dismissedKey = "source"
                taps.dismissedAt = SystemClock.uptimeMillis()
                open = null
            },
        )
        Box(
            modifier = Modifier
                .size(28.dp, 34.dp)
                .testTag("clipboard-translate-swap")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onSwap,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text("⇄", color = textColor.copy(alpha = 0.7f), fontSize = 15.sp, maxLines = 1)
        }
        LangPill(
            key = "target",
            label = "翻译成",
            short = direction.target.shortLabel,
            selected = direction.target.displayName,
            options = targetOptions,
            labels = labels,
            open = open == "target",
            taps = taps,
            textColor = textColor,
            pillColor = pillColor,
            tag = "clipboard-translate-target",
            onToggle = { open = liveBarLangTap(open, "target", taps.dismissedKey, taps.dismissedAt, taps.downAt["target"]) },
            onChoose = { name ->
                open = null
                TranslateLanguage.byDisplayName(name)?.let(onSelectTarget)
            },
            onDismiss = {
                taps.dismissedKey = "target"
                taps.dismissedAt = SystemClock.uptimeMillis()
                open = null
            },
        )
    }
}

@Composable
private fun LangPill(
    key: String,
    label: String,
    short: String,
    selected: String,
    options: List<String>,
    labels: Map<String, String>,
    open: Boolean,
    taps: LiveBarLangTaps,
    textColor: Color,
    pillColor: Color,
    tag: String,
    onToggle: () -> Unit,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(34.dp)
            .widthIn(min = 34.dp, max = 72.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(pillColor)
            .testTag(tag)
            .pointerInput(key) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    taps.downAt[key] = down.uptimeMillis
                }
            }
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = short,
            color = textColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        if (open) {
            OptionMenuPopup(
                title = label,
                options = options,
                selected = selected,
                labels = labels,
                onChoose = onChoose,
                onDismiss = onDismiss,
            )
        }
    }
}
