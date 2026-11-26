// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.util.Locale

class ThreadTiming(val threads: Int, val msPerToken: Double, val scoreMs: Double)

/** Scoring a candidate list with each strategy: milliseconds, token-trie nodes decoded, and llama_decode calls. */
class StrategyTiming(
    val candidates: Int,
    val nodes: Int,
    val batchedMs: Double,
    val batchedDecodes: Int,
    val sequentialMs: Double,
    val sequentialDecodes: Int,
    /** flat: every candidate path in its own sequence, one decode per group (0 ms: not measured) */
    val flatMs: Double = 0.0,
    val flatDecodes: Int = 0,
    val flatRows: Int = 0,
)

/** The fixed cost of a decode that carries one token: 20 in a row, median and slowest, for one thread setup. */
class ProbeRow(val label: String, val medianMs: Double, val maxMs: Double)

class BenchmarkResult(
    val features: String,
    val loadMs: Double?,
    val evalTokens: Int,
    val msPerToken: Double,
    val candidates: Int,
    val scoreMs: Double,
    val scoreNodes: Int,
    val scoreDecodes: Int,
    val threads: Int,
    val perThreads: List<ThreadTiming>,
    /** largest log-prob difference when the same text is evaluated in one decode and in chunks of 13 tokens */
    val consistencyDiff: Double?,
    val error: String? = null,
    val strategy: Int = LlmStrategy.DEFAULT,
    val score20: StrategyTiming? = null,
    val score10: StrategyTiming? = null,
    val appendMs: Double? = null,
    val appendTokens: Double = 0.0,
    val saveMs: Double? = null,
    val restoreMs: Double? = null,
    /** the same, one decode against one token per decode (what the sequential scoring does) */
    val consistencyOneByOne: Double? = null,
    /** largest difference between the whole-word log-probs of the 20 candidates scored batched and sequentially */
    val strategyDiff: Double? = null,
    val probes: List<ProbeRow> = emptyList(),
    val threadSetup: ThreadSetup = ThreadSetup(),
    /** the decode cost the native layer fitted over this benchmark's decodes: ms = fixed + perRow x rows (null: not known) */
    val costFixedMs: Double? = null,
    val costRowMs: Double? = null,
) {
    /** Compact on purpose: it is read off a phone screen and typed back. */
    fun format(): String {
        if (error != null) return "Benchmark failed: $error"
        fun f(x: Double) = String.format(Locale.US, "%.1f", x)
        fun f2(x: Double?) = x?.let { String.format(Locale.US, "%.3f", it) } ?: "n/a"
        fun st(t: StrategyTiming?, n: Int) = if (t == null) "Score $n: n/a" else
            "Score $n: batched ${f(t.batchedMs)} ms (${t.nodes} tok, ${t.batchedDecodes} dec), sequential ${f(t.sequentialMs)} ms (${t.nodes} tok, ${t.sequentialDecodes} dec)" +
                (if (t.flatMs > 0) ", flat ${f(t.flatMs)} ms (${t.flatRows} tok, ${t.flatDecodes} dec)" else "")
        val sb = StringBuilder()
        sb.appendLine("CPU: ${features.ifEmpty { "unknown" }.take(120)}")
        sb.appendLine("Load ${loadMs?.let { f(it) + " ms" } ?: "failed"}. Context $evalTokens tokens, $threads threads: ${f(msPerToken)} ms/token. In use: ${LlmStrategy.name(strategy)}")
        sb.appendLine(st(score20, candidates))
        sb.appendLine(st(score10, 10))
        sb.appendLine("Append 1 word: ${appendMs?.let { f(it) } ?: "n/a"} ms (${f(appendTokens)} tok). State save ${saveMs?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a"} / restore ${restoreMs?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a"} ms")
        if (perThreads.isNotEmpty())
            sb.appendLine("Threads (ms/token, score): " + perThreads.joinToString(", ") { "${it.threads}: ${f(it.msPerToken)} / ${f(it.scoreMs)}" })
        if (probes.isNotEmpty()) {
            sb.appendLine("One-token decode, 20 in a row (median/max ms), now: " + threadLabel(threadSetup))
            probes.chunked(2).forEach { pair -> sb.appendLine("  " + pair.joinToString("   ") { "${it.label} ${f(it.medianMs)}/${f(it.maxMs)}" }) }
        }
        if (costFixedMs != null && costRowMs != null) sb.appendLine("Decode cost: ${f(costFixedMs)} ms + ${String.format(Locale.US, "%.2f", costRowMs)} ms per token")
        sb.append("Max log-prob difference: one decode vs 13-token chunks ${f2(consistencyDiff)}, vs one token each ${f2(consistencyOneByOne)}; batched vs sequential scores ${f2(strategyDiff)}")
        return sb.toString()
    }
}

internal fun threadLabel(s: ThreadSetup) =
    (if (s.pool) "pool" else "nopool") + " " + ThreadSetup.priorityName(s.priority) + (if (s.affinity) " fast" else "") +
        (if (s.singleThreads > 0) " ${s.singleThreads}t" else "") + (if (s.poll != ThreadSetup.POLL_WAIT) " poll${s.poll}" else "")

/** Timings for the settings screen: load time, ms per context token, a 20-candidate scoring, thread sweep. */
object Benchmark {
    private val SAMPLES = listOf(
        "Thanks for sending the report. I will go through it this afternoon and get back to you by Friday, " +
            "but please remember that the meeting on Wednesday has been moved to the small room upstairs, and nobody from the other office has confirmed yet whether they can join us, so",
        "Honestly, I think we should just order takeout instead of cooking tonight because everyone is tired, " +
            "the kids have homework, and the fridge is almost empty after the long weekend away. Could you please stop by the shop on your way back and pick up whatever you think we need, and also",
        "The package should arrive between Tuesday and Thursday according to the tracking page, so if nobody is " +
            "home the neighbours can sign for it. Let me know whether you want me to ask them about the parcel before they leave for their holiday on Friday, because otherwise it will sit in the depot until the",
    )
    val CANDIDATES = listOf(
        "the", "a", "to", "and", "you", "it", "that", "we", "they", "be", "my", "your", "morning", "meeting",
        "unbelievably", "don't", "I'm", "Friday", "kitchen", "tomorrow",
    )

    fun run(engine: LlmEngine, done: (BenchmarkResult) -> Unit) {
        engine.reload { loadMs, error ->
            if (loadMs == null) {
                done(fail(error))
                return@reload
            }
            engine.exclusive({ b -> measure(b, engine.features, loadMs, engine.threads(), engine.strategy(), engine.threadSetup()) }) { r ->
                done(r ?: fail("measurement failed"))
            }
        }
    }

    private fun fail(msg: String) = BenchmarkResult("", null, 0, 0.0, 0, 0.0, 0, 0, 0, emptyList(), null, msg.ifEmpty { "model unavailable" })

    internal fun measure(b: LlmBackend, features: String, loadMs: Double, threads: Int, strategy: Int = LlmStrategy.DEFAULT, setup: ThreadSetup = ThreadSetup()): BenchmarkResult {
        // the word memo would answer the repeated scorings from memory: off while measuring, back on after
        b.setMemo(0)
        try { return measureNoMemo(b, features, loadMs, threads, strategy, setup) } finally { b.setMemo(MEMO_CONTEXTS) }
    }

    /** contexts the native word memo keeps in normal use (vb::Config::memo_contexts) */
    const val MEMO_CONTEXTS = 4

    private fun measureNoMemo(b: LlmBackend, features: String, loadMs: Double, threads: Int, strategy: Int, setup: ThreadSetup): BenchmarkResult {
        b.setStrategy(strategy)
        fun evalOnce(variant: Int): ContextInfo {
            // a different text every time so that nothing is reused except the priming prefix
            val c = b.setContext("(${variant}) " + SAMPLES[variant % SAMPLES.size])
            return if (c.status == LlmStatus.OK) c else throw IllegalStateException("context evaluation failed")
        }
        fun scoreOnce(words: List<String>): ScoreInfo {
            val s = b.scoreWords(words)
            return if (s.status == LlmStatus.OK) s else throw IllegalStateException("scoring failed")
        }
        fun medianScore(words: List<String>): ScoreInfo {
            scoreOnce(words)   // warm-up
            val runs = (1..3).map { scoreOnce(words) }.sortedBy { it.ms }
            return runs[1]
        }
        var variant = 0
        evalOnce(variant++)   // warm-up (page faults of the weights)
        val c = evalOnce(variant++)
        val perToken = c.ms / maxOf(1, c.tokensEvaluated)
        val s = medianScore(CANDIDATES)
        val sweep = ArrayList<ThreadTiming>()
        val cores = Runtime.getRuntime().availableProcessors()
        for (n in listOf(2, 3, 4, 5, 6).filter { it <= cores }) {
            b.setThreads(n)
            val ci = evalOnce(variant++)
            sweep += ThreadTiming(n, ci.ms / maxOf(1, ci.tokensEvaluated), medianScore(CANDIDATES).ms)
        }
        b.setThreads(threads)
        // both strategies on the same context
        evalOnce(variant++)
        val ten = CANDIDATES.take(10)
        val timed = ArrayList<Pair<ScoreInfo, ScoreInfo>>()
        val flat = ArrayList<ScoreInfo>()
        for (words in listOf(CANDIDATES, ten)) {
            b.setStrategy(LlmStrategy.BATCHED)
            val bi = medianScore(words)
            b.setStrategy(LlmStrategy.SEQUENTIAL)
            val si = medianScore(words)
            timed += bi to si
            b.setStrategy(LlmStrategy.FLAT)
            flat += medianScore(words)
        }
        var worst = 0.0
        for (k in CANDIDATES.indices) {
            val x = timed[0].first.words[k].logProb
            val y = timed[0].second.words[k].logProb
            if (x.isFinite() && y.isFinite()) worst = maxOf(worst, Math.abs((x - y).toDouble()))
        }
        fun st(p: Pair<ScoreInfo, ScoreInfo>, fl: ScoreInfo, n: Int) = StrategyTiming(n, p.first.nodes, p.first.ms, p.first.decodes, p.second.ms, p.second.decodes, fl.ms, fl.decodes, fl.rows)
        b.setStrategy(strategy)
        // appending one word to a context that is already evaluated (what happens per committed word)
        val base = "(${variant++}) " + SAMPLES[0]
        b.setContext(base)
        var text = base
        val appendMs = ArrayList<Double>()
        var appendTokens = 0.0
        for (w in listOf("report", "meeting", "soon")) {
            text += " $w"
            val ci = b.setContext("$text ")
            if (ci.status == LlmStatus.OK) { appendMs += ci.ms; appendTokens += ci.tokensEvaluated }
        }
        val probes = probeThreads(b, threads, setup)
        val ops = b.stateOps()
        val diff = b.consistency(SAMPLES[0], 13)
        val diff1 = b.consistency(SAMPLES[0], 1)
        return BenchmarkResult(
            features, loadMs, c.tokensEvaluated, perToken, CANDIDATES.size, s.ms, s.nodes, s.decodes, threads, sweep, diff, null, strategy,
            st(timed[0], flat[0], CANDIDATES.size), st(timed[1], flat[1], 10), appendMs.sorted().getOrNull(appendMs.size / 2),
            if (appendMs.isEmpty()) 0.0 else appendTokens / appendMs.size, ops?.first, ops?.second, diff1, worst, probes, setup,
            flat[0].costFixedMs.takeIf { it > 0 }, flat[0].costRowMs.takeIf { it > 0 },
        )
    }

    /**
     * Where the time of a single-token decode goes: the same 20 decodes in a row for thread pool on/off, worker priority,
     * fast cores only, 1/2 threads for a single token and the spin level. Each variant is applied with
     * [LlmBackend.setWorkerPriority] then [LlmBackend.configureThreads] (the pool's threads inherit the worker's priority and
     * cpu mask), and the setup in use is restored at the end.
     */
    internal fun probeThreads(b: LlmBackend, threads: Int, current: ThreadSetup): List<ProbeRow> {
        val low = ThreadSetup.PRIORITY_LOW
        val normal = ThreadSetup.PRIORITY_NORMAL
        val fg = ThreadSetup.PRIORITY_FOREGROUND
        val variants = listOf(
            ThreadSetup(pool = false, priority = low),
            ThreadSetup(pool = false, priority = normal),
            ThreadSetup(pool = true, priority = low),
            ThreadSetup(pool = true, priority = normal),
            ThreadSetup(pool = true, priority = fg),
            ThreadSetup(pool = true, priority = normal, affinity = true),
            ThreadSetup(pool = true, priority = fg, affinity = true),
            ThreadSetup(pool = true, priority = normal, singleThreads = 2),   // a pool of 2 / 1 threads
            ThreadSetup(pool = true, priority = normal, singleThreads = 1),
            ThreadSetup(pool = true, priority = normal, poll = ThreadSetup.POLL_SPIN),
            ThreadSetup(pool = true, priority = normal, poll = 100),
        ).filter { !it.affinity || CpuTopology.fastCoresMask() != 0L }
        val rows = ArrayList<ProbeRow>()
        try {
            for (v in variants) {
                b.setWorkerPriority(v.priority)
                // a pool always uses all of its threads, so "2t" and "1t" are pools of that size
                b.configureThreads(v.copy(singleThreads = 0), if (v.pool && v.singleThreads > 0) v.singleThreads else threads)
                val ms = b.probeDecode(20)
                if (ms.isEmpty()) continue
                val sorted = ms.sorted()
                rows += ProbeRow(threadLabel(v), sorted[sorted.size / 2], sorted.last())
            }
        } finally {
            b.setWorkerPriority(current.priority)
            b.configureThreads(current, threads)
        }
        return rows
    }
}
