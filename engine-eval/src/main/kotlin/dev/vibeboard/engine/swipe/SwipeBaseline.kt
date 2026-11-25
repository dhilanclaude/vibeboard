// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import kotlin.math.hypot

/**
 * Baseline: the method of a small open-source keyboard's glide typing, re-implemented. Candidates = words whose first and last keys are within
 * [radius] pitches of the trace's first and last points; trace and the word's key-center polyline are both resampled to 32 points at equal arc
 * length; score = -(mean distance between corresponding points, in pitches) + lambda * ln P_unigram(word). A geometric distance plus a hand-tuned
 * language bonus, not a probability. Thread-safe (no scratch state).
 */
class GlideBaseline(val lex: Lexicon, val geo: KeyboardGeometry, val radius: Double = 1.0) {
    private val pitch = geo.pitch
    private val kx = DoubleArray(26) { geo.byCode['a'.code + it]!!.cx / pitch }
    private val ky = DoubleArray(26) { geo.byCode['a'.code + it]!!.cy / pitch }
    private val path = arrayOfNulls<FloatArray>(lex.size)
    private val byPair: Array<IntArray>

    init {
        val lists = Array(26 * 26) { ArrayList<Int>() }
        for (i in 0 until lex.size) {
            val ks = SwipeKeys.pathKeys(lex.words[i]) ?: continue
            if (ks.size < 2) continue
            val xs = IntArray(ks.size) { Math.round(kx[ks[it]] * pitch * 16).toInt() }
            val ys = IntArray(ks.size) { Math.round(ky[ks[it]] * pitch * 16).toInt() }
            val r = Resampled.of(SwipeTrace(xs, ys, IntArray(ks.size)), pitch * 16, 1.0, N, N, 0.0, 0.0) ?: continue
            path[i] = FloatArray(2 * N) { if (it < N) r.x[it].toFloat() else r.y[it - N].toFloat() }
            lists[ks[0] * 26 + ks.last()] += i
        }
        byPair = Array(26 * 26) { lists[it].toIntArray() }
    }

    class Cands(val idx: IntArray, val dist: DoubleArray)

    fun candidates(t: SwipeTrace): Cands? {
        val r = Resampled.of(t, pitch, 1.0, N, N, 0.6, 0.0) ?: return null
        val sx = r.x[0]; val sy = r.y[0]; val ex = r.x[N - 1]; val ey = r.y[N - 1]
        val idx = ArrayList<Int>(); val ds = ArrayList<Double>()
        for (a in 0 until 26) {
            if (hypot(kx[a] - sx, ky[a] - sy) > radius) continue
            for (b in 0 until 26) {
                if (hypot(kx[b] - ex, ky[b] - ey) > radius) continue
                for (i in byPair[a * 26 + b]) {
                    val pth = path[i]!!
                    var d = 0.0
                    for (k in 0 until N) d += hypot(r.x[k] - pth[k], r.y[k] - pth[N + k])
                    idx += i; ds += d / N
                }
            }
        }
        return Cands(idx.toIntArray(), ds.toDoubleArray())
    }

    companion object { const val N = 32 }
}
