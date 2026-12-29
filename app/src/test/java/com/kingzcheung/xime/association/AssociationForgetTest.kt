package com.kingzcheung.xime.association

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AssociationForgetTest {
    @Test fun ngramTrieRemoveDeletesTargetAndKeepsSiblings() {
        val trie = NgramTrie()
        trie.insert(listOf("你", "好"), 3)
        trie.insert(listOf("你", "们"), 2)
        trie.insert(listOf("我", "们"), 4)

        assertTrue(trie.remove(listOf("你", "好")))
        assertFalse(trie.remove(listOf("你", "好")))
        assertTrue(trie.next(listOf("你")).none { it.first == "好" })
        assertTrue(trie.next(listOf("你")).any { it.first == "们" })
        assertTrue(trie.next(listOf("我")).any { it.first == "们" })
    }

    @Test fun typedPhraseTableRemoveDeletesSpecificContextOrWholeWord() {
        val table = TypedPhraseTable()
        table.record("明天", "开会", 4)
        table.record("明天", "放假", 2)
        table.record("今天", "开会", 3)

        assertTrue(table.remove("学校明天", "开会"))
        assertTrue(table.predict("学校明天").words.none { it.first == "开会" })
        assertTrue(table.predict("学校明天").words.any { it.first == "放假" })
        assertTrue(table.predict("今天").words.any { it.first == "开会" })

        assertTrue(table.removeWord("开会"))
        assertTrue(table.predict("今天").words.none { it.first == "开会" })
    }

    @Test fun associationBlockListPersistsBlocksAndUnblocksOnManualCommit() {
        val dir = kotlin.io.path.createTempDirectory("assoc-block-test").toFile()
        try {
            val file = File(dir, AssociationBlockList.FILE_NAME)
            val list = AssociationBlockList(file)
            assertFalse(list.isBlocked("今天天气", "不错"))
            assertTrue(list.block("今天天气", "不错"))
            assertTrue(list.isBlocked("今天天气", "不错"))
            assertTrue(list.isBlocked("天气", "不错"))
            assertFalse(list.isBlocked("今天天气", "很好"))

            // Reload from disk verifies persistence.
            val reloaded = AssociationBlockList(file)
            assertTrue(reloaded.isBlocked("今天天气", "不错"))

            // Manual commit of the blocked continuation unblocks it.
            reloaded.unblockForCommit("今天天气", "不错")
            assertFalse(reloaded.isBlocked("今天天气", "不错"))
            assertFalse(AssociationBlockList(file).isBlocked("今天天气", "不错"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
