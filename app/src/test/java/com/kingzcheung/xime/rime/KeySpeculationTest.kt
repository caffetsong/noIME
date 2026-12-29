package com.kingzcheung.xime.rime

import org.junit.Assert.*
import org.junit.Test

class KeySpeculationTest {
    /** 假引擎：编码是字符串，送一个键就接一个字符；[commitOn] 的键顶出上屏文字，[ignored] 的键不收。 */
    private class FakeEngine(var input: String = "", var revision: Long = 1L) : KeySpeculation.Ops<String> {
        val commitOn = mutableSetOf<Int>()
        val ignored = mutableSetOf<Int>()
        var processedKeys = 0
        var restores = 0
        var forgets = 0
        val reports = mutableListOf<String>()
        override fun input() = input
        override fun process(keycode: Int): String {
            processedKeys++
            if (keycode in ignored) return "ignored"
            if (keycode in commitOn) { input = keycode.toChar().toString(); return "commit:" + input }
            input += keycode.toChar()
            return "result:$input"
        }
        override fun processed(result: String) = result != "ignored"
        override fun committed(result: String) = if (result.startsWith("commit:")) "上屏" else ""
        override fun restore(input: String): Boolean { restores++; this.input = input; return true }
        override fun revision() = revision
        override fun report(event: String) { reports += event }
        override fun forget() { forgets++ }
    }

    @Test fun aTapTakesTheResultComputedAtPressWithoutTouchingTheEngineAgain() {
        val engine = FakeEngine("ni")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('h'.code, "map"))
        assertEquals("nih", engine.input)
        assertEquals("result:nih", spec.take('h'.code, 0, "map"))
        assertEquals(1, engine.processedKeys)
        assertEquals(0, engine.restores)
        assertFalse(spec.hasPending)
        assertEquals(1L, spec.hits)
    }

    @Test fun anyOtherAccessRestoresTheInputFromBeforeThePress() {
        val engine = FakeEngine("ni")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('h'.code, "map"))
        spec.revert("access")
        assertEquals("ni", engine.input)
        assertFalse(spec.hasPending)
        // 撤过之后抬手：没有可取的，调用方照常算。
        assertNull(spec.take('h'.code, 0, "map"))
        assertEquals(1L, spec.reverts)
        assertTrue(engine.reports.isEmpty())
    }

    @Test fun aDifferentKeyModifierTagOrRevisionIsNotTaken() {
        for (case in 0..4) {
            val engine = FakeEngine("ni")
            val spec = KeySpeculation(engine)
            assertTrue(spec.begin('h'.code, "map"))
            val taken = when (case) {
                0 -> spec.take('g'.code, 0, "map")
                1 -> spec.take('h'.code, 1, "map")
                2 -> spec.take('h'.code, 0, "other map")
                3 -> { engine.revision++; spec.take('h'.code, 0, "map") }
                else -> { engine.input = "nihao"; spec.take('h'.code, 0, "map") }
            }
            assertNull("case $case", taken)
            assertEquals("case $case", "ni", engine.input)
            assertFalse("case $case", spec.hasPending)
        }
    }

    @Test fun aKeyThatCommitsOrDoesNotAppendOneCharacterIsNeverLeftPending() {
        val committing = FakeEngine("ni").apply { commitOn += 'x'.code }
        val spec = KeySpeculation(committing)
        assertFalse(spec.begin('x'.code, ""))
        assertEquals("ni", committing.input)
        assertFalse(spec.hasPending)

        val ignoring = FakeEngine("ni").apply { ignored += '1'.code }
        val second = KeySpeculation(ignoring)
        assertFalse(second.begin('1'.code, ""))
        assertEquals("ni", ignoring.input)
        // 引擎没收这个键：编码没动，不用再恢复一次。
        assertEquals(0, ignoring.restores)
        assertEquals(1L, second.declined)
    }

    @Test fun theFirstLetterOfAWordRestoresToAnEmptyComposition() {
        val engine = FakeEngine("")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('w'.code, ""))
        assertEquals("w", engine.input)
        spec.revert("long press")
        assertEquals("", engine.input)
    }

    @Test fun aNewPressReplacesAnOlderPendingOne() {
        val engine = FakeEngine("ni")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('h'.code, ""))
        assertTrue(spec.begin('g'.code, ""))
        assertEquals("nig", engine.input)
        assertNull(spec.take('h'.code, 0, ""))
        assertEquals("ni", engine.input)
    }

    @Test fun anInputChangedBehindItsBackIsReportedAndStillRestored() {
        val engine = FakeEngine("ni")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('h'.code, ""))
        engine.input = "something else"
        spec.revert("worker")
        assertEquals("ni", engine.input)
        assertEquals(listOf("speculation_input_changed:worker"), engine.reports)
    }

    @Test fun dropForgetsWithoutTouchingTheEngine() {
        val engine = FakeEngine("ni")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('h'.code, ""))
        spec.drop()
        assertFalse(spec.hasPending)
        assertEquals(0, engine.restores)
    }

    @Test fun theSavedPressStateIsForgottenOnceItCanNoLongerBeNeeded() {
        // 取用了：不用撤，原生层存的按下前组合丢掉。
        FakeEngine("ni").let { engine ->
            val spec = KeySpeculation(engine)
            assertTrue(spec.begin('h'.code, "map"))
            assertNotNull(spec.take('h'.code, 0, "map"))
            assertEquals(1, engine.forgets)
        }
        // 没收这个键（编码没动）：没什么要撤，也丢掉。
        FakeEngine("ni").apply { ignored += '1'.code }.let { engine ->
            assertFalse(KeySpeculation(engine).begin('1'.code, ""))
            assertEquals(1, engine.forgets)
            assertEquals(0, engine.restores)
        }
        // 撤回时由 restore 用掉，不另外丢；会话没了 drop 时丢掉。
        FakeEngine("ni").let { engine ->
            val spec = KeySpeculation(engine)
            assertTrue(spec.begin('h'.code, "map"))
            spec.revert("access")
            assertEquals(0, engine.forgets)
            assertTrue(spec.begin('h'.code, "map"))
            spec.drop()
            assertEquals(1, engine.forgets)
            spec.drop()
            assertEquals(1, engine.forgets)
        }
    }

    @Test fun pendingBeforeTellsAFirstKeyFromALaterOne() {
        val engine = FakeEngine("")
        val spec = KeySpeculation(engine)
        assertNull(spec.pendingBefore)
        assertTrue(spec.begin('n'.code, "first"))
        assertEquals("", spec.pendingBefore)
        assertNotNull(spec.take('n'.code, 0, "first"))
        assertTrue(spec.begin('i'.code, "map"))
        assertEquals("n", spec.pendingBefore)
    }

    @Test fun aRevertedKeyIsReportedAsRevertedWithItsCallerNotAsNone() {
        val engine = FakeEngine("ni")
        val spec = KeySpeculation(engine)
        assertTrue(spec.begin('h'.code, "map"))
        spec.revert("worker@AuxCodeController.handle:321")
        KeySpeculationMeter.clear()
        KeySpeculationMeter.noteNotPending(spec, 'h'.code)
        assertEquals("reverted:worker@AuxCodeController.handle:321", KeySpeculationMeter.take())
        // 别的键抬手不算到它头上。
        KeySpeculationMeter.noteNotPending(spec, 'g'.code)
        assertEquals("none", KeySpeculationMeter.take())
        // 取用过、或者又开始先算下一个键，就不再记着。
        assertTrue(spec.begin('h'.code, "map"))
        assertNull(spec.lastReverted)
        assertEquals("result:nih", spec.take('h'.code, 0, "map"))
        assertNull(spec.lastReverted)
    }

    /**
     * 12-14 平板实测：抬手路上为了取编码长度读整个组合，把按下先算撤掉，26 键每键引擎算三遍。
     * 只要编码的地方必须用 RimeEngine.readQueuedInput（先算挂着时直接给按下前的编码，不撤）。
     */
    @Test fun keyPathReadsTheInputWithoutUndoingThePressSpeculation() {
        val root = listOf("src/main/java", "app/src/main/java").map { java.io.File(it) }.first { it.isDirectory }
        val offenders = root.walkTopDown().filter { it.extension == "kt" && it.name != "RimeEngine.kt" }
            .flatMap { file -> file.readLines().mapIndexedNotNull { i, line ->
                if (Regex("""readQueuedComposition\(\)\s*\??\.input""").containsMatchIn(line)) "${file.name}:${i + 1}" else null
            } }.toList()
        assertTrue("只读编码请改用 readQueuedInput()：$offenders", offenders.isEmpty())
    }
}
