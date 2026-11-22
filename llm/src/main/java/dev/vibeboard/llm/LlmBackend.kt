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
)

/**
 * log P of one word given the context. [logProb] is the whole word: all its tokens, then the word ends.
 * -Infinity when the word cannot be scored (empty, not valid text, too many tokens).
 */
data class WordScore(val word: String, val firstLogProb: Float, val logProb: Float, val tokenCount: Int) {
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
    /** llama_decode calls (one per trie depth and group) */
    val decodes: Int = 0,
    val words: List<WordScore> = emptyList(),
)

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
    fun setContext(text: String): ContextInfo
    fun scoreWords(words: List<String>): ScoreInfo
    fun nextWords(k: Int, prefix: String): List<WordScore>
    /** Largest log-prob difference (tokens with p > 1e-3) between evaluating [text] in one decode and in chunks; null on failure. Clears the cache. */
    fun consistency(text: String): Double?
}

class NativeBackend : LlmBackend {
    override fun init(libDir: String): String =
        if (NativeLlm.ensureLibrary()) NativeLlm.init(libDir) else ""

    override fun load(path: String, contextTokens: Int, threads: Int): String =
        if (NativeLlm.ensureLibrary()) NativeLlm.load(path, contextTokens, threads) else "native library not available"

    override fun unload() { if (NativeLlm.ensureLibrary()) NativeLlm.unload() }
    override fun setThreads(threads: Int) { if (NativeLlm.ensureLibrary()) NativeLlm.setThreads(threads) }
    override fun cancel() { if (NativeLlm.ensureLibrary()) NativeLlm.cancel() }
    override fun clearCancel() { if (NativeLlm.ensureLibrary()) NativeLlm.clearCancel() }

    override fun setContext(text: String): ContextInfo {
        val a = NativeLlm.setContext(text)
        if (a.size < 8) return ContextInfo(LlmStatus.ERROR)
        return ContextInfo(a[0].toInt(), a[1], a[2], a[3].toInt(), a[4].toInt(), a[5].toInt(), a[6] != 0.0, a[7] != 0.0,
            a.getOrElse(8) { 0.0 } != 0.0, a.getOrElse(9) { 0.0 } != 0.0)
    }

    override fun scoreWords(words: List<String>): ScoreInfo {
        val a = NativeLlm.scoreWords(words.toTypedArray())
        if (a.size < 10 || a.size != 10 + 3 * words.size) return ScoreInfo(a.firstOrNull()?.toInt() ?: LlmStatus.ERROR)
        val status = a[0].toInt()
        val scores = words.mapIndexed { i, w ->
            WordScore(w, a[10 + 3 * i].toFloat(), a[11 + 3 * i].toFloat(), a[12 + 3 * i].toInt())
        }
        return ScoreInfo(status, a[1], a[2], a[3], a[4], a[5], a[6].toInt(), a[7].toInt(), scores)
    }

    override fun consistency(text: String): Double? {
        val a = NativeLlm.consistency(text)
        return if (a.size == 2 && a[0].toInt() == LlmStatus.OK) a[1] else null
    }

    override fun nextWords(k: Int, prefix: String): List<WordScore> {
        val words = NativeLlm.nextWords(k, prefix)
        val a = NativeLlm.nextWordScores()
        if (a.size != 3 * words.size) return emptyList()
        return words.mapIndexed { i, w -> WordScore(w, a[3 * i].toFloat(), a[3 * i + 1].toFloat(), a[3 * i + 2].toInt()) }
    }
}
