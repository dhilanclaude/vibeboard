// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.llm.LlmRuntime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Schema 28: which build and which model wrote a record, as numbers (decoder.build, decoder.model_marker, kt_vc / kt_why / kt_cause of a sampled tap,
 * counters prior.b<versionCode>.*, prior.ws.cause.*, prior.ws.why.*).
 */
class BuildMarkExportTest {
    @AfterTest fun reset() { BuildMark.versionCodeForTest = null; BuildMark.modelMarkerForTest = null }

    @Test fun theModelMarkerIsTheFirstEightHexDigitsOrZero() {
        assertEquals(0xDEADBEEFL, LlmRuntime.markerOf("deadbeef0123456789"))
        assertEquals(0x00000001L, LlmRuntime.markerOf("00000001ffff"))
        assertEquals(0L, LlmRuntime.markerOf(null))
        assertEquals(0L, LlmRuntime.markerOf("zz"))
        assertEquals(0L, LlmRuntime.markerOf(""))
    }

    @Test fun theBuildAndTheModelSurviveTheExport() {
        val log = TuningLog { 20779L }
        for ((vc, marker) in listOf(121 to 0xDEADBEEFL, 122 to 0L)) {
            val id = log.begin(0, 1, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "u", listOf("u"))
            log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 1, false, listOf(DecoderCandidate(-1f, -9f, 1, 1, true), DecoderCandidate(-3f, -4f, 1, 1, false)))
                .also { it.build = vc; it.modelMarker = marker }, listOf("u", "i"))
            log.setCommitted(id, "u")
            log.finish(id, TuningOutcome(-2, CommitKind.SPACE, false), "u")
        }
        val d = CollectData(StatsStore(), TimingLog { 20779L }, log)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(listOf(121, 122), back.tuning.ring.toList().map { it.decoder!!.build })
        assertEquals(listOf(0xDEADBEEFL, 0L), back.tuning.ring.toList().map { it.decoder!!.modelMarker })
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
        assertTrue("\"build\",\"model_marker\",\"dual\",\"fix\"]" in text.replace(" ", ""), "the fields are named")
    }

    @Test fun aSampledTapCarriesTheVersionCodeTheReasonAndTheCause() {
        BuildMark.versionCodeForTest = 133
        val t = TestKb.tap('h'.code, 1000)
        t.priorState = KeyPriors.NOT_READY; t.priorWhy = KeyPriors.WHY_NO_TAPS; t.priorWordStart = true; t.priorCause = KeyPriors.CAUSE_PICK
        val e = TapTerms.of(t, 'h'.code)
        val f = TapTerms.FIELDS
        assertEquals(133, e.v[f.indexOf("kt_vc")])
        assertEquals(KeyPriors.WHY_NO_TAPS, e.v[f.indexOf("kt_why")])
        assertEquals(KeyPriors.CAUSE_PICK, e.v[f.indexOf("kt_cause")])
        val mid = TestKb.tap('e'.code, 1100); mid.priorState = KeyPriors.READY_SAME
        assertEquals(-1, TapTerms.of(mid, 'e'.code).v[f.indexOf("kt_cause")], "not a word start")
        assertEquals(0, TapTerms.of(mid, 'e'.code).v[f.indexOf("kt_why")])
    }

    @Test fun theFirstPressInAReopenedWordIsCountedApartWithTheModelTable() {
        val counts = HashMap<String, Int>()
        val w = PriorWatch { _, name -> counts.merge(name, 1, Int::plus) }
        BuildMark.versionCodeForTest = 121
        fun tap(st: Int, model: Int) = TestKb.tap('a'.code, 0).also {
            it.priorState = st; it.priorModel = model; it.priorResumed = true; it.priorCause = KeyPriors.CAUSE_MOVED
            if (st == KeyPriors.NOT_READY) it.priorWhy = KeyPriors.WHY_MOVED
        }
        w.onTap(tap(KeyPriors.READY_SAME, 2), 1); w.onTap(tap(KeyPriors.READY_SAME, 1), 1); w.onTap(tap(KeyPriors.NOT_READY, 1), 1)
        assertEquals(3, counts["prior.resumed"]); assertEquals(1, counts["prior.resumed_model"]); assertEquals(3, counts["prior.b121.resumed"]); assertEquals(1, counts["prior.b121.resumed_model"])
        assertEquals(null, counts["prior.model_first"], "not counted with the word starts"); assertEquals(null, counts["prior.wordstart"])
        assertEquals(3, counts["prior.touches"]); assertEquals(2, counts["prior.ready"]); assertEquals(1, counts["prior.why.moved"])
    }

    @Test fun theCountersAreSplitByBuildAndByCause() {
        val counts = HashMap<String, Int>()
        val w = PriorWatch { _, name -> counts.merge(name, 1, Int::plus) }
        fun tap(st: Int, why: Int = 0, ws: Boolean = false, cause: Int = 0, model: Int = 0) =
            TestKb.tap('a'.code, 0).also { it.priorState = st; it.priorWhy = why; it.priorWordStart = ws; it.priorCause = cause; it.priorModel = model }
        BuildMark.versionCodeForTest = 121
        w.onTap(tap(KeyPriors.READY_SAME, ws = true, cause = KeyPriors.CAUSE_SPACE, model = 2), 1)
        w.onTap(tap(KeyPriors.NOT_READY, KeyPriors.WHY_NO_TAPS, ws = true, cause = KeyPriors.CAUSE_PUNCT, model = 1), 1)
        w.onTap(tap(KeyPriors.READY_SAME), 1)
        BuildMark.versionCodeForTest = 122
        w.onTap(tap(KeyPriors.READY_SAME, ws = true, cause = KeyPriors.CAUSE_SPACE), 1)
        assertEquals(3, counts["prior.b121.touches"]); assertEquals(2, counts["prior.b121.ready"])
        assertEquals(2, counts["prior.b121.wordstart"]); assertEquals(1, counts["prior.b121.wordstart_ready"])
        assertEquals(1, counts["prior.b121.model_first_ready"]); assertEquals(2, counts["prior.b121.model_first"])
        assertEquals(1, counts["prior.b122.touches"]); assertEquals(1, counts["prior.b122.wordstart_ready"])
        assertEquals(4, counts["prior.touches"]); assertEquals(3, counts["prior.ready"]); assertEquals(3, counts["prior.wordstart"])
        assertEquals(2, counts["prior.ws.cause.space"]); assertEquals(2, counts["prior.ws.cause.space_ready"])
        assertEquals(1, counts["prior.ws.cause.punct"]); assertEquals(null, counts["prior.ws.cause.punct_ready"])
        assertEquals(1, counts["prior.ws.why.no_taps"]); assertEquals(1, counts["prior.why.no_taps"])
    }
}
