// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.Ctx
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.Tier
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShadowTouchTest {
    private val g = TestKb.geometry

    @Test fun theEnginesGeometryHasTheKeyRectanglesOfTheKeyTable() {
        val kg = ShadowTouch.keyboardGeometry(g)
        assertTrue(ShadowTouch.usable(kg))
        assertEquals('q'.code, kg.printedKey(TestKb.cx('q'.code).toDouble(), TestKb.cy('q'.code).toDouble()).code)
        assertEquals(32, kg.printedKey(TestKb.cx(32).toDouble(), TestKb.cy(32).toDouble()).code)
        assertEquals(108.0, kg.pitch); assertEquals(1080.0, kg.widthPx)
    }

    @Test fun withTooFewTapsTheDefaultPrintedCentreModelIsUsed() {
        val stats = StatsStore(Random(1))
        val m = ShadowTouch.build(stats, g, ShadowTouch.keyboardGeometry(g), 0L)
        assertTrue(!m.personal)
        assertEquals(0.0, m.letterTaps)
    }

    @Test fun withEnoughTapsTheModelIsFittedFromTheStatisticsCells() {
        val stats = StatsStore(Random(2))
        val rnd = Random(3)
        val id = stats.profileId(g)
        // every letter tap lands 0.3 key widths above its centre, sd 0.2, 600 of them on the top row letters
        repeat(600) {
            val c = "qwertyuiop"[rnd.nextInt(10)].code
            stats.cells.getOrPut(dev.vibeboard.collect.CellKey(id, 202647, Tier.PLAIN, c, Ctx.FIRST, -1)) { dev.vibeboard.collect.TouchCell() }
                .addBase(rnd.nextGaussian() * 0.2, -0.3 + rnd.nextGaussian() * 0.2)
        }
        val kg = ShadowTouch.keyboardGeometry(g)
        val m = ShadowTouch.build(stats, g, kg, 0L)
        assertTrue(m.personal); assertEquals(600.0, m.letterTaps)
        val p = m.model.param('e'.code)
        assertTrue(abs(p.oy + 0.3) < 0.06, "dy ${p.oy}")
        assertTrue(abs(Math.sqrt(p.cov.d) - 0.2) < 0.05, "sd ${Math.sqrt(p.cov.d)}")
        // a touch 0.3 above the key is likelier under the personal model than under the printed one
        val x = TestKb.cx('e'.code).toDouble(); val y = TestKb.cy('e'.code) - 0.3 * TestKb.P
        assertTrue(m.model.logDensity('e'.code, x, y) > ShadowTouch.default(kg, 0L).model.logDensity('e'.code, x, y))
    }
}
