// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.NgramAssetFromCounts
import dev.vibeboard.engine.personal.PersonalModel
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersonalPredictTest {
    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val pp = PersonalPredictParams(lambdaMax = 0.7, k = 2.0)

    /** a store that learned [sentences] (every word kept, one hour) */
    private fun store(vararg sentences: String): PersonalModel {
        val m = PersonalModel()
        for (s in sentences) { val w = s.split(' '); for (i in w.indices) m.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        return m
    }

    @Test fun aWordSeenOnceIsNeverLiftedNorACandidate() {
        val m = store("lmao zzq", "lmao xd", "lmao xd", "so xd")
        // zzq: kept once; xd: kept three times
        assertEquals(listOf("xd"), m.continuations(listOf("lmao"), 6, knownOnly = true))
        assertTrue("zzq" in m.continuations(listOf("lmao"), 6), "without the rule (the decoder's key prior) every follower")
        val u = m.userNext(listOf("lmao"), listOf("zzq", "xd", "the"), 0.7, 2.0, 0.0, 3000.0)!!
        assertEquals(0.0, u.p[0]); assertTrue(u.p[1] > 0.3); assertEquals(0.0, u.p[2])
        assertEquals(1, u.level)
        val f = PersonalPredict.factors(m, listOf("lmao"), listOf("zzq", "xd", "the"), doubleArrayOf(-5.0, -5.0, -5.0), pp)!!
        assertFalse(f.lifted[0]); assertTrue(f.lifted[1]); assertFalse(f.lifted[2])
        assertEquals(0, f.logCode(0)); assertTrue(f.logCode(1) > 10)
        // a word the store has nothing on keeps (1 - lambda) of its probability: all of them alike, their order is unchanged
        assertTrue(abs(f.lnF[0] - f.lnF[2]) < 1e-12); assertTrue(f.lnF[0] < 0)
        val r = PersonalPredict.rankTable(listOf("lmao"), emptyList(), null, flat, null, m, pp)
        assertEquals(listOf("xd"), r.map { it.key }, "only known words come from the store")
    }

    @Test fun theShareGrowsWithHowOftenTheUserContinuedTheWord() {
        val once = store("lmao xd", "so xd")
        val often = store("lmao xd", "lmao xd", "lmao xd", "lmao xd", "lmao xd", "lmao xd")
        val a = once.userNext(listOf("lmao"), listOf("xd"), 0.7, 2.0, 0.0, 3000.0)!!
        val b = often.userNext(listOf("lmao"), listOf("xd"), 0.7, 2.0, 0.0, 3000.0)!!
        assertTrue(abs(a.lambda - 0.7 * 1 / 3.0) < 1e-3, "lambda = lambdaMax c / (c + k), c = 1")
        assertTrue(abs(b.lambda - 0.7 * 6 / 8.0) < 1e-3)
        // no followers of the last word: the words-only share (0 by default)
        assertEquals(0.0, often.userNext(listOf("hello"), listOf("xd"), 0.7, 2.0, 0.0, 3000.0)!!.lambda)
        assertTrue(often.userNext(listOf("hello"), listOf("xd"), 0.7, 2.0, 0.2, 3000.0)!!.lambda > 0)
    }

    @Test fun triplesComeBeforePairs() {
        val m = store("so lmao xd", "so lmao xd", "no lmao ok", "no lmao ok", "no lmao ok")
        // after "lmao" the user typed ok more often, after "so lmao" always xd
        assertEquals(listOf("ok", "xd"), m.continuations(listOf("lmao"), 6, knownOnly = true))
        assertEquals(listOf("xd", "ok"), m.continuations(listOf("so", "lmao"), 6, knownOnly = true))
        val u = m.userNext(listOf("so", "lmao"), listOf("xd", "ok"), 0.7, 2.0, 0.0, 3000.0)!!
        assertEquals(2, u.level); assertTrue(u.p[0] > u.p[1])
    }

    @Test fun theStoresWordsComeBeforeTheTablesWhenTheUserRepeatsThem() {
        val lex = Lexicon.of("lmao" to 400L, "you" to 800L, "yes" to 100L, "ok" to 90L, "no" to 80L, "xd" to 5L)
        val bi = NgramAssetFromCounts.build(listOf("lmao", "you", "yes", "ok", "no", "xd"), mapOf(Pair("lmao", "you") to 10, Pair("lmao", "yes") to 4, Pair("lmao", "ok") to 3, Pair("lmao", "no") to 2))
        val followers = AssetFollowers(NgramAsset.read(bi))
        val table = object : LanguageModel { override val name = "t"; override fun score(context: List<String>, candidates: List<String>) =
            DoubleArray(candidates.size) { when (candidates[it]) { "you" -> ln(0.5); "yes" -> ln(0.2); "ok" -> ln(0.1); "no" -> ln(0.05); else -> ln(0.001) } } }
        val m = store("lmao xd", "lmao xd", "lmao xd")
        val plain = PersonalPredict.rankTable(listOf("lmao"), emptyList(), followers, table, lex, null, null)
        assertEquals("you", plain.first().key); assertTrue(plain.none { it.lifted })
        val r = PersonalPredict.rankTable(listOf("lmao"), listOf(HbCand("yes", false)), followers, table, lex, m, pp)
        assertEquals("xd", r.first().key); assertTrue(r.first().lifted)
        assertTrue(r.first().byStore, "the n-gram alone would not have shown it"); assertTrue(PersonalPredict.replacesStrip(r)); assertTrue(r.first().code > 10)
        assertFalse(PersonalPredict.replacesStrip(plain))
        // the store has words but nothing on this context: the n-gram's best stay, the keyboard's strip is not replaced
        val other = PersonalPredict.rankTable(listOf("lmao"), emptyList(), followers, table, lex, store("so ok", "so ok"), pp)
        assertEquals(plain.map { it.key }, other.map { it.key }); assertFalse(PersonalPredict.replacesStrip(other))
        assertEquals(0, r.first { it.key == "yes" }.hbRank)
        // the offensive-word filter applies to the store's words too
        assertTrue(PersonalPredict.rankTable(listOf("lmao"), emptyList(), followers, table, lex, m, pp, blocked = { it == "xd" }).none { it.key == "xd" })
        // an empty store changes nothing
        assertEquals(plain.map { it.key }, PersonalPredict.rankTable(listOf("lmao"), emptyList(), followers, table, lex, PersonalModel(), pp).map { it.key })
        assertNull(PersonalPredict.factors(PersonalModel(), listOf("lmao"), listOf("xd"), doubleArrayOf(-5.0), pp))
    }

    @Test fun thePipelineUsesTheFactorInsteadOfTheWeightWhenSwitchedOn() {
        val lex = Lexicon.of("lmao" to 400L, "you" to 800L, "yes" to 100L, "xd" to 5L, "zzq" to 5L)
        val index = PredictIndex(lex, IntArray(lex.size) { it })
        val m = store("lmao xd", "lmao xd", "lmao xd", "lmao zzq")
        var on: PersonalPredictParams? = pp
        val p = Predictor(index, flat, null, PredictConfig(), { m }, { on }) { it }
        val c = p.gather(listOf("lmao"), emptyList(), emptyList())
        assertEquals(listOf("xd"), c.filter { it.sources and Source.PERSONAL != 0 }.map { it.key }, "known continuations only")
        val f = PersonalPredict.factors(m, listOf("lmao"), c.map { it.key }, DoubleArray(c.size) { -5.0 }, pp)!!
        for ((i, x) in c.withIndex()) assertTrue(abs(x.personalLn - f.lnF[i]) < 1e-9)
        val top = p.rank(c, DoubleArray(c.size) { -3.0 })
        assertEquals("xd", top.first().display)
        // switched off: the store's weight and every continuation, as before
        on = null
        val c2 = p.gather(listOf("lmao"), emptyList(), emptyList())
        assertTrue(c2.any { it.key == "zzq" && it.sources and Source.PERSONAL != 0 })
        // the model's settings: the store's weight as before, but only known words among its continuations
        on = PersonalPredict.WITH_MODEL
        val c3 = p.gather(listOf("lmao"), listOf(HbCand("you", false)), emptyList())
        assertFalse(c3.any { it.key == "zzq" })
        assertTrue(c3.single { it.key == "xd" }.let { it.sources and Source.PERSONAL != 0 && it.personalLn > 0 })
    }

    @Test fun topWordsAreKnownWordsByCount() {
        val m = store("a b c", "a b", "a z", "q")
        assertEquals(listOf("a", "b"), m.topWords(5))
    }
}
