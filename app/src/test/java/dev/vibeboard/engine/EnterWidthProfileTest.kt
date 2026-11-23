// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.GeometrySignature
import dev.vibeboard.collect.KeyCell
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TestKb
import dev.vibeboard.engine.decode.Key as DKey
import dev.vibeboard.engine.decode.PriorRule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Changing the Enter key's width (the setting) moves the space bar's right end, the period key and Enter, and nothing else: a new geometry signature,
 * hence a new stored profile, but the key-by-key pooling keeps what was learned for every key that did not move.
 */
class EnterWidthProfileTest {
    private val f = 'f'.code

    /** the test keyboard of the engine tests with the bottom row of the Vibeboard layout at an Enter width ([enter], share of the 1080 px row) */
    private fun geometry(enter: Float, sig: String? = null): KeyGeometry {
        val base = testGeometry("x")
        val w = base.profile.widthPx.toFloat()
        val cells = HashMap<Int, FloatArray>()
        for (code in base.keyCodes()) cells[code] = floatArrayOf(base.centreX(code), base.centreY(code), TestKb.P, TestKb.ROW_H)
        val y = cells[Keys.SPACE]!![1]
        val h = cells[Keys.SPACE]!![3]
        val left = 0.25f * w                                       // 123 (0.15) and comma (0.1)
        val periodW = 0.15f * w; val enterW = enter * w
        val spaceW = w - left - periodW - enterW
        cells[Keys.SPACE] = floatArrayOf(left + spaceW / 2, y, spaceW, h)
        cells['.'.code] = floatArrayOf(left + spaceW + periodW / 2, y, periodW, h)
        cells[Keys.ENTER] = floatArrayOf(w - enterW / 2, y, enterW, h)
        val sg = sig ?: GeometrySignature.of(cells.map { (c, v) -> KeyCell(c, v[0], v[1], v[2], v[3]) })
        return KeyGeometry(Profile.of(false, base.profile.widthPx, base.profile.heightPx, base.profile.pitch, base.profile.rowHeight, "qwerty", signature = sg), cells)
    }

    @Test fun everySettingIsItsOwnProfileButTheSameSettingIsTheSameProfile() {
        val sigs = listOf(0.10f, 0.125f, 0.15f).map { geometry(it).profile.signature }
        assertEquals(3, sigs.toSet().size)
        assertEquals(sigs[1], geometry(0.125f).profile.signature)
    }

    @Test fun whatWasLearnedForKeysThatDidNotMoveIsKeptWhenTheWidthChanges() {
        val narrow = geometry(0.10f); val half = geometry(0.125f); val wide = geometry(0.15f)
        val stats = StatsStore()
        feed(stats, narrow, f, 4f, -3f, 60); feed(stats, narrow, 'a'.code, 2f, 1f, 40); feed(stats, narrow, '5'.code, 3f, 0f, 20)
        feed(stats, narrow, ','.code, 1f, 1f, 15); feed(stats, narrow, Keys.SYMBOLS, 0f, 0f, 9)
        feed(stats, narrow, '.'.code, 5f, 0f, 30); feed(stats, narrow, Keys.ENTER, 6f, 0f, 25); feed(stats, narrow, Keys.SPACE, 0f, 8f, 80)
        val onNarrow = OffsetBuilder.build(stats, narrow)
        val t = OffsetBuilder.build(stats, half)
        // letters and digits: the same taps, the same offsets as before the change
        for (c in listOf(f, 'a'.code, '5'.code)) {
            assertEquals(onNarrow[c]!!.n, t[c]!!.n, "key $c")
            assertEquals(onNarrow[c]!!.x, t[c]!!.x, 1e-4f); assertEquals(onNarrow[c]!!.y, t[c]!!.y, 1e-4f)
        }
        assertTrue(t[f]!!.n == 60 && t[f]!!.x > 1f)
        // comma and 123 did not move: their counts stay; the period key and Enter moved or changed size: counted again from zero
        assertEquals(15, t[','.code]!!.n); assertEquals(9, t[Keys.SYMBOLS]!!.n)
        assertEquals(0, t['.'.code]!!.n); assertEquals(0, t[Keys.ENTER]!!.n)
        // the space bar only got shorter at its right end: its taps (for the boundary to the letters above) stay
        assertEquals(80, t[Keys.SPACE]!!.n)
        // and back to the first width the old numbers are all there again
        val back = OffsetBuilder.build(stats, geometry(0.10f))
        assertEquals(25, back[Keys.ENTER]!!.n); assertEquals(30, back['.'.code]!!.n)
        // the stored profile of the data counts as used for the new one
        assertEquals(listOf(0), t.profilesUsed)
        assertNotEquals(narrow.profile.signature, half.profile.signature)
        // data collected under the new width pools with the old one for the letters
        feed(stats, half, f, 4f, -3f, 40); feed(stats, half, Keys.ENTER, 6f, 0f, 10)
        val both = OffsetBuilder.build(stats, half)
        assertEquals(100, both[f]!!.n); assertEquals(10, both[Keys.ENTER]!!.n)
        assertEquals(listOf(0, 1), both.profilesUsed)
        // the third width again pools the letters of both
        assertEquals(100, OffsetBuilder.build(stats, wide)[f]!!.n)
    }

    @Test fun theEnterKeyNeverGetsAnOffsetNoMatterWhatWasTappedOnIt() {
        val g = geometry(0.125f)
        val stats = StatsStore()
        feed(stats, g, Keys.ENTER, 40f, 0f, 500); feed(stats, g, '.'.code, -40f, 0f, 500)   // heavy taps that land at the border
        val t = OffsetBuilder.build(stats, g)
        assertEquals(0f, t[Keys.ENTER]!!.x); assertEquals(0f, t[Keys.ENTER]!!.y)
        assertEquals(0f, t['.'.code]!!.x); assertEquals(0f, t['.'.code]!!.y)
        assertTrue(!Keys.isAlignable(Keys.ENTER) && !Keys.isAlignable('.'.code) && !Keys.isAlignable(Keys.SPACE))
    }

    @Test fun theKeyTargetRuleNeverChoosesEnterOrPeriodAndTheSpaceCoreStaysWide() {
        for (e in listOf(0.10f, 0.125f, 0.15f)) {
            val g = geometry(e)
            val bar = g.keyTable().first { it.code == Keys.SPACE }
            val pitch = g.profile.pitch.toDouble()
            val printed = DKey(Keys.SPACE, bar.cx.toDouble(), bar.cy.toDouble(), bar.width.toDouble(), bar.height.toDouble())
            // the space bar is wide at every setting: its core spans its width below the top band; everywhere across the bar below the band is core
            assertTrue(printed.w > PriorRule.WIDE_KEY * pitch)
            val xs = listOf(bar.cx - bar.width / 2 + 1, bar.cx, bar.cx + bar.width / 2 - 1)
            for (x in xs) assertTrue(PriorRule.inCore(x.toDouble(), bar.cy.toDouble(), printed, pitch, 0.5), "x=$x enter=$e")
        }
    }
}
