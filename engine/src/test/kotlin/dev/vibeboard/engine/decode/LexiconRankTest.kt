// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals

/** The absolute frequency rank of a lexicon word (the fix record's unigram band): 0 the most frequent, ties share a rank, -1 not a word. Synthetic words. */
class LexiconRankTest {
    private val lx = Lexicon(arrayOf("alpha", "beta", "gamma", "delta", "it's"), longArrayOf(500, 900, 100, 100, 5))

    @Test fun rankIsTheNumberOfMoreFrequentWords() {
        assertEquals(0, lx.rankOf("beta"))
        assertEquals(1, lx.rankOf("alpha"))
        assertEquals(2, lx.rankOf("gamma"), "equal counts share a rank")
        assertEquals(2, lx.rankOf("delta"))
        assertEquals(4, lx.rankOf("it's"))
    }

    @Test fun aStringThatIsNoWordHasNoRank() {
        assertEquals(-1, lx.rankOf("zeta")); assertEquals(-1, lx.rankOf("alph")); assertEquals(-1, lx.rankOf("")); assertEquals(-1, lx.rankOf("Alpha"))
    }
}
