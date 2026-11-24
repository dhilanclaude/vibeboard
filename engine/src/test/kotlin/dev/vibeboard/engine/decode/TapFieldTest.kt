// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The single tap decision ([TapField]): the fast decision equals the definition, the regions are connected and never thin, the keys that must keep
 * their area keep it. Synthetic geometry (the standard layout), synthetic priors and offsets.
 */
class TapFieldTest {
    private val geo = KeyboardGeometry.standard()
    private val cands = TapField.candidates(geo)
    private val top = geo.keys.minOf { it.cy - it.h / 2 }; private val bottom = geo.keys.maxOf { it.cy + it.h / 2 }
    private val fn = geo.keys.filter { it.code < 0 }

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

    private fun field(rnd: Random, mode: TapMode, prior: KeyPrior? = randomPrior(rnd), gamma: Double = 0.5): TapField =
        TapField(geo, cands, randomOffsets(rnd, 0.15), 0.15 + 0.2 * rnd.nextDouble(), prior, TapFieldParams.of(mode, gamma)!!)

    @Test fun fastDecisionEqualsTheDefinition() {
        val rnd = Random(11)
        var n = 0; var moved = 0
        for (f in 0 until 200) {
            val tf = field(rnd, if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE, gamma = listOf(0.3, 0.5, 1.0)[f % 3])
            repeat(2000) {
                // the whole keyboard and a margin around it
                val x = -20 + rnd.nextDouble() * (geo.widthPx + 40); val y = top - 20 + rnd.nextDouble() * (bottom - top + 40)
                val p = printed(x, y).code
                val a = tf.decide(x, y, p); val b = tf.decideBrute(x, y, p)
                assertEquals(b, a, "at $x,$y printed $p")
                n++; if (a != p) moved++
            }
        }
        println("TAPFIELD brute: $n points, $moved decided away from the printed key, 0 differences")
    }

    @Test fun keysThatAreNotCandidatesKeepExactlyTheirCells() {
        val rnd = Random(12)
        for (f in 0 until 100) {
            val tf = field(rnd, if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE, gamma = 1.0)
            repeat(3000) {
                val x = rnd.nextDouble() * geo.widthPx; val y = top + rnd.nextDouble() * (bottom - top)
                val p = printed(x, y)
                val d = tf.decide(x, y, p.code)
                if (p.code < 0) assertEquals(p.code, d)                 // Shift, Backspace, 123, Enter never lose area
                assertTrue(d >= 0 || d == p.code, "a function key gained area at $x,$y")
            }
        }
    }

    /** the printed key: the cell that contains the point, else the cell nearest to it (the app's hit boxes leave no gaps between keys) */
    private fun printed(x: Double, y: Double): Key = geo.keyAt(x, y) ?: geo.keys.minByOrNull { k ->
        val dx = maxOf(k.cx - k.w / 2 - x, x - (k.cx + k.w / 2), 0.0); val dy = maxOf(k.cy - k.h / 2 - y, y - (k.cy + k.h / 2), 0.0); dx * dx + dy * dy
    }!!

    /**
     * With no prior and no offsets the regions are the nearest key centres (a horizontal segment for the wide keys): the printed cell everywhere
     * except in the small corner triangles where two staggered rows meet (a touch there is nearer the centre of the key in the other row).
     */
    @Test fun noPriorAndNoOffsetsGiveThePrintedCellsAwayFromStaggeredCorners() {
        for (mode in listOf(TapMode.PROTECTED, TapMode.FREE)) {
            val tf = TapField(geo, cands, { null }, 0.3, null, TapFieldParams.of(mode)!!)
            var n = 0; var differ = 0
            var y = top + 0.5
            while (y < bottom) {
                var x = 0.5
                while (x < geo.widthPx) {
                    val p = geo.keyAt(x, y); if (p == null) { x += 3.0; continue }; val d = tf.decide(x, y, p.code); n++
                    if (d != p.code) {
                        differ++
                        val q = geo.byCode[d]!!
                        // only across a row border, within an eighth of a row height of it (the corners of staggered rows, the ends of a letter above the bar)
                        assertTrue(Math.abs(q.cy - p.cy) > 1 && minOf(Math.abs(y - (p.cy - p.h / 2)), Math.abs(y - (p.cy + p.h / 2))) < 0.12 * p.h, "$mode at $x,$y: $d for ${p.code}")
                    }
                    x += 3.0
                }
                y += 3.0
            }
            println("TAPFIELD flat $mode: %.2f %% of the keyboard differs from the printed cells (staggered corners)".format(100.0 * differ / n))
        }
    }

    @Test fun protectedCoreKeepsThePrintedKeyAgainstThePrior() {
        val rnd = Random(13)
        repeat(100) {
            val prior = randomPrior(rnd); val off = randomOffsets(rnd, 0.1); val s = 0.15 + 0.2 * rnd.nextDouble()
            val with = TapField(geo, cands, off, s, prior, TapFieldParams.protected())
            val without = TapField(geo, cands, off, s, null, TapFieldParams.protected())
            repeat(2000) {
                val x = rnd.nextDouble() * geo.widthPx; val y = top + rnd.nextDouble() * (bottom - top)
                val p = printed(x, y)
                if (p.code >= 0 && PriorRule.inCore(x, y, p, geo.pitch, 0.5)) {
                    val a = with.decide(x, y, p.code)
                    // in the core only the touch term can take the point from the printed key, never the prior
                    if (a != p.code) assertEquals(without.decide(x, y, p.code), a)
                }
            }
        }
    }

    @Test fun theSpaceBarNeverVanishesInFree() {
        val rnd = Random(14)
        val bar = geo.byCode[32]!!
        repeat(200) {
            // the worst case for the bar: a letter or the period overwhelmingly likely, the space at nothing
            val lexNext = DoubleArray(KeyPrior.CODES.size); lexNext[rnd.nextInt(26)] = 1.0
            val prior = KeyPrior.mix(lexNext, 1.0, 0.0, KeyPriorParams(unknownFloor = 0.0), 1)
            val tf = TapField(geo, cands, randomOffsets(rnd, 0.15), 0.35, prior, TapFieldParams.free(1.0))
            var y = bar.cy - 0.1 * bar.h
            while (y < bar.cy + bar.h / 2) { var x = bar.cx - bar.w / 2 + 1; while (x < bar.cx + bar.w / 2) { assertEquals(32, tf.decide(x, y, 32)); x += 4.0 }; y += 4.0 }
        }
    }

    /** the decision map on a [step] px grid: label = index of the code in [cands] + 1, function keys -(index) */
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
     * Every key's region is one 4-connected piece with a 6 x 6 px square, apart from crumbs of at most 3 px (2 px grid: 6 x 6 px) where a region
     * narrows to a point or meets a function key's corner; at the shipped gamma no larger extra piece, ever. The crumbs are counted, for the plain
     * function and with [TapFieldParams.walls] (the experiment, left off).
     */
    @Test fun regionsAreConnectedAndNeverThin() {
        val rnd = Random(15)
        var maps = 0; val crumbs = IntArray(2); val mapsWithCrumbs = IntArray(2); var strongMaps = 0; var strongBad = 0
        for (f in 0 until 120) for (mode in listOf(TapMode.PROTECTED, TapMode.FREE)) {
            val gamma = if (f % 2 == 0) 0.5 else 1.0     // the shipped weight (asserted) and twice it (counted)
            val prior = randomPrior(rnd); val off = randomOffsets(rnd, 0.15); val s = 0.15 + 0.2 * rnd.nextDouble()
            for (walls in listOf(false, true)) {
                val p0 = TapFieldParams.of(mode, gamma)!!
                val p = TapFieldParams(p0.gamma, p0.capNats, p0.core, p0.reach, p0.minProb, p0.spaceFloor, p0.minSigma, p0.maxSigma, walls)
                val (g, w, h) = map(TapField(geo, cands, off, s, prior, p), 2.0)
                val res = RegionCheck.check(g, w, h, minWidth = 3, tipPx = 3, crumbsOk = true)
                val wi = if (walls) 1 else 0
                if (gamma == 1.0) { if (!walls) { strongMaps++; if (res.problems.isNotEmpty()) strongBad++ }; continue }
                if (!walls) { assertTrue(res.problems.isEmpty(), "$mode map $f: ${res.problems}"); maps++ }
                crumbs[wi] += res.tips; if (res.tips > 0) mapsWithCrumbs[wi]++
            }
        }
        println("TAPFIELD regions: $maps maps at gamma 0.5 (2 px grid): every key one piece with a 6x6 px square apart from crumbs of <= 3 cells: " +
            "${crumbs[0]} crumbs in ${mapsWithCrumbs[0]} maps (with walls: ${crumbs[1]} in ${mapsWithCrumbs[1]}); at gamma 1: $strongBad of $strongMaps maps " +
            "have a larger extra piece or a thin one")
    }
}

