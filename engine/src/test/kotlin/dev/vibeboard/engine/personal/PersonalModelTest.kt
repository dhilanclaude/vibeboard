// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** All text here is synthetic. */
class PersonalModelTest {
    private val hour = 500_000L

    private fun learn(m: PersonalModel, text: String, h: Long = hour) {
        val r = PersonalRecorder { w, c1, c2, restored -> m.observe(w, c1, c2, h); if (restored) m.markKnown(w) }
        var prev: String? = null
        for (w in text.split(' ')) { r.onLearn(w, prev); prev = w }
        r.endOfField()
    }

    @Test fun filterKeepsWordsAndDropsSecretsAndNumbers() {
        for (w in listOf("hello", "Don't", "re-use", "mp3", "4g", "naïve", "I")) assertNotNull(PersonalFilter.accept(w), w)
        assertEquals("don't", PersonalFilter.accept("Don’t"))
        for (w in listOf("12", "2024", "3.50", "a1234", "abc12345", "pass1word", "x@y.z", "me@host", "https://a", "a://b", "1st2nd3rd",
                "aBcDeFgH", "averyveryverylongtokenthatgoeson", "foo_bar", "a/b", "#tag", "-dash", "")) assertNull(PersonalFilter.accept(w), w)
    }

    @Test fun keptDeletedAndCorrected() {
        val kept = ArrayList<String>()
        val r = PersonalRecorder { w, c1, _, restored -> kept.add((if (c1 == null) w else "$c1>$w") + if (restored) "!" else "") }
        r.onLearn("see", null)
        assertEquals(emptyList(), kept)                   // pending, not kept yet
        r.onLearn("yuo", "see")                           // "see" kept when the next word comes
        assertEquals(listOf("see"), kept)
        r.onUnlearn("yuo")                                // Backspace into it right away: never kept
        r.onLearn("you", "see")                           // the corrected word is learned instead, linked to "see"
        r.onLearn("soon", "you")
        r.endOfField()
        assertEquals(listOf("see", "see>you", "you>soon"), kept)
        kept.clear()
        r.onLearn("next", null); r.onLearn("field", "unrelated")   // the keyboard's previous word is not ours: no link
        r.onLearn("secret", "field"); r.onLearn("abc12345", "secret"); r.onLearn("after", "abc12345")
        r.endOfField()
        assertEquals(listOf("next", "field", "field>secret", "after"), kept)
        kept.clear()
        r.onLearn("i", null); r.onLearn("sea", "i"); r.onLearn("see", "i"); r.onLearn("it", "see"); r.endOfField()   // "sea" deleted without an unlearn, "see" typed in its place
        assertEquals(listOf("i", "i>see", "see>it"), kept)
        kept.clear()
        r.onLearn("very", null); r.onLearn("very", "very"); r.onLearn("good", "very"); r.endOfField()                 // a repeated word is not a replacement
        assertEquals(listOf("very", "very>very", "very>good"), kept)
        kept.clear()
        r.onLearn("teh", "a"); r.onLearn("teh", "a"); r.onLearn("cat", "teh"); r.endOfField()                          // committed twice at the same place: once
        assertEquals(listOf("teh", "teh>cat"), kept)
        kept.clear()
        r.onLearn("dropped", null); r.reset(); r.endOfField()
        assertEquals(emptyList(), kept)
    }


    @Test fun aWordIsKnownAtItsSecondKeptUseOrAtOnceWhenRestored() {
        val m = PersonalModel()
        assertFalse(m.observe("zorp", null, null, hour))
        assertEquals(-1, m.userF("zorp"), "kept once: counted, not known (an unnoticed typo must not become protected)")
        assertTrue(m.countOf("zorp") > 0)
        val trie = ArrayList<String>(); m.forEachWord { w, _ -> trie.add(w) }
        assertTrue("zorp" !in trie)
        assertTrue(m.observe("zorp", null, null, hour), "the second use makes it known")
        assertTrue(m.userF("zorp") >= 100)
        m.forEachWord { w, _ -> trie.add(w) }
        assertTrue("zorp" in trie)
        m.observe("blarg", null, null, hour)
        assertTrue(m.markKnown("blarg"))
        assertTrue(m.userF("blarg") >= 100)
        assertFalse(m.markKnown("blarg"))
        // the restore path of the recorder: kept at once, the commit of the same word at its place is not a second use
        val kept = ArrayList<String>()
        val r = PersonalRecorder { w, c1, _, restored -> kept.add((if (c1 == null) w else "$c1>$w") + if (restored) "!" else "") }
        r.onLearn("so", null); r.onLearn("teh", "so", restored = true)
        assertEquals(listOf("so", "so>teh!"), kept)
        r.onLearn("teh", "so"); r.onLearn("cat", "teh"); r.endOfField()
        assertEquals(listOf("so", "so>teh!", "teh>cat"), kept)
    }
    @Test fun triplesNeedTheirContextPair() {
        val m = PersonalModel(PersonalParams(halfLifeWords = Double.POSITIVE_INFINITY))
        learn(m, "see you soon")
        learn(m, "see you soon")
        assertEquals(2.0, m.countOf("soon"), 1e-9)
        assertEquals(2.0, m.countOf("soon", "you"), 1e-9)
        assertEquals(2.0, m.countOf("soon", "you", "see"), 1e-9)
        val c = m.counts(); assertEquals(3, c.words); assertEquals(2, c.pairs); assertEquals(1, c.triples)
    }

    @Test fun fadingHalvesACountAfterTheHalfLife() {
        val m = PersonalModel(PersonalParams(halfLifeWords = 10.0))
        learn(m, "zebra")
        assertEquals(1.0, m.countOf("zebra"), 1e-9)
        learn(m, (1..10).joinToString(" ") { "word" })
        assertEquals(0.5, m.countOf("zebra"), 1e-6)
        m.compact(hour)                                   // rebasing changes nothing visible
        assertEquals(0.5, m.countOf("zebra"), 1e-6)
    }

    @Test fun forgetByHourSubtractsExactly() {
        val m = PersonalModel(PersonalParams(halfLifeWords = Double.POSITIVE_INFINITY))
        learn(m, "good morning to you", hour)
        learn(m, "good morning again", hour + 1)
        assertEquals(2.0, m.countOf("morning", "good"), 1e-9)
        m.forgetSince(hour + 1)
        assertEquals(1.0, m.countOf("morning", "good"), 1e-9)
        assertEquals(0.0, m.countOf("again"), 1e-9)
        assertEquals(1.0, m.countOf("you", "to", "morning"), 1e-9)
        assertEquals(setOf(hour), m.bucketHours())
        m.forgetSince(hour - 24)
        assertTrue(m.isEmpty())
    }

    @Test fun removeWordTakesItsSequences() {
        val m = PersonalModel()
        learn(m, "call me later"); learn(m, "call me later"); learn(m, "tell me now")
        assertTrue(m.removeWord("me"))
        assertEquals(0.0, m.countOf("me"))
        assertEquals(0.0, m.countOf("later", "me"))
        assertEquals(0, m.counts().pairs)
        assertEquals(0, m.counts().triples)
        assertTrue(m.countOf("call") > 0)
        assertEquals(emptyList(), m.continuations(listOf("call"), 3))
    }

    @Test fun compactionDropsOneOffsAfterAWeekAndOldBuckets() {
        val m = PersonalModel(PersonalParams(halfLifeWords = Double.POSITIVE_INFINITY))
        learn(m, "nice to meet"); learn(m, "nice to meet")
        learn(m, "once only pair")
        m.compact(hour + 24 * 3)
        assertTrue(m.countOf("pair", "only") > 0)         // within the week
        assertTrue(m.bucketHours().isEmpty())             // the hourly buckets are gone after 25 hours
        m.compact(hour + 24 * 9)
        assertEquals(0.0, m.countOf("pair", "only"))
        assertEquals(2.0, m.countOf("meet", "to", "nice"), 1e-9)
        assertEquals(1.0, m.countOf("once"), 1e-9)        // words stay
    }

    @Test fun roundTripWithAndWithoutBuckets() {
        val m = PersonalModel(PersonalParams(halfLifeWords = 1000.0))
        learn(m, "the quick brown fox"); learn(m, "the quick brown dog", hour + 1)
        val full = PersonalModel(PersonalParams(halfLifeWords = 1000.0)).also { assertTrue(it.mergeOlder(m.encode(withBuckets = true))) }
        val transport = PersonalModel(PersonalParams(halfLifeWords = 1000.0)).also { assertTrue(it.mergeOlder(m.encode(withBuckets = false))) }
        for (x in listOf(full, transport)) {
            assertEquals(m.countOf("brown", "quick", "the"), x.countOf("brown", "quick", "the"), 1e-5)
            assertEquals(m.counts().pairs, x.counts().pairs)
        }
        assertEquals(setOf(hour, hour + 1), full.bucketHours())
        assertTrue(transport.bucketHours().isEmpty())
        assertFalse(PersonalModel().mergeOlder(byteArrayOf(1, 2, 3)))
    }

    @Test fun weightIsOneWhenEmptyAndFollowsRepeats() {
        val m = PersonalModel(PersonalParams(halfLifeWords = Double.POSITIVE_INFINITY, cap = 50.0, floor = 0.5, pseudoWords = 0.0, pseudoContext = 0.0))
        val cands = listOf("soon", "later", "there")
        val bg = doubleArrayOf(ln(0.01), ln(0.02), ln(0.05))
        val uni = doubleArrayOf(ln(1e-4), ln(2e-4), ln(1e-3))
        assertNull(m.lnWeights(listOf("see", "you"), cands, bg, uni))
        repeat(5) { learn(m, "see you soon") }
        learn(m, "over there")
        val w = m.lnWeights(listOf("see", "you"), cands, bg, uni)!!
        assertTrue(w[0] > ln(2.0), "a repeated continuation is boosted: ${w[0]}")
        assertTrue(w[1] < 0.0 && w[2] < 0.0)
        for (x in w) assertTrue(x <= ln(50.0) + 1e-9 && x >= ln(0.5) - 1e-9)
        // normalized: the background mass of the candidates is kept (as far as the bounds allow)
        val before = bg.sumOf { exp(it) }; val after = bg.indices.sumOf { exp(bg[it] + w[it]) }
        assertTrue(abs(after - before) / before < 0.5, "$before $after")
    }

    @Test fun personalLmRaisesOwnWordsOutsideTheLexicon() {
        val lex = Lexicon(arrayOf("the", "cat", "car"), longArrayOf(500_000_000, 1_000_000, 2_000_000))
        val base = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { if (candidates[it] == "zorp") -25.0 else ln(0.01) } }
        val m = PersonalModel()
        repeat(3) { learn(m, "the zorp") }
        var on = true
        val lm = PersonalLm(base, { w -> if (lex.indexOf(w) >= 0) lex.lp[lex.indexOf(w)] else -25.0 }, lex) { if (on) m else null }
        val s = lm.score(listOf("the"), listOf("cat", "zorp", "car"))
        assertTrue(s[1] > s[0], "the user's own word after 'the' beats the background's: ${s.toList()}")
        assertTrue(lm.logCodeOf("zorp") > 10)
        // the background part of the latest call, for the decoder's Hypothesis.lmBase
        assertEquals(base.score(listOf("the"), listOf("cat", "zorp", "car")).toList(), lm.lastBase!!.toList())
        on = false
        assertEquals(base.score(listOf("the"), listOf("cat", "zorp", "car")).toList(), lm.score(listOf("the"), listOf("cat", "zorp", "car")).toList())
    }

    @Test fun predictorUsesThePersonalWeightInsteadOfTheBoost() {
        val words = arrayOf("you", "soon", "later", "there", "again")
        val lex = Lexicon(words, longArrayOf(5000, 300, 400, 900, 500))
        val flat = object : LanguageModel { override val name = "t"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { i -> lex.indexOf(candidates[i]).let { j -> if (j >= 0) lex.lp[j] else -20.0 } } }
        val index = PredictIndex(lex, IntArray(words.size) { -1 })
        val m = PersonalModel()
        repeat(4) { learn(m, "see you soon") }
        val off = Predictor(index, flat, null)
        val on = Predictor(index, flat, null, personal = { m })
        val hb = listOf(HbCand("later", true), HbCand("there", false), HbCand("again", false))
        val ctx = listOf("see", "you")
        val gOff = off.gather(ctx, hb, emptyList()); val gOn = on.gather(ctx, hb, emptyList())
        val lpOff = DoubleArray(gOff.size) { -3.0 }; val lpOn = DoubleArray(gOn.size) { -3.0 }
        assertEquals("later", off.rank(gOff, lpOff, 3).first().display)     // the old history boost
        assertTrue(gOff.none { it.key == "soon" })
        val best = on.rank(gOn, lpOn, 3).first()
        assertEquals("soon", best.display)                                     // the personal continuation, by its weight
        assertTrue(best.personalCode > 10)
        assertEquals(3, best.source)
    }
}
