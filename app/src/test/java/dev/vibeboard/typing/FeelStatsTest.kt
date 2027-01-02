// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.view.MotionEvent
import dev.vibeboard.collect.ShareAllowlist
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The timing of the separator stages, the input delay and the editor's reply time (measurement only): the recording helpers with stand-in clocks. */
class FeelStatsTest {
    private val records = ArrayList<Triple<String, Float, Int>>()
    private val counts = ArrayList<String>()

    /** a clock that moves only when the test says so: wall, cpu and run-queue in ns */
    private class Fake : SepStats.Clock {
        var wall = 1_000_000_000L; var cpu = 0L; var rq = 0L; var rqOk = true; var reads = 0
        override fun wallNs() = wall
        override fun cpuNs() = cpu
        override fun runqNs(): Long { reads++; return if (rqOk) rq else -1L }
        fun step(wallMs: Int, cpuMs: Int, rqMs: Int) { wall += wallMs * 1_000_000L; cpu += cpuMs * 1_000_000L; rq += rqMs * 1_000_000L }
    }
    private val clock = Fake()

    @BeforeTest fun setUp() {
        SepStats.resetForTest(); InputDelay.resetForTest(); EchoStats.resetForTest(); SchedStat.resetForTest()
        SepStats.collectingTest = true; InputDelay.collectingTest = true; EchoStats.collectingTest = true
        val sink: (String, Float, Int) -> Unit = { s, ms, n -> records.add(Triple(s, ms, n)) }
        SepStats.sink = sink; InputDelay.sink = sink; EchoStats.sink = sink
        val cs: (String) -> Unit = { counts.add(it) }
        SepStats.countSink = cs; InputDelay.countSink = cs; EchoStats.countSink = cs
        SepStats.clock = clock
        SepStats.everyNth = 1
    }
    @AfterTest fun tearDown() { SepStats.resetForTest(); InputDelay.resetForTest(); EchoStats.resetForTest(); SchedStat.resetForTest() }

    private fun named(s: String) = records.filter { it.first == s }
    private fun one(s: String): Float = named(s).single().second

    // ---- separator stages ----
    @Test fun aSeparatorRecordsEveryStageThatRanWithWallCpuAndRunQueue() {
        // the up event was stamped 30 ms before the main thread began the separator
        InputDelay.record(MotionEvent.ACTION_UP, 30_000_000L, clock.wall)
        SepStats.begin()
        SepStats.pendingSuggest()
        SepStats.start(SepStats.S1); clock.step(20, 5, 10); SepStats.stop(SepStats.S1)
        SepStats.start(SepStats.S2); clock.step(4, 4, 0); SepStats.stop(SepStats.S2)
        SepStats.start(SepStats.S3); clock.step(50, 2, 8); SepStats.stop(SepStats.S3)
        SepStats.secondSuggest()
        SepStats.start(SepStats.S3B); clock.step(7, 3, 1); SepStats.stop(SepStats.S3B)
        SepStats.start(SepStats.S4); clock.step(2, 2, 0); SepStats.stop(SepStats.S4)
        SepStats.start(SepStats.S5); clock.step(9, 6, 2)
        SepStats.end()
        assertEquals(20f, one("feel_sep_s1_suggest_wait")); assertEquals(5f, one("feel_sep_s1_suggest_wait_cpu")); assertEquals(10f, one("feel_sep_s1_suggest_wait_rq"))
        assertEquals(4f, one("feel_sep_s2_recompute")); assertEquals(4f, one("feel_sep_s2_recompute_cpu")); assertEquals(0f, one("feel_sep_s2_recompute_rq"))
        assertEquals(50f, one("feel_sep_s3_model_wait")); assertEquals(8f, one("feel_sep_s3_model_wait_rq"))
        assertEquals(7f, one("feel_sep_s3b_second_suggest"))
        assertEquals(2f, one("feel_sep_s4_join_repair"))
        assertEquals(9f, one("feel_sep_s5_commit")); assertEquals(6f, one("feel_sep_s5_commit_cpu")); assertEquals(2f, one("feel_sep_s5_commit_rq"))
        // the total runs from the up event's time stamp (30 ms before begin) to the end; its cpu and run queue from begin to end
        assertEquals(30f + 20 + 4 + 50 + 7 + 2 + 9, one("feel_sep_total"))
        assertEquals(5f + 4 + 2 + 3 + 2 + 6, one("feel_sep_total_cpu")); assertEquals(10f + 0 + 8 + 1 + 0 + 2, one("feel_sep_total_rq"))
        assertEquals(listOf("feel.sep.pending_suggest", "feel.sep.second_suggest"), counts)
    }

    @Test fun aStageThatDidNotRunRecordsNothingAndAnAbandonedOneNeither() {
        SepStats.begin()
        SepStats.start(SepStats.S2) // never stopped: no record
        SepStats.stop(SepStats.S1)  // never started: no record
        SepStats.end()
        assertTrue(records.isEmpty(), records.toString()) // and no total without an up event
        assertTrue(counts.isEmpty())
    }

    @Test fun theStageCallsDoNothingOutsideABeginEndPairAndOutsideCollectedFields() {
        SepStats.start(SepStats.S5); clock.step(5, 5, 5); SepStats.end()
        SepStats.pendingSuggest()
        assertTrue(records.isEmpty()); assertTrue(counts.isEmpty())
        SepStats.collectingTest = false
        SepStats.begin(); SepStats.start(SepStats.S5); clock.step(5, 5, 5); SepStats.pendingSuggest(); SepStats.end()
        assertTrue(records.isEmpty())
        assertTrue(counts.isEmpty())
        assertEquals(0, clock.reads)
    }

    @Test fun theRunQueueIsReadForOneSeparatorInFourAndNeverWhenUnreadable() {
        SepStats.everyNth = 4
        var withRq = 0
        for (i in 1..8) {
            records.clear()
            SepStats.begin(); SepStats.start(SepStats.S5); clock.step(3, 1, 1); SepStats.end()
            assertEquals(3f, one("feel_sep_s5_commit")) // wall and cpu every time
            assertEquals(1f, one("feel_sep_s5_commit_cpu"))
            if (named("feel_sep_s5_commit_rq").isNotEmpty()) withRq++
        }
        assertEquals(2, withRq)
        SchedStat.path = "/nonexistent/schedstat"
        SepStats.everyNth = 1
        clock.reads = 0
        SchedStat.waitNs() // the real reader (not the stand-in clock) fails once
        assertTrue(SchedStat.unreadable)
        records.clear()
        SepStats.begin(); SepStats.start(SepStats.S5); clock.step(3, 1, 1); SepStats.end()
        assertTrue(named("feel_sep_s5_commit_rq").isEmpty())
        assertEquals(0, clock.reads, "an unreadable file is not tried again")
    }

    @Test fun aClockThatCannotBeReadSkipsTheNumberOnly() {
        clock.rqOk = false
        SepStats.begin(); SepStats.start(SepStats.S5); clock.step(3, 1, 1); SepStats.end()
        assertEquals(3f, one("feel_sep_s5_commit")); assertEquals(1f, one("feel_sep_s5_commit_cpu"))
        assertTrue(named("feel_sep_s5_commit_rq").isEmpty())
    }

    @Test fun aSeparatorThatDidNotComeFromAnUpEventHasNoTotal() {
        InputDelay.record(MotionEvent.ACTION_UP, 5_000_000L, clock.wall)
        InputDelay.done(MotionEvent.ACTION_UP, clock.wall + 1) // the up handler is over: a later separator (another source) must not use its time stamp
        records.clear()
        SepStats.begin(); SepStats.end()
        assertTrue(named("feel_sep_total").isEmpty())
    }

    // ---- the schedstat reader ----
    @Test fun theRunQueueIsTheSecondFieldOfTheFile() {
        val f = File.createTempFile("schedstat", ".txt")
        try {
            f.writeText("123456789 4242 77\n")
            SchedStat.path = f.path
            assertEquals(4242L, SchedStat.waitNs())
            f.writeText("9 17 1\n") // read again from the start
            assertEquals(17L, SchedStat.waitNs())
            assertFalse(SchedStat.unreadable)
            f.writeText("garbage")
            assertEquals(-1L, SchedStat.waitNs())
            assertTrue(SchedStat.unreadable)
            assertEquals(-1L, SchedStat.waitNs())
        } finally { f.delete() }
    }

    @Test fun oneReadOfTheRealFileIsCheap() {
        val real = File("/proc/thread-self/schedstat")
        if (!real.canRead()) return // not a Linux with schedstat: nothing to measure
        val first = SchedStat.waitNs()
        assertTrue(first >= 0L)
        var last = first
        for (i in 0 until 2000) last = SchedStat.waitNs() // warm up
        val n = 20000
        val t0 = System.nanoTime()
        for (i in 0 until n) last = SchedStat.waitNs()
        val perRead = (System.nanoTime() - t0) / n.toDouble()
        assertTrue(last >= first) // the wait only grows
        println("SCHEDSTAT_READ_NS=" + perRead)
        assertTrue(perRead < 100_000.0, "one read took $perRead ns")
    }

    // ---- input delay ----
    @Test fun theDelayOfADownAndAnUpIsRecordedInMilliseconds() {
        InputDelay.record(MotionEvent.ACTION_DOWN, 12_500_000L, 5_000_000_000L)
        InputDelay.record(MotionEvent.ACTION_POINTER_DOWN, 1_000_000L, 5_100_000_000L)
        InputDelay.record(MotionEvent.ACTION_UP, 3_000_000L, 5_200_000_000L)
        assertEquals(listOf(12.5f, 1f), named("feel_input_delay_down").map { it.second })
        assertEquals(listOf(3f), named("feel_input_delay_up").map { it.second })
        InputDelay.record(MotionEvent.ACTION_DOWN, -4_000_000L, 5_300_000_000L) // a clock that ran backwards: 0
        assertEquals(0f, named("feel_input_delay_down").last().second)
    }

    @Test fun aDownThatWaitedBehindTheUpHandlerIsBusy() {
        val t = 10_000_000_000L
        InputDelay.record(MotionEvent.ACTION_UP, 0L, t)                    // the up handler starts at t
        // a down stamped 5 ms later, taken by the main thread at t + 60 ms, after the handler ended at t + 50 ms
        InputDelay.done(MotionEvent.ACTION_UP, t + 50_000_000L)
        InputDelay.record(MotionEvent.ACTION_DOWN, 55_000_000L, t + 60_000_000L)
        assertEquals(listOf("feel.down_while_busy"), counts)
    }

    @Test fun aSlowDownThatDidNotArriveDuringTheUpHandlerIsNotBusy() {
        val t = 10_000_000_000L
        InputDelay.record(MotionEvent.ACTION_UP, 0L, t)
        InputDelay.done(MotionEvent.ACTION_UP, t + 50_000_000L)
        InputDelay.record(MotionEvent.ACTION_DOWN, 90_000_000L, t + 60_000_000L) // stamped before the up handler started
        assertTrue(counts.isEmpty())
        InputDelay.record(MotionEvent.ACTION_DOWN, 5_000_000L, t + 200_000_000L) // quick: not busy whatever it arrived in
        assertTrue(counts.isEmpty())
        // a down with no up before it
        InputDelay.resetForTest(); InputDelay.sink = { s, ms, n -> records.add(Triple(s, ms, n)) }; InputDelay.countSink = { counts.add(it) }
        InputDelay.record(MotionEvent.ACTION_DOWN, 90_000_000L, t)
        assertTrue(counts.isEmpty())
    }

    @Test fun aDownWhileTheUpHandlerIsStillRunningIsBusyToo() {
        val t = 10_000_000_000L
        InputDelay.record(MotionEvent.ACTION_UP, 0L, t) // no done(): the handler "runs"
        InputDelay.record(MotionEvent.ACTION_DOWN, 30_000_000L, t + 40_000_000L)
        assertEquals(1, counts.size)
    }

    @Test fun theUpTimeStampGoesToTheSeparatorOnce() {
        val t = 10_000_000_000L
        InputDelay.record(MotionEvent.ACTION_UP, 7_000_000L, t)
        assertEquals(t - 7_000_000L, InputDelay.takeUpEventNs())
        assertEquals(0L, InputDelay.takeUpEventNs())
    }

    // ---- echo ----
    @Test fun anEchoIsRecordedUnderItsKindAndOtherWritesAreNot() {
        EchoStats.echo(EchoStats.LETTER, 14); EchoStats.echo(EchoStats.COMMIT, 40); EchoStats.echo(EchoStats.OTHER, 9)
        EchoStats.none(EchoStats.LETTER); EchoStats.none(EchoStats.OTHER)
        assertEquals(14f, one("feel_echo_letter")); assertEquals(40f, one("feel_echo_commit"))
        assertEquals(listOf("feel.echo.none"), counts)
        EchoStats.collectingTest = false
        EchoStats.echo(EchoStats.LETTER, 1); EchoStats.none(EchoStats.COMMIT)
        assertEquals(2, records.size); assertEquals(1, counts.size)
    }

    // ---- the switches ----
    @Test fun withOffAllTheStepsAreOffButTheMeasurementStaysOn() {
        val dir = java.nio.file.Files.createTempDirectory("lp").toFile()
        try {
            File(dir, LoadPerf.FILE).writeText("off=all")
            LoadPerf.apply(dir)
            for (s in 2..5) assertFalse(LoadPerf.on(s), "step $s")
            // step 1 and the additions here are not behind a switch: they record as before
            SepStats.begin(); SepStats.start(SepStats.S5); clock.step(3, 1, 0); SepStats.end()
            InputDelay.record(MotionEvent.ACTION_DOWN, 4_000_000L, 1_000_000_000L)
            EchoStats.echo(EchoStats.LETTER, 8)
            assertEquals(3f, one("feel_sep_s5_commit")); assertEquals(4f, one("feel_input_delay_down")); assertEquals(8f, one("feel_echo_letter"))
            File(dir, LoadPerf.FILE).writeText("off=3")
            LoadPerf.apply(dir)
            assertTrue(LoadPerf.on(2)); assertFalse(LoadPerf.on(3)); assertTrue(LoadPerf.on(4)); assertTrue(LoadPerf.on(5))
        } finally { LoadPerf.setOffForTest(); dir.deleteRecursively() }
    }

    // ---- names ----
    @Test fun everyNameIsOnTheShareAllowlist() {
        val stages = SepStats.ALL_STAGES + InputDelay.ALL_STAGES + EchoStats.ALL_STAGES
        for (s in stages) assertTrue(ShareAllowlist.stageAllowed(s), s)
        assertEquals(6 * 3 + 3 + 2 + 2, stages.size)
        for (n in listOf("feel.sep.pending_suggest", "feel.sep.second_suggest", "feel.down_while_busy", "feel.echo.none", "feel.schedstat.unreadable",
            "priority.kept.handler.n9", "priority.seen.main.n10", "priority.seen.main.0")) assertTrue(ShareAllowlist.counterAllowed(n), n)
        assertFalse(ShareAllowlist.counterAllowed("feel.sep.other"))
        assertNotEquals(SepStats.WALL[0], SepStats.WALL[1])
    }
}
