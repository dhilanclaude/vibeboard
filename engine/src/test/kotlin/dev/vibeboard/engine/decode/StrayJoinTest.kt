// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stray spaces: two tokens around a tap that registered as Space, read as two words or as one (docs/engine-decoder.md, "Stray spaces"). */
class StrayJoinTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "you" to 1600L, "that" to 1500L, "he" to 1200L, "was" to 1100L, "for" to 1000L, "on" to 900L, "are" to 800L, "with" to 700L,
        "hello" to 400L, "help" to 380L, "hell" to 100L, "halo" to 20L, "know" to 450L, "thing" to 200L, "this" to 650L, "think" to 300L,
        "cat" to 300L, "car" to 250L, "into" to 900L, "maybe" to 300L, "may" to 400L, "be" to 1300L, "every" to 200L, "day" to 350L,
        "everyday" to 30L, "cannot" to 150L, "can" to 900L, "not" to 1400L, "important" to 120L, "keyboard" to 60L, "key" to 200L, "board" to 90L,
        "world" to 260L, "good" to 500L, "night" to 220L, "see" to 600L, "soon" to 240L, "away" to 300L, "way" to 500L, "when" to 800L, "then" to 700L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun decoder(p: DecoderParams = DecoderParams(pStraySpace = 0.001, joinMargin = 5.0)) = Decoder(lex, model, uni, p)
    private val bar = geo.byCode[32]!!

    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun taps(s: String): Pair<DoubleArray, DoubleArray> = Pair(DoubleArray(s.length) { centre(s[it])[0] }, DoubleArray(s.length) { centre(s[it])[1] })
    /** a tap on the bar, [down] key heights below its top edge, in the column of [col] (null: the bar's centre) */
    private fun barTap(col: Char?, down: Double): DoubleArray = doubleArrayOf(col?.let { centre(it)[0] } ?: bar.cx, bar.cy - bar.h / 2 + down * bar.h)

    private fun join(a: String, b: String, tap: DoubleArray, d: Decoder = decoder(), ctx: List<String> = emptyList()): JoinResult? {
        val (x1, y1) = taps(a); val (x2, y2) = taps(b)
        return d.decodeJoin(x1, y1, a, a, tap[0], tap[1], x2, y2, b, b, ctx)
    }

    @Test fun aWordCutByABrushOfTheBarIsJoined() {
        val r = assertNotNull(join("hel", "lo", barTap(null, 0.3)))
        assertEquals("hello", r.text)
        assertEquals(JoinResult.REMOVED, r.kind)
        assertTrue(r.join, "lead ${r.lead}")
        val k = assertNotNull(join("keyb", "oard", barTap(null, 0.5)))
        assertEquals("keyboard", k.text); assertTrue(k.join)
    }

    @Test fun aLetterTapThatLandedOnTheBarIsReadAsThatLetter() {
        val r = assertNotNull(join("thi", "g", barTap('n', 0.05)))
        assertEquals("thing", r.text)
        assertEquals(JoinResult.LETTER, r.kind)
        assertTrue(r.join, "lead ${r.lead}")
    }

    @Test fun twoRealWordsStayTwoWords() {
        for ((a, b) in listOf("every" to "day", "can" to "not", "may" to "be", "a" to "way", "key" to "board", "good" to "night", "see" to "you")) {
            val r = assertNotNull(join(a, b, barTap(null, 0.5)))
            assertFalse(r.join, "$a $b -> ${r.text} lead ${r.lead}")
        }
    }

    @Test fun offWithoutThePrior() {
        assertNull(join("hel", "lo", barTap(null, 0.3), decoder(DecoderParams())))
    }

    @Test fun thePriorCountsOnceForASpuriousTap() {
        // the lead of a join that removes the tap moves by ln of the ratio of the priors, whatever alpha
        for (alpha in listOf(1.0, 1.6)) {
            val a = assertNotNull(join("hel", "lo", barTap(null, 0.5), decoder(DecoderParams(alpha = alpha, pStraySpace = 0.001))))
            val b = assertNotNull(join("hel", "lo", barTap(null, 0.5), decoder(DecoderParams(alpha = alpha, pStraySpace = 0.01))))
            assertEquals(Math.log(10.0) + Math.log(0.999) - Math.log(0.99), b.lead - a.lead, 1e-6)   // the pair reading pays ln(1 - p)
        }
    }

    @Test fun theFragmentTermIsOffUnlessAsked() {
        val d = decoder()
        assertTrue(d.fragmentLp("hel") > Double.NEGATIVE_INFINITY)
        assertEquals(Double.NEGATIVE_INFINITY, d.fragmentLp("xq"))
        val (x, y) = taps("hel")
        val off = d.decode(x, y, emptyList())
        val on = d.decode(x, y, emptyList(), fragment = true)
        val lit0 = off.ranked.first { it.isLiteral }; val lit1 = on.ranked.first { it.isLiteral }
        assertTrue(lit1.lmLogProb > lit0.lmLogProb)
    }

    /** decisions without any space anomaly are those of the decoder without the stray-space parameters: same readings, same scores, same output */
    @Test fun ordinaryTokensDecodeExactlyAsBefore() {
        val rnd = Random(11)
        val words = lex.words.filter { it.all { c -> c in 'a'..'z' } }
        val plain = Decoder(lex, model, uni, DecoderParams())
        val stray = decoder()
        var n = 0
        repeat(1500) {
            val w = words[rnd.nextInt(words.size)]
            val xs = DoubleArray(w.length); val ys = DoubleArray(w.length)
            for (i in w.indices) { val c = centre(w[i]); xs[i] = c[0] + rnd.nextGaussian() * 0.3 * geo.pitch; ys[i] = c[1] + rnd.nextGaussian() * 0.3 * geo.pitch }
            val ctx = if (rnd.nextBoolean()) emptyList() else listOf(words[rnd.nextInt(words.size)])
            val a = plain.decode(xs, ys, ctx); val b = stray.decode(xs, ys, ctx)
            assertEquals(a.output, b.output)
            assertEquals(a.ranked.map { it.text to it.score }, b.ranked.map { it.text to it.score })
            n++
        }
        assertEquals(1500, n)
    }

    @Test fun aLastLetterOnTheBarBeforeASecondSpace() {
        val d = decoder(DecoderParams(pStraySpace = 0.001, pDoubleSpace = 0.0005, endMargin = 5.0))
        val (x, y) = taps("whe"); val t = barTap('n', 0.05)
        val r = assertNotNull(d.decodeLetterEnd(x, y, "whe", "whe", t[0], t[1], emptyList()))
        assertEquals("when", r.text); assertEquals(JoinResult.LETTER, r.kind); assertTrue(r.join, "lead ${r.lead}")
        // a word and two Spaces typed on the bar (the double-space period): stays, even where the word and a letter make a word
        val (x2, y2) = taps("the"); val c = barTap(null, 0.5)
        val q = assertNotNull(d.decodeLetterEnd(x2, y2, "the", "the", c[0], c[1], emptyList()))
        assertFalse(q.join, "${q.text} lead ${q.lead}")
    }
}
