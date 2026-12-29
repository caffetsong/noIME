package com.kingzcheung.xime.speech

import org.json.JSONObject

/**
 * 合并豆包在线语音的结果帧（要点移植自社区 doubao-asr-free 的 StreamingMerger）。
 *
 * - `results[]` 一帧可以有多条、不同语音段（`index`）的结果可以先后/交错到达；
 *   `index` 只是语音段标识，不是全局唯一句 ID。
 * - `is_interim=false` 但 `is_vad_finished` 为 false 的两遍结果还会继续修订，不能当最终稿。
 * - `is_vad_finished=true && is_interim=false` 或 `extra.nonstream_result=true` 才算该段定稿。
 * - 空文本的 FINAL 不清掉已有内容；最终结果以 SessionFinished 为准。
 * - 显示文本按各段出现顺序拼接。
 */
internal class DoubaoImeResultMerger {
    private class Part(
        var text: String,
        val index: Int,
        var minStart: Double?,
        var maxStart: Double?,
        var final: Boolean = false,
        var closed: Boolean = false,
        var forceCheckpoint: Boolean = false,
    )

    private val parts = ArrayList<Part>()
    private val byIndex = HashMap<Int, MutableList<Part>>()
    private val closedIndexes = HashSet<Int>()
    private var current: Part? = null
    private var maxIndex = -1

    /** 处理一帧 ResultJSON，返回最新显示文本。 */
    fun accept(json: String): String {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return displayText()
        if (root.optJSONObject("extra")?.optBoolean("vad_start", false) == true) return displayText()
        val results = root.optJSONArray("results") ?: return displayText()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            acceptResult(item)
        }
        return displayText()
    }

    fun acceptResult(item: JSONObject) {
        val text = item.optString("text")
        val index = item.optInt("index", -1)
        val start = if (item.has("start_time") && !item.isNull("start_time")) {
            item.optDouble("start_time", Double.NaN).takeIf { !it.isNaN() }
        } else null
        val interim = item.optBoolean("is_interim", true)
        val vadFinished = item.optBoolean("is_vad_finished", false)
        val nonstream = item.optJSONObject("extra")?.optBoolean("nonstream_result", false) ?: false
        val final = (vadFinished && !interim) || nonstream
        val force = item.optBoolean("is_force_finished", false)
        if (text.isBlank()) {
            // 空 FINAL 只是这一段没有文字，不清掉其它段的内容。
            if (vadFinished && index >= 0) closedIndexes.add(index)
            return
        }
        if (index >= 0) acceptIndexed(text, index, start, final, vadFinished, force) else acceptLegacy(text, start, final)
    }

    private fun acceptIndexed(
        text: String,
        index: Int,
        start: Double?,
        final: Boolean,
        vadFinished: Boolean,
        force: Boolean,
    ) {
        val list = byIndex.getOrPut(index) { mutableListOf() }
        var target = list.lastOrNull()
        val historical = index < maxIndex || index in closedIndexes
        if (target != null && historical) {
            // 已结束的段只接受一次带 final 的修订，迟到的中间结果不覆盖。
            if (final && list.size == 1) {
                target.text = text
                target.final = true
            }
            if (vadFinished) target.closed = true
            return
        }
        if (target != null) {
            if (target.closed) {
                target = null
            } else if (target.forceCheckpoint && start != null && target.maxStart != null &&
                start > target.maxStart!! + 1.0 && text.length < target.text.length
            ) {
                // 强制检查点之后又从更晚的位置给了一条更短的文本：这是同一段里的新片段。
                target = null
            }
        }
        if (index > maxIndex) {
            if (maxIndex >= 0) closedIndexes.add(maxIndex)
            maxIndex = index
        }
        if (target == null) {
            val part = Part(text, index, start, start, final, closed = false, forceCheckpoint = force)
            parts.add(part)
            list.add(part)
            current = part
        } else {
            // 定稿可以改写中间稿；中间稿不能覆盖已定稿的文本。
            if (final || !target.final) target.text = text
            target.final = target.final || final
            if (start != null) {
                target.minStart = if (target.minStart == null) start else minOf(target.minStart!!, start)
                target.maxStart = if (target.maxStart == null) start else maxOf(target.maxStart!!, start)
            }
            target.forceCheckpoint = force
        }
        if (vadFinished) {
            list.lastOrNull()?.closed = true
            closedIndexes.add(index)
        }
    }

    /** 没有 index 的旧格式结果：用开始时间与文本相似度猜是不是同一段。 */
    private fun acceptLegacy(text: String, start: Double?, final: Boolean) {
        var target: Part? = null
        if (start != null) {
            for (part in parts.asReversed()) {
                val mn = part.minStart
                val mx = part.maxStart
                if (mn != null && mx != null && start >= mn - 1.0 && start <= mx + 1.0 && related(part.text, text)) {
                    target = part
                    break
                }
            }
        }
        val cur = current
        if (target == null && cur != null) {
            val mn = cur.minStart
            val backward = start != null && mn != null && start < mn - 1.0
            val boundary = if (start != null && mn != null) {
                text.length * 2 < cur.text.length ||
                    (start > mn + 1.0 && (text.length < cur.text.length || (final && !related(cur.text, text))))
            } else false
            if (backward) return // 匹配不上任何已有段的向后修订，忽略，避免打乱顺序
            if (!boundary) target = cur
        }
        if (target == null) {
            val part = Part(text, -1, start, start, final)
            parts.add(part)
            current = part
        } else {
            if (final || !target.final) target.text = text
            target.final = target.final || final
            if (start != null) {
                target.minStart = if (target.minStart == null) start else minOf(target.minStart!!, start)
                target.maxStart = if (target.maxStart == null) start else maxOf(target.maxStart!!, start)
            }
        }
    }

    fun displayText(): String = parts.joinToString("") { it.text }

    private fun related(a: String, b: String): Boolean {
        val x = normalize(a)
        val y = normalize(b)
        if (x.isEmpty() || y.isEmpty()) return false
        val n = minOf(12, x.length, y.length)
        if (n >= 6 && x.take(n) == y.take(n)) return true
        if (x.length >= 4 && y.length >= 4) {
            val shorter = if (x.length <= y.length) x else y
            val longer = if (x.length <= y.length) y else x
            if (shorter.length >= 4 && longer.contains(shorter)) return true
        }
        return false
    }

    private fun normalize(text: String): String =
        text.lowercase().filter { it.isLetterOrDigit() }
}
