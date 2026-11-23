// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The neighbourhood of the context-aware key targets ([PriorRuleParams.reach], [PriorRule.near]): the prior may only choose a key whose cell is
 * within one letter pitch of the touch. Synthetic geometry and priors.
 */
class KeyNearTest {
    private val geo = KeyboardGeometry.standard()
    private fun model(sd: Double) = TouchModel.simple(geo, sd, tailWeight = 0.04, tailScale = 3.0)
    // the generic model (sd 0.30 key) and two narrower ones, as a fit to very regular taps gives (the emulator taps key centres): the narrower the
    // spreads, the more of the keyboard lies where every key is down to the tail or the uniform outlier floor and only the prior decides
    private val sds = doubleArrayOf(0.30, 0.15, 0.08)
    private val narrow = model(0.08)
    private val cands = geo.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()
    private val before = PriorRuleParams(0.5, 3.0, 0.5)                 // main: any candidate
    private val now = PriorRuleParams(0.5, 3.0, 0.5, reach = 1.0)        // the app's operating point (KeyPriors.RULE)
    private val space = geo.byCode[32]!!

    /** two cells touch (share a border or a corner) */
    private fun adjacent(a: Key, b: Key): Boolean {
        val dx = maxOf(a.cx - a.w / 2 - (b.cx + b.w / 2), b.cx - b.w / 2 - (a.cx + a.w / 2), 0.0)
        val dy = maxOf(a.cy - a.h / 2 - (b.cy + b.h / 2), b.cy - b.h / 2 - (a.cy + a.h / 2), 0.0)
        return dx < 0.5 && dy < 0.5
    }

    private fun randomPrior(rnd: Random): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size)
        repeat(1 + rnd.nextInt(4)) { lexNext[rnd.nextInt(KeyPrior.CODES.size)] += rnd.nextDouble() }
        if (rnd.nextInt(4) == 0) lexNext[KeyPrior.indexOf(32)] += rnd.nextDouble()
        return KeyPrior.mix(lexNext, lexNext.sum(), 0.001 + 0.4 * rnd.nextDouble(), KeyPriorParams(), 1)
    }

    @Test fun decisionsChangeOnlyWhereAKeyThatIsNotAdjacentWon() { for (sd in sds) changes(sd) }

    private fun changes(sd: Double) {
        val model = model(sd)
        val rnd = Random(65)
        val top = geo.keys.minOf { it.cy - it.h / 2 }; val bottom = geo.keys.maxOf { it.cy + it.h / 2 }
        val why = IntArray(2)
        var taps = 0; var flipsBefore = 0; var changed = 0; var changedToStatic = 0; var changedAdjacentCell = 0
        repeat(300_000) {
            val x = rnd.nextDouble() * geo.widthPx; val y = top + rnd.nextDouble() * (bottom - top)
            val printed = geo.printedKey(x, y)
            if (cands.indexOf(printed.code) < 0) return@repeat
            val static = if (rnd.nextInt(4) == 0) cands.filter { adjacent(geo.byCode[it]!!, printed) }.random(rnd) else printed.code
            val prior = randomPrior(rnd)
            taps++
            val a = PriorRule.decide(x, y, static, printed, prior, model, cands, before, why)
            val k1 = why[1]
            val b = PriorRule.decide(x, y, static, printed, prior, model, cands, now)
            if (a != static) flipsBefore++
            if (a != b) {
                changed++
                // the former choice lay more than a pitch from the touch (sometimes a diagonal neighbour of the printed cell, from a touch at its far side)
                val far = geo.byCode[k1]!!
                assertTrue(!PriorRule.near(geo, k1, x, y, 1.0), "($x,$y) in ${printed.code}: $k1 was chosen before")
                if (adjacent(far, printed)) changedAdjacentCell++
                if (b == static) changedToStatic++
            }
            // whatever the rule chooses is the printed key, the static key, or a key within a pitch
            assertTrue(b == static || b == printed.code || PriorRule.near(geo, b, x, y, 1.0), "($x,$y): $b")
        }
        println("KEYNEAR sd=$sd taps=$taps flips_before=$flipsBefore changed=$changed (${"%.4f".format(100.0 * changed / taps)}% of taps, " +
            "${"%.2f".format(100.0 * changed / maxOf(1, flipsBefore))}% of the former flips) changed_to_static=$changedToStatic of_which_the_former_key_touches_the_printed_cell=$changedAdjacentCell")
        assertTrue(taps > 200_000 && flipsBefore > 1000)
    }

    @Test fun theTopBandOfTheSpaceBarNeverGivesAKeyTwoRowsUp() {
        val model = narrow
        val top = space.cy - space.h / 2
        val bottomRow = "zxcvbnm".map { it.code }.toSet()
        for (far in "asdfghjklqwertyuiop") {
            val prior = KeyPrior.mix(DoubleArray(KeyPrior.CODES.size).also { it[KeyPrior.indexOf(far.code)] = 1.0 }, 1.0, 0.0005, KeyPriorParams(), 1)
            var x = space.cx - space.w / 2 + 1.0
            var old = 0
            while (x < space.cx + space.w / 2 - 1.0) {
                var y = top + 0.5
                while (y < top + 0.25 * space.h) {
                    val k = PriorRule.decide(x, y, 32, space, prior, model, cands, now)
                    assertTrue(k == 32 || (k in bottomRow && PriorRule.near(geo, k, x, y, 1.0)), "($x,$y) prior on $far: $k")
                    if (PriorRule.decide(x, y, 32, space, prior, model, cands, before) == far.code) old++
                    y += 3.0
                }
                x += 3.0
            }
            if (far == 'a') assertTrue(old > 0, "before, 'a' took $old taps of the top band (the flaw)")
        }
    }

    @Test fun theNeighbourhood() {
        val g = geo.byCode['g'.code]!!
        val x = g.cx + 0.4 * g.w; val y = g.cy                              // the right, non-core part of g
        assertTrue(PriorRule.near(geo, 'h'.code, x, y, 1.0)); assertTrue(PriorRule.near(geo, 'f'.code, x, y, 1.0))
        assertTrue(!PriorRule.near(geo, 'j'.code, x, y, 1.0)); assertTrue(!PriorRule.near(geo, 'd'.code, x, y, 1.0))
        assertTrue(PriorRule.near(geo, 'y'.code, x, y, 1.0)); assertTrue(PriorRule.near(geo, 'b'.code, x, y, 1.0))
        val c = geo.byCode['c'.code]!!
        val sx = c.cx; val sy = space.cy - space.h / 2 + 10                // the space bar's top band, under c
        for (k in "xcv") assertTrue(PriorRule.near(geo, k.code, sx, sy, 1.0), "$k")
        for (k in "zbasdfg") assertTrue(!PriorRule.near(geo, k.code, sx, sy, 1.0), "$k")
        assertTrue(PriorRule.near(geo, 'q'.code, 0.0, 0.0, Double.POSITIVE_INFINITY))
    }
}
