// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

class TouchOptsTest {
    private val json = """{"schema":2,"profiles":[{"id":1,"width_px":1080,"pitch_px":108,"row_height_px":142,"signature":"x","key_table":[[97,108,372,108,142],[32,540,657,540,142]]}],
      "touch":{"cell_fields":[],"cells":[[1,202647,0,97,0,0, 10,1,-3,1,1,0, 0,0,0,0,0,0, 0,0,0,0,0,0,0,0,0,0]],
      "counters":[],"sample":{"fields":["profile","tier","target","pressed","dx_100","dy_100"],"rows":[[1,0,97,97,10,-30]]}}}"""
    private val ex = ExportReader.parse(kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject)
    private val ref = ex.referenceProfile()
    private val geometry = ref.geometry()
    private val sums = ex.modelSums(ref)

    private fun same(a: TouchModel, b: TouchModel) {
        val r1 = Random(3); val r2 = Random(3)
        for (code in listOf(97, 32)) for (i in 0 until 20) {
            val p = a.sample(code, r1); val q = b.sample(code, r2)
            assertEquals(q[0], p[0], 0.0); assertEquals(q[1], p[1], 0.0)
            assertEquals(b.logDensity(code, q[0], q[1]), a.logDensity(code, p[0], p[1]), 0.0)
        }
    }

    @Test fun defaultsAreTheAppsTailAndTheFittedCovariance() {
        val o = TouchOpts(emptyMap())
        assertEquals(1.0, o.spread, 0.0)
        assertEquals(TapFieldParams.TOUCH_TAIL_WEIGHT to TapFieldParams.TOUCH_TAIL_SCALE, o.tail)
        assertEquals(o.tail, o.dtail)
        val typist = o.typist(geometry, sums)
        assertSame(typist, o.decoder(typist, geometry, sums))   // the same tail: the decoders use the typist's own model
        same(typist, TouchModel.fit(geometry, sums, FitOptions(tailWeight = 0.04, tailScale = 4.0, covScale = 1.0)))
    }

    @Test fun explicitOldOptionsReproduceTheOldModels() {
        val o = TouchOpts(mapOf("tail" to "0.04,3", "dtail" to "0.04,3", "spread" to "0.9"))
        val old = TouchModel.fit(geometry, sums, FitOptions(tailWeight = 0.04, tailScale = 3.0, covScale = 0.9))
        val typist = o.typist(geometry, sums)
        same(typist, old)
        same(o.decoder(typist, geometry, sums), old)
        same(o.genericTypist(geometry), TouchModel.simple(geometry, 0.30, tailWeight = 0.04, tailScale = 3.0))
    }

    @Test fun decoderTailIsSeparateFromTheTypistsTail() {
        val o = TouchOpts(mapOf("tail" to "0.04,3", "dtail" to "0.04,4", "spread" to "0.9"))
        val typist = o.typist(geometry, sums)
        val dec = o.decoder(typist, geometry, sums)
        assertEquals(3.0, typist.tailScale, 0.0); assertEquals(4.0, dec.tailScale, 0.0)
        same(dec, TouchModel.fit(geometry, sums, FitOptions(tailWeight = 0.04, tailScale = 4.0, covScale = 0.9)))
        assertNotEquals(typist.logDensity(97, 60.0, -40.0), dec.logDensity(97, 60.0, -40.0))
        assertEquals(4.0, o.genericDecoder(geometry).tailScale, 0.0)
    }

    @Test fun earlierTailKeyIsStillRead() {
        assertEquals(0.05 to 2.0, TouchOpts(mapOf("typtail" to "0.05,2"), "typtail").tail)
    }
}
