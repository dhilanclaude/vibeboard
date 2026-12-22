// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A word the user types after another again and again must not be pushed off the strip by the model's generic words at the first words of a message
 * (the user's own pairs are most of what is known there), however many different words the user has put after it; mid-sentence the ranking is the old one.
 * Synthetic words and counts only.
 */
class NextWordMixTest {
    private val generic = listOf("the", "and", "you", "so", "to", "it", "that", "is", "a", "of")
    private val others = (0 until 30).map { "o" + ('a' + it / 26) + ('a' + it % 26) }
    private val lex = Lexicon.of(*(generic.mapIndexed { i, w -> w to (5000L - i * 300) } + listOf("hey" to 100L, "bee" to 30L) + others.map { it to 30L }).toTypedArray())
    private val index = PredictIndex(lex, IntArray(lex.size) { it })
    /** the bundled n-gram: generic words likely after anything, the user's words unlikely */
    private val lm = object : LanguageModel {
        override val name = "toy"
        override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { if (candidates[it] in generic) -3.0 - 0.2 * generic.indexOf(candidates[it]) else -12.0 }
    }
    /** the model's whole-word log-probabilities: generic words high, the user's followers very low */
    private fun modelLp(w: String): Double = if (w in generic) -2.0 - 0.25 * generic.indexOf(w) else if (w == "bee") -12.0 else -10.5

    private var seed = 12345L
    private fun rnd(n: Int): Int { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 33) % n).toInt() }

    /** a store that has seen generic text and then, after "hey", each follower in [counts] that many times (the order shuffled) */
    private fun store(counts: Map<String, Int>): PersonalModel {
        val pm = PersonalModel()
        seed = 12345L
        fun sent(vararg w: String) { for (i in w.indices) pm.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        repeat(400) { sent(generic[rnd(10)], generic[rnd(10)], generic[rnd(10)], generic[rnd(10)], generic[rnd(10)]) }
        val plan = ArrayList<String>()
        for ((w, n) in counts) repeat(n) { plan.add(w) }
        plan.shuffle(java.util.Random(7))
        for (f in plan) { sent(generic[rnd(10)], "hey", f); repeat(8) { sent(generic[rnd(10)], generic[rnd(10)], generic[rnd(10)]) } }
        return pm
    }

    /** the model's ranking after "hey" with the keyboard's history words [hist] proposed first, at sentence bucket [bucket] */
    private fun rank(pm: PersonalModel, params: PersonalPredictParams, hist: List<String>, bucket: Int): List<Ranked> {
        val hb = hist.map { HbCand(it, true) } + generic.take(4).map { HbCand(it, false) }
        val p = Predictor(index, lm, null, PredictConfig(), { pm }, { params }) { it }
        val c = p.gather(listOf("hey"), hb, generic.take(8).mapIndexed { i, w -> TokenLp(lex.indexOf(w), -1f - 0.2f * i) })
        return p.rankByBucket(c, DoubleArray(c.size) { modelLp(c[it].key) }, bucket, 40)
    }

    private val today = PersonalPredictParams(lambdaMax = 0.7, k = 4.0, blend = false, mix = true, mixPerType = true)
    private val fanout: Map<String, Int> = linkedMapOf("bee" to 20).also { m -> for (o in others) m[o] = 2 }
    private val multi: Map<String, Int> = linkedMapOf("bee" to 12, others[0] to 8, others[1] to 5).also { m -> for (o in others.drop(2)) m[o] = 1 }

    @Test fun theUsersTopFollowerAmongManyStaysOnTheStripAfterOneWord() {
        val pm = store(fanout)   // 20 of the 80 words after "hey", 31 different followers
        val hist = listOf("bee", others[0], others[1])
        assertTrue(rank(pm, today, hist, 1).take(3).none { it.display == "bee" }, "the mixture as it was: generic words win (the reported switch)")
        assertEquals("bee", rank(pm, PersonalPredict.WITH_MODEL, hist, 1).first().display, "the user's share grows where the model has one word of context")
    }

    @Test fun theUsersSecondAndThirdFollowerBeatGenericWordsWhenTheirCountsAreSolid() {
        val pm = store(multi)   // 12, 8, 5 of 55
        val top = rank(pm, PersonalPredict.WITH_MODEL, listOf("bee", others[0], others[1]), 1).take(3).map { it.display }
        assertEquals("bee", top[0])
        assertTrue(others[0] in top, "the second follower is on the strip: $top")
        assertTrue(rank(pm, today, listOf("bee", others[0], others[1]), 1).take(3).none { it.display == others[0] })
    }

    @Test fun atASentenceStartAndFromTheSecondWordOnTheRankingIsUnchanged() {
        val pm = store(fanout); val hist = listOf("bee", others[0], others[1])
        for (b in listOf(0, 2, 3, 4, 5)) assertEquals(rank(pm, today, hist, b).map { it.display }, rank(pm, PersonalPredict.WITH_MODEL, hist, b).map { it.display }, "bucket $b")
    }

    @Test fun aWordTheUserTypedOnceIsNotForcedOntoTheStrip() {
        val pm = store(mapOf("bee" to 1))
        assertTrue(rank(pm, PersonalPredict.WITH_MODEL, listOf("bee"), 1).take(3).none { it.display == "bee" })
    }

    @Test fun aContextWordWithAnAccentAHyphenOrADigitIsStillAContext() {
        // the store keeps such words, so the pipeline must read them as the context (an empty context read the n-gram's sentence starts)
        assertEquals(listOf("so", "café"), ContextWords.last("So Café "))
        assertEquals(listOf("co-op"), ContextWords.last("the co-op ").takeLast(1))
        assertEquals(listOf("mp3"), ContextWords.last("my mp3 ").takeLast(1))
        assertEquals(listOf("zörp"), ContextWords.last("Zörp "))
        assertEquals(emptyList(), ContextWords.last("write me@x.org "))
        assertEquals(emptyList(), ContextWords.last("great 😀 "))
        assertEquals(emptyList(), ContextWords.last("call 555 "))
    }

    @Test fun theSharePerContextIsTheOneOfTheParameters() {
        val pm = store(fanout)
        val r = rank(pm, PersonalPredict.WITH_MODEL, listOf("bee"), 1).first()
        val p = PersonalPredict.WITH_MODEL
        val c = 80.0; val t = 31.0   // the store's faded counts are a little below the typed ones; the share is within a few percent
        assertEquals(p.lambdaMaxShort * c / (c + p.kShort * t), r.lambda, 0.05)
        assertTrue(rank(pm, PersonalPredict.WITH_MODEL, listOf("bee"), 4).first().lambda < r.lambda, "mid-sentence the old, smaller share")
    }
}
