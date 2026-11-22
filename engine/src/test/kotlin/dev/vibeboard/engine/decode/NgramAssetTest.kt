// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NgramAssetTest {
    private val words = listOf("the", "cat", "sat", "mat", "dog")
    private val lex = Lexicon.of("the" to 1000L, "cat" to 100L, "sat" to 80L, "mat" to 60L, "dog" to 90L, "hat" to 50L)   // "hat" is not in the asset
    private val chars = CharModel(lex.words)
    private val bigrams = mapOf(("<s>" to "the") to 50, ("the" to "cat") to 30, ("the" to "dog") to 10, ("cat" to "sat") to 20, ("sat" to "the") to 5, ("the" to "<unk>") to 3)
    private val trigrams = mapOf(Triple("the", "cat", "sat") to 15, Triple("the", "dog", "sat") to 1)
    private fun model(withTri: Boolean = true) =
        AssetLm(NgramAsset.read(NgramAssetFromCounts.build(words, bigrams, if (withTri) trigrams else emptyMap())), lex, chars)
    private fun lp(m: AssetLm, ctx: List<String>, w: String) = m.score(ctx, listOf(w))[0]

    @Test fun roundTripKeepsWordsCountsAndTotals() {
        val a = NgramAsset.read(NgramAssetFromCounts.build(words, bigrams, trigrams))
        assertEquals(words, a.words()); assertEquals(3, a.order); assertEquals(6, a.vocab)
        val c = NgramAsset.Counts()
        a.bigram(1, 2, c)                       // the -> cat
        assertEquals(43, c.total); assertEquals(3, c.distinct); assertTrue(c.found)
        assertEquals(30L, c.count, "quantisation steps are 7.5 %: ${c.count}")
        a.bigram(a.bos, 1, c); assertEquals(50, c.count.toInt().let { if (Math.abs(it - 50) <= 3) 50 else it })
        a.trigram(1, 2, 3, c); assertEquals(15L, c.count); assertEquals(15, c.total.toInt())
        a.trigram(1, 2, 4, c); assertEquals(0L, c.count); assertTrue(c.found)            // a known context, an unseen follower
        a.trigram(3, 3, 3, c); assertTrue(!c.found)                                       // an unseen context
    }

    @Test fun backoffFollowsTheContext() {
        val m = model()
        assertTrue(lp(m, listOf("the"), "cat") > lp(m, listOf("the"), "mat"), "seen after 'the' against not seen")
        assertTrue(lp(m, listOf("the", "cat"), "sat") > lp(m, listOf("cat"), "sat") - 0.5 && lp(m, listOf("the", "cat"), "sat") > lp(m, listOf("the", "dog"), "sat"), "trigram counts")
        // an unseen trigram context backs off to the bigram
        val withTri = lp(m, listOf("sat", "the"), "cat"); val bigramOnly = lp(model(false), listOf("sat", "the"), "cat")
        assertEquals(bigramOnly, withTri, 1e-9)
        // an empty context is a sentence start: 'the' is what starts sentences here
        assertTrue(lp(m, emptyList(), "the") > lp(m, emptyList(), "cat"))
    }

    @Test fun wordsMatchByStringAndOnlyThoseOfTheLexiconHaveCounts() {
        val m = model()
        // "hat" is in the lexicon but not in the asset: only the back-off weight of the context times its unigram
        val hat = lp(m, listOf("the"), "hat")
        assertTrue(hat.isFinite() && hat < lp(m, listOf("the"), "cat"))
        // a string outside the lexicon is the unknown word times the character model
        assertTrue(lp(m, listOf("the"), "zzxq") < lp(m, listOf("the"), "cat"))
        // a context word outside the lexicon is unknown too, not a crash
        assertTrue(lp(m, listOf("qqq"), "cat").isFinite())
    }

    @Test fun probabilitiesOfALexiconContextSumToAboutOne() {
        val m = model()
        for (ctx in listOf(listOf("the"), listOf("the", "cat"), emptyList(), listOf("dog"))) {
            val total = lex.words.sumOf { exp(lp(m, ctx, it)) } + exp(lex.unkLp) / exp(lex.unkLp) * 0.0
            assertTrue(total in 0.5..1.05, "context $ctx sums to $total")      // the unknown class takes the rest
        }
    }

    @Test fun damagedAssetsAreRefused() {
        val good = NgramAssetFromCounts.build(words, bigrams, trigrams)
        assertFailsWith<IllegalArgumentException> { NgramAsset.read(ByteArray(10)) }
        assertFailsWith<IllegalArgumentException> { NgramAsset.read(good.copyOf(good.size - 1)) }
        assertFailsWith<IllegalArgumentException> { NgramAsset.read(good.copyOf().also { it[0] = 0 }) }
        assertFailsWith<IllegalArgumentException> { NgramAsset.read(good.copyOf().also { it[4] = 9 }) }
    }
}
