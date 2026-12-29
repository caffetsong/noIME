package com.kingzcheung.xime.transcribe

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowInsetsControllerCompat
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.i18n.ProvideUiTranslations
import com.kingzcheung.xime.ui.i18n.UiToast
import com.kingzcheung.xime.ui.settings.SettingsWidthLimit
import com.kingzcheung.xime.ui.theme.XimeTheme
import java.io.File

/**
 * 「录音转文字」独立全屏页：完全沿用当前选中的 CyIME 键盘主题与深浅色（[XimeTheme]）。
 * 支持从键盘菜单、语音设置、插件页、桌面图标或系统「分享音视频到录音转文字」进入。
 */
class TranscribeActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_IMPORT_FILE_PATH = "import_file_path"

        fun open(context: Context, taskId: String? = null) {
            val intent = Intent(context, TranscribeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!taskId.isNullOrBlank()) putExtra(EXTRA_TASK_ID, taskId)
            }
            context.startActivity(intent)
        }
    }

    private var initialSelectedTaskId by mutableStateOf<String?>(null)
    private var engineBound = false
    private val engineConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {}
        override fun onServiceDisconnected(name: android.content.ComponentName?) {}
    }

    override fun onStart() {
        super.onStart()
        // 上次的录音或精修被系统杀掉了：回到这个页面时接着跑，不用用户重新导入（页面还在后台没被销毁时也算）。
        runCatching { TranscribeEngineService.resumePending(this) }
        if (!engineBound) {
            engineBound = runCatching {
                bindService(Intent(this, TranscribeEngineService::class.java), engineConnection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
        }
    }

    override fun onStop() {
        if (engineBound) {
            runCatching { unbindService(engineConnection) }
            engineBound = false
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TranscribePlugin.isActive(this)) {
            UiToast.makeText(this, "录音转文字插件尚未启用，请先在插件页或语音设置中开启", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // 页面被系统回收后重建（或从最近任务打开）时 intent 还是当初那个：不能再导入一遍同一个文件。
        val restored = savedInstanceState != null ||
            ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!restored) handleIncomingIntent(intent)
        enableEdgeToEdge()
        setContent {
            ProvideUiTranslations {
                var darkModePref by androidx.compose.runtime.remember { mutableStateOf(SettingsPreferences.getDarkMode(this)) }
                var themeId by androidx.compose.runtime.remember { mutableStateOf(SettingsPreferences.getKeyboardTheme(this)) }
                androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    darkModePref = SettingsPreferences.getDarkMode(this@TranscribeActivity)
                    themeId = SettingsPreferences.getKeyboardTheme(this@TranscribeActivity)
                }
                val dark = when (darkModePref) {
                    0 -> false
                    1 -> true
                    else -> isSystemInDarkTheme()
                }
                SideEffect {
                    WindowInsetsControllerCompat(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                XimeTheme(darkTheme = dark, themeId = themeId) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        SettingsWidthLimit {
                            TranscribeScreen(
                                initialTaskId = initialSelectedTaskId,
                                onBack = { finish() },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        intent.getStringExtra(EXTRA_TASK_ID)?.takeIf { it.isNotBlank() }?.let {
            initialSelectedTaskId = it
        }
        intent.getStringExtra(EXTRA_IMPORT_FILE_PATH)?.takeIf { it.isNotBlank() }?.let { rawPath ->
            val f = File(rawPath)
            if (f.isFile) {
                initialSelectedTaskId = TranscribeEngineService.startFileImport(this, Uri.fromFile(f), f.name)
            }
            intent.removeExtra(EXTRA_IMPORT_FILE_PATH)
        }
        if (intent.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val sharedUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (sharedUri != null) {
                val name = resolveDisplayName(this, sharedUri)
                initialSelectedTaskId = TranscribeEngineService.startFileImport(this, sharedUri, name)
                intent.action = Intent.ACTION_MAIN
            }
        }
    }
}

internal fun resolveDisplayName(context: Context, uri: Uri): String {
    if (uri.scheme == "file") {
        return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "导入音频"
    }
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "导入音视频"
}
