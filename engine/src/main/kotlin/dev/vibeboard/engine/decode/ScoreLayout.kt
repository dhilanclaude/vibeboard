// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Layout of the number array that the on-device model's native `scoreWords` returns (llm/src/main/cpp/vb_llm_jni.cpp):
 * [HEADER] numbers, then [PER_WORD] numbers for every scored word. The one definition of it for every reader on the engine side
 * (the evaluation tools in :engine-eval); :llm's own reader (NativeBackend.scoreWords) is held to the same number by a test in :llm.
 * When the native header grows, change HEADER here, nowhere else; ScoreLayoutTest and the :llm layout test fail until it is done.
 *
 * Header: status, ms, msTokenize, msCopy, msDecode, msPost, nodes, decodes, unique, groups, memoHits, rows, flatGroups, costFixedMs, costRowMs.
 * Per word: first token's log-probability, whole-word log-probability (-inf when the word cannot be scored), token count, then the model's word-end odds after the word: the probability that
 * the next token begins with a comma, with a period, with a space (-1: not known; docs section "Comma and period odds from the language model").
 */
object ScoreLayout {
    const val HEADER = 15
    const val PER_WORD = 7

    const val STATUS = 0
    const val MEMO_HITS = 10
    const val STATUS_OK = 0.0

    fun size(words: Int) = HEADER + PER_WORD * words

    /** True when [raw] is a successful answer for exactly [words] words: right length for this layout and status OK. */
    fun valid(raw: DoubleArray, words: Int) = raw.size == size(words) && raw[STATUS] == STATUS_OK

    fun firstLogProb(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i]
    fun logProb(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i + 1]
    fun tokens(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i + 2].toInt()
    fun endComma(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i + 3]
    fun endPeriod(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i + 4]
    fun endSpace(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i + 5]
    fun endEmoji(raw: DoubleArray, i: Int) = raw[HEADER + PER_WORD * i + 6]

    /** Whole-word log-probabilities of a valid answer, [unscorable] where the model could not score a word; null when [raw] is not valid. */
    fun logProbs(raw: DoubleArray, words: Int, unscorable: Double): DoubleArray? =
        if (!valid(raw, words)) null else DoubleArray(words) { val v = logProb(raw, it); if (v.isFinite()) v else unscorable }

    /** An answer in this layout (for tests and fakes): header zeros except the status, then the triples. */
    fun build(status: Double, perWord: List<Triple<Double, Double, Int>>): DoubleArray {
        val a = DoubleArray(size(perWord.size))
        a[STATUS] = status
        for ((i, t) in perWord.withIndex()) { a[HEADER + PER_WORD * i] = t.first; a[HEADER + PER_WORD * i + 1] = t.second; a[HEADER + PER_WORD * i + 2] = t.third.toDouble(); for (k in 3 until PER_WORD) a[HEADER + PER_WORD * i + k] = -1.0 }
        return a
    }
}
