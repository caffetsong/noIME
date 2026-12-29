package com.kingzcheung.xime.clipboard

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.clipboard.db.ClipboardDatabase
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 剪贴板读写失败（存储写满、库坏了）只丢那一次操作：以前没有人接这个异常，整个键盘跟着退出。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class ClipboardFailureTest {
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun catchCrashes() {
        ClipboardTestReset.reset()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
    }

    @After fun restore() {
        ClipboardTestReset.reset()
        Thread.setDefaultUncaughtExceptionHandler(before)
    }

    @Test fun aFailedWriteDoesNotTakeTheKeyboardDown() = runBlocking {
        val scope = ClipboardDatabase.scope()
        scope.launch { throw SQLiteFullException("database or disk is full") }.join()
        assertEquals(emptyList<Throwable>(), uncaught.toList())
        // The next operation runs as if nothing had happened.
        var done = false
        scope.launch { done = true }.join()
        assertTrue(done)
    }

    @Test fun runningOutOfMemoryIsStillACrash() = runBlocking {
        ClipboardDatabase.scope().launch { throw OutOfMemoryError("test") }.join()
        assertTrue(uncaught.any { it is OutOfMemoryError || it.cause is OutOfMemoryError || it.suppressed.any { s -> s is OutOfMemoryError } })
    }

    /** 真的管理器、真的库：库在用着的时候没了，复制、固定、删除、清空都不让进程退出。 */
    @Test fun everyActionSurvivesABrokenDatabase() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ClipboardManager.getInstance(context)
        manager.addItem("还好的时候")
        manager.clipboardItems.first { list -> list.any { it.text == "还好的时候" } }
        val id = manager.clipboardItems.value.first().id
        ClipboardDatabase.getInstance(context).close()
        manager.addItem("库没了以后")
        manager.setClipboardPinned(id, true)
        manager.updateClipboardItem(id, "改一改")
        manager.markConsumed("还好的时候")
        manager.moveToTop("还好的时候")
        manager.removeItem(id)
        manager.clearClipboard()
        Thread.sleep(500)
        assertEquals(emptyList<Throwable>(), uncaught.toList())
    }

    @Test fun watchingGoesOnAfterAReadError() = runBlocking {
        var reads = 0
        val seen = flow {
            reads += 1
            if (reads < 3) throw SQLiteFullException("test")
            emit(reads)
        }.keepWatching(tries = 5, pauseMs = 1).toList()
        assertEquals(listOf(3), seen)
        reads = -100
        assertTrue(runCatching { flow<Int> { throw SQLiteFullException("test") }.keepWatching(tries = 2, pauseMs = 1).toList() }.isFailure)
    }
}
