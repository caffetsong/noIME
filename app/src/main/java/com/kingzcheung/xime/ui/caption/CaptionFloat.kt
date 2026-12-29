package com.kingzcheung.xime.ui.caption

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat

/** A window the floating bar can be drawn in (public: the services implementing it are). */
interface CaptionFloatHost {
    fun canFloat(): Boolean
    fun showFloat(c: CaptionController)
    fun hideFloat()
}

/**
 * Captions that keep going over other apps after leaving the caption page (user 2026-10-25,
 * setting 「后台浮窗」). The bar is the call caption bar, shown by [CallCaptionService]: its
 * accessibility window is what lets it keep the microphone in the background, so the float needs
 * that service switched on. The caption page hands its own controller over, so the lines and
 * people carry on unchanged, and takes it back when it is opened again.
 *
 * 悬浮字幕 (user 11-20): captions of the phone's own sound ([CaptionSource.Playback]) always float
 * when the page is left, whatever 「后台浮窗」 says — floating over a video is what they are for. They
 * need no microphone in the background, so without the call caption service the capture service
 * draws the same bar in an ordinary overlay window (「显示在其他应用上层」).
 *
 * One bar at a time: when a call starts, the call bar takes over and this one pauses and hides;
 * after hang-up it resumes (see [CallCaptionService]).
 *
 * Screen off (12-14): nobody can see a floating bar, so the microphone / sound capture stops and starts
 * again when the screen comes back on. Before, a tablet kept listening 42 minutes after the screen went
 * off (17:47–18:29) and could not sleep. Calls keep their own bar and are not touched here.
 */
internal object CaptionFloat {
    private const val PREFS = "caption_mode"
    private const val KEY = "background_float"

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    /** The caption page exists (it may be in the background); set by [CaptionActivity]. */
    @Volatile var pageAlive = false

    /** The caption page is on screen; set by [CaptionActivity]. */
    @Volatile var pageVisible = false

    /** The caption page's controller while the page exists. */
    @Volatile var pageController: CaptionController? = null

    /** The connected call caption service: floats both sources, and pauses the bar during calls. */
    @Volatile var service: CallCaptionService? = null

    /** The running playback capture service: floats the phone's-sound captions in an overlay window. */
    @Volatile var overlayHost: CaptionCaptureService? = null

    /** The caption page's controller while it floats (also while a call has paused it). */
    var controller: CaptionController? = null
        private set

    /** Where the bar is shown now. */
    private var shownOn: CaptionFloatHost? = null

    /** The page is leaving; true when its captions now float (so the page must not pause or release them). */
    fun takeOver(context: Context, page: CaptionController): Boolean {
        val playback = page.source == CaptionSource.Playback
        if (!playback && !isOn(context)) return false
        // The microphone keeps working in the background only beside the accessibility window.
        val host: CaptionFloatHost = service?.takeIf { it.canFloat() }
            ?: (if (playback) overlayHost?.takeIf { it.canFloat() } else null)
            ?: return false
        controller = page
        shownOn = host
        host.showFloat(page)
        watchScreen(context)
        // The page usually stops because the screen went off: then nothing floats visibly, stop listening now.
        if (!interactive(context)) screenOff()
        return true
    }

    private var screenReceiver: BroadcastReceiver? = null
    private var screenContext: Context? = null
    /** Listening was stopped because the screen went off; it starts again when the screen comes on. */
    private var pausedForScreen = false

    private fun interactive(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    private fun watchScreen(context: Context) {
        if (screenReceiver != null) return
        val app = context.applicationContext ?: context
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> screenOff()
                    Intent.ACTION_SCREEN_ON -> screenOn()
                }
            }
        }
        val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        if (runCatching { ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }.isSuccess) {
            screenReceiver = receiver
            screenContext = app
        }
    }

    private fun stopWatchingScreen() {
        pausedForScreen = false
        val receiver = screenReceiver ?: return
        runCatching { screenContext?.unregisterReceiver(receiver) }
        screenReceiver = null
        screenContext = null
    }

    internal fun screenOff() {
        val c = controller ?: return
        val active = c.status == CaptionController.Status.Listening || c.status == CaptionController.Status.Starting ||
            c.status == CaptionController.Status.Held
        if (!active) return
        pausedForScreen = true
        c.pause()
    }

    /** Hang-up with the floating captions waiting: start now, or when the screen comes on if it is off. */
    internal fun startUnlessScreenOff(context: Context, c: CaptionController) {
        if (c === controller && !interactive(context)) { c.resumeOnForeground = false; pausedForScreen = true; return }
        c.resumeOnForeground = false
        c.start()
    }

    internal fun screenOn() {
        if (!pausedForScreen) return
        pausedForScreen = false
        val c = controller ?: return
        // During a call the call bar owns the microphone: the floating captions go on after hang-up.
        val call = service?.takeIf { it.busyWithCall }
        if (call != null) { c.resumeOnForeground = true; call.resumeFloatAfterCall(); return }
        c.resumeOnForeground = false
        c.start()
    }

    /** The page is back (or a new page opened): returns the floating controller, if any, and hides the bar. */
    fun giveBack(): CaptionController? {
        val c = controller ?: return null
        // Back on the page (it resumes itself in onStart when it had been listening).
        if (pausedForScreen) c.resumeOnForeground = true
        stopWatchingScreen()
        controller = null
        shownOn?.hideFloat()
        shownOn = null
        return c
    }

    /** Closed from the bar: captions stop; the page continues them when it is opened again. */
    fun closed() {
        shownOn = null
        stopWatchingScreen()
        val c = controller ?: return
        controller = null
        // Nothing floats any more: the capture grant (and the system's capture icon) goes too; the page asks again.
        if (pageAlive) { c.resumeOnForeground = true; c.pause(); c.releaseCapture() } else c.release()
    }

    /** Stopped from the notification or the tile: the bar goes away like its own ×. */
    fun closeFrom(context: Context) {
        shownOn?.hideFloat()
        closed()
    }

    /**
     * The 「悬浮字幕」 tile, after the system said yes: the captions start on the phone's sound and float
     * over the current app. An open caption page lends its own controller, so there is one session.
     */
    fun startPlayback(context: Context) {
        val app = context.applicationContext ?: context
        val page = pageController
        val c = controller ?: page ?: CaptionController(app)
        c.chooseSource(CaptionSource.Playback)
        if (controller !== c && !(c === page && pageVisible) && !takeOver(app, c)) {
            if (c !== page) c.release()
            CaptionCapture.stop(app)
            CaptionCapture.askOverlay(app)
            return
        }
        c.resumeOnForeground = false
        c.start()
    }
}
