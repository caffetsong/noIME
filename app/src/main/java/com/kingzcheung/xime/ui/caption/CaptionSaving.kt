package com.kingzcheung.xime.ui.caption

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 「自动保存字幕」: each session's transcript kept as one file in 下载/CyIME字幕, updated as it goes. On by default. */
internal object CaptionAutoSave {
    private const val PREFS = "caption_mode"
    private const val KEY = "auto_save"
    fun isOn(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
    fun setOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    private const val KEY_KEEP = "keep_three_days"
    const val KEEP_MS = 3L * 24 * 60 * 60 * 1000
    fun keepsThreeDays(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_KEEP, true)
    fun setKeepsThreeDays(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_KEEP, on).apply()
    }
}

/** One transcript line: speaker, clock time, words (the format of the saved file and of 复制全部). */
internal fun transcriptLine(speaker: String?, wallMs: Long, text: String): String =
    "${speaker ?: "说话的人"}  ${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(wallMs))}  $text"

/**
 * Transcript text for copying, sharing and the saved file. A line from a told-apart speaker is
 * 「名字  时间  话」. Without 区分说话人 there is nobody to name (user 2026-12-14:「我没选说话人，复制出来的
 * 还是 说话人 时间 内容」): only the words, joined into paragraphs the way 连续字幕 shows them (a new one after
 * a pause of [PARAGRAPH_GAP_MS] or past [PARAGRAPH_MAX_CHARS]); a reply the holder wrote stays its own line.
 */
internal class TranscriptBuilder private constructor(private val out: StringBuilder, private var plainEnd: Long, private var plainChars: Int) {
    constructor() : this(StringBuilder(), -1L, 0)

    /** [speaker] null = words only. [endMs] is when the sentence ended (start + duration). */
    fun add(speaker: String?, wallMs: Long, endMs: Long, text: String) {
        if (speaker == null && plainEnd >= 0 && wallMs - plainEnd < PARAGRAPH_GAP_MS && plainChars + text.length <= PARAGRAPH_MAX_CHARS) {
            out.append(text); plainChars += text.length; plainEnd = endMs
            return
        }
        if (out.isNotEmpty()) out.append('\n')
        if (speaker == null) { out.append(text); plainChars = text.length; plainEnd = endMs }
        else { out.append(transcriptLine(speaker, wallMs, text)); plainEnd = -1L; plainChars = 0 }
    }

    /** A reply the holder wrote: its own line, marked, never joined to the words around it. */
    fun addReply(name: String, text: String) {
        if (out.isNotEmpty()) out.append('\n')
        out.append(name).append('：').append(text)
        plainEnd = -1L; plainChars = 0
    }

    fun copy(): TranscriptBuilder = TranscriptBuilder(StringBuilder(out), plainEnd, plainChars)
    fun clear() { out.setLength(0); plainEnd = -1L; plainChars = 0 }
    /** One line per entry (or paragraph), each ending in a newline, as the file always was. */
    override fun toString(): String = if (out.isEmpty()) "" else "$out\n"
}

/**
 * 「有人叫我名字时振动」: names the holder answers to (several, separated by spaces or commas).
 * A finished caption line from someone else that contains one buzzes the phone.
 */
internal object CaptionNameAlert {
    private const val PREFS = "caption_mode"
    private const val KEY_ON = "name_alert"
    private const val KEY_NAMES = "name_alert_names"
    fun isOn(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)
    fun setOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }
    fun names(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_NAMES, "").orEmpty()
    fun setNames(context: Context, names: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_NAMES, names).apply()
    }
}

/** Whether [text] calls one of [names] (split on spaces, commas, 、; each at least one character). */
internal fun callsName(text: String, names: String): Boolean =
    names.split(' ', ',', '，', '、', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.any { text.contains(it, ignoreCase = true) }

/** One earlier caption file in 下载/CyIME字幕. */
internal data class SavedCaption(val name: String, val modifiedMs: Long, val sizeBytes: Long, val uri: android.net.Uri?, val file: java.io.File?)
