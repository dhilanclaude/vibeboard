// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogsTest {
    @Test fun ringKeepsTheNewestInOrder() {
        val r = Ring<Int>(3)
        assertEquals(emptyList(), r.toList())
        for (i in 1..2) r.add(i)
        assertEquals(listOf(1, 2), r.toList())
        for (i in 3..7) r.add(i)
        assertEquals(listOf(5, 6, 7), r.toList())
        assertEquals(3, r.size())
        r.clear(); assertEquals(0, r.size())
    }

    @Test fun timingKeepsHistogramsForeverAndTheLast2000Events() {
        var day = 20000L
        val log = TimingLog { day }
        for (i in 1..2500) { if (i == 2400) day++; log.record(if (i % 2 == 0) "suggest" else "load", i / 100f, i) }
        assertEquals(1250L, log.stages["suggest"]!!.count)
        assertEquals(2000, log.ring.size())
        val ring = log.ring.toList()
        assertEquals(501, ring.first().n); assertEquals(2500, ring.last().n)
        assertEquals(20001L, ring.last().day); assertEquals(20000L, ring.first().day)
        assertEquals(1250L, log.stages["suggest"]!!.bins.sum())
    }

    @Test fun timingBinsAreLogarithmic() {
        assertEquals(0, StageStats.bin(0.0)); assertEquals(0, StageStats.bin(0.01))
        assertEquals(4, StageStats.bin(0.02)); assertEquals(8, StageStats.bin(0.04))
        assertEquals(StageStats.BINS - 1, StageStats.bin(1e9))
        assertTrue(StageStats.bin(5.0) < StageStats.bin(50.0))
    }

    @Test fun timingObjectIsHarmlessWithoutALogAndRecordsWhenInstalled() {
        Timing.log = null; Timing.record("x", 1f, 1)
        val log = TimingLog { 1L }
        Timing.log = log
        assertEquals(42, Timing.measure("m", 3) { 42 })
        assertEquals(1L, log.stages["m"]!!.count); assertEquals(3L, log.stages["m"]!!.sumN)
        Timing.enabled = false; Timing.record("m", 1f, 1); Timing.enabled = true
        assertEquals(1L, log.stages["m"]!!.count)
        Timing.log = null
    }

    private fun cands(n: Int) = (0 until n).map { TuningCandidate(100 - it, 1, it, 4, it, it == 0) }

    @Test fun tuningEventIsWrittenOnlyWhenFinished() {
        val log = TuningLog { 5L }
        val id = log.begin(0, 4, cands(3))
        assertEquals(0, log.ring.size())
        log.attachLm(id, 1, -1.5f, -3f, 2)
        log.finish(id, TuningOutcome(1, CommitKind.SPACE, true, undone = true))
        val e = log.ring.toList().single()
        assertEquals(1, e.outcome.chosenIndex); assertEquals(true, e.outcome.undone)
        assertEquals(0f, e.candidates[1].lmWholeWordLogprob, "a sole score is its own reference (schema 10)"); assertNull(e.candidates[0].lmFirstTokenLogprob)
        assertEquals(5L, e.day)
    }

    @Test fun tuningKeepsAtMostTenCandidatesAndIgnoresLateOrUnknownEvents() {
        val log = TuningLog { 1L }
        val id = log.begin(0, 4, cands(15))
        log.finish(id, TuningOutcome(-1, CommitKind.OTHER, false))
        assertEquals(10, log.ring.toList().single().candidates.size)
        log.attachLm(id, 0, 1f, 1f, 1); log.finish(id, TuningOutcome(0, 0, false)); log.finish(999, TuningOutcome(0, 0, false))
        assertEquals(1, log.ring.size())
        val id2 = log.begin(0, 1, cands(1)); log.discard(id2); log.finish(id2, TuningOutcome(0, 0, false))
        assertEquals(1, log.ring.size()); assertNotEquals(id, id2)
    }

    @Test fun tuningRingHoldsTheLast5000() {
        val log = TuningLog { 1L }
        for (i in 0 until 5200) log.finish(log.begin(0, i, emptyList()), TuningOutcome(-1, 0, false))
        assertEquals(5000, log.ring.size())
        assertEquals(200, log.ring.toList().first().typedLength)
    }
}
