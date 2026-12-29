package com.kingzcheung.xime.service

import android.content.Context
import androidx.annotation.WorkerThread
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.settings.PersonalDictManager
import com.kingzcheung.xime.speech.VoiceWords
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 主进程把语音要参考的用户词写到 files/[VoiceWords.USER_FILE]（每行一个词，重要的在前）：我的短语、个人词库
 * （第二列标 `manual`，跳过虚词过滤），再接用户词库里选过至少两次的词（最近用过的在前）。:asr 进程加载识别模型与
 * 听写时按文件时间读取（[VoiceWords.forFiles]）。
 * 开始语音时检查过期（[REFRESH_MS]），新增/修改短语或应用词库后通过 [refreshAsync] 立刻后台重写，下一句听写即可生效。
 * 只在本机，不上传；密码框、无痕模式本来就不进用户词库。
 */
internal object VoiceUserWords {
    private const val REFRESH_MS = 6 * 60 * 60 * 1000L
    private val running = AtomicBoolean(false)
    private val rerunRequested = AtomicBoolean(false)
    private val exportRequested = AtomicBoolean(false)

    fun refreshIfStale(context: Context) {
        val app = context.applicationContext ?: return
        val file = File(app.filesDir ?: return, VoiceWords.USER_FILE)
        if (file.isFile && System.currentTimeMillis() - file.lastModified() < REFRESH_MS) return
        startWorker(app, exportLearned = true)
    }

    /**
     * 新增/修改/删除短语、应用词库或主动学词后立刻在后台同步热词，不再等 6 小时。
     * [exportLearned] 为 false（部署、应用词库、改短语）时只写手工短语，不导出整个用户词库：导出要拿引擎锁，
     * 部署刚完就打字时按键会排在它后面；学到的词留到下次开始语音时补拉（[refresh] 把文件时间拨回去）。
     */
    fun refreshAsync(context: Context, exportLearned: Boolean = false) {
        val app = context.applicationContext ?: return
        if (app.filesDir == null) return
        startWorker(app, exportLearned)
    }

    private fun startWorker(app: Context, exportLearned: Boolean) {
        if (exportLearned) exportRequested.set(true)
        rerunRequested.set(true)
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                while (rerunRequested.getAndSet(false)) {
                    val export = exportRequested.getAndSet(false)
                    runCatching { refresh(app, export) }
                }
            } finally {
                running.set(false)
                if (rerunRequested.get()) startWorker(app, exportRequested.get())
            }
        }, "VoiceUserWords").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** 合并手工词与学到的词：引擎未就绪导出失败时保留旧文件里的学词行，同时立刻落盘最新的手工短语。 */
    internal fun mergeLines(manual: List<String>, learned: List<String>?, existingLines: List<String>): List<String> {
        val cleanManual = manual.map { it.trim() }.filter(VoiceWords::eligible).distinct()
        val manualSet = cleanManual.toHashSet()
        val fallbackLearned = if (learned != null) learned
        else VoiceWords.parseUserLines(existingLines).second.filter(VoiceWords::eligible)
        val cleanLearned = fallbackLearned.map { it.trim() }
            .filter { VoiceWords.eligible(it) && it !in manualSet }.distinct()
        return cleanManual.map { "$it\t${VoiceWords.MANUAL_TAG}" } + cleanLearned
    }

    @WorkerThread
    fun refresh(context: Context, exportLearned: Boolean = true) {
        val engine = RimeEngine.getInstance()
        val schema = runCatching { engine.getCurrentSchema() }.getOrDefault("")
        val own = buildList {
            PersonalDictManager.loadCustomPhrases(context).forEach { add(it.word) }
            if (schema.isNotEmpty()) {
                PersonalDictManager.loadCustomPhrases(context, schema).forEach { add(it.word) }
                runCatching { PersonalDictManager.loadEntries(context, schema) }.getOrDefault(emptyList()).forEach { add(it.word) }
            }
        }
        val raw = File(context.cacheDir, "voice_userdb.txt")
        val learned = if (!exportLearned) null else try {
            if (engine.exportUserDict(raw.path)) raw.useLines(Charsets.UTF_8) { VoiceWords.learnedWords(it) } else null
        } finally { raw.delete() }
        val file = File(context.filesDir, VoiceWords.USER_FILE)
        val prevMtime = if (file.isFile) file.lastModified() else -1L
        val existing = if (file.isFile) runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList()) else emptyList()
        val lines = mergeLines(own, learned, existing)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"), Charsets.UTF_8)
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
        if (learned == null) {
            // 仅同步了手工短语、还没读到用户词库：把 mtime 拨回 6 小时前（且异于旧 mtime），既立刻失效热词缓存，
            // 又让下次引擎就绪启动语音时再补拉一次学到的词。
            val backdated = (System.currentTimeMillis() - REFRESH_MS).let { if (it == prevMtime) it - 1000L else it }
            file.setLastModified(backdated)
        }
    }
}
