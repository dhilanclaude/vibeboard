// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [TapField.explain] (the candidates of a decision with their terms, for the research recordings) agrees with [TapField.decide] and [TapField.score]. */
class ExplainTest {
    private val geo = KeyboardGeometry.standard()
    private val cands = TapField.candidates(geo)
    private val field = TapField(geo, cands, { null }, 0.23, null, TapFieldParams.of(TapMode.PROTECTED, 0.5)!!)
    private val top = geo.keys.minOf { it.cy - it.h / 2 }; private val bottom = geo.keys.maxOf { it.cy + it.h / 2 }

    @Test fun theFirstCandidateIsTheDecisionAndTheNumbersAreTheScores() {
        val rnd = Random(5)
        var n = 0
        repeat(3000) {
            val x = rnd.nextDouble() * geo.widthPx; val y = top + rnd.nextDouble() * (bottom - top)
            val printed = geo.keyAt(x, y)?.code ?: return@repeat
            if (!cands.contains(printed)) return@repeat
            val e = field.explain(x, y, printed, 5)
            assertTrue(e.isNotEmpty() && e.size <= 5)
            assertEquals(field.decide(x, y, printed), e[0][0].toInt(), "the best candidate is the decision at ($x, $y)")
            for (c in e) {
                assertEquals(5, c.size)
                assertEquals(field.score(c[0].toInt(), x, y, printed), c[1], 1e-9)
                assertEquals(c[1], c[2] + c[3] - c[4], 1e-9)   // total = touch + context - reach penalty
            }
            for (i in 1 until e.size) assertTrue(e[i - 1][1] >= e[i][1])
            n++
        }
        assertTrue(n > 1000)
    }
}
