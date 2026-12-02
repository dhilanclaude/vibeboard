// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The outline of every moving key's region as a closed shape ("Key borders" with moving key targets, docs/engine-decoder.md "Key borders follow the key
 * shapes"), built from the lines [RegionBorders] already traced and nothing else: no further call of the decision function.
 *
 * For each label that [movers] accepts: its lines are chained at their end points (the traced junctions coincide to within a pixel) into closed loops; a
 * chain that is open (the key touches the edge of the view) is closed along the edge of the view by the shorter way round, corners included; the loop is
 * clipped to [bounds] (the keyboard's own area), thinned, then ERODED by the gap the theme leaves between keys (the key of the printed layout is its
 * cell eroded the same way, so a static region comes out as the printed key) and its corners are rounded to the theme's radius, shortened where the
 * region is small. The result is a polygon of straight pieces (rounded corners flattened) in view pixels, ready for one Path per key.
 *
 * Gap: the printed keys leave half the horizontal gap at the left and the right of their cell and the whole vertical gap at the bottom ([Look.insetX],
 * [Look.insetBottom]); an edge whose inner normal is n moves in by insetX * |nx| + insetBottom * max(0, -ny), so a slanted border between two keys leaves
 * the same kind of gap as a printed one, and a region that is exactly a printed cell gives exactly the printed key.
 */
object KeyOutlines {
    /**
     * [insetX] px at the left and at the right, [insetBottom] px at the bottom (the top has none), [radius] px of the theme's key corners; a region smaller than
     * [minArea] px squared (a key squeezed to a sliver) is no key: it gets no shape (like a key with no region at all)
     */
    class Look(val insetX: Float, val insetBottom: Float, val radius: Float, val minArea: Float = 60f)

    /**
     * One closed shape of one label: vertices [xs], [ys] (view px, not repeating the first), its area, its centroid ([cx], [cy]) and the point inside it
     * farthest from its border, pulled towards the centroid ([px], [py]: where a label sits), and its bounding box.
     */
    class Outline(val label: Int, val xs: FloatArray, val ys: FloatArray, val area: Float, val cx: Float, val cy: Float, val px: Float, val py: Float,
                  val left: Float, val top: Float, val right: Float, val bottom: Float,
                  /** a hole in a larger outline of the same key (another key's island lies in it): fill both with the even-odd rule */
                  val hole: Boolean = false) {
        val size: Int get() = xs.size
        /** whether (x, y) is inside the shape */
        fun contains(x: Float, y: Float): Boolean {
            var inside = false
            var j = size - 1
            for (i in 0 until size) {
                if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) inside = !inside
                j = i
            }
            return inside
        }
    }

    /** [outlines]: every closed shape; [failed]: labels that had borders but no shape could be made of them (the caller draws those keys as they are) */
    class Result(val outlines: List<Outline>, val failed: Set<Int>)

    /**
     * The label of a pixel for the outlines: the keys that never change ([movers] false) keep their printed cell whatever the decision says, and the movers
     * share the rest: [stock] is the label of the printed cell, [decided] the decision function's. A decision for a fixed key on a mover's cell stays with the mover.
     */
    /** [partition] with the option "Key targets over function keys": a function key ([gives]) gives a pixel to the mover the decision gives it to */
    @JvmStatic fun partition(stock: Int, decided: Int, movers: (Int) -> Boolean, gives: (Int) -> Boolean): Int =
        if (gives(stock) && movers(decided)) decided else partition(stock, decided, movers)
    @JvmStatic fun partition(stock: Int, decided: Int, movers: (Int) -> Boolean): Int = if (!movers(stock)) stock else if (movers(decided)) decided else stock

    /** chain end points closer than this (px) are one junction */
    internal const val JOIN = 3.0
    /** an end point this close to the edge of the view lies on it */
    internal const val EDGE = 3.5
    /** corners turning less than this (radians) are smooth: left as the traced curve */
    private const val SMOOTH = 0.30
    /** a loop smaller than this (px squared) is not a key */
    private const val MIN_AREA = 60.0

    private class Pts {
        var x = DoubleArray(32); var y = DoubleArray(32); var n = 0
        fun add(px: Double, py: Double) { if (n == x.size) { x = x.copyOf(n * 2); y = y.copyOf(n * 2) }; x[n] = px; y[n] = py; n++ }
        fun addLine(l: RegionBorders.Line, reverse: Boolean, skipFirst: Boolean) {
            val m = l.size
            for (k in (if (skipFirst) 1 else 0) until m) { val i = if (reverse) m - 1 - k else k; add(l.xs[i] + 0.5, l.ys[i] + 0.5) }   // trace coordinates are pixel centers
        }
        fun ex() = x[n - 1]; fun ey() = y[n - 1]
        fun reverse() { for (i in 0 until n / 2) { val j = n - 1 - i; var t = x[i]; x[i] = x[j]; x[j] = t; t = y[i]; y[i] = y[j]; y[j] = t } }
    }

    /**
     * The outlines of every label [movers] accepts that has borders in [b]. [bounds]: left, top, right, bottom of the keyboard in view px; the view is
     * (0, 0)-(b.w, b.h).
     */
    fun build(b: RegionBorders, movers: (Int) -> Boolean, bounds: FloatArray, look: Look): Result {
        val byLabel = HashMap<Int, ArrayList<RegionBorders.Line>>()
        for (l in b.lines) {
            if (movers(l.a)) byLabel.getOrPut(l.a) { ArrayList() }.add(l)
            if (movers(l.b)) byLabel.getOrPut(l.b) { ArrayList() }.add(l)
        }
        val out = ArrayList<Outline>(); val failed = HashSet<Int>()
        val keys = byLabel.keys.sorted()
        for (label in keys) {
            val loops = try { loopsOf(byLabel[label]!!, b.w.toDouble(), b.h.toDouble()) } catch (_: Throwable) { emptyList() }
            val made = try { shapes(label, loops, bounds, look) } catch (_: Throwable) { null }
            if (made == null) { failed.add(label); continue }
            out.addAll(made)
            // a region that came to nothing (too small, thinner than the gap) leaves the key without a shape; no loop at all, or an exception, is a failure of the borders
            if (made.isEmpty() && loops.isEmpty()) failed.add(label)
        }
        // loops too small to be a key are not outlines, and a label left only with those is a label without region: the caller has the lines (labels() of b) to tell
        return Result(out, failed)
    }

    /**
     * The regions exactly as the traced lines draw them, for the "Light up keys while pressed" highlight: the same chaining of [b]'s lines into closed loops, clipped to
     * [bounds] and thinned like [build], but NOT eroded by the gap between keys and NOT rounded: the loop of a label is the boundary of its region as the lines show it
     * (a region and the printed cell tile the keyboard). Fill all outlines of a label with the even-odd rule (an island of another key is a hole). No further call of the
     * decision function.
     */
    fun buildFlat(b: RegionBorders, movers: (Int) -> Boolean, bounds: FloatArray, radius: Double = 0.0): Result {
        val byLabel = HashMap<Int, ArrayList<RegionBorders.Line>>()
        for (l in b.lines) {
            if (movers(l.a)) byLabel.getOrPut(l.a) { ArrayList() }.add(l)
            if (movers(l.b)) byLabel.getOrPut(l.b) { ArrayList() }.add(l)
        }
        val out = ArrayList<Outline>(); val failed = HashSet<Int>()
        for (label in byLabel.keys.sorted()) {
            val loops = try { loopsOf(byLabel[label]!!, b.w.toDouble(), b.h.toDouble()) } catch (_: Throwable) { emptyList() }
            val made = try { flatShapes(label, loops, bounds, radius) } catch (_: Throwable) { null }
            if (made == null || (made.isEmpty() && loops.isEmpty())) { failed.add(label); continue }
            out.addAll(made)
        }
        return Result(out, failed)
    }

    /**
     * [radius] > 0 rounds the corners that point outwards of each outer loop (the loops that run the way the largest one does; the others are holes, left as they are) by
     * about [radius] px, shortened where an edge is short, so the rounded shape lies inside the region and a thin region stays visible.
     */
    private fun flatShapes(label: Int, polys: List<Pts>, bounds: FloatArray, radius: Double): List<Outline> {
        val out = ArrayList<Outline>()
        val loops = ArrayList<Triple<DoubleArray, DoubleArray, Double>>()
        for (p in polys) {
            if (p.n < 3) continue
            val (cx, cy) = clipRect(p.x, p.y, p.n, bounds[0].toDouble(), bounds[1].toDouble(), bounds[2].toDouble(), bounds[3].toDouble())
            if (cx.size < 3) continue
            val (sx, sy) = simplify(cx, cy, 0.35)
            if (sx.size < 3) continue
            val a = signedArea(sx, sy, sx.size)
            if (abs(a) < MIN_AREA / 4) continue
            loops.add(Triple(sx, sy, a))
        }
        val outerSign = loops.maxByOrNull { abs(it.third) }?.third ?: 0.0
        for ((ox, oy, a0) in loops) {
            var sx = ox; var sy = oy
            if (radius > 0.0 && a0 * outerSign > 0) {
                val (rx, ry) = round(sx, sy, radius, outerSign)
                for (i in rx.indices) { rx[i] = rx[i].coerceIn(bounds[0].toDouble(), bounds[2].toDouble()); ry[i] = ry[i].coerceIn(bounds[1].toDouble(), bounds[3].toDouble()) }
                if (rx.size >= 3) { sx = rx; sy = ry }
            }
            val n = sx.size
            val area = signedArea(sx, sy, n)
            if (abs(area) < MIN_AREA / 4) continue
            var gx = 0.0; var gy = 0.0
            for (i in 0 until n) { val j = (i + 1) % n; val c = sx[i] * sy[j] - sx[j] * sy[i]; gx += (sx[i] + sx[j]) * c; gy += (sy[i] + sy[j]) * c }
            gx /= 6 * area; gy /= 6 * area
            var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var rr = -Double.MAX_VALUE; var bb = -Double.MAX_VALUE
            for (i in 0 until n) { l = min(l, sx[i]); rr = max(rr, sx[i]); t = min(t, sy[i]); bb = max(bb, sy[i]) }
            out.add(Outline(label, FloatArray(n) { sx[it].toFloat() }, FloatArray(n) { sy[it].toFloat() }, abs(area).toFloat(), gx.toFloat(), gy.toFloat(), gx.toFloat(), gy.toFloat(),
                l.toFloat(), t.toFloat(), rr.toFloat(), bb.toFloat(), false))
        }
        return out
    }

    // ---- chaining

    private fun dist(ax: Double, ay: Double, bx: Double, by: Double) = hypot(ax - bx, ay - by)

    /** the closed loops (as polygons, view px) of one label's lines */
    private fun loopsOf(lines: List<RegionBorders.Line>, w: Double, h: Double): List<Pts> {
        val unused = ArrayList(lines)
        val closed = ArrayList<Pts>(); val open = ArrayList<Pts>()
        while (unused.isNotEmpty()) {
            val l0 = unused.removeAt(0)
            val c = Pts(); c.addLine(l0, false, false)
            var flipped = false
            while (true) {
                if (c.n >= 3 && dist(c.ex(), c.ey(), c.x[0], c.y[0]) <= JOIN) { closed.add(c); break }
                var best = -1; var bd = JOIN; var rev = false
                for (i in unused.indices) {
                    val l = unused[i]; val m = l.size
                    val d0 = dist(c.ex(), c.ey(), l.xs[0] + 0.5, l.ys[0] + 0.5); val d1 = dist(c.ex(), c.ey(), l.xs[m - 1] + 0.5, l.ys[m - 1] + 0.5)
                    if (d0 <= bd) { bd = d0; best = i; rev = false }
                    if (d1 < bd) { bd = d1; best = i; rev = true }
                }
                if (best < 0) {
                    // nothing more at this end: the other end may still continue (the first line was a piece in the middle of the loop)
                    if (!flipped) { flipped = true; c.reverse(); continue }
                    open.add(c); break
                }
                val l = unused.removeAt(best)
                c.addLine(l, rev, true)
            }
        }
        // an open chain whose two ends are both off the edge of the view is a ring the trace did not quite close (an island of another key inside this key's region): closed
        // by a straight piece if its ends are near each other
        val it = open.iterator()
        while (it.hasNext()) {
            val c = it.next()
            val s0 = perimeter(c.x[0], c.y[0], w, h); val s1 = perimeter(c.ex(), c.ey(), w, h)
            if (s0 >= 0 || s1 >= 0) continue
            var len = 0.0; for (k in 1 until c.n) len += dist(c.x[k], c.y[k], c.x[k - 1], c.y[k - 1])
            if (c.n >= 3 && dist(c.x[0], c.y[0], c.ex(), c.ey()) <= max(40.0, 0.3 * len)) { closed.add(c); it.remove() }
        }
        if (open.isNotEmpty()) {
            // join the open chains along the edge of the view into one loop (a key at the edge of the keyboard), then close it
            val cur = open.removeAt(0)
            while (open.isNotEmpty()) {
                var bj = 0; var bd = Double.MAX_VALUE; var bRev = false
                for (j in open.indices) {
                    val d0 = gapLength(cur.ex(), cur.ey(), open[j].x[0], open[j].y[0], w, h)
                    val d1 = gapLength(cur.ex(), cur.ey(), open[j].ex(), open[j].ey(), w, h)
                    if (d0 < bd) { bd = d0; bj = j; bRev = false }
                    if (d1 < bd) { bd = d1; bj = j; bRev = true }
                }
                val nx = open.removeAt(bj)
                if (bRev) nx.reverse()
                walk(cur, cur.ex(), cur.ey(), nx.x[0], nx.y[0], w, h)
                for (k in 0 until nx.n) cur.add(nx.x[k], nx.y[k])
            }
            walk(cur, cur.ex(), cur.ey(), cur.x[0], cur.y[0], w, h)
            closed.add(cur)
        }
        return closed
    }

    /** where on the edge of the view a point lies, as a distance along it clockwise from (0, 0); -1 if it is not on the edge */
    private fun perimeter(px: Double, py: Double, w: Double, h: Double): Double {
        val dl = px; val dr = w - px; val dt = py; val db = h - py
        val m = minOf(minOf(dl, dr), minOf(dt, db))
        if (m > EDGE) return -1.0
        return when (m) {
            dt -> px.coerceIn(0.0, w)
            dr -> w + py.coerceIn(0.0, h)
            db -> w + h + (w - px).coerceIn(0.0, w)
            else -> 2 * w + h + (h - py).coerceIn(0.0, h)
        }
    }

    private fun pointAt(s: Double, w: Double, h: Double): DoubleArray = when {
        s < w -> doubleArrayOf(s, 0.0)
        s < w + h -> doubleArrayOf(w, s - w)
        s < 2 * w + h -> doubleArrayOf(w - (s - w - h), h)
        else -> doubleArrayOf(0.0, h - (s - 2 * w - h))
    }

    /** the length of the way from one point to another round the edge of the view (shorter way), or the straight distance if either is off the edge */
    private fun gapLength(ax: Double, ay: Double, bx: Double, by: Double, w: Double, h: Double): Double {
        val sa = perimeter(ax, ay, w, h); val sb = perimeter(bx, by, w, h)
        if (sa < 0 || sb < 0) return dist(ax, ay, bx, by) + 1e6    // off the edge: only as a last resort
        val per = 2 * (w + h); val d = abs(sa - sb)
        return min(d, per - d)
    }

    /** appends the way round the edge of the view from a to b (shorter way, corners between; the end points snapped onto the edge); straight if off the edge */
    private fun walk(c: Pts, ax: Double, ay: Double, bx: Double, by: Double, w: Double, h: Double) {
        val sa = perimeter(ax, ay, w, h); val sb = perimeter(bx, by, w, h)
        if (sa < 0 || sb < 0) return          // not on the edge: the closing is the straight line between the two points
        val per = 2 * (w + h)
        val pa = pointAt(sa, w, h); val pb = pointAt(sb, w, h)
        c.x[c.n - 1] = pa[0]; c.y[c.n - 1] = pa[1]            // snap the end of the chain onto the edge
        val fwd = ((sb - sa) % per + per) % per
        val up = fwd <= per - fwd
        val corners = doubleArrayOf(0.0, w, w + h, 2 * w + h)
        if (up) { for (cs in corners) { val d = ((cs - sa) % per + per) % per; if (d > 0 && d < fwd) { val p = pointAt(cs, w, h); c.add(p[0], p[1]) } } }
        else { val back = per - fwd; val order = corners.sortedBy { ((sa - it) % per + per) % per }; for (cs in order) { val d = ((sa - cs) % per + per) % per; if (d > 0 && d < back) { val p = pointAt(cs, w, h); c.add(p[0], p[1]) } } }
        c.add(pb[0], pb[1])
    }

    // ---- from a loop to a shape

    private fun signedArea(x: DoubleArray, y: DoubleArray, n: Int): Double {
        var a = 0.0
        for (i in 0 until n) { val j = (i + 1) % n; a += x[i] * y[j] - x[j] * y[i] }
        return a / 2
    }

    /** Sutherland-Hodgman against the rectangle: the polygon inside it */
    internal fun clipRect(x: DoubleArray, y: DoubleArray, n: Int, l: Double, t: Double, r: Double, b: Double): Pair<DoubleArray, DoubleArray> {
        var px = x.copyOf(n); var py = y.copyOf(n)
        for (side in 0 until 4) {
            val m = px.size
            if (m == 0) break
            val nx = ArrayList<Double>(); val ny = ArrayList<Double>()
            fun inside(i: Int) = when (side) { 0 -> px[i] >= l; 1 -> px[i] <= r; 2 -> py[i] >= t; else -> py[i] <= b }
            fun cross(i: Int, j: Int) {
                val dx = px[j] - px[i]; val dy = py[j] - py[i]
                when (side) {
                    0 -> { val k = (l - px[i]) / dx; nx.add(l); ny.add(py[i] + k * dy) }
                    1 -> { val k = (r - px[i]) / dx; nx.add(r); ny.add(py[i] + k * dy) }
                    2 -> { val k = (t - py[i]) / dy; nx.add(px[i] + k * dx); ny.add(t) }
                    else -> { val k = (b - py[i]) / dy; nx.add(px[i] + k * dx); ny.add(b) }
                }
            }
            for (i in 0 until m) {
                val j = (i + 1) % m
                val ia = inside(i); val ib = inside(j)
                if (ia && ib) { nx.add(px[j]); ny.add(py[j]) }
                else if (ia && !ib) cross(i, j)
                else if (!ia && ib) { cross(i, j); nx.add(px[j]); ny.add(py[j]) }
            }
            px = nx.toDoubleArray(); py = ny.toDoubleArray()
        }
        return Pair(px, py)
    }

    /** removes repeated points and (Douglas-Peucker) vertices within [tol] px of the chord of their neighbors; the loop is closed implicitly */
    internal fun simplify(x: DoubleArray, y: DoubleArray, tol: Double): Pair<DoubleArray, DoubleArray> {
        // drop repeats
        val rx = ArrayList<Double>(); val ry = ArrayList<Double>()
        for (i in x.indices) if (rx.isEmpty() || dist(x[i], y[i], rx.last(), ry.last()) > 0.4) { rx.add(x[i]); ry.add(y[i]) }
        while (rx.size > 1 && dist(rx.first(), ry.first(), rx.last(), ry.last()) <= 0.4) { rx.removeAt(rx.size - 1); ry.removeAt(ry.size - 1) }
        val n = rx.size
        if (n < 4) return Pair(rx.toDoubleArray(), ry.toDoubleArray())
        // split at the point farthest from the first
        var far = 1; var fd = -1.0
        for (i in 1 until n) { val d = dist(rx[0], ry[0], rx[i], ry[i]); if (d > fd) { fd = d; far = i } }
        val keep = BooleanArray(n); keep[0] = true; keep[far] = true
        fun dp(from: Int, to: Int) {   // indices on the cyclic sequence, from < to as positions along the walk
            val stack = ArrayList<IntArray>(); stack.add(intArrayOf(from, to))
            while (stack.isNotEmpty()) {
                val s = stack.removeAt(stack.size - 1)
                var worst = -1; var wd = tol
                val ax = rx[s[0] % n]; val ay = ry[s[0] % n]; val bx = rx[s[1] % n]; val by = ry[s[1] % n]
                for (i in s[0] + 1 until s[1]) {
                    val d = RegionBorders.segDist2(rx[i % n], ry[i % n], ax, ay, bx, by).let { sqrt(it) }
                    if (d > wd) { wd = d; worst = i }
                }
                if (worst >= 0) { keep[worst % n] = true; stack.add(intArrayOf(s[0], worst)); stack.add(intArrayOf(worst, s[1])) }
            }
        }
        dp(0, far); dp(far, n)
        val ox = ArrayList<Double>(); val oy = ArrayList<Double>()
        for (i in 0 until n) if (keep[i]) { ox.add(rx[i]); oy.add(ry[i]) }
        return Pair(ox.toDoubleArray(), oy.toDoubleArray())
    }

    /** the loop with its corners (turning more than [SMOOTH]) rounded to radius [r], as far as the pieces on each side allow: flattened points */
    internal fun round(x: DoubleArray, y: DoubleArray, r: Double, convexSign: Double = 0.0): Pair<DoubleArray, DoubleArray> {
        val n = x.size
        if (n < 3 || r <= 0.0) return Pair(x, y)
        val tx = DoubleArray(n); val ty = DoubleArray(n); val len = DoubleArray(n)      // the edge from i to i + 1
        for (i in 0 until n) { val j = (i + 1) % n; val dx = x[j] - x[i]; val dy = y[j] - y[i]; val l = hypot(dx, dy).let { if (it < 1e-9) 1e-9 else it }; len[i] = l; tx[i] = dx / l; ty[i] = dy / l }
        val turn = DoubleArray(n)    // the exterior angle at vertex i
        val turnSign = DoubleArray(n)    // + where the loop turns the way its signed area runs (a convex corner of a loop with convexSign > 0)
        for (i in 0 until n) { val p = (i + n - 1) % n; val cr = tx[p] * ty[i] - ty[p] * tx[i]; turnSign[i] = cr; turn[i] = abs(atan2(cr, tx[p] * tx[i] + ty[p] * ty[i])) }
        // convexSign != 0: only the corners that point outwards are rounded (a rounded reflex corner would reach out of the shape)
        val corner = (0 until n).filter { turn[it] > SMOOTH && (convexSign == 0.0 || turnSign[it] * convexSign > 0) }
        if (corner.isEmpty()) return Pair(x, y)
        // arc length from a corner to the next
        val cum = DoubleArray(n + 1); for (i in 0 until n) cum[i + 1] = cum[i] + len[i]
        val total = cum[n]
        fun along(from: Int, to: Int): Double = if (to > from) cum[to] - cum[from] else cum[n] - cum[from] + cum[to]
        val cut = DoubleArray(n)    // the distance the arc of corner i starts and ends from the vertex
        for ((k, c) in corner.withIndex()) {
            val prev = corner[(k + corner.size - 1) % corner.size]; val next = corner[(k + 1) % corner.size]
            val dp = if (corner.size == 1) total else along(prev, c); val dn = if (corner.size == 1) total else along(c, next)
            cut[c] = min(r * tan(min(turn[c], 3.0) / 2), min(0.5 * dp, 0.5 * dn))
        }
        // a point at arc length s beyond vertex i (s may pass vertices: walks the loop; negative: backwards)
        fun walkTo(i: Int, s: Double, out: DoubleArray) {
            var v = i; var rest = s
            if (rest >= 0) { while (rest > len[v]) { rest -= len[v]; v = (v + 1) % n }; out[0] = x[v] + tx[v] * rest; out[1] = y[v] + ty[v] * rest }
            else { var e = (i + n - 1) % n; rest = -rest; while (rest > len[e]) { rest -= len[e]; e = (e + n - 1) % n }; out[0] = x[(e + 1) % n] - tx[e] * rest; out[1] = y[(e + 1) % n] - ty[e] * rest }
        }
        val ox = ArrayList<Double>(); val oy = ArrayList<Double>()
        val a = DoubleArray(2); val b = DoubleArray(2)
        for ((k, c) in corner.withIndex()) {
            walkTo(c, -cut[c], a); walkTo(c, cut[c], b)
            val steps = max(3, min(8, ceil(turn[c] / 0.25).toInt()))
            for (s in 0..steps) {
                val u = s.toDouble() / steps; val v = 1 - u
                ox.add(v * v * a[0] + 2 * u * v * x[c] + u * u * b[0]); oy.add(v * v * a[1] + 2 * u * v * y[c] + u * u * b[1])
            }
            // the smooth vertices between this corner and the next, beyond both arcs
            val next = corner[(k + 1) % corner.size]
            val dn = if (corner.size == 1) total else along(c, next)
            var i = (c + 1) % n
            var acc = len[c]
            while (i != next && !(corner.size == 1 && i == c)) {
                if (acc > cut[c] + 0.5 && dn - acc > cut[next] + 0.5) { ox.add(x[i]); oy.add(y[i]) }
                acc += len[i]; i = (i + 1) % n
            }
        }
        // no point twice in a row (an arc that ends where the next begins)
        val dx = ArrayList<Double>(ox.size); val dy = ArrayList<Double>(ox.size)
        for (i in ox.indices) if (dx.isEmpty() || hypot(ox[i] - dx.last(), oy[i] - dy.last()) > 0.05) { dx.add(ox[i]); dy.add(oy[i]) }
        while (dx.size > 1 && hypot(dx.first() - dx.last(), dy.first() - dy.last()) <= 0.05) { dx.removeAt(dx.size - 1); dy.removeAt(dy.size - 1) }
        return Pair(dx.toDoubleArray(), dy.toDoubleArray())
    }

    // ---- the erosion: the gap taken off a region by a distance field on a grid and its contour

    /** the eroded region of one key: its loops (outer ones, and holes round another key's island) and the label point */
    private class Eroded(val loops: List<Pair<DoubleArray, DoubleArray>>, val px: Double, val py: Double)

    private fun mx(x0: Double, y0: Double, dx: Double, dy: Double, t: Double) = max(abs(x0 + t * dx), abs(y0 + t * dy))

    /** the distance of the origin to the segment (x0, y0)-(x1, y1) in the maximum norm (a convex piecewise linear function along the segment: its least value is at an end or where a coordinate is zero or both are equal) */
    internal fun cheb(x0: Double, y0: Double, x1: Double, y1: Double): Double {
        val dx = x1 - x0; val dy = y1 - y0
        var best = min(max(abs(x0), abs(y0)), max(abs(x1), abs(y1)))
        if (dx != 0.0) { val t = -x0 / dx; if (t > 0 && t < 1) best = min(best, mx(x0, y0, dx, dy, t)) }
        if (dy != 0.0) { val t = -y0 / dy; if (t > 0 && t < 1) best = min(best, mx(x0, y0, dx, dy, t)) }
        if (dx - dy != 0.0) { val t = (y0 - x0) / (dx - dy); if (t > 0 && t < 1) best = min(best, mx(x0, y0, dx, dy, t)) }
        if (dx + dy != 0.0) { val t = -(x0 + y0) / (dx + dy); if (t > 0 && t < 1) best = min(best, mx(x0, y0, dx, dy, t)) }
        return best
    }

    /**
     * The region given as loops (polygons in view px; a point is inside by the even-odd rule: an island of another key is a hole), eroded: the points p of the region for which the
     * rectangle p + [-insetX, insetX] x [0, insetBottom] lies in the region. That is the key the printed layout leaves of its cell, and it keeps the gap even along slanted borders;
     * a part of the region thinner than the gap (a neck, a spike) is gone, whatever its shape. Made as the contour at 1 of the distance to the region's border in the norm of that
     * rectangle, on a grid of about a fortieth of the region's size, with the label point (the point of the shape farthest from its border, less a quarter of its distance from the centroid).
     */
    private fun erodeRegion(lx: List<DoubleArray>, ly: List<DoubleArray>, look: Look): Eroded? {
        var ne = 0; for (l in lx) ne += l.size
        val ax = DoubleArray(ne); val ay = DoubleArray(ne); val bx = DoubleArray(ne); val by = DoubleArray(ne)
        var k = 0; var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (li in lx.indices) {
            val n = lx[li].size
            for (i in 0 until n) {
                val j = (i + 1) % n
                ax[k] = lx[li][i]; ay[k] = ly[li][i]; bx[k] = lx[li][j]; by[k] = ly[li][j]; k++
                minX = min(minX, lx[li][i]); maxX = max(maxX, lx[li][i]); minY = min(minY, ly[li][i]); maxY = max(maxY, ly[li][i])
            }
        }
        // the pen is the rectangle [-a, a] x [0, b]; the field is computed for its centre (so that it is continuous at the region's border), the contour is then moved up by b / 2
        val a = max(look.insetX.toDouble(), 0.5)
        val hh = max(look.insetBottom.toDouble(), 1.0) / 2
        val yc = hh
        var h = max(1.5, sqrt((maxX - minX) * (maxY - minY)) / 40.0)
        while (((maxX - minX) / h + 5) * ((maxY - minY) / h + 5) * ne > 9e6) h *= 1.25
        val gx0 = minX - 2 * h; val gy0 = minY - 2 * h
        val nx = ceil((maxX - minX + 4 * h) / h).toInt() + 1; val ny = ceil((maxY - minY + 4 * h) / h).toInt() + 1
        val w = nx + 1
        val s = FloatArray(w * (ny + 1))
        // the distance, only where it matters: each edge updates the grid points within a band of its own (a little beyond the pen's reach); the others are far
        val far = 6f
        java.util.Arrays.fill(s, far)
        val bandX = a + 2 * h; val bandY = hh + 2 * h
        for (e in 0 until ne) {
            val i0 = max(0, ceil((min(ax[e], bx[e]) - bandX - gx0) / h).toInt()); val i1 = min(nx, ((max(ax[e], bx[e]) + bandX - gx0) / h).toInt())
            val j0 = max(0, ceil((min(ay[e], by[e]) - bandY - gy0) / h).toInt()); val j1 = min(ny, ((max(ay[e], by[e]) + bandY - gy0) / h).toInt())
            for (j in j0..j1) {
                val py = gy0 + j * h
                for (i in i0..i1) {
                    val px = gx0 + i * h
                    val dd = cheb((ax[e] - px) / a, (ay[e] - py) / hh, (bx[e] - px) / a, (by[e] - py) / hh).toFloat()
                    if (dd < s[j * w + i]) s[j * w + i] = dd
                }
            }
        }
        // inside or outside (even-odd) by the crossings of each row
        val cross = DoubleArray(ne)
        for (j in 0..ny) {
            val py = gy0 + j * h
            var cnt = 0
            for (e in 0 until ne) if ((ay[e] > py) != (by[e] > py)) { cross[cnt++] = ax[e] + (py - ay[e]) * (bx[e] - ax[e]) / (by[e] - ay[e]) }
            for (u in 1 until cnt) { val v = cross[u]; var q = u - 1; while (q >= 0 && cross[q] > v) { cross[q + 1] = cross[q]; q-- }; cross[q + 1] = v }
            var k = 0
            for (i in 0..nx) {
                val px = gx0 + i * h
                while (k < cnt && cross[k] <= px) k++
                if ((cnt - k) % 2 == 0) s[j * w + i] = -s[j * w + i]
            }
        }
        // the contour at 1: crossings on the grid's edges (id: 2 * node + 0 for the edge to the right of a node, 1 for the edge below it), directed so that the shape is on the left
        val total = 2 * w * (ny + 1)
        val next = IntArray(total) { -1 }
        val ids = IntArray(4); val ins = BooleanArray(4)
        for (j in 0 until ny) for (i in 0 until nx) {
            val sa = s[j * w + i]; val sb = s[j * w + i + 1]; val sc = s[(j + 1) * w + i + 1]; val sd = s[(j + 1) * w + i]
            val ia = sa >= 1f; val ib = sb >= 1f; val ic = sc >= 1f; val id = sd >= 1f
            if (ia == ib && ib == ic && ic == id) continue
            // clockwise round the cell: the edge a-b, b-c, c-d, d-a, with the state at its start and its end
            var m = 0
            if (ia != ib) { ids[m] = 2 * (j * w + i); ins[m] = ib; m++ }
            if (ib != ic) { ids[m] = 2 * (j * w + i + 1) + 1; ins[m] = ic; m++ }
            if (ic != id) { ids[m] = 2 * ((j + 1) * w + i); ins[m] = id; m++ }
            if (id != ia) { ids[m] = 2 * (j * w + i) + 1; ins[m] = ia; m++ }
            for (q in 0 until m) if (ins[q]) next[ids[q]] = ids[(q + 1) % m]      // a crossing into the shape continues to the next one round the cell
        }
        fun pos(id: Int, out: DoubleArray) {
            val node = id / 2; val i = node % w; val j = node / w
            if (id % 2 == 0) { val s0 = s[j * w + i]; val s1 = s[j * w + i + 1]; val t = (1f - s0) / (s1 - s0); out[0] = gx0 + (i + t) * h; out[1] = gy0 + j * h }
            else { val s0 = s[j * w + i]; val s1 = s[(j + 1) * w + i]; val t = (1f - s0) / (s1 - s0); out[0] = gx0 + i * h; out[1] = gy0 + (j + t) * h }
        }
        val seen = BooleanArray(total)
        val loops = ArrayList<Pair<DoubleArray, DoubleArray>>()
        val p = DoubleArray(2)
        for (start in 0 until total) {
            if (next[start] < 0 || seen[start]) continue
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            var cur = start
            while (cur >= 0 && !seen[cur]) { seen[cur] = true; pos(cur, p); xs.add(p[0]); ys.add(p[1] - yc); cur = next[cur] }
            if (xs.size >= 3 && cur == start) loops.add(Pair(xs.toDoubleArray(), ys.toDoubleArray()))
        }
        if (loops.isEmpty()) return null
        // the label point: from the field
        var gx = 0.0; var gy = 0.0; var ga = 0.0
        for ((x, y) in loops) { val ar = signedArea(x, y, x.size); if (ar < 0) { for (i in x.indices) { val j = (i + 1) % x.size; val c = x[i] * y[j] - x[j] * y[i]; gx += (x[i] + x[j]) * c; gy += (y[i] + y[j]) * c }; ga += ar } }
        var bpx = 0.0; var bpy = 0.0
        if (ga != 0.0) { gx /= 6 * ga; gy /= 6 * ga } else { gx = (minX + maxX) / 2; gy = (minY + maxY) / 2 }
        bpx = gx; bpy = gy
        var bs = -Double.MAX_VALUE
        for (j in 0..ny) for (i in 0..nx) {
            val v = s[j * w + i]
            if (v < 1f) continue
            val sc = (v - 1.0) * a - 0.25 * hypot(gx0 + i * h - gx, gy0 + j * h - yc - gy)
            if (sc > bs) { bs = sc; bpx = gx0 + i * h; bpy = gy0 + j * h - yc }
        }
        return Eroded(loops, bpx, bpy)
    }

    /** the shapes of one key: the loops of its region clipped to the keyboard, eroded, rounded; null where nothing is left (a sliver) */
    private fun shapes(label: Int, polys: List<Pts>, bounds: FloatArray, look: Look): List<Outline> {
        val lx = ArrayList<DoubleArray>(); val ly = ArrayList<DoubleArray>()
        var biggest = 0.0
        for (p in polys) {
            if (p.n < 3) continue
            val (cx, cy) = clipRect(p.x, p.y, p.n, bounds[0].toDouble(), bounds[1].toDouble(), bounds[2].toDouble(), bounds[3].toDouble())
            if (cx.size < 3) continue
            val (sx, sy) = simplify(cx, cy, 0.35)
            if (sx.size < 3) continue
            biggest = max(biggest, abs(signedArea(sx, sy, sx.size)))
            lx.add(sx); ly.add(sy)
        }
        if (lx.isEmpty() || biggest < max(MIN_AREA, look.minArea.toDouble())) { debugLog?.invoke("label $label: region of $biggest px squared is too small"); return emptyList() }
        val er = erodeRegion(lx, ly, look) ?: run { debugLog?.invoke("label $label: nothing left after the erosion"); return emptyList() }
        val out = ArrayList<Outline>()
        var best = -1; var bestArea = 0.0
        for ((x0, y0) in er.loops) {
            val (sx, sy) = simplify(x0, y0, 0.3)
            if (sx.size < 3) continue
            val hole = signedArea(sx, sy, sx.size) > 0      // the shape is on the left of the contour: outer loops run counter-clockwise on the screen, holes the other way
            val (rx, ry) = round(sx, sy, look.radius.toDouble())
            for (i in rx.indices) { rx[i] = rx[i].coerceIn(bounds[0].toDouble(), bounds[2].toDouble()); ry[i] = ry[i].coerceIn(bounds[1].toDouble(), bounds[3].toDouble()) }
            val n = rx.size
            val area = signedArea(rx, ry, n)
            if (abs(area) < MIN_AREA / 4) continue
            var gx = 0.0; var gy = 0.0
            for (i in 0 until n) { val j = (i + 1) % n; val c = rx[i] * ry[j] - rx[j] * ry[i]; gx += (rx[i] + rx[j]) * c; gy += (ry[i] + ry[j]) * c }
            gx /= 6 * area; gy /= 6 * area
            var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var rr = -Double.MAX_VALUE; var bb = -Double.MAX_VALUE
            for (i in 0 until n) { l = min(l, rx[i]); rr = max(rr, rx[i]); t = min(t, ry[i]); bb = max(bb, ry[i]) }
            val fx = FloatArray(n) { rx[it].toFloat() }; val fy = FloatArray(n) { ry[it].toFloat() }
            out.add(Outline(label, fx, fy, abs(area).toFloat(), gx.toFloat(), gy.toFloat(), gx.toFloat(), gy.toFloat(), l.toFloat(), t.toFloat(), rr.toFloat(), bb.toFloat(), hole))
            if (!hole && abs(area) > bestArea) { bestArea = abs(area); best = out.size - 1 }
        }
        // the label sits at the field's point of the largest outline
        if (best >= 0) { val o = out[best]; out[best] = Outline(label, o.xs, o.ys, o.area, o.cx, o.cy, er.px.toFloat(), er.py.toFloat(), o.left, o.top, o.right, o.bottom, false) }
        return if (best < 0) emptyList() else out
    }

    /** tests: why a region gave no shape */
    @JvmField internal var debugLog: ((String) -> Unit)? = null

    /** tests: the eroded loops of one polygon */
    internal fun erodeLoops(x: DoubleArray, y: DoubleArray, look: Look): List<Pair<DoubleArray, DoubleArray>> = erodeRegion(listOf(x), listOf(y), look)?.loops ?: emptyList()
}
