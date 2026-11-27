// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The side model of the calibration rounds (docs/engine-decoder.md, "Posture: which thumb") on synthetic rounds. Generic numbers only. */
class SideModelTest {
    /** a synthetic round of [n] taps for [thumb] (0 right, 1 left): angle, minor axis, pressure around the given values, on both halves */
    private class Round(val thumb: IntArray, val half: IntArray, val theta: DoubleArray, val minor: DoubleArray, val pressure: DoubleArray)

    private fun rounds(rnd: Random, n: Int, thetaR: Double, thetaL: Double, minorR: Double, minorL: Double, presR: Double, presL: Double): Round {
        val thumb = IntArray(2 * n) { if (it < n) 0 else 1 }; val half = IntArray(2 * n) { rnd.nextInt(2) }
        val th = DoubleArray(2 * n) { (if (thumb[it] == 0) thetaR else thetaL) + 0.3 * rnd.nextGaussian() }
        val mi = DoubleArray(2 * n) { (if (thumb[it] == 0) minorR else minorL) + 0.1 * rnd.nextGaussian() }
        val pr = DoubleArray(2 * n) { (if (thumb[it] == 0) presR else presL) + 0.05 * rnd.nextGaussian() }
        return Round(thumb, half, th.map { it.coerceIn(-1.5, 1.5) }.toDoubleArray(), mi, pr)
    }

    private fun build(r: Round) = SideModel.build(r.thumb, r.half, r.theta, r.minor, r.pressure)

    @Test fun tapsOfEachThumbGetTheirOwnSignOfEvidence() {
        val rnd = Random(1)
        val m = assertNotNull(build(rounds(rnd, 60, 1.0, -1.0, 1.1, 0.8, 0.5, 0.3)))
        var right = 0; var left = 0
        repeat(200) {
            val h = rnd.nextInt(2)
            if (m.logOdds(h, 1.0 + 0.3 * rnd.nextGaussian(), true, 1.1 + 0.1 * rnd.nextGaussian(), 0.5 + 0.05 * rnd.nextGaussian()) > 0) right++
            if (m.logOdds(h, -1.0 + 0.3 * rnd.nextGaussian(), true, 0.8 + 0.1 * rnd.nextGaussian(), 0.3 + 0.05 * rnd.nextGaussian()) < 0) left++
        }
        assertTrue(right >= 190 && left >= 190, "right taps called right $right, left taps called left $left of 200")
    }

    @Test fun aFeatureTheDeviceDoesNotReportIsLeftOut() {
        val rnd = Random(2)
        // the thumbs differ only in minor axis and pressure; angles identical
        val m = assertNotNull(build(rounds(rnd, 60, 0.5, 0.5, 1.2, 0.7, 0.5, 0.3)))
        val withBoth = m.logOdds(0, 0.5, true, 1.2, 0.5)
        val onlyMinor = m.logOdds(0, 0.5, true, 1.2, 0.0)
        val nothing = m.logOdds(0, 0.5, false, 0.0, 0.0)
        assertTrue(withBoth > onlyMinor && onlyMinor > 0.0, "pressure adds evidence: $withBoth v $onlyMinor")
        assertEquals(0.0, nothing, 1e-12)
    }

    @Test fun tooFewTapsOnAHalfGiveNoModel() {
        val rnd = Random(3)
        val r = rounds(rnd, 60, 1.0, -1.0, 1.1, 0.8, 0.5, 0.3)
        for (i in r.half.indices) if (r.thumb[i] == 1) r.half[i] = 0       // the left thumb has no taps on the right half
        assertNull(build(r))
        assertNull(SideModel.build(IntArray(0), IntArray(0), DoubleArray(0), DoubleArray(0), DoubleArray(0)))
    }

    @Test fun anglesWrapAroundTheHalfTurn() {
        // a thumb whose angle sits at the +-pi/2 seam: taps just either side of it are the same evidence
        val rnd = Random(4)
        val n = 80
        val thumb = IntArray(2 * n) { if (it < n) 0 else 1 }; val half = IntArray(2 * n) { it % 2 }
        val th = DoubleArray(2 * n) { if (thumb[it] == 0) (if (rnd.nextBoolean()) 1.55 else -1.55) else 0.0 + 0.2 * rnd.nextGaussian() }
        val m = assertNotNull(SideModel.build(thumb, half, th, DoubleArray(2 * n), DoubleArray(2 * n)))
        assertTrue(m.logOdds(0, 1.55, true, 0.0, 0.0) > 0 && m.logOdds(0, -1.55, true, 0.0, 0.0) > 0)
        assertTrue(m.logOdds(1, 0.0, true, 0.0, 0.0) < 0)
    }
}
