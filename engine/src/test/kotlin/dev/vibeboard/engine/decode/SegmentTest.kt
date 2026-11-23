// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The segmentation: one to four words read from the taps of one token, in one search (docs/engine-decoder.md, "One to four words in one search"). */
class SegmentTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "you" to 1600L, "that" to 1500L, "he" to 1200L, "was" to 1100L, "for" to 1000L, "on" to 900L, "are" to 800L, "with" to 700L,
        "hello" to 400L, "help" to 380L, "hell" to 100L, "halo" to 20L, "don't" to 500L, "its" to 300L, "it's" to 600L, "know" to 450L,
        "cat" to 300L, "cut" to 120L, "cot" to 40L, "car" to 250L, "ice" to 150L, "cream" to 120L, "this" to 650L, "hate" to 90L, "thing" to 200L,
        "into" to 900L, "maybe" to 300L, "may" to 400L, "be" to 1300L, "every" to 200L, "day" to 350L, "everyday" to 30L, "cannot" to 150L, "can" to 900L, "not" to 1400L,
        "world" to 260L, "good" to 500L, "night" to 220L, "see" to 600L, "soon" to 240L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun decoder(p: DecoderParams = DecoderParams()) = Decoder(lex, model, uni, p)

    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    /** letters at their key centres; '_' a space tap that landed just above the bar on v, b or n (by its column); ' ' an omitted space (no tap) */
    private fun type(s: String): Pair<DoubleArray, DoubleArray> {
        val pts = ArrayList<DoubleArray>()
        for (c in s) when (c) {
            ' ' -> {}
            '_' -> pts += doubleArrayOf(540.0, 568.0)
            else -> pts += centre(c)
        }
        return Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    }
    private fun decode(s: String, p: DecoderParams = DecoderParams(), ctx: List<String> = emptyList()) = type(s).let { decoder(p).decode(it.first, it.second, ctx) }

    @Test fun aSpaceTapOnALetterIsABoundary() {
        val r = decode("ice_cream")
        assertEquals("ice cream", r.output)
        assertEquals("t", r.bestMulti!!.bounds)
        assertEquals(2, r.bestMulti!!.words)
    }

    @Test fun anOmittedSpaceIsABoundary() {
        val r = decode("hello world", DecoderParams(pOmitSpace = 0.01))
        assertEquals("helloworld", r.literal)
        assertEquals("hello world", r.output)
        assertEquals("o", r.bestMulti!!.bounds)
    }

    @Test fun threeAndFourWordsWithBothKinds() {
        val three = decode("good_night see")
        assertEquals("good night see", three.bestMulti!!.text)
        assertEquals("to", three.bestMulti!!.bounds)
        val four = decode("see_you in_the", DecoderParams(pOmitSpace = 0.01))
        assertEquals("see you in the", four.output)
        assertEquals("tot", four.bestMulti!!.bounds)
        assertEquals(4, four.bestMulti!!.words)
    }

    @Test fun atMostMaxWords() {
        val r = decode("see_you in_the", DecoderParams(pOmitSpace = 0.01, maxWords = 2))
        assertTrue(r.ranked.all { it.words <= 2 })
        val one = decode("see_you in_the", DecoderParams(maxWords = 1))
        assertTrue(one.ranked.all { it.words == 1 })
        val off = decode("ice_cream", DecoderParams(allowHiddenSpace = false))
        assertTrue(off.ranked.all { it.words == 1 })
    }

    @Test fun compoundsThatAreWordsStayOneWord() {
        // the touches of "into" and "in to" are the same; the omitted space costs its prior, so only the language model could split it: it does not
        for (w in listOf("into", "maybe", "cannot", "everyday", "hello", "cat")) {
            val r = decode(w)
            assertEquals(w, r.output, "a lexicon word typed cleanly is kept: $w")
        }
    }

    @Test fun aSplitNeedsTheMarginOfItsLiteral() {
        // an unknown literal (a name) glued from two words is not split when the reading as two words is weak
        val r = decode("hello world", DecoderParams(pOmitSpace = 0.01, splitMargin = 1000.0))
        assertEquals("helloworld", r.output)
        assertEquals("hello world", r.bestMulti!!.text, "still ranked: the strip may offer it")
    }

    @Test fun theFanOutIsBounded() {
        val r = decode("thecatisthecatisthe", DecoderParams(pOmitSpace = 0.05))
        assertTrue(r.ranked.count { it.words > 1 } <= DecoderParams().segTopK)
    }

    @Test fun theLanguageModelSeesTheRealPreviousWordsAndTheWordsBeforeIt() {
        val seen = ArrayList<List<String>>()
        val lm = object : LanguageModel {
            override val name = "probe"
            override fun score(context: List<String>, candidates: List<String>): DoubleArray { seen += context.toList(); return uni.score(context, candidates) }
        }
        val (x, y) = type("ice_cream")
        Decoder(lex, model, lm).decode(x, y, listOf("an", "old"))
        assertTrue(seen.contains(listOf("an", "old")) && seen.contains(listOf("an", "old", "ice")), "contexts: $seen")
    }

    /** One-word behaviour is unchanged: the one-word hypotheses, their scores and the key prior are those of the decoder without multi-word readings, on random noisy taps. */
    @Test fun oneWordHypothesesAreUnchangedOnARandomSample() {
        val rnd = Random(7)
        val words = lex.words.filter { it.all { c -> c in 'a'..'z' } }
        val noisy = TouchModel.simple(geo, 0.35, tailWeight = 0.1)
        val mass = SubtreeMass.of(uni, lex, chars)
        var multiSeen = 0
        repeat(600) {
            val n = 1 + rnd.nextInt(3)
            val ws = List(n) { words[rnd.nextInt(words.size)] }
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            for ((i, w) in ws.withIndex()) {
                if (i > 0 && rnd.nextBoolean()) { val p = noisy.sample(32, rnd); xs += p[0]; ys += p[1].coerceAtMost(600.0) }
                for (c in w) { val p = noisy.sample(c.code, rnd); xs += p[0]; ys += p[1] }
            }
            if (xs.size > 20) return@repeat
            val x = xs.toDoubleArray(); val y = ys.toDoubleArray()
            val ctx = if (rnd.nextBoolean()) emptyList() else listOf(words[rnd.nextInt(words.size)])
            val a = Decoder(lex, model, uni, DecoderParams(maxWords = 1)); val b = Decoder(lex, model, uni, DecoderParams(pOmitSpace = 0.02))
            val pa = Decoder.PriorRequest(mass); val pb = Decoder.PriorRequest(mass)
            val ra = a.decode(x, y, ctx, prior = pa); val rb = b.decode(x, y, ctx, prior = pb)
            val oa = ra.ranked.filter { it.words == 1 }.map { Pair(it.text, it.score) }
            val ob = rb.ranked.filter { it.words == 1 }.map { Pair(it.text, it.score) }
            assertEquals(oa, ob, "one-word hypotheses of ${ws.joinToString(" ")}")
            assertEquals(KeyPrior.CODES.map { pa.result!!.prob(it) }, KeyPrior.CODES.map { pb.result!!.prob(it) }, "key prior of ${ws.joinToString(" ")}"); assertEquals(pa.result!!.unknownShare, pb.result!!.unknownShare)
            if (rb.bestMulti != null) multiSeen++
            if (rb.ranked[0].words == 1) assertEquals(ra.output, rb.output)
        }
        assertTrue(multiSeen > 100, "multi-word readings were generated: $multiSeen")
    }

    @Test fun noMultiWordReadingForTooFewTaps() {
        assertNull(decode("a").bestMulti)
        assertNotNull(decode("ice_cream").bestMulti)
    }
}
