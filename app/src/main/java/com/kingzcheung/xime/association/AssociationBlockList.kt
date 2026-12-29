package com.kingzcheung.xime.association

import java.io.File

/**
 * 用户长按「忘记」的联想搭配（context<TAB>word），存在应用私有目录 `association_block.txt`。
 * 既能屏蔽个人学出来的搭配（配合 [UserNgramCache.forgetAssociation]），也能压制内置静态联想表里不想再看到的推荐；
 * 以后用户真在同样上文后面手动打出该词时自动解除屏蔽。
 */
internal class AssociationBlockList(private val file: File) {
    private val lock = Any()
    private var loaded = false
    private val pairs = LinkedHashSet<Pair<String, String>>()

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        runCatching {
            file.readLines(Charsets.UTF_8).forEach { raw ->
                val line = raw.trimEnd('\r')
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab == line.lastIndex) return@forEach
                val ctx = line.substring(0, tab)
                val word = line.substring(tab + 1)
                if (valid(ctx, word)) pairs.add(ctx to word)
            }
        }
    }

    fun isBlocked(context: String, word: String): Boolean {
        if (context.isEmpty() || word.isEmpty()) return false
        synchronized(lock) {
            ensureLoadedLocked()
            if (pairs.isEmpty()) return false
            val maxLen = minOf(context.length, MAX_CONTEXT_LEN)
            for (len in 1..maxLen) {
                if ((context.takeLast(len) to word) in pairs) return true
            }
            return false
        }
    }

    fun block(context: String, word: String): Boolean {
        val key = contextKey(context)
        if (!valid(key, word)) return false
        synchronized(lock) {
            ensureLoadedLocked()
            val entry = key to word
            pairs.remove(entry)
            pairs.add(entry)
            while (pairs.size > MAX_ENTRIES) {
                pairs.iterator().let { it.next(); it.remove() }
            }
            return persistLocked()
        }
    }

    fun unblock(context: String, word: String): Boolean {
        if (context.isEmpty() || word.isEmpty()) return false
        synchronized(lock) {
            ensureLoadedLocked()
            if (pairs.isEmpty()) return false
            var changed = false
            val maxLen = minOf(context.length, MAX_CONTEXT_LEN)
            for (len in 1..maxLen) {
                if (pairs.remove(context.takeLast(len) to word)) changed = true
            }
            if (changed) persistLocked()
            return changed
        }
    }

    fun unblockForCommit(preceding: String, text: String) {
        if (preceding.isEmpty() || text.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            if (pairs.isEmpty()) return
            var changed = false
            val maxLen = minOf(preceding.length, MAX_CONTEXT_LEN)
            for (len in 1..maxLen) {
                val suffix = preceding.takeLast(len)
                if (pairs.remove(suffix to text)) changed = true
                val first = text.substring(0, text.offsetByCodePoints(0, 1))
                if (first != text && pairs.remove(suffix to first)) changed = true
            }
            if (changed) persistLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            loaded = true
            pairs.clear()
            runCatching { file.delete() }
        }
    }

    private fun persistLocked(): Boolean = runCatching {
        if (pairs.isEmpty()) {
            file.delete()
            return@runCatching true
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(pairs.joinToString("") { (c, w) -> "$c\t$w\n" }, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) error("rename failed")
        }
        true
    }.getOrDefault(false)

    companion object {
        const val FILE_NAME = "association_block.txt"
        private const val MAX_ENTRIES = 2000
        private const val MAX_CONTEXT_LEN = 4
        private const val MAX_WORD_LEN = 64

        /** 取上文末尾最多 2 个字作为匹配键，与二/三元联想上下文对齐。 */
        internal fun contextKey(context: String): String {
            val clean = context.filterNot { it == '\t' || it == '\r' || it == '\n' }
            return clean.takeLast(minOf(clean.length, 2))
        }

        private fun valid(ctx: String, word: String): Boolean =
            ctx.isNotEmpty() && ctx.length <= MAX_CONTEXT_LEN &&
                word.isNotEmpty() && word.length <= MAX_WORD_LEN &&
                ctx.none { it == '\t' || it == '\r' || it == '\n' } &&
                word.none { it == '\t' || it == '\r' || it == '\n' }
    }
}
