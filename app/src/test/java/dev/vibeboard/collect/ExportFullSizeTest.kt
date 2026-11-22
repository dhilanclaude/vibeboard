// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A full store (20,000 sampled taps, 5000 tuning events, 2000 timing events) goes through the streaming writer and reader intact. */
class ExportFullSizeTest {
    @Test fun fullSizeStoreRoundTripsThroughGzip() {
        val gen = SyntheticTyper(3)
        val s = StatsStore(java.util.Random(1))
        while (gen.totalTaps < 100_000) gen.typeWord(s, 202647)
        val tuning = TuningLog { 20000L }
        repeat(5200) { i ->
            val id = tuning.begin(0, 5, List(10) { TuningCandidate(100 + it, 1, it, 5, 1, false, if (it == 0) Float.NEGATIVE_INFINITY else -1.5f, null, if (it == 1) 3 else null) })
            tuning.finish(id, TuningOutcome(i % 10, 0, false, stageMs = listOf("suggest" to 1.5f)))
        }
        val timing = TimingLog { 20000L }
        repeat(2100) { timing.record("suggest", 1.2f, 3) }
        val data = CollectData(s, timing, tuning)
        val gz = CollectCodec.toGzip(data, mapOf("device" to "a \"quoted\" \\ name"))
        assertTrue(gz.size < 1_000_000, "gz ${gz.size}")
        val back = CollectCodec.fromGzip(gz, { 20000L })
        assertEquals(StatsStore.SAMPLE_CAP, back.stats.sample.size)
        assertEquals(TuningLog.RING_CAPACITY, back.tuning.ring.size())
        assertEquals(TimingLog.RING_CAPACITY, back.timing.ring.size())
        // infinite log-probabilities cannot be written in JSON: they come back as null
        assertEquals(null, back.tuning.ring.toList()[0].candidates[0].lmFirstTokenLogprob)
        assertEquals(3, back.tuning.ring.toList()[0].candidates[1].lmTokenCount)
        assertEquals(CollectCodec.toText(back), CollectCodec.toText(CollectCodec.fromGzip(CollectCodec.toGzip(back), { 20000L })))
    }

    @Test fun stringsAreEscapedAndMalformedInputIsRefused() {
        val d = CollectData(StatsStore(), TimingLog { 1L }, TuningLog { 1L })
        val text = CollectCodec.toText(d, mapOf("device" to "a \"quoted\" \\ name\n"))
        assertTrue(text.contains("a \\\"quoted\\\" \\\\ name\\u000a"))
        CollectCodec.fromText(text, { 1L })
        for (bad in listOf("", "{", "[1]", "{\"schema\":1,\"touch\":{\"cells\":[[1,2}", text.dropLast(5))) {
            var failed = false
            try { CollectCodec.fromText(bad, { 1L }) } catch (_: Exception) { failed = true }
            assertTrue(failed, "accepted: $bad")
        }
    }
}
