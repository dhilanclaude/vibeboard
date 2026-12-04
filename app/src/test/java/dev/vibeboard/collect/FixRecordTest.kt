// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.decode.EditClass
import dev.vibeboard.engine.decode.Hypothesis
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schema 52: the decision record of the fix element (score gaps, dictionary bits, frequency-rank bands, time band, the final word's scores) and the tap ledger's numbers in it. All text here is synthetic. */
class FixRecordTest {
    private val counts = LinkedHashMap<String, Int>()
    private var now = 10_000L
    private var composing = 0

    @BeforeTest fun setUp() {
        TapLedger.resetForTest(); counts.clear(); now = 10_000L; composing = 0
        TapLedger.sink = { n -> counts[n] = (counts[n] ?: 0) + 1 }
        TapLedger.clock = { now }
        TapLedger.position = { composing }
        TapLedger.allowed = { true }
    }
    @AfterTest fun tearDown() { TapLedger.resetForTest(); Keep.resetForTest() }

    private fun h(text: String, score: Double, lit: Boolean = false, touch: Double = -3.0, lm: Double = -5.0, user: Boolean = false) =
        Hypothesis(text, touch, lm, score, lit, 1, userWord = user)
    // the decoder's full ranking, best first: cat, cut, cst (the typed string), cast
    private val ranked = listOf(h("cat", -9.0), h("cut", -9.5), h("cst", -10.0, lit = true, user = true), h("cast", -12.0, touch = -4.5, lm = -7.6))
    private fun snap(output: Int) = FixSnap(ranked, output, EditClass.QWERTY, 1, 3, 0, 4)
    private val dict: (String) -> Int = { when (it) { "cat" -> 3; "cut" -> 1; "cst" -> 0; else -> 0 } }
    private val fixed = TuningOutcome(0, CommitKind.SPACE, false, fixedLater = true)
    private val rank: (String) -> Int = { when (it) { "cat" -> 120; "cut" -> 700; "cast" -> 5000; else -> -1 } }

    @Test fun theDecisionRecordHoldsGapsDictionaryBandsAndTheFinalWordsScores() {
        val f = FixLook.fill("cst", "cst", "cast", fixed, CorrHow.RETYPED, snap(output = 2), null, dict, FixExtra(4_200L, null, rank))!!
        assertEquals(3, f.rank); assertEquals(-2.0f, f.lead, "the final word trailed the typed string, which was the output")
        assertEquals(-3.0f, f.gapTop, "cast (-12) against the best, cat (-9)"); assertEquals(-2.0f, f.gapTyped, "against the typed string cst (-10)")
        assertEquals(2, f.typedDict, "the decoder had the typed string as a user word"); assertEquals(0, f.dict)
        assertEquals(FixLook.bandOfRank(5000), f.finalBand); assertEquals(-1, f.typedBand, "the typed string is no lexicon word")
        assertEquals(4, f.timeBand, "4.2 s: 1 + floor(log2(8.4))")
        assertEquals(-4.5f, f.finalTouch); assertEquals(-7.5f, f.finalLm, "0.25 steps")
        assertEquals(listOf(-1, -1, -1, -1), listOf(f.lostIn, f.lostPos, f.lostLetter, f.lostReason), "no ledger window known")
    }

    @Test fun aFinalWordThatWasNotACandidateHasNoScores() {
        val f = FixLook.fill("cst", "cst", "cart", fixed, CorrHow.RETYPED, snap(output = 2), null, dict, FixExtra(900L, emptyList(), rank))!!
        assertEquals(-1, f.rank); assertNull(f.gapTop); assertNull(f.gapTyped); assertNull(f.finalTouch); assertNull(f.finalLm)
        assertEquals(-1, f.finalBand, "not in the lexicon"); assertEquals(1, f.timeBand)
        assertEquals(listOf(0, -1, -1, 0), listOf(f.lostIn, f.lostPos, f.lostLetter, f.lostReason), "a ledger window with nothing lost; not a single inserted letter")
    }

    @Test fun withoutTheExtrasTheNewNumbersAreUnknownAndTheOldOnesUnchanged() {
        val f = FixLook.fill("cst", "cst", "cat", fixed, CorrHow.RETYPED, snap(output = 2), null, dict)!!
        assertEquals(0, f.rank); assertEquals(1.0f, f.lead); assertEquals(3, f.dict)
        assertEquals(1.0f, f.gapTyped); assertEquals(0.0f, f.gapTop, "the final word was the best candidate")
        assertEquals(listOf(-1, -1, -1), listOf(f.finalBand, f.typedBand, f.timeBand))
    }

    @Test fun bandsAndTimeBands() {
        assertEquals(-1, FixLook.bandOfRank(-1)); assertEquals(0, FixLook.bandOfRank(0)); assertEquals(4, FixLook.bandOfRank(1)); assertEquals(40, FixLook.bandOfRank(1000))
        assertTrue(FixLook.bandOfRank(130_000) in 67..69)
        for (r in listOf(1, 10, 99, 1000, 5000, 100000)) assertTrue(FixLook.bandOfRank(r) < FixLook.bandOfRank(r + r / 4 + 1), "monotonic at $r")
        assertEquals(-1, FixLook.timeBandOf(-1)); assertEquals(0, FixLook.timeBandOf(0)); assertEquals(0, FixLook.timeBandOf(499)); assertEquals(1, FixLook.timeBandOf(500)); assertEquals(1, FixLook.timeBandOf(999))
        assertEquals(2, FixLook.timeBandOf(1000)); assertEquals(3, FixLook.timeBandOf(2000)); assertEquals(14, FixLook.timeBandOf(10_000_000L))
    }

    // the ledger's numbers travel through a real event: a touch lost at the position of the missing letter
    private fun ledgerEvent(log: TuningLog, lostLetter: Char?, lostAt: Int) {
        now = 20_000L; val p = TapLedger.enter(0); TapLedger.down(0, false); TapLedger.output(' '.code, false); TapLedger.leave(p); TapLedger.end(0, 0)   // the word before ended: window starts here
        val id = log.begin(0, 3, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "cts", listOf("cts"))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 3, false, listOf(DecoderCandidate(0f, -9f, 3, 1, true))), listOf("cts"))
        log.attachFixSnap(id, FixSnap(listOf(h("cats", -9.0), h("cts", -10.0, lit = true)), 1, EditClass.QWERTY, 1, 3, 0, 0))
        if (lostLetter != null) { now = 20_300L; composing = lostAt; TapLedger.down(1, false); TapLedger.downKey(1, lostLetter.code); TapLedger.end(1, TapLedger.NOISE) }
        now = 20_800L
        log.setCommitted(id, "cts")
        now = 26_000L
        log.finish(id, TuningOutcome(0, CommitKind.SPACE, false, fixedLater = true), "cats", CorrHow.RETYPED)
    }

    @Test fun aLostTouchAtTheMissingLettersPositionIsInTheRecordAndCounted() {
        val log = TuningLog { 20779L }
        log.fixDict = { 1 }; log.fixRank = { -1 }
        ledgerEvent(log, 'a', 1)
        val f = log.ring.toList().single().decoder!!.fix!!
        assertEquals(listOf(1, 1, 1, TapLedger.NOISE + 1), listOf(f.lostIn, f.lostPos, f.lostLetter, f.lostReason))
        assertEquals(4, f.timeBand, "5.2 s from the commit: 1 + floor(log2(10.4))")
        assertEquals(1, counts["ledger.words"]); assertEquals(1, counts["ledger.words.lost_in_word"])
        assertEquals(1, counts["ledger.fix.missing"]); assertEquals(1, counts["ledger.fix.missing.lost_in_word"]); assertEquals(1, counts["ledger.fix.missing.lost_near"]); assertEquals(1, counts["ledger.fix.missing.lost_same_letter"])
    }

    @Test fun noLostTouchMeansTheFingerMissedItAndIsCountedSo() {
        val log = TuningLog { 20779L }
        log.fixDict = { 1 }; log.fixRank = { -1 }
        ledgerEvent(log, null, 0)
        val f = log.ring.toList().single().decoder!!.fix!!
        assertEquals(listOf(0, 0, 0, 0), listOf(f.lostIn, f.lostPos, f.lostLetter, f.lostReason))
        assertEquals(1, counts["ledger.fix.missing"]); assertNull(counts["ledger.fix.missing.lost_in_word"]); assertNull(counts["ledger.fix.missing.lost_near"])
    }

    @Test fun aLostTouchBeforeTheWordsWindowIsNotTheWords() {
        val log = TuningLog { 20779L }
        log.fixDict = { 1 }; log.fixRank = { -1 }
        now = 15_000L; composing = 1; TapLedger.down(1, false); TapLedger.downKey(1, 'a'.code); TapLedger.end(1, TapLedger.NOISE)   // lost during the word before
        ledgerEvent(log, null, 0)
        assertEquals(0, log.ring.toList().single().decoder!!.fix!!.lostIn)
    }

    @Test fun nothingIsRecordedForAWordWithoutACommitTime() {
        val log = TuningLog { 20779L }
        val id = log.begin(0, 3, listOf(TuningCandidate(0, 0, 0, 1, 0, true)), "cts", listOf("cts"))
        log.attachDecoder(id, DecoderEvent(0.2f, 10, false, 3, false, listOf(DecoderCandidate(0f, -9f, 3, 1, true))), listOf("cts"))
        log.attachFixSnap(id, FixSnap(listOf(h("cats", -9.0), h("cts", -10.0, lit = true)), 1, EditClass.QWERTY, 1, 3, 0, 0))
        now = 0L   // a clock that has no reading: the commit time is unknown
        log.setCommitted(id, "cts")
        log.finish(id, TuningOutcome(0, CommitKind.SPACE, false, fixedLater = true), "cats", CorrHow.RETYPED)
        val f = log.ring.toList().single().decoder!!.fix!!
        assertEquals(-1, f.timeBand); assertEquals(-1, f.lostIn)
        assertNull(counts["ledger.words"])
    }

    @Test fun theNewNumbersSurviveTheExportHoldNoTextAndAnOlderRecordReadsAsUnknown() {
        val log = TuningLog { 20779L }
        log.fixDict = { 2 }; log.fixRank = { 777 }
        ledgerEvent(log, 'a', 1)
        val d = CollectData(StatsStore(), TimingLog { 20779L }, log)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        assertFalse("cats" in text, "no text of the word")
        val back = CollectCodec.fromText(text, { 20779L })
        val a = back.tuning.ring.toList().single().decoder!!.fix!!
        val o = log.ring.toList().single().decoder!!.fix!!
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
        assertEquals(listOf(o.gapTop, o.gapTyped, o.finalTouch, o.finalLm), listOf(a.gapTop, a.gapTyped, a.finalTouch, a.finalLm))
        assertEquals(listOf(o.typedDict, o.finalBand, o.typedBand, o.timeBand, o.lostIn, o.lostPos, o.lostLetter, o.lostReason), listOf(a.typedDict, a.finalBand, a.typedBand, a.timeBand, a.lostIn, a.lostPos, a.lostLetter, a.lostReason))
        assertEquals(FixLook.bandOfRank(777), a.finalBand); assertEquals(FixLook.bandOfRank(777), a.typedBand, "the same stub for both words")
        // a record of an older export: thirteen numbers
        val i = text.indexOf("[3,0,1.0,") // the element: how = 3 (retyped), rank 0, lead 1.0
        assertTrue(i > 0)
        val end = text.indexOf("]", i)
        val thirteen = text.substring(i, end).split(",").take(13).joinToString(",") + "]"
        val olderText = text.substring(0, i) + thirteen + text.substring(end + 1)
        val older = CollectCodec.fromText(olderText, { 20779L }).tuning.ring.toList().single().decoder!!.fix!!
        assertEquals(a.rank, older.rank); assertNull(older.gapTop); assertNull(older.finalLm); assertEquals(-1, older.typedDict); assertEquals(-1, older.lostIn)
    }

    @Test fun theExportGrowsByAboutFortyBytesPerRecordedFix() {
        val a = TuningLog { 20779L }; val b = TuningLog { 20779L }
        a.fixDict = { 1 }; a.fixRank = { 777 }; b.fixDict = { 1 }; b.fixRank = { 777 }
        ledgerEvent(a, 'a', 1); ledgerEvent(b, 'a', 1)
        val text = CollectCodec.toText(CollectData(StatsStore(), TimingLog { 20779L }, a), mapOf("app_version" to "0.1.0"))
        val i = text.indexOf("[3,0,1.0,"); val j = text.indexOf("]", i)
        val full = text.substring(i, j + 1)
        val thirteen = full.split(",").take(13).joinToString(",") + "]"
        println("FIX RECORD SIZE: new ${full.length} bytes, old ${thirteen.length} bytes, growth ${full.length - thirteen.length} bytes: $full")
        assertTrue(full.length - thirteen.length in 20..140, "growth ${full.length - thirteen.length}")
    }
}
