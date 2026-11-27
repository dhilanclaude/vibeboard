// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.llm.ModelProfile
import dev.vibeboard.llm.ModelProfiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Schema 39: the head-to-head of the two models on one word: each model's reading by its own scores and weights, in-time flags, and which reading the final text matched. */
class DualLookTest {
    private class Answer(override val answerStrings: List<String>, override val askedNs: Long, override val answeredNs: Long, override val committedNs: Long,
                         override val scores: DoubleArray?, override val cmpStatus: Int, override val cmpScores: DoubleArray?,
                         override val liveModelMs: Double = 20.0, override val cmpModelMs: Double = 10.0, override val budgetMs: Long = 40,
                         override val liveProfile: ModelProfile? = ModelProfiles.LFM_350M, override val cmpProfile: ModelProfile? = ModelProfiles.LFM_350M) : ModelAnswer

    // 0 "cst" the literal, 1 "cat", 2 "cut"
    private fun cands() = listOf(
        DecoderCandidate(touchLl = 0f, uniLp = -9f, letters = 3, words = 1, isLiteral = true, ngramLp = -12f),
        DecoderCandidate(touchLl = -1f, uniLp = -6f, letters = 3, words = 1, isLiteral = false, ngramLp = -5f),
        DecoderCandidate(touchLl = -1.5f, uniLp = -7f, letters = 3, words = 1, isLiteral = false, ngramLp = -8f))
    private val strings = listOf("cst", "cat", "cut")
    private val ms = 1_000_000L
    private val T = 5_000 * ms
    private fun event() = DecoderEvent(1f, 100, false, 3, false, cands())
    private val order = listOf("cat", "cut", "cst")

    @Test fun twoModelsThatDisagreeAreToldApartAndTheFinalTextPicksTheWinner() {
        val d = event()
        // live likes cat, the comparison model likes cut by far
        val a = Answer(order, T, T + 60 * ms, T + 100 * ms, doubleArrayOf(-1.0, -9.0, -20.0), DualLog.COMPARED, doubleArrayOf(-12.0, -0.5, -20.0))
        DualLook.fill(d, a, strings)
        val l = assertNotNull(d.dual)
        assertEquals(1, l.liveIndex); assertEquals(2, l.cmpIndex)
        d.finalIndex = 2   // the user ended with "cut"
        DualLook.settle(l, d.finalIndex, undone = false, fixedLater = false)
        assertEquals(2, l.matched, "the comparison model's reading was right"); assertEquals(0, l.how)
        assertEquals(1, l.liveInTime); assertEquals(1, l.cmpInTime)
        assertEquals(20f, l.liveMs); assertEquals(10f, l.cmpMs)
        // restored to the typed string: neither reading matched
        DualLook.settle(l, 0, undone = true, fixedLater = false)
        assertEquals(0, l.matched); assertEquals(1, l.how)
        DualLook.settle(l, 1, undone = false, fixedLater = true)
        assertEquals(1, l.matched); assertEquals(2, l.how)
        DualLook.settle(l, -2, undone = false, fixedLater = false)
        assertEquals(-1, l.matched, "the final text is not known")
    }

    @Test fun agreementMatchesBothAndTheComparisonsInTimeIsWhatItWouldHaveBeenInTheLiveModelsPlace() {
        val d = event()
        // live answered 90 ms after the ask, 20 of them its own time; the comparison model needs 70: in its place the answer would be there at 140 ms, the limit is commit 100 + 40
        val a = Answer(order, T, T + 90 * ms, T + 100 * ms, doubleArrayOf(-1.0, -9.0, -20.0), DualLog.COMPARED, doubleArrayOf(-1.0, -9.0, -20.0), liveModelMs = 20.0, cmpModelMs = 70.0)
        DualLook.fill(d, a, strings)
        val l = d.dual!!
        assertEquals(l.liveIndex, l.cmpIndex)
        assertEquals(1, l.liveInTime); assertEquals(1, l.cmpInTime, "90 - 20 + 70 = 140 = the limit")
        val b = Answer(order, T, T + 90 * ms, T + 100 * ms, doubleArrayOf(-1.0, -9.0, -20.0), DualLog.COMPARED, doubleArrayOf(-1.0, -9.0, -20.0), liveModelMs = 20.0, cmpModelMs = 71.0)
        val d2 = event(); DualLook.fill(d2, b, strings)
        assertEquals(0, d2.dual!!.cmpInTime); assertEquals(1, d2.dual!!.liveInTime)
        d.finalIndex = l.liveIndex; DualLook.settle(l, d.finalIndex, false, false)
        assertEquals(3, l.matched)
    }

    @Test fun aSkippedWordKeepsTheLiveReadingAndNoComparisonOne() {
        for (st in listOf(DualLog.SKIPPED_BUSY, DualLog.SKIPPED_NOT_READY, DualLog.NO_ANSWER)) {
            val d = event()
            DualLook.fill(d, Answer(order, T, T + 60 * ms, T + 100 * ms, doubleArrayOf(-1.0, -9.0, -20.0), st, null, cmpModelMs = 0.0), strings)
            val l = assertNotNull(d.dual); assertEquals(st, l.status)
            assertEquals(1, l.liveIndex); assertEquals(-1, l.cmpIndex); assertNull(l.cmpOver); assertNull(l.cmpMs); assertEquals(-1, l.cmpInTime)
            DualLook.settle(l, 1, false, false); assertEquals(1, l.matched)
        }
    }

    @Test fun noComparisonMeansNoRecord() {
        val d = event()
        DualLook.fill(d, Answer(order, T, T + 60 * ms, T + 100 * ms, doubleArrayOf(-1.0, -9.0, -20.0), 0, null), strings)
        assertNull(d.dual)
    }

    @Test fun theMarginsAreRoundedToQuarterNatsAndTheComparisonUsesItsOwnCatalogWeights() {
        val d = event()
        val heavy = ModelProfiles.LFM_350M.copy(modelWeight = 1.5)   // a model whose weight is large: the same scores move its rule further
        val a = Answer(order, T, T + 60 * ms, T + 100 * ms, doubleArrayOf(-3.0, -4.0, -20.0), DualLog.COMPARED, doubleArrayOf(-3.0, -4.0, -20.0), cmpProfile = heavy)
        DualLook.fill(d, a, strings)
        val l = d.dual!!
        assertEquals(0.0, ((l.liveOver!! / 0.25f) - Math.round(l.liveOver!! / 0.25f)).toDouble(), 1e-6)
        assertNotNull(l.cmpOver)
        if (l.liveOver == l.cmpOver) error("the two weights gave the same margin: the comparison model did not use its own profile")
    }
}
