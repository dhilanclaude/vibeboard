// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bookkeeping of the shadow decoder's candidates in the tuning log, with fake inputs: flags, the final-word index, and the schema round trip. */
class DecoderLogTest {
    private fun hbCands(words: List<String>, typed: String) = words.map { TuningCandidate(0, 0, 0, it.length, 0, it == typed) }
    private fun dc(literal: Boolean = false, words: Int = 1) = DecoderCandidate(-3f, -9f, 5, words, literal)
    private val outcome = TuningOutcome(0, CommitKind.SPACE, false)

    private fun open(log: TuningLog, typed: String, hb: List<String>): Long = log.begin(0, typed.length, hbCands(hb, typed), typed, hb)

    @Test fun flagsAreComputedFromTheStringsAndTheStringsAreNotKept() {
        val log = TuningLog { 20779L }
        val id = open(log, "Hrllo", listOf("Hrllo", "hello", "Hello's"))
        val strings = listOf("hello", "hullo", "hrllo")
        assertTrue(log.attachDecoder(id, DecoderEvent(0.3f, 100000, true, 5, false, listOf(dc(), dc(), dc(literal = true))), strings))
        assertTrue(log.attachDecoderLm(id, 0, -4.5f)); assertTrue(log.attachDecoderLm(id, 2, null))
        log.setCommitted(id, "hello")
        log.finish(id, outcome, finalWord = "Hrllo")
        val d = log.ring.toList().single().decoder!!
        assertEquals(listOf(true, false, false), d.candidates.map { it.equalsCommitted })
        assertEquals(listOf(false, false, true), d.candidates.map { it.equalsTyped })
        assertEquals(listOf(1, -1, 0), d.candidates.map { it.hbIndex })          // "hello" is HeliBoard's candidate 1, "hrllo" its candidate 0 (case-insensitive)
        assertEquals(-4.5f, d.candidates[0].lmWholeWordLogprob); assertNull(d.candidates[2].lmWholeWordLogprob)
        assertEquals(2, d.finalIndex)                                            // the final word is the literal
        assertEquals(0, d.committedIsFinal); assertEquals(1, d.finalIsTyped)
        assertEquals(strings.size, d.candidates.size)
    }

    @Test fun finalWordInTheCandidatesWhenHeliBoardWasRight() {
        val log = TuningLog { 20779L }
        val id = open(log, "teh", listOf("teh", "the", "ten"))
        log.attachDecoder(id, DecoderEvent(0.2f, 1, false, 3, false, listOf(dc(), dc(literal = true))), listOf("the", "teh"))
        log.setCommitted(id, "the")
        log.finish(id, outcome, finalWord = "the")
        val d = log.ring.toList().single().decoder!!
        assertEquals(0, d.finalIndex); assertEquals(1, d.committedIsFinal); assertEquals(0, d.finalIsTyped)
    }

    @Test fun finalWordNotAmongTheCandidatesOrNotKnown() {
        val log = TuningLog { 20779L }
        val a = open(log, "xyz", listOf("xyz")); log.attachDecoder(a, DecoderEvent(0.2f, 1, false, 3, false, listOf(dc(literal = true))), listOf("xyz")); log.setCommitted(a, "xyz")
        log.finish(a, outcome, finalWord = "something else")
        val b = open(log, "xyz", listOf("xyz")); log.attachDecoder(b, DecoderEvent(0.2f, 1, false, 3, false, listOf(dc(literal = true))), listOf("xyz")); log.setCommitted(b, "xyz")
        log.finish(b, outcome, finalWord = null)
        val (x, y) = log.ring.toList().map { it.decoder!! }
        assertEquals(-1, x.finalIndex); assertEquals(0, x.committedIsFinal); assertEquals(0, x.finalIsTyped)
        assertEquals(-2, y.finalIndex); assertEquals(-1, y.committedIsFinal); assertEquals(-1, y.finalIsTyped)
    }

    @Test fun anEventClosedOrDroppedTakesNoDecoderData() {
        val log = TuningLog { 20779L }
        val id = open(log, "a", listOf("a"))
        log.discard(id)
        assertFalse(log.attachDecoder(id, DecoderEvent(0f, 1, false, 1, false, emptyList()), emptyList()))
        assertFalse(log.attachDecoderLm(id, 0, 1f))
        val e = open(log, "b", listOf("b")); log.finish(e, outcome)
        assertNull(log.ring.toList().single().decoder)      // no decoder: the event is as before
    }

    @Test fun twoWordCandidateIsEqualToAFinalWordWithASpace() {
        val log = TuningLog { 20779L }
        val id = open(log, "icecream", listOf("icecream", "ice cream"))
        log.attachDecoder(id, DecoderEvent(0.5f, 1, true, 8, true, listOf(dc(words = 2), dc(literal = true))), listOf("ice cream", "icecream"))
        log.setCommitted(id, "ice cream")
        log.finish(id, outcome, finalWord = "ice cream")
        val d = log.ring.toList().single().decoder!!
        assertEquals(0, d.finalIndex); assertEquals(1, d.committedIsFinal); assertEquals(1, d.candidates[0].hbIndex); assertTrue(d.hiddenSpace)
    }

    @Test fun theLateLookOfTheModelIsLoggedWithoutChangingAnything() {
        val log = TuningLog { 20779L }
        fun event(live: Boolean, lmLit: Float?, lmWord: Float?): DecoderEvent {
            val id = open(log, "cst", listOf("cst", "cat"))
            val lit = DecoderCandidate(-1.0f, -12f, 3, 1, true, lmLit); val word = DecoderCandidate(-3.0f, -5f, 3, 1, false, lmWord)
            log.attachDecoder(id, DecoderEvent(0.2f, 10, true, 3, false, listOf(word, lit), live = live), listOf("cat", "cst"))
            log.setCommitted(id, "cst")                                   // the live decision kept the typed string
            log.finish(id, outcome, finalWord = "cst")
            return log.ring.toList().last().decoder!!
        }
        // the model finds cat 9 nats likelier than cst: far more than the touch evidence costs (1.6 * 2): it would have corrected
        val a = event(true, -20f, -6f)
        assertTrue(a.lateChange); assertTrue(a.lateGain!! > 3f)
        // the model agrees with the keyboard's decision: nothing
        val b = event(true, -6f, -20f); assertFalse(b.lateChange)
        // not a live decision, or no model scores: nothing is logged
        val c = event(false, -20f, -6f); assertFalse(c.lateChange); assertNull(c.lateGain)
        val d = event(true, null, -6f); assertFalse(d.lateChange); assertNull(d.lateGain)
    }

    @Test fun schemaRoundTripKeepsTheDecoderNumbersAndOldDocumentsStillLoad() {
        val tuning = TuningLog { 20779L }
        val id = open(tuning, "hello", listOf("hello", "help"))
        tuning.attachDecoder(id, DecoderEvent(0.31f, 98765, true, 5, false,
            listOf(DecoderCandidate(-2.25f, -8.5f, 5, 1, false, -6.75f), DecoderCandidate(-4f, -12f, 5, 1, true, null)), knownViaUser = true, wouldKind = 1, wouldIndex = 0, stockAutocorrect = 1, stockIndex = 0, liveIndex = 0), listOf("hello", "hellp"))
        tuning.setCommitted(id, "hello"); tuning.finish(id, outcome, finalWord = "hello")
        val plain = open(tuning, "x", listOf("x")); tuning.finish(plain, outcome)
        val data = CollectData(StatsStore(), TimingLog { 20779L }, tuning)
        val text = CollectCodec.toText(data, mapOf("app_version" to "t"))
        assertTrue(text.contains("\"schema\":9") || text.contains("\"schema\": 9"))
        assertTrue(text.contains("\"decoder_fields\"") && text.contains("\"decoder_candidate_fields\""))
        System.getenv("VB_SAMPLE_OUT")?.let { java.io.File(it).writeText(text) }   // lets the offline analysis script be tried on the real writer's output
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(text, CollectCodec.toText(back, mapOf("app_version" to "t")))
        val (e1, e2) = back.tuning.ring.toList()
        val d = assertNotNull(e1.decoder)
        assertEquals(0.31f, d.ms); assertEquals(98765, d.lexiconSize); assertTrue(d.personal); assertEquals(5, d.taps)
        assertEquals(0, d.finalIndex); assertEquals(1, d.committedIsFinal); assertEquals(1, d.finalIsTyped); assertTrue(d.knownViaUser); assertEquals(listOf(1, 0, 1, 0, 0), listOf(d.wouldKind, d.wouldIndex, d.stockAutocorrect, d.stockIndex, d.liveIndex))
        assertEquals(listOf(-2.25f, -4f), d.candidates.map { it.touchLl }); assertEquals(-6.75f, d.candidates[0].lmWholeWordLogprob); assertNull(d.candidates[1].lmWholeWordLogprob)
        assertEquals(listOf(true, false), d.candidates.map { it.equalsCommitted }); assertEquals(listOf(false, true), d.candidates.map { it.isLiteral })
        assertNull(e2.decoder)
        // a schema 2 document (no decoder element) loads
        val v2 = text.replace("\"schema\":9", "\"schema\":2").replace("\"schema\": 9", "\"schema\": 2")
        val old = CollectCodec.fromText(v2, { 20779L })
        assertEquals(2, old.tuning.ring.size())
    }
}
