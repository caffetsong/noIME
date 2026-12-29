package com.kingzcheung.xime.settings

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CellBuiltinUpdatesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun dictYaml(id: String, version: Int, vararg rows: String): String = buildString {
        append("# test\n---\nname: cell_").append(id).append("\nversion: \"").append(version)
        append("\"\nsort: by_weight\nuse_preset_vocabulary: false\n...\n")
        rows.forEach { append(it).append('\n') }
    }

    @Test fun `published store index parses and matches every bundled android dictionary`() {
        val repoRoot = File("..").canonicalFile
        val indexFile = File(repoRoot, CellBuiltinUpdates.INDEX_PATH)
        assertTrue("store/dictionaries/index.json should exist", indexFile.isFile)
        val manifest = CellBuiltinUpdates.parseManifest(indexFile.readBytes())
        assertEquals(CellDictionaryCatalog.builtins.size, manifest.dictionaries.size)
        for (builtin in CellDictionaryCatalog.builtins) {
            val entry = requireNotNull(manifest.dictionaries[builtin.id]) { "missing ${builtin.id}" }
            val dictFile = File(repoRoot, entry.android.path)
            assertTrue(dictFile.isFile)
            val validated = CellBuiltinUpdates.validateDictionary(
                builtin.id, dictFile.readBytes(), entry.version, entry.android.sha256,
            )
            assertEquals(entry.version, CellBuiltinUpdates.parseVersion(validated))
            val enPath = entry.android.englishPath
            if (enPath != null) {
                val enFile = File(repoRoot, enPath)
                assertTrue(enFile.isFile)
                assertTrue(CellBuiltinUpdates.validateEnglish(enFile.readBytes(), entry.android.englishSha256!!).isNotEmpty())
            }
        }
    }

    @Test fun `manifest and dictionary validators reject tampering and bad rows`() {
        val good = dictYaml("builtin_arknights", 3, "卡尔顿\tka er dun\t1200").toByteArray()
        val goodSha = CellDictionaryStore.digest(good)
        assertEquals(3, CellBuiltinUpdates.parseVersion(good.decodeToString()))
        assertTrue(CellBuiltinUpdates.validateDictionary("builtin_arknights", good, 3, goodSha).contains("卡尔顿"))

        assertThrows(IllegalArgumentException::class.java) {
            CellBuiltinUpdates.validateDictionary("builtin_arknights", good, 4, goodSha)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CellBuiltinUpdates.validateDictionary("builtin_arknights", good, 3, "0".repeat(64))
        }
        val badPinyin = dictYaml("builtin_arknights", 3, "卡尔顿\tka er\t1200").toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            CellBuiltinUpdates.validateDictionary("builtin_arknights", badPinyin, 3, CellDictionaryStore.digest(badPinyin))
        }
        val traversal = """{"format":"cyime.builtin-dicts.v1","dictionaries":{"builtin_arknights":{"version":3,"android":{"path":"../evil.yaml","sha256":"$goodSha","bytes":${good.size}}}}}""".toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            CellBuiltinUpdates.parseManifest(traversal)
        }
    }

    @Test fun `enabled built-in updates whole table by version, survives older apk sync, and deploys cleanly`() = runBlocking {
        val store = CellDictionaryStore(temp.newFolder())
        val ark = CellDictionaryCatalog.builtins.first { it.id == "builtin_arknights" }
        val dota = CellDictionaryCatalog.builtins.first { it.id == "builtin_dota2" }

        val arkV2 = dictYaml("builtin_arknights", 2, "精一\tjing yi\t1200")
        val dotaV2 = dictYaml("builtin_dota2", 2, "敌法师\tdi fa shi\t1200")
        store.installBuiltin(ark, arkV2)
        store.installBuiltin(dota, dotaV2, listOf("Ame"))
        store.select(ark.id, true)
        store.markApplied(setOf(ark.id), wordRevision = 0)
        assertFalse(store.read().pending)

        val arkV3 = dictYaml("builtin_arknights", 3, "精一\tjing yi\t1200", "卡尔顿\tka er dun\t1200")
        val arkV3Bytes = arkV3.toByteArray()
        val arkV3Sha = CellDictionaryStore.digest(arkV3Bytes)
        val dotaV3Bytes = dictYaml("builtin_dota2", 3, "敌法师\tdi fa shi\t1200", "影魔\tying mo\t1200").toByteArray()
        val dotaV3Sha = CellDictionaryStore.digest(dotaV3Bytes)

        val manifestJson = """
            {
              "format": "cyime.builtin-dicts.v1",
              "dictionaries": {
                "builtin_arknights": {
                  "version": 3,
                  "name": "明日方舟",
                  "count": 2,
                  "android": { "path": "ark_v3.yaml", "sha256": "$arkV3Sha", "bytes": ${arkV3Bytes.size} }
                },
                "builtin_dota2": {
                  "version": 3,
                  "name": "Dota2",
                  "count": 2,
                  "android": { "path": "dota_v3.yaml", "sha256": "$dotaV3Sha", "bytes": ${dotaV3Bytes.size} }
                }
              }
            }
        """.trimIndent().toByteArray()

        val fetched = mutableListOf<String>()
        val changed = CellDictionaryManager.checkBuiltinDictionaryUpdates(store) { rel, _ ->
            fetched += rel
            when (rel) {
                CellBuiltinUpdates.INDEX_PATH -> manifestJson
                "ark_v3.yaml" -> arkV3Bytes
                else -> error("unexpected fetch: $rel")
            }
        }
        assertTrue(changed)
        // Disabled Dota2 must not be fetched.
        assertEquals(listOf(CellBuiltinUpdates.INDEX_PATH, "ark_v3.yaml"), fetched)
        val afterStage = store.read()
        assertTrue(afterStage.builtinUpdatePending)
        assertTrue(CellWordAutoUpdate.shouldApply(afterStage))
        assertEquals(3, afterStage.installed.first { it.id == ark.id }.builtinVersion)
        assertTrue(afterStage.installed.first { it.id == ark.id }.builtinOnline)
        assertTrue(store.dictionaryFile(ark.id).readText().contains("卡尔顿\tka er dun\t1200"))

        // Syncing an older APK asset (v2) must not downgrade the online v3 table.
        store.installBuiltin(ark, arkV2)
        assertEquals(3, store.read().installed.first { it.id == ark.id }.builtinVersion)
        assertTrue(store.dictionaryFile(ark.id).readText().contains("卡尔顿\tka er dun\t1200"))

        // Second check at same version fetches only index and does nothing.
        fetched.clear()
        val changedAgain = CellDictionaryManager.checkBuiltinDictionaryUpdates(store) { rel, _ ->
            fetched += rel
            assertEquals(CellBuiltinUpdates.INDEX_PATH, rel)
            manifestJson
        }
        assertFalse(changedAgain)

        // Prepare + activate writes the new pack version and clears builtinUpdatePending.
        val rime = temp.newFolder()
        File(rime, "rime_ice.schema.yaml").writeText("translator:\n  dictionary: rime_ice\n")
        val pack = CellDictionaryRime.packName("rime_ice")
        store.activate(setOf(ark.id), false) { ids, en, _ ->
            CellDictionaryRime.prepare(rime, store, listOf(SchemaMeta("rime_ice", "拼音")), ids, en)
        }
        assertFalse(store.read().builtinUpdatePending)
        assertTrue(File(rime, "$pack.dict.yaml").readText().contains("version: \"1.b"))
        assertTrue(File(rime, "cyime_cells/cell_builtin_arknights.dict.yaml").readText().contains("卡尔顿"))

        // Upgrading to a newer APK asset (v4) replaces the older online v3 table.
        val arkV4 = dictYaml("builtin_arknights", 4, "精一\tjing yi\t1200", "卡尔顿\tka er dun\t1200", "新词\txin ci\t1200")
        store.installBuiltin(ark, arkV4)
        val upgraded = store.read().installed.first { it.id == ark.id }
        assertEquals(4, upgraded.builtinVersion)
        assertFalse(upgraded.builtinOnline)
    }
}
