package com.kingzcheung.xime.association

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class UserNgramCache(context: Context) {
    private val cacheFile = File(context.filesDir, "user_ngram_cache.json")
    internal fun belongsTo(context: Context): Boolean = cacheFile.parentFile == context.filesDir
    private val bigramTrie = NgramTrie()
    private val trigramTrie = NgramTrie()
    private val recentInputs = mutableListOf<String>()
    private var profileName = ""
    private var continuations = emptyList<PersonalContinuation>()
    private var profileIndex = PersonalContinuationIndex(emptyList())
    /** 打字学到的词组接续：上一次上屏的词 → 紧接着上屏的词（「明天」后面接「开会」），联想里整词给出。 */
    private val phrases = TypedPhraseTable()
    private val stateLock = Any()
    private val fileMutex = Mutex()
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pendingSave: Job? = null
    /** Learned since the last save started; guarded by [stateLock]. */
    private var dirty = false
    internal var saveDelayMs = SAVE_DELAY_MS
    private var loaded = false
    private var storedProfileRows: List<PersonalContinuation>? = null
    private var storedProfileReference: String? = null

    suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        fileMutex.withLock {
            if (!loaded) {
                if (cacheFile.exists()) {
                    val root = org.json.JSONObject(AtomicFile(cacheFile).readFully().toString(Charsets.UTF_8))
                    val reference = if (root.has("profileReference")) root.getString("profileReference") else null
                    if (reference != null) {
                        require(reference.matches(Regex("[a-f0-9]{64}"))) { "无效的个人方案引用" }
                        val profile = File(cacheFile.parentFile, "learning-profiles/$reference.json")
                        root.put("profile", org.json.JSONObject(profile.readText()))
                    }
                    // 本机文件按存储上限读入：长期使用超过条目或次数上限时裁剪后继续学习，不再读取失败而冻结。
                    val data = PersonalLearningData.decode(root.toString(), storedLocally = true)
                    replaceInMemory(data)
                    // 个人语料已在不可变文件里：记下它，之后的保存只写小的观察文件，
                    // 不再把几万条语料整份重新编码、算哈希（旧版内嵌格式仍在首次保存时迁移）。
                    if (reference != null) synchronized(stateLock) {
                        storedProfileRows = continuations
                        storedProfileReference = reference
                    }
                }
                loaded = true
            }
            true
        }
    }

    /**
     * 学一次上屏。[preceding] 是这次上屏前紧挨着的上文（输入框里的，可空），[previousCommit] 是上一次上屏的词，
     * 只在它正好紧挨着这次上屏时才传（中间没挪光标、没删、没换输入框）。
     *
     * 以前每次上屏只拿这一段自己切字学：一个词一个词上屏打的句子，词和词之间的接续（「天→开」）从来没记过，
     * 联想也就学不到「明天」后面常接「开会」（群友 12-02「我都是词组和词组打的句子，记不住词组的组合」）。
     * 现在上文最后两个字和这次上屏连起来学，只记落在这次上屏里的组合，上文自己的组合在它上屏时已经记过。
     */
    fun recordInput(text: String, preceding: String = "", previousCommit: String = "",
                    withinCommit: List<Pair<String, String>> = emptyList(), wordContext: String = "") {
        val tokens = tokenize(text)
        if (tokens.none(String::isNotEmpty)) return
        val lead = tokenize(preceding.takeLast(2))
        val all = lead + tokens
        synchronized(stateLock) {
            tokens.filterTo(recentInputs, String::isNotEmpty)
            if (recentInputs.size > 100) recentInputs.subList(0, recentInputs.size - 100).clear()
            // 未收录字符是边界，不能把「智能@联想」前后两个词拼成三元组，再误推整词。
            for (i in maxOf(lead.size, 1) until all.size) {
                if (all[i].isEmpty() || all[i - 1].isEmpty()) continue
                bigramTrie.insert(listOf(all[i - 1], all[i]))
                if (i >= 2 && all[i - 2].isNotEmpty()) trigramTrie.insert(listOf(all[i - 2], all[i - 1], all[i]))
            }
            if (TypedPhraseTable.learns(previousCommit, text)) phrases.record(previousCommit, text)
            // 仅取 LearningHistory 核对过的连续两词，不能从宿主的 preceding 截词。
            if (wordContext.isNotEmpty() && TypedPhraseTable.learns(wordContext, text)) phrases.record(wordContext, text)
            withinCommit.forEach { (left, right) -> phrases.record(left, right) }
            dirty = true
            // 每次保存都要把全部学习条目（上限 10 万＋10 万条）重新编码、整份写盘，原来每次上屏停顿 0.5 秒就写一次，
            // 打字时 CPU 和存储一直在忙。打字中最多每 [saveDelayMs] 写一次，键盘收起时 [flush] 立刻写。
            if (pendingSave?.isActive != true) scheduleSave(saveDelayMs)
        }
    }

    /** Keyboard hidden: write what was learned since the last save now instead of waiting. */
    fun flush() = synchronized(stateLock) {
        if (!dirty) return@synchronized
        pendingSave?.cancel()
        scheduleSave(0L)
    }

    /** Callers hold [stateLock]; the job is assigned before it can run, so [save] sees itself as the pending one. */
    private fun scheduleSave(delayMs: Long) {
        val job = saveScope.launch(start = CoroutineStart.LAZY) {
            if (delayMs > 0) delay(delayMs)
            try { save() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.e("UserNgramCache", "Automatic learning save failed", error) }
        }
        pendingSave = job
        job.start()
    }

    /** 空串仅作边界标记，不写入学习文件。 */
    private fun tokenize(text: String): List<String> = text.map {
        if (it.isLetterOrDigit() || it in "，。！？、；：\"' \n\t") it.toString() else ""
    }

    fun getUserCandidates(context: String, topK: Int = 5): List<Pair<String, Float>> = synchronized(stateLock) {
        val tokens = tokenize(context)
        if (tokens.isEmpty()) return@synchronized emptyList()
        val results = predictLearnedContinuation(bigramTrie, trigramTrie, tokens)
        results.sortedByDescending { it.second }.take(topK)
    }

    fun profileCandidates(context: String): List<AssociationCandidate> = synchronized(stateLock) { profileIndex.predict(context) }

    /** 打字学到的、上文最后一个词后面接过的词（各自占比）和这个词后面一共接过几次，见 [TypedPhraseTable.predict]。 */
    fun phraseCandidates(context: String, topK: Int = 10): TypedPhraseTable.Prediction =
        synchronized(stateLock) { phrases.predict(context, topK) }

    /** 打字学到的词组接续全表（[TypedPhrasePlaces] 数进打字的学习时读一次）。 */
    internal fun typedPhrases(): List<PersonalContinuation> = synchronized(stateLock) { phrases.entries() }

    internal fun likelySecond(context: String, first: String): Pair<String, Float>? =
        synchronized(stateLock) { trigramTrie.likelySecond(context, first) }

    /** Observations behind [getUserCandidates] for this context: the trigram node when it has any, else the bigram node. */
    fun observationCount(context: String): Long = synchronized(stateLock) {
        val tokens = tokenize(context)
        if (tokens.isEmpty()) return@synchronized 0L
        val longer = if (tokens.size >= 2) trigramTrie.observations(tokens.takeLast(2)) else 0L
        if (longer > 0) longer else bigramTrie.observations(tokens.takeLast(1))
    }
    fun snapshot(): PersonalLearningData = synchronized(stateLock) {
        PersonalLearningData(bigramTrie.getAllEntries().map { LearnedSequence(it.first, it.second) },
            trigramTrie.getAllEntries().map { LearnedSequence(it.first, it.second) }, recentInputs.toList(), profileName, continuations,
            phrases.entries())
    }
    private fun replaceInMemory(data: PersonalLearningData) = synchronized(stateLock) {
        bigramTrie.clear(); trigramTrie.clear()
        data.bigrams.forEach { bigramTrie.insert(it.tokens, it.count) }
        data.trigrams.forEach { trigramTrie.insert(it.tokens, it.count) }
        recentInputs.clear(); recentInputs.addAll(data.recentInputs)
        profileName = data.profileName
        continuations = data.continuations
        profileIndex = PersonalContinuationIndex(continuations)
        phrases.replaceWith(data.phrases)
    }
    // AtomicFile.finishWrite 在替换失败时可能只写日志。引用文件没换成时绝不能删除原来的语料。
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val pending = File.createTempFile("ngram-", ".tmp", target.parentFile)
        try {
            pending.outputStream().use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(pending.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun write(data: PersonalLearningData) {
        // Large imported corpora are immutable blobs. Ordinary typing rewrites only
        // the small observation file, not the entire corpus after every pause.
        val reference = if (storedProfileRows === data.continuations) storedProfileReference
            else if (data.continuations.isEmpty()) null else {
                val profile = org.json.JSONObject(data.encode()).getJSONObject("profile").toString().toByteArray(Charsets.UTF_8)
                val hash = java.security.MessageDigest.getInstance("SHA-256").digest(profile).joinToString("") { "%02x".format(it) }
                val file = File(cacheFile.parentFile, "learning-profiles/$hash.json")
                if (!file.isFile) {
                    check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
                    writeAtomically(file, profile)
                }
                hash
            }
        // 引用直接写进同一次编码，不再把几 MB 的文本解析回 JSONObject 再输出一遍。
        val text = data.copy(profileName = "", continuations = emptyList()).encode(reference)
        writeAtomically(cacheFile, text.toByteArray(Charsets.UTF_8))
        storedProfileRows = data.continuations
        storedProfileReference = reference
        removeUnreferencedProfiles(reference)
    }

    /** 换方案后旧语料文件不再被引用（导入前快照自带完整语料），观察文件写成功后再删。 */
    private fun removeUnreferencedProfiles(current: String?) {
        File(cacheFile.parentFile, "learning-profiles").listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") && it.name != "$current.json" }
            ?.forEach { if (!it.delete()) Log.w("UserNgramCache", "Unable to remove old learning profile ${it.name}") }
    }
    suspend fun save() = save(PersonalLearningData::boundedForStorage)

    internal suspend fun save(bound: (PersonalLearningData) -> PersonalLearningData) {
        val caller = currentCoroutineContext()[Job]
        synchronized(stateLock) {
            if (pendingSave !== caller) pendingSave?.cancel()
            pendingSave = null
        }
        withContext(Dispatchers.IO) { fileMutex.withLock {
            check(loaded) { "学习数据尚未成功读取，不能覆盖保存" }
            val data = synchronized(stateLock) { dirty = false; snapshot() }
            try {
                val bounded = bound(data)
                // 裁剪期间仍能打字。只在内存未变时换回快照，新输入或清空操作已安排自己的保存。
                if (bounded !== data) synchronized(stateLock) {
                    if (!dirty) replaceInMemory(bounded)
                }
                write(bounded)
            } catch (error: Throwable) {
                synchronized(stateLock) { dirty = true }
                throw error
            }
        } }
    }
    /** [merge] 为 true 时按 [PersonalLearningData.mergedWith] 新增，否则整份替换。 */
    suspend fun importData(data: PersonalLearningData, merge: Boolean = false) = withContext(Dispatchers.IO) {
        fileMutex.withLock {
            // Keep an exact recoverable pre-import snapshot. Validation happens before this method.
            val before = snapshot()
            File(cacheFile.parentFile, "user_learning_before_import.json").writeText(before.encode())
            val result = if (merge) before.mergedWith(data) else data
            write(result)
            replaceInMemory(result)
        }
    }
    fun clear() { clearAndSave() }

    /**
     * 精准忘掉某条联想搭配（用户长按联想候选选「忘记」）：
     * 同步清理词组接续、二/三元字接续、以及导入语料里的同上文条目，并安排落盘。
     */
    fun forgetAssociation(context: String, word: String): Boolean {
        if (context.isEmpty() || word.isEmpty()) return false
        val ctxTokens = tokenize(context).filter(String::isNotEmpty)
        val wordTokens = tokenize(word).filter(String::isNotEmpty)
        return synchronized(stateLock) {
            var changed = phrases.remove(context, word)
            val first = wordTokens.firstOrNull()
            val last1 = ctxTokens.lastOrNull()
            if (first != null && last1 != null) {
                if (wordTokens.size == 1) {
                    if (bigramTrie.remove(listOf(last1, first))) changed = true
                    if (ctxTokens.size >= 2 && trigramTrie.remove(listOf(ctxTokens[ctxTokens.size - 2], last1, first))) {
                        changed = true
                    }
                } else {
                    // 多字词组：若是从旧三元链推断出来的，删掉对应的边界二/三元条目。
                    val second = wordTokens[1]
                    if (trigramTrie.remove(listOf(last1, first, second))) changed = true
                }
            }
            if (continuations.isNotEmpty()) {
                val filtered = continuations.filterNot { it.text == word && context.endsWith(it.context) }
                if (filtered.size != continuations.size) {
                    continuations = filtered
                    profileIndex = PersonalContinuationIndex(continuations)
                    storedProfileRows = null
                    changed = true
                }
            }
            if (changed) {
                dirty = true
                if (pendingSave?.isActive != true) scheduleSave(saveDelayMs)
            }
            changed
        }
    }

    /** 组词态忘掉某个自造/学习词时，同步把词组接续表里以它为后续词的条目清掉。 */
    fun forgetWord(word: String): Boolean {
        if (word.isEmpty()) return false
        return synchronized(stateLock) {
            val changed = phrases.removeWord(word)
            if (changed) {
                dirty = true
                if (pendingSave?.isActive != true) scheduleSave(saveDelayMs)
            }
            changed
        }
    }

    internal fun clearAndSave(): Job = synchronized(stateLock) {
        replaceInMemory(PersonalLearningData())
        dirty = true
        pendingSave?.cancel()
        saveScope.launch { save() }.also { pendingSave = it }
    }
    fun getCacheSize(): Int = synchronized(stateLock) { bigramTrie.size() + trigramTrie.size() }

    companion object {
        /** Longest a typed observation waits for its save while the keyboard stays open. */
        const val SAVE_DELAY_MS = 30_000L
    }
}
