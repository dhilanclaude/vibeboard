// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.exp
import kotlin.math.ln

/**
 * The words of the keyboard's own dictionaries that learn from the user (history, personal, contacts) and the way their stored frequency
 * becomes a probability. Nothing is stored here: the caller reads the dictionaries the keyboard already keeps and hands the words over.
 */
object UserWords {
    /** Dictionary frequency (0..255, logarithmic) to count: count = 1e9 * exp(SLOPE * (f - 255)); the same scale as the main lexicon's. */
    const val SLOPE = 0.055
    /** a word of a user dictionary is at least this frequent: it is there because the user typed and kept it, or put it there */
    const val MIN_F = 100
    /** ... and at most this frequent: a word the user typed and kept is not as common as the commonest words of the language (the personal dictionary stores 250 for what the user adds, which would put dozens of names above every ordinary word) */
    const val MAX_F = 140
    /** the trie of user words holds at most this many words (the most frequent ones) */
    const val MAX_WORDS = 5000

    fun countOf(f: Int): Long = maxOf(1L, (1e9 * exp(SLOPE * (f.coerceIn(0, 255) - 255))).toLong())

    /** ln of the unigram probability of a word with stored frequency [f], on the scale of the main lexicon [main] (same total and reserved mass). */
    fun lpOf(main: Lexicon, f: Int): Double = ln((1 - main.unkMass) * countOf(f.coerceIn(MIN_F, MAX_F)) / main.total)

    /**
     * The small lexicon of user words: [entries] are (lower case word in the decoder's alphabet, stored frequency) pairs; words already in [main] are
     * left out (they keep their lexicon probability), the others get the probability of their stored frequency (between [MIN_F] and [MAX_F]) on the scale of
     * [main]. Null if nothing is left.
     */
    fun build(main: Lexicon, entries: Iterable<Pair<String, Int>>): Lexicon? {
        val best = HashMap<String, Int>()
        for ((w, f) in entries) if (w.isNotEmpty() && main.indexOf(w) < 0) { val ff = f.coerceIn(MIN_F, MAX_F); if (ff > (best[w] ?: -1)) best[w] = ff }
        if (best.isEmpty()) return null
        val top = best.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(MAX_WORDS)
        return Lexicon(Array(top.size) { top[it].key }, LongArray(top.size) { countOf(top[it].value) }, main.unkMass, main.total)
    }
}
