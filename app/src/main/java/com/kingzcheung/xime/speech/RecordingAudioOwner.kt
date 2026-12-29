package com.kingzcheung.xime.speech

import android.media.AudioRecord

/** One recording session owns its microphone independently of the retained ASR model. */
internal class RecordingAudioOwner(initial: AudioRecord? = null) {
    private val lock = Any()
    private var record = initial
    private var closed = false

    fun acquire(factory: () -> AudioRecord?): AudioRecord? {
        synchronized(lock) {
            if (closed) return null
            record?.let { return it }
        }
        val created = factory() ?: return null
        return synchronized(lock) {
            if (closed) { dispose(created); null }
            else { record = created; created }
        }
    }

    fun start(onStarted: () -> Unit = {}): Boolean = synchronized(lock) {
        val current = record
        if (closed || current == null) return false
        if (current.recordingState != AudioRecord.RECORDSTATE_RECORDING) current.startRecording()
        // Complete capture startup before a concurrent close can restore the media volume.
        onStarted()
        true
    }

    /**
     * 关掉现在这支麦克风，换一支接着录（见 [SilentMicWatch]）。只在录音线程上调用，没有读操作在进行。
     * 已经要求停止、或者新的开不起来时返回 null。
     */
    fun replace(factory: () -> AudioRecord?): AudioRecord? {
        synchronized(lock) {
            if (closed) return null
            val old = record
            record = null
            if (old != null) dispose(old)
        }
        val next = acquire(factory) ?: return null
        return next.takeIf { start() }
    }

    fun close() = synchronized(lock) {
        closed = true
        val current = record
        record = null
        if (current != null) dispose(current)
    }

    private fun dispose(current: AudioRecord) {
        try { current.stop() } catch (_: Exception) { }
        try { current.release() } catch (_: Exception) { }
    }
}
