// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.decode.EditClass
import dev.vibeboard.engine.decode.Hypothesis
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schema 41: the decoder row's `fix` element survives the export, holds numbers only, and nothing is recorded in a private field. All text here is synthetic. */
class FixExportTest {
    @AfterTest fun open() { Keep.resetForTest() }

    private fun h(text: String, score: Double, lit: Boolean = false) = Hypothesis(text, 0.0, 0.0, score, lit, 1)

    private fun event(log: TuningLog, typed: String, committed: String, final: String, outcome: TuningOutcome, how: Int) {
        val id = log.begin(0, typed.length, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), typed, listOf(typed))
        val ranked = listOf(h(final, -9.0), h(committed, -9.5), h(typed, -10.0, lit = true))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 3, false, listOf(DecoderCandidate(0f, -9f, 3, 1, true), DecoderCandidate(-1f, -6f, 3, 1, false))), listOf(typed, committed))
        log.attachFixSnap(id, FixSnap(ranked, 1, EditClass.QWERTY, 1, 4, 1, 2))
        log.setCommitted(id, committed)
        log.finish(id, outcome, final, how)
    }

    @Test fun theElementSurvivesTheExportAndHoldsNoText() {
        val log = TuningLog { 20779L }
        log.fixDict = { 2 }
        event(log, "zorpl", "zorpl", "zorpx", TuningOutcome(0, CommitKind.SPACE, false, fixedLater = true), CorrHow.RETYPED)       // fixed by hand (l and x are both on the bottom rows: far)
        event(log, "qwrty", "qwerty", "qwrty", TuningOutcome(1, CommitKind.SPACE, true, undone = true), CorrHow.AUTO)              // a restored correction
        event(log, "plain", "plain", "plain", TuningOutcome(0, CommitKind.SPACE, false), CorrHow.AUTO)                              // untouched
        val d = CollectData(StatsStore(), TimingLog { 20779L }, log)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        assertTrue("\"fix\"" in text.substringAfter("\"decoder_fields\"").substringBefore("]"), "named in decoder_fields")
        for (w in listOf("zorpl", "zorpx", "qwrty", "qwerty")) assertFalse(w in text, "no text of the word: $w")
        val back = CollectCodec.fromText(text, { 20779L })
        val l = back.tuning.ring.toList().map { it.decoder!!.fix }
        assertEquals(3, l.size)
        val a = l[0]!!
        assertEquals(FixLook.RETYPED, a.how); assertEquals(0, a.rank); assertEquals(0.5f, a.lead); assertEquals(EditClass.FAR, a.cls); assertEquals(EditClass.SAME, a.corrCls)
        assertEquals(2, a.dict); assertEquals(5, a.len); assertEquals(listOf(1, 4, 1), listOf(a.typedStatus, a.typedUses, a.typedFixes)); assertEquals(2, a.posture)
        val b = l[1]!!
        assertEquals(FixLook.RESTORED, b.how); assertEquals(0, b.rank); assertEquals(EditClass.SAME, b.cls); assertEquals(EditClass.DELETION, b.corrCls, "the decoder added a letter")
        assertNull(l[2])
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
    }

    @Test fun nothingIsRecordedInAPrivateField() {
        Keep.setPrivate(true)
        val log = TuningLog { 20779L }
        val id = log.begin(0, 3, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "cst", listOf("cst"))
        assertEquals(0L, id, "no event is opened in a private field")
        assertFalse(log.attachFixSnap(id, FixSnap(emptyList(), -1, EditClass.QWERTY, 0, 0, 0, 0)))
        assertEquals(0, log.ring.toList().size)
    }

    @Test fun anOlderDocumentWithoutTheFieldReadsAsNull() {
        val log = TuningLog { 20779L }
        val id = log.begin(0, 1, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "cst", listOf("cst"))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 3, false, listOf(DecoderCandidate(0f, -9f, 3, 1, true))), listOf("cst"))
        log.finish(id, TuningOutcome(0, CommitKind.SPACE, false), "cst")
        val text = CollectCodec.toText(CollectData(StatsStore(), TimingLog { 20779L }, log), mapOf("app_version" to "0.1.0"))
        assertNull(CollectCodec.fromText(text, { 20779L }).tuning.ring.toList().single().decoder!!.fix)
    }
}
