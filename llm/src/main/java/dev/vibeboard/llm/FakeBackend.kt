// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic stand-in for the native runtime, for JVM tests of [LlmEngine], [ShadowScorer] and anything that
 * consumes their results. Scores depend only on (end of context, word), calls take [stepDelayMs] per step and
 * honor [cancel], and every misuse the real engine must prevent (native calls without a loaded model) is counted.
 */
class FakeBackend(
    @Volatile var initFeatures: String = "fake",
    @Volatile var loadError: String = "",
    @Volatile var throwOnLoad: Boolean = false,
    @Volatile var failScoring: Boolean = false,
    @Volatile var stepDelayMs: Long = 0,
    /** tests: the load takes this long and, like the real priming evaluation, fails if a cancel arrives meanwhile */
    @Volatile var loadDelayMs: Long = 0,
) : LlmBackend {
    /** tests: while set, every step waits until this latch opens */
    @Volatile var stepHold: java.util.concurrent.CountDownLatch? = null
    val calls = CopyOnWriteArrayList<String>()
    val callsWithoutModel = AtomicInteger()
    val loadCount = AtomicInteger()
    val unloadCount = AtomicInteger()
    val cancelCount = AtomicInteger()
    @Volatile var loaded = false
        private set
    @Volatile var threads = 0
        private set
    @Volatile private var cancelled = false
    @Volatile private var context = ""
    /** every text given to [setContext], for tests that check what the model was shown */
    val contexts = CopyOnWriteArrayList<String>()
    /** every candidate list given to [scoreWords] */
    val scored = CopyOnWriteArrayList<List<String>>()

    override fun init(libDir: String): String { calls += "init"; return initFeatures }

    /** every path given to [load], and every text given to [setPriming] (tests: which model was loaded, with what priming) */
    val loadedPaths = CopyOnWriteArrayList<String>()
    val primings = CopyOnWriteArrayList<String>()
    @Volatile var primingError = ""
    override fun setPriming(text: String): String { calls += "setPriming"; primings += text; return primingError }

    override fun load(path: String, contextTokens: Int, threads: Int): String {
        loadedPaths += path
        calls += "load"
        if (throwOnLoad) throw UnsatisfiedLinkError("fake")
        if (loadError.isNotEmpty()) return loadError
        if (loadDelayMs > 0) { var left = loadDelayMs; while (left > 0) { if (cancelled) return "priming evaluation failed: "; Thread.sleep(minOf(left, 2L)); left -= 2 } }
        loadCount.incrementAndGet()
        this.threads = threads
        loaded = true
        return ""
    }

    override fun unload() { calls += "unload"; if (loaded) unloadCount.incrementAndGet(); loaded = false }
    override fun setThreads(threads: Int) { calls += "setThreads"; this.threads = threads }
    override fun cancel() { cancelCount.incrementAndGet(); cancelled = true }
    override fun clearCancel() { cancelled = false }

    /** sleeps [stepDelayMs] in small slices; false if canceled meanwhile */
    private fun step(): Boolean {
        // tests: a call held until the test opens the latch (deterministic "the engine is busy"); a cancel still ends it
        stepHold?.let { h -> while (!h.await(2, java.util.concurrent.TimeUnit.MILLISECONDS)) { if (cancelled) return false } }
        var left = stepDelayMs
        while (left > 0) {
            if (cancelled) return false
            Thread.sleep(minOf(left, 2L)); left -= 2
        }
        return !cancelled
    }

    override fun setContext(text: String): ContextInfo {
        calls += "setContext"; contexts += text
        if (!loaded) { callsWithoutModel.incrementAndGet(); return ContextInfo(LlmStatus.ERROR) }
        if (!step()) return ContextInfo(LlmStatus.CANCELLED)
        val reused = text.commonPrefixWith(context).length / 4
        context = text
        return ContextInfo(LlmStatus.OK, ms = 1.0, tokens = text.length / 4 + 6, tokensEvaluated = text.length / 4 - reused,
            tokensReused = reused + 6, fresh = reused == 0, windowJump = text.length > 600 && reused == 0,
            prefixTokens = 6, words = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() })
    }

    override fun scoreWords(words: List<String>): ScoreInfo {
        calls += "scoreWords"; scored += words
        if (!loaded) { callsWithoutModel.incrementAndGet(); return ScoreInfo(LlmStatus.ERROR) }
        if (failScoring) return ScoreInfo(LlmStatus.ERROR)
        if (!step()) return ScoreInfo(LlmStatus.CANCELLED)
        return ScoreInfo(LlmStatus.OK, ms = 1.0, nodes = words.size, decodes = 1, words = words.map { score(it) })
    }

    @Volatile var strategy = -1
        private set
    @Volatile var workerPriority = -1
        private set
    @Volatile var threadSetup: ThreadSetup? = null
        private set
    override fun setWorkerPriority(priority: Int) { calls += "setWorkerPriority"; workerPriority = priority }
    @Volatile var workerNice = ThreadSetup.NO_NICE
        private set
    override fun setWorkerNice(nice: Int) { calls += "setWorkerNice"; workerNice = nice }
    override fun configureThreads(setup: ThreadSetup, threads: Int): String { calls += "configureThreads"; threadSetup = setup; return "" }
    override fun probeDecode(reps: Int): DoubleArray = if (loaded) DoubleArray(reps) { 1.0 + it * 0.01 + (if (threadSetup?.pool == false) 5 else 0) } else DoubleArray(0)
    override fun setStrategy(strategy: Int) { calls += "setStrategy"; this.strategy = strategy }
    override fun stateOps(): Pair<Double, Double>? = if (loaded) 0.1 to 0.2 else null

    /** tests: the next tokens the fake model proposes (id, log-prob); default none */
    @Volatile var topTokenList: List<TokenScore> = emptyList()
    @Volatile var firstTokenOf: ((String) -> Int)? = null
    @Volatile var pieceOf: ((Int) -> String)? = null
    /** tests: the chance of an emoji after the context, and after a word (null: not known) */
    @Volatile var emojiNext: Double = -1.0
    @Volatile var emojiAfter: ((String) -> Float)? = null
    override fun emojiStart(): Double { calls += "emojiStart"; return emojiNext }
    override fun topTokens(k: Int, wordStartsOnly: Boolean): List<TokenScore> {
        calls += "topTokens"
        if (!loaded) { callsWithoutModel.incrementAndGet(); return emptyList() }
        return topTokenList.take(k)
    }
    override fun tokenPieces(ids: IntArray): List<String> {
        calls += "tokenPieces"
        if (!loaded) { callsWithoutModel.incrementAndGet(); return List(ids.size) { "" } }
        return List(ids.size) { pieceOf?.invoke(ids[it]) ?: "" }
    }
    override fun firstTokens(words: List<String>, lead: String): IntArray {
        calls += "firstTokens"
        if (!loaded) { callsWithoutModel.incrementAndGet(); return IntArray(words.size) { -1 } }
        return IntArray(words.size) { firstTokenOf?.invoke(words[it]) ?: -1 }
    }

    override fun consistency(text: String, chunk: Int): Double? { calls += "consistency"; return if (loaded) 0.0 else null }

    override fun nextWords(k: Int, prefix: String): List<WordScore> {
        calls += "nextWords"
        if (!loaded) { callsWithoutModel.incrementAndGet(); return emptyList() }
        return listOf("the", "and", "you", "that", "this").filter { it.startsWith(prefix, true) }.take(k).map { score(it) }
    }

    /** tests: the whole-word log probability a word gets in the current context (text before the word, the word), null = the hash score below */
    @Volatile var scoreOf: ((String, String) -> Float?)? = null

    /** the score a word gets in the current context */
    fun score(word: String): WordScore {
        if (word.isEmpty()) return WordScore(word, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, 0)
        scoreOf?.invoke(context, word)?.let { return WordScore(word, it, it, 1, endEmoji = emojiAfter?.invoke(word) ?: -1f) }
        val h = (context.takeLast(24) + "|" + word).hashCode() and 0x7fffffff
        val first = -1f - (h % 700) / 100f
        val tokens = (word.length + 3) / 4
        return WordScore(word, first, first - 0.5f * (tokens - 1) - 0.3f, tokens, endEmoji = emojiAfter?.invoke(word) ?: -1f)
    }
}
