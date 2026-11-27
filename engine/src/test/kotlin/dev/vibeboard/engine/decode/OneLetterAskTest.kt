// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The model for one-letter words (rule version 23; docs/engine-decoder.md, section "The model for one-letter words"). Synthetic hypotheses. */
class OneLetterAskTest {
    private fun h(text: String, touch: Double, lm: Double, literal: Boolean = false) = Hypothesis(text, touch, lm, lm + 1.6 * touch, literal, 1)

    @Test fun aLoneLetterIsAskedAboutOnlyWhereTheDecoderIsUnsure() {
        assertFalse(CascadeRule.asks(1, unsure = false, unsureOneLetter = false, everyWordReady = true), "not for every word")
        assertFalse(CascadeRule.asks(1, unsure = true, unsureOneLetter = false, everyWordReady = true), "the threshold of two letters and more does not count at one letter")
        assertTrue(CascadeRule.asks(1, unsure = false, unsureOneLetter = true, everyWordReady = false))
    }

    @Test fun twoLettersAndMoreAreAskedAsBefore() {
        assertTrue(CascadeRule.asks(2, unsure = true, unsureOneLetter = false, everyWordReady = false))
        assertTrue(CascadeRule.asks(3, unsure = false, unsureOneLetter = false, everyWordReady = true))
        assertFalse(CascadeRule.asks(3, unsure = false, unsureOneLetter = true, everyWordReady = false))
    }

    @Test fun noLettersIsNeverAsked() = assertFalse(CascadeRule.asks(0, unsure = true, unsureOneLetter = true, everyWordReady = true))

    @Test fun aVariableTypedAsMeantStaysWhenTheModelKnowsTheContext() {
        // "the map f": the touch says f; the n-gram prefers the word "of" (omitted o), the model prefers f
        val set = listOf(h("of", -5.0, -3.0), h("f", 0.0, -9.0, literal = true))
        assertEquals("f", CascadeRule.decide(set, "f", doubleArrayOf(-9.0, -5.0)))
    }

    @Test fun aSlipOfIIsRepairedWhenTheModelAgrees() {
        val set = listOf(h("i", -0.5, -3.0), h("j", -2.0, -14.0, literal = true))
        assertEquals("i", CascadeRule.decide(set, "j", doubleArrayOf(-2.0, -15.0)))
    }

    @Test fun theShortMarginKeepsAMarginalLoneLetter() {
        // the model alone favors the replacement by a little: below margin + the 2.5 of a lone letter the letter stays
        val set = listOf(h("a", 0.0, -5.0), h("s", 0.0, -5.0, literal = true))
        assertEquals("s", CascadeRule.decide(set, "s", doubleArrayOf(-3.0, -4.5)))
    }
}
