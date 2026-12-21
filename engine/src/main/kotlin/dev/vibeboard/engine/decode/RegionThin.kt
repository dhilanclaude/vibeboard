// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Thin parts of a label map (the tests of the decision function and the evaluation tools use it; nothing in the keyboard does): the cells of a region that no disk of a given width fits
 * around, in connected pieces. A sliver is such a piece that is long: the strip two nearly parallel borders leave, which [RegionCheck] does not see (it asks that each label
 * has one piece with a square of its own somewhere, however thin the rest of it is).
 */
object Thin {
    /** one thin piece: its [label], [area] and longest side [ext] (cells), center ([cx], [cy]) in cells and half of its greatest thickness [halfW] (cells) */
    class Piece(val label: Int, val area: Int, val ext: Int, val cx: Double, val cy: Double, val halfW: Double)

    private const val INF = 1e20

    /** squared Euclidean distance of every cell to the nearest seed cell (Felzenszwalb and Huttenlocher) */
    fun edt2(seed: BooleanArray, w: Int, h: Int): DoubleArray {
        val g = DoubleArray(w * h) { if (seed[it]) 0.0 else INF }
        val n = maxOf(w, h)
        val f = DoubleArray(n); val d = DoubleArray(n); val v = IntArray(n); val z = DoubleArray(n + 1)
        for (x in 0 until w) { for (y in 0 until h) f[y] = g[y * w + x]; dt1(f, h, d, v, z); for (y in 0 until h) g[y * w + x] = d[y] }
        for (y in 0 until h) { for (x in 0 until w) f[x] = g[y * w + x]; dt1(f, w, d, v, z); for (x in 0 until w) g[y * w + x] = d[x] }
        return g
    }

    private fun dt1(f: DoubleArray, n: Int, d: DoubleArray, v: IntArray, z: DoubleArray) {
        var k = 0; v[0] = 0; z[0] = -INF; z[1] = INF
        for (q in 1 until n) {
            var s = ((f[q] + q.toDouble() * q) - (f[v[k]] + v[k].toDouble() * v[k])) / (2.0 * q - 2.0 * v[k])
            while (s <= z[k]) { k--; s = ((f[q] + q.toDouble() * q) - (f[v[k]] + v[k].toDouble() * v[k])) / (2.0 * q - 2.0 * v[k]) }
            k++; v[k] = q; z[k] = s; z[k + 1] = INF
        }
        k = 0
        for (q in 0 until n) { while (z[k + 1] < q) k++; d[q] = (q - v[k]).toDouble() * (q - v[k]) + f[v[k]] }
    }

    /**
     * The greatest thickness of each region of [g] ([w] x [h]): label to the radius (cells) of the largest disk inside it (the distance of its cell farthest from a cell of another label or of
     * [outside]). A region whose radius is small is a sliver as a whole (the strip two borders leave of a key), whatever its length.
     */
    fun inradii(g: IntArray, w: Int, h: Int, outside: Int): Map<Int, Double> {
        val seed = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x; val l = g[p]
            if (l == outside) { seed[p] = true; continue }
            if ((x > 0 && g[p - 1] != l) || (x < w - 1 && g[p + 1] != l) || (y > 0 && g[p - w] != l) || (y < h - 1 && g[p + w] != l)) seed[p] = true
        }
        val d2 = edt2(seed, w, h)
        val best = HashMap<Int, Double>()
        for (p in 0 until w * h) { val l = g[p]; if (l != outside && d2[p] > (best[l] ?: -1.0)) best[l] = d2[p] }
        return best.mapValues { Math.sqrt(it.value) + 0.5 }
    }

    /**
     * The connected pieces (same label) of the cells of [g] ([w] x [h]) that no disk of radius [r] cells inside their region covers (an opening of the region), with a longest side of at
     * least [minExt] cells; [outside] is no region. Two cells of margin: the outermost cells of a region (a raster border) are never "thin".
     */
    fun pieces(g: IntArray, w: Int, h: Int, r: Double, minExt: Int, outside: Int): List<Piece> {
        val seed = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x; val l = g[p]
            if (l == outside) { seed[p] = true; continue }
            if ((x > 0 && g[p - 1] != l) || (x < w - 1 && g[p + 1] != l) || (y > 0 && g[p - w] != l) || (y < h - 1 && g[p + w] != l)) seed[p] = true
        }
        val d2 = edt2(seed, w, h)
        val core = BooleanArray(w * h) { g[it] != outside && d2[it] >= r * r }
        val e2 = edt2(core, w, h)
        val rm = r + 2.0
        val thin = BooleanArray(w * h) { g[it] != outside && e2[it] > rm * rm }
        val seen = BooleanArray(w * h); val stack = IntArray(w * h); val out = ArrayList<Piece>()
        for (p0 in 0 until w * h) {
            if (!thin[p0] || seen[p0]) continue
            val l = g[p0]; var sp = 0; stack[sp++] = p0; seen[p0] = true
            var area = 0; var x0 = w; var x1 = -1; var y0 = h; var y1 = -1; var sx = 0.0; var sy = 0.0; var md = 0.0
            while (sp > 0) {
                val p = stack[--sp]; val x = p % w; val y = p / w
                area++; sx += x; sy += y
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
                if (d2[p] > md) md = d2[p]
                if (x > 0 && thin[p - 1] && !seen[p - 1] && g[p - 1] == l) { seen[p - 1] = true; stack[sp++] = p - 1 }
                if (x < w - 1 && thin[p + 1] && !seen[p + 1] && g[p + 1] == l) { seen[p + 1] = true; stack[sp++] = p + 1 }
                if (y > 0 && thin[p - w] && !seen[p - w] && g[p - w] == l) { seen[p - w] = true; stack[sp++] = p - w }
                if (y < h - 1 && thin[p + w] && !seen[p + w] && g[p + w] == l) { seen[p + w] = true; stack[sp++] = p + w }
            }
            val ext = maxOf(x1 - x0 + 1, y1 - y0 + 1)
            if (ext >= minExt) out += Piece(l, area, ext, sx / area, sy / area, Math.sqrt(md))
        }
        return out
    }
}
