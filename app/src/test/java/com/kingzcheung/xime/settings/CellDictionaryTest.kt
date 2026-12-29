package com.kingzcheung.xime.settings

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CellDictionaryTest {
    @get:Rule val temp = TemporaryFolder()
    private fun store() = CellDictionaryStore(temp.newFolder())
    private val pack = CellDictionaryRime.packName("rime_ice")

    @Test fun reimportingAnAppliedDictionaryRepairsLegacyWeightsAndRequiresDeployment() {
        val store = store()
        val source = "---\nname: demo\nversion: \"1\"\n...  \n测试\tce shi\t5000\n低权\tdi quan\t3\n缺省\tque sheng\n"
        val entry = store.installFile(source.byteInputStream())
        val ids = setOf(entry.id)
        store.select(entry.id, true)
        store.markApplied(ids)
        // 模拟旧版已选中且已应用，旧转换器已标为保留权重，但实际上写成了 100。
        val file = store.dictionaryFile(entry.id)
        val correct = file.readText()
        assertTrue(correct.endsWith("测试\tce shi\t5000\n低权\tdi quan\t3\n缺省\tque sheng\t100\n"))
        file.writeText(correct.replace("\t5000\n", "\t100\n").replace("\t3\n", "\t100\n"))
        val legacy = store.read().copy(installed = listOf(entry.copy(weightFormat = 0)))
        File(store.directory, "state.json").writeText(kotlinx.serialization.json.Json.encodeToString(
            CellDictionaryState.serializer(), legacy))
        assertFalse(store.read().pending)

        assertEquals(entry.id, store.installFile(source.byteInputStream()).id)
        assertEquals(correct, file.readText())
        val reopened = CellDictionaryStore(store.directory)
        assertEquals(ids, reopened.read().selected)
        assertEquals(ids, reopened.read().applied)
        assertTrue(reopened.read().pending)
        assertThrows(IllegalStateException::class.java) {
            reopened.activate(ids, false) { _, _, _ -> error("模拟部署失败") }
        }
        assertTrue(reopened.read().pending)
        reopened.activate(ids, false) { _, _, _ -> }
        assertFalse(reopened.read().pending)
        reopened.installFile(source.byteInputStream())
        assertFalse(reopened.read().pending)
    }

    @Test fun convertingAnUnchangedAppliedDictionaryDoesNotRequireAnotherDeployment() {
        val store = store()
        val source = "---\nname: demo\nversion: \"1\"\n...\n测试\tce shi\t5000\n"
        val id = store.install(source.toByteArray()).id
        store.select(id, true)
        store.markApplied(setOf(id))
        assertEquals(id, store.installFile(source.byteInputStream()).id)
        assertFalse(store.read().pending)
    }

    @Test fun `selection is persistent but activation is explicit and downloads start disabled`() {
        val store = store()
        val entry = store.install(scelFixture())
        assertTrue(store.read().selected.isEmpty())
        store.select(entry.id, true)
        val reopened = CellDictionaryStore(store.directory)
        assertTrue(reopened.read().pending)
        assertTrue(reopened.read().applied.isEmpty())
        reopened.markApplied(setOf(entry.id))
        assertFalse(reopened.read().pending)
        reopened.select(entry.id, false)
        assertTrue(reopened.read().pending)
        assertEquals(setOf(entry.id), reopened.read().applied)
    }

    @Test fun `duplicate imports preserve selection and invalid downloads cannot damage installed words`() {
        val store = store()
        val offer = CellDictionaryCatalog.offers.first()
        val entry = store.install(scelFixture(), offer)
        store.select(entry.id, true)
        assertEquals(entry, store.install(scelFixture(), offer))
        assertThrows(Exception::class.java) { store.install(byteArrayOf(1, 2)) }
        assertEquals(listOf(entry), store.read().installed)
        assertEquals(setOf(entry.id), store.read().selected)
        assertTrue(store.dictionaryFile(entry.id).readText().contains("你好\tni hao"))
        assertThrows(IllegalArgumentException::class.java) { store.dictionaryFile("../../unsafe") }
    }

    @Test fun `unavailable dictionaries cannot be selected or partially applied`() {
        val store = store()
        assertThrows(IllegalArgumentException::class.java) { store.select("sogou_999", true) }
        val rime = temp.newFolder()
        val custom = File(rime, "t9_pinyin.custom.yaml").apply { writeText("patch:\n  x: y\n") }
        assertThrows(IllegalArgumentException::class.java) {
            CellDictionaryRime.prepare(rime, store, listOf(SchemaMeta("t9_pinyin", "九键")), setOf("sogou_999"))
        }
        assertEquals("patch:\n  x: y\n", custom.readText())
    }

    @Test fun `managed append preserves personal dictionaries and unrelated user patches`() {
        for (source in listOf("# header\npatch:\n  \"translator/packs\": [user_simp, extra]\n  other: 42\n",
            "patch:\r\n    translator/packs:\r\n      - user_simp\r\n    other: 42\r\n",
            "patch:\n  translator:\n    dictionary: rime_ice\n    packs: [user_simp]\n")) {
            val patched = CellDictionaryRime.patch(source, pack)
            assertTrue(patched.contains(pack))
            assertEquals(patched, CellDictionaryRime.patch(patched, pack))
            assertEquals(source, CellDictionaryRime.patch(patched, null))
        }
    }

    @Test fun `new patch works without a patch block and unsupported yaml is left alone`() {
        for (source in listOf("", "# comment\n", "other: 42\n...\n", "patch:")) {
            assertTrue(CellDictionaryRime.patch(source, pack).contains(pack))
        }
        for (source in listOf("patch: {other: 42}", "patch:\n  translator/packs/+: [someone_else]\n",
            "patch:\n  translator/packs/@next: someone_else\n")) {
            assertThrows(Exception::class.java) { CellDictionaryRime.patch(source, pack) }
        }
    }

    @Test fun `packs follow language scheme and primary dictionary rather than layout`() {
        val store = store()
        val entry = store.install(scelFixture())
        val rime = temp.newFolder()
        val schemas = listOf(SchemaMeta("t9_pinyin", "九键"), SchemaMeta("pinyin_simp", "拼音"),
            SchemaMeta("double_pinyin_flypy", "双拼"), SchemaMeta("luna_pinyin", "明月"),
            SchemaMeta("japanese", "日语"), SchemaMeta("wubi86", "五笔"), SchemaMeta("custom_unknown", "未知"))
        schemas.forEach { schema ->
            File(rime, "${schema.schemaId}.schema.yaml").writeText("translator:\n  dictionary: ${if (schema.schemaId == "luna_pinyin") "luna_pinyin" else "rime_ice"}\n  packs: [user_simp]\n")
        }
        File(rime, "pinyin_simp.custom.yaml").writeText("# user notes only\n")
        val bindings = CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id))
        assertEquals(4, bindings.size)
        assertEquals(2, bindings.map { it.pack }.distinct().size)
        assertFalse(File(rime, "japanese.custom.yaml").exists())
        assertFalse(File(rime, "wubi86.custom.yaml").exists())
        assertTrue(File(rime, "$pack.dict.yaml").readText().contains("cyime_cells/cell_${entry.id}"))
        assertTrue(File(rime, "cyime_cells/cell_${entry.id}.dict.yaml").readText().contains("你好\tni hao"))
        val before = File(rime, "$pack.dict.yaml").lastModified()
        CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id))
        assertEquals(before, File(rime, "$pack.dict.yaml").lastModified())
        CellDictionaryRime.prepare(rime, store, schemas, emptySet())
        assertFalse(File(rime, "t9_pinyin.custom.yaml").readText().contains(pack))
        assertTrue(File(rime, "pinyin_simp.custom.yaml").readText().startsWith("# user notes only\n"))
    }

    @Test fun `english words get a table per keyboard beside the bundled english`() {
        val store = store()
        val entry = store.install("你好 ni hao\nAme\nN0tail\n".toByteArray())
        assertEquals(2, entry.english)
        val rime = temp.newFolder()
        val schemas = listOf(SchemaMeta("t9_pinyin", "九键"), SchemaMeta("pinyin_14jian", "14键"), SchemaMeta("rime_ice", "拼音"))
        schemas.forEach { File(rime, "${it.schemaId}.schema.yaml").writeText("translator:\n  dictionary: rime_ice\n") }
        CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id))
        assertFalse(File(rime, "rime_ice.custom.yaml").readText().contains(CellDictionaryEnglish.NAMESPACE))
        assertTrue(File(rime, "rime_ice.custom.yaml").readText().contains("translator/packs/+"))
        CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id), includeEnglish = true)
        for ((schema, kind) in listOf("t9_pinyin" to CellDictionaryEnglish.Kind.T9,
                "pinyin_14jian" to CellDictionaryEnglish.Kind.MERGED, "rime_ice" to CellDictionaryEnglish.Kind.ALPHABETIC)) {
            val custom = File(rime, "$schema.custom.yaml").readText()
            assertTrue(custom.contains("${kind.translator}@cyime_cells_en"))
            assertTrue(custom.contains("\"schema/dependencies/+\": [\"${kind.chineseDictionary}\"]"))
            assertTrue(File(rime, "${kind.chineseDictionary}.schema.yaml").readText().contains("dictionary: ${kind.chineseDictionary}"))
        }
        assertTrue(File(rime, "user_cyime_cells_enzh9.dict.yaml").readText().contains("Ame\t263\t"))
        assertTrue(File(rime, "user_cyime_cells_enzh9.dict.yaml").readText().contains("N0tail\t608245\t"))
        val k14 = File(rime, "user_cyime_cells_enzh14.dict.yaml").readText()
        assertTrue(k14.contains("Ame\tAmE\t") && !k14.contains("N0tail"))  // 14 keys have no digits
        assertTrue(File(rime, "user_cyime_cells_enzh26.dict.yaml").readText().contains("Ame\tame\t"))
        CellDictionaryRime.prepare(rime, store, schemas, emptySet())
        assertFalse(File(rime, "rime_ice.custom.yaml").readText().contains("cyime_cells_en"))
        store.remove(entry.id)
        assertTrue(store.englishWords(entry.id).isEmpty())
    }

    @Test fun `imported english words work in direct English and cyime_english even when Chinese-keyboard switch is off`() {
        val store = store()
        val entry = store.install("Ame\nTensorRT\nKubernetes\n".toByteArray())
        assertEquals(3, entry.english)
        // 未应用前英文直接输入不给词。
        assertTrue(store.englishCompletions("ten", 5).isEmpty())
        // 应用词库但「分类词库英文候选」（仅管中文键盘）保持默认关：英文直接输入仍应补全出导入的英文词。
        store.select(entry.id, true)
        store.markApplied(setOf(entry.id))
        assertFalse(store.read().appliedEnglish)
        assertEquals(listOf("TensorRT"), store.englishCompletions("ten", 5))
        assertEquals(listOf("Kubernetes"), store.englishCompletions("kub", 5))
        // 英文单词方案（cyime_english）同样直接挂载 user_cyime_cells_en26，而中文 rime_ice 保持未挂载。
        val rime = temp.newFolder()
        val schemas = listOf(SchemaMeta("rime_ice", "拼音"), SchemaMeta(InputModes.ENGLISH_WORDS, "英文单词"))
        schemas.forEach { File(rime, "${it.schemaId}.schema.yaml").writeText("translator:\n  dictionary: ${it.schemaId}\n") }
        CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id), includeEnglish = false)
        assertFalse(File(rime, "rime_ice.custom.yaml").readText().contains(CellDictionaryEnglish.NAMESPACE))
        val enCustom = File(rime, "${InputModes.ENGLISH_WORDS}.custom.yaml").readText()
        assertTrue(enCustom.contains("table_translator@cyime_cells_en"))
        assertTrue(enCustom.contains("\"schema/dependencies/+\": [\"user_cyime_cells_en26\"]"))
        assertTrue(File(rime, "user_cyime_cells_en26.dict.yaml").readText().contains("TensorRT\ttensorrt\t"))
        // 取消应用后同步清理 cyime_english.custom.yaml 与英文补全。
        CellDictionaryRime.prepare(rime, store, schemas, emptySet(), includeEnglish = false)
        assertFalse(File(rime, "${InputModes.ENGLISH_WORDS}.custom.yaml").readText().contains(CellDictionaryEnglish.NAMESPACE))
        store.markApplied(emptySet())
        assertTrue(store.englishCompletions("ten", 5).isEmpty())
    }

    @Test fun optionalEnglishSelectionRollsBackIndependentlyOfChineseDictionaries() {
        val store = store()
        val entry = store.install("你好 ni hao\nAme\n".toByteArray())
        val ids = setOf(entry.id)
        store.select(entry.id, true)
        store.markApplied(ids)
        assertFalse(store.read().selectedEnglish)
        store.selectEnglish(true)
        val attempts = mutableListOf<Pair<Set<String>, Boolean>>()
        assertThrows(IllegalStateException::class.java) {
            store.activate(ids, true) { active, english, _ ->
                attempts += active to english
                if (english) error("optional translator failed")
            }
        }
        assertEquals(listOf(ids to true, ids to false), attempts)
        assertEquals(ids, store.read().applied)
        assertFalse(store.read().appliedEnglish)
        assertTrue(store.read().pending)
        store.selectEnglish(false)
        assertFalse(store.read().pending)
    }

    /** 「我的短语」有词条时 CyIME 自己往方案里追加 custom_phrase 翻译器；和带英文词的词库同时开时不能互相挡住。 */
    @Test fun `english words merge beside the custom phrase translator`() {
        val phrase = "patch:\n  \"engine/translators/+\":\n    - table_translator@custom_phrase\n  \"custom_phrase\":\n    dictionary: \"\"\n"
        for (kind in CellDictionaryEnglish.Kind.entries) {
            val patched = CellDictionaryRime.patch(phrase, pack, kind)
            assertTrue(patched.contains("table_translator@custom_phrase"))
            assertTrue(patched.contains("${kind.translator}@cyime_cells_en"))
            if (kind != CellDictionaryEnglish.Kind.T9) assertTrue(patched.contains("\"engine/translators/@next\": \"${kind.translator}@cyime_cells_en\""))
            assertEquals(patched, CellDictionaryRime.patch(patched, pack, kind))
            assertEquals(phrase, CellDictionaryRime.patch(patched, null))
        }
        val full = phrase + "  \"engine/translators/@next\": other\n"
        assertTrue(CellDictionaryRime.patch(full, pack, CellDictionaryEnglish.Kind.ALPHABETIC).contains("engine/translators/@after last"))
        val occupied = full + "  \"engine/translators/@after last\": another\n"
        assertThrows(IllegalArgumentException::class.java) { CellDictionaryRime.patch(occupied, pack, CellDictionaryEnglish.Kind.ALPHABETIC) }
        assertTrue(CellDictionaryRime.patch(full, pack, CellDictionaryEnglish.Kind.T9).contains("@before last"))
    }

    @Test fun `unsupported later schema does not leave earlier schema partially edited`() {
        val rime = temp.newFolder()
        val store = store()
        val entry = store.install(scelFixture())
        val schemas = listOf(SchemaMeta("t9_pinyin", "九键"), SchemaMeta("pinyin_simp", "拼音"))
        schemas.forEach { File(rime, "${it.schemaId}.schema.yaml").writeText("translator:\n  dictionary: rime_ice\n") }
        File(rime, "pinyin_simp.custom.yaml").writeText("patch: {translator/packs: [custom]}\n")
        assertThrows(Exception::class.java) { CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id)) }
        assertFalse(File(rime, "t9_pinyin.custom.yaml").exists())
        assertFalse(File(rime, "$pack.dict.yaml").exists())
    }

    @Test fun `failed engine activation restores old packs and retains pending switches for retry`() {
        val store = store()
        val entry = store.install(scelFixture())
        store.select(entry.id, true)
        val engineCalls = mutableListOf<Set<String>>()
        assertThrows(IllegalStateException::class.java) {
            store.activate(setOf(entry.id), true) { ids, english, _ ->
                engineCalls += ids
                assertEquals(ids.isNotEmpty(), english)
                if (ids.isNotEmpty()) error("native pack compilation failed")
            }
        }
        assertEquals(listOf(setOf(entry.id), emptySet<String>()), engineCalls)
        assertTrue(store.read().applied.isEmpty())
        assertTrue(store.read().pending)
        store.activate(setOf(entry.id), false) { _, _, _ -> }
        assertFalse(store.read().pending)
        store.select(entry.id, false)
        store.activate(emptySet(), false) { _, _, _ -> }
        assertTrue(store.read().applied.isEmpty())
    }

    @Test fun `missing cached file can be disabled or repaired without losing its enabled state`() {
        val store = store()
        val bytes = scelFixture()
        val entry = store.install(bytes)
        store.select(entry.id, true)
        store.markApplied(setOf(entry.id))
        assertTrue(store.dictionaryFile(entry.id).delete())
        store.select(entry.id, false)
        assertTrue(store.read().selected.isEmpty())
        assertEquals(entry, store.install(bytes))
        assertTrue(store.dictionaryFile(entry.id).isFile)
        assertEquals(1, store.read().installed.size)
        assertEquals(setOf(entry.id), store.read().applied)
    }

    @Test fun `new installs start with no built-in dictionary switched on`() {
        assertTrue(CellDictionaryCatalog.builtins.none { it.defaultOn })
        val store = store()
        val builtin = CellDictionaryCatalog.builtins.single { it.id == "builtin_arknights" }
        store.installBuiltin(builtin, "---\nname: cell_builtin_arknights\n...\n解手流\tjie shou liu\t1200\n")
        assertTrue(store.read().selected.isEmpty())
        assertTrue(store.read().applied.isEmpty())
    }

    @Test fun `an install that already has 明日方舟 on keeps it on after the default changed`() {
        val store = store()
        val v1 = "---\nname: cell_builtin_arknights\n...\n解手流\tjie shou liu\t1200\n"
        // 1.12.13–1.15.68 shipped it default-on: seeded and switched on once.
        store.installBuiltin(BuiltinCellDictionary("builtin_arknights", "明日方舟", "电子游戏", defaultOn = true), v1)
        store.installBuiltin(CellDictionaryCatalog.builtins.single { it.id == "builtin_arknights" }, v1 + "四星队\tsi xing dui\t1200\n")
        assertEquals(setOf("builtin_arknights"), store.read().selected)
        assertEquals(setOf("builtin_arknights"), store.read().applied)
    }

    @Test fun `built-in dictionary is on by default once and a user switch-off survives app updates`() {
        val store = store()
        val builtin = BuiltinCellDictionary("builtin_arknights", "明日方舟", "电子游戏", defaultOn = true)
        val v1 = "---\nname: cell_builtin_arknights\n...\n解手流\tjie shou liu\t1200\n"
        store.installBuiltin(builtin, v1)
        assertEquals(setOf(builtin.id), store.read().selected)
        assertEquals(setOf(builtin.id), store.read().applied)
        assertEquals(1, store.read().installed.single().count)
        store.select(builtin.id, false)
        store.markApplied(emptySet())
        val v2 = v1 + "四星队\tsi xing dui\t1200\n"
        store.installBuiltin(builtin, v2)
        assertTrue(store.read().selected.isEmpty())
        assertTrue(store.read().applied.isEmpty())
        assertEquals(2, store.read().installed.single().count)
        assertEquals(v2, store.dictionaryFile(builtin.id).readText())
    }

    @Test fun `other built-in dictionaries start off and carry their english words`() {
        val store = store()
        val builtin = BuiltinCellDictionary("builtin_dota2", "Dota2", "电子游戏")
        store.installBuiltin(builtin, "---\nname: cell_builtin_dota2\n...\n敌法师\tdi fa shi\t100\n", listOf("Ame", "BKB"))
        assertTrue(store.read().selected.isEmpty())
        assertEquals(2, store.read().installed.single().english)
        assertEquals(listOf("Ame", "BKB"), store.englishWords(builtin.id))
    }

    @Test fun `every bundled dictionary is a valid pinyin table with one syllable per character`() {
        for (builtin in CellDictionaryCatalog.builtins) {
            val text = File("src/main/assets/${builtin.asset}").readText()
            assertTrue(builtin.id, text.contains("\nname: cell_${builtin.id}\n"))
            val rows = text.substringAfter("\n...\n").lines().filter { it.isNotBlank() }.map { it.split('\t') }
            assertTrue(builtin.id, rows.size >= 200)
            rows.forEach { (word, code) -> assertEquals("${builtin.id} $word", word.length, code.split(' ').size) }
            val english = File("src/main/assets/${builtin.englishAsset}")
            if (english.isFile) assertTrue(english.readLines().all { it.isNotBlank() && it.all { c -> c.code < 128 } })
        }
    }

    @Test fun `bundled arknights dictionary is a valid pinyin table with the core community terms`() {
        val text = File("src/main/assets/cell_dictionaries/cell_builtin_arknights.dict.yaml").readText()
        assertTrue(text.contains("\nname: cell_builtin_arknights\n"))
        val rows = text.substringAfter("\n...\n").lines().filter { it.isNotBlank() }.map { it.split('\t') }
        assertTrue(rows.size > 1000)
        val syllable = Regex("[a-z]{1,6}")
        rows.forEach { row ->
            assertEquals(row.toString(), 3, row.size)
            val codes = row[1].split(' ')
            assertEquals(row.toString(), row[0].length, codes.size)
            assertTrue(row.toString(), codes.all(syllable::matches) && row[2].toInt() > 0)
        }
        assertEquals(rows.size, rows.map { it[0] to it[1] }.distinct().size)
        val words = rows.groupBy({ it[0] }, { it[1] })
        for ((word, code) in listOf("无精二" to "wu jing er", "精一1级" to "jing yi yi ji", "四星队" to "si xing dui",
            "解手流" to "jie shou liu", "精二90级" to "jing er jiu shi ji", "无A组" to "wu a zu",
            "卫戍协议" to "wei shu xie yi", "重装" to "zhong zhuang")) {
            assertEquals(word, code, words[word]?.first())
        }
        assertEquals(listOf("wei shi dai er", "wei shen dai er"), words["维什戴尔"])
    }

    /** 11-03: 万象's 49 MB base list hit the 16 MB in-memory limit. Larger than 16 MB, streamed to disk and copied. */
    @Test fun `a list over 16 MB imports from a stream and applies as a file copy`() {
        val store = store()
        val words = listOf("阿爸\tā bà", "阿坝\tā bà", "三月\tsān yuè", "世界\tshì jiè")
        val header = "# Rime dictionary\n---\nname: jichu\nversion: \"LTS\"\nsort: by_weight\n...\n"
        val lines = 900_000  // about 18 MB
        val size = header.toByteArray().size.toLong() +
            (0 until lines).sumOf { (words[it % words.size] + "\t$it\n").toByteArray().size.toLong() }
        assertTrue(size > ScelDictionary.MAX_BYTES)
        val input = object : java.io.InputStream() {
            var line = -1
            var current = header.toByteArray()
            var at = 0
            override fun read(): Int {
                while (at == current.size) {
                    if (++line >= lines) return -1
                    current = (words[line % words.size] + "\t$line\n").toByteArray()
                    at = 0
                }
                return current[at++].toInt() and 255
            }
        }
        val entry = store.installFile(input.buffered())
        assertEquals(4, entry.count)
        assertEquals(0, entry.skipped)
        assertTrue(entry.id.startsWith("local_"))
        val text = store.dictionaryFile(entry.id).readText()
        // #773：Rime 词典留原权重。这里第三列是行号，每个词留第一次出现的那个。
        assertTrue(text.endsWith("阿爸\ta ba\t0\n阿坝\ta ba\t1\n三月\tsan yue\t2\n世界\tshi jie\t3\n"))
        assertTrue(directoryHasNoTemp(store.directory))
        val rime = temp.newFolder()
        val schemas = listOf(SchemaMeta("rime_ice", "拼音"))
        File(rime, "rime_ice.schema.yaml").writeText("translator:\n  dictionary: rime_ice\n")
        CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id))
        assertEquals(text, File(rime, "cyime_cells/cell_${entry.id}.dict.yaml").readText())
    }

    @Test fun `a small file picked by the user still goes through the scel and json readers`() {
        val store = store()
        assertEquals(store.install(scelFixture()).id, store.installFile(scelFixture().inputStream()).id)
        val json = "{\"format\": \"cyime.dictionary.v1\", \"name\": \"我的词库\", \"language\": \"zh\", " +
            "\"scheme\": \"pinyin\", \"entries\": [{\"word\": \"你好\", \"code\": \"ni hao\"}]}"
        assertEquals("我的词库", store.installFile(("  \n" + json).byteInputStream()).name)
        val big = ByteArray(ScelDictionary.MAX_BYTES + 1) { ' '.code.toByte() }.also { it[it.size - 1] = '{'.code.toByte() }
        val error = assertThrows(IllegalArgumentException::class.java) { store.installFile(big.inputStream()) }
        assertEquals("SCEL 和 JSON 词库最大 16 MB", error.message)
        assertTrue(directoryHasNoTemp(store.directory))
    }

    @Test fun `mixed Latin-Han words from userdb wire into Chinese tables without leaking to English completions`() {
        val store = store()
        val userdb = "# Rime user dictionary\n#@/db_type\tuserdb\nI盘\ti pan \tc=0 d=0 t=571718\nU盘\tu pan \tc=0 d=0 t=571718\nU盾\tu dun \tc=0 d=0 t=571718\n"
        val entry = store.installFile(userdb.byteInputStream())
        assertEquals(0, entry.count)
        assertEquals(0, entry.english)
        assertEquals(3, entry.mixed)
        assertEquals(listOf("I盘", "U盘", "U盾"), store.mixedWords(entry.id).map { it.word })

        store.select(entry.id, true)
        store.markApplied(setOf(entry.id))
        assertTrue("中英混合词不能混入纯英文补全", store.englishCompletions("u", 10).isEmpty())

        val rime = temp.newFolder()
        val schemas = listOf(SchemaMeta("rime_ice", "拼音"), SchemaMeta("t9_pinyin", "九键"))
        schemas.forEach { File(rime, "${it.schemaId}.schema.yaml").writeText("translator:\n  dictionary: rime_ice\n") }
        // 即使未开启「分类词库英文候选」(includeEnglish = false)，中英混合词仍进入中文方案混输词表。
        CellDictionaryRime.prepare(rime, store, schemas, setOf(entry.id), includeEnglish = false)
        val en26 = File(rime, "${CellDictionaryEnglish.Kind.ALPHABETIC.chineseDictionary}.dict.yaml").readText()
        assertTrue(en26.contains("I盘\tipan\t100\n"))
        assertTrue(en26.contains("U盘\tupan\t100\n"))
        assertTrue(en26.contains("U盾\tudun\t100\n"))
        val en9 = File(rime, "${CellDictionaryEnglish.Kind.T9.chineseDictionary}.dict.yaml").readText()
        assertTrue(en9.contains("U盘\t8726\t100\n"))
    }

    @Test fun `English-words scheme and Chinese schemes keep their own tables whatever the scheme order`() {
        val store = store()
        val words = store.install("Ame\nTensorRT\n".toByteArray())
        val userdb = store.installFile("# Rime user dictionary\n#@/db_type\tuserdb\nU盘\tu pan \tc=0 d=0 t=1\n".byteInputStream())
        val ids = setOf(words.id, userdb.id)
        for (order in listOf(listOf("rime_ice", InputModes.ENGLISH_WORDS), listOf(InputModes.ENGLISH_WORDS, "rime_ice"))) {
            val rime = temp.newFolder()
            val schemas = order.map { SchemaMeta(it, it) }
            schemas.forEach { File(rime, "${it.schemaId}.schema.yaml").writeText("translator:\n  dictionary: ${it.schemaId}\n") }
            CellDictionaryRime.prepare(rime, store, schemas, ids, includeEnglish = false)
            val english = File(rime, "user_cyime_cells_en26.dict.yaml").readText()
            assertTrue(order.toString(), english.contains("TensorRT\ttensorrt\t") && !english.contains("U盘"))
            val chinese = File(rime, "user_cyime_cells_enzh26.dict.yaml").readText()
            assertTrue(order.toString(), chinese.contains("U盘\tupan\t") && !chinese.contains("TensorRT"))
            assertTrue(File(rime, "rime_ice.custom.yaml").readText().contains("user_cyime_cells_enzh26"))
            assertTrue(File(rime, "${InputModes.ENGLISH_WORDS}.custom.yaml").readText().contains("[\"user_cyime_cells_en26\"]"))
        }
    }

    @Test fun `a scheme whose own patch has no room for the mixed words still gets the imported Chinese words`() {
        val store = store()
        val userdb = store.installFile("# Rime user dictionary\n#@/db_type\tuserdb\n你好\tni hao \tc=3 d=0 t=1\nU盘\tu pan \tc=0 d=0 t=1\n".byteInputStream())
        val rime = temp.newFolder()
        val schemas = listOf(SchemaMeta("rime_ice", "拼音"))
        File(rime, "rime_ice.schema.yaml").writeText("translator:\n  dictionary: rime_ice\n")
        File(rime, "rime_ice.custom.yaml").writeText("patch:\n  cyime_cells_en: {dictionary: mine}\n")
        CellDictionaryRime.prepare(rime, store, schemas, setOf(userdb.id), includeEnglish = false)
        val custom = File(rime, "rime_ice.custom.yaml").readText()
        assertTrue(custom.contains("translator/packs/+"))
        assertTrue(custom.contains("cyime_cells_en: {dictionary: mine}"))
        assertFalse(File(rime, "user_cyime_cells_enzh26.dict.yaml").exists())
    }

    private fun directoryHasNoTemp(directory: File) = directory.listFiles().orEmpty().none { it.name.endsWith(".tmp") }
}
