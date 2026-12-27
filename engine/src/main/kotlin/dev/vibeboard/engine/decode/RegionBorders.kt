// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The borders between the regions of a decision function, as line work: polylines, each between two labels (a < b), found only by calling the function
 * ([decide]: integer pixel -> label) and never by knowing its formula, so that they stay correct when the function changes (docs/engine-decoder.md,
 * "Key shapes: borders as line work").
 *
 * Method: a border is followed like a contour. From a seed (found by a ray from a key's center: gallop to the first change of label, then bisect) it
 * steps along the tangent; at every step the point is put back on the border by looking at the two labels on either side of the predicted point
 * (a tight probe, 1 px each side, accepts a straight border for two calls; otherwise bisection inside a bracket proportional to the step). The step
 * doubles while the border is straight and halves where it bends. A step that no longer shows the same two labels, down to 2 px, is the end of the
 * border: a ring of eight points round the end names the labels there; every other pair of labels the ring shows is a border that starts at this
 * junction (and is followed in the same way), and the junction is remembered, so a later border that comes up to it stops on it at once. Borders
 * between labels for which [draw] is false are not followed (functions keys among themselves). Loops close on themselves; a border that meets one
 * already traced of the same pair stops there. Cost: a few thousand calls of [decide] for a keyboard; no pixel map is made.
 *
 * Accuracy: every point is within about 1 px of the border (the probe and the bisection stop at 1 px, the chord of a step of a bend within 0.4 px);
 * the tests hold the result to 2 px of the pixel-exact map. What it cannot find: a region that no ray from a seed and no junction reaches (a closed
 * island away from every seed), and a sliver narrower than about 3 px at a junction. [complete] is false if a safety limit was hit (the caller then
 * draws the exact picture instead).
 */
class RegionBorders(val w: Int, val h: Int, val lines: List<Line>, val junctions: List<FloatArray>, val evals: Int, val complete: Boolean, val stats: IntArray = IntArray(8),
                    /** false: the decision function gave other labels at the end of the trace than during it (it changed while it was traced; see [Tracer.sameField]): the lines mix two functions and must not be drawn */
                    val sameField: Boolean = true) {
    /** one border: the labels on its two sides (a < b) and its vertices */
    class Line(val a: Int, val b: Int, val xs: FloatArray, val ys: FloatArray) {
        val size: Int get() = xs.size
        /** the squared distance from (x, y) to the polyline */
        fun dist2(x: Double, y: Double): Double {
            var best = Double.MAX_VALUE
            if (xs.size == 1) return sq(xs[0] - x) + sq(ys[0] - y)
            for (i in 0 until xs.size - 1) best = min(best, segDist2(x, y, xs[i].toDouble(), ys[i].toDouble(), xs[i + 1].toDouble(), ys[i + 1].toDouble()))
            return best
        }
    }

    /** the labels that have at least one border */
    fun labels(): Set<Int> { val s = HashSet<Int>(); for (l in lines) { s.add(l.a); s.add(l.b) }; return s }

    /**
     * How many saw-tooth spikes the lines have (a cheap check of a finished trace, no call of the decision function): a spike is a vertex that turns by at least
     * [SPIKE_TURN] radians the opposite way to the vertex before it, with the three segments around the pair all shorter than [SPIKE_LEN] px. A traced border of a
     * smooth decision has a handful of long straight pieces; short pieces that turn back and forth are what a field that changed while it was traced, or a
     * noisy one, makes. Counts every such pair once.
     */
    fun spikes(): Int {
        var n = 0
        for (l in lines) {
            val m = l.size
            if (m < 4) continue
            var prevTurn = 0.0; var prevShort = false
            for (i in 1 until m - 1) {
                val ax = (l.xs[i] - l.xs[i - 1]).toDouble(); val ay = (l.ys[i] - l.ys[i - 1]).toDouble()
                val bx = (l.xs[i + 1] - l.xs[i]).toDouble(); val by = (l.ys[i + 1] - l.ys[i]).toDouble()
                val la = hypot(ax, ay); val lb = hypot(bx, by)
                if (la < 1e-6 || lb < 1e-6) { prevTurn = 0.0; prevShort = false; continue }
                val turn = Math.atan2(ax * by - ay * bx, ax * bx + ay * by)
                val short = la <= SPIKE_LEN && lb <= SPIKE_LEN
                if (short && prevShort && abs(turn) >= SPIKE_TURN && abs(prevTurn) >= SPIKE_TURN && turn * prevTurn < 0) n++
                prevTurn = turn; prevShort = short
            }
        }
        return n
    }

    /** vertices in all lines */
    fun vertexCount(): Int = lines.sumOf { it.size }

    companion object {
        /** the label of a point outside the view (never a border) */
        const val OUT = Int.MIN_VALUE
        private const val MAX_EVALS = 60000
        private const val MAX_LINES = 1500
        private const val MAX_STEP = 96.0
        /** a spike (see [spikes]): the turn (radians, about 29 degrees) and the segment length (px) */
        const val SPIKE_TURN = 0.5
        const val SPIKE_LEN = 16.0
        /** how many cached labels [Tracer.sameField] asks again */
        private const val FIELD_CHECKS = 160
        private const val CACHE_BITS = 15
        private const val CACHE = 1 shl CACHE_BITS
        private const val MIN_STEP = 1.0
        /** how far (px) the traced points of one straight segment may lie from its fitted line: the quantization of the pixel grid is +-0.5 px */
        private const val FIT_TOL = 1.1
        private const val FIT_RMS = 0.5
        /** debug: thin the traced points the former way (Douglas-Peucker, no fit, no solved junctions), to compare */
        @Volatile @JvmField var legacyThinning = false
        private fun sq(v: Double) = v * v
        internal fun segDist2(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            val t = if (l2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
            return sq(px - (ax + t * dx)) + sq(py - (ay + t * dy))
        }

        /**
         * The borders of the map of [decide] over the pixels 0 until [w] x 0 until [h]. [seedXs], [seedYs]: points from which rays look for borders (one
         * per key center is enough: every region that contains its seed is found; the rest follows from the junctions). [draw]: whether the border
         * between two labels is wanted.
         */
        fun trace(w: Int, h: Int, seedXs: IntArray, seedYs: IntArray, draw: (Int, Int) -> Boolean = { _, _ -> true }, cell: Int = 48, decide: Decision): RegionBorders {
            val t = Tracer(w, h, draw, decide, cell)
            t.run(seedXs, seedYs)
            return t.result()
        }

        /**
         * A cheap self-check of a result: [count] random segments (60 to 110 px) whose two ends the function decides differently, for a pair [draw] wants,
         * (kept [edge] px from the edge of the view: the strips of "no key" between the view's edge and the first key are not traced, they are the keyboard's margin, and with the old 3 px
         * a segment that ended in a 4 to 5 px strip expected a border that is not drawn there: about a third to a half of the samples failed a correct trace) must pass within 2 px of some line of [b] (it crosses at least one wanted border). Returns how many do not (0: nothing found missing). About 2
         * calls of [decide] per segment; it finds a missing or misplaced border, not a few px of error.
         */
        fun verify(b: RegionBorders, count: Int, seed: Long, draw: (Int, Int) -> Boolean, decide: Decision): Int = verifyInside(b, count, seed, draw, decide, 3)

        /** [verify] with the sample's ends kept [edge] px from the view's edge */
        fun verifyInside(b: RegionBorders, count: Int, seed: Long, draw: (Int, Int) -> Boolean, decide: Decision, edge: Int): Int {
            val rnd = java.util.Random(seed)
            var bad = 0
            val w = b.w; val h = b.h
            if (w < 2 || h < 2) return 0
            val e = minOf(edge, maxOf(1, minOf(w, h) / 4))
            for (i in 0 until count) {
                val x0 = e + rnd.nextInt(maxOf(1, w - 2 * e)); val y0 = e + rnd.nextInt(maxOf(1, h - 2 * e))
                val ang = rnd.nextDouble() * 2 * Math.PI; val len = 60.0 + 50.0 * rnd.nextDouble()
                val x1 = (x0 + len * Math.cos(ang)).toInt().coerceIn(e, maxOf(e, w - e - 1)); val y1 = (y0 + len * Math.sin(ang)).toInt().coerceIn(e, maxOf(e, h - e - 1))
                val la = decide.at(x0, y0); val lb = decide.at(x1, y1)
                if (la == lb || !draw(la, lb)) continue
                var crossed = false
                for (l in b.lines) {
                    for (k in 0 until l.size - 1) {
                        if (segSeg2(x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble(), l.xs[k].toDouble(), l.ys[k].toDouble(), l.xs[k + 1].toDouble(), l.ys[k + 1].toDouble()) <= 4.0) { crossed = true; break }
                    }
                    if (crossed) break
                }
                if (!crossed) bad++
            }
            return bad
        }

        /** the squared distance between two segments */
        private fun segSeg2(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Double {
            val r1 = (bx - ax) * (dy - cy) - (by - ay) * (dx - cx)
            if (r1 != 0.0) {
                val t = ((cx - ax) * (dy - cy) - (cy - ay) * (dx - cx)) / r1
                val u = ((cx - ax) * (by - ay) - (cy - ay) * (bx - ax)) / r1
                if (t in 0.0..1.0 && u in 0.0..1.0) return 0.0
            }
            return min(min(segDist2(ax, ay, cx, cy, dx, dy), segDist2(bx, by, cx, cy, dx, dy)), min(segDist2(cx, cy, ax, ay, bx, by), segDist2(dx, dy, ax, ay, bx, by)))
        }
    }

    private class Builder(val a: Int, val b: Int) {
        var xs = DoubleArray(16); var ys = DoubleArray(16); var n = 0; var tanFrom = 0
        /** the fitted straight line (x, y, unit direction) of the first and the last piece after [Tracer.fit], or null when too little supports it */
        var end0: DoubleArray? = null; var end1: DoubleArray? = null
        fun add(x: Double, y: Double) { if (n == xs.size) { xs = xs.copyOf(n * 2); ys = ys.copyOf(n * 2) }; xs[n] = x; ys[n] = y; n++ }
        fun reverse() { for (i in 0 until n / 2) { val j = n - 1 - i; var t = xs[i]; xs[i] = xs[j]; xs[j] = t; t = ys[i]; ys[i] = ys[j]; ys[j] = t } }
    }

    private class Junction(val x: Double, val y: Double, val labels: IntArray)
    private class Seed(val a: Int, val b: Int, val ex: Double, val ey: Double, val qx: Double, val qy: Double, val tx: Double, val ty: Double, val sx: Double, val sy: Double,
                       /** the line of the same pair that ended at (ex, ey) in a sharp corner this border continues ([Tracer.cornerOf]); null at a junction */
                       val after: Builder? = null)

    private class Corner(val line: Builder, val x: Double, val y: Double, val tx: Double, val ty: Double)

    private class Tracer(val w: Int, val h: Int, val draw: (Int, Int) -> Boolean, val decide: Decision, val cell: Int) {
        var evals = 0; var cat = 0; val byCat = IntArray(8)
        var complete = true
        val lines = ArrayList<Builder>()
        val junctions = ArrayList<Junction>()
        val queue = ArrayDeque<Seed>()
        /** ends without a third label: looked at after everything else ([turnCorners]), so that the lines and junctions found otherwise do not depend on them */
        val corners = ArrayDeque<Corner>()

        // a small open-addressing cache of the labels already asked for (rings, bisections and probes meet the same pixels again and again)
        private val ck = IntArray(CACHE) { -1 }; private val cv = IntArray(CACHE); private var cn = 0

        fun lab(x: Double, y: Double): Int {
            val ix = floor(x + 0.5).toInt(); val iy = floor(y + 0.5).toInt()
            if (ix < 0 || iy < 0 || ix >= w || iy >= h) return OUT
            val key = iy * w + ix
            var s = (key * -1640531535) ushr (32 - CACHE_BITS)
            while (true) { val k = ck[s]; if (k == key) return cv[s]; if (k == -1) break; s = (s + 1) and (CACHE - 1) }
            evals++; byCat[cat]++
            val v = decide.at(ix, iy)
            if (cn < CACHE * 6 / 10) { ck[s] = key; cv[s] = v; cn++ }
            return v
        }

        /**
         * Whether the function is still the one the trace asked: [FIELD_CHECKS] of the labels kept in the cache (spread over all of them, the earliest and the latest alike)
         * are asked again after the trace, and a function that did not change gives the same label. A function that changed while it was traced (its inputs are read on every
         * call: a Shift press, a setting, a posture) gives a trace that follows the old function in part and the new one in the rest: two sets of borders, many of them saw-toothed,
         * that nothing else notices (each looks like a border of the function as it is now).
         */
        fun sameField(): Boolean {
            var used = 0
            for (s in 0 until CACHE) if (ck[s] != -1) used++
            if (used == 0) return true
            val stride = max(1, used / FIELD_CHECKS)
            var seen = 0
            for (s in 0 until CACHE) {
                val k = ck[s]
                if (k == -1) continue
                if (seen++ % stride != 0) continue
                if (decide.at(k % w, k / w) != cv[s]) return false
            }
            return true
        }

        fun wanted(a: Int, b: Int) = a != OUT && b != OUT && a != b && draw(a, b)

        /** whether a finished or running line of the pair (a, b) passes within [tol] px of (x, y); the last [skipTail] segments of [own] do not count */
        fun near(a: Int, b: Int, x: Double, y: Double, tol: Double, own: Builder? = null, skipTail: Int = 0): Boolean {
            val lo = min(a, b); val hi = max(a, b); val t2 = tol * tol
            for (l in lines) {
                if (l.a != lo || l.b != hi) continue
                val segs = (if (l === own) l.n - skipTail else l.n) - 1
                if (segs < 0) continue
                if (segs == 0 && l.n >= 1 && sq(l.xs[0] - x) + sq(l.ys[0] - y) <= t2) return true
                for (i in 0 until segs) if (segDist2(x, y, l.xs[i], l.ys[i], l.xs[i + 1], l.ys[i + 1]) <= t2) return true
            }
            return false
        }

        fun newBuilder(a: Int, b: Int): Builder { val bd = Builder(min(a, b), max(a, b)); lines.add(bd); if (lines.size > MAX_LINES) complete = false; return bd }

        /** bisect between (x0, y0) with label [l0] and (x1, y1) with label [l1] (l0 != l1) down to 1 px; returns x, y, and the two labels of the transition */
        fun bisect(x0i: Double, y0i: Double, l0i: Int, x1i: Double, y1i: Double, l1i: Int): DoubleArray {
            val c0 = cat; cat = 3; var x0 = x0i; var y0 = y0i; var l0 = l0i; var x1 = x1i; var y1 = y1i; var l1 = l1i
            while (hypot(x1 - x0, y1 - y0) > 1.0) {
                val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2
                val lm = lab(mx, my)
                if (lm == OUT) break
                if (lm == l0) { x0 = mx; y0 = my } else { x1 = mx; y1 = my; l1 = lm }   // a third label takes the far side: the transition found is (l0, that)
            }
            cat = c0; return doubleArrayOf((x0 + x1) / 2, (y0 + y1) / 2, l0.toDouble(), l1.toDouble())
        }

        /**
         * The net under the rest: the function on a coarse grid (32 px); wherever two neighboring samples differ for a wanted pair of labels and no line of
         * that pair passes within about a cell, the border between them is found (bisection) and traced. Finds a region or a border that no ray from a seed
         * and no junction led to (anything wider than a cell).
         */
        fun sweep() {
            val g = cell; val nx = (w + g - 1) / g; val ny = (h + g - 1) / g
            if (nx < 1 || ny < 1) return
            cat = 6
            val px = DoubleArray(nx * ny); val py = DoubleArray(nx * ny); val ls = IntArray(nx * ny)
            for (j in 0 until ny) for (i in 0 until nx) {
                val k = j * nx + i
                px[k] = min(i * g + g / 2, w - 1).toDouble(); py[k] = min(j * g + g / 2, h - 1).toDouble()
                ls[k] = lab(px[k], py[k])
            }
            for (j in 0 until ny) for (i in 0 until nx) for (dir in 0..1) {
                val i2 = i + (1 - dir); val j2 = j + dir
                if (i2 >= nx || j2 >= ny) continue
                val k = j * nx + i; val k2 = j2 * nx + i2
                val a = ls[k]; val b = ls[k2]
                if (!wanted(a, b)) continue
                if (near(a, b, (px[k] + px[k2]) / 2, (py[k] + py[k2]) / 2, g * 0.5)) continue
                if (evals > MAX_EVALS || lines.size > MAX_LINES) { complete = false; return }
                val r = bisect(px[k], py[k], a, px[k2], py[k2], b)
                val la = r[2].toInt(); val lb = r[3].toInt()
                if (!wanted(la, lb) || near(la, lb, r[0], r[1], 2.0)) continue
                trace(la, lb, r[0], r[1], -(py[k2] - py[k]) / g, (px[k2] - px[k]) / g)
                drain()
                turnCorners()
            }
        }

        fun run(sx: IntArray, sy: IntArray) {
            for (i in sx.indices) {
                if (evals > MAX_EVALS || !complete) { complete = false; return }
                seedRay(sx[i].toDouble(), sy[i].toDouble())
                drain()
            }
            turnCorners()
            sweep()
        }

        fun turnCorners() {
            while (corners.isNotEmpty() && complete) { val c = corners.removeFirst(); cornerOf(c.line, c.x, c.y, c.tx, c.ty); drain() }
        }

        private val dirs = arrayOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(-1.0, 0.0), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, -1.0))

        /** rays from a point, in up to two directions, until a wanted border is found; trace it both ways */
        fun seedRay(cx: Double, cy: Double) {
            val l0 = lab(cx, cy)
            if (l0 == OUT) return
            cat = 0; var tried = 0
            for (d in dirs) {
                if (tried >= 2) return
                var prev = 0.0; var step = 8.0; var found: DoubleArray? = null
                while (true) {
                    val px = cx + d[0] * step; val py = cy + d[1] * step
                    val l = lab(px, py)
                    if (l == OUT) break
                    if (l != l0) { found = bisect(cx + d[0] * prev, cy + d[1] * prev, l0, px, py, l); break }
                    prev = step; step *= 2
                    if (step > 4000) break
                }
                if (found == null) continue
                tried++
                val la = found[2].toInt(); val lb = found[3].toInt()
                if (!wanted(la, lb)) continue
                if (near(la, lb, found[0], found[1], 2.0)) return          // this border is traced: this key is covered
                // the border's direction: across the ray (the usual case: a border between neighbors); the first step corrects it
                trace(la, lb, found[0], found[1], -d[1], d[0])
                return
            }
        }

        /** a line through (x, y), followed both ways along the tangent (tx, ty) */
        fun trace(a: Int, b: Int, x: Double, y: Double, tx: Double, ty: Double) {
            val bd = newBuilder(a, b)
            bd.add(x, y)
            follow(bd, x, y, -tx, -ty)
            bd.reverse()
            follow(bd, x, y, tx, ty)
        }

        fun drain() {
            while (queue.isNotEmpty()) {
                if (evals > MAX_EVALS || lines.size > MAX_LINES) { complete = false; queue.clear(); return }
                val s = queue.removeFirst()
                if (if (s.after != null) nearBeyond(s.after, s.ex, s.ey, s.qx, s.qy, 2.0) else near(s.a, s.b, s.qx, s.qy, 2.0)) continue
                val bd = newBuilder(s.a, s.b)
                bd.add(s.ex, s.ey); bd.add(s.qx, s.qy); bd.tanFrom = 1
                if (!s.sx.isNaN()) { bd.add(s.sx, s.sy); follow(bd, s.sx, s.sy, s.tx, s.ty) } else follow(bd, s.qx, s.qy, s.tx, s.ty)
                if (s.after != null && endsInside(bd)) lines.remove(bd)
            }
        }

        private fun matches(l1: Int, l2: Int, a: Int, b: Int) = l1 != l2 && ((l1 == a && l2 == b) || (l1 == b && l2 == a))

        /** follow the line of [bd] from (x0, y0) along (tx0, ty0) to its end (a junction, a corner, the edge of the view, or a line already there) */
        fun follow(bd: Builder, x0: Double, y0: Double, tx0: Double, ty0: Double) {
            var x = x0; var y = y0; var tx = tx0; var ty = ty0
            var s = 6.0; var guard = 0; var halved = false
            var lock = 0; var lockLabel = 0      // searching for the end: only one side's label changed, so that one side is looked at (one call per try)
            val a = bd.a; val b = bd.b
            while (true) {
                if (++guard > 800 || evals > MAX_EVALS) { complete = false; return }
                val kj = junctionAhead(a, b, x, y, tx, ty, max(1.5 * s, 8.0))
                if (kj != null) { bd.add(kj.x, kj.y); return }
                val nx = -ty; val ny = tx
                val px = x + tx * s; val py = y + ty * s
                if (lock != 0) {
                    cat = 5
                    if (lab(px + lock * nx, py + lock * ny) != lockLabel) {
                        if (s > MIN_STEP + 0.1) { s = max(MIN_STEP, s / 2); continue }
                        endOf(bd, x, y, tx, ty); return
                    }
                }
                var fx: Double; var fy: Double; var dev: Double
                cat = if (halved) 5 else 1; val l1 = lab(px + nx, py + ny); val l2 = lab(px - nx, py - ny)
                if (matches(l1, l2, a, b)) { val r = bisect(px + nx, py + ny, l1, px - nx, py - ny, l2); if (matches(r[2].toInt(), r[3].toInt(), a, b)) { fx = r[0]; fy = r[1]; dev = hypot(fx - px, fy - py) } else { fx = px; fy = py; dev = 0.0 } }
                else {
                    cat = if (halved) 6 else 2; val d = 2.0 + 0.25 * s
                    val qx1 = px + nx * d; val qy1 = py + ny * d; val qx2 = px - nx * d; val qy2 = py - ny * d
                    val m1 = lab(qx1, qy1); val m2 = lab(qx2, qy2)
                    if (matches(m1, m2, a, b)) {
                        val r = bisect(qx1, qy1, m1, qx2, qy2, m2)
                        if (matches(r[2].toInt(), r[3].toInt(), a, b)) { fx = r[0]; fy = r[1]; dev = hypot(fx - px, fy - py) }
                        else { fx = Double.NaN; fy = 0.0; dev = 0.0 }
                    } else { fx = Double.NaN; fy = 0.0; dev = 0.0 }
                    if (fx.isNaN() && lock == 0) {
                        val ok1 = l1 == a || l1 == b; val ok2 = l2 == a || l2 == b
                        if (ok1 && !ok2) { lock = -1; lockLabel = if (l1 == a) b else a }
                        else if (ok2 && !ok1) { lock = 1; lockLabel = if (l2 == a) b else a }
                    }
                }
                // the sag of the new chord from the turn between it and the one before (curvature = turn / mean length): a bent border gets short steps
                var sagBad = false
                if (!fx.isNaN() && bd.n >= 2) {
                    val ax = x - bd.xs[bd.n - 2]; val ay = y - bd.ys[bd.n - 2]; val la = hypot(ax, ay)
                    val bx = fx - x; val by = fy - y; val lb = hypot(bx, by)
                    if (la >= 8.0 && lb > 1e-6) sagBad = s > 4.0 && abs(ax * by - ay * bx) / (la * lb) * lb * lb / (4.0 * (la + lb)) > 0.5
                }
                if (fx.isNaN() || (dev > 2.5 && s > 3.0)) {
                    if (s > MIN_STEP + 0.1) { s = max(MIN_STEP, s / 2); halved = true; continue }
                    if (fx.isNaN()) { endOf(bd, x, y, tx, ty); return }
                }
                halved = false; lock = 0
                if (near(a, b, fx, fy, 1.5, bd, 3)) { bd.add(fx, fy); return }          // met a line of its own pair (or its own start: a loop)
                bd.add(fx, fy)
                // the tangent: from a vertex about 24 px back (a long baseline), so that a straight border is predicted to a fraction of a pixel
                var k = bd.n - 2
                while (k > bd.tanFrom && hypot(bd.xs[k] - fx, bd.ys[k] - fy) < 24.0) k--
                if (k < bd.tanFrom) k = bd.tanFrom
                val len = hypot(fx - bd.xs[k], fy - bd.ys[k])
                if (len > 0.5) { tx = (fx - bd.xs[k]) / len; ty = (fy - bd.ys[k]) / len }
                x = fx; y = fy
                if (dev <= 2.0) s = min(s * 2, MAX_STEP)
            }
        }

        /** a known junction of both labels ahead of (x, y) along (tx, ty) within [maxDist] */
        fun junctionAhead(a: Int, b: Int, x: Double, y: Double, tx: Double, ty: Double, maxDist: Double): Junction? {
            var best: Junction? = null; var bd = Double.MAX_VALUE
            for (j in junctions) {
                val dx = j.x - x; val dy = j.y - y; val d = hypot(dx, dy)
                if (d < 2.5 || d > maxDist || d >= bd) continue
                if ((dx * tx + dy * ty) < 0.9 * d) continue
                var ha = false; var hb = false
                for (l in j.labels) { if (l == a) ha = true; if (l == b) hb = true }
                if (ha && hb) { best = j; bd = d }
            }
            return best
        }

        /** the end of a line at (x, y) (it was heading along (tx, ty)): look round it, register a junction, start the borders that leave it */
        fun endOf(bd: Builder, x: Double, y: Double, tx: Double, ty: Double) {
            val edge = 5.0
            if (x < edge || y < edge || x > w - 1 - edge || y > h - 1 - edge) {
                // a border that runs into the edge of the view ends on it: continue along the tangent to the edge when it is a few px away
                var tmax = Double.MAX_VALUE
                if (tx > 1e-6) tmax = min(tmax, (w - 1 - x) / tx) else if (tx < -1e-6) tmax = min(tmax, (0 - x) / tx)
                if (ty > 1e-6) tmax = min(tmax, (h - 1 - y) / ty) else if (ty < -1e-6) tmax = min(tmax, (0 - y) / ty)
                if (tmax in 0.0..7.0) bd.add(x + tx * tmax, y + ty * tmax)
                return
            }
            for (j in junctions) if (hypot(j.x - x, j.y - y) < 4.0) { bd.add(j.x, j.y); return }
            cat = 4; val k = 8; val r = 4.0; val r2 = 10.0
            val labs = IntArray(k); val rx = DoubleArray(k); val ry = DoubleArray(k)
            for (i in 0 until k) {
                val ang = 2 * Math.PI * i / k
                rx[i] = x + r * Math.cos(ang); ry[i] = y + r * Math.sin(ang)
                labs[i] = lab(rx[i], ry[i])
            }
            val set = HashSet<Int>(); for (l in labs) if (l != OUT) set.add(l)
            set.add(bd.a); set.add(bd.b)
            if (set.size >= 3) junctions.add(Junction(x, y, set.toIntArray()))
            else corners.add(Corner(bd, x, y, tx, ty))
            for (i in 0 until k) {
                val i2 = (i + 1) % k
                val l = labs[i]; val m = labs[i2]
                if (!wanted(l, m)) continue
                val qx = (rx[i] + rx[i2]) / 2; val qy = (ry[i] + ry[i2]) / 2
                if (near(l, m, qx, qy, 3.5)) continue
                val q = bisect(rx[i], ry[i], l, rx[i2], ry[i2], m)
                val la = q[2].toInt(); val lb = q[3].toInt()
                if (!wanted(la, lb) || near(la, lb, q[0], q[1], 2.0)) continue
                val dx = q[0] - x; val dy = q[1] - y; val dl = hypot(dx, dy)
                if (dl < 0.5) continue
                // a second point of the same border further out, on the same two rays, gives its direction (the radial direction is off when the end is off the junction)
                val a1 = 2 * Math.PI * i / k; val a2 = 2 * Math.PI * i2 / k
                val ux = x + r2 * Math.cos(a1); val uy = y + r2 * Math.sin(a1); val vx = x + r2 * Math.cos(a2); val vy = y + r2 * Math.sin(a2)
                val lu = lab(ux, uy); val lv = lab(vx, vy)
                var sx = Double.NaN; var sy = 0.0
                if (matches(lu, lv, la, lb)) {
                    val q2 = bisect(ux, uy, lu, vx, vy, lv)
                    if (matches(q2[2].toInt(), q2[3].toInt(), la, lb) && hypot(q2[0] - q[0], q2[1] - q[1]) >= 3.0) { sx = q2[0]; sy = q2[1] }
                }
                if (sx.isNaN()) queue.add(Seed(la, lb, x, y, q[0], q[1], dx / dl, dy / dl, Double.NaN, 0.0))
                else { val ddx = sx - q[0]; val ddy = sy - q[1]; val dd = hypot(ddx, ddy); queue.add(Seed(la, lb, x, y, q[0], q[1], ddx / dd, ddy / dd, sx, sy)) }
            }
        }

        /** whether the last point of [l] lies on another line of its pair away from that line's ends: a border of two labels does not branch, so [l] repeats a border that is there already */
        fun endsInside(l: Builder): Boolean {
            val x = l.xs[l.n - 1]; val y = l.ys[l.n - 1]
            for (m in lines) {
                if (m === l || m.a != l.a || m.b != l.b || m.n < 2) continue
                if (hypot(m.xs[0] - x, m.ys[0] - y) < 5.0 || hypot(m.xs[m.n - 1] - x, m.ys[m.n - 1] - y) < 5.0) continue
                for (i in 0 until m.n - 1) if (segDist2(x, y, m.xs[i], m.ys[i], m.xs[i + 1], m.ys[i + 1]) <= 4.0) return true
            }
            return false
        }

        /** [near] for the pair of [own], without the stretch of [own] that ends at ([ex], [ey]): its segments with an end within 12 px of it */
        fun nearBeyond(own: Builder, ex: Double, ey: Double, x: Double, y: Double, tol: Double): Boolean {
            val t2 = tol * tol
            for (l in lines) {
                if (l.a != own.a || l.b != own.b) continue
                for (i in 0 until l.n - 1) {
                    if (l === own && (hypot(l.xs[i] - ex, l.ys[i] - ey) < 12.0 || hypot(l.xs[i + 1] - ex, l.ys[i + 1] - ey) < 12.0)) continue
                    if (segDist2(x, y, l.xs[i], l.ys[i], l.xs[i + 1], l.ys[i + 1]) <= t2) return true
                }
            }
            return false
        }

        /**
         * A line that ends where only its own two labels are is not at its end but at a sharp corner: the border turns back (where the rule changes from one printed cell to the next it
         * can jump sideways by some px). The ring of [endOf] took the border's other leg, which runs close beside the line that ends, for that line and dropped it: the border then stopped
         * in mid-air. Here a finer ring looks for the crossings of the pair, the one the line came in by (behind the end and on the line) is left out (where the next corner is close the ring may miss it), and the border is followed from the others.
         */
        fun cornerOf(bd: Builder, x: Double, y: Double, tx: Double, ty: Double) {
            if (!wanted(bd.a, bd.b)) return
            cat = 4; val k = 24; val r = 5.0
            val labs = IntArray(k) { lab(x + r * Math.cos(2 * Math.PI * it / k), y + r * Math.sin(2 * Math.PI * it / k)) }
            for (l in labs) if (l != bd.a && l != bd.b) return      // a third region (or the edge) just outside the ring of [endOf]: a junction, not a corner
            var back = -1; var backDist = 1.5
            val at = ArrayList<DoubleArray>()
            for (i in 0 until k) {
                val i2 = (i + 1) % k
                if (!matches(labs[i], labs[i2], bd.a, bd.b)) continue
                val a1 = 2 * Math.PI * i / k; val a2 = 2 * Math.PI * i2 / k
                val q = bisect(x + r * Math.cos(a1), y + r * Math.sin(a1), labs[i], x + r * Math.cos(a2), y + r * Math.sin(a2), labs[i2])
                val dx = q[0] - x; val dy = q[1] - y; val dl = hypot(dx, dy)
                if (dl < 0.5) continue
                if (dx * tx + dy * ty < 0) {
                    var d = Double.MAX_VALUE
                    for (s in 0 until bd.n - 1) d = min(d, segDist2(q[0], q[1], bd.xs[s], bd.ys[s], bd.xs[s + 1], bd.ys[s + 1]))
                    d = Math.sqrt(d)
                    if (d < backDist) { back = at.size; backDist = d }
                }
                at.add(doubleArrayOf(q[0], q[1], dx / dl, dy / dl))
            }
            for ((i, o) in at.withIndex()) if (i != back && !nearBeyond(bd, x, y, o[0], o[1], 2.0)) queue.add(Seed(bd.a, bd.b, x, y, o[0], o[1], o[2], o[3], Double.NaN, 0.0, bd))
        }

        /** a posteriori: every segment of 10 px or more is checked at its midpoint (the border there, found as at any step); a midpoint more than 0.6 px off the chord becomes a vertex, recursively */
        fun refine(l: Builder) {
            if (l.n < 2) return
            val ox = ArrayList<Double>(); val oy = ArrayList<Double>()
            ox.add(l.xs[0]); oy.add(l.ys[0])
            cat = 7
            for (i in 0 until l.n - 1) subdivide(l, l.xs[i], l.ys[i], l.xs[i + 1], l.ys[i + 1], 0, ox, oy)
            l.xs = DoubleArray(ox.size) { ox[it] }; l.ys = DoubleArray(oy.size) { oy[it] }; l.n = ox.size
        }

        private fun subdivide(l: Builder, x0: Double, y0: Double, x1: Double, y1: Double, depth: Int, ox: ArrayList<Double>, oy: ArrayList<Double>) {
            val len = hypot(x1 - x0, y1 - y0)
            if (len >= 10.0 && depth < 7 && evals < MAX_EVALS) {
                val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2; val nx = -(y1 - y0) / len; val ny = (x1 - x0) / len
                var d = 1.2
                while (d < 20.0) {
                    val q1 = lab(mx + d * nx, my + d * ny); val q2 = lab(mx - d * nx, my - d * ny)
                    if (matches(q1, q2, l.a, l.b)) {
                        val r = bisect(mx + d * nx, my + d * ny, q1, mx - d * nx, my - d * ny, q2)
                        if (matches(r[2].toInt(), r[3].toInt(), l.a, l.b) && abs((r[0] - mx) * nx + (r[1] - my) * ny) > 0.6) {
                            subdivide(l, x0, y0, r[0], r[1], depth + 1, ox, oy)
                            subdivide(l, r[0], r[1], x1, y1, depth + 1, ox, oy)
                            return
                        }
                        break
                    }
                    d *= 2.5
                }
            }
            ox.add(x1); oy.add(y1)
        }

        /**
         * The simplest curve the points of a line support. The function is only asked at whole pixels, so every traced point is off the true border by up to
         * about half a pixel, at random: joining the points (even thinned at 0.35 px) draws that noise as small kinks. Here the points are cut into the
         * fewest runs that each lie within [FIT_TOL] px of one straight line (total least squares through the points, weighted by the length they stand
         * for); a run becomes one straight segment on that fitted line, adjacent runs meet at the intersection of their lines (a corner) or, when nearly
         * parallel (a gentle bend), at the mean of their two projections. A border that is straight in the function therefore comes out as one exact
         * segment, a bent one as a few segments with small turns, which the drawing joins by a smooth curve. The ends found by a ring at a junction
         * (+-2 px) are not used for the fit; [solveJunctions] places them.
         */
        fun fit(l: Builder) {
            val n = l.n
            if (n < 2) return
            var raw = 0.0; for (i in 0 until n - 1) raw += hypot(l.xs[i + 1] - l.xs[i], l.ys[i + 1] - l.ys[i])
            if (raw < 12.0) return         // a stub (a tongue of a region at a junction): nothing to smooth, and a fit would flatten it
            val w = DoubleArray(n)
            for (i in 0 until n - 1) { val len = hypot(l.xs[i + 1] - l.xs[i], l.ys[i + 1] - l.ys[i]); w[i] += len / 2 + 0.5; w[i + 1] += len / 2 + 0.5 }
            var s = 0; var e = n - 1
            if (n >= 4) {
                for (j in junctions) {
                    if (s == 0 && hypot(j.x - l.xs[0], j.y - l.ys[0]) < 6.0) s = 1
                    if (e == n - 1 && hypot(j.x - l.xs[n - 1], j.y - l.ys[n - 1]) < 6.0) e = n - 2
                }
            }
            val pi = ArrayList<IntArray>(); val pl = ArrayList<DoubleArray>()
            fun cut(i: Int, j: Int) {
                var sw = 0.0; var cx = 0.0; var cy = 0.0
                for (k in i..j) { sw += w[k]; cx += w[k] * l.xs[k]; cy += w[k] * l.ys[k] }
                cx /= sw; cy /= sw
                var sxx = 0.0; var sxy = 0.0; var syy = 0.0
                for (k in i..j) { val dx = l.xs[k] - cx; val dy = l.ys[k] - cy; sxx += w[k] * dx * dx; sxy += w[k] * dx * dy; syy += w[k] * dy * dy }
                val th = 0.5 * Math.atan2(2 * sxy, sxx - syy); val ux = Math.cos(th); val uy = Math.sin(th)
                var worst = -1; var wr = 0.0; var maxR = 0.0; var ss = 0.0
                for (k in i..j) {
                    val r = abs(-uy * (l.xs[k] - cx) + ux * (l.ys[k] - cy))
                    if (r > maxR) maxR = r; ss += w[k] * r * r
                    if (k > i && k < j && r >= wr) { wr = r; worst = k }
                }
                if (j - i >= 2 && (maxR > minOf(FIT_TOL, 0.4 + 0.03 * hypot(l.xs[j] - l.xs[i], l.ys[j] - l.ys[i])) || Math.sqrt(ss / sw) > FIT_RMS) && worst > 0) { cut(i, worst); cut(worst, j); return }
                pi.add(intArrayOf(i, j)); pl.add(doubleArrayOf(cx, cy, ux, uy))
            }
            cut(s, e)
            fun proj(L: DoubleArray, x: Double, y: Double): DoubleArray { val t = (x - L[0]) * L[2] + (y - L[1]) * L[3]; return doubleArrayOf(L[0] + t * L[2], L[1] + t * L[3]) }
            val ox = ArrayList<Double>(); val oy = ArrayList<Double>()
            // the start: the end vertex is put on the first line, unless it is far off it (a real bend right at the junction: then it stays, and the first line's last vertex is added)
            var keep0 = false; var keep1 = false
            val p0 = proj(pl[0], l.xs[0], l.ys[0])
            if (s == 1 && hypot(p0[0] - l.xs[0], p0[1] - l.ys[0]) > 2.5) { keep0 = true; ox.add(l.xs[0]); oy.add(l.ys[0]); val q = proj(pl[0], l.xs[1], l.ys[1]); ox.add(q[0]); oy.add(q[1]) }
            else { ox.add(p0[0]); oy.add(p0[1]) }
            for (p in 1 until pi.size) {
                val k = pi[p][0]; val a = pl[p - 1]; val b = pl[p]
                val cr = a[2] * b[3] - a[3] * b[2]
                var x = 0.0; var y = 0.0
                var done = false
                if (abs(cr) > 0.12) {
                    val t = ((b[0] - a[0]) * b[3] - (b[1] - a[1]) * b[2]) / cr
                    x = a[0] + t * a[2]; y = a[1] + t * a[3]
                    done = hypot(x - l.xs[k], y - l.ys[k]) <= 1.6
                }
                if (!done && abs(cr) > 0.25) { x = l.xs[k]; y = l.ys[k]; done = true }
                if (!done) { val q1 = proj(a, l.xs[k], l.ys[k]); val q2 = proj(b, l.xs[k], l.ys[k]); x = (q1[0] + q2[0]) / 2; y = (q1[1] + q2[1]) / 2 }
                ox.add(x); oy.add(y)
            }
            val last = pl[pl.size - 1]
            val pe = proj(last, l.xs[n - 1], l.ys[n - 1])
            if (e == n - 2 && hypot(pe[0] - l.xs[n - 1], pe[1] - l.ys[n - 1]) > 2.5) { keep1 = true; val q = proj(last, l.xs[n - 2], l.ys[n - 2]); ox.add(q[0]); oy.add(q[1]); ox.add(l.xs[n - 1]); oy.add(l.ys[n - 1]) }
            else { ox.add(pe[0]); oy.add(pe[1]) }
            fun supported(p: Int): Boolean { val r = pi[p]; return r[1] - r[0] >= 2 && hypot(l.xs[r[1]] - l.xs[r[0]], l.ys[r[1]] - l.ys[r[0]]) >= 16.0 }
            l.end0 = if (!keep0 && supported(0)) pl[0] else null
            l.end1 = if (!keep1 && supported(pi.size - 1)) pl[pl.size - 1] else null
            l.xs = DoubleArray(ox.size) { ox[it] }; l.ys = DoubleArray(oy.size) { oy[it] }; l.n = ox.size
        }

        /**
         * Where three regions meet, the lines that end there (their ends within 6 px of the junction the ring found) are put on one point: the intersection (least
         * squares) of the lines through their last stretches, if it lies within 7 px of the ring's center and the lines are not nearly parallel.
         */
        fun solveJunctions() {
            for (j in junctions) {
                val ends = ArrayList<IntArray>()
                for ((li, l) in lines.withIndex()) {
                    if (l.n < 2 || !(j.labels.contains(l.a) && j.labels.contains(l.b))) continue
                    if (hypot(l.xs[0] - j.x, l.ys[0] - j.y) < 6.0) ends.add(intArrayOf(li, 0))
                    if (hypot(l.xs[l.n - 1] - j.x, l.ys[l.n - 1] - j.y) < 6.0) ends.add(intArrayOf(li, 1))
                }
                if (ends.size < 3) continue
                var a11 = 0.0; var a12 = 0.0; var a22 = 0.0; var b1 = 0.0; var b2 = 0.0; var used = 0
                for (e in ends) {
                    val l = lines[e[0]]; val ie = if (e[1] == 0) 0 else l.n - 1; val step = if (e[1] == 0) 1 else -1
                    val fl = if (e[1] == 0) l.end0 else l.end1
                    val nx: Double; val ny: Double; val c: Double
                    if (fl != null) { nx = -fl[3]; ny = fl[2]; c = nx * fl[0] + ny * fl[1] }
                    else {
                        var k = ie + step
                        while (k + step in 0 until l.n && hypot(l.xs[k] - l.xs[ie], l.ys[k] - l.ys[ie]) < 10.0) k += step
                        val dx = l.xs[ie] - l.xs[k]; val dy = l.ys[ie] - l.ys[k]; val len = hypot(dx, dy)
                        if (len < 3.0) continue
                        nx = -dy / len; ny = dx / len; c = nx * l.xs[k] + ny * l.ys[k]
                    }
                    a11 += nx * nx; a12 += nx * ny; a22 += ny * ny; b1 += nx * c; b2 += ny * c; used++
                }
                if (used < 3) continue
                val det = a11 * a22 - a12 * a12; val tr = a11 + a22
                if (4 * det / (tr * tr) < 0.15) continue
                val px = (a22 * b1 - a12 * b2) / det; val py = (a11 * b2 - a12 * b1) / det
                if (hypot(px - j.x, py - j.y) > 7.0) continue
                var off = 0.0
                for (e in ends) { val fl = (if (e[1] == 0) lines[e[0]].end0 else lines[e[0]].end1) ?: continue; off = maxOf(off, abs(-fl[3] * (px - fl[0]) + fl[2] * (py - fl[1]))) }
                if (off > 1.5) continue
                var moved = 0.0
                for (e in ends) { val l = lines[e[0]]; val ie = if (e[1] == 0) 0 else l.n - 1; moved = maxOf(moved, hypot(px - l.xs[ie], py - l.ys[ie])) }
                if (moved > 2.0) continue
                for (e in ends) { val l = lines[e[0]]; val ie = if (e[1] == 0) 0 else l.n - 1; l.xs[ie] = px; l.ys[ie] = py }
            }
        }

        fun result(): RegionBorders {
            for (l in lines) refine(l)
            val legacy = legacyThinning
            if (!legacy) for (l in lines) fit(l)
            solveJunctions()
            val out = ArrayList<Line>()
            for (l in lines) {
                if (l.n < 2) continue
                var m = l.n; var kx = l.xs; var ky = l.ys
                if (legacy) {
                    // the former thinning (Douglas-Peucker at 0.35 px on the traced points), kept for comparison
                    val keep = BooleanArray(l.n); keep[0] = true; keep[l.n - 1] = true
                    val stack = ArrayList<IntArray>(); stack.add(intArrayOf(0, l.n - 1))
                    while (stack.isNotEmpty()) {
                        val seg = stack.removeAt(stack.size - 1)
                        var worst = -1; var wd = 0.1225
                        for (i in seg[0] + 1 until seg[1]) { val dd = segDist2(l.xs[i], l.ys[i], l.xs[seg[0]], l.ys[seg[0]], l.xs[seg[1]], l.ys[seg[1]]); if (dd > wd) { wd = dd; worst = i } }
                        if (worst >= 0) { keep[worst] = true; stack.add(intArrayOf(seg[0], worst)); stack.add(intArrayOf(worst, seg[1])) }
                    }
                    m = 0; for (i in 0 until l.n) if (keep[i]) m++
                    kx = DoubleArray(m); ky = DoubleArray(m); var q = 0
                    for (i in 0 until l.n) if (keep[i]) { kx[q] = l.xs[i]; ky[q] = l.ys[i]; q++ }
                }
                var tl = 0.0; for (i in 1 until m) tl += hypot(kx[i] - kx[i - 1], ky[i] - ky[i - 1])
                if (tl >= 2.0) out.add(Line(l.a, l.b, FloatArray(m) { kx[it].toFloat() }, FloatArray(m) { ky[it].toFloat() }))
            }
            return RegionBorders(w, h, out, junctions.map { floatArrayOf(it.x.toFloat(), it.y.toFloat()) }, evals, complete, byCat, sameField())
        }
    }
}

/** The decision function as [RegionBorders] sees it: the label (any Int but [RegionBorders.OUT]) a touch at pixel (x, y) gets. (An interface, not a Kotlin function type: no boxing per call.) */
fun interface Decision { fun at(x: Int, y: Int): Int }
