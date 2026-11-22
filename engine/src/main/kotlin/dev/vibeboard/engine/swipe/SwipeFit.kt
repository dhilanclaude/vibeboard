// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import kotlin.math.sqrt

/** A swipe the user kept: the trace and the word that was committed for it. */
class KeptSwipe(val trace: SwipeTrace, val word: String)

/**
 * Fits the likelihood part of [SwipeParams] to kept swipes (hard EM): align every swipe with the current parameters, re-estimate the offset,
 * shape, touch-down, lift-off and move parameters in closed form, choose the corner cut on a grid, repeat. With a [prior] the estimates are
 * shrunk toward it by n0 pseudo-swipes (per-user fitting from few swipes); per-key offsets are shrunk toward zero (or the prior's) by [keyN0]
 * observations of that key. The search parameters, corr and alpha are copied from the start parameters: they are tuned by decoding, not here.
 */
object SwipeFit {
    class Result(val params: SwipeParams, val used: Int, val meanLogLik: Double)

    fun fit(geometry: KeyboardGeometry, samples: List<KeptSwipe>, start: SwipeParams, prior: SwipeParams? = null, n0: Double = 20.0,
            keyN0: Double = 15.0, rounds: Int = 3, minTrans: Double = 0.03, kappaGrid: DoubleArray = doubleArrayOf(0.0, 0.1, 0.2, 0.3, 0.4, 0.5), fitKeys: Boolean = true): Result {
        var p = start.copy()
        val pre = samples.mapNotNull { s ->
            val k = SwipeKeys.pathKeys(s.word) ?: return@mapNotNull null
            if (k.size < 2) return@mapNotNull null
            val r = Resampled.of(s.trace, geometry.pitch, p.step, p.minPoints, p.maxPoints, p.minLength) ?: return@mapNotNull null
            Pair(r, k)
        }
        if (pre.isEmpty()) return Result(p, 0, 0.0)
        var meanLl = 0.0
        repeat(rounds) {
            // corner cut: the grid value with the best total likelihood at the current other parameters
            var bestK = p.kappa; var bestL = Double.NEGATIVE_INFINITY
            for (kap in kappaGrid) {
                val sc = SwipeScorer(SwipeKeys(geometry, p), p)
                var tot = 0.0
                for ((r, k) in pre) { val l = sc.logLik(r, k, null, kap); if (l.isFinite()) tot += l }
                if (tot > bestL) { bestL = tot; bestK = kap }
            }
            val q = p.copy(); q.kappa = bestK
            val sc = SwipeScorer(SwipeKeys(geometry, q), q)
            val st = AlignStats()
            var n = 0; var sRx = 0.0; var sRy = 0.0; var sRx2 = 0.0; var sRy2 = 0.0; var sInvW = 0.0
            var ssX = 0.0; var ssY = 0.0; var sw = 0.0; var start2 = 0.0; var stX = 0.0; var stY = 0.0; var sAl = 0.0; var sAl2 = 0.0; var sPe2 = 0.0; var ll = 0.0
            val tr = DoubleArray(4)
            val kx = DoubleArray(26); val ky = DoubleArray(26); val kn = DoubleArray(26)
            for ((r, k) in pre) {
                val l = sc.logLik(r, k, st)
                if (!l.isFinite()) continue
                n++; ll += l
                sRx += st.rbarX; sRy += st.rbarY; sRx2 += st.rbarX * st.rbarX; sRy2 += st.rbarY * st.rbarY; sInvW += 1 / st.w
                ssX += st.ssX; ssY += st.ssY; sw += st.w
                start2 += (st.startX * st.startX + st.startY * st.startY) / 2; stX += st.startX; stY += st.startY
                sAl += st.endAlong; sAl2 += st.endAlong * st.endAlong; sPe2 += st.endPerp * st.endPerp
                for (d in 0 until 4) tr[d] += st.trans[d].toDouble()
                for (v in 0 until st.nVia) {
                    // the via offsets are relative to the key position the scorer used (which includes the current key offsets)
                    val key = st.viaKey[v]; kx[key] += st.viaRx[v]; ky[key] += st.viaRy[v]; kn[key]++
                }
            }
            if (n == 0) return Result(p, 0, 0.0)
            meanLl = ll / n
            val vs = DoubleArray(2)
            vs[0] = ssX / sw; vs[1] = ssY / sw
            val muX = sRx / n; val muY = sRy / n
            val vbX = maxOf(0.0025, sRx2 / n - muX * muX - vs[0] * sInvW / n)
            val vbY = maxOf(0.0025, sRy2 / n - muY * muY - vs[1] * sInvW / n)
            val al = sAl / n
            val pr = prior
            fun shrink(est: Double, pv: Double) = if (pr == null) est else (n * est + n0 * pv) / (n + n0)
            q.muX = shrink(muX, pr?.muX ?: 0.0); q.muY = shrink(muY, pr?.muY ?: 0.0)
            q.sbX = sqrt(shrink(vbX, sq(pr?.sbX))); q.sbY = sqrt(shrink(vbY, sq(pr?.sbY)))
            q.sX = sqrt(shrink(maxOf(0.0025, vs[0]), sq(pr?.sX))); q.sY = sqrt(shrink(maxOf(0.0025, vs[1]), sq(pr?.sY)))
            val smx = stX / n; val smy = stY / n
            q.startMuX = shrink(smx, pr?.startMuX ?: 0.0); q.startMuY = shrink(smy, pr?.startMuY ?: 0.0)
            q.sStart = sqrt(shrink(maxOf(0.0025, start2 / n - (smx * smx + smy * smy) / 2), sq(pr?.sStart)))
            q.endShift = shrink(al, pr?.endShift ?: 0.0)
            q.sAlong = sqrt(shrink(maxOf(0.0025, sAl2 / n - al * al), sq(pr?.sAlong)))
            q.sPerp = sqrt(shrink(maxOf(0.0025, sPe2 / n), sq(pr?.sPerp)))
            if (pr != null) q.kappa = shrink(bestK, pr.kappa)
            val tsum = tr.sum() + 4 * 2.0
            // floored: hard EM drives rarely chosen moves toward zero, which would make the alignment rigid for other traces
            val raw = DoubleArray(4) { maxOf(minTrans, (tr[it] + 2.0) / tsum) }
            val newT = DoubleArray(4) { raw[it] / raw.sum() }
            q.trans = if (pr == null) newT else DoubleArray(4) { shrink(newT[it], pr.trans[it]) }
            if (fitKeys) for (s in 0 until 26) {
                // posterior mean of the key's offset: current offset + mean residual, shrunk toward the prior's (or zero) by keyN0 observations
                val base = pr?.keyDx?.get(s) ?: 0.0; val baseY = pr?.keyDy?.get(s) ?: 0.0
                val cx = p.keyDx[s] + (if (kn[s] > 0) kx[s] / kn[s] else 0.0); val cy = p.keyDy[s] + (if (kn[s] > 0) ky[s] / kn[s] else 0.0)
                q.keyDx[s] = (kn[s] * cx + keyN0 * base) / (kn[s] + keyN0); q.keyDy[s] = (kn[s] * cy + keyN0 * baseY) / (kn[s] + keyN0)
            }
            p = q
        }
        return Result(p, pre.size, meanLl)
    }

    private fun sq(v: Double?): Double = if (v == null) 0.0 else v * v
}
