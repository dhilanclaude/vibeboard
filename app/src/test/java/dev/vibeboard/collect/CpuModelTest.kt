// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.llm.ThreadCpu
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schema 34, battery.model: the model's wall and CPU time per call, per build and thread setting (docs/engine-decoder.md section 71). */
class CpuModelTest {
    private val week = 202648

    @BeforeTest fun setUp() { Cpu.resetForTest(); Cpu.enabled = true; BuildMark.versionCodeForTest = 133 }
    @AfterTest fun tearDown() { Cpu.resetForTest(); ThreadCpu.override = null; BuildMark.versionCodeForTest = null }

    @Test fun callsAreKeptPerSettingAndFlushedAsCountersPerBuild() {
        var total = 0L
        ThreadCpu.override = { total }
        val st = StatsStore()
        Cpu.modelCall(30_000_000, 110_000_000, 4, 0); Cpu.modelCall(32_000_000, 120_000_000, 4, 0)
        Cpu.modelCall(60_000_000, 70_000_000, 2, 50)
        for (i in 1..5) Cpu.word()
        total = 400_000_000   // 230 ms in calls, 170 ms between them
        Cpu.flushInto(st, week, quiet = false)
        assertEquals(2, st.counterTotal("cpu.m.133.t4.w1.calls"))
        assertEquals(62_000, st.counterTotal("cpu.m.133.t4.w1.wall_us"))
        assertEquals(230_000, st.counterTotal("cpu.m.133.t4.w1.cpu_us"))
        assertEquals(1, st.counterTotal("cpu.m.133.t2.w0.calls"))
        assertEquals(70_000, st.counterTotal("cpu.m.133.t2.w0.cpu_us"))
        // the first flush has no earlier reading of the threads: nothing is attributed to idle yet; the words go to the setting of the latest call
        assertEquals(0, st.counterTotal("cpu.m.133.t2.w0.idle_us"))
        assertEquals(5, st.counterTotal("cpu.m.133.t2.w0.words"))
        Cpu.modelCall(30_000_000, 100_000_000, 2, 50)
        total = 400_000_000 + 100_000_000 + 40_000_000
        for (i in 1..3) Cpu.word()
        Cpu.flushInto(st, week, quiet = true)   // counted whatever the quiet switch says
        assertEquals(40_000, st.counterTotal("cpu.m.133.t2.w0.idle_us"))
        assertEquals(8, st.counterTotal("cpu.m.133.t2.w0.words"))
    }

    @Test fun rowsAreReadBackPerBuildAndTheLinesGiveTheNumbersPerCallAndPer100Words() {
        val sums = mapOf(
            "cpu.m.133.t4.w0.calls" to 100L, "cpu.m.133.t4.w0.wall_us" to 3_000_000L, "cpu.m.133.t4.w0.cpu_us" to 11_000_000L, "cpu.m.133.t4.w0.idle_us" to 4_000_000L, "cpu.m.133.t4.w0.words" to 40L,
            "cpu.m.134.t4.w1.calls" to 120L, "cpu.m.134.t4.w1.wall_us" to 3_600_000L, "cpu.m.134.t4.w1.cpu_us" to 10_800_000L, "cpu.m.134.t4.w1.words" to 50L,
            "cpu.q0.words" to 7L, "cpu.m.junk" to 1L,
        )
        val rows = Cpu.modelRows(sums)
        assertEquals(listOf(133L, 134L), rows.map { it.build })
        assertEquals(false, rows[0].wait); assertEquals(true, rows[1].wait)
        assertEquals(110.0, rows[0].cpuPerCallMs()!!, 1e-9)
        assertEquals(30.0, rows[0].wallPerCallMs()!!, 1e-9)
        assertEquals(37_500.0, rows[0].cpuPer100WordsMs()!!, 1e-6)   // (11 s + 4 s) over 40 words, per 100
        assertNull(Cpu.modelRows(emptyMap()).firstOrNull())
        val lines = Cpu.modelLines(rows)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("Model, build 134, 4 threads waiting"), lines[0])
        assertTrue(lines[1].contains("4 threads spinning") && lines[1].contains("CPU per call 110.0 ms"), lines[1])
    }

    @Test fun theExportCarriesTheModelRowsAndTheSettingsInEffect() {
        val stats = StatsStore()
        stats.count(week, "cpu.m.133.t3.w1.calls", 10); stats.count(week, "cpu.m.133.t3.w1.wall_us", 400_000); stats.count(week, "cpu.m.133.t3.w1.cpu_us", 1_000_000)
        stats.count(week, "cpu.m.133.t3.w1.idle_us", 20_000); stats.count(week, "cpu.m.133.t3.w1.words", 4)
        Cpu.modelCall(1_000_000, 2_000_000, 3, 0)
        val d = CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L })
        val text = CollectCodec.toText(d, mapOf("quiet" to "0"))
        val j = Json.parseToJsonElement(text).jsonObject
        assertEquals(CollectCodec.SCHEMA.toString(), j["schema"]!!.jsonPrimitive.content)
        assertTrue(CollectCodec.SCHEMA >= 34)
        val m = assertNotNull(j["battery"]).jsonObject["model"]!!.jsonObject
        val fields = m["fields"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("build", "threads", "wait", "calls", "wall_us", "cpu_us", "idle_us", "words"), fields)
        val rows = m["rows"]!!.jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.content.toLong() } }
        assertEquals(listOf(listOf(133L, 3L, 1L, 10L, 400_000L, 1_000_000L, 20_000L, 4L)), rows)
        val eff = m["in_effect"]!!.jsonObject
        assertEquals("133", eff["build"]!!.jsonPrimitive.content)
        assertEquals("3", eff["threads"]!!.jsonPrimitive.content)
        assertEquals("1", eff["wait"]!!.jsonPrimitive.content)
        assertTrue(eff["cpus"]!!.jsonPrimitive.content.toInt() >= 1)
        CollectCodec.fromText(text, { 20779L })   // older readers skip the block
    }
}
