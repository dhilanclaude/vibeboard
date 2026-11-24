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

    @Test fun recoversAWriterWhoseWeightsDifferFromTheDefaults() {
        val truth = WordWeights(0.35, 0.5, 0.7, 0.0, 1.0, 0.0)
        val l = WordLearner(WordWeights.defaults())
        for (e in writer(truth, 0.8, 30_000, 1)) l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, e.y, true, e.y)
        val w = l.weights()
        assertEquals(0.7, w.model, 0.06); assertEquals(0.35, w.ngram, 0.06); assertEquals(1.0, w.kUnknown, 0.3)
        assertEquals(0L, l.fallbacks)
    }

    @Test fun staysInsideItsBands() {
        val truth = WordWeights(0.9, 0.5, 1.6, -2.0, 4.0, 3.0)
        val l = WordLearner(WordWeights.defaults())
        for (e in writer(truth, 1.0, 40_000, 2)) l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, e.y, true, e.y)
        val a = l.applied
        for (i in 1 until WordLearner.K) assertTrue(a[i] >= l.lo[i] - 1e-12 && a[i] <= l.hi[i] + 1e-12, "weight $i = ${a[i]}")
        assertEquals(l.hi[3], l.weights().model, 1e-9)
    }

    @Test fun nothingMovesBeforeEnoughOfTheUsersOwnSignals() {
        val l = WordLearner(WordWeights.defaults())
        assertEquals(WordWeights.defaults(), l.weights())
        // 99 signal events among many kept ones: still the defaults however strong the evidence looks
        val evs = writer(WordWeights(0.6, 0.5, 0.8, 0.0, 0.0, 0.0), 1.0, 3_000, 3)
        for ((i, e) in evs.withIndex()) l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, e.y, i % 31 == 0, WordLearner.decideIndex(e.alts, WordWeights.letters(e.literal), e.unknown, WordWeights.defaults()))
        assertTrue(l.signals < WordLearner.MIN_SIGNALS)
        assertEquals(WordWeights.defaults(), l.weights())
    }

    @Test fun shrinksToTheDefaultsAndMovesSlowly() {
        val truth = WordWeights(0.2, 0.5, 0.75, 0.0, 0.0, 0.0)
        val l = WordLearner(WordWeights.defaults())
        val evs = writer(truth, 1.0, 400, 4)
        for (e in evs) l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, e.y, true, e.y)
        // 400 events: the estimate lies between the default and the truth; the applied weight moved at most STEP per refresh
        val est = l.estimate().model
        assertTrue(est > 0.45 && est < 0.75 + 0.1, "estimate $est")
        assertTrue(l.weights().model - 0.45 <= 4 * WordLearner.STEP[3] + 1e-9)
    }

    @Test fun keptWordsCountOnlyWhereTheDefaultsWouldHaveDoneTheSame() {
        val l = WordLearner(WordWeights.defaults())
        val evs = writer(WordWeights.defaults(), 1.0, 500, 5)
        var used = 0
        for (e in evs) {
            val d = WordLearner.decideIndex(e.alts, WordWeights.letters(e.literal), e.unknown, WordWeights.defaults())
            val other = if (d == -1) 0 else -1          // what acted is not what the defaults decide
            l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, other, false, other)
            if (e.alts.isNotEmpty()) used++
        }
        assertEquals(0.0, l.sums.nEff, 0.0)
        assertTrue(used > 0)
    }

    @Test fun fallsBackWhenTheLearnedWeightsLoseWhereTheUserActed() {
        val l = WordLearner(WordWeights.defaults())
        l.applied = doubleArrayOf(1.0, 0.2, 0.5, 0.8, 0.0, 0.0, 0.0)
        // events where the applied (model 0.8) and the default (0.45) decisions differ and the user's final word is the default's
        val alt = listOf(Alt(-2.0, 0.0, 0.0, 3.5, false))      // -2 + 0.45 x 3.5 < 0 keeps; -2 + 0.8 x 3.5 > 0 replaces
        for (i in 0 until 200) l.observe(alt, 4, false, -1, true, -1)
        assertTrue(l.fallbacks >= 1)
        assertEquals(WordWeights.defaults(), l.weights())
    }

    @Test fun storesNumbersOnlyAndReadsThemBack() {
        val l = WordLearner(WordWeights.defaults(ngram = 0.22, model = 0.58))
        for (e in writer(WordWeights(0.3, 0.5, 0.7, 0.0, 0.5, 0.0), 1.0, 2_000, 6)) l.observe(e.alts, WordWeights.letters(e.literal), e.unknown, e.y, true, e.y)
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

    @Test fun gammaFollowsTheUsersCalibration() {
        val x = java.util.Random(11)
        fun run(sigTrue: Double): GammaLearner {
            val g = GammaLearner()
            val sm = 0.3
            repeat(60_000) {
                val lr = 2.5 * x.nextGaussian()
                val intended = if (x.nextDouble() < 1 / (1 + exp(-lr))) 0 else 1
                val pos = (if (intended == 0) 0.0 else 1.0) + sigTrue * x.nextGaussian()
                val lt0 = -pos * pos / (2 * sm * sm); val lt1 = -(pos - 1) * (pos - 1) / (2 * sm * sm)
                if (abs(lt0 - lt1) < 8.0) {
                    val d = if (intended == 0) lt0 - lt1 else lt1 - lt0
                    val p = if (intended == 0) lr else -lr
                    g.observe(d, p, x.nextDouble() < 0.2, true)
                }
            }
            return g
        }
        val sloppy = run(0.39)
        assertTrue(sloppy.applied > 0.55, "sloppy ${sloppy.applied}")
        assertTrue(sloppy.applied <= GammaLearner.HI)
        val g = GammaLearner()
        assertEquals(0.5, g.applied, 0.0)
        val b = sloppy.encode(); assertEquals(GammaLearner.STORED, b.size)
        assertTrue(g.decode(b)); assertEquals(sloppy.applied, g.applied, 0.0)
        g.clear(); assertEquals(0.5, g.applied, 0.0)
    }
}
