package com.kingzcheung.xime.phrases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QuickPhraseStoreTest {
    @Test fun unreadableFileIsKeptBeforeTheNextSaveOverwritesIt() {
        val dir = kotlin.io.path.createTempDirectory("quick-phrases-bad").toFile()
        try {
            val file = File(dir, QuickPhraseStore.FILE_NAME)
            file.writeText("{\"groups\":[{\"id\":\"default\",\"name\":\"常用\"}],\"items\":[{\"id\":\"p1\",\"te")
            val broken = file.readText()
            val store = QuickPhraseStore(file)
            store.addPhrase("新加的一条").getOrThrow()
            // 坏掉的那份原样留着，没被空表加一条盖掉。
            assertEquals(broken, File(dir, QuickPhraseStore.FILE_NAME + ".bad").readText())
            assertEquals(listOf("新加的一条"), QuickPhraseStore(file).state.value.items.map { it.text })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun contentLeftOnlyInThePendingFileIsRead() {
        val dir = kotlin.io.path.createTempDirectory("quick-phrases-pending").toFile()
        try {
            val file = File(dir, QuickPhraseStore.FILE_NAME)
            QuickPhraseStore(file).addPhrase("留在临时文件里").getOrThrow()
            // 以前的写法换名失败时先删正式文件：内容只剩在 .tmp 里。
            assertTrue(file.renameTo(File(dir, QuickPhraseStore.FILE_NAME + ".tmp")))
            assertEquals(listOf("留在临时文件里"), QuickPhraseStore(file).state.value.items.map { it.text })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun defaultGroupExistsAndCrudPersistsIndependently() {
        val dir = kotlin.io.path.createTempDirectory("quick-phrases-test").toFile()
        try {
            val file = File(dir, QuickPhraseStore.FILE_NAME)
            val store = QuickPhraseStore(file)
            assertEquals(listOf(QuickPhraseStore.DEFAULT_GROUP), store.state.value.groups)

            val added = store.addPhrase("987654321", code = "dh").getOrThrow()
            assertEquals("987654321", added.text)
            assertEquals("dh", added.code)
            assertEquals(QuickPhraseStore.DEFAULT_GROUP_ID, added.groupId)

            val workGroup = store.addGroup("工作").getOrThrow()
            val address = store.addPhrase("浙江省杭州市西湖区文三路100号", code = "dz", groupId = workGroup.id).getOrThrow()
            assertEquals(workGroup.id, address.groupId)

            // Reload from disk verifies atomic persistence.
            val reloaded = QuickPhraseStore(file)
            assertEquals(2, reloaded.state.value.groups.size)
            assertEquals(2, reloaded.state.value.items.size)
            assertEquals(listOf("987654321"), reloaded.state.value.itemsInGroup(QuickPhraseStore.DEFAULT_GROUP_ID).map { it.text })
            assertEquals(listOf("浙江省杭州市西湖区文三路100号"), reloaded.state.value.itemsInGroup(workGroup.id).map { it.text })

            // Deleting a custom group moves its items safely into default group without losing data.
            assertTrue(reloaded.deleteGroup(workGroup.id))
            assertEquals(1, reloaded.state.value.groups.size)
            assertEquals(2, reloaded.state.value.itemsInGroup(QuickPhraseStore.DEFAULT_GROUP_ID).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun prefixAndShortcutSuggestionsCoverDigitsEnglishAndChineseSuffix() {
        val dir = kotlin.io.path.createTempDirectory("quick-phrases-suggest-test").toFile()
        try {
            val store = QuickPhraseStore(File(dir, QuickPhraseStore.FILE_NAME))
            store.addPhrase("987654321", code = "99")
            store.addPhrase("alice@example.com", code = "yx")
            store.addPhrase("浙江省杭州市西湖区")

            // Digit exact shortcut + 3-digit prefix (#1177)
            assertEquals(listOf("987654321"), store.suggestForDigits("99"))
            assertEquals(listOf("987654321"), store.suggestForDigits("987"))
            assertTrue(store.suggestForDigits("98").isEmpty())

            // English exact shortcut + 3-letter prefix (#990 + #1177)
            assertEquals(listOf("alice@example.com"), store.suggestForEnglish("yx"))
            assertEquals(listOf("alice@example.com"), store.suggestForEnglish("ali"))
            assertTrue(store.suggestForEnglish("al").isEmpty())

            // Chinese suffix continuation after 3+ chars
            assertEquals(listOf("杭州市西湖区"), store.suggestChineseSuffix("我的地址在浙江省"))
            assertTrue(store.suggestChineseSuffix("浙江").isEmpty())

            // Turning off prefix auto-suggest still keeps explicit shortcut codes working
            store.setPrefixSuggestEnabled(false)
            assertEquals(listOf("987654321"), store.suggestForDigits("99"))
            assertTrue(store.suggestForDigits("987").isEmpty())
            assertEquals(listOf("alice@example.com"), store.suggestForEnglish("yx"))
            assertTrue(store.suggestForEnglish("ali").isEmpty())
            assertTrue(store.suggestChineseSuffix("我的地址在浙江省").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun pinReorderAndBackupRoundTripWorkCleanly() {
        val dir = kotlin.io.path.createTempDirectory("quick-phrases-order-test").toFile()
        try {
            val store = QuickPhraseStore(File(dir, QuickPhraseStore.FILE_NAME))
            val a = store.addPhrase("第一条").getOrThrow()
            val b = store.addPhrase("第二条").getOrThrow()
            val c = store.addPhrase("第三条").getOrThrow()
            store.reorderInGroup(QuickPhraseStore.DEFAULT_GROUP_ID, listOf(a.id, b.id, c.id))
            assertEquals(listOf("第一条", "第二条", "第三条"), store.state.value.itemsInGroup(QuickPhraseStore.DEFAULT_GROUP_ID).map { it.text })

            assertTrue(store.togglePin(c.id))
            assertEquals("第三条", store.state.value.itemsInGroup(QuickPhraseStore.DEFAULT_GROUP_ID).first().text)

            val json = store.exportJson()
            val restored = QuickPhraseStore(File(dir, "restored.json"))
            assertEquals(3, restored.importJson(json, merge = true))
            assertFalse(restored.state.value.items.isEmpty())
            // Merging the same backup again deduplicates cleanly.
            assertEquals(0, restored.importJson(json, merge = true))
        } finally {
            dir.deleteRecursively()
        }
    }
}
