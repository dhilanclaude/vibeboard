// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Guard against stray periods" (docs/engine-decoder.md "The mark guard"; [MarkGuard], [TapField.decide] with margins). Synthetic text and geometry.
 */
class MarkGuardTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val comma = ','.code; private val period = '.'.code; private val space = 32
    private fun c(ch: Char) = ch.code

    // ---- the classes and the context margins

    @Test fun classesFromTheTextAroundTheCursor() {
        assertEquals(MarkGuard.Ctx.LETTER, MarkGuard.classOf(c('o'), c('l'), -1, false))
        assertEquals(MarkGuard.Ctx.MID, MarkGuard.classOf(c('o'), c('l'), c('w'), false))
        assertEquals(MarkGuard.Ctx.DIGIT, MarkGuard.classOf(c('3'), c(' '), -1, false))
        assertEquals(MarkGuard.Ctx.SPACE, MarkGuard.classOf(c(' '), c('o'), -1, false))
        assertEquals(MarkGuard.Ctx.OTHER, MarkGuard.classOf(c(' '), c('o'), -1, true), "the automatic space: the mark takes its place")
        assertEquals(MarkGuard.Ctx.OTHER, MarkGuard.classOf(c(' '), '\n'.code, -1, false), "an indent")
        assertEquals(MarkGuard.Ctx.OTHER, MarkGuard.classOf(c(' '), -1, -1, false), "a space at the start of the text")
        assertEquals(MarkGuard.Ctx.MARK, MarkGuard.classOf(c(','), c('o'), -1, false))
        assertEquals(MarkGuard.Ctx.OTHER, MarkGuard.classOf(c(')'), c('o'), -1, false))
        assertEquals(MarkGuard.Ctx.OTHER, MarkGuard.classOf(-1, -1, -1, false))
        assertEquals(MarkGuard.Ctx.OTHER, MarkGuard.classOf('\n'.code, c('o'), -1, false))
    }

    @Test fun theContextMargins() {
        assertEquals(MarkGuard.SPACE_NATS, MarkGuard.periodNats(MarkGuard.Ctx.SPACE, 0, -1))
        assertEquals(MarkGuard.MARK_NATS, MarkGuard.periodNats(MarkGuard.Ctx.MARK, 0, -1), "after a comma")
        assertEquals(0.0, MarkGuard.periodNats(MarkGuard.Ctx.MARK, 1, -1), "the second period of an ellipsis")
        assertEquals(0.0, MarkGuard.periodNats(MarkGuard.Ctx.MARK, 2, -1), "the third")
        assertEquals(MarkGuard.MARK_NATS, MarkGuard.periodNats(MarkGuard.Ctx.MARK, 3, -1), "the fourth")
        assertEquals(MarkGuard.MID_NATS, MarkGuard.periodNats(MarkGuard.Ctx.MID, 0, c('w')))
        assertEquals(0.0, MarkGuard.periodNats(MarkGuard.Ctx.MID, 0, c('W')), "an initial or a name")
        for (k in listOf(MarkGuard.Ctx.LETTER, MarkGuard.Ctx.DIGIT, MarkGuard.Ctx.OTHER)) assertEquals(0.0, MarkGuard.periodNats(k, 0, c('w')), k.id)
    }

    @Test fun periodRunCountsThePeriodsBeforeTheCursor() {
        assertEquals(0, MarkGuard.periodRun(null)); assertEquals(0, MarkGuard.periodRun("a")); assertEquals(2, MarkGuard.periodRun("a.."))
        assertEquals(1, MarkGuard.periodRun("a.b."))
    }

    // ---- the learned margin

    @Test fun learnedMarginIsZeroAtRestAndOnlyGrows() {
        assertEquals(0.0, MarkGuard.learnedNats(0, 0)); assertEquals(0.0, MarkGuard.learnedNats(0, 500)); assertEquals(0.0, MarkGuard.learnedNats(3, 100), "fewer slips than expected")
        var last = 0.0
        for (s in listOf(5L, 10L, 20L, 50L, 100L, 1000L)) { val v = MarkGuard.learnedNats(s, 200); assertTrue(v >= last, "$s"); last = v }
        assertEquals(MarkGuard.LEARN_MAX, MarkGuard.learnedNats(1000, 200))
        assertTrue(MarkGuard.learnedNats(15, 200) in 0.2..0.5, "${MarkGuard.learnedNats(15, 200)}")
        assertEquals(MarkGuard.LEARN_MAX, MarkGuard.learnedNats(30, 200))
    }

    @Test fun marginsAreBounded() {
        assertEquals(MarkGuard.TOTAL_MAX, MarkGuard.periodMargin(MarkGuard.Ctx.SPACE, 0, -1, MarkGuard.LEARN_MAX))
        assertEquals(0.0, MarkGuard.periodMargin(MarkGuard.Ctx.LETTER, 0, -1, 0.0))
        assertEquals(0.0, MarkGuard.commaMargin(5.0), "the comma is not acted on: a margin there lost three to four intended commas per stray one avoided"); assertEquals(0.0, MarkGuard.commaMargin(-1.0))
    }

    @Test fun outcomes() {
        assertEquals(MarkGuard.BACK_SPACE, MarkGuard.backOutcome(true, false, false)); assertEquals(MarkGuard.BACK_LETTER, MarkGuard.backOutcome(false, true, false))
        assertEquals(MarkGuard.BACK_MARK, MarkGuard.backOutcome(false, false, true)); assertEquals(MarkGuard.BACK_NONE, MarkGuard.backOutcome(false, false, false))
        assertTrue(MarkGuard.isSlip(MarkGuard.BACK_SPACE)); assertFalse(MarkGuard.isSlip(MarkGuard.BACK_NONE)); assertFalse(MarkGuard.isSlip(MarkGuard.KEPT))
        assertEquals("in", MarkGuard.distBucket(0.3)); assertEquals("on", MarkGuard.distBucket(0.0)); assertEquals("out1", MarkGuard.distBucket(-0.2)); assertEquals("out2", MarkGuard.distBucket(-0.9))
    }

    // ---- the decision with a margin

    /** the bundled prior after a word that could end */
    private fun bundled(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }
        p[KeyPrior.indexOf(space)] = 0.84; p[KeyPrior.indexOf(period)] = 0.057; p[KeyPrior.indexOf(comma)] = 0.038
        for (d in "1234567890") p[KeyPrior.indexOf(d.code)] = 1e-4
        return KeyPrior(p, 0.0, 3)
    }
    private fun field(prior: KeyPrior?, sigma: Double = 0.25) = TapField(geo, codes, { null }, sigma, prior, TapFieldParams.balanced(1.0), sigmaYP = sigma * 1.14, slip = 0.01)
    private fun printedAt(x: Double, y: Double) = geo.printedKey(x, y).code
    private fun grid(): List<DoubleArray> {
        val top = geo.keys.filter { it.code == comma }.minOf { it.cy - it.h * 1.6 }; val bot = geo.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < geo.widthPx) { out.add(doubleArrayOf(x, y)); x += 3.0 }; y += 3.0 }
        return out
    }
    private fun isMark(k: Int) = k == comma || k == period

    @Test fun marginZeroIsTheDecisionAsBefore() {
        val f = field(bundled())
        for (p in grid()) { val s = printedAt(p[0], p[1]); assertEquals(f.decide(p[0], p[1], s), f.decide(p[0], p[1], s, null, 0.0, 0.0), "${p[0]},${p[1]}") }
    }

    @Test fun aMarginOnlyTakesTouchesFromTheMarkAndTheOthersKeepTheirs() {
        val f = field(bundled())
        var taken = 0; var changedOther = 0
        for (p in grid()) {
            val s = printedAt(p[0], p[1])
            val a = f.decide(p[0], p[1], s); val b = f.decide(p[0], p[1], s, null, 1.5, 0.0)
            if (a == b) continue
            if (a == period) taken++ else changedOther++
            assertFalse(b == period, "a margin never gives a touch to the period")
        }
        assertTrue(taken > 0, "a margin of 1.5 nats moves the period's border")
        assertEquals(0, changedOther, "only touches the period had change")
    }

    @Test fun theCommaIsNotMovedByThePeriodMarginAndTheBiggerTheMarginTheMoreIsTaken() {
        val f = field(bundled())
        var commaMoved = 0; val takenBy = DoubleArray(3)
        for (p in grid()) {
            val s = printedAt(p[0], p[1])
            val a = f.decide(p[0], p[1], s)
            if (a == comma && f.decide(p[0], p[1], s, null, 2.5, 0.0) != comma) commaMoved++
            for ((i, m) in listOf(0.5, 1.0, 2.0).withIndex()) if (a == period && f.decide(p[0], p[1], s, null, m, 0.0) != period) takenBy[i]++
        }
        assertEquals(0, commaMoved)
        assertTrue(takenBy[0] <= takenBy[1] && takenBy[1] <= takenBy[2], takenBy.toList().toString())
        assertTrue(takenBy[2] > takenBy[0])
    }

    @Test fun theDecisionWithAMarginIsTheBruteForceOne() {
        val f = field(bundled())
        for (m in listOf(0.7, 1.5)) for (p in grid()) {
            val s = printedAt(p[0], p[1])
            assertEquals(f.decideBrute(p[0], p[1], s, m, 0.4), f.decide(p[0], p[1], s, null, m, 0.4), "margin $m at ${p[0]},${p[1]}")
        }
    }

    @Test fun withoutAPriorNothingIsMoved() {
        val f = field(null)
        for (p in grid()) { val s = printedAt(p[0], p[1]); assertEquals(f.decide(p[0], p[1], s), f.decide(p[0], p[1], s, null, 0.0, 0.0)) }
        assertTrue(isMark(period))
    }
}
