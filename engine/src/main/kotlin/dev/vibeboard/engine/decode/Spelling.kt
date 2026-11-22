// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Mistakes of spelling rather than of the thumbs: the typist taps the keys they mean to tap, accurately, but the word they have in mind is spelled
 * differently ("recieve", "adress", "tommorow", "wierd"). Per-opportunity probabilities that do not depend on how far a key is from the right one.
 * Every probability is rate-share-over-opportunities: [rate] = probability that a word has a spelling mistake, the shares (per operation, summing to 1)
 * from a list of real misspellings, the opportunities = how often the operation can happen in an average word.
 */
class SpellingModel(
    /** a vowel typed for another vowel (the intended letter is replaced by one of the other four vowels) */
    val pVowelSub: Double,
    /** any other letter replaced by an arbitrary other letter */
    val pOtherSub: Double,
    val pOmit: Double, val pOmitDouble: Double,
    val pInsert: Double, val pInsertDouble: Double,
    val pSwap: Double,
    /** factor on the swap probability for the pair i/e ("recieve", "wierd", "freind"): see [DEFAULT_IE_EI] */
    val ieEiFactor: Double = 1.0,
) {
    companion object {
        /** the operations of [SpellingModel.fromShares], in the order of the shares */
        val OPS = listOf("sub_vowel", "sub_other", "omit_double", "omit_other", "insert_double", "insert_other", "swap")

        /**
         * Shares of the operations among real misspellings of the Wikipedia list "common misspellings" (4,310 entries, part A of a split in halves by
         * position; operations of misspellings that are at most two edits from the right word): see docs/engine-decoder.md section 10.
         */
        val DEFAULT_SHARES = doubleArrayOf(0.161, 0.118, 0.106, 0.269, 0.068, 0.142, 0.136)

        /** opportunities per word of ordinary English (4.3 letters): vowels, consonants, doubled letters, other letters, letters that can be doubled, places for an extra letter, adjacent pairs */
        private val OPPORTUNITIES = doubleArrayOf(1.7, 2.6, 0.3, 4.0, 4.3, 5.3, 3.3)

        /**
         * Swaps of i and e are far likelier than other swaps: in the Wikipedia list they are 13.6 % of the swaps (part A; 13.8 % in part B) but only 0.94 % (0.80 %) of
         * the adjacent letter pairs of the right words, so per opportunity a swap of i and e is 14.5 (17.2 in part B) times likelier than the average swap; part A's value is used.
         */
        const val DEFAULT_IE_EI = 14.5

        fun fromShares(rate: Double, shares: DoubleArray = DEFAULT_SHARES, ieEi: Double = DEFAULT_IE_EI): SpellingModel {
            fun p(i: Int) = rate * shares[i] / OPPORTUNITIES[i]
            return SpellingModel(p(0), p(1), p(3), p(2), p(5), p(4), p(6), ieEi)
        }

        fun default(rate: Double = 0.03, ieEi: Double = DEFAULT_IE_EI) = fromShares(rate, DEFAULT_SHARES, ieEi)
    }
}
