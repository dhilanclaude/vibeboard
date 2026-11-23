// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The review screen's pure part: entries with their marks, who gave the final word, the summary, the corrected outcome and the file export. Synthetic text. */
class CorrReviewTest {
    /** an entry line as CorrEntries writes it (format 2) */
    private fun entry(ref: Int, typed: String, hb: String?, dec: String?, decM: String?, committed: String?, kept: String?, how: String = "kept",
                      prev: List<String> = listOf("so"), cands: List<String> = emptyList(), lit: Int = 5, pos: String = "mid", live: String = "heliboard"): String {
        val c = cands.mapIndexed { i, w -> "{\"w\":\"$w\",\"i\":$i,\"touch\":0.0,\"lm\":0.0,\"model\":null}" }.joinToString(",")
        fun s(x: String?) = if (x == null) "null" else "\"$x\""
        return "{\"v\":2,\"t\":\"2026-01-02T03:04Z\",\"app\":1,\"ref\":$ref,\"typed\":\"$typed\",\"pos\":\"$pos\",\"prev\":[${prev.joinToString(",") { "\"$it\"" }}]," +
            "\"heliboard\":{\"out\":${s(hb)},\"typed_valid\":false,\"typed_user_only\":null}," +
            "\"decoder\":{\"out\":${s(dec)},\"decided\":true,\"rule\":3,\"lm\":\"ngram\",\"lit\":$lit,\"cands\":[$c]}," +
            "\"model\":null,\"decoder_model\":${s(decM)},\"live\":\"$live\",\"committed\":${s(committed)},\"kept\":${s(kept)},\"how\":\"$how\",\"why\":[\"heliboard\"]}"
    }

    private val a = entry(11, "ttyping", "typing", "typing", "typing", "typing", "typing", how = "picked", prev = listOf("sitting", "there"), cands = listOf("typing", "tying"))
    private val b = entry(12, "tge", "the", "tge", null, "the", "the", cands = listOf("the", "toe"), lit = 2)
    private val c = entry(13, "hiw", "how", "his", "his", "how", "how", cands = listOf("his", "how", "hit"), lit = 3)

    @Test fun rowsParseTheNewFieldsAndAFormat1EntryStillReads() {
        val r = CorrRow.parse(a)!!
        assertEquals(11, r.ref); assertEquals("r11", r.key); assertEquals("mid", r.pos); assertFalse(r.startOfSentence)
        assertEquals(listOf("typing" to 0, "tying" to 1), r.cands); assertEquals(5, r.lit); assertTrue(r.decoderRan); assertTrue(r.corrected)
        val old = CorrRow.parse("{\"v\":1,\"t\":\"2026-01-02T03:04Z\",\"typed\":\"wierd\",\"prev\":[],\"heliboard\":{\"out\":\"weird\"},\"decoder\":null," +
            "\"decoder_model\":null,\"live\":\"heliboard\",\"committed\":\"weird\",\"kept\":\"weird\",\"how\":\"kept\"}")!!
        assertEquals(0, old.ref); assertEquals("t|2026-01-02T03:04Z|wierd|", old.key); assertTrue(old.startOfSentence, "nothing before it: a message start")
        assertFalse(old.decoderRan); assertEquals("weird", old.dec, "the decoder defers to the keyboard"); assertEquals("weird", old.decM)
    }

    @Test fun theLatestMarkOfAnEntryHoldsAndMarksAreNotRows() {
        val m1 = CorrMark("r12", wrong = true).toJson()
        val m2 = CorrMark("r12", wrong = true, label = TaughtOutcome.SHOULD, final = "toe").toJson()
        val items = CorrReview.items(listOf(a, b, m1, c, m2))
        assertEquals(listOf("hiw", "tge", "ttyping"), items.map { it.row.typed }, "newest first, marks are not entries")
        val ib = items[1]
        assertTrue(ib.taught); assertEquals("toe", ib.finalWord); assertTrue(ib.mark!!.wrong)
        assertNull(items[0].mark); assertEquals("how", items[0].finalWord)
        assertEquals(3, CorrReview.entryCount(listOf(a, b, m1, c, m2)))
        // an undo is a newer mark with nothing in it
        val undone = CorrReview.items(listOf(a, b, m1, c, m2, CorrMark("r12").toJson()))[1]
        assertFalse(undone.taught); assertEquals("the", undone.finalWord)
    }

    @Test fun whoGaveTheFinalWordAndTheSummary() {
        val items = CorrReview.items(listOf(a, b, c))
        val ic = items[0]          // hiw: HeliBoard how (right), decoder his, + model his
        assertEquals(true, CorrReview.matches(ic, CorrReview.Who.HELIBOARD))
        assertEquals(false, CorrReview.matches(ic, CorrReview.Who.DECODER))
        assertEquals(false, CorrReview.matches(ic, CorrReview.Who.MODEL))
        val ib = items[1]          // tge: HeliBoard the (right), decoder keeps tge (wrong), model says nothing: as the decoder
        assertEquals(false, CorrReview.matches(ib, CorrReview.Who.MODEL))
        val s = CorrReview.summary(items)
        assertEquals(3, s.entries); assertEquals(3, s.judged); assertEquals(0, s.taught)
        assertContentEquals(intArrayOf(3, 1, 1), s.matched)
        assertContentEquals(intArrayOf(2, 0, 0), s.alone, "HeliBoard alone for tge and hiw")
        // taught: hiw should have been "his": now the decoder and the model were right and HeliBoard alone wrong
        val taught = CorrReview.items(listOf(a, b, c, CorrMark("r13", label = TaughtOutcome.SHOULD, final = "his").toJson()))
        val s2 = CorrReview.summary(taught)
        assertContentEquals(intArrayOf(2, 2, 2), s2.matched); assertContentEquals(intArrayOf(1, 0, 0), s2.alone); assertEquals(1, s2.taught)
    }

    @Test fun theCorrectedOutcomeIsNumbersOnly() {
        val rb = CorrRow.parse(b)!!; val rc = CorrRow.parse(c)!!
        assertNull(CorrReview.taughtOutcome(rb, null)); assertNull(CorrReview.taughtOutcome(rb, CorrMark("r12")))
        assertContentEquals(intArrayOf(TaughtOutcome.NONE, -1, -1, -2, 1), CorrReview.taughtOutcome(rb, CorrMark("r12", wrong = true)))
        assertContentEquals(intArrayOf(TaughtOutcome.KEEP, 1, 0, 2, 1), CorrReview.taughtOutcome(rb, CorrMark("r12", wrong = true, label = TaughtOutcome.KEEP, final = "tge")),
            "kept as typed: the literal's index")
        assertContentEquals(intArrayOf(TaughtOutcome.SHOULD, 0, 0, 0, 0), CorrReview.taughtOutcome(rc, CorrMark("r13", label = TaughtOutcome.SHOULD, final = "His")))
        assertContentEquals(intArrayOf(TaughtOutcome.SHOULD, 0, 0, -1, 0), CorrReview.taughtOutcome(rc, CorrMark("r13", label = TaughtOutcome.SHOULD, final = "hoe")))
        assertContentEquals(intArrayOf(TaughtOutcome.RIGHT, 0, 1, 1, 0), CorrReview.taughtOutcome(rc, CorrMark("r13", label = TaughtOutcome.RIGHT, final = "how")))
    }

    @Test fun theOneTapChoicesLeaveOutTheTypedString() {
        val ib = CorrReview.items(listOf(b))[0]
        assertEquals(listOf("the", "toe"), CorrReview.choices(ib))
        val ic = CorrReview.items(listOf(c))[0]
        assertEquals(listOf("how", "his", "hit"), CorrReview.choices(ic))
    }

    @Test fun theFileExportCarriesTheTaughtWordAndFlagButNotTheMarks() {
        val lines = listOf(a, b, CorrMark("r12", wrong = true, label = TaughtOutcome.SHOULD, final = "toe").toJson(), c)
        val (out, taught) = CorrReview.exportLines(lines)
        assertEquals(3, out.size); assertEquals(1, taught)
        assertEquals(a, out[0]); assertEquals(c, out[2])
        val o = Json.parseToJsonElement(out[1]) as JsonObject
        val t = o["taught"] as JsonObject
        assertEquals("true", t["wrong"]!!.jsonPrimitive.content); assertEquals("should_have_been", t["label"]!!.jsonPrimitive.content)
        assertEquals("toe", t["final"]!!.jsonPrimitive.content)
        assertTrue(out.none { it.contains("\"mark\"") })
        assertTrue(CorrLog.exportHeader(3, 0, 0, taught).contains("\"taught_entries\":1"))
    }
}
