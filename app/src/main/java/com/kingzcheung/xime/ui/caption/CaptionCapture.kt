package com.kingzcheung.xime.ui.caption

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.kingzcheung.xime.R
import com.kingzcheung.xime.platform.AndroidPlatform
import com.kingzcheung.xime.ui.i18n.UiToast
import com.kingzcheung.xime.util.FileLogger
import com.kingzcheung.xime.util.PermissionHelper
import java.util.concurrent.CopyOnWriteArraySet

/** Where captions listen: people around the phone (microphone) or what the phone is playing. */
enum class CaptionSource { Mic, Playback }

/**
 * 悬浮字幕 (user 11-20): captions for whatever the phone plays — a video, a live stream, a class, a
 * meeting — floating over that app, so nobody needs a second caption app with its own models.
 *
 * Android only lets an app hear other apps' sound through a screen-capture grant (MediaProjection)
 * held by a foreground service; the system asks every time it starts (Android 14 refuses to reuse a
 * grant) and shows its capture icon meanwhile. Nothing of the screen is captured, only sound, and
 * the sound goes to the same on-phone recognition as the caption page. Apps that forbid capture,
 * and calls, stay silent here; calls have the call caption bar.
 */
internal object CaptionCapture {
    private const val TAG = "CaptionCapture"
    private val main = Handler(Looper.getMainLooper())

    /** The live grant while [CaptionCaptureService] runs. */
    @Volatile var projection: MediaProjection? = null
        private set

    val supported: Boolean get() = AndroidPlatform.playbackCapture

    // Main thread only.
    private var pending: ((Boolean) -> Unit)? = null
    private val lostListeners = CopyOnWriteArraySet<() -> Unit>()

    /** Asks the system (its own confirmation dialog), then [then] runs with whether sound can be heard. */
    fun request(context: Context, then: (Boolean) -> Unit) {
        if (projection != null) { then(true); return }
        pending?.invoke(false)
        pending = then
        context.startActivity(Intent(context, CaptionCaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The bar can float without the page: the call caption service, or 「显示在其他应用上层」. */
    fun canFloat(context: Context): Boolean = CaptionFloat.service != null || Settings.canDrawOverlays(context)

    /** Opens the system page for 「显示在其他应用上层」. */
    fun askOverlay(context: Context) {
        UiToast.makeText(context, "请允许 NoIME 显示在其他应用上层，字幕才能浮在视频上", Toast.LENGTH_LONG).show()
        runCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, CaptionCaptureService::class.java))
    }

    fun addLostListener(listener: () -> Unit) { lostListeners += listener }
    fun removeLostListener(listener: () -> Unit) { lostListeners -= listener }

    internal fun granted(context: Context, grant: MediaProjection, float: Boolean) {
        projection = grant
        FileLogger.i(TAG, "granted float=$float")
        val then = pending
        pending = null
        if (then != null) then(true) else if (float) CaptionFloat.startPlayback(context)
    }

    internal fun denied() {
        val then = pending ?: return
        pending = null
        FileLogger.i(TAG, "denied")
        then(false)
    }

    /** The system stopped the grant (its own stop button, the screen locking on some phones) or the service ended. */
    internal fun cleared(byUser: Boolean) {
        if (projection == null) return
        projection = null
        FileLogger.i(TAG, "cleared byUser=$byUser")
        main.post { lostListeners.forEach { it() } }
    }
}

/**
 * Transparent step that shows the system's confirmation. Opened by the caption page (choosing
 * 「手机里放的声音」, or 继续 after the system stopped it) and by the 「悬浮字幕」 tile ([EXTRA_FLOAT]).
 */
class CaptionCaptureActivity : ComponentActivity() {
    private var float = false
    private var done = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) askSystem() else finishWith(false, "没有录音权限就听不到声音，请在手机设置里允许")
    }

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) { finishWith(false, null); return@registerForActivityResult }
        done = true
        ContextCompat.startForegroundService(this, Intent(this, CaptionCaptureService::class.java)
            .putExtra(CaptionCaptureService.EXTRA_CODE, result.resultCode)
            .putExtra(CaptionCaptureService.EXTRA_DATA, data)
            .putExtra(EXTRA_FLOAT, float))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        float = intent.getBooleanExtra(EXTRA_FLOAT, false)
        if (savedInstanceState != null) return
        if (!CaptionCapture.supported) { finishWith(false, "这台手机的系统版本（Android 10 以下）不能抓手机里的声音"); return }
        // From the tile the bar has to float at once; without a window to float in, ask for one first.
        if (float && !CaptionCapture.canFloat(this)) { done = true; CaptionCapture.askOverlay(this); CaptionCapture.denied(); finish(); return }
        if (PermissionHelper.hasRecordAudioPermission(this)) askSystem() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun askSystem() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // The bar is for any app, so the system is asked for the whole screen, not one app.
        val intent = if (AndroidPlatform.screenCaptureConfig) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else manager.createScreenCaptureIntent()
        runCatching { consent.launch(intent) }.onFailure { finishWith(false, "打不开系统的确认框：${it.message}") }
    }

    private fun finishWith(ok: Boolean, message: String?) {
        done = true
        if (message != null) UiToast.makeText(this, message, Toast.LENGTH_LONG).show()
        if (!ok) CaptionCapture.denied()
        finish()
    }

    override fun onDestroy() {
        // Closed some other way (back on the system dialog's host, a rotation that lost the result).
        if (!done && isFinishing) CaptionCapture.denied()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FLOAT = "float"
    }
}

/**
 * Holds the capture grant (Android requires a foreground service of type mediaProjection) and, when
 * the call caption service is off, draws the floating bar in an ordinary overlay window.
 */
class CaptionCaptureService : Service(), LifecycleOwner, SavedStateRegistryOwner, CaptionFloatHost {
    private val main = Handler(Looper.getMainLooper())
    private var grant: MediaProjection? = null
    private var overlay: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var stoppedByUser = false

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        CaptionFloat.overlayHost = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stoppedByUser = true
            // The notification's 停止: the floating captions close with it.
            CaptionFloat.closeFrom(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (grant != null) return START_NOT_STICKY
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val float = intent?.getBooleanExtra(CaptionCaptureActivity.EXTRA_FLOAT, false) == true
        // Android 14: the service must already be in the foreground when the grant is redeemed.
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: Exception) {
            FileLogger.e(TAG, "startForeground failed", e)
            CaptionCapture.denied(); stopSelf(); return START_NOT_STICKY
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = if (data != null) runCatching { manager.getMediaProjection(code, data) }.getOrNull() else null
        if (projection == null) { CaptionCapture.denied(); stopSelf(); return START_NOT_STICKY }
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (grant !== projection) return
                grant = null
                CaptionCapture.cleared(byUser = false)
                stopSelf()
            }
        }, main)
        grant = projection
        CaptionCapture.granted(applicationContext, projection, float)
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL) == null)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "悬浮字幕", NotificationManager.IMPORTANCE_LOW).apply {
                description = "悬浮字幕在听手机里的声音时显示，点「停止」关掉"
                setShowBadge(false)
            })
        val stop = PendingIntent.getService(this, 0, Intent(this, CaptionCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, CaptionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_caption_notification)
            .setContentTitle("悬浮字幕")
            .setContentText("正在听手机里放的声音，只出字，不录音")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    // ---- floating bar host (when the call caption service is off) ----
    override fun canFloat(): Boolean = Settings.canDrawOverlays(this)

    override fun showFloat(c: CaptionController) {
        main.post {
            if (overlay != null || !canFloat()) return@post
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val layout = CaptionBarWindow.params(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, floating = true)
            lateinit var view: ComposeView
            view = ComposeView(this).apply {
                setViewTreeLifecycleOwner(this@CaptionCaptureService)
                setViewTreeSavedStateRegistryOwner(this@CaptionCaptureService)
                setContent {
                    CallCaptionBar(c, CallRoute.Speaker,
                        onDrag = { dy ->
                            CaptionBarWindow.dragBy(this@CaptionCaptureService, layout, dy, view.height)
                            runCatching { wm.updateViewLayout(view, layout) }
                        },
                        onDragEnd = { CaptionBarWindow.saveY(this@CaptionCaptureService, floating = true, layout.y, view.height) },
                        onClose = { removeOverlay(); CaptionFloat.closed() },
                        floating = true,
                        onOpen = { CaptionActivity.open(this@CaptionCaptureService) },
                        onCompact = { on ->
                            CaptionBarWindow.compact(this@CaptionCaptureService, layout, on)
                            runCatching { wm.updateViewLayout(view, layout) }
                        })
                }
            }
            runCatching { wm.addView(view, layout) }.onFailure { FileLogger.e(TAG, "overlay failed", it); return@post }
            overlay = view
            overlayParams = layout
        }
    }

    override fun hideFloat() { main.post { removeOverlay() } }

    private fun removeOverlay() {
        val view = overlay ?: return
        overlayParams?.let { CaptionBarWindow.saveY(this, floating = true, it.y, view.height) }
        runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view) }
        overlay = null
        overlayParams = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = overlay ?: return
        val params = overlayParams ?: return
        if (CaptionBarWindow.fit(this, params, floating = true, viewHeightPx = view.height)) {
            runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(view, params) }
        }
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        main.removeCallbacksAndMessages(null)
        removeOverlay()
        if (CaptionFloat.overlayHost === this) CaptionFloat.overlayHost = null
        grant?.let { runCatching { it.stop() } }
        grant = null
        CaptionCapture.cleared(byUser = stoppedByUser)
        // A grant that never came (the dialog was refused late) must not leave the caller waiting.
        CaptionCapture.denied()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CaptionCapture"
        private const val CHANNEL = "caption_capture"
        private const val NOTIFICATION_ID = 0x5A1
        const val ACTION_STOP = "cyime.caption.STOP_CAPTURE"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
    }
}

/** Quick-settings tile 「悬浮字幕」: one tap, the system asks, the bar floats over the current app; tap again to stop. */
class FloatCaptionTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (CaptionCapture.projection != null) android.service.quicksettings.Tile.STATE_ACTIVE
                else android.service.quicksettings.Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (CaptionCapture.projection != null) {
            CaptionFloat.closeFrom(this)
            CaptionCapture.stop(this)
            onStartListening()
            return
        }
        val intent = if (!PermissionHelper.hasRecordAudioPermission(this) || !CaptionCapture.supported)
            // First time: the caption page asks for the microphone permission and explains.
            Intent(this, CaptionActivity::class.java)
        else Intent(this, CaptionCaptureActivity::class.java).putExtra(CaptionCaptureActivity.EXTRA_FLOAT, true)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (AndroidPlatform.tilePendingIntent) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }
}
