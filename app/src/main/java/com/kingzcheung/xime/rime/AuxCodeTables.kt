package com.kingzcheung.xime.rime

import android.content.Context

/**
 * 辅助码用的字表（同一份给声调、笔画、形码）：码 → 对得上的字。第一次用到辅助码时才读，没用过不占内存、不花时间。
 *
 * - 声调：handwriting/hanzi_pinyin.tsv（字 → 带调读音，多音字几个读音都算）。
 * - 笔画：rime_chinese/stroke.dict.yaml（横竖撇点折 h s p n z，多种写法都算），和展开页笔画筛选同一份。
 * - 形码：rime_chinese/cyime_aux_zrm.dict.yaml、cyime_aux_flypy.dict.yaml（两码，双拼方案 › 辅助码选的那张）。
 *
 * 只收有读音的字（handwriting/hanzi_pinyin.tsv 里有的）：拼音打不出没读音的字，集合也小一半。
 */
internal class AuxCodeTables(
    /** 字 → 声调位（1 声 = bit 1 … 轻声 = bit 5）。 */
    private val tones: Map<String, Int>,
    /** 字 → 笔画（大写 HSPNZ）。 */
    private val strokes: Map<String, List<String>>,
    /** 字 → 形码（小写两码）；没选形码表时为空。 */
    private val shapes: Map<String, List<String>>,
) {
    val hasShapes: Boolean get() = shapes.isNotEmpty()

    /** [codes] 对得上的字，连成一串；一个都没有返回 null（这条不写，免得整句出不来）。 */
    fun allowed(codes: String, merged: List<String> = emptyList()): String? {
        val tone = codes.lastOrNull { it in '1'..'5' }?.let { 1 shl (it - '0') } ?: 0
        val stroke = codes.filter { it in "HSPNZ" }
        val shape = codes.filter { AuxCodeSession.isShape(it) }.map { key ->
            if (key in 'ａ'..'ｚ') merged.firstOrNull { it.startsWith(AuxCodeSession.glyph(key)) }.orEmpty()
            else key.toString()
        }
        if (tone == 0 && stroke.isEmpty() && shape.isEmpty()) return null
        if (shape.isNotEmpty() && shapes.isEmpty()) return null
        val out = StringBuilder()
        for ((char, toneBits) in tones) {
            if (tone != 0 && toneBits and tone == 0) continue
            if (stroke.isNotEmpty() && strokes[char]?.any { it.startsWith(stroke) } != true) continue
            if (shape.isNotEmpty() && shapes[char]?.any { code ->
                    code.length >= shape.size && shape.indices.all { code[it] in shape[it] }
                } != true) continue
            out.append(char)
        }
        return out.takeIf { it.isNotEmpty() }?.toString()
    }

    /**
     * 直接辅助按实际键值查表。自建 ty 点按 t 包含两种读法，左滑精确 t 用内部 T，右滑 y 仍是 y。
     * 14 键原本就用大写表示合并键，小写全是精确字母。标头告诉引擎大写能不能直接来自输入串。
     */
    fun autoTable(groups: List<String> = emptyList(), fourteen: Boolean = false, fullPinyin: Boolean = false): String {
        if (shapes.isEmpty()) return ""
        val keys = ('a'..'z').associateWith { letter ->
            val pair = groups.firstOrNull { it.length == 2 && letter in it }
            when {
                pair == null -> letter.toString()
                fourteen -> "$letter${pair.first().uppercaseChar()}"
                letter == pair.first() -> "$letter${letter.uppercaseChar()}"
                else -> "$letter${pair.first()}"
            }
        }
        val byCode = java.util.TreeMap<String, StringBuilder>()
        for ((char, codes) in shapes) {
            val added = HashSet<String>(8)
            fun appendOnce(key: String) {
                if (added.add(key)) byCode.getOrPut(key) { StringBuilder() }.append(char)
            }
            for (code in codes) {
                if (code.isEmpty()) continue
                for (first in keys.getValue(code[0])) {
                    appendOnce(first.toString())
                    if (code.length >= 2) for (second in keys.getValue(code[1])) appendOnce("$first$second")
                }
            }
        }
        return buildString {
            // #qp：全拼直接辅助，引擎只认「完整拼音 + 两码形码」（ScriptTranslator::WithFullPinyinAutoAux）。
            if (fullPinyin) append("#qp\n") else if (fourteen) append("#14\n")
            for ((code, chars) in byCode) append(code).append('\t').append(chars).append('\n')
        }
    }

    companion object {
        private const val TONE_TABLE = "handwriting/hanzi_pinyin.tsv"
        private const val STROKE_TABLE = "rime_chinese/stroke.dict.yaml"

        fun load(context: Context, shapeSchema: String?): AuxCodeTables = load({ context.assets.open(it) }, shapeSchema)

        /** [open] 按 assets 里的路径打开一张表（测试里直接读源码树的 assets）。 */
        fun load(open: (String) -> java.io.InputStream, shapeSchema: String?): AuxCodeTables {
            val tones = LinkedHashMap<String, Int>(32768)
            open(TONE_TABLE).bufferedReader().useLines { lines ->
                lines.forEach { line -> parseToneLine(line)?.let { (char, bits) -> tones[char] = (tones[char] ?: 0) or bits } }
            }
            val strokes = HashMap<String, MutableList<String>>(65536)
            open(STROKE_TABLE).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val f = line.split('\t', limit = 3)
                    if (f.size >= 2 && f[0].isNotEmpty() && f[1].isNotEmpty() && f[1].all { it in "hspnz" } && f[0] in tones)
                        strokes.getOrPut(f[0]) { ArrayList(1) }.add(f[1].uppercase())
                }
            }
            return AuxCodeTables(tones, strokes, if (shapeSchema == null) emptyMap()
                else readShapes(open, shapeSchema) { it in tones })
        }

        // 直接辅助只用形码，小鹤表约 58 KB。别让首个字等待笔画、声调等大表。
        fun directTable(open: (String) -> java.io.InputStream, shapeSchema: String,
                        groups: List<String>, fourteen: Boolean, fullPinyin: Boolean = false): ByteArray {
            val shapes = readShapes(open, shapeSchema) { it.codePointCount(0, it.length) == 1 }
            return AuxCodeTables(emptyMap(), emptyMap(), shapes).autoTable(groups, fourteen, fullPinyin).toByteArray()
        }

        /** 读取单个形码表做候选注释提示（仅收单字，与 [directTable] 共用解析）。 */
        fun loadShapeDict(open: (String) -> java.io.InputStream, shapeSchema: String): Map<String, List<String>> =
            readShapes(open, shapeSchema) { it.codePointCount(0, it.length) == 1 }

        private fun readShapes(open: (String) -> java.io.InputStream, schema: String,
                               accept: (String) -> Boolean): Map<String, List<String>> {
            val shapes = HashMap<String, MutableList<String>>(16384)
            open("rime_chinese/$schema.dict.yaml").bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val f = line.split('\t', limit = 3)
                    if (f.size >= 2 && accept(f[0]) && f[1].isNotEmpty() && f[1].all { it in 'a'..'z' })
                        shapes.getOrPut(f[0]) { ArrayList(1) }.add(f[1])
                }
            }
            return shapes
        }

        /** “字\tlíng/yuán” → (字, 声调位)。没有调号的读音算轻声。 */
        internal fun parseToneLine(line: String): Pair<String, Int>? {
            val tab = line.indexOf('\t')
            if (tab <= 0 || line.startsWith("#")) return null
            val char = line.substring(0, tab)
            if (char.codePointCount(0, char.length) != 1) return null
            var bits = 0
            for (reading in line.substring(tab + 1).split('/', ' ', ',')) {
                if (reading.isBlank()) continue
                bits = bits or (1 shl toneOf(reading))
            }
            return if (bits == 0) null else char to bits
        }

        internal fun toneOf(reading: String): Int {
            for (c in reading) when (c) {
                'ā', 'ē', 'ī', 'ō', 'ū', 'ǖ' -> return 1
                'á', 'é', 'í', 'ó', 'ú', 'ǘ', 'ḿ', 'ń' -> return 2
                'ǎ', 'ě', 'ǐ', 'ǒ', 'ǔ', 'ǚ', 'ň' -> return 3
                'à', 'è', 'ì', 'ò', 'ù', 'ǜ', 'ǹ' -> return 4
            }
            return 5
        }
    }
}
