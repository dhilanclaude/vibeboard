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
        // if the decision with context gives a mark, the decision without context gives it too (the lead belongs to the other keys); with the switch "Comma and period can grow
        // when likely" off (markAllowance 0: the rule of 0.3.2-dev31; with it on, a likely mark may lead, MarkAllowanceTest)
        val r = Random(11)
        val zero = TapFieldParams.balanced(0.0)
        for (k in 0 until 30) {
            val pr = if (k == 0) afterWord() else randomPrior(r)
            val g = 0.5 + 1.5 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val f = field(p.withMarkAllowance(0.0), pr); val z = field(p.withGamma(0.0), null)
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


    // ---- the space bar and the marks (the owner's rule of 2026-12-01; TapFieldParams.barOffMarks)

    @Test fun theBarRuleIsOnByDefaultAndFollowsTheMarksRule() {
        assertTrue(TapFieldParams.BAR_OFF_MARKS)
        for (p in modes(1.0, false)) assertTrue(p.barOffMarks)
        assertTrue(!TapFieldParams.balanced(1.0).withPunctByTouch(false).barOffMarks)
        assertTrue(!TapFieldParams.balanced(1.0).withBarOffMarks(false).barOffMarks)
        assertTrue(!TapFieldParams.freeWithoutCore().barOffMarks)
    }

    @Test fun theBarNeverTakesAPointOfTheCommaOrPeriodCellWhateverTheContext() {
        val r = Random(23)
        val priors = listOf(afterWord()) + List(6) { randomPrior(r) }
        var barOffTaken = 0; var points = 0
        for (g in listOf(0.3, 0.55, 1.0, 1.5, 2.0, 3.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) for (s in listOf(0.15, 0.25, 0.35)) for (pr in priors) {
            val f = field(p, pr, s); val off = field(p.withBarOffMarks(false), pr, s)
            for (m in marks) {
                val k = geo.byCode[m]!!
                for (i in 0..16) for (j in 0..16) {
                    val x = k.cx - k.w / 2 + k.w * i / 16; val y = k.cy - k.h / 2 + k.h * j / 16
                    for (printed in listOf(m, space)) {
                        points++
                        assertTrue(f.decide(x, y, printed) != space, "the bar took $x,$y of ${m.toChar()} (printed ${printed.toChar()}), weight $g tail $tail sigma $s")
                        assertEquals(f.decideBrute(x, y, printed), f.decide(x, y, printed), "brute force at $x,$y")
                        if (off.decide(x, y, printed) == space) barOffTaken++
                    }
                }
            }
        }
        println("PUNCTTOUCH the bar takes $barOffTaken of $points points of the marks' cells without the bar rule, none with it")
        assertTrue(barOffTaken > 0, "without the rule the bar should take some of those points (the test would prove nothing)")
    }

    @Test fun theBarKeepsItsOwnCellItsLetterBordersAndTheMarksBorderOutsideTheirCellsAsBefore() {
        val r = Random(29)
        val bar = geo.byCode[space]!!
        var different = 0; var barPoints = 0
        for (k in 0 until 12) {
            val pr = if (k == 0) afterWord() else randomPrior(r)
            val g = 0.5 + 1.5 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val a = field(p, pr); val b = field(p.withBarOffMarks(false), pr)
                for (i in 0 until 600) {
                    val x = r.nextDouble() * 1080.0; val y = 440.0 + r.nextDouble() * 280.0
                    val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                    val inMark = marks.any { m -> val mk = geo.byCode[m]!!; x >= mk.cx - mk.w / 2 && x <= mk.cx + mk.w / 2 && y >= mk.cy - mk.h / 2 && y <= mk.cy + mk.h / 2 }
                    if (inMark) continue
                    barPoints++
                    if (a.decide(x, y, pk) != b.decide(x, y, pk)) different++
                }
            }
        }
        println("PUNCTTOUCH $barPoints points outside the marks' cells: $different differ from the decision without the bar rule")
        assertEquals(0, different, "outside the printed cells of comma and period the decision is the one of the marks rule alone (bar cell x ${bar.cx - bar.w / 2}..${bar.cx + bar.w / 2})")
    }

    @Test fun insideTheCellsWhatWasNotTheBarIsUnchangedAndTheBarsShareGoesToTheMarkOfTheCell() {
        val r = Random(31)
        var toMark = 0; var same = 0
        for (k in 0 until 12) {
            val pr = if (k == 0) afterWord() else randomPrior(r)
            val g = 0.4 + 2.0 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val sigma = 0.15 + 0.2 * r.nextDouble(); val a = field(p, pr, sigma); val b = field(p.withBarOffMarks(false), pr, sigma)
                for (m in marks) {
                    val mk = geo.byCode[m]!!
                    for (i in 0 until 300) {
                        val x = mk.cx - mk.w / 2 + mk.w * r.nextDouble(); val y = mk.cy - mk.h / 2 + mk.h * r.nextDouble()
                        val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                        val before = b.decide(x, y, pk); val after = a.decide(x, y, pk)
                        if (before == space) { assertEquals(m, after, "the bar's share at $x,$y goes to the mark of the cell"); toMark++ } else { assertEquals(before, after, "at $x,$y (printed ${pk.toChar()}), weight $g"); same++ }
                    }
                }
            }
        }
        println("PUNCTTOUCH inside the marks' cells: $toMark points the bar had go to the mark, $same others unchanged")
        assertTrue(toMark > 0 && same > 0)
    }

    @Test fun theLettersAboveAndTheFunctionKeysStillTakePartOfAMarkByTheBoundedLead() {
        // the rule is about the bar only: a prior that is sure of the letter above the comma still takes the cell's upper edge, as the marks rule says
        val z = 'z'.code
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }; p[KeyPrior.indexOf(z)] = 0.9
        val pr = KeyPrior(p, 0.0, 3)
        val k = geo.byCode[comma]!!
        var taken = 0
        for (g in listOf(1.0, 2.0)) for (f0 in listOf(TapFieldParams.free(g), TapFieldParams.balanced(g))) {
            val f = field(f0, pr, 0.3)
            for (j in 0..20) { val y = k.cy - k.h / 2 + k.h * j / 40.0; if (f.decide(k.cx, y, comma) == z) taken++ }
        }
        println("PUNCTTOUCH points of the comma cell's upper half taken by the letter above: $taken")
        assertTrue(taken > 0, "the letter above should still take part of the comma's cell with a sure prior")
    }

    companion object { /** measured 0.681 over the grid (weights 0.5 to 2, widths 0.15 to 0.35, both touch terms, three modes, random priors); the guard test AtRestGuardTest bounds the shipped shapes at 0.80 */
    const val MIN_MARK_SHARE = 0.65 }
}
