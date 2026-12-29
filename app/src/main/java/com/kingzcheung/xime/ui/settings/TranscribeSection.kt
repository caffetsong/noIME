package com.kingzcheung.xime.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Apps
import androidx.compose.material.icons.twotone.GraphicEq
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.kingzcheung.xime.transcribe.TranscribeActivity
import com.kingzcheung.xime.transcribe.TranscribePlugin
import kotlinx.coroutines.launch

/** 录音转文字插件页内由宿主渲染的入口与桌面图标开关。 */
@Composable
internal fun TranscribePluginSection() {
    val context = LocalContext.current
    SettingsSection(title = "录音转文字") {
        SettingsItem(
            icon = Icons.TwoTone.GraphicEq,
            title = "打开录音转文字",
            subtitle = "录音或导入音频、视频，整段转成文字",
            onClick = { TranscribeActivity.open(context) },
            showArrow = true,
        )
        var icon by remember { mutableStateOf(TranscribePlugin.isLauncherIconOn(context)) }
        SettingsToggleItem(
            icon = Icons.TwoTone.Apps,
            title = "桌面显示“录音转文字”图标",
            subtitle = "在桌面添加录音转文字快捷方式",
            checked = icon,
            onCheckedChange = {
                icon = it
                TranscribePlugin.setLauncherIcon(context, it)
            },
        )
    }
}

/** 语音转文本 › 录音转写子页内的「录音转文字」启动入口（未启用随包插件时一键启用并打开）。 */
@Composable
internal fun TranscribeSettingsEntry() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var active by remember { mutableStateOf(TranscribePlugin.isActive(context)) }
    SettingsSection(title = "录音和音视频") {
        SettingsItem(
            icon = Icons.TwoTone.GraphicEq,
            title = "录音转文字",
            subtitle = if (active) {
                "会议、课堂边录边转，或导入音频、视频文件在本机转写"
            } else {
                "点击启用本机录音与音视频转写工具，无需联网"
            },
            status = if (active) "打开" else "启用",
            showArrow = true,
            onClick = {
                if (active) {
                    TranscribeActivity.open(context)
                } else {
                    scope.launch {
                        if (TranscribePlugin.install(context)) {
                            active = TranscribePlugin.isActive(context)
                            TranscribeActivity.open(context)
                        }
                    }
                }
            },
        )
    }
}
