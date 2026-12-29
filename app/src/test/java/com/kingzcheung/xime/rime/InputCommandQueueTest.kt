package com.kingzcheung.xime.rime

import com.kingzcheung.xime.service.InputCommandOwner
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InputCommandQueueTest {
    @Test fun actionFailureIsReportedAndNextKeyStillRuns() = runBlocking {
        val failures = mutableListOf<Throwable>()
        val queue = InputCommandQueue(this, Dispatchers.Default, reportFailure = { failures += it })
        var nextRan = false
        try {
            queue.submit { throw IllegalStateException("test editor failure") }
            withTimeout(3000) { queue.submit { nextRan = true }.join() }
            assertEquals(1, failures.size)
            assertTrue(nextRan)
            awaitIdle(queue)
        } finally { queue.close() }
    }

    @Test fun brokenLatencyReporterCannotDisableTyping() = runBlocking {
        val queue = InputCommandQueue(this, Dispatchers.Default, reportLatency = { _, _ -> error("diagnostic failed") })
        var typed = 0
        try {
            val keys = (1..100).map { queue.submit { typed++ } }
            withTimeout(3000) { keys.joinAll() }
            assertEquals(100, typed)
            awaitIdle(queue)
        } finally { queue.close() }
    }

    /** 停顿整理用它看按键真等了多久：从最早排着的那个算起，都做完了是空。 */
    @Test fun pendingForMillisCountsFromTheOldestPendingAction() = runBlocking {
        val clock = java.util.concurrent.atomic.AtomicLong(5_000_000_000L)
        val queue = InputCommandQueue(this, Dispatchers.Default, nanoTime = { clock.get() })
        val release = CompletableDeferred<Unit>()
        try {
            assertNull(queue.pendingForMillis)
            queue.submit { release.await() }
            clock.addAndGet(70_000_000L)
            queue.submit { }
            clock.addAndGet(10_000_000L)
            assertEquals(80L, queue.pendingForMillis)
            release.complete(Unit)
            awaitIdle(queue)
            assertNull(queue.pendingForMillis)
        } finally { queue.close() }
    }

    @Test fun aKeyQueuedDuringALongActionIsNotedAtOnce() = runBlocking {
        val noted = java.util.Collections.synchronizedList(mutableListOf<String>())
        val queue = InputCommandQueue(this, Dispatchers.Default, onQueued = { noted += it; if (it == "broken") error("note failed") })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            val refine = queue.submit(kind = "t9-refine") { entered.complete(Unit); release.await() }
            withTimeout(3000) { entered.await() }
            val key = queue.submit(kind = "digit") {}
            assertEquals(listOf("t9-refine", "digit"), noted.toList())  // 整理还没完，按键已经知会到
            assertFalse(key.isCompleted)
            val broken = queue.submit(kind = "broken") {}
            release.complete(Unit)
            withTimeout(3000) { joinAll(refine, key, broken) }
            awaitIdle(queue)
        } finally { queue.close() }
    }

    @Test fun rapidYouNeverDropsQueuedLetters() = runBlocking {
        val queue = InputCommandQueue(this, Dispatchers.Default)
        val typed = StringBuilder()
        val expected = "you".repeat(1000)
        try {
            val jobs = expected.map { char ->
                queue.submit(kind = "letter") { typed.append(char) }
            }
            withTimeout(10_000) { jobs.joinAll() }
            assertEquals(expected, typed.toString())
            awaitIdle(queue)
        } finally { queue.close() }
    }

    @Test fun nextKeyWaitsThroughSuspendedCommitAndNestedCleanup() = runBlocking {
        val queue = InputCommandQueue(this, Dispatchers.Default)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        try {
            queue.submit {
                events += "select"
                entered.complete(Unit)
                release.await()
                withContext(Dispatchers.IO) {
                    queue.execute { events += "commit" }
                }
                events += "learn-and-clear"
            }
            withTimeout(3000) { entered.await() }
            val next = queue.submit { events += "next-key" }
            assertFalse(next.isCompleted)
            release.complete(Unit)
            withTimeout(3000) { next.join() }
            assertEquals(listOf("select", "commit", "learn-and-clear", "next-key"), events)
        } finally { queue.close() }
    }

    @Test fun expiredCommandDoesNotCancelFollowingEditor() = runBlocking {
        val queue = InputCommandQueue(this, Dispatchers.Default)
        var executed = false
        try {
            val old = queue.submit { throw CancellationException("old editor") }
            val next = queue.submit { executed = true }
            withTimeout(3000) { next.join() }
            assertTrue(old.isCancelled)
            assertTrue(executed)
        } finally { queue.close() }
    }

    @Test fun externalStepKeepsOriginalOwnerAcrossWorkerSwitch() = runBlocking {
        val queue = InputCommandQueue(this, Dispatchers.Default)
        val owner = InputCommandOwner(1, 2) {}
        try {
            withContext(owner.context()) {
                withTimeout(3000) {
                    queue.execute { assertSame(owner, InputCommandOwner.requireOwner()) }
                }
            }
            assertNull(InputCommandOwner.current.get())
        } finally { queue.close() }
    }

    @Test fun closingQueueCancelsPendingWorkWithoutCancellingHost() = runBlocking {
        val queue = InputCommandQueue(this, Dispatchers.Default)
        val entered = CompletableDeferred<Unit>()
        val first = queue.submit { entered.complete(Unit); awaitCancellation() }
        withTimeout(3000) { entered.await() }
        var ran = false
        val pending = queue.submit { ran = true }
        queue.close()
        withTimeout(3000) { joinAll(first, pending) }
        assertFalse(ran)
        assertTrue(coroutineContext.isActive)
        assertTrue(queue.submit { fail("closed") }.isCancelled)
    }

    /** 计数在任务完成的回调里减：任务刚显示完成、回调还没跑完的那一瞬间仍算有任务，等它归零（CI 上碰到过一次）。 */
    private suspend fun awaitIdle(queue: InputCommandQueue) =
        withTimeout(3000) { while (queue.hasPendingCommands) delay(1) }
}
