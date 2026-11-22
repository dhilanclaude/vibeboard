// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.NgramAssetFromCounts
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PredictCoreTest {
    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }

    private fun lexicon(n: Int): Lexicon {
        val words = Array(n) { "x" + ('a' + it % 26) + ('a' + it / 26 % 26) }
        return Lexicon(words, LongArray(n) { (1000 - it).toLong().coerceAtLeast(1) })
    }

    /** every word of the lexicon has the token of its group of [per] words: words 0..per-1 token 0, and so on */
    private fun index(lex: Lexicon, per: Int = 6) = PredictIndex(lex, IntArray(lex.size) { it / per }, perToken = per)

    @Test fun candidatesComeFromTheKeyboardTheTableAndTheModelsOwnTokens() {
        val lex = Lexicon.of("lol" to 500L, "lmao" to 400L, "haha" to 300L, "the" to 900L, "you" to 800L, "yes" to 100L)
        // lol, lmao, haha share the token 7 (class of three), the token 9 is "the"
        val first = IntArray(lex.size) { when (lex.words[it]) { "lol", "lmao", "haha" -> 7; "the" -> 9; else -> 11 } }
        val index = PredictIndex(lex, first)
        val bi = NgramAssetFromCounts.build(listOf("lmao", "you", "yes"), mapOf(Pair("lmao", "you") to 10, Pair("lmao", "yes") to 4))
        val p = Predictor(index, flat, AssetFollowers(NgramAsset.read(bi)), PredictConfig(), display = { it })
        val c = p.gather(listOf("lmao"), listOf(HbCand("haha", true)), listOf(TokenLp(9, -1f), TokenLp(7, -2f)))
        val bySource = c.associate { it.key to it.sources }
        assertTrue(bySource["haha"]!! and Source.HISTORY != 0)
        assertTrue(bySource["you"]!! and Source.TABLE != 0, "the n-gram's followers")
        assertTrue(bySource["the"]!! and Source.MODEL != 0, "words of the model's best tokens")
        assertTrue(bySource["lol"]!! and Source.MODEL != 0)
        // all of them are scored by the model, best three shown
        val lp = DoubleArray(c.size) { i -> if (c[i].key == "you") -1.0 else if (c[i].key == "the") -2.0 else if (c[i].key == "lol") -2.5 else -6.0 }
        val top = p.rank(c, lp)
        assertEquals(3, top.size)
        // haha is a history word: 4 nats behind the model but boosted up to 64x (4.2 nats), so it comes second
        assertEquals(listOf("you", "haha", "the"), top.map { it.display })
    }

    @Test fun keptCandidatesAreBoundedAndHistoryNeverDropped() {
        val lex = lexicon(400)
        val p = Predictor(index(lex), flat, null, PredictConfig(keep = 24, protectHistory = 4))
        val top = (0 until 50).map { TokenLp(it, -1f - it * 0.1f) }
        val hb = listOf(HbCand("xzz", true), HbCand("xyz", true))    // far down the model's list (not in the lexicon's first tokens)
        val c = p.gather(emptyList(), hb, top)
        assertTrue(c.size <= 24, "kept ${c.size}")
        assertTrue(c.any { it.key == "xzz" } && c.any { it.key == "xyz" }, "history candidates are protected")
    }

    @Test fun personalBoostIsBoundedByCapAndFloor() {
        val p = Predictor(index(lexicon(30)), flat, null, PredictConfig(boostCap = 64.0, boostFloor = 0.5))
        val c = Cand("a", "a")
        assertEquals(0.0, p.boostLn(c), "not a history candidate: no boost")
        for (r in 0..20) {
            c.historyRank = r
            val b = p.boostLn(c)
            assertTrue(b <= ln(64.0) + 1e-9 && b >= ln(0.5) - 1e-9, "rank $r boost $b")
        }
        c.historyRank = 0; assertEquals(ln(64.0), p.boostLn(c), 1e-9)
        c.historyRank = 1; assertEquals(ln(32.0), p.boostLn(c), 1e-9)
        c.historyRank = 20; assertEquals(ln(0.5), p.boostLn(c), 1e-9)
    }

    @Test fun aHistoryWordBeatsAModelFavouriteOnlyWithinTheBoost() {
        val lex = Lexicon.of("aa" to 10L, "bb" to 10L, "cc" to 10L, "dd" to 10L)
        val p = Predictor(PredictIndex(lex, IntArray(4) { -1 }), flat, null, PredictConfig())
        val hb = listOf(HbCand("aa", true), HbCand("bb", false), HbCand("cc", false), HbCand("dd", false))
        val c = p.gather(emptyList(), hb, emptyList())
        val lpOf = { k: String, lp: Double -> DoubleArray(c.size) { i -> if (c[i].key == k) lp else -2.0 } }
        // history word 3 nats worse than the model's favourite (< ln 64 = 4.16): the boost makes it first
        val within = p.rank(c, DoubleArray(c.size) { i -> if (c[i].key == "aa") -5.0 else -2.0 })
        assertEquals("aa", within.first().display)
        // 6 nats worse: beyond the cap, the favourite stays first
        val beyond = p.rank(c, DoubleArray(c.size) { i -> if (c[i].key == "aa") -8.0 else -2.0 })
        assertTrue(beyond.first().display != "aa")
        assertEquals(0, within.first().source, "logged as history")
        assertEquals(1, lpOf("bb", -1.0).size - 3)
    }

    @Test fun offensiveWordsAreNeverCandidates() {
        val lex = Lexicon.of("nice" to 10L, "rude" to 10L)
        val p = Predictor(PredictIndex(lex, intArrayOf(5, 5)), flat, null)
        val c = p.gather(emptyList(), listOf(HbCand("rude", true)), listOf(TokenLp(5, -1f)), blocked = { it == "rude" })
        assertEquals(listOf("nice"), c.map { it.key })
    }

    @Test fun wordsTheModelCannotScoreAreDropped() {
        val lex = Lexicon.of("aa" to 10L, "bb" to 10L)
        val p = Predictor(PredictIndex(lex, intArrayOf(1, 1)), flat, null)
        val c = p.gather(emptyList(), emptyList(), listOf(TokenLp(1, -1f)))
        val r = p.rank(c, DoubleArray(c.size) { if (it == 0) Double.NEGATIVE_INFINITY else -3.0 })
        assertEquals(1, r.size)
    }

    @Test fun displayFormsAreScoredAndShown() {
        val lex = Lexicon.of("i" to 10L, "the" to 10L)
        val p = Predictor(PredictIndex(lex, intArrayOf(1, 1)), flat, null, display = { if (it == "i") "I" else it })
        val c = p.gather(emptyList(), emptyList(), listOf(TokenLp(1, -1f)))
        assertTrue(c.any { it.display == "I" && it.key == "i" })
    }

    // ---- the strip

    @Test fun aWordAlreadyShownKeepsItsSlotAndTheBestTakesTheFreeMiddle() {
        // HeliBoard shows "lol" in the middle only; the model's top three are best "haha", then "lol", then "ok": lol stays in the middle
        assertEquals(listOf("haha", "lol", "ok"), StripArranger.arrange(listOf(null, "lol", null), listOf("haha", "lol", "ok")))
        // lol was on the left: it stays left, the best word takes the free middle, the third goes right
        assertEquals(listOf("lol", "haha", "ok"), StripArranger.arrange(listOf("lol", null, null), listOf("haha", "lol", "ok")))
    }

    @Test fun bestInTheMiddleWhenTheMiddleWordChangesOrWasEmpty() {
        assertEquals(listOf("b", "a", "c"), StripArranger.arrange(listOf(null, null, null), listOf("a", "b", "c")))
        // the shown middle word is not among the new top three: the middle is free for the best
        assertEquals(listOf("b", "a", "c"), StripArranger.arrange(listOf("x", "y", "z"), listOf("a", "b", "c")))
        // shown words that stay are in their slots, the others fill the rest with the best first in the middle if free
        assertEquals(listOf("x", "a", "z"), StripArranger.arrange(listOf("x", "y", "z"), listOf("a", "x", "z")))
    }

    @Test fun fewerThanThreeResultsLeaveEmptySlots() {
        assertEquals(listOf(null, "a", null), StripArranger.arrange(listOf(null, null, null), listOf("a")))
        assertEquals(listOf("b", "a", null), StripArranger.arrange(listOf(null, null, null), listOf("a", "b")))
    }

    @Test fun anUnchangedStripStaysTheSame() {
        assertEquals(listOf("b", "a", "c"), StripArranger.arrange(listOf("b", "a", "c"), listOf("a", "b", "c")))
        assertEquals(listOf("b", "a", "c"), StripArranger.arrange(listOf("B", "a", "c"), listOf("a", "b", "c")), "the case of a shown word does not matter")
    }

    // ---- text rules

    @Test fun leadFollowsTheModelsOwnSplit() {
        assertEquals(" ", ContextWords.lead("Hello world "))
        assertEquals("", ContextWords.lead(""))
        assertEquals("", ContextWords.lead("Hello\n"))
        assertEquals("", ContextWords.lead("see (") )
        assertEquals(" ", ContextWords.lead("Hello world."))
    }

    @Test fun lastWordsAreCutAtSentenceEnds() {
        assertEquals(listOf("lmao"), ContextWords.last("Hi. lmao "))
        assertEquals(listOf("you", "lmao"), ContextWords.last("Oh you lmao "))
        assertEquals(emptyList(), ContextWords.last("Hello there. "))
        assertEquals(emptyList(), ContextWords.last("Hello\n"))
        assertEquals(listOf("don't"), ContextWords.last("Wow don’t ").takeLast(1))
        assertEquals(emptyList(), ContextWords.last("call 555 "))
        assertTrue(ContextWords.endsInWord("hel") && !ContextWords.endsInWord("hel ") && ContextWords.endsInWord("don'"))
    }

    @Test fun logBucketsAndPositions() {
        assertEquals(listOf(0, 1, 2, 2, 3, 3, 4, 4, 5), listOf(0, 1, 2, 3, 4, 7, 8, 15, 16).map { LogBuckets.words(it) })
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), listOf(0, 3, 7, 15, 31, 63, 127, 500).map { LogBuckets.tokens(it) })
        assertEquals(listOf(0, 1, 2), listOf(LogBuckets.warmth(false, false), LogBuckets.warmth(false, true), LogBuckets.warmth(true, true)))
        val s = ContextShape.of("Hello world. How are you ", true)
        assertEquals(LogBuckets.words(5), s.field); assertEquals(LogBuckets.words(3), s.sentence)
        assertEquals(6, ContextShape.of("some text ", false).field)
        assertEquals(0, ContextShape.of("", true).field)
    }

    @Test fun followersOfTheAssetAreListedByCount() {
        val bytes = NgramAssetFromCounts.build(listOf("a", "b", "c"), mapOf(Pair("a", "b") to 5, Pair("a", "c") to 9), mapOf(Triple("<s>", "a", "b") to 7))
        val f = AssetFollowers(NgramAsset.read(bytes))
        assertEquals(listOf("c", "b"), f.top(listOf("a"), 0, 5))
        assertEquals(listOf("b", "c"), f.top(listOf("a"), 5, 5), "with one word the trigram context is (sentence start, a): its follower b comes first")
        assertEquals(emptyList(), f.top(listOf("zzz"), 5, 5))
    }
}
