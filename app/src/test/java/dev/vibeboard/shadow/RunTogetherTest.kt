// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.engine.decode.Lexicon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The two numbers-only counters of missed spaces (RunTogether): which cuts count as a hand-glued fix, and which kept strings count as suspects, by how far they were from splitting. */
class RunTogetherTest {
    private val words = setOf("just", "ate", "ran", "over", "foot", "ball")
    private val known: (String) -> Boolean = { it in words || it == "football" }
    private val lex = Lexicon.of("just" to 900L, "ate" to 600L, "the" to 500000L, "rare" to 1L, "zed" to 1L, "foot" to 100L, "ball" to 100L)

    @Test fun aCutIntoTwoDictionaryWordsCounts() {
        assertTrue(RunTogether.handGlued("just", "ate", known))
        assertTrue(RunTogether.handGlued("RAN", "over", known))
    }

    @Test fun otherCutsDoNot() {
        assertFalse(RunTogether.handGlued("foot", "ball", known), "the whole is a word")
        assertFalse(RunTogether.handGlued("j", "ustate", known), "a part of one letter")
        assertFalse(RunTogether.handGlued("just", "at", known), "a part that is no word")
        assertFalse(RunTogether.handGlued("ju5t", "ate", known), "not letters")
    }

    private fun result(leadOfSplit: Double, output: String = "justate", unknown: Boolean = true, split: String = "just ate"): DecodeResult {
        val lit = Hypothesis("justate", 5.93, -26.73, -17.25, true, 1)
        val sp = Hypothesis(split, 0.0, -18.0, -17.25 + leadOfSplit, false, 2)
        val ranked = listOf(lit, sp).sortedByDescending { it.score }
        return DecodeResult("justate", ranked, output, true, unknown)
    }

    @Test fun suspectsAreBinnedByTheShortfallFromTheUnknownStringMargin() {
        assertEquals("d3_6", RunTogether.suspectBin(result(-2.4), lex, true))   // 2.0 - (-2.4) = 4.4 short
        assertEquals("d0_3", RunTogether.suspectBin(result(0.5), lex, true))     // 1.5 short
        assertEquals("d6_12", RunTogether.suspectBin(result(-7.26), lex, true))  // 9.26 short
        assertNull(RunTogether.suspectBin(result(-15.0), lex, true), "more than 12 nats short")
        assertNull(RunTogether.suspectBin(result(3.0), lex, true), "it would have been split: not a kept string")
    }

    @Test fun onlyKeptNonWordsWithCommonHalvesCount() {
        assertNull(RunTogether.suspectBin(result(-2.4, output = "just ate"), lex, true), "the decoder split it")
        assertNull(RunTogether.suspectBin(result(-2.4, unknown = false), lex, true), "a word, or a word of the user's")
        assertNull(RunTogether.suspectBin(result(-2.4), lex, false), "no n-gram: the unigram margin is another rule")
        assertNull(RunTogether.suspectBin(result(-2.4, split = "rare zed"), lex, true), "halves that are not common")
        assertNull(RunTogether.suspectBin(result(-2.4, split = "just nothing"), lex, true), "a half the lexicon does not have")
    }
}
