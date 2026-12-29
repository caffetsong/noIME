package com.kingzcheung.xime.service

import android.content.Context
import android.content.ContextWrapper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.settings.SchemaManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 打完一串拼音，隔 0～480 毫秒按空格：不管停顿整理轮没轮到、是不是正在算，每一次都要上屏一整句中文，
 * 不能没反应，也不能先打出空格。只用虚构的句子，编辑框是测试自己的。
 */
@SdkSuppress(minSdkVersion = 29)
class SpaceAfterTypingImeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** 键序是漏打、打反了的拼音，停一下以后候选会变；最后一个是全对的。 */
    private val cases = mapOf(
        "rime_ice" to listOf("zhogguo", "womneyiqiqu", "jintaintianqihenhao", "xianzaijidian"),
        "pinyin_14jian" to listOf("jintiantianqihenhao", "bachexinghechepaigaosuwo"),
        "t9_pinyin" to listOf("5468426842674436426", "222439464432437244267896"),
    )
    /** 14 键点一下送的是整个键（qw），单字母键送自己。 */
    private val groups = listOf("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "zx", "cv", "bn")

    /** 全对的拼音。打完马上按空格和停够了再按，上屏的要是同一句；装了整句模型时多数句子整理前后首选不同。 */
    private val sentences = mapOf(
        "rime_ice" to listOf("bachexinghechepaigaosuwo", "zhoubianyounengxiuxidejiudianma", "mingtianxiangdaikehuguangguangjingdian",
            "wodinggefang", "womenyiqiquchifan"),
        "pinyin_14jian" to listOf("bachexinghechepaigaosuwo", "woyuelenvpengyouqujingdian", "haogaodefenshua", "womenyiqiquchifan"),
        "t9_pinyin" to listOf("222439464432437244267896", "377435394926", "64648426942643245348482644826454643426", "96636947478244326"),
    )

    private lateinit var editor: EditText
    private lateinit var service: XimeInputMethodService
    /** 编辑框和平常的一样，许学习（无痕时不记刚删掉的字）。 */
    private var learns = false
    /** 编辑框最近一次有字的时刻，量空格到出字用。 */
    @Volatile private var filledAt = 0L

    private fun drain() {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        rule.runOnUiThread { service.keyRouter.postRimeJob { withContext(Dispatchers.Main) { done.set(true) } } }
        rule.waitUntil(20_000) { done.get() }
    }

    private fun withKeyboard(block: (Context) -> Unit) = runBlocking {
        rule.runOnUiThread { rule.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val enabled = SchemaManager.getEnabledSchemas(context)
        SchemaManager.setEnabledSchemas(context, enabled + cases.keys)
        assertTrue(RimeConfigHelper.prepareEngine(context))
        assertTrue(RimeConfigHelper.ensureDeployment(context))
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeId = "${context.packageName}/com.kingzcheung.xime.service.XimeInputMethodService"
        shell("ime enable $imeId"); shell("ime set $imeId")
        rule.setContent {
            AndroidView(factory = { FrameLayout(it).also { frame ->
                // 不学习：不然打过一遍的句子以后总排第一，量不出整理前后的差别。
                editor = EditText(it).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    if (!learns) imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
                editor.addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(text: android.text.Editable?) {
                        if (!text.isNullOrEmpty()) filledAt = SystemClock.uptimeMillis()
                    }
                })
                frame.addView(editor, FrameLayout.LayoutParams(-1, 180))
            } })
        }
        rule.waitForIdle()
        rule.runOnUiThread { editor.requestFocus(); imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
        var found: XimeInputMethodService? = null
        rule.waitUntil(60_000) {
            rule.runOnUiThread { found = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::findService) }
            found?.inputReadiness?.ticket() != null && found?.keyboardCallbacks != null
        }
        service = checkNotNull(found)
        try { block(context) } finally { SchemaManager.setEnabledSchemas(context, enabled) }
    }

    private fun switchTo(schema: String) {
        rule.runOnUiThread { service.schemaController.switchSchema(schema) }
        drain(); SystemClock.sleep(1500); drain()
        assertTrue("没切到 $schema", service.uiState.value.currentSchemaId == schema)
    }

    /**
     * 一次打字：上屏的字、引擎里剩下的编码、按空格那一刻候选栏上的首选、抬手到出字多少毫秒（没出字是 -1）。
     * [seen]：照 ShownFrame 的规矩，空格该上屏的首选：栏上这一版满 [ShownFrame.SEEN_MS] 就是它；前一版被换掉前已经满
     * SEEN_MS、这一版按下前不到 SEEN_MS 才换上（[replacedLate]），是前一版；都不是，谁也没看清，不判（null）。
     * 只在 afterShown 时记。[borderline]：离 SEEN_MS 太近说不清（见 [BORDER_MS]）；[ages] 是这一版上来多久、前一版在栏上多久。
     */
    private class Typed(val text: String, val left: String, val shown: String, val millis: Long,
        val seen: String? = null, val replacedLate: Boolean = false, val borderline: Boolean = false, val ages: String = "")

    private fun type(schema: String, letters: String, gap: Long, delay: Long, hold: Long = 40, afterShown: Boolean = false,
        stable: Boolean = false, next: String? = null): Typed {
        val keys = letters.map { letter ->
            if (schema == "pinyin_14jian") groups.firstOrNull { letter in it } ?: letter.toString() else letter.toString() }
        rule.runOnUiThread { editor.setText("") }
        drain()
        filledAt = 0L
        keys.dropLast(1).forEach { key ->
            rule.runOnUiThread { press(service, schema, key) }
            SystemClock.sleep(gap)
        }
        val before = service.candidateState.value.engineRevision
        rule.runOnUiThread { press(service, schema, keys.last()) }
        // 候选栏上每一版首选和放上来的时刻（只在 afterShown 时记）。
        val versions = ArrayList<Pair<Long, String>>()
        if (afterShown) {
            // 从候选真的放上来算起：模拟器慢，从按键算会差几十毫秒，按下时就还不算看清。
            val limit = SystemClock.uptimeMillis() + 3000
            while (service.candidateState.value.engineRevision == before && SystemClock.uptimeMillis() < limit) SystemClock.sleep(2)
            // 等的这段时间里停顿整理可能换上新的一版（模拟器上显示比按键晚，停顿是从按键算的），一版一版记下来。
            // [stable]：从最后一次换候选算起等 [delay]（停顿整理换上的那一版也要看清），最多 3 秒。
            var revision = -1L
            var end = SystemClock.uptimeMillis() + delay
            val cap = SystemClock.uptimeMillis() + 3000
            while (true) {
                val state = service.candidateState.value
                if (state.engineRevision != revision) {
                    revision = state.engineRevision
                    versions.add(SystemClock.uptimeMillis() to state.candidates.firstOrNull().orEmpty())
                    if (stable) end = minOf(cap, SystemClock.uptimeMillis() + delay)
                }
                if (SystemClock.uptimeMillis() >= end) break
                SystemClock.sleep(2)
            }
        } else SystemClock.sleep(delay)
        var shown = ""
        var released = 0L
        var pressed = 0L
        rule.runOnUiThread {
            shown = service.candidateState.value.candidates.firstOrNull().orEmpty()
            pressed = SystemClock.uptimeMillis()
            service.keyboardCallbacks!!.onKeyPressDown?.invoke("space")
        }
        // 和 ShownFrame 一样判断按下时看清的是哪一版：这一版已经在栏上满 SEEN_MS 就是它；不然，前一版在被换掉以前
        // 已经在栏上满 SEEN_MS（onShown 只在这时记下被换掉的那一版）、这一版是按下前不到 SEEN_MS 才换上的，就是前一版；
        // 都不是，就是谁也没看清，键盘上屏整理完的首选。键盘在主线程放上候选时记时刻，这里另一个线程
        // 每 2 毫秒看一次，两边差几毫秒；离 SEEN_MS 不到 [BORDER_MS] 的说不清，不判，只数个数。
        val last = versions.lastOrNull()
        val previous = versions.getOrNull(versions.size - 2)
        val lastAge = last?.let { pressed - it.first } ?: -1L
        val previousUp = if (last != null && previous != null) last.first - previous.first else -1L
        fun near(age: Long) = age >= 0 && kotlin.math.abs(age - ShownFrame.SEEN_MS) < BORDER_MS
        val borderline = near(lastAge) || (lastAge < ShownFrame.SEEN_MS && near(previousUp))
        val replacedLate = !borderline && previous != null && previous.second != last?.second &&
            lastAge < ShownFrame.SEEN_MS && previousUp >= ShownFrame.SEEN_MS
        // 谁也没看清时键盘上屏整理完的首选，按下时可能还在整理，这里不知道是哪一句，也不判。
        val seen = when {
            last == null || borderline -> null
            replacedLate -> previous!!.second
            lastAge >= ShownFrame.SEEN_MS -> last.second
            else -> null
        }
        SystemClock.sleep(hold)
        rule.runOnUiThread { released = SystemClock.uptimeMillis(); service.keyboardCallbacks!!.onKeyPress("space", false)
            // 空格一抬手就按下一个字母：它排在空格后面，不许把空格等着的整理打断成半截。
            if (next != null) press(service, schema, next) }
        drain(); SystemClock.sleep(150); drain()
        var text = ""
        rule.runOnUiThread { text = editor.text.toString() }
        // 多按的那个字母像人一样退格删掉，不然它混进下一轮（「啊我们一起去吃饭」，51719409762）。
        if (next != null) { rule.runOnUiThread { service.keyboardCallbacks!!.onKeyPress("delete", false) }; drain(); SystemClock.sleep(150); drain() }
        val left = service.rimeEngine.getInput()
        if (left.isNotEmpty()) { service.rimeEngine.clearQueuedComposition(); rule.runOnUiThread { service.updateUI() }; drain() }
        return Typed(text, left, shown, if (filledAt == 0L) -1 else filledAt - released, seen, replacedLate, borderline,
            "shown=${lastAge}ms previousUp=${previousUp}ms")
    }

    @Test fun everySpaceCommitsTheWholeSentence(): Unit = withKeyboard {
        val failures = ArrayList<String>()
        var total = 0
        for ((schema, inputs) in cases) {
            switchTo(schema)
            for (letters in inputs) {
                type(schema, letters, 70, 1500)   // 先慢慢打一遍，让引擎和模型都热起来，结果不算
                for (delay in 0L..480L step 20L) {
                    val typed = type(schema, letters, 70, delay)
                    val fine = typed.text.isNotEmpty() && typed.text.all { it.code > 0x2E80 } && typed.left.isEmpty()
                    total++
                    if (!fine) failures.add("$schema $letters 隔 $delay 毫秒：上屏「${typed.text}」，还剩「${typed.left}」")
                    Log.i(TAG, "$schema $letters delay=$delay fine=$fine text=${typed.text} left=${typed.left} ms=${typed.millis}")
                }
            }
        }
        Log.i(TAG, "RESULT total=$total failed=${failures.size}")
        assertTrue("${failures.size}/$total 次空格没按预期上屏：\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** 在编辑框现在的光标处打一串，停够了，返回候选栏上的首选。 */
    private fun firstAfterPause(schema: String, letters: String): String {
        letters.map { letter -> if (schema == "pinyin_14jian") groups.firstOrNull { letter in it } ?: letter.toString() else letter.toString() }
            .forEach { key -> rule.runOnUiThread { press(service, schema, key) }; SystemClock.sleep(90) }
        drain(); SystemClock.sleep(2500); drain()
        return service.candidateState.value.candidates.firstOrNull().orEmpty()
    }

    /**
     * 回头改错词（2026-12-26）：上屏的词退格删掉、原样重打，键盘要说得出刚删掉的是哪个，有整句模型时停一下首选不再是它；
     * 光标点回句子中间打字，后面的字也交给引擎。
     */
    @Test fun aWordDeletedAndTypedAgainIsNotOfferedFirst() {
        learns = true
        withKeyboard { context ->
            val models = java.io.File(context.filesDir, "rime/t9_rerank.onnx").exists()
            val failures = ArrayList<String>()
            fun check(fine: Boolean, what: String) { Log.i(TAG, "retype fine=$fine $what"); if (!fine) failures.add(what) }
            fun context(): String { var text = ""; rule.runOnUiThread { text = service.sentenceContextBefore().orEmpty() }; return text }
            for ((schema, word, middle) in listOf(Triple("rime_ice", "canguan", "pingfen"), Triple("pinyin_14jian", "canguan", "pingfen"),
                Triple("t9_pinyin", "2264826", "7464336"))) {
                switchTo(schema)
                rule.runOnUiThread { editor.setText("我们下午去"); editor.setSelection(5) }
                drain(); SystemClock.sleep(300)
                val wrong = firstAfterPause(schema, word)
                rule.runOnUiThread { service.keyboardCallbacks!!.onKeyPressDown?.invoke("space"); service.keyboardCallbacks!!.onKeyPress("space", false) }
                drain(); SystemClock.sleep(300); drain()
                check(editor.text.toString() == "我们下午去$wrong", "$schema 上屏「${editor.text}」，首选是「$wrong」")
                // 一下一下按，删到位为止：上屏以后马上按的那一下可能只是收起联想，不删字。
                var presses = 0
                while (editor.text.length > 5 && presses++ < 3 * wrong.length) {
                    rule.runOnUiThread { service.keyboardCallbacks!!.onKeyPressDown?.invoke("delete"); service.keyboardCallbacks!!.onKeyPress("delete", false) }
                    drain(); SystemClock.sleep(400); drain()
                }
                check(editor.text.toString() == "我们下午去", "$schema 退格以后「${editor.text}」")
                val told = context()
                check(com.kingzcheung.xime.rime.CursorText.removed(told) == wrong, "$schema 刚删掉「$wrong」，交给引擎的是「${told.map { if (it < ' ') '|' else it }.joinToString("")}」")
                val again = firstAfterPause(schema, word)
                check(!models || again != wrong, "$schema 删掉「$wrong」重打，首选「$again」（整句模型 $models）")
                service.rimeEngine.clearQueuedComposition(); rule.runOnUiThread { service.updateUI() }; drain()

                rule.runOnUiThread { editor.setText("这家店的是多少"); editor.setSelection(4) }
                drain(); SystemClock.sleep(300)
                check(com.kingzcheung.xime.rime.CursorText.after(context()) == "是多少", "$schema 光标后面是「${com.kingzcheung.xime.rime.CursorText.after(context())}」")
                val first = firstAfterPause(schema, middle)
                check(!models || first == "评分", "$schema 这家店的【$middle】是多少，首选「$first」（整句模型 $models）")
                service.rimeEngine.clearQueuedComposition(); rule.runOnUiThread { service.updateUI() }; drain()
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        }
    }

    /**
     * 打得快、打完就按：上屏整理好的那一句，和停够了再按一样。看清候选才按（停顿整理还没到）：上屏当时候选栏上的首选。
     * 顺带记下空格到出字的时间：马上按的和早就整理好的（1500 毫秒）比。
     */
    @Test fun aFastSpaceTakesTheFinalSentenceAndALaterOneWhatWasShown(): Unit = withKeyboard {
        spaceBudget(5000L)   // 看的是「等得起时上屏哪一句」，不看这台模拟器快不快
        val failures = ArrayList<String>()
        val fast = ArrayList<Long>(); val settled = ArrayList<Long>()
        var changed = 0
        var borderline = 0
        for ((schema, inputs) in sentences) {
            switchTo(schema)
            for (letters in inputs) {
                type(schema, letters, 70, 1500)
                val final = type(schema, letters, 70, 1500)
                settled.add(final.millis)
                for (delay in listOf(70L, 110L, 150L)) {
                    val typed = type(schema, letters, 70, delay)
                    fast.add(typed.millis)
                    if (typed.shown != final.text) changed++
                    if (typed.text != final.text) failures.add("$schema $letters 隔 $delay 毫秒：上屏「${typed.text}」，停够了是「${final.text}」")
                    Log.i(TAG, "$schema $letters delay=$delay shown=${typed.shown} text=${typed.text} final=${final.text} ms=${typed.millis} settled=${final.millis}")
                }
                // 每键 300 毫秒的人，看清了候选才按：栏上最后一版（停顿整理换上的也算）放了 330 毫秒再按，上屏的就是它。
                // 以前从候选第一次放上来算 330 毫秒，九键的整理常在那之后 0.1～0.2 秒才换上，按下时新的一版还没看清，
                // 键盘照规矩上屏整理后的，测试却拿栏上的比，时好时坏（51235559543、51256065461）。
                val seen = type(schema, letters, 300, 330, afterShown = true, stable = true)
                if (seen.seen == null) failures.add("$schema $letters 看清了再按：按下时栏上那一版没放满 ${ShownFrame.SEEN_MS} 毫秒，测不了（${seen.ages}）")
                else if (seen.text != seen.seen) failures.add("$schema $letters 看清了再按：上屏「${seen.text}」，看清的首选是「${seen.seen}」（${seen.ages}）")
                if (seen.borderline) borderline++
                Log.i(TAG, "$schema $letters seen shown=${seen.shown} seen=${seen.seen} replacedLate=${seen.replacedLate} borderline=${seen.borderline} ${seen.ages} text=${seen.text}")
                // 看清了按下去，抬手前停顿整理刚好换了候选：上屏的仍是按下时看清的。按下时谁也没看清的（整理就在按下前
                // 不久换上）不判，只数个数。
                val across = type(schema, letters, 220, 270, hold = 130, afterShown = true)
                if (across.seen != null && across.text != across.seen) failures.add("$schema $letters 按着时候选换了：上屏「${across.text}」，按下时看清的首选是「${across.seen}」（${across.ages}）")
                if (across.borderline) borderline++
                Log.i(TAG, "$schema $letters across shown=${across.shown} seen=${across.seen} replacedLate=${across.replacedLate} borderline=${across.borderline} ${across.ages} text=${across.text}")
            }
        }
        fun List<Long>.middle() = sorted()[size / 2]
        Log.i(TAG, "RESULT fast=${fast.size} changedByRefining=$changed borderline=$borderline failed=${failures.size} " +
            "fastMs=${fast.middle()}/${fast.max()} settledMs=${settled.middle()}/${settled.max()} scoring=${service.rimeEngine.t9ScoringStatus()}")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** 打完马上按空格、紧接着按下一个字母（12-25）：上屏的仍是整理好的那一句，后面的字母不抢。 */
    @Test fun aKeyRightAfterTheSpaceDoesNotCutTheSentenceShort(): Unit = withKeyboard {
        spaceBudget(5000L)
        val failures = ArrayList<String>()
        var total = 0; var changed = 0
        for ((schema, inputs) in sentences) {
            switchTo(schema)
            for (letters in inputs) {
                type(schema, letters, 70, 1500)
                val final = type(schema, letters, 70, 1500).text
                for (delay in listOf(0L, 40L, 80L, 120L)) for (hold in listOf(10L, 40L, 80L)) {
                    val typed = type(schema, letters, 70, delay, hold = hold, next = when (schema) { "pinyin_14jian" -> "as"; "t9_pinyin" -> "2"; else -> "a" })
                    total++
                    if (typed.shown != final) changed++
                    if (!typed.text.startsWith(final)) failures.add("$schema $letters 隔 $delay 毫秒、按 $hold 毫秒：上屏「${typed.text}」，停够了是「$final」")
                    Log.i(TAG, "$schema $letters then-key delay=$delay hold=$hold shown=${typed.shown} text=${typed.text} final=$final")
                }
            }
        }
        Log.i(TAG, "RESULT thenKey total=$total changedByRefining=$changed failed=${failures.size}")
        assertTrue("${failures.size}/$total\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** 改过的上限改回去：输入法服务一直活着，不改回去后面的测试会跟着顺序变。 */
    private var restoreBudget: (() -> Unit)? = null

    @After fun restoreSpaceBudget() { restoreBudget?.invoke(); restoreBudget = null }

    /** 空格最多等多久算慢（见 ImeSessionController.spacePause）。 */
    private fun spaceBudget(millis: Long) {
        val controller = service.sessionController
        val pause = controller.javaClass.getDeclaredField("spacePause").apply { isAccessible = true }
        val wait = controller.javaClass.getDeclaredField("t9SpaceWaitMs").apply { isAccessible = true }
        val before = pause.get(controller) to wait.getLong(controller)
        if (restoreBudget == null) restoreBudget = { pause.set(controller, before.first); wait.setLong(controller, before.second) }
        pause.set(controller, OmissionPause(budgetMs = millis))
        wait.setLong(controller, millis)
    }

    /** 慢手机：连着几次打完马上按空格都等久了，以后按空格不再等；停下来看候选时照旧整理。 */
    @Test fun slowSpacesDoNotStopTheRefinementOfAPause(): Unit = withKeyboard { context ->
        spaceBudget(0L)
        val full = java.io.File(context.filesDir, "rime/t9_ngram.lm").length() > 100_000_000L
        val failures = ArrayList<String>()
        for ((schema, letters, refined) in listOf(
            Triple("rime_ice", "bachexinghechepaigaosuwo", "把车型和车牌告诉我"),
            Triple("pinyin_14jian", "bachexinghechepaigaosuwo", "把车型和车牌告诉我"),
            Triple("pinyin_14jian", "woyuelenvpengyouqujingdian", "我约了女朋友去景点"))) {
            switchTo(schema)
            repeat(4) { type(schema, letters, 70, 70) }
            val final = type(schema, letters, 70, 1500)
            Log.i(TAG, "$schema $letters slow spaces, then a pause: ${final.text} full=$full")
            if (full && final.text != refined) failures.add("$schema 停够了上屏「${final.text}」，该是「$refined」")
        }
        Log.i(TAG, "RESULT slowSpaces failed=${failures.size}")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** 滑行每一笔前面补的 '（手动分词也是它）、关掉漏键和顺序纠错：停一下照样整理整句（12-25，以前都不整理）。 */
    @Test fun separatorsAndSwitchedOffCorrectionsStillRefine(): Unit = withKeyboard { context ->
        val full = java.io.File(context.filesDir, "rime/t9_ngram.lm").length() > 100_000_000L
        val failures = ArrayList<String>()
        fun check(what: String, schema: String, letters: String) {
            type(schema, letters, 70, 1500)
            val final = type(schema, letters, 70, 1500).text
            Log.i(TAG, "$schema $letters $what: $final full=$full scoring=${service.rimeEngine.t9ScoringStatus()}")
            if (full && final != "把车型和车牌告诉我") failures.add("$what $schema $letters 停够了上屏「$final」")
        }
        val typos = listOf(com.kingzcheung.xime.settings.SpellingPatches.Typo.OMISSION, com.kingzcheung.xime.settings.SpellingPatches.Typo.TRANSPOSITION)
        val before = typos.map { com.kingzcheung.xime.settings.SpellingPatches.typo(context, it) }
        try {
            for (schema in listOf("rime_ice", "pinyin_14jian")) {
                switchTo(schema)
                check("分词符", schema, "bachexing'hechepai'gaosuwo")
            }
            switchTo("rime_ice")
            typos.forEach { com.kingzcheung.xime.settings.SpellingPatches.setTypo(context, it, false) }
            check("纠错关了", "rime_ice", "bachexinghechepaigaosuwo")
        } finally {
            typos.zip(before).forEach { (typo, on) -> com.kingzcheung.xime.settings.SpellingPatches.setTypo(context, typo, on) }
        }
        Log.i(TAG, "RESULT separators failed=${failures.size}")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** 一句里夹着简拼（什么 只打 sm，12-25）：停一下换上的那句，按空格上屏的就是它，不变回打字时的。 */
    @Test fun wordsTypedByInitialsStayUntilTheSpace(): Unit = withKeyboard { context ->
        val full = java.io.File(context.filesDir, "rime/t9_ngram.lm").length() > 100_000_000L
        val failures = ArrayList<String>()
        for ((schema, letters, wanted) in listOf(
            Triple("rime_ice", "tasmshihouhuilai", "他什么时候回来"),
            Triple("pinyin_14jian", "tasmshihouhuilai", "他什么时候回来"),
            Triple("pinyin_14jian", "wobuzdzenmezuo", "我不知道怎么做"),
            Triple("t9_pinyin", "96289393663986", "我不知道怎么做"),
            Triple("t9_pinyin", "4794343426526", "还是这个好看"))) {
            if (service.uiState.value.currentSchemaId != schema) switchTo(schema)
            type(schema, letters, 70, 1500)
            val typed = type(schema, letters, 70, 1500)
            Log.i(TAG, "$schema $letters initials: shown=${typed.shown} text=${typed.text} full=$full scoring=${service.rimeEngine.t9ScoringStatus()}")
            if (typed.text != typed.shown) failures.add("$schema $letters 看见「${typed.shown}」，上屏「${typed.text}」")
            if (full && typed.text != wanted) failures.add("$schema $letters 上屏「${typed.text}」，该是「$wanted」")
        }
        Log.i(TAG, "RESULT initials failed=${failures.size}")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** 先选前半句：键序、点哪个、剩下的首选该是什么（装了整句模型时；云端主机引擎上选完再停一下才对的几句）。 */
    private val picks = mapOf(
        "rime_ice" to listOf(Triple("haichagecanguan", "还差个", "餐馆"), Triple("zhefujinyoumeiyoucanguan", "这附近", "有没有餐馆"),
            Triple("canguanzhoubianyounaxiejingdiana", "餐馆", "周边有哪些景点啊")),
        "pinyin_14jian" to listOf(Triple("dengwotanwanxiangmu", "等我", "谈完项目"),
            Triple("canguanzhoubianyounaxiejingdiana", "餐馆", "周边有哪些景点啊")),
    )

    /**
     * 只有完整版的词组模型分得清的句子：精简模型读「等我」后面仍是「贪玩项目」（模拟器 51192264155）。
     * 选句子要两种算法都明显分得开：重排模型在手机上自己算，模拟器上是 ONNX Runtime 算（日志里 rerank=onnx，51281309763），同一句分数差零点几。
     * 「要在｜哪站上车」两种算出的差正好跨过门槛（自己算多赢 0.7，ONNX Runtime 算差 1），手机上对、模拟器上错
     * （51251702200），换成「这附近｜有没有餐馆」（两种都比门槛多 15 以上，云端主机引擎 2026-12-23）。
     */
    private val fullModelOnly = setOf("dengwotanwanxiangmu", "zhefujinyoumeiyoucanguan")

    /** 选好前半句以后，剩下的部分也接着选好的字整理，而且不等打字的停顿。 */
    @Test fun theRestAfterAPickIsRefinedToo(): Unit = withKeyboard { context ->
        val full = java.io.File(context.filesDir, "rime/t9_ngram.lm").length() > 100_000_000L
        val failures = ArrayList<String>()
        var picked = 0; var changed = 0
        for ((schema, inputs) in picks) {
            switchTo(schema)
            for ((letters, first, rest) in inputs) {
                val keys = letters.map { letter ->
                    if (schema == "pinyin_14jian") groups.firstOrNull { letter in it } ?: letter.toString() else letter.toString() }
                repeat(2) { round ->   // 第一遍让模型热起来，不算
                    rule.runOnUiThread { editor.setText("") }
                    drain()
                    keys.forEach { key -> rule.runOnUiThread { press(service, schema, key) }; SystemClock.sleep(300) }
                    SystemClock.sleep(1500); drain()
                    val index = service.candidateState.value.candidates.indexOf(first)
                    if (index < 0) Log.i(TAG, "$schema $letters pick=$first absent in ${service.candidateState.value.candidates}")
                    else {
                        val before = service.candidateState.value.engineRevision
                        val at = SystemClock.uptimeMillis()
                        rule.runOnUiThread { service.keyRouter.selectCandidate(index) }
                        val limit = at + 5000
                        while (service.candidateState.value.engineRevision == before && SystemClock.uptimeMillis() < limit) SystemClock.sleep(2)
                        val now = service.candidateState.value
                        while (service.candidateState.value.engineRevision == now.engineRevision && SystemClock.uptimeMillis() < limit) SystemClock.sleep(2)
                        val refined = service.candidateState.value
                        val millis = SystemClock.uptimeMillis() - at
                        Log.i(TAG, "$schema $letters round=$round pick=$first now=${now.candidates.firstOrNull()} " +
                            "refined=${refined.candidates.firstOrNull()} ms=$millis scoring=${service.rimeEngine.t9ScoringStatus()}")
                        if (round == 1) {
                            picked++
                            if (refined.candidates.firstOrNull() != now.candidates.firstOrNull()) changed++
                            if (refined.candidates.firstOrNull() != rest && (full || letters !in fullModelOnly))
                                failures.add("$schema 选了「$first」，剩下的首选是「${refined.candidates.firstOrNull()}」，该是「$rest」")
                        }
                    }
                    service.rimeEngine.clearQueuedComposition(); rule.runOnUiThread { service.updateUI() }; drain()
                }
            }
        }
        val scoring = service.rimeEngine.t9ScoringStatus()
        Log.i(TAG, "RESULT picked=$picked changedByRefining=$changed failed=${failures.size} scoring=$scoring $failures")
        assertTrue("前半句都不在候选栏上", picked > 0)
        // 没带整句模型的包没有东西可整理。
        if ("sentence=ready" in scoring.toString()) {
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
            assertTrue("选完以后没有整理过", changed > 0)
        }
    }

    private fun press(service: XimeInputMethodService, schema: String, key: String) {
        if (schema != "t9_pinyin") return checkNotNull(service.keyboardCallbacks).onKeyPress(key, false)
        val field = service.keyboardViewModel.javaClass.getDeclaredField("retainedT9Controller").apply { isAccessible = true }
        (field.get(service.keyboardViewModel) as com.kingzcheung.xime.rime.T9InputController).onDigitPressed(key)
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText() }

    private fun findService(view: View): XimeInputMethodService? {
        var context: Context? = view.context
        while (context != null) {
            if (context is XimeInputMethodService) return context
            context = (context as? ContextWrapper)?.baseContext?.takeUnless { it === context }
        }
        if (view is ViewGroup) for (index in 0 until view.childCount) findService(view.getChildAt(index))?.let { return it }
        return null
    }

    private companion object {
        const val TAG = "SpaceAfterTyping"
        /** 离 [ShownFrame.SEEN_MS] 多近就说不清：键盘和测试在两个线程上看候选什么时候换，差几毫秒。 */
        const val BORDER_MS = 10L
    }
}
