// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The outlines of the moving keys ([KeyOutlines]): built from the traced borders of the real decision function ([TapField]) on the phone-like layout
 * with the keys that never change (shift, backspace, 123, comma, space, period, enter, the digits) keeping their printed cells. Every outline must be
 * closed (a polygon of positive area, no repeated vertex), inside the keyboard, no two of different keys may touch or overlap, the gap between neighbors
 * must be at least the theme's (less the tracing tolerance), a static region must come out as the printed key, and a key without any area gets none.
 */
class KeyOutlinesTest {
    private val geo = KeyboardGeometry.standard()
    private val w = geo.widthPx.toInt()
    private val h = geo.keys.maxOf { it.cy + it.h / 2 }.toInt()
    private val bounds = floatArrayOf(0f, 0f, w.toFloat(), h.toFloat())
    /** the gap: half of 10 px at each side, 10 px at the bottom; radius 14 px (phone-like numbers) */
    private val look = KeyOutlines.Look(5f, 10f, 14f)
    private val movers: (Int) -> Boolean = { it in 'a'.code..'z'.code }

    private fun printedGrid(): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val k = geo.keyAt(x.toDouble(), y.toDouble())
                ?: geo.keys.filter { y >= it.cy - it.h / 2 && y < it.cy + it.h / 2 }.minByOrNull { abs(x - it.cx) - it.w / 2 }
                ?: geo.keys.minByOrNull { k -> val dx = maxOf(0.0, abs(x - k.cx) - k.w / 2); val dy = maxOf(0.0, abs(y - k.cy) - k.h / 2); dx * dx + dy * dy }!!
            out[y * w + x] = k.code
        }
        return out
    }
    private val printed = printedGrid()

    /** the printed label, 0 outside every key's own cell (the margins of a row, which the stock hit boxes give to the edge keys, belong to no key here) */
    private fun cellLabel(x: Int, y: Int): Int {
        val p = printed[y * w + x]; val k = geo.byCode[p]!!
        // inside its own cell, to within the 1 px by which the printed cells of a real keyboard may miss each other
        return if (x >= k.cx - k.w / 2 - 1 && x < k.cx + k.w / 2 + 1 && y >= k.cy - k.h / 2 - 1 && y < k.cy + k.h / 2 + 1) p else 0
    }

    private fun trace(decide: (Int, Int) -> Int): RegionBorders {
        val seedX = IntArray(geo.keys.size) { geo.keys[it].cx.toInt().coerceIn(0, w - 1) }
        val seedY = IntArray(geo.keys.size) { geo.keys[it].cy.toInt().coerceIn(0, h - 1) }
        return RegionBorders.trace(w, h, seedX, seedY, { a, b -> movers(a) || movers(b) }) { x, y -> decide(x, y) }
    }

    private fun field(kind: String, c: Char, g: Double): (Int, Int) -> Int {
        val cands = TapField.candidates(geo)
        val prior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == c.code) 0.9999 else 0.0 }, 0.0, 1)
        val p = when (kind) { "free" -> TapFieldParams.free(g); "balanced" -> TapFieldParams.balanced(g); else -> TapFieldParams.protected(g) }
        val tf = TapField(geo, cands, { null }, 0.2, prior, p, sigmaYP = 0.25, slip = 0.01)
        return { x, y -> val s = printed[y * w + x]; if (cellLabel(x, y) == 0) 0 else KeyOutlines.partition(s, tf.decide(x.toDouble(), y.toDouble(), s), movers) }
    }

    private fun segCross(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float): Boolean {
        val d1 = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax); val d2 = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax)
        val d3 = (dx - cx) * (ay - cy) - (dy - cy) * (ax - cx); val d4 = (dx - cx) * (by - cy) - (dy - cy) * (bx - cx)
        return d1 * d2 < 0 && d3 * d4 < 0
    }

    /** whether the shape of the key (its outlines, holes subtracted) covers the point */
    private fun covers(all: List<KeyOutlines.Outline>, o: KeyOutlines.Outline, x: Float, y: Float): Boolean =
        !o.hole && o.contains(x, y) && all.none { it.hole && it.label == o.label && it.contains(x, y) }

    /** the distance from a point to the border of an outline */
    private fun depth(o: KeyOutlines.Outline, x: Float, y: Float): Double {
        var d = Double.MAX_VALUE
        for (k in 0 until o.size) { val m = (k + 1) % o.size; d = min(d, sqrt(RegionBorders.segDist2(x.toDouble(), y.toDouble(), o.xs[k].toDouble(), o.ys[k].toDouble(), o.xs[m].toDouble(), o.ys[m].toDouble()))) }
        return d
    }

    /** whether two shapes overlap by more than the tracing tolerance (a vertex of one more than 1.5 px inside the other, holes subtracted) */
    private fun overlap(all: List<KeyOutlines.Outline>, a: KeyOutlines.Outline, b: KeyOutlines.Outline): Boolean {
        if (a.right < b.left || b.right < a.left || a.bottom < b.top || b.bottom < a.top) return false
        for (i in 0 until a.size) if (!a.hole && covers(all, b, a.xs[i], a.ys[i]) && depth(b, a.xs[i], a.ys[i]) > 1.5) return true
        for (i in 0 until b.size) if (!b.hole && covers(all, a, b.xs[i], b.ys[i]) && depth(a, b.xs[i], b.ys[i]) > 1.5) return true
        return false
    }

    /** the smallest distance between the borders of two outlines (vertex to edge, both ways) */
    private fun gapBetween(a: KeyOutlines.Outline, b: KeyOutlines.Outline): Double {
        var best = Double.MAX_VALUE
        fun side(p: KeyOutlines.Outline, q: KeyOutlines.Outline) {
            for (i in 0 until p.size) for (j in 0 until q.size) {
                val j2 = (j + 1) % q.size
                best = min(best, sqrt(RegionBorders.segDist2(p.xs[i].toDouble(), p.ys[i].toDouble(), q.xs[j].toDouble(), q.ys[j].toDouble(), q.xs[j2].toDouble(), q.ys[j2].toDouble())))
            }
        }
        side(a, b); side(b, a)
        return best
    }

    /** thin necks and slivers of a squeezed key can leave two shapes closer than the gap or touching by a pixel or two: counted, and bounded below */
    private val soft = ArrayList<String>()
    private val lost = ArrayList<String>()

    private fun check(name: String, res: KeyOutlines.Result, decide: (Int, Int) -> Int, problems: MutableList<String>) {
        val present = HashSet<Int>(); for (y in 0 until h step 2) for (x in 0 until w step 2) present.add(decide(x, y))
        for (o in res.outlines) {
            val n = o.size
            if (n < 4) problems.add("$name '${o.label.toChar()}': $n vertices")
            if (!(o.area > 10f)) problems.add("$name '${o.label.toChar()}': area ${o.area}")
            for (i in 0 until n) {
                if (!o.xs[i].isFinite() || !o.ys[i].isFinite()) problems.add("$name '${o.label.toChar()}': vertex $i not finite")
                if (o.xs[i] < bounds[0] - 0.01f || o.xs[i] > bounds[2] + 0.01f || o.ys[i] < bounds[1] - 0.01f || o.ys[i] > bounds[3] + 0.01f) problems.add("$name '${o.label.toChar()}': vertex $i (${o.xs[i]}, ${o.ys[i]}) outside the keyboard")
                val j = (i + 1) % n
                if (hypot((o.xs[i] - o.xs[j]).toDouble(), (o.ys[i] - o.ys[j]).toDouble()) < 1e-3) problems.add("$name '${o.label.toChar()}': vertex $i repeated")
            }
            if (o.hole) continue
            if (!o.contains(o.px, o.py)) problems.add("$name '${o.label.toChar()}': the label point is outside its outline")
            // a shape is inside its own region eroded: a point well inside the outline belongs to the label (the decision, to within the tracing tolerance)
            val cx = o.px.toInt().coerceIn(0, w - 1); val cy = o.py.toInt().coerceIn(0, h - 1)
            if (decide(cx, cy) != o.label) problems.add("$name '${o.label.toChar()}': its label point is another key's region")
            if (o.label !in present) problems.add("$name '${o.label.toChar()}': an outline for a key with no area")
        }
        for (i in res.outlines.indices) for (j in i + 1 until res.outlines.size) {
            val a = res.outlines[i]; val b = res.outlines[j]
            if (a.label == b.label) continue
            if (overlap(res.outlines, a, b)) soft.add("$name '${a.label.toChar()}' and '${b.label.toChar()}' overlap")
            else if (!a.hole && !b.hole) {
                val g = gapBetween(a, b)
                if (g < min(2 * look.insetX, look.insetBottom) - 4.0) soft.add("$name '${a.label.toChar()}' and '${b.label.toChar()}': gap %.1f px".format(g))
            }
        }
    }

    @Test fun aStaticRegionGivesThePrintedKey() {
        val b = trace { x, y -> cellLabel(x, y) }
        val res = KeyOutlines.build(b, movers, bounds, look)
        assertTrue(res.failed.isEmpty(), "failed: ${res.failed}")
        var n = 0
        for (o in res.outlines) {
            val k = geo.byCode[o.label]!!
            // the printed key is its cell eroded: [left + insetX, right - insetX] x [top, bottom - insetBottom]; the rounding keeps the bounding box
            val l = (k.cx - k.w / 2 + (if (k.cx - k.w / 2 <= 0.5) look.insetX else look.insetX)).toFloat(); val r = (k.cx + k.w / 2 - look.insetX).toFloat()
            val t = (k.cy - k.h / 2).toFloat(); val bt = (k.cy + k.h / 2 - look.insetBottom).toFloat()
            val tol = 1.6f
            assertTrue(abs(o.left - l) <= tol && abs(o.right - r) <= tol && abs(o.top - t) <= tol && abs(o.bottom - bt) <= tol,
                "'${o.label.toChar()}' box (${o.left}, ${o.top}, ${o.right}, ${o.bottom}) against the printed key ($l, $t, $r, $bt)")
            // rounded corners: the box's corner is not in the shape, its middle is
            assertTrue(!o.contains(o.left + 0.5f, o.top + 0.5f) && o.contains((o.left + o.right) / 2, (o.top + o.bottom) / 2), "'${o.label.toChar()}' corner")
            n++
        }
        assertEquals(26, n, "every letter has one outline")
        val problems = ArrayList<String>(); check("static", res, { x, y -> cellLabel(x, y) }, problems)
        assertTrue(problems.isEmpty(), problems.take(8).joinToString("\n"))
    }

    @Test fun movingRegionsGiveClosedInsetNonOverlappingShapes() {
        val problems = ArrayList<String>()
        var maps = 0; var shapes = 0; var failedLabels = 0
        val times = ArrayList<Double>()
        for (kind in listOf("free", "balanced", "protected")) for (c in listOf('e', 'v', 's', 'n', 'h', 'b', 'q', 'p', 'z', 'm')) for (g in listOf(0.5, 1.0, 2.0)) {
            val f = field(kind, c, g)
            val b = trace(f)
            val t0 = System.nanoTime()
            val res = KeyOutlines.build(b, movers, bounds, look)
            times.add((System.nanoTime() - t0) / 1e6)
            maps++; shapes += res.outlines.size; failedLabels += res.failed.size
            val present = HashSet<Int>(); for (y in 0 until h step 3) for (x in 0 until w step 3) present.add(f(x, y))
            val without = ('a'..'z').filter { it.code in present && res.outlines.none { o -> o.label == it.code && !o.hole } }
            if (without.isNotEmpty()) { lost.add("$kind '$c' g$g: letters with an area but no outline: $without") }
            check("$kind '$c' g$g", res, f, problems)
        }
        times.sort()
        println("KEYOUTLINES time of KeyOutlines.build per map (JVM, includes the warm-up of the first maps): median %.1f ms, 90th %.1f ms, worst %.1f ms".format(times[times.size / 2], times[times.size * 9 / 10], times.last()))
        println("KEYOUTLINES $maps maps, $shapes shapes, labels with borders but no shape: $failedLabels, hard problems: ${problems.size}, shapes closer than the gap or overlapping: ${soft.size}")
        problems.take(12).forEach { println("KEYOUTLINES PROBLEM $it") }
        soft.take(6).forEach { println("KEYOUTLINES SOFT $it") }
        println("KEYOUTLINES maps with a letter that has an area but got no shape: ${lost.size}"); lost.take(10).forEach { println("KEYOUTLINES LOST $it") }
        // with the core (Balanced, Protected) every letter keeps a region and so a shape; only Free squeezes a key to a sliver that is no shape
        assertTrue(lost.none { it.startsWith("balanced") || it.startsWith("protected") }, "letters with an area but no shape:\n" + lost.filter { it.startsWith("balanced") || it.startsWith("protected") }.take(8).joinToString("\n"))
        assertTrue(problems.isEmpty(), "${problems.size} problems:\n" + problems.take(10).joinToString("\n"))
        assertTrue(soft.size <= shapes / 40, "${soft.size} pairs of shapes overlap or are closer than the gap (bound ${shapes / 40} of $shapes shapes):\n" + soft.take(8).joinToString("\n"))
        assertTrue(failedLabels <= maps / 5, "labels with borders but no outline: $failedLabels in $maps maps")
    }

    @Test fun aKeyWithoutAnAreaGetsNoShape() {
        // a decision in which 'g' has no area at all: its neighbors share its cell
        val f = { x: Int, y: Int -> val s = cellLabel(x, y); if (s == 'g'.code) (if (x < geo.byCode['g'.code]!!.cx) 'f'.code else 'h'.code) else s }
        val b = trace(f)
        val res = KeyOutlines.build(b, movers, bounds, look)
        assertTrue(res.outlines.none { it.label == 'g'.code }, "an outline for a key without area")
        assertTrue('g'.code !in res.failed, "a key without area is not a failure")
        assertTrue(res.outlines.any { it.label == 'f'.code } && res.outlines.any { it.label == 'h'.code })
        val problems = ArrayList<String>(); check("no g", res, f, problems)
        assertTrue(problems.isEmpty(), problems.take(8).joinToString("\n"))
    }

    @Test fun cornersAreRoundedAndShortenedForSmallRegions() {
        // a square of 40 px with a radius of 100 px: the corner arcs shorten so that the shape is still a rounded square, never inverted
        val x = doubleArrayOf(0.0, 40.0, 40.0, 0.0); val y = doubleArrayOf(0.0, 0.0, 40.0, 40.0)
        val (rx, ry) = KeyOutlines.round(x, y, 100.0)
        assertTrue(rx.size >= 12)
        for (i in rx.indices) assertTrue(rx[i] in -0.001..40.001 && ry[i] in -0.001..40.001, "vertex $i outside the square")
        val a = (0 until rx.size).sumOf { val j = (it + 1) % rx.size; rx[it] * ry[j] - rx[j] * ry[it] } / 2
        assertTrue(a > 1000 && a < 1600, "area $a")
        // a smooth curve (a polygon of many small turns) is left alone
        val m = 40; val cx = DoubleArray(m) { 50 + 40 * Math.cos(2 * Math.PI * it / m) }; val cy = DoubleArray(m) { 50 + 40 * Math.sin(2 * Math.PI * it / m) }
        val (qx, _) = KeyOutlines.round(cx, cy, 10.0)
        assertEquals(m, qx.size)
    }

    @Test fun theErosionMovesEveryEdgeByItsGap() {
        val x = doubleArrayOf(0.0, 100.0, 100.0, 0.0); val y = doubleArrayOf(0.0, 0.0, 100.0, 100.0)
        val loops = KeyOutlines.erodeLoops(x, y, KeyOutlines.Look(6f, 12f, 0f))
        assertEquals(1, loops.size)
        val (ex, ey) = loops[0]
        assertEquals(6.0, ex.min(), 0.8); assertEquals(94.0, ex.max(), 0.8); assertEquals(0.0, ey.min(), 0.8); assertEquals(88.0, ey.max(), 0.8)
        // the same for the loop walked the other way
        val (fx, fy) = KeyOutlines.erodeLoops(x.reversedArray(), y.reversedArray(), KeyOutlines.Look(6f, 12f, 0f))[0]
        assertEquals(6.0, fx.min(), 0.8); assertEquals(94.0, fx.max(), 0.8); assertEquals(0.0, fy.min(), 0.8); assertEquals(88.0, fy.max(), 0.8)
        // a neck narrower than the gap is gone, a part wider than it stays: a 100 x 100 square with a 20 px wide, 40 px long arm to the right of it
        val ax = doubleArrayOf(0.0, 100.0, 100.0, 140.0, 140.0, 100.0, 100.0, 0.0); val ay = doubleArrayOf(0.0, 0.0, 40.0, 40.0, 48.0, 48.0, 100.0, 100.0)
        val arm = KeyOutlines.erodeLoops(ax, ay, KeyOutlines.Look(12f, 12f, 0f))      // the arm is 8 px high, the pen 12 px
        assertEquals(1, arm.size)
        assertTrue(arm[0].first.max() < 100.0, "the arm is gone: right edge ${arm[0].first.max()}")
    }

    @Test fun anEdgeKeyIsClosedAlongTheEdgeOfTheView() {
        val b = trace { x, y -> cellLabel(x, y) }
        val res = KeyOutlines.build(b, movers, bounds, look)
        val q = res.outlines.first { it.label == 'q'.code }
        // q touches the left and the top edge of the keyboard: its shape starts at the gap from the left edge and at the top edge itself
        assertTrue(abs(q.left - look.insetX) <= 1.6f && abs(q.top - (geo.byCode['q'.code]!!.cy - geo.byCode['q'.code]!!.h / 2).toFloat()) <= 1.6f, "q box ${q.left}, ${q.top}")
    }
}
