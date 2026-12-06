// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Rule version 42: a typed string that is a word is read with the spelling models off (DecoderParams.spellingOnRealWords), so neither the spelling channel nor the flat
 * spelling model proposes another real word for it ("lake" is not "like" misspelled), on any path that takes its hypotheses from the decoder (the decoder's own decision,
 * the cascade's mixture); and the channel's substitutions are priced by position and letter pair (SpellingChannel.posVV).
 */
class RealWordProtectionTest {
    private val geo = KeyboardGeometry.standard()
    // almost no outlier component: a tap on "a" is read as a tap on "i" by the spelling models or not at all
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1, outlier = 1e-12)
    // "like" is far commoner than "lake": the language model alone would turn lake into like by a wide margin
    private val lex = Lexicon.of(
        "the" to 5000000L, "like" to 100000000000L, "lake" to 100L, "lame" to 50L, "take" to 3000L, "make" to 3000L, "cat" to 300000L, "cut" to 3000000L, "cot" to 80L, "car" to 250L,
        "hello" to 400L, "help" to 380000L, "receive" to 300000L, "definitely" to 300000L, "separate" to 300000L, "tomorrow" to 300000L, "of" to 3000L, "to" to 2800L, "a" to 2600L)
    private val uni = UnigramLm(lex, CharModel(lex.words))
    // a lexicon without the overwhelming "like", for the misspellings that must still be fixed
    private val lexF = Lexicon.of(
        "the" to 5000000L, "take" to 300000L, "cat" to 300000L, "help" to 380000L, "receive" to 300000L, "definitely" to 300000L, "separate" to 300000L, "tomorrow" to 300000L,
        "of" to 3000L, "to" to 2800L, "a" to 2600L)
    private val uniF = UnigramLm(lexF, CharModel(lexF.words))
    private fun decF(ch: SpellingChannel?, alpha: Double = 1.0) = Decoder(lexF, model, uniF, params(false, ch, null, alpha))
    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun type(word: String): Pair<DoubleArray, DoubleArray> = Pair(DoubleArray(word.length) { centre(word[it])[0] }, DoubleArray(word.length) { centre(word[it])[1] })
    private fun params(realWords: Boolean, ch: SpellingChannel? = SpellingChannel.DEFAULT, flat: SpellingModel? = null, alpha: Double = 1.6) =
        DecoderParams(alpha = alpha, margin = 3.0, beam = 32, spelling = flat, channel = ch, unknownMargin = 2.0, spellingOnRealWords = realWords)
    private fun dec(realWords: Boolean = false, ch: SpellingChannel? = SpellingChannel.DEFAULT, flat: SpellingModel? = null, alpha: Double = 1.6) =
        Decoder(lex, model, uni, params(realWords, ch, flat, alpha))
    private fun gap(r: DecodeResult, text: String) = r.ranked.first { it.text == text }.touchLogLik - r.ranked.first { it.isLiteral }.touchLogLik

    @Test fun aTypedRealWordIsNotReplacedByAnotherRealWordThroughASpellingSubstitution() {
        val (x, y) = type("lake")
        // before rule version 42: the channel prices "a for i" at about 6 nats and the language model's lead pays for it
        val old = dec(realWords = true).decode(x, y, emptyList())
        assertEquals("like", old.output, "the premise: the old rule turns lake into like")
        assertTrue(gap(old, "like") > -8.0, "spelling-priced: ${gap(old, "like")}")
        // now: the typed word stays, and no reading of these taps is priced as a spelling mistake
        val now = dec().decode(x, y, emptyList())
        assertEquals("lake", now.output)
        assertTrue(now.ranked.none { it.text == "like" } || gap(now, "like") < -10.0, "like: ${gap(now, "like")}")
        // the flat spelling model (channel off) had the same hole
        val flatOld = dec(realWords = true, ch = null, flat = SpellingModel.default(0.03)).decode(x, y, emptyList())
        val flatNew = dec(ch = null, flat = SpellingModel.default(0.03)).decode(x, y, emptyList())
        assertEquals("like", flatOld.output)
        assertEquals("lake", flatNew.output)
    }

    @Test fun aTypedRealWordKeepsItsThumbMoves() {
        // the thumbs' own moves still apply: a missed letter reads "help" from the non-word "hlp"; a typed word is read without the spelling models only
        val (x2, y2) = type("hlp")
        assertTrue(dec().decode(x2, y2, emptyList()).ranked.any { it.text == "help" })
        val (x, y) = type("cat")
        val r = dec().decode(x, y, emptyList())
        assertEquals("cat", r.output); assertTrue(r.ranked.any { it.isLiteral })
    }

    @Test fun realMisspellingsAreStillFixed() {
        val d = decF(SpellingChannel.fromCounts(0.3))
        for ((typo, right) in listOf("teh" to "the", "recieve" to "receive", "seperate" to "separate", "definately" to "definitely", "tommorow" to "tomorrow")) {
            val (x, y) = type(typo)
            assertEquals(right, d.decode(x, y, emptyList()).output, typo)
        }
    }

    @Test fun noReadingOfATypedWordIsPricedAsASpellingSubstitution() {
        // for typed words (clean taps, and a little noise) no other single-word reading is within a spelling price of the typed string through a substituted letter:
        // every reading the cascade's mixture could choose among is one the thumbs reach, whatever the language model prefers
        val d = dec()
        val rnd = java.util.Random(5)
        for (w in listOf("lake", "like", "take", "make", "cat", "cut", "cot", "car", "help", "hello", "lame")) {
            for (trial in 0 until 4) {
                val (x, y) = type(w)
                if (trial > 0) for (i in x.indices) { x[i] += rnd.nextGaussian() * 4; y[i] += rnd.nextGaussian() * 4 }
                val r = d.decode(x, y, emptyList())
                for (h in r.ranked) {
                    if (h.isLiteral || h.words != 1) continue
                    val edits = d.editsOf(x, y, h.text) ?: continue
                    if (edits.any { it.kind == SpellEdit.SUB }) assertTrue(gap(r, h.text) < -8.0, "$w -> ${h.text}: ${gap(r, h.text)} ${edits.joinToString { it.describe() }}")
                }
            }
        }
    }

    @Test fun theCascadeMixtureDoesNotReplaceATypedWordThroughASpellingSubstitution() {
        // the mixture weighs the decoder's readings with the model's scores: a model that loves "like" (20 nats over "lake") bought it under the old pricing and does not now
        val (x, y) = type("lake")
        for ((realWords, expected) in listOf(true to "like", false to "lake")) {
            val d = dec(realWords = realWords)
            val r = d.decode(x, y, emptyList())
            val set = CascadeRule.candidateSet(r)
            val lm = DoubleArray(set.size) { if (set[it].isLiteral) -21.0 else if (set[it].text == "like") -1.0 else -30.0 }
            assertEquals(expected, CascadeRule.decide(set, r.literal, lm), "realWords=$realWords")
        }
    }

    @Test fun onlyWordsAboveTheProbabilityFloorAreProtected() {
        // "lake" is a word, but at 1e-11 of the lexicon's mass it is among the rare entries (where a corpus's typos live): below the floor it is read with the spelling models
        val (x, y) = type("lake")
        val p = params(false).also { it.realWordMinLp = -12.0 }
        assertEquals("like", Decoder(lex, model, uni, p).decode(x, y, emptyList()).output, "below the floor: not protected")
        p.realWordMinLp = -30.0
        assertEquals("lake", Decoder(lex, model, uni, p).decode(x, y, emptyList()).output, "above the floor: protected")
        // the live options set the floor and leave the protection on
        val live = LiveParams.decoderParams(true)
        assertEquals(LiveParams.REAL_WORD_MIN_LP, live.realWordMinLp, 0.0); assertEquals(false, live.spellingOnRealWords)
        // a word of the user's own is not gated (its probability and the margin protect it): the decoder runs with the models on when the caller gives the string a probability
        val own = Decoder(lex, model, uni, params(false)).decode(x, y, emptyList(), literalLp = -9.0)
        assertEquals("lake", own.output)
    }

    @Test fun aWordTypedAsANonWordIsStillReadWithTheChannel() {
        // "tkae" is no word: the channel is on, and the swap reads take
        val (x, y) = type("tkae")
        assertEquals("take", decF(SpellingChannel.fromCounts(0.3)).decode(x, y, emptyList()).output)
    }

    @Test fun substitutionsArePricedByPositionAndLetterPair() {
        // the shipped channel: vowel for vowel only, never below the floor; mode 1 shows the counts as they are, mode 0 is the flat table
        val shipped = SpellingChannel.DEFAULT
        assertTrue(shipped.posVV!!.all { it >= SpellingChannel.POS_FLOOR } && shipped.posOther == null && shipped.posVV!![1] < shipped.posVV!![3])
        val byPos = SpellingChannel.fromCounts(0.2, posMode = 1); val flat = SpellingChannel.fromCounts(0.2, posMode = 0)
        val vv = assertNotNull(byPos.posVV); val ot = assertNotNull(byPos.posOther)
        // the data: no vowel is ever substituted for a vowel at the last letter; the second and third letters are depressed against the later ones
        assertTrue(vv[0] < 0.2 && vv[1] < 0.7 && vv[2] < 0.7 && vv[3] > 1.1, vv.joinToString())
        assertTrue(ot[0] < ot[3] && ot[3] > 1.0, ot.joinToString())
        assertTrue(flat.posVV == null && flat.posOther == null)
        // the pair tables are identical: the position factors come on top of them
        for (k in byPos.sub.indices) assertEquals(flat.sub[k], byPos.sub[k], 1e-15)
        assertEquals(-1, SpellingChannel.posClass(0, 5)); assertEquals(0, SpellingChannel.posClass(4, 5)); assertEquals(1, SpellingChannel.posClass(1, 5))
        assertEquals(2, SpellingChannel.posClass(2, 5)); assertEquals(3, SpellingChannel.posClass(3, 5)); assertEquals(3, SpellingChannel.posClass(3, 9))
        // priced in the alignment as in the search: "a for i" late in a long word is cheaper than a substitution early in a short one
        val d = dec(ch = byPos); val df = dec(ch = flat)
        val (x1, y1) = type("definately"); val (x2, y2) = type("cat")
        val late = d.editsOf(x1, y1, "definitely")!!.single().cost; val lateFlat = df.editsOf(x1, y1, "definitely")!!.single().cost
        val early = d.editsOf(x2, y2, "cut")!!.single().cost; val earlyFlat = df.editsOf(x2, y2, "cut")!!.single().cost
        assertTrue(late > lateFlat, "$late vs $lateFlat")
        assertTrue(early < earlyFlat, "$early vs $earlyFlat")
    }
}
