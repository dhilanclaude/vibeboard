// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import java.util.Random
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The learner of the context weight (docs/engine-decoder.md, "Learning the context weight") against synthetic typists whose best gamma is known. */
class GammaEstimatorTest {
    /**
     * A synthetic two-key typist: the touch term's margin u of key A over B, the context's log odds v; A is the intended key with probability
     * sig(scale (u + gammaTrue v)), so the decision with the fewest wrong keys is u + gammaTrue v > 0 whatever the scale. The label is the intended key.
     */
    private fun feed(e: GammaEstimator, gammaTrue: Double, n: Int, seed: Long, scale: Double = 1.0, gLive: (GammaEstimator) -> Double = { it.g0 }) {
        val r = Random(seed)
        repeat(n) {
            val u = 3.0 * r.nextGaussian(); val v = 2.0 * r.nextGaussian()
            val a = r.nextDouble() < 1 / (1 + exp(-scale * (u + gammaTrue * v)))
            e.observe(if (a) GammaTap(u, v, 0.0) else GammaTap(-u, 0.0, v), 0, gLive(e))
        }
    }

    @Test fun recoversKnownTruths() {
        for ((gt, scale) in listOf(0.5 to 1.0, 1.0 to 1.0, 1.6 to 1.0, 0.2 to 1.0)) {
            val e = GammaEstimator()
            feed(e, gt, 20_000, 7L + (gt * 10).toLong(), scale)
            val est = e.estimate
            assertTrue(est.ready, "gamma $gt scale $scale: ready")
            assertEquals(gt, est.value, 0.15, "gamma $gt scale $scale: estimate")
            assertTrue(est.lo <= gt && gt <= est.hi, "gamma $gt scale $scale: interval ${est.lo}..${est.hi}")
            assertEquals(gt, e.fewestWrong(), 0.35)
        }
    }

    @Test fun theDefaultActsUntilTheEvidenceSuffices() {
        val e = GammaEstimator()
        assertNull(e.inEffect()); assertEquals(0.5, e.estimate.value, 0.0)
        feed(e, 1.5, (GammaEstimator.MIN_EVIDENCE * 0.6).toInt(), 3)
        assertTrue(!e.estimate.ready); assertNull(e.inEffect()); assertEquals(0.5, e.applied, 0.0)
        // shrinkage: few taps of a typist with 1.5 give an estimate between the default and 1.5
        val few = GammaEstimator(); feed(few, 1.5, 400, 4); few.refresh()
        assertTrue(few.estimate.value > 0.5 && few.estimate.value < 1.5, "shrunk ${few.estimate.value}")
    }

    @Test fun movesAtMostOneStepPerRefreshAndStaysInRange() {
        val e = GammaEstimator()
        var last = e.applied
        val r = Random(9)
        repeat(30_000) {
            val u = 3.0 * r.nextGaussian(); val v = 2.0 * r.nextGaussian()
            val a = r.nextDouble() < 1 / (1 + exp(-(u + 4.0 * v)))   // a typist far above the range
            e.observe(if (a) GammaTap(u, v, 0.0) else GammaTap(-u, 0.0, v), 0, 0.5)
            assertTrue(Math.abs(e.applied - last) <= GammaEstimator.STEP + 1e-12)
            last = e.applied
        }
        assertEquals(GammaEstimator.HI, e.applied, 1e-9)
        assertEquals(GammaEstimator.HI, e.inEffect()!!, 1e-9)
        val low = GammaEstimator(); feed(low, 0.0, 30_000, 10)
        assertTrue(low.applied >= GammaEstimator.LO - 1e-12 && low.applied <= 0.3, "low ${low.applied}")
    }

    @Test fun theMonitorBringsTheDefaultBackWhenTheLearnedValueLoses() {
        val e = GammaEstimator()
        feed(e, 1.6, 12_000, 12)
        val g = assertNotNull(e.inEffect()); assertTrue(g > 1.0, "learned $g")
        // the typist changes: the context now misleads (best gamma 0); the learned value decides these taps
        feed(e, 0.0, 3_000, 13) { it.inEffect() ?: it.g0 }
        assertTrue(e.fallbacks >= 1, "fallbacks ${e.fallbacks}")
        // after the fallback the default acts for a while, and the estimate follows the new typist
        feed(e, 0.0, 30_000, 14) { it.inEffect() ?: it.g0 }
        assertTrue(e.estimate.value < 0.5, "follows ${e.estimate.value}")
    }

    @Test fun storedNumbersReadBackAndAdd() {
        val e = GammaEstimator(); feed(e, 1.2, 5_000, 21)
        val a = e.encode(); assertEquals(GammaEstimator.STORED, a.size)
        val b = GammaEstimator(); assertTrue(b.decode(a))
        assertEquals(e.applied, b.applied, 0.0); assertEquals(e.taps, b.taps); assertEquals(e.estimate.value, b.estimate.value, 1e-12)
        assertTrue(!GammaEstimator().decode(a.copyOf(a.size - 1)))
        a[3] = Double.NaN; assertTrue(!GammaEstimator().decode(a))
        val c = GammaEstimator(); feed(c, 1.2, 5_000, 22); c.add(b)
        assertEquals(10_000L, c.taps)
        e.clear(); assertEquals(0L, e.taps); assertEquals(0.5, e.applied, 0.0); assertNull(e.inEffect())
    }

    /** the margin is the difference of the two keys' scores in TapField (its floored log priors, its cap) */
    @Test fun theMarginIsTheFieldsScoreDifference() {
        val g = KeyboardGeometry.standard()
        val codes = TapField.candidates(g, false)
        val r = Random(31)
        for (t in 0 until 300) {
            val p = DoubleArray(KeyPrior.CODES.size) { exp(3 * r.nextGaussian()) }
            val s = p.sum(); val prior = KeyPrior(DoubleArray(p.size) { p[it] / s }, 0.0, 0)
            for (params in listOf(TapFieldParams.free(0.5 + r.nextDouble()), TapFieldParams.protected(0.3 + 2 * r.nextDouble()))) {
                val f = TapField(g, codes, { null }, 0.22, prior, params)
                val a = codes[r.nextInt(codes.size)]; val b = codes[r.nextInt(codes.size)]
                if (a == b) continue
                val mx = f.maxLnPrior
                val tap = GammaTap(0.7, f.lnPrior(a) - mx, f.lnPrior(b) - mx, capNats = f.capInEffect)   // Free at a word start (touches 0) applies Balanced's cap
                assertEquals(0.7 + f.term(a) - f.term(b), tap.margin(params.gamma, params.capNats), 1e-9)
            }
        }
        // the core (Protected): no key but the printed one gains more than the printed key from the context
        val c = GammaTap(-1.0, -0.5, -0.1, rPrinted = -2.0, core = true, labelPrinted = false, compPrinted = true)
        assertEquals(-1.0 + max(-0.5, -3.0).let { min(it, -2.0) } - (-0.1), c.margin(1.0, 3.0), 1e-12)
    }
}
