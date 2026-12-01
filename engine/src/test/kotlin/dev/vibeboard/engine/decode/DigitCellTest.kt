// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A letter never takes a touch inside a digit's printed cell (docs/engine-decoder.md, "A letter never takes a touch inside a digit's cell"; [TapFieldParams.letterOffDigits],
 * on with the setting "Number row decided by touch"). The language source is confident about the top letter row, so the context's nudge (up to [TapFieldParams.digitLead] nats)
 * let the letter below a digit take the lower part of the digit's cell. With the rule a touch inside the cell (the key's width and height, moved with the learned center) that
 * the decision gave to a letter goes to that digit; everything else is decided as before. Synthetic geometry and priors.
 */
class DigitCellTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val digits = "1234567890".map { it.code }
    private val space = 32

    /** a prior that is sure of one letter of the top row (the one below a digit) and knows the digits only at the floor */
    private fun sureOf(letter: Char, share: Double = 0.9): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }
        p[KeyPrior.indexOf(letter.code)] = share
        for (d in "1234567890") p[KeyPrior.indexOf(d.code)] = 1e-4
        return KeyPrior(p, 0.0, 3)
    }
    private fun randomPrior(r: Random) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(r.nextDouble(), 12.0) }, 0.0, 1 + r.nextInt(3))
    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double = 0.25, offsets: Map<Int, DoubleArray> = emptyMap()) =
        TapField(geo, codes, { offsets[it] }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)
    private fun modes(g: Double, tail: Boolean) = listOf(TapFieldParams.balanced(g).withTail(tail), TapFieldParams.free(g).withTail(tail), TapFieldParams.protected(g).withTail(tail))
    private fun isLetter(code: Int) = geo.byCode[code]?.isLetter == true
    private fun randomOffsets(r: Random): Map<Int, DoubleArray> = codes.associateWith { doubleArrayOf((r.nextDouble() - 0.5) * 0.4 * geo.pitch, (r.nextDouble() - 0.5) * 0.4 * geo.pitch) }

    @Test fun theRuleIsOnWithTheNumberRowSwitchAndOffWithoutIt() {
        assertTrue(TapFieldParams.LETTER_OFF_DIGITS)
        for (p in modes(1.0, false)) assertTrue(p.digitsByTouch && p.letterOffDigits)
        assertTrue(!TapFieldParams.balanced(1.0, digitsByTouch = false).letterOffDigits)
        assertTrue(!TapFieldParams.free(1.0, digitsByTouch = false).letterOffDigits)
        assertTrue(!TapFieldParams.protected(1.0, digitsByTouch = false).letterOffDigits)
        assertTrue(!TapFieldParams.balanced(1.0).withDigitsByTouch(false).letterOffDigits)
        assertTrue(TapFieldParams.balanced(1.0, digitsByTouch = false).withDigitsByTouch(true).letterOffDigits)
        assertTrue(!TapFieldParams.balanced(1.0).withLetterOffDigits(false).letterOffDigits)
        assertTrue(!TapFieldParams.freeWithoutCore().letterOffDigits)
        // the other rules are untouched by it
        assertTrue(TapFieldParams.balanced(1.0).withLetterOffDigits(false).barOffMarks && TapFieldParams.balanced(1.0).withLetterOffDigits(false).punctByTouch)
    }

    @Test fun noLetterTakesAPointOfADigitsCellWhateverTheContext() {
        val r = Random(41)
        val priors = listOf(sureOf('p'), sureOf('w'), sureOf('e', 0.99)) + List(6) { randomPrior(r) }
        var takenWithout = 0; var points = 0
        for (g in listOf(0.3, 0.55, 1.0, 1.5, 2.0, 3.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) for (s in listOf(0.15, 0.25, 0.35)) for (pr in priors) {
            val f = field(p, pr, s); val off = field(p.withLetterOffDigits(false), pr, s)
            for (d in digits) {
                val k = geo.byCode[d]!!
                for (i in 0..16) for (j in 0..16) {
                    val x = k.cx - k.w / 2 + k.w * i / 16; val y = k.cy - k.h / 2 + k.h * j / 16
                    val printed = geo.printedKey(x, y).code
                    points++
                    assertTrue(!isLetter(f.decide(x, y, printed)), "a letter took $x,$y of ${d.toChar()}, weight $g tail $tail sigma $s")
                    if (i in 1..15 && j in 1..15) assertEquals(f.decideBrute(x, y, printed), f.decide(x, y, printed), "brute force at $x,$y")   // not on a border: an exact tie between two digits (or a digit and a letter) is broken by the order of the candidates
                    if (isLetter(off.decide(x, y, printed))) takenWithout++
                }
            }
        }
        println("DIGITCELL letters take $takenWithout of $points points of the digits' cells without the rule, none with it")
        assertTrue(takenWithout > 0, "without the rule a letter should take some of those points (the test would prove nothing)")
    }

    @Test fun noLetterTakesAPointOfADigitsMovedCell() {
        val r = Random(43)
        var takenWithout = 0
        for (k in 0 until 10) {
            val pr = if (k < 3) sureOf("pwe"[k]) else randomPrior(r)
            val offs = randomOffsets(r)
            val g = 0.5 + 1.5 * r.nextDouble()
            for (p in modes(g, k % 2 == 0)) {
                val f = field(p, pr, 0.25, offs); val off = field(p.withLetterOffDigits(false), pr, 0.25, offs)
                for (d in digits) {
                    val ce = assertNotNull(f.centreOf(d)); val kk = geo.byCode[d]!!
                    val e = 1e-6
                    for (i in 0..16) for (j in 0..16) {
                        val x = ce[0] - kk.w / 2 + e + (kk.w - 2 * e) * i / 16; val y = ce[1] - kk.h / 2 + e + (kk.h - 2 * e) * j / 16
                        val printed = geo.printedKey(x, y).code
                        assertTrue(!isLetter(f.decide(x, y, printed)), "a letter took $x,$y of the moved cell of ${d.toChar()}")
                        if (isLetter(off.decide(x, y, printed))) takenWithout++
                    }
                }
            }
        }
        println("DIGITCELL moved cells: letters take $takenWithout points without the rule")
        assertTrue(takenWithout > 0)
    }

    @Test fun outsideTheCellsAndForEveryOtherKeyTheDecisionIsAsBefore() {
        val r = Random(47)
        var different = 0; var points = 0
        for (k in 0 until 12) {
            val pr = if (k < 3) sureOf("pwe"[k]) else randomPrior(r)
            val g = 0.5 + 1.5 * r.nextDouble()
            val offs = if (k % 3 == 0) randomOffsets(r) else emptyMap()
            for (p in modes(g, k % 2 == 0)) {
                val a = field(p, pr, 0.25, offs); val b = field(p.withLetterOffDigits(false), pr, 0.25, offs)
                val cells = digits.map { d -> val ce = a.centreOf(d)!!; val kk = geo.byCode[d]!!; doubleArrayOf(ce[0] - kk.w / 2, ce[0] + kk.w / 2, ce[1] - kk.h / 2, ce[1] + kk.h / 2) }
                for (i in 0 until 800) {
                    val x = r.nextDouble() * 1080.0; val y = r.nextDouble() * 720.0
                    val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                    val before = b.decide(x, y, pk); val after = a.decide(x, y, pk)
                    val inCell = cells.indexOfFirst { c -> x >= c[0] && x <= c[1] && y >= c[2] && y <= c[3] }
                    points++
                    if (inCell < 0) { if (before != after) different++ }
                    else if (isLetter(before)) assertEquals(digits[inCell], after, "the letter's share at $x,$y goes to the digit of the cell")
                    else assertEquals(before, after, "inside a cell what was not a letter stays: $x,$y")
                }
            }
        }
        println("DIGITCELL $points points: $different outside the digits' cells differ from the decision without the rule")
        assertEquals(0, different)
    }

    @Test fun theLettersKeepTheirOwnCellsAndTheBorderBelowTheNumberRow() {
        // a sure prior still wins the letters' own cells and the number row's bottom border is the cell's edge, not a pitch further down
        val pr = sureOf('w'); val w = geo.byCode['w'.code]!!; val two = geo.byCode['2'.code]!!
        val f = field(TapFieldParams.free(1.0), pr, 0.25)
        assertEquals('w'.code, f.decide(w.cx, w.cy, 'w'.code), "the letter's own center")
        val edge = two.cy + two.h / 2
        assertEquals('2'.code, f.decide(two.cx, edge - 1.0, geo.printedKey(two.cx, edge - 1.0).code), "just inside the digit's cell")
        assertEquals('w'.code, f.decide(two.cx, edge + 0.3 * w.h, geo.printedKey(two.cx, edge + 0.3 * w.h).code), "just below it the context still takes the letter")
    }

    @Test fun withTheSwitchOffTheDecisionIsTheOneBeforeInEveryMode() {
        val r = Random(53)
        var points = 0
        for (k in 0 until 10) {
            val pr = if (k < 3) sureOf("pwe"[k]) else randomPrior(r)
            val g = 0.4 + 2.0 * r.nextDouble()
            for (tail in listOf(false, true)) for (base in listOf(TapFieldParams.balanced(g, digitsByTouch = false), TapFieldParams.free(g, digitsByTouch = false), TapFieldParams.protected(g, digitsByTouch = false))) {
                val p = base.withTail(tail)
                val a = field(p, pr, 0.25); val aOn = field(p.withLetterOffDigits(true), pr, 0.25)   // the flag alone, the switch still off: no effect
                val b = field(p.withLetterOffDigits(false), pr, 0.25)
                for (i in 0 until 500) {
                    val x = r.nextDouble() * 1080.0; val y = r.nextDouble() * 720.0
                    val pk = geo.printedKey(x, y).code; if (pk !in codes.toList()) continue
                    points++
                    assertEquals(b.decide(x, y, pk), a.decide(x, y, pk), "switch off, $x,$y")
                    assertEquals(b.decide(x, y, pk), aOn.decide(x, y, pk), "switch off, flag on, $x,$y")
                }
            }
        }
        println("DIGITCELL switch off: $points points equal the decision without the rule")
    }

    @Test fun theDecisionsPictureFollowsTheRule() {
        // why[0] differs from the decision without the rule exactly where the rule acted, and why[1] is the digit
        val pr = sureOf('p'); val zero = geo.byCode['0'.code]!!
        val f = field(TapFieldParams.balanced(1.5), pr, 0.25); val off = field(TapFieldParams.balanced(1.5).withLetterOffDigits(false), pr, 0.25)
        var acted = 0
        for (j in 0..20) {
            val x = zero.cx; val y = zero.cy - zero.h / 2 + zero.h * j / 20.0
            val pk = geo.printedKey(x, y).code
            val wa = IntArray(2); val wb = IntArray(2)
            val a = f.decide(x, y, pk, wa); val b = off.decide(x, y, pk, wb)
            if (isLetter(b)) { acted++; assertEquals('0'.code, a); assertEquals('0'.code, wa[1]); assertTrue(wa[0] != wb[0]) } else { assertEquals(b, a); assertEquals(wb[0], wa[0]) }
        }
        assertTrue(acted > 0, "the sure letter below the zero should take part of its cell without the rule")
    }

    private val top = geo.keys.minOf { it.cy - it.h / 2 }; private val bottom = geo.keys.maxOf { it.cy + it.h / 2 }
    private fun printedAt(x: Double, y: Double): Key = geo.keyAt(x, y) ?: geo.keys.minByOrNull { k ->
        val dx = maxOf(0.0, Math.abs(x - k.cx) - k.w / 2); val dy = maxOf(0.0, Math.abs(y - k.cy) - k.h / 2); dx * dx + dy * dy
    }!!
    private fun map(tf: TapField, step: Double): Triple<IntArray, Int, Int> {
        val w = (geo.widthPx / step).toInt(); val h = ((bottom - top) / step).toInt()
        val cs = geo.keys.map { it.code }
        val g = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) { val x = (i + 0.5) * step; val y = top + (j + 0.5) * step; g[j * w + i] = cs.indexOf(tf.decide(x, y, printedAt(x, y).code)) + 1 }
        return Triple(g, w, h)
    }

    @Test fun withTheLearnedCentersAtTheirPrintedPlaceTheRuleAddsNoPieceOrThinRegion() {
        val r = Random(61)
        var maps = 0; var added = 0; var bad = 0
        val priors = listOf(sureOf('p'), sureOf('w'), sureOf('e', 0.99), sureOf('q', 0.97)) + List(8) { randomPrior(r) } + listOf(null)
        for (pr in priors) for (g in listOf(0.5, 1.0, 2.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) {
            val (a, w, h) = map(field(p, pr), 2.0); val (b, _, _) = map(field(p.withLetterOffDigits(false), pr), 2.0)
            val ra = RegionCheck.check(a, w, h, minWidth = 3, tipPx = 3, crumbsOk = true); val rb = RegionCheck.check(b, w, h, minWidth = 3, tipPx = 3, crumbsOk = true)
            maps++; if (ra.problems.isNotEmpty()) bad++
            if (ra.problems.isNotEmpty() && rb.problems.isEmpty()) { added++; println("DIGITCELL pieces: weight $g ${p.gamma} ${ra.problems.take(2)}") }
        }
        println("DIGITCELL regions at the printed centers: $maps maps, $bad with an extra piece or thin region ($added only with the rule)")
        assertEquals(0, added, "the rule adds no extra piece or thin region at the printed centers")
    }

    @Test fun withLearnedCentersTheRuleOnlyLeavesTheSlivers_ReportedNotBounded() {
        // per-key random shifts part neighboring digit cells; the letters keep the thin gap between them (the decision follows the cells exactly); counted, not bounded
        val r = Random(67)
        var maps = 0; var withProblems = 0; var withProblemsOff = 0
        for (k in 0 until 40) {
            val pr = if (k % 4 == 0) sureOf("pwe"[k % 3]) else randomPrior(r)
            val offs = randomOffsets(r)
            for (p in modes(1.0, false)) {
                val (a, w, h) = map(field(p, pr, 0.25, offs), 2.0); val (b, _, _) = map(field(p.withLetterOffDigits(false), pr, 0.25, offs), 2.0)
                maps++
                if (RegionCheck.check(a, w, h, minWidth = 3, tipPx = 12, crumbsOk = true).problems.isNotEmpty()) withProblems++
                if (RegionCheck.check(b, w, h, minWidth = 3, tipPx = 12, crumbsOk = true).problems.isNotEmpty()) withProblemsOff++
            }
        }
        println("DIGITCELL regions with random learned centers (0.2 pitch): $maps maps, $withProblems with an extra piece or thin region with the rule, $withProblemsOff without")
    }
}
