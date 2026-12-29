package com.kingzcheung.xime.settings

import com.kingzcheung.xime.association.LearnedSequence
import com.kingzcheung.xime.association.PersonalLearningData
import com.kingzcheung.xime.association.PersonalContinuation
import kotlinx.serialization.json.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PortableBackupTest {
    @get:Rule val temp = TemporaryFolder()
    private val typing = PortableBackup.Typing(true, false, true, false)
    private val cell = PortableBackup.cell("旅行词库", true, listOf(DictEntry("东京", "dong jing", 333)))
    private val phrase = PortableBackup.Phrase("dz", "我的地址")
    private val learning = PersonalLearningData(
        bigrams = listOf(LearnedSequence(listOf("东", "京"), 13)),
        phrases = listOf(PersonalContinuation("东京", "大学", 7)),
    )

    @Test fun phoneUsesExplicitNullToProtectOldDesktopsAndOnlyIncludesOptedInData() {
        val json = JSONObject(PortableBackup.encode(typing, emptyList(), null, emptyList()))
        assertEquals(setOf("schema", "source", "preferences", "typing", "phrases"), json.keys().asSequence().toSet())
        assertEquals("android", json.getString("source"))
        assertTrue(json.has("preferences") && json.isNull("preferences"))
        assertEquals(0, json.getJSONArray("phrases").length())
        assertEquals(typing, PortableBackup.decode(json.toString()).typing)
    }

    @Test fun desktopBackupKeepsLearningAndUsesEditedWeightsWithoutDisabledWords() {
        val rows = "东京\tdong jing\t333\n大学\tda xue\t11\toff\n"
        val hash = CellDictionaryStore.digest(rows.toByteArray())
        val oldId = "f".repeat(64)
        val learned = JSONObject.quote(learning.encode())
        val edited = JSONObject.quote(rows)
        val text = """{"schema":1,"preferences":{"Theme":"dark"},"phrases":[{"Code":"dz","Text":"我的地址"}],
            "typing":{"Prediction":true,"Continuous":false,"MixedInput":true,"NeighborCorrection":false,"Stats":true},
            "personal":{"learning":$learned,"dictionaries":[{
                "Pack":{"Id":"$oldId","Name":"旅行词库","Count":2,"Enabled":true,"Weight":100,"ContentId":"$hash"},
                "Original":"以前\tyi qian\t2\n","Edited":$edited}],"rime_userdb":[]}}"""
        val result = PortableBackup.decode(text)
        assertEquals(typing, result.typing)
        assertEquals(listOf(phrase), result.phrases)
        assertEquals(learning, result.learning)
        assertEquals(listOf(cell), result.cells)
        assertThrows(IllegalArgumentException::class.java) { PortableBackup.decode(text.replace("333", "334")) }
    }

    @Test fun olderDesktopDocumentDoesNotResetTypingAndUneditedRowsUseThePackWeight() {
        val id = "b".repeat(64)
        val result = PortableBackup.decode("""{"schema":1,"preferences":{},"phrases":[],"personal":{
            "learning":null,"dictionaries":[{"Pack":{"Id":"$id","Name":"旅行词库","Count":1,
            "Enabled":true,"Weight":333,"ContentId":""},"Original":"东京\tdong jing\t100\n","Edited":null}]}}""")
        assertNull(result.typing)
        assertEquals(listOf(cell), result.cells)
    }

    private val snapshot = PortableUserDb("cyime", "# Rime user dictionary\n#@/db_name\tcyime.userdb\n" +
        "#@/db_type\tuserdb\n#@/tick\t18\ndong jing \t东京\tc=13 d=1 t=18\n")
    private val shared = buildJsonObject {
        put("Theme", "light")
        put("Accent", "blue")
        put("FontSize", 21)
        put("PreeditPosition", "candidate")
        put("CandidateComments", "auto")
        put("PairedSymbols", true)
        put("SwipeUpHints", true)
        put("KeySound", false)
    }

    @Test fun snapshotsAndWeightedPhrasesRoundTripWithoutBecomingAssociationData() {
        val weighted = phrase.copy(Weight = 321)
        val text = PortableBackup.encode(typing, listOf(weighted), null, emptyList(), listOf(snapshot), shared)
        val plan = PortableBackup.decode(text)
        assertEquals(listOf(snapshot), plan.databases)
        assertEquals(listOf(weighted), plan.phrases)
        assertNull(plan.learning)
        assertEquals(shared, JsonObject(plan.changes.input + plan.changes.display))
        val personalOnly = plan.select(false, false, true)
        assertFalse(personalOnly.hasInput)
        assertFalse(personalOnly.hasDisplay)
        assertTrue(personalOnly.hasPersonal)
        assertFalse(plan.select(true, true, false).hasPersonal)
        assertThrows(IllegalArgumentException::class.java) { PortableBackup.decode(text.replace("cyime.userdb", "wubi86.userdb")) }
    }

    @Test fun onlyExplicitCompatiblePreferencesCanComeFromOtherDevices() {
        for (source in listOf("ios", "harmonyos")) {
            val plan = PortableBackup.decode("""{"schema":1,"source":"$source","preferences":null,"phrases":[],
                "shared":{"Prediction":false,"Theme":"system","Accent":"../../other","FontSize":999,"KeySound":"true",
                "password":"secret","current_schema":"bad","CandidateComments":"not-valid"}}""")
            assertNull(plan.typing)
            assertEquals(setOf("Prediction"), plan.changes.input.keys)
            assertEquals(setOf("Theme"), plan.changes.display.keys)
        }
        val plan = PortableBackup.decode("""{"schema":1,"preferences":{"Theme":"dark","FontSize":20,
            "TraditionalOutput":true,"InputScheme":"wubi","BackupIncludePersonal":true},"phrases":[]}""")
        assertEquals(setOf("TraditionalOutput"), plan.changes.input.keys)
        assertEquals(setOf("FontSize", "Theme"), plan.changes.display.keys)
        assertFalse(plan.hasPersonal)
    }

    @Test fun mergedPacksRetainWeightsAndLocalSelectionOnRepeatedImport() {
        val store = CellDictionaryStore(temp.newFolder())
        val text = PortableBackup.encode(typing, listOf(phrase), learning, listOf(cell))
        val plan = PortableBackup.decode(text)
        assertEquals(learning, plan.learning)
        assertEquals(1, store.mergePortable(plan.cells))
        val id = store.read().installed.single().id
        assertTrue(id in store.read().selected)
        assertTrue(store.read().applied.isEmpty())
        assertEquals(listOf(DictEntry("东京", "dong jing", 333)), DictionaryExportSources.packWords(store, id))
        store.select(id, false)
        assertEquals(0, store.mergePortable(plan.cells))
        assertTrue(store.read().selected.isEmpty())
        assertEquals(1, store.read().installed.size)
    }

    @Test fun exchangeRealDesktopFilesWhenAnOutputDirectoryIsProvided() {
        val output = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        val directory = File(output)
        check(directory.isDirectory || directory.mkdirs())
        val native = File(directory, "native.userdb.txt")
        val live = if (native.isFile) PortableUserDb("cyime", native.readText()) else snapshot
        val text = PortableBackup.encode(typing, listOf(phrase), learning, listOf(cell), listOf(live), shared)
        assertEquals(live, PortableBackup.decode(text).databases.single())
        File(directory, "android.json").writeText(text)
        for (name in listOf("linux.json", "windows.json")) {
            val file = File(directory, name)
            if (!file.isFile) continue
            val plan = PortableBackup.decode(file.readText())
            assertNotNull(name, plan.typing)
            assertTrue(name, plan.hasDisplay)
            assertTrue(name, plan.phrases.isNotEmpty())
            if (name == "windows.json" && native.isFile) {
                assertEquals(live, plan.databases.single())
                assertEquals("light", plan.changes.display.getValue("Theme").jsonPrimitive.content)
                assertEquals("blue", plan.changes.display.getValue("Accent").jsonPrimitive.content)
                assertEquals(21, plan.changes.display.getValue("FontSize").jsonPrimitive.int)
                assertEquals(cell, plan.cells.single())
                assertEquals(7, (plan.learning!!.continuations + plan.learning.phrases)
                    .single { it.context == "东京" && it.text == "大学" }.count)
            }
        }
    }

    @Test fun rejectsIncompleteOrEmptyDocumentsBeforeMerging() {
        for (text in listOf(
            """{"schema":1,"preferences":{},"phrases":[]}""",
            """{"schema":1,"source":"android","preferences":null,"phrases":[],"typing":{"Prediction":false}}""",
            """{"schema":1,"preferences":null,"phrases":[{"Code":"a","Text":"我"}]}""",
            PortableBackup.encode(typing, listOf(phrase), learning, listOf(cell)).replace("dong jing", "bad/path"),
        )) assertThrows(Exception::class.java) { PortableBackup.decode(text) }
    }

    @Test fun userDbSnapshotsWithLongEvidenceFieldRoundTripAndRejectInvalidValues() {
        // #1156：1.16.12 起 UserDbValue::Pack() 输出可选的 l=<lee> 长期证据字段，导出和导入必须接受。
        val withLongEvidence = PortableUserDb(
            "cyime",
            "# Rime user dictionary\n#@/db_name\tcyime.userdb\n#@/db_type\tuserdb\n#@/tick\t42\n" +
                "ni hao \t你好\tc=3 d=1.5 t=42 l=2.75\n" +
                "ce shi \t测试\tc=1 d=0.5 t=40 l=0\n" +
                "ke xue \t科学\tc=2 d=1.2e-05 t=41 l=1.5e-06\n" +
                "jiu ban \t旧版\tc=4 d=2 t=10\n" +
                // 2026-12-20：r=（这组按键上最近的选择）和以后再加的字段也要认，不然选词记录导不出来。
                "zi ge \t资格\tc=30 d=3.2 t=42 l=28.5 r=15.7\n" +
                "yi ge \t一个\tc=0 d=0.1 t=41 l=0.1 r=0.1 z=2e-03\n",
        )
        val encoded = PortableBackup.encode(typing, emptyList(), null, emptyList(), listOf(withLongEvidence))
        val decoded = PortableBackup.decode(encoded)
        assertEquals(listOf(withLongEvidence), decoded.databases)

        // 负数或非有限 l= 仍必须拒绝。
        for (bad in listOf("c=1 d=1 t=1 l=-0.5", "c=1 d=1 t=1 l=NaN", "c=1 d=1 t=1 l=inf", "c=1 d=1 t=1 l=1 r=-2",
            "c=1 d=1 t=1 l=1 r=", "c=1 d=1 t=1 l=1  r=1", "c=1 d=1 t=1 R=1", "c=1 d=1 t=1 l=1 r=1e999")) {
            val broken = PortableUserDb(
                "cyime",
                "# Rime user dictionary\n#@/db_name\tcyime.userdb\n#@/db_type\tuserdb\n#@/tick\t1\nni \t你\t$bad\n",
            )
            assertThrows(bad, IllegalArgumentException::class.java) { PortableUserDb.validate(listOf(broken)) }
        }
    }

    /** 新字段写在下一行：1.16.13 只认到 l= 的写法也读得了整份备份；导入时接回原来那一行，一个字不差。 */
    @Test fun fieldsOlderVersionsDoNotKnowTravelOnTheirOwnLine() {
        val head = "# Rime user dictionary\n#@/db_name\tcyime\n#@/db_type\tuserdb\n#@/tick\t42\n"
        val snapshot = head + "ni hao \t你好\tc=3 d=1.5 t=42 l=2.75\n" +
            "zi ge \t资格\tc=30 d=3.2 t=42 l=28.5 r=15.7\n" +
            "yi ge \t一个\tc=0 d=0.1 t=41 r=0.1 z=2e-03\n" +
            "jiu ban \t旧版\tc=4\n#@/x/a\tb\n"
        val moved = PortableUserDb.forOlderVersions(snapshot)
        val oldValue = Regex("""c=(-?[0-9]+)(?: d=([0-9.eE+\-]+) t=([0-9]+)(?: l=([0-9.eE+\-]+))?)?""")
        for (row in moved.trimEnd().lines().filterNot { it.startsWith("#") })
            assertTrue(row, oldValue.matches(row.substringAfterLast('\t')))
        assertEquals(snapshot, PortableUserDb.withNewFields(moved))
        val record = PortableUserDb("cyime", moved)
        assertEquals(listOf(record), PortableUserDb.validate(listOf(record)))
        for (bad in listOf(head + "#+ r=1\n", head + "ni \t你\tc=1 d=1 t=1\n#+ r=-1\n", head + "ni \t你\tc=1 d=1 t=1\n#+ r=1e999\n",
            head + "ni \t你\tc=1 d=1 t=1\n#+ r=1\n#+ z=1\n", head + "ni \t你\tc=1 d=1 t=1\n#+\n"))
            assertThrows(bad, IllegalArgumentException::class.java) { PortableUserDb.validate(listOf(PortableUserDb("cyime", bad))) }
    }
}
