package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.GraphicEq
import androidx.compose.material.icons.twotone.Tune
import androidx.compose.material.icons.twotone.RecordVoiceOver
import androidx.compose.material.icons.twotone.Computer
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.twotone.VolumeOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import com.kingzcheung.xime.speech.VoiceOtherAudio
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import com.kingzcheung.xime.ui.i18n.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.plugin.ExtensionManager
import com.kingzcheung.xime.plugin.core.api.PluginIcon
import com.kingzcheung.xime.plugin.core.model.PluginCategory
import com.kingzcheung.xime.plugin.core.api.AsrPlugin
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.speech.AsrBackendFactory
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 「屏蔽外放音」一行：右边写当前选的，点开单选框（样式同首页「界面语言」）。 */
@Composable
private fun VoiceOtherAudioItem() {
    val context = LocalContext.current
    var current by remember { mutableStateOf(SettingsPreferences.getSttOtherAudio(context)) }
    var picking by remember { mutableStateOf(false) }
    SettingsItem(icon = Icons.AutoMirrored.TwoTone.VolumeOff, title = "屏蔽外放音",
        subtitle = "说话时压低或暂停正在放的音乐、视频", status = current.label, onClick = { picking = true })
    if (picking) AlertDialog(
        onDismissRequest = { picking = false },
        title = { Text("屏蔽外放音") },
        text = {
            Column {
                VoiceOtherAudio.entries.forEach { mode ->
                    val choose = {
                        picking = false
                        if (mode != current) { current = mode; SettingsPreferences.setSttOtherAudio(context, mode) }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = choose)
                        .testTag("voice-other-audio:${mode.id}"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = mode == current, onClick = choose)
                        Spacer(Modifier.width(8.dp))
                        Text(mode.label, style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (mode == current) FontWeight.Medium else FontWeight.Normal)
                    }
                }
                // 用户 11-12 转来：抖音暂停后不会接着放。接着放要播放的应用自己做，输入法替不了。
                Text("暂停播放：有的应用说完后不会接着放，这时选「压低音量」。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = { picking = false }) { Text("关闭") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeechToTextSettingsContent(
    onBack: () -> Unit,
    onNavigateToPluginSettings: (String) -> Unit = {},
    onNavigateToSetupGuide: () -> Unit = {},
) {
    val context = LocalContext.current


    var saveTuningAudio by remember {
        mutableStateOf(SettingsPreferences.isSttDebugRecord(context))
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("语音转文本", style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .settingsVerticalScroll()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            // 语音总开关放在页内最上面（以前挂在首页那一行上，进来反而找不到）。
            var sttEnabled by remember { mutableStateOf(SettingsPreferences.isSttEnabled(context)) }
            SettingsSection(title = "语音输入") {
                SettingsToggleItem(icon = Icons.TwoTone.GraphicEq, title = "语音转文本",
                    subtitle = if (sttEnabled) "点工具栏麦克风说话，转成文字"
                        else "关着时不显示麦克风，也不下载语音模型",
                    subtitleJumps = listOf("按键与手势 › 长按空格"),
                    checked = sttEnabled, onCheckedChange = { sttEnabled = it; SettingsPreferences.setSttEnabled(context, it) })
                // 连续语音：别人提的需求，默认关（VoicePillResume）。只在语音打开时生效，关着语音就不显示。
                // 原名「开车连续语音」：开车只是用户举的例子（11-12），改叫连续语音、换掉汽车图标；设置键名不变。
                if (sttEnabled) {
                    // 屏蔽外放音：用户 11-04 要的，选项照他的截图，默认不屏蔽（VoiceAudioFocus）。
                    VoiceOtherAudioItem()
                    var pillResume by remember { mutableStateOf(SettingsPreferences.isSttPillResume(context)) }
                    SettingsToggleItem(icon = Icons.TwoTone.RecordVoiceOver, title = "连续语音",
                        subtitle = "发完消息后在同一个输入框里接着听",
                        checked = pillResume, onCheckedChange = { pillResume = it; SettingsPreferences.setSttPillResume(context, it) })
                    // #309：骑车等手不方便时戴蓝牙耳机说话。默认关，用手机麦克风。
                    var bluetoothMic by remember { mutableStateOf(SettingsPreferences.isSttBluetoothMic(context)) }
                    SettingsToggleItem(icon = Icons.TwoTone.RecordVoiceOver, title = "用蓝牙耳机的麦克风",
                        subtitle = "连着蓝牙耳机时用耳机收音；说话时耳机里的音乐会暂时变成通话音质",
                        checked = bluetoothMic, onCheckedChange = { bluetoothMic = it; SettingsPreferences.setSttBluetoothMic(context, it) })
                }
            }

            // 模型名（Paraformer、SenseVoice…）多数人看不懂：先给一个按手机和用法自动选好的入口。
            SettingsSection(title = "不知道怎么选") {
                SettingsItem(icon = Icons.TwoTone.Tune, title = "按设备推荐配置",
                    subtitle = "回答几个问题，选好语音模型",
                    onClick = onNavigateToSetupGuide, showArrow = true)
            }

            SettingsSection(title = "语音标点") { SpeechPunctuationSettings() }

            SettingsSection(title = "数字") { SpeechNumberSettings() }

            SettingsSection(title = "纠错") { SpeechCorrectionSettings() }

            val scope = rememberCoroutineScope()

            if (OfflineAsrSettings.isSupported()) {
                // 不再有「使用本地模型」开关：一律先用本地模型；在线接口测试通过后才可选「优先使用在线接口」。
                run {
                    // 「本地识别」一组公开版里只剩一句「常驻、释放在性能与省电里设置」的提示，什么也改不了，排版还上松下紧
                    // （用户 11-12「不明所以」）：去掉。常驻与释放照旧只在「性能与省电」设置，那页搜「语音」能找到。
                    // 调优录音是开发者工具：只在自用测试包和调试包里显示，这组也只在那时出现。
                    if (com.kingzcheung.xime.BuildConfig.DEV_TOOLS || com.kingzcheung.xime.BuildConfig.DEBUG) SettingsSection(title = "本地识别") {
                        Column(Modifier.settingsSearchAnchor("保存语音调优录音").fillMaxWidth().padding(16.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "保存语音调优录音",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = saveTuningAudio,
                                    onCheckedChange = {
                                        saveTuningAudio = it
                                        SettingsPreferences.setSttDebugRecord(context, it)
                                    },
                                )
                            }
                            Text(
                                text = "录音只存在本机，用来改进断句和模型；最多留 300 段或 500 MB，不会上传。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 本地模型下载与管理
                    OfflineAsrSettings.ModelSection()
                }
            }

            var useLocalSpeech by remember { mutableStateOf(SettingsPreferences.isSttUseLocal(context)) }
            if (com.kingzcheung.xime.speech.VoiceTextCorrectionApi.isSupported()) {
                OnlineTextCorrectionSection(useLocal = useLocalSpeech)
                OnlineSpeechApiSection(onUseLocalChanged = { useLocalSpeech = it })
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

private fun formatCorrectionTimeout(ms: Int): String = when (ms) {
    1000 -> "1 秒"
    else -> "$ms 毫秒"
}

/**
 * 混合语音「本地识别 + 在线文本校正」（#919）：
 * 与 [OnlineSpeechApiSection] 的音频识别地址、密钥、模型完全独立，不上传任何原始录音；
 * 密钥单独保存在 `voice_text_correction`，不进备份，离线版不显示。
 */
@Composable
internal fun OnlineTextCorrectionSection(
    useLocal: Boolean = SettingsPreferences.isSttUseLocal(LocalContext.current),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = com.kingzcheung.xime.speech.VoiceTextCorrectionApi
    val saved = remember { api.config(context) }
    var baseUrl by remember { mutableStateOf(saved.baseUrl) }
    var apiKey by remember { mutableStateOf(saved.apiKey) }
    var model by remember { mutableStateOf(saved.model) }
    var enabled by remember { mutableStateOf(SettingsPreferences.isSttOnlineCorrection(context)) }
    var timeoutMs by remember { mutableStateOf(SettingsPreferences.getSttOnlineCorrectionTimeoutMs(context)) }
    var expanded by remember {
        mutableStateOf(api.presets.none { it.url == saved.baseUrl && it.model == saved.model })
    }
    var menu by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(api.presets.none { it.url == saved.baseUrl }) }
    var status by remember { mutableStateOf(api.status(context)) }
    var testing by remember { mutableStateOf(false) }
    var configured by remember { mutableStateOf(api.isConfigured(context)) }
    var providerLabel by remember { mutableStateOf(api.providerLabel(context)) }

    fun save() {
        api.save(context, com.kingzcheung.xime.speech.VoiceTextCorrectionApi.Config(baseUrl, apiKey, model))
        status = api.status(context)
        configured = api.isConfigured(context)
        providerLabel = api.providerLabel(context)
        if (!configured && enabled) {
            enabled = false
            SettingsPreferences.setSttOnlineCorrection(context, false)
        }
    }

    val lockReason = when {
        !useLocal -> "已被『优先使用在线语音』锁定：仅在本地识别启用时生效"
        !configured -> "请先在下方填写 API 密钥"
        else -> null
    }

    SettingsSection(title = "在线文本校正") {
        SettingsToggleItem(
            icon = Icons.TwoTone.Tune,
            title = "本地识别后在线校正",
            subtitle = "本地边说边出字，松手后将识别文字发给在线模型校正同音字（服务商：$providerLabel）；不上传录音，无痕模式、密码框及超时自动用本地结果",
            checked = enabled && useLocal && configured,
            lockMessage = lockReason,
            onCheckedChange = { next ->
                if (configured && useLocal) {
                    enabled = next
                    SettingsPreferences.setSttOnlineCorrection(context, next)
                }
            },
        )
        SettingsChoiceRow(
            title = "校正等待上限",
            detail = "超过 ${formatCorrectionTimeout(timeoutMs)} 仍未返回时立即上屏本地结果，不阻塞打字",
        ) {
            SettingsSegmented(
                options = api.TIMEOUT_OPTIONS_MS,
                selected = timeoutMs,
                label = ::formatCorrectionTimeout,
                tag = "speech-correction-timeout",
                enabled = useLocal,
                onSelect = { next ->
                    timeoutMs = next
                    SettingsPreferences.setSttOnlineCorrectionTimeoutMs(context, next)
                },
            )
        }
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                androidx.compose.material3.OutlinedButton(
                    onClick = { menu = true },
                    enabled = !testing,
                    modifier = Modifier.testTag("speech-correction-preset"),
                ) {
                    Text(
                        if (custom) "自定义接口"
                        else api.presets.firstOrNull { it.url == baseUrl }?.name ?: "自定义接口"
                    )
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { menu = false },
                ) {
                    api.presets.forEach { preset ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(preset.name) },
                            onClick = {
                                if (baseUrl != preset.url) apiKey = ""
                                baseUrl = preset.url
                                model = preset.model
                                custom = false
                                expanded = false
                                menu = false
                                save()
                            },
                        )
                    }
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("自定义接口") },
                        onClick = {
                            custom = true
                            expanded = true
                            menu = false
                        },
                    )
                }
            }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起校正接口配置" else "修改校正接口配置")
            }
            if (expanded) {
                androidx.compose.material3.OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it; save() },
                    label = { Text("接口地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("speech-correction-api-url"),
                )
            }
            androidx.compose.material3.OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it; save() },
                label = { Text("API 密钥") },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("speech-correction-api-key"),
            )
            if (expanded) {
                androidx.compose.material3.OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; save() },
                    label = { Text("校正模型") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("speech-correction-api-model"),
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "状态：$status",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status.startsWith("可用")) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("speech-correction-api-status"),
                )
                androidx.compose.material3.OutlinedButton(
                    enabled = !testing && configured,
                    onClick = {
                        save()
                        testing = true
                        status = "测试中…"
                        scope.launch {
                            status = withContext(Dispatchers.IO) { api.test(context) }
                            testing = false
                        }
                    },
                    modifier = Modifier.testTag("speech-correction-api-test"),
                ) {
                    Text("检测连接")
                }
            }
            Text(
                "密钥仅保存在本机，不随备份导出。仅发送当次识别文本与语种，不上传原始音频、输入框上下文或剪贴板；第三方接口的数据留存受所选服务商约束。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 内置在线语音：接口地址、密钥、模型直接填在这里，一个测试按钮和接口状态，不用装插件。
 * 密钥只存本机、不进备份。打开「优先使用在线语音」后说话先走在线，失败时这段改用本地模型。
 */
/** 语音页里的一行可选路线：插件本身的信息，加上它已加载的实例（没起来时为 null）。 */
private data class AsrRouteRow(val id: String, val name: String, val enabled: Boolean, val plugin: AsrPlugin?)

@Composable
internal fun OnlineSpeechApiSection(onUseLocalChanged: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = com.kingzcheung.xime.speech.OnlineSpeechApi
    val saved = remember { api.migrateFromPlugin(context); api.config(context) }
    var baseUrl by remember { mutableStateOf(saved.baseUrl) }
    var apiKey by remember { mutableStateOf(saved.apiKey) }
    var model by remember { mutableStateOf(saved.model) }
    var appId by remember { mutableStateOf(saved.appId) }
    var bodyTemplate by remember { mutableStateOf(saved.bodyTemplate) }
    var textPath by remember { mutableStateOf(saved.textPath) }
    var expanded by remember { mutableStateOf(saved.bodyTemplate.isNotBlank() || api.presets.none { it.url == saved.baseUrl && it.model == saved.model }) }
    var menu by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(api.presets.none { it.url == saved.baseUrl }) }
    var status by remember { mutableStateOf(api.status(context)) }
    var testing by remember { mutableStateOf(false) }
    var configured by remember { mutableStateOf(api.isConfigured(context)) }
    // 自己装的语音插件（市场以外导入的也算）走哪一路：11-03 在线语音改回内置（1.15.51）时，选插件的那几行跟着删了，
    // 装了语音插件也选不上，一直用本地模型（11-24 群友「插件的语音接口被封死了」）。识别那边一直认选中的插件，这里补回选择。
    var tick by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    // 清单按「装了哪些」取，不再按「启用了哪些」取：市场装完默认不启用的插件以前在这页根本不出现，
    // 装了豆包语音还是看不到。实例另取一份，有实例才算这一路现在真能用。
    val loadedAsr = remember(tick) { ExtensionManager.getLoadedAsrPlugins() }
    val routes = remember(tick) {
        ExtensionManager.getPluginsByCategory(PluginCategory.ASR).map { info ->
            AsrRouteRow(id = info.id, name = info.name,
                enabled = SettingsPreferences.isPluginEnabled(context, info.id),
                plugin = loadedAsr[info.id])
        }
    }
    var route by remember(tick) {
        val saved = SettingsPreferences.getSttOnlinePluginId(context)
        mutableStateOf(
            saved.takeIf { id ->
                id == com.kingzcheung.xime.speech.DoubaoImeApi.BUILTIN_ID || routes.any { it.id == id }
            } ?: api.BUILTIN_ID
        )
    }
    // 选中的插件没启用、没起来、或接口没填好，都算这一路不可用。以前查不到就落到内置接口的状态上，
    // 选了个停用的插件也显示能用，说话时其实用不上。
    fun routeReady(id: String): Boolean = if (id == api.BUILTIN_ID) configured
        else if (id == com.kingzcheung.xime.speech.DoubaoImeApi.BUILTIN_ID) true
        else routes.firstOrNull { it.id == id && it.enabled }?.plugin
            ?.let { plugin -> runCatching { plugin.isConfigured() }.getOrDefault(false) } ?: false
    // 正在启用并加载的插件 id，以及启用失败时要留在页面上的一句话。
    var enabling by remember { mutableStateOf<String?>(null) }
    var routeError by remember { mutableStateOf<String?>(null) }
    // 内置接口：同原来的 api.isActive；选的是插件：选了它且没在用本地。
    var preferOnline by remember(tick) {
        mutableStateOf(if (route == api.BUILTIN_ID) api.isActive(context)
            else !SettingsPreferences.isSttUseLocal(context) && routeReady(route))
    }
    fun save() {
        api.save(context, com.kingzcheung.xime.speech.OnlineSpeechApi.Config(baseUrl, apiKey, model, appId, bodyTemplate, textPath))
        status = api.status(context)
        configured = api.isConfigured(context)
        if (route == api.BUILTIN_ID && !configured && preferOnline) {
            preferOnline = false
            SettingsPreferences.setSttUseLocal(context, true)
            onUseLocalChanged(true)
        }
    }
    fun choose(id: String) {
        route = id
        SettingsPreferences.setSttOnlinePluginId(context, id)
        // 豆包输入法在线没有要填的配置，点它就直接把在线语音打开。
        if (id == com.kingzcheung.xime.speech.DoubaoImeApi.BUILTIN_ID) {
            preferOnline = true
            SettingsPreferences.setSttUseLocal(context, false)
            onUseLocalChanged(false)
            return
        }
        // 换到还没填好的那一路：先关掉优先在线，免得说话时落到别的插件上。
        if (!routeReady(id) && preferOnline) {
            preferOnline = false
            SettingsPreferences.setSttUseLocal(context, true)
            onUseLocalChanged(true)
        }
    }
    // 点没启用的那一行：先启用再加载，起来之后直接选中它。启用和加载都在 IO 上做，设置页不跟着卡。
    fun enableAndUse(row: AsrRouteRow) {
        if (enabling != null) return
        enabling = row.id
        routeError = null
        scope.launch {
            val instance = withContext(Dispatchers.IO) {
                runCatching {
                    SettingsPreferences.setPluginEnabled(context, row.id, true)
                    PluginManager.launchPlugin(row.id)
                }.getOrDefault(false)
            }.let { ok -> if (ok) PluginManager.getPluginInstance(row.id) as? AsrPlugin else null }
            enabling = null
            if (instance != null) {
                route = row.id
                SettingsPreferences.setSttOnlinePluginId(context, row.id)
                // 接口还没填就先别开着「优先在线」，免得说话时落到别处；填好后开关自己会回来。
                if (preferOnline && !runCatching { instance.isConfigured() }.getOrDefault(false)) {
                    preferOnline = false
                    SettingsPreferences.setSttUseLocal(context, true)
                    onUseLocalChanged(true)
                }
            } else {
                // 失败不静默：页面上留一句，行本身也会变成「没加载」。
                routeError = "「${row.name}」没有启用成功，到「插件管理」里看错误"
            }
            tick++ // 清单和实例都重读一遍，行上的状态跟着变
        }
    }
    // 火山引擎(豆包)：密钥一栏是 API Key 或 Access Token，模型一栏是资源 ID，旧版鉴权多一栏 App ID。
    val volcengine = com.kingzcheung.xime.speech.VolcengineSpeechApi.isVolcengine(baseUrl)
    SettingsSection(title = "在线语音") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                androidx.compose.material3.OutlinedButton(onClick = { menu = true }, enabled = !testing) {
                    Text(if (custom) "自定义接口" else api.presets.firstOrNull { it.url == baseUrl }?.name ?: "自定义接口")
                }
                androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    api.presets.forEach { preset ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(preset.name) }, onClick = {
                            if (baseUrl != preset.url) { apiKey = ""; appId = "" }
                            baseUrl = preset.url; model = preset.model; bodyTemplate = ""; textPath = ""
                            custom = false; expanded = false; menu = false; save()
                        })
                    }
                    androidx.compose.material3.DropdownMenuItem(text = { Text("自定义接口") }, onClick = {
                        custom = true; expanded = true; menu = false
                    })
                }
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起接口配置" else "修改接口配置") }
            if (expanded) androidx.compose.material3.OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it; save() },
                label = { Text("接口地址") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("speech-api-url"))
            if (volcengine && (expanded || appId.isNotBlank())) androidx.compose.material3.OutlinedTextField(value = appId, onValueChange = { appId = it; save() },
                label = { Text("App ID") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("speech-api-app-id"))
            androidx.compose.material3.OutlinedTextField(value = apiKey, onValueChange = { apiKey = it; save() },
                label = { Text(if (!volcengine) "API 密钥" else if (appId.isBlank()) "API Key" else "Access Token") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("speech-api-key"))
            if (expanded) androidx.compose.material3.OutlinedTextField(value = model, onValueChange = { model = it; save() },
                label = { Text(if (volcengine) "资源 ID" else "模型") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("speech-api-model"))
            if (expanded && !volcengine) {
                androidx.compose.material3.OutlinedTextField(value = bodyTemplate, onValueChange = { bodyTemplate = it; save() },
                    label = { Text("自定义 POST 请求体（可选）") }, supportingText = { Text("留空沿用服务商格式。自定义时填完整地址，JSON 可用 {{audio}}、{{model}} 和 {{language}} 作为字符串值。") },
                    modifier = Modifier.fillMaxWidth())
                if (bodyTemplate.isNotBlank()) androidx.compose.material3.OutlinedTextField(value = textPath, onValueChange = { textPath = it; save() },
                    label = { Text("响应文字路径（可选）") }, placeholder = { Text("例如 data.text") }, modifier = Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("状态：$status", style = MaterialTheme.typography.bodyMedium,
                    color = if (status.startsWith("可用")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("speech-api-status"))
                androidx.compose.material3.OutlinedButton(enabled = !testing && configured, onClick = {
                    save(); testing = true; status = "测试中…"
                    scope.launch {
                        status = withContext(Dispatchers.IO) { api.test(context) }
                        testing = false
                    }
                }, modifier = Modifier.testTag("speech-api-test")) { Text("检测连接") }
            }
            Text(if (volcengine) "新版填 API Key。旧版在接口配置里填写 App ID 和 Access Token。" else "密钥保存在本机。检测连接会向所选服务发送一秒测试静音。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // 路线列表：内置「上面填的接口」、内置「豆包输入法（在线）」和已装的语音插件各一行。
        SettingsItem(icon = Icons.TwoTone.GraphicEq, title = "上面填的接口",
            subtitle = if (route == api.BUILTIN_ID) "在线语音用这一路" else "点击切换语音服务",
            status = if (route == api.BUILTIN_ID) "正在用" else null,
            onClick = { choose(api.BUILTIN_ID) })
        val doubaoImeChosen = route == com.kingzcheung.xime.speech.DoubaoImeApi.BUILTIN_ID
        SettingsItem(icon = Icons.TwoTone.GraphicEq, title = "豆包输入法（在线）",
            subtitle = if (doubaoImeChosen) "在线语音用这一路（免登录，自动注册设备）" else "点击切换语音服务（免登录，自动注册设备）",
            status = if (doubaoImeChosen) "正在用" else null,
            onClick = { choose(com.kingzcheung.xime.speech.DoubaoImeApi.BUILTIN_ID) })
            routes.forEach { row ->
                val chosen = row.id == route && row.enabled
                // 启用着却没实例：加载失败（脚本报错、与主应用版本不兼容）。行留着并说明，不悄悄藏掉。
                val loadFailed = row.enabled && row.plugin == null
                SettingsItem(icon = Icons.TwoTone.GraphicEq, title = row.name,
                    subtitle = when {
                        enabling == row.id -> "正在启用…"
                        !row.enabled -> "点一下启用这个插件，用它做在线语音"
                        loadFailed -> "插件没有加载成功，到「插件管理」里看错误"
                        chosen -> if (routeReady(row.id)) "在线语音用这个插件"
                            else "先在「扩展 › 插件」里这个插件的页面填好接口"
                        else -> "点一下改用这个插件"
                    },
                    status = when {
                        chosen -> "正在用"
                        loadFailed -> "没加载"
                        else -> null
                    },
                    statusTone = if (loadFailed) SettingsStatusTone.WARNING else SettingsStatusTone.NEUTRAL,
                    // 没加载成功的一行只是让人看见，点不动。
                    onClick = { if (!loadFailed) { if (row.enabled) choose(row.id) else enableAndUse(row) } })
            }
            routeError?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        if (routeReady(route)) SettingsToggleItem(icon = Icons.TwoTone.GraphicEq, title = "优先使用在线语音",
            subtitle = "在线识别失败时改用本地模型",
            checked = preferOnline, onCheckedChange = {
                preferOnline = it
                if (it) SettingsPreferences.setSttOnlinePluginId(context, route)
                SettingsPreferences.setSttUseLocal(context, !it)
                onUseLocalChanged(!it)
            })
    }
}
