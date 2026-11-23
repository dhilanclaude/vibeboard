// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The key prior (P(next key | taps of the word so far, previous words)) and the tap decision that uses it. All numbers are synthetic. */
class KeyPriorTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val lex = Lexicon.of(
        "the" to 5000L, "they" to 900L, "then" to 800L, "there" to 700L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L,
        "is" to 1900L, "it" to 1800L, "i" to 1700L, "you" to 1600L, "that" to 1500L, "he" to 1200L, "was" to 1100L, "for" to 1000L, "on" to 900L,
        "hello" to 400L, "help" to 380L, "don't" to 500L, "cat" to 300L, "car" to 250L, "quick" to 100L, "quiet" to 80L, "zebra" to 20L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun decoder() = Decoder(lex, model, uni)
    private fun centre(c: Char): DoubleArray = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun taps(word: String): Pair<DoubleArray, DoubleArray> = Pair(DoubleArray(word.length) { centre(word[it])[0] }, DoubleArray(word.length) { centre(word[it])[1] })
    private fun prior(word: String, ctx: List<String> = emptyList(), kp: KeyPriorParams = KeyPriorParams(), lm: LanguageModel = uni): KeyPrior {
        val t = taps(word)
        return Decoder(lex, model, lm).keyPrior(t.first, t.second, ctx, SubtreeMass.of(lm, lex, chars), kp, word)
    }

    @Test fun thePriorSumsToOne() {
        for (w in listOf("", "t", "th", "the", "qu", "xzq", "dont")) assertEquals(1.0, prior(w).sum(), 1e-9, "word '$w'")
    }

    @Test fun withNothingKnownThePriorIsFlat() {
        // the flat component alone: letters alike, digits alike
        val flat = KeyPrior.flat(KeyPriorParams())
        assertEquals(flat.prob('a'.code), flat.prob('q'.code), 1e-12)
        assertEquals(flat.prob('1'.code), flat.prob('7'.code), 1e-12)
        assertEquals(1.0, flat.unknownShare)
        // a long string that no word begins with: the prior goes flat
        val far = prior("xqzjvx")
        assertTrue(far.unknownShare > 0.99, "share ${far.unknownShare}")
        assertEquals(far.prob('a'.code), far.prob('m'.code), 1e-3)
    }

    @Test fun thePriorConcentratesOnTheObviousContinuation() {
        val p = prior("qu")
        assertEquals('i'.code, p.best())
        assertTrue(p.prob('i'.code) > 0.8, "P(i | qu) = ${p.prob('i'.code)}")
        // after "th", e is far likelier than any other letter (the, they, then, there; that gives a)
        val th = prior("th")
        assertEquals('e'.code, th.best())
        assertTrue(th.prob('e'.code) > 3 * th.prob('a'.code), "e ${th.prob('e'.code)} a ${th.prob('a'.code)}")
        // a complete frequent word: the end of the word (space) is likely
        val the = prior("the")
        assertTrue(the.prob(32) > the.prob('r'.code), "space after 'the'")
    }

    @Test fun anEarlierSlipDoesNotDistortThePrior() {
        // "rh" for "th": the slipped first tap still leaves the "th" hypotheses with most of the weight
        val t = taps("rh")
        val p = decoder().keyPrior(t.first, t.second, emptyList(), SubtreeMass.of(uni, lex, chars), KeyPriorParams(), "rh")
        assertEquals('e'.code, p.best())
    }

    @Test fun aDecodeThatAsksForThePriorGivesTheSameOneFromItsOwnSearch() {
        for (w in listOf("th", "qu", "hel", "xqz")) {
            val t = taps(w)
            val d = decoder()
            val req = Decoder.PriorRequest(SubtreeMass.of(uni, lex, chars))
            val r = d.decode(t.first, t.second, emptyList(), null, w, req)
            val alone = decoder().keyPrior(t.first, t.second, emptyList(), SubtreeMass.of(uni, lex, chars), KeyPriorParams(), w)
            val shared = req.result!!
            for (c in KeyPrior.CODES) assertEquals(alone.prob(c), shared.prob(c), 1e-12, "'$w' code $c")
            // and the decode itself is unchanged by the request
            assertEquals(decoder().decode(t.first, t.second, emptyList(), null, w).output, r.output)
        }
    }

    @Test fun theUnknownWordShareNeverFallsBelowTheFloor() {
        val kp = KeyPriorParams(unknownFloor = 0.1)
        for (w in listOf("", "t", "th", "qui")) {
            val p = prior(w, kp = kp)
            assertTrue(p.unknownShare >= 0.1 - 1e-12, "share ${p.unknownShare} for '$w'")
            // so every letter keeps at least its flat share
            val minLetter = 0.1 * (1 - kp.flatEnd - kp.flatDigits) / 26
            for (c in 'a'..'z') assertTrue(p.prob(c.code) >= minLetter - 1e-12)
        }
    }

    @Test fun theContextOfTheNgramChangesThePrior() {
        val asset = NgramAsset.read(NgramAssetFromCounts.build(listOf("the", "cat", "car", "a", "of"),
            mapOf(("the" to "cat") to 50, ("the" to "car") to 2, ("a" to "car") to 40, ("a" to "cat") to 1)))
        val lm = AssetLm(asset, lex, chars)
        val afterThe = prior("ca", listOf("the"), lm = lm)
        val afterA = prior("ca", listOf("a"), lm = lm)
        assertTrue(afterThe.prob('t'.code) > afterThe.prob('r'.code))
        assertTrue(afterA.prob('r'.code) > afterA.prob('t'.code))
    }

    @Test fun theAssetSubtreeSumsAgreeWithTheModelsWordScores() {
        val asset = NgramAsset.read(NgramAssetFromCounts.build(listOf("the", "cat", "car", "a", "of", "they"),
            mapOf(("the" to "cat") to 50, ("the" to "car") to 2, ("a" to "car") to 40, ("<s>" to "the") to 30, ("the" to "<unk>") to 5),
            mapOf(Triple("of", "the", "cat") to 7, Triple("of", "the", "they") to 3)))
        val lm = AssetLm(asset, lex, chars)
        val mass = lm.subtreeMass()
        for (ctx in listOf(emptyList(), listOf("the"), listOf("of", "the"), listOf("a"), listOf("zebra"))) {
            mass.prepare(ctx)
            val scores = lm.score(ctx, lex.words.toList())
            // the root holds every lexicon word
            assertEquals(scores.sumOf { exp(it) }, mass.mass(0), 1e-9, "root, context $ctx")
            // the node of "ca": cat + car
            val ca = lex.child(lex.child(0, Sym.of('c')), Sym.of('a'))
            assertEquals(exp(scores[lex.indexOf("cat")]) + exp(scores[lex.indexOf("car")]), mass.mass(ca), 1e-12)
            assertEquals(exp(scores[lex.indexOf("cat")]), mass.word(lex.child(ca, Sym.of('t'))), 1e-12)
        }
    }

    // ---- the decision

    private val cands = geo.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()

    private fun peaked(code: Int, p: Double): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size); lexNext[KeyPrior.indexOf(code)] = 1.0
        return KeyPrior.mix(lexNext, 1.0, 1 - p, KeyPriorParams(), 1)
    }

    @Test fun aBorderTapGoesToTheLikelyKey() {
        val e = geo.byCode['e'.code]!!; val r = geo.byCode['r'.code]!!
        val x = (e.cx + r.cx) / 2 + 0.05 * geo.pitch; val y = e.cy   // just on r's side of the border
        val pr = geo.printedKey(x, y)
        assertEquals('r'.code, pr.code)
        val rp = PriorRuleParams(gamma = 1.0, capNats = 3.0, core = 0.5)
        assertEquals('e'.code, PriorRule.decide(x, y, 'r'.code, pr, peaked('e'.code, 0.9), model, cands, rp))
        // a flat prior keeps the static decision
        assertEquals('r'.code, PriorRule.decide(x, y, 'r'.code, pr, KeyPrior.flat(KeyPriorParams()), model, cands, rp))
    }

    @Test fun aTapInTheCoreNeverFlips() {
        val r = geo.byCode['r'.code]!!
        val x = r.cx - 0.2 * r.w; val y = r.cy   // inside the inner half of r's cell
        val rp = PriorRuleParams(gamma = 5.0, capNats = 50.0, core = 0.5)
        assertEquals('r'.code, PriorRule.decide(x, y, 'r'.code, geo.printedKey(x, y), peaked('e'.code, 0.999), model, cands, rp))
        // without a core the same tap would flip: the core is what protects it
        assertEquals('e'.code, PriorRule.decide(x, y, 'r'.code, geo.printedKey(x, y), peaked('e'.code, 0.999), model, cands, PriorRuleParams(5.0, 50.0, 0.0)))
    }

    @Test fun theCapBoundsWhatThePriorCanDo() {
        val e = geo.byCode['e'.code]!!; val r = geo.byCode['r'.code]!!
        val x = r.cx - 0.3 * r.w; val y = r.cy   // well on r's side, outside a core of 0.5
        val l = model.logDensity('r'.code, x, y) - model.logDensity('e'.code, x, y)
        assertTrue(l > 1.0)
        val strong = peaked('e'.code, 0.9999)
        // a cap below the likelihood gap: no flip whatever the prior says
        assertEquals('r'.code, PriorRule.decide(x, y, 'r'.code, geo.printedKey(x, y), strong, model, cands, PriorRuleParams(10.0, l - 0.5, 0.0)))
        assertEquals('e'.code, PriorRule.decide(x, y, 'r'.code, geo.printedKey(x, y), strong, model, cands, PriorRuleParams(10.0, l + 0.5, 0.0)))
    }

    @Test fun functionKeysAreUntouched() {
        val shift = geo.keys.firstOrNull { !it.isLetter && !it.isDigit && it.code != 32 } ?: return
        val rp = PriorRuleParams(10.0, 50.0, 0.0)
        val x = shift.cx + 0.45 * shift.w; val y = shift.cy
        assertEquals(shift.code, PriorRule.decide(x, y, shift.code, shift, peaked('a'.code, 0.999), model, cands, rp))
        assertTrue(abs(1.0 - peaked('a'.code, 0.999).sum()) < 1e-9)
    }

    @Test fun thePriorsOfEveryPrefixFromOneSearchAreThoseOfEachPrefixAlone() {
        val mass = SubtreeMass.of(uni, lex, chars)
        val user = Lexicon.of("zorbix" to 40L, "thew" to 30L)
        for (withUser in listOf(false, true)) for (w in listOf("a", "the", "hello", "rhe", "quiet", "xqzv", "thw", "dont", "therethere")) {
            val t = taps(w)
            // some scatter, so that the beam holds competing hypotheses at every layer
            val xs = DoubleArray(w.length) { t.first[it] + (if (it % 2 == 0) 0.3 else -0.25) * geo.pitch }
            val ys = DoubleArray(w.length) { t.second[it] + (if (it % 3 == 0) 0.2 else 0.0) * geo.pitch }
            val d = decoder(); if (withUser) d.userWords = user
            val all = d.keyPriorsOfPrefixes(xs, ys, emptyList(), mass, KeyPriorParams(), w)
            assertEquals(w.length, all.size)
            for (i in 0 until w.length) {
                val d1 = decoder(); if (withUser) d1.userWords = user
                val one = d1.keyPrior(xs.copyOf(i), ys.copyOf(i), emptyList(), mass, KeyPriorParams(), w.substring(0, i))
                assertEquals(i, all[i].touches)
                assertEquals(one.unknownShare, all[i].unknownShare, 1e-12, "'$w' prefix $i user $withUser")
                for (c in KeyPrior.CODES) assertEquals(one.prob(c), all[i].prob(c), 1e-12, "'$w' prefix $i code $c user $withUser")
            }
        }
        // the same decoder answers a plain key prior afterwards exactly as a fresh one (no state is left behind)
        val t = taps("th"); val d = decoder()
        d.keyPriorsOfPrefixes(t.first, t.second, emptyList(), mass, KeyPriorParams(), "th")
        val again = d.keyPrior(t.first, t.second, emptyList(), mass, KeyPriorParams(), "th")
        val fresh = decoder().keyPrior(t.first, t.second, emptyList(), mass, KeyPriorParams(), "th")
        for (c in KeyPrior.CODES) assertEquals(fresh.prob(c), again.prob(c), 1e-12)
        assertEquals(0, d.keyPriorsOfPrefixes(DoubleArray(0), DoubleArray(0), emptyList(), mass).size)
    }
}
