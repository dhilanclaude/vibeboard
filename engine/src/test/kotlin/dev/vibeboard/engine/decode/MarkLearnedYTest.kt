// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Learned vertical positions for comma and period (docs/engine-decoder.md, "Learned vertical positions for comma and period"): the center offset a candidate comma or period
 * is given ([TapField] `centreOffset`) moves the center line of its touch term, so a touch a little above its printed cell, where the thumb lands, is the mark's and not the letter's
 * above; the touches near the middle of any key, and every touch when the offset is zero, are decided as before. Synthetic geometry, no context.
 */
class MarkLearnedYTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val comma = ','.code; private val period = '.'.code
    private val p = geo.pitch

    private fun field(oy: Double): TapField {
        val params = TapFieldParams.balanced(1.0)
        return TapField(geo, codes, { c -> if (c == comma || c == period) doubleArrayOf(0.0, oy) else null }, 0.25, null, params, sigmaYP = 0.28, slip = 0.01)
    }
    private fun decide(f: TapField, x: Double, y: Double) = f.decide(x, y, geo.printedKey(x, y).code)

    @Test fun aTouchJustAboveTheMarkIsTheMarksWhenTheMarkLearnedAHigherLandingPoint() {
        val c = geo.byCode[comma]!!; val z = 'z'.code
        // x of the comma, 0.1 pitch above its printed top edge: in the cell of the letter above (z)
        val x = c.cx; val y = c.cy - c.h / 2 - 0.1 * p
        assertEquals(z, geo.printedKey(x, y).code)
        assertEquals(z, decide(field(0.0), x, y))                  // printed center: the letter
        assertEquals(comma, decide(field(-0.3 * p), x, y))         // landing point 0.3 pitch up: the comma
        // the same for the period (with the letter above it, m or k, by the key table)
        val pk = geo.byCode[period]!!
        val above = geo.printedKey(pk.cx, pk.cy - pk.h / 2 - 0.1 * p).code
        assertEquals(above, decide(field(0.0), pk.cx, pk.cy - pk.h / 2 - 0.1 * p))
        assertEquals(period, decide(field(-0.3 * p), pk.cx, pk.cy - pk.h / 2 - 0.1 * p))
    }

    @Test fun theMiddleOfEveryKeyAndAZeroOffsetAreDecidedAsBefore() {
        val moved = field(-0.3 * p); val plain = field(0.0)
        // the middle of every key of the three bottom rows and the letters above the marks keeps its key
        for (k in geo.keys) if (k.code in codes) {
            assertEquals(k.code, decide(moved, k.cx, k.cy), "center of ${k.code}")
            assertEquals(k.code, decide(plain, k.cx, k.cy), "center of ${k.code} (zero offset)")
        }
        // a zero offset is the field without any offsets, everywhere on a grid
        val none = TapField(geo, codes, { null }, 0.25, null, TapFieldParams.balanced(1.0), sigmaYP = 0.28, slip = 0.01)
        var x = 3.0
        while (x < geo.widthPx) { var y = 3.0; while (y < 700.0) { val s = geo.printedKey(x, y).code; assertEquals(none.decide(x, y, s), plain.decide(x, y, s), "$x,$y"); y += 7.0 }; x += 7.0 }
    }

    @Test fun theMarkTakesNothingFromTheSpaceBarsMiddleOrFromTheLettersTwoRowsUp() {
        val moved = field(-0.3 * p)
        val bar = geo.byCode[32]!!
        // the middle of the bar, and a touch in the middle of the row above the marks' column, are not the marks'
        assertEquals(32, decide(moved, bar.cx, bar.cy))
        assertEquals('s'.code, decide(moved, geo.byCode['s'.code]!!.cx, geo.byCode['s'.code]!!.cy))
        assertNotEquals(comma, decide(moved, geo.byCode[comma]!!.cx, geo.byCode['d'.code]!!.cy))
    }
}
