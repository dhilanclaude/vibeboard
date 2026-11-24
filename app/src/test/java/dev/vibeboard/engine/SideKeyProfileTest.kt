// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.GeometrySignature
import dev.vibeboard.collect.KeyCell
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TestKb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Changing the width of the 123 key or the comma key (the settings) moves the keys to the right of it up to the space bar: a new geometry signature,
 * hence a new stored profile; the key-by-key pooling keeps what was learned for every key that did not move or change size.
 */
class SideKeyProfileTest {
    private val f = 'f'.code

    /** the test keyboard of the engine tests with the bottom row of the Vibeboard layout: 123, comma ([symbols], [comma]: shares of the 1080 px row), space, period 0.15, Enter 0.125 */
    private fun geometry(symbols: Float, comma: Float): KeyGeometry {
        val base = testGeometry("x")
        val w = base.profile.widthPx.toFloat()
        val cells = HashMap<Int, FloatArray>()
        for (code in base.keyCodes()) cells[code] = floatArrayOf(base.centreX(code), base.centreY(code), TestKb.P, TestKb.ROW_H)
        val y = cells[Keys.SPACE]!![1]
        val h = cells[Keys.SPACE]!![3]
        val sW = symbols * w; val cW = comma * w; val periodW = 0.15f * w; val enterW = 0.125f * w
        val spaceW = w - sW - cW - periodW - enterW
        cells[Keys.SYMBOLS] = floatArrayOf(sW / 2, y, sW, h)
        cells[','.code] = floatArrayOf(sW + cW / 2, y, cW, h)
        cells[Keys.SPACE] = floatArrayOf(sW + cW + spaceW / 2, y, spaceW, h)
        cells['.'.code] = floatArrayOf(sW + cW + spaceW + periodW / 2, y, periodW, h)
        cells[Keys.ENTER] = floatArrayOf(w - enterW / 2, y, enterW, h)
        val sg = GeometrySignature.of(cells.map { (c, v) -> KeyCell(c, v[0], v[1], v[2], v[3]) })
        return KeyGeometry(Profile.of(false, base.profile.widthPx, base.profile.heightPx, base.profile.pitch, base.profile.rowHeight, "qwerty", signature = sg), cells)
    }

    @Test fun everyWidthIsItsOwnProfileButTheSameWidthIsTheSameProfile() {
        val bySymbols = listOf(0.10f, 0.125f, 0.15f).map { geometry(it, 0.15f).profile.signature }
        val byComma = listOf(0.10f, 0.125f, 0.15f).map { geometry(0.125f, it).profile.signature }
        assertEquals(3, bySymbols.toSet().size); assertEquals(3, byComma.toSet().size)
        assertEquals(bySymbols[1], geometry(0.125f, 0.15f).profile.signature)
        assertEquals(byComma[0], geometry(0.125f, 0.10f).profile.signature)
    }

    @Test fun whatWasLearnedForKeysThatDidNotMoveIsKeptWhenTheCommaWidthChanges() {
        val wide = geometry(0.125f, 0.15f); val narrow = geometry(0.125f, 0.10f)
        val stats = StatsStore()
        feed(stats, wide, f, 4f, -3f, 60); feed(stats, wide, 'a'.code, 2f, 1f, 40); feed(stats, wide, '5'.code, 3f, 0f, 20)
        feed(stats, wide, Keys.SYMBOLS, 1f, 1f, 9); feed(stats, wide, ','.code, 1f, 1f, 15); feed(stats, wide, Keys.SPACE, 0f, 8f, 80)
        feed(stats, wide, '.'.code, 5f, 0f, 30); feed(stats, wide, Keys.ENTER, 6f, 0f, 25)
        val t = OffsetBuilder.build(stats, narrow)
        assertNotEquals(wide.profile.signature, narrow.profile.signature)
        // letters and digits are where they were: all their taps count, with the same offsets
        val before = OffsetBuilder.build(stats, wide)
        for (c in listOf(f, 'a'.code, '5'.code)) { assertEquals(before[c]!!.n, t[c]!!.n, "key $c"); assertEquals(before[c]!!.x, t[c]!!.x, 1e-4f); assertEquals(before[c]!!.y, t[c]!!.y, 1e-4f) }
        assertTrue(t[f]!!.n == 60 && t[f]!!.x > 1f)
        // 123, the period key and Enter did not move or change size: they carry over; the comma key changed size: counted again from zero
        assertEquals(9, t[Keys.SYMBOLS]!!.n); assertEquals(25, t[Keys.ENTER]!!.n)
        assertEquals(0, t[','.code]!!.n); assertEquals(30, t['.'.code]!!.n)
        // the space bar only changed its left end: its taps (for the boundary to the letters above) stay
        assertEquals(80, t[Keys.SPACE]!!.n)
        // back to the first width every old number is there again
        assertEquals(15, OffsetBuilder.build(stats, geometry(0.125f, 0.15f))[','.code]!!.n)
    }

    @Test fun whatWasLearnedForKeysThatDidNotMoveIsKeptWhenThe123WidthChanges() {
        val a = geometry(0.125f, 0.15f); val b = geometry(0.15f, 0.15f)
        val stats = StatsStore()
        feed(stats, a, f, 4f, -3f, 60); feed(stats, a, Keys.SYMBOLS, 1f, 1f, 9); feed(stats, a, ','.code, 1f, 1f, 15); feed(stats, a, Keys.SPACE, 0f, 8f, 80)
        val t = OffsetBuilder.build(stats, b)
        assertEquals(60, t[f]!!.n)
        assertEquals(0, t[Keys.SYMBOLS]!!.n)       // resized
        assertEquals(0, t[','.code]!!.n)           // moved
        assertEquals(80, t[Keys.SPACE]!!.n)
        // data collected under the new width pools with the old one for the letters
        feed(stats, b, f, 4f, -3f, 40)
        assertEquals(100, OffsetBuilder.build(stats, b)[f]!!.n)
    }

    @Test fun neitherKeyIsAlignableSoNoOffsetCanShrinkIt() {
        val g = geometry(0.15f, 0.10f)
        val stats = StatsStore()
        feed(stats, g, Keys.SYMBOLS, 40f, 0f, 500); feed(stats, g, ','.code, -40f, 0f, 500)
        val t = OffsetBuilder.build(stats, g)
        assertEquals(0f, t[Keys.SYMBOLS]!!.x); assertEquals(0f, t[','.code]!!.x)
        assertTrue(!Keys.isAlignable(Keys.SYMBOLS) && !Keys.isAlignable(','.code))
    }
}
