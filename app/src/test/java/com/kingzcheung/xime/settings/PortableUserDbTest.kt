package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PortableUserDbTest {
    private fun db(name: String = "cyime", header: String = name) = PortableUserDb(name,
        "# Rime user dictionary\n#@/db_name\t$header\n#@/db_type\tuserdb\n#@/tick\t20\n" +
            "dong jing \t东京\tc=13 d=1 t=18\nji \t𠮷\tc=-3 d=1.8e-08 t=9\n")

    @Test fun matchesDesktopAliasesAndKeepsUnknownCodeSystemsOut() {
        val supported = listOf(db(header = "cyime.userdb.txt"), db("wubi86"), db("cyime_cangjie"), db("cyime_quick"))
        assertEquals(supported, PortableUserDb.validate(supported + db("other")))
        val old = PortableUserDb("cyime", "# Rime user dictionary\r\n#@/db_name\tcyime.userdb\r\nni hao \t你好\tc=3\r\n")
        assertEquals(listOf(old), PortableUserDb.validate(listOf(old)))
    }

    @Test fun invalidNamesMetadataRowsAndDuplicatesAreRejectedBeforeMutation() {
        val valid = db()
        fun broken(from: String, to: String) = valid.copy(snapshot = valid.snapshot.replace(from, to))
        for (bad in listOf(
            db("../outside"), db(header = "cyime.userdb/../other"), db(header = "wubi86"),
            broken("cyime", "cyime\n#@/db_name\tcyime"), broken("cyime", "cyime\r../other"),
            broken("#@/db_name", "# no comment\n#@/db_name"), broken("userdb", "tabledb"),
            broken("东京", "东\u0000京"), broken("东京", "东\u001a京"), broken("c=13", "c=-2147483648"),
            broken("d=1 ", "d=Infinity "), broken("c=13", "c=?"), broken("dong jing ", "\u0001/db_name"),
        )) assertThrows(IllegalArgumentException::class.java) { PortableUserDb.validate(listOf(bad)) }
        for (other in listOf(valid, db("CYIME"), db("rime_ice"))) {
            assertThrows(IllegalArgumentException::class.java) { PortableUserDb.validate(listOf(valid, other)) }
            assertThrows(IllegalArgumentException::class.java) { PortableUserDb.validate(listOf(other, valid)) }
        }
    }

    // 五笔、仓颉、速成会自动造词组，引擎存的时候在编码前加 DEL + enc + US。以前有一条就整份备份不了，电脑的也恢复不进来。
    @Test fun phrasesMadeByTableSchemasAreKept() {
        val head = "# Rime user dictionary\n#@/db_name\twubi86\n#@/db_type\tuserdb\n#@/tick\t20\n"
        val made = PortableUserDb("wubi86", head + "\u007Fenc\u001Fdftr \t砖鹅\tc=1 d=1 t=18 l=1\nwqvb \t你好\tc=3 d=1 t=18\n")
        assertEquals(listOf(made), PortableUserDb.validate(listOf(made)))
        assertEquals(made.snapshot to 0, PortableUserDb.readable(made.snapshot))
        for (code in listOf("\u007Fenc\u001F", "\u007Fenc\u001F \u001F", "\u007Fabc\u001Fdftr ", "a\u007Fenc\u001Fdftr ")) {
            val bad = made.copy(snapshot = "$head$code\t砖鹅\tc=1 d=1 t=18\n")
            assertThrows(IllegalArgumentException::class.java) { PortableUserDb.validate(listOf(bad)) }
        }
    }

    @Test fun oneUnreadableRowIsLeftOutOfTheExportInsteadOfFailingIt() {
        val good = db()
        val rows = listOf("ni \t\uFFFD\tc=1 d=1 t=1", "ni \t你\tc=1 d=inf t=1", "ni hao", "", "\u0001x \t你\tc=1", "ni \t你\r\tc=1")
        val (text, skipped) = PortableUserDb.readable(good.snapshot + rows.joinToString("\n", postfix = "\n"))
        assertEquals(good.snapshot, text)
        assertEquals(rows.size, skipped)
        assertEquals(listOf(good), PortableUserDb.validate(listOf(good.copy(snapshot = text))))
    }
}
