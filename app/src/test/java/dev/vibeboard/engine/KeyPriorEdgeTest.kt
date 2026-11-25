// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The decision function takes the space bar's edge without the base rate when a context prior is in play, and the edge with it when none is. */
class KeyPriorEdgeTest {
    private val kg = KeyboardGeometry.standard()
    private val tm = TouchModel.simple(kg, 0.22, tailWeight = 0.04, tailScale = 3.0)

    private fun table(full: Float, context: Float) = OffsetTable("sig", ('a'..'z').map { KeyOffset(it.code, 0f, 0f, 100, full * kg.pitch.toFloat(), context * kg.pitch.toFloat()) }, emptyList())
    private val flat = KeyPrior(DoubleArray(KeyPrior.CODES.size) { 1.0 }, 1.0, 0)
    private fun terms(f: dev.vibeboard.engine.decode.TapField) = f.spaceColumns().map { it[1] }

    @Test fun aPriorTakesTheEdgeWithoutTheBaseRate() {
        val t = table(0.25f, 0.10f)
        for (m in listOf(TapMode.FREE, TapMode.PROTECTED)) {
            val noPrior = terms(KeyPriors.buildField(kg, tm, t, null, m))
            val withPrior = terms(KeyPriors.buildField(kg, tm, t, flat, m))
            assertTrue(noPrior.isNotEmpty() && noPrior.sum() > 0.0, "the bar's edge moves in some column")
            assertTrue(withPrior.sum() < noPrior.sum(), "$m: with a prior the edge term is smaller: ${withPrior.sum()} < ${noPrior.sum()}")
            // exactly the edge of a table whose edge is the context one
            assertEquals(terms(KeyPriors.buildField(kg, tm, table(0.10f, 0.10f), null, m)), withPrior)
            assertEquals(terms(KeyPriors.buildField(kg, tm, table(0.25f, 0.25f), flat, m)), noPrior)
        }
    }

    @Test fun aTableWithOneEdgeDecidesAsBefore() {
        // a KeyOffset built with one edge carries it for both uses (tables built before, tests, posture copies)
        val o = KeyOffset('b'.code, 0f, 0f, 10, 12f)
        assertEquals(12f, o.spaceEdgeContext)
    }
}
