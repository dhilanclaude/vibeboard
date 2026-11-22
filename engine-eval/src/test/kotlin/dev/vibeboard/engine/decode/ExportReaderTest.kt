// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals

class ExportReaderTest {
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
