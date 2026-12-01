// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [KeyPrior.withoutModelMarks]: the prior's three word-end keys set back to the values they had before the model's odds went in (the shadow counters replay the decision without the rule from it). */
class BareMarksTest {
    private val flat = KeyPrior.flat(KeyPriorParams())

    @Test fun restoresTheThreeKeysAndClearsTheFlagAndTouchesNothingElse() {
        val bare = doubleArrayOf(flat.prob(','.code), flat.prob('.'.code), flat.prob(KeyPrior.SPACE))
        val with = PunctuationPrior.applyWordEnd(flat, doubleArrayOf(0.9, 0.01, 0.09))
        assertTrue(with.modelMarks)
        assertTrue(with.prob(','.code) > flat.prob(','.code), "the model's comma share moved the prior")
        val back = with.withoutModelMarks(bare[0], bare[1], bare[2])
        assertFalse(back.modelMarks)
        assertTrue(back.sameAs(flat), "the prior is the one before the odds")
        for (c in KeyPrior.CODES) assertEquals(flat.prob(c), back.prob(c), "code $c")
        assertEquals(flat.unknownShare, back.unknownShare); assertEquals(flat.touches, back.touches)
    }

    @Test fun theOriginalIsNotChanged() {
        val with = PunctuationPrior.applyWordEnd(flat, doubleArrayOf(0.9, 0.01, 0.09))
        val comma = with.prob(','.code)
        with.withoutModelMarks(0.1, 0.1, 0.1)
        assertEquals(comma, with.prob(','.code)); assertTrue(with.modelMarks)
    }
}
