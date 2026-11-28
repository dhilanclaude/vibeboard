// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import dev.vibeboard.engine.decode.CascadeRule
import dev.vibeboard.engine.decode.Hypothesis
import org.junit.Assert.assertEquals
import java.util.Random
import kotlin.test.Test

/**
 * The learned path with the learner's defaults decides exactly as the rule without learned weights (rule 28): before it, a literal of one or two letters
 * needed 2.5 / 1.0 nats with the learned weights and 3.0 / 1.5 without (the class margin was left out), so a learner that had just left its defaults
 * replaced short words more easily.
 */
class LearnedDefaultsTest {
    private fun h(text: String, touch: Double, lm: Double, literal: Boolean = false, base: Double = lm) =
        Hypothesis(text, touch, lm, lm + 1.6 * touch, literal, 1, base, base != lm)

    @Test fun marginsEqualTheRuleWithoutLearnedWeights() {
        val w = WordWeights.defaults()
        for (n in 1..6) for (unknown in listOf(false, true)) {
            val learned = w.margin(n, unknown) + WordWeights.shortMargin(n, w.shortMargins())
            val rule = CascadeRule.MIX_MARGIN + CascadeRule.shortMargin("x".repeat(n))
            assertEquals("letters $n unknown $unknown", rule, learned, 1e-12)
        }
        assertEquals(3.0, w.margin(1, false) + WordWeights.shortMargin(1, w.shortMargins()), 1e-12)
        assertEquals(1.5, w.margin(2, true) + WordWeights.shortMargin(2, w.shortMargins()), 1e-12)
    }

    @Test fun learnedDefaultsDecideAsCascadeRuleDecide() {
        val r = Random(7)
        val w = WordWeights.defaults()
        var replaced = 0
        for (t in 0 until 20000) {
            val n = 1 + r.nextInt(4)
            val lit = "abcd".substring(0, n)
            val litTouch = -2.0 * r.nextDouble(); val litLm = -12.0 * r.nextDouble(); val litBase = litLm - (if (r.nextBoolean()) 0.0 else r.nextDouble())
            val others = (0 until 1 + r.nextInt(3)).map { i ->
                val lm = -12.0 * r.nextDouble(); val base = lm - (if (r.nextBoolean()) 0.0 else r.nextDouble())
                h("w$i$t".padEnd(4, (97 + i).toChar()).substring(0, minOf(4, 2 + i)) + "q", litTouch - 4.0 * r.nextDouble(), lm, base = base)
            }
            val set = listOf(h(lit, litTouch, litLm, true, litBase)) + others
            val model = DoubleArray(set.size) { -15.0 * r.nextDouble() }
            val ruleOut = CascadeRule.decide(set, lit, model)
            // the same words through the learner's relative terms and its decision with the default weights
            val li = 0
            val alts = others.mapIndexed { k, o -> val j = k + 1
                Alt(o.touchLogLik - set[li].touchLogLik, o.lmBase - set[li].lmBase, (o.lmLogProb - o.lmBase) - (set[li].lmLogProb - set[li].lmBase), model[j] - model[li], false) }
            val idx = WordLearner.decideIndex(alts, WordWeights.letters(lit), false, w)
            val learnedOut = if (idx < 0) lit else others[idx].text
            if (ruleOut != lit) replaced++
            assertEquals("case $t", ruleOut, learnedOut)
        }
        assert(replaced > 100) { "too few replacements to test: $replaced" }
    }
}
