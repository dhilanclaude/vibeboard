// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The middle completion rule ([MiddleCompletion.pick]) on hand-made lists: pure arithmetic, no lexicon. */
class MiddleCompletionTest {
    private fun c(word: String, score: Double) = Completion(word, score, 0.0, 0.0, false)

    @Test fun aCompletionThatLeadsByTheMarginIsPicked() {
        val found = listOf(c("information", -10.0), c("informal", -16.0), c("inform", -17.0))
        assertEquals("information", MiddleCompletion.pick(found, "inform")?.word)
    }

    @Test fun aLeadBelowTheMarginPicksNothing() {
        val found = listOf(c("tomorrow", -10.0), c("tomato", -10.0 - MiddleCompletion.MARGIN + 0.5))
        assertNull(MiddleCompletion.pick(found, "tom"))
    }

    @Test fun aLikelyTypedWordKeepsTheSlot() {
        // "the" is a word and far likelier than "there": the completion does not lead the typed string
        val found = listOf(c("the", -6.0), c("there", -9.0), c("then", -9.5))
        assertNull(MiddleCompletion.pick(found, "the"))
    }

    @Test fun aRareTypedWordLosesToALikelyCompletion() {
        // the typed prefix is in the list (a rare word) and the likely completion leads it by more than the margin (one extra letter allowed here)
        val found = listOf(c("because", -8.0), c("becaus", -20.0), c("become", -19.0))
        assertEquals("because", MiddleCompletion.pick(found, "becaus", minExtra = 1)?.word)
        assertNull(MiddleCompletion.pick(found, "becaus"), "the shipped minimum of two extra letters is not met")
    }

    @Test fun aNearWordOfTheSameLengthCountsAsACompetitor() {
        val found = listOf(c("friends", -9.0), c("fiends", -9.5), c("friend", -9.2))
        assertNull(MiddleCompletion.pick(found, "friend", minExtra = 1))
    }

    @Test fun aCompletionNeedsTheMinimumOfExtraLetters() {
        val found = listOf(c("friends", -5.0), c("friend", -20.0))
        assertNull(MiddleCompletion.pick(found, "friend", minExtra = 2))
        assertEquals("friends", MiddleCompletion.pick(found, "friend", minExtra = 1)?.word)
    }

    @Test fun onlyWordsThatBeginWithTheTypedStringCount() {
        val found = listOf(c("definitely", -8.0), c("defiantly", -20.0))
        assertNull(MiddleCompletion.pick(found, "dfin"))
        assertEquals("definitely", MiddleCompletion.pick(found, "DEFIN")?.word)
    }

    @Test fun aSingleCandidateAloneIsPicked() {
        assertEquals("tomorrow", MiddleCompletion.pick(listOf(c("tomorrow", -12.0)), "tomo")?.word)
    }

    @Test fun anEmptyListOrTypedStringPicksNothing() {
        assertNull(MiddleCompletion.pick(emptyList(), "tomo"))
        assertNull(MiddleCompletion.pick(listOf(c("tomorrow", -1.0)), ""))
    }
}
