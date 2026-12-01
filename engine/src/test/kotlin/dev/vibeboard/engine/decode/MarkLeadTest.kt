// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Comma and period odds from the language model (docs/engine-decoder.md, "Comma and period odds from the language model"; [TapFieldParams.markLead], [KeyPrior.withModelMarks]).
 * A prior that carries the model's word-end odds lets a mark that the model is sure of LEAD the keys beside it by ln(p / (1 - p)) nats of its own probability p, at most
 * [TapFieldParams.markLead]; below one half, without model odds and with the allowance 0 nothing changes. Synthetic geometry and priors.
 */
class MarkLeadTest {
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
    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double = 0.25) = TapField(geo, codes, { null }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)
    private fun modes(g: Double) = listOf(TapFieldParams.balanced(g), TapFieldParams.free(g), TapFieldParams.protected(g))
    private fun printedAt(x: Double, y: Double) = geo.printedKey(x, y).code
    /** the points of the bottom two rows and a margin of half a key around them, every 3 px */
    private fun grid(): List<DoubleArray> {
        val top = geo.keys.filter { it.code == comma }.minOf { it.cy - it.h * 1.6 }; val bot = geo.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < geo.widthPx) { out.add(doubleArrayOf(x, y)); x += 3.0 }; y += 3.0 }
        return out
    }

    @Test fun theOddsPutInPlaceAreFlooredAndFlagged() {
        val q = bundled().withModelMarks(0.0, 0.5, 0.2)
        assertTrue(q.modelMarks); assertFalse(bundled().modelMarks)
        assertEquals(PunctuationPrior.BASE, q.prob(comma)); assertEquals(0.5, q.prob(period)); assertEquals(0.2, q.prob(space))
        assertEquals(bundled().prob('s'.code), q.prob('s'.code))
        assertTrue(bundled().withProbs(intArrayOf(comma), doubleArrayOf(0.3)).modelMarks == false && q.withProbs(intArrayOf(comma), doubleArrayOf(0.3)).modelMarks)
        assertFalse(q.sameAs(bundled().withProbs(intArrayOf(comma, period, space), doubleArrayOf(PunctuationPrior.BASE, 0.5, 0.2))))
    }

    @Test fun withoutModelOddsTheAllowanceChangesNothing() {
        val pts = grid()
        for (m in modes(1.0)) {
            val a = field(m, bundled()); val b = field(m.withMarkLead(4.0), bundled())
            for (p in pts) { val s = printedAt(p[0], p[1]); assertEquals(a.decide(p[0], p[1], s), b.decide(p[0], p[1], s), "no model odds: ${p[0]},${p[1]}") }
        }
    }

    @Test fun aMarkTheModelIsNotSureOfGetsNoAllowance() {
        val pts = grid()
        val prior = bundled().withModelMarks(0.5, 0.05, 0.4)   // the comma at exactly one half: ln(1) = 0
        val prior2 = bundled().withModelMarks(0.3, 0.1, 0.6)
        for (pr in listOf(prior, prior2)) for (m in modes(1.0)) {
            val a = field(m, pr); val b = field(m.withMarkLead(4.0), pr)
            for (p in pts) { val s = printedAt(p[0], p[1]); assertEquals(a.decide(p[0], p[1], s), b.decide(p[0], p[1], s), "p <= 1/2: ${p[0]},${p[1]}") }
        }
    }

    @Test fun aSureModelWidensTheMarkAndNeverShrinksItAndMoreLeadMeansMore() {
        val pts = grid()
        val sure = bundled().withModelMarks(0.95, 0.01, 0.03)
        var flipped = 0
        for (m in modes(1.0)) {
            val f0 = field(m, sure); val f2 = field(m.withMarkLead(2.0), sure); val f4 = field(m.withMarkLead(4.0), sure)
            for (p in pts) {
                val s = printedAt(p[0], p[1])
                val d0 = f0.decide(p[0], p[1], s); val d2 = f2.decide(p[0], p[1], s); val d4 = f4.decide(p[0], p[1], s)
                if (d0 == comma) { assertEquals(comma, d2); assertEquals(comma, d4) }
                if (d2 == comma) assertEquals(comma, d4, "monotone in the lead at ${p[0]},${p[1]}")
                if (d4 == comma && d0 != comma) { flipped++; assertTrue(d0 != period, "a tap that was the period does not become the comma") }
                // only the comma gains from a sure comma; the period's decision is a mark's as before unless the comma took it
                if (d4 != d0) assertEquals(comma, d4, "the only gainer is the sure mark: ${p[0]},${p[1]}")
            }
        }
        assertTrue(flipped > 100, "a sure comma gains taps, flipped $flipped")
    }

    @Test fun everyKeysCenterKeepsItsKeyWhateverTheModelIsSureOf() {
        for (pr in listOf(bundled().withModelMarks(0.99, 0.0, 0.0), bundled().withModelMarks(0.0, 0.99, 0.0), bundled().withModelMarks(0.6, 0.39, 0.0))) for (m in modes(1.0)) for (l in listOf(2.0, 4.0)) {
            val f = field(m.withMarkLead(l), pr)
            for (k in geo.keys) { if (!(k.isLetter || k.isDigit || k.code == comma || k.code == period)) continue
                assertEquals(k.code, f.decide(k.cx, k.cy, k.code), "center of ${k.code.toChar()}, lead $l") }
        }
    }

    @Test fun theBarNeverTakesAPointOfAMarkAndTheDecisionIsTheBruteForceOne() {
        val r = Random(5)
        val pr = bundled().withModelMarks(0.9, 0.08, 0.02)
        for (m in modes(1.0)) {
            val f = field(m.withMarkLead(3.0), pr)
            repeat(6000) {
                val x = r.nextDouble() * geo.widthPx; val y = geo.keys.minOf { it.cy } + r.nextDouble() * (geo.keys.maxOf { it.cy + it.h / 2 } - geo.keys.minOf { it.cy })
                val s = printedAt(x, y)
                assertEquals(f.decideBrute(x, y, s), f.decide(x, y, s), "decide = brute at $x,$y")
            }
        }
    }
}
