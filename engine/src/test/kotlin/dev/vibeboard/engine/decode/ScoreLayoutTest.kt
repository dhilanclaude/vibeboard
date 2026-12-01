// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScoreLayoutTest {
    private val words = listOf(Triple(-1.0, -2.5, 2), Triple(-0.5, Double.NEGATIVE_INFINITY, 0), Triple(-3.0, -7.25, 3))

    @Test fun readsTheTripleFieldsAtTheirOffsets() {
        val a = ScoreLayout.build(0.0, words)
        assertEquals(ScoreLayout.HEADER + ScoreLayout.PER_WORD * words.size, a.size)
        assertEquals(-1.0, ScoreLayout.firstLogProb(a, 0)); assertEquals(-2.5, ScoreLayout.logProb(a, 0)); assertEquals(2, ScoreLayout.tokens(a, 0))
        assertEquals(-7.25, ScoreLayout.logProb(a, 2)); assertEquals(3, ScoreLayout.tokens(a, 2))
    }

    @Test fun anAnswerInTheOldTenFieldLayoutIsNotMistakenForValid() {
        val old = DoubleArray(10 + 3 * words.size)
        assertTrue(!ScoreLayout.valid(old, words.size), "10-field layout must be rejected, not read at the wrong offsets")
        assertNull(ScoreLayout.logProbs(old, words.size, -60.0))
    }

    @Test fun failedStatusOrWrongCountGivesNothing() {
        assertNull(ScoreLayout.logProbs(ScoreLayout.build(2.0, words), words.size, -60.0))
        assertNull(ScoreLayout.logProbs(ScoreLayout.build(0.0, words), words.size + 1, -60.0))
        assertNull(ScoreLayout.logProbs(doubleArrayOf(2.0), words.size, -60.0))
    }

    @Test fun logProbsReplaceUnscorableWords() {
        val lp = assertNotNull(ScoreLayout.logProbs(ScoreLayout.build(0.0, words), words.size, -60.0))
        assertContentEquals(doubleArrayOf(-2.5, -60.0, -7.25), lp)
    }
}
