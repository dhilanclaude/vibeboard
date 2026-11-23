// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The core of the context-aware key targets ([PriorRule.inCore]): letters and digits exactly as before (the central half of the cell), the space bar
 * across its whole width below a top band of a quarter of its height, function and punctuation keys never touched. Synthetic geometry and priors.
 */
class KeyCoreTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.30, tailWeight = 0.04, tailScale = 3.0)
    private val cands = geo.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()
    private val rule = PriorRuleParams(0.5, 3.0, 0.5)          // the app's operating point (KeyPriors.RULE)
    private val noCore = PriorRuleParams(0.5, 3.0, 0.0)
    private val space = geo.byCode[32]!!

    /** the core as the rule had it before: the central [core] of the half width and half height, for every key */
    private fun oldCore(x: Double, y: Double, k: Key, core: Double = 0.5) = abs(x - k.cx) <= core * k.w / 2 && abs(y - k.cy) <= core * k.h / 2
    /** the decision as it was before (same weighing, the old core) */
    private fun oldDecide(x: Double, y: Double, static: Int, printed: Key, prior: KeyPrior): Int =
        if (cands.indexOf(printed.code) < 0 || cands.indexOf(static) < 0 || oldCore(x, y, printed)) static
        else PriorRule.decide(x, y, static, printed, prior, model, cands, noCore)

    private fun peaked(code: Int, p: Double): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size); lexNext[KeyPrior.indexOf(code)] = 1.0
        return KeyPrior.mix(lexNext, 1.0, 1 - p, KeyPriorParams(), 1)
    }

    private fun randomPrior(rnd: Random): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size)
        repeat(1 + rnd.nextInt(4)) { lexNext[rnd.nextInt(KeyPrior.CODES.size)] += rnd.nextDouble() }
        if (rnd.nextInt(4) == 0) lexNext[KeyPrior.indexOf(32)] += rnd.nextDouble()
        return KeyPrior.mix(lexNext, lexNext.sum(), 0.01 + 0.4 * rnd.nextDouble(), KeyPriorParams(), 1)
    }

    @Test fun theSpaceBarIsTheOnlyWideCandidate() {
        for (k in geo.keys) if (cands.indexOf(k.code) >= 0) assertEquals(k.code == 32, k.w > PriorRule.WIDE_KEY * geo.pitch, "key ${k.code}")
    }

    @Test fun lettersAndDigitsDecideExactlyAsBefore() {
        val rnd = Random(61)
        val small = geo.keys.filter { it.isLetter || it.isDigit }
        var n = 0; var flips = 0
        repeat(200_000) {
            val k = small[rnd.nextInt(small.size)]
            val x = k.cx + (rnd.nextDouble() - 0.5) * k.w; val y = k.cy + (rnd.nextDouble() - 0.5) * k.h
            val printed = geo.printedKey(x, y)
            if (printed.code != k.code) return@repeat
            // the static decision: the printed key, or (personal regions) a random neighbouring candidate
            val static = if (rnd.nextInt(3) == 0) cands[rnd.nextInt(cands.size)] else printed.code
            val prior = randomPrior(rnd)
            assertEquals(oldCore(x, y, printed), PriorRule.inCore(x, y, printed, geo.pitch, 0.5), "core at ($x,$y) in ${printed.code}")
            val now = PriorRule.decide(x, y, static, printed, prior, model, cands, rule)
            assertEquals(oldDecide(x, y, static, printed, prior), now, "decision at ($x,$y) in ${printed.code}")
            n++; if (now != static) flips++
        }
        assertTrue(n > 150_000, "taps $n")
        assertTrue(flips > 1000, "the prior changed $flips taps: the comparison is not trivial")
    }

    @Test fun theSpaceBarIsProtectedAcrossItsWholeWidthBelowAQuarterOfItsHeight() {
        val top = space.cy - space.h / 2
        val x0 = space.cx - space.w / 2; val x1 = space.cx + space.w / 2
        var oldFlips = 0; var bandFlips = 0; var checked = 0
        // a space is very unlikely (a second space, a space at a word start): the prior is all on a letter of the row above
        for (letter in "zxcvbnm") {
            val prior = peaked(letter.code, 0.9999)
            var x = x0 + 1.0
            while (x < x1 - 1.0) {
                var y = top + 0.25 * space.h
                while (y < top + space.h) {
                    assertEquals(32, PriorRule.decide(x, y, 32, space, prior, model, cands, rule), "($x,$y) prior on $letter")
                    if (oldDecide(x, y, 32, space, prior) != 32) oldFlips++
                    checked++; y += 4.0
                }
                // the top band, where the bar borders the letters: the prior still acts there, as at a border between two letters
                if (PriorRule.decide(x, top + 0.1 * space.h, 32, space, prior, model, cands, rule) != 32) bandFlips++
                x += 4.0
            }
        }
        assertTrue(checked > 5000, "checked $checked")
        assertTrue(oldFlips > 0, "the old core let the letters take $oldFlips of these taps (the flaw)")
        assertTrue(bandFlips > 0, "in the top band the prior still acts ($bandFlips)")
        // X: exactly a quarter of the bar's height below its top edge
        assertTrue(PriorRule.inCore(space.cx - 2.4 * geo.pitch, top + 0.25 * space.h, space, geo.pitch, 0.5))
        assertTrue(!PriorRule.inCore(space.cx - 2.4 * geo.pitch, top + 0.25 * space.h - 0.01, space, geo.pitch, 0.5))
    }

    @Test fun aSecondSpaceAtEitherEndStaysASpace() {
        // the double-space period and a space after a space: the prior for a space is at its floor, the letters above the ends are likely
        val prior = KeyPrior.mix(DoubleArray(KeyPrior.CODES.size).also { it[KeyPrior.indexOf('x'.code)] = 1.0; it[KeyPrior.indexOf('n'.code)] = 1.0 }, 2.0, 0.001, KeyPriorParams(), 1)
        for (dx in doubleArrayOf(0.05, 0.15, 0.3, 0.6, 1.0)) for (side in intArrayOf(-1, 1)) {
            val x = space.cx + side * (space.w / 2 - dx * geo.pitch); val y = space.cy
            assertEquals(32, PriorRule.decide(x, y, 32, space, prior, model, cands, rule), "end tap dx=$dx side=$side")
        }
    }

    @Test fun functionAndPunctuationKeysAreNeverMoved() {
        val rnd = Random(5)
        val others = geo.keys.filter { cands.indexOf(it.code) < 0 }
        assertTrue(others.size >= 6)
        for (k in others) repeat(2000) {
            val x = k.cx + (rnd.nextDouble() - 0.5) * k.w; val y = k.cy + (rnd.nextDouble() - 0.5) * k.h
            val prior = if (rnd.nextBoolean()) randomPrior(rnd) else peaked(cands[rnd.nextInt(cands.size)], 0.9999)
            assertEquals(k.code, PriorRule.decide(x, y, k.code, k, prior, model, cands, PriorRuleParams(10.0, 50.0, 0.0)), "key ${k.code}")
            assertEquals(k.code, PriorRule.decide(x, y, k.code, k, prior, model, cands, rule), "key ${k.code}")
        }
    }
}
