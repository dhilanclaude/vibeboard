// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Comma and period by touch (docs/engine-decoder.md, "Comma and period by touch"; [TapFieldParams.punctByTouch]). The language source knows no punctuation: after any word that
 * could end it puts about 84 % on the space bar and 4-6 % on the marks, so at a high context weight the bar's lead (3 nats and more) cut the comma and the period to a sliver on the
 * bar's side and taps on them were decided as the bar (Balanced: 63 per 1,000 comma / period taps at weight 0.55, 92 at 1.0, in the public-typist simulation). With the rule the borders of the
 * two keys with every neighbor are those of the decision without context, moved by at most [TapFieldParams.digitLead] nats. Synthetic geometry and priors.
 */
class PunctByTouchTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val comma = ','.code; private val period = '.'.code; private val space = 32
    private val marks = listOf(comma, period)

    /** the prior after a word that could end ("thank you"): space 84 %, period 6 %, comma 4 %, the letters that could continue the rest, the digits at the floor */
    private fun afterWord(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }
        p[KeyPrior.indexOf(space)] = 0.84; p[KeyPrior.indexOf(period)] = 0.057; p[KeyPrior.indexOf(comma)] = 0.038
        for ((c, v) in listOf('s' to 0.02, 'r' to 0.01, 'n' to 0.01)) p[KeyPrior.indexOf(c.code)] = v
        for (d in "1234567890") p[KeyPrior.indexOf(d.code)] = 1e-4
        return KeyPrior(p, 0.0, 3)
    }
    private fun randomPrior(r: Random) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(r.nextDouble(), 12.0) }, 0.0, 1 + r.nextInt(3))
    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double = 0.25) = TapField(geo, codes, { null }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)
    private fun modes(g: Double, tail: Boolean) = listOf(TapFieldParams.balanced(g).withTail(tail), TapFieldParams.free(g).withTail(tail), TapFieldParams.protected(g).withTail(tail))

    private fun ownShare(f: TapField, code: Int, step: Double = 3.0): Double {
        val k = geo.byCode[code]!!
        var n = 0; var own = 0
        var x = k.cx - k.w / 2 + step / 2
        while (x < k.cx + k.w / 2) {
            var y = k.cy - k.h / 2 + step / 2
            while (y < k.cy + k.h / 2) { n++; if (f.decide(x, y, code) == code) own++; y += step }
            x += step
        }
        return own.toDouble() / n
    }

    @Test fun theRuleIsOnByDefaultInEveryMode() {
        assertTrue(TapFieldParams.PUNCT_BY_TOUCH)
        for (p in modes(1.0, false)) assertTrue(p.punctByTouch)
        assertTrue(!TapFieldParams.freeWithoutCore().punctByTouch)
        assertTrue(!TapFieldParams.balanced(1.0).withPunctByTouch(false).punctByTouch)
    }

    @Test fun aTapSlightlyRightOfTheCommaAfterAWordIsTheCommaAtAnyWeightButTheBarWithoutTheRule() {
        // "thank you" then a tap 0.3 key widths right of the comma's center (inside the key, toward the bar)
        val k = geo.byCode[comma]!!; val x = k.cx + 0.3 * k.w; val y = k.cy
        var offWrong = 0
        for (g in listOf(0.55, 0.75, 1.0, 1.25)) for (tail in listOf(false, true)) for (p in modes(g, tail)) {
            assertEquals(comma, field(p, afterWord()).decide(x, y, comma), "rule on, ${p.capNats} cap, weight $g, tail $tail")
            if (field(p.withPunctByTouch(false), afterWord()).decide(x, y, comma) == space) offWrong++
        }
        println("PUNCTTOUCH without the rule the 0.3-key tap right of the comma is the bar in $offWrong of 24 cases")
        assertTrue(offWrong >= 2, "without the rule the bar should take that tap in several mode / weight cases (took it in $offWrong)")
    }

    @Test fun commaAndPeriodKeepMostOfTheirCellsAfterAWordAtAnyWeight() {
        val r = Random(5)
        val priors = listOf(afterWord()) + List(4) { randomPrior(r) }
        var worstOn = 1.0; var worstOff = 1.0; var where = ""
        for (g in listOf(0.5, 1.0, 1.5, 2.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) for (s in listOf(0.15, 0.22, 0.30, 0.35)) for (pr in priors) {
            val on = field(p, pr, s); val off = field(p.withPunctByTouch(false), pr, s)
            for (m in marks) {
                val a = ownShare(on, m, 6.0); if (a < worstOn) { worstOn = a; where = "${m.toChar()} weight $g tail $tail sigma $s" }
                worstOff = Math.min(worstOff, ownShare(off, m, 6.0))
            }
        }
        println("PUNCTTOUCH smallest comma / period share with the rule %.3f (%s), without %.3f".format(worstOn, where, worstOff))
        assertTrue(worstOn >= MIN_MARK_SHARE, "a mark keeps only %.3f of its cell (%s)".format(worstOn, where))
        assertTrue(worstOff < worstOn, "the rule must not lose to the old decision")
    }

    @Test fun theContextCannotTurnATouchIntoACommaOrAPeriod() {
        // if the decision with context gives a mark, the decision without context gives it too (the lead belongs to the other keys)
        val r = Random(11)
        val zero = TapFieldParams.balanced(0.0)
        for (k in 0 until 30) {
            val pr = if (k == 0) afterWord() else randomPrior(r)
            val g = 0.5 + 1.5 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val f = field(p, pr); val z = field(p.withGamma(0.0), null)
                for (i in 0 until 400) {
                    val x = r.nextDouble() * 1080.0; val y = 440.0 + r.nextDouble() * 280.0
                    val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                    val d = f.decide(x, y, pk)
                    if (d in marks) assertEquals(d, z.decide(x, y, pk), "context made a mark at $x,$y (printed ${pk.toChar()}), weight $g")
                }
            }
        }
        assertTrue(zero.punctByTouch)
    }

    @Test fun withoutTheLeadTheMarksAreDecidedByTouchAlone() {
        val r = Random(13)
        for (k in 0 until 20) {
            val pr = if (k == 0) afterWord() else randomPrior(r)
            val g = 0.5 + 1.5 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val f = field(p.withDigitLead(0.0), pr); val z = field(p.withGamma(0.0), null)
                for (i in 0 until 400) {
                    val x = r.nextDouble() * 1080.0; val y = 440.0 + r.nextDouble() * 280.0
                    val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                    assertEquals(z.decide(x, y, pk) in marks, f.decide(x, y, pk) in marks, "at $x,$y (printed ${pk.toChar()}), weight $g: mark or not differs from the decision without context")
                }
            }
        }
    }

    @Test fun decideIsTheDefinitionBruteForce() {
        val r = Random(17)
        for (k in 0 until 20) {
            val pr = if (k == 0) afterWord() else randomPrior(r)
            val g = 0.4 + 1.8 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val f = field(p, pr, 0.15 + 0.2 * r.nextDouble())
                for (i in 0 until 500) {
                    val x = r.nextDouble() * 1080.0; val y = r.nextDouble() * 740.0
                    val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                    assertEquals(f.decideBrute(x, y, pk), f.decide(x, y, pk), "at $x,$y printed ${pk.toChar()} weight $g")
                }
            }
        }
    }

    @Test fun theBoundedNudgeStillMovesTheBorderWithTheBarByTheLeadAtMost() {
        // after a word the bar leads the comma by far more than 2 nats; with the rule the border moves by what 2 nats are worth, not more: compare the comma's share with the lead 0 and 2 and 6
        val p = TapFieldParams.balanced(2.0)
        val s0 = ownShare(field(p.withDigitLead(0.0), afterWord()), comma, 2.0)
        val s2 = ownShare(field(p.withDigitLead(2.0), afterWord()), comma, 2.0)
        val s6 = ownShare(field(p.withDigitLead(6.0), afterWord()), comma, 2.0)
        println("PUNCTTOUCH comma share after a word, Balanced weight 2: lead 0 %.3f, 2 %.3f, 6 %.3f".format(s0, s2, s6))
        assertTrue(s0 >= s2 && s2 >= s6, "a larger lead never gives the comma more")
        assertTrue(s2 >= 0.80, "at the shipped lead the comma keeps %.3f".format(s2))
    }

    @Test fun commaAndPeriodTakeNoAreaFromTheFunctionKeysThroughTheContext() {
        // a touch printed on the 123 key or on Enter beside the marks: with the rule the context gives none of it to the comma / period (decideFunction); without the rule it may
        val pr = afterWord()
        val p = TapFieldParams.balanced(1.5)
        var offTaken = 0
        for (cell in geo.keys.filter { it.code < 0 }) {
            for (i in 0 until 200) {
                val x = cell.cx + (i % 20 - 10) / 10.0 * cell.w / 2; val y = cell.cy + (i / 20 - 5) / 5.0 * cell.h / 2
                val on = field(p, pr).decideFunction(x, y, cell, 0.02, 0.0)
                assertTrue(on == TapField.KEEP || on !in marks, "function key ${cell.code} at $x,$y went to ${on.toChar()} with the rule")
                val off = field(p.withPunctByTouch(false), pr).decideFunction(x, y, cell, 0.02, 0.0)
                if (off in marks) offTaken++
            }
        }
        println("PUNCTTOUCH points of function keys given to a mark without the rule: $offTaken")
    }

    companion object { /** measured 0.681 over the grid (weights 0.5 to 2, widths 0.15 to 0.35, both touch terms, three modes, random priors); the guard test AtRestGuardTest bounds the shipped shapes at 0.80 */
    const val MIN_MARK_SHARE = 0.65 }
}
