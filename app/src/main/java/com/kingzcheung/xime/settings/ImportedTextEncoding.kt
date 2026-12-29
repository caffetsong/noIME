package com.kingzcheung.xime.settings

import java.io.File
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 导入的方案、词库、短语这类文字文件，Rime 只认 UTF-8。电脑上存成 GBK（记事本「ANSI」）、Big5、UTF-16（记事本「Unicode」）的，
 * 原样拷进去以后里面的字全是乱码（2026-12-24 以前还会让输入法一打字就退出）。这里在装之前认一下编码，认得出就转成 UTF-8。
 *
 * GBK 和 Big5 的字节大多两种都解得开，靠解出来的字里有多少是最常用的字来分：真 GBK 按 GBK 解是「的、是、我」，按 Big5 解是一串生僻字，
 * 反过来也一样。差得不够多（两倍以内）就不猜，原样留着，给一句提示。
 */
object ImportedTextEncoding {
    enum class Kind { UTF8, GBK, BIG5, UTF16, DAMAGED_UTF8, UNKNOWN }

    /** 要看编码的文件：方案、词库、配置（.yaml）和短语、OpenCC 表（.txt）。Lua 不动：脚本里的字节串改了编码会换意思。 */
    fun isText(name: String): Boolean =
        listOf(".yaml", ".yml", ".txt").any { name.endsWith(it, ignoreCase = true) }

    /** 认出编码；GBK、Big5、UTF-16 当场转成 UTF-8（先写到旁边，写完再换上）。返回认出的是哪种。 */
    fun fixInPlace(file: File): Kind {
        val kind = detect(file)
        val charset = when (kind) {
            Kind.GBK -> GB18030
            Kind.BIG5 -> BIG5
            Kind.UTF16 -> Charsets.UTF_16
            else -> return kind
        }
        // 叫 .installing：进程被杀留下的，StorageHousekeeping 下次启动清掉。
        val pending = File(file.parentFile, ".encoding.${java.util.UUID.randomUUID()}.installing")
        try {
            java.io.InputStreamReader(file.inputStream().buffered(), strict(charset)).use { reader ->
                pending.outputStream().buffered().writer(Charsets.UTF_8).use { writer ->
                    val buffer = CharArray(BUFFER)
                    var first = true
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        // UTF-16 的 BOM 由解码器吃掉；别的编码里出现在开头的 U+FEFF 也不带进 UTF-8。
                        val start = if (first && n > 0 && buffer[0] == '\uFEFF') 1 else 0
                        first = false
                        writer.write(buffer, start, n - start)
                    }
                }
            }
            java.nio.file.Files.move(pending.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (e: CharacterCodingException) {
            return Kind.UNKNOWN
        } finally {
            pending.delete()
        }
        return kind
    }

    /** 给用户看的一句；UTF-8 的不说。 */
    fun note(name: String, kind: Kind): String? = when (kind) {
        Kind.UTF8 -> null
        Kind.GBK -> "「$name」存的是 GBK 编码，已转成 UTF-8"
        Kind.BIG5 -> "「$name」存的是 Big5 编码，已转成 UTF-8"
        Kind.UTF16 -> "「$name」存的是 UTF-16 编码，已转成 UTF-8"
        Kind.DAMAGED_UTF8 -> "「$name」有几处不是 UTF-8 的字节，那几处会显示成乱码"
        Kind.UNKNOWN -> "「$name」不是 UTF-8 编码，认不出是哪种，里面的字会显示成乱码；请在电脑上另存为 UTF-8 再导入"
    }

    fun detect(file: File): Kind {
        val head = ByteArray(4)
        // InputStream.readNBytes 要安卓 13，这里自己读满四个字节。
        val headRead = file.inputStream().use { input ->
            var got = 0
            while (got < head.size) {
                val n = input.read(head, got, head.size - got)
                if (n < 0) break
                got += n
            }
            got
        }
        if (headRead >= 2 && ((head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) ||
                (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()))) {
            // FF FE 00 00 是 UTF-32LE 的 BOM：按 UTF-16 解会在每个字后面夹一个 U+0000，不转。
            if (headRead == 4 && head[0] == 0xFF.toByte() && head[2] == 0.toByte() && head[3] == 0.toByte()) return Kind.UNKNOWN
            return if (commonHits(file, Charsets.UTF_16) != null) Kind.UTF16 else Kind.UNKNOWN
        }
        val (multi, bad) = utf8Counts(file)
        if (bad == 0L) return Kind.UTF8
        // 大半是好好的 UTF-8 汉字、夹着几处坏的：是坏了的 UTF-8，不是别的编码（GBK 的字节碰巧凑成 UTF-8 的很少）。
        if (multi > 4 * bad) return Kind.DAMAGED_UTF8
        val gbkCounts = commonHits(file, GB18030)
        val big5Counts = commonHits(file, BIG5)
        val gbk = gbkCounts?.first
        val big5 = big5Counts?.first
        return when {
            // 解出来的字里最常用的字不到四分之一的不当成 GBK、Big5 转：转了就改不回去。韩文 EUC-KR 按 GBK 解得开，
            // 一成多是常用字（480 个里 60 个）；真的中文文字里这五百个字占一半以上，GBK 的五笔词组表 17 个里 14 个。
            gbk != null && mostlyCommon(gbkCounts) && (big5 == null || gbk > 2 * big5) -> Kind.GBK
            big5 != null && mostlyCommon(big5Counts) && (gbk == null || big5 > 2 * gbk) -> Kind.BIG5
            multi >= bad -> Kind.DAMAGED_UTF8
            else -> Kind.UNKNOWN
        }
    }

    /** UTF-8 里成对的多字节字有几个、不成样的字节有几处。 */
    internal fun utf8Counts(file: File): Pair<Long, Long> {
        var multi = 0L
        var bad = 0L
        var need = 0      // 还差几个 10xxxxxx
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                for (i in 0 until n) {
                    val b = buffer[i].toInt() and 0xFF
                    if (need > 0) {
                        if (b and 0xC0 == 0x80) {
                            if (--need == 0) multi++
                            continue
                        }
                        bad++
                        need = 0
                    }
                    when {
                        b < 0x80 -> {}
                        b in 0xC2..0xDF -> need = 1
                        b in 0xE0..0xEF -> need = 2
                        b in 0xF0..0xF4 -> need = 3
                        else -> bad++
                    }
                }
            }
        }
        if (need > 0) bad++
        return multi to bad
    }

    private fun mostlyCommon(counts: Pair<Long, Long>?): Boolean =
        counts != null && counts.first > 0 && counts.first * 4 >= counts.second

    /** 严格按 [charset] 解，解得开时数出最常用的字有几个、不是 ASCII 的字一共几个；解不开返回 null。 */
    private fun commonHits(file: File, charset: Charset): Pair<Long, Long>? = try {
        var hits = 0L
        var wide = 0L
        java.io.InputStreamReader(file.inputStream().buffered(), strict(charset)).use { reader ->
            val buffer = CharArray(BUFFER)
            while (true) {
                val n = reader.read(buffer)
                if (n < 0) break
                for (i in 0 until n) {
                    val c = buffer[i]
                    if (c.code < 0x80 || c == '\uFEFF') continue
                    wide++
                    if (c in COMMON) hits++
                }
            }
        }
        hits to wide
    } catch (e: CharacterCodingException) {
        null
    }

    private fun strict(charset: Charset) = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)

    private const val BUFFER = 64 * 1024
    private val GB18030: Charset = Charset.forName("GB18030")
    private val BIG5: Charset = Charset.forName("Big5")

    /** 最常用的约五百个字，简体和繁体写法都在里面（只用来分 GBK 和 Big5）。 */
    private val COMMON: Set<Char> =
        "的一是不了在人有我他这个们中来上大为和国地到以说时要就出会可也你对生能而子那得于着下自之年过发后作里用道行所然家种事成方多经么去法学如都同现当没动面起看定天分还进好小部其些主样理心她本前开但因只从想实日军者意无力它与长把机十民第公此已工使情明性知全三又关点正业外将两高间由问很最重并物手应战向头文体政美相见被利什二等产或新己制身果加西月话合回特代内信表化老给世位次度门任常先海通教儿原东声提立及比员解水名真论处走义各入几口认条平系气题活更别打女变四神总何电数安少报才结反受目太量再感建务做接必场件计管期市直德资命山金指许统区保至队形社便空决治展马科司五基眼书非则听白却界达光放强即像难且权思王象完设式色路记南品住告类求据程北边死张该交规万取拉格望觉术领共确传师观清今切院让识候带导争运笑飞风步改收根干造言联持组每济车亲极林服快办议往元英士证近失转夫令准布始怎呢存未远叫台单影具罗字爱击流备兵连调深商算质团集百需价花党华城石级整府离况请技际约示复病息究线似官火断精满支视消越器容照须九增研写称企八功吗包片史委乎查轻易早曾除农找装广显吧李标谈吃图念六引历首医局突专费号這個們來爲國說時會對於過發後裏種經麼學現當沒動還進樣開從實軍無與長機關點業將兩間問並應戰頭體見產話內給門兒東聲員論處義幾認條氣題別變總電數報結務場計資許統區隊決馬書則聽卻達強難權設記類據邊張該規萬覺術領確傳師觀讓識帶導爭運飛風乾聯組濟車親極辦議證轉準遠臺單羅愛擊備連調質團價黨華級離況請際約覆線斷滿視須寫稱嗎輕農裝廣顯標談喫圖歷醫專費號為裡".toHashSet()
}
