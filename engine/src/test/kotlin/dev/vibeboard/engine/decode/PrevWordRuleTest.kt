// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrevWordRuleTest {
    private val lex = Lexicon.of("from" to 50000L, "form" to 4000L, "its" to 9000L, "it's" to 20000L, "then" to 30000L, "than" to 25000L, "the" to 100000L,
        "of" to 90000L, "off" to 8000L, "on" to 60000L, "in" to 80000L, "an" to 30000L, "a" to 100000L, "i" to 70000L, "fro" to 10L, "forms" to 900L, "farm" to 700L)

    @Test fun neighboursAreRealWordsOneEditAwayMostFrequentFirst() {
        assertEquals(listOf("from", "forms", "farm"), PrevWordRule.neighbours("form", lex, 10), "transposition, insertion, substitution (fro is two edits away)")
        assertEquals(listOf("it's"), PrevWordRule.neighbours("its", lex, 10), "an apostrophe added")
        assertEquals(listOf("its"), PrevWordRule.neighbours("it's", lex, 10), "an apostrophe removed")
        assertEquals(listOf("of", "in"), PrevWordRule.neighbours("on", lex, 2), "capped, most frequent first")
        assertTrue("i" !in PrevWordRule.neighbours("in", lex, 10), "one-letter words other than a are left out")
        assertTrue("a" in PrevWordRule.neighbours("an", lex, 10))
        assertEquals(emptyList(), PrevWordRule.neighbours("x-ray", lex, 5), "a symbol outside the lexicon's alphabet")
    }

    @Test fun alternativesComeFromTheLearnedPairTheDecoderAndTheLexiconWithoutDuplicates() {
        val dec = listOf(PrevWordRule.Cand("form", -1.0), PrevWordRule.Cand("farm", -2.5), PrevWordRule.Cand("fprm", -0.5), PrevWordRule.Cand("for me", -3.0))
        val alts = PrevWordRule.alternatives("form", dec, null, listOf("from"), lex)
        assertEquals(listOf("from", "farm"), alts.map { it.text }, "learned first, then the decoder lexicon words (not the committed word, a non-word or two words); the unseen neighbour forms is gated out")
        assertEquals(listOf("from", "farm", "forms"), PrevWordRule.alternatives("form", dec, null, listOf("from"), lex, gate = Double.POSITIVE_INFINITY).map { it.text }, "no gate: neighbours too")
        assertEquals(listOf("farm"), PrevWordRule.alternatives("form", dec, null, emptyList(), lex).map { it.text }, "the gate drops the unseen neighbour from but never a learned word")
        assertEquals(listOf(PrevWordRule.FROM_LEARNED, PrevWordRule.FROM_DECODER), alts.map { it.source })
        assertNull(alts[0].touchLead, "from is not a decoder candidate: touch unknown")
        assertEquals(-1.5, alts[1].touchLead!!, 1e-9, "touch(farm) - touch(form), the committed word's touch from the decoder's list")
        assertEquals(2, PrevWordRule.alternatives("form", dec, null, listOf("from"), lex, max = 2).size)
    }

    @Test fun anApostropheOnlyFormCostsNoTouchAndCapitalsFollowTheCommittedWord() {
        val alts = PrevWordRule.alternatives("Its", emptyList(), null, emptyList(), lex)
        assertEquals(listOf("It's"), alts.map { it.text })
        assertEquals(0.0, alts[0].touchLead!!, 0.0)
        assertEquals("FROM", PrevWordRule.caseLike("FORM", "from"))
        assertEquals("from", PrevWordRule.caseLike("form", "from"))
    }

    @Test fun ineligibleWordsHaveNoAlternatives() {
        assertTrue(PrevWordRule.alternatives("a", emptyList(), null, emptyList(), lex).isEmpty(), "one letter")
        assertTrue(PrevWordRule.alternatives("on2", emptyList(), null, emptyList(), lex).isEmpty(), "a digit")
        assertTrue(PrevWordRule.alternatives("form", emptyList(), null, emptyList(), null).isEmpty(), "no lexicon, no learned pair, no decoder")
    }

    @Test fun theStringsAreTheSingleWordsThenTheTwoWordStrings() {
        val alts = listOf(PrevWordRule.Alt("from", PrevWordRule.FROM_NEIGHBOUR, null))
        assertEquals(listOf("form", "from", "form the", "from the"), PrevWordRule.strings("form", alts, "the"))
    }

    @Test fun theRightContextDecidesWithTouchAndMargin() {
        val alts = listOf(PrevWordRule.Alt("from", PrevWordRule.FROM_NEIGHBOUR, null), PrevWordRule.Alt("farm", PrevWordRule.FROM_DECODER, -1.5))
        // single: form -9, from -8, farm -12; with "the": form the -16, from the -6, farm the -20
        val lm = doubleArrayOf(-9.0, -8.0, -12.0, -16.0, -6.0, -20.0)
        val d = assertNotNull(PrevWordRule.decide(alts, lm))
        assertEquals(0, d.best)
        assertEquals(1.0, d.leadLeft, 1e-9); assertEquals(10.0, d.leadRight, 1e-9)
        assertEquals(-6.0 + 0.45 * 10.0, d.score, 1e-9, "unseen touch price + weight x right lead")
        assertFalse(d.propose, "-1.5 is below the default margin")
        assertTrue(PrevWordRule.decide(alts, lm, margin = -2.0)!!.propose)
        // the committed word's two-word string unscorable: no decision
        assertNull(PrevWordRule.decide(alts, doubleArrayOf(-9.0, -8.0, -12.0, Double.NEGATIVE_INFINITY, -6.0, -20.0)))
        // an alternative that cannot be scored is skipped
        val d2 = assertNotNull(PrevWordRule.decide(alts, doubleArrayOf(-9.0, -8.0, -12.0, -16.0, Double.NEGATIVE_INFINITY, -15.0)))
        assertEquals(1, d2.best)
        assertTrue(PrevWordRule.decide(emptyList(), doubleArrayOf(-1.0, -2.0)) == null)
    }
}
