// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Which thumb, from the person's own calibration rounds (docs/engine-decoder.md, "Posture: which thumb"): for each of the right thumb's and the left
 * thumb's round and each half of the keyboard, the distribution of the touch's angle (12 bins over a half turn, smoothed around the circle),
 * its minor axis and its pressure (a normal distribution each, the spread shrunk toward the spread of both thumbs on that half). A tap's
 * evidence is the log odds of the right thumb over the left: the sum of the log likelihood ratios of the features the device reports.
 * Nothing leaves the phone; the model is rebuilt from the stored rounds when they change, no new stored data.
 */
class SideModel private constructor(
    /** angle bins per cell (thumb 0 right / 1 left) * 2 + half */
    private val hist: Array<DoubleArray>,
    /** mean and spread of the minor axis (key pitches) and the pressure per cell; NaN: too few values */
    private val mu: Array<DoubleArray>, private val sd: Array<DoubleArray>,
) {
    /** log odds right thumb : left thumb for a tap on [half] (0 left, 1 right); [minor] in key pitches, [pressure] as the device gives it, <= 0: not reported */
    fun logOdds(half: Int, theta: Double, thetaValid: Boolean, minor: Double, pressure: Double): Double {
        val r = half; val l = 2 + half
        var v = 0.0
        if (thetaValid) { val b = PostureLearned.bin(theta); v += ln(hist[r][b]) - ln(hist[l][b]) }
        if (minor > 0) v += gauss(minor, r, l, 0)
        if (pressure > 0) v += gauss(pressure, r, l, 1)
        return v
    }
    private fun gauss(x: Double, r: Int, l: Int, f: Int): Double {
        if (mu[r][f].isNaN() || mu[l][f].isNaN()) return 0.0
        val zr = (x - mu[r][f]) / sd[r][f]; val zl = (x - mu[l][f]) / sd[l][f]
        return -0.5 * zr * zr - ln(sd[r][f]) + 0.5 * zl * zl + ln(sd[l][f])
    }

    companion object {
        /** letter taps a thumb needs on each half before the model is used at all */
        const val MIN_CELL = 8
        private const val SHRINK = 10.0
        private const val MIN_SD = 0.03
        private const val POOL_SD_FLOOR = 0.05

        /**
         * From calibration taps of the right thumb ([thumb] 0) and the left thumb (1): [half] 0 left / 1 right, the angle [theta] (rad), [minor] (key
         * pitches) and [pressure] (<= 0: not reported). null when a thumb has fewer than [MIN_CELL] taps on a half.
         */
        fun build(thumb: IntArray, half: IntArray, theta: DoubleArray, minor: DoubleArray, pressure: DoubleArray): SideModel? {
            val n = thumb.size
            val hist = Array(4) { DoubleArray(PostureLearned.BINS) { 0.5 } }
            val cnt = IntArray(4)
            for (i in 0 until n) { val c = thumb[i] * 2 + half[i]; hist[c][PostureLearned.bin(theta[i])] += 1.0; cnt[c]++ }
            if (cnt.any { it < MIN_CELL }) return null
            for (c in 0 until 4) {
                val h = hist[c]; val s = h.clone()
                for (b in h.indices) h[b] = s[b] + 0.25 * (s[(b + 1) % s.size] + s[(b + s.size - 1) % s.size])
                val z = h.sum(); for (b in h.indices) h[b] /= z
            }
            val mu = Array(4) { DoubleArray(2) { Double.NaN } }; val sd = Array(4) { DoubleArray(2) { 1.0 } }
            for (hf in 0..1) for (f in 0..1) {
                val v = DoubleArray(n) { if (f == 0) minor[it] else pressure[it] }
                val all = (0 until n).filter { half[it] == hf && v[it] > 0 }.map { v[it] }
                if (all.size < 2 * 3) continue
                val m0 = all.average(); val s0 = max(sqrt(all.sumOf { (it - m0) * (it - m0) } / all.size), POOL_SD_FLOOR)
                for (t in 0..1) {
                    val xs = (0 until n).filter { thumb[it] == t && half[it] == hf && v[it] > 0 }.map { v[it] }
                    if (xs.size < 3) continue
                    val m = xs.average(); val vr = xs.sumOf { (it - m) * (it - m) } / xs.size
                    mu[t * 2 + hf][f] = m; sd[t * 2 + hf][f] = max(sqrt((xs.size * vr + SHRINK * s0 * s0) / (xs.size + SHRINK)), MIN_SD)
                }
            }
            return SideModel(hist, mu, sd)
        }
    }
}
