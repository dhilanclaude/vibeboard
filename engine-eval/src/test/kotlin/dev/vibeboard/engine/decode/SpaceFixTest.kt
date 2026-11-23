// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpaceFixTest {
    private val geo = KeyboardGeometry.standard()
    private val lex = Lexicon.of("the" to 10L, "cat" to 5L, "sat" to 4L)
    private fun sim(): Simulator = Simulator(geo, TouchModel.simple(geo, 0.02), SimRates(0.0, 0.1, 0.1, 0.8, 0.0, 8.0, 0.0), lex)

    @Test fun slippedSpaceGluesTwoWordsWithABottomRowLetter() {
        val s = sim().also { it.slipSpace = 1.0 }
        val rnd = Random(5)
        repeat(50) {
            val toks = s.type(listOf("the", "cat"), BooleanArray(2), rnd)
            assertEquals(1, toks.size)
            assertEquals(1, toks[0].hiddenSpaces)
            val lit = Literal.printed(geo, toks[0].xs, toks[0].ys)
            assertEquals(7, lit.length)
            assertTrue(lit[3] in "cvbnm", lit)
        }
    }

    @Test fun noSlipByDefaultAndNoRandomNumbersUsedThen() {
        val a = sim().type(listOf("the", "cat", "sat"), BooleanArray(3), Random(9))
        val s = sim().also { it.slipSpace = 0.0 }
        val b = s.type(listOf("the", "cat", "sat"), BooleanArray(3), Random(9))
        assertEquals(a.map { it.xs.toList() }, b.map { it.xs.toList() })
        assertEquals(3, a.size)
    }

    @Test fun splitCountersSeparateFalseSplitsFromRecoveries() {
        val one = SimToken(listOf("cat"), DoubleArray(3), DoubleArray(3), 0, 1)
        val two = SimToken(listOf("the", "cat"), DoubleArray(7), DoubleArray(7), 1, 0)
        val m = Metrics()
        Eval.score(m, one, "cat", "ca t", listOf("ca t"), 0, false)
        Eval.score(m, two, "thecat", "the cat", listOf("the cat"), 0, false)
        Eval.score(m, two, "thecat", "thecat", listOf("thecat"), 0, false)
        assertEquals(1.0, m["false_split"]); assertEquals(1.0, m["false_split_ool"]); assertEquals(1.0, m["tokens_nohid"])
        assertEquals(2.0, m["split_out"]); assertEquals(1.0, m["split_right"]); assertEquals(1.0, m["hidden_recovered"]); assertEquals(2.0, m["words_right"])
    }
}
