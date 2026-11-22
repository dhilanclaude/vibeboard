// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TouchModelTest {
    private val geo = KeyboardGeometry.standard()

    @Test fun geometryOfTheUsersLayout() {
        assertEquals(1080.0, geo.widthPx); assertEquals(108.0, geo.pitch)
        assertEquals('q'.code, geo.printedKey(54.0, 229.0).code)
        assertEquals('a'.code, geo.printedKey(108.0, 372.0).code)
        assertEquals('z'.code, geo.printedKey(216.0, 514.0).code)
        assertEquals(32, geo.printedKey(540.0, 657.0).code)
        assertEquals('5'.code, geo.printedKey(486.0, 87.0).code)
        assertEquals(geo.row(geo.byCode['t'.code]!!) , geo.row(geo.byCode['y'.code]!!))
        assertEquals(0, geo.hand(geo.byCode['f'.code]!!)); assertEquals(1, geo.hand(geo.byCode['j'.code]!!))
    }

    @Test fun fitRecoversOffsetsAndSpread() {
        val rnd = Random(3)
        val sums = HashMap<Int, KeySums>()
        // left thumb lands 0.3 above centre with sd 0.2, right thumb 0.1 above with sd 0.3, whatever the key
        for (k in geo.keys) if (k.isLetter) {
            val left = geo.hand(k) == 0
            val s = KeySums()
            repeat(300) { s.addTap(rnd.nextGaussian() * (if (left) 0.2 else 0.3) + 0.05, rnd.nextGaussian() * (if (left) 0.2 else 0.3) + (if (left) -0.3 else -0.1)) }
            sums[k.code] = s
        }
        val m = TouchModel.fit(geo, sums)
        val pe = m.param('e'.code); val pi = m.param('i'.code)
        assertTrue(abs(pe.oy + 0.3) < 0.04, "e dy ${pe.oy}"); assertTrue(abs(pi.oy + 0.1) < 0.05, "i dy ${pi.oy}")
        assertTrue(abs(sqrt(pe.cov.d) - 0.2) < 0.03); assertTrue(abs(sqrt(pi.cov.d) - 0.3) < 0.04)
        // a key with no data falls back to its row-and-hand group
        val sparse = HashMap(sums); sparse.remove('e'.code)
        val m2 = TouchModel.fit(geo, sparse)
        assertTrue(abs(m2.param('e'.code).oy + 0.3) < 0.05)
    }

    private fun sqrt(x: Double) = Math.sqrt(x)

    @Test fun sampledTouchesFollowTheModel() {
        val m = TouchModel.simple(geo, 0.2, offsets = { doubleArrayOf(0.1, -0.3) }, tailWeight = 0.1)
        val rnd = Random(9)
        var sx = 0.0; var sy = 0.0; val n = 20000
        val k = geo.byCode['g'.code]!!
        repeat(n) { val p = m.sample('g'.code, rnd); sx += p[0] - k.cx; sy += p[1] - k.cy }
        assertTrue(abs(sx / n / geo.pitch - 0.1) < 0.02); assertTrue(abs(sy / n / geo.pitch + 0.3) < 0.02)
    }

    @Test fun densityIntegratesToAboutOne() {
        val m = TouchModel.simple(geo, 0.22, tailWeight = 0.1, outlier = 0.01)
        val k = geo.byCode['h'.code]!!
        var s = 0.0; val step = 0.05
        var y = 0.0
        while (y < 7.0) { var x = 0.0; while (x < 10.0) { s += Math.exp(m.logDensity('h'.code, x * geo.pitch, y * geo.pitch)) * step * step; x += step }; y += step }
        assertTrue(abs(s - 1.0) < 0.03, "integral $s")
    }

    @Test fun exportParsingAndGroupedFit() {
        val json = """{"schema":2,"profiles":[{"id":0,"width_px":1080,"pitch_px":108,"row_height_px":142,"signature":"","key_table":[]},
          {"id":1,"width_px":1080,"pitch_px":108,"row_height_px":142,"signature":"x","key_table":[[97,108,372,108,142],[32,540,657,540,142]]}],
          "touch":{"cell_fields":[],"cells":[[1,202647,0,97,0,0, 10,1,-3,1,1,0, 0,0,0,0,0,0, 0,0,0,0,0,0,0,0,0,0]],
          "counters":[[202647,"words.exact",100],[202648,"words.exact",20]],
          "sample":{"fields":["profile","tier","target","pressed","dx_100","dy_100"],"rows":[[1,0,97,97,10,-30]]}}}"""
        val d = ExportReader.parse(kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject)
        assertEquals(1, d.referenceProfile().id)
        assertEquals(120.0, d.counter("words.exact"))
        assertEquals(10.0, d.sumsByTarget()[97]!!.n)
        assertEquals(0.1, d.sample[0].dx, 1e-9); assertEquals(-0.3, d.sample[0].dy, 1e-9)
    }
}
