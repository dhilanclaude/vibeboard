// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import dev.vibeboard.engine.decode.CascadeRule
import dev.vibeboard.engine.decode.Hypothesis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DecisionLearnerTest {
    private fun gauss(r: Random) = java.util.Random(r.nextLong()).nextGaussian()

    private class Ev(val alts: List<Alt>, val literal: String, val unknown: Boolean, val y: Int)

    /** a synthetic writer: candidate terms at random, the intended word drawn from the conditional logit with [truth] at scale [s] */
    private fun writer(truth: WordWeights, s: Double, n: Int, seed: Int): List<Ev> {
        val r = Random(seed)
        val x = java.util.Random(seed.toLong())
        return List(n) {
            val k = 1 + r.nextInt(3)
            val alts = List(k) { Alt(-1.5 + 2.0 * x.nextGaussian(), 3.0 * x.nextGaussian(), if (r.nextDouble() < 0.2) 2.0 * x.nextGaussian() else 0.0, 3.0 * x.nextGaussian(), false) }
            val literal = if (r.nextDouble() < 0.1) "ok" else "word"
            val unknown = r.nextDouble() < 0.3
            val f = WordLearner.features(alts, WordWeights.letters(literal), unknown)
            val t = truth.toArray()
            val u = DoubleArray(k + 1) { if (it == 0) 0.0 else s * f[it - 1].indices.sumOf { j -> f[it - 1][j] * t[j] } }
            val m = u.max(); val p = u.map { exp(it - m) }; val tot = p.sum()
            var q = r.nextDouble() * tot; var y = 0
            while (y < k && q > p[y]) { q -= p[y]; y++ }
            Ev(alts, literal, unknown, y - 1)
        }
    }

    /** the phone's label process: the default rule acts (or the learned one, [live]); an error is noticed with probability [q] (a strong label), else the wrong word is kept */
    private fun feed(l: WordLearner, evs: List<Ev>, q: Double, seed: Int, live: Boolean = false) {
        val r = Random(seed)
        for (e in evs) {
            val letters = WordWeights.letters(e.literal)
            val d = WordLearner.decideIndex(e.alts, letters, e.unknown, l.w0)
            val a = WordLearner.decideIndex(e.alts, letters, e.unknown, l.weights())
            val acting = if (live) a else d
            when {
                e.y == acting -> l.observe(e.alts, letters, e.unknown, e.y, false, acting)
                r.nextDouble() < q -> l.observe(e.alts, letters, e.unknown, e.y, true, acting)
                else -> l.observe(e.alts, letters, e.unknown, acting, false, acting)
            }
        }
    }

    private val atDefaults = WordWeights(0.2, 0.5, 0.45, 0.5, 0.5, 0.0)

    @Test fun recoversAWriterWhoseWeightsDifferFromTheDefaults() {
        // known truth: the model and n-gram weigh more than the defaults say; the margins are the defaults'
        val truth = WordWeights(0.35, 0.5, 0.7, 0.5, 0.5, 0.0)
        for (q in listOf(0.3, 0.9)) {
            val l = WordLearner(WordWeights.defaults())
            feed(l, writer(truth, 0.8, 40_000, 1), q, 11)
            val w = l.weights()
            assertTrue(w.model > (if (q < 0.5) 0.48 else 0.55) && w.model <= 0.7 + 0.04, "q=$q model ${w.model}")
            assertTrue(w.ngram > (if (q < 0.5) 0.21 else 0.25) && w.ngram <= 0.35 + 0.04, "q=$q ngram ${w.ngram}")
            assertEquals(0L, l.fallbacks)
            // the margins are not learned: the defaults, whatever the data say
            assertEquals(0.5, w.kWord, 0.0); assertEquals(0.5, w.kUnknown, 0.0); assertEquals(0.0, w.kShort, 0.0)
        }
    }

    @Test fun aWriterAtTheDefaultsStaysThere() {
        for (q in listOf(0.1, 0.5, 0.9)) {
            val l = WordLearner(WordWeights.defaults())
            feed(l, writer(atDefaults, 1.0, 30_000, 2), q, 12)
            val a = l.applied; val d = l.w0.toArray()
            for (i in 1..3) assertEquals(d[i], a[i], 0.04, "q=$q ${WordLearner.NAMES[i]}")
        }
    }

    @Test fun theUnnoticedErrorsNeverPushPastTheTruth() {
        // most errors unnoticed (q = 0.1): the labels lean toward what acted, so the estimate stays between the defaults and the truth, never beyond it
        val truth = WordWeights(0.35, 0.5, 0.7, 0.5, 0.5, 0.0)
        val l = WordLearner(WordWeights.defaults())
        feed(l, writer(truth, 0.8, 40_000, 3), 0.1, 13)
        val w = l.weights()
        assertTrue(w.model >= 0.45 - 0.01 && w.model <= 0.7 + 0.04, "model ${w.model}")
        assertTrue(w.ngram >= 0.2 - 0.01 && w.ngram <= 0.35 + 0.04, "ngram ${w.ngram}")
    }

    @Test fun staysInsideItsBandsAndLeavesTheMarginsAlone() {
        val truth = WordWeights(0.9, 0.5, 1.6, -2.0, 4.0, 3.0)
        val l = WordLearner(WordWeights.defaults())
        feed(l, writer(truth, 1.0, 40_000, 2), 0.6, 14)
        val a = l.applied
        for (i in 1 until WordLearner.K) assertTrue(a[i] >= l.lo[i] - 1e-12 && a[i] <= l.hi[i] + 1e-12, "weight $i = ${a[i]}")
        assertEquals(l.hi[3], l.weights().model, 1e-9)
        assertEquals(0.5, l.weights().kWord, 0.0); assertEquals(0.5, l.weights().kUnknown, 0.0); assertEquals(0.0, l.weights().kShort, 0.0)
    }

    @Test fun nothingMovesBeforeEnoughNoticedErrors() {
        val l = WordLearner(WordWeights.defaults())
        assertEquals(WordWeights.defaults(), l.weights())
        // few errors noticed (q = 0.02): however strong the evidence looks, the defaults stay
        feed(l, writer(WordWeights(0.6, 0.5, 0.8, 0.5, 0.5, 0.0), 1.0, 3_000, 3), 0.02, 15)
        assertTrue(l.signals < WordLearner.MIN_SIGNALS)
        assertEquals(WordWeights.defaults(), l.weights())
    }

    @Test fun shrinksToTheDefaultsAndMovesSlowly() {
        val truth = WordWeights(0.2, 0.5, 0.75, 0.5, 0.5, 0.0)
        val l = WordLearner(WordWeights.defaults())
        feed(l, writer(truth, 1.0, 400, 4), 0.9, 16)
        // 400 events: the estimate lies between the default and the truth; the applied weight moved at most STEP per refresh
        val est = l.estimate().model
        assertTrue(est >= 0.45 && est < 0.75 + 0.1, "estimate $est")
        assertTrue(l.weights().model - 0.45 <= 4 * WordLearner.STEP[3] + 1e-9)
    }

    @Test fun onlyWordsTheDefaultRuleDecidedAreLearned() {
        val l = WordLearner(WordWeights.defaults())
        val evs = writer(WordWeights.defaults(), 1.0, 500, 5)
        var informative = 0
        for (e in evs) {
            val d = WordLearner.decideIndex(e.alts, WordWeights.letters(e.literal), e.unknown, WordWeights.defaults())
            val other = if (d == -1) 0 else -1          // what acted is not what the defaults decide
            l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, other, false, other)
            l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, e.y, true, null)   // something else acted
            if (e.alts.isNotEmpty()) informative++
        }
        assertEquals(0.0, l.sums.nEff, 0.0); assertEquals(0.0, l.sumsHigh.nEff, 0.0)
        assertEquals(1000L, l.skipped); assertTrue(informative > 0)
    }

    @Test fun aNoticedErrorWeighsOneAndFourAndAKeptWordOne() {
        val l = WordLearner(WordWeights.defaults())
        val alt = listOf(Alt(-1.0, 0.0, 0.0, 4.0, false))      // the defaults replace: -1 + 0.45 x 4 > 0.5
        assertEquals(0, WordLearner.decideIndex(alt, 4, false, WordWeights.defaults()))
        l.observe(alt, 4, false, 0, false, 0)                   // kept: the correction stood
        assertEquals(1.0, l.sums.nEff, 1e-3); assertEquals(1.0, l.sumsHigh.nEff, 1e-3)
        l.observe(alt, 4, false, -1, true, 0)                   // restored: a noticed error
        assertEquals(2.0, l.sums.nEff, 1e-3); assertEquals(5.0, l.sumsHigh.nEff, 1e-3)
        assertEquals(1L, l.strongEvents); assertEquals(1L, l.keptEvents)
    }

    @Test fun takingAnEventBackLeavesNoTrace() {
        val l = WordLearner(WordWeights.defaults())
        val evs = writer(WordWeights(0.3, 0.5, 0.6, 0.5, 0.5, 0.0), 1.0, 300, 7)
        feed(l, evs, 0.5, 17)
        val h = l.sums.h.copyOf(); val b = l.sums.b.copyOf(); val n = l.sums.nEff
        val alt = listOf(Alt(-1.0, 0.5, 0.0, 4.0, false)); val d = WordLearner.decideIndex(alt, 4, false, l.w0)
        l.observe(alt, 4, false, d, false, d)
        val r = l.lastReceipt!!
        assertTrue(l.retract(r))
        for (i in h.indices) assertEquals(h[i], l.sums.h[i], 1e-3 * maxOf(1.0, abs(h[i])))
        for (i in b.indices) assertEquals(b[i], l.sums.b[i], 1e-3 * maxOf(1.0, abs(b[i])))
        assertEquals(n, l.sums.nEff, 1e-3 * n)
        l.clear(); assertTrue(!l.retract(r))     // after a reset the receipt is void
    }

    @Test fun theLiveRuleDoesNotTrainOnItsOwnDecisions() {
        val truth = WordWeights(0.35, 0.5, 0.7, 0.5, 0.5, 0.0)
        val l = WordLearner(WordWeights.defaults())
        val evs = writer(truth, 0.8, 40_000, 1)
        feed(l, evs, 0.6, 18, live = true)
        assertTrue(l.skipped > 0, "events decided by the learned weights are not learned")
        assertTrue(l.weights().model > 0.55, "model ${l.weights().model}")
        assertEquals(0L, l.fallbacks)
    }

    @Test fun fallsBackWhenTheLearnedWeightsAreFlaggedMoreOftenThanTheDefaultsWere() {
        val l = WordLearner(WordWeights.defaults())
        l.applied = doubleArrayOf(1.0, 0.2, 0.5, 0.8, 0.5, 0.5, 0.0)
        val alt = listOf(Alt(-2.0, 0.0, 0.0, 3.5, false))      // -2 + 0.45 x 3.5 < 0.5 keeps; -2 + 0.8 x 3.5 > 0.5 replaces
        assertEquals(-1, WordLearner.decideIndex(alt, 4, false, WordWeights.defaults())); assertEquals(0, WordLearner.decideIndex(alt, 4, false, l.weights()))
        for (i in 0 until 200) {
            l.observe(alt, 4, false, -1, true, 0)               // the learned rule replaced and the user restored: flagged
            l.observe(alt, 4, false, -1, false, -1)             // earlier the default kept: no flag
        }
        assertTrue(l.fallbacks >= 1)
        assertEquals(WordWeights.defaults(), l.weights())
    }

    @Test fun doesNotFallBackWhenTheLearnedWeightsAreFlaggedNoMoreOftenThanTheDefaults() {
        val l = WordLearner(WordWeights.defaults())
        l.applied = doubleArrayOf(1.0, 0.2, 0.5, 0.8, 0.5, 0.5, 0.0)
        val alt = listOf(Alt(-2.0, 0.0, 0.0, 3.5, false))
        for (i in 0 until 300) {
            l.observe(alt, 4, false, 0, false, 0)               // the learned rule replaced and it stood
            l.observe(alt, 4, false, 0, true, -1)               // the default kept and the user corrected it: flagged as often
        }
        assertEquals(0L, l.fallbacks)
    }

    @Test fun storesNumbersOnlyAndReadsThemBack() {
        val l = WordLearner(WordWeights.defaults(ngram = 0.22, model = 0.58))
        feed(l, writer(WordWeights(0.3, 0.5, 0.7, 0.5, 0.5, 0.0), 1.0, 2_000, 6), 0.6, 19)
        val a = l.encode()
        assertEquals(WordLearner.STORED, a.size)
        val m = WordLearner(WordWeights.defaults(ngram = 0.22, model = 0.58))
        assertTrue(m.decode(a))
        assertTrue(a.contentEquals(m.encode()))
        assertEquals(l.weights(), m.weights())
        m.clear()
        assertEquals(WordWeights.defaults(ngram = 0.22, model = 0.58), m.weights())
        assertTrue(!m.decode(DoubleArray(3)))
    }

    @Test fun theLearnersDecisionIsTheMixtureRule() {
        val r = Random(7); val x = java.util.Random(7)
        for (t in 0 until 3_000) {
            val w = if (t % 2 == 0) WordWeights.defaults() else WordWeights(0.1 + 0.5 * r.nextDouble(), 0.1 + 0.8 * r.nextDouble(), 0.25 + 0.5 * r.nextDouble(),
                -0.5 + 2.5 * r.nextDouble(), -0.5 + 2.5 * r.nextDouble(), -1.0 + 2.5 * r.nextDouble())
            val literal = listOf("a", "of", "word", "dont")[r.nextInt(4)]
            val unknown = r.nextBoolean()
            val lit = Hypothesis(literal, -3.0, -8.0, 0.0, true, 1, -9.0)
            val others = List(1 + r.nextInt(4)) { i ->
                val apos = literal == "dont" && i == 0
                val text = if (apos) "don't" else "w$i"
                val touch = if (apos) -3.0 else -3.0 + 2.0 * x.nextGaussian()
                val lm = -8.0 + 3.0 * x.nextGaussian(); val base = lm - (if (r.nextDouble() < 0.3) 2.0 * x.nextGaussian() else 0.0)
                Hypothesis(text, touch, lm, 0.0, false, 1, base)
            }
            val set = listOf(lit) + others
            val model = DoubleArray(set.size) { if (it == 0) -7.0 else -7.0 + 3.0 * x.nextGaussian() }
            val out = CascadeRule.decide(set, literal, model, ngramWeight = w.ngram, modelWeight = w.model, margin = w.margin(WordWeights.letters(literal), unknown),
                userWeight = w.user, shortMargins = w.shortMargins())
            val alts = others.mapIndexed { i, h -> Alt(h.touchLogLik - lit.touchLogLik, h.lmBase - lit.lmBase, (h.lmLogProb - h.lmBase) - (lit.lmLogProb - lit.lmBase),
                model[i + 1] - model[0], h.text.replace("'", "") == literal) }
            val k = WordLearner.decideIndex(alts, WordWeights.letters(literal), unknown, w)
            assertEquals(out, if (k < 0) literal else others[k].text, "case $t")
        }
    }
}
