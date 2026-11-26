// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The spelling channel (docs/engine-decoder.md, section "Spelling mistakes as edits of the channel"): its fit from the counts and its moves in the search. */
class SpellingChannelTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "it" to 1800L, "you" to 1600L, "that" to 1500L,
        "tomorrow" to 300L, "definitely" to 200L, "separate" to 150L, "receive" to 150L, "weird" to 100L, "wired" to 100L, "occasion" to 60L,
        "cat" to 300L, "cut" to 120L, "car" to 250L, "hello" to 400L, "help" to 380L)
    private val uni = UnigramLm(lex, CharModel(lex.words))
    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun type(word: String): Pair<DoubleArray, DoubleArray> = Pair(DoubleArray(word.length) { centre(word[it])[0] }, DoubleArray(word.length) { centre(word[it])[1] })
    private fun params(ch: SpellingChannel?, flat: SpellingModel? = null) =
        DecoderParams(alpha = 1.6, margin = 3.0, beam = 32, spelling = flat, channel = ch, unknownMargin = 2.0)
    private fun dec(ch: SpellingChannel? = SpellingChannel.DEFAULT, flat: SpellingModel? = null) = Decoder(lex, model, uni, params(ch, flat))
    private fun score(r: DecodeResult, t: String) = r.ranked.first { it.text == t }.score

    @Test fun theChannelIsAProbabilityPerOpportunityScaledByTheRate() {
        val c1 = SpellingChannel.fromCounts(0.1); val c2 = SpellingChannel.fromCounts(0.2)
        for (k in c1.sub.indices) assertEquals(2 * c1.sub[k], c2.sub[k], 1e-12)
        for (x in 0 until 26) {
            assertEquals(0.0, c1.sub[x * 26 + x], "no substitution of a letter by itself")
            assertTrue(c1.del[x] in 0.0..0.1 && c1.ins[x] in 0.0..0.1 && c1.delDbl[x] in 0.0..0.1 && c1.insDbl[x] in 0.0..0.1)
        }
        // every letter can be substituted, omitted and doubled (shrinkage toward the class): nothing is impossible
        assertTrue((0 until 26).all { x -> (0 until 26).all { y -> x == y || c1.sub[x * 26 + y] > 0 } })
        // the data: a vowel for a vowel (i for a, a for i) is far likelier than a consonant for a distant consonant (q for m)
        fun s(x: Char, y: Char) = c1.sub[(x - 'a') * 26 + (y - 'a')]
        assertTrue(s('i', 'a') > 20 * s('m', 'q'), "${s('i', 'a')} vs ${s('m', 'q')}")
        // a doubled letter is omitted far more often than a single one (per opportunity)
        val l = 'l' - 'a'
        assertTrue(c1.delDbl[l] > 5 * c1.del[l])
        // the first letter is rarely misspelled; i and e swap far more often than other pairs
        assertTrue(c1.first.all { it in 0.0..1.0 } && c1.first[SpellingChannel.DEL] < 0.3)
        assertTrue(c1.swapIe > 5 * c1.swap)
    }

    @Test fun commonMisspellingsAreRepairedOnCleanTaps() {
        val d = dec(SpellingChannel.fromCounts(0.3))
        for ((typo, right) in listOf("definately" to "definitely", "recieve" to "receive", "seperate" to "separate", "ocasion" to "occasion")) {
            val (x, y) = type(typo)
            assertEquals(right, d.decode(x, y, emptyList()).output, typo)
        }
    }

    @Test fun theEditsOfAReadingAreReported() {
        val d = dec(SpellingChannel.fromCounts(0.3))
        val (x, y) = type("definately")
        val e = d.editsOf(x, y, "definitely")
        assertNotNull(e); assertEquals(1, e.size)
        assertEquals(SpellEdit.SUB, e[0].kind); assertEquals('i' - 'a', e[0].x); assertEquals('a' - 'a', e[0].y); assertEquals(5, e[0].pos)
        assertTrue(e[0].spelling); assertEquals("a for i (spelling)", e[0].describe())
        val (x2, y2) = type("tommorow")
        val e2 = d.editsOf(x2, y2, "tomorrow")!!
        assertEquals(listOf(SpellEdit.EXTRA, SpellEdit.OMIT), e2.map { it.kind }, e2.joinToString { it.describe() })
        assertEquals(emptyList(), d.editsOf(type("hello").first, type("hello").second, "hello"))
        assertNull(d.editsOf(x, y, "cat"), "more than two edits: no alignment")
        // a swap of i and e
        val e3 = d.editsOf(type("wierd").first, type("wierd").second, "weird")!!
        assertEquals(SpellEdit.SWAP, e3.single().kind); assertEquals("ie for ei (spelling)", e3.single().describe())
    }

    @Test fun anInsertedLettersTapIsEvidenceForItsKey() {
        // "tommorow": the extra m is a tap on m; the same extra tap far from m (on q) is not the doubling the channel prices
        val d = dec(SpellingChannel.fromCounts(0.3))
        val (x, y) = type("tommorow")
        val r1 = d.decode(x, y, emptyList())
        val (x2, y2) = type("tomqorow")   // the extra tap on q, not a second m
        val r2 = d.decode(x2, y2, emptyList())
        assertTrue(score(r1, "tomorrow") - r1.ranked.first { it.isLiteral }.score > score(r2, "tomorrow") - r2.ranked.first { it.isLiteral }.score)
    }

    @Test fun theChannelOffIsTheFlatModelExactly() {
        val a = Decoder(lex, model, uni, params(null, SpellingModel.default(0.03)))
        val b = Decoder(lex, model, uni, params(null, SpellingModel.default(0.03)))
        val c = Decoder(lex, model, uni, params(SpellingChannel.DEFAULT, SpellingModel.default(0.03)))
        val rnd = java.util.Random(3)
        for (w in listOf("definately", "tommorow", "hrllo", "teh", "cst", "seperate")) {
            val (x, y) = type(w)
            for (i in x.indices) { x[i] += rnd.nextGaussian() * 10; y[i] += rnd.nextGaussian() * 10 }
            val ra = a.decode(x, y, emptyList()); val rb = b.decode(x, y, emptyList())
            assertEquals(ra.ranked.map { it.text to it.score }, rb.ranked.map { it.text to it.score })
            // decoding with the channel in between leaves the flat decoder's results unchanged (no state shared between decoders)
            c.decode(x, y, emptyList())
            assertEquals(ra.ranked.map { it.text to it.score }, a.decode(x, y, emptyList()).ranked.map { it.text to it.score })
        }
    }

    @Test fun aWordTypedRightStaysAndANameIsNotChanged() {
        val d = dec(SpellingChannel.fromCounts(0.3))
        for (w in listOf("tomorrow", "definitely", "hello", "cat")) assertEquals(w, d.decode(type(w).first, type(w).second, emptyList()).output)
        // a string the user's dictionaries know (a name) is kept like a word
        val (x, y) = type("seperate")
        assertEquals("seperate", d.decode(x, y, emptyList(), UserWords.lpOf(lex, 150)).output)
    }

    @Test fun theSearchStaysWithinTheEditLimitAndIsDeterministic() {
        val d = dec(SpellingChannel.fromCounts(0.3))
        val (x, y) = type("deffinatly")   // three edits from definitely
        val r1 = d.decode(x, y, emptyList()); val r2 = d.decode(x, y, emptyList())
        assertEquals(r1.ranked.map { it.text to it.score }, r2.ranked.map { it.text to it.score })
        assertTrue(r1.ranked.none { it.text == "definitely" })
        assertTrue(ln(SpellingChannel.fromCounts(0.3).sub[('i' - 'a') * 26 + ('a' - 'a')]) < 0)
    }
}
