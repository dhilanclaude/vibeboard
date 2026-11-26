// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.hypot

/**
 * What the drawing of [RegionBorders] needs, without Android: a smooth curve through the vertices of a line, and the blend of two lines (motion).
 *
 * [curve]: a cubic Bezier through every vertex. The tangent at a vertex is the mean direction of its two segments (so points on a straight line give
 * exactly that straight line, and a gentle bend a smooth curve), except at a corner (the two segments turn by more than [CORNER_DEG]) where each
 * side keeps its own segment direction, so that a corner stays crisp. The handles are a third of the segment.
 */
object LineArt {
    const val CORNER_DEG = 35.0

    /** the Bezier through ([xs], [ys]) (first [n] vertices, shifted by [ox], [oy]): x0, y0, then per segment c1x, c1y, c2x, c2y, x, y; size 2 + 6 * (n - 1) */
    fun curve(xs: FloatArray, ys: FloatArray, n: Int, ox: Float = 0f, oy: Float = 0f): FloatArray {
        if (n < 2) return FloatArray(0)
        val out = FloatArray(2 + 6 * (n - 1))
        out[0] = xs[0] + ox; out[1] = ys[0] + oy
        val cosCorner = Math.cos(Math.toRadians(CORNER_DEG))
        // unit direction of segment i (i -> i + 1) and its length
        val ux = DoubleArray(n - 1); val uy = DoubleArray(n - 1); val ln = DoubleArray(n - 1)
        for (i in 0 until n - 1) {
            val dx = (xs[i + 1] - xs[i]).toDouble(); val dy = (ys[i + 1] - ys[i]).toDouble(); val l = hypot(dx, dy)
            ln[i] = l; if (l > 1e-9) { ux[i] = dx / l; uy[i] = dy / l } else if (i > 0) { ux[i] = ux[i - 1]; uy[i] = uy[i - 1] } else { ux[i] = 1.0 }
        }
        for (i in 0 until n - 1) {
            // outgoing tangent at i and incoming tangent at i + 1
            var ox1 = ux[i]; var oy1 = uy[i]; var ix = ux[i]; var iy = uy[i]
            if (i > 0 && ux[i - 1] * ux[i] + uy[i - 1] * uy[i] >= cosCorner) { val mx = ux[i - 1] + ux[i]; val my = uy[i - 1] + uy[i]; val m = hypot(mx, my); if (m > 1e-9) { ox1 = mx / m; oy1 = my / m } }
            if (i + 2 < n && ux[i] * ux[i + 1] + uy[i] * uy[i + 1] >= cosCorner) { val mx = ux[i] + ux[i + 1]; val my = uy[i] + uy[i + 1]; val m = hypot(mx, my); if (m > 1e-9) { ix = mx / m; iy = my / m } }
            val h = ln[i] / 3
            val k = 2 + 6 * i
            out[k] = (xs[i] + ox + ox1 * h).toFloat(); out[k + 1] = (ys[i] + oy + oy1 * h).toFloat()
            out[k + 2] = (xs[i + 1] + ox - ix * h).toFloat(); out[k + 3] = (ys[i + 1] + oy - iy * h).toFloat()
            out[k + 4] = xs[i + 1] + ox; out[k + 5] = ys[i + 1] + oy
        }
        return out
    }

    /** [m] points evenly spaced along the polyline (first [n] vertices): x0, y0, x1, y1, ... */
    fun resample(xs: FloatArray, ys: FloatArray, n: Int, m: Int): FloatArray {
        val out = FloatArray(2 * m)
        var total = 0.0
        for (i in 0 until n - 1) total += hypot((xs[i + 1] - xs[i]).toDouble(), (ys[i + 1] - ys[i]).toDouble())
        var seg = 0; var acc = 0.0
        for (k in 0 until m) {
            val target = if (m == 1) 0.0 else total * k / (m - 1)
            while (seg < n - 2 && acc + hypot((xs[seg + 1] - xs[seg]).toDouble(), (ys[seg + 1] - ys[seg]).toDouble()) < target) { acc += hypot((xs[seg + 1] - xs[seg]).toDouble(), (ys[seg + 1] - ys[seg]).toDouble()); seg++ }
            val l = hypot((xs[seg + 1] - xs[seg]).toDouble(), (ys[seg + 1] - ys[seg]).toDouble())
            val t = if (l < 1e-9) 0.0 else ((target - acc) / l).coerceIn(0.0, 1.0)
            out[2 * k] = (xs[seg] + (xs[seg + 1] - xs[seg]) * t).toFloat(); out[2 * k + 1] = (ys[seg] + (ys[seg + 1] - ys[seg]) * t).toFloat()
        }
        return out
    }

    /**
     * The mean distance between the ends of two lines, the second one taken in the better orientation; [flip] is set true in the result's second slot when
     * the second line must be reversed. Used to pair a line of the new state with the line of the old state it came from.
     */
    fun pairDistance(ax: FloatArray, ay: FloatArray, an: Int, bx: FloatArray, by: FloatArray, bn: Int): DoubleArray {
        val d0 = hypot((ax[0] - bx[0]).toDouble(), (ay[0] - by[0]).toDouble()) + hypot((ax[an - 1] - bx[bn - 1]).toDouble(), (ay[an - 1] - by[bn - 1]).toDouble())
        val d1 = hypot((ax[0] - bx[bn - 1]).toDouble(), (ay[0] - by[bn - 1]).toDouble()) + hypot((ax[an - 1] - bx[0]).toDouble(), (ay[an - 1] - by[0]).toDouble())
        return if (d0 <= d1) doubleArrayOf(d0 / 2, 0.0) else doubleArrayOf(d1 / 2, 1.0)
    }

    /**
     * The blend of the old state's lines [from] into the new state's [to] at [t] in 0..1 (labels a, b must match; lines pair by the nearest ends within
     * [MAX_PAIR] px; each pair is resampled to [SAMPLES] points and blended; a new line without an old one is drawn as it is, an old one without a new one is dropped).
     * Returns the vertex lists of the blended lines as (xs, ys) pairs of arrays.
     */
    fun blend(from: RegionBorders, to: RegionBorders, t: Float): List<Pair<FloatArray, FloatArray>> {
        val out = ArrayList<Pair<FloatArray, FloatArray>>(to.lines.size)
        val used = BooleanArray(from.lines.size)
        for (nl in to.lines) {
            var best = -1; var bd = MAX_PAIR; var flip = false
            for ((i, ol) in from.lines.withIndex()) {
                if (used[i] || ol.a != nl.a || ol.b != nl.b || ol.size < 2 || nl.size < 2) continue
                val r = pairDistance(nl.xs, nl.ys, nl.size, ol.xs, ol.ys, ol.size)
                if (r[0] < bd) { bd = r[0]; best = i; flip = r[1] > 0.5 }
            }
            if (best < 0) { out.add(Pair(nl.xs, nl.ys)); continue }
            used[best] = true
            val ol = from.lines[best]
            val ra = resample(nl.xs, nl.ys, nl.size, SAMPLES)
            var rb = resample(ol.xs, ol.ys, ol.size, SAMPLES)
            if (flip) { val c = FloatArray(rb.size); for (k in 0 until SAMPLES) { c[2 * k] = rb[2 * (SAMPLES - 1 - k)]; c[2 * k + 1] = rb[2 * (SAMPLES - 1 - k) + 1] }; rb = c }
            val bx = FloatArray(SAMPLES); val by = FloatArray(SAMPLES)
            for (k in 0 until SAMPLES) { bx[k] = rb[2 * k] + (ra[2 * k] - rb[2 * k]) * t; by[k] = rb[2 * k + 1] + (ra[2 * k + 1] - rb[2 * k + 1]) * t }
            // a line that did not move at all keeps its exact vertices (no resampling wobble on the straight ones)
            if (abs(t) >= 1f) out.add(Pair(nl.xs, nl.ys)) else out.add(Pair(bx, by))
        }
        return out
    }
    const val SAMPLES = 24
    const val MAX_PAIR = 60.0
}
