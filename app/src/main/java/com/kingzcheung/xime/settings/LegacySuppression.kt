package com.kingzcheung.xime.settings

import java.io.File

/**
 * 旧版本九键长按「删除」的词，升级后放回（他 12-22）。
 *
 * 10-18 以前（1.14 及更早），九键长按候选点「删除」会把词写进 t9-suppressed-v1.txt，从此任何编码都不再出，常用词也一样
 * （群友 12-21：按 5324 整页没有「可爱」）。10-18 起长按删除只忘掉学习记录，再没有代码往这份名单里加词，
 * 可是旧名单一直生效。写下它们的操作早就不表示「永远不要这个词」了，所以整份放回：名单改名留底，不删。
 *
 * 查词页明确删掉的（cyime-hidden-candidates.txt）不动。恢复了旧备份又带回这份名单时，下次启动再放回一次。
 */
internal object LegacySuppression {
    const val FILE_NAME = "t9-suppressed-v1.txt"

    /** 留底：放回过的词，格式和原名单一样；改回原名就能还原。 */
    const val RELEASED_NAME = "t9-suppressed-v1.released.txt"

    /** 在引擎启动之前调用（引擎读过名单以后再挪就晚了）。返回这次放回了几个词；没有名单、写不进时是 0，原名单不动。 */
    fun release(rimeDir: File): Int {
        val list = File(rimeDir, FILE_NAME)
        if (!list.isFile) return 0
        val words = lines(list)
        if (words.isEmpty()) { list.delete(); return 0 }
        val released = File(rimeDir, RELEASED_NAME)
        val all = (lines(released) + words).distinct()
        // 先把留底写完整，再撤掉原名单：中途断电最多是下次再放回一遍，不会两份都没有。
        val pending = File(rimeDir, "$RELEASED_NAME.tmp")
        pending.writeText(all.joinToString("\n", postfix = "\n"))
        val moved = runCatching {
            java.nio.file.Files.move(pending.toPath(), released.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false)
        if (!moved) { pending.delete(); return 0 }
        return if (list.delete()) words.size else 0
    }

    /** 放回过几个词，给「删掉的候选」页说明用。 */
    fun releasedCount(rimeDir: File): Int = lines(File(rimeDir, RELEASED_NAME)).size

    private fun lines(file: File): List<String> =
        if (file.isFile) file.readLines().map(String::trim).filter(String::isNotEmpty) else emptyList()
}
