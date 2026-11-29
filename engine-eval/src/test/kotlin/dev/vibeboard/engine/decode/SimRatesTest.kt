// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import org.junit.Test
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimRatesTest {
    private val geometry = KeyboardGeometry.standard()
    private val lex = Lexicon(arrayOf("hello", "world"), longArrayOf(10, 10))
    private val clean = TouchModel.simple(geometry, 0.01, outlier = 0.0)

    @Test fun farSubstitutionRateComesFromItsCounter() {
        val c = mapOf("words.exact" to 80.0, "words.sub1" to 10.0, "words.sub_far" to 10.0)
        val r = SimRates.fromCounters { c[it] ?: 0.0 }
        assertEquals(0.1, r.farSubWord, 1e-9)
        assertEquals(0.0, SimRates.fromCounters { mapOf("words.exact" to 100.0)[it] ?: 0.0 }.farSubWord, 1e-12)
    }

    @Test fun withoutFarSubstitutionsTheTapsAreUnchanged() {
        // the default rates draw no extra random numbers: the same seed gives the same taps as before the rate existed
        val a = Simulator(geometry, clean, SimRates(0.0, 0.2, 0.2, 0.6, 0.0, 8.0, 0.0), lex).type(listOf("hello", "world"), BooleanArray(2), Random(3))
        val b = Simulator(geometry, clean, SimRates(0.0, 0.2, 0.2, 0.6, 0.0, 8.0, 0.0, 0.0), lex).type(listOf("hello", "world"), BooleanArray(2), Random(3))
        assertEquals(a.flatMap { it.xs.toList() }, b.flatMap { it.xs.toList() })
    }

    @Test fun aFarSubstitutionReplacesOneLetterByOneThatIsNotAdjacent() {
        val sim = Simulator(geometry, clean, SimRates(0.0, 0.2, 0.2, 0.6, 0.0, 8.0, 0.0, 1.0), lex)
        repeat(20) { seed ->
            val tok = sim.type(listOf("hello"), BooleanArray(1), Random(seed.toLong())).single()
            val typed = Literal.printed(geometry, tok.xs, tok.ys)
            assertEquals(5, typed.length)
            val diff = typed.indices.filter { typed[it] != "hello"[it] }
            assertEquals(1, diff.size, "typed $typed")
            val i = diff[0]
            val a = geometry.byCode["hello"[i].code]!!; val b = geometry.byCode[typed[i].code]!!
            assertTrue(Math.abs(a.cx - b.cx) >= 1.6 * geometry.pitch || Math.abs(a.cy - b.cy) >= 1.2 * a.h, "typed $typed")
        }
    }
}
