// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [CascadeRule.decideLead] is [CascadeRule.decide] with the number the decision turned on: the same text for every input. */
class CascadeLeadTest {
    private fun set(rnd: Random, n: Int, literalAt: Int, apostrophe: Boolean): List<Hypothesis> = List(n) { i ->
        val text = if (i == literalAt) "teh" else if (apostrophe && i == 1 && literalAt != 1) "te'h" else "w$i"
        val lm = -rnd.nextDouble() * 12
        Hypothesis(text, -rnd.nextDouble() * 5, lm, 0.0, i == literalAt, 1, lm - (if (rnd.nextInt(4) == 0) rnd.nextDouble() else 0.0), rnd.nextInt(8) == 0)
    }

    @Test fun theSameTextAsDecideForAThousandRandomSets() {
        val rnd = Random(7)
        var replaced = 0; var kept = 0; var none = 0
        repeat(1000) {
            val n = 1 + rnd.nextInt(6)
            val s = set(rnd, n, rnd.nextInt(n), rnd.nextBoolean())
            val lm = DoubleArray(n) { if (rnd.nextInt(10) == 0) Double.NEGATIVE_INFINITY else -rnd.nextDouble() * 15 }
            val w = 0.1 + rnd.nextDouble() * 0.9
            val margin = rnd.nextDouble() * 3
            val ng = 0.2 + rnd.nextDouble() * 0.2
            val a2 = CascadeRule.decide(s, "teh", lm, ngramWeight = ng, modelWeight = w, margin = margin)
            val b2 = CascadeRule.decideLead(s, "teh", lm, ngramWeight = ng, modelWeight = w, margin = margin)
            assertEquals(a2, b2?.text)
            if (b2 == null) none++ else if (b2.text == "teh") kept++ else { replaced++; assertTrue((b2.over ?: 0.0) > 0.0, "a replacement is past its margin") }
            if (b2 != null && b2.text == "teh" && b2.over != null) assertTrue(b2.over!! <= 0.0, "a kept literal did not clear its margin")
        }
        assertTrue(replaced > 50 && kept > 50 && none > 5, "the sample covers every outcome: $replaced replaced, $kept kept, $none undecided")
    }

    @Test fun theMarginTheDecisionTurnedOnIsReported() {
        val s = listOf(Hypothesis("teh", 0.0, -8.0, 0.0, true, 1), Hypothesis("the", -1.0, -3.0, 0.0, false, 1))
        val lm = doubleArrayOf(-9.0, -2.0)
        val r = assertNotNull(CascadeRule.decideLead(s, "teh", lm, ngramWeight = 0.2, modelWeight = 0.5, margin = 1.0))
        val sc = { i: Int -> CascadeRule.mixScore(s[i].touchLogLik, s[i].lmLogProb, lm[i], 0.2, 0.5, s[i].lmBase) }
        assertEquals("the", r.text)
        assertEquals(sc(1) - sc(0) - (1.0 + CascadeRule.shortMargin("teh", CascadeRule.SHORT_MARGINS)), r.over!!, 1e-9)
    }
}
