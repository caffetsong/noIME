package com.kingzcheung.xime.association

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #774：常用英文词补全得出、不被当成拼错；脏话和别人拼错的写法不出。用随包的真词表。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class EnglishCompletionWordsTest {
    @Test fun everydayWordsCompleteAndRudeOrMisspelledOnesDoNot() = runBlocking {
        val engine = TrieAssociationEngine()
        assertTrue(engine.initialize(ApplicationProvider.getApplicationContext()))
        for ((typed, word) in listOf("priorit" to "prioritize", "vouch" to "voucher", "embarr" to "embarrassed", "gues" to "guessed", "Vibr" to "Vibration"))
            assertTrue("$typed 没有 $word", word in engine.predict(typed, 5).map { it.text })
        for (word in listOf("violate", "symbolic", "embarrassed")) assertNotNull(word, engine.rankOf(word))
        for (word in listOf("shit", "fuck", "recieve", "resturant")) assertNull(word, engine.rankOf(word))
        // 原来就有的词，先后照旧。
        assertEquals("the", engine.predict("the", 1).single().text)
        assertEquals(listOf("important", "import"), engine.predict("import", 30).map { it.text }.filter { it == "important" || it == "import" }.sortedBy { engine.rankOf(it)!!.second })
    }
}
