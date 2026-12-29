package com.kingzcheung.xime.service

import android.content.Context
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import java.nio.file.Files

/**
 * 「联想常用数字」关掉 = 清空、之后不记（GitHub 1034）。输入那边先读开关、挂起读输入框、回来再记：
 * 中间关掉开关时，那次记录不能把号码再写回内存或文件。
 */
class NumberHistorySwitchTest {
    private lateinit var dir: File
    private val values = mutableMapOf<String, Any>()
    private val context = mock<Context>()
    private val prefs = mock<SharedPreferences>()
    private val editor = mock<SharedPreferences.Editor>()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("numswitch").toFile()
        whenever(context.noBackupFilesDir).thenReturn(dir)
        whenever(context.getSharedPreferences(any(), any())).thenReturn(prefs)
        whenever(prefs.edit()).thenReturn(editor)
        whenever(prefs.getBoolean(any(), any())).thenAnswer {
            values[it.getArgument<String>(0)] as? Boolean ?: it.getArgument<Boolean>(1)
        }
        whenever(editor.putBoolean(any(), any())).thenAnswer {
            values[it.getArgument(0)] = it.getArgument<Boolean>(1)
            editor
        }
        NumberHistory.clear(context)
        waitForSaver()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun recordAfterSwitchOffKeepsNothing() {
        NumberHistory.setEnabled(context, true)
        NumberHistory.record(context, "09012345678")
        NumberHistory.record(context, "09012345678")
        NumberHistory.setEnabled(context, false)
        // 关掉之前就开始、关掉之后才走到记录的那一次。
        NumberHistory.record(context, "09012345678")
        waitForSaver()
        assertEquals(0, NumberHistory.loaded()?.count("09012345678") ?: 0)
        assertFalse(File(dir, NumberHistory.FILE_NAME).exists())
    }

    @Test
    fun switchOffAfterRecordDeletesWhatWasQueued() {
        NumberHistory.setEnabled(context, true)
        NumberHistory.record(context, "0312345678")
        NumberHistory.record(context, "0312345678")
        NumberHistory.setEnabled(context, false)
        waitForSaver()
        assertFalse(File(dir, NumberHistory.FILE_NAME).exists())
        assertEquals(0, NumberHistory.loaded()?.count("0312345678") ?: 0)
    }

    private fun waitForSaver() = NumberHistory.awaitWrites()
}
