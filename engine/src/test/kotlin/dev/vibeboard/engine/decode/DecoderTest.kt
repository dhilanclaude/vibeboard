// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DecoderTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "you" to 1600L, "that" to 1500L, "he" to 1200L, "was" to 1100L, "for" to 1000L, "on" to 900L, "are" to 800L, "with" to 700L,
        "hello" to 400L, "help" to 380L, "hell" to 100L, "halo" to 20L, "don't" to 500L, "its" to 300L, "it's" to 600L,
        "cat" to 300L, "cut" to 120L, "cot" to 40L, "car" to 250L, "ice" to 150L, "cream" to 120L, "this" to 650L, "hate" to 90L, "thing" to 200L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun decoder(p: DecoderParams = DecoderParams()) = Decoder(lex, model, uni, p)

    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun touches(vararg pts: DoubleArray): Pair<DoubleArray, DoubleArray> = Pair(DoubleArray(pts.size) { pts[it][0] }, DoubleArray(pts.size) { pts[it][1] })
    private fun type(word: String) = touches(*word.map { centre(it) }.toTypedArray())
    private fun decode(t: Pair<DoubleArray, DoubleArray>, ctx: List<String> = emptyList(), p: DecoderParams = DecoderParams()) = decoder(p).decode(t.first, t.second, ctx)

    // ---- the user's own words (history, personal, contacts)

    @Test fun aTypedStringTheUserDictionariesKnowIsKeptLikeAWord() {
        val r0 = decode(type("cst")); assertEquals("cat", r0.output)
        val r = decoder().decode(type("cst").first, type("cst").second, emptyList(), UserWords.lpOf(lex, 111))
        assertEquals("cst", r.output, "known literal: kept"); assertTrue(!r.changed)
        // a known string is protected only against corrections, not against being the literal of other touches
        val other = decoder().decode(type("cat").first, type("cat").second, emptyList(), UserWords.lpOf(lex, 111))
        assertEquals("cat", other.output)
    }

    @Test fun aSlipOnAUserWordIsCorrectedToIt() {
        val words = UserWords.build(lex, listOf("zebra" to 111, "cat" to 250, "x'y" to 5))   // cat is a lexicon word: it keeps its own probability
        assertNotNull(words); assertEquals(setOf("zebra", "x'y"), words.words.toSet())
        assertTrue(words.lp[words.indexOf("zebra")] > lex.unkLp - 12, "stored frequency becomes a probability on the main lexicon's scale")
        val d = decoder(); d.userWords = words
        val (x, y) = touches(centre('z'), centre('r'), centre('b'), centre('r'), centre('a'))
        assertEquals("zrbra", d.decode(x, y, emptyList()).literal)
        assertEquals("zrbra", decoder().decode(x, y, emptyList()).output, "without the user word nothing replaces it")
        assertEquals("zebra", d.decode(x, y, emptyList()).output)
        // clean typing of the user word keeps it, and the words of the lexicon are unaffected
        assertEquals("zebra", d.decode(type("zebra").first, type("zebra").second, emptyList()).output)
        assertEquals("cat", d.decode(type("cst").first, type("cst").second, emptyList()).output)
        d.userWords = null
        assertEquals("zrbra", d.decode(x, y, emptyList()).output)
    }

    @Test fun userWordsAreOnTheScaleOfTheMainLexicon() {
        val w = UserWords.build(lex, listOf("zebra" to 100, "quokka" to 200))!!
        assertEquals(lex.total, w.total); assertEquals(lex.unkMass, w.unkMass)
        assertTrue(w.lp[w.indexOf("quokka")] > w.lp[w.indexOf("zebra")])
        assertTrue(UserWords.lpOf(lex, 50) == UserWords.lpOf(lex, UserWords.MIN_F), "a user word is at least MIN_F")
        assertTrue(UserWords.lpOf(lex, 250) == UserWords.lpOf(lex, UserWords.MAX_F), "and at most MAX_F")
        assertEquals(null, UserWords.build(lex, listOf("the" to 200)), "nothing left after the lexicon's own words")
    }

    @Test fun exactWordsAreKept() {
        for (w in listOf("hello", "that", "cream")) { val r = decode(type(w)); assertEquals(w, r.output); assertEquals(w, r.literal) }
    }

    @Test fun neighbouringKeySubstitution() {
        // "cat" with the a key replaced by the touch on s
        val r = decode(type("cst"))
        assertEquals("cst", r.literal); assertEquals("cat", r.output); assertTrue(r.changed)
        assertEquals("cat", r.top(3)[0])
    }

    @Test fun numberRowSlip() {
        // t aimed, the 5 key hit
        val (x, y) = touches(centre('5'), centre('h'), centre('e'))
        val r = decoder().decode(x, y, emptyList())
        assertEquals("5he", r.literal); assertEquals("the", r.output)
    }

    @Test fun omittedDoubleLetter() {
        val r = decode(type("helo"), p = DecoderParams(margin = 0.0, alpha = 0.7)); assertEquals("hello", r.output)
    }

    @Test fun extraTap() {
        val r = decode(type("helllo"), p = DecoderParams(margin = 0.0, alpha = 0.7)); assertEquals("hello", r.output)
        val r2 = decode(type("tthe"), p = DecoderParams(margin = 0.0, alpha = 0.7)); assertEquals("the", r2.output)
    }

    @Test fun swap() {
        val r = decode(type("teh")); assertEquals("the", r.output)
        val r2 = decode(type("hlelo")); assertEquals("hello", r2.output)
    }

    @Test fun apostropheIsFree() {
        val r = decode(type("dont")); assertEquals("don't", r.output)
        // apostrophe-only difference: the margin does not apply, the language model decides (context-free: it's is more frequent)
        val r2 = decode(type("its"), emptyList(), DecoderParams(margin = 50.0)); assertEquals("it's", r2.output)
    }

    @Test fun contextDecidesBetweenApostropheForms() {
        val lm = object : LanguageModel {
            override val name = "ctx"
            override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) {
                val w = candidates[it]
                when {
                    w == "its" && context.lastOrNull() == "of" -> -2.0
                    w == "it's" && context.lastOrNull() == "of" -> -9.0
                    else -> uni.lp(w)
                }
            }
        }
        val d = Decoder(lex, model, lm, DecoderParams())
        val (x, y) = type("its")
        assertEquals("its", d.decode(x, y, listOf("of")).output)
        assertEquals("it's", d.decode(x, y, listOf("we")).output)
    }

    @Test fun missedSpaceInsideToken() {
        // "ice cream": the space touch landed just above the space bar, on the v key
        val sp = doubleArrayOf(540.0, 568.0)
        assertEquals("v", geo.printedKey(sp[0], sp[1]).code.toChar().toString())
        val pts = "ice".map { centre(it) } + listOf(sp) + "cream".map { centre(it) }
        val (x, y) = touches(*pts.toTypedArray())
        val r = decode(Pair(x, y))
        assertEquals("ice cream", r.output)
        val off = decode(Pair(x, y), p = DecoderParams(allowHiddenSpace = false))
        assertTrue(off.output != "ice cream")
    }

    @Test fun literalStringAlwaysCompetes() {
        // an out-of-lexicon string typed exactly stays when the margin is large, and is always in the ranking
        val r = decode(type("zyxq"), p = DecoderParams(margin = 5.0))
        assertEquals("zyxq", r.output)
        assertTrue(r.ranked.any { it.isLiteral })
        val big = decode(type("cst"), p = DecoderParams(margin = 500.0))
        assertEquals("cst", big.output)
        assertEquals("cat", big.ranked.first { !it.isLiteral }.text)
    }

    @Test fun personalOffsetShiftsTheDecision() {
        // a typist whose touches land 0.4 key above center: a touch at the top edge of 'x' belongs to 'x', not to the row above
        val shifted = TouchModel.simple(geo, 0.2, offsets = { k -> if (k.isLetter) doubleArrayOf(0.0, -0.4) else doubleArrayOf(0.0, 0.0) })
        val k = geo.byCode['c'.code]!!
        val px = k.cx; val py = k.cy - 0.4 * geo.pitch
        val ll = shifted.logDensity('c'.code, px, py); val llOther = model.logDensity('c'.code, px, py)
        assertTrue(ll > llOther)
    }

    @Test fun lexiconTrieBasics() {
        assertTrue("hello" in lex); assertTrue("zzz" !in lex)
        val n = lex.child(lex.child(0, Sym.of('h')), Sym.of('e'))
        assertTrue(n > 0)
        assertEquals(lex.lp[lex.indexOf("he")], lex.maxLp[n], 1e-9)
    }

    @Test fun hundredThousandWordLexiconIsFastEnough() {
        // synthetic lexicon of 100k pseudo-words; the decoder must finish a 6-touch token in a few ms once warm
        val rnd = Random(5)
        val ws = LinkedHashSet<String>()
        while (ws.size < 100_000) { val n = 3 + rnd.nextInt(7); ws += String(CharArray(n) { 'a' + rnd.nextInt(26) }) }
        val l = Lexicon(ws.toTypedArray(), LongArray(ws.size) { (1_000_000L / (it + 10)) + 1 })
        val d = Decoder(l, model, UnigramLm(l, CharModel(l.words)), DecoderParams())
        val tp = type(ws.elementAt(500))
        repeat(300) { d.decode(tp.first, tp.second, emptyList()) }
        val scale = dev.vibeboard.testing.LoadScale.span()
        val t0 = System.nanoTime()
        repeat(200) { d.decode(tp.first, tp.second, emptyList()) }
        val ms = (System.nanoTime() - t0) / 1e6 / 200
        println("decode time on 100k pseudo-words: %.3f ms/token".format(ms))
        assertTrue(ms < scale.bound(15.0), "too slow: $ms ms")
        assertEquals(ws.elementAt(500), d.decode(tp.first, tp.second, emptyList()).output)
    }

    // ---- the literal is what the keyboard typed (shifted hit regions), not the printed key under the touch

    @Test fun theLiteralCanBeTheStringTheKeyboardTypedForTheTouches() {
        // the middle touch is nearer the printed s key, but the keyboard assigned it to the a key (a shifted hit region) and typed "cat"
        val (x, y) = touches(centre('c'), centre('s'), centre('t'))
        val printed = decoder().decode(x, y, emptyList())
        assertEquals("cst", printed.literal); assertEquals("cat", printed.output); assertTrue(printed.changed, "against the printed keys the word 'cat' is a correction")
        val typed = decoder().decode(x, y, emptyList(), null, "cat")
        assertEquals("cat", typed.literal); assertEquals("cat", typed.output); assertTrue(!typed.changed, "against the typed string it is the typed word: nothing to change")
        assertEquals(1, typed.ranked.count { it.text == "cat" }, "one hypothesis, not a literal and a lexicon copy of it")
        // a text of the wrong length or with other characters is ignored
        assertEquals("cst", decoder().decode(x, y, emptyList(), null, "ca").literal)
        assertEquals("cst", decoder().decode(x, y, emptyList(), null, "c-t").literal)
    }

    @Test fun anOutOfLexiconStringTheKeyboardTypedIsTheLiteralAndAWordStillBeatsItByTheMargin() {
        val (x, y) = type("cst")
        val r = decoder().decode(x, y, emptyList(), null, "cst")
        assertEquals("cst", r.literal); assertEquals("cat", r.output)
        val tight = decoder(DecoderParams(margin = 40.0)).decode(x, y, emptyList(), null, "cst")
        assertEquals("cst", tight.output)
    }

    // ---- a typed string outside the lexicon can need less evidence to be replaced (DecoderParams.unknownMargin)

    @Test fun anUnknownLiteralIsDecidedByTheUnknownMarginAndEveryOtherLiteralByTheMargin() {
        val (x, y) = type("cst")
        val lead = decoder().decode(x, y, emptyList()).let { r -> r.ranked.first { it.text == "cat" }.score - r.ranked.first { it.isLiteral }.score }
        assertTrue(lead > 1.0 && lead < 39.0, "cat leads the literal cst by a few nats: $lead")
        assertEquals("cst", decoder(DecoderParams(margin = 40.0)).decode(x, y, emptyList()).output, "a margin of 40 nats keeps the literal")
        val r = decoder(DecoderParams(margin = 40.0, unknownMargin = lead - 1.0)).decode(x, y, emptyList())
        assertTrue(r.literalUnknown); assertEquals("cat", r.output, "outside the lexicon the unknown margin decides")
        assertEquals("cst", decoder(DecoderParams(margin = 40.0, unknownMargin = lead + 1.0)).decode(x, y, emptyList()).output, "and it is a margin like the other")
        assertEquals("cat", decoder(DecoderParams(margin = lead - 1.0, unknownMargin = null)).decode(x, y, emptyList()).output, "null: the ordinary margin")
        // a string the caller knows as a word (a user dictionary gave it a probability, here one too small to raise its score) has the ordinary margin
        val known = decoder(DecoderParams(margin = 40.0, unknownMargin = lead - 1.0)).decode(x, y, emptyList(), -100.0)
        assertTrue(!known.literalUnknown); assertEquals("cst", known.output)
        // a lexicon word as the literal: the ordinary margin, whatever the unknown margin says
        val (cx, cy) = type("cut")
        val w = decoder(DecoderParams(unknownMargin = -100.0)).decode(cx, cy, emptyList())
        assertTrue(!w.literalUnknown); assertEquals("cut", w.output)
        // an apostrophe-only replacement of an unknown literal keeps the apostrophe margin
        val (dx, dy) = type("dont")
        assertEquals("dont", decoder(DecoderParams(apostropheMargin = 40.0, unknownMargin = -100.0)).decode(dx, dy, emptyList()).output)
        assertEquals("don't", decoder(DecoderParams(apostropheMargin = -100.0, unknownMargin = 40.0)).decode(dx, dy, emptyList()).output)
    }

    @Test fun theCascadeMeasuresAnUnknownLiteralAgainstTheUnknownMargin() {
        val p = DecoderParams(alpha = 1.6, margin = 3.0, beam = 32, unknownMargin = 1.0)
        val (x, y) = type("cst")
        val r = decoder(p).decode(x, y, emptyList())
        assertTrue(r.literalUnknown)
        val lead = r.ranked.first { !it.isLiteral && it.text != r.literal }.score - r.ranked.first { it.isLiteral }.score
        val runner = r.ranked[0].score - r.ranked[1].score
        val t = minOf(0.5, runner / 2)
        assertTrue(CascadeRule.unsure(r, p.margin, p.apostropheMargin, t, unknownMargin = lead), "the lead sits on the unknown margin: unsure")
        assertTrue(!CascadeRule.unsure(r, lead, p.apostropheMargin, t, unknownMargin = lead - 20.0), "far from the unknown margin: sure, whatever the ordinary margin")
        assertTrue(CascadeRule.unsure(r, lead, p.apostropheMargin, t), "without an unknown margin the ordinary one counts, as before")
    }

    // ---- swaps of i and e (recieve, wierd, freind) are likelier than other swaps

    @Test fun aSwapOfIAndEIsLikelierThanAnotherSwapAndFollowsTheListsStatistics() {
        val l2 = Lexicon.of("weird" to 1000L, "wired" to 1000L, "the" to 5000L, "of" to 3000L)
        fun gap(ieEi: Double): Double {
            val d = Decoder(l2, model, UnigramLm(l2, CharModel(l2.words)), DecoderParams(alpha = 1.6, margin = 3.0, beam = 32, spelling = SpellingModel.default(0.03, ieEi)))
            val (x, y) = type("wierd")
            val r = d.decode(x, y, emptyList())
            return r.ranked.first { it.text == "weird" }.score - r.ranked.first { it.text == "wired" }.score
        }
        assertTrue(gap(SpellingModel.DEFAULT_IE_EI) > 1.5, "weird wins over wired: ${gap(SpellingModel.DEFAULT_IE_EI)}")
        assertTrue(Math.abs(gap(1.0)) < 1.0, "without the factor the two swaps are about equal: ${gap(1.0)}")
    }

    @Test fun aShortUnknownLiteralGetsItsBonusAndLongOnesDoNot() {
        // "cst" is no lexicon word: with a large bonus a literal of three letters is kept where without it "cat" wins; a literal of five letters gets nothing
        val t3 = type("cst")
        assertEquals("cat", decode(t3).output)
        assertEquals("cst", decode(t3, p = DecoderParams(shortUnknownBonus = 30.0, shortUnknownMaxLen = 3)).output)
        assertEquals("cat", decode(t3, p = DecoderParams(shortUnknownBonus = 30.0, shortUnknownMaxLen = 2)).output)
        val t5 = touches(centre('c'), centre('r'), centre('s'), centre('a'), centre('m'))
        assertEquals("crsam", decode(t5, p = DecoderParams(shortUnknownBonus = 30.0, shortUnknownMaxLen = 3)).literal)
    }

    // ---- the character model learns what an unknown word looks like from more strings than the lexicon

    @Test fun stringsOfTheCorpusMakeSimilarUnknownStringsLikelier() {
        val plain = CharModel(lex.words)
        val more = CharModel(lex.words, 1.0, 3, listOf("zorp", "zorpy", "blorp", "florp", "glorp", "plorp").map { it to 1.0 })
        assertTrue(more.logProb("zorpo") > plain.logProb("zorpo") + 1.0, "a shape the extra strings have: ${more.logProb("zorpo")} against ${plain.logProb("zorpo")}")
        assertTrue(more.logProb("the") > plain.logProb("the") - 1.0, "ordinary words are not made much less likely")
        val four = CharModel(lex.words, 1.0, 4, listOf("zorp", "zorpy").map { it to 1.0 })
        assertTrue(four.logProb("zorpy") > plain.logProb("zorpy"))
    }

    // ---- the cascade rule (the model as a second opinion where the decoder is unsure)

    @Test fun theCascadeIsAskedOnlyWhereTheDecoderIsCloseToFlipping() {
        val p = DecoderParams(alpha = 1.6, margin = 3.0, beam = 32)
        val sure = decoder(p).decode(type("hello").first, type("hello").second, emptyList())
        assertTrue(!CascadeRule.unsure(sure, p.margin, p.apostropheMargin, 2.5), "clean taps on a common word: the literal wins by far")
        val (x, y) = type("cst")
        val r = decoder(p).decode(x, y, emptyList())
        val gap = r.ranked.first { !it.isLiteral && it.text != r.literal }.score - r.ranked.first { it.isLiteral }.score - p.margin
        assertTrue(CascadeRule.unsure(r, p.margin, p.apostropheMargin, Math.abs(gap) + 0.1), "a threshold wider than the distance to the margin asks the model")
        assertTrue(!CascadeRule.unsure(r, p.margin, p.apostropheMargin, 0.0), "threshold 0 never asks")
    }

    @Test fun theModelsScoresDecideWithItsOwnOperatingPoint() {
        val (x, y) = type("cst")
        val r = decoder(DecoderParams(alpha = 1.6, margin = 3.0, beam = 32)).decode(x, y, emptyList())
        val set = CascadeRule.candidateSet(r)
        assertTrue(set.any { it.isLiteral } && set.size <= CascadeRule.TOP_K + 1)
        fun lm(f: (Hypothesis) -> Double) = DoubleArray(set.size) { f(set[it]) }
        assertEquals("cat", CascadeRule.decideModelOnly(set, r.literal, lm { if (it.text == "cat") 0.0 else -30.0 }), "the model likes the word: replaced")
        assertEquals("cst", CascadeRule.decideModelOnly(set, r.literal, lm { if (it.isLiteral) 0.0 else -30.0 }), "the model likes the literal: kept")
        assertEquals(null, CascadeRule.decideModelOnly(set, r.literal, lm { if (it.isLiteral) Double.NEGATIVE_INFINITY else 0.0 }), "the literal cannot be scored: the decoder's decision stands")
        assertEquals("cst", CascadeRule.decideModelOnly(set, r.literal, lm { if (it.text == "cat") Double.NEGATIVE_INFINITY else if (it.isLiteral) 0.0 else -5.0 }), "a word the model cannot score is no candidate")
    }

    @Test fun hypothesesCarryTheBackgroundScoreAndTheUserWordFlag() {
        // user words: the user part is the raise to the stored frequency, the background keeps the model's own score
        val words = UserWords.build(lex, listOf("zebra" to 111))
        val d = decoder(); d.userWords = words
        val (x, y) = touches(centre('z'), centre('r'), centre('b'), centre('r'), centre('a'))
        val r = d.decode(x, y, emptyList())
        val z = r.ranked.first { it.text == "zebra" }
        assertTrue(z.userWord); assertEquals(uni.score(emptyList(), listOf("zebra"))[0], z.lmBase, 1e-9)
        assertEquals(words!!.lp[words.indexOf("zebra")], z.lmLogProb, 1e-9); assertTrue(z.lmLogProb > z.lmBase)
        // a lexicon word has no user part
        val plain = decode(type("cst")).ranked.first { it.text == "cat" }
        assertTrue(!plain.userWord); assertEquals(plain.lmLogProb, plain.lmBase, 1e-12)
        // a typed string the caller knows: flagged, and its user part is the protection (the short-unknown bonus is in the background too)
        val p = DecoderParams(shortUnknownBonus = 2.5, shortUnknownMaxLen = 3)
        val k = decoder(p).decode(type("cst").first, type("cst").second, emptyList(), UserWords.lpOf(lex, 111)).ranked.first { it.isLiteral }
        assertTrue(k.userWord); assertEquals(uni.score(emptyList(), listOf("cst"))[0] + 2.5, k.lmBase, 1e-9)
        val u = decoder(p).decode(type("cst").first, type("cst").second, emptyList()).ranked.first { it.isLiteral }
        assertTrue(!u.userWord); assertEquals(u.lmLogProb, u.lmBase, 1e-12)
    }
}
