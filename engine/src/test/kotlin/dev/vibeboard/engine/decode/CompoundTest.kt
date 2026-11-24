// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hyphens (docs/engine-decoder.md, section "Hyphens"): typed compounds decided side by side, hyphenated dictionary words as candidates. Synthetic words. */
class CompoundTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of("the" to 100000L, "is" to 50000L, "self" to 3000L, "esteem" to 2000L, "technical" to 2500L, "non" to 800L, "well" to 20000L,
        "known" to 9000L, "shirt" to 1500L, "email" to 4000L, "mail" to 3000L, "cat" to 3000L, "real" to 6000L, "time" to 30000L, "of" to 90000L)
    private val chars = CharModel(lex.words)
    private val compounds = CompoundLexicon.build(lex, Compounds.collect(listOf("well-known" to 100, "e-mail" to 108, "T-shirt" to 104, "self-esteem" to 86, "vis-à-vis" to 95)))!!
    private fun decoder(p: DecoderParams = DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0)) =
        Decoder(lex, model, UnigramLm(lex, chars), p).also { it.compounds = compounds }
    private fun centre(c: Char) = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    /** taps at the centres of the letters of [word] (hyphens and apostrophes are no taps) */
    private fun type(word: String): Pair<DoubleArray, DoubleArray> {
        val pts = word.filter { it in 'a'..'z' }.map { centre(it) }
        return Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    }

    @Test fun sidesOfATypedCompound() {
        assertEquals(listOf("non", "technical"), Compounds.parts("non-technical"))
        assertEquals(listOf("Jean", "Luc"), Compounds.parts("Jean-Luc"))
        assertEquals(listOf("non", ""), Compounds.parts("non-"), "a trailing hyphen: still typing")
        assertEquals(listOf("a", "b", "c", "d"), Compounds.parts("a-b-c-d"))
        assertEquals(listOf("rock", "n'roll"), Compounds.parts("rock-n'roll"))
        for (s in listOf("3-4", "covid-19", "-v", "--force", "a--b", "a-b-c-d-e", "word", "foo_bar-baz", "x-", "-", "a-'b")) {
            if (s == "x-") assertEquals(listOf("x", ""), Compounds.parts(s)) else assertNull(Compounds.parts(s), s)
        }
    }

    @Test fun hyphensStayWhereTheyWereTyped() {
        assertTrue(Compounds.keepsHyphens("well-knwon", "well-known"))
        assertTrue(Compounds.keepsHyphens("word", "world"))
        assertFalse(Compounds.keepsHyphens("well-known", "wellknown"))
        assertFalse(Compounds.keepsHyphens("non-", "non"))
        assertFalse(Compounds.keepsHyphens("re-do", "re-do-"))
        assertFalse(Compounds.keepsHyphens("a-b", "a b"))
    }

    @Test fun hyphenatedDictionaryWords() {
        assertEquals("t-shirt", Compounds.accept("T-shirt"))
        assertNull(Compounds.accept("vis-à-vis")); assertNull(Compounds.accept("well")); assertNull(Compounds.accept("a--b")); assertNull(Compounds.accept("co-op-"))
        assertTrue(compounds.isKnown("e-mail"), "known, though its letters are a word")
        assertNull(compounds.lpOf("e-mail"), "but not a candidate: the run-on email is a word as typed")
        assertNotNull(compounds.lpOf("well-known"))
    }

    @Test fun eachSideIsCorrectedLikeAWordAndTheHyphenStays() {
        // "selg-esteen": a slip on each side (g for f, n for m): those taps lie a little past the border toward the wrong key
        val (x, y) = type("selfesteem")
        for ((i, c) in listOf(3 to 'g', 9 to 'n')) { val a = centre("selfesteem"[i]); val b = centre(c); x[i] = a[0] + 0.55 * (b[0] - a[0]); y[i] = a[1] + 0.55 * (b[1] - a[1]) }
        val r = decoder().decodeCompound(x, y, listOf("selg", "esteen"), emptyList())
        assertEquals("self-esteem", r.output)
        assertEquals("selg-esteen", r.literal)
        assertTrue(r.ranked.any { it.isLiteral && it.text == "selg-esteen" })
        assertTrue(r.ranked.all { Compounds.hyphens(it.text) == 1 }, "every reading keeps the hyphen")
        assertEquals("self-esteem", r.ranked.first().text)
    }

    @Test fun knownSidesAreKeptAsTyped() {
        // a personal technical word after a prefix: "kubelet" is no lexicon word; the caller knows it as a user word
        val (x, y) = type("nonkubelet")
        val d = decoder()
        val kept = d.decodeCompound(x, y, listOf("non", "kubelet"), emptyList(), { _, s -> if (s == "kubelet") UserWords.lpOf(lex, 120) else null }, allKnown = true)
        assertEquals("non-kubelet", kept.output)
        // the same side decoded as a user word (not every side known): still protected by its probability
        val dec = d.decodeCompound(x, y, listOf("non", "kubelet"), emptyList(), { _, s -> if (s == "kubelet") UserWords.lpOf(lex, 120) else null })
        assertEquals("non-kubelet", dec.output)
        // a prefix the dictionary lacks as a word is known before a hyphen
        val (x2, y2) = type("preshirt")
        assertEquals("pre-shirt", d.decodeCompound(x2, y2, listOf("pre", "shirt"), emptyList()).output)
        // a side of one letter stays as typed
        val (x3, y3) = type("tshirt")
        assertEquals("t-shirt", d.decodeCompound(x3, y3, listOf("t", "shirt"), emptyList()).output)
        // a trailing hyphen stays
        val (x4, y4) = type("wellknwon")
        val r4 = d.decodeCompound(x4, y4, listOf("well", "knwon", ""), emptyList())
        assertEquals("well-known-", r4.output)
        assertTrue(r4.ranked.all { it.text.endsWith("-") })
    }

    @Test fun aRunOnBecomesTheHyphenatedWord() {
        val (x, y) = type("wellknown")
        assertEquals("well-known", decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, pOmitHyphen = 0.1)).decode(x, y, emptyList(), literalText = "wellknown").output)
        val off = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, pOmitHyphen = 0.0)).decode(x, y, emptyList(), literalText = "wellknown")
        assertTrue(off.ranked.none { '-' in it.text }, "no hyphenated candidates when switched off")
        // a run-on that is a word as typed stays that word
        val (x2, y2) = type("email")
        assertEquals("email", decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, pOmitHyphen = 0.1)).decode(x2, y2, emptyList(), literalText = "email").output)
        // a side of a compound gets no hyphenated candidates
        val (x3, y3) = type("selfesteem")
        val r = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, pOmitHyphen = 0.1)).decode(x3, y3, emptyList(), literalText = "selfesteem", oneWord = true)
        assertTrue(r.ranked.none { '-' in it.text })
    }

    @Test fun everySideKnown() {
        val isWord = { s: String -> lex.indexOf(s) >= 0 }
        assertTrue(Compounds.sidesKnown(listOf("non", "technical"), isWord))
        assertTrue(Compounds.sidesKnown(listOf("co", "cat"), isWord), "a listed prefix before a hyphen")
        assertFalse(Compounds.sidesKnown(listOf("cat", "co"), isWord), "a prefix is known only before a hyphen")
        assertTrue(Compounds.sidesKnown(listOf("x", "cat"), isWord), "one letter")
        assertTrue(Compounds.sidesKnown(listOf("pre", ""), isWord))
        assertFalse(Compounds.sidesKnown(listOf("well", "knwon"), isWord))
    }
}
