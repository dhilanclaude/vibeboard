// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Learned vertical positions for comma and period (docs/engine-decoder.md, "Learned vertical positions for comma and period"; [OffsetBuilder.MARK_Y]): the table the engine builds from
 * the taps the keyboard has seen gives the two marks the vertical part of their landing point and nothing else, the decision function built from the table centers their touch term there,
 * and erasing what was learned (the statistics store is cleared) gives the printed center again.
 */
class MarkYTest {
    private fun near(a: Float, b: Double, tol: Double = 0.01) = assertTrue(abs(a - b) < tol, "$a vs $b")

    @Test fun commaAndPeriodLearnOnlyTheVerticalPartShrunkLikeALettersKeyLevel() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, Keys.COMMA, 20f, -30f, 40); feed(stats, g, Keys.PERIOD, -15f, -24f, 8)
        val t = OffsetBuilder.build(stats, g)
        near(t[Keys.COMMA]!!.y, -30.0 * 40 / 48); assertEquals(0f, t[Keys.COMMA]!!.x); assertEquals(40, t[Keys.COMMA]!!.n)   // weight 40 / (40 + 8): no group, no horizontal part
        near(t[Keys.PERIOD]!!.y, -24.0 * 8 / 16); assertEquals(0f, t[Keys.PERIOD]!!.x); assertEquals(8, t[Keys.PERIOD]!!.n)
        // the keys of the same row are not moved by them, and the other function keys stay where they are
        assertEquals(0f, t['m'.code]!!.y); assertEquals(0f, t[Keys.SPACE]!!.y); assertEquals(0f, t[Keys.SHIFT]!!.y); assertEquals(0f, t[Keys.BACKSPACE]!!.y)
    }

    @Test fun aLongOffsetIsClampedToHalfTheSmallerSideAndNoDataOrTheSwitchOffMeansPrinted() {
        val g = testGeometry()
        val big = StatsStore(); feed(big, g, Keys.COMMA, 0f, -200f, 500)
        val cell = g.keyTable().first { it.code == Keys.COMMA }
        val side = minOf(cell.width, cell.height)
        near(OffsetBuilder.build(big, g)[Keys.COMMA]!!.y, -0.5 * side, 0.01)
        val some = StatsStore(); feed(some, g, Keys.COMMA, 0f, -20f, 50)
        val off = OffsetBuilder.build(some, g, OffsetBuilder.Params(markY = false))[Keys.COMMA]!!
        assertEquals(0f, off.y); assertEquals(0f, off.x); assertEquals(50, off.n)
        val none = OffsetBuilder.build(StatsStore(), g)
        assertEquals(0f, none[Keys.COMMA]!!.y); assertEquals(0, none[Keys.COMMA]!!.n)
    }

    @Test fun erasingWhatWasLearnedGivesThePrintedCenterAgain() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, Keys.COMMA, 0f, -25f, 60)
        assertTrue(OffsetBuilder.build(stats, g)[Keys.COMMA]!!.y < -20f)
        stats.clear()
        val t = OffsetBuilder.build(stats, g)
        assertEquals(0f, t[Keys.COMMA]!!.y); assertEquals(0, t[Keys.COMMA]!!.n)
    }

    @Test fun theDecisionFunctionBuiltFromTheTableUsesTheMarksOffsetAndOnlyThat() {
        val kg = KeyboardGeometry.standard()
        val tm = TouchModel.simple(kg, 0.22, tailWeight = 0.04, tailScale = 3.0)
        val p = kg.pitch.toFloat()
        fun table(markY: Float) = OffsetTable("sig", kg.keys.filter { it.code > 0 }.map { KeyOffset(it.code, 0f, if (it.code == Keys.COMMA || it.code == Keys.PERIOD) markY else 0f, 100) }, emptyList())
        val c = kg.byCode[Keys.COMMA]!!
        val x = c.cx; val y = c.cy - c.h / 2 - 0.1 * kg.pitch                   // just above the comma's printed cell: the cell of the letter above
        for (m in listOf(TapMode.BALANCED, TapMode.FREE)) {
            val printed = kg.printedKey(x, y).code
            val before = KeyPriors.buildField(kg, tm, table(0f), null, m).decide(x, y, printed)
            val after = KeyPriors.buildField(kg, tm, table(-0.3f * p), null, m).decide(x, y, printed)
            assertEquals('z'.code, before, "$m: printed center")
            assertEquals(Keys.COMMA, after, "$m: the learned landing point 0.3 pitch up")
            // a letter's center and the table without rows for the marks are as before
            val zc = kg.byCode['z'.code]!!
            assertEquals('z'.code, KeyPriors.buildField(kg, tm, table(-0.3f * p), null, m).decide(zc.cx, zc.cy, 'z'.code))
            val noMarkRows = OffsetTable("sig", kg.keys.filter { it.code > 0 && it.code != Keys.COMMA && it.code != Keys.PERIOD }.map { KeyOffset(it.code, 0f, 0f, 100) }, emptyList())
            assertEquals(before, KeyPriors.buildField(kg, tm, noMarkRows, null, m).decide(x, y, printed))
        }
    }
}
