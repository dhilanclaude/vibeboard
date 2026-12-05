// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import java.util.Random
import kotlin.math.exp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shadow split of the context weight (a weight for first letters, one for later letters; GammaSplit) against synthetic typists whose best gamma per position is known. */
class GammaSplitTest {
    @AfterTest fun restore() { GammaSplit.enabled = true }

    /** a two-key typist with the best gamma [gFirst] at first letters (a share [firstShare] of the taps) and [gLater] after them */
    private fun feed(e: GammaEstimator, gFirst: Double, gLater: Double, n: Int, seed: Long, firstShare: Double = 0.22) {
        val r = Random(seed)
        repeat(n) {
            val first = r.nextDouble() < firstShare
            val g = if (first) gFirst else gLater
            val u = 3.0 * r.nextGaussian(); val v = 2.0 * r.nextGaussian()
            val a = r.nextDouble() < 1 / (1 + exp(-(u + g * v)))
            e.observe(if (a) GammaTap(u, v, 0.0, first = first) else GammaTap(-u, 0.0, v, first = first), r.nextInt(3), e.g0)
        }
    }

    @Test fun armsRecoverTheirOwnWeightsAndTheSingleOneSitsBetween() {
        val e = GammaEstimator(1.0)
        feed(e, 0.7, 1.4, 40_000, 11L)
        val s = e.split
        assertTrue(s.first.estimate.ready && s.later.estimate.ready)
        assertEquals(0.7, s.first.estimate.value, 0.2, "first")
        assertEquals(1.4, s.later.estimate.value, 0.15, "later")
        assertTrue(e.estimate.value > s.first.estimate.value && e.estimate.value < s.later.estimate.value, "single ${e.estimate.value}")
        assertEquals(e.taps, s.first.taps + s.later.taps)
        // in sample the split is never worse
        assertTrue(s.splitWrong().first <= s.singleWrong().first + 1e-9, "${s.splitWrong().first} vs ${s.singleWrong().first}")
        // the paired tallies are consistent and, with differing optima, the split wins (never negative beyond noise)
        assertTrue(s.judged > 10_000, "judged ${s.judged}")
        assertTrue(s.onlySingleWrong + s.onlySplitWrong <= s.judged)
        assertTrue(s.judgedFirst in 1 until s.judged)
        val g = assertNotNull(s.gainPer1000())
        assertTrue(g.second <= g.first && g.first <= g.third)
        val gf = assertNotNull(s.gainFirstPer1000()); val gl = assertNotNull(s.gainLaterPer1000())
        assertEquals(s.onlySingleWrong - s.onlySplitWrong, s.onlySingleWrongFirst - s.onlySplitWrongFirst + (s.onlySingleWrong - s.onlySingleWrongFirst) - (s.onlySplitWrong - s.onlySplitWrongFirst))
        assertTrue(gf.second <= gf.third && gl.second <= gl.third)
    }

    @Test fun equalOptimaGiveNoClearGain() {
        val e = GammaEstimator(1.0)
        feed(e, 1.2, 1.2, 40_000, 12L)
        val g = assertNotNull(e.split.gainPer1000())
        assertTrue(g.second <= 0.0, "gain ${g.first} [${g.second}, ${g.third}] per 1,000: no clear gain where both positions fit alike")
    }

    /** the shadow reads the taps and decides nothing: every statistic of the single weight, the estimate, the applied value and the encoding are the same with it on or off */
    @Test fun singleWeightIsIdenticalWithTheShadowOnOrOff() {
        fun run(on: Boolean): GammaEstimator {
            GammaSplit.enabled = on
            val e = GammaEstimator(1.0, 6.0)
            feed(e, 0.7, 1.4, 25_000, 21L)
            // a tap inside the monitor's reach too: the learned value decides, the default is the comparison
            repeat(2_000) { e.observe(GammaTap(0.4, 0.0, -1.0, first = it % 3 == 0), 0, e.applied) }
            return e
        }
        val off = run(false); val on = run(true)
        assertEquals(off.encode().toList(), on.encode().toList())
        assertEquals(off.estimate.value, on.estimate.value, 0.0); assertEquals(off.applied, on.applied, 0.0)
        assertEquals(off.inEffect(), on.inEffect()); assertEquals(off.fallbacks, on.fallbacks); assertEquals(off.fewestWrong(), on.fewestWrong(), 0.0)
        assertEquals(0L, off.split.first.taps + off.split.later.taps, "off: the arms learn nothing")
        assertTrue(on.split.first.taps > 0 && on.split.later.taps > 0)
        // the flag on a tap never moves its margin
        val a = GammaTap(0.3, -0.5, -2.0, first = false); val b = GammaTap(0.3, -0.5, -2.0, first = true)
        for (g in listOf(0.0, 0.5, 1.2, 2.9)) assertEquals(a.margin(g, 6.0), b.margin(g, 6.0), 0.0)
    }

    @Test fun storedNumbersRoundTripAndAdd() {
        val e = GammaEstimator(1.0)
        feed(e, 0.7, 1.4, 12_000, 31L)
        val a = e.split.encode()
        assertEquals(GammaSplit.STORED, a.size)
        val back = GammaSplit(1.0, Double.POSITIVE_INFINITY)
        assertTrue(back.decode(a))
        assertEquals(a.toList(), back.encode().toList())
        assertEquals(e.split.first.estimate.value, back.first.estimate.value, 1e-12)
        assertTrue(!back.decode(DoubleArray(a.size - 1)) && !back.decode(DoubleArray(a.size) { Double.NaN }))
        val sum = GammaSplit(1.0, Double.POSITIVE_INFINITY); sum.add(back); sum.add(back)
        assertEquals(2 * back.judged, sum.judged); assertEquals(2 * back.first.taps, sum.first.taps)
        e.split.clear()
        assertEquals(0L, e.split.judged); assertEquals(0L, e.split.first.taps); assertNull(e.split.gainPer1000())
    }

    @Test fun pairedGainArithmetic() {
        assertNull(GammaSplit.gain(0, 0, 0))
        val z = GammaSplit.gain(10_000, 40, 40)!!
        assertEquals(0.0, z.first, 1e-12); assertTrue(z.second < 0 && z.third > 0)
        // 100 taps only the single got wrong, 40 only the split: +60 over 10,000 taps = 6.0 per 1,000, se 1000 * sqrt(140 - 0.36) / 10000 = 1.18
        val g = GammaSplit.gain(10_000, 100, 40)!!
        assertEquals(6.0, g.first, 1e-9); assertEquals(6.0 - 1.96 * 1.1816, g.second, 0.01); assertEquals(6.0 + 1.96 * 1.1816, g.third, 0.01)
        // the loser: negative
        assertTrue(GammaSplit.gain(10_000, 10, 90)!!.third < 0)
    }

    @Test fun judgingWaitsForReadyEstimatesAndLeavesSeededTapsOut() {
        val e = GammaEstimator(1.0)
        feed(e, 0.7, 1.4, 500, 41L)
        assertEquals(0L, e.split.judged, "nothing is judged before the estimates are ready")
        val s = GammaEstimator(1.0)
        val r = Random(5)
        repeat(30_000) {
            val first = r.nextDouble() < 0.3; val u = 3.0 * r.nextGaussian(); val v = 2.0 * r.nextGaussian()
            val a = r.nextDouble() < 1 / (1 + exp(-(u + 1.2 * v)))
            s.observe(if (a) GammaTap(u, v, 0.0, first = first) else GammaTap(-u, 0.0, v, first = first), 0, Double.NaN, judge = false)
        }
        s.refresh()
        assertEquals(0L, s.split.judged); assertTrue(s.split.first.estimate.ready)
    }
}
