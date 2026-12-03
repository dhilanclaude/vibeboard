// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Run-together words (docs/engine-decoder.md, "Run-together words"): a typed string that is no word, read as two or more COMMON words, needs
 * [DecoderParams.splitCommonMargin] instead of the unknown-string margin, so that "I justate" and "we ranover" are split although the omitted-space prior ln 0.001 x 1.6
 * (-11 nats) is what held them back; real words, words of the user's and strings of rare words are not touched.
 */
class EagerSplitTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "just" to 900L, "ate" to 600L, "we" to 1500L, "ran" to 500L, "over" to 700L, "foot" to 100L, "ball" to 100L, "football" to 200L,
        "john" to 150L, "son" to 400L, "got" to 500L, "up" to 800L, "see" to 600L, "you" to 1600L, "later" to 300L, "was" to 1100L,
        "rare" to 1L, "zed" to 1L, "quark" to 1L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun params(eager: Double? = null) = LiveParams.decoderParams(ngram = false).also { it.splitCommonMargin = eager; it.splitCommonMinLp = -9.5; it.unknownMargin = 2.0; it.margin = 3.5 }   // this small lexicon: its one-count words are at -10.5, the live threshold -11.2 is for the 150,000-word one
    private fun decode(s: String, p: DecoderParams, userLp: Double? = null, ctx: List<String> = emptyList()): DecodeResult {
        val xs = DoubleArray(s.length) { geo.byCode[s[it].code]!!.cx }; val ys = DoubleArray(s.length) { geo.byCode[s[it].code]!!.cy }
        return Decoder(lex, model, uni, p).decode(xs, ys, ctx, userLp)
    }

    @Test fun twoCommonWordsRunTogetherAreSplitWithTheSetting() {
        for ((typed, split) in listOf("justate" to "just ate", "ranover" to "ran over", "gotup" to "got up")) {
            assertEquals(typed, decode(typed, params(null)).output, "off: $typed stays")
            val r = decode(typed, params(-8.0))
            assertEquals(split, r.output, "on: $typed")
            assertTrue(r.ranked.first { it.text == split }.commonSplit)
        }
    }

    @Test fun theLeadMayBeNegativeButNotWithoutLimit() {
        val r = decode("justate", params(-8.0))
        val lit = r.ranked.first { it.isLiteral }; val s = r.ranked.first { it.text == "just ate" }
        // the typed string pays the unknown-word mass and the omitted-space prior is in the split's touch term: the split scores below it and still wins by the relaxed margin
        assertTrue(s.score - lit.score < 2.0)
        assertEquals("justate", decode("justate", params(40.0)).output, "a margin above the lead keeps the typed string")
    }

    @Test fun onlyAPureMissedSpaceCountsNotASplitWithOtherEdits() {
        // "justatw": the split "just ate" would need the w read as e: not flagged, not relaxed
        val r = decode("justatw", params(-8.0))
        assertFalse(r.ranked.any { it.commonSplit && it.text == "just ate" })
        assertEquals("justatw", r.output)
    }

    @Test fun aWordTheLexiconKnowsStaysOneWord() {
        assertEquals("football", decode("football", params(-8.0)).output)
        assertFalse(decode("football", params(-8.0)).ranked.any { it.commonSplit })
    }

    @Test fun aWordOfTheUsersStaysOneWord() {
        // the caller knows the typed string as a word (a user dictionary): literalLp set, so it is not "unknown"
        val r = decode("justate", params(-8.0), userLp = -9.0)
        assertEquals("justate", r.output)
        assertFalse(r.ranked.any { it.commonSplit })
    }

    @Test fun halvesThatAreNotCommonAreNotRelaxed() {
        // "rare" "zed" "quark" have one count each: their unigram log probability is far below the common threshold
        for (t in listOf("rarezed", "zedquark")) {
            val r = decode(t, params(-8.0))
            assertFalse(r.ranked.any { it.commonSplit }, t)
            assertEquals(t, r.output)
        }
    }

    @Test fun aNameMadeOfTwoCommonWordsIsTheKnownCost() {
        // documented risk: "johnson" is no lexicon word here; with the setting it is split like any run-together pair (undoing it once makes the restore learn the joined word)
        assertEquals("john son", decode("johnson", params(-8.0)).output)
        assertEquals("johnson", decode("johnson", params(null)).output)
    }

    @Test fun liveParamsSwitchesItOnlyWithTheNgram() {
        assertEquals(null, LiveParams.decoderParams(ngram = true).splitCommonMargin)
        assertEquals(LiveParams.EAGER_SPLIT_MARGIN, LiveParams.decoderParams(ngram = true, eagerSplit = true).splitCommonMargin)
        assertEquals(null, LiveParams.decoderParams(ngram = false, eagerSplit = true).splitCommonMargin)
        assertEquals((LiveParams.UNKNOWN_MARGIN_NGRAM - LiveParams.EAGER_SPLIT_MARGIN) / LiveParams.ALPHA, LiveParams.EAGER_SPLIT_MIX_RELIEF, 1e-12)
    }

    @Test fun theMixtureTakesTheSameReliefOffItsMargin() {
        // literal "justate" (touch 0), the split flagged commonSplit pays the omitted-space prior in its touch term (-6.9) and gains 8 in the mixture's language terms
        val lit = Hypothesis("justate", 0.0, -26.0, -26.0, true, 1)
        val sp = Hypothesis("just ate", -6.9, -18.0, -29.0, false, 2).also { it.commonSplit = true }
        val set = listOf(lit, sp)
        val lm = doubleArrayOf(-15.0, -7.0)   // the model finds the split 8 nats likelier
        val mixLead = CascadeRule.mixScore(sp.touchLogLik, sp.lmLogProb, lm[1]) - CascadeRule.mixScore(lit.touchLogLik, lit.lmLogProb, lm[0])
        assertTrue(mixLead < CascadeRule.MIX_MARGIN && mixLead > CascadeRule.MIX_MARGIN - LiveParams.EAGER_SPLIT_MIX_RELIEF, "lead $mixLead")
        assertEquals("justate", CascadeRule.decide(set, "justate", lm))
        assertEquals("just ate", CascadeRule.decide(set, "justate", lm, eagerRelief = LiveParams.EAGER_SPLIT_MIX_RELIEF))
        // not for a reading that is not flagged
        val other = Hypothesis("just ate", -6.9, -18.0, -29.0, false, 2)
        assertEquals("justate", CascadeRule.decide(listOf(lit, other), "justate", lm, eagerRelief = LiveParams.EAGER_SPLIT_MIX_RELIEF))
    }

    // ---- the second, large vocabulary (docs section "A second, large dictionary for the run-together rule")

    private fun blocking(words: Set<String>, exempt: Double) = params(-8.0).also { it.splitBlock = { w -> w in words }; it.splitBlockExemptLp = exempt }

    @Test fun aJoinedStringTheSecondVocabularyKnowsIsNotSplit() {
        // "johnson" splits (the known cost); with the second vocabulary knowing it as a word it stays, and the reading is flagged blocked, not relaxed
        val p = blocking(setOf("johnson"), exempt = 0.0)
        val r = decode("johnson", p)
        assertEquals("johnson", r.output)
        assertTrue(r.ranked.first { it.text == "john son" }.blocked)
        assertFalse(r.ranked.first { it.text == "john son" }.commonSplit)
        // a string it does not know is split as before
        assertEquals("just ate", decode("justate", p).output)
    }

    @Test fun veryCommonHalvesAreNotBlocked() {
        // "justate" is in the vocabulary here, but both halves are at least as common as the exemption: a run-together mistake of frequent words, split
        assertEquals("just ate", decode("justate", blocking(setOf("justate"), exempt = -5.0)).output)
        // with a stricter exemption (ate is -4.2 here) it is blocked
        assertEquals("justate", decode("justate", blocking(setOf("justate"), exempt = -4.0)).output)
    }

    @Test fun theBlockNeedsTheSettingAndAnUnknownString() {
        val p = LiveParams.decoderParams(ngram = false).also { it.splitCommonMargin = null; it.splitBlock = { true }; it.splitBlockExemptLp = 0.0 }
        assertFalse(decode("justate", p).ranked.any { it.blocked })   // setting off: nothing is flagged
        val q = blocking(setOf("football"), exempt = 0.0)
        assertEquals("football", decode("football", q).output)       // a lexicon word is no business of the block
        assertFalse(decode("football", q).ranked.any { it.blocked })
    }

    @Test fun theCascadeNeverChoosesABlockedReading() {
        val lit = Hypothesis("upvote", 0.0, -26.0, -26.0, true, 1)
        val sp = Hypothesis("up vote", -6.9, -18.0, -29.0, false, 2).also { it.commonSplit = true; it.blocked = true }
        val lm = doubleArrayOf(-30.0, -5.0)   // the model finds the split far likelier
        assertEquals("upvote", CascadeRule.decide(listOf(lit, sp), "upvote", lm, eagerRelief = LiveParams.EAGER_SPLIT_MIX_RELIEF))
        assertEquals(null, CascadeRule.decideLead(listOf(lit, sp), "upvote", lm)?.over)
    }

    @Test fun liveParamsHandsTheSecondVocabularyOnlyWithTheSetting() {
        assertEquals(null, LiveParams.decoderParams(ngram = true).splitBlock)
        assertTrue(LiveParams.decoderParams(ngram = true, eagerSplit = true).splitBlock != null)
        assertEquals(LiveParams.EAGER_BLOCK_EXEMPT_LP, LiveParams.decoderParams(ngram = true, eagerSplit = true).splitBlockExemptLp)
        SplitVocab.set = BloomSet.build(listOf("upvote", "dataframe"))
        try { assertTrue(LiveParams.decoderParams(ngram = true, eagerSplit = true).splitBlock!!("upvote")) } finally { SplitVocab.set = null }
        assertFalse(SplitVocab.contains("upvote"))
    }
}
