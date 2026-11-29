// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import kotlin.math.hypot

/**
 * One gesture as the keyboard records it (the batch input HeliBoard's PointerTracker hands to the suggestion pipeline as InputPointers):
 * x and y in keyboard-view px, times in ms, oldest first.
 */
class SwipeTrace(val xs: IntArray, val ys: IntArray, val times: IntArray) {
    init { require(xs.size == ys.size && xs.size == times.size) { "xs, ys and times differ in length" } }
    val size: Int get() = xs.size

    /** Length of the drawn path in px. */
    fun lengthPx(): Double {
        var l = 0.0
        for (i in 1 until size) l += hypot((xs[i] - xs[i - 1]).toDouble(), (ys[i] - ys[i - 1]).toDouble())
        return l
    }

    val durationMs: Int get() = if (size == 0) 0 else times[size - 1] - times[0]
}

/**
 * A trace resampled at equal arc length, in key-pitch units (x / pitch, y / pitch). Equal arc-length sampling removes the speed profile, so slowing
 * down at corners and speeding up on straight runs is never counted as error. [spacing] is the distance between consecutive points.
 * [speed] is the mean drawing speed of the original trace in pitches per second (0 = unknown: no times), for the speed-dependent tolerances.
 */
class Resampled(val x: DoubleArray, val y: DoubleArray, val spacing: Double, val length: Double, val speed: Double = 0.0) {
    val n: Int get() = x.size

    companion object {
        /**
         * [step]: wanted spacing in pitches; the point count is clamped to [minPoints]..[maxPoints] (the spacing grows for long traces).
         * Points closer than [dejitter] pitches to the last kept point are dropped first (sensor jitter would otherwise add length).
         * Null if the trace is shorter than [minLength] pitches: it never left its first key, so it is a tap, not a swipe.
         */
        fun of(t: SwipeTrace, pitch: Double, step: Double, minPoints: Int, maxPoints: Int, minLength: Double, dejitter: Double = 0.04): Resampled? {
            val n = t.size
            if (n < 2) return null
            val px = DoubleArray(n); val py = DoubleArray(n); var m = 0
            for (i in 0 until n) {
                val x = t.xs[i] / pitch; val y = t.ys[i] / pitch
                if (m > 0) {
                    val dx = x - px[m - 1]; val dy = y - py[m - 1]
                    if (dx * dx + dy * dy < dejitter * dejitter) {
                        if (i == n - 1 && m > 1) { px[m - 1] = x; py[m - 1] = y }   // keep the true lift-off point
                        continue
                    }
                }
                px[m] = x; py[m] = y; m++
            }
            if (m < 2) return null
            val cum = DoubleArray(m)
            for (i in 1 until m) cum[i] = cum[i - 1] + hypot(px[i] - px[i - 1], py[i] - py[i - 1])
            val len = cum[m - 1]
            if (len < minLength) return null
            val cnt = (Math.round(len / step).toInt() + 1).coerceIn(minPoints, maxPoints)
            val sp = len / (cnt - 1)
            val ox = DoubleArray(cnt); val oy = DoubleArray(cnt)
            var j = 0
            for (k in 0 until cnt) {
                val d = if (k == cnt - 1) len else k * sp
                while (j < m - 2 && cum[j + 1] < d) j++
                val seg = cum[j + 1] - cum[j]
                val f = if (seg > 0) ((d - cum[j]) / seg).coerceIn(0.0, 1.0) else 0.0
                ox[k] = px[j] + f * (px[j + 1] - px[j]); oy[k] = py[j] + f * (py[j + 1] - py[j])
            }
            val dur = t.durationMs
            return Resampled(ox, oy, sp, len, if (dur > 0) len / (dur / 1000.0) else 0.0)
        }
    }
}
