// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The number row by touch, and the limits of Free at rest (docs/engine-decoder.md, "The number row by touch"). The key prior knows nothing reliable about
 * digits (they enter it only through the flat share of an unknown word, at the floor whenever the language source is confident), so the choice between
 * a digit and any other key gives the other key at most [TapFieldParams.DIGIT_LEAD] nats of its context lead. Before, at the start of an empty field, the
 * likeliest first letters took the number row down to its core: with the shipped Balanced (context weight 1.0, the touch term with a tail) the digits kept
 * 66 % to 83 % of their cells, and under a sure letter as little as 24 %; Free let them vanish. Synthetic geometry and priors; the bounds below were
 * measured over the same grid of weights, widths and priors (smallest digit share 0.833) and are set a little under that.
 */
class NumberRowTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val digits = "1234567890".map { it.code }
    private val letters = ('a'..'z').map { it.code }

    /** [code] at 1 - 1e-4, every other key at the floor, as after [touches] taps of the word */
    private fun sharp(code: Int, touches: Int = 1) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 0.0 }, 0.0, touches)
    /** a word-start prior of the shape the lexicon gives at an empty field: a few likely first letters, the digits at the flat floor (1e-4 each) */
    private fun fieldStart(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.002 }
        for ((c, v) in listOf('i' to 0.17, 't' to 0.16, 'w' to 0.10, 'h' to 0.08, 'a' to 0.07, 'c' to 0.06, 's' to 0.05, 'y' to 0.035)) p[KeyPrior.indexOf(c.code)] = v
        for (d in digits) p[KeyPrior.indexOf(d)] = 1e-4
        return KeyPrior(p, 0.05, 0)
    }
    private fun randomPrior(r: Random, touches: Int) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(r.nextDouble(), 12.0) }, 0.0, touches)

    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double) = TapField(geo, codes, { null }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)

    /** the share of the printed cell of [code] that [f] gives to [code] (grid of [step] px) */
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

    private fun modes(g: Double, tail: Boolean) = listOf(TapFieldParams.balanced(g).withTail(tail), TapFieldParams.free(g).withTail(tail), TapFieldParams.protected(g).withTail(tail))

    @Test fun everyDigitKeepsMostOfItsCellAtAnyWeightWithEitherTouchTerm() {
        val r = Random(7)
        val priors = listOf(fieldStart()) + "qwertyuiop".map { sharp(it.code) } + List(4) { randomPrior(r, it % 2) }
        var worst = 1.0; var where = ""
        for (g in listOf(0.5, 1.0, 1.5, 2.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) for (s in listOf(0.15, 0.22, 0.30, 0.35)) for (pr in priors) {
            val f = field(p, pr, s)
            for (d in digits) { val o = ownShare(f, d, 6.0); if (o < worst) { worst = o; where = "digit ${d.toChar()} weight $g tail $tail sigma $s" } }
        }
        println("NUMBERROW smallest digit share %.3f (%s)".format(worst, where))
        assertTrue(worst >= MIN_DIGIT_SHARE, "a digit keeps only %.3f of its cell (%s)".format(worst, where))
    }

    @Test fun withoutTheLeadTheNumberRowIsTheDecisionWithoutContext() {
        val r = Random(9)
        for (k in 0 until 40) {
            val pr = if (k == 0) fieldStart() else randomPrior(r, k % 3)
            val p = TapFieldParams.balanced(0.5 + 1.5 * r.nextDouble()).withTail(k % 2 == 0).withDigitLead(0.0)
            val f = field(p, pr, 0.2 + 0.1 * r.nextDouble()); val z = field(p, null, f.sigma)
            repeat(500) {
                val d = geo.byCode[digits[r.nextInt(10)]]!!
                val x = d.cx + (r.nextDouble() - 0.5) * d.w; val y = d.cy + (r.nextDouble() - 0.5) * d.h
                val a = f.decide(x, y, d.code); val b = z.decide(x, y, d.code)
                if (a in digits || b in digits) assertEquals(b, a, "at $x,$y")
            }
        }
    }

    @Test fun theOldRuleLetTheFieldStartTakeTheNumberRow() {
        // the state of 0.3.1-rc2 (no number row by touch), for the record: the bound above would fail
        val p = TapFieldParams.balanced(1.0, digitsByTouch = false).withTail(true)
        val f = field(p, fieldStart(), 0.30)
        val shares = digits.map { ownShare(f, it) }
        println("NUMBERROW old rule at the field start: digit shares ${shares.joinToString(" ") { "%.2f".format(it) }}")
        assertTrue(shares.min() < MIN_DIGIT_SHARE)
        val g = field(TapFieldParams.balanced(1.0).withTail(true), fieldStart(), 0.30)
        assertTrue(digits.all { ownShare(g, it) >= MIN_DIGIT_SHARE })
    }

    @Test fun lettersKeepTheirMiddleAtRestInFreeAtAnyWeight() {
        val r = Random(13)
        var worst = 1.0; var where = ""
        for (g in listOf(0.5, 1.0, 1.5, 2.0)) for (tail in listOf(false, true)) for (k in 0 until 6) {
            val pr = when (k) { 0 -> fieldStart(); 1 -> sharp('i'.code, 0); else -> randomPrior(r, 0) }
            val f = field(TapFieldParams.free(g).withTail(tail), pr, 0.22)
            for (c in letters) {
                val key = geo.byCode[c]!!
                assertEquals(c, f.decide(key.cx, key.cy, c), "the center of ${c.toChar()} at rest (weight $g tail $tail prior $k)")
                val o = ownShare(f, c, 6.0); if (o < worst) { worst = o; where = "${c.toChar()} weight $g tail $tail prior $k" }
            }
        }
        println("NUMBERROW Free at rest: smallest letter share %.3f (%s)".format(worst, where))
        assertTrue(worst >= MIN_LETTER_SHARE_AT_REST, "a letter keeps only %.3f of its cell at rest in Free (%s)".format(worst, where))
    }

    @Test fun freeKeepsItsReachInsideAWord() {
        // inside a word (a tap of the word made) Free is unchanged: a sure key may still cover a neighbor
        val f = field(TapFieldParams.free(2.0).withTail(true), sharp('e'.code, 2), 0.22)
        val w = geo.byCode['w'.code]!!
        assertEquals('e'.code, f.decide(w.cx, w.cy, 'w'.code))
    }

    @Test fun theDrawnBordersAreTheDecisionAtTheFieldStart() {
        // the fast borders (RegionBorders) against the pixel-exact decision, in the reproduced state and after the change
        for (p in listOf(TapFieldParams.balanced(1.0, digitsByTouch = false).withTail(true), TapFieldParams.balanced(1.0).withTail(true), TapFieldParams.free(1.2))) {
            val f = field(p, fieldStart(), 0.30)
            val top = geo.keys.minOf { it.cy - it.h / 2 }; val w = geo.widthPx.toInt(); val h = (geo.keys.maxOf { it.cy + it.h / 2 } - top).toInt()
            val dec = { x: Int, y: Int -> val k = geo.printedKey(x + 0.5, y + top + 0.5); if (f.isCandidate(k.code)) f.decide(x + 0.5, y + top + 0.5, k.code) else k.code }
            val sx = IntArray(geo.keys.size) { geo.keys[it].cx.toInt().coerceIn(0, w - 1) }; val sy = IntArray(geo.keys.size) { (geo.keys[it].cy - top).toInt().coerceIn(0, h - 1) }
            val b = RegionBorders.trace(w, h, sx, sy, { _, _ -> true }) { x, y -> dec(x, y) }
            val bad = RegionBorders.verify(b, 400, 5, { _, _ -> true }) { x, y -> dec(x, y) }
            assertEquals(0, bad, "segments across a border the drawing misses or misplaces")
        }
    }

    @Test fun aKeyWithFewTapsKeepsItsCenterNearThePrintedOne() {
        // the learned centers are shrunk toward their row-and-hand group (TouchModel.fit: 10 pseudo-taps per key, 30 per group): two taps a whole pitch
        // off (1.41 pitch) move a key's center by 2 / (2 + 10) of that plus 10/12 of the group's shrunk share 2 / (2 + 30): 0.31 pitch
        val p = geo.pitch
        val s = KeySums(); repeat(2) { s.addTap(1.0, 1.0) }   // P units: one pitch right and one down
        val tm = TouchModel.fit(geo, mapOf('x'.code to s))
        val c = tm.shiftedCentre('x'.code); val k = geo.byCode['x'.code]!!
        val moved = Math.hypot(c[0] - k.cx, c[1] - k.cy) / p
        println("NUMBERROW two taps one pitch off: the center moves %.3f pitch".format(moved))
        assertTrue(moved <= 0.32, "moved $moved pitch")   // 1.41 pitch x (2/12 + 10/12 x 2/32) = 0.31
    }

    companion object {
        /** measured smallest share 0.833 over the grid above (Protected at weight 0.5 included; Balanced and Free alone 0.87); the bound is set under it */
        const val MIN_DIGIT_SHARE = 0.80
        /** [lettersKeepTheirMiddleAtRestInFreeAtAnyWeight]: Balanced's smooth core and cap at rest; measured smallest 0.278 (m under a random prior) */
        const val MIN_LETTER_SHARE_AT_REST = 0.25
    }
}
