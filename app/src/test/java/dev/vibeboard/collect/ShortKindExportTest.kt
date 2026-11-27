// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Schema 24: decoder.short_kind (the typed string's short-word class, rule version 8) survives the export; segment and short_kind are named. */
class ShortKindExportTest {
    private fun eventWith(log: TuningLog, kind: Int) {
        val id = log.begin(0, 1, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "u", listOf("u"))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 1, false, listOf(DecoderCandidate(-1f, -9f, 1, 1, true), DecoderCandidate(-3f, -4f, 1, 1, false)))
            .also { it.shortKind = kind }, listOf("u", "i"))
        log.setCommitted(id, "u")
        log.finish(id, TuningOutcome(-2, CommitKind.SPACE, false), "u")
    }

    @Test fun theShortKindSurvivesTheExportAndTheFieldsAreNamed() {
        val log = TuningLog { 20779L }
        eventWith(log, 3); eventWith(log, 0)
        val d = CollectData(StatsStore(), TimingLog { 20779L }, log)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(listOf(3, 0), back.tuning.ring.toList().map { it.decoder!!.shortKind })
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
        val f = CollectCodec.DECODER_FIELDS
        assertEquals(listOf("segment", "short_kind", "build", "model_marker", "dual", "fix"), f.takeLast(6))
        assertTrue(text.contains("\"schema\":${CollectCodec.SCHEMA}"))
    }
}
