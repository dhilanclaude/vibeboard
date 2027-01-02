// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/** Status codes shared with the native layer. */
object LlmStatus {
    const val OK = 0
    const val CANCELLED = 1
    const val ERROR = 2
}

/** Cost of making the model state match the text before the cursor. */
class ContextInfo(
    val status: Int,
    val ms: Double = 0.0,
    val msTokenize: Double = 0.0,
    /** tokens in the evaluated context (priming prefix included) */
    val tokens: Int = 0,
    /** tokens that had to be run through the model */
    val tokensEvaluated: Int = 0,
    /** tokens whose state was reused (live state or snapshot) */
    val tokensReused: Int = 0,
    val restored: Boolean = false,
    val fresh: Boolean = false,
    /** the text window outgrew its limit and its start moved forward */
    val windowJump: Boolean = false,
    /** the previous window start was not found in the text (another field, an edit far back): started anew */
    val windowReset: Boolean = false,
    /** tokens of the priming prefix inside [tokens] (the model's real context is [tokens] minus this) */
    val prefixTokens: Int = 0,
    /** words (word-start tokens) of the text window that was evaluated */
    val words: Int = 0,
)

/** One next token of the model: its id and log-probability. */
data class TokenScore(val id: Int, val logProb: Float)

/**
 * log P of one word given the context. [logProb] is the whole word: all its tokens, then the word ends.
 * -Infinity when the word cannot be scored (empty, not valid text, too many tokens).
 */
data class WordScore(val word: String, val firstLogProb: Float, val logProb: Float, val tokenCount: Int,
                     /** the model's probability that the next token begins with a comma / a period / a space after this word (the row that gives the word its end probability); -1 where not known */
                     val endComma: Float = -1f, val endPeriod: Float = -1f, val endSpace: Float = -1f,
                     /** the same for a space and an emoji (part of [endSpace]) */
                     val endEmoji: Float = -1f) {
    val scorable get() = logProb.isFinite()
}

class ScoreInfo(
    val status: Int,
    val ms: Double = 0.0,
    val msTokenize: Double = 0.0,
    val msCopy: Double = 0.0,
    val msDecode: Double = 0.0,
    val msPost: Double = 0.0,
    /** distinct token-trie nodes that were decoded */
    val nodes: Int = 0,
    /** llama_decode calls (one per trie depth and group; flat: one per group) */
    val decodes: Int = 0,
    val words: List<WordScore> = emptyList(),
    /** distinct words answered from the native word memo (scored before after exactly the same context tokens: no decode) */
    val memoHits: Int = 0,
    /** tokens put through the model for the scoring (flat: padding included); groups decoded flat */
    val rows: Int = 0,
    val flatGroups: Int = 0,
    /** the device's decode cost as the native layer has measured it so far: ms = costFixedMs + costRowMs x rows (see vb::Strategy::Cost) */
    val costFixedMs: Double = 0.0,
    val costRowMs: Double = 0.0,
)

/**
 * How candidate scoring decodes the token trie (see vb::Strategy): all depths batched (one decode per depth), one token per decode in one sequence,
 * or flat (every candidate path in its own sequence, padded to the longest: one decode for the whole set).
 */
object LlmStrategy {
    const val AUTO = 0
    const val BATCHED = 1
    const val SEQUENTIAL = 2
    const val FLAT = 3
    /** flat or batched per group, whichever the measured decode cost of this device predicts to be faster */
    const val COST = 4
    const val COUNT = 5
    /** what the keyboard uses unless the preference says otherwise */
    const val DEFAULT = COST
    fun name(s: Int) = when (s) { SEQUENTIAL -> "sequential"; BATCHED -> "batched"; FLAT -> "flat"; COST -> "cost"; else -> "auto" }
}

/** What [LlmEngine] needs from a model runtime. [NativeBackend] is the real one, [FakeBackend] is for tests. */
interface LlmBackend {
    /** Once per process: loads the CPU backend from [libDir]; returns a feature string, "" if unusable. */
    fun init(libDir: String): String
    /** "" on success, else a short error (no user text). */
    fun load(path: String, contextTokens: Int, threads: Int): String
    fun unload()
    fun setThreads(threads: Int)
    /** Thread-safe: aborts the running call as soon as possible. */
    fun cancel()
    fun clearCancel()
    /** Called once on the engine's worker thread before anything else: the thread belongs to this backend's native model (two models can be loaded at once). */
    fun bindThread() {}
    fun setContext(text: String): ContextInfo
    fun scoreWords(words: List<String>): ScoreInfo
    fun nextWords(k: Int, prefix: String): List<WordScore>
    /** The [k] best next tokens after the context set by [setContext], best first; [wordStartsOnly]: only tokens that begin a word. Empty on failure. */
    fun topTokens(k: Int, wordStartsOnly: Boolean): List<TokenScore> = emptyList()
    /** The probability that the next token after the context set by [setContext] begins with a space and an emoji; -1 where not known. */
    fun emojiStart(): Double = -1.0
    /** The text of each token id as the vocabulary spells it ("" where unknown); context independent. */
    fun tokenPieces(ids: IntArray): List<String> = List(ids.size) { "" }
    /** First token of [lead] + word for each word (context independent), -1 where the word cannot be tokenized. */
    fun firstTokens(words: List<String>, lead: String): IntArray = IntArray(words.size) { -1 }
    /** Largest log-prob difference (tokens with p > 1e-3) between evaluating [text] in one decode and in chunks; null on failure. Clears the cache. */
    fun consistency(text: String): Double? = consistency(text, 13)
    /** Same with chunks of [chunk] tokens (1: one token per decode, as the sequential scoring does). */
    fun consistency(text: String, chunk: Int): Double?
    /** Priority of the calling (worker) thread, as [ThreadSetup.priority]; the threads it creates inherit it. */
    fun setWorkerPriority(priority: Int) {}
    /** Sets the calling (worker) thread to the nice value [nice] after [setWorkerPriority] (the app's thread-priority step, see [LlmEngine.niceOverride]); the threads it creates inherit it. */
    fun setWorkerNice(nice: Int) {}
    /** Pool, thread counts, spin level and cpu confinement for the loaded model ([threads] for batches); "" or what was refused. */
    fun configureThreads(setup: ThreadSetup, threads: Int): String = ""
    /** Milliseconds of [reps] back-to-back decodes of one token; empty on failure. */
    fun probeDecode(reps: Int): DoubleArray = DoubleArray(0)
    /** One of [LlmStrategy]; applies to the following scoreWords calls. */
    fun setStrategy(strategy: Int) {}
    /** Average milliseconds to copy the context state to a spare sequence and to restore it; null on failure. */
    fun stateOps(): Pair<Double, Double>? = null
    /** Replaces the text the model reads before the user's text (clears everything cached); "" on success, else a short error. */
    fun setPriming(text: String): String = ""
    /** The native word memo: contexts kept (0 = off); any call drops what it holds. */
    fun setMemo(contexts: Int) {}
}

/** [slot]: which of the two native models this backend drives (0 live, 1 comparison); the engine's worker thread binds itself to it ([bindThread]) */
class NativeBackend(private val slot: Int = 0) : LlmBackend {
    override fun bindThread() { if (NativeLlm.ensureLibrary()) NativeLlm.select(slot) }
    override fun init(libDir: String): String =
        if (NativeLlm.ensureLibrary()) NativeLlm.init(libDir) else ""

    override fun load(path: String, contextTokens: Int, threads: Int): String =
        if (NativeLlm.ensureLibrary()) NativeLlm.load(path, contextTokens, threads) else "native library not available"

    override fun unload() { if (NativeLlm.ensureLibrary()) NativeLlm.unload() }
    override fun setThreads(threads: Int) { if (NativeLlm.ensureLibrary()) NativeLlm.setThreads(threads) }
    override fun cancel() { if (NativeLlm.ensureLibrary()) NativeLlm.cancelSlot(slot) }
    override fun clearCancel() { if (NativeLlm.ensureLibrary()) NativeLlm.clearCancelSlot(slot) }

    override fun setContext(text: String): ContextInfo {
        val a = NativeLlm.setContext(text)
        if (a.size < 8) return ContextInfo(LlmStatus.ERROR)
        return ContextInfo(a[0].toInt(), a[1], a[2], a[3].toInt(), a[4].toInt(), a[5].toInt(), a[6] != 0.0, a[7] != 0.0,
            a.getOrElse(8) { 0.0 } != 0.0, a.getOrElse(9) { 0.0 } != 0.0, a.getOrElse(10) { 0.0 }.toInt(), a.getOrElse(11) { 0.0 }.toInt())
    }

    override fun emojiStart(): Double = if (NativeLlm.ensureLibrary()) NativeLlm.emojiStart() else -1.0

    override fun topTokens(k: Int, wordStartsOnly: Boolean): List<TokenScore> {
        val a = NativeLlm.topTokens(k, wordStartsOnly)
        if (a.isEmpty() || a[0].toInt() != LlmStatus.OK || a.size % 2 != 1) return emptyList()
        return List((a.size - 1) / 2) { TokenScore(a[1 + 2 * it].toInt(), a[2 + 2 * it].toFloat()) }
    }

    override fun tokenPieces(ids: IntArray): List<String> {
        val a = NativeLlm.tokenPieces(ids)
        return if (a.size == ids.size) a.toList() else List(ids.size) { "" }
    }

    override fun firstTokens(words: List<String>, lead: String): IntArray =
        if (NativeLlm.ensureLibrary()) NativeLlm.firstTokens(words.toTypedArray(), lead) else IntArray(words.size) { -1 }

    override fun scoreWords(words: List<String>): ScoreInfo {
        val a = NativeLlm.scoreWords(words.toTypedArray())
        val h = SCORE_HEADER
        if (a.size < h || a.size != h + SCORE_STRIDE * words.size) return ScoreInfo(a.firstOrNull()?.toInt() ?: LlmStatus.ERROR)
        val status = a[0].toInt()
        val scores = words.mapIndexed { i, w ->
            WordScore(w, a[h + SCORE_STRIDE * i].toFloat(), a[h + 1 + SCORE_STRIDE * i].toFloat(), a[h + 2 + SCORE_STRIDE * i].toInt(),
                a[h + 3 + SCORE_STRIDE * i].toFloat(), a[h + 4 + SCORE_STRIDE * i].toFloat(), a[h + 5 + SCORE_STRIDE * i].toFloat(), a[h + 6 + SCORE_STRIDE * i].toFloat())
        }
        return ScoreInfo(status, a[1], a[2], a[3], a[4], a[5], a[6].toInt(), a[7].toInt(), scores, memoHits = a[10].toInt(), rows = a[11].toInt(),
            flatGroups = a[12].toInt(), costFixedMs = a[13], costRowMs = a[14])
    }

    override fun setMemo(contexts: Int) { if (NativeLlm.ensureLibrary()) NativeLlm.setMemo(contexts) }

    override fun setPriming(text: String): String = if (NativeLlm.ensureLibrary()) NativeLlm.setPriming(text) else "native library not available"

    private companion object {
        /** numbers before the per-word triples in NativeLlm.scoreWords (see vb_llm_jni.cpp) */
        const val SCORE_HEADER = 15
        /** numbers per scored word: first-token log probability, whole-word log probability, tokens, then the word-end odds (comma, period, space, emoji) */
        const val SCORE_STRIDE = 7
    }

    override fun setStrategy(strategy: Int) { if (NativeLlm.ensureLibrary()) NativeLlm.setStrategy(strategy) }

    override fun setWorkerPriority(priority: Int) {
        try {
            when (priority) {
                ThreadSetup.PRIORITY_LOW -> Thread.currentThread().priority = Thread.MIN_PRIORITY   // as the worker thread was created
                else -> {
                    Thread.currentThread().priority = Thread.NORM_PRIORITY
                    // 0 is THREAD_PRIORITY_DEFAULT and -2 THREAD_PRIORITY_FOREGROUND; 0 in a JVM unit test
                    if (android.os.Build.VERSION.SDK_INT > 0)
                        android.os.Process.setThreadPriority(if (priority == ThreadSetup.PRIORITY_FOREGROUND) -2 else 0)
                }
            }
        } catch (_: Throwable) {
        }
    }

    override fun setWorkerNice(nice: Int) {
        try {
            if (android.os.Build.VERSION.SDK_INT <= 0) return
            val tid = android.os.Process.myTid()
            // only ever more favorable than now, and the system may refuse a value: then the next one up (-2) is tried once
            if (android.os.Process.getThreadPriority(tid) <= nice) return
            try { android.os.Process.setThreadPriority(nice) } catch (_: Throwable) {}
            if (nice < -2 && android.os.Process.getThreadPriority(tid) > nice && android.os.Process.getThreadPriority(tid) > -2) {
                try { android.os.Process.setThreadPriority(-2) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    override fun configureThreads(setup: ThreadSetup, threads: Int): String {
        if (!NativeLlm.ensureLibrary()) return "no library"
        val mask = if (setup.affinity) CpuTopology.fastCoresMask() else 0L
        val note = NativeLlm.configureThreads(setup.pool, threads, if (setup.singleThreads > 0) setup.singleThreads else threads, setup.poll, mask)
        return if (setup.affinity && mask == 0L) (note + "; no fast cores known").trim(';', ' ') else note
    }

    override fun probeDecode(reps: Int): DoubleArray = if (NativeLlm.ensureLibrary()) NativeLlm.probeDecode(reps) else DoubleArray(0)

    override fun stateOps(): Pair<Double, Double>? {
        val a = NativeLlm.stateOps()
        return if (a.size == 3 && a[0].toInt() == LlmStatus.OK) a[1] to a[2] else null
    }

    override fun consistency(text: String, chunk: Int): Double? {
        val a = NativeLlm.consistency(text, chunk)
        return if (a.size == 2 && a[0].toInt() == LlmStatus.OK) a[1] else null
    }

    override fun nextWords(k: Int, prefix: String): List<WordScore> {
        val words = NativeLlm.nextWords(k, prefix)
        val a = NativeLlm.nextWordScores()
        if (a.size != 3 * words.size) return emptyList()
        return words.mapIndexed { i, w -> WordScore(w, a[3 * i].toFloat(), a[3 * i + 1].toFloat(), a[3 * i + 2].toInt()) }
    }
}
