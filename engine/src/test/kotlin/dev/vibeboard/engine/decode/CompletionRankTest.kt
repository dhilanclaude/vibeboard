// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [CompletionRank]: the one slot goes to the candidate with the largest probability times benefit (synthetic scores). */
class CompletionRankTest {
    private fun c(w: String, score: Double) = Completion(w, score, score, 0.0, false)

    @Test fun aLikelyLongCompletionBeatsAnEqualLengthNearWord() {
        // "interes" typed (7 taps, literal prefix): "interesting" saves 4, the near word "interest" is a prefix match of the same length +1
        val r = CompletionRank.byBenefit(listOf(c("interesting", -2.0), c("interest", -2.5), c("interns", -4.0)), 7, "interes")
        assertEquals("interesting", r.first().word)
    }

    @Test fun aLikelyCorrectionBeatsAnUnlikelyCompletion() {
        // "teh" typed: "the" (a correction, first letters differ) is far more probable than "tehran" (a completion that saves 3)
        val r = CompletionRank.byBenefit(listOf(c("tehran", -9.0), c("the", -1.0), c("ten", -5.0)), 3, "teh")
        assertEquals("the", r.first().word)
    }

    @Test fun aSureTypedStringLeavesTheSlotToTheCompletion() {
        // the typed prefix is almost certainly right: the near word is a negligible alternative, the completion saves letters
        val r = CompletionRank.byBenefit(listOf(c("information", -1.0), c("informal", -1.2), c("infinite", -9.0)), 3, "inf")
        assertEquals("information", r.first().word)
        assertEquals("infinite", r.last().word)
    }

    @Test fun theMissCostDecidesCloseCalls() {
        val found = listOf(c("hello", -1.3), c("hey", -1.0))   // typed "hel": a correction (hey) against a completion that saves 2 (hello)
        assertEquals("hey", CompletionRank.byBenefit(found, 3, "hel", 6.0).first().word)
        assertEquals("hello", CompletionRank.byBenefit(found, 3, "hel", 0.0).first().word)
    }

    @Test fun theShareOfAReadingIsItsSoftmax() {
        fun h(t: String, s: Double) = Hypothesis(t, 0.0, 0.0, s, false, 1)
        val d = DecodeResult("teh", listOf(h("the", -1.0), h("ten", -1.0 - Math.log(99.0)), h("tea", -50.0)), "the")
        assertEquals(0.99, d.share("the"), 1e-6)
        assertEquals(0.01, d.share("ten"), 1e-6)
        assertEquals(0.0, d.share("xyz"))
        assertTrue(d.share("ten") >= CompletionRank.ALT_GUARD - 1e-9)
        assertEquals(0.0, DecodeResult("a", emptyList(), "a").share("a"))
    }

    @Test fun shortListsAndEmptyListsPassThrough() {
        assertTrue(CompletionRank.byBenefit(emptyList(), 3, "abc").isEmpty())
        assertEquals(listOf("abcd"), CompletionRank.byBenefit(listOf(c("abcd", -1.0)), 3, "abc").map { it.word })
    }
}
