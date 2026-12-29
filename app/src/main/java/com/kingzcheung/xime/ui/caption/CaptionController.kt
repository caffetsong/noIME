package com.kingzcheung.xime.ui.caption

import com.kingzcheung.xime.speech.caption.CaptionCorrector
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kingzcheung.xime.model.BuiltinModelCatalog
import com.kingzcheung.xime.model.ModelDownloadState
import com.kingzcheung.xime.model.ModelManager
import com.kingzcheung.xime.model.ModelStorage
import com.kingzcheung.xime.service.CaptionInferenceClient
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.speech.AsrModelManager
import com.kingzcheung.xime.speech.SpeechModelCatalog
import com.kingzcheung.xime.speech.caption.CaptionRecorder
import com.kingzcheung.xime.speech.caption.CaptionSpectrum
import com.kingzcheung.xime.speech.caption.KnownVoices
import com.kingzcheung.xime.speech.caption.CaptionTranscript
import com.kingzcheung.xime.speech.caption.StableText
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import com.kingzcheung.xime.platform.AndroidPlatform

/** One speaker row on the caption page; ids come from the :asr labeler, names from the user. */
class SpeakerUi(val id: Int, ordinal: Int) {
    /** The number in "第 N 个人" (and the colour); a merge can hand this row an earlier number. */
    var ordinal by mutableStateOf(ordinal); private set
    var name by mutableStateOf(defaultName(id, ordinal))
    var named by mutableStateOf(false)
    /** Takes [next] as its number; a name the user or "电视" gave stays as it is. */
    fun renumber(next: Int) {
        val plain = !named && name == defaultName(id, ordinal)
        ordinal = next
        if (plain) name = defaultName(id, next)
    }
    var ignored by mutableStateOf(false)
    val colorIndex: Int get() = when (id) {
        CaptionController.REPLY_SPEAKER, CaptionController.SELF_SPEAKER -> 7
        CaptionController.SINGLE_SPEAKER -> 0
        else -> (ordinal - 1).mod(SpeakerColors.COUNT)
    }

    private companion object {
        fun defaultName(id: Int, ordinal: Int) = when (id) {
            CaptionController.REPLY_SPEAKER -> "我（写）"
            CaptionController.SELF_SPEAKER -> "我（拿手机的人）"
            CaptionController.SINGLE_SPEAKER -> "说话的人"
            else -> "第 $ordinal 个人"
        }
    }
}

/** [wallMs] is the clock time the line appeared; session-relative times restart with every session. */
class SegmentUi(val id: Long, val wallMs: Long) {
    /** How much of [text] the caption page has written out so far. */
    val reveal = Reveal()
    private var current by mutableStateOf("")
    var text: String
        get() = current
        set(value) { reveal.update(value, System.currentTimeMillis()); current = value }
    var confirmed by mutableStateOf(false)
    var speakerId by mutableStateOf<Int?>(null)
    var confident by mutableStateOf(true)
    var event by mutableStateOf("")
    /** Spoken length so far; the timeline draws the block this long. */
    var durationMs by mutableStateOf(0L)
    /** Shown in a lane once it has a speaker and something to read. */
    val placed: Boolean get() = speakerId != null && text.isNotEmpty()
    /** The reader changed the words (「改字」); shown as 「已改」. */
    var edited by mutableStateOf(false)
    /** Begins its own message even right after the same speaker (the second half of 「拆成两句」). */
    var startsMessage by mutableStateOf(false)
    /** Offline translation asked for with 「翻译」, shown under the words; null = not asked. */
    var translation by mutableStateOf<String?>(null)
}

/**
 * State and actions of the caption page. AIDL callbacks arrive on binder threads and are moved
 * to the main thread before touching Compose state; blocking service calls run on [io].
 */
class CaptionController(context: Context) : CaptionInferenceClient.Listener {
    /** Held: the user tapped the keyboard mic; captions gave it the microphone and resume after dictation. */
    enum class Status { Idle, Starting, Listening, Paused, Held, Error }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "NoIME-CaptionCtl").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = app.getSharedPreferences("caption_mode", Context.MODE_PRIVATE)
    private val client = CaptionInferenceClient(app)
    private val flipMemory = ReplyFlipMemory(prefs)
    /** Quick-reply card turned towards the other person; remembered across closing and restarts. */
    var replyFlipped by mutableStateOf(flipMemory.read()); private set
    /**
     * What the captions listen for: starts as the interface language every time (user 11-14), not a
     * remembered pick. Switching restarts the session with that language's models.
     */
    var language by mutableStateOf(CaptionLanguage.forInterface(context)); private set
    fun chooseLanguage(next: CaptionLanguage) {
        if (next == language || next !in CaptionLanguage.supported) return
        language = next
        if (status == Status.Listening || status == Status.Starting) { pause(); start() }
        // An error (e.g. the previous language's model missing) must not keep the new language from starting.
        else if (status == Status.Error) start()
    }
    /**
     * Where the captions listen (悬浮字幕, 11-20): the microphone, as always, unless the user picks the
     * phone's own sound. Not remembered: each page starts on the microphone, so the system's capture
     * dialog never appears unasked.
     */
    var source by mutableStateOf(CaptionSource.Mic); private set
    fun chooseSource(next: CaptionSource) {
        if (next == source) return
        if (next == CaptionSource.Playback && !CaptionCapture.supported) return
        source = next
        quiet = false
        val running = status == Status.Listening || status == Status.Starting
        if (running) pause()
        if (next == CaptionSource.Mic) releaseCapture()
        if (running || status == Status.Error) start()
    }
    /** The system's capture dialog is up: the page going to the background for it is not "leaving". */
    var awaitingGrant = false; private set
    /** Captions of the phone's sound: nothing has played for a while (the floating bar shrinks). */
    var quiet by mutableStateOf(false); private set
    /** Lets go of the capture grant (and the system's capture icon); the next start asks again. */
    fun releaseCapture() { if (source == CaptionSource.Playback) CaptionCapture.stop(app) }
    private val captureLost: () -> Unit = {
        if (source == CaptionSource.Playback && (status == Status.Listening || status == Status.Starting))
            fail("系统停掉了抓${deviceWord(app)}声音（比如锁屏或点了系统的停止），点「重新开始」再开")
    }
    init {
        CaptionCapture.addLostListener(captureLost)
        // Debug builds: a conversation pushed with adb is replayed instead of the microphone (repeatable checks).
        if (com.kingzcheung.xime.BuildConfig.DEBUG) CaptionRecorder.testFeed = app.getExternalFilesDir(null)?.let { File(it, "caption-feed.wav") }
    }
    fun turnReplyCard(flipped: Boolean) { replyFlipped = flipped; flipMemory.write(flipped) }
    private val transcript = CaptionTranscript()
    private val recorder = CaptionRecorder(
        onChunk = { pcm -> client.push(pcm) },
        onLevel = { level ->
            if (level > .002f) lastLoudAt = SystemClock.elapsedRealtime()
            main.post {
                amplitude = level
                val hushed = source == CaptionSource.Playback && SystemClock.elapsedRealtime() - lastLoudAt > QUIET_MS
                if (hushed != quiet) quiet = hushed
            }
        },
        onFailure = { message -> main.post { fail(message) } },
        onChunkRead = { peak -> chunks++; if (peak > peakSinceLog) peakSinceLog = peak },
        onSpectrum = { frames -> frames.forEachIndexed { k, bands -> main.postDelayed({ if (status == Status.Listening) showSpectrum(bands) }, k * 33L) } })

    var status by mutableStateOf(Status.Idle); private set
    var message by mutableStateOf(""); private set
    /** For the log only; nothing on screen follows it, so it is not observable state. */
    var amplitude = 0f; private set
    /** Voice-range loudness in [CaptionSpectrum.BANDS] bands, newest ~33 ms frame. */
    var spectrum by mutableStateOf(FloatArray(CaptionSpectrum.BANDS)); private set
    /** Silence after silence changes nothing on screen, so it does not wake whoever watches [spectrum]. */
    private fun showSpectrum(bands: FloatArray) {
        if (bands.all { it == 0f } && spectrum.all { it == 0f }) return
        spectrum = bands
    }
    var micMuted by mutableStateOf(false); private set
    /**
     * Android gave the microphone to another app (a screen recorder with sound, a voice message, a
     * call app taking it back) and records silence for us. Seen on a TIM call 2026-10-18: captions
     * stopped for 35 s while the screen recorder captured the microphone.
     */
    var micTaken by mutableStateOf(false); private set
    private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
    private val recordingCallback = if (AndroidPlatform.audioRecordingCallback) object : android.media.AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) {
            val session = recorder.sessionId
            if (session == 0) return
            val mine = configs.firstOrNull { it.clientAudioSessionId == session } ?: return
            val taken = mine.isClientSilenced
            if (taken != micTaken) {
                // Which other sources are recording (no package names are visible to us), for the log only.
                val others = configs.filter { it.clientAudioSessionId != session }.joinToString { "src=${it.clientAudioSource}" }
                FileLogger.i(TAG, "mic silenced=$taken others=[$others]")
            }
            micTaken = taken
        }
    } else null
    // Diagnostics without content: chunk count, audio level and when the last text arrived.
    @Volatile private var chunks = 0L
    @Volatile private var peakSinceLog = 0f
    private var lastTextAt = 0L
    private val diagnostics = object : Runnable {
        override fun run() {
            if (status == Status.Listening) FileLogger.i(TAG, "diag chunks=$chunks peak=${"%.3f".format(peakSinceLog)} " +
                "silenced=$micTaken sinceText=${if (lastTextAt == 0L) -1 else SystemClock.elapsedRealtime() - lastTextAt}ms lines=${segments.size}")
            peakSinceLog = 0f
            main.postDelayed(this, 5_000)
        }
    }
    val speakers = mutableStateListOf<SpeakerUi>()
    val segments = mutableStateListOf<SegmentUi>()
    /**
     * Index into [FONT_SP]. 小 and 中 were added in front (user 2026-12-01: 「只有大 特大 没有小 中」), so
     * the size stored before ("font": 0 大, 1 特大, 2 巨大) moves up by two and nobody's size changes.
     * Shared through [CaptionFontSize] so the background floating bar and call bar follow live.
     */
    val fontLevel: Int get() = CaptionFontSize.get(app)
    var darkTheme by mutableStateOf(prefs.getBoolean("dark", false)); private set
    /**
     * How the words are laid out, chosen by the reader (user 2026-11-30: not by turning the screen; the
     * landscape lanes left a tablet almost empty). When 「区分说话人」 is off, only 连续字幕 applies so
     * the page never shows fake 「说话的人」 bubbles while promising no speaker labels.
     */
    var display by mutableStateOf(
        if (prefs.getBoolean(KEY_SEPARATE_SPEAKERS, false)) CaptionDisplay.fromKey(prefs.getString(KEY_DISPLAY, null))
        else CaptionDisplay.CONTINUOUS); private set
    /**
     * 「几个人在说话」 (user 2026-12-01: 「区分说话人太碎了 远超实际说话人数」): 0 = find out (at most six),
     * else the speakers are grouped into exactly that many. Not remembered: the next conversation may
     * have other people, and a stale count would quietly put two of them together.
     */
    var people by mutableStateOf(0); private set
    fun choosePeople(count: Int) {
        people = count.coerceIn(0, PEOPLE_MAX)
        io.execute { client.setPeopleCount(people) }
    }
    fun chooseDisplay(next: CaptionDisplay) {
        display = next
        prefs.edit().putString(KEY_DISPLAY, next.key).apply()
        // 分人对话 / 时间轴 rely on speaker separation: switching to either enables it automatically.
        if (next != CaptionDisplay.CONTINUOUS && !separateSpeakers) chooseSeparateSpeakers(true)
    }
    var speakerModelReady by mutableStateOf(speakerModelFile() != null); private set
    /**
     * 「区分说话人」 (user 2026-12-07: 「能不能手动关掉区分说话人以提高质量」), off unless chosen. Off, the
     * session runs without the speaker model: no names, no sentence cut between voices, and the second
     * pass that corrects the words has the processor to itself (it gave up after 8 s and showed the
     * rough draft while the speaker work ran beside it).
     */
    var separateSpeakers by mutableStateOf(prefs.getBoolean(KEY_SEPARATE_SPEAKERS, false)); private set
    fun chooseSeparateSpeakers(on: Boolean) {
        if (on == separateSpeakers) return
        separateSpeakers = on
        prefs.edit().putBoolean(KEY_SEPARATE_SPEAKERS, on).apply()
        // Turning off speaker separation returns to 连续字幕 so 分人对话/时间轴 never run without speakers.
        if (!on && display != CaptionDisplay.CONTINUOUS) {
            display = CaptionDisplay.CONTINUOUS
            prefs.edit().putString(KEY_DISPLAY, CaptionDisplay.CONTINUOUS.key).apply()
        }
        // Without the model the download restarts the session itself once it is there.
        if (on && !speakerModelReady) { downloadSpeakerModel(); return }
        if (status == Status.Listening || status == Status.Starting) { pause(); start() }
    }
    var downloadState by mutableStateOf<ModelDownloadState>(ModelDownloadState.Idle); private set
    /** Wall-clock millis of session audio time zero; segment times are relative to it. */
    var sessionStartedAt by mutableStateOf(System.currentTimeMillis()); private set
    var resumeOnForeground = false

    @Volatile private var lastLoudAt = SystemClock.elapsedRealtime()
    @Volatile private var sessionEpoch = 0L
    /**
     * The smallest number no row on the page uses: someone new after a merge is "第 2 个人" again,
     * not "第 3 个人" while only one other person is shown (user 2026-11-29).
     */
    private fun freeOrdinal(): Int {
        val used = speakers.mapTo(HashSet()) { it.ordinal }
        var n = 1
        while (n in used) n++
        return n
    }
    private val firstPartialAt = HashMap<Long, Long>()
    /** Unfinished sentences: what of each is on screen (see [StableText]). */
    private val stable = HashMap<Long, StableText>()
    private val muteCheck = object : Runnable {
        override fun run() {
            // The phone's own sound is silent whenever nothing plays; that is not a muted microphone.
            micMuted = source == CaptionSource.Mic && status == Status.Listening && SystemClock.elapsedRealtime() - lastLoudAt > 15_000
            main.postDelayed(this, 5_000)
        }
    }


    private fun speakerModelFile(): File? =
        File(ModelStorage.getModelDir(app, BuiltinModelCatalog.SPEAKER_MODEL), BuiltinModelCatalog.SPEAKER_MODEL_FILE)
            .takeIf { it.isFile && it.length() > 0 }

    fun start() {
        if (status == Status.Starting || status == Status.Listening) return
        if (source == CaptionSource.Playback && CaptionCapture.projection == null) {
            // The phone's sound needs the system's yes first (every time on Android 14+).
            status = Status.Starting
            message = "在系统的确认框里点「开始」"
            awaitingGrant = true
            CaptionCapture.request(app) { granted ->
                awaitingGrant = false
                if (status != Status.Starting) {
                    // Closed meanwhile: a late yes must not leave the capture running with nobody listening.
                    if (granted && status == Status.Idle) CaptionCapture.stop(app)
                    return@request // closed or paused meanwhile
                }
                status = Status.Paused
                if (!granted) { source = CaptionSource.Mic; FileLogger.i(TAG, "capture refused, back to mic") }
                start()
            }
            return
        }
        status = Status.Starting
        message = "正在加载语音模型…"
        micMuted = false
        lastLoudAt = SystemClock.elapsedRealtime()
        val epoch = ++sessionEpoch
        val withSpeakers = separateSpeakers
        io.execute {
            val result = runCatching {
                val chosen = language
                val mode = captionMode(chosen)
                val picked = chosenModel(chosen) == mode
                // 手动还是自动都记下来（他要自己试，这是调度表的实测证据之一）。
                runCatching {
                    val manager = AsrModelManager(app)
                    FileLogger.i(TAG, "route caption lang=${chosen.id} mode=$mode ${if (picked) "manual" else "auto"} " +
                        "qwen=${manager.manualQwen(com.kingzcheung.xime.speech.SpeechScenario.CAPTION) ?: "auto"}")
                }
                main.post {
                    // Chinese: SenseVoice corrects; English: it is the model; Japanese never uses it. A model
                    // the reader picked is never second-guessed with a download offer.
                    refinementReady = picked || chosen == CaptionLanguage.JAPANESE || usesSenseVoice(mode)
                    // Only Chinese has a streaming model to offer; the others re-read the sentence instead.
                    streamingReady = picked || chosen != CaptionLanguage.CHINESE || mode != SpeechModelCatalog.SENSEVOICE
                }
                val speakerPath = if (withSpeakers) speakerModelFile()?.absolutePath.orEmpty() else ""
                check(client.bind()) { "无法连接语音服务" }
                client.setCorrection(correctionDir(chosen)?.absolutePath.orEmpty())
                check(client.start(mode, speakerPath, sessionListener(epoch), chosen.id)) {
                    if (client.isHeld()) HELD_FOR_DICTATION else "语音模型启动失败" }
                client.setPeopleCount(people)
                // Closed or paused while the model loaded: the page already stopped the recorder, so
                // a microphone opened now would stay on with nobody to close it.
                val grant = if (source == CaptionSource.Playback) checkNotNull(CaptionCapture.projection) { "系统停掉了抓${deviceWord(app)}声音，点「重新开始」再开" } else null
                check(startUnlessStale({ epoch == sessionEpoch }, { recorder.start(grant) }, recorder::stop)) {
                    if (grant != null) "抓${deviceWord(app)}声音启动失败" else "麦克风启动失败" }
            }
            main.post {
                if (epoch != sessionEpoch) return@post
                result.onSuccess {
                    status = Status.Listening
                    message = ""
                    sessionStartedAt = System.currentTimeMillis()
                    main.removeCallbacks(muteCheck); main.postDelayed(muteCheck, 5_000)
                    main.removeCallbacks(diagnostics); main.postDelayed(diagnostics, 5_000)
                    recordingCallback?.let { callback -> audioManager.registerAudioRecordingCallback(callback, main) }
                    // The service now drops every late result of the sessions before this one; a moment for the
                    // ones already on their way, then their unfinished lines go.
                    main.postDelayed({ dropUnfinished(before = epoch) }, ORPHAN_GRACE_MS)
                    FileLogger.i(TAG, "session started speakers=${separateSpeakers && speakerModelReady} source=$source")
                }.onFailure { if (it.message == HELD_FOR_DICTATION) hold() else fail(it.message ?: "字幕启动失败") }
            }
        }
    }

    /**
     * Lines of an ended session that never got their final words. A restart (language, model, 区分说话人,
     * 几个人, source, pause and go on, dictation in between) makes the service drop the old session's late
     * results, so such a line would stay on the page for good as a grey, never-checked streaming guess,
     * e.g. the Chinese session's last half-sentence above the Japanese captions (user 2026-12-14:
     * 「新开的识别总是有奇怪的东西残留」). Finished lines and replies are never touched.
     */
    private fun dropUnfinished(before: Long) {
        val orphans = segments.filter { !it.confirmed && it.id > 0 && it.id / SESSION_STRIDE < before }
        if (orphans.isEmpty()) return
        for (line in orphans) {
            segments.remove(line); transcript.remove(line.id); stable.remove(line.id); firstPartialAt.remove(line.id)
            deleted += line.id
        }
        FileLogger.i(TAG, "dropped ${orphans.size} unfinished line(s) of ended sessions")
    }

    private fun fail(message: String) {
        if (status == Status.Idle) return
        recorder.stop()
        stopDiagnostics()
        io.execute { client.cancel() }
        status = Status.Error
        this.message = message
        main.removeCallbacks(muteCheck)
        FileLogger.w(TAG, "session failed: $message")
    }

    /**
     * Keyboard dictation has the engine: let go of the microphone and wait. Nothing is cancelled on
     * the service side, which already ended this session and will call [onHold] false when done.
     */
    private fun hold() {
        if (status == Status.Idle || status == Status.Paused) return
        ++sessionEpoch
        recorder.stop()
        stopDiagnostics()
        main.removeCallbacks(muteCheck)
        status = Status.Held
        message = "键盘语音在用，说完字幕自动继续"
        FileLogger.i(TAG, "held for dictation")
    }

    override fun onHold(held: Boolean) {
        main.post {
            if (held) hold()
            else if (status == Status.Held) { status = Status.Paused; start() }
        }
    }

    fun pause() {
        if (status == Status.Held) {
            // The user paused while waiting: stay paused after dictation instead of restarting.
            io.execute { client.cancel() }
            status = Status.Paused
            message = ""
            return
        }
        if (status != Status.Listening && status != Status.Starting) return
        // Still waiting on the system's capture dialog: nothing runs yet; its answer finds the page paused.
        if (awaitingGrant) { status = Status.Paused; message = ""; return }
        ++sessionEpoch
        recorder.stop()
        stopDiagnostics()
        io.execute { client.stop() }
        status = Status.Paused
        message = ""
        main.removeCallbacks(muteCheck)
    }

    fun resume() = start()

    fun exit() {
        if (CaptionAutoSave.isOn(app)) saveTranscript()
        ++sessionEpoch
        recorder.stop()
        stopDiagnostics()
        main.removeCallbacks(muteCheck)
        status = Status.Idle
        releaseCapture()
        io.execute { client.cancel(); client.resetSpeakers(); client.unbind() }
        scope.cancel()
    }

    /**
     * Every restart (pause, background, speaker-model download) numbers its segments from 1 again.
     * Lines are keyed by session too, so a new "segment 1" can never overwrite or re-label an old one.
     */
    private fun sessionListener(epoch: Long) = object : CaptionInferenceClient.Listener {
        private fun key(id: Long) = epoch * SESSION_STRIDE + id
        override fun onSegment(id: Long, text: String, startMs: Long, endMs: Long, boundary: Int, confirmed: Boolean, event: String) =
            this@CaptionController.onSegment(key(id), text, startMs, endMs, boundary, confirmed, event)
        override fun onSpeaker(id: Long, speakerId: Int, confident: Boolean) =
            this@CaptionController.onSpeaker(key(id), speakerId, confident)
        override fun onError(message: String) = this@CaptionController.onError(message)
        override fun onLost() = this@CaptionController.onLost()
        override fun onHold(held: Boolean) = this@CaptionController.onHold(held)
    }

    // ---- callbacks (binder threads) ----
    override fun onSegment(id: Long, text: String, startMs: Long, endMs: Long, boundary: Int, confirmed: Boolean, event: String) {
        val now = SystemClock.elapsedRealtime()
        main.post {
            if (id in deleted) return@post
            // 「朗读」 plays through the speaker and the microphone hears it. A sentence begun while the phone
            // reads aloud is kept (someone may answer over it, e.g. 「对，三号窗口」); only if its final words
            // are the read-aloud words themselves is it dropped as the phone's own voice.
            if (transcript[id] == null && (ttsSpeaking || SystemClock.elapsedRealtime() - ttsEndedAt < TTS_ECHO_MS)) heardWhileSpeaking += id
            if (event == CaptionCorrector.EVENT) { applyCorrection(id, text); return@post }
            if (transcript[id]?.confirmed == true) return@post
            // While the sentence is being said only words two readings agree on are shown, and only added
            // at the end; the final replaces it once (user 12-01: 「一句话被反复修改了11次」).
            val shown = if (confirmed) { stable.remove(id); text } else stable.getOrPut(id) { StableText() }.partial(text)
            val line = transcript.update(id, shown, startMs, endMs, boundary, confirmed, event) ?: return@post
            if (confirmed && heardWhileSpeaking.remove(id) && com.kingzcheung.xime.speech.caption.isReadAloudEcho(text, spokenText)) {
                transcript.remove(id); deleted += id
                segments.firstOrNull { it.id == id }?.let { segments.remove(it) }
                return@post
            }
            // Placed by when it was said (session time), not when its text arrived: split pieces of an
            // earlier sentence come after SenseVoice and must not land behind the next sentence.
            val ui = segments.firstOrNull { it.id == id } ?: SegmentUi(id, sessionStartedAt + startMs).also {
                // The speaker label may arrive before the first text of a short sentence.
                line.speakerId?.let { speaker -> ensureSpeaker(speaker); it.speakerId = speaker; it.confident = line.confident }
                segments.add(insertionIndex(segments, it.wallMs), it)
            }
            if (text.isNotEmpty()) lastTextAt = now
            if (shown.isNotEmpty() && firstPartialAt.put(id, now) == null) FileLogger.i(TAG, "seg=$id firstTextMs=${now - startAtElapsed()}")
            ui.text = displayText(line)
            ui.event = event
            ui.confirmed = confirmed
            if (endMs > startMs) ui.durationMs = endMs - startMs
            if (confirmed) {
                FileLogger.i(TAG, "seg=$id final len=${text.length} event=$event durMs=${endMs - startMs}")
                // Nothing to read: a short empty segment disappears, a long one shows the marker.
                if (ui.text.isEmpty()) { segments.remove(ui); transcript.remove(id) } else { scheduleSave(); alertIfNamed(ui) }
            }
            trimHistory()
        }
    }

    /** 「二次校正」改了这句：只换一次字，读者已经手改过的句子不动。 */
    private fun applyCorrection(id: Long, text: String) {
        val line = transcript[id] ?: return
        val ui = segments.firstOrNull { it.id == id } ?: return
        if (!line.confirmed || ui.edited || !transcript.correct(id, text)) return
        ui.text = displayText(line)
        ui.translation = null
        FileLogger.i(TAG, "seg=$id corrected len=${text.length}")
        scheduleSave()
    }

    override fun onSpeaker(id: Long, speakerId: Int, confident: Boolean) {
        main.post {
            // A provisional label (sentence still being spoken) never overrides a final one.
            val known = transcript[id]
            if (!confident && known?.speakerId != null && known.confident) return@post
            transcript.assign(id, speakerId, confident)
            val ui = segments.firstOrNull { it.id == id } ?: return@post
            ensureSpeaker(speakerId)
            val before = ui.speakerId
            ui.speakerId = speakerId
            ui.confident = confident
            // A voice merged away by the re-check leaves no sentences: drop its empty lane. The voice it
            // joined takes the earlier number, so a merge never leaves "第 2 个人" alone with "第 1 个人"
            // gone (user 2026-11-29).
            if (before != null && before != speakerId && before in 1 until SELF_SPEAKER && segments.none { it.speakerId == before }) {
                val gone = speakers.firstOrNull { it.id == before && !it.named }
                if (gone != null) {
                    speakers.remove(gone)
                    val into = speakers.firstOrNull { it.id == speakerId }
                    if (confident && into != null && into.id in 1 until SELF_SPEAKER && !into.named && gone.ordinal < into.ordinal) into.renumber(gone.ordinal)
                }
            }
            FileLogger.i(TAG, "seg=$id speaker=$speakerId confident=$confident")
        }
    }

    override fun onError(message: String) { main.post { this.message = message } }

    override fun onLost() { main.post { fail("语音服务中断了，点“重新开始”") } }

    private fun stopDiagnostics() {
        main.removeCallbacks(diagnostics)
        recordingCallback?.let { callback -> runCatching { audioManager.unregisterAudioRecordingCallback(callback) } }
        micTaken = false
    }

    private fun startAtElapsed(): Long = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - sessionStartedAt)

    private fun displayText(line: CaptionTranscript.Entry): String {
        if (line.text.isNotEmpty() && !isNoise(line.text)) return line.text
        if (!line.confirmed) return ""
        return when {
            line.event.equals("BGM", ignoreCase = true) -> "（电视声）"
            line.event.equals("Laughter", ignoreCase = true) -> "（笑）"
            line.endMs - line.startMs >= 1000 -> "（机器没听清）"
            else -> ""
        }
    }

    /** "I." / "嗯." style hallucinations on room noise: at most one letter and no CJK text. */
    private fun isNoise(text: String): Boolean {
        val letters = text.filter { it.isLetterOrDigit() }
        return letters.length <= 1 && letters.none { it.code > 0x2e80 }
    }

    /** Names of the people whose voices are remembered on this phone (written by the :asr process). */
    private val knownNames = HashMap<Int, String>().apply { KnownVoices.list(app).forEach { put(it.id, it.name) } }

    private fun ensureSpeaker(id: Int): SpeakerUi =
        speakers.firstOrNull { it.id == id } ?: SpeakerUi(id, if (id <= SINGLE_SPEAKER) 0 else freeOrdinal()).also { speaker ->
            knownNames[id]?.let { speaker.name = it; speaker.named = true }
            speakers.add(speaker)
        }

    fun isRemembered(speakerId: Int) = KnownVoices.isKnown(speakerId)

    private fun trimHistory() {
        while (segments.size > MAX_LINES) {
            val old = segments.removeAt(0); transcript.remove(old.id); stable.remove(old.id); firstPartialAt.remove(old.id)
            addLine(archived, old)
        }
    }

    // ---- user actions ----
    /**
     * Names a voice. With [remember] the name and voiceprint are kept on this phone, so later sessions
     * recognise the person by name from their first words; the row moves to the remembered id.
     */
    fun rename(speakerId: Int, name: String, remember: Boolean = false) {
        val speaker = ensureSpeaker(speakerId)
        speaker.name = name
        speaker.named = true
        speaker.ignored = false
        io.execute {
            client.setSpeakerNamed(speakerId, true); client.setSpeakerIgnored(speakerId, false)
            if (!remember) return@execute
            val id = client.rememberSpeaker(speakerId, name)
            main.post {
                if (id <= 0) { message = "语音样本不足，请在对方继续说话后重试"; return@post }
                knownNames[id] = name
                if (id != speakerId) {
                    transcript.mergeSpeakers(speakerId, id)
                    for (segment in segments) if (segment.speakerId == speakerId) { segment.speakerId = id; segment.confident = true }
                    speakers.removeAll { it.id == speakerId }
                }
                ensureSpeaker(id).let { it.name = name; it.named = true }
            }
        }
    }

    /** Stops recognising a remembered person; their voiceprint is deleted from the phone. */
    fun forgetVoice(speakerId: Int) {
        if (!KnownVoices.isKnown(speakerId)) return
        knownNames.remove(speakerId)
        io.execute { client.forgetSpeaker(speakerId) }
    }

    // ---- this session's transcript file ----
    // One file per session (opening the page until 退出), rewritten in place as lines arrive, so
    // tapping 保存 again never adds another file (user 2026-10-27: every tap made a new one).
    private fun newSessionName() = "字幕_" + java.text.SimpleDateFormat("yyyy-MM-dd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date()) + ".txt"
    private var sessionName = newSessionName()
    /** Lines that scrolled out of [segments] (kept to [MAX_LINES]), already written out. */
    private val archived = TranscriptBuilder()
    private var savedUri: android.net.Uri? = null
    /** Where the file is, once written ("下载/NoIME字幕/…"). */
    var savedWhere by mutableStateOf<String?>(null); private set
    private val autoSave = Runnable { writeTranscript() }

    // Like Google Live Transcribe, saved captions are kept for 3 days and then removed (setting
    // 「字幕只保留 3 天」, on by default). Only this app's own files in 下载/CyIME字幕 are touched.
    init { if (CaptionAutoSave.keepsThreeDays(app)) io.execute { pruneOldCaptions() } }

    private fun pruneOldCaptions() {
        val cutoff = System.currentTimeMillis() - CaptionAutoSave.KEEP_MS
        var removed = 0
        for (old in savedCaptions().filter { it.modifiedMs < cutoff }) {
            val gone = runCatching {
                old.file?.delete() ?: (app.contentResolver.delete(checkNotNull(old.uri), null, null) > 0)
            }.getOrDefault(false)
            if (gone) removed++
        }
        if (removed > 0) FileLogger.i(TAG, "removed $removed caption files older than 3 days")
    }

    /**
     * Lines containing [query] in this session and in the saved captions, newest file first; each hit
     * names its file (null = this session). The current session's own file is not searched twice.
     */
    internal fun search(query: String, limit: Int = 200): List<Pair<SavedCaption?, String>> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val hits = ArrayList<Pair<SavedCaption?, String>>()
        for (line in transcriptText().lineSequence()) if (line.contains(q, ignoreCase = true)) hits += null to line
        for (saved in savedCaptions()) {
            if (saved.name == sessionName) continue
            for (line in readSaved(saved).lineSequence()) {
                if (line.contains(q, ignoreCase = true)) hits += saved to line
                if (hits.size >= limit) return hits
            }
        }
        return hits
    }

    /**
     * Adds one sentence to [out]. Lines without a told-apart speaker (区分说话人 off: the one
     * 「说话的人」, or not yet placed while it is off) are words only; see [TranscriptBuilder].
     */
    private fun addLine(out: TranscriptBuilder, line: SegmentUi) {
        if (line.text.isEmpty() || speakers.any { it.id == line.speakerId && it.ignored }) return
        val id = line.speakerId
        val name = speakers.firstOrNull { it.id == id }?.name
        when {
            id == REPLY_SPEAKER -> out.addReply(name ?: "我（写）", line.text)
            id == SINGLE_SPEAKER || (id == null && !separateSpeakers) -> out.add(null, line.wallMs, line.wallMs + line.durationMs, line.text)
            // 区分说话人 on, voice not known yet: named like before.
            else -> out.add(name ?: "说话的人", line.wallMs, line.wallMs + line.durationMs, line.text)
        }
    }

    private fun textOfLines(lines: List<SegmentUi>, start: TranscriptBuilder = TranscriptBuilder()): String {
        for (line in lines) addLine(start, line)
        return start.toString()
    }

    /** The whole session as text, oldest first: 「名字  时间  话」 per line, or only the words without 区分说话人. */
    fun transcriptText(): String = textOfLines(segments, archived.copy())

    private fun scheduleSave() {
        if (!CaptionAutoSave.isOn(app)) return
        main.removeCallbacks(autoSave)
        main.postDelayed(autoSave, AUTO_SAVE_DELAY_MS)
    }

    /** Writes the file now (creating it the first time); returns where it is, or null when there is nothing yet. */
    fun saveTranscript(): String? {
        main.removeCallbacks(autoSave)
        return writeTranscript()
    }

    private fun writeTranscript(): String? {
        val text = transcriptText()
        if (text.isEmpty()) return null
        val bytes = text.toByteArray()
        fun write(): String = if (AndroidPlatform.mediaStoreDownloads) {
            val uri = savedUri ?: checkNotNull(app.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, sessionName)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/" + SAVE_FOLDER)
                })).also { savedUri = it }
            // "wt": replace the contents, the same file every time.
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            "下载/$SAVE_FOLDER/$sessionName"
        } else {
            // Android 9 has no Downloads collection without storage permission: keep it in the app's own folder.
            val dir = java.io.File(checkNotNull(app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)), SAVE_FOLDER).apply { mkdirs() }
            java.io.File(dir, sessionName).writeBytes(bytes)
            java.io.File(dir, sessionName).absolutePath
        }
        return runCatching { write() }
            // Deleted by the user meanwhile: start the file again under the same name.
            .recoverCatching { savedUri = null; write() }
            .onFailure { FileLogger.e(TAG, "save transcript failed", it) }.getOrNull()
            ?.also { savedWhere = it }
    }

    /**
     * 「开始新一段」 (a long pull on the captions): what was said so far is saved and cleared, and a new
     * file starts; listening goes on and the people stay known. The sentence still being spoken stays.
     */
    fun newSegment() {
        if (CaptionAutoSave.isOn(app)) saveTranscript()
        for (line in segments.filter { it.confirmed }) { segments.remove(line); transcript.remove(line.id) }
        // Only the sentence of the running session is still being spoken; anything older is left over.
        if (status == Status.Listening) dropUnfinished(before = sessionEpoch)
        archived.clear()
        savedUri = null
        savedWhere = null
        sessionName = newSessionName()
    }

    /** Earlier caption files in 下载/CyIME字幕, newest first. */
    internal fun savedCaptions(): List<SavedCaption> = runCatching {
        if (AndroidPlatform.mediaStoreDownloads) {
            val out = ArrayList<SavedCaption>()
            val columns = arrayOf(android.provider.MediaStore.Downloads._ID, android.provider.MediaStore.Downloads.DISPLAY_NAME,
                android.provider.MediaStore.Downloads.DATE_MODIFIED, android.provider.MediaStore.Downloads.SIZE)
            app.contentResolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, columns,
                "${android.provider.MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(android.os.Environment.DIRECTORY_DOWNLOADS + "/" + SAVE_FOLDER + "/"),
                "${android.provider.MediaStore.Downloads.DATE_MODIFIED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
                    out += SavedCaption(c.getString(1), c.getLong(2) * 1000, c.getLong(3), uri, null)
                }
            }
            out
        } else {
            val dir = java.io.File(checkNotNull(app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)), SAVE_FOLDER)
            (dir.listFiles() ?: emptyArray()).sortedByDescending { it.lastModified() }
                .map { SavedCaption(it.name, it.lastModified(), it.length(), null, it) }
        }
    }.onFailure { FileLogger.e(TAG, "list saved captions failed", it) }.getOrDefault(emptyList())

    internal fun readSaved(saved: SavedCaption): String = runCatching {
        saved.file?.readText() ?: checkNotNull(app.contentResolver.openInputStream(checkNotNull(saved.uri))).use { it.readBytes().decodeToString() }
    }.getOrDefault("")

    /** Buzzes when a finished line from someone else calls the holder by name (「有人叫我名字时振动」). */
    private fun alertIfNamed(line: SegmentUi) {
        if (!CaptionNameAlert.isOn(app)) return
        if (line.speakerId == SELF_SPEAKER || line.speakerId == REPLY_SPEAKER) return
        if (!callsName(line.text, CaptionNameAlert.names(app))) return
        FileLogger.i(TAG, "name heard seg=${line.id}")
        val vibrator = if (AndroidPlatform.vibratorManager)
            (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
            else @Suppress("DEPRECATION") app.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
        runCatching {
            vibrator.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 400), -1))
        }
    }

    /** Puts the whole session on the clipboard; false when there is nothing yet. */
    fun copyAll(): Boolean {
        val text = transcriptText()
        if (text.isEmpty()) return false
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("字幕", text))
        return true
    }

    /** "That voice is this person": the picked speaker keeps its name, the other row disappears. */
    fun mergeInto(from: Int, into: Int) {
        if (from == into) return
        transcript.mergeSpeakers(from, into)
        for (segment in segments) if (segment.speakerId == from) { segment.speakerId = into; segment.confident = true }
        val gone = speakers.firstOrNull { it.id == from }
        speakers.removeAll { it.id == from }
        // Same rule as the automatic merge: the person who stays takes the earlier number.
        val kept = speakers.firstOrNull { it.id == into }
        if (gone != null && kept != null && kept.id in 1 until SELF_SPEAKER && !kept.named && gone.ordinal in 1 until kept.ordinal) kept.renumber(gone.ordinal)
        if (onlySpeaker == from) onlySpeaker = into
        io.execute { client.mergeSpeakers(from, into) }
    }

    /** "这是我": the holder's voice. Remembered on this phone; call captions leave it out from now on. */
    fun markSelf(speakerId: Int) {
        if (speakerId != SELF_SPEAKER) {
            transcript.mergeSpeakers(speakerId, SELF_SPEAKER)
            for (segment in segments) if (segment.speakerId == speakerId) { segment.speakerId = SELF_SPEAKER; segment.confident = true }
            speakers.removeAll { it.id == speakerId }
        }
        ensureSpeaker(SELF_SPEAKER)
        io.execute { client.markSelf(speakerId) }
    }

    fun forgetSelf() {
        speakers.firstOrNull { it.id == SELF_SPEAKER }?.let { it.name = "第 ${it.ordinal} 个人" }
        io.execute { client.forgetSelf() }
    }

    fun markTelevision(speakerId: Int) {
        val speaker = ensureSpeaker(speakerId)
        speaker.ignored = true
        speaker.name = "电视"
        io.execute { client.setSpeakerIgnored(speakerId, true) }
    }

    fun reassign(segmentId: Long, speakerId: Int) {
        if (!transcript.reassign(segmentId, speakerId)) return
        segments.firstOrNull { it.id == segmentId }?.let { it.speakerId = speakerId; it.confident = true }
        ensureSpeaker(speakerId)
        // Only the running session's labeler knows this sentence's voiceprint.
        val raw = segmentId - sessionEpoch * SESSION_STRIDE
        if (raw in 1 until SESSION_STRIDE) io.execute { client.reassignSegment(raw, speakerId) }
    }

    fun addReply(text: String) {
        if (text.isBlank()) return
        ensureSpeaker(REPLY_SPEAKER)
        val id = -(System.currentTimeMillis())
        val line = SegmentUi(id, System.currentTimeMillis())
        line.text = text.trim(); line.confirmed = true; line.speakerId = REPLY_SPEAKER
        line.reveal.showAll()
        segments.add(line)
        trimHistory()
    }

    // ---- what the reader does with the lines (点一句 / 长按 / 多选 / 人物卡) ----

    /** A short note for the page to show once (toast), e.g. why 朗读 or 翻译 did not work; the page clears it. */
    var notice by mutableStateOf("")

    /** Lines the reader deleted: a late result for one of them must not bring it back. */
    private val deleted = HashSet<Long>()

    /** 「只看这个人」: only this speaker's lines are shown; null = everyone. */
    var onlySpeaker by mutableStateOf<Int?>(null); private set
    fun showOnly(speakerId: Int?) { onlySpeaker = speakerId }
    /** Whether a line is on the page under the 「只看这个人」 filter. */
    fun shows(line: SegmentUi): Boolean = onlySpeaker.let { it == null || line.speakerId == it }

    fun linesOf(ids: Collection<Long>): List<SegmentUi> {
        val wanted = ids.toHashSet()
        return segments.filter { it.id in wanted }
    }

    /** The words alone (one message), or one line per sentence with who and when (several messages). */
    fun textOf(ids: Collection<Long>, withNames: Boolean): String {
        val lines = linesOf(ids)
        return if (withNames) textOfLines(lines).trimEnd('\n') else lines.joinToString("") { it.text }
    }

    fun copy(text: String): Boolean {
        if (text.isEmpty()) return false
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("字幕", text))
        return true
    }

    /** Everything one person said, with times (人物卡 「复制这个人说的全部」). */
    fun textOfSpeaker(speakerId: Int): String = textOfLines(segments.filter { it.speakerId == speakerId }).trimEnd('\n')

    /**
     * 「改字」: the words of a message become [text]. A message may hold several recognised sentences;
     * the first takes the new words and the others go. A sentence still being spoken is not edited.
     */
    fun editText(ids: List<Long>, text: String): Boolean {
        val lines = linesOf(ids)
        val first = lines.firstOrNull() ?: return false
        if (lines.any { !it.confirmed }) return false
        val words = text.trim()
        if (words.isEmpty()) { delete(ids); return true }
        if (words == lines.joinToString("") { it.text }) return true
        first.text = words; first.reveal.showAll(); first.edited = true; first.translation = null
        transcript.edit(first.id, words)
        for (line in lines.drop(1)) { segments.remove(line); transcript.remove(line.id); deleted += line.id }
        scheduleSave()
        return true
    }

    /**
     * 「拆成两句」 at [at] in [text]: the words before stay, the rest becomes its own message by the same
     * person, right after it; returns the new line's id so the page can ask who said it.
     */
    fun splitAt(ids: List<Long>, text: String, at: Int): Long? {
        val head = text.substring(0, at.coerceIn(0, text.length)).trim()
        val tail = text.substring(at.coerceIn(0, text.length)).trim()
        if (head.isEmpty() || tail.isEmpty()) return null
        val lines = linesOf(ids)
        val first = lines.firstOrNull() ?: return null
        val last = lines.last()
        if (!editText(ids, head)) return null
        val id = -System.nanoTime().coerceAtLeast(1L)
        val line = SegmentUi(id, last.wallMs + 1)
        line.text = tail; line.reveal.showAll(); line.confirmed = true; line.edited = true; line.startsMessage = true
        line.speakerId = first.speakerId; line.confident = true
        transcript.add(id, tail, 0L, 0L, first.speakerId)
        segments.add(segments.indexOf(first) + 1, line)
        scheduleSave()
        return id
    }

    /**
     * 「并到上一句」: a sentence cut in two joins the message before it. It takes that speaker (and
     * teaches the voice model so, like 「是谁说的」); the joined words show as one message.
     */
    fun joinWithPrevious(ids: List<Long>): Boolean {
        val lines = linesOf(ids)
        val first = lines.firstOrNull() ?: return false
        if (lines.any { !it.confirmed }) return false
        val previous = segments.subList(0, segments.indexOf(first)).lastOrNull { it.text.isNotEmpty() && it.confirmed &&
            it.speakerId != REPLY_SPEAKER && shows(it) && speakers.none { s -> s.id == it.speakerId && s.ignored } } ?: return false
        previous.speakerId?.let { who -> for (line in lines) if (line.speakerId != who) reassign(line.id, who) }
        val joined = previous.text + lines.joinToString("") { it.text }
        previous.text = joined; previous.reveal.showAll(); previous.edited = true; previous.translation = null
        transcript.edit(previous.id, joined)
        for (line in lines) { segments.remove(line); transcript.remove(line.id); deleted += line.id }
        scheduleSave()
        return true
    }

    /** 「删除」: returns how to put the lines back (「撤销」), or null when nothing was removed. */
    fun delete(ids: Collection<Long>): (() -> Unit)? {
        val gone = linesOf(ids).filter { it.confirmed }.map { segments.indexOf(it) to it }
        if (gone.isEmpty()) return null
        val entries = gone.mapNotNull { (_, line) -> transcript[line.id] }
        for ((_, line) in gone) { segments.remove(line); transcript.remove(line.id); deleted += line.id }
        scheduleSave()
        return {
            for ((index, line) in gone.sortedBy { (at, _) -> at }) {
                if (segments.any { it.id == line.id }) continue
                segments.add(index.coerceIn(0, segments.size), line)
                deleted -= line.id
            }
            entries.forEach { transcript.restore(it) }
            scheduleSave()
        }
    }

    /** 「改成某人」 for several messages at once. */
    fun reassignAll(ids: Collection<Long>, speakerId: Int) { for (line in linesOf(ids)) reassign(line.id, speakerId) }

    // 「朗读」: the phone's own text-to-speech, started on first use and shut with the page.
    private var tts: android.speech.tts.TextToSpeech? = null
    private var ttsReady = false
    private var ttsPending: String? = null
    @Volatile private var ttsSpeaking = false
    @Volatile private var ttsEndedAt = 0L
    /** What the phone last read aloud, and the sentences that began while it did. */
    private var spokenText = ""
    private val heardWhileSpeaking = HashSet<Long>()
    /** The phone is reading aloud (shown with a 「停止」 button). */
    var speaking by mutableStateOf(false); private set
    fun stopSpeaking() { tts?.stop(); speaking = false; ttsSpeaking = false; ttsEndedAt = SystemClock.elapsedRealtime() }
    fun speak(text: String) {
        if (text.isBlank()) return
        val engine = tts
        if (engine != null && ttsReady) { say(engine, text); return }
        ttsPending = text
        if (engine != null) return
        tts = android.speech.tts.TextToSpeech(app) { status ->
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { ttsSpeaking = true; main.post { speaking = true } }
                override fun onDone(utteranceId: String?) = ended()
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = ended()
                override fun onStop(utteranceId: String?, interrupted: Boolean) = ended()
                private fun ended() { ttsSpeaking = false; ttsEndedAt = SystemClock.elapsedRealtime(); main.post { speaking = false } }
            })
            main.post {
                ttsReady = status == android.speech.tts.TextToSpeech.SUCCESS
                if (!ttsReady) {
                    notice = "这部${deviceWord(app)}没有可用的朗读（文字转语音），可以在系统设置里装一个"
                    ttsPending = null; tts?.shutdown(); tts = null
                    return@post
                }
                val pending = ttsPending
                ttsPending = null
                tts?.let { if (pending != null) say(it, pending) }
            }
        }
    }

    private fun say(engine: android.speech.tts.TextToSpeech, text: String) {
        spokenText = text
        val chinese = text.any { it in '\u4e00'..'\u9fff' }
        runCatching { engine.setLanguage(if (chinese) java.util.Locale.SIMPLIFIED_CHINESE else java.util.Locale.US) }
        engine.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "caption")
    }

    /**
     * 「翻译」: Chinese ↔ English with the offline translation models (same as the translate bar); the
     * result shows under the words. Returns a reason when it cannot (e.g. model not downloaded yet,
     * in which case the download starts).
     */
    fun translate(ids: List<Long>): String? {
        val lines = linesOf(ids)
        val first = lines.firstOrNull() ?: return null
        val text = lines.joinToString("") { it.text }
        val chinese = text.any { it in '\u4e00'..'\u9fff' }
        val (from, to) = if (chinese) "zh" to "en" else "en" to "zh"
        val translation = com.kingzcheung.xime.translate.OfflineTranslation
        val status = translation.status(app, from, to)
        when (status.state) {
            com.kingzcheung.xime.plugin.core.lua.OfflineTranslateHostApi.STATE_UNSUPPORTED ->
                return "用不了离线翻译" + status.reason.let { if (it.isEmpty()) "" else "：$it" }
            com.kingzcheung.xime.plugin.core.lua.OfflineTranslateHostApi.STATE_MISSING -> {
                translation.download(app, from, to)
                return "正在下载离线翻译模型（${status.sizeMb} MB），下完再点「翻译」"
            }
            com.kingzcheung.xime.plugin.core.lua.OfflineTranslateHostApi.STATE_DOWNLOADING -> return "离线翻译模型正在下载（${status.progress}%）"
        }
        first.translation = "…"
        translation.translate(app, text, from, to, object : com.kingzcheung.xime.plugin.core.lua.OfflineTranslateListener {
            override fun onDone(text: String) { main.post { first.translation = text.trim() } }
            override fun onError(message: String) { main.post { first.translation = null; notice = "翻译没成功：$message" } }
        })
        return null
    }

    fun cycleFont() = chooseFont((fontLevel + 1) % FONT_SP.size)
    fun chooseFont(level: Int) { CaptionFontSize.set(app, level) }
    fun toggleTheme() { darkTheme = !darkTheme; prefs.edit().putBoolean("dark", darkTheme).apply() }

    /**
     * Captions always correct with SenseVoice when it is on disk (punctuation, CER 7.6 % vs 15 %),
     * whatever the keyboard's voice setting says; without it they fall back to the keyboard's own
     * model and the page offers the download.
     */
    private fun ready(mode: String) = runCatching { AsrModelManager(app).selection(mode, null).ready }.getOrDefault(false)
    private fun senseVoiceReady() = ready(SpeechModelCatalog.SENSEVOICE)

    /**
     * The model a caption language needs that is not on the phone yet, with its download size;
     * null when the language is ready. Japanese: ReazonSpeech int8 (the fp32 is used if that is what
     * the keyboard already downloaded); English: SenseVoice in English.
     */
    fun missingModel(language: CaptionLanguage): Pair<String, String>? = when (language) {
        CaptionLanguage.CHINESE -> if (ready(SpeechModelCatalog.TWO_PASS) || ready(SpeechModelCatalog.SENSEVOICE) ||
            ready(SpeechModelCatalog.PARAFORMER)) null else SpeechModelCatalog.PARAFORMER to "226 MB"
        CaptionLanguage.JAPANESE -> if (ready(SpeechModelCatalog.ZIPFORMER_JA_INT8) || ready(SpeechModelCatalog.ZIPFORMER_JA)) null
            else SpeechModelCatalog.ZIPFORMER_JA_INT8 to "153 MB"
        CaptionLanguage.ENGLISH -> if (senseVoiceReady()) null else SpeechModelCatalog.SENSEVOICE to "228 MB"
    }

    // One state per language: picking English while Japanese downloads must not show Japanese's
    // progress, or its "done", on the English banner.
    private val languageDownloads = mutableStateMapOf<CaptionLanguage, ModelDownloadState>()
    fun languageDownload(language: CaptionLanguage): ModelDownloadState = languageDownloads[language] ?: ModelDownloadState.Idle

    /** Downloads what [language] needs in the app (model management's own downloader), then listens in it. */
    fun downloadLanguage(language: CaptionLanguage) {
        val (modelId, _) = missingModel(language) ?: return
        if (languageDownload(language) is ModelDownloadState.Downloading) return
        languageDownloads[language] = ModelDownloadState.Downloading(0f, 0, -1)
        scope.launch {
            ModelManager.downloadModel(app, modelId) { state ->
                main.post {
                    languageDownloads[language] = state
                    if (state is ModelDownloadState.Complete && language == this@CaptionController.language) { pause(); start() }
                }
            }
        }
    }

    /** A recognizer the reader can pick for one caption language; [megabytes] is the download when it is not on the phone. */
    class ModelChoice(val id: String, val label: String, val hint: String, val megabytes: Int)

    /**
     * What each language can be read with (user 2026-12-07: 「日语效果很差 无法选择模型」). English has
     * only SenseVoice, so it offers no choice.
     */
    fun modelChoices(language: CaptionLanguage): List<ModelChoice> = when (language) {
        CaptionLanguage.CHINESE -> listOf(
            ModelChoice(SpeechModelCatalog.TWO_PASS, "边说边出字，停顿后纠错", "Paraformer 先出字，SenseVoice 再改错字、加标点", 454),
            ModelChoice(SpeechModelCatalog.SENSEVOICE, "说完一句整句出字", "只用 SenseVoice：错字少，要等一句说完", 228),
            ModelChoice(SpeechModelCatalog.PARAFORMER, "只边说边出字", "只用 Paraformer：最快，不改错字、没有标点", 226))
        CaptionLanguage.JAPANESE -> listOf(
            ModelChoice(SpeechModelCatalog.ZIPFORMER_JA, "ReazonSpeech 原版", "日语专用，最准，加载慢一点", 586),
            ModelChoice(SpeechModelCatalog.ZIPFORMER_JA_INT8, "ReazonSpeech 轻量", "日语专用，压缩版，长句偶尔漏词", 153),
            ModelChoice(SpeechModelCatalog.SENSEVOICE, "SenseVoice 日语", "多语言模型，说完一句整句出字，带标点", 228))
        CaptionLanguage.ENGLISH -> emptyList()
    }

    fun modelReady(id: String) = if (id == SpeechModelCatalog.TWO_PASS) ready(SpeechModelCatalog.PARAFORMER) && ready(SpeechModelCatalog.SENSEVOICE) else ready(id)

    /** The recognizer [language] would be read with now, or null when it has none on the phone. */
    fun modelInUse(language: CaptionLanguage): String? = runCatching { captionMode(language) }.getOrNull()

    /** 小字：表里的实测数（错字率、速度），给他比较（他 12-14 22:47：「我必须自己试过 测试过才知道」）。 */
    fun modelNumbers(language: CaptionLanguage, id: String): String {
        val manager = AsrModelManager(app)
        return manager.planIdOfMode(id)?.let { manager.choiceNumbers(it, language.id) }.orEmpty()
    }

    /** 回到自动：按调度表和已下载的模型选。 */
    fun chooseAuto(language: CaptionLanguage) {
        chosenModels.remove(language)
        prefs.edit().remove(KEY_MODEL_PREFIX + language.id).apply()
        restartIfListening(language)
    }

    /** The reader's pick for [language], remembered per language; null = the automatic choice. */
    fun chosenModel(language: CaptionLanguage): String? = chosenModels[language]?.takeIf { id -> modelChoices(language).any { it.id == id } }
    private val chosenModels = mutableStateMapOf<CaptionLanguage, String>().apply {
        CaptionLanguage.entries.forEach { language -> prefs.getString(KEY_MODEL_PREFIX + language.id, null)?.let { put(language, it) } }
    }
    private val modelDownloads = mutableStateMapOf<String, ModelDownloadState>()
    fun modelDownload(id: String): ModelDownloadState = modelDownloads[id] ?: ModelDownloadState.Idle

    /** Picks [id] for [language]; one not on the phone is downloaded first (each of its parts), then used. */
    fun chooseModel(language: CaptionLanguage, id: String) {
        chosenModels[language] = id
        prefs.edit().putString(KEY_MODEL_PREFIX + language.id, id).apply()
        val parts = if (id == SpeechModelCatalog.TWO_PASS) listOf(SpeechModelCatalog.PARAFORMER, SpeechModelCatalog.SENSEVOICE) else listOf(id)
        val missing = parts.filterNot(::ready)
        if (missing.isEmpty()) { restartIfListening(language); return }
        if (modelDownload(id) is ModelDownloadState.Downloading) return
        modelDownloads[id] = ModelDownloadState.Downloading(0f, 0, -1)
        scope.launch {
            for (part in missing) {
                var last: ModelDownloadState = ModelDownloadState.Idle
                ModelManager.downloadModel(app, part) { state -> last = state; main.post { modelDownloads[id] = state } }
                if (last !is ModelDownloadState.Complete) return@launch
            }
            main.post { modelDownloads[id] = ModelDownloadState.Complete; if (chosenModel(language) == id) restartIfListening(language) }
        }
    }

    /**
     * 字幕再用千问精修：不再是开关（speech-arch-1214，用户选场景、不选步骤），调度器按这台手机算不算得过来定
     * （[AsrModelManager.captionRefinerDir]）；用的时候手机跟不上或发烫，[CaptionCorrector] 照旧只留原来的字。
     */
    private fun correctionDir(language: CaptionLanguage): java.io.File? = AsrModelManager(app).captionRefinerDir(language.id)

    private fun restartIfListening(language: CaptionLanguage) {
        if (language == this.language && (status == Status.Listening || status == Status.Starting)) { pause(); start() }
    }

    /**
     * The recognizer a session in [language] uses: the reader's pick when it is on the phone, else the automatic one.
     * 日语的自动选择查调度表（speech-arch-1214，和日语听写同一份短句实测），不再写死先用轻量版。
     */
    private fun captionMode(language: CaptionLanguage): String = chosenModel(language)?.takeIf { ready(it) } ?: when (language) {
        CaptionLanguage.JAPANESE -> AsrModelManager(app).plannedMode(InputLanguage.JAPANESE)?.takeIf { ready(it) }
            ?: error("日语字幕要先下载日语语音模型（153 MB）")
        CaptionLanguage.ENGLISH -> SpeechModelCatalog.SENSEVOICE.takeIf { ready(it) }
            ?: error("英语字幕要先下载 SenseVoice（228 MB）")
        CaptionLanguage.CHINESE -> chineseMode()
    }

    private fun chineseMode(): String {
        val manager = AsrModelManager(app)
        if (ready(SpeechModelCatalog.TWO_PASS)) return SpeechModelCatalog.TWO_PASS
        if (ready(SpeechModelCatalog.SENSEVOICE)) return SpeechModelCatalog.SENSEVOICE
        val keyboard = runCatching { manager.getSelectedModelId(InputLanguage.CHINESE) }.getOrNull()
        return listOfNotNull(keyboard, SpeechModelCatalog.PARAFORMER).firstOrNull { ready(it) }
            ?: error("还没有中文语音模型，请在 设置 → 语音转文本 里下载")
    }

    private fun usesSenseVoice(mode: String) = mode == SpeechModelCatalog.TWO_PASS || mode == SpeechModelCatalog.SENSEVOICE ||
        mode == SpeechModelCatalog.ZIPFORMER_TWO_PASS

    /** Whether the call-caption accessibility service is on; refreshed whenever the page comes back. */
    var callCaptionEnabled by mutableStateOf(true)
    fun refreshCallCaption() { callCaptionEnabled = CallCaptionService.isEnabled(app); floatOn = CaptionFloat.isOn(app) }
    /**
     * 「离开字幕页后继续显示」 (user 2026-12-01: 「也不支持后台字幕，明明都支持通话字幕了」): the 「后台浮窗」
     * setting, which was only in the plugin settings page, now also on the caption page itself.
     */
    var floatOn by mutableStateOf(CaptionFloat.isOn(app)); private set
    fun chooseFloat(on: Boolean) { CaptionFloat.setOn(app, on); floatOn = on }
    /** Leaving paused the captions and the page said once where to keep them going. */
    var toldAboutFloat = false
    /**
     * The "去开启通话字幕" card was closed with "不用了": it stays closed. Call captions need an
     * accessibility service, which some bank apps refuse to run beside; the page itself never needs it.
     */
    var callCaptionCardDismissed by mutableStateOf(prefs.getBoolean(KEY_CALL_CARD_DISMISSED, false)); private set
    fun dismissCallCaptionCard() {
        callCaptionCardDismissed = true
        prefs.edit().putBoolean(KEY_CALL_CARD_DISMISSED, true).apply()
    }

    /** SenseVoice is on disk (or the page has not checked yet). */
    var refinementReady by mutableStateOf(true); private set
    var refinementDownload by mutableStateOf<ModelDownloadState>(ModelDownloadState.Idle); private set

    /**
     * Paraformer is on disk: words appear while the person is still speaking. SenseVoice alone
     * waits for each pause and then drops a whole sentence at once, too fast for an elder to read.
     */
    var streamingReady by mutableStateOf(true); private set
    var streamingDownload by mutableStateOf<ModelDownloadState>(ModelDownloadState.Idle); private set

    fun downloadStreaming() {
        if (streamingDownload is ModelDownloadState.Downloading) return
        streamingDownload = ModelDownloadState.Downloading(0f, 0, -1)
        scope.launch {
            ModelManager.downloadModel(app, SpeechModelCatalog.PARAFORMER) { state ->
                main.post {
                    streamingDownload = state
                    if (state is ModelDownloadState.Complete && (status == Status.Listening || status == Status.Starting)) { pause(); start() }
                }
            }
        }
    }

    fun downloadRefinement() {
        if (refinementDownload is ModelDownloadState.Downloading) return
        refinementDownload = ModelDownloadState.Downloading(0f, 0, -1)
        scope.launch {
            ModelManager.downloadModel(app, SpeechModelCatalog.SENSEVOICE) { state ->
                main.post {
                    refinementDownload = state
                    if (state is ModelDownloadState.Complete && (status == Status.Listening || status == Status.Starting)) { pause(); start() }
                }
            }
        }
    }

    fun downloadSpeakerModel() {
        if (downloadState is ModelDownloadState.Downloading) return
        downloadState = ModelDownloadState.Downloading(0f, 0, -1)
        scope.launch {
            ModelManager.downloadModel(app, BuiltinModelCatalog.SPEAKER_MODEL) { state ->
                main.post {
                    downloadState = state
                    if (state is ModelDownloadState.Complete) {
                        speakerModelReady = speakerModelFile() != null
                        // The running session has no labeler yet; a restart attaches it.
                        if (speakerModelReady && separateSpeakers && (status == Status.Listening || status == Status.Starting)) { pause(); start() }
                    }
                }
            }
        }
    }

    fun release() {
        CaptionCapture.removeLostListener(captureLost)
        tts?.shutdown(); tts = null
        exit()
        io.shutdown()
    }

    companion object {
        private const val TAG = "Caption"
        private const val KEY_CALL_CARD_DISMISSED = "call_caption_card_dismissed"
        /** Start refused because keyboard dictation is on; not an error. */
        private const val HELD_FOR_DICTATION = "held-for-dictation"
        const val REPLY_SPEAKER = -1
        /** The phone holder's remembered voice (same id as the :asr tracker). */
        const val SELF_SPEAKER = com.kingzcheung.xime.speech.caption.SpeakerTracker.SELF
        /** Without a speaker model every line goes to this single unnamed speaker. */
        const val SINGLE_SPEAKER = 0
        /** Above every id a session uses, including pieces split at a change of voice (SPLIT_BASE = 2^40). */
        const val SESSION_STRIDE = 1_000_000_000_000_000L
        /** How long after a new session starts the old sessions' unfinished lines may still be finished. */
        private const val ORPHAN_GRACE_MS = 1_500L
        const val MAX_LINES = 400
        private const val AUTO_SAVE_DELAY_MS = 3_000L
        /** Phone's sound silent this long: the floating bar shrinks to a small pill. */
        private const val QUIET_MS = 4_000L
        private const val KEY_DISPLAY = "display"
        private const val KEY_SEPARATE_SPEAKERS = "separate_speakers"
        private const val KEY_MODEL_PREFIX = "model_"
        /** After 「朗读」 ends, the room echo and the last words still in the recognizer belong to the phone. */
        private const val TTS_ECHO_MS = 800L
        const val SAVE_FOLDER = "NoIME字幕"
        /** Choices of 「几个人在说话」 besides 「自动」. */
        const val PEOPLE_MAX = 6
        val FONT_SP = intArrayOf(16, 20, 24, 32, 44)
        val FONT_LABEL = arrayOf("小", "中", "大", "特大", "巨大")
        /** 特大, the size every page opened with before. */
        const val DEFAULT_FONT = 3
        private const val KEY_FONT = "font_size"
        /** Okabe-Ito colour-blind safe palette: orange, sky blue, bluish green, blue, vermillion, reddish purple, yellow, grey. */
        val PRESET_NAMES = listOf("这是我", "儿子", "女儿", "老伴", "孙子", "孙女", "医生", "邻居")
        /** Ready-made replies for a hard-of-hearing reader, by situation; one tap shows them to the other person. */
        val PHRASE_GROUPS: List<Pair<String, List<String>>> = listOf(
            "回答" to listOf("好的", "是", "不是", "对", "不对", "可以", "不要", "知道了", "谢谢", "没关系", "等一下", "我再想想"),
            "听不清" to listOf("请再说一遍", "说慢一点", "大声一点", "写下来给我看", "我听不见，请看手机", "请对着手机说", "我没听懂"),
            "生活" to listOf("我饿了，想吃饭", "我渴了，想喝水", "我想睡觉", "我要上厕所", "我冷", "我热", "我累了，想歇一会儿",
                "我想出去走走", "帮我开灯", "帮我关电视", "我想洗澡", "我想换衣服"),
            "家人" to listOf("我想见儿子", "我想见女儿", "我想见孙子", "我想见孙女", "我想孩子们了", "帮我给家里打个电话", "孩子什么时候来？", "你们吃饭了吗？", "路上小心"),
            "身体" to listOf("我不舒服", "我头疼", "我头晕", "胸口难受", "喘不上气", "我摔倒了", "我肚子疼", "该吃药了吗？", "帮我量一下血压"),
        )
        const val EMERGENCY_TEXT = "请马上帮我打120！"

    }
}

/**
 * Opens the microphone for a session that may have been closed while its model loaded. A session
 * that is already stale never opens it; one that goes stale during the open closes it again at
 * once, so the close that already ran on the main thread cannot be outrun.
 */
internal fun startUnlessStale(current: () -> Boolean, start: () -> Boolean, stop: () -> Unit): Boolean {
    if (!current()) return false
    val started = start()
    if (started && !current()) { stop(); return false }
    return started
}

/**
 * Shared observable caption font size (0..[CaptionController.FONT_SP].lastIndex), backed by
 * `"caption_mode"` preferences. Both the caption page and the background floating/call bar observe
 * it so changing size anywhere updates every caption surface live.
 */
internal object CaptionFontSize {
    private const val PREFS = "caption_mode"
    private const val KEY = "font_size"
    private const val LEGACY_KEY = "font"
    private var cached by androidx.compose.runtime.mutableIntStateOf(-1)

    fun get(context: Context): Int {
        if (cached < 0) cached = read(context)
        return cached
    }

    fun set(context: Context, level: Int) {
        val value = level.coerceIn(0, CaptionController.FONT_SP.size - 1)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, value).apply()
        cached = value
    }

    fun sp(context: Context): Int = CaptionController.FONT_SP[get(context)]

    /** Test hook: clear in-memory cache so fresh SharedPreferences values are read. */
    internal fun resetCache() { cached = -1 }

    private fun read(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = if (prefs.contains(KEY)) prefs.getInt(KEY, CaptionController.DEFAULT_FONT)
        else prefs.getInt(LEGACY_KEY, 1) + 2
        return raw.coerceIn(0, CaptionController.FONT_SP.size - 1)
    }
}
