// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/** Score of one word. [wholeWordLogProb] is log P(all tokens, then the word ends | context). */
data class CandidateScore(
    val word: String,
    val firstTokenLogProb: Float,
    val wholeWordLogProb: Float,
    val tokenCount: Int,
    /** the word-end odds ([WordScore.endComma] and the others); -1 where not known */
    val endComma: Float = -1f,
    val endPeriod: Float = -1f,
    val endSpace: Float = -1f,
    val endEmoji: Float = -1f,
)

/**
 * Result of scoring the suggestions of one keystroke. [candidates] has the order of the list that was passed in;
 * [typedWord] is the score of the word as typed (null if it was empty). The numbers are log-probabilities in nats;
 * a word that could not be scored has -Infinity.
 */
data class LlmResult(
    val eventId: Long,
    val typedWord: CandidateScore?,
    val candidates: List<CandidateScore>,
    /** time to make the model state match the text before the cursor */
    val contextMs: Double,
    /** time to score the words (trie decoding) */
    val scoreMs: Double,
    /** tokens that were run through the model for the context (the rest was reused) */
    val tokensEvaluated: Int,
    /** tokens in the context the model saw */
    val contextTokens: Int,
    /** distinct token-trie nodes decoded for scoring */
    val trieNodes: Int,
    /** nothing of the cached context could be reused: all of it was evaluated again (after a reload, a new field, a window move) */
    val contextFull: Boolean = false,
    /** the text window outgrew its limit and its start moved forward */
    val windowJump: Boolean = false,
    /** the previous window start was not found in the text: another field or an edit far back */
    val windowReset: Boolean = false,
    /** tokens of the priming prefix inside [contextTokens]; words (word-start tokens) in the text window that was evaluated; a saved state had to be copied back */
    val prefixTokens: Int = 0,
    val contextWords: Int = 0,
    val restored: Boolean = false,
    /** words answered from the native word memo, llama_decode calls and tokens decoded for the scoring */
    val memoHits: Int = 0,
    val decodes: Int = 0,
    val rows: Int = 0,
    val flatGroups: Int = 0,
    /** the decode cost model of the device so far (ms = costFixedMs + costRowMs x rows), 0 if unknown */
    val costFixedMs: Double = 0.0,
    val costRowMs: Double = 0.0,
)

fun interface LlmResultListener {
    /** Called on the engine's worker thread. */
    fun onLlmResult(result: LlmResult)

    /**
     * A request that produced no result: [kind] is "superseded" (a newer request replaced it, or the model was
     * unloaded while it ran), "nomodel" or "failed". Called on the engine's worker thread, once per request.
     */
    fun onLlmFailure(eventId: Long, kind: String) {}
}

/**
 * Shadow mode: scores the keyboard's suggestions asynchronously and reports the numbers to a listener; nothing the
 * user sees depends on it. A newer call replaces an older one that has not finished ([LlmResultListener.onLlmFailure]
 * reports "superseded" for it); callers that need every request answered queue them (see dev.vibeboard.glue).
 * Connected to the keyboard by dev.vibeboard.glue.LlmGlue.
 */
class ShadowScorer(
    private val engine: LlmEngine,
    private val listener: LlmResultListener,
    private val enabled: () -> Boolean = { true },
) {
    /**
     * @param textBeforeCursor everything before the cursor, including the word being typed
     * @param typedWord the word being typed (may be empty)
     * @param candidates the suggestions to score
     */
    fun onSuggestions(textBeforeCursor: String, typedWord: String, candidates: List<String>, eventId: Long, purpose: Int = Purpose.SHADOW) {
        if (!enabled() || candidates.isEmpty() && typedWord.isEmpty()) return
        // The typed word is not part of the context: candidates are scored as whole words after the same text.
        val context = (if (typedWord.isNotEmpty() && textBeforeCursor.endsWith(typedWord)) textBeforeCursor.dropLast(typedWord.length)
        else textBeforeCursor).takeLast(MAX_CONTEXT_CHARS)
        val words = ArrayList<String>(candidates.size + 1)
        words.addAll(candidates)
        if (typedWord.isNotEmpty()) words.add(typedWord)
        engine.score(ScoreRequest(context, words, eventId), purpose) { outcome ->
            if (outcome is LlmOutcome.Done) {
                val r = outcome.value
                val scores = r.score.words.map { CandidateScore(it.word, it.firstLogProb, it.logProb, it.tokenCount, it.endComma, it.endPeriod, it.endSpace, it.endEmoji) }
                listener.onLlmResult(
                    LlmResult(
                        eventId = r.eventId,
                        typedWord = if (typedWord.isNotEmpty()) scores.last() else null,
                        candidates = scores.take(candidates.size),
                        contextMs = r.context.ms,
                        scoreMs = r.score.ms,
                        tokensEvaluated = r.context.tokensEvaluated,
                        contextTokens = r.context.tokens,
                        trieNodes = r.score.nodes,
                        contextFull = r.context.fresh,
                        windowJump = r.context.windowJump,
                        windowReset = r.context.windowReset,
                        prefixTokens = r.context.prefixTokens,
                        contextWords = r.context.words,
                        restored = r.context.restored,
                        memoHits = r.score.memoHits,
                        decodes = r.score.decodes,
                        rows = r.score.rows,
                        flatGroups = r.score.flatGroups,
                        costFixedMs = r.score.costFixedMs,
                        costRowMs = r.score.costRowMs,
                    )
                )
            } else {
                listener.onLlmFailure(
                    eventId,
                    when (outcome) {
                        is LlmOutcome.Superseded -> "superseded"
                        is LlmOutcome.NoModel -> "nomodel"
                        else -> "failed"
                    }
                )
            }
        }
    }

    companion object {
        /** more than the model's window; the native side keeps the tail that fits */
        const val MAX_CONTEXT_CHARS = 1500
    }
}
