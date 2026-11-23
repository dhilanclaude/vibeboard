// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The right-context check of the previous word in the word event (schema 19): what the user finally kept is the label; export round trip; correction log. */
class PrevLogTest {
    private class Captured : CorrSink { val words = ArrayList<CorrWord>(); override fun word(w: CorrWord) { words.add(w) } }

    /** an event of the typed and committed word "form" with decoder candidates form (literal) and farm, checked: best alternative "from", set from / farm */
    private fun event(log: TuningLog, final: String?, would: Int = 1): Long {
        val id = log.begin(0, 4, listOf(TuningCandidate(0, 0, 0, 4, 0, true)), "form", listOf("form"))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 4, false, listOf(DecoderCandidate(-1f, -9f, 4, 1, true), DecoderCandidate(-3f, -11f, 4, 1, false))), listOf("form", "farm"))
        log.setCommitted(id, "form")
        val input = assertNotNull(log.prevInput(id))
        assertEquals("form", input.committed)
        assertEquals(listOf("form", "farm"), input.cands.map { it.text })
        assertEquals(-1.0, input.committedTouch!!, 0.0)
        assertTrue(log.setPrev(id, PrevLog(2, version = 1)))
        assertNull(log.prevInput(id), "checked once only")
        assertTrue(log.updatePrev(id) { it.alts = 2; it.altStrings = listOf("from", "farm") })
        assertTrue(log.updatePrev(id) { it.status = 1; it.leadLeft = -1f; it.leadRight = 9.5f; it.score = 1.25f; it.source = 2; it.would = would; it.best = "from" })
        log.finish(id, TuningOutcome(-2, CommitKind.SPACE, false), final)
        assertFalse(log.updatePrev(id) { it.status = 9 }, "closed: nothing attaches any more")
        return id
    }

    private fun finalIs(final: String?): Int { val log = TuningLog { 20779L }; event(log, final); return log.ring.toList().last().decoder!!.prev!!.finalIs }

    @Test fun whatTheUserKeptIsComparedWithTheCommittedWordAndTheAlternatives() {
        assertEquals(0, finalIs("form"), "kept the committed word")
        assertEquals(1, finalIs("From"), "fixed to the best alternative (case does not matter)")
        assertEquals(2, finalIs("farm"), "fixed to another alternative of the set")
        assertEquals(3, finalIs("forms"), "fixed to something outside the set")
        assertEquals(-1, finalIs(null), "not known")
    }

    @Test fun theCheckSurvivesTheExportAndTheStringsDoNot() {
        val log = TuningLog { 20779L }
        event(log, "from")
        val d = CollectData(StatsStore(), TimingLog { 20779L }, log)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        assertFalse("from" in text.substringAfter("\"tuning\""), "no text of the word in the export")
        val back = CollectCodec.fromText(text, { 20779L })
        val p = back.tuning.ring.toList().first().decoder!!.prev!!
        assertEquals(listOf(1, 2, 2, 1, 1, 1), listOf(p.status, p.alts, p.source, p.would, p.finalIs, p.version))
        assertEquals(-1f, p.leadLeft); assertEquals(9.5f, p.leadRight); assertNull(p.touchLead); assertEquals(1.25f, p.score)
        assertNull(p.best, "memory only")
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
        assertEquals("prev_check", CollectCodec.DECODER_FIELDS[CollectCodec.DECODER_FIELDS.indexOf("rule_version") + 1], "named right after rule_version, in the order written")
    }

    @Test fun aProposedRevisionIsInTheCorrectionLogEntryAndANotProposedOneIsNot() {
        val c = Captured()
        val log = TuningLog { 20779L }.also { it.corrSink = c }
        event(log, "form", would = 1)
        val e = assertNotNull(CorrEntries.build(c.words.last(), 1_700_000_000_000L, 62), "the proposal alone makes an entry")
        val pc = e["prev_check"] as JsonObject
        assertEquals("from", (pc["alt"] as JsonPrimitive).content)
        assertTrue("prev-check" in e["why"].toString())
        event(log, "form", would = 0)
        assertNull(CorrEntries.build(c.words.last(), 1_700_000_000_000L, 62), "nobody wanted a change: no entry")
    }
}
