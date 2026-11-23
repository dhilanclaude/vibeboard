// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals

class CascadeRuleTest {
    private fun h(text: String, touch: Double, lm: Double, literal: Boolean = false) = Hypothesis(text, touch, lm, lm + 1.6 * touch, literal, 1)
    private fun lmOf(set: List<Hypothesis>, vararg m: Pair<String, Double>): DoubleArray {
        val map = m.toMap(); return DoubleArray(set.size) { map[set[it].text] ?: Double.NEGATIVE_INFINITY }
    }

    @Test fun mixScoreWeighsTouchAtFaceValueAndBothLanguageModelsBelowIt() {
        assertEquals(-1.0 + 0.2 * -10.0 + 0.45 * -20.0, CascadeRule.mixScore(-1.0, -10.0, -20.0), 1e-12)
        assertEquals(0.2, CascadeRule.MIX_NGRAM); assertEquals(0.45, CascadeRule.MIX_MODEL); assertEquals(0.0, CascadeRule.MIX_MARGIN)
    }

    @Test fun aClearSlipIsReplaced() {
        val set = listOf(h("teh", 0.0, -12.0, true), h("the", -2.0, -4.0))
        assertEquals("the", CascadeRule.decide(set, "teh", lmOf(set, "teh" to -14.0, "the" to -3.0)))
    }

    @Test fun theNgramVotesTooWhereTheModelAloneWouldKeep() {
        // mixture: literal -2 - 5.4 = -7.4, other -1 - 1.2 - 4.5 = -6.7: replaced; the model's own rule: -12 against -11.3, under its margin of 3: kept
        val set = listOf(h("wirk", 0.0, -10.0, true), h("work", -1.0, -6.0))
        val lm = lmOf(set, "wirk" to -12.0, "work" to -10.0)
        assertEquals("work", CascadeRule.decide(set, "wirk", lm))
        assertEquals("wirk", CascadeRule.decideModelOnly(set, "wirk", lm))
    }

    @Test fun theModelDoesNotOverruleTheTouchesAlone() {
        // the model prefers the other word by 4 nats, the touches the literal by 2.5: 0.45 x 4 = 1.8 < 2.5, kept
        val set = listOf(h("tine", 0.0, -8.0, true), h("time", -2.5, -8.0))
        assertEquals("tine", CascadeRule.decide(set, "tine", lmOf(set, "tine" to -10.0, "time" to -6.0)))
    }

    @Test fun apostropheFormsHaveTheirOwnMargin() {
        val set = listOf(h("dont", 0.0, -9.0, true), h("don't", 0.0, -5.0))
        // 0.2 x 4 + 0.45 x 2 = 1.7 > 1.25: replaced; 0.2 x 4 + 0.45 x 0.8 = 1.16 < 1.25: kept (the ordinary margin 0 would have replaced it)
        assertEquals("don't", CascadeRule.decide(set, "dont", lmOf(set, "dont" to -8.0, "don't" to -6.0)))
        assertEquals("dont", CascadeRule.decide(set, "dont", lmOf(set, "dont" to -8.0, "don't" to -7.2)))
    }

    @Test fun unscoredStringsAreHandledAsBefore() {
        val set = listOf(h("cst", 0.0, -9.0, true), h("cat", -1.0, -5.0), h("cut", -1.0, -6.0))
        assertEquals(null, CascadeRule.decide(set, "cst", lmOf(set, "cat" to -3.0)), "the literal cannot be scored: the decoder's decision stands")
        assertEquals("cut", CascadeRule.decide(set, "cst", lmOf(set, "cst" to -12.0, "cut" to -4.0)), "a word the model cannot score is no candidate")
    }

    // rule version 5: the user's own words in the mixture (docs/engine-decoder.md, "The user's words in the mixture")
    private fun hu(text: String, touch: Double, lm: Double, base: Double, literal: Boolean = false) = Hypothesis(text, touch, lm, lm + 1.6 * touch, literal, 1, base, base != lm)

    @Test fun theUserPartOfTheLanguageModelScoreHasItsOwnWeight() {
        val u = CascadeRule.MIX_USER
        assertEquals(0.5, u)
        assertEquals(-1.0 + 0.2 * -10.0 + u * 3.0 + 0.45 * -20.0, CascadeRule.mixScore(-1.0, -7.0, -20.0, lmBase = -10.0), 1e-12)
        // without a user part the score is the rule version 4 score, and the user weight equal to the n-gram's is version 4 too
        assertEquals(-1.0 + 0.2 * -10.0 + 0.45 * -20.0, CascadeRule.mixScore(-1.0, -10.0, -20.0, lmBase = -10.0), 1e-12)
        assertEquals(CascadeRule.mixScore(-1.0, -7.0, -20.0, lmBase = -10.0, userWeight = CascadeRule.MIX_NGRAM), CascadeRule.mixScore(-1.0, -7.0, -20.0, lmBase = -7.0), 1e-12)
    }

    @Test fun aUserWordTheModelDislikesIsKeptWhereVersionFourReplacedIt() {
        // the user's slang typed cleanly: touch favours it by 3, the model prefers the common word by 10 nats, the user's words lift it by 8 in the n-gram
        val set = listOf(hu("ngl", 0.0, -6.0, -14.0, literal = true), hu("not", -3.0, -5.0, -5.0))
        val lm = doubleArrayOf(-16.0, -6.0)
        // version 4: typed -1.2 - 7.2 = -8.4, other -3 - 1.0 - 2.7 = -6.7: replaced; version 5: typed -2.8 + 4.0 - 7.2 = -6.0: kept
        assertEquals("not", CascadeRule.decide(set, "ngl", lm, userWeight = CascadeRule.MIX_NGRAM))
        assertEquals("ngl", CascadeRule.decide(set, "ngl", lm))
        // a slip next to a word the user does not use is still corrected (no user part: nothing changes)
        val plain = listOf(h("teh", 0.0, -12.0, true), h("the", -2.0, -4.0))
        assertEquals("the", CascadeRule.decide(plain, "teh", lmOf(plain, "teh" to -14.0, "the" to -3.0)))
    }
}
