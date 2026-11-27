// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schema 39: the decoder row's `dual` element (the head-to-head of the live and the comparison model) survives the export and holds numbers only. */
class DualExportTest {
    private fun event(log: TuningLog, dual: DualLog?, final: String) {
        val id = log.begin(0, 1, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "cst", listOf("cst"))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 3, false, listOf(DecoderCandidate(0f, -9f, 3, 1, true), DecoderCandidate(-1f, -6f, 3, 1, false), DecoderCandidate(-2f, -7f, 3, 1, false)))
            .also { it.dual = dual }, listOf("cst", "cat", "cut"))
        log.setCommitted(id, "cat")
        log.finish(id, TuningOutcome(1, CommitKind.SPACE, true), final)
    }

    @Test fun theElementSurvivesTheExportAndTheOutcomeIsSettledWhenTheEventCloses() {
        val log = TuningLog { 20779L }
        event(log, DualLog(DualLog.COMPARED, 1, 2, 0.75f, -0.5f, 1, 0, 20f, 10f), "cut")   // the comparison model's reading is the final text
        event(log, DualLog(DualLog.SKIPPED_BUSY, 1, -1, 0.25f, null, 1, -1, 20f, null), "cat")
        event(log, null, "cat")
        val d = CollectData(StatsStore(), TimingLog { 20779L }, log)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        val back = CollectCodec.fromText(text, { 20779L })
        val l = back.tuning.ring.toList().map { it.decoder!!.dual }
        assertEquals(3, l.size)
        val a = l[0]!!
        assertEquals(listOf(1, 1, 2), listOf(a.status, a.liveIndex, a.cmpIndex)); assertEquals(0.75f, a.liveOver); assertEquals(-0.5f, a.cmpOver)
        assertEquals(listOf(1, 0), listOf(a.liveInTime, a.cmpInTime)); assertEquals(20f, a.liveMs); assertEquals(10f, a.cmpMs)
        assertEquals(2, a.matched, "the final text was the comparison model's reading"); assertEquals(0, a.how)
        val b = l[1]!!
        assertEquals(DualLog.SKIPPED_BUSY, b.status); assertEquals(-1, b.cmpIndex); assertNull(b.cmpOver); assertEquals(1, b.matched)
        assertNull(l[2])
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
    }
}
