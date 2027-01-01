// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import java.util.Random
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.exp

/**
 * A simulated swiper. Deliberately NOT the decoder's model: the finger goes through noisy via-points on a smooth Catmull-Rom spline (not a
 * polyline), with minimum-jerk-like timing per segment (slower near the via-points, Fitts-like durations), sampled at a touch-screen rate with
 * timing and position jitter, integer pixels. Lengths in key pitches unless named px.
 */
class SimSwiper(
    /** mean and sd of the per-swipe global offset */
    var offMuX: Double = 0.0, var offMuY: Double = 0.08, var offSd: Double = 0.12,
    /** sd of each via-point around its key center (after the offset); the touch-down point gets [startSd] instead */
    var viaSd: Double = 0.15, var startSd: Double = 0.18,
    /** corner cut fraction, uniform in this range per swipe */
    var cutLo: Double = 0.05, var cutHi: Double = 0.35,
    /** lift-off: overshoot with this probability by U(lo, hi) pitches along the last direction; else undershoot with [underP] by U(0.1, 0.35) of the last segment */
    var overP: Double = 0.3, var overLo: Double = 0.1, var overHi: Double = 0.45, var underP: Double = 0.15,
    var jitterPx: Double = 1.5,
    var rateHz: Double = 120.0,
    /** per-segment duration = speed * (a + b log2(1 + length)); speed lognormal with sd [speedSd] */
    var segA: Double = 45.0, var segB: Double = 75.0, var speedSd: Double = 0.25,
    /** share of minimum-jerk timing in each segment (1 = the finger stops at every via-point, 0 = constant speed) */
    var jerk: Double = 0.5,
    var dwellMs: Double = 40.0,
) {
    /**
     * The most (pitches) a corner may be cut: a finger turns with a radius of a few tenths of a key, so the apex of a hairpin (a word that goes out and back
     * along the same line: did, wow) cannot be pulled a third of the way back to its start. Unlimited by default (the older simulations).
     */
    var cutMax = Double.MAX_VALUE

    /** Every noise magnitude multiplied by [f] (offset, via-points, corner cuts, overshoot, jitter). */
    fun scaled(f: Double) = SimSwiper(offMuX * f, offMuY * f, offSd * f, viaSd * f, startSd * f, cutLo * f, (cutHi * f).coerceAtMost(0.8), overP,
        overLo * f, overHi * f, underP, jitterPx * f, rateHz, segA, segB, speedSd, jerk, dwellMs).also { it.cutMax = cutMax * f }

    fun swipe(word: String, geo: KeyboardGeometry, rnd: Random): SwipeTrace? {
        val ks = SwipeKeys.pathKeys(word) ?: return null
        if (ks.size < 2) return null
        val p = geo.pitch; val m = ks.size
        val ox = offMuX + offSd * rnd.nextGaussian(); val oy = offMuY + offSd * rnd.nextGaussian()
        val kx = DoubleArray(m); val ky = DoubleArray(m)
        for (i in 0 until m) { val k = geo.byCode['a'.code + ks[i]]!!; kx[i] = k.cx / p + ox; ky[i] = k.cy / p + oy }
        val vx = DoubleArray(m); val vy = DoubleArray(m)
        for (i in 0 until m) { val s = if (i == 0) startSd else viaSd; vx[i] = kx[i] + s * rnd.nextGaussian(); vy[i] = ky[i] + s * rnd.nextGaussian() }
        val cut = cutLo + (cutHi - cutLo) * rnd.nextDouble()
        val cx = vx.copyOf(); val cy = vy.copyOf()
        for (i in 1 until m - 1) {
            val ax = vx[i - 1]; val ay = vy[i - 1]; val dx = vx[i + 1] - ax; val dy = vy[i + 1] - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 > 1e-9) (((vx[i] - ax) * dx + (vy[i] - ay) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            var mx = cut * (ax + t * dx - vx[i]); var my = cut * (ay + t * dy - vy[i])
            val ml = hypot(mx, my)
            if (ml > cutMax) { mx *= cutMax / ml; my *= cutMax / ml }
            cx[i] += mx; cy[i] += my
        }
        // lift-off
        val lx = cx[m - 1] - cx[m - 2]; val ly = cy[m - 1] - cy[m - 2]; val ll = hypot(lx, ly).coerceAtLeast(1e-6)
        val u = rnd.nextDouble()
        if (u < overP) { val e = overLo + (overHi - overLo) * rnd.nextDouble(); cx[m - 1] += e * lx / ll; cy[m - 1] += e * ly / ll }
        else if (u < overP + underP) { val e = (0.1 + 0.25 * rnd.nextDouble()) * ll; cx[m - 1] -= e * lx / ll; cy[m - 1] -= e * ly / ll }
        // timing
        val speed = exp(speedSd * rnd.nextGaussian())
        val dt = 1000.0 / rateHz
        val xs = ArrayList<Int>(); val ys = ArrayList<Int>(); val ts = ArrayList<Int>()
        var time = 0.0
        fun emit(x: Double, y: Double) {
            xs += Math.round(x * p + jitterPx * rnd.nextGaussian()).toInt().coerceIn(0, geo.widthPx.toInt() - 1)
            ys += Math.round(y * p + jitterPx * rnd.nextGaussian()).toInt().coerceIn(0, 714)
            ts += Math.round(time + 0.6 * rnd.nextGaussian()).toInt().coerceAtLeast(if (ts.isEmpty()) 0 else ts.last())
            time += dt
        }
        var dwell = 0.0
        while (dwell < dwellMs * speed) { emit(cx[0], cy[0]); dwell += dt }
        for (j in 0 until m - 1) {
            val len = hypot(cx[j + 1] - cx[j], cy[j + 1] - cy[j])
            val dur = speed * (segA + segB * ln(1 + len) / ln(2.0))
            val steps = maxOf(1, Math.round(dur / dt).toInt())
            val p0x = cx[maxOf(0, j - 1)]; val p0y = cy[maxOf(0, j - 1)]; val p3x = cx[minOf(m - 1, j + 2)]; val p3y = cy[minOf(m - 1, j + 2)]
            for (s in 1..steps) {
                val f = s.toDouble() / steps
                val tau = jerk * (10 * f * f * f - 15 * f * f * f * f + 6 * f * f * f * f * f) + (1 - jerk) * f
                emit(cr(p0x, cx[j], cx[j + 1], p3x, tau), cr(p0y, cy[j], cy[j + 1], p3y, tau))
            }
        }
        return SwipeTrace(xs.toIntArray(), ys.toIntArray(), ts.toIntArray())
    }

    private fun cr(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double =
        0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t)
}
