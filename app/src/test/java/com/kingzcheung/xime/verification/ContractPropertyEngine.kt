package com.kingzcheung.xime.verification

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque
import kotlin.random.Random

/**
 * 轻量、零外部依赖的 Kotlin 属性测试 / 状态机测试 / 有界状态空间 BFS 检验引擎。
 *
 * 特性：
 * - 固定种子可复现，支持 JVM 系统属性覆盖：
 *   - `-Dcyime.verify.seed=<Long>`
 *   - `-Dcyime.verify.iterations=<Int>`
 * - 每次属性检查优先运行显式边界样本（edgeCases），再运行随机样本。
 * - 失败时执行迭代式 Shrinking（普通输入）或 Delta-Debugging（状态机命令序列），找出最小反例。
 * - 失败时把种子、原始输入、最小反例和复现命令落盘到 `app/build/reports/verification/counterexamples/`。
 */
internal object ContractProperty {
    private val seedOverride: Long?
        get() = System.getProperty("cyime.verify.seed")?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull()

    private val iterationsOverride: Int?
        get() = System.getProperty("cyime.verify.iterations")?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()?.coerceAtLeast(1)

    fun effectiveSeed(defaultSeed: Long): Long = seedOverride ?: defaultSeed

    fun effectiveIterations(defaultIterations: Int): Int = iterationsOverride ?: defaultIterations

    fun <T> forAll(
        invariantId: String,
        propertyName: String,
        defaultSeed: Long,
        defaultIterations: Int = 120,
        edgeCases: List<T> = emptyList(),
        shrink: (T) -> Sequence<T> = { emptySequence() },
        describe: (T) -> String = { it.toString() },
        generate: (Random) -> T,
        check: (T) -> Unit,
    ) {
        val seed = effectiveSeed(defaultSeed)
        val iterations = effectiveIterations(defaultIterations)

        for ((index, sample) in edgeCases.withIndex()) {
            val failure = runCheck(sample, check)
            if (failure != null) {
                val (shrunk, shrunkFailure, shrinkSteps) = shrinkValue(sample, failure, shrink, check)
                reportFailure(
                    invariantId = invariantId,
                    propertyName = propertyName,
                    kind = "property_edge_case",
                    seed = seed,
                    iteration = -(index + 1),
                    original = describe(sample),
                    shrunk = describe(shrunk),
                    shrinkSteps = shrinkSteps,
                    failure = shrunkFailure,
                )
            }
        }

        val random = Random(seed)
        for (i in 0 until iterations) {
            val sample = generate(random)
            val failure = runCheck(sample, check)
            if (failure != null) {
                val (shrunk, shrunkFailure, shrinkSteps) = shrinkValue(sample, failure, shrink, check)
                reportFailure(
                    invariantId = invariantId,
                    propertyName = propertyName,
                    kind = "property_random",
                    seed = seed,
                    iteration = i,
                    original = describe(sample),
                    shrunk = describe(shrunk),
                    shrinkSteps = shrinkSteps,
                    failure = shrunkFailure,
                )
            }
        }
    }

    /**
     * 随机状态机测试：每条随机序列执行全部命令并在每一步检查不变量；
     * 一旦失败，使用 Delta-Debugging 将命令序列收缩为最短可复现反例。
     */
    fun <Cmd> stateful(
        invariantId: String,
        propertyName: String,
        defaultSeed: Long,
        defaultSequences: Int = 40,
        minSteps: Int = 6,
        maxSteps: Int = 20,
        generateStep: (Random) -> Cmd,
        describeStep: (Cmd) -> String = { it.toString() },
        runSequence: (List<Cmd>) -> Unit,
    ) {
        val seed = effectiveSeed(defaultSeed)
        val sequences = effectiveIterations(defaultSequences)
        val random = Random(seed)
        for (i in 0 until sequences) {
            val length = random.nextInt(minSteps, maxSteps + 1)
            val commands = List(length) { generateStep(random) }
            val failure = runCheck(commands, runSequence)
            if (failure != null) {
                val (shrunk, shrunkFailure, shrinkSteps) = deltaDebugSequence(commands, failure, runSequence)
                val fmt: (List<Cmd>) -> String = { seq ->
                    seq.mapIndexed { idx, cmd -> "${idx + 1}. ${describeStep(cmd)}" }.joinToString("\n")
                }
                reportFailure(
                    invariantId = invariantId,
                    propertyName = propertyName,
                    kind = "stateful_sequence",
                    seed = seed,
                    iteration = i,
                    original = "(${commands.size} steps)\n${fmt(commands)}",
                    shrunk = "(${shrunk.size} steps)\n${fmt(shrunk)}",
                    shrinkSteps = shrinkSteps,
                    failure = shrunkFailure,
                )
            }
        }
    }

    data class BfsReport(val statesExplored: Int, val transitionsExplored: Int)

    /**
     * 有限状态空间穷尽 BFS 模型检验：
     * 从初始状态集合出发探索所有可达状态与动作转移，记录状态数、转移边数，
     * 并在每个可达状态与每条转移边上检查不变量。
     */
    fun <State, Action> exhaustiveBfs(
        invariantId: String,
        modelName: String,
        initialStates: Collection<State>,
        actionsFor: (State) -> List<Action>,
        step: (State, Action) -> State,
        maxStates: Int = 100_000,
        checkState: (State, List<String>) -> Unit,
        checkTransition: (State, Action, State, List<String>) -> Unit,
    ): BfsReport {
        val visited = LinkedHashSet<State>()
        val traceOf = HashMap<State, List<String>>()
        val queue = ArrayDeque<State>()
        var transitions = 0

        for (init in initialStates) {
            if (visited.add(init)) {
                traceOf[init] = emptyList()
                checkState(init, emptyList())
                queue.addLast(init)
            }
        }

        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val trace = traceOf.getValue(current)
            for (action in actionsFor(current)) {
                val next = step(current, action)
                val nextTrace = trace + action.toString()
                transitions++
                try {
                    checkTransition(current, action, next, nextTrace)
                } catch (e: Throwable) {
                    reportFailure(
                        invariantId = invariantId,
                        propertyName = modelName,
                        kind = "bounded_model_check_transition",
                        seed = 0L,
                        iteration = transitions,
                        original = "trace=${nextTrace.joinToString(" -> ")}\nfrom=$current\naction=$action\nto=$next",
                        shrunk = "trace=${nextTrace.joinToString(" -> ")}\nfrom=$current\naction=$action\nto=$next",
                        shrinkSteps = 0,
                        failure = e,
                    )
                }
                if (visited.add(next)) {
                    check(visited.size <= maxStates) {
                        "[$invariantId/$modelName] 有界状态空间超出上限 $maxStates，模型不再有界"
                    }
                    traceOf[next] = nextTrace
                    try {
                        checkState(next, nextTrace)
                    } catch (e: Throwable) {
                        reportFailure(
                            invariantId = invariantId,
                            propertyName = modelName,
                            kind = "bounded_model_check_state",
                            seed = 0L,
                            iteration = visited.size,
                            original = "trace=${nextTrace.joinToString(" -> ")}\nstate=$next",
                            shrunk = "trace=${nextTrace.joinToString(" -> ")}\nstate=$next",
                            shrinkSteps = 0,
                            failure = e,
                        )
                    }
                    queue.addLast(next)
                }
            }
        }
        return BfsReport(visited.size, transitions)
    }

    private fun <T> runCheck(value: T, check: (T) -> Unit): Throwable? = try {
        check(value)
        null
    } catch (e: Throwable) {
        e
    }

    private fun <T> shrinkValue(
        initial: T,
        initialFailure: Throwable,
        shrink: (T) -> Sequence<T>,
        check: (T) -> Unit,
        maxSteps: Int = 80,
    ): Triple<T, Throwable, Int> {
        var best = initial
        var bestFailure = initialFailure
        var steps = 0
        while (steps < maxSteps) {
            var improved = false
            for (candidate in shrink(best)) {
                val failure = runCheck(candidate, check)
                if (failure != null) {
                    best = candidate
                    bestFailure = failure
                    steps++
                    improved = true
                    break
                }
            }
            if (!improved) break
        }
        return Triple(best, bestFailure, steps)
    }

    private fun <Cmd> deltaDebugSequence(
        initial: List<Cmd>,
        initialFailure: Throwable,
        runSequence: (List<Cmd>) -> Unit,
    ): Triple<List<Cmd>, Throwable, Int> {
        var best = initial
        var bestFailure = initialFailure
        var steps = 0
        var chunkSize = (best.size / 2).coerceAtLeast(1)

        // 先尝试按块删除（ddmin 风格），再逐条删减，直到局部极小。
        while (best.size > 1 && steps < 120) {
            var reduced = false
            var start = 0
            while (start < best.size && steps < 120) {
                val end = (start + chunkSize).coerceAtMost(best.size)
                val candidate = best.subList(0, start) + best.subList(end, best.size)
                if (candidate.isNotEmpty()) {
                    val failure = runCheck(candidate, runSequence)
                    if (failure != null) {
                        best = candidate
                        bestFailure = failure
                        steps++
                        reduced = true
                        break
                    }
                }
                start += chunkSize
            }
            if (!reduced) {
                if (chunkSize == 1) break
                chunkSize = (chunkSize / 2).coerceAtLeast(1)
            }
        }
        return Triple(best, bestFailure, steps)
    }

    private fun reportFailure(
        invariantId: String,
        propertyName: String,
        kind: String,
        seed: Long,
        iteration: Int,
        original: String,
        shrunk: String,
        shrinkSteps: Int,
        failure: Throwable,
    ): Nothing {
        val reproduceCmd =
            "uv run --no-project python verification/run_verification.py --mode fast --seed $seed"
        val artifact = persistCounterexample(
            invariantId = invariantId,
            propertyName = propertyName,
            kind = kind,
            seed = seed,
            iteration = iteration,
            original = original,
            shrunk = shrunk,
            shrinkSteps = shrinkSteps,
            error = "${failure::class.java.simpleName}: ${failure.message}",
            reproduceCmd = reproduceCmd,
        )
        val message = buildString {
            appendLine("[$invariantId] 约束违反: $propertyName ($kind)")
            appendLine("  seed=$seed, iteration=$iteration, shrinkSteps=$shrinkSteps")
            appendLine("  error=${failure::class.java.simpleName}: ${failure.message}")
            appendLine("  minimalCounterexample:")
            shrunk.lines().forEach { appendLine("    $it") }
            if (artifact != null) {
                appendLine("  counterexampleFile=${artifact.absolutePath}")
            }
            appendLine("  reproduce=$reproduceCmd")
        }
        throw AssertionError(message, failure)
    }

    private fun persistCounterexample(
        invariantId: String,
        propertyName: String,
        kind: String,
        seed: Long,
        iteration: Int,
        original: String,
        shrunk: String,
        shrinkSteps: Int,
        error: String,
        reproduceCmd: String,
    ): File? = runCatching {
        val reportDir = File("build/reports/verification/counterexamples").apply { mkdirs() }
        val safeName = "${invariantId}_${propertyName}".replace(Regex("[^A-Za-z0-9._-]"), "_")
        val out = File(reportDir, "$safeName.json")
        val json = JSONObject().apply {
            put("invariantId", invariantId)
            put("propertyName", propertyName)
            put("kind", kind)
            put("seed", seed)
            put("iteration", iteration)
            put("shrinkSteps", shrinkSteps)
            put("error", error)
            put("originalInput", original)
            put("minimalCounterexample", shrunk)
            put("reproduceCommand", reproduceCmd)
            put("stackTop", JSONArray(Thread.currentThread().stackTrace.take(8).map { it.toString() }))
        }
        out.writeText(json.toString(2))
        out
    }.getOrNull()
}
