package com.kingzcheung.xime.service

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * 联想常用数字（用户 11-04 要求，默认开）：屏幕键盘打过两次以上的 4~15 位数字（电话、QQ 号、单号）记在本机，
 * 再打开头两位时和「数字出短语」放在同一组候选里，点一下把光标前这串数字换成整串。数字照常先上屏，不点和以前一样。
 * 带横杠的号码（12-01：他在日本，090-1234-5678、03-1234-5678、010-12345678、邮编 123-4567、日期 2026-12-01）
 * 按打的样子整串记；打开头两位（不带横杠也行）给出整串。12-3 这种算式不记（见 [NumberMemory.hyphenNumber]）。
 *
 * 隐私：只存本机 noBackupFilesDir（不进系统云备份），不联网；密码框、无痕（手动或输入框声明不学习）、
 * 键盘里的面板输入框、实体键盘、终端不记；16 位以上（银行卡、身份证）不记；字母、点、@ 后面接着的数字
 * （用户名、小数、邮箱、网址）不记；算式里的数字不记；只打过一次的不给出，一个月没再用就忘掉；关掉开关立即清空。
 */
internal object NumberHistory {
    /** 设置键，默认开（用户自己的要求）。 */
    const val PREF_KEY = "number_history_candidates"

    const val FILE_NAME = "number_history.txt"

    fun isEnabled(context: Context): Boolean =
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context).getBoolean(PREF_KEY, true)

    /** 关掉时清空已经记下的数字。 */
    fun setEnabled(context: Context, on: Boolean) {
        com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context).edit().putBoolean(PREF_KEY, on).apply()
        if (!on) clear(context)
    }

    /**
     * 每清空一次加一（GitHub 1034）：输入那边先读开关、挂起读输入框、回来再记；中间关掉开关时，旧的那次记录
     * 不能在清空之后又写回文件。记录时记下当时的代次，写文件前对一下，对不上或开关已关就不写。
     */
    @Volatile private var generation = 0

    @Volatile private var memory: NumberMemory? = null
    private val saver by lazy { Executors.newSingleThreadExecutor { Thread(it, "number-history").apply { isDaemon = true } } }

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE_NAME)

    /** 第一次用时读文件，之后只用内存。不要在主线程第一次调用。 */
    fun load(context: Context): NumberMemory = memory ?: synchronized(this) {
        memory ?: NumberMemory.read(file(context)).also { memory = it }
    }

    /** 已经读过时给内存里的那份（主线程用，不碰文件）；还没读过返回 null。 */
    fun loaded(): NumberMemory? = memory

    /** 记一次用到 [number]，在后台写文件。开关关着时不记（关掉前就开始、关掉后才走到这里的那次也不记）。 */
    fun record(context: Context, number: String, now: Long = System.currentTimeMillis()) {
        if (!isEnabled(context)) return
        val m = load(context)
        // 和 [clear] 同一把锁：开关、内存、代次一起看，关掉之后不会再往内存里记。
        val (started, text) = synchronized(this) {
            if (!isEnabled(context) || !m.record(number, now)) return
            generation to m.serialize()
        }
        val target = file(context)
        saver.execute {
            // 排在清空后面的写入：清空已经把文件删了，这次不能再写回来。
            if (started == generation && isEnabled(context)) NumberMemory.write(target, text)
        }
    }

    fun clear(context: Context) {
        synchronized(this) {
            generation++
            memory?.clear()
        }
        val target = file(context)
        saver.execute { target.delete() }
    }

    /** 测试用：等后台排着的写入、删除都做完。 */
    internal fun awaitWrites() { saver.submit {}.get() }
}

/** 记下的数字：号码 → 用了几次、最后一次什么时候。线程安全。 */
internal class NumberMemory(entries: Map<String, Entry> = emptyMap()) {
    data class Entry(val count: Int, val lastUsed: Long)

    private val map = LinkedHashMap(entries)

    companion object {
        const val MIN_LENGTH = 4
        /** 16 位以上是银行卡、身份证这类，不记。 */
        const val MAX_LENGTH = 15
        /** 用过几次才给出。 */
        const val MIN_USES = 2
        /** 打了几位开始给。 */
        const val MIN_TYPED = 2
        const val LIMIT = 5
        const val MAX_ENTRIES = 200
        /** 只用过一次的，这么久没再用就忘掉。 */
        const val FORGET_SINGLE_MS = 30L * 24 * 60 * 60 * 1000

        /** 4~15 位数字；带横杠的要像号码（[hyphenNumber]），横杠不算位数。 */
        fun learnable(number: String): Boolean {
            val digits = number.count { it in '0'..'9' }
            if (digits !in MIN_LENGTH..MAX_LENGTH) return false
            return if ('-' in number) hyphenNumber(number) else number.all { it in '0'..'9' }
        }

        /**
         * 带横杠、像号码的：2~4 段数字，横杠只在两段中间；而且三段以上（090-1234-5678、2026-12-01），
         * 或第一段是 0 开头的区号（03-1234-5678、010-12345678），或 3 位-4 位（日本邮编 123-4567）。
         * 12-3、100-25 这种两段的当算式，不记。
         */
        fun hyphenNumber(number: String): Boolean {
            val groups = number.split('-')
            if (groups.size !in 2..4 || groups.any { g -> g.isEmpty() || !g.all { it in '0'..'9' } }) return false
            return groups.size >= 3 || (groups[0].length >= 2 && groups[0][0] == '0') ||
                (groups[0].length == 3 && groups[1].length == 4)
        }

        fun parse(text: String, now: Long = System.currentTimeMillis()): NumberMemory {
            val entries = LinkedHashMap<String, Entry>()
            text.lineSequence().forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 3 || !learnable(parts[0])) return@forEach
                val count = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
                val last = parts[2].toLongOrNull() ?: return@forEach
                if (count < MIN_USES && now - last > FORGET_SINGLE_MS) return@forEach
                entries[parts[0]] = Entry(count, last)
            }
            return NumberMemory(entries)
        }

        fun read(file: File): NumberMemory =
            if (!file.isFile) NumberMemory()
            else runCatching { parse(file.readText(Charsets.UTF_8)) }.getOrDefault(NumberMemory())

        /** 先写临时文件再换名，写到一半退出不会坏掉原文件。 */
        fun write(file: File, text: String) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(text, Charsets.UTF_8)
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }
        }
    }

    /** 记一次；不该记的（太短、太长、不全是数字）返回 false。 */
    @Synchronized
    fun record(number: String, now: Long): Boolean {
        if (!learnable(number)) return false
        val old = map.remove(number)
        map[number] = Entry((old?.count ?: 0) + 1, now)
        while (map.size > MAX_ENTRIES) {
            val weakest = map.entries.minWithOrNull(compareBy({ it.value.count }, { it.value.lastUsed })) ?: break
            map.remove(weakest.key)
        }
        return true
    }

    /**
     * 以 [typed]（半角）开头、比它长、用过两次以上的号码：次数多的在前，同样多的最近用的在前。
     * [typed] 没有横杠时不看记下的号码里的横杠（打 0901 也给 090-1234-5678）；有横杠时要连横杠一起对上。
     */
    @Synchronized
    fun suggestions(typed: String): List<String> {
        if (typed.length < MIN_TYPED) return emptyList()
        val withHyphen = '-' in typed
        return map.entries.filter { (n, e) ->
            val key = if (withHyphen) n else n.replace("-", "")
            e.count >= MIN_USES && key.length > typed.length && key.startsWith(typed)
        }
            .sortedWith(compareBy({ -it.value.count }, { -it.value.lastUsed }))
            .take(LIMIT).map { it.key }
    }

    @Synchronized
    fun contains(number: String): Boolean = map.containsKey(number)

    @Synchronized
    fun count(number: String): Int = map[number]?.count ?: 0

    @Synchronized
    fun clear() = map.clear()

    @Synchronized
    fun serialize(): String = map.entries.joinToString("") { (n, e) -> "$n\t${e.count}\t${e.lastUsed}\n" }
}

/**
 * 跟着光标前正在打的那串数字，打完（下一次打数字时已经不是接着这串）才交出去记。
 * 只看光标前的文字，不另存打过的字；退格或不该记的时候直接丢掉。
 */
internal class NumberRunTracker {
    private var run: String? = null

    /**
     * 刚上屏一个数字，[before] 是光标前的文字（null：这里不该记，比如密码框、算式里、邮箱 @ 后面）。
     * 返回上一串已经打完、该记下的号码，没有返回 null。
     */
    fun onDigit(before: String?): String? {
        val current = before?.let(::learnableRun)
        val previous = run
        if (previous != null && current != null && current.length > previous.length && current.startsWith(previous)) {
            run = current
            return null
        }
        run = current
        return previous?.takeIf(NumberMemory::learnable)
    }

    /** 选了候选、到了算式里或无痕：这一串不记。 */
    fun reset() {
        run = null
    }

    /** 有还没交出去的一串（退格时先看这个，没有就不读输入框）。 */
    val pending: Boolean get() = run != null

    /**
     * 退格前调用，[before] 是退格前光标前的文字（null：读不到，这时丢掉不记）。
     * 光标前还是这一串（或它的开头）：是在改这串数字，丢掉，接着打时从输入框里重新读整串。
     * 光标前已经不是它（打完号码又打了中文再删字、发出去后在新的一行删字）：这一串早就打完了，返回它去记。
     * 12-01 以前不管哪种都丢掉：两次号码之间只要删过一个字就记不上，「联想常用数字」几乎从来出不来。
     */
    fun onDelete(before: String?): String? {
        val previous = run ?: return null
        run = null
        if (before == null) return null
        // 光标前停在横杠后面（090-1234- 时删字）也是在改这串。
        val atCursor = runAt(before.trimEnd('-', '－'))
        if (atCursor != null && previous.startsWith(atCursor)) return null
        return previous.takeIf(NumberMemory::learnable)
    }

    companion object {
        /**
         * 光标前最后那串数字（换成半角）；带横杠的号码（090-1234）连横杠一起取。
         * 前面紧挨着字母、点、@、下划线、斜杠、冒号的不算（用户名、小数、网址、时间）。
         */
        fun learnableRun(before: String): String? {
            val run = hyphenRun(before) ?: DigitPhrases.typedDigits(before) ?: return null
            val prev = before.getOrNull(before.length - run.length - 1)
            if (prev != null && (prev in 'a'..'z' || prev in 'A'..'Z' || prev in ".@_/:．＠")) return null
            return code(run)
        }

        /** 光标前最后那串（带横杠的连横杠，换成半角），只用来比是不是还在同一串上。 */
        private fun runAt(before: String): String? = (hyphenRun(before) ?: DigitPhrases.typedDigits(before))?.let(::code)

        /** 全角数字、全角横杠换成半角。 */
        fun code(run: String): String = DigitPhrases.code(run).replace('－', '-')

        /**
         * 光标前最后那串用横杠连起来的数字，原样（全角不换）：090-1234、2026-12-0。横杠只在两串数字中间，2~4 段；
         * 没有横杠、前面还接着横杠或运算符（-090-1、5*3-2）时返回 null。像不像号码打完才看（[NumberMemory.hyphenNumber]）。
         */
        fun hyphenRun(before: String?): String? {
            if (before.isNullOrEmpty()) return null
            var start = before.length
            var groups = 0
            while (groups < 5) {
                val digits = DigitPhrases.typedDigits(before.substring(0, start)) ?: break
                start -= digits.length
                groups++
                val dash = before.getOrNull(start - 1)
                if ((dash == '-' || dash == '－') && start >= 2 && DigitPhrases.typedDigits(before.substring(0, start - 1)) != null)
                    start-- else break
            }
            if (groups !in 2..4) return null
            val prev = before.getOrNull(start - 1)
            if (prev != null && prev in "-－+＋*＊/／×÷=＝") return null
            return before.substring(start)
        }
    }
}
