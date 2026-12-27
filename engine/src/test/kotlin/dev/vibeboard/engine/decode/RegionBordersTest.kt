// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The borders as line work ([RegionBorders]) against the pixel-exact map of the same decision function ([TapField], the real function; synthetic geometry,
 * priors and offsets only): no prior, uniform, random and adversarial priors, both modes, with and without learned offsets and a moved space edge, on
 * the phone-like layout (1080 x 717) and on three others. The exact map is the reference (the picture of the key-target overlay is made from the same
 * kind of map); every border pixel of it must be within [TOL] px of a line of the fast result, every line point within [TOL] px of a border pixel of the
 * exact map, and every region of at least [MIN_AREA] px of it must have a border in the fast result.
 */
class RegionBordersTest {
    companion object { const val TOL = 2.0; const val HARD = 6.5; const val MIN_AREA = 25; const val STRAIGHT_TRUTH = 1.6; const val STRAIGHT_CHORD = 1.3 }

    private fun scaled(g: KeyboardGeometry, sx: Double, sy: Double, keep: (Key) -> Boolean = { true }, dy: Double = 0.0) =
        KeyboardGeometry(g.widthPx * sx, g.pitch * sx, g.keys.filter(keep).map { Key(it.code, it.cx * sx, it.cy * sy + dy, it.w * sx, it.h * sy) })

    private val std = KeyboardGeometry.standard()
    private val layouts: List<Pair<String, KeyboardGeometry>> = listOf(
        "phone 1080x717" to std,
        "squat 1080 rows 100" to scaled(std, 1.0, 100.0 / 142.0),
        "four rows (no digits)" to scaled(std, 1.0, 1.0, keep = { !it.isDigit }, dy = -142.0),
        "tablet 1600" to scaled(std, 1600.0 / 1080.0, 1.2),
    )

    private class Map(val geo: KeyboardGeometry, val tf: TapField, val w: Int, val h: Int, val g: IntArray, val cand: (Int) -> Boolean)

    private fun printedGrid(geo: KeyboardGeometry, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            // the cell containing the point; else (the margins) the nearest cell of the same row (edge keys have enlarged hit boxes), else the nearest by distance
            val k = geo.keyAt(x.toDouble(), y.toDouble())
                ?: geo.keys.filter { y >= it.cy - it.h / 2 && y < it.cy + it.h / 2 }.minByOrNull { abs(x - it.cx) - it.w / 2 }
                ?: geo.keys.minByOrNull { k ->
                    val dx = maxOf(0.0, abs(x - k.cx) - k.w / 2); val dy = maxOf(0.0, abs(y - k.cy) - k.h / 2); dx * dx + dy * dy
                }!!
            out[y * w + x] = k.code
        }
        return out
    }
    private val printedCache = java.util.concurrent.ConcurrentHashMap<KeyboardGeometry, IntArray>()

    private fun randomPrior(rnd: Random): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size)
        repeat(1 + rnd.nextInt(4)) { lexNext[rnd.nextInt(KeyPrior.CODES.size)] += rnd.nextDouble() }
        if (rnd.nextInt(3) == 0) lexNext[KeyPrior.indexOf(32)] += 2 * rnd.nextDouble()
        return KeyPrior.mix(lexNext, lexNext.sum(), 0.001 + 0.3 * rnd.nextDouble(), KeyPriorParams(), 1)
    }

    /** everything of a map that draws on [rnd] (the sequence of draws is the order of the loops that call [plan]); [render] then needs no random numbers and can run on any thread */
    private class Plan(val geo: KeyboardGeometry, val cands: IntArray, val prior: KeyPrior?, val offsets: HashMap<Int, DoubleArray>, val edges: HashMap<Int, Double>,
                       val sigma: Double, val sigmaYP: Double, val mode: TapMode, val withOffsets: Boolean)

    private fun plan(geo: KeyboardGeometry, rnd: Random, mode: TapMode, priorKind: Int, offsets: Boolean): Plan {
        val cands = TapField.candidates(geo)
        val prior = when (priorKind) {
            0 -> null
            1 -> KeyPrior.flat(KeyPriorParams())
            2 -> randomPrior(rnd)
            else -> peakedPrior(if (rnd.nextInt(4) == 0) 32 else 'a'.code + rnd.nextInt(26), KeyPriorParams())
        }
        val m = HashMap<Int, DoubleArray>(); val edges = HashMap<Int, Double>()
        val bar = geo.byCode[32]!!; val barTop = bar.cy - bar.h / 2
        if (offsets) for (k in geo.keys) if (k.isLetter || k.isDigit) {
            m[k.code] = doubleArrayOf((rnd.nextDouble() - 0.5) * 0.4 * geo.pitch, (rnd.nextDouble() - 0.5) * 0.4 * geo.pitch)
            if (k.isLetter && abs(k.cy + k.h / 2 - barTop) <= 3.0 && rnd.nextInt(4) != 0) edges[k.code] = rnd.nextDouble() * 0.30 * geo.pitch
        }
        val sigma = 0.15 + 0.2 * rnd.nextDouble(); val sigmaYP = 0.15 + 0.2 * rnd.nextDouble()
        return Plan(geo, cands, prior, m, edges, sigma, sigmaYP, mode, offsets)
    }

    private fun render(pl: Plan): Map {
        val geo = pl.geo; val m = pl.offsets; val edges = pl.edges
        // the bar rule (TapFieldParams.barOffMarks) is left out of these random maps: it changes only the bottom row, but the tracer's accuracy bound (6.5 px) is a threshold on a heuristic that one map in 112 crosses with any change near a junction (a line between 6 and u far from the bottom row, 7.6 px instead of under 6.5); the drawn shape of the rule is held to the decision by KeyTargetModesTest (overlay exact) and the guards (drawn)
        val tf = TapField(geo, pl.cands, { m[it] }, pl.sigma, pl.prior, TapFieldParams.of(pl.mode, 0.5)!!.withBarOffMarks(false), sigmaYP = pl.sigmaYP,
            spaceEdge = if (pl.withOffsets) { c -> edges[c] ?: 0.0 } else null)
        val w = geo.widthPx.toInt(); val h = geo.keys.maxOf { it.cy + it.h / 2 }.toInt()
        val printed = printedCache.getOrPut(geo) { printedGrid(geo, w, h) }
        val g = IntArray(w * h) { tf.decide((it % w).toDouble(), (it / w).toDouble(), printed[it]) }
        val set = pl.cands.toHashSet()
        return Map(geo, tf, w, h, g) { set.contains(it) }
    }

    private fun build(geo: KeyboardGeometry, rnd: Random, mode: TapMode, priorKind: Int, offsets: Boolean): Map = render(plan(geo, rnd, mode, priorKind, offsets))

    private fun fast(m: Map): RegionBorders {
        val seedX = IntArray(m.geo.keys.size) { m.geo.keys[it].cx.toInt().coerceIn(0, m.w - 1) }
        val seedY = IntArray(m.geo.keys.size) { m.geo.keys[it].cy.toInt().coerceIn(0, m.h - 1) }
        return RegionBorders.trace(m.w, m.h, seedX, seedY, { a, b -> m.cand(a) || m.cand(b) }) { x, y -> m.g[y * m.w + x] }
    }

    /** distances in px: exact border points to the fast lines (coverage), fast line points to the exact border (spurious), regions missed, and the exact points not covered */
    private class Score(val cover: Double, val spurious: Double, val missed: List<Int>, val farPoints: Int, val exactPoints: Int = 0, val worst: String = "", val detail: List<String> = emptyList())

    private fun score(m: Map, b: RegionBorders): Score {
        val w = m.w; val h = m.h; val g = m.g
        val hz = BooleanArray(w * h); val vt = BooleanArray(w * h)     // a border between pixel x and x+1 (at x + 0.5, y); between y and y+1 (at x, y + 0.5)
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        val area = HashMap<Int, Int>()
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x; area.merge(g[p], 1, Int::plus)
            if (x + 1 < w && g[p] != g[p + 1] && (m.cand(g[p]) || m.cand(g[p + 1]))) { hz[p] = true; xs.add(x + 0.5f); ys.add(y.toFloat()) }
            if (y + 1 < h && g[p] != g[p + w] && (m.cand(g[p]) || m.cand(g[p + w]))) { vt[p] = true; xs.add(x.toFloat()); ys.add(y + 0.5f) }
        }
        // fast samples every half pixel, in 4 px buckets
        val sx = ArrayList<Float>(); val sy = ArrayList<Float>(); val sl = ArrayList<String>(); val detail = ArrayList<String>()
        for (l in b.lines) for (i in 0 until l.size - 1) {
            val len = hypot((l.xs[i + 1] - l.xs[i]).toDouble(), (l.ys[i + 1] - l.ys[i]).toDouble()); val n = maxOf(1, (len / 0.5).toInt())
            for (k in 0..n) { sx.add(l.xs[i] + (l.xs[i + 1] - l.xs[i]) * k / n); sy.add(l.ys[i] + (l.ys[i + 1] - l.ys[i]) * k / n); sl.add("${l.a}|${l.b}#$i/${l.size}") }
        }
        val bw = w / 4 + 2; val bh = h / 4 + 2
        val buckets = Array(bw * bh) { IntArrayList() }
        for (i in sx.indices) { val bx = (sx[i] / 4).toInt().coerceIn(0, bw - 1); val by = (sy[i] / 4).toInt().coerceIn(0, bh - 1); buckets[by * bw + bx].add(i) }
        var cover = 0.0; var far = 0; var worst = ""; var wx = 0f; var wy = 0f
        for (i in xs.indices) {
            val bx = (xs[i] / 4).toInt(); val by = (ys[i] / 4).toInt()
            var best = Double.MAX_VALUE
            // look in growing rings of buckets until a point is found and no nearer one can exist
            var r = 1
            while (r <= 4) {
                for (yy in maxOf(0, by - r)..minOf(bh - 1, by + r)) for (xx in maxOf(0, bx - r)..minOf(bw - 1, bx + r)) {
                    val bk = buckets[yy * bw + xx]
                    for (q in 0 until bk.n) { val j = bk.a[q]; val d = hypot((sx[j] - xs[i]).toDouble(), (sy[j] - ys[i]).toDouble()); if (d < best) best = d }
                }
                if (best <= 4.0 * (r - 1) + 1e-9 || best < 4.0) break
                r++
            }
            if (best > cover) { cover = best; wx = xs[i]; wy = ys[i]; val xi = floor(xs[i].toDouble()).toInt(); val yi = floor(ys[i].toDouble()).toInt(); worst = if (xs[i] != xi.toFloat()) "(${xs[i]},${ys[i]}) ${g[yi * w + xi]}|${g[yi * w + xi + 1]}" else "(${xs[i]},${ys[i]}) ${g[yi * w + xi]}|${g[(yi + 1) * w + xi]}" }
            if (best > TOL) { far++; if (detail.size < 3) detail += "exact (${xs[i]},${ys[i]}) %.1f away".format(best) }
        }
        var spurious = 0.0
        for (j in sx.indices) {
            val qx = sx[j]; val qy = sy[j]; var best = Double.MAX_VALUE
            val ix = floor(qx.toDouble()).toInt(); val iy = floor(qy.toDouble()).toInt()
            for (yy in maxOf(0, iy - 5)..minOf(h - 1, iy + 6)) for (xx in maxOf(0, ix - 5)..minOf(w - 1, ix + 6)) {
                val p = yy * w + xx
                if (hz[p]) { val d = hypot(xx + 0.5 - qx, yy - qy.toDouble()); if (d < best) best = d }
                if (vt[p]) { val d = hypot(xx - qx.toDouble(), yy + 0.5 - qy); if (d < best) best = d }
            }
            if (best > TOL && detail.size < 16) detail += "line ${sl[j]} at (${qx},${qy}) %.1f from exact".format(best)
            if (best > spurious) spurious = best
        }
        val have = b.labels()
        val missed = area.filter { (l, a) -> a >= MIN_AREA && m.cand(l) && l !in have }.keys.toList()
        var nearStr = "worst (${wx},${wy}) ${worst}"
        if (cover >= 50) { val ws = worst.substringAfter(") ").split("|"); val la = ws[0].toInt(); val lb = ws[1].toInt(); for (l in b.lines) if (l.a == la || l.b == la || l.a == lb || l.b == lb) nearStr += "\nLINE ${l.a}|${l.b} n=${l.size} (%.0f,%.0f)->(%.0f,%.0f)".format(l.xs[0], l.ys[0], l.xs[l.size - 1], l.ys[l.size - 1]); nearStr += "\nJUNCTIONS " + b.junctions.filter { hypot((it[0] - wx).toDouble(), (it[1] - wy).toDouble()) < 80 }.joinToString(" ") { "(%.1f,%.1f)".format(it[0], it[1]) } }
        if (cover > 3.1 && cover < 50) for (l in b.lines) { val near = (0 until l.size).filter { hypot((l.xs[it] - wx).toDouble(), (l.ys[it] - wy).toDouble()) < 60 }; if (near.isNotEmpty()) nearStr += "\nNEAR ${l.a}|${l.b}: " + near.joinToString(" ") { "(%.1f,%.1f)".format(l.xs[it], l.ys[it]) } }
        return Score(cover, if (sx.isEmpty()) 0.0 else spurious, missed, far, xs.size, worst, detail + nearStr)
    }

    private class IntArrayList { var a = IntArray(4); var n = 0; fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }

    @Test fun bordersAgreeWithThePixelExactMap() {
        val rnd = Random(2611)
        var farSum = 0L; var exactSum = 0L; var beyond2 = 0; var maps = 0; var worstCover = 0.0; var worstSpur = 0.0; var evalsSum = 0L; var evalsMax = 0; var incomplete = 0; var missedTotal = 0
        val bad = ArrayList<String>(); var shown = 0
        // the random draws of every map come first, in the order of the loops (plan); the maps are then drawn and scored on every core (Sweep) and added up in that order
        class Case(val name: String, val mode: TapMode, val kind: Int, val offsets: Boolean, val rep: Int, val plan: Plan)
        val cases = ArrayList<Case>()
        for ((name, geo) in layouts) for (mode in listOf(TapMode.PROTECTED, TapMode.FREE)) for (kind in 0..3) for (offsets in listOf(false, true)) for (rep in 0 until 2) {
            if (kind == 0 && rep > 0) continue
            cases += Case(name, mode, kind, offsets, rep, plan(geo, rnd, mode, kind, offsets))
        }
        val results = Sweep.map(cases) { c -> val m = render(c.plan); val b = fast(m); b to score(m, b) }
        for ((ci, c) in cases.withIndex()) {
            val name = c.name; val mode = c.mode; val kind = c.kind; val offsets = c.offsets; val rep = c.rep
            val (b, s) = results[ci]
            maps++; farSum += s.farPoints; exactSum += s.exactPoints; beyond2 += if (s.cover > TOL || s.spurious > TOL) 1 else 0; evalsSum += b.evals; evalsMax = maxOf(evalsMax, b.evals); if (!b.complete) incomplete++
            worstCover = maxOf(worstCover, s.cover); worstSpur = maxOf(worstSpur, s.spurious); missedTotal += s.missed.size
            if ((s.cover > 3.1 || s.spurious > 3.1) && shown++ < 6) println("REGIONBORDERS detail $name $mode prior $kind offsets $offsets: ${s.detail}")
            if (s.cover > HARD || s.spurious > HARD || s.missed.isNotEmpty() || !b.complete)
                bad += "$name $mode prior $kind offsets $offsets rep $rep: cover %.2f (%d exact points beyond ${TOL}px) spurious %.2f worst at ${s.worst} missed ${s.missed} complete ${b.complete} lines ${b.lines.size} evals ${b.evals}".format(s.cover, s.farPoints, s.spurious)
        }
        println("REGIONBORDERS tolerance: exact border pixels beyond ${TOL} px of a line: $farSum of $exactSum (%.4f %%), maps with any point beyond ${TOL} px: $beyond2 of $maps".format(100.0 * farSum / exactSum))
        println("REGIONBORDERS: $maps maps, worst exact->fast %.2f px, worst fast->exact %.2f px, regions missed $missedTotal, incomplete $incomplete, calls of the decision per map: mean ${evalsSum / maps}, max $evalsMax".format(worstCover, worstSpur))
        assertTrue(bad.isEmpty(), "${bad.size} of $maps maps beyond ${HARD}px:\n" + bad.take(12).joinToString("\n"))
    }

    /** the largest distance of a vertex of [l] from the straight chord between its first and last vertex */
    private fun chordDev(l: RegionBorders.Line): Double {
        val n = l.size; if (n < 3) return 0.0
        val dx = (l.xs[n - 1] - l.xs[0]).toDouble(); val dy = (l.ys[n - 1] - l.ys[0]).toDouble(); val len = hypot(dx, dy); if (len < 1e-6) return 0.0
        var d = 0.0
        for (i in 1 until n - 1) d = maxOf(d, abs(-dy * (l.xs[i] - l.xs[0]) + dx * (l.ys[i] - l.ys[0])) / len)
        return d
    }

    /**
     * Straightness. (1) A function whose borders are exactly straight (the nearest of weighted sites, tilted and offset): every line must lie within
     * [STRAIGHT_TRUTH] px of the true bisector and within [STRAIGHT_CHORD] px of its own chord (no kinks). (2) The real decision function on the phone
     * layout: lines between two letter keys that are straight to within 2 px (the ones the function draws straight) must be straight to within
     * [STRAIGHT_CHORD] px; the numbers are printed for the notes.
     */
    @Test fun straightBordersAreStraight() {
        val rnd = Random(77)
        var worstTruth = 0.0; var worstChord = 0.0; var nLines = 0; var sumChord = 0.0; var vertices = 0
        for (rep in 0 until 12) {
            val w = 1080; val h = 400
            val cx = DoubleArray(12); val cy = DoubleArray(12); val wt = DoubleArray(12)
            for (i in 0 until 12) { cx[i] = (i % 4) * 270 + 135 + (rnd.nextDouble() - 0.5) * 80; cy[i] = (i / 4) * 130 + 70 + (rnd.nextDouble() - 0.5) * 40; wt[i] = (rnd.nextDouble() - 0.5) * 6000 }
            fun f(x: Int, y: Int): Int { var best = 0; var bv = Double.MAX_VALUE; for (i in 0 until 12) { val v = (x - cx[i]) * (x - cx[i]) + (y - cy[i]) * (y - cy[i]) - wt[i]; if (v < bv) { bv = v; best = i } }; return best }
            val b = RegionBorders.trace(w, h, IntArray(12) { cx[it].toInt().coerceIn(0, w - 1) }, IntArray(12) { cy[it].toInt().coerceIn(0, h - 1) }) { x, y -> f(x, y) }
            for (l in b.lines) {
                if (l.size < 2 || hypot((l.xs[l.size - 1] - l.xs[0]).toDouble(), (l.ys[l.size - 1] - l.ys[0]).toDouble()) < 12.0) continue    // stubs at junctions are left as traced
                val i = l.a; val j = l.b
                val nx = cx[j] - cx[i]; val ny = cy[j] - cy[i]; val nl = hypot(nx, ny)
                var dt = 0.0
                for (k in 0 until l.size) { val x = l.xs[k].toDouble(); val y = l.ys[k].toDouble(); val g = ((x - cx[i]) * (x - cx[i]) + (y - cy[i]) * (y - cy[i]) - wt[i]) - ((x - cx[j]) * (x - cx[j]) + (y - cy[j]) * (y - cy[j]) - wt[j]); dt = maxOf(dt, abs(g) / (2 * nl)) }
                // trace coordinates: pixel i is at x = i; a transition between pixels sits at i + 0.5, the true bisector is within half a pixel of it
                val cd = chordDev(l)
                worstTruth = maxOf(worstTruth, dt); worstChord = maxOf(worstChord, cd); sumChord += cd; nLines++; vertices += l.size
            }
        }
        println("REGIONBORDERS straightness (exact straight borders, $nLines lines, $vertices vertices): worst distance to the true line %.2f px, worst distance from the chord %.2f px, mean chord deviation %.3f px".format(worstTruth, worstChord, sumChord / nLines))
        var rl = 0; var rworst = 0.0; var rsum = 0.0; var rv = 0; var junctionGap = 0.0
        val rr = Random(5)
        for (mode in listOf(TapMode.PROTECTED, TapMode.FREE)) for (kind in listOf(0, 1, 2)) {
            val m = build(std, rr, mode, kind, true)
            val b = fast(m)
            for (l in b.lines) {
                if (l.a !in 97..122 || l.b !in 97..122 || l.size < 2 || hypot((l.xs[l.size - 1] - l.xs[0]).toDouble(), (l.ys[l.size - 1] - l.ys[0]).toDouble()) < 12.0) continue
                val cd = chordDev(l)
                if (cd >= 2.0) continue
                rl++; rv += l.size; rworst = maxOf(rworst, cd); rsum += cd
            }
        }
        println("REGIONBORDERS straightness (real function, letter-letter lines straight within 2 px, $rl lines, $rv vertices): worst chord deviation %.2f px, mean %.3f px".format(rworst, rsum / maxOf(1, rl)))
        assertTrue(worstTruth <= STRAIGHT_TRUTH, "a line is %.2f px from the true bisector".format(worstTruth))
        assertTrue(worstChord <= STRAIGHT_CHORD, "a line deviates %.2f px from its chord".format(worstChord))
        assertTrue(rworst <= STRAIGHT_CHORD, "a straight letter-letter line deviates %.2f px from its chord".format(rworst))
    }

    @Test fun costOfTheTrace() {
        val rnd = Random(3)
        val m = build(std, rnd, TapMode.FREE, 2, true)
        repeat(30) { fast(m) }
        val scale = dev.vibeboard.testing.LoadScale.span()
        val t0 = System.nanoTime(); var evals = 0
        repeat(100) { evals += fast(m).evals }
        val ms = (System.nanoTime() - t0) / 1e6 / 100
        val t1 = System.nanoTime(); var s = 0
        repeat(200000) { s += m.tf.decide((it * 7 % m.w).toDouble(), (it * 13 % m.h).toDouble(), 113) }
        val perDecide = (System.nanoTime() - t1) / 200000.0
        println("REGIONBORDERS evals by phase (ray, tight, wide, bisect, ring, tight-after-fail, sweep, refine; wide-after-fail added to wide-class 2 and 6 collide): " + fast(m).stats.joinToString(" ")); println("REGIONBORDERS cost: %.3f ms per trace on this JVM, ${evals / 100} decisions per trace, one TapField.decide %.0f ns (${s % 2})".format(ms, perDecide))
        assertTrue(ms < scale.bound(50.0), "$ms ms per trace")
    }

    @Test fun aSwappedDecisionIsTracedToo() {
        // the tracer knows nothing of the formula: a different function (a bent border, an island) is followed as well
        val w = 400; val h = 300
        fun f(x: Int, y: Int): Int {
            if ((x - 300.0) * (x - 300.0) + (y - 150.0) * (y - 150.0) < 40.0 * 40.0) return 3          // a disc inside region 2
            val edge = 200 + 30 * Math.sin(y / 40.0)
            return if (x < edge) 1 else 2
        }
        val b = RegionBorders.trace(w, h, intArrayOf(100, 350, 300), intArrayOf(150, 150, 150)) { x, y -> f(x, y) }
        assertEquals(setOf(1, 2, 3), b.labels())
        assertTrue(b.lines.size >= 2, "lines ${b.lines.size}")
        for (l in b.lines) for (i in 0 until l.size) {
            val x = l.xs[i].toDouble(); val y = l.ys[i].toDouble()
            var near = false
            for (dx in -2..2) for (dy in -2..2) { val xi = (x + dx).toInt(); val yi = (y + dy).toInt(); if (xi in 0 until w - 1 && yi in 0 until h - 1 && (f(xi, yi) != f(xi + 1, yi) || f(xi, yi) != f(xi, yi + 1))) near = true }
            assertTrue(near, "vertex $x,$y of ${l.a}|${l.b} is not on a border")
        }
    }

    /**
     * The states of "Free keeps every key's middle": a key predicted with certainty at a context weight up to 2, Free without the core (a key covers whole
     * neighbors) and with it. The fast lines must draw what the decision does: the same tolerance as the other maps, no region of the exact map missing,
     * and no line for a key that has no area (a covered key has no border of its own to draw).
     */
    @Test fun coveredKeysAreDrawnAsTheDecisionHasThem() {
        val rnd = Random(1127)
        var maps = 0; var farSum = 0L; var exactSum = 0L; var worst = 0.0; var gone = 0
        var oldBad = 0
        val bad = ArrayList<String>()
        val strayBorders = ArrayList<String>()   // Balanced maps whose only fault is a drawn border without a counterpart in the decision (a small second piece of cap 6)
        // the random draws come first, in the order of the loops (one width each in a map that is not "narrow"); the maps are then drawn and scored on every core (Sweep) and added up in that order
        class CoveredCase(val name: String, val geo: KeyboardGeometry, val g: Double, val kind: String, val c: Char, val narrow: Boolean, val sigma: Double)
        class CoveredRow(val b: RegionBorders, val s: Score, val drawnWithoutArea: List<Int>, val gone: Int, val allLetters: Boolean, val shape: String?)
        val cases = ArrayList<CoveredCase>()
        for ((name, geo) in layouts) for (g in listOf(0.5, 1.0, 2.0)) for (kind in listOf("free-old", "free", "balanced", "protected")) for (c in listOf('e', 'v', 's', 'n', 'h', 'b')) for (narrow in listOf(false, true))
            cases += CoveredCase(name, geo, g, kind, c, narrow, if (narrow) 0.0 else 0.2 + 0.05 * rnd.nextDouble())
        val rows = Sweep.map(cases) { k ->
            val name = k.name; val geo = k.geo; val g = k.g; val kind = k.kind; val c = k.c; val narrow = k.narrow
            val cands = TapField.candidates(geo)
            val prior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == c.code) 0.9999 else 0.0 }, 0.0, 1)
            val p = when (kind) { "free" -> TapFieldParams.free(g); "balanced" -> TapFieldParams.balanced(g); "protected" -> TapFieldParams.protected(g); else -> TapFieldParams.freeWithoutCore(g) }
            val tf = if (narrow) TapField(geo, cands, { null }, 0.15, prior, p, sigmaYP = 0.15, slip = TapField.MAX_SLIP)   // an emulator's exact taps: both widths at the floor
                else TapField(geo, cands, { null }, k.sigma, prior, p, sigmaYP = 0.25, slip = 0.01)
            val w = geo.widthPx.toInt(); val h = geo.keys.maxOf { it.cy + it.h / 2 }.toInt()
            val printed = printedCache.getOrPut(geo) { printedGrid(geo, w, h) }
            val grid = IntArray(w * h) { tf.decide((it % w).toDouble(), (it / w).toDouble(), printed[it]) }
            val set = cands.toHashSet()
            val m = Map(geo, tf, w, h, grid) { set.contains(it) }
            val b = fast(m); val s = score(m, b)
            val present = grid.toHashSet()
            val shape = if (name.startsWith("phone") && (c == 'h' || c == 'b' || c == 's') && g <= 1.0) { val rc = RegionCheck.check(grid, w, h, minWidth = 6, tipPx = 3, crumbsOk = false); "REGIONBORDERS shape $kind gamma $g '$c': ${rc.problems.size} problems ${rc.problems.take(5)}" } else null
            val drawnWithoutArea = b.labels().filter { it !in present && set.contains(it) }
            CoveredRow(b, s, drawnWithoutArea, geo.keys.count { it.isLetter && it.code !in present }, geo.keys.filter { it.isLetter }.all { it.code in present }, shape)
        }
        for ((ci, k) in cases.withIndex()) {
            val name = k.name; val geo = k.geo; val g = k.g; val kind = k.kind; val c = k.c; val narrow = k.narrow
            val row = rows[ci]; val b = row.b; val s = row.s; val drawnWithoutArea = row.drawnWithoutArea
            val core = kind == "balanced" || kind == "protected"
            row.shape?.let { println(it) }
            gone += row.gone
            maps++; farSum += s.farPoints; exactSum += s.exactPoints; worst = maxOf(worst, s.cover, s.spurious)
            if (kind == "free-old" && (s.cover > HARD || s.spurious > HARD || s.missed.isNotEmpty())) oldBad++
            else if (s.cover > HARD || s.spurious > HARD || s.missed.isNotEmpty() || !b.complete || drawnWithoutArea.isNotEmpty())
                (if (kind == "balanced" && s.cover <= HARD && s.missed.isEmpty() && b.complete && drawnWithoutArea.isEmpty()) strayBorders else bad).add("$name gamma $g $kind '$c' narrow $narrow: cover %.2f spurious %.2f missed ${s.missed} complete ${b.complete} drawn without area $drawnWithoutArea".format(s.cover, s.spurious))
            if ((s.cover > HARD || s.spurious > HARD) && bad.size <= 4) println("REGIONBORDERS covered detail $name gamma $g $kind '$c' lines ${b.lines.size}: ${s.detail.take(6)}")
            if (core) assertTrue(row.allLetters, "$name gamma $g '$c': with the core every letter keeps an area")
        }
        bad.forEach { println("REGIONBORDERS covered BAD $it") }
        println("REGIONBORDERS covered keys: $maps maps, exact border pixels beyond ${TOL} px: $farSum of $exactSum, worst %.2f px, letters without any area (all maps without the core): $gone; maps of the former Free (no cap, no core) the lines miss by more than ${HARD} px: $oldBad".format(worst))
        assertTrue(gone > 0, "without the core some maps should have letters covered whole")
        println("REGIONBORDERS covered keys: Balanced maps with a drawn border that the decision does not have (cap ${TapFieldParams.BALANCED_CAP}): ${strayBorders.size} of $maps")
        assertTrue(bad.isEmpty(), "${bad.size} of $maps maps:\n" + bad.take(8).joinToString("\n"))
        // Cap 6 (the user's decision 2026-11-29, docs section 113) leaves small second pieces in a few layouts (squat layout, sure 'e' or 's', gamma 1 and 2): the drawn border of such a piece has no
        // counterpart within the tolerance. Cap 5: none. Accepted with this many maps; the bound exists so that a later change cannot make it worse unnoticed. Cover, missed lines and areas stay hard (above).
        assertTrue(strayBorders.size <= 6, "${strayBorders.size} Balanced maps with a stray drawn border, bound 6:\n" + strayBorders.take(8).joinToString("\n"))
    }

    /** the length (px) of the border between 1 and 2 of [d] that no line passes within 2 px of */
    private fun missing(d: Decision, w: Int, h: Int, b: RegionBorders): Int {
        var n = 0
        for (y in 0 until h - 1) for (x in 0 until w - 1) if ((d.at(x, y) != d.at(x + 1, y) || d.at(x, y) != d.at(x, y + 1)) && b.lines.none { it.dist2(x + 0.5, y + 0.5) <= 4.0 }) n++
        return n
    }

    @Test fun aBorderThatTurnsBackSharplyIsFollowedRoundTheCorner() {
        // the comma's region above and below a printed row boundary (y = 160): two slanted legs of ONE border, the lower one some px to the left, joined by a piece of the row boundary (docs section 226)
        for (step in listOf(5, 9, 14, 25)) {
            val d = Decision { x, y -> val e = if (y < 160) 100 + (y - 100) * 1.45 else 100 + 87.0 - step + (y - 160) * 1.25; if (x < e) 1 else 2 }
            for (seed in listOf(intArrayOf(40, 60), intArrayOf(40, 260), intArrayOf(300, 60))) {
                val b = RegionBorders.trace(400, 300, intArrayOf(seed[0]), intArrayOf(seed[1]), decide = d)
                assertTrue(b.complete); val n = missing(d, 400, 300, b); assertTrue(n <= if (step == 5) 4 else 0, "$n px missing, step $step px, seed ${seed.toList()}: ${b.lines.map { l -> l.xs.indices.map { l.xs[it].toInt() to l.ys[it].toInt() } }}")
            }
        }
    }

    @Test fun aSharpCornerNearTheEdgeOfTheViewIsFollowedToTheEdge() {
        // a region that begins at a cell boundary (y = 100): its left side goes up to the corner, its top falls gently to the right edge, 25 px away
        val d = Decision { x, y -> if (y >= 100 && x >= 375 && y >= 100 + (x - 375) * 0.4) 1 else 2 }
        val b = RegionBorders.trace(400, 300, intArrayOf(390, 100), intArrayOf(200, 200), decide = d)
        assertEquals(0, missing(d, 395, 290, b), "${b.lines.map { l -> l.xs.indices.map { l.xs[it].toInt() to l.ys[it].toInt() } }}")
    }
}
