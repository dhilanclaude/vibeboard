// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * One word a word in progress may be heading for ([Decoder.completions]). [score]: touch log-likelihood of the taps so far given the word's first letters
 * ([touch]) plus [CompletionParams.lmWeight] times the log probability of the word in its context ([lm]); only the order of scores means anything.
 */
class Completion(val word: String, val score: Double, val touch: Double, val lm: Double, val fromUser: Boolean)

/**
 * Knobs of [Decoder.completions]. Generic round values (nothing fitted to anyone's typing; docs/engine-decoder.md, section "Completions").
 * [results]: how many words come back; [pool]: how many candidate words are scored exactly (taken best first from the trie); [maxPops]: the cap on trie
 * nodes taken from the queue; [dropNats]: prefix hypotheses weaker than the best by more than this are not searched below; [lmWeight]: the language model's
 * log probability counts this many times; [modelWeight]: share of the model's own view in the word's probability (0: the n-gram alone), see [Decoder.completions];
 * [minExtra]: a word must have at least this many more letters than there are taps.
 */
class CompletionParams(
    val results: Int = 4, val pool: Int = 40, val maxPops: Int = 800, val dropNats: Double = 14.0,
    val lmWeight: Double = 1.0, val modelWeight: Double = 0.75, val minExtra: Int = 1,
)

/**
 * Which word takes the one slot of the strip that completions share with correction alternatives (docs/engine-decoder.md, section "Completions: one slot by
 * expected benefit"). The candidates are the words [Decoder.completions] returns with no minimum of extra letters, so near words of the same length and longer
 * completions are in one list. The score of a candidate is a log probability of the taps and the word together, so the softmax over the list reads as the
 * probability that the word is the one the user means. A completion that is right saves the letters not yet typed; a word whose first letters differ from the typed
 * string is a correction, and missing it costs [CompletionRank.MISS_COST] keystrokes (the typed string must be deleted and typed again). The candidate with the
 * largest probability times benefit comes first. Pure arithmetic: no state, nothing of the user.
 */
object CompletionRank {
    /** a decoder alternative with at least this share keeps its slot against any completion (section "Completions: one slot by expected benefit") */
    const val ALT_GUARD = 0.01

    /** keystrokes the user loses when a correction that was in the strip is not there (backspacing and retyping about a long word's worth) */
    const val MISS_COST = 14.0

    private fun letters(w: String) = w.count { it != '\'' }

    /** [found] (any order) sorted by expected benefit, best first, for [taps] taps that print [literal] (lower case); a completion that would save fewer than [minSaved] letters is left out (it must be worth a glance) */
    fun byBenefit(found: List<Completion>, taps: Int, literal: String, missCost: Double = MISS_COST, minSaved: Int = 0): List<Completion> {
        if (found.isEmpty()) return found
        val top = found.maxOf { it.score }
        var z = 0.0
        for (c in found) z += Math.exp(c.score - top)
        fun benefit(c: Completion): Double {
            val p = Math.exp(c.score - top) / z
            val saved = maxOf(0, letters(c.word) - taps).toDouble()
            val fix = if (c.word.lowercase().startsWith(literal)) 0.0 else missCost
            return p * (saved + fix)
        }
        return found.filter { val s = letters(it.word) - taps; s <= 0 || s >= minSaved }.sortedByDescending { benefit(it) }
    }
}
