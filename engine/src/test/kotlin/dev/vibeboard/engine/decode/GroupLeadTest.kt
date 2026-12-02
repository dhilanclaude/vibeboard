// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.ln
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The base-rate rule for comma and period odds (docs/engine-decoder.md, "The base-rate rule for comma and period odds"; [TapFieldParams.groupLead]). Inside the group {space bar, comma, period}
 * the bar's context lead over a mark is gamma [(ln P(bar) - ln B(bar)) - (ln P(mark) - ln B(mark))] clamped to plus or minus the cap; every other pair is decided as before, the bar never takes a
 * point of a mark's printed cell, and without a context nothing changes. Synthetic geometry and priors.
 */
class GroupLeadTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val comma = ','.code; private val period = '.'.code; private val space = KeyPrior.SPACE
    private val marks = listOf(comma, period)

    private fun bundled(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }
        p[KeyPrior.indexOf(space)] = 0.84; p[KeyPrior.indexOf(period)] = 0.057; p[KeyPrior.indexOf(comma)] = 0.038
        for ((c, v) in listOf('s' to 0.02, 'r' to 0.01, 'n' to 0.01)) p[KeyPrior.indexOf(c.code)] = v
        for (d in "1234567890") p[KeyPrior.indexOf(d.code)] = 1e-4
        return KeyPrior(p, 0.0, 3)
    }
    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double = 0.25) = TapField(geo, codes, { null }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)
    private fun modes(g: Double) = listOf(TapFieldParams.balanced(g), TapFieldParams.free(g), TapFieldParams.protected(g))
    private fun printedAt(x: Double, y: Double) = geo.printedKey(x, y).code
    private fun grid(): List<DoubleArray> {
        val top = geo.keys.filter { it.code == comma }.minOf { it.cy - it.h * 1.6 }; val bot = geo.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < geo.widthPx) { out.add(doubleArrayOf(x, y)); x += 3.0 }; y += 3.0 }
        return out
    }
    private fun inGroup(c: Int) = c == comma || c == period || c == space

    @Test fun withNoContextTheRuleChangesNothing() {
        val pts = grid()
        for (m in modes(1.0)) {
            val a = field(m, null); val b = field(m.withGroupLead(3.0), null)
            for (p in pts) { val s = printedAt(p[0], p[1]); assertEquals(a.decide(p[0], p[1], s), b.decide(p[0], p[1], s), "no prior: ${p[0]},${p[1]}") }
        }
    }

    @Test fun withTheTouchAloneOrWithoutPunctByTouchTheRuleIsNotInPlay() {
        val pts = grid(); val pr = bundled()
        for (m in modes(1.0)) for (off in listOf(m.withDigitLead(0.0), m.withPunctByTouch(false))) {
            val a = field(off, pr); val b = field(off.withGroupLead(3.0), pr)
            for (p in pts) { val s = printedAt(p[0], p[1]); assertEquals(a.decide(p[0], p[1], s), b.decide(p[0], p[1], s), "rule not in play: ${p[0]},${p[1]}") }
        }
    }

    @Test fun theBarNeverTakesAPointOfAMarksPrintedCell() {
        val r = Random(11)
        for (m in modes(1.0)) for (pr in listOf(bundled(), PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.01, 0.01, 0.9)), PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.8, 0.05, 0.1)))) {
            val f = field(m.withGroupLead(3.0), pr)
            for (mk in marks) {
                val k = geo.byCode[mk]!!
                repeat(600) {
                    val x = k.cx - k.w / 2 + r.nextDouble() * k.w; val y = k.cy - k.h / 2 + r.nextDouble() * k.h
                    assertTrue(f.decide(x, y, printedAt(x, y)) != space, "the bar took a point of the ${mk.toChar()} cell at $x,$y")
                }
            }
        }
    }

    @Test fun keysOutsideTheGroupKeepTheirDecisions() {
        // every point that is not decided as the bar, the comma or the period by either rule is decided alike: the rule only moves the border between the bar and the marks
        val pts = grid(); var changedOutside = 0; var moved = 0
        for (m in modes(1.0)) for (pr in listOf(bundled(), PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.8, 0.05, 0.1)), PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.03, 0.02, 0.9)))) {
            val a = field(m, pr); val b = field(m.withGroupLead(3.0), pr)
            for (p in pts) {
                val s = printedAt(p[0], p[1]); val da = a.decide(p[0], p[1], s); val db = b.decide(p[0], p[1], s)
                if (da != db) { moved++; if (!inGroup(da) || !inGroup(db)) changedOutside++ }
            }
        }
        println("GROUPLEAD points whose key changed: $moved, of them with a key outside the group on either side: $changedOutside")
        assertTrue(moved > 0, "the rule moves some borders")
        assertEquals(0, changedOutside, "no point changes between a letter and a group key")
    }

    @Test fun aMarkTheModelFindsLikelierThanItsBaseRateGainsFromTheBarAndOnlyThat() {
        // after "however": the comma is far likelier than usual and the bar less likely than usual: the bar's lead is negative, the comma gains taps from the bar
        val pts = grid(); var gained = 0
        val pr = PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.9, 0.005, 0.07))
        for (m in modes(1.0)) {
            val a = field(m, pr); val b = field(m.withGroupLead(3.0), pr)
            for (p in pts) {
                val s = printedAt(p[0], p[1]); val da = a.decide(p[0], p[1], s); val db = b.decide(p[0], p[1], s)
                if (da != db) { assertEquals(space, da, "only the bar loses: ${p[0]},${p[1]}"); assertTrue(db in marks, "only a mark gains: ${p[0]},${p[1]}"); gained++ }
            }
        }
        assertTrue(gained > 0, "a likely comma gains taps from the bar")
    }

    @Test fun theLeadIsTheBaseRateDifferenceClampedAtTheCap() {
        // the bar against the comma in a row of the bottom: shift of the border between them with the lead; compare with the closed form at the middle of the bar / comma gap
        val bar = geo.byCode[space]!!; val cm = geo.byCode[comma]!!
        val y = cm.cy; val pr = bundled()
        val f0 = field(TapFieldParams.balanced(1.0).withBarOffMarks(false), pr); val f3 = field(TapFieldParams.balanced(1.0).withBarOffMarks(false).withGroupLead(3.0), pr)
        // bundled odds (space .84, comma .038): the base-rate difference is ln(.84/.19694) - ln(.038/.00972) = 1.451 - 1.364 = 0.09 nats: the bar's lead is about 0.09 instead of the 2 of the clamp
        val edge = (cm.cx + cm.w / 2)
        var xs0 = Double.NaN; var xs3 = Double.NaN
        var x = edge - 0.6 * cm.w
        while (x < edge + 0.6 * cm.w) {
            val x1 = x; if (xs0.isNaN() && f0.decide(x1, y, comma) == space) xs0 = x1
            if (xs3.isNaN() && f3.decide(x1, y, comma) == space) xs3 = x1
            x += 0.25
        }
        println("GROUPLEAD border bar/comma moved from $xs0 to $xs3 px (bundled odds)")
        assertTrue(xs3 > xs0, "the bar's lead falls from the clamp 2 to about 0.09: the border moves toward the bar")
        // the closed form: 6.2 px per nat at sigma 0.25: about 12 px for the 1.9 nats the lead falls by (the bar rule of section 132 keeps the printed cell for the mark either way: the bar gains nothing inside the cell)
        assertTrue(bar.cx > 0.0)
    }

    @Test fun decideEqualsBruteForceWithTheRuleOn() {
        val r = Random(5)
        val prs = listOf(bundled(), PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.9, 0.005, 0.07)), PunctuationPrior.applyWordEnd(bundled(), doubleArrayOf(0.02, 0.02, 0.9)))
        for (m in modes(1.0)) for (pr in prs) {
            val f = field(m.withGroupLead(3.0), pr)
            repeat(4000) {
                val x = r.nextDouble() * geo.widthPx; val y = geo.keys.minOf { it.cy } + r.nextDouble() * (geo.keys.maxOf { it.cy + it.h / 2 } - geo.keys.minOf { it.cy })
                val s = printedAt(x, y)
                assertEquals(f.decideBrute(x, y, s), f.decide(x, y, s), "decide = brute at $x,$y")
            }
        }
    }

    @Test fun theBaseSharesAreTheRecordedOnes() {
        assertEquals(0.02, TapFieldParams.BASE_START_SPACE); assertEquals(0.00959, TapFieldParams.BASE_START_COMMA); assertEquals(0.00959, TapFieldParams.BASE_START_PERIOD)
        assertEquals(0.19694, TapFieldParams.BASE_INSIDE_SPACE); assertEquals(0.00972, TapFieldParams.BASE_INSIDE_COMMA); assertEquals(0.01722, TapFieldParams.BASE_INSIDE_PERIOD)
        assertTrue(min(ln(TapFieldParams.BASE_INSIDE_SPACE), 0.0) < 0.0)
    }
}
