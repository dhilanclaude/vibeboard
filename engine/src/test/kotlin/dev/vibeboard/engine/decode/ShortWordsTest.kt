// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Short words (docs/engine-decoder.md, section "Short words"): one-tap tokens, the extra margin for one- and two-letter literals. Synthetic words. */
class ShortWordsTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of("i" to 80000L, "a" to 60000L, "is" to 50000L, "it" to 50000L, "in" to 40000L, "the" to 100000L, "i'm" to 30000L, "cat" to 3000L)
    private val chars = CharModel(lex.words)
    private fun decoder(p: DecoderParams) = Decoder(lex, model, UnigramLm(lex, chars), p)
    private fun centre(c: Char) = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    /** one tap [f] of the way from the center of [from] to the center of [to] */
    private fun between(from: Char, to: Char, f: Double): Pair<DoubleArray, DoubleArray> {
        val a = centre(from); val b = centre(to)
        return Pair(doubleArrayOf(a[0] + f * (b[0] - a[0])), doubleArrayOf(a[1] + f * (b[1] - a[1])))
    }
    private fun type(word: String): Pair<DoubleArray, DoubleArray> {
        val pts = word.map { centre(it) }
        return Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    }

    @Test fun aOneTapTokenIsDecodedAndTheShortMarginDecidesHowSureItMustBe() {
        // the typed string is j (the keyboard gave the tap to j), the tap lies between j and i
        val (x, y) = between('j', 'i', 0.45)
        val plain = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0)).decode(x, y, emptyList(), literalText = "j")
        assertEquals("j", plain.literal)
        assertEquals("i", plain.output, "a one-tap slip next to a far likelier one-letter word is corrected")
        val lead = plain.ranked.first { it.text == "i" }.score - plain.ranked.first { it.isLiteral }.score
        val kept = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, shortMargins = doubleArrayOf(0.0, lead - 2.0 + 0.5))).decode(x, y, emptyList(), literalText = "j")
        assertEquals("j", kept.output, "an extra margin just above the lead keeps it")
        val still = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, shortMargins = doubleArrayOf(0.0, lead - 2.0 - 0.5))).decode(x, y, emptyList(), literalText = "j")
        assertEquals("i", still.output)
    }

    @Test fun theUnsureWindowSitsOnTheMarginPlusTheShortMarginOfTheLiteral() {
        // the lead of "i" over the typed "j" is exactly the decision's need: margin + short margin. The window must be centered there, not on the margin alone.
        val (x, y) = between('j', 'i', 0.45)
        val p = DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0)
        val r = decoder(p).decode(x, y, emptyList(), literalText = "j")
        val lead = r.ranked.first { it.text == "i" }.score - r.ranked.first { it.isLiteral }.score
        val runner = r.ranked[0].score - r.ranked[1].score
        val t = minOf(0.3, runner / 2)
        val shorts = doubleArrayOf(0.0, 2.0, 1.0)
        assertTrue(CascadeRule.unsure(r, lead - 2.0, 2.0, t, lead - 2.0, shorts), "the lead sits on margin + short margin: unsure")
        assertTrue(!CascadeRule.unsure(r, lead - 2.0, 2.0, t, lead - 2.0, doubleArrayOf(0.0, 0.0, 0.0)), "without the short margin the same numbers are 2 nats away: sure")
        assertTrue(!CascadeRule.unsure(r, lead, 2.0, t, lead, shorts), "the margin alone (the old window) is 2 nats away from the need: sure")
        // the decision agrees: with margin lead - 2 and short margin 2.1 the lead is just short of the need, with 1.9 just past it
        val keeps = decoder(DecoderParams(alpha = 1.6, margin = lead - 2.0, unknownMargin = lead - 2.0, shortMargins = doubleArrayOf(0.0, 2.1))).decode(x, y, emptyList(), literalText = "j")
        assertEquals("j", keeps.output)
        val moves = decoder(DecoderParams(alpha = 1.6, margin = lead - 2.0, unknownMargin = lead - 2.0, shortMargins = doubleArrayOf(0.0, 1.9))).decode(x, y, emptyList(), literalText = "j")
        assertEquals("i", moves.output)
    }

    @Test fun aLetterTappedAtItsCentreIsKept() {
        // a single letter meant as typed (a variable, an initial): no reason to move it
        val (x, y) = type("k")
        assertEquals("k", decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, shortMargins = doubleArrayOf(0.0, 2.0, 1.0))).decode(x, y, emptyList()).output)
    }

    @Test fun theShortMarginCountsLettersOfOneAndTwoLetterLiteralsOnly() {
        val p = DecoderParams(shortMargins = doubleArrayOf(0.0, 2.0, 1.0))
        assertEquals(2.0, p.shortMarginFor("j")); assertEquals(1.0, p.shortMarginFor("hm")); assertEquals(0.0, p.shortMarginFor("cat"))
        assertEquals(0.0, p.shortMarginFor("")); assertEquals(0.0, p.shortMarginFor("5he")); assertEquals(0.0, CascadeRule.shortMargin("5he")); assertEquals(2.0, p.shortMarginFor("i'")); assertEquals(0.0, DecoderParams().shortMarginFor("j"))
    }

    @Test fun anApostropheOnlyFormKeepsItsOwnMargin() {
        // "im": the touches of i'm are the same; a huge short margin does not stop the apostrophe form
        val (x, y) = type("im")
        val r = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, apostropheMargin = 2.0, shortMargins = doubleArrayOf(0.0, 50.0, 50.0))).decode(x, y, emptyList())
        assertEquals("i'm", r.output)
    }

    @Test fun aOneLetterChatAbbreviationGetsItsOwnBonusAndIsNeverACandidate() {
        fun litLm(letter: Char, bonus: Double): Double {
            val (x, y) = between(letter, 'i', 0.4)
            val r = decoder(DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, chatLetterBonus = bonus))
                .decode(x, y, emptyList(), literalText = letter.toString())
            assertEquals(false, r.ranked.any { !it.isLiteral && it.text == "u" }, "nothing is corrected to a chat letter")
            return r.ranked.first { it.isLiteral }.lmLogProb
        }
        assertEquals(6.0, litLm('u', 6.0) - litLm('u', 0.0), 1e-9, "u: the chat-letter bonus on top of the short-unknown bonus")
        assertEquals(0.0, litLm('j', 6.0) - litLm('j', 0.0), 1e-9, "j is not a chat letter")
        // the bonus protects the typed u where the plain rule would take i
        val (x, y) = between('u', 'i', 0.4)
        val p = DecoderParams(alpha = 1.6, margin = 3.5, unknownMargin = 2.0, shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, shortMargins = doubleArrayOf(0.0, 2.5, 1.0))
        val plain = decoder(p).decode(x, y, emptyList(), literalText = "u")
        val lead = plain.ranked.first { it.text == "i" }.score - plain.ranked.first { it.isLiteral }.score
        p.chatLetterBonus = maxOf(0.0, lead) + 0.5
        assertEquals("u", decoder(p).decode(x, y, emptyList(), literalText = "u").output)
        assertEquals(true, "u" in PhoneLexicon.CHAT_LETTERS && "j" !in PhoneLexicon.CHAT_LETTERS && PhoneLexicon.accept("u") == null)
    }

    private fun h(text: String, touch: Double, lm: Double, lit: Boolean) = Hypothesis(text, touch, lm, lm + touch, lit, 1)

    @Test fun theMixtureNeedsTheShortMarginForOneAndTwoLetterLiterals() {
        // j against i: mixture lead = -1.0 + 0.2 * 4 + 0.45 * 4 = 1.6 touch nats
        val set = listOf(h("j", 0.0, -8.0, true), h("i", -1.0, -4.0, false))
        val lm = doubleArrayOf(-10.0, -6.0)
        assertEquals("i", CascadeRule.decide(set, "j", lm, shortMargins = DoubleArray(0)), "margin 0: replaced")
        assertEquals("j", CascadeRule.decide(set, "j", lm), "one letter: 2.5 nats more needed")
        // the same lead for a two-letter literal: 1 nat more needed, replaced
        val set2 = listOf(h("ot", 0.0, -8.0, true), h("it", -1.0, -4.0, false))
        assertEquals("it", CascadeRule.decide(set2, "ot", lm))
        // three letters: no extra margin
        val set3 = listOf(h("cqt", 0.0, -8.0, true), h("cat", -1.0, -4.0, false))
        assertEquals("cat", CascadeRule.decide(set3, "cqt", lm))
        assertEquals(2.5, CascadeRule.shortMargin("j")); assertEquals(1.0, CascadeRule.shortMargin("ot")); assertEquals(0.0, CascadeRule.shortMargin("cqt"))
    }

    @Test fun theModelOnlyRuleIsUnchanged() {
        val set = listOf(h("j", 0.0, -8.0, true), h("i", -1.0, -4.0, false))
        assertEquals("i", CascadeRule.decideModelOnly(set, "j", doubleArrayOf(-10.0, -5.0)), "model + 1.3 touch: 3.7 > 3")
        assertNull(CascadeRule.decide(set, "j", doubleArrayOf(Double.NaN, -6.0)))
    }
}
