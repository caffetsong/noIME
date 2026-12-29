import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

// Stroke (五笔画) table for the built-in stroke keypad: rime/rime-stroke (LGPL-3.0), pinned.
// The adapted schema lives in src/main/assets/rime_chinese/stroke.schema.yaml; only the table is generated here.
val strokeRevision = "1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48"
val strokeDictSha = "b3e93dce89c185f45c3d6e189b86b3a8626913352cc85e1094c786579a665791"
val strokeAssetRoot = layout.buildDirectory.dir("generated/stroke-assets/rime_chinese")
/** 笔画词表收词的最低词频：雾凇 base 里两到四字、词频不低于它的约十四万个词（明目张胆 21510、巅峰对决 1105 都在）。 */
val STROKE_PHRASE_MIN_WEIGHT = 1000L
fun strokeSha(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(65536)
        while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
// GitHub 的下载时不时回 503、429（12-25 一天里几次云端测试没跑成都是它）：等一等再要，最多五次，约一分钟。
fun strokeConnect(url: String): HttpURLConnection {
    for (attempt in 1..5) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 30000
        connection.readTimeout = 600000
        val code = runCatching { connection.responseCode }.getOrElse { if (attempt == 5) throw it else -1 }
        if (code == 200) return connection
        connection.disconnect()
        check(attempt < 5 && (code == -1 || code == 429 || code >= 500)) { "HTTP $code: $url" }
        logger.lifecycle("HTTP $code, trying again: $url")
        Thread.sleep(4000L shl (attempt - 1))
    }
    error("unreachable")
}
val prepareStrokeDictionary by tasks.registering {
    group = "build setup"
    description = "Fetch the pinned rime-stroke table and rank it by simplified Chinese character frequency"
    inputs.property("revision", strokeRevision)
    inputs.property("sha256", strokeDictSha)
    inputs.property("policy", 2)
    val charWeights = file("data/rime_ice_8105_weights.tsv.gz")
    inputs.file(charWeights)
    val wordWeights = file("data/rime_ice_base_weights.tsv.gz")
    inputs.file(wordWeights)
    outputs.dir(strokeAssetRoot)
    doLast {
        val source = File(rootProject.projectDir, ".gradle/stroke-data/$strokeRevision.stroke.dict.yaml")
        if (!source.isFile || strokeSha(source) != strokeDictSha) {
            check(!gradle.startParameter.isOffline) { "Run prepareStrokeDictionary once online." }
            source.parentFile.mkdirs()
            val pending = File(source.parentFile, "${source.name}.download")
            val connection = strokeConnect("https://raw.githubusercontent.com/rime/rime-stroke/$strokeRevision/stroke.dict.yaml")
            try {
                connection.inputStream.use { i -> pending.outputStream().use { i.copyTo(it) } }
                check(strokeSha(pending) == strokeDictSha) { "Stroke dictionary checksum mismatch" }
                pending.copyTo(source, overwrite = true)
            } finally { connection.disconnect(); pending.delete() }
        }
        // Upstream sorts by essay.txt frequencies (use_preset_vocabulary), which CyIME does not ship: every
        // character would then tie at 0 and come out in code-point order (㐀 before 十 for hs). Rank instead by
        // rime-ice's 8105 character weights (chat + written blend, summed over readings); other BMP characters
        // follow, basic CJK before extension A. Supplementary-plane characters outside 8105 (about 115k of the
        // 170k rows, mostly Ext B–J and Tangut) are dropped: Android fonts show most of them as boxes.
        val weights = HashMap<String, Long>()
        java.util.zip.GZIPInputStream(charWeights.inputStream()).bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val fields = line.split('\t')
                if (fields.size == 3) weights.merge(fields[0], fields[2].toLong(), Long::plus)
            }
        }
        check(weights.size > 8000) { "Character weights look truncated: ${weights.size}" }
        val root = strokeAssetRoot.get().asFile.apply { mkdirs() }
        var body = false
        var kept = 0
        var ranked = 0
        val out = StringBuilder()
        for (line in source.readLines()) {
            if (!body) {
                when {
                    line.startsWith("version:") -> out.append("version: \"2.0-cyime1\"\n")
                    line.startsWith("use_preset_vocabulary:") -> out.append("use_preset_vocabulary: false  # CyIME：字频见下方权重\n")
                    else -> out.append(line).append('\n')
                }
                if (line.trim() == "...") body = true
                continue
            }
            val fields = line.split('\t')
            if (fields.size != 2 || fields[0].isEmpty()) { out.append(line).append('\n'); continue }
            val text = fields[0]
            val cp = text.codePointAt(0)
            val known = weights[text]
            val weight = when {
                known != null -> known + 2
                cp >= 0x10000 -> continue
                // Radicals, stroke glyphs and compatibility ideographs only look like real characters
                // (⼀ ㇀ beside 一 for h) and would come before common completions as exact matches.
                cp in 0x2E80..0x2FDF || cp in 0x31C0..0x31EF || cp in 0xF900..0xFAFF -> continue
                cp in 0x4E00..0x9FFF -> 1L
                else -> 0L
            }
            if (known != null) ranked++
            kept++
            out.append(text).append('\t').append(fields[1]).append('\t').append(weight).append('\n')
        }
        check(body && kept > 40000 && ranked > 8000) { "Unexpected stroke table: rows=$kept ranked=$ranked" }
        File(root, "stroke.dict.yaml").writeText(out.toString())

        // 笔画分词打词（用户 11-09 录屏：每个字只打头几笔、用分词键隔开，出不了词）。
        // 码表只有单字，这里另生成一张词表：雾凇 base 词库里两到四字的常用词，编码是每个字的第一笔；
        // lua/cyime_stroke_phrase.lua 按第一笔查出一批词，再逐字核对打的那几笔是不是这个字笔顺的开头。
        val firstStrokes = HashMap<String, java.util.TreeSet<Char>>()
        body = false
        for (line in source.readLines()) {
            if (!body) { if (line.trim() == "...") body = true; continue }
            val fields = line.split('\t')
            if (fields.size == 2 && fields[0].isNotEmpty() && fields[1].isNotEmpty() && fields[1][0] in "hspnz")
                firstStrokes.getOrPut(fields[0]) { java.util.TreeSet() }.add(fields[1][0])
        }
        val words = HashMap<String, Long>()
        java.util.zip.GZIPInputStream(wordWeights.inputStream()).bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val fields = line.split('\t')
                if (fields.size != 3) return@forEach
                val text = fields[0]
                val length = text.codePointCount(0, text.length)
                if (length !in 2..4 || text.length != length) return@forEach
                words.merge(text, fields[2].toLongOrNull() ?: return@forEach, Long::plus)
            }
        }
        val phrases = words.entries
            .filter { (text, weight) -> weight >= STROKE_PHRASE_MIN_WEIGHT && text.all { firstStrokes.containsKey(it.toString()) } }
            .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        check(phrases.size > 100000) { "Stroke phrase list looks truncated: ${phrases.size}" }
        val table = StringBuilder()
        table.append("# Rime dictionary: stroke_phrase\n# encoding: utf-8\n#\n")
        table.append("# 笔画分词打词用的词表，由 app/build-logic/tasks-stroke.gradle.kts 生成，不要手改。\n")
        table.append("# 词和词频取自雾凇拼音 base 词库（app/data/rime_ice_base_weights.tsv.gz）两到四字、词频不低于 $STROKE_PHRASE_MIN_WEIGHT 的词；\n")
        table.append("# 编码是每个字的第一笔（h s p n z），笔顺取自 stroke.dict.yaml。\n\n")
        table.append("---\nname: stroke_phrase\nversion: \"1.0-cyime1\"\nsort: by_weight\nuse_preset_vocabulary: false\n...\n\n")
        for ((text, weight) in phrases) {
            // 个别字有两种笔顺、第一笔不同：每种组合各写一行（最多 4 行），哪种打法都找得到。
            var codes = listOf("")
            for (ch in text) codes = codes.flatMap { prefix -> firstStrokes.getValue(ch.toString()).map { prefix + it } }.take(4)
            for (code in codes) table.append(text).append('\t').append(code).append('\t').append(weight).append('\n')
        }
        File(root, "stroke_phrase.dict.yaml").writeText(table.toString())
    }
}
// 叠写误拆的整字备选。两个部件的拼音和笔顺都须对上，重码不猜。手机只读结果，不在手写时扫描大字表。
val prepareHandwritingParts by tasks.registering {
    dependsOn(prepareStrokeDictionary, "prepareChineseDictionaries")
    val ice = layout.buildDirectory.dir("generated/chinese-assets/rime_ice").get().asFile
    val standard = file("data/cyime_standard_chars.tsv")
    val rare = File(ice, "cyime_rare.txt")
    val strokes = strokeAssetRoot.get().file("stroke.dict.yaml").asFile
    val radicals = File(ice, "radical_pinyin.dict.yaml")
    val output = layout.buildDirectory.file("generated/stroke-assets/handwriting/hanzi_parts.tsv").get().asFile
    inputs.files(standard, rare, strokes, radicals)
    outputs.file(output)
    doLast {
        // 只补中文基本区和扩展 A。补充平面的字另需检查设备字形。
        fun singles(table: File, visit: (String, String) -> Unit) = table.forEachLine { line ->
            if (line.getOrNull(1) == '\t' && line[0] != '#') {
                visit(line.take(1), line.substringAfter('\t').substringBefore('\t'))
            }
        }
        val allowed = HashSet<String>()
        val readings = HashMap<String, List<String>>()
        singles(standard) { ch, codes -> allowed += ch; readings[ch] = codes.split(' ') }
        singles(rare) { ch, _ -> allowed += ch }
        val codes = HashMap<String, MutableSet<String>>()
        val parts = HashMap<String, MutableSet<String>>()
        singles(strokes) { ch, code ->
            if (ch in allowed) {
                codes.getOrPut(ch) { HashSet() }.add(code)
                for (py in readings[ch].orEmpty()) parts.getOrPut("$code:$py") { HashSet() }.add(ch)
            }
        }
        val combined = sortedMapOf<String, String>()
        singles(radicals) { ch, reading ->
            val py = reading.split('\'')
            if (py.size == 2) for (code in codes[ch].orEmpty()) {
                // 两段各至少两笔，避免随便一横一竖就拼出字来。
                for (i in 2..code.length - 2) {
                    val left = parts[code.take(i) + ":" + py[0]] ?: continue
                    val right = parts[code.drop(i) + ":" + py[1]] ?: continue
                    for (a in left) for (b in right) {
                        val key = "$a$b\t$i\t${code.length - i}"
                        combined.merge(key, ch) { prev, next -> if (prev == next) prev else "" }
                    }
                }
            }
        }
        check(combined["火召\t4\t5"] == "炤" && combined["吉吉\t6\t6"] == "喆")
        output.parentFile.mkdirs()
        output.bufferedWriter().use { out ->
            for ((key, ch) in combined) if (ch.isNotEmpty()) out.appendLine("$key\t$ch")
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(prepareHandwritingParts) }
