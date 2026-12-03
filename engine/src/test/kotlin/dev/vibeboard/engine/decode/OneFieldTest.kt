// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One touch model everywhere ([TapField] with a width across and one up and down, and the space bar's learned edge inside the bar's touch term):
 * the fast decision equals the definition; with equal widths and no edge it is exactly the earlier function (one isotropic width); the guards
 * (bounded anisotropy, the edge's limits, every key keeps its own center, the bar never vanishes, connected regions under random and adversarial
 * priors). Synthetic geometry (the standard layout), synthetic priors, offsets and edges.
 */
class OneFieldTest {
    private val geo = KeyboardGeometry.standard()
    private val cands = TapField.candidates(geo)
    private val top = geo.keys.minOf { it.cy - it.h / 2 }; private val bottom = geo.keys.maxOf { it.cy + it.h / 2 }
    private val bar = geo.byCode[32]!!
    private val barTop = bar.cy - bar.h / 2
    /** letters directly above the bar */
    private val above = geo.keys.filter { it.isLetter && abs(it.cy + it.h / 2 - barTop) <= 3.0 && it.cx > bar.cx - bar.w / 2 && it.cx < bar.cx + bar.w / 2 }

    private fun randomPrior(rnd: Random): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size)
        repeat(1 + rnd.nextInt(4)) { lexNext[rnd.nextInt(KeyPrior.CODES.size)] += rnd.nextDouble() }
        if (rnd.nextInt(3) == 0) lexNext[KeyPrior.indexOf(32)] += 2 * rnd.nextDouble()
        return KeyPrior.mix(lexNext, lexNext.sum(), 0.001 + 0.3 * rnd.nextDouble(), KeyPriorParams(), 1)
    }

    private fun randomOffsets(rnd: Random, scale: Double): (Int) -> DoubleArray? {
        val m = HashMap<Int, DoubleArray>()
        for (k in geo.keys) if (k.isLetter || k.isDigit) m[k.code] = doubleArrayOf((rnd.nextDouble() - 0.5) * 2 * scale * geo.pitch, (rnd.nextDouble() - 0.5) * 2 * scale * geo.pitch)
        return { m[it] }
    }

    private fun randomEdges(rnd: Random): (Int) -> Double {
        val m = HashMap<Int, Double>()
        for (k in above) if (rnd.nextInt(4) != 0) m[k.code] = rnd.nextDouble() * 0.30 * geo.pitch
        return { m[it] ?: 0.0 }
    }

    private fun printed(x: Double, y: Double): Key = geo.keyAt(x, y) ?: geo.keys.minByOrNull { k ->
        val dx = maxOf(0.0, abs(x - k.cx) - k.w / 2); val dy = maxOf(0.0, abs(y - k.cy) - k.h / 2); dx * dx + dy * dy
    }!!

    private fun field(rnd: Random, mode: TapMode, prior: KeyPrior?, gamma: Double = 0.5, sx: Double = 0.15 + 0.2 * rnd.nextDouble(),
                      sy: Double = 0.15 + 0.2 * rnd.nextDouble(), off: Double = 0.15, edges: Boolean = true): TapField =
        TapField(geo, cands, randomOffsets(rnd, off), sx, prior, TapFieldParams.of(mode, gamma)!!, sigmaYP = sy, spaceEdge = if (edges) randomEdges(rnd) else null)

    @Test fun fastDecisionEqualsTheDefinitionWithTwoWidthsAndTheEdge() {
        val rnd = Random(21)
        var n = 0; var moved = 0
        for (f in 0 until 200) {
            val tf = field(rnd, if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE, if (f % 5 == 0) null else randomPrior(rnd), gamma = listOf(0.3, 0.5, 1.0)[f % 3])
            repeat(2000) {
                val x = -20 + rnd.nextDouble() * (geo.widthPx + 40); val y = top - 20 + rnd.nextDouble() * (bottom - top + 40)
                val p = printed(x, y).code
                val a = tf.decide(x, y, p); val b = tf.decideBrute(x, y, p)
                assertEquals(b, a, "at $x,$y printed $p")
                n++; if (a != p) moved++
            }
        }
        println("ONEFIELD brute: $n points, $moved decided away from the printed key, 0 differences")
    }

    /**
     * The decision skips a candidate whose upper bound cannot beat the best score so far (battery account): with the tail and the slip share on, the cases where the bound is loosest,
     * it must still equal the definition at every point.
     */
    @Test fun theBoundSkipDoesNotChangeTheDecisionWithTailAndSlip() {
        val rnd = Random(77)
        var n = 0; var moved = 0
        for (f in 0 until 160) {
            val mode = if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE
            val tail = f % 4 < 2; val slip = if (f % 3 == 0) 0.0 else 0.04 + 0.1 * rnd.nextDouble()
            val tf = TapField(geo, cands, randomOffsets(rnd, 0.15), 0.15 + 0.2 * rnd.nextDouble(), if (f % 5 == 0) null else randomPrior(rnd), TapFieldParams.of(mode, listOf(0.3, 0.5, 1.0)[f % 3], tail)!!,
                sigmaYP = 0.15 + 0.2 * rnd.nextDouble(), spaceEdge = randomEdges(rnd), slip = slip)
            repeat(1500) {
                val x = -20 + rnd.nextDouble() * (geo.widthPx + 40); val y = top - 20 + rnd.nextDouble() * (bottom - top + 40)
                val p = printed(x, y).code
                val a = tf.decide(x, y, p); val b = tf.decideBrute(x, y, p)
                assertEquals(b, a, "tail $tail slip $slip at $x,$y printed $p")
                n++; if (a != p) moved++
            }
        }
        println("ONEFIELD bound: $n points with tail and slip, $moved decided away from the printed key, 0 differences")
    }

    /** the earlier function, written out: one isotropic width, no edge term */
    private fun decideOld(tf: TapField, s: Double, x: Double, y: Double, printed: Int): Int {
        val inv = 1.0 / (2 * s * s * geo.pitch * geo.pitch)
        fun lt(c: Int): Double { val z = tf.centreOf(c)!!; val dx = if (x < z[2]) z[2] - x else if (x > z[3]) x - z[3] else 0.0; val dy = y - z[1]; return -(dx * dx + dy * dy) * inv }
        if (!tf.isCandidate(printed)) return printed
        val pk = geo.byCode[printed]!!
        val core = tf.params.core > 0 && PriorRule.inCore(x, y, pk, geo.pitch, tf.params.core)
        var best = printed; var bs = lt(printed) + tf.term(printed)
        for (c in cands) {
            if (c == printed || !PriorRule.near(geo, c, x, y, tf.params.reach)) continue
            val t = if (core) minOf(tf.term(c), tf.term(printed)) else tf.term(c)
            val sc = lt(c) + t
            if (sc > bs) { bs = sc; best = c }
        }
        return best
    }

    @Test fun equalWidthsAndNoEdgeAreTheEarlierFunctionExactly() {
        val rnd = Random(22)
        var n = 0; var aniso = 0
        for (f in 0 until 100) {
            val s = 0.15 + 0.2 * rnd.nextDouble()
            val prior = if (f % 4 == 0) null else randomPrior(rnd)
            val mode = if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE
            val off = randomOffsets(rnd, 0.15)
            val eq = TapField(geo, cands, off, s, prior, TapFieldParams.of(mode)!!.withDigitsByTouch(false).withPunctByTouch(false))   // the default: one width, no edge (the earlier function has no number row by touch)
            val eq2 = TapField(geo, cands, off, s, prior, TapFieldParams.of(mode)!!.withDigitsByTouch(false).withPunctByTouch(false), sigmaYP = s, spaceEdge = { 0.0 })
            val an = TapField(geo, cands, off, s, prior, TapFieldParams.of(mode)!!.withDigitsByTouch(false).withPunctByTouch(false), sigmaYP = s * 1.3)
            repeat(2000) {
                val x = rnd.nextDouble() * geo.widthPx; val y = top + rnd.nextDouble() * (bottom - top)
                val p = printed(x, y).code
                val old = decideOld(eq, s, x, y, p)
                assertEquals(old, eq.decide(x, y, p)); assertEquals(old, eq2.decide(x, y, p))
                n++; if (an.decide(x, y, p) != old) aniso++
            }
        }
        assertTrue(aniso > 0, "a vertical width 1.3 times the horizontal one must change some decisions")
        println("ONEFIELD equal widths: $n points identical to the earlier function; vertical width x1.3 changes $aniso")
    }

    @Test fun theWidthsAndTheEdgeAreBounded() {
        val p = TapFieldParams.free()
        val a = TapField(geo, cands, { null }, 0.20, null, p, sigmaYP = 0.50)
        assertEquals(0.30, a.sigmaY, 1e-12)                       // at most 1.5 times the horizontal width (and within 0.15..0.35)
        val b = TapField(geo, cands, { null }, 0.40, null, p, sigmaYP = 0.05)
        assertEquals(0.35, b.sigma, 1e-12); assertEquals(0.35 / 1.5, b.sigmaY, 1e-12)
        // an absurd edge is held at 0.3 pitch: with no prior the border in the column (at the letter's printed center line) is 0.3 pitch above the bar
        for (k in above) {
            val tf = TapField(geo, cands, { null }, 0.25, null, p, sigmaYP = 0.25, spaceEdge = { c -> if (c == k.code) 1e6 else 0.0 })
            val yb = maxOf(barTop - 0.30 * geo.pitch, k.cy + 0.25 * geo.pitch)
            assertTrue(yb < barTop - 1.0, "the standard layout's letters leave room for a move")
            assertEquals(k.code, tf.decide(k.cx, yb - 1.0, k.code), "${k.code} above the moved edge")
            assertEquals(32, tf.decide(k.cx, yb + 1.0, k.code), "${k.code} below the moved edge")
            assertEquals(k.code, tf.decide(k.cx, k.cy, k.code))
        }
    }

    @Test fun withNoPriorTheEdgeIsWhereTheHitRegionsPutIt() {
        val rnd = Random(23)
        var tested = 0; var guarded = 0; var ownHigher = 0
        for (f in 0 until 200) {
            val shift = 0.02 + 0.25 * rnd.nextDouble()
            val k = above[rnd.nextInt(above.size)]
            val off = randomOffsets(rnd, 0.1)
            val tf = TapField(geo, cands, off, 0.15 + 0.2 * rnd.nextDouble(), null, TapFieldParams.of(if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE)!!,
                sigmaYP = 0.15 + 0.2 * rnd.nextDouble(), spaceEdge = { c -> if (c == k.code) shift * geo.pitch else 0.0 })
            val o = off(k.code)!!
            val yb = maxOf(barTop - shift * geo.pitch, k.cy + o[1] + 0.25 * geo.pitch)     // the guard: a quarter pitch below the letter's learned center
            if (yb >= barTop - 1.0) { guarded++; continue }   // no room left in this layout's short keys: no move (TapField skips it)
            tested++
            // the term only ever adds to the bar: where the function's own border is already above the learned edge (a letter that lands high) it stays
            if (tf.spaceColumns().isEmpty()) { ownHigher++; assertTrue(tf.logTouch(32, k.cx, yb) >= tf.logTouch(k.code, k.cx, yb)) }
            else assertEquals(k.code, tf.decide(k.cx, yb - 0.5, printed(k.cx, yb - 0.5).code), "above the edge")
            assertEquals(32, tf.decide(k.cx, yb + 0.5, printed(k.cx, yb + 0.5).code), "below the edge")
        }
        assertTrue(tested > 100, "tested $tested, guarded $guarded")
        println("ONEFIELD edge: $tested columns at the learned edge exactly, $ownHigher of them already above it without the term, $guarded guarded")
    }

    /**
     * With no prior every candidate key decides its own learned center (no key swallows a neighbor's center), for offsets up to 0.3 pitch and every
     * edge up to its limit; with offsets up to half a cell (the offsets' own clamp, never seen in practice) it is counted, not asserted.
     */
    @Test fun everyKeyKeepsItsOwnCentre() {
        val rnd = Random(24)
        var swallowedExtreme = 0; var checkedExtreme = 0
        for (f in 0 until 400) {
            val extreme = f % 4 == 3
            val tf = field(rnd, if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE, null, off = if (extreme) 0.5 else 0.3)
            for (c in cands) {
                val z = tf.centreOf(c)!!
                val x = z[0]; val y = z[1]
                val d = tf.decide(x, y, printed(x, y).code)
                if (extreme) { checkedExtreme++; if (d != c) swallowedExtreme++ } else assertEquals(c, d, "centre of $c at $x,$y")
            }
        }
        println("ONEFIELD own centres: all kept with offsets <= 0.3 pitch; with offsets up to 0.5 pitch $swallowedExtreme of $checkedExtreme centres taken by a neighbour")
    }

    @Test fun theSpaceBarNeverVanishesInFree() {
        val rnd = Random(25)
        repeat(200) {
            val lexNext = DoubleArray(KeyPrior.CODES.size); lexNext[rnd.nextInt(26)] = 1.0
            val prior = KeyPrior.mix(lexNext, 1.0, 0.0, KeyPriorParams(unknownFloor = 0.0), 1)
            val tf = TapField(geo, cands, randomOffsets(rnd, 0.15), 0.35, prior, TapFieldParams.free(1.0), sigmaYP = 0.15 + 0.2 * rnd.nextDouble(), spaceEdge = randomEdges(rnd))
            var y = bar.cy - 0.1 * bar.h
            while (y < bar.cy + bar.h / 2) { var x = bar.cx - bar.w / 2 + 1; while (x < bar.cx + bar.w / 2) { assertEquals(32, tf.decide(x, y, 32)); x += 4.0 }; y += 4.0 }
        }
    }

    private fun map(tf: TapField, step: Double): Triple<IntArray, Int, Int> {
        val w = (geo.widthPx / step).toInt(); val h = ((bottom - top) / step).toInt()
        val codes = geo.keys.map { it.code }
        val g = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val x = (i + 0.5) * step; val y = top + (j + 0.5) * step
            g[j * w + i] = codes.indexOf(tf.decide(x, y, printed(x, y).code)) + 1
        }
        return Triple(g, w, h)
    }

    /**
     * Regions with two widths and the edge, at gamma 0.5: random priors and adversarial ones (one key, or the space, nearly certain): every key one
     * piece with a 6 x 6 px square apart from crumbs of at most 12 cells (2 px grid; the earlier function: 3), counted against the earlier function on
     * the same maps.
     */
    @Test fun regionsStayConnectedUnderRandomAndAdversarialPriors() {
        val rnd = Random(26)
        var maps = 0; var crumbs = 0; var withCrumbs = 0; var bad = 0; var bad0 = 0; var newOnly = 0
        val kp = KeyPriorParams()
        for (f in 0 until 120) for (mode in listOf(TapMode.PROTECTED, TapMode.FREE)) {
            val prior = when (f % 3) {
                0 -> randomPrior(rnd)
                1 -> peakedPrior(if (rnd.nextInt(4) == 0) 32 else 'a'.code + rnd.nextInt(26), kp)    // adversarial: one key nearly certain
                else -> null                                                                     // no context
            }
            val off = randomOffsets(rnd, 0.2); val sx = 0.15 + 0.2 * rnd.nextDouble(); val sy = 0.15 + 0.2 * rnd.nextDouble(); val edges = randomEdges(rnd)
            val params = TapFieldParams.of(mode, 0.5)!!
            val (g, w, h) = map(TapField(geo, cands, off, sx, prior, params, sigmaYP = sy, spaceEdge = edges), 2.0)
            val res = RegionCheck.check(g, w, h, minWidth = 3, tipPx = 3, crumbsOk = true)
            val res12 = RegionCheck.check(g, w, h, minWidth = 3, tipPx = 12, crumbsOk = true)   // crumbs up to 12 cells (48 px2) allowed
            assertTrue(res12.problems.isEmpty(), "$mode map $f: ${res12.problems}")
            // the earlier function on the same offsets and prior: one width (the mean of the two), no edge
            val (g0, w0, h0) = map(TapField(geo, cands, off, (sx + sy) / 2, prior, params), 2.0)
            val res0 = RegionCheck.check(g0, w0, h0, minWidth = 3, tipPx = 3, crumbsOk = true)
            maps++; crumbs += res.tips; if (res.tips > 0) withCrumbs++
            if (res.problems.isNotEmpty()) { bad++; if (res0.problems.isEmpty()) { newOnly++; println("ONEFIELD map $f $mode prior ${f % 3}: ${res.problems.take(3)}") } }
            if (res0.problems.isNotEmpty()) bad0++
        }
        println("ONEFIELD regions: $maps maps (random, adversarial, no prior; two widths, edges): with an extra piece or a thin region $bad (earlier function on the same maps: $bad0; new only: $newOnly, every extra piece <= 12 cells); crumbs <= 3 cells: $crumbs in $withCrumbs maps")
    }

    /** the cost of a decision at touch-down (JVM on the build machine; the phone is slower) and of building the function, earlier against new */
    @Test fun speed() {
        val rnd = Random(27)
        val prior = randomPrior(rnd); val off = randomOffsets(rnd, 0.15); val edges = randomEdges(rnd)
        val p = TapFieldParams.free()
        val old = TapField(geo, cands, off, 0.25, prior, p)
        val new = TapField(geo, cands, off, 0.22, prior, p, sigmaYP = 0.28, spaceEdge = edges)
        val xs = DoubleArray(200_000) { rnd.nextDouble() * geo.widthPx }; val ys = DoubleArray(xs.size) { top + rnd.nextDouble() * (bottom - top) }
        val ps = IntArray(xs.size) { printed(xs[it], ys[it]).code }
        fun run(tf: TapField): Double { var s = 0L; val t0 = System.nanoTime(); for (i in xs.indices) s += tf.decide(xs[i], ys[i], ps[i]); val dt = System.nanoTime() - t0; assertTrue(s != 0L); return dt.toDouble() / xs.size }
        repeat(3) { run(old); run(new) }
        val scale = dev.vibeboard.testing.LoadScale.span()
        val a = run(old); val b = run(new)
        repeat(200) { TapField(geo, cands, off, 0.22, prior, p, sigmaYP = 0.28, spaceEdge = edges) }
        val t0 = System.nanoTime(); repeat(1000) { TapField(geo, cands, off, 0.22, prior, p, sigmaYP = 0.28, spaceEdge = edges) }; val build = (System.nanoTime() - t0) / 1000.0
        println("ONEFIELD speed: decide %.0f ns earlier, %.0f ns new; build %.1f us".format(a, b, build / 1000))
        assertTrue(b < scale.bound(20_000.0), "a decision must stay far below a millisecond")
    }
}
