// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Comma and period can grow when likely (docs/engine-decoder.md, "Comma and period can grow when likely"; [TapFieldParams.markAllowance], [TapFieldParams.MARK_ALLOWANCE]).
 * With comma and period decided by touch, the context may let a MARK lead the keys beside it by up to the allowance (2 nats): a letter's lead over a mark is its context term less the
 * mark's, clamped to [-allowance, DIGIT_LEAD], so a mark the context finds likelier than the key beside it gets that key's touches near their border; a key the context favors keeps its border.
 * Synthetic geometry and priors.
 */
class MarkAllowanceTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val comma = ','.code; private val period = '.'.code; private val space = 32

    /** the bundled prior after a word that could end: space 84 %, period 6 %, comma 4 %, a few letters that could continue */
    private fun bundled(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }
        p[KeyPrior.indexOf(space)] = 0.84; p[KeyPrior.indexOf(period)] = 0.057; p[KeyPrior.indexOf(comma)] = 0.038
        for ((c, v) in listOf('s' to 0.02, 'r' to 0.01, 'n' to 0.01)) p[KeyPrior.indexOf(c.code)] = v
        for (d in "1234567890") p[KeyPrior.indexOf(d.code)] = 1e-4
        return KeyPrior(p, 0.0, 3)
    }
    /** every key equally likely: no key's context term differs from another's */
    private fun flat(): KeyPrior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { 0.5 }, 0.0, 3)
    /** the marks the least likely of all keys: every key beside them is favored by the context */
    private fun marksLeast(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.05 }
        p[KeyPrior.indexOf(comma)] = 0.001; p[KeyPrior.indexOf(period)] = 0.001; p[KeyPrior.indexOf(space)] = 0.5
        for (d in "1234567890") p[KeyPrior.indexOf(d.code)] = 1e-4
        return KeyPrior(p, 0.0, 3)
    }
    /** a mark (comma or period) far likelier than any letter beside it */
    private fun marksMost(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.001 }
        p[KeyPrior.indexOf(comma)] = 0.4; p[KeyPrior.indexOf(period)] = 0.4; p[KeyPrior.indexOf(space)] = 0.1
        return KeyPrior(p, 0.0, 3)
    }
    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double = 0.25) = TapField(geo, codes, { null }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)
    private fun modes(g: Double) = listOf(TapFieldParams.balanced(g), TapFieldParams.free(g), TapFieldParams.protected(g))
    private fun printedAt(x: Double, y: Double) = geo.printedKey(x, y).code
    private fun isMark(c: Int) = c == comma || c == period
    /** the points of the bottom two rows and a margin of half a key around them, every 3 px */
    private fun grid(): List<DoubleArray> {
        val top = geo.keys.filter { it.code == comma }.minOf { it.cy - it.h * 1.6 }; val bot = geo.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < geo.widthPx) { out.add(doubleArrayOf(x, y)); x += 3.0 }; y += 3.0 }
        return out
    }
    private fun sameEverywhere(a: TapField, b: TapField, what: String) {
        for (p in grid()) { val s = printedAt(p[0], p[1]); assertEquals(a.decide(p[0], p[1], s), b.decide(p[0], p[1], s), "$what: ${p[0]},${p[1]}") }
    }

    @Test fun theModesCarryTheRuleAndTheSwitchLeavesTheOldRule() {
        assertTrue(TapFieldParams.MARK_CONTEXT_LEAD); assertEquals(2.0, TapFieldParams.MARK_ALLOWANCE); assertEquals(TapFieldParams.DIGIT_LEAD, TapFieldParams.MARK_ALLOWANCE)
        for (m in modes(1.0)) { assertEquals(TapFieldParams.MARK_ALLOWANCE, m.markAllowance); assertEquals(0.0, m.markLead) }
        assertEquals(0.0, TapFieldParams.freeWithoutCore().markAllowance)
        assertEquals(0.0, TapFieldParams.balanced(1.0, punctByTouch = false).markAllowance)
        assertEquals(0.0, TapFieldParams.balanced(1.0).withMarkAllowance(0.0).markAllowance)
        // the other parameters are not touched by it
        val b = TapFieldParams.balanced(1.0); val o = b.withMarkAllowance(0.0)
        assertEquals(b.gamma, o.gamma); assertEquals(b.capNats, o.capNats); assertEquals(b.punctByTouch, o.punctByTouch); assertEquals(b.barOffMarks, o.barOffMarks); assertEquals(b.digitLead, o.digitLead)
        assertEquals(b.withTail(true).markAllowance, 2.0); assertEquals(b.withGamma(0.7).markAllowance, 2.0); assertEquals(b.withMarkLead(3.0).markAllowance, 2.0)
    }

    @Test fun withNoContextTheSwitchChangesNothing() {
        for (m in modes(1.0)) sameEverywhere(field(m, null), field(m.withMarkAllowance(0.0), null), "no prior, ${m.capNats}")
    }

    @Test fun withTheContextSwitchedOffTheAllowanceIsNotUsed() {
        for (m in modes(1.0)) { val z = m.withDigitLead(0.0); sameEverywhere(field(z, bundled()), field(z.withMarkAllowance(0.0), bundled()), "digit lead 0") }
    }

    @Test fun withoutCommaAndPeriodByTouchTheSwitchChangesNothing() {
        for (m in modes(1.0)) { val off = m.withPunctByTouch(false); sameEverywhere(field(off, bundled()), field(off.withMarkAllowance(0.0), bundled()), "marks not by touch") }
    }

    @Test fun whereNoKeyIsFavoredOverTheMarkNothingChanges() {
        // a flat context: no key's term differs from another's; a context in which every key beside the marks is likelier than they are: the border is the one it was
        for (pr in listOf(flat(), marksLeast())) for (m in modes(1.0)) sameEverywhere(field(m, pr), field(m.withMarkAllowance(0.0), pr), "mark not favored")
    }

    @Test fun aLikelyMarkOnlyGainsAndNeverLosesAndMoreAllowanceMeansMore() {
        val pts = grid()
        var gained = 0
        for (pr in listOf(bundled(), marksMost())) for (m in modes(1.0)) {
            val f0 = field(m.withMarkAllowance(0.0), pr); val f1 = field(m.withMarkAllowance(1.0), pr); val f2 = field(m, pr); val f3 = field(m.withMarkAllowance(3.0), pr)
            for (p in pts) {
                val s = printedAt(p[0], p[1])
                val d0 = f0.decide(p[0], p[1], s); val d1 = f1.decide(p[0], p[1], s); val d2 = f2.decide(p[0], p[1], s); val d3 = f3.decide(p[0], p[1], s)
                if (isMark(d0)) { assertEquals(d0, d1); assertEquals(d0, d2); assertEquals(d0, d3) }
                if (isMark(d1)) { assertEquals(d1, d2, "monotone 1 to 2 at ${p[0]},${p[1]}"); assertEquals(d1, d3) }
                if (isMark(d2)) assertEquals(d2, d3, "monotone 2 to 3 at ${p[0]},${p[1]}")
                if (d2 != d0) { assertTrue(isMark(d2), "the only gainers are the marks: ${p[0]},${p[1]}"); assertFalse(isMark(d0), "a mark does not take a mark's tap"); gained++ }
                if (d3 != d2) assertTrue(isMark(d3))
            }
        }
        assertTrue(gained > 100, "likely marks gain taps, gained $gained")
    }

    @Test fun aMarkNeverTakesMoreThanTheBorderTheAllowanceGives() {
        // every tap the mark gains is within 2 nats (the allowance) of the key it took it from on touch alone: its touch score is at least that key's less the allowance
        val pts = grid(); var gained = 0
        for (pr in listOf(bundled(), marksMost())) for (m in modes(1.0)) {
            val f0 = field(m.withMarkAllowance(0.0), pr); val f2 = field(m, pr)
            for (p in pts) {
                val s = printedAt(p[0], p[1]); val d0 = f0.decide(p[0], p[1], s); val d2 = f2.decide(p[0], p[1], s)
                if (d2 == d0 || !isMark(d2)) continue
                val k = geo.keys.firstOrNull { it.code == d0 } ?: continue
                if (Math.abs(p[0] - k.cx) > k.w * 0.75 || Math.abs(p[1] - k.cy) > k.h * 0.75) continue   // beyond the one-pitch reach the soft reach penalty (Free) also counts
                gained++
                assertTrue(f2.logTouch(d2, p[0], p[1]) - f2.logTouch(d0, p[0], p[1]) >= -TapFieldParams.MARK_ALLOWANCE - 1e-9,
                    "${d2.toChar()} took ${d0.toChar()} at ${p[0]},${p[1]}: touch ${f2.logTouch(d2, p[0], p[1])} against ${f2.logTouch(d0, p[0], p[1])}")
            }
        }
        assertTrue(gained > 50, "checked $gained gained taps")
    }

    @Test fun everyKeysCenterKeepsItsKeyWhateverTheContextFavors() {
        for (pr in listOf(bundled(), marksMost(), marksLeast(), flat())) for (m in modes(1.0)) {
            val f = field(m, pr)
            for (k in geo.keys) { if (!(k.isLetter || k.isDigit || k.code == comma || k.code == period)) continue
                assertEquals(k.code, f.decide(k.cx, k.cy, k.code), "center of ${k.code.toChar()}") }
        }
    }

    @Test fun theDecisionIsTheBruteForceOneAndTheBarNeverTakesAMark() {
        val r = Random(11)
        for (pr in listOf(bundled(), marksMost())) for (m in modes(1.0)) {
            val f = field(m, pr)
            val top = geo.keys.minOf { it.cy }; val bot = geo.keys.maxOf { it.cy + it.h / 2 }
            repeat(6000) {
                val x = r.nextDouble() * geo.widthPx; val y = top + r.nextDouble() * (bot - top)
                val s = printedAt(x, y)
                assertEquals(f.decideBrute(x, y, s), f.decide(x, y, s), "decide = brute at $x,$y")
                if (s == comma || s == period) { val k = geo.keys.first { it.code == s }
                    if (Math.abs(x - k.cx) < k.w / 2 && Math.abs(y - k.cy) < k.h / 2) assertTrue(f.decide(x, y, s) != space, "the bar takes no touch inside a mark's cell at $x,$y") }
            }
        }
    }
}
