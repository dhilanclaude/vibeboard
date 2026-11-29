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
            var made = 0
            // a loop inside another loop of the same key is a hole in it (another key's island): eroded the other way round
            val holes = BooleanArray(loops.size) { i ->
                var depth = 0
                for (j in loops.indices) if (j != i && abs(signedArea(loops[j].x, loops[j].y, loops[j].n)) > abs(signedArea(loops[i].x, loops[i].y, loops[i].n)) && inside(loops[j], loops[i].x[0], loops[i].y[0])) depth++
                depth % 2 == 1
            }
            for ((i, p) in loops.withIndex()) {
                val o = try { shape(label, p, bounds, look, holes[i]) } catch (_: Throwable) { null } ?: continue
                out.add(o); made++
            }
            // loops that came to nothing (too small, thinner than the gap) leave the key without a region; no loop at all is a failure of the borders
            if (made == 0 && loops.isEmpty()) failed.add(label)
        }
        // loops too small to be a key are not outlines, and a label left only with those is a label without region: the caller has the lines (labels() of b) to tell
        return Result(out, failed)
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

    private fun inside(p: Pts, x: Double, y: Double): Boolean {
        var inside = false
        var j = p.n - 1
        for (i in 0 until p.n) {
            if ((p.y[i] > y) != (p.y[j] > y) && x < (p.x[j] - p.x[i]) * (y - p.y[i]) / (p.y[j] - p.y[i]) + p.x[i]) inside = !inside
            j = i
        }
        return inside
    }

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

    /** the loop eroded: every edge moved inwards by insetX * |nx| + insetBottom * max(0, -ny), neighbors' lines intersected (miter, limited) */
    internal fun erode(x: DoubleArray, y: DoubleArray, look: Look, hole: Boolean = false): Pair<DoubleArray, DoubleArray> {
        val n = x.size
        val area = signedArea(x, y, n)
        // y points down: area > 0 is clockwise on the screen, the inside is on the right of the walk; the key is on the outside of a hole
        val sgn = (if (area >= 0) 1.0 else -1.0) * (if (hole) -1.0 else 1.0)
        val nx = DoubleArray(n); val ny = DoubleArray(n); val d = DoubleArray(n)
        for (i in 0 until n) {
            val j = (i + 1) % n
            val dx = x[j] - x[i]; val dy = y[j] - y[i]; val len = hypot(dx, dy).let { if (it < 1e-9) 1.0 else it }
            val tx = dx / len; val ty = dy / len
            nx[i] = -ty * sgn; ny[i] = tx * sgn
            d[i] = look.insetX * abs(nx[i]) + look.insetBottom * max(0.0, -ny[i])
        }
        val ox = DoubleArray(n); val oy = DoubleArray(n)
        for (i in 0 until n) {
            val p = (i + n - 1) % n          // edge p ends at vertex i, edge i starts there
            val c1 = nx[p] * x[i] + ny[p] * y[i] + d[p]
            val c2 = nx[i] * x[i] + ny[i] * y[i] + d[i]
            val det = nx[p] * ny[i] - ny[p] * nx[i]
            var px: Double; var py: Double
            if (abs(det) < 0.05) {   // (nearly) the same direction: along the normal
                px = x[i] + nx[i] * (d[p] + d[i]) / 2; py = y[i] + ny[i] * (d[p] + d[i]) / 2
            } else {
                px = (c1 * ny[i] - c2 * ny[p]) / det; py = (nx[p] * c2 - nx[i] * c1) / det
                val lim = 2.5 * max(d[p], d[i]) + 1.0
                val dd = hypot(px - x[i], py - y[i])
                if (dd > lim) { px = x[i] + (px - x[i]) * lim / dd; py = y[i] + (py - y[i]) * lim / dd }
            }
            ox[i] = px; oy[i] = py
        }
        return Pair(ox, oy)
    }

    /** the loop with its corners (turning more than [SMOOTH]) rounded to radius [r], as far as the pieces on each side allow: flattened points */
    internal fun round(x: DoubleArray, y: DoubleArray, r: Double): Pair<DoubleArray, DoubleArray> {
        val n = x.size
        if (n < 3 || r <= 0.0) return Pair(x, y)
        val tx = DoubleArray(n); val ty = DoubleArray(n); val len = DoubleArray(n)      // the edge from i to i + 1
        for (i in 0 until n) { val j = (i + 1) % n; val dx = x[j] - x[i]; val dy = y[j] - y[i]; val l = hypot(dx, dy).let { if (it < 1e-9) 1e-9 else it }; len[i] = l; tx[i] = dx / l; ty[i] = dy / l }
        val turn = DoubleArray(n)    // the exterior angle at vertex i
        for (i in 0 until n) { val p = (i + n - 1) % n; turn[i] = abs(atan2(tx[p] * ty[i] - ty[p] * tx[i], tx[p] * tx[i] + ty[p] * ty[i])) }
        val corner = (0 until n).filter { turn[it] > SMOOTH }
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

    /** whether (x, y) is inside the polygon or within 0.6 px of its border */
    private fun insideOrNear(px: DoubleArray, py: DoubleArray, x: Double, y: Double): Boolean {
        val n = px.size
        var ins = false; var j = n - 1
        for (k in 0 until n) {
            if ((py[k] > y) != (py[j] > y) && x < (px[j] - px[k]) * (y - py[k]) / (py[j] - py[k]) + px[k]) ins = !ins
            if (RegionBorders.segDist2(x, y, px[k], py[k], px[(k + 1) % n], py[(k + 1) % n]) <= 0.36) return true
            j = k
        }
        return ins
    }

    /**
     * The eroded loop without the vertices that left the original loop (for a hole: that fell into the original hole): where a part of the region is thinner than the gap (a neck, a
     * spike) the offset edges cross and the vertices there end up outside; they are dropped, which cuts the part off instead of leaving a sliver that touches the next key.
     */
    internal fun dropOutside(sx: DoubleArray, sy: DoubleArray, ex: DoubleArray, ey: DoubleArray, hole: Boolean): Pair<DoubleArray, DoubleArray> {
        val kx = ArrayList<Double>(); val ky = ArrayList<Double>()
        for (i in ex.indices) {
            val near = insideOrNear(sx, sy, ex[i], ey[i])
            val good = if (hole) !near else near
            if (good) { kx.add(ex[i]); ky.add(ey[i]) }
        }
        return Pair(kx.toDoubleArray(), ky.toDoubleArray())
    }

    /** whether every point of the second polygon lies inside the first or within 0.6 px of its border */
    private fun within(ox: DoubleArray, oy: DoubleArray, px: DoubleArray, py: DoubleArray): Boolean {
        val n = ox.size
        for (i in 0 until px.size) {
            var ins = false; var j = n - 1; var near = false
            for (k in 0 until n) {
                if ((oy[k] > py[i]) != (oy[j] > py[i]) && px[i] < (ox[j] - ox[k]) * (py[i] - oy[k]) / (oy[j] - oy[k]) + ox[k]) ins = !ins
                if (RegionBorders.segDist2(px[i], py[i], ox[k], oy[k], ox[(k + 1) % n], oy[(k + 1) % n]) <= 0.36) near = true
                j = k
            }
            if (!ins && !near) return false
        }
        return true
    }

    /** tests: why a loop gave no shape */
    @JvmField internal var debugLog: ((String) -> Unit)? = null

    private fun shape(label: Int, p: Pts, bounds: FloatArray, look: Look, hole: Boolean = false): Outline? {
        val n0 = p.n
        if (n0 < 3) { debugLog?.invoke("label $label: loop of $n0 points"); return null }
        val (cx, cy) = clipRect(p.x, p.y, n0, bounds[0].toDouble(), bounds[1].toDouble(), bounds[2].toDouble(), bounds[3].toDouble())
        if (cx.size < 3) { debugLog?.invoke("label $label: clipped to nothing"); return null }
        val (sx, sy) = simplify(cx, cy, 0.35)
        if (sx.size < 3 || abs(signedArea(sx, sy, sx.size)) < max(MIN_AREA, look.minArea.toDouble())) { debugLog?.invoke("label $label: area ${abs(signedArea(sx, sy, sx.size))} of ${sx.size} points below the minimum (hole $hole, raw ${n0} points)"); return null }
        // the erosion; where a part of the region is thinner than the gap (a neck, a spike) the offset edges cross and a vertex leaves the region: that vertex goes back towards its
        // place (half, a quarter, not at all) until it is inside again, so that a shape never leaves its region (a neck then pinches instead of vanishing)
        val (ex0, ey0) = erode(sx, sy, look, hole)
        if (!hole && signedArea(ex0, ey0, ex0.size) * signedArea(sx, sy, sx.size) <= 0) { debugLog?.invoke("label $label: the erosion turned the loop inside out"); return null }
        val (ex, ey) = dropOutside(sx, sy, ex0, ey0, hole)
        if (ex.size < 3) { debugLog?.invoke("label $label: nothing left of ${sx.size} points after the erosion (hole $hole)"); return null }
        val (rx, ry) = round(ex, ey, look.radius.toDouble())
        for (i in rx.indices) { rx[i] = rx[i].coerceIn(bounds[0].toDouble(), bounds[2].toDouble()); ry[i] = ry[i].coerceIn(bounds[1].toDouble(), bounds[3].toDouble()) }
        val n = rx.size
        val area = signedArea(rx, ry, n)
        if (abs(area) < MIN_AREA / 4) return null
        // centroid
        var gx = 0.0; var gy = 0.0
        for (i in 0 until n) { val j = (i + 1) % n; val c = rx[i] * ry[j] - rx[j] * ry[i]; gx += (rx[i] + rx[j]) * c; gy += (ry[i] + ry[j]) * c }
        gx /= 6 * area; gy /= 6 * area
        var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var rr = -Double.MAX_VALUE; var bb = -Double.MAX_VALUE
        for (i in 0 until n) { l = min(l, rx[i]); rr = max(rr, rx[i]); t = min(t, ry[i]); bb = max(bb, ry[i]) }
        val fx = FloatArray(n) { rx[it].toFloat() }; val fy = FloatArray(n) { ry[it].toFloat() }
        if (hole) return Outline(label, fx, fy, abs(area).toFloat(), gx.toFloat(), gy.toFloat(), gx.toFloat(), gy.toFloat(), l.toFloat(), t.toFloat(), rr.toFloat(), bb.toFloat(), true)
        // the label point: the point on a coarse grid, inside, farthest from the border, less 25 % of its distance from the centroid
        var px = gx; var py = gy; var bs = -Double.MAX_VALUE
        val steps = 10
        val o = Outline(label, fx, fy, abs(area).toFloat(), gx.toFloat(), gy.toFloat(), gx.toFloat(), gy.toFloat(), l.toFloat(), t.toFloat(), rr.toFloat(), bb.toFloat())
        for (i in 0..steps) for (j in 0..steps) {
            val qx = l + (rr - l) * i / steps; val qy = t + (bb - t) * j / steps
            if (!o.contains(qx.toFloat(), qy.toFloat())) continue
            var dm = Double.MAX_VALUE
            for (k in 0 until n) { val m = (k + 1) % n; dm = min(dm, sqrt(RegionBorders.segDist2(qx, qy, rx[k], ry[k], rx[m], ry[m]))) }
            val s = dm - 0.25 * hypot(qx - gx, qy - gy)
            if (s > bs) { bs = s; px = qx; py = qy }
        }
        return Outline(label, fx, fy, abs(area).toFloat(), gx.toFloat(), gy.toFloat(), px.toFloat(), py.toFloat(), l.toFloat(), t.toFloat(), rr.toFloat(), bb.toFloat())
    }
}
