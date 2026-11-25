// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.decode.DecisionBreakdown.ModelState
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The decision inspector's breakdown (docs/engine-decoder.md, section "The decision inspector"): its numbers add up to the decision's total and reproduce the decision. */
class DecisionBreakdownTest {
    private val rnd = Random(20261125)

    private fun hyp(text: String, touch: Double, base: Double, user: Double, lit: Boolean, words: Int = 1, alpha: Double = 1.6) =
        Hypothesis(text, touch, base + user, base + user + alpha * touch, lit, words, base, user != 0.0)

    // ---- the mixture: a large random sample of synthetic decisions

    @Test fun mixtureBreakdownReproducesTheDecisionAndAddsUp() {
        val literals = listOf("a", "i", "ab", "hm", "teh", "dont", "wrold", "cant", "ok", "x", "u", "hello", "recieve")
        var replaced = 0; var kept = 0; var unscored = 0
        repeat(20000) {
            val literal = literals[rnd.nextInt(literals.size)]
            val n = 2 + rnd.nextInt(5)
            val li = rnd.nextInt(n)
            var apos = false
            val set = (0 until n).map { i ->
                val text = if (i == li) literal else if (!apos && rnd.nextInt(6) == 0) { apos = true; literal.replace("'", "") + "'" } else "w$i"
                val words = if (i != li && rnd.nextInt(5) == 0) 2 else 1
                hyp(text, -8 + 3 * rnd.nextGaussian(), -12 + 4 * rnd.nextGaussian(), if (rnd.nextInt(4) == 0) 2 * rnd.nextGaussian() else 0.0, i == li, words)
            }
            val lm = DoubleArray(n) { if (rnd.nextInt(12) == 0) Double.NEGATIVE_INFINITY else -10 + 4 * rnd.nextGaussian() }
            val ng = rnd.nextDouble() * 0.5; val mw = 0.2 + rnd.nextDouble(); val uw = rnd.nextDouble(); val margin = rnd.nextDouble() * 2
            val shorts = doubleArrayOf(0.0, 2.5, 1.0)
            val r = DecodeResult(literal, set.sortedByDescending { it.score }, literal)
            val ranked = r.ranked
            // the set the cascade passes: the ranked list (the literal is in it)
            val lmRanked = DoubleArray(n) { i -> lm[set.indexOf(ranked[i])] }
            val rule = DecisionBreakdown.mixtureRule(ng, mw, uw, margin, shorts, literal)
            val b = DecisionBreakdown.of(r, rule, ranked, lmRanked)
            val expect = CascadeRule.decide(ranked, literal, lmRanked, ng, mw, margin, CascadeRule.MIX_APOSTROPHE_MARGIN, uw, shorts)
            if (expect == null) { unscored++; assertNull(b.best?.total?.takeIf { !it.isNaN() && b.literal?.total?.isNaN() == false }, "no decision when the literal is unscored"); return@repeat }
            assertEquals(expect, b.output, "the breakdown reproduces the decision")
            if (expect == literal) kept++ else replaced++
            for (row in b.rows) {
                val h = ranked.first { it.text == row.text && it.isLiteral == row.isLiteral }
                val i = ranked.indexOf(h)
                if (lmRanked[i].isFinite()) {
                    val want = CascadeRule.mixScore(h.touchLogLik, h.lmLogProb, lmRanked[i], ng, mw, h.lmBase, uw)
                    assertEquals(want, row.total, 0.0, "the row's total is the mixture's own score")
                    assertEquals(want, row.touchW + row.ngramW + row.userW + row.modelWeighted, 1e-9, "the terms add up")
                    assertEquals(ModelState.USED, row.modelState)
                } else { assertTrue(row.total.isNaN()); assertEquals(ModelState.UNSCORED, row.modelState); assertTrue(row.model.isNaN()) }
            }
            val lit = b.literal!!
            for (row in b.rows) if (!row.total.isNaN()) assertEquals(row.total - lit.total, row.lead, 1e-12)
            assertTrue(b.shown().size <= 6 && b.shown().first().isLiteral)
        }
        assertTrue(replaced > 500 && kept > 500 && unscored > 100, "the sample has all kinds of decisions: $replaced replaced, $kept kept, $unscored unscored")
    }

    @Test fun readingsOutsideTheModelsSetAreNotAskedNotZero() {
        val lit = hyp("teh", -2.0, -15.0, 0.0, true)
        val a = hyp("the", -5.0, -3.0, 0.0, false)
        val far = hyp("then", -9.0, -6.0, 0.0, false)
        val r = DecodeResult("teh", listOf(a, lit, far), "the")
        val set = listOf(a, lit)
        val b = DecisionBreakdown.of(r, DecisionBreakdown.mixtureRule(0.2, 0.45, 0.5, 0.5, doubleArrayOf(0.0, 2.5, 1.0), "teh"), set, doubleArrayOf(-4.0, -14.0))
        val f = b.rows.first { it.text == "then" }
        assertEquals(ModelState.NOT_ASKED, f.modelState); assertTrue(f.model.isNaN() && f.total.isNaN() && f.lead.isNaN() && f.modelWeighted.isNaN())
        assertEquals("the", b.output); assertTrue(b.replace)
        assertEquals(b.lead, b.rows.first { it.text == "the" }.lead, 1e-12)
        assertTrue(DecisionBreakdown.sentence(b, "teh", "the").startsWith("Replaced: \"the\" led by "))
    }

    // ---- the decoder's own rule, on the real decoder with random taps

    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "you" to 1600L, "that" to 1500L, "he" to 1200L, "was" to 1100L, "for" to 1000L, "on" to 900L, "are" to 800L, "with" to 700L,
        "hello" to 400L, "help" to 380L, "hell" to 100L, "halo" to 20L, "don't" to 500L, "its" to 300L, "it's" to 600L,
        "cat" to 300L, "cut" to 120L, "cot" to 40L, "car" to 250L, "ice" to 150L, "cream" to 120L, "this" to 650L, "hate" to 90L, "thing" to 200L)
    private val uni = UnigramLm(lex, CharModel(lex.words))
    private val params = DecoderParams(alpha = 1.6, margin = 3.5, apostropheMargin = 2.0, unknownMargin = 2.0, shortMargins = doubleArrayOf(0.0, 2.5, 1.0))
    private fun decoder() = Decoder(lex, model, uni, params)
    private fun centre(c: Char) = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun noisy(word: String, sigma: Double): Pair<DoubleArray, DoubleArray> {
        val xs = DoubleArray(word.length); val ys = DoubleArray(word.length)
        for ((i, c) in word.withIndex()) { val p = centre(c); xs[i] = p[0] + sigma * geo.pitch * rnd.nextGaussian(); ys[i] = p[1] + sigma * geo.pitch * rnd.nextGaussian() }
        return xs to ys
    }

    @Test fun decoderRuleBreakdownReproducesTheDecodersDecision() {
        val d = decoder()
        val words = lex.words
        var changed = 0; var unchanged = 0
        repeat(3000) {
            val w = words[rnd.nextInt(words.size)].replace("'", "")
            val (xs, ys) = noisy(w, 0.35 + rnd.nextDouble() * 0.5)
            val r = d.decode(xs, ys, emptyList())
            val rule = DecisionBreakdown.decoderRule(params, r)
            val b = DecisionBreakdown.of(r, rule)
            assertEquals(r.output, b.output, "the breakdown reproduces the decoder's decision for taps of $w")
            if (r.changed) changed++ else unchanged++
            for (row in b.rows) assertEquals(row.total, row.touchW + row.ngramW + row.userW, 1e-9, "the terms add up to the decoder's score")
            for (row in b.rows) assertEquals(ModelState.NOT_ASKED, row.modelState)
        }
        assertTrue(changed > 300 && unchanged > 300, "both kinds of decisions in the sample: $changed changed, $unchanged kept")
    }

    @Test fun marginPartsAreTheOnesThatApplied() {
        val d = decoder()
        // a two-letter literal: the short-word extra is added to the base margin
        val (xs, ys) = noisy("hm", 0.01)
        val r = d.decode(xs, ys, emptyList(), null, "hm")
        val b = DecisionBreakdown.of(r, DecisionBreakdown.decoderRule(params, r))
        assertEquals(1.0, b.rule.short, 0.0); assertEquals(2.0, b.rule.base, 0.0, "hm is not in the lexicon: the unknown-word margin")
        if (b.best != null) assertEquals(3.0, b.need, 1e-12)
    }

    // ---- alignment of an evaluated string

    @Test fun alignmentReproducesTheDecodersTouchTermForItsCandidates() {
        val d = decoder()
        var same = 0; var total = 0
        repeat(300) {
            val w = lex.words[rnd.nextInt(lex.words.size)].replace("'", "")
            val (xs, ys) = noisy(w, 0.45)
            val r = d.decode(xs, ys, emptyList())
            for (h in r.ranked.filter { !it.isLiteral && it.words == 1 && lex.indexOf(it.text) >= 0 && it.text != r.literal }.take(5)) {
                val a = d.alignTouch(xs, ys, listOf(h.text)); total++
                assertNotNull(a, "a candidate has an alignment: ${h.text}")
                assertTrue(a.first >= h.touchLogLik - 1e-6, "the exhaustive alignment is never worse than the beam's")
                if (abs(a.first - h.touchLogLik) < 1e-6) same++
            }
        }
        assertTrue(same >= total * 0.9, "the alignment is the decoder's own touch term for most candidates: $same of $total")
    }

    @Test fun anImpossibleStringHasNoAlignmentAndSaysWhy() {
        val d = decoder()
        val (xs, ys) = noisy("cat", 0.1)
        val e = d.evaluateWord(xs, ys, emptyList(), "zzzzzzzzz")
        assertNull(e.touch); assertNotNull(e.touchWhy); assertTrue(e.touchWhy!!.contains("edits"))
        val e2 = d.evaluateWord(xs, ys, emptyList(), "c@t")
        assertNull(e2.touch); assertTrue(e2.touchWhy!!.contains("characters"))
        val e3 = d.evaluateWord(xs, ys, emptyList(), "cat")
        assertNotNull(e3.touch); assertTrue(e3.touch!! > -10.0); assertTrue(e3.inLexicon)
    }

    @Test fun aReadingAsTwoWordsHasABoundaryKind() {
        val d = decoder()
        // "it is" tapped without the space: the space is omitted
        val (xs, ys) = noisy("itis", 0.1)
        val e = d.evaluateWord(xs, ys, emptyList(), "it is")
        assertNotNull(e.touch); assertEquals("o", e.bounds)
        // "it is" tapped with a tap that landed on a letter next to the bar: a tap read as a space
        val sp = geo.byCode[32]!!
        val xs2 = doubleArrayOf(centre('i')[0], centre('t')[0], sp.cx, centre('i')[0], centre('s')[0])
        val ys2 = doubleArrayOf(centre('i')[1], centre('t')[1], sp.cy, centre('i')[1], centre('s')[1])
        val e2 = d.evaluateWord(xs2, ys2, emptyList(), "it is")
        assertNotNull(e2.touch); assertEquals("t", e2.bounds)
        assertTrue(e2.touch!! > e.touch!! - 20)
    }

    @Test fun whyNotNamesTheStage() {
        val d = decoder()
        val (xs, ys) = noisy("cat", 0.2)
        val r = d.decode(xs, ys, emptyList())
        val nonWord = d.evaluateWord(xs, ys, emptyList(), "cqt")
        assertTrue(DecisionBreakdown.whyNot(r, nonWord, lex, params)!!.contains("not in any dictionary"))
        val far = d.evaluateWord(xs, ys, emptyList(), "creamy")
        assertNotNull(DecisionBreakdown.whyNot(r, far, lex, params))
        val inList = d.evaluateWord(xs, ys, emptyList(), "cat")
        assertNull(DecisionBreakdown.whyNot(r, inList, lex, params), "a reading the decoder had needs no excuse")
    }

    // ---- wording

    @Test fun numbersAndOdds() {
        assertEquals("1.3", DecisionBreakdown.nats(1.34)); assertEquals("-0.5", DecisionBreakdown.nats(-0.46)); assertEquals("+4.2", DecisionBreakdown.nats(4.2, true))
        assertEquals("n/a", DecisionBreakdown.nats(Double.NaN))
        assertEquals("about even", DecisionBreakdown.odds(0.05))
        assertEquals("about 40 to 1", DecisionBreakdown.odds(Math.log(40.0)))
        assertEquals("about 3.0 to 1", DecisionBreakdown.odds(Math.log(3.0)))
        assertEquals("more than 1000 to 1", DecisionBreakdown.odds(9.0))
    }

    @Test fun theSentenceSaysWhatHappenedAndWhy() {
        val lit = hyp("wrold", -1.0, -14.0, 0.0, true)
        val alt = hyp("world", -3.0, -9.0, 0.0, false)
        val r = DecodeResult("wrold", listOf(alt, lit), "world")
        val rule = DecisionBreakdown.mixtureRule(0.2, 0.45, 0.5, 0.5, doubleArrayOf(0.0, 2.5, 1.0), "wrold")
        val kept = DecisionBreakdown.of(r, rule, listOf(alt, lit), doubleArrayOf(-12.4, -13.0))
        // touch -3 + .2(-9) + .45(-12.4) = -10.38 against -1 + .2(-14) + .45(-13) = -9.65: the literal stays
        assertEquals("Kept as typed: the best other reading, \"world\", was 0.7 behind it and would need to lead by more than 0.5.",DecisionBreakdown.sentence(kept, "wrold", "wrold"))
        val won = DecisionBreakdown.of(r, rule, listOf(alt, lit), doubleArrayOf(-4.0, -13.0))
        assertTrue(DecisionBreakdown.sentence(won, "wrold", "world").startsWith("Replaced: \"world\" led by "))
        assertTrue(DecisionBreakdown.sentence(won, "wrold", "wrold").contains("Then the final text became"))
    }
}
