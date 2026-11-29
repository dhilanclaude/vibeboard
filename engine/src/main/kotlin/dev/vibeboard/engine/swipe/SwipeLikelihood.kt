// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln

/** Letter key centers in pitch units, moved by the per-key via offsets of the parameters. */
class SwipeKeys(val geometry: KeyboardGeometry, p: SwipeParams) {
    val pitch = geometry.pitch
    val x = DoubleArray(26)
    val y = DoubleArray(26)

    init {
        for (s in 0 until 26) {
            val k = geometry.byCode['a'.code + s] ?: error("the geometry has no key '${'a' + s}'")
            x[s] = k.cx / pitch + p.keyDx[s]; y[s] = k.cy / pitch + p.keyDy[s]
        }
    }

    fun dist(a: Int, b: Int) = hypot(x[a] - x[b], y[a] - y[b])

    companion object {
        /**
         * The keys a swipe of [word] passes through (0..25): apostrophes dropped and repeated letters collapsed, because neither can be drawn
         * (to/too, well/we'll get the same path and the language model chooses). Null if the word has other characters.
         */
        fun pathKeys(word: String): IntArray? {
            val out = IntArray(word.length); var n = 0
            for (ch in word) {
                val c = ch.lowercaseChar()
                if (c == '\'') continue
                if (c !in 'a'..'z') return null
                val s = c - 'a'
                if (n > 0 && out[n - 1] == s) continue
                out[n++] = s
            }
            return out.copyOf(n)
        }
    }
}

/** Discretised expected finger path of a word: points at about the trace's spacing; [via] = point index of each key's via-point. */
class WordPath {
    var n = 0; private set
    var px = DoubleArray(128); private set
    var py = DoubleArray(128); private set
    var via = IntArray(16); private set
    var nVia = 0; private set
    /** unit direction of the last segment (for the lift-off term) */
    var dirX = 1.0; private set
    var dirY = 0.0; private set
    private var vx = DoubleArray(16); private var vy = DoubleArray(16)

    private fun add(x: Double, y: Double) {
        if (n == px.size) { px = px.copyOf(n * 2); py = py.copyOf(n * 2) }
        px[n] = x; py[n] = y; n++
    }

    /** Via-points = key positions with interior corners pulled [kappa] of the way toward the chord of their neighbors; straight segments between. */
    fun build(keys: IntArray, k: SwipeKeys, kappa: Double, spacing: Double) {
        val m = keys.size
        if (vx.size < m) { vx = DoubleArray(m * 2); vy = DoubleArray(m * 2); via = IntArray(m * 2) }
        for (i in 0 until m) { vx[i] = k.x[keys[i]]; vy[i] = k.y[keys[i]] }
        n = 0; nVia = 0
        var prevX = vx[0]; var prevY = vy[0]
        add(prevX, prevY); via[nVia++] = 0
        for (i in 1 until m) {
            var cx = vx[i]; var cy = vy[i]
            if (i < m - 1 && kappa > 0) {
                val ax = vx[i - 1]; val ay = vy[i - 1]; val dx = vx[i + 1] - ax; val dy = vy[i + 1] - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 > 1e-9) (((cx - ax) * dx + (cy - ay) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
                cx += kappa * (ax + t * dx - cx); cy += kappa * (ay + t * dy - cy)
            }
            val len = hypot(cx - prevX, cy - prevY)
            val steps = maxOf(1, Math.round(len / spacing).toInt())
            for (s in 1..steps) { val f = s.toDouble() / steps; add(prevX + f * (cx - prevX), prevY + f * (cy - prevY)) }
            via[nVia++] = n - 1
            if (i == m - 1 && len > 1e-9) { dirX = (cx - prevX) / len; dirY = (cy - prevY) / len }
            prevX = cx; prevY = cy
        }
    }
}

/** What one alignment says about a (trace, word) pair: the statistics [SwipeFit] pools. */
class AlignStats {
    var rbarX = 0.0; var rbarY = 0.0
    /** weighted sums of squared deviations from the mean offset, and the total weight W */
    var ssX = 0.0; var ssY = 0.0; var w = 0.0
    var startX = 0.0; var startY = 0.0
    var endAlong = 0.0; var endPerp = 0.0
    val trans = IntArray(4)
    /** per via-point: key and deviation (minus the mean offset) of the trace point aligned to it */
    var viaKey = IntArray(16); var viaRx = DoubleArray(16); var viaRy = DoubleArray(16); var nVia = 0
    var logLik = 0.0
}

/**
 * log P(trace | word): a monotone alignment (Viterbi over path states; per resampled point: stay, advance 1, 2 or 3 states) of the resampled trace to
 * the word's expected path, then the exact Gaussian log-density of the aligned deviations under "trace = path + global offset b + local noise",
 * b integrated out (location term), the local deviations around b (shape term), plus touch-down and lift-off terms. Each point's terms are
 * weighted spacing / corr (tempered for the correlation of neighboring points). Not thread-safe (scratch buffers): one per thread.
 */
class SwipeScorer(val keys: SwipeKeys, val p: SwipeParams) {
    val path = WordPath()
    private var dp0 = DoubleArray(256); private var dp1 = DoubleArray(256)
    private var bp = ByteArray(1 shl 14)
    private var al = IntArray(128)

    /** -inf when the word cannot be aligned to the trace (its path needs more than three states per trace point). */
    fun logLik(r: Resampled, wordKeys: IntArray, stats: AlignStats? = null, kappa: Double = p.kappa): Double {
        if (wordKeys.size < 2) return Double.NEGATIVE_INFINITY
        path.build(wordKeys, keys, kappa, r.spacing)
        val n = r.n; val m = path.n
        if (m - 1 > 3 * (n - 1)) return Double.NEGATIVE_INFINITY
        val w = r.spacing / p.corr
        val k = p.speedScale(r.speed); val k2 = k * k
        val sx2 = p.sX * p.sX * k2; val sy2 = p.sY * p.sY * k2; val bx2 = p.sbX * p.sbX; val by2 = p.sbY * p.sbY
        if (!viterbi(r, p.muX, p.muY, sx2 + bx2, sy2 + by2, w)) return Double.NEGATIVE_INFINITY
        var rx = 0.0; var ry = 0.0
        for (i in 0 until n) { rx += r.x[i] - path.px[al[i]]; ry += r.y[i] - path.py[al[i]] }
        rx /= n; ry /= n
        val bigW = n * w
        if (p.iters >= 2) {
            // posterior mean of the global offset given the first alignment, then realign around it with the shape variance only
            val bx = (p.muX / bx2 + bigW * rx / sx2) / (1 / bx2 + bigW / sx2)
            val by = (p.muY / by2 + bigW * ry / sy2) / (1 / by2 + bigW / sy2)
            if (!viterbi(r, bx, by, sx2, sy2, w)) return Double.NEGATIVE_INFINITY
            rx = 0.0; ry = 0.0
            for (i in 0 until n) { rx += r.x[i] - path.px[al[i]]; ry += r.y[i] - path.py[al[i]] }
            rx /= n; ry /= n
        }
        var ssx = 0.0; var ssy = 0.0
        val tcount = IntArray(4)
        for (i in 0 until n) {
            val dx = r.x[i] - path.px[al[i]] - rx; val dy = r.y[i] - path.py[al[i]] - ry
            ssx += dx * dx; ssy += dy * dy
            if (i > 0) tcount[al[i] - al[i - 1]]++
        }
        ssx *= w; ssy *= w
        var ll = if (p.tailEps <= 0) shapeLoc(ssx, rx, p.muX, sx2, bx2, bigW) + shapeLoc(ssy, ry, p.muY, sy2, by2, bigW)
        else {
            // stray points: each deviation is Gaussian with probability 1 - tailEps, else uniform over the keyboard (TAIL_AREA)
            val e = p.tailEps; val u = e / SwipeParams.TAIL_AREA; var sh = 0.0
            for (i in 0 until n) {
                val dx = r.x[i] - path.px[al[i]] - rx; val dy = r.y[i] - path.py[al[i]] - ry
                sh += w * ln((1 - e) * exp(lnN(dx, 0.0, sx2) + lnN(dy, 0.0, sy2)) + u)
            }
            sh + locOnly(rx, p.muX, sx2, bx2, bigW) + locOnly(ry, p.muY, sy2, by2, bigW)
        }
        for (d in 0 until 4) ll += w * tcount[d] * ln(p.trans[d])
        val sxs = r.x[0] - path.px[0] - rx; val sys = r.y[0] - path.py[0] - ry
        val s2 = p.sStart * p.sStart * k2
        ll += endTerm(lnN(sxs, p.startMuX, s2) + lnN(sys, p.startMuY, s2))
        val ex = r.x[n - 1] - path.px[m - 1] - rx; val ey = r.y[n - 1] - path.py[m - 1] - ry
        val along = ex * path.dirX + ey * path.dirY; val perp = -ex * path.dirY + ey * path.dirX
        ll += endTerm(lnN(along, p.endShift, p.sAlong * p.sAlong * k2) + lnN(perp, 0.0, p.sPerp * p.sPerp * k2))
        if (stats != null) {
            stats.rbarX = rx; stats.rbarY = ry; stats.ssX = ssx; stats.ssY = ssy; stats.w = bigW
            stats.startX = sxs; stats.startY = sys; stats.endAlong = along; stats.endPerp = perp
            for (d in 0 until 4) stats.trans[d] = tcount[d]
            val nv = path.nVia
            if (stats.viaKey.size < nv) { stats.viaKey = IntArray(nv * 2); stats.viaRx = DoubleArray(nv * 2); stats.viaRy = DoubleArray(nv * 2) }
            var i = 0
            for (v in 0 until nv) {
                val st = path.via[v]
                while (i < n - 1 && al[i] < st) i++
                stats.viaKey[v] = wordKeys[v]
                stats.viaRx[v] = r.x[i] - path.px[st] - rx; stats.viaRy[v] = r.y[i] - path.py[st] - ry
            }
            stats.nVia = nv
            stats.logLik = ll
        }
        return ll
    }

    /** Alignment of every trace point to a path state; fills [al]. First and last points are tied to the first and last states. */
    private fun viterbi(r: Resampled, ox: Double, oy: Double, vx: Double, vy: Double, w: Double): Boolean {
        val n = r.n; val m = path.n
        if (dp0.size < m) { dp0 = DoubleArray(m * 2); dp1 = DoubleArray(m * 2) }
        if (bp.size < n * m) bp = ByteArray(n * m * 2)
        if (al.size < n) al = IntArray(n * 2)
        val tc0 = -w * ln(p.trans[0]); val tc1 = -w * ln(p.trans[1]); val tc2 = -w * ln(p.trans[2]); val tc3 = -w * ln(p.trans[3])
        val hx = w / (2 * vx); val hy = w / (2 * vy)
        val px = path.px; val py = path.py
        var prev = dp0; var cur = dp1
        val inf = Double.POSITIVE_INFINITY
        java.util.Arrays.fill(prev, 0, m, inf)
        run { val dx = r.x[0] - px[0] - ox; val dy = r.y[0] - py[0] - oy; prev[0] = hx * dx * dx + hy * dy * dy }
        for (i in 1 until n) {
            val tx = r.x[i] - ox; val ty = r.y[i] - oy
            // reachable states: at most 3 per step from 0, and the end must stay reachable
            val hi = minOf(m - 1, 3 * i); val lo = maxOf(0, m - 1 - 3 * (n - 1 - i))
            val row = i * m
            for (q in 0 until lo) cur[q] = inf
            for (q in lo..hi) {
                var best = prev[q] + tc0; var arg = 0
                if (q >= 1) { val v = prev[q - 1] + tc1; if (v < best) { best = v; arg = 1 } }
                if (q >= 2) { val v = prev[q - 2] + tc2; if (v < best) { best = v; arg = 2 } }
                if (q >= 3) { val v = prev[q - 3] + tc3; if (v < best) { best = v; arg = 3 } }
                if (best == inf) { cur[q] = inf; continue }
                val dx = tx - px[q]; val dy = ty - py[q]
                cur[q] = best + hx * dx * dx + hy * dy * dy
                bp[row + q] = arg.toByte()
            }
            for (q in hi + 1 until m) cur[q] = inf
            val t = prev; prev = cur; cur = t
        }
        if (prev[m - 1] == inf) return false
        var q = m - 1
        for (i in n - 1 downTo 0) { al[i] = q; if (i > 0) q -= bp[i * m + q].toInt() }
        return q == 0
    }

    companion object {
        private val LN2PI = ln(2 * PI)
        fun lnN(x: Double, mean: Double, v: Double): Double { val d = x - mean; return -d * d / (2 * v) - 0.5 * (LN2PI + ln(v)) }

        /**
         * One axis of the location-and-shape density: tempered Gaussian deviations ([ss] = weighted squared deviations from their weighted mean [rbar],
         * total weight [bigW]) with the global offset b ~ N(mu, vb) integrated out = shape part + location part N(rbar; mu, vb + vs / W).
         */
        fun shapeLoc(ss: Double, rbar: Double, mu: Double, vs: Double, vb: Double, bigW: Double): Double =
            -ss / (2 * vs) - 0.5 * bigW * (LN2PI + ln(vs)) + 0.5 * (LN2PI + ln(vs / bigW)) + lnN(rbar, mu, vb + vs / bigW)

        /** [shapeLoc] without its shape part (the sum of the per-point Gaussian terms), for the robust shape term */
        fun locOnly(rbar: Double, mu: Double, vs: Double, vb: Double, bigW: Double): Double = 0.5 * (LN2PI + ln(vs / bigW)) + lnN(rbar, mu, vb + vs / bigW)
    }

    /** a touch-down or lift-off log-density [g] (two axes) mixed with the stray density: ln((1 - endEps) exp(g) + endEps / TAIL_AREA) */
    private fun endTerm(g: Double): Double = if (p.endEps <= 0) g else ln((1 - p.endEps) * exp(g) + p.endEps / SwipeParams.TAIL_AREA)
}
