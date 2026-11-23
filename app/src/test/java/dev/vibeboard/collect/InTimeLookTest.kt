// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Schema 17: the every-word bookkeeping of one word (asked, in time, latencies) and the mixture's decision from in-time scores only, with its fallback. */
class InTimeLookTest {
    private class Answer(override val answerStrings: List<String>, override val askedNs: Long, override val answeredNs: Long, override val committedNs: Long,
                         override val scores: DoubleArray?, override val budgetMs: Long = 40) : ModelAnswer

    // candidates: 0 "cst" the literal (typed), 1 "cat", 2 "cut"; touch favours the literal a little, the n-gram favours "cat"
    private val cands = listOf(
        DecoderCandidate(touchLl = 0f, uniLp = -9f, letters = 3, words = 1, isLiteral = true, ngramLp = -12f),
        DecoderCandidate(touchLl = -1f, uniLp = -6f, letters = 3, words = 1, isLiteral = false, ngramLp = -5f),
        DecoderCandidate(touchLl = -1.5f, uniLp = -7f, letters = 3, words = 1, isLiteral = false, ngramLp = -8f))
    private val strings = listOf("cst", "cat", "cut")
    private val ms = 1_000_000L
    private val T = 5_000 * ms   // a nanoTime base: 0 means "never"

    private fun look(a: ModelAnswer?, decoderOut: Int, askingOn: Boolean = true) = CascadeLog().also { c ->
        c.answer = a; c.askingOn = askingOn
        InTimeLook.fill(c, cands, strings, decoderOut)
    }

    @Test fun anAnswerBeforeTheCommitIsInTimeAndTheMixtureDecides() {
        // the model likes "cut" by far: the mixture picks it over the decoder's "cat"
        val c = look(Answer(listOf("cat", "cut", "cst"), T, T + 50 * ms, T + 150 * ms, doubleArrayOf(-12.0, -1.0, -20.0)), decoderOut = 1)
        assertEquals(1, c.asked); assertEquals(1, c.inTime)
        assertEquals(50f, c.answerMs); assertEquals(150f, c.commitMs)
        assertEquals(2, c.wouldInTime); assertEquals(2, c.wouldInTimeIndex)
    }

    @Test fun anAnswerWithinTheWaitBudgetAfterTheCommitIsStillInTime() {
        val c = look(Answer(listOf("cat", "cst"), T, T + 130 * ms, T + 100 * ms, doubleArrayOf(-2.0, -15.0)), decoderOut = 1)
        assertEquals(1, c.inTime, "30 ms after the commit, budget 40")
        assertEquals(1, c.wouldInTime, "agrees with the decoder's cat")
    }

    @Test fun aLateAnswerFallsBackToTheDecodersDecisionWhateverItsScoresSay() {
        val c = look(Answer(listOf("cat", "cut", "cst"), T, T + 200 * ms, T + 100 * ms, doubleArrayOf(-12.0, -1.0, -20.0)), decoderOut = 1)
        assertEquals(1, c.asked); assertEquals(0, c.inTime)
        assertEquals(200f, c.answerMs)
        assertEquals(0, c.wouldInTime); assertEquals(1, c.wouldInTimeIndex, "the decoder's own decision, not the late scores' cut")
    }

    @Test fun noAnswerAtAllFallsBackToo() {
        val c = look(Answer(listOf("cat", "cst"), T, 0, T + 100 * ms, null), decoderOut = 1)
        assertEquals(0, c.inTime); assertNull(c.answerMs); assertEquals(0, c.wouldInTime); assertEquals(1, c.wouldInTimeIndex)
    }

    @Test fun aRequestThatWasNeverQueuedIsNotAsked() {
        val c = look(Answer(listOf("cat", "cst"), askedNs = 0, answeredNs = 0, committedNs = 0, scores = null), decoderOut = 0)
        assertEquals(0, c.asked); assertEquals(-1, c.inTime); assertEquals(0, c.wouldInTime); assertEquals(0, c.wouldInTimeIndex)
    }

    @Test fun withoutAnAnswerTheWordCountsAsNotAskedOnlyWhileAskingWasOn() {
        val on = look(null, decoderOut = 1, askingOn = true)
        assertEquals(0, on.asked); assertEquals(0, on.wouldInTime); assertEquals(1, on.wouldInTimeIndex)
        val off = look(null, decoderOut = 1, askingOn = false)
        assertEquals(-1, off.asked); assertEquals(-1, off.wouldInTime); assertEquals(-1, off.wouldInTimeIndex)
    }

    @Test fun theLiteralWithoutAnInTimeScoreKeepsTheFallback() {
        val c = look(Answer(listOf("cat", "cut"), T, T + 50 * ms, T + 150 * ms, doubleArrayOf(-2.0, -3.0)), decoderOut = 1)
        assertEquals(1, c.inTime); assertEquals(0, c.wouldInTime, "no model score for the literal: the mixture cannot decide"); assertEquals(1, c.wouldInTimeIndex)
    }
}
