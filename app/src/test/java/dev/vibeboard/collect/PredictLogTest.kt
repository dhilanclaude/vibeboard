// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schema 14: the model's context size per scored event and the next-word prediction record, in the tuning log and through the codec. */
class PredictLogTest {
    private val outcome = TuningOutcome(-1, CommitKind.OTHER, false)
    private fun open(log: TuningLog, typed: String, hb: List<String>) = log.begin(0, typed.length, hb.map { TuningCandidate(0, 0, 0, it.length, 0, it == typed) }, typed, hb)

    @Test fun contextAndPredictionRowsSurviveTheRoundTripAndAreNumbersOnly() {
        val log = TuningLog { 20779L }
        val id = open(log, "hello", listOf("hello", "help"))
        assertTrue(log.attachCtx(id, ModelCtx(1, 3, 4, 0, 2, 2)))
        assertTrue(log.attachCtx(id, ModelCtx(2, 3, 4, 1, 2, 2)))
        assertTrue(log.attachCtx(id, ModelCtx(1, 4, 5, 2, 6, 5)), "one row per kind: the later shadow row replaces the earlier")
        log.finish(id, TuningOutcome(0, CommitKind.SPACE, false))
        val p = open(log, "", emptyList())
        assertTrue(log.attachPred(p, PredEvent(5, 0f, listOf(null, PredSlot(1, null), null))))
        assertTrue(log.attachPred(p, PredEvent(1, 85f, listOf(PredSlot(2, -0.75f), PredSlot(2, 0f), PredSlot(0, -1.5f)))))
        assertTrue(log.tapPred(p, 1) && log.hasPred(p))
        log.finish(p, outcome)
        val text = CollectCodec.toText(CollectData(StatsStore(), TimingLog { 20779L }, log), mapOf("app_version" to "t"))
        assertTrue(text.contains("\"model_ctx\"") && text.contains("\"pred\""))
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(text, CollectCodec.toText(back, mapOf("app_version" to "t")))
        val ev = back.tuning.ring.toList()
        assertEquals(listOf(2, 1).sorted(), ev[0].ctx.map { it.kind }.sorted())
        val shadow = ev[0].ctx.first { it.kind == 1 }
        assertEquals(listOf(4, 5, 2, 6, 5), listOf(shadow.tokens, shadow.words, shadow.warmth, shadow.fieldPos, shadow.sentencePos))
        assertNull(ev[0].pred)
        val pred = assertNotNull(ev[1].pred)
        assertEquals(listOf(1, 85f, 1), listOf(pred.arrival, pred.ms, pred.tappedSlot))
        assertEquals(listOf(2 to -0.75f, 2 to 0f, 0 to -1.5f), pred.slots.map { it!!.source to it.score })
        assertTrue(Regex("[A-Za-z]{3,}").findAll(text.substringAfter("\"events\"").substringBefore("\"timing\"")).none { it.value !in setOf("null", "true", "false") },
            "the event rows hold no words")
    }

    @Test fun eventsOfAnOlderSchemaLoadWithoutContextOrPrediction() {
        val log = TuningLog { 20779L }
        val id = open(log, "x", listOf("x")); log.finish(id, outcome)
        val text = CollectCodec.toText(CollectData(StatsStore(), TimingLog { 20779L }, log), mapOf("app_version" to "t"))
        // an event row of schema 13 ends after the decoder element: cut the two new elements and the schema number
        val old = text.replaceFirst("\"schema\":14", "\"schema\":13").replace(",[],null,0,null]", "]")   // (schema 23 added ref and taught after pred)
        assertTrue(old != text)
        val back = CollectCodec.fromText(old, { 20779L }).tuning.ring.toList().single()
        assertTrue(back.ctx.isEmpty() && back.pred == null)
    }

    @Test fun anEventWithAPredictionRecordIsKeptNotDropped() {
        val log = TuningLog { 20779L }
        val id = open(log, "", emptyList())
        assertTrue(!log.hasPred(id))
        log.attachPred(id, PredEvent(3, 300f, listOf(null, null, null)))
        assertTrue(log.hasPred(id))
        assertTrue(log.attachCtx(id, ModelCtx(4, 2, 3, 0, 3, 3)))
        log.finish(id, outcome)
        assertEquals(1, log.ring.size())
        assertEquals(3, log.ring.toList().single().pred!!.arrival)
    }
}
