// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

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

/** The battery account (docs/engine-decoder.md, "Battery"): thread CPU time by stage and group, per 100 words, and the quiet switch's counters rule. */
class CpuTest {
    private val week = 202648
    private var now = 1_000L
    private val oldClock = Cpu.clock

    @BeforeTest fun setUp() { Cpu.resetForTest(); Cpu.enabled = true; now = 1_000L; Cpu.clock = { now } }
    @AfterTest fun tearDown() { Cpu.clock = oldClock; Quiet.on = false; Cpu.resetForTest() }

    private fun spend(stage: Cpu.Stage, ns: Long) { val t = Cpu.begin(); now += ns; Cpu.end(stage, t) }

    @Test fun aStageAddsTheCpuTimeBetweenBeginAndEnd() {
        spend(Cpu.Stage.DECODE_LIVE, 5_000)
        spend(Cpu.Stage.DECODE_LIVE, 2_000)
        assertEquals(7_000, Cpu.nanosOf(Cpu.Stage.DECODE_LIVE))
        assertEquals(2, Cpu.callsOf(Cpu.Stage.DECODE_LIVE))
        assertEquals(0, Cpu.nanosOf(Cpu.Stage.LEARNER))
    }

    @Test fun disabledOrWithoutAClockNothingIsMeasured() {
        Cpu.enabled = false
        spend(Cpu.Stage.LEARNER, 9_000)
        assertEquals(0, Cpu.nanosOf(Cpu.Stage.LEARNER))
        Cpu.enabled = true
        Cpu.clock = { 0L }   // a device or a test without a thread clock
        val t = Cpu.begin(); Cpu.end(Cpu.Stage.LEARNER, t)
        assertEquals(0, Cpu.nanosOf(Cpu.Stage.LEARNER))
        assertEquals(0, Cpu.callsOf(Cpu.Stage.LEARNER), "no clock, no call counted")
    }

    @Test fun everyStageHasOneGroupAndAUniqueKey() {
        val keys = Cpu.Stage.values().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        for (s in Cpu.Stage.values()) assertTrue(s.group in 0 until Cpu.GROUPS.size, s.name)
        for (g in 0 until Cpu.GROUPS.size) assertTrue(Cpu.Stage.values().any { it.group == g }, "group $g has a stage")
        assertEquals(Cpu.MEASURE, Cpu.Stage.METER.group)   // the account counts its own cost as measuring only
    }

    /** the four stages of 2026-12-03: key shape pictures, drawing (main thread by begin/end, the render thread's CPU added with no call), stray join, index build */
    @Test fun theFourStagesOfTheKeyShapesDrawingStrayJoinAndIndexBuildCountAndFlush() {
        val names = listOf("key_viz", "draw", "stray_join", "index_build")
        for (n in names) assertTrue(Cpu.Stage.values().any { it.key == n }, n)
        assertEquals(Cpu.PREDICTIONS, Cpu.Stage.INDEX_BUILD.group)
        assertEquals(Cpu.NEEDED, Cpu.Stage.KEY_VIZ.group)
        val st = StatsStore()
        spend(Cpu.Stage.KEY_VIZ, 3_000_000); spend(Cpu.Stage.DRAW, 1_000_000); spend(Cpu.Stage.STRAY_JOIN, 2_000_000); spend(Cpu.Stage.INDEX_BUILD, 5_000_000)
        Cpu.add(Cpu.Stage.DRAW, 4_000_000, 0)   // the render thread's share: no call
        Cpu.flushInto(st, week, quiet = false)
        assertEquals(3_000, st.counterTotal("cpu.q0.key_viz.us"))
        assertEquals(5_000, st.counterTotal("cpu.q0.draw.us"))
        assertEquals(1, st.counterTotal("cpu.q0.draw.n"), "only the main thread's draw is a call")
        assertEquals(2_000, st.counterTotal("cpu.q0.stray_join.us"))
        assertEquals(5_000, st.counterTotal("cpu.q0.index_build.us"))
        for (n in names) assertTrue(ShareAllowlist.counterAllowed("cpu.q0.$n.us") && ShareAllowlist.counterAllowed("cpu.q1.$n.n"), n)
    }

    @Test fun flushAddsOnlyTheNewPartAndFiles_underTheQuietState() {
        val st = StatsStore()
        spend(Cpu.Stage.DECODE_LIVE, 4_000_000)
        repeat(10) { Cpu.word() }
        Cpu.flushInto(st, week, quiet = false)
        assertEquals(4_000, st.counterTotal("cpu.q0.decode_live.us"))
        assertEquals(10, st.counterTotal("cpu.q0.words"))
        assertEquals(0, st.counterTotal("cpu.q1.decode_live.us"))
        spend(Cpu.Stage.DECODE_LIVE, 1_000_000)
        Cpu.word()
        Cpu.flushInto(st, week, quiet = true)
        assertEquals(1_000, st.counterTotal("cpu.q1.decode_live.us"))
        assertEquals(1, st.counterTotal("cpu.q1.words"))
        assertEquals(4_000, st.counterTotal("cpu.q0.decode_live.us"), "the first flush is not added again")
        Cpu.flushInto(st, week, quiet = true)
        assertEquals(1_000, st.counterTotal("cpu.q1.decode_live.us"), "nothing new, nothing added")
    }

    @Test fun aFlushThatFindsNothingNewAddsNothingNotEvenTheProcessTime() {
        val st = StatsStore()
        spend(Cpu.Stage.DECODE_LIVE, 4_000_000); Cpu.word()
        Cpu.flushInto(st, week, false)
        val before = st.counterSums("cpu.")
        spend(Cpu.Stage.STORE_SAVE, 9_000)   // a save is the account of a save: it must not make the next one wanted
        Cpu.flushInto(st, week, false)
        Cpu.flushInto(st, week, false)
        assertEquals(before, st.counterSums("cpu."), "a flush without activity leaves the store as it was")
    }

    @Test fun theMeterCountsItsOwnCostInMeasuringOnly() {
        val st = StatsStore()
        repeat(500) { spend(Cpu.Stage.TAP_LINK, 100) }
        Cpu.flushInto(st, week, false)
        assertTrue(st.counterTotal("cpu.q0.meter.us") > 0, "an estimate of the pairs measured")
        val c = Cpu.columns(st.counterSums("cpu.")::get)[0]
        assertEquals(c.stageUs["meter"]!!, c.groupUs[Cpu.MEASURE], "nothing else was measured: the meter is the whole measuring-only group")
    }

    @Test fun theBatteryLineGivesMillisecondsPer100WordsByGroup() {
        val st = StatsStore()
        spend(Cpu.Stage.DECODE_LIVE, 600_000_000)        // needed: 600 ms over 300 words = 200 ms per 100
        Cpu.add(Cpu.Stage.LLM_DECISION, 1_500_000_000)   // 500 per 100
        Cpu.add(Cpu.Stage.LLM_PREDICT, 300_000_000)      // 100 per 100
        Cpu.add(Cpu.Stage.LLM_SHADOW, 900_000_000)       // 300 per 100
        repeat(300) { Cpu.word() }
        Cpu.flushInto(st, week, false)
        val c = Cpu.columns(st.counterSums("cpu.")::get)[0]
        assertEquals(300, c.words)
        assertEquals(200.0, c.per100Ms(Cpu.NEEDED)!!, 0.01)
        assertEquals(500.0, c.per100Ms(Cpu.DECISIONS)!!, 0.01)
        assertEquals(100.0, c.per100Ms(Cpu.PREDICTIONS)!!, 0.01)
        assertTrue(c.per100Ms(Cpu.MEASURE)!! >= 300.0)   // the shadow scoring plus the meter's estimate
        assertNull(Cpu.columns(st.counterSums("cpu.")::get)[1].per100Ms(Cpu.NEEDED), "no words with the switch on yet")
        val lines = Cpu.lines(Cpu.columns(st.counterSums("cpu.")::get))
        assertEquals(1, lines.size)
        assertTrue(lines[0].startsWith("Quiet off (300 words)"), lines[0])
        assertTrue("needed 200 ms" in lines[0] && "model decisions 500 ms" in lines[0] && "model predictions 100 ms" in lines[0], lines[0])
    }

    @Test fun tooFewWordsGiveNoLine() {
        val st = StatsStore()
        spend(Cpu.Stage.DECODE_LIVE, 1_000)
        repeat(5) { Cpu.word() }
        Cpu.flushInto(st, week, false)
        assertEquals(0, Cpu.lines(Cpu.columns(st.counterSums("cpu.")::get)).size)
    }

    @Test fun withTheQuietSwitchOnlyTheBatteryCountersAndTheWordsAreCounted() {
        val st = StatsStore()
        st.count(week, "autocorrect.fired"); st.count(week, "sc.a.words"); st.count(week, "words.clean"); st.count(week, "chars_typed")
        Quiet.on = true
        st.count(week, "autocorrect.fired"); st.count(week, "sc.a.words"); st.count(week, "pick.slot.1"); st.count(week, "words.clean"); st.count(week, "chars_typed"); st.count(week, "cpu.q1.words", 3)
        assertEquals(1, st.counterTotal("autocorrect.fired"))
        assertEquals(1, st.counterTotal("sc.a.words"))
        assertEquals(0, st.counterTotal("pick.slot.1"))
        assertEquals(2, st.counterTotal("words.clean"))
        assertEquals(2, st.counterTotal("chars_typed"))
        assertEquals(3, st.counterTotal("cpu.q1.words"))
    }

    @Test fun theExportCarriesTheBatteryRowsAndTheQuietState() {
        val stats = StatsStore()
        stats.count(week, "cpu.q0.words", 100); stats.count(week, "cpu.q0.decode_live.us", 40_000); stats.count(week, "cpu.q1.words", 50); stats.count(week, "cpu.q1.llm_decision.us", 25_000)
        val d = CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L })
        Quiet.on = true
        val text = CollectCodec.toText(d, mapOf("quiet" to "1"))
        val j = Json.parseToJsonElement(text).jsonObject
        assertEquals("1", j["quiet"]!!.jsonPrimitive.content)
        val b = assertNotNull(j["battery"]).jsonObject
        assertEquals("1", b["quiet_now"]!!.jsonPrimitive.content)
        val fields = b["fields"]!!.jsonArray.map { it.jsonPrimitive.content }
        val rows = b["rows"]!!.jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.content.toLong() } }
        assertEquals(2, rows.size)
        assertEquals(100, rows[0][fields.indexOf("words")]); assertEquals(40_000, rows[0][fields.indexOf("needed_us")])
        assertEquals(50, rows[1][fields.indexOf("words")]); assertEquals(25_000, rows[1][fields.indexOf("decisions_us")])
        // numbers only: the stage names are the only strings
        assertTrue(b["stages"]!!.jsonArray.all { it.jsonPrimitive.content.matches(Regex("[a-z_]+:[a-z]+")) })
        // and a document with the block reads back (older readers skip it)
        CollectCodec.fromText(text, { 20779L })
    }
}
