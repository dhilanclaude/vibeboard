// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimulatorTest {
    private val geo = KeyboardGeometry.standard()
    private val lex = Lexicon.of("the" to 10L, "cat" to 5L, "sat" to 4L, "on" to 3L, "mat" to 2L)
    private fun sim(sd: Double, rates: SimRates = SimRates(0.0, 0.1, 0.1, 0.8, 0.0, 8.0, 0.0), spaceDy: Double = 0.0): Simulator {
        val m = TouchModel.simple(geo, sd, offsets = { k -> if (k.code == 32) doubleArrayOf(0.0, spaceDy) else doubleArrayOf(0.0, 0.0) })
        return Simulator(geo, m, rates, lex)
    }

    @Test fun noiselessTypistTypesTheLiteralWords() {
        val s = sim(0.01)
        val toks = s.type(listOf("the", "cat", "sat"), BooleanArray(3), Random(1))
        assertEquals(3, toks.size)
        assertEquals(listOf("the", "cat", "sat"), toks.map { it.text })
        for (t in toks) assertEquals(t.text, Literal.printed(geo, t.xs, t.ys))
    }

    @Test fun deterministicForASeed() {
        val s = sim(0.3)
        val a = s.type(listOf("the", "cat", "sat", "on", "the", "mat"), BooleanArray(6), Random(42))
        val b = s.type(listOf("the", "cat", "sat", "on", "the", "mat"), BooleanArray(6), Random(42))
        assertEquals(a.map { it.xs.toList() }, b.map { it.xs.toList() })
    }

    @Test fun spaceTapsHighOnTheBarSometimesLandOnLettersAndMergeTwoWords() {
        // the space tap lands about 0.55 key above the bar centre with sd 0.1: the top edge is 0.66 above, so some fall on the letter row
        val s = sim(0.01, spaceDy = -0.64)
        val m = TouchModel.simple(geo, 0.01, offsets = { k -> if (k.code == 32) doubleArrayOf(0.0, -0.64) else doubleArrayOf(0.0, 0.0) })
        var merged = 0; var total = 0
        val rnd = Random(3)
        repeat(300) {
            val toks = Simulator(geo, TouchModel.simple(geo, 0.1, offsets = { k -> if (k.code == 32) doubleArrayOf(0.0, -0.64) else doubleArrayOf(0.0, 0.0) }),
                SimRates(0.0, 0.1, 0.1, 0.8, 0.0, 8.0, 0.0), lex).type(listOf("the", "cat"), BooleanArray(2), rnd)
            total++; if (toks.size == 1) { merged++; assertEquals(1, toks[0].hiddenSpaces); assertEquals("the cat", toks[0].text) }
        }
        assertTrue(merged in 30..270, "merged $merged of $total")
    }

    @Test fun mistakeRatesFollowTheConfiguration() {
        val rates = SimRates(extraWord = 0.2, extraRepeat = 0.0, extraAdjacent = 0.0, extraOther = 1.0, missedWord = 0.1, doubleFactor = 8.0, swapWord = 0.1)
        val s = sim(0.01, rates)
        val rnd = Random(7)
        var longer = 0; var shorter = 0; var swapped = 0; var n = 0
        repeat(3000) {
            val t = s.type(listOf("matt"), BooleanArray(1), rnd)[0]
            val lit = Literal.printed(geo, t.xs, t.ys)
            n++
            if (lit.length > 4) longer++ else if (lit.length < 4) shorter++ else if (lit != "matt") swapped++
        }
        assertTrue(longer in 450..750, "extra $longer"); assertTrue(shorter in 200..400, "missed $shorter"); assertTrue(swapped in 150..450, "swapped $swapped")
    }

    @Test fun scoringCategories() {
        val tok = SimToken(listOf("cat"), DoubleArray(3), DoubleArray(3), 0, 0)
        val m = Metrics()
        Eval.score(m, tok, "cst", "cat", listOf("cat", "cst"), 1000, true)     // fixed
        Eval.score(m, tok, "cat", "cut", listOf("cut", "cat"), 1000, true)     // wrongly changed
        Eval.score(m, tok, "cat", "cat", listOf("cat"), 1000, true)            // untouched
        assertEquals(3.0, m["tokens"]); assertEquals(1.0, m["fixed"]); assertEquals(1.0, m["wrong_changed"]); assertEquals(2.0, m["typed_correct"])
        assertEquals(1.0, m["typed_wrong"]); assertEquals(1.0, m["wrong"]); assertEquals(3.0, m["top3"])
    }
}
