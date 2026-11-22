// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.util.Locale

class ThreadTiming(val threads: Int, val msPerToken: Double, val scoreMs: Double)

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
    /** largest log-prob difference when the same text is evaluated in one decode and in chunks */
    val consistencyDiff: Double?,
    val error: String? = null,
) {
    fun format(): String {
        if (error != null) return "Benchmark failed: $error"
        val sb = StringBuilder()
        fun f(x: Double) = String.format(Locale.US, "%.1f", x)
        sb.appendLine("CPU: ${features.ifEmpty { "unknown" }.take(160)}")
        sb.appendLine("Load: ${loadMs?.let { f(it) + " ms" } ?: "failed"}")
        sb.appendLine("Context evaluation ($evalTokens tokens, $threads threads): ${f(msPerToken)} ms/token")
        sb.appendLine("Scoring $candidates candidates: ${f(scoreMs)} ms ($scoreNodes tokens decoded in $scoreDecodes steps)")
        if (perThreads.isNotEmpty()) {
            sb.appendLine("Threads:")
            perThreads.forEach { sb.appendLine("  ${it.threads}: ${f(it.msPerToken)} ms/token, scoring ${f(it.scoreMs)} ms") }
        }
        sb.append("Same text in one decode vs chunks: max log-prob difference ")
        sb.append(consistencyDiff?.let { String.format(Locale.US, "%.3f", it) } ?: "n/a")
        return sb.toString()
    }
}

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
            engine.exclusive({ b -> measure(b, engine.features, loadMs, engine.threads()) }) { r ->
                done(r ?: fail("measurement failed"))
            }
        }
    }

    private fun fail(msg: String) = BenchmarkResult("", null, 0, 0.0, 0, 0.0, 0, 0, 0, emptyList(), null, msg.ifEmpty { "model unavailable" })

    internal fun measure(b: LlmBackend, features: String, loadMs: Double, threads: Int): BenchmarkResult {
        fun evalOnce(variant: Int): ContextInfo {
            // a different text every time so that nothing is reused except the priming prefix
            val c = b.setContext("(${variant}) " + SAMPLES[variant % SAMPLES.size])
            return if (c.status == LlmStatus.OK) c else throw IllegalStateException("context evaluation failed")
        }
        fun scoreOnce(): ScoreInfo {
            val s = b.scoreWords(CANDIDATES)
            return if (s.status == LlmStatus.OK) s else throw IllegalStateException("scoring failed")
        }
        fun medianScore(): ScoreInfo {
            scoreOnce()   // warm-up
            val runs = (1..3).map { scoreOnce() }.sortedBy { it.ms }
            return runs[1]
        }
        var variant = 0
        evalOnce(variant++)   // warm-up (page faults of the weights)
        val c = evalOnce(variant++)
        val perToken = c.ms / maxOf(1, c.tokensEvaluated)
        val s = medianScore()
        val sweep = ArrayList<ThreadTiming>()
        val cores = Runtime.getRuntime().availableProcessors()
        for (n in listOf(2, 3, 4, 5, 6).filter { it <= cores }) {
            b.setThreads(n)
            val ci = evalOnce(variant++)
            sweep += ThreadTiming(n, ci.ms / maxOf(1, ci.tokensEvaluated), medianScore().ms)
        }
        b.setThreads(threads)
        val diff = b.consistency(SAMPLES[0])
        return BenchmarkResult(features, loadMs, c.tokensEvaluated, perToken, CANDIDATES.size, s.ms, s.nodes, s.decodes, threads, sweep, diff)
    }
}
