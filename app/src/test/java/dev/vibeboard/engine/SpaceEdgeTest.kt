// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TestKb
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The movable top edge of the space bar, from statistics: the cut-off correction and the two-class decision per column. */
class SpaceEdgeTest {
    private val g = testGeometry(barWidth = 6 * TestKb.P)
    private val p = TestKb.P
    private val barTop get() = TestKb.cy(Keys.SPACE) - TestKb.ROW_H / 2

    /** synthetic data: Space taps land 0.3 P above the center of the bar, spread 0.15 P, none above the bar's stock edge; letters above land per [letterMeans] */
    private fun stats(spaceN: Int = 1700, letterN: Int = 150, letterSd: Float = 0.24f, letterMeans: Map<Char, Float> = mapOf('c' to -0.4f, 'v' to -0.3f, 'b' to -0.1f, 'n' to -0.2f, 'm' to -0.3f)): StatsStore {
        val s = StatsStore()
        feedNormal(s, g, Keys.SPACE, 1.0f * p, -0.3f * p, 1.0f * p, 0.15f * p, spaceN, 1, minDy = -TestKb.ROW_H / 2)
        for ((c, m) in letterMeans) feedNormal(s, g, c.code, 0f, m * p, 0.25f * p, letterSd * p, letterN, c.code.toLong())
        return s
    }

    /** the plain decision unless a test asks for the guard: [tail] is the guard's number of spreads */
    private fun table(s: StatsStore, params: OffsetBuilder.Params = OffsetBuilder.Params(space = SpaceParams(tailK = 0.0))) = OffsetBuilder.build(s, g, params)

    @Test fun theCutOffFitRecoversWhatTheEdgeHid() {
        // a normal distribution (mean 0.3, sd 0.15) of which only values up to 0.6 were seen: 2.0 sd, 2.3% hidden
        val r = Random(5)
        val seen = ArrayList<Double>()
        while (seen.size < 20000) { val u = 0.3 + 0.15 * r.nextGaussian(); if (u <= 0.6) seen.add(u) }
        val m = seen.average(); val v = seen.sumOf { (it - m) * (it - m) } / seen.size
        val (mu, sigma) = SpaceEdge.fitCutOff(m, v, 0.6)
        assertEquals(0.3, mu, 0.01); assertEquals(0.15, sigma, 0.01)
        // without a cut-off the fit is the plain estimate
        val (mu2, s2) = SpaceEdge.fitCutOff(0.1, 0.01, 5.0)
        assertEquals(0.1, mu2, 0.001); assertEquals(0.1, s2, 0.001)
    }

    @Test fun theNormalDistributionFunctionIsRight() {
        assertEquals(0.5, SpaceEdge.cdf(0.0), 1e-6); assertEquals(0.97725, SpaceEdge.cdf(2.0), 1e-4); assertEquals(0.02275, SpaceEdge.cdf(-2.0), 1e-4)
    }

    @Test fun eachLetterAboveTheBarGetsAMoveInsideTheLimitAndNothingElseDoes() {
        val t = table(stats())
        val cols = 'c'.code to 'm'.code
        val moves = "cvbnm".map { t[it.code]!!.spaceEdge }
        println("SPACEEDGE shifts c v b n m (px): $moves")
        for (m in moves) assertTrue(m > 0f && m <= 0.30f * p + 0.01f, "shift $m")
        // b lands higher on its cell than c, so its boundary is lower in the cell: a smaller move
        assertTrue(t['b'.code]!!.spaceEdge < t['c'.code]!!.spaceEdge)
        // nothing else moves: not the other letters, not the bar's neighbors
        for (o in t.offsets) if (o.code.toChar() !in "cvbnm") assertEquals(0f, o.spaceEdge, "${o.code}")
        assertNotNull(cols)
    }

    @Test fun theMoveNeverGoesBelowTheStockEdgeAndTooLittleDataMeansNoMove() {
        // letters that land at the bottom of their cell: the equal-density point is below the stock edge, so no move
        val low = table(stats(letterMeans = mapOf('c' to 0.55f, 'v' to 0.55f, 'b' to 0.55f, 'n' to 0.55f, 'm' to 0.55f)))
        for (c in "cvbnm") assertEquals(0f, low[c.code]!!.spaceEdge)
        assertTrue(table(stats(spaceN = 100)).offsets.all { it.spaceEdge == 0f })                   // too few Space taps
        assertTrue(table(stats(letterN = 5)).offsets.all { it.spaceEdge == 0f })                    // too few taps on the letters
        // one letter with few taps gets none, the others do
        val t = table(StatsStore().also { st -> st.merge(stats(letterMeans = mapOf('c' to -0.4f, 'v' to -0.4f, 'n' to -0.2f, 'm' to -0.2f))); feedNormal(st, g, 'b'.code, 0f, -0.06f * p, 27f, 26f, 5, 9) })
        assertEquals(0f, t['b'.code]!!.spaceEdge); assertTrue(t['c'.code]!!.spaceEdge > 0f)
        // no Space data at all: nothing
        assertTrue(table(StatsStore().also { st -> for (c in "cvbnm") feedNormal(st, g, c.code, 0f, -0.2f * p, 27f, 26f, 100, 3) }).offsets.all { it.spaceEdge == 0f })
    }

    @Test fun theClampLimitsTheMoveAndTheRatioPriorScalesIt() {
        val s = stats()
        val full = table(s)["c".single().code]!!.spaceEdge
        val small = table(s, OffsetBuilder.Params(space = SpaceParams(maxShiftP = 0.10, tailK = 0.0)))['c'.code]!!.spaceEdge
        assertEquals(0.10f * p, small, 0.01f); assertTrue(small < full)
        val pri = table(s, OffsetBuilder.Params(space = SpaceParams(priorScale = 0.01, tailK = 0.0)))['c'.code]!!.spaceEdge
        assertTrue(pri < full, "a smaller weight for Space moves the boundary less: $pri < $full")
    }

    @Test fun theBarsHorizontalLandingOnlyWeighsTheColumnsNotTheirPosition() {
        // the same Space data shifted along the bar: the share per column changes, the boundary hardly does
        fun data(spaceMeanX: Float) = StatsStore().also { s ->
            feedNormal(s, g, Keys.SPACE, spaceMeanX * p, -0.3f * p, 1.0f * p, 0.15f * p, 1700, 1, minDy = -TestKb.ROW_H / 2)
            for ((c, m) in mapOf('c' to -0.4f, 'v' to -0.3f, 'b' to -0.1f, 'n' to -0.2f, 'm' to -0.3f)) feedNormal(s, g, c.code, 0f, m * p, 0.25f * p, 0.24f * p, 150, c.code.toLong())
        }
        val a = table(data(1.0f)); val b = table(data(0.8f))
        for (c in "cvbn") assertEquals(a[c.code]!!.spaceEdge, b[c.code]!!.spaceEdge, 0.15f * p, "$c")
    }

    @Test fun theTableExportsTheShiftAsTheFifthColumn() {
        val t = table(stats())
        val rows = t.rows()
        assertEquals(t['c'.code]!!.spaceEdge, rows.first { it.code == 'c'.code }.spaceEdge)
        assertTrue(abs(rows.first { it.code == 'q'.code }.spaceEdge) == 0f)
    }

    @Test fun theTailGuardKeepsTheLettersOwnLowTaps() {
        val s = stats()                       // letters with a spread of 0.24 P
        val plain = table(s)
        val guarded = OffsetBuilder.build(s, g, OffsetBuilder.Params(space = SpaceParams(tailK = 3.0)))
        val shipped = OffsetBuilder.build(s, g)
        val strict = OffsetBuilder.build(s, g, OffsetBuilder.Params(space = SpaceParams(tailK = 6.0)))
        println("SPACEEDGE guard: plain ${"cvbnm".map { plain[it.code]!!.spaceEdge }} guard 3.0 ${"cvbnm".map { guarded[it.code]!!.spaceEdge }} shipped ${"cvbnm".map { shipped[it.code]!!.spaceEdge }}")
        for (c in "cvbnm") {
            assertTrue(guarded[c.code]!!.spaceEdge <= plain[c.code]!!.spaceEdge, "$c")
            assertTrue(strict[c.code]!!.spaceEdge <= guarded[c.code]!!.spaceEdge, "$c")
            // the boundary leaves at least tailK spreads of the letter above it (spread 0.24 P, floor and shrinkage aside)
            val col = plain[c.code]!!
            val letterMean = TestKb.cy(c.code) + col.y
            val boundary = barTop - guarded[c.code]!!.spaceEdge
            val sigma = 0.24f * p
            assertTrue(guarded[c.code]!!.spaceEdge == 0f || boundary >= letterMean + 3.0f * 0.9f * sigma, "$c: boundary ${boundary - letterMean} px below the landing point")
        }
        assertTrue("cvbnm".any { plain[it.code]!!.spaceEdge > guarded[it.code]!!.spaceEdge })
        assertTrue("cvbnm".all { strict[it.code]!!.spaceEdge == 0f })
        // letters as wide as these leave the shipped guard next to no room (see the replay tool for real data)
        for (c in "cvbnm") assertTrue(shipped[c.code]!!.spaceEdge <= guarded[c.code]!!.spaceEdge && shipped[c.code]!!.spaceEdge < 0.05f * p, "$c")
    }

    @Test fun aColumnWhereNoSpaceIsTypedGetsNoMove() {
        // Space taps all over the right end of the bar: the c column (left) sees none
        val st = StatsStore()
        feedNormal(st, g, Keys.SPACE, 2.2f * p, -0.3f * p, 0.2f * p, 0.15f * p, 1700, 1, minDy = -TestKb.ROW_H / 2)
        for ((c, m) in mapOf('c' to -0.4f, 'v' to -0.3f, 'b' to -0.1f, 'n' to -0.2f, 'm' to -0.3f)) feedNormal(st, g, c.code, 0f, m * p, 0.25f * p, 0.12f * p, 150, c.code.toLong())
        val t = table(st)
        assertEquals(0f, t['c'.code]!!.spaceEdge)
        assertTrue(t['n'.code]!!.spaceEdge > 0f || t['m'.code]!!.spaceEdge > 0f)
    }

    @Test fun withAContextPriorTheEdgeLeavesTheBaseRateOut() {
        // Space typed far more often than any one letter: without the base rate the edge moves less, in every column, and somewhere strictly less
        val s = stats(spaceN = 1700, letterN = 150)
        val t = table(s)
        var lower = 0
        for (c in "cvbnm") {
            val o = t[c.code]!!
            assertTrue(o.spaceEdgeContext <= o.spaceEdge + 1e-3f, "$c: ${o.spaceEdgeContext} <= ${o.spaceEdge}")
            if (o.spaceEdgeContext < o.spaceEdge - 0.5f) lower++
        }
        assertTrue(lower > 0)
        // the edge without the base rate is the edge whose weights are only the share of the Space taps in the column: the same as the edge with the
        // base rate scaled away (priorScale = letter taps / Space taps; every letter here has the same number of taps)
        val cols = HashMap<Int, SpaceColumn>()
        OffsetBuilder.build(s, g, OffsetBuilder.Params(space = SpaceParams(tailK = 0.0)), cols)
        assertTrue(cols.isNotEmpty())
        for (c in "cvbnm") {
            val col = cols[c.code] ?: continue
            val scaled = table(s, OffsetBuilder.Params(space = SpaceParams(tailK = 0.0, priorScale = col.letterTaps / 1700.0)))[c.code]!!.spaceEdge
            assertEquals(scaled, t[c.code]!!.spaceEdgeContext, 0.05f * p, "$c")
        }
    }

    @Test fun theEdgeWithoutTheBaseRateIsOffWhenTheEdgeIsOff() {
        val t = table(stats(), OffsetBuilder.Params(space = SpaceEdgeMode.OFF.params()))
        for (c in "cvbnm") { assertEquals(0f, t[c.code]!!.spaceEdge); assertEquals(0f, t[c.code]!!.spaceEdgeContext) }
    }
}
